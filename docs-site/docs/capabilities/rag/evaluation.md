---
title: RAG 评测
description: 讲清 AI4J 两套评估器的边界：离线 RagEvaluator 用人工标注的相关 id 算 precision/recall/F1/MRR/NDCG 衡量检索质量，在线 RagOnlineEvaluator 在生成回答后用 judge 模型打 faithfulness 分，两者不混用、不替代。
tags: [concept]
---

# RAG 评测
在 AI4J 里，“评估 RAG” 不是一件事，而是两件边界完全不同的事：

- **离线检索质量评估**：`RagEvaluator`，衡量“召回准不准”
- **在线回答质量评估**：`RagOnlineEvaluator`，衡量“最终回答忠不忠实”

这页主轴是前者——`RagEvaluator`。它在换 chunking 策略、换 embedding 模型、换融合算法（RRF/RSF/DBSF）时最有用：你拿一批已经标注好“正确答案 id”的 query 跑一遍，看 precision、recall、MRR、NDCG 动没动。

理解这一页的前提是：**离线评估只看检索结果，不调模型、不算 token、不判断回答好坏。**

## 1. 核心源码入口

- `rag/RagEvaluator.java` —— 离线指标计算器
- `rag/RagEvaluation.java` —— 评估结果对象
- `rag/RagHitSupport.java` —— `stableKey(...)` 用来把命中和标注对齐
- `rag/RagHit.java` —— 被评估的命中

如果你找的是“生成完答案之后用大模型打分”，那对应的类是 `rag/RagOnlineEvaluator.java` 与 `rag/RagJudge.java`，本页最后一节会简要点出区别。

## 2. 它到底算什么

`RagEvaluator.evaluate(hits, relevantIds)` 当前一次性给出 5 个标准检索指标：

| 指标 | 含义 | 关注的问题 |
| --- | --- | --- |
| `precisionAtK` | 前 K 个命中里相关的比例 | 排在前面的准不准 |
| `recallAtK` | 相关文档被召回的比例 | 该回来的有没有漏 |
| `f1AtK` | precision 与 recall 的调和平均 | 两者的综合 |
| `mrr` | 第一个相关命中的倒数排名 | 第一个对的来得快不快 |
| `ndcg` | 按 rank 折扣的累积增益 | 整体排序质量 |

外加几个计数：

- `evaluatedAtK` —— 实际评估到第几条
- `retrievedCount` —— 检索回来的总数
- `relevantCount` —— 你标注的相关 id 总数
- `truePositiveCount` —— 命中且相关的数量

## 3. “命中” 和 “标注” 是怎么对齐的

这是这一层最容易出理解偏差的地方。

`RagEvaluator` 判断某个 `RagHit` 算不算“相关”，靠的是：

```java
String key = RagHitSupport.stableKey(hit, i);
```

也就是和 hybrid 去重、rerank 标识用的**同一套稳定 key 逻辑**，优先级大致是：

1. `hit.id`
2. `documentId + chunkIndex`
3. `sourcePath + chunkIndex`
4. `sourceUri + chunkIndex`
5. `sourceName + sectionTitle + chunkIndex`
6. `content`
7. fallback index

而 `relevantIds` 是你给的标注集合。两边能对上，才算一次 true positive。

:::note
这意味着：你标注时用的 id，必须和 `RagHit` 能算出来的稳定 key 是同一种东西。如果你的命中没有稳定 `id`、`documentId` 又漂移，离线指标会静默地算错——不是因为公式错，而是因为对齐失败。
:::

## 4. 最短怎么用

`RagEvaluator` 是纯计算，不依赖任何平台、不调任何模型，拿到 `List<RagHit>` 就能跑：

```java
import io.github.lnyocly.ai4j.rag.RagEvaluator;
import io.github.lnyocly.ai4j.rag.RagEvaluation;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagResult;

import java.util.Arrays;
import java.util.List;

// 1. 先跑一次真实检索，拿到 hits
RagResult result = rag.search(RagQuery.builder()
        .query("员工医疗报销多久内提交")
        .dataset("hr-docs")
        .embeddingModel("text-embedding-3-small")
        .topK(8)
        .build());
List<RagHit> hits = result.getHits();

// 2. 给出人工标注的相关 id（来自评测集）
List<String> relevantIds = Arrays.asList("doc-1#chunk-0", "doc-7#chunk-3");

// 3. 算指标
RagEvaluation evaluation = new RagEvaluator().evaluate(hits, relevantIds);

System.out.println("precision@K = " + evaluation.getPrecisionAtK());
System.out.println("recall@K    = " + evaluation.getRecallAtK());
System.out.println("f1@K        = " + evaluation.getF1AtK());
System.out.println("mrr         = " + evaluation.getMrr());
System.out.println("ndcg        = " + evaluation.getNdcg());
```

