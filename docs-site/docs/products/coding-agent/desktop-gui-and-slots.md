---
sidebar_position: 4
title: Desktop 工作台、DockKit 与 GUI 积木插槽
description: 全面介绍 AI4J Desktop 三栏 AppFrame（左导航 / 中主区 / 右 DockKit）、全局命令面板、Chat UX 交互细节、Owner Governance 治理视图、统一设置中心、Composer 3 层上下文栈，以及插件如何像积木一样动态新增或改写 GUI 与 TUI 界面。
tags: [concept, desktop, gui, plugins, slots]
---

# Desktop 工作台、DockKit 与 GUI 积木插槽

`ai4j-desktop` 与 `ai4j-tui` 共享同一个单 JVM 多工作区守护进程（`ai4j-cli serve` / `ai4j-cli desktop`）。桌面端参考 DeepSeek Harness 的极简克制美学与 **“Everything is a Plugin”** 积木化思路，采用 **三栏 AppFrame** 与 **5 原语 UI 插槽引擎**。

---

## 1. 三栏 AppFrame 交互架构

| 区域 | 职责与交互 | 设计原则 |
| :--- | :--- | :--- |
| **左侧边栏** | 品牌栏、`+ 新会话`、全局主导航（`会话` / `Harness 控制面` / `插件` / `模型` + 插件注册入口）、工作区与会话树（默认收起至 5 条 + 展开）、底部固定 `设置` 与主题切换。 | 全局控制面与对话页平级切换，绝不向对话头部堆叠重型表单。 |
| **中间核心区** | 轻量状态头（当前预设 + 智能体/后台任务计数 + 导出 Markdown + `Ctrl K` 键帽入口 + 右侧栏开关）、视图 Tab（`对话` / `轨迹` / `统计` + 插件视图）、左侧极简对话小地图（`ConversationMinimap`）、居中阅读流与底部浮层输入卡片。 | 过程折叠保持低噪阅读体验；Trajectory 提供 **5 泳道时间轴**（输入 / 上下文 / 青蓝思考 / 紫回复 / 工具）、TTFT、`请求 #N` 与 Forked-Prefix `compact-checkpoint` 检查。 |
| **右侧 DockKit** | 可拖拽调宽的按会话停靠区，内置 `文件`（工作区目录树 + 已修改文件审阅清单）、`预览 (Preview)`（实时 Web `http://127.0.0.1:PORT` 与工作区 `.html` / `da report` 离线报告预览 + 源码 / Diff / `exit_plan_mode` 计划书 / `present` 交付卡片）、`任务`（基于窄栏自适应 `<GroupedTable />` 的后台异步 Shell 分组日志与终止）、`智能体`（`MultiAgentDrawer` 只读观察：`SubAgent / Team / Worker` 三栏分类、状态筛选、搜索与「在对话中跟进」），以及**所有插件注册的自定义 Tab**。 | 看文件、审计划、预览本地页面或报告、盯后台命令与智能体编队时，不打断主对话流；Dock 标签栏与内容区均带纯 CSS `scroll-fade` 边缘渐隐遮罩。 |

### 1.1 纯三栏受控 ADE 与多面板工作台（`PaneManager`）

在三栏 AppFrame 基础上，中间主区由 **`PaneManager`** 统一承接多标签页与左右分屏（`SplitPaneLayout`，默认分屏比例 `0.56`，可拖拽范围 `0.32`–`0.72` 并持久化到 `localStorage`），实现纯三栏受控 ADE（Agentic Development Environment）工作流：

