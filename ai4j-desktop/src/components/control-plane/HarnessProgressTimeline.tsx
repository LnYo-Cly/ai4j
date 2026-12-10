import { ArrowRight, CalendarClock, ChevronDown, ChevronRight, ChevronsDownUp, ChevronsUpDown, Layers, X } from "lucide-react"
import type { TFunction } from "i18next"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { HarnessEventItem, HarnessOverview, HarnessTask, HarnessWork } from "@/types"
import { EmptyState, PageShell, SectionCard } from "./controlPlanePrimitives"
import { formatShortId } from "./harnessShared"

export type ProgressStepKind = "created" | "started" | "submitted" | "returned" | "reviewed" | "consented" | "completed"
export type TimelineFilter = "all" | "completed" | "review"

export interface ProgressStepEvent { kind: ProgressStepKind; ts: number; actor?: string }
export interface TaskDayRow {
  taskId: string; title: string; knownTask: boolean; firstTs: number; lastTs: number
  steps: ProgressStepEvent[]; completed: boolean; submittedCount: number; returnedCount: number
}
export interface ProgressDayGroup {
  dayKey: string; dateMs: number; rows: TaskDayRow[]
  completedCount: number; submittedCount: number; returnedCount: number
}

export const PROGRESS_STEP_STYLE: Record<ProgressStepKind, string> = {
  created: "border-zinc-200/90 bg-zinc-100/90 text-zinc-600 dark:border-zinc-700/80 dark:bg-zinc-800/80 dark:text-zinc-300",
  started: "border-sky-200/90 bg-sky-50 text-sky-700 dark:border-sky-800/70 dark:bg-sky-500/16 dark:text-sky-300",
  submitted: "border-amber-200/90 bg-amber-50 text-amber-700 dark:border-amber-800/70 dark:bg-amber-500/16 dark:text-amber-300",
  returned: "border-rose-200/90 bg-rose-50 text-rose-700 dark:border-rose-800/70 dark:bg-rose-500/16 dark:text-rose-300",
  reviewed: "border-teal-200/90 bg-teal-50 text-teal-700 dark:border-teal-800/70 dark:bg-teal-500/16 dark:text-teal-300",
  consented: "border-violet-200/90 bg-violet-50 text-violet-700 dark:border-violet-800/70 dark:bg-violet-500/16 dark:text-violet-300",
  completed: "border-emerald-200/90 bg-emerald-50 text-emerald-700 dark:border-emerald-800/70 dark:bg-emerald-500/16 dark:text-emerald-300",
}

const EVENT_STEP_MAP: Record<string, ProgressStepKind> = {
  execution_started: "started", execution_claimed: "started", execution_created: "started", task_started: "started", execution_leased: "started",
  execution_submitted: "submitted", task_submitted: "submitted", submission_created: "submitted",
  submission_returned: "returned", review_changes_requested: "returned", task_reworked: "returned", task_completion_rejected: "returned",
  review_recorded: "reviewed", execution_reviewed: "reviewed", review_approved: "reviewed",
  review_consent_recorded: "consented", consent_signed: "consented", consent_recorded: "consented",
  task_completed: "completed", task_closed: "completed",
  task_bootstrapped: "created", task_created: "created",
}

function extractTaskIdFromEvent(ev: HarnessEventItem): string | null {
  const ref = Array.isArray(ev.entityRefs) ? ev.entityRefs.find((r) => typeof r === "string" && r.startsWith("task/")) : undefined
  if (ref) return ref.slice(5)
  if ((ev.entityType?.toLowerCase() === "task" && ev.entityId) || ev.entityId?.startsWith("task_")) return ev.entityId
  const payload = (ev as unknown as { payload?: Record<string, unknown> }).payload
  return payload && typeof payload.taskId === "string" && payload.taskId.trim() ? payload.taskId.trim() : null
}

