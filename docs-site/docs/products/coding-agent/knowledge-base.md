---
title: AI4J Studio 知识库（V1 + V2）
description: 全面介绍 AI4J Studio Knowledge Base V1 + V2 在守护进程（Daemon REST/SSE）、Desktop 三栏工作台、OpenTUI /kb 命令集、两档 AI 自动调优、会话级受控知识蒸馏，以及本地只读 MCP Server 与外部 ACP 协同中的完整实现与用法。
tags: [concept, desktop, tui, rag, mcp, acp]
---

# AI4J Studio 知识库（V1 + V2）

AI4J Studio 知识库把 Core SDK 的 [纯 Java 8 本地持久化存储、RagPipelineProfile 与 RAG 2.0 调优核心](/docs/capabilities/rag/local-persistent-stores-and-profiles) 直接产品化到了单 JVM 多工作区守护进程（`Ai4jHttpDaemonServer`）中，同时服务 **AI4J Desktop GUI**、**OpenTUI（`ai4j-tui`）** 以及 **外部 Coding Agent（Claude Code / Codex / Cursor）**：

- **V1 核心能力**：个人库 / 工作区库 / 远端企业库三作用域统一管理、`.gitignore` 守卫的本地文件夹增量同步、实时切块预览与影子原子重建、Pipeline X-Ray 检索透视、`#dataset` 会话挂载与 `[S1]` 精准原文跳转。
- **V2 智能进化能力**：两档 **AI Auto-Tune**（零重索引 `FAST_RETRIEVAL` + 独立影子目录 `DEEP_PIPELINE`）、**会话级受控知识蒸馏**（`NONE` / `DUPLICATE` / `CONFLICT` 检测与 `OFFICIAL_DOC` 保护，零消息底部膨胀）、以及 **本地只读 MCP Server**（严格 5 个只读工具含 `kb_grep` + `ai4j-cli kb-mcp` Stdio 桥接 + 外部 ACP 自动注入与无缝降级）。

---

## 1. 架构、磁盘拓扑与安全边界

### 1.1 本地存储目录拓扑（`KnowledgeStorageContext`）

所有本地索引、源文件副本、媒体资产与会话挂载配置均统一落盘于 `~/.ai4j/knowledge/`（可通过 JVM 属性 `-Dai4j.knowledge.home=...` 覆盖），**绝不污染项目仓库的 `git status`**：

```text
~/.ai4j/knowledge/
├── personal/                        # PERSONAL 作用域：跨工作区个人知识库
│   ├── registry.json
│   ├── sources/                     # 上传文件与内联笔记副本
│   ├── vectors/                     # LocalFileVectorStore (vectors.bin)
│   ├── lexical/                     # LocalFileLexicalIndexStore (lexical.jsonl)
│   ├── chunks/                      # LocalFileDocumentChunkStore (active.json + generations/)
│   ├── assets/                      # LocalFileMediaAssetStore (.bin + .meta.json)
│   └── .shadow-rebuild/             # 原子影子重建临时区
├── workspaces/<repoHash>/           # WORKSPACE 作用域：按仓库路径 SHA-256 前 16 位隔离
│   ├── registry.json
│   ├── session-mounts.json          # 每会话挂载列表与 TOOL_AUTO / PRE_RETRIEVE 模式
│   └── vectors/ lexical/ chunks/ assets/ ...
└── credentials.json                 # 本机隔离的 REMOTE 远端 Bearer Token（绝不入仓）
```

### 1.2 可选入仓共享清单：`<workspace>/.ai4j/knowledge.json`

团队可将工作区关联目录、远端企业知识库地址与 `RagPipelineProfile` 声明到仓库根目录的 `.ai4j/knowledge.json`，以便拉仓即同步。`WorkspaceKnowledgeManifest` 在读写前均执行**安全硬门禁**：

- 严格禁止 `apiKey` / `token` / `bearerToken` / `secret` / `password` / `authorization` 等凭据字段出现明文值，及任何 `sk-...` / `ghp_...` / `AKIA...` / `Bearer ...` 明文密钥特征；
- 严格禁止本机绝对路径（Windows 盘符、UNC 路径或 POSIX 绝对路径），只允许仓库相对路径；
- 远端鉴权只允许写入 `${ENV_VAR}` 占位符，实际令牌存放在 `~/.ai4j/knowledge/credentials.json` 或宿主机环境变量中。

