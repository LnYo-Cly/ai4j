---
title: 本地持久化存储、Pipeline Profile、BM25F 与 Knowledge Wiki 核心
description: 深入解析纯 Java 8 零依赖本地持久化存储（LocalFileVectorStore / LocalFileLexicalIndexStore / LocalFileDocumentChunkStore / LocalFileMediaAssetStore）、V3 零向量 BM25F 字段加权与 ObsidianMarkdownParser、版本化 RagPipelineProfile，以及 ai4j-rag 的 Knowledge Wiki 编译器、图谱导航器、自动实验与受控蒸馏核心。
tags: [concept, rag, storage, evaluation, wiki]
---

# 本地持久化存储、Pipeline Profile、BM25F 与 Knowledge Wiki 核心

很多 RAG 框架在“本地开发/桌面端单机运行”与“企业级服务端治理”之间存在断层：要么本地只能跑重启即丢的内存 Demo，要么上来就要部署 Qdrant + Elasticsearch + PostgreSQL 三套中间件；而在普通个人用户缺少独立 Embedding API Key 的零向量场景下，传统单字段 BM25 又常因中英文混合切词、标题/别名未加权与跨文档多跳语义鸿沟而召回不佳。

AI4J 在 **纯 Java 8 零新增三方依赖** 底座上补齐了这条断层，把本地持久化存储、零向量 BM25F 与 Obsidian 解析、声明式管线配置，以及 `ai4j-rag` 的 Knowledge Wiki 编译与企业级 RAG 2.0 评测/调优/蒸馏内核拆成边界清晰的四层：

| 层次 | 所属模块 | 核心类 | 解决的问题 |
| :--- | :--- | :--- | :--- |
| **零依赖本地持久化存储** | `ai4j` | `LocalFileVectorStore`、`LocalFileLexicalIndexStore`、`LocalFileDocumentChunkStore`、`LocalFileMediaAssetStore`、`LocalFileStoreSupport`、`ChunkOffsetLocator` | 不部署外部数据库即可实现持久化向量检索、持久化 BM25F 词法检索、全文与父子切片偏移对齐、原子影子重建 |
| **零向量 BM25F、词法扩展与 Obsidian 解析（V3）** | `ai4j` | `LexicalTextAnalyzer`、`Bm25FieldSupport`、`ObsidianMarkdownParser`、`RagQueryVariantType.LEXICAL_EXPANSION` | 无 Embedding Key 时的中英/代码混合切词、四字段 BM25F 加权、零成本 Obsidian YAML Frontmatter / `[[wikilinks]]` / 推荐问题提取、纯词法查询扩展 |
| **声明式管线配置** | `ai4j` | `RagPipelineProfile`（4 大内置预设 + 8 种切分策略） | 严格分离“摄取侧（需重索引）”与“检索侧（热生效）”参数，无 Embedding 自动降级纯 BM25F |
| **Knowledge Wiki 与 RAG 2.0 调优/蒸馏核心** | `ai4j-rag` | `KnowledgeWikiCompiler`、`KnowledgeWikiMarkdownCodec`、`WikiGraphNavigator`、`SyntheticQaGenerator`、`FailureAttributionClassifier`、`RagExperimentRunner`、`KnowledgeDistiller` | 零向量结构化 Markdown Knowledge Wiki 增量编译、SHA-256 `humanEdited` 人工修订保护、`[S1]` Layer 1 溯源、自适应检索路由与多跳图谱导航，以及合成评测、6 类根因归因、并行实验与冲突门禁蒸馏 |

这套能力既是纯 Java SDK 可直接复用的生产级原语，也是 [AI4J Studio 知识库（V1–V3）](/docs/products/coding-agent/knowledge-base) 的底层引擎。

---

## 1. 纯 Java 8 零依赖本地持久化存储与零向量 BM25F

四个本地文件存储均遵循 `ai4j` 原生接口（`VectorStore`、`LexicalIndexStore`、`DocumentChunkStore`、`MediaAssetStore`），可与远端后端无缝互换，不引入 SQLite/JNI 或任何额外三方运行时依赖。

### 1.1 共享安全与原子 I/O 底座（`LocalFileStoreSupport`）

所有本地存储共用 `io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport`：

