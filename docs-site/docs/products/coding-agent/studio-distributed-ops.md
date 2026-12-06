---
title: AI4J Studio 分布式控制面运维手册（Desktop GUI & OpenTUI）
description: 全面介绍 AI4J Studio Desktop（CenterOpsPanel、后端驱动统一登录壳、O(Active) 游标分页、SSE 增量推送、Fleet/Dispatch/PeerInbox/Mesh 控制面）与 OpenTUI（--attach / --center、/center、/mesh、/packages、/dispatch、/dispatch-review、/recover、/peers 命令集、6 分区全屏双栏模式与完整快捷键）连接与运维 ai4j-harness-hub 的实操流程。
tags: [concept, desktop, tui, harness, fleet, dispatch, distributed]
---

# AI4J Studio 分布式控制面运维手册（Desktop GUI & OpenTUI）

在接入中心化 PostgreSQL `ai4j-harness-hub` 后，运维人员与人类 Owner 可以通过 **AI4J Studio Desktop GUI**（原生 Tauri 应用或 Web-hosted 静态托管）或 **OpenTUI（`ai4j-tui`）** 直接连接远端中心，完成统一登录、游标分页浏览账本、实时 SSE 增量观测、治理审批、执行纠偏（Steer）、边缘节点管理、M2 身份包/能力标签派发/独立审阅/原子恢复、同中心 PeerInbox 协同与 EasyTier 组网控制。

:::note 当前 UI 与跨租户边界说明
AI4J Studio Desktop 与 OpenTUI（`ai4j-tui`）均已内置完整的 **`Dispatch`（身份包、能力标签派发、独立审阅 `dispatch-review` 与断线恢复 `recover-dispatch`）** 与 **`PeerInbox`（同中心协同收件箱、行内回复与 Ack）** 控制面与 M2 增量 SSE 同步；跨租户 A2A 桥接仍以显式白名单 REST / SSE / SDK 接口为主，详见 [`ai4j-harness-hub` 独立控制面部署、M2 调度协同与四场景演进指南](/docs/agent/harness-hub-deployment) 与 [同中心 PeerInbox 与跨租户 A2A 安全桥接指南](/docs/agent/harness-peer-inbox-and-a2a-bridge)。
:::

---

## 1. AI4J Studio Desktop GUI（`HarnessView` → `CenterOpsPanel`）

在左侧边栏进入 **`Harness 控制面`**（`data-testid="nav-harness-control"`）并切换至 **`中心运维`**（`data-testid="harness-nav-center"`），即可进入 `CenterOpsPanel`。

### 1.1 连接模式、本机 Hub 托管与公开只读看板

- **场景 2 本机 Hub 一键托管（`LocalHubCard`）**：在未登录远端中心时，Studio Desktop 展示 **`LocalHubCard`**（底层对接 `ai4j-cli` 的 `HarnessHubProcessManager` 与 `/api/hub/*` 路由，亦可直接使用 `ai4j-cli hub start|status|stop`），一键拉起本机单文件 H2 版 `ai4j-harness-hub` 并生成本机主力 Edge 与副机 B/C 的接入命令。详见 [`ai4j-harness-hub` 独立控制面部署与四场景演进指南](/docs/agent/harness-hub-deployment)。
- **Web-hosted 同源自动探测与场景 4 公开只读看板（`WebHostedHubShell` / `PublicHarnessBoardView`）**：当 `ai4j-desktop/dist` 由 `ai4j-harness-hub` 同源托管并在浏览器打开时，`AppEntryGate` 自动探测 `/api/auth/methods` 与 `/api/public/harness/board`，自动进入 `WebHostedHubShell`；若中枢开启了可选公开只读看板，未登录访客默认浏览脱敏的 `PublicHarnessBoardView`，维护者点击 **登录控制台**（`public-board-sign-in-btn`）切入 `CenterAuthShell`。
- **多中心 Profile 管理**：支持管理多个远端中心地址（默认回退 `local-center` → `http://127.0.0.1:8080`，`basePath: "/api/harness"`），保存于 `localStorage`（`ai4j:center:profiles:v1` / `ai4j:center:activeProfileId:v1`）。
- **本地存储零凭证净化**：`sanitizeCenterProfileForStorage` 在落盘前强制剥离所有模型 Key、Git Token、SSH 私钥与明文密码字段，避免敏感凭据进入浏览器本地存储。

