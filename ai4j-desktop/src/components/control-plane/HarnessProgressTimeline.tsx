import {
  ArrowRight,
  CalendarClock,
  ChevronDown,
  ChevronRight,
  ChevronsDownUp,
  ChevronsUpDown,
  Layers,
  X,
} from "lucide-react"
import type { TFunction } from "i18next"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { HarnessEventItem, HarnessOverview, HarnessTask, HarnessWork } from "@/types"
import { formatShortId } from "./harnessShared"

export type ProgressStepKind =
  | "created"
  | "started"
  | "submitted"
  | "returned"
  | "reviewed"
  | "consented"
  | "completed"

export interface ProgressStepEvent {
  kind: ProgressStepKind
  ts: number
  actor?: string
}

export interface TaskDayRow {
  taskId: string
  title: string
  knownTask: boolean
  firstTs: number
  lastTs: number
  steps: ProgressStepEvent[]
  completed: boolean
  submittedCount: number
  returnedCount: number
}

export interface ProgressDayGroup {
  dayKey: string
  dateMs: number
  rows: TaskDayRow[]
  completedCount: number
  submittedCount: number
  returnedCount: number
}

export type TimelineFilter = "all" | "completed" | "review"

export const PROGRESS_STEP_STYLE: Record<ProgressStepKind, string> = {
  created:
    "border-zinc-200/90 bg-zinc-100/90 text-zinc-600 dark:border-zinc-700/80 dark:bg-zinc-800/80 dark:text-zinc-300",
  started:
    "border-sky-200/90 bg-sky-50 text-sky-700 dark:border-sky-800/70 dark:bg-sky-500/16 dark:text-sky-300",
  submitted:
    "border-amber-200/90 bg-amber-50 text-amber-700 dark:border-amber-800/70 dark:bg-amber-500/16 dark:text-amber-300",
  returned:
    "border-rose-200/90 bg-rose-50 text-rose-700 dark:border-rose-800/70 dark:bg-rose-500/16 dark:text-rose-300",
  reviewed:
    "border-teal-200/90 bg-teal-50 text-teal-700 dark:border-teal-800/70 dark:bg-teal-500/16 dark:text-teal-300",
  consented:
    "border-violet-200/90 bg-violet-50 text-violet-700 dark:border-violet-800/70 dark:bg-violet-500/16 dark:text-violet-300",
  completed:
    "border-emerald-200/90 bg-emerald-50 text-emerald-700 dark:border-emerald-800/70 dark:bg-emerald-500/16 dark:text-emerald-300",
}

function classifyEventStep(rawType?: string): ProgressStepKind | null {
  if (!rawType) return null
  const t = rawType.trim().toLowerCase().replace(/\./g, "_")
  if (
    t === "execution_started" ||
    t === "execution_claimed" ||
    t === "execution_created" ||
    t === "task_started" ||
    t === "execution_leased"
  ) {
    return "started"
  }
  if (t === "execution_submitted" || t === "task_submitted" || t === "submission_created") {
    return "submitted"
  }
  if (
    t === "submission_returned" ||
    t === "review_changes_requested" ||
    t === "task_reworked" ||
    t === "task_completion_rejected"
  ) {
    return "returned"
  }
  if (t === "review_recorded" || t === "execution_reviewed" || t === "review_approved") {
    return "reviewed"
  }
  if (t === "review_consent_recorded" || t === "consent_signed" || t === "consent_recorded") {
    return "consented"
  }
  if (t === "task_completed" || t === "task_closed") {
    return "completed"
  }
  if (t === "task_bootstrapped" || t === "task_created") {
    return "created"
  }
  return null
}

function extractTaskIdFromEvent(ev: HarnessEventItem): string | null {
  if (Array.isArray(ev.entityRefs)) {
    for (const ref of ev.entityRefs) {
      if (typeof ref === "string" && ref.startsWith("task/")) {
        return ref.slice(5)
      }
    }
  }
  if (ev.entityType && ev.entityType.toLowerCase() === "task" && ev.entityId) {
    return ev.entityId
  }
  if (ev.entityId && ev.entityId.startsWith("task_")) {
    return ev.entityId
  }
  const payload = (ev as unknown as { payload?: Record<string, unknown> }).payload
  if (payload && typeof payload.taskId === "string" && payload.taskId.trim()) {
    return payload.taskId.trim()
  }
  return null
}