- **路径穿越与标识符强校验**：`normalizeDataset(...)`、`validateSafeIdentifier(...)` 与 `safeResolve(rootDir, segments...)` 严格拒绝 `.`、`..`、`/`、`\`、`\0` 及控制字符，并在规范化后校验结果必须位于 `rootDir` 之下。
- **大小写不敏感文件系统安全键**：`toDatasetKey(...)` 与 `toDocumentKey(...)` 将逻辑名映射为 `<slug>_<sha256前16位>`（空 dataset 固定映射为 `_default`），避免 Windows/macOS 大小写冲突与非法文件名。
- **Windows 安全的临时文件原子替换**：`atomicWriteBytes(...)` / `atomicMove(...)` 先写同目录 `.tmp` 文件，再尝试 `ATOMIC_MOVE + REPLACE_EXISTING`，遇到不支持原子移动或 Windows 瞬时 `AccessDeniedException` 时自动退避重试，异常时清理临时文件。
- **Fail-Closed 过滤编译（`compileFilter`）**：将 `FilterExpression` 与旧版 `Map<String, Object>` 编译为严格闭式谓词——缺失键、`null` 键或畸形过滤 Map 直接编译为 `MATCH_NONE`，绝不因参数异常静默放宽检索或误删数据。

### 1.2 `LocalFileVectorStore`（二进制持久化向量库）

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/vector/store/LocalFileVectorStore.java`

- **能力声明全开**：`capabilities()` 全部 6 项返回 `true`（`dataset`、`metadataFilter`、`metadataLookup`、`idLookup`、`deleteByFilter`、`returnStoredVector`）。
- **落盘格式**：每 dataset 独立存于 `datasets/<datasetKey>/vectors.bin`，文件头包含魔数 `0x41493456`（`AI4V`）与 `FORMAT_VERSION = 1`，依次记录 dataset 名、维度、记录数、float32 向量、正文与 UTF-8 JSON metadata；读入时预计算 L2 范数做精确余弦相似度打分。
- **严格维度锁与整批 Fail-Fast 校验**：`upsert(...)` 在写入磁盘或修改内存缓存前完整校验整批记录，拒绝 `null`/`NaN`/`Infinite` 及超过 `65536` 维的向量；单 dataset 锁定维度（可通过 `getDimension(dataset)` 查询），一旦新写入向量与既有维度冲突立即整批失败，不留半写入脏状态。
- **原子影子重建**：支持 `rebuildDatasetAtomically(dataset, writer)` 与 `replaceDatasetFrom(targetDataset, shadowStore, sourceDataset)`——先在 `.shadows/<uuid>/` 完整写入并反序列化校验影子二进制文件，校验通过后再持写锁原子替换线上文件与缓存。

### 1.3 `LocalFileLexicalIndexStore`、`LexicalTextAnalyzer` 与 BM25F 字段加权（V3）

源码：
- `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/LocalFileLexicalIndexStore.java`
- `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/LexicalTextAnalyzer.java`
- `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/Bm25FieldSupport.java`
- `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/Bm25Retriever.java`

V3 将本地词法存储与 `Bm25Retriever` 整体升级为 **纯 Java 8 多字段 BM25F**，即使完全不配置 Embedding API Key，也能在技术文档、代码符号与 Obsidian 笔记库上获得高精度召回：

- **中英与代码标识符混合切词（`LexicalTextAnalyzer`）**：
  - **`camelCase` / `PascalCase` 切分**：同时保留完整小写词与拆分后的子词（例如 `RagPipelineProfile` → `ragpipelineprofile`、`rag`、`pipeline`、`profile`；`HTTPServerConfig` → `httpserverconfig`、`http`、`server`、`config`），同时完整保留全大写硬件/产品型号（如 `STM32F407`）。
  - **复合连接符切分**：支持 `snake_case`、`kebab-case`、斜杠与点分标识符（例如 `XR-3000-Pro`、`GB/T-1234`、`user_profile_v2`）。
  - **CJK 单字 + 重叠双字 Bigram**：例如 `熔断降级` → `熔`、`熔断`、`断`、`断降`、`降`、`降级`、`级`，无需外置分词词典即可兼顾精确词组与召回弹性。
  - **轻量中英文停用词过滤**：内置常见中英文停用词表；若整条查询全为停用词，则自动保留原始 token 避免空查询。
