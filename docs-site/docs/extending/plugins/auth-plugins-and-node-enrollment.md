---
title: 认证插件矩阵与设备邀请码审批入网
description: 详述 ai4j-plugin-auth-local、ai4j-plugin-auth-satoken、ai4j-plugin-auth-oidc 三款纯 Java 8 认证插件、GET /api/auth/methods 动态登录描述符、RBAC 角色权限矩阵与 KernelGovernanceGuard 三大铁律，以及边缘节点一次性邀请码审批入网流程。
tags: [concept, plugin, auth, rbac, fleet]
---

# 认证插件矩阵与设备邀请码审批入网

Harness Center 将“身份认证”与“内核治理授权”解耦为标准 Cordis 微内核 SPI，业务团队可根据部署形态自由组合三款官方纯 Java 8 认证插件（零 Spring 耦合，经 `META-INF/services/io.github.lnyocly.ai4j.extension.Ai4jExtension` 自动发现），同时通过**一次性邀请码 + 人工审批**控制边缘执行节点接入。

---

## 1. 核心 SPI 与三款官方认证插件矩阵

核心接口位于 `io.github.lnyocly.ai4j.harness.auth`：

- `IdentityProvider`：`providerId()`、`capabilityManifest()`、`authenticate(AuthCredentials)`、`verifyToken(String)`、`revokeToken(String)`、`revokeSubjectSessions(tenantId, principalId, deviceId)`
- `DirectoryResolver`：`findPrincipal`、`findDepartment`、`listDepartments`、`listDepartmentMembers`
- `HarnessAuthorizer` + `KernelGovernanceGuard`：策略授权与不可绕过的内核治理铁律
- Cordis 服务键（`HarnessAuthServiceKeys`）：`harness.auth.identityProvider`、`harness.auth.directoryResolver`、`harness.auth.authorizer`、`harness.auth.capabilityManifest`

三款官方认证插件全部隶属 `io.github.lnyo-cly`（当前版本 `2.8.2-SNAPSHOT`，由 `ai4j-bom` 管理）：

| Maven Artifact | Extension ID & 类名 | `AuthMode` | 适用场景 | 核心依赖与令牌/会话机制 |
| :--- | :--- | :--- | :--- | :--- |
| `ai4j-plugin-auth-local` | `auth-local` / `LocalAuthExtension` | `LOCAL_SINGLE_OWNER` | 单机开发、单 Owner 私有部署 | 零额外三方依赖（仅 `ai4j-extension-api`、`ai4j-harness`、`slf4j-api`）；固定单租户（默认 `default`），生成 `loc_` 随机令牌（或静态令牌常量时间比对），Owner 持有 `[TENANT_ADMIN, WORK_OWNER]` |
| `ai4j-plugin-auth-satoken` | `auth-satoken` / `SaTokenAuthExtension` | `PASSWORD_TOKEN` | 多租户自建账号体系与设备级踢下线 | 集成 `cn.dev33:sa-token-core:1.44.0`；`loginId = tenantId + "\|" + principalId` 严格隔绝跨租户；`InMemorySaTokenAccountStore` 采用 16 字节随机盐 + `PBKDF2WithHmacSHA256`（10,000 次迭代）；支持 `issueNodeToken` / `revokeNodeToken` 与 `SaTokenDao` 扩展 |
| `ai4j-plugin-auth-oidc` | `auth-oidc` / `OidcAuthExtension` | `OIDC_SSO` | 企业 Keycloak / Auth0 / Okta / Azure AD / 自建 OIDC SSO | 纯 Java 8 零重型 JWT SDK 依赖；`OidcJwtVerifier` 支持 `RS256`（静态 JWKS / `jwksUri` / `discoveryUri`，5 分钟 TTL 缓存 + key-miss 强制刷新）与显式 `HS256`；严拒 `alg=none`、缺失/过期 `exp`、`iss`/`aud` 不匹配或缺少租户声明 |

:::important Spring Boot 装配机制说明
三款插件在各自 `ExtensionManifest` 中声明了元数据 `configPrefix`（分别为 `ai4j.extensions.auth.local`、`ai4j.extensions.auth.satoken`、`ai4j.extensions.auth.oidc`），但 **`ai4j-spring-boot-starter` 中没有为这三个前缀提供自动绑定的 `@ConfigurationProperties` 类**。
在 Spring Boot 应用中，请通过 Java Config 构造对应配置类（`LocalAuthConfig`、`SaTokenAuthConfig`、`OidcAuthConfig`）并将 `IdentityProvider` / `DirectoryResolver` 注册为 Spring Bean，或通过 `ExtensionRegistry` 的 `CONFIG_SERVICE_KEY`（`auth.local.config` / `auth.satoken.config` / `auth.oidc.config`）注入；`AiHarnessAutoConfiguration` 会自动发现 Spring Bean 或 `ExtensionRegistry` 中的认证服务。
:::

