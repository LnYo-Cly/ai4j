---
title: "AI4J Studio Knowledge Base (V1–V3)"
description: "Complete guide to AI4J Studio Knowledge Base V1–V3 across the local Daemon REST/SSE APIs, zero-embedding 4-tier retrieval, managed Knowledge Wiki compilation, Obsidian Vault recognition & guarded bidirectional mirror, KV-cache-safe Append-Only Delta protocol, 7-tool read-only MCP Server, 1-click model discovery, Desktop zero-friction workbench, and OpenTUI /kb commands."
tags: [concept, desktop, tui, rag, mcp, acp, wiki]
---

# AI4J Studio Knowledge Base (V1–V3)

AI4J Studio Knowledge Base productizes Core SDK's [pure Java 8 local persistent RAG stores, RagPipelineProfile, BM25F, and Knowledge Wiki core](/docs/capabilities/rag/local-persistent-stores-and-profiles) inside the single-JVM multi-workspace daemon (`Ai4jHttpDaemonServer`), serving **AI4J Desktop GUI**, **OpenTUI (`ai4j-tui`)**, and **external Coding Agents (Claude Code / Codex / Cursor)** simultaneously:

- **V1 Foundation**: unified management of Personal, Workspace, and Remote enterprise datasets, `.gitignore`-guarded incremental Linked Folder sync, side-effect-free chunk preview & atomic shadow reindexing, Pipeline X-Ray retrieval inspector, `#dataset` session mounting, and `[S1]` jump-to-source highlighting.
- **V2 Intelligence & Interop**: two-tier **AI Auto-Tune** (zero-reindex `FAST_RETRIEVAL` + isolated shadow-index `DEEP_PIPELINE`), **governed session distillation** (`NONE` / `DUPLICATE` / `CONFLICT` detection with `OFFICIAL_DOC` protection and zero per-message footer clutter), and a **local read-only MCP Server** (including exact `kb_grep`, `ai4j-cli kb-mcp` stdio bridge, and automatic external ACP injection with seamless fallback).
- **V3 Zero-Embedding Knowledge Wiki & Zero-Friction UX**: a **4-tier zero-embedding retrieval strategy** (`DIRECT_CONTEXT` for `<= 30,000` chars + pure Java 8 BM25F + managed Knowledge Wiki compilation + 1-click Semantic Hybrid upgrade), **Obsidian Vault auto-detection & `.ai4j-wiki-managed` sentinel-guarded bidirectional mirror**, **KV-cache-safe Append-Only `<system-reminder>` Delta protocol**, **strictly 7 read-only MCP tools** (adding `kb_get_index` and `kb_get_wiki_page`), **1-click Chat Provider reuse & silent local Ollama embedding discovery**, plus **Desktop drag-and-drop / Wiki workbench / 1-click Health Check** and **OpenTUI `/kb wiki` · `/kb models` · `/kb automount`**.

---

## 1. Architecture, On-Disk Topology & Zero-Embedding 4-Tier Retrieval

### 1.1 Local Storage Layout (`KnowledgeStorageContext` & `KnowledgeWikiStore`)

All local indexes, uploaded source copies, managed Knowledge Wiki artifacts, media assets, and session mount bindings persist under `~/.ai4j/knowledge/` (overridable via `-Dai4j.knowledge.home=...`), **keeping every Git repository's `git status` completely clean**:

```text
~/.ai4j/knowledge/
├── personal/                        # PERSONAL scope: cross-workspace personal knowledge bases
│   ├── registry.json
│   ├── sources/                     # Stored copies of uploaded files & inline notes
│   ├── vectors/                     # LocalFileVectorStore (vectors.bin)
│   ├── lexical/                     # LocalFileLexicalIndexStore (lexical.jsonl, BM25F)
│   ├── chunks/                      # LocalFileDocumentChunkStore (active.json + generations/)
│   ├── assets/                      # LocalFileMediaAssetStore (.bin + .meta.json)
│   └── .shadow-rebuild/             # Staging directory for atomic shadow reindex
├── workspaces/<repoHash>/           # WORKSPACE scope: isolated by SHA-256 prefix of workspace path
│   ├── registry.json
│   ├── session-mounts.json          # Per-session mountedDatasetIds and TOOL_AUTO / PRE_RETRIEVE mode
│   └── vectors/ lexical/ chunks/ assets/ ...
├── <datasetId>/                     # Managed Knowledge Wiki (isolated by sanitized datasetId)
│   └── wiki/
│       ├── INDEX.md                 # Compact Obsidian-compatible navigation index
│       ├── manifest.json            # schemaVersion, wikiRevision, source SHA-256 map, page metadata
│       └── pages/<slug>.md          # Wiki pages with YAML frontmatter, [[wikilinks]], callouts & [S1] provenance
└── credentials.json                 # Machine-local REMOTE Bearer tokens (never committed to Git)
```

### 1.2 Optional Repo-Tracked Manifest: `<workspace>/.ai4j/knowledge.json`

Teams can declare workspace-linked folders, remote enterprise `/api/rag` endpoints, and `RagPipelineProfile` specs in `<workspace>/.ai4j/knowledge.json`. `WorkspaceKnowledgeManifest` enforces a **hard privacy & security gate** on both load and write:

- Strictly rejects plaintext values in credential fields (`apiKey`, `token`, `bearerToken`, `secret`, `password`, `authorization`, etc.) as well as secret token patterns (`sk-...`, `ghp_...`, `AKIA...`, literal `Bearer ...`);
- Strictly rejects machine-local absolute paths (Windows drive letters, UNC paths, or POSIX absolute paths) — only workspace-relative paths are allowed;
- Remote authentication inside `.ai4j/knowledge.json` permits only `${ENV_VAR}` placeholders; actual Bearer tokens live exclusively in `~/.ai4j/knowledge/credentials.json` or host environment variables.

### 1.3 Zero-Embedding 4-Tier Retrieval Strategy & Plain-Language Mode Badges (V3)

AI4J Studio never requires an Embedding API key to start. Instead, it adapts cleanly across four tiers based on corpus size, Wiki availability, and embedding readiness:

