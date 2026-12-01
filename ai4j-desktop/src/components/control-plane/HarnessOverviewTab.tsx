import {
  Activity,
  AlertCircle,
  ArrowRight,
  CalendarClock,
  CheckCircle2,
  GitBranch,
  Layers,
  ListTodo,
  Loader2,
  MessageSquare,
  Moon,
  Send,
  ShieldCheck,
  Sparkles,
} from "lucide-react"
import { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import {
  buildProgressDayGroups,
  formatDayRollupSummary,
  formatTimelineClockHHmm,
  formatTimelineDayHeading,
  MultiSegmentProgressBar,
  ProgressStepChain,
} from "./HarnessProgressTimeline"
import { formatShortId, type HarnessSubViewContext, statusMeta } from "./harnessShared"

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
          const score = (s: string, p?: boolean) =>
            (s === "BLOCKED" ? 0 : 1) * 10 + (p ? 0 : 1)
          return score(a.status, a.pinned) - score(b.status, b.pinned)
        }),
    [tasks],
  )
  const runningActivities = activities.filter((a) => a.status === "running")
  const openTodos = todos.filter((item) => item.status !== "PROMOTED" && item.status !== "DONE")
  const readyRuntimes = runtimes.filter((r) => r.health === "ready" || r.health === "online").length
  const doneCount = overview?.stats.doneTasks ?? tasks.filter((item) => item.status === "DONE").length

  const recentProgressDays = useMemo(
    () => buildProgressDayGroups({ events: overview?.events ?? [], tasks }).slice(0, 3),
    [overview?.events, tasks],
  )

  const attentionTotal = escalations.length + proposedDecisions.length + inReviewTasks.length

  return (
    <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
      <div className="mx-auto max-w-6xl space-y-5">
        {/* Compact Telemetry Strip */}
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[
            {
              label: t("harness.overview.pendingAttention"),
              value: attentionTotal,
              hint: t("harness.overview.pendingHint", {
                esc: escalations.length,
                dec: proposedDecisions.length,
                rev: inReviewTasks.length,
              }),
              tone:
                attentionTotal > 0
                  ? "text-amber-600 dark:text-amber-400"
                  : "text-emerald-600 dark:text-emerald-400",
              onClick: () => onNavigate("approvals"),
            },
            {
              label: t("harness.overview.activeWork"),
              value: runningActivities.length + activeTasks.length,
              hint: t("harness.overview.activeHint", {
                sessions: runningActivities.length,
                tasks: activeTasks.length,
              }),
              tone: "text-blue-600 dark:text-blue-400",
              onClick: () => onNavigate("live"),
            },
            {
              label: t("harness.overview.totalTasks"),
              value: tasks.length > 0 ? `${Math.round((doneCount / tasks.length) * 100)}%` : "0%",
              hint: t("harness.overview.totalTasksHint", {
                works: works.length,
                done: `${doneCount}/${tasks.length}`,
              }),
              tone: "text-emerald-600 dark:text-emerald-400",
              onClick: () => onNavigate("work", { workSubTab: "progress" }),
            },
            {
              label: t("harness.overview.runtimeInstances"),
              value: runtimes.length,
              hint: t("harness.overview.runtimeHint", {
                ready: readyRuntimes,
                agents: overview?.agentBlueprints?.length ?? 0,
                squads: overview?.squadRuns?.length ?? 0,
              }),
              tone: "text-zinc-900 dark:text-zinc-100",
              onClick: () => onNavigate("providers"),
            },
          ].map((stat) => (
            <button
              key={stat.label}
              type="button"
              onClick={stat.onClick}
              className="group rounded-2xl border border-zinc-200/85 bg-white px-4 py-3.5 text-left shadow-[0_1px_2px_rgba(15,23,42,0.02)] transition-all hover:border-zinc-300 active:scale-[0.99] dark:border-zinc-800/80 dark:bg-zinc-900/75 dark:hover:border-zinc-700 cursor-pointer"
            >
              <div className="flex items-center justify-between text-[11.5px] text-zinc-500 dark:text-zinc-400">
                <span>{stat.label}</span>
                <ArrowRight className="h-3 w-3 opacity-0 transition-opacity group-hover:opacity-100" />
              </div>
              <div className={cn("mt-1 font-mono text-[22px] font-semibold tracking-tight", stat.tone)}>
                {stat.value}
              </div>
              <div className="mt-0.5 truncate text-[11px] text-zinc-400">{stat.hint}</div>
            </button>
          ))}
        </div>

        {/* 4-Quadrant Overview */}
        {(() => {
          const ambient = overview?.ambient
          const sys1 = ambient?.systemOne
          const dream = ambient?.dream
          const brief = dream?.morningBrief
          const proposals = (dream?.proposals ?? []).filter((p) => p.status === "PROPOSED")
          const readyWorktrees = brief?.readyWorktrees ?? []
          const filterPct = sys1?.filterRatio != null ? Math.round(sys1.filterRatio * 100) : 0
          return (
            <section className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-zinc-100 px-5 py-3 dark:border-zinc-800/80">
                <div className="flex flex-wrap items-center gap-2 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                  <Sparkles className="h-3.5 w-3.5 text-blue-500" />
                  <span>{t("harness.overview.morningBriefTitle")}</span>
                  {sys1 && (
                    <Badge variant="outline" className="font-mono text-[10.5px]">
                      {sys1.backendUsed === "typesafe-systemone"
                        ? `SystemOne (${sys1.model || "jev-latest"})`
                        : sys1.backendUsed === "llm-fallback"
                          ? "SystemOne · LLM Fallback"
                          : "SystemOne · Rule Sentinel"}
                      {sys1.totalTicks > 0 ? ` · ${filterPct}% filtered` : ""}
                    </Badge>
                  )}
                </div>
                <div className="flex shrink-0 items-center gap-2">
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={busyAction === "ov-run-dream"}
                    onClick={() =>
                      void runAction(
                        "ov-run-dream",
                        async () => {
                          await client.runDreamNow()
                        },
                        t("harness.overview.morningBriefDreamDone"),
                      )
                    }
                  >
                    {busyAction === "ov-run-dream" ? (
                      <Loader2 className="h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <Moon className="h-3.5 w-3.5 text-violet-500" />
                    )}
                    <span>{t("harness.overview.morningBriefRunDream")}</span>
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={busyAction === "ov-send-brief"}
                    onClick={() =>
                      void runAction(
                        "ov-send-brief",
                        async () => {
                          await client.sendMorningBriefNow()
                        },
                        t("harness.overview.morningBriefSent"),
                      )
                    }
                  >
                    <Send className="h-3.5 w-3.5 text-blue-500" />
                    <span>{t("harness.overview.morningBriefPush")}</span>
                  </Button>
                </div>
              </div>

              <div className="space-y-3 px-5 py-3.5 text-[12px]">
                <div className="flex flex-wrap items-center gap-2.5 text-zinc-600 dark:text-zinc-300">
                  <span className="inline-flex items-center gap-1.5 rounded-lg bg-[#FAFAFB] px-2.5 py-1 font-mono text-[11px] dark:bg-white/[0.05]">
                    {t("harness.overview.morningBriefFacts")}:{" "}
                    <strong className="text-zinc-900 dark:text-zinc-100">
                      {brief?.activeFactsCount ?? overview?.facts?.length ?? 0}
                    </strong>
                  </span>
                  <span className="inline-flex items-center gap-1.5 rounded-lg bg-[#FAFAFB] px-2.5 py-1 font-mono text-[11px] dark:bg-white/[0.05]">
                    {t("harness.overview.morningBriefQuarantined")}:{" "}
                    <strong className="text-zinc-900 dark:text-zinc-100">
                      {dream?.quarantinedCount ?? 0}
                    </strong>
                  </span>
                  {readyWorktrees.length > 0 && (
                    <span className="inline-flex items-center gap-1.5 rounded-lg bg-emerald-50/70 px-2.5 py-1 font-mono text-[11px] text-emerald-700 dark:bg-emerald-500/12 dark:text-emerald-300">
                      <GitBranch className="h-3 w-3" />
                      <span>
                        {t("harness.overview.morningBriefWorktrees")}: {readyWorktrees.join(", ")}
                      </span>
                    </span>
                  )}
                  {dream?.lastDreamAtEpochMs ? (
                    <span className="ml-auto font-mono text-[11px] text-zinc-400">
                      Dream {formatRelativeTime(dream.lastDreamAtEpochMs)}
                    </span>
                  ) : null}
                </div>

                {proposals.length === 0 ? (
                  <div className="text-[11.5px] text-zinc-400">
                    {t("harness.overview.morningBriefNoProposals")}
                  </div>
                ) : (
                  <div className="divide-y divide-zinc-100 rounded-xl border border-zinc-200/75 dark:divide-zinc-800/70 dark:border-zinc-800">
                    {proposals.slice(0, 4).map((p) => (
                      <div
                        key={p.proposalId}
                        className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2.5"
                      >
                        <div className="min-w-0 flex-1">
                          <div className="flex items-center gap-2">
                            <Badge variant={p.tier === "L1_HARNESS_RULE" ? "amber" : "violet"}>
                              {p.tier === "L1_HARNESS_RULE" ? "L1 Rule" : "L2 Skill"}
                            </Badge>
                            <span className="truncate font-medium text-zinc-900 dark:text-zinc-100">
                              {p.title}
                            </span>
                          </div>
                          {p.rationale && (
                            <div className="mt-0.5 truncate text-[11px] text-zinc-400">
                              {p.rationale}
                            </div>
                          )}
                        </div>
                        <div className="flex shrink-0 items-center gap-1.5">
                          <Button
                            size="sm"
                            variant="outline"
                            disabled={busyAction === `adopt-${p.proposalId}`}
                            onClick={() =>
                              void runAction(
                                `adopt-${p.proposalId}`,
                                async () => {
                                  await client.adoptDreamProposal(p.proposalId)
                                },
                                t("harness.overview.morningBriefAdopted"),
                              )
                            }
                          >
                            {t("harness.overview.morningBriefAdopt")}
                          </Button>
                          <Button
                            size="sm"
                            variant="ghost"
                            disabled={busyAction === `dismiss-${p.proposalId}`}
                            onClick={() =>
                              void runAction(
                                `dismiss-${p.proposalId}`,
                                async () => {
                                  await client.dismissDreamProposal(p.proposalId)
                                },
                                t("harness.overview.morningBriefDismissed"),
                              )
                            }
                          >
                            {t("harness.overview.morningBriefDismiss")}
                          </Button>
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </section>
          )
        })()}

        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          {/* Quadrant 1: Active Execution */}
          <section className="flex min-h-[210px] flex-col overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3 dark:border-zinc-800/80">
              <div className="flex items-center gap-2 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                <Activity className="h-3.5 w-3.5 text-blue-500" />
                <span>{t("harness.overview.currentExecution")}</span>
              </div>
              <button
                type="button"
                onClick={() => onNavigate("live")}
                className="inline-flex items-center gap-1 text-[11.5px] text-zinc-400 hover:text-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <span>{t("harness.overview.openCanvas")}</span>
                <ArrowRight className="h-3 w-3" />
              </button>
            </div>
            <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
              {runningActivities.length === 0 && activeTasks.length === 0 ? (
                <div className="flex flex-col items-center justify-center px-5 py-8 text-center">
                  <div className="text-[12.5px] text-zinc-400">{t("harness.overview.noActiveWork")}</div>
                  <Button
                    size="sm"
                    variant="outline"
                    className="mt-3"
                    onClick={() => onSwitchToHarnessChat()}
                  >
                    <MessageSquare className="h-3.5 w-3.5" />
                    <span>{t("harness.overview.startGoalInChat")}</span>
                  </Button>
                </div>
              ) : (
                <>
                  {runningActivities.slice(0, 4).map((act) => (
                    <button
                      key={act.id}
                      type="button"
                      onClick={() => onNavigate("live")}
                      className="flex w-full items-center justify-between gap-3 px-5 py-3 text-left text-[12.5px] transition-colors hover:bg-zinc-50/80 dark:hover:bg-zinc-800/40 cursor-pointer"
                    >
                      <div className="flex min-w-0 items-center gap-2">
                        <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                        <span className="truncate font-medium text-zinc-900 dark:text-zinc-100">
                          {act.label}
                        </span>
                        <span className="shrink-0 rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10px] text-zinc-500 dark:bg-zinc-800">
                          {act.runtimeType || "ai4j-sdk"}
                        </span>
                      </div>
                      <span className="shrink-0 font-mono text-[11px] text-zinc-400">
                        {act.steps?.length
                          ? t("harness.overview.stepsCount", { count: act.steps.length })
                          : t("common.running")}
                        {act.durationMs ? ` · ${formatDuration(act.durationMs)}` : ""}
                      </span>
                    </button>
                  ))}
                  {activeTasks.slice(0, 5).map((item) => (
                    <button
                      key={item.taskId}
                      type="button"
                      onClick={() => onNavigate("work", { taskId: item.taskId })}
                      className="flex w-full items-center justify-between gap-3 px-5 py-3 text-left text-[12.5px] transition-colors hover:bg-zinc-50/80 dark:hover:bg-zinc-800/40 cursor-pointer"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="truncate font-medium text-zinc-900 dark:text-zinc-100">
                          {item.pinned ? "📌 " : ""}
                          {item.title}
                        </div>
                        <div className="mt-0.5 truncate text-[11px] text-zinc-400" title={item.goal || item.taskId}>
                          {item.blockedReason || item.goal || formatShortId(item.taskId)}
                        </div>
                      </div>
                      <Badge variant={statusMeta(item.status).variant}>{statusMeta(item.status).label}</Badge>
                    </button>
                  ))}
                </>
              )}
            </div>
          </section>

          {/* Quadrant 2: Pending Approvals */}
          <section className="flex min-h-[210px] flex-col overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3 dark:border-zinc-800/80">
              <div className="flex items-center gap-2 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                <ShieldCheck
                  className={cn("h-3.5 w-3.5", attentionTotal > 0 ? "text-amber-500" : "text-emerald-500")}
                />
                <span>{t("harness.overview.pendingReview")}</span>
                {attentionTotal > 0 && <Badge variant="amber">{attentionTotal}</Badge>}
              </div>
              <button
                type="button"
                onClick={() => onNavigate("approvals")}
                className="inline-flex items-center gap-1 text-[11.5px] text-zinc-400 hover:text-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <span>{t("harness.overview.allPending")}</span>
                <ArrowRight className="h-3 w-3" />
              </button>
            </div>
            <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
              {attentionTotal === 0 ? (
                <div className="flex flex-col items-center justify-center px-5 py-9 text-center">
                  <CheckCircle2 className="h-5 w-5 text-emerald-500" />
                  <div className="mt-2 text-[12.5px] font-medium text-zinc-700 dark:text-zinc-200">
                    {t("harness.overview.noPending")}
                  </div>
                  <div className="mt-1 text-[11.5px] text-zinc-400">
                    {t("harness.overview.noPendingHint")}
                  </div>
                </div>
              ) : (
                <>
                  {escalations.slice(0, 3).map((e) => (
                    <button
                      key={e.escalationId}
                      type="button"
                      onClick={() => onNavigate("approvals")}
                      className="flex w-full items-center justify-between gap-3 px-5 py-3 text-left text-[12.5px] hover:bg-amber-50/40 dark:hover:bg-amber-500/12 cursor-pointer"
                    >
                      <span className="inline-flex min-w-0 items-center gap-2">
                        <AlertCircle className="h-3.5 w-3.5 shrink-0 text-amber-500" />
                        <span className="truncate font-medium text-zinc-900 dark:text-zinc-100">{e.question}</span>
                      </span>
                      <Badge variant="amber">{t("harness.overview.badgeReply")}</Badge>
                    </button>
                  ))}
                  {proposedDecisions.slice(0, 3).map((d) => (
                    <button
                      key={d.decisionId}
                      type="button"
                      onClick={() => onNavigate("approvals")}
                      className="flex w-full items-center justify-between gap-3 px-5 py-3 text-left text-[12.5px] hover:bg-amber-50/40 dark:hover:bg-amber-500/12 cursor-pointer"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="truncate font-medium text-zinc-900 dark:text-zinc-100">{d.question}</div>
                        {d.chosenOption && (
                          <div className="mt-0.5 truncate text-[11px] text-zinc-400">
                            {t("harness.overview.suggestedOption")}
                            {d.chosenOption}
                          </div>
                        )}
                      </div>
                      <Badge variant="amber">{t("harness.overview.badgeReview")}</Badge>
                    </button>
                  ))}
                  {inReviewTasks.slice(0, 4).map((item) => (
                    <button
                      key={item.taskId}
                      type="button"
                      onClick={() => onNavigate("work", { taskId: item.taskId })}
                      className="flex w-full items-center justify-between gap-3 px-5 py-3 text-left text-[12.5px] hover:bg-zinc-50/80 dark:hover:bg-zinc-800/40 cursor-pointer"
                    >
                      <span className="truncate font-medium text-zinc-900 dark:text-zinc-100">{item.title}</span>
                      <Badge variant="amber">{t("harness.overview.badgeAccept")}</Badge>
                    </button>
                  ))}
                </>
              )}
            </div>
          </section>

          {/* Quadrant 3: Workflows */}
          <section className="flex min-h-[210px] flex-col overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3 dark:border-zinc-800/80">
              <div className="flex items-center gap-2 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                <Layers className="h-3.5 w-3.5 text-blue-500" />
                <span>{t("harness.overview.workflows")}</span>
                <span className="font-mono text-[11px] text-zinc-400">{works.length}</span>
              </div>
              <button
                type="button"
                onClick={() => onNavigate("work", { workSubTab: "works" })}
                className="inline-flex items-center gap-1 text-[11.5px] text-zinc-400 hover:text-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <span>{t("harness.overview.allWorks")}</span>
                <ArrowRight className="h-3 w-3" />
              </button>
            </div>
            <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
              {works.length === 0 ? (
                <div className="px-5 py-8 text-center text-[12.5px] text-zinc-400">
                  {t("harness.overview.noWorks")}
                </div>
              ) : (
                works.slice(0, 5).map((w) => {
                  const prog = overview?.workProgress?.[w.workId]
                  const done = prog?.doneTasks ?? 0
                  const total = prog?.totalTasks ?? w.taskIds?.length ?? 0
                  const inReview = prog?.pendingTasks ?? 0
                  const executing = prog?.executingTasks ?? 0
                  const blocked = prog?.blockedTasks ?? 0
                  const pct =
                    typeof prog?.completionRatio === "number"
                      ? Math.round(prog.completionRatio * 100)
                      : total > 0
                        ? Math.round((done / total) * 100)
                        : 0
                  return (
                    <button
                      key={w.workId}
                      type="button"
                      onClick={() => onNavigate("work", { workSubTab: "works" })}
                      className="block w-full space-y-1.5 px-5 py-3.5 text-left text-[12.5px] transition-colors hover:bg-zinc-50/80 dark:hover:bg-zinc-800/40 cursor-pointer"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="truncate font-medium text-zinc-900 dark:text-zinc-100">{w.title}</span>
                        <span className="shrink-0 font-mono text-[11px] text-zinc-400">
                          {done}/{total} · {pct}%
                          {prog?.lastActivityAtEpochMs
                            ? ` · ${formatRelativeTime(prog.lastActivityAtEpochMs)}`
                            : ""}
                        </span>
                      </div>
                      <MultiSegmentProgressBar
                        total={total}
                        done={done}
                        inReview={inReview}
                        active={executing}
                        blocked={blocked}
                        className="h-1.5"
                      />
                    </button>
                  )
                })
              )}
            </div>
          </section>

          {/* Quadrant 4: Todos */}
          <section className="flex min-h-[210px] flex-col overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3 dark:border-zinc-800/80">
              <div className="flex items-center gap-2 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                <ListTodo className="h-3.5 w-3.5 text-emerald-500" />
                <span>{t("harness.overview.todos")}</span>
                <span className="font-mono text-[11px] text-zinc-400">{openTodos.length}</span>
              </div>
              <button
                type="button"
                onClick={() => onNavigate("work", { workSubTab: "todos" })}
                className="inline-flex items-center gap-1 text-[11.5px] text-zinc-400 hover:text-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <span>{t("harness.overview.allTodos")}</span>
                <ArrowRight className="h-3 w-3" />
              </button>
            </div>
            <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
              {openTodos.length === 0 ? (
                <div className="px-5 py-8 text-center text-[12.5px] text-zinc-400">
                  {t("harness.overview.noTodos")}
                </div>
              ) : (
                openTodos.slice(0, 5).map((td) => (
                  <div
                    key={td.todoId}
                    className="flex items-center justify-between gap-3 px-5 py-3 text-[12.5px]"
                  >
                    <div className="min-w-0 flex-1">
                      <div className="truncate font-medium text-zinc-900 dark:text-zinc-100">{td.title}</div>
                      {td.notes && <div className="mt-0.5 truncate text-[11px] text-zinc-400">{td.notes}</div>}
                    </div>
                    <button
                      type="button"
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
                      className="shrink-0 rounded-lg border border-zinc-200/90 px-2.5 py-1 text-[11px] text-zinc-600 hover:bg-zinc-50 dark:hover:bg-white/[0.07] hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:text-zinc-300 cursor-pointer"
                    >
                      {t("harness.overview.convertToTask")}
                    </button>
                  </div>
                ))
              )}
            </div>
          </section>
        </div>

        {/* Recent Daily Progress Digest (direct human momentum overview) */}
        {recentProgressDays.length > 0 && (
          <section className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3 dark:border-zinc-800/80">
              <div className="flex items-center gap-2 text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">
                <CalendarClock className="h-3.5 w-3.5 text-emerald-500" />
                <span>{t("harness.overview.recentProgress")}</span>
              </div>
              <button
                type="button"
                onClick={() => onNavigate("work", { workSubTab: "progress" })}
                className="inline-flex items-center gap-1 text-[11.5px] text-zinc-400 hover:text-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <span>{t("harness.overview.allProgress")}</span>
                <ArrowRight className="h-3 w-3" />
              </button>
            </div>
            <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
              {recentProgressDays.map((day) => (
                <div key={day.dayKey} className="px-5 py-3">
                  <div className="mb-1.5 flex items-center justify-between gap-2 text-[12px]">
                    <div className="flex items-center gap-2.5">
                      <span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">
                        {formatTimelineDayHeading(day.dayKey, t)}
                      </span>
                      <span className="text-zinc-500 dark:text-zinc-400">
                        {formatDayRollupSummary(day, t)}
                      </span>
                    </div>
                    <span className="font-mono text-[11px] text-zinc-400">{day.rows.length}</span>
                  </div>
                  <div className="divide-y divide-zinc-100/80 dark:divide-zinc-800/50">
                    {day.rows.slice(0, 4).map((row) => (
                      <div
                        key={`${day.dayKey}-${row.taskId}`}
                        className="grid grid-cols-[44px_minmax(0,1fr)] items-center gap-x-3 gap-y-1.5 py-2 text-[12px] md:grid-cols-[44px_minmax(0,1.25fr)_minmax(260px,1fr)]"
                      >
                        <span className="font-mono text-[11.5px] text-zinc-400">
                          {formatTimelineClockHHmm(row.firstTs)}
                        </span>
                        <button
                          type="button"
                          disabled={!row.knownTask}
                          title={row.knownTask ? `${row.title} (${row.taskId})` : row.taskId}
                          onClick={() => row.knownTask && onNavigate("work", { workSubTab: "list", taskId: row.taskId })}
                          className={cn(
                            "min-w-0 truncate text-left text-[12.5px] transition-colors",
                            row.knownTask
                              ? "font-medium text-zinc-800 hover:text-blue-600 dark:text-zinc-200 dark:hover:text-blue-400 cursor-pointer"
                              : "font-mono text-zinc-400 cursor-default",
                          )}
                        >
                          {row.title}
                        </button>
                        <ProgressStepChain
                          steps={row.steps}
                          className="col-start-2 md:col-start-auto"
                        />
                      </div>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          </section>
        )}
      </div>
    </div>
  )
}
