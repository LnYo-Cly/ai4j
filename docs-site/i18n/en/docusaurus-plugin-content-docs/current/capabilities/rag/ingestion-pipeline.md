---
title: "Ingestion Pipeline"
description: "How AI4J's IngestionPipeline serves as the RAG ingestion orchestration layer: how source loading, text cleaning, chunking, metadata enrichment, batch embedding, and vector upsert chain into a unified pipeline, plus documentId/contentHash stability and pluggable extension points."
tags: [concept]
---

# Ingestion Pipeline

This page covers "how documents enter the knowledge base". In AI4J, `IngestionPipeline` is not a throwaway demo helper but a well-defined RAG ingestion orchestration layer.

If you want to truly understand AI4J's RAG foundation, this page must be read thoroughly. It determines:

- how document identity is established
- how chunks are cut
- how metadata is carried through the pipeline
- how embedding and vector writes are chained together

## 1. Core source entry points

- Main entry: `rag/ingestion/IngestionPipeline.java`
- Request object: `rag/ingestion/IngestionRequest.java`
- source object: `rag/ingestion/IngestionSource.java`
- Document object: `RagDocument`
- Chunk object: `RagChunk`

The default wiring is visible directly from the `IngestionPipeline` constructor:

- `TextDocumentLoader`
- `TikaDocumentLoader`
- `RecursiveTextChunker(1000, 200)`
- `WhitespaceNormalizingDocumentProcessor`
- `DefaultMetadataEnricher`

This is not "a few utility classes stitched together" — it is a pre-abstracted standard pipeline.

## 2. What an ingest request contains at minimum

From `IngestionRequest` you can read off the core fields:

- `dataset`
- `embeddingModel`
- `document`
- `source`
- `chunker`
- `documentProcessors`
- `metadataEnrichers`
- `batchSize`
- `upsert`
- `skipExistingContentHash`

This set of fields says a lot:

- `dataset` defines the write boundary
- `embeddingModel` defines the vector semantics
- `source` defines the raw corpus entry point
- `chunker / processors / enrichers` define the knowledge-engineering strategy

In other words, AI4J does not reduce ingest to "give me a file and I'll throw it into the store" — it keeps explicit control points over the key strategies.

## 3. A real execution flow

Looking down from the `ingest(...)` method, the full flow is roughly:

1. Validate `dataset` and `embeddingModel`
2. Load the raw source with `DocumentLoader`
3. Run text cleaning through `LoadedDocumentProcessor`
4. Construct or fill in `RagDocument`
5. Cut out `RagChunk` with the `Chunker`
6. Write a stable `contentHash` for each chunk
7. If `skipExistingContentHash` is enabled, use the metadata-lookup-capable `VectorStore.exists(...)` to skip chunks that already exist
8. Batch the remaining chunks for embedding
9. Assemble `VectorRecord`
10. Write to `VectorStore`

This order matters, because it shows:

- metadata is not patched in at vector write time
- chunk identity is not computed on the fly at search time
- the ingest stage already sets the ceiling for downstream citation and tracing

## 4. Why `documentId` and `chunkId` are the core of this chain

`IngestionPipeline` builds a stable `documentId` from source / path / uri information, and further normalizes:

- `chunkId`
- `chunkIndex`
- `documentId`

This means AI4J puts strong emphasis on:

- document identity being stable
- chunk identity being traceable

If this step is done poorly, anything you want to do afterward:

- citation tracing
- UI evidence display
- rerank result explanation
- document version comparison

becomes very hard.

## 5. The defaults are more than "just runnable"

The default constructor already ships:

- two loaders
- a recursive chunker
- a text-cleaning processor
- a metadata enricher
- batch embedding

This shows AI4J does not treat ingest as a peripheral capability where "users write their own for loop" — it bakes a common set of knowledge-engineering defaults directly into the foundation.

## 6. Incremental ingestion: `contentHash` and `skipExistingContentHash`

AI4J now writes, for each normalized chunk:

- `contentHash`: the SHA-256 of the chunk content, used to decide whether identical content has already been ingested

The default behavior is unchanged: even if identical content exists, embedding and upsert continue.
If you want to avoid redundant embedding when re-ingesting the same batch of material, you can enable it explicitly:

```java
IngestionResult result = ingestionPipeline.ingest(IngestionRequest.builder()
        .dataset("kb_docs")
        .embeddingModel("text-embedding-3-small")
        .source(IngestionSource.text("员工手册内容"))
        .skipExistingContentHash(Boolean.TRUE)
        .build());

int skipped = result.getSkippedCount();
```

This is not a new indexing framework, nor does it handle version release, old-document deletion, or permission governance for you. It does exactly one thing:

1. Compute the chunk `contentHash` first
2. When the backend supports metadata-only lookup, use `VectorStore.exists(...)` to check whether this hash already exists
3. If it exists, skip embedding / upsert and count it in `skippedCount`
4. When the backend does not support it or lookup errors out, fail open and continue writing as a normal ingest

:::note
Among the built-in backends, Qdrant / Milvus / PgVector / Redis provide metadata lookup; the existing Pinecone wrapper still defaults to not skipping.
:::

## 7. Scanned documents and OCR: bringing non-text documents into the pipeline

`TextDocumentLoader` / `TikaDocumentLoader` handle documents with selectable text (txt, markdown, PDF with a text layer). But scanned documents, pure images, and PDFs without a text layer come back with empty `content` — if these go straight into the chunker, the entire document is dropped.

AI4J implements "filling text for blank documents" as an **ingestion-stage `LoadedDocumentProcessor`**, executed **before** chunking (step 3 of the flow in section 3). Three classes are involved:

- `rag/ingestion/OcrTextExtractor.java` — the extension point (SPI) for the OCR engine
- `rag/ingestion/OcrTextExtractingDocumentProcessor.java` — calls the OCR engine to fill in text
- `rag/ingestion/OcrNoiseCleaningDocumentProcessor.java` — cleans common OCR noise

:::note
AI4J itself does not ship any OCR engine. `OcrTextExtractor` is an interface; you plug Tesseract, PaddleOCR, or a cloud OCR service in behind it.
:::

### 7.1 `OcrTextExtractingDocumentProcessor`: OCR fallback for blank documents

Its trigger condition is deliberately restrained — **OCR runs only when content is empty**:

```java
public LoadedDocument process(IngestionSource source, LoadedDocument document) {
    if (document == null || !isBlank(document.getContent())) {
        return document;            // already has text, skip
    }
    if (!extractor.supports(source, document)) {
        return document;            // engine does not support this source, skip
    }
    String extracted = extractor.extractText(source, document);
    if (isBlank(extracted)) {
        return document;            // nothing extracted, skip
    }
    // write back content and set ocrApplied = true
}
```

In other words: documents with selectable text never pay an extra OCR cost; only genuinely blank scanned documents go down the OCR branch.

### 7.2 `OcrTextExtractor`: you implement the OCR engine adapter

```java
import io.github.lnyocly.ai4j.rag.ingestion.OcrTextExtractor;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;

// Example: wrap a real OCR service (Tesseract / PaddleOCR / cloud API)
public class MyOcrExtractor implements OcrTextExtractor {
    @Override
    public boolean supports(IngestionSource source, LoadedDocument document) {
        // Only run OCR on images and scanned PDFs
        String name = source == null ? null : source.getName();
        return name != null && (name.endsWith(".png") || name.endsWith(".pdf"));
    }

    @Override
    public String extractText(IngestionSource source, LoadedDocument document) throws Exception {
        // Call your OCR engine and return the recognized plain text
        return callOcrEngine(source, document);
    }
}
```

`supports(...)` decides which sources go through OCR; `extractText(...)` returns the recognized text. When extraction comes back blank, the processor returns the document unchanged instead of writing in an empty string.

### 7.3 `OcrNoiseCleaningDocumentProcessor`: cleaning OCR text noise

OCR output often carries formatting noise; chunking it directly degrades recall quality. This processor handles three common problems:

| Noise | Example | After cleaning |
| --- | --- | --- |
| Cross-line hyphenation | `docu-\nment` | `document` |
| Letter-by-letter spacing | `H e l l o` | `Hello` |
| Extra whitespace / consecutive blank lines | multiple spaces, consecutive blank lines | collapsed, at most one blank line kept |

After cleaning it sets an `ocrNoiseCleaned = true` flag for downstream tracing.

### 7.4 How to wire OCR into ingest

The OCR processors are **not wired by default**; you have to pass them in explicitly via `IngestionRequest.documentProcessors` or the pipeline constructor. The typical combination is OCR extraction first, then noise cleaning:

