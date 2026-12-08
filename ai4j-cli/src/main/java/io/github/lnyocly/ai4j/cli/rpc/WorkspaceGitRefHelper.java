package io.github.lnyocly.ai4j.cli.rpc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight Git ref resolver for pinning submissions and facts to observed commit/tree hashes.
 */
final class WorkspaceGitRefHelper {

    private WorkspaceGitRefHelper() {
    }

    static String captureGitRef(Path workspacePath, String ref) {
        if (workspacePath == null || !Files.isDirectory(workspacePath) || ref == null || ref.trim().isEmpty()) {
            return null;
        }
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("git", "rev-parse", "--verify", ref);
            pb.directory(workspacePath.toFile());
            pb.redirectErrorStream(true);
            process = pb.start();
            final InputStream stdout = process.getInputStream();
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            Thread drainer = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] buf = new byte[512];
                    try {
                        int n;
                        while ((n = stdout.read(buf)) >= 0) {
                            if (out.size() < 4096) {
                                out.write(buf, 0, Math.min(n, 4096 - out.size()));
                            }
                        }
                    } catch (IOException ignored) {
                        // Pipe closed when process exits or is forcibly destroyed on timeout.
                    }
                }
            }, "ai4j-git-ref-drain");
            drainer.setDaemon(true);
            drainer.start();
            if (!process.waitFor(3L, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                drainer.join(200L);
                return null;
            }
            drainer.join(500L);
            if (process.exitValue() != 0) {
                return null;
            }
            String value = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
            return value.isEmpty() ? null : value;
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }
}