function toLocalDayKey(ts: number): string {
  const d = new Date(ts)
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, "0")
  const day = String(d.getDate()).padStart(2, "0")
  return `${y}-${m}-${day}`
}

export function formatTimelineClockHHmm(ts: number): string {
  const d = new Date(ts)
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`
}

function formatClockFull(ts: number): string {
  const d = new Date(ts)
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}:${String(d.getSeconds()).padStart(2, "0")}`
}

export function formatTimelineDayHeading(
  dayKey: string,
  t: TFunction,
): string {
  const now = new Date()
  const todayKey = toLocalDayKey(now.getTime())
  if (dayKey === todayKey) return t("harness.work.progressTimeline.today")
  const yesterday = new Date(now.getTime() - 86_400_000)
  if (dayKey === toLocalDayKey(yesterday.getTime())) {
    return t("harness.work.progressTimeline.yesterday")
  }
  const [y, m, d] = dayKey.split("-")
  return Number(y) === now.getFullYear() ? `${m}-${d}` : dayKey
}

export function ProgressStepChain({
  steps,
  className,
}: {
  steps: ProgressStepEvent[]
  className?: string
}) {
  const { t } = useTranslation()
  return (
    <div className={cn("flex flex-wrap items-center gap-1", className)}>
      {steps.map((step, sIdx) => (
        <div
          key={`${step.kind}-${step.ts}-${sIdx}`}
          className="inline-flex items-center gap-1"
        >
          {sIdx > 0 && (
            <ArrowRight className="h-3 w-3 shrink-0 text-zinc-300 dark:text-zinc-600" />
          )}
          <Tip
            content={
              step.actor
                ? `${formatClockFull(step.ts)} · ${step.actor}`
                : formatClockFull(step.ts)
            }
          >
            <span
              className={cn(
                "inline-flex items-center rounded-md border px-2 py-0.5 text-[11px] font-medium leading-tight",
                PROGRESS_STEP_STYLE[step.kind],
              )}
            >
              {t(`harness.work.progressTimeline.steps.${step.kind}`)}
            </span>
          </Tip>
        </div>
      ))}
    </div>
  )
}

/** Multi-segment HA-style progress bar (emerald=done, amber=review, blue=active, zinc=planned). */
export function MultiSegmentProgressBar({
  total,
  done,
  inReview = 0,
  active = 0,
  blocked = 0,
  className,
}: {
  total: number
  done: number
  inReview?: number
  active?: number
  blocked?: number
  className?: string
}) {
  const denom = Math.max(1, total)
  const donePct = Math.min(100, (done / denom) * 100)
  const reviewPct = Math.min(100 - donePct, (inReview / denom) * 100)
  const activePct = Math.min(100 - donePct - reviewPct, (active / denom) * 100)
  const blockedPct = Math.min(100 - donePct - reviewPct - activePct, (blocked / denom) * 100)

  return (
    <div
      className={cn(
        "flex h-2 w-full overflow-hidden rounded-full bg-zinc-200/80 dark:bg-zinc-800",
        className,
      )}
    >
      {donePct > 0 && (
        <div
          className="h-full bg-emerald-500 transition-all duration-300"
          style={{ width: `${donePct}%` }}
        />
      )}
      {reviewPct > 0 && (
        <div
          className="h-full bg-amber-400 transition-all duration-300"
          style={{ width: `${reviewPct}%` }}
        />
      )}
      {activePct > 0 && (
        <div
          className="h-full bg-blue-500 transition-all duration-300"
          style={{ width: `${activePct}%` }}
        />
      )}
      {blockedPct > 0 && (
        <div
          className="h-full bg-rose-400 transition-all duration-300"
          style={{ width: `${blockedPct}%` }}
        />
      )}
    </div>
  )
}

