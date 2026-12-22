package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Child-process launcher and loopback handshake discovery for
 * {@code da session preview-bridge <id>}.
 */
final class DaSessionBridgeProcessSupport {

    private static final int MAX_HANDSHAKE_BYTES = 64 * 1024;
    private static final int MAX_QUEUED_PROCESS_LINES = 512;

    private DaSessionBridgeProcessSupport() {
    }

    static DaSessionProcessManager.BridgeProcessLauncher defaultLauncher() {
        return new DaSessionProcessManager.BridgeProcessLauncher() {
            @Override
            public DaSessionProcessManager.BridgeProcessHandle launch(List<String> command, Path workDir,
                                                                      Map<String, String> env)
                    throws IOException {
                ProcessBuilder builder = new ProcessBuilder(command);
                builder.directory(workDir.toFile());
                builder.redirectErrorStream(true);
                // Keep the child's stdin pipe open for the whole bridge lifetime: `da session
                // preview-bridge` terminates as soon as stdin reaches EOF (measured against
                // da 0.3.18), so closing or redirecting stdin here would kill the bridge right
                // after the handshake.
                builder.redirectInput(ProcessBuilder.Redirect.PIPE);
                if (env != null && !env.isEmpty()) {
                    builder.environment().putAll(env);
                }
                final Process process = builder.start();
                final LinkedBlockingQueue<String> lines =
                        new LinkedBlockingQueue<String>(MAX_QUEUED_PROCESS_LINES);
                Thread reader = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try (BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(
                                process.getInputStream(), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = bufferedReader.readLine()) != null) {
                                if (!lines.offer(line)) {
                                    // Bounded buffer: drop extra output once full.
                                }
                            }
                        } catch (IOException ignored) {
                        }
                    }
                }, "ai4j-da-preview-bridge-reader");
                reader.setDaemon(true);
                reader.start();
                return new DaSessionProcessManager.BridgeProcessHandle() {
                    @Override
                    public boolean isAlive() {
                        return process.isAlive();
                    }

                    @Override
                    public void destroy() {
                        process.destroy();
                        try {
                            if (!process.waitFor(2L, TimeUnit.SECONDS)) {
                                process.destroyForcibly();
                                process.waitFor(2L, TimeUnit.SECONDS);
                            }
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            process.destroyForcibly();
                        }
                    }

                    @Override
                    public List<String> drainLines() {
                        List<String> drained = new ArrayList<String>();
                        lines.drainTo(drained);
                        return drained;
                    }

                    @Override
                    public Integer exitCode() {
                        try {
                            return process.isAlive() ? null : Integer.valueOf(process.exitValue());
                        } catch (IllegalThreadStateException ex) {
                            return null;
                        }
                    }
                };
            }
        };
    }

    static DaSessionBridgeSupport.BridgeHandshake awaitHandshake(Path ws,
                                                                 String sessionId,
                                                                 DaSessionProcessManager.BridgeProcessHandle handle,
                                                                 long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        StringBuilder buffer = new StringBuilder();
        while (true) {
            DaSessionBridgeSupport.BridgeHandshake parsed = consumeLines(handle.drainLines(), buffer);
            if (parsed != null) {
                return parsed;
            }
            DaSessionBridgeSupport.BridgeHandshake fromFile = tryReadHandshakeFromSessionFiles(ws, sessionId);
            if (fromFile != null) {
                return fromFile;
            }
            if (!handle.isAlive()) {
                DaSessionBridgeSupport.BridgeHandshake remaining = consumeLines(handle.drainLines(), buffer);
                if (remaining != null) {
                    return remaining;
                }
                Integer exit = handle.exitCode();
                throw new DaSessionException(502, "BRIDGE_START_FAILED",
                        "preview-bridge exited before handshake" + (exit == null ? "" : " (exit=" + exit + ")"));
            }
            if (System.currentTimeMillis() >= deadline) {
                throw new DaSessionException(504, "BRIDGE_START_TIMEOUT",
                        "preview-bridge did not report a loopback endpoint within " + timeoutMs + "ms");
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new DaSessionException(502, "BRIDGE_START_FAILED",
                        "Interrupted while waiting for preview-bridge handshake");
            }
        }
    }

    private static DaSessionBridgeSupport.BridgeHandshake consumeLines(List<String> lines,
                                                                       StringBuilder buffer) {
        if (lines == null) {
            return null;
        }
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            if (buffer.length() + line.length() + 1 > MAX_HANDSHAKE_BYTES) {
                buffer.setLength(0);
            }
            buffer.append(line).append('\n');
            DaSessionBridgeSupport.BridgeHandshake parsed = DaSessionBridgeSupport.tryParseHandshake(
                    buffer.toString());
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private static DaSessionBridgeSupport.BridgeHandshake tryReadHandshakeFromSessionFiles(Path ws,
                                                                                           String sessionId) {
        Path sessionDir = ws.resolve(".da").resolve("sessions").resolve(sessionId);
        for (String name : new String[]{"bridge.json", "preview-bridge.json"}) {
            Path candidate = sessionDir.resolve(name);
            if (!DaSessionBridgeSupport.isContainedRegularFile(ws, candidate) || !Files.isRegularFile(candidate)) {
                continue;
            }
            ObjectNode node = DaSessionBridgeSupport.readJsonFile(candidate, MAX_HANDSHAKE_BYTES);
            if (node == null) {
                continue;
            }
            try {
                DaSessionBridgeSupport.BridgeHandshake handshake =
                        DaSessionBridgeSupport.parseHandshakeNode(node);
                if (handshake != null) {
                    return handshake;
                }
            } catch (DaSessionException ignored) {
                // Ignore stale/invalid bridge state files; stdout handshake still takes precedence.
            }
        }
        return null;
    }

    static void destroyQuietly(DaSessionProcessManager.BridgeProcessHandle handle) {
        if (handle == null) {
            return;
        }
        try {
            handle.destroy();
        } catch (RuntimeException ignored) {
        }
    }
}
