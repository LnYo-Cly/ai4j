import {
  AlertTriangle, BookOpen, Bot, ChevronLeft, FileDiff, FileText, Folder,
  Globe, Maximize2, MessageSquareQuote, Minimize2, Puzzle, ShieldCheck, Terminal, Users, X,
} from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import { SideQuestionPanel } from "@/components/ai/SideQuestionPanel"
import { WorkspaceFileTabViewer, type OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { RightDockAgentsTab } from "@/components/dock/RightDockAgentsTab"
import { RightDockChangesTab } from "@/components/dock/RightDockChangesTab"
import { RightDockDeliverablesTab } from "@/components/dock/RightDockDeliverablesTab"
import { RightDockFilesTab } from "@/components/dock/RightDockFilesTab"
import { RightDockJobsTab } from "@/components/dock/RightDockJobsTab"
import { TaskInspectDrawerPane } from "@/components/iceberg/TaskInspectDrawerPane"
import { KnowledgeCitationDockPane } from "@/components/knowledge/KnowledgeCitationDockPane"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { ResizeHandle } from "@/components/ui/resize-handle"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { AsyncDecisionList, type AsyncDecisionListProps } from "@/components/workbench/AsyncDecisionList"
import { LivePreviewPane } from "@/components/workbench/LivePreviewPane"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { cn, formatDuration } from "@/lib/utils"
import {
  createAutoRevealSnapshot, detectAutoRevealTarget, isHtmlDeliverable,
  normalizeSidePanelTarget, resolveLivePreviewSource, type SidePanelTarget,
} from "@/lib/workbenchOverview"
import { SlotKeyedView, type KeyedSlotEntry, type SlotRenderProps, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal, AgentsSnapshot, BackgroundJobItem, DeliverableItem, ExternalAppTarget,
  FileReadResult, FileSearchItem, FileTreeEntry, HarnessBlueprint, HarnessOverview,
  HarnessSquadRun, JobsSnapshot, QuotedSnippet, SideQuestionTurn, WorkspaceFolderItem,
} from "@/types"
import type { KnowledgeCitationFocusTarget } from "@/types/knowledge"

export type { SidePanelTarget } from "@/lib/workbenchOverview"

export interface SidePanelHostProps {
  open: boolean
  activeTarget: SidePanelTarget
  onSelectTarget: (target: SidePanelTarget) => void
  onAutoReveal?: (target: "deliverables" | "changes", deliverable?: DeliverableItem) => void
  onClose: () => void
  wide?: boolean; onWideChange?: (wide: boolean) => void
  width: number; maxWidth?: number; onResizeWidth: (w: number) => void; onResetWidth?: () => void
  client: DesktopDaemonClient; sessionId?: string | null; connected?: boolean
  jobs: JobsSnapshot; agents: AgentsSnapshot | null
  deliverables: DeliverableItem[]; selectedDeliverable: DeliverableItem | null; onSelectDeliverable: (d: DeliverableItem | null) => void
  previewFile: FileReadResult | null; modifiedFiles?: Array<{ path: string; added: number; removed: number }>
  onOpenFile: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
  workspaceName?: string; workspacePath?: string | null; additionalFolders?: WorkspaceFolderItem[]
  openFileTabs?: OpenFileTabItem[]; sessionFileDiffs?: Record<string, string>
  onCloseFileTab?: (path: string) => void; onToggleFileTabMode?: (path: string, next: "code" | "diff") => void; onRefreshFileTab?: (path: string) => void
  pluginTabs?: KeyedSlotEntry[]; slotRegistry?: UiSlotRegistry; slotProps?: SlotRenderProps; onDisablePlugin?: (pluginId: string) => void
  onOpenInApp?: (path: string, app: ExternalAppTarget, line?: number) => void
  onKillJob: (jobId: string) => void; onRefreshJobs: () => void; onRefreshAgents?: () => void; onFollowUpAgent?: (prompt: string) => void
  initialInspectJob?: BackgroundJobItem | null
  onZoomImage?: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
  activeGoal?: ActiveGoal | null
  sideQuestionTurns?: SideQuestionTurn[]; onChangeSideQuestionTurns?: (u: (prev: SideQuestionTurn[]) => SideQuestionTurn[]) => void
  sideQuestionQuote?: QuotedSnippet | null; onClearSideQuestionQuote?: () => void; mainContextExcerpt?: string
  onPromoteSideQuestionToMain?: (text: string) => void; onQuoteSelection?: (text: string) => void
  onSideQuestionSelection?: (text: string) => void; sideQuestionFocusSignal?: number
  harnessBlueprints?: HarnessBlueprint[]; harnessSquadRuns?: HarnessSquadRun[]; harnessOverview?: HarnessOverview | null
  selectedHarnessTaskId?: string | null; onSelectHarnessTaskId?: (taskId: string | null) => void; onRefreshHarnessOverview?: () => void | Promise<void>
  decisionsProps?: AsyncDecisionListProps; selectedWorkerId?: string | null; renderWorkerDetail?: (workerId: string | null) => React.ReactNode
  kbClient?: KnowledgeApiClient; knowledgeCitationTarget?: KnowledgeCitationFocusTarget | null; onSelectKnowledgeCitation?: (target: KnowledgeCitationFocusTarget) => void
  onOpenInKnowledge?: (datasetId: string, documentId: string, focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null }) => void
}

