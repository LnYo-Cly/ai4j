---
sidebar_position: 4
title: do-anything (da) 跨层验收套件与 CI 门禁手册
description: 说明 ai4j-sdk 仓库中 e2e/da/ 生产级跨层浏览器验收套件（UI + REST/SSE + 只读 db.query）、da update --check 与 da lint/run/report 工作流、${env:...} 密钥脱敏规范以及 .github/workflows/studio-ci.yml 的 desktop-da-e2e PR 必跑门禁。
tags: [reference, testing, e2e, da, ci]
---

# `do-anything` (`da`) 跨层验收套件与 CI 门禁手册

对于 `ai4j-desktop`（AI4J Studio Web / Tauri 前端）与 Harness Center 之间的交互式控制面链路，单测与静态构建无法覆盖“真实浏览器点击 → REST 写库 → SSE 增量回推 DOM → 数据库落盘一致性”的跨层契约。

仓库落地了基于 [**`do-anything` (`da`)**](https://github.com/LnYo-Cly/do-anything) 的确定性、无模型跨层验收套件（`e2e/da/`），并已接入 `.github/workflows/studio-ci.yml` 的 **`desktop-da-e2e`** 作为 PR 必跑硬门禁（目标耗时 2 分钟内，单次双用例实测约 20–40 秒）。

---

## 1. 仓库目录结构与核心组件

```text
e2e/da/
  README.md                               # 套件说明与运行速查
  server/
    center-e2e-server.mjs                 # 零 npm 依赖（Node 22.5+ node:sqlite / Bun bun:sqlite）临时 Center + SSE + SQLite 托管服务
    hub-pg-harness.mjs                    # 真实 ai4j-harness-hub Fat JAR（单副本 / 双副本 HA）+ 真实 PostgreSQL 15/17 FORCE RLS + Redis 启停与清理编排器
    resp-pubsub-broker.mjs                # 零依赖本地 RESP2 TCP Pub/Sub 代理与探针客户端（用于本地无外置 Redis 运行 --mode hub-ha）
    knowledge-e2e-server.mjs              # Knowledge Wave 1 跨层本地托管服务（Wiki 编译 SSE、Pipeline 预览、真实路径探测）
  cases/
    01-center-auth-and-ledger.yaml        # 快速模式用例 1：认证发现、登录、游标分页、Fleet 视图、EasyTier 开关与 DB 核验
    02-center-governance-and-db.yaml      # 快速模式用例 2：审批闭环、Escalation 裁决、Steer、实时 SSE 推送、节点审批与 DB/事件一致性
    03-hub-real-pg-e2e.yaml               # 真 Hub 模式用例 3（M1）：真实 Java ai4j-harness-hub + PostgreSQL FORCE RLS + Actuator + 公开看板 + UI/SSE/DB 四层真连
    04-hub-m2-dispatch-peer-e2e.yaml      # 真 Hub 模式用例 4（M2）：身份包校验安装、能力标签派发、独立审阅 dispatch-review、原子接管 409 EPOCH_FENCED、PeerInbox UI + PG FORCE RLS 四层真连
    05-knowledge-wave1-e2e.yaml           # Knowledge 模式用例 5：KnowledgeMountPill、Wiki GFM/wikilinks/编译 SSE、Pipeline 预览、Auto-Tune 只读保护与路径探测
    06-hub-m3-ha-redis-sse-e2e.yaml       # 真 Hub HA 模式用例 6（M3）：双副本无状态 Hub（hub-a + hub-b）+ PG FORCE RLS + Redis 7 跨副本 SSE 扇出四层真连
scripts/
  run-da-e2e.mjs                          # 统一验收编排器（支持 --mode sqlite | hub | hub-ha | knowledge，自动完成 lint、启停、跑测、失败导出与清理）
```

### 临时托管服务（`e2e/da/server/center-e2e-server.mjs`）

- 绑定 `127.0.0.1:0` 临时端口，同时托管 `ai4j-desktop/dist` 静态产物与 Harness Center HTTP / SSE 契约。
- SQLite 采用 `PRAGMA journal_mode = DELETE`，确保外部只读 `da db.query` 能够立即观测到已提交事务。
- 预置测试集包含：2 个 Work（`work-e2e-alpha`、`work-e2e-beta`）、103 个 Task（`task-e2e-001` `IN_REVIEW` 关联 `sub-e2e-001`、`task-e2e-002` `BLOCKED` 关联 `exec-e2e-002`、`task-e2e-003`..`task-e2e-103` `ACTIVE`）、1 个开放 Escalation（`esc-e2e-001`）、2 个 Fleet 节点（`edge-gpu-01` `ACTIVE`、`edge-canary-02` `PENDING_APPROVAL`），以及初始态为 `STOPPED` 的 EasyTier Mesh。

---

## 2. 六条跨层验收用例覆盖矩阵

| 用例文件 | 核心验证链路（Browser UI + HTTP + SSE + `db.query`） |
| :--- | :--- |
| `01-center-auth-and-ledger.yaml` | 1) `http.request` 校验 `GET /api/auth/methods` 与 `POST /api/harness/auth/login`（`${env:AI4J_DA_LOGIN_USER}` / `${env:AI4J_DA_LOGIN_PASSWORD}`）；<br />2) 浏览器打开 `1440x900` 页面进入 `nav-harness-control` → `harness-nav-center`，确认登录前 `center-mesh-state` 为 `STOPPED`；<br />3) `auth-local` 登录并确认 `center-sse-badge` 到达 `SSE Live Connected`；<br />4) 校验首屏 `Loaded 100 items · Page 1`，点击 `center-ledger-load-more` 游标加载至 `Loaded 103 items · Page 2`、`End of stream` 与 `task-e2e-103`；<br />5) 切换 `center-subtab-fleet` 检查节点状态，两次切换 `center-mesh-toggle` 校验 `STOPPED` → `CONNECTED`（`10.144.144.10` + `edge-gpu-01`）→ `STOPPED`；<br />6) `db.query` 校验 `ai4j_harness_entities` 中 `TASK` 总数为 `103` |
| `02-center-governance-and-db.yaml` | 1) UI 一键批准 `center-agenda-approve-sub-e2e-001` → 校验 UI 状态 `DONE` + HTTP `GET /tasks?status=DONE` + `db.query`（`TASK=DONE`、`CONSENT=APPROVED`）；<br />2) UI 提交 Escalation 裁决（`esc-e2e-001`）→ 校验 `Awaiting 0` / `Follow-Up 1` + `db.query`（`ESCALATION=ANSWERED` 且 `task-e2e-002` 解阻为 `ACTIVE`）；<br />3) UI 对 `exec-e2e-002` 发送 Steer 指令 → `db.query` 校验 `STEER` 落库为 `PENDING`；<br />4) 外部 `http.request` `POST /api/harness/tasks`（带 `Idempotency-Key`）创建 `task-e2e-sse-live` → **不刷新页面**直接断言 DOM 经 SSE 实时出现该任务，并校验 `ai4j_harness_events` 已记录全部 4 类事件（`task.completed`、`escalation.answered`、`steer.injected`、`task.created`）；<br />5) 切至 Fleet 页审批 `edge-canary-02` → 断言 UI 变为 `ACTIVE` 且 `ai4j_harness_nodes` 状态落库为 `ACTIVE` |
| `03-hub-real-pg-e2e.yaml`（`--mode hub`） | 1) 启动真实打包的 **`ai4j-harness-hub` Fat JAR（JDK 21 / `-Psb3` 虚拟线程）**，托管真实编译的 `ai4j-desktop/dist`，以非超管 `NOSUPERUSER NOBYPASSRLS` 角色连接真实 **PostgreSQL 15/17**；<br />2) 校验 `/actuator/health/readiness`（`UP`）与 `/actuator/prometheus`（`ai4j_harness_hub_status` 标签 `storage_mode="postgresql"`、`dialect="POSTGRESQL"`）；<br />3) 校验 `/api/auth/methods`、错误令牌 `401`、`${env:AI4J_HUB_LOCAL_TOKEN}` 登录与场景 4 公开只读看板 `GET /api/public/harness/board` 脱敏字段；<br />4) 浏览器自动进入 `web-hosted-hub-shell` → `public-board-view` → 点击 `public-board-sign-in-btn` 登录 `center-auth-shell` → `SSE Live Connected` → UI 发送 Steer（`steer.injected`）→ 外部创建 Task 经真实 SSE 落入浏览器 DOM → UI 审批 `edge-hub-pg-01` → 任务提交与自审拦截（`403 AUTH_SELF_REVIEW_DENIED`）；<br />5) 真实 PostgreSQL `da db.query` 校验未设 `app.tenant_id` 时表所有者查询返回 **0 行**（`FORCE RLS` 负向证明）、`pg_class` 7 张核心表全部启用 `FORCE RLS` 以及 `entities` / `events` / `nodes` 强一致 |
| `04-hub-m2-dispatch-peer-e2e.yaml`（`--mode hub`） | 1) 校验 `/actuator/prometheus` 暴露 `sse_fanout_mode="LOCAL_ONLY"` 与 `ai4j_harness_hub_sse_subscribers`，并通过 `${env:AI4J_HUB_LOCAL_TOKEN}` 登录；<br />2) 无头 Chromium 登录同源 Web GUI → 切至 **Dispatch** 页签，通过弹窗校验并安装 `agent.json`（`reviewer-pro`）与 `squad.json`（`core-delivery-squad`），预览候选节点并发起能力标签派单 → 切至 **PeerInbox** 页签完成消息发送、行内回复与确认（Ack）；<br />3) REST / Edge 协议层完成能力标签认领、任务提交、`dispatch-review` 自审拦截（`409 SELF_REVIEW_FORBIDDEN`）与独立 `REVIEW` 执行认领、以及 `recover-dispatch` 原子接管并验证失联旧 Worker 迟到回传 `/edge/outcome` 与 `/edge/heartbeat` 均返回 `409 EPOCH_FENCED`；<br />4) 真实 PostgreSQL `FORCE RLS` 直查 `ai4j_harness_entities`（`AGENT_BLUEPRINT`、`SQUAD_PACKAGE`、`REVIEW EXECUTION`）、`ai4j_harness_leases`（旧租约已释放且新 `fencing_token` 严格递增）、`ai4j_harness_peer_inbox`（`REPLIED` 父行 + `ACKNOWLEDGED` 回复行）、`ai4j_harness_events`（4 类 M2 事件）及无租户探针 0 行 |
| `05-knowledge-wave1-e2e.yaml`（`--mode knowledge`） | 验证 Knowledge Workbench Wave 1：`POST /knowledge/paths/inspect` 本地路径分类、Chat Composer `KnowledgeMountPill`（`TOOL_AUTO` ↔ `PRE_RETRIEVE`）、Wiki GFM / `[[wikilink]]` / `[S1]` 跳转、跨 Tab 不中断的 Wiki 编译 SSE、Pipeline 预览与只读 Auto-Tune 防穿透保护 |
| `06-hub-m3-ha-redis-sse-e2e.yaml`（`--mode hub-ha`） | 1) 启动 **两个无状态 `ai4j-harness-hub` 副本**（`hub-a` `${base}` + `hub-b` `${replica_base}`），共享同一隔离 **PostgreSQL 15/17 `FORCE RLS`** Schema 与 **Redis 7**（或本地零依赖 `resp-pubsub-broker.mjs`）；<br />2) 校验双副本 `/actuator/health/readiness`（`UP`）与 `/actuator/prometheus`（`sse_fanout_mode="REDIS_PUBSUB"`），并通过空事件 `PUBLISH` 探针确认双副本 Pub/Sub 订阅均已就绪；<br />3) 无头 Chromium **仅连接 `hub-b`**，验证 `SSE Live Connected` 与副本级订阅者指标隔离（`hub-a` `0.0` vs `hub-b` `1.0`）；<br />4) 所有写请求（`POST /works`、`/tasks`、`/transition`、`/executions`、`/steer`、`/packages/agents/install`、`/peers/messages`）**全部发往 `hub-a`**，**零刷新**断言 `hub-b` 浏览器 DOM 实时收到 Ledger、`Dispatch`（`ha-worker-agent`）与 `PeerInbox`（`peers-sse-sync-badge`）跨副本 SSE 更新；<br />5) 直查 PostgreSQL `FORCE RLS` 无租户 0 行负向探针与 `entities` / `peer_inbox` / `events` 强一致落库 |

