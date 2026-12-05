---
title: 企业组织通讯录只读镜像插件（ai4j-plugin-auth-directory）
description: 介绍纯 Java 8 模块 ai4j-plugin-auth-directory：飞书 contact/v3、钉钉 topapi/v2、企业微信 simplelist/list_id 只读镜像适配器、五大工程原则、PG FORCE RLS 镜像表与 TTL 缓存、匿名降级以及离职自动软禁用与会话吊销。
tags: [concept, plugin, directory, feishu, dingtalk, wecom]
---

# 企业组织通讯录只读镜像插件（`ai4j-plugin-auth-directory`）

`ai4j-plugin-auth-directory` 是独立的纯 Java 8 官方插件模块，专为 Harness Center 提供**企业组织架构与成员的只读本地镜像**，与 `ai4j-plugin-channel`（IM 机器人收发）及 `ai4j-ambient` 完全解耦，零 Spring 传递依赖。

---

## 1. 模块定位、Maven 坐标与依赖边界

```xml
<dependency>
  <groupId>io.github.lnyo-cly</groupId>
  <artifactId>ai4j-plugin-auth-directory</artifactId>
</dependency>
```

- **Maven 坐标**：`io.github.lnyo-cly:ai4j-plugin-auth-directory:2.8.2-SNAPSHOT`（由 `ai4j-bom` 管理）
- **最小编译依赖**：仅依赖 `ai4j-extension-api`、`ai4j-harness`、`com.squareup.okhttp3:okhttp`、`com.fasterxml.jackson.core:jackson-databind` 与 `org.slf4j:slf4j-api`。
- **Cordis 扩展元信息（`AuthDirectoryExtension`）**：
  - `id`：`"auth-directory"`
  - `capability`：`ExtensionCapability.DIRECTORY`
  - `permission`：`"network:directory"`
  - `configPrefix`：`"ai4j.extensions.auth.directory"`（纯 Java Config，通过 `DirectorySyncConfig` 或 `AuthDirectoryExtension.CONFIG_SERVICE_KEY` 装配，不强依赖 Spring `@ConfigurationProperties`）
  - 注册服务键：`auth.directory.config`、`auth.directory.cacheStore`、`auth.directory.syncService`、`HarnessAuthServiceKeys.DIRECTORY_RESOLVER`（实现类 `CachedDirectorySyncService`，`RESOLVER_ID = "auth-directory-cached"`）

---

## 2. 五大工程原则（代码级强约束）

1. **严格只读镜像（零回写）**：外部拉取 SPI `EnterpriseDirectoryClient` 仅暴露 `fetchSnapshot(TenantDirectoryConfig)`，不包含任何写入、修改或删除企业 HR 组织数据的接口。
2. **热路径零外部 HTTP + 故障保留旧快照**：`CachedDirectorySyncService` 的所有 `DirectoryResolver` 读方法全部从本地 `DirectoryCacheStore` 命中，绝不在控制面请求热路径同步穿透厂商 OpenAPI；异步拉取遇到 HTTP 429 或网络抖动时先拉后换，保留最后一份健康快照不污染在线服务。
3. **严格多租户硬隔离**：每个租户独立配置 `TenantDirectoryConfig`、独立 `TenantAccessTokenCache`（按标准化 `tenantId` + `tokenScopeFingerprint` 隔离加锁）、独立内存分片或 PostgreSQL `FORCE RLS` 镜像表；`JdbcDirectoryCacheStore.clearAll()` 显式抛出 `UnsupportedOperationException`，强制使用 `clearTenant(tenantId)`。
4. **最小 PII、密钥脱敏与匿名优雅降级**：仅抽取主体 ID、显示名与部门层级（`includeOptionalEmail` 默认 `false`，绝不落库手机号或身份证号）；凭证走惰性 `SecretSupplier` / `appSecretEnvRef`，`DirectoryHttpTransport.sanitizeUrl` 与 `sanitizeErrorText` 自动抹除 `appsecret`、`app_secret`、`corpsecret`、`access_token`、`tenant_access_token`、`secret`、`token`；原生支持企业微信 `simplelist` 隐私收紧后的匿名降级。
5. **离职软禁用 + 立即吊销活跃会话 + 保留历史审计**：同步发现成员已不在新快照中时，不物理删行，而是将其软标记为 `DirectoryMemberStatus.DISABLED`（写入 `disabled_at`），并立即触发 `DirectoryOffboardingListener` 回调 `IdentityProvider.revokeSubjectSessions(tenantId, principalId, null)` 踢出全部设备，同时通过 `findPrincipalIncludingDisabled` 保留历史审计归属查询。

