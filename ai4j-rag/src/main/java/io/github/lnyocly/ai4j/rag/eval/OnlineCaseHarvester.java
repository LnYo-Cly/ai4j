package io.github.lnyocly.ai4j.rag.eval;

import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.pipeline.RagAskResponse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Production data-flywheel harvester converting online feedback, abstentions, and ambiguous
 * entity runs into pending {@link AnnotationCase}s and knowledge-distillation candidates.
 */
public class OnlineCaseHarvester {

    /**
     * Harvests negative feedback ({@code THUMBS_DOWN}), user corrections ({@code CORRECTED}),
     * and low-confidence / ambiguous-entity runs into {@link AnnotationCase} records for curation.
     */
    public List<AnnotationCase> harvestAnnotationCases(List<FeedbackRecord> records) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<AnnotationCase> harvested = new ArrayList<AnnotationCase>();
        for (FeedbackRecord record : records) {
            if (record == null || trimToNull(record.getQuery()) == null) {
                continue;
            }
            if (!shouldHarvestForAnnotation(record)) {
                continue;
            }
            harvested.add(toAnnotationCase(record));
        }
        return harvested;
    }

    /**
     * Harvests an online {@link RagAskResponse} into a pending {@link AnnotationCase} when
     * confidence guardrails triggered abstention or entity disambiguation.
     */
    public AnnotationCase harvestFromAskResponse(RagAskResponse response, String dataset) {
        if (response == null || trimToNull(response.getQuery()) == null) {
            return null;
        }
        boolean lowConfidence = response.isAbstained()
                || response.getConfidenceStatus() == RagConfidenceStatus.LOW_CONFIDENCE;
        boolean ambiguous = response.isDisambiguationRequested()
                || response.getConfidenceStatus() == RagConfidenceStatus.AMBIGUOUS_ENTITIES;
        if (!lowConfidence && !ambiguous) {
            return null;
        }

        long now = System.currentTimeMillis();
        String annotationId = "onl-" + UUID.randomUUID().toString().substring(0, 8);
        FailureAttribution attribution = ambiguous
                ? FailureAttribution.ENTITY_CONTAMINATION
                : FailureAttribution.KNOWLEDGE_GAP;
        List<RagHit> hits = response.getRagResult() == null || response.getRagResult().getHits() == null
                ? Collections.<RagHit>emptyList()
                : new ArrayList<RagHit>(response.getRagResult().getHits());
        List<String> tags = new ArrayList<String>();
        tags.add("online-harvest");
        tags.add(ambiguous ? "ambiguous-entities" : "low-confidence");

        EvalCase evalCase = EvalCase.builder()
                .caseId(annotationId)
                .query(response.getQuery().trim())
                .dataset(trimToNull(dataset))
                .targetEntities(response.getCandidateEntities() == null
                        ? Collections.<String>emptyList()
                        : new ArrayList<String>(response.getCandidateEntities()))
                .tags(tags)
                .build();

        return AnnotationCase.builder()
                .annotationId(annotationId)
                .status(AnnotationCase.Status.PENDING)
                .sourceType(AnnotationCase.SourceType.ONLINE_FEEDBACK)
                .evalCase(evalCase)
                .candidateHits(hits)
                .failureAttribution(attribution)
                .createdAtEpochMs(now)
                .updatedAtEpochMs(now)
                .build();
    }

    /**
     * Filters positive ({@code THUMBS_UP}) and corrected ({@code CORRECTED}) feedback records
     * eligible for controlled knowledge distillation, deduplicated by dataset and normalized query.
     */
    public List<FeedbackRecord> harvestDistillationCandidates(List<FeedbackRecord> records) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<FeedbackRecord> eligible = new ArrayList<FeedbackRecord>();
        Set<String> seenKeys = new LinkedHashSet<String>();
        for (FeedbackRecord record : records) {
            if (record == null || trimToNull(record.getQuery()) == null) {
                continue;
            }
            boolean thumbsUpWithAnswer = record.getRating() == FeedbackRecord.Rating.THUMBS_UP
                    && trimToNull(record.getAnswer()) != null;
            boolean correctedWithAnswer = record.getRating() == FeedbackRecord.Rating.CORRECTED
                    && trimToNull(record.getCorrectedAnswer()) != null;
            if (!thumbsUpWithAnswer && !correctedWithAnswer) {
                continue;
            }
            String key = normalizeDedupKey(record.getDataset(), record.getQuery());
            if (seenKeys.add(key)) {
                eligible.add(record);
            }
        }
        return eligible;
    }

    public List<KnowledgeCandidate> harvestKnowledgeCandidates(List<FeedbackRecord> records,
                                                               KnowledgeDistiller distiller) {
        if (distiller == null) {
            throw new IllegalArgumentException("distiller must not be null");
        }
        List<FeedbackRecord> filtered = harvestDistillationCandidates(records);
        if (filtered.isEmpty()) {
            return Collections.emptyList();
        }
        List<KnowledgeCandidate> candidates = new ArrayList<KnowledgeCandidate>(filtered.size());
        for (FeedbackRecord record : filtered) {
            candidates.add(distiller.distillFromFeedback(record));
        }
        return candidates;
    }

    private boolean shouldHarvestForAnnotation(FeedbackRecord record) {
        if (record.getRating() == FeedbackRecord.Rating.THUMBS_DOWN
                || record.getRating() == FeedbackRecord.Rating.CORRECTED) {
            return true;
        }
        if (record.getFailureAttribution() != null && record.getFailureAttribution() != FailureAttribution.NONE) {
            return true;
        }
        RagResult ragResult = record.getRagResult();
        if (ragResult != null) {
            RagConfidenceStatus status = ragResult.getConfidenceStatus();
            if (status == RagConfidenceStatus.LOW_CONFIDENCE || status == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
                return true;
            }
        }
        return false;
    }

    private AnnotationCase toAnnotationCase(FeedbackRecord record) {
        long timestamp = record.getTimestampEpochMs() > 0L ? record.getTimestampEpochMs() : System.currentTimeMillis();
        String annotationId = trimToNull(record.getFeedbackId()) != null
                ? "fb-" + record.getFeedbackId().trim()
                : "fb-" + UUID.randomUUID().toString().substring(0, 8);
        RagResult ragResult = record.getRagResult();
        List<RagHit> hits = ragResult == null || ragResult.getHits() == null
                ? Collections.<RagHit>emptyList()
                : new ArrayList<RagHit>(ragResult.getHits());

        FailureAttribution attribution = resolveAttribution(record);
        List<String> tags = new ArrayList<String>();
        tags.add("online-feedback");
        if (record.getRating() != null) {
            tags.add(record.getRating().name().toLowerCase(Locale.ROOT));
        }

        EvalCase evalCase = EvalCase.builder()
                .caseId(annotationId)
                .query(record.getQuery().trim())
                .dataset(trimToNull(record.getDataset()))
                .referenceAnswer(trimToNull(record.getCorrectedAnswer()))
                .targetEntities(ragResult == null || ragResult.getCandidateEntities() == null
                        ? Collections.<String>emptyList()
                        : new ArrayList<String>(ragResult.getCandidateEntities()))
                .tags(tags)
                .build();

        return AnnotationCase.builder()
                .annotationId(annotationId)
                .status(AnnotationCase.Status.PENDING)
                .sourceType(AnnotationCase.SourceType.ONLINE_FEEDBACK)
                .evalCase(evalCase)
                .candidateHits(hits)
                .failureAttribution(attribution)
                .annotator(trimToNull(record.getUserId()))
                .reviewerNote(trimToNull(record.getUserComment()))
                .createdAtEpochMs(timestamp)
                .updatedAtEpochMs(timestamp)
                .build();
    }

    private FailureAttribution resolveAttribution(FeedbackRecord record) {
        if (record.getFailureAttribution() != null && record.getFailureAttribution() != FailureAttribution.NONE) {
            return record.getFailureAttribution();
        }
        RagResult ragResult = record.getRagResult();
        if (ragResult != null) {
            if (ragResult.getConfidenceStatus() == RagConfidenceStatus.LOW_CONFIDENCE) {
                return FailureAttribution.KNOWLEDGE_GAP;
            }
            if (ragResult.getConfidenceStatus() == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
                return FailureAttribution.ENTITY_CONTAMINATION;
            }
        }
        if (record.getRating() == FeedbackRecord.Rating.THUMBS_DOWN
                || record.getRating() == FeedbackRecord.Rating.CORRECTED) {
            return FailureAttribution.AGENT_OR_GEN_DEFECT;
        }
        return FailureAttribution.NONE;
    }

    private static String normalizeDedupKey(String dataset, String query) {
        String ds = trimToNull(dataset) == null ? "" : dataset.trim().toLowerCase(Locale.ROOT);
        String q = query.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return ds + "::" + q;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
