---
sidebar_position: 4
title: "Desktop Workbench, DockKit, and GUI Slot Bricks"
description: "Complete guide to the AI4J Desktop three-column AppFrame (left nav / center stream / right DockKit), Global Command Palette, Chat UX, Owner Governance views, unified Settings Center, 3-layer Composer stack, and how plugins dynamically extend or override GUI and TUI surfaces."
tags: [concept, desktop, gui, plugins, slots]
---

# Desktop Workbench, DockKit, and GUI Slot Bricks

`ai4j-desktop` and `ai4j-tui` share the same single-JVM, multi-workspace daemon (`ai4j-cli serve` / `ai4j-cli desktop`). Inspired by minimalist restraint and an **"Everything is a Plugin"** modular philosophy, the desktop app is built around a **three-column AppFrame** and a **5-primitive UI Slot Engine**.

---

## 1. Three-Column AppFrame Architecture

| Region | Responsibilities & Interaction | Design Principle |
| :--- | :--- | :--- |
| **Left Sidebar** | Brand bar, `+ New Session`, top-level navigation (`Chat` / `Harness Control` / `Plugins` / `Models` + plugin-registered entries), workspace & session tree (collapsed to 5 items by default with expand toggle), pinned `Settings`, and theme toggle. | Global governance surfaces sit as peers to Chat — never pile heavy forms into the conversation header. |
| **Center Core** | Lightweight status header (active preset + agent/background-job counters + Markdown export + `Ctrl K` keycap trigger + Right Dock toggle), view tabs (`Chat` / `Trajectory` / `Stats` + plugin views), left minimalist `ConversationMinimap`, centered reading stream, and floating bottom Composer card. | Collapsible execution details keep reading low-noise; Trajectory offers a **5-lane timeline** (Input / Context / Cyan Thinking / Purple Reply / Tools), TTFT, `Request #N`, and Forked-Prefix `compact-checkpoint` inspection. |
| **Right DockKit** | Resizable per-session dock with built-in `Files` (workspace tree + Modified Files review checklist), `Preview` (live Web `http://127.0.0.1:PORT` & workspace `.html` / `da report` offline report preview + source / Diff / `exit_plan_mode` plan / `present` delivery cards), `Tasks` (narrow-dock-adaptive `<GroupedTable />` grouped async shell logs & stop), `Agents` (`MultiAgentDrawer` read-only observation: separated `SubAgent / Team / Worker` categories, status filters, search, and `Follow up in chat`), plus **all plugin-registered custom tabs**. | Inspect files, review plans, preview live local apps or reports, and monitor background jobs or agent fleets without interrupting the main conversation flow; both Dock tab strip and body feature pure-CSS `scroll-fade` edge masks. |

### 1.1 Pure 3-Column Governed ADE & Multi-Pane Workbench (`PaneManager`)

Inside the three-column AppFrame, the center region is powered by **`PaneManager`**, supporting tabbed and side-by-side split viewing (`SplitPaneLayout`, default split ratio `0.56`, clamped to `0.32`–`0.72` and persisted in `localStorage`) for a pure three-column Governed ADE workflow:

- **Per-Pane Isolation (`IsolatedPaneHost`)**: Each non-chat pane subscribes exclusively to its own `paneId` slice in `PaneStore` via `usePaneState(store, pane.id)`, so high-frequency streaming updates in one pane never trigger re-renders in sibling panes.
- **Lazy-Loaded Governed ADE Panes**: Heavy non-first-paint ADE surfaces are code-split with `React.lazy` and loaded on demand:
  - **Deliverable Pack (`DeliverablePackPane`)**: Inspect deliverables with zero-script static HTML preview (`sandbox=""`), export standalone offline HTML, issue/inspect `DeliveryCertificateRecord` artifacts, and run pure-offline audit verification (`POST /harness/audit/verify`).
  - **DocSync & Conflicts (`DocSyncConflictPane`)**: Drive bidirectional Markdown sync (`Materialize` / `Sync` / `Dry run`), detect `.git/index.lock` pause states, resolve 3-way `Base / Local / Center` conflicts (`resolve` / `discard_local` / `overwrite_center`), and export or import the sanitized open-source public ledger (`.harness-public/`).
  - **Fleet Topology (`FleetTopologyPane`)**: Visualize live nodes and runtime instance slot utilization (`acp` / `ai4j-sdk` / `a2a`), 4-facet delivery receipts (`Accepted` / `Durable` / `Projected` / `Verified`), and one-screen instance registration plus pairing-token generation.
  - **24/7 Duty Governance (`DutyGovernancePane`)**: Monitor daily runs/tokens/cost and quiet-hours status, trigger the one-click global emergency pause/resume switch, reset per-schedule circuit breakers, update daily caps, revoke active `DelegatedExecutionToken` entries, and inspect embedded SQLite storage health.