`evaluate(hits, relevantIds)` 不传第三个参数时，`K` 默认取 `hits.size()`——也就是评估全部召回结果。如果你想只看前几条，用带 `topK` 的重载：

```java
// 只评估前 4 条命中的指标
RagEvaluation evaluation = new RagEvaluator().evaluate(hits, relevantIds, 4);
```

`topK <= 0` 时回退成“评估全部”，`topK` 超过 `hits.size()` 时取实际命中数，不会越界。

## 5. 指标是怎么算出来的（以一个例子过一遍）

假设召回 4 条，标注相关的是 `b` 和 `d`：

```java
List<RagHit> hits = Arrays.asList(
        RagHit.builder().id("a").content("A").build(),  // rank 1
        RagHit.builder().id("b").content("B").build(),  // rank 2 相关
        RagHit.builder().id("c").content("C").build(),  // rank 3
        RagHit.builder().id("d").content("D").build()   // rank 4 相关
);

RagEvaluation eval = new RagEvaluator().evaluate(hits, Arrays.asList("b", "d"), 4);
```

得到的结果是：

| 指标 | 值 | 推导 |
| --- | --- | --- |
| `evaluatedAtK` | 4 | 全部评估 |
| `truePositiveCount` | 2 | b、d 命中 |
| `precisionAtK` | 0.5 | 2 / 4 |
| `recallAtK` | 1.0 | 2 / 2（全部相关都被召回） |
| `f1AtK` | 0.6667 | 2·0.5·1.0 / (0.5+1.0) |
| `mrr` | 0.5 | 1 / 2（第一个相关排在第 2 位） |
| `ndcg` | 0.6509 | DCG / IDCG |

注意 `mrr` 取的是**第一个**相关命中的倒数排名；`ndcg` 用的是 rank-based 增益 `1 / log2(rank+1)`，并按理想排序做归一。这些都是标准公式，AI4J 没有自造变体。

## 6. 边界情况怎么处理

`RagEvaluator` 对几个退化场景有明确行为：

- **`hits` 为空**：所有指标为 0，`truePositiveCount = 0`。
- **没有任何相关命中**：precision/recall/F1/MRR/NDCG 全为 0。
- **`relevantIds` 为空或全为空白**：`relevantCount = 0`，recall 被守卫成 0，不会除零。
- **`relevantIds` 含空白串或 null**：会被 `normalize(...)` 过滤掉。
- **`topK` 越界或非正**：安全裁剪到实际命中数，或回退成评估全部。

所以它不会因为“标注集是空的”“这次一条没召回”这种正常退化而抛异常。

## 7. 典型用法：做 A/B 对比

`RagEvaluator` 真正的价值在于做**可控变量对比**，而不是单次报一个绝对分数。常见场景：

| 你改了什么 | 该盯哪些指标 |
| --- | --- |
| 换 embedding 模型 | recall@K、ndcg |
| 调 chunk size / overlap | recall@K、precision@K |
| 把 RRF 换成 RSF/DBSF 融合 | ndcg、mrr |
| 接入 rerank | ndcg、mrr（排序修正收益） |
| 改 query planning 召回更多变体 | recall@K（关注是否召回更多，但 precision 可能下降） |

:::tip
跑离线评估时，建议固定一批 query 和标注集，每次只改一个变量。否则 precision 从 0.5 涨到 0.6，你根本说不清是 embedding 的功劳还是 chunking 的功劳。
:::

## 8. 离线 `RagEvaluator` vs 在线 `RagOnlineEvaluator`

这两个名字很像，但做的事完全不同，不要混用：

| 维度 | `RagEvaluator`（离线） | `RagOnlineEvaluator`（在线） |
| --- | --- | --- |
| 评估对象 | 检索结果 `List<RagHit>` | 最终回答 + 上下文 |
| 判定来源 | 你给的相关 id 标注 | `RagJudge`（通常是 judge 大模型） |
| 指标 | precision/recall/F1/MRR/NDCG | faithfulness、relevance 等主观分 |
| 是否调模型 | 否，纯本地计算 | 是，走 judge |
| 典型时机 | 换策略前的离线回归 | 生成回答之后的在线/批量评估 |
| 写入 trace | 否 | 是，写入 `trace.judgeEvaluation` |

一句话：`RagEvaluator` 回答“召回集准不准”，`RagOnlineEvaluator` 回答“模型有没有基于召回集胡编”。前者衡量检索链路，后者衡量生成忠实度，互不替代。

在线评判层（`RagJudge` SPI、`ChatRagJudge` 三维评分协议、评判如何写进 `RagTrace`）的完整说明见 [LLM-as-Judge](/docs/capabilities/rag/llm-as-judge)。

如果你要看在线 judge 怎么用，参考 [引用与 Trace](/docs/capabilities/rag/citations-and-trace)。