- **四字段 BM25F 加权打分（`Bm25FieldSupport`）**：
  - 默认 `k1 = 1.5`、`b = 0.75`（元数据字段采用更温和的 `b * 0.5` 长度归一化）：
    - **`title`**（`title`、`docTitle`、`documentTitle`）：**`3.0x`**（`TITLE_WEIGHT`）
    - **`sectionPath`**（`sectionPath`、`sectionTitle`）：**`2.5x`**（`SECTION_WEIGHT`）
    - **`meta`**（`aliases`、`tags`、`fileName`、`sourceName`）：**`2.0x`**（`META_WEIGHT`）
    - **`content`**（正文）：**`1.0x`**（`CONTENT_WEIGHT`）
  - **向后兼容退化**：当历史记录仅包含 `content` 而无元数据字段时，BM25F 公式在代数上严格等价于经典单字段 BM25。
- **纯词法查询扩展（`RagQueryVariantType.LEXICAL_EXPANSION`）**：
  - 源码：`RagQueryVariantType.java`、`ModelRagQueryPlanner.java`、`ai4j-rag/.../ModelClientRagQueryPlanner.java`
  - 在无 Embedding 的纯词法模式下开启 Query Planner 时，规划器会生成 `LEXICAL_EXPANSION` 变体（`lexicalExpansions` / 同义词、中英术语与缩写扩展），帮助纯 BM25F 跨越中英文与口语化表达的词汇鸿沟。
- **落盘格式与治理能力**：每 dataset 存于 `datasets/<datasetKey>/lexical.jsonl`，首行为元数据头 `{"type":"meta","schemaVersion":1,"dataset":"..."}`，后续每行为 `{"type":"chunk","chunk":{...}}`；完整支持 `FilterEvaluator` 过滤检索、按文档/ID/过滤条件删除以及原子影子重建。

### 1.4 `ObsidianMarkdownParser`（Obsidian 兼容解析与零成本推荐问题，V3）

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/rag/ingestion/ObsidianMarkdownParser.java`

纯 Java 8 零依赖 Markdown/Obsidian 解析器，在文档入库与 Wiki 结构化索引构建时自动提取结构元数据：

- **YAML Frontmatter 提取**：解析文档开头的 `---` Frontmatter，提取 `title`、`tags`、`aliases`、`created`、`updated` 以及自定义标量属性，并返回去除 Frontmatter 后的 `bodyWithoutFrontmatter`（当 `title` 缺失时自动回退取首个 H1 标题）。
- **标题大纲与 `[[wikilinks]]` 扫描**：提取带字符偏移的 H1–H3 标题树以及 `[[Target]]` / `[[Target|Display]]` / `![[Embed]]` 双向链接，**严格跳过围栏代码块与行内代码**以防误识别。
- **Obsidian Callouts 兼容**：完整保留正文中 `> [!warning]`、`> [!note]`、`> [!tip]`、`> [!caution]` 等 Callout 语义块，并由 `KnowledgeWikiMarkdownCodec` 识别/生成 `> [!warning]` 冲突标注块。
- **零成本推荐问题（`suggestStarterQuestions`）**：根据文档标题与前若干 H1/H2 标题直接确定性生成 2–3 个中/英文冷启动问题（`starterQuestions`），**0 次 LLM 调用**即可支撑桌面端与工作台的开箱引导胶囊。

### 1.5 `LocalFileDocumentChunkStore` 与 `ChunkOffsetLocator`（全文、代际切换与字符偏移对齐）

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/rag/ingestion/LocalFileDocumentChunkStore.java` 与 `ChunkOffsetLocator.java`

- **代际指针切换（Generation-Pointer Swap）**：
  - 磁盘目录结构为 `datasets/<datasetKey>/active.json`（`schemaVersion = 1`）指向 `generations/gen_<uuid>/`，代际目录内包含 `manifest.json`（文档摘要索引与 `chunkId -> documentId` 映射）及 `docs/<docKey>.json`（`StoredDocument`，含文档元数据、规范化全文 `normalizedContent` 与有序父/子 `RagChunk` 列表）。
  - 提供 `saveDocument(...)`（全量原子替换单文档，不泄漏旧版脏元数据）、`mergeDocument(...)`（非破坏性合并切片）、`getDocument(...)`、`listDocuments(...)` 与 `rebuildDatasetAtomically(...)` / `replaceDatasetFrom(...)`（先逐文件严格校验影子代际，再原子切换 `active.json` 并清理旧代际）。
- **确定性字符偏移对齐（`ChunkOffsetLocator.locateAll`）**：
  - 写入或更新文档时自动执行两阶段定位：Pass 1 先定位 `PARENT` / `STANDALONE` / `TABLE` / `SCHEMA` 等非子块；Pass 2 将 `CHILD` 块严格约束在其所属父块区间内定位（必要时回退全文与父区间兜底）。
  - 依次采用精确子串查找、空白折叠索引回映射（`NormalizedTextIndex`）与首尾锚点匹配（对带重复表头的拆分 Markdown 表格自动跳过表头与分隔行），把最终字符区间同时写入 `chunk.charStart` / `chunk.charEnd` 与 metadata `startOffset` / `endOffset`，直接支撑前端引用精准高亮与一键跳转原文。

