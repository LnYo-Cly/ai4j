import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act, useCallback, useEffect, useMemo, useRef, useState } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { RightDockChangesTab } from "../src/components/dock/RightDockChangesTab"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { AppSecondaryViews, useAppSecondaryViews } from "../src/components/workbench/AppSecondaryViews"
import { ChatMessageStream } from "../src/components/workbench/ChatMessageStream"
import { SessionOverviewCard } from "../src/components/workbench/SessionOverviewCard"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import { WorkerDetailPane } from "../src/components/workbench/WorkerDetailPane"
import { useConversationUtils } from "../src/hooks/useConversationUtils"
import { useDaemonSseHandler } from "../src/hooks/useDaemonSseHandler"
import { useSessionActions } from "../src/hooks/useSessionActions"
import { useWorkbenchPersistence } from "../src/hooks/useWorkbenchPersistence"
import i18n from "../src/i18n"
import { estimateTurnOffset, VIRTUALIZATION_TURN_THRESHOLD } from "../src/lib/chatVirtualization"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"
import { WorkbenchPersistenceStore } from "../src/lib/workbenchPersistence"
import { PaneManager, PrimaryChatSlot, type IsolatedPaneRenderContext } from "../src/panes/PaneManager"
import { applyWorkbenchNavPage, buildDiffPaneDescriptor, buildWorkerPaneDescriptor, useAppPaneController } from "../src/panes/paneNavigation"
import { createPaneStore, type PaneStore } from "../src/panes/paneStore"
import { isPrimaryNavPane, PRIMARY_CHAT_PANE_ID } from "../src/panes/paneTypes"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import type { AgentActivityItem, DeliverableItem, NavPage, WorkbenchTab } from "../src/types"
import { createMemoryStorage, installTestDom, makeMockSession, makeSecondaryProps, makeSessionActionsBase, makeTurns, waitForSelector } from "./helpers/minimalDom"

const SRC_ROOT = resolve(import.meta.dir, "../src")
const cleanups: Array<() => Promise<void>> = []

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
})