### 1.3 可选 Embedding 与 Reranker 配置（零阻塞 BM25 降级）

Embedding 与 Reranker 在统一设置中心的 `settings.ragModels`（`RagModelsConfig`）中按需配置，支持 OpenAI 兼容与 Ollama 协议。**未配置 Embedding 模型时，本地知识库自动以纯 BM25 词法模式（`LEXICAL_ONLY`）运行**，绝不阻断创建、入库、同步与检索；后续补充 Embedding 模型后，执行影子重建即可无损升级为 `HYBRID` 混合检索。

---

## 2. 三类作用域与四种数据源

源码：`KnowledgeDatasetModels.java`、`LinkedFolderScanner.java`、`RemoteRagConnector.java`

| 作用域（`DatasetScope`） | 支持数据源（`DatasetSourceType`） | 典型用途与关键特性 |
| :--- | :--- | :--- |
| **`PERSONAL`** | `UPLOAD`、`LINKED_FOLDER`、`INLINE_NOTE` | 跨仓库复用的个人技术手册、PDF/Office 资料与排障笔记 |
| **`WORKSPACE`** | `UPLOAD`、`LINKED_FOLDER`、`INLINE_NOTE` | 绑定当前代码仓库的架构文档与设计规范；可选勾选 `persistToManifest` 写入 `.ai4j/knowledge.json` |
| **`REMOTE`** | `REMOTE` | 通过 `RemoteRagConnector` 薄代理接入企业级 `ai4j-spring-boot-starter` `/api/rag`（`/search`、`/assets/{assetId}` 等）；默认 `readOnly = true`，权限与多租户 ACL 完全由企业服务端执行，本地不维护用户/角色表 |

### Linked Folder 增量扫描与 `.gitignore` 守卫

`LinkedFolderScanner` 为 `LINKED_FOLDER` 数据集提供低开销增量脏文件检测（`GET /api/knowledge/datasets/{id}/sync/status`）与流式增量同步（`POST /api/knowledge/datasets/{id}/sync`）：

- **双层忽略保护**：除加载工作区根与各级子目录 `.gitignore` 规则外，内置强制忽略 `.git`、`node_modules`、`target`、`build`、`dist`、`.harness`、`.worktrees`、`.idea`、`.vscode`、`.gradle`、`__pycache__`、`out`、`.next`、`.nuxt`、`vendor`、`.ai4j` 以及二进制后缀与单文件超过 **20 MiB** 的文件。
- **快速指纹比对**：优先按 `mtime` + `size` 跳过未改动文件，疑似变更再以 `sha256` 校验，精确区分 `added` / `modified` / `deleted` / `unchanged`，仅增量重算改动文档并清理已删除文档的切片与向量。

---

## 3. Daemon REST & SSE API 全景（V1 + V2）

`Ai4jHttpDaemonServer` 对 `/api/knowledge/**`（自动去除 `/api` 前缀路由至 `KnowledgeHttpRoutes` / `KnowledgeV2HttpRoutes`）统一施加 Daemon Token（`X-AI4J-Token`）401 鉴权，并支持通过查询参数 `?workspace=...` 或请求头 `X-AI4J-Workspace-Utf8` 指定多工作区路由。

### 3.1 V1 知识库与会话挂载接口

