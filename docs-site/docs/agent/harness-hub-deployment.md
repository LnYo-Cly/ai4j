---
title: ai4j-harness-hub 独立控制面部署、M2 调度协同与四场景演进指南
description: 全面介绍官方独立纯中心控制面 ai4j-harness-hub：受信任阶梯四场景演进、GHCR 多架构容器镜像（linux/amd64、linux/arm64）与 JDK 21 -Psb3 Fat JAR 发行流水线、Docker Compose --profile ha 多副本无状态部署与租户隔离 Redis SSE 扇出、生产级 Kubernetes Helm v3 Chart、Prometheus 告警与 Grafana 看板模板、H2 至 PostgreSQL 13 表幂等迁移、agent.json / squad.json 身份包、能力标签派发、独立审阅、原子恢复与 Studio / OpenTUI 双端控制面。
tags: [concept, harness, hub, postgresql, h2, redis, docker, kubernetes, helm, dispatch, deployment]
---

# `ai4j-harness-hub` 独立控制面部署、M2 调度协同与四场景演进指南

`ai4j-harness-hub` 是 `ai4j-harness` 的**官方独立纯中心控制面服务**（类比 JupyterHub：单机使用时完全免装，仅在多机或团队协同时启用中枢）。

它复用 `ai4j-spring-boot-starter` 的全套控制面 REST / SSE / RBAC / Fleet / 身份包 / 调度审阅能力，并在构建与运行边界上**严格禁止本地执行任何 Task、Worker 或 Agent**——Maven `validate` 阶段的 `maven-enforcer-plugin`（`enforce-hub-boundaries`）与架构单测 `HarnessHubBoundaryArchitectureTest` 永久封禁 `ai4j-coding`、`ai4j-cli`、`ai4j-sandbox`、`ai4j-plugin-codeact` 与 `ai4j-plugin-sandbox-docker` 的直接或传递依赖。

:::tip 独立部署 vs 企业内嵌
- **开箱即用独立运行**：直接部署 `ai4j-harness-hub`（GitHub Releases 可执行 Fat JAR、官方多架构容器镜像 `ghcr.io/lnyo-cly/ai4j-harness-hub`，或官方 Kubernetes Helm v3 Chart）。
- **内嵌到现有 Spring Boot 业务系统**：继续引入 `ai4j-spring-boot-starter` 复用宿主 `DataSource` 与认证体系，详见 [Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)。
:::

---

## 1. 受信任阶梯：四场景分层演进

无需一开始就搭建重型集群，你可以从单机一路无痛演进至公网协作：

| 场景 | 适用人群与拓扑 | 是否需要 `ai4j-harness-hub` | 默认存储与认证 | 执行边界与代码同步 |
| :--- | :--- | :--- | :--- | :--- |
| **场景 1：个人单机** | 单台电脑本地多 Agent 并发开发 | **不需要**（零 Spring、纯 Java 8 `ai4j-cli`） | 本地 `.ai4j/harness/` 文件台账 | 本机直接执行 |
| **场景 2：个人多机** | 主力机 A 兼任中心 + 主力执行，协同副机 B/C | **按需本机拉起**（`ai4j-cli hub start` 或 Studio `LocalHubCard`） | 纯 Java 单文件 **H2**（`MODE=PostgreSQL`）零安装落盘 + `auth-local` | 同机双进程（本机 Hub 纯协调 + 本机 `ai4j-cli` Edge 带 `primary,local` 标签执行），多机代码走 Git 同步 |
| **场景 3：企业/团队纯中心** | 公司服务器集中治理多个工作站 / CI Edge | **独立部署**（单副本或 `--profile ha` 多副本无状态集群，严禁挂本机 Edge） | **PostgreSQL 15/17 `FORCE RLS`**（非超管 `NOBYPASSRLS` 角色）+ Redis 7（SSE 扇出与租约唤醒）+ MinIO/S3 + Sa-Token / OIDC / 组织通讯录 | 中心仅做账本、审批、身份包与调度，所有任务严格由审批入网的远端 Edge 执行 |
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

# 副机 B / C 在控制台签发邀请码并审批后接入（可附带 java,review 等能力标签）
ai4j-cli serve --fleet-center http://<lan-ip>:8080 --fleet-token <NODE_TOKEN> --fleet-node-id laptop-b --fleet-tags java,review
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

## 3. 场景 3：企业 PostgreSQL 15+ `FORCE RLS` 与多副本无状态 HA 部署

### 3.1 JDK 8 源码基线、GHCR 多架构镜像与 Fat JAR 发行流水线

