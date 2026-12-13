package io.github.lnyocly.ai4j.harness.fleet;

import io.github.lnyocly.ai4j.harness.CheckpointRecord;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.HarnessProvenance;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.LeaseRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lease-epoch fencing, historical stale-write archival, and composite-key
 * {@code (executionId, leaseEpoch, sourceEventId)} offline event deduplication
 * for multi-node fleet sync and execution outcome reporting.
 */
public final class LeaseEpochFencingSupport {

    public static final int HTTP_STATUS_CONFLICT = 409;
    public static final String KIND_PROGRESS = "PROGRESS";
    public static final String KIND_EVIDENCE = "EVIDENCE";
    public static final String KIND_OUTCOME = "OUTCOME";
    public static final String SYNC_STATE_SYNCED = "SYNCED";
    public static final String SYNC_STATE_ACCEPTED_SYNCING = "ACCEPTED_SYNCING";
    public static final String SYNC_STATE_FENCED = "FENCED";
    public static final String SYNC_STATE_CONFLICT = "CONFLICT";

    private static final String ARCHIVE_MARKER = "archivedFencedWrite";
    private static final String KEY_PREFIX = "edge-evt:";
    private static final String FENCED_KEY_PREFIX = "edge-fenced:";

    private LeaseEpochFencingSupport() {
    }

    /** Builds the strict composite deduplication key {@code (executionId, leaseEpoch, sourceEventId)}. */
    public static String compositeEventKey(String executionId, long leaseEpoch, String sourceEventId) {
        String exec = HarnessSupport.requireText(executionId, "executionId");
        String src = HarnessSupport.requireText(sourceEventId, "sourceEventId");
        if (leaseEpoch < 0L) {
            throw new HarnessValidationException("leaseEpoch must be >= 0");
        }
        return KEY_PREFIX + exec + ":" + leaseEpoch + ":" + src;
    }

    /** Reconstructs a structured {@link LeaseEpochFencedException} from an HTTP 409 JSON payload. */
    public static LeaseEpochFencedException parseFencedException(Map<String, Object> parsed, String fallbackMessage) {
        Map<String, Object> body = parsed == null ? Collections.<String, Object>emptyMap() : parsed;
        String msg = asString(body.get("message"));
        if (msg == null || msg.trim().isEmpty()) {
            msg = (fallbackMessage == null || fallbackMessage.trim().isEmpty()) ? FleetCenterService.ERROR_EPOCH_FENCED : fallbackMessage.trim();
        }
        String ownerNode = asString(body.get("currentOwnerNodeId")) != null ? asString(body.get("currentOwnerNodeId")) : asString(body.get("takenOverByNodeId"));
        String ownerWorker = asString(body.get("currentOwnerWorkerId")) != null ? asString(body.get("currentOwnerWorkerId")) : asString(body.get("takenOverByWorkerId"));
        Object rawPreserved = body.get("localWorkPreserved");
        boolean preserved = rawPreserved == null || Boolean.TRUE.equals(rawPreserved) || "true".equalsIgnoreCase(String.valueOf(rawPreserved));
        FencedWriteRecord record = FencedWriteRecord.builder()
                .archiveId(asString(body.get("archiveId"))).executionId(asString(body.get("executionId"))).taskId(asString(body.get("taskId")))
                .nodeId(asString(body.get("nodeId"))).workerId(asString(body.get("workerId"))).kind(asString(body.get("kind")))
                .staleLeaseEpoch(asLong(body.get("staleLeaseEpoch"))).currentLeaseEpoch(asLong(body.get("currentLeaseEpoch")))
                .currentOwnerNodeId(ownerNode).currentOwnerWorkerId(ownerWorker).sourceEventId(asString(body.get("sourceEventId")))
                .summary(asString(body.get("summary"))).archivedAtEpochMs(asLong(body.get("archivedAtEpochMs")))
                .errorCode(FleetCenterService.ERROR_EPOCH_FENCED).httpStatus(HTTP_STATUS_CONFLICT).localWorkPreserved(preserved).build();
        return new LeaseEpochFencedException(record, msg);
    }

    /** Computes honest sync projection state given durable event seq and client projected seq. */
    public static String evaluateSyncState(long durableEventSeq, long clientProjectedSeq) {
        return (clientProjectedSeq >= 0L && durableEventSeq > clientProjectedSeq)
                ? SYNC_STATE_ACCEPTED_SYNCING : SYNC_STATE_SYNCED;
    }