| 方法与路径 | 说明 |
| :--- | :--- |
| `GET /api/knowledge/presets` | 列出 `RagPipelineProfile` 4 大内置预设（`AUTO_ROUTING` / `TECH_DOC` / `TABULAR_DATA` / `MULTIMODAL_DOC`） |
| `GET /api/knowledge/datasets` | 列出数据集视图（支持 `?scope=PERSONAL\|WORKSPACE\|REMOTE`，含 `dirtyCount`、`documentCount`、`vectorDimension`、`effectiveRetrievalMode`） |
| `POST /api/knowledge/datasets` | 创建本地上传库、关联目录库、笔记库或远端代理库 |
| `GET \| PATCH \| PUT \| DELETE /api/knowledge/datasets/{id}` | 查询详情、更新名称/Profile/同步配置（检索侧热生效，摄取侧变更自动标 `reindexRequired = true`）或删除库 |
| `GET /api/knowledge/datasets/{id}/documents` | 列出库内文档摘要 |
| `POST /api/knowledge/datasets/{id}/documents/upload` | 上传纯文本或 Base64 二进制文档（Markdown/PDF/Word/Excel/PPT/CSV 等） |
| `GET \| DELETE /api/knowledge/datasets/{id}/documents/{docId}` | 获取文档规范化全文与带 `startOffset`/`endOffset` 的有序切片，或级联删除文档 |
| `POST /api/knowledge/datasets/{id}/notes`、`PUT /api/knowledge/datasets/{id}/notes/{docId}` | 新增或更新内联 Markdown 笔记 |
| `POST /api/knowledge/datasets/{id}/preview` | 无副作用切块预览，传入临时 `preset` 或 `profile` 即时查看切片结果 |
| `GET /api/knowledge/datasets/{id}/sync/status`、`POST /api/knowledge/datasets/{id}/sync` | 查看脏文件统计；执行增量同步（支持 `?stream=true` 或 `Accept: text/event-stream` 输出 SSE `progress` / `done` / `error`） |
| `POST /api/knowledge/datasets/{id}/reindex` | 执行原子影子重建（支持 JSON 与 SSE 进度流，客户端断连自动取消且不破坏线上数据） |
| `POST /api/knowledge/search` | 跨数据集检索，返回带 `[S1]` 编号的 `hits`、`citations`、`confidenceStatus`、`degradedToLexical` 以及 **`RagTrace` Pipeline X-Ray** 逐阶段详情 |
| `GET \| PUT \| POST /api/knowledge/sessions/{sessionId}/mount` | 读取或更新会话挂载的 `mountedDatasetIds` 与 `retrievalMode`（`TOOL_AUTO` 或 `PRE_RETRIEVE`） |
| `GET /api/knowledge/assets/{datasetId}/{assetId}` | 安全代理本地或远端多模态图片资产 |
| `POST /api/knowledge/manifest/validate` | 按安全硬门禁校验 `.ai4j/knowledge.json` 内容 |

### 3.2 V2 AI Auto-Tune（两档自动调优）接口

源码：`KnowledgeAutoTuneService.java`、`KnowledgeAutoTunePlanner.java`、`KnowledgeEvalDatasetStore.java`

| 方法与路径 | 说明 |
| :--- | :--- |
| `GET \| PUT /api/knowledge/datasets/{id}/eval-dataset` | 读取或保存该数据集专属黄金评测集（`EvalCase` 列表） |
| `POST /api/knowledge/datasets/{id}/eval-dataset/generate` | 调用 `SyntheticQaGenerator` 从当前入库切片合成冷启动评测集（支持 `maxCases`、`overwrite`） |
| `POST /api/knowledge/datasets/{id}/auto-tune/estimate` | 运行前成本预估：返回待测变体清单、影子重索引数、预估 Embedding/LLM/Judge 调用数及纯 BM25 限域提醒 |
| `POST /api/knowledge/datasets/{id}/auto-tune` | 启动自动调优（默认 SSE 实时推 `progress` / `done` / `cancelled` / `error`，断连自动触发取消；传 `?stream=false` 返回 JSON） |
| `POST /api/knowledge/datasets/{id}/auto-tune/{runId}/cancel` | 主动取消指定 `runId` 的运行中调优任务 |
| `GET /api/knowledge/datasets/{id}/auto-tune/last` | 读取该数据集最近一次持久化的调优报告（`AutoTuneReport`） |
| `POST /api/knowledge/datasets/{id}/auto-tune/apply` | 应用胜出或指定变体的 `RagPipelineProfile`（纯检索侧参数立即 `hotApplied = true`；涉及摄取侧变更则标 `reindexRequired = true` 交由影子重建确认） |

两档调优模式的设计分工非常清晰：