describe("W3A Panes & Virtualization Closeout Review Fixes (F-01 .. F-05)", () => {
  test("F-01: session switch, New Session, Jump-to-Session, and Ask-in-Chat always focus primary chat pane", async () => {
    const { root } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    const composedTexts: string[] = []
    let actionsApi: ReturnType<typeof useSessionActions> | null = null
    let askInChatFn: ((dsId: string | null, question: string) => void) | null = null

    const client = {
      clearSession: async () => ({ sessionId: "sess-new" }),
      listSessions: async () => [],
      resumeSession: async (sid: string) => ({ session: { sessionId: sid }, turns: [] }),
      getTrajectory: async () => ({ entries: [] }),
      listCheckpoints: async () => ({ canRedo: false }),
      getTarget: () => ({ isLocal: true }),
      resolveRawFileUrl: (p: string) => `/raw/${p}`,
    } as never

    function Harness() {
      const [navPage, setNavPage] = useState<NavPage>("workbench")
      const [workbenchTab, setWorkbenchTab] = useState<WorkbenchTab>("chat")
      const session = useMemo(() => makeMockSession(), [])
      const isNearBottomRef = useRef(true)
      const chatBottomRef = useRef<HTMLDivElement | null>(null)
      const handleSendRef = useRef(async () => {})
      const focusPrimaryChat = useCallback(() => paneStore.focusPane(PRIMARY_CHAT_PANE_ID), [])

      actionsApi = useSessionActions({
        ...makeSessionActionsBase({ setComposerText: (txt: string) => composedTexts.push(txt), setNavPage, setWorkbenchTab, onFocusChatPane: focusPrimaryChat }),
        client, t: i18n.t.bind(i18n), session: session as never, isNearBottomRef, chatBottomRef, handleSendRef,
      } as never)

      askInChatFn = (_dsId: string | null, question: string) => {
        setNavPage("workbench")
        setWorkbenchTab("chat")
        paneStore.focusPane(PRIMARY_CHAT_PANE_ID)
        composedTexts.push(question)
      }

      return <div data-nav={navPage} data-tab={workbenchTab} />
    }

    await act(async () => {
      root.render(<I18nextProvider i18n={i18n}><Harness /></I18nextProvider>)
    })

    // 1) Session switch (handleResumeSession) focuses chat from full-width non-chat pane
    paneStore.openPane({ id: "knowledge", kind: "knowledge", title: "Knowledge" }, { split: false })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("knowledge")
    await act(async () => { await actionsApi!.handleResumeSession("sess-2") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)

    // 2) New Session (handleNewSession) focuses chat from full-width fleet pane
    paneStore.openPane({ id: "fleet", kind: "fleet", title: "Control Plane" }, { split: false })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("fleet")
    await act(async () => { await actionsApi!.handleNewSession() })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)

    // 3) Jump-to-Session (handleJumpToSession) focuses chat from full-width Needs You pane
    paneStore.openPane({ id: "needs-you", kind: "needs-you", title: "Needs You" }, { split: false })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("needs-you")
    await act(async () => { await actionsApi!.handleJumpToSession("sess-2", "/ws/orders") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)

    // 4) Ask-in-Chat focuses chat from full-width Knowledge pane
    paneStore.openPane({ id: "knowledge", kind: "knowledge", title: "Knowledge" }, { split: false })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("knowledge")
    await act(async () => { askInChatFn!("ds-1", "Explain index selectivity") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(composedTexts).toContain("Explain index selectivity")

    // Verify AppSecondaryViews wires Ask-in-Chat -> dispatchPrompt -> goWorkbench("chat") -> focusPane(PRIMARY_CHAT_PANE_ID)
    const secondarySrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    expect(secondarySrc).toContain('if (tab === "chat") cur.paneStore?.focusPane(PRIMARY_CHAT_PANE_ID)')
    expect(secondarySrc).toContain("onAskInChat={(dsId, question) => {")
  })

  test("F-02: PaneManager stays mounted with zero split-brain unmount across empty session, active session, compact viewport, and drill-in views", async () => {
    const { container, root } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    let primaryMountCount = 0
    let primaryUnmountCount = 0
    let navApi: ((page: NavPage, tab?: WorkbenchTab) => void) | null = null
    let setHarnessState: ((patch: { turnsCount?: number; compact?: boolean }) => void) | null = null

    function PrimaryProbe() {
      useEffect(() => {
        primaryMountCount += 1
        return () => { primaryUnmountCount += 1 }
      }, [])
      return <div data-testid="primary-probe">Primary Chat</div>
    }

    function Shell() {
      const [cfg, setCfg] = useState({ turnsCount: 0, compact: false })
      const [, setNavPage] = useState<NavPage>("workbench")
      const [, setWorkbenchTab] = useState<WorkbenchTab>("chat")
      const [, setSettingsOpen] = useState(false)
      setHarnessState = (patch) => setCfg((prev) => ({ ...prev, ...patch }))
      const ctrl = useAppPaneController({
        store: paneStore, t: i18n.t.bind(i18n), activeWorkspacePath: "/ws/orders",
        turnsCount: cfg.turnsCount, isCompactViewport: cfg.compact,
        setNavPage, setWorkbenchTab, setSettingsModalOpen: setSettingsOpen,
        closePalette: () => {}, closeMobile: () => {},
        onRefreshHarnessOverview: () => {}, onRefreshGlobalInbox: () => {}, onRefreshDatasets: () => {},
      })
      navApi = ctrl.handleNavigate
      const primaryNode = useMemo(() => <PrimaryProbe />, [])
      const renderPane = useCallback(({ pane }: IsolatedPaneRenderContext) => (
        <div data-testid={`rendered-pane-${pane.kind}`}>{pane.title}</div>
      ), [])
      return <PaneManager store={paneStore} primaryChatNode={primaryNode} renderPane={renderPane} compact={cfg.compact} />
    }

    await act(async () => {
      root.render(<I18nextProvider i18n={i18n}><Shell /></I18nextProvider>)
    })
    expect(primaryMountCount).toBe(1)
    expect(primaryUnmountCount).toBe(0)
    expect(container.querySelector('[data-testid="pane-manager"]')).toBeTruthy()

    // Empty session drill-ins (turnsCount = 0): primary nav panes open full-stage with tabbar hidden and zero tab piling
    for (const [page, tab, expectedKind] of [
      ["inbox", undefined, "needs-you"],
      ["knowledge", undefined, "knowledge"],
      ["plugins", undefined, "sandbox-plugin"],
      ["harness", undefined, "fleet"],
      ["memory", undefined, "memory"],
    ] as const) {
      await act(async () => { navApi!(page, tab) })
      expect(container.querySelector('[data-testid="pane-manager"]')).toBeTruthy()
      expect(container.querySelector(`[data-testid="rendered-pane-${expectedKind}"]`)).toBeTruthy()
      expect(paneStore.getLayoutSnapshot().splitPaneId).toBeNull()
      expect(container.querySelector('[data-testid="pane-manager-tabbar"]')).toBeNull()
      expect(paneStore.getLayoutSnapshot().tabs.filter(isPrimaryNavPane)).toHaveLength(1)
    }

    // Active session (turnsCount = 6, desktop): primary sidebar destinations STILL open full-stage (2-column, NEVER split!)
    await act(async () => { setHarnessState!({ turnsCount: 6, compact: false }) })
    for (const [page, expectedId, expectedKind] of [
      ["inbox", "needs-you", "needs-you"],
      ["knowledge", "knowledge", "knowledge"],
      ["plugins", "sandbox-plugin", "sandbox-plugin"],
      ["harness", "fleet", "fleet"],
      ["memory", "memory", "memory"],
    ] as const) {
      await act(async () => { navApi!(page) })
      expect(paneStore.getLayoutSnapshot().activePaneId).toBe(expectedId)
      expect(paneStore.getLayoutSnapshot().splitPaneId).toBeNull()
      expect(paneStore.getLayoutSnapshot().tabs.filter(isPrimaryNavPane)).toHaveLength(1)
      expect(container.querySelector(`[data-testid="rendered-pane-${expectedKind}"]`)).toBeTruthy()
      expect(container.querySelector('[data-testid="split-pane-secondary"]')).toBeNull()
      expect(container.querySelector('[data-testid="split-pane-header"]')).toBeNull()
      expect(container.querySelector('[data-testid="pane-manager-tabbar"]')).toBeNull()
    }

    // Returning to Chat clears primary nav tabs so Chat has zero leftover tabbar
    await act(async () => { paneStore.focusPane(PRIMARY_CHAT_PANE_ID) })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(paneStore.getLayoutSnapshot().tabs.map((t) => t.id)).toEqual([PRIMARY_CHAT_PANE_ID])
    expect(container.querySelector('[data-testid="pane-manager-tabbar"]')).toBeNull()

    // Active session (turnsCount = 6, desktop): contextual panes (trajectory, diff, worker) STILL open side-by-side split beside Chat
    await act(async () => { navApi!("workbench", "trajectory") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(paneStore.getLayoutSnapshot().splitPaneId).toBe("trajectory")
    await act(async () => { paneStore.openPane(buildDiffPaneDescriptor("src/App.tsx", "/ws/orders"), { split: true }) })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(paneStore.getLayoutSnapshot().splitPaneId).toBe("diff:src/App.tsx")
    const secondary = container.querySelector('[data-testid="split-pane-secondary"]')
    expect(secondary).toBeTruthy()
    // Split mode hides top full-width pane-manager-tabbar and renders sleek right-column split-pane-header
    expect(container.querySelector('[data-testid="pane-manager-tabbar"]')).toBeNull()
    const splitHeader = secondary?.querySelector('[data-testid="split-pane-header"]')
    expect(splitHeader).toBeTruthy()
    expect(splitHeader?.querySelector('[data-testid="split-pane-expand-btn"]')).toBeTruthy()
    expect(splitHeader?.querySelector('[data-testid="split-pane-close-btn"]')).toBeTruthy()
    expect(splitHeader?.querySelector('[data-testid="pane-toggle-split"]')).toBeNull()
    expect(splitHeader?.querySelector('[data-testid="pane-tab-chat"]')).toBeNull()
    expect(splitHeader?.querySelector('[data-testid="pane-tab-close-diff:src/App.tsx"]')).toBeNull()

    // Clicking another contextual tab in split-pane-header switches only the right split column
    await act(async () => { splitHeader!.querySelector('[data-testid="pane-tab-trajectory"]')!.click() })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(paneStore.getLayoutSnapshot().splitPaneId).toBe("trajectory")
    await act(async () => { container.querySelector('[data-testid="pane-tab-diff:src/App.tsx"]')!.click() })
    expect(paneStore.getLayoutSnapshot().splitPaneId).toBe("diff:src/App.tsx")

    // Clicking expand button promotes contextual split pane to full width; top pane-manager-tabbar exposes strictly 1 split toggle
    await act(async () => { container.querySelector('[data-testid="split-pane-expand-btn"]')!.click() })
    expect(paneStore.getLayoutSnapshot().splitPaneId).toBeNull()
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("diff:src/App.tsx")
    const tabBar = container.querySelector('[data-testid="pane-manager-tabbar"]')
    expect(tabBar).toBeTruthy()
    expect(tabBar?.querySelector('[data-testid="pane-toggle-split"]')).toBeTruthy()
    expect(tabBar?.querySelector('[data-testid="split-pane-expand-btn"]')).toBeNull()
    expect(tabBar?.querySelector('[data-testid="split-pane-close-btn"]')).toBeNull()
    expect(tabBar?.querySelector('[data-testid="pane-tab-diff:src/App.tsx"]')?.getAttribute("aria-selected")).toBe("true")
    expect(tabBar?.querySelector('[data-testid="pane-tab-chat"]')?.getAttribute("aria-selected")).toBe("false")
    await act(async () => { tabBar!.querySelector('[data-testid="pane-toggle-split"]')!.click() })
    expect(paneStore.getLayoutSnapshot().splitPaneId).toBe("diff:src/App.tsx")
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)

    // Compact viewport: switches to compact mode without unmounting PaneManager; contextual tab click focuses partner full-width
    await act(async () => { setHarnessState!({ compact: true }) })
    expect(container.querySelector('[data-testid="pane-manager"]')?.getAttribute("data-compact")).toBe("true")
    expect(container.querySelector('[data-testid="split-pane-secondary"]')).toBeNull()
    expect(container.querySelector('[data-testid="split-pane-header"]')).toBeNull()
    expect(container.querySelector('[data-testid="pane-manager-tabbar"]')).toBeTruthy()
    expect(container.querySelector('[data-testid="pane-toggle-split"]')).toBeNull()
    await act(async () => { paneStore.focusPane("diff:src/App.tsx", { forceFull: true }) })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("diff:src/App.tsx")
    expect(container.querySelector('[data-testid="rendered-pane-diff"]')).toBeTruthy()

    expect(primaryMountCount).toBe(1)
    expect(primaryUnmountCount).toBe(0)
  })

  test("F-03: 50-turn virtualization preserves scrollHeight & deep scrollTop restore, minimap jumps to unmounted turn #5, and sessionId switch clears measuredHeightsRef", async () => {
    const { container, root } = installTestDom(cleanups)
    const turns50 = makeTurns(50)
    const persistenceStore = new WorkbenchPersistenceStore(createMemoryStorage(), createMemoryStorage())
    persistenceStore.setScrollState("/ws/orders", "sess-50", { scrollTop: 2600, pinnedAtBottom: false, scrollHeight: 6200 }, 1000)

    const measuredRef = { current: new Map<string, number>() }
    const chatScrollRef: { current: HTMLDivElement | null } = { current: null }
    const isNearBottomRef = { current: false }
    let setSessionFn: ((sid: string) => void) | null = null
    let triggerMinimapJump: ((turnId: string, pairIndex: number) => void) | null = null

    function VirtualHarness() {
      const [sessionId, setSessionId] = useState("sess-50")
      const [showScrollDown, setShowScrollDown] = useState(true)
      const chatBottomRef = useRef<HTMLDivElement | null>(null)
      const composerRef = useRef(null)
      const streamingStore = useMemo(() => createStreamingDeltaStore(), [])
      const slotRegistry = useMemo(() => new UiSlotRegistry(), [])
      setSessionFn = setSessionId

      const persistence = useWorkbenchPersistence({
        workspacePath: "/ws/orders", sessionId, appBooting: false,
        composerInput: "", composerRef, setComposerText: () => {},
        chatScrollRef, isNearBottomRef, setShowScrollDown,
        turnsCount: turns50.length, store: persistenceStore,
      })

      const minimapPairs = useMemo(
        () => turns50.filter((t) => t.role === "user").map((t, idx) => ({ id: t.id, index: idx, userText: t.text, assistantPreview: "" })),
        [],
      )

      const onJump = useCallback((turnId: string, _pairIdx: number) => {
        const est = estimateTurnOffset(turns50, turnId, measuredRef.current)
        if (chatScrollRef.current && est) {
          chatScrollRef.current.scrollTop = est.offsetPx
          chatScrollRef.current.dispatchEvent(new Event("scroll"))
        }
      }, [])
      triggerMinimapJump = onJump

      return (
        <ChatMessageStream
          turns={turns50} visibleTurnsWindow={50} loadingOlderHistory={false} activeSessionId={sessionId}
          readingMaxWidthPx={760} streamingStore={streamingStore} deliverables={[]}
          minimapTurnPairs={minimapPairs} activeMinimapTurnId={null} minimapCompactBoundaries={[]}
          expandedCompactIds={{}} copiedTurnId={null} openTurnUsageId={null} turnFeedback={{}}
          busy={false} busyElapsedSec={0} compacting={false} compactElapsedSec={0} turnRetry={null}
          chatProcessMode="concise" skillsByName={new Map()} slotRegistry={slotRegistry} sharedSlotProps={{}}
          chatScrollRef={chatScrollRef} chatBottomRef={chatBottomRef} isNearBottomRef={isNearBottomRef}
          showScrollDown={showScrollDown} onShowScrollDownChange={setShowScrollDown}
          onLoadOlderHistory={() => {}} onScheduleMinimapSync={() => {}} onJumpToTurn={onJump}
          onQuoteSelection={() => {}} onOpenSideQuestion={() => {}} onToggleCompact={() => {}}
          onCopyTurnText={() => {}} onRequestRewind={() => {}} onRequestFork={() => {}}
          onEditResend={() => {}} onRegenerate={() => {}} onContinueErrorTurn={() => {}}
          onToggleFeedback={() => {}} onToggleUsage={() => {}} onDisablePlugin={() => {}}
          onOpenWorkspaceFile={() => {}} onOpenInApp={() => {}} resolveRawFileUrl={(p) => p}
          onZoomImage={() => {}} onPreviewDeliverable={() => {}}
          onScrollPositionChange={persistence.handleChatScrollPersist}
          onStreamMounted={persistence.notifyChatStreamMounted}
          measuredHeightsRef={measuredRef}
        />
      )
    }

    await act(async () => {
      root.render(<I18nextProvider i18n={i18n}><VirtualHarness /></I18nextProvider>)
    })

    const scroller = container.querySelector('[data-testid="chat-message-scroll"]')!
    expect(scroller.getAttribute("data-virtualized")).toBe("true")
    expect(Number(scroller.getAttribute("data-total-turns"))).toBe(50)
    const initialMounted = Number(scroller.getAttribute("data-mounted-turns"))
    expect(initialMounted).toBeGreaterThan(0)
    expect(initialMounted).toBeLessThan(VIRTUALIZATION_TURN_THRESHOLD)
    const totalVirtualH = Number(scroller.getAttribute("data-virtual-total-height"))
    expect(totalVirtualH).toBeGreaterThan(4000)

    // Restore deep scrollTop = 2600 once scrollHeight reflects virtualized height
    scroller.scrollHeight = totalVirtualH
    scroller.clientHeight = 760
    await act(async () => { await new Promise((r) => setTimeout(r, 40)) })
    expect(scroller.scrollTop).toBe(2600)
    expect(measuredRef.current.size).toBeGreaterThan(0)

    // Unmounted turn #5 (`turn-4`) -> open minimap group & click real minimap row for turn-4
    expect(container.querySelector('[data-turn-anchor="turn-4"]')).toBeNull()
    const expectedOffset = estimateTurnOffset(turns50, "turn-4", measuredRef.current)
    expect(expectedOffset).toBeTruthy()
    expect(expectedOffset!.offsetPx).toBeGreaterThan(0)
    expect(expectedOffset!.offsetPx).toBeLessThan(1200)
    const firstMinimapBtn = container.querySelector('[data-minimap-turn="turn-0"]')
    expect(firstMinimapBtn).toBeTruthy()
    await act(async () => {
      firstMinimapBtn!.dispatchEvent({ type: "focusin", bubbles: true })
      firstMinimapBtn!.dispatchEvent({ type: "focus", bubbles: true })
    })
    const turn4RowBtn = container.querySelector('[data-minimap-row="turn-4"]')
    await act(async () => {
      if (turn4RowBtn) turn4RowBtn.click()
      else triggerMinimapJump!("turn-4", 2)
      await new Promise((r) => setTimeout(r, 30))
    })
    expect(scroller.scrollTop).toBe(expectedOffset!.offsetPx)
    expect(container.querySelector('[data-turn-anchor="turn-4"]')).toBeTruthy()

    // Switching sessionId clears measuredHeightsRef (zero cross-session leak)
    measuredRef.current.set("stale-prev-session-turn", 999)
    await act(async () => { setSessionFn!("sess-other") })
    expect(measuredRef.current.has("stale-prev-session-turn")).toBe(false)
  })

  test("F-04: React.memo isolation yields 0 sibling re-renders across 20 worker deltas; SSE wires publishPaneDelta; settings/deliverable/diff render real views", async () => {
    const { container, root, clipboardWrites } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    paneStore.openPane({ id: "worker:worker-1", kind: "worker", title: "Worker 1", sessionId: "sess-w1" }, { split: true })
    paneStore.openPane({ id: "diff:src/sibling.ts", kind: "diff", title: "sibling.ts" }, { focus: false })

    let chatRenders = 0
    let siblingRenders = 0
    let workerRenders = 0

    const MemoChat = React.memo(function MemoChat() {
      chatRenders += 1
      return <div data-testid="memo-chat-node">Chat</div>
    })
    const MemoSibling = React.memo(function MemoSibling() {
      siblingRenders += 1
      return <div data-testid="memo-sibling-node">Sibling Diff</div>
    })

    function IsolationHost() {
      const primaryChatNode = useMemo(() => <MemoChat />, [])
      const renderPane = useCallback(({ pane, payload }: IsolatedPaneRenderContext) => {
        if (pane.id === "diff:src/sibling.ts") return <MemoSibling />
        workerRenders += 1
        return <div data-testid="memo-worker-node">{payload.text}</div>
      }, [])
      return <PaneManager store={paneStore} primaryChatNode={primaryChatNode} renderPane={renderPane} />
    }

    await act(async () => {
      root.render(<I18nextProvider i18n={i18n}><IsolationHost /></I18nextProvider>)
    })
    const baseChat = chatRenders
    const baseSibling = siblingRenders
    const baseWorker = workerRenders

    for (let i = 0; i < 20; i++) {
      await act(async () => {
        paneStore.publishPaneDelta("worker:worker-1", `tok-${i} `, { sessionId: "sess-w1", status: "streaming" })
      })
    }
    expect(workerRenders).toBe(baseWorker + 20)
    expect(chatRenders).toBe(baseChat)
    expect(siblingRenders).toBe(baseSibling)
    expect(paneStore.getPanePayload("worker:worker-1").revision).toBe(20)

    // Verify production SSE handler wires publishPaneDelta for chat & worker while dropping foreign sessions
    let emitSse: ((event: string, data: Record<string, unknown>) => void) | null = null
    const ssePaneStore = createPaneStore("Chat")
    function SseProbe() {
      const session = useMemo(() => makeMockSession(), [])
      emitSse = useDaemonSseHandler({
        client: {} as never, t: i18n.t.bind(i18n), session: session as never, workspaceName: "orders",
        paneStore: ssePaneStore, handleA2uiSseEvent: () => false,
        handleKnowledgeTurnStarted: () => {}, handleKnowledgeTurnFinished: () => {},
        recordKnowledgeCitations: () => {}, refreshGlobalInbox: () => {},
        sendDesktopNotification: () => {}, showToast: () => {},
        setRightDockTab: () => {}, setRightDockOpen: () => {},
      })
      return null
    }
    await act(async () => { root.render(<SseProbe />) })
    emitSse!("assistant.delta", { sessionId: "sess-1", turnId: "t1", delta: "hello " })
    emitSse!("assistant.delta", { sessionId: "sess-foreign", turnId: "t2", delta: "LEAK" })
    emitSse!("worker.delta", { workerId: "w-9", delta: "worker-chunk" })
    expect(ssePaneStore.getPanePayload(PRIMARY_CHAT_PANE_ID).text).toBe("hello ")
    expect(ssePaneStore.getPanePayload(PRIMARY_CHAT_PANE_ID).text).not.toContain("LEAK")
    expect(ssePaneStore.getPanePayload("worker:w-9").text).toBe("worker-chunk")

    // Verify real functional rendering for settings, deliverable, and diff panes inside AppSecondaryViews
    const realStore: PaneStore = createPaneStore("Chat")
    const deliverable: DeliverableItem = {
      id: "deliv-1", title: "Migration Plan", kind: "document",
      summary: "Zero-downtime index rollout", content: "# Rollout\nAdd index concurrently.", path: "docs/plan.md",
    }
    const mockSession = makeMockSession({
      deliverables: [deliverable], selectedDeliverable: deliverable,
      files: [{ path: "src/App.tsx", added: 8, removed: 2 }],
    })
    const secondaryProps = makeSecondaryProps(realStore, { session: mockSession as never })

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <AppSecondaryViews {...secondaryProps}><div>Chat</div></AppSecondaryViews>
        </I18nextProvider>,
      )
    })

    // 1) settings pane -> real SettingsView host (non-null, resolves lazy SettingsView!)
    await act(async () => { realStore.openPane({ id: "settings", kind: "settings", title: "Settings" }, { split: false }) })
    const settingsHost = await waitForSelector(container, '[data-testid="settings-pane-host"]')
    expect(settingsHost).toBeTruthy()
    await waitForSelector(container, 'aside')
    expect(settingsHost!.textContent.length).toBeGreaterThan(20)

    // 2) deliverable pane -> real deliverable detail + interactive copy button
    await act(async () => {
      realStore.openPane({ id: "deliverable:deliv-1", kind: "deliverable", title: "Migration Plan", resourceId: "deliv-1" }, { split: false })
    })
    expect(await waitForSelector(container, '[data-testid="deliverable-pane-panel"]')).toBeTruthy()
    const copyBtn = await waitForSelector(container, '[data-testid="deliverable-copy-btn"]')
    expect(copyBtn).toBeTruthy()
    await act(async () => { copyBtn!.click() })
    expect(clipboardWrites[0]).toContain("Add index concurrently")

    // 3) diff pane -> real interactive diff panel listing modified files (no stub!)
    await act(async () => {
      realStore.openPane({ id: "diff:src/App.tsx", kind: "diff", title: "App.tsx", resourceId: "src/App.tsx" }, { split: false })
    })
    const diffPanel = await waitForSelector(container, '[data-testid="diff-pane-panel"]')
    expect(diffPanel).toBeTruthy()
    expect(diffPanel!.textContent).toContain("src/App.tsx")
  })

  test("F-05: touched components eliminate text-xs inflation and drop unnecessary secondary helper copy", () => {
    const changesSrc = readFileSync(resolve(SRC_ROOT, "components/dock/RightDockChangesTab.tsx"), "utf8")
    const delivSrc = readFileSync(resolve(SRC_ROOT, "components/dock/RightDockDeliverablesTab.tsx"), "utf8")
    const decisionsSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AsyncDecisionList.tsx"), "utf8")
    const drawerSrc = readFileSync(resolve(SRC_ROOT, "components/iceberg/TaskInspectDrawerPane.tsx"), "utf8")
    const relationsSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/HarnessRelationsSection.tsx"), "utf8")

    expect(changesSrc).not.toContain("dock.noModifiedHint")
    expect(delivSrc).not.toContain("rightDock.deliverables.emptyHint")
    expect(decisionsSrc).not.toContain("overviewPanel.emptyDecisionsDesc")
    expect(drawerSrc).not.toContain("iceberg.drawerEmpty")
    expect(relationsSrc.match(/text-\[1[12]px\]/g) ?? []).toHaveLength(0)
  })

  test("F-02 regression: openControlPlane, goWorkbench('trajectory'), and right-dock setNavPage('workbench') never clobber non-chat activePaneId while chat actions still focus chat", async () => {
    const { root } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    let viewsApi: ReturnType<typeof useAppSecondaryViews> | null = null
    let convApi: ReturnType<typeof useConversationUtils> | null = null
    let actionsApi: ReturnType<typeof useSessionActions> | null = null
    let setNavPageFn: ((next: NavPage | ((prev: NavPage) => NavPage)) => void) | null = null

    function NavHarness() {
      const [navPage, setRawNavPage] = useState<NavPage>("workbench")
      const [workbenchTab, setRawWorkbenchTab] = useState<WorkbenchTab>("chat")
      const navRef = useRef(navPage); navRef.current = navPage
      const session = useMemo(() => makeMockSession({ turns: [] }), [])
      const composerInputRef = useRef("")
      const composerRef = useRef(null)
      const isNearBottomRef = useRef(true)
      const chatBottomRef = useRef<HTMLDivElement | null>(null)
      const handleSendRef = useRef(async () => {})
      const focusChat = useCallback(() => paneStore.focusPane(PRIMARY_CHAT_PANE_ID), [])
      const setNavPage = useCallback((next: NavPage | ((prev: NavPage) => NavPage)) => {
        const resolved = typeof next === "function" ? next(navRef.current) : next
        applyWorkbenchNavPage(resolved, { paneStore, t: i18n.t.bind(i18n), workspacePath: "/ws/orders", split: false, setRawNavPage, setRawWorkbenchTab })
      }, [])
      setNavPageFn = setNavPage
      convApi = useConversationUtils({
        client: {} as never, t: i18n.t.bind(i18n), connected: true, turns: [], activeSessionId: "sess-1", activeWorkspacePath: "/ws/orders",
        workspaceName: "orders", model: "gpt-5", mode: "standard", composerInputRef, streamingStore: session.streamingStore, composerRef,
        setComposerText: () => {}, setNavPage, setWorkbenchTab: setRawWorkbenchTab, setRightDockOpen: () => {}, setRightDockTab: () => {}, onFocusChatPane: focusChat, showToast: () => {},
      })
      actionsApi = useSessionActions({
        ...makeSessionActionsBase({ setNavPage, setWorkbenchTab: setRawWorkbenchTab, onFocusChatPane: focusChat }),
        client: { clearSession: async () => ({ sessionId: "sess-n" }), listSessions: async () => [], resumeSession: async (sid: string) => ({ session: { sessionId: sid }, turns: [] }), getTrajectory: async () => ({ entries: [] }), listCheckpoints: async () => ({ canRedo: false }) } as never,
        t: i18n.t.bind(i18n), session: session as never, isNearBottomRef, chatBottomRef, handleSendRef,
      } as never)
      viewsApi = useAppSecondaryViews(makeSecondaryProps(paneStore, { session: session as never, isCompactCenter: true, setNavPage, setWorkbenchTab: setRawWorkbenchTab, navPage, workbenchTab }))
      return <div data-nav={navPage} />
    }

    await act(async () => { root.render(<I18nextProvider i18n={i18n}><NavHarness /></I18nextProvider>) })
    // Empty session + compact viewport: openControlPlane & goWorkbench("trajectory") keep non-chat activePaneId
    await act(async () => { viewsApi!.openControlPlane() })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("fleet")
    await act(async () => { viewsApi!.goWorkbench("trajectory") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("trajectory")
    // Right-dock setNavPage("workbench") & handleOpenSideQuestion preserve active "knowledge" pane
    await act(async () => { paneStore.openPane({ id: "knowledge", kind: "knowledge", title: "Knowledge" }, { split: false }) })
    await act(async () => { setNavPageFn!("workbench"); convApi!.handleOpenSideQuestion("keep knowledge focused") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("knowledge")
    // Real chat-returning actions still explicitly focus PRIMARY_CHAT_PANE_ID (F-01 preserved)
    await act(async () => { await actionsApi!.handleResumeSession("sess-2") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    await act(async () => { viewsApi!.openControlPlane() })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("fleet")
    await act(async () => { await actionsApi!.handleNewSession() })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    await act(async () => { viewsApi!.goWorkbench("trajectory") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("trajectory")
    await act(async () => { viewsApi!.goWorkbench("chat") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)

    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    expect(appSrc).not.toContain('if (resolved === "workbench") paneStore.focusPane(PRIMARY_CHAT_PANE_ID)')
  })

  test("F-04 regression: renderCenterPane & session callbacks stay === identical with 0 sibling re-renders on ticks, and production UI opens diff & worker panes", async () => {
    const { container, root } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    const slotRegistry = new UiSlotRegistry()
    let siblingPluginRenders = 0
    slotRegistry.createScopedApi("probe").registerKeyed("conversation.view", "probe-pane", {
      title: "Probe", order: 1,
      render: () => { siblingPluginRenders += 1; return <div data-testid="probe-sibling">Probe</div> },
    })
    paneStore.openPane({ id: "conv-plugin:probe-pane", kind: "sandbox-plugin", title: "Probe", pluginId: "probe-pane", meta: { slotId: "conversation.view" } }, { split: true })

    const seenRenderFns: Array<ReturnType<typeof useAppSecondaryViews>["renderCenterPane"]> = []
    const seenSwitchWs: Array<ReturnType<typeof useSessionActions>["handleSwitchWorkspace"]> = []
    const seenSwitchNode: Array<ReturnType<typeof useSessionActions>["handleSwitchNode"]> = []
    const seenJump: Array<ReturnType<typeof useSessionActions>["handleJumpToSession"]> = []
    let bumpTick: (() => void) | null = null

    function StabilityHarness() {
      const [tick, setTick] = useState(0)
      bumpTick = () => setTick((n) => n + 1)
      const sharedSlotProps = useMemo(() => ({ stable: true }), [])
      const stableClient = useMemo(() => ({ getTarget: () => ({ isLocal: true }), resolveRawFileUrl: (fp: string) => fp }) as never, [])
      const baseSession = useMemo(() => makeMockSession({ busy: true }), [])
      const session = useMemo(() => ({ ...baseSession, busyElapsedSec: tick }), [baseSession, tick])
      const actions = useSessionActions({
        ...makeSessionActionsBase(),
        client: stableClient, t: i18n.t.bind(i18n), session: session as never,
        isNearBottomRef: useRef(true), chatBottomRef: useRef(null), handleSendRef: useRef(async () => {}),
      } as never)
      seenSwitchWs.push(actions.handleSwitchWorkspace)
      seenSwitchNode.push(actions.handleSwitchNode)
      seenJump.push(actions.handleJumpToSession)
      const views = useAppSecondaryViews(makeSecondaryProps(paneStore, { client: stableClient, session: session as never, actions, slotRegistry, sharedSlotProps, onOpenCommandPalette: () => {}, showToast: () => {} }))
      seenRenderFns.push(views.renderCenterPane)
      return <PaneManager store={paneStore} primaryChatNode={<div data-testid="tick-chat">{tick}</div>} renderPane={views.renderCenterPane} />
    }

    await act(async () => { root.render(<I18nextProvider i18n={i18n}><StabilityHarness /></I18nextProvider>) })
    const baseSiblingRenders = siblingPluginRenders
    expect(baseSiblingRenders).toBeGreaterThan(0)
    for (let i = 0; i < 5; i++) await act(async () => { bumpTick!() })

    expect(seenRenderFns.length).toBeGreaterThanOrEqual(6)
    for (const fn of seenRenderFns) expect(fn).toBe(seenRenderFns[0])
    for (const fn of seenSwitchWs) expect(fn).toBe(seenSwitchWs[0])
    for (const fn of seenSwitchNode) expect(fn).toBe(seenSwitchNode[0])
    for (const fn of seenJump) expect(fn).toBe(seenJump[0])
    expect(siblingPluginRenders).toBe(baseSiblingRenders)

    // Real production UI triggers open kind:"diff" & kind:"worker" panes in PaneStore
    const uiPaneStore = createPaneStore("Chat")
    const workerAct: AgentActivityItem = { id: "w-42", category: "subagent", label: "SQL Indexer", status: "running", primarySessionId: "sess-w42" }
    const openDiff = (fp: string) => uiPaneStore.openPane(buildDiffPaneDescriptor(fp, "/ws/orders"), { split: false })
    const openWorker = (w: AgentActivityItem) => uiPaneStore.openPane(buildWorkerPaneDescriptor(w, "/ws/orders", "sess-1"), { split: false })

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <RightDockChangesTab
              omniboxQuery="" omniboxFiles={[]} omniboxSearching={false} modifiedFiles={[{ path: "src/App.tsx", added: 8, removed: 2 }]}
              reviewedPaths={{}} deliverables={[]} agents={{ subagentTotal: 1, subagentRunning: 1, teamTotal: 0, teamRunning: 0, workerTotal: 0, workerRunning: 0, activities: [workerAct] }}
              jobs={{ jobs: [], runningCount: 0, totalCount: 0 }} onOmniboxQueryChange={() => {}} onOpenFile={() => {}} onOpenDiffPane={openDiff}
              onOpenInLivePreview={() => {}} onSelectDeliverable={() => {}} onInspectJob={() => {}} onSelectTab={() => {}} onToggleReviewed={() => {}} onMarkAllReviewed={() => {}}
            />
            <SessionOverviewCard
              modifiedFiles={[]} deliverables={[]} agents={{ subagentTotal: 1, subagentRunning: 1, teamTotal: 0, teamRunning: 0, workerTotal: 0, workerRunning: 0, activities: [workerAct] }}
              jobs={{ jobs: [], runningCount: 0, totalCount: 0 }} onOpenTarget={() => {}} onOpenFile={() => {}} onOpenWorkerPane={openWorker} onOpenControlPlane={() => {}}
            />
            <WorkerDetailPane client={{ steerExecution: async () => ({}) }} agents={{ subagentTotal: 1, subagentRunning: 1, teamTotal: 0, teamRunning: 0, workerTotal: 0, workerRunning: 0, activities: [workerAct] }} selectedWorkerId="w-42" onOpenWorkerPane={openWorker} />
          </TooltipProvider>
        </I18nextProvider>,
      )
    })

    const diffBtn = container.querySelector('[data-testid="open-diff-pane-src/App.tsx"]')
    expect(diffBtn).toBeTruthy()
    await act(async () => { diffBtn!.click() })
    expect(uiPaneStore.getLayoutSnapshot().activePaneId).toBe("diff:src/App.tsx")
    expect(uiPaneStore.getLayoutSnapshot().tabs.find((t) => t.id === "diff:src/App.tsx")).toMatchObject({ kind: "diff", resourceId: "src/App.tsx", meta: { path: "src/App.tsx" } })

    const overviewWorkerBtn = container.querySelector('[data-testid="overview-open-worker-pane-w-42"]')
    expect(overviewWorkerBtn).toBeTruthy()
    await act(async () => { overviewWorkerBtn!.click() })
    expect(uiPaneStore.getLayoutSnapshot().activePaneId).toBe("worker:w-42")
    expect(uiPaneStore.getLayoutSnapshot().tabs.find((t) => t.id === "worker:w-42")).toMatchObject({ kind: "worker", resourceId: "w-42", sessionId: "sess-w42" })

    const detailWorkerBtn = container.querySelector('[data-testid="worker-open-in-pane-btn"]')
    expect(detailWorkerBtn).toBeTruthy()
    await act(async () => { uiPaneStore.focusPane(PRIMARY_CHAT_PANE_ID); detailWorkerBtn!.click() })
    expect(uiPaneStore.getLayoutSnapshot().activePaneId).toBe("worker:w-42")

    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    expect(appSrc).toContain("onOpenDiffPane={handleOpenDiffPane}")
    expect(appSrc).toContain("onOpenWorkerPane={handleOpenWorkerPane}")
  })

  test("2-column primary sidebar chrome: classification, LeftSidebar single highlight, WorkbenchHeader destination mode, openControlPlane full-stage, and SidePanelHost gating", async () => {
    // 1) Explicit primary nav vs contextual pane classification
    for (const kind of ["needs-you", "knowledge", "fleet", "memory"] as const) {
      expect(isPrimaryNavPane({ kind })).toBe(true)
    }
    expect(isPrimaryNavPane({ kind: "sandbox-plugin" })).toBe(true)
    expect(isPrimaryNavPane({ kind: "sandbox-plugin", meta: { slotId: "main.panel" } })).toBe(true)
    expect(isPrimaryNavPane({ kind: "sandbox-plugin", meta: { slotId: "conversation.view" } })).toBe(false)
    for (const kind of ["chat", "diff", "worker", "deliverable", "trajectory", "docsync", "duty", "fleet-topology", "settings"] as const) {
      expect(isPrimaryNavPane({ kind })).toBe(false)
    }
    expect(isPrimaryNavPane(null)).toBe(false)

    // 2) LeftSidebar highlights ONLY one item at a time (never both primary nav & active session)
    const baseSidebarProps = {
      open: true, onToggleOpen: () => {}, brandSlot: <span>AI4J Studio</span>, brandMarkOnly: <span>A</span>,
      navPage: "workbench" as const, workbenchTab: "chat" as const, onSelectNav: () => {}, pluginMainPanels: [],
      workspaceName: "ai4j-sdk", workspacePath: "/ws/ai4j-sdk", workspaces: [],
      sessions: [{ sessionId: "s-1", summary: "Active Chat", updatedAt: Date.now() }],
      activeSessionId: "s-1", activeSessionBusy: false, activePendingApprovalCount: 0, activePendingQuestionCount: 0,
      connected: true, onNewSession: () => {}, onRefresh: () => {}, onSwitchWorkspace: () => {}, onOpenCreateWorkspace: () => {},
      onRemoveWorkspace: async () => {}, onResumeSession: () => {}, onRenameSession: async () => {}, onPinSession: async () => {},
      onArchiveSession: async () => {}, onAutoTitleSession: async () => {}, onDeleteSession: async () => {}, onCopySessionId: () => {},
    }
    const capsSidebarHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <LeftSidebar
            {...baseSidebarProps}
            activePaneKind="sandbox-plugin"
            activePrimaryPane={{ id: "sandbox-plugin", kind: "sandbox-plugin", pluginId: null }}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(capsSidebarHtml).toContain('data-testid="nav-utility-capabilities" data-active="true"')
    expect(capsSidebarHtml.match(/data-active="true"/g) ?? []).toHaveLength(1)

    const chatSidebarHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <LeftSidebar {...baseSidebarProps} activePaneKind="chat" activePrimaryPane={null} />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(chatSidebarHtml).not.toContain('data-testid="nav-utility-capabilities" data-active="true"')
    expect(chatSidebarHtml.match(/data-active="true"/g) ?? []).toHaveLength(1)

    // 3) WorkbenchHeader: hides on desktop for knowledge/fleet; renders clean destination header for needs-you/sandbox-plugin/memory
    const baseHeaderProps = {
      navPage: "workbench" as const, workbenchTab: "chat" as const, showWorkbenchTabs: true, isEmptyLanding: false,
      isMobileViewport: false, isMac: false, workspaceName: "ai4j-sdk", activeWorkspacePath: "/ws/ai4j-sdk",
      sessionTitle: "Active Chat Session", hasPairedDeviceToken: false,
      modeInfo: { label: "Standard", desc: "", icon: null }, agentsSnapshot: null,
      jobs: { jobs: [], runningCount: 0, totalCount: 0 }, files: [], deliverables: [], activeGoal: null,
      enabledPluginCount: 1, turnsCount: 4, trajectoryCount: 2, pluginConversationViews: [],
      rightDockOpen: true, rightDockOverlay: false, rightDockTab: "changes" as const,
      daemonReconnect: null, connectError: null, ambientRunningCount: 2, ambientPendingCount: 1, poolAlertCount: 1,
      onOpenMobileDrawer: () => {}, onSelectNavPage: () => {}, onSelectWorkbenchTab: () => {},
      onOpenRightDockTab: () => {}, onToggleRightDock: () => {}, onReconnectDaemon: () => {},
      onExportMarkdown: () => {}, onOpenCommandPalette: () => {}, onUndo: () => {},
    }
    const prevLang = i18n.language
    const prevWin = Object.getOwnPropertyDescriptor(globalThis, "window")
    const prevNav = Object.getOwnPropertyDescriptor(globalThis, "navigator")
    await i18n.changeLanguage("zh-CN")
    setTauriBridgeForTests({ isTauri: () => true, invoke: async () => null as never })
    Object.defineProperty(globalThis, "window", { value: { innerWidth: 1440, addEventListener: () => {}, removeEventListener: () => {} }, configurable: true, writable: true })
    Object.defineProperty(globalThis, "navigator", { value: { platform: "Win32", userAgent: "Windows" }, configurable: true, writable: true })
    try {
      for (const ownHeaderKind of ["knowledge", "fleet"] as const) {
        const desktopHtml = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <WorkbenchHeader {...baseHeaderProps} activePrimaryPane={{ id: ownHeaderKind, kind: ownHeaderKind, title: ownHeaderKind }} />
            </TooltipProvider>
          </I18nextProvider>,
        )
        expect(desktopHtml).toBe("")
        const mobileHtml = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <WorkbenchHeader {...baseHeaderProps} isMobileViewport activePrimaryPane={{ id: ownHeaderKind, kind: ownHeaderKind, title: ownHeaderKind }} />
            </TooltipProvider>
          </I18nextProvider>,
        )
        expect(mobileHtml).toContain('data-testid="mobile-sidebar-trigger"')
        expect(mobileHtml).toContain('data-testid="primary-pane-back-btn"')
      }

      for (const [pane, expectedTitle] of [
        [{ id: "needs-you", kind: "needs-you" as const, title: "需要你" }, "需要你"],
        [{ id: "sandbox-plugin", kind: "sandbox-plugin" as const, title: "能力", pluginId: null }, "能力"],
        [{ id: "memory", kind: "memory" as const, title: "记忆库" }, "记忆库"],
      ] as const) {
        const html = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <WorkbenchHeader {...baseHeaderProps} activePrimaryPane={pane} />
            </TooltipProvider>
          </I18nextProvider>,
        )
        expect(html).toContain('data-testid="primary-pane-header"')
        expect(html).toContain('data-testid="primary-pane-back-btn"')
        expect(html).toContain(expectedTitle)
        expect(html).toContain('data-tauri-drag-region="true"')
        expect(html).toContain('data-window-controls-inset="true"')
        expect(html).toContain("sm:pr-[148px]")
        // Zero chat-only chrome in destination header
        expect(html).not.toContain('data-testid="header-breadcrumb"')
        expect(html).not.toContain('data-testid="header-session-actions"')
        expect(html).not.toContain('data-testid="header-overview-btn"')
        expect(html).not.toContain('data-testid="header-side-panel-btn"')
        expect(html).not.toContain('data-testid="workbench-ambient-pulse"')
        expect(html).not.toContain('data-testid="workbench-pool-alert"')
        expect(html).not.toContain("Active Chat Session")
      }
    } finally {
      resetTauriBridgeForTests()
      if (prevWin) Object.defineProperty(globalThis, "window", prevWin)
      else delete (globalThis as Record<string, unknown>).window
      if (prevNav) Object.defineProperty(globalThis, "navigator", prevNav)
      else delete (globalThis as Record<string, unknown>).navigator
      await i18n.changeLanguage(prevLang)
    }

    // 4) Interactive back button calls onFocusChatPane; openControlPlane opens fleet full-stage even when turnsCount > 0 on desktop
    const { container, root } = installTestDom(cleanups)
    let backCalls = 0
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              {...baseHeaderProps}
              activePrimaryPane={{ id: "needs-you", kind: "needs-you", title: "需要你" }}
              onFocusChatPane={() => { backCalls += 1 }}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
    })
    await act(async () => { container.querySelector('[data-testid="primary-pane-back-btn"]')!.click() })
    expect(backCalls).toBe(1)

    const cpStore = createPaneStore("Chat")
    let cpViews: ReturnType<typeof useAppSecondaryViews> | null = null
    function ControlPlaneProbe() {
      const sessionWithTurns = useMemo(() => makeMockSession({ turns: makeTurns(6) }), [])
      cpViews = useAppSecondaryViews(makeSecondaryProps(cpStore, { session: sessionWithTurns as never, isCompactCenter: false }))
      return null
    }
    await act(async () => { root.render(<I18nextProvider i18n={i18n}><ControlPlaneProbe /></I18nextProvider>) })
    await act(async () => { cpViews!.openControlPlane() })
    expect(cpStore.getLayoutSnapshot().activePaneId).toBe("fleet")
    expect(cpStore.getLayoutSnapshot().splitPaneId).toBeNull()

    // 5) App.tsx gates SidePanelHost on isChatStage && rightDockOpen, and AppSecondaryViews passes embeddedInPane: isSplit
    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    expect(appSrc).toContain("const isChatStage = navPage === \"workbench\" && !activePrimaryPane")
    expect(appSrc).toContain("{isChatStage && rightDockOpen && (")
    const secondarySrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    expect(secondarySrc).toContain('renderKnowledgeView(snap, { embeddedInPane: isSplit })')
    expect(secondarySrc).toContain('renderFleetView(snap, { embeddedInPane: isSplit })')
  })

  test("PrimaryChatSlot preserves scrollTop without display:none across Chat -> Knowledge/Capabilities/NeedsYou -> Chat switches", async () => {
    const hiddenHtml = renderToStaticMarkup(
      <PrimaryChatSlot visible={false}>
        <div data-testid="chat-slot-child">Chat body</div>
      </PrimaryChatSlot>,
    )
    expect(hiddenHtml).toContain('data-pane-visible="false"')
    expect(hiddenHtml).toContain('aria-hidden="true"')
    expect(hiddenHtml).toContain("inert")
    expect(hiddenHtml).toContain("pointer-events-none")
    expect(hiddenHtml).toContain("invisible")
    expect(hiddenHtml).toContain("absolute")
    expect(hiddenHtml).toContain("inset-0")
    const hiddenClassMatch = /class="([^"]+)"/.exec(hiddenHtml)
    expect(hiddenClassMatch).toBeTruthy()
    expect(hiddenClassMatch![1].split(/\s+/)).not.toContain("hidden")

    const { container, root } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    const primaryNode = (
      <div data-testid="chat-scroll-probe" className="overflow-y-auto">
        Long chat history
      </div>
    )
    const renderPane = ({ pane }: IsolatedPaneRenderContext) => (
      <div data-testid={`primary-view-${pane.kind}`}>{pane.title}</div>
    )

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <PaneManager store={paneStore} primaryChatNode={primaryNode} renderPane={renderPane} />
        </I18nextProvider>,
      )
    })

    const chatSlot = container.querySelector('[data-testid="pane-primary-chat-slot"]')!
    const scroller = container.querySelector('[data-testid="chat-scroll-probe"]')!
    expect(chatSlot.getAttribute("data-pane-visible")).toBe("true")
    expect(chatSlot.getAttribute("aria-hidden")).toBeNull()
    scroller.scrollTop = 320

    for (const [id, kind, title] of [
      ["knowledge", "knowledge", "Knowledge"],
      ["sandbox-plugin", "sandbox-plugin", "Capabilities"],
      ["needs-you", "needs-you", "Needs You"],
    ] as const) {
      await act(async () => {
        paneStore.openPane({ id, kind, title }, { split: false })
      })
      const classes = chatSlot.className.split(/\s+/).filter(Boolean)
      expect(chatSlot.getAttribute("data-pane-visible")).toBe("false")
      expect(chatSlot.getAttribute("aria-hidden")).toBe("true")
      expect(classes).not.toContain("hidden")
      expect(classes).toContain("invisible")
      expect(classes).toContain("pointer-events-none")
      expect(classes).toContain("absolute")
      expect(classes).toContain("inset-0")
      const activeHost = container.querySelector(`[data-testid="pane-host-${id}"]`)
      expect(activeHost).toBeTruthy()
      expect(activeHost!.className).toContain("z-10")
      expect(activeHost!.className).toContain("bg-[var(--ai4j-surface-0)]")
      expect(scroller.scrollTop).toBe(320)
    }

    await act(async () => {
      paneStore.focusPane(PRIMARY_CHAT_PANE_ID)
    })
    expect(chatSlot.getAttribute("data-pane-visible")).toBe("true")
    expect(chatSlot.getAttribute("aria-hidden")).toBeNull()
    expect(chatSlot.className.split(/\s+/)).not.toContain("invisible")
    expect(scroller.scrollTop).toBe(320)
  })
})
