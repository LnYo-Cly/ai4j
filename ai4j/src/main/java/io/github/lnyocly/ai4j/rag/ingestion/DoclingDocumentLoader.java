package io.github.lnyocly.ai4j.rag.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.document.TikaUtil;
import io.github.lnyocly.ai4j.document.docling.DoclingConfig;
import io.github.lnyocly.ai4j.exception.HttpErrorDecoder;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Enterprise document loader for self-hosted Docling Serve ({@code POST /v1/convert/file} and
 * {@code POST /v1/convert/source}).
 *
 * <p>Parses {@code document.md_content}, {@code document.json_content} (normalizing
 * {@code prov.page_no} and {@code prov.bbox} from PDF points / bottom-left or top-left origin into
 * canonical {@code [0, 1]} top-left coordinates), and base64 pictures into {@link LoadedDocument}
 * with Markdown, {@link LoadedLayoutBlock}s, and {@link MediaAsset}s.</p>
 */
public class DoclingDocumentLoader implements DocumentLoader {

    public static final String FILE_CONVERT_PATH = "/v1/convert/file";
    public static final String SOURCE_CONVERT_PATH = "/v1/convert/source";

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.JSON_CONTENT_TYPE);
    private static final MediaType OCTET_STREAM = MediaType.get("application/octet-stream");
    private static final double DEFAULT_PDF_WIDTH = 612.0d;
    private static final double DEFAULT_PDF_HEIGHT = 792.0d;

    private final DoclingConfig config;
    private final OkHttpClient okHttpClient;

    public DoclingDocumentLoader(String baseUrl) {
        this(DoclingConfig.builder().baseUrl(baseUrl).build());
    }

    public DoclingDocumentLoader(DoclingConfig config) {
        this(config, defaultClient(config));
    }

    public DoclingDocumentLoader(DoclingConfig config, OkHttpClient okHttpClient) {
        if (config == null || StringUtils.isBlank(config.getBaseUrl())) {
            throw new IllegalArgumentException("DoclingConfig with baseUrl is required");
        }
        this.config = config;
        this.okHttpClient = okHttpClient == null ? defaultClient(config) : okHttpClient;
    }

    @Override
    public boolean supports(IngestionSource source) {
        return source != null && (source.getFile() != null || isHttpUri(source.getUri()));
    }

    @Override
    public LoadedDocument load(IngestionSource source) throws Exception {
        if (source == null) {
            throw new IllegalArgumentException("source is required");
        }
        Request request;
        String mimeType = null;
        if (source.getFile() != null) {
            File file = source.getFile();
            mimeType = detectMimeTypeSafe(file);
            request = buildFileRequest(file, mimeType);
        } else if (isHttpUri(source.getUri())) {
            request = buildSourceUrlRequest(source.getUri());
        } else {
            throw new IllegalArgumentException("DoclingDocumentLoader requires a file or HTTP/HTTPS URI source");
        }

        String responseBody;
        try (Response response = okHttpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw HttpErrorDecoder.decode(response);
            }
            ResponseBody body = response.body();
            responseBody = body == null ? "" : body.string();
        }

        LoadedDocument loaded = parseDoclingResponse(source, responseBody);
        if (mimeType != null) {
            Map<String, Object> metadata = new LinkedHashMap<String, Object>(loaded.getMetadata());
            metadata.put("mimeType", mimeType);
            return loaded.toBuilder()
                    .mimeType(mimeType)
                    .metadata(metadata)
                    .build();
        }
        return loaded;
    }

    /**
     * Parses a Docling Serve JSON response into a {@link LoadedDocument} containing Markdown,
     * normalized {@link LoadedLayoutBlock}s, and extracted {@link MediaAsset}s.
     */
    public static LoadedDocument parseDoclingResponse(IngestionSource source, String responseJson) throws IOException {
        if (StringUtils.isBlank(responseJson)) {
            throw new IOException("Docling Serve returned an empty response");
        }
        JsonNode root = JsonCodec.readTree(responseJson);
        JsonNode documentNode = root.has("document") && root.get("document").isObject()
                ? root.get("document")
                : root;

        String markdown = textOrNull(documentNode.get("md_content"));
        if (markdown == null) {
            markdown = textOrNull(documentNode.get("markdown"));
        }
        if (markdown == null) {
            throw new IOException("Docling response contains no document.md_content");
        }

        JsonNode jsonContent = documentNode.get("json_content");
        if (jsonContent != null && jsonContent.isTextual()) {
            try {
                jsonContent = JsonCodec.readTree(jsonContent.asText());
            } catch (RuntimeException ignored) {
                jsonContent = null;
            }
        }

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (source != null && source.getMetadata() != null) {
            metadata.putAll(source.getMetadata());
        }
        metadata.put("parser", "docling");
        String status = textOrNull(root.get("status"));
        if (status != null) {
            metadata.put("doclingStatus", status);
        }

        String docIdHint = stringValue(metadata.get(RagMetadataKeys.DOCUMENT_ID));
        List<LoadedLayoutBlock> layoutBlocks = new ArrayList<LoadedLayoutBlock>();
        List<MediaAsset> assets = new ArrayList<MediaAsset>();

        if (jsonContent != null && jsonContent.isObject()) {
            Map<Integer, PageSize> pageSizes = parsePageSizes(jsonContent.get("pages"));
            Map<String, String> textByRef = buildTextRefIndex(jsonContent.get("texts"));
            int cursor = 0;
            cursor = parseTextItems(jsonContent.get("texts"), pageSizes, markdown, cursor, layoutBlocks);
            cursor = parseTableItems(jsonContent.get("tables"), pageSizes, textByRef, markdown, cursor, layoutBlocks);
            parsePictureItems(jsonContent.get("pictures"), pageSizes, textByRef, docIdHint, markdown, cursor, layoutBlocks, assets);
        }

        // Also support optional top-level document.images map (path -> base64)
        JsonNode extraImages = documentNode.get("images");
        if (extraImages != null && extraImages.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = extraImages.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (entry.getValue() != null && entry.getValue().isTextual()) {
                    byte[] bytes = SelfHostedMinerUDocumentLoader.decodeBase64Payload(entry.getValue().asText());
                    if (bytes != null && bytes.length > 0) {
                        String ref = entry.getKey();
                        String fileName = extractFileName(ref);
                        assets.add(MediaAsset.builder()
                                .documentId(docIdHint)
                                .fileName(fileName)
                                .kind("image")
                                .mimeType(MinerUDocumentLoader.guessImageMimeType(fileName))
                                .bytes(bytes)
                                .originalRef(ref)
                                .build());
                    }
                }
            }
        }

        metadata.put("imageCount", Integer.valueOf(assets.size()));

        File file = source == null ? null : source.getFile();
        String sourceName = firstNonBlank(
                source == null ? null : source.getName(),
                textOrNull(documentNode.get("filename")),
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

        return LoadedDocument.builder()
                .content(markdown)
                .sourceName(sourceName)
                .sourcePath(sourcePath)
                .sourceUri(sourceUri)
                .mimeType(stringValue(metadata.get("mimeType")))
                .metadata(metadata)
                .layoutBlocks(layoutBlocks)
                .assets(assets)
                .build();
    }

    private Request buildFileRequest(File file, String mimeType) throws IOException {
        byte[] bytes = Files.readAllBytes(file.toPath());
        MediaType mediaType = mimeType == null ? OCTET_STREAM : MediaType.parse(mimeType);
        if (mediaType == null) {
            mediaType = OCTET_STREAM;
        }
        MultipartBody.Builder multipart = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("files", file.getName(), RequestBody.create(bytes, mediaType));
        List<String> formats = config.getToFormats() == null || config.getToFormats().isEmpty()
                ? Arrays.asList("md", "json")
                : config.getToFormats();
        for (String format : formats) {
            if (StringUtils.isNotBlank(format)) {
                multipart.addFormDataPart("to_formats", format.trim());
            }
        }
        if (config.getDoOcr() != null) {
            multipart.addFormDataPart("do_ocr", String.valueOf(config.getDoOcr()));
        }
        if (config.getDoTableStructure() != null) {
            multipart.addFormDataPart("do_table_structure", String.valueOf(config.getDoTableStructure()));
        }
        if (config.getIncludeImages() != null) {
            multipart.addFormDataPart("include_images", String.valueOf(config.getIncludeImages()));
        }
        if (StringUtils.isNotBlank(config.getImageExportMode())) {
            multipart.addFormDataPart("image_export_mode", config.getImageExportMode().trim());
        }
        Request.Builder builder = new Request.Builder()
                .url(endpoint(FILE_CONVERT_PATH))
                .post(multipart.build());
        applyAuthHeader(builder);
        return builder.build();
    }

    private Request buildSourceUrlRequest(String uri) {
        Map<String, Object> sourceItem = new LinkedHashMap<String, Object>();
        sourceItem.put("kind", "http");
        sourceItem.put("url", uri);

        Map<String, Object> options = new LinkedHashMap<String, Object>();
        options.put("to_formats", config.getToFormats() == null || config.getToFormats().isEmpty()
                ? Arrays.asList("md", "json")
                : config.getToFormats());
        if (config.getDoOcr() != null) {
            options.put("do_ocr", config.getDoOcr());
        }
        if (config.getDoTableStructure() != null) {
            options.put("do_table_structure", config.getDoTableStructure());
        }
        if (config.getIncludeImages() != null) {
            options.put("include_images", config.getIncludeImages());
        }
        if (StringUtils.isNotBlank(config.getImageExportMode())) {
            options.put("image_export_mode", config.getImageExportMode().trim());
        }

        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("sources", Collections.singletonList(sourceItem));
        payload.put("options", options);

        Request.Builder builder = new Request.Builder()
                .url(endpoint(SOURCE_CONVERT_PATH))
                .post(RequestBody.create(JsonCodec.toJson(payload), JSON_MEDIA_TYPE));
        applyAuthHeader(builder);
        return builder.build();
    }

    private void applyAuthHeader(Request.Builder builder) {
        if (StringUtils.isBlank(config.getApiKey())) {
            return;
        }
        String headerName = StringUtils.isBlank(config.getApiKeyHeader()) ? "X-Api-Key" : config.getApiKeyHeader().trim();
        String key = config.getApiKey().trim();
        if ("Authorization".equalsIgnoreCase(headerName) && !key.toLowerCase(Locale.ROOT).startsWith("bearer ")) {
            builder.header(headerName, "Bearer " + key);
        } else {
            builder.header(headerName, key);
        }
    }

    private String endpoint(String path) {
        String base = config.getBaseUrl().trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + path;
    }

    private static Map<Integer, PageSize> parsePageSizes(JsonNode pagesNode) {
        if (pagesNode == null || !pagesNode.isObject()) {
            return Collections.emptyMap();
        }
        Map<Integer, PageSize> map = new LinkedHashMap<Integer, PageSize>();
        Iterator<Map.Entry<String, JsonNode>> fields = pagesNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode pageNode = entry.getValue();
            if (pageNode == null || !pageNode.isObject()) {
                continue;
            }
            int pageNo = pageNode.path("page_no").asInt(parseIntSafe(entry.getKey(), -1));
            JsonNode sizeNode = pageNode.get("size");
            if (pageNo > 0 && sizeNode != null && sizeNode.isObject()) {
                double w = sizeNode.path("width").asDouble(0.0d);
                double h = sizeNode.path("height").asDouble(0.0d);
                if (w > 0.0d && h > 0.0d) {
                    map.put(Integer.valueOf(pageNo), new PageSize(w, h));
                }
            }
        }
        return map;
    }

    private static Map<String, String> buildTextRefIndex(JsonNode textsNode) {
        if (textsNode == null || !textsNode.isArray()) {
            return Collections.emptyMap();
        }
        Map<String, String> index = new LinkedHashMap<String, String>();
        for (int i = 0; i < textsNode.size(); i++) {
            JsonNode item = textsNode.get(i);
            if (item == null || !item.isObject()) {
                continue;
            }
            String ref = textOrNull(item.get("self_ref"));
            String text = textOrNull(item.get("text"));
            if (ref != null && text != null) {
                index.put(ref, text);
            }
        }
        return index;
    }

    private static int parseTextItems(JsonNode textsNode,
                                      Map<Integer, PageSize> pageSizes,
                                      String markdown,
                                      int startCursor,
                                      List<LoadedLayoutBlock> out) {
        if (textsNode == null || !textsNode.isArray()) {
            return startCursor;
        }
        int cursor = startCursor;
        for (int i = 0; i < textsNode.size(); i++) {
            JsonNode item = textsNode.get(i);
            if (item == null || !item.isObject()) {
                continue;
            }
            String text = textOrNull(item.get("text"));
            String label = mapDoclingLabel(textOrNull(item.get("label")));
            ProvInfo prov = extractFirstProv(item.get("prov"), pageSizes);
            if (text == null && prov == null) {
                continue;
            }
            int[] range = locateInMarkdown(markdown, text, cursor);
            if (range != null) {
                cursor = range[0] + 1;
            }
            out.add(LoadedLayoutBlock.builder()
                    .type(label)
                    .text(text)
                    .pageNumber(prov == null ? null : Integer.valueOf(prov.pageNo))
                    .bbox(prov == null ? null : prov.bbox)
                    .charStart(range == null ? null : Integer.valueOf(range[0]))
                    .charEnd(range == null ? null : Integer.valueOf(range[1]))
                    .build());
        }
        return cursor;
    }

    private static int parseTableItems(JsonNode tablesNode,
                                       Map<Integer, PageSize> pageSizes,
                                       Map<String, String> textByRef,
                                       String markdown,
                                       int startCursor,
                                       List<LoadedLayoutBlock> out) {
        if (tablesNode == null || !tablesNode.isArray()) {
            return startCursor;
        }
        int cursor = startCursor;
        for (int i = 0; i < tablesNode.size(); i++) {
            JsonNode item = tablesNode.get(i);
            if (item == null || !item.isObject()) {
                continue;
            }
            ProvInfo prov = extractFirstProv(item.get("prov"), pageSizes);
            String caption = resolveCaptions(item, textByRef);
            String text = firstNonBlank(textOrNull(item.get("text")), extractFirstTableCellText(item.get("data")), caption);
            int[] range = locateInMarkdown(markdown, text, cursor);
            if (range != null) {
                cursor = range[0] + 1;
            }
            out.add(LoadedLayoutBlock.builder()
                    .type("table")
                    .text(text)
                    .caption(caption)
                    .pageNumber(prov == null ? null : Integer.valueOf(prov.pageNo))
                    .bbox(prov == null ? null : prov.bbox)
                    .charStart(range == null ? null : Integer.valueOf(range[0]))
                    .charEnd(range == null ? null : Integer.valueOf(range[1]))
                    .build());
        }
        return cursor;
    }

    private static void parsePictureItems(JsonNode picturesNode,
                                          Map<Integer, PageSize> pageSizes,
                                          Map<String, String> textByRef,
                                          String docIdHint,
                                          String markdown,
                                          int startCursor,
                                          List<LoadedLayoutBlock> outBlocks,
                                          List<MediaAsset> outAssets) {
        if (picturesNode == null || !picturesNode.isArray()) {
            return;
        }
        int cursor = startCursor;
        for (int i = 0; i < picturesNode.size(); i++) {
            JsonNode item = picturesNode.get(i);
            if (item == null || !item.isObject()) {
                continue;
            }
            ProvInfo prov = extractFirstProv(item.get("prov"), pageSizes);
            String caption = resolveCaptions(item, textByRef);
            JsonNode imageNode = item.get("image");
            String mimeType = "image/png";
            String dataUri = null;
            if (imageNode != null && imageNode.isObject()) {
                mimeType = firstNonBlank(textOrNull(imageNode.get("mimetype")), textOrNull(imageNode.get("mime_type")), "image/png");
                dataUri = firstNonBlank(textOrNull(imageNode.get("uri")), textOrNull(imageNode.get("base64")));
            } else if (imageNode != null && imageNode.isTextual()) {
                dataUri = imageNode.asText();
            }
            String ext = extensionForMime(mimeType);
            String fileName = "docling-picture-" + i + ext;
            String imageRef = firstNonBlank(textOrNull(item.get("image_ref")), "docling/" + fileName);

            int[] range = locateInMarkdown(markdown, firstNonBlank(caption, imageRef), cursor);
            if (range != null) {
                cursor = range[0] + 1;
            }

            outBlocks.add(LoadedLayoutBlock.builder()
                    .type("image")
                    .text(caption)
                    .caption(caption)
                    .imageRef(imageRef)
                    .pageNumber(prov == null ? null : Integer.valueOf(prov.pageNo))
                    .bbox(prov == null ? null : prov.bbox)
                    .charStart(range == null ? null : Integer.valueOf(range[0]))
                    .charEnd(range == null ? null : Integer.valueOf(range[1]))
                    .build());

            byte[] bytes = SelfHostedMinerUDocumentLoader.decodeBase64Payload(dataUri);
            if (bytes != null && bytes.length > 0) {
                outAssets.add(MediaAsset.builder()
                        .documentId(docIdHint)
                        .fileName(fileName)
                        .kind("image")
                        .mimeType(mimeType)
                        .bytes(bytes)
                        .originalRef(imageRef)
                        .caption(caption)
                        .pageNumber(prov == null ? null : Integer.valueOf(prov.pageNo))
                        .bbox(prov == null ? null : prov.bbox)
                        .build());
            }
        }
    }

    private static ProvInfo extractFirstProv(JsonNode provNode, Map<Integer, PageSize> pageSizes) {
        if (provNode == null || provNode.isNull()) {
            return null;
        }
        JsonNode first = provNode.isArray() && provNode.size() > 0 ? provNode.get(0) : (provNode.isObject() ? provNode : null);
        if (first == null || !first.isObject()) {
            return null;
        }
        int pageNo = Math.max(1, first.path("page_no").asInt(1));
        JsonNode bboxNode = first.get("bbox");
        RagBoundingBox bbox = normalizeDoclingBbox(bboxNode, pageNo, pageSizes.get(Integer.valueOf(pageNo)));
        return new ProvInfo(pageNo, bbox);
    }

    static RagBoundingBox normalizeDoclingBbox(JsonNode bboxNode, int pageNo, PageSize pageSize) {
        if (bboxNode == null || !bboxNode.isObject()) {
            return null;
        }
        if (!bboxNode.has("l") || !bboxNode.has("t") || !bboxNode.has("r") || !bboxNode.has("b")) {
            return null;
        }
        double l = bboxNode.get("l").asDouble(0.0d);
        double t = bboxNode.get("t").asDouble(0.0d);
        double r = bboxNode.get("r").asDouble(0.0d);
        double b = bboxNode.get("b").asDouble(0.0d);
        String origin = bboxNode.path("coord_origin").asText("BOTTOMLEFT").trim().toUpperCase(Locale.ROOT);

        double maxCoord = Math.max(Math.max(Math.abs(l), Math.abs(r)), Math.max(Math.abs(t), Math.abs(b)));
        double pageWidth;
        double pageHeight;
        if (pageSize != null && pageSize.width > 0.0d && pageSize.height > 0.0d) {
            pageWidth = pageSize.width;
            pageHeight = pageSize.height;
        } else if (maxCoord <= 1.0d) {
            pageWidth = 1.0d;
            pageHeight = 1.0d;
        } else {
            pageWidth = DEFAULT_PDF_WIDTH;
            pageHeight = DEFAULT_PDF_HEIGHT;
        }

        double x1 = clamp01(Math.min(l, r) / pageWidth);
        double x2 = clamp01(Math.max(l, r) / pageWidth);
        double y1;
        double y2;
        if ("TOPLEFT".equals(origin)) {
            y1 = clamp01(Math.min(t, b) / pageHeight);
            y2 = clamp01(Math.max(t, b) / pageHeight);
        } else {
            double topY = 1.0d - (Math.max(t, b) / pageHeight);
            double bottomY = 1.0d - (Math.min(t, b) / pageHeight);
            y1 = clamp01(Math.min(topY, bottomY));
            y2 = clamp01(Math.max(topY, bottomY));
        }
        return RagBoundingBox.builder()
                .page(Integer.valueOf(Math.max(1, pageNo)))
                .x1(Double.valueOf(x1))
                .y1(Double.valueOf(y1))
                .x2(Double.valueOf(x2))
                .y2(Double.valueOf(y2))
                .coordSpace(RagBoundingBox.COORD_NORMALIZED_0_1)
                .build();
    }

    private static String resolveCaptions(JsonNode item, Map<String, String> textByRef) {
        String direct = textOrNull(item.get("caption"));
        if (direct != null) {
            return direct;
        }
        JsonNode captions = item.get("captions");
        if (captions == null || !captions.isArray()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < captions.size(); i++) {
            JsonNode cap = captions.get(i);
            String resolved = null;
            if (cap.isTextual()) {
                resolved = cap.asText().trim();
            } else if (cap.isObject()) {
                String ref = textOrNull(cap.get("$ref"));
                resolved = ref != null ? textByRef.get(ref) : textOrNull(cap.get("text"));
            }
            if (StringUtils.isNotBlank(resolved)) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(resolved.trim());
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String extractFirstTableCellText(JsonNode dataNode) {
        if (dataNode == null || !dataNode.isObject()) {
            return null;
        }
        JsonNode cells = dataNode.get("table_cells");
        if (cells != null && cells.isArray() && cells.size() > 0) {
            for (int i = 0; i < cells.size(); i++) {
                String cellText = textOrNull(cells.get(i).get("text"));
                if (cellText != null) {
                    return cellText;
                }
            }
        }
        return null;
    }

    private static String mapDoclingLabel(String label) {
        if (StringUtils.isBlank(label)) {
            return "text";
        }
        String lower = label.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("header") || lower.contains("title")) {
            return "title";
        }
        if (lower.contains("list")) {
            return "list";
        }
        if (lower.contains("formula") || lower.contains("equation")) {
            return "equation";
        }
        if (lower.contains("table")) {
            return "table";
        }
        if (lower.contains("picture") || lower.contains("figure") || lower.contains("image")) {
            return "image";
        }
        return "text";
    }

    private static int[] locateInMarkdown(String markdown, String text, int cursor) {
        if (StringUtils.isBlank(markdown) || StringUtils.isBlank(text)) {
            return null;
        }
        String needle = text.trim();
        if (needle.length() > 80) {
            needle = needle.substring(0, 80);
        }
        int found = markdown.indexOf(needle, Math.max(0, cursor));
        if (found < 0) {
            found = markdown.indexOf(needle);
        }
        return found >= 0 ? new int[]{found, found + needle.length()} : null;
    }

    private static OkHttpClient defaultClient(DoclingConfig config) {
        int connectSec = config == null || config.getConnectTimeoutSeconds() <= 0 ? 30 : config.getConnectTimeoutSeconds();
        int readSec = config == null || config.getReadTimeoutSeconds() <= 0 ? 300 : config.getReadTimeoutSeconds();
        return new OkHttpClient.Builder()
                .connectTimeout(connectSec, TimeUnit.SECONDS)
                .readTimeout(readSec, TimeUnit.SECONDS)
                .build();
    }

    private static String extensionForMime(String mimeType) {
        if (StringUtils.isBlank(mimeType)) {
            return ".png";
        }
        String lower = mimeType.toLowerCase(Locale.ROOT);
        if (lower.contains("jpeg") || lower.contains("jpg")) {
            return ".jpg";
        }
        if (lower.contains("webp")) {
            return ".webp";
        }
        if (lower.contains("gif")) {
            return ".gif";
        }
        return ".png";
    }

    private static double clamp01(double value) {
        if (value < 0.0d) {
            return 0.0d;
        }
        if (value > 1.0d) {
            return 1.0d;
        }
        return value;
    }

    private static int parseIntSafe(String text, int fallback) {
        if (StringUtils.isBlank(text)) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String extractFileName(String path) {
        String normalized = path.replace('\\', '/').trim();
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 && slash + 1 < normalized.length() ? normalized.substring(slash + 1) : normalized;
    }

    private static String detectMimeTypeSafe(File file) {
        try {
            return TikaUtil.detectMimeType(file);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asText(null);
        return StringUtils.isBlank(value) ? null : value.trim();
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

    private static boolean isHttpUri(String uri) {
        return StringUtils.isNotBlank(uri)
                && (uri.startsWith("http://") || uri.startsWith("https://"));
    }

    static final class PageSize {
        final double width;
        final double height;

        PageSize(double width, double height) {
            this.width = width;
            this.height = height;
        }
    }

    private static final class ProvInfo {
        final int pageNo;
        final RagBoundingBox bbox;

        ProvInfo(int pageNo, RagBoundingBox bbox) {
            this.pageNo = pageNo;
            this.bbox = bbox;
        }
    }
}
