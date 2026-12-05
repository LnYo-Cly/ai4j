---
title: 查询规划
description: 讲清 AI4J RagQueryPlanner 检索前处理层：它在 Retriever 之前产出 rewrite/multi-query/HyDE/step-back 检索计划，多 variant 用 RRF 融合，rerank 与上下文组装仍回原 query，planner 异常自动回退。
tags: [concept]
---

# 查询规划
`Query Planning` 是 RAG 检索前处理层。它只回答一个问题：

> 原始用户问题进入 `Retriever` 之前，要不要先变成一条或多条更适合检索的 query？

这一层不负责多路召回、不负责 rerank、不负责回答生成。它在 AI4J 里的位置是：

```text
RagQuery(original + optional history)
  -> RagQueryPlanner(optional)
  -> Retriever
  -> Reranker
  -> RagContextAssembler
```

默认不启用 planner；如果你不配置，`rag.search(query)` 会保持原行为。

## 1. 为什么不是 `QueryTransformer`

这一版故意放在 RAG 里，并命名为 `RagQueryPlanner`：

- rewrite、multi-query、HyDE、step-back 都是检索前策略，不是普通文本润色。
- 有些策略会产出多条 query，不是 `String -> String` 的单次转换。
- 最终仍要保留原 query，给 rerank、上下文组装和回答生成使用。

所以它的产物不是一个新字符串，而是一个检索计划：

```java
public interface RagQueryPlanner {
    RagQueryPlan plan(RagQuery query) throws Exception;
}
```

`RagQueryPlan` 里可以有一条或多条 `RagQueryVariant`。

## 2. 默认执行语义

当 `DefaultRagService` 配了 planner 后：

1. 先把原始 `RagQuery` 交给 `RagQueryPlanner`；如果 `RagQuery.history` 存在，内置 planner 会把它作为对话上下文。
2. planner 返回一个 `RagQueryPlan`。
3. 对每个 `RagQueryVariant`，SDK 复制原 `RagQuery`，只替换 `query` 字段，然后执行底层 `Retriever`。
4. 多个 variant 的命中用 RRF 风格的 rank fusion 去重融合。
5. `Reranker` 仍然使用原始 query。
6. `RagResult.query`、`RagContextAssembler` 仍然使用原始 query。
7. 如果 planner 抛异常或没有返回可用 query，SDK 回退到原始 query，并在 `RagTrace.queryPlan` 里标记 fallback。

也就是说，调用方仍然只写：

```java
RagResult result = rag.search(RagQuery.builder()
        .query("原始用户问题")
        .dataset("knowledge-base")
        .embeddingModel("text-embedding-3-small")
        .topK(8)
        .finalTopK(4)
        .build());
```

不会要求业务侧手动套 `PlanningRetriever`。

**图解：查询规划路由** — `ModelRagQueryPlanner` 产出 ORIGINAL/REWRITE/MULTI_QUERY/HYDE/STEP_BACK 变体 → 限量召回 → 融合 → 重排 → 引用与 Trace。

import useBaseUrl from '@docusaurus/useBaseUrl';

<iframe
  src={useBaseUrl('/archify/rag-query-routing.html')}
  title="rag-query-routing"
  style={{width: '100%', height: 940, border: '1px solid var(--ifm-color-emphasis-300)', borderRadius: 8}}
/>

<a href={useBaseUrl('/archify/rag-query-routing.html')} target="_blank" rel="noopener noreferrer">在新窗口打开全屏大图</a>

## 3. 最小使用方式

如果你想开箱即用地用模型做检索前改写，可以先创建 `ModelRagQueryPlanner`：

```java
RagQueryPlanner planner = aiService.getModelRagQueryPlanner(
        PlatformType.OPENAI,
        "gpt-4o-mini"
);

RagService rag = aiService.getRagService(
        PlatformType.OPENAI,
        vectorStore,
        planner
);
```

