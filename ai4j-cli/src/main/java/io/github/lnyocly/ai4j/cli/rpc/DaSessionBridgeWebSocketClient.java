package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal RFC 6455 client for the loopback {@code da session preview-bridge} WebSocket
 * ({@code ws_url}), used to forward human takeover input.
 *
 * <p>The bridge has no HTTP input route: mouse, key and text input are only accepted as
 * WebSocket messages on {@code ws_url} and are answered with {@code ack} / {@code error}
 * messages. This client therefore:</p>
 * <ul>
 *   <li>validates the endpoint as loopback-only plain {@code ws} with an explicit port;</li>
 *   <li>authenticates the upgrade with the per-process Bearer token and verifies
 *       {@code Sec-WebSocket-Accept};</li>
 *   <li>masks every client frame as required by RFC 6455 and never follows redirects;</li>
 *   <li>drains screencast {@code frame} messages without buffering them, and</li>
 *   <li>fails closed: an input message is only reported as forwarded when the bridge answers
 *       with a matching {@code ack}.</li>
 * </ul>
 *
 * <p>The Bearer token is never written to a log, error message or returned payload.</p>
 */
final class DaSessionBridgeWebSocketClient implements Closeable {

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_HEAD_BYTES = 16 * 1024;
    private static final int MAX_MESSAGE_BYTES = 4 * 1024 * 1024;
    private static final int OPCODE_CONTINUATION = 0x0;
    private static final int OPCODE_TEXT = 0x1;
    private static final int OPCODE_BINARY = 0x2;
    private static final int OPCODE_CLOSE = 0x8;
    private static final int OPCODE_PING = 0x9;
    private static final int OPCODE_PONG = 0xA;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final String token;
    private final SecureRandom random = new SecureRandom();
    private int framesSkipped;
    private boolean closed;

    private DaSessionBridgeWebSocketClient(Socket socket, String token) throws IOException {
        this.socket = socket;
        this.in = new BufferedInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
        this.token = token;
    }

    /**
     * Sends every translated input message on one connection and returns the sanitized
     * {@code ack} replies. Any error, close or timeout fails closed with a 502.
     */
    static List<Map<String, Object>> forward(String wsUrl, String token,
                                             List<DaSessionBridgeInputSupport.InputMessage> messages,
                                             int connectTimeoutMs, long replyTimeoutMs) {
        DaSessionBridgeWebSocketClient client = null;
        try {
            client = connect(wsUrl, token, connectTimeoutMs);
            List<Map<String, Object>> replies = new ArrayList<Map<String, Object>>();
            for (DaSessionBridgeInputSupport.InputMessage message : messages) {
                client.sendText(message.json);
                replies.add(client.awaitAck(message.ackFor, replyTimeoutMs));
            }
            return replies;
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    static DaSessionBridgeWebSocketClient connect(String wsUrl, String token, int connectTimeoutMs) {
        String safeUrl = DaSessionBridgeSupport.validateLoopbackWebSocketUrl(wsUrl);
        if (token == null || token.trim().isEmpty()) {
            throw new DaSessionException(502, "BRIDGE_WS_HANDSHAKE_FAILED",
                    "preview-bridge websocket requires a bearer token");
        }
        URI uri = URI.create(safeUrl);
        String host = uri.getHost();
        if (host != null && host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, uri.getPort()), connectTimeoutMs);
            socket.setSoTimeout(connectTimeoutMs);
            DaSessionBridgeWebSocketClient client = new DaSessionBridgeWebSocketClient(socket, token);
            client.performUpgrade(uri, host);
            return client;
        } catch (DaSessionException ex) {
            closeQuietly(socket);
            throw ex;
        } catch (IOException ex) {
            closeQuietly(socket);
            throw new DaSessionException(502, "BRIDGE_UNREACHABLE",
                    "preview-bridge websocket connect failed: "
                            + DaSessionBridgeSupport.scrubSecret(DaSessionBridgeSupport.safeMessage(ex), token));
        }
    }

