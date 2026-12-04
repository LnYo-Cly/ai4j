package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.ModelClientRagJudge;
import io.github.lnyocly.ai4j.rag.ModelClientRagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagJudge;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.eval.EvalDataset;
import io.github.lnyocly.ai4j.rag.eval.FailureAttributionClassifier;
import io.github.lnyocly.ai4j.rag.eval.RagBenchmarkRunner;
import io.github.lnyocly.ai4j.rag.eval.RagExperimentRunner;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;
import io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Two-tier AI Auto-Tuning Engine for local Knowledge Base RAG pipelines:
 * <ul>
 *   <li>{@link KnowledgeAutoTuneModels.TuneMode#FAST_RETRIEVAL} (default): evaluates 4-6 retrieval
 *       variants directly against the live index with zero reindexing and zero extra ingestion
 *       embedding cost (automatically restricting to BM25 space when no Embedding model is ready).</li>
 *   <li>{@link KnowledgeAutoTuneModels.TuneMode#DEEP_PIPELINE} (opt-in): evaluates chunking variants
 *       inside strictly isolated temporary shadow directories (deleted in {@code finally}) and
 *       optionally enables {@link ModelClientRagJudge}. Never mutates live indexes.</li>
 * </ul>
 */
public final class KnowledgeAutoTuneService {

    public static final String BASELINE_VARIANT_NAME = "baseline";

    private final KnowledgeBaseService knowledgeService;
    private final KnowledgeEvalDatasetStore evalDatasetStore;
    private final ConcurrentMap<String, AtomicBoolean> activeRuns = new ConcurrentHashMap<String, AtomicBoolean>();

    public KnowledgeAutoTuneService(KnowledgeBaseService knowledgeService,
                                    KnowledgeEvalDatasetStore evalDatasetStore) {
        if (knowledgeService == null) {
            throw new IllegalArgumentException("knowledgeService is required");
        }
        if (evalDatasetStore == null) {
            throw new IllegalArgumentException("evalDatasetStore is required");
        }
        this.knowledgeService = knowledgeService;
        this.evalDatasetStore = evalDatasetStore;
    }

    public KnowledgeAutoTuneModels.AutoTuneReport getLastReport(String datasetId) throws IOException {
        return evalDatasetStore.getLastTuneReport(datasetId);
    }

    public boolean cancel(String datasetId, String runId) {
        if (isBlank(runId)) {
            return false;
        }
        AtomicBoolean flag = activeRuns.get(runId.trim());
        if (flag == null) {
            return false;
        }
        flag.set(true);
        return true;
    }

    public void validateBeforeRun(String datasetId, KnowledgeAutoTuneModels.AutoTuneRequest request) throws IOException {
        KnowledgeDatasetModels.DatasetRecord ds = requireTunableDataset(datasetId);
        KnowledgeAutoTuneModels.AutoTuneRequest req = request == null ? new KnowledgeAutoTuneModels.AutoTuneRequest() : request;
        KnowledgeEvalDatasetStore.EvalDatasetRecord evalRecord = evalDatasetStore.getEvalDataset(ds.id);
        boolean hasCases = evalRecord.cases != null && !evalRecord.cases.isEmpty();
        if (!hasCases && !req.autoGenerateEvalIfEmpty) {
            throw new IllegalArgumentException(
                    "Golden eval dataset is empty for '" + ds.id + "'. Generate or save eval cases before running auto-tune.");
        }
        if (req.useLlmJudge) {
            KnowledgeModelClientAdapter.ResolvedLlm llm = knowledgeService.resolveLiveLlm();
            if (llm == null || !llm.isAvailable()) {
                throw new IllegalArgumentException("useLlmJudge=true requires a configured active chat model.");
            }
        }
    }

    public KnowledgeAutoTuneModels.AutoTuneEstimate estimate(String datasetId,
                                                             KnowledgeAutoTuneModels.AutoTuneRequest request) throws IOException {
        KnowledgeDatasetModels.DatasetRecord ds = requireTunableDataset(datasetId);
        KnowledgeAutoTuneModels.AutoTuneRequest req = request == null ? new KnowledgeAutoTuneModels.AutoTuneRequest() : request;
        KnowledgeAutoTuneModels.TuneMode mode = req.mode == null ? KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL : req.mode;

        KnowledgeStorageContext.ScopeStores liveStores = knowledgeService.getStorage().storesFor(ds.scope);
        List<LocalFileDocumentChunkStore.DocumentSummary> docs = liveStores.chunkStore.listDocuments(ds.id);
        int docCount = docs == null ? 0 : docs.size();
        int liveVectorCount = liveStores.vectorStore.size(ds.id);

        IEmbeddingService embService = knowledgeService.resolveEmbeddingService();
        String embModel = knowledgeService.resolveEmbeddingModel(ds.profile);
        boolean embeddingConfigured = embService != null && !isBlank(embModel);
        boolean embeddingReady = embeddingConfigured && liveVectorCount > 0;

        IRerankService rerankService = knowledgeService.resolveRerankService();
        RagModelsConfig modelsCfg = knowledgeService.getRagModelsConfig();
        boolean rerankerReady = rerankService != null && modelsCfg != null && modelsCfg.getReranker() != null
                && !isBlank(modelsCfg.getReranker().getModel());
        KnowledgeModelClientAdapter.ResolvedLlm llm = knowledgeService.resolveLiveLlm();
        boolean llmReady = llm != null && llm.isAvailable();

        KnowledgeEvalDatasetStore.EvalDatasetRecord evalRecord = evalDatasetStore.getEvalDataset(ds.id);
        int caseCount = evalRecord.cases == null ? 0 : evalRecord.cases.size();
        int effectiveCases = caseCount > 0 ? caseCount : (req.autoGenerateEvalIfEmpty ? KnowledgeEvalDatasetStore.DEFAULT_GENERATED_CASES : 0);

        List<KnowledgeAutoTunePlanner.CandidateSpec> specs = KnowledgeAutoTunePlanner.buildCandidateSpecs(
                ds.profile, mode, embeddingReady, embeddingConfigured, rerankerReady, llmReady, req.maxVariants);

        int reindexedVariants = 0;
        int denseEvalVariants = 0;
        int plannerVariants = 0;
        List<String> variantNames = new ArrayList<String>(specs.size());
        for (KnowledgeAutoTunePlanner.CandidateSpec spec : specs) {
            variantNames.add(spec.name);
            if (spec.requiresShadowIndex) reindexedVariants++;
            if (spec.profile.getRetrievalMode() != RagPipelineProfile.RetrievalMode.LEXICAL_ONLY
                    && (spec.requiresShadowIndex ? embeddingConfigured : embeddingReady)) {
                denseEvalVariants++;
            }
            if (Boolean.TRUE.equals(spec.profile.getEnableQueryPlanner()) && llmReady) plannerVariants++;
        }

        int estChunksPerDoc = Math.max(1, docCount == 0 ? 0 : Math.max(2, countTotalChunks(docs) / Math.max(1, docCount)));
        int estIngestEmbCalls = (mode == KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE && embeddingConfigured)
                ? reindexedVariants * docCount * estChunksPerDoc : 0;
        int estQueryEmbCalls = denseEvalVariants * effectiveCases;
        int estJudgeCalls = (req.useLlmJudge && llmReady) ? specs.size() * effectiveCases : 0;
        int estPlannerCalls = plannerVariants * effectiveCases;
        int estSeedQaCalls = (caseCount == 0 && req.autoGenerateEvalIfEmpty) ? Math.min(effectiveCases, 6) : 0;

        KnowledgeAutoTuneModels.AutoTuneEstimate est = new KnowledgeAutoTuneModels.AutoTuneEstimate();
        est.datasetId = ds.id;
        est.datasetName = ds.name;
        est.mode = mode;
        est.useLlmJudge = req.useLlmJudge;
        est.caseCount = caseCount;
        est.documentCount = docCount;
        est.variantCount = specs.size();
        est.reindexedVariantCount = reindexedVariants;
        est.estimatedEmbeddingCalls = estIngestEmbCalls + estQueryEmbCalls;
        est.estimatedJudgeCalls = estJudgeCalls;
        est.estimatedLlmCalls = estJudgeCalls + estPlannerCalls + estSeedQaCalls;
        est.embeddingConfigured = embeddingConfigured;
        est.rerankerConfigured = rerankerReady;
        est.llmConfigured = llmReady;
        est.restrictedToLexicalOnly = mode == KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL ? !embeddingReady : !embeddingConfigured;
        est.candidateVariantNames = variantNames;
        if (est.restrictedToLexicalOnly) {
            est.warnings.add("Embedding is not ready for this dataset; search space automatically restricted to pure BM25 lexical parameters.");
        }
        if (caseCount == 0) {
            est.warnings.add("Golden eval dataset is currently empty; generate or add eval cases before running.");
        }
        if (req.useLlmJudge && !llmReady) {
            est.warnings.add("LLM Judge requested but no chat model is configured.");
        }
        return est;
    }

    public KnowledgeAutoTuneModels.AutoTuneReport run(String datasetId,
                                                      KnowledgeAutoTuneModels.AutoTuneRequest request,
                                                      Consumer<KnowledgeAutoTuneModels.AutoTuneProgressEvent> progressSink,
                                                      AtomicBoolean externalCancelled) throws Exception {
        long startNs = System.nanoTime();
        KnowledgeDatasetModels.DatasetRecord ds = requireTunableDataset(datasetId);
        KnowledgeAutoTuneModels.AutoTuneRequest req = request == null ? new KnowledgeAutoTuneModels.AutoTuneRequest() : request;
        KnowledgeAutoTuneModels.TuneMode mode = req.mode == null ? KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL : req.mode;

        String runId = "tune-" + UUID.randomUUID().toString().substring(0, 8);
        AtomicBoolean runCancelled = new AtomicBoolean(false);
        activeRuns.put(runId, runCancelled);

        List<Path> tempDirsToClean = new ArrayList<Path>();
        try {
            emit(progressSink, KnowledgeAutoTuneModels.AutoTuneProgressEvent.of(
                    runId, ds.id, mode, "preparing", null, 0, 1, 0, 0, 2,
                    "Preparing auto-tune run (" + mode.name() + ") for dataset " + ds.name));
            checkCancelled(runId, ds.id, mode, runCancelled, externalCancelled, progressSink);

            KnowledgeEvalDatasetStore.EvalDatasetRecord evalRecord = evalDatasetStore.getEvalDataset(ds.id);
            if ((evalRecord.cases == null || evalRecord.cases.isEmpty()) && req.autoGenerateEvalIfEmpty) {
                evalRecord = evalDatasetStore.generateEvalDataset(
                        ds.id, Integer.valueOf(KnowledgeEvalDatasetStore.DEFAULT_GENERATED_CASES), true).evalDataset;
            }
            if (evalRecord.cases == null || evalRecord.cases.isEmpty()) {
                throw new IllegalArgumentException(
                        "Golden eval dataset is empty for '" + ds.id + "'. Generate or save eval cases first.");
            }

            EvalDataset ragEvalDataset = buildEvalDatasetForMode(evalRecord, mode);
            final int totalCases = ragEvalDataset.getCases().size();

            KnowledgeStorageContext.ScopeStores liveStores = knowledgeService.getStorage().storesFor(ds.scope);
            IEmbeddingService embService = knowledgeService.resolveEmbeddingService();
            String embModel = knowledgeService.resolveEmbeddingModel(ds.profile);
            boolean embeddingConfigured = embService != null && !isBlank(embModel);
            boolean embeddingReady = embeddingConfigured && liveStores.vectorStore.size(ds.id) > 0;

            IRerankService rerankService = knowledgeService.resolveRerankService();
            RagModelsConfig modelsCfg = knowledgeService.getRagModelsConfig();
            String rerankModel = modelsCfg != null && modelsCfg.getReranker() != null ? modelsCfg.getReranker().getModel() : null;
            boolean rerankerReady = rerankService != null && !isBlank(rerankModel);

            KnowledgeModelClientAdapter.ResolvedLlm llm = knowledgeService.resolveLiveLlm();
            boolean llmReady = llm != null && llm.isAvailable();
            if (req.useLlmJudge && !llmReady) {
                throw new IllegalArgumentException("useLlmJudge=true requires a configured active chat model.");
            }
            RagJudge judge = (req.useLlmJudge && llmReady)
                    ? ModelClientRagJudge.builder().modelClient(llm.modelClient).model(llm.modelName).build() : null;
            RagQueryPlanner queryPlanner = llmReady
                    ? ModelClientRagQueryPlanner.builder().modelClient(llm.modelClient).model(llm.modelName)
                            .rewriteEnabled(true).multiQueryEnabled(false).build() : null;

            final List<KnowledgeAutoTunePlanner.CandidateSpec> specs = KnowledgeAutoTunePlanner.buildCandidateSpecs(
                    ds.profile, mode, embeddingReady, embeddingConfigured, rerankerReady, llmReady, req.maxVariants);

            List<KnowledgeExecutionEngine.ReindexInput> reindexInputs = mode == KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE
                    ? knowledgeService.getSyncCoordinator().collectReindexInputs(ds, liveStores)
                    : Collections.<KnowledgeExecutionEngine.ReindexInput>emptyList();

            List<RagExperimentRunner.Variant> variants = new ArrayList<RagExperimentRunner.Variant>(specs.size());
            Map<String, KnowledgeAutoTunePlanner.CandidateSpec> specByName =
                    new LinkedHashMap<String, KnowledgeAutoTunePlanner.CandidateSpec>(specs.size());
            final int totalVariants = specs.size();

            for (int vIdx = 0; vIdx < totalVariants; vIdx++) {
                checkCancelled(runId, ds.id, mode, runCancelled, externalCancelled, progressSink);
                KnowledgeAutoTunePlanner.CandidateSpec spec = specs.get(vIdx);
                specByName.put(spec.name, spec);

                KnowledgeStorageContext.ScopeStores targetStores = liveStores;
                if (spec.requiresShadowIndex) {
                    int pct = 5 + (int) Math.round(25.0d * (double) vIdx / (double) Math.max(1, totalVariants));
                    emit(progressSink, KnowledgeAutoTuneModels.AutoTuneProgressEvent.of(
                            runId, ds.id, mode, "indexing_variant", spec.name, vIdx + 1, totalVariants,
                            0, totalCases, pct, "Building isolated shadow index for variant " + spec.name));
                    Path tempDir = Files.createTempDirectory("ai4j-kb-tune-" + KnowledgeStorageContext.safeSegment(spec.name) + "-");
                    tempDirsToClean.add(tempDir);
                    KnowledgeStorageContext.ScopeStores shadowStores = new KnowledgeStorageContext.ScopeStores(tempDir);
                    for (KnowledgeExecutionEngine.ReindexInput input : reindexInputs) {
                        checkCancelled(runId, ds.id, mode, runCancelled, externalCancelled, progressSink);
                        knowledgeService.getEngine().ingestDocument(
                                shadowStores, ds.id, input.document, input.source,
                                spec.profile, embService, embModel, true);
                    }
                    targetStores = shadowStores;
                }

                RagService variantRagService = createVariantRagService(
                        runId, ds.id, mode, spec, targetStores, embService, embModel,
                        rerankService, rerankModel, queryPlanner, runCancelled, externalCancelled, progressSink);

                RagBenchmarkRunner.AnswerGenerator answerGenerator = judge == null ? null
                        : new RagBenchmarkRunner.AnswerGenerator() {
                            @Override
                            public String generate(EvalCase evalCase, RagResult ragResult) {
                                String ctx = ragResult == null || ragResult.getContext() == null ? "" : ragResult.getContext().trim();
                                if (!ctx.isEmpty()) {
                                    return ctx.length() > 1600 ? ctx.substring(0, 1600) : ctx;
                                }
                                return evalCase == null || evalCase.getReferenceAnswer() == null
                                        ? "No relevant context found." : evalCase.getReferenceAnswer();
                            }
                        };

                variants.add(RagExperimentRunner.Variant.builder()
                        .name(spec.name)
                        .ragService(variantRagService)
                        .answerGenerator(answerGenerator)
                        .configSummary(KnowledgeAutoTunePlanner.profileSummaryMap(spec.profile))
                        .build());
            }

            final int evalStartPct = mode == KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE ? 30 : 10;
            final AtomicInteger completedGlobalCases = new AtomicInteger(0);
            final int totalGlobalCases = Math.max(1, totalVariants * totalCases);

            RagBenchmarkRunner.ProgressListener listener = new RagBenchmarkRunner.ProgressListener() {
                @Override
                public void onProgress(int completed, int total) {
                    int globalDone = completedGlobalCases.incrementAndGet();
                    int vIdx = Math.min(totalVariants - 1, (globalDone - 1) / Math.max(1, totalCases));
                    String vName = specs.get(vIdx).name;
                    int pct = evalStartPct + (int) Math.round((88.0d - evalStartPct) * ((double) globalDone / (double) totalGlobalCases));
                    emit(progressSink, KnowledgeAutoTuneModels.AutoTuneProgressEvent.of(
                            runId, ds.id, mode, "evaluating", vName, vIdx + 1, totalVariants,
                            completed, total, pct, "Evaluating " + vName + " (" + completed + "/" + total + ")"));
                }
            };

            RagExperimentRunner experimentRunner = RagExperimentRunner.builder()
                    .judge(judge)
                    .attributionClassifier(new FailureAttributionClassifier())
                    .concurrency(1)
                    .defaultDataset(ds.id)
                    .build();

            RagExperimentRunner.ExperimentSuiteReport suiteReport = experimentRunner.run(
                    ragEvalDataset, variants, BASELINE_VARIANT_NAME, listener);

            checkCancelled(runId, ds.id, mode, runCancelled, externalCancelled, progressSink);
            emit(progressSink, KnowledgeAutoTuneModels.AutoTuneProgressEvent.of(
                    runId, ds.id, mode, "analyzing", null, totalVariants, totalVariants,
                    totalCases, totalCases, 95, "Analyzing benchmark diff & failure attributions"));

            KnowledgeAutoTuneModels.AutoTuneReport report = KnowledgeAutoTunePlanner.assembleReport(
                    runId, ds, mode, req.useLlmJudge, embeddingConfigured,
                    mode == KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL ? !embeddingReady : !embeddingConfigured,
                    totalCases, suiteReport, specByName, startNs);

            evalDatasetStore.saveLastTuneReport(ds.id, report);

            emit(progressSink, KnowledgeAutoTuneModels.AutoTuneProgressEvent.of(
                    runId, ds.id, mode, "completed", report.recommendedVariantName, totalVariants, totalVariants,
                    totalCases, totalCases, 100, "Auto-tune completed; recommended: " + report.recommendedVariantName));
            return report;
        } finally {
            activeRuns.remove(runId);
            for (Path tempDir : tempDirsToClean) {
                LocalFileStoreSupport.deleteQuietly(tempDir);
            }
        }
    }

    public KnowledgeAutoTuneModels.ApplyTuneResponse apply(String datasetId,
                                                           KnowledgeAutoTuneModels.ApplyTuneRequest request) throws IOException {
        KnowledgeDatasetModels.DatasetRecord ds = requireTunableDataset(datasetId);
        RagPipelineProfile targetProfile = request == null ? null : request.profile;
        if (targetProfile == null) {
            KnowledgeAutoTuneModels.AutoTuneReport last = evalDatasetStore.getLastTuneReport(ds.id);
            if (last != null) {
                if (!isBlank(request == null ? null : request.variantName)) {
                    for (KnowledgeAutoTuneModels.VariantOutcome vo : last.variants) {
                        if (vo != null && request.variantName.trim().equals(vo.variantName)) {
                            targetProfile = vo.profile;
                            break;
                        }
                    }
                }
                if (targetProfile == null) {
                    targetProfile = last.recommendedProfile;
                }
            }
        }
        if (targetProfile == null) {
            throw new IllegalArgumentException("A RagPipelineProfile (or existing last tune report) is required to apply.");
        }

        RagPipelineProfile indexedBaseline = ds.indexedProfile != null ? ds.indexedProfile : ds.profile;
        RagPipelineProfile mergedTarget = KnowledgeDatasetRegistry.mergeProfileUpdate(ds.profile, null, targetProfile);
        boolean needsReindex = indexedBaseline != null && indexedBaseline.requiresReindex(mergedTarget);

        KnowledgeBaseService.UpdateDatasetRequest updateReq = new KnowledgeBaseService.UpdateDatasetRequest();
        updateReq.profile = mergedTarget;
        KnowledgeDatasetModels.DatasetView updatedView = knowledgeService.updateDataset(ds.id, updateReq);

        KnowledgeAutoTuneModels.ApplyTuneResponse resp = new KnowledgeAutoTuneModels.ApplyTuneResponse();
        resp.datasetId = ds.id;
        resp.appliedProfile = updatedView.profile;
        resp.reindexRequired = updatedView.reindexRequired || needsReindex;
        resp.hotApplied = !resp.reindexRequired;
        resp.dataset = updatedView;
        resp.message = resp.hotApplied
                ? "Retrieval parameters hot-applied with zero reindexing cost."
                : "Ingestion/chunking parameters saved; reindexRequired=true. Please confirm shadow reindex to apply to live index.";
        return resp;
    }

    private RagService createVariantRagService(final String runId,
                                               final String datasetId,
                                               final KnowledgeAutoTuneModels.TuneMode mode,
                                               final KnowledgeAutoTunePlanner.CandidateSpec spec,
                                               final KnowledgeStorageContext.ScopeStores stores,
                                               final IEmbeddingService embService,
                                               final String embModel,
                                               final IRerankService rerankService,
                                               final String rerankModel,
                                               final RagQueryPlanner queryPlanner,
                                               final AtomicBoolean runCancelled,
                                               final AtomicBoolean externalCancelled,
                                               final Consumer<KnowledgeAutoTuneModels.AutoTuneProgressEvent> progressSink) throws Exception {
        final KnowledgeExecutionEngine.LocalRagRuntime runtime = knowledgeService.getEngine().buildLocalRagRuntime(
                stores, datasetId, spec.profile, embService, embModel, rerankService, rerankModel, queryPlanner);
        final int topK = spec.profile.getTopK() != null && spec.profile.getTopK().intValue() > 0
                ? spec.profile.getTopK().intValue() : 5;
        final int searchTopK = spec.profile.getSearchTopK() != null && spec.profile.getSearchTopK().intValue() > topK
                ? spec.profile.getSearchTopK().intValue() : Math.max(topK * 3, 15);
        final Float confidenceThreshold = spec.profile.getConfidenceThreshold();
        final boolean autoAbstain = Boolean.TRUE.equals(spec.profile.getAutoAbstain());

        return new RagService() {
            @Override
            public RagResult search(RagQuery query) throws Exception {
                checkCancelled(runId, datasetId, mode, runCancelled, externalCancelled, progressSink);
                RagQuery tunedQuery = query.toBuilder()
                        .dataset(datasetId)
                        .embeddingModel(runtime.embeddingReady ? embModel : null)
                        .topK(Integer.valueOf(searchTopK))
                        .finalTopK(Integer.valueOf(topK))
                        .confidenceThreshold(confidenceThreshold)
                        .includeCitations(true)
                        .includeTrace(true)
                        .build();
                RagResult result = runtime.ragService.search(tunedQuery);
                if (autoAbstain && result != null && result.getConfidenceStatus() == RagConfidenceStatus.LOW_CONFIDENCE) {
                    return RagResult.builder()
                            .query(result.getQuery())
                            .hits(Collections.<RagHit>emptyList())
                            .context("")
                            .confidenceStatus(result.getConfidenceStatus())
                            .candidateEntities(result.getCandidateEntities())
                            .trace(result.getTrace())
                            .build();
                }
                return result;
            }
        };
    }

    private EvalDataset buildEvalDatasetForMode(KnowledgeEvalDatasetStore.EvalDatasetRecord record,
                                                KnowledgeAutoTuneModels.TuneMode mode) {
        EvalDataset raw = evalDatasetStore.toRagEvalDataset(record);
        if (mode != KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE) {
            return raw;
        }
        List<EvalCase> fairCases = new ArrayList<EvalCase>(raw.getCases().size());
        for (EvalCase ec : raw.getCases()) {
            if (ec == null) continue;
            if (ec.getExpectedDocIds() != null && !ec.getExpectedDocIds().isEmpty()) {
                fairCases.add(ec.toBuilder().expectedChunkIds(Collections.<String>emptyList()).build());
            } else {
                fairCases.add(ec);
            }
        }
        return raw.toBuilder().cases(fairCases).build();
    }

    private KnowledgeDatasetModels.DatasetRecord requireTunableDataset(String datasetId) {
        KnowledgeDatasetModels.DatasetRecord ds = knowledgeService.getRegistry().require(datasetId);
        if (ds.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            throw new IllegalArgumentException(
                    "Auto-tune is not supported for REMOTE read-only datasets: " + ds.id);
        }
        return ds;
    }

    private static void checkCancelled(String runId,
                                       String datasetId,
                                       KnowledgeAutoTuneModels.TuneMode mode,
                                       AtomicBoolean runCancelled,
                                       AtomicBoolean externalCancelled,
                                       Consumer<KnowledgeAutoTuneModels.AutoTuneProgressEvent> sink) {
        if ((runCancelled != null && runCancelled.get()) || (externalCancelled != null && externalCancelled.get())) {
            emit(sink, KnowledgeAutoTuneModels.AutoTuneProgressEvent.of(
                    runId, datasetId, mode, "cancelled", null, 0, 0, 0, 0, 0, "Auto-tune cancelled by user"));
            throw new AutoTuneCancelledException("Auto-tune run cancelled: " + runId);
        }
    }

    private static int countTotalChunks(List<LocalFileDocumentChunkStore.DocumentSummary> docs) {
        int sum = 0;
        if (docs != null) {
            for (LocalFileDocumentChunkStore.DocumentSummary d : docs) {
                if (d != null) sum += d.getChunkCount();
            }
        }
        return sum;
    }

    private static void emit(Consumer<KnowledgeAutoTuneModels.AutoTuneProgressEvent> sink,
                             KnowledgeAutoTuneModels.AutoTuneProgressEvent ev) {
        if (sink != null && ev != null) sink.accept(ev);
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    public static final class AutoTuneCancelledException extends RuntimeException {
        public AutoTuneCancelledException(String message) {
            super(message);
        }
    }
}
