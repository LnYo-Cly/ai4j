---
title: AI4J Studio 知识库（V1–V3）
description: 全面介绍 AI4J Studio Knowledge Base V1–V3 在守护进程（Daemon REST/SSE）、零向量四档检索策略、受管 Knowledge Wiki 编译、Obsidian Vault 识别与受控双向镜像、KV-Cache 安全协议、7 工具只读 MCP Server、一键模型探测，以及 Desktop 极简工作台与 OpenTUI /kb 命令集中的完整实现与用法。
tags: [concept, desktop, tui, rag, mcp, acp, wiki]
---

# AI4J Studio 知识库（V1–V3）

AI4J Studio 知识库把 Core SDK 的 [纯 Java 8 本地持久化存储、RagPipelineProfile、BM25F 与 Knowledge Wiki 核心](/docs/capabilities/rag/local-persistent-stores-and-profiles) 直接产品化到了单 JVM 多工作区守护进程（`Ai4jHttpDaemonServer`）中，同时服务 **AI4J Desktop GUI**、**OpenTUI（`ai4j-tui`）** 以及 **外部 Coding Agent（Claude Code / Codex / Cursor）**：

- **V1 核心能力**：个人库 / 工作区库 / 远端企业库三作用域统一管理、`.gitignore` 守卫的本地文件夹增量同步、实时切块预览与影子原子重建、Pipeline X-Ray 检索透视、`#dataset` 会话挂载与 `[S1]` 精准原文跳转。
- **V2 智能进化能力**：两档 **AI Auto-Tune**（零重索引 `FAST_RETRIEVAL` + 独立影子目录 `DEEP_PIPELINE`）、**会话级受控知识蒸馏**（`NONE` / `DUPLICATE` / `CONFLICT` 检测与 `OFFICIAL_DOC` 保护，零消息底部膨胀）、以及 **本地只读 MCP Server**（含 `kb_grep` 全文精确检索、`ai4j-cli kb-mcp` Stdio 桥接与外部 ACP 自动注入/无缝降级）。
- **V3 零向量 Knowledge Wiki 与极简上手**：零 Embedding API Key 下组合 **四档自适应检索策略**（小库 `<= 30,000` 字符 `DIRECT_CONTEXT` + 纯 Java 8 BM25F + 受管 Knowledge Wiki 编译 + 一键语义升级）、**Obsidian Vault 自动识别与 `.ai4j-wiki-managed` 哨兵守卫双向镜像**、**KV-Cache 零击穿 Append-Only `<system-reminder>` Delta 协议**、**严格 7 工具只读 MCP**（新增 `kb_get_index` 与 `kb_get_wiki_page`）、**一键复用 Chat Provider / 静默探测本机 Ollama Embedding**，以及 **Desktop 拖放建库/Wiki 工作台/一键体检** 与 **OpenTUI `/kb wiki` · `/kb models` · `/kb automount`**。

---

## 1. 架构、磁盘拓扑与零向量四档检索策略

### 1.1 本地存储目录拓扑（`KnowledgeStorageContext` & `KnowledgeWikiStore`）

所有本地索引、源文件副本、受管 Knowledge Wiki、媒体资产与会话挂载配置均统一落盘于 `~/.ai4j/knowledge/`（可通过 JVM 属性 `-Dai4j.knowledge.home=...` 覆盖），**绝不污染项目仓库的 `git status`**：

```text
~/.ai4j/knowledge/
├── personal/                        # PERSONAL 作用域：跨工作区个人知识库
│   ├── registry.json
│   ├── sources/                     # 上传文件与内联笔记副本
│   ├── vectors/                     # LocalFileVectorStore (vectors.bin)
│   ├── lexical/                     # LocalFileLexicalIndexStore (lexical.jsonl, BM25F)
│   ├── chunks/                      # LocalFileDocumentChunkStore (active.json + generations/)
│   ├── assets/                      # LocalFileMediaAssetStore (.bin + .meta.json)
│   └── .shadow-rebuild/             # 原子影子重建临时区
├── workspaces/<repoHash>/           # WORKSPACE 作用域：按仓库路径 SHA-256 前 16 位隔离
│   ├── registry.json
│   ├── session-mounts.json          # 每会话挂载列表与 TOOL_AUTO / PRE_RETRIEVE 模式
│   └── vectors/ lexical/ chunks/ assets/ ...
├── <datasetId>/                     # 受管 Knowledge Wiki（按安全规范化的 datasetId 隔离）
│   └── wiki/
│       ├── INDEX.md                 # 紧凑型 Wiki 总览索引（Obsidian 兼容）
│       ├── manifest.json            # schemaVersion、wikiRevision、源文档 SHA-256 与页面元数据
│       └── pages/<slug>.md          # 带 YAML Frontmatter、[[双链]]、冲突块与 [S1] 溯源的 Wiki 页
└── credentials.json                 # 本机隔离的 REMOTE 远端 Bearer Token（绝不入仓）
```

### 1.2 可选入仓共享清单：`<workspace>/.ai4j/knowledge.json`

团队可将工作区关联目录、远端企业知识库地址与 `RagPipelineProfile` 声明到仓库根目录的 `.ai4j/knowledge.json`，以便拉仓即同步。`WorkspaceKnowledgeManifest` 在读写前均执行**安全硬门禁**：

- 严格禁止 `apiKey` / `token` / `bearerToken` / `secret` / `password` / `authorization` 等凭据字段出现明文值，及任何 `sk-...` / `ghp_...` / `AKIA...` / `Bearer ...` 明文密钥特征；
- 严格禁止本机绝对路径（Windows 盘符、UNC 路径或 POSIX 绝对路径），只允许仓库相对路径；
- 远端鉴权只允许写入 `${ENV_VAR}` 占位符，实际令牌存放在 `~/.ai4j/knowledge/credentials.json` 或宿主机环境变量中。

### 1.3 零向量四档检索策略与通俗模式徽章（V3）

AI4J Studio 不再要求用户一开始就配置 Embedding API Key，而是根据语料体量、Wiki 编译状态与向量就绪度，自动在四档检索策略间平滑演进：

