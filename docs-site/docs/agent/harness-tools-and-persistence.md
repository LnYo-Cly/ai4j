---
title: Harness Tools 与持久化
description: 说明 Harness Function Call、Command Gateway、异步工具调用、File/JDBC 持久化、租约和恢复边界。
tags: [concept, harness]
---

# Harness Tools 与持久化

Harness 的管理能力确实会以 Function Call 的形式提供给 Agent，但 Function Call 只是 Agent 进入管理面的入口，不是最终的权限边界，也不是持久化本身。

完整链路是：

```text
模型选择 Harness Function Call
              |
              v
HarnessToolRegistry（声明工具）
              |
              v
HarnessToolExecutor（路由、幂等、Task/审批/等待约束）
              |
              v
HarnessCommandGateway（唯一的持久化命令面）
              |
              v
SqliteHarnessStoreFactory（嵌入式 SQLite）/ JdbcHarnessStore / FileHarnessStore
```

业务工具也经过同一个 `HarnessToolExecutor`：

```text
HarnessToolExecutor
  ├─ harness_* 管理调用 -> HarnessManagementToolExecutor -> CommandGateway
  └─ 业务 Tool 调用       -> 业务 ToolExecutor
                              └─ Invocation / Wait / Approval / UNKNOWN 记录
```

## Harness 执行生命周期时序图

交互式时序图：一次 `run` 的完整生命周期——claim 租约+fencingToken、open(prevState) 开新 session、run 一段切片、snapshot 导出状态、等待时落 WaitRecord+WAITING、deliver 原子写 answer+wakeup→READY 后续跑下一切片。

import useBaseUrl from '@docusaurus/useBaseUrl';

<iframe src={useBaseUrl('/archify/harness-lifecycle.html')} title="Harness 执行生命周期时序图" style={{width: '100%', height: 940, border: '1px solid var(--ifm-color-emphasis-300)', borderRadius: 8}} />

<a href={useBaseUrl('/archify/harness-lifecycle.html')} target="_blank" rel="noopener noreferrer">在新窗口打开交互图</a>


## 1. 管理工具清单

Harness 自动向已有工具 Registry 添加以下保留名称。业务 Tool 不应使用这些名称。

| 工具 | 作用 | 典型操作 |
| --- | --- | --- |
| `harness_context_get` | 读取当前 Execution 的 Task、可运行 Task、Wait、Fact、Decision、Evidence、工具调用和当前生效的 `learnedRules` | 查看当前长期上下文 |
| `harness_task_manage` | 管理 Task 和依赖（`metadata` 可声明 `preset` 选择验收档位） | `create`、`split`、`update`、`transition`、`add_dependency`、`get`、`list`、`runnable` |
| `harness_fact_record` | 记录或失效一个带来源的 Fact | `record`、`invalidate` |
| `harness_decision_propose` | 提出或由有权限的非 Agent 角色解决 Decision；ACCEPTED 的 Decision 可由宿主经 `gateway.promoteLesson` 晋升为运行时规则 | `propose`、`resolve` |
| `harness_evidence_record` | 记录模型、工具、测试、文件或外部系统产生的 Evidence | `record` |
| `harness_relation_manage` | 管理实体间的通用关系 | `create`、`add`、`get`、`list` |
| `harness_control_request` | 请求 checkpoint、用户输入、异步操作、外部事件或审批等待 | `checkpoint`、`wait`、`approval` |
| `harness_submission_request` | 把 Task 提交给外部审核 | `submit` |

这些工具的参数是通用的。订单、客户、代码文件、短剧素材等业务对象应放在 Task metadata、Evidence contentRef、Relation metadata 或业务数据库中，而不是让 SDK 猜测业务字段。

### Fact 与 Evidence：结论与物证

两者都是持久化记录，但语义不同、生命周期不同，不能混用：

| | Fact（结论） | Evidence（物证） |
| --- | --- | --- |
| 记录什么 | 一句断言："该订单符合退款条件" | 指向产物的引用：`location`/`contentRef` + `kind` + `summary` |
| 可信度 | `confidence` + `source` | 不表达置信度——物证本身就是历史 |
| 血缘 | 只挂 `taskId` | 额外挂 `executionId`，可追溯到哪次运行产生 |
| 可作废？ | 可以：`invalidateFact` 置 `valid=false` 并留痕 | 不可作废，只追加——"那次测试跑过"永远成立 |
| 回答的问题 | "我们目前相信什么"（可能过期） | "凭什么信"（不会过期） |

