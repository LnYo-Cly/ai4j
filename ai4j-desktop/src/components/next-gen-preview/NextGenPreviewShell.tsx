import { Command, PanelLeftOpen, PanelRightClose, PanelRightOpen } from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessNavId, HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { SETTINGS_MODELS_ID, type SettingsExtraNavGroup } from "@/components/settings/SettingsSidebar"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { cn } from "@/lib/utils"
import type { MeshHttpTransport } from "@/services/meshClient"
import type { ChatTurn, HarnessOverview, SessionListItem, SessionSnapshot } from "@/types"
import type { NextGenExtensionsSubTab, NextGenGroupTab, NextGenRightDockBridge } from "@/types/nextGenPreview"
import { NextGenAutomationView } from "./NextGenAutomationView"
import { AddRemoteCenterWizard, BindProjectLedgerWizard } from "./NextGenCenterWizards"
import { NextGenConversationStage } from "./NextGenConversationStage"
import { NextGenExtensionsView } from "./NextGenExtensionsView"
import { NextGenBotStage, NextGenGroupStage, NextGenInboxStage } from "./NextGenInboxAndCollabStage"
import { NextGenLeftRail } from "./NextGenLeftRail"
import { CreateGroupModal, CreateTaskModal, EvidenceFullscreenModal } from "./NextGenModals"
import { NextGenRightDrawer } from "./NextGenRightDrawer"
import {
  buildNextGenSettingsExtraGroups,
  renderNextGenSettingsInfraSection,
  SETTINGS_NG_CENTERS_ID,
  SETTINGS_NG_RUNTIMES_ID,
} from "./NextGenSettingsInfraPanels"
import { NextGenTasksStage } from "./NextGenTasksAndLedgerStage"
import { useNextGenPreviewState } from "./useNextGenPreviewState"

export interface NextGenShellNavActions {
  onNavigateHarness: (nav: HarnessNavId) => void
  onOpenModels: () => void
  onOpenFileInDrawer: (
    path: string,
    opts?: { startLine?: number; endLine?: number; preferDiff?: boolean },
  ) => void
}

export interface NextGenSettingsRenderArgs {
  extraNavGroups: SettingsExtraNavGroup[]
  renderExtraSection: (activeId: string) => React.ReactNode
  requestedSection: string | null
  requestToken: number
}

export interface NextGenPreviewShellProps {
  isMac: boolean
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  sessions: SessionListItem[]
  activeSessionId: string | null
  liveTurns: ChatTurn[]
  harnessOverview: HarnessOverview | null
  harnessCtx: HarnessSubViewContext | null
  daemonClient?: MeshHttpTransport
  rightDock?: NextGenRightDockBridge | null
  mcpServerCount: number
  knowledgeElement: React.ReactNode
  memoryElement: React.ReactNode
  pluginsElement: React.ReactNode
  settingsElement?: React.ReactNode
  renderSettingsElement?: (args: NextGenSettingsRenderArgs) => React.ReactNode
  liveChatCanvas?: React.ReactNode
  onRegisterNavActions?: (actions: NextGenShellNavActions | null) => void
  onOpenCommandPalette: () => void
  onRefreshHarness?: () => Promise<void> | void
  onSwitchWorkspace: (workspacePath: string) => Promise<void> | void
  onResumeSession: (sessionId: string) => Promise<void> | void
  onNewSession: () => Promise<void> | void
  onSendLiveMessage: (text: string) => Promise<void> | void
  onOpenCreateWorkspace: () => void
  onToast: (message: string) => void
}

