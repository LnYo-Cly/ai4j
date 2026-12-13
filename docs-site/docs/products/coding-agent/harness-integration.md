---
title: Coding Agent Harness 集成
description: 把现有 Coding Agent 接入持久化 Harness，让项目级 Task 跨 CLI、TUI、ACP、worker 和重启继续执行。
tags: [coding-agent, harness]
---

# Coding Agent Harness 集成

这一集成面向类似 Codex 或 Claude Code 的 Coding Agent：用户输入一个复杂目标，Agent 自己分析、拆分、修改代码、运行测试、处理构建输出，并可以长时间跨进程维护一个大型代码库。

Harness 不会把 Coding Agent 变成另一个产品，也不要求 SDK 引入 Harness Anything 的 `ha` 命令。它只把现有 `CodingAgent` 放进统一的持久化 Task/Execution 外层。

## 1. 项目级 Task，不绑定 CLI Session

Coding 场景中，正确的关系通常是：

```text
project/repository
  └─ Task: “完成支付模块重构”
       ├─ Execution: 第一个 CLI/TUI 输入
       ├─ Execution: 后台 worker 继续
       ├─ Execution: 另一个 CLI session 恢复
       └─ Execution: 重启后的 Harness 恢复

Agent Session：保存某一个 Agent runtime 的上下文，可被多个 Execution 使用，
但它不是 Task 的所有者，也不是项目本身。
```

用户可以新开终端、切换 TUI/ACP、让后台 worker 接手一个 READY Execution，而 Task 仍然属于项目工作空间。Harness 的 lease 和 fencing 防止两个 worker 同时推进同一个 Execution 或同一个 Session。

## 2. 最小接入

`CodingAgent` 的 workspace 工具、MCP、Skill、CodeAct、compact、进程注册表、subagent 和既有权限策略继续由 `ai4j-coding` 负责：

```java
CodingAgent codingAgent = existingCodingAgent(projectRoot);

CodingAgentHarness harness = CodingAgentHarness.builder()
        .codingAgent(codingAgent)
        .persistence(HarnessPersistence.file(
                projectRoot.resolve(".ai4j/harness")))
        .contract(HarnessContract.builder()
                // 是否要求审批、是否需要外部 review，由项目策略决定。
                .requiresApprovedReview(false)
                .build())
        .autoResume(false)
        .build();

HarnessRunResult first = harness.run(HarnessRunRequest.builder()
        .scopeKey("repo:" + repositoryId)
        .sessionId("coding-session:" + clientSessionId)
        .idempotencyKey("prompt:" + promptId)
        .input("实现支付模块重构，并运行相关测试")
        .build());
```

这里没有预先创建一个固定的 `Task`。第一片运行时，Agent 可以通过 `harness_task_manage(create)` 根据用户目标创建 Task，然后再拆分代码搜索、接口设计、实现、测试和文档等子任务。

如果 CLI 已经从项目数据库或用户选择中得知 Task ID，可以直接传 `taskId`；否则省略它，让 Agent 动态决定。

## CodingAgent 适配分层图

交互式架构图：CodingAgentHarness 门面 → AgentHarness → CodingAgentHarnessExecutionAdapter——open 解码 CodingSessionState 并为每切片开一个真实 CodingSession，applyHarnessOverlay 注入 HarnessToolRegistry/Executor/Interceptor/Prompts/Budget，snapshot 与 applyDelivery 完成跨切片状态往返。

import useBaseUrl from '@docusaurus/useBaseUrl';


<iframe src={useBaseUrl('/archify/harness-coding-adapter.html')} title="CodingAgent 适配分层图" style={{width: '100%', height: 940, border: '1px solid var(--ifm-color-emphasis-300)', borderRadius: 8}} />

<a href={useBaseUrl('/archify/harness-coding-adapter.html')} target="_blank" rel="noopener noreferrer">在新窗口打开交互图</a>


## 3. 长时间自主推进

一个 slice 结束并不等于项目任务完成。Coding 宿主可以在 `CONTINUATION_REQUIRED` 时恢复同一个 Execution：

```java
HarnessRunResult current = first;
while (current.getStatus() == HarnessRunStatus.CONTINUATION_REQUIRED) {
    current = harness.resume(current.getExecution().getExecutionId());
}

if (current.getStatus() == HarnessRunStatus.WAITING) {
    // 等待用户审批、CI、远程构建或外部事件；不要 busy loop。
    publishCodingWait(current);
}
```

对于后台 worker，可以让它从持久化 ledger 中取可运行 Task：

```java
List<HarnessRunResult> results = harness.runReady(
        HarnessRunBudget.builder()
                .maxExecutions(1)
                .build());
```

