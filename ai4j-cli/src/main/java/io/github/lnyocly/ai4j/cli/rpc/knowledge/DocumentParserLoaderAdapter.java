package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.rag.ingestion.DocumentLoader;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Adapts {@link DocumentParserService} (Tier-1 MinerU + Tier-2 zero-dependency built-in
 * PDF/DOCX/PPTX/XLSX parser) plus plain text, Markdown, CSV, and inline note cards into
 * {@link DocumentLoader}.
 */
public class DocumentParserLoaderAdapter implements DocumentLoader {

    private static final Set<String> PLAIN_TEXT_EXTENSIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "txt", "md", "markdown", "csv", "tsv", "json", "yaml", "yml",
                    "xml", "log", "html", "htm", "rst", "adoc", "properties", "ini", "toml"
            ))
    );

    private static final Set<String> PARSED_DOCUMENT_EXTENSIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("pdf", "docx", "pptx", "xlsx"))
    );

    private final DocumentParserService parserService;

    public DocumentParserLoaderAdapter(DocumentParserService parserService) {
        if (parserService == null) {
            throw new IllegalArgumentException("parserService is required");
        }
        this.parserService = parserService;
    }

    public static boolean isSupportedExtension(String extension) {
        if (extension == null || extension.trim().isEmpty()) {
            return false;
        }
        String lower = extension.trim().toLowerCase(Locale.ROOT);
        return PLAIN_TEXT_EXTENSIONS.contains(lower) || PARSED_DOCUMENT_EXTENSIONS.contains(lower);
    }

    public static String extractExtension(String fileName) {
        if (fileName == null || fileName.trim().isEmpty()) {
            return "";
        }
        String trimmed = fileName.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        int dot = base.lastIndexOf('.');
        if (dot <= 0 || dot + 1 >= base.length()) {
            return "";
        }
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean supports(IngestionSource source) {
        if (source == null) {
            return false;
        }
        if (source.getContent() != null) {
            return true;
        }
        Path path = resolveFilePath(source);
        if (path == null) {
            return false;
        }
        Path fileNamePath = path.getFileName();
        String name = firstNonBlank(source.getName(), fileNamePath == null ? null : fileNamePath.toString());
        String ext = extractExtension(name);
        return ext.isEmpty() || isSupportedExtension(ext);
    }

    @Override
    public LoadedDocument load(IngestionSource source) throws Exception {
        if (source == null) {
            throw new IllegalArgumentException("IngestionSource is required");
        }
        Map<String, Object> baseMeta = new LinkedHashMap<String, Object>();
        if (source.getMetadata() != null) {
            baseMeta.putAll(source.getMetadata());
        }

        // Inline Note or direct content payload
        if (source.getContent() != null) {
            String name = firstNonBlank(source.getName(), "inline-note.md");
            String ext = extractExtension(name);
            String mimeType = ext.isEmpty() ? "text/markdown" : DocumentParserService.detectMimeType(name);
            byte[] raw = source.getContent().getBytes(StandardCharsets.UTF_8);
            baseMeta.put("parser", "inline");
            baseMeta.put("sha256", DocumentParserService.sha256Hex(raw));
            baseMeta.put("sizeBytes", Long.valueOf(raw.length));
            baseMeta.put("charLength", Integer.valueOf(source.getContent().length()));
            if (!ext.isEmpty()) {
                baseMeta.put("extension", ext);
            }
            if (isMarkdownLike(ext, true)) {
                enrichMarkdownMetadata(source.getContent(), name, baseMeta);
            }
            return LoadedDocument.builder()
                    .content(source.getContent())
                    .sourceName(name)
                    .sourcePath(source.getPath())
                    .sourceUri(source.getUri())
                    .mimeType(mimeType)
                    .metadata(baseMeta)
                    .build();
        }

        Path file = resolveFilePath(source);
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("Source file does not exist: " + (file == null ? source.getPath() : file.toString()));
        }
        Path normalized = file.toAbsolutePath().normalize();
        Path fileNamePath = normalized.getFileName();
        String fileName = firstNonBlank(source.getName(), fileNamePath == null ? "document" : fileNamePath.toString());
        String ext = extractExtension(fileName);
        String mimeType = DocumentParserService.detectMimeType(fileName);

        if (PARSED_DOCUMENT_EXTENSIONS.contains(ext)) {
            Map<String, Object> parsed = parserService.parseDocument(normalized);
            String markdown = parsed.get("markdown") instanceof String
                    ? (String) parsed.get("markdown")
                    : (parsed.get("content") instanceof String ? (String) parsed.get("content") : "");
            if (parsed.get("parser") != null) {
                baseMeta.put("parser", String.valueOf(parsed.get("parser")));
            }
            if (parsed.get("sha256") != null) {
                baseMeta.put("sha256", String.valueOf(parsed.get("sha256")));
            }
            if (parsed.get("sizeBytes") != null) {
                baseMeta.put("sizeBytes", parsed.get("sizeBytes"));
            }
            baseMeta.put("charLength", Integer.valueOf(markdown.length()));
            baseMeta.put("extension", ext);
            return LoadedDocument.builder()
                    .content(markdown)
                    .sourceName(fileName)
                    .sourcePath(firstNonBlank(source.getPath(), normalized.toString()))
                    .sourceUri(source.getUri())
                    .mimeType(mimeType)
                    .metadata(baseMeta)
                    .build();
        }

        byte[] bytes = Files.readAllBytes(normalized);
        if (looksBinary(bytes)) {
            throw new IllegalArgumentException("Unsupported binary file: " + fileName);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        baseMeta.put("parser", "plain-text");
        baseMeta.put("sha256", DocumentParserService.sha256Hex(bytes));
        baseMeta.put("sizeBytes", Long.valueOf(bytes.length));
        baseMeta.put("charLength", Integer.valueOf(text.length()));
        if (!ext.isEmpty()) {
            baseMeta.put("extension", ext);
        }
        if (isMarkdownLike(ext, false)) {
            enrichMarkdownMetadata(text, fileName, baseMeta);
        }
        return LoadedDocument.builder()
                .content(text)
                .sourceName(fileName)
                .sourcePath(firstNonBlank(source.getPath(), normalized.toString()))
                .sourceUri(source.getUri())
                .mimeType(mimeType)
                .metadata(baseMeta)
                .build();
    }

    static boolean isMarkdownLike(String ext, boolean inline) {
        if ("md".equals(ext) || "markdown".equals(ext)) {
            return true;
        }
        return inline && (ext == null || ext.isEmpty());
    }

    static void enrichMarkdownMetadata(String content, String fileName, Map<String, Object> meta) {
        if (content == null || content.trim().isEmpty() || meta == null) {
            return;
        }
        ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(content);
        if (parsed.getTitle() != null && !parsed.getTitle().trim().isEmpty()) {
            String title = parsed.getTitle().trim();
            meta.put("obsidianTitle", title);
            if (!meta.containsKey("title")) {
                meta.put("title", title);
            }
        }
        if (!parsed.getAliases().isEmpty()) {
            meta.put("aliases", mergeUniqueStrings(meta.get("aliases"), parsed.getAliases()));
        }
        if (!parsed.getTags().isEmpty()) {
            meta.put("tags", mergeUniqueStrings(meta.get("tags"), parsed.getTags()));
        }
        if (!parsed.getWikilinks().isEmpty()) {
            Set<String> targets = new LinkedHashSet<String>();
            for (ObsidianMarkdownParser.WikiLink link : parsed.getWikilinks()) {
                if (link != null && link.getTarget() != null && !link.getTarget().trim().isEmpty()) {
                    targets.add(link.getTarget().trim());
                }
            }
            if (!targets.isEmpty()) {
                meta.put("wikilinks", new ArrayList<String>(targets));
            }
        }
        List<String> starter = ObsidianMarkdownParser.suggestStarterQuestions(parsed, fileName, null);
        if (starter != null && !starter.isEmpty()) {
            meta.put("starterQuestions", new ArrayList<String>(starter));
        }
    }

    private static List<String> mergeUniqueStrings(Object existing, List<String> additions) {
        Set<String> merged = new LinkedHashSet<String>();
        if (existing instanceof Collection) {
            for (Object item : (Collection<?>) existing) {
                if (item != null && !String.valueOf(item).trim().isEmpty()) {
                    merged.add(String.valueOf(item).trim());
                }
            }
        } else if (existing instanceof String && !((String) existing).trim().isEmpty()) {
            merged.add(((String) existing).trim());
        }
        if (additions != null) {
            for (String item : additions) {
                if (item != null && !item.trim().isEmpty()) {
                    merged.add(item.trim());
                }
            }
        }
        return new ArrayList<String>(merged);
    }

    private static Path resolveFilePath(IngestionSource source) {
        File f = source.getFile();
        if (f != null) {
            return f.toPath();
        }
        String rawPath = source.getPath();
        if (rawPath != null && !rawPath.trim().isEmpty()) {
            return Paths.get(rawPath.trim());
        }
        return null;
    }

    private static boolean looksBinary(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        int limit = Math.min(bytes.length, 4096);
        int suspicious = 0;
        for (int i = 0; i < limit; i++) {
            int b = bytes[i] & 0xff;
            if (b == 0) {
                return true;
            }
            if (b < 0x09 || (b > 0x0d && b < 0x20)) {
                suspicious++;
            }
        }
        return suspicious > limit / 8;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.trim().isEmpty()) {
            return a.trim();
        }
        if (b != null && !b.trim().isEmpty()) {
            return b.trim();
        }
        return null;
    }
}