---

## 2. 各插件配置要点

### 2.1 `ai4j-plugin-auth-local`

配置类 `LocalAuthConfig` 主要字段与默认值：

- `tenantId`（默认 `"default"`）、`ownerPrincipalId`（默认 `"local-owner"`）、`ownerDisplayName`（默认 `"Local Owner"`）、`ownerEmail`（默认 `null`）
- `departmentId`（默认 `"local"`）、`departmentName`（默认 `"Local Workspace"`）
- `staticToken`（默认 `null`；若配置则开启固定令牌常量时间验证，`loginFields` 变为 `["token"]`）
- `extraPrincipals`、`extraDepartments`

### 2.2 `ai4j-plugin-auth-satoken`

配置类 `SaTokenAuthConfig` 主要字段与默认值：

- `loginType`（默认 `"ai4j-harness"`）、`tokenTimeoutSeconds`（默认 `86400`）、`activeTimeoutSeconds`（默认 `-1`）、`tokenStyle`（默认 `"random-64"`）
- `accountStore`（默认 `InMemorySaTokenAccountStore`，可替换为自定义 `SaTokenAccountStore`）
- `saTokenDao`（默认 `null`，可注入 Redis 等持久化 `SaTokenDao`）
- `departments`
- 会话吊销：`revokeToken` 同时记录 SHA-256 吊销哈希并调用 `stpLogic.logoutByTokenValue`；`revokeSubjectSessions(tenantId, principalId, deviceId)` 将匹配会话加入吊销集并执行 `stpLogic.kickout`（`deviceId` 为空时踢出该主体全部设备）。

### 2.3 `ai4j-plugin-auth-oidc`

配置类 `OidcAuthConfig` 主要字段与默认值：

- 签发与校验：`issuer`、`audience`、`discoveryUri`、`jwksUri`、`authorizationEndpoint`、`staticJwksJson`、`hs256Secret`、`jwksCacheTtlMillis`（默认 `300000`）、`clockSkewSeconds`（默认 `60`）
- Claims 映射默认值：`subjectClaim="sub"`、`tenantClaim="tenant_id"`、`defaultTenantId=null`（未配置时 JWT 若缺少租户声明将直接抛出 `AUTH_CROSS_TENANT_DENIED`）、`departmentIdClaim="department_id"`、`departmentNameClaim="department_name"`、`departmentPathClaim="department_path"`、`rolesClaim="roles"`、`displayNameClaim="name"`、`emailClaim="email"`、`roleMapping={}`
- 吊销机制：`revokeToken` 记录令牌 SHA-256 哈希；`revokeSubjectSessions` 写入 `subjectRevokedBeforeMs` 截断时间，拒绝缺失 `iat` 或 `iat` 早于截断点的所有旧 JWT。

---

## 3. 后端驱动的统一登录壳协议（`GET /api/auth/methods`）

AI4J Studio Desktop 与 OpenTUI **绝不硬编码任何认证厂商逻辑**。客户端连接中心后，先调用 `GET /api/auth/methods`（或回退 `GET ${ai4j.harness.web.base-path}/auth/methods`）拉取能力清单，再动态渲染登录表单：

```json
{
  "methods": [
    {
      "providerId": "auth-satoken",
      "displayName": "Sa-Token Multi-Tenant Auth",
      "authMode": "PASSWORD_TOKEN",
      "loginSupported": true,
      "logoutSupported": true,
      "tokenRevocationSupported": true,
      "directorySupported": true,
      "multiTenantSupported": true,
      "interactiveLoginUrl": null,
      "issuer": null,
      "loginFields": ["tenantId", "username", "password"],
      "metadata": {
        "loginType": "ai4j-harness"
      }
    }
  ],
  "multiTenant": true,
  "minEdgeProtocolVersion": 1,
  "currentEdgeProtocolVersion": 1
}
```

配套认证与目录端点：

