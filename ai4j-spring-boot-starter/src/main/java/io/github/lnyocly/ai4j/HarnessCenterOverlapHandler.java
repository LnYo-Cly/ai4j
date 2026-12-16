package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.HarnessRelationSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.RelationRecord;
import io.github.lnyocly.ai4j.harness.RelationType;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapReport;
import io.github.lnyocly.ai4j.harness.TaskSurfaceOverlapEngine;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import org.springframework.http.ResponseEntity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Focused handler for RFC #4998 task surface overlap preview/query and relation serialization
 * endpoints in Harness Center, extracted from {@link HarnessCenterGovernanceHandler} to preserve
 * modular file-size ceilings.
 */
final class HarnessCenterOverlapHandler {

    private final HarnessCenterSupport support;

    HarnessCenterOverlapHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    SurfaceOverlapReport previewOverlaps(String authorization, String tenantHeader, Map<String, Object> body) {
        final Map<String, Object> payload = body == null ? Collections.<String, Object>emptyMap() : body;
        ZeroCredentialGuard.validatePayload(payload);
        final String scope = HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(payload.get("scopeKey")),
                HarnessCenterSupport.asString(payload.get("scope")));
        final String projectId = HarnessProjectScopeGuard.normalizeProjectId(scope);
        return support.executeAsUser(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(payload.get("tenantId")), tenantHeader),
                AuthAction.READ_LEDGER, "task_overlap", null, null, null, projectId,
                new HarnessCenterSupport.AuthenticatedSupplier<SurfaceOverlapReport>() {
                    @Override
                    public SurfaceOverlapReport execute(AuthPrincipal principal) {
                        return support.gateway.previewCreateTaskOverlaps(
                                HarnessCenterSupport.trimToNull(scope),
                                HarnessCenterSupport.asString(payload.get("title")),
                                HarnessCenterSupport.asString(payload.get("goal")),
                                HarnessCenterSupport.asString(payload.get("plan")),
                                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("parentTaskId"))),
                                HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("excludeTaskId"))));
                    }
                });
    }

    Map<String, Object> taskOverlaps(String authorization, String tenantHeader, String tenantParam, final String taskId) {
        return support.executeAsUser(authorization, HarnessCenterSupport.firstNonBlank(tenantParam, tenantHeader),
                AuthAction.READ_LEDGER, "task_overlap", taskId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        SurfaceOverlapReport report = support.gateway.findTaskSurfaceOverlaps(taskId);
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("taskId", taskId);
                        out.put("overlaps", report.getOverlaps());
                        out.put("truncated", Boolean.valueOf(report.isTruncated()));
                        out.put("candidateCount", Integer.valueOf(report.getCandidateCount()));
                        out.put("cap", Integer.valueOf(report.getCap()));
                        out.put("collisionContextXml", TaskSurfaceOverlapEngine.renderCollisionContextXml(report));
                        return out;
                    }
                });
    }

    ResponseEntity<Map<String, Object>> createRelation(String authorization,
                                                       String idemHeader,
                                                       String tenantHeader,
                                                       final Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("relation payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idem = support.requireIdempotencyKey(idemHeader, HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final RelationType type = HarnessCenterSupport.parseEnum(RelationType.class,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("type")), "DEPENDS_ON"), "type");
        final EntityKind fromKind = HarnessCenterSupport.parseEnum(EntityKind.class,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("fromKind")), "TASK"), "fromKind");
        final EntityKind toKind = HarnessCenterSupport.parseEnum(EntityKind.class,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("toKind")), "TASK"), "toKind");
        final String fromId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("fromId")), HarnessCenterSupport.asString(body.get("taskId"))));
        final String toId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.firstNonBlank(
                HarnessCenterSupport.asString(body.get("toId")), HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("targetTaskId")),
                        HarnessCenterSupport.asString(body.get("dependencyTaskId")))));
        if (fromId == null || toId == null) {
            throw new HarnessValidationException("fromId and toId are required");
        }
        return support.executeIdempotentWrite(authorization,
                HarnessCenterSupport.firstNonBlank(HarnessCenterSupport.asString(body.get("tenantId")), tenantHeader),
                AuthAction.UPDATE_TASK, "relation", fromId + "->" + toId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        String direct = HarnessProjectScopeGuard.normalizeProjectId(
                                HarnessCenterSupport.asString(body.get("scopeKey")));
                        if (direct != null) {
                            return direct;
                        }
                        String fromPid = HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, fromId);
                        return fromPid != null ? fromPid : HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, toId);
                    }
                },
                "relations:create", idem,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        RelationRecord rel = support.gateway.addRelation(HarnessRelationSpec.builder()
                                .scopeKey(HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey"))))
                                .type(type).fromKind(fromKind).fromId(fromId).toKind(toKind).toId(toId)
                                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                                .build(), principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("relation", rel);
                        return new HarnessCenterSupport.MutationResult(rel.getRelationId(), out);
                    }
                });
    }
}
