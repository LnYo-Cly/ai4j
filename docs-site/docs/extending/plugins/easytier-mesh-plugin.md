---
title: 外部托管 EasyTier 组网插件（ai4j-plugin-easytier）
description: 讲清纯 Java 8 外部托管模式插件 ai4j-plugin-easytier：零内嵌二进制设计、宿主机 easytier-core/easytier-cli 安装与环境变量配置、进程托管与退避重启、ai4j-cli Daemon 路由、Desktop GUI / OpenTUI 开关操作与排障指南。
tags: [concept, plugin, easytier, mesh, networking]
---

# 外部托管 EasyTier 组网插件（`ai4j-plugin-easytier`）

当分布在不同内网、家庭宽带或云主机的 AI4J Edge Worker 与 Harness Center 需要打通私网互联时，可通过 `ai4j-plugin-easytier` 在 AI4J Studio Desktop、OpenTUI 或 `ai4j-cli` 守护进程中一键启停 **EasyTier P2P Mesh 虚拟局域网**。

---

## 1. 外部托管原则（Zero-Native-Binary JAR）

`ai4j-plugin-easytier` 严格遵守 **Zero-Native-Binary** 工程红线：

- **Maven JAR 绝不打包任何 Linux / macOS / Windows 原生二进制文件**，保持轻量纯 Java 8（仅依赖 `ai4j-extension-api`、`jackson-databind`、`slf4j-api`，零 Spring 耦合），允许运维独立升级与安全审计宿主机二进制。
- 当宿主机未安装 `easytier-core` 时，插件**优雅降级为 `EasyTierState.UNAVAILABLE`**，绝不阻塞或导致 AI4J Studio / `ai4j-cli` 启动失败，并向 UI 返回明确安装指引。

Maven 坐标与 Cordis 元信息：

```xml
<dependency>
  <groupId>io.github.lnyo-cly</groupId>
  <artifactId>ai4j-plugin-easytier</artifactId>
</dependency>
```

- **Maven 坐标**：`io.github.lnyo-cly:ai4j-plugin-easytier:2.8.2-SNAPSHOT`（由 `ai4j-bom` 管理，且已内置集成于 `ai4j-cli`）
- **Cordis 扩展元信息（`EasyTierExtension`）**：
  - `id`：`"easytier"`
  - `capability`：`ExtensionCapability.TOOL`
  - `permission`：`"process:easytier"`
  - `configPrefix`：`"ai4j.extensions.easytier"`
  - 注册服务键：`easytier.config`、`easytier.runner`、`easytier.mesh`（`EasyTierMeshService`，停用或宿主关闭时经 `EffectScope` 与 `onStop()` 自动优雅终止子进程）

---

## 2. 宿主机安装 `easytier-core` 与 `easytier-cli`

从 EasyTier 官方 Release（`https://github.com/EasyTier/EasyTier/releases`）下载与你操作系统和 CPU 架构匹配的压缩包，将 **`easytier-core`** 与 **`easytier-cli`** 放入系统 `PATH`（Windows 下为 `easytier-core.exe` / `easytier-cli.exe`），或通过环境变量显式指定路径：

```bash
# 验证宿主机二进制可执行
easytier-core --version
easytier-cli --version

# 若未加入 PATH，可显式指定绝对路径
export AI4J_EASYTIER_CORE_BIN=/usr/local/bin/easytier-core
export AI4J_EASYTIER_CLI_BIN=/usr/local/bin/easytier-cli

# 推荐通过环境变量传递虚拟网络共享密钥（绝不写入 CLI 参数或配置文件）
export AI4J_EASYTIER_SECRET="replace-with-strong-mesh-secret"
```

---

## 3. 配置项与环境变量参考（`EasyTierConfig`）

`EasyTierConfig.fromEnv(...)` 支持以下环境变量与参数边界：

