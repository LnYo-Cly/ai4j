package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * CLI entry point for {@code ai4j-cli serve}, starting the shared single-JVM multi-workspace
 * HTTP REST + SSE daemon for {@code ai4j-tui} and future web/mobile clients.
 */
public class ServeCommand {

    private final Map<String, String> env;
    private final Properties properties;
    private final Path currentDirectory;

    public ServeCommand(Map<String, String> env, Properties properties, Path currentDirectory) {
        this.env = env;
        this.properties = properties;
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
    }

    public int run(List<String> args, OutputStream out, OutputStream err) {
        boolean help = false;
        boolean noSession = false;
        boolean verbose = false;
        boolean noAuth = false;
        boolean standaloneService = false;
        boolean noDaemonFile = false;
        boolean cors = true;
        boolean openBrowser = false;
        boolean warmupExit = false;
        Map<String, String> values = new LinkedHashMap<String, String>();

        try {
            if (args != null) {
                for (int i = 0; i < args.size(); i++) {
                    String arg = args.get(i);
                    if ("-h".equals(arg) || "--help".equals(arg)) {
                        help = true;
                        continue;
                    }
                    if (!arg.startsWith("--")) {
                        throw new IllegalArgumentException("Unsupported argument: " + arg);
                    }
                    String option = arg.substring(2);
                    String value = null;
                    int eq = option.indexOf('=');
                    if (eq >= 0) {
                        value = option.substring(eq + 1);
                        option = option.substring(0, eq);
                    }
                    if ("no-session".equals(option)) {
                        noSession = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("verbose".equals(option)) {
                        verbose = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("no-auth".equals(option)) {
                        noAuth = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("standalone-service".equals(option)) {
                        standaloneService = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("no-daemon-file".equals(option)) {
                        noDaemonFile = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("cors".equals(option)) {
                        cors = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("open".equals(option)) {
                        openBrowser = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("warmup-exit".equals(option)) {
                        warmupExit = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("fleet-worktree".equals(option)) {
                        values.put("fleet-worktree", value == null ? "true" : value);
                        continue;
                    }
                    if ("fleet-auto-accept".equals(option)) {
                        values.put("fleet-auto-accept", value == null ? "true" : value);
                        continue;
                    }
                    if (value == null) {
                        if (i + 1 >= args.size() || args.get(i + 1).startsWith("--")) {
                            throw new IllegalArgumentException("Missing value for --" + option);
                        }
                        value = args.get(++i);
                    }
                    values.put(option, value);
                }
            }
            if (help) {
                printHelp(err);
                return 0;
            }

            String host = firstNonBlank(values.get("host"), envValue("AI4J_SERVE_HOST"), "127.0.0.1");
            int port = parsePort(firstNonBlank(values.get("port"), envValue("AI4J_SERVE_PORT"), "0"));
            String tokenFileRaw = firstNonBlank(values.get("token-file"), envValue("AI4J_TOKEN_FILE"));
            Path tokenFile = tokenFileRaw != null
                    ? Paths.get(tokenFileRaw).toAbsolutePath().normalize()
                    : (standaloneService ? StandaloneDaemonAuthSupport.defaultTokenFilePath() : null);
            String token = StandaloneDaemonAuthSupport.resolveDaemonToken(
                    standaloneService,
                    noAuth,
                    values.get("token"),
                    envValue("AI4J_SERVE_TOKEN"),
                    tokenFile
            );
            String lockFileRaw = firstNonBlank(values.get("lock-file"), envValue("AI4J_LOCK_FILE"));
            final Path lockFile = lockFileRaw != null
                    ? Paths.get(lockFileRaw).toAbsolutePath().normalize()
                    : (standaloneService ? StandaloneDaemonAuthSupport.defaultLockFilePath() : null);
            final String lifecycleMode = standaloneService
                    ? StandaloneDaemonAuthSupport.MODE_STANDALONE_LOCAL_SERVICE
                    : StandaloneDaemonAuthSupport.MODE_DESKTOP_MANAGED;
            final String appVersion = firstNonBlank(envValue("AI4J_APP_VERSION"), propertyValue("ai4j.version"), "0.1.1");
            String workspaceRaw = firstNonBlank(
                    values.get("workspace"),
                    envValue("AI4J_WORKSPACE"),
                    propertyValue("ai4j.workspace"),
                    currentDirectory.toString()
            );
            Path workspacePath = Paths.get(workspaceRaw).toAbsolutePath().normalize();
            ApprovalMode approvalMode = ApprovalMode.parse(firstNonBlank(
                    values.get("approval"),
                    envValue("AI4J_APPROVAL"),
                    propertyValue("ai4j.approval"),
                    ApprovalMode.SAFE.getValue()
            ));
            Path daemonFile = noDaemonFile
                    ? null
                    : (values.get("daemon-file") != null
                            ? Paths.get(values.get("daemon-file")).toAbsolutePath().normalize()
                            : Ai4jHttpDaemonServer.defaultDaemonInfoPath());

            final Ai4jHttpDaemonServer server = new Ai4jHttpDaemonServer(
                    host,
                    port,
                    token,
                    workspacePath,
                    env,
                    properties,
                    values.get("provider"),
                    values.get("protocol"),
                    values.get("model"),
                    values.get("api-key"),
                    values.get("base-url"),
                    approvalMode,
                    noSession,
                    verbose,
                    cors,
                    daemonFile
            );

            if (values.get("web-dir") != null) {
                server.setWebRootDir(Paths.get(values.get("web-dir")).toAbsolutePath().normalize());
            }

            Thread shutdownHook = new Thread(new Runnable() {
                @Override
                public void run() {
                    cleanupLockAndClose(lockFile, server);
                }
            }, "ai4j-serve-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            try {
                server.start();
                if (lockFile != null) {
                    StandaloneDaemonAuthSupport.writeDaemonLockFileAtomic(
                            lockFile, server.getUrl(), server.getPort(), lifecycleMode, tokenFile, appVersion);
                }
                String fleetCenter = firstNonBlank(values.get("fleet-center"), envValue("AI4J_FLEET_CENTER"));
                if (fleetCenter != null) {
                    String fleetToken = firstNonBlank(values.get("fleet-token"), envValue("AI4J_FLEET_TOKEN"));
                    String fleetNodeId = firstNonBlank(values.get("fleet-node-id"), envValue("AI4J_FLEET_NODE_ID"));
                    String rawTags = firstNonBlank(values.get("fleet-tags"), envValue("AI4J_FLEET_TAGS"));
                    java.util.List<String> tags = new java.util.ArrayList<String>();
                    if (rawTags != null) {
                        for (String t : rawTags.split("[,\\s]+")) {
                            if (!t.trim().isEmpty()) {
                                tags.add(t.trim());
                            }
                        }
                    }
                    long pollMs = 3000L;
                    String pollRaw = values.get("fleet-poll-ms");
                    if (pollRaw != null && !pollRaw.trim().isEmpty()) {
                        pollMs = Long.parseLong(pollRaw.trim());
                    }
                    boolean fleetWorktree = !"false".equalsIgnoreCase(values.get("fleet-worktree"));
                    io.github.lnyocly.ai4j.cli.config.CliFleetEdgeDescriptor fleetDescriptor = null;
                    try {
                        fleetDescriptor = new io.github.lnyocly.ai4j.cli.provider.CliProviderConfigManager(workspacePath).resolveFleetEdgeDescriptor();
                    } catch (RuntimeException ignored) { }
                    String autoAcceptRaw = firstNonBlank(values.get("fleet-auto-accept"), envValue("AI4J_FLEET_AUTO_ACCEPT"));
                    Boolean fleetAutoAccept = autoAcceptRaw == null ? null : Boolean.valueOf("true".equalsIgnoreCase(autoAcceptRaw.trim()));
                    if (fleetAutoAccept == null && fleetDescriptor != null) fleetAutoAccept = fleetDescriptor.getAutoAccept();
                    String allowedRaw = firstNonBlank(values.get("fleet-allowed-agents"), envValue("AI4J_FLEET_ALLOWED_AGENTS"));
                    List<String> fleetAllowedAgents = null;
                    if (allowedRaw != null) {
                        fleetAllowedAgents = new java.util.ArrayList<String>();
                        for (String a : allowedRaw.split("[,\\s]+")) {
                            if (!a.trim().isEmpty()) fleetAllowedAgents.add(a.trim());
                        }
                    } else if (fleetDescriptor != null) {
                        fleetAllowedAgents = fleetDescriptor.getAllowedAgents();
                    }
                    String fleetTokenFileRaw = firstNonBlank(values.get("fleet-token-file"), envValue("AI4J_FLEET_TOKEN_FILE"));
                    String fleetRefreshUrl = firstNonBlank(values.get("fleet-refresh-url"), envValue("AI4J_FLEET_REFRESH_URL"));
                    FleetEdgeMultiCenterManager.AttachOptions attachOptions = new FleetEdgeMultiCenterManager.AttachOptions()
                            .centerUrl(fleetCenter).centerToken(fleetToken).nodeId(fleetNodeId).tags(tags)
                            .pollIntervalMs(pollMs).useWorktree(fleetWorktree)
                            .autoAccept(fleetAutoAccept).allowedAgents(fleetAllowedAgents)
                            .refreshUrl(fleetRefreshUrl)
                            .tokenFile(fleetTokenFileRaw == null ? null : Paths.get(fleetTokenFileRaw).toAbsolutePath().normalize());
                    server.attachFleetEdgeRunner(attachOptions);
                }
                writeLine(out, CliJson.toJson(server.buildReadyPayload()));
                if (warmupExit) {
                    runLocalWarmupProbes(server.getUrl(), token);
                    return 0;
                }
                if (openBrowser) {
                    String uiUrl = server.getUrl() + "/";
                    writeLine(err, "AI4J Desktop/Web Workbench ready at " + uiUrl);
                    openInSystemBrowser(uiUrl);
                }
                server.awaitShutdown();
                return 0;
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException ignored) {
                }
                cleanupLockAndClose(lockFile, server);
            }
        } catch (IllegalArgumentException ex) {
            writeLine(err, "Argument error: " + ex.getMessage());
            printHelp(err);
            return 2;
        } catch (Exception ex) {
            writeLine(err, "Serve failed: " + safeMessage(ex));
            return 1;
        }
    }

    static void cleanupLockAndClose(Path lockFile, Ai4jHttpDaemonServer server) {
        try {
            if (lockFile != null && server != null) {
                StandaloneDaemonAuthSupport.deleteOwnLockFile(lockFile, server.getPort());
            }
        } finally {
            if (server != null) {
                server.close();
            }
        }
    }

    private void printHelp(OutputStream err) {
        writeLine(err, "ai4j-cli serve");
        writeLine(err, "  Start a shared single-JVM multi-workspace HTTP REST + SSE daemon (OpenCode-style).");
        writeLine(err, "");
        writeLine(err, "Usage:");
        writeLine(err, "  ai4j-cli serve [--host 127.0.0.1] [--port 0] [--workspace <dir>] [--token <token>] [--no-auth]");
        writeLine(err, "                 [--standalone-service] [--token-file <path>] [--lock-file <path>]");
        writeLine(err, "                 [--warmup-exit] [--no-daemon-file] [--no-session]");
        writeLine(err, "                 [--fleet-center <url>] [--fleet-token <token>] [--fleet-node-id <id>] [--fleet-tags a,b]");
        writeLine(err, "                 [--fleet-poll-ms 3000] [--fleet-worktree=true|false]");
        writeLine(err, "                 [--fleet-auto-accept=true|false] [--fleet-allowed-agents a,b]");
        writeLine(err, "                 [--fleet-token-file <path>] [--fleet-refresh-url <url>]");
        writeLine(err, "");
        writeLine(err, "Endpoints:");
        writeLine(err, "  GET  /health             Liveness check");
        writeLine(err, "  GET  /doctor             Environment & Knowledge Base diagnostics JSON");
        writeLine(err, "  GET  /workspaces         List active workspaces hosted in this JVM");
        writeLine(err, "  GET  /config             Read current model provider config & presets");
        writeLine(err, "  POST /config/provider    Save & hot-reload model provider");
        writeLine(err, "  GET  /session/current    Get current workspace session snapshot");
        writeLine(err, "  POST /session/prompt     Submit prompt (streams events via /event SSE)");
        writeLine(err, "  POST /session/abort      Abort active turn");
        writeLine(err, "  POST /session/mode       Switch build / plan mode");
        writeLine(err, "  POST /session/approve    Approve or reject pending tool call");
        writeLine(err, "  GET  /event              SSE event stream (pass ?workspace=...&token=...)");
        writeLine(err, "  POST /rpc                Unified RPC dispatch ({ method, params })");
        writeLine(err, "  *    /knowledge/*        Knowledge Base V1/V2/V3 REST + SSE routes (also /api/knowledge/*):");
        writeLine(err, "                           datasets, documents, notes, search, sync, reindex, auto-tune, distill, wiki, models, mcp");
        writeLine(err, "  POST /shutdown           Stop the daemon cleanly");
    }

    private int parsePort(String raw) {
        try {
            int port = Integer.parseInt(raw.trim());
            if (port < 0 || port > 65535) {
                throw new IllegalArgumentException("Port out of range: " + port);
            }
            return port;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid port: " + raw);
        }
    }

    private String envValue(String key) {
        return env == null ? null : env.get(key);
    }

    private String propertyValue(String key) {
        return properties == null ? null : properties.getProperty(key);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
    }

    private static void writeLine(OutputStream stream, String line) {
        try {
            stream.write((line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
            stream.flush();
        } catch (IOException ignored) {
            // Stream already closed by peer
        }
    }

    private static void openInSystemBrowser(String url) {
        if (url == null || url.trim().isEmpty()) {
            return;
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        try {
            ProcessBuilder pb;
            if (os.contains("win")) {
                pb = new ProcessBuilder("cmd", "/c", "start", "", url);
            } else if (os.contains("mac")) {
                pb = new ProcessBuilder("open", url);
            } else {
                pb = new ProcessBuilder("xdg-open", url);
            }
            pb.start();
        } catch (IOException ignored) {
            // Best-effort browser open; URL is already printed to stderr
        }
    }

    private static void runLocalWarmupProbes(String baseUrl, String token) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            return;
        }
        String[] paths = new String[] {"/health", "/workspaces", "/config", "/session/current"};
        for (String path : paths) {
            java.net.HttpURLConnection conn = null;
            try {
                java.net.URL url = new java.net.URL(baseUrl + path);
                conn = (java.net.HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(3000);
                if (token != null && !token.trim().isEmpty()) {
                    conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_TOKEN, token);
                }
                int status = conn.getResponseCode();
                java.io.InputStream body = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                if (body != null) {
                    byte[] buf = new byte[1024];
                    while (body.read(buf) != -1) {
                        // Drain response to complete full HTTP + Jackson + Virtual Thread cycle
                    }
                    body.close();
                }
            } catch (IOException ignored) {
                // Best-effort warmup for AOT cache recording
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "unknown error";
        }
        String msg = ex.getMessage();
        return msg == null || msg.trim().isEmpty() ? ex.getClass().getSimpleName() : msg.trim();
    }
}
