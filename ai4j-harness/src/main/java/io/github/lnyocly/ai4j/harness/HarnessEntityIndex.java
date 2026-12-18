package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.session.AgentSessionSnapshot;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSettingsRecord;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageRecord;
import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Mapping helpers between typed Harness domain records and
 * indexed {@link HarnessEntityRecord} rows in {@code ai4j_harness_entities}.
 */
public final class HarnessEntityIndex {

    public static final String TYPE_TASK = "TASK";
    public static final String TYPE_EXECUTION = "EXECUTION";
    public static final String TYPE_FACT = "FACT";
    public static final String TYPE_DECISION = "DECISION";
    public static final String TYPE_EVIDENCE = "EVIDENCE";
    public static final String TYPE_CHECKPOINT = "CHECKPOINT";
    public static final String TYPE_WAIT = "WAIT";
    public static final String TYPE_WAKEUP = "WAKEUP";
    public static final String TYPE_SESSION_LEASE = "SESSION_LEASE";
    public static final String TYPE_GATE = "GATE";
    public static final String TYPE_ACCEPTANCE = "ACCEPTANCE";
    public static final String TYPE_SUBMISSION = "SUBMISSION";
    public static final String TYPE_REVIEW = "REVIEW";
    public static final String TYPE_EXECUTION_REVIEW = "EXECUTION_REVIEW";
    public static final String TYPE_CONSENT = "CONSENT";
    public static final String TYPE_ESCALATION = "ESCALATION";
    public static final String TYPE_READ_SET = "READ_SET";
    public static final String TYPE_GATE_RUN = "GATE_RUN";
    public static final String TYPE_STEER = "STEER";
    public static final String TYPE_HANDOFF = "HANDOFF";
    public static final String TYPE_AGENT_BLUEPRINT = "AGENT_BLUEPRINT";
    public static final String TYPE_SQUAD_PACKAGE = "SQUAD_PACKAGE";
    public static final String TYPE_SQUAD_RUN = "SQUAD_RUN";
    public static final String TYPE_TYPED_ARTIFACT = "TYPED_ARTIFACT";
    public static final String TYPE_TODO = "TODO";
    public static final String TYPE_WORK = "WORK";
    public static final String TYPE_SCHEDULE = "SCHEDULE";
    public static final String TYPE_SCHEDULE_RUN = "SCHEDULE_RUN";
    public static final String TYPE_ORPHAN_EXPORT = "ORPHAN_EXPORT";
    public static final String TYPE_TOOL_INVOCATION = "TOOL_INVOCATION";
    public static final String TYPE_RULE = "RULE";
    public static final String TYPE_DECISIONS_PROVIDER = "DECISIONS_PROVIDER";
    public static final String TYPE_DECISIONS_SETTINGS = "DECISIONS_SETTINGS";
    public static final String TYPE_DELEGATED_TOKEN = "DELEGATED_TOKEN";
    public static final String TYPE_CONTINUATION_PACKET = "CONTINUATION_PACKET";
    public static final String TYPE_REWORK_ITERATION = "REWORK_ITERATION";
    public static final String TYPE_RUNTIME_INSTANCE = "RUNTIME_INSTANCE";
    public static final String TYPE_DOSSIER_SLOT = "DOSSIER_SLOT";
    public static final String TYPE_DELIVERY_CERTIFICATE = "DELIVERY_CERTIFICATE";
    public static final String TYPE_DOC_SYNC_RECORD = "DOC_SYNC_RECORD";
    public static final String TYPE_SESSION = "SESSION";
    public static final String TYPE_IDEMPOTENCY = "IDEMPOTENCY";

    public static final String TYPE_RELATION = "RELATION";
    public static final String TYPE_LEASE = "LEASE";
    public static final String TYPE_FLEET_NODE = "FLEET_NODE";

    public static boolean isExtensionEntityType(String entityType) {
        return TYPE_CONTINUATION_PACKET.equals(entityType)
                || TYPE_REWORK_ITERATION.equals(entityType)
                || TYPE_RUNTIME_INSTANCE.equals(entityType)
                || TYPE_DOSSIER_SLOT.equals(entityType)
                || TYPE_DELIVERY_CERTIFICATE.equals(entityType)
                || TYPE_DOC_SYNC_RECORD.equals(entityType);
    }

