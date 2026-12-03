---
title: "Hybrid Retrieval"
description: "Explains that the AI4J HybridRetriever is essentially a multi-retriever result fusion component rather than a fixed Dense+BM25 bundle: default RRF fuses by rank, deduplicates with a stable key, the fusion score semantics change, and there is deliberately no getHybridRagService convenience entry point."
tags: [concept]
---

# Hybrid Retrieval

In AI4J, `hybrid retrieval` is not a "mysterious black-box retriever" but a very concrete combiner:

- First, let multiple `Retriever`s each produce their own results
- Then deduplicate, fuse, and rerank those results
- Finally produce a unified `List<RagHit>`

The key point of this page is: **AI4J's current hybrid is essentially retrieval-result fusion, not a multi-stage agent.**

## 1. Where the source entry point is

First, six core classes:

- `rag/HybridRetriever.java`
- `rag/Retriever.java`
- `rag/DenseRetriever.java`
- `rag/Bm25Retriever.java`
- `rag/RrfFusionStrategy.java`
- `rag/RagHitSupport.java`

If you only read the doc name, it is easy to think of hybrid as "a fixed Dense + BM25 product capability". But from the implementation, it is really just:

```java
public class HybridRetriever implements Retriever
```

That is, it still obeys the ordinary `Retriever` contract. The upper-layer `DefaultRagService` does not care how many sub-retrievers are inside it; it simply calls it as one retrieval implementation.

## 2. The path a real hybrid retrieval goes through

The current execution order of `HybridRetriever.retrieve(query)` is clear:

1. Iterate over the `retrievers` passed in at construction
2. Each sub-`retriever` runs its own `retrieve(query)`
3. Normalize the hits with `RagHitSupport.prepareRetrievedHits(...)`
4. Let `FusionStrategy` compute a fusion contribution for each hit position
5. Merge identical hits by a stable key
6. Write the fusion score back into `RagHit`
7. Sort by final score in descending order
8. Trim the results by `query.topK`

If you want to grasp the main thread, the one sentence to remember is:

**HybridRetriever is not responsible for "finding knowledge", it is responsible for "merging the results of multiple knowledge finders".**

## 3. The default is not a "fixed Dense + BM25 bundle"

The constructor is:

```java
new HybridRetriever(List<Retriever> retrievers)
```

By default it only gives you two things:

- Combines a set of `Retriever`s
- If you do not specify a fusion strategy, uses `RrfFusionStrategy`

It does not require:

- A dense retriever
- A bm25 retriever
- One dense plus one sparse

So strictly speaking, a more accurate description of AI4J's hybrid is:

**A multi-retriever result fusion component.**

If you only pass in a single `Retriever`, the code still runs; it is just that "hybrid" has no engineering significance at that point.

### 3.1 Minimum usage

Default RAG is dense embedding retrieval:

```java
RagService rag = aiService.getRagService(
        PlatformType.OPENAI,
        vectorStore
);
```

If you want BM25, just give `Bm25Retriever` an in-memory corpus:

```java
Retriever bm25 = new Bm25Retriever(bm25Corpus);
RagService rag = new DefaultRagService(bm25);
```

If that corpus already comes out of the ingestion pipeline, there is no need to hand-maintain a second copy: `Bm25Retriever.fromChunks(...)` maps `IngestionResult.chunks` (or any `List<RagChunk>`) straight into a BM25 corpus, carrying `chunkId`/`documentId`/`chunkIndex`/`pageNumber`/`sectionTitle`/`metadata` along:

```java
IngestionResult result = pipeline.ingest(request);
Retriever bm25 = Bm25Retriever.fromChunks(result.getChunks());
```

If you want Dense + BM25 hybrid recall, assemble a `HybridRetriever` yourself:

```java
Retriever dense = new DenseRetriever(
        aiService.getEmbeddingService(PlatformType.OPENAI),
        vectorStore
);

Retriever bm25 = new Bm25Retriever(bm25Corpus);

Retriever hybrid = new HybridRetriever(Arrays.asList(dense, bm25));
RagService rag = new DefaultRagService(hybrid);
```

