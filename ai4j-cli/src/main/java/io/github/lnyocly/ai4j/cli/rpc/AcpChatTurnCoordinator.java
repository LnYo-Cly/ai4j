package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates external ACP main-chat runtime binding, snapshot decoration, and streaming turn execution
 * on behalf of {@link TuiBridgeService} without bloating the main bridge class.
 */
final class AcpChatTurnCoordinator {

    interface Host {
        Object stateLock();
        Path workspacePath();
        HarnessRuntimeOrchestrator harnessOrchestrator();
        boolean isClosed();
        String formatEpochHHMM(long epochMs);
        String safeMessage(Throwable ex);
        Map<String, Object> buildSessionSnapshotForSlot(TuiSessionSlot slot);
        void emitSlotEvent(TuiSessionSlot slot, String eventType, Map<String, Object> payload);
        void emitSessionsUpdated();
        void emitHarnessUpdated();
        boolean drainNextQueuedOnSlot(TuiSessionSlot slot);
    }

    private AcpChatTurnCoordinator() {
    }

    static boolean isExternalAcpSlot(TuiSessionSlot slot, String defaultRuntimeId, HarnessRuntimeOrchestrator orchestrator) {
        String rtId = firstNonBlank(slot == null ? null : slot.activeRuntimeId, defaultRuntimeId);
        if (isBlank(rtId) || "sdk-default".equals(rtId) || orchestrator == null) {
            return false;
        }
        Map<String, Object> rt = orchestrator.resolvePublicRuntimeById(rtId);
        return rt != null && HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(String.valueOf(rt.get("runtimeType")));
    }

    static boolean populateRuntimeSnapshot(Map<String, Object> map,
                                           TuiSessionSlot target,
                                           String defaultRuntimeId,
                                           String defaultRuntimeModel,
                                           HarnessRuntimeOrchestrator orchestrator) {
        String resolvedId = firstNonBlank(target == null ? null : target.activeRuntimeId, defaultRuntimeId);
        Map<String, Object> rt = (!isBlank(resolvedId) && !"sdk-default".equals(resolvedId) && orchestrator != null)
                ? orchestrator.resolvePublicRuntimeById(resolvedId) : null;
        boolean usingExternalAcp = rt != null
                && HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(String.valueOf(rt.get("runtimeType")));
        map.put("activeRuntimeId", usingExternalAcp ? String.valueOf(rt.get("id")) : "sdk-default");
        map.put("activeRuntimeName", usingExternalAcp ? String.valueOf(rt.get("name")) : "AI4J Agent");
        map.put("activeRuntimeType", usingExternalAcp ? HarnessRuntimeOrchestrator.RUNTIME_ACP : HarnessRuntimeOrchestrator.RUNTIME_SDK);
        map.put("activeRuntimeIcon", usingExternalAcp
                ? firstNonBlank(rt.get("icon") == null ? null : String.valueOf(rt.get("icon")), "acp")
                : "ai4j");
        if (usingExternalAcp) {
            String rtModel = firstNonBlank(target == null ? null : target.activeRuntimeModel, defaultRuntimeModel,
                    rt.get("model") == null ? null : String.valueOf(rt.get("model")));
            if (!isBlank(rtModel)) {
                map.put("activeRuntimeModel", rtModel);
            }
            if (rt.get("models") instanceof List) {
                map.put("activeRuntimeModels", rt.get("models"));
            }
        }
        return usingExternalAcp;
    }

    static String[] applySetRuntime(ObjectNode params,
                                    TuiSessionSlot activeSlot,
                                    Object stateLock,
                                    HarnessRuntimeOrchestrator orchestrator) {
        String requestedId = params == null ? null : trimToNull(CliJson.getString(params, "runtimeId"));
        String requestedModel = params == null ? null : trimToNull(CliJson.getString(params, "model"));
        boolean switchToBuiltin = isBlank(requestedId) || "sdk-default".equalsIgnoreCase(requestedId) || "ai4j-acp".equalsIgnoreCase(requestedId);
        Map<String, Object> targetRt = null;
        if (!switchToBuiltin) {
            targetRt = orchestrator == null ? null : orchestrator.resolvePublicRuntimeById(requestedId);
            if (targetRt == null) {
                throw new IllegalArgumentException("Unknown runtimeId: " + requestedId);
            }
            if (!HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(String.valueOf(targetRt.get("runtimeType")))) {
                throw new IllegalArgumentException("Only built-in AI4J SDK or external ACP runtimes can drive main chat: " + requestedId);
            }
        }
        String nextDefaultId = null;
        String nextDefaultModel = null;
        synchronized (stateLock) {
            if (switchToBuiltin) {
                activeSlot.closeAcpBridgeQuietly();
                activeSlot.activeRuntimeId = null;
                activeSlot.activeRuntimeModel = null;
            } else {
                String prevId = activeSlot.activeRuntimeId;
                if (prevId != null && !prevId.equals(requestedId)) {
                    activeSlot.closeAcpBridgeQuietly();
                }
                String resolvedModel = firstNonBlank(requestedModel,
                        targetRt.get("model") == null ? null : String.valueOf(targetRt.get("model")));
                activeSlot.activeRuntimeId = requestedId;
                activeSlot.activeRuntimeModel = resolvedModel;
                nextDefaultId = requestedId;
                nextDefaultModel = resolvedModel;
            }
        }
        return new String[]{nextDefaultId, nextDefaultModel};
    }

