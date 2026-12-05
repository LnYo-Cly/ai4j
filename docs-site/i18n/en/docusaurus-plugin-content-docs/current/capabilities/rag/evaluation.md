---
title: "RAG Evaluation"
description: "Clarifies the boundary between AI4J's two evaluators: the offline RagEvaluator computes precision/recall/F1/MRR/NDCG from human-annotated relevant ids to measure retrieval quality, while the online RagOnlineEvaluator scores faithfulness with a judge model after an answer is generated. The two are neither mixed nor interchangeable."
tags: [concept]
---

# RAG Evaluation

In AI4J, "evaluating RAG" is not one thing but two things with completely different boundaries:

- **Offline retrieval quality evaluation**: `RagEvaluator`, which measures "is the recall accurate"
- **Online answer quality evaluation**: `RagOnlineEvaluator`, which measures "is the final answer faithful"

This page is centered on the former — `RagEvaluator`. It is most useful when you change chunking strategy, swap the embedding model, or switch the fusion algorithm (RRF/RSF/DBSF): you run a batch of queries that already have annotated "correct answer ids" and watch whether precision, recall, MRR, and NDCG move.

The premise for understanding this page is: **offline evaluation only looks at retrieval results — it does not call models, count tokens, or judge whether the answer is good.**

## 1. Core source entry points

- `rag/RagEvaluator.java` — offline metric calculator
- `rag/RagEvaluation.java` — evaluation result object
- `rag/RagHitSupport.java` — `stableKey(...)` used to align hits with annotations
- `rag/RagHit.java` — the hit being evaluated

If you are looking for "score with a large model after the answer is generated", the corresponding classes are `rag/RagOnlineEvaluator.java` and `rag/RagJudge.java`; the last section of this page briefly points out the difference.

## 2. What it actually computes

`RagEvaluator.evaluate(hits, relevantIds)` currently returns 5 standard retrieval metrics in one shot:

| Metric | Meaning | Question it addresses |
| --- | --- | --- |
| `precisionAtK` | Proportion of relevant items among the top K hits | Are the top-ranked results accurate |
| `recallAtK` | Proportion of relevant documents recalled | Is anything missing that should have come back |
| `f1AtK` | Harmonic mean of precision and recall | A combined view of the two |
| `mrr` | Reciprocal rank of the first relevant hit | Did the first correct one arrive fast |
| `ndcg` | Rank-discounted cumulative gain | Overall ranking quality |

Plus a few counts:

- `evaluatedAtK` — the position actually evaluated up to
- `retrievedCount` — total number of retrieved hits
- `relevantCount` — total number of relevant ids you annotated
- `truePositiveCount` — number of hits that are both retrieved and relevant

## 3. How "hits" and "annotations" are aligned

This is the place where misunderstanding is most likely.

`RagEvaluator` decides whether a `RagHit` counts as "relevant" using:

```java
String key = RagHitSupport.stableKey(hit, i);
```

That is, the **same stable-key logic** used for hybrid deduplication and rerank identity, with priority roughly:

1. `hit.id`
2. `documentId + chunkIndex`
3. `sourcePath + chunkIndex`
4. `sourceUri + chunkIndex`
5. `sourceName + sectionTitle + chunkIndex`
6. `content`
7. fallback index

And `relevantIds` is the annotation set you provide. The two sides must match for it to count as a true positive.

:::note
This means: the id you use when annotating must be the same kind of thing as the stable key `RagHit` can compute. If your hits have no stable `id` and the `documentId` drifts, the offline metrics will silently compute wrong values — not because the formula is wrong, but because alignment failed.
:::

## 4. Minimum usage

`RagEvaluator` is pure computation: it depends on no platform and calls no model. Hand it a `List<RagHit>` and it runs:

```java
import io.github.lnyocly.ai4j.rag.RagEvaluator;
import io.github.lnyocly.ai4j.rag.RagEvaluation;
import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagResult;

import java.util.Arrays;
import java.util.List;

// 1. First run a real retrieval to get the hits
RagResult result = rag.search(RagQuery.builder()
        .query("How long do I have to submit an employee medical reimbursement")
        .dataset("hr-docs")
        .embeddingModel("text-embedding-3-small")
        .topK(8)
        .build());
List<RagHit> hits = result.getHits();

// 2. Provide the human-annotated relevant ids (from the evaluation set)
List<String> relevantIds = Arrays.asList("doc-1#chunk-0", "doc-7#chunk-3");

// 3. Compute the metrics
RagEvaluation evaluation = new RagEvaluator().evaluate(hits, relevantIds);

System.out.println("precision@K = " + evaluation.getPrecisionAtK());
System.out.println("recall@K    = " + evaluation.getRecallAtK());
System.out.println("f1@K        = " + evaluation.getF1AtK());
System.out.println("mrr         = " + evaluation.getMrr());
System.out.println("ndcg        = " + evaluation.getNdcg());
```

