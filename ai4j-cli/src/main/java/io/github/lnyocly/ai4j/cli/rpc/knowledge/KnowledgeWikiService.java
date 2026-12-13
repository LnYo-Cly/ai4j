package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompiler;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiMarkdownCodec;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileEstimate;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileProgress;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileRequest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiDistillPatchResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPageMeta;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceCitation;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceDoc;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiStrategy;
import io.github.lnyocly.ai4j.rag.wiki.WikiGraphNavigator;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Coordinates managed Knowledge Wiki storage, zero-LLM structural indexing, SHA-256 incremental
 * LLM compilation with SSE progress &amp; cancellation, direct human page editing, Distill-to-Wiki
 * merging, and sentinel-guarded Obsidian bidirectional mirroring.
 */
public final class KnowledgeWikiService {

    private final KnowledgeBaseService knowledgeService;
    private final KnowledgeWikiStore store;
    private final ObsidianWikiMirrorService mirrorService;
    private final KnowledgeWikiCompiler compiler;
    private final ConcurrentHashMap<String, AtomicBoolean> activeCancels = new ConcurrentHashMap<String, AtomicBoolean>();
    private final Set<String> pendingAutoCompiles = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile ExecutorService autoCompileExecutor;

    public KnowledgeWikiService(final KnowledgeBaseService knowledgeService) {
        if (knowledgeService == null) {
            throw new IllegalArgumentException("knowledgeService is required");
        }
        this.knowledgeService = knowledgeService;
        this.store = new KnowledgeWikiStore(knowledgeService.getStorage(),
                new Function<String, KnowledgeDatasetModels.DatasetScope>() {
                    @Override
                    public KnowledgeDatasetModels.DatasetScope apply(String id) {
                        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(id);
                        return rec == null ? KnowledgeDatasetModels.DatasetScope.PERSONAL : rec.scope;
                    }
                });
        this.mirrorService = new ObsidianWikiMirrorService();
        this.compiler = new KnowledgeWikiCompiler();
    }

    public KnowledgeWikiStore getStore() {
        return store;
    }

    public void deleteDatasetArtifacts(KnowledgeDatasetModels.DatasetScope scope, String datasetId) {
        store.deleteDatasetArtifacts(scope, datasetId);
    }

    public ObsidianWikiMirrorService getMirrorService() {
        return mirrorService;
    }

