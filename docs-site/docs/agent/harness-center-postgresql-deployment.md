---
title: Harness Center PostgreSQL 强多租户架构与部署指南
description: 全面介绍 ai4j-harness V1 + V1.5 中心化 PostgreSQL 增量台账（13 张 FORCE RLS 表）、非超级用户角色配置、Zero-Credential Center 红线、HarnessBlobStore（Local/S3）、Redis 租户隔离唤醒、旧 ai4j_harness_state 自动迁移与单机 .ai4j/harness/ 上云迁移。
tags: [concept, harness, postgresql, multi-tenant, deployment]
---

# Harness Center PostgreSQL 强多租户架构与部署指南

在单机开发或轻量场景中，`ai4j-harness` 可通过 `.ai4j/harness/` 文件台账独立运行；而在多团队、多节点协同、强审计与多租户生产环境中，推荐使用 **Harness Center PostgreSQL 增量台账**。

本指南基于当前 `main` 主线代码，完整覆盖 V1 中心增量台账与 V1.5 协同扩展的数据库架构、安全红线、外部存储、唤醒加速、Spring Boot 装配以及存量迁移流程。

:::tip 先决背景与独立中枢选择
- 如果你尚未了解单机外循环状态机与基础治理原语，建议先阅读 [Durable Agent Harness 运行时](/docs/agent/harness-runtime)、[Harness Tools 与持久化](/docs/agent/harness-tools-and-persistence) 与 [Harness 2.0 治理、自解释引擎与多节点 Fleet](/docs/agent/harness-governance-and-fleet)。
- 如果你希望**开箱即用独立部署**纯中心控制面（内置单文件 H2 零安装起步、H2 → PostgreSQL 13 表迁移命令、JDK 21 虚拟线程 Docker Compose、同源 Web GUI 与可选公开只读看板），请直接阅读 [**`ai4j-harness-hub` 独立控制面部署与四场景演进指南**](/docs/agent/harness-hub-deployment)。
:::

---

## 1. 核心 Maven 坐标

建议在 `dependencyManagement` 中导入 `ai4j-bom` 对齐所有模块版本（当前主线基线版本 `2.8.2-SNAPSHOT`）：

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.lnyo-cly</groupId>
      <artifactId>ai4j-bom</artifactId>
      <version>2.8.2-SNAPSHOT</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
```

按需引入中心端与可选能力依赖：

| 模块坐标 | 角色 |
| :--- | :--- |
| `io.github.lnyo-cly:ai4j-harness` | 核心 PG 增量台账、`TenantContext`、BlobStore、水位线蒸馏、冷归档、PeerInbox 与 RBAC 内核 |
| `io.github.lnyo-cly:ai4j-spring-boot-starter` | `AiHarnessAutoConfiguration`、`AiHarnessWebAutoConfiguration`、`HarnessCenterController` 与 SSE Hub |
| `io.github.lnyo-cly:ai4j-plugin-redis` | 可选：Redis 租户隔离唤醒（`RedisHarnessLeaseNotifier`、`RedisWakeablePollCoordinator`） |
| `io.github.lnyo-cly:ai4j-a2a` | 可选：跨租户 A2A 显式白名单安全桥接传输层 |
| `io.github.lnyo-cly:ai4j-cli` | 运维迁移、蒸馏、冷归档、恢复与 Edge Worker 接入 CLI |

认证、组织通讯录与 EasyTier 组网插件见 [认证插件矩阵与设备邀请码审批入网](/docs/extending/plugins/auth-plugins-and-node-enrollment)、[企业组织通讯录只读镜像插件](/docs/extending/plugins/auth-directory-plugin) 与 [外部托管 EasyTier 组网插件](/docs/extending/plugins/easytier-mesh-plugin)。

---

## 2. 强多租户 PostgreSQL 增量台账（13 张 FORCE RLS 表）

### 2.1 事务级租户上下文与 Fail-Closed RLS 策略

`TenantContext`（`io.github.lnyocly.ai4j.harness.TenantContext`）在每次 JDBC 事务（`autoCommit = false`）开启后，**第一条 SQL 强制执行事务局部 GUC 绑定**：

```sql
SELECT set_config('app.tenant_id', ?, true)
```

- 精确 GUC 变量名：`app.tenant_id`（常量 `TenantContext.PG_TENANT_SETTING`）。
- 租户 ID 格式白名单：`^[A-Za-z0-9._:@/-]{1,128}$`，缺失或非法直接抛出 `HarnessValidationException("TENANT_REQUIRED")`。
- 事务结束后 `set_config(..., true)` 自动清空，避免连接池复用导致跨请求租户串读。

PostgreSQL 侧全部 **13 张 V1 + V1.5 生产表** 均统一启用 `ENABLE ROW LEVEL SECURITY` 与 **`FORCE ROW LEVEL SECURITY`**，并施加完全一致的 Fail-Closed 策略：

```sql
ALTER TABLE <table_name> ENABLE ROW LEVEL SECURITY;
ALTER TABLE <table_name> FORCE ROW LEVEL SECURITY;

