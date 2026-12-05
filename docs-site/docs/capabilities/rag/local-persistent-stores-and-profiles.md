---
title: 本地持久化存储、Pipeline Profile 与 RAG 2.0 调优核心
description: 深入解析纯 Java 8 零依赖本地持久化存储（LocalFileVectorStore / LocalFileLexicalIndexStore / LocalFileDocumentChunkStore / LocalFileMediaAssetStore）、版本化 RagPipelineProfile（4 大预设与热重载边界），以及 ai4j-rag 的自动实验、6 类根因归因、合成评测与受控蒸馏核心。
tags: [concept, rag, storage, evaluation]
---

# 本地持久化存储、Pipeline Profile 与 RAG 2.0 调优核心

很多 RAG 框架在“本地开发/桌面端单机运行”与“企业级服务端治理”之间存在断层：要么本地只能跑重启即丢的内存 Demo，要么上来就要部署 Qdrant + Elasticsearch + PostgreSQL 三套中间件。

AI4J 在 **纯 Java 8** 底座上补齐了这条断层，把本地持久化存储、声明式管线配置与企业级 RAG 2.0 评测/调优/蒸馏内核拆成边界清晰的两层：

| 层次 | 所属模块 | 核心类 | 解决的问题 |
| :--- | :--- | :--- | :--- |
| **零依赖本地持久化存储** | `ai4j` | `LocalFileVectorStore`、`LocalFileLexicalIndexStore`、`LocalFileDocumentChunkStore`、`LocalFileMediaAssetStore`、`LocalFileStoreSupport`、`ChunkOffsetLocator` | 不部署外部数据库即可实现持久化向量检索、CJK+Latin BM25 词法检索、全文与父子切片偏移对齐、原子影子重建 |
| **声明式管线配置** | `ai4j` | `RagPipelineProfile`（4 大内置预设 + 8 种切分策略） | 严格分离“摄取侧（需重索引）”与“检索侧（热生效）”参数，无 Embedding 自动降级纯 BM25 |
| **RAG 2.0 实验与蒸馏核心** | `ai4j-rag` | `SyntheticQaGenerator`、`FailureAttributionClassifier`、`RagExperimentRunner`、`KnowledgeDistiller` | 合成冷启动评测集、6 类根因自动归因、多变体并行实验排名 Diff、三层权威分级与冲突门禁蒸馏 |

这套能力既是纯 Java SDK 可直接复用的生产级原语，也是 [AI4J Studio 知识库（V1 + V2）](/docs/products/coding-agent/knowledge-base) 的底层引擎。

---

## 1. 纯 Java 8 零依赖本地持久化存储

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

### 1.3 `LocalFileLexicalIndexStore`（持久化 BM25 词法索引）

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/rag/LocalFileLexicalIndexStore.java`

- **零 Embedding 独立运行**：实现 `LexicalIndexStore`，内置 CJK + Latin 分词器（`DefaultTextTokenizer`）与标准 BM25 打分（默认 `k1 = 1.5`、`b = 0.75`）。即使完全不配置 Embedding 模型，也可通过 `Bm25Retriever.fromStore(lexicalStore)` 直接驱动检索。
- **落盘格式**：每 dataset 存于 `datasets/<datasetKey>/lexical.jsonl`，首行为元数据头 `{"type":"meta","schemaVersion":1,"dataset":"..."}`，后续每行为 `{"type":"chunk","chunk":{...}}`。
- **完整治理能力**：支持 `FilterEvaluator` 过滤检索、`deleteByDocument(...)`、`deleteByIds(...)`、`deleteByFilter(...)`、`deleteDataset(...)` 以及 `rebuildDatasetAtomically(...)` / `replaceDatasetFrom(...)`。

### 1.4 `LocalFileDocumentChunkStore` 与 `ChunkOffsetLocator`（全文、代际切换与字符偏移对齐）

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/rag/ingestion/LocalFileDocumentChunkStore.java` 与 `ChunkOffsetLocator.java`

