---
title: "AI4J Studio Knowledge Base (V1 + V2)"
description: "Complete guide to AI4J Studio Knowledge Base V1 and V2 across the local Daemon REST/SSE APIs, Desktop 3-pane workbench, OpenTUI /kb command suite, two-tier AI Auto-Tuning, governed session distillation, and the local read-only MCP Server with external ACP integration."
tags: [concept, desktop, tui, rag, mcp, acp]
---

# AI4J Studio Knowledge Base (V1 + V2)

AI4J Studio Knowledge Base productizes Core SDK's [pure Java 8 local persistent RAG stores, RagPipelineProfile, and RAG 2.0 optimization core](/docs/capabilities/rag/local-persistent-stores-and-profiles) inside the single-JVM multi-workspace daemon (`Ai4jHttpDaemonServer`), serving **AI4J Desktop GUI**, **OpenTUI (`ai4j-tui`)**, and **external Coding Agents (Claude Code / Codex / Cursor)** simultaneously:

- **V1 Foundation**: unified management of Personal, Workspace, and Remote enterprise datasets, `.gitignore`-guarded incremental Linked Folder sync, side-effect-free chunk preview & atomic shadow reindexing, Pipeline X-Ray retrieval inspector, `#dataset` session mounting, and `[S1]` jump-to-source highlighting.
- **V2 Intelligence & Interop**: two-tier **AI Auto-Tune** (zero-reindex `FAST_RETRIEVAL` + isolated shadow-index `DEEP_PIPELINE`), **governed session distillation** (`NONE` / `DUPLICATE` / `CONFLICT` detection with `OFFICIAL_DOC` protection and zero per-message footer clutter), and a **local read-only MCP Server** (strictly 5 read-only tools including `kb_grep` + `ai4j-cli kb-mcp` stdio bridge + automatic external ACP injection with seamless V1 fallback).

---

## 1. Architecture, On-Disk Topology & Security Boundaries

### 1.1 Local Storage Layout (`KnowledgeStorageContext`)

All local indexes, uploaded source copies, media assets, and session mount bindings persist under `~/.ai4j/knowledge/` (overridable via `-Dai4j.knowledge.home=...`), **keeping every Git repository's `git status` completely clean**:

```text
~/.ai4j/knowledge/
├── personal/                        # PERSONAL scope: cross-workspace personal knowledge bases
│   ├── registry.json
│   ├── sources/                     # Stored copies of uploaded files & inline notes
│   ├── vectors/                     # LocalFileVectorStore (vectors.bin)
│   ├── lexical/                     # LocalFileLexicalIndexStore (lexical.jsonl)
│   ├── chunks/                      # LocalFileDocumentChunkStore (active.json + generations/)
│   ├── assets/                      # LocalFileMediaAssetStore (.bin + .meta.json)
│   └── .shadow-rebuild/             # Staging directory for atomic shadow reindex
├── workspaces/<repoHash>/           # WORKSPACE scope: isolated by SHA-256 prefix of workspace path
│   ├── registry.json
│   ├── session-mounts.json          # Per-session mountedDatasetIds and TOOL_AUTO / PRE_RETRIEVE mode
│   └── vectors/ lexical/ chunks/ assets/ ...
└── credentials.json                 # Machine-local REMOTE Bearer tokens (never committed to Git)
```

### 1.2 Optional Repo-Tracked Manifest: `<workspace>/.ai4j/knowledge.json`

Teams can declare workspace-linked folders, remote enterprise `/api/rag` endpoints, and `RagPipelineProfile` specs in `<workspace>/.ai4j/knowledge.json`. `WorkspaceKnowledgeManifest` enforces a **hard privacy & security gate** on both load and write:

- Strictly rejects plaintext values in credential fields (`apiKey`, `token`, `bearerToken`, `secret`, `password`, `authorization`, etc.) as well as secret token patterns (`sk-...`, `ghp_...`, `AKIA...`, literal `Bearer ...`);
- Strictly rejects machine-local absolute paths (Windows drive letters, UNC paths, or POSIX absolute paths) — only workspace-relative paths are allowed;
- Remote authentication inside `.ai4j/knowledge.json` permits only `${ENV_VAR}` placeholders; actual Bearer tokens live exclusively in `~/.ai4j/knowledge/credentials.json` or host environment variables.

### 1.3 Optional Embedding & Reranker Config (Zero-Blocking BM25 Fallback)

