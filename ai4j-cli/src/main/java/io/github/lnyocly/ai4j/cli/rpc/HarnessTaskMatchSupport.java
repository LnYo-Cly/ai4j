package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Similar-task candidate matching and direct evidence recording helpers for W05 (T09).
 *
 * <p>Supports bilingual (English + CJK) similarity scoring across active governed tasks and
 * returns a deterministic recommendation ({@code reuse}, {@code confirm}, or {@code create_new})
 * so the primary assistant can silently reuse unambiguous active matches, pause for in-stream
 * confirmation on ambiguous or moderate matches, or create a fresh governed task.</p>
 */
public final class HarnessTaskMatchSupport {

    public static final String ACTION_REUSE = "reuse";
    public static final String ACTION_CONFIRM = "confirm";
    public static final String ACTION_CREATE_NEW = "create_new";

    public static final String RPC_TASKS_MATCH = "harness.tasks.match";
    public static final String RPC_EVIDENCE_RECORD = "harness.evidence.record";

    private static final int DEFAULT_LIMIT = 5;
    private static final int MAX_LIMIT = 20;
    private static final double MIN_CANDIDATE_SCORE = 0.22d;
    private static final double AUTO_REUSE_SCORE_THRESHOLD = 0.80d;
    private static final double EXACT_ID_SCORE = 1.0d;
    private static final double AUTO_REUSE_MIN_MARGIN = 0.15d;
    private static final double RUNNER_UP_AMBIGUITY_CEILING = 0.72d;

