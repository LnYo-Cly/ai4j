import { useMemo } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import { SideQuestionPanel } from "@/components/ai/SideQuestionPanel"
import {
  WorkspaceFileTabViewer,
  type OpenFileTabItem,
} from "@/components/ai/WorkspaceFileTabViewer"
import { RightDockAgentsTab } from "@/components/dock/RightDockAgentsTab"
import { RightDockChangesTab } from "@/components/dock/RightDockChangesTab"
import { RightDockDeliverablesTab } from "@/components/dock/RightDockDeliverablesTab"
import { RightDockFilesTab } from "@/components/dock/RightDockFilesTab"
import { RightDockHeader } from "@/components/dock/RightDockHeader"
import { RightDockJobsTab } from "@/components/dock/RightDockJobsTab"
import { useRightDockState } from "@/components/dock/useRightDockState"
import { TaskInspectDrawerPane } from "@/components/iceberg/TaskInspectDrawerPane"
import { KnowledgeCitationDockPane } from "@/components/knowledge/KnowledgeCitationDockPane"
import { ResizeHandle } from "@/components/ui/resize-handle"
import { hasOverlayWindowControls } from "@/components/WindowControls"
import { LivePreviewPane } from "@/components/workbench/LivePreviewPane"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import {
  SlotKeyedView,
  type KeyedSlotEntry,
  type SlotRenderProps,
  type UiSlotRegistry,
} from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal,
  AgentsSnapshot,
  DeliverableItem,
  ExternalAppTarget,
  FileReadResult,
  HarnessBlueprint,
  HarnessOverview,
  HarnessSquadRun,
  JobsSnapshot,
  QuotedSnippet,
  RightDockTab,
  SideQuestionTurn,
  TeamBoardSnapshot,
  WorkspaceFolderItem,
} from "@/types"
import type { KnowledgeCitationFocusTarget } from "@/types/knowledge"

export interface RightDockPanelProps {
  open: boolean
  activeTab: RightDockTab
  onSelectTab: (tab: RightDockTab) => void
  onClose: () => void
  width: number
  maxWidth?: number
  onResizeWidth: (w: number) => void
  onResetWidth?: () => void
  client: DesktopDaemonClient
  jobs: JobsSnapshot
  agents: AgentsSnapshot | null
  teamBoard?: TeamBoardSnapshot | null
  deliverables: DeliverableItem[]
  selectedDeliverable: DeliverableItem | null
  onSelectDeliverable: (d: DeliverableItem | null) => void
  previewFile: FileReadResult | null
  modifiedFiles?: Array<{ path: string; added: number; removed: number }>
  onOpenFile: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
  workspaceName?: string
  workspacePath?: string | null
  additionalFolders?: WorkspaceFolderItem[]
  openFileTabs?: OpenFileTabItem[]
  sessionFileDiffs?: Record<string, string>
  onCloseFileTab?: (path: string) => void
  onToggleFileTabMode?: (path: string, next: "code" | "diff") => void
  onRefreshFileTab?: (path: string) => void
  pluginTabs: KeyedSlotEntry[]
  slotRegistry?: UiSlotRegistry
  slotProps: SlotRenderProps
  onDisablePlugin?: (pluginId: string) => void
  onOpenInApp?: (path: string, app: ExternalAppTarget, line?: number) => void
  onKillJob: (jobId: string) => void
  onRefreshJobs: () => void
  onRefreshAgents?: () => void
  onFollowUpAgent?: (prompt: string) => void
  onZoomImage?: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
  activeGoal?: ActiveGoal | null
  pluginCount?: number
  onOpenPlugins?: () => void
  connected?: boolean
  sideQuestionTurns?: SideQuestionTurn[]
  onChangeSideQuestionTurns?: (updater: (prev: SideQuestionTurn[]) => SideQuestionTurn[]) => void
  sideQuestionQuote?: QuotedSnippet | null
  onClearSideQuestionQuote?: () => void
  mainContextExcerpt?: string
  onPromoteSideQuestionToMain?: (text: string) => void
  onQuoteSelection?: (text: string) => void
  onSideQuestionSelection?: (text: string) => void
  sideQuestionFocusSignal?: number
  harnessBlueprints?: HarnessBlueprint[]
  harnessSquadRuns?: HarnessSquadRun[]
  harnessOverview?: HarnessOverview | null
  selectedHarnessTaskId?: string | null
  onSelectHarnessTaskId?: (taskId: string | null) => void
  onRefreshHarnessOverview?: () => void | Promise<void>
  kbClient?: KnowledgeApiClient
  knowledgeCitationTarget?: KnowledgeCitationFocusTarget | null
  onSelectKnowledgeCitation?: (target: KnowledgeCitationFocusTarget) => void
  onOpenInKnowledge?: (
    datasetId: string,
    documentId: string,
    focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null },
  ) => void
}

