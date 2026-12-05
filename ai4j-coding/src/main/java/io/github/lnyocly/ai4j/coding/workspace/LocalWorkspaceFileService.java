package io.github.lnyocly.ai4j.coding.workspace;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

public class LocalWorkspaceFileService implements WorkspaceFileService {

    public static final String KIND_TEXT = "text";
    public static final String KIND_IMAGE = "image";
    public static final String KIND_DOCUMENT = "document";
    public static final String KIND_AUDIO = "audio";
    public static final String KIND_VIDEO = "video";
    public static final String KIND_BINARY = "binary";

    private static final int SNIFF_PROBE_BYTES = 8192;
    private static final Map<String, MediaDescriptor> EXTENSION_MEDIA_MAP = buildExtensionMediaMap();

    private final WorkspaceContext workspaceContext;
    private volatile WorkspaceBinaryFileHandler binaryFileHandler;

    public LocalWorkspaceFileService(WorkspaceContext workspaceContext) {
        this(workspaceContext, null);
    }

    public LocalWorkspaceFileService(WorkspaceContext workspaceContext,
                                     WorkspaceBinaryFileHandler binaryFileHandler) {
        this.workspaceContext = workspaceContext;
        this.binaryFileHandler = binaryFileHandler;
    }

    public WorkspaceBinaryFileHandler getBinaryFileHandler() {
        return binaryFileHandler;
    }

    public void setBinaryFileHandler(WorkspaceBinaryFileHandler binaryFileHandler) {
        this.binaryFileHandler = binaryFileHandler;
    }

    @Override
    public List<WorkspaceEntry> listFiles(String path, int maxDepth, int maxEntries) throws IOException {
        Path start = workspaceContext.resolveReadablePath(path);
        if (!Files.exists(start)) {
            return Collections.emptyList();
        }
        if (!Files.isDirectory(start)) {
            throw new IllegalArgumentException("Path is not a directory: " + path);
        }

        int effectiveMaxDepth = maxDepth <= 0 ? 4 : maxDepth;
        int effectiveMaxEntries = maxEntries <= 0 ? 200 : maxEntries;
        List<WorkspaceEntry> entries = new ArrayList<WorkspaceEntry>();

        try (Stream<Path> stream = Files.walk(start, effectiveMaxDepth)) {
            Iterator<Path> iterator = stream
                    .filter(candidate -> !candidate.equals(start))
                    .filter(candidate -> !workspaceContext.isExcluded(candidate))
                    .iterator();
            while (iterator.hasNext() && entries.size() < effectiveMaxEntries) {
                Path candidate = iterator.next();
                entries.add(WorkspaceEntry.builder()
                        .path(toRelativePath(candidate))
                        .directory(Files.isDirectory(candidate))
                        .size(safeSize(candidate))
                        .build());
            }
        }

        return entries;
    }

    @Override
    public WorkspaceFileReadResult readFile(String path, Integer startLine, Integer endLine, Integer maxChars) throws IOException {
        Path file = workspaceContext.resolveReadablePath(path);
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("File does not exist: " + path);
        }
        if (Files.isDirectory(file)) {
            throw new IllegalArgumentException("Path is a directory: " + path);
        }

        String relativePath = toRelativePath(file);
        long sizeBytes = safeSize(file);
        byte[] probe = readProbeBytes(file, SNIFF_PROBE_BYTES);

        MediaDescriptor media = detectMediaOrBinary(file, probe);
        if (media != null) {
            return handleBinaryOrMediaFile(file, relativePath, media.kind, media.mimeType, sizeBytes, startLine, endLine, maxChars);
        }

        List<String> lines;
        try {
            lines = readUtf8LinesStrict(file);
        } catch (CharacterCodingException invalidUtf8) {
            return handleBinaryOrMediaFile(file, relativePath, KIND_BINARY, "application/octet-stream", sizeBytes, startLine, endLine, maxChars);
        }

        int effectiveStartLine = startLine == null || startLine < 1 ? 1 : startLine;
        int effectiveEndLine = endLine == null || endLine > lines.size() ? lines.size() : endLine;
        if (effectiveEndLine < effectiveStartLine) {
            effectiveEndLine = effectiveStartLine - 1;
        }

        StringBuilder contentBuilder = new StringBuilder();
        for (int i = effectiveStartLine; i <= effectiveEndLine; i++) {
            if (i > lines.size()) {
                break;
            }
            if (contentBuilder.length() > 0) {
                contentBuilder.append('\n');
            }
            contentBuilder.append(lines.get(i - 1));
        }