    /**
     * Persists an outcome with composite idempotency and lease-epoch fencing.
     * Stale epochs are rejected with HTTP 409 {@link LeaseEpochFencedException} and archived
     * into historical fenced records without overwriting active execution or newer conclusions.
     */
    public static ExecutionRecord persistOutcomeFenced(HarnessCommandGateway gateway,
                                                       String nodeId,
                                                       ExecutionOutcomeRequest request) {
        if (request == null || request.getOutcome() == null) {
            throw new HarnessValidationException("execution outcome request is required");
        }
        HarnessExecutionOutcome outcome = request.getOutcome();
        final String executionId = HarnessSupport.requireText(outcome.getExecutionId(), "executionId");
        final long presentedEpoch = request.getLeaseEpoch() > 0L ? request.getLeaseEpoch() : outcome.getFencingToken();
        final String sourceEventId = resolveOutcomeSourceEventId(request, outcome);
        final String dedupKey = HarnessSupport.trimToNull(request.getIdempotencyKey()) != null
                ? request.getIdempotencyKey().trim()
                : compositeEventKey(executionId, Math.max(0L, presentedEpoch), sourceEventId);

        final ExecutionRecord[] dedupExisting = new ExecutionRecord[1];
        EpochAssessment assessment = gateway.incrementalStore().inReadTransaction(ctx -> {
            if (ctx.getIdempotencyTarget(dedupKey) != null) {
                ExecutionRecord existing = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_EXECUTION, executionId, ExecutionRecord.class);
                if (existing != null) {
                    dedupExisting[0] = existing.copy();
                    return null;
                }
            }
            return assessLeaseEpoch(ctx, executionId, outcome.getLeaseId(), presentedEpoch);
        });
        if (dedupExisting[0] != null) {
            return dedupExisting[0];
        }
        if (assessment != null && assessment.fenced) {
            FencedWriteRecord archived = archiveOutcomeWrite(gateway, assessment, nodeId, presentedEpoch, sourceEventId, outcome);
            String ownerSuffix = archived.getCurrentOwnerNodeId() != null ? " (owner: " + archived.getCurrentOwnerNodeId() + ")" : "";
            throw new LeaseEpochFencedException(archived,
                    "stale leaseEpoch " + presentedEpoch + " fenced by current epoch " + archived.getCurrentLeaseEpoch() + ownerSuffix);
        }

        final ExecutionRecord persisted;
        try {
            persisted = gateway.persistExecutionOutcome(outcome);
        } catch (HarnessConflictException ex) {
            EpochAssessment retry = gateway.incrementalStore().inReadTransaction(
                    ctx -> assessLeaseEpoch(ctx, executionId, outcome.getLeaseId(), presentedEpoch));
            if (retry.fenced || isFencingErrorCode(ex.getErrorCode()) || isFencingMessage(ex.getMessage())) {
                throw new LeaseEpochFencedException(
                        archiveOutcomeWrite(gateway, retry, nodeId, presentedEpoch, sourceEventId, outcome), ex.getMessage());
            }
            throw ex;
        }