- **`FAST_RETRIEVAL`（默认，零重索引）**：直接复用线上实时索引，对比基线与 4–6 组检索侧变体（混合权重 `0.35`/`0.60`/`0.80`、`topK`/`searchTopK`、纯 BM25 宽召回、已配置时叠加 Reranker 或 Query Planner）。若尚未就绪 Embedding，则自动将搜索空间限制在纯 BM25 参数空间内，不产生多余向量调用。
- **`DEEP_PIPELINE`（显式开启，隔离影子重建）**：对比基线、宽召回与多组切分变体（`MARKDOWN_STRUCTURE 700/120`、`PARENT_CHILD 600/100`、`TABLE_AWARE 1000/100`、`AUTO_ROUTING 1000/150`），每个重切分变体均在独立临时影子目录中建索引并在 `finally` 中彻底删除，**绝不修改线上索引**；可选开启 `useLlmJudge = true`（通过 `ModelClientRagJudge` 叠加回答忠实度与相关性评分）。对 `REMOTE` 只读库会自动拒绝调优。

### 3.3 V2 Session Distill（会话级受控知识蒸馏）接口

源码：`KnowledgeDistillService.java`、`KnowledgeDistillConflictAnalyzer.java`

| 方法与路径 | 说明 |
| :--- | :--- |
| `POST /api/knowledge/distill/preview` | 从指定 `sessionId`（或显式传入 `turns` 与 `lastNTurns`）抽取 1–5 张候选知识卡，调用 `KnowledgeDistiller` + `KnowledgeDistillConflictAnalyzer` 对每张卡给出 `conflictStatus`（`NONE` / `DUPLICATE` / `CONFLICT`）、匹配文档片段与原因说明。**纯只读预览，绝不写库**。 |
| `POST /api/knowledge/distill/commit` | 仅提交用户显式勾选（`selected != false`）的候选卡，写入目标可写库为 Inline Note，强制附带 `knowledgeLayer`（`EXPERIENCE` / `VERIFIED_QA`）、`sourceSessionId`、`version`、`approvedBy`、`distilledAt` 等溯源元数据。 |

**`OFFICIAL_DOC` 权威保护机制**：冲突分析器不仅比对词项重叠与 Jaccard 相似度，还会专门检测候选答案与 `OFFICIAL_DOC` 权威文档之间的**数值分歧**（如超时秒数、版本阈值、参数上限不一致）；凡命中 `CONFLICT` 的候选卡默认置为未勾选（`selected = false`），必须由人工审阅修改或明确勾选后才允许提交。

---

## 4. V2 本地只读 MCP Server 与外部 ACP 协同

源码：`KnowledgeMcpHandler.java`、`KnowledgeMcpConfigSupport.java`、`KnowledgeMcpStdioBridge.java`、`KnowledgeSessionBinder.java`、`HarnessRuntimeOrchestrator.java`

### 4.1 严格 5 个只读工具（Streamable HTTP JSON-RPC 2.0）

守护进程直接复用现有端口挂载 `POST /api/knowledge/mcp`（`serverName = "ai4j-knowledge"`，`protocolVersion = "2025-03-26"`），无需开放额外端口，完整继承 `X-AI4J-Token` 鉴权。

服务器声明全部工具为 `readOnlyHint = true`、`destructiveHint = false`、`idempotentHint = true`，仅暴露以下 5 个只读工具，任何未知或写入型工具调用一律返回标准 JSON-RPC `-32601` 错误：

