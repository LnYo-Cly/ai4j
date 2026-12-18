package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;

import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-execution lease heartbeat collaborator for {@link FleetEdgeWorkerRunner}: renews leases,
 * consumes downlink control directives carried by heartbeat responses, applies graceful
 * {@code EPOCH_FENCED} stop-loss and immediate revocation stop.
 */
final class FleetEdgeHeartbeatSupport {

    private FleetEdgeHeartbeatSupport() {
    }

    static ScheduledFuture<?> start(final FleetEdgeWorkerRunner runner,
                                    final ExecutionRecord exec,
                                    final FleetEdgeWorkerRunner.ExecutionContext context,
                                    final Thread executionThread,
                                    final AtomicReference<ScheduledFuture<?>> selfRef) {
        if (exec.getLeaseId() == null || exec.getLeaseId().trim().isEmpty()) {
            return null;
        }
        ScheduledExecutorService hbExec = runner.ensureHeartbeatExecutor();
        return hbExec.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (context.isCancelled() || runner.protocolUnsupported.get()) {
                    ScheduledFuture<?> f = selfRef.get();
                    if (f != null) f.cancel(false);
                    return;
                }
                try {
                    Map<String, Object> hb = runner.centerClient.heartbeatWithResponse(
                            runner.nodeId, exec.getExecutionId(), exec.getLeaseId(),
                            exec.getFencingToken(), runner.leaseDurationMs, runner.protocolVersion);
                    long now = runner.clock.getAsLong();
                    context.recordLeaseHeartbeat(now, now + runner.leaseDurationMs);
                    FleetEdgeControlChannel ch = context.getControlChannel();
                    if (ch != null && hb != null && !hb.isEmpty()) ch.processHeartbeatResponse(hb);
                } catch (FleetEdgeWorkerRunner.ProtocolVersionUnsupportedException ex) {
                    runner.recordProtocolUnsupported(ex);
                    cancel(selfRef);
                } catch (Exception ex) {
                    if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                        FleetEdgeControlChannel ch = context.getControlChannel();
                        if (ch != null) ch.haltForAuthRevoked(ex);
                        context.cancel(false, "AUTH_REVOKED: " + ex.getMessage());
                        runner.halt("AUTH_REVOKED: " + ex.getMessage());
                        executionThread.interrupt();
                        cancel(selfRef);
                        return;
                    }
                    if (FleetEdgeWorkerRunner.isProtocolUnsupportedException(ex)) {
                        runner.recordProtocolUnsupported(
                                FleetEdgeWorkerRunner.toProtocolException(ex, runner.protocolVersion));
                        cancel(selfRef);
                        return;
                    }
                    if (FleetEdgeWorkerRunner.isFencedException(ex)) {
                        String reason = ex.getMessage() == null
                                ? HarnessLeaseCoordinator.ERROR_EPOCH_FENCED : ex.getMessage();
                        context.cancel(true, reason);
                        executionThread.interrupt();
                        cancel(selfRef);
                    } else {
                        runner.lastError = "Heartbeat transient error: "
                                + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                    }
                }
            }
        }, runner.heartbeatIntervalMs, runner.heartbeatIntervalMs, TimeUnit.MILLISECONDS);
    }

    private static void cancel(AtomicReference<ScheduledFuture<?>> selfRef) {
        ScheduledFuture<?> f = selfRef.get();
        if (f != null) f.cancel(false);
    }
}