### 1.6 `LocalFileMediaAssetStore`（本地多模态媒体资产存储）

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/rag/ingestion/LocalFileMediaAssetStore.java`

将文档中提取的图片字节（`<key>.bin`）与 JSON 元数据 sidecar（`<key>.meta.json`，包含 `caption`、`visualDescription`、`pageNumber`、`bbox` 等）落盘到指定目录，支持按 `documentId` 清理，且在 `RagMediaRef.url` 中**只暴露安全相对/HTTP 预览 URL**，绝不泄漏本机绝对文件路径。

### 1.7 纯 Java 8 零依赖本地持久化最小示例

```java
import io.github.lnyocly.ai4j.rag.Bm25Retriever;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.LocalFileLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.ObsidianMarkdownParser;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

Path root = Paths.get(System.getProperty("user.home"), ".my-app", "kb");
LocalFileVectorStore vectorStore = new LocalFileVectorStore(root.resolve("vectors"));
LocalFileLexicalIndexStore lexicalStore = new LocalFileLexicalIndexStore(root.resolve("lexical"));
LocalFileDocumentChunkStore chunkStore = new LocalFileDocumentChunkStore(root.resolve("chunks"));

// 1. 选用内置 Profile（无 embeddingModel 时自动降级纯 BM25F）
RagPipelineProfile profile = RagPipelineProfile.techDoc();

// 2. 解析 Obsidian Markdown 的 aliases / tags / [[wikilinks]] 并零成本生成推荐问题
ObsidianMarkdownParser.ParsedDocument parsed = ObsidianMarkdownParser.parse(markdownText);
List<String> starterQuestions = ObsidianMarkdownParser.suggestStarterQuestions(parsed, "架构设计", "zh");

// 3. 无 Embedding 模型时直接使用 BM25F 词法检索；有 Embedding 时组合 HybridRetriever
RagService ragService = new DefaultRagService(Bm25Retriever.fromStore(lexicalStore));

// 4. 当需要更改切分或 Embedding 模型时，使用影子重建原子替换线上数据
vectorStore.rebuildDatasetAtomically("docs", (shadowStore, dataset) -> {
    // 将新生成的向量批量 upsert 到 shadowStore，任何异常都会保留原线上数据不受影响
});
```

---

## 2. `RagPipelineProfile`：版本化管线配置与 4 大预设

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/rag/RagPipelineProfile.java`

`RagPipelineProfile`（`CURRENT_SCHEMA_VERSION = 1`）是可 Jackson 序列化（`toJson()` / `fromJson(String)`）的统一管线规格对象，核心价值在于**用代码契约把“需要重建索引的变更”与“可热重载的检索调参”彻底分开**。

### 2.1 摄取侧 vs 检索侧边界：`requiresReindex(...)`

调用 `currentProfile.requiresReindex(nextProfile)` 时：

| 配置分组 | 字段清单 | 变更影响 |
| :--- | :--- | :--- |
| **摄取侧（Ingestion-Side）** | `preset`、`chunker`、`chunkSize`、`chunkOverlap`、`embeddingModel`、`embeddingDimensions`、`enableVisionDescription`、`enableRedactor` | 任一字段变化即返回 `true`，必须触发影子重建（Shadow Reindex）以保持索引一致性 |
| **检索侧（Retrieval-Side）** | `retrievalMode`、`topK`、`searchTopK`、`hybridVectorWeight`、`enableQueryPlanner`、`enableReranker`、`rerankerModel`、`confidenceThreshold`、`autoAbstain` | 全部变化均返回 `false`，**零成本热生效**，无需重新切分或重算向量 |

### 2.2 四大内置预设对比

可通过静态工厂方法或 `RagPipelineProfile.forPreset(Preset)` 获取：

