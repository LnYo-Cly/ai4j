---
title: "Local Persistent Stores, Pipeline Profiles, and RAG 2.0 Optimization Core"
description: "Deep dive into AI4J's pure Java 8 zero-dependency local persistent RAG stores (LocalFileVectorStore, LocalFileLexicalIndexStore, LocalFileDocumentChunkStore, LocalFileMediaAssetStore), versioned RagPipelineProfile presets and hot-reload boundary, and the ai4j-rag auto-optimization and governed distillation core."
tags: [concept, rag, storage, evaluation]
---

# Local Persistent Stores, Pipeline Profiles, and RAG 2.0 Optimization Core

Most RAG stacks leave an awkward gap between "local single-machine prototypes" and "enterprise server deployments": either local development uses ephemeral in-memory demos that lose state on restart, or every developer is forced to spin up Qdrant, Elasticsearch, and PostgreSQL just to get started.

AI4J bridges that gap on a **pure Java 8** foundation, separating local persistent storage, declarative pipeline profiles, and the enterprise RAG 2.0 evaluation/optimization/distillation core into three clean layers:

| Layer | Module | Core Classes | Problems Solved |
| :--- | :--- | :--- | :--- |
| **Zero-Dependency Local Persistent Stores** | `ai4j` | `LocalFileVectorStore`, `LocalFileLexicalIndexStore`, `LocalFileDocumentChunkStore`, `LocalFileMediaAssetStore`, `LocalFileStoreSupport`, `ChunkOffsetLocator` | Persistent vector search, CJK+Latin BM25 lexical search, full-document + parent/child chunk offset alignment, and atomic shadow reindexing with zero external databases |
| **Declarative Pipeline Profile** | `ai4j` | `RagPipelineProfile` (4 built-in presets + 8 chunker strategies) | Strict split between ingestion-time settings (reindex required) and retrieval-time settings (hot-reloadable), plus automatic BM25 fallback when no embedding model is configured |
| **RAG 2.0 Optimization & Distillation Core** | `ai4j-rag` | `SyntheticQaGenerator`, `FailureAttributionClassifier`, `RagExperimentRunner`, `KnowledgeDistiller` | Cold-start synthetic QA generation, 6-class deterministic root-cause attribution, multi-variant ranked A/B experiments, and 3-layer conflict-gated knowledge distillation |

These primitives work directly in any Java 8 SDK application and also power the [AI4J Studio Knowledge Base (V1 + V2)](/docs/products/coding-agent/knowledge-base).

---

## 1. Pure Java 8 Zero-Dependency Local Persistent Stores

All four local file-backed stores implement AI4J's standard SPI interfaces (`VectorStore`, `LexicalIndexStore`, `DocumentChunkStore`, `MediaAssetStore`), making them drop-in interchangeable with remote backends while requiring no SQLite, JNI, or third-party infrastructure.

### 1.1 Shared Path-Safety & Atomic I/O Foundation (`LocalFileStoreSupport`)

Every local store delegates path safety and file durability to `io.github.lnyocly.ai4j.vector.store.LocalFileStoreSupport`:

