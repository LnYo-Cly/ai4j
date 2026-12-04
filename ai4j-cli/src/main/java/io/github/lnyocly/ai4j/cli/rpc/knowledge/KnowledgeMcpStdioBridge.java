package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.Ai4jHttpDaemonServer;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight stdio-to-HTTP JSON-RPC 2.0 MCP bridge for {@code ai4j-cli kb-mcp}.
 *
 * <p>Reads newline-delimited JSON-RPC frames from {@code stdin}, forwards each frame to
 * {@code POST <daemonUrl>/api/knowledge/mcp} with optional {@code X-AI4J-Token} and
 * {@code X-AI4J-Session-Id} headers, and writes strictly valid single-line JSON-RPC responses
 * to {@code stdout}. All diagnostics and errors go exclusively to {@code stderr}, and token
 * values are never written to logs.</p>
 */
public final class KnowledgeMcpStdioBridge {

    private static final int DEFAULT_TIMEOUT_MS = 30000;
    private static final int JSONRPC_PARSE_ERROR = -32700;
    private static final int JSONRPC_BRIDGE_ERROR = -32000;

    private final Map<String, String> env;
    private final Path daemonInfoPath;

    public KnowledgeMcpStdioBridge(Map<String, String> env) {
        this(env, Ai4jHttpDaemonServer.defaultDaemonInfoPath());
    }

    public KnowledgeMcpStdioBridge(Map<String, String> env, Path daemonInfoPath) {
        this.env = env == null ? Collections.<String, String>emptyMap() : env;
        this.daemonInfoPath = daemonInfoPath;
    }

    public int run(List<String> args, InputStream in, OutputStream out, OutputStream err) {
        BufferedWriter errWriter = new BufferedWriter(new OutputStreamWriter(err, StandardCharsets.UTF_8));
        try {
            BridgeConfig config = parseArgs(args);
            if (config.help) {
                printHelp(errWriter);
                return 0;
            }
            if (isBlank(config.endpointUrl)) {
                writeErr(errWriter, "kb-mcp: missing daemon URL. Provide --url <daemonUrl> or set "
                        + KnowledgeMcpHandler.URL_ENV_VAR + ".");
                return 2;
            }
            return runBridgeLoop(config, in, out, errWriter);
        } catch (IllegalArgumentException ex) {
            writeErr(errWriter, "kb-mcp: " + ex.getMessage());
            return 2;
        } catch (IOException ex) {
            writeErr(errWriter, "kb-mcp: I/O error: " + safeMessage(ex));
            return 1;
        }
    }

