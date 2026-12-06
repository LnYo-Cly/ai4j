package io.github.lnyocly.ai4j.rag.ingestion;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Loader for already extracted text content and common UTF-8 plain-text local files
 * ({@code .txt}, {@code .md}, {@code .markdown}, {@code .csv}, {@code .tsv}, {@code .json},
 * {@code .yaml}, {@code .yml}, {@code .xml}, {@code .log}) without requiring Apache Tika.
 */
public class TextDocumentLoader implements DocumentLoader {

    private static final Map<String, String> PLAIN_TEXT_MIME_TYPES;

    static {
        Map<String, String> map = new LinkedHashMap<String, String>();
        map.put(".txt", "text/plain");
        map.put(".log", "text/plain");
        map.put(".md", "text/markdown");
        map.put(".markdown", "text/markdown");
        map.put(".csv", "text/csv");
        map.put(".tsv", "text/tab-separated-values");
        map.put(".json", "application/json");
        map.put(".yaml", "application/yaml");
        map.put(".yml", "application/yaml");
        map.put(".xml", "application/xml");
        PLAIN_TEXT_MIME_TYPES = Collections.unmodifiableMap(map);
    }

    @Override
    public boolean supports(IngestionSource source) {
        if (source == null) {
            return false;
        }
        if (source.getContent() != null && !source.getContent().trim().isEmpty()) {
            return true;
        }
        return source.getFile() != null && isSupportedPlainTextFile(source.getFile());
    }

    @Override
    public LoadedDocument load(IngestionSource source) throws IOException {
        if (source.getContent() != null && !source.getContent().trim().isEmpty()) {
            return LoadedDocument.builder()
                    .content(source.getContent())
                    .sourceName(source.getName())
                    .sourcePath(source.getPath())
                    .sourceUri(source.getUri())
                    .metadata(source.getMetadata())
                    .build();
        }
        File file = source.getFile();
        if (file == null) {
            throw new IllegalArgumentException("IngestionSource must provide text content or a plain-text file");
        }
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        String mimeType = detectMimeType(file);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (source.getMetadata() != null) {
            metadata.putAll(source.getMetadata());
        }
        if (mimeType != null && !metadata.containsKey("mimeType")) {
            metadata.put("mimeType", mimeType);
        }
        return LoadedDocument.builder()
                .content(text)
                .mimeType(mimeType)
                .sourceName(source.getName() == null ? file.getName() : source.getName())
                .sourcePath(source.getPath() == null ? file.getAbsolutePath() : source.getPath())
                .sourceUri(source.getUri() == null ? file.toURI().toString() : source.getUri())
                .metadata(metadata)
                .build();
    }

    public static boolean isSupportedPlainTextFile(File file) {
        return detectMimeType(file) != null;
    }

    private static String detectMimeType(File file) {
        if (file == null || file.getName() == null) {
            return null;
        }
        String name = file.getName().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        return PLAIN_TEXT_MIME_TYPES.get(name.substring(dot));
    }
}