典型连接方式：Evidence 通过 `SUPPORTS` 关系支撑 Fact，Submission 的 `evidenceIds[]` 在提交时引用既有 Evidence，验收 Gate 核的就是这条引用链。Fact 在执行期任何时刻都能记录，并非"收口时才产出"；收口动作本身产出的是 Submission、Review 和 `AcceptanceRecord`（验收评估记录，记录哪些 Gate 被评估、结果如何，并绑定到对应 Submission）。

> **注意：Gate 校验的是证据引用链的完整性**（引用的 Evidence 存在、scope 匹配、属于当前 Submission），**不验证 `contentRef` 指向的产物内容是否真实**。内容真实性由 Reviewer 或自定义 `HarnessGate` 负责——例如写一个 Gate 检查 `contentRef` 文件确实存在、测试日志确实通过。

## 2. Agent 会不会绕过 Harness

需要区分两种情况：

### 管理状态的写入

不会让 Agent 直接写 `HarnessStore`。管理 Function Call 经过 `HarnessManagementToolExecutor`，所有写入最后进入 `HarnessCommandGateway`。Gateway 会检查：

- Task、Execution、Session 和 `scopeKey` 是否一致；
- 依赖是否形成环；
- Wait 是否属于当前 Execution；
- 幂等键是否已经使用；
- 当前 Actor 是否有审批、审核、完成或 reconciliation 权限；
- Task 是否已经处于终态；
- lease 和 fencing token 是否仍然有效。

默认情况下，Agent 可以提出 Fact、Decision、Evidence、Task 和 Submission，但不能批准自己的 Submission、完成自己的 Task，也不能替外部副作用做最终 reconciliation。

### Agent 是否一定会主动调用管理工具

不能把模型提示当成语义完整性证明。Harness 会通过 `HarnessPrompts` 告诉 Agent 在复杂工作开始时读取上下文并维护 Task，但模型仍可能漏记一个事实或选择不拆分任务。

因此，对关键业务应同时使用：

1. `HarnessContract` 对关键业务 Tool 设置 `taskRequiredTool` 和 `approvalRequiredTool`；
2. 宿主在入口、Webhook 和人工后台使用 `HarnessCommandGateway` 做必要状态写入；
3. 用 Submission/Gate/外部审核决定是否允许完成；
4. 对有副作用的业务 API 使用外部 idempotency key，并在 `UNKNOWN` 时查询真实业务系统。

这保证了 Agent 不能通过“不调用某个管理工具”直接绕开真正的执行和完成边界，同时也承认 Harness 不可能从模型的自然语言中自动推断所有业务事实。

## 3. 异步 Function Call 的持久化流程

业务方可以继续实现同步 `ToolExecutor`；Harness 会把同步结果记录为已完成的 Tool Invocation。需要等待远程服务时，实现可选的 `AsyncToolExecutor`：

```java
final class SubmitRefundExecutor implements AsyncToolExecutor {
    @Override
    public AgentToolExecution start(AgentToolCall call) {
        String operationId = refundApi.submitAsync(call.getArguments());
        CompletableFuture<AgentToolResult> completion =
                refundApi.completion(operationId);
        return AgentToolExecution.pending(
                operationId,
                null,
                "退款申请已提交，等待支付系统结果",
                1000L,
                completion);
    }
}
```

在 Harness 边界内，实际顺序是：

1. 为本次工具调用预留持久化 `ToolInvocation`；
2. 调用业务 `AsyncToolExecutor.start`，立即拿到 `operationId`；
3. 创建 `ASYNC_OPERATION` Wait 和 checkpoint；
4. Agent 返回 `WAITING`，当前 Execution 变为 `WAITING`；
5. 如果 CompletionStage 仍在当前进程中，Harness 可以自动接收完成；
6. 如果进程重启，业务 Webhook 根据保存的 `operationId` 找到 Wait，并调用 `harness.deliver(waitId, result)`；
7. Wait、Wakeup 和恢复后的 Agent/Adapter 状态先原子持久化，Execution 再变为 `READY`，随后继续一个新的 slice。

```java
HarnessRunResult waiting = harness.run(HarnessRunRequest.builder()
        .scopeKey("shop-A")
        .sessionId("customer-A-agent-session")
        .input(customerMessage)
        .build());

if (waiting.getStatus() == HarnessRunStatus.WAITING) {
    saveOperationBinding(waiting.getOperationId(), waiting.getWaitId());
}

// 由支付系统 Webhook、消息队列消费者或人工后台执行；不依赖原来的 JVM Future。
HarnessRunResult resumed = harness.deliver(
        loadWaitIdByOperation(operationId),
        refundResult);
```

