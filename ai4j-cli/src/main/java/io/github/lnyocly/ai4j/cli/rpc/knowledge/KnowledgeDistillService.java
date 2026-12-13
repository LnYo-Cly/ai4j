package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeLayer;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.service.IRerankService;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Session-level Knowledge Distillation service:
 * <ul>
 *   <li>{@code preview}: extracts 1..5 structured {@link KnowledgeCandidate} entries from a session
 *       using {@code ai4j-rag}'s {@link KnowledgeDistiller} and checks every candidate against the
 *       target local/workspace dataset for {@code DUPLICATE} and authoritative {@code OFFICIAL_DOC}
 *       {@code CONFLICT} matches. Never writes to the dataset.</li>
 *   <li>{@code commit}: ingests ONLY explicitly user-approved candidates as Inline Notes carrying
 *       {@code knowledgeLayer}, {@code sourceSessionId}, {@code version}, and {@code distilledAt}
 *       provenance metadata.</li>
 * </ul>
 */
public final class KnowledgeDistillService {

    public static final int DEFAULT_MAX_CANDIDATES = 5;

    private final KnowledgeBaseService knowledgeService;
    private final KnowledgeDistiller distiller;

    public KnowledgeDistillService(KnowledgeBaseService knowledgeService) {
        if (knowledgeService == null) {
            throw new IllegalArgumentException("knowledgeService is required");
        }
        this.knowledgeService = knowledgeService;
        this.distiller = KnowledgeDistiller.builder()
                .conflictScoreThreshold(0.65f)
                .lexicalOverlapThreshold(0.40d)
                .conflictTopK(5)
                .defaultVersion("1.0")
                .build();
    }

    public KnowledgeDistillModels.DistillPreviewResponse preview(KnowledgeDistillModels.DistillPreviewRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("Distill preview request is required");
        }
        KnowledgeDatasetModels.DatasetRecord ds = requireWritableDataset(request.datasetId);
        List<KnowledgeDistillModels.ConversationTurn> turns = resolveConversationTurns(request);
        if (turns.isEmpty()) {
            throw new IllegalArgumentException(
                    "No conversation turns found to distill (provide non-empty turns or a valid sessionId with history).");
        }

        int maxCandidates = request.maxCandidates == null || request.maxCandidates.intValue() <= 0
                ? DEFAULT_MAX_CANDIDATES
                : Math.max(1, Math.min(DEFAULT_MAX_CANDIDATES, request.maxCandidates.intValue()));
        List<QaExchange> allExchanges = pairExchanges(turns);
        if (allExchanges.isEmpty()) {
            throw new IllegalArgumentException("No valid user/assistant Q&A exchanges found in the selected turns.");
        }
        List<QaExchange> exchanges = sliceLastNExchanges(allExchanges, request.lastNTurns);

        KnowledgeModelClientAdapter.ResolvedLlm llm = knowledgeService.resolveLiveLlm();
        boolean usedLlm = false;
        List<DistilledDraft> drafts = new ArrayList<DistilledDraft>();

        if (llm != null && llm.isAvailable()) {
            List<DistilledDraft> llmDrafts = tryExtractMultiWithLlm(llm, request.sessionId, exchanges, maxCandidates);
            if (!llmDrafts.isEmpty()) {
                drafts.addAll(llmDrafts);
                usedLlm = true;
            }
        }
        if (drafts.isEmpty()) {
            int start = Math.max(0, exchanges.size() - maxCandidates);
            for (int i = start; i < exchanges.size() && drafts.size() < maxCandidates; i++) {
                QaExchange ex = exchanges.get(i);
                KnowledgeCandidate cand = distiller.distillFromConversation(
                        request.sessionId, ex.question, ex.answer, Collections.<String>emptyList(), null, null);
                drafts.add(new DistilledDraft(KnowledgeDistillConflictAnalyzer.deriveTitle(cand.getQuestion()), cand));
            }
        }