### 1.2 后端驱动的统一登录壳（`CenterAuthShell`）

`CenterAuthShell` 完全由中心 `GET /api/auth/methods`（404 时回退 `${basePath}/auth/methods`）驱动，**前端零硬编码认证厂商逻辑**：

- 根据服务端返回的 `methods[]` 动态渲染认证方式标签页（如 `auth-local`、`auth-satoken`、`auth-oidc` 等任意后端插件）；
- 按 `authMode`（`LOCAL_SINGLE_OWNER`、`PASSWORD_TOKEN`、`OIDC_SSO`、`NODE_TOKEN`）与 `loginFields` 动态生成输入项，字段名含 `password` / `secret` / `token` 时自动掩码；
- 当后端声明 `interactiveLoginUrl` 时，额外展示外部 SSO 登录入口与 `Issuer` 信息；
- 所有已认证请求统一携带 `Authorization: Bearer <accessToken>` 与 `X-Ai4j-Tenant-Id: <tenantId>`，所有写操作均自动生成并携带 `Idempotency-Key`。

### 1.3 `O(Active)` 游标分页账本与 Owner 治理（`CenterLedgerPane`）

登录成功后默认进入 **`账本与治理`（`Ledger`）** 子标签页，**零全量 `/overview` 轮询**，全部采用服务端键集游标分页（默认每页 `100` 条）：

- **左栏（Work → Task 阻塞树）**：
  - 支持按 `Scope` 与状态（`BLOCKED`、`ACTIVE`、`IN_REVIEW`、`DONE`）筛选；
  - `buildWorkBlockerTree` 按 `blockedCount` 降序 → `inReviewCount` 降序 → `totalTasks` 降序置顶待处理工作包；
  - 底部展示已加载计数与页码（`center-ledger-summary`），点击 **`Load Next Page (Cursor)`**（`center-ledger-load-more`）向后端拉取下一页并做 `O(N+M)` ID 去重合并，到达末尾显示 `End of stream`（`center-ledger-end`）；
  - 单个 Work 下默认渲染前 `100` 条 Task，可按步长 `100` 展开或展开全部，防止大规模账本 DOM 卡顿。
- **右栏（任务详情、Steer 与 `SupervisoryAgenda`）**：
  - 查看选中任务的租约与 `writerEpoch`，直接向运行中 Execution 发送实时 **Steer 纠偏指令**（`POST /executions/{executionId}/steer`）；
  - 在 **`SupervisoryAgenda`** 卡片查看 `Awaiting` 与 `Follow-Up` 计数：
    - 对待审 Submission 支持一键 **Approve & Complete**（顺序执行 `POST /submissions/{id}/reviews` → `POST /submissions/{id}/consents` → `POST /tasks/{id}/complete`）或 **Request Changes**；
    - 对待决 Escalation 支持点选建议项或输入自定义裁决意见提交（`POST /escalations/{id}/answer`）。

### 1.4 实时 SSE 增量同步与冲突横幅（`centerSse.ts`）

- 默认使用带 `Authorization`、`X-Ai4j-Tenant-Id` 与 `Last-Event-ID` 头的 `fetch` 流式读取连接 `GET ${basePath}/events/stream?afterSeq=<n>&limit=<n>&tenantId=<id>`（可选 `EventSource` 模式）。
- 断线后按指数退避（`600ms` 起，最高 `15000ms`）携带单调递增 `lastSeq` 自动续接。
- 严格校对帧内 `tenantId === activeTenantId`，并基于最近 `512` 条 `seq` / `eventId` 窗口去重，实时原地修补 `WORK`、`TASK`、`EXECUTION` 与 `FLEET_NODE` 状态。
- 顶部状态胶囊（`center-sse-badge`）显示 `SSE Live Connected` / `Connecting SSE…` / `SSE Reconnecting…` 与当前 `Seq #<seq>`。
- 遇到关键并发或安全冲突错误码（`STALE_READ_SET`、`EPOCH_FENCED`、`ZERO_CREDENTIAL_VIOLATION`、`PROTOCOL_VERSION_UNSUPPORTED`、`AUTH_SELF_REVIEW_DENIED`、`IDEMPOTENCY_KEY_CONFLICT`、`NODE_PENDING_APPROVAL`、`NODE_DRAINING`）时，自动在顶部渲染 `CenterConflictBanners` 告警横幅。