| Tier / Strategy | Trigger & Runtime Behavior | Plain-Language Studio Badge (EN / ZH) |
| :--- | :--- | :--- |
| **1. Direct Context (`DIRECT_CONTEXT`)** | Total corpus size `<= 30,000` chars (`WikiGraphNavigator.DIRECT_CONTEXT_CHAR_THRESHOLD`); `kb_get_index` includes a compact direct-context digest with zero extra search overhead | **Local Fast Mode** / `本地极速模式` (Wiki tab displays the `<=30K` direct-context note) |
| **2. Local BM25F (`LEXICAL_ONLY`)** | Default zero-blocking baseline when no embedding model is configured: CJK + code-aware `LexicalTextAnalyzer`, 4-field BM25F boosts (title `3.0x`, section `2.5x`, aliases/tags `2.0x`, body `1.0x`), plus optional `LEXICAL_EXPANSION` query planning | **Local Fast Mode** / `本地极速模式` |
| **3. Knowledge Wiki Index (`WIKI_INDEX`)** | Managed Knowledge Wiki compiled or structurally indexed (`hasWiki = true` / `wikiPageCount > 0`): agents navigate `INDEX.md` and `[[wikilinks]]` via `kb_get_index` and `kb_get_wiki_page` for multi-hop reasoning without vector embeddings | **Knowledge Wiki Mode** / `知识 Wiki 模式` |
| **4. Semantic Hybrid Upgrade (`HYBRID` / `DENSE_ONLY`)** | Enabled via `settings.ragModels` or 1-click discovery (reusing a Chat Provider profile or local Ollama) followed by an atomic shadow rebuild, fusing dense vector semantics with BM25F | **Semantic Enhanced Mode** / `语义增强模式` |

---

## 2. Three Scopes, Four Sources & Obsidian Vault Auto-Detection

Sources: `KnowledgeDatasetModels.java`, `LinkedFolderScanner.java`, `DocumentParserLoaderAdapter.java`, `RemoteRagConnector.java`

| Scope (`DatasetScope`) | Supported Sources (`DatasetSourceType`) | Role & Behavior |
| :--- | :--- | :--- |
| **`PERSONAL`** | `UPLOAD`, `LINKED_FOLDER`, `INLINE_NOTE` | Cross-repository personal manuals, PDFs/Office docs, Obsidian vaults, and troubleshooting notes |
| **`WORKSPACE`** | `UPLOAD`, `LINKED_FOLDER`, `INLINE_NOTE` | Repository-scoped architecture docs and specs; supports `autoMountWorkspace` default workspace auto-mount and optional `.ai4j/knowledge.json` persistence (`persistToManifest = true`) |
| **`REMOTE`** | `REMOTE` | Thin HTTP proxy (`RemoteRagConnector`) to an enterprise `ai4j-spring-boot-starter` `/api/rag` server (`/search`, `/assets/{assetId}`, etc.); `readOnly = true` by default, with all ACL enforcement kept server-side (zero local user/role tables) |

### Linked Folder Incremental Sync, `.gitignore` Guard & Obsidian Vault Detection

`LinkedFolderScanner` provides fast dirty-file detection (`GET /api/knowledge/datasets/{id}/sync/status`) and streaming incremental sync (`POST /api/knowledge/datasets/{id}/sync`):

- **Three-layer ignore rules**: loads workspace-root and nested `.gitignore` files plus built-in ignores for `.git`, `node_modules`, `target`, `build`, `dist`, `.harness`, `.worktrees`, `.idea`, `.vscode`, `.gradle`, `__pycache__`, `out`, `.next`, `.nuxt`, `vendor`, `.ai4j`, **`.obsidian`**, **`.trash`**, **any mirror subdirectory containing the `.ai4j-wiki-managed` sentinel** (preventing mirror re-ingestion loops), binary extensions, and files exceeding **20 MiB**.
- **Obsidian Vault auto-detection (`obsidianVault`)**: whenever a linked folder root contains a `.obsidian/` subdirectory, `LinkedFolderScanner.isObsidianVault(...)` flags `obsidianVault = true`. During ingestion, `ObsidianMarkdownParser` extracts YAML frontmatter (`aliases`, `tags`), `[[wikilinks]]`, and zero-cost `starterQuestions` while building a structural `INDEX.md`, and feeds `aliases`/`tags` directly into BM25F's `2.0x` metadata boost.
- **Fast fingerprint diffing & optional post-sync Wiki recompile**: skips unchanged files by `mtime` + `size`, verifies potential edits via `sha256` (`added` / `modified` / `deleted` / `unchanged`), and optionally triggers incremental Wiki recompilation when `autoCompileWikiOnSync = true`.

---

## 3. Daemon REST & SSE API Reference (V1 + V2 + V3)

`Ai4jHttpDaemonServer` exposes all `/api/knowledge/**` routes (stripping `/api` internally to dispatch `KnowledgeHttpRoutes`, `KnowledgeV2HttpRoutes`, and `KnowledgeV3HttpRoutes`), inheriting Daemon Token (`X-AI4J-Token`) 401 authentication and supporting multi-workspace routing via `?workspace=...` or the `X-AI4J-Workspace-Utf8` header.

### 3.1 V1 Knowledge & Session Mount Endpoints

