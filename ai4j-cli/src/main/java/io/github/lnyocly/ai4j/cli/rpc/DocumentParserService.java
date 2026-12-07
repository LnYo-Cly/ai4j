package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.document.mineru.MinerUConfig;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;

/**
 * Unified attachment upload, two-tier document parsing (Tier-1 MinerU cloud v4 / cloud v1 lite /
 * self-hosted / custom HTTP + engine-isolated SHA-256 disk cache, Tier-2 built-in Office/PDF
 * fallback), and media-type classification for {@code read} bridging.
 */
public final class DocumentParserService {

    public static final long MAX_UPLOAD_BYTES = 20L * 1024L * 1024L;
    private static final int MAX_MARKDOWN_CHARS = 120_000;

    private static final Set<String> IMAGE_EXTS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("png", "jpg", "jpeg", "webp", "gif", "bmp")));
    private static final Set<String> DOCUMENT_EXTS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx")));
    private static final Set<String> AUDIO_EXTS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("mp3", "wav", "ogg", "m4a", "flac", "aac", "opus")));
    private static final Set<String> VIDEO_EXTS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("mp4", "mov", "webm", "mkv", "avi", "m4v")));

    private static final Pattern PDF_PAGE_PATTERN = Pattern.compile("/Type\\s*/Page\\b");
    private static final Pattern PDF_BT_ET_PATTERN = Pattern.compile("(?s)BT\\b(.*?)\\bET");
    private static final Pattern PDF_LITERAL_STRING_PATTERN = Pattern.compile("\\((?:\\\\.|[^\\\\()])*\\)");

    private final Path workspacePath;
    private final DocumentParserMinerUClient mineruClient = new DocumentParserMinerUClient();
    private volatile DocumentParserMinerUClient.Config mineruConfig = DocumentParserMinerUClient.Config.disabled();

    public DocumentParserService(Path workspacePath) {
        this.workspacePath = workspacePath.toAbsolutePath().normalize();
    }

    public void configure(boolean mineruEnabled, String mineruEndpoint, String mineruApiKey) {
        this.mineruConfig = DocumentParserMinerUClient.Config.legacy(mineruEnabled, mineruEndpoint, mineruApiKey);
    }

    public void configure(DocumentParserMinerUClient.Config config) {
        this.mineruConfig = config == null ? DocumentParserMinerUClient.Config.disabled() : config;
    }

    void configureFromSettings(RuntimeSettingsStore settingsStore, Map<String, String> env) {
        if (settingsStore == null) {
            this.mineruConfig = DocumentParserMinerUClient.Config.disabled();
            return;
        }
        this.mineruConfig = new DocumentParserMinerUClient.Config(
                settingsStore.getBoolean("docParser", "mineruEnabled", false),
                settingsStore.getString("docParser", "mineruMode", DocumentParserMinerUClient.MODE_AUTO),
                settingsStore.getString("docParser", "mineruBaseUrl", MinerUConfig.DEFAULT_BASE_URL),
                settingsStore.getString("docParser", "mineruLiteBaseUrl", MinerUConfig.DEFAULT_LITE_BASE_URL),
                settingsStore.getString("docParser", "mineruEndpoint", null),
                settingsStore.getString("docParser", "mineruApiKey", null),
                env
        );
    }

    public DocumentParserMinerUClient.EffectiveStatus getEffectiveMinerUStatus() {
        return DocumentParserMinerUClient.resolveEffectiveStatus(this.mineruConfig);
    }

    public static boolean isImageExtension(String ext) {
        return ext != null && IMAGE_EXTS.contains(ext.toLowerCase(Locale.ROOT));
    }

    public static boolean isDocumentExtension(String ext) {
        return ext != null && DOCUMENT_EXTS.contains(ext.toLowerCase(Locale.ROOT));
    }

    public static boolean isAudioExtension(String ext) {
        return ext != null && AUDIO_EXTS.contains(ext.toLowerCase(Locale.ROOT));
    }

    public static boolean isVideoExtension(String ext) {
        return ext != null && VIDEO_EXTS.contains(ext.toLowerCase(Locale.ROOT));
    }

    Map<String, Object> uploadAttachment(String rawName, String rawMimeType, String rawContentBase64) throws IOException {
        String contentBase64 = trimToNull(rawContentBase64);
        if (contentBase64 == null) {
            throw new IllegalArgumentException("contentBase64 is required");
        }
        String inferredMime = trimToNull(rawMimeType);
        if (contentBase64.startsWith("data:") && contentBase64.contains(";base64,")) {
            int semi = contentBase64.indexOf(";base64,");
            if (inferredMime == null && semi > 5) {
                inferredMime = contentBase64.substring(5, semi).trim();
            }
            contentBase64 = contentBase64.substring(semi + ";base64,".length());
        }
        // Quick upper-bound check before decoding to avoid OOM on oversized payloads
        long estDecoded = (contentBase64.length() * 3L) / 4L;
        if (estDecoded > MAX_UPLOAD_BYTES + 1024L) {
            throw new IllegalArgumentException("Uploaded file exceeds 20 MiB limit");
        }
        byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(contentBase64);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid base64 content: " + ex.getMessage());
        }
        if (decoded.length == 0) {
            throw new IllegalArgumentException("Uploaded file content is empty");
        }
        if (decoded.length > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("Uploaded file exceeds 20 MiB limit (" + decoded.length + " bytes)");
        }

        String safeName = sanitizeFileName(rawName);
        if (inferredMime == null) {
            inferredMime = detectMimeType(safeName);
        }
        Path attachDir = workspacePath.resolve(".ai4j").resolve("attachments").normalize();
        Files.createDirectories(attachDir);
        String storedName = System.currentTimeMillis() + "-" + safeName;
        Path target = attachDir.resolve(storedName).normalize();
        if (!target.startsWith(attachDir)) {
            throw new IllegalArgumentException("Invalid upload file name");
        }
        Files.write(target, decoded);

        String relPath = workspacePath.relativize(target).toString().replace('\\', '/');
        String encodedPath = URLEncoder.encode(relPath, "UTF-8").replace("+", "%20");

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", relPath);
        out.put("name", safeName);
        out.put("mimeType", inferredMime);
        out.put("sizeBytes", Long.valueOf(decoded.length));
        out.put("url", "/files/raw?path=" + encodedPath);
        return out;
    }

    public Map<String, Object> parseDocument(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Document file not found: " + file);
        }
        Path normalized = file.toAbsolutePath().normalize();
        Path nameObj = normalized.getFileName();
        String fileName = nameObj == null ? "document" : nameObj.toString();
        String ext = TuiHostTools.extractFileExtension(fileName);
        byte[] bytes = Files.readAllBytes(normalized);
        String sha256 = sha256Hex(bytes);

        String displayPath = normalized.startsWith(workspacePath)
                ? workspacePath.relativize(normalized).toString().replace('\\', '/')
                : normalized.toString();

        Path cacheDir = workspacePath.resolve(".ai4j").resolve("cache").resolve("parsed");
        DocumentParserMinerUClient.Config activeConfig = this.mineruConfig;
        DocumentParserMinerUClient.EffectiveStatus status = DocumentParserMinerUClient.resolveEffectiveStatus(activeConfig);

        // Tier-1: MinerU (engine-isolated cache prevents builtin fallback from masking MinerU)
        if (status.isEnabled() && status.isValid()) {
            Path mineruCache = cacheDir.resolve(sha256 + "-" + status.getCacheKey() + ".md");
            String cachedMinerU = readCacheQuietly(mineruCache);
            if (cachedMinerU != null) {
                return buildParseResult(displayPath, fileName, ext, bytes.length, sha256,
                        "cache", status.getEffectiveMode(), true, cachedMinerU);
            }
            DocumentParserMinerUClient.ParseOutcome outcome = mineruClient.parse(
                    activeConfig, normalized, fileName, detectMimeType(fileName), bytes, null);
            if (outcome != null && trimToNull(outcome.getMarkdown()) != null) {
                String clipped = clipMarkdown(outcome.getMarkdown());
                writeCacheQuietly(cacheDir, mineruCache, clipped);
                return buildParseResult(displayPath, fileName, ext, bytes.length, sha256,
                        "mineru", outcome.getEngineMode(), false, clipped);
            }
            // MinerU failed: fall back to builtin and cache ONLY under builtin so next call retries MinerU
            Path builtinCache = cacheDir.resolve(sha256 + "-builtin.md");
            String fallbackMd = parseWithBuiltinFallback(normalized, fileName, ext, bytes);
            String clipped = clipMarkdown(fallbackMd);
            writeCacheQuietly(cacheDir, builtinCache, clipped);
            return buildParseResult(displayPath, fileName, ext, bytes.length, sha256,
                    "builtin", "builtin", false, clipped);
        }

        // Tier-2: Built-in fallback with its own isolated cache key
        Path builtinCache = cacheDir.resolve(sha256 + "-builtin.md");
        String cachedBuiltin = readCacheQuietly(builtinCache);
        if (cachedBuiltin != null) {
            return buildParseResult(displayPath, fileName, ext, bytes.length, sha256,
                    "cache", "builtin", true, cachedBuiltin);
        }
        String fallbackMd = parseWithBuiltinFallback(normalized, fileName, ext, bytes);
        String clipped = clipMarkdown(fallbackMd);
        writeCacheQuietly(cacheDir, builtinCache, clipped);
        return buildParseResult(displayPath, fileName, ext, bytes.length, sha256,
                "builtin", "builtin", false, clipped);
    }

    /**
     * Parses a document into a {@link LoadedDocument}, preserving MinerU structured
     * {@code layoutBlocks} (page + bbox) and extracted {@code assets} when running in
     * {@code cloud-v4} or {@code self-hosted} mode.
     */
    public LoadedDocument parseDocumentAsLoaded(Path file, IngestionSource source) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Document file not found: " + file);
        }
        Path normalized = file.toAbsolutePath().normalize();
        Path nameObj = normalized.getFileName();
        String diskFileName = nameObj == null ? "document" : nameObj.toString();
        String fileName = (source != null && trimToNull(source.getName()) != null)
                ? source.getName().trim()
                : diskFileName;
        String ext = TuiHostTools.extractFileExtension(fileName);
        String parseFileName = fileName;
        if (ext.isEmpty()) {
            ext = TuiHostTools.extractFileExtension(diskFileName);
            parseFileName = diskFileName;
        }
        String mimeType = detectMimeType(parseFileName);
        byte[] bytes = Files.readAllBytes(normalized);
        String sha256 = sha256Hex(bytes);
        Path cacheDir = workspacePath.resolve(".ai4j").resolve("cache").resolve("parsed");

        DocumentParserMinerUClient.Config activeConfig = this.mineruConfig;
        DocumentParserMinerUClient.EffectiveStatus status = DocumentParserMinerUClient.resolveEffectiveStatus(activeConfig);
        if (status.isEnabled() && status.isValid() && status.supportsStructuredLayout()) {
            DocumentParserMinerUClient.ParseOutcome outcome = mineruClient.parse(
                    activeConfig, normalized, parseFileName, mimeType, bytes, source);
            if (outcome != null && outcome.getLoadedDocument() != null
                    && trimToNull(outcome.getLoadedDocument().getContent()) != null) {
                LoadedDocument loaded = outcome.getLoadedDocument();
                String fullContent = loaded.getContent();
                writeCacheQuietly(cacheDir, cacheDir.resolve(sha256 + "-" + status.getCacheKey() + ".md"),
                        clipMarkdown(fullContent));
                Map<String, Object> meta = new LinkedHashMap<String, Object>();
                if (source != null && source.getMetadata() != null) {
                    meta.putAll(source.getMetadata());
                }
                if (loaded.getMetadata() != null) {
                    meta.putAll(loaded.getMetadata());
                }
                meta.put("parser", "mineru");
                meta.put("parserEngine", outcome.getEngineMode());
                meta.put("sha256", sha256);
                meta.put("sizeBytes", Long.valueOf(bytes.length));
                meta.put("charLength", Integer.valueOf(fullContent.length()));
                meta.put("extension", ext);
                meta.put("mimeType", mimeType);
                return loaded.toBuilder()
                        .content(fullContent)
                        .sourceName(fileName)
                        .sourcePath(source != null && trimToNull(source.getPath()) != null
                                ? source.getPath().trim() : normalized.toString())
                        .sourceUri(source == null ? null : source.getUri())
                        .mimeType(mimeType)
                        .metadata(meta)
                        .build();
            }
            // Structured MinerU was already attempted and failed: fall back directly to builtin
            // without re-entering parseDocument() (avoids duplicate remote upload/poll attempt).
            String fallbackMd = clipMarkdown(parseWithBuiltinFallback(normalized, parseFileName, ext, bytes));
            writeCacheQuietly(cacheDir, cacheDir.resolve(sha256 + "-builtin.md"), fallbackMd);
            return buildPlainLoadedDocument(source, normalized, fileName, ext, mimeType, bytes.length,
                    sha256, "builtin", "builtin", fallbackMd);
        }

        Map<String, Object> parsed = parseDocument(normalized);
        String markdown = parsed.get("markdown") instanceof String
                ? (String) parsed.get("markdown")
                : (parsed.get("content") instanceof String ? (String) parsed.get("content") : "");
        String parser = parsed.get("parser") == null ? null : String.valueOf(parsed.get("parser"));
        String parserEngine = parsed.get("parserEngine") == null ? null : String.valueOf(parsed.get("parserEngine"));
        return buildPlainLoadedDocument(source, normalized, fileName, ext, mimeType, bytes.length,
                sha256, parser, parserEngine, markdown);
    }

    private static LoadedDocument buildPlainLoadedDocument(IngestionSource source,
                                                           Path normalized,
                                                           String fileName,
                                                           String ext,
                                                           String mimeType,
                                                           long sizeBytes,
                                                           String sha256,
                                                           String parser,
                                                           String parserEngine,
                                                           String markdown) {
        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        if (source != null && source.getMetadata() != null) {
            meta.putAll(source.getMetadata());
        }
        if (parser != null) {
            meta.put("parser", parser);
        }
        if (parserEngine != null) {
            meta.put("parserEngine", parserEngine);
        }
        meta.put("sha256", sha256);
        meta.put("sizeBytes", Long.valueOf(sizeBytes));
        meta.put("charLength", Integer.valueOf(markdown.length()));
        meta.put("extension", ext);
        meta.put("mimeType", mimeType);
        return LoadedDocument.builder()
                .content(markdown)
                .sourceName(fileName)
                .sourcePath(source != null && trimToNull(source.getPath()) != null
                        ? source.getPath().trim() : normalized.toString())
                .sourceUri(source == null ? null : source.getUri())
                .mimeType(mimeType)
                .metadata(meta)
                .build();
    }

    Map<String, Object> buildMediaMetadataResponse(Path file,
                                                   String displayPath,
                                                   List<String> activeModelInputModalities) throws IOException {
        Path normalized = file.toAbsolutePath().normalize();
        Path nameObj = normalized.getFileName();
        String fileName = nameObj == null ? "media" : nameObj.toString();
        String ext = TuiHostTools.extractFileExtension(fileName);
        String kind = isAudioExtension(ext) ? "audio" : "video";
        long size = Files.size(normalized);
        String mimeType = detectMimeType(fileName);

        boolean supported = false;
        if (activeModelInputModalities != null) {
            for (String m : activeModelInputModalities) {
                if (m != null && kind.equalsIgnoreCase(m.trim())) {
                    supported = true;
                    break;
                }
            }
        }
        String hint = supported
                ? ("This is a binary " + kind + " file (" + mimeType + "). The active model supports "
                        + kind + " input; attach it directly as a multimodal input or inspect via media tools rather than reading raw bytes.")
                : ("This is a binary " + kind + " file (" + mimeType + "). The active model does not declare native "
                        + kind + " input modality; transcribe or inspect metadata using an external tool (e.g. ffmpeg/whisper) rather than reading raw bytes.");

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("kind", kind);
        out.put("path", displayPath == null ? fileName : displayPath);
        out.put("name", fileName);
        out.put("extension", ext);
        out.put("mimeType", mimeType);
        out.put("sizeBytes", Long.valueOf(size));
        out.put("modelSupportsModality", Boolean.valueOf(supported));
        out.put("activeModelModalities", activeModelInputModalities == null
                ? Collections.singletonList("text")
                : activeModelInputModalities);
        out.put("hint", hint);
        return out;
    }

    private String parseWithBuiltinFallback(Path file, String fileName, String ext, byte[] bytes) throws IOException {
        if ("docx".equals(ext)) {
            return formatDocxToMarkdown(fileName, OfficeDocumentPreviewer.extractDocxBlocks(file));
        }
        if ("pptx".equals(ext)) {
            return formatPptxToMarkdown(fileName, OfficeDocumentPreviewer.extractPptxSlides(file));
        }
        if ("xlsx".equals(ext)) {
            return formatXlsxToMarkdown(fileName, OfficeDocumentPreviewer.extractXlsxSheets(file));
        }
        if ("pdf".equals(ext)) {
            return extractPdfFallbackMarkdown(fileName, bytes);
        }
        Map<String, Object> preview = OfficeDocumentPreviewer.preview(file, fileName);
        Object content = preview.get("content");
        if (content instanceof String && !((String) content).trim().isEmpty()) {
            return (String) content;
        }
        return "# " + fileName + "\n\n- Extension: `" + ext + "`\n- Size: " + bytes.length + " bytes\n";
    }

    private static String formatDocxToMarkdown(String fileName, List<Map<String, Object>> blocks) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(fileName).append("\n\n");
        if (blocks == null || blocks.isEmpty()) {
            sb.append("(No extractable text blocks found in DOCX.)\n");
            return sb.toString();
        }
        for (Map<String, Object> blk : blocks) {
            String type = String.valueOf(blk.get("type"));
            if ("heading".equals(type)) {
                sb.append("## ").append(blk.get("text")).append("\n\n");
            } else if ("paragraph".equals(type)) {
                sb.append(blk.get("text")).append("\n\n");
            } else if ("table".equals(type) && blk.get("rows") instanceof List) {
                @SuppressWarnings("unchecked")
                List<List<String>> rows = (List<List<String>>) blk.get("rows");
                appendMarkdownTable(sb, rows);
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    private static String formatPptxToMarkdown(String fileName, List<Map<String, Object>> slides) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(fileName).append("\n\n");
        if (slides == null || slides.isEmpty()) {
            sb.append("(No extractable slides found in PPTX.)\n");
            return sb.toString();
        }
        for (Map<String, Object> slide : slides) {
            sb.append("## Slide ").append(slide.get("index")).append(": ").append(slide.get("title")).append("\n");
            Object bulletsObj = slide.get("bullets");
            if (bulletsObj instanceof List) {
                for (Object b : (List<?>) bulletsObj) {
                    if (b != null && !String.valueOf(b).trim().isEmpty()) {
                        sb.append("- ").append(b).append("\n");
                    }
                }
            }
            Object notes = slide.get("notes");
            if (notes != null && !String.valueOf(notes).trim().isEmpty()) {
                sb.append("\n> Notes: ").append(notes).append("\n");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    private static String formatXlsxToMarkdown(String fileName, List<Map<String, Object>> sheets) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(fileName).append("\n\n");
        if (sheets == null || sheets.isEmpty()) {
            sb.append("(No extractable worksheets found in XLSX.)\n");
            return sb.toString();
        }
        for (Map<String, Object> sheet : sheets) {
            sb.append("## ").append(sheet.get("name")).append("\n\n");
            if (sheet.get("rows") instanceof List) {
                @SuppressWarnings("unchecked")
                List<List<String>> rows = (List<List<String>>) sheet.get("rows");
                appendMarkdownTable(sb, rows);
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    private static void appendMarkdownTable(StringBuilder sb, List<List<String>> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        int cols = 0;
        for (List<String> r : rows) {
            if (r != null && r.size() > cols) {
                cols = r.size();
            }
        }
        if (cols == 0) {
            return;
        }
        for (int rIdx = 0; rIdx < rows.size(); rIdx++) {
            List<String> row = rows.get(rIdx);
            sb.append("|");
            for (int c = 0; c < cols; c++) {
                String cell = (row != null && c < row.size() && row.get(c) != null)
                        ? row.get(c).replace("|", "\\|").replace("\n", " ")
                        : "";
                sb.append(" ").append(cell).append(" |");
            }
            sb.append("\n");
            if (rIdx == 0) {
                sb.append("|");
                for (int c = 0; c < cols; c++) {
                    sb.append(" --- |");
                }
                sb.append("\n");
            }
        }
    }

    /**
     * Zero-dependency pure Java 8 fallback PDF text extractor supporting uncompressed content
     * streams and FlateDecode streams, plus page-count &amp; size metadata.
     */
    static String extractPdfFallbackMarkdown(String fileName, byte[] bytes) {
        String latin = new String(bytes, StandardCharsets.ISO_8859_1);
        int pageCount = 0;
        Matcher pm = PDF_PAGE_PATTERN.matcher(latin);
        while (pm.find()) {
            pageCount++;
        }

        StringBuilder extracted = new StringBuilder();
        extractPdfTextBlocks(latin, extracted);

        // Also attempt inflating FlateDecode streams
        int searchFrom = 0;
        while (searchFrom < bytes.length && extracted.length() < MAX_MARKDOWN_CHARS) {
            int streamPos = indexOfAscii(bytes, "stream", searchFrom);
            if (streamPos < 0) {
                break;
            }
            int dataStart = streamPos + 6;
            if (dataStart < bytes.length && bytes[dataStart] == '\r') {
                dataStart++;
            }
            if (dataStart < bytes.length && bytes[dataStart] == '\n') {
                dataStart++;
            }
            int endStreamPos = indexOfAscii(bytes, "endstream", dataStart);
            if (endStreamPos < 0) {
                break;
            }
            int len = endStreamPos - dataStart;
            if (len > 2 && len < 4 * 1024 * 1024) {
                byte[] inflated = tryInflate(bytes, dataStart, len);
                if (inflated != null && inflated.length > 0) {
                    extractPdfTextBlocks(new String(inflated, StandardCharsets.ISO_8859_1), extracted);
                }
            }
            searchFrom = endStreamPos + 9;
        }

        StringBuilder md = new StringBuilder();
        md.append("# ").append(fileName).append("\n\n");
        md.append("- Format: PDF\n");
        if (pageCount > 0) {
            md.append("- Estimated Pages: ").append(pageCount).append("\n");
        }
        md.append("- Size: ").append(bytes.length).append(" bytes\n\n");
        String body = extracted.toString().trim();
        if (!body.isEmpty()) {
            md.append("## Extracted Text\n\n").append(body).append("\n");
        } else {
            md.append("> No embedded text layer could be extracted with the built-in fallback parser ")
                    .append("(this PDF may be scanned/image-based or use CID/custom font encodings). ")
                    .append("Enable MinerU in Settings (`docParser.mineruEnabled`) for full OCR & layout parsing.\n");
        }
        return md.toString();
    }

    private static void extractPdfTextBlocks(String streamText, StringBuilder out) {
        if (streamText == null || streamText.isEmpty()) {
            return;
        }
        Matcher bt = PDF_BT_ET_PATTERN.matcher(streamText);
        while (bt.find() && out.length() < MAX_MARKDOWN_CHARS) {
            String block = bt.group(1);
            Matcher lit = PDF_LITERAL_STRING_PATTERN.matcher(block);
            StringBuilder line = new StringBuilder();
            while (lit.find()) {
                String token = unescapePdfString(lit.group());
                if (!token.isEmpty()) {
                    line.append(token);
                }
            }
            String cleaned = line.toString().trim();
            if (!cleaned.isEmpty()) {
                out.append(cleaned).append("\n");
            }
        }
    }

    private static String unescapePdfString(String raw) {
        if (raw == null || raw.length() < 2) {
            return "";
        }
        String inner = raw.substring(1, raw.length() - 1);
        StringBuilder sb = new StringBuilder(inner.length());
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '\\' && i + 1 < inner.length()) {
                char next = inner.charAt(++i);
                if (next == 'n') sb.append('\n');
                else if (next == 'r') sb.append('\r');
                else if (next == 't') sb.append('\t');
                else if (next == '(' || next == ')' || next == '\\') sb.append(next);
                else if (next >= '0' && next <= '7') {
                    int oct = next - '0';
                    if (i + 1 < inner.length() && inner.charAt(i + 1) >= '0' && inner.charAt(i + 1) <= '7') {
                        oct = oct * 8 + (inner.charAt(++i) - '0');
                        if (i + 1 < inner.length() && inner.charAt(i + 1) >= '0' && inner.charAt(i + 1) <= '7') {
                            oct = oct * 8 + (inner.charAt(++i) - '0');
                        }
                    }
                    if (oct >= 32 && oct <= 126) {
                        sb.append((char) oct);
                    }
                }
            } else if (c >= 32 || c == '\t' || c == '\n') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static byte[] tryInflate(byte[] src, int offset, int length) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(src, offset, length);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            while (!inflater.finished() && total < 2 * 1024 * 1024) {
                int count = inflater.inflate(buf);
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        break;
                    }
                    break;
                }
                baos.write(buf, 0, count);
                total += count;
            }
            return total > 0 ? baos.toByteArray() : null;
        } catch (Exception ignored) {
            return null;
        } finally {
            inflater.end();
        }
    }

    private static int indexOfAscii(byte[] data, String needle, int from) {
        byte[] target = needle.getBytes(StandardCharsets.ISO_8859_1);
        int limit = data.length - target.length;
        for (int i = Math.max(0, from); i <= limit; i++) {
            boolean match = true;
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    private static Map<String, Object> buildParseResult(String path,
                                                        String name,
                                                        String ext,
                                                        long sizeBytes,
                                                        String sha256,
                                                        String parser,
                                                        String parserEngine,
                                                        boolean cached,
                                                        String markdown) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", Boolean.TRUE);
        out.put("kind", "document");
        out.put("path", path);
        out.put("name", name);
        out.put("extension", ext);
        out.put("sizeBytes", Long.valueOf(sizeBytes));
        out.put("sha256", sha256);
        out.put("parser", parser);
        out.put("parserEngine", parserEngine);
        out.put("cached", Boolean.valueOf(cached));
        out.put("content", markdown);
        out.put("markdown", markdown);
        return out;
    }

    private static String readCacheQuietly(Path cacheFile) {
        if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
            return null;
        }
        try {
            String cachedMd = new String(Files.readAllBytes(cacheFile), StandardCharsets.UTF_8);
            return cachedMd.trim().isEmpty() ? null : cachedMd;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static void writeCacheQuietly(Path cacheDir, Path cacheFile, String markdown) {
        try {
            Files.createDirectories(cacheDir);
            Files.write(cacheFile, markdown.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static String clipMarkdown(String md) {
        if (md == null) {
            return "";
        }
        if (md.length() <= MAX_MARKDOWN_CHARS) {
            return md;
        }
        return md.substring(0, MAX_MARKDOWN_CHARS) + "\n\n... [truncated at " + MAX_MARKDOWN_CHARS + " chars]";
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes == null ? new byte[0] : bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xff;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String sanitizeFileName(String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        String safe = name.replaceAll("[^a-zA-Z0-9._-]", "_");
        while (safe.startsWith(".")) {
            safe = safe.substring(1);
        }
        if (safe.isEmpty()) {
            safe = "upload.bin";
        }
        return safe;
    }

    public static String detectMimeType(String fileName) {
        String ext = TuiHostTools.extractFileExtension(fileName);
        if ("pdf".equals(ext)) return "application/pdf";
        if ("doc".equals(ext)) return "application/msword";
        if ("docx".equals(ext)) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if ("ppt".equals(ext)) return "application/vnd.ms-powerpoint";
        if ("pptx".equals(ext)) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if ("xls".equals(ext)) return "application/vnd.ms-excel";
        if ("xlsx".equals(ext)) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if ("png".equals(ext)) return "image/png";
        if ("jpg".equals(ext) || "jpeg".equals(ext)) return "image/jpeg";
        if ("webp".equals(ext)) return "image/webp";
        if ("gif".equals(ext)) return "image/gif";
        if ("bmp".equals(ext)) return "image/bmp";
        if ("mp3".equals(ext)) return "audio/mpeg";
        if ("wav".equals(ext)) return "audio/wav";
        if ("ogg".equals(ext)) return "audio/ogg";
        if ("m4a".equals(ext)) return "audio/mp4";
        if ("flac".equals(ext)) return "audio/flac";
        if ("aac".equals(ext)) return "audio/aac";
        if ("mp4".equals(ext) || "m4v".equals(ext)) return "video/mp4";
        if ("mov".equals(ext)) return "video/quicktime";
        if ("webm".equals(ext)) return "video/webm";
        if ("mkv".equals(ext)) return "video/x-matroska";
        if ("avi".equals(ext)) return "video/x-msvideo";
        if ("md".equals(ext) || "markdown".equals(ext)) return "text/markdown";
        if ("txt".equals(ext)) return "text/plain";
        if ("json".equals(ext)) return "application/json";
        if ("csv".equals(ext)) return "text/csv";
        return "application/octet-stream";
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
