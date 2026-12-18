package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;

import java.util.List;

/**
 * Extracted outbox flush/delivery loop for {@link FleetEdgeWorkerRunner}: strict FIFO ordering,
 * retry backoff, fenced drop, accepted-syncing gating and Edge-side pre-upload credential guard.
 */
final class FleetEdgeOutboxDelivery {

    enum DeliveryOutcome { DELIVERED, ACCEPTED_SYNCING, FENCED_DROPPED, PROTOCOL_UNSUPPORTED, TRANSIENT_FAILURE }

    static final class OutboxFlushResult {
        final int deliveredCount;
        final boolean transientFailure;
        OutboxFlushResult(int deliveredCount, boolean transientFailure) {
            this.deliveredCount = deliveredCount;
            this.transientFailure = transientFailure;
        }
    }

    private final FleetEdgeWorkerRunner runner;

    FleetEdgeOutboxDelivery(FleetEdgeWorkerRunner runner) {
        this.runner = runner;
    }

    OutboxFlushResult flush() {
        long now = runner.clock.getAsLong();
        List<EdgeOutcomeOutbox.OutboxEntry> pending = runner.outbox.listPending();
        int delivered = 0;
        for (EdgeOutcomeOutbox.OutboxEntry entry : pending) {
            if (runner.protocolUnsupported.get()) {
                return new OutboxFlushResult(delivered, false);
            }
            if (EdgeOutcomeOutbox.STATE_ACCEPTED_SYNCING.equals(entry.getDeliveryState())) {
                continue;
            }
            if (entry.getNextRetryAtEpochMs() > now) {
                return new OutboxFlushResult(delivered, true);
            }
            DeliveryOutcome delivery = deliver(entry);
            if (delivery == DeliveryOutcome.DELIVERED) {
                delivered++;
            } else if (delivery == DeliveryOutcome.PROTOCOL_UNSUPPORTED) {
                return new OutboxFlushResult(delivered, false);
            } else if (delivery == DeliveryOutcome.TRANSIENT_FAILURE) {
                return new OutboxFlushResult(delivered, true);
            }
        }
        return new OutboxFlushResult(delivered, false);
    }

    DeliveryOutcome deliver(EdgeOutcomeOutbox.OutboxEntry entry) {
        if (entry == null) { return DeliveryOutcome.FENCED_DROPPED; }
        boolean isEvent = EdgeOutcomeOutbox.KIND_PROGRESS.equalsIgnoreCase(entry.getEntryKind())
                || EdgeOutcomeOutbox.KIND_EVIDENCE.equalsIgnoreCase(entry.getEntryKind());
        if (!isEvent && entry.getOutcome() == null) {
            runner.outbox.markFencedAndDrop(entry.getIdempotencyKey());
            return DeliveryOutcome.FENCED_DROPPED;
        }
        try {
            if (isEvent) {
                FleetEdgeOutcomeGuard.validateEventPayload(entry.getEventPayload());
                long leaseEpoch = entry.getLeaseEpoch() > 0L ? entry.getLeaseEpoch() : entry.getFencingToken();
                runner.centerClient.reportProgressOrEvidence(runner.nodeId, entry.getIdempotencyKey(),
                        entry.getExecutionId(), leaseEpoch, entry.getSourceEventId(), entry.getEntryKind(),
                        entry.getEventPayload(), runner.protocolVersion);
            } else {
                EdgeZeroCredentialGuard.validatePayload(HarnessJson.parseMap(HarnessJson.toJson(entry.getOutcome())));
                runner.centerClient.reportOutcome(runner.nodeId, entry.getIdempotencyKey(), entry.getOutcome(),
                        runner.protocolVersion);
            }
            runner.outbox.markDelivered(entry.getIdempotencyKey());
            runner.deliveredOutboxCount.incrementAndGet();
            runner.lastError = null;
            return DeliveryOutcome.DELIVERED;
        } catch (FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException ex) {
            runner.recordProtocolUnsupported(ex);
            return DeliveryOutcome.PROTOCOL_UNSUPPORTED;
        } catch (EdgeZeroCredentialGuard.CredentialViolationException ex) {
            runner.outbox.markFencedAndDrop(entry.getIdempotencyKey());
            runner.lastError = "Blocked outgoing " + entry.getEntryKind() + " payload (" + ex.getErrorCode()
                    + "): " + ex.getMessage();
            return DeliveryOutcome.FENCED_DROPPED;
        } catch (FleetEdgeAuthSupport.EdgeAuthRevokedException ex) {
            runner.halt("AUTH_REVOKED: " + ex.getMessage());
            runner.outbox.markFencedAndDrop(entry.getIdempotencyKey());
            runner.lastError = "Upload halted (" + ex.getErrorCode() + "): " + ex.getMessage();
            return DeliveryOutcome.FENCED_DROPPED;
        } catch (Exception ex) {
            EdgeFencingConflictSupport.AcceptedSyncingException syncing = EdgeFencingConflictSupport.findAcceptedSyncing(ex);
            if (syncing != null) {
                runner.outbox.markAcceptedSyncing(entry.getIdempotencyKey(), syncing.getAcceptedEventSeq(), runner.clock.getAsLong());
                runner.lastError = null;
                return DeliveryOutcome.ACCEPTED_SYNCING;
            }
            if (FleetEdgeWorkerRunner.isProtocolUnsupportedException(ex)) {
                runner.recordProtocolUnsupported(FleetEdgeWorkerRunner.toProtocolException(ex, runner.protocolVersion));
                return DeliveryOutcome.PROTOCOL_UNSUPPORTED;
            }
            if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                runner.halt("AUTH_REVOKED: " + ex.getMessage());
                runner.outbox.markFencedAndDrop(entry.getIdempotencyKey());
                runner.lastError = "Upload halted: " + ex.getMessage();
                return DeliveryOutcome.FENCED_DROPPED;
            }
            if (FleetEdgeWorkerRunner.isFencedException(ex)) {
                runner.conflictStore.record(EdgeFencingConflictSupport.buildFromOutboxEntry(
                        runner.nodeId, entry, ex, runner.clock.getAsLong()));
                runner.outbox.markFencedAndDrop(entry.getIdempotencyKey());
                runner.fencedCount.incrementAndGet();
                runner.lastError = "Dropped fenced outbox entry " + entry.getIdempotencyKey()
                        + " (" + HarnessLeaseCoordinator.ERROR_EPOCH_FENCED + "); local workspace preserved.";
                return DeliveryOutcome.FENCED_DROPPED;
            }
            String errMsg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            runner.outbox.recordRetryFailure(entry.getIdempotencyKey(), errMsg, runner.clock.getAsLong());
            runner.lastError = "Deferred outcome delivery for " + entry.getExecutionId() + ": " + errMsg;
            return DeliveryOutcome.TRANSIENT_FAILURE;
        }
    }
}