    static void executeAcpChatTurn(final Host host,
                                   final TuiSessionSlot slot,
                                   final String runtimeId,
                                   final String requestedModel,
                                   final String displayInput,
                                   final String attachmentContext,
                                   final String injectedSkillXml,
                                   final String expandedInput,
                                   final int turnNum,
                                   final long promptSubmittedAtMs) {
        StringBuilder acpPrompt = new StringBuilder();
        if (!isBlank(attachmentContext)) {
            acpPrompt.append(attachmentContext).append("\n");
        }
        if (!isBlank(injectedSkillXml)) {
            acpPrompt.append(injectedSkillXml).append("\n\n");
        }
        if (!isBlank(expandedInput)) {
            acpPrompt.append(expandedInput);
        } else if (!isBlank(attachmentContext)) {
            acpPrompt.append("Please inspect the attached content and respond.");
        }

        final String turnId = "acp-turn-" + UUID.randomUUID().toString().substring(0, 8);
        final long startMs = System.currentTimeMillis();
        final AtomicLong firstDeltaMs = new AtomicLong(-1L);
        final AtomicLong lastLiveStatusPushMs = new AtomicLong(0L);
        final StringBuilder thinkingBuf = new StringBuilder();
        final StringBuilder textBuf = new StringBuilder();

        HarnessRuntimeOrchestrator orchestrator = host.harnessOrchestrator();
        Map<String, Object> hydrated = orchestrator == null ? null : orchestrator.resolveHydratedRuntimeById(runtimeId);
        if (hydrated == null) {
            synchronized (host.stateLock()) {
                slot.busy = false;
                slot.activePromptControl = null;
                slot.activeTurnId = null;
            }
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("message", "ACP runtime instance not found: " + runtimeId);
            host.emitSlotEvent(slot, "error", err);
            host.emitSlotEvent(slot, "session.status", host.buildSessionSnapshotForSlot(slot));
            host.emitSessionsUpdated();
            return;
        }

        final String effectiveModel = firstNonBlank(requestedModel,
                hydrated.get("model") == null ? null : String.valueOf(hydrated.get("model")),
                hydrated.get("name") == null ? runtimeId : String.valueOf(hydrated.get("name")));

        slot.activeTurnId = turnId;
        slot.trajectoryLedger.bindTurnIdForTurnNumber(turnNum, turnId);
        slot.beginLiveTurn(turnId, displayInput, host.formatEpochHHMM(startMs));
        long prepMs = promptSubmittedAtMs > 0L ? Math.max(0L, startMs - promptSubmittedAtMs) : 0L;
        slot.trajectoryLedger.recordPrepDuration(prepMs);

        Map<String, Object> startedData = new LinkedHashMap<String, Object>();
        startedData.put("sessionId", slot.sessionId());
        startedData.put("turnId", turnId);
        startedData.put("input", displayInput);
        startedData.put("prepMs", Long.valueOf(prepMs));
        startedData.put("timestamp", Long.valueOf(startMs));
        startedData.put("runtimeId", runtimeId);
        host.emitSlotEvent(slot, "turn.started", startedData);
        host.emitSlotEvent(slot, "session.status", host.buildSessionSnapshotForSlot(slot));
        host.emitSessionsUpdated();

        boolean followUpStarted = false;
        try {
            AcpChatSessionBridge bridge;
            synchronized (host.stateLock()) {
                if (slot.acpChatBridge == null) {
                    slot.acpChatBridge = new AcpChatSessionBridge();
                }
                bridge = slot.acpChatBridge;
            }
            AcpChatSessionBridge.PromptTurnResult res = bridge.executePrompt(
                    hydrated,
                    host.workspacePath(),
                    orchestrator.getConfigDir(),
                    acpPrompt.toString(),
                    requestedModel,
                    new AcpChatSessionBridge.StreamListener() {
                        @Override
                        public void onThinkingDelta(String delta) {
                            long now = System.currentTimeMillis();
                            firstDeltaMs.compareAndSet(-1L, now);
                            thinkingBuf.append(delta);
                            slot.appendLiveThinking(delta);
                            Map<String, Object> d = new LinkedHashMap<String, Object>();
                            d.put("turnId", turnId);
                            d.put("step", Integer.valueOf(1));
                            d.put("delta", delta);
                            host.emitSlotEvent(slot, "thinking.delta", d);
                        }

                        @Override
                        public void onTextDelta(String delta) {
                            long now = System.currentTimeMillis();
                            firstDeltaMs.compareAndSet(-1L, now);
                            textBuf.append(delta);
                            slot.appendLiveText(delta);
                            Map<String, Object> d = new LinkedHashMap<String, Object>();
                            d.put("turnId", turnId);
                            d.put("step", Integer.valueOf(1));
                            d.put("delta", delta);
                            host.emitSlotEvent(slot, "assistant.delta", d);
                            if (now - lastLiveStatusPushMs.get() >= 1200L) {
                                lastLiveStatusPushMs.set(now);
                                host.emitSlotEvent(slot, "session.status", host.buildSessionSnapshotForSlot(slot));
                            }
                        }

                        @Override
                        public void onToolStart(String callId, String verb, String target, String arguments) {
                            slot.toolStartTimes.put(callId, Long.valueOf(System.currentTimeMillis()));
                            slot.recordLiveToolStart(callId, verb, target, arguments);
                            Map<String, Object> d = new LinkedHashMap<String, Object>();
                            d.put("turnId", turnId);
                            d.put("step", Integer.valueOf(1));
                            d.put("callId", callId);
                            d.put("tool", verb);
                            d.put("verb", verb);
                            d.put("target", target);
                            host.emitSlotEvent(slot, "tool.started", d);
                        }

                        @Override
                        public void onToolFinish(String callId, String summary, String rawOutput, boolean failed) {
                            Long t0 = slot.toolStartTimes.remove(callId);
                            long dur = t0 == null ? 0L : Math.max(0L, System.currentTimeMillis() - t0.longValue());
                            slot.recordLiveToolFinish(callId, summary, rawOutput, failed, dur);
                            Map<String, Object> d = new LinkedHashMap<String, Object>();
                            d.put("turnId", turnId);
                            d.put("step", Integer.valueOf(1));
                            d.put("callId", callId);
                            d.put("summary", summary);
                            d.put("failed", Boolean.valueOf(failed));
                            d.put("durationMs", Long.valueOf(dur));
                            host.emitSlotEvent(slot, "tool.finished", d);
                        }
                    }
            );

            long endMs = System.currentTimeMillis();
            long ttft = firstDeltaMs.get() > 0L ? Math.max(0L, firstDeltaMs.get() - startMs) : -1L;
            String finalOutput = !isBlank(res.output) ? res.output : textBuf.toString();
            String finalThinking = !isBlank(res.thinking) ? res.thinking : thinkingBuf.toString();
            List<Map<String, Object>> completedEntries = slot.trajectoryLedger.recordAssistantCompletedEntries(
                    turnNum, slot.trajectoryLedger.nextRequestNumber(), turnId, effectiveModel,
                    finalThinking, finalOutput, startMs, ttft, Math.max(0L, endMs - startMs), 0L, false, false);
            for (Map<String, Object> entry : completedEntries) {
                host.emitSlotEvent(slot, "trajectory.entry", entry);
            }

            Map<String, Object> completed = new LinkedHashMap<String, Object>();
            completed.put("sessionId", slot.sessionId());
            completed.put("turnId", turnId);
            completed.put("output", finalOutput);
            completed.put("thinking", finalThinking);
            completed.put("durationMs", Long.valueOf(Math.max(0L, endMs - startMs)));
            completed.put("runtimeId", runtimeId);
            completed.put("cancelled", Boolean.valueOf(res.cancelled));
            host.emitSlotEvent(slot, "turn.completed", completed);
        } catch (Exception ex) {
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("turnId", turnId);
            err.put("message", host.safeMessage(ex));
            host.emitSlotEvent(slot, "error", err);
        } finally {
            synchronized (host.stateLock()) {
                slot.busy = false;
                slot.activePromptControl = null;
                slot.activeTurnId = null;
                slot.clearLiveTurn();
            }
            host.emitSlotEvent(slot, "session.status", host.buildSessionSnapshotForSlot(slot));
            if (!host.isClosed() && !slot.queuedPrompts.isEmpty()) {
                followUpStarted = host.drainNextQueuedOnSlot(slot);
            }
            if (!followUpStarted) {
                host.emitSessionsUpdated();
            }
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!isBlank(v)) return v.trim();
        }
        return null;
    }
}
