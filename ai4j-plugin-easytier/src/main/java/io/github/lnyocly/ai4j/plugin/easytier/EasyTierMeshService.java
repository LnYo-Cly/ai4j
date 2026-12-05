package io.github.lnyocly.ai4j.plugin.easytier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Thread-safe lifecycle manager for an externally-managed EasyTier P2P mesh process.
 *
 * <p>Never embeds native binaries, never exposes network secrets in status snapshots or logs,
 * and degrades gracefully to {@link EasyTierState#UNAVAILABLE} when EasyTier is not installed.</p>
 */
public final class EasyTierMeshService implements Closeable {

    private static final Logger LOG = LoggerFactory.getLogger(EasyTierMeshService.class);
    private static final String ENV_ET_NETWORK_SECRET = "ET_NETWORK_SECRET";

    private final EasyTierProcessRunner processRunner;
    private final Function<String, String> envLookup;
    private final Object lifecycleLock = new Object();

    private EasyTierConfig activeConfig;
    private EasyTierInstallInfo lastInstallInfo;
    private EasyTierProcessRunner.ManagedProcess managedProcess;
    private EasyTierState state = EasyTierState.STOPPED;
    private boolean desiredRunning = false;
    private Long startedAtEpochMs;
    private int restartCount;
    private long nextRestartAllowedAtMs;
    private String lastVirtualIpv4;
    private String lastHostname;
    private List<EasyTierPeerInfo> lastPeers = Collections.emptyList();
    private String lastMessage;

    public EasyTierMeshService() {
        this(new DefaultEasyTierProcessRunner(), defaultEnvLookup(), EasyTierConfig.fromEnv(System.getenv()));
    }

    public EasyTierMeshService(EasyTierConfig initialConfig) {
        this(new DefaultEasyTierProcessRunner(), defaultEnvLookup(), initialConfig);
    }

    public EasyTierMeshService(EasyTierProcessRunner processRunner,
                               Function<String, String> envLookup,
                               EasyTierConfig initialConfig) {
        this.processRunner = processRunner == null ? new DefaultEasyTierProcessRunner() : processRunner;
        this.envLookup = envLookup == null ? defaultEnvLookup() : envLookup;
        this.activeConfig = initialConfig == null ? EasyTierConfig.builder().build() : initialConfig;
    }

    public EasyTierInstallInfo detect() {
        synchronized (lifecycleLock) {
            return detectLocked(activeConfig);
        }
    }

    public EasyTierInstallInfo detect(EasyTierConfig overrideConfig) {
        synchronized (lifecycleLock) {
            EasyTierConfig effective = overrideConfig != null ? overrideConfig : activeConfig;
            return detectLocked(effective);
        }
    }

    /**
     * Starts or reconfigures the managed EasyTier process.
     *
     * <p>Validates configuration before touching host processes. Idempotent when already running with
     * an identical configuration. Degrades gracefully to {@link EasyTierState#UNAVAILABLE} if
     * {@code easytier-core} is not installed on the host.</p>
     */
    public EasyTierStatus start(EasyTierConfig requestedConfig) {
        EasyTierConfig config = requestedConfig == null ? currentConfig() : requestedConfig;
        config.validate();

        synchronized (lifecycleLock) {
            boolean sameConfig = config.equals(activeConfig);
            if (managedProcess != null && managedProcess.isAlive() && sameConfig) {
                desiredRunning = true;
                return probeRunningStatusLocked();
            }

            if (managedProcess != null) {
                stopManagedProcessLocked(activeConfig.getStopTimeoutMs());
            }

            this.activeConfig = config;
            this.restartCount = 0;
            this.nextRestartAllowedAtMs = 0L;
            this.lastPeers = Collections.emptyList();
            this.lastVirtualIpv4 = config.getVirtualIpv4();
            this.lastHostname = config.getHostname();

            EasyTierInstallInfo install = detectLocked(config);
            if (!install.isAvailable()) {
                this.desiredRunning = false;
                this.state = EasyTierState.UNAVAILABLE;
                this.lastMessage = install.getMessage();
                return buildStatusLocked();
            }

            this.desiredRunning = true;
            return launchProcessLocked(install);
        }
    }

    /**
     * Stops the managed EasyTier process gracefully. Safe and idempotent to call repeatedly.
     */
    public EasyTierStatus stop() {
        synchronized (lifecycleLock) {
            this.desiredRunning = false;
            this.restartCount = 0;
            this.nextRestartAllowedAtMs = 0L;
            if (managedProcess != null) {
                stopManagedProcessLocked(activeConfig.getStopTimeoutMs());
            }
            this.startedAtEpochMs = null;
            this.lastPeers = Collections.emptyList();
            EasyTierInstallInfo install = lastInstallInfo != null ? lastInstallInfo : detectLocked(activeConfig);
            if (install.isAvailable()) {
                this.state = EasyTierState.STOPPED;
                this.lastMessage = "EasyTier mesh is stopped.";
            } else {
                this.state = EasyTierState.UNAVAILABLE;
                this.lastMessage = install.getMessage();
            }
            return buildStatusLocked();
        }
    }

    /**
     * Returns a fresh redacted status snapshot, sampling host installation or active peer telemetry.
     */
    public EasyTierStatus status() {
        synchronized (lifecycleLock) {
            if (managedProcess != null && managedProcess.isAlive()) {
                return probeRunningStatusLocked();
            }
            if (desiredRunning) {
                return handleUnexpectedExitLocked();
            }
            EasyTierInstallInfo install = detectLocked(activeConfig);
            if (!install.isAvailable()) {
                this.state = EasyTierState.UNAVAILABLE;
                this.lastMessage = install.getMessage();
            } else if (this.state != EasyTierState.ERROR) {
                this.state = EasyTierState.STOPPED;
                if (this.lastMessage == null) {
                    this.lastMessage = "EasyTier is installed and ready.";
                }
            }
            return buildStatusLocked();
        }
    }

    /**
     * Samples the live peer topology table via {@code easytier-cli -o json peer}.
     */
    public List<EasyTierPeerInfo> listPeers() {
        EasyTierStatus current = status();
        return current.getPeers();
    }

    /**
     * Executes a synchronous health check and returns {@code true} only when the mesh is {@link EasyTierState#CONNECTED}.
     */
    public boolean healthCheck() {
        return status().isHealthy();
    }

    public EasyTierConfig currentConfig() {
        synchronized (lifecycleLock) {
            return activeConfig;
        }
    }

    @Override
    public void close() {
        stop();
    }

    private EasyTierInstallInfo detectLocked(EasyTierConfig config) {
        EasyTierProcessRunner.BinaryProbeResult coreProbe = processRunner.probeBinary(
                config.getCoreBinaryPath(),
                EasyTierConfig.DEFAULT_CORE_BINARY,
                config.getHealthProbeTimeoutMs());
        EasyTierProcessRunner.BinaryProbeResult cliProbe = processRunner.probeBinary(
                config.getCliBinaryPath(),
                EasyTierConfig.DEFAULT_CLI_BINARY,
                config.getHealthProbeTimeoutMs());
        boolean available = coreProbe.isFound();
        String version = coreProbe.getVersion() != null ? coreProbe.getVersion() : cliProbe.getVersion();
        String msg;
        if (!available) {
            msg = "easytier-core binary was not found on this host.";
        } else if (!cliProbe.isFound()) {
            msg = "easytier-core detected, but easytier-cli is missing (peer telemetry degraded).";
        } else {
            msg = "EasyTier binaries detected on host.";
        }
        EasyTierInstallInfo info = new EasyTierInstallInfo(
                available,
                coreProbe.getResolvedPath(),
                cliProbe.getResolvedPath(),
                version,
                msg,
                EasyTierInstallInfo.DEFAULT_INSTALL_GUIDANCE);
        this.lastInstallInfo = info;
        return info;
    }

    private EasyTierStatus launchProcessLocked(EasyTierInstallInfo install) {
        List<String> args = buildCoreArgs(activeConfig);
        String resolvedSecret = resolveSecret(activeConfig);
        Map<String, String> extraEnv = new LinkedHashMap<String, String>();
        if (resolvedSecret != null) {
            extraEnv.put(ENV_ET_NETWORK_SECRET, resolvedSecret);
        }
        this.state = EasyTierState.STARTING;
        try {
            this.managedProcess = processRunner.startCore(install.getCoreBinaryPath(), args, extraEnv);
            this.startedAtEpochMs = Long.valueOf(System.currentTimeMillis());
            LOG.info("Started managed easytier-core for network '{}' (secretEnvRef={}, secretConfigured={})",
                    activeConfig.getNetworkName(),
                    activeConfig.getNetworkSecretEnvRef(),
                    Boolean.valueOf(resolvedSecret != null));
        } catch (IOException ex) {
            this.managedProcess = null;
            this.startedAtEpochMs = null;
            this.state = EasyTierState.ERROR;
            this.lastMessage = "Failed to start easytier-core: " + sanitize(ex.getMessage(), resolvedSecret);
            LOG.warn("Failed to launch easytier-core for network '{}': {}",
                    activeConfig.getNetworkName(), lastMessage);
            return buildStatusLocked();
        }
        return probeRunningStatusLocked();
    }

    private EasyTierStatus probeRunningStatusLocked() {
        String resolvedSecret = resolveSecret(activeConfig);
        if (managedProcess == null || !managedProcess.isAlive()) {
            return handleUnexpectedExitLocked();
        }
        EasyTierInstallInfo install = lastInstallInfo != null ? lastInstallInfo : detectLocked(activeConfig);
        String cliPath = install.getCliBinaryPath();
        if (cliPath == null) {
            this.lastPeers = Collections.emptyList();
            this.state = EasyTierState.DEGRADED;
            this.lastMessage = "easytier-core is running, but easytier-cli was not found for topology probes.";
            return buildStatusLocked();
        }

        List<String> nodeArgs = buildCliArgs(activeConfig, "node");
        EasyTierProcessRunner.CommandOutput nodeOut = processRunner.runCli(
                cliPath, nodeArgs, activeConfig.getHealthProbeTimeoutMs());
        boolean nodeOk = nodeOut != null && nodeOut.isSuccess();
        if (nodeOk) {
            EasyTierOutputParser.LocalNodeInfo nodeInfo = EasyTierOutputParser.parseNode(nodeOut.getStdout());
            if (nodeInfo != null) {
                if (nodeInfo.ipv4 != null) {
                    this.lastVirtualIpv4 = nodeInfo.ipv4;
                }
                if (nodeInfo.hostname != null) {
                    this.lastHostname = nodeInfo.hostname;
                }
            }
        }

        List<String> peerArgs = buildCliArgs(activeConfig, "peer");
        EasyTierProcessRunner.CommandOutput peerOut = processRunner.runCli(
                cliPath, peerArgs, activeConfig.getHealthProbeTimeoutMs());
        boolean peerOk = peerOut != null && peerOut.isSuccess();
        if (peerOk) {
            this.lastPeers = EasyTierOutputParser.parsePeers(peerOut.getStdout());
            for (EasyTierPeerInfo peer : this.lastPeers) {
                if (peer.isLocal()) {
                    if (peer.getIpv4() != null) {
                        this.lastVirtualIpv4 = peer.getIpv4();
                    }
                    if (peer.getHostname() != null) {
                        this.lastHostname = peer.getHostname();
                    }
                    break;
                }
            }
        }

        if (peerOk || nodeOk) {
            boolean hasRemotePeers = countRemotePeers(this.lastPeers) > 0;
            if (!activeConfig.getPeers().isEmpty() && peerOk && !hasRemotePeers && this.lastVirtualIpv4 == null) {
                this.state = EasyTierState.STARTING;
                this.lastMessage = "easytier-core is running; waiting for peer handshake and virtual IP assignment.";
            } else {
                this.state = EasyTierState.CONNECTED;
                this.lastMessage = "Connected to EasyTier mesh '" + activeConfig.getNetworkName() + "'.";
            }
        } else {
            this.state = EasyTierState.DEGRADED;
            String errDetail = peerOut != null && !peerOut.getStderr().trim().isEmpty()
                    ? sanitize(peerOut.getStderr().trim(), resolvedSecret)
                    : "easytier-cli health probe failed or timed out";
            this.lastMessage = "easytier-core is running, but CLI probe degraded: " + errDetail;
        }
        return buildStatusLocked();
    }

    private EasyTierStatus handleUnexpectedExitLocked() {
        Integer exitCode = managedProcess != null ? managedProcess.exitCode() : null;
        this.managedProcess = null;
        long now = System.currentTimeMillis();
        if (restartCount < activeConfig.getMaxRestartAttempts()) {
            if (now >= nextRestartAllowedAtMs) {
                restartCount++;
                long backoffMs = activeConfig.computeRestartBackoffMs(restartCount);
                nextRestartAllowedAtMs = now + backoffMs;
                EasyTierInstallInfo install = lastInstallInfo != null ? lastInstallInfo : detectLocked(activeConfig);
                if (install.isAvailable()) {
                    return launchProcessLocked(install);
                }
            } else {
                this.state = EasyTierState.DEGRADED;
                this.lastMessage = "easytier-core exited (code=" + exitCode + "); waiting restart backoff.";
                return buildStatusLocked();
            }
        }
        this.desiredRunning = false;
        this.state = EasyTierState.ERROR;
        this.lastMessage = "easytier-core exited unexpectedly"
                + (exitCode != null ? " (exitCode=" + exitCode + ")" : "")
                + " after " + restartCount + " restart attempt(s).";
        return buildStatusLocked();
    }

    private void stopManagedProcessLocked(long timeoutMs) {
        EasyTierProcessRunner.ManagedProcess proc = this.managedProcess;
        this.managedProcess = null;
        if (proc != null) {
            proc.stopGracefully(timeoutMs);
        }
    }

    private EasyTierStatus buildStatusLocked() {
        EasyTierInstallInfo install = lastInstallInfo;
        boolean installed = install != null && install.isAvailable();
        boolean runningAlive = managedProcess != null && managedProcess.isAlive();
        boolean enabled = runningAlive || (desiredRunning && (state == EasyTierState.STARTING || state == EasyTierState.DEGRADED));
        String resolvedSecret = resolveSecret(activeConfig);
        return EasyTierStatus.builder()
                .state(state)
                .installed(installed)
                .enabled(enabled)
                .healthy(state == EasyTierState.CONNECTED && runningAlive)
                .coreBinaryPath(install != null ? install.getCoreBinaryPath() : null)
                .cliBinaryPath(install != null ? install.getCliBinaryPath() : null)
                .version(install != null ? install.getVersion() : null)
                .networkName(activeConfig.getNetworkName())
                .networkSecretEnvRef(activeConfig.getNetworkSecretEnvRef())
                .secretConfigured(resolvedSecret != null)
                .virtualIpv4(lastVirtualIpv4 != null ? lastVirtualIpv4 : activeConfig.getVirtualIpv4())
                .hostname(lastHostname != null ? lastHostname : activeConfig.getHostname())
                .pid(runningAlive ? managedProcess.pid() : null)
                .startedAtEpochMs(runningAlive ? startedAtEpochMs : null)
                .lastCheckedAtEpochMs(System.currentTimeMillis())
                .restartCount(restartCount)
                .configuredPeers(activeConfig.getPeers())
                .peers(lastPeers)
                .message(sanitize(lastMessage, resolvedSecret))
                .installGuidance(install != null ? install.getInstallGuidance() : EasyTierInstallInfo.DEFAULT_INSTALL_GUIDANCE)
                .build();
    }

    static List<String> buildCoreArgs(EasyTierConfig config) {
        List<String> args = new ArrayList<String>();
        args.add("--network-name");
        args.add(config.getNetworkName());
        if (config.getVirtualIpv4() != null) {
            args.add("--ipv4");
            args.add(config.getVirtualIpv4());
        } else {
            args.add("-d");
        }
        if (config.getHostname() != null) {
            args.add("--hostname");
            args.add(config.getHostname());
        }
        if (config.getRpcPortal() != null) {
            args.add("--rpc-portal");
            args.add(config.getRpcPortal());
        }
        for (String peer : config.getPeers()) {
            args.add("-p");
            args.add(peer);
        }
        args.addAll(config.getExtraArgs());
        return args;
    }

    static List<String> buildCliArgs(EasyTierConfig config, String subcommand) {
        List<String> args = new ArrayList<String>();
        if (config.getRpcPortal() != null) {
            args.add("-p");
            args.add(config.getRpcPortal());
        }
        args.addAll(Arrays.asList("-o", "json", subcommand));
        return args;
    }

    private String resolveSecret(EasyTierConfig config) {
        String envRef = config.getNetworkSecretEnvRef();
        if (envRef == null) {
            return null;
        }
        String value = envLookup.apply(envRef);
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return value;
    }

    private static int countRemotePeers(List<EasyTierPeerInfo> peers) {
        int count = 0;
        for (EasyTierPeerInfo peer : peers) {
            if (!peer.isLocal()) {
                count++;
            }
        }
        return count;
    }

    private static String sanitize(String message, String secret) {
        if (message == null || secret == null || secret.isEmpty()) {
            return message;
        }
        return message.contains(secret) ? message.replace(secret, "[REDACTED]") : message;
    }

    private static Function<String, String> defaultEnvLookup() {
        return new Function<String, String>() {
            @Override
            public String apply(String key) {
                return key == null ? null : System.getenv(key);
            }
        };
    }
}
