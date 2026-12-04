---
title: 混合检索
description: 讲清 AI4J HybridRetriever 的本质是多检索器结果融合器而非固定 Dense+BM25 套餐：默认 RRF 按排名融合，用稳定 key 去重，融合后 score 语义变化以及无 getHybridRagService 便利入口的设计原因。
tags: [concept]
---

# 混合检索
在 AI4J 里，`hybrid retrieval` 不是一个“神秘黑盒检索器”，而是一个非常具体的组合器：

- 先让多个 `Retriever` 各自出结果
- 再把这些结果做去重、融合、重排
- 最后产出一份统一的 `List<RagHit>`

这页要讲清的重点是：**AI4J 当前的 hybrid 本质上是检索结果融合，不是多阶段 agent。**

## 1. 源码入口在哪里

先看 6 个核心类：

- `rag/HybridRetriever.java`
- `rag/Retriever.java`
- `rag/DenseRetriever.java`
- `rag/Bm25Retriever.java`
- `rag/RrfFusionStrategy.java`
- `rag/RagHitSupport.java`

如果只看文档名字，你很容易把 hybrid 理解成“Dense + BM25 的固定产品能力”。但从实现看，它其实只是：

```java
public class HybridRetriever implements Retriever
```

也就是说，它仍然服从普通 `Retriever` 契约。上层 `DefaultRagService` 并不关心它里面有几个子检索器，只把它当成一个检索实现来调用。

## 2. 一次 hybrid 检索真实会经过什么链路

`HybridRetriever.retrieve(query)` 当前执行顺序很清晰：

1. 遍历构造时传入的 `retrievers`
2. 每个子 `retriever` 各自执行 `retrieve(query)`
3. 用 `RagHitSupport.prepareRetrievedHits(...)` 规范化命中结果
4. 让 `FusionStrategy` 为每个命中位置计算融合贡献值
5. 按稳定 key 合并同一命中
6. 把融合分数写回 `RagHit`
7. 按最终分数倒序排序
8. 按 `query.topK` 裁剪结果

如果你想抓主线，最该记住的是这一句：

**HybridRetriever 不负责“找知识”，它负责“合并多个找知识的结果”。**

## 3. 默认并不是“Dense + BM25 固定套餐”

构造器是：

```java
new HybridRetriever(List<Retriever> retrievers)
```

默认只给你两件事：

- 把一组 `Retriever` 组合起来
- 如果你不指定融合策略，就用 `RrfFusionStrategy`

它并不会强制要求：

- 必须有 dense
- 必须有 bm25
- 必须一稠密一稀疏

所以严格说，AI4J 的 hybrid 更准确的说法是：

**多检索器结果融合器。**

如果你只传了一个 `Retriever`，代码也能跑，只是这时“hybrid”在工程上就没有什么意义了。

### 3.1 最短怎么用

默认 RAG 是 dense embedding 检索：

```java
RagService rag = aiService.getRagService(
        PlatformType.OPENAI,
        vectorStore
);
```

如果要 BM25，就直接给 `Bm25Retriever` 一份内存 corpus：

```java
Retriever bm25 = new Bm25Retriever(bm25Corpus);
RagService rag = new DefaultRagService(bm25);
```

如果这批语料本来就来自入库管线，不必手写两份：`Bm25Retriever.fromChunks(...)` 直接把 `IngestionResult.chunks`（或任何 `List<RagChunk>`）映射成 BM25 语料，`chunkId`/`documentId`/`chunkIndex`/`pageNumber`/`sectionTitle`/`metadata` 一并带入：

```java
IngestionResult result = pipeline.ingest(request);
Retriever bm25 = Bm25Retriever.fromChunks(result.getChunks());
```

如果要 Dense + BM25 混合召回，就自己组一个 `HybridRetriever`：

```java
Retriever dense = new DenseRetriever(
        aiService.getEmbeddingService(PlatformType.OPENAI),
        vectorStore
);

Retriever bm25 = new Bm25Retriever(bm25Corpus);

Retriever hybrid = new HybridRetriever(Arrays.asList(dense, bm25));
RagService rag = new DefaultRagService(hybrid);
```

查询时仍然是普通 `rag.search(...)`：

```java
RagResult result = rag.search(RagQuery.builder()
        .query("员工医疗报销多久内提交")
        .dataset("hr-docs")
        .embeddingModel("text-embedding-3-small")
        .topK(8)
        .finalTopK(4)
        .includeTrace(true)
        .build());
```

