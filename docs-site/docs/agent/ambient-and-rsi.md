---
title: Ambient 常驻、心跳与门控自演化 RSI
description: 说明 ai4j-ambient 模块的身份前缀缓存、记忆溯源门控、做梦整合、两段式 AgenticHeartbeat、多端 ChannelGateway 与 L1-L3 门控自演化 RSI。
tags: [concept, agent, ambient, rsi]
---

# Ambient 常驻、心跳与门控自演化 RSI

在工程实践里，很多 Agent 不再是“一问一答后立即销毁”，而是长期运行在多渠道（IM、Webhook、IDE、CLI）与定时心跳上的**常驻智能体（Ambient Agent）**。`ai4j-ambient` 模块围绕 `ai4j`、`ai4j-extension-api`、`ai4j-agent`、`ai4j-harness` 与 `ai4j-testing`，补全了长期身份记忆、低成本睡眠哨兵、多端交互路由与受控自演化（Recursive Self-Improvement, RSI）四大能力。

---

## 1. 长期身份前缀与记忆治理（`ambient.memory`）

### 1.1 `IdentityCorePromptBuilder`：前缀字节稳定的身份加载

常驻 Agent 通常维护 `SOUL.md`、`USER.md` 与 `BOUNDARIES.md` 三个核心档案。每次把时间、未读消息或动态任务拼在最前面，都会直接击穿大模型的 **Prompt Caching**：

- `IdentityCorePromptBuilder` 按固定顺序装入 `SOUL.md`、`USER.md` 与 `BOUNDARIES.md`，并计算静态前缀的 SHA-256 `prefixDigest`；
- 通过 `toCacheableSections()` 与 `withDynamicSection()` / `withDynamicTail()` 将动态上下文严格追加在静态前缀之后，确保跨轮次、跨唤醒时的前缀逐字节完全一致。

> 更多关于提示词前缀缓存机制的说明见 [Prompt Caching 与上下文缓存](/docs/agent/memory/prompt-caching)。

### 1.2 `MemoryProvenanceGate`：不可信外部输入的隔离检疫

常驻 Agent 会读取网页、邮件、群聊与第三方工具返回，绝不能让外部 Prompt Injection 直接改写自我定位或长期规则：

- 依据 `TrustLevel` 划分三档可信度：`OWNER_DIRECT` > `VERIFIED_TOOL` > `EXTERNAL_UNTRUSTED`；
- 任何来自 `EXTERNAL_UNTRUSTED` 的记忆写入提案都会被自动检疫隔离（Quarantine），**直接拦截对 `IDENTITY_CORE` 与 `HARNESS_RULE` 的自动修改**；
- 被隔离的候选项仅在 Owner 调用 `promoteQuarantined(...)` 后才可晋升入长期记忆。

### 1.3 `DreamingConsolidator`：离线“做梦”记忆整合

随着会话增多，流水账（Episodes）会持续膨胀并产生事实冲突。`DreamingConsolidator` 负责周期性后台整理：

1. 修剪高噪声、低信息熵的临时情景片段；
2. 提炼结构化 `FactCandidate` 事实候选；
3. 检测语义冲突：当新事实推翻旧事实时，自动将 `ai4j-harness` 中的过时 Fact 置为失效，并写入 `RelationType.DERIVED_FROM` 血缘追溯关系，保持账本简洁且有据可查。

---

## 2. 两段式心跳与低成本唤醒（`ambient.heartbeat`）

让高价推理大模型每分钟空转轮询既浪费 Token 又容易打扰人类。`AgenticHeartbeat` 采用“系统一哨兵 + 主 Agent 唤醒”两段式架构：

```text
定时/事件触发
   │
   ▼
Tier 1: SystemOneSentinel（ISystemOneService Choice/Noul + 零成本空转过滤）
   ├─ 无值得唤醒的变化 -> SILENT_NOOP（零主模型消耗）
   ├─ 处于 QuietHoursPolicy 静默窗口 -> QUEUED_DIGEST / DEFERRED_QUIET_HOURS
   └─ 需要介入或裁决 -> Tier 2: MainAgentWakeupHandler (fromAgent / fromHarness)
                           ├─ 自主执行完成 -> MAIN_AGENT_EXECUTED
                           └─ 需人拍板     -> ESCALATED_IMMEDIATE
```

`AgenticHeartbeat` 每次心跳返回明确 `OutcomeType`（`SILENT_NOOP`、`QUEUED_DIGEST`、`MAIN_AGENT_EXECUTED`、`ESCALATED_IMMEDIATE`、`DEFERRED_QUIET_HOURS`），并可联动 `ambient.heartbeat.SupervisoryAgenda` 汇总待办与静默窗口摘要。

> 关于 Tier 1 使用的轻量快判器，可参阅 [SystemOne 轻量分级决策](/docs/capabilities/system-one)。

---

## 3. 多端通道网关与插件集成（`ambient.channel`）

