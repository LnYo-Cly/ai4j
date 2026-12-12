package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessRelationSpec;
import io.github.lnyocly.ai4j.harness.RelationRecord;
import io.github.lnyocly.ai4j.harness.RelationType;
import io.github.lnyocly.ai4j.harness.SupervisoryAgenda;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapAdvisory;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapReport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskSurfaceOverlapEngine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Built-in SDK Harness overlap bridge helpers for {@link HarnessControlPlaneService},
 * {@link HarnessRuntimeOrchestrator}, and {@link HarnessAmbientDaemon} (zero external CLI dependency).
 */
final class HarnessOverlapBridgeSupport {

    private HarnessOverlapBridgeSupport() {
    }

    static void enrichOverview(Map<String, Object> out, SupervisoryAgenda agenda) {
        if (out == null) {
            return;
        }
        List<SurfaceOverlapAdvisory> raw = agenda == null || agenda.getSurfaceOverlaps() == null
                ? Collections.<SurfaceOverlapAdvisory>emptyList()
                : agenda.getSurfaceOverlaps();
        out.put("surfaceOverlaps", toPlainOverlapList(raw));
        out.put("surfaceOverlapsTruncated",
                Boolean.valueOf(agenda != null && agenda.isSurfaceOverlapsTruncated()));
        SessionTaskRecoverySupport.enrichOverviewMaps(out);
    }

    static Map<String, Object> previewCreateOverlaps(HarnessCommandGateway gateway,
                                                     String defaultScopeKey,
                                                     ObjectNode params) {
        String scope = optStr(params, "scopeKey");
        if (scope == null) {
            scope = optStr(params, "scope");
        }
        if (scope == null) {
            scope = defaultScopeKey;
        }
        SurfaceOverlapReport report = gateway.previewCreateTaskOverlaps(
                scope,
                optStr(params, "title"),
                optStr(params, "goal"),
                optStr(params, "plan"),
                optStr(params, "parentTaskId"));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("overlaps", toPlainOverlapList(report.getOverlaps()));
        out.put("truncated", Boolean.valueOf(report.isTruncated()));
        out.put("candidateCount", Integer.valueOf(report.getCandidateCount()));
        out.put("cap", Integer.valueOf(report.getCap()));
        return out;
    }

    static void attachCreateReceiptOverlaps(Map<String, Object> res,
                                            HarnessCommandGateway gateway,
                                            String scopeKey,
                                            TaskRecord created,
                                            String parentTaskId) {
        if (res == null || gateway == null || created == null) {
            return;
        }
        try {
            SurfaceOverlapReport report = gateway.previewCreateTaskOverlaps(
                    scopeKey, created.getTitle(), created.getGoal(), created.getPlan(),
                    parentTaskId, created.getTaskId());
            List<SurfaceOverlapAdvisory> filtered = new ArrayList<SurfaceOverlapAdvisory>();
            for (SurfaceOverlapAdvisory ov : report.getOverlaps()) {
                if (ov != null && !created.getTaskId().equals(ov.getTargetTaskId())) {
                    filtered.add(ov);
                }
            }
            res.put("overlappingTasks", toPlainOverlapList(filtered));
            res.put("overlapsTruncated", Boolean.valueOf(report.isTruncated()));
        } catch (RuntimeException ignored) {
            res.put("overlappingTasks", Collections.emptyList());
            res.put("overlapsTruncated", Boolean.FALSE);
        }
    }

    static Map<String, Object> addTaskRelation(HarnessCommandGateway gateway,
                                               String scopeKey,
                                               ObjectNode params,
                                               HarnessActor actor,
                                               Runnable onChanged) {
        String rawType = optStr(params, "type");
        RelationType type = rawType == null
                ? RelationType.DEPENDS_ON
                : RelationType.valueOf(rawType.trim().toUpperCase(Locale.ROOT));
        String fromId = firstNonNull(optStr(params, "fromId"), optStr(params, "taskId"));
        String toId = firstNonNull(optStr(params, "toId"),
                firstNonNull(optStr(params, "targetTaskId"), optStr(params, "dependencyTaskId")));
        if (fromId == null || toId == null) {
            throw new IllegalArgumentException("fromId and toId are required");
        }
        String rawFromKind = optStr(params, "fromKind");
        String rawToKind = optStr(params, "toKind");
        EntityKind fromKind = rawFromKind == null
                ? EntityKind.TASK
                : EntityKind.valueOf(rawFromKind.trim().toUpperCase(Locale.ROOT));
        EntityKind toKind = rawToKind == null
                ? EntityKind.TASK
                : EntityKind.valueOf(rawToKind.trim().toUpperCase(Locale.ROOT));
        RelationRecord rel = gateway.addRelation(HarnessRelationSpec.builder()
                .scopeKey(scopeKey)
                .type(type)
                .fromKind(fromKind)
                .fromId(fromId)
                .toKind(toKind)
                .toId(toId)
                .build(), actor);
        if (onChanged != null) {
            onChanged.run();
        }
        SurfaceOverlapReport fresh = gateway.projectSurfaceOverlaps(scopeKey);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("relation", HarnessJson.parseMap(HarnessJson.toJson(rel)));
        out.put("surfaceOverlaps", toPlainOverlapList(fresh.getOverlaps()));
        out.put("surfaceOverlapsTruncated", Boolean.valueOf(fresh.isTruncated()));
        return out;
    }