    private void performUpgrade(URI uri, String host) throws IOException {
        byte[] keyBytes = new byte[16];
        random.nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);
        StringBuilder head = new StringBuilder();
        head.append("GET ").append(uri.getRawPath()).append(" HTTP/1.1\r\n");
        head.append("Host: ").append(host).append(':').append(uri.getPort()).append("\r\n");
        head.append("Upgrade: websocket\r\n");
        head.append("Connection: Upgrade\r\n");
        head.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        head.append("Sec-WebSocket-Version: 13\r\n");
        head.append("Authorization: Bearer ").append(token).append("\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();

        String response = readHead();
        String statusLine = response.split("\r\n")[0];
        if (statusLine == null || !statusLine.toUpperCase(Locale.ROOT).contains(" 101")) {
            throw new DaSessionException(502, "BRIDGE_WS_HANDSHAKE_FAILED",
                    "preview-bridge refused the websocket upgrade: "
                            + DaSessionBridgeSupport.scrubSecret(
                            DaSessionBridgeSupport.truncate(statusLine == null ? "" : statusLine, 120), token));
        }
        String expected = Base64.getEncoder().encodeToString(sha1(key + WS_GUID));
        String accept = headerValue(response, "sec-websocket-accept");
        if (accept == null || !accept.equals(expected)) {
            throw new DaSessionException(502, "BRIDGE_WS_HANDSHAKE_FAILED",
                    "preview-bridge returned an invalid Sec-WebSocket-Accept");
        }
    }

