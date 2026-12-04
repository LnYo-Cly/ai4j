package io.github.lnyocly.ai4j.agent.eval;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.replay.IoCaptureSink;
import io.github.lnyocly.ai4j.agent.replay.JsonlIoCaptureSink;
import io.github.lnyocly.ai4j.agent.replay.NodeIoRecord;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bridges captured {@link NodeIoRecord} traces (from {@link IoCaptureSink} or a JSONL capture file)
 * plus optional human/automated feedback into structured {@link AgentEvalCase} instances, extracting
 * MODEL turns, TOOL calls (including {@link RagResult} sub-trace citations), and token/latency stats.
 */
public class IoCaptureEvalBridge {

    public List<AgentEvalCase> extract(IoCaptureSink sink) {
        return extract(sink, null);
    }

    public List<AgentEvalCase> extract(IoCaptureSink sink, Map<String, EvalFeedback> feedbackByRunId) {
        if (sink == null) {
            return Collections.emptyList();
        }
        return extract(sink.records(), feedbackByRunId);
    }

    public List<AgentEvalCase> extractFromJsonl(Path jsonlPath) {
        return extractFromJsonl(jsonlPath, null);
    }

    public List<AgentEvalCase> extractFromJsonl(Path jsonlPath, Map<String, EvalFeedback> feedbackByRunId) {
        if (jsonlPath == null) {
            return Collections.emptyList();
        }
        return extract(JsonlIoCaptureSink.load(jsonlPath), feedbackByRunId);
    }

    public List<AgentEvalCase> extract(List<NodeIoRecord> records) {
        return extract(records, null);
    }