| 档位 / 策略 | 触发条件与运行时表现 | Studio 通俗模式徽章（ZH / EN） |
| :--- | :--- | :--- |
| **1. 小库直读（`DIRECT_CONTEXT`）** | 知识库总字符数 `<= 30,000`（`WikiGraphNavigator.DIRECT_CONTEXT_CHAR_THRESHOLD`）；`kb_get_index` 直接返回核心上下文摘要，零额外检索开销 | **本地极速模式** / `Local Fast Mode`（Wiki 页标注 `<=30K` 直读提示） |
| **2. 本地 BM25F 词法检索（`LEXICAL_ONLY`）** | 未配置 Embedding 时的默认零阻塞底座：中英/代码混合切词（`LexicalTextAnalyzer`）+ 四字段 BM25F 加权（标题 `3.0x`、章节 `2.5x`、别名/标签 `2.0x`、正文 `1.0x`）+ 可选 `LEXICAL_EXPANSION` 查询扩展 | **本地极速模式** / `Local Fast Mode` |
| **3. Knowledge Wiki 索引导航（`WIKI_INDEX`）** | 已生成或编译受管 Knowledge Wiki（`hasWiki = true` / `wikiPageCount > 0`）：Agent 按需通过 `kb_get_index` 与 `kb_get_wiki_page` 沿 `[[wikilinks]]` 做跨文档多跳导航，无需向量库 | **知识 Wiki 模式** / `Knowledge Wiki Mode` |
| **4. 语义混合增强（`HYBRID` / `DENSE_ONLY`）** | 通过 `settings.ragModels` 或一键模型探测启用 Embedding（复用已有 Chat Provider 或本机 Ollama）并完成影子重建后，自动融合向量语义与 BM25F 词法检索 | **语义增强模式** / `Semantic Enhanced Mode` |

---

## 2. 三类作用域、四种数据源与 Obsidian Vault 自动识别

源码：`KnowledgeDatasetModels.java`、`LinkedFolderScanner.java`、`DocumentParserLoaderAdapter.java`、`RemoteRagConnector.java`

| 作用域（`DatasetScope`） | 支持数据源（`DatasetSourceType`） | 典型用途与关键特性 |
| :--- | :--- | :--- |
| **`PERSONAL`** | `UPLOAD`、`LINKED_FOLDER`、`INLINE_NOTE` | 跨仓库复用的个人技术手册、PDF/Office 资料、Obsidian 笔记库与排障笔记 |
| **`WORKSPACE`** | `UPLOAD`、`LINKED_FOLDER`、`INLINE_NOTE` | 绑定当前代码仓库的架构文档与设计规范；支持 `autoMountWorkspace` 默认自动挂载，可选勾选 `persistToManifest` 写入 `.ai4j/knowledge.json` |
| **`REMOTE`** | `REMOTE` | 通过 `RemoteRagConnector` 薄代理接入企业级 `ai4j-spring-boot-starter` `/api/rag`（`/search`、`/assets/{assetId}` 等）；默认 `readOnly = true`，权限与多租户 ACL 完全由企业服务端执行，本地不维护用户/角色表 |

### Linked Folder 增量扫描、`.gitignore` 守卫与 Obsidian Vault 识别

`LinkedFolderScanner` 为 `LINKED_FOLDER` 数据集提供低开销增量脏文件检测（`GET /api/knowledge/datasets/{id}/sync/status`）与流式增量同步（`POST /api/knowledge/datasets/{id}/sync`）：

- **三层忽略保护**：除加载工作区根与各级子目录 `.gitignore` 规则外，内置强制忽略 `.git`、`node_modules`、`target`、`build`、`dist`、`.harness`、`.worktrees`、`.idea`、`.vscode`、`.gradle`、`__pycache__`、`out`、`.next`、`.nuxt`、`vendor`、`.ai4j`、**`.obsidian`**、**`.trash`**、**包含 `.ai4j-wiki-managed` 哨兵文件的 Wiki 镜像子目录**（防止镜像回流死循环），以及二进制后缀与单文件超过 **20 MiB** 的文件。
- **Obsidian Vault 自动识别（`obsidianVault`）**：当关联目录根目录存在 `.obsidian/` 子目录时，`LinkedFolderScanner.isObsidianVault(...)` 自动将数据集标记为 `obsidianVault = true`；入库时通过 `ObsidianMarkdownParser` 提取 YAML Frontmatter（`aliases`、`tags`）、`[[wikilinks]]` 并零成本生成 `starterQuestions`（并秒级构建结构化 `INDEX.md`），同时 `aliases` / `tags` 直接享受 BM25F `2.0x` 字段加权。
- **快速指纹比对与可选同步重编**：优先按 `mtime` + `size` 跳过未改动文件，疑似变更再以 `sha256` 校验，精确区分 `added` / `modified` / `deleted` / `unchanged`；开启 `autoCompileWikiOnSync = true` 时可在同步完成后自动触发增量 Wiki 重编。

---

## 3. Daemon REST & SSE API 全景（V1 + V2 + V3）

`Ai4jHttpDaemonServer` 对 `/api/knowledge/**`（自动去除 `/api` 前缀路由至 `KnowledgeHttpRoutes` / `KnowledgeV2HttpRoutes` / `KnowledgeV3HttpRoutes`）统一施加 Daemon Token（`X-AI4J-Token`）401 鉴权，并支持通过查询参数 `?workspace=...` 或请求头 `X-AI4J-Workspace-Utf8` 指定多工作区路由。

### 3.1 V1 知识库与会话挂载接口