---

## 3. 三大企业平台适配器与真实接口清单

| 平台 | `DirectoryProviderType` | 默认 `apiBaseUrl` / 默认根部门 | 鉴权与拉取端点（实装核实） | 限流与 Token 刷新重试码 |
| :--- | :--- | :--- | :--- | :--- |
| **飞书（Feishu）** | `FEISHU` | `https://open.feishu.cn` / `"0"` | 令牌：`POST /open-apis/auth/v3/tenant_access_token/internal`<br />部门：`GET /open-apis/contact/v3/departments/{rootDepartmentId}/children?department_id_type=open_department_id&fetch_child=true&page_size=50`<br />成员：`GET /open-apis/contact/v3/users/find_by_department?department_id={id}&department_id_type=open_department_id&user_id_type=open_id&page_size=50`（主体 ID 优先级：`open_id` > `union_id` > `user_id`） | 限流：`99991400`<br />Token 失效重试：`99991663`、`99991664`、`99991668` |
| **钉钉（DingTalk）** | `DINGTALK` | `https://oapi.dingtalk.com` / `"1"`（数字 ID） | 令牌：`GET /gettoken?appkey={appId}&appsecret={secret}`<br />部门（BFS 遍历）：`POST /topapi/v2/department/listsub?access_token={token}`<br />成员：`POST /topapi/v2/user/listsimple?access_token={token}`（`size: 100`，仅抽取 `userid`、`name`、`dept_id_list`） | 限流：`errcode == 88` 且 `sub_code` ∈ `{90006, 90018, 90002}`<br />Token 失效重试：`40014`、`42001`、`41001` |
| **企业微信（WeCom）** | `WECOM` | `https://qyapi.weixin.qq.com` / `"1"` | 令牌：`GET /cgi-bin/gettoken?corpid={corpId}&corpsecret={secret}`<br />部门：`GET /cgi-bin/department/simplelist?access_token={token}[&id={rootDeptId}]`<br />成员主路径：`GET /cgi-bin/user/simplelist?access_token={token}&department_id={rootDeptId}&fetch_child=1`<br />隐私降级回退：`POST /cgi-bin/user/list_id?access_token={token}`（`limit: 1000`） | 限流：`errcode == 45009`<br />Token 失效重试：`40014`、`42001`、`40001` |

### 企业微信匿名降级与 `user/list_id` 自动回退

受企业微信隐私策略影响，应用可能无法获取明文部门名称或成员姓名：

- 当 `department/simplelist` 未返回明文 `name` 时，`DepartmentInfo.name` 自动回退为 `departmentId` 并标记 `attributes["name_degraded"] = true`。
- 当 `user/simplelist` 未返回明文 `name`，或返回隐私受限错误码 **`48002` / `48009` / `60011` / `60020`** 时（`weComUseListIdFallback` 默认 `true`），适配器自动降级调用 `POST /cgi-bin/user/list_id` 拉取 `dept_user` 关系，将 `displayName` 回退为 `principalId`（`userid`）并标记 `attributes["name_degraded"] = true`，保障组织树与离职状态同步不中断。

---

## 4. 存储后端：内存 TTL 缓存 vs PostgreSQL `FORCE RLS` 镜像表

`DirectoryCacheStore` 提供两种官方实现：