    private static final Set<String> ASCII_STOPWORDS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    "a", "an", "and", "are", "as", "at", "be", "by", "for", "from",
                    "in", "into", "is", "it", "of", "on", "or", "that", "the", "this",
                    "to", "with"
            )
    ));

    private HarnessTaskMatchSupport() {
    }

    static ObjectNode paramsFromQuery(Map<String, String> query) {
        ObjectNode params = CliJson.newObject();
        if (query == null || query.isEmpty()) {
            return params;
        }
        String q = firstNonBlank(query.get("q"), query.get("query"));
        if (q != null) {
            params.put("q", q);
        }
        String limitRaw = safeTrim(query.get("limit"));
        if (limitRaw != null) {
            try {
                params.put("limit", Integer.parseInt(limitRaw));
            } catch (NumberFormatException ignored) {
            }
        }
        String includeClosedRaw = safeTrim(query.get("includeClosed"));
        if (includeClosedRaw != null) {
            params.put("includeClosed", "true".equalsIgnoreCase(includeClosedRaw) || "1".equals(includeClosedRaw));
        }
        return params;
    }

    static Map<String, Object> handleDirectRpc(String rpcMethod,
                                               ObjectNode params,
                                               HarnessControlPlaneService controlPlane) {
        if (controlPlane == null || rpcMethod == null) {
            return null;
        }
        String normalized = rpcMethod.trim();
        if (RPC_TASKS_MATCH.equals(normalized)) {
            return controlPlane.matchTasks(params);
        }
        if (RPC_EVIDENCE_RECORD.equals(normalized)) {
            return controlPlane.recordEvidence(params);
        }
        return null;
    }

    public static Map<String, Object> matchTasks(List<TaskRecord> tasks, ObjectNode params) {
        String query = firstNonBlank(optStr(params, "q"), optStr(params, "query"));
        int limit = DEFAULT_LIMIT;
        if (params != null && params.has("limit") && params.get("limit").isNumber()) {
            limit = params.get("limit").asInt(DEFAULT_LIMIT);
        }
        boolean includeClosed = params != null && params.has("includeClosed")
                && params.get("includeClosed").asBoolean(false);
        return matchTasks(tasks, query, limit, includeClosed);
    }

    public static Map<String, Object> matchTasks(List<TaskRecord> tasks,
                                                 String rawQuery,
                                                 int rawLimit,
                                                 boolean includeClosed) {
        int limit = Math.max(1, Math.min(MAX_LIMIT, rawLimit <= 0 ? DEFAULT_LIMIT : rawLimit));
        String query = safeTrim(rawQuery);
        if (query == null || tasks == null || tasks.isEmpty()) {
            return buildResponse(query == null ? "" : query, false, ACTION_CREATE_NEW, null,
                    Collections.<Map<String, Object>>emptyList(),
                    query == null ? "Empty query: create a new governed task." : "No matching tasks found.");
        }

        String normQuery = normalizeText(query);
        Set<String> queryTokens = extractTokens(query);
        List<ScoredCandidate> scored = new ArrayList<ScoredCandidate>();

        for (TaskRecord task : tasks) {
            if (task == null) {
                continue;
            }
            boolean exactIdMatch = task.getTaskId() != null && query.equalsIgnoreCase(task.getTaskId().trim());
            boolean closed = isClosedStatus(task.getStatus());
            if (closed && !includeClosed && !exactIdMatch) {
                continue;
            }
            ScoredCandidate cand = scoreTask(task, query, normQuery, queryTokens, exactIdMatch, closed);
            if (cand != null && cand.score >= MIN_CANDIDATE_SCORE) {
                scored.add(cand);
            }
        }

        Collections.sort(scored, new Comparator<ScoredCandidate>() {
            @Override
            public int compare(ScoredCandidate a, ScoredCandidate b) {
                int c = Double.compare(b.score, a.score);
                if (c != 0) {
                    return c;
                }
                int s = Integer.compare(statusRank(b.task.getStatus()), statusRank(a.task.getStatus()));
                if (s != 0) {
                    return s;
                }
                int t = Long.compare(b.task.getUpdatedAtEpochMs(), a.task.getUpdatedAtEpochMs());
                if (t != 0) {
                    return t;
                }
                String ida = a.task.getTaskId() == null ? "" : a.task.getTaskId();
                String idb = b.task.getTaskId() == null ? "" : b.task.getTaskId();
                return ida.compareTo(idb);
            }
        });

        List<ScoredCandidate> top = scored.size() > limit
                ? new ArrayList<ScoredCandidate>(scored.subList(0, limit))
                : scored;
        List<Map<String, Object>> candidateMaps = new ArrayList<Map<String, Object>>(top.size());
        for (ScoredCandidate sc : top) {
            candidateMaps.add(sc.toMap());
        }

        if (top.isEmpty()) {
            return buildResponse(query, false, ACTION_CREATE_NEW, null, candidateMaps,
                    "No active task reached the similarity threshold; create a new governed task.");
        }

        ScoredCandidate first = top.get(0);
        ScoredCandidate second = top.size() > 1 ? top.get(1) : null;
        boolean firstIsActive = !isClosedStatus(first.task.getStatus());

        if (firstIsActive) {
            if (first.score >= 0.99d) {
                return buildResponse(query, false, ACTION_REUSE, first.task.getTaskId(), candidateMaps,
                        "Exact active task ID match found; safe to reuse directly.");
            }
            boolean clearLead = second == null
                    || ((first.score - second.score) >= AUTO_REUSE_MIN_MARGIN
                    && second.score < RUNNER_UP_AMBIGUITY_CEILING);
            if (first.score >= AUTO_REUSE_SCORE_THRESHOLD && clearLead) {
                return buildResponse(query, false, ACTION_REUSE, first.task.getTaskId(), candidateMaps,
                        "High-confidence unique active task match found; safe to reuse directly.");
            }
        }

        String reason;
        if (!firstIsActive) {
            reason = "Top match is already closed (" + statusName(first.task.getStatus())
                    + "); confirm whether to open a follow-up task or reuse context.";
        } else if (second != null && (first.score - second.score) < AUTO_REUSE_MIN_MARGIN) {
            reason = "Multiple similar active tasks matched closely; confirm which task to continue or create a new one.";
        } else {
            reason = "Moderate similarity to an existing task; confirm whether to reuse it or create a new task.";
        }
        return buildResponse(query, true, ACTION_CONFIRM, null, candidateMaps, reason);
    }

    static Map<String, Object> recordEvidence(HarnessCommandGateway gateway,
                                              String scopeKey,
                                              String defaultExecutionId,
                                              ObjectNode params,
                                              HarnessActor actor) {
        String taskId = optStr(params, "taskId");
        String executionId = optStr(params, "executionId");
        String cleanDefaultExecId = safeTrim(defaultExecutionId);
        if (executionId == null && cleanDefaultExecId != null) {
            if (taskId == null) {
                executionId = cleanDefaultExecId;
            } else {
                ExecutionRecord defaultExec = gateway.getExecution(cleanDefaultExecId);
                if (defaultExec != null && taskId.equals(safeTrim(defaultExec.getTaskId()))) {
                    executionId = cleanDefaultExecId;
                }
            }
        }
        String kind = firstNonBlank(optStr(params, "kind"), "verification");
        String location = firstNonBlank(optStr(params, "location"), "workspace://direct");
        String summary = optStr(params, "summary");
        if (summary == null) {
            throw new IllegalArgumentException("Missing required parameter: summary");
        }
        EvidenceRecord record = gateway.recordEvidence(HarnessEvidenceSpec.builder()
                .evidenceId(optStr(params, "evidenceId"))
                .scopeKey(scopeKey)
                .taskId(taskId)
                .executionId(executionId)
                .kind(kind)
                .location(location)
                .summary(summary)
                .contentRef(optStr(params, "contentRef"))
                .build(), actor);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("evidence", HarnessJson.convert(record, Object.class));
        String resolvedTaskId = firstNonBlank(taskId, record == null ? null : record.getTaskId());
        if (resolvedTaskId != null) {
            out.put("taskId", resolvedTaskId);
        }
        return out;
    }

    private static ScoredCandidate scoreTask(TaskRecord task,
                                             String rawQuery,
                                             String normQuery,
                                             Set<String> queryTokens,
                                             boolean exactIdMatch,
                                             boolean closed) {
        if (exactIdMatch) {
            double score = closed ? 0.90d : EXACT_ID_SCORE;
            return new ScoredCandidate(task, round4(score), "exact_task_id");
        }

        String title = safeTrim(task.getTitle());
        String normTitle = title == null ? "" : normalizeText(title);
        String goal = safeTrim(task.getGoal());
        String plan = safeTrim(task.getPlan());

        if (!normTitle.isEmpty() && normTitle.equals(normQuery)) {
            double score = closed ? 0.82d : 0.96d;
            return new ScoredCandidate(task, round4(score), "exact_title");
        }

        double substringScore = 0.0d;
        if (!normTitle.isEmpty() && normQuery.length() >= 3) {
            if (normTitle.contains(normQuery) || normQuery.contains(normTitle)) {
                int minLen = Math.min(normQuery.length(), normTitle.length());
                int maxLen = Math.max(normQuery.length(), normTitle.length());
                double coverage = maxLen == 0 ? 0.0d : ((double) minLen / (double) maxLen);
                if (coverage >= 0.18d) {
                    substringScore = 0.62d + 0.34d * coverage;
                }
            }
        }

        double titleTokenScore = computeTokenSimilarity(queryTokens, extractTokens(title));
        double goalTokenScore = computeTokenSimilarity(queryTokens, extractTokens(goal));
        double tagTokenScore = computeTagSimilarity(queryTokens, task.getTags(), task.getVerticalKind());
        double planTokenScore = computeTokenSimilarity(queryTokens, extractTokens(clipText(plan, 240)));

        double primaryTitleScore = Math.max(substringScore, titleTokenScore);
        double compositeScore;
        String matchReason;

        if (substringScore >= titleTokenScore && substringScore >= MIN_CANDIDATE_SCORE) {
            compositeScore = Math.min(0.95d, substringScore + 0.04d * goalTokenScore + 0.02d * tagTokenScore);
            matchReason = "title_substring";
        } else if (primaryTitleScore >= MIN_CANDIDATE_SCORE) {
            compositeScore = Math.min(0.94d,
                    primaryTitleScore + 0.10d * goalTokenScore + 0.06d * tagTokenScore + 0.03d * planTokenScore);
            matchReason = primaryTitleScore >= 0.65d ? "high_title_overlap" : "partial_keyword_overlap";
        } else {
            double secondary = Math.max(
                    goalTokenScore * 0.78d,
                    0.55d * goalTokenScore + 0.30d * tagTokenScore + 0.15d * planTokenScore
            );
            compositeScore = Math.min(0.76d, secondary);
            matchReason = (goalTokenScore >= 0.25d || tagTokenScore >= 0.25d)
                    ? "goal_and_tag_overlap"
                    : "partial_keyword_overlap";
        }

        if (closed) {
            compositeScore = compositeScore * 0.85d;
        }
        return new ScoredCandidate(task, round4(Math.max(0.0d, Math.min(1.0d, compositeScore))), matchReason);
    }

    private static double computeTokenSimilarity(Set<String> queryTokens, Set<String> targetTokens) {
        if (queryTokens.isEmpty() || targetTokens.isEmpty()) {
            return 0.0d;
        }
        int overlap = 0;
        for (String token : queryTokens) {
            if (targetTokens.contains(token)) {
                overlap++;
            }
        }
        if (overlap == 0) {
            return 0.0d;
        }
        double queryRecall = (double) overlap / (double) queryTokens.size();
        double targetRecall = (double) overlap / (double) targetTokens.size();
        double dice = (2.0d * overlap) / (double) (queryTokens.size() + targetTokens.size());
        return 0.40d * queryRecall + 0.35d * targetRecall + 0.25d * dice;
    }

    private static double computeTagSimilarity(Set<String> queryTokens, List<String> tags, String verticalKind) {
        if (queryTokens.isEmpty()) {
            return 0.0d;
        }
        Set<String> tagTokens = new LinkedHashSet<String>();
        if (tags != null) {
            for (String tag : tags) {
                tagTokens.addAll(extractTokens(tag));
            }
        }
        if (verticalKind != null && !verticalKind.trim().isEmpty()) {
            tagTokens.addAll(extractTokens(verticalKind));
        }
        return computeTokenSimilarity(queryTokens, tagTokens);
    }

    static Set<String> extractTokens(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> tokens = new LinkedHashSet<String>();
        StringBuilder asciiBuf = new StringBuilder();
        StringBuilder cjkBuf = new StringBuilder();

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (isCjk(ch)) {
                flushAsciiBuffer(asciiBuf, tokens);
                cjkBuf.append(ch);
            } else if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) {
                flushCjkBuffer(cjkBuf, tokens);
                if (asciiBuf.length() > 0 && Character.isUpperCase(ch)
                        && Character.isLowerCase(asciiBuf.charAt(asciiBuf.length() - 1))) {
                    flushAsciiBuffer(asciiBuf, tokens);
                }
                asciiBuf.append(ch);
            } else {
                flushAsciiBuffer(asciiBuf, tokens);
                flushCjkBuffer(cjkBuf, tokens);
            }
        }
        flushAsciiBuffer(asciiBuf, tokens);
        flushCjkBuffer(cjkBuf, tokens);
        return tokens;
    }

    private static void flushAsciiBuffer(StringBuilder buf, Set<String> out) {
        if (buf.length() == 0) {
            return;
        }
        String word = buf.toString().toLowerCase(Locale.ROOT);
        buf.setLength(0);
        if (word.length() <= 1 || ASCII_STOPWORDS.contains(word)) {
            return;
        }
        out.add(word);
    }

    private static void flushCjkBuffer(StringBuilder buf, Set<String> out) {
        int len = buf.length();
        if (len == 0) {
            return;
        }
        if (len == 1) {
            out.add(buf.toString());
        } else {
            for (int i = 0; i < len - 1; i++) {
                out.add(buf.substring(i, i + 2));
            }
        }
        buf.setLength(0);
    }

    private static boolean isCjk(char ch) {
        return (ch >= '\u4E00' && ch <= '\u9FFF')
                || (ch >= '\u3400' && ch <= '\u4DBF')
                || (ch >= '\uF900' && ch <= '\uFAFF');
    }

    private static String normalizeText(String raw) {
        if (raw == null) {
            return "";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        boolean lastSpace = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isWhitespace(c) || c == '-' || c == '_' || c == '/' || c == ':' || c == '.') {
                if (!lastSpace && sb.length() > 0) {
                    sb.append(' ');
                    lastSpace = true;
                }
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        return sb.toString().trim();
    }

    private static Map<String, Object> buildResponse(String query,
                                                     boolean ambiguous,
                                                     String recommendedAction,
                                                     String matchedTaskId,
                                                     List<Map<String, Object>> candidates,
                                                     String reason) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("query", query);
        out.put("ambiguous", Boolean.valueOf(ambiguous));
        out.put("recommendedAction", recommendedAction);
        out.put("matchedTaskId", matchedTaskId);
        out.put("candidateCount", Integer.valueOf(candidates.size()));
        out.put("reason", reason);
        out.put("candidates", candidates);
        return out;
    }

    private static boolean isClosedStatus(TaskStatus status) {
        return status == TaskStatus.DONE || status == TaskStatus.CANCELLED;
    }

    private static int statusRank(TaskStatus status) {
        if (status == TaskStatus.ACTIVE) {
            return 5;
        }
        if (status == TaskStatus.PLANNED) {
            return 4;
        }
        if (status == TaskStatus.IN_REVIEW) {
            return 3;
        }
        if (status == TaskStatus.BLOCKED) {
            return 2;
        }
        if (status == TaskStatus.DONE) {
            return 1;
        }
        return 0;
    }

    private static String statusName(TaskStatus status) {
        return status == null ? "UNKNOWN" : status.name();
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0d) / 10000.0d;
    }

    private static String buildSummary(TaskRecord task) {
        String goal = safeTrim(task.getGoal());
        if (goal != null) {
            return clipText(goal, 180);
        }
        String plan = safeTrim(task.getPlan());
        if (plan != null) {
            return clipText(plan, 180);
        }
        String title = safeTrim(task.getTitle());
        return title == null ? "" : clipText(title, 180);
    }

    private static String clipText(String value, int max) {
        if (value == null) {
            return "";
        }
        String clean = value.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "...";
    }

    private static String optStr(ObjectNode params, String key) {
        if (params == null || key == null || !params.has(key)) {
            return null;
        }
        JsonNode node = params.get(key);
        if (node == null || node.isNull()) {
            return null;
        }
        return safeTrim(node.asText());
    }

    private static String safeTrim(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstNonBlank(String a, String b) {
        String ca = safeTrim(a);
        return ca != null ? ca : safeTrim(b);
    }

    private static final class ScoredCandidate {
        final TaskRecord task;
        final double score;
        final String matchReason;

        ScoredCandidate(TaskRecord task, double score, String matchReason) {
            this.task = task;
            this.score = score;
            this.matchReason = matchReason;
        }

        Map<String, Object> toMap() {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("taskId", task.getTaskId());
            item.put("title", task.getTitle() == null ? "" : task.getTitle());
            item.put("status", statusName(task.getStatus()));
            item.put("matchScore", Double.valueOf(score));
            item.put("matchReason", matchReason);
            item.put("summary", buildSummary(task));
            item.put("updatedAt", Long.valueOf(task.getUpdatedAtEpochMs()));
            if (task.getVerticalKind() != null) {
                item.put("verticalKind", task.getVerticalKind());
            }
            item.put("active", Boolean.valueOf(!isClosedStatus(task.getStatus())));
            return item;
        }
    }
}
