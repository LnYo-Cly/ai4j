package io.github.lnyocly.ai4j.web.rag;

import io.github.lnyocly.ai4j.rag.CitationResolver;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionProgressEvent;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionProgressListener;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Adapter translating Enterprise RAG runtime results, citations, PDF bounding boxes,
 * media references, entity disambiguation signals, tool side-channel updates,
 * ingestion progress, and evaluation benchmark progress into 100% standard AG-UI
 * Server-Sent Events emitted into any {@link AiSseSink}.
 */
public class RagAguiAdapter {

    private static final Logger log = LoggerFactory.getLogger(RagAguiAdapter.class);

    public static final String CUSTOM_RAG_STAGE = "rag.stage";
    public static final String CUSTOM_RAG_CITATIONS = "rag.citations";
    public static final String CUSTOM_RAG_DISAMBIGUATION = "rag.disambiguation";
    public static final String CUSTOM_RAG_INGESTION_PROGRESS = "rag.ingestion.progress";
    public static final String CUSTOM_RAG_EVAL_PROGRESS = "rag.eval.progress";

    public static final String STATE_PATH_USED_CITATION_IDS = "/rag/usedCitationIds";
    public static final String STATE_PATH_CITATIONS = "/rag/citations";
    public static final String STATE_PATH_MEDIA_REFS = "/rag/mediaRefs";
    public static final String STATE_PATH_CONFIDENCE_STATUS = "/rag/confidenceStatus";
    public static final String STATE_PATH_CANDIDATE_ENTITIES = "/rag/candidateEntities";
    public static final String STATE_PATH_INGESTION = "/rag/ingestion";
    public static final String STATE_PATH_EVAL = "/rag/eval";

    private final AguiSseCodec codec;

    public RagAguiAdapter() {
        this(new AguiSseCodec());
    }

    public RagAguiAdapter(AguiSseCodec codec) {
        this.codec = codec != null ? codec : new AguiSseCodec();
    }

    public AguiSseCodec getCodec() {
        return codec;
    }

    /**
     * Emits {@code RUN_STARTED} with an optional query input payload.
     */
    public void emitRunStarted(AiSseSink sink, String threadId, String runId) throws IOException {
        emitRunStarted(sink, threadId, runId, null);
    }

    /**
     * Emits {@code RUN_STARTED} with {@code input: { "query": query }} when query is non-blank.
     */
    public void emitRunStarted(AiSseSink sink, String threadId, String runId, String query) throws IOException {
        requireSink(sink);
        Object input = isBlank(query) ? null : Collections.<String, Object>singletonMap("query", query);
        sink.send(codec.runStarted(threadId, runId, input));
    }

    /**
     * Emits {@code STEP_STARTED} for a RAG pipeline stage (for example {@code plan}, {@code retrieve}, {@code rerank}, {@code assemble}).
     */
    public void emitRagStageStarted(AiSseSink sink, String stageName) throws IOException {
        requireSink(sink);
        sink.send(codec.stepStarted(stageName));
    }

    /**
     * Emits {@code STEP_FINISHED} for a RAG pipeline stage without extra telemetry.
     */
    public void emitRagStageFinished(AiSseSink sink, String stageName) throws IOException {
        requireSink(sink);
        sink.send(codec.stepFinished(stageName));
    }

    /**
     * Emits optional {@code CUSTOM("rag.stage", ...)} stage metrics (when {@code elapsedMs >= 0} or {@code hitCount != null})
     * followed by {@code STEP_FINISHED}.
     */
    public void emitRagStageFinished(AiSseSink sink,
                                     String stageName,
                                     long elapsedMs,
                                     Integer hitCount) throws IOException {
        requireSink(sink);
        if (elapsedMs >= 0L || hitCount != null) {
            Map<String, Object> stagePayload = new LinkedHashMap<String, Object>();
            stagePayload.put("stage", stageName);
            stagePayload.put("status", "finished");
            if (elapsedMs >= 0L) {
                stagePayload.put("elapsedMs", Long.valueOf(elapsedMs));
            }
            if (hitCount != null) {
                stagePayload.put("hitCount", hitCount);
            }
            sink.send(codec.custom(CUSTOM_RAG_STAGE, stagePayload));
        }
        sink.send(codec.stepFinished(stageName));
    }

