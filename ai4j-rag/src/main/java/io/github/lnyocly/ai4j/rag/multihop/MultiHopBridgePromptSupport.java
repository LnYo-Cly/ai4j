package io.github.lnyocly.ai4j.rag.multihop;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.codec.JsonCodecException;
import io.github.lnyocly.ai4j.rag.RagHit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shared prompt construction and lenient JSON decision parsing for LLM-backed
 * {@link MultiHopBridgePlanner} implementations.
 */
final class MultiHopBridgePromptSupport {

    static final int DEFAULT_MAX_EVIDENCE_HITS = 10;
    static final int DEFAULT_MAX_SNIPPET_CHARS = 480;

    private MultiHopBridgePromptSupport() {
    }

    static String systemPrompt() {
        return "You are a CRAG evidence gate and cross-document multi-hop bridge query planner. "
                + "Inspect the user's original question and the retrieved evidence snippets so far. "
                + "If the accumulated evidence is already sufficient to answer the question accurately, "
                + "return sufficient=true and empty arrays. "
                + "If answering requires jumping to another document using an intermediate entity, component, "
                + "policy, identifier, or reference discovered in the evidence, extract the exact bridge entities "
                + "and generate concise standalone follow-up search queries that do NOT repeat previously executed queries. "
                + "Return JSON only without markdown fences using keys: "
                + "{\"sufficient\": boolean, \"bridgeEntities\": string[], \"followUpQueries\": string[], \"rationale\": string}.";
    }

    static String userPrompt(MultiHopPlanRequest request, int maxEvidenceHits, int maxSnippetChars) {
        StringBuilder sb = new StringBuilder();
        sb.append("Original question: ").append(safeText(request.getOriginalQuery())).append('\n');
        sb.append("Current hop: ").append(request.getCurrentHop())
                .append(" / ").append(request.getMaxHops()).append('\n');
        sb.append("Max follow-up queries allowed: ")
                .append(Math.max(1, request.getMaxFollowUpQueries())).append('\n');

        List<String> executed = request.getExecutedQueries();
        if (executed != null && !executed.isEmpty()) {
            sb.append("Already executed queries (do NOT repeat):\n");
            for (String q : executed) {
                if (q != null && !q.trim().isEmpty()) {
                    sb.append("- ").append(q.trim()).append('\n');
                }
            }
        }

        List<String> entities = request.getDiscoveredEntities();
        if (entities != null && !entities.isEmpty()) {
            sb.append("Known entities so far: ");
            for (int i = 0; i < entities.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(entities.get(i));
            }
            sb.append('\n');
        }

        List<RagHit> hits = request.getAccumulatedHits();
        sb.append("\nAccumulated evidence snippets:\n");
        if (hits == null || hits.isEmpty()) {
            sb.append("(none)\n");
        } else {
            int limit = Math.min(hits.size(), Math.max(1, maxEvidenceHits));
            for (int i = 0; i < limit; i++) {
                RagHit hit = hits.get(i);
                if (hit == null) {
                    continue;
                }
                sb.append('[').append(i + 1).append("] ");
                if (hit.getDocumentId() != null && !hit.getDocumentId().trim().isEmpty()) {
                    sb.append("doc=").append(hit.getDocumentId().trim());
                } else if (hit.getSourceName() != null && !hit.getSourceName().trim().isEmpty()) {
                    sb.append("source=").append(hit.getSourceName().trim());
                } else {
                    sb.append("id=").append(safeText(hit.getId()));
                }
                if (hit.getSectionTitle() != null && !hit.getSectionTitle().trim().isEmpty()) {
                    sb.append(" | section=").append(hit.getSectionTitle().trim());
                }
                if (hit.getEntityKeys() != null && !hit.getEntityKeys().isEmpty()) {
                    sb.append(" | entities=").append(hit.getEntityKeys());
                }
                sb.append('\n');
                String text = hit.getDisplayContent() != null && !hit.getDisplayContent().trim().isEmpty()
                        ? hit.getDisplayContent()
                        : hit.getContent();
                sb.append(truncate(collapseWhitespace(text), maxSnippetChars)).append("\n\n");
            }
        }
        return sb.toString();
    }