这个默认只做 `REWRITE`。它会多一次模型调用，把追问、省略、口语化 query 改成一条独立检索 query。

多轮对话场景不要再造 `RagMemory`，直接复用 core 的 `ChatMemory`：

```java
ChatMemory memory = new InMemoryChatMemory(new MessageWindowChatMemoryPolicy(6));
memory.addUser("我想接入 ChatFire 视频生成");
memory.addAssistant("可以先接 OpenAI-compatible videos");

RagResult result = rag.search(RagQuery.builder()
        .query("那 Suno 呢？")
        .history(memory.getItems())
        .dataset("ai4j-docs")
        .build());
```

`history` 应该是不包含当前 query 的最近对话或摘要；如果历史很长，用 `MessageWindowChatMemoryPolicy` 或 `SummaryChatMemoryPolicy` 先收敛。

如果你想完全控制策略，也可以自己实现 `RagQueryPlanner`，然后配进 `DefaultRagService`：

```java
Retriever retriever = new DenseRetriever(embeddingService, vectorStore);

RagQueryPlanner planner = new RagQueryPlanner() {
    @Override
    public RagQueryPlan plan(RagQuery query) {
        return RagQueryPlan.of(query.getQuery(), Arrays.asList(
                RagQueryVariant.rewrite("员工福利政策有哪些"),
                RagQueryVariant.stepBack("员工福利制度")
        ));
    }
};

RagService rag = new DefaultRagService(
        retriever,
        new NoopReranker(),
        new DefaultRagContextAssembler(),
        planner
);
```

如果你走 `AiService` 默认工厂，也可以只用重载入口：

```java
RagService rag = aiService.getRagService(
        PlatformType.OPENAI,
        vectorStore,
        planner
);
```

如果确实需要 multi-query / HyDE / step-back，可以显式指定策略：

```java
RagQueryPlanner planner = aiService.getModelRagQueryPlanner(
        PlatformType.OPENAI,
        "gpt-4o-mini",
        Arrays.asList(RagQueryVariantType.REWRITE, RagQueryVariantType.STEP_BACK),
        3,
        true
);
```

`ModelRagQueryPlanner` 在配置多种策略时，默认启用**单次合并 JSON 调用**（`batchMultiStrategy = true`）：

```text
REWRITE     -> 一条独立检索 query
MULTI_QUERY -> 多条替代表达 query
HYDE        -> 一段假想答案/文档文本
STEP_BACK   -> 一条更高层背景 query
```

也就是在**一次 LLM 往返**里按结构化 JSON 一次性产出所有已启用策略的变体，而不再串行发起 N 次模型调用，显著降低多策略规划的墙钟延迟与 token 开销；单策略配置仍沿用各自聚焦的专用 prompt。如果你希望显式关闭合并、为每种策略分别调用独立专用 prompt，仍可通过构造参数传入 `batchMultiStrategy = false`：

```java
RagQueryPlanner perStrategyPlanner = new ModelRagQueryPlanner(
        chatService,
        "gpt-4o-mini",
        Arrays.asList(RagQueryVariantType.REWRITE, RagQueryVariantType.STEP_BACK),
        6,
        true,
        false // 禁用合并，按策略分别使用专用 prompt 串行调用
);
```

## 4. 四种常见策略怎么表达

### 4.1 Rewrite

用于把省略、追问、口语化问题改成独立检索 query。

```java
return RagQueryPlan.single(
        query.getQuery(),
        RagQueryVariant.rewrite("AI4J RAG 如何配置向量检索")
);
```

适合：

- 多轮对话里的“那怎么接？”
- 用户输入很口语化
- query 中有代词、省略和上下文依赖

### 4.2 Multi-query expansion

用于从不同表达角度召回同一问题的相关文档。

```java
return RagQueryPlan.of(query.getQuery(), Arrays.asList(
        RagQueryVariant.multiQuery("AI4J RAG 向量检索配置"),
        RagQueryVariant.multiQuery("AI4J VectorStore search topK filter"),
        RagQueryVariant.multiQuery("AI4J 知识库问答 检索参数")
));
```

