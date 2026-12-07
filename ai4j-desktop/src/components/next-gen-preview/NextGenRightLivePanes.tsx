import { Code2 } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { SideQuestionPanel } from "@/components/ai/SideQuestionPanel"
import { WorkspaceFileTabViewer } from "@/components/ai/WorkspaceFileTabViewer"
import { RightDockChangesTab } from "@/components/dock/RightDockChangesTab"
import { RightDockDeliverablesTab } from "@/components/dock/RightDockDeliverablesTab"
import { RightDockFilesTab } from "@/components/dock/RightDockFilesTab"
import { RightDockJobsTab } from "@/components/dock/RightDockJobsTab"
import { useRightDockState } from "@/components/dock/useRightDockState"
import { KnowledgeCitationDockPane } from "@/components/knowledge/KnowledgeCitationDockPane"
import { LivePreviewPane } from "@/components/workbench/LivePreviewPane"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import { SlotKeyedView } from "@/slots/UiSlotRegistry"
import type { RightDockTab } from "@/types"
import type {
  NextGenRightDockBridge,
  NextGenRightTab,
  PreviewDiffFile,
} from "@/types/nextGenPreview"

interface NextGenRightLivePanesProps {
  open: boolean
  width: number
  activeTab: NextGenRightTab
  activePluginKey: string | null
  rightDock?: NextGenRightDockBridge | null
  previewDiffFiles: PreviewDiffFile[]
  isLiveProject: boolean
  onSelectDrawerTab: (tab: NextGenRightTab) => void
  onOpenKnowledgeInNextGen?: (
    datasetId: string,
    documentId: string,
    focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null },
  ) => void
}

function mapNextGenToClassicDockTab(
  activeTab: NextGenRightTab,
  rightDock?: NextGenRightDockBridge | null,
  activePluginKey?: string | null,
): RightDockTab {
  if (activeTab === "file_tab" && rightDock?.tab?.startsWith("file:")) return rightDock.tab
  if (activeTab === "files") return "files"
  if (activeTab === "preview") return "preview"
  if (activeTab === "deliverables") return "deliverables"
  if (activeTab === "jobs") return "jobs"
  if (activeTab === "citations") return "knowledge"
  if (activeTab === "side_question") return "side-question"
  if (activeTab === "plugin" && activePluginKey) return activePluginKey as RightDockTab
  return "overview"
}

export function PreviewDiffViewer({ diffFiles }: { diffFiles: PreviewDiffFile[] }) {
  const { t } = useTranslation()
  const [selectedDiffPath, setSelectedDiffPath] = useState<string | null>(null)
  const activeDiff = diffFiles.find((f) => f.path === selectedDiffPath) ?? diffFiles[0] ?? null

  if (diffFiles.length === 0) {
    return (
      <div className="flex flex-1 items-center justify-center p-6 text-center text-[12.5px] text-[var(--ai4j-text-muted)]">
        {t("nextGenPreview.drawer.noCode")}
      </div>
    )
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="shrink-0 space-y-1 border-b border-[var(--ai4j-border-subtle)] p-2.5">
        {diffFiles.map((file) => (
          <button
            key={file.path}
            type="button"
            onClick={() => setSelectedDiffPath(file.path)}
            className={cn(
              "flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left font-mono text-[11.5px] cursor-pointer",
              activeDiff?.path === file.path
                ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)]",
            )}
          >
            <span className="flex min-w-0 items-center gap-1.5">
              <Code2 className="h-3.5 w-3.5 shrink-0 opacity-70" />
              <span className="truncate">{file.path.split("/").pop()}</span>
            </span>
            <span className="shrink-0">
              <span className="text-emerald-500">+{file.added}</span>{" "}
              <span className="text-rose-500">-{file.removed}</span>
            </span>
          </button>
        ))}
      </div>
      {activeDiff && (
        <div className="min-h-0 flex-1 overflow-auto p-3">
          <div className="mb-2 truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">
            {activeDiff.path}
          </div>
          <pre className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 font-mono text-[11.5px] leading-relaxed text-[var(--ai4j-text-primary)]">
            {activeDiff.patch}
          </pre>
        </div>
      )}
    </div>
  )
}

