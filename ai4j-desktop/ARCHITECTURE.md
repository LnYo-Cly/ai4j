# AI4J Studio Desktop (`ai4j-desktop`) Architecture Map

> **Agent-First Guide**: Read this 1-page map before editing `ai4j-desktop/`. Every new module MUST stay **`<= 600` lines**, respect unidirectional layering, and pass `npm run guard` (`node ../scripts/check-code-health.mjs`).

## Directory Ownership

| Path | Responsibility | Layering Rule |
|---|---|---|
| `src/types.ts` | Canonical DTOs & view models shared with `ai4j-cli` HTTP/SSE daemon | Pure types only |
| `src/api/client.ts` | `DesktopDaemonClient` REST + SSE transport + Tauri sidecar health gate | May import `@/types`, `@/lib`; **MUST NOT** import `@/components` or `@/App` |
| `src/lib/` | Pure stateless domain logic (`trajectoryHydrator.ts`, `demoData.ts`, `utils.ts`) | **MUST NOT** import `@/components` or `@/App` |
| `src/components/ui/` | Reusable atomic Radix/Tailwind primitives (`dialog.tsx`, `resize-handle.tsx`, `button.tsx`, `dropdown-menu.tsx`, etc.) | Zero business logic |
| `src/components/ai/` | AI-specific blocks (`InlineTokenComposer.tsx`, `ComposerParts.tsx`, `AgentBlocks.tsx`, `ConversationMinimap.tsx`, `DeliverableCard.tsx`, `MarkdownRenderer.tsx`, `PierreCodeViewer.tsx`, `OrchestrationCanvas.tsx`) | Stateless or local UI state only |
| `src/components/workbench/` | Composed main-workbench chrome (`WorkbenchHeader.tsx`, `SessionOverviewCard.tsx`, `SidePanelHost.tsx`, `WorkerDetailPane.tsx`, `AgentLoopFoldBlock.tsx`, `AsyncDecisionList.tsx`, `EmptyLandingHero.tsx`, `ComposerInteractionCards.tsx`, `studioMeta.tsx`) | Receives state + callbacks via typed props |
| `src/components/modals/` | Top-level Radix confirmation & workflow modals (`SessionActionModals.tsx`) | Always use `@/components/ui/dialog` for confirmations |
| `src/components/control-plane/` | Harness CEO Control Plane views & tabs | Lazy-loaded under `HarnessView.tsx` |
| `src/components/*.tsx` | Top-level feature panels (`LeftSidebar.tsx`, `TrajectoryView.tsx`, `StatsView.tsx`, `SettingsView.tsx`, `PluginsView.tsx`, `MemoryView.tsx`, `ModelsView.tsx`) | Feature-scoped |
| `src/slots/` | Cordis UI plugin slot registry (`UiSlotRegistry.tsx`) | Dynamic ESM plugin extension points |
| `src/i18n/locales/` | `zh-CN.ts` and `en.ts` locale bundles | Keep keys 1:1 in sync |
| `src-tauri/src/lib.rs` | Tauri v2 native shell, bundled JRE + `ai4j-cli.jar` sidecar, `ready` health gate, `resolve_default_workspace()` | Windows `\\?\` normalized |

## Anti-Corruption Rules (Enforced in CI via `studio-ci.yml`)

1. **File Size Ratchet**:
   - New `.ts` / `.tsx` files MUST be **`<= 600` lines**.
   - Legacy large files (`App.tsx`, `RightDockPanel.tsx`, etc.) are locked in `scripts/code-health-baseline.json` — they may **shrink**, NEVER grow by even 1 line.
   - When adding a new modal, drawer, hook, or sub-panel, create a dedicated file under `src/components/workbench/`, `src/components/modals/`, or `src/hooks/` instead of appending to `App.tsx`.
2. **Unidirectional Layering**:
   - `src/lib/*` and `src/api/*` MUST NOT import from `src/components/*` or `src/App.tsx`.
3. **Interaction Standards**:
   - All destructive confirmations (delete session, remove workspace, disable team, etc.) MUST use `@/components/ui/dialog` (Radix Modal Dialog), never inline menu mutation.
   - All major split panels MUST use `@/components/ui/resize-handle` (`ResizeHandle` + `useResizablePane`) with `PointerCapture` and `localStorage` persistence.
   - Inline composer tokens (Skills `/name`, `@files`, Quotes) live inside `InlineTokenComposer.tsx` with IME composition protection (`compositionstart`/`compositionend`).
4. **Local Verification Before Commit**:
   ```bash
   cd ai4j-desktop
   npm run guard      # Anti-bloat ratchet + layering + secret/path hygiene
   npm run typecheck  # tsc --noEmit
   npm run build      # Vite production bundle
   ```
