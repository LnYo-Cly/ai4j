package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.DecisionClaim;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.DecisionStatus;
import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.EscalationStatus;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessDecisionSpec;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;
import io.github.lnyocly.ai4j.harness.HarnessFactSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.ReadSetEntry;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hub shared-ledger REST handler exposing {@code POST /escalations}, {@code Facts},
 * {@code Decisions}, and {@code ReadSet} read/write endpoints over the authoritative
 * tenant-fenced Harness ledger (reusing existing FORCE RLS entity tables).
 */
final class HarnessCenterLedgerHandler {

    private final HarnessCenterSupport support;

    HarnessCenterLedgerHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    // ---- Escalations ----

    ResponseEntity<Map<String, Object>> createEscalation(HttpHeaders headers, Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("escalation payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String taskId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId")));
        final String executionId = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(body.get("executionId")));
        final String scopeKey = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey")));
        final String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("projectId")));
        final String escalationId = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(body.get("escalationId")));
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("tenantId")), HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.RAISE_ESCALATION, "escalation", escalationId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        String direct = HarnessProjectScopeGuard.normalizeProjectId(
                                HarnessCenterSupport.firstNonBlank(scopeKey, projectId));
                        if (direct != null) {
                            return direct;
                        }
                        String fromTask = HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                        return fromTask != null ? fromTask
                                : HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
                    }
                },
                "escalations:create", idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        HarnessEscalateSpec spec = HarnessEscalateSpec.builder()
                                .escalationId(escalationId)
                                .scopeKey(scopeKey)
                                .taskId(taskId)
                                .executionId(executionId)
                                .targetActorId(HarnessCenterProtocolSupport.firstString(
                                        body, "targetActorId", "targetActor", "target"))
                                .question(HarnessCenterProtocolSupport.firstString(body, "question", "prompt"))
                                .recommend(HarnessCenterProtocolSupport.firstString(
                                        body, "recommend", "recommendation"))
                                .reason(HarnessCenterProtocolSupport.firstString(body, "reason", "rationale"))
                                .createWait(HarnessCenterSupport.asBoolean(body.get("createWait"), true))
                                .options(HarnessCenterSupport.asStringList(body.get("options")))
                                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                                .build();
                        EscalationRecord escalation = support.gateway.escalate(spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("escalation", escalation);
                        out.put("escalationId", escalation.getEscalationId());
                        out.put("status", escalation.getStatus() == null ? null : escalation.getStatus().name());
                        out.put("waitId", escalation.getWaitId());
                        return new HarnessCenterSupport.MutationResult(escalation.getEscalationId(), out);
                    }
                });
    }

    Map<String, Object> listEscalations(HttpHeaders headers, Map<String, String> query) {
        final String scope = HarnessCenterSupport.trimToNull(
                HarnessCenterProtocolSupport.firstString(queryMap(query), "scope", "projectId"));
        final String scopedProjectId = HarnessProjectScopeGuard.normalizeProjectId(scope);
        final EscalationStatus statusFilter = HarnessCenterSupport.parseEnum(
                EscalationStatus.class, HarnessCenterProtocolSupport.query(query, "status"), "escalation status");
        final String taskIdFilter = HarnessCenterSupport.trimToNull(HarnessCenterProtocolSupport.query(query, "taskId"));
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "escalation", null, null, null, scopedProjectId,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<EscalationRecord> raw = support.gateway.listEscalations(scope);
                        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
                        HarnessProjectScopeGuard.VisibilityScope visibility = scopedProjectId != null
                                ? null : HarnessProjectScopeGuard.resolveVisibility(
                                        support.authorizer, principal.getTenantId(), principal);
                        for (EscalationRecord escalation : raw) {
                            if (escalation == null) {
                                continue;
                            }
                            if (statusFilter != null && escalation.getStatus() != statusFilter) {
                                continue;
                            }
                            if (taskIdFilter != null && !taskIdFilter.equals(escalation.getTaskId())) {
                                continue;
                            }
                            if (visibility != null && visibility.needsFiltering()) {
                                String pid = HarnessProjectScopeGuard.resolveEscalationProjectId(
                                        support.gateway, escalation.getEscalationId());
                                if (pid == null || !visibility.canAccessProject(pid)) {
                                    continue;
                                }
                            }
                            Map<String, Object> item = new LinkedHashMap<String, Object>();
                            item.put("escalation", escalation);
                            item.put("escalationId", escalation.getEscalationId());
                            item.put("taskId", escalation.getTaskId());
                            item.put("executionId", escalation.getExecutionId());
                            item.put("scopeKey", escalation.getScopeKey());
                            item.put("status", escalation.getStatus() == null ? null : escalation.getStatus().name());
                            item.put("question", escalation.getQuestion());
                            item.put("createdAtEpochMs", Long.valueOf(escalation.getCreatedAtEpochMs()));
                            items.add(item);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("count", Integer.valueOf(items.size()));
                        out.put("items", items);
                        out.put("escalations", items);
                        return out;
                    }
                });
    }

    Map<String, Object> getEscalation(HttpHeaders headers, Map<String, String> query, final String escalationId) {
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "escalation", escalationId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveEscalationProjectId(support.gateway, escalationId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        EscalationRecord escalation = support.gateway.getEscalation(escalationId);
                        if (escalation == null) {
                            throw new HarnessValidationException(
                                    HarnessCenterProtocolSupport.ERROR_ESCALATION_NOT_FOUND,
                                    "escalation not found: " + escalationId);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("escalation", escalation);
                        out.put("escalationId", escalation.getEscalationId());
                        return out;
                    }
                });
    }

    // ---- Facts ----

    ResponseEntity<Map<String, Object>> createFact(HttpHeaders headers, Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("fact payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String scopeKey = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey")));
        final String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("projectId")));
        final String taskId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId")));
        final String factId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("factId")));
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("tenantId")), HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.RECORD_FACT, "fact", factId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        String direct = HarnessProjectScopeGuard.normalizeProjectId(
                                HarnessCenterSupport.firstNonBlank(scopeKey, projectId));
                        return direct != null ? direct
                                : HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "facts:create", idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        String typedPayloadJson = HarnessCenterSupport.trimToNull(
                                HarnessCenterSupport.asString(body.get("typedPayloadJson")));
                        if (typedPayloadJson == null && body.get("typedPayload") != null) {
                            typedPayloadJson = HarnessJson.toJson(body.get("typedPayload"));
                        }
                        HarnessFactSpec spec = HarnessFactSpec.builder()
                                .factId(factId)
                                .scopeKey(scopeKey)
                                .taskId(taskId)
                                .statement(HarnessCenterProtocolSupport.firstString(
                                        body, "statement", "text", "claim"))
                                .source(HarnessCenterSupport.trimToNull(
                                        HarnessCenterSupport.asString(body.get("source"))))
                                .confidence(HarnessCenterSupport.trimToNull(
                                        HarnessCenterSupport.asString(body.get("confidence"))))
                                .factTypeId(HarnessCenterSupport.trimToNull(
                                        HarnessCenterSupport.asString(body.get("factTypeId"))))
                                .factTypeVersion(HarnessCenterSupport.asInt(body.get("factTypeVersion"), 0))
                                .typedPayloadJson(typedPayloadJson)
                                .observedCommit(HarnessCenterSupport.trimToNull(
                                        HarnessCenterSupport.asString(body.get("observedCommit"))))
                                .evidenceIds(HarnessCenterSupport.asStringList(body.get("evidenceIds")))
                                .metadata(HarnessCenterSupport.asObjectMap(body.get("metadata")))
                                .build();
                        FactRecord fact = support.gateway.recordFact(spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("fact", fact);
                        out.put("factId", fact.getFactId());
                        return new HarnessCenterSupport.MutationResult(fact.getFactId(), out);
                    }
                });
    }

    Map<String, Object> listFacts(HttpHeaders headers, Map<String, String> query) {
        final String scope = HarnessCenterSupport.trimToNull(
                HarnessCenterProtocolSupport.firstString(queryMap(query), "scope", "projectId"));
        final String scopedProjectId = HarnessProjectScopeGuard.normalizeProjectId(scope);
        final String taskIdFilter = HarnessCenterSupport.trimToNull(HarnessCenterProtocolSupport.query(query, "taskId"));
        final String statusFilter = HarnessCenterSupport.trimToNull(HarnessCenterProtocolSupport.query(query, "status"));
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "fact", null, null, null, scopedProjectId,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<FactRecord> facts = support.gateway.listFactsInScope(scope);
                        HarnessProjectScopeGuard.VisibilityScope visibility = scopedProjectId != null
                                ? null : HarnessProjectScopeGuard.resolveVisibility(
                                        support.authorizer, principal.getTenantId(), principal);
                        List<FactRecord> filtered = new ArrayList<FactRecord>();
                        for (FactRecord fact : facts) {
                            if (fact == null) {
                                continue;
                            }
                            if (taskIdFilter != null && !taskIdFilter.equals(fact.getTaskId())) {
                                continue;
                            }
                            if (statusFilter != null) {
                                String current = fact.isValid() ? "VALID" : "INVALIDATED";
                                if (!statusFilter.equalsIgnoreCase(current)) {
                                    continue;
                                }
                            }
                            if (visibility != null && visibility.needsFiltering()
                                    && !visibility.canAccessProject(fact.getScopeKey())) {
                                continue;
                            }
                            filtered.add(fact);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("count", Integer.valueOf(filtered.size()));
                        out.put("items", filtered);
                        out.put("facts", filtered);
                        return out;
                    }
                });
    }

    Map<String, Object> getFact(HttpHeaders headers, Map<String, String> query, final String factId) {
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "fact", factId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return resolveFactProject(factId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        HarnessEntityRecord row = support.gateway.incrementalStore().getEntity(
                                HarnessEntityIndex.TYPE_FACT, factId);
                        FactRecord fact = row == null ? null : row.decode(FactRecord.class);
                        if (fact == null) {
                            throw new HarnessValidationException(
                                    HarnessCenterProtocolSupport.ERROR_FACT_NOT_FOUND,
                                    "fact not found: " + factId);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("fact", fact);
                        out.put("factId", fact.getFactId());
                        return out;
                    }
                });
    }

    ResponseEntity<Map<String, Object>> invalidateFact(HttpHeaders headers,
                                                       final String factId,
                                                       Map<String, Object> body) {
        final Map<String, Object> payload = HarnessCenterProtocolSupport.safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final String reason = HarnessCenterProtocolSupport.firstString(payload, "reason", "rationale");
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(payload.get("tenantId")),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.RECORD_FACT, "fact", factId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return resolveFactProject(factId);
                    }
                },
                "facts:invalidate:" + factId, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        FactRecord fact = support.gateway.invalidateFact(
                                factId, reason, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("fact", fact);
                        out.put("factId", fact.getFactId());
                        return new HarnessCenterSupport.MutationResult(fact.getFactId(), out);
                    }
                });
    }

    // ---- Decisions ----

    ResponseEntity<Map<String, Object>> createDecision(HttpHeaders headers, Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("decision payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String scopeKey = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("scopeKey")));
        final String projectId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("projectId")));
        final String taskId = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("taskId")));
        final String decisionId = HarnessCenterSupport.trimToNull(
                HarnessCenterSupport.asString(body.get("decisionId")));
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("tenantId")),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.PROPOSE_DECISION, "decision", decisionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        String direct = HarnessProjectScopeGuard.normalizeProjectId(
                                HarnessCenterSupport.firstNonBlank(scopeKey, projectId));
                        return direct != null ? direct
                                : HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "decisions:create", idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        HarnessDecisionSpec spec = HarnessDecisionSpec.builder()
                                .decisionId(decisionId)
                                .scopeKey(scopeKey)
                                .taskId(taskId)
                                .question(HarnessCenterProtocolSupport.firstString(
                                        body, "question", "title", "prompt"))
                                .chosenOption(HarnessCenterProtocolSupport.firstString(
                                        body, "chosen", "chosenOption", "decision"))
                                .rejected(HarnessCenterSupport.asStringList(body.get("rejected")))
                                .claims(HarnessCenterSupport.convertList(body.get("claims"), DecisionClaim.class))
                                .rationale(HarnessCenterProtocolSupport.firstString(body, "rationale", "reason"))
                                .factIds(HarnessCenterSupport.asStringList(body.get("factIds")))
                                .evidenceIds(HarnessCenterSupport.asStringList(body.get("evidenceIds")))
                                .build();
                        DecisionRecord decision = support.gateway.proposeDecision(
                                spec, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("decision", decision);
                        out.put("decisionId", decision.getDecisionId());
                        return new HarnessCenterSupport.MutationResult(decision.getDecisionId(), out);
                    }
                });
    }

    Map<String, Object> listDecisions(HttpHeaders headers, Map<String, String> query) {
        final String scope = HarnessCenterSupport.trimToNull(
                HarnessCenterProtocolSupport.firstString(queryMap(query), "scope", "projectId"));
        final String scopedProjectId = HarnessProjectScopeGuard.normalizeProjectId(scope);
        final String taskIdFilter = HarnessCenterSupport.trimToNull(HarnessCenterProtocolSupport.query(query, "taskId"));
        final String statusFilter = HarnessCenterSupport.trimToNull(HarnessCenterProtocolSupport.query(query, "status"));
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "decision", null, null, null, scopedProjectId,
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        List<DecisionRecord> decisions = support.gateway.listDecisionsInScope(scope);
                        HarnessProjectScopeGuard.VisibilityScope visibility = scopedProjectId != null
                                ? null : HarnessProjectScopeGuard.resolveVisibility(
                                        support.authorizer, principal.getTenantId(), principal);
                        List<DecisionRecord> filtered = new ArrayList<DecisionRecord>();
                        for (DecisionRecord decision : decisions) {
                            if (decision == null) {
                                continue;
                            }
                            if (taskIdFilter != null && !taskIdFilter.equals(decision.getTaskId())) {
                                continue;
                            }
                            if (statusFilter != null && (decision.getStatus() == null
                                    || !statusFilter.equalsIgnoreCase(decision.getStatus().name()))) {
                                continue;
                            }
                            if (visibility != null && visibility.needsFiltering()
                                    && !visibility.canAccessProject(decision.getScopeKey())) {
                                continue;
                            }
                            filtered.add(decision);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("count", Integer.valueOf(filtered.size()));
                        out.put("items", filtered);
                        out.put("decisions", filtered);
                        return out;
                    }
                });
    }

    Map<String, Object> getDecision(HttpHeaders headers, Map<String, String> query, final String decisionId) {
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "decision", decisionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return resolveDecisionProject(decisionId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        HarnessEntityRecord row = support.gateway.incrementalStore().getEntity(
                                HarnessEntityIndex.TYPE_DECISION, decisionId);
                        DecisionRecord decision = row == null ? null : row.decode(DecisionRecord.class);
                        if (decision == null) {
                            throw new HarnessValidationException(
                                    HarnessCenterProtocolSupport.ERROR_DECISION_NOT_FOUND,
                                    "decision not found: " + decisionId);
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("decision", decision);
                        out.put("decisionId", decision.getDecisionId());
                        return out;
                    }
                });
    }

    ResponseEntity<Map<String, Object>> resolveDecision(HttpHeaders headers,
                                                        final String decisionId,
                                                        Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("decision resolution payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final DecisionStatus status = HarnessCenterSupport.parseEnum(DecisionStatus.class,
                HarnessCenterProtocolSupport.firstString(body, "status", "resolution", "decisionStatus"),
                "decision status");
        final String rationale = HarnessCenterProtocolSupport.firstString(body, "rationale", "reason");
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("tenantId")),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.RESOLVE_DECISION, "decision", decisionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return resolveDecisionProject(decisionId);
                    }
                },
                "decisions:resolve:" + decisionId, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        DecisionRecord decision = support.gateway.resolveDecision(
                                decisionId, status, rationale, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("decision", decision);
                        out.put("decisionId", decision.getDecisionId());
                        out.put("status", decision.getStatus() == null ? null : decision.getStatus().name());
                        return new HarnessCenterSupport.MutationResult(decision.getDecisionId(), out);
                    }
                });
    }

    // ---- ReadSet ----

    ResponseEntity<Map<String, Object>> recordReadSet(HttpHeaders headers,
                                                      String executionIdPath,
                                                      Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("read-set payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String executionId = HarnessCenterSupport.firstNonBlank(
                executionIdPath, HarnessCenterSupport.asString(body.get("executionId")));
        if (executionId == null) {
            throw new HarnessValidationException("executionId is required for read-set recording");
        }
        final String kindRaw = HarnessCenterProtocolSupport.firstString(
                body, "entityKind", "kind", "type");
        final EntityKind entityKind = resolveReadSetKind(kindRaw, body);
        final String entityId = HarnessCenterProtocolSupport.firstString(
                body, "entityId", "factId", "decisionId");
        if (entityId == null) {
            throw new HarnessValidationException("entityId is required for read-set recording");
        }
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("tenantId")),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                entityKind == EntityKind.FACT ? AuthAction.RECORD_FACT : AuthAction.PROPOSE_DECISION,
                "execution", executionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
                    }
                },
                "read-set:record:" + executionId + ":" + entityKind.name() + ":" + entityId, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        ReadSetEntry entry = entityKind == EntityKind.FACT
                                ? support.gateway.recordFactRead(executionId, entityId, principal.toHarnessActor())
                                : support.gateway.recordDecisionRead(executionId, entityId, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("readSetEntry", entry);
                        out.put("readId", entry.getReadId());
                        out.put("executionId", executionId);
                        out.put("entityKind", entityKind.name());
                        out.put("entityId", entityId);
                        return new HarnessCenterSupport.MutationResult(entry.getReadId(), out);
                    }
                });
    }

    Map<String, Object> listReadSet(HttpHeaders headers, Map<String, String> query, final String executionId) {
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "execution", executionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        ExecutionRecord execution = support.gateway.getExecution(executionId);
                        if (execution == null) {
                            throw new HarnessValidationException(
                                    HarnessCenterProtocolSupport.ERROR_EXECUTION_NOT_FOUND,
                                    "execution not found: " + executionId);
                        }
                        List<ReadSetEntry> entries = support.gateway.listReadSet(executionId);
                        long now = System.currentTimeMillis();
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("executionId", executionId);
                        out.put("count", Integer.valueOf(entries.size()));
                        out.put("entries", entries);
                        out.put("readSet", entries);
                        out.put("serverTimeEpochMs", Long.valueOf(now));
                        return out;
                    }
                });
    }

    ResponseEntity<Map<String, Object>> reconfirmReadSet(HttpHeaders headers,
                                                         String executionIdPath,
                                                         Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("read-set reconfirm payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final String executionId = HarnessCenterSupport.firstNonBlank(
                executionIdPath, HarnessCenterSupport.asString(body.get("executionId")));
        if (executionId == null) {
            throw new HarnessValidationException("executionId is required for read-set reconfirm");
        }
        final List<String> entityIds = HarnessCenterSupport.asStringList(body.get("entityIds"));
        final String singleId = HarnessCenterProtocolSupport.firstString(body, "entityId", "factId", "decisionId");
        if (entityIds.isEmpty() && singleId != null) {
            entityIds.add(singleId);
        }
        final String note = HarnessCenterProtocolSupport.firstString(body, "note", "reason");
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("tenantId")),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.RECORD_FACT, "execution", executionId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveExecutionProjectId(support.gateway, executionId);
                    }
                },
                "read-set:reconfirm:" + executionId, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        List<ReadSetEntry> updated = support.gateway.reconfirmReadSet(
                                executionId, entityIds, note, principal.toHarnessActor());
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("executionId", executionId);
                        out.put("count", Integer.valueOf(updated.size()));
                        out.put("entries", updated);
                        out.put("readSet", updated);
                        return new HarnessCenterSupport.MutationResult(executionId, out);
                    }
                });
    }

    // ---- Internal Helpers ----

    private String resolveFactProject(String factId) {
        HarnessEntityRecord row = support.gateway.incrementalStore().getEntity(
                HarnessEntityIndex.TYPE_FACT, factId);
        FactRecord fact = row == null ? null : row.decode(FactRecord.class);
        return fact == null ? null : HarnessProjectScopeGuard.normalizeProjectId(fact.getScopeKey());
    }

    private String resolveDecisionProject(String decisionId) {
        HarnessEntityRecord row = support.gateway.incrementalStore().getEntity(
                HarnessEntityIndex.TYPE_DECISION, decisionId);
        DecisionRecord decision = row == null ? null : row.decode(DecisionRecord.class);
        return decision == null ? null : HarnessProjectScopeGuard.normalizeProjectId(decision.getScopeKey());
    }

    private static EntityKind resolveReadSetKind(String raw, Map<String, Object> body) {
        if (HarnessCenterSupport.trimToNull(raw) != null) {
            String upper = raw.trim().toUpperCase(Locale.ROOT);
            if ("FACT".equals(upper)) {
                return EntityKind.FACT;
            }
            if ("DECISION".equals(upper)) {
                return EntityKind.DECISION;
            }
            throw new HarnessValidationException("invalid read-set entityKind '" + raw + "'");
        }
        if (HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("factId"))) != null) {
            return EntityKind.FACT;
        }
        if (HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("decisionId"))) != null) {
            return EntityKind.DECISION;
        }
        throw new HarnessValidationException("entityKind (FACT|DECISION) is required");
    }

    private static Map<String, Object> queryMap(Map<String, String> query) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        if (query != null) {
            map.putAll(query);
        }
        return map;
    }
}
