import {
  AlertTriangle,
  Bot,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Clock,
  Copy,
  Cpu,
  Download,
  ExternalLink,
  FileCode2,
  FileDiff,
  FileText,
  Folder,
  FolderOpen,
  Globe,
  LayoutGrid,
  Loader2,
  MessageSquare,
  MessageSquareQuote,
  Monitor,
  MoreHorizontal,
  Play,
  Plus,
  Puzzle,
  RefreshCw,
  Search,
  ShieldCheck,
  Smartphone,
  Square,
  Tablet,
  Target,
  Terminal,
  Users,
  X,
  XCircle,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { formatFileSize, resolveArtifactMeta } from "@/components/ai/DeliverableCard"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { OrchestrationCanvas } from "@/components/ai/OrchestrationCanvas"
import { PierreCodeSurface } from "@/components/ai/PierreCodeViewer"
import { SIDE_QUESTION_SHORTCUT_LABEL } from "@/components/ai/SelectionQuoteToolbar"
import { SideQuestionPanel } from "@/components/ai/SideQuestionPanel"
import { WorkspaceFileTabViewer, type OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { WorkspaceFileIcon, WorkspaceFolderIcon } from "@/components/ui/file-icon"
import { GroupedTable } from "@/components/ui/grouped-table"
import { HighlightText } from "@/components/ui/marker"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import {
  SlotKeyedView,
  type KeyedSlotEntry,
  type SlotRenderProps,
  type UiSlotRegistry,
} from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal,
  AgentsSnapshot,
  BackgroundJobItem,
  DeliverableItem,
  DocumentPreviewPayload,
  ExternalAppTarget,
  FileReadResult,
  FileTreeEntry,
  HarnessBlueprint,
  HarnessSquadRun,
  JobsSnapshot,
  QuotedSnippet,
  RightDockTab,
  SideQuestionTurn,
  TeamBoardSnapshot,
} from "@/types"

interface RightDockPanelProps {
  open: boolean
  activeTab: RightDockTab
  onSelectTab: (tab: RightDockTab) => void
  onClose: () => void
  width: number
  maxWidth?: number
  onResizeWidth: (w: number) => void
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
  ledgerBackend?: string
}

type AgentStatusFilter = "all" | "running" | "completed" | "failed"

function normalizeAgentStatus(status: string | undefined): "running" | "completed" | "failed" {
  const s = (status || "").toLowerCase()
  if (s === "running" || s === "in_progress" || s === "active" || s === "pending") return "running"
  if (s === "failed" || s === "error" || s === "cancelled" || s === "rejected") return "failed"
  return "completed"
}

export function RightDockPanel({
  open,
  activeTab,
  onSelectTab,
  onClose,
  width,
  maxWidth = 820,
  onResizeWidth,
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
  pluginCount = 0,
  onOpenPlugins,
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
  ledgerBackend,
}: RightDockPanelProps) {
  const { t } = useTranslation()
  const [isNarrowOverlay, setIsNarrowOverlay] = useState(
    () => typeof window !== "undefined" && window.innerWidth < 1080,
  )
  useEffect(() => {
    const onResize = () => setIsNarrowOverlay(window.innerWidth < 1080)
    window.addEventListener("resize", onResize)
    return () => window.removeEventListener("resize", onResize)
  }, [])
  const [omniboxQuery, setOmniboxQuery] = useState("")
  const [omniboxFiles, setOmniboxFiles] = useState<Array<{ path: string; size: number }>>([])
  const [omniboxSearching, setOmniboxSearching] = useState(false)
  const [treeEntries, setTreeEntries] = useState<FileTreeEntry[]>([])
  const [expandedDirs, setExpandedDirs] = useState<Record<string, FileTreeEntry[]>>({})
  const [fileFilter, setFileFilter] = useState("")
  const [treeLoading, setTreeLoading] = useState(false)
  const [selectedJobId, setSelectedJobId] = useState<string | null>(null)
  const [jobOutputText, setJobOutputText] = useState<string>("")
  const [agentSubTab, setAgentSubTab] = useState<"subagent" | "team" | "worker">("subagent")
  const [agentsViewMode, setAgentsViewMode] = useState<"canvas" | "list">("canvas")
  const [agentStatusFilter, setAgentStatusFilter] = useState<AgentStatusFilter>("all")
  const [agentQuery, setAgentQuery] = useState("")
  const [expandedAgentIds, setExpandedAgentIds] = useState<Record<string, boolean>>({})
  const [docPreview, setDocPreview] = useState<DocumentPreviewPayload | null>(null)
  const [docPreviewLoading, setDocPreviewLoading] = useState(false)
  const [activeSlideIdx, setActiveSlideIdx] = useState(0)
  const [activeSheetIdx, setActiveSheetIdx] = useState(0)
  const [expandedTaskId, setExpandedTaskId] = useState<string | null>(null)
  const [showAllSharedTasks, setShowAllSharedTasks] = useState(false)
  const [reviewedPaths, setReviewedPaths] = useState<Record<string, boolean>>({})
  const [copiedPath, setCopiedPath] = useState<string | null>(null)
  const [previewInput, setPreviewInput] = useState("")
  const [previewTarget, setPreviewTarget] = useState("")
  const [previewNonce, setPreviewNonce] = useState(0)
  const [previewViewport, setPreviewViewport] = useState<"auto" | 1280 | 860 | 390>("auto")

  const resolveLivePreviewSrc = useCallback(
    (raw: string): { src: string; isWorkspaceFile: boolean; displayLabel: string } | null => {
      const trimmed = raw.trim()
      if (!trimmed) return null
      if (/^https?:\/\//i.test(trimmed)) {
        return { src: trimmed, isWorkspaceFile: false, displayLabel: trimmed }
      }
      if (/^(localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1\])(:\d+)?(\/.*)?$/i.test(trimmed)) {
        const normalized = `http://${trimmed}`
        return { src: normalized, isWorkspaceFile: false, displayLabel: normalized }
      }
      const normalizedPath = trimmed.replace(/^\.\/+/, "")
      return {
        src: client.resolveRawFileUrl(normalizedPath, false),
        isWorkspaceFile: true,
        displayLabel: normalizedPath,
      }
    },
    [client],
  )

  const openInLivePreview = useCallback(
    (target: string) => {
      const trimmed = target.trim()
      if (!trimmed) return
      setPreviewInput(trimmed)
      setPreviewTarget(trimmed)
      setPreviewNonce((n) => n + 1)
      onSelectTab("preview")
    },
    [onSelectTab],
  )

  useEffect(() => {
    const p = selectedDeliverable?.path?.trim()
    setActiveSlideIdx(0)
    setActiveSheetIdx(0)
    if (!p) {
      setDocPreview(null)
      setDocPreviewLoading(false)
      return
    }
    let cancelled = false
    setDocPreviewLoading(true)
    void client
      .previewWorkspaceFile(p)
      .then((res) => {
        if (!cancelled) setDocPreview(res)
      })
      .catch(() => {
        if (!cancelled) setDocPreview(null)
      })
      .finally(() => {
        if (!cancelled) setDocPreviewLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [client, selectedDeliverable?.id, selectedDeliverable?.path])

  const loadRootTree = useCallback(async () => {
    setTreeLoading(true)
    try {
      const res = await client.listFileTree("")
      setTreeEntries(res.entries)
    } catch {
      // ignore offline
    } finally {
      setTreeLoading(false)
    }
  }, [client])

  useEffect(() => {
    if (open && activeTab === "files" && treeEntries.length === 0) {
      void loadRootTree()
    }
  }, [open, activeTab, treeEntries.length, loadRootTree])

  useEffect(() => {
    const q = omniboxQuery.trim()
    if (!open || activeTab !== "overview" || !q) {
      setOmniboxFiles([])
      setOmniboxSearching(false)
      return
    }
    let cancelled = false
    setOmniboxSearching(true)
    const timer = window.setTimeout(() => {
      void client
        .searchFiles(q, 8)
        .then((items) => {
          if (!cancelled) setOmniboxFiles(items)
        })
        .catch(() => {
          if (!cancelled) setOmniboxFiles([])
        })
        .finally(() => {
          if (!cancelled) setOmniboxSearching(false)
        })
    }, 140)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [open, activeTab, omniboxQuery, client])

  const toggleDir = async (dirPath: string) => {
    if (expandedDirs[dirPath]) {
      setExpandedDirs((prev) => {
        const copy = { ...prev }
        delete copy[dirPath]
        return copy
      })
      return
    }
    try {
      const res = await client.listFileTree(dirPath)
      setExpandedDirs((prev) => ({ ...prev, [dirPath]: res.entries }))
    } catch {
      // ignore
    }
  }

  const inspectJob = async (job: BackgroundJobItem) => {
    setSelectedJobId(job.jobId)
    try {
      const out = await client.getJobOutput(job.jobId, 0)
      setJobOutputText(out.output ?? out.preview ?? t("rightDock.jobs.noOutput"))
    } catch {
      setJobOutputText(job.preview ?? t("rightDock.jobs.unableToReadOutput"))
    }
  }

  if (!open) return null

  const startDragResize = (e: React.MouseEvent) => {
    e.preventDefault()
    const startX = e.clientX
    const startW = width
    const onMove = (ev: MouseEvent) => {
      const delta = startX - ev.clientX
      const next = Math.max(300, Math.min(maxWidth, startW + delta))
      onResizeWidth(next)
    }
    const onUp = () => {
      window.removeEventListener("mousemove", onMove)
      window.removeEventListener("mouseup", onUp)
    }
    window.addEventListener("mousemove", onMove)
    window.addEventListener("mouseup", onUp)
  }

  const renderTreeNodes = (entries: FileTreeEntry[], depth = 0) => {
    const q = fileFilter.trim().toLowerCase()
    const filtered = q ? entries.filter((e) => e.name.toLowerCase().includes(q) || e.isDir) : entries
    return filtered.map((entry) => {
      const isExpanded = Boolean(expandedDirs[entry.path])
      return (
        <div key={entry.path}>
          <button
            type="button"
            onClick={() => (entry.isDir ? void toggleDir(entry.path) : onOpenFile(entry.path))}
            style={{ paddingLeft: `${8 + depth * 14}px` }}
            className="flex w-full items-center gap-1.5 rounded px-2 py-1 text-left text-xs text-zinc-700 hover:bg-zinc-100 dark:text-zinc-300 dark:hover:bg-zinc-800/70"
          >
            {entry.isDir ? (
              <>
                {isExpanded ? (
                  <ChevronDown className="h-3 w-3 shrink-0 text-zinc-400" />
                ) : (
                  <ChevronRight className="h-3 w-3 shrink-0 text-zinc-400" />
                )}
                <WorkspaceFolderIcon folderName={entry.name} className="h-3.5 w-3.5 shrink-0" />
              </>
            ) : (
              <>
                <span className="w-3 shrink-0" />
                <WorkspaceFileIcon fileName={entry.name} className="h-3.5 w-3.5 shrink-0" />
              </>
            )}
            <span className="truncate">{entry.name}</span>
          </button>
          {entry.isDir && isExpanded && expandedDirs[entry.path] && renderTreeNodes(expandedDirs[entry.path], depth + 1)}
        </div>
      )
    })
  }

  const totalAgents =
    (agents?.subagentTotal ?? 0) + (agents?.teamTotal ?? 0) + (agents?.workerTotal ?? 0)
  const secondaryPanelMeta: Record<string, { label: string; icon: React.ReactNode }> = {
    preview: { label: t("dock.preview"), icon: <Globe className="h-3.5 w-3.5 text-blue-500" /> },
    "side-question": {
      label: t("dock.sideQuestion"),
      icon: <MessageSquareQuote className="h-3.5 w-3.5 text-blue-500" />,
    },
    deliverables: {
      label: t("dock.deliverables"),
      icon: <FileText className="h-3.5 w-3.5 text-emerald-500" />,
    },
    jobs: { label: t("dock.jobs"), icon: <Terminal className="h-3.5 w-3.5 text-amber-500" /> },
    agents: { label: t("dock.agents"), icon: <Users className="h-3.5 w-3.5 text-violet-500" /> },
  }
  const hasSecondaryPanelActive =
    activeTab !== "overview" && activeTab !== "files" && !activeTab.startsWith("file:")
  const moreMenuBadgeCount = deliverables.length + jobs.runningCount + totalAgents

  const htmlDeliverables = deliverables.filter((d) => {
    const p = (d.path || "").toLowerCase()
    return Boolean(d.path && (p.endsWith(".html") || p.endsWith(".htm") || d.kind === "html"))
  })

  const livePreviewResolved = resolveLivePreviewSrc(previewTarget)

  const activePluginTab = pluginTabs.find((pt) => pt.key === activeTab)
  const activeFileTab = activeTab.startsWith("file:")
    ? openFileTabs.find((ft) => `file:${ft.path.replace(/\\/g, "/")}` === activeTab) ?? null
    : null

  const categoryAgentItems = useMemo(
    () => (agents?.activities ?? []).filter((a) => a.category === agentSubTab),
    [agents, agentSubTab],
  )

  const agentStatusCounts = useMemo(() => {
    let running = 0
    let completed = 0
    let failed = 0
    for (const item of categoryAgentItems) {
      const st = normalizeAgentStatus(item.status)
      if (st === "running") running++
      else if (st === "failed") failed++
      else completed++
    }
    return { all: categoryAgentItems.length, running, completed, failed }
  }, [categoryAgentItems])

  const filteredAgentItems = useMemo(() => {
    const q = agentQuery.trim().toLowerCase()
    return categoryAgentItems.filter((item) => {
      if (agentStatusFilter !== "all" && normalizeAgentStatus(item.status) !== agentStatusFilter) {
        return false
      }
      if (!q) return true
      const hay = [
        item.id,
        item.label,
        item.role || "",
        item.summary || "",
        item.outputPreview || "",
        item.error || "",
        item.taskId || "",
        item.runtimeType || "",
        ...(item.members || []),
      ]
        .join(" ")
        .toLowerCase()
      return hay.includes(q)
    })
  }, [categoryAgentItems, agentQuery, agentStatusFilter])

  return (
    <aside
      style={{ width: isNarrowOverlay ? Math.min(width, Math.max(320, window.innerWidth - 48)) : width }}
      className={cn(
        "flex h-full shrink-0 flex-col border-l border-zinc-200/80 bg-[#FCFCFD] dark:border-zinc-800/85 dark:bg-[#0B0B0D]",
        isNarrowOverlay
          ? "fixed inset-y-0 right-0 z-40 shadow-[0_0_48px_rgba(15,23,42,0.18)] dark:shadow-[0_0_48px_rgba(0,0,0,0.65)]"
          : "relative",
      )}
    >
      {/* Left drag resize handle */}
      <div
        onMouseDown={startDragResize}
        title={t("dock.dragResize")}
        className="absolute inset-y-0 left-0 z-10 w-1.5 cursor-col-resize transition-colors hover:bg-blue-500/45 active:bg-blue-500/70"
      />

      {/* Product-Grade Header (Antigravity / Codex / Claude Desktop Style — zero 7-tab clutter) */}
      <div className="flex h-11 shrink-0 items-center justify-between gap-2 border-b border-zinc-200/80 bg-white px-2.5 dark:border-zinc-800/85 dark:bg-[#0C0C0E]">
        {activeFileTab ? (
          <div className="ai4j-scroll-fade-x flex min-w-0 flex-1 items-center gap-1 overflow-x-auto pr-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
            <Tip content={t("dock.backToList")}>
              <button
                type="button"
                onClick={() => onSelectTab("overview")}
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
              >
                <ChevronLeft className="h-4 w-4" />
              </button>
            </Tip>
            <span className="h-4 w-px shrink-0 bg-zinc-200 dark:bg-zinc-800" />
            {openFileTabs.map((ft) => {
              const norm = ft.path.replace(/\\/g, "/")
              const tabKey = `file:${norm}`
              const isActive = activeTab === tabKey
              const isDiff = ft.viewMode === "diff" && Boolean(sessionFileDiffs[norm] || ft.diffPatch)
              return (
                <div
                  key={tabKey}
                  className={cn(
                    "group/ftab flex shrink-0 items-center gap-1 rounded-lg py-1 pr-1 pl-2 text-[11.5px] transition-colors whitespace-nowrap",
                    isActive
                      ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                      : "text-zinc-500 hover:bg-zinc-50 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-900 dark:hover:text-zinc-200",
                  )}
                >
                  <button
                    type="button"
                    onClick={() => onSelectTab(tabKey)}
                    title={ft.path}
                    className="inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <WorkspaceFileIcon fileName={ft.basename} className="h-3.5 w-3.5" />
                    <span className="max-w-[140px] truncate">{ft.basename}</span>
                    {isDiff && (
                      <span className="text-[10px] font-normal text-blue-600 dark:text-blue-400">
                        (diff)
                      </span>
                    )}
                  </button>
                  {onCloseFileTab && (
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation()
                        onCloseFileTab(ft.path)
                      }}
                      title={t("common.close")}
                      aria-label={`${t("common.close")} ${ft.basename}`}
                      className="rounded p-0.5 text-zinc-400 opacity-70 transition-opacity hover:bg-zinc-200/80 hover:text-zinc-800 hover:opacity-100 dark:hover:bg-zinc-700 dark:hover:text-zinc-100 cursor-pointer"
                    >
                      <X className="h-2.5 w-2.5" />
                    </button>
                  )}
                </div>
              )
            })}
            <Tip content={t("dock.files")}>
              <button
                type="button"
                onClick={() => onSelectTab("files")}
                className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <Plus className="h-3.5 w-3.5" />
              </button>
            </Tip>
          </div>
        ) : hasSecondaryPanelActive ? (
          <div className="flex min-w-0 flex-1 items-center gap-1.5">
            <Tip content={t("dock.backToList")}>
              <button
                type="button"
                onClick={() => onSelectTab("overview")}
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
              >
                <ChevronLeft className="h-4 w-4" />
              </button>
            </Tip>
            <span className="inline-flex min-w-0 items-center gap-1.5 text-[12.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              {secondaryPanelMeta[activeTab]?.icon ?? <Puzzle className="h-3.5 w-3.5 text-blue-500" />}
              <span className="truncate">
                {secondaryPanelMeta[activeTab]?.label ?? activePluginTab?.title ?? activeTab}
              </span>
            </span>
          </div>
        ) : (
          <SegmentedControl<"overview" | "files">
            size="sm"
            value={activeTab === "files" ? "files" : "overview"}
            onValueChange={(next) => onSelectTab(next)}
            options={[
              {
                value: "overview",
                label: t("dock.changes"),
                icon: FileDiff,
                count: modifiedFiles.length > 0 ? modifiedFiles.length : undefined,
              },
              {
                value: "files",
                label: t("dock.files"),
                icon: Folder,
              },
            ]}
          />
        )}

        {/* Compact Right Utility Icons (Tooltip-assisted, zero horizontal crowding) */}
        <div className="flex shrink-0 items-center gap-0.5">
          {openFileTabs.length > 0 && !activeFileTab && (
            <Tip content={openFileTabs[openFileTabs.length - 1].basename}>
              <button
                type="button"
                onClick={() =>
                  onSelectTab(`file:${openFileTabs[openFileTabs.length - 1].path.replace(/\\/g, "/")}`)
                }
                className="flex h-7 w-7 items-center justify-center rounded-lg text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-900 dark:hover:text-zinc-100 dark:text-zinc-400 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <FileCode2 className="h-3.5 w-3.5" />
              </button>
            </Tip>
          )}

          <Tip content={t("dock.preview")}>
            <button
              type="button"
              onClick={() => onSelectTab(activeTab === "preview" ? "overview" : "preview")}
              className={cn(
                "flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                activeTab === "preview"
                  ? "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                  : "text-zinc-400 hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
              )}
            >
              <Globe className="h-3.5 w-3.5" />
            </button>
          </Tip>

          <Tip content={t("dock.sideQuestion")} shortcut={SIDE_QUESTION_SHORTCUT_LABEL}>
            <button
              type="button"
              onClick={() => onSelectTab(activeTab === "side-question" ? "overview" : "side-question")}
              className={cn(
                "relative flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                activeTab === "side-question"
                  ? "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                  : "text-zinc-400 hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
              )}
            >
              <MessageSquareQuote className="h-3.5 w-3.5" />
              {sideQuestionTurns.length > 0 && (
                <span className="absolute top-1 right-1 h-1.5 w-1.5 rounded-full bg-blue-500" />
              )}
            </button>
          </Tip>

          <DropdownMenu>
            <Tip content={t("dock.morePanels")}>
              <DropdownMenuTrigger asChild>
                <button
                  type="button"
                  className={cn(
                    "relative flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                    activeTab === "deliverables" ||
                      activeTab === "jobs" ||
                      activeTab === "agents" ||
                      Boolean(activePluginTab)
                      ? "bg-zinc-100 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                      : "text-zinc-400 hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
                  )}
                >
                  <MoreHorizontal className="h-3.5 w-3.5" />
                  {moreMenuBadgeCount > 0 && (
                    <span className="absolute top-1 right-1 h-1.5 w-1.5 rounded-full bg-emerald-500" />
                  )}
                </button>
              </DropdownMenuTrigger>
            </Tip>
            <DropdownMenuContent align="end" className="w-48">
              <DropdownMenuLabel>{t("dock.morePanels")}</DropdownMenuLabel>
              <DropdownMenuItem onSelect={() => onSelectTab("deliverables")}>
                <FileText className="h-3.5 w-3.5 text-zinc-400" />
                <span className="flex-1">{t("dock.deliverables")}</span>
                {deliverables.length > 0 && (
                  <span className="font-mono text-[11px] text-zinc-400">{deliverables.length}</span>
                )}
                {activeTab === "deliverables" && <Check className="h-3.5 w-3.5 text-blue-500" />}
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => onSelectTab("jobs")}>
                <Terminal className="h-3.5 w-3.5 text-zinc-400" />
                <span className="flex-1">{t("dock.jobs")}</span>
                {jobs.runningCount > 0 && (
                  <span className="font-mono text-[11px] text-amber-600">{jobs.runningCount}</span>
                )}
                {activeTab === "jobs" && <Check className="h-3.5 w-3.5 text-blue-500" />}
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => onSelectTab("agents")}>
                <Users className="h-3.5 w-3.5 text-zinc-400" />
                <span className="flex-1">{t("dock.agents")}</span>
                {totalAgents > 0 && (
                  <span className="font-mono text-[11px] text-zinc-400">{totalAgents}</span>
                )}
                {activeTab === "agents" && <Check className="h-3.5 w-3.5 text-blue-500" />}
              </DropdownMenuItem>
              {pluginTabs.length > 0 && (
                <>
                  <DropdownMenuSeparator />
                  {pluginTabs.map((pt) => (
                    <DropdownMenuItem key={pt.key} onSelect={() => onSelectTab(pt.key)}>
                      <Puzzle className="h-3.5 w-3.5 text-blue-500" />
                      <span className="flex-1 truncate">{pt.title}</span>
                      {activeTab === pt.key && <Check className="h-3.5 w-3.5 text-blue-500" />}
                    </DropdownMenuItem>
                  ))}
                </>
              )}
            </DropdownMenuContent>
          </DropdownMenu>

          <span className="mx-0.5 h-4 w-px bg-zinc-200/80 dark:bg-zinc-800" />

          <Tip content={t("dock.collapseDock")}>
            <button
              type="button"
              onClick={onClose}
              aria-label={t("dock.collapseDock")}
              className="flex h-7 w-7 items-center justify-center rounded-lg text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </Tip>
        </div>
      </div>

      {/* Tab Body */}
      <div
        className={cn(
          "min-h-0 flex-1",
          activeFileTab || activeTab === "side-question" || (activeTab === "agents" && agentsViewMode === "canvas")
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
            treeEntries={treeEntries}
            expandedDirs={expandedDirs}
            treeLoading={treeLoading}
            onToggleDir={(dirPath) => void toggleDir(dirPath)}
            onRefreshTree={() => void loadRootTree()}
            onOpenFile={(p) => onOpenFile(p)}
            onToggleViewMode={(next) => onToggleFileTabMode?.(activeFileTab.path, next)}
            onRefreshFile={() => {
              onRefreshFileTab?.(activeFileTab.path)
              void loadRootTree()
            }}
            onCloseTab={() => onCloseFileTab?.(activeFileTab.path)}
            onOpenInLivePreview={openInLivePreview}
            onOpenInApp={onOpenInApp}
            onQuoteSelection={onQuoteSelection}
            onSideQuestionSelection={onSideQuestionSelection}
            slotRegistry={slotRegistry}
            slotProps={slotProps}
            onDisablePlugin={onDisablePlugin}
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

        {activeTab === "overview" && (() => {
          const q = omniboxQuery.trim()
          const qLower = q.toLowerCase()
          const looksLikeUrlOrHtml =
            /^https?:\/\//i.test(q) ||
            /^(localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1\])(:\d+)?(\/.*)?$/i.test(q) ||
            /\.html?$/i.test(q)
          const totalAdded = modifiedFiles.reduce((acc, f) => acc + (f.added || 0), 0)
          const totalRemoved = modifiedFiles.reduce((acc, f) => acc + (f.removed || 0), 0)
          const allAgentItems = agents?.activities ?? []
          const matchedDeliverables = q
            ? deliverables.filter(
                (d) =>
                  d.title.toLowerCase().includes(qLower) ||
                  (d.path || "").toLowerCase().includes(qLower),
              )
            : deliverables.slice(0, 4)
          const matchedAgents = q
            ? allAgentItems.filter((a) =>
                [a.label, a.role, a.summary, a.id].filter(Boolean).join(" ").toLowerCase().includes(qLower),
              )
            : allAgentItems.slice(0, 4)
          const matchedJobs = q
            ? (jobs.jobs ?? []).filter(
                (j) =>
                  j.command.toLowerCase().includes(qLower) || j.jobId.toLowerCase().includes(qLower),
              )
            : (jobs.jobs ?? []).slice(0, 3)

          const handleOmniboxSubmit = () => {
            if (!q) return
            if (looksLikeUrlOrHtml) {
              openInLivePreview(q)
              return
            }
            if (omniboxFiles.length > 0) {
              onOpenFile(omniboxFiles[0].path)
              return
            }
            if (matchedDeliverables.length > 0) {
              onSelectDeliverable(matchedDeliverables[0])
              onSelectTab("deliverables")
              return
            }
            if (matchedAgents.length > 0) {
              onSelectTab("agents")
              return
            }
            if (matchedJobs.length > 0) {
              void inspectJob(matchedJobs[0])
              onSelectTab("jobs")
            }
          }

          return (
            <div className="space-y-4 p-3.5">
              {/* Sleek Compact Search / Preview Launcher */}
              <div className="flex h-8.5 items-center gap-2 rounded-xl border border-zinc-200/90 bg-white px-2.5 transition-all focus-within:border-blue-400 focus-within:ring-2 focus-within:ring-blue-500/12 dark:border-zinc-800 dark:bg-zinc-900/90 dark:focus-within:border-blue-500">
                <Search className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                <input
                  type="text"
                  value={omniboxQuery}
                  onChange={(e) => setOmniboxQuery(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") {
                      e.preventDefault()
                      handleOmniboxSubmit()
                    } else if (e.key === "Escape" && omniboxQuery) {
                      setOmniboxQuery("")
                    }
                  }}
                  placeholder={t("dock.searchFilesPlaceholder")}
                  className="min-w-0 flex-1 bg-transparent text-[12px] text-zinc-800 placeholder:text-zinc-400 focus:outline-none dark:text-zinc-100 dark:placeholder:text-zinc-500"
                />
                {omniboxSearching ? (
                  <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-zinc-400" />
                ) : omniboxQuery ? (
                  <button
                    type="button"
                    onClick={() => setOmniboxQuery("")}
                    className="rounded-full p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                    title={t("common.clearSearch")}
                  >
                    <X className="h-3 w-3" />
                  </button>
                ) : null}
              </div>

              {q ? (
                <div className="space-y-3">
                  {looksLikeUrlOrHtml && (
                    <button
                      type="button"
                      onClick={() => openInLivePreview(q)}
                      className="flex w-full items-center gap-2.5 rounded-xl border border-blue-200/80 bg-blue-50/70 px-3 py-2 text-left text-[12.5px] font-medium text-blue-700 transition-colors hover:bg-blue-100/70 dark:border-blue-900/70 dark:bg-blue-500/12 dark:text-blue-300 cursor-pointer"
                    >
                      <Globe className="h-4 w-4 shrink-0" />
                      <span className="min-w-0 flex-1 truncate">{t("dock.openInPreview", { target: q })}</span>
                      <ExternalLink className="h-3.5 w-3.5 shrink-0 opacity-70" />
                    </button>
                  )}

                  {omniboxFiles.length > 0 && (
                    <div>
                      <div className="mb-1 px-1.5 text-[11px] font-medium text-zinc-400">
                        {t("rightDock.overview.workspaceFilesCount", { count: omniboxFiles.length })}
                      </div>
                      <div className="space-y-0.5">
                        {omniboxFiles.map((f) => (
                          <button
                            key={f.path}
                            type="button"
                            onClick={() => {
                              onOpenFile(f.path)
                            }}
                            className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/75 cursor-pointer"
                          >
                            <WorkspaceFileIcon fileName={f.path} className="h-3.5 w-3.5 shrink-0" />
                            <span className="min-w-0 flex-1 truncate font-mono text-[11.5px]">
                              <HighlightText text={f.path} query={q} />
                            </span>
                          </button>
                        ))}
                      </div>
                    </div>
                  )}

                  {matchedDeliverables.length > 0 && (
                    <div>
                      <div className="mb-1 px-1.5 text-[11px] font-medium text-zinc-400">
                        {t("rightDock.overview.deliverablesCount", { count: matchedDeliverables.length })}
                      </div>
                      <div className="space-y-0.5">
                        {matchedDeliverables.map((d) => (
                          <button
                            key={d.id}
                            type="button"
                            onClick={() => {
                              onSelectDeliverable(d)
                              onSelectTab("deliverables")
                            }}
                            className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/75 cursor-pointer"
                          >
                            <FileText className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                            <span className="min-w-0 flex-1 truncate">
                              <HighlightText text={d.title} query={q} />
                            </span>
                          </button>
                        ))}
                      </div>
                    </div>
                  )}

                  {matchedAgents.length > 0 && (
                    <div>
                      <div className="mb-1 px-1.5 text-[11px] font-medium text-zinc-400">
                        {t("rightDock.overview.subagentsCount", { count: matchedAgents.length })}
                      </div>
                      <div className="space-y-0.5">
                        {matchedAgents.map((a) => (
                          <button
                            key={a.id}
                            type="button"
                            onClick={() => onSelectTab("agents")}
                            className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/75 cursor-pointer"
                          >
                            <Bot className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                            <span className="min-w-0 flex-1 truncate">
                              <HighlightText text={a.label || a.role || a.id} query={q} />
                            </span>
                          </button>
                        ))}
                      </div>
                    </div>
                  )}

                  {matchedJobs.length > 0 && (
                    <div>
                      <div className="mb-1 px-1.5 text-[11px] font-medium text-zinc-400">
                        {t("rightDock.overview.jobsCount", { count: matchedJobs.length })}
                      </div>
                      <div className="space-y-0.5">
                        {matchedJobs.map((j) => (
                          <button
                            key={j.jobId}
                            type="button"
                            onClick={() => {
                              void inspectJob(j)
                              onSelectTab("jobs")
                            }}
                            className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/75 cursor-pointer"
                          >
                            <Terminal className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                            <span className="min-w-0 flex-1 truncate font-mono text-[11.5px]">
                              <HighlightText text={j.command} query={q} />
                            </span>
                          </button>
                        ))}
                      </div>
                    </div>
                  )}

                  {!omniboxSearching &&
                    !looksLikeUrlOrHtml &&
                    omniboxFiles.length === 0 &&
                    matchedDeliverables.length === 0 &&
                    matchedAgents.length === 0 &&
                    matchedJobs.length === 0 && (
                      <div className="rounded-xl border border-dashed border-zinc-200 px-4 py-6 text-center text-[12px] text-zinc-400 dark:border-zinc-800">
                        {t("rightDock.overview.noSearchResults", { query: q })}
                      </div>
                    )}
                </div>
              ) : (
                <>
                  {/* Codex / Antigravity Session Changes Card */}
                  <div className="rounded-2xl border border-zinc-200/85 bg-white dark:border-zinc-800/80 dark:bg-zinc-900/60">
                    <div className="flex items-center justify-between border-b border-zinc-100 px-3.5 py-2.5 dark:border-zinc-800/80">
                      <span className="inline-flex items-center gap-1.5 text-[12px] font-semibold text-zinc-800 dark:text-zinc-200">
                        <FileDiff className="h-3.5 w-3.5 text-blue-500" />
                        <span>{t("dock.modifiedFilesTitle")}</span>
                        <span className="font-mono text-[11px] font-normal text-zinc-400">
                          {modifiedFiles.length}
                        </span>
                      </span>
                      {modifiedFiles.length > 0 && (
                        <span className="font-mono text-[11px] tabular-nums">
                          <span className="text-emerald-600 dark:text-emerald-400">+{totalAdded}</span>{" "}
                          <span className="text-rose-500">-{totalRemoved}</span>
                        </span>
                      )}
                    </div>
                    {modifiedFiles.length === 0 ? (
                      <div className="px-4 py-7 text-center">
                        <div className="text-[12.5px] font-medium text-zinc-600 dark:text-zinc-300">
                          {t("dock.noModifiedFiles")}
                        </div>
                        <p className="mt-1 text-[11.5px] leading-relaxed text-zinc-400">
                          {t("dock.noModifiedHint")}
                        </p>
                      </div>
                    ) : (
                      <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
                        {modifiedFiles.map((mf) => {
                          const norm = mf.path.replace(/\\/g, "/")
                          const parts = norm.split("/")
                          const base = parts.pop() || norm
                          const dir = parts.join("/")
                          const isReviewed = Boolean(reviewedPaths[norm])
                          return (
                            <div
                              key={mf.path}
                              className="group flex items-center justify-between gap-2 px-3 py-2 text-[12px] transition-colors hover:bg-zinc-50/90 dark:hover:bg-zinc-800/45"
                            >
                              <button
                                type="button"
                                onClick={() => onOpenFile(mf.path, { preferDiff: true })}
                                title={mf.path}
                                className="flex min-w-0 flex-1 items-center gap-2 text-left cursor-pointer"
                              >
                                <WorkspaceFileIcon fileName={base} className="h-3.5 w-3.5 shrink-0" />
                                <div className="min-w-0 flex-1">
                                  <div className="truncate font-medium text-zinc-800 group-hover:text-blue-600 dark:text-zinc-100 dark:group-hover:text-blue-400">
                                    {base}
                                  </div>
                                  {dir && (
                                    <div className="truncate font-mono text-[10px] text-zinc-400">
                                      {dir}
                                    </div>
                                  )}
                                </div>
                              </button>
                              <div className="flex shrink-0 items-center gap-1.5">
                                <span className="font-mono text-[10.5px] tabular-nums">
                                  {mf.added > 0 && (
                                    <span className="text-emerald-600 dark:text-emerald-400">+{mf.added}</span>
                                  )}
                                  {mf.added > 0 && mf.removed > 0 && " "}
                                  {mf.removed > 0 && <span className="text-rose-500">-{mf.removed}</span>}
                                </span>
                                <Tip content={t("dock.reviewed")}>
                                  <button
                                    type="button"
                                    onClick={() =>
                                      setReviewedPaths((prev) => ({ ...prev, [norm]: !prev[norm] }))
                                    }
                                    className={cn(
                                      "rounded p-0.5 transition-colors cursor-pointer",
                                      isReviewed
                                        ? "text-emerald-500"
                                        : "text-zinc-300 opacity-0 hover:text-zinc-600 group-hover:opacity-100 dark:text-zinc-600",
                                    )}
                                  >
                                    <CheckCircle2 className="h-3.5 w-3.5" />
                                  </button>
                                </Tip>
                              </div>
                            </div>
                          )
                        })}
                      </div>
                    )}
                  </div>

                  {/* Active Goal summary if present */}
                  {activeGoal && (
                    <div className="border-t border-zinc-100 pt-3 dark:border-zinc-800/80">
                      <div className="mb-1.5 px-2 text-[11.5px] font-medium text-zinc-400">
                        {t("rightDock.overview.activeGoal")}
                      </div>
                      <div className="flex items-start gap-2 rounded-xl bg-zinc-50/90 px-2.5 py-2 text-[12px] text-zinc-700 dark:bg-zinc-900/70 dark:text-zinc-200">
                        <Target className="mt-0.5 h-3.5 w-3.5 shrink-0 text-blue-500" />
                        <span className="min-w-0 flex-1 leading-snug">{activeGoal.title}</span>
                      </div>
                    </div>
                  )}

                  {/* Deliverables / Artifacts Section */}
                  <div className="border-t border-zinc-100 pt-3 dark:border-zinc-800/80">
                    <div className="mb-1.5 flex items-center justify-between px-2">
                      <span className="text-[11.5px] font-medium text-zinc-400">
                        {t("dock.deliverables")} <span className="ml-1 font-mono">{deliverables.length}</span>
                      </span>
                      {deliverables.length > 0 && (
                        <button
                          type="button"
                          onClick={() => onSelectTab("deliverables")}
                          className="text-[11px] text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                        >
                          {t("rightDock.overview.viewAll")}
                        </button>
                      )}
                    </div>
                    {matchedDeliverables.length > 0 ? (
                      <div className="space-y-0.5">
                        {matchedDeliverables.map((d) => (
                          <button
                            key={d.id}
                            type="button"
                            onClick={() => {
                              onSelectDeliverable(d)
                              onSelectTab("deliverables")
                            }}
                            className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
                          >
                            <FileText className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                            <span className="min-w-0 flex-1 truncate">{d.title}</span>
                          </button>
                        ))}
                      </div>
                    ) : (
                      <div className="px-2.5 py-1 text-[12px] text-zinc-400">
                        {t("rightDock.overview.deliverablesEmpty")}
                      </div>
                    )}
                  </div>

                  {/* Subagents Section */}
                  <div className="border-t border-zinc-100 pt-3 dark:border-zinc-800/80">
                    <div className="mb-1.5 flex items-center justify-between px-2">
                      <span className="text-[11.5px] font-medium text-zinc-400">
                        {t("rightDock.overview.subagentsLabel")} <span className="ml-1 font-mono">{totalAgents}</span>
                      </span>
                      {totalAgents > 0 && (
                        <button
                          type="button"
                          onClick={() => onSelectTab("agents")}
                          className="text-[11px] text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                        >
                          {t("rightDock.overview.viewAll")}
                        </button>
                      )}
                    </div>
                    {matchedAgents.length > 0 ? (
                      <div className="space-y-0.5">
                        {matchedAgents.map((a) => {
                          const st = normalizeAgentStatus(a.status)
                          return (
                            <button
                              key={a.id}
                              type="button"
                              onClick={() => onSelectTab("agents")}
                              className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
                            >
                              {st === "running" ? (
                                <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                              ) : st === "failed" ? (
                                <XCircle className="h-3.5 w-3.5 shrink-0 text-rose-500" />
                              ) : (
                                <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                              )}
                              <span className="min-w-0 flex-1 truncate">
                                {a.label || a.role || a.id}
                              </span>
                            </button>
                          )
                        })}
                      </div>
                    ) : (
                      <div className="px-2.5 py-1 text-[12px] text-zinc-400">
                        {t("rightDock.overview.subagentsEmpty")}
                      </div>
                    )}
                  </div>

                  {/* Background Tasks Section */}
                  <div className="border-t border-zinc-100 pt-3 dark:border-zinc-800/80">
                    <div className="mb-1.5 flex items-center justify-between px-2">
                      <span className="text-[11.5px] font-medium text-zinc-400">
                        {t("dock.jobs")} <span className="ml-1 font-mono">{jobs.totalCount}</span>
                      </span>
                      {jobs.totalCount > 0 && (
                        <button
                          type="button"
                          onClick={() => onSelectTab("jobs")}
                          className="text-[11px] text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                        >
                          {t("rightDock.overview.viewAll")}
                        </button>
                      )}
                    </div>
                    {matchedJobs.length > 0 ? (
                      <div className="space-y-0.5">
                        {matchedJobs.map((j) => (
                          <button
                            key={j.jobId}
                            type="button"
                            onClick={() => {
                              void inspectJob(j)
                              onSelectTab("jobs")
                            }}
                            className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12px] text-zinc-700 transition-colors hover:bg-zinc-100/90 dark:text-zinc-200 dark:hover:bg-zinc-800/80 cursor-pointer"
                          >
                            <Terminal
                              className={cn(
                                "h-3.5 w-3.5 shrink-0",
                                j.status === "running" ? "text-blue-500" : "text-zinc-400",
                              )}
                            />
                            <span className="min-w-0 flex-1 truncate font-mono text-[11.5px]">
                              {j.command}
                            </span>
                          </button>
                        ))}
                      </div>
                    ) : (
                      <div className="px-2.5 py-1 text-[12px] text-zinc-400">
                        {t("rightDock.overview.jobsEmpty")}
                      </div>
                    )}
                  </div>
                </>
              )}
            </div>
          )
        })()}

        {activeTab === "files" && (
          <div className="flex h-full flex-col">
            {modifiedFiles.length > 0 && (() => {
              const reviewedCount = modifiedFiles.filter((f) => Boolean(reviewedPaths[f.path])).length
              const totalAdded = modifiedFiles.reduce((sum, f) => sum + (f.added || 0), 0)
              const totalRemoved = modifiedFiles.reduce((sum, f) => sum + (f.removed || 0), 0)
              return (
              <div className="border-b border-zinc-100 bg-zinc-50/70 px-2.5 py-2 dark:border-zinc-800/80 dark:bg-zinc-900/40">
                <div className="mb-1.5 flex items-center justify-between gap-2 text-[10.5px]">
                  <span className="font-medium text-zinc-500 dark:text-zinc-400">
                    {t("rightDock.files.sessionChangesReviewed", {
                      reviewed: reviewedCount,
                      total: modifiedFiles.length,
                    })}
                  </span>
                  <span className="shrink-0 font-mono text-[10px]">
                    <span className="text-emerald-600 dark:text-emerald-400">+{totalAdded}</span>{" "}
                    <span className="text-rose-500">-{totalRemoved}</span>
                  </span>
                </div>
                <div className="max-h-36 space-y-0.5 overflow-y-auto">
                  {modifiedFiles.map((mf) => {
                    const reviewed = Boolean(reviewedPaths[mf.path])
                    const copied = copiedPath === mf.path
                    return (
                      <div
                        key={mf.path}
                        className={cn(
                          "group flex items-center gap-1.5 rounded px-1.5 py-1 transition-colors hover:bg-zinc-200/60 dark:hover:bg-zinc-800",
                          reviewed && "opacity-55",
                        )}
                      >
                        <button
                          type="button"
                          onClick={(e) => {
                            e.stopPropagation()
                            setReviewedPaths((prev) => ({ ...prev, [mf.path]: !prev[mf.path] }))
                          }}
                          title={reviewed ? t("rightDock.files.unmarkReviewed") : t("rightDock.files.markReviewed")}
                          aria-label={
                            reviewed
                              ? t("rightDock.files.unmarkReviewedAria", { path: mf.path })
                              : t("rightDock.files.markReviewedAria", { path: mf.path })
                          }
                          className={cn(
                            "flex h-4 w-4 shrink-0 items-center justify-center rounded border transition-colors cursor-pointer",
                            reviewed
                              ? "border-emerald-500 bg-emerald-500 text-white dark:border-emerald-500 dark:bg-emerald-600"
                              : "border-zinc-300 bg-white text-transparent hover:border-zinc-400 dark:border-zinc-700 dark:bg-zinc-900 dark:hover:border-zinc-500",
                          )}
                        >
                          <Check className="h-2.5 w-2.5 stroke-[3]" />
                        </button>
                        <button
                          type="button"
                          onClick={() => onOpenFile(mf.path)}
                          title={mf.path}
                          className="flex min-w-0 flex-1 items-center justify-between gap-2 text-left font-mono text-[11px] cursor-pointer"
                        >
                          <span
                            className={cn(
                              "truncate text-zinc-700 dark:text-zinc-200",
                              reviewed && "line-through decoration-zinc-400/70",
                            )}
                          >
                            {mf.path}
                          </span>
                          <span className="shrink-0 text-[10px]">
                            <span className="text-emerald-600 dark:text-emerald-400">+{mf.added}</span>{" "}
                            <span className="text-rose-500">-{mf.removed}</span>
                          </span>
                        </button>
                        <button
                          type="button"
                          onClick={(e) => {
                            e.stopPropagation()
                            void navigator.clipboard?.writeText(mf.path)
                            setCopiedPath(mf.path)
                            window.setTimeout(() => {
                              setCopiedPath((cur) => (cur === mf.path ? null : cur))
                            }, 1500)
                          }}
                          title={t("dock.copyPath")}
                          aria-label={t("rightDock.files.copyPathAria", { path: mf.path })}
                          className={cn(
                            "shrink-0 rounded p-0.5 text-zinc-400 transition-opacity hover:bg-zinc-200/80 hover:text-zinc-700 dark:hover:bg-zinc-700 dark:hover:text-zinc-200 cursor-pointer",
                            copied ? "opacity-100 text-emerald-600 dark:text-emerald-400" : "opacity-0 group-hover:opacity-100 focus:opacity-100",
                          )}
                        >
                          {copied ? <Check className="h-3 w-3" /> : <Copy className="h-3 w-3" />}
                        </button>
                      </div>
                    )
                  })}
                </div>
              </div>
              )
            })()}
            <div className="flex items-center gap-1.5 border-b border-zinc-100 px-2.5 py-2 dark:border-zinc-800/80">
              <Search className="h-3.5 w-3.5 text-zinc-400" />
              <input
                value={fileFilter}
                onChange={(e) => setFileFilter(e.target.value)}
                placeholder={t("rightDock.files.filterPlaceholder")}
                className="w-full bg-transparent text-xs outline-none placeholder:text-zinc-400"
              />
              <button
                type="button"
                onClick={() => void loadRootTree()}
                title={t("rightDock.files.refreshTree")}
                className="rounded p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800"
              >
                <RefreshCw className={cn("h-3 w-3", treeLoading && "animate-spin")} />
              </button>
            </div>
            <div className="flex-1 overflow-y-auto p-1.5">
              {treeEntries.length === 0 ? (
                <div className="p-4 text-center text-xs text-zinc-400">
                  {treeLoading ? t("rightDock.files.loadingWorkspace") : t("rightDock.files.noFiles")}
                </div>
              ) : (
                renderTreeNodes(treeEntries)
              )}
            </div>
          </div>
        )}

        {activeTab === "deliverables" && (
          <div className="flex h-full flex-col">
            {deliverables.length > 0 && (
              <div className="flex items-center gap-1 overflow-x-auto border-b border-zinc-100 px-2.5 py-1.5 dark:border-zinc-800/80">
                {deliverables.map((d) => (
                  <button
                    key={d.id}
                    type="button"
                    onClick={() => onSelectDeliverable(d)}
                    className={cn(
                      "rounded-md px-2 py-0.5 text-[11px] whitespace-nowrap transition-colors cursor-pointer",
                      selectedDeliverable?.id === d.id
                        ? "bg-blue-50 font-medium text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                        : "bg-zinc-100 text-zinc-600 hover:bg-zinc-200/70 dark:hover:bg-white/[0.07] dark:bg-zinc-800 dark:text-zinc-300",
                    )}
                  >
                    {d.kind === "plan" ? t("rightDock.deliverables.planPrefix") : ""}
                    {d.title}
                  </button>
                ))}
              </div>
            )}
            <div className="flex-1 overflow-y-auto p-3">
              {selectedDeliverable ? (
                (() => {
                  const meta = resolveArtifactMeta(selectedDeliverable)
                  const rawUrl = selectedDeliverable.path
                    ? client.resolveRawFileUrl(selectedDeliverable.path, false)
                    : null
                  const downloadUrl = selectedDeliverable.path
                    ? client.resolveRawFileUrl(selectedDeliverable.path, true)
                    : null
                  const sizeLabel = formatFileSize(selectedDeliverable.sizeBytes)
                  const isHtmlDeliverable = Boolean(
                    selectedDeliverable.path &&
                      (/\.(html?|xhtml)$/i.test(selectedDeliverable.path) ||
                        docPreview?.kind === "html" ||
                        meta.kind === "html"),
                  )
                  return (
                    <div className="space-y-3">
                      <div className="flex items-start justify-between gap-2 border-b border-zinc-100 pb-2.5 dark:border-zinc-800">
                        <div className="min-w-0">
                          <div className="flex items-center gap-1.5">
                            <span
                              className={cn(
                                "shrink-0 rounded border px-1.5 py-0 text-[10px] font-semibold leading-4",
                                meta.accentClass,
                              )}
                            >
                              {meta.badge}
                            </span>
                            <span className="truncate text-xs font-semibold text-zinc-900 dark:text-zinc-100">
                              {selectedDeliverable.title}
                            </span>
                          </div>
                          <div className="mt-1 flex items-center gap-1.5 text-[11px] text-zinc-500">
                            {sizeLabel && <span className="font-mono">{sizeLabel}</span>}
                            {sizeLabel && selectedDeliverable.path && <span>·</span>}
                            {selectedDeliverable.path && (
                              <span className="truncate font-mono">{selectedDeliverable.path}</span>
                            )}
                          </div>
                        </div>
                        <div className="flex shrink-0 items-center gap-1">
                          {isHtmlDeliverable && selectedDeliverable.path && (
                            <button
                              type="button"
                              onClick={() => openInLivePreview(selectedDeliverable.path!)}
                              className="inline-flex items-center gap-1 rounded border border-blue-200 bg-blue-50/80 px-2 py-0.5 text-[11px] font-medium text-blue-700 hover:bg-blue-100 dark:border-blue-800/80 dark:bg-blue-500/16 dark:text-blue-300 dark:hover:bg-blue-900/60 cursor-pointer"
                            >
                              <Globe className="h-3 w-3" />
                              <span>{t("rightDock.deliverables.openInPreview")}</span>
                            </button>
                          )}
                          {downloadUrl && (
                            <a
                              href={downloadUrl}
                              download={selectedDeliverable.title}
                              className="inline-flex items-center gap-1 rounded border border-zinc-200 px-2 py-0.5 text-[11px] text-zinc-600 hover:bg-zinc-50 dark:border-zinc-700 dark:text-zinc-300 dark:hover:bg-zinc-800"
                            >
                              <Download className="h-3 w-3" />
                              <span>{t("rightDock.deliverables.download")}</span>
                            </a>
                          )}
                          {selectedDeliverable.path &&
                            !["pdf", "ppt", "doc", "sheet", "image"].includes(meta.kind) && (
                              <button
                                type="button"
                                onClick={() => onOpenFile(selectedDeliverable.path!)}
                                className="rounded border border-zinc-200 px-2 py-0.5 text-[11px] text-zinc-600 hover:bg-zinc-50 dark:hover:bg-white/[0.07] dark:border-zinc-700 dark:text-zinc-300 cursor-pointer"
                              >
                                {t("dock.viewCode")}
                              </button>
                            )}
                        </div>
                      </div>

                      {docPreviewLoading ? (
                        <div className="flex h-40 items-center justify-center gap-2 text-xs text-zinc-400">
                          <Loader2 className="h-4 w-4 animate-spin" />
                          <span>{t("rightDock.deliverables.parsingPreview")}</span>
                        </div>
                      ) : docPreview?.kind === "pptx" && docPreview.slides && docPreview.slides.length > 0 ? (
                        (() => {
                          const slides = docPreview.slides
                          const safeIdx = Math.min(activeSlideIdx, slides.length - 1)
                          const cur = slides[safeIdx]
                          return (
                            <div className="space-y-2.5">
                              <div className="flex items-center justify-between text-[11px] text-zinc-500">
                                <span>
                                  {t("rightDock.deliverables.slideCounter", {
                                    current: safeIdx + 1,
                                    total: slides.length,
                                  })}
                                </span>
                                <div className="flex items-center gap-1">
                                  <button
                                    type="button"
                                    disabled={safeIdx <= 0}
                                    onClick={() => setActiveSlideIdx((i) => Math.max(0, i - 1))}
                                    className="rounded border border-zinc-200 p-1 text-zinc-600 hover:bg-zinc-100 dark:hover:bg-white/[0.07] disabled:opacity-35 dark:border-zinc-700 dark:text-zinc-300 cursor-pointer"
                                  >
                                    <ChevronLeft className="h-3.5 w-3.5" />
                                  </button>
                                  <button
                                    type="button"
                                    disabled={safeIdx >= slides.length - 1}
                                    onClick={() => setActiveSlideIdx((i) => Math.min(slides.length - 1, i + 1))}
                                    className="rounded border border-zinc-200 p-1 text-zinc-600 hover:bg-zinc-100 dark:hover:bg-white/[0.07] disabled:opacity-35 dark:border-zinc-700 dark:text-zinc-300 cursor-pointer"
                                  >
                                    <ChevronRight className="h-3.5 w-3.5" />
                                  </button>
                                </div>
                              </div>
                              {/* Active 16:9 Slide Canvas */}
                              <div className="min-h-[210px] rounded-xl border border-orange-200/70 bg-gradient-to-br from-white via-orange-50/20 to-zinc-50 p-4 shadow-xs dark:border-orange-900/50 dark:from-zinc-900 dark:via-zinc-900 dark:to-zinc-950">
                                <div className="mb-2 flex items-center justify-between">
                                  <span className="rounded bg-orange-100 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-orange-700 dark:bg-orange-500/16 dark:text-orange-300">
                                    SLIDE {cur.index}
                                  </span>
                                </div>
                                <div className="text-[14px] font-semibold leading-snug text-zinc-900 dark:text-zinc-100">
                                  {cur.title}
                                </div>
                                {cur.bullets.length > 0 && (
                                  <ul className="mt-2.5 space-y-1.5 text-[12px] leading-relaxed text-zinc-700 dark:text-zinc-300">
                                    {cur.bullets.map((b, bi) => (
                                      <li key={bi} className="flex items-start gap-1.5">
                                        <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-orange-400" />
                                        <span>{b}</span>
                                      </li>
                                    ))}
                                  </ul>
                                )}
                              </div>
                              {cur.notes && (
                                <div className="rounded-lg bg-zinc-50 px-2.5 py-2 text-[11px] text-zinc-500 dark:bg-zinc-900/70 dark:text-zinc-400">
                                  <span className="font-medium text-zinc-600 dark:text-zinc-300">
                                    {t("rightDock.deliverables.speakerNotes")}
                                  </span>
                                  {cur.notes}
                                </div>
                              )}
                              {/* Slide Thumbnail Strip */}
                              {slides.length > 1 && (
                                <div className="flex gap-1.5 overflow-x-auto pb-1">
                                  {slides.map((s, si) => (
                                    <button
                                      key={s.index}
                                      type="button"
                                      onClick={() => setActiveSlideIdx(si)}
                                      className={cn(
                                        "w-28 shrink-0 rounded-lg border p-1.5 text-left transition-colors cursor-pointer",
                                        si === safeIdx
                                          ? "border-orange-400 bg-orange-50/70 dark:border-orange-600 dark:bg-orange-500/12"
                                          : "border-zinc-200/80 bg-white hover:border-zinc-300 dark:hover:border-white/[0.16] dark:border-zinc-800 dark:bg-zinc-900",
                                      )}
                                    >
                                      <div className="font-mono text-[9.5px] text-zinc-400">#{s.index}</div>
                                      <div className="truncate text-[11px] font-medium text-zinc-700 dark:text-zinc-200">
                                        {s.title}
                                      </div>
                                    </button>
                                  ))}
                                </div>
                              )}
                            </div>
                          )
                        })()
                      ) : docPreview?.kind === "docx" && docPreview.blocks && docPreview.blocks.length > 0 ? (
                        <div className="space-y-2.5 rounded-xl border border-zinc-200/80 bg-white p-3.5 text-[12.5px] leading-relaxed dark:border-zinc-800 dark:bg-zinc-900/70">
                          {docPreview.blocks.map((blk, bi) =>
                            blk.type === "heading" ? (
                              <div key={bi} className="pt-1 text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
                                {blk.text}
                              </div>
                            ) : blk.type === "table" && blk.rows ? (
                              <div key={bi} className="overflow-x-auto rounded-lg border border-zinc-200/80 dark:border-zinc-800">
                                <table className="w-full border-collapse text-[11px]">
                                  <tbody>
                                    {blk.rows.map((row, ri) => (
                                      <tr
                                        key={ri}
                                        className={ri === 0 ? "bg-zinc-50 font-medium dark:bg-zinc-800/70" : "border-t border-zinc-100 dark:border-zinc-800"}
                                      >
                                        {row.map((cell, ci) => (
                                          <td key={ci} className="px-2 py-1 text-zinc-700 dark:text-zinc-300">
                                            {cell}
                                          </td>
                                        ))}
                                      </tr>
                                    ))}
                                  </tbody>
                                </table>
                              </div>
                            ) : (
                              <p key={bi} className="text-zinc-700 dark:text-zinc-300">
                                {blk.text}
                              </p>
                            ),
                          )}
                        </div>
                      ) : (docPreview?.kind === "xlsx" || docPreview?.kind === "csv") &&
                        docPreview.sheets &&
                        docPreview.sheets.length > 0 ? (
                        (() => {
                          const sheets = docPreview.sheets
                          const safeIdx = Math.min(activeSheetIdx, sheets.length - 1)
                          const sheet = sheets[safeIdx]
                          return (
                            <div className="space-y-2">
                              {sheets.length > 1 && (
                                <div className="flex gap-1 overflow-x-auto">
                                  {sheets.map((s, si) => (
                                    <button
                                      key={s.name}
                                      type="button"
                                      onClick={() => setActiveSheetIdx(si)}
                                      className={cn(
                                        "rounded-md px-2 py-0.5 text-[11px] cursor-pointer",
                                        si === safeIdx
                                          ? "bg-emerald-50 font-medium text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300"
                                          : "bg-zinc-100 text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300",
                                      )}
                                    >
                                      {s.name}
                                    </button>
                                  ))}
                                </div>
                              )}
                              <div className="max-h-[500px] overflow-auto rounded-lg border border-zinc-200/80 dark:border-zinc-800">
                                <table className="w-full border-collapse text-[11px]">
                                  <tbody>
                                    {sheet.rows.map((row, ri) => (
                                      <tr
                                        key={ri}
                                        className={ri === 0 ? "sticky top-0 bg-zinc-100 font-semibold dark:bg-zinc-800" : "border-t border-zinc-100 dark:border-zinc-800/80"}
                                      >
                                        {row.map((cell, ci) => (
                                          <td key={ci} className="whitespace-nowrap px-2 py-1 text-zinc-700 dark:text-zinc-300">
                                            {cell}
                                          </td>
                                        ))}
                                      </tr>
                                    ))}
                                  </tbody>
                                </table>
                              </div>
                            </div>
                          )
                        })()
                      ) : (docPreview?.kind === "pdf" || (meta.kind === "pdf" && (selectedDeliverable.path || "").toLowerCase().endsWith(".pdf"))) && rawUrl ? (
                        <iframe
                          src={rawUrl}
                          title={selectedDeliverable.title}
                          className="h-[580px] w-full rounded-xl border border-zinc-200/80 bg-zinc-50 dark:border-zinc-800 dark:bg-zinc-900"
                        />
                      ) : (docPreview?.kind === "image" || meta.kind === "image") && rawUrl ? (
                        <div className="flex flex-col items-center gap-2">
                          <img
                            src={rawUrl}
                            alt={selectedDeliverable.title}
                            onClick={() =>
                              onZoomImage?.({
                                src: rawUrl,
                                name: selectedDeliverable.title,
                                path: selectedDeliverable.path,
                                downloadUrl: downloadUrl ?? undefined,
                              })
                            }
                            className="max-h-[480px] w-auto max-w-full cursor-zoom-in rounded-xl border border-zinc-200/80 object-contain shadow-2xs dark:border-zinc-800"
                          />
                          {selectedDeliverable.summary && (
                            <div className="text-[11.5px] text-zinc-500">{selectedDeliverable.summary}</div>
                          )}
                        </div>
                      ) : (docPreview?.kind === "html" || meta.kind === "html") && rawUrl ? (
                        <iframe
                          src={rawUrl}
                          sandbox="allow-scripts"
                          title={selectedDeliverable.title}
                          className="h-[540px] w-full rounded-xl border border-zinc-200/80 bg-white dark:border-zinc-800"
                        />
                      ) : ((selectedDeliverable.path && /\.(mmd|mermaid)$/i.test(selectedDeliverable.path)) ||
                          selectedDeliverable.kind === "diagram") &&
                        (docPreview?.content || selectedDeliverable.content) ? (
                        <MermaidDiagramBlock
                          source={docPreview?.content || selectedDeliverable.content || ""}
                          title={selectedDeliverable.title}
                        />
                      ) : docPreview?.content ? (
                        <div className="prose prose-xs max-w-none dark:prose-invert">
                          <MarkdownRenderer
                            content={docPreview.content}
                            resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
                            onImageClick={(info) =>
                              onZoomImage?.({
                                ...info,
                                downloadUrl: info.path ? client.resolveRawFileUrl(info.path, true) : undefined,
                              })
                            }
                          />
                        </div>
                      ) : ["ppt", "doc", "sheet"].includes(meta.kind) ? (
                        <div className="space-y-3">
                          <div className="rounded-xl border border-zinc-200/80 bg-zinc-50/80 p-4 text-center dark:border-zinc-800 dark:bg-zinc-900/60">
                            <div
                              className={cn(
                                "mx-auto mb-2 flex h-12 w-12 items-center justify-center rounded-2xl",
                                meta.iconBgClass,
                              )}
                            >
                              {meta.icon}
                            </div>
                            <div className="text-xs font-semibold text-zinc-800 dark:text-zinc-100">
                              {selectedDeliverable.title}
                            </div>
                            <div className="mt-1 text-[11px] text-zinc-500">
                              {selectedDeliverable.summary ||
                                t("rightDock.deliverables.generatedArtifact", { badge: meta.badge })}
                            </div>
                            {downloadUrl && (
                              <a
                                href={downloadUrl}
                                download={selectedDeliverable.title}
                                className="mt-3 inline-flex items-center gap-1.5 rounded-lg bg-blue-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-blue-700"
                              >
                                <Download className="h-3.5 w-3.5" />
                                <span>{t("rightDock.deliverables.downloadBadgeFile", { badge: meta.badge })}</span>
                              </a>
                            )}
                          </div>
                          {selectedDeliverable.content && (
                            <div className="prose prose-xs max-w-none dark:prose-invert">
                              <MarkdownRenderer
                                content={selectedDeliverable.content}
                                resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
                              />
                            </div>
                          )}
                        </div>
                      ) : (
                        <div className="prose prose-xs max-w-none dark:prose-invert">
                          <MarkdownRenderer
                            content={selectedDeliverable.content || selectedDeliverable.summary || ""}
                            resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
                            onImageClick={(info) =>
                              onZoomImage?.({
                                ...info,
                                downloadUrl: info.path ? client.resolveRawFileUrl(info.path, true) : undefined,
                              })
                            }
                          />
                        </div>
                      )}
                    </div>
                  )
                })()
              ) : previewFile ? (
                <div className="space-y-2">
                  <div className="flex items-center justify-between gap-2 border-b border-zinc-100 pb-1.5 dark:border-zinc-800">
                    <span className="truncate font-mono text-[11px] font-medium text-zinc-700 dark:text-zinc-200">
                      {previewFile.path}
                    </span>
                    <div className="flex shrink-0 items-center gap-1.5">
                      {/\.(html?|xhtml)$/i.test(previewFile.path) && (
                        <button
                          type="button"
                          onClick={() => openInLivePreview(previewFile.path)}
                          className="inline-flex items-center gap-1 rounded border border-blue-200 bg-blue-50/80 px-1.5 py-0.5 text-[10.5px] font-medium text-blue-700 hover:bg-blue-100 dark:border-blue-800/80 dark:bg-blue-500/16 dark:text-blue-300 cursor-pointer"
                        >
                          <Globe className="h-3 w-3" />
                          <span>{t("rightDock.deliverables.openInPreview")}</span>
                        </button>
                      )}
                      <span className="text-[10px] text-zinc-400">
                        {(previewFile.size / 1024).toFixed(1)} KB
                      </span>
                    </div>
                  </div>
                  {/\.(mmd|mermaid)$/i.test(previewFile.path) ? (
                    <MermaidDiagramBlock
                      source={previewFile.content}
                      title={previewFile.path.split(/[\\/]/).pop() || previewFile.path}
                    />
                  ) : (
                    <div className="overflow-hidden rounded-xl border border-zinc-200/80 dark:border-zinc-800">
                      <PierreCodeSurface
                        code={previewFile.content}
                        fileName={previewFile.path}
                        showLineNumbers
                      />
                    </div>
                  )}
                </div>
              ) : (
                <div className="flex h-40 flex-col items-center justify-center text-center text-xs text-zinc-400">
                  <FileText className="mb-2 h-5 w-5 opacity-50" />
                  <div>{t("rightDock.deliverables.emptyTitle")}</div>
                  <div className="mt-1 text-[11px]">{t("rightDock.deliverables.emptyHint")}</div>
                </div>
              )}
            </div>
          </div>
        )}

        {activeTab === "preview" && (
          <div className="flex h-full flex-col">
            {/* Address / Source Toolbar */}
            <div className="space-y-1.5 border-b border-zinc-200/80 bg-zinc-50/60 px-2.5 py-2 dark:border-zinc-800 dark:bg-zinc-900/40">
              <form
                onSubmit={(e) => {
                  e.preventDefault()
                  openInLivePreview(previewInput)
                }}
                className="flex items-center gap-1"
              >
                <div className="relative flex min-w-0 flex-1 items-center">
                  <Globe className="pointer-events-none absolute left-2 h-3.5 w-3.5 text-zinc-400" />
                  <input
                    type="text"
                    value={previewInput}
                    onChange={(e) => setPreviewInput(e.target.value)}
                    placeholder={t("rightDock.preview.urlPlaceholder")}
                    className="h-7 w-full rounded-md border border-zinc-200/90 bg-white pr-6 pl-7 font-mono text-[11px] text-zinc-800 placeholder:text-zinc-400 focus:border-blue-400 focus:outline-none dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                  />
                  {previewInput && (
                    <button
                      type="button"
                      onClick={() => {
                        setPreviewInput("")
                        setPreviewTarget("")
                      }}
                      title={t("rightDock.preview.clearUrl")}
                      aria-label={t("rightDock.preview.clearUrl")}
                      className="absolute right-1.5 rounded p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                    >
                      <X className="h-3 w-3" />
                    </button>
                  )}
                </div>
                <button
                  type="button"
                  disabled={!livePreviewResolved}
                  onClick={() => {
                    if (previewInput.trim() && previewInput.trim() !== previewTarget) {
                      openInLivePreview(previewInput)
                    } else {
                      setPreviewNonce((n) => n + 1)
                    }
                  }}
                  title={t("rightDock.preview.refreshPreview")}
                  aria-label={t("rightDock.preview.refreshPreview")}
                  className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-zinc-200/90 bg-white text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-800 disabled:opacity-40 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                >
                  <RefreshCw className="h-3.5 w-3.5" />
                </button>
                {livePreviewResolved ? (
                  <a
                    href={livePreviewResolved.src}
                    target="_blank"
                    rel="noopener noreferrer"
                    title={t("rightDock.preview.openInNewWindow")}
                    aria-label={t("rightDock.preview.openInNewWindow")}
                    className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-zinc-200/90 bg-white text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100"
                  >
                    <ExternalLink className="h-3.5 w-3.5" />
                  </a>
                ) : (
                  <span
                    title={t("rightDock.preview.openInNewWindow")}
                    className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-zinc-200/60 bg-zinc-50 text-zinc-300 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-700"
                  >
                    <ExternalLink className="h-3.5 w-3.5" />
                  </span>
                )}
              </form>

              {/* Viewport Width Switcher */}
              <div className="flex items-center justify-between gap-2">
                <div className="inline-flex items-center gap-0.5 rounded-lg bg-zinc-200/60 p-0.5 dark:bg-zinc-800/80">
                  {(
                    [
                      {
                        id: "auto",
                        label: t("rightDock.preview.viewportAuto"),
                        title: t("rightDock.preview.viewportAutoTitle"),
                        icon: null,
                      },
                      {
                        id: 1280,
                        label: "1280",
                        title: t("rightDock.preview.viewportDesktopTitle"),
                        icon: <Monitor className="h-3 w-3" />,
                      },
                      {
                        id: 860,
                        label: "860",
                        title: t("rightDock.preview.viewportTabletTitle"),
                        icon: <Tablet className="h-3 w-3" />,
                      },
                      {
                        id: 390,
                        label: "390",
                        title: t("rightDock.preview.viewportMobileTitle"),
                        icon: <Smartphone className="h-3 w-3" />,
                      },
                    ] as const
                  ).map((vp) => {
                    const active = previewViewport === vp.id
                    return (
                      <button
                        key={String(vp.id)}
                        type="button"
                        title={vp.title}
                        onClick={() => setPreviewViewport(vp.id)}
                        className={cn(
                          "inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                          active
                            ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-zinc-900 dark:text-zinc-100"
                            : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                        )}
                      >
                        {vp.icon}
                        <span>{vp.label}</span>
                      </button>
                    )
                  })}
                </div>
                {livePreviewResolved && (
                  <span className="truncate font-mono text-[10px] text-zinc-400">
                    {livePreviewResolved.isWorkspaceFile
                      ? t("rightDock.preview.sourceWorkspaceHtml")
                      : t("rightDock.preview.sourceLiveServer")}
                  </span>
                )}
              </div>
            </div>

            {/* Frame Viewport Body or Quick-Fill Empty State */}
            {livePreviewResolved ? (
              <div className="flex min-h-0 flex-1 flex-col overflow-auto bg-zinc-100/70 dark:bg-[#0B0B0D]">
                {previewViewport !== "auto" && (
                  <div className="flex shrink-0 items-center justify-center border-b border-zinc-200/70 bg-zinc-100/90 py-1 text-[10.5px] text-zinc-500 dark:border-zinc-800/80 dark:bg-zinc-900/70 dark:text-zinc-400">
                    <span className="rounded-full border border-zinc-200/90 bg-white px-2 py-0.5 font-mono text-[10px] dark:border-zinc-700 dark:bg-zinc-950">
                      {previewViewport}px ·{" "}
                      {previewViewport === 1280
                        ? t("rightDock.preview.viewportDesktop")
                        : previewViewport === 860
                          ? t("rightDock.preview.viewportTablet")
                          : t("rightDock.preview.viewportMobile")}
                    </span>
                  </div>
                )}
                <div
                  className={cn(
                    "flex min-h-0 flex-1",
                    previewViewport === "auto"
                      ? "w-full"
                      : "items-stretch justify-center overflow-x-auto p-3",
                  )}
                >
                  <div
                    style={
                      previewViewport === "auto"
                        ? { width: "100%" }
                        : { width: `${previewViewport}px`, minWidth: `${previewViewport}px` }
                    }
                    className={cn(
                      "flex h-full flex-col bg-white dark:bg-zinc-950",
                      previewViewport !== "auto" &&
                        "overflow-hidden rounded-xl border border-zinc-200/90 shadow-md dark:border-zinc-700/80",
                    )}
                  >
                    <iframe
                      key={`${livePreviewResolved.src}#${previewNonce}`}
                      src={livePreviewResolved.src}
                      title={t("rightDock.preview.iframeTitle", { label: livePreviewResolved.displayLabel })}
                      sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-modals allow-downloads"
                      className="h-full min-h-[420px] w-full flex-1 border-0 bg-white"
                    />
                  </div>
                </div>
              </div>
            ) : (
              <div className="flex flex-1 flex-col items-center justify-center gap-4 overflow-y-auto p-5 text-center">
                <div className="flex h-10 w-10 items-center justify-center rounded-2xl border border-zinc-200/80 bg-zinc-50 text-blue-500 dark:border-zinc-800 dark:bg-zinc-900">
                  <Globe className="h-5 w-5" />
                </div>
                <div className="space-y-1">
                  <div className="text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                    {t("rightDock.preview.emptyTitle")}
                  </div>
                  <p className="max-w-[280px] text-[11.5px] leading-relaxed text-zinc-400">
                    {t("rightDock.preview.emptyDescPrefix")}
                    <code className="font-mono">.html</code>
                    {t("rightDock.preview.emptyDescSuffix")}
                  </p>
                </div>

                {/* Common Local Dev Server Pills */}
                <div className="w-full max-w-[320px] space-y-2 text-left">
                  <div className="text-[10.5px] font-medium text-zinc-400">
                    {t("rightDock.preview.commonPorts")}
                  </div>
                  <div className="flex flex-wrap gap-1.5">
                    {["http://127.0.0.1:3000", "http://127.0.0.1:5173", "http://127.0.0.1:8080"].map((url) => (
                      <button
                        key={url}
                        type="button"
                        onClick={() => openInLivePreview(url)}
                        className="inline-flex items-center gap-1 rounded-full border border-zinc-200/90 bg-white px-2.5 py-1 font-mono text-[11px] text-zinc-600 transition-colors hover:border-blue-300 hover:bg-blue-50/70 hover:text-blue-700 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:border-blue-800 dark:hover:bg-blue-500/16 dark:hover:text-blue-300 cursor-pointer"
                      >
                        <Globe className="h-3 w-3 text-zinc-400" />
                        <span>{url}</span>
                      </button>
                    ))}
                  </div>
                </div>

                {/* 1-Click HTML Deliverables */}
                {htmlDeliverables.length > 0 && (
                  <div className="w-full max-w-[320px] space-y-2 text-left">
                    <div className="text-[10.5px] font-medium text-zinc-400">
                      {t("rightDock.preview.sessionHtmlDeliverables")}
                    </div>
                    <div className="flex flex-wrap gap-1.5">
                      {htmlDeliverables.map((d) => (
                        <button
                          key={d.id}
                          type="button"
                          onClick={() => d.path && openInLivePreview(d.path)}
                          title={d.path}
                          className="inline-flex max-w-full items-center gap-1.5 rounded-full border border-blue-200/80 bg-blue-50/70 px-2.5 py-1 text-[11px] font-medium text-blue-700 transition-colors hover:bg-blue-100 dark:border-blue-900/70 dark:bg-blue-500/16 dark:text-blue-300 dark:hover:bg-blue-500/16 cursor-pointer"
                        >
                          <FileCode2 className="h-3 w-3 shrink-0" />
                          <span className="truncate">{d.title}</span>
                        </button>
                      ))}
                    </div>
                  </div>
                )}
              </div>
            )}
          </div>
        )}

        {activeTab === "jobs" && (
          <div className="space-y-2 p-2.5">
            <div className="flex items-center justify-between">
              <span className="text-[11px] font-medium text-zinc-500">
                {t("rightDock.jobs.headerSummary", {
                  running: jobs.runningCount,
                  total: jobs.totalCount,
                })}
              </span>
              <button
                type="button"
                onClick={onRefreshJobs}
                title={t("common.refresh")}
                aria-label={t("common.refresh")}
                className="rounded p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800"
              >
                <RefreshCw className="h-3 w-3" />
              </button>
            </div>
            {jobs.jobs.length === 0 ? (
              <div className="rounded-lg border border-dashed border-zinc-200 p-4 text-center text-xs text-zinc-400 dark:border-zinc-800">
                {t("rightDock.jobs.emptyHint")}
              </div>
            ) : (
              <div className="space-y-2">
                <GroupedTable
                  compact
                  showColumnHeaders={false}
                  getRowKey={(j) => j.jobId}
                  selectedKey={selectedJobId}
                  onSelectRow={(j) => void inspectJob(j)}
                  groups={[
                    {
                      id: "running",
                      label: t("common.running"),
                      tone: "emerald",
                      icon: <span className="inline-block h-2 w-2 animate-pulse rounded-full bg-emerald-500" />,
                      items: jobs.jobs.filter((j) => j.status === "running"),
                    },
                    {
                      id: "failed",
                      label: t("rightDock.jobs.groupFailed"),
                      tone: "rose",
                      icon: <span className="inline-block h-2 w-2 rounded-full bg-rose-500" />,
                      items: jobs.jobs.filter((j) => j.status !== "running" && j.status !== "completed"),
                    },
                    {
                      id: "completed",
                      label: t("common.completed"),
                      tone: "default",
                      icon: <span className="inline-block h-2 w-2 rounded-full bg-zinc-400" />,
                      items: jobs.jobs.filter((j) => j.status === "completed"),
                    },
                  ]}
                  columns={[
                    {
                      id: "cmd",
                      header: t("rightDock.jobs.colCommand"),
                      render: (job) => (
                        <div className="min-w-0">
                          <div className="flex items-center gap-1.5">
                            <span className="font-mono text-[11px] font-medium text-zinc-800 dark:text-zinc-100">
                              {job.jobId}
                            </span>
                            <span className="text-[10px] text-zinc-400 sm:hidden">
                              {(job.durationMs / 1000).toFixed(1)}s
                            </span>
                          </div>
                          <div className="mt-0.5 truncate font-mono text-[10.5px] text-zinc-500">
                            {job.command}
                          </div>
                        </div>
                      ),
                    },
                    {
                      id: "duration",
                      header: t("rightDock.jobs.colDuration"),
                      align: "right",
                      hideBelowPx: 320,
                      render: (job) => (
                        <span className="font-mono text-[10.5px] text-zinc-400">
                          {(job.durationMs / 1000).toFixed(1)}s
                        </span>
                      ),
                    },
                    {
                      id: "action",
                      align: "right",
                      render: (job) =>
                        job.status === "running" ? (
                          <button
                            type="button"
                            onClick={(e) => {
                              e.stopPropagation()
                              onKillJob(job.jobId)
                            }}
                            title={t("rightDock.jobs.killJob")}
                            className="rounded p-1 text-rose-500 hover:bg-rose-50 dark:hover:bg-rose-500/12 cursor-pointer"
                          >
                            <Square className="h-3 w-3" />
                          </button>
                        ) : (
                          <button
                            type="button"
                            onClick={(e) => {
                              e.stopPropagation()
                              void inspectJob(job)
                            }}
                            title={t("rightDock.jobs.viewOutput")}
                            className="rounded p-1 text-zinc-400 hover:bg-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                          >
                            <Play className="h-3 w-3" />
                          </button>
                        ),
                    },
                  ]}
                />
                {selectedJobId && (
                  <pre className="max-h-60 overflow-auto rounded-lg bg-zinc-900 p-2.5 font-mono text-[11px] text-zinc-100">
                    {jobOutputText}
                  </pre>
                )}
              </div>
            )}
          </div>
        )}

        {activeTab === "agents" && (
          <div className={cn(agentsViewMode === "canvas" ? "flex h-full min-h-0 flex-col" : "space-y-2.5 p-2.5")}>
            {/* Read-Only Governance Header + [Canvas | List] Switch */}
            <div
              className={cn(
                "flex shrink-0 items-center justify-between gap-2",
                agentsViewMode === "canvas" ? "border-b border-zinc-200/80 px-2.5 py-2 dark:border-zinc-800" : "",
              )}
            >
              <div className="flex min-w-0 items-center gap-1.5">
                <span className="truncate text-[12px] font-semibold text-zinc-800 dark:text-zinc-100">
                  {t("rightDock.agents.headerTitle")}
                </span>
                <SegmentedControl<"canvas" | "list">
                  size="xs"
                  value={agentsViewMode}
                  onValueChange={setAgentsViewMode}
                  options={[
                    { value: "canvas", label: t("rightDock.agents.viewCanvas") },
                    { value: "list", label: t("rightDock.agents.viewList") },
                  ]}
                  className="shrink-0"
                />
              </div>
              {onRefreshAgents && (
                <button
                  type="button"
                  onClick={onRefreshAgents}
                  title={t("rightDock.agents.refreshSnapshot")}
                  aria-label={t("rightDock.agents.refreshSnapshot")}
                  className="shrink-0 rounded p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <RefreshCw className="h-3 w-3" />
                </button>
              )}
            </div>

            {agentsViewMode === "canvas" ? (
              <OrchestrationCanvas
                compact
                agents={agents}
                blueprints={harnessBlueprints}
                squadRuns={harnessSquadRuns}
                activeGoal={activeGoal}
                workspaceName={workspaceName}
                activeModel={slotProps?.session?.model ?? undefined}
                ledgerBackend={ledgerBackend}
                client={client}
                onOpenFile={(p, opts) => onOpenFile(p, opts)}
                onFollowUpAgent={onFollowUpAgent}
              />
            ) : (
              <>
            {/* 3 Strictly Separated Category Tabs */}
            <div className="grid grid-cols-3 gap-1 rounded-xl bg-zinc-100/90 p-0.5 dark:bg-[#101013] dark:ring-1 dark:ring-white/[0.06]">
              {(
                [
                  {
                    id: "subagent",
                    label: "SubAgent",
                    count: agents?.subagentTotal ?? 0,
                    running: agents?.subagentRunning ?? 0,
                    icon: <Bot className="h-3 w-3 shrink-0 text-violet-500" />,
                  },
                  {
                    id: "team",
                    label: "Team",
                    count: agents?.teamTotal ?? 0,
                    running: agents?.teamRunning ?? 0,
                    icon: <Users className="h-3 w-3 shrink-0 text-blue-500" />,
                  },
                  {
                    id: "worker",
                    label: "Worker",
                    count: agents?.workerTotal ?? 0,
                    running: agents?.workerRunning ?? 0,
                    icon: <Cpu className="h-3 w-3 shrink-0 text-emerald-500" />,
                  },
                ] as const
              ).map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setAgentSubTab(tab.id)}
                  className={cn(
                    "flex items-center justify-center gap-1 rounded-lg px-1.5 py-1 text-[11px] transition-colors cursor-pointer",
                    agentSubTab === tab.id
                      ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-[#242429] dark:text-zinc-100 dark:ring-1 dark:ring-white/[0.08]"
                      : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                  )}
                >
                  {tab.icon}
                  <span className="truncate">{tab.label}</span>
                  <span className="font-mono text-[10px] opacity-65">{tab.count}</span>
                  {tab.running > 0 && (
                    <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-blue-500 animate-pulse" />
                  )}
                </button>
              ))}
            </div>

            {/* Status Filter Pills + Search Box */}
            <div className="space-y-1.5">
              <div className="flex flex-wrap items-center gap-1">
                {(
                  [
                    ["all", t("common.all"), agentStatusCounts.all],
                    ["running", t("common.running"), agentStatusCounts.running],
                    ["completed", t("common.completed"), agentStatusCounts.completed],
                    ["failed", t("common.failed"), agentStatusCounts.failed],
                  ] as const
                ).map(([id, label, count]) => (
                  <button
                    key={id}
                    type="button"
                    onClick={() => setAgentStatusFilter(id)}
                    className={cn(
                      "inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                      agentStatusFilter === id
                        ? "bg-zinc-900 font-medium text-white dark:bg-white/[0.12] dark:text-zinc-50 dark:ring-1 dark:ring-white/[0.1]"
                        : "text-zinc-500 hover:bg-zinc-100 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-white/[0.06] dark:hover:text-zinc-200",
                    )}
                  >
                    <span>{label}</span>
                    <span className="font-mono text-[9.5px] opacity-70">{count}</span>
                  </button>
                ))}
              </div>
              <div className="relative">
                <Search className="pointer-events-none absolute top-1/2 left-2 h-3 w-3 -translate-y-1/2 text-zinc-400" />
                <input
                  type="text"
                  value={agentQuery}
                  onChange={(e) => setAgentQuery(e.target.value)}
                  placeholder={t("rightDock.agents.searchPlaceholder")}
                  className="h-7 w-full rounded-md border border-zinc-200/85 bg-white pr-6 pl-7 text-[11.5px] text-zinc-800 placeholder:text-zinc-400 focus:border-blue-400 focus:outline-none dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-100"
                />
                {agentQuery && (
                  <button
                    type="button"
                    onClick={() => setAgentQuery("")}
                    aria-label={t("common.clearSearch")}
                    className="absolute top-1/2 right-1.5 -translate-y-1/2 rounded p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                  >
                    <X className="h-3 w-3" />
                  </button>
                )}
              </div>
            </div>

            {categoryAgentItems.length === 0 ? (
              <div className="flex flex-col items-center gap-2 rounded-xl border border-dashed border-zinc-200/90 bg-zinc-50/40 px-4 py-6 text-center dark:border-zinc-800 dark:bg-zinc-900/25">
                <span className="text-[12px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("rightDock.agents.emptyCategoryTitle")}
                </span>
                <span className="text-[11px] leading-relaxed text-zinc-400">
                  {t("rightDock.agents.emptyCategoryDesc")}
                </span>
                {onFollowUpAgent && (
                  <button
                    type="button"
                    onClick={() => onFollowUpAgent("")}
                    className="mt-1 inline-flex items-center gap-1 rounded-lg border border-zinc-200 bg-white px-2.5 py-1 text-[11px] font-medium text-zinc-700 transition-colors hover:bg-zinc-50 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
                  >
                    <MessageSquare className="h-3 w-3" />
                    <span>{t("rightDock.agents.goToChat")}</span>
                  </button>
                )}
              </div>
            ) : filteredAgentItems.length === 0 ? (
              <div className="flex flex-col items-center gap-1.5 rounded-xl border border-dashed border-zinc-200 p-4 text-center text-xs text-zinc-400 dark:border-zinc-800">
                <span>{t("rightDock.agents.noMatchingActivity")}</span>
                <button
                  type="button"
                  onClick={() => {
                    setAgentStatusFilter("all")
                    setAgentQuery("")
                  }}
                  className="text-[11px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                >
                  {t("rightDock.agents.resetFilters")}
                </button>
              </div>
            ) : (
              <div className="space-y-2">
                {filteredAgentItems.map((act) => {
                  const st = normalizeAgentStatus(act.status)
                  const expanded = Boolean(expandedAgentIds[act.id])
                  const relTime = formatRelativeTime(act.startedAtEpochMs)
                  return (
                    <div
                      key={act.id}
                      className="rounded-xl border border-zinc-200/80 bg-[#FAFAFB] text-xs transition-colors dark:border-zinc-800 dark:bg-zinc-900/60"
                    >
                      <button
                        type="button"
                        onClick={() =>
                          setExpandedAgentIds((prev) => ({ ...prev, [act.id]: !prev[act.id] }))
                        }
                        className="w-full p-2.5 text-left cursor-pointer"
                      >
                        <div className="flex items-center justify-between gap-2">
                          <div className="flex min-w-0 items-center gap-1.5">
                            {expanded ? (
                              <ChevronDown className="h-3 w-3 shrink-0 text-zinc-400" />
                            ) : (
                              <ChevronRight className="h-3 w-3 shrink-0 text-zinc-400" />
                            )}
                            <span className="truncate font-medium text-zinc-800 dark:text-zinc-100">
                              {act.label}
                            </span>
                          </div>
                          <span
                            className={cn(
                              "inline-flex shrink-0 items-center gap-1 rounded-full px-1.5 py-0.5 text-[10px] font-medium",
                              st === "running"
                                ? "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-300"
                                : st === "failed"
                                  ? "bg-rose-50 text-rose-600 dark:bg-rose-500/16 dark:text-rose-300"
                                  : "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300",
                            )}
                          >
                            {st === "running" && (
                              <span className="h-1.5 w-1.5 rounded-full bg-blue-500 animate-pulse" />
                            )}
                            {st === "running"
                              ? t("common.running")
                              : st === "failed"
                                ? t("common.failed")
                                : t("common.completed")}
                          </span>
                        </div>
                        <div className="mt-1 flex flex-wrap items-center gap-x-2 gap-y-0.5 pl-4 font-mono text-[10px] text-zinc-400">
                          <span>{act.runtimeType || "ai4j-sdk"}</span>
                          {act.taskId && <span>task:{act.taskId}</span>}
                          {act.durationMs !== undefined && act.durationMs > 0 && (
                            <span>{formatDuration(act.durationMs)}</span>
                          )}
                          {relTime && (
                            <span className="inline-flex items-center gap-0.5">
                              <Clock className="h-2.5 w-2.5" />
                              {relTime}
                            </span>
                          )}
                        </div>
                        {!expanded && (act.outputPreview || act.summary) && (
                          <div className="mt-1 line-clamp-2 pl-4 text-[11px] text-zinc-500 dark:text-zinc-400">
                            {act.outputPreview || act.summary}
                          </div>
                        )}
                      </button>

                      {expanded && (
                        <div className="space-y-2 border-t border-zinc-200/75 px-2.5 py-2 text-[11px] dark:border-zinc-800">
                          <div className="grid grid-cols-2 gap-1.5 rounded-lg bg-white p-2 font-mono text-[10px] dark:bg-[#0C0C0E]">
                            <div className="truncate text-zinc-500" title={act.id}>
                              ID: <span className="text-zinc-700 dark:text-zinc-200">{act.id}</span>
                            </div>
                            <div className="truncate text-zinc-500">
                              {t("rightDock.agents.roleLabel")}{" "}
                              <span className="text-zinc-700 dark:text-zinc-200">{act.role || act.category}</span>
                            </div>
                          </div>
                          {act.summary && (
                            <div className="rounded-lg border border-zinc-200/70 bg-white px-2 py-1.5 text-[11px] text-zinc-700 whitespace-pre-wrap dark:border-zinc-800 dark:bg-[#0C0C0E] dark:text-zinc-300">
                              {act.summary}
                            </div>
                          )}
                          {act.outputPreview && (
                            <div className="max-h-40 overflow-y-auto rounded-lg border border-zinc-200/70 bg-white px-2 py-1.5 font-mono text-[10.5px] text-zinc-600 whitespace-pre-wrap dark:border-zinc-800 dark:bg-[#0C0C0E] dark:text-zinc-300">
                              {act.outputPreview}
                            </div>
                          )}
                          {act.error && (
                            <div className="rounded-lg border border-rose-200 bg-rose-50/70 px-2 py-1.5 text-[10.5px] text-rose-700 whitespace-pre-wrap dark:border-rose-900/60 dark:bg-rose-500/12 dark:text-rose-300">
                              {act.error}
                            </div>
                          )}
                        </div>
                      )}

                      {onFollowUpAgent && (
                        <div className="flex items-center justify-end border-t border-zinc-200/60 px-2.5 py-1 dark:border-zinc-800/80">
                          <button
                            type="button"
                            onClick={() =>
                              onFollowUpAgent(
                                t("rightDock.agents.followUpPrompt", {
                                  category: act.category,
                                  label: act.label,
                                  id: act.id,
                                }),
                              )
                            }
                            className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10.5px] font-medium text-blue-600 hover:bg-blue-50 dark:text-blue-400 dark:hover:bg-blue-500/16 cursor-pointer"
                          >
                            <MessageSquare className="h-3 w-3" />
                            <span>{t("rightDock.agents.followUpInChat")}</span>
                          </button>
                        </div>
                      )}
                    </div>
                  )
                })}
              </div>
            )}

            {/* DSH-style Shared Tasks Board Section (Agent Teams) */}
            {teamBoard && (teamBoard.enabled || teamBoard.tasks.length > 0) && (
              <div className="mt-3 space-y-1.5 border-t border-zinc-200/80 pt-3 dark:border-zinc-800">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-1.5">
                    <span className="text-[11.5px] font-semibold text-zinc-700 dark:text-zinc-200">
                      {t("rightDock.agents.sharedTasksTitle")}
                    </span>
                    <span
                      className={cn(
                        "rounded-full px-1.5 py-0 text-[10px] font-medium",
                        teamBoard.enabled
                          ? "bg-blue-50 text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                          : "bg-zinc-100 text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400",
                      )}
                    >
                      {teamBoard.enabled ? t("rightDock.agents.teamEnabled") : t("rightDock.agents.teamPaused")}
                    </span>
                  </div>
                  <div className="text-[10.5px] text-zinc-400">
                    {[
                      teamBoard.counts.completed > 0
                        ? t("rightDock.agents.countCompleted", { count: teamBoard.counts.completed })
                        : "",
                      teamBoard.counts.inProgress > 0
                        ? t("rightDock.agents.countInProgress", { count: teamBoard.counts.inProgress })
                        : "",
                      teamBoard.counts.pending > 0
                        ? t("rightDock.agents.countPending", { count: teamBoard.counts.pending })
                        : "",
                    ]
                      .filter(Boolean)
                      .join(" · ") || t("rightDock.agents.zeroTasks")}
                  </div>
                </div>

                {teamBoard.tasks.length === 0 ? (
                  <div className="rounded-lg border border-dashed border-zinc-200 px-3 py-2.5 text-[11px] text-zinc-400 dark:border-zinc-800">
                    {t("rightDock.agents.teamEmptyPrefix")}
                    <code className="font-mono">team_task_create / list / update</code>
                    {t("rightDock.agents.teamEmptySuffix")}
                  </div>
                ) : (
                  (() => {
                    const canCollapse = teamBoard.tasks.length >= 7
                    const visible =
                      canCollapse && !showAllSharedTasks
                        ? teamBoard.tasks.slice(0, 5)
                        : teamBoard.tasks
                    return (
                      <div className="space-y-1">
                        {visible.map((task) => {
                          const expanded = expandedTaskId === task.id
                          const isBlocked = task.status === "pending" && !task.ready
                          return (
                            <div
                              key={task.id}
                              className="rounded-lg border border-zinc-200/75 bg-white dark:border-zinc-800 dark:bg-zinc-900/60"
                            >
                              <button
                                type="button"
                                onClick={() => setExpandedTaskId(expanded ? null : task.id)}
                                title={`${task.subject}${task.owner ? ` · ${task.owner}` : ""}`}
                                className="flex w-full items-center gap-2 px-2 py-1.5 text-left transition-colors hover:bg-zinc-50 dark:hover:bg-zinc-800/60 cursor-pointer"
                              >
                                <span className="flex h-4 w-4 shrink-0 items-center justify-center">
                                  {task.status === "completed" ? (
                                    <CheckCircle2 className="h-3.5 w-3.5 text-emerald-500" />
                                  ) : task.status === "in_progress" ? (
                                    <Loader2 className="h-3.5 w-3.5 animate-spin text-blue-500" />
                                  ) : isBlocked ? (
                                    <AlertTriangle className="h-3.5 w-3.5 text-amber-500" />
                                  ) : (
                                    <span className="h-2 w-2 rounded-full bg-zinc-300 dark:bg-zinc-600" />
                                  )}
                                </span>
                                <span
                                  className={cn(
                                    "min-w-0 flex-1 truncate text-[12px]",
                                    task.status === "completed"
                                      ? "text-zinc-400 line-through"
                                      : "font-medium text-zinc-800 dark:text-zinc-100",
                                  )}
                                >
                                  {task.subject}
                                </span>
                                {task.owner && (
                                  <span className="max-w-[76px] shrink-0 truncate rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                                    {task.owner}
                                  </span>
                                )}
                                <ChevronRight
                                  className={cn(
                                    "h-3 w-3 shrink-0 text-zinc-400 transition-transform",
                                    expanded && "rotate-90",
                                  )}
                                />
                              </button>
                              {expanded && (
                                <div className="space-y-1.5 border-t border-zinc-100 px-3 py-2 text-[11.5px] text-zinc-600 dark:border-zinc-800 dark:text-zinc-300">
                                  {task.description && (
                                    <div className="whitespace-pre-wrap leading-relaxed">{task.description}</div>
                                  )}
                                  <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-zinc-400">
                                    <span>
                                      {t("rightDock.agents.ownerLabel")}
                                      <span className="font-mono text-zinc-600 dark:text-zinc-300">
                                        {task.owner || t("rightDock.agents.unassigned")}
                                      </span>
                                    </span>
                                    <span className="font-mono">rev {task.revision}</span>
                                    {task.blockedBy.length > 0 && (
                                      <span className="text-amber-600 dark:text-amber-400">
                                        {t("rightDock.agents.blockedByLabel", {
                                          deps: task.blockedBy.join(", "),
                                        })}
                                      </span>
                                    )}
                                  </div>
                                  {task.writeScopes.length > 0 && (
                                    <div className="font-mono text-[10.5px] text-zinc-400">
                                      {t("rightDock.agents.writeScopesLabel", {
                                        scopes: task.writeScopes.join(", "),
                                      })}
                                    </div>
                                  )}
                                  {task.writeScopeWarnings.length > 0 && (
                                    <div className="rounded bg-amber-50 px-2 py-1 text-[10.5px] text-amber-700 dark:bg-amber-500/16 dark:text-amber-300">
                                      {task.writeScopeWarnings.join(t("rightDock.agents.warningSeparator"))}
                                    </div>
                                  )}
                                </div>
                              )}
                            </div>
                          )
                        })}
                        {canCollapse && (
                          <button
                            type="button"
                            onClick={() => setShowAllSharedTasks((v) => !v)}
                            className="w-full rounded-md py-1 text-center text-[11px] text-zinc-500 hover:bg-zinc-100 hover:text-zinc-800 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                          >
                            {showAllSharedTasks
                              ? t("common.collapse")
                              : t("rightDock.agents.showMoreTasks", { count: teamBoard.tasks.length - 5 })}
                          </button>
                        )}
                      </div>
                    )
                  })()
                )}
              </div>
            )}
              </>
            )}
          </div>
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
  )
}
