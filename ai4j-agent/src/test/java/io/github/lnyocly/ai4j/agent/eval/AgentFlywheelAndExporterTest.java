package io.github.lnyocly.ai4j.agent.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.replay.InMemoryIoCaptureSink;
import io.github.lnyocly.ai4j.agent.replay.IoCaptureAgentListener;
import io.github.lnyocly.ai4j.agent.replay.JsonlIoCaptureSink;
import io.github.lnyocly.ai4j.agent.replay.NodeReplayer;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagResult;
import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AgentFlywheelAndExporterTest {

    @Test
    public void ioCaptureEvalBridgeExtractsModelToolRagCitationsAndSurvivesJsonlRoundTrip() throws Exception {
        InMemoryIoCaptureSink memSink = new InMemoryIoCaptureSink();
        Path jsonlFile = Files.createTempFile("ai4j-eval-capture-", ".jsonl");
        jsonlFile.toFile().deleteOnExit();
        JsonlIoCaptureSink jsonlSink = new JsonlIoCaptureSink(jsonlFile);

        IoCaptureAgentListener memListener = new IoCaptureAgentListener(memSink);
        IoCaptureAgentListener jsonlListener = new IoCaptureAgentListener(jsonlSink);

        AgentPrompt prompt1 = AgentPrompt.builder()
                .model("qwen3-32b")
                .systemPrompt("You are a grounded enterprise assistant.")
                .items(Collections.<Object>singletonList(AgentInputItem.userMessage("What is the warranty period for XR-3000 Pro?")))
                .build();

        RagCitation citation = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-xr3000")
                .chunkId("chunk-9")
                .sourceName("warranty.pdf")
                .pageNumber(Integer.valueOf(3))
                .bboxes(Collections.singletonList(RagBoundingBox.fromNormalized1000(3, 50, 100, 900, 300)))
                .snippet("XR-3000 Pro includes a 36-month hardware warranty.")
                .build();
        RagResult ragSubTrace = RagResult.builder()
                .query("XR-3000 Pro warranty")
                .context("[S1] warranty.pdf / p.3\nXR-3000 Pro includes a 36-month hardware warranty.")
                .citations(Collections.singletonList(citation))
                .build();

        AgentToolCall toolCall = AgentToolCall.builder()
                .callId("call-rag-1")
                .name("knowledge_search")
                .arguments("{\"query\":\"XR-3000 Pro warranty\",\"entity_hint\":\"XR-3000 Pro\"}")
                .build();
        AgentToolResult toolResult = AgentToolResult.builder()
                .callId("call-rag-1")
                .name("knowledge_search")
                .output(ragSubTrace.getContext())
                .ok(Boolean.TRUE)
                .trace(ragSubTrace)
                .build();

        Map<String, Object> usage1 = new HashMap<String, Object>();
        usage1.put("prompt_tokens", Long.valueOf(120L));
        usage1.put("completion_tokens", Long.valueOf(25L));
        Map<String, Object> rawResp1 = Collections.<String, Object>singletonMap("usage", usage1);

        Map<String, Object> usage2 = new HashMap<String, Object>();
        usage2.put("prompt_tokens", Long.valueOf(220L));
        usage2.put("completion_tokens", Long.valueOf(40L));
        Map<String, Object> rawResp2 = Collections.<String, Object>singletonMap("usage", usage2);

        List<AgentEvent> events = Arrays.asList(
                ev("run-warranty-1", AgentEventType.MODEL_REQUEST, 1, prompt1, null),
                ev("run-warranty-1", AgentEventType.MODEL_REASONING, 1, null, "Need to check warranty policy."),
                ev("run-warranty-1", AgentEventType.TOOL_CALL, 1, toolCall, "knowledge_search"),
                ev("run-warranty-1", AgentEventType.TOOL_RESULT, 1, toolResult, ragSubTrace.getContext()),
                ev("run-warranty-1", AgentEventType.MODEL_RESPONSE, 1, rawResp1, null),
                ev("run-warranty-1", AgentEventType.STEP_END, 1, null, null),
                ev("run-warranty-1", AgentEventType.MODEL_REQUEST, 2, prompt1, null),
                ev("run-warranty-1", AgentEventType.MODEL_RESPONSE, 2, rawResp2, "XR-3000 Pro has a 24-month warranty."),
                ev("run-warranty-1", AgentEventType.STEP_END, 2, null, null)
        );
        for (AgentEvent event : events) {
            memListener.onEvent(event);
            jsonlListener.onEvent(event);
        }
        jsonlSink.close();

        Map<String, IoCaptureEvalBridge.EvalFeedback> feedbackMap = new LinkedHashMap<String, IoCaptureEvalBridge.EvalFeedback>();
        feedbackMap.put("run-warranty-1", IoCaptureEvalBridge.EvalFeedback.builder()
                .rating(AgentEvalCase.Rating.CORRECTED)
                .correctedAnswer("XR-3000 Pro includes a 36-month hardware warranty [S1].")
                .failureAttribution("HALLUCINATION")
                .tags(Arrays.asList("warranty", "xr3000"))
                .build());

        IoCaptureEvalBridge bridge = new IoCaptureEvalBridge();
        List<AgentEvalCase> fromMemory = bridge.extract(memSink, feedbackMap);
        List<AgentEvalCase> fromJsonl = bridge.extractFromJsonl(jsonlFile, feedbackMap);

        Assert.assertEquals(1, fromMemory.size());
        Assert.assertEquals(1, fromJsonl.size());

        for (AgentEvalCase evalCase : Arrays.asList(fromMemory.get(0), fromJsonl.get(0))) {
            Assert.assertEquals("run-warranty-1", evalCase.getRunId());
            Assert.assertEquals("qwen3-32b", evalCase.getModelId());
            Assert.assertEquals("You are a grounded enterprise assistant.", evalCase.getSystemPrompt());
            Assert.assertEquals("What is the warranty period for XR-3000 Pro?", evalCase.getUserInput());
            Assert.assertEquals("XR-3000 Pro has a 24-month warranty.", evalCase.getFinalAnswer());
            Assert.assertEquals("Need to check warranty policy.", evalCase.getReasoningText());
            Assert.assertEquals(AgentEvalCase.Rating.CORRECTED, evalCase.getRating());
            Assert.assertEquals("XR-3000 Pro includes a 36-month hardware warranty [S1].", evalCase.getCorrectedAnswer());
            Assert.assertEquals("HALLUCINATION", evalCase.getFailureAttribution());
            Assert.assertEquals(Long.valueOf(340L), evalCase.getTotalInputTokens());
            Assert.assertEquals(Long.valueOf(65L), evalCase.getTotalOutputTokens());
            Assert.assertEquals(1, evalCase.getToolCalls().size());
            Assert.assertEquals("knowledge_search", evalCase.getToolCalls().get(0).getName());
            Assert.assertEquals(1, evalCase.getRetrievedCitations().size());
            Assert.assertEquals("S1", evalCase.getRetrievedCitations().get(0).getCitationId());
            Assert.assertEquals("doc-xr3000", evalCase.getRetrievedCitations().get(0).getDocumentId());
        }
    }

    @Test
    public void agentReplayExperimentRunsSingleVariableAbComparisonViaNodeReplayer() {
        InMemoryIoCaptureSink sink = new InMemoryIoCaptureSink();
        IoCaptureAgentListener listener = new IoCaptureAgentListener(sink);

        AgentPrompt prompt1 = AgentPrompt.builder()
                .model("model-v1")
                .systemPrompt("PROMPT_A")
                .items(Collections.<Object>singletonList(AgentInputItem.userMessage("What is XR-3000 warranty?")))
                .build();
        listener.onEvent(ev("run-1", AgentEventType.MODEL_REQUEST, 1, prompt1, null));
        listener.onEvent(ev("run-1", AgentEventType.MODEL_RESPONSE, 1, "raw-1", "Maybe 12 months."));
        listener.onEvent(ev("run-1", AgentEventType.STEP_END, 1, null, null));

        AgentPrompt prompt2 = AgentPrompt.builder()
                .model("model-v1")
                .systemPrompt("PROMPT_A")
                .items(Collections.<Object>singletonList(AgentInputItem.userMessage("What is Gold SLA?")))
                .build();
        listener.onEvent(ev("run-2", AgentEventType.MODEL_REQUEST, 1, prompt2, null));
        listener.onEvent(ev("run-2", AgentEventType.MODEL_RESPONSE, 1, "raw-2", "Gold SLA is 15 minutes."));
        listener.onEvent(ev("run-2", AgentEventType.STEP_END, 1, null, null));

        Map<String, IoCaptureEvalBridge.EvalFeedback> feedback = new HashMap<String, IoCaptureEvalBridge.EvalFeedback>();
        feedback.put("run-1", IoCaptureEvalBridge.EvalFeedback.builder()
                .rating(AgentEvalCase.Rating.CORRECTED)
                .correctedAnswer("XR-3000 warranty is 36 months.")
                .build());
        feedback.put("run-2", IoCaptureEvalBridge.EvalFeedback.builder()
                .rating(AgentEvalCase.Rating.THUMBS_UP)
                .referenceAnswer("Gold SLA is 15 minutes.")
                .build());

        List<AgentEvalCase> cases = new IoCaptureEvalBridge().extract(sink, feedback);

        // Prompt-aware stub model: PROMPT_B answers case 1 accurately and uses fewer tokens
        AgentModelClient abModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                boolean isB = "PROMPT_B".equals(prompt.getSystemPrompt());
                String itemsJson = AgentJson.toJson(prompt.getItems());
                if (itemsJson.contains("XR-3000")) {
                    return AgentModelResult.builder()
                            .outputText(isB ? "XR-3000 warranty is 36 months." : "Maybe 12 months.")
                            .inputTokens(Long.valueOf(isB ? 90L : 120L))
                            .outputTokens(Long.valueOf(isB ? 15L : 30L))
                            .build();
                }
                return AgentModelResult.builder()
                        .outputText("Gold SLA is 15 minutes.")
                        .inputTokens(Long.valueOf(isB ? 80L : 100L))
                        .outputTokens(Long.valueOf(10L))
                        .build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener streamListener) {
                return create(prompt);
            }
        };

        NodeReplayer replayer = new NodeReplayer();
        AgentReplayExperiment experiment = AgentReplayExperiment.builder()
                .experimentName("system-prompt-v1-vs-v2")
                .baseline("prompt-A", AgentReplayExperiment.modelReplayRunner(
                        replayer, abModel, p -> p.toBuilder().systemPrompt("PROMPT_A").build()))
                .candidate("prompt-B", AgentReplayExperiment.modelReplayRunner(
                        replayer, abModel, p -> p.toBuilder().systemPrompt("PROMPT_B").build()))
                .build();

        AgentReplayComparisonReport report = experiment.run(cases);
        Assert.assertEquals("system-prompt-v1-vs-v2", report.getExperimentName());
        Assert.assertEquals(2, report.getTotalCases());
        Assert.assertEquals(1, report.getImprovedCount());
        Assert.assertEquals(0, report.getRegressedCount());
        Assert.assertEquals(1, report.getUnchangedCount());
        Assert.assertTrue("Candidate average score should improve", report.getScoreDelta() > 0.0d);
        Assert.assertTrue("Candidate should use fewer total tokens", report.getTokenDelta() < 0L);
        Assert.assertEquals(260L, report.getTotalBaselineTokens());
        Assert.assertEquals(195L, report.getTotalCandidateTokens());
        Assert.assertEquals(-65L, report.getTokenDelta());
    }

    @Test
    public void sftDpoExporterProducesValidOpenAiSftShareGptSftAndDpoJsonl() throws Exception {
        AgentEvalCase.CapturedToolCall ragCall = AgentEvalCase.CapturedToolCall.builder()
                .callId("call_1")
                .name("knowledge_search")
                .arguments("{\"query\":\"refund window\"}")
                .output("[S1] policy.pdf\nRefund window is 30 days.")
                .ok(Boolean.TRUE)
                .build();

        AgentEvalCase correctedCase = AgentEvalCase.builder()
                .caseId("c1")
                .runId("r1")
                .systemPrompt("Cite sources.")
                .userInput("What is the refund window?")
                .toolCalls(Collections.singletonList(ragCall))
                .finalAnswer("Refund window is 7 days.")
                .rating(AgentEvalCase.Rating.CORRECTED)
                .correctedAnswer("Refund window is 30 days [S1].")
                .build();

        AgentEvalCase thumbsUpCase = AgentEvalCase.builder()
                .caseId("c2")
                .runId("r2")
                .systemPrompt("Cite sources.")
                .userInput("How do I reset my MFA?")
                .finalAnswer("Open Security Settings -> MFA -> Reset [S1].")
                .rating(AgentEvalCase.Rating.THUMBS_UP)
                .build();

        AgentEvalCase thumbsDownPair = AgentEvalCase.builder()
                .caseId("c3")
                .runId("r3")
                .systemPrompt("Cite sources.")
                .userInput("How do I reset my MFA?")
                .finalAnswer("Just email anyone on Slack.")
                .rating(AgentEvalCase.Rating.THUMBS_DOWN)
                .build();

        List<AgentEvalCase> cases = Arrays.asList(correctedCase, thumbsUpCase, thumbsDownPair);
        SftDpoExporter exporter = new SftDpoExporter();

        // 1. OpenAI Chat SFT JSONL
        Path openAiFile = Files.createTempFile("ai4j-sft-openai-", ".jsonl");
        openAiFile.toFile().deleteOnExit();
        int openAiCount = exporter.exportOpenAiSft(cases, openAiFile);
        Assert.assertEquals("THUMBS_DOWN without correction must be excluded from SFT", 2, openAiCount);
        List<String> openAiLines = Files.readAllLines(openAiFile, StandardCharsets.UTF_8);
        Assert.assertEquals(2, openAiLines.size());

        ObjectNode line0 = AgentJson.parseObjectStrictOrNull(openAiLines.get(0));
        ArrayNode messages0 = AgentJson.arrayField(line0, "messages");
        Assert.assertNotNull(messages0);
        // system + user + assistant(tool_calls) + tool + assistant(correctedAnswer)
        Assert.assertEquals(5, messages0.size());
        Assert.assertEquals("system", messages0.get(0).get("role").asText());
        Assert.assertEquals("user", messages0.get(1).get("role").asText());
        Assert.assertEquals("assistant", messages0.get(2).get("role").asText());
        Assert.assertTrue(messages0.get(2).get("tool_calls").isArray());
        Assert.assertEquals("tool", messages0.get(3).get("role").asText());
        Assert.assertEquals("Refund window is 30 days [S1].", messages0.get(4).get("content").asText());

        // 2. ShareGPT SFT JSONL
        String shareGpt = exporter.exportShareGptSftToString(cases);
        String[] sgLines = shareGpt.trim().split("\n");
        Assert.assertEquals(2, sgLines.length);
        ObjectNode sg0 = AgentJson.parseObjectStrictOrNull(sgLines[0]);
        ArrayNode conv0 = AgentJson.arrayField(sg0, "conversations");
        Assert.assertEquals(5, conv0.size());
        Assert.assertEquals("system", conv0.get(0).get("from").asText());
        Assert.assertEquals("human", conv0.get(1).get("from").asText());
        Assert.assertEquals("function_call", conv0.get(2).get("from").asText());
        Assert.assertEquals("observation", conv0.get(3).get("from").asText());
        Assert.assertEquals("gpt", conv0.get(4).get("from").asText());
        Assert.assertEquals("Refund window is 30 days [S1].", conv0.get(4).get("value").asText());

        // 3. DPO JSONL (both corrected single-case AND thumbs-up/thumbs-down pair)
        Path dpoFile = Files.createTempFile("ai4j-dpo-", ".jsonl");
        dpoFile.toFile().deleteOnExit();
        int dpoCount = exporter.exportDpo(cases, dpoFile);
        Assert.assertEquals(2, dpoCount);
        List<String> dpoLines = Files.readAllLines(dpoFile, StandardCharsets.UTF_8);
        Assert.assertEquals(2, dpoLines.size());

        JsonNode dpo0 = AgentJson.parseObjectStrictOrNull(dpoLines.get(0));
        Assert.assertEquals("What is the refund window?", dpo0.get("prompt").asText());
        Assert.assertEquals("Refund window is 30 days [S1].", dpo0.get("chosen").asText());
        Assert.assertEquals("Refund window is 7 days.", dpo0.get("rejected").asText());

        JsonNode dpo1 = AgentJson.parseObjectStrictOrNull(dpoLines.get(1));
        Assert.assertEquals("How do I reset my MFA?", dpo1.get("prompt").asText());
        Assert.assertEquals("Open Security Settings -> MFA -> Reset [S1].", dpo1.get("chosen").asText());
        Assert.assertEquals("Just email anyone on Slack.", dpo1.get("rejected").asText());
    }

    @Test
    public void ioCaptureEvalBridgeCapturesLatestTurnUserInputInMultiTurnConversation() {
        List<Object> multiTurnItems = new ArrayList<Object>();
        multiTurnItems.add(AgentInputItem.userMessage("Turn 1: What is the refund window?"));
        Map<String, Object> turn1Assistant = new LinkedHashMap<String, Object>();
        turn1Assistant.put("role", "assistant");
        turn1Assistant.put("content", "Refund window is 30 days.");
        multiTurnItems.add(turn1Assistant);
        multiTurnItems.add(AgentInputItem.userMessage("Turn 2: What about enterprise annual contracts?"));

        AgentPrompt turn2Prompt = AgentPrompt.builder()
                .model("gpt-4o-mini")
                .systemPrompt("Cite sources.")
                .items(multiTurnItems)
                .build();

        InMemoryIoCaptureSink sink = new InMemoryIoCaptureSink();
        IoCaptureAgentListener capture = new IoCaptureAgentListener(sink);
        capture.onEvent(ev("run-turn-2", AgentEventType.MODEL_REQUEST, 1, turn2Prompt, null));
        capture.onEvent(ev("run-turn-2", AgentEventType.MODEL_RESPONSE, 1,
                Collections.<String, Object>emptyMap(),
                "Enterprise annual contracts have a 60-day notice period."));
        capture.onEvent(ev("run-turn-2", AgentEventType.STEP_END, 1, null, null));

        List<AgentEvalCase> evalCases = new IoCaptureEvalBridge().extract(sink);
        Assert.assertEquals(1, evalCases.size());
        AgentEvalCase evalCase = evalCases.get(0);
        Assert.assertEquals("Turn 2: What about enterprise annual contracts?", evalCase.getUserInput());
        Assert.assertEquals("Enterprise annual contracts have a 60-day notice period.", evalCase.getFinalAnswer());
    }

    private static AgentEvent ev(String runId, AgentEventType type, int step, Object payload, String message) {
        return AgentEvent.builder()
                .eventId("evt-" + runId + "-" + step + "-" + type)
                .runId(runId)
                .sessionId("sess-eval")
                .turnId("turn-1")
                .type(type)
                .step(step)
                .message(message)
                .payload(payload)
                .build();
    }
}