- **代际指针切换（Generation-Pointer Swap）**：
  - 磁盘目录结构为 `datasets/<datasetKey>/active.json`（`schemaVersion = 1`）指向 `generations/gen_<uuid>/`，代际目录内包含 `manifest.json`（文档摘要索引与 `chunkId -> documentId` 映射）及 `docs/<docKey>.json`（`StoredDocument`，含文档元数据、规范化全文 `normalizedContent` 与有序父/子 `RagChunk` 列表）。
  - 提供 `saveDocument(...)`（全量原子替换单文档，不泄漏旧版脏元数据）、`mergeDocument(...)`（非破坏性合并切片）、`getDocument(...)`、`listDocuments(...)` 与 `rebuildDatasetAtomically(...)` / `replaceDatasetFrom(...)`（先逐文件严格校验影子代际，再原子切换 `active.json` 并清理旧代际）。
- **确定性字符偏移对齐（`ChunkOffsetLocator.locateAll`）**：
  - 写入或更新文档时自动执行两阶段定位：Pass 1 先定位 `PARENT` / `STANDALONE` / `TABLE` / `SCHEMA` 等非子块；Pass 2 将 `CHILD` 块严格约束在其所属父块区间内定位（必要时回退全文与父区间兜底）。
  - 依次采用精确子串查找、空白折叠索引回映射（`NormalizedTextIndex`）与首尾锚点匹配（对带重复表头的拆分 Markdown 表格自动跳过表头与分隔行），把最终字符区间同时写入 `chunk.charStart` / `chunk.charEnd` 与 metadata `startOffset` / `endOffset`，直接支撑前端引用精准高亮与一键跳转原文。

### 1.5 `LocalFileMediaAssetStore`（本地多模态媒体资产存储）

源码：`ai4j/src/main/java/io/github/lnyocly/ai4j/rag/ingestion/LocalFileMediaAssetStore.java`

将文档中提取的图片字节（`<key>.bin`）与 JSON 元数据 sidecar（`<key>.meta.json`，包含 `caption`、`visualDescription`、`pageNumber`、`bbox` 等）落盘到指定目录，支持按 `documentId` 清理，且在 `RagMediaRef.url` 中**只暴露安全相对/HTTP 预览 URL**，绝不泄漏本机绝对文件路径。

### 1.6 纯 Java 8 零依赖本地持久化最小示例

```java
import io.github.lnyocly.ai4j.rag.Bm25Retriever;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.LocalFileLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionPipeline;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionRequest;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;

import java.nio.file.Path;
import java.nio.file.Paths;

Path root = Paths.get(System.getProperty("user.home"), ".my-app", "kb");
LocalFileVectorStore vectorStore = new LocalFileVectorStore(root.resolve("vectors"));
LocalFileLexicalIndexStore lexicalStore = new LocalFileLexicalIndexStore(root.resolve("lexical"));
LocalFileDocumentChunkStore chunkStore = new LocalFileDocumentChunkStore(root.resolve("chunks"));

// 1. 选用内置 Profile（无 embeddingModel 时自动降级纯 BM25）
RagPipelineProfile profile = RagPipelineProfile.techDoc();

// 2. 无 Embedding 模型时可直接使用纯 BM25 词法检索；有 Embedding 时组合 HybridRetriever
RagService ragService = new DefaultRagService(Bm25Retriever.fromStore(lexicalStore));

// 3. 当需要更改切分或 Embedding 模型时，使用影子重建原子替换线上数据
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
| `TABULAR_DATA` | `tabularData()` | `TABULAR_SCHEMA` | `1200` / `0` | `5` / `20` | `0.45` | 关 / 关 | `0.25` / 关 | CSV/TSV/Markdown 报表与参数表；小表整块保留、大表生成 Schema 摘要并提升 BM25 词法权重 |
| `MULTIMODAL_DOC` | `multimodalDoc()` | `MARKDOWN_STRUCTURE` | `900` / `150` | `6` / `24` | `0.65` | 开 / 开 | `0.30` / 开 | 含图表/截图的文档；开启 `enableVisionDescription = true` 与结构化切片，配合规划与重排 |

### 2.3 切分器装配与 BM25 自动降级

- **`buildChunker()`**：根据 `ChunkerStrategy`（`AUTO_ROUTING`、`RECURSIVE`、`SENTENCE`、`MARKDOWN_STRUCTURE`、`PARENT_CHILD`、`TABLE_AWARE`、`TABULAR_SCHEMA`、`DELIMITER_QA`）自动实例化对应的 `Chunker`；例如 `PARENT_CHILD` 会自动取 `parentSize = max(chunkSize * 2, 1600)` 组合 `MarkdownStructureChunker` + `RecursiveTextChunker`。
- **`effectiveRetrievalMode()`**：当 `embeddingModel` 为空或空白时，无论配置了 `HYBRID` 还是 `DENSE_ONLY`，运行时均自动降级返回 `RetrievalMode.LEXICAL_ONLY`（纯 BM25），保证零 Embedding 环境下依然可用。

```java
RagPipelineProfile current = RagPipelineProfile.autoRouting();
RagPipelineProfile tuned = current.toBuilder()
        .topK(6)
        .searchTopK(24)
        .hybridVectorWeight(0.45d)
        .build();

