package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.EntityKind;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessRelationSpec;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.RelationType;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapAdvisory;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapReport;
import io.github.lnyocly.ai4j.harness.TaskRecord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Structured Resident CEO to Resident CEO {@code PeerRequest} protocol.
 *
 * <p>Enforces the state machine {@code OPEN -> CLAIMED -> ANSWERED | DONE | REJECTED | PROMOTED},
 * anti-spoofing on the sender actor, worker-to-worker rejection through
 * {@link PeerMessageRoutingGuard}, writer-epoch fenced atomic claim preemption, and atomic
 * promotion to a formal Harness task with a hybrid write-surface overlap guardrail.</p>
 */
public final class PeerRequestService {

    public static final String ERROR_ACTOR_MISMATCH = "PEER_REQUEST_ACTOR_MISMATCH";
    public static final String ERROR_NOT_FOUND = "PEER_REQUEST_NOT_FOUND";
    public static final String ERROR_INVALID_STATE = "PEER_REQUEST_INVALID_STATE";
    public static final String ERROR_ALREADY_CLAIMED = "ALREADY_CLAIMED";
    public static final String ERROR_EPOCH_FENCED = "EPOCH_FENCED";
    public static final String ERROR_INVALID_EPOCH = "PEER_REQUEST_INVALID_EPOCH";
    public static final String ERROR_INVALID_INPUT = "PEER_REQUEST_INVALID_INPUT";
    public static final String ERROR_KIND_NOT_PROMOTABLE = "PEER_REQUEST_KIND_NOT_PROMOTABLE";
    public static final String ERROR_GATEWAY_REQUIRED = "PEER_REQUEST_GATEWAY_REQUIRED";

    private final HarnessCommandGateway gateway;
    private final Map<String, PeerRequestRecord> requests = new ConcurrentHashMap<String, PeerRequestRecord>();
    private final Map<String, String> idempotencyIndex = new ConcurrentHashMap<String, String>();

    public PeerRequestService() {
        this(null);
    }

    public PeerRequestService(HarnessCommandGateway gateway) {
        this.gateway = gateway;
    }

    /** Opens a new structured PeerRequest after anti-spoofing and worker-boundary checks. */
    public PeerRequestRecord open(PeerRequestDraft draft, String authenticatedActorId) {
        if (draft == null) {
            throw invalid("peer request draft is required");
        }
        String actor = HarnessSupport.trimToNull(authenticatedActorId);
        String sender = HarnessSupport.trimToNull(draft.getSenderActorId());
        if (actor == null || sender == null || !actor.equals(sender)) {
            throw new HarnessValidationException(ERROR_ACTOR_MISMATCH,
                    "authenticated actor '" + actor + "' does not match declared senderActorId '" + sender + "'");
        }
        String recipient = HarnessSupport.trimToNull(draft.getRecipientActorId());
        if (recipient == null || recipient.equals(sender)) {
            throw invalid("recipientActorId must be a distinct non-blank actor");
        }
        PeerMessageRoutingGuard.assertSendAllowed(sender, recipient);
        if (draft.getKind() == null) {
            throw invalid("kind is required");
        }
        String requestedAction = HarnessSupport.trimToNull(draft.getRequestedAction());
        if (requestedAction == null) {
            throw invalid("requestedAction is required");
        }
        String idempotencyKey = HarnessSupport.trimToNull(draft.getIdempotencyKey());
        if (idempotencyKey != null) {
            String existingId = idempotencyIndex.get(idempotencyKey);
            if (existingId != null) {
                PeerRequestRecord existing = requests.get(existingId);
                if (existing != null) {
                    return copy(existing);
                }
            }
        }
        long now = System.currentTimeMillis();
        PeerRequestRecord record = PeerRequestRecord.builder()
                .requestId("peer-req-" + UUID.randomUUID().toString())
                .scopeKey(HarnessSupport.trimToNull(draft.getScopeKey()))
                .kind(draft.getKind())
                .status(PeerRequestStatus.OPEN)
                .senderActorId(sender)
                .senderProjectId(HarnessSupport.trimToNull(draft.getSenderProjectId()))
                .senderPersonId(HarnessSupport.trimToNull(draft.getSenderPersonId()))
                .recipientActorId(recipient)
                .recipientProjectId(HarnessSupport.trimToNull(draft.getRecipientProjectId()))
                .recipientPersonId(HarnessSupport.trimToNull(draft.getRecipientPersonId()))
                .title(HarnessSupport.trimToNull(draft.getTitle()))
                .body(draft.getBody())
                .requestedAction(requestedAction)
                .idempotencyKey(idempotencyKey)
                .metadata(draft.getMetadata() == null
                        ? new LinkedHashMap<String, Object>()
                        : new LinkedHashMap<String, Object>(draft.getMetadata()))
                .createdAtEpochMs(now)
                .updatedAtEpochMs(now)
                .build();
        requests.put(record.getRequestId(), record);
        if (idempotencyKey != null) {
            idempotencyIndex.put(idempotencyKey, record.getRequestId());
        }
        return copy(record);
    }

