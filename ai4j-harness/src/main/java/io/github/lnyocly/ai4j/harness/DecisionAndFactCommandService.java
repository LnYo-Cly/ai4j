package io.github.lnyocly.ai4j.harness;

import java.util.List;

/**
 * Cohesive command delegate for relations, facts, decisions, learned rules,
 * and evidence mutations in the Harness ledger.
 */
final class DecisionAndFactCommandService {

    private final HarnessStore store;
    private final HarnessIncrementalStore incrementalStore;
    private final HarnessContract contract;
    private final HarnessEventJournal eventJournal;
    private final HarnessActor defaultActor;

    DecisionAndFactCommandService(HarnessStore store,
                                  HarnessIncrementalStore incrementalStore,
                                  HarnessContract contract,
                                  HarnessEventJournal eventJournal,
                                  HarnessActor defaultActor) {
        this.store = store;
        this.incrementalStore = incrementalStore;
        this.contract = contract;
        this.eventJournal = eventJournal;
        this.defaultActor = defaultActor;
    }

    RelationRecord addRelation(final HarnessRelationSpec spec, HarnessActor actor) {
        if (spec == null || spec.getType() == null) {
            throw new HarnessValidationException("relation type is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<RelationRecord>() {
                    @Override
                    public RelationRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        validateRelationSpec(ctx, spec);
                        RelationRecord existing = ctx.findRelation(
                                spec.getType(), spec.getFromKind(), spec.getFromId(),
                                spec.getToKind(), spec.getToId());
                        if (existing != null) {
                            return existing.copy();
                        }
                        if (isGraphRelation(spec.getType())
                                && HarnessProjectionEngine.wouldCreateCycle(ctx,
                                spec.getType(), spec.getFromId(), spec.getToId())) {
                            throw new HarnessConflictException("relation would create a cycle: "
                                    + spec.getFromId() + " -> " + spec.getToId());
                        }
                        String relationScope = resolveRelationScope(ctx, spec);
                        String id = HarnessSupport.valueOrGenerated(null, "rel_");
                        RelationRecord relation = RelationRecord.builder()
                                .relationId(id)
                                .scopeKey(relationScope)
                                .type(spec.getType())
                                .fromKind(spec.getFromKind())
                                .fromId(spec.getFromId())
                                .toKind(spec.getToKind())
                                .toId(spec.getToId())
                                .createdBy(HarnessSupport.actorKey(effectiveActor, defaultActor))
                                .createdAtEpochMs(HarnessSupport.now())
                                .metadata(HarnessSupport.copyMap(spec.getMetadata()))
                                .build();
                        ctx.insertRelation(relation);
                        ctx.appendEvent("relation.created", HarnessEntityIndex.TYPE_RELATION, id, 1L,
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("type", relation.getType(),
                                        "from", relation.getFromId(), "to", relation.getToId()),
                                HarnessJson.toJson(relation), null);
                        return relation.copy();
                    }
                });
    }

    FactRecord recordFact(final HarnessFactSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("fact specification is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!effectiveActor.isPrivilegedSupervisor(true) && !contract.acceptsAgentFact(spec)) {
            throw new HarnessValidationException("the Harness contract rejected this Agent fact");
        }
        final String factId = HarnessSupport.valueOrGenerated(spec.getFactId(), "fact_");
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<FactRecord>() {
                    @Override
                    public FactRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        if (ctx.entityExists(HarnessEntityIndex.TYPE_FACT, factId)) {
                            throw new HarnessConflictException("fact already exists: " + factId);
                        }
                        String factTaskId = HarnessSupport.trimToNull(spec.getTaskId());
                        String factScope = relatedScope(ctx, spec.getScopeKey(),
                                factTaskId, EntityKind.TASK,
                                "fact and task scopes must match");
                        factScope = resolveEvidenceReferenceScope(ctx, spec.getEvidenceIds(),
                                factScope, factTaskId != null,
                                "fact and evidence scopes must match");
                        FactRecord fact = FactRecord.builder()
                                .factId(factId)
                                .scopeKey(factScope)
                                .taskId(factTaskId)
                                .statement(HarnessSupport.requireText(spec.getStatement(), "fact statement"))
                                .source(spec.getSource())
                                .confidence(spec.getConfidence())
                                .valid(true)
                                .version(1L)
                                .factTypeId(spec.getFactTypeId())
                                .factTypeVersion(spec.getFactTypeVersion())
                                .typedPayloadJson(spec.getTypedPayloadJson())
                                .observedCommit(HarnessSupport.trimToNull(spec.getObservedCommit()))
                                .createdAtEpochMs(HarnessSupport.now())
                                .provenance(HarnessSupport.provenance(
                                        effectiveActor, defaultActor, null, null, "fact", factId))
                                .evidenceIds(HarnessSupport.copyList(spec.getEvidenceIds()))
                                .metadata(HarnessSupport.copyMap(spec.getMetadata()))
                                .build();
                        HarnessEntityRecord entity = HarnessEntityIndex.fromFact(
                                ctx.getTenantId(), ctx.getHarnessId(), fact);
                        ctx.insertEntity(entity);
                        ctx.appendEvent("fact.recorded", HarnessEntityIndex.TYPE_FACT, factId, 1L,
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("taskId", fact.getTaskId(),
                                        "statement", fact.getStatement()),
                                entity.getPayloadJson(), null);
                        return fact.copy();
                    }
                });
    }

    FactRecord invalidateFact(String factId, final String reason, HarnessActor actor) {
        final String id = HarnessSupport.requireText(factId, "fact id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<FactRecord>() {
                    @Override
                    public FactRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_FACT, id);
                        FactRecord fact = row == null ? null : row.decode(FactRecord.class);
                        if (fact == null) {
                            throw new HarnessValidationException("fact not found: " + id);
                        }
                        fact.setValid(false);
                        fact.setInvalidatedBy(HarnessSupport.actorKey(effectiveActor, defaultActor)
                                + (reason == null ? "" : ": " + reason));
                        fact.setInvalidatedAtEpochMs(HarnessSupport.now());
                        fact.setVersion(Math.max(1L, fact.getVersion()) + 1L);
                        HarnessEntityRecord updated = HarnessEntityIndex.fromFact(
                                ctx.getTenantId(), ctx.getHarnessId(), fact);
                        updated.setEntityVersion(Math.max(fact.getVersion(), row.getEntityVersion() + 1L));
                        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                        ctx.appendEvent("fact.invalidated", HarnessEntityIndex.TYPE_FACT, id,
                                updated.getEntityVersion(),
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("reason", reason),
                                updated.getPayloadJson(), null);
                        return fact.copy();
                    }
                });
    }

    DecisionRecord proposeDecision(final HarnessDecisionSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("decision specification is required");
        }
        if (contract.requiresFalsifiableDecisions()) {
            HarnessSupport.requireText(spec.getChosenOption(), "falsifiable decision chosen option");
            if (spec.getRejected() == null || spec.getRejected().isEmpty()) {
                throw new HarnessValidationException("falsifiable decision requires rejected alternatives");
            }
            if (spec.getClaims() == null || spec.getClaims().isEmpty()) {
                throw new HarnessValidationException("falsifiable decision requires verifiable claims");
            }
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String decisionId = HarnessSupport.valueOrGenerated(spec.getDecisionId(), "decision_");
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<DecisionRecord>() {
                    @Override
                    public DecisionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        if (ctx.entityExists(HarnessEntityIndex.TYPE_DECISION, decisionId)) {
                            throw new HarnessConflictException("decision already exists: " + decisionId);
                        }
                        String decisionTaskId = HarnessSupport.trimToNull(spec.getTaskId());
                        String decisionScope = relatedScope(ctx, spec.getScopeKey(),
                                decisionTaskId, EntityKind.TASK,
                                "decision and task scopes must match");
                        decisionScope = resolveFactReferenceScope(ctx, spec.getFactIds(),
                                decisionScope, decisionTaskId != null,
                                "decision and fact scopes must match");
                        decisionScope = resolveEvidenceReferenceScope(ctx, spec.getEvidenceIds(),
                                decisionScope, decisionTaskId != null,
                                "decision and evidence scopes must match");
                        DecisionRecord decision = DecisionRecord.builder()
                                .decisionId(decisionId)
                                .scopeKey(decisionScope)
                                .taskId(decisionTaskId)
                                .question(HarnessSupport.requireText(spec.getQuestion(), "decision question"))
                                .chosenOption(spec.getChosenOption())
                                .rejected(HarnessSupport.copyList(spec.getRejected()))
                                .claims(KnowledgeLedgerService.normalizeClaims(spec.getClaims()))
                                .rationale(spec.getRationale())
                                .status(DecisionStatus.PROPOSED)
                                .reckonStatus(ReckonStatus.UNRECKONED)
                                .proposer(HarnessSupport.copyActor(effectiveActor))
                                .createdAtEpochMs(HarnessSupport.now())
                                .version(1L)
                                .factIds(HarnessSupport.copyList(spec.getFactIds()))
                                .evidenceIds(HarnessSupport.copyList(spec.getEvidenceIds()))
                                .build();
                        HarnessEntityRecord entity = HarnessEntityIndex.fromDecision(
                                ctx.getTenantId(), ctx.getHarnessId(), decision);
                        ctx.insertEntity(entity);
                        ctx.appendEvent("decision.proposed", HarnessEntityIndex.TYPE_DECISION, decisionId, 1L,
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("taskId", decision.getTaskId(),
                                        "question", decision.getQuestion()),
                                entity.getPayloadJson(), null);
                        return decision.copy();
                    }
                });
    }

    DecisionRecord resolveDecision(String decisionId,
                                   final DecisionStatus status,
                                   final String rationale,
                                   HarnessActor actor) {
        final String id = HarnessSupport.requireText(decisionId, "decision id");
        if (status != DecisionStatus.ACCEPTED && status != DecisionStatus.REJECTED) {
            throw new HarnessValidationException("decision resolution must be ACCEPTED or REJECTED");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!effectiveActor.isPrivilegedSupervisor(true)) {
            throw new HarnessValidationException("an Agent/Worker/unknown actor may propose a decision but cannot resolve it");
        }
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<DecisionRecord>() {
                    @Override
                    public DecisionRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_DECISION, id);
                        DecisionRecord decision = row == null ? null : row.decode(DecisionRecord.class);
                        if (decision == null) {
                            throw new HarnessValidationException("decision not found: " + id);
                        }
                        decision.setStatus(status);
                        decision.setRationale(rationale == null ? decision.getRationale() : rationale);
                        decision.setArbiter(HarnessSupport.copyActor(effectiveActor));
                        decision.setResolvedAtEpochMs(HarnessSupport.now());
                        decision.setVersion(Math.max(1L, decision.getVersion()) + 1L);
                        HarnessEntityRecord updated = HarnessEntityIndex.fromDecision(
                                ctx.getTenantId(), ctx.getHarnessId(), decision);
                        updated.setEntityVersion(Math.max(decision.getVersion(), row.getEntityVersion() + 1L));
                        ctx.updateEntityOptimistic(updated, row.getEntityVersion());
                        ctx.appendEvent("decision.resolved", HarnessEntityIndex.TYPE_DECISION, id,
                                updated.getEntityVersion(),
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("status", status),
                                updated.getPayloadJson(), null);
                        return decision.copy();
                    }
                });
    }

    HarnessRule promoteLesson(final String decisionId,
                              final HarnessRuleSpec spec,
                              HarnessActor actor) {
        final String id = HarnessSupport.requireText(decisionId, "decision id");
        if (spec == null || spec.getKind() == null) {
            throw new HarnessValidationException("rule kind is required");
        }
        final String payload = HarnessSupport.requireText(spec.getPayload(), "rule payload");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!contract.mayPromoteLesson(effectiveActor)) {
            throw new HarnessValidationException("actor is not allowed to promote lessons into rules");
        }
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<HarnessRule>() {
            @Override
            public HarnessRule apply(HarnessState state) {
                DecisionRecord decision = state.getDecisions().get(id);
                if (decision == null) {
                    throw new HarnessValidationException("decision not found: " + id);
                }
                if (decision.getStatus() != DecisionStatus.ACCEPTED) {
                    throw new HarnessConflictException(
                            "only an ACCEPTED decision can be promoted to a rule: " + id);
                }
                String preset = HarnessSupport.trimToNull(spec.getPreset());
                for (HarnessRule existing : state.getLearnedRules().values()) {
                    if (existing != null && existing.isEnabled()
                            && id.equals(existing.getDecisionId())
                            && spec.getKind() == existing.getKind()
                            && payload.equals(existing.getPayload())
                            && HarnessSupport.safeEquals(preset, existing.getPreset())) {
                        return existing.copy();
                    }
                }
                String ruleId = HarnessSupport.valueOrGenerated(spec.getRuleId(), "rule_");
                HarnessRule rule = HarnessRule.builder()
                        .ruleId(ruleId)
                        .scopeKey(decision.getScopeKey())
                        .decisionId(id)
                        .kind(spec.getKind())
                        .payload(payload)
                        .preset(preset)
                        .promotedBy(HarnessSupport.copyActor(effectiveActor))
                        .promotedAtEpochMs(HarnessSupport.now())
                        .enabled(true)
                        .build();
                state.getLearnedRules().put(ruleId, rule);
                eventJournal.addEvent(state, "rule.promoted", ruleId, effectiveActor,
                        HarnessSupport.mapOf("decisionId", id, "kind", spec.getKind().name(), "payload", payload));
                return rule.copy();
            }
        });
    }

    HarnessRule revokeLesson(final String ruleId, HarnessActor actor) {
        final String id = HarnessSupport.requireText(ruleId, "rule id");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!contract.mayPromoteLesson(effectiveActor)) {
            throw new HarnessValidationException("actor is not allowed to revoke learned rules");
        }
        return HarnessSupport.write(store, new HarnessSupport.StateCommand<HarnessRule>() {
            @Override
            public HarnessRule apply(HarnessState state) {
                HarnessRule rule = state.getLearnedRules().get(id);
                if (rule == null) {
                    throw new HarnessValidationException("learned rule not found: " + id);
                }
                if (rule.isEnabled()) {
                    rule.setEnabled(false);
                    rule.setRevokedBy(HarnessSupport.copyActor(effectiveActor));
                    rule.setRevokedAtEpochMs(HarnessSupport.now());
                    eventJournal.addEvent(state, "rule.revoked", id, effectiveActor,
                            HarnessSupport.mapOf("decisionId", rule.getDecisionId()));
                }
                return rule.copy();
            }
        });
    }

    EvidenceRecord recordEvidence(final HarnessEvidenceSpec spec, HarnessActor actor) {
        if (spec == null) {
            throw new HarnessValidationException("evidence specification is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String evidenceId = HarnessSupport.valueOrGenerated(spec.getEvidenceId(), "evidence_");
        return incrementalStore.inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<EvidenceRecord>() {
                    @Override
                    public EvidenceRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                        if (ctx.entityExists(HarnessEntityIndex.TYPE_EVIDENCE, evidenceId)) {
                            throw new HarnessConflictException("evidence already exists: " + evidenceId);
                        }
                        String evidenceTaskId = HarnessSupport.trimToNull(spec.getTaskId());
                        String evidenceExecutionId = HarnessSupport.trimToNull(spec.getExecutionId());
                        String evidenceScope = relatedScope(ctx, spec.getScopeKey(),
                                evidenceTaskId, EntityKind.TASK,
                                "evidence and task scopes must match");
                        if (evidenceExecutionId != null) {
                            ExecutionRecord execution = ctx.getEntityAs(
                                    HarnessEntityIndex.TYPE_EXECUTION, evidenceExecutionId, ExecutionRecord.class);
                            if (execution == null) {
                                throw new HarnessValidationException("execution not found: " + evidenceExecutionId);
                            }
                            String executionTaskId = HarnessSupport.trimToNull(execution.getTaskId());
                            if (evidenceTaskId != null && !evidenceTaskId.equals(executionTaskId)) {
                                throw new HarnessConflictException("evidence task and execution tasks must match");
                            }
                            if (evidenceTaskId == null && executionTaskId != null) {
                                evidenceTaskId = executionTaskId;
                            }
                            if (evidenceTaskId != null) {
                                requireTask(ctx, evidenceTaskId);
                                HarnessSupport.assertSameScope(evidenceScope, execution.getScopeKey(),
                                        "evidence and execution scopes must match");
                            } else {
                                HarnessSupport.assertCompatibleScope(evidenceScope, execution.getScopeKey(),
                                        "evidence and execution scopes must match");
                                if (evidenceScope == null) {
                                    evidenceScope = HarnessSupport.normalizeScope(execution.getScopeKey());
                                }
                            }
                        }
                        EvidenceRecord evidence = EvidenceRecord.builder()
                                .evidenceId(evidenceId)
                                .scopeKey(evidenceScope)
                                .taskId(evidenceTaskId)
                                .executionId(evidenceExecutionId)
                                .kind(spec.getKind())
                                .location(spec.getLocation())
                                .summary(spec.getSummary())
                                .contentRef(spec.getContentRef())
                                .createdAtEpochMs(HarnessSupport.now())
                                .provenance(HarnessSupport.provenance(effectiveActor, defaultActor,
                                        evidenceExecutionId, null, "evidence", evidenceId))
                                .build();
                        HarnessEntityRecord entity = HarnessEntityIndex.fromEvidence(
                                ctx.getTenantId(), ctx.getHarnessId(), evidence);
                        ctx.insertEntity(entity);
                        ctx.appendEvent("evidence.recorded", HarnessEntityIndex.TYPE_EVIDENCE, evidenceId, 1L,
                                HarnessSupport.actorKey(effectiveActor, defaultActor),
                                HarnessSupport.mapOf("taskId", evidence.getTaskId(),
                                        "executionId", evidence.getExecutionId(), "kind", evidence.getKind()),
                                entity.getPayloadJson(), null);
                        return evidence.copy();
                    }
                });
    }

    String resolveEvidenceReferenceScope(HarnessIncrementalStore.ReadContext ctx,
                                         List<String> evidenceIds,
                                         String currentScope,
                                         boolean scopeAnchored,
                                         String mismatchMessage) {
        String resolvedScope = HarnessSupport.normalizeScope(currentScope);
        boolean scopeBound = scopeAnchored || resolvedScope != null;
        for (String evidenceId : HarnessSupport.copyList(evidenceIds)) {
            String id = HarnessSupport.requireText(evidenceId, "evidence id");
            EvidenceRecord evidence = ctx.getEntityAs(HarnessEntityIndex.TYPE_EVIDENCE, id, EvidenceRecord.class);
            if (evidence == null) {
                throw new HarnessValidationException("evidence not found: " + id);
            }
            String evidenceScope = HarnessSupport.normalizeScope(evidence.getScopeKey());
            if (!scopeBound) {
                resolvedScope = evidenceScope;
                scopeBound = true;
            } else {
                HarnessSupport.assertSameScope(resolvedScope, evidenceScope, mismatchMessage);
            }
        }
        return resolvedScope;
    }

    private void validateRelationSpec(HarnessIncrementalStore.ReadContext ctx, HarnessRelationSpec spec) {
        if (spec.getFromKind() == null || spec.getToKind() == null) {
            throw new HarnessValidationException("relation endpoints must have kinds");
        }
        String fromId = HarnessSupport.requireText(spec.getFromId(), "relation from id");
        String toId = HarnessSupport.requireText(spec.getToId(), "relation to id");
        if (spec.getType() == RelationType.PARENT_OF || spec.getType() == RelationType.DEPENDS_ON) {
            if (spec.getFromKind() != EntityKind.TASK || spec.getToKind() != EntityKind.TASK) {
                throw new HarnessValidationException(spec.getType() + " relations must connect tasks");
            }
        }
        if (!HarnessProjectionEngine.entityExists(ctx, spec.getFromKind(), fromId)
                || !HarnessProjectionEngine.entityExists(ctx, spec.getToKind(), toId)) {
            throw new HarnessValidationException("relation endpoint does not exist");
        }
        resolveRelationScope(ctx, spec);
    }

    private String resolveRelationScope(HarnessIncrementalStore.ReadContext ctx, HarnessRelationSpec spec) {
        String explicit = HarnessSupport.normalizeScope(spec.getScopeKey());
        String fromScope = HarnessProjectionEngine.entityScope(ctx, spec.getFromKind(), spec.getFromId());
        String toScope = HarnessProjectionEngine.entityScope(ctx, spec.getToKind(), spec.getToId());
        HarnessSupport.assertCompatibleScope(fromScope, toScope,
                "relation endpoints must use the same scope");
        HarnessSupport.assertCompatibleScope(explicit, fromScope,
                "relation scope does not match its source entity");
        HarnessSupport.assertCompatibleScope(explicit, toScope,
                "relation scope does not match its target entity");
        return explicit == null ? (fromScope == null ? toScope : fromScope) : explicit;
    }

    private String resolveFactReferenceScope(HarnessIncrementalStore.ReadContext ctx,
                                             List<String> factIds,
                                             String currentScope,
                                             boolean scopeAnchored,
                                             String mismatchMessage) {
        String resolvedScope = HarnessSupport.normalizeScope(currentScope);
        boolean scopeBound = scopeAnchored || resolvedScope != null;
        for (String factId : HarnessSupport.copyList(factIds)) {
            String id = HarnessSupport.requireText(factId, "fact id");
            FactRecord fact = ctx.getEntityAs(HarnessEntityIndex.TYPE_FACT, id, FactRecord.class);
            if (fact == null) {
                throw new HarnessValidationException("fact not found: " + id);
            }
            String factScope = HarnessSupport.normalizeScope(fact.getScopeKey());
            if (!scopeBound) {
                resolvedScope = factScope;
                scopeBound = true;
            } else {
                HarnessSupport.assertSameScope(resolvedScope, factScope, mismatchMessage);
            }
        }
        return resolvedScope;
    }

    private String relatedScope(HarnessIncrementalStore.ReadContext ctx,
                                String explicitScope,
                                String entityId,
                                EntityKind entityKind,
                                String mismatchMessage) {
        String scope = HarnessSupport.normalizeScope(explicitScope);
        if (entityId == null || entityId.trim().isEmpty()) {
            return scope;
        }
        if (!HarnessProjectionEngine.entityExists(ctx, entityKind, entityId)) {
            throw new HarnessValidationException(entityKind + " not found: " + entityId);
        }
        String entityScope = HarnessProjectionEngine.entityScope(ctx, entityKind, entityId);
        if (scope != null) {
            HarnessSupport.assertSameScope(scope, entityScope, mismatchMessage);
        }
        return scope == null ? entityScope : scope;
    }

    private TaskRecord requireTask(HarnessIncrementalStore.ReadContext ctx, String taskId) {
        TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, taskId, TaskRecord.class);
        if (task == null) {
            throw new HarnessValidationException("task not found: " + taskId);
        }
        return task;
    }

    private boolean isGraphRelation(RelationType type) {
        return RelationType.PARENT_OF.equals(type) || RelationType.DEPENDS_ON.equals(type);
    }
}
