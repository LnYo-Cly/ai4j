package io.github.lnyocly.ai4j.rag.wiki;

import io.github.lnyocly.ai4j.client.ModelClient;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.ModelRequest;
import io.github.lnyocly.ai4j.model.ModelResult;
import io.github.lnyocly.ai4j.model.Protocol;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.CompilePhase;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileEstimate;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileProgress;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileRequest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiDistillPatchResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiManifest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceCitation;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceDoc;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiStrategy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.CitationMergeResult;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.buildCancelledResult;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.buildManifest;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.buildStructuralBody;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.buildStructuralSummary;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.copyPages;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.emitProgress;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.finalizeCompiledPage;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.findMatchingPage;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.firstNonBlank;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.formatDistilledEntry;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.isBlank;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.isCancelled;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.isEffectivelyHumanEdited;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.mergeCitationsWithRemap;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.mergeCompiledPage;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.mergeUniqueStrings;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.partitionBatches;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.preserveHumanEditedPage;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.resolveDistillTitle;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.resolveDocId;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.resolveSourceSha;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.singleLine;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.stripExtension;
import static io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompileSupport.uniqueSlug;

/**
 * Pure Java 8 Knowledge Wiki compiler supporting:
 * <ol>
 *     <li>Zero-LLM-token structural {@code INDEX.md} and link-skeleton generation via
 *     {@link #buildStructuralIndex};</li>
 *     <li>SHA-256 incremental cost estimation via {@link #estimateCompile};</li>
 *     <li>Incremental LLM Wiki compilation via {@link #compile} with Layer 1 provenance,
 *     {@code > [!warning]} contradiction callouts, strict {@code humanEdited=true} non-destructive
 *     preservation, progress callbacks, and cooperative cancellation;</li>
 *     <li>Distill-to-Wiki patch merging via {@link #applyDistillPatch} for approved
 *     {@link KnowledgeCandidate} entries.</li>
 * </ol>
 */
public class KnowledgeWikiCompiler {

    public static final int DEFAULT_MAX_BATCH_CHARS = 12_000;
    private static final int PROMPT_OVERHEAD_TOKENS = 420;
    private static final int ESTIMATED_OUTPUT_TOKENS_PER_DOC = 360;

    /**
     * Zero-LLM-token instant structural {@code INDEX.md} and page link-skeleton builder from
     * Markdown/Obsidian headings, frontmatter aliases/tags, and {@code [[wikilinks]]}.
     */
    public WikiCompileResult buildStructuralIndex(String datasetId,
                                                  String datasetName,
                                                  List<WikiSourceDoc> sources,
                                                  WikiManifest existing) {
        long now = System.currentTimeMillis();
        List<WikiSourceDoc> safeSources = sources == null ? Collections.<WikiSourceDoc>emptyList() : sources;
        Map<String, WikiPage> pages = new LinkedHashMap<String, WikiPage>();
        Map<String, String> sourceShaMap = new LinkedHashMap<String, String>();
        if (existing != null && existing.getSourceSha256ByDocId() != null) {
            sourceShaMap.putAll(existing.getSourceSha256ByDocId());
        }
        int nextRevision = existing == null ? 1 : Math.max(1, existing.getWikiRevision());

        for (int i = 0; i < safeSources.size(); i++) {
            WikiSourceDoc doc = safeSources.get(i);
            if (doc == null) {
                continue;
            }
            String docId = resolveDocId(doc, i);

            ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(doc.getContent());
            String title = firstNonBlank(doc.getTitle(), parsed.getTitle(), stripExtension(doc.getSourceName()), docId);
            String slug = uniqueSlug(KnowledgeWikiMarkdownCodec.slugify(title), docId, pages);

            List<String> aliases = mergeUniqueStrings(doc.getAliases(), parsed.getAliases());
            List<String> tags = mergeUniqueStrings(doc.getTags(), parsed.getTags());
            List<String> outbound = new ArrayList<String>();
            Set<String> seenLinks = new LinkedHashSet<String>();
            for (ObsidianMarkdownParser.WikiLink link : parsed.getWikilinks()) {
                if (link != null && !isBlank(link.getTarget())) {
                    String targetSlug = KnowledgeWikiMarkdownCodec.slugify(link.getTarget());
                    if (!targetSlug.equals(slug) && seenLinks.add(targetSlug)) {
                        outbound.add(targetSlug);
                    }
                }
            }

            String content = doc.getContent() == null ? "" : doc.getContent().trim();
            WikiSourceCitation citation = WikiSourceCitation.builder()
                    .citationId("S1")
                    .documentId(docId)
                    .sourceName(firstNonBlank(doc.getSourceName(), title, docId))
                    .startOffset(Integer.valueOf(0))
                    .endOffset(Integer.valueOf(Math.min(content.length(), 200)))
                    .excerpt(singleLine(content, 160))
                    .build();

            WikiPage draft = WikiPage.builder()
                    .slug(slug)
                    .title(title)
                    .aliases(aliases)
                    .tags(tags)
                    .summary(buildStructuralSummary(title, parsed))
                    .markdownBody(buildStructuralBody(parsed, outbound))
                    .outboundLinks(outbound)
                    .citations(Collections.singletonList(citation))
                    .sourceDocIds(Collections.singletonList(docId))
                    .conflicts(Collections.<String>emptyList())
                    .humanEdited(false)
                    .wikiRevision(Integer.valueOf(nextRevision))
                    .updatedAt(Long.valueOf(now))
                    .build();
            draft.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(
                    KnowledgeWikiMarkdownCodec.renderPageMarkdown(draft)));
            pages.put(slug, draft);
        }

