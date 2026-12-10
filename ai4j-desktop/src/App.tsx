import { AlertTriangle, Loader2 } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { toast as sonnerToast } from "sonner"
import { DesktopDaemonClient } from "@/api/client"
import { createGitWorktreeClient } from "@/api/gitWorktreeClient"
import type { A2uiTurnCallbacks } from "@/components/a2ui/A2uiTurnSurfaces"
import type { ChatProcessMode } from "@/components/ai/AgentBlocks"
import { normalizeModeKey } from "@/components/ai/ComposerParts"
import type { InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { GitHubPreviewProvider } from "@/components/ai/GitHubRefCard"
import { LeftSidebar } from "@/components/LeftSidebar"
import { useTrayCheckUpdateListener } from "@/components/settings/AboutUpdatesPanel"
import { SETTINGS_MODELS_ID } from "@/components/settings/SettingsSidebar"
import { ResizeHandle } from "@/components/ui/resize-handle"
import { handleTitlebarMouseDown, WindowControls } from "@/components/WindowControls"
import { AppModalsHost, type LightboxImageTarget } from "@/components/workbench/AppModalsHost"
import { AppSecondaryViews } from "@/components/workbench/AppSecondaryViews"
import { ChatMessageStream } from "@/components/workbench/ChatMessageStream"
import { ComposerInteractionCards } from "@/components/workbench/ComposerInteractionCards"
import { ComposerMetadataBar } from "@/components/workbench/ComposerMetadataBar"
import { EmptyLandingHero } from "@/components/workbench/EmptyLandingHero"
import { FloatingComposerCard } from "@/components/workbench/FloatingComposerCard"
import { GitWorktreePopover } from "@/components/workbench/GitWorktreePopover"
import { SessionOverviewCard } from "@/components/workbench/SessionOverviewCard"
import { SidePanelHost } from "@/components/workbench/SidePanelHost"
import { BrandMark, modeDisplay } from "@/components/workbench/studioMeta"
import { WorkbenchHeader } from "@/components/workbench/WorkbenchHeader"
import { useA2uiSurfaces } from "@/hooks/useA2uiSurfaces"
import { useAppSessionState } from "@/hooks/useAppSessionState"
import { useComposerController, type ComposerSlashActions } from "@/hooks/useComposerController"
import { useComposerKnowledgeDrop } from "@/hooks/useComposerKnowledgeDrop"
import { useConversationUtils } from "@/hooks/useConversationUtils"
import { useDaemonConnection } from "@/hooks/useDaemonConnection"
import { useDaemonSseHandler } from "@/hooks/useDaemonSseHandler"
import { useIcebergWorkbench } from "@/hooks/useIcebergWorkbench"
import { useKnowledgeState } from "@/hooks/useKnowledgeState"
import { useSessionActions } from "@/hooks/useSessionActions"
import { useShellChrome } from "@/hooks/useShellChrome"
import { useWorkspaceFileTabs } from "@/hooks/useWorkspaceFileTabs"
import { NO_PROJECT_WORKSPACE_ID, resolveDisplayWorkspaceName, sanitizeSessionTitle } from "@/lib/sessionTitle"
import { executeSyncConflictResolution, mergeInboxItems, type AsyncSyncConflictItem, type SyncConflictResolution } from "@/lib/workbenchOverview"
import { SlotHocView, SlotSingleView, UiSlotRegistry, type KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { BackgroundJobItem, NavPage, RightDockTab, SessionSnapshot, SkillItem, WorkbenchTab } from "@/types"
import type { KnowledgeFocusTarget } from "@/types/knowledge"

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

  const isMac = useMemo(
    () => typeof navigator !== "undefined" && /Mac|iPhone|iPad/i.test(navigator.platform || navigator.userAgent),
    [],
  )
  const showToast = useCallback((msg: string) => { sonnerToast(msg, { duration: 2800 }) }, [])

  const [sidebarOpen, setSidebarOpen] = useState(() => (typeof window === "undefined" ? true : window.innerWidth >= 860))
  const [navPage, setNavPage] = useState<NavPage>("workbench")
  const [workbenchTab, setWorkbenchTab] = useState<WorkbenchTab>("chat")
  const [rightDockOpen, setRightDockOpen] = useState(false)
  const [rightDockTab, setRightDockTab] = useState<RightDockTab>("changes")
  const [selectedWorkerId, setSelectedWorkerId] = useState<string | null>(null)
  const [selectedInspectJob, setSelectedInspectJob] = useState<BackgroundJobItem | null>(null)
  const [decisionsScope, setDecisionsScope] = useState<"workspace" | "all">("workspace")
  const [settingsInitialSection, setSettingsInitialSection] = useState<string | null>(null)
  useEffect(() => {
    if (navPage !== "settings" && settingsInitialSection) setSettingsInitialSection(null)
  }, [navPage, settingsInitialSection])

  const [updateCheckToken, setUpdateCheckToken] = useState(0)
  const handleTrayCheckUpdate = useCallback(() => {
    setNavPage("settings")
    setUpdateCheckToken((n) => n + 1)
  }, [])
  useTrayCheckUpdateListener(handleTrayCheckUpdate)

  const [createWorkspaceOpen, setCreateWorkspaceOpen] = useState(false)
  const [editingWorkspace, setEditingWorkspace] = useState<SessionSnapshot | null>(null)
  const [commandPaletteOpen, setCommandPaletteOpen] = useState(false)
  const [shortcutsModalOpen, setShortcutsModalOpen] = useState(false)
  const [distillModalOpen, setDistillModalOpen] = useState(false)
  const [teamDisableConfirmOpen, setTeamDisableConfirmOpen] = useState(false)
  const [effortMenuOpen, setEffortMenuOpen] = useState(false)
  const [overviewPopoverOpen, setOverviewPopoverOpen] = useState(false)
  const [lightboxImage, setLightboxImage] = useState<LightboxImageTarget | null>(null)
  const [knowledgeFocus, setKnowledgeFocus] = useState<KnowledgeFocusTarget | null>(null)
  const clearKnowledgeFocus = useCallback(() => setKnowledgeFocus(null), [])
  const [pendingHighRiskApproval, setPendingHighRiskApproval] = useState<{ approvalId: string; decision: "allow" | "always" } | null>(null)
  const [questionDraft, setQuestionDraft] = useState("")
  const [goalEditing, setGoalEditing] = useState(false)
  const [goalDraft, setGoalDraft] = useState("")

  const composerRef = useRef<InlineTokenComposerHandle | null>(null)
  const composerInputRef = useRef("")
  const setComposerTextRef = useRef<(nextText: string, caretPos?: "start" | "end") => void>(() => {})
  const handleSseEventRef = useRef<(event: string, data: Record<string, unknown>) => void>(() => {})
  const handleNewSessionRef = useRef<() => void>(() => {})
  const handleSendRef = useRef<(overrideText?: string) => Promise<void>>(async () => {})
  const handleSwitchWorkspaceRef = useRef<(wsPath: string) => Promise<void>>(async () => {})
  const onResetAuxStateRef = useRef<() => void>(() => {})
  const slashActionsRef = useRef<ComposerSlashActions>({
    onNewSession: async () => {},
    onUndo: async () => {},
    onExportMarkdown: async () => {},
    onCompact: async () => {},
    onTogglePlanMode: async () => {},
    onModeChange: async () => {},
    onShowSecretEntry: () => {},
  })

  const session = useAppSessionState(client, slotRegistry)
  const workspaceName = resolveDisplayWorkspaceName(session.rawWorkspaceName, t("appWave3.defaultWorkspace"))

  const a2ui = useA2uiSurfaces({
    transport: client,
    onToast: showToast,
    onFollowupMessage: useCallback((txt: string) => setComposerTextRef.current(txt, "end"), []),
  })
  const a2uiTurnCallbacks = useMemo<A2uiTurnCallbacks>(
    () => ({ busyAction: a2ui.busyAction, onUpdatePath: a2ui.handleUpdatePath, onAction: a2ui.handleAction, onRpc: a2ui.handleRpc }),
    [a2ui.busyAction, a2ui.handleUpdatePath, a2ui.handleAction, a2ui.handleRpc],
  )
  useEffect(() => {
    a2ui.resetSurfaces()
    void a2ui.hydrateSurfaces()
  }, [session.activeWorkspacePath, session.activeSessionId, a2ui.hydrateSurfaces, a2ui.resetSurfaces])

  const daemon = useDaemonConnection({
    client,
    t,
    slotRegistry,
    session,
    handleSseEventRef,
    hydrateA2uiFromResumeTurns: a2ui.hydrateFromResumeTurns,
    onResetAuxState: useCallback(() => onResetAuxStateRef.current(), []),
    setRightDockOpen,
    showToast,
  })

  const knowledge = useKnowledgeState({
    client,
    connected: daemon.connected,
    activeSessionId: session.activeSessionId,
    workspacePath: session.activeWorkspacePath,
    onToast: showToast,
  })
  useEffect(() => {
    if (session.trajectory.length > 0) knowledge.rehydrateFromTrajectory(session.trajectory)
  }, [session.trajectory, knowledge.rehydrateFromTrajectory])

  const iceberg = useIcebergWorkbench({
    client,
    activeWorkspacePath: session.activeWorkspacePath,
    activeWorkspaceName: workspaceName,
    harnessOverview: session.harnessOverview,
    onRefreshHarnessOverview: daemon.refreshHarnessOverview,
    onSelectWorkspace: useCallback((wsPath: string) => handleSwitchWorkspaceRef.current(wsPath), []),
    onOpenHarnessDrawer: useCallback(() => {
      setNavPage("workbench")
      setRightDockTab("task")
      setRightDockOpen(true)
    }, []),
    onOpenControlPlane: useCallback(() => {
      setNavPage("harness")
      void daemon.refreshHarnessOverview()
    }, [daemon.refreshHarnessOverview]),
  })

  const conv = useConversationUtils({
    client,
    t,
    connected: daemon.connected,
    turns: session.turns,
    activeSessionId: session.activeSessionId,
    activeWorkspacePath: session.activeWorkspacePath,
    workspaceName,
    model: session.model,
    mode: session.mode,
    composerInputRef,
    streamingStore: session.streamingStore,
    composerRef,
    setComposerText: useCallback((txt: string, pos?: "start" | "end") => setComposerTextRef.current(txt, pos), []),
    setNavPage,
    setWorkbenchTab,
    setRightDockOpen,
    setRightDockTab,
    showToast,
  })

  const composer = useComposerController({
    client,
    t,
    connected: daemon.connected,
    session,
    datasets: knowledge.datasets,
    composerRef,
    isNearBottomRef: conv.isNearBottomRef,
    slashActionsRef,
    ensureDatasetMounted: knowledge.ensureDatasetMounted,
    maybeRequestNotificationPermission: conv.maybeRequestNotificationPermission,
    showToast,
    setNavPage,
    setWorkbenchTab,
    setRightDockTab,
    setRightDockOpen,
    setShowScrollDown: conv.setShowScrollDown,
  })
  composerInputRef.current = composer.input
  setComposerTextRef.current = composer.setComposerText
  handleSendRef.current = composer.handleSend

  const actions = useSessionActions({
    client,
    t,
    connected: daemon.connected,
    session,
    goalDraft,
    isNearBottomRef: conv.isNearBottomRef,
    chatBottomRef: conv.chatBottomRef,
    handleSendRef,
    resetWorkspaceScopedState: daemon.resetWorkspaceScopedState,
    connectDaemon: daemon.connectDaemon,
    hydrateA2uiFromResumeTurns: a2ui.hydrateFromResumeTurns,
    setComposerText: composer.setComposerText,
    showToast,
    setNavPage,
    setWorkbenchTab,
    setRightDockOpen,
    setShowScrollDown: conv.setShowScrollDown,
    setQuotedSnippets: composer.setQuotedSnippets,
    setMentionedFiles: composer.setMentionedFiles,
    setPastedTexts: composer.setPastedTexts,
    setAttachments: composer.setAttachments,
    setSideQuestionQuote: conv.setSideQuestionQuote,
    setSideQuestionTurns: conv.setSideQuestionTurns,
    setExpandedCompactIds: conv.setExpandedCompactIds,
    setEffortMenuOpen,
    setTeamDisableConfirmOpen,
    setGoalEditing,
  })
  handleNewSessionRef.current = () => { void actions.handleNewSession() }
  handleSwitchWorkspaceRef.current = actions.handleSwitchWorkspace
  slashActionsRef.current = {
    onNewSession: actions.handleNewSession,
    onUndo: actions.handleUndo,
    onExportMarkdown: conv.exportConversationMarkdown,
    onCompact: actions.handleCompact,
    onTogglePlanMode: actions.handleTogglePlanMode,
    onModeChange: actions.handleModeChange,
    onShowSecretEntry: () => iceberg.setShowSecretEntryCard(true),
  }

  const chrome = useShellChrome({
    client,
    t,
    connected: daemon.connected,
    busy: session.busy,
    sidebarOpen,
    settings: session.settings,
    setSettings: session.set.setSettings,
    commandPaletteOpen,
    setCommandPaletteOpen,
    shortcutsModalOpen,
    setShortcutsModalOpen,
    hasBlockingModalOpen: Boolean(createWorkspaceOpen || teamDisableConfirmOpen || actions.rewindDialogTarget || actions.forkDialogTarget || lightboxImage),
    setNavPage,
    setRightDockOpen,
    setRightDockTab,
    setSideQuestionQuote: conv.setSideQuestionQuote,
    setSideQuestionFocusSignal: conv.setSideQuestionFocusSignal,
    chatScrollRef: conv.chatScrollRef,
    composerRef,
    handleNewSessionRef,
    flushAllStreamingToTurns: session.flushAllStreamingToTurns,
    showToast,
  })

  const fileTabs = useWorkspaceFileTabs({
    client,
    t,
    connected: daemon.connected,
    activeWorkspacePath: session.activeWorkspacePath,
    turns: session.turns,
    deliverables: session.deliverables,
    rightDockTab,
    maxRightDockWidth: chrome.maxRightDockWidth,
    setRightDockOpen,
    setRightDockTab,
    setRightDockWidth: chrome.rightDockPane.setSize,
    setSelectedDeliverable: session.set.setSelectedDeliverable,
    showToast,
    onWorkspaceReset: useCallback(() => {
      composer.clearComposer()
      conv.setSideQuestionQuote(null)
    }, [composer.clearComposer, conv.setSideQuestionQuote]),
  })

  const composerDrop = useComposerKnowledgeDrop({
    active: navPage === "workbench" && workbenchTab === "chat",
    connected: daemon.connected,
    isLocalTarget: client.getTarget().isLocal,
    kbClient: knowledge.kbClient,
    datasets: knowledge.datasets,
    refreshDatasets: knowledge.refreshDatasets,
    ensureDatasetMounted: knowledge.ensureDatasetMounted,
    onAttachChatFiles: composer.handleFilePick,
    onAppendAttachments: (blocks) => composer.setAttachments((prev) => [...prev, ...blocks]),
    onToast: showToast,
  })

  handleSseEventRef.current = useDaemonSseHandler({
    client,
    t,
    session,
    workspaceName,
    handleA2uiSseEvent: a2ui.handleA2uiSseEvent,
    handleKnowledgeTurnStarted: knowledge.handleTurnStarted,
    handleKnowledgeTurnFinished: knowledge.handleTurnFinished,
    recordKnowledgeCitations: knowledge.recordTurnCitations,
    refreshGlobalInbox: iceberg.refreshGlobalInbox,
    sendDesktopNotification: conv.sendDesktopNotification,
    showToast,
    setRightDockTab,
    setRightDockOpen,
  })

  onResetAuxStateRef.current = () => {
    fileTabs.setPreviewFile(null)
    conv.setActiveMinimapTurnId(null)
    conv.setExpandedCompactIds({})
    composer.setAtFiles([])
    composer.setPastedTexts([])
    setOverviewPopoverOpen(false)
  }

  const handleRegenerateTurn = useCallback((prompt: string) => { void handleSendRef.current(prompt) }, [])
  const handleContinueErrorTurn = useCallback(() => { void handleSendRef.current("请继续完成上一轮未完成的步骤") }, [])
  const overviewPendingItems = useMemo(() => mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items), [iceberg.localMicroCards, iceberg.globalInbox.items])
  const openKnowledgeDoc = useCallback((datasetId: string, documentId: string, focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null }) => { setKnowledgeFocus({ datasetId, documentId, chunkId: focus?.chunkId ?? null, startOffset: focus?.startOffset ?? null, endOffset: focus?.endOffset ?? null }); void knowledge.refreshDatasets(); setNavPage("knowledge") }, [knowledge.refreshDatasets])
  const openControlPlane = useCallback(() => { setNavPage("harness"); void daemon.refreshHarnessOverview() }, [daemon.refreshHarnessOverview])
  const openSidePanelTarget = useCallback((tgt: RightDockTab) => { setRightDockTab(tgt); setRightDockOpen(true) }, [])
  const handleResolveConflict = useCallback(async (conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution) => {
    const activeExec = (session.harnessOverview?.executions ?? []).find((ex) => ex.taskId === conflict.taskId && ["RUNNING", "LEASED", "ACTIVE", "READY"].includes((ex.status || "").toUpperCase()))
    await executeSyncConflictResolution(conflict, resolution, {
      gitClient: gitWorktreeClient, daemonClient: client, activeExecutionId: activeExec?.executionId ?? null,
      refreshAll: async () => { await Promise.all([daemon.refreshHarnessOverview(), iceberg.refreshGlobalInbox()]) },
      openControlPlane, inspectTask: (tid) => void iceberg.handleInspectTask({ taskId: tid, workspacePath: conflict.workspacePath ?? session.activeWorkspacePath, source: "local" }),
      showToast,
      messages: { branchCreated: (b) => t("overviewPanel.conflictBranchCreated", { branch: b }), branchFallback: t("overviewPanel.conflictBranchFallback"), adoptedRemote: t("overviewPanel.conflictAdoptedRemote"), keptLocal: t("overviewPanel.conflictKeptLocal") },
    })
  }, [client, daemon, gitWorktreeClient, iceberg, openControlPlane, session.activeWorkspacePath, session.harnessOverview?.executions, showToast, t])

  const poolAlerts = session.harnessOverview?.runtimePool?.activeAlerts ?? []
  const chatProcessMode: ChatProcessMode = useMemo(() => {
    const raw = session.settings?.values?.general?.chatProcessMode
    return raw === "standard" || raw === "detailed" || raw === "expanded" ? raw : "concise"
  }, [session.settings])
  const readingMaxWidthPx = useMemo(() => {
    const raw = Number(session.settings?.values?.general?.transcriptWidthPercent ?? 64)
    const pct = Number.isFinite(raw) ? Math.max(50, Math.min(90, raw)) : 64
    return Math.round(640 + ((pct - 50) / 40) * 380)
  }, [session.settings])
  const skillsByName = useMemo(() => {
    const map = new Map<string, SkillItem>()
    for (const s of session.skills) if (s.name) map.set(s.name.toLowerCase(), s)
    return map
  }, [session.skills])

  const activeApproval = session.approvals[0] ?? null
  const activeQuestion = activeApproval ? null : (session.questions[0] ?? null)
  const effectiveContextLimit = useMemo(
    () => Math.max(1024, session.activeModelMeta?.contextWindow || session.stats.contextLimit || 128000),
    [session.activeModelMeta?.contextWindow, session.stats.contextLimit],
  )
  const modeInfo = useMemo(() => {
    const k = normalizeModeKey(session.mode)
    return { label: t(`modes.${k}.label`), desc: t(`modes.${k}.desc`), icon: modeDisplay(k).icon }
  }, [session.mode, t])

  const isEmptyLanding = navPage === "workbench" && workbenchTab === "chat" && session.turns.length === 0 && !session.busy
  const showWorkbenchTabs = navPage === "workbench" && (session.turns.length > 0 || session.trajectory.length > 0 || workbenchTab !== "chat")
  const showTelemetryFooter = session.turns.length > 0 || session.stats.turns > 0 || session.stats.totalTokens > 0
  const activeWorkspaceObj = useMemo(
    () =>
      session.workspaces.find(
        (w) =>
          (session.activeWorkspacePath && w.workspace?.toLowerCase() === session.activeWorkspacePath.toLowerCase()) ||
          w.workspaceName === workspaceName,
      ) ?? null,
    [session.activeWorkspacePath, workspaceName, session.workspaces],
  )
  const activeWorkspaceBranch = activeWorkspaceObj?.branch || null
  const gitChangedFilesCount = Math.max(session.files.length, activeWorkspaceObj?.modifiedFiles?.length ?? 0)
  const enabledPluginCount = session.plugins.filter((p) => p.enabled).length

  const sharedSlotProps = useMemo(
    () => ({
      session: {
        workspace: workspaceName,
        workspaceName,
        mode: session.mode,
        planMode: session.planMode,
        busy: session.busy,
        configured: daemon.connected,
        provider: session.config?.provider ?? "openai",
        protocol: session.protocol,
        model: session.model,
        contextTokens: session.stats.contextTokens,
        contextLimit: effectiveContextLimit,
        modifiedFiles: session.files,
        mcpServers: [],
        pendingApprovals: session.approvals,
      },
      stats: session.stats,
      settings: session.settings?.values,
    }),
    [
      daemon.connected, effectiveContextLimit, session.approvals, session.busy, session.config?.provider,
      session.files, session.mode, session.model, session.planMode, session.protocol,
      session.settings?.values, session.stats, workspaceName,
    ],
  )

  const rightDockPluginTabs = useMemo<KeyedSlotEntry[]>(() => {
    const merged = new Map<string, KeyedSlotEntry>()
    for (const entry of slotRegistry.getKeyedEntries("rightbar.tab")) merged.set(entry.key, entry)
    for (const entry of slotRegistry.getKeyedEntries("rightdock.tab")) merged.set(entry.key, entry)
    return Array.from(merged.values()).sort((a, b) => a.order - b.order)
  }, [slotRegistry, slotRevision])

  const sessionHasGoalInteraction = useMemo(() => {
    if (goalEditing) return true
    return session.turns.some((turn) => {
      if (turn.role === "user" && /^\s*\/goal\b/i.test(turn.text)) return true
      if (turn.role !== "assistant") return false
      const tools = [...(turn.tools || []), ...(turn.timeline || []).filter((i) => i.kind === "tool").map((i) => i.tool)]
      return tools.some((tl) => {
        const v = (tl.verb || "").toLowerCase()
        const r = (tl.rawName || "").toLowerCase()
        return v === "goal" || v === "harnessgoal" || r === "goal_manage" || r === "harness_goal_manage"
      })
    })
  }, [goalEditing, session.turns])

  const composerCardElement = (
    <FloatingComposerCard
      client={client}
      connected={daemon.connected}
      session={session}
      composer={composer}
      composerDrop={composerDrop}
      knowledge={knowledge}
      isEmptyLanding={isEmptyLanding}
      composerRef={composerRef}
      effortMenuOpen={effortMenuOpen}
      setEffortMenuOpen={setEffortMenuOpen}
      slotRegistry={slotRegistry}
      sharedSlotProps={sharedSlotProps}
      sessionActiveGoal={sessionHasGoalInteraction ? session.activeGoal : null}
      goalEditing={goalEditing}
      goalDraft={goalDraft}
      onChangeGoalDraft={setGoalDraft}
      onStartEditGoal={(initial) => { setGoalDraft(initial); setGoalEditing(true) }}
      onCancelEditGoal={() => setGoalEditing(false)}
      onSaveGoal={() => void actions.handleSaveGoal()}
      onDeleteGoal={() => void actions.handleDeleteGoal()}
      onToggleGoalPause={() => void actions.handleToggleGoalPause()}
      onToggleGoalAutoContinue={() => {
        if (!session.activeGoal) return
        void client.manageActiveGoal({ operation: "configure", autoContinue: !session.activeGoal.autoContinue }).then((res) => {
          session.set.setActiveGoal(res.goal)
          showToast(res.goal?.autoContinue ? "已开启 Goal 自动续跑（idle 时自动推进下一轮）" : "已关闭 Goal 自动续跑")
        })
      }}
      onOpenWorkspaceFile={fileTabs.handleOpenWorkspaceFileCb}
      onOpenSideQuestion={conv.handleOpenSideQuestion}
      onPreviewImage={setLightboxImage}
      onTogglePlanMode={(en) => void actions.handleTogglePlanMode(en)}
      onOpenSecretVault={() => iceberg.setShowSecretEntryCard(true)}
      onOpenRightDockFiles={() => { setRightDockTab("files"); setRightDockOpen(true) }}
      onOpenKnowledgeWorkspace={() => { void knowledge.refreshDatasets(); setNavPage("knowledge") }}
      onDisablePlugin={daemon.handleDisablePlugin}
      onSetReasoning={(lvl) => void actions.handleSetReasoning(lvl)}
      onOpenModelsPage={() => setNavPage("models")}
      showToast={showToast}
    />
  )

  const leftSidebarElement = (
    <LeftSidebar
      open={chrome.isMobileViewport ? true : sidebarOpen}
      width={chrome.isMobileViewport ? 272 : chrome.leftSidebarPane.size}
      dragging={chrome.leftSidebarPane.dragging}
      onToggleOpen={() => (chrome.isMobileViewport ? chrome.setMobileDrawerOpen(false) : setSidebarOpen((v) => !v))}
      brandSlot={
        <SlotSingleView
          registry={slotRegistry}
          slotId="sidebar.brand"
          props={sharedSlotProps}
          compact
          onDisablePlugin={daemon.handleDisablePlugin}
          fallback={
            <div className="flex min-w-0 items-center gap-2">
              <BrandMark />
              <span className="truncate text-[14.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
                AI4J Studio
              </span>
            </div>
          }
        />
      }
      brandMarkOnly={<BrandMark />}
      navPage={navPage}
      workbenchTab={workbenchTab}
      onSelectNav={(page, tab) => {
        setNavPage(page)
        if (tab) setWorkbenchTab(tab)
        else if (page === "workbench") setWorkbenchTab("chat")
        if (page === "harness") void daemon.refreshHarnessOverview()
        if (page === "inbox") void iceberg.refreshGlobalInbox()
        if (page === "knowledge") void knowledge.refreshDatasets()
        if (chrome.isMobileViewport) chrome.setMobileDrawerOpen(false)
      }}
      onOpenCommandPalette={() => {
        if (chrome.isMobileViewport) chrome.setMobileDrawerOpen(false)
        setCommandPaletteOpen(true)
      }}
      pluginMainPanels={slotRegistry.getKeyedEntries("main.panel")}
      enabledPluginCount={enabledPluginCount}
      knowledgeDirtyCount={knowledge.totalDirtyCount}
      harnessAlertCount={iceberg.globalInbox.totalCount}
      workspaceName={workspaceName}
      workspacePath={session.activeWorkspacePath}
      switchingWorkspacePath={actions.switchingWorkspacePath}
      workspaces={session.workspaces}
      sessions={session.sessions}
      sessionsLoading={session.sessionsLoading}
      activeSessionId={session.activeSessionId} activeSessionBusy={session.busy}
      activePendingApprovalCount={session.approvals.length} activePendingQuestionCount={session.questions.length}
      harnessOverview={session.harnessOverview} agentsSnapshot={session.agentsSnapshot} pendingDecisions={overviewPendingItems} workspaceInboxSummaries={iceberg.globalInbox.workspaceSummaries}
      connected={daemon.connected}
      theme={chrome.theme}
      onToggleTheme={chrome.handleToggleTheme}
      onNewSession={() => {
        if (chrome.isMobileViewport) chrome.setMobileDrawerOpen(false)
        void actions.handleNewSession()
      }}
      onRefresh={() => void daemon.connectDaemon()}
      onSwitchWorkspace={(wsPath) => {
        if (chrome.isMobileViewport) chrome.setMobileDrawerOpen(false)
        void actions.handleSwitchWorkspace(wsPath)
      }}
      onOpenCreateWorkspace={() => {
        if (chrome.isMobileViewport) chrome.setMobileDrawerOpen(false)
        setCreateWorkspaceOpen(true)
      }}
      onEditWorkspace={(ws) => {
        if (chrome.isMobileViewport) chrome.setMobileDrawerOpen(false)
        setEditingWorkspace(ws)
      }}
      onRemoveWorkspace={async (wsPath) => {
        try {
          session.set.setWorkspaces(await client.removeWorkspace(wsPath))
          showToast(t("appWave3.workspaceRemoved"))
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onResumeSession={(sid) => {
        if (chrome.isMobileViewport) chrome.setMobileDrawerOpen(false)
        void actions.handleResumeSession(sid)
      }}
      onRenameSession={async (sid, title) => {
        try {
          session.set.setSessions(await client.renameSession(sid, title))
          showToast(t("appWave3.sessionRenamed"))
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onPinSession={async (sid, pinned) => {
        try {
          session.set.setSessions(await client.pinSession(sid, pinned))
          showToast(pinned ? t("appWave3.sessionPinned") : t("appWave3.sessionUnpinned"))
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onArchiveSession={async (sid, archived) => {
        try {
          session.set.setSessions(await client.archiveSession(sid, archived))
          showToast(archived ? t("appWave3.sessionArchived") : t("appWave3.sessionUnarchived"))
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onAutoTitleSession={async (sid) => {
        try {
          await client.autoTitleSession(sid)
          showToast(t("appWave3.generatingTitle"))
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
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
        <div className="relative flex h-[100dvh] w-screen overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
          <WindowControls />

          {daemon.appBooting && (
            <div
              role="status"
              aria-live="polite"
              className="fixed inset-0 z-[var(--ai4j-z-splash,100)] flex flex-col items-center justify-center bg-[var(--ai4j-surface-overlay)] backdrop-blur-xs transition-opacity"
            >
              <div data-splash-drag-region="true" data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className="absolute inset-x-0 top-0 h-12 select-none" />
              <div className="flex flex-col items-center gap-4">
                <div className="flex h-14 w-14 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] shadow-xs">
                  <BrandMark className="h-8 w-8 animate-pulse" />
                </div>
                <div className="flex flex-col items-center gap-1.5">
                  <span className="text-[17px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">AI4J Studio</span>
                  <div className="flex items-center gap-2 text-[12.5px] text-zinc-500 dark:text-zinc-400">
                    <Loader2 className="h-3.5 w-3.5 animate-spin text-zinc-400" />
                    <span>{t("chat.syncingWorkspace")}</span>
                  </div>
                </div>
              </div>
            </div>
          )}

          {/* D16: Single persistent LeftSidebar mounted permanently across ALL pages */}
          {!chrome.isMobileViewport && (
            <>
              {leftSidebarElement}
              {sidebarOpen && (
                <ResizeHandle
                  edge="grow-right"
                  currentSize={chrome.leftSidebarPane.size}
                  minSize={200}
                  maxSize={chrome.maxLeftSidebarWidth}
                  onResize={chrome.leftSidebarPane.setSize}
                  onReset={chrome.leftSidebarPane.resetSize}
                  onDraggingChange={chrome.leftSidebarPane.setDragging}
                />
              )}
            </>
          )}
          {chrome.isMobileViewport && chrome.mobileDrawerOpen && (
            <div className="fixed inset-0 z-50 flex" role="dialog" aria-modal="true" aria-label={t("mobile.openMenu")}>
              <div className="fixed inset-0 bg-black/45 backdrop-blur-[1px] transition-opacity" onClick={() => chrome.setMobileDrawerOpen(false)} />
              <div className="relative z-10 flex h-full max-w-[85vw] shadow-2xl">{leftSidebarElement}</div>
            </div>
          )}

          <main className="relative flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
            {actions.switchingWorkspacePath && (
              <div role="status" aria-label={t("chat.syncingWorkspace")} className="pointer-events-none absolute inset-x-0 top-0 z-30 h-[2px] overflow-hidden bg-blue-500/15">
                <div className="h-full w-1/2 animate-pulse rounded-full bg-gradient-to-r from-transparent via-blue-500 to-transparent" />
              </div>
            )}

            <WorkbenchHeader
              navPage={navPage}
              workbenchTab={workbenchTab}
              showWorkbenchTabs={showWorkbenchTabs}
              isEmptyLanding={isEmptyLanding}
              isMobileViewport={chrome.isMobileViewport}
              isMac={isMac}
              workspaceName={workspaceName}
              activeWorkspacePath={session.activeWorkspacePath}
              sessionTitle={
                session.activeSessionId
                  ? sanitizeSessionTitle(session.sessions.find((s) => s.sessionId === session.activeSessionId)?.summary, session.activeSessionId, "") || null
                  : null
              }
              hasPairedDeviceToken={daemon.hasPairedDeviceToken}
              modeInfo={modeInfo}
              agentsSnapshot={session.agentsSnapshot}
              jobs={session.jobs}
              files={session.files}
              deliverables={session.deliverables}
              activeGoal={session.activeGoal}
              enabledPluginCount={enabledPluginCount}
              turnsCount={session.turns.length}
              trajectoryCount={session.trajectory.length}
              pluginConversationViews={slotRegistry.getKeyedEntries("conversation.view")}
              rightDockOpen={rightDockOpen}
              rightDockOverlay={chrome.viewportWidth < 1080}
              rightDockTab={rightDockTab}
              overviewPopoverOpen={overviewPopoverOpen}
              overviewCardSlot={
                <SessionOverviewCard
                  modifiedFiles={session.files} deliverables={session.deliverables} agents={session.agentsSnapshot} jobs={session.jobs}
                  harnessOverview={session.harnessOverview} pendingItems={overviewPendingItems} turns={session.turns} availableSkills={session.skills}
                  citationsByTurn={knowledge.citationsByTurn} datasets={knowledge.datasets} onOpenTarget={openSidePanelTarget}
                  onOpenDecisions={(sc) => { setDecisionsScope(sc ?? "workspace"); openSidePanelTarget("decisions") }}
                  onOpenCapabilities={() => setNavPage("plugins")} onInspectJob={(j) => { setSelectedInspectJob(j); openSidePanelTarget("jobs") }}
                  onOpenFile={fileTabs.handleOpenWorkspaceFileCb} onSelectDeliverable={session.set.setSelectedDeliverable}
                  onSelectTask={(tid) => iceberg.setSelectedDrawerTaskId(tid)} onSelectWorker={(wid) => { setSelectedWorkerId(wid); openSidePanelTarget("worker") }}
                  onOpenKnowledgeCitation={(citation, all) => { knowledge.setActiveCitationTarget({ citation, allCitations: all }); openSidePanelTarget("knowledge") }}
                  onOpenInKnowledge={openKnowledgeDoc} onOpenControlPlane={openControlPlane} onClose={() => setOverviewPopoverOpen(false)}
                />
              }
              daemonReconnect={daemon.daemonReconnect}
              connectError={daemon.connectError}
              ambientRunningCount={iceberg.ambientRunningCount}
              ambientPendingCount={overviewPendingItems.length}
              poolAlertCount={poolAlerts.length}
              poolAlertLabel={poolAlerts.length === 1 && poolAlerts[0]?.poolGroup ? t("computePool.headerPoolExhaustedSingle", { pool: poolAlerts[0].poolGroup }) : undefined}
              onOpenComputePool={() => { setSettingsInitialSection(SETTINGS_MODELS_ID); setNavPage("settings") }}
              onOpenControlPlane={openControlPlane}
              onOpenMobileDrawer={() => chrome.setMobileDrawerOpen(true)}
              onSelectNavPage={setNavPage}
              onSelectWorkbenchTab={setWorkbenchTab}
              onOpenRightDockTab={openSidePanelTarget}
              onToggleRightDock={() => setRightDockOpen((v) => !v)}
              onSetOverviewPopoverOpen={setOverviewPopoverOpen}
              onReconnectDaemon={() => void daemon.connectDaemon()}
              onExportMarkdown={() => void conv.exportConversationMarkdown()}
              onOpenDistillKnowledge={() => setDistillModalOpen(true)}
              onOpenCommandPalette={() => setCommandPaletteOpen(true)}
              onUndo={() => void actions.handleUndo()}
              onSelectDeliverable={session.set.setSelectedDeliverable}
              onFocusGoal={() => { setNavPage("workbench"); setWorkbenchTab("chat"); setGoalDraft(session.activeGoal?.title ?? ""); setGoalEditing(true) }}
            />

            <AppSecondaryViews
              client={client} connected={daemon.connected} session={session} knowledge={knowledge} iceberg={iceberg}
              navPage={navPage} workbenchTab={workbenchTab} workspaceName={workspaceName} theme={chrome.theme} isMac={isMac}
              effectiveContextLimit={effectiveContextLimit} poolAlertCount={poolAlerts.length} settingsInitialSection={settingsInitialSection}
              updateCheckToken={updateCheckToken} desktopNotificationsEnabled={conv.desktopNotificationsEnabled} knowledgeFocus={knowledgeFocus}
              slotRegistry={slotRegistry} sharedSlotProps={sharedSlotProps} setNavPage={setNavPage} setWorkbenchTab={setWorkbenchTab}
              onConsumeUpdateCheckToken={() => setUpdateCheckToken(0)} onClearKnowledgeFocus={clearKnowledgeFocus}
              onToggleTheme={chrome.handleToggleTheme} onToggleDesktopNotifications={conv.handleToggleDesktopNotifications}
              onToggleTeamCollaboration={(next) => void actions.handleToggleTeamCollaboration(next)} onUpdateSettingsSection={chrome.handleUpdateSettingsSection}
              onRefreshSettings={chrome.handleRefreshSettings} onRefreshHarnessOverview={daemon.refreshHarnessOverview}
              onSwitchWorkspace={actions.handleSwitchWorkspace} onSwitchNode={actions.handleSwitchNode} onCompact={actions.handleCompact}
              onResumeSession={actions.handleResumeSession} onJumpToSession={actions.handleJumpToSession} onRefreshModelMeta={actions.handleRefreshModelMeta} onModeChange={actions.handleModeChange}
              onSetComposerText={composer.setComposerText} onOpenWorkspaceFile={fileTabs.handleOpenWorkspaceFileCb}
              onOpenCommandPalette={() => setCommandPaletteOpen(true)} onDisablePlugin={daemon.handleDisablePlugin}
              onZoomImage={setLightboxImage} onResolveConflict={handleResolveConflict} showToast={showToast}
            >
              <div className="flex min-h-0 flex-1 overflow-hidden">
                <div className="flex min-h-0 min-w-0 flex-1 flex-col">
                  {session.interruptedTurn && (
                    <div className="flex flex-wrap items-center justify-between gap-2 border-b border-amber-200/80 bg-amber-50/75 px-6 py-2 text-[12px] dark:border-amber-900/50 dark:bg-amber-500/12">
                      <div className="flex min-w-0 flex-1 items-center gap-2 text-amber-900 dark:text-amber-200">
                        <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" />
                        <span className="truncate font-medium">
                          {t("chat.interruptedBanner", { stepCount: session.interruptedTurn.stepCount, snippet: session.interruptedTurn.userText.slice(0, 48) })}
                        </span>
                      </div>
                      <div className="flex shrink-0 items-center gap-1.5">
                        <button type="button" disabled={session.busy} onClick={() => void actions.handleContinueInterruptedTurn()} className="rounded-md bg-amber-600 px-2.5 py-1 text-[11.5px] font-medium text-white transition-colors hover:bg-amber-700 disabled:opacity-50 cursor-pointer">
                          {t("chat.interruptedContinue")}
                        </button>
                        <button type="button" onClick={() => void actions.handleDismissInterruptedTurn()} className="rounded-md border border-amber-300/80 bg-white/80 px-2.5 py-1 text-[11.5px] font-medium text-amber-800 transition-colors hover:bg-amber-100/70 dark:border-amber-700/60 dark:bg-amber-950/40 dark:text-amber-200 dark:hover:bg-amber-900/50 cursor-pointer">
                          {t("chat.interruptedDismiss")}
                        </button>
                      </div>
                    </div>
                  )}

                  {isEmptyLanding ? (
                    <EmptyLandingHero
                      harnessOverview={session.harnessOverview}
                      workspaceName={workspaceName}
                      activeWorkspacePath={session.activeWorkspacePath}
                      activeWorkspaceBranch={activeWorkspaceBranch}
                      workspaces={session.workspaces}
                      switchingWorkspacePath={actions.switchingWorkspacePath}
                      gitChangedFilesCount={gitChangedFilesCount}
                      mode={session.mode}
                      modeSwitching={actions.modeSwitching}
                      canRedo={session.canRedo}
                      redoing={actions.redoing}
                      busy={session.busy}
                      isMac={isMac}
                      composerCard={composerCardElement}
                      branchSlot={
                        <GitWorktreePopover gitClient={gitWorktreeClient} workspacePath={session.activeWorkspacePath} fallbackBranch={activeWorkspaceBranch} fallbackDirtyCount={gitChangedFilesCount} bordered side="bottom" align="start" onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)} onBranchChanged={() => void daemon.connectDaemon()} onToast={showToast} />
                      }
                      onOpenHarnessBrief={() => {
                        setRightDockTab("task")
                        setRightDockOpen(true)
                        void daemon.refreshHarnessOverview()
                      }}
                      onSelectMode={(m) => void actions.handleModeChange(m)}
                      onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)}
                      onSelectNoProject={() => void actions.handleSwitchWorkspace(NO_PROJECT_WORKSPACE_ID)}
                      onOpenCreateWorkspace={() => setCreateWorkspaceOpen(true)}
                      onOpenRightWorkspaceFiles={() => { setRightDockTab("files"); setRightDockOpen(true) }}
                      onRedo={() => void actions.handleRedo()}
                      onSelectStarterPrompt={(prompt) => void composer.handleSend(prompt)}
                    />
                  ) : (
                    <>
                      <ChatMessageStream
                        turns={session.turns}
                        visibleTurnsWindow={conv.visibleTurnsWindow}
                        loadingOlderHistory={conv.loadingOlderHistory}
                        activeSessionId={session.activeSessionId}
                        readingMaxWidthPx={readingMaxWidthPx}
                        streamingStore={session.streamingStore}
                        deliverables={session.deliverables}
                        minimapTurnPairs={conv.minimapTurnPairs}
                        activeMinimapTurnId={conv.activeMinimapTurnId}
                        minimapCompactBoundaries={conv.minimapCompactBoundaries}
                        expandedCompactIds={conv.expandedCompactIds}
                        copiedTurnId={conv.copiedTurnId}
                        openTurnUsageId={conv.openTurnUsageId}
                        turnFeedback={conv.turnFeedback}
                        busy={session.busy}
                        busyElapsedSec={session.busyElapsedSec}
                        compacting={session.compacting}
                        compactElapsedSec={session.compactElapsedSec}
                        turnRetry={session.turnRetry}
                        chatProcessMode={chatProcessMode}
                        skillsByName={skillsByName}
                        slotRegistry={slotRegistry}
                        sharedSlotProps={sharedSlotProps}
                        chatScrollRef={conv.chatScrollRef}
                        chatBottomRef={conv.chatBottomRef}
                        isNearBottomRef={conv.isNearBottomRef}
                        showScrollDown={conv.showScrollDown}
                        onShowScrollDownChange={conv.setShowScrollDown}
                        onLoadOlderHistory={conv.handleLoadOlderHistory}
                        onScheduleMinimapSync={conv.scheduleMinimapSync}
                        onJumpToTurn={conv.handleJumpToTurn}
                        onQuoteSelection={composer.handleQuoteSelection}
                        onOpenSideQuestion={conv.handleOpenSideQuestion}
                        onToggleCompact={conv.handleToggleCompactTurn}
                        onCopyTurnText={conv.handleCopyTurnText}
                        onRequestRewind={actions.handleRequestRewind}
                        onRequestFork={actions.handleRequestFork}
                        onEditResend={composer.handleEditResend}
                        onRegenerate={handleRegenerateTurn}
                        onContinueErrorTurn={handleContinueErrorTurn}
                        onToggleFeedback={conv.handleToggleTurnFeedback}
                        onToggleUsage={conv.handleToggleTurnUsage}
                        onDisablePlugin={daemon.handleDisablePlugin}
                        onOpenWorkspaceFile={fileTabs.handleOpenWorkspaceFileCb}
                        onReviewChanges={() => { setRightDockTab("changes"); setRightDockOpen(true) }}
                        onOpenInApp={fileTabs.handleOpenInAppCb}
                        resolveRawFileUrl={fileTabs.resolveRawFileUrl}
                        onZoomImage={setLightboxImage}
                        onPreviewDeliverable={(item) => { session.set.setSelectedDeliverable(item); openSidePanelTarget("deliverables") }}
                        a2uiInlineSurfacesByTurn={a2ui.inlineSurfacesByTurn}
                        a2uiCallbacks={a2uiTurnCallbacks}
                        knowledgeCitationsByTurn={knowledge.citationsByTurn}
                        resolveKnowledgeMediaUrl={(url) => knowledge.kbClient.resolveMediaUrl(url)}
                        onOpenKnowledgeCitation={(citation, all) => {
                          knowledge.setActiveCitationTarget({ citation, allCitations: all })
                          setRightDockTab("knowledge")
                          setRightDockOpen(true)
                        }}
                      />

                      <div className="shrink-0 px-3 pt-1 pb-[calc(0.75rem+env(safe-area-inset-bottom))] sm:px-6">
                        <div style={{ maxWidth: `${readingMaxWidthPx + 32}px` }} className="mx-auto space-y-2">
                          <ComposerInteractionCards
                            queuedPrompts={session.queuedPrompts}
                            queuedTrayExpanded={composer.queuedTrayExpanded}
                            onToggleQueuedTray={() => composer.setQueuedTrayExpanded((v) => !v)}
                            onSteerQueued={(item) => void composer.handleSteerQueuedPrompt(item)}
                            onEditQueued={(item) => void composer.handleEditQueuedPrompt(item)}
                            onRemoveQueued={(item) => void composer.handleRemoveQueuedPrompt(item)}
                            activeApproval={activeApproval}
                            approvalsCount={session.approvals.length}
                            isMobileViewport={chrome.isMobileViewport}
                            hasPairedDeviceToken={daemon.hasPairedDeviceToken}
                            pendingHighRiskApproval={pendingHighRiskApproval}
                            onSetPendingHighRisk={setPendingHighRiskApproval}
                            onApprove={(id, decision) => void client.approve(id, decision)}
                            activeQuestion={activeQuestion}
                            questionDraft={questionDraft}
                            onChangeQuestionDraft={setQuestionDraft}
                            onAnswerQuestion={(qId, ans) => void client.answerQuestion(qId, ans)}
                            activeA2uiSurface={a2ui.activeBlockingSurface}
                            a2uiBusyAction={a2ui.busyAction}
                            onA2uiUpdatePath={a2ui.handleUpdatePath}
                            onA2uiAction={a2ui.handleAction}
                            onA2uiRpc={a2ui.handleRpc}
                            onOpenFile={fileTabs.handleOpenWorkspaceFileCb}
                            canRedo={session.canRedo}
                            redoing={actions.redoing}
                            busy={session.busy}
                            onRedo={() => void actions.handleRedo()}
                          />

                          {composerCardElement}

                          <ComposerMetadataBar
                            workspaceName={workspaceName}
                            activeWorkspacePath={session.activeWorkspacePath}
                            workspaces={session.workspaces}
                            switchingWorkspacePath={actions.switchingWorkspacePath}
                            branchSlot={
                              <GitWorktreePopover gitClient={gitWorktreeClient} workspacePath={session.activeWorkspacePath} fallbackBranch={activeWorkspaceBranch} fallbackDirtyCount={gitChangedFilesCount} compact side="top" align="start" onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)} onBranchChanged={() => void daemon.connectDaemon()} onToast={showToast} />
                            }
                            approvalMode={session.approvalMode}
                            mode={session.mode}
                            modeSwitching={actions.modeSwitching}
                            showTelemetryFooter={showTelemetryFooter}
                            stats={session.stats}
                            contextLimit={effectiveContextLimit}
                            busy={session.busy}
                            busyElapsedSec={session.busyElapsedSec}
                            activeModelMeta={session.activeModelMeta}
                            mcpGateway={session.mcpGateway}
                            plugins={session.plugins}
                            settings={session.settings}
                            autoCompactEnabled={session.autoCompactEnabled}
                            autoCompactThresholdPercent={session.autoCompactThresholdPercent}
                            refreshingModelMeta={actions.refreshingModelMeta}
                            compacting={session.compacting}
                            slotRevision={slotRevision}
                            slotRegistry={slotRegistry}
                            sharedSlotProps={sharedSlotProps}
                            onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)}
                            onSelectNoProject={() => void actions.handleSwitchWorkspace(NO_PROJECT_WORKSPACE_ID)}
                            onOpenCreateWorkspace={() => setCreateWorkspaceOpen(true)}
                            onSelectApprovalMode={(next) => void actions.handleApprovalModeChange(next)}
                            onSelectMode={(m) => void actions.handleModeChange(m)}
                            onRefreshModelMeta={() => void actions.handleRefreshModelMeta()}
                            onUpdateAutoCompact={(enabled, pct) => void actions.handleUpdateAutoCompact(enabled, pct)}
                            onCompact={(focus) => void actions.handleCompact(focus)}
                            onDisablePlugin={daemon.handleDisablePlugin}
                          />
                        </div>
                      </div>
                    </>
                  )}
                </div>
              </div>
            </AppSecondaryViews>
          </main>

          {navPage === "workbench" && (
            <SidePanelHost
              key={session.activeWorkspacePath || workspaceName}
              open={rightDockOpen} activeTarget={rightDockTab} onSelectTarget={setRightDockTab}
              onAutoReveal={(tgt, deliv) => { if (deliv) session.set.setSelectedDeliverable(deliv); openSidePanelTarget(tgt) }}
              onClose={() => setRightDockOpen(false)} wide={chrome.sidePanelWide} onWideChange={chrome.setSidePanelWide}
              width={chrome.effectiveRightDockWidth} maxWidth={chrome.maxRightDockWidth}
              onResizeWidth={(w) => chrome.rightDockPane.setSize(Math.min(w, chrome.maxRightDockWidth))} onResetWidth={chrome.rightDockPane.resetSize}
              client={client} sessionId={session.activeSessionId} connected={daemon.connected}
              kbClient={knowledge.kbClient} knowledgeCitationTarget={knowledge.activeCitationTarget}
              onSelectKnowledgeCitation={knowledge.setActiveCitationTarget} onOpenInKnowledge={openKnowledgeDoc}
              jobs={session.jobs} agents={session.agentsSnapshot} deliverables={session.deliverables}
              selectedDeliverable={session.selectedDeliverable} onSelectDeliverable={session.set.setSelectedDeliverable}
              previewFile={fileTabs.previewFile} modifiedFiles={session.files} workspaceName={workspaceName}
              workspacePath={session.activeWorkspacePath} additionalFolders={session.activeWorkspaceAdditionalFolders}
              openFileTabs={fileTabs.openFileTabs} sessionFileDiffs={fileTabs.sessionFileDiffs}
              onOpenFile={fileTabs.handleOpenWorkspaceFileCb} onCloseFileTab={fileTabs.handleCloseFileTab}
              onToggleFileTabMode={fileTabs.handleToggleFileTabMode} onRefreshFileTab={fileTabs.handleRefreshFileTab}
              pluginTabs={rightDockPluginTabs} slotRegistry={slotRegistry} slotProps={sharedSlotProps}
              onDisablePlugin={daemon.handleDisablePlugin} onOpenInApp={fileTabs.handleOpenInAppCb}
              onKillJob={(jobId) => void client.killJob(jobId).then(() => { showToast(t("appWave3.jobTerminated", { id: jobId })); void client.listJobs().then(session.set.setJobs) })}
              onRefreshJobs={() => void client.listJobs().then(session.set.setJobs).catch(() => {})}
              onRefreshAgents={() => void daemon.refreshHarnessOverview()}
              onFollowUpAgent={(p) => { setNavPage("workbench"); setWorkbenchTab("chat"); if (p) composer.setComposerText(p, "end"); else window.requestAnimationFrame(() => composerRef.current?.focus()) }}
              onZoomImage={setLightboxImage} activeGoal={session.activeGoal}
              sideQuestionTurns={conv.sideQuestionTurns} onChangeSideQuestionTurns={conv.setSideQuestionTurns}
              sideQuestionQuote={conv.sideQuestionQuote} onClearSideQuestionQuote={() => conv.setSideQuestionQuote(null)}
              mainContextExcerpt={conv.mainContextExcerpt} onPromoteSideQuestionToMain={conv.handlePromoteSideQuestionToMain}
              onQuoteSelection={composer.handleQuoteSelection} onSideQuestionSelection={conv.handleOpenSideQuestion}
              sideQuestionFocusSignal={conv.sideQuestionFocusSignal}
              harnessBlueprints={session.harnessOverview?.agentBlueprints ?? []} harnessSquadRuns={session.harnessOverview?.squadRuns ?? []}
              harnessOverview={session.harnessOverview} selectedHarnessTaskId={iceberg.selectedDrawerTaskId}
              onSelectHarnessTaskId={iceberg.setSelectedDrawerTaskId} onRefreshHarnessOverview={daemon.refreshHarnessOverview}
              selectedWorkerId={selectedWorkerId} onSelectWorkerId={setSelectedWorkerId} onToast={showToast} initialInspectJob={selectedInspectJob}
              decisionsProps={{
                items: overviewPendingItems, defaultScope: decisionsScope, loading: iceberg.globalInboxLoading, activeWorkspacePath: session.activeWorkspacePath,
                onRefresh: iceberg.refreshGlobalInbox, onSelectWorkspace: actions.handleSwitchWorkspace, onJumpToSession: actions.handleJumpToSession, onInspectTask: iceberg.handleInspectTask,
                onApproveItem: iceberg.handleApproveItem, onRejectItem: iceberg.handleRejectItem, onAnswerEscalation: iceberg.handleAnswerEscalation,
                onResolveDecision: iceberg.handleResolveDecision, onSteerItem: iceberg.handleSteerItem, onCancelItem: iceberg.handleCancelItem,
                onResolveConflict: handleResolveConflict, onOpenControlPlane: openControlPlane,
              }}
            />
          )}

          <AppModalsHost
            client={client}
            session={session}
            actions={actions}
            knowledge={knowledge}
            composerDrop={composerDrop}
            isMac={isMac}
            theme={chrome.theme}
            isMobileViewport={chrome.isMobileViewport}
            sidebarOpen={sidebarOpen}
            mobileDrawerOpen={chrome.mobileDrawerOpen}
            rightDockOpen={rightDockOpen}
            commandPaletteOpen={commandPaletteOpen}
            setCommandPaletteOpen={setCommandPaletteOpen}
            shortcutsModalOpen={shortcutsModalOpen}
            setShortcutsModalOpen={setShortcutsModalOpen}
            lightboxImage={lightboxImage}
            setLightboxImage={setLightboxImage}
            distillModalOpen={distillModalOpen}
            setDistillModalOpen={setDistillModalOpen}
            createWorkspaceOpen={createWorkspaceOpen}
            setCreateWorkspaceOpen={setCreateWorkspaceOpen}
            editingWorkspace={editingWorkspace}
            setEditingWorkspace={setEditingWorkspace}
            teamDisableConfirmOpen={teamDisableConfirmOpen}
            setTeamDisableConfirmOpen={setTeamDisableConfirmOpen}
            secretVaultOpen={iceberg.showSecretEntryCard}
            onCloseSecretVault={() => iceberg.setShowSecretEntryCard(false)}
            onSaveSecretLocally={iceberg.handleSaveSecretLocally}
            onExportMarkdown={() => void conv.exportConversationMarkdown()}
            onOpenSecretVault={() => { setNavPage("workbench"); setWorkbenchTab("chat"); iceberg.setShowSecretEntryCard(true) }}
            onToggleTheme={chrome.handleToggleTheme}
            onToggleSidebar={() => (chrome.isMobileViewport ? chrome.setMobileDrawerOpen((v) => !v) : setSidebarOpen((v) => !v))}
            onToggleRightDock={() =>
              setRightDockOpen((prev) => {
                const next = !prev
                if (next) setNavPage("workbench")
                return next
              })
            }
            onOpenPreview={() => { setNavPage("workbench"); setRightDockTab("preview"); setRightDockOpen(true) }}
            onNavigate={(page, tab) => {
              setNavPage(page)
              if (tab) setWorkbenchTab(tab)
              else if (page === "workbench") setWorkbenchTab("chat")
              if (page === "harness") void daemon.refreshHarnessOverview()
            }}
            onAttachChatOnly={(dropped) => void composer.handleFilePick(dropped)}
            showToast={showToast}
          />
        </div>
      </SlotHocView>
    </GitHubPreviewProvider>
  )
}
