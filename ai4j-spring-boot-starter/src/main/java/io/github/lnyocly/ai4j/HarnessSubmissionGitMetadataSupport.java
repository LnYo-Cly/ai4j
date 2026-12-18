package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persists PR/CI metadata ({@code prUrl}, {@code headCommitSha}, {@code baseCommitSha},
 * {@code ciStatus}, {@code mergeStateStatus}) for Hub submissions and reviews without
 * altering the core {@link SubmissionRecord} wire/digest contract, reusing the existing
 * tenant-fenced {@code ai4j_harness_entities} table.
 */
final class HarnessSubmissionGitMetadataSupport {

    private static final String[] FIELDS = new String[]{
            "prUrl", "headCommitSha", "baseCommitSha", "ciStatus", "mergeStateStatus"
    };

    private HarnessSubmissionGitMetadataSupport() {
    }

    static Map<String, Object> record(HarnessCenterSupport support,
                                      AuthPrincipal principal,
                                      SubmissionRecord submission,
                                      Map<String, Object> body) {
        return merge(support, principal, submission, body);
    }

    static Map<String, Object> merge(HarnessCenterSupport support,
                                     AuthPrincipal principal,
                                     SubmissionRecord submission,
                                     Map<String, Object> body) {
        if (support == null || submission == null || submission.getSubmissionId() == null) {
            return emptyView();
        }
        Map<String, Object> payload = body == null ? null : HarnessCenterProtocolSupport.safeBody(body);
        HarnessCenterCollaborationModels.SubmissionGitMetadata existing = readEntity(support, submission.getSubmissionId());
        HarnessCenterCollaborationModels.SubmissionGitMetadata merged = existing == null
                ? HarnessCenterCollaborationModels.SubmissionGitMetadata.builder()
                .submissionId(submission.getSubmissionId())
                .taskId(submission.getTaskId())
                .build()
                : existing.toBuilder().build();
        boolean changed = false;
        if (payload != null) {
            changed = applyField(payload, "prUrl", merged, "prUrl", changed);
            changed = applyField(payload, "headCommitSha", merged, "headCommitSha", changed);
            changed = applyField(payload, "baseCommitSha", merged, "baseCommitSha", changed);
            changed = applyField(payload, "ciStatus", merged, "ciStatus", changed);
            changed = applyField(payload, "mergeStateStatus", merged, "mergeStateStatus", changed);
        }
        if (changed || existing == null) {
            if (changed || hasAnyMetadata(merged)) {
                save(support, principal, submission, merged);
            }
        }
        return view(merged);
    }

    static Map<String, Object> withMetadata(Object model, Map<String, Object> fields) {
        Map<String, Object> map = model == null ? new LinkedHashMap<String, Object>()
                : HarnessJson.parseMap(HarnessJson.toJson(model));
        if (map == null) {
            map = new LinkedHashMap<String, Object>();
        }
        if (fields != null) {
            map.putAll(fields);
        }
        return map;
    }

    static Map<String, Object> read(HarnessCenterSupport support, SubmissionRecord submission) {
        if (support == null || submission == null || submission.getSubmissionId() == null) {
            return emptyView();
        }
        return view(readEntity(support, submission.getSubmissionId()));
    }

    static Map<String, Object> read(HarnessCenterSupport support, String submissionId, String taskId) {
        if (support == null || submissionId == null) {
            return emptyView();
        }
        HarnessCenterCollaborationModels.SubmissionGitMetadata meta = readEntity(support, submissionId);
        if (meta == null) {
            HarnessCenterCollaborationModels.SubmissionGitMetadata fallback =
                    HarnessCenterCollaborationModels.SubmissionGitMetadata.builder()
                            .submissionId(submissionId).taskId(taskId).build();
            return view(fallback);
        }
        return view(meta);
    }

    private static boolean applyField(Map<String, Object> payload,
                                      String key,
                                      HarnessCenterCollaborationModels.SubmissionGitMetadata meta,
                                      String field,
                                      boolean changed) {
        if (!payload.containsKey(key)) {
            return changed;
        }
        String raw = HarnessCenterSupport.asString(payload.get(key));
        String value = raw == null ? null : raw.trim();
        String current;
        if ("prUrl".equals(field)) current = meta.getPrUrl();
        else if ("headCommitSha".equals(field)) current = meta.getHeadCommitSha();
        else if ("baseCommitSha".equals(field)) current = meta.getBaseCommitSha();
        else if ("ciStatus".equals(field)) current = meta.getCiStatus();
        else current = meta.getMergeStateStatus();
        if (value != null && value.isEmpty()) {
            value = null;
        }
        if (current == null ? value == null : current.equals(value)) {
            return changed;
        }
        if ("prUrl".equals(field)) meta.setPrUrl(value);
        else if ("headCommitSha".equals(field)) meta.setHeadCommitSha(value);
        else if ("baseCommitSha".equals(field)) meta.setBaseCommitSha(value);
        else if ("ciStatus".equals(field)) meta.setCiStatus(value);
        else meta.setMergeStateStatus(value);
        return true;
    }