多个并行异步工具调用会创建多个 Wait；只有全部 Wait 被投递后，Execution 才能继续。取消或人工接管后到达的迟异步结果不会重新打开已经取消的工作，而会被记录为隔离的迟到结果。

如果外部服务已经执行但 JVM 在记录结果前崩溃，Harness 会保留 `UNKNOWN`，不会自动重试一个可能造成重复扣款或重复退款的操作。业务方必须用 `operationId` 或外部系统查询接口做 reconciliation；这也是为什么重要业务 API 必须支持幂等。

审批也遵守同一条副作用边界：如果现有 Agent 的 Permission 层在 Harness 已预留 Invocation 后要求审批，Harness 会在一个事务中把该 Invocation 与 `APPROVAL` Wait 关联并置为 `WAITING`。批准后，恢复的 Agent 可以用新的 provider `callId` 重试；只有同一 Execution、同一工具、等价参数且没有歧义时才会重新使用原 Invocation，并在真正执行前原子地恢复为 `STARTED`。拒绝则记为失败，不会执行工具。

## Worker 故障恢复时序图

交互式时序图：Worker A 心跳中断或租约过期 → Execution 被标记 UNKNOWN（不是 FAILED）→ 需要显式 reconcile 对账 → Worker B 拿新租约与 fencing token 从 prevState 续跑；过期 worker 的迟到写入被 fencing 拒绝。


<iframe src={useBaseUrl('/archify/harness-worker-recovery.html')} title="Worker 故障恢复时序图" style={{width: '100%', height: 940, border: '1px solid var(--ifm-color-emphasis-300)', borderRadius: 8}} />

<a href={useBaseUrl('/archify/harness-worker-recovery.html')} target="_blank" rel="noopener noreferrer">在新窗口打开交互图</a>


## 4. Wait 类型

| Wait 类型 | 谁投递 | 示例 |
| --- | --- | --- |
| `USER_INPUT` | 用户渠道层 | Agent 询问“要退款哪个订单？” |
| `ASYNC_OPERATION` | 外部服务 Webhook、消息队列或回调消费者 | 退款、支付、物流、远程构建 |
| `APPROVAL` | 人工或有权限的系统 Actor | 高风险退款、发布、推送 |
| `EXTERNAL_EVENT` | 业务事件消费者 | 库存变更、人工处理完毕、CI 事件 |
| `TIME` / `RETRY` | 业务调度器或定时 worker | 到期检查、退避重试 |

“等待用户输入”与“客服 Conversation 仍然开放”不是同一个概念。Harness 只负责保存 Wait；客服业务决定如何把 Wait 映射到消息渠道，以及 Conversation 是否因为人工接管而永久停止机器人。

## 台账数据流图

交互式数据流：执行/治理写命令 → CommandGateway 唯一写面（actor/状态机/fencing/幂等校验）→ HarnessState 记录谱系（执行与等待、治理与审计）→ HarnessPersistence 落盘 → File / JDBC 两种存储实现。


<iframe src={useBaseUrl('/archify/harness-ledger-dataflow.html')} title="台账数据流图" style={{width: '100%', height: 940, border: '1px solid var(--ifm-color-emphasis-300)', borderRadius: 8}} />

<a href={useBaseUrl('/archify/harness-ledger-dataflow.html')} target="_blank" rel="noopener noreferrer">在新窗口打开交互图</a>


## 5. File 持久化

本地项目或单机 Coding Agent 可以使用：

```java
HarnessPersistence persistence = HarnessPersistence.file(
        projectRoot.resolve(".ai4j/harness"));

AgentHarness harness = AgentHarness.builder()
        .agent(agent)
        .persistence(persistence)
        .build();
```

目录由 Harness 管理，主要包含：

```text
.ai4j/harness/
  state.json       # 当前完整状态快照
  journal.jsonl    # append-only 恢复日志
  .lock            # 跨进程文件锁
```

File store 每次更新都先生成新版本、追加 journal、替换 snapshot，并在日志过大且快照安全后压缩日志。它适合项目目录内的长期本地工作流；多实例生产服务、网络文件系统和高并发跨主机 worker 应使用 JDBC 或业务方实现自己的 `HarnessStore`。

注意：仓库根目录的 `harness/` 是项目维护者使用的私有 Harness Anything 账本，`.harness/` 是其生成投影；它们不等于 SDK 运行时的 `.ai4j/harness/`，也不应互相读写。

## 6. 嵌入式 SQLite 持久化与 Schema 演进（单机默认）

