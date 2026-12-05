package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.Objects;

/**
 * Immutable per-tenant configuration and credential binding for read-only enterprise directory sync.
 *
 * <p>Each tenant binds its own provider type, app/corp credentials, API base URL, pagination bounds,
 * and privacy/PII policy. Secrets are never included in {@link #toString()} or exception messages.</p>
 */
public final class TenantDirectoryConfig {

    public static final long DEFAULT_SYNC_INTERVAL_SECONDS = 300L;
    public static final long DEFAULT_CACHE_TTL_SECONDS = 900L;
    public static final int DEFAULT_MAX_PAGES = 500;
    public static final int DEFAULT_MAX_RETRIES = 3;
    public static final long DEFAULT_INITIAL_BACKOFF_MS = 200L;
    public static final long DEFAULT_TOKEN_REFRESH_LEAD_SECONDS = 300L;

    private final String tenantId;
    private final DirectoryProviderType providerType;
    private final String appIdOrCorpId;
    private final String appSecretEnvRef;
    private final SecretSupplier secretSupplier;
    private final String rootDepartmentId;
    private final String apiBaseUrl;
    private final long syncIntervalSeconds;
    private final long cacheTtlSeconds;
    private final boolean includeOptionalEmail;
    private final int maxPages;
    private final int maxRetries;
    private final long initialBackoffMs;
    private final long tokenRefreshLeadSeconds;
    private final boolean weComUseListIdFallback;

    private TenantDirectoryConfig(Builder builder) {
        this.tenantId = TenantContext.normalizeTenantId(builder.tenantId);
        if (builder.providerType == null) {
            throw new IllegalArgumentException("providerType is required");
        }
        this.providerType = builder.providerType;
        this.appIdOrCorpId = requireText(builder.appIdOrCorpId, "appIdOrCorpId");
        this.appSecretEnvRef = trimToNull(builder.appSecretEnvRef);
        this.secretSupplier = builder.secretSupplier;
        if (this.appSecretEnvRef == null && this.secretSupplier == null) {
            throw new IllegalArgumentException("either appSecretEnvRef or secretSupplier must be configured");
        }
        String root = trimToNull(builder.rootDepartmentId);
        this.rootDepartmentId = root == null ? providerType.getDefaultRootDepartmentId() : root;
        String base = trimToNull(builder.apiBaseUrl);
        this.apiBaseUrl = stripTrailingSlashes(base == null ? providerType.getDefaultApiBaseUrl() : base);
        if (builder.syncIntervalSeconds < 0L) {
            throw new IllegalArgumentException("syncIntervalSeconds must be >= 0");
        }
        this.syncIntervalSeconds = builder.syncIntervalSeconds;
        if (builder.cacheTtlSeconds <= 0L) {
            throw new IllegalArgumentException("cacheTtlSeconds must be > 0");
        }
        this.cacheTtlSeconds = builder.cacheTtlSeconds;
        this.includeOptionalEmail = builder.includeOptionalEmail;
        if (builder.maxPages <= 0) {
            throw new IllegalArgumentException("maxPages must be >= 1");
        }
        this.maxPages = builder.maxPages;
        if (builder.maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must be >= 0");
        }
        this.maxRetries = builder.maxRetries;
        if (builder.initialBackoffMs < 0L) {
            throw new IllegalArgumentException("initialBackoffMs must be >= 0");
        }
        this.initialBackoffMs = builder.initialBackoffMs;
        if (builder.tokenRefreshLeadSeconds < 0L) {
            throw new IllegalArgumentException("tokenRefreshLeadSeconds must be >= 0");
        }
        this.tokenRefreshLeadSeconds = builder.tokenRefreshLeadSeconds;
        this.weComUseListIdFallback = builder.weComUseListIdFallback;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getTenantId() {
        return tenantId;
    }

    public DirectoryProviderType getProviderType() {
        return providerType;
    }

    public String getAppIdOrCorpId() {
        return appIdOrCorpId;
    }

    public String getAppSecretEnvRef() {
        return appSecretEnvRef;
    }

    public SecretSupplier getSecretSupplier() {
        return secretSupplier;
    }

    public String getRootDepartmentId() {
        return rootDepartmentId;
    }

    public String getApiBaseUrl() {
        return apiBaseUrl;
    }

    public long getSyncIntervalSeconds() {
        return syncIntervalSeconds;
    }

    public long getCacheTtlSeconds() {
        return cacheTtlSeconds;
    }

    public boolean isIncludeOptionalEmail() {
        return includeOptionalEmail;
    }

    public int getMaxPages() {
        return maxPages;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public long getInitialBackoffMs() {
        return initialBackoffMs;
    }

    public long getTokenRefreshLeadSeconds() {
        return tokenRefreshLeadSeconds;
    }

    public boolean isWeComUseListIdFallback() {
        return weComUseListIdFallback;
    }

    /**
     * Resolves the tenant's application secret from {@link #secretSupplier} or environment variable.
     * Fails closed with {@link DirectorySyncException} without leaking secret values.
     */
    public String resolveAppSecret() {
        String raw = secretSupplier != null
                ? secretSupplier.resolveSecret()
                : System.getenv(appSecretEnvRef);
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            String source = secretSupplier != null
                    ? "secretSupplier"
                    : "env:" + appSecretEnvRef;
            throw new DirectorySyncException(
                    DirectorySyncException.ERROR_SECRET_MISSING,
                    tenantId,
                    0,
                    "directory application secret is missing for tenant '" + tenantId + "' (" + source + ")");
        }
        return trimmed;
    }

    /** Stable non-secret scope fingerprint for token cache invalidation when config changes. */
    String tokenScopeFingerprint() {
        return providerType.getId() + "|" + appIdOrCorpId + "|" + apiBaseUrl;
    }

    @Override
    public String toString() {
        return "TenantDirectoryConfig{tenantId='" + tenantId
                + "', providerType=" + providerType
                + ", appIdOrCorpId='" + appIdOrCorpId
                + "', rootDepartmentId='" + rootDepartmentId
                + "', apiBaseUrl='" + apiBaseUrl
                + "', syncIntervalSeconds=" + syncIntervalSeconds
                + ", cacheTtlSeconds=" + cacheTtlSeconds
                + ", includeOptionalEmail=" + includeOptionalEmail
                + ", maxPages=" + maxPages
                + ", maxRetries=" + maxRetries + "}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof TenantDirectoryConfig)) {
            return false;
        }
        TenantDirectoryConfig that = (TenantDirectoryConfig) o;
        return syncIntervalSeconds == that.syncIntervalSeconds
                && cacheTtlSeconds == that.cacheTtlSeconds
                && includeOptionalEmail == that.includeOptionalEmail
                && maxPages == that.maxPages
                && maxRetries == that.maxRetries
                && initialBackoffMs == that.initialBackoffMs
                && tokenRefreshLeadSeconds == that.tokenRefreshLeadSeconds
                && weComUseListIdFallback == that.weComUseListIdFallback
                && Objects.equals(tenantId, that.tenantId)
                && providerType == that.providerType
                && Objects.equals(appIdOrCorpId, that.appIdOrCorpId)
                && Objects.equals(appSecretEnvRef, that.appSecretEnvRef)
                && Objects.equals(rootDepartmentId, that.rootDepartmentId)
                && Objects.equals(apiBaseUrl, that.apiBaseUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, providerType, appIdOrCorpId, appSecretEnvRef, rootDepartmentId,
                apiBaseUrl, syncIntervalSeconds, cacheTtlSeconds, includeOptionalEmail,
                maxPages, maxRetries, initialBackoffMs, tokenRefreshLeadSeconds, weComUseListIdFallback);
    }

