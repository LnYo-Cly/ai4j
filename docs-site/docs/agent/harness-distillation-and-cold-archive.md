---
title: PG 水位线知识蒸馏与两阶段安全冷归档手册
description: 说明 ai4j-harness V1.5 基于 PostgreSQL FORCE RLS 水位线的增量知识蒸馏、HarnessBlobStore JSONL + SHA-256 两阶段冷归档（软 ARCHIVED vs 显式 --purge）、按清单幂等恢复以及 CLI 与 Center REST 接口。
tags: [concept, harness, postgresql, archive, distillation]
---

# PG 水位线知识蒸馏与两阶段安全冷归档手册

随着 Harness Center 长期运行，已完结的 `Work`、`Task`、`Event` 与 `Relation` 会不断累积。如果直接物理删除历史行，会破坏审计追踪并带来不可逆误删风险；如果不做冷热分离，则会拖慢热路径查询与备份体积。

V1.5 在 `ai4j-harness` 中引入了受 PostgreSQL `FORCE ROW LEVEL SECURITY` 保护的**水位线增量知识蒸馏**与**两阶段安全冷归档**机制，支持通过 `ai4j-cli harness` 命令行或 Center REST API 驱动。

---

## 1. 数据模型与 `FORCE RLS` 表结构

`JdbcHarnessWatermarkStore` 管理两张租户隔离表，均启用 `ENABLE + FORCE ROW LEVEL SECURITY`（策略条件 `tenant_id = NULLIF(current_setting('app.tenant_id', true), '')`）：

| 表名 | 主键 | 关键列 | 职责 |
| :--- | :--- | :--- | :--- |
| `ai4j_harness_watermarks` | `(tenant_id, harness_id, pipeline_name)` | `last_event_seq`、`last_archived_before_ms`、`last_run_at`、`metadata_json`（PG `JSONB` / H2 `TEXT`） | 记录每个租户各管线的增量推进水位；内置管线 `distillation`（`PIPELINE_DISTILLATION`）与 `cold_archive`（`PIPELINE_COLD_ARCHIVE`） |
| `ai4j_harness_archive_index` | `(tenant_id, harness_id, entity_type, entity_id)` | `archive_state`（`ARCHIVED` / `PURGED`）、`manifest_sha256`、`bundle_sha256`、`archived_at`、`purged_at`；索引 `idx_ai4j_harness_archive_index_state`、`_manifest` | 维护冷归档状态索引，使热游标自动跳过已归档对象并支持按清单校验与恢复 |

---

## 2. 水位线增量知识蒸馏（`HarnessDistillationService`）

在将终态历史数据移入冷存储之前，蒸馏管线会把已完结工作的关键结论浓缩为轻量级 `FactRecord` 留存在热账本中：

1. **只处理终态实体**：按当前租户 `distillation` 水位线扫描进入终态（`DONE` / `CANCELLED`）的 `Work` 与 `Task`。
2. **摘要生成**：通过 `DistillationSummarizer`（默认 `DETERMINISTIC` 确定性摘要器）生成结构化摘要，写入 `FactRecord`：
   - `source = "distillation:watermark"`
   - 自动建立 `RelationType.DERIVED_FROM` 血缘边指向原终态实体
   - 追加 `fact.distilled` 领域事件
3. **确定性幂等与事务原子推进**：每条蒸馏 Fact 使用确定性 ID 与幂等键 `distillation:<entityType>:<entityId>`，并在**同一个租户围栏 SQL 事务**内写入 Fact、Relation、Event 并推进 `ai4j_harness_watermarks`，重复执行不会产生重复 Fact。

---

## 3. 两阶段安全冷归档与校验恢复（`HarnessColdArchiveService`）

冷归档严格分为 **Phase 1（软归档）** 与 **Phase 2（显式物理清理）** 两个独立阶段，杜绝单步误删。

### 3.1 导出产物格式（JSONL + SHA-256 清单）

归档导出两个不可变对象到 `HarnessBlobStore`，并在 `ai4j_harness_blobs` 登记元数据：