When `evaluate(hits, relevantIds)` is called without a third argument, `K` defaults to `hits.size()` — i.e. all recalled results are evaluated. If you only want to look at the top few, use the overload that takes `topK`:

```java
// Only evaluate the metrics for the top 4 hits
RagEvaluation evaluation = new RagEvaluator().evaluate(hits, relevantIds, 4);
```

When `topK <= 0` it falls back to "evaluate all"; when `topK` exceeds `hits.size()` it takes the actual hit count, so it never goes out of bounds.

## 5. How the metrics are computed (walked through with an example)

Suppose 4 hits are recalled, and the annotated relevant ones are `b` and `d`:

```java
List<RagHit> hits = Arrays.asList(
        RagHit.builder().id("a").content("A").build(),  // rank 1
        RagHit.builder().id("b").content("B").build(),  // rank 2 relevant
        RagHit.builder().id("c").content("C").build(),  // rank 3
        RagHit.builder().id("d").content("D").build()   // rank 4 relevant
);

RagEvaluation eval = new RagEvaluator().evaluate(hits, Arrays.asList("b", "d"), 4);
```

The result is:

| Metric | Value | Derivation |
| --- | --- | --- |
| `evaluatedAtK` | 4 | All evaluated |
| `truePositiveCount` | 2 | b, d hit |
| `precisionAtK` | 0.5 | 2 / 4 |
| `recallAtK` | 1.0 | 2 / 2 (all relevant recalled) |
| `f1AtK` | 0.6667 | 2·0.5·1.0 / (0.5+1.0) |
| `mrr` | 0.5 | 1 / 2 (first relevant at rank 2) |
| `ndcg` | 0.6509 | DCG / IDCG |

Note that `mrr` takes the reciprocal rank of the **first** relevant hit; `ndcg` uses rank-based gain `1 / log2(rank+1)` and normalizes against the ideal ordering. These are all standard formulas — AI4J invents no variants of its own.

## 6. How edge cases are handled

`RagEvaluator` has well-defined behavior for several degenerate scenarios:

- **`hits` is empty**: all metrics are 0, `truePositiveCount = 0`.
- **No relevant hits at all**: precision/recall/F1/MRR/NDCG are all 0.
- **`relevantIds` is empty or all blank**: `relevantCount = 0`, recall is guarded to 0, no division by zero.
- **`relevantIds` contains blank strings or null**: filtered out by `normalize(...)`.
- **`topK` out of bounds or non-positive**: safely clamped to the actual hit count, or falls back to evaluating all.

So it does not throw exceptions for normal degeneracies like "the annotation set is empty" or "nothing was recalled this time".

## 7. Typical usage: A/B comparison

The real value of `RagEvaluator` is running **controlled-variable comparisons**, not reporting a single absolute score. Common scenarios:

| What you changed | Which metrics to watch |
| --- | --- |
| Switching the embedding model | recall@K, ndcg |
| Tuning chunk size / overlap | recall@K, precision@K |
| Switching fusion from RRF to RSF/DBSF | ndcg, mrr |
| Adding rerank | ndcg, mrr (ranking correction gains) |
| Changing query planning to recall more variants | recall@K (watch whether more is recalled, but precision may drop) |

:::tip
When running offline evaluation, fix a batch of queries and an annotation set, and change only one variable at a time. Otherwise if precision goes from 0.5 to 0.6, you cannot tell whether the credit belongs to the embedding or the chunking.
:::

## 8. Offline `RagEvaluator` vs online `RagOnlineEvaluator`

The two names look alike, but they do completely different things — do not conflate them:

| Dimension | `RagEvaluator` (offline) | `RagOnlineEvaluator` (online) |
| --- | --- | --- |
| Evaluation target | Retrieval result `List<RagHit>` | Final answer + context |
| Judgment source | Relevant-id annotations you provide | `RagJudge` (usually a judge large model) |
| Metrics | precision/recall/F1/MRR/NDCG | Subjective scores like faithfulness, relevance |
| Calls a model | No, pure local computation | Yes, goes through the judge |
| Typical timing | Offline regression before switching strategies | Online/batch evaluation after an answer is generated |
| Writes to trace | No | Yes, writes to `trace.judgeEvaluation` |

In one sentence: `RagEvaluator` answers "is the recall set accurate", and `RagOnlineEvaluator` answers "did the model hallucinate against the recall set". The former measures the retrieval pipeline; the latter measures generation faithfulness. They do not substitute for each other.

For a full explanation of the online judging layer (`RagJudge` SPI, the `ChatRagJudge` three-dimensional scoring protocol, and how judgments are written into `RagTrace`), see [LLM-as-Judge](/docs/capabilities/rag/llm-as-judge).