Embedding and Reranker models are configured optionally under `settings.ragModels` (`RagModelsConfig`), supporting OpenAI-compatible and Ollama providers. **When no embedding model is configured, local datasets run automatically in pure BM25 mode (`LEXICAL_ONLY`)** without blocking creation, ingestion, sync, or search. Once an embedding model is added later, running a shadow reindex upgrades the dataset seamlessly to `HYBRID`.

---

## 2. Three Scopes & Four Source Types

Sources: `KnowledgeDatasetModels.java`, `LinkedFolderScanner.java`, `RemoteRagConnector.java`

| Scope (`DatasetScope`) | Supported Sources (`DatasetSourceType`) | Role & Behavior |
| :--- | :--- | :--- |
| **`PERSONAL`** | `UPLOAD`, `LINKED_FOLDER`, `INLINE_NOTE` | Cross-repository personal manuals, PDFs/Office docs, and troubleshooting notes |
| **`WORKSPACE`** | `UPLOAD`, `LINKED_FOLDER`, `INLINE_NOTE` | Repository-scoped architecture docs and specs; optionally persisted to `.ai4j/knowledge.json` (`persistToManifest = true`) |
| **`REMOTE`** | `REMOTE` | Thin HTTP proxy (`RemoteRagConnector`) to an enterprise `ai4j-spring-boot-starter` `/api/rag` server (`/search`, `/assets/{assetId}`, etc.); `readOnly = true` by default, with all ACL enforcement kept server-side (zero local user/role tables) |

### Linked Folder Incremental Sync & `.gitignore` Guard

`LinkedFolderScanner` provides fast dirty-file detection (`GET /api/knowledge/datasets/{id}/sync/status`) and streaming incremental sync (`POST /api/knowledge/datasets/{id}/sync`):

- **Two-layer ignore rules**: loads workspace-root and nested `.gitignore` files plus built-in ignores for `.git`, `node_modules`, `target`, `build`, `dist`, `.harness`, `.worktrees`, `.idea`, `.vscode`, `.gradle`, `__pycache__`, `out`, `.next`, `.nuxt`, `vendor`, `.ai4j`, binary extensions, and files exceeding **20 MiB**.
- **Fast fingerprint diffing**: skips unchanged files by `mtime` + `size`, verifies potential edits with `sha256`, and computes exact `added` / `modified` / `deleted` / `unchanged` sets so only changed files are re-indexed and deleted files are pruned cleanly.

---

## 3. Daemon REST & SSE API Reference (V1 + V2)

`Ai4jHttpDaemonServer` exposes all `/api/knowledge/**` routes (stripping `/api` internally to dispatch `KnowledgeHttpRoutes` and `KnowledgeV2HttpRoutes`), inheriting Daemon Token (`X-AI4J-Token`) 401 authentication and supporting multi-workspace routing via `?workspace=...` or the `X-AI4J-Workspace-Utf8` header.

### 3.1 V1 Knowledge & Session Mount Endpoints

| Method & Path | Description |
| :--- | :--- |
| `GET /api/knowledge/presets` | Lists the 4 built-in `RagPipelineProfile` presets (`AUTO_ROUTING`, `TECH_DOC`, `TABULAR_DATA`, `MULTIMODAL_DOC`) |
| `GET /api/knowledge/datasets` | Lists dataset views (optional `?scope=PERSONAL\|WORKSPACE\|REMOTE`, including `dirtyCount`, `documentCount`, `vectorDimension`, `effectiveRetrievalMode`) |
| `POST /api/knowledge/datasets` | Creates an upload, linked-folder, inline-note, or remote proxy dataset |
| `GET \| PATCH \| PUT \| DELETE /api/knowledge/datasets/{id}` | Reads, updates name/profile/sync settings (retrieval fields hot-apply; ingestion changes mark `reindexRequired = true`), or deletes a dataset |
| `GET /api/knowledge/datasets/{id}/documents` | Lists document summaries in the dataset |
| `POST /api/knowledge/datasets/{id}/documents/upload` | Uploads plain-text or Base64 binary documents (Markdown, PDF, Word, Excel, PowerPoint, CSV, etc.) |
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

- **`FAST_RETRIEVAL` (default, zero reindex)**: evaluates the baseline plus 4–6 retrieval variants directly on the live index (hybrid weights `0.35`/`0.60`/`0.80`, `topK`/`searchTopK`, wide BM25, plus optional Reranker or Query Planner when configured). When embeddings are unavailable, it restricts the search space to pure BM25 parameters automatically.
- **`DEEP_PIPELINE` (opt-in, isolated temp shadow indexes)**: compares the baseline and wide recall against chunking variants (`MARKDOWN_STRUCTURE 700/120`, `PARENT_CHILD 600/100`, `TABLE_AWARE 1000/100`, `AUTO_ROUTING 1000/150`). Each re-chunked variant builds inside a temporary shadow directory deleted in `finally`, **never mutating live indexes**. Optionally enables `useLlmJudge = true` via `ModelClientRagJudge`. `REMOTE` read-only datasets are rejected before opening the stream.

