package io.github.lnyocly.ai4j.plugin.auth.satoken;

import cn.dev33.satoken.dao.SaTokenDao;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Configuration for the {@code auth-satoken} plugin (pure Java 8 {@code sa-token-core}, zero Spring).
 */
public final class SaTokenAuthConfig {

    public static final String DEFAULT_LOGIN_TYPE = "ai4j-harness";
    public static final long DEFAULT_TIMEOUT_SECONDS = 86_400L;

    private final String loginType;
    private final long tokenTimeoutSeconds;
    private final long activeTimeoutSeconds;
    private final String tokenStyle;
    private final SaTokenAccountStore accountStore;
    private final List<DepartmentInfo> departments;
    private final SaTokenDao saTokenDao;

    private SaTokenAuthConfig(Builder builder) {
        this.loginType = builder.loginType == null || builder.loginType.trim().isEmpty()
                ? DEFAULT_LOGIN_TYPE : builder.loginType.trim();
        this.tokenTimeoutSeconds = builder.tokenTimeoutSeconds > 0L
                ? builder.tokenTimeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
        this.activeTimeoutSeconds = builder.activeTimeoutSeconds;
        this.tokenStyle = builder.tokenStyle == null || builder.tokenStyle.trim().isEmpty()
                ? "random-64" : builder.tokenStyle.trim();
        this.accountStore = builder.accountStore == null
                ? new InMemorySaTokenAccountStore() : builder.accountStore;
        this.departments = Collections.unmodifiableList(new ArrayList<DepartmentInfo>(builder.departments));
        this.saTokenDao = builder.saTokenDao;
    }

    public static SaTokenAuthConfig defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getLoginType() {
        return loginType;
    }

    public long getTokenTimeoutSeconds() {
        return tokenTimeoutSeconds;
    }

    public long getActiveTimeoutSeconds() {
        return activeTimeoutSeconds;
    }

    public String getTokenStyle() {
        return tokenStyle;
    }

    public SaTokenAccountStore getAccountStore() {
        return accountStore;
    }

    public List<DepartmentInfo> getDepartments() {
        return departments;
    }

    public SaTokenDao getSaTokenDao() {
        return saTokenDao;
    }

    public static final class Builder {
        private String loginType = DEFAULT_LOGIN_TYPE;
        private long tokenTimeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
        private long activeTimeoutSeconds = -1L;
        private String tokenStyle = "random-64";
        private SaTokenAccountStore accountStore;
        private final List<DepartmentInfo> departments = new ArrayList<DepartmentInfo>();
        private SaTokenDao saTokenDao;

        private Builder() {
        }

        public Builder loginType(String loginType) {
            this.loginType = loginType;
            return this;
        }

        public Builder tokenTimeoutSeconds(long tokenTimeoutSeconds) {
            this.tokenTimeoutSeconds = tokenTimeoutSeconds;
            return this;
        }

        public Builder activeTimeoutSeconds(long activeTimeoutSeconds) {
            this.activeTimeoutSeconds = activeTimeoutSeconds;
            return this;
        }

        public Builder tokenStyle(String tokenStyle) {
            this.tokenStyle = tokenStyle;
            return this;
        }

        public Builder accountStore(SaTokenAccountStore accountStore) {
            this.accountStore = accountStore;
            return this;
        }

        public Builder department(DepartmentInfo department) {
            if (department != null) {
                this.departments.add(department);
            }
            return this;
        }

        public Builder departments(Collection<DepartmentInfo> departments) {
            this.departments.clear();
            if (departments != null) {
                for (DepartmentInfo dept : departments) {
                    department(dept);
                }
            }
            return this;
        }

        public Builder saTokenDao(SaTokenDao saTokenDao) {
            this.saTokenDao = saTokenDao;
            return this;
        }

        public SaTokenAuthConfig build() {
            return new SaTokenAuthConfig(this);
        }
    }
}
