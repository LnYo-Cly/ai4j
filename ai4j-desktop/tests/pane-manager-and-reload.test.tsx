import { afterEach, beforeEach, describe, expect, test } from "bun:test"
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { readWindowBootstrap } from "../src/api/http"
import { HarnessLedgerTab } from "../src/components/control-plane/HarnessGovernanceTabs"
import type { HarnessSubViewContext } from "../src/components/control-plane/harnessShared"
import { LeftSidebar, type LeftSidebarProps } from "../src/components/LeftSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import i18n from "../src/i18n"
import { icebergEn, icebergZh } from "../src/i18n/locales/viewsIceberg"
import { computeVirtualTurnWindow, VIRTUALIZATION_TURN_THRESHOLD } from "../src/lib/chatVirtualization"
import { hydrateTurnsFromTrajectory } from "../src/lib/trajectoryHydrator"
import {
  buildWorkbenchScopeKey,
  WORKBENCH_DRAFTS_STORAGE_KEY,
  WORKBENCH_SCROLL_STORAGE_KEY,
  WorkbenchPersistenceStore,
  type PersistenceStorageLike,
} from "../src/lib/workbenchPersistence"
import { IsolatedPaneHost, PaneManager } from "../src/panes/PaneManager"
import { resolveNavPaneDescriptor } from "../src/panes/paneNavigation"
import { createPaneStore } from "../src/panes/paneStore"
import {
  DEFAULT_SPLIT_RATIO,
  isPrimaryNavPane,
  MAX_SPLIT_RATIO,
  MIN_SPLIT_RATIO,
  PANE_LAYOUT_STORAGE_KEY,
  PRIMARY_CHAT_PANE_ID,
} from "../src/panes/paneTypes"
import type { ChatTurn, TrajectoryEntry } from "../src/types"

const DESKTOP_ROOT = resolve(import.meta.dir, "..")
const SRC_ROOT = resolve(DESKTOP_ROOT, "src")
const DIST_ROOT = resolve(DESKTOP_ROOT, "dist")

function createMemoryStorage(): PersistenceStorageLike & { dump: () => Record<string, string> } {
  const map = new Map<string, string>()
  return {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => { map.set(k, v) },
    removeItem: (k: string) => { map.delete(k) },
    dump: () => Object.fromEntries(map.entries()),
  }
}

function makeTurns(count: number, opts?: { lastStreaming?: boolean }): ChatTurn[] {
  return Array.from({ length: count }, (_, idx) => ({
    id: `turn-${idx}`,
    role: idx % 2 === 0 ? "user" : "assistant",
    text: `Turn #${idx} content covering query plan analysis and verification.`,
    streaming: Boolean(opts?.lastStreaming && idx === count - 1),
    timestamp: "10:00",
  }))
}

function makeSidebarProps(overrides: Partial<LeftSidebarProps> = {}): LeftSidebarProps {
  return {
    open: true,
    onToggleOpen: () => {},
    brandSlot: <span>AI4J Studio</span>,
    brandMarkOnly: <span>A</span>,
    navPage: "workbench",
    workbenchTab: "chat",
    onSelectNav: () => {},
    onOpenCommandPalette: () => {},
    pluginMainPanels: [],
    enabledPluginCount: 0,
    harnessAlertCount: 2,
    needsYouCount: 3,
    onOpenNeedsYou: () => {},
    knowledgeDirtyCount: 0,
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    workspaces: [
      {
        workspace: "/ws/ai4j-sdk",
        workspaceName: "ai4j-sdk",
        mode: "standard",
        busy: false,
        configured: true,
        provider: "openai",
        protocol: "chat",
        model: "gpt-5",
        contextTokens: 0,
        contextLimit: 128000,
        modifiedFiles: [],
        mcpServers: [],
        pendingApprovals: [],
      },
    ],
    sessions: [
      { sessionId: "sess-1", summary: "Fix reload scroll restore", updatedAt: Date.now() - 30_000 },
    ],
    activeSessionId: "sess-1",
    activeSessionBusy: false,
    activePendingApprovalCount: 0,
    activePendingQuestionCount: 0,
    connected: true,
    theme: "light",
    onToggleTheme: () => {},
    onNewSession: () => {},
    onRefresh: () => {},
    onSwitchWorkspace: () => {},
    onOpenCreateWorkspace: () => {},
    onRemoveWorkspace: async () => {},
    onResumeSession: () => {},
    onRenameSession: async () => {},
    onPinSession: async () => {},
    onArchiveSession: async () => {},
    onAutoTitleSession: async () => {},
    onDeleteSession: async () => {},
    onCopySessionId: () => {},
    ...overrides,
  }
}

