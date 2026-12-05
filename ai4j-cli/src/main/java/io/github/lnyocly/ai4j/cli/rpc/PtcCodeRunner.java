package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Programmatic Tool Calling (PTC) code execution runner for {@code run_code}.
 *
 * <p>Spins up an ephemeral loopback HTTP bridge with a single-use token so a model-authored
 * Python or JavaScript script can batch-invoke workspace, Cordis plugin, and MCP tools inside
 * one turn, filter/aggregate raw results locally in code, and return only concise stdout to
 * the model context window.</p>
 */
final class PtcCodeRunner {

    private static final int MAX_STDOUT_CHARS = 32 * 1024;
    private static final int MAX_STDERR_CHARS = 8 * 1024;
    private static final int DEFAULT_TIMEOUT_SEC = 30;
    private static final int MAX_TIMEOUT_SEC = 120;

    interface ToolDispatcher {
        List<Map<String, Object>> listAvailableTools();

        String invokeTool(String toolName, String argumentsJson) throws Exception;
    }

    private final Path workspacePath;

    PtcCodeRunner(Path workspacePath) {
        this.workspacePath = workspacePath == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : workspacePath.toAbsolutePath().normalize();
    }

    Map<String, Object> execute(String languageRaw,
                                String code,
                                int timeoutSeconds,
                                ToolDispatcher dispatcher) throws Exception {
        if (code == null || code.trim().isEmpty()) {
            throw new IllegalArgumentException("run_code requires non-empty 'code'");
        }
        String language = normalizeLanguage(languageRaw);
        int boundedTimeout = timeoutSeconds <= 0
                ? DEFAULT_TIMEOUT_SEC
                : Math.min(MAX_TIMEOUT_SEC, Math.max(1, timeoutSeconds));

        String token = UUID.randomUUID().toString().replace("-", "");
        Path runDir = Files.createTempDirectory("ai4j-ptc-");
        EphemeralToolBridge bridge = new EphemeralToolBridge(token, dispatcher);
        long startMs = System.currentTimeMillis();
        try {
            bridge.start();
            List<String> command;
            if ("javascript".equals(language)) {
                Files.write(runDir.resolve("ai4j_tools.mjs"), buildJsHelperModule(bridge.getPort(), token).getBytes(StandardCharsets.UTF_8));
                Path scriptFile = runDir.resolve("script.mjs");
                String wrapped = "import * as tools from './ai4j_tools.mjs';\n"
                        + "globalThis.tools = tools;\n"
                        + code + "\n";
                Files.write(scriptFile, wrapped.getBytes(StandardCharsets.UTF_8));
                String runtimeExe = resolveJsRuntime();
                command = new ArrayList<String>();
                command.add(runtimeExe);
                if (runtimeExe.toLowerCase(Locale.ROOT).contains("bun")) {
                    command.add("run");
                }
                command.add(scriptFile.toAbsolutePath().toString());
            } else {
                Files.write(runDir.resolve("ai4j_tools.py"), buildPythonHelperModule(bridge.getPort(), token).getBytes(StandardCharsets.UTF_8));
                Path scriptFile = runDir.resolve("script.py");
                String preamble = "import sys, os\n"
                        + "sys.path.insert(0, " + quotePy(runDir.toAbsolutePath().toString()) + ")\n"
                        + "import ai4j_tools as tools\n";
                Files.write(scriptFile, (preamble + code + "\n").getBytes(StandardCharsets.UTF_8));
                command = resolvePythonCommand(scriptFile.toAbsolutePath().toString());
            }

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(workspacePath.toFile());
            Map<String, String> env = pb.environment();
            env.put("PYTHONIOENCODING", "utf-8");
            env.put("NO_PROXY", "127.0.0.1,localhost");
            env.put("no_proxy", "127.0.0.1,localhost");
            env.put("AI4J_PTC_URL", "http://127.0.0.1:" + bridge.getPort());
            env.put("AI4J_PTC_TOKEN", token);
            env.put("AI4J_WORKSPACE", workspacePath.toString());

            Process proc = pb.start();
            final ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
            final ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
            Thread outReader = startStreamPump(proc.getInputStream(), stdoutBuf, MAX_STDOUT_CHARS * 2);
            Thread errReader = startStreamPump(proc.getErrorStream(), stderrBuf, MAX_STDERR_CHARS * 2);

            boolean finished = proc.waitFor(boundedTimeout, TimeUnit.SECONDS);
            boolean timedOut = !finished;
            if (timedOut) {
                proc.destroyForcibly();
                proc.waitFor(3, TimeUnit.SECONDS);
            }
            outReader.join(2000);
            errReader.join(2000);

            int exitCode = timedOut ? -1 : proc.exitValue();
            String stdout = clip(new String(stdoutBuf.toByteArray(), StandardCharsets.UTF_8), MAX_STDOUT_CHARS);
            String stderr = clip(new String(stderrBuf.toByteArray(), StandardCharsets.UTF_8), MAX_STDERR_CHARS);

            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("ok", Boolean.valueOf(!timedOut && exitCode == 0));
            result.put("language", language);
            result.put("exitCode", Integer.valueOf(exitCode));
            result.put("timedOut", Boolean.valueOf(timedOut));
            result.put("durationMs", Long.valueOf(Math.max(0L, System.currentTimeMillis() - startMs)));
            result.put("toolCallsExecuted", Integer.valueOf(bridge.getToolCallCount()));
            result.put("stdout", stdout);
            if (!stderr.isEmpty()) {
                result.put("stderr", stderr);
            }
            return result;
        } finally {
            bridge.close();
            deleteQuietly(runDir);
        }
    }

