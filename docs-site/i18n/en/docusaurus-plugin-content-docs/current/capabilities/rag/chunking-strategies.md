---
title: "Chunking Strategies"
description: "Explains the actual behavior and boundaries of AI4J's default RecursiveTextChunker: it only fills documentId/content/chunkIndex, does not auto-generate chunkId, page numbers, or section metadata, and how chunk boundary stability governs downstream retrieval deduplication and citation quality."
tags: [concept]
---

# Chunking Strategies

Many RAG docs describe `chunking` as "cutting a long document into a few pieces."
In AI4J, that framing is too thin. From the source, chunking determines far more than text length — it also determines:

- whether hit boundaries are stable
- whether `documentId + chunkIndex` is reusable
- whether citations can trace back to the correct passage
- whether metadata can flow all the way through to retrieval results

So what this page actually covers is: **what AI4J's current default chunker does, and what it deliberately does not do for you.**

## 1. Where the source entry points are

The four most important entry points today are:

- `rag/ingestion/Chunker.java`
- `rag/ingestion/RecursiveTextChunker.java`
- `rag/RagChunk.java`
- `document/RecursiveCharacterTextSplitter`

The default implementation is:

```java
public class RecursiveTextChunker implements Chunker
```

Behind it is not a semantic splitter; it is a wrapper layer over a character-based recursive splitter.

## 2. The `Chunker` contract is deliberately thin

The interface signature is:

```java
List<RagChunk> chunk(RagDocument document, String content)
```

This shows AI4J's design intent at the chunking layer is unambiguous:

- give you a document object
- give you a piece of raw text
- you return a list of `RagChunk`

It does not mandate:

- a PDF parsing strategy
- a Markdown structure preservation strategy
- a heading detection strategy
- a table-specific splitting strategy

In other words, the current chunking layer is an **open contract**, not a product layer with "enough document intelligence built in."

## 3. What the default `RecursiveTextChunker` actually does

The default implementation is very direct:

1. If `content` is empty, return an empty list
2. Call `splitter.splitText(content)` to obtain a number of text fragments
3. Generate a `RagChunk` per fragment
4. Populate only:
   - `documentId`
   - `content`
   - `chunkIndex`

The most important fact here is:

:::note
**The default chunker does not automatically populate `chunkId`, `pageNumber`, `sectionTitle`, or `metadata`.**
:::

Yet `RagChunk` explicitly supports these fields:

- `chunkId`
- `documentId`
- `content`
- `chunkIndex`
- `pageNumber`
- `sectionTitle`
- `metadata`

This shows the default implementation is positioned as "a text-splitting base component that runs end to end," not "a complete semantic-structure splitter."

### 3.1 Built-in alternative: `SentenceTextChunker`

Besides recursive character splitting, the SDK ships `SentenceTextChunker` (same `rag.ingestion` package):

```java
.chunker(new SentenceTextChunker(500, 50))
```

Key differences from `RecursiveTextChunker`:

- **Sentences are never cut**: boundaries are detected on `。！？；`, `.!?;`, and line breaks, then whole sentences are greedily packed into `chunkSize` — retrieval snippets and citation display read naturally
- A single sentence longer than `chunkSize` falls back to a hard character cut (with `chunkOverlap` overlap) so no content is lost
- Line breaks are boundaries; closing quotes/brackets after terminal punctuation stay inside the sentence
- Same output contract: only `documentId` / `content` / `chunkIndex` are populated

How to choose: keep recursive splitting (the default) for general/mixed documents; prefer sentence splitting for chat logs, FAQs, and corpora where sentence-level semantics matter.

### 3.2 Built-in alternative: `SemanticTextChunker` (with Bounded Batched Embedding)

One step further, `SemanticTextChunker` (same `rag.ingestion` package) cuts on **semantic boundaries** rather than a character budget:

```java
.chunker(new SemanticTextChunker(embeddingService, "text-embedding-3-small", 2000, 0.95, 32))
```

What it actually does in source:

