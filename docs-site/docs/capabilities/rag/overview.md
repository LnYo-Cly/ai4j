---
title: Search and RAG 总览
description: 建立 AI4J Search & RAG 的源码心智：离线私域路线 IngestionPipeline→VectorStore→Retriever→Reranker→ContextAssembler 与在线公网路线 ChatWithWebSearchEnhance 两条并行边界，以及默认骨架与可选增强的区别。
tags: [concept]
---

# Search and RAG 总览

这一章如果只写成“支持在线搜索、向量库、重排、引用”，其实还没讲到重点。
真正重要的是：**AI4J 是怎样把这些零散能力串成一条知识增强链的。**

从源码看，这一章至少有两条主分支：

- 在线开放知识增强：`ChatWithWebSearchEnhance`
- 离线私域知识增强：`IngestionPipeline -> VectorStore -> Retriever -> Reranker -> ContextAssembler`

把这两条线分开看，才不会把 Search、RAG、在线搜索、向量库混成一个词。

## 1. 先看它在 Core SDK 里的真实位置

这一章横跨的核心包，不止一个：

- `rag`
- `rag.ingestion`
- `vector.store`
- `rerank`
- `websearch`
- `document`
- `service`

这已经说明它不是单点 API，而是一组跨包协作的知识增强子系统。

## 2. 源码里真正的主装配点是什么

如果你想找“默认链路是怎么被串起来的”，最值得看的不是某个 demo，而是：

- `service/factory/AiService.java`

从这里可以直接看到几条默认装配：

```java
getIngestionPipeline(platform, vectorStore)
getRagService(platform, vectorStore)
webSearchEnhance(chatService)
getModelReranker(platform, model)
```

也就是说，Search & RAG 在 AI4J 当前代码里，并不是松散概念，而是已经被工厂层抽成了几组固定入口。

## 3. 离线 RAG 的默认主线到底是什么

如果走 `AiService.getRagService(platform, vectorStore)`，默认装配是：

```java
new DefaultRagService(
    new DenseRetriever(getEmbeddingService(platform), vectorStore),
    new NoopReranker(),
    new DefaultRagContextAssembler()
)
```

如果你需要检索前 query planning，可以走重载入口：

```java
getRagService(platform, vectorStore, queryPlanner)
getModelRagQueryPlanner(platform, model)
```

这几句代码非常关键，因为它把默认 RAG 的真实形态说透了：

- 默认检索器是 `DenseRetriever`
- 默认不做模型重排，走 `NoopReranker`
- 默认引用与上下文拼装走 `DefaultRagContextAssembler`
- 默认不做 query planning；显式传入 `RagQueryPlanner` 才会启用检索前处理，内置模型 planner 默认只做 rewrite，多策略需要显式指定

所以如果你没有显式接入 hybrid 或 model rerank，AI4J 默认给你的并不是“全功能 RAG 套餐”，而是：

**dense retrieval + no-op rerank + default citation-aware assembly**

如果你需要 BM25 或 Dense + BM25 混合召回，不是换另一个 `RagService` 工厂，而是换底层 `Retriever`：

```java
Retriever hybrid = new HybridRetriever(Arrays.asList(denseRetriever, bm25Retriever));
RagService rag = new DefaultRagService(hybrid);
```

详见 [混合检索](/docs/capabilities/rag/hybrid-retrieval)。

**图解：RAG 端到端双通道** — 摄入侧 Loader→Processor→Chunker→Embedding→VectorStore 建索引；检索侧 QueryPlanner→混合检索融合→Reranker→TokenAware 组装出 RagContext。

import useBaseUrl from '@docusaurus/useBaseUrl';

<iframe
  src={useBaseUrl('/archify/rag-end-to-end.html')}
  title="rag-end-to-end"
  style={{width: '100%', height: 940, border: '1px solid var(--ifm-color-emphasis-300)', borderRadius: 8}}
/>

<a href={useBaseUrl('/archify/rag-end-to-end.html')} target="_blank" rel="noopener noreferrer">在新窗口打开全屏大图</a>

## 4. 入库主线默认怎么跑

如果走 `AiService.getIngestionPipeline(platform, vectorStore)`，默认装配则是：

- `TextDocumentLoader`
- `TikaDocumentLoader`
- `RecursiveTextChunker(1000, 200)`
- `WhitespaceNormalizingDocumentProcessor`
- `DefaultMetadataEnricher`

需要云端解析（扫描件、公式、复杂版面 → Markdown）时，可以显式换上 `MinerUDocumentLoader`——它不在默认装配里（见 [摄取管线](/docs/capabilities/rag/ingestion-pipeline) 第 7.5 节）。

而 `IngestionPipeline` 本身会把一条 ingest 请求拆成：

1. source load
2. loaded document process
3. `RagDocument` resolve
4. chunk normalize
5. embedding batch generate
6. vector record build
7. `VectorStore.upsert(...)`

这说明 AI4J 当前的离线 RAG，不是“向量库接好了就完成”，而是一条独立 ingestion 编排链。

## 5. 在线搜索为什么不属于离线 RAG 主线

在线搜索入口是：

