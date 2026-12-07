import {
  Command,
  PanelLeftOpen,
  PanelRightClose,
  PanelRightOpen,
} from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { cn } from "@/lib/utils"
import type { MeshHttpTransport } from "@/services/meshClient"
import type { ChatTurn, HarnessOverview, SessionListItem, SessionSnapshot } from "@/types"
import type { NextGenGroupTab } from "@/types/nextGenPreview"
import { NextGenCapabilitiesView } from "./NextGenCapabilitiesView"
import { AddRemoteCenterWizard, BindProjectLedgerWizard } from "./NextGenCenterWizards"
import { NextGenConversationStage } from "./NextGenConversationStage"
import {
  NextGenBotStage,
  NextGenGroupStage,
  NextGenInboxStage,
} from "./NextGenInboxAndCollabStage"
import { NextGenLeftRail } from "./NextGenLeftRail"
import {
  CreateGroupModal,
  CreateTaskModal,
  EvidenceFullscreenModal,
} from "./NextGenModals"
import { NextGenRightDrawer } from "./NextGenRightDrawer"
import { NextGenTasksStage } from "./NextGenTasksAndLedgerStage"
import { useNextGenPreviewState } from "./useNextGenPreviewState"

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
  mcpServerCount: number
  knowledgeElement: React.ReactNode
  memoryElement: React.ReactNode
  pluginsElement: React.ReactNode
  settingsElement: React.ReactNode
  liveChatCanvas?: React.ReactNode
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
  const rightPane = useResizablePane("ai4j:nextgen:right-drawer", 440, 320, 680)
  const needsWindowControlsInset = hasOverlayWindowControls()

  const headerTitle = (() => {
    if (state.primaryNav === "inbox") return t("nextGenPreview.nav.inbox")
    if (state.primaryNav === "knowledge") return t("nextGenPreview.nav.knowledge")
    if (state.primaryNav === "memory") return t("nextGenPreview.nav.memory")
    if (state.primaryNav === "capabilities") return t("nextGenPreview.nav.capabilities")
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
              onClick={() => state.setDrawerOpen((v) => !v)}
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

          {state.primaryNav === "knowledge" && props.knowledgeElement}
          {state.primaryNav === "memory" && props.memoryElement}
          {state.primaryNav === "settings" && props.settingsElement}

          {state.primaryNav === "capabilities" && (
            <NextGenCapabilitiesView
              pluginsElement={props.pluginsElement}
              harnessCtx={props.harnessCtx}
              daemonClient={props.daemonClient}
              remoteCenters={state.centers.remoteCenters}
              onOpenAddCenter={() => state.centers.openAddCenterWizard()}
              onRemoveCenter={state.centers.handleRemoveRemoteCenter}
              onOpenLocalHubDrawer={state.openLocalHubInDrawer}
              hostAcceptEnabled={state.hostAcceptEnabled}
              onToggleHostAccept={(next) => {
                state.setHostAcceptEnabled(next)
                props.onToast(next ? "本机协作接单已开启" : "本机协作接单已暂停")
              }}
              trustGrants={state.trustGrants}
              onTogglePeerReadAuto={(grantId, next) =>
                state.setTrustGrants((prev) =>
                  prev.map((g) => (g.id === grantId ? { ...g, readOnlyAutoAllow: next } : g)),
                )
              }
              mcpServerCount={props.mcpServerCount}
              onToast={props.onToast}
            />
          )}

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
          minSize={320}
          maxSize={680}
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
        daemonClient={props.daemonClient}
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
        onSelectEvidence={state.setActiveEvidenceId}
        onOpenFullscreenEvidence={state.setFullscreenArtifact}
        onToggleBotField={(botId, field, next) =>
          state.setBots((prev) => prev.map((b) => (b.id === botId ? { ...b, [field]: next } : b)))
        }
        onConnectLocalHub={(hubUrl) => state.centers.openAddCenterWizard({ initialUrl: hubUrl })}
        onToast={props.onToast}
        onClose={() => state.setDrawerOpen(false)}
      />

      <BindProjectLedgerWizard
        project={state.editingSyncProject}
        currentMode={state.centers.getProjectLedgerMode(state.editingSyncProject)}
        currentCenterId={
          state.editingSyncProject
            ? (state.centers.projectBindings[state.editingSyncProject.id]?.centerId ??
              state.editingSyncProject.sync.boundCenterId ??
              null)
            : null
        }
        currentProjectKey={
          state.editingSyncProject
            ? (state.centers.projectBindings[state.editingSyncProject.id]?.projectKey ??
              state.editingSyncProject.sync.projectKey ??
              state.editingSyncProject.name)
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
      <AddRemoteCenterWizard
        open={state.centers.addCenterOpen}
        initialUrl={state.centers.addCenterInitialUrl}
        onClose={state.centers.closeAddCenterWizard}
        onConnected={state.centers.handleCenterConnected}
        onToast={props.onToast}
      />
      <CreateGroupModal
        open={state.createGroupOpen}
        projects={state.projectsWithUnread}
        onClose={() => state.setCreateGroupOpen(false)}
        onCreate={state.handleCreateGroup}
      />
      <CreateTaskModal
        open={state.createTaskOpen}
        onClose={() => state.setCreateTaskOpen(false)}
        onCreate={state.handleCreateTask}
      />
      <EvidenceFullscreenModal
        artifact={state.fullscreenArtifact}
        onClose={() => state.setFullscreenArtifact(null)}
      />
    </div>
  )
}