| 环境变量 | `EasyTierConfig` 字段 | 默认值 | 校验规则 / 说明 |
| :--- | :--- | :--- | :--- |
| `AI4J_EASYTIER_CORE_BIN` | `coreBinaryPath` | `PATH` 查找 `easytier-core` | 必须为存在且可执行文件，禁止 Shell 元字符 |
| `AI4J_EASYTIER_CLI_BIN` | `cliBinaryPath` | `PATH` 查找 `easytier-cli` | 缺失时 `easytier-core` 仍可运行，但状态降级为 `DEGRADED`（无 Peer 遥测） |
| `AI4J_EASYTIER_NETWORK_NAME` | `networkName` | `"ai4j-mesh"` | 正则 `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$` |
| `AI4J_EASYTIER_SECRET_ENV_REF` | `networkSecretEnvRef` | `"AI4J_EASYTIER_SECRET"` | 仅接收环境变量**名称**（`^[A-Za-z_][A-Za-z0-9_]{0,127}$`）；运行时仅通过子进程环境 `ET_NETWORK_SECRET` 注入，绝不进入命令行参数、日志或状态 JSON |
| `AI4J_EASYTIER_PEERS` | `peers` | `[]` | 逗号分隔 URI，允许协议：`tcp`、`udp`、`wg`、`ws`、`wss`、`quic`、`ring` |
| `AI4J_EASYTIER_IPV4` | `virtualIpv4` | `null`（自动传 `-d` DHCP） | 合法 IPv4 或 IPv4/CIDR（如 `10.144.144.10/24`） |
| `AI4J_EASYTIER_HOSTNAME` | `hostname` | `null` | 正则 `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$` |
| `AI4J_EASYTIER_RPC_PORTAL` | `rpcPortal` | `null` | `host:port` 格式（传给 `easytier-core --rpc-portal` 与 `easytier-cli -p`） |

调优参数与安全约束：

- `healthProbeTimeoutMs`：默认 `3000`（范围 `200..60000`）
- `restartBackoffInitialMs`：默认 `1000`（范围 `100..60000`）
- `restartBackoffMaxMs`：默认 `30000`（范围 `restartBackoffInitialMs..300000`）
- `maxRestartAttempts`：默认 `3`（范围 `0..20`，异常退出后按指数退避自动拉起，耗尽转入 `ERROR`）
- `stopTimeoutMs`：默认 `5000`（范围 `200..30000`，先 `destroy()` 优雅停机，超时后 `destroyForcibly()`）
- `extraArgs`：严格拦截 Shell 元字符，且**主动拒绝** `--network-secret`、`--network-secret=*` 与 `-s` 参数，防止密钥通过进程命令行泄漏。

---

## 4. `ai4j-cli` 守护进程 HTTP 路由与健康探针

`Ai4jHttpDaemonServer` 通过 `HarnessMeshRoutes` 暴露以下受守护进程 Bearer Token 保护的组网接口（同时兼容 `/api/mesh/*` 与 `/mesh/*`）：

| HTTP 方法 | 路径 | 说明 |
| :--- | :--- | :--- |
| `GET` | `/api/mesh/status` | 返回完整 `EasyTierStatus`（`state`、`installed`、`enabled`、`healthy`、`coreBinaryPath`、`cliBinaryPath`、`version`、`networkName`、`networkSecretEnvRef`、`secretConfigured`、`virtualIpv4`、`hostname`、`pid`、`restartCount`、`configuredPeers`、`peers`、`message`、`installGuidance`）及脱敏后的 `config` |
| `GET` | `/api/mesh/peers` | 返回当前 `state`、`installed`、`enabled` 及 `peers[]` 拓扑数组 |
| `POST` | `/api/mesh/toggle` | 启停或重新配置组网；支持 `{ "enabled": true\|false, "config": { ... } }`（省略 `enabled` 时翻转当前状态）。**若请求体包含明文 `networkSecret` 或 `secret` 字段，直接返回 HTTP `400`** |

健康探针与 Peer 拓扑采集由 `EasyTierMeshService` 调用 `easytier-cli [-p <rpcPortal>] -o json node` 与 `easytier-cli [-p <rpcPortal>] -o json peer` 完成，解析输出标准字段 `peerId`、`hostname`、`ipv4`、`cost`、`latencyMs`、`lossRate`、`rxBytes`、`txBytes`、`tunnelProto`、`natType`、`version`、`local`。

---

## 5. Desktop GUI 与 OpenTUI 开关操作