- **Strict path-traversal guards**: `normalizeDataset(...)`, `validateSafeIdentifier(...)`, and `safeResolve(rootDir, segments...)` reject `.`, `..`, `/`, `\`, NUL bytes, and control characters, and fail closed if the normalized target escapes `rootDir`.
- **Case-insensitive filesystem-safe keys**: `toDatasetKey(...)` and `toDocumentKey(...)` encode logical identifiers as `<slug>_<sha256_prefix_16>` (an empty dataset maps to `_default`), preventing collisions on Windows/macOS and eliminating illegal path characters.
- **Windows-safe atomic replacement**: `atomicWriteBytes(...)` / `atomicMove(...)` write to a sibling `.tmp` file before moving with `ATOMIC_MOVE + REPLACE_EXISTING`, retrying briefly with backoff on transient Windows `AccessDeniedException` and cleaning up temp artifacts on error.
- **Fail-closed filter compilation (`compileFilter`)**: compiles `FilterExpression` and legacy `Map<String, Object>` filters into strict predicates; malformed maps or null/blank keys compile to `MATCH_NONE` so a bad filter never silently widens a search or delete.

### 1.2 `LocalFileVectorStore` (Binary Persistent Vector Store)

Source: `ai4j/src/main/java/io/github/lnyocly/ai4j/vector/store/LocalFileVectorStore.java`

- **Full capability flags**: all six `VectorStoreCapabilities` flags are enabled (`dataset`, `metadataFilter`, `metadataLookup`, `idLookup`, `deleteByFilter`, `returnStoredVector`).
- **On-disk layout**: each dataset persists independently under `datasets/<datasetKey>/vectors.bin` with magic header `0x41493456` (`AI4V`), `FORMAT_VERSION = 1`, dataset name, dimension, record count, raw `float32` vectors, text content, and UTF-8 JSON metadata. L2 norms are precomputed on load for exact cosine similarity scoring.
- **Strict dimension locking & fail-fast batch validation**: `upsert(...)` validates the entire batch before mutating memory or disk — rejecting `null`, `NaN`, `Infinite`, or dimensions above `65536`. Each dataset locks its vector dimension (`getDimension(dataset)`), failing the whole batch on mismatch without leaving partial writes.
- **Atomic shadow rebuild**: `rebuildDatasetAtomically(dataset, writer)` and `replaceDatasetFrom(targetDataset, shadowStore, sourceDataset)` build a shadow copy under `.shadows/<uuid>/` and fully validate the shadow binary payload before acquiring the live write lock to swap files and cache.

### 1.3 `LocalFileLexicalIndexStore` (Persistent BM25 Lexical Index)

Source: `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/LocalFileLexicalIndexStore.java`

- **Standalone zero-embedding retrieval**: implements `LexicalIndexStore` with CJK + Latin tokenization (`DefaultTextTokenizer`) and persisted BM25 scoring (default `k1 = 1.5`, `b = 0.75`). Even without an embedding model configured, `Bm25Retriever.fromStore(lexicalStore)` delivers full lexical search out of the box.
- **On-disk layout**: each dataset persists at `datasets/<datasetKey>/lexical.jsonl`, starting with a metadata header line (`{"type":"meta","schemaVersion":1,"dataset":"..."}`) followed by one JSON object per chunk (`{"type":"chunk","chunk":{...}}`).
- **Full governance & shadow rebuild**: supports `FilterEvaluator` filtered search, `deleteByDocument(...)`, `deleteByIds(...)`, `deleteByFilter(...)`, `deleteDataset(...)`, and `rebuildDatasetAtomically(...)` / `replaceDatasetFrom(...)`.

### 1.4 `LocalFileDocumentChunkStore` & `ChunkOffsetLocator` (Source Text, Generation Swaps & Offset Alignment)

Sources: `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/ingestion/LocalFileDocumentChunkStore.java` and `ChunkOffsetLocator.java`

- **Generation-pointer swaps**:
  - Layout: `datasets/<datasetKey>/active.json` (`schemaVersion = 1`) points to `generations/gen_<uuid>/`, which holds `manifest.json` (lightweight `DocumentSummary` catalog + `chunkId -> documentId` index) and per-document files under `docs/<docKey>.json` (`StoredDocument`, storing metadata, normalized full source text `normalizedContent`, and ordered parent/child `RagChunk` records).
  - Supports `saveDocument(...)` (full atomic replacement without leaking stale metadata from earlier versions), `mergeDocument(...)` (non-destructive chunk merge), `getDocument(...)`, `listDocuments(...)`, and `rebuildDatasetAtomically(...)` / `replaceDatasetFrom(...)` (strictly validates every manifest and document file in the shadow generation before atomically flipping `active.json` and pruning the previous generation).
- **Deterministic character-offset alignment (`ChunkOffsetLocator.locateAll`)**:
  - Runs a two-pass alignment against `normalizedContent`: Pass 1 locates non-`CHILD` chunks (`PARENT`, `STANDALONE`, `TABLE`, `SCHEMA`); Pass 2 locates `CHILD` chunks strictly inside their parent chunk's character window first (with full-document and parent-window fallbacks).
  - Applies exact substring search, a whitespace-collapsed back-mapping index (`NormalizedTextIndex`), and start/end anchor matching (skipping repeated headers on split Markdown tables), writing canonical bounds onto `chunk.charStart`/`chunk.charEnd` and mirroring them to metadata `startOffset`/`endOffset` so desktop/TUI citation viewers can highlight and jump to the exact passage.

### 1.5 `LocalFileMediaAssetStore` (Local Multimodal Asset Store)

Source: `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/ingestion/LocalFileMediaAssetStore.java`

Persists raw extracted image bytes (`<key>.bin`) alongside a JSON sidecar (`<key>.meta.json` holding `caption`, `visualDescription`, `pageNumber`, and `bbox`), deletes cleanly by `documentId`, and exposes **only safe relative or HTTP preview URLs** in `RagMediaRef.url` — never raw local filesystem paths.

### 1.6 Minimal Pure Java 8 Local Setup Example

```java
import io.github.lnyocly.ai4j.rag.Bm25Retriever;
import io.github.lnyocly.ai4j.rag.DefaultRagService;
import io.github.lnyocly.ai4j.rag.LocalFileLexicalIndexStore;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.vector.store.LocalFileVectorStore;

