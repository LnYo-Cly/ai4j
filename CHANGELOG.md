# Changelog

All notable changes to ai4j are documented in this file. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres
to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Release notes are also published on the [GitHub Releases](https://github.com/LnYo-Cly/ai4j/releases) page.

## [Unreleased]

### Added
- Tool discovery for consuming applications (#348):
  - `ToolUtil.scanUrls()` now merges `ClasspathHelper.forPackage("io.github.lnyocly.ai4j")` (roots of
    elements containing the SDK package) with `ClasspathHelper.forPackage("")` (every classpath root).
    An application depending on `ai4j.jar` previously scanned only `ai4j.jar!/`, so its own
    `@FunctionCall` classes were never registered while the SDK's built-in tools worked — surfacing as
    `工具未找到: xxx`.
  - `ToolUtil.registerFunctionClasses(Class...)`: explicit registration path that bypasses classpath
    scanning, for layouts where even `forPackage("")` resolves no root (nested jars such as Spring
    Boot fat jars, relocated SDK packages, exotic classloaders).
  - `ExternalScanPackageTest` (4 tests) pins the scan-root requirement, discovery outside the SDK
    package in a shared classpath root, explicit registration, and fail-fast on unannotated classes.
- MiniMax provider enhancements (cherry-picked from #215 while retaining China default `https://api.minimaxi.com/`):
  - `MinimaxChatService` forwards `ChatCompletion.reasoningEffort` to `reasoning_effort` without
    mutating the caller's `extraBody` map (explicit `extraBody("reasoning_effort", ...)` wins).
  - `MinimaxConfig` and `MinimaxConfigProperties` add `anthropicApiHost` and `anthropicMessagesUrl`
    plus backward-compatible constructors, wired through `AiConfigAutoConfiguration`.

### Fixed
- `capabilities/tools/annotation-based-tools` (zh + en) now states the real discovery boundary: it is a
  classpath-element restriction, not a package-name restriction. `function-calling` links to it.

## [2.8.1] — 2026-09-25

### Added
- RAG capability expansion (issue #335):
  - `RagQuery.minScore`: retrieval-side score threshold applied in
    `DenseRetriever` before fusion/rerank; unscored hits pass through.
  - `ModelRagQueryPlanner` multi-variant retrieval fans out concurrently via
    `CompletableFuture`; merge stays deterministic in variant order.
  - `InMemoryVectorStore`: zero-dependency in-process `VectorStore` (exact
    cosine, dataset isolation, metadata equality filter, contentHash `exists`)
    for demos and tests.
  - `Bm25Retriever.fromChunks(chunks)`: reuse ingestion chunks directly as the
    BM25 corpus.
  - `SentenceTextChunker`: sentence-boundary chunking with overlap and hard-cut
    fallback for oversized sentences.
  - Embedding coverage: ZHIPU/DOUBAO/DASHSCOPE/JINA/BAICHUAN/MINIMAX are wired
    through each platform's OpenAI-compatible endpoint config.
  - `AiService.getStandardRerankService(host, key, url)`: generic Jina-protocol
    rerank hatch usable with any compatible endpoint.
  - `AiService.getRedisVectorStore()` factory symmetry;
    `defaultEmbeddingModel` on `DenseRetriever`/`IngestionPipeline`.
- Vector store and chunking expansion (issue #337):
  - `ElasticsearchVectorStore`: ES REST — `_bulk` upsert, top-level `knn`
    search with dataset/metadata term filters, `_delete_by_query`,
    `terminate_after` exists, lazy `dense_vector` index creation. Live-verified
    against Elasticsearch 9.1.9.
  - `ChromaVectorStore`: Chroma v2 REST — `get_or_create` collection,
    upsert/query/get/delete, `where` dataset scoping, cosine
    distance-to-similarity. Live-verified against Chroma 0.6.3.
  - `SemanticTextChunker`: percentile breakpoints over adjacent-sentence
    cosine distances via one batch embedding call; live-verified with a real
    embedding model.
  - `InMemoryVectorStore.persistToFile`/`loadFromFile`: JSON round-trip
    written via temp file plus move (`ATOMIC_MOVE` where supported).
- Spring Boot starter:
  - `ai.vector.elasticsearch.*` / `ai.vector.chroma.*` property binding.
  - `ai.vector.primary` + a `@Primary` `vectorStore` bean: unqualified
    `VectorStore` injection always resolves — a single enabled store
    auto-selects, multiple enabled stores require the property (backend or
    bean name) and fail fast with the candidate list; custom `VectorStore`
    beans join the candidate set.
- Harness: task-level presets (`PresetHarnessContract`) and learned-rule
  promotion (`HarnessRule`, `promoteLesson`/`revokeLesson`/`listLearnedRules`)
  closing the LEARN loop.
- Env-gated live smoke tests under the `live-provider-tests` profile:
  `VectorStoreLiveTest` (Chroma/Elasticsearch), `SemanticChunkerLiveTest`
  (Ollama embeddings), `RerankLiveTest` (Jina-protocol rerank endpoints).

### Changed
- `ai4j-cli-*-jar-with-dependencies.jar` is no longer deployed to Maven
  Central (release profile sets `ai4j.cli.assembly.skip=true`); it ships as a
  GitHub Release asset instead. `install.sh` / `install.ps1` now download it
  from GitHub Releases first and fall back to Maven Central, so pinned older
  versions keep installing. SDK consumers using the thin `ai4j-cli` artifact
  or other modules are unaffected.
- **Behavior change**: `pineconeService`/`pineconeVectorStore` beans are now
  opt-in like every other vector backend — set
  `ai.vector.pinecone.enabled=true` after upgrading if you rely on them.
- Upgrade note: Lombok has been `provided`+`optional` since 2.8.0 and is not
  transitive — consumers upgrading from ≤2.7 that use Lombok must declare it
  in their own build.

### Fixed
- `StandardRerankService` usage parsing falls back to `meta.tokens` /
  `meta.billed_units` for Jina-protocol providers that report usage outside
  the top-level `usage` field (found via a real SiliconFlow call).
- `InMemoryVectorStore.persistToFile` no longer leaves a partially written
  target file on ordinary write failure (temp file + move).
- Multi-`VectorStore` injection ambiguity via the new primary bean (above).
- Harness evidence records bind to the current execution by default so
  slice-produced evidence backs that slice's submission
  (`requiresCompletionEvidence`).

## [2.8.0] — 2026-09-23

### Added
- MinerU cloud document parsing in core `ai4j` (`document.mineru` package):
  `MinerUService` covers the authenticated v4 precise API (URL tasks, batch
  tasks, presigned local-file upload, result-zip download/extraction of
  `full.md` + `content_list.json` + images) and the token-free v1 lite API
  (IP rate-limited, Markdown only). `MinerUDocumentParser` adapts both to the
  `DocumentParser` SPI via explicit construction (no ServiceLoader
  registration); `MinerUDocumentLoader` feeds parsed Markdown into the RAG
  ingestion pipeline for local files and remote URLs.
- `Configuration.mineruConfig` plus Spring Boot `ai.mineru.*` properties and a
  `minerUService` bean; `apiKey` empty falls back to the lite API
  automatically. Local documents limited to 200 MB (v4) / 10 MB (lite).
- Polling tolerates transient network errors and 429s with a bounded retry
  budget and an overall `pollTimeoutMs` deadline, raising `AiTimeoutException`
  with the task/batch id.

## [2.7.0] — 2026-09-22

### Added
- TypeSafe System One (Jev) provider — `PlatformType.TYPESAFE`,
  `TypeSafeConfig`, `ISystemOneService`, and typed entities for
  `choice`/`score`/`noul` questions with probabilities, confidence, and usage;
  `listModels()` maps to `GET /v1/models`.
- `SystemOneRouter` (`ai4j-agent`) — a `StateRouter` that maps a Choice answer
  to `StateGraphWorkflow` conditional edges with `minConfidence` gating and a
  fallback route.
- `SystemOneGuardrail` (`ai4j-agent`) — Noul-based policy checks usable as a
  `StateCondition` or a workflow node via `asNode(violationResult)`.
- `ScriptedSystemOneService` (`ai4j-testing`) — queue-driven fixture that
  records requests and replays responses for deterministic offline tests.
- Spring Boot: `TypeSafeConfigProperties` (`ai.typesafe.*`) and
  `system-one-url` on `ai.platforms[]`; works with `api-key-env:
  TYPESAFE_API_KEY`.
- `SystemOneRequest.builder()` with typed `choice`/`score`/`noul` question
  methods, and `SystemOneResponse` helpers `choice(name)` / `score(name)` /
  `noul(name)` / `confidence(name)` for direct answer access.
- Docs: bilingual `capabilities/system-one` page, platform/service matrix and
  feature-map entries, and an Archify sequence view of the evaluation flow.

## [2.6.0] — 2026-09-21

### Added
- `StructuredOutputs` facade — one-line typed results from a POJO (#307).
- `ai4j-testing` module: `ScriptedModelClient` + deterministic `ToolExecutor`
  fixtures (#306); `ReplayModelClient` + `ModelFixture` record/replay golden
  fixtures for key-free agent regression (#315).
- Extension `INTERCEPTOR` capability — plugins can contribute tool-call, prompt,
  and model-request interceptors (#308).
- Extension runtime isolation — per-plugin classloaders, transactional apply
  rollback, and `plugin__<extensionId>__<tool>` namespaced tool ids (#310).
- Session event contract — every memory mutation emits a typed event, and
  `SessionEventProjector` folds events back to memory state (#309).
- `SessionLogReader` — offline session-log read surface
  (list / read / events / search / project / fork) (#313).
- `Agent.runAsync` — `CompletableFuture` async entry with an injectable
  `Executor` (#312).
- `apiKeyEnv` credential references — declare an env var name instead of a
  literal key; resolved at assembly time and takes precedence over plaintext
  (#314).
- `maxParallelToolCalls` / `toolCallTimeoutMillis` — bounded parallel tool
  dispatch with per-call timeout resultification (#316).
- Spring Boot declarative Agent Blueprint bean assembly via `ai.agent.*` (#305).

### Changed
- Extension tools are exposed to the model under `plugin__<extensionId>__<tool>`
  namespaced ids; `exposeTool` still accepts a bare name when it resolves to a
  unique suffix match (#310).
- README restructured (badges, capability summary, plugin motivation, extension
  isolation, event sourcing, `api-key-env`, replay testing); docs-site embeds
  ~28 interactive Archify architecture/sequence/dataflow views (#297–#317).

## [2.5.0] — 2026-09-19

### Added
- Agent runtime family (ReAct / CodeAct / Deep Research), subagents and agent
  teams, `ai4j-harness` long-running-task runtime, coding-agent workspace tools
  and outer loop, `ai4j-cli` CLI/TUI/ACP, A2A protocol support, plugin SPI with
  three-stage gates, and the bilingual docs-site — the 2.5 line carries the
  whole agent stack on top of the unified model SDK.

## [2.4.2] — 2026-07-23

### Added
- RAG `RagTool` now supports server-side filtering, allowing the vector store to
  narrow candidates before fusion/rerank (#201).
- RAG generation response now carries a usage trace field so callers can inspect
  token costs alongside retrieval metrics (#200).

### Changed
- Polished README capability summary and aligned version references across docs (#199).
- Added a release checklist doc to standardize the publish flow (#198).

### Fixed
- Bumped main to `2.4.3-SNAPSHOT` after the 2.4.2 tag to keep the snapshot line
  ahead of the release (#197).

## [2.4.1] — 2026-07-21

### Fixed
- Corrected Central Portal publishing configuration (`central-publishing-maven-plugin`
  0.11.0 settings) so artifacts upload successfully (#196).
- Ensured consistent 2.4.1 artifacts across modules and bumped main to the next
  snapshot after release (#195).

## [2.4.0] — 2026-07-21

This is the largest release since 2.0: the RAG pipeline gained a query planner,
incremental ingestion, online evaluation, and cost tracking; the agent runtime
added per-node latency and observability tracing; and two new media services
landed.

### Added
- **RAG query planner** — query rewriting and sub-query strategy with pluggable
  prompts, plus a RAG-only mode (#176, #177). History-aware query planning
  extends the planner with multi-turn context (#190).
- **RAG incremental ingest** — append/update documents without re-indexing the
  whole corpus (#187).
- **RAG cost calculation** — token and currency cost estimation per retrieval
  and generation (#186).
- **RAG online evaluation** — run evaluators against live traffic to track
  Precision@K / Recall@K / F1@K / MRR / NDCG over time (#184).
- **Hybrid retriever best-effort mode** — graceful degradation when one retriever
  backend is unavailable (#179).
- **Dynamic workflow executor** for AgentFlow connectors (#185).
- **Suno music service** — task-based music generation (#175).
- **ChatFire OpenAI-compatible video** generation support (#174).
- **Agent per-node latency** — trace now records execution time per graph node (#173).
- Comprehensive agent roadmap and observability documentation (#117, #132–#141).

### Fixed
- Agent observability trace no longer drops payloads on streaming and structured
  error paths (#183, #191, #192).
- Bearer-token cache key collision fixed when multiple providers share a token
  prefix (#101, contributed by @itxaiohanglover).

### Changed
- Split the bilingual README into focused per-topic markdown docs under
  `docs/readme/{zh,en}/` (#193).
- Aligned README release version and published 2.4.0 artifacts (#194).

## [2.2.0] — 2026-04-06

### Added
- AgentFlow connectors and a trace bridge that links AgentFlow runs with the
  agent runtime trace system.

## [2.1.0] — 2026-04-06

### Changed
- Incremental follow-up to 2.0.0 with connector stabilization.

## [2.0.0] — 2026-04-05

### Changed
- Major refactor of the platform layer into a unified multi-module SDK (#95).
  Introduces `ai4j-extension-api`, `ai4j-agent`, `ai4j-coding`, `ai4j-cli`,
  `ai4j-spring-boot-starter`, `ai4j-flowgram-spring-boot-starter`, and `ai4j-bom`.

### Added
- Coding Agent CLI / TUI documentation covering interactive sessions, provider
  profiles, workspace model override, and session/process management (2026-03-26).

### Fixed
- Coding Agent ACP streaming: empty/whitespace-only chunks are now passed through
  as raw deltas instead of being filtered by the runtime (2026-03-28).

## [1.4.3] — 2025-08-24

### Fixed
- SSE-URL requests with authentication parameters no longer lose the API key
  during request construction (2025-08-19).

## [1.4.2] — 2025-08-19

Maintenance release.

## [1.4.1] — 2025-08-08

### Fixed
- Misc stability fixes following the 1.4.0 MCP release.

## [1.4.0] — 2025-08-08

### Added
- **MCP protocol support** — STDIO, SSE, and Streamable HTTP transports. Includes
  MCP Server and MCP Client, an MCP gateway, dynamic MCP data sources, and
  automatic reconnection (2025-08-08).

### Changed
- OpenAI `max_tokens` field is deprecated; use `max_completion_tokens` instead
  (required for GPT-5 and newer models) (2025-08-08).

## [1.3.2] — 2025-06-23

### Fixed
- Ollama streaming errors.
- Ollama function-call errors.
- Moonshot request errors.
- Ollama embedding errors.
- Missing content on reasoning/thinking responses.
- Logging conflicts.
- Added custom exception methods.

## [1.3.1] — 2025-03-17

Maintenance release.

## [1.3.0] — 2025-02-28

### Added
- Ollama platform embedding support (2025-02-28).

## [1.2.3] — 2025-02-28

Maintenance release.

## [1.2.2] — 2025-02-21

Maintenance release.

## [1.2.1] — 2025-02-19

### Added
- DeepSeek platform reasoning model support (2025-02-17).

## [1.2.0] — 2025-02-17

### Added
- Decorator-pattern Chat service enhancement with SearXNG web search — works
  without built-in search or `function_call` support (2024-12-12, backported).

## [1.1.0] — 2025-02-12

### Added
- `Authorization` header for the Ollama platform (2025-02-12).

## [1.0.0] — 2025-02-11

### Added
- Custom Jackson serialization to fix OpenAI multimodal APIs that could no
  longer be driven by raw JSON strings (2025-02-11).

## [0.8.1] — 2024-12-19

### Added
- SearXNG web search enhancement via decorator pattern (2024-12-12).

## Earlier versions

- **0.6.3** (2024-09-26): Pinecone vector store fixes.
- **0.6.2** (2024-09-20): Ollama platform support and bug fixes.
- **0.5.3** (2024-09-19): Unified error handling chain (mapped to OpenAI error
  types); URL-join and interceptor double-response fixes.
- **0.5.2** (2024-09-12): OpenAI parameter fix.
- **0.5.1** (2024-09-12): Spring Boot 2.6 OkHttp 3.14 compatibility;
  `parallel_tool_calls` null-safety fix.
- **0.5.0** (2024-09-09): Lingyi (01.AI) platform support.
- **0.4.0** (2024-09-02): Tencent Hunyuan platform support.
- **0.3.0** (2024-08-29): DeepSeek platform support; `stream_options` for usage
  stats; `ErrorInterceptor`.
- **0.2.0** (2024-08-17): Enhanced `SseListener`.