If you want to see how the online judge is used, refer to [Citations and Trace](/docs/capabilities/rag/citations-and-trace).

## 9. Enterprise Evaluation, Annotation, Distillation, and Fine-Tuning Flywheel (`ai4j-rag` & `ai4j-agent`)

Core SDK's `RagEvaluator` and `RagOnlineEvaluator` are single-item scoring primitives. On top of them, `ai4j-rag` and `ai4j-agent` implement a closed-loop **evaluation → root-cause attribution → audit sampling & annotation → governed knowledge distillation → fine-tuning export** flywheel.

### 9.1 Versioned Evaluation Datasets, Synthetic QA, and 6-Class Failure Attribution

- **`EvalDataset` & `EvalCase`** (`rag.eval`): UTF-8 JSONL persistence (`saveJsonl(Path)` / `loadJsonl(Path)` with dataset name, version, and description metadata header) plus promotion from approved `AnnotationCase` records.
- **`SyntheticQaGenerator`**: generates cold-start evaluation cases with reference answers, target entities, and expected chunk IDs directly from ingested chunks.
- **`FailureAttributionClassifier`**: automatically classifies failed or low-scoring cases into 6 structured root causes (`FailureAttribution`, plus `NONE`):
  1. `KNOWLEDGE_GAP`: the knowledge base lacks the required fact or document;
  2. `INGESTION_DEFECT`: the expected document exists, but parsing/OCR/chunking corrupted or dropped key content;
  3. `RETRIEVAL_MISS`: initial recall failed to retrieve the expected evidence;
  4. `ENTITY_CONTAMINATION`: recalled context was polluted by chunks from a different entity or product model;
  5. `RERANK_ORDER_ERROR`: initial recall retrieved the right evidence, but the reranker dropped or demoted it;
  6. `AGENT_OR_GEN_DEFECT`: evidence was sufficient, but generation violated faithfulness, relevance, or constraints.

### 9.2 Batch Benchmarks and Multi-Variant A/B Experiments

- **`RagBenchmarkRunner`**: concurrently executes an entire `EvalDataset` (using `RagPipeline` or `RagService` + a custom `AnswerGenerator`), aggregating retrieval metrics (Precision/Recall/F1/MRR/NDCG), LLM judge scores, latency distributions, and 6-class failure counts, with live progress callbacks (bridgeable to `RagAguiAdapter.emitBenchmarkProgress(...)`).
- **`RagExperimentRunner` + `BenchmarkDiffReport`**: compares multiple named variants (chunkers, fusion strategies, rerankers, or models) on the exact same dataset, producing a ranked `ExperimentSuiteReport` and a per-case `BenchmarkDiffReport` tagging every case as `IMPROVED`, `REGRESSED`, or `UNCHANGED`.

### 9.3 Human Audit Sampling Calibration and Online Case Harvesting

- **`AuditSampler` + `HumanJudgeAgreement`**:
  - Pulls 100% of low-scoring, failed, or `ENTITY_CONTAMINATION` cases for review;
  - Draws reproducible, fixed-seed stratified random samples (high-scoring and mid-scoring strata) from healthy traffic into an `AuditSampleSet`;
  - Aligns `HumanAuditReview` verdicts against LLM judge scores to compute **`HumanJudgeAgreement`** (`agreementRate`, faithfulness MAE, relevance MAE, and overall MAE) so judge drift stays measurable.
- **`OnlineCaseHarvester`**: harvests live user feedback `FeedbackRecord` entries (thumbs-down, thumbs-up, human `CORRECTED` answers) into queued `AnnotationCase` items or distillation candidates.

### 9.4 Governed Knowledge Distillation (3-Tier Hierarchy + Conflict Gate)

`rag/distill/KnowledgeDistiller.java` turns high-signal feedback and conversations into governed long-term knowledge while preventing unverified edits from corrupting authoritative documentation:

- **Three-tier `KnowledgeLayer` hierarchy**:
  - `OFFICIAL_DOC`: authoritative official documentation (highest trust baseline);
  - `VERIFIED_QA`: human-corrected or reviewed canonical Q&A;
  - `EXPERIENCE`: conversational or operational learnings (supports TTL expiration).
- **Conflict checking and mandatory approval gate**:
  1. `distillFromFeedback(...)` / `distillFromConversation(...)` produces `KnowledgeCandidate` records in `PENDING_REVIEW` status;
  2. `checkConflicts(candidate, ragService, dataset)` queries existing `OFFICIAL_DOC` clauses and automatically marks overlapping high-score matches as `CONFLICT_DETECTED` with attached conflicting `RagCitation`s;
  3. **`approveAndIngest(...)` enforcement gate**: rejects `REJECTED` candidates and **blocks unresolved `CONFLICT_DETECTED` candidates** until a reviewer explicitly resolves them via `approve(candidate, approvedBy)`; ingestion records provenance metadata including `knowledgeLayer`, `approvedBy`, `sourceSessionId`, and `expiresAt`.