---

## 3. 本地运行手册

### 3.1 前置检查（强制执行 `da update --check`）

在编写或执行 `da` 验收前，先确认本机已安装 `da` 并检查版本更新（`scripts/run-da-e2e.mjs` 也会在启动阶段自动打印）：

```bash
da --version
da update --check
# 若提示存在新版本，可按需执行：
# da update
```

### 3.2 一键运行完整套件（推荐：`scripts/run-da-e2e.mjs`）

```bash
# 1. 全量运行（自动构建 ai4j-desktop、拉起临时 Center + SQLite、执行 da lint + da run 并自动清理临时目录）
node scripts/run-da-e2e.mjs

# 2. 已构建过 ai4j-desktop/dist 时跳过前端构建，并执行 2 轮独立隔离复跑验证确定性
node scripts/run-da-e2e.mjs --skip-build --repeat 2

# 3. 失败时导出离线 HTML 报告与失败现场包（仅退出码非 0 时落盘，不污染仓库目录）
node scripts/run-da-e2e.mjs --skip-build --failure-artifact-dir /tmp/ai4j-da-failures

# 4. 真 ai4j-harness-hub Fat JAR + 真实 PostgreSQL 15/17 FORCE RLS 四层联调验收（--mode hub）
AI4J_TEST_PG_BIN=/usr/lib/postgresql/15/bin \
node scripts/run-da-e2e.mjs --mode hub

# 5. 双副本无状态 Hub + PostgreSQL FORCE RLS + Redis 跨副本 SSE 四层 HA 验收（--mode hub-ha）
# 本地未配置外置 Redis 时自动拉起零依赖 resp-pubsub-broker.mjs；CI 接入真实 redis:7-alpine
AI4J_TEST_PG_BIN=/usr/lib/postgresql/15/bin \
node scripts/run-da-e2e.mjs --mode hub-ha --skip-build --skip-hub-build
```