- Reuses `SentenceTextChunker`'s sentence splitting to get a sentence list
- **Bounded batched embedding**: calls `IEmbeddingService` in bounded batches of `embedBatchSize` (default `32`), preventing long documents from exceeding provider batch-size or token limits in a single embedding request
- Computes cosine distance between adjacent sentences, then cuts wherever the distance exceeds the `breakpointPercentile` (default `0.95`, linear interpolation) of the document's own distance distribution — i.e., where the topic changes
- Packs the resulting semantic groups into chunks of at most `maxChunkSize` (default 2000 chars), falling back to a hard character cut for oversized groups, and records `chunkStrategy = "semantic"` along with `chunkRole`

The key difference is worth stating plainly: recursive/sentence chunking asks "how long is this piece", semantic chunking asks "is this sentence still talking about the same thing as the previous one". For long documents whose topics jump around (multi-topic FAQs, meeting notes, tutorial collections), it avoids stitching two unrelated topics into one chunk — the direct fix for the "two unrelated paragraphs cut together" problem from §7.

How to choose: default recursive splitting for short or well-structured documents; `SentenceTextChunker` when sentence boundaries must survive; `SemanticTextChunker` when the corpus mixes topics and the embedding cost is worth the boundary quality.

### 3.3 Enterprise Composable Chunker Matrix (7+ Built-in `Chunker`s)

Beyond the baseline recursive, sentence, and semantic splitters, `rag.ingestion` ships a full family of **composable chunkers**. Every implementation honors the same `Chunker` contract and can be nested freely using decorator and routing patterns:

| Chunker | Strategy / Role | Core Behavior & Metadata Output | Best-Fit Corpus |
| --- | --- | --- | --- |
| `MarkdownStructureChunker` | `markdown-structure` / `STANDALONE`, `TABLE` | Parses `#`..`######` heading stacks, backfills `sectionTitle`, `sectionPath`, and character offsets `charStart`/`charEnd`; keeps fenced code blocks and small tables intact; splits oversized sections with overlap | Technical docs, API manuals, MinerU / Docling Markdown output |
| `TableAwareChunker` | `table-aware` / `TABLE` + fallback chunker | Detects Markdown pipe tables: preserves small tables whole as `ChunkRole.TABLE`; splits large tables by row groups while **automatically repeating the header row and alignment separator on every sub-chunk**; delegates non-table prose to a configurable `fallbackChunker` (default `RecursiveTextChunker`) | Spec sheets, pricing/financial tables, parameter comparison matrices |
| `TabularSchemaChunker` | `tabular-schema` / `SCHEMA` | When a CSV / TSV / Markdown table exceeds the row threshold (default `50` rows), avoids shattering it into hundreds of low-signal chunks; instead emits one compact `ChunkRole.SCHEMA` summary chunk (table name, `tabularColumns`, `tabularRowCount`, and default `5` sample rows) so retrieval discovers the table and hands exact filtering/aggregation to `tabular_query`; falls back to `TableAwareChunker` below the threshold | Large Excel/CSV exports, ops inventories, BOM spreadsheets |
| `DelimiterQaChunker` | `delimiter-qa` / `QA` | Splits by English/Chinese Q&A headings (`Q:` / `Question:` / `问：` / `问题：`), custom regex delimiters (`byDelimiter(...)`), or horizontal rules (`---` / `===`) into atomic `ChunkRole.QA` chunks so questions and answers are never separated | FAQs, support playbooks, `VERIFIED_QA` distilled knowledge |
| `ParentChildChunker` | `parent-child` / `PARENT` + `CHILD` | General-purpose parent-child combinator: the outer `parentChunker` produces large `ChunkRole.PARENT` chunks and the inner `childChunker` splits each parent into `ChunkRole.CHILD` chunks (carrying `parentChunkId` and inheriting `sectionTitle`, `sectionPath`, `pageNumber`, `bboxes`, `mediaRefs`, `entityKeys`); child chunks are indexed in vector/lexical stores while parents live in `DocumentChunkStore` for `ParentExpandingRetriever` | Long contracts, regulations, hardware manuals, engineering standards |
| `ContextualPrefixChunker` | Decorator (preserves inner strategy) | Prepends a deterministic context header to `chunk.content` produced by any underlying `Chunker` (default `[Document: <title> \| Entity: <entityLabel> \| Section: <sectionPath>]`, customizable via `PrefixFormatter`) to strengthen dense/BM25 recall and prevent cross-model confusion, while preserving the **unprefixed clean original text** in `chunk.displayContent` for UI rendering | Multi-product, multi-model, or multi-version enterprise knowledge bases (strongly recommended as the outermost decorator) |
| `RoutingChunker` | Rule-based router | Evaluates ordered `Predicate<RoutingContext>` rules to dispatch to specialized `Chunker`s; includes built-in predicates such as `byLargeTable()`, `byMetadataEquals(key, val)`, `byMimeType(...)`, and `byMarkdownHeadings()`, falling back to `defaultChunker` when no rule matches | Mixed-format knowledge bases ingesting FAQs, large tables, Markdown, and plain documents through one `IngestionPipeline` |

