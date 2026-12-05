package io.github.lnyocly.ai4j.rag.wiki;

import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.CompilePhase;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileProgress;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileRequest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPageMeta;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceCitation;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceDoc;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Package-private helper utilities for {@link KnowledgeWikiCompiler}: batching, structural
 * summaries, manifest construction, {@code humanEdited} protection, and Distill candidate matching.
 */
final class KnowledgeWikiCompileSupport {

    private KnowledgeWikiCompileSupport() {
    }

    static WikiPage finalizeCompiledPage(WikiPage page, int revision, long now) {
        WikiPage copy = page.toBuilder()
                .humanEdited(false)
                .wikiRevision(Integer.valueOf(revision))
                .updatedAt(Long.valueOf(now))
                .build();
        String rendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(copy);
        copy.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(rendered));
        return copy;
    }

    static WikiPage mergeCompiledPage(WikiPage current, WikiPage incoming, int revision, long now) {
        WikiPage merged = current.toBuilder()
                .title(firstNonBlank(incoming.getTitle(), current.getTitle()))
                .aliases(mergeUniqueStrings(current.getAliases(), incoming.getAliases()))
                .tags(mergeUniqueStrings(current.getTags(), incoming.getTags()))
                .summary(firstNonBlank(incoming.getSummary(), current.getSummary()))
                .markdownBody(firstNonBlank(incoming.getMarkdownBody(), current.getMarkdownBody()))
                .outboundLinks(mergeUniqueStrings(current.getOutboundLinks(), incoming.getOutboundLinks()))
                .citations(mergeCitations(current.getCitations(), incoming.getCitations()))
                .sourceDocIds(mergeUniqueStrings(current.getSourceDocIds(), incoming.getSourceDocIds()))
                .conflicts(mergeUniqueStrings(current.getConflicts(), incoming.getConflicts()))
                .humanEdited(false)
                .wikiRevision(Integer.valueOf(revision))
                .updatedAt(Long.valueOf(now))
                .build();
        String rendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(merged);
        merged.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(rendered));
        return merged;
    }

    static boolean isEffectivelyHumanEdited(WikiPage current, WikiManifest existing) {
        if (current == null) {
            return false;
        }
        if (current.isHumanEdited()) {
            return true;
        }
        if (existing == null || isBlank(current.getSlug()) || isBlank(current.getContentSha256())) {
            return false;
        }
        WikiPageMeta meta = existing.findPage(current.getSlug());
        if (meta == null) {
            return false;
        }
        if (meta.isHumanEdited()) {
            return true;
        }
        return !isBlank(meta.getContentSha256())
                && !meta.getContentSha256().trim().equalsIgnoreCase(current.getContentSha256().trim());
    }

    static WikiPage preserveHumanEditedPage(WikiPage current, WikiPage incoming, int revision, long now) {
        String updatedBody = KnowledgeWikiMarkdownCodec.appendNonDestructiveProposal(
                current.getMarkdownBody(),
                incoming.getMarkdownBody(),
                incoming.getConflicts(),
                revision);
        return current.toBuilder()
                .markdownBody(updatedBody)
                .outboundLinks(mergeUniqueStrings(current.getOutboundLinks(), incoming.getOutboundLinks()))
                .citations(mergeCitations(current.getCitations(), incoming.getCitations()))
                .sourceDocIds(mergeUniqueStrings(current.getSourceDocIds(), incoming.getSourceDocIds()))
                .conflicts(mergeUniqueStrings(current.getConflicts(), incoming.getConflicts()))
                .humanEdited(true)
                .updatedAt(Long.valueOf(now))
                .build();
    }

    static WikiCompileResult buildCancelledResult(WikiCompileRequest req,
                                                  WikiManifest existing,
                                                  Map<String, WikiPage> workingPages,
                                                  Map<String, String> sourceShaMap,
                                                  int processedDocs,
                                                  int skippedDocs,
                                                  int createdPages,
                                                  int updatedPages,
                                                  int preservedHumanPages,
                                                  Consumer<WikiCompileProgress> progressSink) {
        int rev = existing == null ? 0 : existing.getWikiRevision();
        long now = System.currentTimeMillis();
        WikiManifest manifest = buildManifest(
                req.getDatasetId(), req.getDatasetName(), rev, now, sourceShaMap, workingPages);
        String indexMd = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                req.getDatasetId(), req.getDatasetName(), manifest, workingPages.values());
        int totalDocs = req.getSources() == null ? 0 : req.getSources().size();
        emitProgress(progressSink, WikiCompileProgress.builder()
                .phase(CompilePhase.CANCELLED)
                .processedDocs(processedDocs)
                .totalDocs(totalDocs)
                .skippedDocs(skippedDocs)
                .compiledPages(workingPages.size())
                .preservedHumanPages(preservedHumanPages)
                .message("Wiki compilation cancelled.")
                .progressPercent(totalDocs == 0 ? 0 : ((skippedDocs + processedDocs) * 100) / Math.max(1, totalDocs))
                .build());
        return WikiCompileResult.builder()
                .manifest(manifest)
                .pages(workingPages)
                .indexMarkdown(indexMd)
                .processedDocCount(processedDocs)
                .skippedDocCount(skippedDocs)
                .createdPageCount(createdPages)
                .updatedPageCount(updatedPages)
                .preservedHumanPageCount(preservedHumanPages)
                .cancelled(true)
                .warnings(Collections.singletonList("Compilation cancelled before completion."))
                .build();
    }

    static WikiManifest buildManifest(String datasetId,
                                      String datasetName,
                                      int wikiRevision,
                                      long compiledAt,
                                      Map<String, String> sourceShaMap,
                                      Map<String, WikiPage> pages) {
        List<WikiPageMeta> metas = new ArrayList<WikiPageMeta>(pages.size());
        for (WikiPage page : pages.values()) {
            if (page == null || isBlank(page.getSlug())) {
                continue;
            }
            metas.add(WikiPageMeta.builder()
                    .slug(page.getSlug())
                    .title(page.getTitle())
                    .aliases(page.getAliases() == null ? Collections.<String>emptyList() : new ArrayList<String>(page.getAliases()))
                    .tags(page.getTags() == null ? Collections.<String>emptyList() : new ArrayList<String>(page.getTags()))
                    .summary(page.getSummary())
                    .outboundLinks(page.getOutboundLinks() == null ? Collections.<String>emptyList() : new ArrayList<String>(page.getOutboundLinks()))
                    .sourceDocIds(page.getSourceDocIds() == null ? Collections.<String>emptyList() : new ArrayList<String>(page.getSourceDocIds()))
                    .humanEdited(page.isHumanEdited())
                    .contentSha256(page.getContentSha256())
                    .updatedAt(page.getUpdatedAt())
                    .conflictCount(page.getConflicts() == null ? 0 : page.getConflicts().size())
                    .build());
        }
        return WikiManifest.builder()
                .schemaVersion(KnowledgeWikiModels.CURRENT_SCHEMA_VERSION)
                .datasetId(datasetId)
                .datasetName(datasetName)
                .wikiRevision(wikiRevision)
                .compiledAt(Long.valueOf(compiledAt))
                .sourceSha256ByDocId(new LinkedHashMap<String, String>(sourceShaMap))
                .pages(metas)
                .build();
    }

    static WikiPage findMatchingPage(Map<String, WikiPage> pages, KnowledgeCandidate candidate) {
        if (pages == null || pages.isEmpty() || candidate == null) {
            return null;
        }
        List<String> keys = new ArrayList<String>();
        if (candidate.getApplicabilityEntities() != null) {
            keys.addAll(candidate.getApplicabilityEntities());
        }
        for (String entity : keys) {
            if (isBlank(entity)) {
                continue;
            }
            String lower = entity.trim().toLowerCase(Locale.ROOT);
            String slugified = KnowledgeWikiMarkdownCodec.slugify(entity);
            for (WikiPage page : pages.values()) {
                if (page == null) {
                    continue;
                }
                if (slugified.equalsIgnoreCase(page.getSlug())
                        || (page.getTitle() != null && lower.equals(page.getTitle().trim().toLowerCase(Locale.ROOT)))) {
                    return page;
                }
                if (page.getAliases() != null) {
                    for (String alias : page.getAliases()) {
                        if (alias != null && lower.equals(alias.trim().toLowerCase(Locale.ROOT))) {
                            return page;
                        }
                    }
                }
            }
        }
        return null;
    }

    static String formatDistilledEntry(KnowledgeCandidate candidate, long now) {
        StringBuilder sb = new StringBuilder();
        String question = isBlank(candidate.getQuestion()) ? "Distilled Knowledge Entry" : candidate.getQuestion().trim();
        String answer = isBlank(candidate.getCanonicalAnswer()) ? "" : candidate.getCanonicalAnswer().trim();
        sb.append("### ").append(question).append("\n\n");
        if (!answer.isEmpty()) {
            sb.append(answer).append("\n\n");
        }
        sb.append("- **Layer**: ").append(candidate.getLayer() == null ? "VERIFIED_QA" : candidate.getLayer().name());
        if (!isBlank(candidate.getApprovedBy())) {
            sb.append(" | **Approved by**: `").append(candidate.getApprovedBy().trim()).append('`');
        }
        if (!isBlank(candidate.getCandidateId())) {
            sb.append(" | **Candidate**: `").append(candidate.getCandidateId().trim()).append('`');
        }
        sb.append(" | **Merged at**: `").append(Instant.ofEpochMilli(now).toString()).append('`');
        return sb.toString();
    }

    static String resolveDistillTitle(KnowledgeCandidate candidate) {
        if (candidate.getApplicabilityEntities() != null) {
            for (String entity : candidate.getApplicabilityEntities()) {
                if (!isBlank(entity)) {
                    return entity.trim();
                }
            }
        }
        if (!isBlank(candidate.getQuestion())) {
            return singleLine(candidate.getQuestion(), 60);
        }
        return "Distilled Knowledge";
    }

    static List<List<WikiSourceDoc>> partitionBatches(List<WikiSourceDoc> docs, int maxBatchChars) {
        if (docs == null || docs.isEmpty()) {
            return Collections.emptyList();
        }
        int limit = Math.max(1000, maxBatchChars);
        List<List<WikiSourceDoc>> batches = new ArrayList<List<WikiSourceDoc>>();
        List<WikiSourceDoc> current = new ArrayList<WikiSourceDoc>();
        int currentChars = 0;
        for (WikiSourceDoc doc : docs) {
            int docLen = doc.getContent() == null ? 0 : doc.getContent().length();
            if (!current.isEmpty() && currentChars + docLen > limit) {
                batches.add(current);
                current = new ArrayList<WikiSourceDoc>();
                currentChars = 0;
            }
            current.add(doc);
            currentChars += docLen;
        }
        if (!current.isEmpty()) {
            batches.add(current);
        }
        return batches;
    }

    static String buildStructuralSummary(String title, ObsidianMarkdownParser.ParsedDocument parsed) {
        if (parsed != null && parsed.getHeadings() != null && !parsed.getHeadings().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (ObsidianMarkdownParser.Heading h : parsed.getHeadings()) {
                if (h == null || isBlank(h.getText()) || h.getText().trim().equalsIgnoreCase(title)) {
                    continue;
                }
                if (count > 0) {
                    sb.append(" / ");
                }
                sb.append(h.getText().trim());
                if (++count >= 4) {
                    break;
                }
            }
            if (sb.length() > 0) {
                return "Outline: " + sb.toString();
            }
        }
        if (parsed != null && !isBlank(parsed.getBodyWithoutFrontmatter())) {
            return singleLine(parsed.getBodyWithoutFrontmatter(), 140);
        }
        return title;
    }

    static String buildStructuralBody(ObsidianMarkdownParser.ParsedDocument parsed, List<String> outbound) {
        StringBuilder sb = new StringBuilder();
        if (parsed != null && parsed.getHeadings() != null && !parsed.getHeadings().isEmpty()) {
            sb.append("## Outline\n\n");
            for (ObsidianMarkdownParser.Heading h : parsed.getHeadings()) {
                if (h == null || isBlank(h.getText())) {
                    continue;
                }
                for (int i = 1; i < h.getLevel(); i++) {
                    sb.append("  ");
                }
                sb.append("- ").append(h.getText().trim()).append(" [S1]\n");
            }
        }
        if (outbound != null && !outbound.isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("## Linked Pages\n\n");
            for (String link : outbound) {
                sb.append("- [[").append(link).append("]]\n");
            }
        }
        if (sb.length() == 0 && parsed != null && !isBlank(parsed.getBodyWithoutFrontmatter())) {
            sb.append(singleLine(parsed.getBodyWithoutFrontmatter(), 300)).append(" [S1]\n");
        }
        return sb.toString().trim();
    }

    static Map<String, WikiPage> copyPages(Map<String, WikiPage> existingPages) {
        Map<String, WikiPage> copy = new LinkedHashMap<String, WikiPage>();
        if (existingPages != null) {
            for (Map.Entry<String, WikiPage> entry : existingPages.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.put(entry.getKey(), entry.getValue().toBuilder().build());
                }
            }
        }
        return copy;
    }

    static List<WikiSourceCitation> mergeCitations(List<WikiSourceCitation> left, List<WikiSourceCitation> right) {
        Map<String, WikiSourceCitation> merged = new LinkedHashMap<String, WikiSourceCitation>();
        if (left != null) {
            for (WikiSourceCitation c : left) {
                if (c != null) {
                    merged.put(firstNonBlank(c.getDocumentId(), c.getSourceName(), c.getCitationId()), c);
                }
            }
        }
        if (right != null) {
            for (WikiSourceCitation c : right) {
                if (c != null) {
                    merged.put(firstNonBlank(c.getDocumentId(), c.getSourceName(), c.getCitationId()), c);
                }
            }
        }
        List<WikiSourceCitation> result = new ArrayList<WikiSourceCitation>(merged.size());
        int seq = 1;
        for (WikiSourceCitation c : merged.values()) {
            result.add(c.toBuilder().citationId("S" + (seq++)).build());
        }
        return result;
    }

    static List<String> mergeUniqueStrings(List<String> first, List<String> second) {
        Set<String> set = new LinkedHashSet<String>();
        if (first != null) {
            for (String s : first) {
                if (!isBlank(s)) {
                    set.add(s.trim());
                }
            }
        }
        if (second != null) {
            for (String s : second) {
                if (!isBlank(s)) {
                    set.add(s.trim());
                }
            }
        }
        return new ArrayList<String>(set);
    }

    static String uniqueSlug(String candidate, String docId, Map<String, WikiPage> existing) {
        if (!existing.containsKey(candidate)) {
            return candidate;
        }
        String suffix = KnowledgeWikiMarkdownCodec.sha256Hex(docId).substring(0, 6);
        String withSuffix = candidate + "-" + suffix;
        int counter = 2;
        while (existing.containsKey(withSuffix)) {
            withSuffix = candidate + "-" + suffix + "-" + counter++;
        }
        return withSuffix;
    }

    static String resolveDocId(WikiSourceDoc doc, int index) {
        return firstNonBlank(doc.getDocumentId(), doc.getSourcePath(), doc.getSourceName(), "doc-" + (index + 1));
    }

    static String resolveSourceSha(WikiSourceDoc doc) {
        if (!isBlank(doc.getContentSha256())) {
            return doc.getContentSha256().trim().toLowerCase(Locale.ROOT);
        }
        return KnowledgeWikiMarkdownCodec.sha256Hex(doc.getContent());
    }

    static String stripExtension(String name) {
        if (isBlank(name)) {
            return null;
        }
        String trimmed = name.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < trimmed.length()) {
            trimmed = trimmed.substring(slash + 1);
        }
        int dot = trimmed.lastIndexOf('.');
        return dot > 0 ? trimmed.substring(0, dot) : trimmed;
    }

    static void emitProgress(Consumer<WikiCompileProgress> sink, WikiCompileProgress progress) {
        if (sink != null && progress != null) {
            sink.accept(progress);
        }
    }

    static boolean isCancelled(AtomicBoolean cancelled) {
        return cancelled != null && cancelled.get();
    }

    static String singleLine(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String collapsed = text.replaceAll("\\s+", " ").trim();
        if (collapsed.length() <= maxChars) {
            return collapsed;
        }
        return collapsed.substring(0, Math.max(0, maxChars - 3)).trim() + "...";
    }

    static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return "";
    }

    static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