`ai4j-harness-hub` 源码保持仓库统一的 **Java 8 兼容基线**（经 `animal-sniffer` 校验且兼容 Spring Boot 2.7 / 3.4 / 4.2），同时官方生产发行镜像 `deploy/harness-hub/Dockerfile` 采用跨架构友好（`FROM --platform=$BUILDPLATFORM`）的三阶段构建：

1. **`ui-builder`（`FROM --platform=$BUILDPLATFORM oven/bun:1-alpine`）**：在宿主机原生架构上编译同源 `ai4j-desktop/dist` 静态产物，避免跨架构 QEMU 仿真损耗；
2. **`java-builder`（`FROM --platform=$BUILDPLATFORM maven:3.9.9-eclipse-temurin-21`）**：以 `-Psb3`（Spring Boot `3.4.5`）打包可执行 Fat JAR `ai4j-harness-hub-*-exec.jar`；
3. **`runtime`（`FROM eclipse-temurin:21-jre-alpine`）**：生成原生 `linux/amd64` 与 `linux/arm64` 运行镜像，以非 root 用户 `ai4j`（uid `10001`）运行，默认开启 `SPRING_THREADS_VIRTUAL_ENABLED=true` 虚拟线程，并内置 `HEALTHCHECK` 探测 `GET /actuator/health/readiness`。

官方发行工作流 **`.github/workflows/release-harness-hub.yml`** 支持 `hub-v*` 标签自动发布与 `workflow_dispatch`（默认 `dry_run: true` 安全预演）：

- **PR / 发布前置校验（`validate-deploy-assets`）**：执行 `helm lint --strict`、渲染并断言 3 套 Helm 生产/开发 Profile、校验 Prometheus/Grafana 模板、`docker compose --profile ha config -q` 以及 `deploy/harness-hub/**` 零硬编码凭据扫描；
- **多架构 OCI 镜像推送（`build-and-push-oci`）**：通过 Buildx 构建并推送 `ghcr.io/lnyo-cly/ai4j-harness-hub:<version>`（及稳定版 `:latest`）；
- **Fat JAR + `SHA256SUMS` 发布（`build-hub-fat-jar` → `publish-github-release`）**：运行 `-Psb3` 单测并随 `SHA256SUMS` 附着到对应 GitHub Release。

```bash
# 拉取官方多架构镜像（自动匹配 linux/amd64 或 linux/arm64）
docker pull ghcr.io/lnyo-cly/ai4j-harness-hub:latest
```

### 3.2 单副本与多副本 HA Docker Compose（`--profile ha`）

`deploy/harness-hub/docker-compose.yml` 编排了 **PostgreSQL 17**、**Redis 7**、**MinIO（S3 兼容对象存储）** 与 **`ai4j-harness-hub`**（默认拉取 `ghcr.io/lnyo-cly/ai4j-harness-hub:latest`，也可通过 `AI4J_HARNESS_HUB_IMAGE` 覆盖或追加 `--build` 本地构建）。所有口令强制通过环境变量注入，绝不硬编码在 Compose 文件中：

```bash
export POSTGRES_PASSWORD="replace-with-strong-pg-password"
export REDIS_PASSWORD="replace-with-strong-redis-password"
export MINIO_ROOT_PASSWORD="replace-with-strong-minio-password"

# 单副本启动（端口 8080）
docker compose -f deploy/harness-hub/docker-compose.yml up -d

# 多副本无状态 HA 启动（启用 --profile ha，同时运行 ai4j-harness-hub:8080 与 harness-hub-2:8081）
docker compose -f deploy/harness-hub/docker-compose.yml --profile ha up -d
```