    private static String normalizeLanguage(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return hasExecutable("python") || hasExecutable("python3") || hasExecutable("py")
                    ? "python"
                    : "javascript";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("js".equals(lower) || "javascript".equals(lower) || "node".equals(lower) || "bun".equals(lower) || "ts".equals(lower) || "typescript".equals(lower)) {
            return "javascript";
        }
        return "python";
    }

    private static List<String> resolvePythonCommand(String scriptPath) {
        List<String> cmd = new ArrayList<String>();
        if (hasExecutable("python")) {
            cmd.add("python");
            cmd.add("-u");
            cmd.add(scriptPath);
            return cmd;
        }
        if (hasExecutable("python3")) {
            cmd.add("python3");
            cmd.add("-u");
            cmd.add(scriptPath);
            return cmd;
        }
        if (hasExecutable("py")) {
            cmd.add("py");
            cmd.add("-3");
            cmd.add("-u");
            cmd.add(scriptPath);
            return cmd;
        }
        throw new IllegalStateException("No Python interpreter found on PATH (tried python, python3, py). Use language='javascript' instead.");
    }

    private static String resolveJsRuntime() {
        String home = System.getProperty("user.home");
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        if (home != null && !home.isEmpty()) {
            Path homeBun = Paths.get(home, ".bun", "bin", isWin ? "bun.exe" : "bun");
            if (Files.isRegularFile(homeBun)) {
                return homeBun.toAbsolutePath().toString();
            }
        }
        if (hasExecutable("bun")) {
            return "bun";
        }
        if (hasExecutable("node")) {
            return "node";
        }
        throw new IllegalStateException("No JavaScript runtime found (tried bun, node).");
    }