    public static HarnessEntityRecord fromExtension(String tenantId,
                                                    String harnessId,
                                                    String entityType,
                                                    String entityId,
                                                    long version,
                                                    String scopeKey,
                                                    String taskId,
                                                    String executionId,
                                                    String refId,
                                                    String status,
                                                    long updatedAtEpochMs,
                                                    Object payload) {
        return record(tenantId, harnessId, entityType, entityId, Math.max(1L, version),
                scopeKey, taskId, executionId, refId, status, updatedAtEpochMs, payload);
    }

    private HarnessEntityIndex() {
    }

    static boolean isDedicatedTableType(String entityType) {
        return TYPE_RELATION.equals(entityType)
                || TYPE_LEASE.equals(entityType)
                || TYPE_FLEET_NODE.equals(entityType);
    }

    public static HarnessEntityRecord fromTask(String tenantId, String harnessId, TaskRecord r) {
        return record(tenantId, harnessId, TYPE_TASK, r.getTaskId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), r.getLastExecutionId(), r.getWorkId(),
                enumName(r.getStatus()), r.getUpdatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromExecution(String tenantId, String harnessId, ExecutionRecord r) {
        return record(tenantId, harnessId, TYPE_EXECUTION, r.getExecutionId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getParentExecutionId(),
                enumName(r.getStatus()), r.getUpdatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromFact(String tenantId, String harnessId, FactRecord r) {
        return record(tenantId, harnessId, TYPE_FACT, r.getFactId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), null, r.getFactTypeId(),
                r.isValid() ? "VALID" : "INVALIDATED",
                Math.max(r.getCreatedAtEpochMs(), r.getInvalidatedAtEpochMs()), r);
    }

    public static HarnessEntityRecord fromDecision(String tenantId, String harnessId, DecisionRecord r) {
        return record(tenantId, harnessId, TYPE_DECISION, r.getDecisionId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), null, enumName(r.getReckonStatus()),
                enumName(r.getStatus()),
                Math.max(r.getCreatedAtEpochMs(), Math.max(r.getResolvedAtEpochMs(), r.getAmendedAtEpochMs())), r);
    }

    public static HarnessEntityRecord fromEvidence(String tenantId, String harnessId, EvidenceRecord r) {
        return record(tenantId, harnessId, TYPE_EVIDENCE, r.getEvidenceId(), 1L,
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getContentRef(),
                "RECORDED", r.getCreatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromCheckpoint(String tenantId, String harnessId, CheckpointRecord r) {
        return record(tenantId, harnessId, TYPE_CHECKPOINT, r.getCheckpointId(), 1L,
                null, r.getTaskId(), r.getExecutionId(), r.getSessionId(),
                "RECORDED", r.getCreatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromWait(String tenantId, String harnessId, WaitRecord r) {
        return record(tenantId, harnessId, TYPE_WAIT, r.getWaitId(), 1L,
                null, r.getTaskId(), r.getExecutionId(), r.getExternalKey(),
                enumName(r.getStatus()), Math.max(r.getCreatedAtEpochMs(), r.getResolvedAtEpochMs()), r);
    }

    static HarnessEntityRecord fromWakeup(String tenantId, String harnessId, WakeupRecord r) {
        return record(tenantId, harnessId, TYPE_WAKEUP, r.getWakeupId(), 1L,
                null, null, r.getExecutionId(), r.getWaitId(),
                "DELIVERED", r.getDeliveredAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromSessionLease(String tenantId, String harnessId, SessionLeaseRecord r) {
        return record(tenantId, harnessId, TYPE_SESSION_LEASE, r.getSessionId(), 1L,
                null, null, r.getExecutionId(), r.getLeaseId(),
                r.getReleasedAtEpochMs() > 0L ? "RELEASED" : "ACTIVE",
                Math.max(r.getAcquiredAtEpochMs(), r.getReleasedAtEpochMs()), r);
    }

    static HarnessEntityRecord fromGate(String tenantId, String harnessId, GateRecord r) {
        return record(tenantId, harnessId, TYPE_GATE, r.getGateId(), 1L,
                null, r.getTaskId(), r.getExecutionId(), r.getSubmissionId(),
                enumName(r.getStatus()), r.getEvaluatedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromAcceptance(String tenantId, String harnessId, AcceptanceRecord r) {
        return record(tenantId, harnessId, TYPE_ACCEPTANCE, r.getAcceptanceId(), 1L,
                null, r.getTaskId(), r.getExecutionId(), r.getSubmissionId(),
                enumName(r.getStatus()), r.getEvaluatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromSubmission(String tenantId, String harnessId, SubmissionRecord r) {
        return record(tenantId, harnessId, TYPE_SUBMISSION, r.getSubmissionId(), Math.max(1L, r.effectiveSubmissionVersion()),
                null, r.getTaskId(), r.getExecutionId(), r.getSubmissionDigest(),
                HarnessSupport.trimToNull(r.getSupersededBySubmissionId()) != null ? "SUPERSEDED" : "SUBMITTED",
                r.getCreatedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromReview(String tenantId, String harnessId, ReviewRecord r) {
        return record(tenantId, harnessId, TYPE_REVIEW, r.getReviewId(), 1L,
                null, r.getTaskId(), null, r.getSubmissionId(),
                enumName(r.getVerdict()), r.getCreatedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromExecutionReview(String tenantId, String harnessId, ExecutionReviewRecord r) {
        return record(tenantId, harnessId, TYPE_EXECUTION_REVIEW, r.getReviewId(), 1L,
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getSubmissionId(),
                enumName(r.getVerdict()), r.getCreatedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromConsent(String tenantId, String harnessId, ContentPinnedConsentRecord r) {
        return record(tenantId, harnessId, TYPE_CONSENT, r.getConsentId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getSubmissionId(),
                r.isApproved() ? "APPROVED" : "REJECTED", r.getConsentedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromEscalation(String tenantId, String harnessId, EscalationRecord r) {
        return record(tenantId, harnessId, TYPE_ESCALATION, r.getEscalationId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getWaitId(),
                enumName(r.getStatus()),
                Math.max(r.getCreatedAtEpochMs(), Math.max(r.getAnsweredAtEpochMs(), r.getFollowedUpAtEpochMs())), r);
    }

    static HarnessEntityRecord fromReadSet(String tenantId, String harnessId, ReadSetEntry r) {
        return record(tenantId, harnessId, TYPE_READ_SET, r.getReadId(), 1L,
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getEntityId(),
                r.getObservedStatus(), Math.max(r.getReadAtEpochMs(), r.getReconfirmedAtEpochMs()), r);
    }

    static HarnessEntityRecord fromGateRun(String tenantId, String harnessId, GateRunRecord r) {
        return record(tenantId, harnessId, TYPE_GATE_RUN, r.getGateRunId(), 1L,
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getSubmissionId(),
                r.isPassed() ? "PASS" : "FAIL", r.getCreatedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromSteer(String tenantId, String harnessId, SteerRecord r) {
        return record(tenantId, harnessId, TYPE_STEER, r.getSteerId(), 1L,
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), null,
                enumName(r.getStatus()), Math.max(r.getCreatedAtEpochMs(), r.getAppliedAtEpochMs()), r);
    }

    static HarnessEntityRecord fromHandoff(String tenantId, String harnessId, HandoffRecord r) {
        return record(tenantId, harnessId, TYPE_HANDOFF, r.getHandoffId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getTargetNodeId(),
                enumName(r.getStatus()),
                Math.max(r.getExportedAtEpochMs(), Math.max(r.getClaimedAtEpochMs(), r.getRevokedAtEpochMs())), r);
    }

    public static HarnessEntityRecord fromAgentBlueprint(String tenantId, String harnessId, AgentBlueprintRecord r) {
        return record(tenantId, harnessId, TYPE_AGENT_BLUEPRINT, r.getBlueprintId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), null, null, r.getName(),
                r.isActive() ? "ACTIVE" : "INACTIVE", r.getCreatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromSquadPackage(String tenantId, String harnessId, SquadPackageRecord r) {
        return record(tenantId, harnessId, TYPE_SQUAD_PACKAGE, r.getSquadPackageId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), null, null, r.getName(),
                r.isActive() ? "ACTIVE" : "INACTIVE", r.getCreatedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromSquadRun(String tenantId, String harnessId, SquadRunRecord r) {
        return record(tenantId, harnessId, TYPE_SQUAD_RUN, r.getSquadRunId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), null, r.getLeaderId(),
                enumName(r.getStatus()), Math.max(r.getCreatedAtEpochMs(), r.getFinishedAtEpochMs()), r);
    }

    public static HarnessEntityRecord fromTypedArtifact(String tenantId, String harnessId, TypedArtifactRecord r) {
        String status = r.getAvailabilityScope() != null
                ? r.getAvailabilityScope().name() : r.getKindId();
        return record(tenantId, harnessId, TYPE_TYPED_ARTIFACT, r.getArtifactId(), 1L,
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(),
                HarnessSupport.trimToNull(r.getSubmissionId()) != null ? r.getSubmissionId() : r.getKindId(),
                status, r.getCreatedAtEpochMs(), r);
    }

    static HarnessEntityRecord fromTodo(String tenantId, String harnessId, TodoRecord r) {
        return record(tenantId, harnessId, TYPE_TODO, r.getTodoId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getPromotedTaskId(), null, null,
                enumName(r.getStatus()), Math.max(r.getCreatedAtEpochMs(), r.getUpdatedAtEpochMs()), r);
    }

    public static HarnessEntityRecord fromWork(String tenantId, String harnessId, WorkRecord r) {
        return record(tenantId, harnessId, TYPE_WORK, r.getWorkId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), null, null, null,
                enumName(r.getStatus()), Math.max(r.getCreatedAtEpochMs(), r.getUpdatedAtEpochMs()), r);
    }

    static HarnessEntityRecord fromSchedule(String tenantId, String harnessId, ScheduleRecord r) {
        return record(tenantId, harnessId, TYPE_SCHEDULE, r.getScheduleId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), null, null, r.getName(),
                r.isEnabled() ? "ENABLED" : "DISABLED",
                Math.max(r.getCreatedAtEpochMs(), r.getLastTriggeredAtEpochMs()), r);
    }

    static HarnessEntityRecord fromScheduleRun(String tenantId, String harnessId, ScheduleRunRecord r) {
        return record(tenantId, harnessId, TYPE_SCHEDULE_RUN, r.getScheduleRunId(), 1L,
                r.getScopeKey(), r.getRemediationTaskId(), r.getRemediationExecutionId(), r.getScheduleId(),
                enumName(r.getStatus()), Math.max(r.getCreatedAtEpochMs(), r.getFinishedAtEpochMs()), r);
    }

    public static HarnessEntityRecord fromOrphanExport(String tenantId, String harnessId, OrphanHandoffExport r) {
        return record(tenantId, harnessId, TYPE_ORPHAN_EXPORT, r.getExportId(), 1L,
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getPreviousNodeId(),
                enumName(r.getStatus()), Math.max(r.getExportedAtEpochMs(), r.getTakenOverAtEpochMs()), r);
    }

    static HarnessEntityRecord fromToolInvocation(String tenantId, String harnessId, ToolInvocationRecord r) {
        return record(tenantId, harnessId, TYPE_TOOL_INVOCATION, r.getInvocationId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getWaitId(),
                enumName(r.getStatus()), r.getUpdatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromRule(String tenantId, String harnessId, HarnessRule r) {
        return record(tenantId, harnessId, TYPE_RULE, r.getRuleId(), 1L,
                r.getScopeKey(), null, null, r.getDecisionId(),
                r.isEnabled() ? "ENABLED" : "REVOKED",
                Math.max(r.getPromotedAtEpochMs(), r.getRevokedAtEpochMs()), r);
    }

    static HarnessEntityRecord fromDecisionsProvider(String tenantId, String harnessId, DecisionsProviderRecord r) {
        return record(tenantId, harnessId, TYPE_DECISIONS_PROVIDER, r.getProviderId(), 1L,
                null, null, null, r.getVendor() == null ? null : r.getVendor().getCode(),
                r.isEnabled() ? "ENABLED" : "DISABLED",
                Math.max(r.getCreatedAtEpochMs(), r.getUpdatedAtEpochMs()), r);
    }

    static HarnessEntityRecord fromDecisionsSettings(String tenantId, String harnessId, DecisionsSettingsRecord r) {
        String mode = r.getProposalGatePolicy() == null || r.getProposalGatePolicy().getMode() == null
                ? "OFF" : r.getProposalGatePolicy().getMode().name();
        return record(tenantId, harnessId, TYPE_DECISIONS_SETTINGS, DecisionsSettingsRecord.SINGLETON_ENTITY_ID, 1L,
                null, null, null, r.getDefaultProviderId(), mode, r.getUpdatedAtEpochMs(), r);
    }

    public static HarnessEntityRecord fromDelegatedToken(String tenantId, String harnessId, DelegatedExecutionTokenRecord r) {
        return record(tenantId, harnessId, TYPE_DELEGATED_TOKEN, r.getTokenId(), Math.max(1L, r.getVersion()),
                r.getScopeKey(), r.getTaskId(), r.getExecutionId(), r.getRuntimeSessionId(),
                r.isRevoked() ? "REVOKED" : "ACTIVE",
                Math.max(r.getIssuedAtEpochMs(), r.getRevokedAtEpochMs()), r);
    }

    static void extractDelegatedTokens(String harnessId,
                                       HarnessState state,
                                       Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> target) {
        if (state == null || state.getDelegatedTokens() == null) {
            return;
        }
        for (DelegatedExecutionTokenRecord r : state.getDelegatedTokens().values()) {
            if (r != null && r.getTokenId() != null) {
                put(target, fromDelegatedToken(null, harnessId, r));
            }
        }
    }

    static boolean applyDelegatedToken(HarnessState state, String id, String json) {
        DelegatedExecutionTokenRecord r = HarnessJson.fromJson(json, DelegatedExecutionTokenRecord.class);
        if (r == null) {
            return false;
        }
        if (r.getTokenId() == null) {
            r.setTokenId(id);
        }
        state.getDelegatedTokens().put(id, r);
        return true;
    }

    static HarnessEntityRecord fromSession(String tenantId, String harnessId, String sessionId, AgentSessionSnapshot r) {
        long updatedAt = r.getMetadata() == null ? 0L : r.getMetadata().getUpdatedAtEpochMs();
        return record(tenantId, harnessId, TYPE_SESSION, sessionId, 1L,
                null, null, null, r.getRunId(), "ACTIVE", updatedAt, r);
    }

    static HarnessEntityRecord fromIdempotency(String tenantId, String harnessId, String key, String targetId) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("key", key);
        payload.put("targetId", targetId);
        return record(tenantId, harnessId, TYPE_IDEMPOTENCY, key, 1L,
                null, null, null, targetId, "BOUND", HarnessSupport.now(), payload);
    }

    /**
     * Populates {@code scopeKey}, {@code taskId}, {@code executionId}, and {@code refId}
     * on a {@link HarnessEntityRecord} when they are absent, inferring them from {@code payloadJson}.
     */
    static HarnessEntityRecord enrichIndexes(String tenantId, String harnessId, HarnessEntityRecord entity) {
        if (entity == null) {
            return null;
        }
        HarnessEntityRecord copy = entity.copy();
        if (copy.getTenantId() == null) {
            copy.setTenantId(tenantId);
        }
        if (copy.getHarnessId() == null) {
            copy.setHarnessId(harnessId);
        }
        String payloadJson = copy.getPayloadJson();
        if (payloadJson == null || payloadJson.trim().isEmpty()) {
            copy.setPayloadJson("{}");
            return copy;
        }
        try {
            Map<String, Object> map = HarnessJson.parseMap(payloadJson);
            if (map == null) {
                return copy;
            }
            if (copy.getScopeKey() == null) {
                copy.setScopeKey(HarnessSupport.normalizeScope(asString(map.get("scopeKey"))));
            }
            if (copy.getTaskId() == null) {
                String tid = HarnessSupport.trimToNull(asString(map.get("taskId")));
                if (tid == null && TYPE_TASK.equals(copy.getEntityType())) {
                    tid = copy.getEntityId();
                } else if (tid == null && TYPE_TODO.equals(copy.getEntityType())) {
                    tid = HarnessSupport.trimToNull(asString(map.get("promotedTaskId")));
                } else if (tid == null && TYPE_SCHEDULE_RUN.equals(copy.getEntityType())) {
                    tid = HarnessSupport.trimToNull(asString(map.get("remediationTaskId")));
                }
                copy.setTaskId(tid);
            }
            if (copy.getExecutionId() == null) {
                String eid = HarnessSupport.trimToNull(asString(map.get("executionId")));
                if (eid == null && TYPE_EXECUTION.equals(copy.getEntityType())) {
                    eid = copy.getEntityId();
                } else if (eid == null && TYPE_TASK.equals(copy.getEntityType())) {
                    eid = HarnessSupport.trimToNull(asString(map.get("lastExecutionId")));
                } else if (eid == null && TYPE_SCHEDULE_RUN.equals(copy.getEntityType())) {
                    eid = HarnessSupport.trimToNull(asString(map.get("remediationExecutionId")));
                }
                copy.setExecutionId(eid);
            }
            if (copy.getRefId() == null) {
                copy.setRefId(inferRefId(copy.getEntityType(), map));
            }
        } catch (RuntimeException ignored) {
            // Leave indexes as-is when payload is non-object JSON.
        }
        return copy;
    }

    /**
     * Extracts all entity rows that belong in {@code ai4j_harness_entities} from a
     * full {@link HarnessState} (excluding dedicated-table entities RELATION, LEASE, FLEET_NODE).
     */
    static Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> extractTableEntitiesFromState(
            String tenantId,
            String harnessId,
            HarnessState state) {
        Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> result =
                new LinkedHashMap<HarnessProjectionEngine.EntityKey, HarnessEntityRecord>();
        if (state == null) {
            return result;
        }
        state.ensureCollections();
        for (TaskRecord r : state.getTasks().values()) {
            if (r != null && r.getTaskId() != null) put(result, fromTask(tenantId, harnessId, r));
        }
        for (ExecutionRecord r : state.getExecutions().values()) {
            if (r != null && r.getExecutionId() != null) put(result, fromExecution(tenantId, harnessId, r));
        }
        for (FactRecord r : state.getFacts().values()) {
            if (r != null && r.getFactId() != null) put(result, fromFact(tenantId, harnessId, r));
        }
        for (DecisionRecord r : state.getDecisions().values()) {
            if (r != null && r.getDecisionId() != null) put(result, fromDecision(tenantId, harnessId, r));
        }
        for (EvidenceRecord r : state.getEvidence().values()) {
            if (r != null && r.getEvidenceId() != null) put(result, fromEvidence(tenantId, harnessId, r));
        }
        for (CheckpointRecord r : state.getCheckpoints().values()) {
            if (r != null && r.getCheckpointId() != null) put(result, fromCheckpoint(tenantId, harnessId, r));
        }
        for (WaitRecord r : state.getWaits().values()) {
            if (r != null && r.getWaitId() != null) put(result, fromWait(tenantId, harnessId, r));
        }
        for (WakeupRecord r : state.getWakeups().values()) {
            if (r != null && r.getWakeupId() != null) put(result, fromWakeup(tenantId, harnessId, r));
        }
        for (SessionLeaseRecord r : state.getSessionLeases().values()) {
            if (r != null && r.getSessionId() != null) put(result, fromSessionLease(tenantId, harnessId, r));
        }
        for (GateRecord r : state.getGates().values()) {
            if (r != null && r.getGateId() != null) put(result, fromGate(tenantId, harnessId, r));
        }
        for (AcceptanceRecord r : state.getAcceptances().values()) {
            if (r != null && r.getAcceptanceId() != null) put(result, fromAcceptance(tenantId, harnessId, r));
        }
        for (SubmissionRecord r : state.getSubmissions().values()) {
            if (r != null && r.getSubmissionId() != null) put(result, fromSubmission(tenantId, harnessId, r));
        }
        for (ReviewRecord r : state.getReviews().values()) {
            if (r != null && r.getReviewId() != null) put(result, fromReview(tenantId, harnessId, r));
        }
        for (ExecutionReviewRecord r : state.getExecutionReviews().values()) {
            if (r != null && r.getReviewId() != null) put(result, fromExecutionReview(tenantId, harnessId, r));
        }
        for (ContentPinnedConsentRecord r : state.getConsents().values()) {
            if (r != null && r.getConsentId() != null) put(result, fromConsent(tenantId, harnessId, r));
        }
        for (EscalationRecord r : state.getEscalations().values()) {
            if (r != null && r.getEscalationId() != null) put(result, fromEscalation(tenantId, harnessId, r));
        }
        for (ReadSetEntry r : state.getReadSets().values()) {
            if (r != null && r.getReadId() != null) put(result, fromReadSet(tenantId, harnessId, r));
        }
        for (GateRunRecord r : state.getGateRuns().values()) {
            if (r != null && r.getGateRunId() != null) put(result, fromGateRun(tenantId, harnessId, r));
        }
        for (SteerRecord r : state.getSteers().values()) {
            if (r != null && r.getSteerId() != null) put(result, fromSteer(tenantId, harnessId, r));
        }
        for (HandoffRecord r : state.getHandoffs().values()) {
            if (r != null && r.getHandoffId() != null) put(result, fromHandoff(tenantId, harnessId, r));
        }
        for (AgentBlueprintRecord r : state.getAgentBlueprints().values()) {
            if (r != null && r.getBlueprintId() != null) put(result, fromAgentBlueprint(tenantId, harnessId, r));
        }
        for (SquadPackageRecord r : state.getSquadPackages().values()) {
            if (r != null && r.getSquadPackageId() != null) put(result, fromSquadPackage(tenantId, harnessId, r));
        }
        for (SquadRunRecord r : state.getSquadRuns().values()) {
            if (r != null && r.getSquadRunId() != null) put(result, fromSquadRun(tenantId, harnessId, r));
        }
        for (TypedArtifactRecord r : state.getTypedArtifacts().values()) {
            if (r != null && r.getArtifactId() != null) put(result, fromTypedArtifact(tenantId, harnessId, r));
        }
        for (TodoRecord r : state.getTodos().values()) {
            if (r != null && r.getTodoId() != null) put(result, fromTodo(tenantId, harnessId, r));
        }
        for (WorkRecord r : state.getWorks().values()) {
            if (r != null && r.getWorkId() != null) put(result, fromWork(tenantId, harnessId, r));
        }
        for (ScheduleRecord r : state.getSchedules().values()) {
            if (r != null && r.getScheduleId() != null) put(result, fromSchedule(tenantId, harnessId, r));
        }
        for (ScheduleRunRecord r : state.getScheduleRuns().values()) {
            if (r != null && r.getScheduleRunId() != null) put(result, fromScheduleRun(tenantId, harnessId, r));
        }
        for (OrphanHandoffExport r : state.getOrphanExports().values()) {
            if (r != null && r.getExportId() != null) put(result, fromOrphanExport(tenantId, harnessId, r));
        }
        for (ToolInvocationRecord r : state.getToolInvocations().values()) {
            if (r != null && r.getInvocationId() != null) put(result, fromToolInvocation(tenantId, harnessId, r));
        }
        for (HarnessRule r : state.getLearnedRules().values()) {
            if (r != null && r.getRuleId() != null) put(result, fromRule(tenantId, harnessId, r));
        }
        for (DecisionsProviderRecord r : state.getDecisionsProviders().values()) {
            if (r != null && r.getProviderId() != null) put(result, fromDecisionsProvider(tenantId, harnessId, r));
        }
        if (state.getDecisionsSettings() != null) {
            put(result, fromDecisionsSettings(tenantId, harnessId, state.getDecisionsSettings()));
        }
        for (DelegatedExecutionTokenRecord r : state.getDelegatedTokens().values()) {
            if (r != null && r.getTokenId() != null) put(result, fromDelegatedToken(tenantId, harnessId, r));
        }
        for (HarnessEntityRecord ext : state.getExtensionEntities().values()) {
            if (ext != null && ext.getEntityType() != null && ext.getEntityId() != null) {
                HarnessEntityRecord copy = ext.copy();
                if (copy.getTenantId() == null) copy.setTenantId(tenantId);
                if (copy.getHarnessId() == null) copy.setHarnessId(harnessId);
                put(result, copy);
            }
        }
        for (Map.Entry<String, AgentSessionSnapshot> entry : state.getSessions().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                put(result, fromSession(tenantId, harnessId, entry.getKey(), entry.getValue()));
            }
        }
        for (Map.Entry<String, String> entry : state.getIdempotency().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                put(result, fromIdempotency(tenantId, harnessId, entry.getKey(), entry.getValue()));
            }
        }
        return result;
    }

    /**
     * Strict decoder used when assembling {@link HarnessState} from JDBC rows:
     * corrupt JSON throws {@link HarnessStoreException} instead of silently skipping rows.
     */
    static void applyEntityStrict(HarnessState state, HarnessEntityRecord entity, String harnessId) {
        if (entity == null || entity.getEntityType() == null || entity.getEntityId() == null) {
            return;
        }
        String json = entity.getPayloadJson();
        if (json == null || json.trim().isEmpty()) {
            throw new HarnessStoreException("cannot decode JDBC Harness state for " + harnessId
                    + ": empty payload for " + entity.getEntityType() + ":" + entity.getEntityId());
        }
        if (TYPE_IDEMPOTENCY.equals(entity.getEntityType())) {
            try {
                Map<String, Object> map = HarnessJson.parseMap(json);
                String targetId = map == null ? entity.getRefId() : asString(map.get("targetId"));
                if (targetId != null) {
                    state.getIdempotency().put(entity.getEntityId(), targetId);
                }
                return;
            } catch (RuntimeException error) {
                throw new HarnessStoreException("cannot decode JDBC Harness state for " + harnessId
                        + ": corrupt idempotency payload for " + entity.getEntityId(), error);
            }
        }
        // Validate JSON syntax strictly before delegating to projection decoder.
        try {
            HarnessJson.parseMap(json);
        } catch (RuntimeException error) {
            throw new HarnessStoreException("cannot decode JDBC Harness state for " + harnessId
                    + ": corrupt JSON for " + entity.getEntityType() + ":" + entity.getEntityId(), error);
        }
        HarnessProjectionEngine.applyEntityToState(state, entity);
    }

    static String entityTypeForKind(EntityKind kind) {
        return kind == null ? null : kind.name();
    }

    private static String inferRefId(String entityType, Map<String, Object> map) {
        if (TYPE_TASK.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("workId")));
        if (TYPE_EXECUTION.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("parentExecutionId")));
        if (TYPE_FACT.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("factTypeId")));
        if (TYPE_EVIDENCE.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("contentRef")));
        if (TYPE_CHECKPOINT.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("sessionId")));
        if (TYPE_WAIT.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("externalKey")));
        if (TYPE_WAKEUP.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("waitId")));
        if (TYPE_SESSION_LEASE.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("leaseId")));
        if (TYPE_GATE.equals(entityType) || TYPE_ACCEPTANCE.equals(entityType)
                || TYPE_REVIEW.equals(entityType) || TYPE_EXECUTION_REVIEW.equals(entityType)
                || TYPE_CONSENT.equals(entityType) || TYPE_GATE_RUN.equals(entityType)) {
            return HarnessSupport.trimToNull(asString(map.get("submissionId")));
        }
        if (TYPE_SUBMISSION.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("submissionDigest")));
        if (TYPE_ESCALATION.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("waitId")));
        if (TYPE_READ_SET.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("entityId")));
        if (TYPE_HANDOFF.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("targetNodeId")));
        if (TYPE_AGENT_BLUEPRINT.equals(entityType) || TYPE_SQUAD_PACKAGE.equals(entityType)
                || TYPE_SCHEDULE.equals(entityType)) {
            return HarnessSupport.trimToNull(asString(map.get("name")));
        }
        if (TYPE_SQUAD_RUN.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("leaderId")));
        if (TYPE_TYPED_ARTIFACT.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("kindId")));
        if (TYPE_SCHEDULE_RUN.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("scheduleId")));
        if (TYPE_ORPHAN_EXPORT.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("previousNodeId")));
        if (TYPE_TOOL_INVOCATION.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("waitId")));
        if (TYPE_RULE.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("decisionId")));
        if (TYPE_DECISIONS_PROVIDER.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("vendor")));
        if (TYPE_DECISIONS_SETTINGS.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("defaultProviderId")));
        if (TYPE_DELEGATED_TOKEN.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("runtimeSessionId")));
        if (TYPE_SESSION.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("runId")));
        if (TYPE_IDEMPOTENCY.equals(entityType)) return HarnessSupport.trimToNull(asString(map.get("targetId")));
        return null;
    }

    private static HarnessEntityRecord record(String tenantId,
                                              String harnessId,
                                              String entityType,
                                              String entityId,
                                              long version,
                                              String scopeKey,
                                              String taskId,
                                              String executionId,
                                              String refId,
                                              String status,
                                              long updatedAtEpochMs,
                                              Object payload) {
        return HarnessEntityRecord.builder()
                .tenantId(tenantId)
                .harnessId(harnessId)
                .entityType(entityType)
                .entityId(entityId)
                .entityVersion(version)
                .scopeKey(HarnessSupport.normalizeScope(scopeKey))
                .taskId(HarnessSupport.trimToNull(taskId))
                .executionId(HarnessSupport.trimToNull(executionId))
                .refId(HarnessSupport.trimToNull(refId))
                .status(HarnessSupport.trimToNull(status))
                .updatedAtEpochMs(updatedAtEpochMs)
                .payloadJson(HarnessJson.toJson(payload))
                .build();
    }

    private static void put(Map<HarnessProjectionEngine.EntityKey, HarnessEntityRecord> target,
                            HarnessEntityRecord record) {
        target.put(new HarnessProjectionEngine.EntityKey(record.getEntityType(), record.getEntityId()), record);
    }

    private static String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