    public PeerRequestRecord get(String requestId) {
        PeerRequestRecord record = requests.get(requireId(requestId));
        return record == null ? null : copy(record);
    }

    public List<PeerRequestRecord> list() {
        List<PeerRequestRecord> out = new ArrayList<PeerRequestRecord>();
        for (PeerRequestRecord record : requests.values()) {
            out.add(copy(record));
        }
        return out;
    }

    /**
     * Atomically claims an {@code OPEN} request. The first claimer wins; a concurrent second
     * claimer fails with {@link #ERROR_ALREADY_CLAIMED} or {@link #ERROR_EPOCH_FENCED}.
     */
    public PeerRequestRecord claim(String requestId, String claimerActorId, long writerEpoch) {
        PeerRequestRecord record = requireRecord(requestId);
        String claimer = HarnessSupport.trimToNull(claimerActorId);
        if (claimer == null) {
            throw invalid("claimerActorId is required");
        }
        if (PeerMessageRoutingGuard.isWorkerActor(claimer)) {
            throw new HarnessValidationException(PeerMessageRoutingGuard.ERROR_WORKER_PEER_FORBIDDEN,
                    "worker actor '" + claimer + "' cannot claim a structured PeerRequest");
        }
        if (writerEpoch <= 0L) {
            throw new HarnessValidationException(ERROR_INVALID_EPOCH,
                    "writerEpoch must be positive to claim a PeerRequest");
        }
        synchronized (record) {
            if (record.getStatus() == PeerRequestStatus.CLAIMED) {
                if (writerEpoch < record.getWriterEpoch()) {
                    throw new HarnessConflictException(ERROR_EPOCH_FENCED,
                            "claim by '" + claimer + "' fenced by writerEpoch " + record.getWriterEpoch());
                }
                throw new HarnessConflictException(ERROR_ALREADY_CLAIMED,
                        "peer request " + record.getRequestId() + " already claimed by " + record.getClaimerActorId());
            }
            if (record.getStatus() != PeerRequestStatus.OPEN) {
                throw new HarnessValidationException(ERROR_INVALID_STATE,
                        "cannot claim peer request in status " + record.getStatus());
            }
            long now = System.currentTimeMillis();
            record.setStatus(PeerRequestStatus.CLAIMED);
            record.setClaimerActorId(claimer);
            record.setClaimedAtEpochMs(Long.valueOf(now));
            record.setWriterEpoch(writerEpoch);
            record.setUpdatedAtEpochMs(now);
            record.setVersion(record.getVersion() + 1L);
            return copy(record);
        }
    }

    public PeerRequestRecord answer(String requestId, String actorId, String answerText) {
        PeerRequestRecord record = requireRecord(requestId);
        String actor = requireActor(actorId);
        String text = HarnessSupport.trimToNull(answerText);
        if (text == null) {
            throw invalid("answer text is required");
        }
        synchronized (record) {
            requireClaimerTransition(record, actor, PeerRequestStatus.ANSWERED);
            long now = System.currentTimeMillis();
            record.setStatus(PeerRequestStatus.ANSWERED);
            record.setAnswer(text);
            record.setUpdatedAtEpochMs(now);
            record.setVersion(record.getVersion() + 1L);
            return copy(record);
        }
    }

    public PeerRequestRecord complete(String requestId, String actorId, String resultSummary) {
        PeerRequestRecord record = requireRecord(requestId);
        String actor = requireActor(actorId);
        synchronized (record) {
            requireClaimerTransition(record, actor, PeerRequestStatus.DONE);
            long now = System.currentTimeMillis();
            record.setStatus(PeerRequestStatus.DONE);
            record.setResultSummary(HarnessSupport.trimToNull(resultSummary));
            record.setUpdatedAtEpochMs(now);
            record.setVersion(record.getVersion() + 1L);
            return copy(record);
        }
    }