### 1.5 Fleet 节点控制面与 EasyTier 组网卡片（`CenterFleetTab` & `CenterMeshCard`）

切换至 **`Fleet`** 子标签页（`center-subtab-fleet`）：

- **顶部 `CenterMeshCard`**：直接对接本地守护进程 `GET /api/mesh/status` 与 `POST /api/mesh/toggle`（在未登录中心前同样可见，方便先打通 P2P 虚拟私网再登录中心）。详见 [外部托管 EasyTier 组网插件](/docs/extending/plugins/easytier-mesh-plugin)。
- **一次性邀请码签发**：填写可选 `preboundNodeId` 与 `ttlMinutes`（默认 `30`），调用 `POST /nodes/invites`，**一次性展示并允许复制 `inviteCode`**，同时提示中心仅存哈希。
- **节点审批与治理**：按 `ALL | PENDING_APPROVAL | ACTIVE | DRAINING | REVOKED` 筛选节点；对 `PENDING_APPROVAL` 节点点击批准并复制一次性 `credentialToken`；对 `ACTIVE` 节点的 **Drain** 与 **Revoke** 操作均强制走 Radix `<Dialog>` 二次确认弹窗并可填写审计原因。

---

## 2. OpenTUI（`ai4j-tui`）分布式连接与全屏双栏模式

### 2.1 启动参数与环境变量

`ai4j-tui` 支持通过命令行参数或环境变量直接连接 Harness Center，或自动探测目标地址类型：

```bash
# 1. 自动探测目标：若端点提供 /api/auth/methods（或 {basePath}/auth/methods），自动进入 Center 模式；
#    否则作为本地/远端 ai4j-cli 守护进程连接
ai4j-tui --attach https://center.example.com

# 2. 显式指定 Center、Profile、租户与令牌（Profile 保存在 ~/.ai4j/center-profiles.json，权限 0600）
ai4j-tui \
  --center https://center.example.com \
  --profile prod-acme \
  --tenant acme-prod \
  --base-path /api/harness \
  --token "${AI4J_CENTER_TOKEN}"

# 3. 复用已保存的命名 Profile
ai4j-tui --profile prod-acme
```

完整 CLI 参数与环境变量映射：

| CLI 参数 | 对应环境变量 | 说明 |
| :--- | :--- | :--- |
| `--attach <url>` | `AI4J_SERVER_URL` | 自动探测连接 `ai4j-cli` 守护进程或 Harness Center |
| `--center <url>` | `AI4J_CENTER_URL` | 显式进入 Harness Center 模式（不拉起本地 JVM 守护进程） |
| `--profile <name>` / `-p` | `AI4J_CENTER_PROFILE` | 读取或保存 `~/.ai4j/center-profiles.json`（`0600` 权限，Zero-Credential 净化） |
| `--tenant <id>` / `-t` | `AI4J_CENTER_TENANT` | 目标租户 ID（请求头 `X-Ai4j-Tenant-Id`） |
| `--base-path <path>` | — | Center API 根路径（默认 `/api/harness`） |
| `--token <token>` | `AI4J_CENTER_TOKEN` / `AI4J_SERVER_TOKEN` | Bearer 访问令牌 |
| `--workspace <dir>` / `-w` | — | 指定工作区目录（默认当前目录） |
| `--stdio` / `--jar <path>` / `--demo` | `AI4J_CLI_JAR` | 单窗口 STDIO 桥接 / 指定 fat JAR / 离线视觉演示 |

### 2.2 `/center`、`/mesh`、M2 调度协同与账本检查斜杠命令

