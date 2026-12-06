package io.github.lnyocly.ai4j.web.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQueryPlan;
import io.github.lnyocly.ai4j.rag.RagQueryVariant;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionProgressEvent;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionProgressListener;
import io.github.lnyocly.ai4j.web.codec.AguiSseCodec;
import io.github.lnyocly.ai4j.web.sse.AiSseEvent;
import io.github.lnyocly.ai4j.web.sse.AiSseSink;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class RagAguiAdapterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void shouldEmitStandardRagAnswerSequenceWithSnapshotCitationsBboxesMediaAndUsedIds() throws Exception {
        RagAguiAdapter adapter = new RagAguiAdapter();
        RecordingSink sink = new RecordingSink();

        RagBoundingBox textBox = RagBoundingBox.builder()
                .page(Integer.valueOf(4))
                .x1(Double.valueOf(0.10d))
                .y1(Double.valueOf(0.20d))
                .x2(Double.valueOf(0.85d))
                .y2(Double.valueOf(0.35d))
                .coordSpace(RagBoundingBox.COORD_NORMALIZED_0_1)
                .build();
        RagBoundingBox figureBox = RagBoundingBox.fromNormalized1000(4, 150.0d, 400.0d, 850.0d, 750.0d);

        RagMediaRef figureRef = RagMediaRef.builder()
                .assetId("asset-fig-1")
                .kind("image")
                .url("/api/rag/media/asset-fig-1")
                .thumbnailUrl("/api/rag/media/asset-fig-1?thumb=1")
                .mimeType("image/png")
                .caption("Figure 2: Thermal Curve")
                .pageNumber(Integer.valueOf(4))
                .bbox(figureBox)
                .build();

        RagCitation citation1 = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-x100")
                .chunkId("chunk-1")
                .sourceName("X100_Manual.pdf")
                .previewUrl("/api/docs/doc-x100/preview#page=4")
                .pageNumber(Integer.valueOf(4))
                .pageEnd(Integer.valueOf(4))
                .sectionTitle("Thermal Specs")
                .sectionPath(Arrays.asList("Specifications", "Thermal Specs"))
                .bboxes(Collections.singletonList(textBox))
                .mediaRefs(Collections.singletonList(figureRef))
                .score(Float.valueOf(0.94f))
                .entityLabel("Model X100")
                .snippet("Model X100 operates from -20C to 65C.")
                .build();
        RagCitation citation2 = RagCitation.builder()
                .citationId("S2")
                .documentId("doc-x100")
                .chunkId("chunk-2")
                .sourceName("X100_Manual.pdf")
                .pageNumber(Integer.valueOf(5))
                .snippet("Storage humidity should stay below 85% RH.")
                .build();

        RagTrace trace = RagTrace.builder()
                .queryPlan(RagQueryPlan.single("Operating temperature of Model X100?",
                        RagQueryVariant.original("Operating temperature of Model X100?")))
                .retrievedHits(Arrays.asList(RagHit.builder().id("chunk-1").build(), RagHit.builder().id("chunk-2").build()))
                .rerankedHits(Collections.singletonList(RagHit.builder().id("chunk-1").build()))
                .planningDurationMs(5L)
                .retrieveDurationMs(28L)
                .rerankDurationMs(40L)
                .assembleDurationMs(2L)
                .expandDurationMs(3L)
                .totalDurationMs(78L)
                .detectedEntities(Collections.singletonList("Model X100"))
                .build();

        RagResult ragResult = RagResult.builder()
                .query("Operating temperature of Model X100?")
                .hits(Arrays.asList(RagHit.builder().id("chunk-1").build(), RagHit.builder().id("chunk-2").build()))
                .citations(Arrays.asList(citation1, citation2))
                .mediaRefs(Collections.singletonList(figureRef))
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .trace(trace)
                .build();

        adapter.emitRunStarted(sink, "thread-1", "run-1", ragResult.getQuery());
        adapter.emitRagStageStarted(sink, "retrieve");
        adapter.emitRagStageFinished(sink, "retrieve", 28L, Integer.valueOf(2));
        adapter.emitRagResultBeforeAnswer(sink, ragResult);
        adapter.emitAnswerStart(sink, "msg-1");
        adapter.emitAnswerDelta(sink, "msg-1", "Model X100 operates from -20C to 65C ");
        adapter.emitAnswerDelta(sink, "msg-1", "[S1].");
        adapter.emitAnswerEnd(sink, "msg-1", "Model X100 operates from -20C to 65C [S1] and ignores [S99].", ragResult);
        adapter.emitRunFinished(sink, "thread-1", "run-1", Collections.<String, Object>singletonMap("status", "ok"));

        List<JsonNode> events = parseEvents(sink.events);
        List<String> types = extractTypes(events);
        Assert.assertEquals(Arrays.asList(
                "RUN_STARTED",
                "STEP_STARTED",
                "CUSTOM",
                "STEP_FINISHED",
                "STATE_SNAPSHOT",
                "CUSTOM",
                "TEXT_MESSAGE_START",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END",
                "STATE_DELTA",
                "RUN_FINISHED"
        ), types);

        // Verify RUN_STARTED
        Assert.assertEquals("thread-1", events.get(0).get("threadId").asText());
        Assert.assertEquals("run-1", events.get(0).get("runId").asText());
        Assert.assertEquals("Operating temperature of Model X100?", events.get(0).get("input").get("query").asText());

        // Verify stage telemetry
        Assert.assertEquals("retrieve", events.get(1).get("stepName").asText());
        Assert.assertEquals(RagAguiAdapter.CUSTOM_RAG_STAGE, events.get(2).get("name").asText());
        Assert.assertEquals(28L, events.get(2).get("value").get("elapsedMs").asLong());
        Assert.assertEquals(2, events.get(2).get("value").get("hitCount").asInt());
        Assert.assertEquals("retrieve", events.get(3).get("stepName").asText());

        // Verify STATE_SNAPSHOT arrives BEFORE text tokens with bboxes + mediaRefs + empty usedCitationIds
        JsonNode ragState = events.get(4).get("snapshot").get("rag");
        Assert.assertEquals("SUFFICIENT", ragState.get("confidenceStatus").asText());
        Assert.assertEquals(2, ragState.get("citations").size());
        Assert.assertEquals("S1", ragState.get("citations").get(0).get("citationId").asText());
        Assert.assertEquals(4, ragState.get("citations").get(0).get("bboxes").get(0).get("page").asInt());
        Assert.assertEquals(0.10d, ragState.get("citations").get(0).get("bboxes").get(0).get("x1").asDouble(), 0.0001d);
        Assert.assertEquals(1, ragState.get("mediaRefs").size());
        Assert.assertEquals("asset-fig-1", ragState.get("mediaRefs").get(0).get("assetId").asText());
        Assert.assertEquals(0.15d, ragState.get("mediaRefs").get(0).get("bbox").get("x1").asDouble(), 0.0001d);
        Assert.assertEquals(0, ragState.get("usedCitationIds").size());
        Assert.assertEquals(78L, ragState.get("traceSummary").get("totalDurationMs").asLong());
        Assert.assertEquals(2, ragState.get("traceSummary").get("retrievedHitCount").asInt());
        Assert.assertEquals(1, ragState.get("traceSummary").get("queryVariantCount").asInt());

        // Verify CUSTOM("rag.citations")
        Assert.assertEquals(RagAguiAdapter.CUSTOM_RAG_CITATIONS, events.get(5).get("name").asText());
        Assert.assertEquals(2, events.get(5).get("value").get("citations").size());

        // Verify TEXT_MESSAGE_* -> STATE_DELTA(usedCitationIds) -> RUN_FINISHED
        Assert.assertEquals("msg-1", events.get(6).get("messageId").asText());
        Assert.assertEquals("[S1].", events.get(8).get("delta").asText());
        Assert.assertEquals("msg-1", events.get(9).get("messageId").asText());

        JsonNode usedDeltaOp = events.get(10).get("delta").get(0);
        Assert.assertEquals("replace", usedDeltaOp.get("op").asText());
        Assert.assertEquals("/rag/usedCitationIds", usedDeltaOp.get("path").asText());
        Assert.assertEquals(1, usedDeltaOp.get("value").size());
        Assert.assertEquals("S1", usedDeltaOp.get("value").get(0).asText());

        Assert.assertEquals("ok", events.get(11).get("result").get("status").asText());
    }

    @Test
    public void shouldEmitDisambiguationCustomEventWhenEntitiesAreAmbiguous() throws Exception {
        RagAguiAdapter adapter = new RagAguiAdapter();
        RecordingSink sink = new RecordingSink();

        RagResult ambiguousResult = RagResult.builder()
                .query("What is the max pressure?")
                .confidenceStatus(RagConfidenceStatus.AMBIGUOUS_ENTITIES)
                .candidateEntities(Arrays.asList("Model X100", "Model X200"))
                .citations(Collections.<RagCitation>emptyList())
                .build();

        adapter.emitRagResultBeforeAnswer(sink, ambiguousResult);

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList("STATE_SNAPSHOT", "CUSTOM", "CUSTOM"), extractTypes(events));

        JsonNode ragState = events.get(0).get("snapshot").get("rag");
        Assert.assertEquals("AMBIGUOUS_ENTITIES", ragState.get("confidenceStatus").asText());
        Assert.assertEquals(2, ragState.get("candidateEntities").size());

        Assert.assertEquals(RagAguiAdapter.CUSTOM_RAG_CITATIONS, events.get(1).get("name").asText());
        Assert.assertEquals(RagAguiAdapter.CUSTOM_RAG_DISAMBIGUATION, events.get(2).get("name").asText());
        JsonNode candidates = events.get(2).get("value").get("candidateEntities");
        Assert.assertEquals(2, candidates.size());
        Assert.assertEquals("Model X100", candidates.get(0).asText());
        Assert.assertEquals("Model X200", candidates.get(1).asText());
    }

    @Test
    public void shouldEmitToolSearchWithSideChannelStateDeltaForCitationsAndMedia() throws Exception {
        RagAguiAdapter adapter = new RagAguiAdapter();
        RecordingSink sink = new RecordingSink();

        RagMediaRef mediaRef = RagMediaRef.builder()
                .assetId("img-9")
                .url("/api/rag/media/img-9")
                .caption("Wiring Diagram")
                .pageNumber(Integer.valueOf(12))
                .build();
        RagCitation citation = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-wiring")
                .sourceName("Wiring.pdf")
                .pageNumber(Integer.valueOf(12))
                .mediaRefs(Collections.singletonList(mediaRef))
                .snippet("Pin 1 connects to 24V DC.")
                .build();
        RagResult sideChannel = RagResult.builder()
                .query("Pin 1 voltage")
                .citations(Collections.singletonList(citation))
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .build();

        adapter.emitToolSearch(
                sink,
                "call-search-1",
                "rag_search",
                "{\"query\":\"Pin 1 voltage\"}",
                "[S1] Pin 1 connects to 24V DC.",
                sideChannel
        );

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList(
                "TOOL_CALL_START",
                "TOOL_CALL_ARGS",
                "TOOL_CALL_END",
                "TOOL_CALL_RESULT",
                "STATE_DELTA"
        ), extractTypes(events));

        Assert.assertEquals("call-search-1", events.get(0).get("toolCallId").asText());
        Assert.assertEquals("rag_search", events.get(0).get("toolCallName").asText());
        Assert.assertEquals("{\"query\":\"Pin 1 voltage\"}", events.get(1).get("delta").asText());
        Assert.assertEquals("call-search-1", events.get(2).get("toolCallId").asText());
        Assert.assertEquals("[S1] Pin 1 connects to 24V DC.", events.get(3).get("content").asText());

        JsonNode delta = events.get(4).get("delta");
        Assert.assertEquals(3, delta.size());
        Assert.assertEquals("replace", delta.get(0).get("op").asText());
        Assert.assertEquals("/rag/citations", delta.get(0).get("path").asText());
        Assert.assertEquals("S1", delta.get(0).get("value").get(0).get("citationId").asText());

        Assert.assertEquals("replace", delta.get(1).get("op").asText());
        Assert.assertEquals("/rag/mediaRefs", delta.get(1).get("path").asText());
        Assert.assertEquals("img-9", delta.get(1).get("value").get(0).get("assetId").asText());

        Assert.assertEquals("replace", delta.get(2).get("op").asText());
        Assert.assertEquals("/rag/confidenceStatus", delta.get(2).get("path").asText());
        Assert.assertEquals("SUFFICIENT", delta.get(2).get("value").asText());
    }

    @Test
    public void shouldEmitIngestionProgressEventsAcrossStagesAndFailure() throws Exception {
        RagAguiAdapter adapter = new RagAguiAdapter(new AguiSseCodec(new ObjectMapper(), true));
        RecordingSink sink = new RecordingSink();

        IngestionProgressListener listener = adapter.toIngestionProgressListener(sink, "thread-ing", "run-ing");
        listener.onProgress(IngestionProgressEvent.builder()
                .stage(IngestionProgressEvent.Stage.LOADING)
                .documentId("doc-1")
                .current(0)
                .total(1)
                .message("Loading PDF")
                .build());
        listener.onProgress(IngestionProgressEvent.builder()
                .stage(IngestionProgressEvent.Stage.EMBEDDING)
                .documentId("doc-1")
                .current(2)
                .total(4)
                .message("Embedded 2/4 chunks")
                .build());
        listener.onProgress(IngestionProgressEvent.builder()
                .stage(IngestionProgressEvent.Stage.EMBEDDING)
                .documentId("doc-1")
                .current(4)
                .total(4)
                .message("Embedded 4/4 chunks")
                .build());
        listener.onProgress(IngestionProgressEvent.builder()
                .stage(IngestionProgressEvent.Stage.COMPLETED)
                .documentId("doc-1")
                .current(1)
                .total(1)
                .message("Done")
                .build());

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList(
                "STEP_STARTED", "STATE_DELTA", "CUSTOM", "STEP_FINISHED",
                "STEP_STARTED", "STATE_DELTA", "CUSTOM",
                "STATE_DELTA", "CUSTOM", "STEP_FINISHED",
                "STEP_STARTED", "STATE_DELTA", "CUSTOM", "STEP_FINISHED"
        ), extractTypes(events));

        Assert.assertEquals("ingestion.loading", events.get(0).get("stepName").asText());
        Assert.assertEquals("ingestion.loading", events.get(3).get("stepName").asText());
        Assert.assertEquals("ingestion.embedding", events.get(4).get("stepName").asText());
        Assert.assertEquals("/rag/ingestion", events.get(5).get("delta").get(0).get("path").asText());
        Assert.assertEquals(0.5d, events.get(6).get("value").get("progressRatio").asDouble(), 0.0001d);
        Assert.assertEquals(RagAguiAdapter.CUSTOM_RAG_INGESTION_PROGRESS, events.get(6).get("name").asText());
        Assert.assertEquals("ingestion.embedding", events.get(9).get("stepName").asText());
        Assert.assertEquals("ingestion.completed", events.get(10).get("stepName").asText());
        Assert.assertEquals("COMPLETED", events.get(12).get("value").get("stage").asText());
        Assert.assertEquals("ingestion.completed", events.get(13).get("stepName").asText());

        // Failure event maps to STATE_DELTA + CUSTOM + RUN_ERROR
        RecordingSink failSink = new RecordingSink();
        adapter.emitIngestionProgress(failSink, "thread-ing", "run-ing", IngestionProgressEvent.builder()
                .stage(IngestionProgressEvent.Stage.FAILED)
                .documentId("doc-bad")
                .current(0)
                .total(1)
                .message("Corrupted PDF stream")
                .build());
        List<JsonNode> failEvents = parseEvents(failSink.events);
        Assert.assertEquals(Arrays.asList("STATE_DELTA", "CUSTOM", "RUN_ERROR"), extractTypes(failEvents));
        Assert.assertEquals("Corrupted PDF stream", failEvents.get(2).get("message").asText());
        Assert.assertEquals("INGESTION_FAILED", failEvents.get(2).get("code").asText());
    }

    @Test
    public void shouldCloseOpenStepAvoidDoubleRunErrorAndPopulateHitCountOverride() throws Exception {
        RagAguiAdapter adapter = new RagAguiAdapter(new AguiSseCodec(new ObjectMapper(), true));
        RecordingSink failSink = new RecordingSink();
        RagAguiAdapter.AguiIngestionProgressListener listener =
                adapter.createIngestionProgressListener(failSink, "thread-fail", "run-fail");

        listener.onProgress(IngestionProgressEvent.builder()
                .stage(IngestionProgressEvent.Stage.LOADING)
                .documentId("doc-err")
                .current(0)
                .total(1)
                .message("Loading")
                .build());
        listener.onProgress(IngestionProgressEvent.builder()
                .stage(IngestionProgressEvent.Stage.FAILED)
                .documentId("doc-err")
                .current(0)
                .total(1)
                .message("Boom")
                .build());
        // Simulates RagRestController catch block attempting to emit RUN_ERROR after FAILED progress
        listener.emitRunErrorOnce("Boom", "RAG_INGEST_ERROR");

        List<JsonNode> events = parseEvents(failSink.events);
        Assert.assertEquals(Arrays.asList(
                "STEP_STARTED", "STATE_DELTA", "CUSTOM",
                "STEP_FINISHED", "STATE_DELTA", "CUSTOM", "RUN_ERROR"
        ), extractTypes(events));
        Assert.assertEquals("ingestion.loading", events.get(0).get("stepName").asText());
        Assert.assertEquals("ingestion.loading", events.get(3).get("stepName").asText());
        Assert.assertTrue(listener.isRunErrorEmitted());

        int runErrorCount = 0;
        for (JsonNode ev : events) {
            if ("RUN_ERROR".equals(ev.get("type").asText())) {
                runErrorCount++;
            }
        }
        Assert.assertEquals("Must never emit duplicate RUN_ERROR on ingestion failure", 1, runErrorCount);

        // Verify hitCount override and citation fallback in preliminary askAgui snapshot (where hits == null)
        RecordingSink askSink = new RecordingSink();
        RagResult preliminary = RagResult.builder()
                .query("What is SLA?")
                .citations(Arrays.asList(
                        RagCitation.builder().citationId("S1").sourceName("sla.md").snippet("99.95%").build(),
                        RagCitation.builder().citationId("S2").sourceName("sla.md").snippet("24/7").build()))
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .build();
        adapter.emitRagResultBeforeAnswer(askSink, preliminary, Integer.valueOf(5));
        List<JsonNode> askEvents = parseEvents(askSink.events);
        Assert.assertEquals(5, askEvents.get(0).get("snapshot").get("rag").get("traceSummary").get("hitCount").asInt());

        RecordingSink fallbackSink = new RecordingSink();
        adapter.emitRagResultBeforeAnswer(fallbackSink, preliminary);
        List<JsonNode> fallbackEvents = parseEvents(fallbackSink.events);
        Assert.assertEquals(2, fallbackEvents.get(0).get("snapshot").get("rag").get("traceSummary").get("hitCount").asInt());
    }

    @Test
    public void shouldEmitBenchmarkProgressAndRunError() throws Exception {
        RagAguiAdapter adapter = new RagAguiAdapter();
        RecordingSink sink = new RecordingSink();

        Map<String, Object> summary = new LinkedHashMap<String, Object>();
        summary.put("recallAt5", Double.valueOf(0.88d));
        summary.put("mrr", Double.valueOf(0.79d));

        adapter.emitBenchmarkProgress(sink, "thread-eval", "run-eval", 3, 10, summary);
        adapter.emitRunError(sink, "Judge timeout", "EVAL_TIMEOUT");

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList("STATE_DELTA", "CUSTOM", "RUN_ERROR"), extractTypes(events));

        JsonNode evalPatch = events.get(0).get("delta").get(0);
        Assert.assertEquals("add", evalPatch.get("op").asText());
        Assert.assertEquals("/rag/eval", evalPatch.get("path").asText());
        Assert.assertEquals(3, evalPatch.get("value").get("completed").asInt());
        Assert.assertEquals(10, evalPatch.get("value").get("total").asInt());
        Assert.assertEquals(0.3d, evalPatch.get("value").get("progressRatio").asDouble(), 0.0001d);
        Assert.assertEquals(0.88d, evalPatch.get("value").get("summary").get("recallAt5").asDouble(), 0.0001d);

        Assert.assertEquals(RagAguiAdapter.CUSTOM_RAG_EVAL_PROGRESS, events.get(1).get("name").asText());
        Assert.assertEquals(0.79d, events.get(1).get("value").get("summary").get("mrr").asDouble(), 0.0001d);

        Assert.assertEquals("Judge timeout", events.get(2).get("message").asText());
        Assert.assertEquals("EVAL_TIMEOUT", events.get(2).get("code").asText());
    }

    private static List<JsonNode> parseEvents(List<AiSseEvent> frames) throws Exception {
        List<JsonNode> nodes = new ArrayList<JsonNode>(frames.size());
        for (AiSseEvent frame : frames) {
            nodes.add(MAPPER.readTree(frame.getData()));
        }
        return nodes;
    }

    private static List<String> extractTypes(List<JsonNode> nodes) {
        List<String> types = new ArrayList<String>(nodes.size());
        for (JsonNode node : nodes) {
            types.add(node.get("type").asText());
        }
        return types;
    }

    private static final class RecordingSink implements AiSseSink {
        private final List<AiSseEvent> events = new ArrayList<AiSseEvent>();
        private boolean closed;

        @Override
        public void send(AiSseEvent event) throws IOException {
            events.add(event);
        }

        @Override
        public void complete() {
            closed = true;
        }

        @Override
        public void completeWithError(Throwable error) {
            closed = true;
        }

        @Override
        public void onCancel(Runnable cancelAction) {
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }
}