- **按面板独立订阅隔离（`IsolatedPaneHost`）**：每个非对话面板仅订阅自身 `paneId` 在 `PaneStore` 中的增量状态（`usePaneState(store, pane.id)`），单一面板高频流式刷新时，相邻面板零重渲染。
- **按需懒加载受控 ADE 面板**：核心非首屏 ADE 面板均通过 `React.lazy` 代码拆分按需加载，不拖慢首屏启动：
  - **交付包（`DeliverablePackPane`）**：集中查看交付物与离线 HTML 导出，HTML 预览采用零脚本只读沙箱（`sandbox=""`），支持签发 `DeliveryCertificateRecord` 并直接触发纯离线审计验签（`POST /harness/audit/verify`）；
  - **文档同步与冲突合并（`DocSyncConflictPane`）**：执行双向 Markdown 同步（`Materialize` / `Sync` / `Dry run`）、感知 `.git/index.lock` 自动暂停态、在 `Base / Local / Center` 三方视图中解决文档冲突（`resolve` / `discard_local` / `overwrite_center`），并一键导出或导入脱敏开源公开账本（`.harness-public/`）；
  - **节点与实例拓扑（`FleetTopologyPane`）**：展示实时节点与运行实例槽位占用（`acp` / `ai4j-sdk` / `a2a`）、四维收据切片（`Accepted` / `Durable` / `Projected` / `Verified`）及单屏运行实例注册与配对令牌生成；
  - **24/7 值守护栏与授权（`DutyGovernancePane`）**：集中展示今日运行次数/Token/费用、静默时段状态、全局一键紧急暂停/恢复开关、按计划熔断器重置、预算上限编辑、活动委托令牌（`DelegatedExecutionToken`）撤销与嵌入式 SQLite 存储状态。

---

## 2. 全局命令面板、快捷键与高频 Chat UX

### 全局命令面板（`Ctrl/⌘ + K`）

在桌面端任意视图按下 `Ctrl/⌘ + K` 即可唤出全局模糊搜索命令面板，无需切回输入框即可完成跨页面调度：

- **Quick Actions（快捷操作）**：新建会话、`/compact` 压缩上下文、`/undo` 回退、**打开实时预览**（等价于 `/preview`）、导出对话为 Markdown、切换浅/深色主题、折叠/展开左侧边栏、开关右侧 DockKit（`Ctrl/⌘ + B`）、打开快捷键速查表。
- **Page Navigation（页面导航）**：直达 `对话`、`轨迹`、`统计`、`Harness 控制面`、`插件`、`模型` 与 `设置`。
- **Mode Presets（预设模式切换）**：在 **`Standard` / `Harness` / `PTC` / `Minimal` / `Creator`** 五大预设之间一键切换（`/plan` 不是独立模式，而是轻量级 KV 缓存稳定的斜杠覆盖层）。
- **Recent Sessions（最近会话）**：按标题或工作区模糊检索并秒级切回历史会话。

### 快捷键速查表与流式中断

- **`Ctrl/⌘ + /` 或 `?`**（非输入焦点时）：打开 **Keyboard Shortcuts Cheat-Sheet** 速查弹窗，集中列出全部桌面端快捷键，不污染对话流。
- **双击 `Esc`**：在模型流式输出或长工具执行期间，连续按两次 `Esc` 立即安全中断当前流式回合（防止单次误触）。
- **`Ctrl/⌘ + B`**：快速折叠/展开右侧 DockKit。

### 对话流与输入体验（Chat UX）

- **智能自动滚屏（Smart Auto-Scroll）**：流式输出时默认跟随底部；一旦用户手动向上滚动阅读历史，自动暂停贴底并在右下角浮现 **`↓ 回到底部`** 胶囊按钮，点击即刻回到最新输出并恢复跟随。
- **消息级悬停操作（Per-Message Hover Actions）**：
  - **User 消息**：支持一键 **Copy**（复制原文）与 **Edit & Resend**（编辑并从该节点重新发送）。
  - **Assistant 消息**：支持一键 **Copy Markdown**（复制原始 Markdown）与 **Regenerate**（基于相同上下文重新生成）。