`scripts/run-da-e2e.mjs` 支持的全部参数与环境变量：

| 参数 / 环境变量 | 说明 |
| :--- | :--- |
| `--mode <sqlite\|hub\|hub-ha\|knowledge>` | 运行模式：默认 `sqlite`（零依赖快速 PR 门禁）；`hub`（单副本真 `ai4j-harness-hub` + PG 15/17 `FORCE RLS` 跑 `03`/`04`）；`hub-ha`（双副本无状态 Hub + PG `FORCE RLS` + Redis 7 跨副本 SSE 跑 `06`）；`knowledge`（Knowledge Wave 1 跑 `05`） |
| `--hub-jar <path>` / `--skip-hub-build` | `--mode hub` / `hub-ha` 下显式指定 Fat JAR 路径或跳过 Maven `-Psb3` 打包 |
| `--skip-build` | 复用已有 `ai4j-desktop/dist/index.html`（缺失时报错退出） |
| `--cases <path>` | 覆盖用例目录或单文件路径（`sqlite` 默认 `01`/`02`；`hub` 默认 `03`/`04`；`hub-ha` 默认 `06-hub-m3-ha-redis-sse-e2e.yaml`；`knowledge` 默认 `05-knowledge-wave1-e2e.yaml`） |
| `--repeat <N>` | 本地模式下每轮重建全新临时数据库与随机端口服务（`iter-1..iter-N`）；外部目标模式下直接透传 `--repeat N` 给 `da run` |
| `--failure-artifact-dir <dir>` | 仅在运行失败时调用 `da report <recordDir> -o <dir>/report.html` 并复制 `evidence/`、`failures/`（`--mode hub` / `hub-ha` 额外保存副本日志 `hub-tail.log`） |
| `AI4J_TEST_PG_BIN` 或 `AI4J_TEST_PG_URL` / `AI4J_TEST_PG_USER` / `AI4J_TEST_PG_PASSWORD` | `--mode hub` / `hub-ha` 的 PostgreSQL 来源：本地临时 PG 15+ 集群二进制目录，或外部/CI `postgres:17` 服务容器连接信息 |
| `AI4J_TEST_REDIS_HOST` / `AI4J_TEST_REDIS_PORT` / `AI4J_TEST_REDIS_PASSWORD` | `--mode hub-ha` 外置 Redis 7 服务连接参数（未设置时自动回退至带临时口令认证的本地 `resp-pubsub-broker.mjs`） |
| `AI4J_DA_CENTER_URL` + `AI4J_DA_DB_URL` | **对接真实运行中的 Harness Center 与数据库**（两者需同时设置，跳过本地静态构建与内置临时服务） |
| `AI4J_DA_TENANT_ID` | 目标租户 ID（`sqlite` 默认 `tenant-e2e`；`hub` 默认 `tenant-hub-e2e`） |
| `AI4J_DA_LOGIN_USER` / `AI4J_DA_LOGIN_PASSWORD` / `AI4J_HUB_LOCAL_TOKEN` | 登录凭据环境变量（默认自动生成临时随机值并严格经 `${env:...}` 脱敏） |
| `AI4J_DA_BIN` / `AI4J_BUN_BIN` / `AI4J_HARNESS_HUB_JAVA` | 显式覆盖 `da`、`bun` 或 JDK 21 `java` 可执行文件路径 |

