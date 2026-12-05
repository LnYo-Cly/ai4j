package io.github.lnyocly.ai4j.rag.tuning;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.eval.AnnotationCase;
import io.github.lnyocly.ai4j.rag.eval.BenchmarkCaseResult;
import io.github.lnyocly.ai4j.rag.eval.BenchmarkReport;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;
import io.github.lnyocly.ai4j.rag.eval.EvalDataset;
import io.github.lnyocly.ai4j.rag.eval.FailureAttribution;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Exports contrastive {@link HardNegativeTriplet} records to UTF-8 JSONL from
 * {@link AnnotationCase}s and {@link BenchmarkReport}s, prioritizing cross-entity confused chunks
 * ({@link FailureAttribution#ENTITY_CONTAMINATION}) and high-scoring irrelevant retrieved hits as
 * hard negatives for domain embedding / reranker fine-tuning.
 */
public class HardNegativeTripletExporter {

    private final int maxHardNegativesPerTriplet;
    private final boolean prioritizeCrossEntityNegatives;

    public HardNegativeTripletExporter() {
        this(builder());
    }

    private HardNegativeTripletExporter(Builder builder) {
        this.maxHardNegativesPerTriplet = Math.max(1, builder.maxHardNegativesPerTriplet);
        this.prioritizeCrossEntityNegatives = builder.prioritizeCrossEntityNegatives;
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<HardNegativeTriplet> extractFromAnnotations(List<AnnotationCase> annotations) {
        if (annotations == null || annotations.isEmpty()) {
            return Collections.emptyList();
        }
        List<HardNegativeTriplet> triplets = new ArrayList<HardNegativeTriplet>();
        for (AnnotationCase annotation : annotations) {
            if (annotation == null || annotation.getEvalCase() == null) {
                continue;
            }
            EvalCase evalCase = annotation.getEvalCase();
            String query = trimToNull(evalCase.getQuery());
            if (query == null) {
                continue;
            }

            List<RagHit> candidateHits = annotation.getCandidateHits() == null
                    ? Collections.<RagHit>emptyList()
                    : annotation.getCandidateHits();
            Set<String> positiveChunkIds = mergeIds(annotation.getPositiveChunkIds(), evalCase.getExpectedChunkIds());
            Set<String> positiveDocIds = normalizeIds(evalCase.getExpectedDocIds());
            Set<String> explicitHardNegIds = normalizeIds(annotation.getHardNegativeChunkIds());
            Set<String> targetEntities = normalizeLowerSet(evalCase.getTargetEntities());

            String positiveText = resolvePositiveText(candidateHits, positiveChunkIds, positiveDocIds, null, evalCase.getReferenceAnswer());
            if (positiveText == null) {
                continue;
            }

            List<String> crossEntityNegs = new ArrayList<String>();
            List<String> explicitNegs = new ArrayList<String>();
            List<RagHit> otherIrrelevantHits = new ArrayList<RagHit>();

            for (RagHit hit : candidateHits) {
                if (hit == null || trimToNull(hit.getContent()) == null) {
                    continue;
                }
                if (isPositiveHit(hit, positiveChunkIds, positiveDocIds)) {
                    continue;
                }
                String content = hit.getContent().trim();
                if (content.equals(positiveText)) {
                    continue;
                }
                boolean isCrossEntity = isCrossEntityHit(hit, targetEntities);
                boolean isExplicitHardNeg = hit.getId() != null && explicitHardNegIds.contains(hit.getId().trim());

                if (isCrossEntity) {
                    crossEntityNegs.add(content);
                } else if (isExplicitHardNeg) {
                    explicitNegs.add(content);
                } else {
                    otherIrrelevantHits.add(hit);
                }
            }

            sortHitsByScoreDesc(otherIrrelevantHits);

            Set<String> orderedNegs = new LinkedHashSet<String>();
            if (prioritizeCrossEntityNegatives) {
                addUpToLimit(orderedNegs, crossEntityNegs);
                addUpToLimit(orderedNegs, explicitNegs);
            } else {
                addUpToLimit(orderedNegs, explicitNegs);
                addUpToLimit(orderedNegs, crossEntityNegs);
            }
            for (RagHit hit : otherIrrelevantHits) {
                if (orderedNegs.size() >= maxHardNegativesPerTriplet) {
                    break;
                }
                orderedNegs.add(hit.getContent().trim());
            }

            if (orderedNegs.isEmpty()) {
                continue;
            }

            String reason;
            if (!crossEntityNegs.isEmpty() || annotation.getFailureAttribution() == FailureAttribution.ENTITY_CONTAMINATION) {
                reason = FailureAttribution.ENTITY_CONTAMINATION.name();
            } else if (!explicitNegs.isEmpty()) {
                reason = "EXPLICIT_HARD_NEGATIVE";
            } else {
                reason = "HIGH_SCORE_IRRELEVANT_HIT";
            }

            String sourceId = trimToNull(evalCase.getCaseId()) != null
                    ? evalCase.getCaseId().trim()
                    : annotation.getAnnotationId();
            triplets.add(HardNegativeTriplet.builder()
                    .query(query)
                    .positive(positiveText)
                    .hardNegatives(new ArrayList<String>(orderedNegs))
                    .sourceCaseId(sourceId)
                    .reason(reason)
                    .build());
        }
        return triplets;
    }

    public List<HardNegativeTriplet> extractFromBenchmark(BenchmarkReport report, EvalDataset dataset) {
        return extractFromBenchmark(report, dataset, Collections.<String, String>emptyMap());
    }

    public List<HardNegativeTriplet> extractFromBenchmark(BenchmarkReport report,
                                                          EvalDataset dataset,
                                                          Map<String, String> optionalChunkTextLookup) {
        if (report == null || report.getCaseResults() == null || report.getCaseResults().isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, EvalCase> evalCaseById = new LinkedHashMap<String, EvalCase>();
        if (dataset != null && dataset.getCases() != null) {
            for (EvalCase evalCase : dataset.getCases()) {
                if (evalCase != null && trimToNull(evalCase.getCaseId()) != null) {
                    evalCaseById.put(evalCase.getCaseId().trim(), evalCase);
                }
            }
        }

        List<HardNegativeTriplet> triplets = new ArrayList<HardNegativeTriplet>();
        for (BenchmarkCaseResult caseResult : report.getCaseResults()) {
            if (caseResult == null || trimToNull(caseResult.getQuery()) == null) {
                continue;
            }
            EvalCase evalCase = caseResult.getCaseId() == null ? null : evalCaseById.get(caseResult.getCaseId().trim());
            List<RagHit> allHits = collectCandidateHits(caseResult.getRagResult());
            if (allHits.isEmpty()) {
                continue;
            }

            Set<String> positiveChunkIds = evalCase == null
                    ? Collections.<String>emptySet()
                    : normalizeIds(evalCase.getExpectedChunkIds());
            Set<String> positiveDocIds = evalCase == null
                    ? Collections.<String>emptySet()
                    : normalizeIds(evalCase.getExpectedDocIds());
            Set<String> targetEntities = evalCase == null
                    ? Collections.<String>emptySet()
                    : normalizeLowerSet(evalCase.getTargetEntities());

            String positiveText = resolvePositiveText(
                    allHits,
                    positiveChunkIds,
                    positiveDocIds,
                    optionalChunkTextLookup,
                    evalCase == null ? null : evalCase.getReferenceAnswer()
            );
            if (positiveText == null) {
                continue;
            }

            List<RagHit> crossEntityHits = new ArrayList<RagHit>();
            List<RagHit> irrelevantHits = new ArrayList<RagHit>();
            for (RagHit hit : allHits) {
                if (hit == null || trimToNull(hit.getContent()) == null) {
                    continue;
                }
                if (isPositiveHit(hit, positiveChunkIds, positiveDocIds)) {
                    continue;
                }
                String content = hit.getContent().trim();
                if (content.equals(positiveText)) {
                    continue;
                }
                if (isCrossEntityHit(hit, targetEntities)) {
                    crossEntityHits.add(hit);
                } else {
                    irrelevantHits.add(hit);
                }
            }

            sortHitsByScoreDesc(crossEntityHits);
            sortHitsByScoreDesc(irrelevantHits);

            Set<String> orderedNegs = new LinkedHashSet<String>();
            if (prioritizeCrossEntityNegatives) {
                addHitContentsUpToLimit(orderedNegs, crossEntityHits);
                addHitContentsUpToLimit(orderedNegs, irrelevantHits);
            } else {
                List<RagHit> merged = new ArrayList<RagHit>(crossEntityHits.size() + irrelevantHits.size());
                merged.addAll(crossEntityHits);
                merged.addAll(irrelevantHits);
                sortHitsByScoreDesc(merged);
                addHitContentsUpToLimit(orderedNegs, merged);
            }

            if (orderedNegs.isEmpty()) {
                continue;
            }

            String reason;
            if (!crossEntityHits.isEmpty()
                    || caseResult.isCrossEntityContaminated()
                    || caseResult.getFailureAttribution() == FailureAttribution.ENTITY_CONTAMINATION) {
                reason = FailureAttribution.ENTITY_CONTAMINATION.name();
            } else if (caseResult.getFailureAttribution() != null
                    && caseResult.getFailureAttribution() != FailureAttribution.NONE) {
                reason = caseResult.getFailureAttribution().name();
            } else {
                reason = "HIGH_SCORE_IRRELEVANT_HIT";
            }

            triplets.add(HardNegativeTriplet.builder()
                    .query(caseResult.getQuery().trim())
                    .positive(positiveText)
                    .hardNegatives(new ArrayList<String>(orderedNegs))
                    .sourceCaseId(caseResult.getCaseId())
                    .reason(reason)
                    .build());
        }
        return triplets;
    }

    public int exportJsonl(List<HardNegativeTriplet> triplets, Path outputPath) throws IOException {
        if (outputPath == null) {
            throw new IllegalArgumentException("outputPath must not be null");
        }
        Path parent = outputPath.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }
        int written = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8)) {
            if (triplets != null) {
                for (HardNegativeTriplet triplet : triplets) {
                    if (triplet == null) {
                        continue;
                    }
                    writer.write(JsonCodec.toJson(triplet));
                    writer.newLine();
                    written++;
                }
            }
        }
        return written;
    }

    public List<HardNegativeTriplet> readJsonl(Path inputPath) throws IOException {
        if (inputPath == null) {
            throw new IllegalArgumentException("inputPath must not be null");
        }
        List<HardNegativeTriplet> result = new ArrayList<HardNegativeTriplet>();
        try (BufferedReader reader = Files.newBufferedReader(inputPath, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                HardNegativeTriplet triplet = JsonCodec.fromJson(trimmed, HardNegativeTriplet.class);
                if (triplet != null) {
                    result.add(triplet);
                }
            }
        }
        return result;
    }

    private void addUpToLimit(Set<String> target, List<String> candidates) {
        for (String item : candidates) {
            if (target.size() >= maxHardNegativesPerTriplet) {
                return;
            }
            if (trimToNull(item) != null) {
                target.add(item.trim());
            }
        }
    }

    private void addHitContentsUpToLimit(Set<String> target, List<RagHit> hits) {
        for (RagHit hit : hits) {
            if (target.size() >= maxHardNegativesPerTriplet) {
                return;
            }
            if (hit != null && trimToNull(hit.getContent()) != null) {
                target.add(hit.getContent().trim());
            }
        }
    }

    private static List<RagHit> collectCandidateHits(RagResult ragResult) {
        if (ragResult == null) {
            return Collections.emptyList();
        }
        Map<String, RagHit> merged = new LinkedHashMap<String, RagHit>();
        addHits(merged, ragResult.getHits());
        if (ragResult.getTrace() != null) {
            addHits(merged, ragResult.getTrace().getRerankedHits());
            addHits(merged, ragResult.getTrace().getRetrievedHits());
        }
        return new ArrayList<RagHit>(merged.values());
    }

    private static void addHits(Map<String, RagHit> target, List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return;
        }
        for (int i = 0; i < hits.size(); i++) {
            RagHit hit = hits.get(i);
            if (hit == null) {
                continue;
            }
            String key = trimToNull(hit.getId()) != null
                    ? hit.getId().trim()
                    : (trimToNull(hit.getContent()) != null ? hit.getContent().trim() : "hit-" + target.size());
            if (!target.containsKey(key)) {
                target.put(key, hit);
            }
        }
    }

    private static String resolvePositiveText(List<RagHit> hits,
                                              Set<String> positiveChunkIds,
                                              Set<String> positiveDocIds,
                                              Map<String, String> lookup,
                                              String referenceAnswer) {
        for (RagHit hit : hits) {
            if (hit != null && isPositiveHit(hit, positiveChunkIds, positiveDocIds) && trimToNull(hit.getContent()) != null) {
                return hit.getContent().trim();
            }
        }
        if (lookup != null && !lookup.isEmpty()) {
            for (String chunkId : positiveChunkIds) {
                String text = trimToNull(lookup.get(chunkId));
                if (text != null) {
                    return text;
                }
            }
            for (String docId : positiveDocIds) {
                String text = trimToNull(lookup.get(docId));
                if (text != null) {
                    return text;
                }
            }
        }
        return trimToNull(referenceAnswer);
    }

    private static boolean isPositiveHit(RagHit hit, Set<String> positiveChunkIds, Set<String> positiveDocIds) {
        if (hit == null) {
            return false;
        }
        if (!positiveChunkIds.isEmpty() && hit.getId() != null && positiveChunkIds.contains(hit.getId().trim())) {
            return true;
        }
        if (!positiveDocIds.isEmpty() && hit.getDocumentId() != null && positiveDocIds.contains(hit.getDocumentId().trim())) {
            return positiveChunkIds.isEmpty();
        }
        return false;
    }

    private static boolean isCrossEntityHit(RagHit hit, Set<String> targetEntitiesLower) {
        if (hit == null || targetEntitiesLower.isEmpty()) {
            return false;
        }
        Set<String> hitEntities = extractHitEntitiesLower(hit);
        if (hitEntities.isEmpty()) {
            return false;
        }
        for (String entity : hitEntities) {
            if (targetEntitiesLower.contains(entity)) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> extractHitEntitiesLower(RagHit hit) {
        Set<String> entities = new LinkedHashSet<String>();
        if (trimToNull(hit.getEntityLabel()) != null) {
            entities.add(normalizeLower(hit.getEntityLabel()));
        }
        if (hit.getEntityKeys() != null) {
            for (String key : hit.getEntityKeys()) {
                if (trimToNull(key) != null) {
                    entities.add(normalizeLower(key));
                }
            }
        }
        Map<String, Object> metadata = hit.getMetadata();
        if (metadata != null && !metadata.isEmpty()) {
            Object label = metadata.get(RagMetadataKeys.ENTITY_LABEL);
            if (label != null && trimToNull(String.valueOf(label)) != null) {
                entities.add(normalizeLower(String.valueOf(label)));
            }
            Object keys = metadata.get(RagMetadataKeys.ENTITY_KEYS);
            if (keys instanceof Collection) {
                for (Object item : (Collection<?>) keys) {
                    if (item != null && trimToNull(String.valueOf(item)) != null) {
                        entities.add(normalizeLower(String.valueOf(item)));
                    }
                }
            } else if (keys instanceof String && trimToNull((String) keys) != null) {
                entities.add(normalizeLower((String) keys));
            }
        }
        return entities;
    }

    private static void sortHitsByScoreDesc(List<RagHit> hits) {
        Collections.sort(hits, new Comparator<RagHit>() {
            @Override
            public int compare(RagHit left, RagHit right) {
                float l = effectiveScore(left);
                float r = effectiveScore(right);
                return Float.compare(r, l);
            }
        });
    }

    private static float effectiveScore(RagHit hit) {
        if (hit == null) {
            return Float.NEGATIVE_INFINITY;
        }
        if (hit.getRerankScore() != null) {
            return hit.getRerankScore().floatValue();
        }
        if (hit.getScore() != null) {
            return hit.getScore().floatValue();
        }
        if (hit.getRetrievalScore() != null) {
            return hit.getRetrievalScore().floatValue();
        }
        return Float.NEGATIVE_INFINITY;
    }

    private static Set<String> mergeIds(List<String> first, List<String> second) {
        Set<String> merged = new LinkedHashSet<String>();
        merged.addAll(normalizeIds(first));
        merged.addAll(normalizeIds(second));
        return merged;
    }

    private static Set<String> normalizeIds(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<String>();
        for (String value : values) {
            if (trimToNull(value) != null) {
                result.add(value.trim());
            }
        }
        return result;
    }

    private static Set<String> normalizeLowerSet(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<String>();
        for (String value : values) {
            if (trimToNull(value) != null) {
                result.add(normalizeLower(value));
            }
        }
        return result;
    }

    private static String normalizeLower(String value) {
        return value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {

        private int maxHardNegativesPerTriplet = 5;
        private boolean prioritizeCrossEntityNegatives = true;

        private Builder() {
        }

        public Builder maxHardNegativesPerTriplet(int maxHardNegativesPerTriplet) {
            this.maxHardNegativesPerTriplet = maxHardNegativesPerTriplet;
            return this;
        }

        public Builder prioritizeCrossEntityNegatives(boolean prioritizeCrossEntityNegatives) {
            this.prioritizeCrossEntityNegatives = prioritizeCrossEntityNegatives;
            return this;
        }

        public HardNegativeTripletExporter build() {
            return new HardNegativeTripletExporter(this);
        }
    }
}