这三种写法的选择很简单：

| 需求 | 用什么 |
| --- | --- |
| 语义相近、表达不固定 | `DenseRetriever` |
| 专有名词、错误码、制度编号、API 名称 | `Bm25Retriever` |
| 两种都重要 | `HybridRetriever(Arrays.asList(dense, bm25))` |

:::note
AI4J 现在没有 `getHybridRagService(...)` 便利入口。这样做是故意的：hybrid 需要你明确给出 BM25 corpus 和子检索器组合，先不把它藏进 `AiService`。
:::

### 3.2 和 Query Planning 一起用时

如果再加 `RagQueryPlanner`：

```java
RagService rag = new DefaultRagService(
        hybrid,
        new NoopReranker(),
        new DefaultRagContextAssembler(),
        queryPlanner
);
```

执行成本会变成：

```text
query variants × retrievers
```

例如 3 个 query variant、2 个 retriever，就是 6 次底层检索。召回质量需要时再开，不要默认开。

### 3.3 子检索器失败时怎么降级

`HybridRetriever` 是 best-effort 的：

- 某一路子 `Retriever` 抛异常时，会跳过这一路
- 只要至少一路子 `Retriever` 成功，就继续融合并返回成功结果
- 如果所有非空子 `Retriever` 都失败，才抛出第一个异常

所以 Dense + BM25 场景里，向量库短暂不可用不一定会让整次 RAG 检索失败；只要 BM25 路还能返回结果，上层 `rag.search(...)` 仍然可以继续工作。

## 4. 融合算法：RRF / RSF / DBSF

`FusionStrategy` 是融合策略的扩展点，内置三种实现，分两族：

- **按排名融合（rank-based）**：`RrfFusionStrategy` —— 只看名次，不看原始分数
- **按分数融合（score-based）**：`RsfFusionStrategy`、`DbsfFusionStrategy` —— 把原始分数归一到同一量纲再相加

它们都实现同一个接口：

```java
public interface FusionStrategy {
    List<Double> scoreContributions(List<RagHit> hits);
}
```

`HybridRetriever` 为每个子检索器的结果列表调一次 `scoreContributions(...)`，把返回的贡献值累加到去重后的命中上。

### 4.1 默认 RRF（按排名）

默认构造会走：

```java
new RrfFusionStrategy()
```

`RrfFusionStrategy` 默认 `rankConstant = 60`，贡献公式实际上是：

```java
1.0 / (rankConstant + rank)
```

也就是典型的 Reciprocal Rank Fusion 思路。

这个默认值有一个很重要的后果：

**默认 hybrid 更看重“某命中在各检索器中的名次”，而不是原始分数绝对值。**

这意味着：

- 一个 dense 分数很高但排在第 8 的命中，不一定赢得过一个 bm25 第 1 名
- 不同检索器之间不需要先把分数归一到同一量纲
- 融合更稳，但会牺牲一部分“原始相似度幅度信息”

### 4.2 RSF：相对分数归一（Relative Score Fusion）

如果你希望保留更多原始 score 语义，用 `RsfFusionStrategy`：

```java
Retriever hybrid = new HybridRetriever(
        Arrays.asList(dense, bm25),
        new RsfFusionStrategy()
);
```

它的做法是：对每个子检索器内部，把原始分数做 **min-max 归一**，映射到 `[0, 1]`：

```java
contribution = (rawScore - min) / (max - min)
```

- 该检索器里得分最高的命中拿到 1.0
- 得分最低的拿到 0.0
- 中间的按线性插值

效果：不同检索器的分数被拉到同一尺度后再相加。dense 的 0.95 和 bm25 的 12.0 不再被名次吞掉，而是按各自分布的相对位置比较。

### 4.3 DBSF：分布归一（Distribution-Based Score Fusion）

`DbsfFusionStrategy` 走得更深一步，用 **z-score + sigmoid** 归一：

```java
zScore      = (rawScore - mean) / standardDeviation
contribution = 1.0 / (1.0 + exp(-zScore))
```

```java
Retriever hybrid = new HybridRetriever(
        Arrays.asList(dense, bm25),
        new DbsfFusionStrategy()
);
```