    static MultiHopDecision parseDecision(String rawOutput,
                                          List<String> alreadyExecuted,
                                          int maxFollowUpQueries) {
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return MultiHopDecision.sufficient("empty_planner_output");
        }
        JsonNode root;
        try {
            root = JsonCodec.readTreeLenient(rawOutput);
        } catch (JsonCodecException ignored) {
            return MultiHopDecision.sufficient("unparseable_planner_output");
        }
        if (root == null || !root.isObject()) {
            return MultiHopDecision.sufficient("unparseable_planner_output");
        }

        String rationale = firstText(root, "rationale", "reason", "explanation");
        boolean sufficient = booleanField(root, "sufficient", "isSufficient", "is_sufficient", "enough");
        List<String> bridgeEntities = readStringList(root, "bridgeEntities", "bridge_entities", "entities");
        List<String> rawFollowUps = readStringList(root, "followUpQueries", "follow_up_queries", "nextQueries", "queries");

        if (sufficient) {
            return MultiHopDecision.sufficient(rationale == null ? "sufficient" : rationale);
        }

        Set<String> executedNormalized = new LinkedHashSet<String>();
        if (alreadyExecuted != null) {
            for (String q : alreadyExecuted) {
                String norm = normalizeKey(q);
                if (norm != null) {
                    executedNormalized.add(norm);
                }
            }
        }

        int cap = Math.max(1, maxFollowUpQueries);
        List<String> freshQueries = new ArrayList<String>();
        Set<String> seen = new LinkedHashSet<String>();
        for (String q : rawFollowUps) {
            String cleaned = collapseWhitespace(q);
            String key = normalizeKey(cleaned);
            if (cleaned == null || key == null) {
                continue;
            }
            if (executedNormalized.contains(key) || !seen.add(key)) {
                continue;
            }
            freshQueries.add(cleaned);
            if (freshQueries.size() >= cap) {
                break;
            }
        }

        if (freshQueries.isEmpty()) {
            return MultiHopDecision.sufficient(rationale == null ? "no_new_follow_up_queries" : rationale);
        }
        return MultiHopDecision.continueWith(freshQueries, bridgeEntities,
                rationale == null ? "bridge_required" : rationale);
    }

    private static boolean booleanField(JsonNode root, String... keys) {
        for (String key : keys) {
            JsonNode node = root.get(key);
            if (node == null || node.isNull()) {
                continue;
            }
            if (node.isBoolean()) {
                return node.asBoolean();
            }
            if (node.isTextual()) {
                String text = node.asText().trim();
                if ("true".equalsIgnoreCase(text) || "yes".equalsIgnoreCase(text)) {
                    return true;
                }
                if ("false".equalsIgnoreCase(text) || "no".equalsIgnoreCase(text)) {
                    return false;
                }
            }
        }
        return false;
    }

    private static String firstText(JsonNode root, String... keys) {
        for (String key : keys) {
            JsonNode node = root.get(key);
            if (node != null && node.isTextual()) {
                String cleaned = collapseWhitespace(node.asText());
                if (cleaned != null) {
                    return cleaned;
                }
            }
        }
        return null;
    }

    private static List<String> readStringList(JsonNode root, String... keys) {
        for (String key : keys) {
            JsonNode node = root.get(key);
            if (node != null && node.isArray()) {
                List<String> out = new ArrayList<String>();
                Set<String> seen = new LinkedHashSet<String>();
                for (JsonNode item : node) {
                    if (item != null && item.isTextual()) {
                        String cleaned = collapseWhitespace(item.asText());
                        String norm = normalizeKey(cleaned);
                        if (cleaned != null && norm != null && seen.add(norm)) {
                            out.add(cleaned);
                        }
                    }
                }
                return out;
            }
        }
        return Collections.emptyList();
    }

    static String collapseWhitespace(String text) {
        if (text == null) {
            return null;
        }
        String collapsed = text.replaceAll("\\s+", " ").trim();
        return collapsed.isEmpty() ? null : collapsed;
    }

    static String normalizeKey(String text) {
        String collapsed = collapseWhitespace(text);
        return collapsed == null ? null : collapsed.toLowerCase(Locale.ROOT);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (maxChars <= 0 || text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars) + "...";
    }

    private static String safeText(String value) {
        return value == null ? "" : value.trim();
    }
}
