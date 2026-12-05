package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Multi-tenant configuration container holding isolated {@link TenantDirectoryConfig} entries
 * and shared HTTP / background scheduler tuning parameters.
 */
public final class DirectorySyncConfig {

    public static final long DEFAULT_CONNECT_TIMEOUT_MS = 5000L;
    public static final long DEFAULT_READ_TIMEOUT_MS = 15000L;
    public static final long DEFAULT_SCHEDULER_TICK_SECONDS = 30L;

    private final Map<String, TenantDirectoryConfig> tenants;
    private final boolean autoStartScheduler;
    private final long connectTimeoutMs;
    private final long readTimeoutMs;
    private final long schedulerTickSeconds;

    private DirectorySyncConfig(Builder builder) {
        Map<String, TenantDirectoryConfig> copy = new LinkedHashMap<String, TenantDirectoryConfig>(builder.tenants);
        this.tenants = Collections.unmodifiableMap(copy);
        this.autoStartScheduler = builder.autoStartScheduler;
        if (builder.connectTimeoutMs <= 0L) {
            throw new IllegalArgumentException("connectTimeoutMs must be > 0");
        }
        if (builder.readTimeoutMs <= 0L) {
            throw new IllegalArgumentException("readTimeoutMs must be > 0");
        }
        if (builder.schedulerTickSeconds <= 0L) {
            throw new IllegalArgumentException("schedulerTickSeconds must be > 0");
        }
        this.connectTimeoutMs = builder.connectTimeoutMs;
        this.readTimeoutMs = builder.readTimeoutMs;
        this.schedulerTickSeconds = builder.schedulerTickSeconds;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static DirectorySyncConfig empty() {
        return builder().build();
    }

    public Map<String, TenantDirectoryConfig> getTenants() {
        return tenants;
    }

    public Optional<TenantDirectoryConfig> findTenant(String tenantId) {
        String normalized = TenantContext.normalizeTenantId(tenantId);
        return Optional.ofNullable(tenants.get(normalized));
    }

    public boolean isAutoStartScheduler() {
        return autoStartScheduler;
    }

    public long getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public long getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public long getSchedulerTickSeconds() {
        return schedulerTickSeconds;
    }

    public static final class Builder {
        private final Map<String, TenantDirectoryConfig> tenants = new LinkedHashMap<String, TenantDirectoryConfig>();
        private boolean autoStartScheduler = false;
        private long connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;
        private long readTimeoutMs = DEFAULT_READ_TIMEOUT_MS;
        private long schedulerTickSeconds = DEFAULT_SCHEDULER_TICK_SECONDS;

        private Builder() {
        }

        public Builder tenant(TenantDirectoryConfig tenantConfig) {
            if (tenantConfig == null) {
                throw new IllegalArgumentException("tenantConfig must not be null");
            }
            this.tenants.put(tenantConfig.getTenantId(), tenantConfig);
            return this;
        }

        public Builder tenants(Collection<TenantDirectoryConfig> tenantConfigs) {
            if (tenantConfigs != null) {
                for (TenantDirectoryConfig cfg : tenantConfigs) {
                    if (cfg != null) {
                        this.tenants.put(cfg.getTenantId(), cfg);
                    }
                }
            }
            return this;
        }

        public Builder autoStartScheduler(boolean autoStartScheduler) {
            this.autoStartScheduler = autoStartScheduler;
            return this;
        }

        public Builder connectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
            return this;
        }

        public Builder readTimeoutMs(long readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
            return this;
        }

        public Builder schedulerTickSeconds(long schedulerTickSeconds) {
            this.schedulerTickSeconds = schedulerTickSeconds;
            return this;
        }

        public DirectorySyncConfig build() {
            return new DirectorySyncConfig(this);
        }
    }
}