| Method & Path | Description |
| :--- | :--- |
| `GET /api/knowledge/presets` | Lists the 4 built-in `RagPipelineProfile` presets (`AUTO_ROUTING`, `TECH_DOC`, `TABULAR_DATA`, `MULTIMODAL_DOC`) |
| `POST /api/knowledge/paths/inspect` | **Loopback-only**: classifies OS local paths from Desktop Tauri v2 native drag-and-drop, returning `exists`, `isDir`, `isObsidianVault`, `sizeBytes`, `supported`, and `reason` |
| `GET /api/knowledge/datasets` | Lists dataset views (optional `?scope=PERSONAL\|WORKSPACE\|REMOTE`, including `dirtyCount`, `documentCount`, `totalChars`, `hasWiki`, `wikiRevision`, `wikiPageCount`, `obsidianVault`, `wikiMirrorDir`, `autoCompileWikiOnSync`, `autoMountWorkspace`, `recommendedStrategy`, `starterQuestions`, and `effectiveRetrievalMode`) |
| `POST /api/knowledge/datasets` | Creates an upload, linked-folder (auto-detecting Obsidian Vaults), inline-note, or remote proxy dataset |
| `GET \| PATCH \| PUT \| DELETE /api/knowledge/datasets/{id}` | Reads, updates name/profile/sync settings/`autoMountWorkspace`/`wikiMirrorDir`/`autoCompileWikiOnSync` (retrieval fields hot-apply; ingestion changes mark `reindexRequired = true`), or deletes a dataset (cleaning up session mounts and Wiki/Eval/credential artifacts) |
| `GET /api/knowledge/datasets/{id}/documents` | Lists document summaries in the dataset |
| `POST /api/knowledge/datasets/{id}/documents/upload` | Uploads plain-text (`content`), Base64 binary (`contentBase64`), or **loopback-only local file path (`localFilePath`, mutually exclusive with `content`/`contentBase64`, enforcing `<= 20 MiB` cap with HTTP `413` on overflow)** documents (Markdown, PDF, Word, Excel, PowerPoint, CSV, etc.) |
| `GET \| DELETE /api/knowledge/datasets/{id}/documents/{docId}` | Returns normalized source text and ordered chunks with `startOffset`/`endOffset`, or cascade-deletes the document |
| `POST /api/knowledge/datasets/{id}/notes`, `PUT /api/knowledge/datasets/{id}/notes/{docId}` | Creates or updates inline Markdown notes |
| `POST /api/knowledge/datasets/{id}/preview` | Side-effect-free live chunk preview with a candidate `preset` or `profile` |
| `GET /api/knowledge/datasets/{id}/sync/status`, `POST /api/knowledge/datasets/{id}/sync` | Checks dirty-file diff; runs incremental sync (supports `?stream=true` or `Accept: text/event-stream` for SSE `progress` / `done` / `error`) |
| `POST /api/knowledge/datasets/{id}/reindex` | Runs atomic shadow reindexing (JSON or SSE stream; client disconnect cancels safely without mutating live data) |
| `POST /api/knowledge/search` | Searches one or more datasets, returning `[S1]`-numbered `hits`, `citations`, `confidenceStatus`, `degradedToLexical`, and **`RagTrace` Pipeline X-Ray** diagnostics |
| `GET \| PUT \| POST /api/knowledge/sessions/{sessionId}/mount` | Reads or sets per-session `mountedDatasetIds` and `retrievalMode` (`TOOL_AUTO` or `PRE_RETRIEVE`) |
| `GET /api/knowledge/assets/{datasetId}/{assetId}` | Safely serves local or remote multimodal media assets |
| `POST /api/knowledge/manifest/validate` | Validates raw `.ai4j/knowledge.json` payloads against the secret & relative-path gate |

### 3.2 V2 AI Auto-Tune Endpoints

Sources: `KnowledgeAutoTuneService.java`, `KnowledgeAutoTunePlanner.java`, `KnowledgeEvalDatasetStore.java`

| Method & Path | Description |
| :--- | :--- |
| `GET \| PUT /api/knowledge/datasets/{id}/eval-dataset` | Reads or saves the dataset's golden evaluation set (`EvalCase` list) |
| `POST /api/knowledge/datasets/{id}/eval-dataset/generate` | Invokes `SyntheticQaGenerator` on ingested chunks to create cold-start eval cases (`maxCases`, `overwrite`) |
| `POST /api/knowledge/datasets/{id}/auto-tune/estimate` | Estimates cost before running: candidate variants, shadow reindex count, projected Embedding/LLM/Judge calls, and lexical-only warnings |
| `POST /api/knowledge/datasets/{id}/auto-tune` | Runs auto-tuning (SSE by default emitting `progress`, `done`, `cancelled`, `error`, with automatic disconnect cancellation; pass `?stream=false` for JSON) |
| `POST /api/knowledge/datasets/{id}/auto-tune/{runId}/cancel` | Cancels an active auto-tune run by `runId` |
| `GET /api/knowledge/datasets/{id}/auto-tune/last` | Fetches the last persisted `AutoTuneReport` for the dataset |
| `POST /api/knowledge/datasets/{id}/auto-tune/apply` | Applies the recommended or chosen `RagPipelineProfile` (`hotApplied = true` for retrieval-only changes; flags `reindexRequired = true` when ingestion settings changed) |

The two tuning tiers serve distinct operational budgets:

- **`FAST_RETRIEVAL` (default, zero reindex)**: evaluates the baseline plus 4–6 retrieval variants directly on the live index (hybrid weights `0.35`/`0.60`/`0.80`, `topK`/`searchTopK`, wide BM25F, plus optional Reranker or Query Planner when configured). When embeddings are unavailable, it restricts the search space to pure BM25F parameters automatically.
- **`DEEP_PIPELINE` (opt-in, isolated temp shadow indexes)**: compares the baseline and wide recall against chunking variants (`MARKDOWN_STRUCTURE 700/120`, `PARENT_CHILD 600/100`, `TABLE_AWARE 1000/100`, `AUTO_ROUTING 1000/150`). Each re-chunked variant builds inside a temporary shadow directory deleted in `finally`, **never mutating live indexes**. Optionally enables `useLlmJudge = true` via `ModelClientRagJudge`. `REMOTE` read-only datasets are rejected before opening the stream.

### 3.3 V2/V3 Session Distill Endpoints & `mergeToWiki`

Sources: `KnowledgeDistillService.java`, `KnowledgeDistillConflictAnalyzer.java`

| Method & Path | Description |
| :--- | :--- |
| `POST /api/knowledge/distill/preview` | Extracts 1–5 structured candidate knowledge cards from `sessionId` (or supplied `turns` + `lastNTurns`), running `KnowledgeDistiller` + `KnowledgeDistillConflictAnalyzer` to tag each card with `conflictStatus` (`NONE`, `DUPLICATE`, `CONFLICT`), matched snippets, and reasons. **Strictly read-only — never writes to the dataset.** |
| `POST /api/knowledge/distill/commit` | Persists ONLY explicitly selected (`selected != false`) candidates as Inline Notes into a writable local/workspace dataset, stamping provenance metadata (`knowledgeLayer`, `sourceSessionId`, `version`, `approvedBy`, `distilledAt`). **V3 adds `mergeToWiki: true`**, which runs `KnowledgeWikiCompiler.applyDistillPatch(...)` to merge cards into matching Wiki pages and refresh `INDEX.md`, returning `wikiMerged`, `wikiRevision`, `touchedWikiSlugs`, and `preservedHumanPages`. |