- **`ChannelGateway`**：统一的多端收发件箱路由器，支持将 Harness 的升级决策以结构化交互卡片 `EscalationOptionCard` 推送到外部通道；当外部回调经 `EscalationCallback` 返回时，严格校验响应方必须为人类 Owner，拒绝 Agent Actor 伪造审批。
- **`AmbientExtension`**：将 Ambient 运行时接入 [Cordis 微内核](/docs/extending/plugins/cordis-microkernel)：
  - 暴露服务键：`ChannelGateway`、`SupervisoryAgenda`、`MemoryProvenanceGate` 与 `HarnessCommandGateway`；
  - 注册工具：`ambient_channel_send` 与 `ambient_escalate`；
  - 注册命令与 Skill：`ambient-status` 命令与 `ambient-runtime` Skill。
- **`ai4j-plugin-channel`（具体 IM 渠道适配器插件）**：通过 `ChannelPluginExtension`（`id = "channel"`，注册 `channel-endpoints` 命令与 `ChannelAdapterRegistry`）借助 Cordis `ServiceInjector` 反应式绑定到 `AmbientExtension.CHANNEL_GATEWAY_KEY`（无固定启用顺序依赖）：
  - `FeishuChannelAdapter`：支持 `tenant_access_token` 缓存/刷新与自定义群机器人加签发送，完整交互式升级卡片、`url_verification` 挑战应答、`X-Lark-Signature` 防重放验签与 AES-256-CBC 事件解密；
  - `DingTalkChannelAdapter`：支持企业机器人 OAuth + 群/单聊发送、自定义群机器人 `ActionCard`、`timestamp + "\n" + secret` HmacSHA256 验签及回调解析；
  - `TelegramChannelAdapter`：支持 `sendMessage`、InlineKeyboard 升级卡片（内置 `CardCallbackCodec` 保障 `callback_data` 严格控制在 64 UTF-8 字节内）、`X-Telegram-Bot-Api-Secret-Token` 与 `allowedChatIds` 校验、`getUpdates` 单调 offset 轮询（`pollOnce`）以及 `answerCallbackQuery`。

---

## 4. L1-L3 门控自演化 RSI（`ambient.evolve`）

AI4J 对 Agent 自演化（RSI）采取“**提议自由、合入严格门控、随时可原子回滚**”的工程原则：

### 4.1 对比轨迹挖掘与三层产物

`TrajectoryContrastiveMiner` 从成功与失败轨迹的对比中挖掘改进线索，并配合 `MetaRsiEvaluator` 评估演化收益；改进提案分为三级（L1–L3）：

| 级别 | 产物类 | 说明 |
| --- | --- | --- |
| **L1** | `HarnessRuleProposal` | 生成 Harness 治理准则提案，命中场景后自动注入行为约束 |
| **L2** | `SkillPatchCandidate` | 对既有 Skill Markdown 指令或参数模板生成增量补丁 |
| **L3** | `SkillCompiler` | 编译生成或升级可复用 Skill 产物，并通过 `verifyInIsolatedSandbox` 基于父 `ExtensionRegistry.fork()` 在隔离沙箱中试跑验证，不污染宿主运行态 |

### 4.2 `PreCommitGoldenGate` 五重发布门控与一键回滚

任何 L1–L3 自演化改动都必须依次通过 `PreCommitGoldenGate` 的 **5 道门禁**，最终产出 `GateOutcome` 才允许正式合入主配置：

1. **隔离沙箱验证**：在 `ExtensionRegistry.fork()` 子上下文中完成加载与静态/运行检查；
2. **黄金样本回放测试**：使用 `ai4j-testing` 的 `ReplayModelClient` 在固定 Golden Cases 上离线重放，确保既往核心场景零回归；
3. **成本与步数预算护栏**：校验步数（Steps）与 Token 消耗相比基线不得出现显著退化；
4. **独立 Witness 验收**：由非提案作者的独立 `Witness`（非 Agent 角色）完成验收；
5. **人类钉扎同意**：由 Owner 基于改动摘要（Digest）显式签发同意，摘要不匹配直接拒绝。

若上线后发现退化，直接调用 `PreCommitGoldenGate.rollback(...)`，系统会**同步撤销对应的 L1 Harness 规则并把 Skill 恢复到先前的 `v1` 基线版本**。

---

## 5. 24/7 值守 Agent 的 Fail-Closed 硬护栏（`ambient.duty`）

当常驻 Agent 承接 7×24 定时巡检或夜间值守任务时，必须防止异常死循环、预算失控或静默时段误触发。`ai4j-ambient` 提供服务端 fail-closed 的 **`DutyCircuitBreakerService`**（配套 `DutyGuardrailPolicy` 与落盘于 `.ai4j/harness/duty-ledger.json` 的 `DutyUsageLedger`），在每次定时或手动触发前依次执行四道硬拦截：

