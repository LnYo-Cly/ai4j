package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * Local-cache-backed {@link DirectoryResolver} with asynchronous background sync,
 * per-tenant isolation, offboarding detection, and automatic session revocation callbacks.
 *
 * <p>All hot-path {@link DirectoryResolver} reads exclusively serve from {@link DirectoryCacheStore}
 * and NEVER trigger synchronous external HTTP calls. Failed syncs preserve the last healthy cached
 * snapshot instead of clearing usable directory state.</p>
 */
public final class CachedDirectorySyncService implements DirectoryResolver, AutoCloseable {

    public static final String RESOLVER_ID = "auth-directory-cached";

    private static final Logger LOG = LoggerFactory.getLogger(CachedDirectorySyncService.class);

    private final DirectorySyncConfig config;
    private final DirectoryCacheStore cacheStore;
    private final Map<DirectoryProviderType, EnterpriseDirectoryClient> clients;
    private final CopyOnWriteArrayList<DirectoryOffboardingListener> offboardingListeners =
            new CopyOnWriteArrayList<DirectoryOffboardingListener>();
    private final ConcurrentHashMap<String, Object> tenantSyncLocks = new ConcurrentHashMap<String, Object>();
    private final LongSupplier clockMs;
    private final Runnable closeHook;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile ScheduledExecutorService scheduler;

    public CachedDirectorySyncService(DirectorySyncConfig config,
                                      DirectoryCacheStore cacheStore,
                                      OkHttpClient httpClient) {
        this(config, cacheStore, createDefaultClients(httpClient, new TenantAccessTokenCache(), System::currentTimeMillis),
                System::currentTimeMillis, null);
    }

    public CachedDirectorySyncService(DirectorySyncConfig config,
                                      DirectoryCacheStore cacheStore,
                                      Map<DirectoryProviderType, EnterpriseDirectoryClient> clients,
                                      LongSupplier clockMs,
                                      Runnable closeHook) {
        if (config == null) {
            throw new IllegalArgumentException("directory sync config is required");
        }
        if (cacheStore == null) {
            throw new IllegalArgumentException("directory cache store is required");
        }
        if (clients == null) {
            throw new IllegalArgumentException("enterprise directory clients map is required");
        }
        this.config = config;
        this.cacheStore = cacheStore;
        Map<DirectoryProviderType, EnterpriseDirectoryClient> copy =
                new EnumMap<DirectoryProviderType, EnterpriseDirectoryClient>(DirectoryProviderType.class);
        copy.putAll(clients);
        this.clients = Collections.unmodifiableMap(copy);
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.closeHook = closeHook;
    }

    public static Map<DirectoryProviderType, EnterpriseDirectoryClient> createDefaultClients(
            OkHttpClient httpClient,
            TenantAccessTokenCache tokenCache,
            LongSupplier clockMs) {
        return createDefaultClients(new DirectoryHttpTransport(httpClient), tokenCache, clockMs);
    }

    public static Map<DirectoryProviderType, EnterpriseDirectoryClient> createDefaultClients(
            DirectoryHttpTransport transport,
            TenantAccessTokenCache tokenCache,
            LongSupplier clockMs) {
        Map<DirectoryProviderType, EnterpriseDirectoryClient> map =
                new EnumMap<DirectoryProviderType, EnterpriseDirectoryClient>(DirectoryProviderType.class);
        map.put(DirectoryProviderType.FEISHU, new FeishuDirectoryClient(transport, tokenCache, clockMs));
        map.put(DirectoryProviderType.DINGTALK, new DingTalkDirectoryClient(transport, tokenCache, clockMs));
        map.put(DirectoryProviderType.WECOM, new WeComDirectoryClient(transport, tokenCache, clockMs));
        return Collections.unmodifiableMap(map);
    }

    @Override
    public String resolverId() {
        return RESOLVER_ID;
    }

    public DirectorySyncConfig getConfig() {
        return config;
    }

    public DirectoryCacheStore getCacheStore() {
        return cacheStore;
    }

    public void addOffboardingListener(DirectoryOffboardingListener listener) {
        if (listener != null) {
            offboardingListeners.addIfAbsent(listener);
        }
    }

    public boolean removeOffboardingListener(DirectoryOffboardingListener listener) {
        return listener != null && offboardingListeners.remove(listener);
    }

    public DirectoryOffboardingListener bindIdentityProvider(IdentityProvider identityProvider) {
        DirectoryOffboardingListener listener = DirectoryOffboardingListener.forIdentityProvider(identityProvider);
        addOffboardingListener(listener);
        return listener;
    }

    // ---- Hot-path DirectoryResolver reads: strictly local cache, ZERO external HTTP ----

