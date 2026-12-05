---
title: "Web SSE Protocol Adapters and Boot 2/3/4 Actuator"
description: "Covers ai4j-web's AiWebStreams, AguiSseCodec, and OpenAiSseCodec, ai4j-spring-boot-starter's AiWebAutoConfiguration, /actuator/ai4j, single-JAR Spring Boot 2/3/4 dual-stack compatibility, and Enterprise RAG auto-configuration (ai.rag.*) with opt-in REST and AG-UI endpoints."
tags: [spring-boot, sse, actuator]
---

# Web SSE Protocol Adapters and Boot 2/3/4 Actuator

To let developers expose [`AiStream`](/docs/capabilities/models/ai-stream-and-middleware) or a lower-level `ModelStreamListener` as standard HTTP SSE endpoints — without hand-rolling `SseEmitter` thread lifecycle management, multiline `data:` escaping, keepalive heartbeats, or frontend protocol framing — `2.x` introduces the standalone `ai4j-web` module together with zero-boilerplate Web SSE auto-configuration and `/actuator/ai4j` diagnostics in `ai4j-spring-boot-starter`, all while maintaining **single-JAR Spring Boot 2 / 3 / 4 compatibility**.

---

## 1. Adding the Module

If you only need core Web SSE protocol adaptation, add `ai4j-web` directly (`spring-webmvc` is declared `provided` + `optional`, following the host application's Spring Boot version):

```xml
<dependency>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j-web</artifactId>
</dependency>
```

In Spring Boot applications, simply add `ai4j-spring-boot-starter`; `AiWebAutoConfiguration` activates automatically whenever `AiWebStreams` and Spring Web MVC are present on the classpath.

---

## 2. Core Components in `ai4j-web`

### 2.1 `AiSseEvent` and `AiSseSink`

`AiSseEvent` encapsulates a standard SSE frame (`id`, `event`, `data`, `comment`, `retryMs`):

- `toWireFormat()` splits and escapes multiline `data:` and `comment:` payloads strictly per the SSE specification, preventing newlines in model output from corrupting wire frames;
- `AiSseSink` abstracts the event sink so the same streaming pipeline can target Spring `SseEmitter` or custom gateway/test sinks.

### 2.2 Dual-Protocol Streaming Codecs: `AguiSseCodec` and `OpenAiSseCodec`

| Codec | Target Protocol | Covered Events & Wire Format |
| --- | --- | --- |
| `AguiSseCodec` | **AG-UI protocol** (ideal for interactive UIs, Agent tool cards, and reasoning/evidence panels) | `RUN_STARTED`, `STEP_STARTED` / `STEP_FINISHED`, `TEXT_MESSAGE_*`, `REASONING_MESSAGE_*`, `TOOL_CALL_*`, `STATE_SNAPSHOT`, `STATE_DELTA`, `CUSTOM`, `RUN_FINISHED` / `RUN_ERROR` |
| `OpenAiSseCodec` | **OpenAI Chat SSE-compatible protocol** (ideal for reusing existing OpenAI frontend ecosystems) | `chat.completion.chunk` JSON frames plus the `[DONE]` sentinel |

### 2.3 `AiWebStreams` and `AiWebStreamOptions`

`AiWebStreams` provides non-blocking bridges to Spring `SseEmitter`:

- `sseEmitter(...)`: streams an [`AiStream`](/docs/capabilities/models/ai-stream-and-middleware) into an `SseEmitter` using the selected codec
- `toSseListener(...)` / `sseEmitterFromListener(...)`: bridges a raw `ModelStreamListener` directly to standard SSE
- **Keepalive and leak protection**: configurable via `AiWebStreamOptions` (`timeoutMs`, `heartbeatIntervalMs`, `heartbeatComment`, `includeErrorEvent`); schedules periodic heartbeats and cancels the upstream stream plus timers with **at-most-once** semantics when `SseEmitter` fires `onCompletion`, `onTimeout`, or `onError`, preventing disconnected clients from leaving LLM or tool runs active in the background.

```java
@GetMapping(value = "/chat/agui", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public SseEmitter streamAgui(@RequestParam String prompt) {
    AiStream<String> stream = aiClient.prompt().user(prompt).stream();
    AiWebStreamOptions options = AiWebStreamOptions.builder()
            .timeoutMs(120_000L)
            .heartbeatIntervalMs(15_000L)
            .build();
    return AiWebStreams.sseEmitter(stream, new AguiSseCodec(), options);
}
```

---

## 3. `AiWebAutoConfiguration` Configuration Reference

`ai4j-spring-boot-starter` binds `AiWebProperties` (prefix `ai.web`) to wire default SSE codecs and transport options. See [Configuration Reference](/docs/integrations/spring-boot/configuration-reference) and [Auto-Configuration](/docs/integrations/spring-boot/auto-configuration):

| Property | Default | Description |
| --- | --- | --- |
| `ai.web.enabled` | `true` | Enables Web SSE auto-configuration |
| `ai.web.stream.*` | — | Default stream timeout (`timeout-ms`), heartbeat interval (`heartbeat-interval-ms`), heartbeat comment, and error-event toggle |
| `ai.web.agui.include-event-name` | — | Controls whether `AguiSseCodec` emits an `event:` line on SSE frames |
| `ai.web.openai.*` | — | Controls `OpenAiSseCodec` output options |

---

## 4. `/actuator/ai4j` Runtime Diagnostics Endpoint

When `spring-boot-actuator` is on the classpath, `Ai4jActuatorAutoConfiguration` registers `Ai4jActuatorEndpoint` (`@Endpoint(id = "ai4j")`), exposing a **redacted, secret-free** runtime snapshot at `/actuator/ai4j` via `@ReadOperation`:

- `status`: overall SDK and auto-configuration readiness
- `services`: registered provider services (without API keys or credentials)
- `extensions`: summary of extensions discovered and enabled via the [Cordis microkernel](/docs/extending/plugins/cordis-microkernel)
- `capabilities`: active capability flags and runtime feature projection

---

## 5. Single-JAR Spring Boot 2 / 3 / 4 Dual-Stack Compatibility

`ai4j-spring-boot-starter` supports **Spring Boot 2.x (`javax.servlet`)**, **Spring Boot 3.x (`jakarta.servlet`)**, and **Spring Boot 4.x** from a single artifact:

1. **Synchronized dual registration metadata**: every auto-configuration class is declared identically in both `META-INF/spring.factories` (`EnableAutoConfiguration`) and `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
2. **Zero hard JSR-250 / Servlet package coupling**: internal lifecycle hooks use Spring's `InitializingBean` (`afterPropertiesSet()`), avoiding `@PostConstruct` (`javax.annotation` vs `jakarta.annotation`) and direct `javax.servlet` / `jakarta.servlet` imports.
3. **Optional Actuator isolation**: `spring-boot-actuator` is scoped `provided` with transitive exclusions so non-Actuator applications incur zero extra dependencies.
4. **Bytecode constant-pool gate**: `BootDualStackCompatibilityTest` scans every compiled `.class` constant pool during builds to verify zero references to `javax/annotation/`, `javax/servlet/`, or `com/alibaba/fastjson2/`, and asserts line-by-line parity between both auto-configuration registries.

---

## 6. Enterprise RAG Auto-Configuration and Opt-In Web / AG-UI Endpoints (`ai.rag.*`)

Building on the same dual-stack compatibility and `AiWebStreams` / `AguiSseCodec` foundation, the Starter provides `RagAutoConfiguration` and the strictly opt-in `RagWebAutoConfiguration`, driven by `RagProperties` (prefix `ai.rag`, with Spring Boot IDE configuration metadata generated automatically via `spring-boot-configuration-processor`). Both back off safely whenever optional modules (`ai4j-rag`, `ai4j-agent`, `ai4j-mcp`, `ai4j-web`) or a `VectorStore` bean are absent.

### 6.1 `RagAutoConfiguration` Core Properties (`ai.rag.*`)

| Property Group / Key | Default | Description |
| --- | --- | --- |
| `ai.rag.enabled` | `true` | Enables Enterprise RAG auto-configuration |
| `ai.rag.default-dataset` / `embedding-provider` / `embedding-model` / `chat-provider` / `chat-model` | `default` / `openai` | Default dataset and Embedding / Chat model routing |
| `ai.rag.chunking.strategy` | `routing` | One of `routing`, `markdown-parent-child`, `markdown`, `table-aware`, `semantic`, `sentence`, `recursive`, or `qa`; paired with `chunk-size` (`800`), `chunk-overlap` (`120`), `parent-chunk-size` (`2400`), and `contextual-prefix` (`true`) |
| `ai.rag.retrieval.*` | `hybrid-enabled=true` | Hybrid recall, fusion strategy (`rrf` / `rsf` / `dbsf`), parent expansion (`parent-expansion-enabled`), entity routing (`entity-routing-enabled`, `entity-filter-mode=boost\|strict`), `top-k` (`8`), `final-top-k` (`5`), `max-context-tokens` (`4096`), `min-score`, `min-rerank-score`, and `confidence-threshold` |
| `ai.rag.rerank.*` | `enabled=false` | Supports `jina`, `doubao`, `ollama`, or `standard` (custom `api-host` / `api-key` / `rerank-url`), plus a `multimodal` switch |
| `ai.rag.storage.lexical-store-mode` | `memory` | Lexical/BM25 backend mode: `memory` (`InMemoryLexicalIndexStore`), `elasticsearch` (`ElasticsearchLexicalIndexStore`), `postgres` (`PostgresLexicalIndexStore`), or `none` (dense-only); also configures `parent-store-mode=memory\|vector-store`, `media-root-dir`, and `media-url-prefix` (`/api/rag/assets/`) |
| `ai.rag.multimodal.*` | `multimodal-embedding=false` | Enables native multimodal embeddings or wires `vision-provider` / `vision-model` / `vision-max-concurrency` (`4`) for `VisionDescriptionDocumentProcessor` and `inspect_image` |
| `ai.rag.guardrails.*` | `pii-redaction-enabled=false` | `pii-redaction-enabled` (wires `TextRedactor.standardPii()`), `auto-abstain-on-low-confidence` (`true`), and `auto-disambiguate-entities` (`true`) |
| `ai.rag.docling.*` / `ai.rag.self-hosted-mineru.*` | `enabled=false` | Registers self-hosted Docling Serve or MinerU layout-parsing `DocumentLoader`s |
| `ai.rag.mcp.*` | `enabled=true` | Auto-configures `RagMcpServerAdapter` and `RagMcpServer` when `ai4j-mcp` and `RagService` are present (`server-name=ai4j-rag-mcp`, `server-version=1.0.0`, `default-tabular-limit=50`) |

All auto-configured beans (`Chunker`, `LexicalIndexStore`, `DocumentChunkStore`, `MediaAssetStore`, `IngestionPipeline`, `RagService`, `RagPipeline`, `RagToolset`, `RagMcpServerAdapter`, `RagMcpServer`, `RagAguiAdapter`, `KnowledgeDistiller`, `OnlineCaseHarvester`, `AuditSampler`, and persistence stores) are guarded by `@ConditionalOnMissingBean` (or custom-bean detection) so host applications can override any layer cleanly.

For dynamic per-request server-side ACLs without generic erasure issues on `Supplier<FilterExpression>`, register a **`RagFilterExpressionResolver`** functional bean (`FilterExpression resolve()`). `RagAutoConfiguration` automatically wires it into `RagToolset`, `RagMcpServerAdapter` (when no dedicated `TenantFilterResolver` is provided), and `RagRestController` (when no `RagWebRequestAuthorizer` is provided).

### 6.2 Strictly Opt-In REST and AG-UI Endpoints (`ai.rag.web.enabled=true`)

By default, **zero HTTP endpoints are exposed**. Only when `ai.rag.web.enabled=true` is set explicitly (default prefix `ai.rag.web.base-path=/api/rag`) and Spring Web MVC, `ai4j-rag`, and `ai4j-web` are present does `RagWebAutoConfiguration` register `RagRestController`:

| HTTP Method & Path (default prefix `/api/rag`) | Capability |
| --- | --- |
| `POST /search` | Runs retrieval and returns full `RagResult` (hits, citations, normalized `bboxes`, `mediaRefs`, `confidenceStatus`, `trace`) |
| `POST /ask` | Synchronous RAG Q&A (with low-confidence auto-abstention, entity disambiguation, and `usedCitationIds`) |
| `POST /ask/agui` | **AG-UI SSE streaming Q&A** (`text/event-stream`) emitting stage progress, pre-first-token citation hydration, incremental text deltas, and `usedCitationIds` patches — with **upstream cancel propagation** (`RagStreamListener.onCancelHandle` → `AiSseSink.onCancel`) so client disconnects abort the upstream LLM stream cleanly |
| `POST /ingest` | JSON payload ingestion / reindexing from inline text, allowlisted `sourcePath`, or `sourceUri` |
| `POST /ingest/preview` | Runs parse → process → chunk preview without calling embeddings or writing to storage |
| `POST /ingest/upload` | `multipart/form-data` file upload directly into `IngestionPipeline` |
| `POST /ingest/stream` | Streams `IngestionProgressEvent` updates over AG-UI SSE to drive ingestion progress bars |
| `DELETE /documents/{dataset}/{documentId}` | Cascades document deletion across `VectorStore`, `LexicalIndexStore`, `DocumentChunkStore`, and `MediaAssetStore` |
| `GET /assets/{assetId}` | Serves binary image/diagram assets by safe `assetId` with `Cache-Control: max-age=3600, private` and `RagWebRequestAuthorizer.canAccessAsset(assetId, asset)` authorization check (never exposes disk paths) |
| `POST /feedback` | Records live user feedback (`FeedbackRecord`) and triggers `OnlineCaseHarvester` to harvest `AnnotationCase` entries |
| `GET /annotations` | Lists `AnnotationCase` records (optionally filtered by `status`) |
| `PUT /annotations/{caseId}` | Updates human annotation status, gold answer, `goldChunkIds`/`positiveChunkIds`, `hardNegativeChunkIds`, `failureAttribution`, annotator, and reviewer notes |
| `POST /distill/candidates` | Harvests `KnowledgeCandidate` drafts from feedback records and runs `OFFICIAL_DOC` conflict checks |
| `GET /distill/candidates` | Lists `KnowledgeCandidate` records (optionally filtered by `status`) |
| `POST /distill/candidates/{candidateId}/approve` | Approves (with optional conflict override after human review) and ingests a `KnowledgeCandidate` through `KnowledgeDistiller.approveAndIngest(...)` |
| `POST /distill/candidates/{candidateId}/reject` | Marks a `KnowledgeCandidate` as `REJECTED` |

### 6.3 Web Endpoint Security and Authorization Extension Points

- **`RagWebRequestAuthorizer`**: pluggable server-side request authorization and tenant/role `FilterExpression` hook for `RagRestController`. Register a Spring bean implementing it to enforce trusted ACL filters on `/search`, `/ask`, and `/ask/agui` (falling back to `RagFilterExpressionResolver` if only the latter is registered), and override `canAccessAsset(assetId, asset)` to block unauthorized asset downloads with `403 Forbidden`.
- **`ai.rag.web.allowed-source-roots`**: allowlist of local root directories permitted for HTTP `sourcePath` ingestion on `/ingest`, `/ingest/preview`, and `/ingest/stream`. Empty by default so arbitrary local filesystem reads and path traversal over HTTP are rejected; in production, prefer `/ingest/upload` or restrict this list tightly.

## Further Reading

- Learn the `AiStream` lifecycle and middleware stack: [AiStream and Model Middleware](/docs/capabilities/models/ai-stream-and-middleware)
- Review the full Enterprise RAG ingestion, retrieval, citation, and evaluation architecture: [Search and RAG Overview](/docs/capabilities/rag/overview)
- Review Starter auto-configuration and bean override conventions: [Auto-Configuration](/docs/integrations/spring-boot/auto-configuration) and [Bean Extension](/docs/integrations/spring-boot/bean-extension)
