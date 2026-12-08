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
            byte[] bytes = readAllBytes(process.getInputStream());
            if (!process.waitFor(3L, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() != 0) {
                return null;
            }
            String value = new String(bytes, StandardCharsets.UTF_8).trim();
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

    private static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[512];
        int n;
        while ((n = in.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