- 先用均值和标准差把分数中心化
- 再用 sigmoid 压到 `(0, 1)`

相比 RSF，DBSF 对“个别极端高分”不那么敏感：一个离群的高分会把 RSF 的 min-max 拉偏（其他命中被压到接近 0），但 z-score + sigmoid 会把它收敛到接近 1，给其余命中留出区分度。

### 4.4 兜底：没有分数或分数无区分度时退回按排名

这是 score-based 两族最容易忽略的安全细节。

`RsfFusionStrategy` 和 `DbsfFusionStrategy` 都继承自 `AbstractScoreFusionStrategy`。当某个子检索器的结果出现以下情况，它们**不会强行做归一**，而是退回 RRF 风格的按排名贡献：

- `RagHit.score` 为 `null`
- 整组分数没有方差（全部相等，`max - min ≈ 0`）

退回的公式是：

```java
contribution = 1.0 / (rank)
```

:::note
这意味着：如果你的某一路检索器没填 `score`（例如自定义 `Retriever` 忘了给分），RSF/DBSF 不会崩，而是静默退化成“按名次”。如果你以为开了 DBSF 就一定是分数融合，结果可能和 RRF 没区别——这时先检查子检索器是否真的吐了有区分度的 `score`。
:::

### 4.5 三种策略怎么选

| 策略 | 看什么 | 适合场景 | 注意点 |
| --- | --- | --- | --- |
| `RrfFusionStrategy`（默认） | 名次 | 各检索器分数语义差异大、量纲不一致 | 丢掉原始分数幅度 |
| `RsfFusionStrategy` | 原始分数相对位置 | 分数语义可比、想保留幅度信息 | 对离群高分敏感 |
| `DbsfFusionStrategy` | 原始分数分布 | 分数分布有偏、有离群值 | 计算量略大，对极值更鲁棒 |

切换策略不需要改 retriever，只换 `HybridRetriever` 第二个参数：

```java
// 默认 RRF
new HybridRetriever(Arrays.asList(dense, bm25));

// 自定义 RRF 的 rankConstant
new HybridRetriever(Arrays.asList(dense, bm25), 40);

// 换成分数融合
new HybridRetriever(Arrays.asList(dense, bm25), new RsfFusionStrategy());
new HybridRetriever(Arrays.asList(dense, bm25), new DbsfFusionStrategy());
```

到底哪个更好，没有普适答案——它取决于你的 embedding 模型、BM25 语料分布和召回集大小。建议用 [RAG 评测](/docs/capabilities/rag/evaluation) 的 NDCG 指标在同一批标注 query 上做 A/B 对比，而不是拍脑袋选。

## 5. “同一个命中” 是怎么判定的

这是 hybrid 实现里最容易被忽略、但最影响结果质量的地方。

`HybridRetriever.keyOf(hit, fallbackIndex)` 的 key 优先级大致是：

1. `hit.id`
2. `documentId + chunkIndex`
3. `sourcePath + chunkIndex`
4. `sourceUri + chunkIndex`
5. `sourceName + sectionTitle + chunkIndex`
6. `content`
7. fallback index

这意味着 hybrid 的去重质量，非常依赖你前面 ingest 和检索阶段是否给了稳定标识。

如果你的 `RagHit`：

- 没有 `id`
- `documentId` 不稳定
- `chunkIndex` 每次切块都变
- 或者不同来源只是内容碰巧相同

那么融合结果就可能出现两种问题：

- 本该合并的命中没有合并
- 本不该合并的命中被误合并

所以 hybrid 的质量，不只是算法问题，还是 **标识设计问题**。

## 6. 融合后 `RagHit` 上哪些字段会变

融合完成后，AI4J 会写回几组关键信息：

- `retrieverSource = "hybrid"`
- `retrievalScore = bestRetrievalScore`
- `fusionScore = 累加后的融合分`
- `score = fusionScore`
- `scoreDetails = 每个子检索器的来源、排名、原始检索分、融合贡献`

这里要特别注意 `score` 的语义。

在 dense 检索时，`score` 更像向量检索分；在 rerank 后，`score` 又会被改成 rerank 分；而在 hybrid 结果里，`score` 已经变成融合后的有效分数。  
所以看 `RagHit.score` 时，永远不要脱离阶段去理解。

最稳的做法是同时看：

- `retrievalScore`
- `fusionScore`
- `rerankScore`
- `scoreDetails`