CREATE POLICY p_<table_name>_tenant_isolation ON <table_name>
  USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), ''))
  WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), ''));
```

当 `app.tenant_id` 未绑定或为空字符串时，`NULLIF(..., '')` 求值为 `NULL`：查询返回 **0 行**，写入直接被 PostgreSQL 以 SQLState `42501` 拒绝。

### 2.2 13 张表清单与分区职责

#### V1 核心 7 表（`HarnessSqlDialect`）

| 表名 | 主键 | 关键列与索引亮点 | RLS 策略名 |
| :--- | :--- | :--- | :--- |
| `ai4j_harness_heads` | `(tenant_id, harness_id)` | `schema_version`（默认 `2`）、`state_version`、`head_seq`、`writer_epoch`、`holder_node_id`、`epoch_acquired_at`、`legacy_migrated_at`、`updated_at` | `p_ai4j_harness_heads_tenant_isolation` |
| `ai4j_harness_events` | `(tenant_id, harness_id, seq)` | `event_id`、`entity_type`、`entity_id`、`event_type`、`expected_version`、`entity_version`、`writer_epoch`、`actor`、`idempotency_key`、`timestamp_epoch_ms`、`payload_json JSONB`；部分唯一索引 `idx_ai4j_harness_events_idem`（`WHERE idempotency_key IS NOT NULL`） | `p_ai4j_harness_events_tenant_isolation` |
| `ai4j_harness_entities` | `(tenant_id, harness_id, entity_type, entity_id)` | `entity_version`、`scope_key`、`task_id`、`execution_id`、`ref_id`、`status`、`updated_at`、`payload_json JSONB`；活跃部分索引 `idx_ai4j_harness_entities_active` 加速 `O(Active)` 游标分页 | `p_ai4j_harness_entities_tenant_isolation` |
| `ai4j_harness_leases` | `(tenant_id, harness_id, lease_id)` | `execution_id`、`task_id`、`scope_key`、`worker_id`、`node_id`、`status`、`fencing_token`、`priority`、`required_tags_json JSONB`、`lease_expires_at`、`released_at`；认领使用 `FOR UPDATE SKIP LOCKED` 与 JSONB `@>` 标签包含匹配，配合 `idx_ai4j_harness_leases_active`（`WHERE released_at = 0`） | `p_ai4j_harness_leases_tenant_isolation` |
| `ai4j_harness_relations` | `(tenant_id, harness_id, relation_id)` | `scope_key`、`relation_type`、`from_kind`、`from_id`、`to_kind`、`to_id`、`created_by`、`metadata_json JSONB`、`payload_json JSONB`；唯一边索引 `idx_ai4j_harness_relations_edge` | `p_ai4j_harness_relations_tenant_isolation` |
| `ai4j_harness_blobs` | `(tenant_id, harness_id, blob_id)` | `sha256`、`storage_backend`、`storage_key`、`content_type`、`size_bytes`、`entity_type`、`entity_id`、`created_by`、`metadata_json JSONB` | `p_ai4j_harness_blobs_tenant_isolation` |
| `ai4j_harness_nodes` | `(tenant_id, harness_id, node_id)` | `topology`、`display_name`、`status`、`credential_token_hash`、`invite_code_hash`、`invite_expires_at`、`protocol_version`、`writer_epoch_at_join`、`max_concurrent_executions`（默认 `4`）、`active_executions`、`tags_json JSONB`、`allowed_agents_json JSONB`、`allowed_scopes_json JSONB` | `p_ai4j_harness_nodes_tenant_isolation` |

#### V1 多租户 RBAC 表（`JdbcRbacAuthorizer`）

| 表名 | 主键 | 关键列 | RLS 策略名 |
| :--- | :--- | :--- | :--- |
| `ai4j_harness_tenant_roles` | `(tenant_id, principal_id, role_name)` | `department_id`、`granted_by`、`granted_at`、`updated_at`；索引 `idx_ai4j_harness_tenant_roles_principal` | `p_ai4j_harness_tenant_roles_tenant_isolation` |

#### V1.5 水位线、冷归档、PeerInbox 与企业通讯录镜像 5 表

| 表名 | 来源类 | 主键 | RLS 策略名 |
| :--- | :--- | :--- | :--- |
| `ai4j_harness_watermarks` | `JdbcHarnessWatermarkStore` | `(tenant_id, harness_id, pipeline_name)` | `p_ai4j_harness_watermarks_tenant_isolation` |
| `ai4j_harness_archive_index` | `JdbcHarnessWatermarkStore` | `(tenant_id, harness_id, entity_type, entity_id)` | `p_ai4j_harness_archive_index_tenant_isolation` |
| `ai4j_harness_peer_inbox` | `JdbcPeerInboxSql` | `(tenant_id, harness_id, message_id)` | `p_ai4j_harness_peer_inbox_tenant_isolation` |
| `ai4j_harness_directory_depts` | `DirectoryCacheSchemaSql` | `(tenant_id, department_id)` | `p_ai4j_harness_directory_depts_tenant_isolation` |
| `ai4j_harness_directory_members` | `DirectoryCacheSchemaSql` | `(tenant_id, principal_id)` | `p_ai4j_harness_directory_members_tenant_isolation` |

---

## 3. PostgreSQL 非超级用户角色配置（强制要求）

PostgreSQL 超级用户（`rolsuper = true`）或拥有 `BYPASSRLS` 权限的角色会**绕过** `FORCE ROW LEVEL SECURITY`。生产部署**必须**为 Harness Center 分配独立的受限应用角色：

```sql
-- 1. 创建无超级权限且禁止绕过 RLS 的应用角色
CREATE ROLE ai4j_harness_app
  LOGIN
  PASSWORD 'replace-with-secret-from-vault'
  NOSUPERUSER
  NOBYPASSRLS
  NOCREATEDB
  NOCREATEROLE;