    public PeerRequestRecord reject(String requestId, String actorId, String reason) {
        PeerRequestRecord record = requireRecord(requestId);
        String actor = requireActor(actorId);
        synchronized (record) {
            if (record.getStatus() != PeerRequestStatus.OPEN
                    && record.getStatus() != PeerRequestStatus.CLAIMED) {
                throw new HarnessValidationException(ERROR_INVALID_STATE,
                        "cannot reject peer request in status " + record.getStatus());
            }
            if (!actor.equals(record.getSenderActorId())
                    && !actor.equals(record.getRecipientActorId())
                    && !actor.equals(record.getClaimerActorId())) {
                throw new HarnessValidationException(ERROR_ACTOR_MISMATCH,
                        "actor '" + actor + "' is not a participant of peer request " + record.getRequestId());
            }
            long now = System.currentTimeMillis();
            record.setStatus(PeerRequestStatus.REJECTED);
            record.setRejectedReason(HarnessSupport.trimToNull(reason));
            record.setUpdatedAtEpochMs(now);
            record.setVersion(record.getVersion() + 1L);
            return copy(record);
        }
    }

    /**
     * Atomically promotes a claimed {@code DELEGATE} request into a formal Harness task.
     *
     * <p>Hybrid write-surface overlap guardrail: when high-confidence overlap is found against
     * active tasks, either {@code DEPENDS_ON} relations are auto-added (when
     * {@code autoAddDependsOn} is true) or blind auto-dispatch is blocked and the request is
     * routed to a {@code PENDING_APPROVAL} proposal.</p>
     */
    public PeerRequestPromotionResult promoteToTask(String requestId,
                                                    String actorId,
                                                    HarnessTaskSpec taskSpec,
                                                    boolean autoAddDependsOn) {
        PeerRequestRecord record = requireRecord(requestId);
        String actor = requireActor(actorId);
        if (gateway == null) {
            throw new HarnessValidationException(ERROR_GATEWAY_REQUIRED,
                    "HarnessCommandGateway is required to promote a PeerRequest into a Task");
        }
        if (taskSpec == null) {
            throw invalid("taskSpec is required");
        }
        synchronized (record) {
            requireClaimerTransition(record, actor, PeerRequestStatus.PROMOTED);
            if (record.getKind() != PeerRequestKind.DELEGATE) {
                throw new HarnessValidationException(ERROR_KIND_NOT_PROMOTABLE,
                        "only DELEGATE PeerRequests can be promoted to a task, got " + record.getKind());
            }
            String scopeKey = HarnessSupport.trimToNull(taskSpec.getScopeKey());
            if (scopeKey == null) {
                scopeKey = record.getScopeKey();
            }
            SurfaceOverlapReport report = gateway.previewCreateTaskOverlaps(
                    scopeKey, taskSpec.getTitle(), taskSpec.getGoal(), taskSpec.getPlan(),
                    taskSpec.getParentTaskId(), null);
            List<SurfaceOverlapAdvisory> high = highConfidenceOverlaps(report);
            if (!high.isEmpty() && !autoAddDependsOn) {
                return PeerRequestPromotionResult.builder()
                        .outcome(PeerRequestPromotionResult.OUTCOME_PENDING_APPROVAL)
                        .requestId(record.getRequestId())
                        .highConfidenceOverlaps(high)
                        .message("high-confidence write-surface overlap requires human approval before dispatch")
                        .build();
            }
            HarnessTaskSpec effectiveSpec = withRequestMetadata(taskSpec, record, scopeKey);
            HarnessActor taskActor = HarnessActor.agent(actor);
            TaskRecord created = gateway.createTask(effectiveSpec, taskActor);
            List<String> dependsOn = new ArrayList<String>();
            if (!high.isEmpty()) {
                Set<String> targets = new LinkedHashSet<String>();
                for (SurfaceOverlapAdvisory advisory : high) {
                    String target = HarnessSupport.trimToNull(advisory.getTargetTaskId());
                    if (target != null && !target.equals(created.getTaskId())) {
                        targets.add(target);
                    }
                }
                for (String target : targets) {
                    gateway.addRelation(HarnessRelationSpec.builder()
                            .type(RelationType.DEPENDS_ON)
                            .scopeKey(scopeKey)
                            .fromKind(EntityKind.TASK)
                            .fromId(created.getTaskId())
                            .toKind(EntityKind.TASK)
                            .toId(target)
                            .build(), taskActor);
                    dependsOn.add(target);
                }
            }
            long now = System.currentTimeMillis();
            record.setStatus(PeerRequestStatus.PROMOTED);
            record.setPromotedTaskId(created.getTaskId());
            record.setDependsOnTaskIds(dependsOn);
            record.setUpdatedAtEpochMs(now);
            record.setVersion(record.getVersion() + 1L);
            return PeerRequestPromotionResult.builder()
                    .outcome(PeerRequestPromotionResult.OUTCOME_PROMOTED)
                    .requestId(record.getRequestId())
                    .promotedTaskId(created.getTaskId())
                    .dependsOnTaskIds(dependsOn)
                    .highConfidenceOverlaps(high)
                    .message(dependsOn.isEmpty()
                            ? "promoted to task " + created.getTaskId()
                            : "promoted to task " + created.getTaskId() + " with auto dependencies " + dependsOn)
                    .build();
        }
    }

