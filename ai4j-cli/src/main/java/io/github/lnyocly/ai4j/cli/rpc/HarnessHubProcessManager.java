package io.github.lnyocly.ai4j.cli.rpc;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Managed launcher and lifecycle coordinator for a local {@code ai4j-harness-hub}
 * instance (Scenario 2: primary laptop hosting the Hub alongside the local Edge daemon).
 *
 * <p>Launch contract shared with {@code ai4j-harness-hub}:
 * {@code java -jar <hub-jar> --server.port=<port> --ai4j.harness.hub.data-dir=<dir> [--no-ui]}
 * with readiness probing via {@code GET /actuator/health/readiness} and fallback
 * {@code GET /api/auth/methods}.</p>
 */
public final class HarnessHubProcessManager implements Closeable {

    public static final String ENV_HUB_JAR = "AI4J_HARNESS_HUB_JAR";
    public static final String ENV_HUB_PORT = "AI4J_HARNESS_HUB_PORT";
    public static final String ENV_HUB_DATA_DIR = "AI4J_HARNESS_HUB_DATA_DIR";
    public static final String ENV_HUB_JAVA = "AI4J_HARNESS_HUB_JAVA";
    public static final String PROP_HUB_JAR = "ai4j.harness.hub.jar";
    public static final String DEFAULT_JAR_NAME = "ai4j-harness-hub.jar";
    public static final int DEFAULT_PORT = 8080;
    public static final long DEFAULT_READINESS_TIMEOUT_MS = 30_000L;
    public static final long DEFAULT_POLL_INTERVAL_MS = 250L;
    public static final long DEFAULT_STOP_TIMEOUT_MS = 10_000L;
    public static final String READINESS_PATH = "/actuator/health/readiness";
    public static final String FALLBACK_READINESS_PATH = "/api/auth/methods";

    public enum HubState {
        UNAVAILABLE, STOPPED, STARTING, RUNNING, DEGRADED, ERROR
    }

    public static final class StartRequest {
        private final Integer port;
        private final String dataDir;
        private final Boolean noUi;
        private final String jarPath;
        private final Boolean autoRegisterLocalEdge;

        public StartRequest(Integer port, String dataDir, Boolean noUi,
                            String jarPath, Boolean autoRegisterLocalEdge) {
            this.port = port;
            this.dataDir = dataDir;
            this.noUi = noUi;
            this.jarPath = jarPath;
            this.autoRegisterLocalEdge = autoRegisterLocalEdge;
        }

        public Integer getPort() { return port; }
        public String getDataDir() { return dataDir; }
        public Boolean getNoUi() { return noUi; }
        public String getJarPath() { return jarPath; }
        public Boolean getAutoRegisterLocalEdge() { return autoRegisterLocalEdge; }
    }

    public static final class ProbeResult {
        private final boolean ready;
        private final String endpoint;
        private final int statusCode;
        private final String message;

        public ProbeResult(boolean ready, String endpoint, int statusCode, String message) {
            this.ready = ready;
            this.endpoint = endpoint;
            this.statusCode = statusCode;
            this.message = message;
        }

        public static ProbeResult ready(String endpoint, int statusCode) {
            return new ProbeResult(true, endpoint, statusCode, "OK");
        }

        public static ProbeResult notReady(String endpoint, int statusCode, String message) {
            return new ProbeResult(false, endpoint, statusCode, message);
        }

        public boolean isReady() { return ready; }
        public String getEndpoint() { return endpoint; }
        public int getStatusCode() { return statusCode; }
        public String getMessage() { return message; }
    }

    public interface ManagedHubProcess {
        boolean isAlive();
        Long pid();
        Integer exitCode();
        void stopGracefully(long timeoutMs);
    }

    public interface ProcessLauncher {
        ManagedHubProcess launch(List<String> command, Path workingDir,
                                 Map<String, String> extraEnv, Path logFile) throws IOException;
    }

    public interface ReadinessProber {
        ProbeResult probe(String baseUrl, long timeoutMs);
    }