-- 2. 创建独立 Schema 并授权
CREATE SCHEMA ai4j_harness AUTHORIZATION ai4j_harness_app;
GRANT USAGE, CREATE ON SCHEMA ai4j_harness TO ai4j_harness_app;
ALTER ROLE ai4j_harness_app SET search_path = ai4j_harness, public;
```

部署前使用应用连接验证当前角色确实受 RLS 约束：

```sql
SELECT current_user,
       current_setting('is_superuser') AS is_superuser,
       rolsuper,
       rolbypassrls
FROM pg_roles
WHERE rolname = current_user;
-- 预期结果：is_superuser = 'off', rolsuper = false, rolbypassrls = false
```

:::warning 启动期 RLS 强校验（Fail-Closed）
当 `ai4j.harness.auto-initialize-schema=true` 时，各 JDBC Store 会在单一事务内原子执行建表、`ENABLE + FORCE ROW LEVEL SECURITY`、创建策略并调用 `allRlsPoliciesEnforced(conn)` 核验。
当生产环境由 DBA 预建表并设置 `ai4j.harness.auto-initialize-schema=false` 时，`JdbcHarnessStore`、`JdbcRbacAuthorizer`、`JdbcHarnessWatermarkStore`、`JdbcPeerInboxStore` 与 `JdbcDirectoryCacheStore` 均会在启动时检查 `pg_class.relrowsecurity = true AND relforcerowsecurity = true` 与 `pg_policies`；**任意一张表缺失 FORCE RLS 或策略，服务将直接拒绝启动**。
:::

---

## 4. Zero-Credential Center 安全红线

Harness Center 定位为**纯协调与审计控制面**，绝不代存任何模型 API Key、Git 令牌或 SSH 私钥（凭证仅保留在执行侧 Edge 节点本地）。

`ZeroCredentialGuard`（`ai4j-spring-boot-starter`）在所有控制面写入口强制执行递归深度扫描，命中即拒绝请求并返回 HTTP `400` 与标准错误码 `ZERO_CREDENTIAL_VIOLATION`（错误消息绝不回显原始密钥）：

- **22 个禁用键名（忽略大小写、下划线、连字符与空格）**：
  `apikey`、`openaiapikey`、`anthropicapikey`、`deepseekapikey`、`dashscopeapikey`、`zhipuapikey`、`moonshotapikey`、`minimaxapikey`、`jinaapikey`、`modelapikey`、`providerapikey`、`llmkey`、`llmapikey`、`gittoken`、`githubtoken`、`gitlabtoken`、`gitpassword`、`gitcredentials`、`gitcredential`、`sshprivatekey`、`privatekeypem`、`awssecretaccesskey`。
- **4 类明文特征正则**：
  - `sk-` 系列密钥（含 `sk-proj-` / `sk-ant-` / `sk-live-` / `sk-test-`）
  - GitHub / GitLab PAT（`ghp_`、`gho_`、`ghs_`、`github_pat_`、`glpat-`）
  - PEM 私钥头（`-----BEGIN ... PRIVATE KEY-----`）
  - 带明文账密的 HTTP(S) URL（`https://user:pass@host`）