`HarnessRunBudget` 只控制本次调度切片，不给所有 Coding Agent 强加统一的 24 小时或轮次上限。项目可以把 Agent 的 `maxSteps`、wall-clock、token budget 设得很大，也可以让 worker 无限次处理 `CONTINUATION_REQUIRED`，直到 Task 的提交、Gate 和外部审核真正允许完成。

## 4. 长程代码任务的典型过程

以“维护一个大型仓库并重构支付模块”为例：

1. 用户 prompt 进入新的 Execution，Agent 创建项目级 Task。
2. Agent 调用 `harness_task_manage(split)`，建立架构分析、代码修改、测试和迁移文档子任务。
3. 子任务之间用 `add_dependency` 建立 DAG，例如测试依赖实现，迁移文档依赖接口稳定。
4. Agent 用 `harness_fact_record` 记录仓库约束，用 `harness_decision_propose` 记录技术取舍，用 `harness_evidence_record` 记录测试命令、构建结果和代码位置。
5. CodeAct 或普通工具到达 Agent step 边界时，Harness 保存 Coding session state 和 checkpoint，之后继续同一 Task。
6. 远程 CI、长时间构建或人工审批通过 `ASYNC_OPERATION` / `APPROVAL` Wait 进入恢复链，而不是让 CLI 线程一直阻塞。
7. Agent 通过 `harness_submission_request` 提交改动、测试证据、已知缺口和残余风险。
8. 人工或受信系统读取 Submission，执行 review 和 Gate；只有有权限的 Actor 才能完成 Task。

“测试通过”是 Evidence；“Agent 认为可以交付”是 Submission；“项目允许 Task 变成 DONE”是 Review/Gate 后的独立决定。这些概念不能用一条模型输出替代。

## 5. 多个 Coding 客户端共享一个项目

CLI、TUI、ACP 和后台 worker 都可以打开同一个 `.ai4j/harness`：

```text
CLI/TUI/ACP prompt
        |
        +--> FileHarnessStore(project/.ai4j/harness)
        |
        +--> 同一项目 Task / Execution / checkpoint

后台 worker --+
另一个客户端 --+--> lease + fencing，只有合法持有者推进当前 Execution
```

如果需要跨主机或多实例协作，改用：

```java
HarnessPersistence.jdbc(dataSource, "repository-coding");
```

`harnessId` 是共享 ledger 的逻辑名称，不是一次 CLI session 的名称。每个客户端仍然可以有自己的 Agent Session；Task 不会因此被绑定到某一个客户端。

### 5.1 嵌入式 SQLite 默认本地账本、自动迁移与维护

在 `ai4j-cli` / AI4J Studio 本地守护进程运行态中（`LocalSqliteStoreBootstrap`），**嵌入式 SQLite** 已成为默认本地权威 Harness 账本，默认路径为 `~/.ai4j/workspaces/<ws>/harness.db`（`<ws>` 由工作区规范路径确定性派生，可通过 `ai4j.harness.sqlite.path` / `AI4J_HARNESS_SQLITE_PATH` 或 `ai4j.harness.sqlite.dir` / `AI4J_HARNESS_SQLITE_DIR` 覆盖；如需回退旧版纯文件模式，可显式设置 `ai4j.harness.store.mode=file` / `AI4J_HARNESS_STORE_MODE=file`）：

- **WAL + FULL 持久化与读写并发**：底层 `SqliteHarnessDataSource` 在建库及每条连接上强制启用 `PRAGMA journal_mode=WAL`、`PRAGMA synchronous=FULL`、`PRAGMA foreign_keys=ON`、`PRAGMA busy_timeout=5000` 与 `PRAGMA auto_vacuum=INCREMENTAL`；写入使用单写 `Semaphore` + `BEGIN IMMEDIATE` 串行化，读取使用独立并发连接（`PRAGMA query_only=ON`），避免 `SQLITE_BUSY` 锁升级死锁；同时将 `org.sqlite.tmpdir` 固定到 `~/.ai4j/native/`（可通过 `-Dai4j.sqlite.tmpdir=...` 覆盖）以规避 Windows 临时目录锁冲突。
- **启动时自动无损 File → SQLite 迁移**：当工作区仍存在旧版 `.ai4j/harness/` 文件账本且对应 SQLite 账本为空时，启动阶段自动调用 `FileToJdbcHarnessMigrator`（`HarnessSqlDialect.SQLITE`）执行只读源、事务内 `ON CONFLICT DO NOTHING` 幂等迁移与强制往返校验（round-trip verification）；校验通过后原子写入 `sqlite-migration-receipt.json`（保留原文件只读不动），校验失败则清理未验证数据库文件以确保后续重试安全。
- **空闲期 WAL 回收（`checkpointAndVacuum()`）**：`HarnessAmbientDaemon` 空闲周期（默认最小间隔 15 分钟）自动触发 `SqliteHarnessDataSource.checkpointAndVacuum()`（执行 `PRAGMA wal_checkpoint(TRUNCATE)` 与 `PRAGMA incremental_vacuum`），并通过只读端点 `GET /harness/storage/status` 暴露当前库文件大小、WAL 大小、迁移收据与维护计数。
- **冻结 Schema 演进（`HarnessSchemaMigrator` v1 → v2）**：通过版本表 `ai4j_harness_schema_migrations` 与 SHA-256 校验和统一管理 `v1_core_harness_schema` 到 `v2_indexed_queries_and_column_evolution`（补充 `legacy_migrated_at`、`ref_id` 列及实体/事件/租约复合查询索引），并在 SQLite、H2 与 PostgreSQL 上保持一致。