    public int getCurrentWikiRevision(String datasetId) {
        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId);
        KnowledgeDatasetModels.DatasetScope scope = rec == null ? KnowledgeDatasetModels.DatasetScope.PERSONAL : rec.scope;
        WikiManifest manifest = store.loadManifest(scope, datasetId);
        return manifest == null ? 0 : Math.max(0, manifest.getWikiRevision());
    }

    public WikiViewSummary summarizeForView(KnowledgeDatasetModels.DatasetRecord rec, boolean embeddingReady) {
        WikiViewSummary summary = new WikiViewSummary();
        if (rec == null || rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            summary.recommendedStrategy = WikiStrategy.HYBRID_OR_BM25.name();
            summary.starterQuestions = Collections.emptyList();
            return summary;
        }
        summary.totalChars = KnowledgeWikiViewSupport.computeTotalChars(knowledgeService, rec);
        WikiManifest manifest = store.loadManifest(rec.scope, rec.id);
        summary.wikiPageCount = manifest == null || manifest.getPages() == null ? 0 : manifest.getPages().size();
        summary.wikiRevision = manifest == null ? 0 : Math.max(0, manifest.getWikiRevision());
        summary.hasWiki = summary.wikiPageCount > 0;
        summary.recommendedStrategy = WikiGraphNavigator
                .recommendStrategy(summary.totalChars, summary.hasWiki, embeddingReady).name();
        summary.starterQuestions = KnowledgeWikiViewSupport.collectStarterQuestions(knowledgeService, rec, 3);
        return summary;
    }

    public void onDatasetDocumentsChanged(String datasetId, boolean fromLinkedFolderSync) {
        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId);
        if (rec == null || rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return;
        }
        try {
            refreshStructuralWikiIfEligible(rec);
            if (fromLinkedFolderSync && rec.autoCompileWikiOnSync && !rec.readOnly && !closed.get()) {
                KnowledgeModelClientAdapter.ResolvedLlm llm = resolveWikiCompilerLlm();
                if (llm != null && llm.isAvailable()) {
                    scheduleAsyncAutoCompile(rec.id);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void scheduleAsyncAutoCompile(final String datasetId) {
        if (closed.get() || isBlank(datasetId) || !pendingAutoCompiles.add(datasetId)) return;
        ExecutorService exec = ensureAutoCompileExecutor();
        if (exec == null || exec.isShutdown()) { pendingAutoCompiles.remove(datasetId); return; }
        try {
            exec.submit(new Runnable() {
                @Override public void run() {
                    try { if (!closed.get()) compile(datasetId, true, null, null, null); } catch (Exception ignored) { } finally { pendingAutoCompiles.remove(datasetId); }
                }
            });
        } catch (RuntimeException ignored) { pendingAutoCompiles.remove(datasetId); }
    }

    private synchronized ExecutorService ensureAutoCompileExecutor() {
        if (closed.get()) return null;
        if (autoCompileExecutor == null) {
            autoCompileExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override public Thread newThread(Runnable r) { Thread t = new Thread(r, "ai4j-kb-wiki-autocompile"); t.setDaemon(true); return t; }
            });
        }
        return autoCompileExecutor;
    }

    public synchronized void shutdown() {
        closed.set(true);
        if (autoCompileExecutor != null) autoCompileExecutor.shutdownNow();
    }

    public Map<String, Object> getIndex(String datasetId) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireLocalDataset(datasetId);
        ensureStructuralIndexIfEmpty(rec);

        WikiManifest manifest = store.loadManifest(rec.scope, rec.id);
        Map<String, WikiPage> pages = store.loadAllPages(rec.scope, rec.id);
        String indexMd = store.loadIndexMarkdown(rec.scope, rec.id);
        if (isBlank(indexMd) && manifest != null) {
            indexMd = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(rec.id, rec.name, manifest, pages.values());
        }

        long totalChars = KnowledgeWikiViewSupport.computeTotalChars(knowledgeService, rec);
        boolean hasWiki = !pages.isEmpty();
        WikiStrategy strategy = WikiGraphNavigator.recommendStrategy(totalChars, hasWiki, isEmbeddingReady(rec));
        boolean obsidianVault = rec.obsidianVault
                || (!isBlank(rec.linkedFolderPath) && LinkedFolderScanner.isObsidianVault(Paths.get(rec.linkedFolderPath)));

        WikiGraphNavigator nav = WikiGraphNavigator.fromPages(pages.values());
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("datasetName", rec.name);
        out.put("hasWiki", Boolean.valueOf(hasWiki));
        out.put("wikiRevision", Integer.valueOf(manifest == null ? 0 : manifest.getWikiRevision()));
        out.put("pageCount", Integer.valueOf(pages.size()));
        out.put("totalChars", Long.valueOf(totalChars));
        out.put("recommendedStrategy", strategy.name());
        out.put("obsidianVault", Boolean.valueOf(obsidianVault));
        out.put("wikiMirrorDir", rec.wikiMirrorDir);
        out.put("starterQuestions", KnowledgeWikiViewSupport.collectStarterQuestions(knowledgeService, rec, 3));
        out.put("pages", KnowledgeWikiViewSupport.buildPageSummaryRows(pages.values(), nav));
        out.put("indexMarkdown", indexMd == null ? "" : indexMd);
        if (strategy == WikiStrategy.DIRECT_CONTEXT) {
            out.put("directContextDigest", KnowledgeWikiViewSupport.buildDirectContextDigest(
                    knowledgeService, rec, (int) WikiGraphNavigator.DIRECT_CONTEXT_CHAR_THRESHOLD));
        }
        return out;
    }

    public Map<String, Object> listPages(String datasetId) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireLocalDataset(datasetId);
        ensureStructuralIndexIfEmpty(rec);

        WikiManifest manifest = store.loadManifest(rec.scope, rec.id);
        Map<String, WikiPage> pages = store.loadAllPages(rec.scope, rec.id);
        WikiGraphNavigator nav = WikiGraphNavigator.fromPages(pages.values());

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("datasetName", rec.name);
        out.put("hasWiki", Boolean.valueOf(!pages.isEmpty()));
        out.put("wikiRevision", Integer.valueOf(manifest == null ? 0 : manifest.getWikiRevision()));
        out.put("pageCount", Integer.valueOf(pages.size()));
        out.put("pages", KnowledgeWikiViewSupport.buildPageSummaryRows(pages.values(), nav));
        return out;
    }

    public Map<String, Object> getPage(String datasetId, String slugOrAlias, boolean includeNeighbors) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireLocalDataset(datasetId);
        if (isBlank(slugOrAlias)) {
            throw new IllegalArgumentException("slug is required");
        }
        ensureStructuralIndexIfEmpty(rec);

        WikiManifest manifest = store.loadManifest(rec.scope, rec.id);
        Map<String, WikiPage> pages = store.loadAllPages(rec.scope, rec.id);
        if (pages.isEmpty()) {
            return null;
        }
        WikiGraphNavigator nav = WikiGraphNavigator.fromPages(pages.values());
        String resolvedSlug = nav.resolveNodeSlug(slugOrAlias.trim());
        WikiPage page = resolvedSlug == null ? pages.get(slugOrAlias.trim()) : pages.get(resolvedSlug);
        if (page == null) {
            return null;
        }
        return KnowledgeWikiViewSupport.buildPageDetailMap(
                rec.id, manifest == null ? 0 : manifest.getWikiRevision(), page, pages, nav, includeNeighbors);
    }

    public Map<String, Object> updatePage(String datasetId,
                                          String rawSlug,
                                          Map<String, Object> payload) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireWritableLocalDataset(datasetId);
        String slug = KnowledgeWikiStore.validateSlug(rawSlug);
        if (payload == null) {
            throw new IllegalArgumentException("Page update body is required");
        }
        ReentrantLock wLock = knowledgeService.getStorage().wikiLock(rec.scope, rec.id);
        wLock.lock();
        try {
            WikiManifest existingManifest = store.loadManifest(rec.scope, rec.id);
            Map<String, WikiPage> pages = store.loadAllPages(rec.scope, rec.id);
            Map<String, String> preferredFiles = Collections.emptyMap();
            if (!isBlank(rec.wikiMirrorDir)) {
                ObsidianWikiMirrorService.PullOutcome pulled = mirrorService.pullHumanEdits(rec.wikiMirrorDir, existingManifest, pages);
                pages = pulled.pages;
                preferredFiles = pulled.preferredFileBySlug;
            }

            WikiPage current = pages.get(slug);
            int nextRev = (existingManifest == null ? 0 : existingManifest.getWikiRevision()) + 1;
            long now = System.currentTimeMillis();

            WikiPage updated = buildUpdatedPage(slug, current, payload);
            updated.setHumanEdited(true);
            updated.setWikiRevision(Integer.valueOf(nextRev));
            updated.setUpdatedAt(Long.valueOf(now));
            updated.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(KnowledgeWikiMarkdownCodec.renderPageMarkdown(updated)));
            pages.put(slug, updated);

            WikiManifest nextManifest = KnowledgeWikiViewSupport.rebuildManifest(rec, existingManifest, nextRev, now, pages);
            String nextIndex = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(rec.id, rec.name, nextManifest, pages.values());
            store.saveWiki(rec.scope, rec.id, nextManifest, pages, nextIndex);
            if (!isBlank(rec.wikiMirrorDir)) {
                mirrorService.pushOnly(rec.id, rec.wikiMirrorDir, pages, nextIndex, preferredFiles);
            }

            WikiGraphNavigator nav = WikiGraphNavigator.fromPages(pages.values());
            return KnowledgeWikiViewSupport.buildPageDetailMap(rec.id, nextRev, updated, pages, nav, true);
        } finally {
            wLock.unlock();
        }
    }

    public Map<String, Object> estimateCompile(String datasetId, boolean incremental) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireLocalDataset(datasetId);
        List<WikiSourceDoc> sources = KnowledgeWikiViewSupport.collectSourceDocs(knowledgeService, rec);
        WikiCompileEstimate estimate = compiler.estimateCompile(sources, store.loadManifest(rec.scope, rec.id), incremental);
        KnowledgeModelClientAdapter.ResolvedLlm llm = resolveWikiCompilerLlm();

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("datasetId", rec.id);
        out.put("totalDocs", Integer.valueOf(estimate.getTotalDocs()));
        out.put("docsToProcess", Integer.valueOf(estimate.getDocsToProcess()));
        out.put("docsSkipped", Integer.valueOf(estimate.getDocsSkipped()));
        out.put("estimatedLlmCalls", Integer.valueOf(estimate.getEstimatedLlmCalls()));
        out.put("estimatedInputTokens", Long.valueOf(estimate.getEstimatedInputTokens()));
        out.put("estimatedOutputTokens", Long.valueOf(estimate.getEstimatedOutputTokens()));
        out.put("incremental", Boolean.valueOf(estimate.isIncremental()));
        out.put("totalSourceChars", Long.valueOf(estimate.getTotalSourceChars()));
        out.put("recommendedStrategy", estimate.getRecommendedStrategy() == null
                ? WikiStrategy.HYBRID_OR_BM25.name() : estimate.getRecommendedStrategy().name());
        out.put("compilerModel", llm == null ? null : llm.modelName);
        out.put("llmAvailable", Boolean.valueOf(llm != null && llm.isAvailable()));
        return out;
    }

    public void validateBeforeCompile(String datasetId) {
        requireWritableLocalDataset(datasetId);
        KnowledgeModelClientAdapter.ResolvedLlm llm = resolveWikiCompilerLlm();
        if (llm == null || !llm.isAvailable()) {
            throw new IllegalStateException(
                    "No active LLM model is configured for Wiki compilation. Configure a Chat Provider or ragModels.wikiCompilerModel first.");
        }
    }

    public Map<String, Object> compile(String datasetId,
                                       boolean incremental,
                                       String language,
                                       final Consumer<Map<String, Object>> progressSink,
                                       final AtomicBoolean externalCancelled) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireWritableLocalDataset(datasetId);
        KnowledgeModelClientAdapter.ResolvedLlm llm = resolveWikiCompilerLlm();
        if (llm == null || !llm.isAvailable()) {
            throw new IllegalStateException(
                    "No active LLM model is configured for Wiki compilation. Configure a Chat Provider or ragModels.wikiCompilerModel first.");
        }

        final String runId = "wiki-" + UUID.randomUUID().toString().substring(0, 8);
        final String cancelKey = cancelKey(rec.id, runId);
        final AtomicBoolean cancelFlag = externalCancelled != null ? externalCancelled : new AtomicBoolean(false);
        activeCancels.put(cancelKey, cancelFlag);

        ReentrantLock compileLock = knowledgeService.getStorage().wikiCompileLock(rec.scope, rec.id);
        ReentrantLock wLock = knowledgeService.getStorage().wikiLock(rec.scope, rec.id);
        compileLock.lock();
        try {
            WikiManifest existingManifest;
            Map<String, WikiPage> existingPages;
            Map<String, String> preferredFiles = Collections.emptyMap();
            int baselineRevision;
            wLock.lock();
            try {
                existingManifest = store.loadManifest(rec.scope, rec.id);
                existingPages = store.loadAllPages(rec.scope, rec.id);
                // Pull external Obsidian human edits BEFORE compiling so humanEdited=true is always honored
                if (!isBlank(rec.wikiMirrorDir)) {
                    ObsidianWikiMirrorService.PullOutcome pulled = mirrorService.pullHumanEdits(
                            rec.wikiMirrorDir, existingManifest, existingPages);
                    preferredFiles = pulled.preferredFileBySlug;
                    if (pulled.hasChanges) {
                        existingPages = pulled.pages;
                        int preRev = (existingManifest == null ? 0 : existingManifest.getWikiRevision()) + 1;
                        existingManifest = KnowledgeWikiViewSupport.rebuildManifest(
                                rec, existingManifest, preRev, System.currentTimeMillis(), existingPages);
                        String preIdx = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                                rec.id, rec.name, existingManifest, existingPages.values());
                        store.saveWiki(rec.scope, rec.id, existingManifest, existingPages, preIdx);
                    }
                }
                baselineRevision = existingManifest == null ? 0 : existingManifest.getWikiRevision();
            } finally {
                wLock.unlock();
            }

            List<WikiSourceDoc> sources = KnowledgeWikiViewSupport.collectSourceDocs(knowledgeService, rec);
            WikiCompileRequest req = WikiCompileRequest.builder()
                    .datasetId(rec.id)
                    .datasetName(rec.name)
                    .sources(sources)
                    .incremental(incremental)
                    .language(trimToNull(language))
                    .build();

            Consumer<WikiCompileProgress> adaptedProgress = progressSink == null ? null : new Consumer<WikiCompileProgress>() {
                @Override
                public void accept(WikiCompileProgress p) {
                    if (p == null) {
                        return;
                    }
                    Map<String, Object> ev = new LinkedHashMap<String, Object>();
                    ev.put("runId", runId);
                    ev.put("datasetId", rec.id);
                    ev.put("phase", p.getPhase() == null ? "SYNTHESIZING" : p.getPhase().name());
                    ev.put("processedDocs", Integer.valueOf(p.getProcessedDocs()));
                    ev.put("totalDocs", Integer.valueOf(p.getTotalDocs()));
                    ev.put("skippedDocs", Integer.valueOf(p.getSkippedDocs()));
                    ev.put("compiledPages", Integer.valueOf(p.getCompiledPages()));
                    ev.put("preservedHumanPages", Integer.valueOf(p.getPreservedHumanPages()));
                    ev.put("currentDocName", p.getCurrentDocName());
                    ev.put("message", p.getMessage());
                    ev.put("progressPercent", Integer.valueOf(p.getProgressPercent()));
                    progressSink.accept(ev);
                }
            };

            WikiCompileResult result = compiler.compile(
                    llm.modelClient, llm.modelName, req, existingManifest, existingPages, adaptedProgress, cancelFlag);

            boolean mirrorSynced = false;
            WikiManifest finalManifest = result.getManifest();
            Map<String, WikiPage> finalPages = result.getPages();
            String finalIndex = result.getIndexMarkdown();
            int preservedHumanCount = result.getPreservedHumanPageCount();
            if (!result.isCancelled() && finalManifest != null) {
                wLock.lock();
                try {
                    WikiManifest latestManifest = store.loadManifest(rec.scope, rec.id);
                    Map<String, WikiPage> latestPages = store.loadAllPages(rec.scope, rec.id);
                    int latestRev = latestManifest == null ? 0 : latestManifest.getWikiRevision();
                    if (latestRev > baselineRevision && latestPages != null) {
                        Map<String, WikiPage> merged = new LinkedHashMap<String, WikiPage>();
                        if (finalPages != null) {
                            merged.putAll(finalPages);
                        }
                        int mergedHuman = 0;
                        for (Map.Entry<String, WikiPage> e : latestPages.entrySet()) {
                            WikiPage p = e.getValue();
                            if (p != null && p.isHumanEdited()) {
                                merged.put(e.getKey(), p);
                                mergedHuman++;
                            }
                        }
                        int bumpedRev = Math.max(finalManifest.getWikiRevision(), latestRev + 1);
                        finalPages = merged;
                        finalManifest = KnowledgeWikiViewSupport.rebuildManifest(
                                rec, finalManifest, bumpedRev, System.currentTimeMillis(), finalPages);
                        finalIndex = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                                rec.id, rec.name, finalManifest, finalPages.values());
                        preservedHumanCount = Math.max(preservedHumanCount, mergedHuman);
                    }
                    store.saveWiki(rec.scope, rec.id, finalManifest, finalPages, finalIndex);
                    if (!isBlank(rec.wikiMirrorDir)) {
                        mirrorService.pushOnly(rec.id, rec.wikiMirrorDir, finalPages, finalIndex, preferredFiles);
                        mirrorSynced = true;
                    }
                } finally {
                    wLock.unlock();
                }
            }

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("runId", runId);
            out.put("datasetId", rec.id);
            out.put("compilerModel", llm.modelName);
            out.put("wikiRevision", Integer.valueOf(finalManifest == null ? 0 : finalManifest.getWikiRevision()));
            out.put("pageCount", Integer.valueOf(finalPages == null ? 0 : finalPages.size()));
            out.put("processedDocCount", Integer.valueOf(result.getProcessedDocCount()));
            out.put("skippedDocCount", Integer.valueOf(result.getSkippedDocCount()));
            out.put("createdPageCount", Integer.valueOf(result.getCreatedPageCount()));
            out.put("updatedPageCount", Integer.valueOf(result.getUpdatedPageCount()));
            out.put("preservedHumanPageCount", Integer.valueOf(preservedHumanCount));
            out.put("cancelled", Boolean.valueOf(result.isCancelled()));
            out.put("warnings", result.getWarnings());
            out.put("mirrorSynced", Boolean.valueOf(mirrorSynced));
            out.put("indexMarkdown", finalIndex);
            return out;
        } finally {
            compileLock.unlock();
            activeCancels.remove(cancelKey);
        }
    }

    public boolean cancel(String datasetId, String runId) {
        if (isBlank(datasetId) || isBlank(runId)) {
            return false;
        }
        AtomicBoolean flag = activeCancels.get(cancelKey(datasetId.trim(), runId.trim()));
        if (flag != null) {
            flag.set(true);
            return true;
        }
        return false;
    }

    public Map<String, Object> syncMirror(String datasetId, String optionalMirrorDir) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireWritableLocalDataset(datasetId);
        String effectiveMirrorDir = KnowledgeWikiViewSupport.firstNonBlank(optionalMirrorDir, rec.wikiMirrorDir);
        if (isBlank(effectiveMirrorDir)) {
            throw new IllegalArgumentException("wikiMirrorDir is not configured for dataset: " + rec.id);
        }
        mirrorService.validateMirrorDirectory(effectiveMirrorDir, true);
        if (!isBlank(optionalMirrorDir) && !optionalMirrorDir.trim().equals(rec.wikiMirrorDir)) {
            synchronized (knowledgeService.getRegistry().lock()) {
                rec.wikiMirrorDir = Paths.get(optionalMirrorDir.trim()).toAbsolutePath().normalize().toString();
                rec.updatedAt = System.currentTimeMillis();
                knowledgeService.getRegistry().saveLocked(rec.scope);
            }
            effectiveMirrorDir = rec.wikiMirrorDir;
        }

        ReentrantLock wLock = knowledgeService.getStorage().wikiLock(rec.scope, rec.id);
        wLock.lock();
        try {
            ensureStructuralIndexIfEmpty(rec);
            WikiManifest manifest = store.loadManifest(rec.scope, rec.id);
            Map<String, WikiPage> pages = store.loadAllPages(rec.scope, rec.id);
            String indexMd = store.loadIndexMarkdown(rec.scope, rec.id);

            ObsidianWikiMirrorService.MirrorSyncReport report = mirrorService.syncMirror(
                    rec.id, rec.name, effectiveMirrorDir, manifest, pages, indexMd);

            if (report.managedStoreUpdated || manifest == null) {
                store.saveWiki(rec.scope, rec.id, report.updatedManifest, report.updatedPages, report.updatedIndexMarkdown);
            }

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("datasetId", rec.id);
            out.put("mirrorDir", report.mirrorDir);
            out.put("sentinelPath", report.sentinelPath);
            out.put("pulledHumanEdits", report.pulledHumanEdits);
            out.put("pushedPages", report.pushedPages);
            out.put("wikiRevision", Integer.valueOf(report.wikiRevision));
            out.put("managedStoreUpdated", Boolean.valueOf(report.managedStoreUpdated));
            return out;
        } finally {
            wLock.unlock();
        }
    }

    public WikiDistillPatchResult applyDistillMerge(String datasetId,
                                                    List<KnowledgeCandidate> approvedCandidates) throws IOException {
        KnowledgeDatasetModels.DatasetRecord rec = requireWritableLocalDataset(datasetId);
        ReentrantLock wLock = knowledgeService.getStorage().wikiLock(rec.scope, rec.id);
        wLock.lock();
        try {
            WikiManifest manifest = store.loadManifest(rec.scope, rec.id);
            Map<String, WikiPage> pages = store.loadAllPages(rec.scope, rec.id);
            Map<String, String> preferredFiles = Collections.emptyMap();

            if (!isBlank(rec.wikiMirrorDir)) {
                ObsidianWikiMirrorService.PullOutcome pulled = mirrorService.pullHumanEdits(
                        rec.wikiMirrorDir, manifest, pages);
                preferredFiles = pulled.preferredFileBySlug;
                if (pulled.hasChanges) {
                    pages = pulled.pages;
                    int preRev = (manifest == null ? 0 : manifest.getWikiRevision()) + 1;
                    manifest = KnowledgeWikiViewSupport.rebuildManifest(
                            rec, manifest, preRev, System.currentTimeMillis(), pages);
                }
            }

            if (manifest == null) {
                manifest = WikiManifest.builder()
                        .datasetId(rec.id)
                        .datasetName(rec.name)
                        .wikiRevision(0)
                        .compiledAt(Long.valueOf(System.currentTimeMillis()))
                        .sourceSha256ByDocId(Collections.<String, String>emptyMap())
                        .pages(Collections.<WikiPageMeta>emptyList())
                        .build();
            }

            WikiDistillPatchResult patched = compiler.applyDistillPatch(manifest, pages, approvedCandidates);
            if (patched.getMergedCandidateCount() > 0 && patched.getManifest() != null) {
                store.saveWiki(rec.scope, rec.id, patched.getManifest(), patched.getPages(), patched.getIndexMarkdown());
                if (!isBlank(rec.wikiMirrorDir)) {
                    mirrorService.pushOnly(rec.id, rec.wikiMirrorDir, patched.getPages(), patched.getIndexMarkdown(), preferredFiles);
                }
            }
            return patched;
        } finally {
            wLock.unlock();
        }
    }

    private void ensureStructuralIndexIfEmpty(KnowledgeDatasetModels.DatasetRecord rec) throws IOException {
        WikiManifest existing = store.loadManifest(rec.scope, rec.id);
        if (existing != null && existing.getPages() != null && !existing.getPages().isEmpty()) {
            return;
        }
        refreshStructuralWikiIfEligible(rec);
    }

    private void refreshStructuralWikiIfEligible(KnowledgeDatasetModels.DatasetRecord rec) throws IOException {
        ReentrantLock wLock = knowledgeService.getStorage().wikiLock(rec.scope, rec.id);
        wLock.lock();
        try {
            WikiManifest existing = store.loadManifest(rec.scope, rec.id);
            Map<String, WikiPage> existingPages = store.loadAllPages(rec.scope, rec.id);

            boolean pulledMirrorChanges = false;
            boolean mirrorAvailable = false;
            Map<String, String> preferredFiles = Collections.emptyMap();
            if (!isBlank(rec.wikiMirrorDir)) {
                try {
                    ObsidianWikiMirrorService.PullOutcome pulled = mirrorService.pullHumanEdits(
                            rec.wikiMirrorDir, existing, existingPages);
                    mirrorAvailable = true;
                    preferredFiles = pulled.preferredFileBySlug;
                    if (pulled.hasChanges) {
                        existingPages = pulled.pages;
                        pulledMirrorChanges = true;
                    }
                } catch (Exception ignored) {
                    mirrorAvailable = false;
                }
            }

            if (hasLlmCompiledPages(existing, existingPages)) {
                if (pulledMirrorChanges) {
                    int nextRev = Math.max(1, (existing == null ? 0 : existing.getWikiRevision()) + 1);
                    WikiManifest nextManifest = KnowledgeWikiViewSupport.rebuildManifest(
                            rec, existing, nextRev, System.currentTimeMillis(), existingPages);
                    String nextIndex = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                            rec.id, rec.name, nextManifest, existingPages.values());
                    store.saveWiki(rec.scope, rec.id, nextManifest, existingPages, nextIndex);
                    if (mirrorAvailable) {
                        pushMirrorQuietly(rec.id, rec.wikiMirrorDir, existingPages, nextIndex, preferredFiles);
                    }
                }
                return;
            }

            Map<String, WikiPage> humanPages = extractHumanEditedPages(existingPages);
            List<WikiSourceDoc> sources = KnowledgeWikiViewSupport.collectSourceDocs(knowledgeService, rec);
            if (sources.isEmpty()) {
                if (humanPages.isEmpty()) {
                    if (existing != null || !existingPages.isEmpty()) {
                        store.deleteDatasetArtifacts(rec.scope, rec.id);
                    }
                    if (mirrorAvailable) pushMirrorQuietly(rec.id, rec.wikiMirrorDir, Collections.<String, WikiPage>emptyMap(), "", preferredFiles);
                } else if (pulledMirrorChanges || humanPages.size() != existingPages.size()) {
                    int nextRev = Math.max(1, (existing == null ? 0 : existing.getWikiRevision()) + 1);
                    WikiManifest nextManifest = KnowledgeWikiViewSupport.rebuildManifest(
                            rec, existing, nextRev, System.currentTimeMillis(), humanPages);
                    String nextIndex = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                            rec.id, rec.name, nextManifest, humanPages.values());
                    store.saveWiki(rec.scope, rec.id, nextManifest, humanPages, nextIndex);
                    if (mirrorAvailable) {
                        pushMirrorQuietly(rec.id, rec.wikiMirrorDir, humanPages, nextIndex, preferredFiles);
                    }
                }
                return;
            }

            WikiCompileResult structural = compiler.buildStructuralIndex(rec.id, rec.name, sources, existing);
            Map<String, WikiPage> mergedPages = new LinkedHashMap<String, WikiPage>();
            if (structural.getPages() != null) {
                mergedPages.putAll(structural.getPages());
            }
            for (Map.Entry<String, WikiPage> entry : humanPages.entrySet()) {
                mergedPages.put(entry.getKey(), entry.getValue());
            }

            int currentRev = existing == null ? 0 : Math.max(0, existing.getWikiRevision());
            int baseRev = currentRev == 0 ? 1 : currentRev;
            long now = System.currentTimeMillis();
            long baseCompiledAt = existing != null && existing.getCompiledAt() != null ? existing.getCompiledAt().longValue() : now;
            WikiManifest nextManifest = KnowledgeWikiViewSupport.rebuildManifest(rec, existing, baseRev, baseCompiledAt, mergedPages);
            String nextIndex = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(rec.id, rec.name, nextManifest, mergedPages.values());
            if (existing != null) {
                String prevIndex = store.loadIndexMarkdown(rec.scope, rec.id);
                boolean indexChanged = prevIndex == null || !prevIndex.equals(nextIndex);
                boolean bodyChanged = KnowledgeWikiViewSupport.hasPageBodyChanges(existingPages, mergedPages);
                if (pulledMirrorChanges || indexChanged || bodyChanged) {
                    int bumped = Math.max(1, currentRev) + 1;
                    nextManifest = KnowledgeWikiViewSupport.rebuildManifest(rec, existing, bumped, now, mergedPages);
                    nextIndex = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(rec.id, rec.name, nextManifest, mergedPages.values());
                } else {
                    return;
                }
            }
            store.saveWiki(rec.scope, rec.id, nextManifest, mergedPages, nextIndex);
            if (mirrorAvailable) {
                pushMirrorQuietly(rec.id, rec.wikiMirrorDir, mergedPages, nextIndex, preferredFiles);
            }
        } finally {
            wLock.unlock();
        }
    }

    private boolean pushMirrorQuietly(String datasetId, String mirrorDir, Map<String, WikiPage> pages, String indexMarkdown, Map<String, String> preferredFiles) {
        if (isBlank(mirrorDir)) return false;
        try { mirrorService.pushOnly(datasetId, mirrorDir, pages, indexMarkdown, preferredFiles); return true; } catch (IOException | RuntimeException ex) { return false; }
    }

    private static WikiPage buildUpdatedPage(String slug, WikiPage current, Map<String, Object> payload) {
        String rawMarkdown = stringField(payload, "markdown", "rawMarkdown");
        if (!isBlank(rawMarkdown)) {
            WikiPage parsed = KnowledgeWikiMarkdownCodec.parsePageMarkdown(slug, rawMarkdown, null);
            parsed.setSlug(slug);
            if (current != null && (parsed.getSourceDocIds() == null || parsed.getSourceDocIds().isEmpty())) {
                parsed.setSourceDocIds(current.getSourceDocIds());
            }
            if (current != null && (parsed.getCitations() == null || parsed.getCitations().isEmpty())) {
                parsed.setCitations(current.getCitations());
            }
            return parsed;
        }
        String title = KnowledgeWikiViewSupport.firstNonBlank(
                stringField(payload, "title"), current == null ? null : current.getTitle(), slug);
        String body = payload.containsKey("markdownBody")
                ? strOrEmpty(payload.get("markdownBody"))
                : (payload.containsKey("content")
                ? strOrEmpty(payload.get("content"))
                : (current == null ? "" : strOrEmpty(current.getMarkdownBody())));
        String summary = payload.containsKey("summary")
                ? trimToNull(strOrEmpty(payload.get("summary")))
                : (current == null ? null : current.getSummary());
        List<String> aliases = payload.containsKey("aliases")
                ? KnowledgeWikiViewSupport.toStringList(payload.get("aliases"))
                : (current == null ? Collections.<String>emptyList() : current.getAliases());
        List<String> tags = payload.containsKey("tags")
                ? KnowledgeWikiViewSupport.toStringList(payload.get("tags"))
                : (current == null ? Collections.<String>emptyList() : current.getTags());
        ObsidianMarkdownParser.ParsedDocument parsedBody = ObsidianMarkdownParser.parse(body);
        List<String> outbound = new ArrayList<String>();
        Set<String> seen = new LinkedHashSet<String>();
        for (ObsidianMarkdownParser.WikiLink wl : parsedBody.getWikilinks()) {
            if (wl != null && !isBlank(wl.getTarget())) {
                String targetSlug = KnowledgeWikiMarkdownCodec.slugify(wl.getTarget());
                if (!targetSlug.equals(slug) && seen.add(targetSlug)) {
                    outbound.add(targetSlug);
                }
            }
        }
        return WikiPage.builder()
                .slug(slug)
                .title(title)
                .aliases(aliases)
                .tags(tags)
                .summary(summary)
                .markdownBody(body.trim())
                .outboundLinks(outbound)
                .citations(current == null ? Collections.<WikiSourceCitation>emptyList() : current.getCitations())
                .sourceDocIds(current == null ? Collections.<String>emptyList() : current.getSourceDocIds())
                .conflicts(current == null ? Collections.<String>emptyList() : current.getConflicts())
                .build();
    }

    private static boolean hasLlmCompiledPages(WikiManifest existing, Map<String, WikiPage> existingPages) {
        if (existing == null || existingPages == null || existingPages.isEmpty()) {
            return false;
        }
        if (existing.getSourceSha256ByDocId() != null && !existing.getSourceSha256ByDocId().isEmpty()) {
            return true;
        }
        for (WikiPage page : existingPages.values()) {
            if (page == null || page.isHumanEdited()) {
                continue;
            }
            String body = page.getMarkdownBody();
            if (body == null || !body.contains(KnowledgeWikiMarkdownCodec.STRUCTURAL_SKELETON_MARKER)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, WikiPage> extractHumanEditedPages(Map<String, WikiPage> pages) {
        Map<String, WikiPage> human = new LinkedHashMap<String, WikiPage>();
        if (pages == null) {
            return human;
        }
        for (Map.Entry<String, WikiPage> entry : pages.entrySet()) {
            WikiPage page = entry.getValue();
            if (page != null && page.isHumanEdited()) {
                human.put(entry.getKey(), page);
            }
        }
        return human;
    }

    private KnowledgeModelClientAdapter.ResolvedLlm resolveWikiCompilerLlm() {
        KnowledgeModelClientAdapter.ResolvedLlm base = knowledgeService.resolveLiveLlm();
        RagModelsConfig cfg = knowledgeService.getRagModelsConfig();
        String overrideModel = cfg != null && cfg.hasWikiCompilerModel() ? cfg.getWikiCompilerModel() : null;
        if (!isBlank(overrideModel) && base != null && base.chatService != null && base.modelClient != null) {
            return new KnowledgeModelClientAdapter.ResolvedLlm(base.chatService, base.modelClient, overrideModel.trim());
        }
        return base;
    }

    private boolean isEmbeddingReady(KnowledgeDatasetModels.DatasetRecord rec) {
        try { return knowledgeService.resolveEmbeddingService() != null && knowledgeService.getStorage().storesFor(rec.scope).vectorStore.size(rec.id) > 0; } catch (Exception ignored) { return false; }
    }
    private KnowledgeDatasetModels.DatasetRecord requireLocalDataset(String datasetId) {
        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.getRegistry().require(datasetId);
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) throw new IllegalArgumentException("Knowledge Wiki is only available for local/workspace datasets: " + rec.id);
        return rec;
    }
    private KnowledgeDatasetModels.DatasetRecord requireWritableLocalDataset(String datasetId) {
        KnowledgeDatasetModels.DatasetRecord rec = requireLocalDataset(datasetId);
        if (rec.readOnly) throw new IllegalStateException("Dataset is read-only: " + rec.id);
        return rec;
    }

    private static String cancelKey(String datasetId, String runId) { return datasetId + "::" + runId; }
    private static String stringField(Map<String, Object> map, String... keys) {
        if (map == null) return null;
        for (String k : keys) { Object v = map.get(k); if (v != null && !isBlank(String.valueOf(v))) return String.valueOf(v); }
        return null;
    }
    private static String strOrEmpty(Object v) { return v == null ? "" : String.valueOf(v); }
    private static String trimToNull(String v) { return isBlank(v) ? null : v.trim(); }
    private static boolean isBlank(String v) { return v == null || v.trim().isEmpty(); }
    public static final class WikiViewSummary {
        public long totalChars; public boolean hasWiki; public int wikiRevision; public int wikiPageCount;
        public String recommendedStrategy = WikiStrategy.HYBRID_OR_BM25.name();
        public List<String> starterQuestions = Collections.emptyList();
    }
}
