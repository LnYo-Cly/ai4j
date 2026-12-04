package io.github.lnyocly.ai4j.harness.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable authentication input passed to {@link IdentityProvider#authenticate(AuthCredentials)}.
 * Sensitive fields ({@code password} and {@code token}) are never rendered by {@link #toString()}.
 */
public final class AuthCredentials {

    public enum Type {
        LOCAL,
        PASSWORD,
        BEARER_TOKEN,
        OIDC_JWT,
        NODE_TOKEN,
        CUSTOM
    }

    private final Type type;
    private final String tenantId;
    private final String username;
    private final String password;
    private final String token;
    private final String deviceId;
    private final Map<String, Object> attributes;

    private AuthCredentials(Builder builder) {
        this.type = builder.type == null ? Type.LOCAL : builder.type;
        this.tenantId = trimToNull(builder.tenantId);
        this.username = trimToNull(builder.username);
        this.password = builder.password;
        this.token = trimToNull(builder.token);
        this.deviceId = trimToNull(builder.deviceId);
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        if (builder.attributes != null) {
            copy.putAll(builder.attributes);
        }
        this.attributes = Collections.unmodifiableMap(copy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static AuthCredentials local() {
        return builder().type(Type.LOCAL).build();
    }

    public static AuthCredentials password(String tenantId, String username, String password) {
        return password(tenantId, username, password, null);
    }

    public static AuthCredentials password(String tenantId, String username, String password, String deviceId) {
        return builder()
                .type(Type.PASSWORD)
                .tenantId(tenantId)
                .username(username)
                .password(password)
                .deviceId(deviceId)
                .build();
    }

    public static AuthCredentials oidcJwt(String jwt) {
        return builder()
                .type(Type.OIDC_JWT)
                .token(jwt)
                .build();
    }

    public static AuthCredentials bearerToken(String token) {
        return builder()
                .type(Type.BEARER_TOKEN)
                .token(token)
                .build();
    }

    public Type getType() {
        return type;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getUsername() {
        return username;
    }

    public String getPassword() {
        return password;
    }

    public String getToken() {
        return token;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    @Override
    public String toString() {
        return "AuthCredentials{type=" + type + ", tenantId='" + tenantId
                + "', username='" + username + "', deviceId='" + deviceId
                + "', hasPassword=" + (password != null && !password.isEmpty())
                + ", hasToken=" + (token != null) + "}";
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {
        private Type type;
        private String tenantId;
        private String username;
        private String password;
        private String token;
        private String deviceId;
        private final Map<String, Object> attributes = new LinkedHashMap<String, Object>();

        private Builder() {
        }

        public Builder type(Type type) {
            this.type = type;
            return this;
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder username(String username) {
            this.username = username;
            return this;
        }

        public Builder password(String password) {
            this.password = password;
            return this;
        }

        public Builder token(String token) {
            this.token = token;
            return this;
        }

        public Builder deviceId(String deviceId) {
            this.deviceId = deviceId;
            return this;
        }

        public Builder attribute(String key, Object value) {
            if (key != null && !key.trim().isEmpty()) {
                this.attributes.put(key.trim(), value);
            }
            return this;
        }

        public Builder attributes(Map<String, Object> attributes) {
            this.attributes.clear();
            if (attributes != null) {
                this.attributes.putAll(attributes);
            }
            return this;
        }

        public AuthCredentials build() {
            return new AuthCredentials(this);
        }
    }
}
