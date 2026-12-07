package io.github.lnyocly.ai4j.rag.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.document.TikaUtil;
import io.github.lnyocly.ai4j.document.mineru.MinerUDocumentParser;
import io.github.lnyocly.ai4j.document.mineru.MinerUExtractResult;
import io.github.lnyocly.ai4j.document.mineru.MinerUService;
import io.github.lnyocly.ai4j.document.mineru.entity.MinerUTaskRequest;
import io.github.lnyocly.ai4j.document.mineru.entity.MinerUTaskStatus;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Loader that parses files or remote URLs through the MinerU cloud
 * document-parsing service, yielding Markdown content along with structured layout blocks
 * ({@code content_list.json} page/bbox anchors) and extracted binary {@link MediaAsset}s.
 *
 * <p>With a configured MinerU apiKey the v4 precise pipeline is used
 * (file upload or URL task, zip result unpacked to full.md + content_list.json + images);
 * without one it falls back to the token-free v1 lite API (IP rate-limited, ≤10MB/≤20 pages).</p>
 */
public class MinerUDocumentLoader implements DocumentLoader {

    private static final Set<String> SUPPORTED_EXTENSIONS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(
            "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx", "html", "htm",
            "png", "jpg", "jpeg", "jp2", "webp", "gif", "bmp"
    )));

    private final MinerUService service;
    private final MinerUDocumentParser parser;

    public MinerUDocumentLoader(MinerUService service) {
        this.service = service;
        this.parser = new MinerUDocumentParser(service);
    }

    public static boolean isSupportedExtension(String extension) {
        if (StringUtils.isBlank(extension)) {
            return false;
        }
        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        return SUPPORTED_EXTENSIONS.contains(normalized);
    }

    public static boolean isSupportedFileName(String fileName) {
        return isSupportedExtension(extractExtension(fileName));
    }

    @Override
    public boolean supports(IngestionSource source) {
        if (source == null) {
            return false;
        }
        if (source.getFile() != null) {
            String ext = extractExtension(source.getName());
            if (StringUtils.isBlank(ext)) {
                ext = extractExtension(source.getFile().getName());
            }
            return isSupportedExtension(ext);
        }
        if (isHttpUri(source.getUri())) {
            String ext = extractUriExtension(source.getUri());
            if (StringUtils.isBlank(ext)) {
                ext = extractExtension(source.getName());
            }
            return StringUtils.isBlank(ext) || isSupportedExtension(ext);
        }
        return false;
    }

    @Override
    public LoadedDocument load(IngestionSource source) throws Exception {
        File file = source.getFile();
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (source.getMetadata() != null) {
            metadata.putAll(source.getMetadata());
        }

        if (file != null) {
            String mimeType = TikaUtil.detectMimeType(file);
            metadata.put("mimeType", mimeType);
            metadata.put("parser", "mineru");
            if (service.hasApiKey()) {
                byte[] bytes = Files.readAllBytes(file.toPath());
                if (bytes.length == 0) {
                    throw new IOException("Document is empty: " + file.getName());
                }
                if (bytes.length > MinerUDocumentParser.MAX_PRECISE_BYTES) {
                    throw new IOException("Document size " + bytes.length + " bytes exceeds MinerU precise limit of "
                            + MinerUDocumentParser.MAX_PRECISE_BYTES + " bytes");
                }
                MinerUTaskStatus status = service.uploadAndWait(file.getName(), bytes);
                MinerUExtractResult result = service.downloadAndExtract(status.getFullZipUrl());
                metadata.put("mode", "precise");
                if (status.getTaskId() != null) {
                    metadata.put("taskId", status.getTaskId());
                }
                metadata.put("imageCount", result.getImages() == null ? 0 : result.getImages().size());
                LoadedDocument loaded = toLoadedDocument(source, result);
                Map<String, Object> merged = new LinkedHashMap<String, Object>(loaded.getMetadata());
                merged.putAll(metadata);
                return loaded.toBuilder()
                        .mimeType(mimeType)
                        .metadata(merged)
                        .build();
            }
            metadata.put("mode", "lite");
            try (InputStream in = new FileInputStream(file)) {
                return LoadedDocument.builder()
                        .content(parser.parse(in, file.getName()))
                        .sourceName(source.getName() == null ? file.getName() : source.getName())
                        .sourcePath(source.getPath() == null ? file.getAbsolutePath() : source.getPath())
                        .sourceUri(source.getUri() == null ? file.toURI().toString() : source.getUri())
                        .mimeType(mimeType)
                        .metadata(metadata)
                        .build();
            }
        }

        String uri = source.getUri();
        metadata.put("parser", "mineru");
        if (service.hasApiKey()) {
            MinerUTaskStatus status = service.submitTaskAndWait(
                    MinerUTaskRequest.builder().url(uri).build());
            MinerUExtractResult result = service.downloadAndExtract(status.getFullZipUrl());
            metadata.put("mode", "precise");
            if (status.getTaskId() != null) {
                metadata.put("taskId", status.getTaskId());
            }
            metadata.put("imageCount", result.getImages() == null ? 0 : result.getImages().size());
            LoadedDocument loaded = toLoadedDocument(source, result);
            Map<String, Object> merged = new LinkedHashMap<String, Object>(loaded.getMetadata());
            merged.putAll(metadata);
            return loaded.toBuilder()
                    .metadata(merged)
                    .build();
        }
        metadata.put("mode", "lite");
        return LoadedDocument.builder()
                .content(service.liteParseByUrl(uri))
                .sourceName(source.getName() == null ? uri : source.getName())
                .sourcePath(source.getPath())
                .sourceUri(uri)
                .metadata(metadata)
                .build();
    }

    /**
     * Converts a {@link MinerUExtractResult} (from cloud v4 zip, self-hosted HTTP response, or unit test fixture)
     * into a {@link LoadedDocument} populated with Markdown, normalized {@link LoadedLayoutBlock}s
     * (1-based page numbers + {@code [0, 1]} bounding boxes), and matched {@link MediaAsset}s.
     */
    public static LoadedDocument toLoadedDocument(IngestionSource source, MinerUExtractResult result) {
        if (result == null) {
            throw new IllegalArgumentException("result is required");
        }
        String markdown = result.getMarkdown();
        if (markdown == null) {
            String target = source == null ? "unknown" : firstNonBlank(source.getName(), source.getUri(), source.getPath());
            throw new IllegalStateException("MinerU result contains no markdown for: " + target);
        }

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (source != null && source.getMetadata() != null) {
            metadata.putAll(source.getMetadata());
        }
        metadata.put("parser", "mineru");
        metadata.put("imageCount", result.getImages() == null ? 0 : result.getImages().size());

        List<LoadedLayoutBlock> layoutBlocks = parseContentList(result.getContentListJson(), markdown);
        String documentIdHint = stringValue(metadata.get(RagMetadataKeys.DOCUMENT_ID));
        List<MediaAsset> assets = extractMediaAssets(result.getImages(), layoutBlocks, documentIdHint);

        File file = source == null ? null : source.getFile();
        String sourceName = firstNonBlank(
                source == null ? null : source.getName(),
                file == null ? null : file.getName(),
                source == null ? null : source.getUri()
        );
        String sourcePath = firstNonBlank(
                source == null ? null : source.getPath(),
                file == null ? null : file.getAbsolutePath()
        );
        String sourceUri = firstNonBlank(
                source == null ? null : source.getUri(),
                file == null ? null : file.toURI().toString()
        );
        String mimeType = stringValue(metadata.get("mimeType"));
        if (mimeType == null && file != null) {
            try {
                mimeType = TikaUtil.detectMimeType(file);
                if (mimeType != null) {
                    metadata.put("mimeType", mimeType);
                }
            } catch (IOException ignored) {
                // Keep mimeType null when local file cannot be inspected (e.g., synthetic test source).
            }
        }

        return LoadedDocument.builder()
                .content(markdown)
                .sourceName(sourceName)
                .sourcePath(sourcePath)
                .sourceUri(sourceUri)
                .mimeType(mimeType)
                .metadata(metadata)
                .layoutBlocks(layoutBlocks)
                .assets(assets)
                .build();
    }

    /**
     * Parses MinerU {@code content_list.json} into canonical {@link LoadedLayoutBlock}s,
     * converting 0-based {@code page_idx} to 1-based {@code pageNumber} and 0..1000 bboxes via
     * {@link RagBoundingBox#fromNormalized1000(int, double, double, double, double)}.
     */
    public static List<LoadedLayoutBlock> parseContentList(String contentListJson, String markdown) {
        if (StringUtils.isBlank(contentListJson)) {
            return Collections.emptyList();
        }
        JsonNode root;
        try {
            root = JsonCodec.readTree(contentListJson);
        } catch (RuntimeException ignored) {
            return Collections.emptyList();
        }
        if (root == null || !root.isArray()) {
            return Collections.emptyList();
        }
        List<JsonNode> items = new ArrayList<JsonNode>();
        collectItems(root, items);
        if (items.isEmpty()) {
            return Collections.emptyList();
        }

        List<LoadedLayoutBlock> blocks = new ArrayList<LoadedLayoutBlock>(items.size());
        int cursor = 0;
        for (JsonNode item : items) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String rawType = textOrNull(item.get("type"));
            String blockType = normalizeBlockType(rawType, item);
            int pageNumber = resolvePageNumber(item);
            RagBoundingBox bbox = parseBbox(item.get("bbox"), pageNumber);
            String imageRef = firstNonBlank(
                    textOrNull(item.get("img_path")),
                    textOrNull(item.get("image_path"))
            );
            String caption = firstNonBlank(
                    joinTextOrArray(item.get("img_caption")),
                    joinTextOrArray(item.get("image_caption")),
                    joinTextOrArray(item.get("table_caption")),
                    joinTextOrArray(item.get("caption"))
            );
            String text = firstNonBlank(
                    textOrNull(item.get("text")),
                    textOrNull(item.get("table_body")),
                    textOrNull(item.get("latex")),
                    caption
            );

            Integer charStart = null;
            Integer charEnd = null;
            if (markdown != null && !markdown.isEmpty()) {
                String needle = selectMatchNeedle(text, imageRef);
                if (needle != null) {
                    int found = markdown.indexOf(needle, cursor);
                    if (found < 0) {
                        found = markdown.indexOf(needle);
                    }
                    if (found >= 0) {
                        charStart = Integer.valueOf(found);
                        charEnd = Integer.valueOf(found + needle.length());
                        cursor = found + 1;
                    }
                }
            }

            blocks.add(LoadedLayoutBlock.builder()
                    .type(blockType)
                    .text(text)
                    .pageNumber(Integer.valueOf(pageNumber))
                    .bbox(bbox)
                    .imageRef(imageRef)
                    .caption(caption)
                    .charStart(charStart)
                    .charEnd(charEnd)
                    .build());
        }
        return blocks;
    }

    private static List<MediaAsset> extractMediaAssets(Map<String, byte[]> images,
                                                       List<LoadedLayoutBlock> layoutBlocks,
                                                       String documentIdHint) {
        if (images == null || images.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, LoadedLayoutBlock> exactRefMap = new LinkedHashMap<String, LoadedLayoutBlock>();
        Map<String, LoadedLayoutBlock> baseNameMap = new LinkedHashMap<String, LoadedLayoutBlock>();
        for (LoadedLayoutBlock block : layoutBlocks) {
            if (block == null || StringUtils.isBlank(block.getImageRef())) {
                continue;
            }
            String norm = normalizePath(block.getImageRef());
            exactRefMap.put(norm, block);
            String base = extractFileName(norm);
            if (!baseNameMap.containsKey(base)) {
                baseNameMap.put(base, block);
            }
        }

        List<MediaAsset> assets = new ArrayList<MediaAsset>(images.size());
        for (Map.Entry<String, byte[]> entry : images.entrySet()) {
            String path = entry.getKey();
            byte[] bytes = entry.getValue();
            if (StringUtils.isBlank(path) || bytes == null || bytes.length == 0) {
                continue;
            }
            String norm = normalizePath(path);
            String fileName = extractFileName(norm);
            LoadedLayoutBlock matched = exactRefMap.get(norm);
            if (matched == null) {
                matched = baseNameMap.get(fileName);
            }
            String kind = (matched != null && "table".equalsIgnoreCase(matched.getType())) ? "table_image" : "image";
            assets.add(MediaAsset.builder()
                    .documentId(documentIdHint)
                    .fileName(fileName)
                    .kind(kind)
                    .mimeType(guessImageMimeType(fileName))
                    .bytes(Arrays.copyOf(bytes, bytes.length))
                    .originalRef(path)
                    .caption(matched == null ? null : matched.getCaption())
                    .pageNumber(matched == null ? null : matched.getPageNumber())
                    .bbox(matched == null ? null : matched.getBbox())
                    .build());
        }
        return assets;
    }

    private static void collectItems(JsonNode arrayNode, List<JsonNode> out) {
        for (int i = 0; i < arrayNode.size(); i++) {
            JsonNode element = arrayNode.get(i);
            if (element == null || element.isNull()) {
                continue;
            }
            if (element.isArray()) {
                collectItems(element, out);
            } else if (element.isObject()) {
                out.add(element);
            }
        }
    }

    private static String normalizeBlockType(String rawType, JsonNode item) {
        if (StringUtils.isBlank(rawType)) {
            return "text";
        }
        String lower = rawType.trim().toLowerCase(Locale.ROOT);
        if ("text".equals(lower)) {
            JsonNode levelNode = item.get("text_level");
            if (levelNode != null && levelNode.isNumber() && levelNode.intValue() > 0) {
                return "title";
            }
        }
        return lower;
    }

    private static int resolvePageNumber(JsonNode item) {
        JsonNode pageIdx = item.get("page_idx");
        if (pageIdx != null && pageIdx.isNumber()) {
            return Math.max(1, pageIdx.intValue() + 1);
        }
        JsonNode pageNo = item.get("page_no");
        if (pageNo != null && pageNo.isNumber()) {
            return Math.max(1, pageNo.intValue());
        }
        JsonNode page = item.get("page");
        if (page != null && page.isNumber()) {
            return Math.max(1, page.intValue());
        }
        return 1;
    }

    private static RagBoundingBox parseBbox(JsonNode bboxNode, int pageNumber) {
        if (bboxNode == null || !bboxNode.isArray() || bboxNode.size() < 4) {
            return null;
        }
        double x1 = bboxNode.get(0).asDouble(0.0d);
        double y1 = bboxNode.get(1).asDouble(0.0d);
        double x2 = bboxNode.get(2).asDouble(0.0d);
        double y2 = bboxNode.get(3).asDouble(0.0d);
        return RagBoundingBox.fromNormalized1000(pageNumber, x1, y1, x2, y2);
    }

    private static String selectMatchNeedle(String text, String imageRef) {
        if (StringUtils.isNotBlank(imageRef)) {
            return imageRef.trim();
        }
        if (StringUtils.isBlank(text)) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.length() > 80 ? trimmed.substring(0, 80) : trimmed;
    }

    private static String joinTextOrArray(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            String value = node.asText().trim();
            return value.isEmpty() ? null : value;
        }
        if (node.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < node.size(); i++) {
                JsonNode elem = node.get(i);
                if (elem != null && elem.isTextual()) {
                    String part = elem.asText().trim();
                    if (!part.isEmpty()) {
                        if (sb.length() > 0) {
                            sb.append(' ');
                        }
                        sb.append(part);
                    }
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return null;
    }

    static String guessImageMimeType(String fileName) {
        if (StringUtils.isBlank(fileName)) {
            return "image/png";
        }
        String lower = fileName.trim().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".bmp")) {
            return "image/bmp";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        return "image/png";
    }

    private static String normalizePath(String path) {
        String normalized = path.replace('\\', '/').trim();
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    private static String extractFileName(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1) : path;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText(null);
        return StringUtils.isBlank(text) ? null : text.trim();
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private boolean isHttpUri(String uri) {
        return StringUtils.isNotBlank(uri)
                && (uri.startsWith("http://") || uri.startsWith("https://"));
    }

    private static String extractUriExtension(String rawUri) {
        if (StringUtils.isBlank(rawUri)) {
            return null;
        }
        try {
            String path = URI.create(rawUri.trim()).getPath();
            return extractExtension(path);
        } catch (IllegalArgumentException ignored) {
            return extractExtension(rawUri);
        }
    }

    private static String extractExtension(String pathOrName) {
        if (StringUtils.isBlank(pathOrName)) {
            return null;
        }
        String trimmed = pathOrName.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        int dot = base.lastIndexOf('.');
        if (dot <= 0 || dot + 1 >= base.length()) {
            return null;
        }
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
