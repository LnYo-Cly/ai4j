package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Sanitized preview frame/meta resolution and workspace-confined export path validation.
 */
final class DaSessionPreviewStore {

    private static final int MAX_META_BYTES = 1024 * 1024;
    private static final int MAX_FRAME_BYTES = 8 * 1024 * 1024;

    static final class PreviewFiles {
        final Path pngPath;
        final Map<String, Object> meta;

        PreviewFiles(Path pngPath, Map<String, Object> meta) {
            this.pngPath = pngPath;
            this.meta = meta;
        }
    }

    private DaSessionPreviewStore() {
    }

    static PreviewFiles resolvePreviewFiles(Path ws, String sessionId, String token) {
        List<Path> candidateDirs = new ArrayList<Path>();
        Path sessionsBase = ws.resolve(".da").resolve("sessions").resolve(sessionId);
        candidateDirs.add(sessionsBase);
        candidateDirs.add(sessionsBase.resolve("preview"));
        candidateDirs.add(sessionsBase.resolve("preview-frames"));
        candidateDirs.add(ws.resolve(".da").resolve("preview").resolve(sessionId));
        Path png = null;
        for (Path dir : candidateDirs) {
            Path candidate = dir.resolve("preview.png");
            if (DaSessionBridgeSupport.isContainedRegularFile(ws, candidate) && Files.isRegularFile(candidate)) {
                png = candidate;
                break;
            }
        }
        Map<String, Object> meta = null;
        for (Path dir : candidateDirs) {
            Path candidate = dir.resolve("preview.json");
            if (DaSessionBridgeSupport.isContainedRegularFile(ws, candidate) && Files.isRegularFile(candidate)) {
                ObjectNode node = DaSessionBridgeSupport.readJsonFile(candidate, MAX_META_BYTES);
                if (node != null) {
                    meta = DaSessionBridgeSupport.sanitizeMap(CliJson.toPlainMap(node), token);
                }
                break;
            }
        }
        return new PreviewFiles(png, meta);
    }

    static boolean hasPreviewPng(Path ws, String sessionId) {
        return resolvePreviewFiles(ws, sessionId, null).pngPath != null;
    }

    static byte[] readFrameBytes(Path pngPath) {
        try {
            long size = Files.size(pngPath);
            if (size <= 0L || size > MAX_FRAME_BYTES) {
                throw new DaSessionException(413, "PREVIEW_FRAME_TOO_LARGE",
                        "preview.png is empty or exceeds the frame size limit");
            }
            return Files.readAllBytes(pngPath);
        } catch (IOException ex) {
            throw new DaSessionException(500, "PREVIEW_FRAME_READ_FAILED",
                    "Failed to read preview.png: " + DaSessionBridgeSupport.safeMessage(ex));
        }
    }

    static Path resolveExportPath(Path ws, String sessionId, String rawPath) {
        String raw = rawPath == null ? null : rawPath.trim();
        if (raw == null || raw.isEmpty()) {
            raw = ".da/exports/" + sessionId + ".yaml";
        }
        if (raw.indexOf('\0') >= 0) {
            throw new DaSessionException(400, "INVALID_EXPORT_PATH", "Export path contains a NUL byte");
        }
        String normalizedSeparators = raw.replace('\\', '/');
        if (normalizedSeparators.startsWith("/") || normalizedSeparators.startsWith("~")
                || normalizedSeparators.matches("^[A-Za-z]:.*")) {
            throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                    "Export path must be relative to the workspace root");
        }
        try {
            if (Paths.get(raw).isAbsolute()) {
                throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                        "Export path must be relative to the workspace root");
            }
        } catch (RuntimeException ex) {
            if (ex instanceof DaSessionException) {
                throw ex;
            }
            throw new DaSessionException(400, "INVALID_EXPORT_PATH", "Export path is not a valid path");
        }
        for (String segment : normalizedSeparators.split("/")) {
            if ("..".equals(segment)) {
                throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                        "Export path must not contain `..` traversal segments");
            }
        }
        String lower = normalizedSeparators.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".yaml") && !lower.endsWith(".yml")) {
            throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                    "Export path must end with .yaml or .yml");
        }
        Path target = ws.resolve(normalizedSeparators).normalize();
        if (target.equals(ws) || !target.startsWith(ws)) {
            throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                    "Export path escapes the workspace root");
        }
        if (Files.isSymbolicLink(target)) {
            throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                    "Export target must not be a symbolic link");
        }
        Path existing = target;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing != null) {
            verifyContainedRealPath(ws, existing);
        }
        return target;
    }

    static void verifyContainedRealPath(Path ws, Path path) {
        if (path == null) {
            return;
        }
        try {
            Path wsReal = ws.toRealPath();
            Path candidateReal = path.toRealPath();
            if (!candidateReal.startsWith(wsReal)) {
                throw new DaSessionException(400, "INVALID_EXPORT_PATH",
                        "Export path escapes the workspace root");
            }
        } catch (IOException ignored) {
            // Non-existent intermediate directories are validated lexically before creation.
        }
    }
}
