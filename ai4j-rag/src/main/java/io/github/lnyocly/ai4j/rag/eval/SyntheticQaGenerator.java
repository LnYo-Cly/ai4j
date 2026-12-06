package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.codec.JsonCodecException;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.service.IChatService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Generates seed {@link AnnotationCase} records from {@link RagChunk} collections using an
 * {@link IChatService} LLM, covering single-fact QA, table/figure QA, and similar-entity
 * comparison QA when chunks span multiple distinct entities.
 */
public class SyntheticQaGenerator {

    private final IChatService chatService;
    private final String model;
    private final float temperature;
    private final int maxTokens;
    private final int maxCasesPerChunk;
    private final int maxComparisonPairs;
    private final boolean generateComparisonCases;

    public SyntheticQaGenerator(IChatService chatService, String model) {
        this(builder().chatService(chatService).model(model));
    }

    private SyntheticQaGenerator(Builder builder) {
        if (builder.chatService == null) {
            throw new IllegalArgumentException("chatService must not be null");
        }
        String normalizedModel = trimToNull(builder.model);
        if (normalizedModel == null) {
            throw new IllegalArgumentException("model must not be blank");
        }
        this.chatService = builder.chatService;
        this.model = normalizedModel;
        this.temperature = builder.temperature;
        this.maxTokens = Math.max(128, builder.maxTokens);
        this.maxCasesPerChunk = Math.max(1, builder.maxCasesPerChunk);
        this.maxComparisonPairs = Math.max(0, builder.maxComparisonPairs);
        this.generateComparisonCases = builder.generateComparisonCases;
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<AnnotationCase> generate(List<RagChunk> chunks) throws Exception {
        return generate(chunks, null);
    }

    public List<AnnotationCase> generate(List<RagChunk> chunks, String dataset) throws Exception {
        if (chunks == null || chunks.isEmpty()) {
            return Collections.emptyList();
        }
        List<AnnotationCase> results = new ArrayList<AnnotationCase>();
        Map<String, RagChunk> representativeByEntity = new LinkedHashMap<String, RagChunk>();

        for (RagChunk chunk : chunks) {
            if (chunk == null || trimToNull(chunk.getContent()) == null) {
                continue;
            }
            List<String> chunkEntities = extractChunkEntities(chunk);
            for (String entity : chunkEntities) {
                String normalizedKey = entity.toLowerCase(Locale.ROOT);
                if (!representativeByEntity.containsKey(normalizedKey)) {
                    representativeByEntity.put(normalizedKey, chunk);
                }
            }

            boolean isTableOrFigure = isTableOrFigureChunk(chunk);
            String systemPrompt = buildSingleChunkSystemPrompt(isTableOrFigure);
            String userPrompt = buildSingleChunkUserPrompt(chunk, chunkEntities, isTableOrFigure);
            String rawOutput = callModel(systemPrompt, userPrompt);
            List<ParsedQa> parsedList = parseQaItems(rawOutput);
            int limit = Math.min(maxCasesPerChunk, parsedList.size());
            for (int i = 0; i < limit; i++) {
                ParsedQa qa = parsedList.get(i);
                List<String> defaultTags = new ArrayList<String>();
                defaultTags.add(isTableOrFigure ? "table-figure-qa" : "single-fact-qa");
                results.add(buildAnnotationCase(
                        qa,
                        dataset,
                        Collections.singletonList(chunk),
                        chunkEntities,
                        defaultTags
                ));
            }
        }

        if (generateComparisonCases && representativeByEntity.size() >= 2 && maxComparisonPairs > 0) {
            List<Map.Entry<String, RagChunk>> entityEntries =
                    new ArrayList<Map.Entry<String, RagChunk>>(representativeByEntity.entrySet());
            int generatedPairs = 0;
            for (int i = 0; i < entityEntries.size() && generatedPairs < maxComparisonPairs; i++) {
                for (int j = i + 1; j < entityEntries.size() && generatedPairs < maxComparisonPairs; j++) {
                    RagChunk left = entityEntries.get(i).getValue();
                    RagChunk right = entityEntries.get(j).getValue();
                    if (left == right) {
                        continue;
                    }
                    List<String> combinedEntities = mergeEntities(extractChunkEntities(left), extractChunkEntities(right));
                    String systemPrompt = buildComparisonSystemPrompt();
                    String userPrompt = buildComparisonUserPrompt(left, right, combinedEntities);
                    String rawOutput = callModel(systemPrompt, userPrompt);
                    List<ParsedQa> parsedList = parseQaItems(rawOutput);
                    if (!parsedList.isEmpty()) {
                        results.add(buildAnnotationCase(
                                parsedList.get(0),
                                dataset,
                                Arrays.asList(left, right),
                                combinedEntities,
                                Collections.singletonList("entity-comparison")
                        ));
                        generatedPairs++;
                    }
                }
            }
        }

        return results;
    }

    private AnnotationCase buildAnnotationCase(ParsedQa qa,
                                               String dataset,
                                               List<RagChunk> sourceChunks,
                                               List<String> entities,
                                               List<String> defaultTags) {
        long now = System.currentTimeMillis();
        String annotationId = "syn-" + UUID.randomUUID().toString().substring(0, 8);
        Set<String> docIds = new LinkedHashSet<String>();
        Set<String> chunkIds = new LinkedHashSet<String>();
        for (RagChunk chunk : sourceChunks) {
            if (chunk == null) {
                continue;
            }
            if (trimToNull(chunk.getDocumentId()) != null) {
                docIds.add(chunk.getDocumentId().trim());
            }
            if (trimToNull(chunk.getChunkId()) != null) {
                chunkIds.add(chunk.getChunkId().trim());
            }
        }

        Set<String> tags = new LinkedHashSet<String>(defaultTags);
        if (qa.tags != null) {
            for (String tag : qa.tags) {
                String trimmed = trimToNull(tag);
                if (trimmed != null) {
                    tags.add(trimmed);
                }
            }
        }

        EvalCase evalCase = EvalCase.builder()
                .caseId(annotationId)
                .query(qa.query)
                .dataset(trimToNull(dataset))
                .expectedDocIds(new ArrayList<String>(docIds))
                .expectedChunkIds(new ArrayList<String>(chunkIds))
                .targetEntities(new ArrayList<String>(entities))
                .referenceAnswer(qa.referenceAnswer)
                .mustContain(qa.mustContain == null ? Collections.<String>emptyList() : qa.mustContain)
                .tags(new ArrayList<String>(tags))
                .difficulty(trimToNull(qa.difficulty) == null ? "medium" : qa.difficulty.trim())
                .build();

        return AnnotationCase.builder()
                .annotationId(annotationId)
                .status(AnnotationCase.Status.DRAFT)
                .sourceType(AnnotationCase.SourceType.SYNTHETIC)
                .evalCase(evalCase)
                .positiveChunkIds(new ArrayList<String>(chunkIds))
                .failureAttribution(FailureAttribution.NONE)
                .createdAtEpochMs(now)
                .updatedAtEpochMs(now)
                .build();
    }

    private String callModel(String systemPrompt, String userPrompt) throws Exception {
        ChatCompletion completion = ChatCompletion.builder()
                .model(model)
                .message(ChatMessage.withSystem(systemPrompt))
                .message(ChatMessage.withUser(userPrompt))
                .temperature(Float.valueOf(temperature))
                .maxCompletionTokens(Integer.valueOf(maxTokens))
                .stream(Boolean.FALSE)
                .build();
        ChatCompletionResponse response = chatService.chatCompletion(completion);
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return "";
        }
        Choice first = response.getChoices().get(0);
        if (first == null || first.getMessage() == null || first.getMessage().getContent() == null) {
            return "";
        }
        String text = first.getMessage().getContent().getText();
        return text == null ? "" : text;
    }