    @Override
    public Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId) {
        Optional<DirectoryMemberRecord> record = cacheStore.findMember(tenantId, principalId, false);
        return record.isPresent() ? Optional.of(record.get().toAuthPrincipal()) : Optional.<AuthPrincipal>empty();
    }

    /**
     * Read-only historical audit lookup that returns both {@code ACTIVE} and {@code DISABLED}
     * mirrored principals so ledger attribution never breaks after employee offboarding.
     */
    public Optional<AuthPrincipal> findPrincipalIncludingDisabled(String tenantId, String principalId) {
        Optional<DirectoryMemberRecord> record = cacheStore.findMember(tenantId, principalId, true);
        return record.isPresent() ? Optional.of(record.get().toAuthPrincipal()) : Optional.<AuthPrincipal>empty();
    }

    /** Returns the full mirrored member record (including status and offboarding timestamps). */
    public Optional<DirectoryMemberRecord> findMemberRecord(String tenantId,
                                                            String principalId,
                                                            boolean includeDisabled) {
        return cacheStore.findMember(tenantId, principalId, includeDisabled);
    }

    @Override
    public Optional<DepartmentInfo> findDepartment(String tenantId, String departmentId) {
        return cacheStore.findDepartment(tenantId, departmentId);
    }

    @Override
    public List<DepartmentInfo> listDepartments(String tenantId) {
        return cacheStore.listDepartments(tenantId);
    }

    @Override
    public List<AuthPrincipal> listDepartmentMembers(String tenantId, String departmentId) {
        List<DirectoryMemberRecord> records = cacheStore.listDepartmentMembers(tenantId, departmentId, false);
        List<AuthPrincipal> principals = new ArrayList<AuthPrincipal>(records.size());
        for (DirectoryMemberRecord record : records) {
            principals.add(record.toAuthPrincipal());
        }
        return Collections.unmodifiableList(principals);
    }

    /** Returns true if the tenant's cached directory snapshot has never been synced or exceeded its TTL. */
    public boolean isCacheStale(String tenantId) {
        Optional<TenantDirectoryConfig> maybeCfg = config.findTenant(tenantId);
        if (!maybeCfg.isPresent()) {
            return true;
        }
        long lastSynced = cacheStore.getLastSyncedAtEpochMs(tenantId);
        if (lastSynced <= 0L) {
            return true;
        }
        long ttlMs = maybeCfg.get().getCacheTtlSeconds() * 1000L;
        return (clockMs.getAsLong() - lastSynced) >= ttlMs;
    }

    // ---- Background & manual synchronization ----

    /**
     * Synchronizes a single configured tenant from its bound enterprise platform into the local cache.
     *
     * <p>If fetching from the external API fails (e.g. HTTP 429 retries exhausted), the previous
     * healthy cached snapshot is preserved untouched and a {@link DirectorySyncException} is thrown.</p>
     */
    public DirectorySyncResult syncTenant(String tenantId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        Optional<TenantDirectoryConfig> maybeCfg = config.findTenant(normTenant);
        if (!maybeCfg.isPresent()) {
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_TENANT_NOT_CONFIGURED,
                    normTenant,
                    0,
                    "directory sync is not configured for tenant '" + normTenant + "'");
        }
        TenantDirectoryConfig tenantConfig = maybeCfg.get();
        EnterpriseDirectoryClient client = clients.get(tenantConfig.getProviderType());
        if (client == null) {
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_CLIENT_NOT_FOUND,
                    normTenant,
                    0,
                    "no EnterpriseDirectoryClient registered for provider " + tenantConfig.getProviderType());
        }

        Object lock = tenantSyncLocks.computeIfAbsent(normTenant, k -> new Object());
        synchronized (lock) {
            // Fetch remotely BEFORE touching local cache so failures never wipe healthy cached state.
            DirectorySnapshot snapshot = client.fetchSnapshot(tenantConfig);
            long syncedAt = snapshot.getFetchedAtEpochMs() > 0L ? snapshot.getFetchedAtEpochMs() : clockMs.getAsLong();

            List<DepartmentInfo> departmentsWithPaths = DepartmentPathBuilder.buildPaths(snapshot.getDepartments());
            Map<String, String> pathIndex = DepartmentPathBuilder.pathIndex(departmentsWithPaths);
            List<DirectoryMemberRecord> enrichedMembers = enrichMemberPaths(snapshot.getMembers(), pathIndex, syncedAt);

            DirectoryCacheStore.SnapshotDiff diff = cacheStore.replaceTenantSnapshot(
                    normTenant, departmentsWithPaths, enrichedMembers, syncedAt);

            notifyOffboarded(normTenant, diff.getNewlyOffboarded());

            List<String> offboardedIds = new ArrayList<String>(diff.getNewlyOffboarded().size());
            for (DirectoryMemberRecord rec : diff.getNewlyOffboarded()) {
                offboardedIds.add(rec.getPrincipalId());
            }

            return new DirectorySyncResult(
                    normTenant,
                    tenantConfig.getProviderType(),
                    departmentsWithPaths.size(),
                    diff.getActiveMemberCount(),
                    diff.getDisabledMemberCount(),
                    offboardedIds,
                    syncedAt);
        }
    }

    /**
     * Synchronizes every configured tenant independently. A failure on one tenant is logged
     * and does not prevent other tenants from syncing.
     */
    public Map<String, DirectorySyncResult> syncAllTenants() {
        Map<String, DirectorySyncResult> results = new LinkedHashMap<String, DirectorySyncResult>();
        for (String tenantId : config.getTenants().keySet()) {
            try {
                results.put(tenantId, syncTenant(tenantId));
            } catch (RuntimeException error) {
                LOG.warn("Directory sync failed for tenant={}: {}", tenantId, error.getMessage());
            }
        }
        return Collections.unmodifiableMap(results);
    }

    /** Starts the daemon background scheduler if not already running. */
    public synchronized void startScheduler() {
        if (closed.get() || scheduler != null) {
            return;
        }
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread thread = new Thread(r, "ai4j-auth-directory-sync");
                thread.setDaemon(true);
                return thread;
            }
        });
        long tickSeconds = config.getSchedulerTickSeconds();
        executor.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                runScheduledTick();
            }
        }, tickSeconds, tickSeconds, TimeUnit.SECONDS);
        this.scheduler = executor;
    }

    /** Stops the daemon background scheduler cleanly if running. */
    public synchronized void stopScheduler() {
        ScheduledExecutorService current = this.scheduler;
        if (current == null) {
            return;
        }
        this.scheduler = null;
        current.shutdownNow();
    }

    public boolean isSchedulerRunning() {
        ScheduledExecutorService current = this.scheduler;
        return current != null && !current.isShutdown() && !current.isTerminated();
    }

    public boolean isClosed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        stopScheduler();
        if (closeHook != null) {
            try {
                closeHook.run();
            } catch (RuntimeException error) {
                LOG.warn("Error while closing directory sync resources: {}", error.getMessage());
            }
        }
    }

    private void runScheduledTick() {
        long now = clockMs.getAsLong();
        for (TenantDirectoryConfig tenantConfig : config.getTenants().values()) {
            if (closed.get()) {
                return;
            }
            long intervalSec = tenantConfig.getSyncIntervalSeconds();
            if (intervalSec <= 0L) {
                continue;
            }
            long lastSynced = cacheStore.getLastSyncedAtEpochMs(tenantConfig.getTenantId());
            if (lastSynced <= 0L || (now - lastSynced) >= (intervalSec * 1000L)) {
                try {
                    syncTenant(tenantConfig.getTenantId());
                } catch (RuntimeException error) {
                    LOG.warn("Scheduled directory sync failed for tenant={}: {}",
                            tenantConfig.getTenantId(), error.getMessage());
                }
            }
        }
    }

    private List<DirectoryMemberRecord> enrichMemberPaths(List<DirectoryMemberRecord> members,
                                                          Map<String, String> pathIndex,
                                                          long syncedAt) {
        if (members == null || members.isEmpty()) {
            return Collections.emptyList();
        }
        List<DirectoryMemberRecord> enriched = new ArrayList<DirectoryMemberRecord>(members.size());
        for (DirectoryMemberRecord member : members) {
            if (member == null) {
                continue;
            }
            String deptId = member.getDepartmentId();
            String resolvedPath = member.getDepartmentPath();
            if (deptId != null) {
                String indexed = pathIndex.get(deptId);
                if (indexed != null) {
                    resolvedPath = indexed;
                } else if (resolvedPath == null) {
                    resolvedPath = "/" + deptId;
                }
            }
            enriched.add(member.toBuilder()
                    .departmentPath(resolvedPath)
                    .status(DirectoryMemberStatus.ACTIVE)
                    .syncedAtEpochMs(syncedAt)
                    .disabledAtEpochMs(0L)
                    .build());
        }
        return enriched;
    }

    private void notifyOffboarded(String tenantId, List<DirectoryMemberRecord> newlyOffboarded) {
        if (newlyOffboarded == null || newlyOffboarded.isEmpty()) {
            return;
        }
        for (DirectoryMemberRecord disabledMember : newlyOffboarded) {
            for (DirectoryOffboardingListener listener : offboardingListeners) {
                try {
                    listener.onMemberOffboarded(tenantId, disabledMember);
                } catch (RuntimeException error) {
                    LOG.warn("Offboarding listener failed for tenant={} principal={}: {}",
                            tenantId, disabledMember.getPrincipalId(), error.getMessage());
                }
            }
        }
    }
}