    private static String requireText(String value, String field) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 1 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }

    public static final class Builder {
        private String tenantId;
        private DirectoryProviderType providerType;
        private String appIdOrCorpId;
        private String appSecretEnvRef;
        private SecretSupplier secretSupplier;
        private String rootDepartmentId;
        private String apiBaseUrl;
        private long syncIntervalSeconds = DEFAULT_SYNC_INTERVAL_SECONDS;
        private long cacheTtlSeconds = DEFAULT_CACHE_TTL_SECONDS;
        private boolean includeOptionalEmail = false;
        private int maxPages = DEFAULT_MAX_PAGES;
        private int maxRetries = DEFAULT_MAX_RETRIES;
        private long initialBackoffMs = DEFAULT_INITIAL_BACKOFF_MS;
        private long tokenRefreshLeadSeconds = DEFAULT_TOKEN_REFRESH_LEAD_SECONDS;
        private boolean weComUseListIdFallback = true;

        private Builder() {
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder providerType(DirectoryProviderType providerType) {
            this.providerType = providerType;
            return this;
        }

        public Builder appIdOrCorpId(String appIdOrCorpId) {
            this.appIdOrCorpId = appIdOrCorpId;
            return this;
        }

        public Builder appSecretEnvRef(String appSecretEnvRef) {
            this.appSecretEnvRef = appSecretEnvRef;
            return this;
        }

        public Builder secretSupplier(SecretSupplier secretSupplier) {
            this.secretSupplier = secretSupplier;
            return this;
        }

        public Builder rootDepartmentId(String rootDepartmentId) {
            this.rootDepartmentId = rootDepartmentId;
            return this;
        }

        public Builder apiBaseUrl(String apiBaseUrl) {
            this.apiBaseUrl = apiBaseUrl;
            return this;
        }

        public Builder syncIntervalSeconds(long syncIntervalSeconds) {
            this.syncIntervalSeconds = syncIntervalSeconds;
            return this;
        }

        public Builder cacheTtlSeconds(long cacheTtlSeconds) {
            this.cacheTtlSeconds = cacheTtlSeconds;
            return this;
        }

        public Builder includeOptionalEmail(boolean includeOptionalEmail) {
            this.includeOptionalEmail = includeOptionalEmail;
            return this;
        }

        public Builder maxPages(int maxPages) {
            this.maxPages = maxPages;
            return this;
        }

        public Builder maxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
            return this;
        }

        public Builder initialBackoffMs(long initialBackoffMs) {
            this.initialBackoffMs = initialBackoffMs;
            return this;
        }

        public Builder tokenRefreshLeadSeconds(long tokenRefreshLeadSeconds) {
            this.tokenRefreshLeadSeconds = tokenRefreshLeadSeconds;
            return this;
        }

        public Builder weComUseListIdFallback(boolean weComUseListIdFallback) {
            this.weComUseListIdFallback = weComUseListIdFallback;
            return this;
        }

        public TenantDirectoryConfig build() {
            return new TenantDirectoryConfig(this);
        }
    }
}