| 工具名 | 必填参数 | 可选参数 | 行为与安全约束 |
| :--- | :--- | :--- | :--- |
| `kb_list_datasets` | 无 | `scope`（`PERSONAL` / `WORKSPACE` / `REMOTE`） | 列出可读知识库元数据、文档/切片数、有效检索模式与当前会话挂载状态 |
| `kb_search` | `query` | `datasetIds`、`topK`（默认 `6`，上限 `30`） | 检索并返回带 `[S1]` 引用编号与坐标的片段；未传 `datasetIds` 且携带 `sessionId` 时默认检索已挂载库，并实时向 Studio 广播 `knowledge.citations` 事件 |
| `kb_grep` | `pattern` | `datasetIds`、`caseInsensitive`、`fixedStrings`、`maxMatches`（默认 `30`，上限 `100`）、`contextLines`（默认 `1`，上限 `5`） | 在已解析入库的本地/工作区文档规范化全文（含 PDF/Office/Markdown）上执行精确字面量或正则检索，与语义/BM25 `kb_search` 互补 |
| `kb_get_document` | `datasetId`、`documentId` | `offset`（默认 `0`）、`maxChars`（默认 `12000`，上限 `100000`） | 分页读取本地/工作区文档规范化全文与切片索引，内置截断提示；`REMOTE` 库返回提示改用 `kb_search` |
| `kb_get_chunk` | `datasetId`、`documentId`、`chunkId` | `neighborRadius`（默认 `1`，上限 `5`） | 读取目标切片、`startOffset`/`endOffset` 坐标、所属 `parentChunk` 及前后邻接切片 |

### 4.2 一键接入配置与 `ai4j-cli kb-mcp` Stdio 桥接

调用 `GET /api/knowledge/mcp/config`（可附带 `?sessionId=...`）即可获得 **Claude Code**、**Codex**、**Cursor** 三个客户端的 Streamable HTTP 与 Stdio 两种配置模板（Token 统一使用 `${AI4J_DAEMON_TOKEN}` 占位符，绝不输出明文密钥）。

对于仅支持 Stdio 传输或需要进程级接入的客户端，AI4J CLI 内置了零额外依赖的轻量桥接命令 `ai4j-cli kb-mcp`（由 `Ai4jCli.java` 直接路由至 `KnowledgeMcpStdioBridge`）：

```bash
ai4j-cli kb-mcp \
  --url http://127.0.0.1:41234 \
  --token-env AI4J_DAEMON_TOKEN \
  --workspace /path/to/your/repo \
  --session-id sess_123
```

支持环境变量兜底（均优先采用命令行参数，未指定 URL 时还可自动读取守护进程默认 info 文件）：

- `AI4J_DAEMON_URL`：本机守护进程回环地址（如 `http://127.0.0.1:41234`）
- `AI4J_DAEMON_TOKEN`：守护进程鉴权令牌（推荐通过 `--token-env` 或环境变量传入，避免 `--token` 暴露在进程命令行参数中）
- `AI4J_SESSION_ID`：可选，绑定当前会话的挂载数据集并同步推送 `[S1]` 引用事件
- `AI4J_WORKSPACE`：可选，限定工作区作用域（自动通过 `X-AI4J-Workspace-Utf8` 与查询参数透传）

桥接器严格保证 `stdout` 只输出合法单行 JSON-RPC 2.0 响应，所有诊断与错误信息仅写向 `stderr`。

### 4.3 原生会话与外部 ACP 自动注入及无缝降级

`KnowledgeSessionBinder` 与 `HarnessRuntimeOrchestrator` 实现了清晰的双轨会话协同：

1. **原生 Java Coding 会话**：
   - `TOOL_AUTO`（默认）：向 Agent 注册 `RagToolset`（`knowledge_search`、`knowledge_grep`、`knowledge_read_more`、`tabular_query`、`inspect_image`），按需执行语义/BM25 检索与全文精确 grep，并推送 `knowledge.citations` 事件；
   - `PRE_RETRIEVE`：在发送模型前自动执行预检索，将结果拼入 `<knowledge_context>` 块。
2. **外部 ACP 会话（Claude Code / Codex 等）**：
   - 当会话挂载了知识库且模式为 `TOOL_AUTO` 时，`HarnessRuntimeOrchestrator.invokeAcpRuntime(...)` 会在 ACP `session/new` 请求中通过 `mcpServers` 自动注入本机只读 `ai4j-knowledge` HTTP MCP Server（携带 `X-AI4J-Session-Id`、`X-AI4J-Workspace-Utf8` 与 `X-AI4J-Token`），让外部 Agent 自主调用 `kb_search` / `kb_get_chunk` 并把 `[S1]` 引用实时回传至 Desktop / TUI；
   - **无缝降级**：如果目标外部 ACP 客户端不支持或拒绝 `mcpServers`（抛出 `ACP RPC error:`），或会话显式切为 `PRE_RETRIEVE`，运行时会自动重试无 `mcpServers` 的 `session/new` 并无缝回退到 V1 预检索注入（`enrichExternalAcpPromptForKnowledge`），同样发出 `knowledge.citations` 事件，保证 `[S1]` 引用体验一致不中断。