**`OFFICIAL_DOC` protection**: beyond lexical containment and Jaccard overlap, the conflict analyzer specifically checks for **numeric divergence** (e.g., mismatched timeouts, limits, or versions) against `OFFICIAL_DOC` passages. Any `CONFLICT` candidate defaults to unchecked (`selected = false`) and requires explicit human review before commit.

### 3.4 V3 Knowledge Wiki & Guarded Obsidian Mirror Endpoints

Sources: `KnowledgeV3HttpRoutes.java`, `KnowledgeWikiService.java`, `KnowledgeWikiStore.java`, `ObsidianWikiMirrorService.java`

| Method & Path | Description |
| :--- | :--- |
| `GET /api/knowledge/datasets/{id}/wiki/index` | Returns compact `INDEX.md`, page summaries, `wikiRevision`, `recommendedStrategy`, `totalChars`, and `directContextDigest` (when `totalChars <= 30,000`) |
| `GET /api/knowledge/datasets/{id}/wiki/pages` | Lists metadata for all Wiki pages in the dataset (`slug`, `title`, `aliases`, `tags`, `summary`, `humanEdited`, `conflictCount`) |
| `GET \| PUT /api/knowledge/datasets/{id}/wiki/pages/{slug}` | `GET` reads page Markdown, frontmatter, Layer 1 `[S1]` citations, and 1-hop `[[wikilink]]` neighbors (`?includeNeighbors=false` omits neighbors); `PUT` saves inline human edits, stamps `humanEdited: true`, increments `wikiRevision`, and refreshes `INDEX.md` |
| `POST /api/knowledge/datasets/{id}/wiki/estimate` | Zero-token pre-compile cost estimate (`{"incremental": true}`): returns docs to process/skip, projected LLM calls, input/output token estimates, and resolved compiler model |
| `POST /api/knowledge/datasets/{id}/wiki/compile` | Runs incremental or full LLM Wiki compilation (`incremental`, `language`). Streams SSE (`progress` / `done` / `cancelled` / `error`, auto-cancelling on client disconnect) by default; pass `?stream=false` or `Accept: application/json` for JSON |
| `POST /api/knowledge/datasets/{id}/wiki/{runId}/cancel` | Cooperatively cancels an active Wiki compile run by `runId` without corrupting existing pages |
| `POST /api/knowledge/datasets/{id}/wiki/mirror/sync` | Executes guarded bidirectional Obsidian mirror sync (optional `{"wikiMirrorDir": "..."}` override/update): pulls external SHA-256 human edits with `humanEdited = true` first, then pushes managed pages and `INDEX.md` |

**Hard Safety Boundaries for Obsidian Bidirectional Mirror (`ObsidianWikiMirrorService`)**:

- **Protected path segment rejection**: refuses any target path containing `.obsidian`, `.trash`, or `.git` segments;
- **Vault root protection**: refuses any Obsidian Vault root directory (any directory containing a `.obsidian/` subdirectory) and instructs selecting a dedicated subdirectory such as `<vault>/AI4J-Wiki`;
- **`.ai4j-wiki-managed` sentinel guard**: writes ONLY into an **empty directory** (creating `.ai4j-wiki-managed` on first sync) or an **already managed directory containing `.ai4j-wiki-managed`**, refusing any non-empty unmanaged directory;
- **External human edit SHA-256 pull**: before pushing or recompiling, compares every mirrored Markdown file's SHA-256 against the last compiled hash and imports modified or newly created files as `humanEdited = true` so human edits made in Obsidian are never silently overwritten.

### 3.5 V3 1-Click Semantic Upgrade & Model Discovery Endpoints

Sources: `KnowledgeModelDiscoveryService.java`, `RagModelsConfig.java`

| Method & Path | Description |
| :--- | :--- |
| `GET /api/knowledge/models/discover` | Scans configured Chat Provider profiles (`CliProviderConfigManager`) and host environment variables for embedding-capable presets, and silently probes local Ollama (`GET http://127.0.0.1:11434/api/tags`, hard timeout `<= 1200ms`) for installed embedding models (e.g., `nomic-embed-text`, `bge-m3`, `qwen3-embedding`). **Zero raw API keys exposed**: returns only `apiKeyConfigured`, `secretMasked`, and `reuseProviderProfile` / `apiKeyRef` |
| `POST /api/knowledge/models/apply` | Applies a discovered model in 1 click: accepts `reuseProviderProfile` (resolves credentials server-side at runtime without copying plaintext keys into `ragModels`), a local Ollama or explicit embedding model, `clearEmbedding: true` to return to zero-embedding mode, and/or an optional lightweight `wikiCompilerModel`; returns `reindexRequired` and `datasetsRequiringReindex` |

### 3.6 Diagnostics: `ai4j-cli doctor` & `GET /doctor` Knowledge Base Health Checks

Knowledge Base entry points stay consolidated around `ai4j-cli serve`, Desktop GUI, OpenTUI, and `ai4j-cli kb-mcp`, backed by zero-external-leakage local diagnostics in `ai4j-cli doctor` and `GET /doctor` (plus redacted bundle export via `POST /doctor/export`):

- **Local storage & writeability check**: verifies `~/.ai4j/knowledge/` (or `-Dai4j.knowledge.home` override) and `personal/` + `workspaces/<repoHash>/` directory health and write access;
- **Workspace manifest gate check**: validates `<workspace>/.ai4j/knowledge.json` JSON syntax, workspace-relative path constraints, and zero-plaintext-secret rules, flagging invalid or unsafe manifests as explicit warning/error diagnostics;
- **Model config & URL hygiene check**: inspects `ragModels` Embedding / Reranker / `wikiCompilerModel` settings and normalized endpoint URLs (preventing `/v1/v1` duplication bugs), silently probes local Ollama availability, and validates MinerU document parser routing (`kb_mineru`: reports `effectiveMode` (`cloud-v4` / `cloud-lite` / `self-hosted` / `custom`), sanitized endpoint, and `apiKeySource`).