const pad2 = (n: number) => String(n).padStart(2, "0")
const toLocalDayKey = (ts: number) => {
  const d = new Date(ts)
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`
}
const fmtClock = (ts: number, seconds = false) => {
  const d = new Date(ts)
  const base = `${pad2(d.getHours())}:${pad2(d.getMinutes())}`
  return seconds ? `${base}:${pad2(d.getSeconds())}` : base
}
export const formatTimelineClockHHmm = (ts: number) => fmtClock(ts, false)

export function formatTimelineDayHeading(dayKey: string, t: TFunction): string {
  const now = new Date()
  if (dayKey === toLocalDayKey(now.getTime())) return t("harness.work.progressTimeline.today")
  if (dayKey === toLocalDayKey(now.getTime() - 86_400_000)) return t("harness.work.progressTimeline.yesterday")
  const [y, m, d] = dayKey.split("-")
  return Number(y) === now.getFullYear() ? `${m}-${d}` : dayKey
}

export function ProgressStepChain({ steps, className }: { steps: ProgressStepEvent[]; className?: string }) {
  const { t } = useTranslation()
  return (
    <div className={cn("flex flex-wrap items-center gap-1", className)}>
      {steps.map((step, idx) => (
        <div key={`${step.kind}-${step.ts}-${idx}`} className="inline-flex items-center gap-1">
          {idx > 0 && <ArrowRight className="h-3 w-3 shrink-0 text-[var(--ai4j-border-strong)]" />}
          <Tip content={step.actor ? `${fmtClock(step.ts, true)} · ${step.actor}` : fmtClock(step.ts, true)}>
            <span className={cn("inline-flex items-center rounded-md border px-2 py-0.5 text-[11px] font-medium leading-tight", PROGRESS_STEP_STYLE[step.kind])}>
              {t(`harness.work.progressTimeline.steps.${step.kind}`)}
            </span>
          </Tip>
        </div>
      ))}
    </div>
  )
}

/** Multi-segment HA-style status distribution bar (done/review/active/blocked counts). */
export function MultiSegmentProgressBar({
  total, done, inReview = 0, active = 0, blocked = 0, className,
}: {
  total: number; done: number; inReview?: number; active?: number; blocked?: number; className?: string
}) {
  const denom = Math.max(1, total)
  const segments = [[done, "bg-emerald-500"], [inReview, "bg-amber-400"], [active, "bg-blue-500"], [blocked, "bg-rose-400"]] as const
  let used = 0
  return (
    <div className={cn("flex h-2 w-full overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]", className)}>
      {segments.map(([count, color]) => {
        const w = Math.min(100 - used, (count / denom) * 100)
        used += w
        return w > 0 ? <div key={color} className={cn("h-full transition-all duration-300", color)} style={{ width: `${w}%` }} /> : null
      })}
    </div>
  )
}

export function buildProgressDayGroups({
  events, tasks, workScopedTaskIds = null, search = "", filter = "all",
}: {
  events: HarnessEventItem[]; tasks: HarnessTask[]; workScopedTaskIds?: Set<string> | null; search?: string; filter?: TimelineFilter
}): ProgressDayGroup[] {
  const taskById = new Map(tasks.map((task) => [task.taskId, task]))
  const q = search.trim().toLowerCase()
  const dayMap = new Map<string, Map<string, ProgressStepEvent[]>>()
  const pushStep = (dayKey: string, taskId: string, ev: ProgressStepEvent) => {
    const byTask = dayMap.get(dayKey) ?? new Map<string, ProgressStepEvent[]>()
    if (!dayMap.has(dayKey)) dayMap.set(dayKey, byTask)
    const list = byTask.get(taskId)
    if (list) list.push(ev)
    else byTask.set(taskId, [ev])
  }

  for (const ev of events) {
    const kind = EVENT_STEP_MAP[(ev.type || ev.eventType || "").trim().toLowerCase().replace(/\./g, "_")]
    const taskId = kind ? extractTaskIdFromEvent(ev) : null
    const ts = ev.timestampEpochMs ?? ev.createdAtEpochMs ?? 0
    if (!kind || !taskId || !ts || (workScopedTaskIds && !workScopedTaskIds.has(taskId))) continue
    pushStep(toLocalDayKey(ts), taskId, { kind, ts, actor: ev.actorLabel || ev.actor?.id })
  }
  if (dayMap.size === 0 && tasks.length > 0) {
    for (const task of tasks) {
      const ts = task.updatedAtEpochMs ?? 0
      if (!ts || (workScopedTaskIds && !workScopedTaskIds.has(task.taskId))) continue
      const kind: ProgressStepKind = task.status === "DONE" ? "completed" : task.status === "IN_REVIEW" ? "submitted" : task.status === "ACTIVE" ? "started" : "created"
      pushStep(toLocalDayKey(ts), task.taskId, { kind, ts })
    }
  }

  const groups: ProgressDayGroup[] = []
  for (const [dayKey, tasksInDay] of dayMap.entries()) {
    const rows: TaskDayRow[] = []
    let completedCount = 0
    let submittedCount = 0
    let returnedCount = 0
    for (const [taskId, rawSteps] of tasksInDay.entries()) {
      const sorted = [...rawSteps].sort((a, b) => a.ts - b.ts)
      const filteredSteps = sorted.some((s) => s.kind !== "created") ? sorted.filter((s) => s.kind !== "created") : sorted
      const chain = filteredSteps.filter((s, i) => i === 0 || filteredSteps[i - 1].kind !== s.kind)
      if (chain.length === 0) continue
      const known = taskById.get(taskId)
      const title = known?.title || formatShortId(taskId)
      if (q && !title.toLowerCase().includes(q) && !taskId.toLowerCase().includes(q)) continue
      const taskSubmitted = filteredSteps.filter((s) => s.kind === "submitted").length
      const taskReturned = filteredSteps.filter((s) => s.kind === "returned").length
      const taskCompleted = filteredSteps.some((s) => s.kind === "completed")
      if (filter === "completed" && !taskCompleted) continue
      if (filter === "review" && taskSubmitted === 0 && taskReturned === 0 && !chain.some((s) => s.kind === "reviewed")) continue
      if (taskCompleted) completedCount += 1
      submittedCount += taskSubmitted
      returnedCount += taskReturned
      rows.push({ taskId, title, knownTask: Boolean(known), firstTs: chain[0].ts, lastTs: chain[chain.length - 1].ts, steps: chain, completed: taskCompleted, submittedCount: taskSubmitted, returnedCount: taskReturned })
    }
    if (rows.length === 0) continue
    rows.sort((a, b) => a.firstTs - b.firstTs)
    groups.push({ dayKey, dateMs: rows[rows.length - 1].lastTs, rows, completedCount, submittedCount, returnedCount })
  }
  return groups.sort((a, b) => b.dayKey.localeCompare(a.dayKey))
}

export function formatDayRollupSummary(g: ProgressDayGroup, t: TFunction): string {
  const parts: string[] = []
  if (g.completedCount > 0) parts.push(t("harness.work.progressTimeline.dayCompleted", { count: g.completedCount }))
  if (g.submittedCount > 0) parts.push(t("harness.work.progressTimeline.daySubmitted", { count: g.submittedCount }))
  if (g.returnedCount > 0) parts.push(t("harness.work.progressTimeline.dayReturned", { count: g.returnedCount }))
  if (parts.length === 0) parts.push(t("harness.work.progressTimeline.dayActive", { count: g.rows.length }))
  return parts.join(" · ")
}

export function HarnessProgressTimeline({
  overview, search, workFilterId, onClearWorkFilter, onOpenTask,
}: {
  overview: HarnessOverview | null; search: string; workFilterId: string | null; onClearWorkFilter: () => void; onOpenTask: (taskId: string) => void
}) {
  const { t } = useTranslation()
  const [filter, setFilter] = useState<TimelineFilter>("all")
  const [collapsedDays, setCollapsedDays] = useState<Record<string, boolean>>({})
  const tasks = overview?.tasks ?? []
  const works = overview?.works ?? []
  const events = overview?.events ?? []

  const activeWork: HarnessWork | null = useMemo(() => (workFilterId ? works.find((w) => w.workId === workFilterId) ?? null : null), [works, workFilterId])
  const workScopedTaskIds = useMemo(() => {
    if (!activeWork) return null
    const ids = new Set<string>([...(activeWork.taskIds ?? []), activeWork.workId])
    for (const task of tasks) if (task.workId === activeWork.workId) ids.add(task.taskId)
    return ids
  }, [activeWork, tasks])

  const summary = useMemo(() => {
    if (activeWork) {
      const p = overview?.workProgress?.[activeWork.workId]
      const total = p?.totalTasks ?? (workScopedTaskIds?.size ?? 0)
      const [done, active, inReview, blocked] = [p?.doneTasks ?? 0, p?.executingTasks ?? 0, p?.pendingTasks ?? 0, p?.blockedTasks ?? 0]
      return { total, done, active, inReview, blocked, planned: p?.plannedTasks ?? Math.max(0, total - done - active - inReview - blocked), cancelled: p?.cancelledTasks ?? 0, lastActivityMs: p?.lastActivityAtEpochMs ?? 0 }
    }
    const [done, inReview, active, blocked, cancelled] = ["DONE", "IN_REVIEW", "ACTIVE", "BLOCKED", "CANCELLED"].map((s) => tasks.filter((x) => x.status === s).length)
    const lastActivityMs = events.reduce((m, ev) => Math.max(m, ev.timestampEpochMs ?? ev.createdAtEpochMs ?? 0), 0) || tasks.reduce((m, task) => Math.max(m, task.updatedAtEpochMs ?? 0), 0)
    return { total: tasks.length, done, active, inReview, blocked, planned: Math.max(0, tasks.length - done - inReview - active - blocked - cancelled), cancelled, lastActivityMs }
  }, [activeWork, overview?.workProgress, workScopedTaskIds, tasks, events])

  const dayGroups = useMemo(() => buildProgressDayGroups({ events, tasks, workScopedTaskIds, search, filter }), [events, tasks, workScopedTaskIds, search, filter])
  const isCollapsed = (dayKey: string, idx: number) => collapsedDays[dayKey] ?? idx >= 2
  const allExpanded = dayGroups.length > 0 && dayGroups.every((g, idx) => !isCollapsed(g.dayKey, idx))
  const toggleAll = () => setCollapsedDays(Object.fromEntries(dayGroups.map((g) => [g.dayKey, allExpanded])))

  const legend = [
    ["bg-emerald-500", "legendDone", summary.done, true],
    ["bg-amber-400", "legendReview", summary.inReview, summary.inReview > 0],
    ["bg-blue-500", "legendActive", summary.active, summary.active > 0],
    ["bg-[var(--ai4j-border-strong)]", "legendPlanned", summary.planned, summary.planned > 0],
    ["bg-[var(--ai4j-surface-2)]", "legendCancelled", summary.cancelled, summary.cancelled > 0],
  ] as const

  return (
    <PageShell maxWidth="5xl" className="bg-[var(--ai4j-surface-1)]/40" innerClassName="space-y-4">
      <SectionCard padded>
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex min-w-0 flex-1 flex-wrap items-center gap-3">
            <div className="w-44 shrink-0 sm:w-56"><MultiSegmentProgressBar total={summary.total} done={summary.done} inReview={summary.inReview} active={summary.active} blocked={summary.blocked} /></div>
            <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-[12px]">
              <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">{summary.done}/{summary.total}</span>
              {summary.lastActivityMs > 0 && <span className="text-[var(--ai4j-text-dim)]">· {t("harness.work.progressTimeline.lastActivity", { time: formatRelativeTime(summary.lastActivityMs) })}</span>}
            </div>
          </div>
          <div className="flex shrink-0 flex-wrap items-center gap-1.5">
            <SegmentedControl size="xs" value={filter} onValueChange={setFilter} options={[
              { value: "all", label: t("harness.work.progressTimeline.filterAll") },
              { value: "completed", label: t("harness.work.progressTimeline.filterCompleted") },
              { value: "review", label: t("harness.work.progressTimeline.filterReview") },
            ]} />
            {dayGroups.length > 0 && (
              <button type="button" onClick={toggleAll} className="inline-flex h-7 cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 text-[11.5px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                {allExpanded ? <ChevronsDownUp className="h-3.5 w-3.5" /> : <ChevronsUpDown className="h-3.5 w-3.5" />}
                <span>{t(allExpanded ? "harness.work.progressTimeline.collapseAll" : "harness.work.progressTimeline.expandAll")}</span>
              </button>
            )}
          </div>
        </div>
        <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5 text-[11px] text-[var(--ai4j-text-muted)]">
          <div className="flex flex-wrap items-center gap-x-3.5 gap-y-1">
            {legend.filter(([, , , show]) => show).map(([dot, key, count]) => (
              <span key={key} className="inline-flex items-center gap-1.5"><span className={cn("h-2 w-2 rounded-full", dot)} />{t(`harness.work.progressTimeline.${key}`, { count })}</span>
            ))}
          </div>
          {activeWork && (
            <div className="inline-flex items-center gap-1.5 rounded-full border border-blue-200/90 bg-blue-500/10 px-2.5 py-0.5 text-[11px] font-medium text-blue-700 dark:border-blue-800/80 dark:text-blue-300">
              <Layers className="h-3 w-3 shrink-0" />
              <span className="max-w-[260px] truncate">{t("harness.work.progressTimeline.workScope", { title: activeWork.title })}</span>
              <button type="button" onClick={onClearWorkFilter} title={t("harness.work.progressTimeline.clearScope")} className="ml-0.5 cursor-pointer rounded-full p-0.5 hover:bg-blue-500/20"><X className="h-3 w-3" /></button>
            </div>
          )}
        </div>
      </SectionCard>

      {dayGroups.length === 0 ? (
        <SectionCard padded><EmptyState icon={<CalendarClock className="h-7 w-7" />} title={t("harness.work.progressTimeline.emptyTitle")} description={t("harness.work.progressTimeline.emptyDesc")} /></SectionCard>
      ) : (
        <SectionCard divide>
          {dayGroups.map((group, idx) => {
            const collapsed = isCollapsed(group.dayKey, idx)
            return (
              <div key={group.dayKey}>
                <button type="button" onClick={() => setCollapsedDays((prev) => ({ ...prev, [group.dayKey]: !collapsed }))} className="flex w-full cursor-pointer items-center justify-between gap-3 px-5 py-3 text-left transition-colors hover:bg-[var(--ai4j-alpha-subtle)]">
                  <div className="flex min-w-0 items-center gap-3">
                    <span className="w-12 shrink-0 font-mono text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">{formatTimelineDayHeading(group.dayKey, t)}</span>
                    <span className="truncate text-[12.5px] font-medium text-[var(--ai4j-text-secondary)]">{formatDayRollupSummary(group, t)}</span>
                  </div>
                  <span className="inline-flex shrink-0 items-center gap-1 text-[11.5px] text-[var(--ai4j-text-dim)]">
                    <span>{t(collapsed ? "harness.work.progressTimeline.expandDay" : "harness.work.progressTimeline.collapseDay")}</span>
                    {collapsed ? <ChevronRight className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
                  </span>
                </button>
                {!collapsed && (
                  <div className="divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50 px-5 py-1.5">
                    {group.rows.map((row) => (
                      <div key={`${group.dayKey}:${row.taskId}`} className="group grid grid-cols-[44px_minmax(0,1fr)] items-center gap-x-3 gap-y-1.5 py-2 text-[12px] md:grid-cols-[44px_minmax(0,1.25fr)_minmax(260px,1fr)]">
                        <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{formatTimelineClockHHmm(row.firstTs)}</span>
                        <button type="button" onClick={() => row.knownTask && onOpenTask(row.taskId)} disabled={!row.knownTask} title={row.knownTask ? `${row.title} (${row.taskId})` : row.taskId} className={cn("min-w-0 truncate text-left text-[12.5px] transition-colors", row.knownTask ? "cursor-pointer font-medium text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)]" : "cursor-default font-mono text-[var(--ai4j-text-dim)]")}>{row.title}</button>
                        <ProgressStepChain steps={row.steps} className="col-start-2 md:col-start-auto" />
                      </div>
                    ))}
                  </div>
                )}
              </div>
            )
          })}
        </SectionCard>
      )}
    </PageShell>
  )
}