    public interface LocalEdgeRegistrar {
        boolean registerLocalEdge(String hubUrl, String nodeId, List<String> tags);
    }

    public interface ExternalPidStopper {
        boolean stopPid(long pid, long timeoutMs);
    }

    public static final class HubStatus {
        private final HubState state;
        private final boolean installed;
        private final boolean running;
        private final boolean healthy;
        private final String jarPath;
        private final int port;
        private final String dataDir;
        private final boolean noUi;
        private final Long pid;
        private final String hubUrl;
        private final String lanUrl;
        private final String readinessEndpoint;
        private final String logFile;
        private final Long startedAtEpochMs;
        private final long lastCheckedAtEpochMs;
        private final boolean localEdgeRegistered;
        private final String localEdgeNodeId;
        private final String localEdgeCommand;
        private final String peerJoinCommand;
        private final String message;
        private final String installGuidance;

        HubStatus(HubState state, boolean installed, boolean running, boolean healthy,
                  String jarPath, int port, String dataDir, boolean noUi, Long pid,
                  String hubUrl, String lanUrl, String readinessEndpoint, String logFile,
                  Long startedAtEpochMs, long lastCheckedAtEpochMs, boolean localEdgeRegistered,
                  String localEdgeNodeId, String localEdgeCommand, String peerJoinCommand,
                  String message, String installGuidance) {
            this.state = state;
            this.installed = installed;
            this.running = running;
            this.healthy = healthy;
            this.jarPath = jarPath;
            this.port = port;
            this.dataDir = dataDir;
            this.noUi = noUi;
            this.pid = pid;
            this.hubUrl = hubUrl;
            this.lanUrl = lanUrl;
            this.readinessEndpoint = readinessEndpoint;
            this.logFile = logFile;
            this.startedAtEpochMs = startedAtEpochMs;
            this.lastCheckedAtEpochMs = lastCheckedAtEpochMs;
            this.localEdgeRegistered = localEdgeRegistered;
            this.localEdgeNodeId = localEdgeNodeId;
            this.localEdgeCommand = localEdgeCommand;
            this.peerJoinCommand = peerJoinCommand;
            this.message = message;
            this.installGuidance = installGuidance;
        }