```java
import io.github.lnyocly.ai4j.rag.ingestion.OcrTextExtractingDocumentProcessor;
import io.github.lnyocly.ai4j.rag.ingestion.OcrNoiseCleaningDocumentProcessor;

import java.util.Arrays;

IngestionResult result = ingestionPipeline.ingest(IngestionRequest.builder()
        .dataset("kb_scan")
        .embeddingModel("text-embedding-3-small")
        .source(IngestionSource.builder().name("scanned-contract.pdf").build())
        .documentProcessors(Arrays.asList(
                new OcrTextExtractingDocumentProcessor(new MyOcrExtractor()),
                new OcrNoiseCleaningDocumentProcessor()
        ))
        .build());
```

Order matters: **extract first, clean second**. Cleaning only takes effect on documents that already have text, and the scanned document's text is supplied by the extraction step.

### 7.5 Cloud parsing: `MinerUDocumentLoader` (Dual Paths: v4 with API Key / Token-Free v1 Lite)

The OCR processors are the "fill in text locally" route; the other route is handing the whole document to a cloud parsing service. `rag/ingestion/MinerUDocumentLoader.java` implements `DocumentLoader` and feeds MinerU's cloud parsing output — Markdown with LaTeX formulas, structured tables, v4 layout blocks (`LoadedLayoutBlock` page/bbox anchors), and extracted binary `MediaAsset`s — straight into the ingestion pipeline. For scanned files, text-layer-less PDFs, and complex layouts it usually beats "OCR backfilled plain text".

Behavior notes:

- **Two cloud URL paths**:
  - **With API key (v4 precise)**: default root `https://mineru.net/api/v4` (`MinerUConfig.DEFAULT_BASE_URL`), supporting ≤200 MiB / ≤200 pages; local files use presigned upload (`POST /file-urls/batch`), URLs use `POST /extract/task`, and the result ZIP is unpacked into `full.md`, `content_list.json` (page/bbox anchors), and `images/`.
  - **Without API key (v1 Agent lite)**: default root `https://mineru.net/api/v1/agent` (`MinerUConfig.DEFAULT_LITE_BASE_URL`), token-free (sends no `Authorization` header, IP rate-limited, ≤10 MiB / ≤20 pages), returning Markdown via `POST /parse/file` or `POST /parse/url`.
  - `MinerUService.normalizeBaseUrl(...)` automatically strips trailing slashes and accidental endpoint suffixes (such as `/extract/task`, `/file-urls/batch`, `/parse/url`, `/parse/file`).
- **Format allowlist**: `supports(...)` matches only MinerU-supported extensions (`pdf / doc / docx / ppt / pptx / xls / xlsx / html / htm / png / jpg / jpeg / jp2 / webp / gif / bmp`) and matching `http(s)` URLs so local `.txt`, `.md`, or `.zip` files are never uploaded unnecessarily.
- Output metadata carries `parser=mineru`, `mode=precise|lite`, `taskId`, `imageCount` (v4), and `mimeType` (local files).
- **Core SDK & Spring Boot wiring**:
  - **Core SDK**: add `MinerUDocumentLoader` explicitly to `IngestionPipeline`'s `documentLoaders` chain (after `TextDocumentLoader` and before `TikaDocumentLoader`).
  - **Spring Boot Starter (`ai4j-spring-boot-starter`)**: alongside the injectable `MinerUService` bean, `RagAutoConfiguration` wires `MinerUDocumentLoader` automatically (after `SelfHostedMinerUDocumentLoader` and before `TikaDocumentLoader`) controlled by `ai.rag.mineru.mode`:
    - `auto` (default): enables cloud v4 precise parsing automatically whenever `ai.mineru.api-key` is configured; stays local on Tika when no API key is set so documents are never silently uploaded to the cloud.
    - `lite`: explicitly enables the token-free v1 Agent path (`ai.mineru.lite-base-url`).
    - `cloud` / `precise` / `disabled`: explicitly choose dual-path cloud routing, v4-only, or disable cloud MinerU altogether.

```yaml
# Spring Boot example: dual-path cloud MinerU
ai:
  mineru:
    api-key: ${MINERU_API_KEY:}                     # enables v4 precise automatically in mode=auto
    base-url: https://mineru.net/api/v4             # v4 root (with API key)
    lite-base-url: https://mineru.net/api/v1/agent  # v1 root (token-free)
  rag:
    mineru:
      mode: auto # auto | lite | cloud | precise | disabled
```

