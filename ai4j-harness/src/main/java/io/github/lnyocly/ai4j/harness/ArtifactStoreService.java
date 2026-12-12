package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cross-machine artifact publishing, content retrieval, availability enforcement
 * ({@code CENTER_PUBLISHED} / {@code REPO_REF} / {@code LOCAL_ONLY}), and versioned
 * submission diff computation backed by {@link HarnessCommandGateway} and {@link HarnessBlobStore}.
 */
public final class ArtifactStoreService {

    private final HarnessCommandGateway gateway;

    public ArtifactStoreService(HarnessCommandGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.gateway = gateway;
    }

    public TypedArtifactRecord publishArtifact(PublishArtifactRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("artifact publish request is required");
        }
        final String name = HarnessSupport.requireText(request.getName(), "artifact name");
        if (VersionedGovernanceSupport.isHostLocalPath(request.getBlobUri())) {
            throw new HarnessValidationException(
                    "host OS local paths must never be exposed as remote artifact download URLs");
        }
        final ArtifactAvailabilityScope scope = request.getAvailabilityScope() != null
                ? request.getAvailabilityScope()
                : (request.getContent() != null
                        ? ArtifactAvailabilityScope.CENTER_PUBLISHED
                        : (HarnessSupport.trimToNull(request.getRepoRef()) != null
                                ? ArtifactAvailabilityScope.REPO_REF
                                : ArtifactAvailabilityScope.LOCAL_ONLY));

        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, gateway.getDefaultActor());
        final String artifactId = HarnessSupport.valueOrGenerated(request.getArtifactId(), "art_");
        String taskId = HarnessSupport.trimToNull(request.getTaskId());
        String executionId = HarnessSupport.trimToNull(request.getExecutionId());
        String submissionId = HarnessSupport.trimToNull(request.getSubmissionId());
        String scopeKey = HarnessSupport.normalizeScope(request.getScopeKey());
        int submissionVersion = request.getSubmissionVersion();

        SubmissionRecord linkedSubmission = null;
        if (submissionId != null) {
            linkedSubmission = gateway.getSubmission(submissionId);
            if (linkedSubmission == null) {
                throw new HarnessValidationException(
                        VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND,
                        "submission not found: " + submissionId);
            }
            if (HarnessSupport.trimToNull(linkedSubmission.getSupersededBySubmissionId()) != null) {
                throw new HarnessConflictException(
                        VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION,
                        "cannot attach artifact to superseded submission: " + submissionId);
            }
            if (taskId == null) {
                taskId = linkedSubmission.getTaskId();
            }
            TaskRecord linkedTask = taskId == null ? null : gateway.getTask(taskId);
            if (linkedTask != null && TaskStatus.DONE.equals(linkedTask.getStatus())) {
                throw new HarnessConflictException(
                        "SUBMISSION_FINALIZED",
                        "cannot attach artifact to completed task submission: " + submissionId);
            }
            for (ContentPinnedConsentRecord consent : gateway.listConsents(submissionId)) {
                if (consent != null && consent.isApproved()) {
                    throw new HarnessConflictException(
                            "SUBMISSION_CONSENTED",
                            "cannot attach artifact after approved owner consent pinned submission: " + submissionId);
                }
            }
            if (executionId == null) {
                executionId = linkedSubmission.getExecutionId();
            }
            if (submissionVersion <= 0) {
                submissionVersion = linkedSubmission.effectiveSubmissionVersion();
            }
        }
        if (taskId != null && scopeKey == null) {
            TaskRecord task = gateway.getTask(taskId);
            if (task != null) {
                scopeKey = task.getScopeKey();
            }
        }

        final String contentType = HarnessSupport.trimToNull(request.getContentType()) == null
                ? "application/octet-stream" : request.getContentType().trim();
        final String kindId = HarnessSupport.trimToNull(request.getKind()) == null
                ? "artifact" : request.getKind().trim();
        final Map<String, Object> safeMetadata = sanitizeMetadata(request.getMetadata());

        String blobId = null;
        String blobStorageKey = null;
        String blobUri = null;
        String sha256 = null;
        long sizeBytes = Math.max(0L, request.getSizeBytes());
        String repoRef = HarnessSupport.trimToNull(request.getRepoRef());
        String remediationHint = HarnessSupport.trimToNull(request.getRemediationHint());

        if (scope == ArtifactAvailabilityScope.CENTER_PUBLISHED) {
            byte[] bytes = request.getContent();
            if (bytes == null) {
                throw new HarnessValidationException("content bytes are required for CENTER_PUBLISHED artifact");
            }
            Map<String, Object> blobMeta = new LinkedHashMap<String, Object>(safeMetadata);
            blobMeta.put("artifactId", artifactId);
            blobMeta.put("name", name);
            if (taskId != null) blobMeta.put("taskId", taskId);
            if (submissionId != null) blobMeta.put("submissionId", submissionId);
            HarnessBlobRecord blob = gateway.putBlob(
                    bytes, contentType, HarnessEntityIndex.TYPE_TYPED_ARTIFACT, artifactId, blobMeta, effectiveActor);
            blobId = blob.getBlobId();
            blobStorageKey = blob.getStorageKey();
            blobUri = HarnessBlobStore.BLOB_URI_PREFIX + blob.getStorageKey();
            sha256 = blob.getSha256();
            sizeBytes = blob.getSizeBytes();
            remediationHint = null;
        } else if (scope == ArtifactAvailabilityScope.LOCAL_ONLY) {
            // Strictly NEVER store host local paths as remote download URIs or read local disk!
            if (remediationHint == null) {
                remediationHint = VersionedGovernanceSupport.DEFAULT_LOCAL_ONLY_REMEDIATION_HINT;
            }
            sha256 = HarnessSupport.trimToNull(request.getSha256());
        } else if (scope == ArtifactAvailabilityScope.REPO_REF) {
            if (repoRef == null) {
                throw new HarnessValidationException("repoRef is required for REPO_REF artifact");
            }
            sha256 = HarnessSupport.trimToNull(request.getSha256());
        }

        final long now = HarnessSupport.now();
        final TypedArtifactRecord record = TypedArtifactRecord.builder()
                .artifactId(artifactId)
                .scopeKey(scopeKey)
                .taskId(taskId)
                .executionId(executionId)
                .submissionId(submissionId)
                .submissionVersion(submissionVersion)
                .name(name)
                .kindId(kindId)
                .schemaVersion(1)
                .contentType(contentType)
                .sizeBytes(sizeBytes)
                .sha256(sha256)
                .digest(sha256)
                .blobId(blobId)
                .blobStorageKey(blobStorageKey)
                .blobUri(blobUri)
                .availabilityScope(scope)
                .repoRef(repoRef)
                .remediationHint(remediationHint)
                .metadata(safeMetadata)
                .createdBy(HarnessSupport.copyActor(effectiveActor))
                .createdAtEpochMs(now)
                .build();

        persistArtifactRecord(record, linkedSubmission, effectiveActor);
        return record.copy();
    }

    public TypedArtifactRecord getArtifact(String artifactId) {
        String id = HarnessSupport.trimToNull(artifactId);
        if (id == null) {
            return null;
        }
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            HarnessEntityRecord entity = ((HarnessIncrementalStore) store)
                    .getEntity(HarnessEntityIndex.TYPE_TYPED_ARTIFACT, id);
            TypedArtifactRecord rec = entity == null ? null : entity.decode(TypedArtifactRecord.class);
            return rec == null ? null : rec.copy();
        }
        TypedArtifactRecord rec = gateway.getState().getTypedArtifacts().get(id);
        return rec == null ? null : rec.copy();
    }

    public ArtifactContentResult readArtifactContent(String artifactId) {
        String id = HarnessSupport.requireText(artifactId, "artifact id");
        TypedArtifactRecord record = getArtifact(id);
        if (record == null) {
            throw new HarnessValidationException(
                    VersionedGovernanceSupport.ERROR_ARTIFACT_NOT_FOUND,
                    "artifact not found: " + id);
        }
        ArtifactAvailabilityScope scope = record.effectiveAvailabilityScope();
        if (scope == ArtifactAvailabilityScope.LOCAL_ONLY) {
            String hint = HarnessSupport.trimToNull(record.getRemediationHint()) != null
                    ? record.getRemediationHint()
                    : VersionedGovernanceSupport.DEFAULT_LOCAL_ONLY_REMEDIATION_HINT;
            throw new HarnessConflictException(
                    VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY,
                    "artifact '" + id + "' is LOCAL_ONLY and cannot be downloaded remotely. " + hint);
        }
        if (scope == ArtifactAvailabilityScope.REPO_REF) {
            throw new HarnessConflictException(
                    VersionedGovernanceSupport.ERROR_ARTIFACT_REPO_REF_ONLY,
                    "artifact '" + id + "' is a REPO_REF (" + record.getRepoRef()
                            + ") and is not stored as a downloadable blob");
        }
        byte[] bytes;
        if (HarnessSupport.trimToNull(record.getBlobId()) != null
                && gateway.getStore() instanceof HarnessIncrementalStore) {
            bytes = gateway.readBlob(record.getBlobId());
        } else if (HarnessSupport.trimToNull(record.getSha256()) != null && gateway.getBlobStore() != null) {
            bytes = gateway.readBlobBySha256(record.getSha256());
        } else if (record.getPayloadJson() != null) {
            bytes = record.getPayloadJson().getBytes(StandardCharsets.UTF_8);
        } else {
            throw new HarnessConflictException(
                    HarnessBlobKeys.ERROR_BLOB_NOT_FOUND,
                    "blob content unavailable for artifact: " + id);
        }
        String sha = HarnessSupport.trimToNull(record.getSha256());
        if (sha == null) {
            sha = HarnessBlobKeys.sha256Hex(bytes);
        }
        String ct = HarnessSupport.trimToNull(record.getContentType()) == null
                ? "application/octet-stream" : record.getContentType();
        return ArtifactContentResult.builder()
                .artifact(record)
                .bytes(bytes)
                .contentType(ct)
                .sha256(sha)
                .etag("\"" + sha + "\"")
                .build();
    }

    public List<TypedArtifactRecord> listArtifactsForSubmission(String submissionId) {
        String subId = HarnessSupport.requireText(submissionId, "submission id");
        SubmissionRecord submission = gateway.getSubmission(subId);
        if (submission == null) {
            throw new HarnessValidationException(
                    VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND,
                    "submission not found: " + subId);
        }
        Set<String> pinnedIds = new LinkedHashSet<String>();
        if (submission.getArtifactIds() != null) {
            pinnedIds.addAll(submission.getArtifactIds());
        }
        Map<String, TypedArtifactRecord> byId = new LinkedHashMap<String, TypedArtifactRecord>();
        HarnessStore store = gateway.getStore();
        if (store instanceof HarnessIncrementalStore) {
            HarnessIncrementalStore inc = (HarnessIncrementalStore) store;
            List<HarnessEntityRecord> candidates = new ArrayList<HarnessEntityRecord>();
            candidates.addAll(inc.listEntitiesByRef(HarnessEntityIndex.TYPE_TYPED_ARTIFACT, subId));
            if (HarnessSupport.trimToNull(submission.getTaskId()) != null) {
                candidates.addAll(inc.listEntitiesByTask(HarnessEntityIndex.TYPE_TYPED_ARTIFACT, submission.getTaskId()));
            }
            for (HarnessEntityRecord row : candidates) {
                TypedArtifactRecord rec = row == null ? null : row.decode(TypedArtifactRecord.class);
                if (rec != null && matchesSubmission(rec, subId, pinnedIds)) {
                    byId.put(rec.getArtifactId(), rec.copy());
                }
            }
            for (String pinnedId : pinnedIds) {
                if (!byId.containsKey(pinnedId)) {
                    TypedArtifactRecord rec = getArtifact(pinnedId);
                    if (rec != null) {
                        byId.put(rec.getArtifactId(), rec);
                    }
                }
            }
        } else {
            HarnessState state = gateway.getState();
            for (TypedArtifactRecord rec : state.getTypedArtifacts().values()) {
                if (rec != null && matchesSubmission(rec, subId, pinnedIds)) {
                    byId.put(rec.getArtifactId(), rec.copy());
                }
            }
        }
        List<TypedArtifactRecord> result = new ArrayList<TypedArtifactRecord>(byId.values());
        Collections.sort(result, new Comparator<TypedArtifactRecord>() {
            @Override
            public int compare(TypedArtifactRecord left, TypedArtifactRecord right) {
                int cmp = Long.compare(left.getCreatedAtEpochMs(), right.getCreatedAtEpochMs());
                return cmp != 0 ? cmp : String.valueOf(left.getArtifactId()).compareTo(String.valueOf(right.getArtifactId()));
            }
        });
        return result;
    }

    public SubmissionDiffResult computeSubmissionDiff(String submissionId) {
        String subId = HarnessSupport.requireText(submissionId, "submission id");
        SubmissionRecord current = gateway.getSubmission(subId);
        if (current == null) {
            throw new HarnessValidationException(
                    VersionedGovernanceSupport.ERROR_SUBMISSION_NOT_FOUND,
                    "submission not found: " + subId);
        }
        SubmissionRecord previous = resolvePreviousSubmission(current);
        List<TypedArtifactRecord> prevArtifacts = previous == null
                ? Collections.<TypedArtifactRecord>emptyList()
                : listArtifactsForSubmission(previous.getSubmissionId());
        List<TypedArtifactRecord> currArtifacts = listArtifactsForSubmission(current.getSubmissionId());

        Map<String, TypedArtifactRecord> prevByKey = indexByArtifactKey(prevArtifacts);
        Map<String, TypedArtifactRecord> currByKey = indexByArtifactKey(currArtifacts);

        List<ArtifactDiffItem> added = new ArrayList<ArtifactDiffItem>();
        List<ArtifactDiffItem> removed = new ArrayList<ArtifactDiffItem>();
        List<ArtifactDiffItem> changed = new ArrayList<ArtifactDiffItem>();

        for (Map.Entry<String, TypedArtifactRecord> entry : currByKey.entrySet()) {
            TypedArtifactRecord after = entry.getValue();
            TypedArtifactRecord before = prevByKey.get(entry.getKey());
            if (before == null) {
                added.add(toDiffItem("ADDED", null, after));
            } else if (!HarnessSupport.safeEquals(before.getSha256(), after.getSha256())
                    || before.getSizeBytes() != after.getSizeBytes()
                    || before.effectiveAvailabilityScope() != after.effectiveAvailabilityScope()
                    || !HarnessSupport.safeEquals(before.getRepoRef(), after.getRepoRef())) {
                changed.add(toDiffItem("CHANGED", before, after));
            }
        }
        for (Map.Entry<String, TypedArtifactRecord> entry : prevByKey.entrySet()) {
            if (!currByKey.containsKey(entry.getKey())) {
                removed.add(toDiffItem("REMOVED", entry.getValue(), null));
            }
        }

        String diffText = resolveDiffText(current, previous, added, removed, changed);
        return SubmissionDiffResult.builder()
                .submissionId(current.getSubmissionId())
                .taskId(current.getTaskId())
                .fromSubmissionId(previous == null ? null : previous.getSubmissionId())
                .toSubmissionId(current.getSubmissionId())
                .fromVersion(previous == null ? 0 : previous.effectiveSubmissionVersion())
                .toVersion(current.effectiveSubmissionVersion())
                .fromDigest(previous == null ? null : previous.getSubmissionDigest())
                .toDigest(current.getSubmissionDigest())
                .diffDigest(current.getDiffDigest())
                .addedArtifacts(added)
                .removedArtifacts(removed)
                .changedArtifacts(changed)
                .diffText(diffText)
                .build();
    }

    private SubmissionRecord resolvePreviousSubmission(SubmissionRecord current) {
        String prevId = HarnessSupport.trimToNull(current.getPreviousSubmissionId());
        if (prevId != null) {
            SubmissionRecord prev = gateway.getSubmission(prevId);
            if (prev != null) {
                return prev;
            }
        }
        List<SubmissionRecord> all = gateway.listSubmissionsForTask(current.getTaskId());
        SubmissionRecord best = null;
        int curVer = current.effectiveSubmissionVersion();
        for (SubmissionRecord candidate : all) {
            if (candidate == null || current.getSubmissionId().equals(candidate.getSubmissionId())) {
                continue;
            }
            if (candidate.effectiveSubmissionVersion() < curVer) {
                if (best == null || candidate.effectiveSubmissionVersion() > best.effectiveSubmissionVersion()) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    private String resolveDiffText(SubmissionRecord current,
                                   SubmissionRecord previous,
                                   List<ArtifactDiffItem> added,
                                   List<ArtifactDiffItem> removed,
                                   List<ArtifactDiffItem> changed) {
        if (HarnessSupport.trimToNull(current.getDiffText()) != null) {
            return current.getDiffText();
        }
        if (HarnessSupport.trimToNull(current.getDiffBlobId()) != null && gateway.getBlobStore() != null) {
            try {
                byte[] bytes = gateway.readBlob(current.getDiffBlobId());
                if (bytes != null && bytes.length > 0) {
                    return new String(bytes, StandardCharsets.UTF_8);
                }
            } catch (RuntimeException ignored) {
                // Fall back to synthesized summary below.
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("--- ").append(previous == null ? "baseline" : "v" + previous.effectiveSubmissionVersion()
                + " (" + VersionedGovernanceSupport.shortDigest(previous.getSubmissionDigest()) + ")").append('\n');
        sb.append("+++ v").append(current.effectiveSubmissionVersion())
                .append(" (").append(VersionedGovernanceSupport.shortDigest(current.getSubmissionDigest())).append(")\n");
        for (ArtifactDiffItem item : added) {
            sb.append("+ ").append(item.getName()).append(" [").append(item.getAfterScope()).append("]\n");
        }
        for (ArtifactDiffItem item : changed) {
            sb.append("~ ").append(item.getName()).append(" [").append(item.getBeforeScope())
                    .append(" -> ").append(item.getAfterScope()).append("]\n");
        }
        for (ArtifactDiffItem item : removed) {
            sb.append("- ").append(item.getName()).append(" [").append(item.getBeforeScope()).append("]\n");
        }
        return sb.toString();
    }

    private void persistArtifactRecord(final TypedArtifactRecord record,
                                       final SubmissionRecord linkedSubmission,
                                       final HarnessActor effectiveActor) {
        HarnessStore store = gateway.getStore();
        final String actorKey = HarnessSupport.actorKey(effectiveActor, gateway.getDefaultActor());
        if (store instanceof HarnessIncrementalStore) {
            ((HarnessIncrementalStore) store).inWriteTransaction(
                    new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                        @Override
                        public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                            HarnessEntityRecord entity = HarnessEntityIndex.fromTypedArtifact(
                                    ctx.getTenantId(), ctx.getHarnessId(), record);
                            ctx.upsertEntity(entity);
                            ctx.appendEvent("artifact.published", HarnessEntityIndex.TYPE_TYPED_ARTIFACT,
                                    record.getArtifactId(), 1L, actorKey,
                                    HarnessSupport.mapOf("taskId", record.getTaskId(),
                                            "submissionId", record.getSubmissionId(),
                                            "name", record.getName(),
                                            "availabilityScope", record.effectiveAvailabilityScope().name(),
                                            "sha256", record.getSha256()),
                                    entity.getPayloadJson(), null);
                            if (linkedSubmission != null) {
                                HarnessEntityRecord subRow = ctx.getEntity(
                                        HarnessEntityIndex.TYPE_SUBMISSION, linkedSubmission.getSubmissionId());
                                SubmissionRecord latestSub = subRow == null ? null : subRow.decode(SubmissionRecord.class);
                                if (latestSub != null && HarnessSupport.trimToNull(latestSub.getSupersededBySubmissionId()) == null) {
                                    List<String> ids = latestSub.getArtifactIds() == null
                                            ? new ArrayList<String>() : new ArrayList<String>(latestSub.getArtifactIds());
                                    if (!ids.contains(record.getArtifactId())) {
                                        ids.add(record.getArtifactId());
                                        latestSub.setArtifactIds(ids);
                                        latestSub.setSubmissionDigest(HarnessDigests.computeSubmissionDigest(latestSub));
                                        HarnessEntityRecord updatedSub = HarnessEntityIndex.fromSubmission(
                                                ctx.getTenantId(), ctx.getHarnessId(), latestSub);
                                        updatedSub.setEntityVersion(subRow.getEntityVersion() + 1L);
                                        ctx.updateEntityOptimistic(updatedSub, subRow.getEntityVersion());
                                        ctx.appendEvent("submission.updated", HarnessEntityIndex.TYPE_SUBMISSION,
                                                latestSub.getSubmissionId(), updatedSub.getEntityVersion(), actorKey,
                                                HarnessSupport.mapOf("taskId", latestSub.getTaskId(),
                                                        "artifactId", record.getArtifactId(),
                                                        "submissionDigest", latestSub.getSubmissionDigest()),
                                                updatedSub.getPayloadJson(), null);
                                    }
                                }
                            }
                            return null;
                        }
                    });
            return;
        }
        HarnessSupport.write(store, new HarnessSupport.StateCommand<Void>() {
            @Override
            public Void apply(HarnessState state) {
                state.getTypedArtifacts().put(record.getArtifactId(), record);
                if (linkedSubmission != null) {
                    SubmissionRecord latestSub = state.getSubmissions().get(linkedSubmission.getSubmissionId());
                    if (latestSub != null && HarnessSupport.trimToNull(latestSub.getSupersededBySubmissionId()) == null) {
                        if (latestSub.getArtifactIds() == null) {
                            latestSub.setArtifactIds(new ArrayList<String>());
                        }
                        if (!latestSub.getArtifactIds().contains(record.getArtifactId())) {
                            latestSub.getArtifactIds().add(record.getArtifactId());
                            latestSub.setSubmissionDigest(HarnessDigests.computeSubmissionDigest(latestSub));
                        }
                    }
                }
                gateway.getEventJournal().addEvent(state, "artifact.published", record.getArtifactId(), effectiveActor,
                        HarnessSupport.mapOf("taskId", record.getTaskId(),
                                "submissionId", record.getSubmissionId(),
                                "name", record.getName(),
                                "availabilityScope", record.effectiveAvailabilityScope().name(),
                                "sha256", record.getSha256()));
                return null;
            }
        });
    }

    private static boolean matchesSubmission(TypedArtifactRecord rec, String subId, Set<String> pinnedIds) {
        return subId.equals(HarnessSupport.trimToNull(rec.getSubmissionId()))
                || (rec.getArtifactId() != null && pinnedIds.contains(rec.getArtifactId()));
    }

    private static Map<String, TypedArtifactRecord> indexByArtifactKey(List<TypedArtifactRecord> list) {
        Map<String, TypedArtifactRecord> map = new LinkedHashMap<String, TypedArtifactRecord>();
        for (TypedArtifactRecord item : list) {
            if (item == null) {
                continue;
            }
            String key = HarnessSupport.trimToNull(item.getName());
            if (key == null) {
                key = item.getArtifactId();
            }
            if (key != null) {
                map.put(key, item);
            }
        }
        return map;
    }

    private static ArtifactDiffItem toDiffItem(String changeType,
                                               TypedArtifactRecord before,
                                               TypedArtifactRecord after) {
        TypedArtifactRecord primary = after != null ? after : before;
        return ArtifactDiffItem.builder()
                .changeType(changeType)
                .name(primary == null ? null : (HarnessSupport.trimToNull(primary.getName()) != null
                        ? primary.getName() : primary.getArtifactId()))
                .beforeArtifactId(before == null ? null : before.getArtifactId())
                .afterArtifactId(after == null ? null : after.getArtifactId())
                .beforeSha256(before == null ? null : before.getSha256())
                .afterSha256(after == null ? null : after.getSha256())
                .beforeSizeBytes(before == null ? 0L : before.getSizeBytes())
                .afterSizeBytes(after == null ? 0L : after.getSizeBytes())
                .beforeScope(before == null ? null : before.effectiveAvailabilityScope().name())
                .afterScope(after == null ? null : after.effectiveAvailabilityScope().name())
                .build();
    }

    private static Map<String, Object> sanitizeMetadata(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (raw == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String k = entry.getKey();
            String v = String.valueOf(entry.getValue());
            if (("downloadUrl".equalsIgnoreCase(k) || "blobUri".equalsIgnoreCase(k) || "url".equalsIgnoreCase(k))
                    && VersionedGovernanceSupport.isHostLocalPath(v)) {
                throw new HarnessValidationException(
                        "host OS local paths must never be exposed in artifact metadata field '" + k + "'");
            }
            out.put(k, entry.getValue());
        }
        return out;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PublishArtifactRequest {
        private String artifactId;
        private String scopeKey;
        private String taskId;
        private String executionId;
        private String submissionId;
        private int submissionVersion;
        private String name;
        private String kind;
        private String contentType;
        private byte[] content;
        private long sizeBytes;
        private String sha256;
        private String blobUri;
        private ArtifactAvailabilityScope availabilityScope;
        private String repoRef;
        private String remediationHint;
        @Builder.Default
        private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArtifactContentResult {
        private TypedArtifactRecord artifact;
        private byte[] bytes;
        private String contentType;
        private String sha256;
        private String etag;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArtifactDiffItem {
        private String changeType;
        private String name;
        private String beforeArtifactId;
        private String afterArtifactId;
        private String beforeSha256;
        private String afterSha256;
        private long beforeSizeBytes;
        private long afterSizeBytes;
        private String beforeScope;
        private String afterScope;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubmissionDiffResult {
        private String submissionId;
        private String taskId;
        private String fromSubmissionId;
        private String toSubmissionId;
        private int fromVersion;
        private int toVersion;
        private String fromDigest;
        private String toDigest;
        private String diffDigest;
        @Builder.Default
        private List<ArtifactDiffItem> addedArtifacts = new ArrayList<ArtifactDiffItem>();
        @Builder.Default
        private List<ArtifactDiffItem> removedArtifacts = new ArrayList<ArtifactDiffItem>();
        @Builder.Default
        private List<ArtifactDiffItem> changedArtifacts = new ArrayList<ArtifactDiffItem>();
        private String diffText;
    }
}