export function NextGenPreviewShell(props: NextGenPreviewShellProps) {
  const { t } = useTranslation()
  const state = useNextGenPreviewState(props)
  const leftPane = useResizablePane("ai4j:nextgen:left-rail", 252, 210, 340)
  const rightPane = useResizablePane("ai4j:nextgen:right-drawer", 460, 340, 720)
  const needsWindowControlsInset = hasOverlayWindowControls()

  const [extensionsTab, setExtensionsTab] = useState<NextGenExtensionsSubTab>("plugins")
  const [requestedSettingsSection, setRequestedSettingsSection] = useState<string | null>(null)
  const [settingsRequestToken, setSettingsRequestToken] = useState(0)
  const [requestedLiveTasksTab, setRequestedLiveTasksTab] = useState<
    "work" | "live" | "ledger" | null
  >(null)
  const [requestedTasksTabToken, setRequestedTasksTabToken] = useState(0)
  const [activePluginTabKey, setActivePluginTabKey] = useState<string | null>(null)

  const openSettingsSection = useCallback(
    (sectionId: string) => {
      setRequestedSettingsSection(sectionId)
      setSettingsRequestToken((n) => n + 1)
      state.setPrimaryNav("settings")
    },
    [state.setPrimaryNav],
  )

  // Auto-sync live App.tsx rightDock actions (clicking file links, [1] citations, Side Q&A, deliverables in chat)
  const liveDockOpen = props.rightDock?.open ?? false
  const liveDockTab = props.rightDock?.tab
  useEffect(() => {
    if (!liveDockOpen || !liveDockTab) return
    if (liveDockTab.startsWith("file:")) state.setDrawerTab("file_tab")
    else if (liveDockTab === "knowledge") state.setDrawerTab("citations")
    else if (liveDockTab === "side-question") state.setDrawerTab("side_question")
    else if (liveDockTab === "files") state.setDrawerTab("files")
    else if (liveDockTab === "preview") state.setDrawerTab("preview")
    else if (liveDockTab === "deliverables") state.setDrawerTab("deliverables")
    else if (liveDockTab === "jobs") state.setDrawerTab("jobs")
    else if (liveDockTab === "overview") state.setDrawerTab("changes")
    else if (props.rightDock?.pluginTabs.some((pt) => pt.key === liveDockTab)) {
      setActivePluginTabKey(liveDockTab)
      state.setDrawerTab("plugin")
    }
    state.setDrawerOpen(true)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [liveDockOpen, liveDockTab])

  // Register live Harness navigation callbacks for NextGenPreviewHost's harnessCtx
  useEffect(() => {
    if (!props.onRegisterNavActions) return
    props.onRegisterNavActions({
      onNavigateHarness: (nav) => {
        if (nav === "approvals") state.setPrimaryNav("inbox")
        else if (nav === "system") state.setPrimaryNav("automation")
        else if (nav === "agentSquad") {
          setExtensionsTab("agents")
          state.setPrimaryNav("extensions")
        } else if (nav === "presets") {
          setExtensionsTab("presets")
          state.setPrimaryNav("extensions")
        } else if (nav === "providers") openSettingsSection(SETTINGS_NG_RUNTIMES_ID)
        else if (nav === "center") openSettingsSection(SETTINGS_NG_CENTERS_ID)
        else {
          state.setPrimaryNav("project")
          state.setProjectTab("tasks")
          setRequestedLiveTasksTab(nav === "live" || nav === "ledger" ? nav : "work")
          setRequestedTasksTabToken((n) => n + 1)
        }
      },
      onOpenModels: () => openSettingsSection(SETTINGS_MODELS_ID),
      onOpenFileInDrawer: (path, opts) => {
        props.rightDock?.onOpenFile(path, opts)
        state.setDrawerTab("file_tab")
        state.setDrawerOpen(true)
      },
    })
    return () => props.onRegisterNavActions?.(null)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [props.onRegisterNavActions, props.rightDock, openSettingsSection])

  const settingsExtraNavGroups = useMemo(() => buildNextGenSettingsExtraGroups(t), [t])

  const renderSettingsInfra = (activeId: string) =>
    renderNextGenSettingsInfraSection({
      activeId,
      harnessCtx: props.harnessCtx,
      daemonClient: props.daemonClient,
      remoteCenters: state.centers.remoteCenters,
      onOpenAddCenter: (opts) => state.centers.openAddCenterWizard(opts),
      onRemoveCenter: state.centers.handleRemoveRemoteCenter,
      onSelectSettingsSection: openSettingsSection,
      hostAcceptEnabled: state.hostAcceptEnabled,
      onToggleHostAccept: (next) => {
        state.setHostAcceptEnabled(next)
        props.onToast(next ? "本机协作接单已开启" : "本机协作接单已暂停")
      },
      trustGrants: state.trustGrants,
      onTogglePeerReadAuto: (grantId, next) =>
        state.setTrustGrants((prev) =>
          prev.map((g) => (g.id === grantId ? { ...g, readOnlyAutoAllow: next } : g)),
        ),
      onToast: props.onToast,
      t,
    })

  const headerTitle = (() => {
    if (state.primaryNav === "inbox") return t("nextGenPreview.nav.inbox")
    if (state.primaryNav === "automation") return t("nextGenPreview.nav.automation")
    if (state.primaryNav === "knowledge") return t("nextGenPreview.nav.knowledge")
    if (state.primaryNav === "memory") return t("nextGenPreview.nav.memory")
    if (state.primaryNav === "extensions") return t("nextGenPreview.nav.extensions")
    if (state.primaryNav === "settings") return t("nextGenPreview.nav.settings")
    if (state.primaryNav === "bot") {
      return state.creatingBot
        ? t("nextGenPreview.bots.creatorTitle")
        : (state.activeBot?.name ?? "Bot")
    }
    if (state.primaryNav === "group") {
      return state.activeGroup?.name ?? t("nextGenPreview.groups.title")
    }
    return state.activeProject?.name ?? props.workspaceName
  })()

  return (
    <div
      data-testid="nextgen-preview-shell"
      className="flex h-full min-h-0 w-full flex-1 overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]"
    >
      <NextGenLeftRail
        open={state.sidebarOpen}
        width={leftPane.size}
        dragging={leftPane.dragging}
        isMac={props.isMac}
        primaryNav={state.primaryNav}
        railTab={state.railTab}
        pendingDecisionCount={state.pendingDecisionCount}
        projects={state.projectsWithUnread}
        activeProjectId={state.activeProject?.id ?? ""}
        activeSessionId={state.selectedSessionId}
        bots={state.bots}
        activeBotId={state.selectedBotId}
        groups={state.groups}
        activeGroupId={state.selectedGroupId}
        onToggleOpen={() => state.setSidebarOpen((v) => !v)}
        onSelectPrimaryNav={(nav) => {
          state.setPrimaryNav(nav)
          state.setCreatingBot(false)
        }}
        onChangeRailTab={state.setRailTab}
        onSelectProjectSession={state.handleSelectProjectSession}
        onCreateSession={state.handleCreateSession}
        onOpenProjectSettings={(projId) => state.setEditingSyncProjectId(projId)}
        onSelectBot={(botId) => {
          state.setSelectedBotId(botId)
          state.setCreatingBot(false)
          state.setPrimaryNav("bot")
        }}
        onOpenBotCreator={() => {
          state.setCreatingBot(true)
          state.setPrimaryNav("bot")
        }}
        onSelectGroup={(groupId) => {
          state.setSelectedGroupId(groupId)
          state.setPrimaryNav("group")
        }}
        onOpenCreateProject={props.onOpenCreateWorkspace}
        onOpenCreateGroup={() => state.setCreateGroupOpen(true)}
      />

      {state.sidebarOpen && (
        <ResizeHandle
          edge="grow-right"
          currentSize={leftPane.size}
          minSize={210}
          maxSize={340}
          onResize={leftPane.setSize}
          onReset={leftPane.resetSize}
          onDraggingChange={leftPane.setDragging}
        />
      )}

      <main className="flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        {/* 44px Clean Top Chrome: ZERO preview toggle button, ZERO bottom telemetry bar */}
        <header
          data-testid="nextgen-top-header"
          data-tauri-drag-region
          onMouseDown={handleTitlebarMouseDown}
          className={cn(
            "flex h-11 shrink-0 items-center justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-3.5 select-none",
            !state.sidebarOpen && props.isMac && "pl-[76px]",
            needsWindowControlsInset && "pr-[148px]",
          )}
        >
          <div className="flex min-w-0 items-center gap-2.5">
            {!state.sidebarOpen && (
              <button
                type="button"
                onClick={() => state.setSidebarOpen(true)}
                title={t("nextGenPreview.header.toggleSidebar")}
                className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <PanelLeftOpen className="h-4 w-4" />
              </button>
            )}
            <span className="truncate text-[13.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
              {headerTitle}
            </span>
            {state.primaryNav === "project" &&
              state.centers.getProjectBoundCenter(state.activeProject) && (
                <span className="hidden truncate text-[12px] text-[var(--ai4j-text-muted)] sm:inline">
                  · {state.centers.getProjectBoundCenter(state.activeProject)?.name}
                </span>
              )}

            {state.primaryNav === "project" && (
              <div
                role="tablist"
                aria-label="Project views"
                className="flex items-center gap-0.5 pl-1"
              >
                {(["chat", "tasks"] as const).map((tabId) => {
                  const active = state.projectTab === tabId
                  const label =
                    tabId === "chat"
                      ? t("nextGenPreview.projectTabs.chat")
                      : t("nextGenPreview.projectTabs.tasks")
                  return (
                    <button
                      key={tabId}
                      type="button"
                      role="tab"
                      aria-selected={active}
                      onClick={() => state.setProjectTab(tabId)}
                      className={cn(
                        "rounded-lg px-2.5 py-1 text-[12.5px] transition-colors cursor-pointer",
                        active
                          ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                          : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      {label}
                    </button>
                  )
                })}
              </div>
            )}

            {state.primaryNav === "group" && (
              <SegmentedControl<NextGenGroupTab>
                size="sm"
                value={state.groupTab}
                onValueChange={state.setGroupTab}
                options={[
                  { value: "chat", label: t("nextGenPreview.groupTabs.chat") },
                  { value: "tasks", label: t("nextGenPreview.groupTabs.tasks") },
                ]}
              />
            )}
          </div>

          <div className="flex shrink-0 items-center gap-1.5">
            <button
              type="button"
              data-testid="nextgen-cmdk-btn"
              onClick={props.onOpenCommandPalette}
              title={t("nextGenPreview.header.commandPalette")}
              className="inline-flex h-7 items-center gap-1 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 text-[11.5px] text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <Command className="h-3 w-3" />
              <span className="font-mono">K</span>
            </button>
            <button
              type="button"
              data-testid="nextgen-drawer-toggle"
              onClick={() => {
                if (state.drawerOpen) state.handleCloseDrawer()
                else state.setDrawerOpen(true)
              }}
              title={t("nextGenPreview.header.toggleDrawer")}
              className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {state.drawerOpen ? (
                <PanelRightClose className="h-4 w-4" />
              ) : (
                <PanelRightOpen className="h-4 w-4" />
              )}
            </button>
          </div>
        </header>

        <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
          {state.primaryNav === "inbox" && (
            <NextGenInboxStage
              projects={state.projectsWithUnread}
              decisions={state.decisions}
              healthAlerts={state.healthAlerts}
              onReconnectSource={state.handleReconnectSource}
              onOpenEvidence={state.openEvidenceInDrawer}
              onOpenCodeDiff={state.openCodeDiffInDrawer}
              onApprove={state.handleApproveDecision}
              onReject={state.handleRejectDecision}
              onFlywheelRework={state.handleFlywheelRework}
            />
          )}

          {state.primaryNav === "automation" && <NextGenAutomationView ctx={props.harnessCtx} />}
          {state.primaryNav === "knowledge" && props.knowledgeElement}
          {state.primaryNav === "memory" && props.memoryElement}
          {state.primaryNav === "extensions" && (
            <NextGenExtensionsView
              activeSubTab={extensionsTab}
              onChangeSubTab={setExtensionsTab}
              pluginsElement={props.pluginsElement}
              harnessCtx={props.harnessCtx}
              mcpServerCount={props.mcpServerCount}
            />
          )}
          {state.primaryNav === "settings" &&
            (props.renderSettingsElement
              ? props.renderSettingsElement({
                  extraNavGroups: settingsExtraNavGroups,
                  renderExtraSection: renderSettingsInfra,
                  requestedSection: requestedSettingsSection,
                  requestToken: settingsRequestToken,
                })
              : props.settingsElement)}

          {state.primaryNav === "project" && state.projectTab === "chat" && (
            <NextGenConversationStage
              isLiveProject={Boolean(state.activeProject?.live)}
              liveChatCanvas={props.liveChatCanvas}
              pendingProjectDecisions={state.decisions.filter(
                (d) => d.projectId === state.activeProject?.id && d.status === "pending",
              )}
              turns={state.activeSessionTurns}
              decisionsById={state.decisionsById}
              composerDraft={state.composerDraft}
              onComposerDraftChange={state.setComposerDraft}
              onSendMessage={state.handleSendChat}
              onOpenEvidence={state.openEvidenceInDrawer}
              onOpenCodeDiff={state.openCodeDiffInDrawer}
              onApproveDecision={state.handleApproveDecision}
              onRejectDecision={state.handleRejectDecision}
              onFlywheelRework={state.handleFlywheelRework}
              onUndoL0Edit={state.handleUndoL0Edit}
              onPromoteL0ToTask={state.handlePromoteL0ToTask}
            />
          )}

          {state.primaryNav === "project" &&
            state.projectTab === "tasks" &&
            state.activeProject && (
              <NextGenTasksStage
                projectId={state.activeProject.id}
                projectName={state.activeProject.name}
                isLiveProject={Boolean(state.activeProject.live)}
                ledgerMode={state.centers.getProjectLedgerMode(state.activeProject)}
                boundCenter={state.centers.getProjectBoundCenter(state.activeProject)}
                harnessCtx={props.harnessCtx}
                daemonClient={props.daemonClient}
                delegations={state.delegations}
                ledgerEntries={state.baseData.ledgerEntries}
                selectedTaskId={state.selectedTaskId}
                onSelectTask={state.openTaskInDrawer}
                onOpenCreateTask={() => state.setCreateTaskOpen(true)}
                onEnableLocalLedger={() =>
                  state.activeProject && state.centers.handleEnableLocalLedger(state.activeProject)
                }
                onConnectRemoteLedger={() =>
                  state.activeProject &&
                  state.centers.handleConnectRemoteFromOptIn(state.activeProject.id)
                }
                requestedLiveSubTab={requestedLiveTasksTab}
                requestedSubTabToken={requestedTasksTabToken}
                onToast={props.onToast}
              />
            )}

          {state.primaryNav === "bot" && (
            <NextGenBotStage
              bot={state.activeBot}
              creating={state.creatingBot}
              projects={state.projectsWithUnread}
              onOpenBotConfig={() => {
                state.setDrawerTab("bot")
                state.setDrawerOpen(true)
              }}
              onCreateBot={state.handleCreateBot}
            />
          )}

          {state.primaryNav === "group" && state.activeGroup && (
            <NextGenGroupStage
              group={state.activeGroup}
              groupTab={state.groupTab}
              decisionsById={state.decisionsById}
              linkedTasks={state.delegations.filter((d) =>
                state.activeGroup?.linkedTaskIds.includes(d.id),
              )}
              onSendMessage={state.handleSendGroupMessage}
              onOpenMembersDrawer={() => {
                state.setDrawerTab("group")
                state.setDrawerOpen(true)
              }}
              onSelectTask={state.openTaskInDrawer}
              onOpenEvidence={state.openEvidenceInDrawer}
              onOpenCodeDiff={state.openCodeDiffInDrawer}
              onApproveDecision={state.handleApproveDecision}
              onRejectDecision={state.handleRejectDecision}
              onFlywheelRework={state.handleFlywheelRework}
            />
          )}
        </div>
      </main>

      {state.drawerOpen && (
        <ResizeHandle
          edge="grow-left"
          currentSize={rightPane.size}
          minSize={340}
          maxSize={720}
          onResize={rightPane.setSize}
          onReset={rightPane.resetSize}
          onDraggingChange={rightPane.setDragging}
        />
      )}
      <NextGenRightDrawer
        open={state.drawerOpen}
        width={rightPane.size}
        dragging={rightPane.dragging}
        activeTab={state.drawerTab}
        activePluginKey={activePluginTabKey}
        isLiveProject={Boolean(state.activeProject?.live)}
        rightDock={props.rightDock}
        evidenceArtifacts={state.drawerArtifacts}
        activeEvidenceId={state.activeEvidenceId}
        diffFiles={state.drawerDiffFiles}
        selectedTask={state.selectedTask}
        activeBot={
          state.primaryNav === "bot" || state.drawerTab === "bot" ? state.activeBot : null
        }
        activeGroup={
          state.primaryNav === "group" || state.drawerTab === "group" ? state.activeGroup : null
        }
        onSelectTab={state.setDrawerTab}
        onSelectFileTab={(filePath) => {
          props.rightDock?.setTab(`file:${filePath.replace(/\\/g, "/")}`)
          state.setDrawerTab("file_tab")
        }}
        onSelectPluginTab={(pluginKey) => {
          setActivePluginTabKey(pluginKey)
          state.setDrawerTab("plugin")
        }}
        onSelectEvidence={state.setActiveEvidenceId}
        onOpenFullscreenEvidence={state.setFullscreenArtifact}
        onToggleBotField={(botId, field, next) =>
          state.setBots((prev) => prev.map((b) => (b.id === botId ? { ...b, [field]: next } : b)))
        }
        onOpenKnowledgeInNextGen={(dsId, docId, focus) => {
          props.rightDock?.onOpenInKnowledge(dsId, docId, focus)
          state.setPrimaryNav("knowledge")
        }}
        onClose={state.handleCloseDrawer}
      />

      <BindProjectLedgerWizard
        project={state.editingSyncProject}
        currentMode={state.centers.getProjectLedgerMode(state.editingSyncProject)}
        currentCenterId={
          state.editingSyncProject
            ? (state.centers.projectBindings[state.editingSyncProject.id]?.centerId ??
              state.editingSyncProject.sync.boundCenterId ?? null)
            : null
        }
        currentProjectKey={
          state.editingSyncProject
            ? (state.centers.projectBindings[state.editingSyncProject.id]?.projectKey ??
              state.editingSyncProject.sync.projectKey ?? state.editingSyncProject.name)
            : ""
        }
        remoteCenters={state.centers.remoteCenters}
        onClose={() => state.setEditingSyncProjectId(null)}
        onSaveBinding={(projectId, binding) => {
          const target = state.projectsWithUnread.find((p) => p.id === projectId)
          if (target) state.centers.handleSaveProjectBinding(target, binding)
        }}
        onRequestAddCenter={(resumeProjectId) => {
          state.setEditingSyncProjectId(null)
          state.centers.openAddCenterWizard({ resumeProjectId })
        }}
      />
      <AddRemoteCenterWizard open={state.centers.addCenterOpen} initialUrl={state.centers.addCenterInitialUrl} onClose={state.centers.closeAddCenterWizard} onConnected={state.centers.handleCenterConnected} onToast={props.onToast} />
      <CreateGroupModal open={state.createGroupOpen} projects={state.projectsWithUnread} onClose={() => state.setCreateGroupOpen(false)} onCreate={state.handleCreateGroup} />
      <CreateTaskModal open={state.createTaskOpen} onClose={() => state.setCreateTaskOpen(false)} onCreate={state.handleCreateTask} />
      <EvidenceFullscreenModal artifact={state.fullscreenArtifact} onClose={() => state.setFullscreenArtifact(null)} />
    </div>
  )
}
