package io.github.lnyocly.ai4j.harness.docsync;

import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.WorkRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private canonical entity codec for {@link DocSyncService} bridging
 * Decisions, Rules, Facts, Works, and Tasks to derived Markdown frontmatter + prose.
 */
final class DocSyncEntityCodec {

    private DocSyncEntityCodec() {
    }

    static final class CanonicalDoc {
        final String docId;
        final String entityType;
        final String entityId;
        final String scopeKey;
        final String relativePath;
        final long entityVersion;
        final Map<String, String> frontmatter;
        final String body;

        CanonicalDoc(String docId, String entityType, String entityId, String scopeKey,
                     String relativePath, long entityVersion,
                     Map<String, String> frontmatter, String body) {
            this.docId = docId;
            this.entityType = entityType;
            this.entityId = entityId;
            this.scopeKey = scopeKey;
            this.relativePath = relativePath;
            this.entityVersion = entityVersion;
            this.frontmatter = frontmatter;
            this.body = body;
        }
    }

    static List<CanonicalDoc> loadCanonicalDocs(HarnessIncrementalStore store, final String scopeKey) {
        return store.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<CanonicalDoc>>() {
            @Override
            public List<CanonicalDoc> execute(HarnessIncrementalStore.ReadContext ctx) {
                List<CanonicalDoc> docs = new ArrayList<CanonicalDoc>();
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISION, scopeKey, null)) {
                    DecisionRecord rec = row.decode(DecisionRecord.class);
                    if (rec != null) {
                        docs.add(toDecisionDoc(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_RULE, scopeKey, null)) {
                    HarnessRule rec = row.decode(HarnessRule.class);
                    if (rec != null) {
                        docs.add(toRuleDoc(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_FACT, scopeKey, null)) {
                    FactRecord rec = row.decode(FactRecord.class);
                    if (rec != null) {
                        docs.add(toFactDoc(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_WORK, scopeKey, null)) {
                    WorkRecord rec = row.decode(WorkRecord.class);
                    if (rec != null) {
                        docs.add(toWorkDoc(rec));
                    }
                }
                for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_TASK, scopeKey, null)) {
                    TaskRecord rec = row.decode(TaskRecord.class);
                    if (rec != null) {
                        docs.add(toTaskDoc(rec));
                    }
                }
                Collections.sort(docs, new Comparator<CanonicalDoc>() {
                    @Override
                    public int compare(CanonicalDoc a, CanonicalDoc b) {
                        return a.relativePath.compareTo(b.relativePath);
                    }
                });
                return docs;
            }
        });
    }

    static CanonicalDoc requireCanonicalDoc(HarnessIncrementalStore store,
                                            final String entityType,
                                            final String entityId) {
        CanonicalDoc found = store.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<CanonicalDoc>() {
            @Override
            public CanonicalDoc execute(HarnessIncrementalStore.ReadContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(entityType, entityId);
                if (row == null) {
                    return null;
                }
                if (HarnessEntityIndex.TYPE_DECISION.equals(entityType)) {
                    return toDecisionDoc(row.decode(DecisionRecord.class));
                }
                if (HarnessEntityIndex.TYPE_RULE.equals(entityType)) {
                    return toRuleDoc(row.decode(HarnessRule.class));
                }
                if (HarnessEntityIndex.TYPE_FACT.equals(entityType)) {
                    return toFactDoc(row.decode(FactRecord.class));
                }
                if (HarnessEntityIndex.TYPE_WORK.equals(entityType)) {
                    return toWorkDoc(row.decode(WorkRecord.class));
                }
                if (HarnessEntityIndex.TYPE_TASK.equals(entityType)) {
                    return toTaskDoc(row.decode(TaskRecord.class));
                }
                return null;
            }
        });
        if (found == null) {
            throw new IllegalArgumentException("Canonical entity not found: " + entityType + "/" + entityId);
        }
        return found;
    }