    /**
     * Emits an initial empty RAG {@code STATE_SNAPSHOT} so subsequent RFC 6902 {@code replace}
     * patches on {@code /rag/citations}, {@code /rag/mediaRefs}, {@code /rag/usedCitationIds},
     * {@code /rag/confidenceStatus}, and {@code /rag/candidateEntities} are always valid.
     */
    public void emitEmptyRagStateSnapshot(AiSseSink sink) throws IOException {
        requireSink(sink);
        Map<String, Object> ragState = new LinkedHashMap<String, Object>();
        ragState.put("citations", Collections.emptyList());
        ragState.put("mediaRefs", Collections.emptyList());
        ragState.put("usedCitationIds", Collections.emptyList());
        ragState.put("confidenceStatus", RagConfidenceStatus.SUFFICIENT.name());
        ragState.put("candidateEntities", Collections.emptyList());

        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("rag", ragState);
        sink.send(codec.stateSnapshot(snapshot));
    }

    /**
     * Hydrates frontend RAG state before answer tokens begin streaming:
     * <ol>
     *   <li>{@code STATE_SNAPSHOT} with {@code { rag: { query, confidenceStatus, candidateEntities, citations, mediaRefs, usedCitationIds, traceSummary } }}</li>
     *   <li>{@code CUSTOM("rag.citations", ...)} for direct citation/media subscription</li>
     *   <li>{@code CUSTOM("rag.disambiguation", { candidateEntities, ... })} when {@link RagConfidenceStatus#AMBIGUOUS_ENTITIES}</li>
     * </ol>
     */
    public void emitRagResultBeforeAnswer(AiSseSink sink, RagResult result) throws IOException {
        requireSink(sink);
        if (result == null) {
            throw new IllegalArgumentException("result must not be null");
        }

        RagConfidenceStatus confidenceStatus = result.getConfidenceStatus() != null
                ? result.getConfidenceStatus()
                : RagConfidenceStatus.SUFFICIENT;
        List<String> candidateEntities = copyStringList(result.getCandidateEntities());
        List<RagCitation> citations = resolveCitations(result);
        List<RagMediaRef> mediaRefs = resolveMediaRefs(result, citations);
        List<Map<String, Object>> citationMaps = toCitationMaps(citations);
        List<Map<String, Object>> mediaRefMaps = toMediaRefMaps(mediaRefs);
        List<String> usedCitationIds = copyStringList(result.getUsedCitationIds());
        Map<String, Object> traceSummary = buildTraceSummary(result, citations);

        Map<String, Object> ragState = new LinkedHashMap<String, Object>();
        ragState.put("query", result.getQuery());
        ragState.put("confidenceStatus", confidenceStatus.name());
        ragState.put("candidateEntities", candidateEntities);
        ragState.put("citations", citationMaps);
        ragState.put("mediaRefs", mediaRefMaps);
        ragState.put("usedCitationIds", usedCitationIds);
        ragState.put("traceSummary", traceSummary);

        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("rag", ragState);
        sink.send(codec.stateSnapshot(snapshot));

        Map<String, Object> citationsPayload = new LinkedHashMap<String, Object>();
        citationsPayload.put("query", result.getQuery());
        citationsPayload.put("confidenceStatus", confidenceStatus.name());
        citationsPayload.put("citations", citationMaps);
        citationsPayload.put("mediaRefs", mediaRefMaps);
        sink.send(codec.custom(CUSTOM_RAG_CITATIONS, citationsPayload));

        if (confidenceStatus == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
            Map<String, Object> disambiguationPayload = new LinkedHashMap<String, Object>();
            if (result.getQuery() != null) {
                disambiguationPayload.put("query", result.getQuery());
            }
            disambiguationPayload.put("confidenceStatus", confidenceStatus.name());
            disambiguationPayload.put("candidateEntities", candidateEntities);
            sink.send(codec.custom(CUSTOM_RAG_DISAMBIGUATION, disambiguationPayload));
        }
    }

    /**
     * Starts streaming an assistant answer message via {@code TEXT_MESSAGE_START}.
     */
    public void emitAnswerStart(AiSseSink sink, String messageId) throws IOException {
        requireSink(sink);
        sink.send(codec.textMessageStart(messageId));
    }