import java.nio.file.Path;
import java.nio.file.Paths;

Path root = Paths.get(System.getProperty("user.home"), ".my-app", "kb");
LocalFileVectorStore vectorStore = new LocalFileVectorStore(root.resolve("vectors"));
LocalFileLexicalIndexStore lexicalStore = new LocalFileLexicalIndexStore(root.resolve("lexical"));
LocalFileDocumentChunkStore chunkStore = new LocalFileDocumentChunkStore(root.resolve("chunks"));

// 1. Pick a curated profile (automatically degrades to BM25 when embeddingModel is unset)
RagPipelineProfile profile = RagPipelineProfile.techDoc();

// 2. Run pure BM25 without an embedding model, or wire HybridRetriever when embeddings are ready
RagService ragService = new DefaultRagService(Bm25Retriever.fromStore(lexicalStore));

// 3. Rebuild atomically whenever chunking or embedding settings change
vectorStore.rebuildDatasetAtomically("docs", (shadowStore, dataset) -> {
    // Upsert freshly embedded records into shadowStore; any exception leaves live data untouched
});
```

---

## 2. `RagPipelineProfile`: Versioned Pipeline Spec & 4 Curated Presets

Source: `ai4j/src/main/java/io/github/lnyocly/ai4j/rag/RagPipelineProfile.java`

`RagPipelineProfile` (`CURRENT_SCHEMA_VERSION = 1`) is a Jackson-serializable (`toJson()` / `fromJson(String)`) pipeline specification whose primary design rule is **separating index-invalidating ingestion settings from hot-reloadable retrieval settings**.

### 2.1 Ingestion-Side vs. Retrieval-Side Boundary: `requiresReindex(...)`

When evaluating `currentProfile.requiresReindex(nextProfile)`:

| Group | Fields | Effect of Changing |
| :--- | :--- | :--- |
| **Ingestion-Side** | `preset`, `chunker`, `chunkSize`, `chunkOverlap`, `embeddingModel`, `embeddingDimensions`, `enableVisionDescription`, `enableRedactor` | Returns `true` — requires an atomic shadow reindex to keep persisted chunks and vectors consistent |
| **Retrieval-Side** | `retrievalMode`, `topK`, `searchTopK`, `hybridVectorWeight`, `enableQueryPlanner`, `enableReranker`, `rerankerModel`, `confidenceThreshold`, `autoAbstain` | Always returns `false` — **hot-reloads immediately** with zero reindexing cost |

### 2.2 Built-In Presets Comparison

Obtainable via static factory methods or `RagPipelineProfile.forPreset(Preset)`:

| Preset (`Preset`) | Factory | Default `chunker` | `chunkSize` / `overlap` | `topK` / `searchTopK` | `hybridVectorWeight` | Query Planner / Reranker | `confidenceThreshold` / `autoAbstain` | Best For |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `AUTO_ROUTING` | `autoRouting()` | `AUTO_ROUTING` | `1000` / `150` | `5` / `20` | `0.60` | Off / Off | `0.25` / Off | General default; auto-routes large tables (`TabularSchemaChunker`), Markdown heading docs (`MarkdownStructureChunker`), and regular prose (`TableAwareChunker`) |
| `TECH_DOC` | `techDoc()` | `PARENT_CHILD` | `800` / `120` | `6` / `24` | `0.55` | On / On | `0.30` / On | Technical documentation & manuals; parent-child expansion, exact identifier/model-number lexical recall, reranking, and low-confidence abstention |
| `TABULAR_DATA` | `tabularData()` | `TABULAR_SCHEMA` | `1200` / `0` | `5` / `20` | `0.45` | Off / Off | `0.25` / Off | CSV/TSV/Markdown tables & reports; preserves small tables intact, emits schema summaries for large tables, and tilts hybrid weight toward lexical recall |
| `MULTIMODAL_DOC` | `multimodalDoc()` | `MARKDOWN_STRUCTURE` | `900` / `150` | `6` / `24` | `0.65` | On / On | `0.30` / On | Image/chart-heavy documents; enables `enableVisionDescription = true` with structured Markdown chunking, query planning, and reranking |

### 2.3 Chunker Construction & Automatic BM25 Degradation

- **`buildChunker()`**: instantiates the matching `Chunker` for all 8 `ChunkerStrategy` values (`AUTO_ROUTING`, `RECURSIVE`, `SENTENCE`, `MARKDOWN_STRUCTURE`, `PARENT_CHILD`, `TABLE_AWARE`, `TABULAR_SCHEMA`, `DELIMITER_QA`). For `PARENT_CHILD`, it automatically sets `parentSize = max(chunkSize * 2, 1600)` combining `MarkdownStructureChunker` and `RecursiveTextChunker`.
- **`effectiveRetrievalMode()`**: whenever `embeddingModel` is `null` or blank, automatically returns `RetrievalMode.LEXICAL_ONLY` regardless of whether `HYBRID` or `DENSE_ONLY` was requested — preventing missing embedding credentials from blocking dataset creation, ingestion, or search.

```java
RagPipelineProfile current = RagPipelineProfile.autoRouting();
RagPipelineProfile tuned = current.toBuilder()
        .topK(6)
        .searchTopK(24)
        .hybridVectorWeight(0.45d)
        .build();

