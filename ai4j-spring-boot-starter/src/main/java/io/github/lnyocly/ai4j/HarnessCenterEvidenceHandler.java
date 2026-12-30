package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.github.lnyocly.ai4j.HarnessCenterProtocolSupport.firstString;
import static io.github.lnyocly.ai4j.HarnessCenterSupport.firstNonBlank;
import static io.github.lnyocly.ai4j.HarnessProjectScopeGuard.normalizeProjectId;

/** Uses the shared knowledge write permission and project-scoped idempotency receipts. */
final class HarnessCenterEvidenceHandler {
    private final HarnessCenterSupport support;

    HarnessCenterEvidenceHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    ResponseEntity<Map<String, Object>> create(HttpHeaders headers, Map<String, Object> body) {
        if (body == null) throw new HarnessValidationException("evidence payload is required");
        ZeroCredentialGuard.validatePayload(body);
        String key = support.requireIdempotencyKey(HarnessCenterProtocolSupport.idempotencyHeader(headers),
                firstString(body, "idempotencyKey"));
        String task = firstString(body, "taskId");
        String execution = firstString(body, "executionId");
        String id = firstString(body, "evidenceId");
        String scope = firstString(body, "scopeKey", "projectId");
        String tenant = firstNonBlank(firstString(body, "tenantId"), HarnessCenterProtocolSupport.tenantHeader(headers));
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers), tenant,
                AuthAction.RECORD_FACT, "evidence", id, null, null,
                principal -> project(scope, task, execution), principal -> {
                    String project = project(scope, task, execution);
                    if (project == null) throw new HarnessValidationException("evidence project is required");
                    return support.runIdempotentInActiveContext(principal, "evidence:create:" + project, key, actor -> {
                        HarnessEvidenceSpec spec = HarnessEvidenceSpec.builder()
                                .scopeKey(firstNonBlank(scope, project)).taskId(task).executionId(execution).evidenceId(id)
                                .kind(firstString(body, "kind")).summary(firstString(body, "summary"))
                                .location(firstString(body, "location")).contentRef(firstString(body, "contentRef")).build();
                        EvidenceRecord item = support.gateway.recordEvidence(spec, actor.toHarnessActor());
                        Map<String, Object> result = new LinkedHashMap<>();
                        result.put("evidence", item);
                        result.put("evidenceId", item.getEvidenceId());
                        return new HarnessCenterSupport.MutationResult(item.getEvidenceId(), result);
                    });
                });
    }

    Map<String, Object> list(HttpHeaders headers, Map<String, String> query, String pathTask) {
        String scope = firstNonBlank(query.get("scope"), firstNonBlank(query.get("scopeKey"), query.get("projectId")));
        String task = firstNonBlank(pathTask, query.get("taskId"));
        String tenant = firstNonBlank(query.get("tenantId"), HarnessCenterProtocolSupport.tenantHeader(headers));
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers), tenant,
                AuthAction.READ_LEDGER, "evidence", null, null, null,
                principal -> project(scope, task, null), principal -> {
                    HarnessProjectScopeGuard.VisibilityScope visibility = scope != null || task != null ? null
                            : HarnessProjectScopeGuard.resolveVisibility(support.authorizer, principal.getTenantId(), principal);
                    List<EvidenceRecord> items = new ArrayList<>();
                    for (EvidenceRecord item : support.gateway.listEvidenceInScope(scope)) {
                        if (task != null && !task.equals(item.getTaskId())) continue;
                        if (scope != null && !scope.equals(item.getScopeKey())) continue;
                        if (visibility != null && visibility.needsFiltering()
                                && !visibility.canAccessProject(item.getScopeKey())) continue;
                        items.add(item);
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("count", items.size());
                    result.put("items", items);
                    result.put("evidence", items);
                    return result;
                });
    }

    // Resolve links inside the authenticated tenant before checking membership or replaying a write.
    private String project(String scope, String task, String execution) {
        String project = normalizeProjectId(scope);
        if (task != null) project = linkedProject(project, HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, task));
        if (execution != null) project = linkedProject(project,
                HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, execution));
        return project;
    }

    private static String linkedProject(String project, String linked) {
        if (linked == null || (project != null && !project.equals(linked))) {
            throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "evidence must belong to the requested project");
        }
        return linked;
    }
}
