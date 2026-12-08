import { Activity, AlertCircle, CheckCircle2, ChevronDown, ChevronRight, GitBranch, HelpCircle, Loader2, ShieldCheck, Sparkles, XCircle } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { approveAndCompleteTaskAsOwner } from "@/api/icebergClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatRelativeTime } from "@/lib/utils"
import { formatShortId, type HarnessSubViewContext } from "./harnessShared"

/** Approvals Queue */
export function HarnessApprovalsTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, client, busyAction, runAction, onNavigate } = ctx
  const [escalationReply, setEscalationReply] = useState<Record<string, string>>({})

  const openEscalations = useMemo(
    () => (overview?.escalations ?? []).filter((e) => e.status === "OPEN"),
    [overview?.escalations],
  )
  const proposedDecisions = useMemo(
    () => (overview?.decisions ?? []).filter((d) => d.status === "PROPOSED"),
    [overview?.decisions],
  )
  const inReviewTasks = useMemo(
    () => (overview?.tasks ?? []).filter((item) => item.status === "IN_REVIEW"),
    [overview?.tasks],
  )
  const total = openEscalations.length + proposedDecisions.length + inReviewTasks.length

  const submitEscalationReply = (escalationId: string) => {
    void runAction(
      `esc-${escalationId}`,
      async () => {
        await client.answerEscalation({
          escalationId,
          answer: escalationReply[escalationId]?.trim() || "Approved",
        })
        setEscalationReply((prev) => ({ ...prev, [escalationId]: "" }))
      },
      t("harness.governance.repliedToast"),
    )
  }

  if (total === 0) {
    return (
      <div className="flex min-h-0 flex-1 items-center justify-center p-8">
        <div className="w-full max-w-md rounded-2xl border border-zinc-200/85 bg-white px-8 py-9 text-center shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/70">
          <div className="mx-auto flex h-11 w-11 items-center justify-center rounded-2xl bg-emerald-500/10 text-emerald-600 dark:text-emerald-400">
            <CheckCircle2 className="h-5 w-5" />
          </div>
          <h3 className="mt-4 text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
            {t("harness.governance.emptyTitle")}
          </h3>
          <p className="mt-1.5 text-[12.5px] leading-relaxed text-zinc-400">
            {t("harness.governance.emptyDesc")}
          </p>
        </div>
      </div>
    )
  }

  return (
    <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
      <div className="mx-auto max-w-4xl space-y-6">
        {openEscalations.length > 0 && (
          <section className="space-y-2.5">
            <div className="flex items-center gap-2 px-1 text-[12.5px] font-semibold text-amber-800 dark:text-amber-300">
              <AlertCircle className="h-3.5 w-3.5" />
              <span>
                {t("harness.governance.openQuestions")} ({openEscalations.length})
              </span>
            </div>
            <div className="space-y-2">
              {openEscalations.map((esc) => (
                <div
                  key={esc.escalationId}
                  className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-amber-200/85 bg-white px-5 py-4 text-[12.5px] dark:border-amber-900/60 dark:bg-zinc-900/75"
                >
                  <div className="flex min-w-0 flex-1 items-start gap-2">
                    <HelpCircle className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
                    <div className="min-w-0">
                      <div className="font-medium text-zinc-900 dark:text-zinc-100">{esc.question}</div>
                      {esc.reason && <div className="mt-0.5 text-[11.5px] text-zinc-400">{esc.reason}</div>}
                    </div>
                  </div>
                  <div className="flex items-center gap-2">
                    <Input
                      type="text"
                      value={escalationReply[esc.escalationId] ?? ""}
                      onChange={(e) =>
                        setEscalationReply((prev) => ({ ...prev, [esc.escalationId]: e.target.value }))
                      }
                      onKeyDown={(e) => {
                        if (e.key === "Enter") {
                          e.preventDefault()
                          submitEscalationReply(esc.escalationId)
                        }
                      }}
                      placeholder={t("harness.governance.replyPlaceholder")}
                      className="w-56 rounded-xl text-[12px] focus:border-amber-400 focus:ring-amber-500/15"
                    />
                    <Button
                      size="sm"
                      variant="primary"
                      disabled={busyAction === `esc-${esc.escalationId}`}
                      onClick={() => submitEscalationReply(esc.escalationId)}
                    >
                      {t("harness.governance.replyAction")}
                    </Button>
                  </div>
                </div>
              ))}
            </div>
          </section>
        )}

        {proposedDecisions.length > 0 && (
          <section className="space-y-2.5">
            <div className="flex items-center gap-2 px-1 text-[12.5px] font-semibold text-zinc-700 dark:text-zinc-200">
              <GitBranch className="h-3.5 w-3.5 text-amber-500" />
              <span>
                {t("harness.governance.pendingDecisions")} ({proposedDecisions.length})
              </span>
            </div>
            <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
              {proposedDecisions.map((d) => (
                <div
                  key={d.decisionId}
                  className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]"
                >
                  <div className="min-w-0 flex-1">
                    <div className="font-medium text-zinc-900 dark:text-zinc-100">{d.question}</div>
                    {d.chosenOption && (
                      <div className="mt-1 text-[12px] text-zinc-500">
                        {t("harness.overview.suggestedOption")}
                        {d.chosenOption}
                      </div>
                    )}
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    <Button
                      size="sm"
                      variant="primary"
                      disabled={busyAction === `dec-acc-${d.decisionId}`}
                      onClick={() =>
                        void runAction(
                          `dec-acc-${d.decisionId}`,
                          async () => {
                            await client.resolveHarnessDecision(d.decisionId, "ACCEPTED")
                          },
                          t("harness.governance.acceptedToast"),
                        )
                      }
                    >
                      {t("harness.governance.accept")}
                    </Button>
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={busyAction === `dec-rej-${d.decisionId}`}
                      onClick={() =>
                        void runAction(
                          `dec-rej-${d.decisionId}`,
                          async () => {
                            await client.resolveHarnessDecision(d.decisionId, "REJECTED")
                          },
                          t("harness.governance.rejectedToast"),
                        )
                      }
                    >
                      {t("harness.governance.reject")}
                    </Button>
                  </div>
                </div>
              ))}
            </div>
          </section>
        )}

        {inReviewTasks.length > 0 && (
          <section className="space-y-2.5">
            <div className="flex items-center gap-2 px-1 text-[12.5px] font-semibold text-zinc-700 dark:text-zinc-200">
              <ShieldCheck className="h-3.5 w-3.5 text-amber-500" />
              <span>
                {t("harness.governance.pendingTasks")} ({inReviewTasks.length})
              </span>
            </div>
            <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
              {inReviewTasks.map((item) => {
                const sub = item.submissionId
                  ? (overview?.submissions ?? []).find((s) => s.submissionId === item.submissionId)
                  : null
                return (
                  <div
                    key={item.taskId}
                    className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]"
                  >
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-2">
                        <Badge variant="amber">{t("common.inReview")}</Badge>
                        <span className="truncate font-medium text-zinc-900 dark:text-zinc-100">{item.title}</span>
                      </div>
                      <div className="mt-1 font-mono text-[11px] text-zinc-400" title={item.taskId}>
                        {formatShortId(item.taskId)}
                        {sub?.completionClaim ? ` · ${sub.completionClaim}` : ""}
                      </div>
                    </div>
                    <div className="flex shrink-0 items-center gap-2">
                      <Button
                        size="sm"
                        variant="outline"
                        onClick={() => onNavigate("work", { taskId: item.taskId })}
                      >
                        {t("harness.governance.viewDetail")}
                      </Button>
                      {sub && (
                        <Button
                          size="sm"
                          variant="primary"
                          disabled={busyAction === `complete-${item.taskId}`}
                          onClick={() =>
                            void runAction(
                              `complete-${item.taskId}`,
                              async () => {
                                await approveAndCompleteTaskAsOwner(client, {
                                  taskId: item.taskId,
                                  submissionId: sub.submissionId,
                                  submissionDigest: sub.submissionDigest,
                                  rationale: "Approved by human owner",
                                })
                              },
                              t("harness.work.approveDone"),
                            )
                          }
                        >
                          {busyAction === `complete-${item.taskId}` ? (
                            <Loader2 className="h-3.5 w-3.5 animate-spin" />
                          ) : (
                            <Sparkles className="h-3.5 w-3.5" />
                          )}
                          <span>{t("harness.work.approveCloseout")}</span>
                        </Button>
                      )}
                    </div>
                  </div>
                )
              })}
            </div>
          </section>
        )}
      </div>
    </div>
  )
}