        int effectiveMaxChars = maxChars == null || maxChars <= 0 ? 12000 : maxChars;
        String content = contentBuilder.toString();
        boolean truncated = false;
        if (content.length() > effectiveMaxChars) {
            content = content.substring(0, effectiveMaxChars);
            truncated = true;
        }

        return WorkspaceFileReadResult.builder()
                .path(relativePath)
                .content(content)
                .startLine(effectiveStartLine)
                .endLine(effectiveEndLine)
                .truncated(truncated)
                .kind(KIND_TEXT)
                .mimeType("text/plain")
                .sizeBytes(Long.valueOf(sizeBytes))
                .binary(false)
                .build();
    }

    @Override
    public WorkspaceWriteResult writeFile(String path, String content, boolean append) throws IOException {
        Path file = workspaceContext.resolveWorkspacePath(path);
        if (Files.exists(file) && Files.isDirectory(file)) {
            throw new IllegalArgumentException("Path is a directory: " + path);
        }
        boolean created = !Files.exists(file);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        byte[] bytes = content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);
        if (append) {
            Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } else {
            Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        }

        return WorkspaceWriteResult.builder()
                .path(toRelativePath(file))
                .bytesWritten(bytes.length)
                .created(created)
                .appended(append)
                .build();
    }

    private WorkspaceFileReadResult handleBinaryOrMediaFile(Path file,
                                                            String relativePath,
                                                            String kind,
                                                            String mimeType,
                                                            long sizeBytes,
                                                            Integer startLine,
                                                            Integer endLine,
                                                            Integer maxChars) throws IOException {
        WorkspaceBinaryFileHandler handler = this.binaryFileHandler;
        if (handler != null) {
            WorkspaceFileReadResult customResult = handler.handle(
                    file, relativePath, kind, mimeType, sizeBytes, startLine, endLine, maxChars
            );
            if (customResult != null) {
                return customResult;
            }
        }
        String note = buildBinaryNote(kind, mimeType, sizeBytes);
        String summary = "[" + kind + "] " + relativePath + " (" + mimeType + ", " + sizeBytes + " bytes). " + note;
        return WorkspaceFileReadResult.builder()
                .path(relativePath)
                .content(summary)
                .startLine(0)
                .endLine(0)
                .truncated(false)
                .kind(kind)
                .mimeType(mimeType)
                .sizeBytes(Long.valueOf(sizeBytes))
                .binary(true)
                .note(note)
                .build();
    }

    private static String buildBinaryNote(String kind, String mimeType, long sizeBytes) {
        if (KIND_IMAGE.equals(kind)) {
            return "Binary image file (" + mimeType + ", " + sizeBytes
                    + " bytes). Line-based UTF-8 reading is skipped; inspect via a vision/multimodal model or register a WorkspaceBinaryFileHandler.";
        }
        if (KIND_DOCUMENT.equals(kind)) {
            return "Binary document file (" + mimeType + ", " + sizeBytes
                    + " bytes). Line-based UTF-8 reading is skipped; extract text via a document parser or register a WorkspaceBinaryFileHandler.";
        }
        if (KIND_AUDIO.equals(kind)) {
            return "Binary audio file (" + mimeType + ", " + sizeBytes
                    + " bytes). Line-based UTF-8 reading is skipped; transcribe via an audio tool or register a WorkspaceBinaryFileHandler.";
        }
        if (KIND_VIDEO.equals(kind)) {
            return "Binary video file (" + mimeType + ", " + sizeBytes
                    + " bytes). Line-based UTF-8 reading is skipped; inspect via a media tool or register a WorkspaceBinaryFileHandler.";
        }
        return "Binary file (" + mimeType + ", " + sizeBytes
                + " bytes). Line-based UTF-8 reading is skipped; inspect with a specialized binary tool or register a WorkspaceBinaryFileHandler.";
    }

    private static MediaDescriptor detectMediaOrBinary(Path file, byte[] probe) {
        String extension = extractExtension(file);
        if (extension != null) {
            MediaDescriptor byExtension = EXTENSION_MEDIA_MAP.get(extension);
            if (byExtension != null) {
                return byExtension;
            }
        }

        if (probe == null || probe.length == 0) {
            return null;
        }

        MediaDescriptor byMagic = sniffMagicBytes(probe);
        if (byMagic != null) {
            return byMagic;
        }

        if (containsNulByte(probe) || looksLikeBinaryControlData(probe)) {
            return new MediaDescriptor(KIND_BINARY, "application/octet-stream");
        }

        return null;
    }

    private static MediaDescriptor sniffMagicBytes(byte[] probe) {
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (startsWith(probe, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return new MediaDescriptor(KIND_IMAGE, "image/png");
        }
        // JPEG: FF D8 FF
        if (startsWith(probe, 0xFF, 0xD8, 0xFF)) {
            return new MediaDescriptor(KIND_IMAGE, "image/jpeg");
        }
        // GIF: GIF87a / GIF89a
        if (startsWith(probe, 0x47, 0x49, 0x46, 0x38, 0x37, 0x61)
                || startsWith(probe, 0x47, 0x49, 0x46, 0x38, 0x39, 0x61)) {
            return new MediaDescriptor(KIND_IMAGE, "image/gif");
        }
        // RIFF containers: WEBP / WAV
        if (probe.length >= 12 && startsWith(probe, 0x52, 0x49, 0x46, 0x46)) {
            if (matchesAt(probe, 8, 0x57, 0x45, 0x42, 0x50)) {
                return new MediaDescriptor(KIND_IMAGE, "image/webp");
            }
            if (matchesAt(probe, 8, 0x57, 0x41, 0x56, 0x45)) {
                return new MediaDescriptor(KIND_AUDIO, "audio/wav");
            }
        }
        // PDF: %PDF-
        if (startsWith(probe, 0x25, 0x50, 0x44, 0x46, 0x2D)) {
            return new MediaDescriptor(KIND_DOCUMENT, "application/pdf");
        }
        // FLAC: fLaC
        if (startsWith(probe, 0x66, 0x4C, 0x61, 0x43)) {
            return new MediaDescriptor(KIND_AUDIO, "audio/flac");
        }
        // OGG: OggS
        if (startsWith(probe, 0x4F, 0x67, 0x67, 0x53)) {
            return new MediaDescriptor(KIND_AUDIO, "audio/ogg");
        }
        // MP3: ID3 tag or MPEG frame sync
        if (startsWith(probe, 0x49, 0x44, 0x33)
                || startsWith(probe, 0xFF, 0xFB)
                || startsWith(probe, 0xFF, 0xF3)
                || startsWith(probe, 0xFF, 0xF2)) {
            return new MediaDescriptor(KIND_AUDIO, "audio/mpeg");
        }
        // ISO Base Media (MP4 / MOV / M4A): ....ftyp
        if (probe.length >= 12 && matchesAt(probe, 4, 0x66, 0x74, 0x79, 0x70)) {
            if (matchesAt(probe, 8, 0x4D, 0x34, 0x41, 0x20)) {
                return new MediaDescriptor(KIND_AUDIO, "audio/mp4");
            }
            if (matchesAt(probe, 8, 0x71, 0x74, 0x20, 0x20)) {
                return new MediaDescriptor(KIND_VIDEO, "video/quicktime");
            }
            return new MediaDescriptor(KIND_VIDEO, "video/mp4");
        }
        // EBML (MKV / WebM): 1A 45 DF A3
        if (startsWith(probe, 0x1A, 0x45, 0xDF, 0xA3)) {
            return new MediaDescriptor(KIND_VIDEO, "video/x-matroska");
        }
        // ZIP / JAR / OOXML archive: 50 4B 03 04
        if (startsWith(probe, 0x50, 0x4B, 0x03, 0x04)) {
            return new MediaDescriptor(KIND_BINARY, "application/zip");
        }
        // GZIP: 1F 8B
        if (startsWith(probe, 0x1F, 0x8B)) {
            return new MediaDescriptor(KIND_BINARY, "application/gzip");
        }
        return null;
    }

    private static boolean containsNulByte(byte[] probe) {
        for (int i = 0; i < probe.length; i++) {
            if (probe[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeBinaryControlData(byte[] probe) {
        int suspicious = 0;
        for (int i = 0; i < probe.length; i++) {
            int b = probe[i] & 0xFF;
            if (b < 0x08 || (b >= 0x0E && b <= 0x1F) || b == 0x7F) {
                suspicious++;
            }
        }
        return suspicious > 0 && (suspicious * 10 > probe.length);
    }

    private static boolean startsWith(byte[] data, int... signature) {
        return matchesAt(data, 0, signature);
    }

    private static boolean matchesAt(byte[] data, int offset, int... signature) {
        if (data == null || signature == null || offset < 0 || data.length < offset + signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((data[offset + i] & 0xFF) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readProbeBytes(Path file, int maxBytes) throws IOException {
        byte[] buffer = new byte[maxBytes];
        try (InputStream in = Files.newInputStream(file)) {
            int total = 0;
            while (total < maxBytes) {
                int read = in.read(buffer, total, maxBytes - total);
                if (read == -1) {
                    break;
                }
                total += read;
            }
            if (total == maxBytes) {
                return buffer;
            }
            byte[] trimmed = new byte[total];
            System.arraycopy(buffer, 0, trimmed, 0, total);
            return trimmed;
        }
    }

    private static List<String> readUtf8LinesStrict(Path file) throws IOException {
        byte[] allBytes = Files.readAllBytes(file);
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        decoder.decode(ByteBuffer.wrap(allBytes));

        List<String> lines = new ArrayList<String>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(allBytes), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static String extractExtension(Path file) {
        Path fileName = file == null ? null : file.getFileName();
        if (fileName == null) {
            return null;
        }
        String name = fileName.toString();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static Map<String, MediaDescriptor> buildExtensionMediaMap() {
        Map<String, MediaDescriptor> map = new HashMap<String, MediaDescriptor>();
        // Images
        map.put("png", new MediaDescriptor(KIND_IMAGE, "image/png"));
        map.put("jpg", new MediaDescriptor(KIND_IMAGE, "image/jpeg"));
        map.put("jpeg", new MediaDescriptor(KIND_IMAGE, "image/jpeg"));
        map.put("webp", new MediaDescriptor(KIND_IMAGE, "image/webp"));
        map.put("gif", new MediaDescriptor(KIND_IMAGE, "image/gif"));
        map.put("bmp", new MediaDescriptor(KIND_IMAGE, "image/bmp"));
        // Documents
        map.put("pdf", new MediaDescriptor(KIND_DOCUMENT, "application/pdf"));
        map.put("docx", new MediaDescriptor(KIND_DOCUMENT, "application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
        map.put("xlsx", new MediaDescriptor(KIND_DOCUMENT, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        map.put("pptx", new MediaDescriptor(KIND_DOCUMENT, "application/vnd.openxmlformats-officedocument.presentationml.presentation"));
        // Audio
        map.put("mp3", new MediaDescriptor(KIND_AUDIO, "audio/mpeg"));
        map.put("wav", new MediaDescriptor(KIND_AUDIO, "audio/wav"));
        map.put("m4a", new MediaDescriptor(KIND_AUDIO, "audio/mp4"));
        map.put("ogg", new MediaDescriptor(KIND_AUDIO, "audio/ogg"));
        map.put("flac", new MediaDescriptor(KIND_AUDIO, "audio/flac"));
        // Video
        map.put("mp4", new MediaDescriptor(KIND_VIDEO, "video/mp4"));
        map.put("webm", new MediaDescriptor(KIND_VIDEO, "video/webm"));
        map.put("mov", new MediaDescriptor(KIND_VIDEO, "video/quicktime"));
        map.put("mkv", new MediaDescriptor(KIND_VIDEO, "video/x-matroska"));
        // Common generic binaries
        map.put("zip", new MediaDescriptor(KIND_BINARY, "application/zip"));
        map.put("jar", new MediaDescriptor(KIND_BINARY, "application/java-archive"));
        map.put("class", new MediaDescriptor(KIND_BINARY, "application/java-vm"));
        map.put("exe", new MediaDescriptor(KIND_BINARY, "application/vnd.microsoft.portable-executable"));
        map.put("dll", new MediaDescriptor(KIND_BINARY, "application/octet-stream"));
        map.put("so", new MediaDescriptor(KIND_BINARY, "application/octet-stream"));
        map.put("dylib", new MediaDescriptor(KIND_BINARY, "application/octet-stream"));
        map.put("gz", new MediaDescriptor(KIND_BINARY, "application/gzip"));
        map.put("tar", new MediaDescriptor(KIND_BINARY, "application/x-tar"));
        map.put("7z", new MediaDescriptor(KIND_BINARY, "application/x-7z-compressed"));
        map.put("wasm", new MediaDescriptor(KIND_BINARY, "application/wasm"));
        map.put("ico", new MediaDescriptor(KIND_IMAGE, "image/x-icon"));
        map.put("bin", new MediaDescriptor(KIND_BINARY, "application/octet-stream"));
        return Collections.unmodifiableMap(map);
    }

    private long safeSize(Path path) {
        if (Files.isDirectory(path)) {
            return 0L;
        }
        try {
            return Files.size(path);
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private String toRelativePath(Path path) {
        Path root = workspaceContext.getRoot();
        if (path == null) {
            return "";
        }
        if (!path.startsWith(root)) {
            return path.toString().replace('\\', '/');
        }
        if (path.equals(root)) {
            return ".";
        }
        return root.relativize(path).toString().replace('\\', '/');
    }

    private static final class MediaDescriptor {
        private final String kind;
        private final String mimeType;

        private MediaDescriptor(String kind, String mimeType) {
            this.kind = kind;
            this.mimeType = mimeType;
        }
    }
}