### 3.7 MinerU Dual-Path Cloud & Self-Hosted Document Parsing (`docParser`)

Both Studio Knowledge Base ingestion and file reading share `DocumentParserService` / `DocumentParserMinerUClient` for PDF and Office documents (`pdf`, `doc`, `docx`, `ppt`, `pptx`, `xls`, `xlsx`), configurable under Settings → **Document Parser & MinerU (`docParser`)** with engine-isolated SHA-256 disk caching (so prior `builtin` fallback outputs never mask newly enabled MinerU parsing):

| Effective Mode | Configuration | Protocol & Capabilities |
| :--- | :--- | :--- |
| **`cloud-v4` (Cloud with API Key)** | `mineruEnabled = true`, `mineruMode = auto\|cloud`, blank `mineruEndpoint`, and `mineruApiKey` or `MINERU_API_KEY` / `MINERU_TOKEN` env var | Calls `mineruBaseUrl` (default `https://mineru.net/api/v4`) presigned upload + ZIP extraction, preserving full Markdown, page/bbox `LoadedLayoutBlock` anchors, and extracted `MediaAsset` images |
| **`cloud-lite` (Cloud Token-Free)** | `mineruEnabled = true`, `mineruMode = auto\|cloud`, blank `mineruEndpoint`, and no API key | Calls `mineruLiteBaseUrl` (default `https://mineru.net/api/v1/agent`) without an `Authorization` header (IP rate-limited, ≤10 MiB / ≤20 pages, Markdown) |
| **`self-hosted` (Self-Hosted MinerU)** | `mineruMode = self-hosted` (or `mineruEndpoint` ending with `/file_parse` under `auto`) | Uploads via `SelfHostedMinerUDocumentLoader` multipart `POST /file_parse`, preserving `LoadedLayoutBlock` anchors and `MediaAsset` images |
| **`custom` (Custom JSON Endpoint)** | `mineruMode = custom` (or custom non-`/file_parse` HTTP endpoint under `auto`) | Legacy JSON `{file_name, mime_type, content_base64}` endpoint compatibility |

If MinerU fails transiently, parsing falls back to the built-in extractor and writes only to the `builtin` cache key so subsequent calls cleanly retry MinerU.

---

## 4. Local Read-Only MCP Server, KV-Cache-Safe Protocol & External ACP

Sources: `KnowledgeMcpHandler.java`, `KnowledgeMcpWikiTools.java`, `KnowledgeMcpConfigSupport.java`, `KnowledgeMcpStdioBridge.java`, `KnowledgeWikiSessionSupport.java`, `KnowledgeSessionBinder.java`, `HarnessRuntimeOrchestrator.java`

### 4.1 Strictly 7 Read-Only Tools (Streamable HTTP JSON-RPC 2.0)

The daemon mounts `POST /api/knowledge/mcp` on its existing loopback port (`serverName = "ai4j-knowledge"`, `protocolVersion = "2025-03-26"`), requiring zero extra ports while inheriting `X-AI4J-Token` 401 auth.

Every exposed tool advertises `readOnlyHint = true`, `destructiveHint = false`, and `idempotentHint = true`. Strictly **7 read-only tools** are exposed — any unknown or mutating tool name is rejected with JSON-RPC **`-32601`**:

| Tool | Required Params | Optional Params | Behavior & Safety Guarantees |
| :--- | :--- | :--- | :--- |
| `kb_list_datasets` | None | `scope` (`PERSONAL`, `WORKSPACE`, `REMOTE`) | Lists readable dataset metadata, doc/chunk counts, **`totalChars`, `hasWiki`, `wikiRevision`, `obsidianVault`, `recommendedStrategy`**, effective retrieval mode, and session mount status |
| `kb_search` | `query` | `datasetIds`, `topK` (default `6`, max `30`) | Searches datasets and returns `[S1]`-cited snippets with coordinates; defaults to mounted session datasets when `sessionId` is bound and emits `knowledge.citations` events to Studio |
| `kb_grep` | `pattern` | `datasetIds`, `documentId`, `caseInsensitive`, `fixedStrings`, `contextLines` (`0`–`5`, default `1`), `outputMode` (`content` \| `files_with_matches` \| `count`, default `content`), `maxResults` (default `30`, max `100`) | Performs exact literal or regex grep over normalized full document text (including parsed PDF/Office/Markdown) in local/workspace datasets, with optional single-document scoping (`documentId`) and three output modes, complementing semantic/BM25F `kb_search` |
| `kb_get_document` | `datasetId`, `documentId` | `offset` (default `0`), `maxChars` (default `12000`, max `100000`) | Paginated read of normalized document text and chunk index with truncation guidance; returns a read-only hint to use `kb_search` for `REMOTE` datasets |
| `kb_get_chunk` | `datasetId`, `documentId`, `chunkId` | `neighborRadius` (default `1`, max `5`) | Reads target chunk, `startOffset`/`endOffset` coordinates, `parentChunk`, and adjacent preceding/following neighbor chunks |
| **`kb_get_index`** (V3) | None | `datasetId` (optional when a single dataset is mounted/local), `maxChars` (default `12000`, max `100000`) | Reads the compact managed Knowledge Wiki `INDEX.md` on demand, plus the small-corpus `DIRECT_CONTEXT` digest when `totalChars <= 30,000`, without mutating System Prompt |
| **`kb_get_wiki_page`** (V3) | `slug` (slug, title, or alias) | `datasetId`, `includeNeighbors` (default `true`), `maxChars` (default `12000`, max `100000`) | Reads a single Knowledge Wiki page with frontmatter, `> [!warning]` conflict callouts, Layer 1 `[S1]` citations, and 1-hop `[[wikilink]]` neighbors |

### 4.2 Client Templates & `ai4j-cli kb-mcp` Stdio Bridge

`GET /api/knowledge/mcp/config` (with optional `?sessionId=...`) generates ready-to-paste **Claude Code**, **Codex**, and **Cursor** configurations for both Streamable HTTP and Stdio transports, always referencing `${AI4J_DAEMON_TOKEN}` rather than printing raw secrets.

For stdio-based MCP hosts, `ai4j-cli` ships a lightweight zero-dependency bridge (`Ai4jCli.java` → `KnowledgeMcpStdioBridge`) exposing all 7 read-only tools:

```bash
ai4j-cli kb-mcp \
  --url http://127.0.0.1:41234 \
  --token-env AI4J_DAEMON_TOKEN \
  --workspace /path/to/your/repo \
  --session-id sess_123
```

Environment fallbacks (CLI flags take precedence; when URL is omitted, the bridge falls back to the default daemon info file):

- `AI4J_DAEMON_URL`: loopback daemon URL (e.g., `http://127.0.0.1:41234`)
- `AI4J_DAEMON_TOKEN`: daemon auth token (prefer `--token-env` or env var over `--token` to avoid argv exposure)
- `AI4J_SESSION_ID`: optional Studio session ID to bind dataset mounts and emit `[S1]` citations
- `AI4J_WORKSPACE`: optional workspace path propagated via `X-AI4J-Workspace-Utf8` and query parameter

`stdout` emits strictly valid single-line JSON-RPC 2.0 responses; all diagnostics go exclusively to `stderr`.

### 4.3 KV-Cache-Safe Context Protocol & Dual-Track Session Binding (V3)

`KnowledgeWikiSessionSupport`, `KnowledgeSessionBinder`, and `HarnessRuntimeOrchestrator` enforce strict **KV-cache hygiene** across both native and external ACP sessions:

1. **Immutable System Prompt**: System Prompt **never** embeds dynamic `INDEX.md` contents, document counts, `wikiRevision` numbers, or timestamps — preserving long-session Prefix KV Cache hits across every turn.
2. **Append-Only Turn-Tail `<system-reminder>` Delta**: `KnowledgeWikiSessionSupport` tracks per-session `datasetId -> wikiRevision` observations and emits a 1–2 line reminder at the turn tail ONLY when a mounted dataset's Wiki becomes available or advances revision:
   ```text
   <system-reminder>Knowledge Wiki <datasetId> (updated, rev 2); call kb_get_index or kb_get_wiki_page if needed.</system-reminder>
   ```
   Unchanged repeat turns return `null` and incur zero extra tokens.
3. **Workspace Auto-Mount (`autoMountWorkspace`)**: for new sessions without an explicit saved mount override, datasets marked `autoMountWorkspace = true` are mounted automatically.
4. **Native & External ACP Tool Parity with Seamless Fallback**:
   - **Native Java coding sessions**: `TOOL_AUTO` (default) binds `RagToolset` (`knowledge_search`, `knowledge_grep`, `knowledge_read_more`, `tabular_query`, `inspect_image`) plus `kb_get_index` and `kb_get_wiki_page` for full parity with external MCP; `PRE_RETRIEVE` runs automatic pre-retrieval into `<knowledge_context>`.
   - **External ACP sessions (Claude Code, Codex, etc.)**: in `TOOL_AUTO` mode, `HarnessRuntimeOrchestrator.invokeAcpRuntime(...)` automatically injects the local 7-tool read-only `ai4j-knowledge` HTTP MCP server into ACP `session/new` (`mcpServers`, carrying `X-AI4J-Session-Id`, `X-AI4J-Workspace-Utf8`, and `X-AI4J-Token`). If the external ACP runtime rejects `mcpServers` (`ACP RPC error:`) or uses `PRE_RETRIEVE`, it automatically falls back to V1 pre-retrieval injection while continuing to broadcast `knowledge.citations` events.

---

## 5. AI4J Desktop GUI Experience (`ai4j-desktop`)

Desktop integrates a dedicated **Knowledge Workbench (`KnowledgeView`)** with Chat and Right DockKit, redesigned in V3 for 1-second zero-friction onboarding:

- **Tauri v2 Native Drag-and-Drop Bridging & Web HTML5 Fallback (`KnowledgeZeroFrictionWelcome`, `KnowledgeComposerDropDialog`, `KnowledgeStarterChipsBar`)**:
  - **Desktop Tauri v2 shell**: subscribes to native OS `tauri://drag-drop` events to receive true local paths and classifies them via loopback-only `POST /api/knowledge/paths/inspect`: dropped folders create a zero-copy `LINKED_FOLDER` dataset (auto-detecting `.obsidian/` to light up the Obsidian Vault badge and syncing incrementally), while dropped files ingest directly via `POST /api/knowledge/datasets/{id}/documents/upload` using `localFilePath` (enforcing the `<= 20 MiB` cap without WebView Base64 memory bloat).
  - **Web / browser mode**: cleanly preserves standard HTML5 `DataTransfer` drag-and-drop fallback for `.md` / `.pdf` / `.docx` / `.txt` / `.csv` files.
  - Displays zero-cost **starter question chips** right away with 1-click "Ask in Chat" and "Test Search" actions.
  - Dropping document files onto the Chat Composer opens a lightweight routing dialog: **"This Chat Only"** (ephemeral message attachment) vs. **"Save to Knowledge Base"** (pick an existing dataset or auto-create one and mount it to the active chat for persistent `[S1]` recall).
- **Unified `#dataset` Session Quick-Mount & `KnowledgeMountPill` in Chat Composer**:
  - Both Desktop GUI and OpenTUI unify `#dataset` mentions as **session quick-mount** actions: picking `#dataset` immediately persists `PUT /api/knowledge/sessions/{sessionId}/mount` rather than acting as a single-message ephemeral filter.
  - Desktop's Chat Composer toolbar renders **`KnowledgeMountPill`**, showing mounted dataset count and names, 1-click unmount controls, and a per-session **`TOOL_AUTO` / `PRE_RETRIEVE`** retrieval mode switcher right next to the chat input.
- **Plain-Language Mode Badge & 1-Click Semantic Upgrade Popover (`KnowledgeHeaderBar`, `KnowledgeSemanticUpgradePopover`, `RagModelsSection`)**:
  - Replaces raw `BM25 / LEXICAL_ONLY` jargon with clear badges (**Local Fast Mode**, **Knowledge Wiki Mode**, **Semantic Enhanced Mode**), alongside the **Obsidian Vault** badge and **Auto-mount Workspace (`autoMountWorkspace`)** switch.
  - Clicking the mode badge opens the upgrade popover with live 1-click Chat Provider reuse (zero plaintext keys exposed) and local Ollama model discovery, plus an immediate shadow-rebuild prompt; `RagModelsSection` in Settings also lets you configure an optional lightweight **Dedicated Wiki Compiler Model (`wikiCompilerModel`)**.
