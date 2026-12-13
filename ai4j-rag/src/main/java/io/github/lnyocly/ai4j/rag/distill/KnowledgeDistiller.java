package io.github.lnyocly.ai4j.rag.distill;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.codec.JsonCodecException;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagDocument;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagScoreSupport;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.rag.eval.FeedbackRecord;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.service.IChatService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Controlled conversation knowledge distillation workflow:
 * <ol>
 *     <li>Distill candidate Q&amp;A from validated feedback or conversations into {@link KnowledgeCandidate};</li>
 *     <li>Detect duplicates or conflicts against authoritative {@link KnowledgeLayer#OFFICIAL_DOC} passages;</li>
 *     <li>Gate promotion via explicit approval and ingest with provenance/layer/expiration metadata.</li>
 * </ol>
 */
public class KnowledgeDistiller {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[\\p{IsHan}]|[A-Za-z0-9_./-]{2,}");
    private static final String CHINESE_STOP_CHARS =
            "的地得之所了着过吗呢吧啊是在有不没无非否和与或及等为以于对把被让从向而但却是并且如果因则若虽然故由即便"
                    + "就都也很太最更只才又再还仍已经正将要会能可应当需须"
                    + "我你他她它们自己这那其该此谁哪什么怎样请个些每各某一";
    private static final Set<String> STOP_TOKENS = buildStopTokens();

    private static Set<String> buildStopTokens() {
        Set<String> set = new HashSet<String>();
        for (int i = 0; i < CHINESE_STOP_CHARS.length(); i++) {
            set.add(String.valueOf(CHINESE_STOP_CHARS.charAt(i)));
        }
        set.addAll(Arrays.asList(
                "the", "and", "for", "are", "with", "that", "this", "from", "have", "not",
                "but", "you", "your", "can", "will", "was", "were", "has", "had", "been",
                "into", "onto", "about", "what", "when", "where", "which", "who", "how", "why",
                "does", "did", "should", "could", "would", "may", "might", "must", "all", "any",
                "some", "each", "more", "most", "other", "such", "only", "than", "then", "also",
                "very", "just", "its", "our", "their"
        ));
        return Collections.unmodifiableSet(set);
    }

    private final float conflictScoreThreshold;
    private final double lexicalOverlapThreshold;
    private final int conflictTopK;
    private final Long defaultTtlMs;
    private final String defaultVersion;

    public KnowledgeDistiller() {
        this(builder());
    }

    private KnowledgeDistiller(Builder builder) {
        this.conflictScoreThreshold = builder.conflictScoreThreshold;
        this.lexicalOverlapThreshold = builder.lexicalOverlapThreshold;
        this.conflictTopK = Math.max(1, builder.conflictTopK);
        this.defaultTtlMs = builder.defaultTtlMs;
        this.defaultVersion = trimToNull(builder.defaultVersion) == null ? "1.0" : builder.defaultVersion.trim();
    }

    public static Builder builder() {
        return new Builder();
    }

    public KnowledgeCandidate distillFromFeedback(FeedbackRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("record must not be null");
        }
        String question = trimToNull(record.getQuery());
        if (question == null) {
            throw new IllegalArgumentException("record.query must not be blank");
        }
        String answer = record.getRating() == FeedbackRecord.Rating.CORRECTED
                ? firstNonBlank(record.getCorrectedAnswer(), record.getAnswer())
                : firstNonBlank(record.getAnswer(), record.getCorrectedAnswer());
        if (answer == null) {
            throw new IllegalArgumentException("record must contain a non-blank answer or correctedAnswer");
        }

        KnowledgeLayer layer = record.getRating() == FeedbackRecord.Rating.CORRECTED
                ? KnowledgeLayer.VERIFIED_QA
                : KnowledgeLayer.EXPERIENCE;
        double confidence = record.getRating() == FeedbackRecord.Rating.CORRECTED ? 0.90d : 0.75d;

        List<String> entities = extractEntitiesFromResult(record.getRagResult());
        Long expiresAt = defaultTtlMs == null ? null : Long.valueOf(System.currentTimeMillis() + defaultTtlMs.longValue());

        return KnowledgeCandidate.builder()
                .candidateId("kc-" + UUID.randomUUID().toString().substring(0, 8))
                .status(KnowledgeCandidate.Status.PENDING_REVIEW)
                .layer(layer)
                .question(question)
                .canonicalAnswer(answer)
                .applicabilityEntities(entities)
                .version(defaultVersion)
                .sourceSessionId(trimToNull(record.getSessionId()))
                .sourceFeedbackId(trimToNull(record.getFeedbackId()))
                .confidence(Double.valueOf(confidence))
                .expiresAtEpochMs(expiresAt)
                .build();
    }

    public KnowledgeCandidate distillFromConversation(String sessionId,
                                                      String question,
                                                      String answer,
                                                      List<String> entities,
                                                      IChatService optionalSummarizer,
                                                      String model) throws Exception {
        String normalizedQuestion = trimToNull(question);
        String normalizedAnswer = trimToNull(answer);
        if (normalizedQuestion == null) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (normalizedAnswer == null) {
            throw new IllegalArgumentException("answer must not be blank");
        }

        String canonicalQuestion = normalizedQuestion;
        String canonicalAnswer = normalizedAnswer;
        KnowledgeLayer layer = KnowledgeLayer.EXPERIENCE;
        List<String> resolvedEntities = entities == null
                ? Collections.<String>emptyList()
                : new ArrayList<String>(entities);
        double confidence = 0.80d;

        if (optionalSummarizer != null && trimToNull(model) != null) {
            ChatCompletion completion = ChatCompletion.builder()
                    .model(model.trim())
                    .message(ChatMessage.withSystem(
                            "You are an enterprise knowledge curator. Distill the Q&A exchange into a clean, "
                            + "self-contained canonical knowledge entry. Return JSON only: "
                            + "{\"question\": string, \"canonicalAnswer\": string, \"layer\": \"VERIFIED_QA\"|\"EXPERIENCE\", "
                            + "\"entities\": string[], \"confidence\": number}."))
                    .message(ChatMessage.withUser("Question:\n" + normalizedQuestion + "\n\nAnswer:\n" + normalizedAnswer))
                    .temperature(Float.valueOf(0.0f))
                    .stream(Boolean.FALSE)
                    .build();
            ChatCompletionResponse response = optionalSummarizer.chatCompletion(completion);
            String raw = extractText(response);
            if (trimToNull(raw) != null) {
                try {
                    JsonNode root = JsonCodec.readTreeLenient(raw);
                    if (root != null && root.isObject()) {
                        String q = textField(root, "question", "query");
                        String a = textField(root, "canonicalAnswer", "canonical_answer", "answer");
                        if (q != null) {
                            canonicalQuestion = q;
                        }
                        if (a != null) {
                            canonicalAnswer = a;
                        }
                        String layerStr = textField(root, "layer");
                        if (layerStr != null) {
                            layer = parseLayer(layerStr, layer);
                        }
                        List<String> parsedEntities = stringArray(root, "entities", "applicabilityEntities");
                        if (!parsedEntities.isEmpty()) {
                            resolvedEntities = parsedEntities;
                        }
                        JsonNode confNode = root.get("confidence");
                        if (confNode != null && confNode.isNumber()) {
                            confidence = Math.max(0.0d, Math.min(1.0d, confNode.asDouble()));
                        }
                    }
                } catch (JsonCodecException ignored) {
                    // Preserve normalized conversation Q&A on non-JSON summarizer output.
                }
            }
        }

        Long expiresAt = defaultTtlMs == null ? null : Long.valueOf(System.currentTimeMillis() + defaultTtlMs.longValue());
        return KnowledgeCandidate.builder()
                .candidateId("kc-" + UUID.randomUUID().toString().substring(0, 8))
                .status(KnowledgeCandidate.Status.PENDING_REVIEW)
                .layer(layer)
                .question(canonicalQuestion)
                .canonicalAnswer(canonicalAnswer)
                .applicabilityEntities(resolvedEntities)
                .version(defaultVersion)
                .sourceSessionId(trimToNull(sessionId))
                .confidence(Double.valueOf(confidence))
                .expiresAtEpochMs(expiresAt)
                .build();
    }

    /**
     * Checks existing authoritative {@link KnowledgeLayer#OFFICIAL_DOC} passages for overlapping
     * or conflicting clauses. When conflicts are found, marks the candidate
     * {@link KnowledgeCandidate.Status#CONFLICT_DETECTED} and attaches the matching citations.
     */
    public KnowledgeCandidate checkConflicts(KnowledgeCandidate candidate,
                                             RagService ragService,
                                             String dataset) throws Exception {
        return checkConflicts(candidate, ragService, dataset, null);
    }

    /**
     * Checks existing authoritative {@link KnowledgeLayer#OFFICIAL_DOC} passages for overlapping
     * or conflicting clauses while enforcing an optional server-side ACL {@link FilterExpression}.
     */
    public KnowledgeCandidate checkConflicts(KnowledgeCandidate candidate,
                                             RagService ragService,
                                             String dataset,
                                             FilterExpression filterExpression) throws Exception {
        if (candidate == null) {
            throw new IllegalArgumentException("candidate must not be null");
        }
        if (ragService == null) {
            throw new IllegalArgumentException("ragService must not be null");
        }
        String queryText = firstNonBlank(candidate.getQuestion(), candidate.getCanonicalAnswer());
        if (queryText == null) {
            return candidate;
        }

        RagResult filteredResult = ragService.search(RagQuery.builder()
                .query(queryText)
                .dataset(trimToNull(dataset))
                .topK(Integer.valueOf(conflictTopK))
                .filter(Collections.<String, Object>singletonMap(
                        RagMetadataKeys.KNOWLEDGE_LAYER,
                        KnowledgeLayer.OFFICIAL_DOC.name()))
                .filterExpression(filterExpression)
                .includeCitations(true)
                .includeTrace(false)
                .build());

        RagResult activeResult = filteredResult;
        if (activeResult == null || activeResult.getHits() == null || activeResult.getHits().isEmpty()) {
            activeResult = ragService.search(RagQuery.builder()
                    .query(queryText)
                    .dataset(trimToNull(dataset))
                    .topK(Integer.valueOf(conflictTopK))
                    .filterExpression(filterExpression)
                    .includeCitations(true)
                    .includeTrace(false)
                    .build());
        }

        List<RagHit> hits = activeResult == null || activeResult.getHits() == null
                ? Collections.<RagHit>emptyList()
                : activeResult.getHits();
        List<RagCitation> allCitations = activeResult == null || activeResult.getCitations() == null
                ? Collections.<RagCitation>emptyList()
                : activeResult.getCitations();
        Map<String, RagCitation> citationByChunkId = new LinkedHashMap<String, RagCitation>();
        for (RagCitation citation : allCitations) {
            if (citation != null && trimToNull(citation.getChunkId()) != null) {
                citationByChunkId.put(citation.getChunkId().trim(), citation);
            }
        }

        String candidateText = (candidate.getQuestion() == null ? "" : candidate.getQuestion())
                + " " + (candidate.getCanonicalAnswer() == null ? "" : candidate.getCanonicalAnswer());
        Set<String> candidateTokens = tokenize(candidateText);

        List<RagCitation> conflicts = new ArrayList<RagCitation>();
        for (int i = 0; i < hits.size(); i++) {
            RagHit hit = hits.get(i);
            if (hit == null || !isOfficialLayer(hit)) {
                continue;
            }
            Float calibratedScore = RagScoreSupport.calibratedBoundedScore(hit);
            boolean highScore = calibratedScore != null && calibratedScore.floatValue() >= conflictScoreThreshold;
            double overlap = overlapScore(candidateTokens, tokenize(hit.getContent()));
            boolean highOverlap = overlap >= lexicalOverlapThreshold;
            if (highScore || highOverlap) {
                RagCitation citation = hit.getId() != null ? citationByChunkId.get(hit.getId().trim()) : null;
                if (citation == null && i < allCitations.size() && allCitations.get(i) != null) {
                    citation = allCitations.get(i);
                }
                if (citation == null) {
                    citation = RagCitation.builder()
                            .citationId("S" + (i + 1))
                            .documentId(hit.getDocumentId())
                            .chunkId(hit.getId())
                            .sourceName(hit.getSourceName())
                            .pageNumber(hit.getPageNumber())
                            .sectionTitle(hit.getSectionTitle())
                            .score(hit.getScore())
                            .entityLabel(hit.getEntityLabel())
                            .knowledgeLayer(hit.getKnowledgeLayer() == null
                                    ? KnowledgeLayer.OFFICIAL_DOC.name()
                                    : hit.getKnowledgeLayer())
                            .snippet(hit.getContent())
                            .build();
                }
                conflicts.add(citation);
            }
        }

        if (!conflicts.isEmpty()) {
            candidate.setStatus(KnowledgeCandidate.Status.CONFLICT_DETECTED);
            candidate.setConflictingCitations(conflicts);
        }
        return candidate;
    }

    /**
     * Explicitly marks a candidate (including a resolved {@code CONFLICT_DETECTED} entry) as {@code APPROVED}.
     */
    public KnowledgeCandidate approve(KnowledgeCandidate candidate, String approvedBy) {
        if (candidate == null) {
            throw new IllegalArgumentException("candidate must not be null");
        }
        String reviewer = trimToNull(approvedBy);
        if (reviewer == null) {
            throw new IllegalArgumentException("approvedBy must not be blank");
        }
        if (candidate.getStatus() == KnowledgeCandidate.Status.REJECTED) {
            throw new IllegalStateException("Cannot approve a REJECTED knowledge candidate");
        }
        candidate.setStatus(KnowledgeCandidate.Status.APPROVED);
        candidate.setApprovedBy(reviewer);
        candidate.setApprovedAtEpochMs(Long.valueOf(System.currentTimeMillis()));
        return candidate;
    }

    public KnowledgeCandidate reject(KnowledgeCandidate candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("candidate must not be null");
        }
        candidate.setStatus(KnowledgeCandidate.Status.REJECTED);
        return candidate;
    }

    /**
     * Governance-gated promotion and ingestion into {@link RagPipeline}.
     * Rejects {@code REJECTED} candidates and blocks {@code CONFLICT_DETECTED} candidates until
     * explicitly approved via {@link #approve(KnowledgeCandidate, String)}.
     */
    public IngestionResult approveAndIngest(KnowledgeCandidate candidate,
                                            String approvedBy,
                                            RagPipeline pipeline,
                                            String dataset,
                                            String embeddingModel) throws Exception {
        if (candidate == null) {
            throw new IllegalArgumentException("candidate must not be null");
        }
        String reviewer = trimToNull(approvedBy);
        if (reviewer == null) {
            throw new IllegalArgumentException("approvedBy must not be blank");
        }
        if (pipeline == null) {
            throw new IllegalArgumentException("pipeline must not be null");
        }
        if (candidate.getStatus() == KnowledgeCandidate.Status.REJECTED) {
            throw new IllegalStateException("Cannot ingest a REJECTED knowledge candidate: " + candidate.getCandidateId());
        }
        if (candidate.getStatus() == KnowledgeCandidate.Status.CONFLICT_DETECTED) {
            throw new IllegalStateException(
                    "Knowledge candidate has unresolved conflicts with official docs; "
                    + "review conflicts and explicitly approve() before ingestion: " + candidate.getCandidateId());
        }
        if (candidate.getStatus() != KnowledgeCandidate.Status.APPROVED) {
            candidate.setStatus(KnowledgeCandidate.Status.APPROVED);
        }
        candidate.setApprovedBy(reviewer);
        if (candidate.getApprovedAtEpochMs() == null) {
            candidate.setApprovedAtEpochMs(Long.valueOf(System.currentTimeMillis()));
        }

        String candidateId = trimToNull(candidate.getCandidateId()) == null
                ? "kc-" + UUID.randomUUID().toString().substring(0, 8)
                : candidate.getCandidateId().trim();
        candidate.setCandidateId(candidateId);

        KnowledgeLayer layer = candidate.getLayer() == null ? KnowledgeLayer.VERIFIED_QA : candidate.getLayer();
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put(RagMetadataKeys.KNOWLEDGE_LAYER, layer.name());
        metadata.put(RagMetadataKeys.APPROVED_BY, reviewer);
        metadata.put("candidateId", candidateId);
        metadata.put("approvedAtEpochMs", candidate.getApprovedAtEpochMs());
        // Non-Decision invariant (T19): distilled knowledge is reference evidence ONLY and NEVER auto-activates a Decision.
        metadata.put("autoActivateDecision", Boolean.FALSE);
        metadata.put("effectType", KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY);
        if (trimToNull(candidate.getSourceSessionId()) != null) {
            metadata.put(RagMetadataKeys.SOURCE_SESSION_ID, candidate.getSourceSessionId().trim());
        }
        if (trimToNull(candidate.getSourceFeedbackId()) != null) {
            metadata.put("sourceFeedbackId", candidate.getSourceFeedbackId().trim());
        }
        if (candidate.getExpiresAtEpochMs() != null) {
            metadata.put(RagMetadataKeys.EXPIRES_AT, candidate.getExpiresAtEpochMs());
        }

        List<String> entities = candidate.getApplicabilityEntities() == null
                ? Collections.<String>emptyList()
                : candidate.getApplicabilityEntities();
        String primaryEntity = entities.isEmpty() ? null : entities.get(0);

        RagDocument document = RagDocument.builder()
                .documentId("knowledge-" + candidateId)
                .sourceName("distilled-" + layer.name().toLowerCase(Locale.ROOT) + "-" + candidateId)
                .title(candidate.getQuestion())
                .version(trimToNull(candidate.getVersion()) == null ? defaultVersion : candidate.getVersion().trim())
                .entityKeys(entities.isEmpty() ? null : new ArrayList<String>(entities))
                .entityLabel(primaryEntity)
                .expiresAt(candidate.getExpiresAtEpochMs())
                .status("PUBLISHED")
                .knowledgeLayer(layer.name())
                .metadata(metadata)
                .build();

        String content = "Q: " + (candidate.getQuestion() == null ? "" : candidate.getQuestion().trim())
                + "\nA: " + (candidate.getCanonicalAnswer() == null ? "" : candidate.getCanonicalAnswer().trim());

        IngestionRequest request = IngestionRequest.builder()
                .dataset(trimToNull(dataset))
                .embeddingModel(trimToNull(embeddingModel))
                .document(document)
                .source(IngestionSource.text(content))
                .replaceExisting(Boolean.TRUE)
                .build();
        return pipeline.ingest(request);
    }

    private static boolean isOfficialLayer(RagHit hit) {
        String layer = trimToNull(hit.getKnowledgeLayer());
        if (layer == null && hit.getMetadata() != null) {
            Object raw = hit.getMetadata().get(RagMetadataKeys.KNOWLEDGE_LAYER);
            layer = raw == null ? null : trimToNull(String.valueOf(raw));
        }
        return layer == null || KnowledgeLayer.OFFICIAL_DOC.name().equalsIgnoreCase(layer);
    }

    private static List<String> extractEntitiesFromResult(RagResult result) {
        if (result == null) {
            return Collections.emptyList();
        }
        Set<String> entities = new LinkedHashSet<String>();
        if (result.getCandidateEntities() != null) {
            for (String entity : result.getCandidateEntities()) {
                if (trimToNull(entity) != null) {
                    entities.add(entity.trim());
                }
            }
        }
        if (result.getHits() != null) {
            for (RagHit hit : result.getHits()) {
                if (hit == null) {
                    continue;
                }
                if (trimToNull(hit.getEntityLabel()) != null) {
                    entities.add(hit.getEntityLabel().trim());
                }
                if (hit.getEntityKeys() != null) {
                    for (String key : hit.getEntityKeys()) {
                        if (trimToNull(key) != null) {
                            entities.add(key.trim());
                        }
                    }
                }
            }
        }
        return new ArrayList<String>(entities);
    }

    static Set<String> tokenize(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> tokens = new LinkedHashSet<String>();
        Matcher matcher = TOKEN_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String token = matcher.group();
            if (!STOP_TOKENS.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static double overlapScore(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0.0d;
        }
        int shared = 0;
        for (String token : left) {
            if (right.contains(token)) {
                shared++;
            }
        }
        int denom = Math.min(left.size(), right.size());
        return denom == 0 ? 0.0d : (double) shared / (double) denom;
    }

    private static String extractText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return null;
        }
        Choice first = response.getChoices().get(0);
        if (first == null || first.getMessage() == null || first.getMessage().getContent() == null) {
            return null;
        }
        return first.getMessage().getContent().getText();
    }

    private static String textField(JsonNode root, String... names) {
        for (String name : names) {
            JsonNode child = root.get(name);
            if (child != null && child.isTextual()) {
                String value = trimToNull(child.asText());
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    private static List<String> stringArray(JsonNode root, String... names) {
        for (String name : names) {
            JsonNode child = root.get(name);
            if (child != null && child.isArray()) {
                List<String> list = new ArrayList<String>(child.size());
                for (JsonNode item : child) {
                    if (item != null && item.isTextual() && trimToNull(item.asText()) != null) {
                        list.add(item.asText().trim());
                    }
                }
                return list;
            }
        }
        return Collections.emptyList();
    }

    private static KnowledgeLayer parseLayer(String value, KnowledgeLayer fallback) {
        try {
            KnowledgeLayer parsed = KnowledgeLayer.valueOf(value.trim().toUpperCase(Locale.ROOT));
            if (parsed == KnowledgeLayer.VERIFIED_QA || parsed == KnowledgeLayer.EXPERIENCE) {
                return parsed;
            }
            return fallback;
        } catch (IllegalArgumentException ignored) {
            return fallback;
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

        private float conflictScoreThreshold = 0.75f;
        private double lexicalOverlapThreshold = 0.50d;
        private int conflictTopK = 5;
        private Long defaultTtlMs;
        private String defaultVersion = "1.0";

        private Builder() {
        }

        public Builder conflictScoreThreshold(float conflictScoreThreshold) {
            this.conflictScoreThreshold = conflictScoreThreshold;
            return this;
        }

        public Builder lexicalOverlapThreshold(double lexicalOverlapThreshold) {
            this.lexicalOverlapThreshold = lexicalOverlapThreshold;
            return this;
        }

        public Builder conflictTopK(int conflictTopK) {
            this.conflictTopK = conflictTopK;
            return this;
        }

        public Builder defaultTtlMs(Long defaultTtlMs) {
            this.defaultTtlMs = defaultTtlMs;
            return this;
        }

        public Builder defaultVersion(String defaultVersion) {
            this.defaultVersion = defaultVersion;
            return this;
        }

        public KnowledgeDistiller build() {
            return new KnowledgeDistiller(this);
        }
    }
}
