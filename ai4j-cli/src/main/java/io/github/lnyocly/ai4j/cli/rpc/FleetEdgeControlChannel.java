package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.HarnessDigests;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Per-execution Hub downlink control channel: consumes priority {@code cancel} and {@code steer}
 * directives from heartbeat or {@code /edge/control}, applies them to the live
 * {@link FleetEdgeWorkerRunner.ExecutionContext}, and returns deterministic idempotent ACK
 * receipts. Also implements runtime progress/evidence reporting, escalation bridging and
 * immediate revocation stop-loss.
 */
final class FleetEdgeControlChannel {

    static final String KIND_CANCEL = "CANCEL";
    static final String KIND_STEER = "STEER";
    static final String STATUS_APPLIED = "APPLIED";
    static final String STATUS_REJECTED = "REJECTED";

    private final FleetEdgeWorkerRunner.EdgeCenterClient client;
    private final String nodeId;
    private final int protocolVersion;
    private final ExecutionRecord exec;
    private final FleetEdgeWorkerRunner.ExecutionContext context;
    private final LongSupplier clock;
    private final Set<String> acknowledged = Collections.synchronizedSet(new LinkedHashSet<String>());
    private final Set<String> seenDirectives = Collections.synchronizedSet(new LinkedHashSet<String>());
    private final AtomicLong progressSeq = new AtomicLong(0L);
    private final AtomicLong receiptsSent = new AtomicLong(0L);
    private final AtomicLong steersApplied = new AtomicLong(0L);
    private final AtomicLong cancelsApplied = new AtomicLong(0L);
    private final AtomicBoolean authRevoked = new AtomicBoolean(false);
    private volatile String authRevokedReason;
    private volatile String lastError;
    private volatile int stepCounter = 0;

    FleetEdgeControlChannel(FleetEdgeWorkerRunner.EdgeCenterClient client,
                            String nodeId,
                            int protocolVersion,
                            ExecutionRecord exec,
                            FleetEdgeWorkerRunner.ExecutionContext context,
                            LongSupplier clock) {
        this.client = client;
        this.nodeId = nodeId;
        this.protocolVersion = protocolVersion;
        this.exec = exec;
        this.context = context;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    boolean isAuthRevoked() { return authRevoked.get(); }
    String getAuthRevokedReason() { return authRevokedReason; }
    String getLastError() { return lastError; }
    long getReceiptsSent() { return receiptsSent.get(); }
    long getSteersApplied() { return steersApplied.get(); }
    long getCancelsApplied() { return cancelsApplied.get(); }

    void haltForAuthRevoked(Throwable ex) {
        if (authRevoked.compareAndSet(false, true)) {
            String reason = ex == null ? "AUTH_REVOKED" : (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            authRevokedReason = reason;
            lastError = reason;
            context.cancel(false, "AUTH_REVOKED: " + reason);
        }
    }

    Map<String, Object> processHeartbeatResponse(Map<String, Object> response) {
        if (authRevoked.get()) return emptyResult();
        return processDirectives(response);
    }

    Map<String, Object> pollControl() {
        if (authRevoked.get()) return emptyResult();
        try {
            Map<String, Object> response = client.pullControl(nodeId, exec.getExecutionId(), protocolVersion);
            return processDirectives(response);
        } catch (FleetEdgeAuthSupport.EdgeAuthRevokedException ex) {
            haltForAuthRevoked(ex);
            return emptyResult();
        } catch (Exception ex) {
            if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                haltForAuthRevoked(FleetEdgeAuthSupport.toRevoked(ex));
            } else {
                lastError = "control pull failed: " + ex.getMessage();
            }
            return emptyResult();
        }
    }

    Map<String, Object> processDirectives(Map<String, Object> response) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("processed", Integer.valueOf(0));
        if (response == null || response.isEmpty() || authRevoked.get()) return out;
        List<Map<String, Object>> cancels = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> steers = new ArrayList<Map<String, Object>>();
        collectDirectives(response.get("cancellations"), KIND_CANCEL, cancels, steers, true);
        collectDirectives(response.get("pendingCancels"), KIND_CANCEL, cancels, steers, true);
        collectDirectives(response.get("steers"), KIND_STEER, cancels, steers, false);
        collectDirectives(response.get("pendingSteers"), KIND_STEER, cancels, steers, false);
        collectUnifiedDirectives(response.get("directives"), cancels, steers);
        int processed = 0;
        for (Map<String, Object> cancel : cancels) processed += handleCancel(cancel) ? 1 : 0;
        for (Map<String, Object> steer : steers) processed += handleSteer(steer) ? 1 : 0;
        out.put("processed", Integer.valueOf(processed));
        out.put("cancels", Integer.valueOf(cancels.size()));
        out.put("steers", Integer.valueOf(steers.size()));
        return out;
    }

