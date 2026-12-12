package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.CliProtocol;
import io.github.lnyocly.ai4j.harness.HarnessPrompts;
import io.github.lnyocly.ai4j.harness.HarnessToolNames;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Progressive Harness tool exposure, unified chat mode policy (DEF-RT-08), and D19 direct-execution
 * boundary policy.
 *
 * <p>Converges {@code standard}/{@code build}/{@code plan} and {@code harness} into a single
 * seamless conversational experience: lightweight Harness query/bootstrap tools stay available
 * directly in the default chat without forcing users to switch into a separate "HARNESS" mode,
 * while heavy orchestration and closeout governance tools expand automatically as soon as
 * Harness work is active in the workspace or engaged in the current session.</p>
 *
 * <p>Under D19 (aligned with D20 zero-jargon and D22 no-cost-budget rules), clear low- or
 * medium-risk requests default to direct execution without a blocking pre-confirmation prompt,
 * and execution pauses in-stream for confirmation only on the three explicit boundaries:
 * ambiguous requirements or major architectural trade-offs, explicit high-risk boundaries,
 * or explicit Plan Mode ({@code planMode == true}).</p>
 */
final class UnifiedChatHarnessPolicy {

    enum RiskLevel {
        LOW,
        MEDIUM,
        HIGH
    }

    enum ExecutionBoundary {
        DIRECT_EXECUTION,
        AMBIGUOUS_OR_MAJOR_TRADEOFF,
        HIGH_RISK_BOUNDARY,
        PLAN_MODE
    }

    /**
     * Explicit D19(b) high-risk boundaries requiring in-stream confirmation.
     * Per D22, spending/cost caps are intentionally excluded.
     */
    enum HighRiskCategory {
        EXTERNAL_PUBLIC_API_CHANGE("external public API changes"),
        DESTRUCTIVE_DATA_OPERATION("destructive data operations"),
        MAIN_MERGE_OR_RELEASE("merging to main or release"),
        LARGE_CROSS_MODULE_REFACTOR("large cross-module refactors");

        private final String description;

        HighRiskCategory(String description) {
            this.description = description;
        }

        String getDescription() {
            return description;
        }
    }

    static final class ExecutionPolicyDecision {
        private final boolean pauseForConfirmation;
        private final ExecutionBoundary boundary;
        private final HighRiskCategory highRiskCategory;
        private final String confirmationTool;
        private final String reason;

        private ExecutionPolicyDecision(boolean pauseForConfirmation,
                                        ExecutionBoundary boundary,
                                        HighRiskCategory highRiskCategory,
                                        String confirmationTool,
                                        String reason) {
            this.pauseForConfirmation = pauseForConfirmation;
            this.boundary = boundary;
            this.highRiskCategory = highRiskCategory;
            this.confirmationTool = confirmationTool;
            this.reason = reason;
        }

        boolean shouldPauseForConfirmation() {
            return pauseForConfirmation;
        }

        boolean isDirectExecution() {
            return !pauseForConfirmation && boundary == ExecutionBoundary.DIRECT_EXECUTION;
        }

        ExecutionBoundary getBoundary() {
            return boundary;
        }

        HighRiskCategory getHighRiskCategory() {
            return highRiskCategory;
        }

        String getConfirmationTool() {
            return confirmationTool;
        }

        String getReason() {
            return reason;
        }
    }

    private static final ExecutionPolicyDecision DIRECT_EXECUTION_DECISION = new ExecutionPolicyDecision(
            false,
            ExecutionBoundary.DIRECT_EXECUTION,
            null,
            null,
            "Clear low/medium-risk request: execute directly without blocking pre-confirmation."
    );

    private static final ExecutionPolicyDecision PLAN_MODE_DECISION = new ExecutionPolicyDecision(
            true,
            ExecutionBoundary.PLAN_MODE,
            null,
            TuiHostTools.TOOL_EXIT_PLAN_MODE,
            "Plan Mode is active: stay read-only and call exit_plan_mode to confirm before mutating edits."
    );

