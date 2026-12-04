---
sidebar_position: 5
title: Five Presets, Plan Overlay, and Default Tool System
description: Complete guide to the hierarchy of the five presets (standard / harness / ptc / minimal / creator, where harness builds strictly on standard), the KV-cache-stable Plan overlay, native-first web search, and the default tool catalog.
tags: [concept, presets, tools, harness, web-search]
---

# Five Presets, Plan Overlay, and Default Tool System

AI4J CLI / Desktop / TUI use a clear **5-Preset + 1-Overlay** tool assembly model.

---

## 1. Hierarchy of the Five Presets

| Preset | Role | Relationship to `standard` | Exposed Tool Surface |
| :--- | :--- | :--- | :--- |
| **`standard`** (default) | All-purpose daily engineering & research driver | Baseline layer | Full file/Shell tools + background jobs `job_*` + web tools `web_*` + `read_image` + `present` + Git Worktree + `exit_plan_mode` + `goal_manage` + `todo_write` + `ask_user` + `skill` + `subagent` / `subagent_fork` / `list_agents` / `send_message` / `wait_agent` + `runtime_inspect` + `plugin_manager` + plugin/MCP tools |
| **`harness`** | Long-horizon CEO governance & multi-node orchestration | **Strict superset (100% inherits `standard`)** | Retains all `standard` tools and `run_code`, layered with `harness_*` CQRS ledger governance tools, `harness_team_run`, `harness_dispatch_worker`, `harness_dispatch_reviewer`, and the `harness-ceo` protocol |
| **`ptc`** | Programmatic Tool Calling | Bridges all `standard` capabilities | Hides verbose tool schemas from the model, exposing only `run_code` (plus `skill`/`ask_user`/`todo_write`/`exit_plan_mode`/`present`) so scripts can batch-invoke all tools via `tools.call(...)` / `tools.call_many(...)` |
| **`minimal`** | Minimal low-overhead mode | Minimal subset | Strictly exposes only **2 atomic tools**: `bash` + `read_image` |
| **`creator`** | Cordis self-extending metaprogramming | **Strict superset (inherits `standard`)** | All `standard` tools + `plugin_create_and_load` (author, compile, and hot-load Java tools, TUI Slots, GUI ESM Slots, Skills, and slash commands live) |

---

## 2. Plan Overlay (KV Prefix Cache Stable Design)

**Plan is not a separate preset mode**; it is a boolean overlay toggled on top of `standard` / `harness` / `ptc` / `creator` (`/plan` and `/plan off`):

- **Unchanged tool-list schema**: Toggling Plan does not invalidate the tool definition prefix, preserving high KV cache hit rates.
- **Read-only guard + review gate**: While active, tool decorators automatically block destructive write operations and shell mutations, guiding the model to finish investigation first and submit a Markdown plan via `exit_plan_mode(summary, plan)`; once approved by the user, the Plan overlay automatically exits into execution.

---

## 3. Default Tool Catalog and Runtime Safeguards

### Asynchronous Background Jobs
- `bash(run_in_background=true)` or `job_start(command, cwd)`: Immediately returns a `jobId` while continuously capturing stdout/stderr in the background.
- `job_list` / `job_output(jobId, offset, limit, wait)` / `job_kill(jobId)`: Supports incremental output reads, short waits, and termination.
- **Automatic completion notification**: When a background process exits, an event is appended to the Trajectory and `<background_job_updates>` is injected automatically at the start of the next turn.

### Web Tools: Native-First + Configurable External Providers
Configured in **Settings Center → Web & Search Providers** (`~/.ai4j/settings.json`):
- **Native-first strategy (`searchMode: auto`)**:
  - OpenAI `Responses` protocol automatically injects native `web_search_preview`;
  - Anthropic `Messages` protocol automatically injects native server tool `web_search_20250305`;
  - Google `Gemini` protocol automatically enables native `googleSearch` grounding;
  - OpenAI-compatible gateways / Chat Completions automatically fall back to client-side `web_search` to avoid incompatible gateway errors.
- **Configurable client search providers (`searchProvider`)**: Supports `tavily` (`TAVILY_API_KEY`), `searxng` (`SEARXNG_URL`), `brave` (`BRAVE_API_KEY`), `duckduckgo` (zero-key fallback), and `custom` JSON endpoints.
- **Configurable web fetch providers (`fetchProvider`)**: Supports `builtin` (direct HTTP + readable HTML extraction), `jina` (`https://r.jina.ai/<url>` Markdown extraction), and `tavily` (`/extract`).

### Context Protection: `ToolResultPruner`
Whenever any tool output exceeds the threshold (default `8192` chars), the pruner keeps the first `4096` chars and the last `1024` chars, spills the complete raw output to `<workspace>/.ai4j/spill/<callId>.txt`, and includes the file path in the truncation notice for on-demand `read_file`.

### Multimodal, Deliverables, and Git Isolation
- `read_image(path)`: Reads a local image and attaches an `input_image` block directly into the active vision model context.
- `present(title, path, kind, summary, content)`: Produces a structured deliverable card pinned in the Right DockKit "Preview" panel.
- `enter_worktree(name, branch)` / `exit_worktree(path)`: Quickly creates and cleans up isolated Git Worktrees under `.worktrees/<name>`.

### Strict Separation of Three Multi-Agent Types + Pluggable Runtimes
- **SubAgent** (`subagent` / `subagent_fork` / `list_agents` / `send_message` / `wait_agent`): Available in both `standard` and `harness`; lightweight isolated or parent-context-forked execution without holding a Task lease.
- **Team / Squad** (`harness_team_run`): Multi-role collaborative discussion with Leader turn budgets and consensus synthesis.
- **Dispatched Worker & Reviewer** (`harness_dispatch_worker` / `harness_dispatch_reviewer`): Bound to durable Harness Task leases, Evidence, and delivery receipts, dispatchable across **`ai4j-sdk` (built-in default)**, **`acp` (external CLIs such as OpenCode / Claude Code / Codex)**, or **`a2a` (remote Agent2Agent HTTP services)**.