describe("W3 PaneManager, Per-Pane Isolation, Reload Persistence, Virtualization & Bundle Diet", () => {
  let prevLang = "zh-CN"
  beforeEach(() => { prevLang = i18n.language || "zh-CN" })
  afterEach(async () => { await i18n.changeLanguage(prevLang) })

  test("PaneStore keeps primary nav panes full-stage without tab piling, supports contextual split panes, ratio clamping, workspace reset, and v0.8.89 upgrade sanitization", () => {
    const store = createPaneStore("Chat")
    expect(store.getLayoutSnapshot().tabs).toHaveLength(1)
    expect(store.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(store.getLayoutSnapshot().splitPaneId).toBeNull()

    // Primary chat pane is pinned and cannot be closed
    store.closePane(PRIMARY_CHAT_PANE_ID)
    expect(store.getLayoutSnapshot().tabs).toHaveLength(1)

    // Primary nav panes ALWAYS open full-stage (never split) and replace previous primary nav panes without piling up
    store.openPane({ id: "needs-you", kind: "needs-you", title: "Needs You", workspacePath: "/ws/a" }, { split: true })
    let snap = store.getLayoutSnapshot()
    expect(snap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "needs-you"])
    expect(snap.activePaneId).toBe("needs-you")
    expect(snap.splitPaneId).toBeNull()

    store.openPane({ id: "knowledge", kind: "knowledge", title: "Knowledge", workspacePath: "/ws/a" }, { split: true })
    snap = store.getLayoutSnapshot()
    expect(snap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "knowledge"])
    expect(snap.activePaneId).toBe("knowledge")
    expect(snap.splitPaneId).toBeNull()

    store.openPane({ id: "fleet", kind: "fleet", title: "Control Plane", workspacePath: "/ws/a" }, { split: true })
    snap = store.getLayoutSnapshot()
    expect(snap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "fleet"])
    expect(snap.activePaneId).toBe("fleet")
    expect(snap.splitPaneId).toBeNull()

    // toggleSplitPane / expandSplitToFull never split a primary nav pane
    store.toggleSplitPane("fleet")
    expect(store.getLayoutSnapshot().splitPaneId).toBeNull()
    expect(store.getLayoutSnapshot().activePaneId).toBe("fleet")
    store.toggleSplitPane()
    expect(store.getLayoutSnapshot().splitPaneId).toBeNull()

    // Returning to Chat via focusPane(PRIMARY_CHAT_PANE_ID) clears primary nav tabs (zero leftover tabbar)
    store.focusPane(PRIMARY_CHAT_PANE_ID)
    snap = store.getLayoutSnapshot()
    expect(snap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID])
    expect(snap.activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(snap.splitPaneId).toBeNull()

    // Open a contextual workspace-scoped diff tab in full focus, then split & expand beside Chat
    store.openPane({ id: "diff:src/App.tsx", kind: "diff", title: "App.tsx", workspacePath: "/ws/a" })
    snap = store.getLayoutSnapshot()
    expect(snap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "diff:src/App.tsx"])
    expect(snap.activePaneId).toBe("diff:src/App.tsx")

    store.toggleSplitPane("diff:src/App.tsx")
    expect(store.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(store.getLayoutSnapshot().splitPaneId).toBe("diff:src/App.tsx")

    store.expandSplitToFull()
    expect(store.getLayoutSnapshot().splitPaneId).toBeNull()
    expect(store.getLayoutSnapshot().activePaneId).toBe("diff:src/App.tsx")

    // Ratio clamping and reset
    store.setSplitRatio(0.05)
    expect(store.getLayoutSnapshot().splitRatio).toBe(MIN_SPLIT_RATIO)
    store.setSplitRatio(0.99)
    expect(store.getLayoutSnapshot().splitRatio).toBe(MAX_SPLIT_RATIO)
    store.resetSplitRatio()
    expect(store.getLayoutSnapshot().splitRatio).toBe(DEFAULT_SPLIT_RATIO)

    // Opening a primary nav pane keeps open contextual tabs intact; switching back to Chat preserves contextual tabs
    store.openPane({ id: "fleet", kind: "fleet", title: "Control Plane", workspacePath: "/ws/a" })
    expect(store.getLayoutSnapshot().tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "diff:src/App.tsx", "fleet"])
    expect(store.getLayoutSnapshot().activePaneId).toBe("fleet")
    expect(store.getLayoutSnapshot().splitPaneId).toBeNull()

    // Switching workspace closes workspace-scoped contextual panes (diff/worker/deliverable/trajectory) while keeping chat + active fleet
    store.openPane({ id: "worker:w1", kind: "worker", title: "Worker 1", workspacePath: "/ws/a" }, { split: true })
    store.openPane({ id: "fleet", kind: "fleet", title: "Control Plane", workspacePath: "/ws/a" })
    store.resetForWorkspace("/ws/b")
    snap = store.getLayoutSnapshot()
    expect(snap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "fleet"])
    expect(snap.splitPaneId).toBeNull()
    expect(snap.activePaneId).toBe("fleet")

    // Closing fleet returns cleanly to single pinned chat tab
    store.closePane("fleet")
    expect(store.getLayoutSnapshot().tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID])

    // Persisted localStorage sanitization: retired "archive" pane + v0.8.89 stale primary nav splitPaneId upgrade path
    const prevWin = (globalThis as { window?: unknown }).window
    try {
      const mem = createMemoryStorage()
      mem.setItem(PANE_LAYOUT_STORAGE_KEY, JSON.stringify({
        tabs: [
          { id: PRIMARY_CHAT_PANE_ID, kind: "chat", title: "Chat", closable: false },
          { id: "archive", kind: "archive", title: "Project Archive", closable: true },
          { id: "sandbox-plugin", kind: "sandbox-plugin", title: "Capabilities", closable: true },
          { id: "knowledge", kind: "knowledge", title: "Knowledge", closable: true },
          { id: "needs-you", kind: "needs-you", title: "Needs You", closable: true },
          { id: "diff:src/App.tsx", kind: "diff", title: "App.tsx", closable: true },
        ],
        activePaneId: PRIMARY_CHAT_PANE_ID,
        splitPaneId: "needs-you",
      }))
      ;(globalThis as { window?: unknown }).window = { localStorage: mem }
      const hydratedStore = createPaneStore("Chat")
      const hydratedSnap = hydratedStore.getLayoutSnapshot()
      expect(hydratedSnap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "diff:src/App.tsx"])
      expect(hydratedSnap.activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
      expect(hydratedSnap.splitPaneId).toBeNull()
      expect(hydratedSnap.tabs.filter(isPrimaryNavPane)).toHaveLength(0)

      // Active primary nav pane in localStorage keeps only that active primary pane and clears splitPaneId
      hydratedStore.hydrateLayout({
        tabs: [
          { id: PRIMARY_CHAT_PANE_ID, kind: "chat", title: "Chat", closable: false },
          { id: "sandbox-plugin", kind: "sandbox-plugin", title: "Capabilities", closable: true },
          { id: "knowledge", kind: "knowledge", title: "Knowledge", closable: true },
          { id: "needs-you", kind: "needs-you", title: "Needs You", closable: true },
        ],
        activePaneId: "knowledge",
        splitPaneId: "needs-you",
      })
      const activePrimarySnap = hydratedStore.getLayoutSnapshot()
      expect(activePrimarySnap.tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "knowledge"])
      expect(activePrimarySnap.activePaneId).toBe("knowledge")
      expect(activePrimarySnap.splitPaneId).toBeNull()

      // Direct runtime openPane with retired "archive" kind is safely ignored
      hydratedStore.openPane({ id: "archive", kind: "archive" as never, title: "Legacy Archive" })
      expect(hydratedStore.getLayoutSnapshot().tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID, "knowledge"])
    } finally {
      if (prevWin === undefined) delete (globalThis as { window?: unknown }).window
      else (globalThis as { window?: unknown }).window = prevWin
    }
  })

  test("per-pane isolated subscriptions: high-frequency deltas in one pane trigger 0 sibling or layout notifications", () => {
    const store = createPaneStore("Chat")
    store.openPane({ id: "worker:alpha", kind: "worker", title: "Worker Alpha", sessionId: "sess-worker-alpha" }, { split: true })
    store.openPane({ id: "diff:main", kind: "diff", title: "main.ts", sessionId: "sess-main" }, { focus: false })

    let layoutNotifies = 0
    let chatNotifies = 0
    let siblingDiffNotifies = 0
    let workerNotifies = 0
    let workerSessionNotifies = 0

    const uLayout = store.subscribeLayout(() => { layoutNotifies += 1 })
    const uChat = store.subscribePane(PRIMARY_CHAT_PANE_ID, () => { chatNotifies += 1 })
    const uDiff = store.subscribePane("diff:main", () => { siblingDiffNotifies += 1 })
    const uWorker = store.subscribePane("worker:alpha", () => { workerNotifies += 1 })
    const uSession = store.subscribeSession("sess-worker-alpha", () => { workerSessionNotifies += 1 })

    for (let i = 0; i < 50; i++) {
      store.publishPaneDelta("worker:alpha", `chunk-${i} `, { sessionId: "sess-worker-alpha", status: "streaming" })
    }

    expect(workerNotifies).toBe(50)
    expect(workerSessionNotifies).toBe(50)
    expect(store.getPanePayload("worker:alpha").revision).toBe(50)
    expect(store.getSessionPayload("sess-worker-alpha")?.revision).toBe(50)

    // Zero leakage to sibling panes or whole-layout subscribers
    expect(siblingDiffNotifies).toBe(0)
    expect(chatNotifies).toBe(0)
    expect(layoutNotifies).toBe(0)
    expect(store.getPanePayload("diff:main").revision).toBe(0)
    expect(store.getPanePayload(PRIMARY_CHAT_PANE_ID).revision).toBe(0)

    uLayout()
    uChat()
    uDiff()
    uWorker()
    uSession()

    // IsolatedPaneHost renders each pane under its own data-pane-revision boundary
    // Case A (2+ secondary tabs in split mode): NO full-width top pane-manager-tabbar; right column owns split-pane-header
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PaneManager
          store={store}
          primaryChatNode={<div data-testid="mock-primary-chat">Primary Chat</div>}
          renderPane={({ pane, payload }) => <div data-testid={`body-${pane.id}`}>{pane.title}:{payload.revision}</div>}
        />
      </I18nextProvider>,
    )
    expect(html).not.toContain('data-testid="pane-manager-tabbar"')
    expect(html).not.toContain('data-testid="pane-toggle-split"')
    expect(html).toContain('data-testid="split-pane-header"')
    expect(html).toContain('data-testid="split-pane-expand-btn"')
    expect(html).toContain('data-testid="split-pane-close-btn"')
    expect(html).toContain('data-testid="split-pane-layout"')
    expect(html).toContain('data-split-active="true"')
    expect(html).toContain('role="separator"')
    expect(html).toContain('data-testid="pane-host-worker:alpha"')
    expect(html).toContain('data-pane-revision="50"')
    // Split group header & controls live strictly inside split-pane-secondary (never above left Chat)
    const secIdx = html.indexOf('data-testid="split-pane-secondary"')
    expect(html.indexOf('data-testid="split-pane-header"')).toBeGreaterThan(secIdx)
    expect(html.indexOf('data-testid="split-pane-expand-btn"')).toBeGreaterThan(secIdx)
    expect(html.indexOf('data-testid="split-pane-close-btn"')).toBeGreaterThan(secIdx)
    // Right split tab strip contains ONLY secondary panes, no chat tab, no blue dot, and no duplicate × on active split tab
    expect(html).not.toContain('data-testid="pane-tab-chat"')
    expect(html).toContain('data-testid="pane-tab-worker:alpha"')
    expect(html).toContain('data-testid="pane-tab-diff:main"')
    expect(html).not.toContain('data-testid="pane-tab-close-worker:alpha"')
    expect(html).toContain('data-testid="pane-tab-close-diff:main"')
    expect(html).not.toContain("bg-[var(--ai4j-accent)]")

    // Case A (single secondary pane in split mode): clean icon + title (no tablist chrome, no duplicate ×)
    store.closePane("diff:main")
    const singleSplitHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PaneManager
          store={store}
          primaryChatNode={<div data-testid="mock-primary-chat">Primary Chat</div>}
          renderPane={({ pane, payload }) => <div data-testid={`body-${pane.id}`}>{pane.title}:{payload.revision}</div>}
        />
      </I18nextProvider>,
    )
    expect(singleSplitHtml).not.toContain('data-testid="pane-manager-tabbar"')
    expect(singleSplitHtml).not.toContain('role="tablist"')
    expect(singleSplitHtml).toContain('data-testid="split-pane-header"')
    expect(singleSplitHtml).toContain('data-testid="pane-tab-worker:alpha"')
    expect(singleSplitHtml).not.toContain('data-testid="pane-tab-close-worker:alpha"')
    expect(singleSplitHtml).toContain('data-testid="split-pane-expand-btn"')
    expect(singleSplitHtml).toContain('data-testid="split-pane-close-btn"')

    // Case B (non-split multi-tab mode): single full-width pane-manager-tabbar with strictly 1 active tab & 1 split toggle button
    store.expandSplitToFull()
    const nonSplitHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PaneManager
          store={store}
          primaryChatNode={<div data-testid="mock-primary-chat">Primary Chat</div>}
          renderPane={({ pane, payload }) => <div data-testid={`body-${pane.id}`}>{pane.title}:{payload.revision}</div>}
        />
      </I18nextProvider>,
    )
    expect(nonSplitHtml).toContain('data-testid="pane-manager-tabbar"')
    expect(nonSplitHtml).toContain('data-testid="pane-toggle-split"')
    expect(nonSplitHtml).toContain('data-testid="pane-tab-chat"')
    expect(nonSplitHtml).toContain('data-testid="pane-tab-worker:alpha"')
    expect(nonSplitHtml).toContain('data-testid="pane-tab-close-worker:alpha"')
    expect(nonSplitHtml).not.toContain('data-testid="split-pane-header"')
    expect(nonSplitHtml).not.toContain('data-testid="split-pane-expand-btn"')
    expect(nonSplitHtml).not.toContain('data-testid="split-pane-close-btn"')
    expect(nonSplitHtml.match(/aria-selected="true"/g) ?? []).toHaveLength(1)
    expect(IsolatedPaneHost).toBeTruthy()
  })

  test("PaneManager auto-hides tab bar when only primary chat is open, retires ProjectArchivePane, and renders HarnessLedgerTab with Decisions, Facts & Relations", async () => {
    const store = createPaneStore("Chat")
    await i18n.changeLanguage("en")
    const singleHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PaneManager
          store={store}
          primaryChatNode={<div>Chat Only</div>}
          renderPane={() => <div>Secondary</div>}
        />
      </I18nextProvider>,
    )
    expect(singleHtml).toContain('data-testid="pane-manager"')
    expect(singleHtml).not.toContain('data-testid="pane-manager-tabbar"')
    expect(singleHtml).toContain('data-split-active="false"')

    // Verify ProjectArchivePane is retired and resolveNavPaneDescriptor covers all consolidated routes
    expect(existsSync(resolve(SRC_ROOT, "panes/ProjectArchivePane.tsx"))).toBe(false)
    const t = i18n.t.bind(i18n)
    expect(resolveNavPaneDescriptor("inbox", undefined, t, "/ws/a")?.kind).toBe("needs-you")
    expect(resolveNavPaneDescriptor("knowledge", undefined, t, "/ws/a")?.kind).toBe("knowledge")
    expect(resolveNavPaneDescriptor("harness", undefined, t, "/ws/a")?.kind).toBe("fleet")
    expect(resolveNavPaneDescriptor("memory", undefined, t, "/ws/a")?.kind).toBe("memory")
    expect(resolveNavPaneDescriptor("workbench", "trajectory", t, "/ws/a")?.kind).toBe("trajectory")
    expect(resolveNavPaneDescriptor("plugin:demo", undefined, t, "/ws/a")?.kind).toBe("sandbox-plugin")

    // Verify HarnessLedgerTab consolidates Decisions, Facts, and Relations inside HarnessView cleanly
    const ledgerCtx = {
      client: {} as never,
      overview: {
        works: [{ workId: "w-1", title: "Checkout Perf", status: "ACTIVE" }],
        tasks: [
          { taskId: "t-1", workId: "w-1", title: "Add covering index", status: "DONE" },
          { taskId: "t-2", workId: "w-1", title: "Verify p99 latency", status: "ACTIVE" },
        ],
        decisions: [{ decisionId: "d-1", question: "Use B-tree index", chosenOption: "Covering composite index", status: "ACCEPTED" }],
        facts: [{ factId: "f-1", statement: "p99 dropped from 2400ms to 18ms" }],
        relations: [{ relationId: "r-1", fromKind: "task", fromId: "t-1", toKind: "task", toId: "t-2", type: "BLOCKS" }],
        events: [],
      },
      activeNodeId: "local",
      busyAction: null,
      runAction: async () => {},
      onNavigate: () => {},
      onSwitchToHarnessChat: () => {},
      onSwitchNode: () => {},
      onOpenRuntimeModal: () => {},
      onOpenNodeModal: () => {},
      onToast: () => {},
    } as unknown as HarnessSubViewContext

    const ledgerHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <HarnessLedgerTab ctx={ledgerCtx} />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(ledgerHtml).toContain("Use B-tree index")
    expect(ledgerHtml).toContain("p99 dropped from 2400ms to 18ms")
    expect(ledgerHtml).toContain('data-testid="harness-ledger-relations"')
    expect(ledgerHtml).toContain("BLOCKS")
    expect(ledgerHtml).not.toContain("贾维斯")
    expect(ledgerHtml).not.toContain("CEO")
    expect(ledgerHtml).not.toContain("台账")
  })

  test("WorkbenchPersistenceStore persists drafts & scrollTop across reload with 0 cross-project leaks", () => {
    const local = createMemoryStorage()
    const session = createMemoryStorage()

    const beforeReload = new WorkbenchPersistenceStore(local, session)
    beforeReload.setDraft("/workspace/orders", "sess-01", "Draft for orders covering index", 1000)
    beforeReload.setDraft("/workspace/billing", "sess-01", "Draft for billing invoice retry", 1001)
    beforeReload.setScrollState("/workspace/orders", "sess-01", { scrollTop: 240, pinnedAtBottom: false, scrollHeight: 2400 }, 1002)
    beforeReload.setScrollState("/workspace/billing", "sess-01", { scrollTop: 620, pinnedAtBottom: false, scrollHeight: 3000 }, 1003)

    expect(local.getItem(WORKBENCH_DRAFTS_STORAGE_KEY)).toBeTruthy()
    expect(local.getItem(WORKBENCH_SCROLL_STORAGE_KEY)).toBeTruthy()
    expect(session.getItem(WORKBENCH_SCROLL_STORAGE_KEY)).toBeTruthy()

    // Simulate hard browser reload: brand-new store instance hydrating from storage
    const afterReload = new WorkbenchPersistenceStore(local, session)
    expect(afterReload.getDraft("/workspace/orders", "sess-01")).toBe("Draft for orders covering index")
    expect(afterReload.getDraft("/workspace/billing", "sess-01")).toBe("Draft for billing invoice retry")
    // Zero cross-project draft leak for an unrelated workspace (even with the same sessionId or null sessionId)
    expect(afterReload.getDraft("/workspace/patrol", "sess-01")).toBe("")
    expect(afterReload.getDraft("/workspace/orders", "sess-other")).toBe("")
    expect(buildWorkbenchScopeKey("/workspace/orders/", "sess-01")).not.toBe(buildWorkbenchScopeKey("/workspace/billing", "sess-01"))

    // ScrollTop restored per workspace+session
    expect(afterReload.getScrollState("/workspace/orders", "sess-01")).toMatchObject({ scrollTop: 240, pinnedAtBottom: false })
    expect(afterReload.getScrollState("/workspace/billing", "sess-01")).toMatchObject({ scrollTop: 620, pinnedAtBottom: false })
    expect(afterReload.getScrollState("/workspace/patrol", "sess-01")).toBeNull()

    // Clear draft on send persists cleanly across subsequent reload
    afterReload.clearDraft("/workspace/orders", "sess-01")
    const afterSendReload = new WorkbenchPersistenceStore(local, session)
    expect(afterSendReload.getDraft("/workspace/orders", "sess-01")).toBe("")
    expect(afterSendReload.getDraft("/workspace/billing", "sess-01")).toBe("Draft for billing invoice retry")

    // Fallback sessionStorage recovers scroll state even if primary localStorage is cleared
    local.removeItem?.(WORKBENCH_SCROLL_STORAGE_KEY)
    const fallbackReload = new WorkbenchPersistenceStore(local, session)
    expect(fallbackReload.getScrollState("/workspace/orders", "sess-01")?.scrollTop).toBe(240)

    // clearWorkspace isolates deletion to the target workspace
    fallbackReload.clearWorkspace("/workspace/billing")
    expect(fallbackReload.getDraft("/workspace/billing", "sess-01")).toBe("")
    expect(fallbackReload.getScrollState("/workspace/billing", "sess-01")).toBeNull()
    expect(fallbackReload.getScrollState("/workspace/orders", "sess-01")?.scrollTop).toBe(240)
  })

  test("hydrateTurnsFromTrajectory supports both canonical and *_message trajectory payloads + cross-origin bootstrap", () => {
    const entries = [
      { id: "t-0", kind: "user_message", turnId: "seed-0", role: "user", text: "Inspect slow query", timestampMs: 1_700_000_000_000 },
      { id: "t-1", kind: "assistant_message", turnId: "seed-0", role: "assistant", content: "Composite index removes full scan.", timestampMs: 1_700_000_001_000 },
    ] as unknown as TrajectoryEntry[]
    const turns = hydrateTurnsFromTrajectory(entries)
    expect(turns).toHaveLength(2)
    expect(turns[0]).toMatchObject({ role: "user", text: "Inspect slow query" })
    expect(turns[1]).toMatchObject({ role: "assistant", text: "Composite index removes full scan." })

    // readWindowBootstrap infers authMode="none" for cross-origin preview daemon without breaking same-origin cookie auth
    const prevWindow = (globalThis as { window?: unknown }).window
    try {
      ;(globalThis as { window?: unknown }).window = {
        location: { origin: "http://127.0.0.1:4173", href: "http://127.0.0.1:4173/" },
        __AI4J_BOOTSTRAP__: { baseUrl: "http://127.0.0.1:5999/api" },
      }
      expect(readWindowBootstrap().authMode).toBe("none")

      ;(globalThis as { window?: unknown }).window = {
        location: { origin: "http://127.0.0.1:4173", href: "http://127.0.0.1:4173/" },
        __AI4J_BOOTSTRAP__: { baseUrl: "/api" },
      }
      expect(readWindowBootstrap().authMode).toBeUndefined()
    } finally {
      if (prevWindow === undefined) delete (globalThis as { window?: unknown }).window
      else (globalThis as { window?: unknown }).window = prevWindow
    }
  })

  test("computeVirtualTurnWindow auto-windows long sessions (>40 turns) while keeping streaming turn anchored", () => {
    const shortTurns = makeTurns(VIRTUALIZATION_TURN_THRESHOLD - 5)
    const shortWin = computeVirtualTurnWindow({
      turns: shortTurns,
      measuredHeights: new Map(),
      scrollTop: 500,
      viewportHeight: 800,
      pinnedAtBottom: false,
    })
    expect(shortWin.virtualized).toBe(false)
    expect(shortWin.startIndex).toBe(0)
    expect(shortWin.endIndex).toBe(shortTurns.length)

    const longTurns = makeTurns(80)
    const midWin = computeVirtualTurnWindow({
      turns: longTurns,
      measuredHeights: new Map(),
      scrollTop: 3200,
      viewportHeight: 760,
      pinnedAtBottom: false,
    })
    expect(midWin.virtualized).toBe(true)
    expect(midWin.endIndex - midWin.startIndex).toBeLessThan(35)
    expect(midWin.topSpacerPx).toBeGreaterThan(0)
    expect(midWin.bottomSpacerPx).toBeGreaterThan(0)

    const pinnedWin = computeVirtualTurnWindow({
      turns: longTurns,
      measuredHeights: new Map(),
      scrollTop: 0,
      viewportHeight: 760,
      pinnedAtBottom: true,
    })
    expect(pinnedWin.virtualized).toBe(true)
    expect(pinnedWin.endIndex).toBe(80)
    expect(pinnedWin.bottomSpacerPx).toBe(0)
    expect(pinnedWin.topSpacerPx).toBeGreaterThan(0)

    // Active streaming tail turn stays mounted even if user is scrolled to the top
    const streamingTurns = makeTurns(80, { lastStreaming: true })
    const streamWin = computeVirtualTurnWindow({
      turns: streamingTurns,
      measuredHeights: new Map(),
      scrollTop: 0,
      viewportHeight: 760,
      pinnedAtBottom: false,
    })
    expect(streamWin.virtualized).toBe(true)
    expect(streamWin.endIndex).toBe(80)
  })

  test("Pure 3-column shell removes Harness/Memory/Trajectory/Archive primary clutter, keeps Needs You + 2-icon workspace toolbar, and has no bottom status bar", async () => {
    for (const lng of ["zh-CN", "en"] as const) {
      await i18n.changeLanguage(lng)
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar {...makeSidebarProps()} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(html).toContain('data-testid="nav-needs-you"')
      expect(html).toContain('data-testid="nav-sidebar-search"')
      expect(html).toContain('data-testid="sidebar-workspace-toolbar"')
      expect(html).toContain('data-testid="sidebar-create-workspace"')
      expect(html).toContain('data-testid="sidebar-workspace-more"')
      expect(html).not.toContain('data-testid="nav-project-archive"')
      expect(html).not.toContain('aria-label="搜索会话"')
      expect(html).not.toContain('aria-label="Search sessions"')
      expect(html).toContain(">3<")
      expect(html).not.toContain('data-testid="nav-harness"')
      expect(html).not.toContain('data-testid="nav-memory"')
      expect(html).not.toContain('data-testid="nav-trajectory"')
      expect(html).not.toContain(">Harness<")
      expect(html).not.toContain(">Trajectory<")
      expect(html).not.toContain(">Memory<")
      expect(html).not.toContain("控制面")
    }

    // Strict 1:1 zh-CN / en key parity for panes namespace
    expect(Object.keys(icebergZh.panes).sort()).toEqual(Object.keys(icebergEn.panes).sort())

    // No bottom status bar in App shell or PaneManager
    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    const paneMgrSrc = readFileSync(resolve(SRC_ROOT, "panes/PaneManager.tsx"), "utf8")
    expect(appSrc).not.toContain("bottom-status-bar")
    expect(appSrc).not.toContain("<footer")
    expect(paneMgrSrc).not.toContain("<footer")
    expect(paneMgrSrc).not.toContain("status-bar")
  })

  test("Bundle Budget & Lazy Code-Splitting Gate: non-first-paint views are lazy and dist entry stays under budget", () => {
    const appViewsSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    const sidePanelSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/SidePanelHost.tsx"), "utf8")
    const workerPaneSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/WorkerDetailPane.tsx"), "utf8")
    const a2uiSlotSrc = readFileSync(resolve(SRC_ROOT, "slots/a2uiSlotNode.tsx"), "utf8")

    // Heavy non-first-paint views must be code-split via React.lazy
    for (const lazyTarget of [
      "HarnessView",
      "KnowledgeView",
      "MemoryView",
      "TrajectoryView",
      "PluginsView",
      "SettingsView",
      "StatsView",
    ]) {
      expect(appViewsSrc).toContain(`import(`)
      expect(appViewsSrc).toContain(lazyTarget)
    }
    expect(sidePanelSrc).toContain('import("@/components/workbench/LivePreviewPane")')
    expect(workerPaneSrc).toContain('import("@/components/ai/OrchestrationCanvas")')
    expect(a2uiSlotSrc).toContain('import("@/components/a2ui/A2uiSurfaceRenderer")')

    // Hooks must not statically pull heavy UI renderers into the first-paint App chunk
    for (const hookFile of [
      "hooks/useConversationUtils.ts",
      "hooks/useDaemonConnection.ts",
      "hooks/useSessionActions.ts",
      "hooks/useShellChrome.ts",
      "hooks/useWorkspaceFileTabs.ts",
    ]) {
      const src = readFileSync(resolve(SRC_ROOT, hookFile), "utf8")
      expect(src).not.toContain("@/components/ai/AgentBlocks")
      expect(src).not.toContain("@/components/ai/SelectionQuoteToolbar")
      expect(src).not.toContain("@/components/ai/TurnChangedFilesCard")
    }

    // When Vite production build exists, enforce deterministic chunk size & split budgets
    const assetsDir = resolve(DIST_ROOT, "assets")
    const distIndexPath = resolve(DIST_ROOT, "index.html")
    if (existsSync(assetsDir) && existsSync(distIndexPath)) {
      const assets = readdirSync(assetsDir)
      const indexHtml = readFileSync(distIndexPath, "utf8")
      const entryMatch = indexHtml.match(/assets\/(index-[^"']+\.js)/)
      expect(entryMatch).toBeTruthy()
      const entryJs = entryMatch![1]
      const entryBytes = statSync(resolve(assetsDir, entryJs)).size
      expect(entryBytes).toBeLessThan(400 * 1024)

      const appChunk = assets.find((f) => /^App-[^.]+\.js$/.test(f))
      expect(appChunk).toBeTruthy()
      const appBytes = statSync(resolve(assetsDir, appChunk!)).size
      expect(appBytes).toBeLessThan(650 * 1024)

      // App chunk must not statically import markdown/katex vendor bundles (only lazy mapDeps references allowed)
      const appCode = readFileSync(resolve(assetsDir, appChunk!), "utf8")
      expect(appCode).not.toMatch(/from\s*["'][^"']*vendor-markdown/)
      expect(appCode).not.toMatch(/from\s*["'][^"']*vendor-katex/)

      const sidePanelChunk = assets.find((f) => /^SidePanelHost-[^.]+\.js$/.test(f))
      expect(sidePanelChunk).toBeTruthy()
      expect(statSync(resolve(assetsDir, sidePanelChunk!)).size).toBeLessThan(95 * 1024)

      // Verify dedicated lazy chunks are emitted
      for (const prefix of [
        "HarnessView-",
        "KnowledgeView-",
        "SettingsView-",
        "PluginsView-",
        "A2uiSurfaceRenderer-",
        "LivePreviewPane-",
        "OrchestrationCanvas-",
      ]) {
        expect(assets.some((f) => f.startsWith(prefix) && f.endsWith(".js"))).toBe(true)
      }
    }
  })
})