- **Composer 历史与补全**：输入框支持 **`↑` / `↓`** 翻阅本会话 Prompt 历史，支持 **`/`** 斜杠命令实时补全与 **`@`** 工作区文件引用自动补全。
- **一键导出 Markdown**：通过输入 **`/export`**、点击会话顶部 **Export** 按钮或在 `Ctrl/⌘ + K` 命令面板触发，可将当前完整对话导出为结构化 `.md` 文档。
- **现代 AI 排版与交互原语**：
  - **Inline Citation & Sources**：支持行内引用胶囊（`[1]`、`[1, 2]`）悬停预览卡片与回合底部可折叠 `来源 (N)` 来源栏；
  - **Shimmer / Scroll-Fade / Kbd / Marker**：推理、工具执行与上下文压缩态采用低噪 `Shimmer` 流光文案；滚动容器具备纯 CSS `mask-image` 边缘渐隐；全站统一立体 `<Kbd>` 键帽与 `<Marker>` 荧光高亮（支持 Markdown `==重点==` 语法与命令面板/侧边栏搜索命中高亮）；
  - **增强 Markdown 表格**：圆角卡片表头 + 悬停右上角 `⋮` 表格选项菜单，支持一键 **复制为 Markdown**、**复制为 CSV** 与 **展开全宽视图**。
- **强刷草稿与滚动位置恢复（`WorkbenchPersistenceStore`）**：按 `workspacePath::sessionId` 维度自动持久化未发送草稿（`ai4j:workbench:drafts:v1`，最多保留 80 个作用域、单条上限 120,000 字符）与阅读滚动状态（`ai4j:workbench:scroll:v1`，双写 `localStorage` 与 `sessionStorage` 兜底），在硬刷新页面或切回历史会话后无损恢复草稿与阅读位置。
- **长对话虚拟化渲染（`chatVirtualization`）**：当单会话回合数超过 `40`（`VIRTUALIZATION_TURN_THRESHOLD`）时自动启用窗口化渲染（默认 `640px` 上下 overscan，贴底时至少保留末尾 `14` 个回合挂载），避免长会话 DOM 膨胀，并支持 `ConversationMinimap` 估算偏移精准跳转。

---

## 3. Composer 3 层上下文栈与 Plan / Queue / Steer

输入卡片上方严格按三层上下文栈堆叠（有内容才出现，无内容零占位）：

1. **Todo 清单条**：当前会话的 `todo_write` 整表进度。
2. **Active Goal 条**：长期目标锚点，支持行内编辑、暂停/恢复与清除。
3. **Queued Prompts 队列条**：当模型运行中继续输入消息时，可在 **排队（Queue）** 与 **中途纠偏（Steer）** 间切换；排队消息会在当前回合结束后自动顺次执行。

**Plan 覆盖层（不是独立预设模式）**：
- 通过 `/plan`、`/plan <任务>` 或输入框左下角 `+` 菜单开启；未开启时工具栏零占位。
- 开启后在预设选择器右侧出现蓝色 **`计划 ×`** 胶囊并切换输入框占位提示；点击即可 `/plan off` 退出。
- 模型调用 `exit_plan_mode(plan=...)` 时，完整 Markdown 计划会**自动在右侧 DockKit 的「预览」Tab 展开**，并弹出审批条供你选择「批准执行」或「继续规划（带反馈）」。

### 直连执行（Direct）与 1 步受控任务（Governed Work）

Composer 内置 **`ExecutionModeToggle`**，用于在两种执行方式间按需切换：

- **直连执行（`Direct`）**：直接向当前会话 / ACP 运行时发送对话输入，零额外确认步骤，适合快速问答、探索分析与小步改动。
- **受控任务（`Governed Work`）**：面向长程可审计交付，采用严格 **最多 1 步确认** 的冻结契约流（`GovernedContractConfirmBar`）——首次发送时仅将草稿暂存为包含目标与作用域标签的冻结契约确认条（编辑草稿时自动重新暂存），点击「确认并启动」或再次发送即刻创建受控 Work 并启动执行，全程无需填写重型工单表单。

---

## 4. 二级控制面与观察视图升级

除主对话流外，Desktop 各二级视图均面向真实长程开发与 Owner 治理场景进行了交互增强：