At query time it is still the ordinary `rag.search(...)`:

```java
RagResult result = rag.search(RagQuery.builder()
        .query("How long do I have to submit a medical reimbursement")
        .dataset("hr-docs")
        .embeddingModel("text-embedding-3-small")
        .topK(8)
        .finalTopK(4)
        .includeTrace(true)
        .build());
```

Choosing among these three forms is simple:

| Need | Use |
| --- | --- |
| Semantic similarity, variable phrasing | `DenseRetriever` |
| Proper nouns, error codes, policy numbers, API names | `Bm25Retriever` |
| Both matter | `HybridRetriever(Arrays.asList(dense, bm25))` |

:::note
AI4J currently has no `getHybridRagService(...)` convenience entry point. This is deliberate: hybrid requires you to explicitly provide the BM25 corpus and the sub-retriever combination, so it is not hidden inside `AiService` for now.
:::

### 3.2 Using it together with Query Planning

If you add a `RagQueryPlanner`:

```java
RagService rag = new DefaultRagService(
        hybrid,
        new NoopReranker(),
        new DefaultRagContextAssembler(),
        queryPlanner
);
```

The execution cost becomes:

```text
query variants × retrievers
```

For example, 3 query variants and 2 retrievers means 6 underlying retrievals. Turn it on only when recall quality demands it; do not enable it by default.

### 3.3 How it degrades when a sub-retriever fails

`HybridRetriever` is best-effort:

- When a sub-`Retriever` throws an exception, that path is skipped
- As long as at least one sub-`Retriever` succeeds, fusion continues and a successful result is returned
- Only if all non-empty sub-`Retriever`s fail is the first exception thrown

So in a Dense + BM25 scenario, a briefly unavailable vector store does not necessarily fail the whole RAG retrieval; as long as the BM25 path can still return results, the upper-layer `rag.search(...)` can keep working.

## 4. Fusion algorithms: RRF / RSF / DBSF

`FusionStrategy` is the extension point for fusion strategies. Three built-in implementations fall into two families:

- **Rank-based**: `RrfFusionStrategy` — looks only at rank, not at raw scores
- **Score-based**: `RsfFusionStrategy`, `DbsfFusionStrategy` — normalizes raw scores to the same scale and then sums them

They all implement the same interface:

```java
public interface FusionStrategy {
    List<Double> scoreContributions(List<RagHit> hits);
}
```

`HybridRetriever` calls `scoreContributions(...)` once for each sub-retriever's result list and accumulates the returned contributions onto the deduplicated hits.

### 4.1 Default RRF (by rank)

The default constructor uses:

```java
new RrfFusionStrategy()
```

`RrfFusionStrategy` defaults to `rankConstant = 60`; the contribution formula is effectively:

```java
1.0 / (rankConstant + rank)
```

This is the classic Reciprocal Rank Fusion idea.

This default has an important consequence:

**The default hybrid cares more about "a hit's rank within each retriever" than about the absolute value of the raw score.**

This means:

- A dense hit with a very high score but ranked 8th may not beat a bm25 rank-1 hit
- Retrievers do not need to normalize their scores to the same scale first
- Fusion is more stable, but some "raw similarity magnitude information" is sacrificed

### 4.2 RSF: Relative Score Fusion

If you want to preserve more of the raw score semantics, use `RsfFusionStrategy`:

```java
Retriever hybrid = new HybridRetriever(
        Arrays.asList(dense, bm25),
        new RsfFusionStrategy()
);
```

What it does: within each sub-retriever, it applies **min-max normalization** to the raw scores, mapping them to `[0, 1]`:

```java
contribution = (rawScore - min) / (max - min)
```

- The highest-scoring hit in that retriever gets 1.0
- The lowest-scoring gets 0.0
- The middle ones are linearly interpolated

Effect: scores from different retrievers are pulled to the same scale before being summed. A dense 0.95 and a bm25 12.0 are no longer swallowed by rank; they are compared by their relative position within each distribution.

### 4.3 DBSF: Distribution-Based Score Fusion

`DbsfFusionStrategy` goes one step further, using **z-score + sigmoid** normalization:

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

