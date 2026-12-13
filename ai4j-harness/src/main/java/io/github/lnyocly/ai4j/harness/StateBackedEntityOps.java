package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.agent.session.AgentSessionSnapshot;
import io.github.lnyocly.ai4j.harness.auth.DelegatedExecutionTokenRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsProviderRecord;
import io.github.lnyocly.ai4j.harness.decisions.DecisionsSettingsRecord;
import io.github.lnyocly.ai4j.harness.dispatch.SquadPackageRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.OrphanHandoffExport;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Direct per-entity-type lookup, indexed filter, apply, and delete helpers over
 * a {@link HarnessState} used by {@link StateBackedIncrementalStore}.
 */
final class StateBackedEntityOps {

    private static final Comparator<HarnessEntityRecord> ENTITY_ORDER =
            new Comparator<HarnessEntityRecord>() {
                @Override
                public int compare(HarnessEntityRecord left, HarnessEntityRecord right) {
                    int time = Long.compare(right.getUpdatedAtEpochMs(), left.getUpdatedAtEpochMs());
                    if (time != 0) {
                        return time;
                    }
                    String lId = left.getEntityId() == null ? "" : left.getEntityId();
                    String rId = right.getEntityId() == null ? "" : right.getEntityId();
                    return lId.compareTo(rId);
                }
            };

    private StateBackedEntityOps() {
    }

    static HarnessEntityRecord getEntity(String tenantId,
                                         String harnessId,
                                         HarnessState state,
                                         String entityType,
                                         String entityId,
                                         Map<String, Long> versionOverrides) {
        if (state == null || entityType == null || entityId == null) {
            return null;
        }
        state.ensureCollections();
        HarnessEntityRecord record = getRawEntity(tenantId, harnessId, state, entityType, entityId);
        return applyVersionOverride(record, versionOverrides);
    }

    static List<HarnessEntityRecord> listEntitiesByType(String tenantId,
                                                        String harnessId,
                                                        HarnessState state,
                                                        String entityType,
                                                        String scopeKey,
                                                        String statusFilter,
                                                        Map<String, Long> versionOverrides) {
        if (state == null) {
            return Collections.emptyList();
        }
        state.ensureCollections();
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String normalizedStatus = HarnessSupport.trimToNull(statusFilter);
        List<HarnessEntityRecord> source = extractByType(tenantId, harnessId, state, entityType);
        List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
        for (HarnessEntityRecord row : source) {
            if (row == null) {
                continue;
            }
            if (normalizedScope != null && !normalizedScope.equals(HarnessSupport.normalizeScope(row.getScopeKey()))) {
                continue;
            }
            if (normalizedStatus != null && !normalizedStatus.equals(row.getStatus())) {
                continue;
            }
            result.add(applyVersionOverride(row, versionOverrides));
        }
        Collections.sort(result, ENTITY_ORDER);
        return result;
    }

    static List<HarnessEntityRecord> listEntitiesByTask(String tenantId,
                                                        String harnessId,
                                                        HarnessState state,
                                                        String entityType,
                                                        String taskId,
                                                        Map<String, Long> versionOverrides) {
        if (state == null || taskId == null) {
            return Collections.emptyList();
        }
        state.ensureCollections();
        List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
        for (HarnessEntityRecord row : extractByType(tenantId, harnessId, state, entityType)) {
            if (row != null && taskId.equals(row.getTaskId())) {
                result.add(applyVersionOverride(row, versionOverrides));
            }
        }
        Collections.sort(result, ENTITY_ORDER);
        return result;
    }

    static List<HarnessEntityRecord> listEntitiesByExecution(String tenantId,
                                                             String harnessId,
                                                             HarnessState state,
                                                             String entityType,
                                                             String executionId,
                                                             Map<String, Long> versionOverrides) {
        if (state == null || executionId == null) {
            return Collections.emptyList();
        }
        state.ensureCollections();
        List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
        for (HarnessEntityRecord row : extractByType(tenantId, harnessId, state, entityType)) {
            if (row != null && executionId.equals(row.getExecutionId())) {
                result.add(applyVersionOverride(row, versionOverrides));
            }
        }
        Collections.sort(result, ENTITY_ORDER);
        return result;
    }

