package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.eval.EvalCase;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Dedicated REST and SSE route layer for Knowledge Base V2 endpoints:
 * <ul>
 *   <li>{@code GET|PUT /knowledge/datasets/{id}/eval-dataset}</li>
 *   <li>{@code POST /knowledge/datasets/{id}/eval-dataset/generate}</li>
 *   <li>{@code GET /knowledge/datasets/{id}/auto-tune/last}</li>
 *   <li>{@code POST /knowledge/datasets/{id}/auto-tune/estimate}</li>
 *   <li>{@code POST /knowledge/datasets/{id}/auto-tune} (SSE progress stream + disconnect cancel)</li>
 *   <li>{@code POST /knowledge/datasets/{id}/auto-tune/{runId}/cancel}</li>
 *   <li>{@code POST /knowledge/datasets/{id}/auto-tune/apply}</li>
 *   <li>{@code POST /knowledge/distill/preview}</li>
 *   <li>{@code POST /knowledge/distill/commit}</li>
 *   <li>{@code POST /knowledge/mcp} (Read-only Streamable HTTP JSON-RPC 2.0 MCP server)</li>
 *   <li>{@code GET /knowledge/mcp/config} (Loopback MCP client config templates)</li>
 * </ul>
 * All endpoints inherit Daemon Token 401 enforcement from {@code Ai4jHttpDaemonServer}.
 */
public final class KnowledgeV2HttpRoutes {

    private KnowledgeV2HttpRoutes() {
    }

    public static boolean handle(String method,
                                 String path,
                                 Map<String, String> query,
                                 Map<String, String> headers,
                                 ObjectNode body,
                                 KnowledgeBaseService knowledgeService,
                                 KnowledgeHttpRoutes.HttpResponder responder) throws Exception {
        return handle(method, path, query, headers, body, knowledgeService, null, responder);
    }