## 7. Dense 和 BM25 在这条链里各自扮演什么角色

`DenseRetriever` 的逻辑是：

1. 用 `IEmbeddingService` 为 query 生成向量
2. 调 `VectorStore.search(...)`
3. 把返回的 `VectorSearchResult` 转成 `RagHit`

它依赖：

- `query.embeddingModel`
- `query.dataset`
- 向量库里的 metadata 质量

`Bm25Retriever` 的逻辑则完全不同：

1. 基于内存 `corpus` 建局部 BM25 索引
2. 对 query 做分词
3. 计算词频、逆文档频率、长度归一化分数
4. 输出按 score 排序的命中

它不依赖 embedding，也不依赖外部向量库。

所以 hybrid 组合的真正价值不是“把两个流行名词拼起来”，而是把：

- dense 的语义召回
- sparse / bm25 的词项匹配能力

放进同一条融合链。

## 8. `topK` 到底在哪几层生效

这个点很容易理解错。

`query.topK` 在当前实现里至少会影响两层：

1. 每个子 `Retriever` 自己返回多少结果
2. `HybridRetriever` 融合后最终保留多少结果

如果后面再交给 `DefaultRagService`，还会有第三层：

3. `query.finalTopK` 在 rerank 之后再次裁剪

此外 `RagQuery.minScore` 是**召回侧阈值**：`DenseRetriever` 拿到向量库结果后，直接丢掉 `score < minScore` 的命中（无分数的命中保留不滤）。它作用在融合/rerank 之前，只裁剪 dense 相似度分数——BM25 分和融合分不与之比较（它们和相似度分不是同一量纲）。典型用途是把"向量距离很远但 topK 兜底进来"的低相关噪声在进入 context 前就截掉：

```java
RagQuery.builder().query("...").dataset("hr-docs")
        .embeddingModel("text-embedding-3-small")
        .minScore(0.72f)   // 仅 dense 相似度阈值
        .topK(8).finalTopK(4).build();
```

所以当你觉得“hybrid 召回太少”时，不要只盯着一层看。可能是：

- dense 子检索器先裁掉了
- bm25 子检索器先裁掉了
- hybrid 融合后又裁掉了
- rerank 后 `finalTopK` 再裁了一次

## 9. 企业级检索治理与扩展链

在基础 `DenseRetriever` + `Bm25Retriever` + `HybridRetriever` 之上，AI4J 为多租户、分布式、防串台与高可靠场景补充了一组可自由插拔的检索治理组件。

### 9.1 `FilterExpression` AST 与全向量库 ACL 过滤

传统 `Map<String, Object>` 只能表达扁平的等值过滤。企业级多角色 ACL（如 `allowedRoles` 命中任意角色）、文档生效/过期时间窗与复合布尔条件统一使用 `vector/store/FilterExpression.java` AST：

- 支持操作符：`eq`、`ne`、`in`、`containsAny`、`gt`、`gte`、`lt`、`lte`、`range(field, min, max)`、`and`、`or`、`not`
- 兼容迁移：`FilterExpression.fromMap(exactFilters)` 与 `FilterExpression.combine(expr, map)` 自动将旧等值 Map 与新表达式取交集（AND）
- 全后端覆盖：全部 8 种 `VectorStore`（`InMemory`、`Qdrant`、`Milvus`、`PgVector`、`Redis`、`Pinecone`、`Elasticsearch`、`Chroma`）均支持 `FilterExpression` 下推，并在本地或后端不支持特定嵌套谓词时通过 `FilterEvaluator.matches(metadata, expr)` 做 **fail-closed** 兜底过滤，杜绝越权泄漏

```java
FilterExpression aclFilter = FilterExpression.and(
        FilterExpression.eq(RagMetadataKeys.TENANT, "acme"),
        FilterExpression.containsAny(RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("hr", "manager")),
        FilterExpression.lte(RagMetadataKeys.EFFECTIVE_FROM, nowEpochMs),
        FilterExpression.or(
                FilterExpression.eq(RagMetadataKeys.STATUS, "PUBLISHED"),
                FilterExpression.eq(RagMetadataKeys.KNOWLEDGE_LAYER, "VERIFIED_QA")
        )
);

RagResult result = ragService.search(RagQuery.builder()
        .query("年假结转规则")
        .dataset("hr-docs")
        .filterExpression(aclFilter)
        .build());
```