### 3.3 直接调用 `da lint` / `da run` / `da report`

当你需要针对已启动的外部 Center 手动单步排障时，可直接执行底层命令：

```bash
export AI4J_DA_LOGIN_USER="e2e-operator"
export AI4J_DA_LOGIN_PASSWORD="replace-with-test-password"

# 1. 静态语法与变量契约校验
da lint e2e/da/cases \
  --var base=http://127.0.0.1:8080 \
  --var db_url=sqlite:/tmp/center-e2e.db \
  --var tenant_id=tenant-e2e

# 2. 执行用例并记录步骤截图与定位框证据（全部输出到系统临时目录，绝不落入仓库根目录）
da run e2e/da/cases \
  --output json \
  --record /tmp/ai4j-da-evidence \
  --bundle-dir /tmp/ai4j-da-bundles \
  --trace-steps \
  --var base=http://127.0.0.1:8080 \
  --var db_url=sqlite:/tmp/center-e2e.db \
  --var tenant_id=tenant-e2e

# 3. 生成可离线审阅的 HTML 报告（也可直接在 AI4J Studio 右侧 Dock 的「预览」Tab 打开）
da report /tmp/ai4j-da-evidence -o /tmp/ai4j-da-report.html
```

---

## 4. 密钥脱敏与仓库卫生规范