    /**
     * Streams an incremental assistant text chunk via {@code TEXT_MESSAGE_CONTENT}.
     */
    public void emitAnswerDelta(AiSseSink sink, String messageId, String delta) throws IOException {
        requireSink(sink);
        sink.send(codec.textMessageContent(messageId, delta));
    }

    /**
     * Finishes streaming an assistant answer message without a {@link RagResult} citation catalog.
     */
    public void emitAnswerEnd(AiSseSink sink, String messageId, String fullAnswer) throws IOException {
        emitAnswerEnd(sink, messageId, fullAnswer, null);
    }

    /**
     * Completes the assistant text message via {@code TEXT_MESSAGE_END}, then resolves cited markers
     * via {@link CitationResolver#extractUsedCitationIds(String)} and emits {@code STATE_DELTA}
     * replacing {@code /rag/usedCitationIds}.
     */
    public void emitAnswerEnd(AiSseSink sink,
                              String messageId,
                              String fullAnswer,
                              RagResult ragResult) throws IOException {
        requireSink(sink);
        sink.send(codec.textMessageEnd(messageId));
        emitUsedCitationIdsDelta(sink, fullAnswer, ragResult);
    }

    /**
     * Resolves cited markers via {@link CitationResolver#extractUsedCitationIds(String)} against
     * {@code ragResult} and emits {@code STATE_DELTA} replacing {@code /rag/usedCitationIds}.
     */
    public void emitUsedCitationIdsDelta(AiSseSink sink,
                                         String fullAnswer,
                                         RagResult ragResult) throws IOException {
        requireSink(sink);
        List<String> usedIds = resolveUsedCitationIds(fullAnswer, ragResult);
        sink.send(codec.stateDelta(Collections.singletonList(
                AguiSseCodec.patchReplace(STATE_PATH_USED_CITATION_IDS, usedIds)
        )));
    }

    /**
     * Emits side-channel RAG {@code STATE_DELTA} patches ({@code /rag/citations},
     * {@code /rag/mediaRefs}, {@code /rag/confidenceStatus}, and {@code /rag/candidateEntities})
     * plus {@code CUSTOM("rag.disambiguation", ...)} when {@link RagConfidenceStatus#AMBIGUOUS_ENTITIES}.
     */
    public void emitRagStateDelta(AiSseSink sink, RagResult sideChannelResult) throws IOException {
        emitRagStateDelta(sink, sideChannelResult, false);
    }

    /**
     * Emits side-channel RAG {@code STATE_DELTA} patches and optional disambiguation custom event.
     *
     * @param alwaysReplaceCandidateEntities when {@code true}, always includes a {@code replace}
     *                                       patch for {@code /rag/candidateEntities} even if empty
     */
    public void emitRagStateDelta(AiSseSink sink,
                                  RagResult sideChannelResult,
                                  boolean alwaysReplaceCandidateEntities) throws IOException {
        requireSink(sink);
        if (sideChannelResult == null) {
            return;
        }
        List<RagCitation> citations = resolveCitations(sideChannelResult);
        List<RagMediaRef> mediaRefs = resolveMediaRefs(sideChannelResult, citations);
        List<Map<String, Object>> ops = new ArrayList<Map<String, Object>>();
        ops.add(AguiSseCodec.patchReplace(STATE_PATH_CITATIONS, toCitationMaps(citations)));
        ops.add(AguiSseCodec.patchReplace(STATE_PATH_MEDIA_REFS, toMediaRefMaps(mediaRefs)));
        if (sideChannelResult.getConfidenceStatus() != null) {
            ops.add(AguiSseCodec.patchReplace(
                    STATE_PATH_CONFIDENCE_STATUS,
                    sideChannelResult.getConfidenceStatus().name()
            ));
        }
        List<String> candidateEntities = copyStringList(sideChannelResult.getCandidateEntities());
        if (alwaysReplaceCandidateEntities || !candidateEntities.isEmpty()) {
            ops.add(AguiSseCodec.patchReplace(STATE_PATH_CANDIDATE_ENTITIES, candidateEntities));
        }
        sink.send(codec.stateDelta(ops));

        if (sideChannelResult.getConfidenceStatus() == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
            Map<String, Object> disambiguationPayload = new LinkedHashMap<String, Object>();
            if (sideChannelResult.getQuery() != null) {
                disambiguationPayload.put("query", sideChannelResult.getQuery());
            }
            disambiguationPayload.put("confidenceStatus", RagConfidenceStatus.AMBIGUOUS_ENTITIES.name());
            disambiguationPayload.put("candidateEntities", candidateEntities);
            sink.send(codec.custom(CUSTOM_RAG_DISAMBIGUATION, disambiguationPayload));
        }
    }