### 9.2 分布式词法检索：`LexicalIndexStore`

单 JVM 内存列表只适合小语料或原型验证。生产环境的多租户、多副本词法召回通过 `rag/LexicalIndexStore.java` SPI 解耦，统一支持 `upsert`、`deleteByDocument`、`deleteByIds`、`deleteDataset` 与带 `FilterExpression` 的 `search`：

| 实现类 | 底层引擎 | 过滤与打分机制 | 适用场景 |
| --- | --- | --- | --- |
| `InMemoryLexicalIndexStore` | 进程内倒排索引 | 线程安全增量 BM25 + `FilterEvaluator` | 单机测试、小型私域知识库、Spring Boot 默认 `memory` 模式 |
| `ElasticsearchLexicalIndexStore` | Elasticsearch `_bulk` / `_search` / `_delete_by_query` | 原生 BM25，并将 `FilterExpression` 翻译为 ES `bool`（`term`/`terms`/`range`/`must_not`/`should`） | 大规模分布式混合检索 |
| `PostgresLexicalIndexStore` | PostgreSQL `ai4j_lexical_chunks` 表 | `to_tsvector('simple', content)` + `plainto_tsquery` + `ts_rank_cd`，结合 JSONB `metadata @>` 下推与 `FilterEvaluator` fail-closed 二次校验 | 已有 PostgreSQL / PgVector 基础设施，免额外 ES 集群 |

通过 `Bm25Retriever.fromStore(lexicalIndexStore)` 即可将任意 `LexicalIndexStore` 接入 `HybridRetriever`，并由 `IngestionPipeline` 在入库与删改时自动双写同步。

### 9.3 防跨实体/型号串台：`EntityAliasRegistry` + `EntityAwareRetrievalRouter`

在设备手册、商品参数、法规版本等知识库中，`XR-3000` 与 `XR-3000 Pro` 的文本语义极度接近，纯向量检索极易发生“问 A 答 B”。AI4J 提供两级防串台组件：

1. **`EntityAliasRegistry`**：线程安全的口语别名到规范实体映射表（例如 `"三千专业版" -> "XR-3000 Pro"`），支持**最长匹配优先**（带 span 追踪，避免在 `XR-3000 Pro` 中重复匹配出前缀 `XR-3000`），同时内置未注册字母数字型号/标准号正则抽取（如 `XR-3000S`、`STM32F407`、`GB/T-1234`）。
2. **`EntityAwareRetrievalRouter`**：装饰任意 `Retriever`，自动识别 `RagQuery.entityHints` 与 query 中的规范实体：
   - **单实体**：`Mode.BOOST_AND_PENALIZE`（默认）对匹配实体的 chunk 加权（默认 `1.35f`）、对异实体 chunk 降权（默认 `0.45f`）；`Mode.STRICT_FILTER` 直接追加 `containsAny("entityKeys", entities)` 硬过滤。
   - **多实体对比**（如 `"对比 XR-3000 和 XR-3000 Pro"`）：按实体并发执行多路受限检索并做轮询交错合并（round-robin），确保每个被对比型号都能公平进入上下文。
   - **未指明实体但命中多型号**：配合 `DefaultRagService` 检测跨实体歧义，返回 `RagConfidenceStatus.AMBIGUOUS_ENTITIES` 与 `candidateEntities` 列表，触发澄清提问而非胡乱拼接。

### 9.4 父块展开：`ParentExpandingRetriever`

当入库阶段使用 `ParentChildChunker` 时，向量库和词法库中检索命中细粒度 `CHILD` 块。在外层包一层 `ParentExpandingRetriever(delegate, documentChunkStore)` 后（需 `RagQuery.expandParent = true`）：

1. 按 `parentChunkId` 从 `DocumentChunkStore` 批量加载对应 `PARENT` 块；
2. 同一父块下的多个兄弟子块自动去重，保留最高分并重排 rank；
3. **合并所有命中子块的 `bboxes` 与 `mediaRefs`** 到展开后的父块命中上，确保前端 PDF 高亮框精确落在命中的细粒度段落而非整章，同时模型获得完整上下文。

### 9.5 置信度护栏、外发脱敏与阶段监听

