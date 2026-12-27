import {
  Activity, AlertCircle, BookOpen, CalendarClock, CheckCircle2, GitBranch, Layers,
  ListTodo, Loader2, MessageSquare, Moon, Pin, Send, ShieldCheck,
} from "lucide-react"
import { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import { EmptyState, KvGrid, PageShell, SectionCard, StatusPill } from "./controlPlanePrimitives"
import {
  buildProgressDayGroups, formatDayRollupSummary, formatTimelineClockHHmm,
  formatTimelineDayHeading, MultiSegmentProgressBar, ProgressStepChain,
} from "./HarnessProgressTimeline"
import { formatShortId, type HarnessSubViewContext, statusMeta } from "./harnessShared"

const ROW_BTN = "flex w-full cursor-pointer items-center justify-between gap-3 px-5 py-3 text-left text-[12px] transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"

export function HarnessOverviewTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, runAction, busyAction, client, onNavigate, onSwitchToHarnessChat } = ctx
  const tasks = overview?.tasks ?? []
  const works = overview?.works ?? []
  const todos = overview?.todos ?? []
  const runtimes = overview?.runtimes ?? []
  const activities = overview?.agents?.activities ?? []
  const escalations = (overview?.escalations ?? []).filter((e) => e.status === "OPEN")
  const proposedDecisions = (overview?.decisions ?? []).filter((d) => d.status === "PROPOSED")
  const inReviewTasks = tasks.filter((item) => item.status === "IN_REVIEW")
  const activeTasks = useMemo(
    () =>
      tasks
        .filter((item) => item.status === "ACTIVE" || item.status === "BLOCKED")
        .sort((a, b) => {
          const score = (s: string, p?: boolean) => (s === "BLOCKED" ? 0 : 1) * 10 + (p ? 0 : 1)
          return score(a.status, a.pinned) - score(b.status, b.pinned)
        }),
    [tasks],
  )
  const runningActivities = activities.filter((a) => a.status === "running")
  const openTodos = todos.filter((item) => item.status !== "PROMOTED" && item.status !== "DONE")
  const readyRuntimes = runtimes.filter((r) => r.health === "ready" || r.health === "online").length
  const doneCount = overview?.stats?.doneTasks ?? tasks.filter((item) => item.status === "DONE").length
  const recentProgressDays = useMemo(() => buildProgressDayGroups({ events: overview?.events ?? [], tasks }).slice(0, 3), [overview?.events, tasks])
  const attentionTotal = escalations.length + proposedDecisions.length + inReviewTasks.length

  const ambient = overview?.ambient
  const sys1 = ambient?.systemOne
  const dream = ambient?.dream
  const brief = dream?.morningBrief
  const proposals = (dream?.proposals ?? []).filter((p) => p.status === "PROPOSED")
  const readyWorktrees = brief?.readyWorktrees ?? []

  return (
    <PageShell maxWidth="6xl">
      <KvGrid
        items={[
          {
            key: "attention", label: t("harness.overview.pendingAttention"), value: attentionTotal,
            hint: t("harness.overview.pendingHint", { esc: escalations.length, dec: proposedDecisions.length, rev: inReviewTasks.length }),
            tone: attentionTotal > 0 ? "text-amber-600 dark:text-amber-400" : "text-emerald-600 dark:text-emerald-400",
            onClick: () => onNavigate("approvals"),
          },
          {
            key: "active", label: t("harness.overview.activeWork"), value: runningActivities.length + activeTasks.length,
            hint: t("harness.overview.activeHint", { sessions: runningActivities.length, tasks: activeTasks.length }),
            tone: "text-blue-600 dark:text-blue-400",
            onClick: () => onNavigate("live"),
          },
          {
            key: "tasks", label: t("harness.overview.totalTasks"), value: `${doneCount}/${tasks.length}`,
            hint: t("harness.overview.totalTasksHint", { works: works.length, done: `${doneCount}/${tasks.length}` }),
            tone: "text-emerald-600 dark:text-emerald-400",
            onClick: () => onNavigate("work", { workSubTab: "progress" }),
          },
          {
            key: "runtimes", label: t("harness.overview.runtimeInstances"), value: runtimes.length,
            hint: t("harness.overview.runtimeHint", { ready: readyRuntimes, agents: overview?.agentBlueprints?.length ?? 0, squads: overview?.squadRuns?.length ?? 0 }),
            onClick: () => onNavigate("providers"),
          },
        ]}
      />

      <SectionCard
        padded
        title={t("harness.overview.morningBriefTitle")}
        icon={<BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
        badge={
          sys1 && (
            <StatusPill mono variant="outline">
              {sys1.backendUsed === "typesafe-systemone" ? `SystemOne (${sys1.model || "jev-latest"})` : sys1.backendUsed === "llm-fallback" ? "SystemOne LLM Fallback" : "SystemOne Rule Sentinel"}
              {sys1.totalTicks > 0 ? ` ${sys1.totalTicks} ticks` : ""}
            </StatusPill>
          )
        }
        actions={
          <>
            <Button size="sm" variant="outline" disabled={busyAction === "ov-run-dream"} onClick={() => void runAction("ov-run-dream", async () => { await client.runDreamNow() }, t("harness.overview.morningBriefDreamDone"))}>
              {busyAction === "ov-run-dream" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Moon className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
              <span>{t("harness.overview.morningBriefRunDream")}</span>
            </Button>
            <Button size="sm" variant="outline" disabled={busyAction === "ov-send-brief"} onClick={() => void runAction("ov-send-brief", async () => { await client.sendMorningBriefNow() }, t("harness.overview.morningBriefSent"))}>
              <Send className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
              <span>{t("harness.overview.morningBriefPush")}</span>
            </Button>
          </>
        }
        bodyClassName="space-y-3 py-3.5 text-[12px]"
      >
        <div className="flex flex-wrap items-center gap-2.5 text-[var(--ai4j-text-secondary)]">
          <span className="inline-flex items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1 font-mono text-[12px]">
            {t("harness.overview.morningBriefFacts")}: <strong className="text-[var(--ai4j-text-primary)]">{brief?.activeFactsCount ?? overview?.facts?.length ?? 0}</strong>
          </span>
          <span className="inline-flex items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1 font-mono text-[12px]">
            {t("harness.overview.morningBriefQuarantined")}: <strong className="text-[var(--ai4j-text-primary)]">{dream?.quarantinedCount ?? 0}</strong>
          </span>
          {readyWorktrees.length > 0 && (
            <span className="inline-flex items-center gap-1.5 rounded-lg bg-emerald-500/10 px-2.5 py-1 font-mono text-[12px] text-emerald-700 dark:text-emerald-300">
              <GitBranch className="h-3 w-3" />
              <span>{t("harness.overview.morningBriefWorktrees")}: {readyWorktrees.join(", ")}</span>
            </span>
          )}
          {dream?.lastDreamAtEpochMs ? <span className="ml-auto font-mono text-[12px] text-[var(--ai4j-text-dim)]">Dream {formatRelativeTime(dream.lastDreamAtEpochMs)}</span> : null}
        </div>
        {proposals.length === 0 ? (
          <div className="text-[12px] text-[var(--ai4j-text-dim)]">{t("harness.overview.morningBriefNoProposals")}</div>
        ) : (
          <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-xl border border-[var(--ai4j-border-default)]">
            {proposals.slice(0, 4).map((p) => (
              <div key={p.proposalId} className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2.5">
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2">
                    <Badge variant={p.tier === "L1_HARNESS_RULE" ? "amber" : "violet"}>{p.tier === "L1_HARNESS_RULE" ? "L1 Rule" : "L2 Skill"}</Badge>
                    <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{p.title}</span>
                  </div>
                  {p.rationale && <div className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-dim)]">{p.rationale}</div>}
                </div>
                <div className="flex shrink-0 items-center gap-1.5">
                  <Button size="sm" variant="outline" disabled={busyAction === `adopt-${p.proposalId}`} onClick={() => void runAction(`adopt-${p.proposalId}`, async () => { await client.adoptDreamProposal(p.proposalId) }, t("harness.overview.morningBriefAdopted"))}>
                    {t("harness.overview.morningBriefAdopt")}
                  </Button>
                  <Button size="sm" variant="ghost" disabled={busyAction === `dismiss-${p.proposalId}`} onClick={() => void runAction(`dismiss-${p.proposalId}`, async () => { await client.dismissDreamProposal(p.proposalId) }, t("harness.overview.morningBriefDismissed"))}>
                    {t("harness.overview.morningBriefDismiss")}
                  </Button>
                </div>
              </div>
            ))}
          </div>
        )}
      </SectionCard>

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        <SectionCard divide className="flex min-h-[210px] flex-col" title={t("harness.overview.currentExecution")} icon={<Activity className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} headerLink={{ label: t("harness.overview.openCanvas"), onClick: () => onNavigate("live") }}>
          {runningActivities.length === 0 && activeTasks.length === 0 ? (
            <EmptyState compact title={t("harness.overview.noActiveWork")} action={<Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat()}><MessageSquare className="h-3.5 w-3.5" /><span>{t("harness.overview.startGoalInChat")}</span></Button>} />
          ) : (
            <>
              {runningActivities.slice(0, 4).map((act) => (
                <button key={act.id} type="button" onClick={() => onNavigate("live")} className={ROW_BTN}>
                  <div className="flex min-w-0 items-center gap-2">
                    <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                    <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{act.label}</span>
                    <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">{act.runtimeType || "ai4j-sdk"}</span>
                  </div>
                  <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                    {act.steps?.length ? t("harness.overview.stepsCount", { count: act.steps.length }) : t("common.running")}
                    {act.durationMs ? ` ${formatDuration(act.durationMs)}` : ""}
                  </span>
                </button>
              ))}
              {activeTasks.slice(0, 5).map((item) => (
                <button key={item.taskId} type="button" onClick={() => onNavigate("work", { taskId: item.taskId })} className={ROW_BTN}>
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center gap-1.5 truncate font-medium text-[var(--ai4j-text-primary)]">
                      {item.pinned && <Pin className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />}
                      <span className="truncate">{item.title}</span>
                    </div>
                    <div className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-dim)]" title={item.goal || item.taskId}>{item.blockedReason || item.goal || formatShortId(item.taskId)}</div>
                  </div>
                  <Badge variant={statusMeta(item.status).variant}>{statusMeta(item.status).label}</Badge>
                </button>
              ))}
            </>
          )}
        </SectionCard>

        <SectionCard divide className="flex min-h-[210px] flex-col" title={t("harness.overview.pendingReview")} icon={<ShieldCheck className={cn("h-3.5 w-3.5", attentionTotal > 0 ? "text-amber-500" : "text-emerald-500")} />} badge={attentionTotal > 0 ? <Badge variant="amber">{attentionTotal}</Badge> : undefined} headerLink={{ label: t("harness.overview.allPending"), onClick: () => onNavigate("approvals") }}>
          {attentionTotal === 0 ? (
            <EmptyState compact icon={<CheckCircle2 className="h-5 w-5 text-emerald-500" />} title={t("harness.overview.noPending")} description={t("harness.overview.noPendingHint")} />
          ) : (
            <>
              {escalations.slice(0, 3).map((e) => (
                <button key={e.escalationId} type="button" onClick={() => onNavigate("approvals")} className={cn(ROW_BTN, "hover:bg-amber-500/10")}>
                  <span className="inline-flex min-w-0 items-center gap-2"><AlertCircle className="h-3.5 w-3.5 shrink-0 text-amber-500" /><span className="truncate font-medium text-[var(--ai4j-text-primary)]">{e.question}</span></span>
                  <Badge variant="amber">{t("harness.overview.badgeReply")}</Badge>
                </button>
              ))}
              {proposedDecisions.slice(0, 3).map((d) => (
                <button key={d.decisionId} type="button" onClick={() => onNavigate("approvals")} className={cn(ROW_BTN, "hover:bg-amber-500/10")}>
                  <div className="min-w-0 flex-1">
                    <div className="truncate font-medium text-[var(--ai4j-text-primary)]">{d.question}</div>
                    {d.chosenOption && <div className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-dim)]">{t("harness.overview.suggestedOption")}{d.chosenOption}</div>}
                  </div>
                  <Badge variant="amber">{t("harness.overview.badgeReview")}</Badge>
                </button>
              ))}
              {inReviewTasks.slice(0, 4).map((item) => (
                <button key={item.taskId} type="button" onClick={() => onNavigate("work", { taskId: item.taskId })} className={ROW_BTN}>
                  <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{item.title}</span>
                  <Badge variant="amber">{t("harness.overview.badgeAccept")}</Badge>
                </button>
              ))}
            </>
          )}
        </SectionCard>

        <SectionCard divide className="flex min-h-[210px] flex-col" title={t("harness.overview.workflows")} count={works.length} icon={<Layers className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} headerLink={{ label: t("harness.overview.allWorks"), onClick: () => onNavigate("work", { workSubTab: "works" }) }}>
          {works.length === 0 ? <EmptyState compact title={t("harness.overview.noWorks")} /> : works.slice(0, 5).map((w) => {
            const prog = overview?.workProgress?.[w.workId]
            const done = prog?.doneTasks ?? 0
            const total = prog?.totalTasks ?? w.taskIds?.length ?? 0
            return (
              <button key={w.workId} type="button" onClick={() => onNavigate("work", { workSubTab: "works" })} className="block w-full cursor-pointer space-y-1.5 px-5 py-3.5 text-left text-[12px] hover:bg-[var(--ai4j-alpha-subtle)]">
                <div className="flex items-center justify-between gap-2">
                  <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{w.title}</span>
                  <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{done}/{total}{prog?.lastActivityAtEpochMs ? ` ${formatRelativeTime(prog.lastActivityAtEpochMs)}` : ""}</span>
                </div>
                <MultiSegmentProgressBar total={total} done={done} inReview={prog?.pendingTasks ?? 0} active={prog?.executingTasks ?? 0} blocked={prog?.blockedTasks ?? 0} className="h-1.5" />
              </button>
            )
          })}
        </SectionCard>

        <SectionCard divide className="flex min-h-[210px] flex-col" title={t("harness.overview.todos")} count={openTodos.length} icon={<ListTodo className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} headerLink={{ label: t("harness.overview.allTodos"), onClick: () => onNavigate("work", { workSubTab: "todos" }) }}>
          {openTodos.length === 0 ? <EmptyState compact title={t("harness.overview.noTodos")} /> : openTodos.slice(0, 5).map((td) => (
            <div key={td.todoId} className="flex items-center justify-between gap-3 px-5 py-3 text-[12px]">
              <div className="min-w-0 flex-1">
                <div className="truncate font-medium text-[var(--ai4j-text-primary)]">{td.title}</div>
                {td.notes && <div className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-dim)]">{td.notes}</div>}
              </div>
              <Button size="sm" variant="outline" disabled={busyAction === `promote-${td.todoId}`} onClick={() => void runAction(`promote-${td.todoId}`, async () => { await client.promoteHarnessTodo(td.todoId) }, t("harness.overview.convertedToast"))}>
                {t("harness.overview.convertToTask")}
              </Button>
            </div>
          ))}
        </SectionCard>
      </div>

      {recentProgressDays.length > 0 && (
        <SectionCard divide title={t("harness.overview.recentProgress")} icon={<CalendarClock className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} headerLink={{ label: t("harness.overview.allProgress"), onClick: () => onNavigate("work", { workSubTab: "progress" }) }}>
          {recentProgressDays.map((day) => (
            <div key={day.dayKey} className="px-5 py-3">
              <div className="mb-1.5 flex items-center justify-between gap-2 text-[12px]">
                <div className="flex items-center gap-2.5">
                  <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">{formatTimelineDayHeading(day.dayKey, t)}</span>
                  <span className="text-[var(--ai4j-text-muted)]">{formatDayRollupSummary(day, t)}</span>
                </div>
                <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">{day.rows.length}</span>
              </div>
              <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                {day.rows.slice(0, 4).map((row) => (
                  <div key={`${day.dayKey}-${row.taskId}`} className="grid grid-cols-[44px_minmax(0,1fr)] items-center gap-x-3 gap-y-1.5 py-2 text-[12px] md:grid-cols-[44px_minmax(0,1.25fr)_minmax(260px,1fr)]">
                    <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">{formatTimelineClockHHmm(row.firstTs)}</span>
                    <button type="button" disabled={!row.knownTask} title={row.knownTask ? `${row.title} (${row.taskId})` : row.taskId} onClick={() => row.knownTask && onNavigate("work", { workSubTab: "list", taskId: row.taskId })} className={cn("min-w-0 truncate text-left text-[12px] transition-colors", row.knownTask ? "cursor-pointer font-medium text-[var(--ai4j-text-primary)] hover:text-[var(--ai4j-accent)]" : "cursor-default font-mono text-[var(--ai4j-text-dim)]")}>
                      {row.title}
                    </button>
                    <ProgressStepChain steps={row.steps} className="col-start-2 md:col-start-auto" />
                  </div>
                ))}
              </div>
            </div>
          ))}
        </SectionCard>
      )}
    </PageShell>
  )
}