| 方法与路径 | 说明 |
| :--- | :--- |
| `GET /api/knowledge/presets` | 列出 `RagPipelineProfile` 4 大内置预设（`AUTO_ROUTING` / `TECH_DOC` / `TABULAR_DATA` / `MULTIMODAL_DOC`） |
| `POST /api/knowledge/paths/inspect` | **仅限本机回环**：供 Desktop Tauri v2 原生拖放桥接分类 OS 本地路径，返回 `exists`、`isDir`、`isObsidianVault`、`sizeBytes`、`supported` 与 `reason` |
| `GET /api/knowledge/datasets` | 列出数据集视图（支持 `?scope=PERSONAL\|WORKSPACE\|REMOTE`，含 `dirtyCount`、`documentCount`、`totalChars`、`hasWiki`、`wikiRevision`、`wikiPageCount`、`obsidianVault`、`wikiMirrorDir`、`autoCompileWikiOnSync`、`autoMountWorkspace`、`recommendedStrategy`、`starterQuestions`、`effectiveRetrievalMode`） |
| `POST /api/knowledge/datasets` | 创建本地上传库、关联目录库（自动识别 Obsidian Vault）、笔记库或远端代理库 |
| `GET \| PATCH \| PUT \| DELETE /api/knowledge/datasets/{id}` | 查询详情、更新名称/Profile/同步配置/`autoMountWorkspace`/`wikiMirrorDir`/`autoCompileWikiOnSync`（检索侧热生效，摄取侧变更自动标 `reindexRequired = true`）或删除库（同时清理会话挂载与 Wiki/Eval/凭据产物） |
| `GET /api/knowledge/datasets/{id}/documents` | 列出库内文档摘要 |
| `POST /api/knowledge/datasets/{id}/documents/upload` | 上传纯文本（`content`）、Base64 二进制（`contentBase64`）或 **本机回环直连路径（`localFilePath`，与前两者互斥且强制 `<= 20 MiB`，超限返回 HTTP `413`）** 文档（Markdown/PDF/Word/Excel/PPT/CSV 等） |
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
| `POST /api/knowledge/datasets/{id}/auto-tune/estimate` | 运行前成本预估：返回待测变体清单、影子重索引数、预估 Embedding/LLM/Judge 调用数及纯 BM25F 限域提醒 |
| `POST /api/knowledge/datasets/{id}/auto-tune` | 启动自动调优（默认 SSE 实时推 `progress` / `done` / `cancelled` / `error`，断连自动触发取消；传 `?stream=false` 返回 JSON） |
| `POST /api/knowledge/datasets/{id}/auto-tune/{runId}/cancel` | 主动取消指定 `runId` 的运行中调优任务 |
| `GET /api/knowledge/datasets/{id}/auto-tune/last` | 读取该数据集最近一次持久化的调优报告（`AutoTuneReport`） |
| `POST /api/knowledge/datasets/{id}/auto-tune/apply` | 应用胜出或指定变体的 `RagPipelineProfile`（纯检索侧参数立即 `hotApplied = true`；涉及摄取侧变更则标 `reindexRequired = true` 交由影子重建确认） |

两档调优模式的设计分工非常清晰：

- **`FAST_RETRIEVAL`（默认，零重索引）**：直接复用线上实时索引，对比基线与 4–6 组检索侧变体（混合权重 `0.35`/`0.60`/`0.80`、`topK`/`searchTopK`、纯 BM25F 宽召回、已配置时叠加 Reranker 或 Query Planner）。若尚未就绪 Embedding，则自动将搜索空间限制在纯 BM25F 参数空间内，不产生多余向量调用。
- **`DEEP_PIPELINE`（显式开启，隔离影子重建）**：对比基线、宽召回与多组切分变体（`MARKDOWN_STRUCTURE 700/120`、`PARENT_CHILD 600/100`、`TABLE_AWARE 1000/100`、`AUTO_ROUTING 1000/150`），每个重切分变体均在独立临时影子目录中建索引并在 `finally` 中彻底删除，**绝不修改线上索引**；可选开启 `useLlmJudge = true`（通过 `ModelClientRagJudge` 叠加回答忠实度与相关性评分）。对 `REMOTE` 只读库会自动拒绝调优。

### 3.3 V2/V3 Session Distill（会话级受控知识蒸馏与 `mergeToWiki`）接口

源码：`KnowledgeDistillService.java`、`KnowledgeDistillConflictAnalyzer.java`

| 方法与路径 | 说明 |
| :--- | :--- |
| `POST /api/knowledge/distill/preview` | 从指定 `sessionId`（或显式传入 `turns` 与 `lastNTurns`）抽取 1–5 张候选知识卡，调用 `KnowledgeDistiller` + `KnowledgeDistillConflictAnalyzer` 对每张卡给出 `conflictStatus`（`NONE` / `DUPLICATE` / `CONFLICT`）、匹配文档片段与原因说明。**纯只读预览，绝不写库**。 |
| `POST /api/knowledge/distill/commit` | 仅提交用户显式勾选（`selected != false`）的候选卡，写入目标可写库为 Inline Note，强制附带 `knowledgeLayer`（`EXPERIENCE` / `VERIFIED_QA`）、`sourceSessionId`、`version`、`approvedBy`、`distilledAt` 等溯源元数据。**V3 新增 `mergeToWiki: true`**：入库同时调用 `KnowledgeWikiCompiler.applyDistillPatch(...)` 合并更新对应 Wiki 页面并刷新 `INDEX.md`，返回 `wikiMerged`、`wikiRevision`、`touchedWikiSlugs` 与 `preservedHumanPages`（绝不破坏人工修订页）。 |

**`OFFICIAL_DOC` 权威保护机制**：冲突分析器不仅比对词项重叠与 Jaccard 相似度，还会专门检测候选答案与 `OFFICIAL_DOC` 权威文档之间的**数值分歧**（如超时秒数、版本阈值、参数上限不一致）；凡命中 `CONFLICT` 的候选卡默认置为未勾选（`selected = false`），必须由人工审阅修改或明确勾选后才允许提交。

### 3.4 V3 Knowledge Wiki 编译与 Obsidian 双向镜像接口

源码：`KnowledgeV3HttpRoutes.java`、`KnowledgeWikiService.java`、`KnowledgeWikiStore.java`、`ObsidianWikiMirrorService.java`