- **`RagConfidenceStatus`**：每次检索结果都会给出结构化置信度状态：
  - `SUFFICIENT`：存在满足阈值的有效证据且无未消解的多实体歧义；
  - `LOW_CONFIDENCE`：无命中或最高分低于 `confidenceThreshold` / `minRerankScore`，供 `RagPipeline` 自动拒答（`autoAbstainOnLowConfidence`）或供 Agent 换词重试；
  - `AMBIGUOUS_ENTITIES`：未指明实体但召回了多个不同型号/主体，附带 `candidateEntities` 供 `RagPipeline` 或 AG-UI 前端触发反问澄清。
- **`TextRedactor`**：在将文档文本或用户 query 发往外部 Embedding / VLM / LLM 供应商前执行可插拔脱敏；内置 `TextRedactor.standardPii()` 覆盖常见 API Key（`sk-` / `AIza`）、邮箱、中国大陆手机号与 18 位身份证号，默认 `TextRedactor.noop()`。
- **`RagStageListener`**：挂接在 `RagQuery` / `DefaultRagService` 上，在 `plan`、`retrieve`、`rerank`、`assemble` 各阶段开始/结束时回调 `onStageStarted(stage)` 与 `onStageFinished(stage, elapsedMs, hitCount)`，便于后端监控与 AG-UI 实时进度推送。

## 10. 当前实现没有做什么

AI4J 的 `HybridRetriever` 本身仍然保持单一职责，它只负责多路 `Retriever` 融合，不把查询改写、重试熔断或上下文拼装塞进融合器：

- 查询改写与扩展由 `RagQueryPlanner` 负责
- 实体防串台由 `EntityAwareRetrievalRouter` 负责
- 父块还原由 `ParentExpandingRetriever` 负责
- 相关性精排由 `Reranker` 负责
- Token 预算裁剪与引用组装由 `RagContextAssembler` 负责

通过这种显式装饰器分层，你可以按需组合，而不是被迫接受一个不可拆分的黑盒。

## 11. 最容易踩坑的 4 个点

### 11.1 把默认 RRF 当成分数融合

默认实现主要吃 rank，不是吃原始 score 幅度。不要误以为 dense 的 0.91 和 bm25 的 17.4 会被直接做数值比较。

### 11.2 命中没有稳定 id

没有稳定标识，hybrid 的去重质量会明显下降，`scoreDetails` 也会变得难解释。

### 11.3 只看最终 `score`

融合后的 `score` 已经不是底层检索分。排障时一定要把 `scoreDetails` 一起看。

### 11.4 以为 hybrid 之后就不需要 rerank

hybrid 解决的是“多源召回融合”，不是“面向 query 的最终相关性排序”。这两层不是互斥关系。

## 12. 什么时候该扩展它

如果你遇到下面这些情况，就应该考虑扩展而不是硬用默认值：

- 不同检索器分数语义你想保留得更明显
- 你有域内强规则，需要按 source 设权重
- 你的命中 key 需要更稳定的业务主键
- 你想让 hybrid 兼容不止 dense/bm25 两路

扩展点主要有三个：

- 自定义 `Retriever`
- 自定义 `FusionStrategy`
- 自定义 `LexicalIndexStore` / `EntityAliasRegistry`

而不是去改 `DefaultRagService`。

## 13. 这页最该记住的结论

AI4J 的混合检索体系以 **`HybridRetriever`** 为多路融合中枢，并向外延伸出一整套可组合的企业级检索治理层：

- 多路融合：`DenseRetriever` + `Bm25Retriever`（支持内存 / Elasticsearch / PostgreSQL `LexicalIndexStore`），RRF / RSF / DBSF 可切换
- 权限与过滤：`FilterExpression` AST 覆盖全部 8 种 `VectorStore` 并由 `FilterEvaluator` fail-closed 兜底
- 质量与护栏：`EntityAwareRetrievalRouter` 防串台、`ParentExpandingRetriever` 父块还原、`RagConfidenceStatus` 护栏、`TextRedactor` 脱敏与 `RagStageListener` 实时观测

## 14. 继续阅读

- [RAG 评测](/docs/capabilities/rag/evaluation)
- [查询规划](/docs/capabilities/rag/query-planning)
- [重排](/docs/capabilities/rag/rerank)
- [引用与 Trace](/docs/capabilities/rag/citations-and-trace)
- [向量存储与后端](/docs/capabilities/rag/vector-store-and-backends)