    /**
     * Emits an agentic RAG search tool call ({@code TOOL_CALL_START} / {@code TOOL_CALL_ARGS} /
     * {@code TOOL_CALL_END} / {@code TOOL_CALL_RESULT} with concise LLM text) plus a
     * {@code STATE_DELTA} side-channel patch updating {@code /rag/citations} and {@code /rag/mediaRefs}
     * (and disambiguation status when applicable).
     */
    public void emitToolSearch(AiSseSink sink,
                               String toolCallId,
                               String toolName,
                               String argsJson,
                               String llmText,
                               RagResult sideChannelResult) throws IOException {
        emitToolSearch(sink, null, toolCallId, toolName, argsJson, llmText, sideChannelResult);
    }

    /**
     * Overload of {@link #emitToolSearch(AiSseSink, String, String, String, String, RagResult)}
     * associating the tool call with an optional {@code parentMessageId}.
     */
    public void emitToolSearch(AiSseSink sink,
                               String parentMessageId,
                               String toolCallId,
                               String toolName,
                               String argsJson,
                               String llmText,
                               RagResult sideChannelResult) throws IOException {
        requireSink(sink);
        sink.send(codec.toolCallStart(toolCallId, toolName, parentMessageId));
        sink.send(codec.toolCallArgs(toolCallId, argsJson != null ? argsJson : "{}"));
        sink.send(codec.toolCallEnd(toolCallId));

        String resolvedResultText = llmText;
        if (resolvedResultText == null) {
            resolvedResultText = sideChannelResult != null && sideChannelResult.getContext() != null
                    ? sideChannelResult.getContext()
                    : "";
        }
        sink.send(codec.toolCallResult(toolCallId, resolvedResultText));

        if (sideChannelResult != null) {
            emitRagStateDelta(sink, sideChannelResult, false);
        }
    }

    /**
     * Maps a multi-stage {@link IngestionProgressEvent} into standard AG-UI events
     * ({@code STEP_STARTED}/{@code STEP_FINISHED}/{@code RUN_ERROR}, {@code STATE_DELTA} on
     * {@code /rag/ingestion}, and {@code CUSTOM("rag.ingestion.progress", ...)}).
     */
    public void emitIngestionProgress(AiSseSink sink,
                                      String threadId,
                                      String runId,
                                      IngestionProgressEvent event) throws IOException {
        requireSink(sink);
        if (event == null) {
            throw new IllegalArgumentException("event must not be null");
        }

        IngestionProgressEvent.Stage stage = event.getStage();
        String stageName = stage != null
                ? "ingestion." + stage.name().toLowerCase(Locale.ROOT)
                : "ingestion.unknown";

        Map<String, Object> progress = new LinkedHashMap<String, Object>();
        if (!isBlank(threadId)) {
            progress.put("threadId", threadId);
        }
        if (!isBlank(runId)) {
            progress.put("runId", runId);
        }
        progress.put("stage", stage != null ? stage.name() : "UNKNOWN");
        if (event.getDocumentId() != null) {
            progress.put("documentId", event.getDocumentId());
        }
        progress.put("current", Integer.valueOf(event.getCurrent()));
        progress.put("total", Integer.valueOf(event.getTotal()));
        progress.put("progressRatio", Double.valueOf(event.getProgressRatio()));
        if (event.getMessage() != null) {
            progress.put("message", event.getMessage());
        }

        if (stage == IngestionProgressEvent.Stage.FAILED) {
            sink.send(codec.stateDelta(Collections.singletonList(
                    AguiSseCodec.patchAdd(STATE_PATH_INGESTION, progress)
            )));
            sink.send(codec.custom(CUSTOM_RAG_INGESTION_PROGRESS, progress));
            sink.send(codec.runError(event.getMessage(), "INGESTION_FAILED"));
            return;
        }

        if (stage == IngestionProgressEvent.Stage.COMPLETED) {
            sink.send(codec.stateDelta(Collections.singletonList(
                    AguiSseCodec.patchAdd(STATE_PATH_INGESTION, progress)
            )));
            sink.send(codec.custom(CUSTOM_RAG_INGESTION_PROGRESS, progress));
            sink.send(codec.stepFinished(stageName));
            return;
        }

        boolean stageCompleted = event.getTotal() > 0 && event.getCurrent() >= event.getTotal();
        if (!stageCompleted) {
            sink.send(codec.stepStarted(stageName));
        }
        sink.send(codec.stateDelta(Collections.singletonList(
                AguiSseCodec.patchAdd(STATE_PATH_INGESTION, progress)
        )));
        sink.send(codec.custom(CUSTOM_RAG_INGESTION_PROGRESS, progress));
        if (stageCompleted) {
            sink.send(codec.stepFinished(stageName));
        }
    }