    public List<AgentEvalCase> extract(List<NodeIoRecord> records, Map<String, EvalFeedback> feedbackByRunId) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }

        Map<String, List<NodeIoRecord>> grouped = new LinkedHashMap<String, List<NodeIoRecord>>();
        int syntheticCounter = 1;
        for (NodeIoRecord record : records) {
            if (record == null) {
                continue;
            }
            String runKey = resolveRunKey(record, syntheticCounter);
            if (isBlank(record.getRunId()) && isBlank(record.getTurnId())) {
                syntheticCounter++;
            }
            List<NodeIoRecord> bucket = grouped.get(runKey);
            if (bucket == null) {
                bucket = new ArrayList<NodeIoRecord>();
                grouped.put(runKey, bucket);
            }
            bucket.add(record);
        }

        List<AgentEvalCase> cases = new ArrayList<AgentEvalCase>(grouped.size());
        int caseIndex = 1;
        for (Map.Entry<String, List<NodeIoRecord>> entry : grouped.entrySet()) {
            String runKey = entry.getKey();
            List<NodeIoRecord> runRecords = new ArrayList<NodeIoRecord>(entry.getValue());
            Collections.sort(runRecords, new Comparator<NodeIoRecord>() {
                @Override
                public int compare(NodeIoRecord a, NodeIoRecord b) {
                    int cmp = Long.compare(a.getStartedAtEpochMs(), b.getStartedAtEpochMs());
                    if (cmp != 0) {
                        return cmp;
                    }
                    int sa = a.getStep() == null ? Integer.MAX_VALUE : a.getStep().intValue();
                    int sb = b.getStep() == null ? Integer.MAX_VALUE : b.getStep().intValue();
                    return Integer.compare(sa, sb);
                }
            });

            String caseId = "case-" + caseIndex;
            EvalFeedback feedback = resolveFeedback(feedbackByRunId, runKey, caseId);
            cases.add(buildCase(caseId, runKey, runRecords, feedback));
            caseIndex++;
        }
        return cases;
    }

    private static AgentEvalCase buildCase(String caseId,
                                           String runKey,
                                           List<NodeIoRecord> runRecords,
                                           EvalFeedback feedback) {
        String runId = runKey;
        String sessionId = null;
        String modelId = null;
        String systemPrompt = null;
        String userInput = null;
        String finalAnswer = null;
        StringBuilder reasoningBuilder = new StringBuilder();
        long inputTokens = 0L;
        long outputTokens = 0L;
        long totalLatencyMs = 0L;
        boolean sawInputTokens = false;
        boolean sawOutputTokens = false;

        List<AgentEvalCase.CapturedToolCall> toolCalls = new ArrayList<AgentEvalCase.CapturedToolCall>();
        List<RagCitation> citations = new ArrayList<RagCitation>();
        Set<String> seenCitationKeys = new LinkedHashSet<String>();

        for (NodeIoRecord record : runRecords) {
            if (record == null) {
                continue;
            }
            if (!isBlank(record.getRunId())) {
                runId = record.getRunId();
            }
            if (sessionId == null && !isBlank(record.getSessionId())) {
                sessionId = record.getSessionId();
            }
            totalLatencyMs += record.getDurationMs();

            if (record.getNodeType() == NodeIoRecord.NodeType.MODEL) {
                if (modelId == null && !isBlank(record.getModelId())) {
                    modelId = record.getModelId();
                }
                if (systemPrompt == null) {
                    systemPrompt = extractSystemPrompt(record.getInputs());
                }
                if (userInput == null) {
                    userInput = extractUserInput(record.getInputs());
                }
                if (modelId == null) {
                    modelId = extractModelId(record.getInputs());
                }
                String stepAnswer = extractModelOutputText(record);
                if (!isBlank(stepAnswer)) {
                    finalAnswer = stepAnswer;
                }
                if (!isBlank(record.getReasoningText())) {
                    if (reasoningBuilder.length() > 0) {
                        reasoningBuilder.append('\n');
                    }
                    reasoningBuilder.append(record.getReasoningText());
                }
                if (record.getInputTokens() != null) {
                    inputTokens += record.getInputTokens().longValue();
                    sawInputTokens = true;
                }
                if (record.getOutputTokens() != null) {
                    outputTokens += record.getOutputTokens().longValue();
                    sawOutputTokens = true;
                }
            } else if (record.getNodeType() == NodeIoRecord.NodeType.TOOL) {
                AgentEvalCase.CapturedToolCall toolCall = extractToolCall(record);
                if (toolCall != null) {
                    toolCalls.add(toolCall);
                    extractCitationsFromTrace(toolCall.getTrace(), citations, seenCitationKeys);
                }
            }
        }

        AgentEvalCase.AgentEvalCaseBuilder builder = AgentEvalCase.builder()
                .caseId(caseId)
                .runId(runId)
                .sessionId(sessionId)
                .modelId(modelId)
                .userInput(userInput)
                .systemPrompt(systemPrompt)
                .toolCalls(toolCalls)
                .retrievedCitations(citations)
                .finalAnswer(finalAnswer)
                .reasoningText(reasoningBuilder.length() == 0 ? null : reasoningBuilder.toString())
                .totalInputTokens(sawInputTokens ? Long.valueOf(inputTokens) : Long.valueOf(0L))
                .totalOutputTokens(sawOutputTokens ? Long.valueOf(outputTokens) : Long.valueOf(0L))
                .totalLatencyMs(Long.valueOf(totalLatencyMs))
                .capturedRecords(new ArrayList<NodeIoRecord>(runRecords));

        if (feedback != null) {
            builder.rating(feedback.getRating())
                    .referenceAnswer(feedback.getReferenceAnswer())
                    .correctedAnswer(feedback.getCorrectedAnswer())
                    .failureAttribution(feedback.getFailureAttribution())
                    .tags(feedback.getTags() == null ? Collections.<String>emptyList() : new ArrayList<String>(feedback.getTags()))
                    .metadata(feedback.getMetadata() == null
                            ? Collections.<String, Object>emptyMap()
                            : new LinkedHashMap<String, Object>(feedback.getMetadata()));
        }

        return builder.build();
    }

    private static AgentEvalCase.CapturedToolCall extractToolCall(NodeIoRecord record) {
        String callId = null;
        String name = null;
        String arguments = null;
        String output = null;
        Boolean ok = null;
        String error = null;
        Object trace = null;

        Object inObj = record.getInputs();
        if (inObj instanceof AgentToolCall) {
            AgentToolCall call = (AgentToolCall) inObj;
            callId = call.getCallId();
            name = call.getName();
            arguments = call.getArguments();
        } else if (inObj instanceof Map) {
            Map<?, ?> inMap = (Map<?, ?>) inObj;
            callId = stringValue(inMap.get("callId"));
            name = stringValue(inMap.get("name"));
            arguments = stringValue(inMap.get("arguments"));
        }

        Object outObj = record.getOutputs();
        if (outObj instanceof AgentToolResult) {
            AgentToolResult res = (AgentToolResult) outObj;
            if (isBlank(callId)) {
                callId = res.getCallId();
            }
            if (isBlank(name)) {
                name = res.getName();
            }
            output = res.getOutput();
            ok = res.getOk() != null ? res.getOk() : Boolean.valueOf(!res.isFailed());
            error = res.getError();
            trace = res.getTrace();
        } else if (outObj instanceof Map) {
            Map<?, ?> outMap = (Map<?, ?>) outObj;
            if (isBlank(callId)) {
                callId = stringValue(outMap.get("callId"));
            }
            if (isBlank(name)) {
                name = stringValue(outMap.get("name"));
            }
            output = stringValue(outMap.get("output"));
            Object okVal = outMap.get("ok");
            if (okVal instanceof Boolean) {
                ok = (Boolean) okVal;
            }
            error = stringValue(outMap.get("error"));
            trace = outMap.get("trace");
        } else if (outObj instanceof String) {
            output = (String) outObj;
        }

        if (isBlank(name) && isBlank(output) && trace == null) {
            return null;
        }

        return AgentEvalCase.CapturedToolCall.builder()
                .callId(callId)
                .name(name)
                .arguments(arguments)
                .output(output)
                .ok(ok)
                .error(error)
                .durationMs(Long.valueOf(record.getDurationMs()))
                .trace(trace)
                .build();
    }

    private static void extractCitationsFromTrace(Object trace,
                                                  List<RagCitation> target,
                                                  Set<String> seenKeys) {
        if (trace == null) {
            return;
        }
        if (trace instanceof RagResult) {
            RagResult ragResult = (RagResult) trace;
            List<RagCitation> list = ragResult.getCitations();
            if (list == null || list.isEmpty()) {
                list = ragResult.getSources();
            }
            addCitations(list, target, seenKeys);
            return;
        }
        if (trace instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) trace;
            Object rawCitations = map.get("citations");
            if (!(rawCitations instanceof Collection) || ((Collection<?>) rawCitations).isEmpty()) {
                rawCitations = map.get("sources");
            }
            if (rawCitations instanceof Collection) {
                for (Object item : (Collection<?>) rawCitations) {
                    if (item instanceof RagCitation) {
                        addCitation((RagCitation) item, target, seenKeys);
                    } else if (item != null) {
                        JsonNode node = AgentJson.valueToTree(item);
                        if (node != null && node.isObject()) {
                            RagCitation converted = AgentJson.treeToValue(node, RagCitation.class);
                            addCitation(converted, target, seenKeys);
                        }
                    }
                }
            }
        }
    }

    private static void addCitations(List<RagCitation> list, List<RagCitation> target, Set<String> seenKeys) {
        if (list == null || list.isEmpty()) {
            return;
        }
        for (RagCitation citation : list) {
            addCitation(citation, target, seenKeys);
        }
    }

    private static void addCitation(RagCitation citation, List<RagCitation> target, Set<String> seenKeys) {
        if (citation == null) {
            return;
        }
        String key = safe(citation.getCitationId()) + "|" + safe(citation.getDocumentId()) + "|" + safe(citation.getChunkId());
        if (seenKeys.add(key)) {
            target.add(citation);
        }
    }

    private static String extractSystemPrompt(Object inputs) {
        if (inputs instanceof AgentPrompt) {
            AgentPrompt prompt = (AgentPrompt) inputs;
            if (!isBlank(prompt.getSystemPrompt())) {
                return prompt.getSystemPrompt();
            }
            if (!isBlank(prompt.getInstructions())) {
                return prompt.getInstructions();
            }
            return extractMessageByRole(prompt.getItems(), "system", false);
        }
        if (inputs instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) inputs;
            String sp = stringValue(map.get("systemPrompt"));
            if (!isBlank(sp)) {
                return sp;
            }
            String inst = stringValue(map.get("instructions"));
            if (!isBlank(inst)) {
                return inst;
            }
            Object items = map.get("items");
            if (items instanceof List) {
                return extractMessageByRole((List<?>) items, "system", false);
            }
        }
        return null;
    }

    private static String extractUserInput(Object inputs) {
        if (inputs instanceof AgentPrompt) {
            return extractMessageByRole(((AgentPrompt) inputs).getItems(), "user", true);
        }
        if (inputs instanceof Map) {
            Object items = ((Map<?, ?>) inputs).get("items");
            if (items instanceof List) {
                return extractMessageByRole((List<?>) items, "user", true);
            }
            String text = stringValue(((Map<?, ?>) inputs).get("user"));
            if (!isBlank(text)) {
                return text;
            }
        }
        if (inputs instanceof String && !isBlank((String) inputs)) {
            return (String) inputs;
        }
        return null;
    }

    private static String extractModelId(Object inputs) {
        if (inputs instanceof AgentPrompt) {
            return ((AgentPrompt) inputs).getModel();
        }
        if (inputs instanceof Map) {
            return stringValue(((Map<?, ?>) inputs).get("model"));
        }
        return null;
    }

    private static String extractMessageByRole(List<?> items, String targetRole, boolean latest) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        int start = latest ? items.size() - 1 : 0;
        int end = latest ? -1 : items.size();
        int step = latest ? -1 : 1;
        for (int i = start; i != end; i += step) {
            Object item = items.get(i);
            if (item instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) item;
                if (targetRole.equals(map.get("role"))) {
                    String text = extractContentText(map.get("content"));
                    if (!isBlank(text)) {
                        return text;
                    }
                }
            }
        }
        return null;
    }

    private static String extractContentText(Object content) {
        if (content == null) {
            return null;
        }
        if (content instanceof String) {
            return (String) content;
        }
        if (content instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object part : (List<?>) content) {
                String text = null;
                if (part instanceof String) {
                    text = (String) part;
                } else if (part instanceof Map) {
                    text = stringValue(((Map<?, ?>) part).get("text"));
                }
                if (!isBlank(text)) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(text);
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return null;
    }

    private static String extractModelOutputText(NodeIoRecord record) {
        if (!isBlank(record.getOutputText())) {
            return record.getOutputText();
        }
        Object outputs = record.getOutputs();
        if (outputs instanceof String) {
            return (String) outputs;
        }
        if (outputs instanceof Map) {
            Map<?, ?> outMap = (Map<?, ?>) outputs;
            String direct = stringValue(outMap.get("outputText"));
            if (!isBlank(direct)) {
                return direct;
            }
            String text = stringValue(outMap.get("text"));
            if (!isBlank(text)) {
                return text;
            }
        }
        return null;
    }

    private static String resolveRunKey(NodeIoRecord record, int syntheticCounter) {
        if (!isBlank(record.getRunId())) {
            return record.getRunId().trim();
        }
        if (!isBlank(record.getTurnId())) {
            return record.getTurnId().trim();
        }
        return "run-" + syntheticCounter;
    }

    private static EvalFeedback resolveFeedback(Map<String, EvalFeedback> feedbackByRunId,
                                                String runKey,
                                                String caseId) {
        if (feedbackByRunId == null || feedbackByRunId.isEmpty()) {
            return null;
        }
        EvalFeedback found = feedbackByRunId.get(runKey);
        if (found != null) {
            return found;
        }
        return feedbackByRunId.get(caseId);
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalFeedback {
        private AgentEvalCase.Rating rating;
        private String referenceAnswer;
        private String correctedAnswer;
        private String failureAttribution;
        private List<String> tags;
        private Map<String, Object> metadata;
    }
}