    private static boolean hasAnyMetadata(HarnessCenterCollaborationModels.SubmissionGitMetadata meta) {
        return meta != null && (HarnessCenterSupport.trimToNull(meta.getPrUrl()) != null
                || HarnessCenterSupport.trimToNull(meta.getHeadCommitSha()) != null
                || HarnessCenterSupport.trimToNull(meta.getBaseCommitSha()) != null
                || HarnessCenterSupport.trimToNull(meta.getCiStatus()) != null
                || HarnessCenterSupport.trimToNull(meta.getMergeStateStatus()) != null);
    }

    private static HarnessCenterCollaborationModels.SubmissionGitMetadata readEntity(HarnessCenterSupport support,
                                                                                     String submissionId) {
        HarnessEntityRecord row = support.gateway.incrementalStore().getEntity(
                HarnessCenterProtocolSupport.ENTITY_SUBMISSION_GIT_METADATA, submissionId);
        return HarnessCenterProtocolSupport.decode(row,
                HarnessCenterCollaborationModels.SubmissionGitMetadata.class);
    }

    private static void save(final HarnessCenterSupport support,
                             final AuthPrincipal principal,
                             final SubmissionRecord submission,
                             final HarnessCenterCollaborationModels.SubmissionGitMetadata meta) {
        final long now = System.currentTimeMillis();
        meta.setSubmissionId(submission.getSubmissionId());
        meta.setTaskId(submission.getTaskId());
        meta.setUpdatedAtEpochMs(now);
        meta.setUpdatedBy(principal == null ? null : principal.getPrincipalId());
        final String scopeKey = HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, submission.getTaskId());
        final String actorKey = HarnessCenterProtocolSupport.actorKey(support.gateway, principal);
        support.gateway.incrementalStore().inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                    @Override
                    public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord existing = ctx.getEntity(
                                HarnessCenterProtocolSupport.ENTITY_SUBMISSION_GIT_METADATA,
                                submission.getSubmissionId());
                        long version = existing == null ? 1L : Math.max(1L, existing.getEntityVersion() + 1L);
                        HarnessEntityRecord entity = HarnessCenterProtocolSupport.extensionEntity(
                                ctx, HarnessCenterProtocolSupport.ENTITY_SUBMISSION_GIT_METADATA,
                                submission.getSubmissionId(), version, scopeKey, submission.getTaskId(),
                                submission.getExecutionId(), submission.getSubmissionId(),
                                "CURRENT", now, meta);
                        ctx.upsertEntity(entity);
                        Map<String, Object> eventPayload = new LinkedHashMap<String, Object>();
                        eventPayload.put("submissionId", submission.getSubmissionId());
                        eventPayload.put("taskId", submission.getTaskId());
                        eventPayload.put("scopeKey", scopeKey);
                        eventPayload.put("projectId", HarnessProjectScopeGuard.normalizeProjectId(scopeKey));
                        eventPayload.put("prUrl", meta.getPrUrl());
                        eventPayload.put("headCommitSha", meta.getHeadCommitSha());
                        eventPayload.put("baseCommitSha", meta.getBaseCommitSha());
                        eventPayload.put("ciStatus", meta.getCiStatus());
                        eventPayload.put("mergeStateStatus", meta.getMergeStateStatus());
                        ctx.appendEvent("submission.git_metadata_updated",
                                HarnessCenterProtocolSupport.ENTITY_SUBMISSION_GIT_METADATA,
                                submission.getSubmissionId(), version, actorKey, eventPayload,
                                entity.getPayloadJson(), null);
                        return null;
                    }
                });
    }

    private static Map<String, Object> view(HarnessCenterCollaborationModels.SubmissionGitMetadata meta) {
        Map<String, Object> nested = new LinkedHashMap<String, Object>();
        nested.put("prUrl", meta == null ? null : meta.getPrUrl());
        nested.put("headCommitSha", meta == null ? null : meta.getHeadCommitSha());
        nested.put("baseCommitSha", meta == null ? null : meta.getBaseCommitSha());
        nested.put("ciStatus", meta == null ? null : meta.getCiStatus());
        nested.put("mergeStateStatus", meta == null ? null : meta.getMergeStateStatus());
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.putAll(nested);
        out.put("gitMetadata", nested);
        return out;
    }

    private static Map<String, Object> emptyView() {
        Map<String, Object> nested = new LinkedHashMap<String, Object>();
        for (String field : FIELDS) {
            nested.put(field, null);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>(nested);
        out.put("gitMetadata", nested);
        return out;
    }
}