---

## 5. AI4J Desktop GUI 交互指南（`ai4j-desktop`）

Desktop 在主导航内置独立 **知识库工作台（`KnowledgeView`）**，并与主对话流深度协同：

- **三栏知识库工作台**：
  - **左树（`KnowledgeTreeSidebar`）**：按 `PERSONAL` / `WORKSPACE` / `REMOTE` 分组浏览数据集与文档树，直接创建库、上传文件、新建内联笔记、关联本地目录、接入远端 `/api/rag` 以及查看脏文件数并一键增量同步。
  - **中画布（`KnowledgeDocCanvas`）**：在规范化原文与切片视图间切换，实时展示 `preview` 切块边界与命中片段高亮。
  - **右抽屉（`KnowledgeRightDrawerHost`）**：通过顶栏（`KnowledgeHeaderBar`）在三个工具抽屉间按需切换——**X-Ray 检索调试台（`KnowledgeXRayDrawer`，展示置信度、召回/融合/重排明细与点击高亮跳转）**、**管线调参（`KnowledgePipelineDrawer`，修改检索侧即时生效，修改摄取侧自动引导影子重建确认）**、以及 **V2 AI 自动调优（`KnowledgeAutoTuneDrawer`）**。
- **V2 AI 自动调优滑出抽屉**：内置 `eval`（黄金评测集编辑与一键合成生成）、`run`（`FAST_RETRIEVAL` / `DEEP_PIPELINE` 两档切换、`useLlmJudge` 开关、实时成本预估与 SSE 进度/取消）、`results`（变体排名对比、6 类根因解释与一键应用/影子重建确认）；对 `REMOTE` 只读库自动置灰并提示原因。
- **Composer `#dataset` 快速挂载与 `[S1]` 溯源 Dock**：
  - 在对话输入框键入 `#` 即可弹出知识库补全并临时/会话级挂载数据集；
  - 回复中的 `[S1]` 引用胶囊支持悬停预览，点击后在右侧 DockKit 打开 **`KnowledgeCitationDockPane`**，加载文档原文并依据 `startOffset`/`endOffset` 自动滚动居中高亮，支持查看关联图片资产与一键跳转到知识库工作台。
- **V2 会话知识蒸馏审批弹窗（`KnowledgeDistillModal`）**：遵循极简低噪原则，**绝不在每条消息底部堆砌“存为知识”按钮**，而是统一通过 **会话顶栏（`WorkbenchHeader`）** 或 **全局命令面板（`Ctrl/⌘ + K`）** 触发；支持选择目标可写库与最近轮次（`all` / `3` / `5` / `10`）、逐卡编辑标题/回答/适用实体、查看 `NEW` / `DUPLICATE` / `CONFLICT (OFFICIAL_DOC)` 标识并仅提交勾选条目。
- **V2 只读 MCP 接入弹窗（`KnowledgeMcpModal`）**：在知识库顶栏点击 MCP 按钮打开，集中展示 Endpoint、`READ-ONLY` 徽章与 5 个只读工具，支持切换 **Claude Code / Codex / Cursor** 与 **HTTP / Stdio** 一键复制。

---

## 6. OpenTUI 终端工作台（`ai4j-tui`）

源码：`ai4j-tui/src/lib/kbCommands.ts`、`kbV2Commands.ts`、`KnowledgeModal.tsx`、`KnowledgeTuneModal.tsx`、`KnowledgeDistillModal.tsx`、`KnowledgeMcpModal.tsx`、`KnowledgeMentionPopup.tsx`

### 6.1 `/kb` 命令全表