// 仅改动检索参数：false（可直接热生效）
boolean needReindex = current.requiresReindex(tuned);

// 无 embeddingModel 时返回 LEXICAL_ONLY
RagPipelineProfile.RetrievalMode effective = tuned.effectiveRetrievalMode();

// 按配置构建 Chunker
Chunker chunker = tuned.buildChunker();
```

---

## 3. Enterprise RAG 2.0 自动调优与受控蒸馏核心（`ai4j-rag`）

`ai4j-rag` 模块在 Core SDK 之上封装了完整的离线评测、归因、多变体对比实验与受控蒸馏引擎，既可在服务端 CI/离线评测任务中直接调用，也是 Studio V2 Auto-Tune 与 Session Distill 的共享内核。

### 3.1 `SyntheticQaGenerator`：合成黄金评测集

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/SyntheticQaGenerator.java`

- 基于已入库的 `List<RagChunk>` 自动生成带 `expectedDocIds`、`expectedChunkIds`、`targetEntities`、`referenceAnswer` 与 `mustContain` 的 `AnnotationCase`（默认状态 `DRAFT`，来源 `SYNTHETIC`）。
- 自动识别 3 类样本：
  - **单事实问答（`single-fact-qa`）**
  - **表格/图表问答（`table-figure-qa`）**：自动检测 `mediaRefs`、Markdown 表格分隔符与图表标题
  - **跨实体对比问答（`entity-comparison`）**：当切片涵盖多个不同实体（`entityKeys` / `ENTITY_LABEL`）时自动配对生成抗串台对比题（可通过 `generateComparisonCases` 与 `maxComparisonPairs` 控制）。