| 命令 | 作用 |
| :--- | :--- |
| `/center` 或 `/center open` | 打开 **Fullscreen Center Dual-Pane** 6 分区全屏双栏控制面 |
| `/center status` | 输出当前 Profile、URL、租户、登录状态与 `SSE: <status> (#<lastSeq>)` |
| `/center methods`（别名 `/center auth`） | 查询 `GET /api/auth/methods`，列出服务端支持的认证插件与字段 |
| `/center login [providerId] [username] [password]` | 按发现的 `authMode` 自动执行 `LOCAL`、`PASSWORD`、`OIDC_JWT` / Device Code 或 `NODE_TOKEN` 登录 |
| `/center device [providerId]` / `/center device-complete` | 发起 OIDC RFC 8628 Device Code 流程（或输出 `interactiveLoginUrl`），并在授权后换取 Center 会话保存至 Profile |
| `/center token <bearerToken>` | 写入 Bearer Token 并经 `GET /auth/me` 校验保存 |
| `/center logout` | 调用 `POST /auth/logout` 并清除本地保存的 `accessToken` |
| `/packages [agents\|squads\|inspect <agent\|squad> <name>] [--scope <s>]` | 查看当前租户活跃 Agent / Squad 身份包列表或检查单个包的版本、模型、能力与标签（别名 `/package`） |
| `/dispatch <taskId> [--agent <id>] [--squad <id>] [--tags a,b] [--node <id>] [--model <m>] [--strict]` | 按能力标签向 Edge 派发任务；传入 `--preview` 时仅预览候选节点与剩余并发槽位（无需 `<taskId>`） |
| `/dispatch-review <taskId> [--submission <id>] [--reviewer <agentId>] [--strict-node] [--tags a,b] [--node <id>] [--model <m>]` | 为已提交的 `IN_REVIEW` 任务自动派生独立 `REVIEW` 执行单（严格拦截自审 `409 SELF_REVIEW_FORBIDDEN`） |
| `/recover <executionId\|stale> [--mode REQUEUE\|REASSIGN\|MARK_UNKNOWN] [--force] [--stale-ms <ms>] [--node <id>] [--tags a,b] [--limit <n>] [--reason <text>]` | 对单个执行单或租户级失联/超时执行（`stale`）发起原子接管恢复并递增 `fencingToken` |
| `/peers [inbox [--status PENDING\|UNREAD\|REPLIED\|ACKNOWLEDGED] [--recipient <id>] [--corr <id>] [--include-expired] [--limit <n>]]` | 分页查看同中心租户隔离 `PeerInbox`（别名 `/peer`） |
| `/peers send <toNode> <message> [--subject <s>] [--corr <id>]` | 向同租户 Actor / Edge 发送零凭据协同消息 |
| `/peers reply <msgId> <message> [--subject <s>] [--corr <id>]` / `/peers ack <msgId>` | 行内关联回复（保留 `replyToMessageId`）或确认已读（`ACKNOWLEDGED`） |
| `/mesh` / `/mesh status`（别名 `info`、`peers`） | 查询本地守护进程 `/api/mesh/status` 并输出状态、虚拟 IPv4、PID 与 Peer 拓扑（最多展示 8 条） |
| `/mesh on [networkName] [--peer <uri>] [--ipv4 <cidr>] [--secret-env <ENV>]` | 开启 EasyTier 组网（别名 `start`、`enable`） |
| `/mesh off` | 关闭 EasyTier 组网（别名 `stop`、`disable`） |
| `/decisions [filter]` / `/facts [query]` / `/readset [executionId]` / `/blockers [targetId]` | 快速检查架构决策、已验证 Fact、`STALE_READ_SET` 因果读集合与 Work→Task 阻塞树 |

### 2.3 全屏双栏控制面（`HarnessCenterDualPane`）、M2 增量 SSE 与快捷键

以 Center 模式启动、输入 `/center`，或在 `HarnessModal`（`Ctrl+G` / `Ctrl+H`）中按 **`f`** 均可进入 6 分区全屏双栏控制面：