        gateway.incrementalStore().inWriteTransaction(ctx -> {
            ctx.putIdempotency(dedupKey, executionId + ":" + persisted.getVersion());
            return null;
        });
        return persisted;
    }

    /**
     * Ingests offline progress/evidence events with strict {@code (executionId, leaseEpoch, sourceEventId)}
     * deduplication and stale-epoch fencing.
     */
    public static EdgeCatchupResult ingestOfflineEvents(final HarnessCommandGateway gateway,
                                                        final String nodeId,
                                                        final List<EdgeProgressEvent> events,
                                                        final long clientProjectedSeq) {
        if (events == null || events.isEmpty()) {
            long head = latestSeq(gateway);
            return EdgeCatchupResult.builder().syncState(evaluateSyncState(head, clientProjectedSeq))
                    .durableEventSeq(head).projectedEventSeq(clientProjectedSeq >= 0L ? clientProjectedSeq : head).build();
        }
        final List<String> acceptedKeys = new ArrayList<String>();
        final List<String> deduplicatedKeys = new ArrayList<String>();
        final List<FencedWriteRecord> fencedRecords = new ArrayList<FencedWriteRecord>();
        final HarnessActor actor = HarnessActor.worker("fleet-node:" + nodeId);

        for (EdgeProgressEvent evt : events) {
            if (evt == null) {
                continue;
            }
            final String execId = HarnessSupport.requireText(evt.getExecutionId(), "executionId");
            final long leaseEpoch = evt.getLeaseEpoch();
            final String srcId = HarnessSupport.requireText(evt.getSourceEventId(), "sourceEventId");
            final String compositeKey = compositeEventKey(execId, leaseEpoch, srcId);
            final String normalizedKind = normalizeKind(evt.getKind());

            EpochAssessment assessment = gateway.incrementalStore().inReadTransaction(
                    ctx -> assessLeaseEpoch(ctx, execId, evt.getLeaseId(), leaseEpoch));
            if (assessment.fenced) {
                fencedRecords.add(archiveFencedWrite(gateway, assessment, nodeId, "fleet-worker:" + nodeId,
                        normalizedKind, leaseEpoch, srcId, evt.getSummary(), buildEventPayloadMap(evt, compositeKey)));
                continue;
            }

            Boolean appended = gateway.incrementalStore().inWriteTransaction(ctx -> {
                if (ctx.getIdempotencyTarget(compositeKey) != null) {
                    return Boolean.FALSE;
                }
                long now = evt.getOccurredAtEpochMs() > 0L ? evt.getOccurredAtEpochMs() : HarnessSupport.now();
                ExecutionRecord exec = ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, execId, ExecutionRecord.class);
                String taskId = HarnessSupport.trimToNull(evt.getTaskId()) != null
                        ? evt.getTaskId().trim() : (exec == null ? null : exec.getTaskId());
                String targetRef;
                if (KIND_EVIDENCE.equals(normalizedKind)) {
                    String evidenceId = HarnessSupport.valueOrGenerated(null, "ev_edge_");
                    String evKind = evt.getPayload() != null && evt.getPayload().get("evidenceKind") != null
                            ? String.valueOf(evt.getPayload().get("evidenceKind")) : "edge_evidence";
                    EvidenceRecord evidence = EvidenceRecord.builder()
                            .evidenceId(evidenceId).scopeKey(exec == null ? null : exec.getScopeKey())
                            .taskId(taskId).executionId(execId).kind(evKind)
                            .location(evt.getDetail()).summary(evt.getSummary()).contentRef(compositeKey)
                            .createdAtEpochMs(now)
                            .provenance(HarnessProvenance.builder().actor(actor).executionId(execId)
                                    .sourceType("edge_offline_sync").sourceId(srcId).recordedAtEpochMs(now).build())
                            .build();
                    ctx.insertEntity(HarnessEntityIndex.fromEvidence(ctx.getTenantId(), ctx.getHarnessId(), evidence));
                    targetRef = evidenceId;
                } else {
                    targetRef = HarnessSupport.valueOrGenerated(null, "prog_edge_");
                }
                ctx.putIdempotency(compositeKey, targetRef);
                Map<String, Object> payload = buildEventPayloadMap(evt, compositeKey);
                payload.put("taskId", taskId);
                payload.put("targetRef", targetRef);
                ctx.appendEvent(
                        KIND_EVIDENCE.equals(normalizedKind) ? "execution.evidence_synced" : "execution.progress_synced",
                        HarnessEntityIndex.TYPE_EXECUTION,
                        execId,
                        exec == null ? 1L : Math.max(1L, exec.getVersion()),
                        actor.getId(),
                        payload,
                        null,
                        compositeKey);
                return Boolean.TRUE;
            });
            if (Boolean.TRUE.equals(appended)) {
                acceptedKeys.add(compositeKey);
            } else {
                deduplicatedKeys.add(compositeKey);
            }
        }

        long durableSeq = latestSeq(gateway);
        String syncState = (!fencedRecords.isEmpty() && acceptedKeys.isEmpty() && deduplicatedKeys.isEmpty())
                ? SYNC_STATE_FENCED : evaluateSyncState(durableSeq, clientProjectedSeq);
        return EdgeCatchupResult.builder()
                .acceptedCount(acceptedKeys.size()).deduplicatedCount(deduplicatedKeys.size())
                .fencedCount(fencedRecords.size()).acceptedEventKeys(acceptedKeys)
                .deduplicatedEventKeys(deduplicatedKeys).fencedRecords(fencedRecords)
                .syncState(syncState).durableEventSeq(durableSeq)
                .projectedEventSeq(clientProjectedSeq >= 0L ? clientProjectedSeq : durableSeq).build();
    }

    /** Converts buffered {@link HarnessEventRecord} entries sent inside {@link EdgeSyncRequest}. */
    public static EdgeCatchupResult ingestEdgeSyncEvents(HarnessCommandGateway gateway,
                                                         String nodeId,
                                                         List<HarnessEventRecord> localEvents,
                                                         long clientProjectedSeq) {
        if (localEvents == null || localEvents.isEmpty()) {
            return ingestOfflineEvents(gateway, nodeId, Collections.<EdgeProgressEvent>emptyList(), clientProjectedSeq);
        }
        List<EdgeProgressEvent> converted = new ArrayList<EdgeProgressEvent>(localEvents.size());
        for (HarnessEventRecord rec : localEvents) {
            if (rec == null) {
                continue;
            }
            Map<String, Object> payload = rec.getPayload() == null
                    ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(rec.getPayload());
            String execId = HarnessSupport.trimToNull(rec.getEntityId());
            if (execId == null && payload.get("executionId") != null) {
                execId = HarnessSupport.trimToNull(String.valueOf(payload.get("executionId")));
            }
            if (execId == null) {
                continue;
            }
            long leaseEpoch = payload.get("leaseEpoch") instanceof Number
                    ? ((Number) payload.get("leaseEpoch")).longValue() : rec.getWriterEpoch();
            String sourceEventId = HarnessSupport.trimToNull(rec.getEventId());
            if (sourceEventId == null && payload.get("sourceEventId") != null) {
                sourceEventId = HarnessSupport.trimToNull(String.valueOf(payload.get("sourceEventId")));
            }
            if (sourceEventId == null) {
                sourceEventId = "seq-" + rec.getSeq();
            }
            String kind = payload.get("kind") != null ? String.valueOf(payload.get("kind"))
                    : (rec.getEventType() != null && rec.getEventType().toLowerCase(Locale.ROOT).contains("evidence")
                    ? KIND_EVIDENCE : KIND_PROGRESS);
            converted.add(EdgeProgressEvent.builder()
                    .executionId(execId)
                    .taskId(asString(payload.get("taskId"))).leaseId(asString(payload.get("leaseId")))
                    .leaseEpoch(Math.max(0L, leaseEpoch)).sourceEventId(sourceEventId).kind(kind)
                    .summary(payload.get("summary") == null ? rec.getEventType() : String.valueOf(payload.get("summary")))
                    .detail(asString(payload.get("detail"))).payload(payload)
                    .occurredAtEpochMs(rec.getTimestampEpochMs()).build());
        }
        return ingestOfflineEvents(gateway, nodeId, converted, clientProjectedSeq);
    }

    /** Lists archived historical fenced writes for an execution (or all executions if null). */
    public static List<FencedWriteRecord> listFencedHistory(HarnessCommandGateway gateway, String executionId) {
        List<FencedWriteRecord> out = new ArrayList<FencedWriteRecord>();
        String filter = HarnessSupport.trimToNull(executionId);
        List<HarnessEntityRecord> rows = filter != null
                ? gateway.incrementalStore().listEntitiesByExecution(HarnessEntityIndex.TYPE_CHECKPOINT, filter)
                : gateway.incrementalStore().listEntitiesByType(HarnessEntityIndex.TYPE_CHECKPOINT, null, null);
        for (HarnessEntityRecord row : rows) {
            CheckpointRecord cp = row == null ? null : row.decode(CheckpointRecord.class);
            if (cp == null || cp.getState() == null || !Boolean.TRUE.equals(cp.getState().get(ARCHIVE_MARKER))) {
                continue;
            }
            if (filter == null || filter.equals(cp.getExecutionId())) {
                out.add(fromCheckpoint(cp));
            }
        }
        Collections.sort(out, new Comparator<FencedWriteRecord>() {
            @Override
            public int compare(FencedWriteRecord a, FencedWriteRecord b) {
                return Long.compare(a.getArchivedAtEpochMs(), b.getArchivedAtEpochMs());
            }
        });
        return out;
    }

    /** Returns synced progress/evidence events recorded for an execution (ordered by seq). */
    public static List<HarnessEventRecord> listSyncedExecutionEvents(HarnessCommandGateway gateway, String executionId) {
        String filter = HarnessSupport.requireText(executionId, "executionId");
        List<HarnessEventRecord> out = new ArrayList<HarnessEventRecord>();
        long cursor = 0L;
        while (true) {
            List<HarnessEventRecord> batch = gateway.eventsSince(cursor, 500);
            if (batch == null || batch.isEmpty()) {
                break;
            }
            for (HarnessEventRecord evt : batch) {
                if (evt != null && filter.equals(evt.getEntityId())
                        && ("execution.progress_synced".equals(evt.getEventType())
                        || "execution.evidence_synced".equals(evt.getEventType()))) {
                    out.add(evt.copy());
                }
            }
            cursor = batch.get(batch.size() - 1).getSeq();
            if (batch.size() < 500) {
                break;
            }
        }
        return out;
    }

    private static FencedWriteRecord archiveOutcomeWrite(HarnessCommandGateway gateway, EpochAssessment assessment,
                                                         String nodeId, long presentedEpoch,
                                                         String sourceEventId, HarnessExecutionOutcome outcome) {
        Map<String, Object> archivedPayload = new LinkedHashMap<String, Object>();
        archivedPayload.put("status", outcome.getStatus() == null ? null : outcome.getStatus().name());
        archivedPayload.put("outputText", outcome.getOutputText());
        archivedPayload.put("error", outcome.getError());
        archivedPayload.put("checkpointSummary", outcome.getCheckpointSummary());
        if (outcome.getCheckpointState() != null && !outcome.getCheckpointState().isEmpty()) {
            archivedPayload.put("checkpointState", new LinkedHashMap<String, Object>(outcome.getCheckpointState()));
        }
        String summary = outcome.getCheckpointSummary() != null ? outcome.getCheckpointSummary() : outcome.getOutputText();
        return archiveFencedWrite(gateway, assessment, nodeId, "fleet-worker:" + nodeId,
                KIND_OUTCOME, presentedEpoch, sourceEventId, summary, archivedPayload);
    }

    private static FencedWriteRecord archiveFencedWrite(final HarnessCommandGateway gateway,
                                                        final EpochAssessment assessment,
                                                        final String nodeId, final String workerId,
                                                        final String kind, final long staleLeaseEpoch,
                                                        final String sourceEventId, final String summary,
                                                        final Map<String, Object> payload) {
        final String dedupArchiveKey = FENCED_KEY_PREFIX + assessment.executionId + ":"
                + staleLeaseEpoch + ":" + kind + ":" + sourceEventId;
        FencedWriteRecord record = gateway.incrementalStore().inWriteTransaction(ctx -> {
            String existingArchiveId = ctx.getIdempotencyTarget(dedupArchiveKey);
            if (existingArchiveId != null) {
                CheckpointRecord existing = ctx.getEntityAs(
                        HarnessEntityIndex.TYPE_CHECKPOINT, existingArchiveId, CheckpointRecord.class);
                if (existing != null) {
                    return fromCheckpoint(existing);
                }
            }
            long now = HarnessSupport.now();
            String archiveId = HarnessSupport.valueOrGenerated(null, "fenced_");
            Map<String, Object> cpState = new LinkedHashMap<String, Object>();
            cpState.put(ARCHIVE_MARKER, Boolean.TRUE);
            cpState.put("archiveId", archiveId);
            cpState.put("errorCode", FleetCenterService.ERROR_EPOCH_FENCED);
            cpState.put("httpStatus", Integer.valueOf(HTTP_STATUS_CONFLICT));
            cpState.put("kind", kind);
            cpState.put("nodeId", nodeId);
            cpState.put("workerId", workerId);
            cpState.put("staleLeaseEpoch", Long.valueOf(staleLeaseEpoch));
            cpState.put("currentLeaseEpoch", Long.valueOf(assessment.currentLeaseEpoch));
            cpState.put("currentOwnerNodeId", assessment.currentOwnerNodeId);
            cpState.put("currentOwnerWorkerId", assessment.currentOwnerWorkerId);
            cpState.put("sourceEventId", sourceEventId);
            cpState.put("localWorkPreserved", Boolean.TRUE);
            cpState.put("payload", payload == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(payload));

            CheckpointRecord archived = CheckpointRecord.builder()
                    .checkpointId(archiveId).executionId(assessment.executionId).taskId(assessment.taskId)
                    .summary(summary == null ? ("Fenced " + kind + " from epoch " + staleLeaseEpoch) : summary)
                    .createdAtEpochMs(now).state(cpState).build();
            // Archive under historical checkpoints ONLY — never overwrite execution.checkpointId or active state.
            ctx.insertEntity(HarnessEntityIndex.fromCheckpoint(ctx.getTenantId(), ctx.getHarnessId(), archived));
            ctx.putIdempotency(dedupArchiveKey, archiveId);
            return fromCheckpoint(archived);
        });
        gateway.recordEvent("fleet.fenced_write_archived", assessment.executionId,
                HarnessSupport.mapOf("archiveId", record.getArchiveId(), "errorCode", FleetCenterService.ERROR_EPOCH_FENCED,
                        "httpStatus", Integer.valueOf(HTTP_STATUS_CONFLICT), "kind", kind, "nodeId", nodeId,
                        "staleLeaseEpoch", Long.valueOf(staleLeaseEpoch),
                        "currentLeaseEpoch", Long.valueOf(record.getCurrentLeaseEpoch()),
                        "currentOwnerNodeId", record.getCurrentOwnerNodeId(),
                        "currentOwnerWorkerId", record.getCurrentOwnerWorkerId(), "sourceEventId", sourceEventId),
                HarnessActor.worker("fleet-node:" + nodeId));
        return record;
    }

    private static EpochAssessment assessLeaseEpoch(HarnessIncrementalStore.ReadContext ctx, String executionId,
                                                    String presentedLeaseId, long presentedEpoch) {
        ExecutionRecord exec = ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, executionId, ExecutionRecord.class);
        long maxEpoch = exec == null ? 0L : exec.getFencingToken();
        String ownerNode = exec == null ? null : exec.getAssignedNodeId();
        String ownerWorker = exec == null ? null : exec.getWorkerId();
        String activeLeaseId = exec == null ? null : exec.getLeaseId();
        long latestLeaseEpoch = 0L;
        String latestLeaseId = null;

        for (LeaseRecord lease : ctx.listLeasesByExecution(executionId)) {
            if (lease != null && executionId.equals(lease.getExecutionId())) {
                if (lease.getFencingToken() >= maxEpoch) {
                    maxEpoch = lease.getFencingToken();
                }
                if (lease.getFencingToken() >= latestLeaseEpoch) {
                    latestLeaseEpoch = lease.getFencingToken();
                    latestLeaseId = lease.getLeaseId();
                    if (ownerWorker == null && lease.getWorkerId() != null) {
                        ownerWorker = lease.getWorkerId();
                    }
                }
            }
        }
        boolean fencedByOrphan = false;
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(HarnessEntityIndex.TYPE_ORPHAN_EXPORT, executionId)) {
            OrphanHandoffExport export = row == null ? null : row.decode(OrphanHandoffExport.class);
            if (export != null && executionId.equals(export.getExecutionId())) {
                if (export.getTakenOverByNodeId() != null) ownerNode = export.getTakenOverByNodeId();
                if (export.getTakenOverByWorkerId() != null) ownerWorker = export.getTakenOverByWorkerId();
                if (export.getPreviousFencingToken() > 0L && presentedEpoch <= export.getPreviousFencingToken()
                        && (export.getStatus() == OrphanHandoffExport.Status.PENDING_TAKEOVER
                        || export.getStatus() == OrphanHandoffExport.Status.TAKEN_OVER)) {
                    fencedByOrphan = true;
                }
            }
        }
        boolean fenced = fencedByOrphan || (maxEpoch > 0L && presentedEpoch < maxEpoch);
        if (!fenced && exec != null) {
            if (isTerminal(exec.getStatus())) {
                String expectedLease = activeLeaseId != null ? activeLeaseId : latestLeaseId;
                fenced = maxEpoch > 0L && expectedLease != null && presentedLeaseId != null
                        && !expectedLease.equals(presentedLeaseId);
            } else if (ExecutionStatus.RUNNING.equals(exec.getStatus())
                    && activeLeaseId != null && presentedLeaseId != null && !activeLeaseId.equals(presentedLeaseId)) {
                fenced = true;
            }
        }
        return new EpochAssessment(executionId, exec == null ? null : exec.getTaskId(), maxEpoch, ownerNode, ownerWorker, fenced);
    }

    private static boolean isTerminal(ExecutionStatus status) {
        return status == ExecutionStatus.SUCCEEDED || status == ExecutionStatus.FAILED || status == ExecutionStatus.CANCELLED;
    }

    private static boolean isFencingErrorCode(String code) {
        return HarnessLeaseCoordinator.ERROR_EPOCH_FENCED.equalsIgnoreCase(code) || "LEASE_CONFLICT".equalsIgnoreCase(code);
    }

    private static boolean isFencingMessage(String msg) {
        if (msg == null) return false;
        String upper = msg.toUpperCase(Locale.ROOT);
        return upper.contains("EPOCH_FENCED") || upper.contains("FENCING TOKEN")
                || (upper.contains("LEASE") && (upper.contains("EXPIRED") || upper.contains("RECLAIMED") || upper.contains("MISMATCH")));
    }

    private static String normalizeKind(String raw) {
        if (raw == null || raw.trim().isEmpty()) return KIND_PROGRESS;
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return KIND_EVIDENCE.equals(upper) ? KIND_EVIDENCE : (KIND_OUTCOME.equals(upper) ? KIND_OUTCOME : KIND_PROGRESS);
    }

    private static String resolveOutcomeSourceEventId(ExecutionOutcomeRequest request, HarnessExecutionOutcome outcome) {
        if (HarnessSupport.trimToNull(request.getSourceEventId()) != null) return request.getSourceEventId().trim();
        if (HarnessSupport.trimToNull(outcome.getOperationId()) != null) return outcome.getOperationId().trim();
        if (outcome.getCheckpointState() != null && outcome.getCheckpointState().get("sourceEventId") != null) {
            String fromState = HarnessSupport.trimToNull(String.valueOf(outcome.getCheckpointState().get("sourceEventId")));
            if (fromState != null) return fromState;
        }
        return "outcome-" + (HarnessSupport.trimToNull(outcome.getLeaseId()) != null ? outcome.getLeaseId().trim() : "nolease");
    }

    private static Map<String, Object> buildEventPayloadMap(EdgeProgressEvent evt, String compositeKey) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        if (evt.getPayload() != null) map.putAll(evt.getPayload());
        map.put("executionId", evt.getExecutionId());
        map.put("leaseEpoch", Long.valueOf(evt.getLeaseEpoch()));
        map.put("sourceEventId", evt.getSourceEventId());
        map.put("idempotencyKey", compositeKey);
        map.put("kind", normalizeKind(evt.getKind()));
        if (evt.getSummary() != null) map.put("summary", evt.getSummary());
        if (evt.getDetail() != null) map.put("detail", evt.getDetail());
        return map;
    }

    private static long latestSeq(HarnessCommandGateway gateway) {
        return gateway.incrementalStore().inReadTransaction(HarnessIncrementalStore.ReadContext::currentHeadSeq);
    }

    @SuppressWarnings("unchecked")
    private static FencedWriteRecord fromCheckpoint(CheckpointRecord cp) {
        Map<String, Object> st = cp.getState();
        Map<String, Object> payload = st.get("payload") instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) st.get("payload"))
                : new LinkedHashMap<String, Object>();
        return FencedWriteRecord.builder()
                .archiveId(cp.getCheckpointId()).executionId(cp.getExecutionId()).taskId(cp.getTaskId())
                .nodeId(asString(st.get("nodeId"))).workerId(asString(st.get("workerId"))).kind(asString(st.get("kind")))
                .staleLeaseEpoch(asLong(st.get("staleLeaseEpoch"))).currentLeaseEpoch(asLong(st.get("currentLeaseEpoch")))
                .currentOwnerNodeId(asString(st.get("currentOwnerNodeId")))
                .currentOwnerWorkerId(asString(st.get("currentOwnerWorkerId")))
                .sourceEventId(asString(st.get("sourceEventId"))).summary(cp.getSummary()).payload(payload)
                .archivedAtEpochMs(cp.getCreatedAtEpochMs()).errorCode(FleetCenterService.ERROR_EPOCH_FENCED)
                .httpStatus(HTTP_STATUS_CONFLICT).localWorkPreserved(true).build();
    }

    private static String asString(Object val) { return val == null ? null : String.valueOf(val); }

    private static long asLong(Object val) {
        if (val instanceof Number) return ((Number) val).longValue();
        try { return val == null ? 0L : Long.parseLong(String.valueOf(val)); } catch (NumberFormatException ignored) { return 0L; }
    }

    private static final class EpochAssessment {
        final String executionId, taskId, currentOwnerNodeId, currentOwnerWorkerId;
        final long currentLeaseEpoch;
        final boolean fenced;

        EpochAssessment(String executionId, String taskId, long currentLeaseEpoch,
                        String currentOwnerNodeId, String currentOwnerWorkerId, boolean fenced) {
            this.executionId = executionId; this.taskId = taskId; this.currentLeaseEpoch = currentLeaseEpoch;
            this.currentOwnerNodeId = currentOwnerNodeId; this.currentOwnerWorkerId = currentOwnerWorkerId; this.fenced = fenced;
        }
    }

    /** Structured HTTP 409 EPOCH_FENCED exception carrying archival and takeover metadata. */
    public static final class LeaseEpochFencedException extends HarnessConflictException {
        private final FencedWriteRecord archivedRecord;

        public LeaseEpochFencedException(FencedWriteRecord archivedRecord, String message) {
            super(FleetCenterService.ERROR_EPOCH_FENCED, message);
            this.archivedRecord = archivedRecord;
        }

        public int getHttpStatus() { return HTTP_STATUS_CONFLICT; }
        public FencedWriteRecord getArchivedRecord() { return archivedRecord; }

        public Map<String, Object> toErrorPayload() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            map.put("httpStatus", Integer.valueOf(HTTP_STATUS_CONFLICT));
            map.put("errorCode", FleetCenterService.ERROR_EPOCH_FENCED);
            map.put("errorType", "conflict");
            map.put("message", getMessage());
            map.put("localWorkPreserved", Boolean.TRUE);
            if (archivedRecord != null) {
                map.put("archiveId", archivedRecord.getArchiveId());
                map.put("executionId", archivedRecord.getExecutionId());
                map.put("taskId", archivedRecord.getTaskId());
                map.put("staleLeaseEpoch", Long.valueOf(archivedRecord.getStaleLeaseEpoch()));
                map.put("currentLeaseEpoch", Long.valueOf(archivedRecord.getCurrentLeaseEpoch()));
                map.put("currentOwnerNodeId", archivedRecord.getCurrentOwnerNodeId());
                map.put("currentOwnerWorkerId", archivedRecord.getCurrentOwnerWorkerId());
            }
            return map;
        }
    }

    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class FencedWriteRecord {
        private String archiveId, executionId, taskId, nodeId, workerId, kind, currentOwnerNodeId, currentOwnerWorkerId, sourceEventId, summary;
        private long staleLeaseEpoch, currentLeaseEpoch, archivedAtEpochMs;
        @Builder.Default private Map<String, Object> payload = new LinkedHashMap<String, Object>();
        @Builder.Default private String errorCode = FleetCenterService.ERROR_EPOCH_FENCED;
        @Builder.Default private int httpStatus = HTTP_STATUS_CONFLICT;
        @Builder.Default private boolean localWorkPreserved = true;
        public FencedWriteRecord copy() { return HarnessJson.copy(this, FencedWriteRecord.class); }
    }

    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class EdgeProgressEvent {
        private String executionId, taskId, leaseId, sourceEventId, summary, detail;
        private long leaseEpoch, occurredAtEpochMs;
        @Builder.Default private String kind = KIND_PROGRESS;
        @Builder.Default private Map<String, Object> payload = new LinkedHashMap<String, Object>();
    }

    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class EdgeCatchupResult {
        private int acceptedCount, deduplicatedCount, fencedCount;
        @Builder.Default private List<String> acceptedEventKeys = new ArrayList<String>();
        @Builder.Default private List<String> deduplicatedEventKeys = new ArrayList<String>();
        @Builder.Default private List<FencedWriteRecord> fencedRecords = new ArrayList<FencedWriteRecord>();
        @Builder.Default private String syncState = SYNC_STATE_SYNCED;
        private long durableEventSeq, projectedEventSeq;
    }
}