| 视图 | 核心能力与近期升级 |
| :--- | :--- |
| **`HarnessView`（多项目作用域 + `<GroupedTable />`）** | 严格遵循 **只读审计 + Owner 治理** 分工模型：页头内置 **项目作用域切换器**（明确区分当前工作区项目账本与 `默认工作区` 轻量对话态，支持控制面内一键切换项目），子标签明确区分项目级账本与 **`执行资源 · 全局`**；左侧任务账本采用 Linear 风格可折叠 **`<GroupedTable />`**（按 `待签核 → 受阻 → 执行中 → 等待中 → 已规划 → 已完成` 分组）；顶部汇总待处理 **Owner Action Inbox**；任务详情提供 5 阶段生命周期轨道（`规划 → 执行 → 提交 → 评审 → 完成`）。**不提供手工建单表单**。 |
| **`ModelsView`（`<DataGrid />` 横评表）** | 采用 Attio 风格 **`<DataGrid />`**（固定 `模型 ID` 首列 + 能力标签胶囊 + 上下文窗口 + 底部汇总行），内置关键词筛选与能力过滤条（`全部 / 推理 / 多模态 / ≥128K`），自动同步网关 `/v1/models` 上下文窗口与动态推理档位。 |
| **`PluginsView`** | 支持跨 **已安装插件**、**插件市场（Marketplace）** 与 **MCP Servers** 的实时搜索与即时启停管理；内置 **MCP 快捷预设胶囊（`da mcp` / `do-anything`）**，一键快速填充并接入常用 MCP 服务。 |
| **`SettingsView`** | 支持跨分区实时搜索、字段修改后按 **`Enter` 即时保存**，并采用工作区安全的全新字段绑定（切换工作区时自动刷新绑定值，杜绝跨工作区脏写）。 |
| **`MultiAgentDrawer`（只读观察对齐）** | 与 `HarnessView` Owner Governance 原则保持一致，提供纯只读多智能体观察视图：**三大独立分类**（`SubAgent` / `Team` / `Worker`）、状态筛选（`全部` / `运行中` / `已完成` / `失败`）、关键字搜索、可展开执行详情，以及一键 **`在对话中跟进`**（**不提供**手工派发 Worker 表单，编排与派发由 Agent 主导）。 |
| **`RightDockPanel`（`预览 (Preview)` Tab）** | 支持实时 Web 服务（`http://127.0.0.1:PORT`）与工作区 `.html` 文件（含 `da report` 生成的离线 HTML 报告）内嵌预览；提供视口宽度切换（`自适应` / `1280` / `860` / `390`）、刷新重载与新窗口打开；对话中的 `.html` 交付物支持一键 **`在预览中打开`**，也可通过 **`/preview`** 或 **`Ctrl/⌘ + K` → `打开实时预览`** 随时唤起。 |
| **`RightDockPanel`（Modified Files & Jobs）** | 文件变动列表提供交互式 **Reviewed（`✓`）勾选清单**、总计 **`+added / -removed`** 变更行数摘要与一键 **Copy Path**；后台任务列表升级为窄栏自适应 **`<GroupedTable />`**（按 `运行中 / 异常 / 已完成` 分组）。 |
| **`StatsView`（8 维预算 + `<DataGrid />` 水位表）** | 内置 **Context Window 可视化进度条** 与 8 维上下文预算拆解；近期多会话上下文水位升级为 Attio 风格 **`<DataGrid />`**（固定首列 + 搜索高亮 + 工作区/模型标签 + 底部 Token 合计与均占汇总），支持一键 **`/compact`** 与 **Jump to Trajectory**。 |
| **`TrajectoryView`（5 泳道检查器）** | 提供 **输入 / 上下文 / 思考（青蓝）/ 回复（紫）/ 工具** 5 泳道时间轴与紧贴聚焦高亮，支持 **`↑` / `↓`** 键盘高速浏览每条执行事件并一键 **Copy Raw JSON**。 |

> **前端首屏体积预算（First-Paint Bundle Budget）**：Desktop 构建启用了 **Vite Vendor Chunk Splitting** 与非首屏视图 / ADE 面板的 `React.lazy` 懒加载，并在 CI（`studio-ci.yml`）中强制门控主入口 chunk（`dist/assets/index-*.js`）不得超过 **`<= 680 kB` raw / `<= 210 kB` gzip**，确保冷启动加载轻量与静态资源缓存高命中率。

---

## 5. 统一设置中心（Schema 驱动 + `whileServed` 插件配置）