| 方法与路径 | 说明 |
| :--- | :--- |
| `GET /api/knowledge/datasets/{id}/wiki/index` | 获取当前 `INDEX.md`、页表摘要、`wikiRevision`、`recommendedStrategy`、`totalChars`（当 `totalChars <= 30,000` 时一并返回 `directContextDigest`） |
| `GET /api/knowledge/datasets/{id}/wiki/pages` | 列出该数据集全部 Wiki 页面元数据（`slug`、`title`、`aliases`、`tags`、`summary`、`humanEdited`、`conflictCount`） |
| `GET \| PUT /api/knowledge/datasets/{id}/wiki/pages/{slug}` | `GET` 读取单页 Markdown、Frontmatter、Layer 1 `[S1]` 溯源与 1-hop `[[wikilinks]]` 邻居（`?includeNeighbors=false` 可关闭邻居展开）；`PUT` 保存人工在线编辑并自动标记 `humanEdited: true`、递增 `wikiRevision`、刷新 `INDEX.md` |
| `POST /api/knowledge/datasets/{id}/wiki/estimate` | 编译前零 Token 成本预估（`{"incremental": true}`）：返回待处理/跳过文档数、预估 LLM 调用次数与输入/输出 Token 及所用编译模型 |
| `POST /api/knowledge/datasets/{id}/wiki/compile` | 触发增量或全量 LLM Wiki 编译（`incremental`、`language`）。默认返回 SSE 实时流（`progress` / `done` / `cancelled` / `error`，客户端断连自动协作取消）；传 `?stream=false` 或 `Accept: application/json` 返回 JSON |
| `POST /api/knowledge/datasets/{id}/wiki/{runId}/cancel` | 主动取消指定 `runId` 的运行中 Wiki 编译任务，保留原有已提交页面不受损 |
| `POST /api/knowledge/datasets/{id}/wiki/mirror/sync` | 执行受控 Obsidian 双向镜像同步（可传 `{"wikiMirrorDir": "..."}` 覆盖/持久化目标子目录）：先按 SHA-256 回读外部人工修订并标 `humanEdited = true`，再推送受管页面与 `INDEX.md` |

**Obsidian 双向镜像硬安全护栏（`ObsidianWikiMirrorService`）**：

- **路径禁区拦截**：严格拒绝路径中任何分段为 `.obsidian`、`.trash` 或 `.git` 的目标路径；
- **禁止污染 Vault 根目录**：若目标目录下存在 `.obsidian/` 子目录（即 Obsidian Vault 根目录），直接拒绝并提示改选独立子目录（例如 `<vault>/AI4J-Wiki`）；
- **`.ai4j-wiki-managed` 哨兵校验**：仅允许写入**空目录**（首次自动写入 `.ai4j-wiki-managed` 哨兵）或**已携带 `.ai4j-wiki-managed` 哨兵文件的受管目录**，绝不向非空未受管目录写入；
- **双向 SHA-256 人工编辑保护**：每次镜像同步或重编前，都会先将镜像目录中的 Markdown 文件与上次编译哈希比对——凡被用户在 Obsidian 中手动改写或新增的页面，一律先回读入受管 Wiki 并标为 `humanEdited = true`，确保人工成果绝不被覆盖。

### 3.5 V3 一键语义升级与模型发现接口

源码：`KnowledgeModelDiscoveryService.java`、`RagModelsConfig.java`

| 方法与路径 | 说明 |
| :--- | :--- |
| `GET /api/knowledge/models/discover` | 扫描已配置的 Chat Provider Profile（`CliProviderConfigManager`）与宿主机环境变量中支持 Embedding 的提供方，同时静默探测本机 Ollama（`GET http://127.0.0.1:11434/api/tags`，硬超时 `<= 1200ms`），识别已安装的本地向量模型（如 `nomic-embed-text`、`bge-m3`、`qwen3-embedding` 等）并给出拉取建议。**零明文密钥泄漏**：仅返回 `apiKeyConfigured`、`secretMasked` 与 `reuseProviderProfile` / `apiKeyRef` |
| `POST /api/knowledge/models/apply` | 一键应用模型配置：支持传入 `reuseProviderProfile`（后端运行时直接复用既有 Chat Provider 凭据，不向 `ragModels` 复制明文 API Key）、本机 Ollama 模型、`clearEmbedding: true` 切回纯零向量模式，以及可选的独立轻量 `wikiCompilerModel`；返回 `reindexRequired` 与 `datasetsRequiringReindex` 清单 |

### 3.6 诊断自检：`ai4j-cli doctor` 与 `GET /doctor` 知识库健康检查

知识库交互入口统一收口于 `ai4j-cli serve` 守护进程、Desktop GUI、OpenTUI 与 `ai4j-cli kb-mcp`，并通过 `ai4j-cli doctor` 及守护进程 `GET /doctor`（支持 `POST /doctor/export` 导出脱敏诊断包）提供零外网泄漏的本地知识库健康体检：

- **存储拓扑与写权限校验**：检查 `~/.ai4j/knowledge/`（及 `-Dai4j.knowledge.home` 覆写路径）下 `personal/` 与 `workspaces/<repoHash>/` 目录存在性与可写性；
- **工作区共享清单安全门禁**：校验 `<workspace>/.ai4j/knowledge.json` 的 JSON 结构、相对路径约束与零明文密钥规则，发现非法配置时明确返回告警/错误诊断项；
- **模型配置与 URL 规范体检**：核查 `ragModels` 的 Embedding / Reranker / `wikiCompilerModel` 配置与规范化 Endpoint URL（避免 `/v1/v1` 等拼接异常）、静默探测本机 Ollama 向量模型可用性，并校验 MinerU 文档解析器（`kb_mineru`：明确展示生效模式 `cloud-v4` / `cloud-lite` / `self-hosted` / `custom`、脱敏后的目标地址与 `apiKeySource`）。

### 3.7 MinerU 双路径文档解析与自托管接入（`docParser`）

AI4J Studio 知识库与文件读取管线统一通过 `DocumentParserService` / `DocumentParserMinerUClient` 解析 PDF 与 Office（`pdf`、`doc`、`docx`、`ppt`、`pptx`、`xls`、`xlsx`），在设置中心 **「文档解析与 MinerU（`docParser`）」** 中支持四条路径并按解析引擎隔离 SHA-256 磁盘缓存（开启 MinerU 后不会被旧的 `builtin` 降级缓存遮蔽）：