    /**
     * Creates an {@link IngestionProgressListener} forwarding every progress event directly to
     * {@link #emitIngestionProgress(AiSseSink, String, String, IngestionProgressEvent)}.
     */
    public IngestionProgressListener toIngestionProgressListener(final AiSseSink sink,
                                                                 final String threadId,
                                                                 final String runId) {
        requireSink(sink);
        return new IngestionProgressListener() {
            @Override
            public void onProgress(IngestionProgressEvent event) {
                if (event == null || sink.isClosed()) {
                    return;
                }
                try {
                    emitIngestionProgress(sink, threadId, runId, event);
                } catch (IOException ex) {
                    log.debug("Failed to emit ingestion progress event to AG-UI SSE sink", ex);
                    sink.completeWithError(ex);
                }
            }
        };
    }

    /**
     * Emits AG-UI {@code STATE_DELTA} ({@code /rag/eval}) and {@code CUSTOM("rag.eval.progress", ...)}
     * for enterprise RAG evaluation benchmark workbenches.
     */
    public void emitBenchmarkProgress(AiSseSink sink,
                                      String threadId,
                                      String runId,
                                      int completed,
                                      int total,
                                      Map<String, Object> summary) throws IOException {
        requireSink(sink);
        int safeCompleted = Math.max(0, completed);
        int safeTotal = Math.max(0, total);
        double progressRatio;
        if (safeTotal <= 0) {
            progressRatio = safeCompleted > 0 ? 1.0d : 0.0d;
        } else {
            progressRatio = Math.max(0.0d, Math.min(1.0d, (double) safeCompleted / (double) safeTotal));
        }

        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        if (!isBlank(threadId)) {
            payload.put("threadId", threadId);
        }
        if (!isBlank(runId)) {
            payload.put("runId", runId);
        }
        payload.put("completed", Integer.valueOf(safeCompleted));
        payload.put("total", Integer.valueOf(safeTotal));
        payload.put("progressRatio", Double.valueOf(progressRatio));
        if (summary != null && !summary.isEmpty()) {
            payload.put("summary", new LinkedHashMap<String, Object>(summary));
        }

        sink.send(codec.stateDelta(Collections.singletonList(
                AguiSseCodec.patchAdd(STATE_PATH_EVAL, payload)
        )));
        sink.send(codec.custom(CUSTOM_RAG_EVAL_PROGRESS, payload));
    }

    /**
     * Emits {@code RUN_FINISHED} without a final result payload.
     */
    public void emitRunFinished(AiSseSink sink, String threadId, String runId) throws IOException {
        emitRunFinished(sink, threadId, runId, null);
    }

    /**
     * Emits {@code RUN_FINISHED} with an optional final result payload.
     */
    public void emitRunFinished(AiSseSink sink, String threadId, String runId, Object result) throws IOException {
        requireSink(sink);
        sink.send(codec.runFinished(threadId, runId, result));
    }

    /**
     * Emits {@code RUN_ERROR} without an error code.
     */
    public void emitRunError(AiSseSink sink, String message) throws IOException {
        emitRunError(sink, message, null);
    }

    /**
     * Emits {@code RUN_ERROR} with a human-readable message and optional error code.
     */
    public void emitRunError(AiSseSink sink, String message, String code) throws IOException {
        requireSink(sink);
        sink.send(codec.runError(message, code));
    }