适合：

- 文档里同一概念有多种叫法
- 只靠一条 query 召回不稳定
- 需要覆盖中英文、缩写、旧术语

### 4.3 HyDE

HyDE 通常让模型先生成一段“假想答案/假想文档”，再拿这段文本去检索。

在 AI4J 里，它就是一个 `HYDE` 类型的 query variant：

```java
return RagQueryPlan.single(
        query.getQuery(),
        RagQueryVariant.hyde("AI4J 的 RAG 配置通常包括 embedding model、VectorStore、topK、filter 和 context assembler。")
);
```

适合：

- 原 query 太短，语义信号不足
- 文档更像答案段落，而不是问题标题
- dense retrieval 更吃语义上下文

### 4.4 Step-back query

Step-back 先抽一个更高层的问题，再检索背景知识。

```java
return RagQueryPlan.of(query.getQuery(), Arrays.asList(
        RagQueryVariant.rewrite("AI4J RAG 如何配置 Pinecone 检索"),
        RagQueryVariant.stepBack("AI4J RAG 检索链路包含哪些组件")
));
```

适合：

- 用户问题太具体，直接检索容易漏掉背景文档
- 需要先找原则、架构、总览类知识
- 细节文档和概念文档分散在不同页面

## 5. 和 Hybrid Retrieval 的区别

这两个能力经常被混在一起，但它们不是同一层：

| 能力 | 输入 | 做什么 | 位置 |
| --- | --- | --- | --- |
| `RagQueryPlanner` | 一条原始 query + 可选 `history` | 产出一条或多条检索 query | `Retriever` 之前 |
| `HybridRetriever` | 一条 query | 调多个 retriever 并融合结果 | `Retriever` 层 |
| `Reranker` | 原 query + 候选 hits | 对候选结果重新排序 | 检索之后 |

如果同时使用，顺序是：

```text
原 query
  -> planner 生成多个 query variants
  -> 每个 variant 调一次 base retriever
  -> planner 层融合 variant 结果
  -> reranker 用原 query 重排
  -> assembler 用原 query 组装上下文
```

:::note
多个 variant 的检索是**并行扇出**的（`CompletableFuture` + common pool），不再是串行往返——4 个变体约等于 1 次检索的墙钟延迟。归并仍按变体顺序确定性地进行；若有变体失败，抛出的是变体序里第一个失败的异常。线程安全前提落在 retriever 上：内置的 `DenseRetriever`/`Bm25Retriever`/`HybridRetriever` 都无状态可并发；自定义 retriever 若持有非线程安全状态需自行保证。
:::

如果 base retriever 本身是 `HybridRetriever`，那就是：

```text
多个 query variants × 多个 retrievers
```

这会增加成本和延迟，应该只在召回质量确实需要时启用。

## 6. Trace 怎么看

开启 `includeTrace` 后，`RagTrace` 会包含：

- `queryPlan`
- `planningDurationMs`
- `retrievedHits`
- `rerankedHits`

planner 异常时不会中断检索，会回退原 query：

```java
RagTrace trace = result.getTrace();

if (trace.getQueryPlan() != null && trace.getQueryPlan().isFallback()) {
    System.out.println(trace.getQueryPlan().getFallbackReason());
}
```

## 7. 什么时候不要用

:::warning
不要默认给每个 RAG 都加 planner。它会增加额外 LLM 调用、延迟和不确定性。
:::

优先在这些场景启用：

- 召回明显受 query 表达影响
- 用户输入大量是追问、省略、短句，且调用方能提供 `RagQuery.history`
- 文档术语和用户术语经常不一致
- 需要 multi-query / HyDE / step-back 改善召回

如果只是格式清理，例如去多余空格、全角半角归一，通常没必要上 planner；在业务入参处做轻量 normalize 就够了。

## 8. 跨文档多跳检索：`MultiHopRagService` 与 CRAG 早停