| 预设枚举（`Preset`） | 工厂方法 | 默认切分策略（`chunker`） | `chunkSize` / `overlap` | `topK` / `searchTopK` | `hybridVectorWeight` | Query Planner / Reranker | `confidenceThreshold` / `autoAbstain` | 适用场景 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `AUTO_ROUTING` | `autoRouting()` | `AUTO_ROUTING` | `1000` / `150` | `5` / `20` | `0.60` | 关 / 关 | `0.25` / 关 | 通用默认；自动路由大表格（`TabularSchemaChunker`）、Markdown 标题文档（`MarkdownStructureChunker`）与普通文本（`TableAwareChunker`） |
| `TECH_DOC` | `techDoc()` | `PARENT_CHILD` | `800` / `120` | `6` / `24` | `0.55` | 开 / 开 | `0.30` / 开 | 技术文档与产品手册；父子切片还原完整上下文，兼顾型号/错误码词法精确召回与低置信度拒答 |
| `TABULAR_DATA` | `tabularData()` | `TABULAR_SCHEMA` | `1200` / `0` | `5` / `20` | `0.45` | 关 / 关 | `0.25` / 关 | CSV/TSV/Markdown 报表与参数表；小表整块保留、大表生成 Schema 摘要并提升 BM25F 词法权重 |
| `MULTIMODAL_DOC` | `multimodalDoc()` | `MARKDOWN_STRUCTURE` | `900` / `150` | `6` / `24` | `0.65` | 开 / 开 | `0.30` / 开 | 含图表/截图的文档；开启 `enableVisionDescription = true` 与结构化切片，配合规划与重排 |

### 2.3 切分器装配与 BM25F 自动降级

- **`buildChunker()`**：根据 `ChunkerStrategy`（`AUTO_ROUTING`、`RECURSIVE`、`SENTENCE`、`MARKDOWN_STRUCTURE`、`PARENT_CHILD`、`TABLE_AWARE`、`TABULAR_SCHEMA`、`DELIMITER_QA`）自动实例化对应的 `Chunker`；例如 `PARENT_CHILD` 会自动取 `parentSize = max(chunkSize * 2, 1600)` 组合 `MarkdownStructureChunker` + `RecursiveTextChunker`。
- **`effectiveRetrievalMode()`**：当 `embeddingModel` 为空或空白时，无论配置了 `HYBRID` 还是 `DENSE_ONLY`，运行时均自动降级返回 `RetrievalMode.LEXICAL_ONLY`（纯 BM25F），保证零 Embedding 环境下依然可用。

```java
RagPipelineProfile current = RagPipelineProfile.autoRouting();
RagPipelineProfile tuned = current.toBuilder()
        .topK(6)
        .searchTopK(24)
        .hybridVectorWeight(0.45d)
        .build();

// 仅改动检索参数：false（可直接热生效）
boolean needReindex = current.requiresReindex(tuned);

// 无 embeddingModel 时返回 LEXICAL_ONLY（走 BM25F）
RagPipelineProfile.RetrievalMode effective = tuned.effectiveRetrievalMode();

// 按配置构建 Chunker
Chunker chunker = tuned.buildChunker();
```

---

