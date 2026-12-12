package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Per-workspace idempotency and status tracker for {@code POST /session/prompt} and
 * {@code GET /session/prompt/{clientRequestId}}.
 *
 * <p>Pure Java 8 implementation: deduplicates retried prompt submissions sharing a
 * {@code clientRequestId} and correlates live SSE turn lifecycle events back to the
 * originating request so clients can safely reconcile dropped acknowledgements.
 */
final class PromptIdempotencyTracker {

    private static final int MAX_RECORDS_PER_WORKSPACE = 256;

    static final class PromptRecord {
        final String clientRequestId;
        final String input;
        final String behavior;
        final long acceptedAtMs;
        volatile long updatedAtMs;
        volatile String status;
        volatile String turnId;
        volatile String sessionId;
        volatile String output;
        volatile String error;
        volatile boolean partialOutput;
        volatile Map<String, Object> acceptResponse;

        PromptRecord(String clientRequestId, String input, String behavior, long now) {
            this.clientRequestId = clientRequestId;
            this.input = input;
            this.behavior = behavior;
            this.acceptedAtMs = now;
            this.updatedAtMs = now;
            this.status = "accepted";
        }

        Map<String, Object> toStatusMap() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("found", Boolean.TRUE);
            out.put("accepted", Boolean.TRUE);
            out.put("clientRequestId", clientRequestId);
            out.put("status", status);
            if (turnId != null) {
                out.put("turnId", turnId);
            }
            if (sessionId != null) {
                out.put("sessionId", sessionId);
            }
            out.put("partialOutput", Boolean.valueOf(partialOutput));
            if (output != null) {
                out.put("output", output);
            }
            if (error != null) {
                out.put("error", error);
            }
            out.put("acceptedAtMs", Long.valueOf(acceptedAtMs));
            out.put("updatedAtMs", Long.valueOf(updatedAtMs));
            return out;
        }
    }

    static final class WorkspaceLedger {
        final Object lock = new Object();
        final LinkedHashMap<String, PromptRecord> byRequestId = new LinkedHashMap<String, PromptRecord>(32, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, PromptRecord> eldest) {
                if (size() > MAX_RECORDS_PER_WORKSPACE) {
                    PromptRecord rec = eldest.getValue();
                    if (rec != null && rec.turnId != null) {
                        byTurnId.remove(rec.turnId);
                    }
                    return true;
                }
                return false;
            }
        };
        final Map<String, PromptRecord> byTurnId = new LinkedHashMap<String, PromptRecord>();
        final Deque<PromptRecord> awaitingTurnStart = new ArrayDeque<PromptRecord>();
        volatile TuiBridgeService boundService;
        private final Predicate<String> busyProbe;
        boolean subscribed;

        WorkspaceLedger() {
            this(null, null);
        }

        WorkspaceLedger(TuiBridgeService service) {
            this(service, null);
        }

        WorkspaceLedger(Predicate<String> busyProbe) {
            this(null, busyProbe);
        }

        private WorkspaceLedger(TuiBridgeService service, Predicate<String> busyProbe) {
            this.boundService = service;
            this.busyProbe = busyProbe;
        }

        void ensureSubscribed(TuiBridgeService service) {
            if (service != null) {
                this.boundService = service;
            }
            if (subscribed) {
                return;
            }
            subscribed = true;
            service.subscribeEvents(new Consumer<TuiBridgeService.BridgeEvent>() {
                @Override
                public void accept(TuiBridgeService.BridgeEvent event) {
                    onBridgeEvent(event);
                }
            });
        }

        private boolean isServiceBusy(String sessionId) {
            if (busyProbe != null) {
                return busyProbe.test(sessionId);
            }
            TuiBridgeService svc = this.boundService;
            return svc != null && svc.isSlotBusy(sessionId);
        }

        void onBridgeEvent(TuiBridgeService.BridgeEvent event) {
            if (event == null || event.getEvent() == null) {
                return;
            }
            String name = event.getEvent();
            Map<String, Object> data = asMap(event.getData());
            long now = System.currentTimeMillis();
            synchronized (lock) {
                if ("turn.started".equals(name)) {
                    String turnId = str(data.get("turnId"));
                    String sessionId = str(data.get("sessionId"));
                    String input = str(data.get("input"));
                    PromptRecord matched = pollMatchingPending(input);
                    if (matched != null) {
                        matched.turnId = turnId;
                        if (sessionId != null) {
                            matched.sessionId = sessionId;
                        }
                        matched.status = "running";
                        matched.updatedAtMs = now;
                        if (turnId != null) {
                            byTurnId.put(turnId, matched);
                        }
                    }
                    return;
                }
                if ("assistant.delta".equals(name) || "thinking.delta".equals(name) || "reasoning.delta".equals(name)) {
                    String turnId = str(data.get("turnId"));
                    PromptRecord rec = findActiveRecord(turnId);
                    if (rec != null) {
                        if ("assistant.delta".equals(name) && str(data.get("delta")) != null) {
                            rec.partialOutput = true;
                        }
                        if ("accepted".equals(rec.status) || "queued".equals(rec.status)) {
                            rec.status = "running";
                        }
                        rec.updatedAtMs = now;
                    }
                    return;
                }
                if ("turn.completed".equals(name)) {
                    String turnId = str(data.get("turnId"));
                    PromptRecord rec = findActiveRecord(turnId);
                    if (rec != null) {
                        rec.status = "completed";
                        Object outVal = data.get("output");
                        if (outVal instanceof String) {
                            rec.output = (String) outVal;
                            if (!rec.output.isEmpty()) {
                                rec.partialOutput = true;
                            }
                        }
                        rec.updatedAtMs = now;
                    }
                    return;
                }
                if ("turn.failed".equals(name) || "error".equals(name)) {
                    String turnId = str(data.get("turnId"));
                    PromptRecord rec = findActiveRecord(turnId);
                    if (rec == null) {
                        rec = pollPendingPreStart();
                    }
                    if (rec != null) {
                        rec.status = "failed";
                        String msg = str(data.get("message"));
                        rec.error = msg != null ? msg : "Execution failed";
                        rec.updatedAtMs = now;
                    }
                    return;
                }
                if ("session.status".equals(name)) {
                    Object busyObj = data.get("busy");
                    if (Boolean.FALSE.equals(busyObj)) {
                        if (isServiceBusy(str(data.get("sessionId")))) {
                            return;
                        }
                        for (PromptRecord rec : byRequestId.values()) {
                            if ("running".equals(rec.status) || "accepted".equals(rec.status)) {
                                rec.status = "aborted";
                                rec.updatedAtMs = now;
                            }
                        }
                        Iterator<PromptRecord> it = awaitingTurnStart.iterator();
                        while (it.hasNext()) {
                            PromptRecord pending = it.next();
                            if ("accepted".equals(pending.status)) {
                                pending.status = "aborted";
                                pending.updatedAtMs = now;
                                it.remove();
                            } else if ("aborted".equals(pending.status) || "failed".equals(pending.status) || "completed".equals(pending.status)) {
                                it.remove();
                            }
                        }
                    }
                }
            }
        }

        private PromptRecord pollPendingPreStart() {
            if (awaitingTurnStart.isEmpty()) {
                return null;
            }
            Iterator<PromptRecord> it = awaitingTurnStart.iterator();
            while (it.hasNext()) {
                PromptRecord candidate = it.next();
                if ("accepted".equals(candidate.status)) {
                    it.remove();
                    return candidate;
                }
            }
            Iterator<PromptRecord> qIt = awaitingTurnStart.iterator();
            while (qIt.hasNext()) {
                PromptRecord candidate = qIt.next();
                if ("queued".equals(candidate.status)) {
                    qIt.remove();
                    return candidate;
                }
            }
            return null;
        }

        private PromptRecord pollMatchingPending(String input) {
            if (awaitingTurnStart.isEmpty()) {
                return null;
            }
            Iterator<PromptRecord> prune = awaitingTurnStart.iterator();
            while (prune.hasNext()) {
                PromptRecord item = prune.next();
                if (!"accepted".equals(item.status) && !"queued".equals(item.status)) {
                    prune.remove();
                }
            }
            if (awaitingTurnStart.isEmpty()) {
                return null;
            }
            if (input != null) {
                for (PromptRecord candidate : awaitingTurnStart) {
                    if (input.equals(candidate.input)) {
                        awaitingTurnStart.remove(candidate);
                        return candidate;
                    }
                }
            }
            return awaitingTurnStart.pollFirst();
        }

        private PromptRecord findActiveRecord(String turnId) {
            if (turnId != null) {
                PromptRecord rec = byTurnId.get(turnId);
                if (rec != null) {
                    return rec;
                }
            }
            PromptRecord fallback = null;
            for (PromptRecord rec : byRequestId.values()) {
                if ("running".equals(rec.status)) {
                    fallback = rec;
                }
            }
            return fallback;
        }
    }

    private final Map<TuiBridgeService, WorkspaceLedger> ledgers = Collections.synchronizedMap(
            new IdentityHashMap<TuiBridgeService, WorkspaceLedger>());

    WorkspaceLedger ledgerFor(TuiBridgeService service) {
        synchronized (ledgers) {
            WorkspaceLedger ledger = ledgers.get(service);
            if (ledger == null) {
                ledger = new WorkspaceLedger(service);
                ledgers.put(service, ledger);
            }
            return ledger;
        }
    }

    Map<String, Object> submitPrompt(TuiBridgeService service, ObjectNode body, Map<String, String> headers) throws Exception {
        String reqId = extractClientRequestId(body, headers);
        if (reqId == null) {
            return service.handleRequest("session.prompt", body);
        }
        WorkspaceLedger ledger = ledgerFor(service);
        synchronized (ledger.lock) {
            ledger.ensureSubscribed(service);
            PromptRecord existing = ledger.byRequestId.get(reqId);
            if (existing != null) {
                Map<String, Object> replay = new LinkedHashMap<String, Object>();
                if (existing.acceptResponse != null) {
                    replay.putAll(existing.acceptResponse);
                }
                replay.put("accepted", Boolean.TRUE);
                replay.put("duplicate", Boolean.TRUE);
                replay.put("clientRequestId", reqId);
                replay.put("status", existing.status);
                replay.put("partialOutput", Boolean.valueOf(existing.partialOutput));
                if (existing.turnId != null) {
                    replay.put("turnId", existing.turnId);
                }
                if (existing.sessionId != null) {
                    replay.put("sessionId", existing.sessionId);
                }
                if (existing.output != null) {
                    replay.put("output", existing.output);
                }
                if (existing.error != null) {
                    replay.put("error", existing.error);
                }
                return replay;
            }
            String input = body == null ? null : str(CliJson.getString(body, "input"));
            String behavior = body == null ? "queue" : firstNonBlank(str(CliJson.getString(body, "behavior")), "queue");
            long now = System.currentTimeMillis();
            PromptRecord record = new PromptRecord(reqId, input, behavior, now);
            Map<String, Object> res = service.handleRequest("session.prompt", body);
            if (Boolean.TRUE.equals(res.get("steered"))) {
                record.status = "steered";
            } else if (Boolean.TRUE.equals(res.get("queued"))) {
                record.status = "queued";
                ledger.awaitingTurnStart.addLast(record);
            } else if (Boolean.TRUE.equals(res.get("commandHandled"))) {
                record.status = "completed";
            } else {
                record.status = "accepted";
                ledger.awaitingTurnStart.addLast(record);
            }
            record.updatedAtMs = System.currentTimeMillis();
            Map<String, Object> stored = new LinkedHashMap<String, Object>(res);
            stored.put("clientRequestId", reqId);
            stored.put("duplicate", Boolean.FALSE);
            stored.put("status", record.status);
            record.acceptResponse = stored;
            ledger.byRequestId.put(reqId, record);
            return new LinkedHashMap<String, Object>(stored);
        }
    }

    Map<String, Object> getPromptStatus(TuiBridgeService service, String rawRequestId) {
        String reqId = str(rawRequestId);
        if (reqId == null) {
            throw new IllegalArgumentException("clientRequestId is required");
        }
        WorkspaceLedger ledger = ledgerFor(service);
        synchronized (ledger.lock) {
            PromptRecord rec = ledger.byRequestId.get(reqId);
            if (rec != null) {
                return rec.toStatusMap();
            }
        }
        Map<String, Object> notFound = new LinkedHashMap<String, Object>();
        notFound.put("found", Boolean.FALSE);
        notFound.put("accepted", Boolean.FALSE);
        notFound.put("clientRequestId", reqId);
        notFound.put("status", "not_found");
        return notFound;
    }

    static String extractClientRequestId(ObjectNode body, Map<String, String> headers) {
        String fromBody = body == null ? null : str(CliJson.getString(body, "clientRequestId"));
        if (fromBody != null) {
            return fromBody;
        }
        if (headers != null) {
            String fromHeader = str(headers.get("x-idempotency-key"));
            if (fromHeader != null) {
                return fromHeader;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object obj) {
        return obj instanceof Map ? (Map<String, Object>) obj : Collections.<String, Object>emptyMap();
    }

    private static String str(Object obj) {
        if (obj == null) {
            return null;
        }
        String s = String.valueOf(obj).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }
}
