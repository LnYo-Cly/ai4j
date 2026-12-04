package io.github.lnyocly.ai4j.web.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentOptions;
import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.Agents;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.rag.RagToolset;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.web.rag.RagAguiAdapter;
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
import java.util.concurrent.atomic.AtomicInteger;

public class AguiAgentStreamListenerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void shouldEmitFullAgenticRagSequenceWithSideChannelStateDeltaAndUsedCitationIds() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiAgentStreamListener listener = new AguiAgentStreamListener(sink, "thread-1", "run-1");

        RagResult ragResult = buildSampleRagResult();
        String conciseLlmOutput = "[S1] X100_Manual.pdf / p.4\nModel X100 operates from -20C to 65C.\n[IMG:asset-fig-1] Figure 2: Thermal Curve";

        listener.startRun("What is Model X100 operating temperature?");
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.STEP_START)
                .step(Integer.valueOf(0))
                .message("react")
                .build());

        AgentToolCall call = AgentToolCall.builder()
                .callId("call-search-1")
                .name("knowledge_search")
                .arguments("{\"query\":\"Model X100 operating temperature\"}")
                .build();
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_CALL)
                .step(Integer.valueOf(0))
                .message("knowledge_search")
                .payload(call)
                .build());

        AgentToolResult toolResult = AgentToolResult.builder()
                .callId("call-search-1")
                .name("knowledge_search")
                .output(conciseLlmOutput)
                .trace(ragResult)
                .build();
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_RESULT)
                .step(Integer.valueOf(0))
                .message(conciseLlmOutput)
                .payload(toolResult)
                .build());

        // Stream model response deltas + raw response event (null message) + FINAL_OUTPUT
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.MODEL_RESPONSE)
                .step(Integer.valueOf(0))
                .message("Model X100 operates from -20C to 65C [S1] and ignores [S99].")
                .build());
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.MODEL_RESPONSE)
                .step(Integer.valueOf(0))
                .message(null)
                .payload(Collections.<String, Object>singletonMap("raw", Boolean.TRUE))
                .build());
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.FINAL_OUTPUT)
                .step(Integer.valueOf(0))
                .message("Model X100 operates from -20C to 65C [S1] and ignores [S99].")
                .build());
        // Trailing STEP_END emitted by BaseAgentRuntime after FINAL_OUTPUT must not leak after RUN_FINISHED
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.STEP_END)
                .step(Integer.valueOf(0))
                .message("react")
                .build());

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList(
                "RUN_STARTED",
                "STATE_SNAPSHOT",
                "STEP_STARTED",
                "TOOL_CALL_START",
                "TOOL_CALL_ARGS",
                "TOOL_CALL_END",
                "TOOL_CALL_RESULT",
                "STATE_DELTA",
                "TEXT_MESSAGE_START",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END",
                "STATE_DELTA",
                "RUN_FINISHED"
        ), extractTypes(events));

        // 0: RUN_STARTED
        Assert.assertEquals("thread-1", events.get(0).get("threadId").asText());
        Assert.assertEquals("run-1", events.get(0).get("runId").asText());
        Assert.assertEquals("What is Model X100 operating temperature?", events.get(0).get("input").get("query").asText());

        // 1: Initial empty STATE_SNAPSHOT (RFC 6902 valid base for subsequent replace patches)
        JsonNode initialRag = events.get(1).get("snapshot").get("rag");
        Assert.assertEquals(0, initialRag.get("citations").size());
        Assert.assertEquals(0, initialRag.get("mediaRefs").size());
        Assert.assertEquals(0, initialRag.get("usedCitationIds").size());
        Assert.assertEquals("SUFFICIENT", initialRag.get("confidenceStatus").asText());
        Assert.assertEquals(0, initialRag.get("candidateEntities").size());

        // 2: STEP_STARTED
        Assert.assertEquals("step-0", events.get(2).get("stepName").asText());

        // 3-6: TOOL_CALL_* and TOOL_CALL_RESULT (concise LLM text, NO raw bboxes!)
        Assert.assertEquals("call-search-1", events.get(3).get("toolCallId").asText());
        Assert.assertEquals("knowledge_search", events.get(3).get("toolCallName").asText());
        Assert.assertEquals("{\"query\":\"Model X100 operating temperature\"}", events.get(4).get("delta").asText());
        Assert.assertEquals("call-search-1", events.get(5).get("toolCallId").asText());

        String toolResultContent = events.get(6).get("content").asText();
        Assert.assertEquals(conciseLlmOutput, toolResultContent);
        Assert.assertFalse(toolResultContent.contains("bboxes"));
        Assert.assertFalse(toolResultContent.contains("0.10"));

        // 7: Side-channel STATE_DELTA with citations, bboxes, mediaRefs, confidenceStatus
        JsonNode sideDelta = events.get(7).get("delta");
        Assert.assertEquals("replace", sideDelta.get(0).get("op").asText());
        Assert.assertEquals("/rag/citations", sideDelta.get(0).get("path").asText());
        Assert.assertEquals(2, sideDelta.get(0).get("value").size());
        Assert.assertEquals("S1", sideDelta.get(0).get("value").get(0).get("citationId").asText());
        Assert.assertEquals(4, sideDelta.get(0).get("value").get(0).get("bboxes").get(0).get("page").asInt());
        Assert.assertEquals(0.10d, sideDelta.get(0).get("value").get(0).get("bboxes").get(0).get("x1").asDouble(), 0.0001d);

        Assert.assertEquals("replace", sideDelta.get(1).get("op").asText());
        Assert.assertEquals("/rag/mediaRefs", sideDelta.get(1).get("path").asText());
        Assert.assertEquals(1, sideDelta.get(1).get("value").size());
        Assert.assertEquals("asset-fig-1", sideDelta.get(1).get("value").get(0).get("assetId").asText());

        Assert.assertEquals("replace", sideDelta.get(2).get("op").asText());
        Assert.assertEquals("/rag/confidenceStatus", sideDelta.get(2).get("path").asText());
        Assert.assertEquals("SUFFICIENT", sideDelta.get(2).get("value").asText());

        // 8-10: TEXT_MESSAGE_* (no duplicate text)
        Assert.assertEquals("msg-1", events.get(8).get("messageId").asText());
        Assert.assertEquals("Model X100 operates from -20C to 65C [S1] and ignores [S99].", events.get(9).get("delta").asText());
        Assert.assertEquals("msg-1", events.get(10).get("messageId").asText());

        // 11: Final STATE_DELTA replacing /rag/usedCitationIds with ["S1"]
        JsonNode usedOp = events.get(11).get("delta").get(0);
        Assert.assertEquals("replace", usedOp.get("op").asText());
        Assert.assertEquals("/rag/usedCitationIds", usedOp.get("path").asText());
        Assert.assertEquals(1, usedOp.get("value").size());
        Assert.assertEquals("S1", usedOp.get("value").get(0).asText());

        // 12: RUN_FINISHED
        Assert.assertEquals("thread-1", events.get(12).get("threadId").asText());
        Assert.assertEquals("run-1", events.get(12).get("runId").asText());
        Assert.assertTrue(listener.isFinished());
    }

    @Test
    public void shouldPreserveDistinctCitationsAcrossMultipleKnowledgeSearchCallsWithOverlappingS1Ids() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiAgentStreamListener listener = new AguiAgentStreamListener(sink, "thread-multi", "run-multi");

        RagCitation call1S1 = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-alpha")
                .chunkId("doc-alpha#0")
                .sourceName("Alpha.pdf")
                .pageNumber(Integer.valueOf(2))
                .bboxes(Collections.singletonList(RagBoundingBox.fromNormalized1000(2, 100, 100, 500, 300)))
                .snippet("Alpha voltage is 24V.")
                .build();
        RagCitation call2S1 = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-beta")
                .chunkId("doc-beta#0")
                .sourceName("Beta.pdf")
                .pageNumber(Integer.valueOf(7))
                .bboxes(Collections.singletonList(RagBoundingBox.fromNormalized1000(7, 200, 400, 800, 600)))
                .snippet("Beta voltage is 48V.")
                .build();

        listener.startRun("Compare Alpha and Beta voltage");
        listener.onEvent(AgentEvent.builder().type(AgentEventType.STEP_START).step(Integer.valueOf(0)).build());
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_RESULT)
                .step(Integer.valueOf(0))
                .payload(AgentToolResult.builder()
                        .callId("c1").name("knowledge_search").output("[S1] Alpha voltage is 24V.")
                        .trace(RagResult.builder().query("Alpha voltage").citations(Collections.singletonList(call1S1)).build())
                        .build())
                .build());
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_RESULT)
                .step(Integer.valueOf(1))
                .payload(AgentToolResult.builder()
                        .callId("c2").name("knowledge_search").output("[S1] Beta voltage is 48V.")
                        .trace(RagResult.builder().query("Beta voltage").citations(Arrays.asList(call2S1, call1S1)).build())
                        .build())
                .build());
        listener.finishRun();

        List<JsonNode> events = parseEvents(sink.events);
        JsonNode lastCitationsPatch = null;
        for (JsonNode ev : events) {
            if ("STATE_DELTA".equals(ev.get("type").asText())) {
                for (JsonNode op : ev.get("delta")) {
                    if ("/rag/citations".equals(op.get("path").asText())) {
                        lastCitationsPatch = op.get("value");
                    }
                }
            }
        }
        Assert.assertNotNull(lastCitationsPatch);
        Assert.assertEquals("Both distinct S1 chunks must be preserved and duplicate call1S1 deduplicated",
                2, lastCitationsPatch.size());
        Assert.assertEquals("doc-alpha", lastCitationsPatch.get(0).get("documentId").asText());
        Assert.assertEquals("Alpha voltage is 24V.", lastCitationsPatch.get(0).get("snippet").asText());
        Assert.assertEquals(2, lastCitationsPatch.get(0).get("bboxes").get(0).get("page").asInt());
        Assert.assertEquals("doc-beta", lastCitationsPatch.get(1).get("documentId").asText());
        Assert.assertEquals("Beta voltage is 48V.", lastCitationsPatch.get(1).get("snippet").asText());
        Assert.assertEquals(7, lastCitationsPatch.get(1).get("bboxes").get(0).get("page").asInt());
    }

    @Test
    public void shouldEmitDisambiguationCustomEventWhenEntitiesAreAmbiguous() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiAgentStreamListener listener = new AguiAgentStreamListener(sink, "thread-amb", "run-amb");

        RagResult ambiguous = RagResult.builder()
                .query("What is the max pressure?")
                .confidenceStatus(RagConfidenceStatus.AMBIGUOUS_ENTITIES)
                .candidateEntities(Arrays.asList("Model X100", "Model X200"))
                .citations(Collections.<RagCitation>emptyList())
                .build();

        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_CALL)
                .step(Integer.valueOf(0))
                .payload(AgentToolCall.builder()
                        .callId("call-amb")
                        .name("knowledge_search")
                        .arguments("{\"query\":\"max pressure\"}")
                        .build())
                .build());
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_RESULT)
                .step(Integer.valueOf(0))
                .payload(AgentToolResult.builder()
                        .callId("call-amb")
                        .name("knowledge_search")
                        .output("[CONFIDENCE: AMBIGUOUS_ENTITIES | candidates: Model X100, Model X200]")
                        .trace(ambiguous)
                        .build())
                .build());
        listener.finishRun();

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList(
                "RUN_STARTED",
                "STATE_SNAPSHOT",
                "TOOL_CALL_START",
                "TOOL_CALL_ARGS",
                "TOOL_CALL_END",
                "TOOL_CALL_RESULT",
                "STATE_DELTA",
                "CUSTOM",
                "RUN_FINISHED"
        ), extractTypes(events));

        JsonNode delta = events.get(6).get("delta");
        Assert.assertEquals("/rag/confidenceStatus", delta.get(2).get("path").asText());
        Assert.assertEquals("AMBIGUOUS_ENTITIES", delta.get(2).get("value").asText());
        Assert.assertEquals("/rag/candidateEntities", delta.get(3).get("path").asText());
        Assert.assertEquals(2, delta.get(3).get("value").size());

        JsonNode custom = events.get(7);
        Assert.assertEquals(RagAguiAdapter.CUSTOM_RAG_DISAMBIGUATION, custom.get("name").asText());
        Assert.assertEquals("AMBIGUOUS_ENTITIES", custom.get("value").get("confidenceStatus").asText());
        Assert.assertEquals("Model X100", custom.get("value").get("candidateEntities").get(0).asText());
        Assert.assertEquals("Model X200", custom.get("value").get("candidateEntities").get(1).asText());
    }

    @Test
    public void shouldEmitRunErrorOnErrorEventAndIgnoreSubsequentEvents() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiAgentStreamListener listener = new AguiAgentStreamListener(sink, "thread-err", "run-err");

        listener.startRun("Failing query");
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.ERROR)
                .step(Integer.valueOf(0))
                .message("Upstream model timeout")
                .payload(new IllegalStateException("Upstream model timeout"))
                .build());
        // Subsequent events and finishRun must be no-ops
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.FINAL_OUTPUT)
                .step(Integer.valueOf(0))
                .message("Should be ignored")
                .build());
        listener.finishRun();

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList("RUN_STARTED", "STATE_SNAPSHOT", "RUN_ERROR"), extractTypes(events));
        Assert.assertEquals("Upstream model timeout", events.get(2).get("message").asText());
        Assert.assertEquals("IllegalStateException", events.get(2).get("code").asText());
        Assert.assertTrue(listener.isFinished());
    }

    @Test
    public void shouldStreamEndToEndWithRealReActAgentAndRagToolset() throws Exception {
        final RagResult sampleResult = buildSampleRagResult();
        RagService stubRagService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                return sampleResult;
            }
        };

        RagToolset ragToolset = RagToolset.builder(stubRagService)
                .dataset("enterprise-kb")
                .embeddingModel("text-embedding-3-small")
                .build();
        TraceableToolExecutor ragExecutor = ragToolset.executor();

        final AtomicInteger turn = new AtomicInteger(0);
        AgentModelClient fakeModelClient = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                return runTurn(null);
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener streamListener) {
                return runTurn(streamListener);
            }

            private AgentModelResult runTurn(AgentModelStreamListener streamListener) {
                int current = turn.getAndIncrement();
                if (current == 0) {
                    AgentToolCall call = AgentToolCall.builder()
                            .callId("call-react-1")
                            .name("knowledge_search")
                            .arguments("{\"query\":\"Model X100 operating temperature\"}")
                            .build();
                    // Simulate streaming providers emitting onToolCall before BaseAgentRuntime's post-normalize publish
                    if (streamListener != null) {
                        streamListener.onToolCall(call);
                    }
                    return AgentModelResult.builder()
                            .toolCalls(Collections.singletonList(call))
                            .build();
                }
                if (streamListener != null) {
                    streamListener.onDeltaText("Model X100 operates from ");
                    streamListener.onDeltaText("-20C to 65C [S1].");
                }
                return AgentModelResult.builder()
                        .outputText("Model X100 operates from -20C to 65C [S1].")
                        .build();
            }
        };

        Agent reactAgent = Agents.react()
                .modelClient(fakeModelClient)
                .model("fake-model")
                .toolRegistry(ragToolset.toolRegistry())
                .toolExecutor(ragExecutor)
                .options(AgentOptions.builder().stream(true).maxSteps(4).build())
                .build();

        RecordingSink sink = new RecordingSink();
        AguiAgentStreamListener listener = new AguiAgentStreamListener(sink, "thread-e2e", "run-e2e", ragExecutor);

        reactAgent.runStream(
                AgentRequest.builder().input("What is Model X100 operating temperature?").build(),
                listener
        );
        // Calling finishRun afterwards is safely idempotent
        listener.finishRun();

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(Arrays.asList(
                "RUN_STARTED",
                "STATE_SNAPSHOT",
                "STEP_STARTED",
                "TOOL_CALL_START",
                "TOOL_CALL_ARGS",
                "TOOL_CALL_END",
                "TOOL_CALL_RESULT",
                "STATE_DELTA",
                "STEP_FINISHED",
                "STEP_STARTED",
                "TEXT_MESSAGE_START",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END",
                "STATE_DELTA",
                "RUN_FINISHED"
        ), extractTypes(events));

        // RUN_STARTED lazily picked up query from USER_INPUT
        Assert.assertEquals("What is Model X100 operating temperature?", events.get(0).get("input").get("query").asText());

        // TOOL_CALL_START was NOT duplicated even though streamListener.onToolCall + main loop both fired
        Assert.assertEquals("call-react-1", events.get(3).get("toolCallId").asText());
        Assert.assertEquals("knowledge_search", events.get(3).get("toolCallName").asText());

        // TOOL_CALL_RESULT holds concise LLM context without raw bboxes
        String toolOutput = events.get(6).get("content").asText();
        Assert.assertTrue(toolOutput.contains("Model X100 operates from -20C to 65C."));
        Assert.assertTrue(toolOutput.contains("[IMG:asset-fig-1]"));
        Assert.assertFalse(toolOutput.contains("bboxes"));
        Assert.assertFalse(toolOutput.contains("/api/rag/media/asset-fig-1"));

        // STATE_DELTA side-channel extracted from ragExecutor.lastTrace() carries full bboxes & mediaRefs
        JsonNode ragDelta = events.get(7).get("delta");
        Assert.assertEquals("/rag/citations", ragDelta.get(0).get("path").asText());
        Assert.assertEquals(2, ragDelta.get(0).get("value").size());
        Assert.assertEquals(0.10d, ragDelta.get(0).get("value").get(0).get("bboxes").get(0).get("x1").asDouble(), 0.0001d);
        Assert.assertEquals("/rag/mediaRefs", ragDelta.get(1).get("path").asText());
        Assert.assertEquals("asset-fig-1", ragDelta.get(1).get("value").get(0).get("assetId").asText());

        // Step transitions
        Assert.assertEquals("step-0", events.get(8).get("stepName").asText());
        Assert.assertEquals("step-1", events.get(9).get("stepName").asText());

        // Streamed text deltas were not duplicated on FINAL_OUTPUT
        Assert.assertEquals("Model X100 operates from ", events.get(11).get("delta").asText());
        Assert.assertEquals("-20C to 65C [S1].", events.get(12).get("delta").asText());

        // Final usedCitationIds patch
        JsonNode usedDelta = events.get(14).get("delta").get(0);
        Assert.assertEquals("replace", usedDelta.get("op").asText());
        Assert.assertEquals("/rag/usedCitationIds", usedDelta.get("path").asText());
        Assert.assertEquals(1, usedDelta.get("value").size());
        Assert.assertEquals("S1", usedDelta.get("value").get(0).asText());
    }

    @Test
    public void shouldAccumulateCitationsAcrossToolCallsHandleMapPayloadsAndClosedSink() throws Exception {
        RecordingSink sink = new RecordingSink();
        AguiAgentStreamListener listener = new AguiAgentStreamListener(sink, "thread-multi", "run-multi");

        RagCitation s1 = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-1")
                .snippet("Battery is 48V.")
                .build();
        RagCitation s2 = RagCitation.builder()
                .citationId("S2")
                .documentId("doc-2")
                .snippet("Weight is 12kg.")
                .build();

        Map<String, Object> call1Payload = new LinkedHashMap<String, Object>();
        call1Payload.put("call_id", "call-1");
        call1Payload.put("name", "knowledge_search");
        call1Payload.put("arguments", Collections.<String, Object>singletonMap("query", "battery"));
        listener.onEvent(AgentEvent.builder().type(AgentEventType.TOOL_CALL).payload(call1Payload).build());

        Map<String, Object> result1Payload = new LinkedHashMap<String, Object>();
        result1Payload.put("call_id", "call-1");
        result1Payload.put("output", "[S1] Battery is 48V.");
        result1Payload.put("ragResult", RagResult.builder().citations(Collections.singletonList(s1)).build());
        listener.onEvent(AgentEvent.builder().type(AgentEventType.TOOL_RESULT).payload(result1Payload).build());

        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_CALL)
                .payload(AgentToolCall.builder().callId("call-2").name("knowledge_search").arguments("{\"query\":\"weight\"}").build())
                .build());
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.TOOL_RESULT)
                .payload(AgentToolResult.builder()
                        .callId("call-2")
                        .name("knowledge_search")
                        .output("[S2] Weight is 12kg.")
                        .trace(RagResult.builder().citations(Collections.singletonList(s2)).build())
                        .build())
                .build());

        // FINAL_OUTPUT without prior MODEL_RESPONSE deltas should emit TEXT_MESSAGE_* cleanly
        listener.onEvent(AgentEvent.builder()
                .type(AgentEventType.FINAL_OUTPUT)
                .message("Battery is 48V [S1] and weight is 12kg [S2].")
                .build());

        List<JsonNode> events = parseEvents(sink.events);
        Assert.assertEquals(2, listener.getAccumulatedRagResult().getCitations().size());

        JsonNode usedDelta = events.get(events.size() - 2).get("delta").get(0);
        Assert.assertEquals("/rag/usedCitationIds", usedDelta.get("path").asText());
        Assert.assertEquals(2, usedDelta.get("value").size());
        Assert.assertEquals("S1", usedDelta.get("value").get(0).asText());
        Assert.assertEquals("S2", usedDelta.get("value").get(1).asText());

        // Closed sink must be a safe no-op
        RecordingSink closedSink = new RecordingSink();
        closedSink.complete();
        AguiAgentStreamListener closedListener = new AguiAgentStreamListener(closedSink, "thread-closed", "run-closed");
        closedListener.startRun("ignored");
        closedListener.onEvent(AgentEvent.builder().type(AgentEventType.STEP_START).step(Integer.valueOf(0)).build());
        closedListener.finishRun();
        Assert.assertTrue(closedSink.events.isEmpty());
    }

    private static RagResult buildSampleRagResult() {
        RagBoundingBox textBox = RagBoundingBox.builder()
                .page(Integer.valueOf(4))
                .x1(Double.valueOf(0.10d))
                .y1(Double.valueOf(0.20d))
                .x2(Double.valueOf(0.85d))
                .y2(Double.valueOf(0.35d))
                .coordSpace(RagBoundingBox.COORD_NORMALIZED_0_1)
                .build();
        RagMediaRef figureRef = RagMediaRef.builder()
                .assetId("asset-fig-1")
                .kind("image")
                .url("/api/rag/media/asset-fig-1")
                .mimeType("image/png")
                .caption("Figure 2: Thermal Curve")
                .pageNumber(Integer.valueOf(4))
                .build();
        RagCitation citation1 = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-x100")
                .chunkId("chunk-1")
                .sourceName("X100_Manual.pdf")
                .pageNumber(Integer.valueOf(4))
                .bboxes(Collections.singletonList(textBox))
                .mediaRefs(Collections.singletonList(figureRef))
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
        return RagResult.builder()
                .query("Model X100 operating temperature")
                .citations(Arrays.asList(citation1, citation2))
                .mediaRefs(Collections.singletonList(figureRef))
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .build();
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