1. **严禁在 YAML 或 `--var` 中硬编码密钥**：密码、Token 等敏感信息必须仅通过子进程环境变量传入，并在 YAML 中写作 `${env:AI4J_DA_LOGIN_USER}`、`${env:AI4J_DA_LOGIN_PASSWORD}`，由 `da` 在 stdout、JSON 输出、失败包与 HTML 报告中统一脱敏。
2. **严禁将 `.da/`、录制证据与 HTML 报告提交入库**：`scripts/run-da-e2e.mjs` 默认将临时数据库、录制 `evidence/` 与 `bundles/` 放入 `os.tmpdir()/ai4j-da-e2e-*`，并在 `finally` 中自动终止子进程和清理临时目录。
3. **严格唯一 Locator**：所有用例优先使用稳定 `data-testid` 与语义定位器，不依赖脆弱的坐标点击（`at:`）或深层样式选择器。

---

## 5. GitHub Actions CI 门禁（`.github/workflows/studio-ci.yml`）

`studio-ci.yml` 中的 **`desktop-da-e2e`** 作业在 `push`、`pull_request`（`dev` / `main`）及 `workflow_dispatch` 上触发：

- **路径触发条件（`detect-changes`）**：当变更命中以下任一路径时自动激活 `da_e2e=true`：
  - `ai4j-desktop/**`
  - `e2e/da/**`
  - `scripts/run-da-e2e.mjs`
  - `.github/workflows/studio-ci.yml`
