package io.github.lnyocly.ai4j.harness.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authenticated session returned by {@link IdentityProvider#authenticate(AuthCredentials)}.
 * The raw {@code accessToken} is omitted from {@link #toString()}.
 */
public final class AuthSession {

    private final AuthPrincipal principal;
    private final String accessToken;
    private final String tokenType;
    private final String sessionId;
    private final long issuedAtEpochMs;
    private final long expiresAtEpochMs;
    private final Map<String, Object> metadata;

    private AuthSession(Builder builder) {
        if (builder.principal == null) {
            throw new IllegalArgumentException("principal must not be null");
        }
        this.principal = builder.principal;
        this.accessToken = trimToNull(builder.accessToken);
        this.tokenType = trimToNull(builder.tokenType) == null ? "Bearer" : builder.tokenType.trim();
        this.sessionId = trimToNull(builder.sessionId);
        this.issuedAtEpochMs = builder.issuedAtEpochMs;
        this.expiresAtEpochMs = builder.expiresAtEpochMs;
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        if (builder.metadata != null) {
            copy.putAll(builder.metadata);
        }
        this.metadata = Collections.unmodifiableMap(copy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public AuthPrincipal getPrincipal() {
        return principal;
    }

    public String getAccessToken() {
        return accessToken;
    }

    public String getTokenType() {
        return tokenType;
    }

    public String getSessionId() {
        return sessionId;
    }

    public long getIssuedAtEpochMs() {
        return issuedAtEpochMs;
    }

    public long getExpiresAtEpochMs() {
        return expiresAtEpochMs;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }

    @Override
    public String toString() {
        return "AuthSession{principal=" + principal + ", tokenType='" + tokenType
                + "', sessionId='" + sessionId + "', expiresAtEpochMs=" + expiresAtEpochMs + "}";
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {
        private AuthPrincipal principal;
        private String accessToken;
        private String tokenType = "Bearer";
        private String sessionId;
        private long issuedAtEpochMs;
        private long expiresAtEpochMs;
        private final Map<String, Object> metadata = new LinkedHashMap<String, Object>();

        private Builder() {
        }

        public Builder principal(AuthPrincipal principal) {
            this.principal = principal;
            return this;
        }

        public Builder accessToken(String accessToken) {
            this.accessToken = accessToken;
            return this;
        }

        public Builder tokenType(String tokenType) {
            this.tokenType = tokenType;
            return this;
        }

        public Builder sessionId(String sessionId) {
            this.sessionId = sessionId;
            return this;
        }

        public Builder issuedAtEpochMs(long issuedAtEpochMs) {
            this.issuedAtEpochMs = issuedAtEpochMs;
            return this;
        }

        public Builder expiresAtEpochMs(long expiresAtEpochMs) {
            this.expiresAtEpochMs = expiresAtEpochMs;
            return this;
        }

        public Builder metadata(String key, Object value) {
            if (key != null && !key.trim().isEmpty()) {
                this.metadata.put(key.trim(), value);
            }
            return this;
        }

        public Builder metadata(Map<String, Object> metadata) {
            this.metadata.clear();
            if (metadata != null) {
                this.metadata.putAll(metadata);
            }
            return this;
        }

        public AuthSession build() {
            return new AuthSession(this);
        }
    }
}
