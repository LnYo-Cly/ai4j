package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.client.ModelCall;
import io.github.lnyocly.ai4j.client.ModelCallException;
import io.github.lnyocly.ai4j.client.ModelClient;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.MessageRole;
import io.github.lnyocly.ai4j.model.ModelCallStatus;
import io.github.lnyocly.ai4j.model.ModelEventListener;
import io.github.lnyocly.ai4j.model.ModelItem;
import io.github.lnyocly.ai4j.model.ModelRequest;
import io.github.lnyocly.ai4j.model.ModelResult;
import io.github.lnyocly.ai4j.model.Protocol;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.protocol.Capabilities;
import io.github.lnyocly.ai4j.protocol.Capability;
import io.github.lnyocly.ai4j.protocol.Endpoint;
import io.github.lnyocly.ai4j.rag.ModelClientRagQueryPlanner;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagQueryPlanner;
import io.github.lnyocly.ai4j.rag.Retriever;
import io.github.lnyocly.ai4j.service.IChatService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Lightweight zero-dependency adapters bridging the CLI runtime's live {@link AgentModelClient}
 * (or test-injected {@link IChatService}) to {@code ai4j-rag}'s {@link IChatService} and
 * {@link ModelClient} contracts used by {@code SyntheticQaGenerator}, {@code KnowledgeDistiller},
 * {@code ModelClientRagJudge}, and {@code ModelClientRagQueryPlanner}.
 */
final class KnowledgeModelClientAdapter {

    private KnowledgeModelClientAdapter() {
    }

    static final class ResolvedLlm {
        final IChatService chatService;
        final ModelClient modelClient;
        final String modelName;

        ResolvedLlm(IChatService chatService, ModelClient modelClient, String modelName) {
            this.chatService = chatService;
            this.modelClient = modelClient;
            this.modelName = modelName;
        }

        boolean isAvailable() {
            return chatService != null && modelClient != null && !isBlank(modelName);
        }
    }

    static ResolvedLlm resolve(IChatService overrideChatService,
                               String overrideModelName,
                               AgentModelClient liveAgentClient,
                               String liveModelName) {
        String model = firstNonBlank(overrideModelName, liveModelName);
        if (overrideChatService != null && !isBlank(model)) {
            return new ResolvedLlm(overrideChatService, adaptChatServiceToModelClient(overrideChatService, model), model);
        }
        if (liveAgentClient != null && !isBlank(model)) {
            return new ResolvedLlm(
                    adaptAgentClientToChatService(liveAgentClient, model),
                    adaptAgentClientToModelClient(liveAgentClient, model),
                    model
            );
        }
        return new ResolvedLlm(null, null, model);
    }

    static RagQueryPlanner buildQueryPlanner(ResolvedLlm llm) {
        return buildQueryPlanner(llm, false);
    }

    static RagQueryPlanner buildQueryPlanner(ResolvedLlm llm, boolean lexicalExpansionEnabled) {
        if (llm == null || !llm.isAvailable()) {
            return null;
        }
        return ModelClientRagQueryPlanner.builder()
                .modelClient(llm.modelClient)
                .model(llm.modelName)
                .rewriteEnabled(true)
                .multiQueryEnabled(false)
                .lexicalExpansionEnabled(lexicalExpansionEnabled)
                .maxVariants(lexicalExpansionEnabled ? 4 : 2)
                .build();
    }

