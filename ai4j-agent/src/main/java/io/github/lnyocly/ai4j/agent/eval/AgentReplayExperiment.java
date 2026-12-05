package io.github.lnyocly.ai4j.agent.eval;

import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.replay.NodeIoRecord;
import io.github.lnyocly.ai4j.agent.replay.NodeReplayer;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Runs deterministic single-variable A/B replay experiments (e.g. System Prompt A vs B,
 * Model A vs B, or RAG/Tool config A vs B) over a suite of {@link AgentEvalCase}s using
 * {@link NodeReplayer} or a custom {@link ReplayRunner}, producing an
 * {@link AgentReplayComparisonReport} with improved/regressed counts and latency/token deltas.
 */
public class AgentReplayExperiment {

    private static final double DEFAULT_DELTA_EPSILON = 1e-6d;

    @FunctionalInterface
    public interface ReplayRunner {
        AgentReplayComparisonReport.ReplayOutcome run(AgentEvalCase evalCase, String variantName) throws Exception;
    }

    @FunctionalInterface
    public interface CaseEvaluator {
        double score(AgentEvalCase evalCase, AgentReplayComparisonReport.ReplayOutcome outcome);
    }

    private final String experimentName;
    private final String baselineVariantName;
    private final ReplayRunner baselineRunner;
    private final String candidateVariantName;
    private final ReplayRunner candidateRunner;
    private final CaseEvaluator evaluator;
    private final double deltaEpsilon;

    private AgentReplayExperiment(Builder builder) {
        if (builder.baselineRunner == null) {
            throw new IllegalArgumentException("baselineRunner is required");
        }
        if (builder.candidateRunner == null) {
            throw new IllegalArgumentException("candidateRunner is required");
        }
        this.experimentName = isBlank(builder.experimentName) ? "agent-replay-ab" : builder.experimentName.trim();
        this.baselineVariantName = isBlank(builder.baselineVariantName) ? "baseline" : builder.baselineVariantName.trim();
        this.baselineRunner = builder.baselineRunner;
        this.candidateVariantName = isBlank(builder.candidateVariantName) ? "candidate" : builder.candidateVariantName.trim();
        this.candidateRunner = builder.candidateRunner;
        this.evaluator = builder.evaluator == null ? defaultEvaluator() : builder.evaluator;
        this.deltaEpsilon = builder.deltaEpsilon <= 0.0d ? DEFAULT_DELTA_EPSILON : builder.deltaEpsilon;
    }

