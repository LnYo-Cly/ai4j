package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.CheckpointRecord;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessEntityIndex;
import io.github.lnyocly.ai4j.harness.HarnessEntityRecord;
import io.github.lnyocly.ai4j.harness.HarnessIncrementalStore;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.LeaseRecord;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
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
 * Atomic peer continuation service coordinating {@link ContinuationPacketRecord}
 * checkpointing, peer-to-peer handoff, lease-transferring handoff acceptance, and
 * human-confirmed force takeover with monotonic {@code stewardshipEpoch} fencing.
 */
public class PeerContinuationService {

    public static final String ERROR_STEWARDSHIP_EPOCH_FENCED = "STEWARDSHIP_EPOCH_FENCED";
    public static final String ERROR_STEWARD_OWNERSHIP_REQUIRED = "STEWARD_OWNERSHIP_REQUIRED";
    public static final String ERROR_HUMAN_CONFIRMATION_REQUIRED = "HUMAN_CONFIRMATION_REQUIRED";
    public static final String ERROR_OFFLINE_THRESHOLD_NOT_MET = "OFFLINE_THRESHOLD_NOT_MET";
    public static final String ERROR_PACKET_NOT_PENDING = "CONTINUATION_PACKET_NOT_PENDING";
    public static final long DEFAULT_LEASE_DURATION_MILLIS = 60_000L;
    public static final long DEFAULT_OFFLINE_TAKEOVER_THRESHOLD_MILLIS = 15L * 60L * 1000L;

    private final HarnessIncrementalStore incrementalStore;
    private final HarnessActor defaultActor;
    private final long offlineTakeoverThresholdMillis;

    public PeerContinuationService(HarnessCommandGateway gateway) {
        this(gateway, DEFAULT_OFFLINE_TAKEOVER_THRESHOLD_MILLIS);
    }