    private List<ParsedQa> parseQaItems(String rawOutput) {
        if (trimToNull(rawOutput) == null) {
            return Collections.emptyList();
        }
        JsonNode root;
        try {
            root = JsonCodec.readTreeLenient(rawOutput);
        } catch (JsonCodecException ignored) {
            return Collections.emptyList();
        }
        if (root == null) {
            return Collections.emptyList();
        }
        List<JsonNode> nodes = new ArrayList<JsonNode>();
        if (root.isArray()) {
            for (JsonNode child : root) {
                nodes.add(child);
            }
        } else if (root.isObject()) {
            JsonNode arrayNode = firstArray(root, "cases", "items", "qa", "questions", "pairs");
            if (arrayNode != null) {
                for (JsonNode child : arrayNode) {
                    nodes.add(child);
                }
            } else {
                nodes.add(root);
            }
        }

        List<ParsedQa> parsed = new ArrayList<ParsedQa>();
        for (JsonNode node : nodes) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String query = firstText(node, "query", "question");
            String answer = firstText(node, "referenceAnswer", "reference_answer", "answer");
            if (query == null || answer == null) {
                continue;
            }
            List<String> mustContain = stringArray(node, "mustContain", "must_contain", "keywords");
            List<String> tags = stringArray(node, "tags");
            String difficulty = firstText(node, "difficulty");
            parsed.add(new ParsedQa(query, answer, mustContain, tags, difficulty));
        }
        return parsed;
    }

    private String buildSingleChunkSystemPrompt(boolean isTableOrFigure) {
        String focus = isTableOrFigure
                ? "Generate grounded table/figure evaluation QA pairs testing exact numeric values, captions, or visual details."
                : "Generate grounded single-fact evaluation QA pairs strictly answerable from the chunk.";
        return "You are an enterprise RAG evaluation dataset author. " + focus + " "
                + "Return JSON array only without markdown fences: "
                + "[{\"query\": string, \"referenceAnswer\": string, \"mustContain\": string[], \"tags\": string[], \"difficulty\": \"easy\"|\"medium\"|\"hard\"}].";
    }

    private String buildSingleChunkUserPrompt(RagChunk chunk, List<String> entities, boolean isTableOrFigure) {
        StringBuilder sb = new StringBuilder();
        sb.append("Generate up to ").append(maxCasesPerChunk).append(" QA item(s).\n");
        sb.append("Chunk type: ").append(isTableOrFigure ? "table/figure" : "text").append('\n');
        if (!entities.isEmpty()) {
            sb.append("Entities: ").append(joinStrings(entities, ", ")).append('\n');
        }
        if (chunk.getMediaRefs() != null && !chunk.getMediaRefs().isEmpty()) {
            sb.append("Media captions:\n");
            for (RagMediaRef ref : chunk.getMediaRefs()) {
                if (ref == null) {
                    continue;
                }
                if (trimToNull(ref.getCaption()) != null) {
                    sb.append("- ").append(ref.getCaption().trim()).append('\n');
                }
                if (trimToNull(ref.getVisualDescription()) != null) {
                    sb.append("- Visual: ").append(ref.getVisualDescription().trim()).append('\n');
                }
            }
        }
        sb.append("Chunk Content:\n").append(chunk.getContent().trim());
        return sb.toString();
    }

    private String buildComparisonSystemPrompt() {
        return "You are an enterprise RAG evaluation dataset author specializing in cross-entity disambiguation. "
                + "Given passages from two distinct entities or product models, generate 1 comparison QA pair "
                + "that requires distinguishing specific specifications/facts between both entities without mixing them up. "
                + "Return JSON array only without markdown fences: "
                + "[{\"query\": string, \"referenceAnswer\": string, \"mustContain\": string[], \"tags\": [\"entity-comparison\"], \"difficulty\": \"hard\"}].";
    }

    private String buildComparisonUserPrompt(RagChunk left, RagChunk right, List<String> entities) {
        StringBuilder sb = new StringBuilder();
        sb.append("Entities to compare: ").append(joinStrings(entities, " vs ")).append("\n\n");
        sb.append("Entity A Passage:\n").append(left.getContent().trim()).append("\n\n");
        sb.append("Entity B Passage:\n").append(right.getContent().trim());
        return sb.toString();
    }

    private static boolean isTableOrFigureChunk(RagChunk chunk) {
        if (chunk.getMediaRefs() != null && !chunk.getMediaRefs().isEmpty()) {
            return true;
        }
        String content = chunk.getContent();
        if (content == null) {
            return false;
        }
        if (content.contains("|---") || content.contains("| ---")) {
            return true;
        }
        String lower = content.toLowerCase(Locale.ROOT);
        return lower.contains("figure ") || lower.contains("fig.") || lower.contains("table ")
                || content.contains("图") || content.contains("表");
    }

    private static List<String> extractChunkEntities(RagChunk chunk) {
        Set<String> entities = new LinkedHashSet<String>();
        if (chunk.getEntityKeys() != null) {
            for (String key : chunk.getEntityKeys()) {
                String trimmed = trimToNull(key);
                if (trimmed != null) {
                    entities.add(trimmed);
                }
            }
        }
        Map<String, Object> metadata = chunk.getMetadata();
        if (metadata != null && !metadata.isEmpty()) {
            Object label = metadata.get(RagMetadataKeys.ENTITY_LABEL);
            if (label != null && trimToNull(String.valueOf(label)) != null) {
                entities.add(String.valueOf(label).trim());
            }
            Object keys = metadata.get(RagMetadataKeys.ENTITY_KEYS);
            if (keys instanceof Collection) {
                for (Object item : (Collection<?>) keys) {
                    if (item != null && trimToNull(String.valueOf(item)) != null) {
                        entities.add(String.valueOf(item).trim());
                    }
                }
            } else if (keys instanceof String && trimToNull((String) keys) != null) {
                entities.add(((String) keys).trim());
            }
        }
        return new ArrayList<String>(entities);
    }

    private static List<String> mergeEntities(List<String> left, List<String> right) {
        Set<String> merged = new LinkedHashSet<String>();
        if (left != null) {
            merged.addAll(left);
        }
        if (right != null) {
            merged.addAll(right);
        }
        return new ArrayList<String>(merged);
    }

    private static JsonNode firstArray(JsonNode root, String... names) {
        for (String name : names) {
            JsonNode node = root.get(name);
            if (node != null && node.isArray()) {
                return node;
            }
        }
        return null;
    }

    private static String firstText(JsonNode root, String... names) {
        for (String name : names) {
            JsonNode node = root.get(name);
            if (node != null && node.isTextual()) {
                String text = trimToNull(node.asText());
                if (text != null) {
                    return text;
                }
            }
        }
        return null;
    }

    private static List<String> stringArray(JsonNode root, String... names) {
        JsonNode array = firstArray(root, names);
        if (array == null) {
            return Collections.emptyList();
        }
        List<String> items = new ArrayList<String>(array.size());
        for (JsonNode child : array) {
            if (child != null && child.isTextual()) {
                String text = trimToNull(child.asText());
                if (text != null) {
                    items.add(text);
                }
            }
        }
        return items;
    }

    private static String joinStrings(List<String> items, String delimiter) {
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (item == null || item.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(delimiter);
            }
            sb.append(item.trim());
        }
        return sb.toString();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final class ParsedQa {
        private final String query;
        private final String referenceAnswer;
        private final List<String> mustContain;
        private final List<String> tags;
        private final String difficulty;

        private ParsedQa(String query,
                         String referenceAnswer,
                         List<String> mustContain,
                         List<String> tags,
                         String difficulty) {
            this.query = query;
            this.referenceAnswer = referenceAnswer;
            this.mustContain = mustContain;
            this.tags = tags;
            this.difficulty = difficulty;
        }
    }

    public static final class Builder {

        private IChatService chatService;
        private String model;
        private float temperature = 0.2f;
        private int maxTokens = 1024;
        private int maxCasesPerChunk = 2;
        private int maxComparisonPairs = 3;
        private boolean generateComparisonCases = true;

        private Builder() {
        }

        public Builder chatService(IChatService chatService) {
            this.chatService = chatService;
            return this;
        }

        public Builder model(String model) {
            this.model = model;
            return this;
        }

        public Builder temperature(float temperature) {
            this.temperature = temperature;
            return this;
        }

        public Builder maxTokens(int maxTokens) {
            this.maxTokens = maxTokens;
            return this;
        }

        public Builder maxCasesPerChunk(int maxCasesPerChunk) {
            this.maxCasesPerChunk = maxCasesPerChunk;
            return this;
        }

        public Builder maxComparisonPairs(int maxComparisonPairs) {
            this.maxComparisonPairs = maxComparisonPairs;
            return this;
        }

        public Builder generateComparisonCases(boolean generateComparisonCases) {
            this.generateComparisonCases = generateComparisonCases;
            return this;
        }

        public SyntheticQaGenerator build() {
            return new SyntheticQaGenerator(this);
        }
    }
}
