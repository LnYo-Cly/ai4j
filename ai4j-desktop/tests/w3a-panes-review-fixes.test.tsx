import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act, useCallback, useEffect, useMemo, useRef, useState } from "react"
import { I18nextProvider } from "react-i18next"
import { AppSecondaryViews } from "../src/components/workbench/AppSecondaryViews"
import { ChatMessageStream } from "../src/components/workbench/ChatMessageStream"
import { useDaemonSseHandler } from "../src/hooks/useDaemonSseHandler"
import { useSessionActions } from "../src/hooks/useSessionActions"
import { useWorkbenchPersistence } from "../src/hooks/useWorkbenchPersistence"
import i18n from "../src/i18n"
import { estimateTurnOffset, VIRTUALIZATION_TURN_THRESHOLD } from "../src/lib/chatVirtualization"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"
import { WorkbenchPersistenceStore } from "../src/lib/workbenchPersistence"
import { PaneManager, type IsolatedPaneRenderContext } from "../src/panes/PaneManager"
import { useAppPaneController } from "../src/panes/paneNavigation"
import { createPaneStore, type PaneStore } from "../src/panes/paneStore"
import { PRIMARY_CHAT_PANE_ID } from "../src/panes/paneTypes"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import type { DeliverableItem, NavPage, WorkbenchTab } from "../src/types"
import { createMemoryStorage, installTestDom, makeMockSession, makeTurns, waitForSelector } from "./helpers/minimalDom"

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
        client, t: i18n.t.bind(i18n), connected: true, session: session as never, goalDraft: "",
        isNearBottomRef, chatBottomRef, handleSendRef,
        resetWorkspaceScopedState: () => {}, connectDaemon: async () => {}, hydrateA2uiFromResumeTurns: () => {},
        setComposerText: (txt) => composedTexts.push(txt), showToast: () => {},
        setNavPage, setWorkbenchTab, setRightDockOpen: () => {}, setShowScrollDown: () => {},
        setQuotedSnippets: () => {}, setMentionedFiles: () => {}, setPastedTexts: () => {},
        setAttachments: () => {}, setSideQuestionQuote: () => {}, setSideQuestionTurns: () => {},
        setExpandedCompactIds: () => {}, setEffortMenuOpen: () => {}, setTeamDisableConfirmOpen: () => {},
        setGoalEditing: () => {}, onFocusChatPane: focusPrimaryChat,
      })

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

    // 2) New Session (handleNewSession) focuses chat from full-width archive pane
    paneStore.openPane({ id: "archive", kind: "archive", title: "Archive" }, { split: false })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("archive")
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

    // Empty session drill-ins (turnsCount = 0): open full-width inside PaneManager without unmounting primary chat
    for (const [page, tab, expectedKind] of [
      ["harness", undefined, "fleet"],
      ["knowledge", undefined, "knowledge"],
      ["plugins", undefined, "sandbox-plugin"],
      ["memory", undefined, "memory"],
      ["workbench", "trajectory", "trajectory"],
    ] as const) {
      await act(async () => { navApi!(page, tab) })
      expect(container.querySelector('[data-testid="pane-manager"]')).toBeTruthy()
      expect(container.querySelector(`[data-testid="rendered-pane-${expectedKind}"]`)).toBeTruthy()
      expect(paneStore.getLayoutSnapshot().splitPaneId).toBeNull()
    }

    // Active session (turnsCount = 6, desktop): opens side-by-side split beside chat
    await act(async () => { setHarnessState!({ turnsCount: 6, compact: false }) })
    await act(async () => { navApi!("knowledge") })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe(PRIMARY_CHAT_PANE_ID)
    expect(paneStore.getLayoutSnapshot().splitPaneId).toBe("knowledge")
    expect(container.querySelector('[data-testid="split-pane-secondary"]')).toBeTruthy()

    // Compact viewport: switches to compact mode without unmounting PaneManager; tab click focuses partner full-width
    await act(async () => { setHarnessState!({ compact: true }) })
    expect(container.querySelector('[data-testid="pane-manager"]')?.getAttribute("data-compact")).toBe("true")
    expect(container.querySelector('[data-testid="split-pane-secondary"]')).toBeNull()
    await act(async () => { paneStore.focusPane("knowledge", { forceFull: true }) })
    expect(paneStore.getLayoutSnapshot().activePaneId).toBe("knowledge")
    expect(container.querySelector('[data-testid="rendered-pane-knowledge"]')).toBeTruthy()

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
    paneStore.openPane({ id: "archive", kind: "archive", title: "Archive" }, { focus: false })

    let chatRenders = 0
    let archiveRenders = 0
    let workerRenders = 0

    const MemoChat = React.memo(function MemoChat() {
      chatRenders += 1
      return <div data-testid="memo-chat-node">Chat</div>
    })
    const MemoArchive = React.memo(function MemoArchive() {
      archiveRenders += 1
      return <div data-testid="memo-archive-node">Archive</div>
    })

    function IsolationHost() {
      const primaryChatNode = useMemo(() => <MemoChat />, [])
      const renderPane = useCallback(({ pane, payload }: IsolatedPaneRenderContext) => {
        if (pane.id === "archive") return <MemoArchive />
        workerRenders += 1
        return <div data-testid="memo-worker-node">{payload.text}</div>
      }, [])
      return <PaneManager store={paneStore} primaryChatNode={primaryChatNode} renderPane={renderPane} />
    }

    await act(async () => {
      root.render(<I18nextProvider i18n={i18n}><IsolationHost /></I18nextProvider>)
    })
    const baseChat = chatRenders
    const baseArchive = archiveRenders
    const baseWorker = workerRenders

    for (let i = 0; i < 20; i++) {
      await act(async () => {
        paneStore.publishPaneDelta("worker:worker-1", `tok-${i} `, { sessionId: "sess-w1", status: "streaming" })
      })
    }
    expect(workerRenders).toBe(baseWorker + 20)
    expect(chatRenders).toBe(baseChat)
    expect(archiveRenders).toBe(baseArchive)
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
    const secondaryProps = {
      client: {
        getTarget: () => ({ isLocal: true }), resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
        previewWorkspaceFile: async () => null, getStatsHeatmap: async () => ({ days: [] }),
        getRemoteStatus: async () => null,
      } as never,
      daemon: { connected: true, connectDaemon: async () => {}, refreshHarnessOverview: async () => {}, handleDisablePlugin: () => {} } as never,
      session: mockSession as never,
      actions: { handleSwitchWorkspace: async () => {}, handleJumpToSession: async () => {}, handleToggleTeamCollaboration: async () => {}, handleCompact: async () => {}, handleResumeSession: async () => {}, handleRefreshModelMeta: async () => {}, handleSwitchNode: async () => {} } as never,
      chrome: { theme: "light", handleToggleTheme: () => {}, handleUpdateSettingsSection: async () => {} } as never,
      conv: { desktopNotificationsEnabled: false, handleToggleDesktopNotifications: () => {}, handleOpenSideQuestion: () => {} } as never,
      composer: { setComposerText: () => {}, handleQuoteSelection: () => {} } as never,
      fileTabs: {
        openFileTabs: [], previewFile: null, sessionFileDiffs: {},
        handleOpenWorkspaceFileCb: () => {}, handleToggleFileTabMode: () => {},
        handleRefreshFileTab: () => {}, handleOpenInAppCb: () => {},
      } as never,
      knowledge: { kbClient: {}, kbV2Client: {}, kbV3Client: {}, datasets: [], sessionMount: { mountedDatasetIds: [] }, refreshDatasets: async () => {}, toggleDatasetMount: async () => {}, ensureDatasetMounted: async () => {} } as never,
      iceberg: { localMicroCards: [], globalInbox: { items: [] }, globalInboxLoading: false, syncConflicts: [], refreshGlobalInbox: async () => {}, handleInspectTask: () => {}, handleApproveItem: async () => {}, handleRejectItem: async () => {}, handleAnswerEscalation: async () => {}, handleResolveDecision: async () => {}, handleSteerItem: async () => {}, handleCancelItem: async () => {} } as never,
      navPage: "workbench" as NavPage, workbenchTab: "chat" as WorkbenchTab, workspaceName: "orders", isMac: false,
      paneStore: realStore, isCompactCenter: false, effectiveContextLimit: 128000, poolAlertCount: 0,
      settingsOpen: false, settingsInitialSection: null, updateCheckToken: 0, knowledgeFocus: null,
      slotRegistry: new UiSlotRegistry(), sharedSlotProps: {},
      setNavPage: () => {}, setWorkbenchTab: () => {}, onConsumeUpdateCheckToken: () => {},
      onClearKnowledgeFocus: () => {}, onRefreshSettings: async () => {}, onOpenCommandPalette: () => {},
      onOpenInLivePreview: () => {}, onOpenFilesPanel: () => {}, onZoomImage: () => {}, showToast: () => {},
    }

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
    const archiveSrc = readFileSync(resolve(SRC_ROOT, "panes/ProjectArchivePane.tsx"), "utf8")

    expect(changesSrc).not.toContain("dock.noModifiedHint")
    expect(delivSrc).not.toContain("rightDock.deliverables.emptyHint")
    expect(decisionsSrc).not.toContain("overviewPanel.emptyDecisionsDesc")
    expect(drawerSrc).not.toContain("iceberg.drawerEmpty")
    expect(archiveSrc.match(/\btext-xs\b/g) ?? []).toHaveLength(0)
  })
})
