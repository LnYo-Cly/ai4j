---
title: ai4j-harness-hub 独立控制面部署与四场景演进指南
description: 全面介绍官方独立纯中心控制面 ai4j-harness-hub：受信任阶梯四场景演进（单机免装 → 个人多机 H2 → 企业 PostgreSQL 15+ FORCE RLS → 公网受邀协同与公开只读看板）、JDK 21 虚拟线程 Docker Compose 编排、H2 至 PostgreSQL 13 表幂等迁移、同源 Web GUI（--no-ui）与 Actuator/Prometheus 可观测探针。
tags: [concept, harness, hub, postgresql, h2, docker, deployment]
---

# `ai4j-harness-hub` 独立控制面部署与四场景演进指南

`ai4j-harness-hub` 是 `ai4j-harness` 的**官方独立纯中心控制面服务**（类比 JupyterHub：单机使用时完全免装，仅在多机或团队协同时启用中枢）。

它复用 `ai4j-spring-boot-starter` 的全套控制面 REST / SSE / RBAC / Fleet 能力，并在构建与运行边界上**严格禁止本地执行任何 Task、Worker 或 Agent**——Maven `validate` 阶段的 `maven-enforcer-plugin`（`enforce-hub-boundaries`）与架构单测 `HarnessHubBoundaryArchitectureTest` 永久封禁 `ai4j-coding`、`ai4j-cli`、`ai4j-sandbox`、`ai4j-plugin-codeact` 与 `ai4j-plugin-sandbox-docker` 的直接或传递依赖。

:::tip 独立部署 vs 企业内嵌
- **开箱即用独立运行**：直接部署 `ai4j-harness-hub`（可执行 Fat JAR 或官方容器镜像 `ai4j/harness-hub`）。
- **内嵌到现有 Spring Boot 业务系统**：继续引入 `ai4j-spring-boot-starter` 复用宿主 `DataSource` 与认证体系，详见 [Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)。
:::

---

## 1. 受信任阶梯：四场景分层演进

无需一开始就搭建重型集群，你可以从单机一路无痛演进至公网协作：

| 场景 | 适用人群与拓扑 | 是否需要 `ai4j-harness-hub` | 默认存储与认证 | 执行边界与代码同步 |
| :--- | :--- | :--- | :--- | :--- |
| **场景 1：个人单机** | 单台电脑本地多 Agent 并发开发 | **不需要**（零 Spring、纯 Java 8 `ai4j-cli`） | 本地 `.ai4j/harness/` 文件台账 | 本机直接执行 |
| **场景 2：个人多机** | 主力机 A 兼任中心 + 主力执行，协同副机 B/C | **按需本机拉起**（`ai4j-cli hub start` 或 Studio `LocalHubCard`） | 纯 Java 单文件 **H2**（`MODE=PostgreSQL`）零安装落盘 + `auth-local` | 同机双进程（本机 Hub 纯协调 + 本机 `ai4j-cli` Edge 带 `primary,local` 标签执行），多机代码走 Git 同步 |
| **场景 3：企业/团队纯中心** | 公司服务器集中治理多个工作站 / CI Edge | **独立部署**（Docker Compose / Fat JAR，严禁挂本机 Edge） | **PostgreSQL 15/17 `FORCE RLS`**（非超管 `NOBYPASSRLS` 角色）+ Redis 7 + MinIO/S3 + Sa-Token / OIDC / 组织通讯录 | 中心仅做账本、审批与调度，所有任务严格由审批入网的远端 Edge 执行 |
| **场景 4：公网受邀开源协作** | 开源项目维护者协同 + 外部社区透明围观进度 | **独立部署**（复用场景 3 安全模型）+ 可选开启公开只读看板 | 同场景 3；`GET /api/public/harness/board` 默认关闭（HTTP `404`），按需绑定单一公开租户 | **严禁向未审批陌生人开放 Edge 入网**；仅审批制受邀核心维护者接入 Edge，社区访客仅浏览脱敏只读看板 |

---

## 2. 场景 2：本机零安装单文件 H2 快速启动

### 2.1 通过 `ai4j-cli hub` 或 Studio Desktop 一键托管

在主力机上，可以通过 CLI 直接管理本机 Hub 进程，或在 AI4J Studio Desktop 的 **Harness 控制面 → 中心运维** 未登录页通过 `LocalHubCard` 一键启停：

