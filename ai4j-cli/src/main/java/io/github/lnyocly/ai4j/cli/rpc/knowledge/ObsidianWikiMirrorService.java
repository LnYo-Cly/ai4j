package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiMarkdownCodec;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPageMeta;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceCitation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Sentinel-guarded bidirectional Obsidian mirror for a managed Knowledge Wiki.
 *
 * <p><strong>Hard Safety Boundaries</strong>:</p>
 * <ul>
 *   <li>Refuses any target path inside or equal to {@code .obsidian}, {@code .trash}, or {@code .git}.</li>
 *   <li>Refuses any Obsidian Vault root directory (any directory containing a {@code .obsidian/} subdirectory).</li>
 *   <li>Refuses writing into a non-empty directory that lacks the {@code .ai4j-wiki-managed} sentinel file.</li>
 *   <li>Reads back external human edits by SHA-256 comparison and marks {@code humanEdited=true}
 *       BEFORE any recompile or push so human prose is never silently overwritten.</li>
 * </ul>
 */
public final class ObsidianWikiMirrorService {

    public static final String SENTINEL_FILE = ".ai4j-wiki-managed";

    public Path validateMirrorDirectory(String rawMirrorDir, boolean createIfMissing) throws IOException {
        if (isBlank(rawMirrorDir)) {
            throw new IllegalArgumentException("wikiMirrorDir is required");
        }
        Path target = Paths.get(rawMirrorDir.trim()).toAbsolutePath().normalize();

        for (Path segment : target) {
            String name = segment.toString().toLowerCase(Locale.ROOT);
            if (".obsidian".equals(name) || ".trash".equals(name) || ".git".equals(name)) {
                throw new IllegalArgumentException(
                        "Refusing to mirror Wiki inside protected directory (" + segment + "): " + target);
            }
        }

        if (Files.exists(target) && !Files.isDirectory(target)) {
            throw new IllegalArgumentException("wikiMirrorDir must be a directory, not a file: " + target);
        }

        if (Files.isDirectory(target.resolve(".obsidian"))) {
            throw new IllegalArgumentException(
                    "Refusing to mirror Wiki directly into an Obsidian Vault root (contains .obsidian/). "
                            + "Choose a dedicated subdirectory (for example, <vault>/AI4J-Wiki) instead: " + target);
        }

        Path sentinel = target.resolve(SENTINEL_FILE);
        if (Files.isDirectory(target)) {
            boolean hasSentinel = Files.isRegularFile(sentinel);
            if (!hasSentinel && !isDirectoryEmpty(target)) {
                throw new IllegalArgumentException(
                        "Refusing to mirror Wiki into non-empty unmanaged directory without " + SENTINEL_FILE
                                + " sentinel: " + target);
            }
            if (!hasSentinel && createIfMissing) {
                writeSentinel(sentinel, null);
            }
        } else if (createIfMissing) {
            Files.createDirectories(target);
            writeSentinel(sentinel, null);
        }
        return target;
    }