单机长程工作流与 `ai4j-cli` / AI4J Studio 本地守护进程默认采用**嵌入式 SQLite** 作为权威本地账本，通过 `SqliteHarnessStoreFactory` 与 `SqliteHarnessDataSource` 打开配置好 `HarnessSqlDialect.SQLITE` 的 `JdbcHarnessStore`：

```java
// 默认落盘至 ~/.ai4j/workspaces/<workspaceId>/harness.db
JdbcHarnessStore sqliteStore = SqliteHarnessStoreFactory.openForWorkspace("my-workspace");
// 或指定自定义数据库路径与 harnessId：
// JdbcHarnessStore sqliteStore = SqliteHarnessStoreFactory.open(dbPath, "my-harness");

HarnessPersistence persistence = HarnessPersistence.jdbc(sqliteStore);

AgentHarness harness = AgentHarness.builder()
        .agent(agent)
        .persistence(persistence)
        .build();
```

### 6.1 `SqliteHarnessDataSource` 加固特性

- **WAL + FULL 持久化 PRAGMA**：建库自动启用 `PRAGMA journal_mode=WAL` 与 `PRAGMA auto_vacuum=INCREMENTAL`；每条打开的连接强制应用 `PRAGMA synchronous=FULL`、`PRAGMA foreign_keys=ON` 与 `PRAGMA busy_timeout=5000`。
- **单写多读免死锁并发**：写连接通过公平 `Semaphore` 串行化并以 `BEGIN IMMEDIATE` 开启事务，读连接独立开启并启用 `PRAGMA query_only=ON` 与 `DEFERRED` 快照事务，消除并发读写时的 `SQLITE_BUSY` 锁升级死锁；另提供 `SqliteHarnessDataSource.openReadOnly(dbPath)` 进行严格只读排查（绝不建库或修改 PRAGMA）。
- **原生库目录固定与 24/7 维护**：加载前自动将 `org.sqlite.tmpdir` 固定到 `~/.ai4j/native/`（可通过 `-Dai4j.sqlite.tmpdir=...` 覆盖），避免 Windows 临时目录杀软/锁文件干扰；提供 `checkpointAndVacuum()` 执行 `PRAGMA wal_checkpoint(TRUNCATE)` 与 `PRAGMA incremental_vacuum` 以控制长期运行后的 WAL 体积。

### 6.2 `HarnessSchemaMigrator`（冻结 v1 → v2）与无损 File → SQLite 迁移

- **版本化 Schema 演进（`HarnessSchemaMigrator`）**：在 SQLite、H2 与 PostgreSQL 上统一维护 `ai4j_harness_schema_migrations` 版本表（含 `version`、`description`、`checksum`、`applied_at`），当前已冻结到 `LATEST_VERSION = 2`：
  - `v1_core_harness_schema`：创建 `heads`、`events`、`entities`、`leases`、`relations`、`blobs`、`nodes` 核心表；
  - `v2_indexed_queries_and_column_evolution`：为 `ai4j_harness_heads` 增加 `legacy_migrated_at`、为 `ai4j_harness_entities` 增加 `ref_id`，并补充实体、事件与租约复合索引，每步均校验 SHA-256 摘要且支持幂等重入。
- **自动无损 File → SQLite / JDBC 迁移（`FileToJdbcHarnessMigrator`）**：
  - 对既有 `.ai4j/harness/` 源文件（`state.json`、`journal.jsonl`、`events.jsonl`、`entities.json`、`writer-epoch.json`）保持**严格只读**，绝不删除或改写源目录；
  - 支持 `dryRun=true` 零写入预检，正式迁移在单事务内通过 `ON CONFLICT DO NOTHING` 实现幂等导入，并可选强制往返校验（`verifyRoundTrip=true`）逐集合核对迁移完整性；
  - 在 `ai4j-cli` 本地守护进程中，`LocalSqliteStoreBootstrap` 检测到旧版 `.ai4j/harness/` 且目标 SQLite 账本为空时会自动触发该迁移（`HarnessSqlDialect.SQLITE`），校验通过后原子写出 `sqlite-migration-receipt.json`，校验失败则清理未验证库文件以保证安全重试。

## 7. 集中式 JDBC 持久化（PostgreSQL / H2 / MySQL 等）

多实例服务使用：

```java
HarnessPersistence persistence = HarnessPersistence.jdbc(
        dataSource,
        "shop-A-customer-support");

AgentHarness harness = AgentHarness.builder()
        .agent(customerSupportAgent)
        .persistence(persistence)
        .build();
```