#### Recommended Composition Pattern

Enterprise multi-format knowledge bases typically nest these chunkers in three layers — **Routing → Parent-Child / Structure → Contextual Prefix** (which is also the default assembly for `ai.rag.chunking.strategy=routing`):

```java
Chunker markdownParentChild = new ParentChildChunker(
        new MarkdownStructureChunker(2400, 120),
        new RecursiveTextChunker(800, 120)
);
Chunker fallback = new TableAwareChunker(800, new RecursiveTextChunker(800, 120));

Chunker enterpriseChunker = new ContextualPrefixChunker(
        new RoutingChunker(fallback)
                .addRule(RoutingChunker.byLargeTable(), new TabularSchemaChunker())
                .addRule(RoutingChunker.byMetadataEquals(RagMetadataKeys.KNOWLEDGE_LAYER, "VERIFIED_QA"),
                        DelimiterQaChunker.byQaHeadings())
                .addRule(RoutingChunker.byMetadataEquals("docType", "faq"),
                        DelimiterQaChunker.byQaHeadings())
                .addRule(RoutingChunker.byMarkdownHeadings(), markdownParentChild)
                .addRule(RoutingChunker.byMimeType("text/markdown"), markdownParentChild)
);
```

Composition rules:
- **Intercept large tables first**: put `byLargeTable()` at the top of the routing table so thousand-row CSVs are never shredded into low-quality vector noise.
- **Keep FAQs atomic**: route `VERIFIED_QA` or `docType=faq` to `DelimiterQaChunker` without wrapping it in `ParentChildChunker`.
- **Use parent-child for long structured docs**: route Markdown and layout-parsed documents through `ParentChildChunker(MarkdownStructureChunker, RecursiveTextChunker)` for fine-grained recall plus full-section context.
- **Wrap the outside with `ContextualPrefixChunker`**: embed document title, entity model, and section path into every indexed chunk while keeping `displayContent` clean for frontend citations.

## 4. Why the default strategy is sufficient, but far from complete

The default `RecursiveTextChunker` has these strengths:

- simple
- stable
- no extra model dependencies
- high reuse from the existing `RecursiveCharacterTextSplitter`

But its boundaries are equally clear:

- it splits by text fragment, not by business structure
- it does not understand heading hierarchy
- it does not know whether paragraphs belong to the same section
- it does not know how to preserve boundaries for tables, code blocks, FAQs, or configuration blocks
- it does not auto-produce a reusable chunk primary key

So if your corpus is:

- API documentation
- regulations
- contracts
- academic papers
- multi-page PDFs

the default splitting is usually fine as a starting point, not as a final solution.

## 5. Why `chunkIndex` matters more than many people think

In AI4J's current implementation, `chunkIndex` is not just a display field.

Several downstream stages may rely on it:

- `HybridRetriever`'s dedup key may fall back to `documentId + chunkIndex`
- `RagHitSupport.stableKey(...)` also uses `chunkIndex`
- during citation / trace troubleshooting, it is often used to locate "which chunk of the document this is"

This implies:

:::warning
Once chunk order becomes unstable, downstream retrieval deduplication, citation positioning, and evaluation comparison all become brittle.
:::