    static CanonicalDoc applyProseToCenter(HarnessIncrementalStore store,
                                           final CanonicalDoc doc,
                                           final String newBody,
                                           final HarnessActor actor) {
        return store.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<CanonicalDoc>() {
            @Override
            public CanonicalDoc execute(HarnessIncrementalStore.WriteContext ctx) {
                long now = HarnessSupport.now();
                String tenant = ctx.getTenantId();
                String harnessId = ctx.getHarnessId();
                if (HarnessEntityIndex.TYPE_DECISION.equals(doc.entityType)) {
                    DecisionRecord rec = ctx.getEntity(HarnessEntityIndex.TYPE_DECISION, doc.entityId)
                            .decode(DecisionRecord.class);
                    DecisionRecord next = rec.toBuilder()
                            .rationale(newBody)
                            .amendedBy(HarnessSupport.copyActor(actor))
                            .amendedAtEpochMs(now)
                            .version(rec.getVersion() + 1L)
                            .build();
                    ctx.updateEntityOptimistic(HarnessEntityIndex.fromDecision(tenant, harnessId, next), rec.getVersion());
                    appendSyncEvent(ctx, doc, next.getVersion(), actor, next);
                    return toDecisionDoc(next);
                }
                if (HarnessEntityIndex.TYPE_RULE.equals(doc.entityType)) {
                    HarnessRule rec = ctx.getEntity(HarnessEntityIndex.TYPE_RULE, doc.entityId)
                            .decode(HarnessRule.class);
                    HarnessRule next = rec.toBuilder().payload(newBody).build();
                    ctx.upsertEntity(HarnessEntityIndex.fromRule(tenant, harnessId, next));
                    appendSyncEvent(ctx, doc, 1L, actor, next);
                    return toRuleDoc(next);
                }
                if (HarnessEntityIndex.TYPE_FACT.equals(doc.entityType)) {
                    FactRecord rec = ctx.getEntity(HarnessEntityIndex.TYPE_FACT, doc.entityId)
                            .decode(FactRecord.class);
                    FactRecord next = rec.toBuilder()
                            .statement(newBody)
                            .version(rec.getVersion() + 1L)
                            .build();
                    ctx.updateEntityOptimistic(HarnessEntityIndex.fromFact(tenant, harnessId, next), rec.getVersion());
                    appendSyncEvent(ctx, doc, next.getVersion(), actor, next);
                    return toFactDoc(next);
                }
                if (HarnessEntityIndex.TYPE_WORK.equals(doc.entityType)) {
                    WorkRecord rec = ctx.getEntity(HarnessEntityIndex.TYPE_WORK, doc.entityId)
                            .decode(WorkRecord.class);
                    WorkRecord next = rec.toBuilder()
                            .goal(newBody)
                            .updatedAtEpochMs(now)
                            .version(rec.getVersion() + 1L)
                            .build();
                    ctx.updateEntityOptimistic(HarnessEntityIndex.fromWork(tenant, harnessId, next), rec.getVersion());
                    appendSyncEvent(ctx, doc, next.getVersion(), actor, next);
                    return toWorkDoc(next);
                }
                if (HarnessEntityIndex.TYPE_TASK.equals(doc.entityType)) {
                    TaskRecord rec = ctx.getEntity(HarnessEntityIndex.TYPE_TASK, doc.entityId)
                            .decode(TaskRecord.class);
                    TaskRecord next = rec.toBuilder()
                            .plan(newBody)
                            .updatedAtEpochMs(now)
                            .version(rec.getVersion() + 1L)
                            .build();
                    ctx.updateEntityOptimistic(HarnessEntityIndex.fromTask(tenant, harnessId, next), rec.getVersion());
                    appendSyncEvent(ctx, doc, next.getVersion(), actor, next);
                    return toTaskDoc(next);
                }
                throw new IllegalArgumentException("Unsupported derived doc entity type: " + doc.entityType);
            }
        });
    }

    private static void appendSyncEvent(HarnessIncrementalStore.WriteContext ctx,
                                        CanonicalDoc doc,
                                        long entityVersion,
                                        HarnessActor actor,
                                        Object snapshot) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("docId", doc.docId);
        payload.put("entityType", doc.entityType);
        payload.put("entityId", doc.entityId);
        payload.put("relativePath", doc.relativePath);
        ctx.appendEvent(
                "doc.sync.applied",
                doc.entityType,
                doc.entityId,
                entityVersion,
                HarnessSupport.actorKey(actor, HarnessActor.system("doc-sync")),
                payload,
                HarnessJson.toJson(snapshot),
                null);
    }

    static CanonicalDoc toDecisionDoc(DecisionRecord r) {
        String rel = "decisions/" + PublicLedgerSanitizer.prefixedFileStem("dec_", r.getDecisionId()) + ".md";
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("doc_id", "doc_" + HarnessEntityIndex.TYPE_DECISION + "_" + r.getDecisionId());
        fm.put("entity_type", HarnessEntityIndex.TYPE_DECISION);
        fm.put("entity_id", r.getDecisionId());
        fm.put("scope_key", safe(r.getScopeKey()));
        fm.put("question", safe(r.getQuestion()));
        fm.put("chosen_option", safe(r.getChosenOption()));
        fm.put("status", r.getStatus() == null ? "" : r.getStatus().name());
        fm.put("version", String.valueOf(r.getVersion()));
        fm.put("managed_region", "frontmatter");
        return new CanonicalDoc(fm.get("doc_id"), HarnessEntityIndex.TYPE_DECISION, r.getDecisionId(),
                r.getScopeKey(), rel, r.getVersion(), fm, safe(r.getRationale()));
    }

    static CanonicalDoc toRuleDoc(HarnessRule r) {
        String rel = "rules/" + PublicLedgerSanitizer.prefixedFileStem("rule_", r.getRuleId()) + ".md";
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("doc_id", "doc_" + HarnessEntityIndex.TYPE_RULE + "_" + r.getRuleId());
        fm.put("entity_type", HarnessEntityIndex.TYPE_RULE);
        fm.put("entity_id", r.getRuleId());
        fm.put("scope_key", safe(r.getScopeKey()));
        fm.put("decision_id", safe(r.getDecisionId()));
        fm.put("kind", r.getKind() == null ? "" : r.getKind().name());
        fm.put("enabled", String.valueOf(r.isEnabled()));
        fm.put("managed_region", "frontmatter");
        return new CanonicalDoc(fm.get("doc_id"), HarnessEntityIndex.TYPE_RULE, r.getRuleId(),
                r.getScopeKey(), rel, 1L, fm, safe(r.getPayload()));
    }

    static CanonicalDoc toFactDoc(FactRecord r) {
        String rel = "facts/" + PublicLedgerSanitizer.prefixedFileStem("fact_", r.getFactId()) + ".md";
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("doc_id", "doc_" + HarnessEntityIndex.TYPE_FACT + "_" + r.getFactId());
        fm.put("entity_type", HarnessEntityIndex.TYPE_FACT);
        fm.put("entity_id", r.getFactId());
        fm.put("scope_key", safe(r.getScopeKey()));
        fm.put("source", safe(r.getSource()));
        fm.put("valid", String.valueOf(r.isValid()));
        fm.put("version", String.valueOf(r.getVersion()));
        fm.put("managed_region", "frontmatter");
        return new CanonicalDoc(fm.get("doc_id"), HarnessEntityIndex.TYPE_FACT, r.getFactId(),
                r.getScopeKey(), rel, r.getVersion(), fm, safe(r.getStatement()));
    }

    static CanonicalDoc toWorkDoc(WorkRecord r) {
        String rel = "works/" + PublicLedgerSanitizer.prefixedFileStem("work_", r.getWorkId()) + "/summary.md";
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("doc_id", "doc_" + HarnessEntityIndex.TYPE_WORK + "_" + r.getWorkId());
        fm.put("entity_type", HarnessEntityIndex.TYPE_WORK);
        fm.put("entity_id", r.getWorkId());
        fm.put("scope_key", safe(r.getScopeKey()));
        fm.put("title", safe(r.getTitle()));
        fm.put("status", r.getStatus() == null ? "" : r.getStatus().name());
        fm.put("version", String.valueOf(r.getVersion()));
        fm.put("managed_region", "frontmatter");
        return new CanonicalDoc(fm.get("doc_id"), HarnessEntityIndex.TYPE_WORK, r.getWorkId(),
                r.getScopeKey(), rel, r.getVersion(), fm, safe(r.getGoal()));
    }

    static CanonicalDoc toTaskDoc(TaskRecord r) {
        String rel = "tasks/" + PublicLedgerSanitizer.prefixedFileStem("task_", r.getTaskId()) + ".md";
        Map<String, String> fm = new LinkedHashMap<String, String>();
        fm.put("doc_id", "doc_" + HarnessEntityIndex.TYPE_TASK + "_" + r.getTaskId());
        fm.put("entity_type", HarnessEntityIndex.TYPE_TASK);
        fm.put("entity_id", r.getTaskId());
        fm.put("scope_key", safe(r.getScopeKey()));
        fm.put("work_id", safe(r.getWorkId()));
        fm.put("title", safe(r.getTitle()));
        fm.put("status", r.getStatus() == null ? "" : r.getStatus().name());
        fm.put("version", String.valueOf(r.getVersion()));
        fm.put("managed_region", "frontmatter");
        String prose = HarnessSupport.trimToNull(r.getPlan()) != null ? r.getPlan() : safe(r.getGoal());
        return new CanonicalDoc(fm.get("doc_id"), HarnessEntityIndex.TYPE_TASK, r.getTaskId(),
                r.getScopeKey(), rel, r.getVersion(), fm, prose);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
