package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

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

    /**
     * Loopback HTTP stub for the {@code preview-bridge} routes that really exist in
     * {@code da 0.3.18}: {@code GET /status}, {@code POST /pause}, {@code POST /resume} and
     * {@code POST /privacy}. {@code POST /input} is kept only so tests can assert that the
     * product never calls the route the real bridge does not have.
     */
    static final class StubBridgeServer implements AutoCloseable {
        final HttpServer server;
        final String token;
        volatile boolean paused = false;
        volatile boolean privacy = false;
        volatile int statusStatus = 200;
        volatile String statusExtraFields = "";
        volatile int inputStatus = 200;
        volatile String inputErrorBody = "{\"error\":\"failed\"}";
        final List<String> inputBodies = new CopyOnWriteArrayList<String>();
        final List<String> pauseBodies = new CopyOnWriteArrayList<String>();
        final List<String> resumeBodies = new CopyOnWriteArrayList<String>();
        final List<String> privacyBodies = new CopyOnWriteArrayList<String>();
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
                        send(exchange, 200, "{\"ok\":true,\"protocol_version\":1,"
                                + "\"url\":\"https://example.com/login\","
                                + "\"paused_for_human\":" + paused + ","
                                + "\"privacy_mode\":" + privacy + statusExtraFields + "}");
                        return;
                    }
                    if ("/pause".equals(path)) {
                        pauseBodies.add(body);
                        paused = true;
                        ObjectNode parsed = CliJson.parseObjectOrNull(body);
                        if (parsed != null && parsed.path("suppress_recording").asBoolean(false)) {
                            privacy = true;
                        }
                        send(exchange, 200, "{\"ok\":true,\"paused_for_human\":true,"
                                + "\"privacy_mode\":" + privacy + "}");
                        return;
                    }
                    if ("/resume".equals(path)) {
                        resumeBodies.add(body);
                        paused = false;
                        ObjectNode parsed = CliJson.parseObjectOrNull(body);
                        if (parsed == null || !parsed.path("keep_privacy").asBoolean(false)) {
                            privacy = false;
                        }
                        send(exchange, 200, "{\"ok\":true,\"paused_for_human\":false,"
                                + "\"privacy_mode\":" + privacy + "}");
                        return;
                    }
                    if ("/privacy".equals(path)) {
                        privacyBodies.add(body);
                        ObjectNode parsed = CliJson.parseObjectOrNull(body);
                        privacy = parsed != null && parsed.path("enabled").asBoolean(false);
                        send(exchange, 200, "{\"ok\":true,\"paused_for_human\":" + paused + ","
                                + "\"privacy_mode\":" + privacy + "}");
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
                    send(exchange, 404, "{\"error\":\"unknown route\"}");
                }
            });
            this.server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        /** Announcement in the real {@code da 0.3.18} shape, including {@code ws_url}. */
        String handshakeJson(String wsUrl) {
            ObjectNode node = CliJson.newObject();
            node.put("ok", true);
            node.put("protocol_version", 1);
            node.put("session_id", "stub-session");
            node.put("bind", "127.0.0.1:" + server.getAddress().getPort());
            node.put("http_url", baseUrl());
            if (wsUrl != null) {
                node.put("ws_url", wsUrl);
            }
            node.put("token", token);
            node.put("target_id", "stub-target");
            node.put("format", "jpeg");
            node.put("quality", 80);
            return CliJson.toJson(node);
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

    /**
     * Loopback WebSocket stub speaking the frozen {@code preview-bridge} protocol: it requires the
     * Bearer token on the upgrade, emits {@code ready} plus screencast {@code frame} messages that
     * the client must skip, and answers each client message according to {@link #mode}.
     */
    static final class StubBridgeWebSocketServer implements AutoCloseable {
        private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

        private final ServerSocket serverSocket;
        private final String token;
        private final Thread acceptor;
        private volatile boolean running = true;
        /** {@code ack} (default), {@code error}, {@code silent} or {@code close}. */
        volatile String mode = "ack";
        volatile String errorMessage = "stub refused input";
        final List<String> receivedMessages = new CopyOnWriteArrayList<String>();
        final List<String> authHeaders = new CopyOnWriteArrayList<String>();
        final AtomicInteger upgradeCount = new AtomicInteger();

        StubBridgeWebSocketServer(String token) throws IOException {
            this.token = token;
            this.serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            this.acceptor = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (running) {
                        try {
                            Socket socket = serverSocket.accept();
                            handle(socket);
                        } catch (IOException ex) {
                            return;
                        }
                    }
                }
            }, "stub-preview-bridge-ws");
            this.acceptor.setDaemon(true);
            this.acceptor.start();
        }

        String wsUrl() {
            return "ws://127.0.0.1:" + serverSocket.getLocalPort() + "/ws";
        }

        @Override
        public void close() {
            running = false;
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }

        private void handle(Socket socket) {
            try (Socket client = socket) {
                InputStream in = new BufferedInputStream(client.getInputStream());
                OutputStream out = client.getOutputStream();
                String head = readHead(in);
                String auth = headerValue(head, "authorization");
                authHeaders.add(auth == null ? "" : auth);
                if (!("Bearer " + token).equals(auth)) {
                    out.write(("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    return;
                }
                String key = headerValue(head, "sec-websocket-key");
                if (key == null) {
                    out.write(("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    return;
                }
                String accept = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-1")
                                .digest((key + WS_GUID).getBytes(StandardCharsets.US_ASCII)));
                out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                upgradeCount.incrementAndGet();
                if ("close".equals(mode)) {
                    writeClose(out);
                    return;
                }
                writeText(out, "{\"type\":\"ready\",\"session_id\":\"stub-session\","
                        + "\"target_id\":\"stub-target\",\"format\":\"jpeg\"}");
                writeText(out, "{\"type\":\"frame\",\"format\":\"jpeg\",\"data\":\"AAAA\","
                        + "\"metadata\":{},\"frame_session_id\":1}");
                while (running) {
                    String message = readClientText(in, out);
                    if (message == null) {
                        return;
                    }
                    receivedMessages.add(message);
                    if ("silent".equals(mode)) {
                        continue;
                    }
                    if ("error".equals(mode)) {
                        writeText(out, "{\"type\":\"error\",\"message\":\""
                                + errorMessage.replace("\"", "'") + "\"}");
                        continue;
                    }
                    ObjectNode parsed = CliJson.parseObjectOrNull(message);
                    String type = parsed == null ? "" : parsed.path("type").asText("");
                    writeText(out, "{\"type\":\"ack\",\"for\":\"" + type + "\"}");
                }
            } catch (Exception ignored) {
                // Stub connection closed; the test asserts on the recorded messages.
            }
        }

        private static String readHead(InputStream in) throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            int matched = 0;
            while (buffer.size() < 16 * 1024) {
                int b = in.read();
                if (b < 0) {
                    break;
                }
                buffer.write(b);
                char c = (char) b;
                if ((matched == 0 || matched == 2) && c == '\r') {
                    matched++;
                } else if ((matched == 1 || matched == 3) && c == '\n') {
                    matched++;
                } else {
                    matched = 0;
                }
                if (matched == 4) {
                    break;
                }
            }
            return new String(buffer.toByteArray(), StandardCharsets.ISO_8859_1);
        }

        private static String headerValue(String head, String lowerCaseName) {
            for (String line : head.split("\r\n")) {
                int idx = line.indexOf(':');
                if (idx <= 0) {
                    continue;
                }
                if (line.substring(0, idx).trim().toLowerCase(Locale.ROOT).equals(lowerCaseName)) {
                    return line.substring(idx + 1).trim();
                }
            }
            return null;
        }

        /** Reads one masked client frame; answers pings; returns {@code null} on close/EOF. */
        private static String readClientText(InputStream in, OutputStream out) throws IOException {
            while (true) {
                int b0 = in.read();
                if (b0 < 0) {
                    return null;
                }
                int b1 = in.read();
                if (b1 < 0) {
                    return null;
                }
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                int length = b1 & 0x7F;
                if (length == 126) {
                    length = (readOrFail(in) << 8) | readOrFail(in);
                } else if (length == 127) {
                    long longLength = 0L;
                    for (int i = 0; i < 8; i++) {
                        longLength = (longLength << 8) | readOrFail(in);
                    }
                    length = (int) longLength;
                }
                byte[] mask = new byte[4];
                if (masked) {
                    readFully(in, mask);
                }
                byte[] payload = new byte[length];
                readFully(in, payload);
                if (masked) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] = (byte) (payload[i] ^ mask[i % 4]);
                    }
                }
                if (opcode == 0x8) {
                    return null;
                }
                if (opcode == 0x9) {
                    writeFrame(out, 0xA, payload);
                    continue;
                }
                if (opcode == 0x1) {
                    return new String(payload, StandardCharsets.UTF_8);
                }
            }
        }

        private static int readOrFail(InputStream in) throws IOException {
            int b = in.read();
            if (b < 0) {
                throw new IOException("eof");
            }
            return b;
        }

        private static void readFully(InputStream in, byte[] target) throws IOException {
            int offset = 0;
            while (offset < target.length) {
                int read = in.read(target, offset, target.length - offset);
                if (read < 0) {
                    throw new IOException("eof");
                }
                offset += read;
            }
        }

        private static void writeText(OutputStream out, String text) throws IOException {
            writeFrame(out, 0x1, text.getBytes(StandardCharsets.UTF_8));
        }

        private static void writeClose(OutputStream out) throws IOException {
            writeFrame(out, 0x8, new byte[0]);
        }

        private static void writeFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
            out.write(0x80 | opcode);
            if (payload.length < 126) {
                out.write(payload.length);
            } else {
                out.write(126);
                out.write((payload.length >> 8) & 0xFF);
                out.write(payload.length & 0xFF);
            }
            out.write(payload);
            out.flush();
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