1. **数据束（Bundle，`entityType = "ARCHIVE_BUNDLE"`，`application/x-ndjson`）**：
   - 确定性 UTF-8 JSONL，按 `(entityType, entityId)`、事件 `seq`、`relationId` 稳定排序。
   - 每行结构：`{"recordType":"ENTITY"|"EVENT"|"RELATION","data":{...}}`。
   - 存储键：`<tenantId>/<harnessId>/<bundleSha256>`。
2. **校验清单（Manifest，`entityType = "ARCHIVE_MANIFEST"`，`application/json`）**：
   - `schemaVersion = "archive-manifest/v1"`。
   - 包含 `manifestId`、`tenantId`、`harnessId`、`createdAtEpochMs`、`archivedBeforeEpochMs`、`createdBy`、`bundleSha256`、`bundleStorageKey`、`bundleSizeBytes`、`entityCount`、`eventCount`、`relationCount`、`entities[]`（`entityType`、`entityId`、`status`、`entityVersion`、`updatedAtEpochMs`）、`eventSeqs[]`、`relationIds[]` 与 `metadata`。
   - 存储键：`<tenantId>/<harnessId>/<manifestSha256>`。

### 3.2 Phase 1：默认软归档（`purge = false`）

- 筛选满足时间阈值或指定 ID 的终态对象。若目标本身仍处于活跃/非终态，或其父子 `Work`/`Task` 下仍有活跃子任务，直接以 **`ARCHIVE_ACTIVE_ENTITY_DENIED`** 拒绝。
- 将 JSONL 数据束与 Manifest 写入 `HarnessBlobStore`。
- 在 `ai4j_harness_archive_index` 写入 `archive_state = 'ARCHIVED'` 并推进 `cold_archive` 水位线。
- **不删除数据库原行**；但 `GET /works`、`/tasks`、`/executions` 等热游标查询默认自动过滤 `ARCHIVED` 记录（仅在显式传 `includeArchived=true` 时可见）。

### 3.3 Phase 2：显式物理清理（`--purge` / `purge = true`）

物理删除只能显式触发，且在真正执行 `DELETE` 前按顺序强校验以下全部条件（任一失败直接回滚，**零部分删除**）：

1. 从 `HarnessBlobStore` 重新拉取 Manifest 与 Bundle 字节流，重算并核对双 SHA-256 摘要（不匹配抛 `ARCHIVE_INTEGRITY_FAILED`）；
2. 校验 Manifest 的 `tenantId` / `harnessId` 与当前事务上下文完全一致（不匹配抛 `ARCHIVE_TENANT_MISMATCH`）；
3. 校验 Bundle 内实体、事件、关系条目数与 Manifest 声明一致；
4. 校验对应索引行已处于 `ARCHIVED` 状态（未先软归档直接抛 `ARCHIVE_NOT_SOFT_ARCHIVED`）；
5. 复核实体仍处于终态（否则抛 `ARCHIVE_ACTIVE_ENTITY_DENIED`）。

全部校验通过后，才在事务内物理删除对应 `entities`、`events`、`relations` 行，并将索引更新为 `archive_state = 'PURGED'` 与 `purged_at`。

### 3.4 按清单幂等恢复（`restore(manifestSha256)`）

无论对象处于 `ARCHIVED` 还是已 `PURGED`，均可凭 `manifestSha256` 完整回灌热账本：

1. 从 `HarnessBlobStore` 读取 Manifest 与 Bundle，重算并校验双 SHA-256 及 `tenantId`/`harnessId` 归属；
2. 幂等 upsert 恢复所有 `entities` 与 `relations`，通过 `insertEventIfAbsent` 恢复 `events`；
3. 删除对应的 `ai4j_harness_archive_index` 记录；
4. 当存在实际变更时递增 `ai4j_harness_heads.state_version`，使热游标与投影立即可见。

---

## 4. CLI 操作手册（`ai4j-cli harness`）

`distill`、`archive`、`restore` 三个子命令共享同一套连接参数与环境变量回退链：

- **公共参数**：`--jdbc <url>`（别名 `--to-jdbc`）、`--tenant <id>`（默认 `default`）、`--harness-id <id>`（默认 `default`）、`--user <username>`、`--password <pwd>`、`--password-env <VAR>`、`--blob-dir <dir>`（默认 `.ai4j/harness-blobs`）、`--json`
- **环境变量自动回退**：
  - JDBC URL：`AI4J_HARNESS_DB_URL` → `AI4J_HARNESS_JDBC_URL`
  - 用户名：`AI4J_HARNESS_DB_USER` → `PGUSER`
  - 密码：`--password-env <VAR>` → `AI4J_HARNESS_DB_PASSWORD` → `PGPASSWORD`

