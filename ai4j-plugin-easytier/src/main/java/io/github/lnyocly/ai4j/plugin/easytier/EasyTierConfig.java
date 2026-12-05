package io.github.lnyocly.ai4j.plugin.easytier;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable configuration for externally-managed {@code easytier-core} / {@code easytier-cli} processes.
 *
 * <p>Network secrets are referenced strictly by environment variable name ({@link #getNetworkSecretEnvRef()});
 * plaintext secrets are never stored in this object, serialized to maps, or printed in {@link #toString()}.</p>
 */
public final class EasyTierConfig {

    public static final String DEFAULT_CORE_BINARY = "easytier-core";
    public static final String DEFAULT_CLI_BINARY = "easytier-cli";
    public static final String DEFAULT_NETWORK_NAME = "ai4j-mesh";
    public static final String DEFAULT_SECRET_ENV_REF = "AI4J_EASYTIER_SECRET";
    public static final long DEFAULT_HEALTH_PROBE_TIMEOUT_MS = 3000L;
    public static final long DEFAULT_RESTART_BACKOFF_INITIAL_MS = 1000L;
    public static final long DEFAULT_RESTART_BACKOFF_MAX_MS = 30000L;
    public static final int DEFAULT_MAX_RESTART_ATTEMPTS = 3;
    public static final long DEFAULT_STOP_TIMEOUT_MS = 5000L;

    public static final String ENV_CORE_BINARY = "AI4J_EASYTIER_CORE_BIN";
    public static final String ENV_CLI_BINARY = "AI4J_EASYTIER_CLI_BIN";
    public static final String ENV_NETWORK_NAME = "AI4J_EASYTIER_NETWORK_NAME";
    public static final String ENV_SECRET_ENV_REF = "AI4J_EASYTIER_SECRET_ENV_REF";
    public static final String ENV_PEERS = "AI4J_EASYTIER_PEERS";
    public static final String ENV_VIRTUAL_IPV4 = "AI4J_EASYTIER_IPV4";
    public static final String ENV_HOSTNAME = "AI4J_EASYTIER_HOSTNAME";
    public static final String ENV_RPC_PORTAL = "AI4J_EASYTIER_RPC_PORTAL";

    private static final Pattern SAFE_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
    private static final Pattern ENV_VAR_PATTERN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,127}$");
    private static final Pattern PEER_URI_PATTERN =
            Pattern.compile("^(tcp|udp|wg|ws|wss|quic|ring)://[A-Za-z0-9._:\\[\\]-]+(:[0-9]{1,5})?(/[A-Za-z0-9._/-]*)?$");
    private static final Pattern IPV4_CIDR_PATTERN =
            Pattern.compile("^((25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.){3}(25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)(/(3[0-2]|[12]?[0-9]))?$");
    private static final Pattern RPC_PORTAL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._\\[\\]:-]+:[0-9]{1,5}$");
    private static final Pattern SHELL_META_PATTERN = Pattern.compile("[;&|`$<>\\r\\n\\u0000]");

    private final String coreBinaryPath;
    private final String cliBinaryPath;
    private final String networkName;
    private final String networkSecretEnvRef;
    private final List<String> peers;
    private final String virtualIpv4;
    private final String hostname;
    private final String rpcPortal;
    private final List<String> extraArgs;
    private final long healthProbeTimeoutMs;
    private final long restartBackoffInitialMs;
    private final long restartBackoffMaxMs;
    private final int maxRestartAttempts;
    private final long stopTimeoutMs;

    private EasyTierConfig(Builder builder) {
        this.coreBinaryPath = trimToNull(builder.coreBinaryPath);
        this.cliBinaryPath = trimToNull(builder.cliBinaryPath);
        this.networkName = trimToNull(builder.networkName);
        this.networkSecretEnvRef = trimToNull(builder.networkSecretEnvRef);
        this.peers = Collections.unmodifiableList(copyTrimmed(builder.peers));
        this.virtualIpv4 = trimToNull(builder.virtualIpv4);
        this.hostname = trimToNull(builder.hostname);
        this.rpcPortal = trimToNull(builder.rpcPortal);
        this.extraArgs = Collections.unmodifiableList(copyTrimmed(builder.extraArgs));
        this.healthProbeTimeoutMs = builder.healthProbeTimeoutMs;
        this.restartBackoffInitialMs = builder.restartBackoffInitialMs;
        this.restartBackoffMaxMs = builder.restartBackoffMaxMs;
        this.maxRestartAttempts = builder.maxRestartAttempts;
        this.stopTimeoutMs = builder.stopTimeoutMs;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static EasyTierConfig fromEnv(Map<String, String> env) {
        Map<String, String> source = env == null ? Collections.<String, String>emptyMap() : env;
        Builder b = builder();
        String coreBin = trimToNull(source.get(ENV_CORE_BINARY));
        if (coreBin != null) {
            b.coreBinaryPath(coreBin);
        }
        String cliBin = trimToNull(source.get(ENV_CLI_BINARY));
        if (cliBin != null) {
            b.cliBinaryPath(cliBin);
        }
        String net = trimToNull(source.get(ENV_NETWORK_NAME));
        if (net != null) {
            b.networkName(net);
        }
        String secretRef = trimToNull(source.get(ENV_SECRET_ENV_REF));
        if (secretRef != null) {
            b.networkSecretEnvRef(secretRef);
        }
        String peersRaw = trimToNull(source.get(ENV_PEERS));
        if (peersRaw != null) {
            String[] split = peersRaw.split(",");
            for (String item : split) {
                String trimmed = trimToNull(item);
                if (trimmed != null) {
                    b.addPeer(trimmed);
                }
            }
        }
        String ipv4 = trimToNull(source.get(ENV_VIRTUAL_IPV4));
        if (ipv4 != null) {
            b.virtualIpv4(ipv4);
        }
        String host = trimToNull(source.get(ENV_HOSTNAME));
        if (host != null) {
            b.hostname(host);
        }
        String portal = trimToNull(source.get(ENV_RPC_PORTAL));
        if (portal != null) {
            b.rpcPortal(portal);
        }
        return b.build();
    }

    /**
     * Validates all configuration fields strictly before process launch.
     *
     * @throws IllegalArgumentException if any field violates safety or syntax rules
     */
    public void validate() {
        validateBinaryPath("coreBinaryPath", coreBinaryPath);
        validateBinaryPath("cliBinaryPath", cliBinaryPath);

        if (networkName == null || !SAFE_NAME_PATTERN.matcher(networkName).matches()) {
            throw new IllegalArgumentException(
                    "Invalid networkName: must match [A-Za-z0-9][A-Za-z0-9._-]{0,63}");
        }
        if (networkSecretEnvRef != null && !ENV_VAR_PATTERN.matcher(networkSecretEnvRef).matches()) {
            throw new IllegalArgumentException(
                    "Invalid networkSecretEnvRef: must be a valid environment variable name [A-Za-z_][A-Za-z0-9_]*");
        }
        for (String peer : peers) {
            if (SHELL_META_PATTERN.matcher(peer).find() || !PEER_URI_PATTERN.matcher(peer).matches()) {
                throw new IllegalArgumentException("Invalid peer URI: " + peer);
            }
        }
        if (virtualIpv4 != null && !IPV4_CIDR_PATTERN.matcher(virtualIpv4).matches()) {
            throw new IllegalArgumentException("Invalid virtualIpv4: expected IPv4 or IPv4/CIDR");
        }
        if (hostname != null && !SAFE_NAME_PATTERN.matcher(hostname).matches()) {
            throw new IllegalArgumentException("Invalid hostname: must match [A-Za-z0-9][A-Za-z0-9._-]{0,63}");
        }
        if (rpcPortal != null) {
            if (SHELL_META_PATTERN.matcher(rpcPortal).find() || !RPC_PORTAL_PATTERN.matcher(rpcPortal).matches()) {
                throw new IllegalArgumentException("Invalid rpcPortal: expected host:port");
            }
        }
        for (String arg : extraArgs) {
            if (SHELL_META_PATTERN.matcher(arg).find()) {
                throw new IllegalArgumentException("Unsafe character in extraArgs: " + arg);
            }
            String lower = arg.toLowerCase(Locale.ROOT);
            if ("--network-secret".equals(lower)
                    || lower.startsWith("--network-secret=")
                    || "-s".equals(lower)) {
                throw new IllegalArgumentException(
                        "Passing plaintext network secret via extraArgs is forbidden; use networkSecretEnvRef");
            }
        }
        if (healthProbeTimeoutMs < 200L || healthProbeTimeoutMs > 60000L) {
            throw new IllegalArgumentException("healthProbeTimeoutMs must be within [200, 60000]");
        }
        if (restartBackoffInitialMs < 100L || restartBackoffInitialMs > 60000L) {
            throw new IllegalArgumentException("restartBackoffInitialMs must be within [100, 60000]");
        }
        if (restartBackoffMaxMs < restartBackoffInitialMs || restartBackoffMaxMs > 300000L) {
            throw new IllegalArgumentException("restartBackoffMaxMs must be >= restartBackoffInitialMs and <= 300000");
        }
        if (maxRestartAttempts < 0 || maxRestartAttempts > 20) {
            throw new IllegalArgumentException("maxRestartAttempts must be within [0, 20]");
        }
        if (stopTimeoutMs < 200L || stopTimeoutMs > 30000L) {
            throw new IllegalArgumentException("stopTimeoutMs must be within [200, 30000]");
        }
    }

    private static void validateBinaryPath(String label, String path) {
        if (path == null) {
            return;
        }
        if (SHELL_META_PATTERN.matcher(path).find()) {
            throw new IllegalArgumentException("Unsafe character in " + label);
        }
    }

    public String getCoreBinaryPath() {
        return coreBinaryPath;
    }

    public String getCliBinaryPath() {
        return cliBinaryPath;
    }

    public String getNetworkName() {
        return networkName;
    }

    public String getNetworkSecretEnvRef() {
        return networkSecretEnvRef;
    }

    public List<String> getPeers() {
        return peers;
    }

    public String getVirtualIpv4() {
        return virtualIpv4;
    }

    public String getHostname() {
        return hostname;
    }

    public String getRpcPortal() {
        return rpcPortal;
    }

    public List<String> getExtraArgs() {
        return extraArgs;
    }

    public long getHealthProbeTimeoutMs() {
        return healthProbeTimeoutMs;
    }

    public long getRestartBackoffInitialMs() {
        return restartBackoffInitialMs;
    }

    public long getRestartBackoffMaxMs() {
        return restartBackoffMaxMs;
    }

    public int getMaxRestartAttempts() {
        return maxRestartAttempts;
    }

    public long getStopTimeoutMs() {
        return stopTimeoutMs;
    }

    /**
     * Computes exponential restart backoff delay for a 1-based retry attempt.
     */
    public long computeRestartBackoffMs(int attempt) {
        if (attempt <= 1) {
            return restartBackoffInitialMs;
        }
        long delay = restartBackoffInitialMs;
        for (int i = 1; i < attempt; i++) {
            if (delay >= restartBackoffMaxMs / 2L) {
                return restartBackoffMaxMs;
            }
            delay = delay * 2L;
        }
        return Math.min(delay, restartBackoffMaxMs);
    }

    public Builder toBuilder() {
        return new Builder()
                .coreBinaryPath(coreBinaryPath)
                .cliBinaryPath(cliBinaryPath)
                .networkName(networkName)
                .networkSecretEnvRef(networkSecretEnvRef)
                .peers(peers)
                .virtualIpv4(virtualIpv4)
                .hostname(hostname)
                .rpcPortal(rpcPortal)
                .extraArgs(extraArgs)
                .healthProbeTimeoutMs(healthProbeTimeoutMs)
                .restartBackoffInitialMs(restartBackoffInitialMs)
                .restartBackoffMaxMs(restartBackoffMaxMs)
                .maxRestartAttempts(maxRestartAttempts)
                .stopTimeoutMs(stopTimeoutMs);
    }

    public Map<String, Object> toRedactedMap(boolean secretConfigured) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("coreBinaryPath", coreBinaryPath);
        out.put("cliBinaryPath", cliBinaryPath);
        out.put("networkName", networkName);
        out.put("networkSecretEnvRef", networkSecretEnvRef);
        out.put("secretConfigured", Boolean.valueOf(secretConfigured));
        out.put("peers", new ArrayList<String>(peers));
        out.put("virtualIpv4", virtualIpv4);
        out.put("hostname", hostname);
        out.put("rpcPortal", rpcPortal);
        out.put("extraArgs", new ArrayList<String>(extraArgs));
        out.put("healthProbeTimeoutMs", Long.valueOf(healthProbeTimeoutMs));
        out.put("restartBackoffInitialMs", Long.valueOf(restartBackoffInitialMs));
        out.put("restartBackoffMaxMs", Long.valueOf(restartBackoffMaxMs));
        out.put("maxRestartAttempts", Integer.valueOf(maxRestartAttempts));
        out.put("stopTimeoutMs", Long.valueOf(stopTimeoutMs));
        return out;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof EasyTierConfig)) {
            return false;
        }
        EasyTierConfig that = (EasyTierConfig) o;
        return healthProbeTimeoutMs == that.healthProbeTimeoutMs
                && restartBackoffInitialMs == that.restartBackoffInitialMs
                && restartBackoffMaxMs == that.restartBackoffMaxMs
                && maxRestartAttempts == that.maxRestartAttempts
                && stopTimeoutMs == that.stopTimeoutMs
                && Objects.equals(coreBinaryPath, that.coreBinaryPath)
                && Objects.equals(cliBinaryPath, that.cliBinaryPath)
                && Objects.equals(networkName, that.networkName)
                && Objects.equals(networkSecretEnvRef, that.networkSecretEnvRef)
                && Objects.equals(peers, that.peers)
                && Objects.equals(virtualIpv4, that.virtualIpv4)
                && Objects.equals(hostname, that.hostname)
                && Objects.equals(rpcPortal, that.rpcPortal)
                && Objects.equals(extraArgs, that.extraArgs);
    }

    @Override
    public int hashCode() {
        return Objects.hash(coreBinaryPath, cliBinaryPath, networkName, networkSecretEnvRef, peers,
                virtualIpv4, hostname, rpcPortal, extraArgs, healthProbeTimeoutMs,
                restartBackoffInitialMs, restartBackoffMaxMs, maxRestartAttempts, stopTimeoutMs);
    }

    @Override
    public String toString() {
        return "EasyTierConfig{networkName='" + networkName
                + "', networkSecretEnvRef='" + networkSecretEnvRef
                + "', peers=" + peers.size()
                + ", virtualIpv4='" + virtualIpv4
                + "', hostname='" + hostname
                + "', rpcPortal='" + rpcPortal
                + "'}";
    }

    private static List<String> copyTrimmed(List<String> input) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>(input.size());
        for (String item : input) {
            String trimmed = trimToNull(item);
            if (trimmed != null) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {
        private String coreBinaryPath;
        private String cliBinaryPath;
        private String networkName = DEFAULT_NETWORK_NAME;
        private String networkSecretEnvRef = DEFAULT_SECRET_ENV_REF;
        private List<String> peers = new ArrayList<String>();
        private String virtualIpv4;
        private String hostname;
        private String rpcPortal;
        private List<String> extraArgs = new ArrayList<String>();
        private long healthProbeTimeoutMs = DEFAULT_HEALTH_PROBE_TIMEOUT_MS;
        private long restartBackoffInitialMs = DEFAULT_RESTART_BACKOFF_INITIAL_MS;
        private long restartBackoffMaxMs = DEFAULT_RESTART_BACKOFF_MAX_MS;
        private int maxRestartAttempts = DEFAULT_MAX_RESTART_ATTEMPTS;
        private long stopTimeoutMs = DEFAULT_STOP_TIMEOUT_MS;

        public Builder coreBinaryPath(String coreBinaryPath) {
            this.coreBinaryPath = coreBinaryPath;
            return this;
        }

        public Builder cliBinaryPath(String cliBinaryPath) {
            this.cliBinaryPath = cliBinaryPath;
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

        public Builder peers(List<String> peers) {
            this.peers = peers == null ? new ArrayList<String>() : new ArrayList<String>(peers);
            return this;
        }

        public Builder addPeer(String peer) {
            if (peer != null) {
                this.peers.add(peer);
            }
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

        public Builder rpcPortal(String rpcPortal) {
            this.rpcPortal = rpcPortal;
            return this;
        }

        public Builder extraArgs(List<String> extraArgs) {
            this.extraArgs = extraArgs == null ? new ArrayList<String>() : new ArrayList<String>(extraArgs);
            return this;
        }

        public Builder addExtraArg(String arg) {
            if (arg != null) {
                this.extraArgs.add(arg);
            }
            return this;
        }

        public Builder healthProbeTimeoutMs(long healthProbeTimeoutMs) {
            this.healthProbeTimeoutMs = healthProbeTimeoutMs;
            return this;
        }

        public Builder restartBackoffInitialMs(long restartBackoffInitialMs) {
            this.restartBackoffInitialMs = restartBackoffInitialMs;
            return this;
        }

        public Builder restartBackoffMaxMs(long restartBackoffMaxMs) {
            this.restartBackoffMaxMs = restartBackoffMaxMs;
            return this;
        }

        public Builder maxRestartAttempts(int maxRestartAttempts) {
            this.maxRestartAttempts = maxRestartAttempts;
            return this;
        }

        public Builder stopTimeoutMs(long stopTimeoutMs) {
            this.stopTimeoutMs = stopTimeoutMs;
            return this;
        }

        public EasyTierConfig build() {
            return new EasyTierConfig(this);
        }
    }
}
