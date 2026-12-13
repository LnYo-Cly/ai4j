import { AlertTriangle, Loader2 } from "lucide-react"
import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { toast as sonnerToast } from "sonner"
import { DesktopDaemonClient } from "@/api/client"
import { createGitWorktreeClient } from "@/api/gitWorktreeClient"
import type { A2uiTurnCallbacks } from "@/components/a2ui/A2uiTurnSurfaces"
import type { ChatProcessMode } from "@/components/ai/AgentBlocks"
import { normalizeModeKey } from "@/components/ai/ComposerParts"
import { GitHubPreviewProvider } from "@/components/ai/GitHubRefCard"
import type { InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { LeftSidebar } from "@/components/LeftSidebar"
import { SETTINGS_MODELS_ID } from "@/components/settings/settingsIds"
import { ResizeHandle } from "@/components/ui/resize-handle"
import { handleTitlebarMouseDown, WindowControls } from "@/components/WindowControls"
import { AppModalsHost, type AppModalsState, type LightboxImageTarget } from "@/components/workbench/AppModalsHost"
import { AppSecondaryViews } from "@/components/workbench/AppSecondaryViews"
import { EmptyLandingHero } from "@/components/workbench/EmptyLandingHero"
import { FloatingComposerCard } from "@/components/workbench/FloatingComposerCard"
import { GitWorktreePopover } from "@/components/workbench/GitWorktreePopover"
import { MobileSidebarDrawer } from "@/components/workbench/MobileWorkbenchOverlays"
import { BrandMark, modeDisplay } from "@/components/workbench/studioMeta"
import { useMobileViewport } from "@/components/workbench/useMobileViewport"
import { WorkbenchHeader } from "@/components/workbench/WorkbenchHeader"
import { WorkspacePickerPopover } from "@/components/workbench/WorkspacePickerPopover"
import { useA2uiSurfaces } from "@/hooks/useA2uiSurfaces"
import { useAppSessionState } from "@/hooks/useAppSessionState"
import { useTrayCheckUpdateListener } from "@/hooks/useAppUpdate"
import { useComposerController, type ComposerSlashActions } from "@/hooks/useComposerController"
import { useComposerKnowledgeDrop } from "@/hooks/useComposerKnowledgeDrop"
import { useConversationUtils } from "@/hooks/useConversationUtils"
import { useDaemonConnection } from "@/hooks/useDaemonConnection"
import { useDaemonSseHandler } from "@/hooks/useDaemonSseHandler"
import { useIcebergWorkbench } from "@/hooks/useIcebergWorkbench"
import { useKnowledgeState } from "@/hooks/useKnowledgeState"
import { useSessionActions } from "@/hooks/useSessionActions"
import { useRightDockFocusState, useShellChrome } from "@/hooks/useShellChrome"
import { useWorkbenchPersistence } from "@/hooks/useWorkbenchPersistence"
import { useWorkspaceFileTabs } from "@/hooks/useWorkspaceFileTabs"
import { NO_PROJECT_WORKSPACE_ID, resolveDisplayWorkspaceName, sanitizeSessionTitle } from "@/lib/sessionTitle"
import { createAutoRevealSnapshot, detectAutoRevealTarget, executeSyncConflictResolution, mergeInboxItems, type AsyncSyncConflictItem, type ConflictResolutionOptions, type SyncConflictResolution } from "@/lib/workbenchOverview"
import { buildSyncConflictMessages, hasSessionGoalInteraction, useAppPaneController } from "@/panes/paneNavigation"
import { SlotHocView, SlotSingleView, UiSlotRegistry, type KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { BackgroundJobItem, DeliverableItem, NavPage, RightDockTab, SessionSnapshot, SkillItem, WorkbenchTab } from "@/types"
import type { KnowledgeCitationItem, KnowledgeFocusTarget } from "@/types/knowledge"

const ChatMessageStream = lazy(() => import("@/components/workbench/ChatMessageStream").then((m) => ({ default: m.ChatMessageStream })))
const ComposerInteractionCards = lazy(() => import("@/components/workbench/ComposerInteractionCards").then((m) => ({ default: m.ComposerInteractionCards })))
const SessionOverviewCard = lazy(() => import("@/components/workbench/SessionOverviewCard").then((m) => ({ default: m.SessionOverviewCard })))
const SidePanelHost = lazy(() => import("@/components/workbench/SidePanelHost").then((m) => ({ default: m.SidePanelHost })))

const ACTIVE_EXEC_STATUSES = new Set(["RUNNING", "LEASED", "ACTIVE", "READY"])
const INIT_MODALS: AppModalsState = { createWs: false, palette: false, shortcuts: false, distill: false, teamDisable: false, effort: false, overview: false }
const NOOP = () => {}
const NOOP_ASYNC = async () => {}

export default function App() {
  const { t } = useTranslation()
  const clientRef = useRef<DesktopDaemonClient | null>(null)
  if (!clientRef.current) clientRef.current = new DesktopDaemonClient()
  const client = clientRef.current
  const gitWorktreeClient = useMemo(() => createGitWorktreeClient(client), [client])
  const slotRegistryRef = useRef<UiSlotRegistry | null>(null)
  if (!slotRegistryRef.current) slotRegistryRef.current = new UiSlotRegistry()
  const slotRegistry = slotRegistryRef.current
  const [slotRevision, setSlotRevision] = useState(0)
  useEffect(() => slotRegistry.subscribe(() => setSlotRevision((v) => v + 1)), [slotRegistry])

  const isMac = useMemo(() => typeof navigator !== "undefined" && /Mac|iPhone|iPad/i.test(navigator.platform || navigator.userAgent), [])
  const showToast = useCallback((msg: string) => { sonnerToast(msg, { duration: 2800 }) }, [])
  const runToast = useCallback(async (fn: () => Promise<void>, okMsg: string) => {
    try {
      await fn()
      showToast(okMsg)
    } catch (err) { showToast(err instanceof Error ? err.message : String(err)) }
  }, [showToast])

  const [sidebarOpen, setSidebarOpen] = useState(() => (typeof window === "undefined" ? true : window.innerWidth >= 860))
  const [navPage, setRawNavPage] = useState<NavPage>("workbench")
  const navPageRef = useRef<NavPage>(navPage)
  navPageRef.current = navPage
  const [settingsModalOpen, setSettingsModalOpen] = useState(false)
  const [workbenchTab, setWorkbenchTab] = useState<WorkbenchTab>("chat")
  const { rightDockOpen, setRightDockOpen, restoreTriggerFocus } = useRightDockFocusState(false)
  const [rightDockTab, setRightDockTab] = useState<RightDockTab>("changes")
  const [dockFocus, setDockFocus] = useState<{ workerId: string | null; inspectJob: BackgroundJobItem | null; decisionsScope: "workspace" | "all" }>({ workerId: null, inspectJob: null, decisionsScope: "workspace" })
  const [settingsInitialSection, setSettingsInitialSection] = useState<string | null>(null)
  const [capabilitiesInitialTab, setCapabilitiesInitialTab] = useState<"plugins" | "mcp" | "automation" | "identities">("plugins")
  const [updateCheckToken, setUpdateCheckToken] = useState(0)
  const [modals, setModals] = useState<AppModalsState>(INIT_MODALS)
  const [editingWorkspace, setEditingWorkspace] = useState<SessionSnapshot | null>(null)
  const [lightboxImage, setLightboxImage] = useState<LightboxImageTarget | null>(null)
  const [knowledgeFocus, setKnowledgeFocus] = useState<KnowledgeFocusTarget | null>(null)
  const [pendingHighRiskApproval, setPendingHighRiskApproval] = useState<{ approvalId: string; decision: "allow" | "always" } | null>(null)
  const [questionDraft, setQuestionDraft] = useState("")
  const [goalUi, setGoalUi] = useState({ editing: false, draft: "" })

  const setNavPage = useCallback((next: NavPage | ((prev: NavPage) => NavPage)) => {
    const resolved = typeof next === "function" ? next(navPageRef.current) : next
    if (resolved === "settings") {
      setSettingsModalOpen(true)
      return
    }
    if (resolved === "models") {
      setSettingsInitialSection(SETTINGS_MODELS_ID)
      setSettingsModalOpen(true)
      return
    }
    setSettingsModalOpen(false)
    setSettingsInitialSection(null)
    setRawNavPage(resolved)
  }, [])
  const closeSettingsModal = useCallback(() => {
    setSettingsModalOpen(false)
    setSettingsInitialSection(null)
  }, [])

  const setModal = useCallback(<K extends keyof AppModalsState>(k: K, val: boolean) => setModals((m) => (m[k] === val ? m : { ...m, [k]: val })), [])
  const makeModalSetter = useCallback(<K extends keyof AppModalsState>(k: K) => (v: boolean | ((p: boolean) => boolean)) => setModals((m) => ({ ...m, [k]: typeof v === "function" ? v(m[k]) : v })), [])
  const setCommandPaletteOpen = useMemo(() => makeModalSetter("palette"), [makeModalSetter])
  const setShortcutsModalOpen = useMemo(() => makeModalSetter("shortcuts"), [makeModalSetter])
  const setEffortMenuOpen = useMemo(() => makeModalSetter("effort"), [makeModalSetter])
  const setTeamDisableConfirmOpen = useMemo(() => makeModalSetter("teamDisable"), [makeModalSetter])
  const setGoalEditing = useCallback((v: boolean | ((p: boolean) => boolean)) => setGoalUi((g) => ({ ...g, editing: typeof v === "function" ? v(g.editing) : v })), [])
  const clearKnowledgeFocus = useCallback(() => setKnowledgeFocus(null), [])
  useEffect(() => { if (!settingsModalOpen && settingsInitialSection) setSettingsInitialSection(null) }, [settingsModalOpen, settingsInitialSection])
  useTrayCheckUpdateListener(useCallback(() => {
    setSettingsModalOpen(true)
    setUpdateCheckToken((n) => n + 1)
  }, []))

  const composerRef = useRef<InlineTokenComposerHandle | null>(null)
  const composerInputRef = useRef("")
  const setComposerTextRef = useRef<(nextText: string, caretPos?: "start" | "end") => void>(NOOP)
  const clearPersistedDraftRef = useRef<() => void>(NOOP)
  const handleSseEventRef = useRef<(event: string, data: Record<string, unknown>) => void>(NOOP)
  const handleNewSessionRef = useRef<() => void>(NOOP)
  const handleSendRef = useRef<(overrideText?: string) => Promise<void>>(NOOP_ASYNC)
  const handleSwitchWorkspaceRef = useRef<(wsPath: string) => Promise<void>>(NOOP_ASYNC)
  const onResetAuxStateRef = useRef<() => void>(NOOP)
  const slashActionsRef = useRef<ComposerSlashActions>({ onNewSession: NOOP_ASYNC, onUndo: NOOP_ASYNC, onExportMarkdown: NOOP_ASYNC, onCompact: NOOP_ASYNC, onTogglePlanMode: NOOP_ASYNC, onModeChange: NOOP_ASYNC, onShowSecretEntry: NOOP })

  const session = useAppSessionState(client, slotRegistry)
  const workspaceName = resolveDisplayWorkspaceName(session.rawWorkspaceName, t("appWave3.defaultWorkspace"))
  const a2ui = useA2uiSurfaces({ transport: client, onToast: showToast, onFollowupMessage: useCallback((txt: string) => setComposerTextRef.current(txt, "end"), []) })
  const a2uiTurnCallbacks = useMemo<A2uiTurnCallbacks>(() => ({ busyAction: a2ui.busyAction, onUpdatePath: a2ui.handleUpdatePath, onAction: a2ui.handleAction, onRpc: a2ui.handleRpc }), [a2ui.busyAction, a2ui.handleUpdatePath, a2ui.handleAction, a2ui.handleRpc])
  useEffect(() => {
    a2ui.resetSurfaces()
    void a2ui.hydrateSurfaces()
  }, [session.activeWorkspacePath, session.activeSessionId, a2ui.hydrateSurfaces, a2ui.resetSurfaces])

  const daemon = useDaemonConnection({ client, t, slotRegistry, session, handleSseEventRef, hydrateA2uiFromResumeTurns: a2ui.hydrateFromResumeTurns, onResetAuxState: useCallback(() => onResetAuxStateRef.current(), []), setRightDockOpen, showToast })
  const knowledge = useKnowledgeState({ client, connected: daemon.connected, activeSessionId: session.activeSessionId, workspacePath: session.activeWorkspacePath, onToast: showToast })
  useEffect(() => { if (session.trajectory.length > 0) knowledge.rehydrateFromTrajectory(session.trajectory) }, [session.trajectory, knowledge.rehydrateFromTrajectory])

  const openControlPlane = useCallback(() => {
    setNavPage("harness")
    void daemon.refreshHarnessOverview()
  }, [daemon.refreshHarnessOverview])
  const openDock = useCallback((tgt: RightDockTab, before?: () => void) => {
    before?.()
    setRightDockTab(tgt)
    setRightDockOpen(true)
  }, [])
  const navigateTo = useCallback((page: NavPage, before?: () => void) => {
    before?.()
    setNavPage(page)
  }, [])
  const goToChat = useCallback((before?: () => void) => {
    setNavPage("workbench")
    setWorkbenchTab("chat")
    before?.()
  }, [])

  const iceberg = useIcebergWorkbench({
    client, activeWorkspacePath: session.activeWorkspacePath, activeWorkspaceName: workspaceName, activeSessionId: session.activeSessionId, sessions: session.sessions, harnessOverview: session.harnessOverview,
    onRefreshHarnessOverview: daemon.refreshHarnessOverview, onSelectWorkspace: useCallback((wsPath: string) => handleSwitchWorkspaceRef.current(wsPath), []),
    onOpenHarnessDrawer: useCallback(() => openDock("task", () => setNavPage("workbench")), [openDock]), onOpenControlPlane: openControlPlane,
  })
  const conv = useConversationUtils({
    client, t, connected: daemon.connected, turns: session.turns, activeSessionId: session.activeSessionId, activeWorkspacePath: session.activeWorkspacePath,
    workspaceName, model: session.model, mode: session.mode, composerInputRef, streamingStore: session.streamingStore, composerRef,
    setComposerText: useCallback((txt: string, pos?: "start" | "end") => setComposerTextRef.current(txt, pos), []),
    setNavPage, setWorkbenchTab, setRightDockOpen, setRightDockTab, showToast,
  })
  const composer = useComposerController({
    client, t, connected: daemon.connected, session, datasets: knowledge.datasets, composerRef, isNearBottomRef: conv.isNearBottomRef,
    slashActionsRef, ensureDatasetMounted: knowledge.ensureDatasetMounted, maybeRequestNotificationPermission: conv.maybeRequestNotificationPermission,
    showToast, setNavPage, setWorkbenchTab, setRightDockTab, setRightDockOpen, setShowScrollDown: conv.setShowScrollDown,
    onClearPersistedDraft: useCallback(() => clearPersistedDraftRef.current(), []),
  })
  composerInputRef.current = composer.input
  setComposerTextRef.current = composer.setComposerText
  handleSendRef.current = composer.handleSend

  const actions = useSessionActions({
    client, t, connected: daemon.connected, session, goalDraft: goalUi.draft, isNearBottomRef: conv.isNearBottomRef, chatBottomRef: conv.chatBottomRef,
    handleSendRef, resetWorkspaceScopedState: daemon.resetWorkspaceScopedState, connectDaemon: daemon.connectDaemon, hydrateA2uiFromResumeTurns: a2ui.hydrateFromResumeTurns,
    setComposerText: composer.setComposerText, showToast, setNavPage, setWorkbenchTab, setRightDockOpen, setShowScrollDown: conv.setShowScrollDown,
    setQuotedSnippets: composer.setQuotedSnippets, setMentionedFiles: composer.setMentionedFiles, setPastedTexts: composer.setPastedTexts,
    setAttachments: composer.setAttachments, setSideQuestionQuote: conv.setSideQuestionQuote, setSideQuestionTurns: conv.setSideQuestionTurns,
    setExpandedCompactIds: conv.setExpandedCompactIds, setEffortMenuOpen, setTeamDisableConfirmOpen, setGoalEditing,
  })
  handleNewSessionRef.current = () => { void actions.handleNewSession() }
  handleSwitchWorkspaceRef.current = actions.handleSwitchWorkspace
  slashActionsRef.current = {
    onNewSession: actions.handleNewSession, onUndo: actions.handleUndo, onExportMarkdown: conv.exportConversationMarkdown,
    onCompact: actions.handleCompact, onTogglePlanMode: actions.handleTogglePlanMode, onModeChange: actions.handleModeChange,
    onShowSecretEntry: () => iceberg.setShowSecretEntryCard(true),
  }

  const chrome = useShellChrome({
    client, t, connected: daemon.connected, busy: session.busy, sidebarOpen, rightDockOpen, onRestoreTriggerFocus: restoreTriggerFocus, settings: session.settings, setSettings: session.set.setSettings,
    commandPaletteOpen: modals.palette, setCommandPaletteOpen, shortcutsModalOpen: modals.shortcuts, setShortcutsModalOpen,
    hasBlockingModalOpen: Boolean(settingsModalOpen || modals.createWs || modals.teamDisable || actions.rewindDialogTarget || actions.forkDialogTarget || lightboxImage),
    setNavPage, setRightDockOpen, setRightDockTab, setSideQuestionQuote: conv.setSideQuestionQuote, setSideQuestionFocusSignal: conv.setSideQuestionFocusSignal,
    chatScrollRef: conv.chatScrollRef, composerRef, handleNewSessionRef, flushAllStreamingToTurns: session.flushAllStreamingToTurns, showToast,
  })
  const sidePanelModalActive = navPage === "workbench" && rightDockOpen && chrome.isSidePanelModal
  const isMobile = useMobileViewport()
  useEffect(() => {
    if (!isMobile) {
      chrome.setMobileDrawerOpen(false)
      setModal("overview", false)
    }
  }, [isMobile, chrome.setMobileDrawerOpen, setModal])

  const fileTabs = useWorkspaceFileTabs({
    client, t, connected: daemon.connected, activeWorkspacePath: session.activeWorkspacePath, turns: session.turns, deliverables: session.deliverables,
    rightDockTab, maxRightDockWidth: chrome.maxRightDockWidth, setRightDockOpen, setRightDockTab, setRightDockWidth: chrome.rightDockPane.setSize,
    setSelectedDeliverable: session.set.setSelectedDeliverable, showToast,
    onWorkspaceReset: useCallback(() => { composer.clearComposer(); conv.setSideQuestionQuote(null) }, [composer.clearComposer, conv.setSideQuestionQuote]),
  })
  const persistence = useWorkbenchPersistence({
    workspacePath: session.activeWorkspacePath, sessionId: session.activeSessionId, appBooting: daemon.appBooting,
    composerInput: composer.input, composerRef, setComposerText: composer.setComposerText, chatScrollRef: conv.chatScrollRef,
    isNearBottomRef: conv.isNearBottomRef, setShowScrollDown: conv.setShowScrollDown, turnsCount: session.turns.length,
  })
  clearPersistedDraftRef.current = persistence.clearPersistedDraft
  const composerDrop = useComposerKnowledgeDrop({
    active: navPage === "workbench" && workbenchTab === "chat", connected: daemon.connected, isLocalTarget: client.getTarget().isLocal,
    kbClient: knowledge.kbClient, datasets: knowledge.datasets, refreshDatasets: knowledge.refreshDatasets, ensureDatasetMounted: knowledge.ensureDatasetMounted,
    onAttachChatFiles: composer.handleFilePick, onAppendAttachments: (blocks) => composer.setAttachments((prev) => [...prev, ...blocks]), onToast: showToast,
  })
  handleSseEventRef.current = useDaemonSseHandler({
    client, t, session, workspaceName, handleA2uiSseEvent: a2ui.handleA2uiSseEvent, handleKnowledgeTurnStarted: knowledge.handleTurnStarted,
    handleKnowledgeTurnFinished: knowledge.handleTurnFinished, recordKnowledgeCitations: knowledge.recordTurnCitations,
    refreshGlobalInbox: iceberg.refreshGlobalInbox, sendDesktopNotification: conv.sendDesktopNotification, showToast, setRightDockTab, setRightDockOpen,
  })
  onResetAuxStateRef.current = () => {
    fileTabs.setPreviewFile(null); conv.setActiveMinimapTurnId(null); conv.setExpandedCompactIds({})
    composer.setAtFiles([]); composer.setPastedTexts([]); setModal("overview", false)
  }

  const handleRegenerateTurn = useCallback((prompt: string) => { void handleSendRef.current(prompt) }, [])
  const handleContinueErrorTurn = useCallback(() => { void handleSendRef.current("请继续完成上一轮未完成的步骤") }, [])
  const { setSelectedDeliverable } = session.set
  const { setActiveCitationTarget } = knowledge
  const handleReviewChanges = useCallback(() => openDock("changes"), [openDock])
  const handlePreviewDeliverable = useCallback((item: DeliverableItem) => openDock("deliverables", () => setSelectedDeliverable(item)), [openDock, setSelectedDeliverable])
  const resolveKnowledgeMediaUrl = useCallback((url: string) => knowledge.kbClient.resolveMediaUrl(url), [knowledge.kbClient])
  const handleOpenKnowledgeCitation = useCallback((citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => openDock("knowledge", () => setActiveCitationTarget({ citation, allCitations: all })), [openDock, setActiveCitationTarget])

  const revealScopeKey = `${session.activeWorkspacePath || ""}::${session.activeSessionId || ""}`
  const autoRevealRef = useRef({ scope: revealScopeKey, snap: createAutoRevealSnapshot(session.deliverables, session.files) })
  useEffect(() => {
    const nextSnap = createAutoRevealSnapshot(session.deliverables, session.files)
    if (autoRevealRef.current.scope !== revealScopeKey) { autoRevealRef.current = { scope: revealScopeKey, snap: nextSnap }; return }
    const hit = detectAutoRevealTarget(autoRevealRef.current.snap, session.deliverables, session.files)
    autoRevealRef.current.snap = nextSnap
    if (hit && navPage === "workbench" && !rightDockOpen) openDock(hit.target, hit.deliverable ? () => setSelectedDeliverable(hit.deliverable!) : undefined)
  }, [revealScopeKey, session.deliverables, session.files, navPage, rightDockOpen, openDock, setSelectedDeliverable])
  const overviewPendingItems = useMemo(() => mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items), [iceberg.localMicroCards, iceberg.globalInbox.items])
  const openKnowledgeDoc = useCallback((datasetId: string, documentId: string, focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null }) => {
    setKnowledgeFocus({ datasetId, documentId, chunkId: focus?.chunkId ?? null, startOffset: focus?.startOffset ?? null, endOffset: focus?.endOffset ?? null })
    void knowledge.refreshDatasets()
    setNavPage("knowledge")
  }, [knowledge.refreshDatasets])
  const handleResolveConflict = useCallback(async (conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution, options?: ConflictResolutionOptions) => {
    const activeExec = (session.harnessOverview?.executions ?? []).find((ex) => ex.taskId === conflict.taskId && ACTIVE_EXEC_STATUSES.has((ex.status || "").toUpperCase()))
    return executeSyncConflictResolution(conflict, resolution, {
      gitClient: gitWorktreeClient, daemonClient: client, activeExecutionId: activeExec?.executionId ?? null,
      refreshAll: async () => { await Promise.all([daemon.refreshHarnessOverview(), iceberg.refreshGlobalInbox()]) },
      openControlPlane, inspectTask: (tid) => void iceberg.handleInspectTask({ taskId: tid, workspacePath: conflict.workspacePath ?? session.activeWorkspacePath, source: "local" }), showToast,
      messages: buildSyncConflictMessages(t),
    }, options)
  }, [client, daemon, gitWorktreeClient, iceberg, openControlPlane, session.activeWorkspacePath, session.harnessOverview?.executions, showToast, t])
  const poolAlerts = session.harnessOverview?.runtimePool?.activeAlerts ?? []
  const rawProcMode = session.settings?.values?.general?.chatProcessMode
  const chatProcessMode: ChatProcessMode = rawProcMode === "standard" || rawProcMode === "detailed" || rawProcMode === "expanded" ? rawProcMode : "concise"
  const rawWidthPct = Number(session.settings?.values?.general?.transcriptWidthPercent ?? 64)
  const readingMaxWidthPx = Math.round(640 + (((Number.isFinite(rawWidthPct) ? Math.max(50, Math.min(90, rawWidthPct)) : 64) - 50) / 40) * 380)
  const skillsByName = useMemo(() => new Map(session.skills.filter((s) => s.name).map((s) => [s.name.toLowerCase(), s] as [string, SkillItem])), [session.skills])
  const activeApproval = session.approvals[0] ?? null
  const activeQuestion = activeApproval ? null : (session.questions[0] ?? null)
  const effectiveContextLimit = Math.max(1024, session.activeModelMeta?.contextWindow || session.stats.contextLimit || 128000)
  const modeKey = normalizeModeKey(session.mode)
  const modeInfo = { label: t(`modes.${modeKey}.label`), desc: t(`modes.${modeKey}.desc`), icon: modeDisplay(modeKey).icon }
  const isEmptyLanding = navPage === "workbench" && workbenchTab === "chat" && session.turns.length === 0 && !session.busy
  const showWorkbenchTabs = navPage === "workbench" && (session.turns.length > 0 || session.trajectory.length > 0 || workbenchTab !== "chat")
  const showTelemetryFooter = session.turns.length > 0 || session.stats.turns > 0 || session.stats.totalTokens > 0
  const activeWsObj = session.workspaces.find((w) => (session.activeWorkspacePath && w.workspace?.toLowerCase() === session.activeWorkspacePath.toLowerCase()) || w.workspaceName === workspaceName) ?? null
  const gitChangedFilesCount = Math.max(session.files.length, activeWsObj?.modifiedFiles?.length ?? 0)
  const enabledPluginCount = session.plugins.filter((p) => p.enabled).length
  const sharedSlotProps = useMemo(() => ({
    session: { workspace: workspaceName, workspaceName, mode: session.mode, planMode: session.planMode, busy: session.busy, configured: daemon.connected, provider: session.config?.provider ?? "openai", protocol: session.protocol, model: session.model, contextTokens: session.stats.contextTokens, contextLimit: effectiveContextLimit, modifiedFiles: session.files, mcpServers: [], pendingApprovals: session.approvals },
    stats: session.stats, settings: session.settings?.values,
  }), [daemon.connected, effectiveContextLimit, session.approvals, session.busy, session.config?.provider, session.files, session.mode, session.model, session.planMode, session.protocol, session.settings?.values, session.stats, workspaceName])
  const rightDockPluginTabs = useMemo<KeyedSlotEntry[]>(() => Array.from(new Map([...slotRegistry.getKeyedEntries("rightbar.tab"), ...slotRegistry.getKeyedEntries("rightdock.tab")].map((e) => [e.key, e])).values()).sort((a, b) => a.order - b.order), [slotRegistry, slotRevision])
  const sessionHasGoalInteraction = useMemo(() => hasSessionGoalInteraction(session.turns, goalUi.editing), [goalUi.editing, session.turns])

  const closeMobile = () => { if (isMobile) chrome.setMobileDrawerOpen(false) }
  const afterMobile = <A extends unknown[]>(fn: (...args: A) => void) => (...args: A) => {
    closeMobile()
    fn(...args)
  }
  const handleKillJob = (jobId: string) => void client.killJob(jobId).then(() => {
    showToast(t("appWave3.jobTerminated", { id: jobId }))
    void client.listJobs().then(session.set.setJobs)
  })
  const handleToggleRightDock = () => setRightDockOpen((prev) => {
    const next = !prev
    if (next) setNavPage("workbench")
    return next
  })
  const { paneStore, activePaneKind, splitPaneKind, handleNavigate, handleOpenProjectArchive } = useAppPaneController({
    t, activeWorkspacePath: session.activeWorkspacePath, turnsCount: session.turns.length, isCompactViewport: isMobile || chrome.isCompactCenter,
    setNavPage, setWorkbenchTab, setSettingsModalOpen, closePalette: () => setModal("palette", false), closeMobile,
    onRefreshHarnessOverview: daemon.refreshHarnessOverview, onRefreshGlobalInbox: iceberg.refreshGlobalInbox, onRefreshDatasets: knowledge.refreshDatasets,
  })
  const needsYouCount = overviewPendingItems.length + iceberg.syncConflicts.filter((c) => !overviewPendingItems.some((i) => i.id === c.id)).length + session.approvals.length + session.questions.length

  const branchPopover = (opts: { bordered?: boolean; compact?: boolean; dense?: boolean; side: "top" | "bottom" }) => (
    <GitWorktreePopover gitClient={gitWorktreeClient} workspacePath={session.activeWorkspacePath} fallbackBranch={activeWsObj?.branch || null} fallbackDirtyCount={gitChangedFilesCount} bordered={opts.bordered} compact={opts.compact} dense={opts.dense} side={opts.side} align="start" onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)} onBranchChanged={() => void daemon.connectDaemon()} onToast={showToast} />
  )
  const headerWorkspacePicker = (
    <WorkspacePickerPopover
      workspaceName={workspaceName} activeWorkspacePath={session.activeWorkspacePath} workspaces={session.workspaces}
      switchingWorkspacePath={actions.switchingWorkspacePath} compact dense side="bottom" align="start"
      onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)}
      onSelectNoProject={() => void actions.handleSwitchWorkspace(NO_PROJECT_WORKSPACE_ID)}
      onOpenCreateWorkspace={() => setModal("createWs", true)}
    />
  )
  const composerCardElement = (
    <FloatingComposerCard
      client={client} daemon={daemon} session={session} actions={actions} composer={composer} composerDrop={composerDrop} knowledge={knowledge}
      fileTabs={fileTabs} conv={conv} isEmptyLanding={isEmptyLanding} isMobileViewport={isMobile} showTelemetryFooter={showTelemetryFooter}
      effectiveContextLimit={effectiveContextLimit} slotRevision={slotRevision} composerRef={composerRef} effortMenuOpen={modals.effort}
      onEffortMenuOpenChange={(v) => setModal("effort", v)} slotRegistry={slotRegistry} sharedSlotProps={sharedSlotProps}
      goal={{ active: sessionHasGoalInteraction ? session.activeGoal : null, editing: goalUi.editing, draft: goalUi.draft, onChangeDraft: (draft) => setGoalUi((g) => ({ ...g, draft })), onStartEdit: (draft) => setGoalUi({ editing: true, draft }), onCancelEdit: () => setGoalUi((g) => ({ ...g, editing: false })) }}
      onPreviewImage={setLightboxImage} onOpenSecretVault={() => iceberg.setShowSecretEntryCard(true)} onOpenRightDockFiles={() => openDock("files")}
      onOpenKnowledgeWorkspace={() => navigateTo("knowledge", () => void knowledge.refreshDatasets())} onOpenModelsPage={() => setNavPage("models")} showToast={showToast}
    />
  )
  const leftSidebarElement = (
    <LeftSidebar
      open={isMobile ? true : sidebarOpen} width={isMobile ? 272 : chrome.leftSidebarPane.size} dragging={chrome.leftSidebarPane.dragging}
      onToggleOpen={() => (isMobile ? chrome.setMobileDrawerOpen(false) : setSidebarOpen((v) => !v))}
      brandSlot={<SlotSingleView registry={slotRegistry} slotId="sidebar.brand" props={sharedSlotProps} compact onDisablePlugin={daemon.handleDisablePlugin} fallback={<div className="flex min-w-0 items-center gap-2"><BrandMark /><span className="truncate text-[14px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">AI4J Studio</span></div>} />}
      brandMarkOnly={<BrandMark />} navPage={navPage} settingsOpen={settingsModalOpen} workbenchTab={workbenchTab} onSelectNav={handleNavigate}
      activePaneKind={activePaneKind} splitPaneKind={splitPaneKind} needsYouCount={needsYouCount}
      onOpenNeedsYou={() => handleNavigate("inbox")} onOpenProjectArchive={handleOpenProjectArchive}
      onOpenCommandPalette={() => {
        closeMobile()
        setModal("palette", !modals.palette)
      }}
      pluginMainPanels={slotRegistry.getKeyedEntries("main.panel")} enabledPluginCount={enabledPluginCount} knowledgeDirtyCount={knowledge.totalDirtyCount}
      harnessAlertCount={iceberg.globalInbox.totalCount} workspaceName={workspaceName} workspacePath={session.activeWorkspacePath}
      switchingWorkspacePath={actions.switchingWorkspacePath} workspaces={session.workspaces} sessions={session.sessions} sessionsLoading={session.sessionsLoading}
      activeSessionId={session.activeSessionId} activeSessionBusy={session.busy} activePendingApprovalCount={session.approvals.length}
      activePendingQuestionCount={session.questions.length} harnessOverview={session.harnessOverview} agentsSnapshot={session.agentsSnapshot}
      pendingDecisions={overviewPendingItems} workspaceInboxSummaries={iceberg.globalInbox.workspaceSummaries} daemonClient={client} connected={daemon.connected}
      theme={chrome.theme} onToggleTheme={chrome.handleToggleTheme} onNewSession={afterMobile(() => void actions.handleNewSession())}
      onRefresh={() => void daemon.connectDaemon()} onSwitchWorkspace={afterMobile((wsPath: string) => void actions.handleSwitchWorkspace(wsPath))}
      onOpenCreateWorkspace={afterMobile(() => setModal("createWs", true))} onEditWorkspace={afterMobile((ws: SessionSnapshot) => setEditingWorkspace(ws))}
      onRemoveWorkspace={(wsPath) => runToast(async () => session.set.setWorkspaces(await client.removeWorkspace(wsPath)), t("appWave3.workspaceRemoved"))}
      onResumeSession={afterMobile((sid: string) => void actions.handleResumeSession(sid))}
      onRenameSession={(sid, title) => runToast(async () => session.set.setSessions(await client.renameSession(sid, title)), t("appWave3.sessionRenamed"))}
      onPinSession={(sid, pinned) => runToast(async () => session.set.setSessions(await client.pinSession(sid, pinned)), t(pinned ? "appWave3.sessionPinned" : "appWave3.sessionUnpinned"))}
      onArchiveSession={(sid, archived) => runToast(async () => session.set.setSessions(await client.archiveSession(sid, archived)), t(archived ? "appWave3.sessionArchived" : "appWave3.sessionUnarchived"))}
      onAutoTitleSession={(sid) => runToast(async () => { await client.autoTitleSession(sid) }, t("appWave3.generatingTitle"))}
      onDeleteSession={(sid) => actions.handleDeleteSession(sid)}
      onCopySessionId={(sid) => {
        void navigator.clipboard?.writeText(sid)
        showToast(t("appWave3.copiedSessionId", { id: sid.slice(0, 12) }))
      }}
    />
  )

  return (
    <GitHubPreviewProvider client={client} workspace={session.activeWorkspacePath}>
      <SlotHocView registry={slotRegistry} slotId="app.shell" props={sharedSlotProps} onDisablePlugin={daemon.handleDisablePlugin}>
        <div className="relative flex h-full w-full overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
          <WindowControls />
          {daemon.appBooting && (
            <div role="status" aria-live="polite" className="fixed inset-0 z-[var(--ai4j-z-splash,100)] flex flex-col items-center justify-center bg-[var(--ai4j-surface-overlay)] backdrop-blur-xs transition-opacity">
              <div data-splash-drag-region="true" data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className="absolute inset-x-0 top-0 h-12 select-none" />
              <div className="flex flex-col items-center gap-4">
                <div className="flex h-14 w-14 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] shadow-xs"><BrandMark className="h-8 w-8" /></div>
                <div className="flex flex-col items-center gap-1.5"><span className="text-[16px] font-semibold text-[var(--ai4j-text-primary)]">AI4J Studio</span><div className="flex items-center gap-2 text-xs text-[var(--ai4j-text-muted)]"><Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-text-dim)]" /><span>{t("chat.syncingWorkspace")}</span></div></div>
              </div>
            </div>
          )}

          {!isMobile && (
            <div data-shell-sidebar-wrap="true" inert={sidePanelModalActive} aria-hidden={sidePanelModalActive || undefined} className="flex h-full shrink-0">
              {leftSidebarElement}
              {sidebarOpen && <ResizeHandle edge="grow-right" currentSize={chrome.leftSidebarPane.size} minSize={200} maxSize={chrome.maxLeftSidebarWidth} onResize={chrome.leftSidebarPane.setSize} onReset={chrome.leftSidebarPane.resetSize} onDraggingChange={chrome.leftSidebarPane.setDragging} />}
            </div>
          )}
          {isMobile && <MobileSidebarDrawer open={chrome.mobileDrawerOpen} onClose={() => chrome.setMobileDrawerOpen(false)}>{leftSidebarElement}</MobileSidebarDrawer>}

          <main inert={sidePanelModalActive} aria-hidden={sidePanelModalActive || undefined} data-center-compact={chrome.isCompactCenter ? "true" : "false"} className="relative flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
            {actions.switchingWorkspacePath && <div role="status" aria-label={t("chat.syncingWorkspace")} className="pointer-events-none absolute inset-x-0 top-0 z-30 h-[2px] overflow-hidden bg-[var(--ai4j-accent)]/15"><div className="h-full w-1/2 rounded-full bg-[var(--ai4j-accent)]/70" /></div>}

            <WorkbenchHeader
              navPage={navPage} workbenchTab={workbenchTab} showWorkbenchTabs={showWorkbenchTabs} isEmptyLanding={isEmptyLanding} isMobileViewport={isMobile} isMac={isMac}
              workspaceName={workspaceName} activeWorkspacePath={session.activeWorkspacePath}
              workspaceSlot={navPage === "workbench" && !isEmptyLanding ? headerWorkspacePicker : undefined}
              branchSlot={navPage === "workbench" && !isEmptyLanding ? branchPopover({ compact: true, dense: true, side: "bottom" }) : undefined}
              sessionTitle={session.activeSessionId ? sanitizeSessionTitle(session.sessions.find((s) => s.sessionId === session.activeSessionId)?.summary, session.activeSessionId, "") || null : null}
              hasPairedDeviceToken={daemon.hasPairedDeviceToken} modeInfo={modeInfo} agentsSnapshot={session.agentsSnapshot} jobs={session.jobs} files={session.files}
              deliverables={session.deliverables} activeGoal={session.activeGoal} enabledPluginCount={enabledPluginCount} turnsCount={session.turns.length}
              trajectoryCount={session.trajectory.length} pluginConversationViews={slotRegistry.getKeyedEntries("conversation.view")} rightDockOpen={rightDockOpen}
              rightDockOverlay={chrome.isRightDockOverlay} rightDockTab={rightDockTab} overviewPopoverOpen={modals.overview}
              overviewCardSlot={(
                <Suspense fallback={null}>
                  {modals.overview && (
                    <SessionOverviewCard
                      mobileSheet={isMobile} modifiedFiles={session.files} deliverables={session.deliverables} agents={session.agentsSnapshot} jobs={session.jobs}
                      harnessOverview={session.harnessOverview} sessions={session.sessions} pendingItems={overviewPendingItems} syncConflicts={iceberg.syncConflicts} turns={session.turns} availableSkills={session.skills}
                      citationsByTurn={knowledge.citationsByTurn} datasets={knowledge.datasets} onOpenTarget={openDock} onOpenCapabilities={() => setNavPage("plugins")}
                      onOpenDecisions={(sc) => openDock("decisions", () => setDockFocus((f) => ({ ...f, decisionsScope: sc ?? "workspace" })))}
                      onInspectJob={(j) => openDock("jobs", () => setDockFocus((f) => ({ ...f, inspectJob: j })))} onOpenFile={fileTabs.handleOpenWorkspaceFileCb}
                      onSelectDeliverable={session.set.setSelectedDeliverable} onSelectTask={iceberg.setSelectedDrawerTaskId}
                      onSelectWorker={(wid) => openDock("worker", () => setDockFocus((f) => ({ ...f, workerId: wid })))}
                      onOpenKnowledgeCitation={(citation, all) => openDock("knowledge", () => knowledge.setActiveCitationTarget({ citation, allCitations: all }))}
                      onOpenInKnowledge={openKnowledgeDoc} onOpenControlPlane={openControlPlane} onClose={() => setModal("overview", false)}
                    />
                  )}
                </Suspense>
              )}
              daemonReconnect={daemon.daemonReconnect} connectError={daemon.connectError} ambientRunningCount={iceberg.ambientRunningCount}
              ambientPendingCount={overviewPendingItems.length + iceberg.syncConflicts.filter((c) => !overviewPendingItems.some((i) => i.id === c.id)).length} poolAlertCount={poolAlerts.length}
              poolAlertLabel={poolAlerts.length === 1 && poolAlerts[0]?.poolGroup ? t("computePool.headerPoolExhaustedSingle", { pool: poolAlerts[0].poolGroup }) : undefined}
              onOpenComputePool={() => navigateTo("settings", () => setSettingsInitialSection(SETTINGS_MODELS_ID))} onOpenControlPlane={openControlPlane}
              onOpenMobileDrawer={() => chrome.setMobileDrawerOpen(true)} onSelectNavPage={setNavPage} onSelectWorkbenchTab={setWorkbenchTab} onOpenRightDockTab={openDock}
              onToggleRightDock={() => setRightDockOpen((v) => !v)} onSetOverviewPopoverOpen={(v) => setModal("overview", v)}
              onReconnectDaemon={() => void daemon.connectDaemon()} onExportMarkdown={() => void conv.exportConversationMarkdown()}
              onOpenDistillKnowledge={() => setModal("distill", true)} onOpenCommandPalette={() => setModal("palette", true)} onUndo={() => void actions.handleUndo()}
              onSelectDeliverable={session.set.setSelectedDeliverable} onFocusGoal={() => goToChat(() => setGoalUi({ editing: true, draft: session.activeGoal?.title ?? "" }))}
            />

            <AppSecondaryViews
              client={client} daemon={daemon} session={session} actions={actions} chrome={chrome} conv={conv} composer={composer} fileTabs={fileTabs}
              knowledge={knowledge} iceberg={iceberg} navPage={navPage} workbenchTab={workbenchTab} workspaceName={workspaceName} isMac={isMac}
              paneStore={paneStore} isCompactCenter={isMobile || chrome.isCompactCenter}
              effectiveContextLimit={effectiveContextLimit} poolAlertCount={poolAlerts.length} settingsOpen={settingsModalOpen} settingsInitialSection={settingsInitialSection} capabilitiesInitialTab={capabilitiesInitialTab}
              onCloseSettings={closeSettingsModal} updateCheckToken={updateCheckToken} knowledgeFocus={knowledgeFocus} slotRegistry={slotRegistry} sharedSlotProps={sharedSlotProps}
              setNavPage={setNavPage} setWorkbenchTab={setWorkbenchTab} onConsumeUpdateCheckToken={() => setUpdateCheckToken(0)}
              onClearKnowledgeFocus={clearKnowledgeFocus} onRefreshSettings={chrome.handleRefreshSettings} onOpenCommandPalette={() => setModal("palette", true)}
              onZoomImage={setLightboxImage} onResolveConflict={handleResolveConflict} showToast={showToast}
            >
              <div className="flex min-h-0 flex-1 overflow-hidden">
                <div className="flex min-h-0 min-w-0 flex-1 flex-col">
                  {session.interruptedTurn && (
                    <div className="flex flex-wrap items-center justify-between gap-2 border-b border-amber-200/80 bg-amber-50/75 px-3 py-2 text-xs sm:px-6 dark:border-amber-900/50 dark:bg-amber-500/12">
                      <div className="flex min-w-0 flex-1 items-center gap-2 text-amber-900 dark:text-amber-200"><AlertTriangle className="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" /><span className="truncate font-medium">{t("chat.interruptedBanner", { stepCount: session.interruptedTurn.stepCount, snippet: session.interruptedTurn.userText.slice(0, 48) })}</span></div>
                      <div className="flex shrink-0 items-center gap-1.5">
                        <button type="button" disabled={session.busy} onClick={() => void actions.handleContinueInterruptedTurn()} className="cursor-pointer rounded-md bg-amber-600 px-2.5 py-1 font-medium text-white hover:bg-amber-700 disabled:opacity-50">{t("chat.interruptedContinue")}</button>
                        <button type="button" onClick={() => void actions.handleDismissInterruptedTurn()} className="cursor-pointer rounded-md border border-amber-300/80 bg-white/80 px-2.5 py-1 font-medium text-amber-800 hover:bg-amber-100/70 dark:border-amber-700/60 dark:bg-amber-950/40 dark:text-amber-200 dark:hover:bg-amber-900/50">{t("chat.interruptedDismiss")}</button>
                      </div>
                    </div>
                  )}

                  {isEmptyLanding ? (
                    <EmptyLandingHero
                      harnessOverview={session.harnessOverview} workspaceName={workspaceName} activeWorkspacePath={session.activeWorkspacePath} activeWorkspaceBranch={activeWsObj?.branch || null}
                      workspaces={session.workspaces} switchingWorkspacePath={actions.switchingWorkspacePath} gitChangedFilesCount={gitChangedFilesCount}
                      canRedo={session.canRedo} redoing={actions.redoing} busy={session.busy} isMac={isMac} hasComposerDraft={composer.hasComposerPayload} composerCard={composerCardElement}
                      branchSlot={branchPopover({ bordered: true, side: "bottom" })} onOpenHarnessBrief={(tid) => openDock("task", () => { if (tid) iceberg.setSelectedDrawerTaskId(tid); void daemon.refreshHarnessOverview() })}
                      onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)}
                      onSelectNoProject={() => void actions.handleSwitchWorkspace(NO_PROJECT_WORKSPACE_ID)} onOpenCreateWorkspace={() => setModal("createWs", true)}
                      onOpenRightWorkspaceFiles={() => openDock("files")} onRedo={() => void actions.handleRedo()} onSelectStarterPrompt={composer.handleFillSuggestion}
                    />
                  ) : (
                    <>
                      <Suspense fallback={<div className="min-h-0 flex-1" />}>
                        <ChatMessageStream
                          turns={session.turns} visibleTurnsWindow={conv.visibleTurnsWindow} loadingOlderHistory={conv.loadingOlderHistory} activeSessionId={session.activeSessionId}
                          readingMaxWidthPx={readingMaxWidthPx} streamingStore={session.streamingStore} deliverables={session.deliverables} minimapTurnPairs={conv.minimapTurnPairs}
                          activeMinimapTurnId={conv.activeMinimapTurnId} minimapCompactBoundaries={conv.minimapCompactBoundaries} expandedCompactIds={conv.expandedCompactIds}
                          copiedTurnId={conv.copiedTurnId} openTurnUsageId={conv.openTurnUsageId} turnFeedback={conv.turnFeedback} busy={session.busy} busyElapsedSec={session.busyElapsedSec}
                          compacting={session.compacting} compactElapsedSec={session.compactElapsedSec} turnRetry={session.turnRetry} chatProcessMode={chatProcessMode}
                          skillsByName={skillsByName} slotRegistry={slotRegistry} sharedSlotProps={sharedSlotProps} chatScrollRef={conv.chatScrollRef} chatBottomRef={conv.chatBottomRef}
                          isNearBottomRef={conv.isNearBottomRef} showScrollDown={conv.showScrollDown} onShowScrollDownChange={conv.setShowScrollDown}
                          onLoadOlderHistory={conv.handleLoadOlderHistory} onScheduleMinimapSync={conv.scheduleMinimapSync} onJumpToTurn={conv.handleJumpToTurn}
                          onQuoteSelection={composer.handleQuoteSelection} onOpenSideQuestion={conv.handleOpenSideQuestion} onToggleCompact={conv.handleToggleCompactTurn}
                          onCopyTurnText={conv.handleCopyTurnText} onRequestRewind={actions.handleRequestRewind} onRequestFork={actions.handleRequestFork}
                          onEditResend={composer.handleEditResend} onRegenerate={handleRegenerateTurn} onContinueErrorTurn={handleContinueErrorTurn}
                          onRetrySnapshot={composer.handleRetrySnapshot} onEditSnapshot={composer.handleEditSnapshot} onReconcileTurn={composer.handleReconcileTurn}
                          onToggleFeedback={conv.handleToggleTurnFeedback} onToggleUsage={conv.handleToggleTurnUsage} onDisablePlugin={daemon.handleDisablePlugin}
                          onOpenWorkspaceFile={fileTabs.handleOpenWorkspaceFileCb} onReviewChanges={handleReviewChanges} onOpenInApp={fileTabs.handleOpenInAppCb}
                          resolveRawFileUrl={fileTabs.resolveRawFileUrl} onZoomImage={setLightboxImage} onPreviewDeliverable={handlePreviewDeliverable}
                          a2uiInlineSurfacesByTurn={a2ui.inlineSurfacesByTurn} a2uiCallbacks={a2uiTurnCallbacks} knowledgeCitationsByTurn={knowledge.citationsByTurn}
                          resolveKnowledgeMediaUrl={resolveKnowledgeMediaUrl} onOpenKnowledgeCitation={handleOpenKnowledgeCitation}
                          onScrollPositionChange={persistence.handleChatScrollPersist} onStreamMounted={persistence.notifyChatStreamMounted}
                        />
                      </Suspense>
                      <div className="shrink-0 px-2.5 pt-1 pb-[calc(0.625rem+env(safe-area-inset-bottom))] sm:px-6 sm:pb-3.5">
                        <div style={{ maxWidth: `${readingMaxWidthPx + 32}px` }} className="mx-auto space-y-2">
                          {(session.queuedPrompts.length > 0 || activeApproval || activeQuestion || a2ui.activeBlockingSurface || session.canRedo) && (
                            <Suspense fallback={null}>
                              <ComposerInteractionCards
                                queuedPrompts={session.queuedPrompts} queuedTrayExpanded={composer.queuedTrayExpanded} onToggleQueuedTray={() => composer.setQueuedTrayExpanded((v) => !v)}
                                onSteerQueued={(item) => void composer.handleSteerQueuedPrompt(item)} onEditQueued={(item) => void composer.handleEditQueuedPrompt(item)}
                                onRemoveQueued={(item) => void composer.handleRemoveQueuedPrompt(item)} activeApproval={activeApproval} approvalsCount={session.approvals.length}
                                isMobileViewport={isMobile} hasPairedDeviceToken={daemon.hasPairedDeviceToken} pendingHighRiskApproval={pendingHighRiskApproval}
                                onSetPendingHighRisk={setPendingHighRiskApproval} onApprove={(id, decision) => void client.approve(id, decision)} activeQuestion={activeQuestion}
                                questionDraft={questionDraft} onChangeQuestionDraft={setQuestionDraft} onAnswerQuestion={(qId, ans) => void client.answerQuestion(qId, ans)}
                                activeA2uiSurface={a2ui.activeBlockingSurface} a2uiBusyAction={a2ui.busyAction} onA2uiUpdatePath={a2ui.handleUpdatePath}
                                onA2uiAction={a2ui.handleAction} onA2uiRpc={a2ui.handleRpc} onOpenFile={fileTabs.handleOpenWorkspaceFileCb}
                                canRedo={session.canRedo} redoing={actions.redoing} busy={session.busy} onRedo={() => void actions.handleRedo()}
                              />
                            </Suspense>
                          )}
                          {composerCardElement}
                        </div>
                      </div>
                    </>
                  )}
                </div>
              </div>
            </AppSecondaryViews>
          </main>

          {navPage === "workbench" && rightDockOpen && (
            <Suspense fallback={null}>
              <SidePanelHost
                key={session.activeWorkspacePath || workspaceName} open={rightDockOpen} isMobileViewport={isMobile} isOverlay={chrome.isRightDockOverlay} activeTarget={rightDockTab} onSelectTarget={setRightDockTab}
                onAutoReveal={(tgt, deliv) => openDock(tgt, deliv ? () => session.set.setSelectedDeliverable(deliv) : undefined)} onClose={() => setRightDockOpen(false)} onRestoreTriggerFocus={restoreTriggerFocus}
                wide={chrome.sidePanelWide} onWideChange={chrome.setSidePanelWide} canExpandWide={chrome.canExpandSidePanelWide} wideWidth={chrome.widePanelWidth} width={chrome.effectiveRightDockWidth} maxWidth={chrome.maxRightDockWidth}
                onResizeWidth={(w) => chrome.rightDockPane.setSize(Math.min(w, chrome.maxRightDockWidth))} onResetWidth={chrome.rightDockPane.resetSize}
                client={client} sessionId={session.activeSessionId} sessions={session.sessions} connected={daemon.connected} kbClient={knowledge.kbClient}
                knowledgeCitationTarget={knowledge.activeCitationTarget} onSelectKnowledgeCitation={knowledge.setActiveCitationTarget} onOpenInKnowledge={openKnowledgeDoc}
                jobs={session.jobs} agents={session.agentsSnapshot} deliverables={session.deliverables} selectedDeliverable={session.selectedDeliverable}
                onSelectDeliverable={session.set.setSelectedDeliverable} previewFile={fileTabs.previewFile} modifiedFiles={session.files} workspaceName={workspaceName}
                workspacePath={session.activeWorkspacePath} additionalFolders={session.activeWorkspaceAdditionalFolders} openFileTabs={fileTabs.openFileTabs}
                sessionFileDiffs={fileTabs.sessionFileDiffs} onOpenFile={fileTabs.handleOpenWorkspaceFileCb} onCloseFileTab={fileTabs.handleCloseFileTab}
                onToggleFileTabMode={fileTabs.handleToggleFileTabMode} onRefreshFileTab={fileTabs.handleRefreshFileTab} pluginTabs={rightDockPluginTabs}
                slotRegistry={slotRegistry} slotProps={sharedSlotProps} onDisablePlugin={daemon.handleDisablePlugin} onOpenInApp={fileTabs.handleOpenInAppCb}
                onKillJob={handleKillJob} onRefreshJobs={() => void client.listJobs().then(session.set.setJobs).catch(NOOP)} onRefreshAgents={() => void daemon.refreshHarnessOverview()}
                onFollowUpAgent={(p) => goToChat(() => (p ? composer.setComposerText(p, "end") : window.requestAnimationFrame(() => composerRef.current?.focus())))}
                onZoomImage={setLightboxImage} activeGoal={session.activeGoal} sideQuestionTurns={conv.sideQuestionTurns} onChangeSideQuestionTurns={conv.setSideQuestionTurns}
                sideQuestionQuote={conv.sideQuestionQuote} onClearSideQuestionQuote={() => conv.setSideQuestionQuote(null)} mainContextExcerpt={conv.mainContextExcerpt}
                onPromoteSideQuestionToMain={conv.handlePromoteSideQuestionToMain} onQuoteSelection={composer.handleQuoteSelection} onSideQuestionSelection={conv.handleOpenSideQuestion}
                sideQuestionFocusSignal={conv.sideQuestionFocusSignal} harnessBlueprints={session.harnessOverview?.agentBlueprints ?? []}
                harnessSquadRuns={session.harnessOverview?.squadRuns ?? []} harnessOverview={session.harnessOverview} selectedHarnessTaskId={iceberg.selectedDrawerTaskId}
                onSelectHarnessTaskId={iceberg.setSelectedDrawerTaskId} onRefreshHarnessOverview={daemon.refreshHarnessOverview} selectedWorkerId={dockFocus.workerId}
                onSelectWorkerId={(wid) => setDockFocus((f) => ({ ...f, workerId: wid }))} onToast={showToast} initialInspectJob={dockFocus.inspectJob}
                decisionsProps={{
                  items: overviewPendingItems, syncConflicts: iceberg.syncConflicts, defaultScope: dockFocus.decisionsScope, loading: iceberg.globalInboxLoading, activeWorkspacePath: session.activeWorkspacePath,
                  onRefresh: iceberg.refreshGlobalInbox, onSelectWorkspace: actions.handleSwitchWorkspace, onJumpToSession: actions.handleJumpToSession, onInspectTask: iceberg.handleInspectTask,
                  onApproveItem: iceberg.handleApproveItem, onRejectItem: iceberg.handleRejectItem, onAnswerEscalation: iceberg.handleAnswerEscalation,
                  onResolveDecision: iceberg.handleResolveDecision, onSteerItem: iceberg.handleSteerItem, onCancelItem: iceberg.handleCancelItem,
                  onResolveConflict: handleResolveConflict, onOpenControlPlane: openControlPlane,
                }}
              />
            </Suspense>
          )}

          <AppModalsHost
            client={client} session={session} actions={actions} chrome={chrome} conv={conv} composer={composer} composerDrop={composerDrop}
            knowledge={knowledge} iceberg={iceberg} isMac={isMac} isMobileViewport={isMobile} sidebarOpen={sidebarOpen} rightDockOpen={rightDockOpen}
            modals={modals} setModal={setModal} lightboxImage={lightboxImage} setLightboxImage={setLightboxImage} editingWorkspace={editingWorkspace}
            setEditingWorkspace={setEditingWorkspace} secretVaultOpen={iceberg.showSecretEntryCard}
            onOpenSecretVault={() => goToChat(() => iceberg.setShowSecretEntryCard(true))}
            onToggleSidebar={() => (isMobile ? chrome.setMobileDrawerOpen((v) => !v) : setSidebarOpen((v) => !v))}
            onToggleRightDock={handleToggleRightDock} onOpenPreview={() => openDock("preview", () => setNavPage("workbench"))}
            workspaceName={workspaceName} onOpenFile={(fp) => { setNavPage("workbench"); fileTabs.handleOpenWorkspaceFileCb(fp) }} onOpenFilesPanel={() => openDock("files", () => setNavPage("workbench"))}
            onOpenCapabilitiesTab={(tab) => { setCapabilitiesInitialTab(tab); setNavPage("plugins") }} onOpenProjectArchive={handleOpenProjectArchive} onToggleSplitPane={() => paneStore.toggleSplitPane()} onNavigate={handleNavigate} showToast={showToast}
          />
        </div>
      </SlotHocView>
    </GitHubPreviewProvider>
  )
}