        WikiManifest manifest = buildManifest(datasetId, datasetName, nextRevision, now, sourceShaMap, pages);
        String indexMd = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(datasetId, datasetName, manifest, pages.values());
        return WikiCompileResult.builder()
                .manifest(manifest)
                .pages(pages)
                .indexMarkdown(indexMd)
                .processedDocCount(safeSources.size())
                .skippedDocCount(0)
                .createdPageCount(pages.size())
                .updatedPageCount(0)
                .preservedHumanPageCount(0)
                .cancelled(false)
                .warnings(Collections.<String>emptyList())
                .build();
    }

    /**
     * Estimates incremental or full LLM compilation cost without making any model calls.
     */
    public WikiCompileEstimate estimateCompile(List<WikiSourceDoc> sources,
                                               WikiManifest existing,
                                               boolean incremental) {
        List<WikiSourceDoc> safeSources = sources == null ? Collections.<WikiSourceDoc>emptyList() : sources;
        Map<String, String> existingShas = existing == null || existing.getSourceSha256ByDocId() == null
                ? Collections.<String, String>emptyMap()
                : existing.getSourceSha256ByDocId();

        int totalDocs = 0;
        int docsToProcess = 0;
        int docsSkipped = 0;
        long totalChars = 0L;
        List<WikiSourceDoc> toProcess = new ArrayList<WikiSourceDoc>();

        for (int i = 0; i < safeSources.size(); i++) {
            WikiSourceDoc doc = safeSources.get(i);
            if (doc == null) {
                continue;
            }
            totalDocs++;
            totalChars += doc.getContent() == null ? 0L : doc.getContent().length();
            String docId = resolveDocId(doc, i);
            String sha = resolveSourceSha(doc);
            if (incremental && sha.equalsIgnoreCase(existingShas.get(docId))) {
                docsSkipped++;
            } else {
                docsToProcess++;
                toProcess.add(doc);
            }
        }

        List<List<WikiSourceDoc>> batches = partitionBatches(toProcess, DEFAULT_MAX_BATCH_CHARS);
        long estimatedInputTokens = 0L;
        long estimatedOutputTokens = 0L;
        for (List<WikiSourceDoc> batch : batches) {
            long batchChars = 0L;
            for (WikiSourceDoc doc : batch) {
                batchChars += doc.getContent() == null ? 0L : doc.getContent().length();
            }
            estimatedInputTokens += PROMPT_OVERHEAD_TOKENS + Math.max(1L, batchChars / 3L);
            estimatedOutputTokens += Math.min(2400L, Math.max(200L, (long) batch.size() * ESTIMATED_OUTPUT_TOKENS_PER_DOC));
        }

        boolean hasCompiledWiki = existing != null && existing.getPages() != null && !existing.getPages().isEmpty();
        WikiStrategy strategy = WikiGraphNavigator.recommendStrategy(totalChars, hasCompiledWiki, false);

        return WikiCompileEstimate.builder()
                .totalDocs(totalDocs)
                .docsToProcess(docsToProcess)
                .docsSkipped(docsSkipped)
                .estimatedLlmCalls(batches.size())
                .estimatedInputTokens(estimatedInputTokens)
                .estimatedOutputTokens(estimatedOutputTokens)
                .incremental(incremental)
                .totalSourceChars(totalChars)
                .recommendedStrategy(strategy)
                .build();
    }

    /**
     * Incrementally compiles source documents into Obsidian-compatible Knowledge Wiki pages using
     * the supplied {@link ModelClient}. Unchanged sources (matching SHA-256) are skipped in
     * incremental mode, {@code humanEdited=true} pages are never silently overwritten, and
     * cooperative cancellation stops cleanly between batches.
     */
    public WikiCompileResult compile(ModelClient modelClient,
                                     String model,
                                     WikiCompileRequest req,
                                     WikiManifest existing,
                                     Map<String, WikiPage> existingPages,
                                     Consumer<WikiCompileProgress> progressSink,
                                     AtomicBoolean cancelled) {
        if (modelClient == null) {
            throw new IllegalArgumentException("modelClient must not be null");
        }
        if (isBlank(model)) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (req == null) {
            throw new IllegalArgumentException("request must not be null");
        }

        long now = System.currentTimeMillis();
        int nextRevision = (existing == null ? 0 : existing.getWikiRevision()) + 1;
        Map<String, WikiPage> workingPages = copyPages(existingPages);
        Map<String, String> sourceShaMap = new LinkedHashMap<String, String>();
        if (existing != null && existing.getSourceSha256ByDocId() != null) {
            sourceShaMap.putAll(existing.getSourceSha256ByDocId());
        }

        List<WikiSourceDoc> safeSources = req.getSources() == null
                ? Collections.<WikiSourceDoc>emptyList()
                : req.getSources();
        List<WikiSourceDoc> docsToProcess = new ArrayList<WikiSourceDoc>();
        int skippedDocs = 0;

        for (int i = 0; i < safeSources.size(); i++) {
            WikiSourceDoc doc = safeSources.get(i);
            if (doc == null) {
                continue;
            }
            String docId = resolveDocId(doc, i);
            String sha = resolveSourceSha(doc);
            if (req.isIncremental() && sha.equalsIgnoreCase(sourceShaMap.get(docId))) {
                skippedDocs++;
            } else {
                docsToProcess.add(doc.toBuilder().documentId(docId).contentSha256(sha).build());
            }
        }

        int totalDocs = docsToProcess.size() + skippedDocs;
        emitProgress(progressSink, WikiCompileProgress.builder()
                .phase(CompilePhase.PLANNING)
                .processedDocs(0)
                .totalDocs(totalDocs)
                .skippedDocs(skippedDocs)
                .compiledPages(workingPages.size())
                .preservedHumanPages(0)
                .message("Planned " + docsToProcess.size() + " document(s) to compile (" + skippedDocs + " unchanged skipped).")
                .progressPercent(totalDocs == 0 ? 100 : (skippedDocs * 100 / Math.max(1, totalDocs)))
                .build());

        if (isCancelled(cancelled)) {
            return buildCancelledResult(req, existing, workingPages, sourceShaMap, 0, skippedDocs, 0, 0, 0, progressSink);
        }

        if (docsToProcess.isEmpty()) {
            int preservedRev = existing == null ? 1 : Math.max(1, existing.getWikiRevision());
            WikiManifest manifest = buildManifest(
                    req.getDatasetId(), req.getDatasetName(), preservedRev, now, sourceShaMap, workingPages);
            String indexMd = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                    req.getDatasetId(), req.getDatasetName(), manifest, workingPages.values());
            emitProgress(progressSink, WikiCompileProgress.builder()
                    .phase(CompilePhase.DONE)
                    .processedDocs(0)
                    .totalDocs(totalDocs)
                    .skippedDocs(skippedDocs)
                    .compiledPages(workingPages.size())
                    .preservedHumanPages(0)
                    .message("All sources unchanged; skipped LLM compilation.")
                    .progressPercent(100)
                    .build());
            return WikiCompileResult.builder()
                    .manifest(manifest)
                    .pages(workingPages)
                    .indexMarkdown(indexMd)
                    .processedDocCount(0)
                    .skippedDocCount(skippedDocs)
                    .createdPageCount(0)
                    .updatedPageCount(0)
                    .preservedHumanPageCount(0)
                    .cancelled(false)
                    .warnings(Collections.<String>emptyList())
                    .build();
        }

        int maxBatchChars = req.getMaxBatchChars() <= 0 ? DEFAULT_MAX_BATCH_CHARS : req.getMaxBatchChars();
        int maxPages = req.getMaxPages() <= 0 ? 40 : req.getMaxPages();
        List<List<WikiSourceDoc>> batches = partitionBatches(docsToProcess, maxBatchChars);
        List<String> warnings = new ArrayList<String>();

        int processedDocs = 0;
        int attemptedDocs = 0;
        int createdPages = 0;
        int updatedPages = 0;
        int preservedHumanPages = 0;

        for (int b = 0; b < batches.size(); b++) {
            if (isCancelled(cancelled)) {
                return buildCancelledResult(req, existing, workingPages, sourceShaMap,
                        processedDocs, skippedDocs, createdPages, updatedPages, preservedHumanPages, progressSink);
            }
            List<WikiSourceDoc> batch = batches.get(b);
            String firstDocName = batch.isEmpty() ? "" : firstNonBlank(batch.get(0).getSourceName(), batch.get(0).getDocumentId());

            ModelRequest.Builder requestBuilder = ModelRequest.builder()
                    .model(model.trim())
                    .message(Message.system().text(KnowledgeWikiPrompts.buildSystemPrompt(req.getLanguage())).build())
                    .message(Message.user().text(KnowledgeWikiPrompts.buildBatchUserPrompt(
                            req.getDatasetName(), batch, workingPages, maxPages)).build())
                    .temperature(Double.valueOf(req.getTemperature()))
                    .maxOutputTokens(Integer.valueOf(Math.max(256, req.getMaxOutputTokens())));
            if (modelClient.endpoint() != null && modelClient.endpoint().getProtocol() == Protocol.CHAT_COMPLETIONS) {
                requestBuilder.providerOption("response_format", Collections.singletonMap("type", "json_object"));
            }

            List<WikiPage> synthesized = Collections.emptyList();
            boolean batchSucceeded = false;
            try {
                ModelResult modelResult = modelClient.create(requestBuilder.build());
                String rawText = KnowledgeWikiPrompts.extractAssistantText(modelResult);
                synthesized = KnowledgeWikiPrompts.parseCompileResponse(rawText, batch);
                if (synthesized.isEmpty()) {
                    warnings.add("Batch " + (b + 1) + " returned no parseable wiki pages; source documents were not marked compiled.");
                } else {
                    batchSucceeded = true;
                }
            } catch (RuntimeException e) {
                String msg = e.getMessage();
                warnings.add("Batch " + (b + 1) + " failed during LLM compilation ("
                        + e.getClass().getSimpleName() + (isBlank(msg) ? "" : ": " + msg)
                        + "); source documents were not marked compiled.");
            }

            int batchAppliedPages = 0;
            for (WikiPage candidate : synthesized) {
                if (candidate == null || isBlank(candidate.getSlug())) {
                    continue;
                }
                String slug = candidate.getSlug().trim();
                WikiPage current = workingPages.get(slug);
                if (current == null) {
                    if (workingPages.size() >= maxPages) {
                        warnings.add("Skipped new page '" + slug + "' because maxPages=" + maxPages + " was reached.");
                        continue;
                    }
                    workingPages.put(slug, finalizeCompiledPage(candidate, nextRevision, now));
                    createdPages++;
                    batchAppliedPages++;
                } else if (isEffectivelyHumanEdited(current, existing)) {
                    workingPages.put(slug, preserveHumanEditedPage(current, candidate, nextRevision, now));
                    preservedHumanPages++;
                    batchAppliedPages++;
                } else {
                    workingPages.put(slug, mergeCompiledPage(current, candidate, nextRevision, now));
                    updatedPages++;
                    batchAppliedPages++;
                }
            }

            attemptedDocs += batch.size();
            if (batchSucceeded && batchAppliedPages > 0) {
                for (WikiSourceDoc doc : batch) {
                    sourceShaMap.put(doc.getDocumentId(), doc.getContentSha256());
                    processedDocs++;
                }
            }

            int percent = totalDocs == 0 ? 100 : Math.min(95, ((skippedDocs + attemptedDocs) * 100) / Math.max(1, totalDocs));
            emitProgress(progressSink, WikiCompileProgress.builder()
                    .phase(CompilePhase.SYNTHESIZING)
                    .processedDocs(processedDocs)
                    .totalDocs(totalDocs)
                    .skippedDocs(skippedDocs)
                    .compiledPages(workingPages.size())
                    .preservedHumanPages(preservedHumanPages)
                    .currentDocName(firstDocName)
                    .message(batchSucceeded && batchAppliedPages > 0
                            ? "Compiled batch " + (b + 1) + "/" + batches.size()
                            : "Batch " + (b + 1) + "/" + batches.size() + " produced no compiled output (eligible for retry)")
                    .progressPercent(percent)
                    .build());
        }

        int finalRevision = (processedDocs > 0 || createdPages > 0 || updatedPages > 0 || preservedHumanPages > 0)
                ? nextRevision
                : (existing == null ? 0 : existing.getWikiRevision());
        WikiManifest manifest = buildManifest(
                req.getDatasetId(), req.getDatasetName(), finalRevision, now, sourceShaMap, workingPages);
        String indexMd = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                req.getDatasetId(), req.getDatasetName(), manifest, workingPages.values());

        emitProgress(progressSink, WikiCompileProgress.builder()
                .phase(CompilePhase.DONE)
                .processedDocs(processedDocs)
                .totalDocs(totalDocs)
                .skippedDocs(skippedDocs)
                .compiledPages(workingPages.size())
                .preservedHumanPages(preservedHumanPages)
                .message("Wiki compilation finished (rev " + finalRevision + ").")
                .progressPercent(100)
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
                .cancelled(false)
                .warnings(warnings)
                .build();
    }

    /**
     * Merges approved V2 {@link KnowledgeCandidate} items into matching or newly created Wiki pages,
     * bumps {@code wikiRevision}, refreshes {@code INDEX.md}, and preserves {@code humanEdited=true}
     * pages by appending safely under a timestamped distilled section rather than overwriting human prose.
     */
    public WikiDistillPatchResult applyDistillPatch(WikiManifest manifest,
                                                    Map<String, WikiPage> existingPages,
                                                    List<KnowledgeCandidate> approvedCandidates) {
        long now = System.currentTimeMillis();
        Map<String, WikiPage> workingPages = copyPages(existingPages);
        List<String> updatedSlugs = new ArrayList<String>();
        List<String> createdSlugs = new ArrayList<String>();
        List<String> appendedHumanSlugs = new ArrayList<String>();
        int mergedCount = 0;

        String datasetId = manifest == null ? null : manifest.getDatasetId();
        String datasetName = manifest == null ? null : manifest.getDatasetName();
        int currentRevision = manifest == null ? 0 : manifest.getWikiRevision();
        Map<String, String> sourceShaMap = manifest != null && manifest.getSourceSha256ByDocId() != null
                ? new LinkedHashMap<String, String>(manifest.getSourceSha256ByDocId())
                : new LinkedHashMap<String, String>();

        if (approvedCandidates != null) {
            for (KnowledgeCandidate candidate : approvedCandidates) {
                if (candidate == null || candidate.getStatus() != KnowledgeCandidate.Status.APPROVED) {
                    continue;
                }
                if (isBlank(candidate.getQuestion()) && isBlank(candidate.getCanonicalAnswer())) {
                    continue;
                }
                WikiPage matched = findMatchingPage(workingPages, candidate);
                String candidateKey = isBlank(candidate.getCandidateId()) ? "kc" : candidate.getCandidateId().trim();
                String candidateSourceId = "distill:" + candidateKey;
                WikiSourceCitation distillCitation = WikiSourceCitation.builder()
                        .citationId("S1")
                        .documentId(candidateSourceId)
                        .sourceName("distill/" + candidateKey)
                        .excerpt(singleLine(firstNonBlank(candidate.getCanonicalAnswer(), candidate.getQuestion()), 160))
                        .build();

                if (matched != null) {
                    String slug = matched.getSlug();
                    String existingBody = matched.getMarkdownBody() == null ? "" : matched.getMarkdownBody().trim();
                    boolean humanProtected = isEffectivelyHumanEdited(matched, manifest);
                    CitationMergeResult citMerge = mergeCitationsWithRemap(
                            matched.getCitations(), Collections.singletonList(distillCitation));
                    String assignedCitationId = citMerge.incomingIdRemap.get("S1");
                    String entryBlock = formatDistilledEntry(candidate, now, assignedCitationId);
                    String nextBody;
                    if (humanProtected) {
                        String timestampHeader = "## Distilled Knowledge Updates (" + Instant.ofEpochMilli(now).toString() + ")";
                        nextBody = existingBody.isEmpty()
                                ? timestampHeader + "\n\n" + entryBlock
                                : existingBody + "\n\n" + timestampHeader + "\n\n" + entryBlock;
                        if (!appendedHumanSlugs.contains(slug)) {
                            appendedHumanSlugs.add(slug);
                        }
                    } else {
                        if (existingBody.contains("## Distilled Knowledge")) {
                            nextBody = existingBody + "\n\n" + entryBlock;
                        } else if (existingBody.isEmpty()) {
                            nextBody = "## Distilled Knowledge\n\n" + entryBlock;
                        } else {
                            nextBody = existingBody + "\n\n## Distilled Knowledge\n\n" + entryBlock;
                        }
                        if (!updatedSlugs.contains(slug)) {
                            updatedSlugs.add(slug);
                        }
                    }

                    WikiPage updated = matched.toBuilder()
                            .markdownBody(nextBody)
                            .citations(citMerge.citations)
                            .sourceDocIds(mergeUniqueStrings(matched.getSourceDocIds(), Collections.singletonList(candidateSourceId)))
                            .humanEdited(humanProtected)
                            .updatedAt(Long.valueOf(now))
                            .wikiRevision(Integer.valueOf(currentRevision + 1))
                            .build();
                    if (!humanProtected) {
                        updated.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(
                                KnowledgeWikiMarkdownCodec.renderPageMarkdown(updated)));
                    }
                    workingPages.put(slug, updated);
                } else {
                    String topicTitle = resolveDistillTitle(candidate);
                    String slug = uniqueSlug(KnowledgeWikiMarkdownCodec.slugify(topicTitle), candidateSourceId, workingPages);
                    String entryBlock = formatDistilledEntry(candidate, now, "S1");
                    WikiPage created = WikiPage.builder()
                            .slug(slug)
                            .title(topicTitle)
                            .aliases(candidate.getApplicabilityEntities() == null
                                    ? Collections.<String>emptyList()
                                    : new ArrayList<String>(candidate.getApplicabilityEntities()))
                            .tags(Collections.singletonList("distilled"))
                            .summary(singleLine(firstNonBlank(candidate.getQuestion(), candidate.getCanonicalAnswer()), 140))
                            .markdownBody("## Distilled Knowledge\n\n" + entryBlock)
                            .outboundLinks(Collections.<String>emptyList())
                            .citations(Collections.singletonList(distillCitation))
                            .sourceDocIds(Collections.singletonList(candidateSourceId))
                            .conflicts(Collections.<String>emptyList())
                            .humanEdited(false)
                            .updatedAt(Long.valueOf(now))
                            .wikiRevision(Integer.valueOf(currentRevision + 1))
                            .build();
                    created.setContentSha256(KnowledgeWikiMarkdownCodec.sha256Hex(
                            KnowledgeWikiMarkdownCodec.renderPageMarkdown(created)));
                    workingPages.put(slug, created);
                    createdSlugs.add(slug);
                }
                mergedCount++;
            }
        }

        int nextRevision = mergedCount > 0 ? currentRevision + 1 : Math.max(1, currentRevision);
        WikiManifest nextManifest = buildManifest(datasetId, datasetName, nextRevision, now, sourceShaMap, workingPages);
        String indexMd = KnowledgeWikiMarkdownCodec.renderIndexMarkdown(
                datasetId, datasetName, nextManifest, workingPages.values());

        return WikiDistillPatchResult.builder()
                .manifest(nextManifest)
                .pages(workingPages)
                .indexMarkdown(indexMd)
                .updatedPageSlugs(updatedSlugs)
                .createdPageSlugs(createdSlugs)
                .appendedHumanPageSlugs(appendedHumanSlugs)
                .mergedCandidateCount(mergedCount)
                .build();
    }
}
