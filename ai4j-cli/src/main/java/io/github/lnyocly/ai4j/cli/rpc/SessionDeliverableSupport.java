package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Session-scoped and submission-scoped deliverable helper for {@link TuiBridgeService}
 * and {@link HarnessOverlapBridgeSupport}.
 *
 * <p>Standardizes honest deliverable DTO fields ({@code submissionVersion}, {@code availabilityScope},
 * {@code producer}, {@code accessibleLocation}, {@code verificationSummary}, {@code uncoveredItems})
 * and ensures raw local disk/workspace paths are NEVER disguised as cross-device published links.
 */
final class SessionDeliverableSupport {

    static final int MAX_DELIVERABLES = 30;
    static final String SCOPE_LOCAL_ONLY = "LOCAL_ONLY";
    static final String SCOPE_CENTER_PUBLISHED = "CENTER_PUBLISHED";
    static final String SCOPE_REPO_REF = "REPO_REF";

    private static final Pattern WINDOWS_DRIVE_PATH = Pattern.compile("^[A-Za-z]:[\\\\/].*");
    private static final Pattern GIT_HOST_REF_URL = Pattern.compile(
            "^https?://(?:www\\.)?(?:github\\.com|gitlab\\.com|bitbucket\\.org|gitee\\.com)/.+/(?:commit|commits|pull|pulls|merge_requests|tree|blob)/.+",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SHORT_COMMIT_SHA = Pattern.compile("^[0-9a-fA-F]{7,40}$");

    private SessionDeliverableSupport() {
    }

    static void register(List<Map<String, Object>> deliverables,
                         Map<String, Object> deliverable,
                         String activeTurnId,
                         String activeSessionId) {
        if (deliverables == null || deliverable == null) {
            return;
        }
        if (isBlank(asString(deliverable.get("turnId"))) && !isBlank(activeTurnId)) {
            deliverable.put("turnId", activeTurnId);
        }
        if (isBlank(asString(deliverable.get("sessionId"))) && !isBlank(activeSessionId)) {
            deliverable.put("sessionId", activeSessionId);
        }
        String defaultProducer = !isBlank(activeSessionId) ? "agent:session" : "agent:local";
        normalizeDeliverable(deliverable, defaultProducer, null);

        String pathVal = asString(deliverable.get("path")).trim();
        String turnId = asString(deliverable.get("turnId")).trim();
        String idVal = asString(deliverable.get("id")).trim();
        for (int i = deliverables.size() - 1; i >= 0; i--) {
            Map<String, Object> existing = deliverables.get(i);
            String existingId = asString(existing.get("id")).trim();
            String existingPath = asString(existing.get("path")).trim();
            String existingTurn = asString(existing.get("turnId")).trim();
            boolean sameId = !idVal.isEmpty() && idVal.equals(existingId);
            boolean samePathAndTurn = !pathVal.isEmpty() && pathVal.equals(existingPath) && turnId.equals(existingTurn);
            if (sameId || samePathAndTurn) {
                deliverables.remove(i);
            }
        }
        deliverables.add(0, deliverable);
        while (deliverables.size() > MAX_DELIVERABLES) {
            deliverables.remove(deliverables.size() - 1);
        }
    }

    static Map<String, Object> normalizeDeliverable(Map<String, Object> deliverable,
                                                    String defaultProducer,
                                                    String defaultSubmissionVersion) {
        if (deliverable == null) {
            return null;
        }
        String path = trimToNull(asString(deliverable.get("path")));
        String rawAccessible = firstNonBlank(
                trimToNull(asString(deliverable.get("accessibleLocation"))),
                trimToNull(asString(deliverable.get("centerUrl"))),
                trimToNull(asString(deliverable.get("remoteUrl"))),
                trimToNull(asString(deliverable.get("url"))),
                trimToNull(asString(deliverable.get("repoRef"))),
                trimToNull(asString(deliverable.get("commitRef")))
        );
        String commitSha = trimToNull(asString(deliverable.get("commitSha")));
        String rawScope = trimToNull(asString(deliverable.get("availabilityScope")));

        String scope = resolveAvailabilityScope(rawScope, path, rawAccessible, commitSha);
        deliverable.put("availabilityScope", scope);

        String accessible = resolveAccessibleLocation(scope, path, rawAccessible, commitSha);
        if (accessible != null) {
            deliverable.put("accessibleLocation", accessible);
        }

        String submissionVersion = normalizeSubmissionVersion(deliverable.get("submissionVersion"));
        if (submissionVersion == null) {
            submissionVersion = normalizeSubmissionVersion(defaultSubmissionVersion);
        }
        if (submissionVersion == null && trimToNull(asString(deliverable.get("submissionId"))) != null) {
            submissionVersion = "v1";
        }
        if (submissionVersion != null) {
            deliverable.put("submissionVersion", submissionVersion);
        }

        String producer = resolveActorLabel(deliverable.get("producer"), deliverable.get("submitter"));
        if (producer == null) {
            producer = resolveActorLabel(deliverable.get("actor"), deliverable.get("agentId"));
        }
        if (producer == null) {
            producer = trimToNull(defaultProducer);
        }
        if (producer != null) {
            deliverable.put("producer", producer);
        }

        String verification = firstNonBlank(
                trimToNull(asString(deliverable.get("verificationSummary"))),
                trimToNull(asString(deliverable.get("verificationNotes")))
        );
        if (verification != null) {
            deliverable.put("verificationSummary", verification);
        }

        List<String> uncovered = collectUncoveredItems(deliverable);
        if (!uncovered.isEmpty()) {
            deliverable.put("uncoveredItems", uncovered);
        }
        return deliverable;
    }

    static String resolveAvailabilityScope(String rawScope,
                                           String path,
                                           String accessibleLocation,
                                           String commitSha) {
        String candidate = firstNonBlank(accessibleLocation, path);
        boolean hasRemoteCenter = isCenterPublishedRef(accessibleLocation) || isCenterPublishedRef(path);
        boolean hasRepoRef = isRepoRef(accessibleLocation) || isRepoRef(path)
                || (commitSha != null && isBlank(path) && isBlank(accessibleLocation));
        boolean looksLocal = isLocalOnlyLocation(candidate);

        if (rawScope != null) {
            String upper = rawScope.trim().toUpperCase(Locale.ROOT);
            if (SCOPE_LOCAL_ONLY.equals(upper)) {
                return SCOPE_LOCAL_ONLY;
            }
            if (SCOPE_CENTER_PUBLISHED.equals(upper)) {
                return hasRemoteCenter ? SCOPE_CENTER_PUBLISHED : SCOPE_LOCAL_ONLY;
            }
            if (SCOPE_REPO_REF.equals(upper)) {
                return (hasRepoRef || commitSha != null) ? SCOPE_REPO_REF : SCOPE_LOCAL_ONLY;
            }
        }
        if (hasRemoteCenter) {
            return SCOPE_CENTER_PUBLISHED;
        }
        if (hasRepoRef) {
            return SCOPE_REPO_REF;
        }
        if (looksLocal || candidate == null) {
            return SCOPE_LOCAL_ONLY;
        }
        return SCOPE_LOCAL_ONLY;
    }

    static String resolveAccessibleLocation(String scope,
                                            String path,
                                            String rawAccessible,
                                            String commitSha) {
        if (SCOPE_CENTER_PUBLISHED.equals(scope)) {
            if (isCenterPublishedRef(rawAccessible)) {
                return rawAccessible;
            }
            if (isCenterPublishedRef(path)) {
                return path;
            }
        }
        if (SCOPE_REPO_REF.equals(scope)) {
            if (isRepoRef(rawAccessible)) {
                return rawAccessible;
            }
            if (isRepoRef(path)) {
                return path;
            }
            if (commitSha != null) {
                return commitSha.startsWith("commit:") ? commitSha : ("commit:" + commitSha);
            }
        }
        if (path != null) {
            return path;
        }
        if (rawAccessible != null && !isLoopbackHttpUrl(rawAccessible)) {
            return rawAccessible;
        }
        return rawAccessible;
    }

    static boolean isCenterPublishedRef(String value) {
        String clean = trimToNull(value);
        if (clean == null) {
            return false;
        }
        if (GIT_HOST_REF_URL.matcher(clean).matches()) {
            return false;
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.startsWith("center://")
                || lower.startsWith("artifact://")
                || lower.startsWith("blob://")
                || lower.startsWith("s3://")
                || lower.startsWith("oss://")
                || lower.startsWith("gcs://")
                || lower.startsWith("/api/center/artifacts/")) {
            return true;
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return !isLoopbackHttpUrl(clean);
        }
        return false;
    }

    static boolean isRepoRef(String value) {
        String clean = trimToNull(value);
        if (clean == null) {
            return false;
        }
        if (GIT_HOST_REF_URL.matcher(clean).matches()) {
            return true;
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        return lower.startsWith("git:")
                || lower.startsWith("git://")
                || lower.startsWith("commit:")
                || lower.startsWith("branch:")
                || lower.startsWith("pr:")
                || lower.startsWith("pr#")
                || lower.startsWith("repo:")
                || lower.startsWith("refs/heads/")
                || lower.startsWith("refs/tags/")
                || lower.startsWith("origin/")
                || SHORT_COMMIT_SHA.matcher(clean).matches();
    }

    static boolean isLocalOnlyLocation(String value) {
        String clean = trimToNull(value);
        if (clean == null) {
            return true;
        }
        if (isCenterPublishedRef(clean) || isRepoRef(clean)) {
            return false;
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        return WINDOWS_DRIVE_PATH.matcher(clean).matches()
                || clean.startsWith("\\\\")
                || clean.startsWith("/")
                || lower.startsWith("file://")
                || lower.startsWith("sandbox:")
                || isLoopbackHttpUrl(clean)
                || !clean.contains("://");
    }

    static boolean isLoopbackHttpUrl(String value) {
        String clean = trimToNull(value);
        if (clean == null) {
            return false;
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return false;
        }
        try {
            String host = URI.create(clean).getHost();
            if (host == null) {
                return false;
            }
            String h = host.toLowerCase(Locale.ROOT);
            return "localhost".equals(h) || "127.0.0.1".equals(h) || "0.0.0.0".equals(h)
                    || "::1".equals(h) || "[::1]".equals(h);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    static String normalizeSubmissionVersion(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number) {
            int n = ((Number) raw).intValue();
            return n > 0 ? ("v" + n) : null;
        }
        String clean = trimToNull(String.valueOf(raw));
        if (clean == null) {
            return null;
        }
        if (clean.matches("^\\d+$")) {
            return "v" + clean;
        }
        if (clean.matches("^[vV]\\d+.*$")) {
            return "v" + clean.substring(1);
        }
        return clean;
    }

    @SuppressWarnings("unchecked")
    static String resolveActorLabel(Object primary, Object fallback) {
        String first = formatActorValue(primary);
        return first != null ? first : formatActorValue(fallback);
    }

    @SuppressWarnings("unchecked")
    private static String formatActorValue(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String) {
            return trimToNull((String) raw);
        }
        if (raw instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) raw;
            String kind = trimToNull(asString(m.get("kind")));
            String id = trimToNull(asString(m.get("id")));
            if (kind != null && id != null) {
                return kind.toLowerCase(Locale.ROOT) + ":" + id;
            }
            return firstNonBlank(id, kind);
        }
        return trimToNull(String.valueOf(raw));
    }

    static List<String> collectUncoveredItems(Map<String, Object> source) {
        if (source == null) {
            return Collections.emptyList();
        }
        LinkedHashSet<String> items = new LinkedHashSet<String>();
        appendStringItems(items, source.get("uncoveredItems"));
        appendStringItems(items, source.get("knownGaps"));
        appendStringItems(items, source.get("residualRisks"));
        return items.isEmpty() ? Collections.<String>emptyList() : new ArrayList<String>(items);
    }

    static List<Map<String, Object>> buildSubmissionDeliverables(Map<String, Object> submissionMap,
                                                                 String submissionVersion) {
        if (submissionMap == null) {
            return Collections.emptyList();
        }
        String subId = firstNonBlank(trimToNull(asString(submissionMap.get("submissionId"))), "sub");
        String taskId = trimToNull(asString(submissionMap.get("taskId")));
        String version = normalizeSubmissionVersion(submissionVersion);
        if (version == null) {
            version = normalizeSubmissionVersion(submissionMap.get("submissionVersion"));
        }
        if (version == null) {
            version = "v1";
        }
        String producer = resolveActorLabel(submissionMap.get("producer"), submissionMap.get("submitter"));
        String verification = firstNonBlank(
                trimToNull(asString(submissionMap.get("verificationSummary"))),
                trimToNull(asString(submissionMap.get("verificationNotes")))
        );
        List<String> uncovered = collectUncoveredItems(submissionMap);
        long createdAtMs = asLong(submissionMap.get("createdAtEpochMs"));
        if (createdAtMs <= 0L) {
            createdAtMs = asLong(submissionMap.get("createdAtMs"));
        }
        String commitSha = trimToNull(asString(submissionMap.get("commitSha")));

        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Object rawDeliverables = submissionMap.get("deliverables");
        int idx = 0;
        if (rawDeliverables instanceof Collection) {
            for (Object entry : (Collection<?>) rawDeliverables) {
                if (entry == null) {
                    continue;
                }
                Map<String, Object> dto = buildDeliverableDtoFromEntry(
                        entry, subId, taskId, version, producer, verification, uncovered, createdAtMs, idx++);
                if (dto != null) {
                    out.add(dto);
                }
            }
        }
        if (out.isEmpty() && commitSha != null) {
            Map<String, Object> commitDto = new LinkedHashMap<String, Object>();
            commitDto.put("id", subId + "-commit");
            commitDto.put("submissionId", subId);
            if (taskId != null) commitDto.put("taskId", taskId);
            commitDto.put("title", "commit:" + (commitSha.length() > 10 ? commitSha.substring(0, 10) : commitSha));
            commitDto.put("kind", "diff");
            commitDto.put("commitSha", commitSha);
            commitDto.put("accessibleLocation", "commit:" + commitSha);
            commitDto.put("availabilityScope", SCOPE_REPO_REF);
            if (createdAtMs > 0L) commitDto.put("createdAtMs", Long.valueOf(createdAtMs));
            if (verification != null) commitDto.put("verificationSummary", verification);
            if (!uncovered.isEmpty()) commitDto.put("uncoveredItems", new ArrayList<String>(uncovered));
            normalizeDeliverable(commitDto, producer, version);
            out.add(commitDto);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> buildDeliverableDtoFromEntry(Object entry,
                                                                    String subId,
                                                                    String taskId,
                                                                    String version,
                                                                    String producer,
                                                                    String verification,
                                                                    List<String> uncovered,
                                                                    long createdAtMs,
                                                                    int idx) {
        Map<String, Object> dto = new LinkedHashMap<String, Object>();
        if (entry instanceof Map) {
            dto.putAll((Map<String, Object>) entry);
        } else {
            String rawRef = trimToNull(String.valueOf(entry));
            if (rawRef == null) {
                return null;
            }
            String scope = resolveAvailabilityScope(null, rawRef, rawRef, null);
            dto.put("title", deriveTitleFromLocation(rawRef, scope));
            if (SCOPE_LOCAL_ONLY.equals(scope)) {
                dto.put("path", rawRef);
                String ext = TuiHostTools.extractFileExtension(rawRef);
                if (!ext.isEmpty()) {
                    dto.put("extension", ext);
                }
                dto.put("kind", TuiHostTools.inferDeliverableKind(null, ext));
            } else if (SCOPE_REPO_REF.equals(scope)) {
                dto.put("kind", "diff");
                dto.put("accessibleLocation", rawRef);
            } else {
                String ext = TuiHostTools.extractFileExtension(rawRef);
                if (!ext.isEmpty()) {
                    dto.put("extension", ext);
                }
                dto.put("kind", ext.isEmpty() ? "report" : TuiHostTools.inferDeliverableKind(null, ext));
                dto.put("accessibleLocation", rawRef);
            }
            dto.put("availabilityScope", scope);
        }
        if (isBlank(asString(dto.get("id")))) {
            dto.put("id", subId + "-d-" + idx);
        }
        dto.put("submissionId", subId);
        if (taskId != null && isBlank(asString(dto.get("taskId")))) {
            dto.put("taskId", taskId);
        }
        if (createdAtMs > 0L && dto.get("createdAtMs") == null) {
            dto.put("createdAtMs", Long.valueOf(createdAtMs));
        }
        if (verification != null && isBlank(asString(dto.get("verificationSummary")))) {
            dto.put("verificationSummary", verification);
        }
        if (!uncovered.isEmpty() && dto.get("uncoveredItems") == null) {
            dto.put("uncoveredItems", new ArrayList<String>(uncovered));
        }
        normalizeDeliverable(dto, producer, version);
        return dto;
    }

    private static String deriveTitleFromLocation(String rawRef, String scope) {
        if (SCOPE_REPO_REF.equals(scope)) {
            return rawRef;
        }
        String normalized = rawRef.replace('\\', '/');
        int queryIdx = normalized.indexOf('?');
        if (queryIdx >= 0) {
            normalized = normalized.substring(0, queryIdx);
        }
        int slash = normalized.lastIndexOf('/');
        String base = slash >= 0 && slash < normalized.length() - 1
                ? normalized.substring(slash + 1)
                : normalized;
        return base.isEmpty() ? rawRef : base;
    }

    static void restoreFromSessionEvents(List<Map<String, Object>> deliverables,
                                         List<SessionEvent> events,
                                         String sessionId) {
        if (deliverables == null) {
            return;
        }
        deliverables.clear();
        if (events == null || events.isEmpty()) {
            return;
        }
        for (SessionEvent ev : events) {
            if (ev == null || ev.getType() != SessionEventType.TOOL_RESULT) {
                continue;
            }
            Map<String, Object> payload = ev.getPayload();
            if (payload == null) {
                continue;
            }
            Object rawOutput = payload.get("output");
            if (!(rawOutput instanceof String)) {
                continue;
            }
            String outputStr = ((String) rawOutput).trim();
            if (!outputStr.startsWith("{") || !outputStr.contains("\"deliverable\"")) {
                continue;
            }
            ObjectNode root = CliJson.parseObjectOrNull(outputStr);
            if (root == null) {
                continue;
            }
            JsonNode delivNode = root.get("deliverable");
            if (delivNode == null || !delivNode.isObject()) {
                continue;
            }
            Map<String, Object> item = objectNodeToMap((ObjectNode) delivNode);
            if (item.isEmpty()) {
                continue;
            }
            String evTurnId = ev.getTurnId();
            register(deliverables, item, evTurnId, sessionId);
        }
    }

    static void pruneForRemainingTurnIds(List<Map<String, Object>> deliverables,
                                         List<Map<String, Object>> trajectoryEntries) {
        if (deliverables == null || deliverables.isEmpty()) {
            return;
        }
        Set<String> validTurnIds = new HashSet<String>();
        if (trajectoryEntries != null) {
            for (Map<String, Object> entry : trajectoryEntries) {
                if (entry == null) {
                    continue;
                }
                String turnId = asString(entry.get("turnId")).trim();
                if (!turnId.isEmpty()) {
                    validTurnIds.add(turnId);
                }
            }
        }
        List<Map<String, Object>> retained = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> d : deliverables) {
            String turnId = asString(d.get("turnId")).trim();
            if (turnId.isEmpty() || validTurnIds.contains(turnId)) {
                retained.add(d);
            }
        }
        deliverables.clear();
        deliverables.addAll(retained);
    }

    private static Map<String, Object> objectNodeToMap(ObjectNode node) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            Object converted = jsonNodeToPlain(entry.getValue());
            if (converted != null) {
                out.put(entry.getKey(), converted);
            }
        }
        return out;
    }

    private static Object jsonNodeToPlain(JsonNode val) {
        if (val == null || val.isNull()) {
            return null;
        }
        if (val.isTextual()) {
            return val.asText();
        }
        if (val.isIntegralNumber()) {
            return Long.valueOf(val.asLong());
        }
        if (val.isFloatingPointNumber()) {
            return Double.valueOf(val.asDouble());
        }
        if (val.isBoolean()) {
            return Boolean.valueOf(val.asBoolean());
        }
        if (val.isArray()) {
            List<Object> list = new ArrayList<Object>(val.size());
            for (JsonNode child : val) {
                Object c = jsonNodeToPlain(child);
                if (c != null) {
                    list.add(c);
                }
            }
            return list;
        }
        if (val.isObject()) {
            return objectNodeToMap((ObjectNode) val);
        }
        return null;
    }

    private static void appendStringItems(Set<String> target, Object raw) {
        if (raw == null) {
            return;
        }
        if (raw instanceof String) {
            String s = trimToNull((String) raw);
            if (s != null) {
                target.add(s);
            }
            return;
        }
        if (raw instanceof Collection) {
            for (Object item : (Collection<?>) raw) {
                if (item != null) {
                    String s = trimToNull(String.valueOf(item));
                    if (s != null) {
                        target.add(s);
                    }
                }
            }
        }
    }

    private static long asLong(Object raw) {
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        if (raw instanceof String) {
            try {
                return Long.parseLong(((String) raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            String clean = trimToNull(v);
            if (clean != null) {
                return clean;
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
