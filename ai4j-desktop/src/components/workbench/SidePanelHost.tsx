import { AlertTriangle, BookOpen, Bot, ChevronLeft, Columns2, FileDiff, FileText, Folder, Globe, Maximize2, MessageSquareQuote, Minimize2, Monitor, Plus, Puzzle, RefreshCw, ShieldCheck, Terminal, Users, X } from "lucide-react"
import type React from "react"
import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import { SideQuestionPanel } from "@/components/ai/SideQuestionPanel"
import { WorkspaceFileTabViewer, type OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { FloatingMiniComposer } from "@/components/workbench/FloatingMiniComposer"
import { SidePanelNewTabLauncher, type LauncherToolEntry } from "@/components/workbench/SidePanelNewTabLauncher"
import { SidePanelTabBar, toFileTabKey } from "@/components/workbench/SidePanelTabBar"
import { useSidePanelToolTabs } from "@/hooks/useSidePanelToolTabs"
import { RightDockChangesTab } from "@/components/dock/RightDockChangesTab"
import { RightDockDeliverablesTab } from "@/components/dock/RightDockDeliverablesTab"
import { RightDockFilesTab } from "@/components/dock/RightDockFilesTab"
import { RightDockJobsTab } from "@/components/dock/RightDockJobsTab"
import { TaskInspectDrawerPane } from "@/components/iceberg/TaskInspectDrawerPane"
import { KnowledgeCitationDockPane } from "@/components/knowledge/KnowledgeCitationDockPane"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { ResizeHandle } from "@/components/ui/resize-handle"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { AsyncDecisionList, type AsyncDecisionListProps } from "@/components/workbench/AsyncDecisionList"
import type { SessionOverviewCardProps } from "@/components/workbench/SessionOverviewCard"
import { useMobileViewport } from "@/components/workbench/useMobileViewport"
import { WorkerViewSelector } from "./WorkerViewSelector"
import { WorkerDetailPane, type WorkerDetailPaneProps, type WorkerPaneViewMode } from "@/components/workbench/WorkerDetailPane"

const LivePreviewPane = lazy(() => import("@/components/workbench/LivePreviewPane").then((m) => ({ default: m.LivePreviewPane })))
const DaLiveSessionPane = lazy(() => import("@/components/workbench/DaLiveSessionPane").then((m) => ({ default: m.DaLiveSessionPane })))
import { normalizeReviewPath } from "@/lib/sessionTitle"
import {
  canGoBackSidePanel,
  captureSidePanelTriggerElement,
  clearSidePanelHistory,
  computeShellLayoutMetrics,
  createSidePanelHistory,
  getFocusableElements,
  popSidePanelHistory,
  pushSidePanelHistory,
  restoreSidePanelTriggerElement,
  trapFocusKeyDown,
  type CapturedSidePanelTrigger,
  type SidePanelHistoryEntry,
} from "@/lib/sidePanelHistory"
import { cn } from "@/lib/utils"
import { createAutoRevealSnapshot, detectAutoRevealTarget, isHtmlDeliverable, normalizeSidePanelTarget, resolveLivePreviewSource, type SidePanelTarget } from "@/lib/workbenchOverview"
import { SlotKeyedView, type KeyedSlotEntry, type SlotRenderProps, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { BackgroundJobItem, DeliverableItem, ExternalAppTarget, FileReadResult, FileSearchItem, FileTreeEntry, QuotedSnippet, SessionListItem, SideQuestionTurn, WorkspaceFolderItem } from "@/types"
import type { KnowledgeCitationFocusTarget } from "@/types/knowledge"

export type { SidePanelTarget } from "@/lib/workbenchOverview"

type WorkerInherited = Pick<WorkerDetailPaneProps, "agents" | "workspaceName" | "activeGoal" | "harnessOverview" | "harnessBlueprints" | "harnessSquadRuns" | "selectedWorkerId" | "onSelectWorkerId" | "onRefreshAgents" | "onFollowUpAgent" | "onOpenWorkerPane" | "onToast">
type OverviewInherited = Pick<SessionOverviewCardProps, "deliverables" | "jobs" | "onOpenInKnowledge">

export interface SidePanelHostProps extends WorkerInherited, OverviewInherited {
  open: boolean; activeTarget: SidePanelTarget; onSelectTarget: (target: SidePanelTarget) => void
  onAutoReveal?: (target: "deliverables" | "changes", deliverable?: DeliverableItem) => void; onClose: () => void
  isMobileViewport?: boolean; isOverlay?: boolean; wide?: boolean; onWideChange?: (wide: boolean) => void
  canExpandWide?: boolean; wideWidth?: number; onRestoreTriggerFocus?: () => void
  width: number; maxWidth?: number; onResizeWidth: (w: number) => void; onResetWidth?: () => void
  client: DesktopDaemonClient; sessionId?: string | null; sessions?: SessionListItem[]; connected?: boolean
  selectedDeliverable: DeliverableItem | null; onSelectDeliverable: (d: DeliverableItem | null) => void; previewFile: FileReadResult | null
  modifiedFiles?: Array<{ path: string; added: number; removed: number }>
  onOpenFile: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
  onOpenDiffPane?: (path: string) => void
  workspacePath?: string | null; additionalFolders?: WorkspaceFolderItem[]; openFileTabs?: OpenFileTabItem[]; sessionFileDiffs?: Record<string, string>
  onCloseFileTab?: (path: string) => void; onToggleFileTabMode?: (path: string, next: "code" | "diff") => void; onRefreshFileTab?: (path: string) => void
  pluginTabs?: KeyedSlotEntry[]; slotRegistry?: UiSlotRegistry; slotProps?: SlotRenderProps; onDisablePlugin?: (pluginId: string) => void
  onOpenInApp?: (path: string, app: ExternalAppTarget, line?: number) => void; onKillJob: (jobId: string) => void; onRefreshJobs: () => void
  initialInspectJob?: BackgroundJobItem | null; onZoomImage?: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
  sideQuestionTurns?: SideQuestionTurn[]; onChangeSideQuestionTurns?: (u: (prev: SideQuestionTurn[]) => SideQuestionTurn[]) => void
  sideQuestionQuote?: QuotedSnippet | null; onClearSideQuestionQuote?: () => void; mainContextExcerpt?: string
  onPromoteSideQuestionToMain?: (text: string) => void; onQuoteSelection?: (text: string) => void; onSideQuestionSelection?: (text: string) => void; sideQuestionFocusSignal?: number
  /** Focus (maximized) workspace lets the user keep steering the agent through the floating mini composer. */
  onSendFromFocus?: (text: string) => void
  selectedHarnessTaskId?: string | null; onSelectHarnessTaskId?: (taskId: string | null) => void; onRefreshHarnessOverview?: () => void | Promise<void>
  decisionsProps?: AsyncDecisionListProps; renderWorkerDetail?: (workerId: string | null) => React.ReactNode
  kbClient?: KnowledgeApiClient; knowledgeCitationTarget?: KnowledgeCitationFocusTarget | null; onSelectKnowledgeCitation?: (target: KnowledgeCitationFocusTarget) => void
  livePreviewRequest?: { target: string; nonce: number } | null
}

const TARGET_META: Record<string, [string, React.ComponentType<{ className?: string }>]> = {
  changes: ["overviewPanel.targetChanges", FileDiff], files: ["overviewPanel.targetFiles", Folder], preview: ["overviewPanel.targetPreview", Globe],
  deliverables: ["overviewPanel.targetDeliverables", FileText], task: ["overviewPanel.targetTask", ShieldCheck], jobs: ["overviewPanel.targetJobs", Terminal],
  decisions: ["overviewPanel.targetDecisions", AlertTriangle], agents: ["overviewPanel.targetAgents", Users], "side-question": ["overviewPanel.targetSideQuestion", MessageSquareQuote],
  worker: ["overviewPanel.targetWorker", Bot], knowledge: ["knowledge.chat.citationDockTitle", BookOpen], "da-session": ["overviewPanel.targetDaSession", Monitor],
}
const FLEX_TARGETS = new Set(["side-question", "knowledge", "task", "decisions", "agents", "worker", "da-session"])
const LAUNCHER_TARGETS: SidePanelTarget[] = ["changes", "files", "preview", "deliverables", "task", "jobs", "decisions", "agents", "side-question", "da-session"]
const TOOL_TAB_TARGETS: readonly string[] = Object.keys(TARGET_META)
const HDR_BTN = "flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

export function SidePanelHost(p: SidePanelHostProps) {
  const { t } = useTranslation()
  const { modifiedFiles = [], openFileTabs = [], sessionFileDiffs = {}, pluginTabs = [] } = p
  const target = normalizeSidePanelTarget(p.activeTarget)
  const { toolTabs, closeToolTab } = useSidePanelToolTabs({ activeTarget: target, toolTargets: TOOL_TAB_TARGETS, fileTabKeys: openFileTabs.map((ft) => toFileTabKey(ft.path)), onSelectTarget: p.onSelectTarget, onClosePanel: p.onClose })
  const detectedMobile = useMobileViewport()
  const isMobileSheet = p.isMobileViewport ?? detectedMobile
  const [viewportW, setViewportW] = useState(() => (typeof window !== "undefined" ? window.innerWidth : 1440))
  useEffect(() => {
    if (typeof window === "undefined") return
    const onResize = () => setViewportW(window.innerWidth)
    window.addEventListener("resize", onResize)
    return () => window.removeEventListener("resize", onResize)
  }, [])
  const showWindowControlsInset = !isMobileSheet && hasOverlayWindowControls()
  const minWidth = showWindowControlsInset ? 380 : 300
  const maxWidth = p.maxWidth ?? 1040
  const [internalWide, setInternalWide] = useState(false)
  const requestedWide = !isMobileSheet && (p.wide !== undefined ? p.wide : internalWide)

  const layoutMetrics = useMemo(
    () =>
      computeShellLayoutMetrics({
        viewportWidth: viewportW,
        sidebarOpen: true,
        sidebarWidth: 252,
        collapsedSidebarWidth: 56,
        rightDockOpen: p.open,
        rightDockWidth: p.width,
        minRightDockWidth: minWidth,
        maxRightDockWidth: maxWidth,
        isMobileViewport: isMobileSheet,
        wide: requestedWide,
      }),
    [viewportW, p.open, p.width, minWidth, maxWidth, isMobileSheet, requestedWide],
  )
  const isNarrowOverlay = !isMobileSheet && (p.isOverlay ?? layoutMetrics.isRightDockOverlay)
  const canExpandWide = p.canExpandWide ?? layoutMetrics.canExpandWide
  const isWide = !isMobileSheet && canExpandWide && requestedWide
  const isFocusMode = isWide
  const isModal = isMobileSheet || isNarrowOverlay || isWide
  const effectiveWidth = isMobileSheet ? viewportW : isWide ? (p.wideWidth ?? layoutMetrics.widePanelWidth) : layoutMetrics.basePanelWidth
  const [launcherOpen, setLauncherOpen] = useState(false)
  useEffect(() => { if (!p.open) setLauncherOpen(false) }, [p.open])

  const toggleWide = () => {
    if (!canExpandWide) return
    const next = !isWide
    if (p.wide === undefined) setInternalWide(next)
    p.onWideChange?.(next)
  }

  const asideRef = useRef<HTMLElement | null>(null)
  /** Focus-mode dialog box: encloses the panel *and* the floating mini composer so the modal trap covers both. */
  const focusDialogRef = useRef<HTMLDivElement | null>(null)
  const scrollBodyRef = useRef<HTMLDivElement | null>(null)
  const standaloneTriggerRef = useRef<CapturedSidePanelTrigger | null>(null)
  const onRestoreTriggerFocusRef = useRef(p.onRestoreTriggerFocus)
  onRestoreTriggerFocusRef.current = p.onRestoreTriggerFocus
  const pendingRestoreRef = useRef<SidePanelHistoryEntry | null>(null)
  const historyPushHandledRef = useRef(false)
  const prevTargetRef = useRef<SidePanelTarget>(target)
  const [history, setHistory] = useState(() => createSidePanelHistory())

  const scopeKey = `${p.workspacePath || ""}::${p.sessionId || ""}`
  useEffect(() => {
    setHistory((prev) => clearSidePanelHistory(prev))
    pendingRestoreRef.current = null
  }, [scopeKey])

  const revealRef = useRef({ scope: scopeKey, snap: createAutoRevealSnapshot(p.deliverables, modifiedFiles) })
  useEffect(() => {
    const nextSnap = createAutoRevealSnapshot(p.deliverables, modifiedFiles)
    if (revealRef.current.scope !== scopeKey) {
      revealRef.current = { scope: scopeKey, snap: nextSnap }
      return
    }
    const hit = detectAutoRevealTarget(revealRef.current.snap, p.deliverables, modifiedFiles)
    revealRef.current.snap = nextSnap
    if (hit && !p.open) {
      if (hit.deliverable) p.onSelectDeliverable(hit.deliverable)
      if (p.onAutoReveal) p.onAutoReveal(hit.target, hit.deliverable)
      else p.onSelectTarget(hit.target)
    }
  }, [scopeKey, p.deliverables, modifiedFiles, p.open, p.onAutoReveal, p.onSelectDeliverable, p.onSelectTarget])

  const [omnibox, setOmnibox] = useState({ q: "", files: [] as FileSearchItem[], busy: false })
  const [tree, setTree] = useState({ root: "", entries: [] as FileTreeEntry[], expanded: {} as Record<string, FileTreeEntry[]>, filter: "", loading: false, changedOnly: false })
  const [jobView, setJobView] = useState<{ id: string | null; text: string }>({ id: null, text: "" })
  const [reviewed, setReviewed] = useState<Record<string, boolean>>({})
  const [preview, setPreview] = useState({ input: "", target: "", nonce: 0, viewport: "auto" as "auto" | 1280 | 860 | 390 })
  const [workerViewMode, setWorkerViewMode] = useState<WorkerPaneViewMode>(target === "agents" ? "canvas" : "detail")
  const prevWorkerSelRef = useRef(p.selectedWorkerId ?? null)
  useEffect(() => {
    if (target === "agents") setWorkerViewMode("canvas")
    else if (target === "worker") setWorkerViewMode("detail")
  }, [target])
  useEffect(() => {
    const next = p.selectedWorkerId ?? null
    const prev = prevWorkerSelRef.current
    prevWorkerSelRef.current = next
    if (next && next !== prev) setWorkerViewMode("detail")
  }, [p.selectedWorkerId])

  const getActiveScrollContainer = useCallback((): HTMLElement | null => {
    const root = scrollBodyRef.current
    if (!root) return null
    const inner = typeof root.querySelector === "function" ? (root.querySelector('[data-side-panel-list-scroll="true"]') as HTMLElement | null) : null
    return inner ?? root
  }, [])

  const captureCurrentSnapshot = useCallback(
    (triggerFilePath?: string | null): SidePanelHistoryEntry => {
      const scroller = getActiveScrollContainer()
      const normFile = triggerFilePath ? normalizeReviewPath(triggerFilePath) : null
      return {
        target,
        filterQuery: target === "files" ? tree.filter : target === "changes" ? omnibox.q : undefined,
        expandedPaths: target === "files" ? Object.keys(tree.expanded) : undefined,
        treeRoot: target === "files" ? tree.root : undefined,
        changedOnly: target === "files" ? tree.changedOnly : undefined,
        scrollTop: scroller?.scrollTop ?? 0,
        triggerFilePath: normFile,
        triggerSelector: normFile ? `[data-side-panel-file-path="${normFile.replace(/"/g, '\\"')}"]` : null,
      }
    },
    [getActiveScrollContainer, omnibox.q, target, tree.changedOnly, tree.expanded, tree.filter, tree.root],
  )

  const openFileWithHistory = useCallback(
    (filePath: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => {
      if (!target.startsWith("file:")) {
        const snap = captureCurrentSnapshot(filePath)
        historyPushHandledRef.current = true
        setHistory((prev) => pushSidePanelHistory(prev, snap))
      }
      p.onOpenFile(filePath, opts)
    },
    [captureCurrentSnapshot, p.onOpenFile, target],
  )

  const selectTargetWithHistory = useCallback(
    (nextTarget: SidePanelTarget) => {
      const normNext = normalizeSidePanelTarget(nextTarget)
      if (normNext !== target && !target.startsWith("file:")) {
        const snap = captureCurrentSnapshot(null)
        historyPushHandledRef.current = true
        setHistory((prev) => pushSidePanelHistory(prev, snap))
      }
      p.onSelectTarget(nextTarget)
    },
    [captureCurrentSnapshot, p.onSelectTarget, target],
  )

  useEffect(() => {
    const prev = prevTargetRef.current
    prevTargetRef.current = target
    if (prev !== target && target.startsWith("file:") && !prev.startsWith("file:")) {
      if (historyPushHandledRef.current) {
        historyPushHandledRef.current = false
      } else {
        setHistory((cur) =>
          pushSidePanelHistory(cur, {
            target: prev,
            filterQuery: prev === "files" ? tree.filter : prev === "changes" ? omnibox.q : undefined,
            expandedPaths: prev === "files" ? Object.keys(tree.expanded) : undefined,
            treeRoot: prev === "files" ? tree.root : undefined,
            changedOnly: prev === "files" ? tree.changedOnly : undefined,
            scrollTop: getActiveScrollContainer()?.scrollTop ?? 0,
          }),
        )
      }
    } else {
      historyPushHandledRef.current = false
    }
  }, [getActiveScrollContainer, omnibox.q, target, tree.changedOnly, tree.expanded, tree.filter, tree.root])

  const loadRootTree = useCallback(async (rootOverride?: string) => {
    const targetRoot = rootOverride !== undefined ? rootOverride : tree.root
    setTree((prev) => ({ ...prev, loading: true }))
    try {
      const entries = (await p.client.listFileTree("", targetRoot || undefined)).entries
      setTree((prev) => ({ ...prev, entries, loading: false }))
    } catch { setTree((prev) => ({ ...prev, loading: false })) }
  }, [p.client, tree.root])

  useEffect(() => setTree((prev) => ({ ...prev, root: "", expanded: {}, entries: [] })), [p.workspacePath])
  useEffect(() => { if (p.open && target === "files" && !tree.entries.length) void loadRootTree() }, [p.open, target, tree.entries.length, loadRootTree])

  const handleGoBack = useCallback(() => {
    const { stack, entry } = popSidePanelHistory(history)
    if (!entry) {
      p.onSelectTarget("changes")
      return
    }
    setHistory(stack)
    pendingRestoreRef.current = entry
    if (entry.target === "files") {
      const restoreRoot = entry.treeRoot ?? ""
      setTree((prev) => ({
        ...prev,
        root: restoreRoot,
        filter: entry.filterQuery ?? "",
        changedOnly: Boolean(entry.changedOnly),
      }))
      const missingPaths = (entry.expandedPaths ?? []).filter((dp) => !tree.expanded[dp])
      if (missingPaths.length > 0) {
        void Promise.all(
          missingPaths.map(async (dp) => {
            try {
              const res = await p.client.listFileTree(dp, restoreRoot || undefined)
              return [dp, res.entries] as const
            } catch {
              return null
            }
          }),
        ).then((pairs) => {
          const valid = pairs.filter((pair): pair is readonly [string, FileTreeEntry[]] => pair !== null)
          if (valid.length > 0) {
            setTree((prev) => ({ ...prev, expanded: { ...prev.expanded, ...Object.fromEntries(valid) } }))
          }
        })
      }
    } else if (entry.target === "changes") {
      setOmnibox((prev) => ({ ...prev, q: entry.filterQuery ?? "" }))
    }
    p.onSelectTarget(entry.target)
  }, [history, p.client, p.onSelectTarget, tree.expanded])

  useEffect(() => {
    const pending = pendingRestoreRef.current
    if (!pending || target !== pending.target) return
    pendingRestoreRef.current = null
    if (typeof window === "undefined") return
    const frame = window.requestAnimationFrame(() => {
      const scroller = getActiveScrollContainer()
      if (scroller && typeof pending.scrollTop === "number") {
        scroller.scrollTop = pending.scrollTop
      }
      const root = asideRef.current
      if (root && pending.triggerFilePath) {
        const candidates = Array.from(root.querySelectorAll("[data-side-panel-file-path]")) as HTMLElement[]
        const match = candidates.find((el) => el.getAttribute("data-side-panel-file-path") === pending.triggerFilePath)
        if (match && typeof match.focus === "function") {
          match.focus()
          return
        }
      }
    })
    return () => window.cancelAnimationFrame(frame)
  }, [getActiveScrollContainer, target, tree.entries.length])

  // D06: Modal focus trap & focus restoration when SidePanelHost acts as a modal dialog
  useEffect(() => {
    if (!p.open || !isModal || typeof document === "undefined") return
    if (!onRestoreTriggerFocusRef.current && !standaloneTriggerRef.current) {
      standaloneTriggerRef.current = captureSidePanelTriggerElement()
    }
    const frame = window.requestAnimationFrame(() => {
      const container = focusDialogRef.current ?? asideRef.current
      if (!container) return
      if (document.activeElement && container.contains(document.activeElement)) return
      const focusables = getFocusableElements(container)
      if (focusables.length > 0) focusables[0].focus?.()
      else container.focus?.()
    })
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Tab") {
        trapFocusKeyDown(e, focusDialogRef.current ?? asideRef.current, document.activeElement)
      }
    }
    document.addEventListener("keydown", onKeyDown)
    return () => {
      window.cancelAnimationFrame(frame)
      document.removeEventListener("keydown", onKeyDown)
    }
  }, [p.open, isModal, isFocusMode])

  const triggerCloseFocusRestore = useCallback(() => {
    if (onRestoreTriggerFocusRef.current) {
      onRestoreTriggerFocusRef.current()
      return
    }
    const captured = standaloneTriggerRef.current
    standaloneTriggerRef.current = null
    if (!captured) return
    if (typeof window !== "undefined" && typeof window.requestAnimationFrame === "function") {
      window.requestAnimationFrame(() => { restoreSidePanelTriggerElement(captured) })
    } else {
      restoreSidePanelTriggerElement(captured)
    }
  }, [])
  useEffect(() => {
    if (!p.open) triggerCloseFocusRestore()
  }, [p.open, triggerCloseFocusRestore])
  useEffect(() => () => { triggerCloseFocusRestore() }, [triggerCloseFocusRestore])

  useEffect(() => {
    const q = omnibox.q.trim()
    if (!p.open || target !== "changes" || !q) {
      setOmnibox((prev) => (prev.files.length || prev.busy ? { ...prev, files: [], busy: false } : prev))
      return
    }
    let cancelled = false
    setOmnibox((prev) => ({ ...prev, busy: true }))
    const id = window.setTimeout(() => {
      void p.client.searchFiles(q, 8).then((files) => !cancelled && setOmnibox((prev) => ({ ...prev, files, busy: false }))).catch(() => !cancelled && setOmnibox((prev) => ({ ...prev, files: [], busy: false })))
    }, 140)
    return () => {
      cancelled = true
      window.clearTimeout(id)
    }
  }, [p.open, target, omnibox.q, p.client])

  const modifiedByPath = useMemo(() => new Map(modifiedFiles.map((mf) => [normalizeReviewPath(mf.path), mf])), [modifiedFiles])
  const openInLivePreview = useCallback((raw: string) => {
    const trimmed = raw.trim()
    if (!trimmed) return
    setPreview((prev) => ({ ...prev, input: trimmed, target: trimmed, nonce: prev.nonce + 1 }))
    selectTargetWithHistory("preview")
  }, [selectTargetWithHistory])
  useEffect(() => {
    const req = p.livePreviewRequest
    if (!req?.target) return
    setPreview((prev) => ({ ...prev, input: req.target, target: req.target, nonce: req.nonce }))
  }, [p.livePreviewRequest?.nonce, p.livePreviewRequest?.target])

  const toggleDir = async (dirPath: string) => {
    if (tree.expanded[dirPath]) {
      setTree((prev) => {
        const { [dirPath]: _, ...expanded } = prev.expanded
        return { ...prev, expanded }
      })
      return
    }
    try {
      const res = await p.client.listFileTree(dirPath, tree.root || undefined)
      setTree((prev) => ({ ...prev, expanded: { ...prev.expanded, [dirPath]: res.entries } }))
    } catch { /* ignore */ }
  }
  const handleSelectRoot = (root: string) => {
    setTree((prev) => ({ ...prev, root, expanded: {} }))
    void loadRootTree(root)
  }
  const handleRefreshFile = (filePath: string) => {
    p.onRefreshFileTab?.(filePath)
    void loadRootTree()
  }
  const handleCloseFileTabWithHistory = (filePath: string) => {
    const norm = filePath.replace(/\\/g, "/")
    const isLastTab = openFileTabs.length <= 1 && target === `file:${norm}`
    p.onCloseFileTab?.(filePath)
    if (isLastTab && canGoBackSidePanel(history)) {
      handleGoBack()
    }
  }
  const inspectJob = useCallback(async (job: BackgroundJobItem) => {
    setJobView((prev) => ({ ...prev, id: job.jobId }))
    try {
      const out = await p.client.getJobOutput(job.jobId, 0)
      setJobView({ id: job.jobId, text: out.output ?? out.preview ?? t("rightDock.jobs.noOutput") })
    } catch { setJobView({ id: job.jobId, text: job.preview ?? t("rightDock.jobs.unableToReadOutput") }) }
  }, [p.client, t])
  useEffect(() => { if (p.initialInspectJob) void inspectJob(p.initialInspectJob) }, [p.initialInspectJob, inspectJob])

  if (!p.open) return null

  const activeFileTab = target.startsWith("file:") ? openFileTabs.find((ft) => toFileTabKey(ft.path) === target) ?? null : null
  const activePluginTab = pluginTabs.find((pt) => pt.key === target)
  const isWorkerPanel = !activeFileTab && (target === "worker" || target === "agents") && !(target === "worker" && p.renderWorkerDetail)
  const workerList = p.agents?.activities ?? []
  const activeWorker = (p.selectedWorkerId ? workerList.find((a) => a.id === p.selectedWorkerId) : undefined) ?? workerList.find((a) => (a.status || "").toLowerCase() === "running") ?? workerList[0] ?? null
  const meta = TARGET_META[target]
  const TargetIcon = meta?.[1] ?? Puzzle
  const panelTitle = activeFileTab ? activeFileTab.basename : meta ? t(meta[0]) : activePluginTab?.title ?? target
  const toolTabItems = toolTabs.flatMap((key) => (TARGET_META[key] ? [{ target: key, label: t(TARGET_META[key][0]), icon: TARGET_META[key][1] }] : []))
  const tabStripVisible = !isMobileSheet && toolTabItems.length + openFileTabs.length >= 2
  const showBackButton = !activeFileTab && canGoBackSidePanel(history)
  const workerModes = <WorkerViewSelector value={workerViewMode} onChange={setWorkerViewMode} count={workerList.length} />
  const workerActions = isWorkerPanel && (
    <>
      {p.onOpenWorkerPane && activeWorker && <button type="button" data-testid="side-panel-open-worker-pane-btn" onClick={() => p.onOpenWorkerPane?.(activeWorker)} title={t("panes.openWorkerInPane")} aria-label={t("panes.openWorkerInPane")} className={HDR_BTN}><Columns2 className="h-3.5 w-3.5" /></button>}
      {p.onRefreshAgents && <button type="button" onClick={p.onRefreshAgents} title={t("common.refresh")} aria-label={t("common.refresh")} className={HDR_BTN}><RefreshCw className="h-3.5 w-3.5" /></button>}
    </>
  )
  const handleBackdropDismiss = () => {
    if (isWide && !isNarrowOverlay) toggleWide()
    else p.onClose()
  }
  const runningSubagents = workerList.filter((a) => (a.status || "").toLowerCase() === "running").length
  const runningJobs = p.jobs?.runningCount ?? 0
  const launcherTools: LauncherToolEntry[] = LAUNCHER_TARGETS
    .filter((key) => TARGET_META[key])
    .map((key) => ({ target: key, label: t(TARGET_META[key][0]), icon: TARGET_META[key][1] }))

  return (
    <>
      {!isMobileSheet && isModal && !isFocusMode && <div data-side-panel-backdrop="true" data-right-dock-backdrop="true" aria-hidden="true" onClick={handleBackdropDismiss} className="fixed inset-0 z-[var(--ai4j-z-drawer-backdrop,40)] bg-black/35 backdrop-blur-[1px]" />}
      <div ref={isFocusMode ? focusDialogRef : undefined} data-testid={isFocusMode ? "side-panel-focus-dialog" : undefined} className="contents" role={isFocusMode ? "dialog" : undefined} aria-modal={isFocusMode ? "true" : undefined} aria-label={isFocusMode ? panelTitle : undefined} tabIndex={isFocusMode ? -1 : undefined}>
      <aside
        ref={asideRef}
        role={isModal && !isFocusMode ? "dialog" : undefined}
        aria-modal={isModal && !isFocusMode ? "true" : undefined}
        aria-label={panelTitle}
        tabIndex={isModal ? -1 : undefined}
        data-testid="side-panel-host"
        data-mobile-sheet={isMobileSheet ? "true" : "false"}
        data-side-panel-target={target}
        data-side-panel-wide={isWide ? "true" : "false"}
        data-side-panel-focus={isFocusMode ? "true" : "false"}
        data-side-panel-modal={isModal ? "true" : "false"}
        data-window-chrome="true"
        data-right-dock-overlay={isMobileSheet || isNarrowOverlay ? "true" : "false"}
        style={isMobileSheet || isFocusMode ? undefined : { width: effectiveWidth }}
        className={cn(
          "flex shrink-0 flex-col bg-[var(--ai4j-surface-1)] outline-none",
          isMobileSheet
            ? "fixed inset-0 z-50 h-[100dvh] w-full max-w-none pb-[env(safe-area-inset-bottom)] ai4j-mobile-sheet-in"
            : isFocusMode
              ? "fixed inset-0 z-[var(--ai4j-z-drawer,45)] h-full w-full max-w-none"
              : cn(
                  "h-full border-l border-[var(--ai4j-border-default)]",
                  isModal ? "fixed inset-y-0 right-0 z-[var(--ai4j-z-drawer,45)] shadow-[var(--ai4j-shadow-lg)]" : "relative",
                ),
        )}
      >
        {!isMobileSheet && !isWide && <ResizeHandle overlay="left" edge="grow-left" currentSize={p.width} minSize={minWidth} maxSize={maxWidth} onResize={p.onResizeWidth} onReset={p.onResetWidth} title={t("dock.dragResize")} />}
        <div data-side-panel-header="true" data-right-dock-header="true" data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("flex h-12 shrink-0 select-none items-center justify-between gap-2 border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3", showWindowControlsInset && "pr-[144px]")}>
          {isMobileSheet && !activeFileTab && <button type="button" data-testid="side-panel-mobile-back" onClick={p.onClose} aria-label={t("header.backToChat")} className="inline-flex h-8 shrink-0 cursor-pointer items-center gap-0.5 rounded-lg pr-2 pl-1 text-[13px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><ChevronLeft className="h-4 w-4" /><span>{t("header.backToChat")}</span></button>}
          {tabStripVisible ? (
            <>
              {(activeFileTab || showBackButton) && <button type="button" data-testid="side-panel-back-btn" onClick={handleGoBack} aria-label={t(activeFileTab ? "dock.backToList" : "overviewPanel.backToOrigin")} className={HDR_BTN}><ChevronLeft className="size-4" /></button>}
              <SidePanelTabBar toolTabs={toolTabItems} fileTabs={openFileTabs} activeKey={target} onSelect={(key) => p.onSelectTarget(key)} onCloseTool={closeToolTab} onCloseFile={p.onCloseFileTab ? handleCloseFileTabWithHistory : undefined} />
            </>
          ) : activeFileTab ? (
            <div className="flex min-w-0 flex-1 items-center gap-1 overflow-x-auto [scrollbar-width:none]">
              <button type="button" data-testid="side-panel-back-btn" onClick={handleGoBack} aria-label={t("dock.backToList")} title={t("dock.backToList")} className={cn(HDR_BTN, "shrink-0")}><ChevronLeft className="h-4 w-4" /></button>
              {openFileTabs.map((ft) => {
                const tabKey = toFileTabKey(ft.path)
                return (
                  <div key={tabKey} className={cn("flex shrink-0 items-center gap-1 rounded-lg py-1 pr-1 pl-2 text-[13px] whitespace-nowrap", target === tabKey ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)]")}>
                    <button type="button" onClick={() => p.onSelectTarget(tabKey)} className="inline-flex cursor-pointer items-center gap-1.5"><WorkspaceFileIcon fileName={ft.basename} className="h-3.5 w-3.5" /><span className="max-w-[130px] truncate">{ft.basename}</span></button>
                    {p.onCloseFileTab && <button type="button" onClick={() => handleCloseFileTabWithHistory(ft.path)} aria-label={t("common.close")} className="cursor-pointer rounded p-0.5 text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"><X className="h-2.5 w-2.5" /></button>}
                  </div>
                )
              })}
            </div>
          ) : isWorkerPanel ? (
            <div className={cn("flex min-w-0 flex-1 items-center gap-1", isMobileSheet ? "justify-end" : "justify-start")}>
              {showBackButton && <button type="button" data-testid="side-panel-back-btn" onClick={handleGoBack} aria-label={t("overviewPanel.backToOrigin")} title={t("overviewPanel.backToOrigin")} className={cn(HDR_BTN, "shrink-0")}><ChevronLeft className="h-4 w-4" /></button>}
              {workerModes}
            </div>
          ) : (
            <div className="flex min-w-0 flex-1 items-center gap-1.5 sm:gap-2">
              {showBackButton && <button type="button" data-testid="side-panel-back-btn" onClick={handleGoBack} aria-label={t("overviewPanel.backToOrigin")} title={t("overviewPanel.backToOrigin")} className={cn(HDR_BTN, "shrink-0")}><ChevronLeft className="h-4 w-4" /></button>}
              <TargetIcon className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="truncate text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{panelTitle}</span>
            </div>
          )}
          <div className="flex shrink-0 items-center gap-1">
            {activeFileTab && p.onOpenDiffPane && <button type="button" data-testid="side-panel-open-diff-pane-btn" onClick={() => p.onOpenDiffPane?.(activeFileTab.path)} title={t("panes.openDiffInPane")} aria-label={t("panes.openDiffInPane")} className={HDR_BTN}><Columns2 className="h-3.5 w-3.5" /></button>}
            {!tabStripVisible && workerActions}
            {p.kbClient && p.knowledgeCitationTarget?.citation && target !== "knowledge" && <button type="button" data-testid="side-panel-knowledge-btn" onClick={() => selectTargetWithHistory("knowledge")} title={t("knowledge.chat.citationDockTitle")} aria-label={t("knowledge.chat.citationDockTitle")} className={HDR_BTN}><BookOpen className="h-3.5 w-3.5" /></button>}
            {canExpandWide && <button type="button" data-testid="side-panel-wide-toggle" aria-pressed={isWide} aria-label={t(isWide ? "overviewPanel.wideRestore" : "overviewPanel.wideExpand")} title={t(isWide ? "overviewPanel.wideRestore" : "overviewPanel.wideExpand")} onClick={toggleWide} className={HDR_BTN}>{isWide ? <Minimize2 className="h-3.5 w-3.5" /> : <Maximize2 className="h-3.5 w-3.5" />}</button>}
            {!isMobileSheet && <button type="button" data-testid="side-panel-new-tab-btn" aria-pressed={launcherOpen} aria-label={t("overviewPanel.launcherNewTab")} title={t("overviewPanel.launcherNewTab")} onClick={() => setLauncherOpen((v) => !v)} className={cn(HDR_BTN, launcherOpen && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]")}><Plus className="h-3.5 w-3.5" /></button>}
            {(!isMobileSheet || Boolean(activeFileTab)) && <button type="button" data-testid="side-panel-close-btn" aria-label={t("overviewPanel.closePanel")} title={t("overviewPanel.closePanel")} onClick={p.onClose} className={HDR_BTN}><X className="h-3.5 w-3.5" /></button>}
          </div>
        </div>
        {tabStripVisible && isWorkerPanel && (
          <div data-testid="worker-view-toolbar" className="flex shrink-0 items-center gap-1 border-b border-[var(--ai4j-border-subtle)] px-2 py-1">
            <div className="min-w-0 flex-1 overflow-x-auto [scrollbar-width:none]">{workerModes}</div>
            {workerActions}
          </div>
        )}
        <div ref={scrollBodyRef} className={cn("min-h-0 flex-1", launcherOpen || activeFileTab || FLEX_TARGETS.has(target) ? "flex flex-col overflow-hidden" : "overflow-y-auto")}>
          {launcherOpen ? (
            <SidePanelNewTabLauncher tools={launcherTools} onSelectTarget={(tgt) => { setLauncherOpen(false); selectTargetWithHistory(tgt) }} onOpenFile={(fp) => { setLauncherOpen(false); openFileWithHistory(fp) }} onOpenInLivePreview={(raw) => { setLauncherOpen(false); openInLivePreview(raw) }} runningSubagents={runningSubagents} runningJobs={runningJobs} modifiedFiles={modifiedFiles} />
          ) : (
          <>
          {activeFileTab && <WorkspaceFileTabViewer tab={activeFileTab} effectiveDiffPatch={sessionFileDiffs[activeFileTab.path.replace(/\\/g, "/")] || activeFileTab.diffPatch} workspaceName={p.workspaceName} dockWidth={effectiveWidth} treeEntries={tree.entries} expandedDirs={tree.expanded} treeLoading={tree.loading} onToggleDir={(dp) => void toggleDir(dp)} onRefreshTree={() => void loadRootTree()} onOpenFile={(fp) => openFileWithHistory(fp)} onToggleViewMode={(n) => p.onToggleFileTabMode?.(activeFileTab.path, n)} onRefreshFile={() => handleRefreshFile(activeFileTab.path)} onCloseTab={() => handleCloseFileTabWithHistory(activeFileTab.path)} onOpenInLivePreview={openInLivePreview} onOpenInApp={p.onOpenInApp} onQuoteSelection={p.onQuoteSelection} onSideQuestionSelection={p.onSideQuestionSelection} slotRegistry={p.slotRegistry} slotProps={p.slotProps ?? {}} onDisablePlugin={p.onDisablePlugin} defaultSidebarOpen={isFocusMode} />}
          {target === "changes" && <RightDockChangesTab omniboxQuery={omnibox.q} omniboxFiles={omnibox.files} omniboxSearching={omnibox.busy} modifiedFiles={modifiedFiles} reviewedPaths={reviewed} deliverables={p.deliverables} agents={p.agents} jobs={p.jobs} activeGoal={p.activeGoal} onOmniboxQueryChange={(q) => setOmnibox((prev) => ({ ...prev, q }))} onOpenFile={openFileWithHistory} onOpenDiffPane={p.onOpenDiffPane} onOpenInLivePreview={openInLivePreview} onSelectDeliverable={p.onSelectDeliverable} onInspectJob={(j) => void inspectJob(j)} onSelectTab={selectTargetWithHistory} onToggleReviewed={(norm) => setReviewed((prev) => ({ ...prev, [norm]: !prev[norm] }))} onMarkAllReviewed={(rev) => setReviewed((prev) => ({ ...prev, ...Object.fromEntries(modifiedFiles.map((mf) => [normalizeReviewPath(mf.path), rev])) }))} />}
          {target === "files" && <RightDockFilesTab workspacePath={p.workspacePath} workspaceName={p.workspaceName} additionalFolders={p.additionalFolders ?? []} activeTreeRoot={tree.root} fileFilter={tree.filter} changedOnly={tree.changedOnly} treeLoading={tree.loading} treeEntries={tree.entries} expandedDirs={tree.expanded} modifiedFiles={modifiedFiles} modifiedByPath={modifiedByPath} onSelectRoot={handleSelectRoot} onFileFilterChange={(filter) => setTree((prev) => ({ ...prev, filter }))} onToggleChangedOnly={() => setTree((prev) => ({ ...prev, changedOnly: !prev.changedOnly }))} onRefreshTree={() => void loadRootTree()} onToggleDir={(dp) => void toggleDir(dp)} onOpenFile={(fp) => openFileWithHistory(fp)} />}
          {target === "preview" && <Suspense fallback={<div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}><LivePreviewPane previewInput={preview.input} previewTarget={preview.target} previewViewport={preview.viewport} previewNonce={preview.nonce} livePreviewResolved={resolveLivePreviewSource(preview.target, (fp, dl) => p.client.resolveRawFileUrl(fp, dl))} htmlDeliverables={p.deliverables.filter((d) => Boolean(d.path && isHtmlDeliverable(d)))} onPreviewInputChange={(input) => setPreview((prev) => ({ ...prev, input }))} onClearPreview={() => setPreview((prev) => ({ ...prev, input: "", target: "" }))} onOpenInLivePreview={openInLivePreview} onRefreshPreview={() => setPreview((prev) => ({ ...prev, nonce: prev.nonce + 1 }))} onViewportChange={(viewport) => setPreview((prev) => ({ ...prev, viewport }))} onInspectElementToComposer={p.onQuoteSelection} /></Suspense>}
          {target === "deliverables" && <RightDockDeliverablesTab client={p.client} deliverables={p.deliverables} selectedDeliverable={p.selectedDeliverable} previewFile={p.previewFile} onSelectDeliverable={p.onSelectDeliverable} onOpenFile={(fp) => openFileWithHistory(fp)} onOpenInLivePreview={openInLivePreview} onZoomImage={p.onZoomImage} onToast={p.onToast} />}
          {target === "task" && <TaskInspectDrawerPane client={p.client} overview={p.harnessOverview ?? null} selectedTaskId={p.selectedHarnessTaskId ?? null} activeWorkspacePath={p.workspacePath ?? null} activeSessionId={p.sessionId ?? null} sessions={p.sessions} onSelectTaskId={(id) => p.onSelectHarnessTaskId?.(id)} onRefresh={() => p.onRefreshHarnessOverview?.()} onSelectDeliverable={(d) => { p.onSelectDeliverable(d); selectTargetWithHistory("deliverables") }} onResumeTaskInSession={(_tk, prompt) => { p.onFollowUpAgent?.(prompt); p.onClose() }} onOpenInLivePreview={openInLivePreview} onQuoteToComposer={p.onQuoteSelection} onToast={p.onToast} />}
          {target === "da-session" && <Suspense fallback={<div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}><DaLiveSessionPane client={p.client} /></Suspense>}
          {target === "jobs" && <RightDockJobsTab jobs={p.jobs} selectedJobId={jobView.id} jobOutputText={jobView.text} onRefreshJobs={p.onRefreshJobs} onKillJob={p.onKillJob} onInspectJob={(j) => void inspectJob(j)} />}
          {target === "decisions" && p.decisionsProps && <AsyncDecisionList {...p.decisionsProps} />}
          {target === "side-question" && <SideQuestionPanel client={p.client} connected={p.connected ?? false} activeModel={p.slotProps?.session?.model ?? undefined} turns={p.sideQuestionTurns ?? []} onChangeTurns={p.onChangeSideQuestionTurns ?? (() => {})} pendingQuote={p.sideQuestionQuote ?? null} onClearPendingQuote={p.onClearSideQuestionQuote ?? (() => {})} mainContextExcerpt={p.mainContextExcerpt ?? ""} onPromoteToMainChat={p.onPromoteSideQuestionToMain ?? (() => {})} onQuoteToMain={p.onQuoteSelection} onQuoteToSide={p.onSideQuestionSelection} onOpenFile={(fp, opts) => openFileWithHistory(fp, opts)} focusSignal={p.sideQuestionFocusSignal ?? 0} />}
          {target === "knowledge" && p.kbClient && <KnowledgeCitationDockPane kbClient={p.kbClient} target={p.knowledgeCitationTarget ?? null} onSelectTarget={p.onSelectKnowledgeCitation} onOpenInKnowledge={p.onOpenInKnowledge} onZoomImage={(img) => p.onZoomImage?.(img)} />}
          {(target === "worker" || target === "agents") && (
            <div data-testid="side-panel-worker-slot" className="flex h-full min-h-0 flex-1 flex-col overflow-hidden">
              {target === "worker" && p.renderWorkerDetail ? p.renderWorkerDetail(p.selectedWorkerId ?? null) : <WorkerDetailPane client={p.client} agents={p.agents} selectedWorkerId={p.selectedWorkerId ?? null} onSelectWorkerId={p.onSelectWorkerId} initialViewMode={target === "agents" ? "canvas" : "detail"} viewMode={workerViewMode} onViewModeChange={setWorkerViewMode} hideToolbar harnessOverview={p.harnessOverview ?? null} harnessBlueprints={p.harnessBlueprints ?? []} harnessSquadRuns={p.harnessSquadRuns ?? []} activeGoal={p.activeGoal} workspaceName={p.workspaceName} activeModel={p.slotProps?.session?.model ?? undefined} onRefreshAgents={p.onRefreshAgents} onFollowUpAgent={p.onFollowUpAgent} onOpenWorkerPane={p.onOpenWorkerPane} onOpenFile={openFileWithHistory} onToast={p.onToast} />}
            </div>
          )}
          {activePluginTab && <div className="h-full overflow-y-auto"><SlotKeyedView entry={activePluginTab} slotId="rightdock.tab" props={p.slotProps ?? {}} onDisablePlugin={p.onDisablePlugin} /></div>}
          </>
          )}
        </div>
      </aside>
      {isFocusMode && <FloatingMiniComposer runningCount={runningSubagents + runningJobs} onSend={(text) => p.onSendFromFocus?.(text)} onRestore={toggleWide} />}
      </div>
    </>
  )
}