    /**
     * Executes baseline and candidate variants across every case in {@code evalCases} and aggregates
     * score, improvement/regression counts, latency, and token deltas.
     */
    public AgentReplayComparisonReport run(List<AgentEvalCase> evalCases) {
        if (evalCases == null || evalCases.isEmpty()) {
            return AgentReplayComparisonReport.builder()
                    .experimentName(experimentName)
                    .baselineVariantName(baselineVariantName)
                    .candidateVariantName(candidateVariantName)
                    .totalCases(0)
                    .cases(Collections.<AgentReplayComparisonReport.CaseComparison>emptyList())
                    .build();
        }

        List<AgentReplayComparisonReport.CaseComparison> comparisons =
                new ArrayList<AgentReplayComparisonReport.CaseComparison>(evalCases.size());

        int improved = 0;
        int regressed = 0;
        int unchanged = 0;
        double sumBaselineScore = 0.0d;
        double sumCandidateScore = 0.0d;
        long sumBaselineLatency = 0L;
        long sumCandidateLatency = 0L;
        long sumBaselineTokens = 0L;
        long sumCandidateTokens = 0L;

        for (AgentEvalCase evalCase : evalCases) {
            if (evalCase == null) {
                continue;
            }
            AgentReplayComparisonReport.ReplayOutcome baseOut = safeRun(baselineRunner, evalCase, baselineVariantName);
            AgentReplayComparisonReport.ReplayOutcome candOut = safeRun(candidateRunner, evalCase, candidateVariantName);

            double baseScore = evaluator.score(evalCase, baseOut);
            double candScore = evaluator.score(evalCase, candOut);
            double scoreDelta = candScore - baseScore;

            AgentReplayComparisonReport.ChangeStatus status;
            if (scoreDelta > deltaEpsilon) {
                status = AgentReplayComparisonReport.ChangeStatus.IMPROVED;
                improved++;
            } else if (scoreDelta < -deltaEpsilon) {
                status = AgentReplayComparisonReport.ChangeStatus.REGRESSED;
                regressed++;
            } else {
                status = AgentReplayComparisonReport.ChangeStatus.UNCHANGED;
                unchanged++;
            }

            long latencyDelta = candOut.getLatencyMs() - baseOut.getLatencyMs();
            long tokenDelta = candOut.totalTokens() - baseOut.totalTokens();

            sumBaselineScore += baseScore;
            sumCandidateScore += candScore;
            sumBaselineLatency += baseOut.getLatencyMs();
            sumCandidateLatency += candOut.getLatencyMs();
            sumBaselineTokens += baseOut.totalTokens();
            sumCandidateTokens += candOut.totalTokens();

            comparisons.add(AgentReplayComparisonReport.CaseComparison.builder()
                    .caseId(evalCase.getCaseId())
                    .runId(evalCase.getRunId())
                    .baselineOutcome(baseOut)
                    .candidateOutcome(candOut)
                    .baselineScore(baseScore)
                    .candidateScore(candScore)
                    .scoreDelta(scoreDelta)
                    .latencyDeltaMs(latencyDelta)
                    .tokenDelta(tokenDelta)
                    .status(status)
                    .build());
        }

        int total = comparisons.size();
        double avgBaseScore = total == 0 ? 0.0d : (sumBaselineScore / total);
        double avgCandScore = total == 0 ? 0.0d : (sumCandidateScore / total);
        double avgBaseLatency = total == 0 ? 0.0d : ((double) sumBaselineLatency / total);
        double avgCandLatency = total == 0 ? 0.0d : ((double) sumCandidateLatency / total);

        return AgentReplayComparisonReport.builder()
                .experimentName(experimentName)
                .baselineVariantName(baselineVariantName)
                .candidateVariantName(candidateVariantName)
                .totalCases(total)
                .improvedCount(improved)
                .regressedCount(regressed)
                .unchangedCount(unchanged)
                .avgBaselineScore(avgBaseScore)
                .avgCandidateScore(avgCandScore)
                .scoreDelta(avgCandScore - avgBaseScore)
                .avgBaselineLatencyMs(avgBaseLatency)
                .avgCandidateLatencyMs(avgCandLatency)
                .latencyDeltaMs(avgCandLatency - avgBaseLatency)
                .totalBaselineTokens(sumBaselineTokens)
                .totalCandidateTokens(sumCandidateTokens)
                .tokenDelta(sumCandidateTokens - sumBaselineTokens)
                .cases(comparisons)
                .build();
    }

