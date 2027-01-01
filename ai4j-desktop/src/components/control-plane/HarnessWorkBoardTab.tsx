import {
  Activity, AlertCircle, Check, CheckCircle2, EyeOff, FileCheck2, FileText, Folder,
  GitBranch, GitMerge, Kanban, Layers, List, ListTodo, Loader2, Maximize2,
  MessageSquare, MoreHorizontal, Pin, Play, Plus, Send, X,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { approveAndCompleteTaskAsOwner } from "@/api/icebergClient"
import { TaskInspectDrawerPane } from "@/components/iceberg/TaskInspectDrawerPane"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import type { ProjectBindingEntry } from "@/lib/centerIsolation"
import { TaskDeliveryAction } from "./TaskDeliveryAction"
import { HubTaskDialog } from "./HubTaskDialog"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { DeliveryCertificate, HarnessBlockerExplanation, HarnessTask, HarnessTaskDocItem } from "@/types"
import { CompactModal, CopyButton, EmptyState, FieldRow, PageShell, SearchField, SectionCard } from "./controlPlanePrimitives"
import { HarnessProgressTimeline, MultiSegmentProgressBar } from "./HarnessProgressTimeline"
import { activityStatusLabel, formatShortId, formatVerticalLabel, type HarnessSubViewContext, statusMeta } from "./harnessShared"
import { SurfaceOverlapAdvisoryStrip } from "./SurfaceOverlapAdvisoryStrip"

export type WorkBoardSubMode = "board" | "list" | "works" | "todos" | "progress"
type DetailTab = "overview" | "docs" | "executions" | "closeout"
type ListStatusFilter = "open" | "all" | "active" | "review" | "done"
type WorktreeActivity = NonNullable<NonNullable<HarnessSubViewContext["overview"]>["agents"]>["activities"][number] & { worktreeBranch?: string; gitDiffStat?: string }

const docKey = (doc: HarnessTaskDocItem) => doc.relativePath || doc.name
const isReadableDoc = (doc: HarnessTaskDocItem) => doc.kind === "html" || doc.kind === "markdown" || /\.(html?|md|markdown)$/i.test(docKey(doc))
const KANBAN_DEFS = [
  { id: "planned", labelKey: "common.planned", dot: "bg-zinc-400", matches: (s: string) => s === "PLANNED" || s === "WAITING" },
  { id: "active", labelKey: "common.inProgress", dot: "bg-blue-500", matches: (s: string) => s === "ACTIVE" || s === "BLOCKED" },
  { id: "review", labelKey: "common.inReview", dot: "bg-amber-500", matches: (s: string) => s === "IN_REVIEW" },
  { id: "done", labelKey: "common.completed", dot: "bg-emerald-500", matches: (s: string) => s === "DONE" || s === "CANCELLED" },
] as const
const LIST_FILTERS: Array<[ListStatusFilter, string]> = [["open", "harness.work.filterOpen"], ["all", "common.all"], ["active", "common.inProgress"], ["review", "common.inReview"], ["done", "common.completed"]]
const STAGE_KEYS = ["stagePlan", "stageExec", "stageSubmit", "stageReview", "stageDone"] as const
const INIT_DISPATCH = { runtimeId: "sdk-default", worktree: true, autoReview: true, verifyCmd: "", instructions: "" }

export function HarnessWorkBoardTab({ ctx, hubBinding, initialSubMode = "board", initialTaskId = null }: {
  ctx: HarnessSubViewContext
  hubBinding: ProjectBindingEntry | null
  initialSubMode?: WorkBoardSubMode
  initialTaskId?: string | null
}) {
  const [newTaskOpen, setNewTaskOpen] = useState(false)
  const { t } = useTranslation()
  const { overview, client, busyAction, runAction, onNavigate, onSwitchToHarnessChat } = ctx
  const [subMode, setSubMode] = useState<WorkBoardSubMode>(initialSubMode)
  const [search, setSearch] = useState("")
  const [listFilter, setListFilter] = useState<ListStatusFilter>("all")
  const [hideDoneOnBoard, setHideDoneOnBoard] = useState(false)
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(initialTaskId)
  const [detailTab, setDetailTab] = useState<DetailTab>("overview")
  const [docReaderOpen, setDocReaderOpen] = useState(false)
  const [progressWorkFilterId, setProgressWorkFilterId] = useState<string | null>(null)
  const [dispatchOpen, setDispatchOpen] = useState(false)
  const [dispatchForm, setDispatchForm] = useState(INIT_DISPATCH)
  const [gate, setGate] = useState<{ data: HarnessBlockerExplanation | null; loading: boolean }>({ data: null, loading: false })
  const [docsState, setDocsState] = useState<{ docs: HarnessTaskDocItem[]; packageDir: string | null; loading: boolean }>({ docs: [], packageDir: null, loading: false })
  const [steerDrafts, setSteerDrafts] = useState<Record<string, string>>({})
  const [signoff, setSignoff] = useState({ review: "", consent: "" })
  const [certificate, setCertificate] = useState<DeliveryCertificate | null>(null)

  const tasks = overview?.tasks ?? []
  const works = overview?.works ?? []
  const todos = overview?.todos ?? []
  const isStrict = overview?.closeoutSettings?.profile === "strict"
  const defaultRuntimeId = overview?.runtimes?.[0]?.id || "sdk-default"
  const patchDispatch = (p: Partial<typeof INIT_DISPATCH>) => setDispatchForm((prev) => ({ ...prev, ...p }))
  const act = (key: string, fn: () => Promise<unknown>, toast?: string) => void runAction(key, async () => { await fn() }, toast)

  useEffect(() => { setSubMode(initialSubMode) }, [initialSubMode])
  useEffect(() => {
    setSelectedTaskId(initialTaskId)
    if (initialTaskId) setSubMode((cur) => (cur === "works" || cur === "todos" ? "board" : cur))
  }, [initialTaskId])

  useEffect(() => {
    if (subMode !== "board" || !selectedTaskId || docReaderOpen || dispatchOpen || newTaskOpen) return
    const onKeyDown = (e: KeyboardEvent) => { if (e.key === "Escape") setSelectedTaskId(null) }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [subMode, selectedTaskId, docReaderOpen, dispatchOpen, newTaskOpen])

  const filteredTasks = useMemo(() => {
    const q = search.trim().toLowerCase()
    return tasks.filter((item) => {
      if (subMode === "list") {
        if (listFilter === "open" && (item.status === "DONE" || item.status === "CANCELLED")) return false
        if (listFilter === "active" && item.status !== "ACTIVE" && item.status !== "BLOCKED") return false
        if (listFilter === "review" && item.status !== "IN_REVIEW") return false
        if (listFilter === "done" && item.status !== "DONE" && item.status !== "CANCELLED") return false
      }
      return !q || `${item.title} ${item.taskId} ${item.goal || ""} ${item.blockedReason || ""} ${item.packagePath || ""} ${(item.artifactNames ?? []).join(" ")}`.toLowerCase().includes(q)
    })
  }, [tasks, search, subMode, listFilter])

  const selectedTask: HarnessTask | null = useMemo(
    () => (selectedTaskId ? tasks.find((item) => item.taskId === selectedTaskId) ?? null : subMode === "list" ? filteredTasks[0] ?? null : null),
    [tasks, selectedTaskId, subMode, filteredTasks],
  )

  useEffect(() => {
    const tid = selectedTask?.taskId
    if (!tid) {
      setGate({ data: null, loading: false })
      setDocsState({ docs: [], packageDir: null, loading: false })
      setDocReaderOpen(false)
      return
    }
    let cancelled = false
    setCertificate(null)
    setDocsState((prev) => ({ ...prev, loading: true }))
    void client.getHarnessTaskDocs(tid)
      .then((res) => { if (!cancelled) setDocsState({ docs: res?.docs ?? [], packageDir: res?.packageDir ?? null, loading: false }) })
      .catch(() => { if (!cancelled) setDocsState({ docs: [], packageDir: null, loading: false }) })
    if (selectedTask.status === "DONE" || selectedTask.status === "CANCELLED") {
      setGate({ data: null, loading: false })
    } else {
      setGate((prev) => ({ ...prev, loading: true }))
      void client.explainEntity(`task:${tid}`)
        .then((res) => { if (!cancelled) setGate({ data: res?.explanation ?? null, loading: false }) })
        .catch(() => { if (!cancelled) setGate({ data: null, loading: false }) })
    }
    return () => { cancelled = true }
  }, [client, selectedTask?.taskId, selectedTask?.status])

  const { docs, packageDir, loading: docsLoading } = docsState
  const taskSubmission = selectedTask?.submissionId ? (overview?.submissions ?? []).find((s) => s.submissionId === selectedTask.submissionId) ?? null : null
  const taskExecutions = selectedTask ? (overview?.executions ?? []).filter((e) => e.taskId === selectedTask.taskId) : []
  const taskReviews = taskSubmission ? (overview?.executionReviews ?? []).filter((r) => r.submissionId === taskSubmission.submissionId) : []
  const lifecycleStage = !selectedTask ? 0 : selectedTask.status === "DONE" ? 5 : selectedTask.status === "IN_REVIEW" ? (taskReviews.length > 0 ? 4 : 3) : selectedTask.status === "ACTIVE" || taskExecutions.length > 0 ? 2 : 1
  const visibleDocs = useMemo(() => {
    const readable = docs.filter(isReadableDoc)
    return readable.length > 0 ? readable : docs
  }, [docs])
  const folderSummaries = useMemo(() => {
    const counts = new Map<string, number>()
    for (const d of visibleDocs) {
      const slash = docKey(d).indexOf("/")
      if (slash > 0) counts.set(docKey(d).slice(0, slash), (counts.get(docKey(d).slice(0, slash)) ?? 0) + 1)
    }
    return Array.from(counts.entries()).map(([name, count]) => ({ name, count }))
  }, [visibleDocs])
  const findDoc = (name: string) => docs.find((d) => !d.dir && d.name.toLowerCase() === name) ?? docs.find((d) => d.name.toLowerCase() === name)
  const latestAct = selectedTask ? ((overview?.agents?.activities ?? []).find((a) => a.taskId === selectedTask.taskId) as WorktreeActivity | undefined) : undefined

  const openTaskIn = (mode: WorkBoardSubMode, taskId: string | null) => {
    setSelectedTaskId(taskId)
    setSubMode(mode)
  }
  const openWorkProgress = (workId: string) => {
    setProgressWorkFilterId(workId)
    setSubMode("progress")
  }
  const openDirectDispatch = (task: HarnessTask) => {
    setDispatchForm({
      runtimeId: defaultRuntimeId, worktree: task.verticalKind === "coding" || !task.verticalKind,
      autoReview: overview?.closeoutSettings?.autoReviewer !== false, verifyCmd: "",
      instructions: task.goal?.trim() || `Implement and verify task ${task.taskId}: ${task.title}`,
    })
    setDispatchOpen(true)
  }
  const handleSteer = (executionId: string) => {
    const text = (steerDrafts[executionId] ?? "").trim()
    if (!text) return
    act(`steer-${executionId}`, async () => {
      await client.steerExecution(executionId, text)
      setSteerDrafts((prev) => ({ ...prev, [executionId]: "" }))
    }, t("harness.work.steerSent"))
  }
  const handleCloseout = (strict: boolean) => {
    if (!selectedTask || !taskSubmission) return
    act(strict ? "strict-signoff" : "complete-std", async () => {
      if (strict) await client.submitExecutionReview({ submissionId: taskSubmission.submissionId, verdict: "APPROVED", findingsSummary: signoff.review || "Owner approved" })
      const res = await approveAndCompleteTaskAsOwner(client, {
        taskId: selectedTask.taskId, submissionId: taskSubmission.submissionId, submissionDigest: taskSubmission.submissionDigest,
        rationale: strict ? signoff.consent || "Signed off by human owner" : "Approved by human owner",
      })
      setCertificate(res.deliveryCertificate)
    }, t(strict ? "harness.work.signDone" : "harness.work.approveDone"))
  }
  const handleMergeWorktree = (taskId: string, branch?: string) =>
    act(`merge-${taskId}`, async () => {
      const res = await client.mergeTaskWorktree({ taskId, branch, cleanup: true })
      if (!res.ok) throw new Error(res.conflicted ? t("harness.work.mergeWorktreeConflict") : res.error || "Worktree merge failed")
    }, t("harness.work.mergeWorktreeSuccess"))
  const handleDispatchSubmit = () => {
    if (!selectedTask) return
    act("direct-dispatch", async () => {
      await client.dispatchWorker({
        taskId: selectedTask.taskId, runtimeInstanceId: dispatchForm.runtimeId, worktree: dispatchForm.worktree, async: true, autoSubmit: true,
        autoReview: dispatchForm.autoReview, verifyCommand: dispatchForm.verifyCmd.trim() || undefined, instructions: dispatchForm.instructions.trim(),
      })
      setDispatchOpen(false)
    }, t("harness.work.dispatchStartedToast"))
  }

  const docsDrawer = <TaskInspectDrawerPane client={client} overview={overview} selectedTaskId={selectedTask?.taskId ?? null} activeWorkspacePath={null} initialTab="docs" onSelectTaskId={setSelectedTaskId} onRefresh={() => runAction("refresh-task-docs", async () => {})} readOnlyRemoteActions={Boolean(hubBinding)} onOpenRemoteCenter={hubBinding ? (taskId) => onNavigate("center", { taskId }) : undefined} />

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-3 bg-[var(--ai4j-surface-0)] px-6 pt-3 pb-1.5">
        <SegmentedControl size="sm" value={subMode} onValueChange={setSubMode} options={[
          { value: "board", label: t("harness.work.board"), icon: Kanban, count: tasks.length },
          { value: "list", label: t("harness.work.list"), icon: List, count: tasks.length },
          { value: "progress", label: t("harness.work.progress"), icon: Activity },
          { value: "works", label: t("harness.work.works"), icon: Layers, count: works.length },
          { value: "todos", label: t("harness.work.todos"), icon: ListTodo, count: todos.length },
        ]} />
        <div className="flex items-center gap-2">
          {subMode === "board" && (
            <button type="button" onClick={() => setHideDoneOnBoard((v) => !v)} className={cn("inline-flex h-8 cursor-pointer items-center gap-1.5 rounded-lg px-2.5 text-[13px] transition-colors", hideDoneOnBoard ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent-text)]" : "bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]")}>
              <EyeOff className="h-3.5 w-3.5" /><span>{t("harness.work.hideCompleted")}</span>
            </button>
          )}
          {(subMode === "board" || subMode === "list" || subMode === "progress") && <SearchField value={search} onChange={setSearch} placeholder={t("harness.work.filterPlaceholder")} clearLabel={t("common.clearSearch")} className="w-56" inputClassName="border-transparent bg-[var(--ai4j-surface-1)] focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-elevated)]" />}
          {!hubBinding && (subMode === "board" || subMode === "list" || subMode === "progress") && (
            <TaskDeliveryAction disabled={!!busyAction} action={{ kind: "create", onConfirm: async (title, goal) => {
              const { task } = await client.createHarnessTask({ title, goal })
              openTaskIn("list", task.taskId)
              await ctx.onRefreshOverview?.()
            } }} />
          )}
          {hubBinding && newTaskOpen && (
            <HubTaskDialog binding={hubBinding} onClose={() => setNewTaskOpen(false)} onCreated={(id) => {
              setNewTaskOpen(false)
              ctx.onToast(t("harness.work.hubTaskCreated", { id }))
              void ctx.onRefreshOverview?.()
            }} />
          )}
          <Button size="sm" variant="secondary" data-testid="harness-work-new" onClick={() => {
            if (subMode === "works") onSwitchToHarnessChat(t("harness.prompts.newWork"))
            else if (subMode === "todos") onSwitchToHarnessChat(t("harness.prompts.organizeTodos"))
            else if (hubBinding) setNewTaskOpen(true)
            else onSwitchToHarnessChat(t("harness.prompts.newTask"))
          }}>
            <Plus className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t(subMode === "works" ? "harness.work.newWork" : subMode === "todos" ? "harness.work.organizeTodos" : hubBinding ? "harness.work.newTask" : "harness.work.planInChat")}</span>
          </Button>
        </div>
      </div>

      <SurfaceOverlapAdvisoryStrip
        overlaps={overview?.surfaceOverlaps ?? []} truncated={overview?.surfaceOverlapsTruncated} onSelectTask={setSelectedTaskId} busyKey={busyAction}
        onAddDependsOn={hubBinding ? undefined : (fromId, toId) => runAction(`dep:${fromId}:${toId}`, async () => { await client.addHarnessRelation({ type: "DEPENDS_ON", fromId, toId }) }, t("overlap.dependsOnAddedToast", { from: fromId, to: toId }))}
        testId="workboard-surface-overlap-strip" className="shrink-0"
      />

      {(subMode === "board" || subMode === "list") && (
        <div className="flex min-h-0 flex-1 overflow-hidden">
          {subMode === "board" ? (
            <div className="min-w-0 flex-1 overflow-x-auto overflow-y-hidden bg-[var(--ai4j-surface-0)] px-6 py-3">
              <div className={cn("grid h-full gap-3.5", hideDoneOnBoard ? "min-w-[480px] grid-cols-3" : "min-w-[640px] grid-cols-4")}>
                {(hideDoneOnBoard ? KANBAN_DEFS.filter((c) => c.id !== "done") : KANBAN_DEFS).map((col) => {
                  const colTasks = filteredTasks.filter((item) => col.matches(item.status))
                  return (
                    <div key={col.id} className="flex min-h-0 flex-col rounded-2xl bg-[var(--ai4j-surface-1)]/85 text-[13px]">
                      <div className="flex shrink-0 items-center justify-between px-3.5 pt-3 pb-2 font-semibold text-[var(--ai4j-text-primary)]">
                        <span className="flex items-center gap-2"><span className={cn("h-2 w-2 rounded-full", col.dot)} />{t(col.labelKey)}</span>
                        <span className="font-mono font-normal tabular-nums text-[var(--ai4j-text-dim)]">{colTasks.length}</span>
                      </div>
                      <div className="min-h-0 flex-1 space-y-2 overflow-y-auto px-2.5 pb-2.5" style={{ scrollbarWidth: "thin" }}>
                        {colTasks.length === 0 ? <EmptyState compact title={t("harness.work.noTasks")} /> : colTasks.map((item) => (
                          <button key={item.taskId} type="button" onClick={() => setSelectedTaskId(item.taskId)} className={cn("w-full cursor-pointer rounded-xl bg-[var(--ai4j-surface-elevated)] p-3 text-left shadow-[var(--ai4j-shadow-sm)] transition-[box-shadow,ring-color] duration-150 hover:shadow-[var(--ai4j-shadow-md)]", selectedTask?.taskId === item.taskId ? "ring-1 ring-[var(--ai4j-accent)]" : "ring-1 ring-black/[0.04] dark:ring-white/[0.06]")}>
                            <div className="flex items-start gap-1.5 text-[13px] font-medium leading-snug text-[var(--ai4j-text-primary)]">
                              {item.pinned && <Pin className="mt-0.5 h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" aria-hidden="true" />}
                              <span className="line-clamp-2">{item.title}</span>
                            </div>
                            <div className="mt-2 flex items-center justify-between gap-1.5 font-mono text-[var(--ai4j-text-dim)]">
                              <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[var(--ai4j-text-muted)]">{formatVerticalLabel(item.verticalKind)}</span>
                              <span className="truncate" title={item.taskId}>{formatShortId(item.taskId)}</span>
                            </div>
                          </button>
                        ))}
                      </div>
                    </div>
                  )
                })}
              </div>
            </div>
          ) : (
            <div className="flex w-[340px] shrink-0 flex-col border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[13px]">
              <div className="flex shrink-0 flex-wrap items-center gap-1 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
                {LIST_FILTERS.map(([id, key]) => (
                  <button key={id} type="button" onClick={() => setListFilter(id)} className={cn("cursor-pointer rounded-lg px-2 py-1 transition-colors", listFilter === id ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs ring-1 ring-[var(--ai4j-border-default)]" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>{t(key)}</button>
                ))}
              </div>
              <div className="min-h-0 flex-1 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
                {filteredTasks.length === 0 ? <EmptyState compact title={t("harness.work.noMatchingTasks")} /> : filteredTasks.map((item) => {
                  const meta = statusMeta(item.status)
                  return (
                    <button key={item.taskId} type="button" onClick={() => setSelectedTaskId(item.taskId)} className={cn("flex w-full cursor-pointer items-start justify-between gap-2 px-3.5 py-3 text-left transition-colors", selectedTask?.taskId === item.taskId ? "border-l-blue-500 bg-blue-500/10" : "border-l-transparent hover:bg-[var(--ai4j-surface-elevated)]")}>
                      <div className="min-w-0 flex-1">
                        <div className="line-clamp-2 text-[13px] font-medium text-[var(--ai4j-text-primary)]">{item.title}</div>
                        <div className="mt-1 font-mono text-[var(--ai4j-text-dim)]" title={item.taskId}>{formatShortId(item.taskId)}</div>
                      </div>
                      <Badge variant={meta.variant}>{meta.label}</Badge>
                    </button>
                  )
                })}
              </div>
            </div>
          )}

          {selectedTask && (
            <div className={cn("flex min-h-0 min-w-0 flex-col overflow-hidden border-l border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]", subMode === "board" ? "w-[440px] max-w-[46%] shrink-0" : "flex-1")}>
              <div className="shrink-0 space-y-2 border-b border-[var(--ai4j-border-subtle)] px-5 py-3.5">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex min-w-0 items-center gap-1.5">
                    <Badge variant={statusMeta(selectedTask.status).variant}>{statusMeta(selectedTask.status).label}</Badge>
                    <CopyButton text={selectedTask.taskId} label={formatShortId(selectedTask.taskId)} title={selectedTask.taskId} className="font-mono" />
                  </div>
                  {subMode === "board" && <Tip content={t("harness.work.closeDetailTip")}><button type="button" onClick={() => setSelectedTaskId(null)} aria-label={t("harness.work.closeDetailTip")} className="shrink-0 cursor-pointer rounded-lg p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><X className="h-4 w-4" /></button></Tip>}
                </div>
                <h3 className="line-clamp-2 text-[14px] font-semibold leading-snug text-[var(--ai4j-text-primary)]" title={packageDir || undefined}>{selectedTask.title}</h3>
                <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
                  {!hubBinding && selectedTask.status === "PLANNED" && !selectedTask.lastExecutionId && (
                    <TaskDeliveryAction key={selectedTask.taskId} disabled={!!busyAction} action={{ kind: "start", onConfirm: async () => {
                      await client.startHarnessTask(selectedTask.taskId)
                      await ctx.onRefreshOverview?.()
                    } }} />
                  )}
                  {!hubBinding && selectedTask.status === "ACTIVE" && selectedTask.lastExecutionId && (
                    <TaskDeliveryAction key={selectedTask.lastExecutionId} disabled={!!busyAction} action={{ kind: "submit", onConfirm: async (location, completionClaim) => {
                      const { taskId, lastExecutionId } = selectedTask
                      if (!lastExecutionId) return
                      const { evidence } = await client.recordTaskEvidence(taskId, lastExecutionId, location, completionClaim)
                      await client.submitHarnessTask({ taskId, executionId: lastExecutionId, completionClaim, evidenceIds: [evidence.evidenceId] })
                      await ctx.onRefreshOverview?.()
                    } }} />
                  )}
                  {docs.length > 0 && <Button size="sm" variant="outline" onClick={() => setDocReaderOpen(true)}><Maximize2 className="h-3.5 w-3.5 text-blue-500" /><span>{t("harness.work.openReader")}</span></Button>}
                  <Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat(t("harness.prompts.followUpTask", { id: selectedTask.taskId, title: selectedTask.title }))}><MessageSquare className="h-3.5 w-3.5" /><span>{t("harness.work.followUpInChat")}</span></Button>
                  {selectedTask.status !== "DONE" && selectedTask.status !== "CANCELLED" && (hubBinding ? (
                    <Button size="sm" variant="outline" data-testid="hub-task-dispatch" onClick={() => onNavigate("center", { taskId: selectedTask.taskId })}>
                      <Play className="h-3.5 w-3.5" /><span>{t("centerDispatch.tabLabel")}</span>
                    </Button>
                  ) : (
                    <DropdownMenu>
                      <DropdownMenuTrigger asChild><Button size="sm" variant="ghost" className="h-7 w-7 px-0 text-[var(--ai4j-text-muted)]" aria-label={t("harness.work.moreActions")} title={t("harness.work.moreActions")}><MoreHorizontal className="h-4 w-4" /></Button></DropdownMenuTrigger>
                      <DropdownMenuContent align="end"><DropdownMenuItem onSelect={() => openDirectDispatch(selectedTask)}><Play className="h-3.5 w-3.5 text-blue-500" /><span>{t("harness.work.dispatchWorker")}</span></DropdownMenuItem></DropdownMenuContent>
                    </DropdownMenu>
                  ))}
                </div>
              </div>

              <div className="flex shrink-0 items-center gap-1 border-b border-[var(--ai4j-border-subtle)] px-5 text-[13px]">
                {([["overview", t("harness.work.tabOverview"), 0], ["docs", t("harness.work.tabDocs"), visibleDocs.length], ["executions", t("harness.work.tabExecutions"), taskExecutions.length], ["closeout", t("harness.work.tabCloseout"), taskSubmission ? 1 : 0]] as const).map(([id, label, count]) => (
                  <button key={id} type="button" data-testid={`delivery-tab-${id}`} onClick={() => setDetailTab(id)} className={cn("relative inline-flex cursor-pointer items-center gap-1 px-2.5 py-2.5 transition-colors", detailTab === id ? "font-semibold text-[var(--ai4j-text-primary)] after:absolute after:right-1 after:bottom-0 after:left-1 after:h-0.5 after:rounded-full after:bg-blue-600" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
                    <span>{label}</span>{count > 0 && <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{count}</span>}
                  </button>
                ))}
              </div>

              <div className={cn("min-h-0 flex-1 text-[13px]", detailTab === "docs" && subMode === "list" ? "flex overflow-hidden p-0" : "overflow-y-auto px-5 py-4")}>
                {detailTab === "overview" && (
                  <div className="space-y-4">
                    <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-4 py-3.5">
                      <div className="flex items-center justify-between gap-1.5">
                        {STAGE_KEYS.map((k, idx) => {
                          const done = idx < lifecycleStage || selectedTask.status === "DONE"
                          const current = idx === lifecycleStage && selectedTask.status !== "DONE"
                          return (
                            <div key={k} className="flex flex-1 items-center gap-1.5 last:flex-none">
                              <span className={cn("flex h-5 w-5 shrink-0 items-center justify-center rounded-full font-semibold", done ? "bg-emerald-500 text-white" : current ? "bg-blue-600 text-white" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]")}>{done ? <Check className="h-3 w-3" /> : idx + 1}</span>
                              <span className="whitespace-nowrap text-[var(--ai4j-text-secondary)]">{t(`harness.work.${k}`)}</span>
                              {idx < 4 && <div className={cn("h-px flex-1", done ? "bg-emerald-400" : "bg-[var(--ai4j-border-default)]")} />}
                            </div>
                          )
                        })}
                      </div>
                      {selectedTask.goal && <div className="mt-3 border-t border-[var(--ai4j-border-subtle)] pt-2.5 leading-relaxed text-[var(--ai4j-text-secondary)]">{selectedTask.goal}</div>}
                    </div>

                    {latestAct && (
                      <div className="rounded-2xl border border-blue-200/75 bg-blue-500/10 px-4 py-3 dark:border-blue-500/20">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex min-w-0 items-center gap-2">
                            {latestAct.status === "running" ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" /> : <Activity className="h-3.5 w-3.5 shrink-0 text-blue-500" />}
                            <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{latestAct.label || latestAct.id}</span>
                            <Badge variant={latestAct.status === "running" ? "blue" : latestAct.status === "failed" ? "rose" : "emerald"}>{activityStatusLabel(latestAct.status)}</Badge>
                            {latestAct.worktreeBranch && <span className="inline-flex items-center gap-1 rounded-md bg-[var(--ai4j-surface-0)]/80 px-1.5 py-0.5 font-mono text-[var(--ai4j-text-secondary)]"><GitBranch className="h-2.5 w-2.5 text-emerald-500" />{latestAct.worktreeBranch}</span>}
                          </div>
                          <div className="flex shrink-0 items-center gap-2">
                            {!hubBinding && latestAct.worktreeBranch && latestAct.status !== "running" && (
                              <Button size="sm" variant="outline" className="h-6 px-2" disabled={busyAction === `merge-${selectedTask.taskId}`} onClick={() => handleMergeWorktree(selectedTask.taskId, latestAct.worktreeBranch)}>
                                {busyAction === `merge-${selectedTask.taskId}` ? <Loader2 className="h-3 w-3 animate-spin" /> : <GitMerge className="h-3 w-3 text-emerald-500" />}<span>{t(busyAction === `merge-${selectedTask.taskId}` ? "harness.work.mergingWorktree" : "harness.work.mergeWorktreeBtn")}</span>
                              </Button>
                            )}
                            <button type="button" onClick={() => onNavigate("live")} className="shrink-0 cursor-pointer font-medium text-[var(--ai4j-accent)] hover:underline">{t("harness.work.viewLiveFloor")}</button>
                          </div>
                        </div>
                        {latestAct.gitDiffStat && <pre className="mt-2 overflow-x-auto rounded-lg bg-[var(--ai4j-surface-0)]/80 px-2.5 py-1.5 font-mono text-[var(--ai4j-text-secondary)]">{latestAct.gitDiffStat}</pre>}
                      </div>
                    )}

                    {selectedTask.status !== "DONE" && selectedTask.status !== "CANCELLED" && (
                      <div className={cn("rounded-2xl border px-4 py-3", gate.data?.blocked ? "border-amber-200/85 bg-amber-500/10 text-amber-950 dark:border-amber-900/50 dark:text-amber-200" : "border-emerald-200/80 bg-emerald-500/10 text-emerald-900 dark:border-emerald-900/50 dark:text-emerald-200")}>
                        {gate.loading ? (
                          <div className="flex items-center gap-2 text-[var(--ai4j-text-muted)]"><Loader2 className="h-3.5 w-3.5 animate-spin" /><span>{t("harness.work.checkingGate")}</span></div>
                        ) : gate.data ? (
                          <div className="space-y-1.5">
                            <div className="flex items-center gap-1.5 font-medium">{gate.data.blocked ? <AlertCircle className="h-3.5 w-3.5 text-amber-600" /> : <CheckCircle2 className="h-3.5 w-3.5 text-emerald-600" />}<span>{t(gate.data.blocked ? "harness.work.gateBlocked" : "harness.work.gateClear")}</span></div>
                            {gate.data.summary && <div className="opacity-90">{gate.data.summary}</div>}
                            {(gate.data.blockers ?? []).map((b, i) => <div key={i} className="rounded-lg bg-[var(--ai4j-surface-0)]/75 px-2.5 py-1.5"><span className="font-mono font-semibold">{b.code}</span>: {b.message}</div>)}
                          </div>
                        ) : <span className="text-[var(--ai4j-text-muted)]">{t("harness.work.noBlockers")}</span>}
                      </div>
                    )}

                    {docsLoading ? (
                      <div className="space-y-2">{[0, 1].map((i) => <div key={i} className="h-[68px] animate-pulse rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]" />)}</div>
                    ) : visibleDocs.length > 0 && (
                      <div className="space-y-2">
                        <div className="flex items-center justify-between">
                          <span className="inline-flex items-center gap-1.5 font-semibold text-[var(--ai4j-text-muted)]"><span>{t("harness.work.packageDocs")}</span><span className="font-mono font-normal tabular-nums text-[var(--ai4j-text-dim)]">{visibleDocs.length}</span></span>
                          <button type="button" onClick={() => setDocReaderOpen(true)} className="inline-flex cursor-pointer items-center gap-1 font-medium text-[var(--ai4j-accent)] hover:underline"><Maximize2 className="h-3 w-3" /><span>{t("harness.work.openReader")}</span></button>
                        </div>
                        {folderSummaries.length > 0 && (
                          <div className="flex flex-wrap gap-1.5">
                            {folderSummaries.map((f) => <button key={f.name} type="button" onClick={() => setDetailTab("docs")} className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 font-mono text-[var(--ai4j-text-secondary)] hover:border-blue-400 hover:text-[var(--ai4j-accent)]"><Folder className="h-3.5 w-3.5 text-amber-500/85" /><span>{f.name}/</span><span className="text-[var(--ai4j-text-dim)]">{f.count}</span></button>)}
                          </div>
                        )}
                        <div className="space-y-1.5">
                          {visibleDocs.slice(0, 6).map((d) => (
                            <button key={docKey(d)} type="button" onClick={() => setDocReaderOpen(true)} className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-left text-[var(--ai4j-text-primary)] hover:border-blue-400">
                              <span className="flex min-w-0 items-center gap-2"><FileText className="h-3.5 w-3.5 shrink-0 text-blue-500" /><span className="truncate font-mono">{docKey(d)}</span></span>
                              <span className="shrink-0 text-[var(--ai4j-text-dim)]">{Math.max(1, Math.round((d.content?.length || 0) / 1024))} KB</span>
                            </button>
                          ))}
                        </div>
                      </div>
                    )}
                  </div>
                )}

                {detailTab === "docs" && <div className="flex min-h-0 flex-1 flex-col overflow-hidden">{docsDrawer}</div>}

                {detailTab === "executions" && (
                  <div className="space-y-2.5">
                    {taskExecutions.length === 0 ? (
                      <EmptyState compact title={t("harness.work.noExecutions")} action={findDoc("progress.md") && <Button size="sm" variant="outline" onClick={() => setDocReaderOpen(true)}><FileText className="h-3.5 w-3.5 text-blue-500" /><span>{t("harness.work.viewProgressDoc")}</span></Button>} />
                    ) : taskExecutions.map((ex) => {
                      const isLive = ex.status === "RUNNING" || ex.status === "READY" || ex.status === "WAITING"
                      return (
                        <div key={ex.executionId} className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3">
                          <div className="flex items-center justify-between gap-2">
                            <span className="font-mono font-medium text-[var(--ai4j-text-primary)]" title={ex.executionId}>{formatShortId(ex.executionId)}</span>
                            <div className="flex items-center gap-2"><span className="text-[var(--ai4j-text-dim)]">{formatRelativeTime(ex.updatedAtEpochMs)}</span><Badge variant={ex.status === "SUCCEEDED" ? "emerald" : isLive ? "blue" : "default"}>{activityStatusLabel(ex.status)}</Badge></div>
                          </div>
                          {ex.inputSummary && <div className="rounded-lg bg-[var(--ai4j-surface-0)] p-2 font-mono text-[var(--ai4j-text-secondary)]">{ex.inputSummary}</div>}
                          {isLive && !hubBinding && (
                            <div className="flex gap-1.5 pt-1">
                              <Input type="text" value={steerDrafts[ex.executionId] ?? ""} onChange={(e) => setSteerDrafts((prev) => ({ ...prev, [ex.executionId]: e.target.value }))} placeholder={t("harness.work.steerPlaceholder")} className="h-7 flex-1 text-[13px]" />
                              <Button size="sm" variant="outline" disabled={!steerDrafts[ex.executionId]?.trim()} onClick={() => handleSteer(ex.executionId)}><Send className="h-3 w-3" /></Button>
                            </div>
                          )}
                        </div>
                      )
                    })}
                  </div>
                )}

                {detailTab === "closeout" && (
                  <div className="space-y-4">
                    {selectedTask.status === "DONE" ? (
                      <div className="flex flex-wrap items-center justify-between gap-2.5 rounded-2xl border border-emerald-200/80 bg-emerald-500/10 px-4 py-3 text-emerald-800 dark:border-emerald-900/50 dark:text-emerald-300">
                        <div className="flex items-center gap-2"><FileCheck2 className="h-4 w-4 shrink-0" /><span>{t("harness.work.taskCompleted")}</span></div>
                        {findDoc("closeout.md") && <button type="button" onClick={() => setDocReaderOpen(true)} className="shrink-0 cursor-pointer font-medium underline-offset-2 hover:underline">{t("harness.work.viewCloseoutDoc")}</button>}
                      </div>
                    ) : taskSubmission ? (
                      <div className="space-y-3 rounded-2xl border border-amber-200/85 bg-amber-500/10 p-4 dark:border-amber-900/60">
                        <div className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{taskSubmission.completionClaim}</div>
                        <div className="flex flex-wrap gap-2">
                          {!hubBinding && <Button size="sm" variant="outline" disabled={busyAction === "auto-review"} onClick={() => act("auto-review", () => client.dispatchReviewer({ taskId: selectedTask.taskId, submissionId: taskSubmission.submissionId, runtimeInstanceId: defaultRuntimeId }), t("harness.work.autoReviewDone"))}><Play className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t("harness.work.autoReview")}</span></Button>}
                          {hubBinding ? (
                            <Button size="sm" variant="primary" data-testid="hub-open-closeout-center" onClick={() => onNavigate("center", { taskId: selectedTask.taskId })}><CheckCircle2 className="h-3.5 w-3.5" /><span>{t("centerDispatch.tabLabel")}</span></Button>
                          ) : (
                            !isStrict && <Button size="sm" variant="primary" data-testid="delivery-local-complete" onClick={() => handleCloseout(false)}><CheckCircle2 className="h-3.5 w-3.5" /><span>{t("harness.work.approveCloseout")}</span></Button>
                          )}
                        </div>
                        {!hubBinding && isStrict && (
                          <div className="space-y-2 border-t border-amber-200/70 pt-3">
                            <Input type="text" value={signoff.review} onChange={(e) => setSignoff((p) => ({ ...p, review: e.target.value }))} placeholder={t("harness.work.reviewNotePlaceholder")} className="text-[13px]" />
                            <Input type="text" value={signoff.consent} onChange={(e) => setSignoff((p) => ({ ...p, consent: e.target.value }))} placeholder={t("harness.work.consentNotePlaceholder")} className="text-[13px]" />
                            <Button size="sm" variant="primary" onClick={() => handleCloseout(true)}>{t("harness.work.signAndComplete")}</Button>
                          </div>
                        )}
                      </div>
                    ) : (
                      <div className="space-y-3 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4 text-[var(--ai4j-text-muted)]">
                        <div>{t("harness.work.noSubmission")}</div>
                        <Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat(t("harness.prompts.submitTaskForReview", { id: selectedTask.taskId, title: selectedTask.title }))}>{t("harness.work.advanceInChat")}</Button>
                      </div>
                    )}
                    {certificate && <div className="rounded-xl border border-emerald-200 bg-emerald-500/10 px-3.5 py-2.5 font-mono text-emerald-800 dark:border-emerald-900/60 dark:text-emerald-300">{t("harness.work.deliveryCert")}{certificate.certificateId} {certificate.submissionDigest}</div>}
                  </div>
                )}
              </div>
            </div>
          )}
        </div>
      )}

      {subMode === "progress" && <HarnessProgressTimeline overview={overview} search={search} workFilterId={progressWorkFilterId} onClearWorkFilter={() => setProgressWorkFilterId(null)} onOpenTask={(tid) => openTaskIn("list", tid)} />}

      {subMode === "works" && (
        <PageShell maxWidth="4xl" innerClassName="space-y-3">
          {works.length === 0 ? <SectionCard padded><EmptyState compact title={t("harness.overview.noWorks")} /></SectionCard> : works.map((w) => {
            const prog = overview?.workProgress?.[w.workId]
            const linked = tasks.filter((item) => item.workId === w.workId || (w.taskIds ?? []).includes(item.taskId))
            const done = prog?.doneTasks ?? linked.filter((item) => item.status === "DONE").length
            const total = prog?.totalTasks ?? Math.max(linked.length, w.taskIds?.length ?? 0)
            return (
              <SectionCard
                key={w.workId} padded title={w.title} icon={<Layers className="h-4 w-4 text-blue-500" />}
                badge={w.status ? <Badge variant={statusMeta(w.status).variant}>{statusMeta(w.status).label}</Badge> : undefined}
                subtitle={`${formatShortId(w.workId)}${prog?.lastActivityAtEpochMs ? ` ${t("harness.work.progressTimeline.lastActivity", { time: formatRelativeTime(prog.lastActivityAtEpochMs) })}` : ""}`}
                actions={<><Button size="sm" variant="outline" onClick={() => openWorkProgress(w.workId)}><Activity className="h-3.5 w-3.5 text-emerald-500" /><span>{t("harness.work.viewProgress")}</span></Button><Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat(t("harness.prompts.advanceWork", { id: w.workId, title: w.title }))}>{t("harness.work.advanceWork")}</Button></>}
                bodyClassName="space-y-3"
              >
                <div className="space-y-1.5">
                  <div className="flex justify-between font-mono text-[13px] text-[var(--ai4j-text-muted)]"><span>{t("harness.work.completionProgress")}</span><span>{done}/{total}</span></div>
                  <MultiSegmentProgressBar total={total} done={done} inReview={prog?.pendingTasks ?? linked.filter((i) => i.status === "IN_REVIEW").length} active={prog?.executingTasks ?? linked.filter((i) => i.status === "ACTIVE").length} blocked={prog?.blockedTasks ?? linked.filter((i) => i.status === "BLOCKED").length} />
                </div>
                {linked.length > 0 && (
                  <div className="flex flex-wrap gap-1.5 border-t border-[var(--ai4j-border-subtle)] pt-2.5 text-[13px]">
                    {linked.slice(0, 8).map((lt) => <button key={lt.taskId} type="button" onClick={() => openTaskIn("board", lt.taskId)} className="inline-flex max-w-[260px] cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[var(--ai4j-text-secondary)] hover:border-blue-400 hover:text-[var(--ai4j-accent)]"><span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", statusMeta(lt.status).dot)} /><span className="truncate">{lt.title}</span></button>)}
                    {linked.length > 8 && <span className="self-center px-1 text-[var(--ai4j-text-dim)]">{t("harness.work.moreTasks", { count: linked.length - 8 })}</span>}
                  </div>
                )}
              </SectionCard>
            )
          })}
        </PageShell>
      )}

      {subMode === "todos" && (
        <PageShell maxWidth="4xl">
          <SectionCard divide>
            {todos.length === 0 ? <EmptyState compact title={t("harness.overview.noTodos")} /> : todos.map((td) => (
              <div key={td.todoId} className="flex items-center justify-between gap-3 px-5 py-3.5 text-[13px]">
                <div className="min-w-0"><div className="font-medium text-[var(--ai4j-text-primary)]">{td.title}</div>{td.notes && <div className="mt-0.5 text-[13px] text-[var(--ai4j-text-dim)]">{td.notes}</div>}</div>
                {td.promotedTaskId ? (
                  <button type="button" onClick={() => openTaskIn("board", td.promotedTaskId || null)} className="inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-full bg-emerald-500/15 px-2.5 py-0.5 font-mono text-[11px] font-medium text-emerald-700 hover:bg-emerald-500/25 dark:text-emerald-300">{t("harness.work.convertedBadge")} {formatShortId(td.promotedTaskId)}</button>
                ) : !hubBinding ? (
                  <Button size="sm" variant="outline" disabled={busyAction === `promote-${td.todoId}`} onClick={() => act(`promote-${td.todoId}`, () => client.promoteHarnessTodo(td.todoId), t("harness.overview.convertedToast"))}>{t("harness.overview.convertToTask")}</Button>
                ) : null}
              </div>
            ))}
          </SectionCard>
        </PageShell>
      )}

      <CompactModal open={dispatchOpen} onOpenChange={setDispatchOpen} maxWidth="lg" title={t("harness.work.dispatchTitle")} footer={<><Button size="sm" variant="ghost" onClick={() => setDispatchOpen(false)}>{t("common.cancel")}</Button><Button size="sm" variant="primary" disabled={!selectedTask || !dispatchForm.instructions.trim() || busyAction === "direct-dispatch"} onClick={handleDispatchSubmit}><Play className="h-3 w-3" /><span>{t("harness.work.dispatchSubmit")}</span></Button></>}>
        {selectedTask && (
          <div className="space-y-3 text-[13px]">
            <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2"><div className="font-mono text-[var(--ai4j-text-dim)]">{selectedTask.taskId}</div><div className="mt-0.5 text-[13px] font-medium text-[var(--ai4j-text-primary)]">{selectedTask.title}</div></div>
            <FieldRow horizontal className="px-0 py-1" label={t("harness.work.dispatchRuntime")}><SelectMenu size="sm" value={dispatchForm.runtimeId} onValueChange={(runtimeId) => patchDispatch({ runtimeId })} options={(overview?.runtimes ?? [{ id: "sdk-default", name: "AI4J SDK Built-in Runtime", runtimeType: "ai4j-sdk" }]).map((rt) => ({ value: rt.id, label: rt.name || rt.id, hint: rt.runtimeType }))} className="min-w-[200px]" /></FieldRow>
            <FieldRow horizontal className="px-0 py-1" label={t("harness.work.dispatchWorktree")}><Switch checked={dispatchForm.worktree} onCheckedChange={(worktree) => patchDispatch({ worktree })} /></FieldRow>
            <FieldRow horizontal className="px-0 py-1" label={t("harness.work.dispatchAutoReview")}><Switch checked={dispatchForm.autoReview} onCheckedChange={(autoReview) => patchDispatch({ autoReview })} /></FieldRow>
            <FieldRow label={t("harness.work.dispatchVerifyCmd")}><Input value={dispatchForm.verifyCmd} onChange={(e) => patchDispatch({ verifyCmd: e.target.value })} placeholder={t("harness.work.dispatchVerifyPlaceholder")} className="font-mono text-[13px]" /></FieldRow>
            <FieldRow label={t("harness.work.dispatchInstructions")}><textarea rows={4} value={dispatchForm.instructions} onChange={(e) => patchDispatch({ instructions: e.target.value })} placeholder={t("harness.work.dispatchInstructionsPlaceholder")} className="w-full resize-none rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2 text-[13px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-blue-400 focus:outline-none focus:ring-2 focus:ring-blue-500/15" /></FieldRow>
          </div>
        )}
      </CompactModal>

      <Dialog open={docReaderOpen} onOpenChange={setDocReaderOpen}>
        <DialogContent className="flex h-[85vh] w-[min(1040px,calc(100vw-32px))] max-w-none flex-col overflow-hidden p-0">
          <DialogTitle className="sr-only">{selectedTask?.title || t("harness.work.packageDocs")}</DialogTitle>
          {docsDrawer}
        </DialogContent>
      </Dialog>
    </div>
  )
}
