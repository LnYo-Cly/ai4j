package io.github.lnyocly.ai4j.plugin.auth.oidc;

import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Configuration for the pure Java 8 {@code auth-oidc} enterprise SSO/OAuth2 JWT plugin.
 */
public final class OidcAuthConfig {

    public static final long DEFAULT_JWKS_CACHE_TTL_MILLIS = 5L * 60L * 1000L;
    public static final long DEFAULT_CLOCK_SKEW_SECONDS = 60L;

    private final String issuer;
    private final String audience;
    private final String discoveryUri;
    private final String jwksUri;
    private final String authorizationEndpoint;
    private final String staticJwksJson;
    private final String hs256Secret;
    private final long jwksCacheTtlMillis;
    private final long clockSkewSeconds;
    private final String subjectClaim;
    private final String tenantClaim;
    private final String defaultTenantId;
    private final String departmentIdClaim;
    private final String departmentNameClaim;
    private final String departmentPathClaim;
    private final String rolesClaim;
    private final String displayNameClaim;
    private final String emailClaim;
    private final Map<String, TenantRole> roleMapping;
    private final OidcHttpFetcher httpFetcher;
    private final LongSupplier clock;

    private OidcAuthConfig(Builder builder) {
        this.issuer = trimToNull(builder.issuer);
        this.audience = trimToNull(builder.audience);
        this.discoveryUri = trimToNull(builder.discoveryUri);
        this.jwksUri = trimToNull(builder.jwksUri);
        this.authorizationEndpoint = trimToNull(builder.authorizationEndpoint);
        this.staticJwksJson = trimToNull(builder.staticJwksJson);
        this.hs256Secret = builder.hs256Secret == null || builder.hs256Secret.isEmpty() ? null : builder.hs256Secret;
        this.jwksCacheTtlMillis = builder.jwksCacheTtlMillis > 0L
                ? builder.jwksCacheTtlMillis : DEFAULT_JWKS_CACHE_TTL_MILLIS;
        this.clockSkewSeconds = Math.max(0L, builder.clockSkewSeconds);
        this.subjectClaim = defaultString(builder.subjectClaim, "sub");
        this.tenantClaim = defaultString(builder.tenantClaim, "tenant_id");
        this.defaultTenantId = trimToNull(builder.defaultTenantId) == null
                ? null : TenantContext.normalizeTenantId(builder.defaultTenantId);
        this.departmentIdClaim = defaultString(builder.departmentIdClaim, "department_id");
        this.departmentNameClaim = defaultString(builder.departmentNameClaim, "department_name");
        this.departmentPathClaim = defaultString(builder.departmentPathClaim, "department_path");
        this.rolesClaim = defaultString(builder.rolesClaim, "roles");
        this.displayNameClaim = defaultString(builder.displayNameClaim, "name");
        this.emailClaim = defaultString(builder.emailClaim, "email");
        Map<String, TenantRole> normalizedMapping = new LinkedHashMap<String, TenantRole>();
        for (Map.Entry<String, TenantRole> entry : builder.roleMapping.entrySet()) {
            String key = trimToNull(entry.getKey());
            if (key != null && entry.getValue() != null) {
                normalizedMapping.put(key.toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        this.roleMapping = Collections.unmodifiableMap(normalizedMapping);
        this.httpFetcher = builder.httpFetcher == null ? new OidcHttpFetcher.JdkDefault() : builder.httpFetcher;
        this.clock = builder.clock == null ? System::currentTimeMillis : builder.clock;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getIssuer() {
        return issuer;
    }

    public String getAudience() {
        return audience;
    }

    public String getDiscoveryUri() {
        return discoveryUri;
    }

    public String getJwksUri() {
        return jwksUri;
    }

    public String getAuthorizationEndpoint() {
        return authorizationEndpoint;
    }

    public String getStaticJwksJson() {
        return staticJwksJson;
    }

    public String getHs256Secret() {
        return hs256Secret;
    }

    public long getJwksCacheTtlMillis() {
        return jwksCacheTtlMillis;
    }

    public long getClockSkewSeconds() {
        return clockSkewSeconds;
    }

    public String getSubjectClaim() {
        return subjectClaim;
    }

    public String getTenantClaim() {
        return tenantClaim;
    }

    public String getDefaultTenantId() {
        return defaultTenantId;
    }

    public String getDepartmentIdClaim() {
        return departmentIdClaim;
    }

    public String getDepartmentNameClaim() {
        return departmentNameClaim;
    }

    public String getDepartmentPathClaim() {
        return departmentPathClaim;
    }

    public String getRolesClaim() {
        return rolesClaim;
    }

    public String getDisplayNameClaim() {
        return displayNameClaim;
    }

    public String getEmailClaim() {
        return emailClaim;
    }

    public Map<String, TenantRole> getRoleMapping() {
        return roleMapping;
    }

    public OidcHttpFetcher getHttpFetcher() {
        return httpFetcher;
    }

    public LongSupplier getClock() {
        return clock;
    }

    @Override
    public String toString() {
        return "OidcAuthConfig{issuer='" + issuer + "', audience='" + audience
                + "', discoveryUri='" + discoveryUri + "', jwksUri='" + jwksUri
                + "', hs256Enabled=" + (hs256Secret != null) + "}";
    }

    private static String defaultString(String value, String fallback) {
        String trimmed = trimToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {
        private String issuer;
        private String audience;
        private String discoveryUri;
        private String jwksUri;
        private String authorizationEndpoint;
        private String staticJwksJson;
        private String hs256Secret;
        private long jwksCacheTtlMillis = DEFAULT_JWKS_CACHE_TTL_MILLIS;
        private long clockSkewSeconds = DEFAULT_CLOCK_SKEW_SECONDS;
        private String subjectClaim = "sub";
        private String tenantClaim = "tenant_id";
        private String defaultTenantId;
        private String departmentIdClaim = "department_id";
        private String departmentNameClaim = "department_name";
        private String departmentPathClaim = "department_path";
        private String rolesClaim = "roles";
        private String displayNameClaim = "name";
        private String emailClaim = "email";
        private final Map<String, TenantRole> roleMapping = new LinkedHashMap<String, TenantRole>();
        private OidcHttpFetcher httpFetcher;
        private LongSupplier clock;

        private Builder() {
        }

        public Builder issuer(String issuer) {
            this.issuer = issuer;
            return this;
        }

        public Builder audience(String audience) {
            this.audience = audience;
            return this;
        }

        public Builder discoveryUri(String discoveryUri) {
            this.discoveryUri = discoveryUri;
            return this;
        }

        public Builder jwksUri(String jwksUri) {
            this.jwksUri = jwksUri;
            return this;
        }

        public Builder authorizationEndpoint(String authorizationEndpoint) {
            this.authorizationEndpoint = authorizationEndpoint;
            return this;
        }

        public Builder staticJwksJson(String staticJwksJson) {
            this.staticJwksJson = staticJwksJson;
            return this;
        }

        public Builder hs256Secret(String hs256Secret) {
            this.hs256Secret = hs256Secret;
            return this;
        }

        public Builder jwksCacheTtlMillis(long jwksCacheTtlMillis) {
            this.jwksCacheTtlMillis = jwksCacheTtlMillis;
            return this;
        }

        public Builder clockSkewSeconds(long clockSkewSeconds) {
            this.clockSkewSeconds = clockSkewSeconds;
            return this;
        }

        public Builder subjectClaim(String subjectClaim) {
            this.subjectClaim = subjectClaim;
            return this;
        }

        public Builder tenantClaim(String tenantClaim) {
            this.tenantClaim = tenantClaim;
            return this;
        }

        public Builder defaultTenantId(String defaultTenantId) {
            this.defaultTenantId = defaultTenantId;
            return this;
        }

        public Builder departmentIdClaim(String departmentIdClaim) {
            this.departmentIdClaim = departmentIdClaim;
            return this;
        }

        public Builder departmentNameClaim(String departmentNameClaim) {
            this.departmentNameClaim = departmentNameClaim;
            return this;
        }

        public Builder departmentPathClaim(String departmentPathClaim) {
            this.departmentPathClaim = departmentPathClaim;
            return this;
        }

        public Builder rolesClaim(String rolesClaim) {
            this.rolesClaim = rolesClaim;
            return this;
        }

        public Builder displayNameClaim(String displayNameClaim) {
            this.displayNameClaim = displayNameClaim;
            return this;
        }

        public Builder emailClaim(String emailClaim) {
            this.emailClaim = emailClaim;
            return this;
        }

        public Builder mapRole(String externalRole, TenantRole harnessRole) {
            if (externalRole != null && harnessRole != null) {
                this.roleMapping.put(externalRole, harnessRole);
            }
            return this;
        }

        public Builder roleMapping(Map<String, TenantRole> mapping) {
            this.roleMapping.clear();
            if (mapping != null) {
                this.roleMapping.putAll(mapping);
            }
            return this;
        }

        public Builder httpFetcher(OidcHttpFetcher httpFetcher) {
            this.httpFetcher = httpFetcher;
            return this;
        }

        public Builder clock(LongSupplier clock) {
            this.clock = clock;
            return this;
        }

        public OidcAuthConfig build() {
            return new OidcAuthConfig(this);
        }
    }
}