| 生效模式 | 配置方式 | 协议与能力 |
| :--- | :--- | :--- |
| **`cloud-v4`（云端带 API Key）** | `mineruEnabled = true`，`mineruMode = auto\|cloud`，留空 `mineruEndpoint`，填写 `mineruApiKey` 或导出环境变量 `MINERU_API_KEY` / `MINERU_TOKEN` | 调用 `mineruBaseUrl`（默认 `https://mineru.net/api/v4`）签名上传并解包 ZIP，保留完整 Markdown、页码/坐标 `LoadedLayoutBlock` 与 `MediaAsset` 图片 |
| **`cloud-lite`（云端免 API Key）** | `mineruEnabled = true`，`mineruMode = auto\|cloud`，留空 `mineruEndpoint` 且未配置 API Key | 调用 `mineruLiteBaseUrl`（默认 `https://mineru.net/api/v1/agent`）免 token 解析（不携带 `Authorization` 头，IP 限频，≤10MB/≤20 页） |
| **`self-hosted`（自托管 MinerU）** | `mineruMode = self-hosted`（或 `auto` 下 `mineruEndpoint` 指向 `.../file_parse`） | 通过 `SelfHostedMinerUDocumentLoader` multipart `POST /file_parse` 解析，同样保留 `LoadedLayoutBlock` 与 `MediaAsset` |
| **`custom`（自定义 JSON 接口）** | `mineruMode = custom`（或 `auto` 下填写非 `/file_parse` 的自定义 HTTP 地址） | 兼容 `{file_name, mime_type, content_base64}` JSON 接口 |

若 MinerU 请求失败，会自动回落至内置解析器并仅写入 `builtin` 缓存键，不会污染 MinerU 缓存。

---

## 4. 本地只读 MCP Server、KV-Cache 安全协议与外部 ACP 协同

源码：`KnowledgeMcpHandler.java`、`KnowledgeMcpWikiTools.java`、`KnowledgeMcpConfigSupport.java`、`KnowledgeMcpStdioBridge.java`、`KnowledgeWikiSessionSupport.java`、`KnowledgeSessionBinder.java`、`HarnessRuntimeOrchestrator.java`

### 4.1 严格 7 个只读工具（Streamable HTTP JSON-RPC 2.0）

守护进程直接复用现有端口挂载 `POST /api/knowledge/mcp`（`serverName = "ai4j-knowledge"`，`protocolVersion = "2025-03-26"`），无需开放额外端口，完整继承 `X-AI4J-Token` 鉴权。

服务器声明全部工具为 `readOnlyHint = true`、`destructiveHint = false`、`idempotentHint = true`，仅暴露以下 **7 个只读工具**，任何未知或写入型工具调用一律返回标准 JSON-RPC **`-32601`** 错误：

| 工具名 | 必填参数 | 可选参数 | 行为与安全约束 |
| :--- | :--- | :--- | :--- |
| `kb_list_datasets` | 无 | `scope`（`PERSONAL` / `WORKSPACE` / `REMOTE`） | 列出可读知识库元数据、文档/切片数、**`totalChars`、`hasWiki`、`wikiRevision`、`obsidianVault`、`recommendedStrategy`**、有效检索模式与当前会话挂载状态 |
| `kb_search` | `query` | `datasetIds`、`topK`（默认 `6`，上限 `30`） | 检索并返回带 `[S1]` 引用编号与坐标的片段；未传 `datasetIds` 且携带 `sessionId` 时默认检索已挂载库，并实时向 Studio 广播 `knowledge.citations` 事件 |
| `kb_grep` | `pattern` | `datasetIds`、`documentId`、`caseInsensitive`、`fixedStrings`、`contextLines`（`0`–`5`，默认 `1`）、`outputMode`（`content` \| `files_with_matches` \| `count`，默认 `content`）、`maxResults`（默认 `30`，上限 `100`） | 在已解析入库的本地/工作区文档规范化全文（含 PDF/Office/Markdown）上执行精确字面量或正则检索，支持按 `documentId` 限域与三种输出模式，与语义/BM25F `kb_search` 互补 |
| `kb_get_document` | `datasetId`、`documentId` | `offset`（默认 `0`）、`maxChars`（默认 `12000`，上限 `100000`） | 分页读取本地/工作区文档规范化全文与切片索引，内置截断提示；`REMOTE` 库返回提示改用 `kb_search` |
| `kb_get_chunk` | `datasetId`、`documentId`、`chunkId` | `neighborRadius`（默认 `1`，上限 `5`） | 读取目标切片、`startOffset`/`endOffset` 坐标、所属 `parentChunk` 及前后邻接切片 |
| **`kb_get_index`**（V3） | 无 | `datasetId`（单挂载库/单本地库时可省）、`maxChars`（默认 `12000`，上限 `100000`） | 按需读取受管 Knowledge Wiki 紧凑 `INDEX.md`；当 `totalChars <= 30,000` 时一并附带 `DIRECT_CONTEXT` 核心摘要；绝不改写 System Prompt |
| **`kb_get_wiki_page`**（V3） | `slug`（支持 slug、标题或别名） | `datasetId`、`includeNeighbors`（默认 `true`）、`maxChars`（默认 `12000`，上限 `100000`） | 读取单个 Knowledge Wiki 页面（含 Frontmatter、`> [!warning]` 冲突标注、Layer 1 `[S1]` 溯源与 1-hop `[[wikilinks]]` 邻居列表） |

### 4.2 一键接入配置与 `ai4j-cli kb-mcp` Stdio 桥接

调用 `GET /api/knowledge/mcp/config`（可附带 `?sessionId=...`）即可获得 **Claude Code**、**Codex**、**Cursor** 三个客户端的 Streamable HTTP 与 Stdio 两种配置模板（Token 统一使用 `${AI4J_DAEMON_TOKEN}` 占位符，绝不输出明文密钥）。

对于仅支持 Stdio 传输或需要进程级接入的客户端，AI4J CLI 内置了零额外依赖的轻量桥接命令 `ai4j-cli kb-mcp`（由 `Ai4jCli.java` 直接路由至 `KnowledgeMcpStdioBridge`，完整透传全部 7 个只读工具）：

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

### 4.3 KV-Cache 安全上下文协议与双轨会话协同（V3）

`KnowledgeWikiSessionSupport`、`KnowledgeSessionBinder` 与 `HarnessRuntimeOrchestrator` 严格执行 **KV-Cache 零击穿铁律**：

