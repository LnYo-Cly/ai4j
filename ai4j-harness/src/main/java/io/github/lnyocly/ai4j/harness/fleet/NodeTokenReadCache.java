package io.github.lnyocly.ai4j.harness.fleet;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded short-TTL L1 read cache for {@link JdbcNodeOnboardingStore#authenticateNodeToken} and
 * {@link JdbcNodeOnboardingStore#getNode}, keeping edge claim/heartbeat auth sub-millisecond
 * while immediately evicting on any local or cross-replica node lifecycle change.
 */
final class NodeTokenReadCache {

    static final long DEFAULT_TTL_MILLIS = 2_000L;
    private static final int MAX_ENTRIES = 16_384;

    private final long ttlMillis;
    private final ConcurrentHashMap<String, CachedNode> cache = new ConcurrentHashMap<String, CachedNode>();

    NodeTokenReadCache() {
        this(DEFAULT_TTL_MILLIS);
    }

    NodeTokenReadCache(long ttlMillis) {
        this.ttlMillis = Math.max(0L, ttlMillis);
    }

    CachedNode get(String tenantId, String nodeId, long now) {
        if (ttlMillis <= 0L) {
            return null;
        }
        CachedNode entry = cache.get(key(tenantId, nodeId));
        if (entry == null || now >= entry.expiresAtEpochMs) {
            return null;
        }
        return entry;
    }

    void put(String tenantId, String nodeId, FleetNodeRecord record, String credentialTokenHash, long now) {
        if (ttlMillis <= 0L || record == null) {
            return;
        }
        if (cache.size() >= MAX_ENTRIES) {
            cache.clear();
        }
        cache.put(key(tenantId, nodeId), new CachedNode(tenantId, record.copy(), credentialTokenHash, now + ttlMillis));
    }

    void invalidateNode(String tenantId, String nodeId) {
        cache.remove(key(TenantContext.normalizeTenantId(tenantId), nodeId));
    }

    void invalidateTenant(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        Iterator<Map.Entry<String, CachedNode>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            CachedNode val = it.next().getValue();
            if (val == null || normTenant.equals(val.tenantId)) {
                it.remove();
            }
        }
    }

    static AuthPrincipal verifyNodeToken(String activeTenant,
                                         String normNodeId,
                                         FleetNodeRecord record,
                                         String rowTokenHash,
                                         String presentedHash,
                                         boolean allowDraining,
                                         long now) {
        if (record == null) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "fleet node not found in tenant '" + activeTenant + "': " + normNodeId);
        }
        FleetNodeStatus status = record.getStatus();
        if (status == FleetNodeStatus.REVOKED || status == FleetNodeStatus.UNREGISTERED) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_TOKEN_REVOKED,
                    "fleet node token has been revoked (" + status + "): " + normNodeId);
        }
        if (status == FleetNodeStatus.PENDING_APPROVAL) {
            throw new HarnessAuthorizationException(
                    JdbcNodeOnboardingStore.ERROR_NODE_PENDING_APPROVAL,
                    "fleet node is pending admin approval: " + normNodeId);
        }
        if (status == FleetNodeStatus.DRAINING && !allowDraining) {
            throw new HarnessAuthorizationException(
                    JdbcNodeOnboardingStore.ERROR_NODE_DRAINING,
                    "fleet node is draining and cannot accept new claims: " + normNodeId);
        }
        if (status != FleetNodeStatus.ACTIVE && !(allowDraining && status == FleetNodeStatus.DRAINING)) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "fleet node is not active (" + status + "): " + normNodeId);
        }
        String storedHash = HarnessSupport.trimToNull(rowTokenHash);
        if (storedHash == null) {
            storedHash = HarnessSupport.trimToNull(record.getCredentialTokenHash());
        }
        if (storedHash == null || !MessageDigest.isEqual(
                storedHash.getBytes(StandardCharsets.UTF_8),
                presentedHash.getBytes(StandardCharsets.UTF_8))) {
            throw new HarnessAuthorizationException(
                    HarnessAuthorizationException.ERROR_INVALID_TOKEN,
                    "invalid credential token for node: " + normNodeId);
        }
        return AuthPrincipal.builder()
                .principalId("node:" + normNodeId)
                .tenantId(activeTenant)
                .displayName(record.getDisplayName())
                .nodeId(normNodeId)
                .authProvider("node-token")
                .role(TenantRole.WORKER_NODE)
                .authenticatedAtEpochMs(now)
                .build();
    }

    private static String key(String tenantId, String nodeId) {
        return tenantId + '\0' + nodeId;
    }

    static final class CachedNode {
        final String tenantId;
        final FleetNodeRecord record;
        final String credentialTokenHash;
        final long expiresAtEpochMs;

        CachedNode(String tenantId, FleetNodeRecord record, String credentialTokenHash, long expiresAtEpochMs) {
            this.tenantId = tenantId;
            this.record = record;
            this.credentialTokenHash = credentialTokenHash;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }
}
