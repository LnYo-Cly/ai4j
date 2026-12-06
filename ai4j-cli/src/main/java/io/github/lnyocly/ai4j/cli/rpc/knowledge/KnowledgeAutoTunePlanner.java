package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.eval.BenchmarkDiffReport;
import io.github.lnyocly.ai4j.rag.eval.BenchmarkReport;
import io.github.lnyocly.ai4j.rag.eval.FailureAttribution;
import io.github.lnyocly.ai4j.rag.eval.RagExperimentRunner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Candidate search-space planner and benchmark report / bilingual attribution synthesizer for
 * {@link KnowledgeAutoTuneService}.
 */
final class KnowledgeAutoTunePlanner {

    private KnowledgeAutoTunePlanner() {
    }

    static final class CandidateSpec {
        final String name;
        final String label;
        final String description;
        final RagPipelineProfile profile;
        final boolean requiresShadowIndex;

        CandidateSpec(String name, String label, String description, RagPipelineProfile profile, boolean requiresShadowIndex) {
            this.name = name;
            this.label = label;
            this.description = description;
            this.profile = profile;
            this.requiresShadowIndex = requiresShadowIndex;
        }
    }

    static List<CandidateSpec> buildCandidateSpecs(RagPipelineProfile currentProfile,
                                                   KnowledgeAutoTuneModels.TuneMode mode,
                                                   boolean embeddingReady,
                                                   boolean embeddingConfigured,
                                                   boolean rerankerReady,
                                                   boolean llmReady,
                                                   Integer requestedMaxVariants) {
        RagPipelineProfile base = currentProfile == null ? RagPipelineProfile.autoRouting() : currentProfile.toBuilder().build();
        RagPipelineProfile baselineProfile = base;
        if (!embeddingReady) {
            baselineProfile = baselineProfile.toBuilder()
                    .retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                    .enableQueryPlanner(Boolean.FALSE)
                    .build();
        }
        if (!embeddingReady && mode == KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL) {
            base = baselineProfile;
        } else if (!embeddingConfigured && mode == KnowledgeAutoTuneModels.TuneMode.DEEP_PIPELINE) {
            base = base.toBuilder()
                    .retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                    .enableQueryPlanner(Boolean.FALSE)
                    .build();
        }

        List<CandidateSpec> specs = new ArrayList<CandidateSpec>();
        specs.add(new CandidateSpec(KnowledgeAutoTuneService.BASELINE_VARIANT_NAME, "Current Baseline",
                "Existing dataset pipeline profile", baselineProfile, false));

        if (mode == KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL) {
            if (embeddingReady) {
                addHybridFastVariants(specs, base, rerankerReady, llmReady);
            } else {
                addLexicalFastVariants(specs, base, rerankerReady);
            }
        } else {
            addDeepPipelineVariants(specs, base, embeddingConfigured);
        }

        if (requestedMaxVariants != null && requestedMaxVariants.intValue() >= 2 && requestedMaxVariants.intValue() < specs.size()) {
            return new ArrayList<CandidateSpec>(specs.subList(0, requestedMaxVariants.intValue()));
        }
        return specs;
    }