| 命令 | 作用 |
| :--- | :--- |
| `/kb` | 打开交互式知识库弹窗（`KnowledgeModal`） |
| `/kb status` | 查看当前会话挂载的数据集、检索模式（`TOOL_AUTO`/`PRE_RETRIEVE`）、文档数与脏文件计数 |
| `/kb use <dataset>...` | 挂载一个或多个数据集（支持按 ID 或名称匹配）到当前会话 |
| `/kb off [dataset]` | 卸载指定数据集，省略参数时清空当前会话全部挂载 |
| `/kb add <path> [--dataset <id>] [--preset <AUTO_ROUTING\|TECH_DOC\|TABULAR_DATA\|MULTIMODAL_DOC>]` | 传入目录时自动创建/同步 `WORKSPACE` 作用域的 `LINKED_FOLDER`；传入单文件时上传至指定或当前可写本地库（自动处理文本与 PDF/Office/图片 Base64） |
| `/kb sync [dataset]` | 增量同步指定或全部可写关联目录库，终端底部实时渲染 SSE 行内进度条 |
| `/kb search <query> [--dataset <id>] [--top-k <n>]` | 执行跨库检索（含 trace），打开结果列表并显示 `BM25` 或 `Hybrid/Vec` 标识与耗时 |
| `/kb tune [dataset] [--deep \| --fast] [--judge] [--generate-qa]` | 打开全键盘 **`KnowledgeTuneModal`**（默认 `FAST_RETRIEVAL`；`--deep` 切换 `DEEP_PIPELINE`；`--judge` 启用 LLM Judge；`--generate-qa` 无评测集时自动生成） |
| `/kb distill [--last N] [--dataset <id>]` | 对当前会话（或最近 `N` 轮对话）执行蒸馏预览并打开 **`KnowledgeDistillModal`** |
| `/kb mcp [--copy http\|stdio\|claude\|codex\|cursor]` | 打开 **`KnowledgeMcpModal`** 展示只读 MCP 信息；附带 `--copy` 直接将对应客户端配置写入系统剪贴板 |
| `/kb help` | 显示 `/kb` 速查用法 |

### 6.2 键盘交互与 `#dataset` 补全

- **Composer `#dataset` 浮层（`KnowledgeMentionPopup`）**：在输入区键入 `#` 触发数据集过滤（严格忽略 `# ` / `## ` Markdown 标题以防误触），使用 `↑` / `↓` 选择、`Tab` / `Enter` 快速挂载、`Esc` 关闭。
- **`KnowledgeTuneModal`**：运行中按 `Esc` 立即取消服务端调优任务；完成后用 `↑`/`↓` 或 `j`/`k` 浏览变体排名与指标增量，按 `a` 应用选中配置，若需要影子重建则按 `y`/`Enter` 确认或 `n`/`Esc` 取消。
- **`KnowledgeDistillModal`**：用 `↑`/`↓` 或 `j`/`k` 切换候选卡，按 `Space` 勾选/取消（直观标注 `NEW` / `DUPLICATE` / `CONFLICT (OFFICIAL_DOC)`），支持行内编辑标题与回答（`Tab` 切字段）并按确认键批量写入。
- **`KnowledgeMcpModal`**：按数字键 `1`–`5` 或 `←`/`→`/`Tab` 在 Claude Code / Codex / Cursor / HTTP JSON / Stdio JSON 间切换，按 `c` 或 `Enter` 复制，按 `Esc` 或 `q` 关闭。

---

## 7. 继续阅读

- [本地持久化存储、Pipeline Profile 与 RAG 2.0 调优核心](/docs/capabilities/rag/local-persistent-stores-and-profiles) — 深入了解纯 Java 8 本地存储格式、原子影子重建与 `ai4j-rag` 核心引擎
- [Desktop 工作台、DockKit 与 GUI 积木插槽](/docs/products/coding-agent/desktop-gui-and-slots) — 了解桌面端整体三栏架构、DockKit 与命令面板
- [CLI / TUI 使用指南](/docs/products/coding-agent/cli-and-tui) — 了解 OpenTUI 终端工作台、快捷键与弹窗导航体系
- [MCP 与 ACP](/docs/products/coding-agent/mcp-and-acp) — 了解 MCP 工具接入与 ACP 会话协议的分层边界
