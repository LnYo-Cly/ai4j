package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.session.FileSessionEventStore;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeLayer;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Duplicate and authoritative {@link KnowledgeLayer#OFFICIAL_DOC} conflict analyzer plus
 * persisted session turn reader supporting {@link KnowledgeDistillService}.
 */
public final class KnowledgeDistillConflictAnalyzer {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[\\p{IsHan}]|[A-Za-z0-9_./-]{2,}");
    private static final Pattern NUMBER_PATTERN = Pattern.compile(
            "\\b\\d+(?:\\.\\d+)?(?:%|ms|s|min|h|kb|mb|gb)?\\b", Pattern.CASE_INSENSITIVE);

    private KnowledgeDistillConflictAnalyzer() {
    }

    static KnowledgeDistillModels.DistillCandidateView analyzeCandidate(
            KnowledgeDatasetModels.DatasetRecord ds,
            String title,
            KnowledgeCandidate candidate,
            RagService datasetRagService,
            LocalFileDocumentChunkStore chunkStore) throws Exception {
        KnowledgeDistillModels.DistillCandidateView v = new KnowledgeDistillModels.DistillCandidateView();
        v.candidateId = candidate.getCandidateId();
        v.title = isBlank(title) ? deriveTitle(candidate.getQuestion()) : title.trim();
        v.question = candidate.getQuestion();
        v.canonicalAnswer = candidate.getCanonicalAnswer();
        v.applicabilityEntities = candidate.getApplicabilityEntities() == null
                ? new ArrayList<String>() : new ArrayList<String>(candidate.getApplicabilityEntities());
        v.layer = candidate.getLayer() == null ? KnowledgeLayer.EXPERIENCE.name() : candidate.getLayer().name();
        v.confidence = candidate.getConfidence();
        v.sourceSessionId = candidate.getSourceSessionId();
        v.version = isBlank(candidate.getVersion()) ? "1.0" : candidate.getVersion();
        v.conflictStatus = KnowledgeDistillModels.ConflictStatus.NONE;
        v.conflictScore = 0.0d;
        v.selected = Boolean.TRUE;

        String entityText = v.applicabilityEntities.isEmpty() ? "" : (" " + String.join(" ", v.applicabilityEntities));
        String combinedQuery = (v.question == null ? "" : v.question)
                + " " + (v.canonicalAnswer == null ? "" : v.canonicalAnswer) + entityText;
        RagResult searchRes = datasetRagService.search(RagQuery.builder()
                .query(combinedQuery.trim())
                .dataset(ds.id)
                .topK(Integer.valueOf(6))
                .finalTopK(Integer.valueOf(5))
                .includeCitations(true)
                .includeTrace(false)
                .build());

        List<RagHit> hits = searchRes == null || searchRes.getHits() == null
                ? Collections.<RagHit>emptyList() : searchRes.getHits();

        Set<String> candAllTokens = tokenize(combinedQuery);
        Set<String> candQuestionTokens = tokenize(v.question);
        Set<String> candAnswerTokens = tokenize(v.canonicalAnswer);
        Set<String> candNumbers = extractNumbers(v.canonicalAnswer);

        boolean distillerFlaggedConflict = candidate.getStatus() == KnowledgeCandidate.Status.CONFLICT_DETECTED
                && candidate.getConflictingCitations() != null && !candidate.getConflictingCitations().isEmpty();

        RagHit bestHit = null;
        double bestScore = 0.0d;
        KnowledgeDistillModels.ConflictStatus bestStatus = KnowledgeDistillModels.ConflictStatus.NONE;
        String bestLayer = null;
        String bestReason = null;

        for (RagHit hit : hits) {
            if (hit == null || isBlank(hit.getContent())) {
                continue;
            }
            String hitLayer = resolveHitKnowledgeLayer(ds.id, hit, chunkStore);
            boolean isOfficial = KnowledgeLayer.OFFICIAL_DOC.name().equalsIgnoreCase(hitLayer);
            Set<String> hitTokens = tokenize(hit.getContent());
            double containment = containmentOverlap(candAllTokens, hitTokens);
            double jaccard = jaccardSimilarity(candAllTokens, hitTokens);
            double qOverlap = containmentOverlap(candQuestionTokens, hitTokens);
            double aOverlap = containmentOverlap(candAnswerTokens, hitTokens);
            Set<String> hitNumbers = extractNumbers(hit.getContent());
            boolean numericDivergence = !candNumbers.isEmpty() && !hitNumbers.isEmpty() && !hitNumbers.containsAll(candNumbers);
            double simScore = Math.max(containment, jaccard);

            KnowledgeDistillModels.ConflictStatus status = KnowledgeDistillModels.ConflictStatus.NONE;
            String reason = null;
            if (isOfficial && numericDivergence && (qOverlap >= 0.45d || containment >= 0.40d || jaccard >= 0.40d)) {
                status = KnowledgeDistillModels.ConflictStatus.CONFLICT;
                reason = "Value mismatch against authoritative OFFICIAL_DOC passage.";
            } else if (!numericDivergence && (jaccard >= 0.72d || (containment >= 0.85d && aOverlap >= 0.80d))) {
                status = KnowledgeDistillModels.ConflictStatus.DUPLICATE;
                reason = "High content overlap with existing document (" + Math.round(simScore * 100.0d) + "%).";
            } else if (!isOfficial && !numericDivergence && (containment >= 0.65d || jaccard >= 0.55d)) {
                status = KnowledgeDistillModels.ConflictStatus.DUPLICATE;
                reason = "Overlaps existing distilled note (" + hitLayer + ").";
            } else if (isOfficial && (qOverlap >= 0.45d || containment >= 0.40d) && (numericDivergence || aOverlap < 0.75d)) {
                status = KnowledgeDistillModels.ConflictStatus.CONFLICT;
                reason = numericDivergence
                        ? "Value mismatch against authoritative OFFICIAL_DOC passage."
                        : "Overlaps authoritative OFFICIAL_DOC with differing answer details.";
            } else if (isOfficial && distillerFlaggedConflict && matchesCitation(hit, candidate.getConflictingCitations())) {
                status = KnowledgeDistillModels.ConflictStatus.CONFLICT;
                reason = "Flagged by KnowledgeDistiller against authoritative OFFICIAL_DOC.";
                simScore = Math.max(simScore, 0.65d);
            }

            if (status != KnowledgeDistillModels.ConflictStatus.NONE
                    && (bestHit == null || priority(status) > priority(bestStatus)
                    || (priority(status) == priority(bestStatus) && simScore > bestScore))) {
                bestHit = hit;
                bestScore = simScore;
                bestStatus = status;
                bestLayer = hitLayer;
                bestReason = reason;
            }
        }

        if (bestHit == null && distillerFlaggedConflict) {
            RagCitation cit = candidate.getConflictingCitations().get(0);
            v.conflictStatus = KnowledgeDistillModels.ConflictStatus.CONFLICT;
            v.conflictScore = cit.getScore() == null ? 0.65d : round4(Math.min(1.0d, Math.max(0.0d, cit.getScore().doubleValue())));
            v.matchedDocumentId = cit.getDocumentId();
            v.matchedDocumentTitle = firstNonBlank(cit.getSourceName(), cit.getDocumentId());
            v.matchedKnowledgeLayer = firstNonBlank(cit.getKnowledgeLayer(), KnowledgeLayer.OFFICIAL_DOC.name());
            v.matchedSnippet = clip(cit.getSnippet(), 320);
            v.conflictReason = "Overlaps authoritative OFFICIAL_DOC passage.";
            v.selected = Boolean.FALSE;
        } else if (bestHit != null) {
            v.conflictStatus = bestStatus;
            v.conflictScore = round4(Math.min(1.0d, Math.max(0.0d, bestScore)));
            v.matchedDocumentId = bestHit.getDocumentId();
            v.matchedDocumentTitle = resolveDocumentTitle(ds, bestHit, chunkStore);
            v.matchedKnowledgeLayer = bestLayer;
            v.matchedSnippet = clip(bestHit.getContent(), 320);
            v.conflictReason = bestReason;
            v.selected = Boolean.valueOf(bestStatus == KnowledgeDistillModels.ConflictStatus.NONE);
        }
        return v;
    }

    static List<KnowledgeDistillModels.ConversationTurn> loadSessionTurnsFromDisk(Path workspacePath, String sessionId)
            throws IOException {
        if (workspacePath == null || isBlank(sessionId)) {
            return Collections.emptyList();
        }
        Path sessionsDir = workspacePath.resolve(".ai4j").resolve("sessions");
        FileSessionEventStore eventStore = new FileSessionEventStore(sessionsDir.resolve("events"));
        List<SessionEvent> events = eventStore.list(sessionId, Integer.valueOf(500), null);
        List<KnowledgeDistillModels.ConversationTurn> turns = new ArrayList<KnowledgeDistillModels.ConversationTurn>();
        if (events != null && !events.isEmpty()) {
            for (SessionEvent ev : events) {
                if (ev == null || ev.getType() == null) continue;
                Map<String, Object> payload = ev.getPayload();
                if (ev.getType() == SessionEventType.USER_MESSAGE) {
                    String txt = payload != null && payload.get("input") != null
                            ? String.valueOf(payload.get("input")) : ev.getSummary();
                    if (!isBlank(txt)) turns.add(new KnowledgeDistillModels.ConversationTurn("user", txt.trim()));
                } else if (ev.getType() == SessionEventType.ASSISTANT_MESSAGE) {
                    String kind = payload != null && payload.get("kind") != null ? String.valueOf(payload.get("kind")) : "";
                    if ("reasoning".equalsIgnoreCase(kind) || "thinking".equalsIgnoreCase(kind)) continue;
                    String txt = payload != null && payload.get("output") != null
                            ? String.valueOf(payload.get("output")) : ev.getSummary();
                    if (!isBlank(txt)) turns.add(new KnowledgeDistillModels.ConversationTurn("assistant", txt.trim()));
                }
            }
            if (!turns.isEmpty()) return turns;
        }
        String safeId = sessionId.replaceAll("[^a-zA-Z0-9._-]", "_");
        Path sessionFile = sessionsDir.resolve(safeId + ".json");
        if (Files.isRegularFile(sessionFile)) {
            ObjectNode root = CliJson.parseObject(Files.readAllBytes(sessionFile));
            if (root != null) {
                JsonNode items = root.path("state").path("memorySnapshot").path("items");
                if (items.isArray()) {
                    for (JsonNode item : items) {
                        String role = item.path("role").asText("");
                        if (!"user".equalsIgnoreCase(role) && !"assistant".equalsIgnoreCase(role)) continue;
                        String content = extractMemoryItemText(item.get("content"));
                        if (!isBlank(content)) {
                            turns.add(new KnowledgeDistillModels.ConversationTurn(role.toLowerCase(Locale.ROOT), content.trim()));
                        }
                    }
                }
            }
        }
        return turns;
    }

    public static List<KnowledgeDistillModels.ConversationTurn> extractTurnsFromLiveSession(
            List<SessionEvent> events,
            List<Map<String, Object>> liveReplayedTurns,
            Object memorySnapshot) {
        List<KnowledgeDistillModels.ConversationTurn> turns = new ArrayList<KnowledgeDistillModels.ConversationTurn>();
        if (liveReplayedTurns != null && !liveReplayedTurns.isEmpty()) {
            for (Map<String, Object> row : liveReplayedTurns) {
                if (row == null) continue;
                String role = row.get("role") == null ? "" : String.valueOf(row.get("role")).trim().toLowerCase(Locale.ROOT);
                if (!"user".equals(role) && !"assistant".equals(role)) continue;
                String text = row.get("text") != null ? String.valueOf(row.get("text"))
                        : (row.get("content") != null ? String.valueOf(row.get("content")) : null);
                if (!isBlank(text)) {
                    turns.add(new KnowledgeDistillModels.ConversationTurn(role, text.trim()));
                }
            }
            if (!turns.isEmpty()) {
                return turns;
            }
        }
        if (events != null && !events.isEmpty()) {
            for (SessionEvent ev : events) {
                if (ev == null || ev.getType() == null) continue;
                Map<String, Object> payload = ev.getPayload();
                if (ev.getType() == SessionEventType.USER_MESSAGE) {
                    String txt = payload != null && payload.get("input") != null
                            ? String.valueOf(payload.get("input")) : ev.getSummary();
                    if (!isBlank(txt)) turns.add(new KnowledgeDistillModels.ConversationTurn("user", txt.trim()));
                } else if (ev.getType() == SessionEventType.ASSISTANT_MESSAGE) {
                    String kind = payload != null && payload.get("kind") != null ? String.valueOf(payload.get("kind")) : "";
                    if ("reasoning".equalsIgnoreCase(kind) || "thinking".equalsIgnoreCase(kind)) continue;
                    String txt = payload != null && payload.get("output") != null
                            ? String.valueOf(payload.get("output")) : ev.getSummary();
                    if (!isBlank(txt)) turns.add(new KnowledgeDistillModels.ConversationTurn("assistant", txt.trim()));
                }
            }
            if (!turns.isEmpty()) {
                return turns;
            }
        }
        if (memorySnapshot != null) {
            try {
                JsonNode snapNode = CliJson.parseObjectOrNull(CliJson.toJson(memorySnapshot));
                JsonNode items = snapNode == null ? null : snapNode.path("items");
                if (items != null && items.isArray()) {
                    for (JsonNode item : items) {
                        String role = item.path("role").asText("");
                        if (!"user".equalsIgnoreCase(role) && !"assistant".equalsIgnoreCase(role)) continue;
                        String content = extractMemoryItemText(item.get("content"));
                        if (!isBlank(content)) {
                            turns.add(new KnowledgeDistillModels.ConversationTurn(role.toLowerCase(Locale.ROOT), content.trim()));
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        return turns;
    }

    static String deriveTitle(String question) {
        if (isBlank(question)) return "Distilled Knowledge";
        String clean = question.trim().replaceAll("\\s+", " ");
        return clean.length() > 72 ? clean.substring(0, 72) + "..." : clean;
    }

    static String clip(String text, int max) {
        if (text == null) return "";
        String trimmed = text.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) + "..." : trimmed;
    }

    private static String extractMemoryItemText(JsonNode content) {
        if (content == null || content.isNull()) return "";
        if (content.isTextual()) return content.asText("");
        if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : content) {
                String txt = part.path("text").asText("");
                if (!txt.isEmpty()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(txt);
                }
            }
            return sb.toString();
        }
        return "";
    }

    private static String resolveHitKnowledgeLayer(String datasetId, RagHit hit, LocalFileDocumentChunkStore chunkStore) {
        String layer = trimToNull(hit.getKnowledgeLayer());
        if (layer == null && hit.getMetadata() != null) {
            Object raw = hit.getMetadata().get(RagMetadataKeys.KNOWLEDGE_LAYER);
            if (raw == null) raw = hit.getMetadata().get("layer");
            layer = raw == null ? null : trimToNull(String.valueOf(raw));
        }
        if (layer == null && !isBlank(hit.getDocumentId()) && chunkStore != null) {
            try {
                LocalFileDocumentChunkStore.StoredDocument doc = chunkStore.getDocument(datasetId, hit.getDocumentId());
                if (doc != null && doc.getMetadata() != null) {
                    Object raw = doc.getMetadata().get(RagMetadataKeys.KNOWLEDGE_LAYER);
                    if (raw == null) raw = doc.getMetadata().get("layer");
                    layer = raw == null ? null : trimToNull(String.valueOf(raw));
                }
            } catch (IOException ignored) {
            }
        }
        return layer == null ? KnowledgeLayer.OFFICIAL_DOC.name() : layer;
    }

    private static String resolveDocumentTitle(KnowledgeDatasetModels.DatasetRecord ds,
                                               RagHit hit,
                                               LocalFileDocumentChunkStore chunkStore) {
        if (!isBlank(hit.getDocumentId()) && ds.sources != null) {
            KnowledgeDatasetModels.SourceRecord sr = ds.sources.get(hit.getDocumentId());
            if (sr != null && !isBlank(sr.title)) return sr.title;
        }
        if (!isBlank(hit.getDocumentId()) && chunkStore != null) {
            try {
                LocalFileDocumentChunkStore.StoredDocument doc = chunkStore.getDocument(ds.id, hit.getDocumentId());
                if (doc != null && !isBlank(doc.getTitle())) return doc.getTitle();
            } catch (IOException ignored) {
            }
        }
        return firstNonBlank(hit.getSourceName(), hit.getDocumentId());
    }

    private static boolean matchesCitation(RagHit hit, List<RagCitation> citations) {
        if (hit == null || citations == null) return false;
        for (RagCitation c : citations) {
            if (c == null) continue;
            if (!isBlank(hit.getId()) && hit.getId().equals(c.getChunkId())) return true;
            if (!isBlank(hit.getDocumentId()) && hit.getDocumentId().equals(c.getDocumentId())) return true;
        }
        return false;
    }

    private static int priority(KnowledgeDistillModels.ConflictStatus status) {
        if (status == KnowledgeDistillModels.ConflictStatus.CONFLICT) return 3;
        if (status == KnowledgeDistillModels.ConflictStatus.DUPLICATE) return 2;
        return 0;
    }

    private static Set<String> tokenize(String text) {
        if (isBlank(text)) return Collections.emptySet();
        Set<String> tokens = new LinkedHashSet<String>();
        Matcher m = TOKEN_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) tokens.add(m.group());
        return tokens;
    }

    private static Set<String> extractNumbers(String text) {
        if (isBlank(text)) return Collections.emptySet();
        Set<String> nums = new LinkedHashSet<String>();
        Matcher m = NUMBER_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) nums.add(m.group());
        return nums;
    }

    private static double containmentOverlap(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) return 0.0d;
        int shared = 0;
        for (String t : left) {
            if (right.contains(t)) shared++;
        }
        return (double) shared / (double) Math.min(left.size(), right.size());
    }

    private static double jaccardSimilarity(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) return 0.0d;
        int shared = 0;
        for (String t : left) {
            if (right.contains(t)) shared++;
        }
        int union = left.size() + right.size() - shared;
        return union <= 0 ? 0.0d : (double) shared / (double) union;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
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
}
