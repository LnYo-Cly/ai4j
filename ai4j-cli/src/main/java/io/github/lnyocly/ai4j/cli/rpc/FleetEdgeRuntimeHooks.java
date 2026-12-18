package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.interceptor.ToolCallDecision;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.EscalationRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEscalateSpec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Fleet Edge execution hooks plugged into the local SDK runtime:
 * <ul>
 *   <li>write-before lease fencing: blocks any mutating tool after {@code EPOCH_FENCED} / cancel / revoke;</li>
 *   <li>forced read-only tool whitelist for Reviewer / read-only agent packages;</li>
 *   <li>unattended {@code ask_user} and high-risk approval bridging to Hub Escalations;</li>
 *   <li>Hub downlink {@code steer} consumption before each model request.</li>
 * </ul>
 */
final class FleetEdgeRuntimeHooks {

    private static final Set<String> ASK_USER_TOOLS = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList("ask_user", "askuser", "user_question", "ask_question", "clarify")));
    private static final Set<String> APPROVAL_TOOLS = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList("request_approval", "approval", "confirm_action",
                    "dangerous_command", "approve_tool")));

    private static final ThreadLocal<RuntimeState> CURRENT = new ThreadLocal<RuntimeState>();

    private FleetEdgeRuntimeHooks() {
    }

    static final class RuntimeState {
        final FleetEdgeWorkerRunner.ExecutionContext context;
        final EdgeAgentIdentityPackage.AgentDispatchPlan plan;
        final HarnessCommandGateway gateway;
        final String taskId;
        final String scopeKey;

        RuntimeState(FleetEdgeWorkerRunner.ExecutionContext context,
                     EdgeAgentIdentityPackage.AgentDispatchPlan plan,
                     HarnessCommandGateway gateway,
                     String taskId,
                     String scopeKey) {
            this.context = context;
            this.plan = plan;
            this.gateway = gateway;
            this.taskId = taskId;
            this.scopeKey = scopeKey;
        }

        String bridgeEscalation(String question, List<String> options, String recommend, String reason) {
            if (question == null || question.trim().isEmpty()) {
                return null;
            }
            String q = question.trim();
            List<String> safeOptions = new ArrayList<String>();
            if (options != null) {
                for (String o : options) {
                    if (o != null && !o.trim().isEmpty()) {
                        safeOptions.add(o.trim());
                    }
                }
            }
            if (context != null) {
                String id = context.raiseEscalation(q, safeOptions, recommend, reason);
                if (id != null && !id.trim().isEmpty()) {
                    return id;
                }
            }
            if (gateway == null || taskId == null) {
                return null;
            }
            try {
                HarnessEscalateSpec spec = HarnessEscalateSpec.builder()
                        .scopeKey(scopeKey)
                        .taskId(taskId)
                        .question(q)
                        .recommend(recommend)
                        .reason(reason)
                        .options(safeOptions)
                        .createWait(false)
                        .metadata(Collections.<String, Object>singletonMap("source", "edge_unattended_bridge"))
                        .build();
                EscalationRecord record = gateway.escalate(spec, HarnessActor.system("edge-executor"));
                return record == null ? null : record.getEscalationId();
            } catch (RuntimeException ignored) {
                return null;
            }
        }
    }

    static RuntimeState begin(FleetEdgeWorkerRunner.ExecutionContext context,
                              EdgeAgentIdentityPackage.AgentDispatchPlan plan,
                              HarnessCommandGateway gateway,
                              String taskId,
                              String scopeKey) {
        RuntimeState previous = CURRENT.get();
        CURRENT.set(new RuntimeState(context, plan, gateway, taskId, scopeKey));
        return previous;
    }

    static void end(RuntimeState previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    static AgentPrompt beforeModelRequest(AgentPrompt prompt,
                                          LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) {
        RuntimeState state = CURRENT.get();
        if (state == null || state.context == null) {
            return prompt;
        }
        FleetEdgeWorkerRunner.ExecutionContext ctx = state.context;
        if (ctx.isAuthRevoked()) {
            throw new LocalWorkerRuntimeSupport.WorkerCancelledException(
                    "FLEET_AUTH_REVOKED before model request");
        }
        if (ctx.isFenced()) {
            throw new LocalWorkerRuntimeSupport.WorkerCancelledException(
                    "FLEET_EPOCH_FENCED before model request: " + ctx.getCancellationReason());
        }
        if (ctx.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new LocalWorkerRuntimeSupport.WorkerCancelledException(
                    "FLEET_CANCELLED before model request" + (ctx.getCancellationReason() == null
                            ? "" : (": " + ctx.getCancellationReason())));
        }
        List<String> steers = ctx.drainPendingSteers();
        if (steers == null || steers.isEmpty() || prompt == null) {
            return prompt;
        }
        StringBuilder steerText = new StringBuilder();
        for (String steer : steers) {
            if (steer == null || steer.trim().isEmpty()) {
                continue;
            }
            if (steerText.length() > 0) {
                steerText.append('\n');
            }
            steerText.append("[HARNESS_STEER]: ").append(steer.trim());
            if (handle != null) {
                handle.steersConsumed.incrementAndGet();
            }
        }
        if (steerText.length() == 0) {
            return prompt;
        }
        Map<String, Object> reportMeta = new LinkedHashMap<String, Object>();
        reportMeta.put("steerCount", Integer.valueOf(steers.size()));
        reportMeta.put("instructions", steerText.toString());
        ctx.reportProgress("milestone", "Applied hub steer before next model step", reportMeta);
        String existing = prompt.getInstructions();
        String merged = existing == null || existing.trim().isEmpty()
                ? steerText.toString() : existing + "\n\n" + steerText.toString();
        return prompt.toBuilder().instructions(merged).build();
    }

    /**
     * Returns a decision when Fleet Edge policy settles the call itself, or {@code null} to let the
     * standard local lease guard decide.
     */
    static ToolCallDecision beforeToolCall(AgentToolCall call,
                                           LocalWorkerRuntimeSupport.ActiveWorkerHandle handle) {
        RuntimeState state = CURRENT.get();
        if (state == null) {
            return null;
        }
        String toolName = call == null || call.getName() == null
                ? "" : call.getName().trim().toLowerCase(Locale.ROOT);
        FleetEdgeWorkerRunner.ExecutionContext ctx = state.context;
        if (ctx != null) {
            if (ctx.isAuthRevoked()) {
                return ToolCallDecision.block("FLEET_AUTH_REVOKED: execution stopped due to revoked credentials; tool `"
                        + toolName + "` denied.");
            }
            if (ctx.isFenced()) {
                return ToolCallDecision.block("HARNESS_LEASE_FENCED: EPOCH_FENCED ("
                        + (ctx.getCancellationReason() == null ? "lease superseded" : ctx.getCancellationReason())
                        + "); mutating tool `" + toolName + "` denied and local workspace preserved.");
            }
            if (ctx.isCancelled() || Thread.currentThread().isInterrupted()) {
                return ToolCallDecision.block("HARNESS_CANCELLED: execution cancelled ("
                        + (ctx.getCancellationReason() == null ? "cancelled" : ctx.getCancellationReason())
                        + ") before tool `" + toolName + "`.");
            }
        }
        EdgeAgentIdentityPackage.AgentDispatchPlan plan = state.plan;
        if (plan != null && !plan.isToolAllowed(toolName)) {
            return ToolCallDecision.block("HARNESS_TOOL_NOT_ALLOWED: tool `" + toolName
                    + "` is not permitted for agent `" + plan.agentId + "`"
                    + (plan.readOnly ? " (read-only reviewer whitelist)" : " (agent allowlist)") + ".");
        }
        if (isAskUserTool(toolName)) {
            String escalationId = bridgeAskUser(state, call, toolName);
            return ToolCallDecision.block("HARNESS_ESCALATION_RAISED: unattended `" + toolName
                    + "` bridged to Hub escalation" + (escalationId == null
                    ? " (no channel available; proceed with safest reversible assumption)"
                    : " `" + escalationId + "`") + ". Continue with the safest reversible default.");
        }
        if (isHighRiskApproval(toolName, call)) {
            String escalationId = bridgeHighRiskApproval(state, call, toolName);
            return ToolCallDecision.block("HARNESS_ESCALATION_RAISED: high-risk tool `" + toolName
                    + "` requires human approval; bridged to Hub escalation" + (escalationId == null
                    ? "" : " `" + escalationId + "`") + ". Do not execute it unattended.");
        }
        if (plan != null && plan.readOnly) {
            return ToolCallDecision.allow();
        }
        if (state.gateway == null || handle == null || handle.executionId == null
                || state.gateway.getExecution(handle.executionId) == null) {
            // Hub-claimed execution has no local gateway row; Fleet Edge lease fencing above is authoritative.
            return ToolCallDecision.allow();
        }
        return null;
    }

    static String bridgeAskUser(RuntimeState state, AgentToolCall call, String toolName) {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String question = args == null ? null : CliJson.getString(args, "question");
        if (question == null || question.trim().isEmpty()) {
            question = "Unattended Edge execution requested user input via `" + toolName + "`";
        }
        List<String> options = parseOptions(args);
        String recommend = args == null ? null : CliJson.getString(args, "recommend");
        String reason = "Unattended Edge execution cannot prompt a local user; bridged to Hub Escalation.";
        return state.bridgeEscalation(question, options, recommend, reason);
    }

    static String bridgeHighRiskApproval(RuntimeState state, AgentToolCall call, String toolName) {
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        String subject = args == null ? null : firstText(CliJson.getString(args, "command"),
                CliJson.getString(args, "question"), CliJson.getString(args, "path"));
        String question = "Approve high-risk tool `" + toolName + "`"
                + (subject == null ? "" : (": " + subject));
        List<String> options = new ArrayList<String>();
        options.add("approve");
        options.add("reject");
        String recommend = args == null ? null : CliJson.getString(args, "recommend");
        if (recommend == null) {
            recommend = "reject";
        }
        String reason = "Unattended Edge execution requested approval for high-risk tool `" + toolName + "`.";
        return state.bridgeEscalation(question, options, recommend, reason);
    }

    private static boolean isAskUserTool(String toolName) {
        return ASK_USER_TOOLS.contains(toolName);
    }

    private static boolean isHighRiskApproval(String toolName, AgentToolCall call) {
        if (APPROVAL_TOOLS.contains(toolName)) {
            return true;
        }
        ObjectNode args = CliJson.parseObjectOrNull(call == null ? null : call.getArguments());
        if (args == null) {
            return false;
        }
        return args.path("requiresApproval").asBoolean(false)
                || args.path("approvalRequired").asBoolean(false)
                || args.path("requireApproval").asBoolean(false);
    }

    private static List<String> parseOptions(ObjectNode args) {
        List<String> options = new ArrayList<String>();
        JsonNode arr = args == null ? null : args.get("options");
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                if (n != null && n.isTextual() && !n.asText().trim().isEmpty()) {
                    options.add(n.asText().trim());
                }
            }
        }
        return options;
    }

    private static String firstText(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }
}