- `websearch/ChatWithWebSearchEnhance.java`

它的做法不是走 `Retriever`，而是包一层 `IChatService`，然后：

- 用最后一条消息做搜索 query
- 调 SearXNG
- 把搜索结果 JSON 直接拼进 prompt

所以 Online Search 的定位是：

- 实时公网补充
- prompt 级增强

而不是：

- 私域知识库检索
- chunk / vector / rerank 链的一部分

这两条线在产品层可能都会被叫“检索增强”，但在源码层是完全不同的实现路线。

## 6. 这一章里最重要的 4 个中枢对象

如果你只抓核心骨架，最值得先记住的是这 4 个：

- `IngestionPipeline`
- `VectorStore`
- `DefaultRagService`
- `ChatWithWebSearchEnhance`

它们分别对应：

- 知识如何进入系统
- 向量如何被存取
- 知识如何被召回并转成上下文
- 公开网络知识如何临时注入对话

后面的 `HybridRetriever`、`ModelReranker`、`RagTrace`、`RagCitation`，都是围绕这条主骨架展开的增强件。

## 7. 当前默认链路里哪些能力是“可选增强”

从代码看，下面这些都不是默认主线的一部分，而是你显式接入或启用企业级自动装配才有：

- `HybridRetriever`（结合 `LexicalIndexStore` 实现分布式 BM25 / 全文混合召回）
- `RagQueryPlanner`（`ModelRagQueryPlanner` / `ModelClientRagQueryPlanner`）与跨文档多跳检索 `MultiHopRagService`（CRAG 早停 + 桥接迭代 + `ai.rag.multi-hop.*` 自动装配）
- `ModelReranker`（支持文本与多模态重排）
- 组合式 `Chunker`（Markdown 结构、表格感知、大表 Schema、FAQ、Parent-Child、Contextual Prefix、规则路由、分批语义切分）
- `EntityAwareRetrievalRouter` + `ParentExpandingRetriever` + `TextRedactor` + `RagStageListener`
- `TokenAwareRagContextAssembler`（按 token budget 裁剪上下文）

这点很重要，因为很多文档会把它们写成“RAG 默认就有的完整能力”。
AI4J 当前不是这么设计的，它更像一个：

**先给你稳定骨架，再允许你逐层替换和增强（并通过 `ai.rag.*` Starter 在需要时一键装配企业级默认组合）。**

## 7.5 企业级 RAG 全景架构（M1–M4）

围绕上述核心骨架，AI4J 在 `ai4j`、`ai4j-rag`、`ai4j-agent`、`ai4j-mcp`、`ai4j-web` 与 `ai4j-spring-boot-starter` 中分层落地了完整的企业级 RAG 能力矩阵：

| 阶段 / 层级 | 核心模块与对象 | 解决的工程问题 |
| --- | --- | --- |
| **M1 · 数据底座与检索治理** | `FilterExpression` + `FilterEvaluator`（覆盖全部 8 种 `VectorStore`）、`LexicalIndexStore`（`InMemory` / `Elasticsearch` / `Postgres`）、7+ 组合式 `Chunker`、`EntityAliasRegistry` + `EntityAwareRetrievalRouter`、`ParentExpandingRetriever`、`RagConfidenceStatus`、`TextRedactor`、`RagStageListener` | 服务端多角色 ACL 与有效期过滤、跨节点分布式词法索引、防同名型号串台（如 `XR-3000` vs `XR-3000 Pro`）、小块召回大块还原、低置信度/实体歧义护栏、外发脱敏与实时阶段观测 |
| **M2 · 企业摄取与多模态双轨** | `IngestionPipeline.Builder`（`reindex` / `deleteDocument` / `previewChunks` / `IngestionProgressListener` / 有界指数退避重试）、`SelfHostedMinerUDocumentLoader`、`DoclingDocumentLoader`、`VisionDescriptionDocumentProcessor`、`DocumentChunkStore`、`MediaAssetStore`、`EmbeddingInputAdapter` | 私有化版面解析、PDF 1-based 归一化 `[0, 1]` `RagBoundingBox` 与原图 `RagMediaRef` 留存、双轨多模态（文本视觉描述检索 + 原图 VLM 精读 / 多模态向量）、原子替换与多存储同步删除 |
| **M3 · Agent / MCP / AG-UI 协同** | `RagPipeline`、`RagToolset`（`knowledge_search` / `knowledge_grep` / `knowledge_read_more` / `inspect_image` / `tabular_query`）+ 动态 `Supplier<FilterExpression>`、`RagPreRetrievalHook`、`RagMcpServerAdapter` / `RagMcpServer` 双通道 `structuredContent`、`RagAguiAdapter` + `AguiAgentStreamListener` | **KV-Cache 友好**的固定字母序 Tool Schema 与追加式预检索、LLM 侧极简 `[S1]`/`[IMG:assetId]` 文本 vs 前端侧完整坐标/媒体/引用双通道隔离、标准 AG-UI SSE 流式联动 |
| **M4 · 评测、标注、蒸馏与微调飞轮 + Spring Boot 自动装配** | `EvalDataset`（JSONL）、`SyntheticQaGenerator`、`FailureAttributionClassifier`（6 类根因）、`RagBenchmarkRunner`、`RagExperimentRunner` + `BenchmarkDiffReport`、`AuditSampler` + `HumanJudgeAgreement`、`OnlineCaseHarvester`、`KnowledgeDistiller`、`HardNegativeTripletExporter`、`IoCaptureEvalBridge` / `AgentReplayExperiment` / `SftDpoExporter`、`RagAutoConfiguration` + `RagWebAutoConfiguration`（`ai.rag.*`） | 离线回归与多变体 A/B Diff、线上反馈收割与人工抽检校准、三层知识蒸馏（`OFFICIAL_DOC` / `VERIFIED_QA` / `EXPERIENCE`）冲突门禁、检索难负样本与 Agent SFT/DPO 微调导出、零样板 Spring Boot 装配与 opt-in REST/AG-UI 接口 |