/** Shared day-grouped task transition aggregator used by both Full Timeline and Overview Digest. */
export function buildProgressDayGroups({
  events,
  tasks,
  workScopedTaskIds = null,
  search = "",
  filter = "all",
}: {
  events: HarnessEventItem[]
  tasks: HarnessTask[]
  workScopedTaskIds?: Set<string> | null
  search?: string
  filter?: TimelineFilter
}): ProgressDayGroup[] {
  const taskById = new Map<string, HarnessTask>()
  for (const task of tasks) {
    taskById.set(task.taskId, task)
  }

  const q = search.trim().toLowerCase()
  const dayMap = new Map<string, Map<string, ProgressStepEvent[]>>()

  for (const ev of events) {
    const stepKind = classifyEventStep(ev.type || ev.eventType)
    if (!stepKind) continue
    const taskId = extractTaskIdFromEvent(ev)
    if (!taskId) continue
    if (workScopedTaskIds && !workScopedTaskIds.has(taskId)) continue
    const ts = ev.timestampEpochMs ?? ev.createdAtEpochMs ?? 0
    if (!ts) continue

    const dayKey = toLocalDayKey(ts)
    let tasksInDay = dayMap.get(dayKey)
    if (!tasksInDay) {
      tasksInDay = new Map<string, ProgressStepEvent[]>()
      dayMap.set(dayKey, tasksInDay)
    }
    let arr = tasksInDay.get(taskId)
    if (!arr) {
      arr = []
      tasksInDay.set(taskId, arr)
    }
    arr.push({
      kind: stepKind,
      ts,
      actor: ev.actorLabel || ev.actor?.id,
    })
  }

  if (dayMap.size === 0 && tasks.length > 0) {
    for (const task of tasks) {
      if (workScopedTaskIds && !workScopedTaskIds.has(task.taskId)) continue
      const ts = task.updatedAtEpochMs ?? 0
      if (!ts) continue
      const step: ProgressStepKind =
        task.status === "DONE"
          ? "completed"
          : task.status === "IN_REVIEW"
            ? "submitted"
            : task.status === "ACTIVE"
              ? "started"
              : "created"
      const dayKey = toLocalDayKey(ts)
      let tasksInDay = dayMap.get(dayKey)
      if (!tasksInDay) {
        tasksInDay = new Map<string, ProgressStepEvent[]>()
        dayMap.set(dayKey, tasksInDay)
      }
      tasksInDay.set(task.taskId, [{ kind: step, ts }])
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
      const hasLifecycleAction = sorted.some((s) => s.kind !== "created")
      const filteredSteps = hasLifecycleAction
        ? sorted.filter((s) => s.kind !== "created")
        : sorted

      const taskSubmitted = filteredSteps.filter((s) => s.kind === "submitted").length
      const taskReturned = filteredSteps.filter((s) => s.kind === "returned").length
      const taskCompleted = filteredSteps.some((s) => s.kind === "completed")

      const chain: ProgressStepEvent[] = []
      for (const s of filteredSteps) {
        if (chain.length === 0 || chain[chain.length - 1].kind !== s.kind) {
          chain.push(s)
        }
      }
      if (chain.length === 0) continue

      const known = taskById.get(taskId)
      const title = known?.title || formatShortId(taskId)

      if (q) {
        const hit =
          title.toLowerCase().includes(q) ||
          taskId.toLowerCase().includes(q)
        if (!hit) continue
      }
      if (filter === "completed" && !taskCompleted) continue
      if (filter === "review" && taskSubmitted === 0 && taskReturned === 0 && !chain.some((s) => s.kind === "reviewed")) {
        continue
      }

      if (taskCompleted) completedCount += 1
      submittedCount += taskSubmitted
      returnedCount += taskReturned

      rows.push({
        taskId,
        title,
        knownTask: Boolean(known),
        firstTs: chain[0].ts,
        lastTs: chain[chain.length - 1].ts,
        steps: chain,
        completed: taskCompleted,
        submittedCount: taskSubmitted,
        returnedCount: taskReturned,
      })
    }

    if (rows.length === 0) continue
    rows.sort((a, b) => a.firstTs - b.firstTs)
    groups.push({
      dayKey,
      dateMs: rows[rows.length - 1].lastTs,
      rows,
      completedCount,
      submittedCount,
      returnedCount,
    })
  }

  groups.sort((a, b) => b.dayKey.localeCompare(a.dayKey))
  return groups
}

export function formatDayRollupSummary(
  g: ProgressDayGroup,
  t: TFunction,
): string {
  const parts: string[] = []
  if (g.completedCount > 0) {
    parts.push(t("harness.work.progressTimeline.dayCompleted", { count: g.completedCount }))
  }
  if (g.submittedCount > 0) {
    parts.push(t("harness.work.progressTimeline.daySubmitted", { count: g.submittedCount }))
  }
  if (g.returnedCount > 0) {
    parts.push(t("harness.work.progressTimeline.dayReturned", { count: g.returnedCount }))
  }
  if (parts.length === 0) {
    parts.push(t("harness.work.progressTimeline.dayActive", { count: g.rows.length }))
  }
  return parts.join(" · ")
}