```bash
# 查看本机 Hub 安装与运行状态（支持 --json）
ai4j-cli hub status [--data-dir <dir>] [--jar <path>] [--json]

# 一键后台拉起本机 Hub（默认端口 8080、数据目录 ~/.ai4j/harness-hub）
ai4j-cli hub start [--port 8080] [--data-dir <dir>] [--jar <path>] [--no-ui] [--json]

# 优雅停止本机 Hub
ai4j-cli hub stop [--data-dir <dir>] [--json]
```

`HarnessHubProcessManager` 按以下顺序自动发现可执行 JAR：命令行 `--jar` → 环境变量 `AI4J_HARNESS_HUB_JAR` → 系统属性 `ai4j.harness.hub.jar` → `ai4j-cli.jar` 同级目录 `ai4j-harness-hub.jar` → `~/.ai4j/hub/ai4j-harness-hub.jar` → 当前工作目录。可通过 `AI4J_HARNESS_HUB_JAVA` 指定运行 Hub 的 JDK 路径（推荐 JDK 21）。

启动成功后，CLI 与 `LocalHubCard` 会给出本机与局域网接入命令示例：

```bash
# 主力机 A 本机 Edge（与本机 Hub 双进程协同）
ai4j-cli serve --fleet-center http://127.0.0.1:8080 --fleet-node-id <local-node-id> --fleet-tags primary,local

# 副机 B / C 在控制台签发邀请码并审批后接入
ai4j-cli serve --fleet-center http://<lan-ip>:8080 --fleet-token <NODE_TOKEN> --fleet-node-id laptop-b --fleet-tags worker
```

### 2.2 直接运行可执行 Fat JAR

未配置 `AI4J_HARNESS_DB_URL` / `spring.datasource.url` 时，`HarnessHubDataSourceConfiguration` 自动初始化单文件 H2 数据库（`jdbc:h2:file:<data-dir>/harness-hub;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=FALSE`）：

```bash
# 1. 默认单文件 H2 + 同源内置 Web GUI
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar \
  --server.port=8080 \
  --ai4j.harness.hub.data-dir="$HOME/.ai4j/harness-hub"

# 2. 纯 API 无头模式（关闭静态 Web GUI 托管）
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar --port 8080 --no-ui

# 3. 显式托管外部编译的 ai4j-desktop/dist 静态目录
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar \
  --port 8080 \
  --ui-dir /path/to/ai4j-desktop/dist
```

`HarnessHubCliArgs` 支持的短参数别名：

| 短参数 | 等价 Spring Boot 属性 | 说明 |
| :--- | :--- | :--- |
| `--port <port>` / `--port=<port>` | `--server.port=<port>` | HTTP 监听端口（默认 `8080`） |
| `--data-dir <dir>` / `--data-dir=<dir>` | `--ai4j.harness.hub.data-dir=<dir>` | H2 单文件与本地 Blob 根目录（默认 `~/.ai4j/harness-hub`） |
| `--ui-dir <dir>` / `--ui-dir=<dir>` | `--ai4j.harness.hub.ui.static-dir=<dir>` | 外部 `ai4j-desktop/dist` 静态资源目录（优先于 JAR 内 `classpath:/static/`） |
| `--no-ui` | `--ai4j.harness.hub.ui.enabled=false` | 禁用同源 Web GUI 与 SPA 回退，仅暴露控制面 API 与 Actuator |

---

## 3. 场景 3：企业 PostgreSQL 15+ `FORCE RLS` 与 Docker Compose（JDK 21 虚拟线程）

### 3.1 JDK 8 源码基线与 JDK 21 虚拟线程发行策略

`ai4j-harness-hub` 源码保持仓库统一的 **Java 8 兼容基线**（经 `animal-sniffer` 校验且兼容 Spring Boot 2.7 / 3.4 / 4.2），同时官方生产发行镜像 `deploy/harness-hub/Dockerfile` 采用三阶段构建：