### 3.3 V2 Session Distill Endpoints

Sources: `KnowledgeDistillService.java`, `KnowledgeDistillConflictAnalyzer.java`

| Method & Path | Description |
| :--- | :--- |
| `POST /api/knowledge/distill/preview` | Extracts 1–5 structured candidate knowledge cards from `sessionId` (or supplied `turns` + `lastNTurns`), running `KnowledgeDistiller` + `KnowledgeDistillConflictAnalyzer` to tag each card with `conflictStatus` (`NONE`, `DUPLICATE`, `CONFLICT`), matched snippets, and reasons. **Strictly read-only — never writes to the dataset.** |
| `POST /api/knowledge/distill/commit` | Persists ONLY explicitly selected (`selected != false`) candidates as Inline Notes into a writable local/workspace dataset, stamping provenance metadata (`knowledgeLayer`, `sourceSessionId`, `version`, `approvedBy`, `distilledAt`). |

**`OFFICIAL_DOC` protection**: beyond lexical containment and Jaccard overlap, the conflict analyzer specifically checks for **numeric divergence** (e.g., mismatched timeouts, limits, or versions) against `OFFICIAL_DOC` passages. Any `CONFLICT` candidate defaults to unchecked (`selected = false`) and requires explicit human review before commit.

---

## 4. V2 Local Read-Only MCP Server & External ACP Integration

Sources: `KnowledgeMcpHandler.java`, `KnowledgeMcpConfigSupport.java`, `KnowledgeMcpStdioBridge.java`, `KnowledgeSessionBinder.java`, `HarnessRuntimeOrchestrator.java`

### 4.1 Strictly 5 Read-Only Tools (Streamable HTTP JSON-RPC 2.0)

The daemon mounts `POST /api/knowledge/mcp` on its existing loopback port (`serverName = "ai4j-knowledge"`, `protocolVersion = "2025-03-26"`), requiring zero extra ports while inheriting `X-AI4J-Token` 401 auth.

Every exposed tool advertises `readOnlyHint = true`, `destructiveHint = false`, and `idempotentHint = true`. Any unknown or mutating tool name is rejected with JSON-RPC `-32601`:

| Tool | Required Params | Optional Params | Behavior & Safety Guarantees |
| :--- | :--- | :--- | :--- |
| `kb_list_datasets` | None | `scope` (`PERSONAL`, `WORKSPACE`, `REMOTE`) | Lists readable dataset metadata, doc/chunk counts, effective retrieval mode, and session mount status |
| `kb_search` | `query` | `datasetIds`, `topK` (default `6`, max `30`) | Searches datasets and returns `[S1]`-cited snippets with coordinates; defaults to mounted session datasets when `sessionId` is bound and emits `knowledge.citations` events to Studio |
| `kb_grep` | `pattern` | `datasetIds`, `caseInsensitive`, `fixedStrings`, `maxMatches` (default `30`, max `100`), `contextLines` (default `1`, max `5`) | Performs exact literal or regex grep over normalized full document text (including parsed PDF/Office/Markdown) in local/workspace datasets, complementing semantic/BM25 `kb_search` |
| `kb_get_document` | `datasetId`, `documentId` | `offset` (default `0`), `maxChars` (default `12000`, max `100000`) | Paginated read of normalized document text and chunk index with truncation guidance; returns a read-only hint to use `kb_search` for `REMOTE` datasets |
| `kb_get_chunk` | `datasetId`, `documentId`, `chunkId` | `neighborRadius` (default `1`, max `5`) | Reads target chunk, `startOffset`/`endOffset` coordinates, `parentChunk`, and adjacent preceding/following neighbor chunks |

### 4.2 Client Templates & `ai4j-cli kb-mcp` Stdio Bridge

`GET /api/knowledge/mcp/config` (with optional `?sessionId=...`) generates ready-to-paste **Claude Code**, **Codex**, and **Cursor** configurations for both Streamable HTTP and Stdio transports, always referencing `${AI4J_DAEMON_TOKEN}` rather than printing raw secrets.

For stdio-based MCP hosts, `ai4j-cli` ships a lightweight zero-dependency bridge (`Ai4jCli.java` → `KnowledgeMcpStdioBridge`):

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

