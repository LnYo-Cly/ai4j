package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.plugin.PluginManagerService;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Handles built-in Studio slash command preprocessing ({@code /plan}, {@code /goal}) and
 * 0-token execution of live Java {@code ExtensionCommand} handlers (such as {@code /da}).
 */
final class ExtensionSlashCommandRunner {

    interface Host {
        void setActivePlanMode(boolean enabled);
        void emitSessionStatus();
        void emitSlotEvent(String eventType, Map<String, Object> data);
        void setActiveTurnId(String turnId);
        void finishExtensionTurn(boolean drainQueue);
        String slotSessionId();
        TrajectoryLedger trajectoryLedger();
        HarnessControlPlaneService harnessControlPlane();
        PluginManagerService pluginManager();
        Path workspacePath();
    }

    static final class SlashPreprocessResult {
        final Map<String, Object> immediateResponse;
        final String effectiveUserInput;

        private SlashPreprocessResult(Map<String, Object> immediateResponse, String effectiveUserInput) {
            this.immediateResponse = immediateResponse;
            this.effectiveUserInput = effectiveUserInput;
        }
    }

    private ExtensionSlashCommandRunner() {
    }

    static SlashPreprocessResult preprocessBuiltins(String rawInput, Host host) {
        if ("/plan".equalsIgnoreCase(rawInput) || "/plan on".equalsIgnoreCase(rawInput)) {
            host.setActivePlanMode(true);
            host.emitSessionStatus();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("accepted", Boolean.TRUE);
            out.put("planMode", Boolean.TRUE);
            out.put("commandHandled", Boolean.TRUE);
            return new SlashPreprocessResult(out, rawInput);
        }
        if ("/plan off".equalsIgnoreCase(rawInput)) {
            host.setActivePlanMode(false);
            host.emitSessionStatus();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("accepted", Boolean.TRUE);
            out.put("planMode", Boolean.FALSE);
            out.put("commandHandled", Boolean.TRUE);
            return new SlashPreprocessResult(out, rawInput);
        }
        String effectiveUserInput = rawInput;
        if (rawInput.toLowerCase(Locale.ROOT).startsWith("/plan ")) {
            host.setActivePlanMode(true);
            effectiveUserInput = rawInput.substring(6).trim();
        } else if (rawInput.toLowerCase(Locale.ROOT).startsWith("/goal ")) {
            String goalArg = rawInput.substring(6).trim();
            if ("pause".equalsIgnoreCase(goalArg) || "resume".equalsIgnoreCase(goalArg) || "clear".equalsIgnoreCase(goalArg)) {
                ObjectNode gParams = CliJson.newObject();
                gParams.put("operation", goalArg.toLowerCase(Locale.ROOT));
                if ("resume".equalsIgnoreCase(goalArg)) {
                    gParams.put("autoContinue", true);
                }
                Map<String, Object> gRes = host.harnessControlPlane().handleGoalTool(gParams);
                host.emitSessionStatus();
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("accepted", Boolean.TRUE);
                out.put("commandHandled", Boolean.TRUE);
                out.put("goal", gRes.get("goal"));
                return new SlashPreprocessResult(out, rawInput);
            }
            if (!goalArg.isEmpty()) {
                ObjectNode gParams = CliJson.newObject();
                gParams.put("operation", "set");
                gParams.put("title", goalArg);
                gParams.put("autoContinue", true);
                gParams.put("maxGoalRounds", 5);
                host.harnessControlPlane().handleGoalTool(gParams);
                effectiveUserInput = "<goal_activated>\nActive Goal set (autoContinue=true, maxGoalRounds=5): "
                        + goalArg
                        + "\nBegin advancing this goal. Call `goal_manage(operation=\"complete\")` once all acceptance criteria are verified, or `goal_manage(operation=\"block\", reason=...)` if blocked.\n</goal_activated>\n"
                        + goalArg;
            }
        }
        return new SlashPreprocessResult(null, effectiveUserInput);
    }

    static Map<String, Object> buildAcceptedCommandResponse() {
        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("accepted", Boolean.TRUE);
        resp.put("extensionCommand", Boolean.TRUE);
        return resp;
    }