    public static boolean handle(String method,
                                 String path,
                                 Map<String, String> query,
                                 Map<String, String> headers,
                                 ObjectNode body,
                                 KnowledgeBaseService knowledgeService,
                                 KnowledgeSessionBinder sessionBinder,
                                 KnowledgeHttpRoutes.HttpResponder responder) throws Exception {
        if (path == null) {
            return false;
        }
        String m = method == null ? "GET" : method.toUpperCase(Locale.ROOT);

        // /knowledge/mcp (Streamable HTTP JSON-RPC 2.0 read-only MCP endpoint)
        if ("POST".equals(m) && "/knowledge/mcp".equals(path)) {
            KnowledgeMcpHandler.handleJsonRpc(body, query, headers, knowledgeService, sessionBinder, responder);
            return true;
        }

        // /knowledge/mcp/config (Claude Code / Codex / Cursor HTTP + Stdio templates)
        if ("GET".equals(m) && "/knowledge/mcp/config".equals(path)) {
            responder.writeJson(200, "OK",
                    KnowledgeMcpHandler.buildClientConfigPayload(query, headers, knowledgeService, sessionBinder));
            return true;
        }

        // /knowledge/distill/preview
        if ("POST".equals(m) && "/knowledge/distill/preview".equals(path)) {
            try {
                KnowledgeDistillModels.DistillPreviewRequest req = parseDistillPreviewRequest(body);
                knowledgeService.getVersionService().enforceAllowed("distill_preview", req.datasetId, null);
                responder.writeJson(200, "OK", knowledgeService.getDistillService().preview(req));
            } catch (KnowledgeDocumentVersionService.KnowledgeAccessDeniedException denied) {
                responder.writeJson(403, "Forbidden", KnowledgeDocumentVersionService.buildForbiddenPayload(denied));
            }
            return true;
        }

        // /knowledge/distill/commit
        if ("POST".equals(m) && "/knowledge/distill/commit".equals(path)) {
            try {
                KnowledgeDistillModels.DistillCommitRequest req = parseDistillCommitRequest(body);
                knowledgeService.getVersionService().enforceAllowed("distill_commit", req.datasetId, null);
                responder.writeJson(200, "OK", knowledgeService.getDistillService().commit(req));
            } catch (KnowledgeDistillGovernanceSupport.ConfirmationRequiredException ex) {
                Map<String, Object> err = new LinkedHashMap<String, Object>();
                err.put("code", KnowledgeDistillGovernanceSupport.CODE_CONFIRMATION_REQUIRED);
                err.put("error", ex.getMessage());
                responder.writeJson(400, "Bad Request", err);
            } catch (KnowledgeDocumentVersionService.KnowledgeAccessDeniedException denied) {
                responder.writeJson(403, "Forbidden", KnowledgeDocumentVersionService.buildForbiddenPayload(denied));
            }
            return true;
        }

        if (!path.startsWith("/knowledge/datasets/")) {
            return false;
        }
        String suffix = path.substring("/knowledge/datasets/".length());
        String[] parts = suffix.split("/");
        if (parts.length < 2 || isBlank(parts[0])) {
            return false;
        }
        final String datasetId = urlDecode(parts[0]);

        // /knowledge/datasets/{id}/eval-dataset
        if (parts.length == 2 && "eval-dataset".equals(parts[1])) {
            if ("GET".equals(m)) {
                responder.writeJson(200, "OK", knowledgeService.getEvalDatasetStore().getEvalDataset(datasetId));
                return true;
            }
            if ("PUT".equals(m)) {
                KnowledgeEvalDatasetStore.EvalDatasetSaveRequest req = parseEvalDatasetSaveRequest(body);
                responder.writeJson(200, "OK", knowledgeService.getEvalDatasetStore().saveEvalDataset(datasetId, req));
                return true;
            }
        }

        // /knowledge/datasets/{id}/eval-dataset/generate
        if (parts.length == 3 && "eval-dataset".equals(parts[1]) && "generate".equals(parts[2]) && "POST".equals(m)) {
            Integer maxCases = body != null && body.has("maxCases") && body.get("maxCases").isNumber()
                    ? Integer.valueOf(body.get("maxCases").asInt()) : null;
            boolean overwrite = body != null && body.has("overwrite") && body.get("overwrite").asBoolean(false);
            responder.writeJson(200, "OK",
                    knowledgeService.getEvalDatasetStore().generateEvalDataset(datasetId, maxCases, overwrite));
            return true;
        }

        // /knowledge/datasets/{id}/auto-tune/last
        if (parts.length == 3 && "auto-tune".equals(parts[1]) && "last".equals(parts[2]) && "GET".equals(m)) {
            KnowledgeAutoTuneModels.AutoTuneReport last = knowledgeService.getAutoTuneService().getLastReport(datasetId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("datasetId", datasetId);
            out.put("hasReport", Boolean.valueOf(last != null));
            out.put("report", last);
            responder.writeJson(200, "OK", out);
            return true;
        }

        // /knowledge/datasets/{id}/auto-tune/estimate
        if (parts.length == 3 && "auto-tune".equals(parts[1]) && "estimate".equals(parts[2]) && "POST".equals(m)) {
            KnowledgeAutoTuneModels.AutoTuneRequest req = parseAutoTuneRequest(body);
            responder.writeJson(200, "OK", knowledgeService.getAutoTuneService().estimate(datasetId, req));
            return true;
        }

        // /knowledge/datasets/{id}/auto-tune/apply
        if (parts.length == 3 && "auto-tune".equals(parts[1]) && "apply".equals(parts[2]) && "POST".equals(m)) {
            KnowledgeAutoTuneModels.ApplyTuneRequest req = parseApplyTuneRequest(body);
            responder.writeJson(200, "OK", knowledgeService.getAutoTuneService().apply(datasetId, req));
            return true;
        }

        // /knowledge/datasets/{id}/auto-tune/{runId}/cancel
        if (parts.length == 4 && "auto-tune".equals(parts[1]) && "cancel".equals(parts[3]) && "POST".equals(m)) {
            String runId = urlDecode(parts[2]);
            boolean cancelled = knowledgeService.getAutoTuneService().cancel(datasetId, runId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("datasetId", datasetId);
            out.put("runId", runId);
            out.put("cancelled", Boolean.valueOf(cancelled));
            responder.writeJson(200, "OK", out);
            return true;
        }

        // /knowledge/datasets/{id}/auto-tune (SSE by default; ?stream=false returns JSON)
        if (parts.length == 2 && "auto-tune".equals(parts[1]) && "POST".equals(m)) {
            final KnowledgeAutoTuneModels.AutoTuneRequest req = parseAutoTuneRequest(body);
            // Pre-validate before opening SSE headers so REMOTE / empty-eval errors return HTTP 400 JSON cleanly
            knowledgeService.getAutoTuneService().validateBeforeRun(datasetId, req);

            boolean stream = shouldStreamAutoTune(query, headers);
            final AtomicBoolean disconnected = new AtomicBoolean(false);
            if (!stream) {
                KnowledgeAutoTuneModels.AutoTuneReport report = knowledgeService.getAutoTuneService()
                        .run(datasetId, req, null, disconnected);
                responder.writeJson(200, "OK", report);
                return true;
            }
            streamAutoTune(datasetId, req, knowledgeService.getAutoTuneService(), responder, disconnected);
            return true;
        }

        return false;
    }

    private static void streamAutoTune(String datasetId,
                                       KnowledgeAutoTuneModels.AutoTuneRequest req,
                                       KnowledgeAutoTuneService autoTuneService,
                                       KnowledgeHttpRoutes.HttpResponder responder,
                                       final AtomicBoolean disconnected) throws IOException {
        final OutputStream out = responder.beginSseStream();
        try {
            KnowledgeAutoTuneModels.AutoTuneReport report = autoTuneService.run(
                    datasetId,
                    req,
                    new Consumer<KnowledgeAutoTuneModels.AutoTuneProgressEvent>() {
                        @Override
                        public void accept(KnowledgeAutoTuneModels.AutoTuneProgressEvent ev) {
                            writeSseFrameQuietly(out, "progress", ev, disconnected);
                        }
                    },
                    disconnected);
            Map<String, Object> donePayload = new LinkedHashMap<String, Object>();
            donePayload.put("stage", "completed");
            donePayload.put("percent", Integer.valueOf(100));
            donePayload.put("result", report);
            writeSseFrameQuietly(out, "done", donePayload, disconnected);
        } catch (KnowledgeAutoTuneService.AutoTuneCancelledException cancelledEx) {
            Map<String, Object> cancelPayload = new LinkedHashMap<String, Object>();
            cancelPayload.put("stage", "cancelled");
            cancelPayload.put("cancelled", Boolean.TRUE);
            cancelPayload.put("message", cancelledEx.getMessage());
            writeSseFrameQuietly(out, "cancelled", cancelPayload, disconnected);
        } catch (Exception ex) {
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("stage", "failed");
            err.put("error", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            writeSseFrameQuietly(out, "error", err, disconnected);
        }
    }

    private static void writeSseFrameQuietly(OutputStream out, String eventName, Object data, AtomicBoolean disconnected) {
        String frame = "event: " + eventName + "\ndata: " + CliJson.toJson(data) + "\n\n";
        synchronized (out) {
            try {
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) {
                if (disconnected != null) {
                    disconnected.set(true);
                }
            }
        }
    }

    private static boolean shouldStreamAutoTune(Map<String, String> query, Map<String, String> headers) {
        if (query != null) {
            String streamParam = query.get("stream");
            if ("false".equalsIgnoreCase(streamParam) || "0".equals(streamParam)) {
                return false;
            }
            if ("true".equalsIgnoreCase(streamParam) || "1".equals(streamParam)) {
                return true;
            }
        }
        String accept = headers == null ? null : headers.get("accept");
        if (accept != null && accept.toLowerCase(Locale.ROOT).contains("application/json")
                && !accept.toLowerCase(Locale.ROOT).contains("text/event-stream")) {
            return false;
        }
        return true;
    }

    private static KnowledgeEvalDatasetStore.EvalDatasetSaveRequest parseEvalDatasetSaveRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("Eval dataset JSON body is required");
        }
        KnowledgeEvalDatasetStore.EvalDatasetSaveRequest req = new KnowledgeEvalDatasetStore.EvalDatasetSaveRequest();
        req.name = CliJson.getString(body, "name");
        req.version = CliJson.getString(body, "version");
        req.description = CliJson.getString(body, "description");
        JsonNode casesNode = body.get("cases");
        if (casesNode != null && casesNode.isArray()) {
            List<EvalCase> cases = new ArrayList<EvalCase>();
            ArrayNode arr = (ArrayNode) casesNode;
            for (int i = 0; i < arr.size(); i++) {
                JsonNode item = arr.get(i);
                if (item != null && item.isObject()) {
                    cases.add(JsonCodec.treeToValue(item, EvalCase.class));
                }
            }
            req.cases = cases;
        }
        return req;
    }

    private static KnowledgeAutoTuneModels.AutoTuneRequest parseAutoTuneRequest(ObjectNode body) {
        KnowledgeAutoTuneModels.AutoTuneRequest req = new KnowledgeAutoTuneModels.AutoTuneRequest();
        if (body == null) {
            return req;
        }
        String modeStr = CliJson.getString(body, "mode");
        if (!isBlank(modeStr)) {
            req.mode = KnowledgeAutoTuneModels.TuneMode.fromValue(modeStr);
        }
        if (body.has("useLlmJudge") && !body.get("useLlmJudge").isNull()) {
            req.useLlmJudge = body.get("useLlmJudge").asBoolean(false);
        }
        if (body.has("autoGenerateEvalIfEmpty") && !body.get("autoGenerateEvalIfEmpty").isNull()) {
            req.autoGenerateEvalIfEmpty = body.get("autoGenerateEvalIfEmpty").asBoolean(false);
        }
        if (body.has("maxVariants") && body.get("maxVariants").isNumber()) {
            req.maxVariants = Integer.valueOf(body.get("maxVariants").asInt());
        }
        req.locale = CliJson.getString(body, "locale");
        return req;
    }

    private static KnowledgeAutoTuneModels.ApplyTuneRequest parseApplyTuneRequest(ObjectNode body) {
        KnowledgeAutoTuneModels.ApplyTuneRequest req = new KnowledgeAutoTuneModels.ApplyTuneRequest();
        if (body == null) {
            return req;
        }
        JsonNode profileNode = body.get("profile");
        if (profileNode != null && profileNode.isObject()) {
            req.profile = JsonCodec.treeToValue(profileNode, RagPipelineProfile.class);
        }
        req.variantName = CliJson.getString(body, "variantName");
        return req;
    }

    private static KnowledgeDistillModels.DistillPreviewRequest parseDistillPreviewRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("Distill preview request body is required");
        }
        KnowledgeDistillModels.DistillPreviewRequest req = new KnowledgeDistillModels.DistillPreviewRequest();
        req.sessionId = CliJson.getString(body, "sessionId");
        req.datasetId = CliJson.getString(body, "datasetId");
        if (body.has("lastNTurns") && body.get("lastNTurns").isNumber()) {
            req.lastNTurns = Integer.valueOf(body.get("lastNTurns").asInt());
        }
        if (body.has("maxCandidates") && body.get("maxCandidates").isNumber()) {
            req.maxCandidates = Integer.valueOf(body.get("maxCandidates").asInt());
        }
        JsonNode turnsNode = body.get("turns");
        if (turnsNode != null && turnsNode.isArray()) {
            List<KnowledgeDistillModels.ConversationTurn> turns = new ArrayList<KnowledgeDistillModels.ConversationTurn>();
            for (JsonNode item : turnsNode) {
                if (item != null && item.isObject()) {
                    turns.add(JsonCodec.treeToValue(item, KnowledgeDistillModels.ConversationTurn.class));
                }
            }
            req.turns = turns;
        }
        return req;
    }

    private static KnowledgeDistillModels.DistillCommitRequest parseDistillCommitRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("Distill commit request body is required");
        }
        KnowledgeDistillModels.DistillCommitRequest req = new KnowledgeDistillModels.DistillCommitRequest();
        req.datasetId = CliJson.getString(body, "datasetId");
        req.sourceSessionId = CliJson.getString(body, "sourceSessionId");
        req.approvedBy = CliJson.getString(body, "approvedBy");
        req.targetScope = CliJson.getString(body, "targetScope");
        req.sourceScope = CliJson.getString(body, "sourceScope");
        if (body.has("confirmed") && !body.get("confirmed").isNull()) {
            req.confirmed = Boolean.valueOf(body.get("confirmed").asBoolean(false));
        }
        if (body.has("mergeToWiki") && !body.get("mergeToWiki").isNull()) {
            req.mergeToWiki = body.get("mergeToWiki").asBoolean(false);
        }
        JsonNode candNode = body.get("candidates");
        if (candNode != null && candNode.isArray()) {
            List<KnowledgeDistillModels.DistillCandidateView> candidates =
                    new ArrayList<KnowledgeDistillModels.DistillCandidateView>();
            for (JsonNode item : candNode) {
                if (item != null && item.isObject()) {
                    candidates.add(JsonCodec.treeToValue(item, KnowledgeDistillModels.DistillCandidateView.class));
                }
            }
            req.candidates = candidates;
        }
        return req;
    }

    private static String urlDecode(String raw) {
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception ignored) {
            return raw;
        }
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}