### 3.2 `FailureAttributionClassifier`：6 类确定性根因归因

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/FailureAttributionClassifier.java`

按严格优先级检查预期文档/切片、初排 `trace.retrievedHits`、重排 `trace.rerankedHits`、文本约束与 LLM Judge 分数，将坏例精准归因到 `FailureAttribution`：

1. **`ENTITY_CONTAMINATION`**（最高诊断优先级）：跨实体污染或存在 `AMBIGUOUS_ENTITIES` 歧义。
2. **`RERANK_ORDER_ERROR`**：预期证据已在初排召回，但被重排器丢弃，或名次下滑且 MRR 低于阈值（默认 `minMrrThreshold = 0.5`）。
3. **`INGESTION_DEFECT`**：预期文档/切片命中但内容过短（`< 5` 字符）、缺少 `mustContain` 关键信息或上下文相关性低于阈值（默认 `minContextRelevanceThreshold = 0.6`）。
4. **`RETRIEVAL_MISS`**：预期证据未出现在最终召回中，或 Recall@K 低于阈值（默认 `minRecallThreshold = 0.5`）。
5. **`KNOWLEDGE_GAP`**：语料库缺失该事实（`expectedPresentInCorpus = false`），或无预期 ID 时结果为空 / `LOW_CONFIDENCE` / 低上下文相关性。
6. **`AGENT_OR_GEN_DEFECT`**：证据召回正常，但回答未满足 `mustContain` / `mustNotContain` 或忠实度/回答相关性低于阈值（默认 `0.7`）。
7. **`NONE`**：全部通过，无故障。

### 3.3 `RagExperimentRunner`：多变体并行实验与基线 Diff

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/RagExperimentRunner.java`

- 在同一份 `EvalDataset` 上顺序/并发执行多个命名 `RagExperimentRunner.Variant`（可包装不同 `RagPipeline` 或 `RagService`）。
- 产出 `ExperimentSuiteReport`，内置确定性多级排序规则：
  `passRate`（高优先）→ `crossEntityContaminationRate`（低优先）→ `avgNdcg` → `avgRecallAtK` → `avgMrr` → `avgFaithfulness` → `p95LatencyMs`（低优先）。
- 自动生成每个变体相对基线变体（`baselineName`）的逐 Case `BenchmarkDiffReport`，明确标出 `IMPROVED` / `REGRESSED` / `UNCHANGED` 数量与各项指标增量。

### 3.4 `KnowledgeDistiller`：三层权威分级与冲突门禁蒸馏

源码：`ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/distill/KnowledgeDistiller.java`

- **三层知识分级（`KnowledgeLayer`）**：
  - `OFFICIAL_DOC`：权威官方文档与制度（受保护基准层）；
  - `VERIFIED_QA`：人工纠偏或审核通过的标准问答；
  - `EXPERIENCE`：从会话排障中提炼的实操经验（支持 `defaultTtlMs` 有效期）。
- **完整受控流程**：
  1. `distillFromFeedback(record)` 或 `distillFromConversation(...)` 产出 `PENDING_REVIEW` 状态的 `KnowledgeCandidate`；
  2. `checkConflicts(candidate, ragService, dataset)` 优先按 `knowledgeLayer = OFFICIAL_DOC` 检索既有权威条款，命中高分（默认 `conflictScoreThreshold = 0.75`）或高词项重叠（默认 `lexicalOverlapThreshold = 0.50`）时，自动将候选标为 `CONFLICT_DETECTED` 并附带冲突 `RagCitation`；
  3. **`approveAndIngest(...)` 硬门禁**：拒绝 `REJECTED` 候选，并**强阻断未决 `CONFLICT_DETECTED` 候选**直到人工显式调用 `approve(candidate, approvedBy)`；入库时强制写入 `knowledgeLayer`、`approvedBy`、`sourceSessionId`、`expiresAt` 等溯源元数据。

### 3.5 组合实验与蒸馏最小代码骨架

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

## 4. 继续阅读

- [AI4J Studio 知识库（V1 + V2）](/docs/products/coding-agent/knowledge-base) — 上层产品化落地：Daemon API、Desktop 三栏工作台、OpenTUI `/kb`、AI Auto-Tune、Session Distill 与本地只读 MCP
- [向量存储与后端](/docs/capabilities/rag/vector-store-and-backends) — 7 种外部向量库与 `InMemoryVectorStore` / `LocalFileVectorStore` 能力对比
- [RAG 评测](/docs/capabilities/rag/evaluation) — 离线检索指标、`RagBenchmarkRunner`、人工抽检与 SFT/DPO 微调导出
- [Search and RAG 总览](/docs/capabilities/rag/overview) — 回到完整 RAG 架构全景