---

## 2. Global Command Palette, Shortcuts, and Chat UX

### Global Command Palette (`Ctrl/⌘ + K`)

Press `Ctrl/⌘ + K` from any view to launch instant fuzzy search across the entire desktop workbench:

- **Quick Actions**: New Chat, `/compact`, `/undo`, **Open Live Preview** (equivalent to `/preview`), Export Markdown, Theme toggle, Left Sidebar toggle, Right Dock toggle (`Ctrl/⌘ + B`), and Keyboard Shortcuts modal.
- **Page Navigation**: Jump directly to `Chat`, `Trajectory`, `Stats`, `Harness Control`, `Plugins`, `Models`, or `Settings`.
- **Mode Presets**: Switch directly among the five preset modes — **`Standard` / `Harness` / `PTC` / `Minimal` / `Creator`** (`/plan` is **not** a separate mode; it is a lightweight KV-cache-stable slash overlay).
- **Recent Sessions**: Fuzzy-find and switch back to any recent session across workspaces.

### Keyboard Shortcuts Cheat-Sheet & Stream Abort

- **`Ctrl/⌘ + /` or `?`** (outside text inputs): Opens the **Keyboard Shortcuts Cheat-Sheet** modal without cluttering the conversation transcript.
- **Double-`Esc`**: Press `Esc` twice while streaming or running a long tool call to cleanly abort the active turn (preventing accidental single-key aborts).
- **`Ctrl/⌘ + B`**: Toggle the Right DockKit panel.

### High-Frequency Chat UX

- **Smart Auto-Scroll**: Follows streaming output automatically; scrolling upward pauses auto-scroll and reveals a floating **`↓ Back to bottom`** pill so you can jump back and resume following at any time.
- **Per-Message Hover Actions**:
  - **User messages**: 1-click **Copy** and **Edit & Resend**.
  - **Assistant messages**: 1-click **Copy Markdown** and **Regenerate**.
- **Composer History & Autocomplete**: Press **`↑` / `↓`** to browse prompt history, type **`/`** for slash-command autocomplete, and type **`@`** for workspace file mention autocomplete.
- **1-Click Export to Markdown**: Run **`/export`**, click the header **Export** button, or trigger it from `Ctrl/⌘ + K` to export the full conversation as a clean `.md` file.
- **Modern AI Typography & UI Primitives**:
  - **Inline Citation & Sources**: Renders inline citation pills (`[1]`, `[1, 2]`) with hover preview cards plus a collapsible turn-bottom `Sources (N)` drawer;
  - **Shimmer / Scroll-Fade / Kbd / Marker**: Low-noise `Shimmer` streaming sweep for active thinking/tools/compaction, pure-CSS `mask-image` scroll edge fades, tactile `<Kbd>` keycaps across the UI, and `<Marker>` highlights (Markdown `==highlight==` plus live search match highlighting in Command Palette & Sidebar);
  - **Enhanced Markdown Tables**: Rounded card styling with a hover-revealed top-right `⋮` **Table options** menu supporting 1-click **Copy as Markdown**, **Copy as CSV**, and **Full-Width Lightbox**.
- **Hard-Reload Draft & Scroll Restoration (`WorkbenchPersistenceStore`)**: Persists unsent drafts (`ai4j:workbench:drafts:v1`, up to 80 scopes, 120,000 chars per draft) and reading scroll positions (`ai4j:workbench:scroll:v1`, mirrored to both `localStorage` and `sessionStorage`) keyed by `workspacePath::sessionId`, automatically restoring your draft and non-bottom reading position across hard reloads and session switches.
- **Chat Turn Virtualization (`chatVirtualization`)**: Automatically switches to windowed rendering once a session exceeds `40` turns (`VIRTUALIZATION_TURN_THRESHOLD`, `640px` overscan, keeping at least the trailing `14` turns mounted when pinned at bottom) to prevent DOM bloat while remaining synced with `ConversationMinimap` offset jumps.

---

## 3. 3-Layer Composer Stack & Plan / Queue / Steer