    static String appendCollisionContext(HarnessCommandGateway gateway, String taskId, String workerPrompt) {
        if (gateway == null || taskId == null || taskId.trim().isEmpty()) {
            return workerPrompt;
        }
        try {
            SurfaceOverlapReport report = gateway.findTaskSurfaceOverlaps(taskId);
            String xml = TaskSurfaceOverlapEngine.renderCollisionContextXml(report);
            if (xml == null || xml.isEmpty()) {
                return workerPrompt;
            }
            return (workerPrompt == null ? "" : workerPrompt) + "\n\n" + xml;
        } catch (RuntimeException ignored) {
            return workerPrompt;
        }
    }

    @SuppressWarnings("unchecked")
    static void attachSubmissionDeliverables(ObjectNode subP, Map<String, Object> diffInfo) {
        if (subP == null || diffInfo == null) {
            return;
        }
        Object rawFiles = diffInfo.get("files");
        if (!(rawFiles instanceof List)) {
            return;
        }
        List<?> files = (List<?>) rawFiles;
        if (files.isEmpty()) {
            return;
        }
        ArrayNode arr = CliJson.newArray();
        List<String> normalizedRefs = new ArrayList<String>(files.size());
        for (Object item : files) {
            if (item != null) {
                String path = String.valueOf(item).trim();
                if (!path.isEmpty()) {
                    arr.add(path);
                    normalizedRefs.add(path);
                }
            }
        }
        if (arr.size() > 0) {
            subP.set("deliverables", arr);
            Map<String, Object> syntheticSub = new LinkedHashMap<String, Object>();
            String subId = firstNonNull(optStr(subP, "submissionId"), "sub-draft");
            syntheticSub.put("submissionId", subId);
            String taskId = optStr(subP, "taskId");
            if (taskId != null) syntheticSub.put("taskId", taskId);
            String version = SessionDeliverableSupport.normalizeSubmissionVersion(optStr(subP, "submissionVersion"));
            if (version == null) version = "v1";
            syntheticSub.put("submissionVersion", version);
            String producer = firstNonNull(optStr(subP, "producer"), optStr(subP, "actor"));
            if (producer != null) syntheticSub.put("producer", producer);
            String verify = firstNonNull(optStr(subP, "verificationSummary"), optStr(subP, "verificationNotes"));
            if (verify != null) syntheticSub.put("verificationSummary", verify);
            String commitSha = optStr(subP, "commitSha");
            if (commitSha != null) syntheticSub.put("commitSha", commitSha);
            syntheticSub.put("deliverables", normalizedRefs);
            List<String> uncovered = extractArrayStrings(subP, "uncoveredItems");
            uncovered.addAll(extractArrayStrings(subP, "knownGaps"));
            uncovered.addAll(extractArrayStrings(subP, "residualRisks"));
            if (!uncovered.isEmpty()) {
                syntheticSub.put("uncoveredItems", uncovered);
            }
            List<Map<String, Object>> dtos = SessionDeliverableSupport.buildSubmissionDeliverables(syntheticSub, version);
            if (!dtos.isEmpty()) {
                subP.set("deliverableDtos", CliJson.valueToTree(dtos));
                if (!subP.has("submissionVersion")) {
                    subP.put("submissionVersion", version);
                }
            }
        }
    }

    private static List<String> extractArrayStrings(ObjectNode node, String key) {
        List<String> out = new ArrayList<String>();
        if (node == null || !node.has(key) || !node.get(key).isArray()) {
            return out;
        }
        for (com.fasterxml.jackson.databind.JsonNode child : node.get(key)) {
            if (child != null && !child.isNull()) {
                String v = child.asText();
                if (v != null && !v.trim().isEmpty()) {
                    out.add(v.trim());
                }
            }
        }
        return out;
    }

    static String appendAmbientWakeDigest(HarnessCommandGateway gateway, String scopeKey, String prompt) {
        if (gateway == null || prompt == null) {
            return prompt;
        }
        try {
            String digest = gateway.buildResidentWakeDigest(scopeKey);
            if (digest == null || digest.isEmpty()) {
                return prompt;
            }
            return prompt + "\n\n" + digest;
        } catch (RuntimeException ignored) {
            return prompt;
        }
    }

    private static List<Map<String, Object>> toPlainOverlapList(List<SurfaceOverlapAdvisory> items) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(items.size());
        for (SurfaceOverlapAdvisory item : items) {
            if (item != null) {
                out.add(HarnessJson.parseMap(HarnessJson.toJson(item)));
            }
        }
        return out;
    }

    private static String optStr(ObjectNode params, String key) {
        if (params == null || key == null || !params.has(key) || params.get(key).isNull()) {
            return null;
        }
        String v = params.get(key).asText();
        return v == null || v.trim().isEmpty() ? null : v.trim();
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}