    private static List<String> resolveUsedCitationIds(String fullAnswer, RagResult ragResult) {
        List<String> extracted = CitationResolver.extractUsedCitationIds(fullAnswer);
        if (extracted.isEmpty()) {
            if (ragResult != null && ragResult.getUsedCitationIds() != null && !ragResult.getUsedCitationIds().isEmpty()) {
                return copyStringList(ragResult.getUsedCitationIds());
            }
            return Collections.emptyList();
        }
        if (ragResult == null) {
            return extracted;
        }
        List<RagCitation> knownCitations = resolveCitations(ragResult);
        if (knownCitations.isEmpty()) {
            return extracted;
        }
        Set<String> validIds = new LinkedHashSet<String>();
        for (RagCitation citation : knownCitations) {
            if (citation != null && !isBlank(citation.getCitationId())) {
                validIds.add(citation.getCitationId());
            }
        }
        if (validIds.isEmpty()) {
            return extracted;
        }
        List<String> matched = new ArrayList<String>(extracted.size());
        for (String id : extracted) {
            if (validIds.contains(id)) {
                matched.add(id);
            }
        }
        return matched;
    }

    private static List<RagCitation> resolveCitations(RagResult result) {
        if (result == null) {
            return Collections.emptyList();
        }
        if (result.getCitations() != null && !result.getCitations().isEmpty()) {
            return result.getCitations();
        }
        if (result.getSources() != null && !result.getSources().isEmpty()) {
            return result.getSources();
        }
        return Collections.emptyList();
    }

    private static List<RagMediaRef> resolveMediaRefs(RagResult result, List<RagCitation> citations) {
        List<RagMediaRef> merged = new ArrayList<RagMediaRef>();
        Set<String> seen = new LinkedHashSet<String>();
        if (result != null && result.getMediaRefs() != null) {
            addUniqueMediaRefs(result.getMediaRefs(), merged, seen);
        }
        addUniqueMediaRefs(CitationResolver.collectMediaRefs(citations), merged, seen);
        return merged;
    }