## 3. Knowledge Wiki 编译器与图谱导航器（`ai4j-rag`，V3）

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/wiki/`
核心类：`KnowledgeWikiCompiler`、`KnowledgeWikiMarkdownCodec`、`WikiGraphNavigator`、`KnowledgeWikiModels`、`KnowledgeWikiPrompts`、`KnowledgeWikiCompileSupport`

针对“没有向量数据库 / Embedding Key，但需要跨文档多跳理解与知识综合”的场景，`ai4j-rag` 提供了纯 Java 8 的 **Knowledge Wiki 编译与导航引擎**，将原始文档预编译为带 YAML Frontmatter、`[[wikilinks]]`、`> [!warning]` 冲突标注与 `[S1]` Layer 1 原文溯源的 Obsidian 兼容 Markdown 百科。

### 3.1 `KnowledgeWikiCompiler`：结构索引、增量编译与人工修订保护

- **零 Token 结构化骨架（`buildStructuralIndex`）**：不消耗任何 LLM Token，直接从 Markdown / Obsidian 文档的标题、`aliases`、`tags` 与 `[[wikilinks]]` 秒级构建初始 `INDEX.md`、`WikiManifest` 与页面骨架。
- **编译前成本预估（`estimateCompile`）**：基于 `WikiManifest.sourceSha256ByDocId` 做 SHA-256 增量比对，零模型调用即可输出 `WikiCompileEstimate`（`totalDocs`、`docsToProcess`、`docsSkipped`、`estimatedLlmCalls`、`estimatedInputTokens`、`estimatedOutputTokens`、`totalSourceChars` 与 `recommendedStrategy`）。
- **SHA-256 增量 LLM 编译（`compile`）**：
  - 接收 `ModelClient`、`model`、`WikiCompileRequest`（默认 `incremental = true`、`maxPages = 40`、`maxBatchChars = 12000`）、进度回调 `Consumer<WikiCompileProgress>` 与协作式取消标志 `AtomicBoolean cancelled`；
  - 增量模式下自动跳过 SHA-256 未变更的源文档，按批综合概念/主题页面，每条结论附带 **Layer 1 `[S1]` 溯源引用**（`WikiSourceCitation`，记录 `documentId`、`sourceName`、`startOffset`、`endOffset`、`excerpt`），检测到多源数值或规则矛盾时自动插入 `> [!warning]` 冲突标注；
  - **严格的 `humanEdited` 保护**：凡 Frontmatter 标记 `human_edited: true` 或落盘 SHA-256 相对上次编译发生漂移的页面，增量重编**绝不静默覆盖人工正文**，而是将新发现的候选补充写入页面末尾的 `<!-- ai4j:wiki-proposed-update-start -->` … `<!-- ai4j:wiki-proposed-update-end -->` 保护区块中，并递增 `preservedHumanPageCount`。
- **Distill 合并补丁（`applyDistillPatch`）**：将审批通过的 `KnowledgeCandidate` 自动合入匹配的 Wiki 页面（或新建主题页），对 `humanEdited = true` 页面采用非破坏性追加并刷新 `INDEX.md`，返回 `WikiDistillPatchResult`。

### 3.2 `KnowledgeWikiMarkdownCodec`：确定性 Obsidian Markdown 编解码

- `renderPageMarkdown(WikiPage)` / `parsePageMarkdown(slug, rawMarkdown, expectedSha256)`：确定性序列化与反序列化包含 `title`、`aliases`、`tags`、`wiki_revision`、`human_edited`、`updated_at`、`sources` 的 YAML Frontmatter、`## Sources` 中的 `- [S1]` 溯源列表以及 `> [!warning]` 冲突区块；并在解析时通过 SHA-256 比对自动判定外部人工修改。
- `renderIndexMarkdown(...)`：生成结构紧凑、适合 Agent 按需读取的 `INDEX.md` 总览表（含摘要、别名、冲突数与人工保护标记）。
- `slugify(raw)` 与 `sha256Hex(text)`：统一规范化中英文 Slug（截断 80 字符、防 `.` / `..` 路径穿越）与 LF 换行符一致的 SHA-256 哈希。

### 3.3 `WikiGraphNavigator`：自适应检索路由与双向链接图谱

- **自适应检索策略路由（`WikiGraphNavigator.recommendStrategy(totalChars, hasCompiledWiki, hasEmbedding)`）**：
  - `totalChars <= 30,000`（`DIRECT_CONTEXT_CHAR_THRESHOLD`）→ `WikiStrategy.DIRECT_CONTEXT`（小体量语料直接返回核心上下文摘要）；
  - 存在已编译 Wiki 页面 → `WikiStrategy.WIKI_INDEX`（优先通过 `INDEX.md` + `[[wikilinks]]` 多跳导航）；
  - 其余情况 → `WikiStrategy.HYBRID_OR_BM25`（走本地 BM25F 或 Hybrid 混合检索）。
- **双向图谱遍历**：通过 `fromPages(...)` / `fromPagesAndSources(...)` 统一索引 Wiki 页面与 Obsidian 原始文档的标题、Slug 与 `aliases`，提供 `resolveNodeSlug(...)`、`outbound(slug)`、`backlinks(slug)`、确定性 BFS `neighbors(slug, maxDepth)` 与 `relatedPages(slug, maxDepth)`。

### 3.4 Knowledge Wiki 最小代码骨架

```java
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiCompiler;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.*;
import io.github.lnyocly.ai4j.rag.wiki.WikiGraphNavigator;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();

// 1. 零 Token 秒级构建结构化 INDEX.md 与双链骨架
WikiCompileResult structural = compiler.buildStructuralIndex("arch-kb", "Architecture", sourceDocs, null);

// 2. 编译前增量成本预估（SHA-256 跳过未变更文档）
WikiCompileEstimate estimate = compiler.estimateCompile(sourceDocs, structural.getManifest(), true);

// 3. 显式触发增量 LLM Wiki 编译（支持进度回调、协作取消与 humanEdited 保护）
WikiCompileRequest request = WikiCompileRequest.builder()
        .datasetId("arch-kb")
        .datasetName("Architecture")
        .sources(sourceDocs)
        .incremental(true)
        .build();
WikiCompileResult compiled = compiler.compile(
        modelClient, "gpt-4o-mini", request,
        structural.getManifest(), structural.getPages(),
        progress -> System.out.println(progress.getPhase() + " " + progress.getProgressPercent() + "%"),
        new AtomicBoolean(false)
);

// 4. 自适应策略路由 + 1-hop 双向链接邻居导航
WikiStrategy strategy = WikiGraphNavigator.recommendStrategy(estimate.getTotalSourceChars(), true, false);
WikiGraphNavigator nav = WikiGraphNavigator.fromPages(compiled.getPages().values());
List<WikiPage> related = nav.relatedPages("rag-pipeline", 1);
```

