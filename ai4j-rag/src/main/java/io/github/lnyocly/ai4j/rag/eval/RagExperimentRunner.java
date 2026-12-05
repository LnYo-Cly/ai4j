package io.github.lnyocly.ai4j.rag.eval;

import io.github.lnyocly.ai4j.rag.EntityAliasRegistry;
import io.github.lnyocly.ai4j.rag.RagJudge;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-variant experiment runner executing named {@link RagPipeline} / {@link RagService}
 * configurations over the same {@link EvalDataset}, producing ranked {@link BenchmarkReport}s
 * and {@link BenchmarkDiffReport} comparisons against the designated baseline.
 */
public class RagExperimentRunner {

    private final RagJudge judge;
    private final FailureAttributionClassifier attributionClassifier;
    private final EntityAliasRegistry entityAliasRegistry;
    private final int concurrency;
    private final Integer evalTopK;
    private final Integer searchTopK;
    private final Integer finalTopK;
    private final String defaultDataset;

    public RagExperimentRunner() {
        this(builder());
    }

    private RagExperimentRunner(Builder builder) {
        this.judge = builder.judge;
        this.attributionClassifier = builder.attributionClassifier;
        this.entityAliasRegistry = builder.entityAliasRegistry;
        this.concurrency = Math.max(1, builder.concurrency);
        this.evalTopK = builder.evalTopK;
        this.searchTopK = builder.searchTopK;
        this.finalTopK = builder.finalTopK;
        this.defaultDataset = builder.defaultDataset;
    }

    public static Builder builder() {
        return new Builder();
    }

    public ExperimentSuiteReport run(EvalDataset dataset, List<Variant> variants) throws Exception {
        return run(dataset, variants, null, null);
    }

    public ExperimentSuiteReport run(EvalDataset dataset,
                                     List<Variant> variants,
                                     String baselineName) throws Exception {
        return run(dataset, variants, baselineName, null);
    }

    public ExperimentSuiteReport run(EvalDataset dataset,
                                     List<Variant> variants,
                                     String baselineName,
                                     RagBenchmarkRunner.ProgressListener progressListener) throws Exception {
        if (dataset == null) {
            throw new IllegalArgumentException("dataset must not be null");
        }
        if (variants == null || variants.isEmpty()) {
            throw new IllegalArgumentException("At least one experiment variant is required");
        }

        List<BenchmarkReport> reports = new ArrayList<BenchmarkReport>(variants.size());
        Map<String, BenchmarkReport> reportByName = new LinkedHashMap<String, BenchmarkReport>(variants.size());
        String resolvedBaseline = null;

        for (int i = 0; i < variants.size(); i++) {
            Variant variant = variants.get(i);
            if (variant == null) {
                continue;
            }
            String variantName = variant.getName() == null || variant.getName().trim().isEmpty()
                    ? "variant-" + (i + 1)
                    : variant.getName().trim();
            if (resolvedBaseline == null) {
                resolvedBaseline = variantName;
            }
            if (baselineName != null && baselineName.trim().equals(variantName)) {
                resolvedBaseline = variantName;
            }

            RagBenchmarkRunner.Builder runnerBuilder = RagBenchmarkRunner.builder()
                    .judge(judge)
                    .attributionClassifier(attributionClassifier)
                    .entityAliasRegistry(entityAliasRegistry)
                    .concurrency(concurrency)
                    .evalTopK(evalTopK)
                    .searchTopK(searchTopK)
                    .finalTopK(finalTopK)
                    .defaultDataset(defaultDataset)
                    .experimentLabel(variantName)
                    .configSummary(variant.getConfigSummary());
            if (variant.getPipeline() != null) {
                runnerBuilder.pipeline(variant.getPipeline());
            }
            if (variant.getRagService() != null) {
                runnerBuilder.ragService(variant.getRagService());
            }
            if (variant.getAnswerGenerator() != null) {
                runnerBuilder.answerGenerator(variant.getAnswerGenerator());
            }

            BenchmarkReport report = runnerBuilder.build().run(dataset, progressListener);
            reports.add(report);
            reportByName.put(variantName, report);
        }

        List<BenchmarkReport> ranked = new ArrayList<BenchmarkReport>(reports);
        Collections.sort(ranked, new Comparator<BenchmarkReport>() {
            @Override
            public int compare(BenchmarkReport left, BenchmarkReport right) {
                int cmp = Double.compare(right.getPassRate(), left.getPassRate());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(left.getCrossEntityContaminationRate(), right.getCrossEntityContaminationRate());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(right.getAvgNdcg(), left.getAvgNdcg());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(right.getAvgRecallAtK(), left.getAvgRecallAtK());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(right.getAvgMrr(), left.getAvgMrr());
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Double.compare(right.getAvgFaithfulness(), left.getAvgFaithfulness());
                if (cmp != 0) {
                    return cmp;
                }
                return Long.compare(left.getP95LatencyMs(), right.getP95LatencyMs());
            }
        });

        BenchmarkReport baselineReport = resolvedBaseline == null ? null : reportByName.get(resolvedBaseline);
        Map<String, BenchmarkDiffReport> diffs = new LinkedHashMap<String, BenchmarkDiffReport>();
        if (baselineReport != null) {
            for (Map.Entry<String, BenchmarkReport> entry : reportByName.entrySet()) {
                if (entry.getKey().equals(resolvedBaseline)) {
                    continue;
                }
                diffs.put(entry.getKey(), BenchmarkDiffReport.diff(baselineReport, entry.getValue()));
            }
        }

        return ExperimentSuiteReport.builder()
                .datasetName(dataset.getName())
                .datasetVersion(dataset.getVersion())
                .baselineName(resolvedBaseline)
                .reports(reports)
                .rankedReports(ranked)
                .diffsVsBaseline(diffs)
                .build();
    }

    @Data
    @lombok.Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Variant {
        private String name;
        private RagPipeline pipeline;
        private RagService ragService;
        private RagBenchmarkRunner.AnswerGenerator answerGenerator;
        @lombok.Builder.Default
        private Map<String, Object> configSummary = Collections.emptyMap();
    }

    @Data
    @lombok.Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExperimentSuiteReport {
        private String datasetName;
        private String datasetVersion;
        private String baselineName;
        @lombok.Builder.Default
        private List<BenchmarkReport> reports = Collections.emptyList();
        @lombok.Builder.Default
        private List<BenchmarkReport> rankedReports = Collections.emptyList();
        @lombok.Builder.Default
        private Map<String, BenchmarkDiffReport> diffsVsBaseline = Collections.emptyMap();
    }

    public static final class Builder {

        private RagJudge judge;
        private FailureAttributionClassifier attributionClassifier;
        private EntityAliasRegistry entityAliasRegistry;
        private int concurrency = 4;
        private Integer evalTopK;
        private Integer searchTopK;
        private Integer finalTopK;
        private String defaultDataset;

        private Builder() {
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

        public RagExperimentRunner build() {
            return new RagExperimentRunner(this);
        }
    }
}