1. **System Prompt 100% 静态不变**：System Prompt 中**绝不嵌入**动态 `INDEX.md` 正文、文档计数、`wikiRevision` 版本号或时间戳，保证多轮长会话中模型侧 Prefix KV Cache 持续命中。
2. **尾部 Append-Only `<system-reminder>` Delta 通知**：`KnowledgeWikiSessionSupport` 按 `sessionId` 维护 `datasetId -> wikiRevision` 观测表；仅当会话挂载的知识库首次出现 Wiki 或中途因同步/重编/Distill 导致 `wikiRevision` 递增时，在当前轮次消息尾部追加 1–2 行轻量提示：
   ```text
   <system-reminder>Knowledge Wiki <datasetId> (updated, rev 2); call kb_get_index or kb_get_wiki_page if needed.</system-reminder>
   ```
   若后续轮次 Wiki 版本未变化，则返回 `null`，零额外 Token 开销。
3. **工作区默认自动挂载（`autoMountWorkspace`）**：对于没有显式保存挂载覆盖的新会话，优先自动挂载所有开启 `autoMountWorkspace = true` 的数据集，无需每开新对话手动重新挂载。
4. **原生会话与外部 ACP 对等工具能力及无缝降级**：
   - **原生 Java Coding 会话**：`TOOL_AUTO`（默认）同时绑定 `RagToolset`（`knowledge_search`、`knowledge_grep`、`knowledge_read_more`、`tabular_query`、`inspect_image`）以及 `kb_get_index`、`kb_get_wiki_page`，与外部 MCP 能力完全对齐；`PRE_RETRIEVE` 则在发给模型前自动预检索拼入 `<knowledge_context>`。
   - **外部 ACP 会话（Claude Code / Codex 等）**：在 `TOOL_AUTO` 模式下通过 ACP `session/new` 的 `mcpServers` 自动注入本机 7 工具只读 `ai4j-knowledge` HTTP MCP Server（携带 `X-AI4J-Session-Id`、`X-AI4J-Workspace-Utf8` 与 `X-AI4J-Token`）；若目标外部 ACP 运行时不支持或拒绝 `mcpServers`（抛出 `ACP RPC error:`）或切为 `PRE_RETRIEVE`，则自动无感回退到 V1 预检索注入并继续广播 `knowledge.citations` 事件。

---

## 5. AI4J Desktop GUI 交互指南（`ai4j-desktop`）

Desktop 在主导航内置独立 **知识库工作台（`KnowledgeView`）**，V3 将上手门槛降至“拖放 1 秒即用”，并与主对话流深度协同：

- **Tauri v2 原生拖放直连与 Web HTML5 降级（`KnowledgeZeroFrictionWelcome`、`KnowledgeComposerDropDialog`、`KnowledgeStarterChipsBar`）**：
  - **Desktop Tauri v2 桌面端**：监听系统级原生 `tauri://drag-drop` 拖放事件拿到真实 OS 绝对路径，交由本机回环专属的 `POST /api/knowledge/paths/inspect` 分类：拖入目录时**零拷贝**直接创建 `LINKED_FOLDER`（检测到 `.obsidian/` 自动亮起 Obsidian Vault 徽章并增量同步）；拖入文件时通过 `POST /api/knowledge/datasets/{id}/documents/upload` 的 `localFilePath` 参数直连入库（强制校验 `<= 20 MiB` 上限，避免 WebView 内存拷贝与 Base64 膨胀）。
  - **Web 浏览器开发/托管模式**：自动保留标准 HTML5 `DataTransfer` 拖放降级路径，支持 `.md` / `.pdf` / `.docx` / `.txt` / `.csv` 等文件上传。
  - 索引就绪后立即展示零成本生成的 **推荐问题胶囊**，支持一键「去对话提问」或「检索测试」。
  - 在主对话 Composer 拖入文档文件时，自动弹出轻量化分流确认：**「仅本次对话临时参考」**（作为普通附件随当前消息发送）或 **「存入知识库并自动挂载」**（可选既有知识库或自动新建并挂载到当前会话，后续随时溯源 `[S1]`）。
- **主对话统一 `#dataset` 会话快捷挂载与 `KnowledgeMountPill` 胶囊**：
  - Desktop GUI 与 OpenTUI 统一采用 **「`#dataset` 快捷挂载到当前会话」** 语义：在主对话输入框选中 `#dataset` 即刻持久化调用 `PUT /api/knowledge/sessions/{sessionId}/mount`（而非仅对单条消息临时生效）。
  - Desktop Chat Composer 工具栏内置 **`KnowledgeMountPill`** 胶囊：直观显示当前会话已挂载知识库数量与名称，支持随时点击卸载已挂载知识库，并按会话一键切换 **`TOOL_AUTO`（Agent 按需工具检索）** 与 **`PRE_RETRIEVE`（轮前自动预检索注入）** 两种检索模式。
- **通俗模式徽章与一键语义升级浮层（`KnowledgeHeaderBar`、`KnowledgeSemanticUpgradePopover`、`RagModelsSection`）**：
  - 顶栏用通俗中文/英文徽章替代 `BM25 / LEXICAL_ONLY` 术语（**本地极速模式** / **知识 Wiki 模式** / **语义增强模式**），并列展示 **Obsidian 笔记库**徽章与 **工作区自动挂载（`autoMountWorkspace`）** 开关。
  - 点击模式徽章弹出语义升级浮层：自动探测可一键复用的已有 Chat Provider（不暴露明文 API Key）与本机 Ollama 向量模型，应用后一键引导零停机影子重建；在设置中心的 `RagModelsSection` 还可单独配置轻量的 **Wiki 编译专用模型（`wikiCompilerModel`）**。
- **三栏工作台与 Knowledge Wiki 标签页（`KnowledgeWikiTab`、`KnowledgeWikiPageList`、`KnowledgeWikiPagePane`、`KnowledgeWikiMarkdown`、`KnowledgeWikiCompileBar`、`KnowledgeWikiMirrorModal`）**：
  - 中画布在「原文 / 切片 / 资产」之外新增 **「知识 Wiki」标签页**：左侧浏览 `INDEX.md` 与 Wiki 页面列表（标注人工保护锁与冲突角标），右侧渲染支持点击跳转的 `[[双链]]`、醒目 `> [!warning]` 冲突 Callout、1-hop 图谱邻居与 `[S1]` 原文溯源跳转。
  - 点击「编译知识 Wiki」先弹出 **编译前开销预估确认**，确认后展示 SSE 实时进度条并支持中途取消；支持直接在页面内点击 **「编辑页面」** 保存修订（自动加挂「人工已修订 · 受保护」徽章）；点击 **「Obsidian 镜像」** 打开受控双向同步弹窗（展示 `.ai4j-wiki-managed` 哨兵护栏与回读/推送统计，支持勾选同步后自动增量重编）。