Three contextual bars stack above the Composer card on demand (zero height when empty):

1. **Todo Strip**: Live table of `todo_write` checklist progress for the current session.
2. **Active Goal Strip**: Long-horizon goal anchor with inline edit, pause/resume, and clear controls.
3. **Queued Prompts Strip**: When submitting input while a turn is running, choose between **Queue** (runs sequentially after the current turn finishes) and **Steer** (mid-turn course correction).

**Plan Overlay (not a separate preset mode)**:
- Toggle via `/plan`, `/plan <task>`, or the bottom-left `+` Composer menu; takes zero toolbar space when inactive.
- While active, a blue **`Plan ×`** pill appears next to the preset selector and the Composer placeholder updates; click the pill or run `/plan off` to exit.
- When the model calls `exit_plan_mode(plan=...)`, the complete Markdown plan **automatically opens in the Right DockKit "Preview" tab** with an approval bar to **Approve & Execute** or **Continue Planning (with feedback)**.

### Direct Chat vs 1-Step Governed Work

The Composer provides **`ExecutionModeToggle`** to switch between two execution paths:

- **Direct (`direct`)**: Sends the prompt straight to the active chat/ACP runtime with zero extra confirmation steps — ideal for quick Q&A, exploration, and small edits.
- **Governed Work (`governed`)**: Built for auditable long-horizon delivery with strictly **at most 1 confirmation step** (`GovernedContractConfirmBar`) — the first submit stages the draft into a compact frozen-contract bar showing the goal and scope (editing the draft re-stages automatically), and clicking **Confirm & start** (or submitting a second time) starts the governed Work immediately without manual ticket forms.

---

## 4. Secondary View & Owner Governance Upgrades

Each secondary desktop view is tailored for long-horizon engineering workflows and strict Owner Governance:

| View | Key Capabilities & Recent Upgrades |
| :--- | :--- |
| **`HarnessView` (Multi-Workspace Scope + `<GroupedTable />`)** | Built strictly around **Read-Only Audit + Owner Governance**: a top **Project Scope Switcher** explicitly separates workspace-scoped ledgers from the lightweight default workspace and lets you switch projects in place, while marking **`Execution Resources · Global`** as shared across projects; the left task ledger uses a Linear-style collapsible **`<GroupedTable />`** (`In Review → Blocked → Active → Waiting → Planned → Done`); a top **Owner Action Inbox** aggregates pending reviews/decisions/escalations alongside a 5-stage lifecycle rail (`Plan → Execute → Submit → Review → Complete`). **No manual ticket-creation forms**. |
| **`ModelsView` (`<DataGrid />` Comparison Table)** | Uses an Attio-style **`<DataGrid />`** (pinned `Model ID` column, capability pills, context window, and sticky footer summary) with keyword + capability filter chips (`All / Reasoning / Multimodal / ≥128K`), synced live with gateway `/v1/models` metadata and dynamic reasoning levels. |
| **`PluginsView`** | Real-time search across **Installed Plugins**, **Marketplace**, and **MCP Servers** with instant enable/disable controls; includes an **MCP quick preset pill (`da mcp` / `do-anything`)** for one-click MCP server setup. |
| **`SettingsView`** | Cross-section search, **`Enter` instant save**, and workspace-safe fresh field binding (re-binds cleanly on workspace switches to prevent cross-workspace stale overwrites). |
| **`MultiAgentDrawer` (Read-Only Observation)** | Aligned with `HarnessView` Owner Governance as a pure read-only observation drawer: **3 separated categories** (`SubAgent` / `Team` / `Worker`), status filters (`All` / `Running` / `Completed` / `Failed`), keyword search, expandable execution details, and 1-click **`Follow up in chat`** (**no manual worker-dispatch forms** — orchestration and dispatch remain Agent-driven). |
| **`RightDockPanel` (`Preview` Tab)** | Live Web (`http://127.0.0.1:PORT`) and workspace `.html` preview (including `da report` offline HTML reports) with viewport width presets (`Auto` / `1280` / `860` / `390`), reload, and open-in-new-window controls; `.html` deliverables support 1-click **`Open in Preview`**, and you can launch it anytime via **`/preview`** or **`Ctrl/⌘ + K` → `Open Live Preview`**. |
| **`RightDockPanel` (Modified Files & Jobs)** | Interactive **Reviewed (`✓`)** checklist per changed file, aggregate **`+added / -removed`** line summary, and 1-click **Copy Path**; background jobs render in a narrow-dock-adaptive **`<GroupedTable />`** (`Running / Failed / Completed`). |
| **`StatsView` (8-Dim Budget + `<DataGrid />` Watermarks)** | Visual **Context Window progress bar** and 8-dimension context breakdown; multi-session watermarks use an Attio-style **`<DataGrid />`** (pinned column, live search highlight, workspace/model tags, and sticky footer token/average aggregation) with 1-click **`/compact`** and **Jump to Trajectory**. |
| **`TrajectoryView` (5-Lane Inspector)** | **5-lane timeline** (`Input / Context / Cyan Thinking / Purple Reply / Tools`) with tight focus highlight, **`↑` / `↓`** keyboard navigation, and 1-click **Copy Raw JSON**. |

