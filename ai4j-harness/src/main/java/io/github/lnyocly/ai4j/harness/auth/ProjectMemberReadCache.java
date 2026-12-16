package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded short-TTL L1 read cache for {@link JdbcProjectMemberStore} hot-path permission checks
 * (SSE event filtering, per-project API authorization, and edge device claim gating).
 *
 * <p>Every local write immediately evicts affected tenant entries, and cross-replica invalidation
 * hooks call {@link #invalidateTenant(String)} via {@code HarnessCenterSseHub} fanout.</p>
 */
final class ProjectMemberReadCache {

    static final long DEFAULT_TTL_MILLIS = 2_000L;
    private static final int MAX_ENTRIES = 16_384;

    private final long ttlMillis;
    private final ConcurrentHashMap<String, CacheEntry<ProjectMemberRecord>> memberCache =
            new ConcurrentHashMap<String, CacheEntry<ProjectMemberRecord>>();
    private final ConcurrentHashMap<String, CacheEntry<List<ProjectMemberRecord>>> principalMembershipsCache =
            new ConcurrentHashMap<String, CacheEntry<List<ProjectMemberRecord>>>();
    private final ConcurrentHashMap<String, CacheEntry<List<ProjectDeviceBindingRecord>>> nodeDevicesCache =
            new ConcurrentHashMap<String, CacheEntry<List<ProjectDeviceBindingRecord>>>();
    private final ConcurrentHashMap<String, CacheEntry<Boolean>> deviceBlockedCache =
            new ConcurrentHashMap<String, CacheEntry<Boolean>>();

    ProjectMemberReadCache() {
        this(DEFAULT_TTL_MILLIS);
    }

    ProjectMemberReadCache(long ttlMillis) {
        this.ttlMillis = Math.max(0L, ttlMillis);
    }

    CacheHit<ProjectMemberRecord> getMember(String tenantId, String projectId, String principalId, long now) {
        if (ttlMillis <= 0L) {
            return null;
        }
        CacheEntry<ProjectMemberRecord> entry = memberCache.get(memberKey(tenantId, projectId, principalId));
        if (entry == null || now >= entry.expiresAtEpochMs) {
            return null;
        }
        return new CacheHit<ProjectMemberRecord>(entry.value == null ? null : entry.value.copy());
    }

    void putMember(String tenantId, String projectId, String principalId, ProjectMemberRecord record, long now) {
        if (ttlMillis <= 0L) {
            return;
        }
        boundSize(memberCache);
        memberCache.put(memberKey(tenantId, projectId, principalId),
                new CacheEntry<ProjectMemberRecord>(tenantId, record == null ? null : record.copy(), now + ttlMillis));
    }

    List<ProjectMemberRecord> getPrincipalMemberships(String tenantId, String principalId, long now) {
        if (ttlMillis <= 0L) {
            return null;
        }
        CacheEntry<List<ProjectMemberRecord>> entry = principalMembershipsCache.get(pairKey(tenantId, principalId));
        if (entry == null || now >= entry.expiresAtEpochMs) {
            return null;
        }
        return copyMemberList(entry.value);
    }

    void putPrincipalMemberships(String tenantId, String principalId, List<ProjectMemberRecord> list, long now) {
        if (ttlMillis <= 0L) {
            return;
        }
        boundSize(principalMembershipsCache);
        principalMembershipsCache.put(pairKey(tenantId, principalId),
                new CacheEntry<List<ProjectMemberRecord>>(tenantId, copyMemberList(list), now + ttlMillis));
    }

    List<ProjectDeviceBindingRecord> getNodeDevices(String tenantId, String nodeId, long now) {
        if (ttlMillis <= 0L) {
            return null;
        }
        CacheEntry<List<ProjectDeviceBindingRecord>> entry = nodeDevicesCache.get(pairKey(tenantId, nodeId));
        if (entry == null || now >= entry.expiresAtEpochMs) {
            return null;
        }
        return copyDeviceList(entry.value);
    }

    void putNodeDevices(String tenantId, String nodeId, List<ProjectDeviceBindingRecord> list, long now) {
        if (ttlMillis <= 0L) {
            return;
        }
        boundSize(nodeDevicesCache);
        nodeDevicesCache.put(pairKey(tenantId, nodeId),
                new CacheEntry<List<ProjectDeviceBindingRecord>>(tenantId, copyDeviceList(list), now + ttlMillis));
    }

    CacheHit<Boolean> getDeviceBlocked(String tenantId, String nodeId, String projectId, long now) {
        if (ttlMillis <= 0L) {
            return null;
        }
        CacheEntry<Boolean> entry = deviceBlockedCache.get(deviceBlockKey(tenantId, nodeId, projectId));
        if (entry == null || now >= entry.expiresAtEpochMs) {
            return null;
        }
        return new CacheHit<Boolean>(entry.value);
    }

    void putDeviceBlocked(String tenantId, String nodeId, String projectId, boolean blocked, long now) {
        if (ttlMillis <= 0L) {
            return;
        }
        boundSize(deviceBlockedCache);
        deviceBlockedCache.put(deviceBlockKey(tenantId, nodeId, projectId),
                new CacheEntry<Boolean>(tenantId, Boolean.valueOf(blocked), now + ttlMillis));
    }

    void invalidateTenant(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        evictByTenant(memberCache, normTenant);
        evictByTenant(principalMembershipsCache, normTenant);
        evictByTenant(nodeDevicesCache, normTenant);
        evictByTenant(deviceBlockedCache, normTenant);
    }

    void invalidateAll() {
        memberCache.clear();
        principalMembershipsCache.clear();
        nodeDevicesCache.clear();
        deviceBlockedCache.clear();
    }

    private static <T> void evictByTenant(ConcurrentHashMap<String, CacheEntry<T>> map, String tenantId) {
        Iterator<Map.Entry<String, CacheEntry<T>>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, CacheEntry<T>> e = it.next();
            CacheEntry<T> v = e.getValue();
            if (v == null || tenantId.equals(v.tenantId)) {
                it.remove();
            }
        }
    }

    private static void boundSize(ConcurrentHashMap<?, ?> map) {
        if (map.size() >= MAX_ENTRIES) {
            map.clear();
        }
    }

    private static String memberKey(String tenantId, String projectId, String principalId) {
        return tenantId + '\0' + projectId + '\0' + principalId;
    }

    private static String pairKey(String tenantId, String id) {
        return tenantId + '\0' + id;
    }

    private static String deviceBlockKey(String tenantId, String nodeId, String projectId) {
        return tenantId + '\0' + nodeId + '\0' + (projectId == null ? "" : projectId);
    }

    private static List<ProjectMemberRecord> copyMemberList(List<ProjectMemberRecord> src) {
        if (src == null || src.isEmpty()) {
            return Collections.emptyList();
        }
        List<ProjectMemberRecord> out = new ArrayList<ProjectMemberRecord>(src.size());
        for (ProjectMemberRecord r : src) {
            if (r != null) {
                out.add(r.copy());
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static List<ProjectDeviceBindingRecord> copyDeviceList(List<ProjectDeviceBindingRecord> src) {
        if (src == null || src.isEmpty()) {
            return Collections.emptyList();
        }
        List<ProjectDeviceBindingRecord> out = new ArrayList<ProjectDeviceBindingRecord>(src.size());
        for (ProjectDeviceBindingRecord r : src) {
            if (r != null) {
                out.add(r.copy());
            }
        }
        return Collections.unmodifiableList(out);
    }

    static final class CacheHit<T> {
        final T value;

        CacheHit(T value) {
            this.value = value;
        }
    }

    private static final class CacheEntry<T> {
        final String tenantId;
        final T value;
        final long expiresAtEpochMs;

        CacheEntry(String tenantId, T value, long expiresAtEpochMs) {
            this.tenantId = tenantId;
            this.value = value;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }
}
