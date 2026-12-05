package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Strictly per-tenant access token cache with early-refresh window and zero cross-tenant sharing.
 */
public final class TenantAccessTokenCache {

    private final ConcurrentHashMap<String, CachedToken> tokens = new ConcurrentHashMap<String, CachedToken>();
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<String, Object>();
    private final LongSupplier clockMs;

    public TenantAccessTokenCache() {
        this(System::currentTimeMillis);
    }

    public TenantAccessTokenCache(LongSupplier clockMs) {
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    /**
     * Returns a valid cached token for {@code config.getTenantId()}, or fetches a fresh one
     * strictly scoped to that tenant when missing, expired, within the early refresh window,
     * or invalidated by a config scope change.
     */
    public String getOrFetch(TenantDirectoryConfig config, TokenFetcher fetcher) {
        if (config == null) {
            throw new IllegalArgumentException("tenant directory config is required");
        }
        if (fetcher == null) {
            throw new IllegalArgumentException("token fetcher is required");
        }
        String tenantId = TenantContext.normalizeTenantId(config.getTenantId());
        String fingerprint = config.tokenScopeFingerprint();
        long leadMs = config.getTokenRefreshLeadSeconds() * 1000L;
        long now = clockMs.getAsLong();

        CachedToken current = tokens.get(tenantId);
        if (current != null && current.isUsable(fingerprint, now, leadMs)) {
            return current.token;
        }

        Object lock = locks.computeIfAbsent(tenantId, k -> new Object());
        synchronized (lock) {
            now = clockMs.getAsLong();
            current = tokens.get(tenantId);
            if (current != null && current.isUsable(fingerprint, now, leadMs)) {
                return current.token;
            }
            FetchedToken fetched = fetcher.fetch(config);
            if (fetched == null || fetched.getToken() == null || fetched.getToken().trim().isEmpty()) {
                throw new DirectorySyncException(
                        DirectorySyncException.ERROR_AUTH_FAILED,
                        tenantId,
                        0,
                        "enterprise platform returned empty access token for tenant '" + tenantId + "'");
            }
            long ttlMs = Math.max(1L, fetched.getExpiresInSeconds()) * 1000L;
            long fetchedNow = clockMs.getAsLong();
            long expiresAt = fetchedNow + ttlMs;
            CachedToken next = new CachedToken(fetched.getToken().trim(), fingerprint, expiresAt, ttlMs);
            tokens.put(tenantId, next);
            return next.token;
        }
    }

    /** Invalidates the cached token for {@code tenantId} only. */
    public void invalidate(String tenantId) {
        if (tenantId == null || tenantId.trim().isEmpty()) {
            return;
        }
        tokens.remove(TenantContext.normalizeTenantId(tenantId));
    }

    /** Clears all cached tenant tokens. */
    public void clear() {
        tokens.clear();
    }

    /** Returns true if a token entry is currently held for {@code tenantId} (for diagnostics/tests). */
    public boolean hasCachedToken(String tenantId) {
        if (tenantId == null || tenantId.trim().isEmpty()) {
            return false;
        }
        return tokens.containsKey(TenantContext.normalizeTenantId(tenantId));
    }

    public interface TokenFetcher {
        FetchedToken fetch(TenantDirectoryConfig config);
    }

    public static final class FetchedToken {
        private final String token;
        private final long expiresInSeconds;

        public FetchedToken(String token, long expiresInSeconds) {
            this.token = token;
            this.expiresInSeconds = expiresInSeconds;
        }

        public String getToken() {
            return token;
        }

        public long getExpiresInSeconds() {
            return expiresInSeconds;
        }

        @Override
        public String toString() {
            return "FetchedToken{redacted, expiresInSeconds=" + expiresInSeconds + "}";
        }
    }

    private static final class CachedToken {
        private final String token;
        private final String fingerprint;
        private final long expiresAtEpochMs;
        private final long totalTtlMs;

        private CachedToken(String token, String fingerprint, long expiresAtEpochMs, long totalTtlMs) {
            this.token = token;
            this.fingerprint = fingerprint;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.totalTtlMs = totalTtlMs;
        }

        private boolean isUsable(String expectedFingerprint, long nowMs, long refreshLeadMs) {
            if (!fingerprint.equals(expectedFingerprint) || nowMs >= expiresAtEpochMs) {
                return false;
            }
            long effectiveLeadMs = Math.min(Math.max(refreshLeadMs, 0L), totalTtlMs / 2L);
            return nowMs < (expiresAtEpochMs - effectiveLeadMs);
        }
    }
}
