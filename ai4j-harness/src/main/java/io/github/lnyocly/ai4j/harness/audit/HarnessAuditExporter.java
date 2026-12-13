package io.github.lnyocly.ai4j.harness.audit;

import io.github.lnyocly.ai4j.harness.ContentPinnedConsentRecord;
import io.github.lnyocly.ai4j.harness.EvidenceRecord;
import io.github.lnyocly.ai4j.harness.ExecutionReviewRecord;
import io.github.lnyocly.ai4j.harness.GateRecord;
import io.github.lnyocly.ai4j.harness.GateRunRecord;
import io.github.lnyocly.ai4j.harness.GateStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.ReviewRecord;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Exports canonical Harness ledger events as deterministic SHA-256 hash-chained
 * JSONL slices with cross-slice manifest continuity and issues tamper-evident
 * {@link DeliveryCertificateRecord} artifacts bound to the chain root.
 */
public class HarnessAuditExporter {

    private final HarnessIncrementalStore incrementalStore;
    private final HarnessActor defaultActor;

    public HarnessAuditExporter(HarnessCommandGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.incrementalStore = gateway.incrementalStore();
        this.defaultActor = gateway.getDefaultActor();
    }

    public HarnessAuditExporter(HarnessIncrementalStore incrementalStore, HarnessActor defaultActor) {
        if (incrementalStore == null) {
            throw new IllegalArgumentException("HarnessIncrementalStore is required");
        }
        this.incrementalStore = incrementalStore;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.system("harness-audit"));
    }

    /**
     * Exports events after {@code afterSeq} into a deterministic SHA-256 hash-chained
     * JSONL file plus accompanying {@link AuditManifest} JSON inside {@code outputDir}.
     */
    public AuditExportResult exportSlice(Path outputDir,
                                         long afterSeq,
                                         int limit,
                                         AuditManifest previousManifest,
                                         HarnessActor actor) {
        if (outputDir == null) {
            throw new HarnessValidationException("audit export output directory is required");
        }
        int effectiveLimit = limit > 0 ? limit : 1000;
        HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        List<HarnessEventRecord> rawEvents = incrementalStore.listEventsSince(Math.max(0L, afterSeq), effectiveLimit);
        if (rawEvents == null || rawEvents.isEmpty()) {
            throw new HarnessValidationException("no ledger events available after seq " + Math.max(0L, afterSeq));
        }
        List<HarnessEventRecord> ordered = new ArrayList<HarnessEventRecord>(rawEvents.size());
        for (HarnessEventRecord e : rawEvents) {
            if (e != null) {
                ordered.add(e);
            }
        }
        Collections.sort(ordered, new Comparator<HarnessEventRecord>() {
            @Override
            public int compare(HarnessEventRecord a, HarnessEventRecord b) {
                return Long.compare(a.getSeq(), b.getSeq());
            }
        });
        if (ordered.isEmpty()) {
            throw new HarnessValidationException("no non-null ledger events available after seq " + Math.max(0L, afterSeq));
        }

        String prevRootHash = previousManifest == null
                ? AuditChainRecord.GENESIS_HASH : HarnessSupport.requireText(previousManifest.getRootHash(), "previousManifest.rootHash");
        String firstPrevChainHash = previousManifest == null
                ? AuditChainRecord.GENESIS_HASH : HarnessSupport.requireText(previousManifest.getLastChainHash(), "previousManifest.lastChainHash");
        if (previousManifest != null && ordered.get(0).getSeq() <= previousManifest.getLastSeq()) {
            throw new HarnessValidationException("slice seq " + ordered.get(0).getSeq()
                    + " does not advance past previous slice lastSeq " + previousManifest.getLastSeq());
        }

        String prevHash = firstPrevChainHash;
        List<AuditChainRecord> chainRecords = new ArrayList<AuditChainRecord>(ordered.size());
        StringBuilder jsonl = new StringBuilder();
        String harnessId = incrementalStore.getHarnessId();
        String tenantId = incrementalStore.resolveTenantId();
        long prevSeq = -1L;

        for (HarnessEventRecord event : ordered) {
            if (event.getSeq() <= prevSeq) {
                throw new HarnessValidationException("non-monotonic event sequence detected at seq=" + event.getSeq());
            }
            String actorAttr = HarnessSupport.trimToNull(event.getActor());
            if (actorAttr == null) {
                throw new HarnessValidationException("cannot export event seq=" + event.getSeq()
                        + " without actor attribution");
            }
            String payloadJson = resolvePayloadJson(event);
            String payloadDigest = AuditChainRecord.computePayloadDigest(payloadJson);
            String eventHarnessId = HarnessSupport.trimToNull(event.getHarnessId()) != null
                    ? event.getHarnessId().trim() : harnessId;
            AuditChainRecord entry = AuditChainRecord.builder()
                    .seq(event.getSeq())
                    .eventId(HarnessSupport.trimToNull(event.getEventId()) != null
                            ? event.getEventId().trim() : ("evt_" + event.getSeq()))
                    .harnessId(eventHarnessId)
                    .entityType(HarnessSupport.trimToNull(event.getEntityType()) != null
                            ? event.getEntityType().trim() : "HARNESS")
                    .entityId(HarnessSupport.trimToNull(event.getEntityId()) != null
                            ? event.getEntityId().trim() : eventHarnessId)
                    .eventType(HarnessSupport.trimToNull(event.getEventType()) != null
                            ? event.getEventType().trim() : "event")
                    .entityVersion(event.getEntityVersion())
                    .writerEpoch(event.getWriterEpoch())
                    .actor(actorAttr)
                    .idempotencyKey(HarnessSupport.trimToNull(event.getIdempotencyKey()))
                    .timestampEpochMs(event.getTimestampEpochMs())
                    .payloadDigest(payloadDigest)
                    .payloadJson(payloadJson)
                    .prevChainHash(prevHash)
                    .build();
            String chainHash = AuditChainRecord.computeChainHash(entry);
            entry.setChainHash(chainHash);
            chainRecords.add(entry);
            jsonl.append(HarnessJson.toJson(entry)).append('\n');
            prevHash = chainHash;
            prevSeq = event.getSeq();
        }

        byte[] rawJsonlBytes = jsonl.toString().getBytes(StandardCharsets.UTF_8);
        String entriesDigest = HarnessDigests.sha256Hex(rawJsonlBytes);
        long firstSeq = chainRecords.get(0).getSeq();
        long lastSeq = chainRecords.get(chainRecords.size() - 1).getSeq();
        String sliceId = "slice_" + firstSeq + "_" + lastSeq;
        String entriesFileName = sliceId + ".jsonl";
        String manifestFileName = sliceId + ".manifest.json";

        AuditManifest manifest = AuditManifest.builder()
                .schemaVersion(AuditManifest.SCHEMA_VERSION)
                .sliceId(sliceId)
                .harnessId(harnessId)
                .tenantId(tenantId)
                .entriesFileName(entriesFileName)
                .firstSeq(firstSeq)
                .lastSeq(lastSeq)
                .entryCount(chainRecords.size())
                .prevRootHash(prevRootHash)
                .firstPrevChainHash(firstPrevChainHash)
                .lastChainHash(prevHash)
                .entriesDigest(entriesDigest)
                .exportedAtEpochMs(HarnessSupport.now())
                .exportedBy(HarnessSupport.actorKey(effectiveActor, defaultActor))
                .build();
        manifest.setRootHash(manifest.computeRootHash());

        try {
            Files.createDirectories(outputDir);
            Path entriesPath = outputDir.resolve(entriesFileName);
            Path manifestPath = outputDir.resolve(manifestFileName);
            Files.write(entriesPath, rawJsonlBytes);
            Files.write(manifestPath, HarnessJson.toPrettyJson(manifest).getBytes(StandardCharsets.UTF_8));
            return AuditExportResult.builder()
                    .manifest(manifest.copy())
                    .records(chainRecords)
                    .entriesPath(entriesPath)
                    .manifestPath(manifestPath)
                    .build();
        } catch (IOException error) {
            throw new HarnessStoreException("failed to write audit slice into " + outputDir, error);
        }
    }

    /**
     * Issues a tamper-evident {@link DeliveryCertificateRecord} for a completed task,
     * binding its canonical submission, reviews, human/owner consent, witness/completion
     * gates, evidence, frozen contract, and optional audit slice root hash.
     */
    public DeliveryCertificateRecord issueDeliveryCertificate(final String taskId,
                                                              final AuditManifest auditManifest,
                                                              final Path optionalOutputFile,
                                                              HarnessActor actor) {
        final String id = HarnessSupport.requireText(taskId, "taskId");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        final String issuerKey = HarnessSupport.actorKey(effectiveActor, defaultActor);
        final Map<String, Long> gateEventSeqs = collectGateEventSeqs();

        DeliveryCertificateRecord certificate = incrementalStore.inWriteTransaction(ctx -> {
            TaskRecord task = ctx.getEntityAs(HarnessEntityIndex.TYPE_TASK, id, TaskRecord.class);
            if (task == null) {
                throw new HarnessValidationException("task not found: " + id);
            }
            if (!TaskStatus.DONE.equals(task.getStatus())) {
                throw new HarnessConflictException("DeliveryCertificate requires task in DONE status (current: "
                        + task.getStatus() + "): " + id);
            }
            String submissionId = HarnessSupport.trimToNull(task.getSubmissionId());
            if (submissionId == null) {
                throw new HarnessConflictException("completed task has no bound submission: " + id);
            }
            SubmissionRecord submission = ctx.getEntityAs(
                    HarnessEntityIndex.TYPE_SUBMISSION, submissionId, SubmissionRecord.class);
            if (submission == null) {
                throw new HarnessValidationException("submission not found: " + submissionId);
            }
            String submissionDigest = HarnessSupport.trimToNull(submission.getSubmissionDigest());
            if (submissionDigest == null) {
                submissionDigest = HarnessDigests.computeSubmissionDigest(submission);
            }

            Set<String> reviewerActors = new LinkedHashSet<String>();
            List<String> reviewIds = new ArrayList<String>();
            List<String> reviewDigests = new ArrayList<String>();
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_EXECUTION_REVIEW, submissionId)) {
                ExecutionReviewRecord er = row == null ? null : row.decode(ExecutionReviewRecord.class);
                if (er != null && submissionId.equals(er.getSubmissionId())) {
                    reviewIds.add(er.getReviewId());
                    if (er.getReviewer() != null && er.getReviewer().getId() != null) {
                        reviewerActors.add(er.getReviewer().resolveKind().wireValue() + ":" + er.getReviewer().getId());
                    }
                    reviewDigests.add(HarnessDigests.sha256Hex(HarnessJson.toJson(er)));
                }
            }
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_REVIEW, submissionId)) {
                ReviewRecord rev = row == null ? null : row.decode(ReviewRecord.class);
                if (rev != null && submissionId.equals(rev.getSubmissionId())) {
                    reviewIds.add(rev.getReviewId());
                    if (rev.getReviewer() != null && rev.getReviewer().getId() != null) {
                        reviewerActors.add(rev.getReviewer().resolveKind().wireValue() + ":" + rev.getReviewer().getId());
                    }
                    reviewDigests.add(HarnessDigests.sha256Hex(HarnessJson.toJson(rev)));
                }
            }

            ContentPinnedConsentRecord latestConsent = null;
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_CONSENT, submissionId)) {
                ContentPinnedConsentRecord c = row == null ? null : row.decode(ContentPinnedConsentRecord.class);
                if (c != null && submissionId.equals(c.getSubmissionId())) {
                    if (latestConsent == null || c.getConsentedAtEpochMs() >= latestConsent.getConsentedAtEpochMs()) {
                        latestConsent = c;
                    }
                }
            }

            List<String> evidenceIds = new ArrayList<String>();
            List<String> evidenceDigests = new ArrayList<String>();
            for (String evId : HarnessSupport.copyList(submission.getEvidenceIds())) {
                EvidenceRecord ev = ctx.getEntityAs(HarnessEntityIndex.TYPE_EVIDENCE, evId, EvidenceRecord.class);
                if (ev != null) {
                    evidenceIds.add(ev.getEvidenceId());
                    evidenceDigests.add(HarnessDigests.sha256Hex(HarnessJson.toJson(ev)));
                }
            }

            List<String> gateRunIds = new ArrayList<String>();
            List<String> gateDigests = new ArrayList<String>();
            Map<String, GateRunRecord> latestGateRunsByName = new LinkedHashMap<String, GateRunRecord>();
            for (HarnessEntityRecord row : ctx.listEntitiesByTask(HarnessEntityIndex.TYPE_GATE_RUN, id)) {
                GateRunRecord gr = row == null ? null : row.decode(GateRunRecord.class);
                if (gr != null && id.equals(gr.getTaskId())
                        && (gr.getSubmissionId() == null || submissionId.equals(gr.getSubmissionId()))) {
                    gateRunIds.add(gr.getGateRunId());
                    gateDigests.add(gr.getDigest() != null ? gr.getDigest() : HarnessDigests.sha256Hex(HarnessJson.toJson(gr)));
                    String gateKey = HarnessSupport.trimToNull(gr.getGateName());
                    if (gateKey == null) {
                        gateKey = gr.getGateRunId();
                    }
                    GateRunRecord previous = latestGateRunsByName.get(gateKey);
                    if (previous == null || isNewerGateRun(gr, previous, gateEventSeqs)) {
                        latestGateRunsByName.put(gateKey, gr);
                    }
                }
            }
            Map<String, GateRecord> latestGatesByName = new LinkedHashMap<String, GateRecord>();
            for (HarnessEntityRecord row : ctx.listEntitiesByRef(HarnessEntityIndex.TYPE_GATE, submissionId)) {
                GateRecord g = row == null ? null : row.decode(GateRecord.class);
                if (g != null && submissionId.equals(g.getSubmissionId())) {
                    gateRunIds.add(g.getGateId());
                    gateDigests.add(HarnessDigests.sha256Hex(HarnessJson.toJson(g)));
                    String gateKey = HarnessSupport.trimToNull(g.getName());
                    if (gateKey == null) {
                        gateKey = g.getGateId();
                    }
                    GateRecord previous = latestGatesByName.get(gateKey);
                    if (previous == null || isNewerGateRecord(g, previous, gateEventSeqs)) {
                        latestGatesByName.put(gateKey, g);
                    }
                }
            }
            boolean allGatesPassed = true;
            for (GateRunRecord latestRun : latestGateRunsByName.values()) {
                if (!latestRun.isPassed()) {
                    allGatesPassed = false;
                }
            }
            for (GateRecord latestGate : latestGatesByName.values()) {
                if (latestGate.getStatus() != GateStatus.PASS) {
                    allGatesPassed = false;
                }
            }

            long now = HarnessSupport.now();
            String certId = HarnessSupport.valueOrGenerated(null, "cert_");
            DeliveryCertificateRecord cert = DeliveryCertificateRecord.builder()
                    .schemaVersion(DeliveryCertificateRecord.SCHEMA_VERSION)
                    .certificateId(certId)
                    .harnessId(ctx.getHarnessId())
                    .scopeKey(task.getScopeKey())
                    .workId(task.getWorkId())
                    .taskId(id)
                    .taskTitle(task.getTitle())
                    .taskStatus(task.getStatus().name())
                    .executionId(submission.getExecutionId())
                    .submissionId(submissionId)
                    .submissionVersion(submission.effectiveSubmissionVersion())
                    .submissionDigest(submissionDigest)
                    .commitSha(submission.getCommitSha())
                    .treeHash(submission.getTreeHash())
                    .diffDigest(submission.getDiffDigest())
                    .frozenContractDigest(task.getFrozenContract() == null
                            ? null : task.getFrozenContract().getContractDigest())
                    .submitterActor(submission.getSubmitter() == null
                            ? null : submission.getSubmitter().resolveKind().wireValue() + ":" + submission.getSubmitter().getId())
                    .completerActor(issuerKey)
                    .consenterActor(latestConsent == null || latestConsent.getConsenter() == null
                            ? null : latestConsent.getConsenter().resolveKind().wireValue() + ":" + latestConsent.getConsenter().getId())
                    .consentId(latestConsent == null ? null : latestConsent.getConsentId())
                    .consentDigest(latestConsent == null ? null : HarnessDigests.sha256Hex(HarnessJson.toJson(latestConsent)))
                    .allGatesPassed(allGatesPassed)
                    .auditSliceId(auditManifest == null ? null : auditManifest.getSliceId())
                    .auditFirstSeq(auditManifest == null ? 0L : auditManifest.getFirstSeq())
                    .auditLastSeq(auditManifest == null ? 0L : auditManifest.getLastSeq())
                    .auditRootHash(auditManifest == null ? null : auditManifest.getRootHash())
                    .auditChainTipHash(auditManifest == null ? null : auditManifest.getLastChainHash())
                    .issuedAtEpochMs(now)
                    .issuedBy(issuerKey)
                    .reviewerActors(new ArrayList<String>(reviewerActors))
                    .reviewIds(reviewIds)
                    .reviewDigests(reviewDigests)
                    .evidenceIds(evidenceIds)
                    .evidenceDigests(evidenceDigests)
                    .gateRunIds(gateRunIds)
                    .gateDigests(gateDigests)
                    .build();
            cert.setCompletionDigest(cert.computeCompletionDigest());

            HarnessEntityRecord entity = HarnessEntityIndex.fromExtension(
                    ctx.getTenantId(), ctx.getHarnessId(),
                    HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, certId, 1L,
                    task.getScopeKey(), id, submission.getExecutionId(), submissionId,
                    allGatesPassed ? "VERIFIED" : "FAILED_GATES", now, cert);
            ctx.insertEntity(entity);
            ctx.appendEvent("audit.certificate.issued", HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE,
                    certId, 1L, issuerKey,
                    HarnessSupport.mapOf("taskId", id, "submissionId", submissionId,
                            "completionDigest", cert.getCompletionDigest(),
                            "auditRootHash", cert.getAuditRootHash()),
                    entity.getPayloadJson(), null);
            return cert.copy();
        });

        if (optionalOutputFile != null) {
            try {
                Path parent = optionalOutputFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.write(optionalOutputFile,
                        HarnessJson.toPrettyJson(certificate).getBytes(StandardCharsets.UTF_8));
            } catch (IOException error) {
                throw new HarnessStoreException("failed to write delivery certificate to " + optionalOutputFile, error);
            }
        }
        return certificate;
    }

    public List<DeliveryCertificateRecord> listCertificates(String scopeKey) {
        List<HarnessEntityRecord> rows = incrementalStore.listEntitiesByType(
                HarnessEntityIndex.TYPE_DELIVERY_CERTIFICATE, scopeKey, null);
        List<DeliveryCertificateRecord> out = new ArrayList<DeliveryCertificateRecord>(rows.size());
        for (HarnessEntityRecord row : rows) {
            DeliveryCertificateRecord cert = row == null ? null : row.decode(DeliveryCertificateRecord.class);
            if (cert != null && HarnessSupport.visibleScope(cert.getScopeKey(), scopeKey)) {
                out.add(cert.copy());
            }
        }
        return out;
    }

    private Map<String, Long> collectGateEventSeqs() {
        Map<String, Long> seqByEntityId = new LinkedHashMap<String, Long>();
        long cursor = 0L;
        final int batchSize = 1000;
        while (true) {
            List<HarnessEventRecord> events = incrementalStore.listEventsSince(cursor, batchSize);
            if (events == null || events.isEmpty()) {
                break;
            }
            long lastSeq = cursor;
            for (HarnessEventRecord event : events) {
                if (event == null) {
                    continue;
                }
                if (event.getSeq() > lastSeq) {
                    lastSeq = event.getSeq();
                }
                String entityId = HarnessSupport.trimToNull(event.getEntityId());
                if (entityId == null) {
                    continue;
                }
                String entityType = HarnessSupport.trimToNull(event.getEntityType());
                String eventType = HarnessSupport.trimToNull(event.getEventType());
                if (HarnessEntityIndex.TYPE_GATE_RUN.equals(entityType)
                        || HarnessEntityIndex.TYPE_GATE.equals(entityType)
                        || "witness.gate_run".equals(eventType)
                        || "gate.recorded".equals(eventType)) {
                    Long prev = seqByEntityId.get(entityId);
                    if (prev == null || event.getSeq() > prev.longValue()) {
                        seqByEntityId.put(entityId, Long.valueOf(event.getSeq()));
                    }
                }
            }
            if (events.size() < batchSize || lastSeq <= cursor) {
                break;
            }
            cursor = lastSeq;
        }
        return seqByEntityId;
    }

    private static boolean isNewerGateRun(GateRunRecord candidate,
                                          GateRunRecord current,
                                          Map<String, Long> gateEventSeqs) {
        return compareGateOrder(
                candidate.getGateRunId(), candidate.getCreatedAtEpochMs(),
                current.getGateRunId(), current.getCreatedAtEpochMs(),
                gateEventSeqs) > 0;
    }

    private static boolean isNewerGateRecord(GateRecord candidate,
                                             GateRecord current,
                                             Map<String, Long> gateEventSeqs) {
        return compareGateOrder(
                candidate.getGateId(), candidate.getEvaluatedAtEpochMs(),
                current.getGateId(), current.getEvaluatedAtEpochMs(),
                gateEventSeqs) > 0;
    }

    private static int compareGateOrder(String leftId,
                                        long leftEpochMs,
                                        String rightId,
                                        long rightEpochMs,
                                        Map<String, Long> gateEventSeqs) {
        long leftSeq = lookupSeq(gateEventSeqs, leftId);
        long rightSeq = lookupSeq(gateEventSeqs, rightId);
        if (leftSeq > 0L && rightSeq > 0L && leftSeq != rightSeq) {
            return Long.compare(leftSeq, rightSeq);
        }
        int timeCmp = Long.compare(leftEpochMs, rightEpochMs);
        if (timeCmp != 0) {
            return timeCmp;
        }
        if (leftSeq != rightSeq) {
            return Long.compare(leftSeq, rightSeq);
        }
        return String.valueOf(leftId).compareTo(String.valueOf(rightId));
    }

    private static long lookupSeq(Map<String, Long> seqByEntityId, String entityId) {
        if (seqByEntityId == null || entityId == null) {
            return 0L;
        }
        Long seq = seqByEntityId.get(entityId);
        return seq == null ? 0L : seq.longValue();
    }

    private static String resolvePayloadJson(HarnessEventRecord event) {
        String raw = event.getPayloadJson();
        if (raw != null && !raw.trim().isEmpty()) {
            return raw;
        }
        Map<String, Object> payload = event.getPayload();
        if (payload != null && !payload.isEmpty()) {
            return HarnessJson.toJson(new LinkedHashMap<String, Object>(payload));
        }
        return "{}";
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AuditExportResult {
        private AuditManifest manifest;
        @Builder.Default
        private List<AuditChainRecord> records = new ArrayList<AuditChainRecord>();
        private Path entriesPath;
        private Path manifestPath;
    }
}