- **V3 AI Auto-Tune 一键体检（`KnowledgeAutoTuneDrawer`、`KnowledgeAutoTuneRunPanel`、`KnowledgeAutoTuneResults`）**：
  - 在原有 `eval` / `run` / `results` 三栏之上提供 **「一键体检并优化」** 快捷入口：无评测集时自动抽样生成冷启动题目并输出通俗体检结论摘要。
- **V3 会话知识蒸馏与 `mergeToWiki`（`KnowledgeDistillModal`、`KnowledgeDistillFooter`）**：
  - 延续极简低噪原则，仅由 **会话顶栏（`WorkbenchHeader`）** 或 **全局命令面板（`Ctrl/⌘ + K`）** 触发；底栏新增 **「同步合并到知识 Wiki 页面」** 勾选框，提交时同步刷新 Wiki 与 `INDEX.md` 并保护人工修订页。
- **V3 7 工具只读 MCP 弹窗（`KnowledgeMcpModal`）**：
  - 展示回环 Endpoint、`严格只读 · 开放 7 个工具` 徽章、KV-Cache 零击穿说明，以及 **Claude Code / Codex / Cursor** × **HTTP / Stdio** 一键复制模板。

---

## 6. OpenTUI 终端工作台（`ai4j-tui`）

源码：`ai4j-tui/src/lib/kbCommands.ts`、`kbV2Commands.ts`、`kbV3Commands.ts`、`KnowledgeModal.tsx`、`KnowledgeWikiModal.tsx`、`KnowledgeModelsModal.tsx`、`KnowledgeTuneModal.tsx`、`KnowledgeDistillModal.tsx`、`KnowledgeMcpModal.tsx`、`KnowledgeMentionPopup.tsx`

### 6.1 `/kb` 命令全表（V1–V3）

| 命令 | 作用 |
| :--- | :--- |
| `/kb` | 打开交互式知识库弹窗（`KnowledgeModal`） |
| `/kb status` | 查看当前会话挂载的数据集、检索模式（`TOOL_AUTO`/`PRE_RETRIEVE`）、通俗模式徽章、文档数、脏文件数、`wiki r<N>`、`Obsidian Vault` 与 `auto-mount` 标记 |
| `/kb use <dataset>...` | 挂载一个或多个数据集（支持按 ID 或名称匹配）到当前会话 |
| `/kb off [dataset]` | 卸载指定数据集，省略参数时清空当前会话全部挂载 |
| `/kb add <path> [--dataset <id>] [--preset <AUTO_ROUTING\|TECH_DOC\|TABULAR_DATA\|MULTIMODAL_DOC>]` | 传入目录时自动创建/同步 `WORKSPACE` 作用域的 `LINKED_FOLDER`（自动识别 Obsidian Vault）；传入单文件时校验 `<= 20 MiB` 后上传至指定或当前可写本地库 |
| `/kb sync [dataset]` | 增量同步指定或全部可写关联目录库，终端底部实时渲染 SSE 行内进度条 |
| `/kb reindex [dataset]` | 对指定数据集（或省略参数时全部标记 `reindexRequired = true` 的本地库）执行原子影子重建，实时渲染 SSE 进度条，完成语义升级闭环 |
| `/kb inspect [dataset]` | 查看目标（或当前首个挂载）知识库的完整元数据、V3 通俗徽章、Pipeline 链、文档/切片/向量计数与已索引文档摘要 |
| `/kb delete <dataset>` | 删除指定知识库（远程库仅移除本地代理注册），自动清理当前会话挂载并刷新数据集列表 |
| `/kb search <query> [--dataset <id>] [--top-k <n>]` | 执行跨库检索（含 trace），打开结果列表并显示 `BM25` 或 `Hybrid/Vec` 标识、当前检索范围与耗时 |
| **`/kb wiki [dataset]`**（V3） | 打开全键盘交互式 **`KnowledgeWikiModal`** 浏览 `INDEX.md` 与 Wiki 页面 |
| **`/kb wiki index [dataset]`**（V3） | 读取并打开目标知识库的紧凑 `INDEX.md` 总览（含 `wikiRevision`、策略与镜像目录） |
| **`/kb wiki page <slug> [dataset]`**（V3） | 打开指定 `slug`（或标题/别名）的 Wiki 页面，展示正文、人工保护标识与 1-hop 关联节点 |
| **`/kb wiki compile [dataset] [--full] [--yes] [--lang <lang>]`**（V3） | 先输出增量（或 `--full` 全量）Token 成本预估并打开编译确认；附带 `--yes` 直接启动 SSE 实时编译进度 |
| **`/kb wiki mirror [dataset] [--dir <path>]`**（V3） | 执行 `.ai4j-wiki-managed` 哨兵守卫的 Obsidian 双向镜像同步（可传 `--dir` 设定/更新镜像子目录） |
| **`/kb models`**（V3） | 打开 **`KnowledgeModelsModal`** 展示当前模式、可复用 Chat Provider 预设与本机 Ollama 探测状态 |
| **`/kb models apply <provider-or-model\|clear> [--compiler <model>]`**（V3） | 一键应用探测到的 Embedding 预设（或 `clear` 切回零向量模式），支持 `--compiler` 指定独立 Wiki 编译模型 |
| **`/kb automount <dataset> on\|off`**（V3） | 开启或关闭指定数据集的工作区默认自动挂载（`autoMountWorkspace`） |
| `/kb tune [dataset] [--deep \| --fast] [--judge] [--generate-qa] [--yes]` | 打开全键盘 **`KnowledgeTuneModal`**，默认先加载历史报告与成本预估进入确认态（`--yes` 跳过确认立即开跑；`--deep` 切换 `DEEP_PIPELINE`；`--judge` 启用 LLM Judge；`--generate-qa` 自动生成评测集） |
| `/kb distill [--last N] [--dataset <id>]` | 对当前会话（或最近 `N` 轮对话）执行蒸馏预览并打开 **`KnowledgeDistillModal`**（支持按 `w` 切换 `mergeToWiki`） |
| `/kb mcp [--copy claude\|claude-stdio\|codex\|codex-stdio\|cursor\|stdio\|http]` | 打开 **`KnowledgeMcpModal`** 展示 7 工具只读 MCP 信息；附带 `--copy` 直接写入系统剪贴板 |
| `/kb help` | 显示 `/kb` 速查用法 |