- **登录与节点响应脱敏**：
  - `POST /api/harness/auth/login` 通过 `validateLoginPayload` 允许顶层 `password` / `token` 字段，但仍会扫描其值是否夹带上述模型/代码仓密钥。
  - `sanitizeNode(FleetNodeRecord)` 强制置空 `credentialToken`，所有幂等回执仅保存哈希与元数据，不持久化明文邀请码或节点令牌。

---

## 5. `HarnessBlobStore` 大载荷与归档外部存储（Local / S3）

当事件/实体载荷超过 `ai4j.harness.blob-offload-threshold-bytes`（默认 `65536` 字节即 64 KB）或执行冷归档时，内容会通过 `HarnessBlobStore`（URI 前缀 `harness-blob://`）按内容寻址外置，规范存储键为 `<tenantId>/<harnessId>/<sha256>`，并在 `ai4j_harness_blobs` 中记录元数据。

| 实现类 | `type` | 适用场景与安全边界 |
| :--- | :--- | :--- |
| `LocalHarnessBlobStore` | `local` | 写入 `<local-dir>/<tenantId>/<harnessId>/<sha256>`；原子临时文件重命名、内容去重、严格路径归一化与符号链接祖先拦截（防止 `BLOB_PATH_TRAVERSAL` / `BLOB_TENANT_VIOLATION`） |
| `S3HarnessBlobStore` | `s3` | 纯 Java 8 零 AWS SDK 依赖，内置 `AwsSigV4Signer` over `HttpURLConnection`，兼容 AWS S3、MinIO 与主流 S3 兼容对象存储；支持 `HEAD`-before-`PUT` 去重与可选 `key-prefix` |