> **First-Paint Bundle Budget**: Desktop builds combine **Vite vendor chunk splitting** with `React.lazy` code-splitting for non-first-paint views and ADE panes, and CI (`studio-ci.yml`) enforces a hard entry-chunk budget on `dist/assets/index-*.js` of **`<= 680 kB` raw / `<= 210 kB` gzip** to keep cold starts fast and cache hit rates high.

---

## 5. Unified Settings Center (Schema-Driven + `whileServed` Plugin Config)

Click **Settings** in the lower-left sidebar (or run `/settings` / search in `Ctrl/⌘ + K`) to open the Settings Center backed by `RuntimeSettingsStore` (`~/.ai4j/settings.json`) with monotonic `revision` concurrency control:

- **General & UI**: Theme, execution-detail density (`concise` / `standard` / `detailed` / `expanded`), reading-column width ratio, and default Right Dock state.
- **Agent & Context**: Default preset, `ToolResultPruner` auto-pruning threshold (defaults to keeping head `4096` + tail `1024` chars when over `8192` chars and spilling full output to `.ai4j/spill/`), and auto-compact thresholds.
- **Harness Governance & Closeout**: 1-click toggle between `standard` (default, no mandatory human signature) and `strict` (content-pinned signature required), plus automatic dispatch of an independent `closeout-reviewer`.
- **Web Search & Fetch Providers**: Native-first strategy (`auto` / `native` / `client` / `off`), client search engines (`tavily` / `searxng` / `brave` / `duckduckgo` / `custom`), and web fetchers (`builtin` / `jina` / `tavily`).
- **Dynamic Plugin Settings Pages**: Any enabled plugin declaring `settingsSchema` in `ai4j-plugin.json` automatically gets a settings section on the left; disabling or uninstalling the plugin removes it cleanly.

---

## 6. Extending or Overriding the GUI Like Bricks (`UiSlotRegistry`)

`ai4j-desktop` embeds `UiSlotRegistry` with **5 slot primitives** and plugin-scoped ownership (disabling or uninstalling a plugin automatically cleans up all slots with zero residue):

| Slot Primitive | Semantics | Typical Slot IDs |
| :--- | :--- | :--- |
| `registerSingle` | Priority override (can replace a host component) | `sidebar.brand`, `composer.main` |
| `registerList` | Ordered collection sorted by `order` | `composer.dock`, `sidebar.nav`, `settings.section` |
| `registerKeyed` | Key-routed panel/renderer registry | `rightbar.tab`, `main.panel`, `conversation.view`, `chat.toolRenderer` |
| `registerChain` | First-match priority chain | `composer.placeholder`, `shell.notice` |
| `registerHoc` | Wraps and enhances an existing host component | `sidebar.newSession`, `chat.messageFrame` |

### Two Low-Friction Extension Paths

1. **Declarative `guiSlots` (zero frontend build)**: Declare `runtime.guiSlots` and `runtime.settingsSchema` directly inside `~/.ai4j/plugins/<id>/ai4j-plugin.json`.
2. **Dynamic ESM Bundle (`ui/gui-plugin.js`)**: Served safely by the daemon via `/api/plugins/<id>/assets/*` and hot-loaded by the desktop app via `export default function register(ctx)`, returning declarative UI blocks (`pill` / `cards` / `list` / `markdown`):

```js
export default function register(ctx) {
  ctx.slots.registerList('composer.dock', {
    id: 'my-metric-pill',
    order: 50,
    render: ({ stats }) => ({
      kind: 'pill',
      text: `KV Hit ${stats?.cacheHitPercent ?? 0}%`,
    }),
  });

  ctx.slots.registerKeyed('rightbar.tab', 'my-custom-tab', {
    title: 'Custom Panel',
    order: 60,
    render: ({ session }) => ({
      kind: 'cards',
      heading: 'Plugin Custom Right Dock Panel',
      items: [{ label: 'Workspace', value: session?.workspaceName || '-' }],
    }),
  });
}
```

