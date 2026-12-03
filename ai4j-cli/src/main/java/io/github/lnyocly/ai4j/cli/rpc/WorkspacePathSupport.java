package io.github.lnyocly.ai4j.cli.rpc;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;

/**
 * Shared path resolution and HTTP download header helpers for workspace/sandbox file links.
 */
final class WorkspacePathSupport {

    private WorkspacePathSupport() {
    }

    static Path resolveRawWorkspaceFile(Path workspacePath,
                                        Collection<Path> extraReadableRoots,
                                        String rawPath) {
        if (workspacePath == null || rawPath == null || rawPath.trim().isEmpty()) {
            return null;
        }
        String normalizedInput = stripVirtualFileScheme(rawPath.trim());
        if (normalizedInput.isEmpty()) {
            return null;
        }
        Path normWs = workspacePath.toAbsolutePath().normalize();
        Path resolved = resolveNormalizedInput(normWs, extraReadableRoots, normalizedInput);
        if (resolved != null) {
            return resolved;
        }
        if (normalizedInput.indexOf('%') >= 0) {
            String decoded = decodePercentEncodedPath(normalizedInput);
            if (!decoded.isEmpty() && !decoded.equals(normalizedInput)) {
                return resolveNormalizedInput(normWs, extraReadableRoots, decoded);
            }
        }
        return null;
    }

    private static Path resolveNormalizedInput(Path normWs,
                                               Collection<Path> extraReadableRoots,
                                               String normalizedInput) {
        Path direct = tryResolveAllowedRegularFile(normWs, extraReadableRoots, normalizedInput);
        if (direct != null) {
            return direct;
        }
        // Support LLM sandbox virtual paths such as `sandbox:/mnt/data/report.docx` or `/report.docx`.
        String slashNormalized = normalizedInput.replace('\\', '/');
        if (slashNormalized.startsWith("/mnt/data/")) {
            Path rel = tryResolveInsideWorkspace(normWs, slashNormalized.substring("/mnt/data/".length()));
            if (rel != null) {
                return rel;
            }
        }
        if (slashNormalized.startsWith("/")) {
            String withoutLeading = slashNormalized.replaceFirst("^/+", "");
            if (!withoutLeading.isEmpty()) {
                Path rel = tryResolveInsideWorkspace(normWs, withoutLeading);
                if (rel != null) {
                    return rel;
                }
            }
        }
        return null;
    }

    private static String decodePercentEncodedPath(String value) {
        try {
            // Preserve literal '+' signs in file names while decoding UTF-8 %XX sequences.
            return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8").trim();
        } catch (UnsupportedEncodingException | IllegalArgumentException ex) {
            return "";
        }
    }

    static String stripVirtualFileScheme(String raw) {
        if (raw == null) {
            return "";
        }
        String out = raw.trim();
        out = out.replaceFirst(
                "(?i)^(?:file://(?:localhost)?|sandbox:(?://(?:localhost)?)?|computer:(?://(?:localhost)?)?|attachment:(?://)?|deliverable:(?://)?)",
                "");
        if (out.length() >= 3 && out.charAt(0) == '/' && Character.isLetter(out.charAt(1)) && out.charAt(2) == ':') {
            out = out.substring(1);
        }
        return out.trim();
    }

    private static Path tryResolveAllowedRegularFile(Path normWs,
                                                     Collection<Path> extraReadableRoots,
                                                     String rawPath) {
        try {
            Path candidate = Paths.get(rawPath);
            Path resolved = candidate.isAbsolute()
                    ? candidate.toAbsolutePath().normalize()
                    : normWs.resolve(candidate).normalize();
            if (!isAllowedReadablePath(normWs, extraReadableRoots, resolved)) {
                return null;
            }
            return Files.isRegularFile(resolved) ? resolved : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static Path tryResolveInsideWorkspace(Path normWs, String relativePath) {
        try {
            Path resolved = normWs.resolve(relativePath).normalize();
            if (!resolved.startsWith(normWs)) {
                return null;
            }
            return Files.isRegularFile(resolved) ? resolved : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean isAllowedReadablePath(Path normWs,
                                                 Collection<Path> extraReadableRoots,
                                                 Path resolved) {
        Path userHome = Paths.get(System.getProperty("user.home", ".")).toAbsolutePath().normalize();
        Path ai4jHome = userHome.resolve(".ai4j").normalize();
        Path agentsSkills = userHome.resolve(".agents").resolve("skills").normalize();
        Path claudeSkills = userHome.resolve(".claude").resolve("skills").normalize();
        if (resolved.startsWith(normWs)
                || resolved.startsWith(ai4jHome)
                || resolved.startsWith(agentsSkills)
                || resolved.startsWith(claudeSkills)) {
            return true;
        }
        if (extraReadableRoots != null) {
            for (Path root : extraReadableRoots) {
                if (root != null && resolved.startsWith(root.toAbsolutePath().normalize())) {
                    return true;
                }
            }
        }
        return false;
    }

    static String buildAttachmentContentDisposition(String fileName) {
        String safe = (fileName == null || fileName.trim().isEmpty()) ? "download" : fileName.trim();
        safe = safe.replace("\"", "").replace("\r", "").replace("\n", "");
        StringBuilder ascii = new StringBuilder();
        for (int i = 0; i < safe.length(); i++) {
            char ch = safe.charAt(i);
            ascii.append((ch >= 0x20 && ch <= 0x7E) ? ch : '_');
        }
        String asciiFallback = ascii.toString().trim();
        if (asciiFallback.isEmpty() || asciiFallback.replace("_", "").replace(".", "").isEmpty()) {
            int dot = safe.lastIndexOf('.');
            String ext = (dot > 0 && dot < safe.length() - 1) ? safe.substring(dot).replaceAll("[^a-zA-Z0-9.]", "") : "";
            asciiFallback = "download" + ext;
        }
        String encoded;
        try {
            encoded = URLEncoder.encode(safe, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException ex) {
            encoded = asciiFallback;
        }
        return "attachment; filename=\"" + asciiFallback + "\"; filename*=UTF-8''" + encoded;
    }
}