export function HarnessProgressTimeline({
  overview,
  search,
  workFilterId,
  onClearWorkFilter,
  onOpenTask,
}: {
  overview: HarnessOverview | null
  search: string
  workFilterId: string | null
  onClearWorkFilter: () => void
  onOpenTask: (taskId: string) => void
}) {
  const { t } = useTranslation()
  const [filter, setFilter] = useState<TimelineFilter>("all")
  const [collapsedDays, setCollapsedDays] = useState<Record<string, boolean>>({})

  const tasks = overview?.tasks ?? []
  const works = overview?.works ?? []
  const events = overview?.events ?? []

  const activeWork: HarnessWork | null = useMemo(
    () => (workFilterId ? works.find((w) => w.workId === workFilterId) ?? null : null),
    [works, workFilterId],
  )

  const workScopedTaskIds = useMemo(() => {
    if (!activeWork) return null
    const ids = new Set<string>(activeWork.taskIds ?? [])
    for (const task of tasks) {
      if (task.workId === activeWork.workId) {
        ids.add(task.taskId)
      }
    }
    ids.add(activeWork.workId)
    return ids
  }, [activeWork, tasks])

  // Summary counts for top multi-segment progress bar
  const summaryStats = useMemo(() => {
    if (activeWork) {
      const prog = overview?.workProgress?.[activeWork.workId]
      const total = prog?.totalTasks ?? (workScopedTaskIds ? workScopedTaskIds.size : 0)
      const done = prog?.doneTasks ?? 0
      const active = prog?.executingTasks ?? 0
      const inReview = prog?.pendingTasks ?? 0
      const blocked = prog?.blockedTasks ?? 0
      const planned = prog?.plannedTasks ?? Math.max(0, total - done - active - inReview - blocked)
      const cancelled = prog?.cancelledTasks ?? 0
      const pct = total > 0 ? Math.round((done / total) * 100) : 0
      return {
        total,
        done,
        active,
        inReview,
        blocked,
        planned,
        cancelled,
        pct,
        lastActivityMs: prog?.lastActivityAtEpochMs ?? 0,
      }
    }
    const total = tasks.length
    const done = tasks.filter((x) => x.status === "DONE").length
    const inReview = tasks.filter((x) => x.status === "IN_REVIEW").length
    const active = tasks.filter((x) => x.status === "ACTIVE").length
    const blocked = tasks.filter((x) => x.status === "BLOCKED").length
    const cancelled = tasks.filter((x) => x.status === "CANCELLED").length
    const planned = Math.max(0, total - done - inReview - active - blocked - cancelled)
    const pct = total > 0 ? Math.round((done / total) * 100) : 0
    let latest = 0
    for (const ev of events) {
      const ts = ev.timestampEpochMs ?? ev.createdAtEpochMs ?? 0
      if (ts > latest) latest = ts
    }
    if (latest === 0) {
      for (const task of tasks) {
        if ((task.updatedAtEpochMs ?? 0) > latest) latest = task.updatedAtEpochMs ?? 0
      }
    }
    return {
      total,
      done,
      active,
      inReview,
      blocked,
      planned,
      cancelled,
      pct,
      lastActivityMs: latest,
    }
  }, [activeWork, overview?.workProgress, workScopedTaskIds, tasks, events])

  const dayGroups: ProgressDayGroup[] = useMemo(
    () =>
      buildProgressDayGroups({
        events,
        tasks,
        workScopedTaskIds,
        search,
        filter,
      }),
    [events, tasks, workScopedTaskIds, search, filter],
  )

  const isDayCollapsed = (dayKey: string, idx: number): boolean => {
    if (collapsedDays[dayKey] !== undefined) return collapsedDays[dayKey]
    // Default expand top 2 most recent days; collapse older days for compact overview
    return idx >= 2
  }

  const allExpanded =
    dayGroups.length > 0 && dayGroups.every((g, idx) => !isDayCollapsed(g.dayKey, idx))

  const toggleAllDays = () => {
    const next: Record<string, boolean> = {}
    for (const g of dayGroups) {
      next[g.dayKey] = allExpanded
    }
    setCollapsedDays(next)
  }

  const formatDayStats = (g: ProgressDayGroup): string => formatDayRollupSummary(g, t)

  return (
    <div className="min-h-0 flex-1 overflow-y-auto bg-[#FAFAFB] px-6 py-5 dark:bg-[#0B0B0D]">
      <div className="mx-auto max-w-5xl space-y-4">
        {/* Top Progress Summary Card (HA-GUI Multi-Segment Bar + Controls) */}
        <div className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-[#161619]">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex min-w-0 flex-1 flex-wrap items-center gap-3">
              <div className="w-44 shrink-0 sm:w-56">
                <MultiSegmentProgressBar
                  total={summaryStats.total}
                  done={summaryStats.done}
                  inReview={summaryStats.inReview}
                  active={summaryStats.active}
                  blocked={summaryStats.blocked}
                />
              </div>
              <div className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-[12px]">
                <span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">
                  {t("harness.work.progressTimeline.summaryDoneRatio", {
                    done: summaryStats.done,
                    total: summaryStats.total,
                    pct: summaryStats.pct,
                  })}
                </span>
                {summaryStats.lastActivityMs > 0 && (
                  <span className="text-zinc-400">
                    ·{" "}
                    {t("harness.work.progressTimeline.lastActivity", {
                      time: formatRelativeTime(summaryStats.lastActivityMs),
                    })}
                  </span>
                )}
              </div>
            </div>

            <div className="flex shrink-0 flex-wrap items-center gap-1.5">
              {/* Filter pills */}
              <SegmentedControl
                size="xs"
                value={filter}
                onValueChange={setFilter}
                options={[
                  { value: "all", label: t("harness.work.progressTimeline.filterAll") },
                  { value: "completed", label: t("harness.work.progressTimeline.filterCompleted") },
                  { value: "review", label: t("harness.work.progressTimeline.filterReview") },
                ]}
              />

              {dayGroups.length > 0 && (
                <button
                  type="button"
                  onClick={toggleAllDays}
                  className="inline-flex h-7 items-center gap-1 rounded-lg border border-zinc-200/85 bg-white px-2 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                >
                  {allExpanded ? (
                    <ChevronsDownUp className="h-3.5 w-3.5" />
                  ) : (
                    <ChevronsUpDown className="h-3.5 w-3.5" />
                  )}
                  <span>
                    {allExpanded
                      ? t("harness.work.progressTimeline.collapseAll")
                      : t("harness.work.progressTimeline.expandAll")}
                  </span>
                </button>
              )}
            </div>
          </div>

          {/* Segment Legend + Optional Active Work Scope Chip */}
          <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2 border-t border-zinc-100 pt-2.5 text-[11px] text-zinc-500 dark:border-zinc-800/80 dark:text-zinc-400">
            <div className="flex flex-wrap items-center gap-x-3.5 gap-y-1">
              <span className="inline-flex items-center gap-1.5">
                <span className="h-2 w-2 rounded-full bg-emerald-500" />
                {t("harness.work.progressTimeline.legendDone", { count: summaryStats.done })}
              </span>
              {summaryStats.inReview > 0 && (
                <span className="inline-flex items-center gap-1.5">
                  <span className="h-2 w-2 rounded-full bg-amber-400" />
                  {t("harness.work.progressTimeline.legendReview", { count: summaryStats.inReview })}
                </span>
              )}
              {summaryStats.active > 0 && (
                <span className="inline-flex items-center gap-1.5">
                  <span className="h-2 w-2 rounded-full bg-blue-500" />
                  {t("harness.work.progressTimeline.legendActive", { count: summaryStats.active })}
                </span>
              )}
              {summaryStats.planned > 0 && (
                <span className="inline-flex items-center gap-1.5">
                  <span className="h-2 w-2 rounded-full bg-zinc-300 dark:bg-zinc-600" />
                  {t("harness.work.progressTimeline.legendPlanned", { count: summaryStats.planned })}
                </span>
              )}
              {summaryStats.cancelled > 0 && (
                <span className="inline-flex items-center gap-1.5 opacity-70">
                  <span className="h-2 w-2 rounded-full bg-zinc-200 dark:bg-zinc-700" />
                  {t("harness.work.progressTimeline.legendCancelled", { count: summaryStats.cancelled })}
                </span>
              )}
            </div>

            {activeWork && (
              <div className="inline-flex items-center gap-1.5 rounded-full border border-blue-200/90 bg-blue-50/80 px-2.5 py-0.5 text-[11px] font-medium text-blue-700 dark:border-blue-800/80 dark:bg-blue-500/16 dark:text-blue-300">
                <Layers className="h-3 w-3 shrink-0" />
                <span className="max-w-[260px] truncate">
                  {t("harness.work.progressTimeline.workScope", { title: activeWork.title })}
                </span>
                <button
                  type="button"
                  onClick={onClearWorkFilter}
                  title={t("harness.work.progressTimeline.clearScope")}
                  className="ml-0.5 rounded-full p-0.5 hover:bg-blue-200/70 dark:hover:bg-blue-900 cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              </div>
            )}
          </div>
        </div>

        {/* Day-Grouped Collapsible Task Transition Digest */}
        {dayGroups.length === 0 ? (
          <div className="flex flex-col items-center justify-center rounded-2xl border border-zinc-200/85 bg-white px-6 py-14 text-center dark:border-zinc-800/80 dark:bg-[#161619]">
            <CalendarClock className="mb-2.5 h-7 w-7 text-zinc-300 dark:text-zinc-600" />
            <div className="text-[13.5px] font-medium text-zinc-700 dark:text-zinc-200">
              {t("harness.work.progressTimeline.emptyTitle")}
            </div>
            <p className="mt-1 max-w-md text-[12px] text-zinc-400">
              {t("harness.work.progressTimeline.emptyDesc")}
            </p>
          </div>
        ) : (
          <div className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-[#161619]">
            <div className="divide-y divide-zinc-100 dark:divide-zinc-800/80">
              {dayGroups.map((group, idx) => {
                const collapsed = isDayCollapsed(group.dayKey, idx)
                return (
                  <div key={group.dayKey}>
                    {/* Day Section Header */}
                    <button
                      type="button"
                      onClick={() =>
                        setCollapsedDays((prev) => ({ ...prev, [group.dayKey]: !collapsed }))
                      }
                      className="flex w-full items-center justify-between gap-3 px-5 py-3 text-left transition-colors hover:bg-zinc-50/90 dark:hover:bg-zinc-900/50 cursor-pointer"
                    >
                      <div className="flex min-w-0 items-center gap-3">
                        <span className="w-12 shrink-0 font-mono text-[12.5px] font-semibold text-zinc-900 dark:text-zinc-100">
                          {formatTimelineDayHeading(group.dayKey, t)}
                        </span>
                        <span className="truncate text-[12.5px] font-medium text-zinc-600 dark:text-zinc-300">
                          {formatDayStats(group)}
                        </span>
                      </div>
                      <span className="inline-flex shrink-0 items-center gap-1 text-[11.5px] text-zinc-400">
                        <span>
                          {collapsed
                            ? t("harness.work.progressTimeline.expandDay")
                            : t("harness.work.progressTimeline.collapseDay")}
                        </span>
                        {collapsed ? (
                          <ChevronRight className="h-3.5 w-3.5" />
                        ) : (
                          <ChevronDown className="h-3.5 w-3.5" />
                        )}
                      </span>
                    </button>

                    {/* Task Transition Rows */}
                    {!collapsed && (
                      <div className="border-t border-zinc-100/90 bg-[#FCFCFD] px-5 py-1.5 dark:border-zinc-800/60 dark:bg-[#0C0C0E]/60">
                        <div className="divide-y divide-zinc-100/80 dark:divide-zinc-800/50">
                          {group.rows.map((row) => (
                            <div
                              key={`${group.dayKey}:${row.taskId}`}
                              className="group grid grid-cols-[44px_minmax(0,1fr)] items-center gap-x-3 gap-y-1.5 py-2 md:grid-cols-[44px_minmax(0,1.25fr)_minmax(260px,1fr)]"
                            >
                              {/* Left: First Activity Clock */}
                              <span className="font-mono text-[11.5px] text-zinc-400">
                                {formatTimelineClockHHmm(row.firstTs)}
                              </span>

                              {/* Middle: Clickable Task Title */}
                              <button
                                type="button"
                                onClick={() => row.knownTask && onOpenTask(row.taskId)}
                                disabled={!row.knownTask}
                                title={row.knownTask ? `${row.title} (${row.taskId})` : row.taskId}
                                className={cn(
                                  "min-w-0 truncate text-left text-[12.5px] transition-colors",
                                  row.knownTask
                                    ? "font-medium text-zinc-800 hover:text-blue-600 dark:text-zinc-200 dark:hover:text-blue-400 cursor-pointer"
                                    : "font-mono text-zinc-500 cursor-default",
                                )}
                              >
                                {row.title}
                              </button>

                              {/* Right Column: Left-Aligned Connected State Transition Chain */}
                              <ProgressStepChain
                                steps={row.steps}
                                className="col-start-2 md:col-start-auto"
                              />
                            </div>
                          ))}
                        </div>
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          </div>
        )}
      </div>
    </div>
  )
}