/** Decisions & Facts Ledger */
export function HarnessLedgerTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, client, busyAction, runAction, onNavigate } = ctx
  const [decFilter, setDecFilter] = useState<"all" | "PROPOSED" | "ACCEPTED" | "REJECTED">("all")
  const [factQuery, setFactQuery] = useState("")
  const [eventsExpanded, setEventsExpanded] = useState(false)

  const decisions = overview?.decisions ?? []
  const filteredDecisions = useMemo(
    () => (decFilter === "all" ? decisions : decisions.filter((d) => d.status === decFilter)),
    [decisions, decFilter],
  )
  const facts = overview?.facts ?? []
  const filteredFacts = useMemo(() => {
    const q = factQuery.trim().toLowerCase()
    if (!q) return facts
    return facts.filter(
      (f) =>
        f.statement.toLowerCase().includes(q) ||
        f.factId.toLowerCase().includes(q) ||
        (f.source || "").toLowerCase().includes(q) ||
        (f.taskId || "").toLowerCase().includes(q),
    )
  }, [facts, factQuery])
  const events = overview?.events ?? []
  const taskTitleById = useMemo(() => {
    const map = new Map<string, string>()
    for (const task of overview?.tasks ?? []) {
      map.set(task.taskId, task.title)
    }
    return map
  }, [overview?.tasks])

  const formatAuditEvent = (ev: (typeof events)[number]) => {
    const rawType = ev.eventType || ev.type || "event"
    const normType = rawType.trim().toLowerCase().replace(/\./g, "_")
    const labelKey = `harness.governance.eventLabels.${normType}`
    const translated = t(labelKey)
    const typeLabel = translated === labelKey ? rawType : translated
    const taskRef =
      (ev.entityRefs ?? []).find((r) => typeof r === "string" && r.startsWith("task/"))?.slice(5) ??
      (ev.entityType && ev.entityType.toLowerCase() === "task" ? ev.entityId : undefined)
    const resolvedTitle = taskRef ? taskTitleById.get(taskRef) : undefined
    return {
      typeLabel,
      rawType,
      targetLabel: resolvedTitle || (taskRef ? formatShortId(taskRef) : ev.entityId ? formatShortId(ev.entityId) : ""),
      targetTaskId: resolvedTitle && taskRef ? taskRef : null,
    }
  }

  return (
    <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
      <div className="mx-auto max-w-4xl space-y-6">
        {/* Decisions Ledger */}
        <section className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2 px-1">
            <span className="text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
              {t("harness.governance.decisionsTitle")} ({decisions.length})
            </span>
            <SegmentedControl
              size="sm"
              value={decFilter}
              onValueChange={setDecFilter}
              options={[
                { value: "all", label: t("common.all") },
                { value: "PROPOSED", label: t("harness.governance.filterPending") },
                { value: "ACCEPTED", label: t("harness.governance.filterAccepted") },
                { value: "REJECTED", label: t("harness.governance.filterRejected") },
              ]}
            />
          </div>
          <div className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            {filteredDecisions.length === 0 ? (
              <div className="px-6 py-8 text-center text-[12.5px] text-zinc-400">
                {t("harness.governance.noDecisions")}
              </div>
            ) : (
              <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70">
                {filteredDecisions.map((d) => (
                  <div
                    key={d.decisionId}
                    className="flex items-center justify-between gap-3 px-5 py-3.5 text-[12.5px]"
                  >
                    <div className="min-w-0">
                      <div className="font-medium text-zinc-900 dark:text-zinc-100">{d.question}</div>
                      <div className="mt-0.5 text-[12px] text-zinc-400">
                        {d.status === "ACCEPTED"
                          ? t("harness.governance.chosenOption")
                          : t("harness.overview.suggestedOption")}
                        {d.chosenOption || "-"}
                      </div>
                    </div>
                    <div className="flex shrink-0 items-center gap-1.5">
                      {d.reckonStatus && d.reckonStatus !== "UNRECKONED" && (
                        <Badge
                          variant={d.reckonStatus === "CONFIRMED" ? "emerald" : "rose"}
                        >
                          {d.reckonStatus === "CONFIRMED"
                            ? t("harness.governance.reckonConfirmed")
                            : t("harness.governance.reckonFalsified")}
                        </Badge>
                      )}
                      <Badge
                        variant={
                          d.status === "ACCEPTED"
                            ? "emerald"
                            : d.status === "REJECTED" || d.status === "FALSIFIED"
                              ? "rose"
                              : "amber"
                        }
                      >
                        {d.status === "ACCEPTED"
                          ? t("harness.governance.filterAccepted")
                          : d.status === "FALSIFIED"
                            ? t("harness.governance.reckonFalsified")
                            : d.status === "REJECTED"
                              ? t("harness.governance.filterRejected")
                              : t("harness.governance.filterPending")}
                      </Badge>
                      {d.status === "ACCEPTED" && (!d.reckonStatus || d.reckonStatus === "UNRECKONED") && (
                        <>
                          <button
                            type="button"
                            disabled={busyAction === `dec-reckon-ok-${d.decisionId}`}
                            onClick={() =>
                              void runAction(
                                `dec-reckon-ok-${d.decisionId}`,
                                async () => {
                                  await client.reckonHarnessDecision({
                                    decisionId: d.decisionId,
                                    satisfied: true,
                                    summary: "Verified outcome fulfilled",
                                  })
                                },
                                t("harness.governance.reckonConfirmToast"),
                              )
                            }
                            className="rounded-lg border border-zinc-200 px-2 py-1 text-[11px] text-zinc-700 hover:bg-zinc-50 dark:border-zinc-700 dark:text-zinc-200 dark:hover:bg-white/[0.07] cursor-pointer"
                          >
                            {t("harness.governance.reckonConfirmBtn")}
                          </button>
                          <Tip content={t("harness.governance.reckonFalsifyBtn")}>
                            <button
                              type="button"
                              aria-label={t("harness.governance.reckonFalsifyBtn")}
                              disabled={busyAction === `dec-reckon-no-${d.decisionId}`}
                              onClick={() =>
                                void runAction(
                                  `dec-reckon-no-${d.decisionId}`,
                                  async () => {
                                    await client.reckonHarnessDecision({
                                      decisionId: d.decisionId,
                                      satisfied: false,
                                      autoRevokeRules: true,
                                      summary: "Outcome falsified via ledger reckon",
                                    })
                                  },
                                  t("harness.governance.reckonFalsifyToast"),
                                )
                              }
                              className="rounded-lg p-1 text-zinc-400 hover:bg-rose-50 hover:text-rose-500 dark:hover:bg-rose-500/15 dark:hover:text-rose-400 cursor-pointer"
                            >
                              <XCircle className="h-3.5 w-3.5" />
                            </button>
                          </Tip>
                        </>
                      )}
                      {d.status === "PROPOSED" && (
                        <>
                          <button
                            type="button"
                            onClick={() =>
                              void runAction(
                                `dec-acc-${d.decisionId}`,
                                async () => {
                                  await client.resolveHarnessDecision(d.decisionId, "ACCEPTED")
                                },
                                t("harness.governance.acceptedToast"),
                              )
                            }
                            className="rounded-lg border border-zinc-200 px-2.5 py-1 text-[11.5px] text-zinc-700 hover:bg-zinc-50 dark:hover:bg-white/[0.07] dark:border-zinc-700 dark:text-zinc-200 cursor-pointer"
                          >
                            {t("harness.governance.accept")}
                          </button>
                          <Tip content={t("harness.governance.reject")}>
                            <button
                              type="button"
                              aria-label={t("harness.governance.reject")}
                              onClick={() =>
                                void runAction(
                                  `dec-rej-${d.decisionId}`,
                                  async () => {
                                    await client.resolveHarnessDecision(d.decisionId, "REJECTED")
                                  },
                                  t("harness.governance.rejectedToast"),
                                )
                              }
                              className="rounded-lg p-1 text-zinc-400 hover:text-rose-500 cursor-pointer"
                            >
                              <XCircle className="h-3.5 w-3.5" />
                            </button>
                          </Tip>
                        </>
                      )}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </section>

        {/* Empirical Facts Ledger */}
        <section className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2 px-1">
            <span className="text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
              {t("harness.governance.factsTitle")} ({facts.length})
            </span>
            {facts.length > 0 && (
              <Input
                type="text"
                value={factQuery}
                onChange={(e) => setFactQuery(e.target.value)}
                placeholder={t("harness.governance.searchFactsPlaceholder")}
                className="h-7 w-56 text-[11.5px]"
              />
            )}
          </div>
          <div className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
            {facts.length === 0 ? (
              <div className="flex flex-col items-center gap-2 px-6 py-8 text-center text-[12.5px] text-zinc-400">
                <span>{t("harness.governance.noFacts")}</span>
                <button
                  type="button"
                  onClick={() => onNavigate("work")}
                  className="text-[12px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                >
                  {t("harness.governance.goToBoard")}
                </button>
              </div>
            ) : filteredFacts.length === 0 ? (
              <div className="px-6 py-8 text-center text-[12.5px] text-zinc-400">
                {t("harness.governance.noMatchingFacts")}
              </div>
            ) : (
              <div className="divide-y divide-zinc-100 dark:divide-zinc-800/70 max-h-[380px] overflow-y-auto">
                {filteredFacts.map((f) => {
                  const linkedTitle = f.taskId ? taskTitleById.get(f.taskId) : undefined
                  return (
                    <div key={f.factId} className="space-y-1.5 px-5 py-3 text-[12.5px]">
                      <div className="flex items-start justify-between gap-3">
                        <span className="leading-relaxed text-zinc-800 dark:text-zinc-200">{f.statement}</span>
                        {f.confidence && (
                          <Badge variant="outline" className="shrink-0 font-mono text-[10px]">
                            {f.confidence}
                          </Badge>
                        )}
                      </div>
                      <div className="flex flex-wrap items-center gap-2 font-mono text-[11px] text-zinc-400">
                        <span>{f.factId}</span>
                        {f.source && <span className="truncate max-w-[360px]" title={f.source}>· {f.source}</span>}
                        {f.taskId && (
                          <button
                            type="button"
                            onClick={() => onNavigate("work", { workSubTab: "list", taskId: f.taskId! })}
                            className="inline-flex items-center gap-1 font-sans text-[11px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                          >
                            <span>· {linkedTitle || formatShortId(f.taskId)}</span>
                          </button>
                        )}
                      </div>
                    </div>
                  )
                })}
              </div>
            )}

            {/* Collapsible Event Audit Log */}
            <div className="border-t border-zinc-100 bg-[#FCFCFD] px-5 py-2.5 dark:border-zinc-800/80 dark:bg-zinc-950/30">
              <div className="flex items-center justify-between">
                <button
                  type="button"
                  onClick={() => setEventsExpanded((v) => !v)}
                  className="inline-flex items-center gap-1.5 text-[12px] text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200 cursor-pointer"
                >
                  {eventsExpanded ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                  <Activity className="h-3.5 w-3.5" />
                  <span>{t("harness.governance.auditEvents")}</span>
                  <span className="font-mono text-[11px] text-zinc-400">{events.length}</span>
                </button>
                <button
                  type="button"
                  onClick={() =>
                    void runAction(
                      "rebuild-cqrs",
                      async () => {
                        await client.rebuildHarnessProjection()
                      },
                      t("harness.governance.rebuiltToast"),
                    )
                  }
                  className="text-[11.5px] text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                >
                  {t("harness.governance.rebuildCache")}
                </button>
              </div>
              {eventsExpanded && (
                <div className="mt-2.5 max-h-52 space-y-1 overflow-y-auto font-mono text-[11px] text-zinc-500">
                  {events.length === 0 ? (
                    <div className="py-2 text-zinc-400">{t("harness.governance.noEvents")}</div>
                  ) : (
                    events.slice(0, 30).map((ev, idx) => {
                      const fmt = formatAuditEvent(ev)
                      return (
                        <div key={ev.eventId || idx} className="flex items-center justify-between gap-2 text-[11.5px]">
                          <div className="flex min-w-0 flex-1 items-center gap-2">
                            <span className="shrink-0 rounded bg-zinc-100 px-1.5 py-0.5 text-[10.5px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300" title={fmt.rawType}>
                              {fmt.typeLabel}
                            </span>
                            {fmt.targetTaskId ? (
                              <button
                                type="button"
                                onClick={() => onNavigate("work", { workSubTab: "list", taskId: fmt.targetTaskId! })}
                                className="truncate font-sans text-zinc-700 hover:text-blue-600 dark:text-zinc-300 dark:hover:text-blue-400 cursor-pointer"
                              >
                                {fmt.targetLabel}
                              </button>
                            ) : (
                              <span className="truncate text-zinc-500">{fmt.targetLabel}</span>
                            )}
                          </div>
                          <span className="shrink-0 font-mono text-[10.5px] text-zinc-400">
                            {formatRelativeTime(ev.timestampEpochMs || ev.createdAtEpochMs)}
                          </span>
                        </div>
                      )
                    })
                  )}
                </div>
              )}
            </div>
          </div>
        </section>
      </div>
    </div>
  )
}
