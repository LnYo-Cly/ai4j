import {
  Activity,
  AlertCircle,
  Check,
  CheckCircle2,
  Copy,
  EyeOff,
  FileCheck2,
  FileText,
  Folder,
  GitBranch,
  GitMerge,
  Kanban,
  Layers,
  List,
  ListTodo,
  Loader2,
  Maximize2,
  MessageSquare,
  MoreHorizontal,
  Play,
  Search,
  Send,
  Sparkles,
  X,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { approveAndCompleteTaskAsOwner } from "@/api/icebergClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { DeliveryCertificate, HarnessBlockerExplanation, HarnessTask, HarnessTaskDocItem } from "@/types"
import { activityStatusLabel, formatShortId, formatVerticalLabel, type HarnessSubViewContext, statusMeta } from "./harnessShared"
import { HarnessProgressTimeline, MultiSegmentProgressBar } from "./HarnessProgressTimeline"
import { SurfaceOverlapAdvisoryStrip } from "./SurfaceOverlapAdvisoryStrip"
import {
  docKey,
  isHumanReadableTaskDoc,
  resolveDocKind,
  TaskDocBodyPane,
  TaskDocReaderModal,
  TaskDocSummaryCard,
  TaskFilesTree,
} from "./TaskDocReaderModal"

export type WorkBoardSubMode = "board" | "list" | "works" | "todos" | "progress"
type DetailTab = "overview" | "docs" | "executions" | "closeout"
type ListStatusFilter = "open" | "all" | "active" | "review" | "done"

function pickDefaultDocKey(list: HarnessTaskDocItem[]): string | null {
  if (list.length === 0) return null
  const htmlDoc = list.find((d) => resolveDocKind(d) === "html")
  if (htmlDoc) return docKey(htmlDoc)
  const rootPlan = list.find((d) => !d.dir && d.name.toLowerCase() === "task_plan.md")
  if (rootPlan) return docKey(rootPlan)
  const rootCloseout = list.find((d) => !d.dir && d.name.toLowerCase() === "closeout.md")
  if (rootCloseout) return docKey(rootCloseout)
  const firstMd = list.find((d) => resolveDocKind(d) === "markdown")
  return docKey(firstMd ?? list[0])
}

export function HarnessWorkBoardTab({
  ctx,
  initialSubMode = "board",
  initialTaskId = null,
}: {
  ctx: HarnessSubViewContext
  initialSubMode?: WorkBoardSubMode
  initialTaskId?: string | null
}) {
  const { t } = useTranslation()
  const { overview, client, busyAction, runAction, onNavigate, onSwitchToHarnessChat } = ctx
  const [subMode, setSubMode] = useState<WorkBoardSubMode>(initialSubMode)
  const [search, setSearch] = useState("")
  const [listFilter, setListFilter] = useState<ListStatusFilter>("all")
  const [hideDoneOnBoard, setHideDoneOnBoard] = useState(false)
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(initialTaskId)
  const [detailTab, setDetailTab] = useState<DetailTab>("overview")
  const [copiedTaskId, setCopiedTaskId] = useState(false)
  const [docReaderOpen, setDocReaderOpen] = useState(false)
  const [progressWorkFilterId, setProgressWorkFilterId] = useState<string | null>(null)

  // Direct Worker Dispatch Dialog state
  const [dispatchOpen, setDispatchOpen] = useState(false)
  const [dispatchRuntimeId, setDispatchRuntimeId] = useState("sdk-default")
  const [dispatchWorktree, setDispatchWorktree] = useState(true)
  const [dispatchAutoReview, setDispatchAutoReview] = useState(true)
  const [dispatchVerifyCmd, setDispatchVerifyCmd] = useState("")
  const [dispatchInstructions, setDispatchInstructions] = useState("")

  // Lazy-loaded detail state
  const [explanation, setExplanation] = useState<HarnessBlockerExplanation | null>(null)
  const [explanationLoading, setExplanationLoading] = useState(false)
  const [docs, setDocs] = useState<HarnessTaskDocItem[]>([])
  const [packageDir, setPackageDir] = useState<string | null>(null)
  const [docsLoading, setDocsLoading] = useState(false)
  const [activeDocKey, setActiveDocKey] = useState<string | null>(null)
  const [inlineViewMode, setInlineViewMode] = useState<"preview" | "source">("preview")
  const [showAllFiles, setShowAllFiles] = useState(false)

  // Closeout & Steer forms
  const [steerDrafts, setSteerDrafts] = useState<Record<string, string>>({})
  const [reviewNote, setReviewNote] = useState("")
  const [consentNote, setConsentNote] = useState("")
  const [certificate, setCertificate] = useState<DeliveryCertificate | null>(null)

  const kanbanColumns = useMemo(
    () => [
      {
        id: "planned",
        label: t("common.planned"),
        dot: "bg-zinc-400",
        matches: (s: string) => s === "PLANNED" || s === "WAITING",
      },
      {
        id: "active",
        label: t("common.inProgress"),
        dot: "bg-blue-500",
        matches: (s: string) => s === "ACTIVE" || s === "BLOCKED",
      },
      {
        id: "review",
        label: t("common.inReview"),
        dot: "bg-amber-500",
        matches: (s: string) => s === "IN_REVIEW",
      },
      {
        id: "done",
        label: t("common.completed"),
        dot: "bg-emerald-500",
        matches: (s: string) => s === "DONE" || s === "CANCELLED",
      },
    ],
    [t],
  )

  useEffect(() => {
    setSubMode(initialSubMode)
  }, [initialSubMode])

  useEffect(() => {
    setSelectedTaskId(initialTaskId)
    if (initialTaskId) {
      setSubMode((cur) => (cur === "works" || cur === "todos" ? "board" : cur))
    }
  }, [initialTaskId])

  useEffect(() => {
    if (subMode !== "board" || !selectedTaskId || docReaderOpen || dispatchOpen) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setSelectedTaskId(null)
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [subMode, selectedTaskId, docReaderOpen, dispatchOpen])

  const openDirectDispatch = (task: HarnessTask) => {
    setDispatchRuntimeId(defaultRuntimeId)
    setDispatchWorktree(task.verticalKind === "coding" || !task.verticalKind)
    setDispatchAutoReview(overview?.closeoutSettings?.autoReviewer !== false)
    setDispatchVerifyCmd("")
    setDispatchInstructions(
      task.goal?.trim() || `Implement and verify task ${task.taskId}: ${task.title}`,
    )
    setDispatchOpen(true)
  }

  const tasks = overview?.tasks ?? []
  const works = overview?.works ?? []
  const todos = overview?.todos ?? []
  const isStrict = overview?.closeoutSettings?.profile === "strict"
  const defaultRuntimeId = overview?.runtimes?.[0]?.id || "sdk-default"

  const filteredTasks = useMemo(() => {
    const q = search.trim().toLowerCase()
    return tasks.filter((item) => {
      if (subMode === "list") {
        if (listFilter === "open" && (item.status === "DONE" || item.status === "CANCELLED")) return false
        if (listFilter === "active" && item.status !== "ACTIVE" && item.status !== "BLOCKED") return false
        if (listFilter === "review" && item.status !== "IN_REVIEW") return false
        if (listFilter === "done" && item.status !== "DONE" && item.status !== "CANCELLED") return false
      }
      if (!q) return true
      return (
        item.title.toLowerCase().includes(q) ||
        item.taskId.toLowerCase().includes(q) ||
        (item.goal || "").toLowerCase().includes(q) ||
        (item.blockedReason || "").toLowerCase().includes(q) ||
        (item.packagePath || "").toLowerCase().includes(q) ||
        (item.artifactNames ?? []).some((n) => n.toLowerCase().includes(q))
      )
    })
  }, [tasks, search, subMode, listFilter])

  const selectedTask: HarnessTask | null = useMemo(() => {
    if (selectedTaskId) {
      return tasks.find((item) => item.taskId === selectedTaskId) ?? null
    }
    if (subMode === "list") {
      return filteredTasks[0] ?? null
    }
    return null
  }, [tasks, selectedTaskId, subMode, filteredTasks])

  // Lazy load explainEntity when task changes (for non-done tasks)
  useEffect(() => {
    const tid = selectedTask?.taskId
    if (!tid || selectedTask?.status === "DONE" || selectedTask?.status === "CANCELLED") {
      setExplanation(null)
      setExplanationLoading(false)
      return
    }
    let cancelled = false
    setExplanationLoading(true)
    void client
      .explainEntity(`task:${tid}`)
      .then((res) => {
        if (!cancelled) setExplanation(res?.explanation ?? null)
      })
      .catch(() => {
        if (!cancelled) setExplanation(null)
      })
      .finally(() => {
        if (!cancelled) setExplanationLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [client, selectedTask?.taskId, selectedTask?.status])

  // Lazy load Task Package Docs when a task is selected
  useEffect(() => {
    const tid = selectedTask?.taskId
    if (!tid) {
      setDocs([])
      setPackageDir(null)
      setActiveDocKey(null)
      setDocReaderOpen(false)
      return
    }
    let cancelled = false
    setDocsLoading(true)
    setCertificate(null)
    void client
      .getHarnessTaskDocs(tid)
      .then((res) => {
        if (cancelled) return
        const list = res?.docs ?? []
        const readable = list.filter(isHumanReadableTaskDoc)
        setDocs(list)
        setPackageDir(res?.packageDir ?? null)
        setShowAllFiles(false)
        setActiveDocKey(pickDefaultDocKey(readable.length > 0 ? readable : list))
        setInlineViewMode("preview")
      })
      .catch(() => {
        if (!cancelled) {
          setDocs([])
          setPackageDir(null)
          setActiveDocKey(null)
        }
      })
      .finally(() => {
        if (!cancelled) setDocsLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [client, selectedTask?.taskId])

  const taskSubmission = useMemo(() => {
    if (!selectedTask?.submissionId) return null
    return (overview?.submissions ?? []).find((s) => s.submissionId === selectedTask.submissionId) ?? null
  }, [overview?.submissions, selectedTask])

  const taskExecutions = useMemo(() => {
    if (!selectedTask) return []
    return (overview?.executions ?? []).filter((e) => e.taskId === selectedTask.taskId)
  }, [overview?.executions, selectedTask])

  const taskReviews = useMemo(() => {
    if (!taskSubmission) return []
    return (overview?.executionReviews ?? []).filter((r) => r.submissionId === taskSubmission.submissionId)
  }, [overview?.executionReviews, taskSubmission])

  const lifecycleStage = useMemo(() => {
    if (!selectedTask) return 0
    if (selectedTask.status === "DONE") return 5
    if (selectedTask.status === "IN_REVIEW") return taskReviews.length > 0 ? 4 : 3
    if (selectedTask.status === "ACTIVE" || taskExecutions.length > 0) return 2
    return 1
  }, [selectedTask, taskExecutions.length, taskReviews.length])

  const readableDocs = useMemo(() => docs.filter(isHumanReadableTaskDoc), [docs])
  const hiddenRawCount = useMemo(
    () => (readableDocs.length > 0 ? docs.length - readableDocs.length : 0),
    [docs.length, readableDocs.length],
  )
  const visibleDocs = useMemo(
    () => (showAllFiles || readableDocs.length === 0 ? docs : readableDocs),
    [showAllFiles, readableDocs, docs],
  )

  const activeDoc = useMemo(
    () => visibleDocs.find((d) => docKey(d) === activeDocKey) ?? visibleDocs[0] ?? null,
    [visibleDocs, activeDocKey],
  )

  const folderSummaries = useMemo(() => {
    const counts = new Map<string, number>()
    for (const d of visibleDocs) {
      const rel = docKey(d)
      const slash = rel.indexOf("/")
      if (slash > 0) {
        const top = rel.slice(0, slash)
        counts.set(top, (counts.get(top) ?? 0) + 1)
      }
    }
    return Array.from(counts.entries()).map(([name, count]) => ({ name, count }))
  }, [visibleDocs])

  const overviewHighlightDocs = useMemo(() => {
    const htmls = visibleDocs.filter((d) => resolveDocKind(d) === "html")
    const rootDocs = visibleDocs.filter((d) => !docKey(d).includes("/") && resolveDocKind(d) !== "html")
    const merged = [...htmls, ...rootDocs]
    return merged.length > 0 ? merged.slice(0, 6) : visibleDocs.slice(0, 6)
  }, [visibleDocs])

  const progressDoc = useMemo(
    () => docs.find((d) => !d.dir && d.name.toLowerCase() === "progress.md") ?? docs.find((d) => d.name.toLowerCase() === "progress.md"),
    [docs],
  )
  const closeoutDoc = useMemo(
    () => docs.find((d) => !d.dir && d.name.toLowerCase() === "closeout.md") ?? docs.find((d) => d.name.toLowerCase() === "closeout.md"),
    [docs],
  )

  const openDocInReader = (key: string) => {
    setActiveDocKey(key)
    setInlineViewMode("preview")
    setDocReaderOpen(true)
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      {/* Sub-mode Bar */}
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-3 border-b border-zinc-200/80 bg-white px-6 py-2.5 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
        <SegmentedControl
          size="sm"
          value={subMode}
          onValueChange={setSubMode}
          options={[
            { value: "board", label: t("harness.work.board"), icon: Kanban, count: tasks.length },
            { value: "list", label: t("harness.work.list"), icon: List, count: tasks.length },
            { value: "progress", label: t("harness.work.progress"), icon: Activity },
            { value: "works", label: t("harness.work.works"), icon: Layers, count: works.length },
            { value: "todos", label: t("harness.work.todos"), icon: ListTodo, count: todos.length },
          ]}
        />

        <div className="flex items-center gap-2">
          {subMode === "board" && (
            <button
              type="button"
              onClick={() => setHideDoneOnBoard((v) => !v)}
              className={cn(
                "inline-flex h-8 items-center gap-1.5 rounded-xl border px-2.5 text-[11.5px] transition-colors cursor-pointer",
                hideDoneOnBoard
                  ? "border-blue-300 bg-blue-50/70 font-medium text-blue-700 dark:border-blue-800 dark:bg-blue-500/16 dark:text-blue-300"
                  : "border-zinc-200/90 bg-white text-zinc-600 hover:bg-zinc-50 dark:hover:bg-white/[0.07] dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300",
              )}
            >
              <EyeOff className="h-3.5 w-3.5" />
              <span>{t("harness.work.hideCompleted")}</span>
            </button>
          )}
          {(subMode === "board" || subMode === "list" || subMode === "progress") && (
            <div className="relative w-56">
              <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-zinc-400" />
              <Input
                type="text"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                placeholder={t("harness.work.filterPlaceholder")}
                className="rounded-xl bg-[#FAFAFB] pr-7 pl-8 text-[12px] focus:bg-white dark:bg-[#111114] dark:focus:bg-[#141418]"
              />
              {search && (
                <Tip content={t("common.clearSearch")}>
                  <button
                    type="button"
                    onClick={() => setSearch("")}
                    aria-label={t("common.clearSearch")}
                    className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-0.5 text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                  >
                    <X className="h-3 w-3" />
                  </button>
                </Tip>
              )}
            </div>
          )}
          <Button
            size="sm"
            variant="outline"
            onClick={() =>
              onSwitchToHarnessChat(
                subMode === "works"
                  ? t("harness.prompts.newWork")
                  : subMode === "todos"
                    ? t("harness.prompts.organizeTodos")
                    : t("harness.prompts.newTask"),
              )
            }
          >
            <Sparkles className="h-3.5 w-3.5 text-blue-500" />
            <span>
              {subMode === "works"
                ? t("harness.work.newWork")
                : subMode === "todos"
                  ? t("harness.work.organizeTodos")
                  : t("harness.work.newTask")}
            </span>
          </Button>
        </div>
      </div>

      <SurfaceOverlapAdvisoryStrip
        overlaps={overview?.surfaceOverlaps ?? []}
        truncated={overview?.surfaceOverlapsTruncated}
        onSelectTask={(tid) => setSelectedTaskId(tid)}
        onAddDependsOn={(fromId, toId) =>
          runAction(`dep:${fromId}:${toId}`, async () => { await client.addHarnessRelation({ type: "DEPENDS_ON", fromId, toId }) }, t("overlap.dependsOnAddedToast", { from: fromId, to: toId }))
        }
        busyKey={busyAction}
        testId="workboard-surface-overlap-strip"
        className="shrink-0 border-b border-[var(--ai4j-border-subtle)]"
      />

      {/* Mode 1 & 2: Board or List + Right Task Detail */}
      {(subMode === "board" || subMode === "list") && (
        <div className="flex min-h-0 flex-1 overflow-hidden">
          {subMode === "board" ? (
            <div className="min-w-0 flex-1 overflow-x-auto overflow-y-hidden bg-[#FAFAFB] p-4 dark:bg-[#0B0B0D]">
              <div
                className={cn(
                  "grid h-full gap-3",
                  hideDoneOnBoard ? "min-w-[480px] grid-cols-3" : "min-w-[640px] grid-cols-4",
                )}
              >
                {(hideDoneOnBoard ? kanbanColumns.filter((c) => c.id !== "done") : kanbanColumns).map((col) => {
                  const colTasks = filteredTasks.filter((item) => col.matches(item.status))
                  return (
                    <div
                      key={col.id}
                      className="flex min-h-0 flex-col rounded-2xl border border-zinc-200/75 bg-white/80 dark:border-zinc-800/75 dark:bg-zinc-900/50"
                    >
                      <div className="flex shrink-0 items-center justify-between border-b border-zinc-100 px-3.5 py-2.5 dark:border-zinc-800/80">
                        <div className="flex items-center gap-2 text-[12px] font-semibold text-zinc-700 dark:text-zinc-200">
                          <span className={cn("h-2 w-2 rounded-full", col.dot)} />
                          <span>{col.label}</span>
                        </div>
                        <span className="font-mono text-[11px] text-zinc-400">{colTasks.length}</span>
                      </div>
                      <div className="min-h-0 flex-1 space-y-2 overflow-y-auto p-2.5" style={{ scrollbarWidth: "thin" }}>
                        {colTasks.length === 0 ? (
                          <div className="py-8 text-center text-[11.5px] text-zinc-400">
                            {t("harness.work.noTasks")}
                          </div>
                        ) : (
                          colTasks.map((item) => {
                            const active = selectedTask?.taskId === item.taskId
                            return (
                              <button
                                key={item.taskId}
                                type="button"
                                onClick={() => setSelectedTaskId(item.taskId)}
                                className={cn(
                                  "w-full rounded-xl border bg-white p-3 text-left transition-all hover:border-blue-300 active:scale-[0.99] dark:bg-[#161619] dark:hover:border-blue-700 cursor-pointer",
                                  active
                                    ? "border-blue-500 ring-1 ring-blue-500/60 dark:border-blue-400"
                                    : "border-zinc-200/80 dark:border-zinc-800",
                                )}
                              >
                                <div className="line-clamp-2 text-[12.5px] font-medium leading-snug text-zinc-900 dark:text-zinc-100">
                                  {item.pinned ? "📌 " : ""}
                                  {item.title}
                                </div>
                                <div className="mt-2 flex items-center justify-between gap-1.5 font-mono text-[10px] text-zinc-400">
                                  <span className="shrink-0 rounded bg-zinc-100 px-1.5 py-0.5 text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                                    {formatVerticalLabel(item.verticalKind)}
                                  </span>
                                  <span className="truncate" title={item.taskId}>
                                    {formatShortId(item.taskId)}
                                  </span>
                                </div>
                              </button>
                            )
                          })
                        )}
                      </div>
                    </div>
                  )
                })}
              </div>
            </div>
          ) : (
            /* List Left Rail with Status Filter */
            <div className="flex w-[340px] shrink-0 flex-col border-r border-zinc-200/80 bg-[#FAFAFB] dark:border-zinc-800/80 dark:bg-[#111113]">
              <div className="flex shrink-0 flex-wrap items-center gap-1 border-b border-zinc-200/70 px-3 py-2 dark:border-zinc-800/70">
                {(
                  [
                    ["open", t("harness.work.filterOpen")],
                    ["all", t("common.all")],
                    ["active", t("common.inProgress")],
                    ["review", t("common.inReview")],
                    ["done", t("common.completed")],
                  ] as const
                ).map(([id, label]) => (
                  <button
                    key={id}
                    type="button"
                    onClick={() => setListFilter(id)}
                    className={cn(
                      "rounded-lg px-2 py-1 text-[11px] transition-colors cursor-pointer",
                      listFilter === id
                        ? "bg-white font-medium text-zinc-900 shadow-2xs ring-1 ring-zinc-200/80 dark:bg-zinc-800 dark:text-zinc-100 dark:ring-zinc-700"
                        : "text-zinc-500 hover:text-zinc-800 dark:hover:text-zinc-100 dark:text-zinc-400",
                    )}
                  >
                    {label}
                  </button>
                ))}
              </div>
              <div className="min-h-0 flex-1 divide-y divide-zinc-100 overflow-y-auto dark:divide-zinc-800/70">
                {filteredTasks.length === 0 ? (
                  <div className="px-4 py-10 text-center text-[12.5px] text-zinc-400">
                    {t("harness.work.noMatchingTasks")}
                  </div>
                ) : (
                  filteredTasks.map((item) => {
                    const active = selectedTask?.taskId === item.taskId
                    const meta = statusMeta(item.status)
                    return (
                      <button
                        key={item.taskId}
                        type="button"
                        onClick={() => setSelectedTaskId(item.taskId)}
                        className={cn(
                          "flex w-full items-start justify-between gap-2 border-l-2 px-3.5 py-3 text-left transition-colors cursor-pointer",
                          active
                            ? "border-l-blue-500 bg-blue-50/60 dark:bg-blue-500/12"
                            : "border-l-transparent hover:bg-white/90 dark:hover:bg-zinc-900/60",
                        )}
                      >
                        <div className="min-w-0 flex-1">
                          <div className="line-clamp-2 text-[12.5px] font-medium text-zinc-900 dark:text-zinc-100">
                            {item.title}
                          </div>
                          <div className="mt-1 font-mono text-[10.5px] text-zinc-400" title={item.taskId}>
                            {formatShortId(item.taskId)}
                          </div>
                        </div>
                        <Badge variant={meta.variant}>{meta.label}</Badge>
                      </button>
                    )
                  })
                )}
              </div>
            </div>
          )}

          {/* Right Task Detail Pane */}
          {selectedTask && (
            <div
              className={cn(
                "flex min-h-0 min-w-0 flex-col overflow-hidden border-l border-zinc-200/85 bg-white dark:border-zinc-800 dark:bg-[#0C0C0E]",
                subMode === "board" ? "w-[440px] max-w-[46%] shrink-0" : "flex-1",
              )}
            >
              {/* Detail Header */}
              <div className="shrink-0 space-y-2 border-b border-zinc-100 px-5 py-3.5 dark:border-zinc-800/80">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex min-w-0 items-center gap-1.5">
                    <Badge variant={statusMeta(selectedTask.status).variant}>
                      {statusMeta(selectedTask.status).label}
                    </Badge>
                    <button
                      type="button"
                      onClick={() => {
                        void navigator.clipboard?.writeText(selectedTask.taskId)
                        setCopiedTaskId(true)
                        window.setTimeout(() => setCopiedTaskId(false), 1400)
                      }}
                      title={selectedTask.taskId}
                      className="inline-flex items-center gap-1 rounded px-1 py-0.5 font-mono text-[11px] text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                    >
                      <span>{formatShortId(selectedTask.taskId)}</span>
                      {copiedTaskId ? (
                        <Check className="h-2.5 w-2.5 text-emerald-500" />
                      ) : (
                        <Copy className="h-2.5 w-2.5 opacity-70" />
                      )}
                    </button>
                  </div>
                  {subMode === "board" && (
                    <Tip content={t("harness.work.closeDetailTip")}>
                      <button
                        type="button"
                        onClick={() => setSelectedTaskId(null)}
                        aria-label={t("harness.work.closeDetailTip")}
                        className="shrink-0 rounded-lg p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                      >
                        <X className="h-4 w-4" />
                      </button>
                    </Tip>
                  )}
                </div>
                <h3
                  className="line-clamp-2 text-[14px] font-semibold leading-snug text-zinc-900 dark:text-zinc-100"
                  title={packageDir || undefined}
                >
                  {selectedTask.title}
                </h3>
                <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
                  {docs.length > 0 && (
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() => setDocReaderOpen(true)}
                    >
                      <Maximize2 className="h-3.5 w-3.5 text-blue-500" />
                      <span>{t("harness.work.openReader")}</span>
                    </Button>
                  )}
                  <Button
                    size="sm"
                    variant="outline"
                    onClick={() =>
                      onSwitchToHarnessChat(
                        t("harness.prompts.followUpTask", {
                          id: selectedTask.taskId,
                          title: selectedTask.title,
                        }),
                      )
                    }
                  >
                    <MessageSquare className="h-3.5 w-3.5" />
                    <span>{t("harness.work.followUpInChat")}</span>
                  </Button>
                  {selectedTask.status !== "DONE" && selectedTask.status !== "CANCELLED" && (
                    <DropdownMenu>
                      <DropdownMenuTrigger asChild>
                        <Button
                          size="sm"
                          variant="ghost"
                          className="h-7 w-7 px-0 text-zinc-500 dark:text-zinc-400"
                          aria-label={t("harness.work.moreActions")}
                          title={t("harness.work.moreActions")}
                        >
                          <MoreHorizontal className="h-4 w-4" />
                        </Button>
                      </DropdownMenuTrigger>
                      <DropdownMenuContent align="end">
                        <DropdownMenuItem onSelect={() => openDirectDispatch(selectedTask)}>
                          <Play className="h-3.5 w-3.5 text-blue-500" />
                          <span>{t("harness.work.dispatchWorker")}</span>
                        </DropdownMenuItem>
                      </DropdownMenuContent>
                    </DropdownMenu>
                  )}
                </div>
              </div>

              {/* Detail Underline Tabs */}
              <div className="flex shrink-0 items-center gap-1 border-b border-zinc-100 px-5 dark:border-zinc-800/80">
                {(
                  [
                    ["overview", t("harness.work.tabOverview"), 0],
                    ["docs", t("harness.work.tabDocs"), visibleDocs.length],
                    ["executions", t("harness.work.tabExecutions"), taskExecutions.length],
                    ["closeout", t("harness.work.tabCloseout"), taskSubmission ? 1 : 0],
                  ] as const
                ).map(([id, label, count]) => (
                  <button
                    key={id}
                    type="button"
                    onClick={() => setDetailTab(id)}
                    className={cn(
                      "relative inline-flex items-center gap-1 px-2.5 py-2.5 text-[12px] transition-colors cursor-pointer",
                      detailTab === id
                        ? "font-semibold text-zinc-900 after:absolute after:right-1 after:bottom-0 after:left-1 after:h-0.5 after:rounded-full after:bg-blue-600 dark:text-zinc-100"
                        : "text-zinc-500 hover:text-zinc-800 dark:hover:text-zinc-100 dark:text-zinc-400",
                    )}
                  >
                    <span>{label}</span>
                    {count > 0 && <span className="font-mono text-[10.5px] text-zinc-400">{count}</span>}
                  </button>
                ))}
              </div>

              {/* Detail Body */}
              <div
                className={cn(
                  "min-h-0 flex-1",
                  detailTab === "docs" && subMode === "list"
                    ? "flex overflow-hidden p-0"
                    : "overflow-y-auto px-5 py-4",
                )}
              >
                {detailTab === "overview" && (
                  <div className="space-y-4">
                    {/* 5-Stage Lifecycle Rail */}
                    <div className="rounded-2xl border border-zinc-200/80 bg-[#FAFAFB] px-4 py-3.5 dark:border-zinc-800 dark:bg-zinc-900/50">
                      <div className="flex items-center justify-between gap-1.5">
                        {[
                          t("harness.work.stagePlan"),
                          t("harness.work.stageExec"),
                          t("harness.work.stageSubmit"),
                          t("harness.work.stageReview"),
                          t("harness.work.stageDone"),
                        ].map((stepLabel, idx) => {
                          const done = idx < lifecycleStage || selectedTask.status === "DONE"
                          const current = idx === lifecycleStage && selectedTask.status !== "DONE"
                          return (
                            <div key={stepLabel} className="flex flex-1 items-center gap-1.5 last:flex-none">
                              <span
                                className={cn(
                                  "flex h-5 w-5 shrink-0 items-center justify-center rounded-full text-[10px] font-semibold",
                                  done
                                    ? "bg-emerald-500 text-white"
                                    : current
                                      ? "bg-blue-600 text-white"
                                      : "bg-zinc-200/80 text-zinc-500 dark:bg-zinc-800",
                                )}
                              >
                                {done ? <Check className="h-3 w-3" /> : idx + 1}
                              </span>
                              <span className="whitespace-nowrap text-[11.5px] text-zinc-600 dark:text-zinc-300">
                                {stepLabel}
                              </span>
                              {idx < 4 && (
                                <div className={cn("h-px flex-1", done ? "bg-emerald-400" : "bg-zinc-200 dark:bg-zinc-800")} />
                              )}
                            </div>
                          )
                        })}
                      </div>
                      {selectedTask.goal && (
                        <div className="mt-3 border-t border-zinc-200/70 pt-2.5 text-[12.5px] leading-relaxed text-zinc-600 dark:border-zinc-800 dark:text-zinc-300">
                          {selectedTask.goal}
                        </div>
                      )}
                    </div>

                    {/* Live / Latest Worker Activity for this Task (Worktree + Git Diff + Live Jump) */}
                    {(() => {
                      const taskActivities = (overview?.agents?.activities ?? []).filter(
                        (a) => a.taskId === selectedTask.taskId,
                      )
                      const latestAct = taskActivities[0] as
                        | (typeof taskActivities[number] & {
                            worktreeBranch?: string
                            gitDiffStat?: string
                          })
                        | undefined
                      if (!latestAct) return null
                      return (
                        <div className="rounded-2xl border border-blue-200/75 bg-blue-50/40 px-4 py-3 text-[12px] dark:border-blue-500/20 dark:bg-blue-500/12">
                          <div className="flex flex-wrap items-center justify-between gap-2">
                            <div className="flex min-w-0 items-center gap-2">
                              {latestAct.status === "running" ? (
                                <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                              ) : (
                                <Activity className="h-3.5 w-3.5 shrink-0 text-blue-500" />
                              )}
                              <span className="truncate font-medium text-zinc-900 dark:text-zinc-100">
                                {latestAct.label || latestAct.id}
                              </span>
                              <Badge variant={latestAct.status === "running" ? "blue" : latestAct.status === "failed" ? "rose" : "emerald"}>
                                {activityStatusLabel(latestAct.status)}
                              </Badge>
                              {latestAct.worktreeBranch && (
                                <span className="inline-flex items-center gap-1 rounded-md bg-white/80 px-1.5 py-0.5 font-mono text-[10.5px] text-zinc-600 dark:bg-white/[0.08] dark:text-zinc-300">
                                  <GitBranch className="h-2.5 w-2.5 text-emerald-500" />
                                  <span>{latestAct.worktreeBranch}</span>
                                </span>
                              )}
                            </div>
                            <div className="flex shrink-0 items-center gap-2">
                              {latestAct.worktreeBranch && latestAct.status !== "running" && (
                                <Button
                                  size="sm"
                                  variant="outline"
                                  className="h-6 px-2 text-[11px]"
                                  disabled={busyAction === `merge-${selectedTask.taskId}`}
                                  onClick={() =>
                                    void runAction(
                                      `merge-${selectedTask.taskId}`,
                                      async () => {
                                        const res = await client.mergeTaskWorktree({
                                          taskId: selectedTask.taskId,
                                          branch: latestAct.worktreeBranch,
                                          cleanup: true,
                                        })
                                        if (!res.ok) {
                                          throw new Error(
                                            res.conflicted
                                              ? t("harness.work.mergeWorktreeConflict")
                                              : res.error || "Worktree merge failed",
                                          )
                                        }
                                      },
                                      t("harness.work.mergeWorktreeSuccess"),
                                    )
                                  }
                                >
                                  {busyAction === `merge-${selectedTask.taskId}` ? (
                                    <Loader2 className="h-3 w-3 animate-spin" />
                                  ) : (
                                    <GitMerge className="h-3 w-3 text-emerald-500" />
                                  )}
                                  <span>
                                    {busyAction === `merge-${selectedTask.taskId}`
                                      ? t("harness.work.mergingWorktree")
                                      : t("harness.work.mergeWorktreeBtn")}
                                  </span>
                                </Button>
                              )}
                              <button
                                type="button"
                                onClick={() => onNavigate("live")}
                                className="shrink-0 text-[11.5px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                              >
                                {t("harness.work.viewLiveFloor")}
                              </button>
                            </div>
                          </div>
                          {latestAct.gitDiffStat && (
                            <pre className="mt-2 overflow-x-auto rounded-lg bg-white/80 px-2.5 py-1.5 font-mono text-[11px] text-zinc-700 dark:bg-[#111114] dark:text-zinc-300">
                              {latestAct.gitDiffStat}
                            </pre>
                          )}
                        </div>
                      )
                    })()}

                    {/* Blocker Diagnostics */}
                    {selectedTask.status !== "DONE" && selectedTask.status !== "CANCELLED" && (
                      <div
                        className={cn(
                          "rounded-2xl border px-4 py-3 text-[12px]",
                          explanation?.blocked
                            ? "border-amber-200/85 bg-amber-50/55 text-amber-950 dark:border-amber-900/50 dark:bg-amber-500/12 dark:text-amber-200"
                            : "border-emerald-200/80 bg-emerald-50/45 text-emerald-900 dark:border-emerald-900/50 dark:bg-emerald-500/12 dark:text-emerald-200",
                        )}
                      >
                        {explanationLoading ? (
                          <div className="flex items-center gap-2 text-zinc-500">
                            <Loader2 className="h-3.5 w-3.5 animate-spin" />
                            <span>{t("harness.work.checkingGate")}</span>
                          </div>
                        ) : explanation ? (
                          <div className="space-y-1.5">
                            <div className="flex items-center gap-1.5 font-medium">
                              {explanation.blocked ? (
                                <AlertCircle className="h-3.5 w-3.5 text-amber-600" />
                              ) : (
                                <CheckCircle2 className="h-3.5 w-3.5 text-emerald-600" />
                              )}
                              <span>
                                {explanation.blocked ? t("harness.work.gateBlocked") : t("harness.work.gateClear")}
                              </span>
                            </div>
                            {explanation.summary && <div className="opacity-90">{explanation.summary}</div>}
                            {(explanation.blockers ?? []).map((b, i) => (
                              <div key={i} className="rounded-lg bg-white/75 px-2.5 py-1.5 text-[11.5px] dark:bg-zinc-950/40">
                                <span className="font-mono font-semibold">{b.code}</span>: {b.message}
                              </div>
                            ))}
                          </div>
                        ) : (
                          <span className="text-zinc-500">{t("harness.work.noBlockers")}</span>
                        )}
                      </div>
                    )}

                    {/* Structured Semantic Task Package Highlights & Folder Pills */}
                    {docsLoading ? (
                      <div className="space-y-2">
                        {[0, 1].map((i) => (
                          <div
                            key={i}
                            className="h-[68px] animate-pulse rounded-xl border border-zinc-200/70 bg-zinc-100/70 dark:border-zinc-800 dark:bg-zinc-900/50"
                          />
                        ))}
                      </div>
                    ) : visibleDocs.length > 0 ? (
                      <div className="space-y-2.5">
                        <div className="flex items-center justify-between">
                          <span className="text-[11.5px] font-semibold text-zinc-500">
                            {t("harness.work.packageDocs")} ({visibleDocs.length})
                          </span>
                          <button
                            type="button"
                            onClick={() => setDocReaderOpen(true)}
                            className="inline-flex items-center gap-1 text-[11.5px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                          >
                            <Maximize2 className="h-3 w-3" />
                            <span>{t("harness.work.openReader")}</span>
                          </button>
                        </div>
                        {folderSummaries.length > 0 && (
                          <div className="flex flex-wrap gap-1.5">
                            {folderSummaries.map((folder) => (
                              <button
                                key={folder.name}
                                type="button"
                                onClick={() => setDetailTab("docs")}
                                className="inline-flex items-center gap-1.5 rounded-lg border border-zinc-200/85 bg-[#FAFAFB] px-2.5 py-1 font-mono text-[11.5px] text-zinc-700 transition-colors hover:border-blue-400 hover:bg-blue-50/40 dark:hover:bg-blue-500/15 hover:text-blue-700 dark:hover:text-blue-300 dark:border-zinc-700/80 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:border-blue-600 cursor-pointer"
                              >
                                <Folder className="h-3.5 w-3.5 text-amber-500/85" />
                                <span>{folder.name}/</span>
                                <span className="text-[10.5px] text-zinc-400">{folder.count}</span>
                              </button>
                            ))}
                          </div>
                        )}
                        <div className="space-y-2">
                          {overviewHighlightDocs.map((d) => (
                            <TaskDocSummaryCard
                              key={docKey(d)}
                              doc={d}
                              onOpen={() => openDocInReader(docKey(d))}
                            />
                          ))}
                        </div>
                      </div>
                    ) : null}
                  </div>
                )}

                {detailTab === "docs" && (
                  subMode === "list" ? (
                    /* HA-GUI Style Inline Split Pane: Left Task Files Tree | Right Multi-Format Body */
                    docsLoading ? (
                      <div className="flex flex-1 items-center justify-center gap-2 text-[12.5px] text-zinc-400">
                        <Loader2 className="h-4 w-4 animate-spin" />
                        <span>{t("harness.work.loadingDocs")}</span>
                      </div>
                    ) : docs.length === 0 ? (
                      <div className="flex flex-1 items-center justify-center text-[12.5px] text-zinc-400">
                        {t("harness.work.noDocs")}
                      </div>
                    ) : (
                      <div className="flex min-h-0 flex-1 overflow-hidden">
                        <aside className="flex w-[240px] shrink-0 flex-col border-r border-zinc-200/80 bg-[#F8F9FB] dark:border-zinc-800/80 dark:bg-[#111113]">
                          <div className="flex shrink-0 items-center justify-between px-3.5 pt-2.5 pb-1.5 text-[11px] font-semibold tracking-wider text-zinc-500 uppercase dark:text-zinc-400">
                            <span>{t("harness.work.packageDocs")}</span>
                            <span className="font-mono text-[10.5px] text-zinc-400">{visibleDocs.length}</span>
                          </div>
                          <TaskFilesTree
                            docs={visibleDocs}
                            activeDocKey={activeDoc ? docKey(activeDoc) : null}
                            onSelectDoc={(key) => {
                              setActiveDocKey(key)
                              setInlineViewMode("preview")
                            }}
                            compact
                            hiddenCount={hiddenRawCount}
                            showAllFiles={showAllFiles}
                            onToggleShowAllFiles={() => setShowAllFiles((v) => !v)}
                          />
                        </aside>
                        {activeDoc && (
                          <TaskDocBodyPane
                            doc={activeDoc}
                            viewMode={inlineViewMode}
                            onViewModeChange={setInlineViewMode}
                            compact
                          />
                        )}
                      </div>
                    )
                  ) : (
                    /* Board Mode Drawer: Collapsible HA-GUI Task Files Tree (click opens wide Reader) */
                    <div className="space-y-3">
                      {docsLoading ? (
                        <div className="flex items-center gap-2 py-8 text-[12.5px] text-zinc-400">
                          <Loader2 className="h-4 w-4 animate-spin" />
                          <span>{t("harness.work.loadingDocs")}</span>
                        </div>
                      ) : visibleDocs.length === 0 ? (
                        <div className="py-8 text-center text-[12.5px] text-zinc-400">
                          {t("harness.work.noDocs")}
                        </div>
                      ) : (
                        <div className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-[#F8F9FB] dark:border-zinc-800 dark:bg-[#111113]">
                          <div className="flex items-center justify-between border-b border-zinc-200/70 px-3.5 py-2 dark:border-zinc-800/80">
                            <span className="text-[11px] font-semibold tracking-wider text-zinc-500 uppercase dark:text-zinc-400">
                              {t("harness.work.packageDocs")} ({visibleDocs.length})
                            </span>
                            <button
                              type="button"
                              onClick={() => setDocReaderOpen(true)}
                              className="inline-flex items-center gap-1 text-[11.5px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                            >
                              <Maximize2 className="h-3 w-3" />
                              <span>{t("harness.work.openReader")}</span>
                            </button>
                          </div>
                          <div className="py-2">
                            <TaskFilesTree
                              docs={visibleDocs}
                              activeDocKey={activeDoc ? docKey(activeDoc) : null}
                              onSelectDoc={(key) => openDocInReader(key)}
                              hiddenCount={hiddenRawCount}
                              showAllFiles={showAllFiles}
                              onToggleShowAllFiles={() => setShowAllFiles((v) => !v)}
                            />
                          </div>
                        </div>
                      )}
                    </div>
                  )
                )}

                {detailTab === "executions" && (
                  <div className="space-y-2.5">
                    {taskExecutions.length === 0 ? (
                      <div className="flex flex-col items-center gap-2.5 py-8 text-center text-[12.5px] text-zinc-400">
                        <span>{t("harness.work.noExecutions")}</span>
                        {progressDoc && (
                          <Button
                            size="sm"
                            variant="outline"
                            onClick={() => openDocInReader(docKey(progressDoc))}
                          >
                            <FileText className="h-3.5 w-3.5 text-blue-500" />
                            <span>{t("harness.work.viewProgressDoc")}</span>
                          </Button>
                        )}
                      </div>
                    ) : (
                      taskExecutions.map((ex) => {
                        const isLive = ex.status === "RUNNING" || ex.status === "READY" || ex.status === "WAITING"
                        return (
                          <div
                            key={ex.executionId}
                            className="space-y-2 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-3 text-[12px] dark:border-zinc-800 dark:bg-zinc-900/50"
                          >
                            <div className="flex items-center justify-between gap-2">
                              <span className="font-mono font-medium text-zinc-800 dark:text-zinc-200" title={ex.executionId}>
                                {formatShortId(ex.executionId)}
                              </span>
                              <div className="flex items-center gap-2">
                                <span className="text-[11px] text-zinc-400">
                                  {formatRelativeTime(ex.updatedAtEpochMs)}
                                </span>
                                <Badge variant={ex.status === "SUCCEEDED" ? "emerald" : isLive ? "blue" : "default"}>
                                  {activityStatusLabel(ex.status)}
                                </Badge>
                              </div>
                            </div>
                            {ex.inputSummary && (
                              <div className="rounded-lg bg-white p-2 font-mono text-[11px] text-zinc-600 dark:bg-zinc-950 dark:text-zinc-300">
                                {ex.inputSummary}
                              </div>
                            )}
                            {isLive && (
                              <div className="flex gap-1.5 pt-1">
                                <Input
                                  type="text"
                                  value={steerDrafts[ex.executionId] ?? ""}
                                  onChange={(e) =>
                                    setSteerDrafts((prev) => ({ ...prev, [ex.executionId]: e.target.value }))
                                  }
                                  placeholder={t("harness.work.steerPlaceholder")}
                                  className="h-7 flex-1 text-[11.5px]"
                                />
                                <Button
                                  size="sm"
                                  variant="outline"
                                  disabled={!steerDrafts[ex.executionId]?.trim()}
                                  onClick={() =>
                                    void runAction(
                                      `steer-${ex.executionId}`,
                                      async () => {
                                        await client.steerExecution(ex.executionId, steerDrafts[ex.executionId].trim())
                                        setSteerDrafts((prev) => ({ ...prev, [ex.executionId]: "" }))
                                      },
                                      t("harness.work.steerSent"),
                                    )
                                  }
                                >
                                  <Send className="h-3 w-3" />
                                </Button>
                              </div>
                            )}
                          </div>
                        )
                      })
                    )}
                  </div>
                )}

                {detailTab === "closeout" && (
                  <div className="space-y-4">
                    {selectedTask.status === "DONE" ? (
                      <div className="flex flex-wrap items-center justify-between gap-2.5 rounded-2xl border border-emerald-200/80 bg-emerald-50/50 px-4 py-3 text-[12.5px] text-emerald-800 dark:border-emerald-900/50 dark:bg-emerald-500/12 dark:text-emerald-300">
                        <div className="flex items-center gap-2">
                          <FileCheck2 className="h-4 w-4 shrink-0" />
                          <span>{t("harness.work.taskCompleted")}</span>
                        </div>
                        {closeoutDoc && (
                          <button
                            type="button"
                            onClick={() => openDocInReader(docKey(closeoutDoc))}
                            className="shrink-0 font-medium text-emerald-700 underline-offset-2 hover:underline dark:text-emerald-300 cursor-pointer"
                          >
                            {t("harness.work.viewCloseoutDoc")}
                          </button>
                        )}
                      </div>
                    ) : taskSubmission ? (
                      <div className="space-y-3 rounded-2xl border border-amber-200/85 bg-amber-50/40 p-4 dark:border-amber-900/60 dark:bg-amber-500/12">
                        <div className="text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                          {taskSubmission.completionClaim}
                        </div>
                        <div className="flex flex-wrap gap-2">
                          <Button
                            size="sm"
                            variant="outline"
                            disabled={busyAction === "auto-review"}
                            onClick={() =>
                              void runAction(
                                "auto-review",
                                async () => {
                                  await client.dispatchReviewer({
                                    submissionId: taskSubmission.submissionId,
                                    runtimeInstanceId: defaultRuntimeId,
                                  })
                                },
                                t("harness.work.autoReviewDone"),
                              )
                            }
                          >
                            <Sparkles className="h-3.5 w-3.5 text-violet-500" />
                            <span>{t("harness.work.autoReview")}</span>
                          </Button>
                          {!isStrict && (
                            <Button
                              size="sm"
                              variant="primary"
                              onClick={() =>
                                void runAction(
                                  "complete-std",
                                  async () => {
                                    const res = await approveAndCompleteTaskAsOwner(client, {
                                      taskId: selectedTask.taskId,
                                      submissionId: taskSubmission.submissionId,
                                      submissionDigest: taskSubmission.submissionDigest,
                                      rationale: "Approved by human owner",
                                    })
                                    setCertificate(res.deliveryCertificate)
                                  },
                                  t("harness.work.approveDone"),
                                )
                              }
                            >
                              <CheckCircle2 className="h-3.5 w-3.5" />
                              <span>{t("harness.work.approveCloseout")}</span>
                            </Button>
                          )}
                        </div>
                        {isStrict && (
                          <div className="space-y-2 border-t border-amber-200/70 pt-3">
                            <Input
                              type="text"
                              value={reviewNote}
                              onChange={(e) => setReviewNote(e.target.value)}
                              placeholder={t("harness.work.reviewNotePlaceholder")}
                              className="text-[12px]"
                            />
                            <Input
                              type="text"
                              value={consentNote}
                              onChange={(e) => setConsentNote(e.target.value)}
                              placeholder={t("harness.work.consentNotePlaceholder")}
                              className="text-[12px]"
                            />
                            <Button
                              size="sm"
                              variant="primary"
                              onClick={() =>
                                void runAction(
                                  "strict-signoff",
                                  async () => {
                                    await client.submitExecutionReview({
                                      submissionId: taskSubmission.submissionId,
                                      verdict: "APPROVED",
                                      findingsSummary: reviewNote || "Owner approved",
                                    })
                                    const res = await approveAndCompleteTaskAsOwner(client, {
                                      taskId: selectedTask.taskId,
                                      submissionId: taskSubmission.submissionId,
                                      submissionDigest: taskSubmission.submissionDigest,
                                      rationale: consentNote || "Signed off by human owner",
                                    })
                                    setCertificate(res.deliveryCertificate)
                                  },
                                  t("harness.work.signDone"),
                                )
                              }
                            >
                              {t("harness.work.signAndComplete")}
                            </Button>
                          </div>
                        )}
                      </div>
                    ) : (
                      <div className="space-y-3 rounded-2xl border border-zinc-200/80 bg-[#FAFAFB] p-4 text-[12.5px] text-zinc-500 dark:border-zinc-800 dark:bg-zinc-900/50">
                        <div>{t("harness.work.noSubmission")}</div>
                        <Button
                          size="sm"
                          variant="outline"
                          onClick={() =>
                            onSwitchToHarnessChat(
                              t("harness.prompts.submitTaskForReview", {
                                id: selectedTask.taskId,
                                title: selectedTask.title,
                              }),
                            )
                          }
                        >
                          {t("harness.work.advanceInChat")}
                        </Button>
                      </div>
                    )}
                    {certificate && (
                      <div className="rounded-xl border border-emerald-200 bg-emerald-50/50 px-3.5 py-2.5 font-mono text-[11px] text-emerald-800 dark:border-emerald-900/60 dark:bg-emerald-500/12 dark:text-emerald-300">
                        {t("harness.work.deliveryCert")}
                        {certificate.certificateId} · {certificate.submissionDigest}
                      </div>
                    )}
                  </div>
                )}
              </div>
            </div>
          )}
        </div>
      )}

      {/* Mode 3: Daily Progress Timeline (HA-GUI "进展") */}
      {subMode === "progress" && (
        <HarnessProgressTimeline
          overview={overview}
          search={search}
          workFilterId={progressWorkFilterId}
          onClearWorkFilter={() => setProgressWorkFilterId(null)}
          onOpenTask={(taskId) => {
            setSelectedTaskId(taskId)
            setSubMode("list")
          }}
        />
      )}

      {/* Mode 4: Works View */}
      {subMode === "works" && (
        <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
          <div className="mx-auto max-w-4xl space-y-3">
            {works.length === 0 ? (
              <div className="rounded-2xl border border-zinc-200/85 bg-white px-6 py-10 text-center text-[12.5px] text-zinc-400 dark:border-zinc-800 dark:bg-zinc-900/75">
                {t("harness.overview.noWorks")}
              </div>
            ) : (
              works.map((w) => {
                const prog = overview?.workProgress?.[w.workId]
                const linkedTasks = tasks.filter(
                  (item) => item.workId === w.workId || (w.taskIds ?? []).includes(item.taskId),
                )
                const done = prog?.doneTasks ?? linkedTasks.filter((item) => item.status === "DONE").length
                const total = prog?.totalTasks ?? Math.max(linkedTasks.length, w.taskIds?.length ?? 0)
                const executing = prog?.executingTasks ?? linkedTasks.filter((item) => item.status === "ACTIVE").length
                const pending = prog?.pendingTasks ?? linkedTasks.filter((item) => item.status === "IN_REVIEW").length
                const blocked = prog?.blockedTasks ?? linkedTasks.filter((item) => item.status === "BLOCKED").length
                const pct =
                  typeof prog?.completionRatio === "number"
                    ? Math.round(prog.completionRatio * 100)
                    : total > 0
                      ? Math.round((done / total) * 100)
                      : 0
                return (
                  <div
                    key={w.workId}
                    className="space-y-3 rounded-2xl border border-zinc-200/85 bg-white p-5 shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75"
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="min-w-0">
                        <div className="flex items-center gap-2">
                          <Layers className="h-4 w-4 text-blue-500" />
                          <span className="font-semibold text-zinc-900 dark:text-zinc-100">{w.title}</span>
                          {w.status && <Badge variant={statusMeta(w.status).variant}>{statusMeta(w.status).label}</Badge>}
                        </div>
                        <div className="mt-1 flex items-center gap-2 font-mono text-[11px] text-zinc-400">
                          <span title={w.workId}>{formatShortId(w.workId)}</span>
                          {prog?.lastActivityAtEpochMs ? (
                            <span>
                              · {t("harness.work.progressTimeline.lastActivity", { time: formatRelativeTime(prog.lastActivityAtEpochMs) })}
                            </span>
                          ) : null}
                        </div>
                      </div>
                      <div className="flex items-center gap-1.5">
                        <Button
                          size="sm"
                          variant="outline"
                          onClick={() => {
                            setProgressWorkFilterId(w.workId)
                            setSubMode("progress")
                          }}
                        >
                          <Activity className="h-3.5 w-3.5 text-emerald-500" />
                          <span>{t("harness.work.viewProgress")}</span>
                        </Button>
                        <Button
                          size="sm"
                          variant="outline"
                          onClick={() =>
                            onSwitchToHarnessChat(
                              t("harness.prompts.advanceWork", {
                                id: w.workId,
                                title: w.title,
                              }),
                            )
                          }
                        >
                          {t("harness.work.advanceWork")}
                        </Button>
                      </div>
                    </div>
                    <div className="space-y-1.5">
                      <div className="flex justify-between font-mono text-[11px] text-zinc-500">
                        <span>{t("harness.work.completionProgress")}</span>
                        <span>
                          {done}/{total} ({pct}%)
                        </span>
                      </div>
                      <MultiSegmentProgressBar
                        total={total}
                        done={done}
                        inReview={pending}
                        active={executing}
                        blocked={blocked}
                      />
                    </div>
                    {linkedTasks.length > 0 && (
                      <div className="flex flex-wrap gap-1.5 border-t border-zinc-100 pt-2.5 dark:border-zinc-800/80">
                        {linkedTasks.slice(0, 8).map((lt) => (
                          <button
                            key={lt.taskId}
                            type="button"
                            onClick={() => {
                              setSelectedTaskId(lt.taskId)
                              setSubMode("board")
                            }}
                            className="inline-flex max-w-[260px] items-center gap-1.5 rounded-lg border border-zinc-200/85 bg-[#FAFAFB] px-2.5 py-1 text-[11.5px] text-zinc-700 hover:border-blue-400 hover:text-blue-700 dark:hover:text-blue-300 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 cursor-pointer"
                          >
                            <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", statusMeta(lt.status).dot)} />
                            <span className="truncate">{lt.title}</span>
                          </button>
                        ))}
                        {linkedTasks.length > 8 && (
                          <span className="self-center px-1 text-[11px] text-zinc-400">
                            {t("harness.work.moreTasks", { count: linkedTasks.length - 8 })}
                          </span>
                        )}
                      </div>
                    )}
                  </div>
                )
              })
            )}
          </div>
        </div>
      )}

      {/* Mode 4: Todos View */}
      {subMode === "todos" && (
        <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
          <div className="mx-auto max-w-4xl overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            {todos.length === 0 ? (
              <div className="px-6 py-10 text-center text-[12.5px] text-zinc-400">
                {t("harness.overview.noTodos")}
              </div>
            ) : (
              <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
                {todos.map((td) => (
                  <div key={td.todoId} className="flex items-center justify-between gap-3 px-5 py-3.5 text-[12.5px]">
                    <div className="min-w-0">
                      <div className="font-medium text-zinc-900 dark:text-zinc-100">{td.title}</div>
                      {td.notes && <div className="mt-0.5 text-[12px] text-zinc-400">{td.notes}</div>}
                    </div>
                    <div className="flex shrink-0 items-center gap-2">
                      {td.promotedTaskId ? (
                        <button
                          type="button"
                          onClick={() => {
                            setSelectedTaskId(td.promotedTaskId || null)
                            setSubMode("board")
                          }}
                          className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2.5 py-0.5 font-mono text-[11px] font-medium text-emerald-700 hover:bg-emerald-100 dark:bg-emerald-500/16 dark:text-emerald-300 cursor-pointer"
                        >
                          {t("harness.work.convertedBadge")} {formatShortId(td.promotedTaskId)}
                        </button>
                      ) : (
                        <Button
                          size="sm"
                          variant="outline"
                          disabled={busyAction === `promote-${td.todoId}`}
                          onClick={() =>
                            void runAction(
                              `promote-${td.todoId}`,
                              async () => {
                                await client.promoteHarnessTodo(td.todoId)
                              },
                              t("harness.overview.convertedToast"),
                            )
                          }
                        >
                          {t("harness.overview.convertToTask")}
                        </Button>
                      )}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}

      {/* Direct Background Worker Dispatch Dialog */}
      <Dialog open={dispatchOpen} onOpenChange={setDispatchOpen}>
        <DialogContent className="max-w-lg">
          <DialogHeader>
            <DialogTitle>{t("harness.work.dispatchTitle")}</DialogTitle>
            <DialogDescription>{t("harness.work.dispatchDesc")}</DialogDescription>
          </DialogHeader>
          {selectedTask && (
            <div className="mt-3 space-y-3.5 text-[12.5px]">
              <div className="rounded-xl border border-zinc-200/80 bg-[#FAFAFB] px-3 py-2 dark:border-white/[0.07] dark:bg-[#141417]">
                <div className="font-mono text-[11px] text-zinc-400">{selectedTask.taskId}</div>
                <div className="mt-0.5 font-medium text-zinc-900 dark:text-zinc-100">{selectedTask.title}</div>
              </div>

              <div className="flex items-center justify-between gap-3">
                <span className="text-zinc-600 dark:text-zinc-300">{t("harness.work.dispatchRuntime")}</span>
                <SelectMenu
                  size="sm"
                  value={dispatchRuntimeId}
                  onValueChange={setDispatchRuntimeId}
                  options={(overview?.runtimes ?? [{ id: "sdk-default", name: "AI4J SDK Built-in Runtime", runtimeType: "ai4j-sdk" }]).map((rt) => ({
                    value: rt.id,
                    label: rt.name || rt.id,
                    hint: rt.runtimeType,
                  }))}
                  className="min-w-[200px]"
                />
              </div>

              <div className="flex items-center justify-between gap-3">
                <div>
                  <div className="font-medium text-zinc-800 dark:text-zinc-200">{t("harness.work.dispatchWorktree")}</div>
                  <div className="text-[11px] text-zinc-400">{t("harness.work.dispatchWorktreeDesc")}</div>
                </div>
                <Switch checked={dispatchWorktree} onCheckedChange={setDispatchWorktree} />
              </div>

              <div className="flex items-center justify-between gap-3">
                <span className="font-medium text-zinc-800 dark:text-zinc-200">{t("harness.work.dispatchAutoReview")}</span>
                <Switch checked={dispatchAutoReview} onCheckedChange={setDispatchAutoReview} />
              </div>

              <div className="space-y-1">
                <label className="block text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.work.dispatchVerifyCmd")}
                </label>
                <Input
                  value={dispatchVerifyCmd}
                  onChange={(e) => setDispatchVerifyCmd(e.target.value)}
                  placeholder={t("harness.work.dispatchVerifyPlaceholder")}
                  className="font-mono text-[12px]"
                />
              </div>

              <div className="space-y-1">
                <label className="block text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.work.dispatchInstructions")}
                </label>
                <textarea
                  rows={4}
                  value={dispatchInstructions}
                  onChange={(e) => setDispatchInstructions(e.target.value)}
                  placeholder={t("harness.work.dispatchInstructionsPlaceholder")}
                  className="w-full resize-none rounded-xl border border-zinc-200 bg-white px-3 py-2 text-[12.5px] text-zinc-900 placeholder:text-zinc-400 focus:border-blue-400 focus:outline-none focus:ring-2 focus:ring-blue-500/15 dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:focus:border-blue-500/70"
                />
              </div>
            </div>
          )}
          <DialogFooter>
            <Button size="sm" variant="ghost" onClick={() => setDispatchOpen(false)}>
              {t("common.cancel")}
            </Button>
            <Button
              size="sm"
              variant="primary"
              disabled={!selectedTask || !dispatchInstructions.trim() || busyAction === "direct-dispatch"}
              onClick={() => {
                if (!selectedTask) return
                void runAction(
                  "direct-dispatch",
                  async () => {
                    await client.dispatchWorker({
                      taskId: selectedTask.taskId,
                      runtimeInstanceId: dispatchRuntimeId,
                      worktree: dispatchWorktree,
                      async: true,
                      autoSubmit: true,
                      autoReview: dispatchAutoReview,
                      verifyCommand: dispatchVerifyCmd.trim() || undefined,
                      instructions: dispatchInstructions.trim(),
                    })
                    setDispatchOpen(false)
                  },
                  t("harness.work.dispatchStartedToast"),
                )
              }}
            >
              <Play className="h-3 w-3" />
              <span>{t("harness.work.dispatchSubmit")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* Wide-Screen HA-GUI Radix Dialog Task Document Reader */}
      <TaskDocReaderModal
        open={docReaderOpen}
        onOpenChange={setDocReaderOpen}
        task={selectedTask}
        docs={visibleDocs}
        activeDocKey={activeDocKey}
        onSelectDoc={setActiveDocKey}
        packageDir={packageDir}
        hiddenCount={hiddenRawCount}
        showAllFiles={showAllFiles}
        onToggleShowAllFiles={() => setShowAllFiles((v) => !v)}
      />
    </div>
  )
}