    static Map<String, Object> buildQueuedResponse(Map<String, Object> item, int queueSize) {
        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("accepted", Boolean.TRUE);
        resp.put("queued", Boolean.TRUE);
        resp.put("item", item);
        resp.put("queueSize", Integer.valueOf(queueSize));
        return resp;
    }

    static String extractActiveExtensionCommandToken(String input, PluginManagerService pluginManager) {
        if (input == null || !input.startsWith("/") || pluginManager == null) {
            return null;
        }
        String firstToken = input.split("\\s+")[0];
        return pluginManager.hasActiveExtensionSlashCommand(firstToken) ? firstToken : null;
    }

    static String extractArguments(String input, String firstToken) {
        if (input == null || firstToken == null || input.length() <= firstToken.length()) {
            return "";
        }
        return input.substring(firstToken.length()).trim();
    }

    static void runExtensionCommandTurn(String rawInput,
                                        String slashCommand,
                                        String rawArguments,
                                        long submittedAtMs,
                                        Host host) {
        final String turnId = "cmd-" + UUID.randomUUID().toString().substring(0, 8);
        final TrajectoryLedger ledger = host.trajectoryLedger();
        final int turnNumber = ledger.nextTurnNumber();
        final String sid = host.slotSessionId();
        final String cmdModel = "plugin:" + (slashCommand.startsWith("/") ? slashCommand.substring(1) : slashCommand);
        host.setActiveTurnId(turnId);

        Map<String, Object> started = new LinkedHashMap<String, Object>();
        started.put("turnId", turnId);
        if (sid != null && !sid.trim().isEmpty()) {
            started.put("sessionId", sid);
        }
        started.put("input", rawInput);
        host.emitSlotEvent("turn.started", started);
        host.emitSlotEvent("trajectory.entry", ledger.recordUserInput(
                turnNumber, turnId, rawInput, Collections.<Map<String, Object>>emptyList()));

        long startedAtMs = System.currentTimeMillis();
        String output = null;
        Throwable failure = null;
        try {
            output = host.pluginManager().executeExtensionSlashCommand(slashCommand, rawArguments, host.workspacePath());
        } catch (Throwable ex) {
            failure = ex;
        }
        long durationMs = Math.max(0L, System.currentTimeMillis() - startedAtMs);

        try {
            if (failure != null) {
                Map<String, Object> err = new LinkedHashMap<String, Object>();
                err.put("turnId", turnId);
                if (sid != null && !sid.trim().isEmpty()) {
                    err.put("sessionId", sid);
                }
                String msg = failure.getMessage() == null || failure.getMessage().trim().isEmpty()
                        ? failure.getClass().getSimpleName()
                        : failure.getMessage();
                err.put("message", "Command " + slashCommand + " failed: " + msg);
                host.emitSlotEvent("turn.failed", err);
            } else {
                String safeOutput = output == null ? "" : output;
                List<Map<String, Object>> completedEntries = ledger.recordAssistantCompletedEntries(
                        turnNumber,
                        ledger.nextRequestNumber(),
                        turnId,
                        cmdModel,
                        null,
                        safeOutput,
                        submittedAtMs,
                        durationMs,
                        durationMs,
                        0L,
                        false,
                        false
                );
                for (Map<String, Object> entry : completedEntries) {
                    host.emitSlotEvent("trajectory.entry", entry);
                }
                Map<String, Object> usage = new LinkedHashMap<String, Object>();
                usage.put("inputTokens", Long.valueOf(0L));
                usage.put("uncachedInputTokens", Long.valueOf(0L));
                usage.put("cacheReadTokens", Long.valueOf(0L));
                usage.put("outputTokens", Long.valueOf(0L));
                usage.put("totalTokens", Long.valueOf(0L));
                usage.put("reasoningTokens", Long.valueOf(0L));
                usage.put("estimatedCostUsd", Double.valueOf(0.0d));

                Map<String, Object> completed = new LinkedHashMap<String, Object>();
                completed.put("turnId", turnId);
                if (sid != null && !sid.trim().isEmpty()) {
                    completed.put("sessionId", sid);
                }
                completed.put("output", safeOutput);
                completed.put("durationMs", Long.valueOf(durationMs));
                completed.put("model", cmdModel);
                completed.put("provider", "plugin");
                completed.put("usage", usage);
                host.emitSlotEvent("turn.completed", completed);
            }
        } finally {
            host.finishExtensionTurn(true);
        }
    }
}
