package io.github.lnyocly.ai4j.cli.rpc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

final class DaSessionTestSupport {

    static final String BRIDGE_TOKEN = "bridge-bearer-9f3a7c2e1b4d6f80";

    private DaSessionTestSupport() {
    }

    static final class FakeProcessHandle implements DaSessionProcessManager.BridgeProcessHandle {
        final List<String> lines = new CopyOnWriteArrayList<String>();
        volatile boolean alive = true;
        volatile boolean destroyed = false;
        volatile int destroyCount = 0;
        volatile Integer exitCode;

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public void destroy() {
            destroyed = true;
            alive = false;
            destroyCount++;
        }

        @Override
        public List<String> drainLines() {
            List<String> drained = new ArrayList<String>(lines);
            lines.clear();
            return drained;
        }

        @Override
        public Integer exitCode() {
            return alive ? null : exitCode;
        }
    }

    static final class FakeLauncher implements DaSessionProcessManager.BridgeProcessLauncher {
        final List<List<String>> commands = new CopyOnWriteArrayList<List<String>>();
        final List<FakeProcessHandle> handles = new CopyOnWriteArrayList<FakeProcessHandle>();
        volatile String handshakeJson;
        volatile boolean exitBeforeHandshake = false;

        @Override
        public DaSessionProcessManager.BridgeProcessHandle launch(List<String> command, Path workDir,
                                                                  Map<String, String> env) {
            commands.add(new ArrayList<String>(command));
            FakeProcessHandle handle = new FakeProcessHandle();
            if (exitBeforeHandshake) {
                handle.alive = false;
                handle.exitCode = Integer.valueOf(0);
            } else if (handshakeJson != null) {
                handle.lines.add(handshakeJson);
            }
            handles.add(handle);
            return handle;
        }
    }

    static final class FakeExecutor implements DoAnythingRunner.CommandExecutor {
        final List<List<String>> commands = new CopyOnWriteArrayList<List<String>>();
        final List<Map<String, String>> envs = new CopyOnWriteArrayList<Map<String, String>>();
        volatile String listOutput = "{\"sessions\":[]}";
        volatile int listExit = 0;
        volatile int exportExit = 0;
        volatile String exportOutput = "{\"ok\":true}";
        volatile boolean exportWritesFile = true;

        @Override
        public DoAnythingRunner.CommandOutcome execute(List<String> command, Path workDir,
                                                       Map<String, String> extraEnv, int timeoutSeconds) {
            commands.add(new ArrayList<String>(command));
            envs.add(new LinkedHashMap<String, String>(extraEnv == null
                    ? new LinkedHashMap<String, String>() : extraEnv));
            if (command.contains("list")) {
                return new DoAnythingRunner.CommandOutcome(listExit, listOutput, false);
            }
            if (command.contains("export")) {
                if (exportExit == 0 && exportWritesFile) {
                    int idx = command.indexOf("-o");
                    if (idx >= 0 && idx + 1 < command.size()) {
                        try {
                            Path target = workDir.resolve(command.get(idx + 1));
                            if (target.getParent() != null) {
                                Files.createDirectories(target.getParent());
                            }
                            Files.write(target, "case: exported\n".getBytes(StandardCharsets.UTF_8));
                        } catch (IOException ex) {
                            return new DoAnythingRunner.CommandOutcome(-1, ex.getMessage(), false);
                        }
                    }
                }
                return new DoAnythingRunner.CommandOutcome(exportExit, exportOutput, false);
            }
            return new DoAnythingRunner.CommandOutcome(0, "{}", false);
        }
    }

    static final class StubBridgeServer implements AutoCloseable {
        final HttpServer server;
        final String token;
        volatile boolean paused = false;
        volatile int statusStatus = 200;
        volatile String statusExtraFields = "";
        volatile int inputStatus = 200;
        volatile String inputErrorBody = "{\"error\":\"failed\"}";
        final List<String> inputBodies = new CopyOnWriteArrayList<String>();
        final List<String> pauseBodies = new CopyOnWriteArrayList<String>();
        final List<String> resumeBodies = new CopyOnWriteArrayList<String>();
        final List<String> authHeaders = new CopyOnWriteArrayList<String>();

        StubBridgeServer(String token) throws IOException {
            this.token = token;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    String path = exchange.getRequestURI().getPath();
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    if (auth != null) {
                        authHeaders.add(auth);
                    }
                    String body = readAllUtf8(exchange.getRequestBody());
                    if (!("Bearer " + StubBridgeServer.this.token).equals(auth)) {
                        send(exchange, 401, "{\"error\":\"unauthorized\"}");
                        return;
                    }
                    if ("/status".equals(path)) {
                        if (statusStatus != 200) {
                            send(exchange, statusStatus, "{\"error\":\"status unavailable\"}");
                            return;
                        }
                        send(exchange, 200, "{\"ok\":true,\"url\":\"https://example.com/login\","
                                + "\"paused_for_human\":" + paused + statusExtraFields + "}");
                        return;
                    }
                    if ("/pause".equals(path)) {
                        pauseBodies.add(body);
                        paused = true;
                        send(exchange, 200, "{\"ok\":true,\"paused_for_human\":true}");
                        return;
                    }
                    if ("/resume".equals(path)) {
                        resumeBodies.add(body);
                        paused = false;
                        send(exchange, 200, "{\"ok\":true,\"paused_for_human\":false}");
                        return;
                    }
                    if ("/input".equals(path)) {
                        inputBodies.add(body);
                        if (inputStatus != 200) {
                            send(exchange, inputStatus, inputErrorBody);
                        } else {
                            send(exchange, 200, "{\"ok\":true}");
                        }
                        return;
                    }
                    send(exchange, 404, "{\"error\":\"not found\"}");
                }
            });
            this.server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        String handshakeJson() {
            return "{\"url\":\"" + baseUrl() + "\",\"token\":\"" + token + "\"}";
        }

        @Override
        public void close() {
            server.stop(0);
        }

        private static void send(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    static String readAllUtf8(InputStream stream) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        try (InputStream in = stream) {
            while ((n = in.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    static HttpResult http(String method, String url, String token, Path workspace, String jsonBody)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        if (token != null) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (workspace != null) {
            conn.setRequestProperty(Ai4jHttpDaemonServer.HEADER_WORKSPACE, workspace.toString());
        }
        if (jsonBody != null) {
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : readAllUtf8(stream);
        return new HttpResult(status, body);
    }
}