---

## 4. Enterprise RAG 2.0 自动调优与受控蒸馏核心（`ai4j-rag`）

`ai4j-rag` 模块在 Core SDK 之上封装了完整的离线评测、归因、多变体对比实验与受控蒸馏引擎，既可在服务端 CI/离线评测任务中直接调用，也是 Studio Auto-Tune 与 Session Distill 的共享内核。

### 4.1 `SyntheticQaGenerator`：合成黄金评测集

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/SyntheticQaGenerator.java`

- 基于已入库的 `List<RagChunk>` 自动生成带 `expectedDocIds`、`expectedChunkIds`、`targetEntities`、`referenceAnswer` 与 `mustContain` 的 `AnnotationCase`（默认状态 `DRAFT`，来源 `SYNTHETIC`）。
- 自动识别 3 类样本：
  - **单事实问答（`single-fact-qa`）**
  - **表格/图表问答（`table-figure-qa`）**：自动检测 `mediaRefs`、Markdown 表格分隔符与图表标题
  - **跨实体对比问答（`entity-comparison`）**：当切片涵盖多个不同实体（`entityKeys` / `ENTITY_LABEL`）时自动配对生成抗串台对比题（可通过 `generateComparisonCases` 与 `maxComparisonPairs` 控制）。

### 4.2 `FailureAttributionClassifier`：6 类确定性根因归因

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/FailureAttributionClassifier.java`

按严格优先级检查预期文档/切片、初排 `trace.retrievedHits`、重排 `trace.rerankedHits`、文本约束与 LLM Judge 分数，将坏例精准归因到 `FailureAttribution`：

1. **`ENTITY_CONTAMINATION`**（最高诊断优先级）：跨实体污染或存在 `AMBIGUOUS_ENTITIES` 歧义。
2. **`RERANK_ORDER_ERROR`**：预期证据已在初排召回，但被重排器丢弃，或名次下滑且 MRR 低于阈值（默认 `minMrrThreshold = 0.5`）。
3. **`INGESTION_DEFECT`**：预期文档/切片命中但内容过短（`< 5` 字符）、缺少 `mustContain` 关键信息或上下文相关性低于阈值（默认 `minContextRelevanceThreshold = 0.6`）。
4. **`RETRIEVAL_MISS`**：预期证据未出现在最终召回中，或 Recall@K 低于阈值（默认 `minRecallThreshold = 0.5`）。
5. **`KNOWLEDGE_GAP`**：语料库缺失该事实（`expectedPresentInCorpus = false`），或无预期 ID 时结果为空 / `LOW_CONFIDENCE` / 低上下文相关性。
6. **`AGENT_OR_GEN_DEFECT`**：证据召回正常，但回答未满足 `mustContain` / `mustNotContain` 或忠实度/回答相关性低于阈值（默认 `0.7`）。
7. **`NONE`**：全部通过，无故障。

### 4.3 `RagExperimentRunner`：多变体并行实验与基线 Diff

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/RagExperimentRunner.java`

- 在同一份 `EvalDataset` 上顺序/并发执行多个命名 `RagExperimentRunner.Variant`（可包装不同 `RagPipeline` 或 `RagService`）。
- 产出 `ExperimentSuiteReport`，内置确定性多级排序规则：
  `passRate`（高优先）→ `crossEntityContaminationRate`（低优先）→ `avgNdcg` → `avgRecallAtK` → `avgMrr` → `avgFaithfulness` → `p95LatencyMs`（低优先）。
- 自动生成每个变体相对基线变体（`baselineName`）的逐 Case `BenchmarkDiffReport`，明确标出 `IMPROVED` / `REGRESSED` / `UNCHANGED` 数量与各项指标增量。

### 4.4 `KnowledgeDistiller`：三层权威分级与冲突门禁蒸馏

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/distill/KnowledgeDistiller.java`