### 4.3 Dual-Track Session Binding & External ACP Auto-Injection with Fallback

`KnowledgeSessionBinder` and `HarnessRuntimeOrchestrator` coordinate native and external ACP sessions cleanly:

1. **Native Java coding sessions**:
   - `TOOL_AUTO` (default): binds `RagToolset` (`knowledge_search`, `knowledge_grep`, `knowledge_read_more`, `tabular_query`, `inspect_image`) and emits `knowledge.citations` events;
   - `PRE_RETRIEVE`: runs automatic pre-retrieval before each turn and prepends `<knowledge_context>`.
2. **External ACP sessions (Claude Code, Codex, etc.)**:
   - When mounted datasets exist in `TOOL_AUTO` mode, `HarnessRuntimeOrchestrator.invokeAcpRuntime(...)` automatically injects the local read-only `ai4j-knowledge` HTTP MCP server into ACP `session/new` (`mcpServers`, carrying `X-AI4J-Session-Id`, `X-AI4J-Workspace-Utf8`, and `X-AI4J-Token`), enabling on-demand tool calls while streaming `[S1]` citations back to Desktop/TUI.
   - **Seamless V1 fallback**: if the external ACP runtime rejects `mcpServers` (raising `ACP RPC error:`) or the session uses `PRE_RETRIEVE`, the orchestrator retries `session/new` with an empty `mcpServers` list and falls back automatically to V1 pre-retrieval context injection (`enrichExternalAcpPromptForKnowledge`), preserving unified `knowledge.citations` events and `[S1]` rendering.

---

## 5. AI4J Desktop GUI Experience (`ai4j-desktop`)

Desktop provides a dedicated **Knowledge Workbench (`KnowledgeView`)** integrated directly with Chat and Right DockKit:

- **3-Pane Knowledge Workbench**:
  - **Left Tree (`KnowledgeTreeSidebar`)**: groups datasets by `PERSONAL` / `WORKSPACE` / `REMOTE`, supporting dataset creation, file upload, inline note creation, folder linking, remote `/api/rag` connection, dirty-file badges, and one-click incremental sync.
  - **Center Canvas (`KnowledgeDocCanvas`)**: switches between normalized source view and chunk inspection with live `preview` boundaries and hit highlighting.
  - **Right Drawer (`KnowledgeRightDrawerHost`)**: toggled from `KnowledgeHeaderBar` among **Pipeline X-Ray Inspector (`KnowledgeXRayDrawer`)** (confidence badge, retrieval/fusion/rerank score breakdowns, click-to-highlight), **Pipeline Tuning (`KnowledgePipelineDrawer`)** (hot-apply retrieval changes; guarded shadow-reindex dialog for ingestion changes), and **V2 AI Auto-Tune (`KnowledgeAutoTuneDrawer`)**.
- **V2 AI Auto-Tune Slide-Out Drawer**: organized into 3 tabs — `eval` (golden eval editor + synthetic QA generation), `run` (`FAST_RETRIEVAL` vs. `DEEP_PIPELINE`, `useLlmJudge` toggle, live cost estimate, SSE progress bar + cancel), and `results` (ranked variants, 6-class failure attribution insights, and one-click apply / shadow reindex confirmation). Automatically disabled with an explanatory tooltip on `REMOTE` read-only datasets.
- **Composer `#dataset` Mount & `[S1]` Jump-to-Source**:
  - Type `#` in the Composer to autocomplete and mount knowledge datasets inline;
  - Hover `[S1]` pills in assistant replies to peek snippets, or click to open **`KnowledgeCitationDockPane`** in Right DockKit, which loads the source document, scrolls to and highlights the exact `startOffset`/`endOffset` span, previews attached media assets, and links straight into the Knowledge Workbench.
- **V2 Session Distill Approval Modal (`KnowledgeDistillModal`)**: deliberately avoids per-message footer bloat by launching exclusively from the **Session Header (`WorkbenchHeader`)** or **Global Command Palette (`Ctrl/⌘ + K`)**; lets you pick a writable target dataset and turn scope (`all` / `3` / `5` / `10`), inspect `NEW` / `DUPLICATE` / `CONFLICT (OFFICIAL_DOC)` badges, edit cards inline, and commit only checked items.
- **V2 Read-Only MCP Setup Modal (`KnowledgeMcpModal`)**: opened from the Knowledge header bar, showing the loopback endpoint, `READ-ONLY` guarantee badge, all 5 read-only tools, and 1-click copy templates across **Claude Code / Codex / Cursor** × **HTTP / Stdio**.

