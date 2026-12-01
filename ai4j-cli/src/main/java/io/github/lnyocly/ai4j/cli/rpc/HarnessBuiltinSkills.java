package io.github.lnyocly.ai4j.cli.rpc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in official Harness Anything aligned skills exposed through progressive disclosure
 * ({@code skill(name)} tool) so the main conversation can operate as a Harness CEO without
 * bloating the static system prompt. Workspace or plugin skills with the same name always
 * take precedence and override these defaults.
 */
final class HarnessBuiltinSkills {

    private HarnessBuiltinSkills() {
    }

    static List<Map<String, Object>> builtinSkills() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        list.add(skill(
                "harness-ceo",
                "主控编排（CEO）手册：按明确委托契约区分 SubAgent / Team / Dispatched Worker（SDK/ACP/A2A），监管派工、证据验收与 standard/strict 收口",
                HARNESS_CEO_CONTENT
        ));
        list.add(skill(
                "preset-creator",
                "工作流预设创建手册：将重复出现的任务流、检查门禁与领域验收沉淀为可复用 Preset 契约",
                PRESET_CREATOR_CONTENT
        ));
        list.add(skill(
                "vertical-creator",
                "非编码领域（Vertical）扩展手册：为调研、运维、客服、合规、数据、写作等业务线定义实体 Schema 与验收标准",
                VERTICAL_CREATOR_CONTENT
        ));
        return list;
    }

    private static Map<String, Object> skill(String name, String description, String content) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("name", name);
        m.put("description", description);
        m.put("source", "builtin:harness");
        m.put("inlineContent", content);
        return m;
    }

    private static final String HARNESS_CEO_CONTENT =
            "# Harness 主控编排（CEO 模式）\n\n"
            + "你作为当前会话的 **主控（CEO）**，对从用户请求到验证交付的最终结果负责。\n\n"
            + "## 一、三类多智能体原语的清晰分工（不要混用）\n"
            + "1. **SubAgent（通用 `subagent` / `subagent_fork`）**：轻量、隔离上下文的短周期子代理。适合快速代码/文档调研、局部核验、并行信息收集；不创建持久 Task 租约，同步返回精炼摘要。\n"
            + "2. **Team Agent / Squad（`harness_team_run`）**：多角色协作小队（Leader/Commander + 多名成员）。适合需要多视角碰撞、共享协作结论、带 Leader 回合预算收敛的复杂分析或跨线方案。\n"
            + "3. **Dispatched Worker（`harness_dispatch_worker` + `harness_worker_wait`）**：绑定到持久 Harness Task 与 Execution Lease 的独立执行者（默认 40 步 + 自动上下文压缩）。支持 `worktree: true` 自动在 `.worktrees/task-<id>` 隔离分支编码、`async: true` 并行扇出多 Worker 后用 `harness_worker_wait` 汇聚、以及 `verifyCommand` 自动跑测试/构建命令并把真实退出码与 `git diff` 固化为机器可信 Evidence。底层可选 `ai4j-sdk`、`acp`（`claude` / `codex` / `dsh` / `opencode` / `gemini`）或 `a2a`（支持 SSE 流式）。\n\n"
            + "## 二、何时直做 vs 何时派工\n"
            + "- 小而明确的改动直接自己完成，避免为派工而派工。\n"
            + "- 当独立工作、上下文隔离、多视角复核或跨机器/第三方客户端能力带来的收益超过协调成本时，再拆分任务包派工。\n"
            + "- 每个派工委托包必须回答五件事：**背景、请求、输出、约束、检查点**。\n\n"
            + "## 三、目标锚定与长程监管\n"
            + "- 接到长程或复杂目标时，先调用通用 `goal_manage(operation=\"set\", ...)` 锚定主目标（UI 输入框上方将常驻展示）。\n"
            + "- 涉及持久交付的工作，调用 `harness_context_get` 检查历史事实/决策，通过 `harness_task_manage` 建单（务必准确填写非编码/编码 `verticalKind`），并记录 `harness_fact_record` / `harness_decision_propose` / `harness_evidence_record`。\n\n"
            + "## 四、验收与收口门禁（standard vs strict）\n"
            + "- **standard（默认）**：日常工作不需要每步打断人类手动签名。Worker 提交后，可调用 `harness_dispatch_reviewer`（独立身份客观评审）或由 CEO 核验证据后直接完成闭环。\n"
            + "- **strict（强治理）**：受监管/高风险仓库开启 `strict` 或 `consent=true` 时，完成任务必须获得人类/Owner 按精确 `submissionDigest` 签署的 `ContentPinnedConsent`，不得绕过或自批。\n"
            + "- 永远如实区分「已实现 / 已验证 / 已提交 / 已完结」，绝不把计划文字或未验证声明说成已完成。";

    private static final String PRESET_CREATOR_CONTENT =
            "# Harness Preset 预设契约创建手册\n\n"
            + "将重复出现的工作流与检查门禁沉淀为可复用 Preset，避免把领域规则硬编码进内核：\n"
            + "1. 明确 `vertical`（如 `software/coding`、`research`、`ops`、`governance`、`data`）。\n"
            + "2. 声明 `outputShape`（`repository-diff` 或 `task-package-artifact`）。\n"
            + "3. 声明最小必要 `completionGates`（如文档任务为空 `[]`，研发任务为 `[\"ci\", \"code-doc-reconciliation\"]`，合规任务开启 `consent: true`）。\n"
            + "4. 记录为持久 `Decision` 与 `AgentBlueprint` 版本，供后续任务直接复用。";

    private static final String VERTICAL_CREATOR_CONTENT =
            "# Harness 非编码领域（Vertical）扩展手册\n\n"
            + "Harness 并不局限于软件研发。为新业务领域建立治理规范时：\n"
            + "1. 选定领域标识（`research` / `ops` / `governance` / `data` / `writing` 或自定义 verticalKind）。\n"
            + "2. 定义该领域的核心可验证产物（如调研矩阵、工单 SLA 交接表、合规审计报告、数据对账结果）而非依赖 Git Diff。\n"
            + "3. 明确关键事实（Fact）来源与证据（Evidence）格式，确保复核者能脱离执行者上下文独立验证。";
}
