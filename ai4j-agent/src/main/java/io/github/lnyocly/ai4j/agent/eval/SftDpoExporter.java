package io.github.lnyocly.ai4j.agent.eval;

import io.github.lnyocly.ai4j.agent.util.AgentJson;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Exports evaluated {@link AgentEvalCase} collections into standard fine-tuning JSONL datasets:
 * <ul>
 *   <li><b>OpenAI Chat SFT JSONL</b>: {@code {"messages":[...]}}</li>
 *   <li><b>ShareGPT SFT JSONL</b>: {@code {"conversations":[...]}}</li>
 *   <li><b>DPO JSONL</b>: {@code {"prompt":..., "chosen":..., "rejected":...}}</li>
 * </ul>
 */
public class SftDpoExporter {

    private final boolean includeToolTrajectory;
    private final boolean includeUnratedInSft;

    public SftDpoExporter() {
        this(true, false);
    }

    public SftDpoExporter(boolean includeToolTrajectory, boolean includeUnratedInSft) {
        this.includeToolTrajectory = includeToolTrajectory;
        this.includeUnratedInSft = includeUnratedInSft;
    }

    public int exportOpenAiSft(List<AgentEvalCase> cases, Path outputPath) throws IOException {
        ensureParentDirectories(outputPath);
        try (BufferedWriter writer = Files.newBufferedWriter(
                outputPath,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            return exportOpenAiSft(cases, writer);
        }
    }

    public String exportOpenAiSftToString(List<AgentEvalCase> cases) throws IOException {
        StringWriter writer = new StringWriter();
        exportOpenAiSft(cases, writer);
        return writer.toString();
    }

    public int exportOpenAiSft(List<AgentEvalCase> cases, Writer writer) throws IOException {
        if (cases == null || cases.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (AgentEvalCase evalCase : cases) {
            String targetAnswer = resolvePositiveAnswer(evalCase);
            if (targetAnswer == null || isBlank(evalCase.getUserInput())) {
                continue;
            }
            List<Map<String, Object>> messages = new ArrayList<Map<String, Object>>();
            if (!isBlank(evalCase.getSystemPrompt())) {
                messages.add(openAiMessage("system", evalCase.getSystemPrompt()));
            }
            messages.add(openAiMessage("user", evalCase.getUserInput()));

            if (includeToolTrajectory && evalCase.getToolCalls() != null && !evalCase.getToolCalls().isEmpty()) {
                List<Map<String, Object>> serializedCalls = new ArrayList<Map<String, Object>>();
                List<Map<String, Object>> toolOutputs = new ArrayList<Map<String, Object>>();
                int idx = 1;
                for (AgentEvalCase.CapturedToolCall tc : evalCase.getToolCalls()) {
                    if (tc == null || isBlank(tc.getName())) {
                        continue;
                    }
                    String callId = isBlank(tc.getCallId()) ? ("call_" + idx) : tc.getCallId();
                    Map<String, Object> fn = new LinkedHashMap<String, Object>();
                    fn.put("name", tc.getName());
                    fn.put("arguments", tc.getArguments() == null ? "{}" : tc.getArguments());

                    Map<String, Object> callObj = new LinkedHashMap<String, Object>();
                    callObj.put("id", callId);
                    callObj.put("type", "function");
                    callObj.put("function", fn);
                    serializedCalls.add(callObj);

                    Map<String, Object> toolMsg = new LinkedHashMap<String, Object>();
                    toolMsg.put("role", "tool");
                    toolMsg.put("tool_call_id", callId);
                    toolMsg.put("name", tc.getName());
                    toolMsg.put("content", tc.getOutput() == null ? "" : tc.getOutput());
                    toolOutputs.add(toolMsg);
                    idx++;
                }
                if (!serializedCalls.isEmpty()) {
                    Map<String, Object> assistantCallMsg = new LinkedHashMap<String, Object>();
                    assistantCallMsg.put("role", "assistant");
                    assistantCallMsg.put("content", null);
                    assistantCallMsg.put("tool_calls", serializedCalls);
                    messages.add(assistantCallMsg);
                    messages.addAll(toolOutputs);
                }
            }

            messages.add(openAiMessage("assistant", targetAnswer));

            Map<String, Object> lineObj = Collections.<String, Object>singletonMap("messages", messages);
            writer.write(AgentJson.toJson(lineObj));
            writer.write('\n');
            count++;
        }
        writer.flush();
        return count;
    }

    public int exportShareGptSft(List<AgentEvalCase> cases, Path outputPath) throws IOException {
        ensureParentDirectories(outputPath);
        try (BufferedWriter writer = Files.newBufferedWriter(
                outputPath,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            return exportShareGptSft(cases, writer);
        }
    }

    public String exportShareGptSftToString(List<AgentEvalCase> cases) throws IOException {
        StringWriter writer = new StringWriter();
        exportShareGptSft(cases, writer);
        return writer.toString();
    }

    public int exportShareGptSft(List<AgentEvalCase> cases, Writer writer) throws IOException {
        if (cases == null || cases.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (AgentEvalCase evalCase : cases) {
            String targetAnswer = resolvePositiveAnswer(evalCase);
            if (targetAnswer == null || isBlank(evalCase.getUserInput())) {
                continue;
            }
            List<Map<String, Object>> conversations = new ArrayList<Map<String, Object>>();
            if (!isBlank(evalCase.getSystemPrompt())) {
                conversations.add(shareGptTurn("system", evalCase.getSystemPrompt()));
            }
            conversations.add(shareGptTurn("human", evalCase.getUserInput()));

            if (includeToolTrajectory && evalCase.getToolCalls() != null && !evalCase.getToolCalls().isEmpty()) {
                for (AgentEvalCase.CapturedToolCall tc : evalCase.getToolCalls()) {
                    if (tc == null || isBlank(tc.getName())) {
                        continue;
                    }
                    Map<String, Object> fnCall = new LinkedHashMap<String, Object>();
                    fnCall.put("name", tc.getName());
                    fnCall.put("arguments", tc.getArguments() == null ? "{}" : tc.getArguments());
                    conversations.add(shareGptTurn("function_call", AgentJson.toJson(fnCall)));
                    conversations.add(shareGptTurn("observation", tc.getOutput() == null ? "" : tc.getOutput()));
                }
            }

            conversations.add(shareGptTurn("gpt", targetAnswer));

            Map<String, Object> lineObj = Collections.<String, Object>singletonMap("conversations", conversations);
            writer.write(AgentJson.toJson(lineObj));
            writer.write('\n');
            count++;
        }
        writer.flush();
        return count;
    }

    public int exportDpo(List<AgentEvalCase> cases, Path outputPath) throws IOException {
        ensureParentDirectories(outputPath);
        try (BufferedWriter writer = Files.newBufferedWriter(
                outputPath,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            return exportDpo(cases, writer);
        }
    }

    public String exportDpoToString(List<AgentEvalCase> cases) throws IOException {
        StringWriter writer = new StringWriter();
        exportDpo(cases, writer);
        return writer.toString();
    }

    public int exportDpo(List<AgentEvalCase> cases, Writer writer) throws IOException {
        if (cases == null || cases.isEmpty()) {
            return 0;
        }
        int count = 0;
        Set<String> emittedKeys = new LinkedHashSet<String>();
        Map<String, List<AgentEvalCase>> positiveByPrompt = new LinkedHashMap<String, List<AgentEvalCase>>();
        Map<String, List<AgentEvalCase>> negativeByPrompt = new LinkedHashMap<String, List<AgentEvalCase>>();

        for (AgentEvalCase evalCase : cases) {
            if (evalCase == null || isBlank(evalCase.getUserInput())) {
                continue;
            }
            // Source 1: direct human correction on a single case (chosen=correctedAnswer, rejected=finalAnswer)
            if (!isBlank(evalCase.getCorrectedAnswer())
                    && !isBlank(evalCase.getFinalAnswer())
                    && !evalCase.getCorrectedAnswer().trim().equals(evalCase.getFinalAnswer().trim())) {
                if (writeDpoLine(writer, evalCase.getSystemPrompt(), evalCase.getUserInput(),
                        evalCase.getCorrectedAnswer().trim(), evalCase.getFinalAnswer().trim(), emittedKeys)) {
                    count++;
                }
            }

            String pairKey = resolvePairKey(evalCase);
            if (evalCase.getRating() == AgentEvalCase.Rating.THUMBS_UP
                    || evalCase.getRating() == AgentEvalCase.Rating.CORRECTED) {
                List<AgentEvalCase> list = positiveByPrompt.get(pairKey);
                if (list == null) {
                    list = new ArrayList<AgentEvalCase>();
                    positiveByPrompt.put(pairKey, list);
                }
                list.add(evalCase);
            } else if (evalCase.getRating() == AgentEvalCase.Rating.THUMBS_DOWN) {
                List<AgentEvalCase> list = negativeByPrompt.get(pairKey);
                if (list == null) {
                    list = new ArrayList<AgentEvalCase>();
                    negativeByPrompt.put(pairKey, list);
                }
                list.add(evalCase);
            }
        }

        // Source 2: cross-case pairing of THUMBS_UP / CORRECTED vs THUMBS_DOWN for the same prompt
        for (Map.Entry<String, List<AgentEvalCase>> entry : positiveByPrompt.entrySet()) {
            List<AgentEvalCase> negatives = negativeByPrompt.get(entry.getKey());
            if (negatives == null || negatives.isEmpty()) {
                continue;
            }
            for (AgentEvalCase pos : entry.getValue()) {
                String chosen = resolvePositiveAnswer(pos);
                if (isBlank(chosen)) {
                    continue;
                }
                for (AgentEvalCase neg : negatives) {
                    String rejected = neg.getFinalAnswer();
                    if (isBlank(rejected) || chosen.trim().equals(rejected.trim())) {
                        continue;
                    }
                    String sysPrompt = !isBlank(pos.getSystemPrompt()) ? pos.getSystemPrompt() : neg.getSystemPrompt();
                    if (writeDpoLine(writer, sysPrompt, pos.getUserInput(), chosen.trim(), rejected.trim(), emittedKeys)) {
                        count++;
                    }
                }
            }
        }

        writer.flush();
        return count;
    }

    private boolean writeDpoLine(Writer writer,
                                 String systemPrompt,
                                 String userInput,
                                 String chosen,
                                 String rejected,
                                 Set<String> emittedKeys) throws IOException {
        String dedupKey = safe(systemPrompt) + "\u0000" + userInput.trim() + "\u0000" + chosen + "\u0000" + rejected;
        if (!emittedKeys.add(dedupKey)) {
            return false;
        }
        Map<String, Object> record = new LinkedHashMap<String, Object>();
        if (!isBlank(systemPrompt)) {
            record.put("system", systemPrompt);
        }
        record.put("prompt", userInput);
        record.put("chosen", chosen);
        record.put("rejected", rejected);
        writer.write(AgentJson.toJson(record));
        writer.write('\n');
        return true;
    }

    private String resolvePositiveAnswer(AgentEvalCase evalCase) {
        if (evalCase == null) {
            return null;
        }
        if (!isBlank(evalCase.getCorrectedAnswer())) {
            return evalCase.getCorrectedAnswer().trim();
        }
        if (evalCase.getRating() == AgentEvalCase.Rating.THUMBS_DOWN) {
            return null;
        }
        if (evalCase.getRating() == AgentEvalCase.Rating.THUMBS_UP
                || evalCase.getRating() == AgentEvalCase.Rating.CORRECTED
                || includeUnratedInSft) {
            return isBlank(evalCase.getFinalAnswer()) ? null : evalCase.getFinalAnswer().trim();
        }
        return null;
    }

    private static String resolvePairKey(AgentEvalCase evalCase) {
        if (evalCase.getMetadata() != null) {
            Object explicit = evalCase.getMetadata().get("pairKey");
            if (explicit != null && !isBlank(String.valueOf(explicit))) {
                return String.valueOf(explicit).trim();
            }
        }
        return safe(evalCase.getSystemPrompt()).trim() + "\u0000" + safe(evalCase.getUserInput()).trim();
    }

    private static Map<String, Object> openAiMessage(String role, String content) {
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("role", role);
        msg.put("content", content);
        return msg;
    }

    private static Map<String, Object> shareGptTurn(String from, String value) {
        Map<String, Object> turn = new LinkedHashMap<String, Object>();
        turn.put("from", from);
        turn.put("value", value);
        return turn;
    }

    private static void ensureParentDirectories(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("outputPath is required");
        }
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
