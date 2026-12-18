package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessDigests;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.auth.AuthAction;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hub task-package document synchronization handler for {@code task_plan.md},
 * {@code progress.md}, and {@code closeout.md} with optimistic concurrency and
 * bidirectional PUSH/PULL/NO_OP semantics persisted in {@code ai4j_harness_entities}.
 */
final class HarnessCenterTaskDocHandler {

    private final HarnessCenterSupport support;

    HarnessCenterTaskDocHandler(HarnessCenterSupport support) {
        this.support = support;
    }

    ResponseEntity<Map<String, Object>> putTaskDoc(HttpHeaders headers,
                                                   final String taskId,
                                                   final String rawDocName,
                                                   Map<String, Object> body) {
        if (body == null) {
            throw new HarnessValidationException("task document payload is required");
        }
        ZeroCredentialGuard.validatePayload(body);
        final String docName = HarnessCenterProtocolSupport.normalizeDocName(rawDocName);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(body.get("idempotencyKey")));
        final Object rawContent = body.containsKey("content")
                ? body.get("content") : (body.containsKey("markdown") ? body.get("markdown") : body.get("text"));
        if (rawContent == null) {
            throw new HarnessValidationException("task document content is required");
        }
        final String content = String.valueOf(rawContent);
        final String baseSha = HarnessCenterProtocolSupport.firstString(
                body, "expectedSha256", "baseSha256", "baseSha");
        final long baseRevision = HarnessCenterSupport.asLong(
                body.containsKey("expectedRevision") ? body.get("expectedRevision") : body.get("baseRevision"), -1L);
        final String comment = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(body.get("comment")));
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(body.get("tenantId")),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.SUBMIT_TASK, "task_doc", taskId + ":" + docName, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "tasks:doc:" + taskId + ":" + docName, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        TaskDocumentWriteResult writeResult = writeDocument(
                                principal, taskId, docName, content, baseSha, baseRevision, comment, true);
                        out.putAll(writeResult.documentView);
                        out.put("document", writeResult.documentView);
                        out.put("changed", Boolean.valueOf(writeResult.changed));
                        return new HarnessCenterSupport.MutationResult(taskId + ":" + docName, out);
                    }
                });
    }

    Map<String, Object> getTaskDoc(HttpHeaders headers,
                                   Map<String, String> query,
                                   final String taskId,
                                   final String rawDocName) {
        final String docName = HarnessCenterProtocolSupport.normalizeDocName(rawDocName);
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "task_doc", taskId + ":" + docName, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        requireTask(taskId);
                        HarnessCenterCollaborationModels.TaskDocumentState document =
                                loadDocument(taskId, docName);
                        if (document == null) {
                            throw new HarnessValidationException(
                                    HarnessCenterProtocolSupport.ERROR_TASK_DOC_NOT_FOUND,
                                    "task document not found: " + docName + " for task " + taskId);
                        }
                        Map<String, Object> out = documentView(document);
                        out.put("exists", Boolean.TRUE);
                        return out;
                    }
                });
    }

    Map<String, Object> listTaskDocs(HttpHeaders headers, Map<String, String> query, final String taskId) {
        return support.executeAsUser(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterProtocolSupport.query(query, "tenantId"),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.READ_LEDGER, "task_doc", taskId, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                new HarnessCenterSupport.AuthenticatedSupplier<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> execute(AuthPrincipal principal) {
                        requireTask(taskId);
                        List<HarnessCenterCollaborationModels.TaskDocumentState> documents =
                                new ArrayList<HarnessCenterCollaborationModels.TaskDocumentState>();
                        for (HarnessEntityRecord row : support.gateway.incrementalStore()
                                .listEntitiesByTask(HarnessCenterProtocolSupport.ENTITY_TASK_DOC, taskId)) {
                            HarnessCenterCollaborationModels.TaskDocumentState document =
                                    HarnessCenterProtocolSupport.decode(row,
                                            HarnessCenterCollaborationModels.TaskDocumentState.class);
                            if (document != null && taskId.equals(document.getTaskId())) {
                                documents.add(document);
                            }
                        }
                        java.util.Collections.sort(documents,
                                new Comparator<HarnessCenterCollaborationModels.TaskDocumentState>() {
                                    @Override
                                    public int compare(HarnessCenterCollaborationModels.TaskDocumentState left,
                                                       HarnessCenterCollaborationModels.TaskDocumentState right) {
                                        return String.valueOf(left.getDocName())
                                                .compareTo(String.valueOf(right.getDocName()));
                                    }
                                });
                        List<Map<String, Object>> summaries = new ArrayList<Map<String, Object>>();
                        for (HarnessCenterCollaborationModels.TaskDocumentState document : documents) {
                            summaries.add(documentSummary(document));
                        }
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("taskId", taskId);
                        out.put("count", Integer.valueOf(summaries.size()));
                        out.put("documents", summaries);
                        return out;
                    }
                });
    }

    ResponseEntity<Map<String, Object>> syncTaskDoc(HttpHeaders headers,
                                                    final String taskId,
                                                    final String rawDocName,
                                                    Map<String, Object> body) {
        final Map<String, Object> payload = HarnessCenterProtocolSupport.safeBody(body);
        ZeroCredentialGuard.validatePayload(payload);
        final String docName = HarnessCenterProtocolSupport.normalizeDocName(rawDocName);
        final String idempotencyKey = support.requireIdempotencyKey(
                HarnessCenterProtocolSupport.idempotencyHeader(headers),
                HarnessCenterSupport.asString(payload.get("idempotencyKey")));
        final String direction = HarnessCenterProtocolSupport.firstString(payload, "direction", "mode");
        final Object rawContent = payload.containsKey("content")
                ? payload.get("content")
                : (payload.containsKey("localContent") ? payload.get("localContent") : payload.get("markdown"));
        final String baseSha = HarnessCenterProtocolSupport.firstString(
                payload, "baseSha256", "expectedSha256", "baseSha");
        final long baseRevision = HarnessCenterSupport.asLong(
                payload.containsKey("baseRevision") ? payload.get("baseRevision")
                        : payload.get("expectedRevision"), -1L);
        final String comment = HarnessCenterSupport.trimToNull(HarnessCenterSupport.asString(payload.get("comment")));
        return support.executeIdempotentWrite(HarnessCenterProtocolSupport.authorization(headers),
                HarnessCenterSupport.firstNonBlank(
                        HarnessCenterSupport.asString(payload.get("tenantId")),
                        HarnessCenterProtocolSupport.tenantHeader(headers)),
                AuthAction.SUBMIT_TASK, "task_doc", taskId + ":" + docName, null, null,
                new HarnessCenterSupport.ProjectIdResolver() {
                    @Override
                    public String resolve(AuthPrincipal principal) {
                        return HarnessProjectScopeGuard.resolveTaskProjectId(support.gateway, taskId);
                    }
                },
                "tasks:doc:sync:" + taskId + ":" + docName, idempotencyKey,
                new HarnessCenterSupport.IdempotentAction() {
                    @Override
                    public HarnessCenterSupport.MutationResult run(AuthPrincipal principal) {
                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        boolean pullOnly = "PULL".equalsIgnoreCase(String.valueOf(direction))
                                || (direction == null && rawContent == null);
                        if (pullOnly || rawContent == null) {
                            requireTask(taskId);
                            HarnessCenterCollaborationModels.TaskDocumentState current =
                                    loadDocument(taskId, docName);
                            out.put("direction", "PULLED");
                            out.put("exists", Boolean.valueOf(current != null));
                            out.put("document", current == null ? null : documentView(current));
                            if (current != null) {
                                out.putAll(documentView(current));
                            }
                            out.put("changed", Boolean.FALSE);
                            return new HarnessCenterSupport.MutationResult(taskId + ":" + docName, out);
                        }
                        if ("PULL".equalsIgnoreCase(String.valueOf(direction))) {
                            throw new HarnessValidationException(
                                    "direction PULL cannot include local content");
                        }
                        String content = String.valueOf(rawContent);
                        TaskDocumentWriteResult result = writeDocument(
                                principal, taskId, docName, content, baseSha, baseRevision, comment, false);
                        out.put("direction", result.changed ? "PUSHED" : "NO_OP");
                        out.put("changed", Boolean.valueOf(result.changed));
                        out.put("document", result.documentView);
                        out.putAll(result.documentView);
                        return new HarnessCenterSupport.MutationResult(taskId + ":" + docName, out);
                    }
                });
    }

    private TaskDocumentWriteResult writeDocument(final AuthPrincipal principal,
                                                  final String taskId,
                                                  final String docName,
                                                  final String content,
                                                  final String baseSha,
                                                  final long baseRevision,
                                                  final String comment,
                                                  final boolean strictConflict) {
        final TaskRecord task = requireTask(taskId);
        final String sha256 = HarnessDigests.sha256Hex(content);
        final String docKey = taskId + ":" + docName;
        final long now = System.currentTimeMillis();
        final String actorKey = HarnessCenterProtocolSupport.actorKey(support.gateway, principal);
        final TaskDocumentWriteResult result = new TaskDocumentWriteResult();
        support.gateway.incrementalStore().inWriteTransaction(
                new HarnessIncrementalStore.WriteTransactionAction<Void>() {
                    @Override
                    public Void execute(HarnessIncrementalStore.WriteContext ctx) {
                        HarnessEntityRecord existingRow = ctx.getEntity(
                                HarnessCenterProtocolSupport.ENTITY_TASK_DOC, docKey);
                        HarnessCenterCollaborationModels.TaskDocumentState existing =
                                HarnessCenterProtocolSupport.decode(existingRow,
                                        HarnessCenterCollaborationModels.TaskDocumentState.class);
                        if (existing != null) {
                            if (baseSha != null && !baseSha.equals(existing.getSha256())) {
                                throw docConflict(docName, "sha256 mismatch: expected " + baseSha
                                        + " but current is " + existing.getSha256()
                                        + " at revision " + existing.getRevision());
                            }
                            if (baseRevision >= 0L && baseRevision != existing.getRevision()) {
                                throw docConflict(docName, "revision mismatch: expected " + baseRevision
                                        + " but current is " + existing.getRevision());
                            }
                            if (sha256.equals(existing.getSha256()) && content.equals(existing.getContent())) {
                                result.changed = false;
                                result.documentView = documentView(existing);
                                return null;
                            }
                        } else if ((baseSha != null && !baseSha.isEmpty()) || baseRevision > 0L) {
                            throw docConflict(docName, "document does not exist yet but base "
                                    + (baseSha != null ? "sha256 " + baseSha : "revision " + baseRevision)
                                    + " was supplied");
                        }
                        long revision = existing == null ? 1L : existing.getRevision() + 1L;
                        long createdAt = existing == null ? now : existing.getCreatedAtEpochMs();
                        HarnessCenterCollaborationModels.TaskDocumentState state =
                                HarnessCenterCollaborationModels.TaskDocumentState.builder()
                                        .taskId(taskId)
                                        .docName(docName)
                                        .scopeKey(task.getScopeKey())
                                        .content(content)
                                        .sha256(sha256)
                                        .revision(revision)
                                        .updatedBy(principal == null ? null : principal.getPrincipalId())
                                        .createdAtEpochMs(createdAt)
                                        .updatedAtEpochMs(now)
                                        .comment(comment)
                                        .build();
                        HarnessEntityRecord entity = HarnessCenterProtocolSupport.extensionEntity(
                                ctx, HarnessCenterProtocolSupport.ENTITY_TASK_DOC, docKey, revision,
                                task.getScopeKey(), taskId, null, docName, "CURRENT", now, state);
                        ctx.upsertEntity(entity);
                        ctx.appendEvent("task.doc_synced",
                                HarnessCenterProtocolSupport.ENTITY_TASK_DOC, docKey, revision, actorKey,
                                HarnessSupport.mapOf("taskId", taskId,
                                        "docName", docName,
                                        "sha256", sha256,
                                        "revision", Long.valueOf(revision),
                                        "scopeKey", task.getScopeKey(),
                                        "projectId", HarnessProjectScopeGuard.normalizeProjectId(
                                                task.getScopeKey()),
                                        "comment", comment,
                                        "updatedBy", principal == null ? null : principal.getPrincipalId(),
                                        "serverTimeEpochMs", Long.valueOf(now)),
                                entity.getPayloadJson(), null);
                        result.changed = true;
                        result.documentView = documentView(state);
                        return null;
                    }
                });
        return result;
    }

    private TaskRecord requireTask(String taskId) {
        String id = HarnessCenterSupport.trimToNull(taskId);
        if (id == null) {
            throw new HarnessValidationException("taskId is required");
        }
        TaskRecord task = support.gateway.getTask(id);
        if (task == null) {
            throw new HarnessValidationException("TASK_NOT_FOUND", "task not found: " + id);
        }
        return task;
    }

    private HarnessCenterCollaborationModels.TaskDocumentState loadDocument(String taskId, String docName) {
        HarnessEntityRecord row = support.gateway.incrementalStore().getEntity(
                HarnessCenterProtocolSupport.ENTITY_TASK_DOC, taskId + ":" + docName);
        return HarnessCenterProtocolSupport.decode(row,
                HarnessCenterCollaborationModels.TaskDocumentState.class);
    }

    private static HarnessConflictException docConflict(String docName, String detail) {
        return new HarnessConflictException(HarnessCenterProtocolSupport.ERROR_TASK_DOC_CONFLICT,
                "task document '" + docName + "' conflict: " + detail);
    }

    private static Map<String, Object> documentView(
            HarnessCenterCollaborationModels.TaskDocumentState document) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("taskId", document.getTaskId());
        out.put("docName", document.getDocName());
        out.put("docId", document.getTaskId() + ":" + document.getDocName());
        out.put("scopeKey", document.getScopeKey());
        out.put("content", document.getContent());
        out.put("sha256", document.getSha256());
        out.put("revision", Long.valueOf(document.getRevision()));
        out.put("updatedBy", document.getUpdatedBy());
        out.put("createdAtEpochMs", Long.valueOf(document.getCreatedAtEpochMs()));
        out.put("updatedAtEpochMs", Long.valueOf(document.getUpdatedAtEpochMs()));
        out.put("comment", document.getComment());
        return out;
    }

    private static Map<String, Object> documentSummary(
            HarnessCenterCollaborationModels.TaskDocumentState document) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("taskId", document.getTaskId());
        out.put("docName", document.getDocName());
        out.put("docId", document.getTaskId() + ":" + document.getDocName());
        out.put("sha256", document.getSha256());
        out.put("revision", Long.valueOf(document.getRevision()));
        out.put("updatedBy", document.getUpdatedBy());
        out.put("updatedAtEpochMs", Long.valueOf(document.getUpdatedAtEpochMs()));
        return out;
    }

    private static final class TaskDocumentWriteResult {
        boolean changed;
        Map<String, Object> documentView = new LinkedHashMap<String, Object>();
    }
}