两个参数的含义是：

| 参数 | 含义 |
| --- | --- |
| `dataSource` | 业务应用提供的 JDBC `DataSource`，负责连接池、数据库地址、凭证和事务环境 |
| `harnessId` | 一个逻辑 Harness ledger 的稳定名称，用于在同一数据库中隔离不同项目、店铺或 Agent 系统 |

`"shop-A-customer-support"` 不是 Conversation ID、Session ID，也不会自动创建客服规则。使用同一个 `harnessId` 的 worker 共享同一套 Task/Execution/Wait 状态；使用不同值则是不同的 ledger。ledger 内部还可以用 `scopeKey` 对店铺、项目或子系统进一步分区。

JDBC store 使用完整状态行和 journal 行，并在状态更新时使用事务、行锁和版本条件更新。应用应让所有需要共享长期状态的实例连接到同一个数据库和同一个 `harnessId`，并为数据库备份、清理策略、迁移窗口和连接池设置运维规则。

当前自动建表 DDL 使用 `TEXT` 保存 JSON 状态，这与 SDK 现有 `JdbcAgentMemory` 的约定一致，已在 H2 回归测试中验证，适合 MySQL、MariaDB、PostgreSQL、H2 和 SQLite 一类数据库。Oracle、SQL Server 或带有不同大字段类型的数据库不应仅凭 JDBC 连接成功就假定自动 DDL 可用；业务方应在目标数据库上预建等价的两张表，或为该数据库实现自己的 `HarnessStore`，并把 schema 初始化作为部署迁移的一部分。

## 8. 离线审计哈希链验签与开源公开账本同步

### 8.1 纯离线审计验签（`HarnessOfflineAuditVerifier`）

与 `HarnessAuditExporter`、`AuditManifest`、`AuditChainRecord` 和 `DeliveryCertificateRecord` 配套，`HarnessOfflineAuditVerifier` 是**零数据库、零守护进程、零 `HarnessStore` 依赖**的纯离线密码学校验器：

- 读取导出的 JSONL 审计分片与 `AuditManifest`，按 fail-closed 原则逐项校验：原始字节 SHA-256 `entriesDigest`（可捕获任意 1 字节篡改）、单调递增 `seq`、强制非空 `actor` 归因、`payloadDigest`、逐条 `prevChainHash -> chainHash` 哈希链、分片 `manifest.rootHash`，以及跨分片 `prevRootHash` / `firstPrevChainHash` 连续性；
- 支持通过 `verifyDeliveryCertificate(cert, manifest)` 独立校验任务交付证书的完结摘要与 Manifest 绑定关系。

### 8.2 开源仓库公开账本同步（`PublicLedgerSyncService`）

当团队需要在开源 Git 仓库中提交结构化治理记录（而将 SQLite 权威库保留在本地）时，`PublicLedgerSyncService` 与 `PublicLedgerSanitizer` 提供严格白名单的按 ID Markdown/JSON 导出与回导能力：

- **仅允许导出 5 类白名单路径**：`decisions/dec_<id>.md`、`rules/rule_<id>.md`、`facts/fact_<id>.md`、`works/work_<id>/summary.md` 与 `certificates/cert_<id>.json`；租约、会话、心跳、Wait、Escalation、Fleet 节点、委托令牌与运行时凭证永不导出；
- **Fail-Closed 敏感信息脱敏与 Git 锁感知**：提供 `PRIVATE_LOCAL_ONLY`、`PUBLIC_EXPORT_REDACT`（默认，脱敏各类 API Key、Bearer Token、PEM 私钥与 Windows/POSIX 本机路径为 `[REDACTED_SECRET]` / `[REDACTED_LOCAL_PATH]` 并执行二次残留审计）和 `PUBLIC_EXPORT_STRICT_REJECT`（命中即拒绝导出）；存在 `.git/index.lock` 时由 `DocSyncGuard` 自动暂停。

## 9. 没有生产 In-Memory Harness Store

Harness 的长期事实、Task、Execution、Wait、checkpoint、lease 和审计不能只放在 JVM 堆里，所以 SDK 不提供生产用的 `InMemoryHarnessStore`。

Agent 侧的 `AgentMemory` 仍然可以按现有 SDK 方式配置；它是模型上下文状态，不等于 Harness ledger。要实现长程恢复，必须让 Harness 使用嵌入式 SQLite、File、集中式 JDBC 或业务方实现的持久化 `HarnessStore`。测试也应使用临时 SQLite / File store 或测试数据库，这样可以真正覆盖重启恢复、并发和 journal 行为。