深入细节可直接跳转到：
- [摄取管线](/docs/capabilities/rag/ingestion-pipeline) 与 [分块策略](/docs/capabilities/rag/chunking-strategies)
- [混合检索](/docs/capabilities/rag/hybrid-retrieval) 与 [引用与 Trace](/docs/capabilities/rag/citations-and-trace)
- [RAG 评测](/docs/capabilities/rag/evaluation) 与 [Web SSE 协议适配与 Boot 2/3/4 Actuator](/docs/integrations/spring-boot/web-sse-and-actuator)
- [本地持久化存储、Pipeline Profile、BM25F 与 Knowledge Wiki 核心](/docs/capabilities/rag/local-persistent-stores-and-profiles)（零外部库本地持久化三件套、零向量 BM25F、`ObsidianMarkdownParser`、`KnowledgeWikiCompiler`、`RagPipelineProfile` 4 大预设，以及 [AI4J Studio 知识库（V1–V3）](/docs/products/coding-agent/knowledge-base)）

## 8. 读这一章时最该抓住哪几个边界

### 8.1 `Model Access` 不是 `Search & RAG`

`Model Access` 解决的是：

- 怎么调聊天模型
- 怎么调 embedding 模型
- 怎么调 rerank provider

`Search & RAG` 解决的是：

- 外部知识怎么进入系统
- 进入以后如何被检索、重排、引用

### 8.2 `MCP` 不是 `Search & RAG`

MCP 解决的是协议化外部能力接入。
RAG 解决的是知识检索和上下文增强。
两者可以协同，但不是同一层抽象。

### 8.3 `Agent` 也不是 `Search & RAG`

Agent 负责多步决策、工具使用、状态推进；RAG 负责给模型补知识。
把 RAG 理解成 agent 的一个知识供应层，会比把它理解成“另一个 agent runtime”更准确。

## 9. 当前实现最容易被写错的地方

### 9.1 把 Online Search 写成统一搜索框架

它当前只是 `IChatService` 包装层，不是统一 `Retriever` 体系。

### 9.2 把默认 RAG 写成“已集成重排和混合检索”

默认工厂其实是 `DenseRetriever + NoopReranker`。

### 9.3 把 Vector Store 当成唯一主角

向量库只是中间一层。没有 ingest、metadata、retriever、assembler，这条链根本不完整。

### 9.4 只用 `finalTopK` 控制上下文长度

`finalTopK` 控制的是最终 hit 数量，不是 token 数。企业 RAG 如果需要避免 context 超窗，应该显式把默认 assembler 换成 `TokenAwareRagContextAssembler`，给它一个实际可用的 context token budget。

### 9.5 把 citation 当成最终 answer grounding 证明

当前 citation 是上下文组装产物，不是“模型确实使用了该证据”的严格证明。

## 10. 推荐阅读顺序

如果你想建立最稳的源码心智模型，建议按下面顺序读：

1. [摄取管线](/docs/capabilities/rag/ingestion-pipeline)
2. [分块策略](/docs/capabilities/rag/chunking-strategies)
3. [嵌入](/docs/capabilities/rag/embedding)
4. [向量存储与后端](/docs/capabilities/rag/vector-store-and-backends)
5. [查询规划](/docs/capabilities/rag/query-planning)
6. [混合检索](/docs/capabilities/rag/hybrid-retrieval)
7. [重排](/docs/capabilities/rag/rerank)
8. [引用与 Trace](/docs/capabilities/rag/citations-and-trace)
9. [联网搜索](/docs/capabilities/rag/online-search)

这个顺序的核心逻辑是：

- 先看知识怎么进来
- 再看知识怎么被存和取
- 再看取回后怎么被修正和组装
- 最后再看公网增强这一条旁路

## 11. 这页最该记住的结论

AI4J 当前的 Search & RAG，不是一组零散功能点，而是两条并行但边界清晰的知识增强路线：

- 离线私域路线：`IngestionPipeline -> VectorStore -> Retriever -> Reranker -> ContextAssembler`
- 在线公网路线：`ChatWithWebSearchEnhance -> prompt augmentation`

默认工厂给你的骨架是能直接跑通的，但增强件并不会自动开启。
理解这条“默认骨架 + 可选增强”的结构，再看后面的页面就不会失焦。