function LiveRightDockMounted({
  open,
  width,
  activeTab,
  activePluginKey,
  rightDock,
  previewDiffFiles,
  isLiveProject,
  onSelectDrawerTab,
  onOpenKnowledgeInNextGen,
}: Omit<NextGenRightLivePanesProps, "rightDock"> & { rightDock: NextGenRightDockBridge }) {
  const classicTab = mapNextGenToClassicDockTab(activeTab, rightDock, activePluginKey)

  const handleSelectClassicTab = (next: RightDockTab) => {
    rightDock.setTab(next)
    if (next === "files") onSelectDrawerTab("files")
    else if (next === "preview") onSelectDrawerTab("preview")
    else if (next === "deliverables") onSelectDrawerTab("deliverables")
    else if (next === "jobs") onSelectDrawerTab("jobs")
    else if (next === "knowledge") onSelectDrawerTab("citations")
    else if (next === "side-question") onSelectDrawerTab("side_question")
    else if (next.startsWith("file:")) onSelectDrawerTab("file_tab")
    else onSelectDrawerTab("changes")
  }

  const state = useRightDockState({
    open,
    activeTab: classicTab,
    workspacePath: rightDock.workspacePath,
    additionalFolders: rightDock.additionalFolders,
    client: rightDock.client,
    onSelectTab: handleSelectClassicTab,
  })

  const modifiedByPath = useMemo(() => {
    const map = new Map<string, { path: string; added: number; removed: number }>()
    for (const mf of rightDock.modifiedFiles) {
      map.set(normalizeReviewPath(mf.path), mf)
    }
    return map
  }, [rightDock.modifiedFiles])

  const activeFileTab =
    activeTab === "file_tab"
      ? (rightDock.openFileTabs.find(
          (ft) => `file:${ft.path.replace(/\\/g, "/")}` === rightDock.tab,
        ) ??
        rightDock.openFileTabs[0] ??
        null)
      : null

  const activePluginTab =
    activeTab === "plugin"
      ? (rightDock.pluginTabs.find((pt) => pt.key === activePluginKey) ??
        rightDock.pluginTabs[0] ??
        null)
      : null

  const htmlDeliverables = rightDock.deliverables.filter((d) => {
    const p = (d.path || "").toLowerCase()
    return Boolean(d.path && (p.endsWith(".html") || p.endsWith(".htm") || d.kind === "html"))
  })
  const livePreviewResolved = state.resolveLivePreviewSrc(state.previewTarget)

  if (activeTab === "file_tab" && activeFileTab) {
    return (
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        <WorkspaceFileTabViewer
          tab={activeFileTab}
          effectiveDiffPatch={
            rightDock.sessionFileDiffs[activeFileTab.path.replace(/\\/g, "/")] ||
            activeFileTab.diffPatch
          }
          workspaceName={rightDock.workspaceName}
          dockWidth={width}
          treeEntries={state.treeEntries}
          expandedDirs={state.expandedDirs}
          treeLoading={state.treeLoading}
          onToggleDir={(dirPath) => void state.toggleDir(dirPath)}
          onRefreshTree={() => void state.loadRootTree()}
          onOpenFile={(p) => rightDock.onOpenFile(p)}
          onToggleViewMode={(next) => rightDock.onToggleFileTabMode(activeFileTab.path, next)}
          onRefreshFile={() => {
            rightDock.onRefreshFileTab(activeFileTab.path)
            void state.loadRootTree()
          }}
          onCloseTab={() => rightDock.onCloseFileTab(activeFileTab.path)}
          onOpenInLivePreview={state.openInLivePreview}
          onOpenInApp={rightDock.onOpenInApp}
          onQuoteSelection={rightDock.onQuoteSelection}
          onSideQuestionSelection={rightDock.onSideQuestionSelection}
          slotRegistry={rightDock.slotRegistry}
          slotProps={rightDock.slotProps}
          onDisablePlugin={rightDock.onDisablePlugin}
        />
      </div>
    )
  }

  if (activeTab === "changes") {
    if (!isLiveProject && previewDiffFiles.length > 0) {
      return <PreviewDiffViewer diffFiles={previewDiffFiles} />
    }
    return (
      <div className="min-h-0 flex-1 overflow-y-auto">
        <RightDockChangesTab
          omniboxQuery={state.omniboxQuery}
          omniboxFiles={state.omniboxFiles}
          omniboxSearching={state.omniboxSearching}
          modifiedFiles={rightDock.modifiedFiles}
          reviewedPaths={state.reviewedPaths}
          deliverables={rightDock.deliverables}
          agents={rightDock.agents}
          jobs={rightDock.jobs}
          activeGoal={rightDock.activeGoal}
          onOmniboxQueryChange={state.setOmniboxQuery}
          onOpenFile={rightDock.onOpenFile}
          onOpenInLivePreview={state.openInLivePreview}
          onSelectDeliverable={rightDock.onSelectDeliverable}
          onInspectJob={(j) => void state.inspectJob(j)}
          onSelectTab={handleSelectClassicTab}
          onToggleReviewed={(norm) =>
            state.setReviewedPaths((prev) => ({ ...prev, [norm]: !prev[norm] }))
          }
          onMarkAllReviewed={(reviewed) => {
            const next: Record<string, boolean> = { ...state.reviewedPaths }
            for (const mf of rightDock.modifiedFiles) {
              next[normalizeReviewPath(mf.path)] = reviewed
            }
            state.setReviewedPaths(next)
          }}
        />
      </div>
    )
  }

  if (activeTab === "files") {
    return (
      <div className="min-h-0 flex-1 overflow-y-auto">
        <RightDockFilesTab
          workspacePath={rightDock.workspacePath}
          workspaceName={rightDock.workspaceName}
          additionalFolders={rightDock.additionalFolders}
          activeTreeRoot={state.activeTreeRoot}
          fileFilter={state.fileFilter}
          changedOnly={state.changedOnly}
          treeLoading={state.treeLoading}
          treeEntries={state.treeEntries}
          expandedDirs={state.expandedDirs}
          modifiedFiles={rightDock.modifiedFiles}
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
          onOpenFile={(p) => rightDock.onOpenFile(p)}
        />
      </div>
    )
  }

  if (activeTab === "preview") {
    return (
      <div className="min-h-0 flex-1 overflow-y-auto">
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
          onInspectElementToComposer={rightDock.onQuoteSelection}
        />
      </div>
    )
  }

  if (activeTab === "deliverables") {
    return (
      <div className="min-h-0 flex-1 overflow-y-auto">
        <RightDockDeliverablesTab
          client={rightDock.client}
          deliverables={rightDock.deliverables}
          selectedDeliverable={rightDock.selectedDeliverable}
          previewFile={rightDock.previewFile}
          onSelectDeliverable={rightDock.onSelectDeliverable}
          onOpenFile={(p) => rightDock.onOpenFile(p)}
          onOpenInLivePreview={state.openInLivePreview}
          onZoomImage={rightDock.onZoomImage}
        />
      </div>
    )
  }

  if (activeTab === "citations") {
    return (
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        <KnowledgeCitationDockPane
          kbClient={rightDock.kbClient}
          target={rightDock.knowledgeCitationTarget}
          onSelectTarget={rightDock.onSelectKnowledgeCitation}
          onOpenInKnowledge={(dsId, docId, focus) => {
            if (onOpenKnowledgeInNextGen) onOpenKnowledgeInNextGen(dsId, docId, focus)
            else rightDock.onOpenInKnowledge(dsId, docId, focus)
          }}
          onZoomImage={rightDock.onZoomImage}
        />
      </div>
    )
  }

  if (activeTab === "side_question") {
    return (
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        <SideQuestionPanel
          client={rightDock.client}
          connected={rightDock.connected}
          activeModel={rightDock.slotProps?.session?.model ?? undefined}
          turns={rightDock.sideQuestionTurns}
          onChangeTurns={rightDock.onChangeSideQuestionTurns}
          pendingQuote={rightDock.sideQuestionQuote}
          onClearPendingQuote={rightDock.onClearSideQuestionQuote}
          mainContextExcerpt={rightDock.mainContextExcerpt}
          onPromoteToMainChat={rightDock.onPromoteSideQuestionToMain}
          onQuoteToMain={rightDock.onQuoteSelection}
          onQuoteToSide={rightDock.onSideQuestionSelection}
          onOpenFile={(p, opts) => rightDock.onOpenFile(p, opts)}
          focusSignal={rightDock.sideQuestionFocusSignal}
        />
      </div>
    )
  }

  if (activeTab === "jobs") {
    return (
      <div className="min-h-0 flex-1 overflow-y-auto">
        <RightDockJobsTab
          jobs={rightDock.jobs}
          selectedJobId={state.selectedJobId}
          jobOutputText={state.jobOutputText}
          onRefreshJobs={rightDock.onRefreshJobs}
          onKillJob={rightDock.onKillJob}
          onInspectJob={(j) => void state.inspectJob(j)}
        />
      </div>
    )
  }

  if (activeTab === "plugin" && activePluginTab) {
    return (
      <div className="min-h-0 flex-1 overflow-y-auto">
        <SlotKeyedView
          entry={activePluginTab}
          slotId="rightdock.tab"
          props={rightDock.slotProps}
          onDisablePlugin={rightDock.onDisablePlugin}
        />
      </div>
    )
  }

  return null
}

export function NextGenRightLivePanes(props: NextGenRightLivePanesProps) {
  const { t } = useTranslation()
  if (props.rightDock) {
    return <LiveRightDockMounted {...props} rightDock={props.rightDock} />
  }
  if (props.activeTab === "changes") {
    return <PreviewDiffViewer diffFiles={props.previewDiffFiles} />
  }
  return (
    <div className="flex flex-1 items-center justify-center p-6 text-center text-[12.5px] text-[var(--ai4j-text-muted)]">
      {props.activeTab === "preview"
        ? t("nextGenPreview.workspaceDrawer.noPreview")
        : t("nextGenPreview.workspaceDrawer.emptyWorkspace")}
    </div>
  )
}