```java
MinerUService minerUService = new MinerUService(configuration.getMineruConfig());

IngestionPipeline pipeline = new IngestionPipeline(
        embeddingService,
        vectorStore,
        Arrays.<DocumentLoader>asList(new TextDocumentLoader(), new MinerUDocumentLoader(minerUService), new TikaDocumentLoader()),
        new RecursiveTextChunker(1000, 200),
        null);   // processors / enrichers stay on defaults

pipeline.ingest(IngestionRequest.builder()
        .dataset("kb_scan")
        .embeddingModel("text-embedding-3-small")
        .source(IngestionSource.file(new File("scanned-contract.pdf")))
        .build());
```

See the [Spring Boot configuration reference](/docs/integrations/spring-boot/configuration-reference) for the full `ai.mineru.*` property list. The `document.mineru` package also exposes `MinerUService` (task submit, presigned upload, polling, zip unpacking) and `MinerUDocumentParser` (a `DocumentParser` SPI adapter) for direct use outside ingestion.

### 7.6 Self-Hosted Layout Parsing: `SelfHostedMinerUDocumentLoader` and `DoclingDocumentLoader`

For enterprise deployments where documents must stay on-premise, AI4J ships two self-hosted layout-parsing `DocumentLoader`s. Beyond clean Markdown, both populate `LoadedDocument` with structured layout blocks (`LoadedLayoutBlock`, carrying 1-based normalized `[0, 1]` `RagBoundingBox` coordinates) and extracted binary image assets (`MediaAsset`):

- **`SelfHostedMinerUDocumentLoader`**: connects to a self-hosted MinerU HTTP server (default `POST /file_parse` multipart upload, with configurable `parsePath`, `apiKey`, `backend`, `langList`, `parseMethod`, and `extraHeaders`); supports both JSON responses (flat `md_content` / `content_list` / `images`, MinerU 2.x `results.<doc>`, and `data` wrappers) and ZIP archives, automatically normalizing MinerU `0..1000` boxes into `[0, 1]`.
- **`DoclingDocumentLoader`**: connects to a self-hosted Docling Serve instance (`POST /v1/convert/file` for local uploads and `POST /v1/convert/source` for URLs, configured via `document/docling/DoclingConfig`); parses `document.md_content`, `document.json_content` (normalizing PDF points from bottom-left or top-left origin into canonical top-left `[0, 1]` coordinates), and base64 image assets.

### 7.7 Multimodal Dual-Track Ingestion: `VisionDescriptionDocumentProcessor` and `MediaAssetStore`

Extracting text alone drops diagrams, flowcharts, and charts from PDFs and slide decks, while stuffing every raw image into every LLM prompt explodes token budgets. AI4J uses a **multimodal dual-track architecture**:

1. **Asset Persistence Track (`MediaAssetStore`)**: persists original image bytes and metadata behind safe preview URLs (default prefix `/api/rag/assets/`, never leaking local filesystem paths). Built-in implementations include `InMemoryMediaAssetStore` and `LocalFileMediaAssetStore`.
2. **Visual-Description Retrieval Track (`VisionDescriptionDocumentProcessor`)**: runs as a `LoadedDocumentProcessor` before chunking:
   - Persists extracted `MediaAsset` items into `MediaAssetStore`;
   - Calls a VLM with a bounded concurrency pool (default `maxConcurrency = 4`) and bounded exponential-backoff retry (default `maxRetryAttempts = 3`, `retryBackoffMs = 250ms`) to generate structured visual descriptions;
   - Appends the visual description and an `[IMG:<assetId>]` anchor next to the Markdown image link (preserving the original link intact) and attaches `RagMediaRef` metadata to matching chunks;
   - **Per-image failure isolation**: if VLM captioning fails for one image, the warning is recorded in `ingestionWarnings` without failing ingestion of the entire document.
3. **Optional Multimodal Embedding Track (`EmbeddingInputAdapter`)**: when using a native multimodal embedding model, configure `EmbeddingInputAdapter.multimodal()` to encode text-and-image chunks directly into multimodal embeddings; defaults to `EmbeddingInputAdapter.textOnly()`.

### 7.8 Enterprise `IngestionPipeline.Builder`, Lifecycle Operations, and Resilience

