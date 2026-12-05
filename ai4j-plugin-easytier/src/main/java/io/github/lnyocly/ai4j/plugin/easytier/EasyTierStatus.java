package io.github.lnyocly.ai4j.plugin.easytier;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Redacted point-in-time operational snapshot of the EasyTier P2P virtual LAN service.
 */
public final class EasyTierStatus {

    private final EasyTierState state;
    private final boolean installed;
    private final boolean enabled;
    private final boolean healthy;
    private final String coreBinaryPath;
    private final String cliBinaryPath;
    private final String version;
    private final String networkName;
    private final String networkSecretEnvRef;
    private final boolean secretConfigured;
    private final String virtualIpv4;
    private final String hostname;
    private final Long pid;
    private final Long startedAtEpochMs;
    private final long lastCheckedAtEpochMs;
    private final int restartCount;
    private final List<String> configuredPeers;
    private final List<EasyTierPeerInfo> peers;
    private final String message;
    private final String installGuidance;

    private EasyTierStatus(Builder builder) {
        this.state = builder.state == null ? EasyTierState.UNAVAILABLE : builder.state;
        this.installed = builder.installed;
        this.enabled = builder.enabled;
        this.healthy = builder.healthy;
        this.coreBinaryPath = builder.coreBinaryPath;
        this.cliBinaryPath = builder.cliBinaryPath;
        this.version = builder.version;
        this.networkName = builder.networkName;
        this.networkSecretEnvRef = builder.networkSecretEnvRef;
        this.secretConfigured = builder.secretConfigured;
        this.virtualIpv4 = builder.virtualIpv4;
        this.hostname = builder.hostname;
        this.pid = builder.pid;
        this.startedAtEpochMs = builder.startedAtEpochMs;
        this.lastCheckedAtEpochMs = builder.lastCheckedAtEpochMs;
        this.restartCount = builder.restartCount;
        this.configuredPeers = builder.configuredPeers == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(builder.configuredPeers));
        this.peers = builder.peers == null
                ? Collections.<EasyTierPeerInfo>emptyList()
                : Collections.unmodifiableList(new ArrayList<EasyTierPeerInfo>(builder.peers));
        this.message = builder.message;
        this.installGuidance = builder.installGuidance;
    }

    public static Builder builder() {
        return new Builder();
    }

    public EasyTierState getState() {
        return state;
    }

    public boolean isInstalled() {
        return installed;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isHealthy() {
        return healthy;
    }

    public String getCoreBinaryPath() {
        return coreBinaryPath;
    }

    public String getCliBinaryPath() {
        return cliBinaryPath;
    }

    public String getVersion() {
        return version;
    }

    public String getNetworkName() {
        return networkName;
    }

    public String getNetworkSecretEnvRef() {
        return networkSecretEnvRef;
    }

    public boolean isSecretConfigured() {
        return secretConfigured;
    }

    public String getVirtualIpv4() {
        return virtualIpv4;
    }

    public String getHostname() {
        return hostname;
    }

    public Long getPid() {
        return pid;
    }

    public Long getStartedAtEpochMs() {
        return startedAtEpochMs;
    }

    public long getLastCheckedAtEpochMs() {
        return lastCheckedAtEpochMs;
    }

    public int getRestartCount() {
        return restartCount;
    }

    public List<String> getConfiguredPeers() {
        return configuredPeers;
    }

    public List<EasyTierPeerInfo> getPeers() {
        return peers;
    }

    public String getMessage() {
        return message;
    }

    public String getInstallGuidance() {
        return installGuidance;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("state", state.name());
        out.put("installed", Boolean.valueOf(installed));
        out.put("enabled", Boolean.valueOf(enabled));
        out.put("healthy", Boolean.valueOf(healthy));
        out.put("coreBinaryPath", coreBinaryPath);
        out.put("cliBinaryPath", cliBinaryPath);
        out.put("version", version);
        out.put("networkName", networkName);
        out.put("networkSecretEnvRef", networkSecretEnvRef);
        out.put("secretConfigured", Boolean.valueOf(secretConfigured));
        out.put("virtualIpv4", virtualIpv4);
        out.put("hostname", hostname);
        out.put("pid", pid);
        out.put("startedAtEpochMs", startedAtEpochMs);
        out.put("lastCheckedAtEpochMs", Long.valueOf(lastCheckedAtEpochMs));
        out.put("restartCount", Integer.valueOf(restartCount));
        out.put("configuredPeers", new ArrayList<String>(configuredPeers));
        List<Map<String, Object>> peerMaps = new ArrayList<Map<String, Object>>(peers.size());
        for (EasyTierPeerInfo peer : peers) {
            peerMaps.add(peer.toMap());
        }
        out.put("peers", peerMaps);
        out.put("message", message);
        out.put("installGuidance", installGuidance);
        return out;
    }

    public static final class Builder {
        private EasyTierState state = EasyTierState.UNAVAILABLE;
        private boolean installed;
        private boolean enabled;
        private boolean healthy;
        private String coreBinaryPath;
        private String cliBinaryPath;
        private String version;
        private String networkName;
        private String networkSecretEnvRef;
        private boolean secretConfigured;
        private String virtualIpv4;
        private String hostname;
        private Long pid;
        private Long startedAtEpochMs;
        private long lastCheckedAtEpochMs = System.currentTimeMillis();
        private int restartCount;
        private List<String> configuredPeers;
        private List<EasyTierPeerInfo> peers;
        private String message;
        private String installGuidance;

        public Builder state(EasyTierState state) {
            this.state = state;
            return this;
        }

        public Builder installed(boolean installed) {
            this.installed = installed;
            return this;
        }

        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        public Builder healthy(boolean healthy) {
            this.healthy = healthy;
            return this;
        }

        public Builder coreBinaryPath(String coreBinaryPath) {
            this.coreBinaryPath = coreBinaryPath;
            return this;
        }

        public Builder cliBinaryPath(String cliBinaryPath) {
            this.cliBinaryPath = cliBinaryPath;
            return this;
        }

        public Builder version(String version) {
            this.version = version;
            return this;
        }

        public Builder networkName(String networkName) {
            this.networkName = networkName;
            return this;
        }

        public Builder networkSecretEnvRef(String networkSecretEnvRef) {
            this.networkSecretEnvRef = networkSecretEnvRef;
            return this;
        }

        public Builder secretConfigured(boolean secretConfigured) {
            this.secretConfigured = secretConfigured;
            return this;
        }

        public Builder virtualIpv4(String virtualIpv4) {
            this.virtualIpv4 = virtualIpv4;
            return this;
        }

        public Builder hostname(String hostname) {
            this.hostname = hostname;
            return this;
        }

        public Builder pid(Long pid) {
            this.pid = pid;
            return this;
        }

        public Builder startedAtEpochMs(Long startedAtEpochMs) {
            this.startedAtEpochMs = startedAtEpochMs;
            return this;
        }

        public Builder lastCheckedAtEpochMs(long lastCheckedAtEpochMs) {
            this.lastCheckedAtEpochMs = lastCheckedAtEpochMs;
            return this;
        }

        public Builder restartCount(int restartCount) {
            this.restartCount = restartCount;
            return this;
        }

        public Builder configuredPeers(List<String> configuredPeers) {
            this.configuredPeers = configuredPeers;
            return this;
        }

        public Builder peers(List<EasyTierPeerInfo> peers) {
            this.peers = peers;
            return this;
        }

        public Builder message(String message) {
            this.message = message;
            return this;
        }

        public Builder installGuidance(String installGuidance) {
            this.installGuidance = installGuidance;
            return this;
        }

        public EasyTierStatus build() {
            return new EasyTierStatus(this);
        }
    }
}