点击左下角 **设置**（或输入 `/settings` / 在 `Ctrl/⌘ + K` 中搜索设置）进入由后端 `RuntimeSettingsStore`（`~/.ai4j/settings.json`）托管的设置中心，带单调 `revision` 并发版本：

- **通用与界面**：主题、对话过程折叠密度（`concise` / `standard` / `detailed` / `expanded`）、阅读栏宽度比例、是否默认展开右侧 Dock。
- **Agent 与上下文**：默认预设、`ToolResultPruner` 自动裁剪阈值（默认超过 `8192` 字符保头 `4096` + 保尾 `1024` 并落盘 `.ai4j/spill/`）、自动压缩阈值。
- **Harness 治理与关单**：`standard`（默认，无需强制人工签名）与 `strict`（强制内容钉扎签名）一键切换，以及自动派发独立 `closeout-reviewer`。
- **联网与搜索源**：配置原生优先策略（`auto` / `native` / `client` / `off`）、客户端搜索引擎（`tavily` / `searxng` / `brave` / `duckduckgo` / `custom`）及抓取源（`builtin` / `jina` / `tavily`）。
- **动态插件配置页**：任意启用中的插件只要在 `ai4j-plugin.json` 声明 `settingsSchema`，其配置页即自动出现在设置中心左侧；停用或卸载后自动消失。

---

## 6. 插件如何像积木一样扩展 / 改写 GUI（`UiSlotRegistry`）

`ai4j-desktop` 内置 `UiSlotRegistry`，提供与 DeepSeek Harness 对齐的 **5 种插槽原语**，并绑定插件所有权（插件停用/卸载时自动清理零残留）：

| 插槽原语 | 语义 | 典型插槽 ID |
| :--- | :--- | :--- |
| `registerSingle` | 优先级覆盖（可替换宿主默认组件） | `sidebar.brand`、`composer.main` |
| `registerList` | 按 `order` 排序的有序集合 | `composer.dock`、`sidebar.nav`、`settings.section` |
| `registerKeyed` | 按 `key` 路由切换 | `rightbar.tab`、`main.panel`、`conversation.view`、`chat.toolRenderer` |
| `registerChain` | 按优先级匹配首个命中项 | `composer.placeholder`、`shell.notice` |
| `registerHoc` | 包裹增强宿主现有组件 | `sidebar.newSession`、`chat.messageFrame` |

### 两种零门槛扩展方式

1. **声明式 `guiSlots`（零前端构建）**：在 `~/.ai4j/plugins/<id>/ai4j-plugin.json` 中直接声明 `runtime.guiSlots` 和 `runtime.settingsSchema`。
2. **动态 ESM Bundle（`ui/gui-plugin.js`）**：由守护进程通过 `/api/plugins/<id>/assets/*` 安全提供，桌面端热加载 `export default function register(ctx)`，支持直接返回声明式卡片/胶囊（`pill` / `cards` / `list` / `markdown`）：

```js
export default function register(ctx) {
  ctx.slots.registerList('composer.dock', {
    id: 'my-metric-pill',
    order: 50,
    render: ({ stats }) => ({
      kind: 'pill',
      text: `KV 命中 ${stats?.cacheHitPercent ?? 0}%`,
    }),
  });

  ctx.slots.registerKeyed('rightbar.tab', 'my-custom-tab', {
    title: '自定义面板',
    order: 60,
    render: ({ session }) => ({
      kind: 'cards',
      heading: '插件自定义右侧 Dock 面板',
      items: [{ label: 'Workspace', value: session?.workspaceName || '-' }],
    }),
  });
}
```

官方内置的 `workspace-metrics-widget` 市场插件即同时携带 TUI TSX Slot、Desktop `ui/gui-plugin.js` 与 `settingsSchema`，一键安装即可体验热插拔效果；在 **Creator 模式**下，也可以直接让 AI 通过 `plugin_create_and_load` 同时生成 Java 工具、TUI 插槽与 GUI 插槽。

---

## 7. Desktop 安全模型与插件供应链护栏