    private String readHead() throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int matched = 0;
        while (buffer.size() < MAX_HEAD_BYTES) {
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

    private static byte[] sha1(String value) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception ex) {
            throw new DaSessionException(502, "BRIDGE_WS_HANDSHAKE_FAILED",
                    "SHA-1 is unavailable for the websocket handshake");
        }
    }

    void sendText(String text) {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_MESSAGE_BYTES) {
            throw new DaSessionException(413, "INPUT_EVENT_TOO_LARGE",
                    "Input event payload exceeds " + MAX_MESSAGE_BYTES + " bytes");
        }
        try {
            writeFrame(OPCODE_TEXT, payload);
        } catch (IOException ex) {
            throw new DaSessionException(502, "BRIDGE_INPUT_SEND_FAILED",
                    "Failed to send human input over the preview-bridge websocket: "
                            + DaSessionBridgeSupport.scrubSecret(DaSessionBridgeSupport.safeMessage(ex), token));
        }
    }

    private Map<String, Object> awaitAck(String expectedFor, long replyTimeoutMs) {
        long deadline = System.currentTimeMillis() + replyTimeoutMs;
        while (true) {
            Map<String, Object> reply = nextMessage(deadline, replyTimeoutMs);
            String type = reply.get("type") == null ? "" : String.valueOf(reply.get("type"));
            if ("ack".equals(type)) {
                String ackFor = reply.get("for") == null ? "" : String.valueOf(reply.get("for"));
                if (!expectedFor.equals(ackFor)) {
                    throw new DaSessionException(502, "BRIDGE_INPUT_ACK_MISMATCH",
                            "preview-bridge acknowledged `" + ackFor + "` instead of `" + expectedFor + "`");
                }
                return DaSessionBridgeSupport.sanitizeMap(reply, token);
            }
            if ("error".equals(type)) {
                Object message = reply.get("message");
                throw new DaSessionException(502, "BRIDGE_INPUT_REJECTED",
                        "preview-bridge refused human input: "
                                + DaSessionBridgeSupport.scrubSecret(
                                DaSessionBridgeSupport.truncate(message == null ? "" : String.valueOf(message), 200),
                                token));
            }
            if ("closed".equals(type)) {
                throw new DaSessionException(502, "BRIDGE_INPUT_CHANNEL_CLOSED",
                        "preview-bridge closed the websocket before acknowledging human input");
            }
            // `ready`, `state` and unknown informational messages are ignored until the deadline.
        }
    }

    private Map<String, Object> nextMessage(long deadlineMs, long replyTimeoutMs) {
        while (true) {
            byte[] payload = readMessage(deadlineMs, replyTimeoutMs);
            if (payload == null) {
                continue;
            }
            ObjectNode node = CliJson.parseObjectOrNull(new String(payload, StandardCharsets.UTF_8));
            if (node == null) {
                continue;
            }
            Map<String, Object> message = CliJson.toPlainMap(node);
            Object type = message.get("type");
            if ("frame".equals(type)) {
                framesSkipped++;
                continue;
            }
            return message;
        }
    }

    private byte[] readMessage(long deadlineMs, long replyTimeoutMs) {
        ByteArrayOutputStream fragments = null;
        boolean oversized = false;
        while (true) {
            int b0 = readByte(deadlineMs, replyTimeoutMs);
            int b1 = readByte(deadlineMs, replyTimeoutMs);
            boolean fin = (b0 & 0x80) != 0;
            int reserved = b0 & 0x70;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long length = b1 & 0x7F;
            if (length == 126) {
                length = ((long) readByte(deadlineMs, replyTimeoutMs) << 8)
                        | readByte(deadlineMs, replyTimeoutMs);
            } else if (length == 127) {
                length = 0L;
                for (int i = 0; i < 8; i++) {
                    length = (length << 8) | readByte(deadlineMs, replyTimeoutMs);
                }
                if (length < 0L) {
                    throw protocolError("preview-bridge sent an invalid frame length");
                }
            }
            if (reserved != 0) {
                throw protocolError("preview-bridge set reserved websocket bits");
            }
            if (masked) {
                throw protocolError("preview-bridge sent a masked server frame");
            }
            byte[] payload = readPayload(length, deadlineMs, replyTimeoutMs);
            if (opcode == OPCODE_CLOSE) {
                closed = true;
                throw new DaSessionException(502, "BRIDGE_INPUT_CHANNEL_CLOSED",
                        "preview-bridge closed the websocket before acknowledging human input");
            }
            if (opcode == OPCODE_PING) {
                try {
                    writeFrame(OPCODE_PONG, payload == null ? new byte[0] : payload);
                } catch (IOException ex) {
                    throw new DaSessionException(502, "BRIDGE_INPUT_SEND_FAILED",
                            "Failed to answer a preview-bridge ping: "
                                    + DaSessionBridgeSupport.scrubSecret(
                                    DaSessionBridgeSupport.safeMessage(ex), token));
                }
                continue;
            }
            if (opcode == OPCODE_PONG) {
                continue;
            }
            if (opcode == OPCODE_TEXT || opcode == OPCODE_BINARY) {
                if (fragments != null) {
                    throw protocolError("preview-bridge started a new message before finishing the previous one");
                }
                if (payload == null) {
                    oversized = true;
                }
                if (fin) {
                    return oversized ? null : payload;
                }
                fragments = new ByteArrayOutputStream();
                if (payload != null) {
                    fragments.write(payload, 0, payload.length);
                }
                continue;
            }
            if (opcode == OPCODE_CONTINUATION) {
                if (fragments == null) {
                    throw protocolError("preview-bridge sent a continuation without a start frame");
                }
                if (payload == null) {
                    oversized = true;
                } else if (fragments.size() + payload.length > MAX_MESSAGE_BYTES) {
                    oversized = true;
                } else {
                    fragments.write(payload, 0, payload.length);
                }
                if (fin) {
                    return oversized ? null : fragments.toByteArray();
                }
                continue;
            }
            throw protocolError("preview-bridge sent an unsupported websocket opcode " + opcode);
        }
    }

    private byte[] readPayload(long length, long deadlineMs, long replyTimeoutMs) {
        try {
            if (length > MAX_MESSAGE_BYTES) {
                byte[] discard = new byte[8192];
                long remaining = length;
                while (remaining > 0L) {
                    int want = (int) Math.min(discard.length, remaining);
                    applyTimeout(deadlineMs, replyTimeoutMs);
                    int read = in.read(discard, 0, want);
                    if (read < 0) {
                        throw new DaSessionException(502, "BRIDGE_INPUT_CHANNEL_CLOSED",
                                "preview-bridge closed the websocket mid-frame");
                    }
                    remaining -= read;
                }
                return null;
            }
            byte[] payload = new byte[(int) length];
            int offset = 0;
            while (offset < payload.length) {
                applyTimeout(deadlineMs, replyTimeoutMs);
                int read = in.read(payload, offset, payload.length - offset);
                if (read < 0) {
                    throw new DaSessionException(502, "BRIDGE_INPUT_CHANNEL_CLOSED",
                            "preview-bridge closed the websocket mid-frame");
                }
                offset += read;
            }
            return payload;
        } catch (SocketTimeoutException ex) {
            throw timeout(replyTimeoutMs);
        } catch (IOException ex) {
            throw new DaSessionException(502, "BRIDGE_INPUT_CHANNEL_CLOSED",
                    "preview-bridge websocket read failed: "
                            + DaSessionBridgeSupport.scrubSecret(DaSessionBridgeSupport.safeMessage(ex), token));
        }
    }

    private int readByte(long deadlineMs, long replyTimeoutMs) {
        try {
            applyTimeout(deadlineMs, replyTimeoutMs);
            int b = in.read();
            if (b < 0) {
                throw new DaSessionException(502, "BRIDGE_INPUT_CHANNEL_CLOSED",
                        "preview-bridge closed the websocket before acknowledging human input");
            }
            return b;
        } catch (SocketTimeoutException ex) {
            throw timeout(replyTimeoutMs);
        } catch (IOException ex) {
            throw new DaSessionException(502, "BRIDGE_INPUT_CHANNEL_CLOSED",
                    "preview-bridge websocket read failed: "
                            + DaSessionBridgeSupport.scrubSecret(DaSessionBridgeSupport.safeMessage(ex), token));
        }
    }

    private void applyTimeout(long deadlineMs, long replyTimeoutMs) throws IOException {
        long remaining = deadlineMs - System.currentTimeMillis();
        if (remaining <= 0L) {
            throw timeout(replyTimeoutMs);
        }
        socket.setSoTimeout((int) Math.min(remaining, Integer.MAX_VALUE));
    }

    private DaSessionException timeout(long replyTimeoutMs) {
        return new DaSessionException(502, "BRIDGE_INPUT_TIMEOUT",
                "preview-bridge did not acknowledge human input within " + replyTimeoutMs + "ms");
    }

    private DaSessionException protocolError(String message) {
        return new DaSessionException(502, "BRIDGE_WS_PROTOCOL_ERROR", message);
    }

    private void writeFrame(int opcode, byte[] payload) throws IOException {
        out.write(0x80 | opcode);
        if (payload.length < 126) {
            out.write(0x80 | payload.length);
        } else if (payload.length <= 0xFFFF) {
            out.write(0x80 | 126);
            out.write((payload.length >> 8) & 0xFF);
            out.write(payload.length & 0xFF);
        } else {
            out.write(0x80 | 127);
            long length = payload.length;
            for (int i = 7; i >= 0; i--) {
                out.write((int) ((length >> (8 * i)) & 0xFF));
            }
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        out.write(mask);
        byte[] masked = new byte[payload.length];
        for (int i = 0; i < payload.length; i++) {
            masked[i] = (byte) (payload[i] ^ mask[i % 4]);
        }
        out.write(masked);
        out.flush();
    }

    int framesSkipped() {
        return framesSkipped;
    }

    @Override
    public void close() {
        if (closed) {
            closeQuietly(socket);
            return;
        }
        closed = true;
        try {
            writeFrame(OPCODE_CLOSE, new byte[0]);
        } catch (IOException ignored) {
            // Best effort: the socket is closed below either way.
        }
        closeQuietly(socket);
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}