### 5.2 开源公开账本同步与敏感信息脱敏（`PublicLedgerSyncService`）

对于希望把决策、规则、事实与任务摘要随开源 Git 仓库公开共享、同时严防私密运行时状态外泄的项目，`PublicLedgerSyncService` 与 `PublicLedgerSanitizer` 提供严格白名单的按 ID Markdown/JSON 双向同步（默认目录 `.harness-public/`）：

- **严格白名单导出**：仅导出 `decisions/dec_<id>.md`、`rules/rule_<id>.md`、`facts/fact_<id>.md`、`works/work_<id>/summary.md` 与 `certificates/cert_<id>.json`；**绝不导出**租约、会话、心跳、Wait、Escalation、Fleet 节点、委托令牌或运行时凭证。
- **三种同步模式与 fail-closed 脱敏**：支持 `PRIVATE_LOCAL_ONLY`、`PUBLIC_EXPORT_REDACT`（默认：自动将 API Key、Bearer Token、PEM 私钥与敏感键值脱敏为 `[REDACTED_SECRET]`，将 Windows/POSIX 本机绝对路径脱敏为 `[REDACTED_LOCAL_PATH]`，并在写出前执行二次残留扫描，若仍有敏感标记则直接拒绝写入）以及 `PUBLIC_EXPORT_STRICT_REJECT`（检测到任意敏感信息或本机路径直接拒绝导出）。检测到 `.git/index.lock` 时由 `DocSyncGuard` 自动暂停同步。
- **控制面入口**：通过本地 Owner 专属端点 `POST /harness/public-ledger/export` 与 `POST /harness/public-ledger/import` 触发，也可在 Desktop 的 `DocSyncConflictPane` 中一键操作。

## 6. Coding Agent 的自主性和治理

Coding 项目可以选择尽量少的约束：

```java
HarnessContract contract = HarnessContract.builder()
        .requiresApprovedReview(false)
        .build();
```

这不会取消 checkpoint、lease、依赖、Evidence、UNKNOWN 和恢复能力；它只表示项目不要求每次 Submission 都有外部 review。相反，涉及 `git push`、生产发布、数据库迁移或密钥读取的项目可以把对应业务 Tool 设置为需要审批。

管理面向 Agent 的工具通过 Function Call 暴露，但完成权限仍在 Gateway/Contract。Agent 不应拥有批准自己的 Submission、完成自己的 Task 或确认未知外部副作用的权限。项目宿主可以在自己的 review 服务中以 human/system Actor 调用 Gateway。

### 6.1 Owner Governance 与只读审计分工（Desktop GUI & TUI 对齐）

为了把这条权限边界落到日常交互体验里，`ai4j-desktop` 的 **`HarnessView`** 与 `ai4j-tui` 的 **`HarnessModal`**（`Ctrl+H` / `Ctrl+G` 或 `/control`）统一采用 **Owner Governance & Read-Only Audit** 模型：

| 角色 | 职责范围 | 典型动作 / 入口 |
| :--- | :--- | :--- |
| **Agent（执行侧）** | 负责任务创建、拆解 DAG、派发 Worker/Reviewer、持续执行、记录 Fact / Evidence / 提议 Decision，并提交交付物。 | `harness_task_manage`、`harness_dispatch_worker`、`harness_dispatch_reviewer`、`harness_fact_record`、`harness_decision_propose`、`harness_evidence_record`、`harness_submission_request` |
| **Human Owner（治理侧）** | 只读审计任务全生命周期，处理待办审批、裁决提议决策、回复 Escalation、切换治理严格度，以及维护执行节点/运行时资源。 | **Desktop `HarnessView`**：Owner Action Inbox、5 阶段只读生命周期轨（`规划 → 执行 → 提交 → 评审 → 完成`）、Memory Ledger 直接 `Accept / Reject`、Execution Resources。<br />**TUI `HarnessModal`**（`Ctrl+H` / `Ctrl+G`）：顶部 Owner Action Banner、`1:Tasks` 5 阶段审计详情、`2:Reviews`（`y` 批准 / `x` 拒绝）、`3:Ledger`（`a` 接受 / `d` 拒绝决策）、`4:Fleet`（`p`）、`5:Runtimes`（`p`）、`s` 切换 `Standard / Strict`。 |