- First centers the scores using mean and standard deviation
- Then compresses them with a sigmoid into `(0, 1)`

Compared with RSF, DBSF is less sensitive to "individual extreme high scores": an outlier high score would skew RSF's min-max (other hits get pushed close to 0), but z-score + sigmoid converges it to near 1, leaving discrimination room for the remaining hits.

### 4.4 Fallback: fall back to rank when there is no score or scores have no discrimination

This is the most easily overlooked safety detail of the two score-based families.

Both `RsfFusionStrategy` and `DbsfFusionStrategy` extend `AbstractScoreFusionStrategy`. When a sub-retriever's results hit the following conditions, they **do not force normalization**; instead they fall back to an RRF-style rank-based contribution:

- `RagHit.score` is `null`
- The score set has no variance (all equal, `max - min ≈ 0`)

The fallback formula is:

```java
contribution = 1.0 / (rank)
```

:::note
This means: if one of your retrievers does not fill in `score` (for example a custom `Retriever` forgot to assign scores), RSF/DBSF will not crash but silently degrade to "by rank". If you assume that enabling DBSF guarantees score fusion, the result may be indistinguishable from RRF — in that case first check whether your sub-retrievers actually emit a discriminative `score`.
:::

### 4.5 How to choose among the three strategies

| Strategy | Looks at | Suitable for | Caveat |
| --- | --- | --- | --- |
| `RrfFusionStrategy` (default) | Rank | Retrievers whose score semantics and scales differ widely | Drops raw score magnitude |
| `RsfFusionStrategy` | Relative position of raw scores | Comparable score semantics, want to preserve magnitude | Sensitive to outlier high scores |
| `DbsfFusionStrategy` | Distribution of raw scores | Skewed score distributions, outliers present | Slightly more computation, more robust to extremes |

Switching strategies does not require changing the retrievers; only swap the second argument to `HybridRetriever`:

```java
// Default RRF
new HybridRetriever(Arrays.asList(dense, bm25));

// Custom RRF rankConstant
new HybridRetriever(Arrays.asList(dense, bm25), 40);

// Switch to score fusion
new HybridRetriever(Arrays.asList(dense, bm25), new RsfFusionStrategy());
new HybridRetriever(Arrays.asList(dense, bm25), new DbsfFusionStrategy());
```

There is no universally better choice — it depends on your embedding model, your BM25 corpus distribution, and your recall set size. The recommendation is to use the NDCG metric from [RAG Evaluation](/docs/capabilities/rag/evaluation) to run an A/B comparison on the same batch of labeled queries, rather than picking by gut feel.

## 5. How "the same hit" is determined

This is the most easily overlooked part of the hybrid implementation, yet the one that most affects result quality.

The key priority of `HybridRetriever.keyOf(hit, fallbackIndex)` is roughly:

1. `hit.id`
2. `documentId + chunkIndex`
3. `sourcePath + chunkIndex`
4. `sourceUri + chunkIndex`
5. `sourceName + sectionTitle + chunkIndex`
6. `content`
7. fallback index

This means the deduplication quality of hybrid depends heavily on whether you gave stable identifiers during the ingestion and retrieval stages.

If your `RagHit`:

- Has no `id`
- Has an unstable `documentId`
- Has a `chunkIndex` that changes on every chunking
- Or different sources merely happen to share the same content

Then the fusion results may exhibit two kinds of problems:

- Hits that should have been merged are not merged
- Hits that should not have been merged are merged by mistake

So hybrid quality is not only an algorithm problem but also an **identifier design problem**.

## 6. Which fields change on `RagHit` after fusion

After fusion completes, AI4J writes back several pieces of key information:

- `retrieverSource = "hybrid"`
- `retrievalScore = bestRetrievalScore`
- `fusionScore = accumulated fusion score`
- `score = fusionScore`
- `scoreDetails = source, rank, raw retrieval score, and fusion contribution for each sub-retriever`

Pay special attention to the semantics of `score` here.

During dense retrieval, `score` is more like a vector retrieval score; after rerank, `score` gets replaced by the rerank score; and in hybrid results, `score` has already become the effective post-fusion score.
So when reading `RagHit.score`, never interpret it without considering the stage.