    static IChatService adaptAgentClientToChatService(final AgentModelClient agentClient, final String defaultModel) {
        return new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) throws Exception {
                return chatCompletion(req);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) throws Exception {
                String model = req != null && !isBlank(req.getModel()) ? req.getModel().trim() : defaultModel;
                StringBuilder sys = new StringBuilder();
                List<Object> items = new ArrayList<Object>();
                if (req != null && req.getMessages() != null) {
                    for (ChatMessage msg : req.getMessages()) {
                        if (msg == null) {
                            continue;
                        }
                        String role = msg.getRole() == null ? "user" : msg.getRole().trim().toLowerCase(Locale.ROOT);
                        String text = msg.getContent() == null ? "" : (msg.getContent().getText() == null ? "" : msg.getContent().getText());
                        if ("system".equals(role)) {
                            if (sys.length() > 0) {
                                sys.append('\n');
                            }
                            sys.append(text);
                        } else {
                            Map<String, Object> item = new LinkedHashMap<String, Object>();
                            item.put("type", "message");
                            item.put("role", role);
                            item.put("content", text);
                            items.add(item);
                        }
                    }
                }
                AgentPrompt.AgentPromptBuilder pb = AgentPrompt.builder()
                        .model(model)
                        .systemPrompt(sys.length() == 0 ? null : sys.toString())
                        .items(items)
                        .tools(Collections.emptyList())
                        .stream(false);
                if (req != null && req.getTemperature() != null) {
                    pb.temperature(Double.valueOf(req.getTemperature().doubleValue()));
                }
                if (req != null && req.getMaxCompletionTokens() != null) {
                    pb.maxOutputTokens(req.getMaxCompletionTokens());
                } else if (req != null && req.getMaxTokens() != null) {
                    pb.maxOutputTokens(req.getMaxTokens());
                }
                AgentModelResult res = agentClient.create(pb.build());
                String outText = res == null || res.getOutputText() == null ? "" : res.getOutputText();
                return wrapChatResponse(model, outText);
            }