### S3 / MinIO 配置示例

```yaml
ai4j:
  harness:
    blob-offload-threshold-bytes: 65536
    blob:
      enabled: true
      type: s3
      endpoint: https://s3.internal.example.com
      bucket: ai4j-harness-blobs
      region: us-east-1
      access-key: ${HARNESS_S3_ACCESS_KEY}
      secret-key: ${HARNESS_S3_SECRET_KEY}
      key-prefix: prod-center
      path-style-access: true
      connect-timeout-ms: 10000
      read-timeout-ms: 30000
```

---

## 6. Redis 租户隔离唤醒与降级

在多 Edge 节点并发认领场景下，可按需引入 `io.github.lnyo-cly:ai4j-plugin-redis` 并开启 `ai4j.harness.redis.enabled=true`，为每个租户提供低延迟唤醒加速：

- **租户隔离 Pub/Sub 通道**：`<keyPrefix>tenant:<tenantId>:wake`（默认 `ai4j:harness:lease:tenant:<tenantId>:wake`）
- **租户隔离唤醒缓冲队列（Redis List）**：`<keyPrefix>tenant:<tenantId>:wake:queue`（通过 `LTRIM` 限制最大长度 `256`）
- **故障自动降级（`RedisWakeablePollCoordinator`）**：
  - 正常时处于 `WAKE_ACCELERATED` 模式，由 `HarnessTenantWakePublisher` 在 `execution.created` 等写事件提交后发布租户唤醒信号；
  - 一旦 Redis 不可达，自动切换至 `DB_POLL_DEGRADED` 模式，按 `fallback-poll-interval-ms`（默认 `1000ms`）短轮询 PostgreSQL 权威状态表，同时按 `recovery-probe-interval-ms`（默认 `5000ms`）执行 `PING` 恢复探测。Redis 仅作为唤醒加速器，**绝不作为权威状态源**。

---

## 7. Spring Boot 完整配置参考（`ai4j.harness.*`）

`AiHarnessProperties` 绑定 `@ConfigurationProperties(prefix = "ai4j.harness")`。以下是生产中心节点的典型配置与全部默认项：

```yaml
ai4j:
  harness:
    enabled: true
    mode: center                      # standalone | center（默认 standalone）
    harness-id: prod-center           # 默认 default
    default-tenant-id: default        # 默认 default
    multi-tenant: true                # 默认 false；生产多租户必须开启
    auto-initialize-schema: true      # 默认 true；DBA 预建表可设 false（启动期强校验 FORCE RLS）
    auto-migrate-legacy-state: false  # multi-tenant=true 时自动关闭旧单表迁移
    local-directory: .ai4j/harness    # standalone 模式本地目录
    min-edge-protocol-version: 1      # 低于此版本的 Edge 请求返回 HTTP 426
    blob-offload-threshold-bytes: 65536
    web:
      enabled: true                   # 默认 false（严格 opt-in，开启后注册 HarnessCenterController）
      base-path: /api/harness         # 默认 /api/harness
      sse-timeout-millis: 0           # 默认 0（不设超时）
      default-page-limit: 50          # 默认 50
      max-page-limit: 200             # 默认 200
    blob:
      enabled: true                   # 默认 true
      type: local                     # local | s3（默认 local）
      local-dir: .ai4j/harness-blobs  # 默认 .ai4j/harness-blobs
      region: us-east-1
      path-style-access: true
      connect-timeout-ms: 10000
      read-timeout-ms: 30000
    redis:
      enabled: false                  # 默认 false
      host: 127.0.0.1
      port: 6379
      password: ${HARNESS_REDIS_PASSWORD:}
      database: 0
      ssl: false
      key-prefix: "ai4j:harness:lease:"
      ttl-seconds: 300
      fallback-poll-interval-ms: 1000
      recovery-probe-interval-ms: 5000
```