const TARGET_META: Record<string, { titleKey: string; icon: React.ComponentType<{ className?: string }> }> = {
  changes: { titleKey: "overviewPanel.targetChanges", icon: FileDiff },
  files: { titleKey: "overviewPanel.targetFiles", icon: Folder },
  preview: { titleKey: "overviewPanel.targetPreview", icon: Globe },
  deliverables: { titleKey: "overviewPanel.targetDeliverables", icon: FileText },
  task: { titleKey: "overviewPanel.targetTask", icon: ShieldCheck },
  jobs: { titleKey: "overviewPanel.targetJobs", icon: Terminal },
  decisions: { titleKey: "overviewPanel.targetDecisions", icon: AlertTriangle },
  agents: { titleKey: "overviewPanel.targetAgents", icon: Users },
  "side-question": { titleKey: "overviewPanel.targetSideQuestion", icon: MessageSquareQuote },
  worker: { titleKey: "overviewPanel.targetWorker", icon: Bot },
  knowledge: { titleKey: "knowledge.chat.citationDockTitle", icon: BookOpen },
}

export function SidePanelHost(p: SidePanelHostProps) {
  const { t } = useTranslation()
  const modifiedFiles = p.modifiedFiles ?? []
  const openFileTabs = p.openFileTabs ?? []
  const sessionFileDiffs = p.sessionFileDiffs ?? {}
  const pluginTabs = p.pluginTabs ?? []
  const target = normalizeSidePanelTarget(p.activeTarget)

  const [internalWide, setInternalWide] = useState(false)
  const isWide = p.wide !== undefined ? p.wide : internalWide
  const toggleWide = () => { const next = !isWide; if (p.wide === undefined) setInternalWide(next); p.onWideChange?.(next) }

  const [isNarrowOverlay, setIsNarrowOverlay] = useState(() => typeof window !== "undefined" && window.innerWidth < 1080)
  useEffect(() => {
    const onResize = () => setIsNarrowOverlay(window.innerWidth < 1080)
    window.addEventListener("resize", onResize)
    return () => window.removeEventListener("resize", onResize)
  }, [])

  // D17: Auto-slide out when a new HTML deliverable or code diff arrives in the active session
  const sessionScopeKey = `${p.workspacePath || ""}::${p.sessionId || ""}`
  const revealScopeRef = useRef(sessionScopeKey)
  const revealSnapRef = useRef(createAutoRevealSnapshot(p.deliverables, modifiedFiles))
  useEffect(() => {
    if (revealScopeRef.current !== sessionScopeKey) {
      revealScopeRef.current = sessionScopeKey
      revealSnapRef.current = createAutoRevealSnapshot(p.deliverables, modifiedFiles)
      return
    }
    const hit = detectAutoRevealTarget(revealSnapRef.current, p.deliverables, modifiedFiles)
    revealSnapRef.current = createAutoRevealSnapshot(p.deliverables, modifiedFiles)
    if (hit && !p.open) {
      if (hit.deliverable) p.onSelectDeliverable(hit.deliverable)
      if (p.onAutoReveal) p.onAutoReveal(hit.target, hit.deliverable)
      else p.onSelectTarget(hit.target)
    }
  }, [sessionScopeKey, p.deliverables, modifiedFiles, p.open, p.onAutoReveal, p.onSelectDeliverable, p.onSelectTarget])

  const [omniboxQuery, setOmniboxQuery] = useState("")
  const [omniboxFiles, setOmniboxFiles] = useState<FileSearchItem[]>([])
  const [omniboxSearching, setOmniboxSearching] = useState(false)
  const [activeTreeRoot, setActiveTreeRoot] = useState("")
  const [treeEntries, setTreeEntries] = useState<FileTreeEntry[]>([])
  const [expandedDirs, setExpandedDirs] = useState<Record<string, FileTreeEntry[]>>({})
  const [fileFilter, setFileFilter] = useState("")
  const [treeLoading, setTreeLoading] = useState(false)
  const [selectedJobId, setSelectedJobId] = useState<string | null>(null)
  const [jobOutputText, setJobOutputText] = useState("")
  const [agentsViewMode, setAgentsViewMode] = useState<"canvas" | "list">("canvas")
  const [reviewedPaths, setReviewedPaths] = useState<Record<string, boolean>>({})
  const [changedOnly, setChangedOnly] = useState(false)
  const [previewInput, setPreviewInput] = useState("")
  const [previewTarget, setPreviewTarget] = useState("")
  const [previewNonce, setPreviewNonce] = useState(0)
  const [previewViewport, setPreviewViewport] = useState<"auto" | 1280 | 860 | 390>("auto")

  const loadRootTree = useCallback(async (rootOverride?: string) => {
    const targetRoot = rootOverride !== undefined ? rootOverride : activeTreeRoot
    setTreeLoading(true)
    try { setTreeEntries((await p.client.listFileTree("", targetRoot || undefined)).entries) }
    catch { /* offline */ } finally { setTreeLoading(false) }
  }, [p.client, activeTreeRoot])

  useEffect(() => { setActiveTreeRoot(""); setExpandedDirs({}); setTreeEntries([]) }, [p.workspacePath])
  useEffect(() => { if (p.open && target === "files" && treeEntries.length === 0) void loadRootTree() }, [p.open, target, treeEntries.length, loadRootTree])
  useEffect(() => {
    const q = omniboxQuery.trim()
    if (!p.open || target !== "changes" || !q) { setOmniboxFiles([]); setOmniboxSearching(false); return }
    let cancelled = false
    setOmniboxSearching(true)
    const id = window.setTimeout(() => {
      void p.client.searchFiles(q, 8).then((items) => { if (!cancelled) setOmniboxFiles(items) }).catch(() => { if (!cancelled) setOmniboxFiles([]) }).finally(() => { if (!cancelled) setOmniboxSearching(false) })
    }, 140)
    return () => { cancelled = true; window.clearTimeout(id) }
  }, [p.open, target, omniboxQuery, p.client])

  const modifiedByPath = useMemo(() => {
    const map = new Map<string, { path: string; added: number; removed: number }>()
    for (const mf of modifiedFiles) map.set(normalizeReviewPath(mf.path), mf)
    return map
  }, [modifiedFiles])

  const openInLivePreview = useCallback((raw: string) => {
    const trimmed = raw.trim()
    if (!trimmed) return
    setPreviewInput(trimmed); setPreviewTarget(trimmed); setPreviewNonce((n) => n + 1); p.onSelectTarget("preview")
  }, [p.onSelectTarget])

  const toggleDir = async (dirPath: string) => {
    if (expandedDirs[dirPath]) { setExpandedDirs((prev) => { const c = { ...prev }; delete c[dirPath]; return c }); return }
    try { const res = await p.client.listFileTree(dirPath, activeTreeRoot || undefined); setExpandedDirs((prev) => ({ ...prev, [dirPath]: res.entries })) } catch { /* ignore */ }
  }

  const inspectJob = useCallback(async (job: BackgroundJobItem) => {
    setSelectedJobId(job.jobId)
    try { const out = await p.client.getJobOutput(job.jobId, 0); setJobOutputText(out.output ?? out.preview ?? t("rightDock.jobs.noOutput")) }
    catch { setJobOutputText(job.preview ?? t("rightDock.jobs.unableToReadOutput")) }
  }, [p.client, t])

  useEffect(() => { if (p.initialInspectJob) void inspectJob(p.initialInspectJob) }, [p.initialInspectJob, inspectJob])

  if (!p.open) return null

  const activeFileTab = target.startsWith("file:") ? openFileTabs.find((ft) => `file:${ft.path.replace(/\\/g, "/")}` === target) ?? null : null
  const activePluginTab = pluginTabs.find((pt) => pt.key === target)
  const htmlDeliverables = p.deliverables.filter((d) => Boolean(d.path && isHtmlDeliverable(d)))
  const livePreviewResolved = resolveLivePreviewSource(previewTarget, (fp, dl) => p.client.resolveRawFileUrl(fp, dl))
  const selectedWorker = (p.agents?.activities ?? []).find((a) => a.id === p.selectedWorkerId) ?? (p.agents?.activities ?? [])[0] ?? null
  const meta = TARGET_META[target]
  const TargetIcon = meta?.icon ?? Puzzle
  const targetTitle = meta ? t(meta.titleKey) : activePluginTab?.title ?? target
  const showWindowControlsInset = hasOverlayWindowControls()
  const minWidth = showWindowControlsInset ? 380 : 300
  const maxWidth = p.maxWidth ?? 1040
  const viewportW = typeof window !== "undefined" ? window.innerWidth : 1440
  const wideWidth = Math.max(minWidth, Math.min(maxWidth, Math.max(p.width, Math.round(viewportW * 0.52))))
  const effectiveWidth = isNarrowOverlay ? Math.min(Math.max(p.width, minWidth), viewportW) : isWide ? wideWidth : p.width
  const flexBody = Boolean(activeFileTab || target === "side-question" || target === "knowledge" || target === "task" || target === "decisions" || (target === "agents" && agentsViewMode === "canvas"))

  return (
    <>
      {isNarrowOverlay && <div data-side-panel-backdrop="true" data-right-dock-backdrop="true" aria-hidden="true" onClick={p.onClose} className="fixed inset-0 z-[var(--ai4j-z-drawer-backdrop,40)] bg-black/35 backdrop-blur-[1px]" />}
      <aside
        data-testid="side-panel-host"
        data-side-panel-target={target}
        data-side-panel-wide={isWide ? "true" : "false"}
        data-window-chrome="true"
        data-right-dock-overlay={isNarrowOverlay ? "true" : "false"}
        style={{ width: effectiveWidth }}
        className={cn(
          "flex h-full shrink-0 flex-col border-l border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] transition-[width] duration-150",
          isNarrowOverlay ? "fixed inset-y-0 right-0 z-[var(--ai4j-z-drawer,45)] shadow-[var(--ai4j-shadow-lg)]" : "relative",
        )}
      >
        {!isWide && <ResizeHandle overlay="left" edge="grow-left" currentSize={p.width} minSize={minWidth} maxSize={maxWidth} onResize={p.onResizeWidth} onReset={p.onResetWidth} title={t("dock.dragResize")} />}

        <div data-side-panel-header="true" data-right-dock-header="true" data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("flex h-12 shrink-0 select-none items-center justify-between gap-1.5 border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5", showWindowControlsInset && "pr-[144px]")}>
          {activeFileTab ? (
            <div className="flex min-w-0 flex-1 items-center gap-1 overflow-x-auto [scrollbar-width:none]">
              <button type="button" onClick={() => p.onSelectTarget("changes")} aria-label={t("dock.backToList")} className="flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)]">
                <ChevronLeft className="h-4 w-4" />
              </button>
              {openFileTabs.map((ft) => {
                const tabKey = `file:${ft.path.replace(/\\/g, "/")}`
                return (
                  <div key={tabKey} className={cn("flex shrink-0 items-center gap-1 rounded-lg py-1 pr-1 pl-2 text-[11.5px] whitespace-nowrap", target === tabKey ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)]")}>
                    <button type="button" onClick={() => p.onSelectTarget(tabKey)} className="inline-flex cursor-pointer items-center gap-1.5">
                      <WorkspaceFileIcon fileName={ft.basename} className="h-3.5 w-3.5" /><span className="max-w-[130px] truncate">{ft.basename}</span>
                    </button>
                    {p.onCloseFileTab && <button type="button" onClick={() => p.onCloseFileTab?.(ft.path)} aria-label={t("common.close")} className="cursor-pointer rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)]"><X className="h-2.5 w-2.5" /></button>}
                  </div>
                )
              })}
            </div>
          ) : (
            <div className="flex min-w-0 flex-1 items-center gap-2">
              <TargetIcon className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="truncate text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">{targetTitle}</span>
            </div>
          )}
          <div className="flex shrink-0 items-center gap-0.5">
            {p.kbClient && p.knowledgeCitationTarget?.citation && target !== "knowledge" && (
              <button type="button" data-testid="side-panel-knowledge-btn" onClick={() => p.onSelectTarget("knowledge")} title={t("knowledge.chat.citationDockTitle")} aria-label={t("knowledge.chat.citationDockTitle")} className="flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                <BookOpen className="h-3.5 w-3.5" />
              </button>
            )}
            <button type="button" data-testid="side-panel-wide-toggle" aria-pressed={isWide} aria-label={isWide ? t("overviewPanel.wideRestore") : t("overviewPanel.wideExpand")} title={isWide ? t("overviewPanel.wideRestore") : t("overviewPanel.wideExpand")} onClick={toggleWide} className="flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
              {isWide ? <Minimize2 className="h-3.5 w-3.5" /> : <Maximize2 className="h-3.5 w-3.5" />}
            </button>
            <button type="button" data-testid="side-panel-close-btn" aria-label={t("overviewPanel.closePanel")} title={t("overviewPanel.closePanel")} onClick={p.onClose} className="flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>

        <div className={cn("min-h-0 flex-1", flexBody ? "flex flex-col overflow-hidden" : "overflow-y-auto")}>
          {activeFileTab && <WorkspaceFileTabViewer tab={activeFileTab} effectiveDiffPatch={sessionFileDiffs[activeFileTab.path.replace(/\\/g, "/")] || activeFileTab.diffPatch} workspaceName={p.workspaceName} dockWidth={effectiveWidth} treeEntries={treeEntries} expandedDirs={expandedDirs} treeLoading={treeLoading} onToggleDir={(dp) => void toggleDir(dp)} onRefreshTree={() => void loadRootTree()} onOpenFile={(fp) => p.onOpenFile(fp)} onToggleViewMode={(n) => p.onToggleFileTabMode?.(activeFileTab.path, n)} onRefreshFile={() => { p.onRefreshFileTab?.(activeFileTab.path); void loadRootTree() }} onCloseTab={() => p.onCloseFileTab?.(activeFileTab.path)} onOpenInLivePreview={openInLivePreview} onOpenInApp={p.onOpenInApp} onQuoteSelection={p.onQuoteSelection} onSideQuestionSelection={p.onSideQuestionSelection} slotRegistry={p.slotRegistry} slotProps={p.slotProps ?? {}} onDisablePlugin={p.onDisablePlugin} />}
          {target === "changes" && <RightDockChangesTab omniboxQuery={omniboxQuery} omniboxFiles={omniboxFiles} omniboxSearching={omniboxSearching} modifiedFiles={modifiedFiles} reviewedPaths={reviewedPaths} deliverables={p.deliverables} agents={p.agents} jobs={p.jobs} activeGoal={p.activeGoal} onOmniboxQueryChange={setOmniboxQuery} onOpenFile={p.onOpenFile} onOpenInLivePreview={openInLivePreview} onSelectDeliverable={p.onSelectDeliverable} onInspectJob={(j) => void inspectJob(j)} onSelectTab={p.onSelectTarget} onToggleReviewed={(norm) => setReviewedPaths((prev) => ({ ...prev, [norm]: !prev[norm] }))} onMarkAllReviewed={(rev) => { const next: Record<string, boolean> = { ...reviewedPaths }; for (const mf of modifiedFiles) next[normalizeReviewPath(mf.path)] = rev; setReviewedPaths(next) }} />}
          {target === "files" && <RightDockFilesTab workspacePath={p.workspacePath} workspaceName={p.workspaceName} additionalFolders={p.additionalFolders ?? []} activeTreeRoot={activeTreeRoot} fileFilter={fileFilter} changedOnly={changedOnly} treeLoading={treeLoading} treeEntries={treeEntries} expandedDirs={expandedDirs} modifiedFiles={modifiedFiles} modifiedByPath={modifiedByPath} onSelectRoot={(r) => { setActiveTreeRoot(r); setExpandedDirs({}); void loadRootTree(r) }} onFileFilterChange={setFileFilter} onToggleChangedOnly={() => setChangedOnly((v) => !v)} onRefreshTree={() => void loadRootTree()} onToggleDir={(dp) => void toggleDir(dp)} onOpenFile={(fp) => p.onOpenFile(fp)} />}
          {target === "preview" && <LivePreviewPane previewInput={previewInput} previewTarget={previewTarget} previewViewport={previewViewport} previewNonce={previewNonce} livePreviewResolved={livePreviewResolved} htmlDeliverables={htmlDeliverables} onPreviewInputChange={setPreviewInput} onClearPreview={() => { setPreviewInput(""); setPreviewTarget("") }} onOpenInLivePreview={openInLivePreview} onRefreshPreview={() => setPreviewNonce((n) => n + 1)} onViewportChange={setPreviewViewport} onInspectElementToComposer={p.onQuoteSelection} />}
          {target === "deliverables" && <RightDockDeliverablesTab client={p.client} deliverables={p.deliverables} selectedDeliverable={p.selectedDeliverable} previewFile={p.previewFile} onSelectDeliverable={p.onSelectDeliverable} onOpenFile={(fp) => p.onOpenFile(fp)} onOpenInLivePreview={openInLivePreview} onZoomImage={p.onZoomImage} />}
          {target === "task" && <TaskInspectDrawerPane client={p.client} overview={p.harnessOverview ?? null} selectedTaskId={p.selectedHarnessTaskId ?? null} activeWorkspacePath={p.workspacePath ?? null} onSelectTaskId={(id) => p.onSelectHarnessTaskId?.(id)} onRefresh={() => p.onRefreshHarnessOverview?.()} />}
          {target === "jobs" && <RightDockJobsTab jobs={p.jobs} selectedJobId={selectedJobId} jobOutputText={jobOutputText} onRefreshJobs={p.onRefreshJobs} onKillJob={p.onKillJob} onInspectJob={(j) => void inspectJob(j)} />}
          {target === "decisions" && p.decisionsProps && <AsyncDecisionList {...p.decisionsProps} />}
          {target === "agents" && <RightDockAgentsTab client={p.client} agents={p.agents} agentsViewMode={agentsViewMode} onChangeAgentsViewMode={setAgentsViewMode} harnessBlueprints={p.harnessBlueprints ?? []} harnessSquadRuns={p.harnessSquadRuns ?? []} activeGoal={p.activeGoal} workspaceName={p.workspaceName} activeModel={p.slotProps?.session?.model ?? undefined} onRefreshAgents={p.onRefreshAgents} onFollowUpAgent={p.onFollowUpAgent} onOpenFile={p.onOpenFile} />}
          {target === "side-question" && <SideQuestionPanel client={p.client} connected={p.connected ?? false} activeModel={p.slotProps?.session?.model ?? undefined} turns={p.sideQuestionTurns ?? []} onChangeTurns={p.onChangeSideQuestionTurns ?? (() => {})} pendingQuote={p.sideQuestionQuote ?? null} onClearPendingQuote={p.onClearSideQuestionQuote ?? (() => {})} mainContextExcerpt={p.mainContextExcerpt ?? ""} onPromoteToMainChat={p.onPromoteSideQuestionToMain ?? (() => {})} onQuoteToMain={p.onQuoteSelection} onQuoteToSide={p.onSideQuestionSelection} onOpenFile={(fp, opts) => p.onOpenFile(fp, opts)} focusSignal={p.sideQuestionFocusSignal ?? 0} />}
          {target === "knowledge" && p.kbClient && <KnowledgeCitationDockPane kbClient={p.kbClient} target={p.knowledgeCitationTarget ?? null} onSelectTarget={p.onSelectKnowledgeCitation} onOpenInKnowledge={p.onOpenInKnowledge} onZoomImage={(img) => p.onZoomImage?.(img)} />}
          {target === "worker" && (
            <div data-testid="side-panel-worker-slot" className="h-full p-3.5">
              {p.renderWorkerDetail ? p.renderWorkerDetail(p.selectedWorkerId ?? null) : selectedWorker ? (
                <div className="space-y-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3.5 text-[12px]">
                  <div className="flex items-center justify-between gap-2">
                    <span className="truncate font-semibold">{selectedWorker.label || selectedWorker.id}</span>
                    <Badge variant="outline">{selectedWorker.status}</Badge>
                  </div>
                  <div className="flex flex-wrap items-center gap-2 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                    <span>{selectedWorker.runtimeType || "ai4j-sdk"}</span>
                    {selectedWorker.durationMs ? <span>{formatDuration(selectedWorker.durationMs)}</span> : null}
                  </div>
                  {selectedWorker.summary && <p className="whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">{selectedWorker.summary}</p>}
                  {selectedWorker.outputPreview && <pre className="max-h-56 overflow-auto whitespace-pre-wrap rounded-lg bg-[var(--ai4j-surface-0)] p-2.5 font-mono text-[11px]">{selectedWorker.outputPreview}</pre>}
                  <Button size="sm" variant="outline" onClick={() => p.onSelectTarget("agents")}>{t("overviewPanel.workerSlotViewAll")}</Button>
                </div>
              ) : (
                <div className="flex h-40 flex-col items-center justify-center gap-2 text-center text-[12px] text-[var(--ai4j-text-dim)]">
                  <Bot className="h-5 w-5 opacity-60" />
                  <span>{t("overviewPanel.workerSlotEmpty")}</span>
                  <Button size="sm" variant="outline" onClick={() => p.onSelectTarget("agents")}>{t("overviewPanel.workerSlotViewAll")}</Button>
                </div>
              )}
            </div>
          )}
          {activePluginTab && <div className="h-full overflow-y-auto"><SlotKeyedView entry={activePluginTab} slotId="rightdock.tab" props={p.slotProps ?? {}} onDisablePlugin={p.onDisablePlugin} /></div>}
        </div>
      </aside>
    </>
  )
}
