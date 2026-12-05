package io.github.lnyocly.ai4j.harness.auth;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Backend-advertised authentication capability descriptor used by Control Plane
 * {@code /api/auth/methods} and Studio unified login shells (Desktop GUI &amp; OpenTUI).
 */
public final class AuthCapabilityManifest {

    public enum AuthMode {
        LOCAL_SINGLE_OWNER,
        PASSWORD_TOKEN,
        OIDC_SSO,
        NODE_TOKEN
    }

    private final String providerId;
    private final String displayName;
    private final AuthMode authMode;
    private final boolean loginSupported;
    private final boolean logoutSupported;
    private final boolean tokenRevocationSupported;
    private final boolean directorySupported;
    private final boolean multiTenantSupported;
    private final String interactiveLoginUrl;
    private final String issuer;
    private final List<String> loginFields;
    private final Map<String, Object> metadata;

    private AuthCapabilityManifest(Builder builder) {
        this.providerId = requireText(builder.providerId, "providerId");
        this.displayName = trimToNull(builder.displayName) == null ? this.providerId : builder.displayName.trim();
        this.authMode = builder.authMode == null ? AuthMode.LOCAL_SINGLE_OWNER : builder.authMode;
        this.loginSupported = builder.loginSupported;
        this.logoutSupported = builder.logoutSupported;
        this.tokenRevocationSupported = builder.tokenRevocationSupported;
        this.directorySupported = builder.directorySupported;
        this.multiTenantSupported = builder.multiTenantSupported;
        this.interactiveLoginUrl = trimToNull(builder.interactiveLoginUrl);
        this.issuer = trimToNull(builder.issuer);
        List<String> fields = new ArrayList<String>();
        if (builder.loginFields != null) {
            for (String field : builder.loginFields) {
                String trimmed = trimToNull(field);
                if (trimmed != null) {
                    fields.add(trimmed);
                }
            }
        }
        this.loginFields = Collections.unmodifiableList(fields);
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        if (builder.metadata != null) {
            copy.putAll(builder.metadata);
        }
        this.metadata = Collections.unmodifiableMap(copy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getProviderId() {
        return providerId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public AuthMode getAuthMode() {
        return authMode;
    }

    public boolean isLoginSupported() {
        return loginSupported;
    }

    public boolean isLogoutSupported() {
        return logoutSupported;
    }

    public boolean isTokenRevocationSupported() {
        return tokenRevocationSupported;
    }

    public boolean isDirectorySupported() {
        return directorySupported;
    }

    public boolean isMultiTenantSupported() {
        return multiTenantSupported;
    }

    public String getInteractiveLoginUrl() {
        return interactiveLoginUrl;
    }

    public String getIssuer() {
        return issuer;
    }

    public List<String> getLoginFields() {
        return loginFields;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AuthCapabilityManifest)) {
            return false;
        }
        AuthCapabilityManifest that = (AuthCapabilityManifest) o;
        return loginSupported == that.loginSupported
                && logoutSupported == that.logoutSupported
                && tokenRevocationSupported == that.tokenRevocationSupported
                && directorySupported == that.directorySupported
                && multiTenantSupported == that.multiTenantSupported
                && Objects.equals(providerId, that.providerId)
                && Objects.equals(displayName, that.displayName)
                && authMode == that.authMode
                && Objects.equals(interactiveLoginUrl, that.interactiveLoginUrl)
                && Objects.equals(issuer, that.issuer)
                && Objects.equals(loginFields, that.loginFields)
                && Objects.equals(metadata, that.metadata);
    }

    @Override
    public int hashCode() {
        return Objects.hash(providerId, displayName, authMode, loginSupported, logoutSupported,
                tokenRevocationSupported, directorySupported, multiTenantSupported,
                interactiveLoginUrl, issuer, loginFields, metadata);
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

    public static final class Builder {
        private String providerId;
        private String displayName;
        private AuthMode authMode;
        private boolean loginSupported;
        private boolean logoutSupported;
        private boolean tokenRevocationSupported;
        private boolean directorySupported;
        private boolean multiTenantSupported;
        private String interactiveLoginUrl;
        private String issuer;
        private final List<String> loginFields = new ArrayList<String>();
        private final Map<String, Object> metadata = new LinkedHashMap<String, Object>();

        private Builder() {
        }

        public Builder providerId(String providerId) {
            this.providerId = providerId;
            return this;
        }

        public Builder displayName(String displayName) {
            this.displayName = displayName;
            return this;
        }

        public Builder authMode(AuthMode authMode) {
            this.authMode = authMode;
            return this;
        }

        public Builder loginSupported(boolean loginSupported) {
            this.loginSupported = loginSupported;
            return this;
        }

        public Builder logoutSupported(boolean logoutSupported) {
            this.logoutSupported = logoutSupported;
            return this;
        }

        public Builder tokenRevocationSupported(boolean tokenRevocationSupported) {
            this.tokenRevocationSupported = tokenRevocationSupported;
            return this;
        }

        public Builder directorySupported(boolean directorySupported) {
            this.directorySupported = directorySupported;
            return this;
        }

        public Builder multiTenantSupported(boolean multiTenantSupported) {
            this.multiTenantSupported = multiTenantSupported;
            return this;
        }

        public Builder interactiveLoginUrl(String interactiveLoginUrl) {
            this.interactiveLoginUrl = interactiveLoginUrl;
            return this;
        }

        public Builder issuer(String issuer) {
            this.issuer = issuer;
            return this;
        }

        public Builder loginField(String field) {
            String trimmed = trimToNull(field);
            if (trimmed != null) {
                this.loginFields.add(trimmed);
            }
            return this;
        }

        public Builder loginFields(Collection<String> fields) {
            this.loginFields.clear();
            if (fields != null) {
                for (String field : fields) {
                    loginField(field);
                }
            }
            return this;
        }

        public Builder metadata(String key, Object value) {
            if (key != null && !key.trim().isEmpty()) {
                this.metadata.put(key.trim(), value);
            }
            return this;
        }

        public Builder metadata(Map<String, Object> values) {
            this.metadata.clear();
            if (values != null) {
                this.metadata.putAll(values);
            }
            return this;
        }

        public AuthCapabilityManifest build() {
            return new AuthCapabilityManifest(this);
        }
    }
}