控制面核心 REST 与 SSE 入口（`${base}` 默认 `/api/harness`）：

- 认证与目录：`GET /api/auth/methods`、`POST ${base}/auth/login`、`POST ${base}/auth/logout`、`GET ${base}/auth/me`、`GET ${base}/auth/directory/departments`
- `O(Active)` 游标只读查询：`GET ${base}/works`、`GET ${base}/tasks`、`GET ${base}/executions`、`GET ${base}/agenda`、`GET ${base}/nodes`
- 治理写命令（均支持 `Idempotency-Key`）：`POST ${base}/works`、`POST ${base}/tasks`、`POST ${base}/executions`、`POST ${base}/tasks/{taskId}/transition`、`PUT ${base}/tasks/{taskId}/budget`、`PUT ${base}/works/{workId}/budget`、`POST ${base}/executions/{executionId}/steer`、`POST ${base}/escalations/{escalationId}/answer`、`POST ${base}/tasks/{taskId}/submit`、`POST ${base}/submissions/{submissionId}/reviews`、`POST ${base}/submissions/{submissionId}/consents`、`POST ${base}/tasks/{taskId}/complete`
- Edge 认领与入网：`POST ${base}/nodes/invites`、`POST ${base}/nodes/enroll`、`POST ${base}/nodes/{nodeId}/approve`、`POST ${base}/nodes/{nodeId}/drain`、`POST ${base}/nodes/{nodeId}/revoke`、`POST ${base}/edge/claim`、`POST ${base}/edge/heartbeat`、`POST ${base}/edge/outcome`
- 实时事件流：`GET ${base}/events/stream`（`text/event-stream`，支持 `Last-Event-ID`、`afterSeq`、`limit`、`tenantId` 与可选 `?token=`）

:::note 公共请求头与错误码映射
常用请求头：`Authorization`、`Idempotency-Key`、`X-Ai4j-Tenant-Id`、`X-Ai4j-Protocol-Version`、`X-Fleet-Node-Id`、`X-Fleet-Token`、`Last-Event-ID`。
HTTP 状态码映射：`ProtocolVersionUnsupportedException` → `426`；`HarnessAuthorizationException` → `401`/`403`；`HarnessConflictException` → `409`；`HarnessValidationException` → `404`（`NODE_NOT_FOUND` / `PEER_MESSAGE_NOT_FOUND`）或 `400`。
:::

---

## 8. 存量迁移指南

### 8.1 旧 `ai4j_harness_state` 单表自动无损迁移

早期 JDBC 台账将完整 JSON 快照存于 `ai4j_harness_state`（及可选 `ai4j_harness_writer_epoch`）。`LegacyStateMigrator` 提供安全的单租户自动拆表迁移：

1. **触发条件**：`JdbcHarnessStore` 启动时若 `autoMigrateLegacyState = true`（单租户默认开启；`multi-tenant = true` 或 `JdbcHarnessStore.multiTenant(...)` 下默认关闭），或显式调用 `JdbcHarnessStore.migrateLegacyState()`。
2. **租户围栏**：仅允许迁入 `legacyMigrationTargetTenantId`（默认 `default`），任何其他租户直接以 `HarnessConflictException("TENANT_MISMATCH")` 拒绝。
3. **原子幂等与只读备份**：在单个租户事务内加锁检查 `ai4j_harness_heads.legacy_migrated_at`；未迁移时读取 `ai4j_harness_state` 与 `ai4j_harness_writer_epoch`，幂等拆解写入 `entities`、`relations`、`leases`、`nodes`、`events` 并回填 `legacy_migrated_at`。**整个过程绝不修改或删除 `ai4j_harness_state` 原表**，保留为只读备份。