    private void collectDirectives(Object raw, String kind, List<Map<String, Object>> cancels,
                                   List<Map<String, Object>> steers, boolean cancelList) {
        for (Map<String, Object> d : FleetEdgeHttpOperations.asMapList(raw)) {
            if (d == null) continue;
            String directiveKind = text(d.get("kind"));
            if (directiveKind != null) {
                String k = directiveKind.toUpperCase(Locale.ROOT);
                if (kind.equals(KIND_CANCEL) && !KIND_CANCEL.equals(k)) continue;
                if (kind.equals(KIND_STEER) && !KIND_STEER.equals(k)) continue;
            }
            if (cancelList) cancels.add(d); else steers.add(d);
        }
    }

    private void collectUnifiedDirectives(Object raw, List<Map<String, Object>> cancels,
                                          List<Map<String, Object>> steers) {
        for (Map<String, Object> d : FleetEdgeHttpOperations.asMapList(raw)) {
            if (d == null) continue;
            String kind = text(d.get("kind"));
            if (KIND_CANCEL.equalsIgnoreCase(kind)) cancels.add(d);
            else if (KIND_STEER.equalsIgnoreCase(kind)) steers.add(d);
        }
    }

    private boolean handleCancel(Map<String, Object> directive) {
        String cancelId = firstText(directive.get("cancelId"), directive.get("directiveId"));
        if (cancelId == null || !matchesExecution(directive)) return false;
        String seenKey = "CANCEL|" + cancelId;
        if (!seenDirectives.add(seenKey)) {
            // Still re-send an unacknowledged APPLIED receipt on replay.
            if (!acknowledged.contains(seenKey)) sendAck(KIND_CANCEL, cancelId, STATUS_APPLIED,
                    text(directive.get("reason")), 0, seenKey);
            return false;
        }
        String reason = firstText(directive.get("reason"), "cancelled by hub");
        context.cancel(false, reason);
        cancelsApplied.incrementAndGet();
        sendAck(KIND_CANCEL, cancelId, STATUS_APPLIED, reason, 0, seenKey);
        return true;
    }

    private boolean handleSteer(Map<String, Object> directive) {
        String steerId = firstText(directive.get("steerId"), directive.get("directiveId"));
        String instructions = text(directive.get("instructions"));
        if (steerId == null || instructions == null || !matchesExecution(directive)) return false;
        String seenKey = KIND_STEER + "|" + steerId;
        if (!seenDirectives.add(seenKey)) return false;
        int step = stepCounter;
        if (context.isCancelled() || authRevoked.get()) {
            sendAck(KIND_STEER, steerId, STATUS_REJECTED,
                    context.isCancelled() ? "execution cancelled" : "credentials revoked", step, seenKey);
            return false;
        }
        if (!context.isSteerDeliverySupported()) {
            sendAck(KIND_STEER, steerId, STATUS_REJECTED,
                    "ACP_MID_TURN_STEER_UNSUPPORTED", step, seenKey);
            return false;
        }
        context.enqueueSteer(instructions);
        steersApplied.incrementAndGet();
        sendAck(KIND_STEER, steerId, STATUS_APPLIED, "queued for next model step", step, seenKey);
        return true;
    }

    private boolean matchesExecution(Map<String, Object> directive) {
        String execId = text(directive.get("executionId"));
        return execId == null || execId.equals(exec.getExecutionId());
    }