The safest approach is to look at these together:

- `retrievalScore`
- `fusionScore`
- `rerankScore`
- `scoreDetails`

## 7. The roles Dense and BM25 each play in this chain

The logic of `DenseRetriever` is:

1. Use `IEmbeddingService` to generate a vector for the query
2. Call `VectorStore.search(...)`
3. Convert the returned `VectorSearchResult` into `RagHit`

It depends on:

- `query.embeddingModel`
- `query.dataset`
- The metadata quality in the vector store

The logic of `Bm25Retriever` is completely different:

1. Build a local BM25 index from the in-memory `corpus`
2. Tokenize the query
3. Compute term frequency, inverse document frequency, and length-normalized score
4. Output hits sorted by score

It does not depend on embeddings, nor on an external vector store.

So the real value of the hybrid combination is not "sticking two popular buzzwords together", but putting:

- Dense semantic recall
- Sparse / bm25 term-matching capability

into the same fusion chain.

## 8. Which layers `topK` actually applies to

This point is easy to misunderstand.

In the current implementation, `query.topK` affects at least two layers:

1. How many results each sub-`Retriever` returns on its own
2. How many results `HybridRetriever` keeps after fusion

If it is then handed to `DefaultRagService`, there is a third layer:

3. `query.finalTopK` trims again after rerank

There is also a recall-side threshold: `RagQuery.minScore` makes `DenseRetriever` drop hits whose vector-store `score` is below the value before fusion/rerank (hits without a score are kept). It only filters dense similarity scores — BM25 and fusion scores are a different unit and are not compared against it. Typical use: cut low-relevance noise that would otherwise ride into context via `topK` padding:

```java
RagQuery.builder().query("...").dataset("hr-docs")
        .embeddingModel("text-embedding-3-small")
        .minScore(0.72f)   // dense similarity threshold only
        .topK(8).finalTopK(4).build();
```

So when you feel "hybrid recall is too small", do not stare at only one layer. It could be:

- The dense sub-retriever trimmed first
- The bm25 sub-retriever trimmed first
- Hybrid trimmed again after fusion
- `finalTopK` trimmed once more after rerank

## 9. Enterprise Retrieval Governance and Extension Chain

On top of the baseline `DenseRetriever` + `Bm25Retriever` + `HybridRetriever`, AI4J provides a composable suite of retrieval governance components for multi-tenant, distributed, entity-sensitive, and high-reliability deployments.

### 9.1 `FilterExpression` AST and Full-Backend ACL Filtering

A flat `Map<String, Object>` filter can only express equality checks. Enterprise multi-role ACLs (such as matching any role in `allowedRoles`), document validity windows, and compound boolean predicates are unified under `vector/store/FilterExpression.java`:

- Supported operators: `eq`, `ne`, `in`, `containsAny`, `gt`, `gte`, `lt`, `lte`, `range(field, min, max)`, `and`, `or`, and `not`
- Backward-compatible migration: `FilterExpression.fromMap(exactFilters)` and `FilterExpression.combine(expr, map)` automatically intersect (AND) legacy equality maps with expression ASTs
- Full backend coverage: all 8 `VectorStore` backends (`InMemory`, `Qdrant`, `Milvus`, `PgVector`, `Redis`, `Pinecone`, `Elasticsearch`, `Chroma`) push `FilterExpression` predicates down to the native query engine and apply **fail-closed** post-filtering via `FilterEvaluator.matches(metadata, expr)` whenever a backend cannot natively evaluate a nested clause — preventing unauthorized data leakage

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
        .query("Annual leave rollover policy")
        .dataset("hr-docs")
        .filterExpression(aclFilter)
        .build());
