package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loopback-restricted local filesystem inspection and direct local file upload support backing
 * Tauri native drag-and-drop ({@code POST /knowledge/paths/inspect} and {@code localFilePath}
 * uploads on {@code POST /knowledge/datasets/{id}/documents/upload}).
 */
public final class KnowledgeLocalPathSupport {

    private KnowledgeLocalPathSupport() {
    }

    public static final class PayloadTooLargeException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        public PayloadTooLargeException(String message) {
            super(message);
        }
    }

    public static final class ValidatedLocalFile {
        public final Path path;
        public final String fileName;
        public final byte[] bytes;

        ValidatedLocalFile(Path path, String fileName, byte[] bytes) {
            this.path = path;
            this.fileName = fileName;
            this.bytes = bytes;
        }
    }

    public static boolean isLoopbackRequest(InetAddress clientAddress, Map<String, String> headers) {
        if (clientAddress == null || !clientAddress.isLoopbackAddress()) {
            return false;
        }
        if (headers == null || headers.isEmpty()) {
            return true;
        }
        String xff = headers.get("x-forwarded-for");
        if (!isBlank(xff) && !allLoopbackIps(xff.split(","))) {
            return false;
        }
        String realIp = headers.get("x-real-ip");
        if (!isBlank(realIp) && !isLoopbackLiteral(realIp)) {
            return false;
        }
        String cfIp = headers.get("cf-connecting-ip");
        if (!isBlank(cfIp) && !isLoopbackLiteral(cfIp)) {
            return false;
        }
        String forwarded = headers.get("forwarded");
        if (!isBlank(forwarded)) {
            return false;
        }
        return true;
    }

    public static Map<String, Object> inspectPaths(List<String> rawPaths) {
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        if (rawPaths != null) {
            for (String raw : rawPaths) {
                items.add(inspectSinglePath(raw));
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        return out;
    }

    static Map<String, Object> inspectSinglePath(String rawPath) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        if (isBlank(rawPath)) {
            item.put("path", "");
            item.put("name", "");
            item.put("exists", Boolean.FALSE);
            item.put("isDir", Boolean.FALSE);
            item.put("isObsidianVault", Boolean.FALSE);
            item.put("sizeBytes", Long.valueOf(0L));
            item.put("supported", Boolean.FALSE);
            item.put("reason", "Empty path");
            return item;
        }
        String trimmed = rawPath.trim();
        Path normalized;
        try {
            normalized = Paths.get(trimmed).toAbsolutePath().normalize();
        } catch (InvalidPathException ex) {
            item.put("path", trimmed);
            item.put("name", trimmed);
            item.put("exists", Boolean.FALSE);
            item.put("isDir", Boolean.FALSE);
            item.put("isObsidianVault", Boolean.FALSE);
            item.put("sizeBytes", Long.valueOf(0L));
            item.put("supported", Boolean.FALSE);
            item.put("reason", "Invalid path syntax");
            return item;
        }
        Path namePath = normalized.getFileName();
        String name = namePath == null ? normalized.toString() : namePath.toString();
        item.put("path", normalized.toString());
        item.put("name", name);

        if (!Files.exists(normalized)) {
            item.put("exists", Boolean.FALSE);
            item.put("isDir", Boolean.FALSE);
            item.put("isObsidianVault", Boolean.FALSE);
            item.put("sizeBytes", Long.valueOf(0L));
            item.put("supported", Boolean.FALSE);
            item.put("reason", "Path does not exist");
            return item;
        }
        item.put("exists", Boolean.TRUE);

        if (Files.isDirectory(normalized)) {
            item.put("isDir", Boolean.TRUE);
            item.put("isObsidianVault", Boolean.valueOf(LinkedFolderScanner.isObsidianVault(normalized)));
            item.put("sizeBytes", Long.valueOf(0L));
            item.put("supported", Boolean.TRUE);
            return item;
        }

        if (Files.isRegularFile(normalized)) {
            item.put("isDir", Boolean.FALSE);
            item.put("isObsidianVault", Boolean.FALSE);
            long sizeBytes;
            try {
                sizeBytes = Files.size(normalized);
            } catch (IOException ex) {
                item.put("sizeBytes", Long.valueOf(0L));
                item.put("supported", Boolean.FALSE);
                item.put("reason", "Unable to read file size");
                return item;
            }
            item.put("sizeBytes", Long.valueOf(sizeBytes));
            if (sizeBytes > DocumentParserService.MAX_UPLOAD_BYTES) {
                item.put("supported", Boolean.FALSE);
                item.put("reason", "File exceeds 20 MiB limit");
                return item;
            }
            if (sizeBytes <= 0L) {
                item.put("supported", Boolean.FALSE);
                item.put("reason", "File is empty");
                return item;
            }
            String ext = DocumentParserLoaderAdapter.extractExtension(name);
            if (!DocumentParserLoaderAdapter.isSupportedExtension(ext)) {
                item.put("supported", Boolean.FALSE);
                item.put("reason", ext.isEmpty() ? "Unsupported file without extension" : ("Unsupported file type: ." + ext));
                return item;
            }
            item.put("supported", Boolean.TRUE);
            return item;
        }

        item.put("isDir", Boolean.FALSE);
        item.put("isObsidianVault", Boolean.FALSE);
        item.put("sizeBytes", Long.valueOf(0L));
        item.put("supported", Boolean.FALSE);
        item.put("reason", "Not a regular file or directory");
        return item;
    }

    public static ValidatedLocalFile readValidatedLocalFile(String localFilePath, String overrideFileName) throws IOException {
        if (isBlank(localFilePath)) {
            throw new IllegalArgumentException("localFilePath is required");
        }
        Path normalized;
        try {
            normalized = Paths.get(localFilePath.trim()).toAbsolutePath().normalize();
        } catch (InvalidPathException ex) {
            throw new IllegalArgumentException("Invalid localFilePath: " + localFilePath);
        }
        if (!Files.exists(normalized) || !Files.isRegularFile(normalized)) {
            throw new IllegalArgumentException("Local file does not exist or is not a regular file: " + normalized);
        }
        long size = Files.size(normalized);
        if (size > DocumentParserService.MAX_UPLOAD_BYTES) {
            throw new PayloadTooLargeException("Local file exceeds 20 MiB limit (" + size + " bytes)");
        }
        if (size <= 0L) {
            throw new IllegalArgumentException("Local file is empty: " + normalized);
        }
        Path fileNamePath = normalized.getFileName();
        String derivedName = fileNamePath == null ? "document.md" : fileNamePath.toString();
        String resolvedName = isBlank(overrideFileName) ? derivedName : overrideFileName.trim();
        String ext = DocumentParserLoaderAdapter.extractExtension(resolvedName);
        if (!ext.isEmpty() && !DocumentParserLoaderAdapter.isSupportedExtension(ext)) {
            throw new IllegalArgumentException("Unsupported local file type: ." + ext);
        }
        byte[] bytes = Files.readAllBytes(normalized);
        if (bytes.length > DocumentParserService.MAX_UPLOAD_BYTES) {
            throw new PayloadTooLargeException("Local file exceeds 20 MiB limit");
        }
        return new ValidatedLocalFile(normalized, resolvedName, bytes);
    }

    private static boolean allLoopbackIps(String[] parts) {
        for (String part : parts) {
            if (!isBlank(part) && !isLoopbackLiteral(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isLoopbackLiteral(String rawIp) {
        String s = rawIp.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("[") && s.endsWith("]")) {
            s = s.substring(1, s.length() - 1);
        }
        if ("localhost".equals(s) || "127.0.0.1".equals(s) || "::1".equals(s) || "0:0:0:0:0:0:0:1".equals(s)) {
            return true;
        }
        if (s.startsWith("127.")) {
            return true;
        }
        return false;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