---

## 6. OpenTUI Terminal Workbench (`ai4j-tui`)

Sources: `ai4j-tui/src/lib/kbCommands.ts`, `kbV2Commands.ts`, `KnowledgeModal.tsx`, `KnowledgeTuneModal.tsx`, `KnowledgeDistillModal.tsx`, `KnowledgeMcpModal.tsx`, `KnowledgeMentionPopup.tsx`

### 6.1 `/kb` Command Suite

| Command | Action |
| :--- | :--- |
| `/kb` | Opens the interactive Knowledge Base modal (`KnowledgeModal`) |
| `/kb status` | Displays mounted datasets, retrieval mode (`TOOL_AUTO` / `PRE_RETRIEVE`), doc counts, and dirty counts |
| `/kb use <dataset>...` | Mounts one or more datasets (matched by ID or name) to the active session |
| `/kb off [dataset]` | Unmounts a specific dataset, or unmounts all datasets when omitted |
| `/kb add <path> [--dataset <id>] [--preset <AUTO_ROUTING\|TECH_DOC\|TABULAR_DATA\|MULTIMODAL_DOC>]` | Links and syncs a `WORKSPACE` `LINKED_FOLDER` when given a directory, or uploads a file (UTF-8 text or Base64 binary for PDF/Office/images) into a writable local dataset |
| `/kb sync [dataset]` | Incrementally syncs one or all writable linked-folder datasets with an inline SSE progress bar |
| `/kb search <query> [--dataset <id>] [--top-k <n>]` | Runs traced search across mounted/selected datasets and opens results with `BM25` / `Hybrid/Vec` and latency badges |
| `/kb tune [dataset] [--deep \| --fast] [--judge] [--generate-qa]` | Opens the keyboard-first **`KnowledgeTuneModal`** (defaults to `FAST_RETRIEVAL`; `--deep` selects `DEEP_PIPELINE`; `--judge` enables LLM Judge; `--generate-qa` synthesizes eval cases if empty) |
| `/kb distill [--last N] [--dataset <id>]` | Previews knowledge distillation over the current session (or last `N` exchanges) and opens **`KnowledgeDistillModal`** |
| `/kb mcp [--copy http\|stdio\|claude\|codex\|cursor]` | Opens **`KnowledgeMcpModal`** or copies the target client config straight to the system clipboard |
| `/kb help` | Prints the `/kb` command cheat line |

### 6.2 Keyboard Controls & `#dataset` Mention Popup

- **Composer `#dataset` popup (`KnowledgeMentionPopup`)**: typing `#` opens live dataset completion (strictly ignores `# ` / `## ` Markdown headings so prose never misfires); navigate with `↑` / `↓`, mount with `Tab` / `Enter`, dismiss with `Esc`.
- **`KnowledgeTuneModal`**: press `Esc` while running to cancel server-side; once finished, browse ranked variants with `↑`/`↓` or `j`/`k`, press `a` to apply, and confirm shadow reindex with `y`/`Enter` (or `n`/`Esc`).
- **`KnowledgeDistillModal`**: navigate candidates with `↑`/`↓` or `j`/`k`, toggle selection with `Space` (with `NEW` / `DUPLICATE` / `CONFLICT (OFFICIAL_DOC)` badges), edit title/answer inline (`Tab` switches field), and commit selected cards.
- **`KnowledgeMcpModal`**: switch targets (`Claude Code` / `Codex` / `Cursor` / `HTTP JSON` / `Stdio JSON`) using `1`–`5` or `←`/`→`/`Tab`, press `c` or `Enter` to copy, and `Esc`/`q` to close.

---

## 7. Further Reading

- [Local Persistent Stores, Pipeline Profiles, and RAG 2.0 Optimization Core](/docs/capabilities/rag/local-persistent-stores-and-profiles) — Pure Java 8 on-disk formats, atomic shadow rebuilds, and the `ai4j-rag` engine underneath Studio Knowledge Base
- [Desktop Workbench, DockKit, and GUI Slot Bricks](/docs/products/coding-agent/desktop-gui-and-slots) — Desktop 3-column AppFrame, Right DockKit, and Global Command Palette
- [CLI / TUI Usage Guide](/docs/products/coding-agent/cli-and-tui) — OpenTUI terminal workbench, keybindings, and modal navigation
- [MCP and ACP](/docs/products/coding-agent/mcp-and-acp) — Architectural boundary between MCP tool surfaces and ACP session protocols