### 5.1 AI4J Studio Desktop GUI（`CenterMeshCard`）

在 **`Harness 控制面 → 中心运维`** 的登录前页面及 **`Fleet`** 子标签页顶部均挂载了 `CenterMeshCard`：

- 一键切换 **EasyTier 开关**（`role="switch"`）；
- 点击 **配置** 展开表单调整 `networkName`、`networkSecretEnvRef`（仅填环境变量名，显示 `Configured` / `Unset` 徽标）、`virtualIpv4` 与逗号分隔的 `peers`，点击 **应用并启用** 生效；
- 实时查看节点虚拟 IPv4、PID 与 Peer 拓扑卡片（延迟、丢包率、隧道协议、路由开销）。

### 5.2 OpenTUI（`/mesh` 斜杠命令）

在 `ai4j-tui` 输入框中直接执行：

```text
# 查看组网状态、虚拟 IPv4 与 Peer 拓扑（别名：/mesh info、/mesh peers）
/mesh
/mesh status

# 开启 EasyTier 组网（别名：/mesh start、/mesh enable）
/mesh on ai4j-mesh --peer tcp://public.easytier.top:11010 --ipv4 10.144.144.10/24 --secret-env AI4J_EASYTIER_SECRET

# 关闭 EasyTier 组网（别名：/mesh stop、/mesh disable）
/mesh off
```

在全屏双栏 `4:Fleet` 检查面板中也会同步展示当前的 `EasyTier Mesh` 状态与 Peer 列表。

---

## 6. 排障指南

| 状态 / 错误 | 常见根因 | 处理建议 |
| :--- | :--- | :--- |
| `UNAVAILABLE` | 宿主机未安装 `easytier-core`，或未加入 `PATH` / `AI4J_EASYTIER_CORE_BIN` 路径不可执行，或 `--version` 探针超时 | 安装 EasyTier 并将目录加入 `PATH`，或设置 `AI4J_EASYTIER_CORE_BIN` 与 `AI4J_EASYTIER_CLI_BIN` 后刷新状态 |
| `DEGRADED` | 1) `easytier-core` 已运行但缺少 `easytier-cli`；<br />2) `easytier-cli node/peer` 探针失败或超时；<br />3) 子进程异常退出，正在等待指数退避重启窗口 | 安装 `easytier-cli`；检查 `rpcPortal` 端口是否被防火墙或旧进程占用；查看 `status.message`（密钥已自动脱敏为 `[REDACTED]`） |
| `STARTING` | `easytier-core` 与 CLI 均正常，但已配置 `peers` 且尚无远端 Peer 连入且未分配到 `virtualIpv4` | 检查对端 Peer URI（如 `tcp://host:port`）、网络名 `networkName` 及 `AI4J_EASYTIER_SECRET` 是否两端一致 |
| `ERROR` | `ProcessBuilder.start()` 抛出 `IOException`（权限不足/非可执行文件），或子进程崩溃耗尽 `maxRestartAttempts` | Linux/macOS 检查 `chmod +x` 及 TUN 设备权限（Linux 可能需要 `CAP_NET_ADMIN` 或 root/tun 权限）；查看 `message` 中的 `exitCode` |
| HTTP `400 Bad Request` | `/api/mesh/toggle` 传入了明文 `networkSecret`/`secret`，或 `extraArgs` 含 `--network-secret`/`-s`/非法字符，或 CIDR/URI/超时参数越界 | 改用 `networkSecretEnvRef` 指向宿主机环境变量，并核对参数格式 |
| HTTP `401 Unauthorized` | 调用本地守护进程 `/api/mesh/*` 缺少或提供了错误的 `Authorization: Bearer <token>` | 从 `~/.ai4j/daemon.json` 获取当前守护进程 Token，或通过 Desktop / OpenTUI 面板操作 |

---

## 7. 继续阅读

- 查看 Desktop GUI 与 OpenTUI 分布式控制面完整操作：[AI4J Studio 分布式控制面运维手册](/docs/products/coding-agent/studio-distributed-ops)
- 查看中心节点接入与一次性邀请码审批流程：[认证插件矩阵与设备邀请码审批入网](/docs/extending/plugins/auth-plugins-and-node-enrollment)