- `POST /api/harness/auth/login`：提交凭据换取 `accessToken` 与 `principal`（经 `ZeroCredentialGuard.validateLoginPayload` 防误传模型/Git 密钥）
- `POST /api/harness/auth/logout`：吊销当前令牌，支持请求体 `{ "allDevices": true }` 或 `{ "deviceId": "..." }`
- `GET /api/harness/auth/me`：返回当前 `AuthPrincipal`
- `GET /api/harness/auth/directory/departments`：需要 `READ_DIRECTORY` 权限，返回租户部门列表

---

## 4. 多租户 RBAC 权限矩阵与 `KernelGovernanceGuard` 三大铁律

当数据库存在且启用多租户或 `mode=center` 时，`AiHarnessAutoConfiguration` 默认装配 `KernelGovernanceGuard.wrap(new JdbcRbacAuthorizer(...))`，角色映射存于启用 PostgreSQL `FORCE RLS` 的 **`ai4j_harness_tenant_roles`** 表（主键 `(tenant_id, principal_id, role_name)`）。

### 4.1 5 种角色（`TenantRole`）与 31 项动作（`AuthAction`）

| 角色 | 允许的动作范围 |
| :--- | :--- |
| `TENANT_ADMIN` | 全部 31 项动作（含 `MANAGE_TENANT_ROLES`、`MANAGE_AUTH_CONFIG`） |
| `WORK_OWNER` | 除租户管理员配置外的全部业务、节点治理、高风险审批、蒸馏/归档与跨租户 A2A 桥接动作 |
| `MEMBER` | 读写账本/目录/节点、创建与推进 Work/Task/Execution、Steer、记录 Fact/Decision/Escalation、同中心 PeerInbox 收发；**不可**执行高风险治理（`RESOLVE_DECISION`、`RESOLVE_ESCALATION`、`GRANT_REVIEW_CONSENT`、`COMPLETE_TASK`、`DISTILL_KNOWLEDGE`、`ARCHIVE_LEDGER`、`RESTORE_ARCHIVE`、`READ_ARCHIVES`、`BRIDGE_CROSS_TENANT_A2A`）、节点管理与租户管理 |
| `OBSERVER` | 仅只读：`READ_LEDGER`、`READ_DIRECTORY`、`READ_NODES`、`READ_PEER_INBOX` |
| `WORKER_NODE` | 仅执行侧白名单动作：`READ_LEDGER`、`READ_NODES`、`SUBMIT_TASK`、`CLAIM_EXECUTION`、`REPORT_EXECUTION_OUTCOME`、`RECORD_FACT`、`PROPOSE_DECISION`、`RAISE_ESCALATION`、`READ_PEER_INBOX`、`SEND_PEER_MESSAGE`、`ACK_PEER_MESSAGE` |

### 4.2 不可绕过的三大内核铁律（`KernelGovernanceGuard`）

无论接入哪种第三方 `HarnessAuthorizer` 实现，最外层均强制包裹 `KernelGovernanceGuard`：

1. **严禁跨租户访问**：校验 `principal.tenantId == targetTenantId` 且与当前线程 `TenantContext` 一致，否则抛出 HTTP `403` `AUTH_CROSS_TENANT_DENIED`。
2. **严禁自审自批**：对 `REVIEW_SUBMISSION`、`GRANT_REVIEW_CONSENT`、`COMPLETE_TASK` 标准化剥离主体前缀（`human:`、`owner:`、`agent:`、`worker:`、`user:`、`fleet-node:`、`fleet-worker:`）后比对提交人与审批人，一致即抛出 HTTP `403` `AUTH_SELF_REVIEW_DENIED`。
3. **Worker 节点最小权限硬围栏**：只要 `principal.nodeId != null` 或角色包含 `WORKER_NODE`（即便被错误授予管理员角色也无法绕过），一律禁止执行非 `workerNodeAllowed` 动作，且禁止操作其他 `targetNodeId`，违者抛出 HTTP `403` `AUTH_WORKER_PRIVILEGE_DENIED`。

---

## 5. 设备一次性邀请码审批入网（Edge Node Onboarding）

边缘执行节点（如开发机或专用 GPU Worker 运行 `ai4j-cli serve --fleet-center ...`）必须经由**一次性邀请码签发 → 节点注册入池 → 管理员人工审批签发节点令牌**三步入网。

所有节点记录持久化于受 `FORCE RLS` 保护的 `ai4j_harness_nodes` 表；**明文邀请码（`inv_...`）与明文节点令牌（`ntok_...`）仅在签发响应中返回一次**，数据库及幂等回执只保存 SHA-256 哈希（`invite_code_hash`、`credential_token_hash`）。