    static List<HarnessEntityRecord> listEntitiesByRef(String tenantId,
                                                       String harnessId,
                                                       HarnessState state,
                                                       String entityType,
                                                       String refId,
                                                       Map<String, Long> versionOverrides) {
        if (state == null || refId == null) {
            return Collections.emptyList();
        }
        state.ensureCollections();
        List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
        for (HarnessEntityRecord row : extractByType(tenantId, harnessId, state, entityType)) {
            if (row != null && refId.equals(row.getRefId())) {
                result.add(applyVersionOverride(row, versionOverrides));
            }
        }
        Collections.sort(result, ENTITY_ORDER);
        return result;
    }

    static void applyEntity(HarnessState state, HarnessEntityRecord rawEntity) {
        if (state == null || rawEntity == null || rawEntity.getEntityType() == null || rawEntity.getEntityId() == null) {
            return;
        }
        state.ensureCollections();
        if (HarnessEntityIndex.TYPE_IDEMPOTENCY.equals(rawEntity.getEntityType())) {
            String targetId = rawEntity.getRefId();
            if (targetId == null && rawEntity.getPayloadJson() != null) {
                Map<String, Object> parsed = HarnessJson.parseMap(rawEntity.getPayloadJson());
                if (parsed != null && parsed.get("targetId") != null) {
                    targetId = String.valueOf(parsed.get("targetId"));
                }
            }
            if (targetId != null) {
                state.getIdempotency().put(rawEntity.getEntityId(), targetId);
            }
            return;
        }
        if (!HarnessProjectionEngine.applyEntityToState(state, rawEntity)) {
            throw new HarnessStoreException("unsupported or invalid entity payload for "
                    + rawEntity.getEntityType() + ":" + rawEntity.getEntityId());
        }
    }