因此，无论在 Desktop GUI 还是 TUI 中，Harness 控制面**都不提供手工建单表单**——人类只需在对话中下达目标，由 Agent 自主建单与推进，人类 Owner 在需要拍板的治理节点介入即可。

### 6.2 原生 HA 控制面路由与服务端 Actor 栅栏（`DaemonAuthContext`）

`ai4j-cli` 本地守护进程将核心治理、文档同步、离线审计与 24/7 值守能力暴露为统一原生 HTTP 控制面路由：

| 路由族 | 核心端点 | 权限边界 |
| :--- | :--- | :--- |
| **双向 Markdown 文档同步（`/harness/docsync/*`）** | `GET /harness/docsync/status`、`POST /harness/docsync/materialize`、`POST /harness/docsync/sync`（支持 `dryRun`）、`GET /harness/docsync/conflicts`、`POST /harness/docsync/conflicts/resolve` | `status`/`conflicts` 需认证；`materialize`/`sync` 为 `OWNER_ONLY`；`conflicts/resolve` 为 Human-Sovereign Owner 专属。 |
| **开源公开账本（`/harness/public-ledger/*`）** | `POST /harness/public-ledger/export`、`POST /harness/public-ledger/import` | 严格 `OWNER_ONLY`；工作区路径越界一律 `400` 拒绝。 |
| **审计导出与纯离线验签（`/harness/audit/*`）** | `GET /harness/audit/certificates`、`POST /harness/audit/certificate`、`POST /harness/audit/export`、`POST /harness/audit/verify` | `export`/`certificate` 为 `OWNER_ONLY`；**`/harness/audit/verify` 为纯离线校验，零数据库 / Gateway 访问**。 |
| **24/7 值守护栏与存储状态（`/harness/duty/*`）** | `GET /harness/duty/status`、`POST /harness/duty/pause-all`、`POST /harness/duty/resume-all`、`POST /harness/duty/policy`、`POST /harness/duty/circuit/reset`（另附只读 `GET /harness/storage/status`） | 全部 `/harness/duty/*` 端点严格 `OWNER_ONLY`（Agent/Worker 与移动端配对设备一律 `403`）。 |
| **投影、同伴交接与委托令牌** | `/harness/projections/*`、`/harness/attention`、`/harness/dossier`、`/harness/runtime-instances*`、`/harness/peer/*`、`/harness/delegations*` | `peer/takeover`、`delegations` 签发/撤销为 Human-Sovereign 专属；受委托门控动作需携带有效 `X-AI4J-Delegation-Token`。 |

**服务端派生 `DaemonAuthContext` Actor 栅栏**：所有变更与特权路由**绝不信任**请求体中的 `params.actor`，而是严格由服务端基于已认证凭据（本地 Owner Bearer 或同源 `HttpOnly` `ai4j_session` Cookie、作用域受限的 `AGENT`/`WORKER` 凭据、或已配对的 `MOBILE_DEVICE` 凭据）派生不可变 `DaemonAuthContext` 与 `HarnessActor`，并由 `DaemonDelegationRoutes.enforceRouteAuthorization` 集中执行 `OWNER_ONLY_ACTIONS`、`HUMAN_SOVEREIGN_ACTIONS`（永不可委托给 Agent/Worker）与 `DELEGATION_GATED_ACTIONS` 三级 fail-closed 拦截。

## 7. 与 Harness Anything 的关系

使用 Harness Anything 配合外部 Coding Agent 时，`ha` CLI、治理目录和 `AGENTS.md` 是 Agent 外部可见的项目管理面。SDK 集成不复制那套 CLI，而是把同样的核心行为放到 Java 运行时：

| Harness Anything 使用方式 | SDK 对应方式 |
| --- | --- |
| Agent 通过 CLI 创建/更新 Task | Agent 调用 `harness_task_manage`，Gateway 持久化 |
| `harness/` 中保存 plan、fact、decision、evidence | File/JDBC Harness ledger 保存结构化记录和 checkpoint |
| CLI/外部 Agent 继续一个工作包 | `resume`、`deliver`、`runReady` 或业务 worker |
| 人工 review / 完成边界 | Submission、Review、Gate 和 Actor 权限 |
| 多个客户端在同一项目目录工作 | 共享 File/JDBC store，配合 lease/fencing |

因此既有 Coding Agent 能力仍然是基础；Harness 只增加一层跨时间的可恢复管理，不把项目工作流写成 SDK 内部固定任务表。