// Only retrieval-side fields changed -> false (hot-applies immediately)
boolean needReindex = current.requiresReindex(tuned);

// Returns LEXICAL_ONLY if embeddingModel is unset
RagPipelineProfile.RetrievalMode effective = tuned.effectiveRetrievalMode();

// Instantiates the matching Chunker
Chunker chunker = tuned.buildChunker();
```

---

## 3. Enterprise RAG 2.0 Optimization & Distillation Core (`ai4j-rag`)

Built on top of Core SDK, the `ai4j-rag` module delivers the offline evaluation, attribution, multi-variant experimentation, and governed distillation engine used both in standalone Java services/CI pipelines and inside Studio Knowledge Base V2.

### 3.1 `SyntheticQaGenerator`: Cold-Start Golden Eval Generation

Source: `ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/SyntheticQaGenerator.java`

- Generates seed `AnnotationCase` entries (`Status.DRAFT`, `SourceType.SYNTHETIC`) directly from ingested `List<RagChunk>`, complete with `expectedDocIds`, `expectedChunkIds`, `targetEntities`, `referenceAnswer`, and `mustContain`.
- Automatically covers three question categories:
  - **Single-fact QA (`single-fact-qa`)**
  - **Table / figure QA (`table-figure-qa`)**: detects `mediaRefs`, Markdown table separators, and figure/table captions
  - **Cross-entity comparison QA (`entity-comparison`)**: when chunks span multiple distinct entities (`entityKeys` / `ENTITY_LABEL`), pairs representative passages to test entity disambiguation (configurable via `generateComparisonCases` and `maxComparisonPairs`).

### 3.2 `FailureAttributionClassifier`: 6-Class Deterministic Root-Cause Attribution

Source: `ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/FailureAttributionClassifier.java`

Inspects expected doc/chunk IDs, pre-rerank `trace.retrievedHits`, post-rerank `trace.rerankedHits`, text constraints, and optional LLM judge scores in strict priority order to assign a `FailureAttribution`:

1. **`ENTITY_CONTAMINATION`** (highest priority): cross-entity contamination detected or `AMBIGUOUS_ENTITIES` confidence status.
2. **`RERANK_ORDER_ERROR`**: expected evidence appeared in pre-rerank retrieval but was dropped by the reranker or demoted with MRR below threshold (default `minMrrThreshold = 0.5`).
3. **`INGESTION_DEFECT`**: expected doc/chunk was recalled, but content is corrupted/too short (`< 5` chars), missing `mustContain` tokens, or below `minContextRelevanceThreshold` (default `0.6`).
4. **`RETRIEVAL_MISS`**: expected evidence was missing from final hits, or Recall@K fell below `minRecallThreshold` (default `0.5`).
5. **`KNOWLEDGE_GAP`**: `expectedPresentInCorpus = false`, or (when no expected IDs are supplied) empty hits / `LOW_CONFIDENCE` / low context relevance.
6. **`AGENT_OR_GEN_DEFECT`**: grounded evidence was recalled cleanly, yet answer failed `mustContain`/`mustNotContain` or faithfulness/answer-relevance thresholds (default `0.7`).
7. **`NONE`**: case passed cleanly.

### 3.3 `RagExperimentRunner`: Multi-Variant Ranked Experiments & Baseline Diffs

Source: `ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/eval/RagExperimentRunner.java`

- Evaluates multiple named `RagExperimentRunner.Variant` definitions (`RagPipeline` or `RagService`) against the same `EvalDataset`.
- Produces an `ExperimentSuiteReport` ranked deterministically by:
  `passRate` (desc) → `crossEntityContaminationRate` (asc) → `avgNdcg` (desc) → `avgRecallAtK` (desc) → `avgMrr` (desc) → `avgFaithfulness` (desc) → `p95LatencyMs` (asc).
- Computes a per-case `BenchmarkDiffReport` against the designated `baselineName`, tagging every case as `IMPROVED`, `REGRESSED`, or `UNCHANGED` alongside metric deltas.

### 3.4 `KnowledgeDistiller`: 3-Layer Authority Hierarchy & Conflict Gate

Source: `ai4j-rag/src/main/java/io/github/lnyocly/ai4j/rag/distill/KnowledgeDistiller.java`

- **Three-tier `KnowledgeLayer` hierarchy**:
  - `OFFICIAL_DOC`: authoritative corporate manuals, specifications, and policies (protected baseline);
  - `VERIFIED_QA`: human-corrected or reviewed canonical Q&A;
  - `EXPERIENCE`: practical troubleshooting experience distilled from conversations (supports optional `defaultTtlMs` expiration).
- **Governed workflow**:
  1. `distillFromFeedback(record)` or `distillFromConversation(...)` creates a `PENDING_REVIEW` `KnowledgeCandidate`.
  2. `checkConflicts(candidate, ragService, dataset)` queries `OFFICIAL_DOC` passages first; high-score matches (`conflictScoreThreshold`, default `0.75`) or high lexical overlap (`lexicalOverlapThreshold`, default `0.50`) automatically mark the candidate `CONFLICT_DETECTED` with attached conflicting `RagCitation`s.
  3. **`approveAndIngest(...)` hard gate**: rejects `REJECTED` candidates and **blocks unresolved `CONFLICT_DETECTED` candidates** until explicitly resolved via `approve(candidate, approvedBy)`. Ingestion stamps provenance metadata (`knowledgeLayer`, `approvedBy`, `sourceSessionId`, `expiresAt`).

### 3.5 End-to-End Experiment & Distillation Skeleton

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

// 1. Generate cold-start evaluation seeds
SyntheticQaGenerator generator = SyntheticQaGenerator.builder()
        .chatService(chatService)
        .model("gpt-4o-mini")
        .maxCasesPerChunk(2)
        .build();
List<AnnotationCase> seeds = generator.generate(chunks, "product-docs");

// 2. Compare named variants with 6-class failure attribution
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

// 3. Governed distillation with OFFICIAL_DOC conflict protection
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

## 4. Further Reading

- [AI4J Studio Knowledge Base (V1 + V2)](/docs/products/coding-agent/knowledge-base) — Productized layer across Daemon REST/SSE APIs, Desktop 3-pane workbench, OpenTUI `/kb`, AI Auto-Tune, Session Distill, and local read-only MCP
- [Vector Store and Backends](/docs/capabilities/rag/vector-store-and-backends) — Unified `VectorStore` contract across 7 external backends, `InMemoryVectorStore`, and `LocalFileVectorStore`
- [RAG Evaluation](/docs/capabilities/rag/evaluation) — Offline retrieval metrics, `RagBenchmarkRunner`, human audit sampling, and SFT/DPO fine-tuning exports
- [Search and RAG Overview](/docs/capabilities/rag/overview) — Full Search & RAG architecture map