    private void sendAck(String kind, String directiveId, String status, String reason, int step, String seenKey) {
        if (acknowledged.contains(seenKey)) return;
        String idempotencyKey = "edge:ack:" + kind.toLowerCase(Locale.ROOT) + ":" + directiveId + ":" + status;
        try {
            client.acknowledgeControl(nodeId, directiveId, kind, status, reason, step,
                    exec.getExecutionId(), idempotencyKey, protocolVersion);
            acknowledged.add(seenKey);
            receiptsSent.incrementAndGet();
        } catch (FleetEdgeAuthSupport.EdgeAuthRevokedException ex) {
            haltForAuthRevoked(ex);
        } catch (Exception ex) {
            if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                haltForAuthRevoked(FleetEdgeAuthSupport.toRevoked(ex));
            } else {
                lastError = "control ack failed for " + directiveId + ": " + ex.getMessage();
            }
        }
    }

    Map<String, Object> reportProgress(String kind, String message, Map<String, Object> metadata) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        try {
            long seq = progressSeq.incrementAndGet();
            String sourceEventId = "progress-" + exec.getExecutionId() + "-" + seq;
            String idempotencyKey = "edge:report:" + exec.getExecutionId() + ":" + exec.getFencingToken() + ":" + sourceEventId;
            Map<String, Object> safe = metadata == null
                    ? new LinkedHashMap<String, Object>() : EdgeZeroCredentialGuard.sanitizeForUpload(metadata);
            Map<String, Object> report = client.reportRuntime(nodeId, idempotencyKey, exec.getExecutionId(),
                    exec.getFencingToken(), exec.getLeaseId(), kind, message, safe, protocolVersion);
            out.put("reported", Boolean.TRUE);
            out.put("sourceEventId", sourceEventId);
            if (report != null) out.putAll(report);
            return out;
        } catch (EdgeZeroCredentialGuard.CredentialViolationException ex) {
            lastError = ex.getErrorCode() + ": " + ex.getMessage();
            out.put("reported", Boolean.FALSE);
            out.put("errorCode", ex.getErrorCode());
            out.put("blocked", Boolean.TRUE);
            return out;
        } catch (FleetEdgeAuthSupport.EdgeAuthRevokedException ex) {
            haltForAuthRevoked(ex);
            out.put("reported", Boolean.FALSE);
            out.put("errorCode", "AUTH_REVOKED");
            return out;
        } catch (Exception ex) {
            if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                haltForAuthRevoked(FleetEdgeAuthSupport.toRevoked(ex));
            }
            lastError = "runtime report failed: " + ex.getMessage();
            out.put("reported", Boolean.FALSE);
            out.put("error", ex.getMessage());
            return out;
        }
    }

    Map<String, Object> reportEvidence(String sourceEventId, Map<String, Object> payload) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        try {
            String eventId = sourceEventId == null || sourceEventId.trim().isEmpty()
                    ? ("evidence-" + exec.getExecutionId() + "-" + progressSeq.incrementAndGet())
                    : sourceEventId.trim();
            String idempotencyKey = "edge:evt:" + exec.getExecutionId() + ":" + exec.getFencingToken() + ":" + eventId;
            Map<String, Object> safe = payload == null
                    ? new LinkedHashMap<String, Object>() : EdgeZeroCredentialGuard.sanitizeForUpload(payload);
            client.reportProgressOrEvidence(nodeId, idempotencyKey,
                    exec.getExecutionId(), exec.getFencingToken(), eventId,
                    EdgeOutcomeOutbox.KIND_EVIDENCE, safe, protocolVersion);
            out.put("reported", Boolean.TRUE);
            out.put("sourceEventId", eventId);
            return out;
        } catch (EdgeZeroCredentialGuard.CredentialViolationException ex) {
            lastError = ex.getErrorCode() + ": " + ex.getMessage();
            out.put("reported", Boolean.FALSE);
            out.put("errorCode", ex.getErrorCode());
            out.put("blocked", Boolean.TRUE);
            return out;
        } catch (FleetEdgeAuthSupport.EdgeAuthRevokedException ex) {
            haltForAuthRevoked(ex);
            out.put("reported", Boolean.FALSE);
            out.put("errorCode", "AUTH_REVOKED");
            return out;
        } catch (Exception ex) {
            if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                haltForAuthRevoked(FleetEdgeAuthSupport.toRevoked(ex));
            }
            lastError = "evidence report failed: " + ex.getMessage();
            out.put("reported", Boolean.FALSE);
            out.put("error", ex.getMessage());
            return out;
        }
    }

    String raiseEscalation(String question, List<String> options, String recommend, String reason) {
        if (question == null || question.trim().isEmpty()) return null;
        String q = question.trim();
        String digest = HarnessDigests.sha256Hex(exec.getExecutionId() + "|" + q);
        String idempotencyKey = "edge:esc:" + exec.getExecutionId() + ":"
                + (digest == null ? Integer.toHexString(q.hashCode()) : digest.substring(0, 16));
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("idempotencyKey", idempotencyKey);
        payload.put("executionId", exec.getExecutionId());
        if (exec.getTaskId() != null) payload.put("taskId", exec.getTaskId());
        if (exec.getScopeKey() != null) {
            payload.put("scopeKey", exec.getScopeKey());
            String projectId = exec.getScopeKey();
            if (projectId.length() > 8 && projectId.regionMatches(true, 0, "project:", 0, 8)) {
                projectId = projectId.substring(8);
            }
            payload.put("projectId", projectId);
        }
        payload.put("question", q);
        payload.put("recommend", recommend);
        payload.put("reason", reason);
        payload.put("options", options == null ? Collections.<String>emptyList() : new ArrayList<String>(options));
        // Unattended Edge escalation must not force the task into WAITING while the Edge keeps polling.
        payload.put("createWait", Boolean.FALSE);
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("source", "edge_ask_user");
        metadata.put("executionKind", exec.normalizedExecutionKind());
        if (exec.getAgentId() != null) metadata.put("agentId", exec.getAgentId());
        payload.put("metadata", metadata);
        try {
            return client.raiseEscalation(nodeId, idempotencyKey, payload, protocolVersion);
        } catch (EdgeZeroCredentialGuard.CredentialViolationException ex) {
            lastError = ex.getErrorCode() + ": " + ex.getMessage();
            return null;
        } catch (FleetEdgeAuthSupport.EdgeAuthRevokedException ex) {
            haltForAuthRevoked(ex);
            return null;
        } catch (Exception ex) {
            if (FleetEdgeAuthSupport.isRevocationFailure(ex)) {
                haltForAuthRevoked(FleetEdgeAuthSupport.toRevoked(ex));
            }
            lastError = "escalation bridge failed: " + ex.getMessage();
            return null;
        }
    }

    private static Map<String, Object> emptyResult() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("processed", Integer.valueOf(0));
        return out;
    }

    private static String text(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstText(Object... values) {
        for (Object v : values) {
            String t = text(v);
            if (t != null) return t;
        }
        return null;
    }
}