### 6.2 键盘交互、`#dataset` 补全与引用导出

- **Composer `#dataset` 浮层（`KnowledgeMentionPopup`）**：与 Desktop 统一采用**会话快捷挂载**语义；在输入区键入 `#` 仅按数据集 `id`/`name` 过滤（不匹配 `scope` 字段，严格忽略 `# ` / `## ` Markdown 标题，且在 `#TODO`/`#123` 等无匹配输入时不强弹「无匹配」浮层、绝不劫持 `Esc` 或 `↑`/`↓` 历史回溯），支持在文本**任意光标居中位置**插入 `#dataset` 并用 `Tab` / `Enter` 快捷挂载。
- **6 弹窗严格互斥与异步防竞态**：`KnowledgeModal`、`KnowledgeWikiModal`、`KnowledgeModelsModal`、`KnowledgeTuneModal`、`KnowledgeDistillModal` 与 `KnowledgeMcpModal` 之间严格互斥打开（打开任意新弹窗自动关闭其余弹窗并取消进行中的异步状态），同时在 `Ctrl+P` 命令面板、`Ctrl+/` 快捷键、`Sidebar` 与 `ai4j --help` 均提供统一入口提示。
- **`KnowledgeModal`**：展示 V3 通俗模式徽章与 `reindexRequired` 提示；`Space` 挂载/卸载、`r` 增量同步（自动拦截只读库及非 `LINKED_FOLDER` 上传库并给出清晰提示）、`Shift+R` 原地影子重建、`m` 切换 `TOOL_AUTO`/`PRE_RETRIEVE`、`/` 进入检索模式（清晰展示当前检索范围，支持 `Ctrl+S` 或结果区按 `s` 在单库与全部已挂载库之间切换）。
- **`KnowledgeWikiModal`（V3）**：用 `↑`/`↓` 或 `j`/`k` 在 `INDEX.md` 与各 Wiki 页面间切换，支持 `PageUp`/`PageDown`/`Ctrl+U`/`Ctrl+D` 长正文滚动与 `1`–`9`/`l`/`Enter` 沿 `[[wikilinks]]` 跳转，按 `i` 回到 `INDEX.md`，按 `c` 触发成本预估并进入编译确认（确认态按 `y`/`Enter` 开编、`f` 切换增量/全量、`n`/`Esc` 返回；编译中按 `Esc` 立即取消服务端任务），按 `m` 执行 Obsidian 镜像同步，按 `r` 刷新，按 `Esc`/`q` 关闭。
- **`KnowledgeModelsModal`（V3）**：用 `↑`/`↓` 或 `j`/`k` 选择可复用 Chat Provider、本机 Ollama 模型或清空 Embedding 选项，按 `a`/`Enter` 一键应用，应用后若提示 `Reindex Required` 可直接按 `R`/`y` 一键重索引，按 `r` 重新探测，按 `Esc`/`q` 关闭。
- **`KnowledgeTuneModal`**：`loading` 态拦截 `d`/`r`/`g` 防止并发误触；`ready` 确认态按 `y`/`Enter` 开跑；运行中按 `Esc` 立即取消服务端调优任务；完成后用 `↑`/`↓` 或 `j`/`k` 浏览变体排名与指标增量，按 `a` 或 `Enter` 应用选中配置（`applying` 态保持底栏提示一致），若需要影子重建则按 `y`/`Enter` 确认或 `n`/`Esc` 取消。
- **`KnowledgeDistillModal`**：用 `↑`/`↓` 或 `j`/`k` 切换候选卡，按 `Space` 勾选/取消（直观标注 `NEW` / `DUPLICATE` / `CONFLICT (OFFICIAL_DOC)`），按 `w` 切换是否同步合并进 Knowledge Wiki（`mergeToWiki`），按 `e` 进入行内编辑（标题按 `Enter` 自动跳至多行 `<textarea>` 回答框，回答框支持 `Enter` 换行、`Tab` 切字段、`Ctrl+S` 保存草稿、`Esc` 取消），按 `Enter` 批量写入。
- **`KnowledgeMcpModal`**：每次重开自动重置临时复制提示与选中页签；按数字键 `1`–`6` 或 `←`/`→`/`Tab`/`Shift+Tab` 在 6 组去重模板（Claude HTTP / Codex HTTP / Claude Stdio / Codex Stdio / Cursor HTTP / Stdio JSON）间正反向切换（展示全部 7 个只读工具），按 `c` 或 `Enter` 复制，按 `Esc` 或 `q` 关闭。
- **消息流 `[S1]` 引用展开与 `/export` 导出**：默认紧凑展示前 6 条引用并在超过 6 条时标注 `"+N more"`；按 **`Ctrl+O`** 展开全部引用并显示 `sourcePath` 与 `snippet` 片段；执行 `/export` 导出 Markdown 时完整保留所有轮次的全部引用列表。

---

## 7. 继续阅读

- [本地持久化存储、Pipeline Profile、BM25F 与 Knowledge Wiki 核心](/docs/capabilities/rag/local-persistent-stores-and-profiles) — 深入了解纯 Java 8 本地存储格式、BM25F 切词加权、`ObsidianMarkdownParser`、`KnowledgeWikiCompiler` 与 `ai4j-rag` 核心引擎
- [Desktop 工作台、DockKit 与 GUI 积木插槽](/docs/products/coding-agent/desktop-gui-and-slots) — 了解桌面端整体三栏架构、DockKit 与命令面板
- [CLI / TUI 使用指南](/docs/products/coding-agent/cli-and-tui) — 了解 OpenTUI 终端工作台、快捷键与弹窗导航体系
- [MCP 与 ACP](/docs/products/coding-agent/mcp-and-acp) — 了解 MCP 工具接入与 ACP 会话协议的分层边界