        public HubState getState() { return state; }
        public boolean isInstalled() { return installed; }
        public boolean isRunning() { return running; }
        public boolean isHealthy() { return healthy; }
        public String getJarPath() { return jarPath; }
        public int getPort() { return port; }
        public String getDataDir() { return dataDir; }
        public boolean isNoUi() { return noUi; }
        public Long getPid() { return pid; }
        public String getHubUrl() { return hubUrl; }
        public String getLanUrl() { return lanUrl; }
        public String getReadinessEndpoint() { return readinessEndpoint; }
        public String getLogFile() { return logFile; }
        public Long getStartedAtEpochMs() { return startedAtEpochMs; }
        public long getLastCheckedAtEpochMs() { return lastCheckedAtEpochMs; }
        public boolean isLocalEdgeRegistered() { return localEdgeRegistered; }
        public String getLocalEdgeNodeId() { return localEdgeNodeId; }
        public String getLocalEdgeCommand() { return localEdgeCommand; }
        public String getPeerJoinCommand() { return peerJoinCommand; }
        public String getMessage() { return message; }
        public String getInstallGuidance() { return installGuidance; }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("state", state.name());
            out.put("installed", Boolean.valueOf(installed));
            out.put("running", Boolean.valueOf(running));
            out.put("healthy", Boolean.valueOf(healthy));
            out.put("jarPath", jarPath);
            out.put("port", Integer.valueOf(port));
            out.put("dataDir", dataDir);
            out.put("noUi", Boolean.valueOf(noUi));
            out.put("pid", pid);
            out.put("hubUrl", hubUrl);
            out.put("lanUrl", lanUrl);
            out.put("readinessEndpoint", readinessEndpoint);
            out.put("logFile", logFile);
            out.put("startedAtEpochMs", startedAtEpochMs);
            out.put("lastCheckedAtEpochMs", Long.valueOf(lastCheckedAtEpochMs));
            out.put("localEdgeRegistered", Boolean.valueOf(localEdgeRegistered));
            out.put("localEdgeNodeId", localEdgeNodeId);
            out.put("localEdgeCommand", localEdgeCommand);
            out.put("peerJoinCommand", peerJoinCommand);
            out.put("message", message);
            out.put("installGuidance", installGuidance);
            return out;
        }
    }

    private final Map<String, String> env;
    private final Path workingDir;
    private final Path ai4jHome;
    private final ProcessLauncher launcher;
    private final ReadinessProber prober;
    private final LocalEdgeRegistrar localEdgeRegistrar;
    private final ExternalPidStopper externalPidStopper;
    private final long readinessTimeoutMs;
    private final long pollIntervalMs;
    private final long stopTimeoutMs;

    private final Object lock = new Object();
    private ManagedHubProcess activeProcess;
    private int activePort;
    private Path activeDataDir;
    private boolean activeNoUi;
    private Path activeJarPath;
    private Path activeLogFile;
    private Long startedAtEpochMs;
    private String lastReadinessEndpoint;
    private boolean localEdgeRegistered;
    private String lastErrorMessage;

    public HarnessHubProcessManager(Map<String, String> env, Path workingDir) {
        this(env, workingDir, null);
    }

    public HarnessHubProcessManager(Map<String, String> env, Path workingDir,
                                    LocalEdgeRegistrar localEdgeRegistrar) {
        this(env, workingDir, MobileRemoteAccessService.resolveDefaultAi4jHome(),
                new HarnessHubProcessSupport.SystemProcessLauncher(),
                new HarnessHubProcessSupport.HttpReadinessProber(),
                localEdgeRegistrar,
                new HarnessHubProcessSupport.SystemExternalPidStopper(),
                DEFAULT_READINESS_TIMEOUT_MS, DEFAULT_POLL_INTERVAL_MS, DEFAULT_STOP_TIMEOUT_MS);
    }

    public HarnessHubProcessManager(Map<String, String> env, Path workingDir, Path ai4jHome,
                                    ProcessLauncher launcher, ReadinessProber prober,
                                    LocalEdgeRegistrar localEdgeRegistrar,
                                    ExternalPidStopper externalPidStopper,
                                    long readinessTimeoutMs, long pollIntervalMs, long stopTimeoutMs) {
        this.env = env == null
                ? Collections.<String, String>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, String>(env));
        this.workingDir = workingDir == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workingDir.toAbsolutePath().normalize();
        this.ai4jHome = ai4jHome == null
                ? MobileRemoteAccessService.resolveDefaultAi4jHome()
                : ai4jHome.toAbsolutePath().normalize();
        this.launcher = launcher == null ? new HarnessHubProcessSupport.SystemProcessLauncher() : launcher;
        this.prober = prober == null ? new HarnessHubProcessSupport.HttpReadinessProber() : prober;
        this.localEdgeRegistrar = localEdgeRegistrar;
        this.externalPidStopper = externalPidStopper == null
                ? new HarnessHubProcessSupport.SystemExternalPidStopper() : externalPidStopper;
        this.readinessTimeoutMs = Math.max(100L, readinessTimeoutMs);
        this.pollIntervalMs = Math.max(10L, pollIntervalMs);
        this.stopTimeoutMs = Math.max(100L, stopTimeoutMs);
        this.activePort = resolveDefaultPort();
        this.activeDataDir = resolveDefaultDataDir();
    }

    public HubStatus status() {
        synchronized (lock) {
            Path jar = resolveHubJar(activeJarPath == null ? null : activeJarPath.toString());
            if (activeProcess != null) {
                if (activeProcess.isAlive()) {
                    ProbeResult probe = prober.probe(HarnessHubProcessSupport.buildLocalUrl(activePort), 2000L);
                    if (probe != null && probe.isReady()) {
                        lastReadinessEndpoint = probe.getEndpoint();
                        return buildStatus(HubState.RUNNING, true, true, true, jar, activePort,
                                activeDataDir, activeNoUi, activeProcess.pid(), probe.getEndpoint(),
                                activeLogFile, startedAtEpochMs, localEdgeRegistered,
                                "Local ai4j-harness-hub is running and ready.", null);
                    }
                    return buildStatus(HubState.DEGRADED, true, true, false, jar, activePort,
                            activeDataDir, activeNoUi, activeProcess.pid(), lastReadinessEndpoint,
                            activeLogFile, startedAtEpochMs, localEdgeRegistered,
                            probe == null ? "Readiness probe returned no result." : probe.getMessage(), null);
                }
                Integer exitCode = activeProcess.exitCode();
                activeProcess = null;
                localEdgeRegistered = false;
                HarnessHubProcessSupport.deleteStateFile(activeDataDir);
                String msg = "Managed ai4j-harness-hub exited unexpectedly"
                        + (exitCode != null ? " (exitCode=" + exitCode + ")" : ".");
                lastErrorMessage = msg;
                return jar == null
                        ? unavailableStatus(activePort, activeDataDir, activeNoUi)
                        : buildStatus(HubState.ERROR, true, false, false, jar, activePort,
                                activeDataDir, activeNoUi, null, null, activeLogFile, null, false, msg, null);
            }

            HarnessHubProcessSupport.PersistedState persisted = HarnessHubProcessSupport.readStateFile(activeDataDir);
            if (persisted != null) {
                ProbeResult probe = prober.probe(HarnessHubProcessSupport.buildLocalUrl(persisted.port), 1500L);
                if (probe != null && probe.isReady()) {
                    Path pJar = persisted.jarPath != null ? Paths.get(persisted.jarPath) : jar;
                    Path pDir = persisted.dataDir != null ? Paths.get(persisted.dataDir) : activeDataDir;
                    Path pLog = persisted.logFile != null ? Paths.get(persisted.logFile) : null;
                    return buildStatus(HubState.RUNNING, pJar != null || jar != null, true, true,
                            pJar != null ? pJar : jar, persisted.port, pDir, persisted.noUi,
                            persisted.pid, probe.getEndpoint(), pLog, persisted.startedAtEpochMs,
                            localEdgeRegistered, "Local ai4j-harness-hub is running.", null);
                }
                HarnessHubProcessSupport.deleteStateFile(activeDataDir);
            }

            if (jar == null) {
                return unavailableStatus(activePort, activeDataDir, activeNoUi);
            }
            return buildStatus(HubState.STOPPED, true, false, false, jar, activePort,
                    activeDataDir, activeNoUi, null, null, activeLogFile, null, false,
                    lastErrorMessage != null ? lastErrorMessage : "Local ai4j-harness-hub is stopped.", null);
        }
    }

    public HubStatus start(StartRequest request) {
        synchronized (lock) {
            int targetPort = resolvePort(request == null ? null : request.getPort());
            Path targetDataDir = resolveDataDir(request == null ? null : request.getDataDir());
            boolean targetNoUi = request != null && Boolean.TRUE.equals(request.getNoUi());
            boolean registerEdge = request == null || request.getAutoRegisterLocalEdge() == null
                    || request.getAutoRegisterLocalEdge().booleanValue();

            Path jar = resolveHubJar(request == null ? null : request.getJarPath());
            if (jar == null) {
                activePort = targetPort;
                activeDataDir = targetDataDir;
                activeNoUi = targetNoUi;
                return unavailableStatus(targetPort, targetDataDir, targetNoUi);
            }
            if (activeProcess != null && activeProcess.isAlive()) {
                return status();
            }
            HarnessHubProcessSupport.PersistedState existing = HarnessHubProcessSupport.readStateFile(targetDataDir);
            if (existing != null) {
                ProbeResult existingProbe = prober.probe(HarnessHubProcessSupport.buildLocalUrl(existing.port), 1500L);
                if (existingProbe != null && existingProbe.isReady()) {
                    activePort = existing.port;
                    activeDataDir = targetDataDir;
                    activeNoUi = existing.noUi;
                    activeJarPath = jar;
                    return status();
                }
                HarnessHubProcessSupport.deleteStateFile(targetDataDir);
            }

            try {
                Files.createDirectories(targetDataDir);
                Path logDir = targetDataDir.resolve("logs");
                Files.createDirectories(logDir);
                Path logFile = logDir.resolve("hub.log");

                List<String> command = buildLaunchCommand(jar, targetPort, targetDataDir, targetNoUi);
                ManagedHubProcess proc = launcher.launch(command, targetDataDir, env, logFile);

                this.activeProcess = proc;
                this.activePort = targetPort;
                this.activeDataDir = targetDataDir;
                this.activeNoUi = targetNoUi;
                this.activeJarPath = jar;
                this.activeLogFile = logFile;
                this.startedAtEpochMs = Long.valueOf(System.currentTimeMillis());
                this.lastReadinessEndpoint = null;
                this.lastErrorMessage = null;
                this.localEdgeRegistered = false;

                String hubUrl = HarnessHubProcessSupport.buildLocalUrl(targetPort);
                ProbeResult readiness = awaitReadiness(proc, hubUrl);
                if (!proc.isAlive()) {
                    Integer exit = proc.exitCode();
                    this.activeProcess = null;
                    this.startedAtEpochMs = null;
                    HarnessHubProcessSupport.deleteStateFile(targetDataDir);
                    String errMsg = "ai4j-harness-hub exited before becoming ready"
                            + (exit != null ? " (exitCode=" + exit + ")" : "") + "; check log: " + logFile;
                    this.lastErrorMessage = errMsg;
                    return buildStatus(HubState.ERROR, true, false, false, jar, targetPort,
                            targetDataDir, targetNoUi, null, null, logFile, null, false, errMsg, null);
                }

                HarnessHubProcessSupport.writeStateFile(targetDataDir, new HarnessHubProcessSupport.PersistedState(
                        targetPort, targetDataDir.toString(), jar.toString(), targetNoUi,
                        proc.pid(), logFile.toString(), startedAtEpochMs));

                if (readiness != null && readiness.isReady()) {
                    this.lastReadinessEndpoint = readiness.getEndpoint();
                    if (registerEdge && localEdgeRegistrar != null) {
                        try {
                            this.localEdgeRegistered = localEdgeRegistrar.registerLocalEdge(
                                    hubUrl,
                                    HarnessHubProcessSupport.resolveLocalEdgeNodeId(),
                                    Arrays.asList("primary", "local"));
                        } catch (RuntimeException ignored) {
                            this.localEdgeRegistered = false;
                        }
                    }
                    return buildStatus(HubState.RUNNING, true, true, true, jar, targetPort,
                            targetDataDir, targetNoUi, proc.pid(), readiness.getEndpoint(), logFile,
                            startedAtEpochMs, localEdgeRegistered,
                            "Local ai4j-harness-hub started and passed readiness probe.", null);
                }

                String timeoutMsg = "ai4j-harness-hub process is alive but readiness probe timed out after "
                        + readinessTimeoutMs + "ms.";
                this.lastErrorMessage = timeoutMsg;
                return buildStatus(HubState.DEGRADED, true, true, false, jar, targetPort,
                        targetDataDir, targetNoUi, proc.pid(), null, logFile, startedAtEpochMs,
                        false, timeoutMsg, null);
            } catch (IOException ex) {
                this.lastErrorMessage = "Failed to start ai4j-harness-hub: " + ex.getMessage();
                return buildStatus(HubState.ERROR, true, false, false, jar, targetPort,
                        targetDataDir, targetNoUi, null, null, activeLogFile, null, false,
                        this.lastErrorMessage, null);
            }
        }
    }

    public HubStatus stop() {
        synchronized (lock) {
            Path jar = resolveHubJar(activeJarPath == null ? null : activeJarPath.toString());
            if (activeProcess != null) {
                try {
                    activeProcess.stopGracefully(stopTimeoutMs);
                } finally {
                    activeProcess = null;
                    startedAtEpochMs = null;
                    lastReadinessEndpoint = null;
                    localEdgeRegistered = false;
                    HarnessHubProcessSupport.deleteStateFile(activeDataDir);
                }
            } else {
                HarnessHubProcessSupport.PersistedState persisted = HarnessHubProcessSupport.readStateFile(activeDataDir);
                if (persisted != null) {
                    if (persisted.pid != null && persisted.pid.longValue() > 0L) {
                        externalPidStopper.stopPid(persisted.pid.longValue(), stopTimeoutMs);
                    }
                    HarnessHubProcessSupport.deleteStateFile(activeDataDir);
                }
                startedAtEpochMs = null;
                lastReadinessEndpoint = null;
                localEdgeRegistered = false;
            }
            lastErrorMessage = null;
            return jar == null
                    ? unavailableStatus(activePort, activeDataDir, activeNoUi)
                    : buildStatus(HubState.STOPPED, true, false, false, jar, activePort,
                            activeDataDir, activeNoUi, null, null, activeLogFile, null, false,
                            "Local ai4j-harness-hub stopped.", null);
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (activeProcess != null) {
                try {
                    activeProcess.stopGracefully(stopTimeoutMs);
                } finally {
                    activeProcess = null;
                    startedAtEpochMs = null;
                    localEdgeRegistered = false;
                    HarnessHubProcessSupport.deleteStateFile(activeDataDir);
                }
            }
        }
    }

    public List<String> buildLaunchCommand(Path jar, int port, Path dataDir, boolean noUi) {
        List<String> cmd = new ArrayList<String>();
        cmd.add(resolveJavaBinary());
        cmd.add("-jar");
        cmd.add(jar.toAbsolutePath().normalize().toString());
        cmd.add("--server.port=" + port);
        cmd.add("--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath().normalize().toString());
        if (noUi) {
            cmd.add("--no-ui");
        }
        return cmd;
    }

    public Path resolveHubJar(String explicitPath) {
        List<Path> candidates = new ArrayList<Path>();
        addCandidate(candidates, explicitPath);
        addCandidate(candidates, lookupEnv(ENV_HUB_JAR));
        addCandidate(candidates, System.getProperty(PROP_HUB_JAR));
        Path cliDir = HarnessHubProcessSupport.resolveCodeSourceDir(HarnessHubProcessManager.class);
        if (cliDir != null) {
            candidates.add(cliDir.resolve(DEFAULT_JAR_NAME));
        }
        candidates.add(ai4jHome.resolve("hub").resolve(DEFAULT_JAR_NAME));
        candidates.add(workingDir.resolve(DEFAULT_JAR_NAME));
        for (Path candidate : candidates) {
            if (candidate != null && Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    private ProbeResult awaitReadiness(ManagedHubProcess proc, String hubUrl) {
        long deadline = System.currentTimeMillis() + readinessTimeoutMs;
        ProbeResult last = null;
        while (System.currentTimeMillis() <= deadline) {
            if (!proc.isAlive()) {
                return last;
            }
            last = prober.probe(hubUrl, Math.min(2000L, Math.max(200L, readinessTimeoutMs)));
            if (last != null && last.isReady()) {
                return last;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0L) {
                break;
            }
            try {
                Thread.sleep(Math.min(pollIntervalMs, remaining));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return last;
    }

    private HubStatus unavailableStatus(int port, Path dataDir, boolean noUi) {
        String guidance = "ai4j-harness-hub.jar not found. Set " + ENV_HUB_JAR
                + "=/path/to/ai4j-harness-hub.jar or place " + DEFAULT_JAR_NAME
                + " next to ai4j-cli.jar or under " + ai4jHome.resolve("hub") + ".";
        return buildStatus(HubState.UNAVAILABLE, false, false, false, null, port, dataDir, noUi,
                null, null, null, null, false,
                "ai4j-harness-hub JAR is not installed on this machine.", guidance);
    }

    private HubStatus buildStatus(HubState state, boolean installed, boolean running, boolean healthy,
                                  Path jar, int port, Path dataDir, boolean noUi, Long pid,
                                  String readinessEndpoint, Path logFile, Long startedAt,
                                  boolean edgeRegistered, String message, String installGuidance) {
        String hubUrl = HarnessHubProcessSupport.buildLocalUrl(port);
        String lanUrl = HarnessHubProcessSupport.buildLanUrl(port);
        String nodeId = HarnessHubProcessSupport.resolveLocalEdgeNodeId();
        String localCmd = "ai4j-cli serve --fleet-center " + hubUrl
                + " --fleet-node-id " + nodeId + " --fleet-tags primary,local";
        String peerCmd = "ai4j-cli serve --fleet-center " + lanUrl
                + " --fleet-token <NODE_TOKEN> --fleet-node-id laptop-b --fleet-tags worker";
        return new HubStatus(state, installed, running, healthy,
                jar == null ? null : jar.toString(), port,
                dataDir == null ? null : dataDir.toString(), noUi, pid, hubUrl, lanUrl,
                readinessEndpoint, logFile == null ? null : logFile.toString(), startedAt,
                System.currentTimeMillis(), edgeRegistered, nodeId, localCmd, peerCmd,
                message, installGuidance);
    }

    private int resolveDefaultPort() {
        String raw = lookupEnv(ENV_HUB_PORT);
        if (raw != null) {
            try {
                int parsed = Integer.parseInt(raw.trim());
                if (parsed >= 1 && parsed <= 65535) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
                // Fall back to default port.
            }
        }
        return DEFAULT_PORT;
    }

    private int resolvePort(Integer requestedPort) {
        if (requestedPort == null) {
            return activePort > 0 ? activePort : resolveDefaultPort();
        }
        int port = requestedPort.intValue();
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("port must be between 1 and 65535, got: " + port);
        }
        return port;
    }

    private Path resolveDefaultDataDir() {
        String raw = lookupEnv(ENV_HUB_DATA_DIR);
        if (raw != null && !raw.trim().isEmpty()) {
            return resolvePath(raw.trim());
        }
        return ai4jHome.resolve("harness-hub").toAbsolutePath().normalize();
    }

    private Path resolveDataDir(String requestedDir) {
        if (requestedDir == null || requestedDir.trim().isEmpty()) {
            return activeDataDir != null ? activeDataDir : resolveDefaultDataDir();
        }
        return resolvePath(requestedDir.trim());
    }

    private Path resolvePath(String raw) {
        Path path = Paths.get(raw);
        if (!path.isAbsolute()) {
            path = workingDir.resolve(path);
        }
        return path.toAbsolutePath().normalize();
    }

    private void addCandidate(List<Path> list, String raw) {
        if (raw != null && !raw.trim().isEmpty()) {
            list.add(resolvePath(raw.trim()));
        }
    }

    private String lookupEnv(String key) {
        if (key == null) {
            return null;
        }
        if (env.containsKey(key)) {
            String value = env.get(key);
            return value == null || value.trim().isEmpty() ? null : value.trim();
        }
        String sys = System.getenv(key);
        return sys == null || sys.trim().isEmpty() ? null : sys.trim();
    }

    private String resolveJavaBinary() {
        String fromEnv = lookupEnv(ENV_HUB_JAVA);
        if (fromEnv != null) {
            return fromEnv;
        }
        String javaHome = System.getProperty("java.home");
        if (javaHome != null && !javaHome.trim().isEmpty()) {
            boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            Path bin = Paths.get(javaHome, "bin", win ? "java.exe" : "java");
            if (Files.isRegularFile(bin)) {
                return bin.toAbsolutePath().normalize().toString();
            }
        }
        return "java";
    }
}
