package io.github.lnyocly.ai4j.systemone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.systemone.entity.ChoiceQuestion;
import io.github.lnyocly.ai4j.systemone.entity.NoulCriteria;
import io.github.lnyocly.ai4j.systemone.entity.NoulQuestion;
import io.github.lnyocly.ai4j.systemone.entity.ScoreQuestion;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneAnswer;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneQuestion;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneUsage;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private prompt encoder and strict JSON response validator for adapting
 * chat/messages/gemini LLMs and generic decisions endpoints onto {@link SystemOneRequest}
 * and {@link SystemOneResponse}.
 */
final class SystemOnePromptCodec {

    static final String SYSTEM_PROMPT =
            "You are a deterministic structured decision evaluator. "
                    + "Evaluate the provided JSON state independently against every named question. "
                    + "Respond with ONLY one valid JSON object matching this schema and no prose outside JSON:\n"
                    + "{\n"
                    + "  \"answers\": {\n"
                    + "    \"<questionName>\": {\n"
                    + "      \"type\": \"choice|score|noul\",\n"
                    + "      \"choice\": \"<exact allowed option label when type=choice>\",\n"
                    + "      \"score\": 0,\n"
                    + "      \"noul\": 0.5,\n"
                    + "      \"confidence\": 0.9,\n"
                    + "      \"probabilities\": {\"<labelOrIndex>\": 0.9}\n"
                    + "    }\n"
                    + "  }\n"
                    + "}\n"
                    + "Rules:\n"
                    + "1. Include every requested question key under \"answers\".\n"
                    + "2. For type=\"choice\", \"choice\" MUST be one of the exact keys in criteria, and \"confidence\" MUST be in [0.0, 1.0].\n"
                    + "3. For type=\"score\", \"score\" MUST be a numeric level index within [0, criteria.length - 1], and \"confidence\" MUST be in [0.0, 1.0].\n"
                    + "4. For type=\"noul\", \"noul\" MUST be the yes-probability in [0.0, 1.0], and \"confidence\" MUST be in [0.0, 1.0].\n"
                    + "5. Output raw JSON only; do not wrap in explanations.";

    private static final ObjectMapper MAPPER = JsonCodec.mapper();

    private SystemOnePromptCodec() {
    }