export function RightDockPanel(props: RightDockPanelProps) {
  const {
    open,
    activeTab,
    onSelectTab,
    onClose,
    width,
    maxWidth = 820,
    onResizeWidth,
    onResetWidth,
    client,
    jobs,
    agents,
    teamBoard,
    deliverables,
    selectedDeliverable,
    onSelectDeliverable,
    previewFile,
    modifiedFiles = [],
    onOpenFile,
    workspaceName,
    workspacePath,
    additionalFolders = [],
    openFileTabs = [],
    sessionFileDiffs = {},
    onCloseFileTab,
    onToggleFileTabMode,
    onRefreshFileTab,
    pluginTabs,
    slotRegistry,
    slotProps,
    onDisablePlugin,
    onOpenInApp,
    onKillJob,
    onRefreshJobs,
    onRefreshAgents,
    onFollowUpAgent,
    onZoomImage,
    activeGoal,
    connected = false,
    sideQuestionTurns = [],
    onChangeSideQuestionTurns,
    sideQuestionQuote = null,
    onClearSideQuestionQuote,
    mainContextExcerpt = "",
    onPromoteSideQuestionToMain,
    onQuoteSelection,
    onSideQuestionSelection,
    sideQuestionFocusSignal = 0,
    harnessBlueprints = [],
    harnessSquadRuns = [],
    harnessOverview = null,
    selectedHarnessTaskId = null,
    onSelectHarnessTaskId,
    onRefreshHarnessOverview,
    kbClient,
    knowledgeCitationTarget = null,
    onSelectKnowledgeCitation,
    onOpenInKnowledge,
  } = props

  const { t } = useTranslation()
  const state = useRightDockState({
    open,
    activeTab,
    workspacePath,
    additionalFolders,
    client,
    onSelectTab,
  })

  const modifiedByPath = useMemo(() => {
    const map = new Map<string, { path: string; added: number; removed: number }>()
    for (const mf of modifiedFiles) {
      map.set(normalizeReviewPath(mf.path), mf)
    }
    return map
  }, [modifiedFiles])

  if (!open) return null

  const totalAgents =
    (agents?.subagentTotal ?? 0) + (agents?.teamTotal ?? 0) + (agents?.workerTotal ?? 0)
  const hasKnowledgeCitation = Boolean(kbClient && knowledgeCitationTarget?.citation)
  const knowledgeCitationCount =
    knowledgeCitationTarget?.allCitations?.length ??
    (knowledgeCitationTarget?.citation ? 1 : 0)
  const hasSecondaryPanelActive =
    activeTab !== "overview" && activeTab !== "files" && !activeTab.startsWith("file:")
  const htmlDeliverables = deliverables.filter((d) => {
    const p = (d.path || "").toLowerCase()
    return Boolean(d.path && (p.endsWith(".html") || p.endsWith(".htm") || d.kind === "html"))
  })
  const livePreviewResolved = state.resolveLivePreviewSrc(state.previewTarget)
  const activePluginTab = pluginTabs.find((pt) => pt.key === activeTab)
  const activeFileTab = activeTab.startsWith("file:")
    ? openFileTabs.find((ft) => `file:${ft.path.replace(/\\/g, "/")}` === activeTab) ?? null
    : null

  const showWindowControlsInset = hasOverlayWindowControls()
  const minDockWidth = showWindowControlsInset ? 380 : 300
  const overlayWidth =
    typeof window !== "undefined"
      ? Math.min(
          Math.max(width, minDockWidth),
          Math.max(minDockWidth, window.innerWidth - 48),
          window.innerWidth,
        )
      : width
  const effectiveWidth = state.isNarrowOverlay ? overlayWidth : width
  const compactHeaderActions = showWindowControlsInset && effectiveWidth < 460

  return (
    <>
      {state.isNarrowOverlay && (
        <div
          data-right-dock-backdrop="true"
          aria-hidden="true"
          onClick={onClose}
          className="fixed inset-0 z-[var(--ai4j-z-drawer-backdrop,40)] bg-black/35 backdrop-blur-[1px] ai4j-fade-anim"
        />
      )}
      <aside
        data-window-chrome="true"
        data-right-dock-overlay={state.isNarrowOverlay ? "true" : "false"}
        style={{ width: effectiveWidth }}
        className={cn(
          "flex h-full shrink-0 flex-col border-l border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]",
          state.isNarrowOverlay
            ? "fixed inset-y-0 right-0 z-[var(--ai4j-z-drawer,45)] shadow-[var(--ai4j-shadow-lg)]"
            : "relative",
        )}
      >
        <ResizeHandle
          overlay="left"
          edge="grow-left"
          currentSize={width}
          minSize={minDockWidth}
          maxSize={maxWidth}
          onResize={onResizeWidth}
          onReset={onResetWidth}
          title={t("dock.dragResize")}
        />

        <RightDockHeader
          activeTab={activeTab}
          activeFileTab={activeFileTab}
          activePluginTab={activePluginTab}
          hasSecondaryPanelActive={hasSecondaryPanelActive}
          showWindowControlsInset={showWindowControlsInset}
          compactHeaderActions={compactHeaderActions}
          openFileTabs={openFileTabs}
          sessionFileDiffs={sessionFileDiffs}
          modifiedFilesCount={modifiedFiles.length}
          deliverablesCount={deliverables.length}
          jobsRunningCount={jobs.runningCount}
          totalAgents={totalAgents}
          sideQuestionTurnsCount={sideQuestionTurns.length}
          hasKnowledgeCitation={hasKnowledgeCitation}
          knowledgeCitationCount={knowledgeCitationCount}
          pluginTabs={pluginTabs}
          onSelectTab={onSelectTab}
          onCloseFileTab={onCloseFileTab}
          onClose={onClose}
        />

        <div
          className={cn(
            "min-h-0 flex-1",
            activeFileTab ||
              activeTab === "side-question" ||
              activeTab === "knowledge" ||
              activeTab === "harness" ||
              (activeTab === "agents" && state.agentsViewMode === "canvas")
              ? "flex flex-col overflow-hidden"
              : "ai4j-scroll-fade-b overflow-y-auto",
          )}
        >
          {activeFileTab && (
            <WorkspaceFileTabViewer
              tab={activeFileTab}
              effectiveDiffPatch={
                sessionFileDiffs[activeFileTab.path.replace(/\\/g, "/")] || activeFileTab.diffPatch
              }
              workspaceName={workspaceName}
              dockWidth={width}
              treeEntries={state.treeEntries}
              expandedDirs={state.expandedDirs}
              treeLoading={state.treeLoading}
              onToggleDir={(dirPath) => void state.toggleDir(dirPath)}
              onRefreshTree={() => void state.loadRootTree()}
              onOpenFile={(p) => onOpenFile(p)}
              onToggleViewMode={(next) => onToggleFileTabMode?.(activeFileTab.path, next)}
              onRefreshFile={() => {
                onRefreshFileTab?.(activeFileTab.path)
                void state.loadRootTree()
              }}
              onCloseTab={() => onCloseFileTab?.(activeFileTab.path)}
              onOpenInLivePreview={state.openInLivePreview}
              onOpenInApp={onOpenInApp}
              onQuoteSelection={onQuoteSelection}
              onSideQuestionSelection={onSideQuestionSelection}
              slotRegistry={slotRegistry}
              slotProps={slotProps}
              onDisablePlugin={onDisablePlugin}
            />
          )}

          {activeTab === "knowledge" && kbClient && (
            <KnowledgeCitationDockPane
              kbClient={kbClient}
              target={knowledgeCitationTarget}
              onSelectTarget={onSelectKnowledgeCitation}
              onOpenInKnowledge={onOpenInKnowledge}
              onZoomImage={(img) => onZoomImage?.(img)}
            />
          )}

          {activeTab === "side-question" && (
            <SideQuestionPanel
              client={client}
              connected={connected}
              activeModel={slotProps?.session?.model ?? undefined}
              turns={sideQuestionTurns}
              onChangeTurns={onChangeSideQuestionTurns ?? (() => {})}
              pendingQuote={sideQuestionQuote}
              onClearPendingQuote={onClearSideQuestionQuote ?? (() => {})}
              mainContextExcerpt={mainContextExcerpt}
              onPromoteToMainChat={onPromoteSideQuestionToMain ?? (() => {})}
              onQuoteToMain={onQuoteSelection}
              onQuoteToSide={onSideQuestionSelection}
              onOpenFile={(p, opts) => onOpenFile(p, opts)}
              focusSignal={sideQuestionFocusSignal}
            />
          )}

          {activeTab === "overview" && (
            <RightDockChangesTab
              omniboxQuery={state.omniboxQuery}
              omniboxFiles={state.omniboxFiles}
              omniboxSearching={state.omniboxSearching}
              modifiedFiles={modifiedFiles}
              reviewedPaths={state.reviewedPaths}
              deliverables={deliverables}
              agents={agents}
              jobs={jobs}
              activeGoal={activeGoal}
              onOmniboxQueryChange={state.setOmniboxQuery}
              onOpenFile={onOpenFile}
              onOpenInLivePreview={state.openInLivePreview}
              onSelectDeliverable={onSelectDeliverable}
              onInspectJob={(j) => void state.inspectJob(j)}
              onSelectTab={onSelectTab}
              onToggleReviewed={(norm) =>
                state.setReviewedPaths((prev) => ({ ...prev, [norm]: !prev[norm] }))
              }
              onMarkAllReviewed={(reviewed) => {
                const next: Record<string, boolean> = { ...state.reviewedPaths }
                for (const mf of modifiedFiles) {
                  next[normalizeReviewPath(mf.path)] = reviewed
                }
                state.setReviewedPaths(next)
              }}
            />
          )}

          {activeTab === "files" && (
            <RightDockFilesTab
              workspacePath={workspacePath}
              workspaceName={workspaceName}
              additionalFolders={additionalFolders}
              activeTreeRoot={state.activeTreeRoot}
              fileFilter={state.fileFilter}
              changedOnly={state.changedOnly}
              treeLoading={state.treeLoading}
              treeEntries={state.treeEntries}
              expandedDirs={state.expandedDirs}
              modifiedFiles={modifiedFiles}
              modifiedByPath={modifiedByPath}
              onSelectRoot={(nextRoot) => {
                state.setActiveTreeRoot(nextRoot)
                state.setExpandedDirs({})
                void state.loadRootTree(nextRoot)
              }}
              onFileFilterChange={state.setFileFilter}
              onToggleChangedOnly={() => state.setChangedOnly((v) => !v)}
              onRefreshTree={() => void state.loadRootTree()}
              onToggleDir={(dirPath) => void state.toggleDir(dirPath)}
              onOpenFile={(p) => onOpenFile(p)}
            />
          )}

          {activeTab === "deliverables" && (
            <RightDockDeliverablesTab
              client={client}
              deliverables={deliverables}
              selectedDeliverable={selectedDeliverable}
              previewFile={previewFile}
              onSelectDeliverable={onSelectDeliverable}
              onOpenFile={(p) => onOpenFile(p)}
              onOpenInLivePreview={state.openInLivePreview}
              onZoomImage={onZoomImage}
            />
          )}

          {activeTab === "preview" && (
            <LivePreviewPane
              previewInput={state.previewInput}
              previewTarget={state.previewTarget}
              previewViewport={state.previewViewport}
              previewNonce={state.previewNonce}
              livePreviewResolved={livePreviewResolved}
              htmlDeliverables={htmlDeliverables}
              onPreviewInputChange={state.setPreviewInput}
              onClearPreview={() => {
                state.setPreviewInput("")
                state.setPreviewTarget("")
              }}
              onOpenInLivePreview={state.openInLivePreview}
              onRefreshPreview={() => state.setPreviewNonce((n) => n + 1)}
              onViewportChange={state.setPreviewViewport}
              onInspectElementToComposer={onQuoteSelection}
            />
          )}

          {activeTab === "jobs" && (
            <RightDockJobsTab
              jobs={jobs}
              selectedJobId={state.selectedJobId}
              jobOutputText={state.jobOutputText}
              onRefreshJobs={onRefreshJobs}
              onKillJob={onKillJob}
              onInspectJob={(j) => void state.inspectJob(j)}
            />
          )}

          {activeTab === "harness" && (
            <TaskInspectDrawerPane
              client={client}
              overview={harnessOverview}
              selectedTaskId={selectedHarnessTaskId}
              activeWorkspacePath={workspacePath ?? null}
              onSelectTaskId={(id) => onSelectHarnessTaskId?.(id)}
              onRefresh={() => onRefreshHarnessOverview?.()}
            />
          )}

          {activeTab === "agents" && (
            <RightDockAgentsTab
              client={client}
              agents={agents}
              teamBoard={teamBoard}
              agentsViewMode={state.agentsViewMode}
              onChangeAgentsViewMode={state.setAgentsViewMode}
              harnessBlueprints={harnessBlueprints}
              harnessSquadRuns={harnessSquadRuns}
              activeGoal={activeGoal}
              workspaceName={workspaceName}
              activeModel={slotProps?.session?.model ?? undefined}
              onRefreshAgents={onRefreshAgents}
              onFollowUpAgent={onFollowUpAgent}
              onOpenFile={onOpenFile}
            />
          )}

          {activePluginTab && (
            <div className="h-full overflow-y-auto">
              <SlotKeyedView
                entry={activePluginTab}
                slotId="rightdock.tab"
                props={slotProps}
                onDisablePlugin={onDisablePlugin}
              />
            </div>
          )}
        </div>
      </aside>
    </>
  )
}