    private static void addHybridFastVariants(List<CandidateSpec> specs,
                                              RagPipelineProfile base,
                                              boolean rerankerReady,
                                              boolean llmReady) {
        specs.add(new CandidateSpec("hybrid-balanced-top6", "Hybrid Balanced (Top-6)",
                "Balanced hybrid fusion (0.60 vector) with wider recall window",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                        .hybridVectorWeight(Double.valueOf(0.60d)).topK(Integer.valueOf(6))
                        .searchTopK(Integer.valueOf(24)).confidenceThreshold(Float.valueOf(0.25f))
                        .autoAbstain(Boolean.FALSE).enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        specs.add(new CandidateSpec("hybrid-lexical-boost", "Hybrid Lexical-Boost",
                "Lexical-favored hybrid fusion (0.35 vector) for exact identifiers & terms",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                        .hybridVectorWeight(Double.valueOf(0.35d)).topK(Integer.valueOf(6))
                        .searchTopK(Integer.valueOf(24)).confidenceThreshold(Float.valueOf(0.20f))
                        .autoAbstain(Boolean.FALSE).enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        specs.add(new CandidateSpec("hybrid-dense-boost", "Hybrid Dense-Boost",
                "Semantic-favored hybrid fusion (0.80 vector) with stricter confidence gating",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                        .hybridVectorWeight(Double.valueOf(0.80d)).topK(Integer.valueOf(5))
                        .searchTopK(Integer.valueOf(20)).confidenceThreshold(Float.valueOf(0.30f))
                        .autoAbstain(Boolean.FALSE).enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        specs.add(new CandidateSpec("lexical-wide-top8", "Pure BM25 Wide (Top-8)",
                "Pure lexical BM25 with expanded topK=8 for high keyword recall",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                        .topK(Integer.valueOf(8)).searchTopK(Integer.valueOf(28))
                        .confidenceThreshold(Float.valueOf(0.15f)).autoAbstain(Boolean.FALSE)
                        .enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        if (rerankerReady) {
            specs.add(new CandidateSpec("hybrid-rerank-top5", "Hybrid + Reranker",
                    "Wide candidate recall (30) followed by cross-encoder reranking to Top-5",
                    base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                            .hybridVectorWeight(Double.valueOf(0.55d)).topK(Integer.valueOf(5))
                            .searchTopK(Integer.valueOf(30)).enableReranker(Boolean.TRUE)
                            .confidenceThreshold(Float.valueOf(0.25f)).autoAbstain(Boolean.FALSE).build(),
                    false));
        } else if (llmReady) {
            specs.add(new CandidateSpec("hybrid-query-planner", "Hybrid + Query Planner",
                    "LLM query rewrite + balanced hybrid retrieval",
                    base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.HYBRID)
                            .hybridVectorWeight(Double.valueOf(0.60d)).topK(Integer.valueOf(6))
                            .searchTopK(Integer.valueOf(24)).enableQueryPlanner(Boolean.TRUE)
                            .confidenceThreshold(Float.valueOf(0.25f)).autoAbstain(Boolean.FALSE).build(),
                    false));
        }
    }

    private static void addLexicalFastVariants(List<CandidateSpec> specs,
                                               RagPipelineProfile base,
                                               boolean rerankerReady) {
        specs.add(new CandidateSpec("bm25-compact-top3", "BM25 Focused (Top-3)",
                "Compact BM25 Top-3 for higher precision and minimal context noise",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                        .topK(Integer.valueOf(3)).searchTopK(Integer.valueOf(12))
                        .confidenceThreshold(Float.valueOf(0.25f)).autoAbstain(Boolean.FALSE)
                        .enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        specs.add(new CandidateSpec("bm25-balanced-top5", "BM25 Balanced (Top-5)",
                "Balanced BM25 Top-5 / searchTopK=20",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                        .topK(Integer.valueOf(5)).searchTopK(Integer.valueOf(20))
                        .confidenceThreshold(Float.valueOf(0.20f)).autoAbstain(Boolean.FALSE)
                        .enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        specs.add(new CandidateSpec("bm25-wide-top8", "BM25 Wide Recall (Top-8)",
                "Expanded BM25 recall window (Top-8 / searchTopK=30) to reduce retrieval misses",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                        .topK(Integer.valueOf(8)).searchTopK(Integer.valueOf(30))
                        .confidenceThreshold(Float.valueOf(0.15f)).autoAbstain(Boolean.FALSE)
                        .enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        specs.add(new CandidateSpec("bm25-strict-abstain", "BM25 Strict Abstain",
                "BM25 Top-5 with stricter confidence threshold (0.35) and auto-abstain enabled",
                base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                        .topK(Integer.valueOf(5)).searchTopK(Integer.valueOf(20))
                        .confidenceThreshold(Float.valueOf(0.35f)).autoAbstain(Boolean.TRUE)
                        .enableReranker(Boolean.FALSE).enableQueryPlanner(Boolean.FALSE).build(),
                false));
        if (rerankerReady) {
            specs.add(new CandidateSpec("bm25-rerank-top5", "BM25 + Reranker",
                    "BM25 wide candidate recall (30) refined with cross-encoder reranker",
                    base.toBuilder().retrievalMode(RagPipelineProfile.RetrievalMode.LEXICAL_ONLY)
                            .topK(Integer.valueOf(5)).searchTopK(Integer.valueOf(30))
                            .enableReranker(Boolean.TRUE).confidenceThreshold(Float.valueOf(0.25f))
                            .autoAbstain(Boolean.FALSE).build(),
                    false));
        }
    }

    private static void addDeepPipelineVariants(List<CandidateSpec> specs,
                                                RagPipelineProfile base,
                                                boolean embeddingConfigured) {
        RagPipelineProfile.RetrievalMode effMode = embeddingConfigured
                ? RagPipelineProfile.RetrievalMode.HYBRID
                : RagPipelineProfile.RetrievalMode.LEXICAL_ONLY;
        specs.add(new CandidateSpec("fast-wide-recall", "Live Index Wide Recall",
                "Current chunks with expanded Top-8 / searchTopK=28 retrieval",
                base.toBuilder().retrievalMode(effMode).topK(Integer.valueOf(8))
                        .searchTopK(Integer.valueOf(28)).confidenceThreshold(Float.valueOf(0.20f))
                        .autoAbstain(Boolean.FALSE).build(),
                false));
        specs.add(new CandidateSpec("chunk-markdown-700", "Markdown Structure (700/120)",
                "Heading-aware Markdown chunking (700 chars, 120 overlap) in isolated shadow index",
                base.toBuilder().chunker(RagPipelineProfile.ChunkerStrategy.MARKDOWN_STRUCTURE)
                        .chunkSize(Integer.valueOf(700)).chunkOverlap(Integer.valueOf(120))
                        .retrievalMode(effMode).topK(Integer.valueOf(6)).searchTopK(Integer.valueOf(24))
                        .confidenceThreshold(Float.valueOf(0.20f)).autoAbstain(Boolean.FALSE).build(),
                true));
        specs.add(new CandidateSpec("chunk-parent-child-600", "Parent-Child (600/100)",
                "Fine child retrieval + full parent expansion in isolated shadow index",
                base.toBuilder().chunker(RagPipelineProfile.ChunkerStrategy.PARENT_CHILD)
                        .chunkSize(Integer.valueOf(600)).chunkOverlap(Integer.valueOf(100))
                        .retrievalMode(effMode).topK(Integer.valueOf(6)).searchTopK(Integer.valueOf(24))
                        .confidenceThreshold(Float.valueOf(0.20f)).autoAbstain(Boolean.FALSE).build(),
                true));
        specs.add(new CandidateSpec("chunk-table-aware-1000", "Table-Aware (1000/100)",
                "Preserves Markdown tables intact while chunking prose in isolated shadow index",
                base.toBuilder().chunker(RagPipelineProfile.ChunkerStrategy.TABLE_AWARE)
                        .chunkSize(Integer.valueOf(1000)).chunkOverlap(Integer.valueOf(100))
                        .retrievalMode(effMode).topK(Integer.valueOf(6)).searchTopK(Integer.valueOf(24))
                        .confidenceThreshold(Float.valueOf(0.20f)).autoAbstain(Boolean.FALSE).build(),
                true));
        specs.add(new CandidateSpec("chunk-auto-routing-1000", "Auto-Routing (1000/150)",
                "Automatic table/Markdown/prose chunk routing in isolated shadow index",
                base.toBuilder().chunker(RagPipelineProfile.ChunkerStrategy.AUTO_ROUTING)
                        .chunkSize(Integer.valueOf(1000)).chunkOverlap(Integer.valueOf(150))
                        .retrievalMode(effMode).topK(Integer.valueOf(6)).searchTopK(Integer.valueOf(24))
                        .confidenceThreshold(Float.valueOf(0.20f)).autoAbstain(Boolean.FALSE).build(),
                true));
    }

    static KnowledgeAutoTuneModels.AutoTuneReport assembleReport(String runId,
                                                                 KnowledgeDatasetModels.DatasetRecord ds,
                                                                 KnowledgeAutoTuneModels.TuneMode mode,
                                                                 boolean useLlmJudge,
                                                                 boolean embeddingConfigured,
                                                                 boolean restrictedToLexicalOnly,
                                                                 int caseCount,
                                                                 RagExperimentRunner.ExperimentSuiteReport suiteReport,
                                                                 Map<String, CandidateSpec> specByName,
                                                                 long startNs) {
        List<BenchmarkReport> ranked = suiteReport.getRankedReports() == null
                ? Collections.<BenchmarkReport>emptyList() : suiteReport.getRankedReports();
        Map<String, BenchmarkDiffReport> diffs = suiteReport.getDiffsVsBaseline() == null
                ? Collections.<String, BenchmarkDiffReport>emptyMap() : suiteReport.getDiffsVsBaseline();

        BenchmarkReport baselineReport = null;
        for (BenchmarkReport r : suiteReport.getReports()) {
            if (r != null && r.getSnapshot() != null
                    && KnowledgeAutoTuneService.BASELINE_VARIANT_NAME.equals(r.getSnapshot().getLabel())) {
                baselineReport = r;
                break;
            }
        }
        BenchmarkReport winner = ranked.isEmpty() ? baselineReport : ranked.get(0);
        String winnerName = winner != null && winner.getSnapshot() != null
                ? winner.getSnapshot().getLabel() : KnowledgeAutoTuneService.BASELINE_VARIANT_NAME;
        CandidateSpec winnerSpec = specByName.get(winnerName);
        RagPipelineProfile indexedBaseline = ds.indexedProfile != null ? ds.indexedProfile : ds.profile;

        List<KnowledgeAutoTuneModels.VariantOutcome> outcomes = new ArrayList<KnowledgeAutoTuneModels.VariantOutcome>(ranked.size());
        for (int i = 0; i < ranked.size(); i++) {
            BenchmarkReport br = ranked.get(i);
            String vName = br.getSnapshot() == null ? ("variant-" + (i + 1)) : br.getSnapshot().getLabel();
            CandidateSpec spec = specByName.get(vName);
            KnowledgeAutoTuneModels.VariantOutcome vo = new KnowledgeAutoTuneModels.VariantOutcome();
            vo.variantName = vName;
            vo.label = spec == null ? vName : spec.label;
            vo.description = spec == null ? "" : spec.description;
            vo.rank = i + 1;
            vo.baseline = KnowledgeAutoTuneService.BASELINE_VARIANT_NAME.equals(vName);
            vo.recommended = vName.equals(winnerName);
            vo.profile = spec == null ? ds.profile : spec.profile;
            vo.requiresReindex = indexedBaseline != null && vo.profile != null && indexedBaseline.requiresReindex(vo.profile);
            vo.metrics = toVariantMetrics(br);
            vo.diffVsBaseline = vo.baseline ? new KnowledgeAutoTuneModels.MetricDiff() : toMetricDiff(diffs.get(vName));
            vo.attributionExplanation = explainAttribution(vo.metrics);
            outcomes.add(vo);
        }

        KnowledgeAutoTuneModels.VariantMetrics baseMetrics = baselineReport == null ? null : toVariantMetrics(baselineReport);
        KnowledgeAutoTuneModels.VariantMetrics recMetrics = winner == null ? baseMetrics : toVariantMetrics(winner);
        KnowledgeAutoTuneModels.MetricDiff recDiff = KnowledgeAutoTuneService.BASELINE_VARIANT_NAME.equals(winnerName)
                ? new KnowledgeAutoTuneModels.MetricDiff() : toMetricDiff(diffs.get(winnerName));

        KnowledgeAutoTuneModels.AutoTuneReport report = new KnowledgeAutoTuneModels.AutoTuneReport();
        report.runId = runId;
        report.datasetId = ds.id;
        report.datasetName = ds.name;
        report.mode = mode;
        report.useLlmJudge = useLlmJudge;
        report.embeddingConfigured = embeddingConfigured;
        report.restrictedToLexicalOnly = restrictedToLexicalOnly;
        report.caseCount = caseCount;
        report.variantCount = outcomes.size();
        report.baselineName = KnowledgeAutoTuneService.BASELINE_VARIANT_NAME;
        report.recommendedVariantName = winnerName;
        report.recommendedProfile = winnerSpec == null ? ds.profile : winnerSpec.profile;
        report.reindexRequired = indexedBaseline != null && report.recommendedProfile != null
                && indexedBaseline.requiresReindex(report.recommendedProfile);
        report.baselineMetrics = baseMetrics;
        report.recommendedMetrics = recMetrics;
        report.recommendedDiff = recDiff;
        report.variants = outcomes;
        report.attributionInsights = buildAttributionInsights(baseMetrics, recMetrics, mode);
        report.summaryZh = buildSummaryZh(winnerSpec, winnerName, recMetrics, recDiff, report.reindexRequired, restrictedToLexicalOnly);
        report.summaryEn = buildSummaryEn(winnerSpec, winnerName, recMetrics, recDiff, report.reindexRequired, restrictedToLexicalOnly);
        report.elapsedMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
        report.completedAt = System.currentTimeMillis();
        return report;
    }

    static Map<String, Object> profileSummaryMap(RagPipelineProfile p) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        if (p == null) {
            return m;
        }
        if (p.getChunker() != null) m.put("chunker", p.getChunker().name());
        if (p.getChunkSize() != null) m.put("chunkSize", p.getChunkSize());
        if (p.getChunkOverlap() != null) m.put("chunkOverlap", p.getChunkOverlap());
        if (p.getRetrievalMode() != null) m.put("retrievalMode", p.getRetrievalMode().name());
        if (p.getTopK() != null) m.put("topK", p.getTopK());
        if (p.getSearchTopK() != null) m.put("searchTopK", p.getSearchTopK());
        if (p.getHybridVectorWeight() != null) m.put("hybridVectorWeight", p.getHybridVectorWeight());
        if (p.getEnableReranker() != null) m.put("enableReranker", p.getEnableReranker());
        if (p.getEnableQueryPlanner() != null) m.put("enableQueryPlanner", p.getEnableQueryPlanner());
        if (p.getConfidenceThreshold() != null) m.put("confidenceThreshold", p.getConfidenceThreshold());
        if (p.getAutoAbstain() != null) m.put("autoAbstain", p.getAutoAbstain());
        return m;
    }

    private static KnowledgeAutoTuneModels.VariantMetrics toVariantMetrics(BenchmarkReport r) {
        KnowledgeAutoTuneModels.VariantMetrics m = new KnowledgeAutoTuneModels.VariantMetrics();
        m.totalCases = r.getTotalCases();
        m.passedCases = r.getPassedCases();
        m.passRate = round4(r.getPassRate());
        m.avgRecallAtK = round4(r.getAvgRecallAtK());
        m.avgMrr = round4(r.getAvgMrr());
        m.avgNdcg = round4(r.getAvgNdcg());
        m.avgPrecisionAtK = round4(r.getAvgPrecisionAtK());
        m.crossEntityContaminationRate = round4(r.getCrossEntityContaminationRate());
        m.avgFaithfulness = round4(r.getAvgFaithfulness());
        m.avgContextRelevance = round4(r.getAvgContextRelevance());
        m.avgAnswerRelevance = round4(r.getAvgAnswerRelevance());
        m.p50LatencyMs = r.getP50LatencyMs();
        m.p95LatencyMs = r.getP95LatencyMs();
        m.totalTokens = r.getTotalTokens();
        if (r.getAttributionBreakdown() != null) {
            for (Map.Entry<FailureAttribution, Integer> e : r.getAttributionBreakdown().entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue().intValue() > 0) {
                    m.attributionBreakdown.put(e.getKey().name(), e.getValue());
                }
            }
        }
        return m;
    }

    private static KnowledgeAutoTuneModels.MetricDiff toMetricDiff(BenchmarkDiffReport d) {
        KnowledgeAutoTuneModels.MetricDiff m = new KnowledgeAutoTuneModels.MetricDiff();
        if (d == null) {
            return m;
        }
        m.passRateDelta = round4(d.getPassRateDelta());
        m.recallAtKDelta = round4(d.getRecallAtKDelta());
        m.mrrDelta = round4(d.getMrrDelta());
        m.ndcgDelta = round4(d.getNdcgDelta());
        m.precisionAtKDelta = round4(d.getPrecisionAtKDelta());
        m.faithfulnessDelta = round4(d.getFaithfulnessDelta());
        m.p50LatencyMsDelta = d.getP50LatencyMsDelta();
        m.p95LatencyMsDelta = d.getP95LatencyMsDelta();
        m.improvedCount = d.getImprovedCount();
        m.regressedCount = d.getRegressedCount();
        m.unchangedCount = d.getUnchangedCount();
        return m;
    }

    private static List<String> buildAttributionInsights(KnowledgeAutoTuneModels.VariantMetrics base,
                                                         KnowledgeAutoTuneModels.VariantMetrics rec,
                                                         KnowledgeAutoTuneModels.TuneMode mode) {
        List<String> insights = new ArrayList<String>();
        if (base == null) {
            return insights;
        }
        int baseMiss = countAttr(base, FailureAttribution.RETRIEVAL_MISS);
        int recMiss = countAttr(rec, FailureAttribution.RETRIEVAL_MISS);
        if (baseMiss > 0) {
            insights.add(recMiss < baseMiss
                    ? "RETRIEVAL_MISS reduced from " + baseMiss + " to " + recMiss + " via wider recall / weight tuning."
                    : "RETRIEVAL_MISS remains (" + recMiss + " cases); consider configuring Embedding or enriching queries.");
        }
        int baseIngest = countAttr(base, FailureAttribution.INGESTION_DEFECT);
        int recIngest = countAttr(rec, FailureAttribution.INGESTION_DEFECT);
        if (baseIngest > 0) {
            insights.add(mode == KnowledgeAutoTuneModels.TuneMode.FAST_RETRIEVAL
                    ? "INGESTION_DEFECT detected (" + baseIngest + " cases); run DEEP_PIPELINE mode to compare chunking strategies."
                    : "INGESTION_DEFECT changed from " + baseIngest + " to " + recIngest + " across shadow chunking strategies.");
        }
        int baseRerank = countAttr(base, FailureAttribution.RERANK_ORDER_ERROR);
        if (baseRerank > 0) {
            insights.add("RERANK_ORDER_ERROR observed (" + baseRerank + " cases); review reranker ordering or topK cutoff.");
        }
        if (insights.isEmpty()) {
            insights.add("No major retrieval or ingestion defects diagnosed on the current golden eval set.");
        }
        return insights;
    }

    private static String explainAttribution(KnowledgeAutoTuneModels.VariantMetrics m) {
        if (m == null || m.attributionBreakdown == null || m.attributionBreakdown.isEmpty()) {
            return "All evaluated cases passed.";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : m.attributionBreakdown.entrySet()) {
            if ("NONE".equals(e.getKey()) || e.getValue() == null || e.getValue().intValue() <= 0) {
                continue;
            }
            if (sb.length() > 0) sb.append(", ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.length() == 0 ? "All evaluated cases passed." : ("Failures: " + sb.toString());
    }

    private static String buildSummaryZh(CandidateSpec winner,
                                         String winnerName,
                                         KnowledgeAutoTuneModels.VariantMetrics rec,
                                         KnowledgeAutoTuneModels.MetricDiff diff,
                                         boolean reindexRequired,
                                         boolean lexicalOnly) {
        String label = winner == null ? winnerName : winner.label;
        StringBuilder sb = new StringBuilder();
        sb.append(KnowledgeAutoTuneService.BASELINE_VARIANT_NAME.equals(winnerName)
                ? "当前基线配置已是本次评测最优方案"
                : ("推荐方案「" + label + "」"));
        if (rec != null) {
            sb.append(String.format(Locale.ROOT,
                    "：Recall@K %.1f%% (%+.1f%%)、MRR %.1f%% (%+.1f%%)、nDCG %.1f%% (%+.1f%%)、通过率 %.1f%% (%+.1f%%)、P95 %dms。",
                    rec.avgRecallAtK * 100.0d, diff.recallAtKDelta * 100.0d,
                    rec.avgMrr * 100.0d, diff.mrrDelta * 100.0d,
                    rec.avgNdcg * 100.0d, diff.ndcgDelta * 100.0d,
                    rec.passRate * 100.0d, diff.passRateDelta * 100.0d,
                    rec.p95LatencyMs));
        }
        if (lexicalOnly) {
            sb.append("未配置 Embedding，已自动收敛为纯 BM25 参数空间。");
        }
        sb.append(reindexRequired ? "采纳后需执行影子重建以生效切分变更。" : "采纳后仅热更新检索参数，零重建成本。");
        return sb.toString();
    }

    private static String buildSummaryEn(CandidateSpec winner,
                                         String winnerName,
                                         KnowledgeAutoTuneModels.VariantMetrics rec,
                                         KnowledgeAutoTuneModels.MetricDiff diff,
                                         boolean reindexRequired,
                                         boolean lexicalOnly) {
        String label = winner == null ? winnerName : winner.label;
        StringBuilder sb = new StringBuilder();
        sb.append(KnowledgeAutoTuneService.BASELINE_VARIANT_NAME.equals(winnerName)
                ? "Current baseline already ranks #1"
                : ("Recommended '" + label + "'"));
        if (rec != null) {
            sb.append(String.format(Locale.ROOT,
                    ": Recall@K %.1f%% (%+.1f%%), MRR %.1f%% (%+.1f%%), nDCG %.1f%% (%+.1f%%), passRate %.1f%% (%+.1f%%), P95 %dms. ",
                    rec.avgRecallAtK * 100.0d, diff.recallAtKDelta * 100.0d,
                    rec.avgMrr * 100.0d, diff.mrrDelta * 100.0d,
                    rec.avgNdcg * 100.0d, diff.ndcgDelta * 100.0d,
                    rec.passRate * 100.0d, diff.passRateDelta * 100.0d,
                    rec.p95LatencyMs));
        }
        if (lexicalOnly) {
            sb.append("Embedding unavailable; search space restricted to BM25 parameters. ");
        }
        sb.append(reindexRequired
                ? "Applying requires shadow reindex for chunking changes."
                : "Hot-applies retrieval settings immediately with zero reindex cost.");
        return sb.toString();
    }

    private static int countAttr(KnowledgeAutoTuneModels.VariantMetrics m, FailureAttribution attr) {
        if (m == null || m.attributionBreakdown == null || attr == null) return 0;
        Integer v = m.attributionBreakdown.get(attr.name());
        return v == null ? 0 : v.intValue();
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }
}