| 护栏层级 | 拒绝错误码 | 行为与默认阈值 |
| :--- | :--- | :--- |
| **全局一键紧急暂停开关** | `GLOBAL_DUTY_PAUSED` | Owner 执行 `pauseAll` 后立即阻断所有值守任务，并向 Needs You 写入 `CRITICAL` 级简报；需显式 `resumeAll` 才恢复。 |
| **按计划连续失败熔断器** | `PAUSED_CIRCUIT_OPEN` | 单个定时任务连续失败达到阈值（默认 `maxConsecutiveFailures = 3`，支持按 `scheduleId` 覆写）自动开路熔断，需 Owner 排查后调用 `resetCircuit` 重置。 |
| **静默时段硬拦截** | `QUIET_HOURS_BLOCKED` | 联动 `QuietHoursPolicy`，处于静默窗口时默认直接拒绝执行；仅当存在有效的人类单次授权覆盖（`ExecutionOverrideGrant` / `SchedulePermissionGuard`）时才允许放行。 |
| **全局与单计划每日硬上限** | `BUDGET_EXCEEDED` | 同时约束每日运行次数、Token 消耗与估算费用（默认全局：`100` 次/天、`2,000,000` tokens/天、`$10.00`/天；默认单计划：`24` 次/天、`500,000` tokens/天、`$2.00`/天，均支持按 `scheduleId` 覆写）。 |

### `OWNER_ONLY` 路由栅栏（`/harness/duty/*`）

本地守护进程通过 `DaemonDutyRoutes` 与 `DaemonDelegationRoutes` 双重防御，将所有值守控制路由严格限制为**仅本地 Owner 凭据可访问（`OWNER_ONLY`）**，任何 Agent、Worker 或已配对移动端凭据调用均返回 `403`：

- `GET /harness/duty/status`：查询全局暂停态、今日全局/单计划用量、各计划熔断状态、静默窗口与简报；
- `POST /harness/duty/pause-all` / `POST /harness/duty/resume-all`：一键触发或解除全局值守紧急暂停；
- `POST /harness/duty/policy`：更新全局或单计划每日运行次数、Token、费用上限及连续失败阈值；
- `POST /harness/duty/circuit/reset`：按 `scheduleId` 复位已开路的计划熔断器。

---

## 6. 守护进程委托执行令牌与增量 AG-UI 流式端点

### 6.1 会话绑定委托令牌（`DelegatedExecutionToken`）

为避免向后台 Agent/Worker 下发长期高权限凭据，内核 `DelegatedExecutionTokenService` 与守护进程路由 `/harness/delegations`、`/harness/delegations/revoke` 提供闭集、短时、单会话绑定的委托授权机制：

- **仅人类/Owner 可签发与撤销**：`POST /harness/delegations` 与 `POST /harness/delegations/revoke` 严格校验调用方为服务端认证的 `HUMAN` / `OWNER` 凭据（拒绝 Agent/Worker/System 自签发）；`GET /harness/delegations` 可按 `runtimeSessionId` 查看当前活动或全部历史令牌；
- **闭集动作 + 会话绑定 + 有限有效期**：`allowedActions` 必须为非空显式动作集合（明确拒绝 `*` 通配符），令牌强绑定单个 `runtimeSessionId` 与有限过期时间；
- **Fail-Closed 请求校验**：Agent/Worker 调用受委托门控的运维接口时须在请求头携带 `X-AI4J-Delegation-Token`，缺失、已撤销、已过期、会话不匹配或动作越界一律 `403` 拒绝；且所有人类主权动作（如 `harness.consent.sign`、`harness.task.complete`、`harness.review.submit`、`harness.delegation.issue`、`harness.peer.takeover`、`harness.docsync.conflicts.resolve` 等）**即使持有委托令牌也永不向 Agent/Worker 放行**。

### 6.2 增量 `POST /ag-ui/run` SSE 端点（`AgUiProtocolAdapter`）

在不改动既有 Desktop/TUI SSE 与 A2UI 协议的前提下，`ai4j-cli` 守护进程提供增量标准 **AG-UI（Agent User Interaction）** SSE 适配端点 `POST /ag-ui/run`：

- **请求参数**：JSON 请求体支持 `input`、`prompt` 或 `messages`（至少包含一条非空用户消息），以及可选 `threadId`、`runId`、`state` 与 `timeoutMs`（默认 `120000ms`，范围 `500ms`–`600000ms`）；
- **标准 AG-UI SSE 事件帧**：将内部 `TuiBridgeService` 执行事件实时转译为有序 SSE 帧流——`RUN_STARTED`、`STATE_SNAPSHOT`、`TEXT_MESSAGE_START` / `TEXT_MESSAGE_CONTENT` / `TEXT_MESSAGE_END`、`TOOL_CALL_START` / `TOOL_CALL_ARGS` / `TOOL_CALL_END`，并以 `RUN_FINISHED` 或 `RUN_ERROR` 正常收尾。

---

## 下一步建议

- 查看门控所依赖的 Harness 账本、Consent 摘要钉扎与 Witness 复跑原语：阅读 [Harness 2.0 治理与多节点 Fleet](/docs/agent/harness-governance-and-fleet)
- 查看隔离试跑所使用的微内核分叉机制：阅读 [Cordis 微内核与模块化生态插件](/docs/extending/plugins/cordis-microkernel)
- 了解离线确定性回放工具 `ReplayModelClient`：阅读 [Agent 测试与回放](/docs/agent/testing)