- **确定性环境与校验流程**：
  1. 运行在 `ubuntu-latest`，作业超时上限 `timeout-minutes: 10`；
  2. 固定并缓存 `DA_VERSION: v0.2.2`（`x86_64-unknown-linux-musl`），下载 Release 压缩包及 `SHA256SUMS` 并强制通过 `sha256sum -c --ignore-missing SHA256SUMS` 校验后安装至 `~/.local/bin/da`；
  3. 打印 `da --version` 与 `da update --check || true`；
  4. 自动检测/安装 Headless Chrome/Chromium 并导出 `DA_CHROME`；
  5. 在 `ai4j-desktop/` 执行 `bun install && bun run build`；
  6. 执行 `node scripts/run-da-e2e.mjs --skip-build --failure-artifact-dir "${{ runner.temp }}/da-e2e-failures"`；
  7. 仅当失败（`if: failure()`）时上传 artifact `desktop-da-e2e-failures`（保留 7 天），包含失败现场包与离线 HTML 报告，便于维护者下载排查。

### 5.2 独立真 Hub + PostgreSQL 17 + Redis 7 四层验收流水线（`.github/workflows/harness-hub-e2e.yml`）

为了在不拖慢 PR `desktop-da-e2e`（`< 1 min`）的前提下持续验证真 Java Hub、真实 PostgreSQL 17 `FORCE RLS` 与多副本 Redis 7 跨副本 SSE 契约一致性，独立工作流 **`.github/workflows/harness-hub-e2e.yml`** 提供两个并行 Job：

- **触发策略**：`workflow_dispatch` 手动触发、每日夜间 `cron: '30 3 * * *'`，以及 `push`/`pull_request` 命中 `ai4j-harness-hub/**`、`ai4j-plugin-redis/**`、`deploy/harness-hub/**`、`e2e/da/**`、`scripts/run-da-e2e.mjs` 或该工作流自身时触发；
- **Job 1 — `hub-pg-da-e2e`（单副本 M1 + M2 四层验收）**：挂接 `postgres:17-alpine` service container，配置 JDK 21（Temurin）以 `-Psb3` 打包 `ai4j-harness-hub-*-exec.jar`，用 Bun 编译 `ai4j-desktop/dist`，安装 SHA-256 校验的 `da` CLI，并执行 `node scripts/run-da-e2e.mjs --mode hub --skip-build --skip-hub-build`（覆盖 `03` + `04`）；失败时上传 `harness-hub-pg-da-e2e-failures`；
- **Job 2 — `hub-ha-redis-sse-e2e`（双副本 HA + Redis 7 跨副本 SSE 四层验收）**：同时挂接 `postgres:17-alpine` 与 `redis:7-alpine` service containers，拉起两个无状态 Hub 副本并执行 `node scripts/run-da-e2e.mjs --mode hub-ha --skip-build --skip-hub-build`（覆盖 `06-hub-m3-ha-redis-sse-e2e.yaml` 51 步全链路：写 `hub-a` → Redis 7 租户隔离 Pub/Sub 扇出 → `hub-b` 无头 Chromium 零刷新实时 DOM 更新 → PG `FORCE RLS` 直查）；失败时上传 `harness-hub-ha-redis-sse-e2e-failures`。

### 5.3 部署资产与多架构发布校验门禁（`.github/workflows/release-harness-hub.yml`）

当 PR 触及 `deploy/harness-hub/**` 或 `.github/workflows/release-harness-hub.yml` 时，自动运行 `validate-deploy-assets` 静态与模板校验门禁（`helm lint --strict`、3 套 Helm Profile 渲染与安全/SSE 注解断言、Prometheus/Grafana 模板校验、`docker compose --profile ha config -q` 与零硬编码凭据扫描）；在 `hub-v*` 标签推送或 `workflow_dispatch`（默认 `dry_run: true`）时进一步构建 JDK 21 `-Psb3` Fat JAR + `SHA256SUMS` 与 `linux/amd64,linux/arm64` 多架构 GHCR 镜像。

---

## 6. 继续阅读

- 部署官方独立控制面与四场景演进：[`ai4j-harness-hub` 独立控制面部署与四场景演进指南](/docs/agent/harness-hub-deployment)
- 查看 Studio 分布式控制面交互与页面 `data-testid` 对应模块：[AI4J Studio 分布式控制面运维手册](/docs/products/coding-agent/studio-distributed-ops)
- 查看生产上线全栈检查清单：[生产检查清单](/docs/production/production-checklist)
- 查看安全红线与零凭证中心约束：[安全总览](/docs/production/security)