            @Override
            public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion req, SseListener listener) {
                throw new UnsupportedOperationException("Streaming not required for knowledge adapter");
            }

            @Override
            public void chatCompletionStream(ChatCompletion req, SseListener listener) {
                throw new UnsupportedOperationException("Streaming not required for knowledge adapter");
            }
        };
    }

    static ModelClient adaptAgentClientToModelClient(final AgentModelClient agentClient, final String defaultModel) {
        return new ModelClient() {
            @Override
            public Endpoint endpoint() {
                return null;
            }

            @Override
            public Capabilities capabilities() {
                return null;
            }

            @Override
            public void require(Capability capability) {
                // No-op for lightweight CLI adapter
            }

            @Override
            public ModelResult create(ModelRequest request) throws ModelCallException {
                try {
                    String model = request != null && !isBlank(request.getModel()) ? request.getModel().trim() : defaultModel;
                    StringBuilder sys = new StringBuilder();
                    List<Object> items = new ArrayList<Object>();
                    if (request != null && request.getItems() != null) {
                        for (ModelItem item : request.getItems()) {
                            if (!(item instanceof Message)) {
                                continue;
                            }
                            Message msg = (Message) item;
                            String text = msg.textContent();
                            if (msg.getRole() == MessageRole.SYSTEM) {
                                if (sys.length() > 0) {
                                    sys.append('\n');
                                }
                                sys.append(text);
                            } else {
                                Map<String, Object> m = new LinkedHashMap<String, Object>();
                                m.put("type", "message");
                                m.put("role", msg.getRole() == MessageRole.ASSISTANT ? "assistant" : "user");
                                m.put("content", text);
                                items.add(m);
                            }
                        }
                    }
                    AgentPrompt.AgentPromptBuilder pb = AgentPrompt.builder()
                            .model(model)
                            .systemPrompt(sys.length() == 0 ? null : sys.toString())
                            .items(items)
                            .tools(Collections.emptyList())
                            .stream(false);
                    if (request != null && request.getTemperature() != null) {
                        pb.temperature(request.getTemperature());
                    }
                    if (request != null && request.getMaxOutputTokens() != null) {
                        pb.maxOutputTokens(request.getMaxOutputTokens());
                    }
                    AgentModelResult res = agentClient.create(pb.build());
                    String text = res == null || res.getOutputText() == null ? "" : res.getOutputText();
                    return ModelResult.builder()
                            .item(Message.assistant().text(text).build())
                            .stopReason("stop")
                            .build();
                } catch (Exception ex) {
                    throw new ModelCallException(
                            Protocol.CHAT_COMPLETIONS,
                            500,
                            ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(),
                            null,
                            ModelCallStatus.FAILED);
                }
            }

            @Override
            public ModelCall createStream(ModelRequest request, ModelEventListener listener) {
                throw new UnsupportedOperationException("Streaming not required for knowledge adapter");
            }
        };
    }

    static ModelClient adaptChatServiceToModelClient(final IChatService chatService, final String defaultModel) {
        return new ModelClient() {
            @Override
            public Endpoint endpoint() {
                return null;
            }

            @Override
            public Capabilities capabilities() {
                return null;
            }

            @Override
            public void require(Capability capability) {
                // No-op for lightweight CLI adapter
            }

            @Override
            public ModelResult create(ModelRequest request) throws ModelCallException {
                try {
                    String model = request != null && !isBlank(request.getModel()) ? request.getModel().trim() : defaultModel;
                    ChatCompletion.ChatCompletionBuilder cb = ChatCompletion.builder()
                            .model(model)
                            .stream(Boolean.FALSE);
                    if (request != null && request.getTemperature() != null) {
                        cb.temperature(Float.valueOf(request.getTemperature().floatValue()));
                    }
                    if (request != null && request.getMaxOutputTokens() != null) {
                        cb.maxCompletionTokens(request.getMaxOutputTokens());
                    }
                    if (request != null && request.getItems() != null) {
                        for (ModelItem item : request.getItems()) {
                            if (!(item instanceof Message)) {
                                continue;
                            }
                            Message msg = (Message) item;
                            String text = msg.textContent();
                            if (msg.getRole() == MessageRole.SYSTEM) {
                                cb.message(ChatMessage.withSystem(text));
                            } else if (msg.getRole() == MessageRole.ASSISTANT) {
                                cb.message(ChatMessage.withAssistant(text));
                            } else {
                                cb.message(ChatMessage.withUser(text));
                            }
                        }
                    }
                    ChatCompletionResponse resp = chatService.chatCompletion(cb.build());
                    String text = "";
                    if (resp != null && resp.getChoices() != null && !resp.getChoices().isEmpty()) {
                        Choice first = resp.getChoices().get(0);
                        if (first != null && first.getMessage() != null && first.getMessage().getContent() != null
                                && first.getMessage().getContent().getText() != null) {
                            text = first.getMessage().getContent().getText();
                        }
                    }
                    return ModelResult.builder()
                            .item(Message.assistant().text(text).build())
                            .stopReason("stop")
                            .build();
                } catch (Exception ex) {
                    throw new ModelCallException(
                            Protocol.CHAT_COMPLETIONS,
                            500,
                            ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(),
                            null,
                            ModelCallStatus.FAILED);
                }
            }

            @Override
            public ModelCall createStream(ModelRequest request, ModelEventListener listener) {
                throw new UnsupportedOperationException("Streaming not required for knowledge adapter");
            }
        };
    }

    private static ChatCompletionResponse wrapChatResponse(String model, String text) {
        Choice choice = new Choice();
        choice.setIndex(Integer.valueOf(0));
        choice.setMessage(ChatMessage.withAssistant(text));
        choice.setFinishReason("stop");
        ChatCompletionResponse response = new ChatCompletionResponse();
        response.setId("kb-" + UUID.randomUUID().toString().substring(0, 8));
        response.setObject("chat.completion");
        response.setCreated(Long.valueOf(System.currentTimeMillis() / 1000L));
        response.setModel(model);
        response.setChoices(Collections.singletonList(choice));
        return response;
    }

    private static String firstNonBlank(String a, String b) {
        if (!isBlank(a)) {
            return a.trim();
        }
        if (!isBlank(b)) {
            return b.trim();
        }
        return null;
    }

    static Retriever weightedHybridRetriever(final Retriever dense, final Retriever lexical, final double denseWeight) {
        final double wDense = Math.max(0.05d, Math.min(0.95d, denseWeight));
        final double wLex = 1.0d - wDense;
        return new Retriever() {
            @Override
            public List<RagHit> retrieve(RagQuery query) throws Exception {
                List<RagHit> denseHits = Collections.emptyList();
                List<RagHit> lexHits = Collections.emptyList();
                Exception dErr = null;
                Exception lErr = null;
                try {
                    List<RagHit> rawDense = dense.retrieve(query);
                    denseHits = rawDense == null ? Collections.<RagHit>emptyList() : rawDense;
                } catch (Exception ex) {
                    dErr = ex;
                }
                try {
                    List<RagHit> rawLex = lexical.retrieve(query);
                    lexHits = rawLex == null ? Collections.<RagHit>emptyList() : rawLex;
                } catch (Exception ex) {
                    lErr = ex;
                }
                if (dErr != null && lErr != null) {
                    throw dErr;
                }
                Map<String, RagHit> byKey = new LinkedHashMap<String, RagHit>();
                Map<String, Double> scores = new LinkedHashMap<String, Double>();
                accumulateRrf(denseHits, wDense, byKey, scores);
                accumulateRrf(lexHits, wLex, byKey, scores);
                List<RagHit> merged = new ArrayList<RagHit>(byKey.size());
                for (Map.Entry<String, RagHit> e : byKey.entrySet()) {
                    float score = scores.get(e.getKey()).floatValue();
                    RagHit copy = copyHit(e.getValue());
                    copy.setRetrieverSource("hybrid");
                    copy.setFusionScore(Float.valueOf(score));
                    copy.setScore(Float.valueOf(score));
                    merged.add(copy);
                }
                Collections.sort(merged, new Comparator<RagHit>() {
                    @Override
                    public int compare(RagHit a, RagHit b) {
                        float sa = a.getScore() == null ? 0.0f : a.getScore().floatValue();
                        float sb = b.getScore() == null ? 0.0f : b.getScore().floatValue();
                        return Float.compare(sb, sa);
                    }
                });
                int limit = query == null || query.getTopK() == null || query.getTopK().intValue() <= 0
                        ? merged.size() : Math.min(query.getTopK().intValue(), merged.size());
                List<RagHit> out = new ArrayList<RagHit>(limit);
                for (int i = 0; i < limit; i++) {
                    RagHit ranked = merged.get(i);
                    ranked.setRank(Integer.valueOf(i + 1));
                    out.add(ranked);
                }
                return out;
            }

            @Override
            public String retrieverSource() {
                return "hybrid";
            }
        };
    }

    private static RagHit copyHit(RagHit src) {
        return RagHit.builder()
                .id(src.getId())
                .score(src.getScore())
                .rank(src.getRank())
                .retrieverSource(src.getRetrieverSource())
                .retrievalScore(src.getRetrievalScore())
                .fusionScore(src.getFusionScore())
                .rerankScore(src.getRerankScore())
                .content(src.getContent())
                .displayContent(src.getDisplayContent())
                .metadata(src.getMetadata() == null ? null : new LinkedHashMap<String, Object>(src.getMetadata()))
                .documentId(src.getDocumentId())
                .parentChunkId(src.getParentChunkId())
                .chunkRole(src.getChunkRole())
                .sourceName(src.getSourceName())
                .sourcePath(src.getSourcePath())
                .sourceUri(src.getSourceUri())
                .pageNumber(src.getPageNumber())
                .pageEnd(src.getPageEnd())
                .sectionTitle(src.getSectionTitle())
                .sectionPath(src.getSectionPath())
                .charStart(src.getCharStart())
                .charEnd(src.getCharEnd())
                .chunkIndex(src.getChunkIndex())
                .bboxes(src.getBboxes())
                .mediaRefs(src.getMediaRefs())
                .entityKeys(src.getEntityKeys())
                .entityLabel(src.getEntityLabel())
                .version(src.getVersion())
                .knowledgeLayer(src.getKnowledgeLayer())
                .scoreDetails(src.getScoreDetails())
                .build();
    }

    private static void accumulateRrf(List<RagHit> hits, double weight, Map<String, RagHit> byKey, Map<String, Double> scores) {
        if (hits == null) {
            return;
        }
        for (int i = 0; i < hits.size(); i++) {
            RagHit h = hits.get(i);
            if (h == null) {
                continue;
            }
            String key = stableHitKey(h, i);
            if (!byKey.containsKey(key)) {
                byKey.put(key, h);
            }
            Double prev = scores.get(key);
            scores.put(key, Double.valueOf((prev == null ? 0.0d : prev.doubleValue()) + (weight / (60.0d + (i + 1)))));
        }
    }

    private static String stableHitKey(RagHit h, int index) {
        if (!isBlank(h.getId())) {
            return h.getId().trim();
        }
        if (!isBlank(h.getDocumentId())) {
            return h.getDocumentId().trim() + "#" + (h.getChunkIndex() == null ? "-" : String.valueOf(h.getChunkIndex()));
        }
        if (!isBlank(h.getContent())) {
            return h.getContent().trim();
        }
        return "hit-" + index;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
