package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.ActiveKnowledgeContext;
import io.github.lnyocly.ai4j.harness.DecisionRecord;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.FactRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessRule;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Watermarked dossier synthesis service providing bounded source paging and
 * optimistic {@code expectedWatermark -> newWatermark} compare-and-swap slot updates.
 */
public class DossierSynthesisService {

    public static final int DEFAULT_PAGE_LIMIT = 50;
    public static final int MAX_PAGE_LIMIT = 200;

    private final HarnessIncrementalStore incrementalStore;

    public DossierSynthesisService(HarnessCommandGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("gateway must not be null");
        }
        this.incrementalStore = gateway.incrementalStore();
    }

    public DossierSynthesisService(HarnessIncrementalStore incrementalStore) {
        if (incrementalStore == null) {
            throw new IllegalArgumentException("incrementalStore must not be null");
        }
        this.incrementalStore = incrementalStore;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DossierSourceItem {
        private String entityType;
        private String entityId;
        private String scopeKey;
        private String taskId;
        private String titleOrSummary;
        private long updatedAtEpochMs;
        private long version;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DossierSourcePage {
        private String scopeKey;
        private long sinceWatermark;
        private long nextWatermark;
        private int totalMatching;
        private boolean hasMore;

        @Builder.Default
        private List<DossierSourceItem> items = new ArrayList<DossierSourceItem>();
    }

    /**
     * Pages active canonical ledger sources ordered deterministically by
     * {@code updatedAtEpochMs} then {@code entityType:entityId}: decisions, facts and rules
     * follow active knowledge semantics, while tasks and evidence remain unchanged.
     */
    public DossierSourcePage pageSources(final String scopeKey,
                                         final long afterWatermark,
                                         final int limit) {
        return pageSources(scopeKey, afterWatermark, limit, false);
    }

    /**
     * Pages canonical ledger sources; {@code includeHistorical=true} explicitly opts into
     * the audit view retaining superseded, falsified, rejected, invalidated and revoked records.
     */
    public DossierSourcePage pageSources(final String scopeKey,
                                         final long afterWatermark,
                                         final int limit,
                                         final boolean includeHistorical) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        final int effectiveLimit = limit <= 0 ? DEFAULT_PAGE_LIMIT : Math.min(limit, MAX_PAGE_LIMIT);
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<DossierSourcePage>() {
            @Override
            public DossierSourcePage execute(HarnessIncrementalStore.ReadContext ctx) {
                List<DossierSourceItem> all = new ArrayList<DossierSourceItem>();
                collectTasks(ctx, normalizedScope, afterWatermark, all);
                collectDecisions(ctx, normalizedScope, afterWatermark, includeHistorical, all);
                collectFacts(ctx, normalizedScope, afterWatermark, includeHistorical, all);
                collectRules(ctx, normalizedScope, afterWatermark, includeHistorical, all);
                collectEvidence(ctx, normalizedScope, afterWatermark, all);

                Collections.sort(all, new Comparator<DossierSourceItem>() {
                    @Override
                    public int compare(DossierSourceItem a, DossierSourceItem b) {
                        int cmp = Long.compare(a.getUpdatedAtEpochMs(), b.getUpdatedAtEpochMs());
                        if (cmp != 0) {
                            return cmp;
                        }
                        int typeCmp = safe(a.getEntityType()).compareTo(safe(b.getEntityType()));
                        return typeCmp != 0 ? typeCmp : safe(a.getEntityId()).compareTo(safe(b.getEntityId()));
                    }
                });

                boolean hasMore = all.size() > effectiveLimit;
                List<DossierSourceItem> page = hasMore
                        ? new ArrayList<DossierSourceItem>(all.subList(0, effectiveLimit))
                        : new ArrayList<DossierSourceItem>(all);
                long nextWatermark = afterWatermark;
                for (DossierSourceItem item : page) {
                    if (item.getUpdatedAtEpochMs() > nextWatermark) {
                        nextWatermark = item.getUpdatedAtEpochMs();
                    }
                }
                return DossierSourcePage.builder()
                        .scopeKey(normalizedScope)
                        .sinceWatermark(afterWatermark)
                        .nextWatermark(nextWatermark)
                        .totalMatching(all.size())
                        .hasMore(hasMore)
                        .items(page)
                        .build();
            }
        });
    }

    /**
     * Creates or updates a dossier slot using optimistic {@code expectedWatermark -> newWatermark}
     * fencing. Throws {@link HarnessConflictException} with code {@code WATERMARK_CONFLICT} when
     * the persisted slot watermark does not match {@code expectedWatermark}.
     */
    public DossierSlotRecord upsertSlot(final String slotId,
                                        final String scopeKey,
                                        final String workId,
                                        final String taskId,
                                        final String slotKey,
                                        final String title,
                                        final long expectedWatermark,
                                        final long newWatermark,
                                        final String contentMarkdown,
                                        final List<String> sourceRefs,
                                        final HarnessActor actor) {
        final String effectiveSlotId = HarnessSupport.valueOrGenerated(slotId, "slot_");
        final String effectiveSlotKey = HarnessSupport.requireText(slotKey, "slotKey");
        if (newWatermark < expectedWatermark) {
            throw new IllegalArgumentException("newWatermark (" + newWatermark
                    + ") must be >= expectedWatermark (" + expectedWatermark + ")");
        }
        final HarnessActor effectiveActor = requireActor(actor);
        final String body = contentMarkdown == null ? "" : contentMarkdown;
        final String bodyDigest = HarnessDigests.sha256Hex(body);

        return incrementalStore.inWriteTransaction(new HarnessIncrementalStore.WriteTransactionAction<DossierSlotRecord>() {
            @Override
            public DossierSlotRecord execute(HarnessIncrementalStore.WriteContext ctx) {
                HarnessEntityRecord existingRow = ctx.getEntity(HarnessEntityIndex.TYPE_DOSSIER_SLOT, effectiveSlotId);
                long now = HarnessSupport.now();
                if (existingRow == null) {
                    if (expectedWatermark > 0L) {
                        throw new HarnessConflictException("WATERMARK_CONFLICT",
                                "Dossier slot " + effectiveSlotId + " does not exist; expected watermark 0 but got "
                                        + expectedWatermark);
                    }
                    DossierSlotRecord created = DossierSlotRecord.builder()
                            .slotId(effectiveSlotId)
                            .scopeKey(HarnessSupport.normalizeScope(scopeKey))
                            .workId(HarnessSupport.trimToNull(workId))
                            .taskId(HarnessSupport.trimToNull(taskId))
                            .slotKey(effectiveSlotKey)
                            .title(HarnessSupport.trimToNull(title) != null ? title.trim() : effectiveSlotKey)
                            .watermark(newWatermark)
                            .contentMarkdown(body)
                            .contentSha256(bodyDigest)
                            .updatedBy(HarnessSupport.copyActor(effectiveActor))
                            .createdAtEpochMs(now)
                            .updatedAtEpochMs(now)
                            .version(1L)
                            .sourceRefs(sourceRefs == null ? new ArrayList<String>() : new ArrayList<String>(sourceRefs))
                            .metadata(new LinkedHashMap<String, Object>())
                            .build();
                    ctx.insertEntity(toEntity(ctx, created));
                    appendEvent(ctx, created, expectedWatermark, effectiveActor);
                    return created.copy();
                }

                DossierSlotRecord current = fromEntity(existingRow);
                if (current.getWatermark() != expectedWatermark) {
                    throw new HarnessConflictException("WATERMARK_CONFLICT",
                            "Dossier slot " + effectiveSlotId + " watermark mismatch: expected "
                                    + expectedWatermark + ", actual " + current.getWatermark());
                }
                DossierSlotRecord updated = current.toBuilder()
                        .scopeKey(scopeKey != null ? HarnessSupport.normalizeScope(scopeKey) : current.getScopeKey())
                        .workId(workId != null ? HarnessSupport.trimToNull(workId) : current.getWorkId())
                        .taskId(taskId != null ? HarnessSupport.trimToNull(taskId) : current.getTaskId())
                        .slotKey(effectiveSlotKey)
                        .title(HarnessSupport.trimToNull(title) != null ? title.trim() : current.getTitle())
                        .watermark(newWatermark)
                        .contentMarkdown(body)
                        .contentSha256(bodyDigest)
                        .updatedBy(HarnessSupport.copyActor(effectiveActor))
                        .updatedAtEpochMs(now)
                        .version(current.getVersion() + 1L)
                        .sourceRefs(sourceRefs == null ? current.getSourceRefs() : new ArrayList<String>(sourceRefs))
                        .build();
                ctx.updateEntityOptimistic(toEntity(ctx, updated), current.getVersion());
                appendEvent(ctx, updated, expectedWatermark, effectiveActor);
                return updated.copy();
            }
        });
    }

    public DossierSlotRecord getSlot(final String slotId) {
        final String id = HarnessSupport.trimToNull(slotId);
        if (id == null) {
            return null;
        }
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<DossierSlotRecord>() {
            @Override
            public DossierSlotRecord execute(HarnessIncrementalStore.ReadContext ctx) {
                HarnessEntityRecord row = ctx.getEntity(HarnessEntityIndex.TYPE_DOSSIER_SLOT, id);
                return row == null ? null : fromEntity(row);
            }
        });
    }

    public List<DossierSlotRecord> listSlots(final String scopeKey) {
        final String normalizedScope = HarnessSupport.trimToNull(scopeKey);
        return incrementalStore.inReadTransaction(new HarnessIncrementalStore.ReadTransactionAction<List<DossierSlotRecord>>() {
            @Override
            public List<DossierSlotRecord> execute(HarnessIncrementalStore.ReadContext ctx) {
                List<HarnessEntityRecord> rows = ctx.listEntitiesByType(
                        HarnessEntityIndex.TYPE_DOSSIER_SLOT, normalizedScope, null);
                List<DossierSlotRecord> result = new ArrayList<DossierSlotRecord>(rows.size());
                for (HarnessEntityRecord row : rows) {
                    DossierSlotRecord slot = fromEntity(row);
                    if (slot != null) {
                        result.add(slot);
                    }
                }
                Collections.sort(result, new Comparator<DossierSlotRecord>() {
                    @Override
                    public int compare(DossierSlotRecord a, DossierSlotRecord b) {
                        return safe(a.getSlotKey()).compareTo(safe(b.getSlotKey()));
                    }
                });
                return result;
            }
        });
    }

    private void collectTasks(HarnessIncrementalStore.ReadContext ctx, String scopeKey,
                              long afterWatermark, List<DossierSourceItem> out) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_TASK, scopeKey, null)) {
            TaskRecord r = row.decode(TaskRecord.class);
            if (r != null && r.getUpdatedAtEpochMs() > afterWatermark) {
                out.add(DossierSourceItem.builder()
                        .entityType(HarnessEntityIndex.TYPE_TASK)
                        .entityId(r.getTaskId())
                        .scopeKey(r.getScopeKey())
                        .taskId(r.getTaskId())
                        .titleOrSummary(r.getTitle())
                        .updatedAtEpochMs(r.getUpdatedAtEpochMs())
                        .version(r.getVersion())
                        .build());
            }
        }
    }

    private void collectDecisions(HarnessIncrementalStore.ReadContext ctx, String scopeKey,
                                  long afterWatermark, boolean includeHistorical,
                                  List<DossierSourceItem> out) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISION, scopeKey, null)) {
            DecisionRecord r = row.decode(DecisionRecord.class);
            if (r == null || (!includeHistorical && !ActiveKnowledgeContext.isActiveDecision(r))) {
                continue;
            }
            long ts = Math.max(r.getCreatedAtEpochMs(), Math.max(r.getResolvedAtEpochMs(), r.getAmendedAtEpochMs()));
            if (ts > afterWatermark) {
                out.add(DossierSourceItem.builder()
                        .entityType(HarnessEntityIndex.TYPE_DECISION)
                        .entityId(r.getDecisionId())
                        .scopeKey(r.getScopeKey())
                        .taskId(r.getTaskId())
                        .titleOrSummary(r.getQuestion())
                        .updatedAtEpochMs(ts)
                        .version(r.getVersion())
                        .build());
            }
        }
    }

    private void collectFacts(HarnessIncrementalStore.ReadContext ctx, String scopeKey,
                              long afterWatermark, boolean includeHistorical,
                              List<DossierSourceItem> out) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_FACT, scopeKey, null)) {
            FactRecord r = row.decode(FactRecord.class);
            if (r == null || (!includeHistorical && !ActiveKnowledgeContext.isActiveFact(r))) {
                continue;
            }
            long ts = Math.max(r.getCreatedAtEpochMs(), r.getInvalidatedAtEpochMs());
            if (ts > afterWatermark) {
                out.add(DossierSourceItem.builder()
                        .entityType(HarnessEntityIndex.TYPE_FACT)
                        .entityId(r.getFactId())
                        .scopeKey(r.getScopeKey())
                        .taskId(r.getTaskId())
                        .titleOrSummary(r.getStatement())
                        .updatedAtEpochMs(ts)
                        .version(r.getVersion())
                        .build());
            }
        }
    }

    private void collectRules(HarnessIncrementalStore.ReadContext ctx, String scopeKey,
                              long afterWatermark, boolean includeHistorical,
                              List<DossierSourceItem> out) {
        List<HarnessRule> rules = new ArrayList<HarnessRule>();
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_RULE, scopeKey, null)) {
            HarnessRule r = row == null ? null : row.decode(HarnessRule.class);
            if (r != null) {
                rules.add(r);
            }
        }
        if (!includeHistorical) {
            List<DecisionRecord> decisions = new ArrayList<DecisionRecord>();
            for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_DECISION, scopeKey, null)) {
                DecisionRecord d = row == null ? null : row.decode(DecisionRecord.class);
                if (d != null) {
                    decisions.add(d);
                }
            }
            rules = ActiveKnowledgeContext.activeRules(rules, decisions);
        }
        for (HarnessRule r : rules) {
            long ts = Math.max(r.getPromotedAtEpochMs(), r.getRevokedAtEpochMs());
            if (ts > afterWatermark) {
                out.add(DossierSourceItem.builder()
                        .entityType(HarnessEntityIndex.TYPE_RULE)
                        .entityId(r.getRuleId())
                        .scopeKey(r.getScopeKey())
                        .titleOrSummary(r.getPayload())
                        .updatedAtEpochMs(ts)
                        .version(1L)
                        .build());
            }
        }
    }

    private void collectEvidence(HarnessIncrementalStore.ReadContext ctx, String scopeKey,
                                 long afterWatermark, List<DossierSourceItem> out) {
        for (HarnessEntityRecord row : ctx.listEntitiesByType(HarnessEntityIndex.TYPE_EVIDENCE, scopeKey, null)) {
            EvidenceRecord r = row.decode(EvidenceRecord.class);
            if (r != null && r.getCreatedAtEpochMs() > afterWatermark) {
                out.add(DossierSourceItem.builder()
                        .entityType(HarnessEntityIndex.TYPE_EVIDENCE)
                        .entityId(r.getEvidenceId())
                        .scopeKey(r.getScopeKey())
                        .taskId(r.getTaskId())
                        .titleOrSummary(r.getSummary())
                        .updatedAtEpochMs(r.getCreatedAtEpochMs())
                        .version(1L)
                        .build());
            }
        }
    }

    private HarnessEntityRecord toEntity(HarnessIncrementalStore.ReadContext ctx, DossierSlotRecord slot) {
        return HarnessEntityIndex.fromExtension(
                ctx.getTenantId(),
                ctx.getHarnessId(),
                HarnessEntityIndex.TYPE_DOSSIER_SLOT,
                slot.getSlotId(),
                slot.getVersion(),
                slot.getScopeKey(),
                slot.getTaskId(),
                null,
                slot.getWorkId() != null ? slot.getWorkId() : slot.getSlotKey(),
                "ACTIVE",
                slot.getUpdatedAtEpochMs(),
                slot);
    }

    private DossierSlotRecord fromEntity(HarnessEntityRecord row) {
        return row == null || row.getPayloadJson() == null
                ? null
                : HarnessJson.fromJson(row.getPayloadJson(), DossierSlotRecord.class);
    }

    private void appendEvent(HarnessIncrementalStore.WriteContext ctx,
                             DossierSlotRecord slot,
                             long expectedWatermark,
                             HarnessActor actor) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("slotId", slot.getSlotId());
        payload.put("slotKey", slot.getSlotKey());
        payload.put("expectedWatermark", Long.valueOf(expectedWatermark));
        payload.put("watermark", Long.valueOf(slot.getWatermark()));
        payload.put("contentSha256", slot.getContentSha256());
        ctx.appendEvent(
                "dossier.slot.updated",
                HarnessEntityIndex.TYPE_DOSSIER_SLOT,
                slot.getSlotId(),
                slot.getVersion(),
                HarnessSupport.actorKey(actor, HarnessActor.system("dossier-synthesis")),
                payload,
                HarnessJson.toJson(slot),
                null);
    }

    private HarnessActor requireActor(HarnessActor actor) {
        if (actor == null || HarnessSupport.trimToNull(actor.getId()) == null) {
            throw new IllegalArgumentException("actor with non-blank id is required");
        }
        return actor;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
