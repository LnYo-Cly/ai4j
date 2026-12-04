---
sidebar_position: 5
title: 五大预设、Plan 覆盖层与默认工具体系
description: 完整说明 standard / harness / ptc / minimal / creator 五大预设的层次关系（harness 建立在 standard 之上）、KV 缓存稳定的 Plan 覆盖层、原生优先联网与完整默认工具目录。
tags: [concept, presets, tools, harness, web-search]
---

# 五大预设、Plan 覆盖层与默认工具体系

AI4J CLI / Desktop / TUI 采用清晰的 **5 预设 + 1 覆盖层** 工具装配模型。

---

## 1. 五大预设的层次关系

| 预设 | 定位 | 与 `standard` 的关系 | 暴露工具面 |
| :--- | :--- | :--- | :--- |
| **`standard`**（默认） | 全能日常研发与研究主力 | 基准层 | 全套文件/Shell + 后台任务 `job_*` + 联网 `web_*` + `read_image` + `present` + Git Worktree + `exit_plan_mode` + `goal_manage` + `todo_write` + `ask_user` + `skill` + `subagent` / `subagent_fork` / `list_agents` / `send_message` / `wait_agent` + `runtime_inspect` + `plugin_manager` + 插件/MCP 工具 |
| **`harness`** | 长程 CEO 治理与多节点编排 | **严格超集（100% 继承 `standard`）** | 保留全部 `standard` 工具与 `run_code`，额外叠加 `harness_*` CQRS 账本治理工具、`harness_team_run`、`harness_dispatch_worker`、`harness_dispatch_reviewer` 与 `harness-ceo` 协议 |
| **`ptc`** | Programmatic Tool Calling | 桥接 `standard` 全部能力 | 对模型隐藏琐碎工具 Schema，仅暴露 `run_code`（及 `skill`/`ask_user`/`todo_write`/`exit_plan_mode`/`present`），在脚本内通过 `tools.call(...)` / `tools.call_many(...)` 批量调用全部工具 |
| **`minimal`** | 极简低开销模式 | 最小子集 | 严格仅暴露 **2 个原子工具**：`bash` + `read_image` |
| **`creator`** | Cordis 自扩展元编程 | **严格超集（继承 `standard`）** | 全部 `standard` 工具 + `plugin_create_and_load`（现场编写/编译/热加载 Java 工具、TUI Slot、GUI ESM Slot、Skill 与斜杠命令） |

---

## 2. Plan 覆盖层（KV Prefix Cache 稳定设计）

**Plan 不是一个独立的预设 Mode**，而是叠加在 `standard` / `harness` / `ptc` / `creator` 之上的布尔状态（`/plan` 与 `/plan off`）：

- **不改变工具列表 Schema**：切换 Plan 开关不会导致工具定义前缀失效，保持高 KV 缓存命中率。
- **只读保护 + 审阅门禁**：开启期间工具装饰器自动拦截破坏性写操作与 Shell 变更，引导模型先完整调研，再调用 `exit_plan_mode(summary, plan)` 提交 Markdown 计划；经用户批准后自动退出 Plan 覆盖层进入执行。

---

## 3. 默认工具目录与运行时保护

### 后台异步任务组（Background Jobs）
- `bash(run_in_background=true)` 或 `job_start(command, cwd)`：立即返回 `jobId`，后台持续收集 stdout/stderr。
- `job_list` / `job_output(jobId, offset, limit, wait)` / `job_kill(jobId)`：支持增量读取输出、短等待与终止。
- **完成自动通知**：后台进程退出后，自动向 Trajectory 写入上下文事件，并在下一轮对话开始时自动注入 `<background_job_updates>`。

### 联网工具：原生优先 + 可配外部源
在 **设置中心 → 联网与搜索源**（`~/.ai4j/settings.json`）中配置：
- **原生优先策略（`searchMode: auto`）**：
  - OpenAI `Responses` 协议自动注入原生 `web_search_preview`；
  - Anthropic `Messages` 协议自动注入原生 server tool `web_search_20250305`；
  - Google `Gemini` 协议自动启用原生 `googleSearch` grounding；
  - OpenAI 兼容网关 / Chat Completions 自动回落到客户端 `web_search`，避免不兼容网关报错。
- **可配置客户端搜索源（`searchProvider`）**：支持 `tavily`（`TAVILY_API_KEY`）、`searxng`（`SEARXNG_URL`）、`brave`（`BRAVE_API_KEY`）、`duckduckgo`（零密钥兜底）以及 `custom` 自定义 JSON 接口。
- **可配置网页抓取源（`fetchProvider`）**：支持 `builtin`（直连 HTTP + HTML 可读正文清洗）、`jina`（`https://r.jina.ai/<url>` Markdown 抽取）与 `tavily`（`/extract`）。

### 上下文保护：`ToolResultPruner`
任意工具输出超过阈值（默认 `8192` 字符）时，自动保留头部 `4096` 字符与尾部 `1024` 字符，同时将完整原始输出落盘至 `<workspace>/.ai4j/spill/<callId>.txt`，并在裁剪提示中给出文件路径供按需 `read_file`。

### 多模态、交付物与 Git 隔离
- `read_image(path)`：读取本地图片并直接挂载 `input_image` 块进入当前视觉模型上下文。
- `present(title, path, kind, summary, content)`：产出结构化交付卡片并在右侧 DockKit「预览」面板置顶。
- `enter_worktree(name, branch)` / `exit_worktree(path)`：在 `.worktrees/<name>` 中快速创建和回收隔离 Git Worktree。

### 三类多智能体严格分离 + 可插拔 Runtime
- **SubAgent**（`subagent` / `subagent_fork` / `list_agents` / `send_message` / `wait_agent`）：在 `standard` 和 `harness` 下均可用，轻量独立或携带父上下文分叉，不占 Task 租约。
- **Team / Squad**（`harness_team_run`）：多角色协同讨论、Leader 轮次预算与共识汇总。
- **Dispatched Worker & Reviewer**（`harness_dispatch_worker` / `harness_dispatch_reviewer`）：绑定持久化 Harness Task 租约、Evidence 与交付凭证，可自由派发至 **`ai4j-sdk`（内置默认）**、**`acp`（外部 CLI 如 OpenCode / Claude Code / Codex）** 或 **`a2a`（远端 Agent2Agent HTTP 服务）**。