### 9.5 Retrieval Hard-Negative Triplets and Agent Replay / SFT / DPO Exports

- **`HardNegativeTripletExporter`** (`rag.tuning`): exports contrastive-learning JSONL triplets (`query` / `positive` / `hardNegatives`) from `AnnotationCase` and `BenchmarkReport`, prioritizing **`ENTITY_CONTAMINATION` sibling-entity chunks** and high-scoring false positives for domain Embedding / Reranker fine-tuning.
- **Agent trajectory evaluation & fine-tuning flywheel** (`agent.eval` in `ai4j-agent`):
  - **`IoCaptureEvalBridge`**: reads `NodeIoRecord` entries from `IoCaptureSink` or JSONL capture files and joins them with online feedback into structured `AgentEvalCase` records (per-step MODEL turns, TOOL calls, `RagResult` sub-trace references, latencies, and token usage);
  - **`AgentReplayExperiment`**: runs controlled single-variable A/B replay experiments (Prompt A vs B, Model A vs B, RAG/Tool config A vs B) via `NodeReplayer`, producing an `AgentReplayComparisonReport`;
  - **`SftDpoExporter`**: exports three standard fine-tuning JSONL formats — **OpenAI Chat SFT** (`{"messages":[...]}`, preserving full `tool_calls` / `tool` trajectories), **ShareGPT SFT** (`{"conversations":[...]}`), and **DPO preference pairs** (`{"prompt":..., "chosen":..., "rejected":...}`, supporting both single-case human corrections and cross-case positive/negative pairing).

### 9.6 Pluggable Persistence Store SPIs

Feedback records, annotation queues, and distillation candidates are decoupled behind pluggable Store SPIs (`FeedbackStore`, `AnnotationStore`, `KnowledgeCandidateStore`). Default in-memory implementations work out of the box for development and tests, while production deployments can register JDBC, MongoDB, or Elasticsearch beans.

## 10. The 3 most common pitfalls

### 10.1 Annotation id and hit key do not match

This is the number-one cause of distorted offline metrics. You annotate with `doc-1`, but the stable key the hit computes is `doc-1#chunk-0`; as a result every relevant item is treated as a false negative and recall collapses to zero.

### 10.2 Judging "good or bad" by an absolute score

The number precision@K = 0.6 is meaningless on its own; it only means something compared to "0.5 before the strategy change". The core of offline evaluation is **comparison**, not a single point (use `RagExperimentRunner` + `BenchmarkDiffReport` to inspect per-case regressions and gains).

### 10.3 Treating offline metrics as answer quality, or skipping distillation conflict checks

Accurate retrieval does not guarantee a faithful answer — measure generation quality with `RagOnlineEvaluator` calibrated by `AuditSampler`. Likewise, ingesting live user feedback unvetted quickly pollutes authoritative knowledge; always route it through `KnowledgeDistiller.checkConflicts(...)` and the `approveAndIngest(...)` approval gate.

## 11. The conclusions to remember from this page

- `RagEvaluator` is a pure local, model-free single-case offline retrieval evaluator that aligns hits and labels via `RagHitSupport.stableKey(...)`;
- `ai4j-rag` builds the full RAG evaluation and data flywheel on top: `EvalDataset` → `RagBenchmarkRunner` / `RagExperimentRunner` → `FailureAttributionClassifier` → `AuditSampler` → `OnlineCaseHarvester` → `KnowledgeDistiller` → `HardNegativeTripletExporter`;
- `ai4j-agent`'s `IoCaptureEvalBridge` / `AgentReplayExperiment` / `SftDpoExporter` further bridge live Agent trajectories into controlled A/B replay and OpenAI SFT / ShareGPT / DPO fine-tuning exports.

## 12. Further reading

- [Local Persistent Stores, Pipeline Profiles, BM25F, and Knowledge Wiki Core](/docs/capabilities/rag/local-persistent-stores-and-profiles) (`RagPipelineProfile`, BM25F, `KnowledgeWikiCompiler`, `SyntheticQaGenerator`, `FailureAttributionClassifier`, `RagExperimentRunner`, and `KnowledgeDistiller` in practice)
- [AI4J Studio Knowledge Base (V1–V3)](/docs/products/coding-agent/knowledge-base) (zero-embedding Knowledge Wiki, 1-click Health Check AI Auto-Tuning, and governed session distillation with `mergeToWiki`)
- [Hybrid Retrieval](/docs/capabilities/rag/hybrid-retrieval)
- [Rerank](/docs/capabilities/rag/rerank)
- [Citations and Trace](/docs/capabilities/rag/citations-and-trace)
- [Query Planning](/docs/capabilities/rag/query-planning)