### 4.1 增量蒸馏（`distill`）

```bash
export AI4J_HARNESS_DB_URL="jdbc:postgresql://pg.internal:5432/ai4j?currentSchema=ai4j_harness"
export AI4J_HARNESS_DB_USER="ai4j_harness_app"
export AI4J_HARNESS_DB_PASSWORD="replace-with-password"

# 先 dry-run 预览待蒸馏终态实体
ai4j-cli harness distill \
  --tenant acme-prod \
  --harness-id prod-center \
  --pipeline distillation \
  --max-items 100 \
  --dry-run \
  --json

# 正式执行（可选 --scope <scopeKey> 限定子作用域）
ai4j-cli harness distill \
  --tenant acme-prod \
  --harness-id prod-center \
  --max-items 200 \
  --json
```

### 4.2 两阶段冷归档（`archive`）

```bash
# Phase 1：仅软归档 30 天前的终态数据（导出 JSONL + Manifest 到 blob-dir，不物理删行）
ai4j-cli harness archive \
  --tenant acme-prod \
  --harness-id prod-center \
  --blob-dir /var/lib/ai4j/harness-blobs \
  --older-than-days 30 \
  --json
# 从返回的 JSON 中记录 manifestSha256

# 也可按毫秒阈值或显式实体 ID 归档：
#   --older-than-ms <ms>
#   --entity-id <id> / --entity-ids <id1,id2>
#   --scope <scopeKey>
#   --dry-run

# Phase 2：显式 --purge，校验 SHA-256 清单与数据束后执行物理清理
ai4j-cli harness archive \
  --tenant acme-prod \
  --harness-id prod-center \
  --blob-dir /var/lib/ai4j/harness-blobs \
  --manifest <manifestSha256> \
  --purge \
  --json
```

### 4.3 按清单恢复（`restore`）

```bash
ai4j-cli harness restore \
  --tenant acme-prod \
  --harness-id prod-center \
  --blob-dir /var/lib/ai4j/harness-blobs \
  --manifest <manifestSha256> \
  --json
```

---

## 5. Center REST API 与 RBAC 权限

当 Spring Boot 中心开启 `ai4j.harness.web.enabled=true` 时，`HarnessCenterController` 同时在 `/api/v1/harness/*` 与 `${ai4j.harness.web.base-path:/api/harness}/*` 暴露完整冷热治理接口，所有动作均为高风险治理权限（仅允许 `TENANT_ADMIN` 与 `WORK_OWNER`）：

| HTTP 方法 | 路径（同时支持 `/api/v1/harness` 与 `${base}`） | 所需 RBAC 动作 | 说明 |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/harness/distill` | `DISTILL_KNOWLEDGE` | 触发租户水位线增量知识蒸馏（支持可选 `Idempotency-Key`） |
| `POST` | `/api/v1/harness/archive` | `ARCHIVE_LEDGER` | 执行 Phase 1 软归档或携带 `purge: true` 执行 Phase 2 校验物理清理 |
| `POST` | `/api/v1/harness/archive/restore` | `RESTORE_ARCHIVE` | 按 `manifestSha256` 校验并幂等恢复归档实体、事件与关系 |
| `GET` | `/api/v1/harness/archives?state=ARCHIVED\|PURGED` | `READ_ARCHIVES` | 查询当前租户的归档索引记录 |

---

## 6. 运维建议

1. **先蒸馏、再软归档、观察窗口后再 `--purge`**：建议将 `distill` 与不带 `--purge` 的 `archive` 设为定时作业，至少保留一个审计窗口并验证 `HarnessBlobStore` 对象持久副本（如 S3 版本控制/跨区复制）后再执行显式 `--purge`。
2. **定期演练 `restore`**：在预发环境对真实 `manifestSha256` 执行 `ai4j-cli harness restore`，确保冷备可随时无损回滚。
3. **热查询默认跳过归档**：排查历史已归档任务时，在 `GET /api/harness/tasks` 或 `/works` 上显式追加 `?includeArchived=true`。