- **三层知识分级（`KnowledgeLayer`）**：
  - `OFFICIAL_DOC`：权威官方文档与制度（受保护基准层）；
  - `VERIFIED_QA`：人工纠偏或审核通过的标准问答；
  - `EXPERIENCE`：从会话排障中提炼的实操经验（支持 `defaultTtlMs` 有效期）。
- **完整受控流程**：
  1. `distillFromFeedback(record)` 或 `distillFromConversation(...)` 产出 `PENDING_REVIEW` 状态的 `KnowledgeCandidate`；
  2. `checkConflicts(candidate, ragService, dataset)` 优先按 `knowledgeLayer = OFFICIAL_DOC` 检索既有权威条款，命中高分（默认 `conflictScoreThreshold = 0.75`）或高词项重叠（默认 `lexicalOverlapThreshold = 0.50`）时，自动将候选标为 `CONFLICT_DETECTED` 并附带冲突 `RagCitation`；
  3. **`approveAndIngest(...)` 硬门禁**：拒绝 `REJECTED` 候选，并**强阻断未决 `CONFLICT_DETECTED` 候选**直到人工显式调用 `approve(candidate, approvedBy)`；入库时强制写入 `knowledgeLayer`、`approvedBy`、`sourceSessionId`、`expiresAt` 等溯源元数据，并可进一步通过 `KnowledgeWikiCompiler.applyDistillPatch(...)` 合并进 Knowledge Wiki。

### 4.5 组合实验与蒸馏最小代码骨架

```java
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.eval.AnnotationCase;
import io.github.lnyocly.ai4j.rag.eval.EvalDataset;
import io.github.lnyocly.ai4j.rag.eval.FailureAttributionClassifier;
import io.github.lnyocly.ai4j.rag.eval.RagExperimentRunner;
import io.github.lnyocly.ai4j.rag.eval.SyntheticQaGenerator;

import java.util.Arrays;
import java.util.List;

// 1. 冷启动合成评测集
SyntheticQaGenerator generator = SyntheticQaGenerator.builder()
        .chatService(chatService)
        .model("gpt-4o-mini")
        .maxCasesPerChunk(2)
        .build();
List<AnnotationCase> seeds = generator.generate(chunks, "product-docs");

// 2. 多变体对比实验 + 6 类根因归因
RagExperimentRunner runner = RagExperimentRunner.builder()
        .attributionClassifier(FailureAttributionClassifier.builder().build())
        .concurrency(4)
        .defaultDataset("product-docs")
        .build();

RagExperimentRunner.ExperimentSuiteReport suite = runner.run(
        evalDataset,
        Arrays.asList(
                RagExperimentRunner.Variant.builder().name("baseline").ragService(baselineRag).build(),
                RagExperimentRunner.Variant.builder().name("hybrid-rerank").ragService(tunedRag).build()
        ),
        "baseline"
);

// 3. 受控知识蒸馏 + OFFICIAL_DOC 冲突检测门禁
KnowledgeDistiller distiller = KnowledgeDistiller.builder()
        .conflictScoreThreshold(0.65f)
        .lexicalOverlapThreshold(0.40d)
        .build();
KnowledgeCandidate cand = distiller.distillFromConversation(
        "sess-01", question, answer, entities, chatService, "gpt-4o-mini");
distiller.checkConflicts(cand, baselineRag, "product-docs");
if (cand.getStatus() != KnowledgeCandidate.Status.CONFLICT_DETECTED) {
    distiller.approveAndIngest(cand, "reviewer@acme.com", ragPipeline, "product-docs", "text-embedding-3-small");
}
```

---

## 5. 继续阅读

- [AI4J Studio 知识库（V1–V3）](/docs/products/coding-agent/knowledge-base) — 上层产品化落地：零向量 4 档路由、受管 Knowledge Wiki、Obsidian 双向镜像、KV-Cache 安全协议、7 工具只读 MCP、一键模型探测与 Desktop/OpenTUI 工作流
- [向量存储与后端](/docs/capabilities/rag/vector-store-and-backends) — 7 种外部向量库与 `InMemoryVectorStore` / `LocalFileVectorStore` 能力对比
- [RAG 评测](/docs/capabilities/rag/evaluation) — 离线检索指标、`RagBenchmarkRunner`、人工抽检与 SFT/DPO 微调导出
- [Search and RAG 总览](/docs/capabilities/rag/overview) — 回到完整 RAG 架构全景