    /**
     * Scans the Obsidian mirror directory for external human edits by comparing SHA-256 against
     * the last compiled hash. Any modified or newly added Markdown page is imported into the
     * returned working copy with {@code humanEdited=true}.
     */
    public PullOutcome pullHumanEdits(String rawMirrorDir,
                                      WikiManifest manifest,
                                      Map<String, WikiPage> managedPages) throws IOException {
        Map<String, WikiPage> merged = new LinkedHashMap<String, WikiPage>();
        if (managedPages != null) {
            for (Map.Entry<String, WikiPage> entry : managedPages.entrySet()) {
                if (entry.getValue() != null) {
                    merged.put(entry.getKey(), entry.getValue().toBuilder().build());
                }
            }
        }
        if (isBlank(rawMirrorDir)) {
            return new PullOutcome(merged, Collections.<String>emptyList(), false);
        }
        Path mirrorDir = validateMirrorDirectory(rawMirrorDir, false);
        if (!Files.isDirectory(mirrorDir)) {
            return new PullOutcome(merged, Collections.<String>emptyList(), false);
        }

        List<Path> mdFiles = collectMirrorMarkdownFiles(mirrorDir);
        List<String> pulledSlugs = new ArrayList<String>();
        long now = System.currentTimeMillis();

        for (Path mdFile : mdFiles) {
            String fileName = mdFile.getFileName().toString();
            if (KnowledgeWikiStore.INDEX_FILE_NAME.equalsIgnoreCase(fileName) || fileName.startsWith(".")) {
                continue;
            }
            String slug = stripMdExtension(fileName);
            if (isBlank(slug)) {
                continue;
            }
            String raw = new String(Files.readAllBytes(mdFile), StandardCharsets.UTF_8);
            String actualSha = KnowledgeWikiMarkdownCodec.sha256Hex(raw);

            WikiPage existing = merged.get(slug);
            WikiPageMeta meta = manifest == null ? null : manifest.findPage(slug);
            String expectedSha = meta != null && !isBlank(meta.getContentSha256())
                    ? meta.getContentSha256()
                    : (existing != null ? existing.getContentSha256() : null);

            if (existing != null) {
                String renderedExistingSha = KnowledgeWikiMarkdownCodec.sha256Hex(
                        KnowledgeWikiMarkdownCodec.renderPageMarkdown(existing));
                boolean matchesStored = !isBlank(expectedSha) && expectedSha.equalsIgnoreCase(actualSha);
                boolean matchesRendered = renderedExistingSha.equalsIgnoreCase(actualSha);
                if (!matchesStored && !matchesRendered) {
                    WikiPage imported = KnowledgeWikiMarkdownCodec.parsePageMarkdown(slug, raw, expectedSha);
                    imported.setHumanEdited(true);
                    imported.setUpdatedAt(Long.valueOf(now));
                    if ((imported.getSourceDocIds() == null || imported.getSourceDocIds().isEmpty())
                            && existing.getSourceDocIds() != null && !existing.getSourceDocIds().isEmpty()) {
                        imported.setSourceDocIds(new ArrayList<String>(existing.getSourceDocIds()));
                    }
                    if ((imported.getCitations() == null || imported.getCitations().isEmpty())
                            && existing.getCitations() != null && !existing.getCitations().isEmpty()) {
                        imported.setCitations(new ArrayList<WikiSourceCitation>(existing.getCitations()));
                    }
                    if (isBlank(imported.getSummary()) && !isBlank(existing.getSummary())) {
                        imported.setSummary(existing.getSummary());
                    }
                    String normalizedRendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(imported);
                    imported.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(normalizedRendered));
                    merged.put(slug, imported);
                    pulledSlugs.add(slug);
                }
            } else {
                String safeSlug = KnowledgeWikiMarkdownCodec.slugify(slug);
                WikiPage imported = KnowledgeWikiMarkdownCodec.parsePageMarkdown(safeSlug, raw, null);
                imported.setSlug(safeSlug);
                imported.setHumanEdited(true);
                imported.setUpdatedAt(Long.valueOf(now));
                String normalizedRendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(imported);
                imported.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(normalizedRendered));
                merged.put(safeSlug, imported);
                pulledSlugs.add(safeSlug);
            }
        }
        return new PullOutcome(merged, pulledSlugs, !pulledSlugs.isEmpty());
    }

    /**
     * Performs a complete bidirectional mirror sync:
     * <ol>
     *   <li>Validates {@code wikiMirrorDir} and ensures {@code .ai4j-wiki-managed} sentinel exists.</li>
     *   <li>Pulls external human edits first and marks them {@code humanEdited=true}.</li>
     *   <li>Rebuilds manifest + {@code INDEX.md} if human edits were pulled (bumping {@code wikiRevision}).</li>
     *   <li>Pushes managed {@code INDEX.md} and {@code pages/*.md} to the mirror directory atomically.</li>
     * </ol>
     */
    public MirrorSyncReport syncMirror(String datasetId,
                                       String datasetName,
                                       String rawMirrorDir,
                                       WikiManifest manifest,
                                       Map<String, WikiPage> managedPages,
                                       String indexMarkdown) throws IOException {
        Path mirrorDir = validateMirrorDirectory(rawMirrorDir, true);
        Path sentinel = mirrorDir.resolve(SENTINEL_FILE);
        writeSentinel(sentinel, datasetId);

        PullOutcome pulled = pullHumanEdits(rawMirrorDir, manifest, managedPages);
        Map<String, WikiPage> finalPages = pulled.pages;
        long now = System.currentTimeMillis();
        int currentRev = manifest == null ? 1 : Math.max(1, manifest.getWikiRevision());
        int nextRev = pulled.hasChanges ? (currentRev + 1) : currentRev;

        Map<String, String> sourceShas = manifest != null && manifest.getSourceSha256ByDocId() != null
                ? new LinkedHashMap<String, String>(manifest.getSourceSha256ByDocId())
                : new LinkedHashMap<String, String>();

        List<WikiPageMeta> pageMetas = new ArrayList<WikiPageMeta>(finalPages.size());
        for (WikiPage page : finalPages.values()) {
            if (page == null) {
                continue;
            }
            if (pulled.pulledHumanEdits.contains(page.getSlug())) {
                page.setWikiRevision(Integer.valueOf(nextRev));
            }
            String rendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(page);
            page.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(rendered));
            pageMetas.add(toPageMeta(page));
        }

        WikiManifest nextManifest = WikiManifest.builder()
                .schemaVersion(manifest == null ? 1 : manifest.getSchemaVersion())
                .datasetId(datasetId)
                .datasetName(isBlank(datasetName) ? datasetId : datasetName)
                .wikiRevision(nextRev)
                .compiledAt(Long.valueOf(manifest != null && manifest.getCompiledAt() != null && !pulled.hasChanges
                        ? manifest.getCompiledAt().longValue() : now))
                .sourceSha256ByDocId(sourceShas)
                .pages(pageMetas)
                .build();

        String nextIndex = pulled.hasChanges || isBlank(indexMarkdown)
                ? KnowledgeWikiMarkdownCodec.renderIndexMarkdown(datasetId, datasetName, nextManifest, finalPages.values())
                : indexMarkdown;

        List<String> pushedPages = pushPagesToMirror(mirrorDir, finalPages, nextIndex);

        MirrorSyncReport report = new MirrorSyncReport();
        report.datasetId = datasetId;
        report.mirrorDir = mirrorDir.toString();
        report.sentinelPath = sentinel.toString();
        report.pulledHumanEdits = pulled.pulledHumanEdits;
        report.pushedPages = pushedPages;
        report.wikiRevision = nextRev;
        report.managedStoreUpdated = pulled.hasChanges;
        report.updatedManifest = nextManifest;
        report.updatedPages = finalPages;
        report.updatedIndexMarkdown = nextIndex;
        return report;
    }

    public List<String> pushOnly(String datasetId,
                                 String rawMirrorDir,
                                 Map<String, WikiPage> pages,
                                 String indexMarkdown) throws IOException {
        Path mirrorDir = validateMirrorDirectory(rawMirrorDir, true);
        writeSentinel(mirrorDir.resolve(SENTINEL_FILE), datasetId);
        return pushPagesToMirror(mirrorDir, pages, indexMarkdown);
    }

    private List<String> pushPagesToMirror(Path mirrorDir,
                                           Map<String, WikiPage> pages,
                                           String indexMarkdown) throws IOException {
        Path pagesDir = mirrorDir.resolve(KnowledgeWikiStore.PAGES_DIR_NAME);
        Files.createDirectories(pagesDir);

        List<String> pushed = new ArrayList<String>();
        Set<String> keepFiles = new LinkedHashSet<String>();
        if (pages != null) {
            for (WikiPage page : pages.values()) {
                if (page == null || isBlank(page.getSlug())) {
                    continue;
                }
                String slug = KnowledgeWikiStore.validateSlug(page.getSlug());
                String rendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(page);
                page.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(rendered));
                Path target = pagesDir.resolve(slug + ".md").normalize();
                if (!target.startsWith(pagesDir)) {
                    throw new IllegalArgumentException("Invalid slug for mirror export: " + slug);
                }
                KnowledgeWikiStore.writeAtomicUtf8(target, rendered);
                keepFiles.add(target.getFileName().toString());
                pushed.add(slug);
            }
        }

        KnowledgeWikiStore.writeAtomicUtf8(
                mirrorDir.resolve(KnowledgeWikiStore.INDEX_FILE_NAME),
                indexMarkdown == null ? "" : indexMarkdown);
        return pushed;
    }

    private static List<Path> collectMirrorMarkdownFiles(Path mirrorDir) {
        List<Path> out = new ArrayList<Path>();
        Path pagesDir = mirrorDir.resolve(KnowledgeWikiStore.PAGES_DIR_NAME);
        if (Files.isDirectory(pagesDir)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(pagesDir, "*.md")) {
                for (Path p : stream) {
                    if (Files.isRegularFile(p)) {
                        out.add(p);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        try (DirectoryStream<Path> rootStream = Files.newDirectoryStream(mirrorDir, "*.md")) {
            for (Path p : rootStream) {
                if (Files.isRegularFile(p)) {
                    String name = p.getFileName().toString();
                    if (!KnowledgeWikiStore.INDEX_FILE_NAME.equalsIgnoreCase(name)) {
                        out.add(p);
                    }
                }
            }
        } catch (IOException ignored) {
        }
        Collections.sort(out);
        return out;
    }

    private static void writeSentinel(Path sentinel, String datasetId) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# Managed by AI4J Studio Knowledge Wiki Mirror\n");
        if (!isBlank(datasetId)) {
            sb.append("datasetId=").append(datasetId.trim()).append('\n');
        }
        sb.append("updatedAt=").append(Instant.now().toString()).append('\n');
        KnowledgeWikiStore.writeAtomicUtf8(sentinel, sb.toString());
    }

    private static boolean isDirectoryEmpty(Path dir) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            return !stream.iterator().hasNext();
        }
    }

    static WikiPageMeta toPageMeta(WikiPage page) {
        return WikiPageMeta.builder()
                .slug(page.getSlug())
                .title(page.getTitle())
                .aliases(page.getAliases() == null ? Collections.<String>emptyList() : new ArrayList<String>(page.getAliases()))
                .tags(page.getTags() == null ? Collections.<String>emptyList() : new ArrayList<String>(page.getTags()))
                .summary(page.getSummary())
                .outboundLinks(page.getOutboundLinks() == null
                        ? Collections.<String>emptyList() : new ArrayList<String>(page.getOutboundLinks()))
                .sourceDocIds(page.getSourceDocIds() == null
                        ? Collections.<String>emptyList() : new ArrayList<String>(page.getSourceDocIds()))
                .humanEdited(page.isHumanEdited())
                .contentSha256(page.getContentSha256())
                .updatedAt(page.getUpdatedAt())
                .conflictCount(page.getConflicts() == null ? 0 : page.getConflicts().size())
                .build();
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

    public static final class PullOutcome {
        public final Map<String, WikiPage> pages;
        public final List<String> pulledHumanEdits;
        public final boolean hasChanges;

        public PullOutcome(Map<String, WikiPage> pages, List<String> pulledHumanEdits, boolean hasChanges) {
            this.pages = pages;
            this.pulledHumanEdits = pulledHumanEdits;
            this.hasChanges = hasChanges;
        }
    }

    public static final class MirrorSyncReport {
        public String datasetId;
        public String mirrorDir;
        public String sentinelPath;
        public List<String> pulledHumanEdits = new ArrayList<String>();
        public List<String> pushedPages = new ArrayList<String>();
        public int wikiRevision;
        public boolean managedStoreUpdated;
        public transient WikiManifest updatedManifest;
        public transient Map<String, WikiPage> updatedPages;
        public transient String updatedIndexMarkdown;
    }
}