    static void deleteEntity(HarnessState state, String entityType, String entityId) {
        if (state == null || entityType == null || entityId == null) {
            return;
        }
        state.ensureCollections();
        if (HarnessEntityIndex.TYPE_TASK.equals(entityType)) state.getTasks().remove(entityId);
        else if (HarnessEntityIndex.TYPE_EXECUTION.equals(entityType)) state.getExecutions().remove(entityId);
        else if (HarnessEntityIndex.TYPE_FACT.equals(entityType)) state.getFacts().remove(entityId);
        else if (HarnessEntityIndex.TYPE_DECISION.equals(entityType)) state.getDecisions().remove(entityId);
        else if (HarnessEntityIndex.TYPE_EVIDENCE.equals(entityType)) state.getEvidence().remove(entityId);
        else if (HarnessEntityIndex.TYPE_CHECKPOINT.equals(entityType)) state.getCheckpoints().remove(entityId);
        else if (HarnessEntityIndex.TYPE_WAIT.equals(entityType)) state.getWaits().remove(entityId);
        else if (HarnessEntityIndex.TYPE_WAKEUP.equals(entityType)) state.getWakeups().remove(entityId);
        else if (HarnessEntityIndex.TYPE_SESSION_LEASE.equals(entityType)) state.getSessionLeases().remove(entityId);
        else if (HarnessEntityIndex.TYPE_GATE.equals(entityType)) state.getGates().remove(entityId);
        else if (HarnessEntityIndex.TYPE_ACCEPTANCE.equals(entityType)) state.getAcceptances().remove(entityId);
        else if (HarnessEntityIndex.TYPE_SUBMISSION.equals(entityType)) state.getSubmissions().remove(entityId);
        else if (HarnessEntityIndex.TYPE_REVIEW.equals(entityType)) state.getReviews().remove(entityId);
        else if (HarnessEntityIndex.TYPE_EXECUTION_REVIEW.equals(entityType)) state.getExecutionReviews().remove(entityId);
        else if (HarnessEntityIndex.TYPE_CONSENT.equals(entityType)) state.getConsents().remove(entityId);
        else if (HarnessEntityIndex.TYPE_ESCALATION.equals(entityType)) state.getEscalations().remove(entityId);
        else if (HarnessEntityIndex.TYPE_READ_SET.equals(entityType)) state.getReadSets().remove(entityId);
        else if (HarnessEntityIndex.TYPE_GATE_RUN.equals(entityType)) state.getGateRuns().remove(entityId);
        else if (HarnessEntityIndex.TYPE_STEER.equals(entityType)) state.getSteers().remove(entityId);
        else if (HarnessEntityIndex.TYPE_HANDOFF.equals(entityType)) state.getHandoffs().remove(entityId);
        else if (HarnessEntityIndex.TYPE_AGENT_BLUEPRINT.equals(entityType)) state.getAgentBlueprints().remove(entityId);
        else if (HarnessEntityIndex.TYPE_SQUAD_PACKAGE.equals(entityType)) state.getSquadPackages().remove(entityId);
        else if (HarnessEntityIndex.TYPE_SQUAD_RUN.equals(entityType)) state.getSquadRuns().remove(entityId);
        else if (HarnessEntityIndex.TYPE_TYPED_ARTIFACT.equals(entityType)) state.getTypedArtifacts().remove(entityId);
        else if (HarnessEntityIndex.TYPE_TODO.equals(entityType)) state.getTodos().remove(entityId);
        else if (HarnessEntityIndex.TYPE_WORK.equals(entityType)) state.getWorks().remove(entityId);
        else if (HarnessEntityIndex.TYPE_SCHEDULE.equals(entityType)) state.getSchedules().remove(entityId);
        else if (HarnessEntityIndex.TYPE_SCHEDULE_RUN.equals(entityType)) state.getScheduleRuns().remove(entityId);
        else if (HarnessEntityIndex.TYPE_ORPHAN_EXPORT.equals(entityType)) state.getOrphanExports().remove(entityId);
        else if (HarnessEntityIndex.TYPE_TOOL_INVOCATION.equals(entityType)) state.getToolInvocations().remove(entityId);
        else if (HarnessEntityIndex.TYPE_RULE.equals(entityType)) state.getLearnedRules().remove(entityId);
        else if (HarnessEntityIndex.TYPE_DECISIONS_PROVIDER.equals(entityType)) state.getDecisionsProviders().remove(entityId);
        else if (HarnessEntityIndex.TYPE_DECISIONS_SETTINGS.equals(entityType)) state.setDecisionsSettings(null);
        else if (HarnessEntityIndex.TYPE_DELEGATED_TOKEN.equals(entityType)) state.getDelegatedTokens().remove(entityId);
        else if (HarnessEntityIndex.TYPE_SESSION.equals(entityType)) state.getSessions().remove(entityId);
        else if (HarnessEntityIndex.TYPE_IDEMPOTENCY.equals(entityType)) state.getIdempotency().remove(entityId);
        else if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) state.getRelations().remove(entityId);
        else if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) state.getLeases().remove(entityId);
        else if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) state.getFleetNodes().remove(entityId);
        else if (HarnessEntityIndex.isExtensionEntityType(entityType)) state.getExtensionEntities().remove(versionKey(entityType, entityId));
    }

    static HarnessEntityRecord fromRelation(String tenantId, String harnessId, RelationRecord r) {
        return HarnessEntityRecord.builder()
                .tenantId(tenantId).harnessId(harnessId)
                .entityType(HarnessEntityIndex.TYPE_RELATION).entityId(r.getRelationId())
                .entityVersion(1L).scopeKey(HarnessSupport.normalizeScope(r.getScopeKey()))
                .refId(r.getToId()).status(r.getType() == null ? null : r.getType().name())
                .updatedAtEpochMs(r.getCreatedAtEpochMs()).payloadJson(HarnessJson.toJson(r))
                .build();
    }

    static HarnessEntityRecord fromLease(String tenantId, String harnessId, LeaseRecord r) {
        String status = r.getReleasedAtEpochMs() > 0L ? "RELEASED" : "ACTIVE";
        long updatedAt = Math.max(r.getAcquiredAtEpochMs(), r.getReleasedAtEpochMs());
        return HarnessEntityRecord.builder()
                .tenantId(tenantId).harnessId(harnessId)
                .entityType(HarnessEntityIndex.TYPE_LEASE).entityId(r.getLeaseId())
                .entityVersion(Math.max(1L, r.getFencingToken()))
                .executionId(r.getExecutionId()).refId(r.getWorkerId()).status(status)
                .updatedAtEpochMs(updatedAt).payloadJson(HarnessJson.toJson(r))
                .build();
    }

    static HarnessEntityRecord fromFleetNode(String tenantId, String harnessId, FleetNodeRecord r) {
        return HarnessEntityRecord.builder()
                .tenantId(tenantId).harnessId(harnessId)
                .entityType(HarnessEntityIndex.TYPE_FLEET_NODE).entityId(r.getNodeId())
                .entityVersion(Math.max(1L, r.getVersion()))
                .refId(r.getNodeId()).status(r.getStatus() == null ? null : r.getStatus().name())
                .updatedAtEpochMs(Math.max(r.getJoinedAtEpochMs(), r.getLastHeartbeatEpochMs()))
                .payloadJson(HarnessJson.toJson(r))
                .build();
    }

    static String versionKey(String entityType, String entityId) {
        return entityType + ":" + entityId;
    }

    private static HarnessEntityRecord applyVersionOverride(HarnessEntityRecord record,
                                                            Map<String, Long> versionOverrides) {
        if (record == null || versionOverrides == null) {
            return record;
        }
        Long override = versionOverrides.get(versionKey(record.getEntityType(), record.getEntityId()));
        if (override != null && override.longValue() > record.getEntityVersion()) {
            record.setEntityVersion(override.longValue());
        }
        return record;
    }

    private static HarnessEntityRecord getRawEntity(String tenantId,
                                                    String harnessId,
                                                    HarnessState state,
                                                    String entityType,
                                                    String entityId) {
        if (HarnessEntityIndex.TYPE_TASK.equals(entityType)) {
            TaskRecord r = state.getTasks().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromTask(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_EXECUTION.equals(entityType)) {
            ExecutionRecord r = state.getExecutions().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromExecution(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_FACT.equals(entityType)) {
            FactRecord r = state.getFacts().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromFact(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_DECISION.equals(entityType)) {
            DecisionRecord r = state.getDecisions().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromDecision(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_EVIDENCE.equals(entityType)) {
            EvidenceRecord r = state.getEvidence().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromEvidence(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_CHECKPOINT.equals(entityType)) {
            CheckpointRecord r = state.getCheckpoints().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromCheckpoint(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_WAIT.equals(entityType)) {
            WaitRecord r = state.getWaits().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromWait(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_WAKEUP.equals(entityType)) {
            WakeupRecord r = state.getWakeups().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromWakeup(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_SESSION_LEASE.equals(entityType)) {
            SessionLeaseRecord r = state.getSessionLeases().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromSessionLease(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_GATE.equals(entityType)) {
            GateRecord r = state.getGates().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromGate(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_ACCEPTANCE.equals(entityType)) {
            AcceptanceRecord r = state.getAcceptances().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromAcceptance(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_SUBMISSION.equals(entityType)) {
            SubmissionRecord r = state.getSubmissions().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromSubmission(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_REVIEW.equals(entityType)) {
            ReviewRecord r = state.getReviews().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromReview(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_EXECUTION_REVIEW.equals(entityType)) {
            ExecutionReviewRecord r = state.getExecutionReviews().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromExecutionReview(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_CONSENT.equals(entityType)) {
            ContentPinnedConsentRecord r = state.getConsents().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromConsent(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_ESCALATION.equals(entityType)) {
            EscalationRecord r = state.getEscalations().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromEscalation(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_READ_SET.equals(entityType)) {
            ReadSetEntry r = state.getReadSets().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromReadSet(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_GATE_RUN.equals(entityType)) {
            GateRunRecord r = state.getGateRuns().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromGateRun(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_STEER.equals(entityType)) {
            SteerRecord r = state.getSteers().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromSteer(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_HANDOFF.equals(entityType)) {
            HandoffRecord r = state.getHandoffs().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromHandoff(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_AGENT_BLUEPRINT.equals(entityType)) {
            AgentBlueprintRecord r = state.getAgentBlueprints().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromAgentBlueprint(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_SQUAD_PACKAGE.equals(entityType)) {
            SquadPackageRecord r = state.getSquadPackages().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromSquadPackage(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_SQUAD_RUN.equals(entityType)) {
            SquadRunRecord r = state.getSquadRuns().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromSquadRun(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_TYPED_ARTIFACT.equals(entityType)) {
            TypedArtifactRecord r = state.getTypedArtifacts().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromTypedArtifact(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_TODO.equals(entityType)) {
            TodoRecord r = state.getTodos().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromTodo(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_WORK.equals(entityType)) {
            WorkRecord r = state.getWorks().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromWork(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_SCHEDULE.equals(entityType)) {
            ScheduleRecord r = state.getSchedules().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromSchedule(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_SCHEDULE_RUN.equals(entityType)) {
            ScheduleRunRecord r = state.getScheduleRuns().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromScheduleRun(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_ORPHAN_EXPORT.equals(entityType)) {
            OrphanHandoffExport r = state.getOrphanExports().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromOrphanExport(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_TOOL_INVOCATION.equals(entityType)) {
            ToolInvocationRecord r = state.getToolInvocations().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromToolInvocation(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_RULE.equals(entityType)) {
            HarnessRule r = state.getLearnedRules().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromRule(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_DECISIONS_PROVIDER.equals(entityType)) {
            DecisionsProviderRecord r = state.getDecisionsProviders().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromDecisionsProvider(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_DECISIONS_SETTINGS.equals(entityType)) {
            DecisionsSettingsRecord r = state.getDecisionsSettings();
            if (r == null || !DecisionsSettingsRecord.SINGLETON_ENTITY_ID.equals(entityId)) {
                return null;
            }
            return HarnessEntityIndex.fromDecisionsSettings(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_DELEGATED_TOKEN.equals(entityType)) {
            DelegatedExecutionTokenRecord r = state.getDelegatedTokens().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromDelegatedToken(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_SESSION.equals(entityType)) {
            AgentSessionSnapshot r = state.getSessions().get(entityId);
            return r == null ? null : HarnessEntityIndex.fromSession(tenantId, harnessId, entityId, r);
        }
        if (HarnessEntityIndex.TYPE_IDEMPOTENCY.equals(entityType)) {
            String target = state.getIdempotency().get(entityId);
            return target == null ? null : HarnessEntityIndex.fromIdempotency(tenantId, harnessId, entityId, target);
        }
        if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
            RelationRecord r = state.getRelations().get(entityId);
            return r == null ? null : fromRelation(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
            LeaseRecord r = state.getLeases().get(entityId);
            return r == null ? null : fromLease(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
            FleetNodeRecord r = state.getFleetNodes().get(entityId);
            return r == null ? null : fromFleetNode(tenantId, harnessId, r);
        }
        if (HarnessEntityIndex.isExtensionEntityType(entityType)) {
            HarnessEntityRecord ext = state.getExtensionEntities().get(versionKey(entityType, entityId));
            if (ext == null) {
                return null;
            }
            HarnessEntityRecord copy = ext.copy();
            if (copy.getTenantId() == null) copy.setTenantId(tenantId);
            if (copy.getHarnessId() == null) copy.setHarnessId(harnessId);
            return copy;
        }
        return null;
    }

    private static List<HarnessEntityRecord> extractByType(String tenantId,
                                                           String harnessId,
                                                           HarnessState state,
                                                           String entityType) {
        List<HarnessEntityRecord> out = new ArrayList<HarnessEntityRecord>();
        if (entityType == null) {
            out.addAll(HarnessEntityIndex.extractTableEntitiesFromState(tenantId, harnessId, state).values());
            return out;
        }
        if (HarnessEntityIndex.TYPE_TASK.equals(entityType)) {
            for (TaskRecord r : state.getTasks().values()) if (r != null) out.add(HarnessEntityIndex.fromTask(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_EXECUTION.equals(entityType)) {
            for (ExecutionRecord r : state.getExecutions().values()) if (r != null) out.add(HarnessEntityIndex.fromExecution(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_FACT.equals(entityType)) {
            for (FactRecord r : state.getFacts().values()) if (r != null) out.add(HarnessEntityIndex.fromFact(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_DECISION.equals(entityType)) {
            for (DecisionRecord r : state.getDecisions().values()) if (r != null) out.add(HarnessEntityIndex.fromDecision(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_EVIDENCE.equals(entityType)) {
            for (EvidenceRecord r : state.getEvidence().values()) if (r != null) out.add(HarnessEntityIndex.fromEvidence(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_CHECKPOINT.equals(entityType)) {
            for (CheckpointRecord r : state.getCheckpoints().values()) if (r != null) out.add(HarnessEntityIndex.fromCheckpoint(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_WAIT.equals(entityType)) {
            for (WaitRecord r : state.getWaits().values()) if (r != null) out.add(HarnessEntityIndex.fromWait(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_WAKEUP.equals(entityType)) {
            for (WakeupRecord r : state.getWakeups().values()) if (r != null) out.add(HarnessEntityIndex.fromWakeup(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_SESSION_LEASE.equals(entityType)) {
            for (SessionLeaseRecord r : state.getSessionLeases().values()) if (r != null) out.add(HarnessEntityIndex.fromSessionLease(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_GATE.equals(entityType)) {
            for (GateRecord r : state.getGates().values()) if (r != null) out.add(HarnessEntityIndex.fromGate(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_ACCEPTANCE.equals(entityType)) {
            for (AcceptanceRecord r : state.getAcceptances().values()) if (r != null) out.add(HarnessEntityIndex.fromAcceptance(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_SUBMISSION.equals(entityType)) {
            for (SubmissionRecord r : state.getSubmissions().values()) if (r != null) out.add(HarnessEntityIndex.fromSubmission(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_REVIEW.equals(entityType)) {
            for (ReviewRecord r : state.getReviews().values()) if (r != null) out.add(HarnessEntityIndex.fromReview(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_EXECUTION_REVIEW.equals(entityType)) {
            for (ExecutionReviewRecord r : state.getExecutionReviews().values()) if (r != null) out.add(HarnessEntityIndex.fromExecutionReview(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_CONSENT.equals(entityType)) {
            for (ContentPinnedConsentRecord r : state.getConsents().values()) if (r != null) out.add(HarnessEntityIndex.fromConsent(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_ESCALATION.equals(entityType)) {
            for (EscalationRecord r : state.getEscalations().values()) if (r != null) out.add(HarnessEntityIndex.fromEscalation(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_READ_SET.equals(entityType)) {
            for (ReadSetEntry r : state.getReadSets().values()) if (r != null) out.add(HarnessEntityIndex.fromReadSet(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_GATE_RUN.equals(entityType)) {
            for (GateRunRecord r : state.getGateRuns().values()) if (r != null) out.add(HarnessEntityIndex.fromGateRun(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_STEER.equals(entityType)) {
            for (SteerRecord r : state.getSteers().values()) if (r != null) out.add(HarnessEntityIndex.fromSteer(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_HANDOFF.equals(entityType)) {
            for (HandoffRecord r : state.getHandoffs().values()) if (r != null) out.add(HarnessEntityIndex.fromHandoff(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_AGENT_BLUEPRINT.equals(entityType)) {
            for (AgentBlueprintRecord r : state.getAgentBlueprints().values()) if (r != null) out.add(HarnessEntityIndex.fromAgentBlueprint(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_SQUAD_PACKAGE.equals(entityType)) {
            for (SquadPackageRecord r : state.getSquadPackages().values()) if (r != null) out.add(HarnessEntityIndex.fromSquadPackage(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_SQUAD_RUN.equals(entityType)) {
            for (SquadRunRecord r : state.getSquadRuns().values()) if (r != null) out.add(HarnessEntityIndex.fromSquadRun(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_TYPED_ARTIFACT.equals(entityType)) {
            for (TypedArtifactRecord r : state.getTypedArtifacts().values()) if (r != null) out.add(HarnessEntityIndex.fromTypedArtifact(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_TODO.equals(entityType)) {
            for (TodoRecord r : state.getTodos().values()) if (r != null) out.add(HarnessEntityIndex.fromTodo(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_WORK.equals(entityType)) {
            for (WorkRecord r : state.getWorks().values()) if (r != null) out.add(HarnessEntityIndex.fromWork(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_SCHEDULE.equals(entityType)) {
            for (ScheduleRecord r : state.getSchedules().values()) if (r != null) out.add(HarnessEntityIndex.fromSchedule(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_SCHEDULE_RUN.equals(entityType)) {
            for (ScheduleRunRecord r : state.getScheduleRuns().values()) if (r != null) out.add(HarnessEntityIndex.fromScheduleRun(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_ORPHAN_EXPORT.equals(entityType)) {
            for (OrphanHandoffExport r : state.getOrphanExports().values()) if (r != null) out.add(HarnessEntityIndex.fromOrphanExport(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_TOOL_INVOCATION.equals(entityType)) {
            for (ToolInvocationRecord r : state.getToolInvocations().values()) if (r != null) out.add(HarnessEntityIndex.fromToolInvocation(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_RULE.equals(entityType)) {
            for (HarnessRule r : state.getLearnedRules().values()) if (r != null) out.add(HarnessEntityIndex.fromRule(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_DECISIONS_PROVIDER.equals(entityType)) {
            for (DecisionsProviderRecord r : state.getDecisionsProviders().values()) if (r != null) out.add(HarnessEntityIndex.fromDecisionsProvider(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_DECISIONS_SETTINGS.equals(entityType)) {
            if (state.getDecisionsSettings() != null) out.add(HarnessEntityIndex.fromDecisionsSettings(tenantId, harnessId, state.getDecisionsSettings()));
        } else if (HarnessEntityIndex.TYPE_DELEGATED_TOKEN.equals(entityType)) {
            for (DelegatedExecutionTokenRecord r : state.getDelegatedTokens().values()) if (r != null) out.add(HarnessEntityIndex.fromDelegatedToken(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_SESSION.equals(entityType)) {
            for (Map.Entry<String, AgentSessionSnapshot> e : state.getSessions().entrySet()) {
                if (e.getKey() != null && e.getValue() != null) out.add(HarnessEntityIndex.fromSession(tenantId, harnessId, e.getKey(), e.getValue()));
            }
        } else if (HarnessEntityIndex.TYPE_IDEMPOTENCY.equals(entityType)) {
            for (Map.Entry<String, String> e : state.getIdempotency().entrySet()) {
                if (e.getKey() != null && e.getValue() != null) out.add(HarnessEntityIndex.fromIdempotency(tenantId, harnessId, e.getKey(), e.getValue()));
            }
        } else if (HarnessEntityIndex.TYPE_RELATION.equals(entityType)) {
            for (RelationRecord r : state.getRelations().values()) if (r != null) out.add(fromRelation(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_LEASE.equals(entityType)) {
            for (LeaseRecord r : state.getLeases().values()) if (r != null) out.add(fromLease(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.TYPE_FLEET_NODE.equals(entityType)) {
            for (FleetNodeRecord r : state.getFleetNodes().values()) if (r != null) out.add(fromFleetNode(tenantId, harnessId, r));
        } else if (HarnessEntityIndex.isExtensionEntityType(entityType)) {
            for (HarnessEntityRecord ext : state.getExtensionEntities().values()) {
                if (ext != null && entityType.equals(ext.getEntityType())) {
                    HarnessEntityRecord copy = ext.copy();
                    if (copy.getTenantId() == null) copy.setTenantId(tenantId);
                    if (copy.getHarnessId() == null) copy.setHarnessId(harnessId);
                    out.add(copy);
                }
            }
        }
        return out;
    }
}