### 5.1 标准四步入网与生命周期流转

1. **管理员签发一次性邀请码**（需 `ISSUE_NODE_INVITE` + `Idempotency-Key`，默认 TTL 15 分钟）：
   ```bash
   curl -X POST "https://center.example.com/api/harness/nodes/invites" \
     -H "Authorization: Bearer ${ADMIN_TOKEN}" \
     -H "X-Ai4j-Tenant-Id: acme-prod" \
     -H "Idempotency-Key: idem-invite-gpu-01" \
     -H "Content-Type: application/json" \
     -d '{"preboundNodeId":"edge-gpu-01","ttlMillis":1800000}'
   # 返回一次性的 inviteCode（inv_...）；重复幂等请求不会再次回显明文 inviteCode
   ```

2. **边缘节点提交邀请码注册**（无需 Bearer 令牌，需 `X-Ai4j-Protocol-Version`，低于中心 `min-edge-protocol-version` 将返回 HTTP `426` `PROTOCOL_VERSION_UNSUPPORTED`）：
   ```bash
   curl -X POST "https://center.example.com/api/harness/nodes/enroll" \
     -H "X-Ai4j-Tenant-Id: acme-prod" \
     -H "X-Ai4j-Protocol-Version: 1" \
     -H "Content-Type: application/json" \
     -d '{
       "inviteCode": "inv_xxx",
       "nodeId": "edge-gpu-01",
       "displayName": "GPU Worker 01",
       "topology": "FLEET_EDGE",
       "maxConcurrentExecutions": 4,
       "tags": ["gpu", "linux"]
     }'
   # 原子消费邀请码，节点进入 PENDING_APPROVAL，中心广播 SSE fleet.node_enrolled
   ```

3. **Owner / Admin 审批节点并签发一次性节点令牌**（需 `APPROVE_NODE` + `Idempotency-Key`）：
   ```bash
   curl -X POST "https://center.example.com/api/harness/nodes/edge-gpu-01/approve" \
     -H "Authorization: Bearer ${ADMIN_TOKEN}" \
     -H "X-Ai4j-Tenant-Id: acme-prod" \
     -H "Idempotency-Key: idem-approve-gpu-01"
   # 返回一次性的 credentialToken（ntok_...），节点进入 ACTIVE，中心广播 SSE fleet.node_approved
   ```
   也可以直接在 AI4J Studio Desktop 的 **`Harness 控制面 → 中心运维 → Fleet`**（`CenterFleetTab`）或 OpenTUI 全屏双栏 `4:Fleet` 中按 `y` 一键审批并复制一次性令牌。

4. **边缘节点携带令牌接入中心开始认领执行**：
   ```bash
   export AI4J_FLEET_TOKEN="ntok_xxx"
   ai4j-cli serve \
     --fleet-center https://center.example.com/api/harness \
     --fleet-token "${AI4J_FLEET_TOKEN}" \
     --fleet-node-id edge-gpu-01 \
     --fleet-tags gpu,linux \
     --fleet-poll-ms 3000 \
     --fleet-worktree=true
   ```
   对应环境变量：`AI4J_FLEET_CENTER`、`AI4J_FLEET_TOKEN`、`AI4J_FLEET_NODE_ID`、`AI4J_FLEET_TAGS`。

### 5.2 节点排水（Drain）与立即吊销（Revoke）

- **平滑排水**：`POST /api/harness/nodes/{nodeId}/drain`（`DRAIN_NODE`）将节点置为 `DRAINING`，中心拒绝新 `/edge/claim`（`NODE_DRAINING`），仍允许进行中的 `/edge/heartbeat` 与 `/edge/outcome` 收尾，并广播 `fleet.node_draining`。
- **强制吊销**：`POST /api/harness/nodes/{nodeId}/revoke`（`REVOKE_NODE`）清空 `credential_token_hash`、节点进入 `REVOKED`，后续请求立即被拒（`AUTH_TOKEN_REVOKED`），并广播 `fleet.node_revoked`。

---

## 6. 继续阅读

- 接入企业通讯录只读镜像与离职自动吊销：[企业组织通讯录只读镜像插件（ai4j-plugin-auth-directory）](/docs/extending/plugins/auth-directory-plugin)
- 使用桌面端与终端控制面管理审批与节点：[AI4J Studio 分布式控制面运维手册](/docs/products/coding-agent/studio-distributed-ops)
- 查看中心 PG `FORCE RLS` 与完整部署指南：[Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)