        RagService datasetRagService = buildDatasetRagService(ds);
        KnowledgeStorageContext.ScopeStores stores = knowledgeService.getStorage().storesFor(ds.scope);
        List<KnowledgeDistillModels.DistillCandidateView> candidateViews =
                new ArrayList<KnowledgeDistillModels.DistillCandidateView>(drafts.size());

        for (DistilledDraft draft : drafts) {
            KnowledgeCandidate checked = distiller.checkConflicts(draft.candidate, datasetRagService, ds.id);
            candidateViews.add(KnowledgeDistillConflictAnalyzer.analyzeCandidate(
                    ds, draft.title, checked, datasetRagService, stores.chunkStore));
        }

        KnowledgeDistillModels.DistillPreviewResponse resp = new KnowledgeDistillModels.DistillPreviewResponse();
        resp.sessionId = trimToNull(request.sessionId);
        resp.datasetId = ds.id;
        resp.datasetName = ds.name;
        resp.analyzedTurnCount = exchanges.size();
        resp.usedLlm = usedLlm;
        resp.modelUsed = usedLlm && llm != null ? llm.modelName : null;
        resp.redactedItems = KnowledgeDistillGovernanceSupport.desensitizePreviewCandidates(candidateViews);
        resp.autoActivateDecision = false;
        resp.effectType = io.github.lnyocly.ai4j.rag.distill.KnowledgeDistillDesensitizer.EFFECT_TYPE_REFERENCE_ONLY;
        resp.candidates = candidateViews;
        resp.generatedAt = System.currentTimeMillis();
        return resp;
    }

    public KnowledgeDistillModels.DistillCommitResponse commit(KnowledgeDistillModels.DistillCommitRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("Distill commit request is required");
        }
        KnowledgeDatasetModels.DatasetRecord ds = requireWritableDataset(request.datasetId);
        if (request.candidates == null || request.candidates.isEmpty()) {
            throw new IllegalArgumentException("At least one approved knowledge candidate is required to commit.");
        }
        KnowledgeDistillGovernanceSupport.ResolvedDistillGovernance gov =
                KnowledgeDistillGovernanceSupport.validateCommit(
                        request, ds, knowledgeService.getStorage().getWorkspacePath());

        String approvedBy = isBlank(request.approvedBy) ? "user" : request.approvedBy.trim();
        long now = System.currentTimeMillis();
        List<KnowledgeDistillModels.CommittedDocument> committed = new ArrayList<KnowledgeDistillModels.CommittedDocument>();
        List<KnowledgeCandidate> approvedForWiki = new ArrayList<KnowledgeCandidate>();
        int skippedUnselected = 0;

        for (KnowledgeDistillModels.DistillCandidateView item : request.candidates) {
            if (item == null) {
                continue;
            }
            if (Boolean.FALSE.equals(item.getSelected())) {
                skippedUnselected++;
                continue;
            }
            if (isBlank(item.question) || isBlank(item.canonicalAnswer)) {
                continue;
            }
            String candId = isBlank(item.candidateId)
                    ? ("kc-" + UUID.randomUUID().toString().substring(0, 8))
                    : item.candidateId.trim();
            String title = isBlank(item.title)
                    ? KnowledgeDistillConflictAnalyzer.deriveTitle(item.question)
                    : item.title.trim();
            String layer = sanitizeDistilledLayer(item.layer);
            String version = isBlank(item.version) ? "1.0" : item.version.trim();
            String sessionId = firstNonBlank(item.sourceSessionId, request.sourceSessionId);
            List<String> entities = KnowledgeDatasetModels.normalizeStringList(item.applicabilityEntities);

            String markdown = formatDistilledNoteMarkdown(
                    title, item.question.trim(), item.canonicalAnswer.trim(), entities, layer, version, sessionId);

            Map<String, Object> extraMeta = new LinkedHashMap<String, Object>();
            extraMeta.put("distilled", Boolean.TRUE);
            extraMeta.put("layer", layer);
            extraMeta.put(RagMetadataKeys.KNOWLEDGE_LAYER, layer);
            extraMeta.put(RagMetadataKeys.VERSION, version);
            extraMeta.put("distilledAt", Long.valueOf(now));
            extraMeta.put("candidateId", candId);
            extraMeta.put(RagMetadataKeys.APPROVED_BY, approvedBy);
            extraMeta.put("targetScope", gov.targetScope);
            extraMeta.put("autoActivateDecision", Boolean.FALSE);
            extraMeta.put("effectType", gov.effectType);
            if (!isBlank(sessionId)) {
                extraMeta.put(RagMetadataKeys.SOURCE_SESSION_ID, sessionId);
            }
            if (!entities.isEmpty()) {
                extraMeta.put(RagMetadataKeys.ENTITY_KEYS, entities);
                extraMeta.put(RagMetadataKeys.ENTITY_LABEL, entities.get(0));
            }
            if (item.confidence != null) {
                extraMeta.put("confidence", item.confidence);
            }

            List<String> tags = new ArrayList<String>();
            tags.add("distilled");
            tags.add(layer.toLowerCase(Locale.ROOT));
            for (String entity : entities) {
                tags.add(entity);
            }

            String docId = "distill-" + KnowledgeDatasetRegistry.sanitizeId(candId);
            IngestionResult ingested = knowledgeService.upsertInlineNoteWithMetadata(
                    ds.id, docId, title, markdown, tags, layer, version, entities, extraMeta);

            KnowledgeDistillModels.CommittedDocument cd = new KnowledgeDistillModels.CommittedDocument();
            cd.documentId = docId;
            cd.candidateId = candId;
            cd.title = title;
            cd.layer = layer;
            cd.version = version;
            cd.sourceSessionId = sessionId;
            cd.distilledAt = now;
            cd.chunkCount = ingested == null || ingested.getChunks() == null ? 0 : ingested.getChunks().size();
            committed.add(cd);

            approvedForWiki.add(KnowledgeCandidate.builder()
                    .candidateId(candId)
                    .sourceSessionId(sessionId)
                    .question(item.question.trim())
                    .canonicalAnswer(item.canonicalAnswer.trim())
                    .applicabilityEntities(entities)
                    .layer(parseDistilledLayer(layer))
                    .version(version)
                    .confidence(item.confidence)
                    .status(KnowledgeCandidate.Status.APPROVED)
                    .approvedBy(approvedBy)
                    .build());
        }

        if (committed.isEmpty()) {
            if (skippedUnselected > 0) {
                KnowledgeDistillModels.DistillCommitResponse skippedResp = new KnowledgeDistillModels.DistillCommitResponse();
                skippedResp.datasetId = ds.id;
                skippedResp.targetScope = gov.targetScope;
                skippedResp.autoActivateDecision = false;
                skippedResp.decisionCreated = false;
                skippedResp.effectType = gov.effectType;
                skippedResp.committedCount = 0;
                skippedResp.skippedCount = skippedUnselected;
                skippedResp.documents = committed;
                return skippedResp;
            }
            throw new IllegalArgumentException("No valid approved candidates with non-blank question and canonicalAnswer were supplied.");
        }

        KnowledgeDistillModels.DistillCommitResponse resp = new KnowledgeDistillModels.DistillCommitResponse();
        resp.datasetId = ds.id;
        resp.targetScope = gov.targetScope;
        resp.autoActivateDecision = false;
        resp.decisionCreated = false;
        resp.effectType = gov.effectType;
        resp.committedCount = committed.size();
        resp.skippedCount = skippedUnselected;
        resp.documents = committed;

        if (request.mergeToWiki && !approvedForWiki.isEmpty()) {
            KnowledgeWikiModels.WikiDistillPatchResult patch =
                    knowledgeService.getWikiService().applyDistillMerge(ds.id, approvedForWiki);
            resp.wikiMerged = patch != null && patch.getMergedCandidateCount() > 0;
            if (patch != null && patch.getManifest() != null) {
                resp.wikiRevision = Integer.valueOf(patch.getManifest().getWikiRevision());
            }
            List<String> touched = new ArrayList<String>();
            if (patch != null) {
                if (patch.getCreatedPageSlugs() != null) touched.addAll(patch.getCreatedPageSlugs());
                if (patch.getUpdatedPageSlugs() != null) touched.addAll(patch.getUpdatedPageSlugs());
                if (patch.getAppendedHumanPageSlugs() != null) {
                    for (String s : patch.getAppendedHumanPageSlugs()) {
                        if (!touched.contains(s)) touched.add(s);
                    }
                    resp.preservedHumanPages = new ArrayList<String>(patch.getAppendedHumanPageSlugs());
                } else {
                    resp.preservedHumanPages = Collections.emptyList();
                }
            }
            resp.touchedWikiSlugs = touched;
        }
        return resp;
    }

    private List<DistilledDraft> tryExtractMultiWithLlm(KnowledgeModelClientAdapter.ResolvedLlm llm,
                                                        String sessionId,
                                                        List<QaExchange> exchanges,
                                                        int maxCandidates) {
        try {
            StringBuilder transcript = new StringBuilder();
            for (int i = 0; i < exchanges.size(); i++) {
                QaExchange ex = exchanges.get(i);
                transcript.append("Turn ").append(i + 1).append(":\n");
                transcript.append("User: ").append(KnowledgeDistillConflictAnalyzer.clip(ex.question, 1200)).append('\n');
                transcript.append("Assistant: ").append(KnowledgeDistillConflictAnalyzer.clip(ex.answer, 2000)).append("\n\n");
            }
            ChatCompletion completion = ChatCompletion.builder()
                    .model(llm.modelName)
                    .message(ChatMessage.withSystem(
                            "You are an enterprise knowledge curator. Extract 1 to " + maxCandidates
                            + " high-value, self-contained knowledge cards from the troubleshooting/Q&A conversation. "
                            + "Preserve the original language and key technical terms/identifiers of the conversation. "
                            + "Return JSON array only without markdown fences: "
                            + "[{\"title\": string, \"question\": string, \"canonicalAnswer\": string, "
                            + "\"applicabilityEntities\": string[], \"layer\": \"EXPERIENCE\"|\"VERIFIED_QA\", \"confidence\": number}]."))
                    .message(ChatMessage.withUser(transcript.toString()))
                    .temperature(Float.valueOf(0.0f))
                    .stream(Boolean.FALSE)
                    .build();
            ChatCompletionResponse response = llm.chatService.chatCompletion(completion);
            String raw = extractChatText(response);
            if (isBlank(raw)) return Collections.emptyList();
            JsonNode root = JsonCodec.readTreeLenient(raw);
            if (root == null) return Collections.emptyList();

            List<JsonNode> items = new ArrayList<JsonNode>();
            if (root.isArray()) {
                for (JsonNode child : root) items.add(child);
            } else if (root.isObject()) {
                JsonNode arr = root.get("candidates");
                if (arr == null || !arr.isArray()) arr = root.get("items");
                if (arr != null && arr.isArray()) {
                    for (JsonNode child : arr) items.add(child);
                } else {
                    items.add(root);
                }
            }
            List<DistilledDraft> out = new ArrayList<DistilledDraft>();
            for (JsonNode node : items) {
                if (node == null || !node.isObject() || out.size() >= maxCandidates) continue;
                String q = firstText(node, "question", "query");
                String a = firstText(node, "canonicalAnswer", "canonical_answer", "answer");
                if (isBlank(q) || isBlank(a)) continue;
                String title = firstNonBlank(firstText(node, "title"), KnowledgeDistillConflictAnalyzer.deriveTitle(q));
                List<String> entities = readStringArray(node, "applicabilityEntities", "entities");
                KnowledgeCandidate base = distiller.distillFromConversation(sessionId, q, a, entities, null, null);
                String layerStr = firstText(node, "layer");
                if (!isBlank(layerStr)) base.setLayer(parseDistilledLayer(layerStr));
                JsonNode conf = node.get("confidence");
                if (conf != null && conf.isNumber()) {
                    base.setConfidence(Double.valueOf(Math.max(0.0d, Math.min(1.0d, conf.asDouble()))));
                }
                out.add(new DistilledDraft(title, base));
            }
            return out;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    private RagService buildDatasetRagService(final KnowledgeDatasetModels.DatasetRecord ds) throws Exception {
        KnowledgeStorageContext.ScopeStores stores = knowledgeService.getStorage().storesFor(ds.scope);
        IEmbeddingService emb = knowledgeService.resolveEmbeddingService();
        final String embModel = knowledgeService.resolveEmbeddingModel(ds.profile);
        IRerankService rerank = knowledgeService.resolveRerankService();
        RagModelsConfig cfg = knowledgeService.getRagModelsConfig();
        String rerankModel = cfg != null && cfg.getReranker() != null ? cfg.getReranker().getModel() : null;
        final KnowledgeExecutionEngine.LocalRagRuntime runtime = knowledgeService.getEngine().buildLocalRagRuntime(
                stores, ds.id, ds.profile, emb, embModel, rerank, rerankModel, null);
        return new RagService() {
            @Override
            public RagResult search(RagQuery query) throws Exception {
                return runtime.ragService.search(query.toBuilder()
                        .dataset(ds.id)
                        .embeddingModel(runtime.embeddingReady ? embModel : null)
                        .build());
            }
        };
    }

    private List<KnowledgeDistillModels.ConversationTurn> resolveConversationTurns(
            KnowledgeDistillModels.DistillPreviewRequest req) throws IOException {
        if (req.turns != null && !req.turns.isEmpty()) {
            List<KnowledgeDistillModels.ConversationTurn> clean = new ArrayList<KnowledgeDistillModels.ConversationTurn>();
            for (KnowledgeDistillModels.ConversationTurn t : req.turns) {
                if (t != null && !isBlank(t.effectiveText())) clean.add(t);
            }
            if (!clean.isEmpty()) return clean;
        }
        String sessionId = trimToNull(req.sessionId);
        if (sessionId == null) return Collections.emptyList();
        List<KnowledgeDistillModels.ConversationTurn> fromLoader = knowledgeService.loadSessionTurns(sessionId);
        if (fromLoader != null && !fromLoader.isEmpty()) return fromLoader;
        return KnowledgeDistillConflictAnalyzer.loadSessionTurnsFromDisk(
                knowledgeService.getStorage().getWorkspacePath(), sessionId);
    }

    private KnowledgeDatasetModels.DatasetRecord requireWritableDataset(String datasetId) {
        KnowledgeDatasetModels.DatasetRecord ds = knowledgeService.getRegistry().require(datasetId);
        if (ds.scope == KnowledgeDatasetModels.DatasetScope.REMOTE || ds.readOnly) {
            throw new IllegalArgumentException(
                    "Knowledge distillation requires a writable local/workspace dataset (rejected read-only/REMOTE dataset: " + ds.id + ")");
        }
        return ds;
    }

    private static List<QaExchange> sliceLastNExchanges(List<QaExchange> exchanges, Integer lastNTurns) {
        if (lastNTurns == null || lastNTurns.intValue() <= 0 || exchanges.size() <= lastNTurns.intValue()) {
            return exchanges;
        }
        return new ArrayList<QaExchange>(exchanges.subList(exchanges.size() - lastNTurns.intValue(), exchanges.size()));
    }

    private static List<QaExchange> pairExchanges(List<KnowledgeDistillModels.ConversationTurn> turns) {
        List<QaExchange> out = new ArrayList<QaExchange>();
        String pendingUser = null;
        StringBuilder pendingAssistant = new StringBuilder();
        for (KnowledgeDistillModels.ConversationTurn t : turns) {
            if (t == null || isBlank(t.effectiveText())) continue;
            String role = t.role == null ? "user" : t.role.trim().toLowerCase(Locale.ROOT);
            if ("user".equals(role)) {
                if (pendingUser != null && pendingAssistant.length() > 0) {
                    out.add(new QaExchange(pendingUser, pendingAssistant.toString().trim()));
                    pendingAssistant.setLength(0);
                }
                pendingUser = t.effectiveText();
            } else if ("assistant".equals(role) && pendingUser != null) {
                if (pendingAssistant.length() > 0) pendingAssistant.append("\n\n");
                pendingAssistant.append(t.effectiveText());
            }
        }
        if (pendingUser != null && pendingAssistant.length() > 0) {
            out.add(new QaExchange(pendingUser, pendingAssistant.toString().trim()));
        }
        return out;
    }

    private static String formatDistilledNoteMarkdown(String title,
                                                      String question,
                                                      String answer,
                                                      List<String> entities,
                                                      String layer,
                                                      String version,
                                                      String sessionId) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title).append("\n\n");
        sb.append("## Question\n").append(question).append("\n\n");
        sb.append("## Answer\n").append(answer).append("\n");
        if (entities != null && !entities.isEmpty()) {
            sb.append("\n**Entities:** ").append(String.join(", ", entities)).append('\n');
        }
        sb.append("\n---\n_Distilled (").append(layer).append(" v").append(version);
        if (!isBlank(sessionId)) sb.append(", session=").append(sessionId);
        sb.append(")_\n");
        return sb.toString();
    }

    private static String sanitizeDistilledLayer(String raw) {
        return parseDistilledLayer(raw).name();
    }

    private static KnowledgeLayer parseDistilledLayer(String raw) {
        if (!isBlank(raw) && KnowledgeLayer.VERIFIED_QA.name().equalsIgnoreCase(raw.trim())) {
            return KnowledgeLayer.VERIFIED_QA;
        }
        return KnowledgeLayer.EXPERIENCE;
    }

    private static String extractChatText(ChatCompletionResponse resp) {
        if (resp == null || resp.getChoices() == null || resp.getChoices().isEmpty()) return null;
        Choice c = resp.getChoices().get(0);
        if (c == null || c.getMessage() == null || c.getMessage().getContent() == null) return null;
        return c.getMessage().getContent().getText();
    }

    private static String firstText(JsonNode node, String... keys) {
        for (String k : keys) {
            JsonNode c = node.get(k);
            if (c != null && c.isTextual() && !isBlank(c.asText())) return c.asText().trim();
        }
        return null;
    }

    private static List<String> readStringArray(JsonNode node, String... keys) {
        for (String k : keys) {
            JsonNode arr = node.get(k);
            if (arr != null && arr.isArray()) {
                List<String> out = new ArrayList<String>();
                for (JsonNode item : arr) {
                    if (item != null && item.isTextual() && !isBlank(item.asText())) out.add(item.asText().trim());
                }
                return out;
            }
        }
        return Collections.emptyList();
    }

    private static String firstNonBlank(String a, String b) {
        if (!isBlank(a)) return a.trim();
        if (!isBlank(b)) return b.trim();
        return null;
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    private static final class QaExchange {
        final String question;
        final String answer;

        QaExchange(String question, String answer) {
            this.question = question;
            this.answer = answer;
        }
    }

    private static final class DistilledDraft {
        final String title;
        final KnowledgeCandidate candidate;

        DistilledDraft(String title, KnowledgeCandidate candidate) {
            this.title = title;
            this.candidate = candidate;
        }
    }
}