1. **`InMemoryDirectoryCacheStore`**：按 `tenantId` 严格分片的内存镜像，适合单节点中心或测试环境。
2. **`JdbcDirectoryCacheStore`**：面向多实例生产中心，持久化至两张受 PostgreSQL `ENABLE + FORCE ROW LEVEL SECURITY` 保护的镜像表（策略同样校验 `tenant_id = NULLIF(current_setting('app.tenant_id', true), '')`）：
   - `ai4j_harness_directory_depts`：主键 `(tenant_id, department_id)`，索引 `idx_ai4j_harness_dir_depts_parent (tenant_id, parent_department_id)`，列含 `name`、`parent_department_id`、`path`、`attributes_json`、`synced_at`。
   - `ai4j_harness_directory_members`：主键 `(tenant_id, principal_id)`，索引 `idx_ai4j_harness_dir_members_status (tenant_id, status)` 与 `idx_ai4j_harness_dir_members_dept (tenant_id, department_id, status)`，列含 `display_name`、`email`、`department_id`、`department_path`、`department_ids_json`、`auth_provider`、`external_id_type`、`external_id`、`status`（`ACTIVE` / `DISABLED`）、`synced_at`、`disabled_at`、`attributes_json`。

---

## 5. Java 装配示例与离职自动吊销接线

```java
DirectorySyncConfig syncConfig = DirectorySyncConfig.builder()
        .autoStartScheduler(true)           // 启动后台守护线程 ai4j-auth-directory-sync
        .schedulerTickSeconds(30L)          // 默认 30s 检查一次到期租户
        .connectTimeoutMs(5000)             // 默认 5000ms
        .readTimeoutMs(15000)               // 默认 15000ms
        .tenant(TenantDirectoryConfig.builder()
                .tenantId("acme-feishu")
                .providerType(DirectoryProviderType.FEISHU)
                .appIdOrCorpId("cli_a1b2c3d4")
                .appSecretEnvRef("ACME_FEISHU_APP_SECRET") // 仅传环境变量名，绝不写死明文
                .rootDepartmentId("0")
                .syncIntervalSeconds(300L)  // 默认 300s
                .cacheTtlSeconds(900L)      // 默认 900s
                .includeOptionalEmail(false)
                .maxPages(500)
                .maxRetries(3)
                .initialBackoffMs(200L)
                .tokenRefreshLeadSeconds(300L)
                .build())
        .tenant(TenantDirectoryConfig.builder()
                .tenantId("beta-wecom")
                .providerType(DirectoryProviderType.WECOM)
                .appIdOrCorpId("ww1234567890")
                .appSecretEnvRef("BETA_WECOM_CORP_SECRET")
                .weComUseListIdFallback(true) // 默认 true
                .build())
        .build();

DirectoryCacheStore cacheStore = new JdbcDirectoryCacheStore(dataSource, HarnessSqlDialect.POSTGRESQL, true);
CachedDirectorySyncService directoryService = new CachedDirectorySyncService(syncConfig, cacheStore);

// 绑定离职自动吊销：成员从企业通讯录移除或离职时，立即吊销其在认证插件中的所有活跃会话
directoryService.addOffboardingListener(
        DirectoryOffboardingListener.forIdentityProvider(identityProvider));
```

当通过 Cordis `ExtensionRegistry` 启用 `auth-directory` 时，`AuthDirectoryExtension.apply(...)` 会自动通过 `context.inject(HarnessAuthServiceKeys.IDENTITY_PROVIDER, ...)` 绑定同一上下文内已注册的 `IdentityProvider`，无需手工维护监听器生命周期；插件停用时 `EffectScope` 自动移除监听并关闭调度线程。

---

## 6. 全离线测试覆盖

模块自带基于 `OkHttp MockWebServer` 与 H2/PG RLS 的全离线回归套件，不依赖任何真实企业账号或公网凭据即可确定性验证：

- 飞书 / 钉钉 / 企微多页游标分页与根部门 BFS 遍历；
- HTTP 429 与厂商限流码指数退避重试及 Token 过期自动刷新重放；
- 厂商故障时保留上一次健康缓存快照；
- 企微 `simplelist` 缺名与 `48002`/`60020` 自动回退 `user/list_id` 匿名降级；
- 离职软禁用 `DISABLED`、历史审计可读与 `revokeSubjectSessions` 跨设备立即吊销；
- PostgreSQL `FORCE RLS` 双镜像表多租户隔离验证。

---

## 7. 继续阅读

- 查看三款官方认证插件与 RBAC 矩阵：[认证插件矩阵与设备邀请码审批入网](/docs/extending/plugins/auth-plugins-and-node-enrollment)
- 查看中心 PG `FORCE RLS` 与 13 表清单：[Harness Center PostgreSQL 强多租户架构与部署指南](/docs/agent/harness-center-postgresql-deployment)
