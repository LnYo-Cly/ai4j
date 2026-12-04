package io.github.lnyocly.ai4j.rag.eval;

import io.github.lnyocly.ai4j.rag.EntityAliasRegistry;
import io.github.lnyocly.ai4j.rag.RagEvaluation;
import io.github.lnyocly.ai4j.rag.RagEvaluator;
import io.github.lnyocly.ai4j.rag.RagGenerationUsage;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagJudge;
import io.github.lnyocly.ai4j.rag.RagJudgeEvaluation;
import io.github.lnyocly.ai4j.rag.RagJudgeRequest;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskRequest;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskResponse;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Concurrent enterprise RAG benchmark runner that evaluates an {@link EvalDataset} against either
 * a {@link RagPipeline} or a {@link RagService} + optional {@link AnswerGenerator} and {@link RagJudge},
 * producing deterministic-order {@link BenchmarkReport} metrics including cross-entity contamination
 * rate, P50/P95 latency, token accounting, and {@link FailureAttribution}.
 */
public class RagBenchmarkRunner {

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(int completed, int total);
    }

    @FunctionalInterface
    public interface AnswerGenerator {
        String generate(EvalCase evalCase, RagResult ragResult) throws Exception;
    }

    private final RagPipeline pipeline;
    private final RagService ragService;
    private final AnswerGenerator answerGenerator;
    private final RagJudge judge;
    private final FailureAttributionClassifier attributionClassifier;
    private final EntityAliasRegistry entityAliasRegistry;
    private final RagEvaluator ragEvaluator;
    private final int concurrency;
    private final Integer evalTopK;
    private final Integer searchTopK;
    private final Integer finalTopK;
    private final String defaultDataset;
    private final String experimentLabel;
    private final Map<String, Object> configSummary;

    private RagBenchmarkRunner(Builder builder) {
        if (builder.pipeline == null && builder.ragService == null) {
            throw new IllegalArgumentException("Either pipeline or ragService is required");
        }
        this.pipeline = builder.pipeline;
        this.ragService = builder.ragService != null
                ? builder.ragService
                : (builder.pipeline == null ? null : builder.pipeline.getRagService());
        this.answerGenerator = builder.answerGenerator;
        this.judge = builder.judge;
        this.attributionClassifier = builder.attributionClassifier == null
                ? new FailureAttributionClassifier()
                : builder.attributionClassifier;
        this.entityAliasRegistry = builder.entityAliasRegistry != null
                ? builder.entityAliasRegistry
                : (builder.pipeline == null ? null : builder.pipeline.getEntityAliasRegistry());
        this.ragEvaluator = new RagEvaluator();
        this.concurrency = Math.max(1, builder.concurrency);
        this.evalTopK = builder.evalTopK;
        this.searchTopK = builder.searchTopK;
        this.finalTopK = builder.finalTopK;
        this.defaultDataset = trimToNull(builder.defaultDataset);
        this.experimentLabel = trimToNull(builder.experimentLabel) == null
                ? "benchmark"
                : builder.experimentLabel.trim();
        this.configSummary = builder.configSummary == null
                ? Collections.<String, Object>emptyMap()
                : new LinkedHashMap<String, Object>(builder.configSummary);
    }

    public static Builder builder() {
        return new Builder();
    }

    public BenchmarkReport run(EvalDataset dataset) throws Exception {
        return run(dataset, null);
    }

    public BenchmarkReport run(EvalDataset dataset, final ProgressListener progressListener) throws Exception {
        if (dataset == null) {
            throw new IllegalArgumentException("dataset must not be null");
        }
        List<EvalCase> cases = dataset.getCases() == null
                ? Collections.<EvalCase>emptyList()
                : dataset.getCases();
        final int total = cases.size();
        String runId = "run-" + UUID.randomUUID().toString().substring(0, 8);
        ExperimentSnapshot snapshot = ExperimentSnapshot.builder()
                .experimentId("exp-" + UUID.randomUUID().toString().substring(0, 8))
                .label(experimentLabel)
                .datasetName(dataset.getName())
                .datasetVersion(dataset.getVersion())
                .configSummary(configSummary)
                .timestampEpochMs(System.currentTimeMillis())
                .build();

        if (total == 0) {
            return BenchmarkReport.builder()
                    .runId(runId)
                    .snapshot(snapshot)
                    .totalCases(0)
                    .passedCases(0)
                    .attributionBreakdown(emptyAttributionMap())
                    .caseResults(Collections.<BenchmarkCaseResult>emptyList())
                    .build();
        }

        final AtomicInteger completedCounter = new AtomicInteger(0);
        List<BenchmarkCaseResult> orderedResults = new ArrayList<BenchmarkCaseResult>(total);

        if (concurrency == 1 || total == 1) {
            for (int i = 0; i < total; i++) {
                BenchmarkCaseResult result = evaluateSingleCase(cases.get(i), i);
                orderedResults.add(result);
                int done = completedCounter.incrementAndGet();
                notifyProgress(progressListener, done, total);
            }
        } else {
            int threads = Math.min(concurrency, total);
            final AtomicInteger threadIdx = new AtomicInteger(1);
            ExecutorService executor = Executors.newFixedThreadPool(threads, new ThreadFactory() {
                @Override
                public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "rag-benchmark-" + threadIdx.getAndIncrement());
                    thread.setDaemon(true);
                    return thread;
                }
            });
            try {
                List<Future<BenchmarkCaseResult>> futures = new ArrayList<Future<BenchmarkCaseResult>>(total);
                for (int i = 0; i < total; i++) {
                    final int caseIndex = i;
                    final EvalCase evalCase = cases.get(i);
                    futures.add(executor.submit(new Callable<BenchmarkCaseResult>() {
                        @Override
                        public BenchmarkCaseResult call() throws Exception {
                            BenchmarkCaseResult result = evaluateSingleCase(evalCase, caseIndex);
                            int done = completedCounter.incrementAndGet();
                            notifyProgress(progressListener, done, total);
                            return result;
                        }
                    }));
                }
                for (Future<BenchmarkCaseResult> future : futures) {
                    try {
                        orderedResults.add(future.get());
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof Exception) {
                            throw (Exception) cause;
                        }
                        throw new RuntimeException(cause);
                    }
                }
            } finally {
                executor.shutdownNow();
            }
        }

        return aggregateReport(runId, snapshot, orderedResults);
    }

    private BenchmarkCaseResult evaluateSingleCase(EvalCase evalCase, int index) throws Exception {
        String caseId = evalCase != null && trimToNull(evalCase.getCaseId()) != null
                ? evalCase.getCaseId().trim()
                : "case-" + (index + 1);
        String queryText = evalCase == null ? "" : (evalCase.getQuery() == null ? "" : evalCase.getQuery().trim());
        String datasetName = firstNonBlank(evalCase == null ? null : evalCase.getDataset(), defaultDataset);

        long startNano = System.nanoTime();
        RagResult ragResult;
        String answer = null;
        long totalTokens = 0L;

        if (pipeline != null && pipeline.getChatService() != null && answerGenerator == null) {
            RagAskRequest.RagAskRequestBuilder askBuilder = RagAskRequest.builder()
                    .query(queryText)
                    .dataset(datasetName)
                    .entityHints(evalCase == null ? null : evalCase.getTargetEntities())
                    .includeTrace(true);
            if (searchTopK != null) {
                askBuilder.topK(searchTopK);
            }
            if (finalTopK != null) {
                askBuilder.finalTopK(finalTopK);
            }
            RagAskResponse askResponse = pipeline.ask(askBuilder.build());
            ragResult = askResponse.getRagResult();
            answer = askResponse.getAnswer();
            if (askResponse.getGenerationUsage() != null && askResponse.getGenerationUsage().getTotalTokens() != null) {
                totalTokens = askResponse.getGenerationUsage().getTotalTokens().longValue();
            }
        } else {
            RagQuery.RagQueryBuilder queryBuilder = RagQuery.builder()
                    .query(queryText)
                    .dataset(datasetName)
                    .entityHints(evalCase == null ? null : evalCase.getTargetEntities())
                    .includeCitations(true)
                    .includeTrace(true);
            if (searchTopK != null) {
                queryBuilder.topK(searchTopK);
            }
            if (finalTopK != null) {
                queryBuilder.finalTopK(finalTopK);
            }
            ragResult = pipeline != null ? pipeline.search(queryBuilder.build()) : ragService.search(queryBuilder.build());
            if (answerGenerator != null) {
                answer = answerGenerator.generate(evalCase, ragResult);
            }
            if (ragResult != null && ragResult.getTrace() != null && ragResult.getTrace().getGenerationUsage() != null) {
                RagGenerationUsage usage = ragResult.getTrace().getGenerationUsage();
                if (usage.getTotalTokens() != null) {
                    totalTokens = usage.getTotalTokens().longValue();
                }
            }
        }
        long latencyMs = Math.max(0L, (System.nanoTime() - startNano) / 1_000_000L);

        List<RagHit> hits = ragResult == null || ragResult.getHits() == null
                ? Collections.<RagHit>emptyList()
                : ragResult.getHits();
        List<String> hitIds = extractHitIds(hits);
        RagEvaluation retrievalEvaluation = evaluateRetrieval(evalCase, hits);
        boolean contaminated = detectCrossEntityContamination(evalCase, hits);

        String evaluationText = trimToNull(answer) != null
                ? answer
                : (ragResult == null ? "" : (ragResult.getContext() == null ? "" : ragResult.getContext()));
        boolean mustContainPassed = checkMustContain(evaluationText, evalCase == null ? null : evalCase.getMustContain());
        boolean mustNotContainPassed = checkMustNotContain(evaluationText, evalCase == null ? null : evalCase.getMustNotContain());

        RagJudgeEvaluation judgeEvaluation = null;
        if (judge != null && trimToNull(answer) != null) {
            judgeEvaluation = judge.judge(RagJudgeRequest.builder()
                    .query(queryText)
                    .answer(answer)
                    .context(ragResult == null ? null : ragResult.getContext())
                    .hits(hits)
                    .build());
        }

        FailureAttribution attribution = attributionClassifier.classify(
                evalCase,
                ragResult,
                retrievalEvaluation,
                judgeEvaluation,
                contaminated,
                mustContainPassed,
                mustNotContainPassed
        );
        boolean passed = attribution == FailureAttribution.NONE
                && !contaminated
                && mustContainPassed
                && mustNotContainPassed;

        return BenchmarkCaseResult.builder()
                .caseId(caseId)
                .query(queryText)
                .retrievalEvaluation(retrievalEvaluation)
                .judgeEvaluation(judgeEvaluation)
                .crossEntityContaminated(contaminated)
                .mustContainPassed(mustContainPassed)
                .mustNotContainPassed(mustNotContainPassed)
                .failureAttribution(attribution)
                .passed(passed)
                .latencyMs(latencyMs)
                .totalTokens(totalTokens)
                .retrievedHitIds(hitIds)
                .answer(answer)
                .ragResult(ragResult)
                .build();
    }

    private RagEvaluation evaluateRetrieval(EvalCase evalCase, List<RagHit> hits) {
        int k = evalTopK != null && evalTopK.intValue() > 0 ? evalTopK.intValue() : hits.size();
        if (evalCase == null) {
            return ragEvaluator.evaluate(hits, Collections.<String>emptyList(), k);
        }
        List<String> expectedChunks = evalCase.getExpectedChunkIds();
        if (expectedChunks != null && !expectedChunks.isEmpty()) {
            return ragEvaluator.evaluate(hits, expectedChunks, k);
        }
        List<String> expectedDocs = evalCase.getExpectedDocIds();
        if (expectedDocs != null && !expectedDocs.isEmpty()) {
            return evaluateByDocumentIds(hits, expectedDocs, k);
        }
        return ragEvaluator.evaluate(hits, Collections.<String>emptyList(), k);
    }

    private RagEvaluation evaluateByDocumentIds(List<RagHit> hits, List<String> expectedDocIds, int topK) {
        Set<String> relevant = new LinkedHashSet<String>();
        for (String id : expectedDocIds) {
            if (trimToNull(id) != null) {
                relevant.add(id.trim());
            }
        }
        int limit = topK <= 0 ? hits.size() : Math.min(topK, hits.size());
        Set<String> matchedDocs = new LinkedHashSet<String>();
        int truePositiveCount = 0;
        double reciprocalRank = 0.0d;
        double dcg = 0.0d;
        for (int i = 0; i < limit; i++) {
            RagHit hit = hits.get(i);
            String docId = hit == null ? null : trimToNull(hit.getDocumentId());
            if (docId == null || !relevant.contains(docId) || !matchedDocs.add(docId)) {
                continue;
            }
            truePositiveCount++;
            if (reciprocalRank == 0.0d) {
                reciprocalRank = 1.0d / (i + 1);
            }
            dcg += 1.0d / (Math.log(i + 2) / Math.log(2.0d));
        }
        int idealCount = Math.min(limit, relevant.size());
        double idcg = 0.0d;
        for (int i = 0; i < idealCount; i++) {
            idcg += 1.0d / (Math.log(i + 2) / Math.log(2.0d));
        }
        double precision = limit <= 0 ? 0.0d : (double) truePositiveCount / (double) limit;
        double recall = relevant.isEmpty() ? 0.0d : (double) truePositiveCount / (double) relevant.size();
        double f1 = (precision + recall) == 0.0d ? 0.0d : 2.0d * precision * recall / (precision + recall);
        double ndcg = idcg == 0.0d ? 0.0d : dcg / idcg;
        return RagEvaluation.builder()
                .evaluatedAtK(Integer.valueOf(limit))
                .retrievedCount(Integer.valueOf(hits.size()))
                .relevantCount(Integer.valueOf(relevant.size()))
                .truePositiveCount(Integer.valueOf(truePositiveCount))
                .precisionAtK(Double.valueOf(precision))
                .recallAtK(Double.valueOf(recall))
                .f1AtK(Double.valueOf(f1))
                .mrr(Double.valueOf(reciprocalRank))
                .ndcg(Double.valueOf(ndcg))
                .build();
    }

    private boolean detectCrossEntityContamination(EvalCase evalCase, List<RagHit> hits) {
        if (evalCase == null || evalCase.getTargetEntities() == null || evalCase.getTargetEntities().isEmpty()) {
            return false;
        }
        if (hits == null || hits.isEmpty()) {
            return false;
        }
        Set<String> targetKeys = normalizeEntitySet(evalCase.getTargetEntities());
        if (targetKeys.isEmpty()) {
            return false;
        }
        for (RagHit hit : hits) {
            if (hit == null) {
                continue;
            }
            Set<String> hitEntities = extractHitEntities(hit);
            if (hitEntities.isEmpty()) {
                continue;
            }
            boolean overlapsTarget = false;
            for (String entity : hitEntities) {
                if (targetKeys.contains(entity)) {
                    overlapsTarget = true;
                    break;
                }
            }
            if (!overlapsTarget) {
                return true;
            }
        }
        return false;
    }

    private Set<String> extractHitEntities(RagHit hit) {
        Set<String> raw = new LinkedHashSet<String>();
        if (trimToNull(hit.getEntityLabel()) != null) {
            raw.add(hit.getEntityLabel().trim());
        }
        if (hit.getEntityKeys() != null) {
            for (String key : hit.getEntityKeys()) {
                if (trimToNull(key) != null) {
                    raw.add(key.trim());
                }
            }
        }
        Map<String, Object> metadata = hit.getMetadata();
        if (metadata != null && !metadata.isEmpty()) {
            Object label = metadata.get(RagMetadataKeys.ENTITY_LABEL);
            if (label != null && trimToNull(String.valueOf(label)) != null) {
                raw.add(String.valueOf(label).trim());
            }
            Object keys = metadata.get(RagMetadataKeys.ENTITY_KEYS);
            if (keys instanceof Collection) {
                for (Object item : (Collection<?>) keys) {
                    if (item != null && trimToNull(String.valueOf(item)) != null) {
                        raw.add(String.valueOf(item).trim());
                    }
                }
            } else if (keys instanceof String && trimToNull((String) keys) != null) {
                raw.add(((String) keys).trim());
            }
        }
        return normalizeEntitySet(raw);
    }

    private Set<String> normalizeEntitySet(Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new LinkedHashSet<String>();
        for (String value : values) {
            String trimmed = trimToNull(value);
            if (trimmed == null) {
                continue;
            }
            String resolved = entityAliasRegistry == null ? trimmed : entityAliasRegistry.resolve(trimmed);
            if (trimToNull(resolved) != null) {
                normalized.add(resolved.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
            }
        }
        return normalized;
    }

    private BenchmarkReport aggregateReport(String runId,
                                            ExperimentSnapshot snapshot,
                                            List<BenchmarkCaseResult> results) {
        int total = results.size();
        int passed = 0;
        int contaminated = 0;
        double sumPrecision = 0.0d;
        double sumRecall = 0.0d;
        double sumMrr = 0.0d;
        double sumNdcg = 0.0d;
        int retrievalEvaluatedCount = 0;

        double sumFaithfulness = 0.0d;
        int faithfulnessCount = 0;
        double sumContextRel = 0.0d;
        int contextRelCount = 0;
        double sumAnswerRel = 0.0d;
        int answerRelCount = 0;

        long totalTokens = 0L;
        long[] latencies = new long[total];
        Map<FailureAttribution, Integer> breakdown = emptyAttributionMap();

        for (int i = 0; i < total; i++) {
            BenchmarkCaseResult item = results.get(i);
            if (item.isPassed()) {
                passed++;
            }
            if (item.isCrossEntityContaminated()) {
                contaminated++;
            }
            latencies[i] = item.getLatencyMs();
            totalTokens += item.getTotalTokens();

            FailureAttribution attribution = item.getFailureAttribution() == null
                    ? FailureAttribution.NONE
                    : item.getFailureAttribution();
            breakdown.put(attribution, Integer.valueOf(breakdown.get(attribution).intValue() + 1));

            RagEvaluation eval = item.getRetrievalEvaluation();
            if (eval != null && eval.getRelevantCount() != null && eval.getRelevantCount().intValue() > 0) {
                retrievalEvaluatedCount++;
                sumPrecision += eval.getPrecisionAtK() == null ? 0.0d : eval.getPrecisionAtK().doubleValue();
                sumRecall += eval.getRecallAtK() == null ? 0.0d : eval.getRecallAtK().doubleValue();
                sumMrr += eval.getMrr() == null ? 0.0d : eval.getMrr().doubleValue();
                sumNdcg += eval.getNdcg() == null ? 0.0d : eval.getNdcg().doubleValue();
            }

            RagJudgeEvaluation judgeEval = item.getJudgeEvaluation();
            if (judgeEval != null) {
                if (judgeEval.getFaithfulnessScore() != null) {
                    sumFaithfulness += judgeEval.getFaithfulnessScore().doubleValue();
                    faithfulnessCount++;
                }
                if (judgeEval.getContextRelevanceScore() != null) {
                    sumContextRel += judgeEval.getContextRelevanceScore().doubleValue();
                    contextRelCount++;
                }
                if (judgeEval.getAnswerRelevanceScore() != null) {
                    sumAnswerRel += judgeEval.getAnswerRelevanceScore().doubleValue();
                    answerRelCount++;
                }
            }
        }

        Arrays.sort(latencies);
        long p50 = percentile(latencies, 0.50d);
        long p95 = percentile(latencies, 0.95d);

        return BenchmarkReport.builder()
                .runId(runId)
                .snapshot(snapshot)
                .totalCases(total)
                .passedCases(passed)
                .avgPrecisionAtK(retrievalEvaluatedCount == 0 ? 0.0d : sumPrecision / retrievalEvaluatedCount)
                .avgRecallAtK(retrievalEvaluatedCount == 0 ? 0.0d : sumRecall / retrievalEvaluatedCount)
                .avgMrr(retrievalEvaluatedCount == 0 ? 0.0d : sumMrr / retrievalEvaluatedCount)
                .avgNdcg(retrievalEvaluatedCount == 0 ? 0.0d : sumNdcg / retrievalEvaluatedCount)
                .crossEntityContaminationRate(total == 0 ? 0.0d : (double) contaminated / (double) total)
                .avgFaithfulness(faithfulnessCount == 0 ? 0.0d : sumFaithfulness / faithfulnessCount)
                .avgContextRelevance(contextRelCount == 0 ? 0.0d : sumContextRel / contextRelCount)
                .avgAnswerRelevance(answerRelCount == 0 ? 0.0d : sumAnswerRel / answerRelCount)
                .p50LatencyMs(p50)
                .p95LatencyMs(p95)
                .totalTokens(totalTokens)
                .attributionBreakdown(breakdown)
                .caseResults(results)
                .build();
    }

    private static long percentile(long[] sortedValues, double quantile) {
        if (sortedValues == null || sortedValues.length == 0) {
            return 0L;
        }
        int rank = (int) Math.ceil(quantile * sortedValues.length) - 1;
        int clamped = Math.max(0, Math.min(sortedValues.length - 1, rank));
        return sortedValues[clamped];
    }

    private static Map<FailureAttribution, Integer> emptyAttributionMap() {
        Map<FailureAttribution, Integer> map = new EnumMap<FailureAttribution, Integer>(FailureAttribution.class);
        for (FailureAttribution attribution : FailureAttribution.values()) {
            map.put(attribution, Integer.valueOf(0));
        }
        return map;
    }

    private static boolean checkMustContain(String text, List<String> mustContain) {
        if (mustContain == null || mustContain.isEmpty()) {
            return true;
        }
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        for (String term : mustContain) {
            String trimmed = trimToNull(term);
            if (trimmed != null && !lower.contains(trimmed.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    private static boolean checkMustNotContain(String text, List<String> mustNotContain) {
        if (mustNotContain == null || mustNotContain.isEmpty()) {
            return true;
        }
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        for (String term : mustNotContain) {
            String trimmed = trimToNull(term);
            if (trimmed != null && lower.contains(trimmed.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    private static List<String> extractHitIds(List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> ids = new ArrayList<String>(hits.size());
        for (RagHit hit : hits) {
            if (hit == null) {
                continue;
            }
            if (trimToNull(hit.getId()) != null) {
                ids.add(hit.getId().trim());
            } else if (trimToNull(hit.getDocumentId()) != null) {
                ids.add(hit.getDocumentId().trim());
            }
        }
        return ids;
    }

    private static void notifyProgress(ProgressListener listener, int completed, int total) {
        if (listener != null) {
            listener.onProgress(completed, total);
        }
    }

    private static String firstNonBlank(String first, String second) {
        String trimmedFirst = trimToNull(first);
        return trimmedFirst != null ? trimmedFirst : trimToNull(second);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {

        private RagPipeline pipeline;
        private RagService ragService;
        private AnswerGenerator answerGenerator;
        private RagJudge judge;
        private FailureAttributionClassifier attributionClassifier;
        private EntityAliasRegistry entityAliasRegistry;
        private int concurrency = 4;
        private Integer evalTopK;
        private Integer searchTopK;
        private Integer finalTopK;
        private String defaultDataset;
        private String experimentLabel = "benchmark";
        private Map<String, Object> configSummary;

        private Builder() {
        }

        public Builder pipeline(RagPipeline pipeline) {
            this.pipeline = pipeline;
            return this;
        }

        public Builder ragService(RagService ragService) {
            this.ragService = ragService;
            return this;
        }

        public Builder answerGenerator(AnswerGenerator answerGenerator) {
            this.answerGenerator = answerGenerator;
            return this;
        }

        public Builder judge(RagJudge judge) {
            this.judge = judge;
            return this;
        }

        public Builder attributionClassifier(FailureAttributionClassifier attributionClassifier) {
            this.attributionClassifier = attributionClassifier;
            return this;
        }

        public Builder entityAliasRegistry(EntityAliasRegistry entityAliasRegistry) {
            this.entityAliasRegistry = entityAliasRegistry;
            return this;
        }

        public Builder concurrency(int concurrency) {
            this.concurrency = concurrency;
            return this;
        }

        public Builder evalTopK(Integer evalTopK) {
            this.evalTopK = evalTopK;
            return this;
        }

        public Builder searchTopK(Integer searchTopK) {
            this.searchTopK = searchTopK;
            return this;
        }

        public Builder finalTopK(Integer finalTopK) {
            this.finalTopK = finalTopK;
            return this;
        }

        public Builder defaultDataset(String defaultDataset) {
            this.defaultDataset = defaultDataset;
            return this;
        }

        public Builder experimentLabel(String experimentLabel) {
            this.experimentLabel = experimentLabel;
            return this;
        }

        public Builder configSummary(Map<String, Object> configSummary) {
            this.configSummary = configSummary;
            return this;
        }

        public RagBenchmarkRunner build() {
            return new RagBenchmarkRunner(this);
        }
    }
}