    private static boolean hasExecutable(String cmd) {
        try {
            Process p = new ProcessBuilder(cmd, "--version").redirectErrorStream(true).start();
            boolean done = p.waitFor(3, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String quotePy(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static Thread startStreamPump(final InputStream in, final ByteArrayOutputStream out, final int maxBytes) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[4096];
                int total = 0;
                try {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (total < maxBytes) {
                            int toWrite = Math.min(n, maxBytes - total);
                            out.write(buf, 0, toWrite);
                            total += toWrite;
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }, "ai4j-ptc-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String clip(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxChars
                ? text
                : text.substring(0, maxChars) + "\n...[truncated " + (text.length() - maxChars) + " chars]";
    }

    private static void deleteQuietly(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            java.nio.file.Files.walk(root)
                    .sorted(Collections.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    private static String buildPythonHelperModule(int port, String token) {
        return "import json, urllib.request, urllib.error\n"
                + "from concurrent.futures import ThreadPoolExecutor\n\n"
                + "_BASE = 'http://127.0.0.1:" + port + "'\n"
                + "_TOKEN = '" + token + "'\n"
                + "_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))\n\n"
                + "def list_tools():\n"
                + "    req = urllib.request.Request(_BASE + '/tools', headers={'Authorization': 'Bearer ' + _TOKEN})\n"
                + "    with _OPENER.open(req, timeout=30) as resp:\n"
                + "        return json.loads(resp.read().decode('utf-8'))\n\n"
                + "def call(name, arguments=None):\n"
                + "    payload = json.dumps({'name': name, 'arguments': arguments or {}}).encode('utf-8')\n"
                + "    req = urllib.request.Request(_BASE + '/tool', data=payload, method='POST',\n"
                + "        headers={'Authorization': 'Bearer ' + _TOKEN, 'Content-Type': 'application/json'})\n"
                + "    with _OPENER.open(req, timeout=60) as resp:\n"
                + "        body = json.loads(resp.read().decode('utf-8'))\n"
                + "    if not body.get('ok'):\n"
                + "        raise RuntimeError(body.get('error', 'Tool call failed'))\n"
                + "    out = body.get('output', '')\n"
                + "    try:\n"
                + "        return json.loads(out)\n"
                + "    except Exception:\n"
                + "        return out\n\n"
                + "def call_many(specs, max_workers=6):\n"
                + "    with ThreadPoolExecutor(max_workers=max_workers) as pool:\n"
                + "        return list(pool.map(lambda s: call(s[0], s[1] if len(s) > 1 else {}), specs))\n";
    }

    private static String buildJsHelperModule(int port, String token) {
        return "const BASE = 'http://127.0.0.1:" + port + "';\n"
                + "const TOKEN = '" + token + "';\n\n"
                + "export async function listTools() {\n"
                + "  const res = await fetch(BASE + '/tools', { headers: { Authorization: 'Bearer ' + TOKEN } });\n"
                + "  return res.json();\n"
                + "}\n"
                + "export const list_tools = listTools;\n\n"
                + "export async function call(name, args = {}) {\n"
                + "  const res = await fetch(BASE + '/tool', {\n"
                + "    method: 'POST',\n"
                + "    headers: { Authorization: 'Bearer ' + TOKEN, 'Content-Type': 'application/json' },\n"
                + "    body: JSON.stringify({ name, arguments: args }),\n"
                + "  });\n"
                + "  const body = await res.json();\n"
                + "  if (!body.ok) throw new Error(body.error || 'Tool call failed');\n"
                + "  try { return JSON.parse(body.output); } catch { return body.output; }\n"
                + "}\n\n"
                + "export async function callMany(specs) {\n"
                + "  return Promise.all(specs.map(([name, args]) => call(name, args || {})));\n"
                + "}\n"
                + "export const call_many = callMany;\n";
    }

    private static final class EphemeralToolBridge {
        private final String token;
        private final ToolDispatcher dispatcher;
        private final AtomicBoolean running = new AtomicBoolean(false);
        private final ExecutorService pool = DaemonRuntimeExecutors.newIoExecutor("ai4j-ptc-callback");
        private volatile ServerSocket serverSocket;
        private volatile int port = -1;
        private int toolCalls = 0;

        EphemeralToolBridge(String token, ToolDispatcher dispatcher) {
            this.token = token;
            this.dispatcher = dispatcher;
        }

        void start() throws IOException {
            ServerSocket sock = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            this.serverSocket = sock;
            this.port = sock.getLocalPort();
            this.running.set(true);
            Thread accept = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (running.get() && !sock.isClosed()) {
                        try {
                            final Socket client = sock.accept();
                            pool.submit(new Runnable() {
                                @Override
                                public void run() {
                                    handle(client);
                                }
                            });
                        } catch (IOException ignored) {
                            break;
                        }
                    }
                }
            }, "ai4j-ptc-bridge");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return port;
        }

        synchronized int getToolCallCount() {
            return toolCalls;
        }

        private synchronized void incrementCalls() {
            toolCalls++;
        }

        private void handle(Socket socket) {
            try (Socket s = socket) {
                s.setSoTimeout(60000);
                InputStream in = new BufferedInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                String reqLine = readLine(in);
                if (reqLine == null || reqLine.isEmpty()) {
                    return;
                }
                String[] parts = reqLine.split(" ");
                String method = parts.length > 0 ? parts[0] : "GET";
                String path = parts.length > 1 ? parts[1] : "/";
                Map<String, String> headers = new LinkedHashMap<String, String>();
                int contentLength = 0;
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                        String v = line.substring(colon + 1).trim();
                        headers.put(k, v);
                        if ("content-length".equals(k)) {
                            contentLength = Integer.parseInt(v);
                        }
                    }
                }
                String auth = headers.get("authorization");
                if (auth == null || !("Bearer " + token).equals(auth.trim())) {
                    writeJson(out, 401, Collections.<String, Object>singletonMap("error", "Unauthorized"));
                    return;
                }
                if ("GET".equalsIgnoreCase(method) && "/tools".equals(path)) {
                    List<Map<String, Object>> tools = dispatcher == null
                            ? Collections.<Map<String, Object>>emptyList()
                            : dispatcher.listAvailableTools();
                    writeJson(out, 200, tools);
                    return;
                }
                if ("POST".equalsIgnoreCase(method) && "/tool".equals(path)) {
                    byte[] bodyBytes = new byte[Math.max(0, Math.min(contentLength, 2 * 1024 * 1024))];
                    int off = 0;
                    while (off < bodyBytes.length) {
                        int r = in.read(bodyBytes, off, bodyBytes.length - off);
                        if (r < 0) {
                            break;
                        }
                        off += r;
                    }
                    ObjectNode body = CliJson.parseObject(bodyBytes);
                    String name = body == null ? null : CliJson.getString(body, "name");
                    JsonNode argsNode = body == null ? null : body.get("arguments");
                    String argsJson = argsNode == null || argsNode.isNull()
                            ? "{}"
                            : (argsNode.isTextual() ? argsNode.asText() : CliJson.toJson(argsNode));
                    Map<String, Object> resp = new LinkedHashMap<String, Object>();
                    if (name == null || name.trim().isEmpty()) {
                        resp.put("ok", Boolean.FALSE);
                        resp.put("error", "Missing tool name");
                        writeJson(out, 400, resp);
                        return;
                    }
                    try {
                        incrementCalls();
                        String output = dispatcher == null ? "" : dispatcher.invokeTool(name.trim(), argsJson);
                        resp.put("ok", Boolean.TRUE);
                        resp.put("output", output == null ? "" : output);
                        writeJson(out, 200, resp);
                    } catch (Exception ex) {
                        resp.put("ok", Boolean.FALSE);
                        resp.put("error", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                        writeJson(out, 200, resp);
                    }
                    return;
                }
                writeJson(out, 404, Collections.<String, Object>singletonMap("error", "Not Found"));
            } catch (IOException ignored) {
            } catch (RuntimeException ignored) {
            }
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(64);
            int b;
            boolean any = false;
            while ((b = in.read()) != -1) {
                any = true;
                if (b == '\n') {
                    break;
                }
                if (b != '\r') {
                    buf.write(b);
                }
            }
            return !any && buf.size() == 0 ? null : new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }

        private static void writeJson(OutputStream out, int status, Object payload) throws IOException {
            byte[] json = CliJson.toJson(payload).getBytes(StandardCharsets.UTF_8);
            String hdr = "HTTP/1.1 " + status + " OK\r\n"
                    + "Content-Type: application/json; charset=UTF-8\r\n"
                    + "Content-Length: " + json.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.UTF_8));
            out.write(json);
            out.flush();
        }

        void close() {
            running.set(false);
            ServerSocket sock = this.serverSocket;
            if (sock != null) {
                try {
                    sock.close();
                } catch (IOException ignored) {
                }
            }
            pool.shutdownNow();
        }
    }
}