    /**
     * Builds a {@link ReplayRunner} powered by {@link NodeReplayer#replayModelLive} when a captured
     * {@link NodeIoRecord} with an {@link AgentPrompt} is available on the case, falling back cleanly
     * to reconstructing an {@link AgentPrompt} from the case's {@code systemPrompt} and {@code userInput}.
     * The optional {@code promptTransform} lets experiments isolate a single A/B variable (e.g.
     * swapping {@code systemPrompt}, {@code model}, or {@code temperature}).
     */
    public static ReplayRunner modelReplayRunner(final NodeReplayer replayer,
                                                 final AgentModelClient modelClient,
                                                 final Function<AgentPrompt, AgentPrompt> promptTransform) {
        if (modelClient == null) {
            throw new IllegalArgumentException("modelClient is required");
        }
        final NodeReplayer effectiveReplayer = replayer == null ? new NodeReplayer() : replayer;
        final AgentModelClient transformingClient = new TransformingModelClient(modelClient, promptTransform);

        return new ReplayRunner() {
            @Override
            public AgentReplayComparisonReport.ReplayOutcome run(AgentEvalCase evalCase, String variantName) throws Exception {
                long startNanos = System.nanoTime();
                NodeIoRecord lastModelRecord = findLastReplayableModelRecord(evalCase);
                AgentModelResult modelResult;
                if (lastModelRecord != null) {
                    modelResult = effectiveReplayer.replayModelLive(lastModelRecord, transformingClient);
                } else {
                    AgentPrompt synthesized = synthesizePrompt(evalCase);
                    modelResult = transformingClient.create(synthesized);
                }
                long latencyMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                long inTok = modelResult != null && modelResult.getInputTokens() != null
                        ? modelResult.getInputTokens().longValue() : 0L;
                long outTok = modelResult != null && modelResult.getOutputTokens() != null
                        ? modelResult.getOutputTokens().longValue() : 0L;
                return AgentReplayComparisonReport.ReplayOutcome.builder()
                        .variantName(variantName)
                        .outputText(modelResult == null ? "" : (modelResult.getOutputText() == null ? "" : modelResult.getOutputText()))
                        .latencyMs(latencyMs)
                        .inputTokens(inTok)
                        .outputTokens(outTok)
                        .error(false)
                        .build();
            }
        };
    }

    /**
     * Default token/character F1 scorer comparing replay output against {@code correctedAnswer},
     * else {@code referenceAnswer}, else {@code finalAnswer} (when {@code THUMBS_UP}).
     */
    public static CaseEvaluator defaultEvaluator() {
        return new CaseEvaluator() {
            @Override
            public double score(AgentEvalCase evalCase, AgentReplayComparisonReport.ReplayOutcome outcome) {
                if (outcome == null || outcome.isError()) {
                    return 0.0d;
                }
                String actual = outcome.getOutputText();
                if (isBlank(actual)) {
                    return 0.0d;
                }
                String target = resolveTargetAnswer(evalCase);
                if (isBlank(target)) {
                    return 1.0d;
                }
                return tokenF1(actual, target);
            }
        };
    }