- **顶栏**：显示当前模式（`FULLSCREEN DUAL-PANE` / `OVERLAY`）、Profile 与租户、实时 SSE 状态与序列号（`SSE:<STATUS> #<lastSeq>`）以及游标页码与可视行区间。
- **左栏（52% 宽）**：6 个分区 Tab（`1:Tasks`、`2:Agenda`、`3:Works`、`4:Fleet`、**`5:Dispatch`**、**`6:Peers`**），每页 `50` 条服务端游标数据 + `18` 行滑动视口。
- **右栏（Inspector）**：实时展示当前选中对象的完整审计详情；位于 `4:Fleet` 分区时同步显示 `EasyTier Mesh` 状态与 Peer 列表；位于 `5:Dispatch`（`CenterDispatchPane`）展示已安装 Agent/Squad 身份包、派发执行单与失联恢复摘要；位于 `6:Peers`（`CenterPeerInboxPane`）展示消息正文、`correlationId` / `replyToMessageId` 与已读状态。
- **增量 M2 SSE 无轮询修补（`centerM2Sse.ts`）**：订阅 `package.installed`、`execution.dispatched`、`review.dispatched`、`dispatch.recovered` 及 `peer.*`（含 `peer.message_received`、`peer.message.replied`、`peer.message.acknowledged`）帧，严格校验租户一致与单调递增 `seq`，直接原地增量修补活跃视图，零全量 `/overview` 轮询。

完整快捷键表（来自 `centerDualPaneState.ts`）：

| 快捷键 | 行为 |
| :--- | :--- |
| `f` | 在全屏双栏（`FULLSCREEN DUAL-PANE`）与浮层（`OVERLAY`）之间切换 |
| `1` / `2` / `3` / `4` / `5` / `6` / `Tab` | 切换分区（`Tasks` / `Agenda` / `Works` / `Fleet` / `Dispatch` / `Peers`） |
| `d` / `i` | 直达 `5:Dispatch` / `6:Peers` 分区 |
| `j` / `k` / `↑` / `↓` | 上下移动选中行（18 行滑动视口） |
| `n` / `p` | 服务端游标翻页（下一页 / 上一页，`cursorStack`，每页 50 条） |
| `y` | 单键批准：`4:Fleet` 中审批 `PENDING_APPROVAL` 节点；`2:Agenda` / `1:Tasks` 中执行 Review `APPROVED` + Consent + Complete 闭环 |
| `x` | 单键退回：对选中 Submission 提交 `CHANGES_REQUESTED` |
| `s` | 打开行内 `Steer >` 输入框，回车调用 `POST /executions/{id}/steer` |
| `a` | 打开行内 `Answer Escalation >` 输入框（留空回车默认采纳 `recommend`），调用 `POST /escalations/{id}/answer` |
| `v` | 对选中的 `IN_REVIEW` 任务一键发起独立审阅派发（`dispatch-review`） |
| `R`（`Shift+R`） / `u` | 对当前选中执行单发起原子接管恢复（`recover-dispatch`） / 触发租户级失联超时扫描恢复（`recover stale`） |
| `c` / `K`（`Shift+K`） | 在 `6:Peers` 中确认选中消息已读（Ack） |
| `m` / `Enter` | 在 `6:Peers` 中打开行内回复输入框（`peer_reply`），回车提交并保留 `replyToMessageId` |
| `l` | 后端驱动登录：自动续完挂起的 Device Code，或按 `/api/auth/methods` 自动登录 `LOCAL_SINGLE_OWNER`、发起 OIDC Device Code，或打开掩码输入框（支持 `username:password` 或 Bearer Token） |
| `r` | 刷新当前游标页 |
| `Esc` | 取消当前行内输入或退出全屏双栏 |

---

## 3. 继续阅读

- 部署中心 PostgreSQL `FORCE RLS` 与完整配置：[Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)
- 安装和排障宿主机 EasyTier 组网：[外部托管 EasyTier 组网插件（ai4j-plugin-easytier）](/docs/extending/plugins/easytier-mesh-plugin)
- 跑通真实浏览器 + REST/SSE + 数据库跨层自动化验收：[do-anything (da) 跨层验收套件与 CI 门禁手册](/docs/production/da-cross-layer-e2e-acceptance)