:::warning 生产 PostgreSQL 非超级用户 `FORCE RLS` 强约束
PostgreSQL 超级用户或拥有 `BYPASSRLS` 的角色会绕过行级安全策略。生产环境务必按 [PostgreSQL 非超级用户角色配置](/docs/agent/harness-center-postgresql-deployment#3-postgresql-非超级用户角色配置强制要求) 为 `ai4j-harness-hub` 分配 `NOSUPERUSER NOBYPASSRLS` 专用应用角色并拥有目标 Schema，使 13 张表的 `ENABLE + FORCE ROW LEVEL SECURITY` 在每个事务内严格生效。
:::

### 3.3 多副本租户隔离 Redis SSE 扇出与自动故障降级

在 L7 负载均衡后部署多个无状态 `ai4j-harness-hub` 副本时，无需开启 Sticky SSE 会话：任意副本写入账本或 PeerInbox 后，通过 `HarnessSseFanoutBridge` SPI（默认实现为 `ai4j-plugin-redis` 的 `RedisHarnessSseFanout`）实时广播至全部对端副本：

- **租户隔离 Pub/Sub 频道**：事件以零凭据信封 `{ replicaId, tenantId, publishedAtEpochMs, events }` 发布到 `<ai4j.harness.redis.sse-key-prefix>tenant:<tenantId>:sse`（默认 `ai4j:harness:sse:tenant:<tenantId>:sse`），对端副本订阅 `tenant:*:sse`。接收端严格校对**频道租户与信封 `tenantId` 完全一致**，任何错配或非法载荷均 fail-closed 丢弃并计入 `rejectedCrossTenantCount`。
- **回环抑制与订阅者去重**：每个副本自动丢弃匹配自身 `replicaId` 的回环帧；`HarnessCenterSseHub` 对持久账本事件按订阅者单调递增 `seq` 过滤，对合成事件（如 `peer.message_received`、`fleet.node_approved`）维护 `512` 条 `eventId` 去重窗口，杜绝跨副本重复推帧或广播风暴。
- **故障无感降级与自动恢复**：
  - 未启用 Redis（`ai4j.harness.redis.enabled=false` 或 `sse-fanout-enabled=false`）时运行于 **`LOCAL_ONLY`** 模式；
  - 启用 Redis 且正常连通时运行于 **`REDIS_PUBSUB`** 模式；
  - Redis 临时不可用时，发布操作绝不向 HTTP 写请求抛异常，状态自动切为 **`REDIS_DEGRADED`**，本机直连的 SSE 订阅继续不受影响；待 Redis 恢复后自动重挂 Pub/Sub 订阅并切回 **`REDIS_PUBSUB`**。

相关配置项（`ai4j.harness.redis.*`）：

| 配置键（`application.yml`） | 环境变量 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `ai4j.harness.redis.enabled` | `AI4J_HARNESS_REDIS_ENABLED` | `false` | 启用 Redis 租户唤醒与多副本 SSE 扇出 |
| `ai4j.harness.redis.host` / `port` | `AI4J_HARNESS_REDIS_HOST` / `PORT` | `127.0.0.1` / `6379` | Redis 连接地址与端口 |
| `ai4j.harness.redis.password` / `database` / `ssl` | `AI4J_HARNESS_REDIS_PASSWORD` / `DATABASE` / `SSL` | 空 / `0` / `false` | Redis 鉴权、库索引与 TLS 开关 |
| `ai4j.harness.redis.sse-fanout-enabled` | `AI4J_HARNESS_REDIS_SSE_FANOUT_ENABLED` | `true` | 开启跨副本租户隔离 Redis Pub/Sub SSE 扇出 |
| `ai4j.harness.redis.sse-key-prefix` | `AI4J_HARNESS_REDIS_SSE_KEY_PREFIX` | `ai4j:harness:sse:` | SSE 扇出频道前缀（最终频道 `<prefix>tenant:<tenantId>:sse`） |

### 3.4 生产 Kubernetes Helm v3 Chart 部署（`deploy/harness-hub/charts/ai4j-harness-hub/`）

仓库提供开箱即用、通过 `helm lint --strict` 校验的官方 Helm v3 Chart，默认面向无状态多副本 HA 生产基线：

- **默认安全与无状态基线**：`replicaCount: 2`、`SPRING_THREADS_VIRTUAL_ENABLED: "true"`、非 root 安全上下文（`runAsNonRoot: true`、`runAsUser: 10001`、`runAsGroup: 10001`、`fsGroup: 10001`、`seccompProfile: RuntimeDefault`）、只读根文件系统（`readOnlyRootFilesystem: true`、`allowPrivilegeEscalation: false`、`capabilities.drop: ["ALL"]`）与 `/tmp`、`/var/lib/ai4j/harness-hub` 可写 `emptyDir`（单副本 H2 场景可选启用 `persistence.enabled=true` 挂载 PVC；`hub.blob.localDir` 默认留空，使本地 Blob 目录自动跟随 `hub.dataDir`）。
- **零硬编码凭据**：数据库、Redis、S3 与本地静态令牌均通过预创建的 Kubernetes Secret 经 `secrets.existingSecret` 注入（键名可配置：`db-password`、`redis-password`、`blob-access-key`、`blob-secret-key`、`local-auth-token`；自定义认证插件环境变量可通过 `extraEnv` / `extraEnvFrom` 挂载）。
- **SSE 友好 Ingress 与弹性治理**：Ingress 默认开启 `nginx.ingress.kubernetes.io/proxy-buffering: "off"`、`proxy-read-timeout: "3600"`、`proxy-send-timeout: "3600"` 与 `proxy-http-version: "1.1"`；按需开启 `HorizontalPodAutoscaler`（`autoscaling/v2`）、`PodDisruptionBudget`（`policy/v1`）与 Prometheus Operator `ServiceMonitor`（`monitoring.coreos.com/v1`，内置 `spec.namespaceSelector.matchNames` 跨命名空间抓取 `/actuator/prometheus`）。

```bash
# 1. 先创建外部 Kubernetes Secret（严禁把明文密码写入 values.yaml）
kubectl create namespace ai4j-hub
kubectl -n ai4j-hub create secret generic ai4j-harness-hub-secrets \
  --from-literal=db-password="${POSTGRES_PASSWORD}" \
  --from-literal=redis-password="${REDIS_PASSWORD}" \
  --from-literal=blob-access-key="${S3_ACCESS_KEY}" \
  --from-literal=blob-secret-key="${S3_SECRET_KEY}"

# 2. 部署生产多副本 HA Profile（PG FORCE RLS + Redis 7 SSE + S3 + Ingress + HPA/PDB/ServiceMonitor）
helm upgrade --install ai4j-harness-hub deploy/harness-hub/charts/ai4j-harness-hub \
  --namespace ai4j-hub \
  --set image.tag="2.8.2" \
  --set secrets.existingSecret="ai4j-harness-hub-secrets" \
  --set hub.storage.dbUrl="jdbc:postgresql://pg.internal:5432/ai4j_harness" \
  --set hub.storage.dbUsername="ai4j_hub" \
  --set hub.redis.host="redis.internal" \
  --set hub.blob.type="s3" \
  --set hub.blob.endpoint="https://s3.internal:9000" \
  --set ingress.enabled=true \
  --set ingress.className="nginx" \
  --set ingress.hosts[0].host="hub.example.com" \
  --set ingress.hosts[0].paths[0].path="/" \
  --set ingress.hosts[0].paths[0].pathType="Prefix" \
  --set autoscaling.enabled=true \
  --set podDisruptionBudget.enabled=true \
  --set serviceMonitor.enabled=true

# 3. 单副本 H2 开发/演练 Profile（免外置 PG 与 Redis）
helm upgrade --install ai4j-harness-hub-dev deploy/harness-hub/charts/ai4j-harness-hub \
  --namespace ai4j-hub-dev --create-namespace \
  --set replicaCount=1 \
  --set hub.storage.mode="h2" \
  --set hub.redis.enabled=false \
  --set hub.multiTenant=false \
  --set hub.auth.localEnabled=true \
  --set persistence.enabled=true
```

---

## 4. M2 声明式身份包（`agent.json` / `squad.json`）

`ai4j-harness-hub` 支持将 Agent 角色定义与 Squad 编队定义以声明式 JSON 包形式校验、版本化安装并持久化在既有 `ai4j_harness_entities` 表（`entity_type = 'AGENT_BLUEPRINT'` 与 `entity_type = 'SQUAD_PACKAGE'`）中——**零新增 DDL 表**，天然继承 PostgreSQL `FORCE RLS` 与全部 13 表 H2 → PostgreSQL 迁移能力。

### 4.1 `agent.json`（`agent-package/v1`）与 `squad.json`（`squad-package/v1`）规范

```json
// agent.json (schema: agent-package/v1)
{
  "schema": "agent-package/v1",
  "name": "reviewer-pro",
  "displayName": "Independent Reviewer",
  "role": "reviewer",
  "model": "gpt-4.1",
  "systemPrompt": "Review submissions strictly against tests and invariants.",
  "description": "Independent code review agent",
  "scopeKey": "repo/ai4j-sdk",
  "reviewEligible": true,
  "requiredTags": ["java", "review"],
  "capabilities": ["code-review", "verification"],
  "allowedTools": ["read", "grep", "glob"],
  "metadata": {}
}
```

```json
// squad.json (schema: squad-package/v1)
{
  "schema": "squad-package/v1",
  "name": "core-delivery-squad",
  "displayName": "Core Delivery Squad",
  "description": "Leader + Java coder + independent reviewer squad",
  "scopeKey": "repo/ai4j-sdk",
  "leaderAgentId": "lead-architect",
  "memberAgentIds": ["coder-java", "reviewer-pro"],
  "requiredTags": ["java"],
  "defaultLeaderTurnBudget": 4,
  "reviewPolicy": "independent-required",
  "metadata": {}
}
```

核心校验与版本规则（`IdentityPackageService` & `PackageSecretScanner`）：

1. **零凭据扫描红线**：`PackageSecretScanner` 与 `ZeroCredentialGuard` 递归扫描全部字段名与文本内容，一旦发现明文模型 Key（`sk-*`）、Git PAT（`ghp_*` / `github_pat_*` / `glpat-*`）、PEM 私钥、带口令 URL 或敏感键名（如 `apiKey`、`gitToken`、`sshPrivateKey`），校验返回 `zeroCredentialViolation: true`，安装直接以 HTTP `400`（`ZERO_CREDENTIAL_VIOLATION`）拒绝。
2. **命名与引用完整性**：包名必须匹配 `^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$`；`squad.json` 要求 `defaultLeaderTurnBudget` 位于 `1..100`，且 `leaderAgentId` 与所有 `memberAgentIds` 必须指向当前租户中已安装的活跃 Agent 身份包。
3. **版本化与摘要**：每次安装生成递增版本 `<name>@v<N>` 与 SHA-256 `packageDigest`，在同一写事务内将旧版本标记为非活跃并追加 `package.installed` 事件。

### 4.2 身份包 REST API 与 `ai4j-cli` 命令

| 操作 | REST 端点（基路径 `/api/harness`） | `ai4j-cli` 命令（`harness` / `hub` 等价别名） |
| :--- | :--- | :--- |
| 校验 Agent 包 | `POST /packages/agents/validate` | `ai4j-cli harness agent validate --source <file-or-dir> [--local] [--json]` |
| 安装 Agent 包 | `POST /packages/agents/install`（需 `Idempotency-Key`） | `ai4j-cli harness agent install --source <file-or-dir> [--center <url>] [--tenant <id>] [--token <tok>] [--json]` |
| 列出活跃 Agent 包 | `GET /packages/agents[?scope=...]` | `ai4j-cli harness agent list [--scope <scope>] [--json]` |
| 查看 Agent 包版本 | `GET /packages/agents/{name}` | `ai4j-cli harness agent inspect <name> [--json]` |
| 校验 Squad 包 | `POST /packages/squads/validate` | `ai4j-cli harness squad validate --source <file-or-dir> [--local] [--json]` |
| 安装 Squad 包 | `POST /packages/squads/install`（需 `Idempotency-Key`） | `ai4j-cli harness squad install --source <file-or-dir> [--json]` |
| 列出活跃 Squad 包 | `GET /packages/squads[?scope=...]` | `ai4j-cli harness squad list [--scope <scope>] [--json]` |
| 查看 Squad 包版本 | `GET /packages/squads/{name}` | `ai4j-cli harness squad inspect <name> [--json]` |

---

## 5. M2 能力标签派发、自动独立审阅与断线原子接管恢复

### 5.1 Hub → Edge 按能力标签主动派发

- **候选节点预览**：`GET /api/harness/dispatch/candidates`（参数 `scope`、`agentId`、`squadId`、`targetNodeId`、`requiredTags`、`excludedNodeIds`、`staleNodeThresholdMs`）合并 Squad、Agent 与请求中的 `requiredTags`，评估租户内所有节点是否 `ACTIVE`、心跳未超时、标签齐备且仍有并发槽位，按剩余容量与最近心跳降序返回 `eligibleCount` 与逐节点 `mismatchReasons`。
- **发起派发**：`POST /api/harness/dispatch`（需 `Idempotency-Key`）解析可选 `agentId`/`squadId`，合并 `requiredTags` 与默认 `targetModel`，当 `requireEligibleNode=true` 且无就绪节点时返回 HTTP `409 NO_ELIGIBLE_NODE`；否则创建 `READY` 执行单并入队租约，写入 `execution.dispatched` 事件并触发租户唤醒。

```bash
# 仅预览匹配候选节点
ai4j-cli harness dispatch --agent coder-java --tags java,backend --candidates-only --json

# 向具备 java,backend 标签的 Edge 节点派发任务执行
ai4j-cli harness dispatch --task task-001 --agent coder-java --tags java,backend --require-eligible-node --json
```

### 5.2 自动独立审阅派发（`dispatch-review`）与自审硬拦截

当任务提交进入 `IN_REVIEW` 后，调用 `POST /api/harness/tasks/{taskId}/dispatch-review`（或 `ai4j-cli harness dispatch-review <taskId>`）自动派生 `executionKind = "REVIEW"` 的独立审阅执行单：

1. **绑定提交摘要与幂等复用**：将 `(taskId, submissionId, submissionDigest)` 写入审阅执行单；同一摘要下若已存在活跃（`READY`/`RUNNING`）审阅执行单，直接幂等返回 `alreadyDispatched: true`，避免重复派审。
2. **双重自审隔离**：
   - **派发期拦截**：若显式指定的 `reviewerAgentId` 与实现提交者/实现 Agent 相同，或在 `strictNodeIsolation=true` 时把 `targetNodeId` 指向原实现节点，接口直接返回 **HTTP `409 SELF_REVIEW_FORBIDDEN`**。
   - **领单期强制隔离**：`dispatch-review` 将原提交者、实现 Worker/Agent 写入 `excludedActors`，并在 `strictNodeIsolation=true`（或存在其他可用节点时）将原实现节点写入 `excludedNodeIds`；`HarnessLeaseCoordinator.claimNextExecution` 在 Edge 调用 `POST /api/harness/edge/claim` 时强制校验排除列表，原实现节点即使携带 `review` 标签也无法领走该审阅单。
3. **`REVIEW` 感知 Edge 协同**：远端 `ai4j-cli` Edge 节点认领到 `executionKind = "REVIEW"` 执行单时，`EdgeReviewExecutionContext` 会自动向执行处理器暴露 `reviewSubmissionId`、`reviewSubmissionDigest`、`agentId`、`squadId` 与检查点元数据，确保审阅执行按只读/审阅上下文运行。

```bash
ai4j-cli harness dispatch-review task-001 \
  --reviewer reviewer-pro \
  --strict-node-isolation \
  --require-eligible-node \
  --json
```

### 5.3 断线/失联原子接管恢复（`recover-dispatch`）与 `409 EPOCH_FENCED`

当正在执行切片的 Edge 节点失联、被吊销或租约过期时，可在单执行或租户级别发起事务性原子恢复：

- **单执行恢复**：`POST /api/harness/executions/{executionId}/recover`（需 `Idempotency-Key`），支持 `mode: "REQUEUE" | "REASSIGN" | "MARK_UNKNOWN"`，以及乐观前置条件 `expectedVersion`、`expectedLeaseId`、`expectedFencingToken` 与 `force` 开关。
- **租户级批量扫描恢复**：`POST /api/harness/dispatch/recover`（需 `Idempotency-Key`），按 `staleNodeThresholdMs`（默认 `60000`）与 `limit`（默认 `50`）扫描租户内过期租约或失联节点上的 `RUNNING` 执行单。
- **单调 Fencing Token 防脑裂**：恢复事务原子释放旧租约（`released_at > 0`）、保留历史 `fencing_token` 序列、取消悬挂 Wait 并将执行单重新入队为 `READY`（追加 `dispatch.recovered` 事件）。新 Edge 接管认领后获得**严格递增**的新 `fencingToken`；此后失联旧 Worker 若迟到回传 `POST /api/harness/edge/outcome` 或 `POST /api/harness/edge/heartbeat`，控制面必定以 **HTTP `409 EPOCH_FENCED`** 拒绝，彻底杜绝双写脏提交。

```bash
# 单执行原子恢复并重新入队
ai4j-cli harness recover-dispatch exec-001 --mode REQUEUE --force --reason "edge disconnected" --json

# 租户级扫描失联节点与超时租约
ai4j-cli harness recover-dispatch --mode REQUEUE --stale-threshold-ms 60000 --json
```

---

## 6. AI4J Studio `Dispatch` 与 `PeerInbox` 控制面板操作指南

登录同源托管或桌面端 AI4J Studio 的 **`CenterOpsPanel`** 后，顶部子页签提供四个协同视图：**Ledger（账本与治理）**、**Fleet（节点控制面）**、**Dispatch（派发与恢复）** 与 **Peer Inbox（协同收件箱）**。

### 6.1 `Dispatch` 面板（`center-subtab-dispatch`）

1. **声明式身份包管理**：顶部展示当前租户已安装的 Agent 与 Squad 身份包列表（点击卡片可查看版本历史与活跃模型/组长摘要，收到 `package.installed` SSE 事件自动刷新）；点击 **Validate / Install Package** 打开弹窗，在 `agent.json` 与 `squad.json` 间切换、载入模板或粘贴 JSON，先执行 **Validate** 检查 Schema、摘要与零凭据合规性，再点击 **Install Package** 入库。
2. **能力标签主动派发**：填写目标 `taskId`、可选 Agent / Squad 身份包、逗号分隔 `requiredTags`（如 `java, backend`）、可选定向节点/模型与摘要；点击 **Preview Candidates** 实时查看各节点的 `Eligible` / `Mismatch` / `Stale` 状态与并发槽位余量，确认后点击 **Dispatch** 生成 `READY` 执行单。
3. **待审任务一键独立派审与断线恢复**：左下区域列出所有 `IN_REVIEW` 任务，可填写 `reviewerAgentId` 并勾选 **Strict node isolation** 一键触发 `dispatch-review`；右下区域支持对单个活跃执行单点击 **Recover**，或配置 `REQUEUE` / `MARK_UNKNOWN` 与失联阈值执行租户级 **Recover Stale (Tenant)**，并回显被隔离租约与失联节点清单。

### 6.2 `PeerInbox` 面板（`center-subtab-peers`）

1. **发送同中心协同消息**：填写收件人 Actor ID、可选 `topic`、`correlationId` 与消息正文（严格遵守零凭据中心红线），点击 **Send Message** 即写入租户隔离的 `ai4j_harness_peer_inbox` 并推送 `peer.message_received` SSE 事件。
2. **实时收件箱、行内回复与已读确认（Ack）**：按收件人、状态（`UNREAD` / `ACKNOWLEDGED` / `REPLIED` / `EXPIRED`）、`correlationId` 及是否包含过期消息筛选并游标翻页；收到 `peer.message_received` SSE 事件时自动刷新并点亮实时同步徽章；每条未读消息支持点击 **Acknowledge** 确认已读，任意消息支持展开行内 **Reply** 输入框回复并保留 `replyToMessageId` 与 `correlationId` 链路。

---

## 7. H2 → PostgreSQL 15+ 平滑幂等迁移（全 13 张表）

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

- **全量覆盖 13 张 Harness JDBC 表**：`ai4j_harness_heads`、`ai4j_harness_events`、`ai4j_harness_entities`（含 M2 `AGENT_BLUEPRINT` 与 `SQUAD_PACKAGE`）、`ai4j_harness_leases`、`ai4j_harness_relations`、`ai4j_harness_blobs`、`ai4j_harness_nodes`、`ai4j_harness_watermarks`、`ai4j_harness_archive_index`、`ai4j_harness_tenant_roles`、`ai4j_harness_peer_inbox`、`ai4j_harness_directory_depts`、`ai4j_harness_directory_members`。
- **兼容非超管 `FORCE RLS` 目标库**：每个 `tenant_id` 在独立原子事务内首句执行 `SELECT set_config('app.tenant_id', ?, true)`，因此使用 `NOSUPERUSER NOBYPASSRLS` 应用角色也能直接完成迁移与逐表行数校验。
- **幂等可重入**：所有表均使用 `ON CONFLICT (...) DO UPDATE`，重复执行不会产生重复行，迁移完成后向标准输出打印结构化 JSON `H2ToPostgresMigrationReport`（全部表校验通过返回退出码 `0`，校验失败返回 `2`，运行异常返回 `1`）。
- **全部迁移选项**：`--from-h2`（支持 `.mv.db` 路径、基名或完整 `jdbc:h2:` URL）、`--to-pg`（默认回退 `AI4J_HARNESS_DB_URL`）、`--h2-user`（默认 `sa`）、`--h2-password`、`--pg-user`（依次回退 `AI4J_HARNESS_PG_USER` → `AI4J_HARNESS_DB_USERNAME` → `postgres`）、`--pg-password`（依次回退 `AI4J_HARNESS_PG_PASSWORD` → `AI4J_HARNESS_DB_PASSWORD`）、`--dry-run`、`--no-auto-init`（跳过目标库自动建表与 RLS 初始化）。也支持通过属性模式 `--ai4j.harness.hub.migrate.enabled=true` 触发。

---

## 8. 场景 4：可选公开只读看板（`GET /api/public/harness/board`）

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

## 9. 完整配置参考与可观测探针

### 9.1 `ai4j.harness.hub.*` 与 `ai4j.harness.redis.*` 配置对照

| 配置键（`application.yml`） | 环境变量 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `server.port` | `AI4J_HARNESS_HUB_PORT` | `8080` | Hub HTTP 服务端口 |
| `spring.threads.virtual.enabled` | `SPRING_THREADS_VIRTUAL_ENABLED` | `true` | Boot 3.2+/4.x + JDK 21+ 虚拟线程开关（Boot 2.x 安全忽略） |
| `ai4j.harness.mode` | `AI4J_HARNESS_MODE` | `center` | 控制面模式（固定 `center`） |
| `ai4j.harness.multi-tenant` | `AI4J_HARNESS_MULTI_TENANT` | `false` | 场景 2 默认 `false`；场景 3/4 企业多租户置为 `true` |
| `ai4j.harness.default-tenant-id` | `AI4J_HARNESS_DEFAULT_TENANT_ID` | `default` | 单租户模式默认租户 ID |
| `ai4j.harness.auto-initialize-schema` | `AI4J_HARNESS_AUTO_INITIALIZE_SCHEMA` | `true` | 自动建表并校验 `FORCE RLS`；DBA 预建表时设为 `false` |
| `ai4j.harness.redis.enabled` | `AI4J_HARNESS_REDIS_ENABLED` | `false` | 启用 Redis 唤醒与多副本 SSE 扇出 |
| `ai4j.harness.redis.sse-fanout-enabled` | `AI4J_HARNESS_REDIS_SSE_FANOUT_ENABLED` | `true` | Redis 启用时同步开启跨副本 SSE 扇出 |
| `ai4j.harness.redis.sse-key-prefix` | `AI4J_HARNESS_REDIS_SSE_KEY_PREFIX` | `ai4j:harness:sse:` | 租户隔离 SSE Pub/Sub 频道前缀 |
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

### 9.2 Actuator 健康探针、Prometheus 告警与 Grafana 看板模板

`ai4j-harness-hub` 默认仅暴露 `health` 与 `prometheus` 两个端点，且强制 `management.endpoint.health.show-details=never` 防止泄漏内部连接串或主机路径：

- **存活探针**：`GET /actuator/health/liveness`
- **就绪探针**：`GET /actuator/health/readiness`（用于 Docker `HEALTHCHECK`、Kubernetes ReadinessProbe/StartupProbe 与 `ai4j-cli hub start` 就绪轮询）
- **Prometheus 抓取**：`GET /actuator/prometheus`，暴露安全无敏感标签的运行指标：
  - `ai4j_harness_hub_status`（启动能力元信息指标，标签含 `storage_mode`、`dialect`、`ui_enabled`、`public_board_enabled`、`sse_fanout_mode`=`LOCAL_ONLY|REDIS_PUBSUB|REDIS_DEGRADED`）
  - `ai4j_harness_hub_sse_subscribers`（当前 Hub 副本活跃租户隔离 SSE 订阅连接数）
  - `ai4j_harness_hub_sse_fanout_degraded`（每次抓取实时求值的 Redis SSE 降级指标：`1` 表示 `REDIS_DEGRADED`，`0` 表示正常/本地模式）
  - 标准 Spring Boot / HikariCP / JVM 指标（默认开启 `management.metrics.distribution.percentiles-histogram.http.server.requests=true` 以导出 `http_server_requests_seconds_bucket` 分位直方图）：`http_server_requests_seconds_*`、`hikaricp_connections_*`、`jvm_memory_used_bytes`、`jvm_gc_pause_seconds_*`、`jvm_threads_live_threads`

仓库内置开箱即用的生产可观测模板（位于 `deploy/harness-hub/observability/`）：

- **`deploy/harness-hub/observability/prometheus-alerts.yaml`**：`monitoring.coreos.com/v1` `PrometheusRule`，内置 7 条告警规则：`Ai4jHarnessHubDown`、`Ai4jHarnessHubNoReadyReplicas`、`Ai4jHarnessHubRedisSseDegraded`（实时监测 `ai4j_harness_hub_sse_fanout_degraded == 1`）、`Ai4jHarnessHubHighHttp5xxRate`、`Ai4jHarnessHubHighP95Latency`（基于 `http_server_requests_seconds_bucket` 直方图并排除 `/actuator.*` 与长连接 SSE 流）、`Ai4jHarnessHubHikariPoolSaturation` 与 `Ai4jHarnessHubHighHeapUsage`。
- **`deploy/harness-hub/observability/grafana-dashboard.json`**：可直接导入 Grafana 的运维大盘，覆盖活跃副本数、逐副本 SSE 订阅数、实时 `ai4j_harness_hub_sse_fanout_degraded` 与 `ai4j_harness_hub_status`、HTTP 吞吐与 P50/P95 延迟（5xx 比率零故障安全回退 `0%`）、HikariCP 连接池水位、JVM 堆内存、GC 暂停与活跃线程数。

---

## 10. 继续阅读

1. [Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)（13 张 `FORCE RLS` 表、Zero-Credential 红线、S3 BlobStore 与 Redis 唤醒详解）
2. [AI4J Studio 分布式控制面运维手册（Desktop GUI & OpenTUI）](/docs/products/coding-agent/studio-distributed-ops)（`LocalHubCard`、`WebHostedHubShell`、`Dispatch`、`PeerInbox` 与 OpenTUI 6 分区全屏双栏及 `/packages` / `/dispatch` / `/dispatch-review` / `/recover` / `/peers` 运维）
3. [`do-anything` (`da`) 跨层验收套件与 CI 门禁手册](/docs/production/da-cross-layer-e2e-acceptance)（包含 `--mode hub` 真 `ai4j-harness-hub` + PG 四层验收 `03`/`04`、`--mode hub-ha` 双副本 + Redis 7 跨副本 SSE 验收 `06` 与 `.github/workflows/harness-hub-e2e.yml` / `release-harness-hub.yml`）
4. [认证插件矩阵与设备邀请码审批入网](/docs/extending/plugins/auth-plugins-and-node-enrollment)