1. **`ui-builder`（`oven/bun:1-alpine`）**：编译同源 `ai4j-desktop/dist` 静态产物；
2. **`java-builder`（`maven:3.9.9-eclipse-temurin-21`）**：以 `-Psb3`（Spring Boot `3.4.5`）打包可执行 Fat JAR `ai4j-harness-hub-*-exec.jar`；
3. **`runtime`（`eclipse-temurin:21-jre-alpine`）**：以非 root 用户 `ai4j`（uid `10001`）运行，默认开启 `SPRING_THREADS_VIRTUAL_ENABLED=true` 虚拟线程，并内置 `HEALTHCHECK` 探测 `GET /actuator/health/readiness`。

### 3.2 Docker Compose 一键编排

`deploy/harness-hub/docker-compose.yml` 编排了 **PostgreSQL 17**、**Redis 7**、**MinIO（S3 兼容对象存储）** 与 **`ai4j-harness-hub`** 四组件。所有口令强制通过环境变量注入，绝不硬编码在 Compose 文件中：

```bash
export POSTGRES_PASSWORD="replace-with-strong-pg-password"
export REDIS_PASSWORD="replace-with-strong-redis-password"
export MINIO_ROOT_PASSWORD="replace-with-strong-minio-password"

docker compose -f deploy/harness-hub/docker-compose.yml up -d --build
```