AI4J Studio Desktop 面向本地高权限研发与插件扩展场景，采用纵深防御（fail-closed）安全边界：

| 安全层 | 实现机制 | 防护目标 |
| :--- | :--- | :--- |
| **Tauri 原生壳收口** | `src-tauri/tauri.conf.json` 强制 `"withGlobalTauri": false`，配合严格 CSP（`script-src 'self'`、`object-src 'none'`、`base-uri 'self'`）。 | 禁止任意页面脚本通过全局 `window.__TAURI__` 触达 Tauri 原生 IPC。 |
| **会话凭证隔离** | **Web 托管模式**使用同源 **`HttpOnly`** Cookie（`ai4j_session`，默认 24h TTL）+ `credentials: "include"`；**Tauri 模式**通过 IPC（`get_daemon_session_token`）获取的令牌仅保存在模块私有 **`WeakMap<DesktopDaemonClient, ClientSecretSlot>`** 中，绝不写入 `window` 或公开属性。 | 防止 XSS 或第三方 UI 代码读取长效守护进程 Bearer 令牌。 |
| **短效单次/限定票据** | **SSE 订阅**通过 `POST /events/ticket` 申请 15–30 秒（默认 20 秒）**单次消费**票据（`ai4j_sse_*`，服务端仅存 SHA-256 哈希并绑定 `DaemonAuthContext`）用于 `GET /event?ticket=...`；**插件静态资源**通过 `POST /plugins/<pluginId>/asset-ticket` 申请短效（默认 60 秒、上限 120 秒）单插件只读 **`assetTicket`**（`ai4j_pat_*`），仅限读取该插件 `GET /plugins/<pluginId>/assets/*`。 | 彻底消除 URL 查询串中的长效令牌泄漏，且 `assetTicket` 绝不能访问 `/api/*`、`/rpc`、`/harness/*` 或其他插件资源。 |
| **沙箱 iframe 隔离** | 插件自定义视图（`SandboxPluginFrame`）运行在 `<iframe sandbox="allow-scripts" referrerPolicy="no-referrer">` 中，**明确禁止 `allow-same-origin`**（不透明 `null` 源），仅通过 `ai4j.plugin.sandbox.v1` 白名单 `postMessage` 协议（`theme.read` / `session.read` / `ui.notify` / `ui.resize` / `shortcut.forward` / `plugin.action`）交互并封禁 `tauri.*` / `host.token` / `shell.exec` / `fs.*`；交付包静态 HTML 预览使用更严格的零脚本 `sandbox=""`。 | 防止插件或交付物 HTML 窃取宿主 DOM、Cookie、存储或伪造特权操作。 |
| **插件供应链护栏（`PluginSupplyChainGuard`）** | 远端插件与 Registry 强制 **`https://`**（封禁明文 `http://`、嵌套 `jar:` 与 HTTPS→HTTP 重定向降级）；下载与 `URLClassLoader` 加载前强制校验 **SHA-256** 摘要；记录声明权限（`jvm.classload`、`process.exec` 等），对含 Java 代码或脚本的第三方插件强制要求 **`trustConfirmed=true`** 后方可安装加载。 | 阻断传输篡改、未签名/不匹配制品执行与未经用户确认的第三方原生代码加载。 |

---

## 8. 相关功能

- [AI4J Studio 分布式控制面运维手册（Desktop GUI & OpenTUI）](/docs/products/coding-agent/studio-distributed-ops) — 连接 Harness Center PostgreSQL 控制面的统一登录壳、`O(Active)` 游标分页、SSE 实时同步、Fleet 节点审批与 EasyTier Mesh 组网开关。
- [AI4J Studio 知识库（V1–V3）](/docs/products/coding-agent/knowledge-base) — Desktop 零摩擦拖放建库与对话框分流、Knowledge Wiki 工作台与 Obsidian 双向镜像、通俗模式徽章与一键语义升级、Pipeline X-Ray 透视、`#dataset` 会话挂载、`[S1]` 右侧 Dock 溯源跳转、AI Auto-Tune 一键体检、支持 `mergeToWiki` 的会话蒸馏弹窗与 7 工具只读 MCP 接入配置。
