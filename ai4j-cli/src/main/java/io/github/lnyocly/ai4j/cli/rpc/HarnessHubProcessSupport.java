package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Low-level process launcher, HTTP readiness prober, host/LAN URL detection,
 * and runtime state persistence helpers for {@link HarnessHubProcessManager}.
 */
final class HarnessHubProcessSupport {

    private static final String STATE_FILE_NAME = "hub-runtime.json";

    private HarnessHubProcessSupport() {
    }

    static Path resolveCodeSourceDir(Class<?> anchorClass) {
        try {
            CodeSource source = anchorClass.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            Path loc = Paths.get(source.getLocation().toURI()).toAbsolutePath().normalize();
            return Files.isDirectory(loc) ? loc : loc.getParent();
        } catch (URISyntaxException | SecurityException | IllegalArgumentException ex) {
            return null;
        }
    }

    static String resolveLocalEdgeNodeId() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            if (host != null && !host.trim().isEmpty()) {
                String cleaned = host.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
                if (!cleaned.isEmpty()) {
                    return "primary-" + cleaned;
                }
            }
        } catch (Exception ignored) {
            // Fall back to default primary node id.
        }
        return "primary-local";
    }

    static String buildLocalUrl(int port) {
        return "http://127.0.0.1:" + port;
    }

    static String buildLanUrl(int port) {
        String lanIp = detectLanIpv4();
        return "http://" + (lanIp != null ? lanIp : "127.0.0.1") + ":" + port;
    }

    private static String detectLanIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) {
                return null;
            }
            while (ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall back to loopback.
        }
        return null;
    }

    static void writeStateFile(Path dataDir, PersistedState state) {
        if (dataDir == null || state == null) {
            return;
        }
        try {
            Files.createDirectories(dataDir);
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("port", Integer.valueOf(state.port));
            map.put("dataDir", state.dataDir);
            map.put("jarPath", state.jarPath);
            map.put("noUi", Boolean.valueOf(state.noUi));
            map.put("pid", state.pid);
            map.put("logFile", state.logFile);
            map.put("startedAtEpochMs", state.startedAtEpochMs);
            Files.write(dataDir.resolve(STATE_FILE_NAME), CliJson.toJson(map).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Best-effort runtime metadata persistence.
        }
    }

    static PersistedState readStateFile(Path dataDir) {
        if (dataDir == null) {
            return null;
        }
        Path file = dataDir.resolve(STATE_FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            ObjectNode node = CliJson.parseObject(raw);
            if (node == null) {
                return null;
            }
            int port = node.has("port")
                    ? node.get("port").asInt(HarnessHubProcessManager.DEFAULT_PORT)
                    : HarnessHubProcessManager.DEFAULT_PORT;
            String dir = CliJson.getString(node, "dataDir");
            String jar = CliJson.getString(node, "jarPath");
            boolean noUi = CliJson.getBooleanValue(node, "noUi");
            Long pid = node.has("pid") && node.get("pid").isNumber() ? Long.valueOf(node.get("pid").asLong()) : null;
            String logFile = CliJson.getString(node, "logFile");
            JsonNode startedNode = node.get("startedAtEpochMs");
            Long started = startedNode != null && startedNode.isNumber()
                    ? Long.valueOf(startedNode.asLong()) : null;
            return new PersistedState(port, dir, jar, noUi, pid, logFile, started);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    static void deleteStateFile(Path dataDir) {
        if (dataDir == null) {
            return;
        }
        try {
            Files.deleteIfExists(dataDir.resolve(STATE_FILE_NAME));
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    static final class PersistedState {
        final int port;
        final String dataDir;
        final String jarPath;
        final boolean noUi;
        final Long pid;
        final String logFile;
        final Long startedAtEpochMs;

        PersistedState(int port, String dataDir, String jarPath, boolean noUi,
                       Long pid, String logFile, Long startedAtEpochMs) {
            this.port = port;
            this.dataDir = dataDir;
            this.jarPath = jarPath;
            this.noUi = noUi;
            this.pid = pid;
            this.logFile = logFile;
            this.startedAtEpochMs = startedAtEpochMs;
        }
    }

    static final class HttpReadinessProber implements HarnessHubProcessManager.ReadinessProber {
        @Override
        public HarnessHubProcessManager.ProbeResult probe(String baseUrl, long timeoutMs) {
            String cleanBase = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
            int timeout = (int) Math.max(200L, Math.min(5000L, timeoutMs));
            HarnessHubProcessManager.ProbeResult primary = checkEndpoint(
                    cleanBase, HarnessHubProcessManager.READINESS_PATH, timeout);
            if (primary.isReady()) {
                return primary;
            }
            HarnessHubProcessManager.ProbeResult fallback = checkEndpoint(
                    cleanBase, HarnessHubProcessManager.FALLBACK_READINESS_PATH, timeout);
            return fallback.isReady() ? fallback : primary;
        }

        private static HarnessHubProcessManager.ProbeResult checkEndpoint(String baseUrl, String path, int timeoutMs) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(baseUrl + path).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                conn.setRequestProperty("Accept", "application/json");
                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    return HarnessHubProcessManager.ProbeResult.ready(path, code);
                }
                return HarnessHubProcessManager.ProbeResult.notReady(path, code, "HTTP " + code + " on " + path);
            } catch (IOException ex) {
                return HarnessHubProcessManager.ProbeResult.notReady(path, 0, ex.getMessage());
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
    }

    static final class SystemProcessLauncher implements HarnessHubProcessManager.ProcessLauncher {
        @Override
        public HarnessHubProcessManager.ManagedHubProcess launch(List<String> command,
                                                                 Path workingDir,
                                                                 Map<String, String> extraEnv,
                                                                 Path logFile) throws IOException {
            ProcessBuilder pb = new ProcessBuilder(command);
            if (workingDir != null) {
                pb.directory(workingDir.toFile());
            }
            if (extraEnv != null && !extraEnv.isEmpty()) {
                pb.environment().putAll(extraEnv);
            }
            pb.redirectErrorStream(true);
            if (logFile != null) {
                Path parent = logFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
            }
            return new JvmManagedHubProcess(pb.start());
        }
    }

    private static final class JvmManagedHubProcess implements HarnessHubProcessManager.ManagedHubProcess {
        private final Process process;

        JvmManagedHubProcess(Process process) {
            this.process = process;
        }

        @Override
        public boolean isAlive() {
            return process.isAlive();
        }

        @Override
        public Long pid() {
            try {
                Method pidMethod = Process.class.getMethod("pid");
                Object result = pidMethod.invoke(process);
                if (result instanceof Long) {
                    return (Long) result;
                }
            } catch (ReflectiveOperationException | SecurityException | UnsupportedOperationException ignored) {
                // Pure Java 8 does not expose Process.pid().
            }
            return null;
        }

        @Override
        public Integer exitCode() {
            if (process.isAlive()) {
                return null;
            }
            try {
                return Integer.valueOf(process.exitValue());
            } catch (IllegalThreadStateException ex) {
                return null;
            }
        }

        @Override
        public void stopGracefully(long timeoutMs) {
            if (!process.isAlive()) {
                return;
            }
            process.destroy();
            try {
                if (!process.waitFor(Math.max(100L, timeoutMs), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(2000L, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }

    static final class SystemExternalPidStopper implements HarnessHubProcessManager.ExternalPidStopper {
        @Override
        public boolean stopPid(long pid, long timeoutMs) {
            if (pid <= 0L) {
                return false;
            }
            boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            List<String> cmd = win
                    ? Arrays.asList("taskkill", "/PID", String.valueOf(pid), "/T", "/F")
                    : Arrays.asList("kill", "-TERM", String.valueOf(pid));
            try {
                Process killer = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                return killer.waitFor(Math.max(500L, timeoutMs), TimeUnit.MILLISECONDS)
                        && killer.exitValue() == 0;
            } catch (IOException | InterruptedException ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                return false;
            }
        }
    }
}