:::warning 生产 PostgreSQL 非超级用户 `FORCE RLS` 强约束
PostgreSQL 超级用户或拥有 `BYPASSRLS` 的角色会绕过行级安全策略。生产环境务必按 [PostgreSQL 非超级用户角色配置](/docs/agent/harness-center-postgresql-deployment#3-postgresql-非超级用户角色配置强制要求) 为 `ai4j-harness-hub` 分配 `NOSUPERUSER NOBYPASSRLS` 专用应用角色并拥有目标 Schema，使 13 张表的 `ENABLE + FORCE ROW LEVEL SECURITY` 在每个事务内严格生效。
:::

---

## 4. H2 → PostgreSQL 15+ 平滑幂等迁移（全 13 张表）

当你从场景 2（单机/主力机 H2 单文件）升级至场景 3/4（PostgreSQL `FORCE RLS`）时，无需手工导表，直接执行内置 `migrate` 子命令（底层由 `H2ToPostgresMigrator` 驱动）：

```bash
export AI4J_HARNESS_PG_USER=ai4j_harness_app
export AI4J_HARNESS_PG_PASSWORD="replace-with-app-role-password"

# 1. 先执行 --dry-run 校验源库表与行数（演练结束后自动回滚，不写入目标库）
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar migrate \
  --from-h2 "$HOME/.ai4j/harness-hub/harness-hub" \
  --to-pg "jdbc:postgresql://pg.internal:5432/ai4j_harness?currentSchema=ai4j_harness" \
  --dry-run

# 2. 正式迁移（按 tenant_id 分事务执行 set_config('app.tenant_id', ?, true) + ON CONFLICT DO UPDATE 幂等写入）
java -jar ai4j-harness-hub-2.8.2-SNAPSHOT-exec.jar migrate \
  --from-h2 "$HOME/.ai4j/harness-hub/harness-hub" \
  --to-pg "jdbc:postgresql://pg.internal:5432/ai4j_harness?currentSchema=ai4j_harness"
```

核心迁移保障：

- **全量覆盖 13 张 Harness JDBC 表**：`ai4j_harness_heads`、`ai4j_harness_events`、`ai4j_harness_entities`、`ai4j_harness_leases`、`ai4j_harness_relations`、`ai4j_harness_blobs`、`ai4j_harness_nodes`、`ai4j_harness_watermarks`、`ai4j_harness_archive_index`、`ai4j_harness_tenant_roles`、`ai4j_harness_peer_inbox`、`ai4j_harness_directory_depts`、`ai4j_harness_directory_members`。
- **兼容非超管 `FORCE RLS` 目标库**：每个 `tenant_id` 在独立原子事务内首句执行 `SELECT set_config('app.tenant_id', ?, true)`，因此使用 `NOSUPERUSER NOBYPASSRLS` 应用角色也能直接完成迁移与逐表行数校验。
- **幂等可重入**：所有表均使用 `ON CONFLICT (...) DO UPDATE`，重复执行不会产生重复行，迁移完成后向标准输出打印结构化 JSON `H2ToPostgresMigrationReport`（全部表校验通过返回退出码 `0`，校验失败返回 `2`，运行异常返回 `1`）。
- **全部迁移选项**：`--from-h2`（支持 `.mv.db` 路径、基名或完整 `jdbc:h2:` URL）、`--to-pg`（默认回退 `AI4J_HARNESS_DB_URL`）、`--h2-user`（默认 `sa`）、`--h2-password`、`--pg-user`（依次回退 `AI4J_HARNESS_PG_USER` → `AI4J_HARNESS_DB_USERNAME` → `postgres`）、`--pg-password`（依次回退 `AI4J_HARNESS_PG_PASSWORD` → `AI4J_HARNESS_DB_PASSWORD`）、`--dry-run`、`--no-auto-init`（跳过目标库自动建表与 RLS 初始化）。也支持通过属性模式 `--ai4j.harness.hub.migrate.enabled=true` 触发。

---

## 5. 场景 4：可选公开只读看板（`GET /api/public/harness/board`）

公开只读看板**默认严格关闭**（`ai4j.harness.hub.public-board.enabled=false`），未启用时 `GET /api/public/harness/board` 返回 HTTP `404`（`errorCode: "PUBLIC_BOARD_DISABLED"`，`Cache-Control: no-store`）。

如需向开源社区展示单一公开租户的工作进度，可显式开启：

```bash
AI4J_HARNESS_PUBLIC_BOARD_ENABLED=true
AI4J_HARNESS_PUBLIC_BOARD_TENANT_ID=public-oss
AI4J_HARNESS_PUBLIC_BOARD_TITLE="AI4J Public Roadmap"
AI4J_HARNESS_PUBLIC_BOARD_MAX_ITEMS=100
```

安全与 UI 行为约定：

1. **单租户固定绑定**：`HarnessPublicBoardService` 仅在服务端固定打开配置好的 `public-board.tenant-id` 租户上下文，绝不接受调用方通过查询参数或 Header 切换租户，也不提供任何写接口。
2. **字段白名单脱敏**：仅返回 `{ enabled, title, tenantId, generatedAtEpochMs, summary, works, tasks }`，其中 `works` 仅含 `id / title / status / updatedAtEpochMs`，`tasks` 仅含 `id / workId / title / status / priority / updatedAtEpochMs`，`max-items` 强制限制在 `1..1000`。绝不返回 `metadata`、PII、凭据、`PeerInbox`、`Escalation` 或 `Fleet` 节点信息。
3. **同源 Web GUI 自动渲染**：浏览器访问同源托管的 `ai4j-harness-hub` 时，`AppEntryGate` 自动探测 `/api/auth/methods` 与 `/api/public/harness/board`，进入 `WebHostedHubShell` 并优先展示只读 `PublicHarnessBoardView`（支持按 Work 与状态筛选）；核心维护者点击右上角 **登录控制台**（`public-board-sign-in-btn`）即可切至 `CenterAuthShell` 完成登录并进入完整治理控制面。

---

## 6. 完整配置参考与可观测探针

### 6.1 `ai4j.harness.hub.*` 配置与环境变量对照

| 配置键（`application.yml`） | 环境变量 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `server.port` | `AI4J_HARNESS_HUB_PORT` | `8080` | Hub HTTP 服务端口 |
| `spring.threads.virtual.enabled` | `SPRING_THREADS_VIRTUAL_ENABLED` | `true` | Boot 3.2+/4.x + JDK 21+ 虚拟线程开关（Boot 2.x 安全忽略） |
| `ai4j.harness.mode` | `AI4J_HARNESS_MODE` | `center` | 控制面模式（固定 `center`） |
| `ai4j.harness.multi-tenant` | `AI4J_HARNESS_MULTI_TENANT` | `false` | 场景 2 默认 `false`；场景 3/4 企业多租户置为 `true` |
| `ai4j.harness.default-tenant-id` | `AI4J_HARNESS_DEFAULT_TENANT_ID` | `default` | 单租户模式默认租户 ID |
| `ai4j.harness.auto-initialize-schema` | `AI4J_HARNESS_AUTO_INITIALIZE_SCHEMA` | `true` | 自动建表并校验 `FORCE RLS`；DBA 预建表时设为 `false` |
| `ai4j.harness.hub.data-dir` | `AI4J_HARNESS_HUB_DATA_DIR` | `${user.home}/.ai4j/harness-hub` | 默认 H2 单文件与本地 Blob 存储目录 |
| `ai4j.harness.hub.db.url` | `AI4J_HARNESS_DB_URL` | 空（启用 H2） | 填入 `jdbc:postgresql://...` 即自动切换 PostgreSQL 模式 |
| `ai4j.harness.hub.db.username` / `password` | `AI4J_HARNESS_DB_USERNAME` / `AI4J_HARNESS_DB_PASSWORD` | 空 | 数据库凭据（优先读取 `spring.datasource.*`） |
| `ai4j.harness.hub.db.max-pool-size` / `min-idle` / `connection-timeout-ms` | `AI4J_HARNESS_DB_MAX_POOL_SIZE` / `MIN_IDLE` / `CONNECTION_TIMEOUT_MS` | `16` / `2` / `10000` | HikariCP 连接池参数 |
| `ai4j.harness.hub.auth.local-enabled` | `AI4J_HARNESS_HUB_LOCAL_AUTH_ENABLED` | `true` | 单租户零配置 `auth-local` 开关（`multi-tenant=true` 时不注册） |
| `ai4j.harness.hub.auth.static-token` | `AI4J_HARNESS_HUB_LOCAL_TOKEN` | 空 | 可选静态登录令牌；配置后 `auth-local` 登录要求输入 `token` |
| `ai4j.harness.hub.auth.owner-principal-id` / `owner-display-name` | `AI4J_HARNESS_HUB_OWNER_ID` / `AI4J_HARNESS_HUB_OWNER_NAME` | `local-owner` / `Local Owner` | 单 Owner 本地主体的 ID 与展示名 |
| `ai4j.harness.hub.ui.enabled` | `AI4J_HARNESS_HUB_UI_ENABLED` | `true` | 是否托管同源 Web GUI（`--no-ui` 置为 `false`） |
| `ai4j.harness.hub.ui.static-dir` | `AI4J_HARNESS_HUB_UI_DIR` | 空 | 外部 `ai4j-desktop/dist` 路径（回退 `classpath:/static/`） |
| `ai4j.harness.hub.public-board.enabled` | `AI4J_HARNESS_PUBLIC_BOARD_ENABLED` | `false` | 场景 4 公开只读看板开关（默认关闭） |
| `ai4j.harness.hub.public-board.tenant-id` | `AI4J_HARNESS_PUBLIC_BOARD_TENANT_ID` | `default` | 公开看板唯一绑定的租户 ID |
| `ai4j.harness.hub.public-board.title` / `max-items` | `AI4J_HARNESS_PUBLIC_BOARD_TITLE` / `AI4J_HARNESS_PUBLIC_BOARD_MAX_ITEMS` | `AI4J Harness Public Board` / `100` | 看板标题与每类列表上限（`1..1000`） |

### 6.2 Actuator 健康探针与 Prometheus 指标

`ai4j-harness-hub` 默认仅暴露 `health` 与 `prometheus` 两个端点，且强制 `management.endpoint.health.show-details=never` 防止泄漏内部连接串或主机路径：

- **存活探针**：`GET /actuator/health/liveness`
- **就绪探针**：`GET /actuator/health/readiness`（用于 Docker `HEALTHCHECK`、Kubernetes ReadinessProbe 与 `ai4j-cli hub start` 就绪轮询）
- **Prometheus 抓取**：`GET /actuator/prometheus`，暴露安全无敏感标签的运行状态指标 `ai4j_harness_hub_status`（标签含 `storage_mode`、`dialect`、`ui_enabled`、`public_board_enabled`）

---

## 7. 继续阅读

1. [Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)（13 张 `FORCE RLS` 表、Zero-Credential 红线、S3 BlobStore 与 Redis 唤醒详解）
2. [AI4J Studio 分布式控制面运维手册（Desktop GUI & OpenTUI）](/docs/products/coding-agent/studio-distributed-ops)（`LocalHubCard`、`WebHostedHubShell`、`PublicHarnessBoardView` 与 OpenTUI 双栏运维）
3. [`do-anything` (`da`) 跨层验收套件与 CI 门禁手册](/docs/production/da-cross-layer-e2e-acceptance)（包含 `--mode hub` 真 `ai4j-harness-hub` + PostgreSQL 四层验收与 `.github/workflows/harness-hub-e2e.yml`）
4. [认证插件矩阵与设备邀请码审批入网](/docs/extending/plugins/auth-plugins-and-node-enrollment)