    public PeerContinuationService(HarnessCommandGateway gateway, long offlineTakeoverThresholdMillis) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.incrementalStore = gateway.incrementalStore();
        this.defaultActor = gateway.getDefaultActor();
        this.offlineTakeoverThresholdMillis = offlineTakeoverThresholdMillis > 0L
                ? offlineTakeoverThresholdMillis : DEFAULT_OFFLINE_TAKEOVER_THRESHOLD_MILLIS;
    }

    public PeerContinuationService(HarnessIncrementalStore incrementalStore, HarnessActor defaultActor) {
        this(incrementalStore, defaultActor, DEFAULT_OFFLINE_TAKEOVER_THRESHOLD_MILLIS);
    }

    public PeerContinuationService(HarnessIncrementalStore incrementalStore,
                                   HarnessActor defaultActor,
                                   long offlineTakeoverThresholdMillis) {
        if (incrementalStore == null) {
            throw new IllegalArgumentException("HarnessIncrementalStore is required");
        }
        this.incrementalStore = incrementalStore;
        this.defaultActor = HarnessSupport.normalizeActor(defaultActor, HarnessActor.agent("harness-peer"));
        this.offlineTakeoverThresholdMillis = offlineTakeoverThresholdMillis > 0L
                ? offlineTakeoverThresholdMillis : DEFAULT_OFFLINE_TAKEOVER_THRESHOLD_MILLIS;
    }

    /** Records an epoch-fenced continuation checkpoint bundling WIP commit, bundle path, and receipt refs. */
    public ContinuationPacketRecord checkpoint(final CheckpointRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("continuation checkpoint request is required");
        }
        final String executionId = HarnessSupport.requireText(request.getExecutionId(), "executionId");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(ctx -> {
            ExecutionRecord exec = requireActiveExecution(ctx, executionId);
            ContinuationPacketRecord latest = findLatestPacket(ctx, executionId);
            assertCurrentSteward(exec, latest, effectiveActor, "checkpoint");
            long currentEpoch = latest == null ? 0L : latest.getStewardshipEpoch();
            assertExpectedEpoch(request.getExpectedStewardshipEpoch(), currentEpoch, executionId);

            long now = HarnessSupport.now();
            long nextEpoch = currentEpoch == 0L ? 1L : currentEpoch;
            String checkpointId = HarnessSupport.trimToNull(request.getCheckpointId());
            if (checkpointId == null) {
                checkpointId = HarnessSupport.valueOrGenerated(null, "cp_cont_");
                Map<String, Object> cpState = new LinkedHashMap<String, Object>();
                cpState.put("wipCommitSha", HarnessSupport.trimToNull(request.getWipCommitSha()));
                cpState.put("bundlePath", HarnessSupport.trimToNull(request.getBundlePath()));
                cpState.put("stewardshipEpoch", Long.valueOf(nextEpoch));
                cpState.put("receiptRefs", HarnessSupport.copyList(request.getReceiptRefs()));
                CheckpointRecord cp = CheckpointRecord.builder()
                        .checkpointId(checkpointId)
                        .executionId(executionId)
                        .taskId(exec.getTaskId())
                        .sessionId(exec.getSessionId())
                        .summary(HarnessSupport.trimToNull(request.getSummary()) != null
                                ? request.getSummary().trim() : "continuation checkpoint")
                        .state(cpState)
                        .createdAtEpochMs(now)
                        .build();
                ctx.insertEntity(HarnessEntityIndex.fromCheckpoint(ctx.getTenantId(), ctx.getHarnessId(), cp));
            }

            String packetId = HarnessSupport.valueOrGenerated(request.getPacketId(), "cpkt_");
            ContinuationPacketRecord packet = ContinuationPacketRecord.builder()
                    .packetId(packetId)
                    .scopeKey(exec.getScopeKey())
                    .taskId(exec.getTaskId())
                    .executionId(executionId)
                    .checkpointId(checkpointId)
                    .previousPacketId(latest == null ? null : latest.getPacketId())
                    .stewardshipEpoch(nextEpoch)
                    .status(ContinuationPacketRecord.Status.CHECKPOINTED)
                    .fromActor(HarnessSupport.copyActor(effectiveActor))
                    .stewardActor(HarnessSupport.copyActor(effectiveActor))
                    .fromNodeId(HarnessSupport.trimToNull(request.getNodeId()) != null
                            ? request.getNodeId().trim() : exec.getAssignedNodeId())
                    .workerId(exec.getWorkerId())
                    .leaseId(exec.getLeaseId())
                    .fencingToken(exec.getFencingToken())
                    .branchName(HarnessSupport.trimToNull(request.getBranchName()))
                    .baseCommitSha(HarnessSupport.trimToNull(request.getBaseCommitSha()))
                    .wipCommitSha(HarnessSupport.trimToNull(request.getWipCommitSha()))
                    .bundlePath(HarnessSupport.trimToNull(request.getBundlePath()))
                    .summary(request.getSummary())
                    .receiptRefs(HarnessSupport.copyList(request.getReceiptRefs()))
                    .evidenceIds(HarnessSupport.copyList(request.getEvidenceIds()))
                    .artifactIds(HarnessSupport.copyList(request.getArtifactIds()))
                    .metadata(HarnessSupport.copyMap(request.getMetadata()))
                    .createdAtEpochMs(now)
                    .updatedAtEpochMs(now)
                    .version(1L)
                    .build();
            packet.setPacketDigest(packet.computeCanonicalDigest());

            HarnessEntityRecord entity = toEntity(ctx, packet);
            ctx.insertEntity(entity);
            ctx.appendEvent("continuation.checkpointed", HarnessEntityIndex.TYPE_CONTINUATION_PACKET,
                    packetId, 1L, HarnessSupport.actorKey(effectiveActor, defaultActor),
                    HarnessSupport.mapOf("executionId", executionId, "taskId", exec.getTaskId(),
                            "stewardshipEpoch", Long.valueOf(nextEpoch),
                            "wipCommitSha", packet.getWipCommitSha(),
                            "packetDigest", packet.getPacketDigest()),
                    entity.getPayloadJson(), null);
            return packet.copy();
        });
    }

    /** Creates an atomic peer handoff packet, advancing stewardshipEpoch and superseding prior pending handoffs. */
    public ContinuationPacketRecord handoff(final HandoffRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("continuation handoff request is required");
        }
        final String executionId = HarnessSupport.requireText(request.getExecutionId(), "executionId");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (HarnessSupport.trimToNull(request.getWipCommitSha()) == null
                && HarnessSupport.trimToNull(request.getBundlePath()) == null
                && HarnessSupport.trimToNull(request.getSummary()) == null) {
            throw new HarnessValidationException("handoff requires wipCommitSha, bundlePath, or summary");
        }
        return incrementalStore.inWriteTransaction(ctx -> {
            ExecutionRecord exec = requireActiveExecution(ctx, executionId);
            ContinuationPacketRecord latest = findLatestPacket(ctx, executionId);
            assertCurrentSteward(exec, latest, effectiveActor, "handoff");
            long currentEpoch = latest == null ? 0L : latest.getStewardshipEpoch();
            assertExpectedEpoch(request.getExpectedStewardshipEpoch(), currentEpoch, executionId);

            long now = HarnessSupport.now();
            supersedePendingPackets(ctx, executionId, now, effectiveActor);

            long nextEpoch = currentEpoch + 1L;
            String packetId = HarnessSupport.valueOrGenerated(request.getPacketId(), "cpkt_");
            ContinuationPacketRecord.WorktreeMaterializationSpec wtSpec = request.getMaterializeWorktree() == null
                    ? null : request.getMaterializeWorktree().copy();
            if (wtSpec != null) {
                if (HarnessSupport.trimToNull(wtSpec.getWipCommitSha()) == null) {
                    wtSpec.setWipCommitSha(HarnessSupport.trimToNull(request.getWipCommitSha()));
                }
                if (HarnessSupport.trimToNull(wtSpec.getBaseCommitSha()) == null) {
                    wtSpec.setBaseCommitSha(HarnessSupport.trimToNull(request.getBaseCommitSha()));
                }
                if (HarnessSupport.trimToNull(wtSpec.getSourceBundlePath()) == null) {
                    wtSpec.setSourceBundlePath(HarnessSupport.trimToNull(request.getBundlePath()));
                }
                if (HarnessSupport.trimToNull(wtSpec.getBranchName()) == null) {
                    wtSpec.setBranchName(HarnessSupport.trimToNull(request.getBranchName()));
                }
            }
            ContinuationPacketRecord packet = ContinuationPacketRecord.builder()
                    .packetId(packetId)
                    .scopeKey(exec.getScopeKey())
                    .taskId(exec.getTaskId())
                    .executionId(executionId)
                    .checkpointId(HarnessSupport.trimToNull(request.getCheckpointId()) != null
                            ? request.getCheckpointId().trim() : exec.getCheckpointId())
                    .previousPacketId(latest == null ? null : latest.getPacketId())
                    .stewardshipEpoch(nextEpoch)
                    .status(ContinuationPacketRecord.Status.HANDOFF_PENDING)
                    .fromActor(HarnessSupport.copyActor(effectiveActor))
                    .toActor(request.getToActor() == null ? null : HarnessSupport.copyActor(request.getToActor()))
                    .stewardActor(HarnessSupport.copyActor(effectiveActor))
                    .fromNodeId(HarnessSupport.trimToNull(request.getFromNodeId()) != null
                            ? request.getFromNodeId().trim() : exec.getAssignedNodeId())
                    .toNodeId(HarnessSupport.trimToNull(request.getToNodeId()))
                    .workerId(exec.getWorkerId())
                    .leaseId(exec.getLeaseId())
                    .fencingToken(exec.getFencingToken())
                    .branchName(HarnessSupport.trimToNull(request.getBranchName()))
                    .baseCommitSha(HarnessSupport.trimToNull(request.getBaseCommitSha()))
                    .wipCommitSha(HarnessSupport.trimToNull(request.getWipCommitSha()))
                    .bundlePath(HarnessSupport.trimToNull(request.getBundlePath()))
                    .materializeWorktree(wtSpec)
                    .summary(request.getSummary())
                    .reason(request.getReason())
                    .receiptRefs(HarnessSupport.copyList(request.getReceiptRefs()))
                    .evidenceIds(HarnessSupport.copyList(request.getEvidenceIds()))
                    .artifactIds(HarnessSupport.copyList(request.getArtifactIds()))
                    .metadata(HarnessSupport.copyMap(request.getMetadata()))
                    .createdAtEpochMs(now)
                    .updatedAtEpochMs(now)
                    .version(1L)
                    .build();
            packet.setPacketDigest(packet.computeCanonicalDigest());

            HarnessEntityRecord entity = toEntity(ctx, packet);
            ctx.insertEntity(entity);
            ctx.appendEvent("continuation.handoff_created", HarnessEntityIndex.TYPE_CONTINUATION_PACKET,
                    packetId, 1L, HarnessSupport.actorKey(effectiveActor, defaultActor),
                    HarnessSupport.mapOf("executionId", executionId, "taskId", exec.getTaskId(),
                            "stewardshipEpoch", Long.valueOf(nextEpoch),
                            "toNodeId", packet.getToNodeId(),
                            "wipCommitSha", packet.getWipCommitSha(),
                            "packetDigest", packet.getPacketDigest()),
                    entity.getPayloadJson(), null);
            return packet.copy();
        });
    }

    /**
     * Atomically accepts a pending handoff packet: validates {@code stewardshipEpoch},
     * releases old leases, mints a fresh fenced lease for the receiving peer, advances
     * {@code stewardshipEpoch}, and attaches optional worktree materialization details.
     */
    public ContinuationPacketRecord acceptHandoff(final AcceptHandoffRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("accept handoff request is required");
        }
        final String packetId = HarnessSupport.requireText(request.getPacketId(), "packetId");
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        return incrementalStore.inWriteTransaction(ctx -> {
            HarnessEntityRecord packetRow = ctx.getEntity(HarnessEntityIndex.TYPE_CONTINUATION_PACKET, packetId);
            ContinuationPacketRecord packet = packetRow == null
                    ? null : packetRow.decode(ContinuationPacketRecord.class);
            if (packet == null) {
                throw new HarnessValidationException("continuation packet not found: " + packetId);
            }
            if (packet.getStatus() != ContinuationPacketRecord.Status.HANDOFF_PENDING) {
                throw new HarnessConflictException(ERROR_PACKET_NOT_PENDING,
                        "continuation packet is not HANDOFF_PENDING (" + packet.getStatus() + "): " + packetId);
            }
            long currentEpoch = currentEpochInCtx(ctx, packet.getExecutionId());
            if (packet.getStewardshipEpoch() != currentEpoch) {
                throw new HarnessConflictException(ERROR_STEWARDSHIP_EPOCH_FENCED,
                        "stale handoff packet epoch " + packet.getStewardshipEpoch()
                                + " fenced by current stewardshipEpoch " + currentEpoch);
            }
            if (request.getExpectedStewardshipEpoch() != null
                    && request.getExpectedStewardshipEpoch().longValue() != packet.getStewardshipEpoch()) {
                throw new HarnessConflictException(ERROR_STEWARDSHIP_EPOCH_FENCED,
                        "expected stewardshipEpoch " + request.getExpectedStewardshipEpoch()
                                + " does not match packet epoch " + packet.getStewardshipEpoch());
            }
            if (packet.getToActor() != null && packet.getToActor().getId() != null
                    && !packet.getToActor().getId().equals(effectiveActor.getId())
                    && !effectiveActor.isHumanOrOwner()) {
                throw new HarnessValidationException("handoff packet is restricted to target actor: "
                        + packet.getToActor().getId());
            }
            String targetNodeId = HarnessSupport.trimToNull(request.getTargetNodeId());
            if (packet.getToNodeId() != null && targetNodeId != null && !packet.getToNodeId().equals(targetNodeId)) {
                throw new HarnessConflictException("handoff packet is pinned to target node: " + packet.getToNodeId());
            }
            String effectiveNodeId = targetNodeId != null ? targetNodeId : packet.getToNodeId();
            String newWorkerId = HarnessSupport.trimToNull(request.getWorkerId()) != null
                    ? request.getWorkerId().trim() : effectiveActor.getId();
            long leaseDuration = request.getLeaseDurationMillis() > 0L
                    ? request.getLeaseDurationMillis() : DEFAULT_LEASE_DURATION_MILLIS;

            long now = HarnessSupport.now();
            LeaseRecord newLease = transferExecutionLease(ctx, packet.getExecutionId(),
                    newWorkerId, effectiveNodeId, leaseDuration, now);

            long nextEpoch = packet.getStewardshipEpoch() + 1L;
            packet.setStatus(ContinuationPacketRecord.Status.ACCEPTED);
            packet.setStewardshipEpoch(nextEpoch);
            packet.setStewardActor(HarnessSupport.copyActor(effectiveActor));
            packet.setToActor(HarnessSupport.copyActor(effectiveActor));
            packet.setToNodeId(effectiveNodeId);
            packet.setWorkerId(newWorkerId);
            packet.setLeaseId(newLease.getLeaseId());
            packet.setFencingToken(newLease.getFencingToken());
            packet.setAcceptedAtEpochMs(now);
            packet.setUpdatedAtEpochMs(now);
            if (request.getMaterializeWorktree() != null) {
                ContinuationPacketRecord.WorktreeMaterializationSpec spec = request.getMaterializeWorktree().copy();
                if (HarnessSupport.trimToNull(spec.getWipCommitSha()) == null) {
                    spec.setWipCommitSha(packet.getWipCommitSha());
                }
                if (HarnessSupport.trimToNull(spec.getSourceBundlePath()) == null) {
                    spec.setSourceBundlePath(packet.getBundlePath());
                }
                if (HarnessSupport.trimToNull(spec.getBranchName()) == null) {
                    spec.setBranchName(packet.getBranchName());
                }
                packet.setMaterializeWorktree(spec);
            }
            packet.setVersion(Math.max(1L, packet.getVersion()) + 1L);
            packet.setPacketDigest(packet.computeCanonicalDigest());

            HarnessEntityRecord updated = toEntity(ctx, packet);
            updated.setEntityVersion(Math.max(packet.getVersion(), packetRow.getEntityVersion() + 1L));
            ctx.updateEntityOptimistic(updated, packetRow.getEntityVersion());
            ctx.appendEvent("continuation.handoff_accepted", HarnessEntityIndex.TYPE_CONTINUATION_PACKET,
                    packetId, updated.getEntityVersion(), HarnessSupport.actorKey(effectiveActor, defaultActor),
                    HarnessSupport.mapOf("executionId", packet.getExecutionId(),
                            "stewardshipEpoch", Long.valueOf(nextEpoch),
                            "workerId", newWorkerId,
                            "leaseId", newLease.getLeaseId(),
                            "fencingToken", Long.valueOf(newLease.getFencingToken()),
                            "materializeWorktree", Boolean.valueOf(packet.getMaterializeWorktree() != null
                                    && packet.getMaterializeWorktree().isEnabled())),
                    updated.getPayloadJson(), null);
            return packet.copy();
        });
    }

    /**
     * Forces emergency stewardship takeover of an execution. Strictly requires a verified
     * human/owner principal with explicit {@code humanConfirmed=true} plus {@code stewardshipEpoch}
     * fencing so zombie peers or autonomous agents can never seize stewardship unilaterally.
     */
    public ContinuationPacketRecord forceTakeover(final ForceTakeoverRequest request, HarnessActor actor) {
        if (request == null) {
            throw new HarnessValidationException("force takeover request is required");
        }
        final HarnessActor effectiveActor = HarnessSupport.normalizeActor(actor, defaultActor);
        if (!effectiveActor.isHumanOrOwner()) {
            throw new HarnessValidationException(ERROR_HUMAN_CONFIRMATION_REQUIRED,
                    "forceTakeover requires a human or owner principal; rejected "
                            + effectiveActor.resolveKind().wireValue() + ":" + effectiveActor.getId());
        }
        if (!request.isHumanConfirmed()) {
            throw new HarnessValidationException(ERROR_HUMAN_CONFIRMATION_REQUIRED,
                    "forceTakeover requires explicit humanConfirmed=true confirmation");
        }
        final String executionId = HarnessSupport.requireText(request.getExecutionId(), "executionId");
        final String reason = HarnessSupport.requireText(request.getReason(), "takeover reason");
        return incrementalStore.inWriteTransaction(ctx -> {
            ExecutionRecord exec = requireActiveExecution(ctx, executionId);
            long now = HarnessSupport.now();
            if (request.isEnforceOfflineThreshold()) {
                assertOfflineThresholdMet(exec, now, executionId);
            }
            ContinuationPacketRecord latest = findLatestPacket(ctx, executionId);
            long currentEpoch = latest == null ? 0L : latest.getStewardshipEpoch();
            assertExpectedEpoch(request.getExpectedStewardshipEpoch(), currentEpoch, executionId);

            supersedePendingPackets(ctx, executionId, now, effectiveActor);

            HarnessActor targetSteward = request.getNewStewardActor() != null
                    ? HarnessSupport.copyActor(request.getNewStewardActor())
                    : HarnessSupport.copyActor(effectiveActor);
            String newWorkerId = HarnessSupport.trimToNull(request.getNewWorkerId()) != null
                    ? request.getNewWorkerId().trim() : targetSteward.getId();
            String targetNodeId = HarnessSupport.trimToNull(request.getTargetNodeId());
            long leaseDuration = request.getLeaseDurationMillis() > 0L
                    ? request.getLeaseDurationMillis() : DEFAULT_LEASE_DURATION_MILLIS;

            LeaseRecord newLease = transferExecutionLease(ctx, executionId,
                    newWorkerId, targetNodeId, leaseDuration, now);
            long nextEpoch = currentEpoch + 1L;
            String packetId = HarnessSupport.valueOrGenerated(request.getPacketId(), "cpkt_");
            ContinuationPacketRecord packet = ContinuationPacketRecord.builder()
                    .packetId(packetId)
                    .scopeKey(exec.getScopeKey())
                    .taskId(exec.getTaskId())
                    .executionId(executionId)
                    .checkpointId(latest == null ? exec.getCheckpointId() : latest.getCheckpointId())
                    .previousPacketId(latest == null ? null : latest.getPacketId())
                    .stewardshipEpoch(nextEpoch)
                    .status(ContinuationPacketRecord.Status.TAKEN_OVER)
                    .fromActor(latest == null ? null : HarnessSupport.copyActor(latest.getStewardActor()))
                    .toActor(targetSteward)
                    .stewardActor(targetSteward)
                    .confirmedByHuman(HarnessSupport.copyActor(effectiveActor))
                    .fromNodeId(exec.getAssignedNodeId())
                    .toNodeId(targetNodeId)
                    .workerId(newWorkerId)
                    .leaseId(newLease.getLeaseId())
                    .fencingToken(newLease.getFencingToken())
                    .branchName(firstNonNull(request.getBranchName(), latest == null ? null : latest.getBranchName()))
                    .baseCommitSha(latest == null ? null : latest.getBaseCommitSha())
                    .wipCommitSha(firstNonNull(request.getWipCommitSha(), latest == null ? null : latest.getWipCommitSha()))
                    .bundlePath(firstNonNull(request.getBundlePath(), latest == null ? null : latest.getBundlePath()))
                    .materializeWorktree(request.getMaterializeWorktree() == null
                            ? null : request.getMaterializeWorktree().copy())
                    .summary("Force takeover confirmed by " + effectiveActor.getId())
                    .reason(reason)
                    .receiptRefs(request.getReceiptRefs() != null && !request.getReceiptRefs().isEmpty()
                            ? HarnessSupport.copyList(request.getReceiptRefs())
                            : (latest == null ? new ArrayList<String>() : HarnessSupport.copyList(latest.getReceiptRefs())))
                    .createdAtEpochMs(now)
                    .updatedAtEpochMs(now)
                    .takenOverAtEpochMs(now)
                    .version(1L)
                    .build();
            packet.setPacketDigest(packet.computeCanonicalDigest());

            HarnessEntityRecord entity = toEntity(ctx, packet);
            ctx.insertEntity(entity);
            ctx.appendEvent("continuation.force_takeover", HarnessEntityIndex.TYPE_CONTINUATION_PACKET,
                    packetId, 1L, HarnessSupport.actorKey(effectiveActor, defaultActor),
                    HarnessSupport.mapOf("executionId", executionId,
                            "stewardshipEpoch", Long.valueOf(nextEpoch),
                            "confirmedByHuman", effectiveActor.getId(),
                            "newWorkerId", newWorkerId,
                            "leaseId", newLease.getLeaseId(),
                            "fencingToken", Long.valueOf(newLease.getFencingToken()),
                            "reason", reason),
                    entity.getPayloadJson(), null);
            return packet.copy();
        });
    }

    public ContinuationPacketRecord getPacket(String packetId) {
        String id = HarnessSupport.trimToNull(packetId);
        if (id == null) return null;
        HarnessEntityRecord row = incrementalStore.getEntity(HarnessEntityIndex.TYPE_CONTINUATION_PACKET, id);
        ContinuationPacketRecord rec = row == null ? null : row.decode(ContinuationPacketRecord.class);
        return rec == null ? null : rec.copy();
    }

    public List<ContinuationPacketRecord> listPacketsForExecution(String executionId) {
        final String execKey = HarnessSupport.requireText(executionId, "executionId");
        return incrementalStore.inReadTransaction(ctx -> listPacketsInCtx(ctx, execKey));
    }

    public ContinuationPacketRecord latestPacketForExecution(String executionId) {
        final String execKey = HarnessSupport.requireText(executionId, "executionId");
        return incrementalStore.inReadTransaction(ctx -> {
            ContinuationPacketRecord latest = findLatestPacket(ctx, execKey);
            return latest == null ? null : latest.copy();
        });
    }

    public long currentStewardshipEpoch(String executionId) {
        final String execKey = HarnessSupport.requireText(executionId, "executionId");
        return incrementalStore.inReadTransaction(ctx -> currentEpochInCtx(ctx, execKey));
    }

    private LeaseRecord transferExecutionLease(HarnessIncrementalStore.WriteContext ctx,
                                               String executionId,
                                               String newWorkerId,
                                               String targetNodeId,
                                               long leaseDurationMillis,
                                               long now) {
        HarnessEntityRecord execRow = ctx.getEntity(HarnessEntityIndex.TYPE_EXECUTION, executionId);
        ExecutionRecord exec = execRow == null ? null : execRow.decode(ExecutionRecord.class);
        if (exec == null) {
            throw new HarnessValidationException("execution not found: " + executionId);
        }
        if (ExecutionStatus.SUCCEEDED.equals(exec.getStatus())
                || ExecutionStatus.CANCELLED.equals(exec.getStatus())
                || ExecutionStatus.FAILED.equals(exec.getStatus())) {
            throw new HarnessConflictException("cannot transfer lease on terminal execution ("
                    + exec.getStatus() + "): " + executionId);
        }
        for (LeaseRecord existingLease : ctx.listLeasesByExecution(executionId)) {
            if (existingLease != null && existingLease.getReleasedAtEpochMs() <= 0L) {
                existingLease.setReleasedAtEpochMs(now);
                ctx.upsertLease(existingLease, exec.getTaskId(), exec.getScopeKey(),
                        exec.getAssignedNodeId(), exec.getPriority(), exec.getRequiredTags());
            }
        }
        ctx.releaseReadyLeasesForExecution(executionId, now);

        long nextFencing = Math.max(exec.getFencingToken() + 1L,
                ctx.nextFencingTokenForExecution(executionId));
        String leaseId = HarnessSupport.valueOrGenerated(null, "lease_");
        LeaseRecord newLease = LeaseRecord.builder()
                .leaseId(leaseId)
                .executionId(executionId)
                .workerId(newWorkerId)
                .fencingToken(nextFencing)
                .acquiredAtEpochMs(now)
                .expiresAtEpochMs(now + leaseDurationMillis)
                .releasedAtEpochMs(0L)
                .build();
        ctx.upsertLease(newLease, exec.getTaskId(), exec.getScopeKey(),
                targetNodeId, exec.getPriority(), exec.getRequiredTags());

        exec.setWorkerId(newWorkerId);
        if (targetNodeId != null) {
            exec.setAssignedNodeId(targetNodeId);
        }
        exec.setLeaseId(leaseId);
        exec.setFencingToken(nextFencing);
        exec.setStatus(ExecutionStatus.RUNNING);
        if (exec.getStartedAtEpochMs() <= 0L) {
            exec.setStartedAtEpochMs(now);
        }
        exec.setUpdatedAtEpochMs(now);
        exec.setVersion(Math.max(1L, exec.getVersion()) + 1L);
        HarnessEntityRecord updatedExec = HarnessEntityIndex.fromExecution(
                ctx.getTenantId(), ctx.getHarnessId(), exec);
        updatedExec.setEntityVersion(Math.max(exec.getVersion(), execRow.getEntityVersion() + 1L));
        ctx.updateEntityOptimistic(updatedExec, execRow.getEntityVersion());
        return newLease;
    }

    private void supersedePendingPackets(HarnessIncrementalStore.WriteContext ctx,
                                         String executionId,
                                         long now,
                                         HarnessActor actor) {
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(
                HarnessEntityIndex.TYPE_CONTINUATION_PACKET, executionId)) {
            ContinuationPacketRecord pkt = row == null ? null : row.decode(ContinuationPacketRecord.class);
            if (pkt == null || pkt.getStatus() != ContinuationPacketRecord.Status.HANDOFF_PENDING) {
                continue;
            }
            pkt.setStatus(ContinuationPacketRecord.Status.SUPERSEDED);
            pkt.setUpdatedAtEpochMs(now);
            pkt.setVersion(Math.max(1L, pkt.getVersion()) + 1L);
            pkt.setPacketDigest(pkt.computeCanonicalDigest());
            HarnessEntityRecord updated = toEntity(ctx, pkt);
            updated.setEntityVersion(Math.max(pkt.getVersion(), row.getEntityVersion() + 1L));
            ctx.updateEntityOptimistic(updated, row.getEntityVersion());
            ctx.appendEvent("continuation.handoff_superseded", HarnessEntityIndex.TYPE_CONTINUATION_PACKET,
                    pkt.getPacketId(), updated.getEntityVersion(),
                    HarnessSupport.actorKey(actor, defaultActor),
                    HarnessSupport.mapOf("executionId", executionId),
                    updated.getPayloadJson(), null);
        }
    }

    private ExecutionRecord requireActiveExecution(HarnessIncrementalStore.ReadContext ctx, String executionId) {
        ExecutionRecord exec = ctx.getEntityAs(HarnessEntityIndex.TYPE_EXECUTION, executionId, ExecutionRecord.class);
        if (exec == null) {
            throw new HarnessValidationException("execution not found: " + executionId);
        }
        if (ExecutionStatus.SUCCEEDED.equals(exec.getStatus())
                || ExecutionStatus.CANCELLED.equals(exec.getStatus())
                || ExecutionStatus.FAILED.equals(exec.getStatus())) {
            throw new HarnessConflictException("cannot continue terminal execution ("
                    + exec.getStatus() + "): " + executionId);
        }
        return exec;
    }

    private static void assertCurrentSteward(ExecutionRecord exec,
                                             ContinuationPacketRecord latest,
                                             HarnessActor effectiveActor,
                                             String operation) {
        String callerId = effectiveActor == null ? null : HarnessSupport.trimToNull(effectiveActor.getId());
        if (effectiveActor == null || callerId == null || effectiveActor.isUnknown()) {
            throw new HarnessAuthorizationException(ERROR_STEWARD_OWNERSHIP_REQUIRED,
                    operation + " requires an authenticated steward actor on execution " + exec.getExecutionId());
        }
        if (latest != null && latest.getStewardActor() != null) {
            HarnessActor steward = latest.getStewardActor();
            if (!isSameActor(effectiveActor, steward)) {
                throw new HarnessAuthorizationException(ERROR_STEWARD_OWNERSHIP_REQUIRED,
                        operation + " rejected for " + formatActor(effectiveActor)
                                + ": execution " + exec.getExecutionId() + " is currently stewarded by "
                                + formatActor(steward)
                                + "; non-steward seizure requires human-confirmed forceTakeover");
            }
            return;
        }
        String ownerAgentId = HarnessSupport.trimToNull(exec.getAgentId());
        String ownerWorkerId = HarnessSupport.trimToNull(exec.getWorkerId());
        if (ownerAgentId != null || ownerWorkerId != null) {
            boolean matchesAgent = ownerAgentId != null && ownerAgentId.equals(callerId);
            boolean matchesWorker = ownerWorkerId != null && ownerWorkerId.equals(callerId);
            if (!matchesAgent && !matchesWorker) {
                String ownerDesc = ownerAgentId != null && ownerWorkerId != null
                        ? ("agent=" + ownerAgentId + "/worker=" + ownerWorkerId)
                        : (ownerAgentId != null ? ("agent=" + ownerAgentId) : ("worker=" + ownerWorkerId));
                throw new HarnessAuthorizationException(ERROR_STEWARD_OWNERSHIP_REQUIRED,
                        operation + " rejected for " + formatActor(effectiveActor)
                                + ": active execution " + exec.getExecutionId() + " is owned by "
                                + ownerDesc
                                + "; non-steward seizure requires human-confirmed forceTakeover");
            }
            return;
        }
        if (!effectiveActor.isHumanOrOwner()) {
            throw new HarnessAuthorizationException(ERROR_STEWARD_OWNERSHIP_REQUIRED,
                    operation + " rejected for " + formatActor(effectiveActor)
                            + ": execution " + exec.getExecutionId()
                            + " has no assigned steward yet; only a HUMAN or OWNER may initiate continuation");
        }
    }

    private static boolean isSameActor(HarnessActor left, HarnessActor right) {
        if (left == null || right == null) {
            return false;
        }
        String leftId = HarnessSupport.trimToNull(left.getId());
        String rightId = HarnessSupport.trimToNull(right.getId());
        return leftId != null && leftId.equals(rightId) && left.resolveKind() == right.resolveKind();
    }

    private static String formatActor(HarnessActor actor) {
        if (actor == null) {
            return "unknown:null";
        }
        String id = HarnessSupport.trimToNull(actor.getId());
        return actor.resolveKind().wireValue() + ":" + (id == null ? "null" : id);
    }

    private void assertOfflineThresholdMet(ExecutionRecord exec, long now, String executionId) {
        long lastActivityAt = exec.getUpdatedAtEpochMs();
        if (lastActivityAt <= 0L) {
            return;
        }
        long offlineForMillis = now - lastActivityAt;
        if (offlineForMillis < offlineTakeoverThresholdMillis) {
            throw new HarnessConflictException(ERROR_OFFLINE_THRESHOLD_NOT_MET,
                    "force takeover rejected for execution " + executionId + ": steward has been offline for "
                            + Math.max(0L, offlineForMillis) + "ms which is below the required "
                            + offlineTakeoverThresholdMillis + "ms threshold");
        }
    }

    private static void assertExpectedEpoch(Long expectedEpoch, long currentEpoch, String executionId) {
        if (expectedEpoch != null && expectedEpoch.longValue() != currentEpoch) {
            throw new HarnessConflictException(ERROR_STEWARDSHIP_EPOCH_FENCED,
                    "stewardshipEpoch mismatch on execution " + executionId
                            + ": expected " + expectedEpoch + " but current is " + currentEpoch);
        }
    }

    private static long currentEpochInCtx(HarnessIncrementalStore.ReadContext ctx, String executionId) {
        ContinuationPacketRecord latest = findLatestPacket(ctx, executionId);
        return latest == null ? 0L : latest.getStewardshipEpoch();
    }

    private static ContinuationPacketRecord findLatestPacket(HarnessIncrementalStore.ReadContext ctx,
                                                             String executionId) {
        List<ContinuationPacketRecord> packets = listPacketsInCtx(ctx, executionId);
        return packets.isEmpty() ? null : packets.get(packets.size() - 1);
    }

    private static List<ContinuationPacketRecord> listPacketsInCtx(HarnessIncrementalStore.ReadContext ctx,
                                                                   String executionId) {
        List<ContinuationPacketRecord> out = new ArrayList<ContinuationPacketRecord>();
        for (HarnessEntityRecord row : ctx.listEntitiesByExecution(
                HarnessEntityIndex.TYPE_CONTINUATION_PACKET, executionId)) {
            ContinuationPacketRecord pkt = row == null ? null : row.decode(ContinuationPacketRecord.class);
            if (pkt != null && executionId.equals(pkt.getExecutionId())) {
                out.add(pkt);
            }
        }
        Collections.sort(out, new Comparator<ContinuationPacketRecord>() {
            @Override
            public int compare(ContinuationPacketRecord left, ContinuationPacketRecord right) {
                int ep = Long.compare(left.getStewardshipEpoch(), right.getStewardshipEpoch());
                if (ep != 0) return ep;
                int tm = Long.compare(left.getUpdatedAtEpochMs(), right.getUpdatedAtEpochMs());
                if (tm != 0) return tm;
                return String.valueOf(left.getPacketId()).compareTo(String.valueOf(right.getPacketId()));
            }
        });
        return out;
    }

    private static HarnessEntityRecord toEntity(HarnessIncrementalStore.ReadContext ctx,
                                                ContinuationPacketRecord packet) {
        return HarnessEntityIndex.fromExtension(
                ctx.getTenantId(),
                ctx.getHarnessId(),
                HarnessEntityIndex.TYPE_CONTINUATION_PACKET,
                packet.getPacketId(),
                Math.max(1L, packet.getVersion()),
                packet.getScopeKey(),
                packet.getTaskId(),
                packet.getExecutionId(),
                packet.getWipCommitSha(),
                packet.getStatus() == null ? null : packet.getStatus().name(),
                Math.max(packet.getCreatedAtEpochMs(), packet.getUpdatedAtEpochMs()),
                packet);
    }

    private static String firstNonNull(String preferred, String fallback) {
        String p = HarnessSupport.trimToNull(preferred);
        return p != null ? p : HarnessSupport.trimToNull(fallback);
    }

    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class CheckpointRequest {
        private String packetId;
        private String executionId;
        private String checkpointId;
        private Long expectedStewardshipEpoch;
        private String nodeId;
        private String branchName;
        private String baseCommitSha;
        private String wipCommitSha;
        private String bundlePath;
        private String summary;
        @Builder.Default private List<String> receiptRefs = new ArrayList<String>();
        @Builder.Default private List<String> evidenceIds = new ArrayList<String>();
        @Builder.Default private List<String> artifactIds = new ArrayList<String>();
        @Builder.Default private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    }

    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class HandoffRequest {
        private String packetId;
        private String executionId;
        private String checkpointId;
        private Long expectedStewardshipEpoch;
        private HarnessActor toActor;
        private String fromNodeId;
        private String toNodeId;
        private String branchName;
        private String baseCommitSha;
        private String wipCommitSha;
        private String bundlePath;
        private ContinuationPacketRecord.WorktreeMaterializationSpec materializeWorktree;
        private String summary;
        private String reason;
        @Builder.Default private List<String> receiptRefs = new ArrayList<String>();
        @Builder.Default private List<String> evidenceIds = new ArrayList<String>();
        @Builder.Default private List<String> artifactIds = new ArrayList<String>();
        @Builder.Default private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    }

    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class AcceptHandoffRequest {
        private String packetId;
        private Long expectedStewardshipEpoch;
        private String workerId;
        private String targetNodeId;
        private long leaseDurationMillis;
        private ContinuationPacketRecord.WorktreeMaterializationSpec materializeWorktree;
    }

    @Data @Builder(toBuilder = true) @NoArgsConstructor @AllArgsConstructor
    public static class ForceTakeoverRequest {
        private String packetId;
        private String executionId;
        private Long expectedStewardshipEpoch;
        private boolean humanConfirmed;
        private boolean enforceOfflineThreshold;
        private String reason;
        private HarnessActor newStewardActor;
        private String newWorkerId;
        private String targetNodeId;
        private long leaseDurationMillis;
        private String branchName;
        private String wipCommitSha;
        private String bundlePath;
        private ContinuationPacketRecord.WorktreeMaterializationSpec materializeWorktree;
        @Builder.Default private List<String> receiptRefs = new ArrayList<String>();
    }
}