## 9. 企业级评测、标注、蒸馏与微调飞轮（`ai4j-rag` & `ai4j-agent`）

Core SDK 的 `RagEvaluator` 与 `RagOnlineEvaluator` 是纯单条计算原语；在此之上，`ai4j-rag` 与 `ai4j-agent` 落地了完整的**评测 → 归因 → 抽检标注 → 知识蒸馏 → 模型微调导出**闭环飞轮。

### 9.1 版本化评测集、合成数据与 6 类根因归因

- **`EvalDataset` & `EvalCase`**（`rag.eval`）：支持 UTF-8 JSONL 持久化（`saveJsonl(Path)` / `loadJsonl(Path)`，带数据集名称、版本与描述头行）以及从已审批 `AnnotationCase` 晋升入集。
- **`SyntheticQaGenerator`**：基于已入库 chunk 批量生成带参考答案、目标实体与期望 chunk ID 的冷启动评测样本。
- **`FailureAttributionClassifier`**：对每条失败或低分样本做自动根因分类（`FailureAttribution` 6 类根因 + `NONE`）：
  1. `KNOWLEDGE_GAP`：知识库本身缺失所需事实或文档；
  2. `INGESTION_DEFECT`：期望文档存在但解析/OCR/切块损坏或丢失关键内容；
  3. `RETRIEVAL_MISS`：初排召回阶段漏掉了期望证据；
  4. `ENTITY_CONTAMINATION`：召回上下文被异实体/异型号分块污染；
  5. `RERANK_ORDER_ERROR`：初排已召回，但被重排器丢弃或压低名次；
  6. `AGENT_OR_GEN_DEFECT`：证据充分但生成阶段违反忠实度、相关性或约束。

### 9.2 批量基准与多变体 A/B 实验

- **`RagBenchmarkRunner`**：并发执行整套 `EvalDataset`（支持 `RagPipeline` 或 `RagService` + 自定义 `AnswerGenerator`），聚合检索指标（Precision/Recall/F1/MRR/NDCG）、LLM Judge 分数、延迟分布与 6 类根因统计，并支持实时进度回调（可接入 `RagAguiAdapter.emitBenchmarkProgress(...)`）。
- **`RagExperimentRunner` + `BenchmarkDiffReport`**：在同一评测集上并行对比多个命名变体（如不同 chunker、融合策略、reranker 或模型），产出按综合指标排名的 `ExperimentSuiteReport` 以及逐 Case 对比的 `BenchmarkDiffReport`（精确标出每条用例是 `IMPROVED`、`REGRESSED` 还是 `UNCHANGED`）。

### 9.3 人工抽检校准与线上坏例收割

- **`AuditSampler` + `HumanJudgeAgreement`**：
  - 100% 捞出低分、失败或 `ENTITY_CONTAMINATION` 坏例；
  - 对其余健康样本使用固定种子做可复现分层随机抽样（高分组 / 中等分组），产出 `AuditSampleSet`；
  - 将人工复核结果 `HumanAuditReview` 与 LLM Judge 打分对齐，计算 **`HumanJudgeAgreement`**（通过一致率 `agreementRate`、忠实度 MAE、相关性 MAE 与综合 MAE），持续校准 Judge 漂移。
- **`OnlineCaseHarvester`**：将线上用户反馈 `FeedbackRecord`（点踩、点赞、人工纠正 `CORRECTED`）自动收割为待标注 `AnnotationCase` 或知识蒸馏候选。

### 9.4 受控知识蒸馏（三层治理 + 冲突门禁）

`rag/distill/KnowledgeDistiller.java` 把高质量线上反馈与对话沉淀为受治理的长期知识，严防脏数据污染主库：

- **三层知识分级（`KnowledgeLayer`）**：
  - `OFFICIAL_DOC`：权威官方文档（最高信任基准）；
  - `VERIFIED_QA`：经人工纠偏或审定通过的标准问答；
  - `EXPERIENCE`：对话/操作经验总结（可设 TTL 过期时间）。
- **冲突检测与强制审批门禁**：
  1. `distillFromFeedback(...)` / `distillFromConversation(...)` 生成状态为 `PENDING_REVIEW` 的 `KnowledgeCandidate`；
  2. `checkConflicts(candidate, ragService, dataset)` 检索现有 `OFFICIAL_DOC` 权威条款，命中高分或高词项重叠时自动标记为 `CONFLICT_DETECTED` 并附带冲突 `RagCitation`；
  3. **`approveAndIngest(...)` 强门禁**：拒绝 `REJECTED` 候选，并**阻断未解决的 `CONFLICT_DETECTED` 候选**直到人工显式审阅并调用 `approve(candidate, approvedBy)`；入库时强制写入 `knowledgeLayer`、`approvedBy`、`sourceSessionId`、`expiresAt` 等溯源元数据。