```

### 9.2 Distributed Lexical Retrieval: `LexicalIndexStore`

An in-JVM list only fits small corpora or prototypes. Production multi-tenant, multi-replica lexical recall is decoupled behind the `rag/LexicalIndexStore.java` SPI, supporting `upsert`, `deleteByDocument`, `deleteByIds`, `deleteDataset`, and `FilterExpression`-aware `search`:

| Implementation | Underlying Engine | Filtering & Scoring | Best-Fit Scenario |
| --- | --- | --- | --- |
| `InMemoryLexicalIndexStore` | In-process inverted index | Thread-safe incremental BM25 + `FilterEvaluator` | Local tests, small private knowledge bases, Spring Boot default `memory` mode |
| `ElasticsearchLexicalIndexStore` | Elasticsearch `_bulk` / `_search` / `_delete_by_query` | Native BM25 with `FilterExpression` translated into ES `bool` queries (`term`/`terms`/`range`/`must_not`/`should`) | Large-scale distributed hybrid retrieval |
| `PostgresLexicalIndexStore` | PostgreSQL `ai4j_lexical_chunks` table | `to_tsvector('simple', content)` + `plainto_tsquery` + `ts_rank_cd`, combining JSONB `metadata @>` push-down with fail-closed `FilterEvaluator` verification | Teams already running PostgreSQL / PgVector without deploying a separate ES cluster |

Wrap any `LexicalIndexStore` with `Bm25Retriever.fromStore(lexicalIndexStore)` to plug it straight into `HybridRetriever`, and let `IngestionPipeline` keep it synchronized automatically on ingest, reindex, and delete.

### 9.3 Preventing Cross-Entity / Cross-Model Contamination: `EntityAliasRegistry` + `EntityAwareRetrievalRouter`

In hardware manuals, product catalogs, and versioned regulations, sibling models like `XR-3000` and `XR-3000 Pro` have nearly identical semantic embeddings, making pure vector retrieval prone to mixing specs from the wrong model. AI4J addresses this with two cooperating components:

1. **`EntityAliasRegistry`**: a thread-safe map from colloquial aliases to canonical entity keys (e.g., `"XR 3000 Pro Edition" -> "XR-3000 Pro"`), using **longest-match-first** span tracking (so `XR-3000 Pro` does not also match the shorter prefix `XR-3000`) plus built-in regex extraction for unregistered alphanumeric model/standard codes (such as `XR-3000S`, `STM32F407`, `GB/T-1234`).
2. **`EntityAwareRetrievalRouter`**: decorates any `Retriever` and resolves canonical entities from `RagQuery.entityHints` and the query text:
   - **Single entity**: `Mode.BOOST_AND_PENALIZE` (default) boosts matching-entity chunks (default `1.35f`) and penalizes foreign-entity chunks (default `0.45f`); `Mode.STRICT_FILTER` appends a hard `containsAny("entityKeys", entities)` filter.
   - **Multi-entity comparison** (e.g., `"Compare XR-3000 and XR-3000 Pro"`): fans out scoped sub-retrievals concurrently per entity and merges results via round-robin interleaving so every compared entity gets fair representation in context.
   - **Unspecified entity with multi-model hits**: works with `DefaultRagService` to detect cross-entity ambiguity and return `RagConfidenceStatus.AMBIGUOUS_ENTITIES` along with `candidateEntities`, prompting clarification instead of blending incompatible facts.

### 9.4 Parent Chunk Expansion: `ParentExpandingRetriever`

When documents are ingested with `ParentChildChunker`, vector and lexical indexes match fine-grained `CHILD` chunks. Wrapping the retriever in `ParentExpandingRetriever(delegate, documentChunkStore)` (when `RagQuery.expandParent = true`):

1. Batch-loads the corresponding `PARENT` chunks by `parentChunkId` from `DocumentChunkStore`;
2. Deduplicates sibling child hits sharing the same parent, keeping the highest score and recalculating ranks;
3. **Merges all matched child `bboxes` and `mediaRefs`** onto the expanded parent hit, so frontend PDF highlight boxes pinpoint the exact matched paragraphs while the model receives the complete surrounding section.

### 9.5 Confidence Guardrails, Outbound Redaction, and Stage Telemetry

- **`RagConfidenceStatus`**: every search result reports a structured confidence status:
  - `SUFFICIENT`: relevant evidence passed score thresholds with no unresolved multi-entity ambiguity;
  - `LOW_CONFIDENCE`: no hits or top score fell below `confidenceThreshold` / `minRerankScore`, enabling automatic abstention in `RagPipeline` (`autoAbstainOnLowConfidence`) or query reformulation by an Agent;
  - `AMBIGUOUS_ENTITIES`: no entity was specified in the query yet multiple distinct models/entities were recalled, returning `candidateEntities` for disambiguation in `RagPipeline` or AG-UI frontends.
- **`TextRedactor`**: pluggable redaction before sending document text or user queries to external Embedding / VLM / LLM providers; built-in `TextRedactor.standardPii()` masks common API keys (`sk-` / `AIza`), emails, mainland China mobile numbers, and 18-digit ID numbers (default `TextRedactor.noop()`).
- **`RagStageListener`**: attached to `RagQuery` / `DefaultRagService` to emit `onStageStarted(stage)` and `onStageFinished(stage, elapsedMs, hitCount)` callbacks for `plan`, `retrieve`, `rerank`, and `assemble`, powering backend observability and live AG-UI progress updates.

## 10. What the current implementation does not do

`HybridRetriever` itself stays focused on a single responsibility — fusing results from multiple `Retriever`s — instead of absorbing query rewriting, retries, or context assembly:

- Query rewriting and expansion belong to `RagQueryPlanner`
- Entity disambiguation belongs to `EntityAwareRetrievalRouter`
- Parent context restoration belongs to `ParentExpandingRetriever`
- Fine-grained relevance re-scoring belongs to `Reranker`
- Token-budget trimming and citation formatting belong to `RagContextAssembler`

This explicit decorator layering lets you compose only what you need rather than adopting an indivisible black box.

## 11. The 4 most common pitfalls

### 11.1 Treating the default RRF as score fusion

The default implementation mainly consumes rank, not raw score magnitude. Do not assume that a dense 0.91 and a bm25 17.4 will be directly compared numerically.

### 11.2 Hits without a stable id

Without stable identifiers, the deduplication quality of hybrid drops noticeably, and `scoreDetails` also becomes harder to interpret.

### 11.3 Looking only at the final `score`

The post-fusion `score` is no longer the underlying retrieval score. When troubleshooting, always look at `scoreDetails` together with it.

### 11.4 Assuming rerank is unnecessary after hybrid

Hybrid solves "multi-source recall fusion", not "final query-oriented relevance ranking". These two layers are not mutually exclusive.

## 12. When to extend it

If you encounter any of the following situations, you should consider extending rather than forcing the defaults:

- You want to preserve different retriever score semantics more prominently
- You have strong domain rules and need to weight by source
- Your hit key needs a more stable business primary key
- You want hybrid to accommodate more than just dense/bm25 paths

There are three main extension points:

- A custom `Retriever`
- A custom `FusionStrategy`
- A custom `LexicalIndexStore` / `EntityAliasRegistry`

Rather than modifying `DefaultRagService`.

## 13. The conclusion to remember from this page

AI4J's hybrid retrieval architecture centers on **`HybridRetriever`** as a multi-path fusion hub and extends outward into a composable enterprise retrieval governance layer:

- Multi-path fusion: `DenseRetriever` + `Bm25Retriever` (backed by in-memory / Elasticsearch / PostgreSQL `LexicalIndexStore`), with switchable RRF / RSF / DBSF strategies
- Permissions & filtering: `FilterExpression` AST pushed down across all 8 `VectorStore` backends with fail-closed `FilterEvaluator` verification
- Quality & guardrails: `EntityAwareRetrievalRouter` for anti-contamination, `ParentExpandingRetriever` for parent-chunk restoration, `RagConfidenceStatus` guardrails, `TextRedactor` masking, and `RagStageListener` live stage callbacks

## 14. Further reading

- [RAG Evaluation](/docs/capabilities/rag/evaluation)
- [Query Planning](/docs/capabilities/rag/query-planning)
- [Rerank](/docs/capabilities/rag/rerank)
- [Citations and Trace](/docs/capabilities/rag/citations-and-trace)
- [Vector Store and Backends](/docs/capabilities/rag/vector-store-and-backends)
