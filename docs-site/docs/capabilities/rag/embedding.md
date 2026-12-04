---
title: 嵌入
description: 讲清 AI4J embedding 层的薄接口与强约束：它统一 provider 调用但只支持 OPENAI/OLLAMA，ingest 与 query 必须使用同一模型，混用不会被框架自动阻止，是索引级协议的一部分。
tags: [concept]
---

# 嵌入
在 AI4J 当前实现里，`embedding` 不是一个孤立 API，而是离线 RAG 两端都在依赖的公共底座：

- ingest 时，它把 chunk 变成向量
- query 时，它把问题变成向量

如果这一层理解得不准，你后面看 `DenseRetriever`、`IngestionPipeline`、`VectorStore` 都会失真。

## 1. 抽象入口其实非常薄

统一接口只有一个：

- `service/IEmbeddingService.java`

签名也很克制：

```java
EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq)
EmbeddingResponse embedding(Embedding embeddingReq)
```

这意味着 AI4J 在 embedding 层的设计取向是：

- 统一输入输出结构
- 把 provider 差异压到实现类
- 不在接口层提前引入 RAG 语义

也就是说，embedding 层本身并不知道：

- dataset 是什么
- chunk 是什么
- 检索要怎么做

它只负责“把输入文本转成向量”。

## 2. 当前工厂默认支持哪些 embedding provider

`AiService.getEmbeddingService(platform)` 目前支持：

- `OPENAI`、`OLLAMA`：原生实现
- `ZHIPU`、`DOUBAO`、`DASHSCOPE`、`JINA`、`BAICHUAN`、`MINIMAX`：复用各平台 config 的 `apiHost`/`apiKey`，走其 OpenAI 兼容 embeddings 端点（智谱取 `ZhipuConfig.embeddingUrl`，其余按各平台兼容路径）

这一点很值得在文档里讲透，因为它和聊天模型支持面并不一致。  
也就是说，AI4J 当前平台支持面里：

- chat provider 比 embedding provider 更多
- rerank provider 又是另一套支持集合
- `DEEPSEEK`、`MOONSHOT`、`GROK` 等平台不提供公开 embedding 端点，工厂会明确抛 `IllegalArgumentException`

所以“这个平台能聊天”并不等于“这个平台也能直接作为 embedding 提供方”。

### 2.1 可以配置默认 embedding model，请求级仍优先

`DenseRetriever` 和 `IngestionPipeline` 都支持构造器注入默认模型：

```java
new DenseRetriever(embeddingService, vectorStore, "text-embedding-3-small");
new IngestionPipeline(embeddingService, vectorStore,
        loaders, chunker, processors, enrichers, "text-embedding-3-small");
```

优先级规则是固定的：**`RagQuery.embeddingModel` / `IngestionRequest.embeddingModel` 显式值 > 构造器默认值 > 都没有则抛 `embeddingModel is required`**。同一个知识库反复 ingest/检索时不必每个请求都重复写模型名。

## 3. embedding 在 ingest 链里是怎么被调用的

真正把 embedding 接进入库主线的是：

- `rag/ingestion/IngestionPipeline.java`

在 `buildRecords(...)` 前，它会先做：

```java
List<List<Float>> vectors = embed(contents, request.getEmbeddingModel(), request.getBatchSize());
```

这个 `embed(...)` 方法有几个很关键的实现细节：

- 默认批大小 `DEFAULT_BATCH_SIZE = 32`
- 每批把 `List<String>` 作为一次 `Embedding.input` 发送
- 从 `EmbeddingResponse.data` 中按 `EmbeddingObject.index` 重新组装顺序
- 如果返回数量不足，会直接抛异常

这说明 AI4J 当前的 ingest embedding 不是“来一个 chunk 打一次请求”，而是已经做了基础批处理和顺序恢复。

## 4. 为什么 `EmbeddingObject.index` 很关键

`IngestionPipeline.extractEmbeddings(...)` 会把 provider 返回结果按 `index` 放回原顺序。

这个实现细节决定了：

- provider 可以按 batch 返回多个向量
- 但最终必须能恢复到原请求文本顺序

如果返回里：

- `index` 缺失过多
- 向量数量少于 batch 大小
- 某个 index 缺向量

当前实现都会抛 `IllegalStateException`。

这比“静默跳过坏数据”更严格，但对 RAG ingest 是正确取向，因为：

- 一旦向量顺序错位
- 后面的 `VectorRecord` 就会把错误向量写到错误 chunk 上

这种错比直接失败更难查。

## 5. embedding 在 query 链里是怎么被调用的

查询侧真正使用 embedding 的是：

- `rag/DenseRetriever.java`

它会：

1. 校验 `query.query` 非空
2. 强制要求 `query.embeddingModel` 非空
3. 调 `embeddingService.embedding(...)` 生成 query 向量
4. 把向量交给 `VectorStore.search(...)`

这说明 AI4J 的 dense retrieval，不是把 embedding 藏在 vector store 内部，而是显式拆成两步：

- query to vector
- vector to hits

这种设计的好处是层次清楚；代价是 embedding 模型一致性要由你自己治理。

## 6. 多模态嵌入：`Embedding.multimodalInput` 与 `EmbeddingInputAdapter`

传统纯文本嵌入只能编码文字，面对包含图表、截图、扫描页的图文文档时，往往需要二选一：要么先用 VLM 转成文字描述再走纯文本嵌入，要么直接使用原生多模态向量模型（如 Qwen3-VL / Jina-v4 / Doubao）。