    private static final ExecutionPolicyDecision AMBIGUOUS_DECISION = new ExecutionPolicyDecision(
            true,
            ExecutionBoundary.AMBIGUOUS_OR_MAJOR_TRADEOFF,
            null,
            TuiHostTools.TOOL_ASK_USER,
            "Requirements are ambiguous or involve a major architectural trade-off: pause in-stream for concise confirmation."
    );

    private static final Set<String> MINIMAL_ALLOWED_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList("bash", TuiHostTools.TOOL_READ_IMAGE)
    ));

    private static final Set<String> PTC_EXPOSED_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    TuiHostTools.TOOL_RUN_CODE,
                    TuiHostTools.TOOL_SKILL,
                    TuiHostTools.TOOL_ASK_USER,
                    TuiHostTools.TOOL_TODO_WRITE,
                    TuiHostTools.TOOL_EXIT_PLAN_MODE,
                    TuiHostTools.TOOL_PRESENT
            )
    ));

    /**
     * Lightweight Harness tools always exposed in default STANDARD/CREATOR chat so casual Q&A
     * incurs minimal schema overhead while multi-step tasks can bootstrap governance seamlessly.
     */
    static final Set<String> LIGHTWEIGHT_HARNESS_TOOLS = Collections.unmodifiableSet(new HashSet<String>(
            Arrays.asList(
                    HarnessToolNames.CONTEXT_GET,
                    HarnessToolNames.TASK_MANAGE,
                    HarnessToolNames.FACT_RECORD,
                    HarnessToolNames.DECISION_PROPOSE,
                    HarnessRuntimeOrchestrator.TOOL_GOAL_MANAGE
            )
    ));

    private UnifiedChatHarnessPolicy() {
    }

    static boolean isLightweightHarnessTool(String name) {
        return name != null && LIGHTWEIGHT_HARNESS_TOOLS.contains(name);
    }

    static boolean isHarnessTool(String name) {
        return HarnessToolNames.isManagementTool(name) || HarnessRuntimeOrchestrator.isOrchestratorTool(name);
    }

    static boolean isHeavyHarnessTool(String name) {
        return isHarnessTool(name) && !isLightweightHarnessTool(name);
    }

    static List<Object> filterToolsForMode(List<Object> rawTools,
                                           String mode,
                                           CliProtocol protocol,
                                           String webSearchMode,
                                           boolean harnessExpanded) {
        if (rawTools == null || rawTools.isEmpty()) {
            return rawTools;
        }
        String normalizedMode = normalizeMode(mode);
        if ("minimal".equals(normalizedMode)) {
            List<Object> minimal = new ArrayList<Object>();
            for (Object item : rawTools) {
                String name = extractToolName(item);
                if (name != null && MINIMAL_ALLOWED_TOOLS.contains(name)) {
                    minimal.add(item);
                }
            }
            if (minimal.isEmpty()) {
                for (Object item : rawTools) {
                    String name = extractToolName(item);
                    if ("bash".equals(name) || "apply_patch".equals(name)) {
                        minimal.add(item);
                    }
                }
            }
            return minimal.isEmpty() ? rawTools : minimal;
        }
        if ("ptc".equals(normalizedMode)) {
            List<Object> ptc = new ArrayList<Object>();
            for (Object item : rawTools) {
                String name = extractToolName(item);
                if (name != null && PTC_EXPOSED_TOOLS.contains(name)) {
                    ptc.add(item);
                }
            }
            return ptc.isEmpty() ? rawTools : ptc;
        }

        String wsMode = webSearchMode == null ? "auto" : webSearchMode.trim().toLowerCase(Locale.ROOT);
        boolean useNativeWebSearch = ("auto".equals(wsMode) || "native".equals(wsMode))
                && (protocol == CliProtocol.RESPONSES || protocol == CliProtocol.MESSAGES || protocol == CliProtocol.GEMINI);
        boolean hideClientWebSearch = "off".equals(wsMode) || useNativeWebSearch;

        if ("harness".equals(normalizedMode)) {
            List<Object> harness = new ArrayList<Object>(rawTools.size());
            boolean changed = false;
            for (Object item : rawTools) {
                String name = extractToolName(item);
                if (hideClientWebSearch && TuiHostTools.TOOL_WEB_SEARCH.equals(name)) {
                    changed = true;
                    continue;
                }
                harness.add(item);
            }
            if (useNativeWebSearch) {
                addNativeWebSearchTool(harness, protocol);
                changed = true;
            }
            return changed ? harness : rawTools;
        }

        // Default unified STANDARD (including legacy build/plan/creator aliases):
        // Expose plugin_create_and_load directly (still gated by requestPluginCreateApproval),
        // keep lightweight Harness bootstrap/query tools always on, and progressively expand
        // heavy orchestration/closeout tools when Harness work is active or engaged.
        List<Object> filtered = new ArrayList<Object>(rawTools.size());
        boolean changed = false;
        for (Object item : rawTools) {
            String name = extractToolName(item);
            if (TuiHostTools.TOOL_RUN_CODE.equals(name)
                    || (!harnessExpanded && isHeavyHarnessTool(name))
                    || (hideClientWebSearch && TuiHostTools.TOOL_WEB_SEARCH.equals(name))) {
                changed = true;
                continue;
            }
            filtered.add(item);
        }
        if (useNativeWebSearch) {
            addNativeWebSearchTool(filtered, protocol);
            changed = true;
        }
        return changed ? filtered : rawTools;
    }

    static boolean isPlanMode(String mode, boolean planModeFlag) {
        return planModeFlag || (mode != null && "plan".equalsIgnoreCase(mode.trim()));
    }

    static ExecutionPolicyDecision evaluateExecutionBoundary(boolean planModeActive,
                                                             boolean ambiguousOrMajorTradeoff,
                                                             HighRiskCategory highRiskCategory) {
        return evaluateExecutionBoundary(
                highRiskCategory != null ? RiskLevel.HIGH : RiskLevel.LOW,
                planModeActive,
                ambiguousOrMajorTradeoff,
                highRiskCategory
        );
    }

    static ExecutionPolicyDecision evaluateExecutionBoundary(RiskLevel riskLevel,
                                                             boolean planModeActive,
                                                             boolean ambiguousOrMajorTradeoff,
                                                             HighRiskCategory highRiskCategory) {
        if (planModeActive) {
            return PLAN_MODE_DECISION;
        }
        if (highRiskCategory != null || riskLevel == RiskLevel.HIGH) {
            String detail = highRiskCategory != null
                    ? highRiskCategory.getDescription()
                    : "high-risk operation";
            return new ExecutionPolicyDecision(
                    true,
                    ExecutionBoundary.HIGH_RISK_BOUNDARY,
                    highRiskCategory,
                    TuiHostTools.TOOL_ASK_USER,
                    "High-risk boundary (" + detail + "): pause in-stream for explicit confirmation before proceeding."
            );
        }
        if (ambiguousOrMajorTradeoff) {
            return AMBIGUOUS_DECISION;
        }
        return DIRECT_EXECUTION_DECISION;
    }

    static ExecutionPolicyDecision evaluateExecutionBoundary(String mode,
                                                             boolean planModeFlag,
                                                             RiskLevel riskLevel,
                                                             boolean ambiguousOrMajorTradeoff,
                                                             HighRiskCategory highRiskCategory) {
        return evaluateExecutionBoundary(
                riskLevel,
                isPlanMode(mode, planModeFlag),
                ambiguousOrMajorTradeoff,
                highRiskCategory
        );
    }

    /**
     * Zero-Squad direct execution invariant (T09): the primary assistant never requires any
     * installed Squad to create/reuse a governed task, run direct execution, record evidence,
     * submit, and complete.
     */
    static boolean isZeroSquadDirectExecutionSupported() {
        return true;
    }

    static ExecutionPolicyDecision evaluateTaskMatchEntry(Map<String, Object> matchResponse,
                                                          boolean planModeActive,
                                                          RiskLevel riskLevel,
                                                          HighRiskCategory highRiskCategory) {
        boolean matchAmbiguous = false;
        if (matchResponse != null) {
            Object rec = matchResponse.get("recommendedAction");
            matchAmbiguous = HarnessTaskMatchSupport.ACTION_CONFIRM.equals(rec)
                    || Boolean.TRUE.equals(matchResponse.get("ambiguous"));
        }
        if (planModeActive) {
            return PLAN_MODE_DECISION;
        }
        if (highRiskCategory != null || riskLevel == RiskLevel.HIGH) {
            return evaluateExecutionBoundary(riskLevel, false, false, highRiskCategory);
        }
        if (matchAmbiguous) {
            return new ExecutionPolicyDecision(
                    true,
                    ExecutionBoundary.AMBIGUOUS_OR_MAJOR_TRADEOFF,
                    null,
                    TuiHostTools.TOOL_ASK_USER,
                    "Similar existing tasks found; ask in-conversation confirmation before reusing or creating a new task."
            );
        }
        return DIRECT_EXECUTION_DECISION;
    }

    static Map<String, Object> evaluateDirectExecutionPlan(int installedSquadCount,
                                                           Map<String, Object> matchResponse,
                                                           boolean planModeActive,
                                                           RiskLevel riskLevel,
                                                           HighRiskCategory highRiskCategory) {
        ExecutionPolicyDecision decision = evaluateTaskMatchEntry(
                matchResponse, planModeActive, riskLevel, highRiskCategory);
        String recommendedAction = matchResponse != null && matchResponse.get("recommendedAction") != null
                ? String.valueOf(matchResponse.get("recommendedAction"))
                : HarnessTaskMatchSupport.ACTION_CREATE_NEW;
        Object matchedTaskId = matchResponse == null ? null : matchResponse.get("matchedTaskId");
        Map<String, Object> plan = new LinkedHashMap<String, Object>();
        plan.put("zeroSquadSupported", Boolean.TRUE);
        plan.put("squadRequired", Boolean.FALSE);
        plan.put("installedSquadCount", Integer.valueOf(Math.max(0, installedSquadCount)));
        plan.put("directExecutionAllowed", Boolean.valueOf(decision.isDirectExecution()));
        plan.put("pauseForConfirmation", Boolean.valueOf(decision.shouldPauseForConfirmation()));
        plan.put("boundary", decision.getBoundary().name());
        if (decision.getConfirmationTool() != null) {
            plan.put("confirmationTool", decision.getConfirmationTool());
        }
        plan.put("recommendedAction", recommendedAction);
        if (matchedTaskId != null) {
            plan.put("matchedTaskId", matchedTaskId);
        }
        plan.put("reason", decision.getReason());
        return plan;
    }

    static String buildExecutionBoundaryPolicyAddon() {
        StringBuilder sb = new StringBuilder();
        sb.append("<execution_boundary_policy>\n")
                .append("Default Direct Execution: For clear low- or medium-risk requests, start executing immediately without blocking pre-confirmation prompts or unnecessary ceremony.\n")
                .append("Pause in-stream for confirmation ONLY on these 3 explicit boundaries:\n")
                .append("1. Ambiguous requirements or major architectural trade-offs (multiple valid directions with high rework impact, or a conflict with an active prior decision).\n")
                .append("2. High-risk boundaries: ");
        HighRiskCategory[] categories = HighRiskCategory.values();
        for (int i = 0; i < categories.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(categories[i].getDescription());
        }
        sb.append(".\n")
                .append("3. Explicit Plan Mode (`planMode == true`): stay read-only and call `exit_plan_mode` for approval before mutating edits.\n")
                .append("When pausing on a boundary, confirm concisely in the current conversation via `ask_user` (or `exit_plan_mode` in Plan Mode); never invent extra pre-start gates.\n")
                .append("</execution_boundary_policy>");
        return sb.toString();
    }

    static String buildModeSystemPromptAddon(String mode, boolean planModeActive, boolean harnessExpanded) {
        StringBuilder sb = new StringBuilder();
        String normalized = normalizeMode(mode);
        if ("harness".equals(normalized)) {
            sb.append("<preset name=\"HARNESS\">\n")
                    .append("HARNESS — Built on STANDARD + Durable Governance Control Plane.\n")
                    .append(HarnessPrompts.instructions()).append("\n")
                    .append(HarnessPrompts.fidelity()).append("\n")
                    .append("You inherit 100% of STANDARD daily tools (FS, shell/background jobs, web, read_image, present, worktree, `goal_manage`, `subagent`/`subagent_fork`) PLUS Harness governance & dispatch:\n")
                    .append("1. Use universal `goal_manage` to anchor long-running objectives and `subagent`/`subagent_fork` for lightweight isolated exploration.\n")
                    .append("2. For durable governed execution, use:\n")
                    .append("   - `harness_team_run`: multi-role Squad collaboration with Leader turn limit & synthesis.\n")
                    .append("   - `harness_dispatch_worker`: Task-bound CodingAgent Worker (default 40 steps + auto-compact) on `ai4j-sdk`, `acp`, or `a2a`. Supports `worktree: true` (default for async Git workers), `async: true`, and `verifyCommand` (hard shell verification gate + automatic git diff Evidence).\n")
                    .append("   - `harness_worker_wait`: await one or more async workers (`activityIds`, `mode=all|any`) and gather outputs, worktree branches, git diff stats, and verification exit codes.\n")
                    .append("   - `harness_worktree_merge`: inspect diff (`dryRun: true`), auto-commit isolated worktree edits, merge back into main branch (safe `--abort` on conflict), remove temporary worktree/branch, and record durable `git-merge` Evidence.\n")
                    .append("   - `harness_dispatch_reviewer`: independent read-only closeout reviewer evaluating real git diff and machine verification command evidence (non-zero verify exit deterministically enforces `CHANGES_REQUESTED`).\n")
                    .append("3. Manage tasks, facts, decisions, evidence, and submissions via built-in `harness_*` tools; when an explicit external `ha` CLI workflow is requested, follow `ha capabilities --json`.\n")
                    .append("4. Closeout gates follow the active profile (`standard` default; `strict` requires Human/Owner `ContentPinnedConsent`).\n")
                    .append("</preset>");
        } else if ("minimal".equals(normalized)) {
            sb.append("<preset name=\"MINIMAL\">\n")
                    .append("Only atomic bash and read_image tools are enabled. Solve the task directly and concisely without boilerplate.\n")
                    .append("</preset>");
        } else if ("ptc".equals(normalized)) {
            sb.append("<preset name=\"PTC\">\n")
                    .append("Programmatic Tool Calling: prefer calling `run_code` (Python or JavaScript) to orchestrate workspace, background job, web, subagent, plugin, and MCP tools in ONE turn.\n")
                    .append("Inside `run_code`, `tools` is pre-imported: `tools.list_tools()`, `tools.call(name, args_dict)`, `tools.call_many([(name, args), ...])`.\n")
                    .append("Filter and aggregate large outputs inside your script, and `print()` only the concise synthesized result.\n")
                    .append("</preset>");
        } else if ("creator".equals(normalized)) {
            sb.append("<preset name=\"CREATOR\">\n")
                    .append("Cordis Self-Extending Meta-Agent on STANDARD: you have all STANDARD tools plus `runtime_inspect`, `plugin_manager`, and `plugin_create_and_load`.\n")
                    .append("You can author, live-compile (Java 8 `Ai4jExtension`), and hot-load global plugins into `~/.ai4j/plugins/<id>/` with Java tools, TUI TSX slots, Desktop GUI ESM slot bundles (`guiSlotCode`), Skills, and slash commands.\n")
                    .append("</preset>");
        } else {
            sb.append("<preset name=\"STANDARD\">\n")
                    .append("Full daily engineering & research toolkit is active: FS/Shell, async background jobs (`job_start`/`job_list`/`job_output`/`job_kill` or `bash(run_in_background=true)`), ")
                    .append("web tools (`web_fetch`/`web_search`), multimodal `read_image`, deliverable cards (`present`), git worktrees (`enter_worktree`/`exit_worktree`), ")
                    .append("active `goal_manage`, lightweight `subagent`/`subagent_fork`/`list_agents`/`send_message`/`wait_agent`, ")
                    .append("and on-demand plugin authoring via `runtime_inspect`, `plugin_manager`, and approval-gated `plugin_create_and_load`.\n")
                    .append("Seamless Built-in Harness: casual Q&A and tiny one-off edits need zero Harness ceremony. ")
                    .append("For multi-step engineering work, durable facts/decisions, or delegated execution, use `harness_context_get`, `harness_task_manage`, `harness_fact_record`, and `harness_decision_propose` directly in this chat.");
            if (harnessExpanded) {
                sb.append("\nActive Harness Governance Expanded: you also have full orchestration & closeout tools (`harness_dispatch_worker`, `harness_worker_wait`, `harness_worktree_merge`, `harness_dispatch_reviewer`, `harness_team_run`, `harness_evidence_record`, `harness_relation_manage`, `harness_control_request`, `harness_submission_request`).");
            }
            sb.append("\n</preset>");
        }

        sb.append("\n\n").append(buildExecutionBoundaryPolicyAddon());

        if (planModeActive) {
            sb.append("\n\n<plan_mode_overlay>\n")
                    .append("Plan Mode is active (read-only analysis, KV prefix cache preserved). ")
                    .append("Do not perform mutating edits or shell writes while Plan Mode is active. ")
                    .append("Inspect files, search, and synthesize a clear implementation plan, then call `exit_plan_mode(summary=..., plan=...)` to obtain user approval before executing.\n")
                    .append("</plan_mode_overlay>");
        }
        return sb.toString();
    }

    static String normalizeMode(String mode) {
        if (mode == null || mode.trim().isEmpty()) {
            return "standard";
        }
        String lower = mode.trim().toLowerCase(Locale.ROOT);
        return ("build".equals(lower) || "plan".equals(lower)) ? "standard" : lower;
    }

    static String extractToolName(Object toolObj) {
        if (toolObj instanceof Tool) {
            Tool t = (Tool) toolObj;
            return t.getFunction() == null ? null : t.getFunction().getName();
        }
        if (toolObj instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) toolObj;
            Object direct = m.get("name");
            if (direct instanceof String) {
                return (String) direct;
            }
            Object fn = m.get("function");
            if (fn instanceof Map) {
                Object fnName = ((Map<?, ?>) fn).get("name");
                if (fnName instanceof String) {
                    return (String) fnName;
                }
            }
        }
        return null;
    }

    private static void addNativeWebSearchTool(List<Object> tools, CliProtocol protocol) {
        if (protocol == CliProtocol.RESPONSES) {
            Map<String, Object> nativeSearch = new LinkedHashMap<String, Object>();
            nativeSearch.put("type", "web_search_preview");
            tools.add(nativeSearch);
        } else if (protocol == CliProtocol.MESSAGES) {
            Map<String, Object> nativeSearch = new LinkedHashMap<String, Object>();
            nativeSearch.put("type", "web_search_20250305");
            nativeSearch.put("name", "web_search");
            tools.add(nativeSearch);
        } else if (protocol == CliProtocol.GEMINI) {
            Map<String, Object> nativeSearch = new LinkedHashMap<String, Object>();
            nativeSearch.put("type", "google_search");
            tools.add(nativeSearch);
        }
    }
}