    public int runBridgeLoop(BridgeConfig config, InputStream in, OutputStream out, BufferedWriter errWriter) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            ObjectNode reqNode = CliJson.parseObjectOrNull(trimmed);
            if (reqNode == null) {
                writeErr(errWriter, "kb-mcp: ignoring malformed JSON-RPC line on stdin");
                writeJsonLine(writer, buildErrorResponse(null, JSONRPC_PARSE_ERROR,
                        "Parse error: invalid JSON-RPC frame"));
                continue;
            }
            JsonNode idNode = reqNode.has("id") && !reqNode.get("id").isNull() ? reqNode.get("id") : null;
            try {
                HttpResult resp = postJsonRpc(config, trimmed);
                if (resp.status == 202 || resp.status == 204 || isBlank(resp.body)) {
                    if (idNode != null) {
                        writeJsonLine(writer, buildEmptyResultResponse(idNode));
                    }
                    continue;
                }
                if (resp.status >= 200 && resp.status < 300) {
                    ObjectNode parsed = CliJson.parseObjectOrNull(resp.body);
                    if (parsed != null) {
                        writeJsonLine(writer, parsed);
                    } else {
                        writeErr(errWriter, "kb-mcp: non-JSON response from daemon (HTTP " + resp.status + ")");
                        if (idNode != null) {
                            writeJsonLine(writer, buildErrorResponse(idNode, JSONRPC_BRIDGE_ERROR,
                                    "Bridge received non-JSON response from daemon"));
                        }
                    }
                } else {
                    String errSummary = extractHttpErrorSummary(resp.status, resp.body);
                    writeErr(errWriter, "kb-mcp: " + errSummary);
                    if (idNode != null) {
                        writeJsonLine(writer, buildErrorResponse(idNode, JSONRPC_BRIDGE_ERROR, errSummary));
                    }
                }
            } catch (IOException ex) {
                String msg = "Bridge HTTP transport error: " + safeMessage(ex);
                writeErr(errWriter, "kb-mcp: " + msg);
                if (idNode != null) {
                    writeJsonLine(writer, buildErrorResponse(idNode, JSONRPC_BRIDGE_ERROR, msg));
                }
            }
        }
        writer.flush();
        return 0;
    }

    BridgeConfig parseArgs(List<String> args) {
        boolean help = false;
        String urlArg = null;
        String tokenArg = null;
        String tokenEnvArg = null;
        String sessionIdArg = null;
        String workspaceArg = null;
        int timeoutMs = DEFAULT_TIMEOUT_MS;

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
                String opt = arg.substring(2);
                String val = null;
                int eq = opt.indexOf('=');
                if (eq >= 0) {
                    val = opt.substring(eq + 1);
                    opt = opt.substring(0, eq);
                }
                if (val == null) {
                    if (i + 1 >= args.size()) {
                        throw new IllegalArgumentException("Missing value for --" + opt);
                    }
                    val = args.get(++i);
                }
                if ("url".equals(opt)) {
                    urlArg = val;
                } else if ("token".equals(opt)) {
                    tokenArg = val;
                } else if ("token-env".equals(opt)) {
                    tokenEnvArg = val;
                } else if ("session-id".equals(opt)) {
                    sessionIdArg = val;
                } else if ("workspace".equals(opt)) {
                    workspaceArg = val;
                } else if ("timeout-ms".equals(opt)) {
                    timeoutMs = parsePositiveInt(val, "timeout-ms");
                } else {
                    throw new IllegalArgumentException("Unknown option: --" + opt);
                }
            }
        }

        if (help) {
            return new BridgeConfig(true, null, null, null, null, timeoutMs);
        }

        String rawUrl = firstNonBlank(urlArg, envValue(KnowledgeMcpHandler.URL_ENV_VAR));
        ObjectNode daemonInfo = null;
        boolean urlFromDaemonFile = false;
        if (isBlank(rawUrl)) {
            daemonInfo = readDaemonInfoQuietly();
            if (daemonInfo != null) {
                rawUrl = CliJson.getString(daemonInfo, "url");
                urlFromDaemonFile = !isBlank(rawUrl);
            }
        }

        String resolvedToken = trimToNull(tokenArg);
        if (resolvedToken == null && !isBlank(tokenEnvArg)) {
            resolvedToken = trimToNull(envValue(tokenEnvArg.trim()));
        }
        if (resolvedToken == null && isBlank(tokenEnvArg)) {
            resolvedToken = trimToNull(envValue(KnowledgeMcpHandler.TOKEN_ENV_VAR));
        }
        if (resolvedToken == null && urlFromDaemonFile && daemonInfo != null) {
            resolvedToken = trimToNull(CliJson.getString(daemonInfo, "token"));
        }

        String resolvedSessionId = firstNonBlank(sessionIdArg, envValue("AI4J_SESSION_ID"));
        String resolvedWorkspace = firstNonBlank(workspaceArg, envValue("AI4J_WORKSPACE"));
        String endpointUrl = normalizeMcpEndpointUrl(rawUrl);
        return new BridgeConfig(false, endpointUrl, resolvedToken, resolvedSessionId, resolvedWorkspace, timeoutMs);
    }

    static String normalizeMcpEndpointUrl(String rawUrl) {
        if (isBlank(rawUrl)) {
            return null;
        }
        String u = rawUrl.trim();
        String queryPart = null;
        int qIdx = u.indexOf('?');
        if (qIdx >= 0) {
            queryPart = u.substring(qIdx);
            u = u.substring(0, qIdx);
        }
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (!u.endsWith("/api/knowledge/mcp") && !u.endsWith("/knowledge/mcp")) {
            u = u + "/api/knowledge/mcp";
        }
        return queryPart == null ? u : (u + queryPart);
    }

    private static String appendWorkspaceQueryIfAbsent(String endpointUrl, String encodedWorkspace) {
        if (isBlank(endpointUrl) || isBlank(encodedWorkspace)) {
            return endpointUrl;
        }
        int qIdx = endpointUrl.indexOf('?');
        if (qIdx >= 0) {
            String query = endpointUrl.substring(qIdx + 1);
            for (String pair : query.split("&")) {
                if (pair.equals("workspace") || pair.startsWith("workspace=")) {
                    return endpointUrl;
                }
            }
            return endpointUrl + (query.isEmpty() ? "" : "&") + "workspace=" + encodedWorkspace;
        }
        return endpointUrl + "?workspace=" + encodedWorkspace;
    }

    private HttpResult postJsonRpc(BridgeConfig config, String jsonBody) throws IOException {
        String encodedWorkspace = isBlank(config.workspace)
                ? null : KnowledgeMcpHandler.encodePercentUtf8(config.workspace);
        String targetUrl = appendWorkspaceQueryIfAbsent(config.endpointUrl, encodedWorkspace);
        HttpURLConnection conn = (HttpURLConnection) new URL(targetUrl).openConnection();
        conn.setConnectTimeout(config.timeoutMs);
        conn.setReadTimeout(config.timeoutMs);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");
        if (!isBlank(config.token)) {
            conn.setRequestProperty("X-AI4J-Token", config.token);
        }
        if (!isBlank(config.sessionId)) {
            conn.setRequestProperty("X-AI4J-Session-Id", config.sessionId);
        }
        if (!isBlank(encodedWorkspace)) {
            conn.setRequestProperty("X-AI4J-Workspace-Utf8", encodedWorkspace);
        }
        try {
            byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream reqOut = conn.getOutputStream()) {
                reqOut.write(payload);
                reqOut.flush();
            }
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readUtf8Quietly(stream);
            return new HttpResult(status, body);
        } finally {
            conn.disconnect();
        }
    }

    private ObjectNode readDaemonInfoQuietly() {
        if (daemonInfoPath == null || !Files.isRegularFile(daemonInfoPath)) {
            return null;
        }
        try {
            String json = new String(Files.readAllBytes(daemonInfoPath), StandardCharsets.UTF_8);
            return CliJson.parseObjectOrNull(json);
        } catch (IOException ignored) {
            return null;
        }
    }

    private String envValue(String key) {
        if (isBlank(key) || env == null) {
            return null;
        }
        return env.get(key);
    }

    private static void writeJsonLine(BufferedWriter writer, Object payload) throws IOException {
        writer.write(CliJson.toJson(payload));
        writer.write('\n');
        writer.flush();
    }

    private static void writeErr(BufferedWriter errWriter, String line) {
        try {
            errWriter.write(line);
            errWriter.write('\n');
            errWriter.flush();
        } catch (IOException ignored) {
        }
    }

    private static void printHelp(BufferedWriter errWriter) {
        writeErr(errWriter, "ai4j-cli kb-mcp");
        writeErr(errWriter, "  Read-only stdio MCP bridge forwarding JSON-RPC 2.0 frames to a running AI4J Studio Daemon.");
        writeErr(errWriter, "");
        writeErr(errWriter, "Usage:");
        writeErr(errWriter, "  ai4j-cli kb-mcp [--url <daemonUrl>] [--token <token> | --token-env <ENV>] [--session-id <sid>] [--workspace <dir>]");
        writeErr(errWriter, "");
        writeErr(errWriter, "Environment fallbacks:");
        writeErr(errWriter, "  AI4J_DAEMON_URL    Loopback daemon URL (e.g. http://127.0.0.1:41234)");
        writeErr(errWriter, "  AI4J_DAEMON_TOKEN  Daemon auth token (preferred over --token to avoid argv exposure)");
        writeErr(errWriter, "  AI4J_SESSION_ID    Optional Studio session ID to bind dataset mounts and [S1] citations");
        writeErr(errWriter, "  AI4J_WORKSPACE     Optional Studio workspace path to scope dataset discovery and search");
    }

    private static Map<String, Object> buildEmptyResultResponse(JsonNode idNode) {
        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", idNode);
        resp.put("result", Collections.<String, Object>emptyMap());
        return resp;
    }

    private static Map<String, Object> buildErrorResponse(JsonNode idNode, int code, String message) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", Integer.valueOf(code));
        err.put("message", message);
        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", idNode);
        resp.put("error", err);
        return resp;
    }

    private static String extractHttpErrorSummary(int status, String body) {
        if (!isBlank(body)) {
            ObjectNode obj = CliJson.parseObjectOrNull(body);
            if (obj != null) {
                String msg = firstNonBlank(CliJson.getString(obj, "error"), CliJson.getString(obj, "message"));
                if (!isBlank(msg)) {
                    return "HTTP " + status + ": " + msg;
                }
            }
            String trimmed = body.trim();
            if (trimmed.length() > 240) {
                trimmed = trimmed.substring(0, 240) + "...";
            }
            return "HTTP " + status + ": " + trimmed;
        }
        return "HTTP " + status;
    }

    private static String readUtf8Quietly(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static int parsePositiveInt(String raw, String name) {
        try {
            int v = Integer.parseInt(raw.trim());
            if (v <= 0) {
                throw new IllegalArgumentException("--" + name + " must be positive");
            }
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for --" + name + ": " + raw);
        }
    }

    private static String safeMessage(Throwable t) {
        return t == null || isBlank(t.getMessage())
                ? (t == null ? "unknown error" : t.getClass().getSimpleName())
                : t.getMessage().trim();
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) {
            return null;
        }
        for (String v : vals) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return null;
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    public static final class BridgeConfig {
        public final boolean help;
        public final String endpointUrl;
        public final String token;
        public final String sessionId;
        public final String workspace;
        public final int timeoutMs;

        public BridgeConfig(boolean help,
                            String endpointUrl,
                            String token,
                            String sessionId,
                            String workspace,
                            int timeoutMs) {
            this.help = help;
            this.endpointUrl = endpointUrl;
            this.token = token;
            this.sessionId = sessionId;
            this.workspace = workspace;
            this.timeoutMs = timeoutMs;
        }
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