Alongside the legacy constructors, `IngestionPipeline.builder()` wires synchronized multi-store writes, parent-chunk storage, media storage, outbound redaction, and progress reporting in one place:

```java
IngestionPipeline pipeline = IngestionPipeline.builder()
        .embeddingService(embeddingService)
        .vectorStore(vectorStore)
        .lexicalIndexStore(lexicalIndexStore)     // synchronized writes to distributed BM25 / full-text index
        .documentChunkStore(documentChunkStore)   // stores PARENT chunks & ordered pages/sections (InMemory or VectorStoreDocumentChunkStore)
        .mediaAssetStore(mediaAssetStore)         // persists original image assets behind safe preview URLs
        .textRedactor(TextRedactor.standardPii()) // redacts PII before outbound Embedding calls
        .embeddingInputAdapter(EmbeddingInputAdapter.textOnly())
        .defaultEmbeddingModel("text-embedding-3-small")
        .documentLoaders(loaders)
        .defaultChunker(enterpriseChunker)
        .defaultDocumentProcessors(processors)
        .build();
```

Full lifecycle and operational safeguards:

- **`reindex(IngestionRequest)`**: forces `replaceExisting = true` and disables `skipExistingContentHash`, cleaning out prior chunks by `documentId` before writing new ones so updated documents never leave stale "ghost chunks" behind.
- **`deleteDocument(dataset, documentId)`**: cascades deletion across `VectorStore`, `LexicalIndexStore`, `DocumentChunkStore`, and `MediaAssetStore`.
- **`previewChunks(IngestionRequest)`**: runs load → process → chunk → layout mapping → metadata enrichment **without calling embeddings or writing to storage**, powering admin previews and `POST /ingest/preview`.
- **`IngestionProgressListener` + `IngestionProgressEvent`**: streams multi-stage progress (`stage`, `documentId`, `current`/`total`, `progressRatio`, `message`), ready to bridge into AG-UI via `RagAguiAdapter.toIngestionProgressListener(...)`.
- **Bounded retry with backoff**: batch embedding applies bounded exponential-backoff retry (default `maxRetryAttempts = 3`, `retryBackoffMs = 250ms`) to transient errors while failing fast on deterministic auth/client errors (`AiAuthException` / 4xx).
- **`DocumentChunkStore`**: ships `InMemoryDocumentChunkStore` and `VectorStoreDocumentChunkStore`, powering both `ParentExpandingRetriever` parent expansion and the Agent `knowledge_read_more` tool for page/section deep reads.

## 8. Canonical metadata: `RagMetadataKeys` and tenant / business / version isolation

Every chunk in the vector store carries a set of metadata; these keys are not arbitrary names but **canonical constants** defined by `RagMetadataKeys`. They are written into each chunk's metadata at ingestion time by `DefaultMetadataEnricher`, and downstream capabilities — retrieval, citation, deletion — depend on them.

Source entry points:

- `rag/RagMetadataKeys.java` — canonical key constants
- `rag/ingestion/DefaultMetadataEnricher.java` — writes these keys into chunk metadata

### 8.1 Full canonical key list

| Constant | Literal value | Meaning |
| --- | --- | --- |
| `RagMetadataKeys.CONTENT` | `content` | chunk text, for display |
| `RagMetadataKeys.DOCUMENT_ID` | `documentId` | stable document identity |
| `RagMetadataKeys.CHUNK_ID` | `chunkId` | stable chunk identity |
| `RagMetadataKeys.SOURCE_NAME` | `sourceName` | source file name |
| `RagMetadataKeys.SOURCE_PATH` | `sourcePath` | source path |
| `RagMetadataKeys.SOURCE_URI` | `sourceUri` | source URI |
| `RagMetadataKeys.SECTION_TITLE` | `sectionTitle` | section title |
| `RagMetadataKeys.CHUNK_INDEX` | `chunkIndex` | chunk index |
| `RagMetadataKeys.PAGE_NUMBER` | `pageNumber` | page number |
| `RagMetadataKeys.TENANT` | `tenant` | tenant identifier |
| `RagMetadataKeys.BIZ` | `biz` | business line identifier |
| `RagMetadataKeys.VERSION` | `version` | document version |
| `RagMetadataKeys.CONTENT_HASH` | `contentHash` | SHA-256 of chunk content (written by the pipeline, used for incremental skip) |