    private static List<SurfaceOverlapAdvisory> highConfidenceOverlaps(SurfaceOverlapReport report) {
        if (report == null || report.getOverlaps() == null || report.getOverlaps().isEmpty()) {
            return Collections.emptyList();
        }
        List<SurfaceOverlapAdvisory> out = new ArrayList<SurfaceOverlapAdvisory>();
        for (SurfaceOverlapAdvisory advisory : report.getOverlaps()) {
            if (advisory != null
                    && SurfaceOverlapAdvisory.CONFIDENCE_HIGH.equals(advisory.getConfidence())
                    && HarnessSupport.trimToNull(advisory.getTargetTaskId()) != null) {
                out.add(advisory);
            }
        }
        return out;
    }

    private static HarnessTaskSpec withRequestMetadata(HarnessTaskSpec spec,
                                                       PeerRequestRecord record,
                                                       String scopeKey) {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (spec.getMetadata() != null) {
            metadata.putAll(spec.getMetadata());
        }
        metadata.put("peerRequestId", record.getRequestId());
        metadata.put("peerRequestSender", record.getSenderActorId());
        metadata.put("peerRequestKind", record.getKind().name());
        String idempotencyKey = HarnessSupport.trimToNull(spec.getIdempotencyKey());
        if (idempotencyKey == null) {
            idempotencyKey = "peer-request:" + record.getRequestId();
        }
        return spec.toBuilder()
                .scopeKey(scopeKey)
                .idempotencyKey(idempotencyKey)
                .metadata(metadata)
                .build();
    }

    private static void requireClaimerTransition(PeerRequestRecord record,
                                                 String actor,
                                                 PeerRequestStatus target) {
        if (record.getStatus() != PeerRequestStatus.CLAIMED) {
            throw new HarnessValidationException(ERROR_INVALID_STATE,
                    "cannot transition peer request from " + record.getStatus() + " to " + target);
        }
        if (!actor.equals(record.getClaimerActorId())) {
            throw new HarnessValidationException(ERROR_ACTOR_MISMATCH,
                    "actor '" + actor + "' is not the claimer of peer request " + record.getRequestId());
        }
    }

    private PeerRequestRecord requireRecord(String requestId) {
        PeerRequestRecord record = requests.get(requireId(requestId));
        if (record == null) {
            throw new HarnessValidationException(ERROR_NOT_FOUND,
                    "peer request '" + requestId + "' was not found");
        }
        return record;
    }

    private static String requireId(String requestId) {
        String id = HarnessSupport.trimToNull(requestId);
        if (id == null) {
            throw invalid("requestId is required");
        }
        return id;
    }

    private static String requireActor(String actorId) {
        String actor = HarnessSupport.trimToNull(actorId);
        if (actor == null) {
            throw invalid("actorId is required");
        }
        return actor;
    }

    private static PeerRequestRecord copy(PeerRequestRecord record) {
        PeerRequestRecord copy = record.toBuilder()
                .dependsOnTaskIds(record.getDependsOnTaskIds() == null
                        ? new ArrayList<String>()
                        : new ArrayList<String>(record.getDependsOnTaskIds()))
                .metadata(record.getMetadata() == null
                        ? new LinkedHashMap<String, Object>()
                        : new LinkedHashMap<String, Object>(record.getMetadata()))
                .build();
        return copy;
    }

    private static HarnessValidationException invalid(String message) {
        return new HarnessValidationException(ERROR_INVALID_INPUT, message);
    }
}