单轮 `RagQueryPlanner`（`multiQueries`）适合把问题一次性拆成独立子问并行召回；但遇到**依赖型跨文档多跳**（例如 *“架构文档 A 中 `OrderService` 使用的限流组件，在运维手册 B 里的默认熔断阈值是多少？”*），在 Hop 1 读到文档 A 之前无法预知中间桥接实体（`Sentinel`）。

`ai4j-rag` 提供组合式装饰器 **`MultiHopRagService`**（`io.github.lnyocly.ai4j.rag.multihop`），在任意 `RagService` 之上提供可控的多跳桥接检索：

```text
Hop 1 (delegate.search)
  -> MultiHopBridgePlanner (CRAG 证据充分性门控)
       |-- sufficient=true  -> 立即早停返回 Hop 1 结果（零额外重排开销）
       +-- sufficient=false -> 抽取 bridgeEntities + 1..N 条 followUpQueries
  -> Hop 2..maxHops (跳内子问并行检索 + 透传 entityHints + 去重)
  -> 跨跳统一 Rerank + 连续重编跨文档引用 ([S1], [S2], ...) + RagHopTrace
```

### 8.1 Java 代码装配（`IChatService` / `ModelClient` 双适配器）

```java
MultiHopBridgePlanner bridgePlanner = ChatMultiHopBridgePlanner.builder()
        .chatService(chatService)
        .model("gpt-4o-mini")
        .build();
// 如使用新一代 ModelClient，可替换为：
// MultiHopBridgePlanner bridgePlanner = new ModelClientMultiHopBridgePlanner(modelClient, "gpt-4o-mini");

RagService multiHopRag = MultiHopRagService.builder()
        .delegate(defaultRagService)
        .bridgePlanner(bridgePlanner)
        .reranker(reranker)
        .contextAssembler(new DefaultRagContextAssembler())
        .maxHops(3)
        .maxFollowUpQueriesPerHop(3)
        .maxAccumulatedHits(24)
        .stopWhenNoNewHits(true) // 无净新增命中立即熔断
        .build();

RagResult result = multiHopRag.search(RagQuery.builder()
        .query("OrderService 默认限流组件的熔断阈值是多少？")
        .maxHops(3) // 单次请求可覆盖；<= 1 强制走单跳旁路
        .build());
```

### 8.2 Spring Boot 自动装配（`ai.rag.multi-hop.*`）

默认关闭（100% 向后兼容）；开启后自动装配 `MultiHopBridgePlanner` 并将 `RagPipeline` 底层 `RagService` 包装为 `MultiHopRagService`：

```yaml
ai:
  rag:
    multi-hop:
      enabled: true
      max-hops: 3
      max-follow-up-queries-per-hop: 3
      max-accumulated-hits: 24
      max-total-duration-ms: 0 # >0 时作为延迟预算保护
      # model: gpt-4o-mini     # 可选，默认复用 ai.rag.chat-model
```

在 `RagPipeline.ask` / `askStream` 中同样可通过 `RagAskRequest.maxHops` 按请求粒度控制跳数；若搭配 `RagExtension` 供 Agent 自主探索，除了 `rag_search` 支持 `entityHints` 与 `maxHops`，当 `DocumentChunkStore` 可用时还会自动注册 **`rag_read_document`** 工具，支持按 `documentId`、`pageNumber` 或 `sectionTitle` 深读跨文档完整章节。

## 9. 最该记住的结论

`RagQueryPlanner` 是 RAG 检索前处理，不是 agent planner，也不是通用文本改写器。

它的正确使用方式是：

- 原 query 保留
- 对话历史复用 `ChatMemoryItem`，不新增 RAG 专用 memory
- planner 只产出 retrieval variants
- SDK 内部执行并融合 variants
- rerank 和最终上下文仍回到原 query

这样既能支持 rewrite、multi-query、HyDE、step-back，又不会把 RAG 主链路变成一个过重的 agent runtime。