### 9.5 检索难负样本与 Agent 回放 / SFT / DPO 微调导出

- **`HardNegativeTripletExporter`**（`rag.tuning`）：从 `AnnotationCase` 和 `BenchmarkReport` 导出对比学习三元组 JSONL（`query` / `positive` / `hardNegatives`），优先选取**跨实体混淆块（`ENTITY_CONTAMINATION`）**与高分误召回块作为难负样本，用于领域 Embedding / Reranker 微调。
- **Agent 轨迹评测与微调飞轮**（`ai4j-agent` 的 `agent.eval` 包）：
  - **`IoCaptureEvalBridge`**：直接读取 `IoCaptureSink` 或 JSONL 捕获文件中的 `NodeIoRecord`，结合线上反馈聚合出结构化 `AgentEvalCase`（含每步 MODEL 轮次、TOOL 调用与 `RagResult` 子 Trace 引用、耗时与 token 统计）；
  - **`AgentReplayExperiment`**：围绕 `NodeReplayer` 对同一批 `AgentEvalCase` 执行单变量 A/B 回放实验（Prompt A vs B、Model A vs B、RAG/Tool 配置 A vs B），产出 `AgentReplayComparisonReport`；
  - **`SftDpoExporter`**：一键导出 3 种标准微调 JSONL 格式——**OpenAI Chat SFT**（`{"messages":[...]}`，支持保留完整 `tool_calls` / `tool` 轨迹）、**ShareGPT SFT**（`{"conversations":[...]}`）以及 **DPO 偏好对**（`{"prompt":..., "chosen":..., "rejected":...}`，支持单条人工纠偏对与跨样本正负配对）。

### 9.6 可插拔持久化存储 SPI

线上飞轮涉及的反馈记录、待标注用例与蒸馏候选列表通过可插拔 Store SPI（`FeedbackStore`、`AnnotationStore`、`KnowledgeCandidateStore`）与业务持久层解耦，默认提供内存实现用于开发与单测，生产环境可替换为 JDBC / MongoDB / Elasticsearch 等自定义 Bean。

## 10. 最容易踩坑的 3 个点

### 10.1 标注 id 和命中 key 对不上

这是离线指标失真的头号原因。标注用 `doc-1`，但命中算出来的稳定 key 是 `doc-1#chunk-0`，结果全部相关被当成 false negative，recall 归零。

### 10.2 用绝对分数判断“好不好”

precision@K = 0.6 这个数字本身没意义，只有和“换策略前的 0.5”对比才有意义。离线评估的核心是**对比**，不是单点（直接用 `RagExperimentRunner` + `BenchmarkDiffReport` 看逐条回归与提升）。

### 10.3 把离线指标当成回答质量，或让蒸馏跳过冲突检查

检索准不代表回答好，回答质量要靠 `RagOnlineEvaluator` + `AuditSampler` 人工抽检校准；同样，线上反馈直接入库会迅速污染权威知识，必须走 `KnowledgeDistiller.checkConflicts(...)` 与 `approveAndIngest(...)` 审批门禁。

## 11. 这页最该记住的结论

- `RagEvaluator` 是纯本地、无模型依赖的单条离线检索指标计算器，靠 `RagHitSupport.stableKey(...)` 与标注对齐；
- `ai4j-rag` 在其上构建了 `EvalDataset` → `RagBenchmarkRunner` / `RagExperimentRunner` → `FailureAttributionClassifier` → `AuditSampler` → `OnlineCaseHarvester` → `KnowledgeDistiller` → `HardNegativeTripletExporter` 的完整 RAG 评测与数据飞轮；
- `ai4j-agent` 的 `IoCaptureEvalBridge` / `AgentReplayExperiment` / `SftDpoExporter` 进一步把 Agent 线上轨迹无缝桥接到 A/B 回放与 OpenAI SFT / ShareGPT / DPO 微调导出。

## 12. 继续阅读

- [本地持久化存储、Pipeline Profile、BM25F 与 Knowledge Wiki 核心](/docs/capabilities/rag/local-persistent-stores-and-profiles)（`RagPipelineProfile`、BM25F、`KnowledgeWikiCompiler`、`SyntheticQaGenerator`、`FailureAttributionClassifier`、`RagExperimentRunner` 与 `KnowledgeDistiller` 组合实践）
- [AI4J Studio 知识库（V1–V3）](/docs/products/coding-agent/knowledge-base)（零向量 Knowledge Wiki、一键体检 AI Auto-Tune 与支持 `mergeToWiki` 的会话级知识蒸馏）
- [混合检索](/docs/capabilities/rag/hybrid-retrieval)
- [重排](/docs/capabilities/rag/rerank)
- [引用与 Trace](/docs/capabilities/rag/citations-and-trace)
- [查询规划](/docs/capabilities/rag/query-planning)