:::note
`contentHash` is not written by `DefaultMetadataEnricher`; `IngestionPipeline` computes it separately after chunk normalization and stuffs it into metadata, specifically to serve the `skipExistingContentHash` incremental ingestion in section 6. The other keys are written by the enricher.
:::

### 8.2 `tenant / biz / version`: the trio for retrieval isolation

These three keys solve the isolation problem of "one vector store serving multiple tenants, multiple business lines, and multiple versions". They originate from `RagDocument` and are set along with the document at ingestion:

```java
IngestionResult result = ingestionPipeline.ingest(IngestionRequest.builder()
        .dataset("kb_docs")
        .embeddingModel("text-embedding-3-small")
        .document(RagDocument.builder()
                .sourceName("员工手册")
                .sourcePath("/docs/handbook.md")
                .tenant("acme")        // which tenant
                .biz("hr")             // which business line
                .version("2026.03")    // which version
                .build())
        .source(IngestionSource.text("第一章 假期政策。第二章 报销政策。"))
        .build());
```

After ingestion, every chunk's metadata carries `tenant=acme`, `biz=hr`, and `version=2026.03`. At retrieval time you can use these three keys as metadata filters:

- **Tenant isolation**: company A's queries only hit `tenant=A` chunks; company B's data is never recalled
- **Business isolation**: the HR knowledge base and the finance knowledge base (`biz=hr` vs `biz=finance`) share one store without cross-contamination
- **Version isolation**: when new and old document versions coexist (`version=2026.03` vs `version=2025.12`), filter by version or switch over gradually

You can also skip constructing `RagDocument` explicitly and instead drop these keys directly into the source/document metadata map; `IngestionPipeline.resolveDocument(...)` reads them out and attaches them to the document identity.

### 8.3 Why you must use the canonical keys

If you casually use custom names like `"tenantId"`, `"businessLine"`, `"ver"`, two problems arise:

- `DefaultMetadataEnricher` will not write them, and downstream retrieval / deletion / citation capabilities cannot find them either
- Different ingestion code paths each invent their own names, leaving multiple coexisting key schemes in the same store, so isolation is effectively void

So any field intended for isolation, scope filtering, or version management must go through the canonical constants in `RagMetadataKeys`; only genuinely business-specific tags (e.g. `department`, `customTag`) use arbitrary keys.

## 9. Where you can extend

This is the most engineering-valuable part of this page.

You can replace or extend:

- `DocumentLoader`
- `LoadedDocumentProcessor` (OCR extraction and noise cleaning both hook in here, see section 7)
- `Chunker`
- `MetadataEnricher`
- `batchSize`
- `upsert` strategy

This means AI4J's ingest is not a closed black box but a **pluggable knowledge-engineering pipeline**.

## 10. What it is not responsible for

This chain is only responsible for getting knowledge into the store properly. It is not responsible for:

- retrieval ranking
- final answer assembly
- user permission filtering
- citation UI rendering

These capabilities belong to:

- retriever / reranker
- rag service
- the upstream application

Pushing all of these into `IngestionPipeline` would blur the boundaries.

## 11. Common pitfalls

### 11.1 Sloppy `dataset` design

Later retrieval isolation, deletion, and replay all become hard to govern.

### 11.2 Caring only about embedding, not metadata

Vectors can be recalled, but the evidence chain is unclear; tenant / business / version isolation (section 8) also cannot be built.

### 11.3 Treating chunking as a minor detail

In practice, many RAG quality problems are rooted here.

### 11.4 Ingesting scanned documents without OCR

Scanned PDFs load with empty content; without the `OcrTextExtractingDocumentProcessor` fallback, the entire document is silently dropped.

## 12. Design summary

> AI4J's `IngestionPipeline` is an explicit RAG ingestion orchestration layer: source loading, text processing, chunking, metadata, embedding, and vector upsert are all chained into a unified pipeline here. Its value is not "saving you glue code" but stabilizing document identity, knowledge-engineering strategy, and tenant / business / version isolation.

## 13. Further reading

- [Search and RAG / Chunking Strategies](/docs/capabilities/rag/chunking-strategies)
- [Search and RAG / Vector Store and Backends](/docs/capabilities/rag/vector-store-and-backends)
- [Search and RAG / Hybrid Retrieval](/docs/capabilities/rag/hybrid-retrieval)
