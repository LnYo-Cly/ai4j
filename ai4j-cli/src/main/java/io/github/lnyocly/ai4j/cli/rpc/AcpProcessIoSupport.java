package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Non-blocking ACP child-process stdio helpers preventing Windows OS pipe deadlocks:
 * drains {@code stderr} continuously into a bounded diagnostic tail and writes large
 * {@code session/prompt} JSON-RPC frames asynchronously while {@code stdout} is read.
 */
final class AcpProcessIoSupport {

    private AcpProcessIoSupport() {
    }

    static StringBuilder startProcessStderrDrain(final InputStream errStream, String threadName) {
        final StringBuilder tail = new StringBuilder();
        if (errStream == null) {
            return tail;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(errStream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (tail) {
                            if (tail.length() > 1500) {
                                tail.delete(0, tail.length() - 1000);
                            }
                            tail.append(line).append('\n');
                        }
                    }
                } catch (IOException ignored) {
                }
            }
        }, threadName == null ? "ai4j-acp-stderr" : threadName);
        t.setDaemon(true);
        t.start();
        return tail;
    }

    static String readStderrTail(StringBuilder tail) {
        if (tail == null) return "";
        synchronized (tail) {
            String s = tail.toString().trim();
            return s.length() > 300 ? s.substring(s.length() - 300) : s;
        }
    }

    static Thread sendJsonRpcAsync(final BufferedWriter stdin,
                                   final int id,
                                   final String method,
                                   final Map<String, Object> params,
                                   final AtomicReference<IOException> writeError) {
        Thread writer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Map<String, Object> frame = new LinkedHashMap<String, Object>();
                    frame.put("jsonrpc", "2.0");
                    frame.put("id", Integer.valueOf(id));
                    frame.put("method", method);
                    frame.put("params", params);
                    String serialized = CliJson.toJson(frame);
                    synchronized (stdin) {
                        stdin.write(serialized);
                        stdin.write("\n");
                        stdin.flush();
                    }
                } catch (IOException ex) {
                    if (writeError != null) writeError.compareAndSet(null, ex);
                }
            }
        }, "ai4j-acp-stdin-" + id);
        writer.setDaemon(true);
        writer.start();
        return writer;
    }
}