The built-in `workspace-metrics-widget` marketplace plugin ships with a TUI TSX Slot, Desktop `ui/gui-plugin.js`, and `settingsSchema` together for instant hot-plug testing; in **Creator mode**, you can also ask the AI to generate and hot-load Java tools, TUI slots, and GUI slots in one go via `plugin_create_and_load`.

---

## 7. Desktop Security Model & Plugin Supply-Chain Guardrails

AI4J Studio Desktop enforces defense-in-depth, fail-closed security boundaries across the native shell, local daemon transport, sandboxed UI surfaces, and backend plugin installation:

| Security Layer | Enforcement Mechanism | Threat Mitigated |
| :--- | :--- | :--- |
| **Tauri Shell Lockdown** | `src-tauri/tauri.conf.json` enforces `"withGlobalTauri": false` alongside a strict CSP (`script-src 'self'`, `object-src 'none'`, `base-uri 'self'`). | Blocks arbitrary page scripts from reaching native Tauri IPC through global `window.__TAURI__`. |
| **Token & Cookie Isolation** | **Web-hosted mode** uses a same-origin **`HttpOnly`** session cookie (`ai4j_session`, 24h default TTL) with `credentials: "include"`; **Tauri native mode** retrieves the session token over IPC (`get_daemon_session_token`) and stores it exclusively in a module-private **`WeakMap<DesktopDaemonClient, ClientSecretSlot>`**, never on `window` or public fields. | Prevents XSS or untrusted UI code from exfiltrating long-lived daemon bearer tokens. |
| **Short-Lived Scoped Tickets** | **SSE streams** request a 15–30s (default 20s) **single-use** ticket (`ai4j_sse_*`, stored server-side by SHA-256 hash and bound to `DaemonAuthContext`) from `POST /events/ticket` for `GET /event?ticket=...`; **sandboxed plugin assets** request a short-lived (default 60s, max 120s), single-plugin read-only **`assetTicket`** (`ai4j_pat_*`) from `POST /plugins/<pluginId>/asset-ticket`, valid strictly for `GET /plugins/<pluginId>/assets/*`. | Eliminates long-lived tokens in URLs; `assetTicket` is rejected on `/api/*`, `/rpc`, `/harness/*`, `/event`, and any other plugin's assets. |
| **Sandboxed Iframe Isolation** | Third-party plugin views (`SandboxPluginFrame`) run inside `<iframe sandbox="allow-scripts" referrerPolicy="no-referrer">` **without `allow-same-origin`** (opaque `null` origin), communicating strictly through the allowlisted `ai4j.plugin.sandbox.v1` `postMessage` bridge (`theme.read`, `session.read`, `ui.notify`, `ui.resize`, `shortcut.forward`, `plugin.action`) while explicitly forbidding `tauri.*`, `host.token`, `shell.exec`, and `fs.*`. Static HTML previews in `DeliverablePackPane` use zero-script `sandbox=""`. | Prevents plugins or rendered HTML artifacts from accessing host DOM, cookies, storage, or privileged APIs. |
| **Plugin Supply-Chain Guard (`PluginSupplyChainGuard`)** | Enforces **`https://`** for remote plugins and registries (blocking plaintext `http://`, nested `jar:`, and HTTPS→HTTP redirect downgrades); requires **SHA-256** verification on download and prior to `URLClassLoader` loading; records declared permissions (`jvm.classload`, `process.exec`, etc.) and gates third-party Java/script plugins on explicit **`trustConfirmed=true`**. | Blocks transport downgrade, tampered binaries, and unconfirmed third-party code execution. |

---

## 8. Related Capabilities

- [AI4J Studio Knowledge Base (V1–V3)](/docs/products/coding-agent/knowledge-base) — Desktop zero-friction drag-and-drop & composer drop routing, Knowledge Wiki workbench & guarded Obsidian mirror, plain-language mode badges & 1-click semantic upgrade, Pipeline X-Ray Inspector, `#dataset` Composer mount, `[S1]` Right Dock citation jump-to-source, 1-click Health Check Auto-Tune, Session Distill with `mergeToWiki`, and 7-tool Read-Only MCP setup modal.