    private static AgentReplayComparisonReport.ReplayOutcome safeRun(ReplayRunner runner,
                                                                     AgentEvalCase evalCase,
                                                                     String variantName) {
        long startNanos = System.nanoTime();
        try {
            AgentReplayComparisonReport.ReplayOutcome outcome = runner.run(evalCase, variantName);
            if (outcome == null) {
                long elapsed = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                return AgentReplayComparisonReport.ReplayOutcome.builder()
                        .variantName(variantName)
                        .outputText("")
                        .latencyMs(elapsed)
                        .error(true)
                        .errorMessage("ReplayRunner returned null outcome")
                        .build();
            }
            if (isBlank(outcome.getVariantName())) {
                outcome.setVariantName(variantName);
            }
            return outcome;
        } catch (Exception e) {
            long elapsed = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            return AgentReplayComparisonReport.ReplayOutcome.builder()
                    .variantName(variantName)
                    .outputText("")
                    .latencyMs(elapsed)
                    .error(true)
                    .errorMessage(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
                    .build();
        }
    }

    private static NodeIoRecord findLastReplayableModelRecord(AgentEvalCase evalCase) {
        if (evalCase == null || evalCase.getCapturedRecords() == null) {
            return null;
        }
        NodeIoRecord found = null;
        for (NodeIoRecord record : evalCase.getCapturedRecords()) {
            if (record != null
                    && record.getNodeType() == NodeIoRecord.NodeType.MODEL
                    && record.getInputs() instanceof AgentPrompt) {
                found = record;
            }
        }
        return found;
    }

    private static AgentPrompt synthesizePrompt(AgentEvalCase evalCase) {
        List<Object> items = new ArrayList<Object>();
        if (evalCase != null && !isBlank(evalCase.getUserInput())) {
            items.add(AgentInputItem.userMessage(evalCase.getUserInput()));
        }
        return AgentPrompt.builder()
                .model(evalCase == null ? null : evalCase.getModelId())
                .systemPrompt(evalCase == null ? null : evalCase.getSystemPrompt())
                .items(items)
                .build();
    }

    private static String resolveTargetAnswer(AgentEvalCase evalCase) {
        if (evalCase == null) {
            return null;
        }
        if (!isBlank(evalCase.getCorrectedAnswer())) {
            return evalCase.getCorrectedAnswer();
        }
        if (!isBlank(evalCase.getReferenceAnswer())) {
            return evalCase.getReferenceAnswer();
        }
        if (evalCase.getRating() == AgentEvalCase.Rating.THUMBS_UP && !isBlank(evalCase.getFinalAnswer())) {
            return evalCase.getFinalAnswer();
        }
        return null;
    }

    private static double tokenF1(String actual, String expected) {
        Set<String> actualTokens = tokenize(actual);
        Set<String> expectedTokens = tokenize(expected);
        if (actualTokens.isEmpty() || expectedTokens.isEmpty()) {
            return 0.0d;
        }
        int overlap = 0;
        for (String token : actualTokens) {
            if (expectedTokens.contains(token)) {
                overlap++;
            }
        }
        if (overlap == 0) {
            return 0.0d;
        }
        double precision = (double) overlap / (double) actualTokens.size();
        double recall = (double) overlap / (double) expectedTokens.size();
        return (2.0d * precision * recall) / (precision + recall);
    }

    private static Set<String> tokenize(String text) {
        Set<String> tokens = new LinkedHashSet<String>();
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                if (ch >= '\u4e00' && ch <= '\u9fff') {
                    if (word.length() > 0) {
                        tokens.add(word.toString());
                        word.setLength(0);
                    }
                    tokens.add(String.valueOf(ch));
                } else {
                    word.append(ch);
                }
            } else if (word.length() > 0) {
                tokens.add(word.toString());
                word.setLength(0);
            }
        }
        if (word.length() > 0) {
            tokens.add(word.toString());
        }
        return tokens;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class TransformingModelClient implements AgentModelClient {
        private final AgentModelClient delegate;
        private final Function<AgentPrompt, AgentPrompt> transform;

        TransformingModelClient(AgentModelClient delegate, Function<AgentPrompt, AgentPrompt> transform) {
            this.delegate = delegate;
            this.transform = transform;
        }

        @Override
        public AgentModelResult create(AgentPrompt prompt) throws Exception {
            AgentPrompt effective = transform == null ? prompt : transform.apply(prompt);
            return delegate.create(effective);
        }

        @Override
        public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) throws Exception {
            AgentPrompt effective = transform == null ? prompt : transform.apply(prompt);
            return delegate.createStream(effective, listener);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String experimentName = "agent-replay-ab";
        private String baselineVariantName = "baseline";
        private ReplayRunner baselineRunner;
        private String candidateVariantName = "candidate";
        private ReplayRunner candidateRunner;
        private CaseEvaluator evaluator;
        private double deltaEpsilon = DEFAULT_DELTA_EPSILON;

        public Builder experimentName(String experimentName) {
            this.experimentName = experimentName;
            return this;
        }

        public Builder baseline(String variantName, ReplayRunner runner) {
            this.baselineVariantName = variantName;
            this.baselineRunner = runner;
            return this;
        }

        public Builder candidate(String variantName, ReplayRunner runner) {
            this.candidateVariantName = variantName;
            this.candidateRunner = runner;
            return this;
        }

        public Builder evaluator(CaseEvaluator evaluator) {
            this.evaluator = evaluator;
            return this;
        }

        public Builder deltaEpsilon(double deltaEpsilon) {
            this.deltaEpsilon = deltaEpsilon;
            return this;
        }

        public AgentReplayExperiment build() {
            return new AgentReplayExperiment(this);
        }
    }
}