    private static void addUniqueMediaRefs(List<RagMediaRef> source,
                                           List<RagMediaRef> target,
                                           Set<String> seen) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (RagMediaRef ref : source) {
            if (ref == null) {
                continue;
            }
            String key = ref.getAssetId() != null ? ref.getAssetId() : ref.getUrl();
            if (key == null || seen.add(key)) {
                target.add(ref);
            }
        }
    }

    private static List<Map<String, Object>> toCitationMaps(List<RagCitation> citations) {
        if (citations == null || citations.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(citations.size());
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            list.add(toCitationMap(citation));
        }
        return list;
    }

    private static Map<String, Object> toCitationMap(RagCitation citation) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        putIfNotNull(map, "citationId", citation.getCitationId());
        putIfNotNull(map, "documentId", citation.getDocumentId());
        putIfNotNull(map, "chunkId", citation.getChunkId());
        putIfNotNull(map, "sourceName", citation.getSourceName());
        putIfNotNull(map, "sourcePath", citation.getSourcePath());
        putIfNotNull(map, "sourceUri", citation.getSourceUri());
        putIfNotNull(map, "previewUrl", citation.getPreviewUrl());
        putIfNotNull(map, "pageNumber", citation.getPageNumber());
        putIfNotNull(map, "pageEnd", citation.getPageEnd());
        putIfNotNull(map, "sectionTitle", citation.getSectionTitle());
        if (citation.getSectionPath() != null && !citation.getSectionPath().isEmpty()) {
            map.put("sectionPath", copyStringList(citation.getSectionPath()));
        }
        putIfNotNull(map, "charStart", citation.getCharStart());
        putIfNotNull(map, "charEnd", citation.getCharEnd());
        if (citation.getBboxes() != null && !citation.getBboxes().isEmpty()) {
            map.put("bboxes", toBoundingBoxMaps(citation.getBboxes()));
        }
        if (citation.getMediaRefs() != null && !citation.getMediaRefs().isEmpty()) {
            map.put("mediaRefs", toMediaRefMaps(citation.getMediaRefs()));
        }
        putIfNotNull(map, "score", citation.getScore());
        putIfNotNull(map, "entityLabel", citation.getEntityLabel());
        putIfNotNull(map, "version", citation.getVersion());
        putIfNotNull(map, "knowledgeLayer", citation.getKnowledgeLayer());
        putIfNotNull(map, "snippet", citation.getSnippet());
        return map;
    }

    private static List<Map<String, Object>> toBoundingBoxMaps(List<RagBoundingBox> bboxes) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(bboxes.size());
        for (RagBoundingBox bbox : bboxes) {
            if (bbox == null) {
                continue;
            }
            list.add(toBoundingBoxMap(bbox));
        }
        return list;
    }

    private static Map<String, Object> toBoundingBoxMap(RagBoundingBox bbox) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        putIfNotNull(map, "page", bbox.getPage());
        putIfNotNull(map, "x1", bbox.getX1());
        putIfNotNull(map, "y1", bbox.getY1());
        putIfNotNull(map, "x2", bbox.getX2());
        putIfNotNull(map, "y2", bbox.getY2());
        putIfNotNull(map, "coordSpace", bbox.getCoordSpace());
        return map;
    }

    private static List<Map<String, Object>> toMediaRefMaps(List<RagMediaRef> mediaRefs) {
        if (mediaRefs == null || mediaRefs.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>(mediaRefs.size());
        for (RagMediaRef ref : mediaRefs) {
            if (ref == null) {
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            putIfNotNull(map, "assetId", ref.getAssetId());
            putIfNotNull(map, "kind", ref.getKind());
            putIfNotNull(map, "url", ref.getUrl());
            putIfNotNull(map, "thumbnailUrl", ref.getThumbnailUrl());
            putIfNotNull(map, "mimeType", ref.getMimeType());
            putIfNotNull(map, "caption", ref.getCaption());
            putIfNotNull(map, "visualDescription", ref.getVisualDescription());
            putIfNotNull(map, "pageNumber", ref.getPageNumber());
            if (ref.getBbox() != null) {
                map.put("bbox", toBoundingBoxMap(ref.getBbox()));
            }
            list.add(map);
        }
        return list;
    }

    private static Map<String, Object> buildTraceSummary(RagResult result, List<RagCitation> citations) {
        Map<String, Object> summary = new LinkedHashMap<String, Object>();
        int hitCount = result.getHits() == null ? 0 : result.getHits().size();
        summary.put("hitCount", Integer.valueOf(hitCount));
        summary.put("citationCount", Integer.valueOf(citations.size()));

        RagTrace trace = result.getTrace();
        if (trace == null) {
            return summary;
        }
        summary.put("planningDurationMs", Long.valueOf(trace.getPlanningDurationMs()));
        summary.put("retrieveDurationMs", Long.valueOf(trace.getRetrieveDurationMs()));
        summary.put("rerankDurationMs", Long.valueOf(trace.getRerankDurationMs()));
        summary.put("assembleDurationMs", Long.valueOf(trace.getAssembleDurationMs()));
        summary.put("expandDurationMs", Long.valueOf(trace.getExpandDurationMs()));
        summary.put("totalDurationMs", Long.valueOf(trace.getTotalDurationMs()));
        summary.put("retrievedHitCount", Integer.valueOf(trace.getRetrievedHits() == null ? 0 : trace.getRetrievedHits().size()));
        summary.put("rerankedHitCount", Integer.valueOf(trace.getRerankedHits() == null ? 0 : trace.getRerankedHits().size()));
        summary.put("degradedSources", copyStringList(trace.getDegradedSources()));
        summary.put("warnings", copyStringList(trace.getWarnings()));
        summary.put("detectedEntities", copyStringList(trace.getDetectedEntities()));
        if (trace.getQueryPlan() != null) {
            int variantCount = trace.getQueryPlan().getVariants() == null ? 0 : trace.getQueryPlan().getVariants().size();
            summary.put("queryVariantCount", Integer.valueOf(variantCount));
            summary.put("queryPlanFallback", Boolean.valueOf(trace.getQueryPlan().isFallback()));
        }
        if (trace.getGenerationUsage() != null) {
            summary.put("generationUsage", trace.getGenerationUsage());
        }
        if (trace.getJudgeEvaluation() != null) {
            summary.put("judgeEvaluation", trace.getJudgeEvaluation());
        }
        return summary;
    }

    private static List<String> copyStringList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> copy = new ArrayList<String>(values.size());
        for (String value : values) {
            if (value != null) {
                copy.add(value);
            }
        }
        return copy;
    }

    private static void putIfNotNull(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static void requireSink(AiSseSink sink) {
        if (sink == null) {
            throw new IllegalArgumentException("sink must not be null");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
