package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiMarkdownCodec;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPageMeta;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Thread-safe, atomic managed Knowledge Wiki disk store persisting per-dataset artifacts under
 * {@code ~/.ai4j/knowledge/<safeDatasetId>/wiki/}:
 * <ul>
 *   <li>{@code manifest.json} — schema version, {@code wikiRevision}, source SHA-256 map, page metadata</li>
 *   <li>{@code INDEX.md} — compact Obsidian-compatible navigation index</li>
 *   <li>{@code pages/<slug>.md} — Obsidian-compatible Markdown wiki pages</li>
 * </ul>
 */
public final class KnowledgeWikiStore {

    public static final String WIKI_DIR_NAME = "wiki";
    public static final String MANIFEST_FILE_NAME = "manifest.json";
    public static final String INDEX_FILE_NAME = "INDEX.md";
    public static final String PAGES_DIR_NAME = "pages";

    private static final Set<String> RESERVED_ROOT_DIRS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("personal", "workspaces", "eval"))
    );

    private final Path knowledgeRoot;
    private final Object lock = new Object();

    public KnowledgeWikiStore(KnowledgeStorageContext storage) {
        this(storage == null ? null : storage.getKnowledgeRoot());
    }

    public KnowledgeWikiStore(Path knowledgeRoot) {
        if (knowledgeRoot == null) {
            throw new IllegalArgumentException("knowledgeRoot is required");
        }
        this.knowledgeRoot = knowledgeRoot.toAbsolutePath().normalize();
    }

    public Path getKnowledgeRoot() {
        return knowledgeRoot;
    }

    public Path resolveWikiDir(String datasetId) {
        if (isBlank(datasetId)) {
            throw new IllegalArgumentException("datasetId is required");
        }
        String safeId = KnowledgeStorageContext.safeSegment(datasetId);
        Path datasetDir = knowledgeRoot.resolve(safeId).normalize();
        if (!datasetDir.startsWith(knowledgeRoot) || datasetDir.equals(knowledgeRoot)) {
            throw new IllegalArgumentException("Invalid datasetId for wiki storage: " + datasetId);
        }
        Path wikiDir = datasetDir.resolve(WIKI_DIR_NAME).normalize();
        if (!wikiDir.startsWith(datasetDir)) {
            throw new IllegalArgumentException("Invalid wiki directory for datasetId: " + datasetId);
        }
        return wikiDir;
    }

    public Path resolveManifestFile(String datasetId) {
        return resolveWikiDir(datasetId).resolve(MANIFEST_FILE_NAME);
    }

    public Path resolveIndexFile(String datasetId) {
        return resolveWikiDir(datasetId).resolve(INDEX_FILE_NAME);
    }

    public Path resolvePagesDir(String datasetId) {
        return resolveWikiDir(datasetId).resolve(PAGES_DIR_NAME);
    }

    public Path resolvePageFile(String datasetId, String slug) {
        String cleanSlug = validateSlug(slug);
        Path pagesDir = resolvePagesDir(datasetId);
        Path target = pagesDir.resolve(cleanSlug + ".md").normalize();
        Path parent = target.getParent();
        if (!target.startsWith(pagesDir) || parent == null || !parent.equals(pagesDir)) {
            throw new IllegalArgumentException("Invalid wiki page slug (path traversal rejected): " + slug);
        }
        return target;
    }

    public boolean exists(String datasetId) {
        if (isBlank(datasetId)) {
            return false;
        }
        try {
            return Files.isRegularFile(resolveManifestFile(datasetId))
                    || Files.isRegularFile(resolveIndexFile(datasetId));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public WikiManifest loadManifest(String datasetId) {
        if (isBlank(datasetId)) {
            return null;
        }
        synchronized (lock) {
            Path file = resolveManifestFile(datasetId);
            if (!Files.isRegularFile(file)) {
                return null;
            }
            try {
                String json = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                if (json.trim().isEmpty()) {
                    return null;
                }
                return JsonCodec.fromJson(json, WikiManifest.class);
            } catch (IOException | RuntimeException ignored) {
                return null;
            }
        }
    }

    public String loadIndexMarkdown(String datasetId) {
        if (isBlank(datasetId)) {
            return null;
        }
        synchronized (lock) {
            Path file = resolveIndexFile(datasetId);
            if (!Files.isRegularFile(file)) {
                return null;
            }
            try {
                return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                return null;
            }
        }
    }

    public Map<String, WikiPage> loadAllPages(String datasetId) {
        Map<String, WikiPage> result = new LinkedHashMap<String, WikiPage>();
        if (isBlank(datasetId)) {
            return result;
        }
        synchronized (lock) {
            WikiManifest manifest = loadManifest(datasetId);
            Path pagesDir = resolvePagesDir(datasetId);
            if (!Files.isDirectory(pagesDir)) {
                return result;
            }
            List<Path> files = new ArrayList<Path>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(pagesDir, "*.md")) {
                for (Path p : stream) {
                    if (Files.isRegularFile(p)) {
                        files.add(p);
                    }
                }
            } catch (IOException ignored) {
                return result;
            }
            Collections.sort(files);
            for (Path file : files) {
                Path fileNamePath = file.getFileName();
                if (fileNamePath == null) {
                    continue;
                }
                String fileName = fileNamePath.toString();
                String slug = stripMdExtension(fileName);
                if (isBlank(slug)) {
                    continue;
                }
                WikiPageMeta meta = manifest == null ? null : manifest.findPage(slug);
                WikiPage page = readPageFileLocked(file, slug, meta);
                if (page != null) {
                    result.put(slug, page);
                }
            }
            return result;
        }
    }

    public WikiPage loadPage(String datasetId, String slug) {
        if (isBlank(datasetId) || isBlank(slug)) {
            return null;
        }
        synchronized (lock) {
            Path file = resolvePageFile(datasetId, slug);
            if (!Files.isRegularFile(file)) {
                return null;
            }
            WikiManifest manifest = loadManifest(datasetId);
            WikiPageMeta meta = manifest == null ? null : manifest.findPage(slug.trim());
            return readPageFileLocked(file, slug.trim(), meta);
        }
    }

    public void saveWiki(String datasetId,
                         WikiManifest manifest,
                         Map<String, WikiPage> pages,
                         String indexMarkdown) throws IOException {
        if (manifest == null) {
            throw new IllegalArgumentException("manifest is required");
        }
        synchronized (lock) {
            Path wikiDir = resolveWikiDir(datasetId);
            Path pagesDir = resolvePagesDir(datasetId);
            Files.createDirectories(pagesDir);

            Set<String> keepFileNames = new HashSet<String>();
            if (pages != null) {
                for (Map.Entry<String, WikiPage> entry : pages.entrySet()) {
                    WikiPage page = entry.getValue();
                    if (page == null) {
                        continue;
                    }
                    String slug = validateSlug(isBlank(page.getSlug()) ? entry.getKey() : page.getSlug());
                    page.setSlug(slug);
                    String rendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(page);
                    if (isBlank(page.getContentSha256())) {
                        page.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(rendered));
                    }
                    Path pageFile = resolvePageFile(datasetId, slug);
                    writeAtomicUtf8(pageFile, rendered);
                    Path pageFileName = pageFile.getFileName();
                    if (pageFileName != null) {
                        keepFileNames.add(pageFileName.toString());
                    }
                }
            }

            // Remove stale page files that were deleted from the manifest
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(pagesDir, "*.md")) {
                for (Path existing : stream) {
                    Path name = existing.getFileName();
                    if (name != null && !keepFileNames.contains(name.toString())) {
                        try {
                            Files.deleteIfExists(existing);
                        } catch (IOException ignored) {
                        }
                    }
                }
            } catch (IOException ignored) {
            }

            String resolvedIndex = indexMarkdown != null
                    ? indexMarkdown
                    : KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                            manifest.getDatasetId(),
                            manifest.getDatasetName(),
                            manifest,
                            pages == null ? Collections.<WikiPage>emptyList() : pages.values());
            writeAtomicUtf8(wikiDir.resolve(INDEX_FILE_NAME), resolvedIndex);
            writeAtomicBytes(wikiDir.resolve(MANIFEST_FILE_NAME), CliJson.toPrettyJsonBytes(manifest));
        }
    }

    public void deleteDatasetArtifacts(String datasetId) {
        if (isBlank(datasetId)) {
            return;
        }
        synchronized (lock) {
            Path wikiDir;
            try {
                wikiDir = resolveWikiDir(datasetId);
            } catch (IllegalArgumentException ignored) {
                return;
            }
            LocalFileStoreSupport.deleteQuietly(wikiDir);
            Path parent = wikiDir.getParent();
            if (parent != null
                    && parent.startsWith(knowledgeRoot)
                    && !parent.equals(knowledgeRoot)
                    && Files.isDirectory(parent)) {
                Path parentName = parent.getFileName();
                String nameStr = parentName == null ? "" : parentName.toString().toLowerCase(Locale.ROOT);
                if (!RESERVED_ROOT_DIRS.contains(nameStr) && isDirectoryEmpty(parent)) {
                    try {
                        Files.deleteIfExists(parent);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private WikiPage readPageFileLocked(Path file, String slug, WikiPageMeta meta) {
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            String expectedSha = meta == null ? null : meta.getContentSha256();
            WikiPage parsed = KnowledgeWikiMarkdownCodec.parsePageMarkdown(slug, raw, expectedSha);
            if (meta != null) {
                if (meta.isHumanEdited()) {
                    parsed.setHumanEdited(true);
                }
                if (isBlank(parsed.getSummary()) && !isBlank(meta.getSummary())) {
                    parsed.setSummary(meta.getSummary());
                }
                if ((parsed.getSourceDocIds() == null || parsed.getSourceDocIds().isEmpty())
                        && meta.getSourceDocIds() != null && !meta.getSourceDocIds().isEmpty()) {
                    parsed.setSourceDocIds(new ArrayList<String>(meta.getSourceDocIds()));
                }
                if (parsed.getUpdatedAt() == null && meta.getUpdatedAt() != null) {
                    parsed.setUpdatedAt(meta.getUpdatedAt());
                }
            }
            return parsed;
        } catch (IOException ignored) {
            return null;
        }
    }

    static void writeAtomicUtf8(Path target, String content) throws IOException {
        writeAtomicBytes(target, (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
    }

    static void writeAtomicBytes(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("Target path has no parent directory: " + target);
        }
        Files.createDirectories(parent);
        Path fileNamePath = target.getFileName();
        String baseName = fileNamePath == null ? "wiki" : fileNamePath.toString();
        Path tmp = parent.resolve("." + baseName + ".tmp-" + UUID.randomUUID().toString());
        try {
            Files.write(tmp, bytes == null ? new byte[0] : bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    static String validateSlug(String rawSlug) {
        if (isBlank(rawSlug)) {
            throw new IllegalArgumentException("Wiki page slug is required");
        }
        String trimmed = rawSlug.trim();
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")
                || ".".equals(trimmed) || trimmed.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid wiki page slug: " + rawSlug);
        }
        return trimmed;
    }

    private static boolean isDirectoryEmpty(Path dir) {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            return !stream.iterator().hasNext();
        } catch (IOException ignored) {
            return false;
        }
    }

    private static String stripMdExtension(String fileName) {
        if (fileName == null) {
            return null;
        }
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".md")) {
            return fileName.substring(0, fileName.length() - 3);
        }
        return fileName;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