AI4J 通过 `Embedding.multimodalInput` 与策略接口 `EmbeddingInputAdapter` 让这两条路径无缝切换，而不需要改动 `IngestionPipeline`、`DenseRetriever` 或 `VectorStore` 主链：

| 适配器工厂 | 编码行为 | 适用场景 |
| --- | --- | --- |
| `EmbeddingInputAdapter.textOnly()`（默认） | 仅编码 `RagChunk.content` 与 `RagQuery.query` 到标准 `Embedding.input` | 主流纯文本企业级嵌入模型；配合 `VisionDescriptionDocumentProcessor` 生成的 VLM 图文描述，同样可检索图表内容 |
| `EmbeddingInputAdapter.multimodal()` | 当 chunk 含 `RagMediaRef` 图片引用或 query 含 `queryImages` 时，编码为 `Embedding.multimodalInput`（`{text, image}` 结构化条目）；若当前批次/查询不含图片，自动退回普通文本 `input` | 原生多模态嵌入模型，实现“文搜图 / 图搜文 / 图文联合向量检索” |

```java
EmbeddingInputAdapter adapter = EmbeddingInputAdapter.multimodal();

IngestionPipeline pipeline = new IngestionPipeline(
        embeddingService, vectorStore, loaders, chunker, processors, enrichers,
        "jina-embeddings-v4", adapter);

DenseRetriever retriever = new DenseRetriever(
        embeddingService, vectorStore, "jina-embeddings-v4", adapter);
```

在 Spring Boot Starter 中，开启 `ai.rag.multimodal.multimodal-embedding=true` 即可把 `IngestionPipeline` 与 `DenseRetriever` 统一切换为 `EmbeddingInputAdapter.multimodal()`。注意多模态嵌入同样受下一节的“同一模型一致性”约束：ingest 与 query 必须配套使用同一模型与适配模式。

## 7. 为什么“同一模型一致性”在这里不是建议，而是约束

从当前实现看，ingest 和 query 侧都只认你传入的 embedding model 名称。  
框架不会自动检查：

- 你入库时用的是否和查询时一致
- 维度是否匹配
- 索引里是否混入了多套 embedding 体系

这意味着一旦你：

- 用 A 模型入库
- 用 B 模型查询

即便代码能跑通，检索质量也很可能直接失真，甚至后端因为维度不一致而报错。

所以 embedding 在 AI4J 当前语义下，不是“随时可替换的 provider 配置”，而是：

**索引级协议的一部分。**

## 8. embedding 和 `dataset` 为什么不在同一层

这个结构设计也值得说透。

`IEmbeddingService` 不关心 `dataset`，因为：

- dataset 是向量存储和检索边界
- embedding 只是文本到向量的变换

所以在当前实现里：

- `IngestionPipeline` 先做 embedding
- 再把向量和 metadata 组装成 `VectorRecord`
- 最后连同 `dataset` 一起交给 `VectorStore.upsert(...)`

这种分层是合理的。  
因为一旦让 embedding 层感知 dataset，它就开始和存储策略耦合了。

## 9. 当前实现最容易踩的 5 个点

### 9.1 以为聊天模型可用，embedding 也一定可用

当前 `AiService` 对 embedding 的 provider 支持明显更窄。

### 9.2 ingest 和 query 用不同 embedding model

这是最常见、也最隐蔽的 RAG 质量问题来源。

### 9.3 忽略 batch 行为

`IngestionPipeline` 默认按 32 条分批，不同 provider 的吞吐、限流、超时特征都可能在这里暴露。

### 9.4 只看 provider 返回成功，不校验向量数量和顺序

AI4J 当前实现是严格校验的，这一点不要在上层包装时给“优化掉”。

### 9.5 把 embedding 当成 RAG 质量的唯一决定因素

chunking、metadata、dataset、retrieval、rerank 都同样重要。

## 10. 当前这一层没有替你做什么

Embedding 层当前没有直接替你解决：

- 文本清洗
- chunk 边界设计
- 向量缓存
- 模型版本治理
- 维度迁移
- 召回效果评测

它的职责非常克制，就是统一 provider 调用与结果承接。

## 11. 从当前源码看，最稳的使用建议

如果你要在 AI4J 上做稳定 RAG，embedding 层最稳的做法是：

1. 先固定一套 embedding model
2. 用它完整跑通 ingest 与 query
3. 把模型名视为索引协议的一部分
4. 更换模型时按新 dataset / 新索引重建

:::warning
不要一边沿用旧向量，一边改查询模型。在当前架构下，这种混用不会被自动阻止。
:::

## 12. 这页最该记住的结论

AI4J 当前的 embedding，是离线 RAG 的共享底层变换层：

- ingest 侧靠它把 chunk 批量转成向量
- query 侧靠它把问题转成向量后再交给 `VectorStore`
- 通过 `EmbeddingInputAdapter` 在纯文本（含 VLM 描述）与原生多模态（`Embedding.multimodalInput`）之间平滑切换

接口本身很薄，真正重要的是它在主链里的位置和一致性约束。  
把它看成“索引协议的一部分”，比把它看成“随时可切换的小配置”更准确。

## 13. 继续阅读

- [摄取管线](/docs/capabilities/rag/ingestion-pipeline)
- [向量存储与后端](/docs/capabilities/rag/vector-store-and-backends)
- [混合检索](/docs/capabilities/rag/hybrid-retrieval)
