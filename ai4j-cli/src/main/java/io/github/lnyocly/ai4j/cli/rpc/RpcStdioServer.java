package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Thin newline-delimited JSON (NDJSON) over STDIO transport for {@link TuiBridgeService}.
 *
 * <p>Protocol lines on stdout:
 * <ul>
 *   <li>Response: {@code {"type":"response","id":"...","ok":true,"result":{...}}}</li>
 *   <li>Event:    {@code {"type":"event","event":"<name>","data":{...}}}</li>
 * </ul>
 *
 * <p>When stdin hits EOF (parent TUI exited or crashed), the loop terminates immediately and closes
 * {@link TuiBridgeService}, leaving zero orphan JVM processes.
 */
public class RpcStdioServer implements Closeable {

    private final InputStream inputStream;
    private final PrintWriter protocolOut;
    private final PrintWriter errorOut;
    private final TuiBridgeService service;
    private final Object writeLock = new Object();

    public RpcStdioServer(InputStream inputStream,
                          OutputStream protocolOutputStream,
                          OutputStream errorOutputStream,
                          TuiBridgeService service) {
        this.inputStream = inputStream;
        this.protocolOut = new PrintWriter(new OutputStreamWriter(protocolOutputStream, StandardCharsets.UTF_8), true);
        this.errorOut = new PrintWriter(new OutputStreamWriter(errorOutputStream, StandardCharsets.UTF_8), true);
        this.service = service;
    }

    public int run() {
        AutoCloseable subscription = service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
            @Override
            public void accept(TuiBridgeService.BridgeEvent event) {
                writeEvent(event.getEvent(), event.getData());
            }
        });

        try {
            // Announce readiness immediately so parent TUI can start interacting without polling
            writeEvent("ready", service.buildInitializeResult());

            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                ObjectNode request;
                try {
                    request = CliJson.parseObject(trimmed);
                } catch (RuntimeException ex) {
                    writeErrorResponse(null, "Invalid JSON request: " + safeMessage(ex));
                    continue;
                }
                if (request == null) {
                    continue;
                }
                String id = CliJson.getString(request, "id");
                String method = CliJson.getString(request, "method");
                ObjectNode params = CliJson.getObject(request, "params");

                try {
                    Map<String, Object> result = service.handleRequest(method, params);
                    writeSuccessResponse(id, result);
                    if ("shutdown".equals(method)) {
                        return 0;
                    }
                } catch (Exception ex) {
                    writeErrorResponse(id, safeMessage(ex));
                }
            }
            return 0;
        } catch (IOException ex) {
            logError("RPC stdio read error: " + safeMessage(ex));
            return 1;
        } finally {
            try {
                subscription.close();
            } catch (Exception ignored) {
            }
            close();
        }
    }

    private void writeSuccessResponse(String id, Map<String, Object> result) {
        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
        envelope.put("type", "response");
        if (id != null) {
            envelope.put("id", id);
        }
        envelope.put("ok", Boolean.TRUE);
        envelope.put("result", result);
        writeLine(CliJson.toJson(envelope));
    }

    private void writeErrorResponse(String id, String error) {
        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
        envelope.put("type", "response");
        if (id != null) {
            envelope.put("id", id);
        }
        envelope.put("ok", Boolean.FALSE);
        envelope.put("error", error);
        writeLine(CliJson.toJson(envelope));
    }

    private void writeEvent(String eventName, Map<String, Object> data) {
        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
        envelope.put("type", "event");
        envelope.put("event", eventName);
        envelope.put("data", data);
        writeLine(CliJson.toJson(envelope));
    }

    private void writeLine(String json) {
        synchronized (writeLock) {
            protocolOut.println(json);
            protocolOut.flush();
        }
    }

    private void logError(String message) {
        synchronized (writeLock) {
            errorOut.println(message);
            errorOut.flush();
        }
    }

    @Override
    public void close() {
        service.close();
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "unknown error";
        }
        String msg = ex.getMessage();
        return msg == null || msg.trim().isEmpty() ? ex.getClass().getSimpleName() : msg.trim();
    }
}
