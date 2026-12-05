---
title: 同中心 PeerInbox 与跨租户 A2A 安全桥接指南
description: 讲清 V1.5 同中心多 Agent 协同的 FORCE RLS ai4j_harness_peer_inbox、游标分页与 SSE peer.message_received 推送，以及跨租户 ai4j-a2a 显式白名单路由与受限作用域 HMAC Token 安全桥接（全程绝不绕过 RLS）。
tags: [concept, harness, peer-inbox, a2a, multi-tenant]
---

# 同中心 PeerInbox 与跨租户 A2A 安全桥接指南

V1.5 针对多 Agent 协作严格区分了两条边界：

- **同租户同中心协同**：使用受 PostgreSQL `FORCE ROW LEVEL SECURITY` 隔离的 **`ai4j_harness_peer_inbox`** 持久化收件箱 + 键集游标分页 + 实时 SSE `peer.message_received` 推送；
- **跨租户协同**：**严禁任何 SQL 跨租户读取或绕过 PostgreSQL RLS**；必须走 **`ai4j-a2a`** 协议网关 + 显式路由白名单 + 受限作用域短期 HMAC Token 双向鉴权。

---

## 1. 同中心 `PeerInbox`（`ai4j_harness_peer_inbox`）

### 1.1 表结构、状态机与 `FORCE RLS`

`JdbcPeerInboxStore`（DDL 定义于 `JdbcPeerInboxSql`）在单租户事务内操作 `ai4j_harness_peer_inbox`：

- **主键**：`(tenant_id, harness_id, message_id)`
- **PostgreSQL 强隔离**：启用 `ENABLE + FORCE ROW LEVEL SECURITY`，策略名 `p_ai4j_harness_peer_inbox_tenant_isolation`（`tenant_id = NULLIF(current_setting('app.tenant_id', true), '')`）。
- **幂等与查询索引**：部分唯一索引 `idx_ai4j_harness_peer_inbox_idem`（`WHERE idempotency_key IS NOT NULL`），以及收件人索引 `_recipient`、关联会话索引 `_corr` 与过期索引 `_expires`。
- **核心实体字段（`PeerMessageRecord`）**：
  - 寻址与关联：`messageId`、`senderActorId`、`recipientActorId`、`topic`、`messageType`（默认 `"MESSAGE"`）、`correlationId`、`replyToMessageId`、`replyMessageId`
  - 载荷与幂等：`idempotencyKey`、`body`、`payload`（`JSONB`）、`metadata`（`JSONB`）
  - 状态机（`PeerMessageStatus`）：`UNREAD` → `ACKNOWLEDGED` / `REPLIED` / `EXPIRED`（附 `createdAtEpochMs`、`updatedAtEpochMs`、`expiresAtEpochMs`、`acknowledgedAtEpochMs`、`acknowledgedBy`、`repliedAtEpochMs`、`repliedBy`）

### 1.2 键集游标分页与实时 SSE

`PeerInboxQuery` 采用严格的键集排序分页，避免深度 `OFFSET` 退化：

- **排序键**：`ORDER BY created_at ASC, message_id ASC`
- **游标格式**：`<createdAtEpochMs>:<messageId>`（由 `JdbcPeerInboxStore.encodeCursor` 生成；格式非法抛出 `PEER_INVALID_CURSOR`）
- **过滤参数**：`recipient`（或 `recipientActorId`）、`status`（`UNREAD | ACKNOWLEDGED | REPLIED | EXPIRED`）、`correlationId`、`includeExpired`（默认 `false`）、`cursor`、`limit`（默认 `50`，最大 `200`）
- **实时推送**：非重放的 `send`、`reply` 以及跨租户入站投递完成后，均会通过 `HarnessCenterSseHub` 向**目标消息所属租户**广播 SSE 事件：
  - 事件名：`peer.message_received`（常量 `CrossTenantA2ABridgeService.EVENT_PEER_MESSAGE_RECEIVED`）
  - 实体类型：`entityType = "peer_message"`

---

## 2. 跨租户 `ai4j-a2a` 显式白名单安全桥接

跨租户协同由 `CrossTenantA2ABridgeService`、`CrossTenantA2ABridgePolicy`、`ScopedA2ABridgeToken`（位于 `ai4j-harness`）以及 `A2ABridgeProtocol` / `OkHttpA2ABridgeTransport`（位于 `ai4j-a2a`，在 Starter 中经 `Ai4jA2ABridgeTransportAdapter` 装配）协作完成。

### 2.1 Fail-Closed 白名单策略（`CrossTenantA2ABridgePolicy`）

默认策略为 **`CrossTenantA2ABridgePolicy.denyAll()`**——未显式配置的跨租户方向一律拒绝。每条白名单规则通过 `ai4j.harness.peer-bridge.routes[]` 声明：

```yaml
ai4j:
  harness:
    peer-bridge:
      routes:
        - rule-id: acme-to-partner-review
          source-tenant-id: tenant-acme
          target-tenant-id: tenant-partner
          target-agent-endpoint: https://center.partner.example.com/api/v1/harness/peers/a2a/inbound
          allowed-scopes:
            - peer.review.request        # 严禁通配符 *
          token-env-ref: AI4J_BRIDGE_ACME_PARTNER_SECRET
          token-ttl-millis: 300000       # 默认 300000（5 分钟），上限 3600000（1 小时）
          allowed-target-recipients:
            - agent:partner-reviewer
          outbound-actor-map:
            agent:acme-coder: bridge:acme-coder
          inbound-actor-map:
            bridge:acme-coder: external:acme-coder
```

核心字段约束：