So when customizing a chunker, a robust principle is:

- when document content does not change, keep `chunkIndex` stable
- when re-running ingest, avoid letting chunk boundaries drift frequently

## 6. Why the default implementation does not generate `chunkId`

From the current source, the default chunker does not generate a `chunkId`. This is deliberately deferring an important decision to the business layer:

- whether to use `documentId + chunkIndex`
- whether to use a hash
- whether to encode page, section, or dataset into it

This is not an oversight; it is a boundary choice.

Because once the framework forces a `chunkId` definition on your behalf, everything downstream:

- vector store primary keys
- overwrite-on-write
- incremental updates
- deduplication strategy

gets locked in prematurely.

So AI4J is effectively saying:
**"I give you the `RagChunk` structure, but the chunk primary key strategy is yours to decide."**

## 7. Why chunking directly governs citation quality

When `DefaultRagContextAssembler` generates a citation, it uses the final hit `RagHit.content` directly as the snippet.

This means citation quality depends first on:

- whether the chunk is complete enough
- whether it happens to preserve the context the answer needs
- whether it has not stitched two unrelated passages together

If the chunk is too fragmented:

- the snippet loses semantics
- the answer may be missing its causal prelude

If the chunk is too large:

- the snippet becomes too long
- irrelevant context dilutes recall quality
- the model reads more noise

So citation quality is not decided by the citation subsystem alone — a large part of it is decided upstream by chunking.

## 8. The most common pitfalls in the current default chunking

### 8.1 Splitting text only, without populating metadata

`DenseRetriever` later tries to recover the following from metadata:

- `documentId`
- `sourceName`
- `sourcePath`
- `sourceUri`
- `pageNumber`
- `sectionTitle`
- `chunkIndex`

If this information is not populated during ingest, downstream retrieval hits and citations become noticeably "blind."

### 8.2 Tuning chunk size by token cost alone

Many people stare only at context cost when tuning `chunkSize`, ignoring:

- query hit granularity
- section completeness
- table/list fidelity
- rerank input quality

This makes the chunk look token-cheap while actual recall quality drops.

### 8.3 Letting chunk boundaries drift on every corpus rebuild

Once boundaries drift, comparing historical evaluations against production issues becomes hard — especially once you already have traces, citations, and offline evaluations.

## 9. When you should implement `Chunker` yourself

For these scenarios, customizing directly is recommended:

- you need to split by heading hierarchy
- you need to preserve page numbers
- you need to push section information into metadata
- you need a stable `chunkId`
- you are handling structured documents rather than plain text

A dependable custom chunker should at least consider:

- whether chunk boundaries are stable
- whether `documentId` is traceable
- whether `pageNumber` / `sectionTitle` can be backfilled
- whether the metadata is rich enough to support downstream citation / rerank / trace

## 10. The most robust design suggestions given AI4J's current implementation

If you are building production-grade RAG on this framework today, the most robust advice for the chunking layer is:

1. First run the pipeline end to end with the default `RecursiveTextChunker`
2. Pin down your primary key and metadata conventions
3. Then switch to a custom `Chunker` based on document type

Do not shove all the complexity into the retriever or reranker upfront.
Because the root cause of many "inaccurate retrieval" issues is actually settled here, at chunking time.

## 11. The conclusion worth remembering from this page

The essence of AI4J's current default chunking is:

- use `RecursiveCharacterTextSplitter` for recursive text splitting
- produce the most basic `RagChunk`
- populate only `documentId`, `content`, `chunkIndex` by default

It solves "cut text into ingestable blocks"; it does not solve for you:

- structural semantic preservation
- a stable primary key
- page-number and section metadata
- production-grade citation friendliness

So chunking in AI4J is not a minor detail — it is the upstream switch for the entire RAG quality chain.

## 12. Further reading

- [Ingestion Pipeline](/docs/capabilities/rag/ingestion-pipeline)
- [Citations and Trace](/docs/capabilities/rag/citations-and-trace)
- [Vector Store and Backends](/docs/capabilities/rag/vector-store-and-backends)