- **3-Pane Workbench & Knowledge Wiki Tab (`KnowledgeWikiTab`, `KnowledgeWikiPageList`, `KnowledgeWikiPagePane`, `KnowledgeWikiMarkdown`, `KnowledgeWikiCompileBar`, `KnowledgeWikiMirrorModal`)**:
  - Adds a **Wiki** tab to the center canvas alongside Source/Chunks/Assets: browse `INDEX.md` and pages (with `Human Edited · Protected` and conflict count badges), click `[[wikilinks]]` and 1-hop connected pages, view styled `> [!warning]` conflict callouts, and jump directly to `[S1]` source documents.
  - Clicking **Compile Wiki** displays a pre-compile cost estimate modal before streaming SSE progress with cancel support; **Edit Page** saves inline Markdown changes as `humanEdited = true`; **Obsidian Mirror** opens the sentinel-guarded bidirectional sync modal (with `.ai4j-wiki-managed` guardrails, pulled/pushed counts, and the `autoCompileWikiOnSync` toggle).
- **V3 Auto-Tune 1-Click Health Check (`KnowledgeAutoTuneDrawer`, `KnowledgeAutoTuneRunPanel`, `KnowledgeAutoTuneResults`)**:
  - Adds a **1-Click Health Check & Optimize** entry on top of the `eval` / `run` / `results` tabs that auto-generates sample eval questions if empty and summarizes results in plain language.
- **V3 Session Distill `mergeToWiki` (`KnowledgeDistillModal`, `KnowledgeDistillFooter`)**:
  - Still launched cleanly from **Session Header (`WorkbenchHeader`)** or **Global Command Palette (`Ctrl/⌘ + K`)** with zero per-message footer bloat; adds a **"Also merge approved cards into Knowledge Wiki"** checkbox that updates Wiki pages and `INDEX.md` while protecting `humanEdited` pages.
- **V3 7-Tool Read-Only MCP Modal (`KnowledgeMcpModal`)**:
  - Displays the loopback endpoint, dynamic `Read-Only · 7 Retrieval Tools` guarantee badge, KV-cache-safe callout, and 1-click copy templates across **Claude Code / Codex / Cursor** × **HTTP / Stdio**.

---

## 6. OpenTUI Terminal Workbench (`ai4j-tui`)

Sources: `ai4j-tui/src/lib/kbCommands.ts`, `kbV2Commands.ts`, `kbV3Commands.ts`, `KnowledgeModal.tsx`, `KnowledgeWikiModal.tsx`, `KnowledgeModelsModal.tsx`, `KnowledgeTuneModal.tsx`, `KnowledgeDistillModal.tsx`, `KnowledgeMcpModal.tsx`, `KnowledgeMentionPopup.tsx`

### 6.1 `/kb` Command Suite (V1–V3)

| Command | Action |
| :--- | :--- |
| `/kb` | Opens the interactive Knowledge Base modal (`KnowledgeModal`) |
| `/kb status` | Displays mounted datasets, retrieval mode (`TOOL_AUTO` / `PRE_RETRIEVE`), plain-language mode badges, doc/dirty counts, `wiki r<N>`, `Obsidian Vault`, and `auto-mount` tags |
| `/kb use <dataset>...` | Mounts one or more datasets (matched by ID or name) to the active session |
| `/kb off [dataset]` | Unmounts a specific dataset, or unmounts all datasets when omitted |
| `/kb add <path> [--dataset <id>] [--preset <AUTO_ROUTING\|TECH_DOC\|TABULAR_DATA\|MULTIMODAL_DOC>]` | Links and syncs a `WORKSPACE` `LINKED_FOLDER` when given a directory (auto-detecting Obsidian Vaults), or validates `<= 20 MiB` and uploads a file into a writable local dataset |
| `/kb sync [dataset]` | Incrementally syncs one or all writable linked-folder datasets with an inline SSE progress bar |
| `/kb reindex [dataset]` | Runs atomic shadow reindexing with an inline SSE progress bar for the specified dataset (or all local datasets flagged `reindexRequired = true` when omitted), closing the semantic upgrade loop |
| `/kb inspect [dataset]` | Inspects metadata, V3 plain-language badges, pipeline chain, document/chunk/vector counts, and indexed document summaries for the specified (or first mounted) dataset |
| `/kb delete <dataset>` | Deletes the specified dataset (or removes the local proxy registration for `REMOTE` datasets), automatically unmounting it from the active session and refreshing dataset state |
| `/kb search <query> [--dataset <id>] [--top-k <n>]` | Runs traced search across mounted/selected datasets and opens results with `BM25` / `Hybrid/Vec`, active search scope, and latency badges |
| **`/kb wiki [dataset]`** (V3) | Opens the keyboard-first **`KnowledgeWikiModal`** to browse `INDEX.md` and Wiki pages |
| **`/kb wiki index [dataset]`** (V3) | Fetches and opens the compact `INDEX.md` overview (with `wikiRevision`, strategy, and mirror directory) |
| **`/kb wiki page <slug> [dataset]`** (V3) | Opens a specific Wiki page by slug/title/alias with `humanEdited` status, citations, and 1-hop neighbors |
| **`/kb wiki compile [dataset] [--full] [--yes] [--lang <lang>]`** (V3) | Shows incremental (or `--full`) token cost estimate and compile confirmation; `--yes` starts SSE compilation immediately |
| **`/kb wiki mirror [dataset] [--dir <path>]`** (V3) | Runs `.ai4j-wiki-managed` sentinel-guarded bidirectional Obsidian mirror sync (optional `--dir` sets/updates the mirror subdirectory) |
| **`/kb models`** (V3) | Opens **`KnowledgeModelsModal`** showing active mode, reusable Chat Providers, and local Ollama probe status |
| **`/kb models apply <provider-or-model\|clear> [--compiler <model>]`** (V3) | Applies a discovered embedding preset (or `clear` to revert to zero-embedding mode), with optional `--compiler` Wiki compiler override |
| **`/kb automount <dataset> on\|off`** (V3) | Enables or disables workspace default auto-mount (`autoMountWorkspace`) on a dataset |
| `/kb tune [dataset] [--deep \| --fast] [--judge] [--generate-qa] [--yes]` | Opens the keyboard-first **`KnowledgeTuneModal`** with last-report & cost-estimate confirmation by default (`--yes` starts immediately; `--deep` selects `DEEP_PIPELINE`; `--judge` enables LLM Judge; `--generate-qa` synthesizes eval cases if empty) |
| `/kb distill [--last N] [--dataset <id>]` | Previews knowledge distillation over the current session (or last `N` exchanges) and opens **`KnowledgeDistillModal`** (press `w` to toggle `mergeToWiki`) |
| `/kb mcp [--copy claude\|claude-stdio\|codex\|codex-stdio\|cursor\|stdio\|http]` | Opens **`KnowledgeMcpModal`** (7 read-only tools) or copies the target client config straight to the system clipboard |
| `/kb help` | Prints the `/kb` command cheat line |

