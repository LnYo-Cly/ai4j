package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;
import io.github.lnyocly.ai4j.extension.Disposable;
import io.github.lnyocly.ai4j.extension.ExtensionCapability;
import io.github.lnyocly.ai4j.extension.ExtensionContext;
import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.extension.ServiceInjector;
import io.github.lnyocly.ai4j.extension.ServiceKey;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthServiceKeys;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import okhttp3.OkHttpClient;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link Ai4jExtension} registering the enterprise read-only organization directory mirror plugin
 * ({@code auth-directory}) for Feishu, DingTalk, and WeCom.
 *
 * <p>Provides {@link HarnessAuthServiceKeys#DIRECTORY_RESOLVER} and {@link #SYNC_SERVICE_KEY},
 * automatically bridges offboarding events to any registered {@link IdentityProvider}, and cleanly
 * disposes the background scheduler and {@link OkHttpClient} connection pool on teardown.</p>
 */
public final class AuthDirectoryExtension implements Ai4jExtension {

    public static final String EXTENSION_ID = "auth-directory";

    public static final ServiceKey<DirectorySyncConfig> CONFIG_SERVICE_KEY =
            ServiceKey.of("auth.directory.config", DirectorySyncConfig.class);

    public static final ServiceKey<DirectoryCacheStore> CACHE_STORE_SERVICE_KEY =
            ServiceKey.of("auth.directory.cacheStore", DirectoryCacheStore.class);

    public static final ServiceKey<CachedDirectorySyncService> SYNC_SERVICE_KEY =
            ServiceKey.of("auth.directory.syncService", CachedDirectorySyncService.class);

    private static final String VERSION = "2.8.2-SNAPSHOT";

    private final DirectorySyncConfig defaultConfig;
    private final DirectoryCacheStore defaultCacheStore;
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    public AuthDirectoryExtension() {
        this(null, null);
    }

    public AuthDirectoryExtension(DirectorySyncConfig defaultConfig) {
        this(defaultConfig, null);
    }

    public AuthDirectoryExtension(DirectorySyncConfig defaultConfig, DirectoryCacheStore defaultCacheStore) {
        this.defaultConfig = defaultConfig;
        this.defaultCacheStore = defaultCacheStore;
    }

    @Override
    public ExtensionManifest manifest() {
        return ExtensionManifest.builder()
                .id(EXTENSION_ID)
                .name("Enterprise Organization Directory Mirror")
                .version(VERSION)
                .vendor("ai4j")
                .capability(ExtensionCapability.DIRECTORY)
                .permission("network:directory")
                .configPrefix("ai4j.extensions.auth.directory")
                .build();
    }

    @Override
    public void apply(ExtensionContext context) {
        if (context == null) {
            throw new IllegalArgumentException("extension context must not be null");
        }
        stopped.set(false);

        Optional<DirectorySyncConfig> providedConfig = context.findService(CONFIG_SERVICE_KEY);
        DirectorySyncConfig config = providedConfig.isPresent()
                ? providedConfig.get()
                : (defaultConfig != null ? defaultConfig : DirectorySyncConfig.empty());

        Optional<DirectoryCacheStore> providedStore = context.findService(CACHE_STORE_SERVICE_KEY);
        DirectoryCacheStore cacheStore = providedStore.isPresent()
                ? providedStore.get()
                : (defaultCacheStore != null ? defaultCacheStore : new InMemoryDirectoryCacheStore());

        final OkHttpClient httpClient = DirectoryHttpTransport.createDefaultClient(
                config.getConnectTimeoutMs(), config.getReadTimeoutMs());
        final TenantAccessTokenCache tokenCache = new TenantAccessTokenCache();
        final CachedDirectorySyncService syncService = new CachedDirectorySyncService(
                config,
                cacheStore,
                CachedDirectorySyncService.createDefaultClients(httpClient, tokenCache, System::currentTimeMillis),
                System::currentTimeMillis,
                new Runnable() {
                    @Override
                    public void run() {
                        tokenCache.clear();
                        shutdownOkHttp(httpClient);
                    }
                });

        if (!providedConfig.isPresent()) {
            context.provide(CONFIG_SERVICE_KEY, config);
        }
        if (!providedStore.isPresent()) {
            context.provide(CACHE_STORE_SERVICE_KEY, cacheStore);
        }
        context.provide(HarnessAuthServiceKeys.DIRECTORY_RESOLVER, syncService);
        context.provide(SYNC_SERVICE_KEY, syncService);

        context.inject(HarnessAuthServiceKeys.IDENTITY_PROVIDER, new ServiceInjector<IdentityProvider>() {
            @Override
            public Disposable inject(IdentityProvider provider) {
                final DirectoryOffboardingListener listener = syncService.bindIdentityProvider(provider);
                return new Disposable() {
                    @Override
                    public void dispose() {
                        syncService.removeOffboardingListener(listener);
                    }
                };
            }
        });

        if (config.isAutoStartScheduler()) {
            syncService.startScheduler();
        }

        context.effect(new Disposable() {
            @Override
            public void dispose() {
                syncService.close();
            }
        });
    }

    @Override
    public void onStop() {
        stopped.set(true);
    }

    public boolean isStopped() {
        return stopped.get();
    }

    private static void shutdownOkHttp(OkHttpClient httpClient) {
        if (httpClient == null) {
            return;
        }
        try {
            httpClient.dispatcher().executorService().shutdown();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup.
        }
        try {
            httpClient.connectionPool().evictAll();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup.
        }
    }
}