### 8.2 单机 `.ai4j/harness/` 上云导入迁移（`ai4j-cli harness migrate`）

对于本地开发机或单机项目的 `.ai4j/harness/` 目录（包含 `state.json`、`journal.jsonl`、`events.jsonl`、`entities.json`、`writer-epoch.json`），使用 `ai4j-cli harness migrate`（底层由 `FileToJdbcHarnessMigrator` 执行）无损上云：

```bash
# 1. 先执行 dry-run 演练，只读扫描本地目录并输出统计（不写入数据库）
ai4j-cli harness migrate \
  --from ./.ai4j/harness \
  --tenant acme-prod \
  --harness-id repo-payments \
  --dry-run \
  --json

# 2. 通过环境变量传入数据库密码并执行正式迁移 + 往返一致性校验
export AI4J_HARNESS_DB_PASSWORD="replace-with-app-role-password"
ai4j-cli harness migrate \
  --from ./.ai4j/harness \
  --to-jdbc "jdbc:postgresql://pg.internal:5432/ai4j?currentSchema=ai4j_harness" \
  --tenant acme-prod \
  --harness-id repo-payments \
  --user ai4j_harness_app \
  --password-env AI4J_HARNESS_DB_PASSWORD \
  --json
```

`ai4j-cli harness migrate` 完整参数与环境变量：

| 参数 / 环境变量 | 说明 | 默认值 |
| :--- | :--- | :--- |
| `--from <dir>` | 必填：本地 `.ai4j/harness/` 目录路径（严格只读访问，不修改源文件） | — |
| `--to-jdbc <url>` | 目标 JDBC URL（非 `--dry-run` 时必填） | — |
| `--tenant <id>` | 目标租户 ID | `default` |
| `--harness-id <id>` | 目标逻辑台账 ID | 目录/配置默认值 |
| `--user <username>` | 数据库用户名（应使用非超级用户应用角色） | — |
| `--password <pwd>` / `--password-env <VAR>` | 数据库密码或密码环境变量名；未显式传入时依次回退 `AI4J_HARNESS_DB_PASSWORD` → `PGPASSWORD` | — |
| `--dry-run` | 仅解析校验并输出实体/事件计数，不落库 | `false` |
| `--no-verify` | 跳过迁移后的数据库回读一致性验证 | `false`（默认执行验证） |
| `--json` | 以结构化 JSON 输出迁移摘要 | `false` |

:::note 关于本地备份与导出边界
`ai4j-cli harness` 当前提供 `migrate`、`distill`、`archive` 与 `restore` 四个子命令，**不提供**独立的 `harness export` / `harness import` 别名：
- **单机备份/迁出**：直接归档只读的 `.ai4j/harness/` 目录即可，迁移上云使用 `ai4j-cli harness migrate`；如需脱敏诊断包，使用 `ai4j-cli doctor --export <path.zip>`。
- **中心端历史数据导出与跨库恢复**：使用 V1.5 两阶段冷归档导出带 SHA-256 校验的 JSONL 与 `archive-manifest/v1` 清单至 `HarnessBlobStore`，再通过 `ai4j-cli harness restore --manifest <sha256>` 恢复，详见 [PG 水位线知识蒸馏与两阶段安全冷归档手册](/docs/agent/harness-distillation-and-cold-archive)。
:::

---

## 9. 继续阅读

1. [PG 水位线知识蒸馏与两阶段安全冷归档手册](/docs/agent/harness-distillation-and-cold-archive)
2. [同中心 PeerInbox 与跨租户 A2A 安全桥接指南](/docs/agent/harness-peer-inbox-and-a2a-bridge)
3. [认证插件矩阵与设备邀请码审批入网](/docs/extending/plugins/auth-plugins-and-node-enrollment)
4. [AI4J Studio 分布式控制面运维手册（Desktop GUI & OpenTUI）](/docs/products/coding-agent/studio-distributed-ops)