| 配置项 | 说明与红线 |
| :--- | :--- |
| `rule-id` | 唯一规则标识，用于审计归因 |
| `source-tenant-id` / `target-tenant-id` | 精确源租户与目标租户 ID |
| `target-agent-endpoint` | 对端 A2A 入站地址 |
| `allowed-scopes` | 显式允许的业务作用域集合，**禁止通配符** |
| `token-env-ref` | 环境变量名（存放共享签名密钥），遵循 Zero-Credential 原则不将明文写入配置 |
| `outbound-actor-map` / `inbound-actor-map` | 出站/入站身份映射表，避免暴露内部真实主体结构 |
| `allowed-target-recipients` | 目标租户允许接收跨租户消息的受限收件人白名单 |
| `token-ttl-millis` | 受限作用域 Token 有效期（默认 `300000` ms，最大 `3600000` ms） |

### 2.2 受限作用域令牌与 A2A 1.0 传输协议

1. **令牌格式（`ScopedA2ABridgeToken`）**：
   - 结构：`a2ab1.<base64url(claimsJson)>.<base64url(hmacSha256)>`
   - Claims：`{ "src", "dst", "scp", "sub", "iat", "exp", "jti" }`
   - 验签：常量时间 `MessageDigest.isEqual` 比较 HMAC-SHA256，允许最大时钟偏差 `MAX_CLOCK_SKEW_MS = 30000`（30 秒）。
2. **A2A 1.0 JSON-RPC 2.0 载荷（`A2ABridgeProtocol` / `OkHttpA2ABridgeTransport`）**：
   - 方法：`SendMessage`
   - HTTP 头：`Authorization: Bearer <a2ab1...>`、`A2A-Version: 1.0`、`A2A-Extensions: urn:ai4j:a2a:cross-tenant-peer-bridge:v1`
   - 消息体：标准 A2A `TextPart` + `DataPart` 封装，包含 `sourceTenant`、`targetTenant`、`scope`、`recipientActorId`、`topic`、`correlationId` 与 `payload`。

### 2.3 全程不绕过 PostgreSQL RLS 的实现机制

入站端点 `receiveInbound(...)` 处理流程如下：

1. 验证 `Authorization: Bearer <a2ab1...>` 签名、过期时间、`src`/`dst`/`scp` 声明；
2. 对照本端 `CrossTenantA2ABridgePolicy` 核验路由规则、`allowedScopes`、`allowedTargetRecipients` 与 `inboundActorMap`；
3. 校验全部通过后，调用 **`TenantContext.callWithTenant(targetTenant, () -> peerInboxStore.send(sendReq))`** 开启一个**独立的目标租户事务**；
4. 该事务首条 SQL 执行 `SELECT set_config('app.tenant_id', targetTenant, true)`，在目标租户 `FORCE ROW LEVEL SECURITY` 保护下写入 `ai4j_harness_peer_inbox` 并仅向 `targetTenant` 推送 SSE `peer.message_received`。

全链路无任何跨租户 SQL 查询，也无任何跳过 RLS 的后门角色。

---

## 3. REST 接口与 RBAC 权限矩阵

以下接口同时挂载在 `/api/v1/harness/peers/*` 与 `${ai4j.harness.web.base-path:/api/harness}/peers/*`：

| HTTP 方法 | 路径 | 认证与 RBAC 动作 | 说明 |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/harness/peers/messages` | Bearer + `SEND_PEER_MESSAGE`（Worker 允许） | 同中心发送消息（支持可选 `Idempotency-Key`），触发 SSE `peer.message_received` |
| `GET` | `/api/v1/harness/peers/inbox` | Bearer + `READ_PEER_INBOX`（Worker 允许） | 按 `recipient` / `status` / `correlationId` / `includeExpired` / `cursor` / `limit` 分页读取收件箱 |
| `POST` | `/api/v1/harness/peers/messages/{id}/ack` | Bearer + `ACK_PEER_MESSAGE`（Worker 允许） | 确认签收消息（`UNREAD` → `ACKNOWLEDGED`） |
| `POST` | `/api/v1/harness/peers/messages/{id}/reply` | Bearer + `SEND_PEER_MESSAGE`（Worker 允许） | 回复消息（生成关联 `replyMessageId` 并推送 SSE） |
| `POST` | `/api/v1/harness/peers/a2a/outbound` | Bearer + `BRIDGE_CROSS_TENANT_A2A`（高风险：仅 `TENANT_ADMIN` / `WORK_OWNER`） | 按白名单签发短期 `a2ab1` 令牌并通过 A2A 1.0 向对端租户发信 |
| `POST` | `/api/v1/harness/peers/a2a/inbound` | `Authorization: Bearer <a2ab1...>` + 白名单策略 | 校验跨租户 A2A 令牌并隔离落库到目标租户 `PeerInbox` |

:::note 行动者访问范围校验
对于同中心 `inbox`、`ack`、`reply`，控制面除校验 RBAC 动作外，还会强制校验调用主体是否为消息对应的本人/本 Worker Actor，或在同一租户内具备 `MANAGE_TENANT_ROLES` 管理员权限，防止同租户内越权代读或代签收他人收件箱。
:::

---

## 4. 继续阅读

- 了解基础 A2A 客户端、服务端与 AgentCard 发现协议：[A2A 协议 (Agent-to-Agent)](/docs/agent/observability/a2a)
- 查看中心 PG `FORCE RLS` 与完整 `ai4j.harness.*` 配置：[Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)
- 查看认证与 RBAC 31 项动作完整权限矩阵：[认证插件矩阵与设备邀请码审批入网](/docs/extending/plugins/auth-plugins-and-node-enrollment)