    static String buildUserPayload(SystemOneRequest request) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("state", request.getState());
        Map<String, Object> encodedQuestions = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, SystemOneQuestion> entry : request.getQuestions().entrySet()) {
            encodedQuestions.put(entry.getKey(), encodeQuestion(entry.getValue()));
        }
        payload.put("questions", encodedQuestions);
        return MAPPER.writeValueAsString(payload);
    }

    static SystemOneResponse parseStrictChatResponse(String rawText,
                                                     SystemOneRequest request,
                                                     String resolvedModel,
                                                     SystemOneUsage usage) {
        String jsonText = extractStrictJsonObject(rawText);
        JsonNode root = readJsonObject(jsonText);
        return parseValidatedResponse(root, request, resolvedModel, usage);
    }

    static SystemOneResponse parseValidatedResponse(JsonNode root,
                                                    SystemOneRequest request,
                                                    String fallbackModel,
                                                    SystemOneUsage fallbackUsage) {
        if (root == null || !root.isObject()) {
            throw new IllegalStateException("Decisions model returned a non-object JSON payload");
        }
        JsonNode answersNode = root.get("answers");
        if (answersNode == null || answersNode.isNull()) {
            answersNode = root.get("decisions");
        }
        if (answersNode == null || !answersNode.isObject()) {
            throw new IllegalStateException("Decisions model response is missing an 'answers' object");
        }

        Map<String, SystemOneAnswer> validated = new LinkedHashMap<String, SystemOneAnswer>();
        for (Map.Entry<String, SystemOneQuestion> entry : request.getQuestions().entrySet()) {
            String name = entry.getKey();
            SystemOneQuestion question = entry.getValue();
            JsonNode rawAnswer = answersNode.get(name);
            if (rawAnswer == null || !rawAnswer.isObject()) {
                throw new IllegalStateException("Decisions model response is missing answer for question: " + name);
            }
            validated.put(name, validateAnswer(name, question, rawAnswer));
        }

        SystemOneResponse response = new SystemOneResponse();
        String modelText = textOrNull(root.get("model"));
        response.setModel(modelText != null ? modelText : fallbackModel);
        response.setAnswers(validated);
        SystemOneUsage usage = parseUsage(root.get("usage"));
        response.setUsage(usage != null ? usage : fallbackUsage);
        return response;
    }

    private static Map<String, Object> encodeQuestion(SystemOneQuestion question) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("type", question.getType());
        if (question.getInstructions() != null) {
            map.put("instructions", question.getInstructions());
        }
        if (question instanceof ChoiceQuestion) {
            ChoiceQuestion choice = (ChoiceQuestion) question;
            if (choice.getCriteria() != null) {
                map.put("criteria", choice.getCriteria());
            }
        } else if (question instanceof ScoreQuestion) {
            ScoreQuestion score = (ScoreQuestion) question;
            if (score.getCriteria() != null) {
                map.put("criteria", score.getCriteria());
            }
        } else if (question instanceof NoulQuestion) {
            NoulQuestion noul = (NoulQuestion) question;
            NoulCriteria criteria = noul.getCriteria();
            if (criteria != null) {
                Map<String, Object> branches = new LinkedHashMap<String, Object>();
                if (criteria.getTrueBranch() != null) {
                    branches.put("true", criteria.getTrueBranch());
                }
                if (criteria.getFalseBranch() != null) {
                    branches.put("false", criteria.getFalseBranch());
                }
                map.put("criteria", branches);
            }
        }
        return map;
    }

    private static SystemOneAnswer validateAnswer(String name, SystemOneQuestion question, JsonNode node) {
        SystemOneAnswer answer = new SystemOneAnswer();
        answer.setType(question.getType());

        Map<String, Double> probabilities = parseProbabilities(name, node.get("probabilities"));
        if (probabilities != null) {
            answer.setProbabilities(probabilities);
        }

        if (question instanceof ChoiceQuestion) {
            ChoiceQuestion choiceQuestion = (ChoiceQuestion) question;
            String picked = textOrNull(node.get("choice"));
            if (picked == null) {
                picked = textOrNull(node.get("answer"));
            }
            if (picked == null) {
                throw new IllegalStateException("Choice question '" + name + "' is missing 'choice' label");
            }
            Map<String, Object> criteria = choiceQuestion.getCriteria();
            if (criteria != null && !criteria.isEmpty() && !criteria.containsKey(picked)) {
                throw new IllegalStateException(
                        "Choice question '" + name + "' returned invalid option '" + picked
                                + "'; allowed=" + criteria.keySet());
            }
            Double confidence = readUnitInterval(node.get("confidence"), name, "confidence", false);
            if (confidence == null && probabilities != null && probabilities.containsKey(picked)) {
                confidence = probabilities.get(picked);
            }
            if (confidence == null) {
                throw new IllegalStateException("Choice question '" + name + "' is missing numeric 'confidence' in [0,1]");
            }
            answer.setChoice(picked);
            answer.setConfidence(confidence);
            return answer;
        }

        if (question instanceof ScoreQuestion) {
            ScoreQuestion scoreQuestion = (ScoreQuestion) question;
            Double score = readFiniteNumber(node.get("score"), name, "score", true);
            List<Object> criteria = scoreQuestion.getCriteria();
            if (criteria != null && !criteria.isEmpty()) {
                double maxIndex = criteria.size() - 1;
                if (score.doubleValue() < 0.0 || score.doubleValue() > maxIndex) {
                    throw new IllegalStateException(
                            "Score question '" + name + "' score " + score + " out of range [0, " + maxIndex + "]");
                }
                Map<String, String> legend = new LinkedHashMap<String, String>();
                for (int i = 0; i < criteria.size(); i++) {
                    Object desc = criteria.get(i);
                    legend.put(String.valueOf(i), desc == null ? "" : String.valueOf(desc));
                }
                answer.setLegend(legend);
            }
            Double confidence = readUnitInterval(node.get("confidence"), name, "confidence", true);
            answer.setScore(score);
            answer.setConfidence(confidence);
            return answer;
        }

        if (question instanceof NoulQuestion) {
            Double noul = readUnitInterval(node.get("noul"), name, "noul", true);
            Double confidence = readUnitInterval(node.get("confidence"), name, "confidence", false);
            if (confidence == null) {
                confidence = Double.valueOf(Math.max(noul.doubleValue(), 1.0 - noul.doubleValue()));
            }
            answer.setNoul(noul);
            answer.setConfidence(confidence);
            return answer;
        }

        throw new IllegalStateException("Unsupported SystemOneQuestion type for '" + name + "': " + question.getType());
    }

    private static Map<String, Double> parseProbabilities(String questionName, JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            throw new IllegalStateException("Question '" + questionName + "' field 'probabilities' must be a JSON object");
        }
        Map<String, Double> result = new LinkedHashMap<String, Double>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            Double value = readUnitInterval(entry.getValue(), questionName, "probabilities." + entry.getKey(), true);
            result.put(entry.getKey(), value);
        }
        return result;
    }

    private static Double readUnitInterval(JsonNode node, String questionName, String field, boolean required) {
        Double value = readFiniteNumber(node, questionName, field, required);
        if (value == null) {
            return null;
        }
        double d = value.doubleValue();
        if (d < 0.0 || d > 1.0) {
            throw new IllegalStateException(
                    "Question '" + questionName + "' field '" + field + "' must be in [0.0, 1.0], got " + d);
        }
        return value;
    }

    private static Double readFiniteNumber(JsonNode node, String questionName, String field, boolean required) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            if (required) {
                throw new IllegalStateException("Question '" + questionName + "' is missing numeric field '" + field + "'");
            }
            return null;
        }
        if (!node.isNumber()) {
            throw new IllegalStateException("Question '" + questionName + "' field '" + field + "' must be numeric");
        }
        double value = node.asDouble();
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalStateException("Question '" + questionName + "' field '" + field + "' must be finite");
        }
        return Double.valueOf(value);
    }

    private static String extractStrictJsonObject(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) {
            throw new IllegalStateException("Decisions model returned empty content");
        }
        String trimmed = rawText.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int closingFence = trimmed.lastIndexOf("```");
            if (firstNewline <= 0 || closingFence <= firstNewline) {
                throw new IllegalStateException("Decisions model returned malformed fenced JSON");
            }
            String afterClosing = trimmed.substring(closingFence + 3).trim();
            if (!afterClosing.isEmpty()) {
                throw new IllegalStateException("Decisions model returned trailing text outside JSON block");
            }
            trimmed = trimmed.substring(firstNewline + 1, closingFence).trim();
        }
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            throw new IllegalStateException("Decisions model output must be a single JSON object");
        }
        return trimmed;
    }

    private static JsonNode readJsonObject(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception error) {
            throw new IllegalStateException("Decisions model returned invalid JSON: " + error.getMessage(), error);
        }
    }

    private static SystemOneUsage parseUsage(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        SystemOneUsage usage = new SystemOneUsage();
        if (node.has("input_tokens") && node.get("input_tokens").isNumber()) {
            usage.setInputTokens(Long.valueOf(node.get("input_tokens").asLong()));
        } else if (node.has("prompt_tokens") && node.get("prompt_tokens").isNumber()) {
            usage.setInputTokens(Long.valueOf(node.get("prompt_tokens").asLong()));
        }
        if (node.has("output_tokens") && node.get("output_tokens").isNumber()) {
            usage.setOutputTokens(Long.valueOf(node.get("output_tokens").asLong()));
        } else if (node.has("completion_tokens") && node.get("completion_tokens").isNumber()) {
            usage.setOutputTokens(Long.valueOf(node.get("completion_tokens").asLong()));
        }
        if (usage.getInputTokens() == null && usage.getOutputTokens() == null) {
            return null;
        }
        return usage;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String text = node.asText().trim();
        return text.isEmpty() ? null : text;
    }
}