### 6.2 Keyboard Controls, `#dataset` Mention Popup & Citation Export

- **Composer `#dataset` popup (`KnowledgeMentionPopup`)**: shares the unified **session quick-mount** semantics with Desktop; typing `#` matches strictly against dataset `id` and `name` (never `scope`), ignores `# ` / `## ` Markdown headings, suppresses blocking "no match" popups on noise like `#TODO` or `#123` so `Esc` and `↑`/`↓` prompt history are never hijacked, and inserts `#dataset` cleanly at mid-text cursor positions via `Tab` / `Enter`.
- **Strict 6-Modal Mutual Exclusion & Async Sequence Guards**: opening any of the 6 Knowledge modals (`KnowledgeModal`, `KnowledgeWikiModal`, `KnowledgeModelsModal`, `KnowledgeTuneModal`, `KnowledgeDistillModal`, `KnowledgeMcpModal`) automatically closes all others so modals never stack or fight for key events, with monotonic sequence guards preventing stale async responses from overwriting newer state. Discoverability hints are wired into `Ctrl+P` Command Palette, `Ctrl+/` Shortcuts, `Sidebar`, and `ai4j --help`.
- **`KnowledgeModal`**: displays V3 plain-language badges and `reindexRequired` indicators; press `Space` to toggle mount, `r` to sync linked folders (guarding read-only and non-`LINKED_FOLDER` datasets with clear feedback), `Shift+R` to trigger shadow reindex, `m` to switch `TOOL_AUTO`/`PRE_RETRIEVE`, and `/` for inline search (showing active scope with `Ctrl+S` or `s` in results to toggle between selected dataset and all mounted datasets).
- **`KnowledgeWikiModal` (V3)**: navigate `INDEX.md` and pages with `↑`/`↓` or `j`/`k`, scroll long bodies with `PageUp`/`PageDown`/`Ctrl+U`/`Ctrl+D`, follow `[[wikilinks]]` via `1`–`9`/`l`/`Enter`, jump to `INDEX.md` with `i`, request cost estimate & compile confirmation with `c` (`y`/`Enter` to start, `f` to toggle incremental/full, `n`/`Esc` to dismiss; press `Esc` during compilation to cancel server-side), sync Obsidian mirror with `m`, refresh with `r`, close with `Esc`/`q`.
- **`KnowledgeModelsModal` (V3)**: select a reusable Chat Provider, local Ollama model, or clear-embedding option with `↑`/`↓` or `j`/`k`, apply with `a`/`Enter`, immediately trigger pending shadow rebuilds with `R`/`y` when `Reindex Required` appears, re-scan with `r`, close with `Esc`/`q`.
- **`KnowledgeTuneModal`**: guards `d`/`r`/`g` during `loading`; press `y`/`Enter` in `ready` to start and `Esc` while running to cancel server-side; once finished, browse ranked variants with `↑`/`↓` or `j`/`k`, press `a` or `Enter` to apply (with consistent `applying` footer state), and confirm shadow reindex with `y`/`Enter` (or `n`/`Esc`).
- **`KnowledgeDistillModal`**: navigate candidates with `↑`/`↓` or `j`/`k`, toggle selection with `Space` (with `NEW` / `DUPLICATE` / `CONFLICT (OFFICIAL_DOC)` badges), toggle `mergeToWiki` with `w`, edit inline with `e` (`Enter` on title moves focus to the multiline `<textarea>` answer editor; `Enter` inserts newlines, `Tab` switches fields, `Ctrl+S` saves draft, `Esc` cancels edit), and commit with `Enter`.
- **`KnowledgeMcpModal`**: resets transient copy/selection state on reopen; switch across 6 deduplicated targets (`Claude HTTP` / `Codex HTTP` / `Claude Stdio` / `Codex Stdio` / `Cursor HTTP` / `Stdio JSON`) using `1`–`6` or `←`/`→`/`Tab`/`Shift+Tab` (displaying all 7 read-only tools), press `c` or `Enter` to copy, and `Esc`/`q` to close.
- **Message Stream `[S1]` Citation Expansion & `/export`**: displays up to 6 citations compactly with `"+N more"` overflow; press **`Ctrl+O`** to expand all citations along with `sourcePath` and `snippet` details; `/export` preserves every turn's full citation list in exported Markdown.

---

## 7. Further Reading

- [Local Persistent Stores, Pipeline Profiles, BM25F, and Knowledge Wiki Core](/docs/capabilities/rag/local-persistent-stores-and-profiles) — Pure Java 8 on-disk formats, BM25F tokenization & field boosts, `ObsidianMarkdownParser`, `KnowledgeWikiCompiler`, and the `ai4j-rag` engine underneath Studio Knowledge Base
- [Desktop Workbench, DockKit, and GUI Slot Bricks](/docs/products/coding-agent/desktop-gui-and-slots) — Desktop 3-column AppFrame, Right DockKit, and Global Command Palette
- [CLI / TUI Usage Guide](/docs/products/coding-agent/cli-and-tui) — OpenTUI terminal workbench, keybindings, and modal navigation
- [MCP and ACP](/docs/products/coding-agent/mcp-and-acp) — Architectural boundary between MCP tool surfaces and ACP session protocols
