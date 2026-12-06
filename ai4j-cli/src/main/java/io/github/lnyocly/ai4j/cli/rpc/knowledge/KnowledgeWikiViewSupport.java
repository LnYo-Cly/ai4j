package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiMarkdownCodec;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPageMeta;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceDoc;
import io.github.lnyocly.ai4j.rag.wiki.WikiGraphNavigator;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure helper methods for {@link KnowledgeWikiService}: source document collection, total character
 * &amp; starter-question aggregation, small-corpus {@code DIRECT_CONTEXT} digest assembly, manifest
 * rebuilding, and Wiki page summary/detail projection.
 */
final class KnowledgeWikiViewSupport {

    private KnowledgeWikiViewSupport() {
    }

    static List<WikiSourceDoc> collectSourceDocs(KnowledgeBaseService knowledgeService,
                                                 KnowledgeDatasetModels.DatasetRecord rec) throws IOException {
        KnowledgeStorageContext.ScopeStores stores = knowledgeService.getStorage().storesFor(rec.scope);
        List<LocalFileDocumentChunkStore.DocumentSummary> summaries = stores.chunkStore.listDocuments(rec.id);
        List<WikiSourceDoc> out = new ArrayList<WikiSourceDoc>(summaries.size());
        for (LocalFileDocumentChunkStore.DocumentSummary s : summaries) {
            if (s == null || isBlank(s.getDocumentId())) {
                continue;
            }
            LocalFileDocumentChunkStore.StoredDocument doc = stores.chunkStore.getDocument(rec.id, s.getDocumentId());
            if (doc == null || isBlank(doc.getNormalizedContent())) {
                continue;
            }
            Map<String, Object> meta = doc.getMetadata();
            List<String> aliases = meta == null ? Collections.<String>emptyList() : toStringList(meta.get("aliases"));
            List<String> tags = meta == null ? Collections.<String>emptyList() : toStringList(meta.get("tags"));
            out.add(WikiSourceDoc.builder()
                    .documentId(doc.getDocumentId())
                    .sourceName(doc.getSourceName())
                    .sourcePath(doc.getSourcePath())
                    .title(doc.getTitle())
                    .content(doc.getNormalizedContent())
                    .contentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(doc.getNormalizedContent()))
                    .aliases(aliases)
                    .tags(tags)
                    .updatedAt(Long.valueOf(doc.getUpdatedAt()))
                    .build());
        }
        return out;
    }

    static long computeTotalChars(KnowledgeBaseService knowledgeService, KnowledgeDatasetModels.DatasetRecord rec) {
        KnowledgeStorageContext.ScopeStores stores = knowledgeService.getStorage().storesFor(rec.scope);
        long total = 0L;
        try {
            for (LocalFileDocumentChunkStore.DocumentSummary ds : stores.chunkStore.listDocuments(rec.id)) {
                if (ds == null) {
                    continue;
                }
                Map<String, Object> meta = ds.getMetadata();
                if (meta != null && meta.get("charLength") instanceof Number) {
                    total += Math.max(0L, ((Number) meta.get("charLength")).longValue());
                    continue;
                }
                LocalFileDocumentChunkStore.StoredDocument full = stores.chunkStore.getDocument(rec.id, ds.getDocumentId());
                if (full != null && full.getNormalizedContent() != null) {
                    total += full.getNormalizedContent().length();
                }
            }
        } catch (IOException ignored) {
        }
        return total;
    }

    static List<String> collectStarterQuestions(KnowledgeBaseService knowledgeService,
                                                KnowledgeDatasetModels.DatasetRecord rec,
                                                int maxCount) {
        KnowledgeStorageContext.ScopeStores stores = knowledgeService.getStorage().storesFor(rec.scope);
        Set<String> unique = new LinkedHashSet<String>();
        try {
            List<LocalFileDocumentChunkStore.DocumentSummary> docs = stores.chunkStore.listDocuments(rec.id);
            for (int i = 0; i < docs.size() && unique.size() < maxCount; i++) {
                LocalFileDocumentChunkStore.DocumentSummary ds = docs.get(i);
                if (ds == null) {
                    continue;
                }
                Map<String, Object> meta = ds.getMetadata();
                if (meta != null && meta.get("starterQuestions") != null) {
                    for (String q : toStringList(meta.get("starterQuestions"))) {
                        unique.add(q);
                        if (unique.size() >= maxCount) {
                            break;
                        }
                    }
                    continue;
                }
                if (i < 2) {
                    LocalFileDocumentChunkStore.StoredDocument full = stores.chunkStore.getDocument(rec.id, ds.getDocumentId());
                    if (full != null && !isBlank(full.getNormalizedContent())) {
                        for (String q : ObsidianMarkdownParser.suggestStarterQuestions(
                                full.getNormalizedContent(), firstNonBlank(full.getTitle(), full.getSourceName()), null)) {
                            unique.add(q);
                            if (unique.size() >= maxCount) {
                                break;
                            }
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return new ArrayList<String>(unique);
    }

    static String buildDirectContextDigest(KnowledgeBaseService knowledgeService,
                                           KnowledgeDatasetModels.DatasetRecord rec,
                                           int maxChars) {
        KnowledgeStorageContext.ScopeStores stores = knowledgeService.getStorage().storesFor(rec.scope);
        StringBuilder sb = new StringBuilder();
        try {
            for (LocalFileDocumentChunkStore.DocumentSummary ds : stores.chunkStore.listDocuments(rec.id)) {
                if (ds == null || sb.length() >= maxChars) {
                    break;
                }
                LocalFileDocumentChunkStore.StoredDocument full = stores.chunkStore.getDocument(rec.id, ds.getDocumentId());
                if (full == null || isBlank(full.getNormalizedContent())) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("\n\n---\n\n");
                }
                sb.append("## ").append(firstNonBlank(full.getTitle(), full.getSourceName(), full.getDocumentId())).append("\n\n");
                int remaining = maxChars - sb.length();
                if (remaining <= 0) {
                    break;
                }
                String text = full.getNormalizedContent().trim();
                sb.append(text.length() <= remaining ? text : text.substring(0, remaining));
            }
        } catch (IOException ignored) {
        }
        return sb.toString();
    }

    static WikiManifest rebuildManifest(KnowledgeDatasetModels.DatasetRecord rec,
                                        WikiManifest previous,
                                        int nextRevision,
                                        long now,
                                        Map<String, WikiPage> pages) {
        Map<String, String> sourceShas = previous != null && previous.getSourceSha256ByDocId() != null
                ? new LinkedHashMap<String, String>(previous.getSourceSha256ByDocId())
                : new LinkedHashMap<String, String>();
        List<WikiPageMeta> metas = new ArrayList<WikiPageMeta>(pages.size());
        for (WikiPage p : pages.values()) {
            if (p != null) {
                String rendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(p);
                p.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(rendered));
                metas.add(ObsidianWikiMirrorService.toPageMeta(p));
            }
        }
        return WikiManifest.builder()
                .datasetId(rec.id)
                .datasetName(rec.name)
                .wikiRevision(nextRevision)
                .compiledAt(Long.valueOf(now))
                .sourceSha256ByDocId(sourceShas)
                .pages(metas)
                .build();
    }

    static boolean hasPageBodyChanges(Map<String, WikiPage> prev, Map<String, WikiPage> next) {
        if (prev == null || next == null || prev.size() != next.size()) {
            return true;
        }
        for (Map.Entry<String, WikiPage> e : next.entrySet()) {
            WikiPage p = prev.get(e.getKey());
            WikiPage n = e.getValue();
            if (p == null || n == null) {
                return true;
            }
            String pt = p.getTitle() == null ? "" : p.getTitle();
            String nt = n.getTitle() == null ? "" : n.getTitle();
            if (!pt.equals(nt)) {
                return true;
            }
            WikiPage norm = KnowledgeWikiMarkdownCodec.parsePageMarkdown(
                    e.getKey(), KnowledgeWikiMarkdownCodec.renderPageMarkdown(n), null);
            String pb = p.getMarkdownBody() == null ? "" : p.getMarkdownBody();
            String nb = norm.getMarkdownBody() == null ? "" : norm.getMarkdownBody();
            if (!pb.equals(nb)) {
                return true;
            }
        }
        return false;
    }

    static List<Map<String, Object>> buildPageSummaryRows(Collection<WikiPage> pages, WikiGraphNavigator nav) {
        List<WikiPage> sorted = new ArrayList<WikiPage>();
        for (WikiPage p : pages) {
            if (p != null && !isBlank(p.getSlug())) {
                sorted.add(p);
            }
        }
        Collections.sort(sorted, new Comparator<WikiPage>() {
            @Override
            public int compare(WikiPage a, WikiPage b) {
                String ta = firstNonBlank(a.getTitle(), a.getSlug());
                String tb = firstNonBlank(b.getTitle(), b.getSlug());
                int cmp = ta.compareToIgnoreCase(tb);
                return cmp != 0 ? cmp : a.getSlug().compareTo(b.getSlug());
            }
        });
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(sorted.size());
        for (WikiPage p : sorted) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("slug", p.getSlug());
            row.put("title", p.getTitle());
            row.put("aliases", p.getAliases());
            row.put("tags", p.getTags());
            row.put("summary", p.getSummary());
            row.put("humanEdited", Boolean.valueOf(p.isHumanEdited()));
            row.put("conflictCount", Integer.valueOf(p.getConflicts() == null ? 0 : p.getConflicts().size()));
            row.put("outboundLinks", new ArrayList<String>(nav.outbound(p.getSlug())));
            row.put("backlinks", new ArrayList<String>(nav.backlinks(p.getSlug())));
            row.put("sourceDocIds", p.getSourceDocIds());
            row.put("updatedAt", p.getUpdatedAt());
            rows.add(row);
        }
        return rows;
    }

    static Map<String, Object> buildPageDetailMap(String datasetId,
                                                  int wikiRevision,
                                                  WikiPage page,
                                                  Map<String, WikiPage> allPages,
                                                  WikiGraphNavigator nav,
                                                  boolean includeNeighbors) {
        List<String> outbound = new ArrayList<String>(nav.outbound(page.getSlug()));
        List<String> backlinks = new ArrayList<String>(nav.backlinks(page.getSlug()));

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", datasetId);
        out.put("wikiRevision", Integer.valueOf(wikiRevision));
        out.put("slug", page.getSlug());
        out.put("title", page.getTitle());
        out.put("aliases", page.getAliases());
        out.put("tags", page.getTags());
        out.put("summary", page.getSummary());
        out.put("markdownBody", page.getMarkdownBody());
        out.put("renderedMarkdown", KnowledgeWikiMarkdownCodec.renderPageMarkdown(page));
        out.put("humanEdited", Boolean.valueOf(page.isHumanEdited()));
        out.put("conflicts", page.getConflicts());
        out.put("citations", page.getCitations());
        out.put("sourceDocIds", page.getSourceDocIds());
        out.put("outboundLinks", outbound);
        out.put("backlinks", backlinks);
        out.put("contentSha256", page.getContentSha256());
        out.put("updatedAt", page.getUpdatedAt());

        if (includeNeighbors) {
            List<Map<String, Object>> neighbors = new ArrayList<Map<String, Object>>();
            for (String neighborSlug : nav.neighbors(page.getSlug(), 1)) {
                Map<String, Object> n = new LinkedHashMap<String, Object>();
                n.put("slug", neighborSlug);
                WikiPage np = allPages.get(neighborSlug);
                n.put("title", np == null ? neighborSlug : np.getTitle());
                n.put("summary", np == null ? null : np.getSummary());
                boolean isOut = outbound.contains(neighborSlug);
                boolean isIn = backlinks.contains(neighborSlug);
                n.put("relation", isOut && isIn ? "bidirectional" : (isOut ? "outbound" : "backlink"));
                neighbors.add(n);
            }
            out.put("neighbors", neighbors);
        }
        return out;
    }

    static List<String> toStringList(Object raw) {
        if (raw == null) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                if (item != null && !isBlank(String.valueOf(item))) {
                    String s = String.valueOf(item).trim();
                    if (!out.contains(s)) {
                        out.add(s);
                    }
                }
            }
        } else if (raw instanceof String && !isBlank((String) raw)) {
            for (String part : ((String) raw).split(",")) {
                if (!isBlank(part) && !out.contains(part.trim())) {
                    out.add(part.trim());
                }
            }
        }
        return out;
    }

    static String firstNonBlank(String... vals) {
        if (vals == null) {
            return null;
        }
        for (String v : vals) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return null;
    }

    static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
