import { AlertOctagon, AlertTriangle, CheckCircle2, ChevronRight, GitBranch, Layers, Loader2, Send, ShieldAlert, X, XCircle } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type {
  CenterAgendaItem,
  CenterConflictAlert,
  CenterExecutionRecord,
  CenterSupervisoryAgenda,
  CenterTaskRecord,
  WorkBlockerTreeNode,
} from "@/api/centerTypes"
import { statusMeta } from "@/components/control-plane/harnessShared"
import { SurfaceOverlapAdvisoryStrip } from "@/components/control-plane/SurfaceOverlapAdvisoryStrip"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"

const KNOWN_CONFLICT_CODES = new Set([
  "STALE_READ_SET",
  "EPOCH_FENCED",
  "ZERO_CREDENTIAL_VIOLATION",
  "PROTOCOL_VERSION_UNSUPPORTED",
  "AUTH_SELF_REVIEW_DENIED",
  "SELF_REVIEW_DENIED",
  "IDEMPOTENCY_KEY_CONFLICT",
])

const INITIAL_WORK_VISIBLE_TASKS = 100
const WORK_EXPAND_STEP = 100

export function CenterConflictBanners({
  conflicts,
  onRefresh,
  onDismiss,
}: {
  conflicts: CenterConflictAlert[]
  onRefresh: () => void
  onDismiss: (id: string) => void
}) {
  const { t } = useTranslation()
  if (conflicts.length === 0) return null

  return (
    <div className="space-y-2" role="region" aria-label="Conflict Alerts">
      {conflicts.slice(0, 3).map((alert) => {
        const hint = KNOWN_CONFLICT_CODES.has(alert.code)
          ? t(`center.conflicts.${alert.code}`)
          : t("center.conflicts.defaultHint")
        return (
          <div
            key={alert.id}
            className={`flex flex-wrap items-start justify-between gap-2 rounded-xl border px-3 py-2 text-[12px] ${
              alert.severity === "warning"
                ? "border-amber-300/85 bg-amber-50/90 text-amber-900 dark:border-amber-500/40 dark:bg-amber-500/12 dark:text-amber-200"
                : "border-rose-300/85 bg-rose-50/90 text-rose-900 dark:border-rose-500/40 dark:bg-rose-500/12 dark:text-rose-200"
            }`}
          >
            <div className="min-w-0 flex-1 space-y-0.5">
              <div className="flex flex-wrap items-center gap-1.5 font-semibold">
                {alert.severity === "warning" ? (
                  <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                ) : (
                  <AlertOctagon className="h-3.5 w-3.5 shrink-0" />
                )}
                <span className="font-mono">{alert.code}</span>
                {alert.status && <Badge variant="outline">HTTP {alert.status}</Badge>}
                {alert.entityId && <Badge variant="outline">{alert.entityId}</Badge>}
              </div>
              <div>{hint}</div>
              <div className="font-mono text-[11px] opacity-85">
                {alert.upgradeGuidance || alert.message}
              </div>
            </div>
            <div className="flex shrink-0 items-center gap-1">
              <Button size="sm" variant="outline" onClick={onRefresh}>
                {t("center.conflicts.refreshState")}
              </Button>
              <Button
                size="icon-sm"
                variant="ghost"
                aria-label={t("center.conflicts.dismiss")}
                onClick={() => onDismiss(alert.id)}
              >
                <X className="h-3.5 w-3.5" />
              </Button>
            </div>
          </div>
        )
      })}
    </div>
  )
}

export interface CenterLedgerPaneProps {
  blockerTree: WorkBlockerTreeNode[]
  loadedTaskCount: number
  loadedPages: number
  hasMoreTasks: boolean
  loadingPage: boolean
  projectKey?: string | null
  scopeFilter: string
  statusFilter: string
  selectedTask: CenterTaskRecord | null
  selectedTaskExecs: CenterExecutionRecord[]
  agenda: CenterSupervisoryAgenda | null
  busyAction: string | null
  onScopeChange: (scope: string) => void
  onStatusChange: (status: string) => void
  onApplyFilters: () => void
  onSelectTask: (taskId: string) => void
  onLoadMoreTasks: () => void
  onSendSteer: (instructions: string) => Promise<void>
  onApproveSubmission: (item: CenterAgendaItem) => Promise<void>
  onRequestChanges: (item: CenterAgendaItem) => Promise<void>
  onAnswerEscalation: (item: CenterAgendaItem, answer: string, selectedOption?: string) => Promise<void>
  onAddDependsOn?: (fromTaskId: string, toTaskId: string) => Promise<void>
}

export function CenterLedgerPane({
  blockerTree,
  loadedTaskCount,
  loadedPages,
  hasMoreTasks,
  loadingPage,
  projectKey = null,
  scopeFilter,
  statusFilter,
  selectedTask,
  selectedTaskExecs,
  agenda,
  busyAction,
  onScopeChange,
  onStatusChange,
  onApplyFilters,
  onSelectTask,
  onLoadMoreTasks,
  onSendSteer,
  onApproveSubmission,
  onRequestChanges,
  onAnswerEscalation,
  onAddDependsOn,
}: CenterLedgerPaneProps) {
  const { t } = useTranslation()
  const leftPane = useResizablePane("ai4j:pane:center-ops-left", 420, 280, 680)
  const [steerInput, setSteerInput] = useState("")
  const [escalationAnswers, setEscalationAnswers] = useState<Record<string, string>>({})
  const [visibleLimitByWork, setVisibleLimitByWork] = useState<Record<string, number>>({})

  const boundScope = (projectKey || "").trim()
  const prevBoundScopeRef = useRef<string | null>(null)
  useEffect(() => {
    if (prevBoundScopeRef.current === boundScope) return
    const isInitial = prevBoundScopeRef.current === null
    prevBoundScopeRef.current = boundScope
    if (isInitial) {
      if (boundScope && !scopeFilter.trim()) onScopeChange(boundScope)
    } else if (scopeFilter !== boundScope) {
      onScopeChange(boundScope)
    }
  }, [boundScope, onScopeChange, scopeFilter])

  const effectiveScope = (scopeFilter || boundScope).trim()
  const visibleBlockerTree = useMemo(() => {
    if (!effectiveScope) return blockerTree
    const matches = (s?: string | null) => !s || s === effectiveScope || s.startsWith(`${effectiveScope}/`)
    return blockerTree
      .map((node) => {
        const tasks = node.tasks.filter((tn) => matches(tn.task.scopeKey))
        return { ...node, tasks, totalTasks: tasks.length, blockedCount: tasks.filter((tn) => tn.isBlocked).length }
      })
      .filter((node) => node.tasks.length > 0)
  }, [blockerTree, effectiveScope])

  const visibleAgenda = useMemo(() => {
    if (!agenda || !effectiveScope) return agenda
    const matches = (s?: string | null) => !s || s === effectiveScope || s.startsWith(`${effectiveScope}/`)
    return {
      ...agenda,
      awaitingRuling: (agenda.awaitingRuling ?? []).filter((item) => matches(item.scopeKey)),
      answeredPendingFollowUp: (agenda.answeredPendingFollowUp ?? []).filter((item) => matches(item.scopeKey)),
    }
  }, [agenda, effectiveScope])

  const expandWorkTasks = (workId: string, nextLimit: number) => {
    setVisibleLimitByWork((prev) => ({ ...prev, [workId]: nextLimit }))
  }

  const submitSteer = async () => {
    const trimmed = steerInput.trim()
    if (!trimmed) return
    await onSendSteer(trimmed)
    setSteerInput("")
  }

  const submitEscalation = async (item: CenterAgendaItem, opt?: string) => {
    const escId = item.escalationId || item.itemId
    const answer = (opt || escalationAnswers[escId] || item.recommend || "").trim()
    if (!answer) return
    await onAnswerEscalation(item, answer, opt)
    setEscalationAnswers((prev) => ({ ...prev, [escId]: "" }))
  }

  return (
    <div className="flex min-h-0 flex-1 overflow-hidden">
      {/* Left Resizable Pane: Work-to-Task Blocker Tree + Cursor-Paginated Tasks */}
      <div
        style={{ width: leftPane.size }}
        className="flex min-h-0 shrink-0 flex-col border-r border-zinc-200/80 bg-[#FAFAFB] dark:border-zinc-800/80 dark:bg-[#101013]"
      >
        <div className="flex items-center gap-1.5 border-b border-zinc-200/75 p-3 dark:border-zinc-800/75">
          <Input
            value={scopeFilter}
            onChange={(e) => onScopeChange(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && onApplyFilters()}
            placeholder={boundScope || t("center.ledger.scopePlaceholder")}
            className="h-7 text-[11.5px]"
          />
          {boundScope && (
            <Badge variant="blue" data-testid="center-bound-project-badge" className="shrink-0 font-mono">
              {boundScope}
            </Badge>
          )}
          <select
            value={statusFilter}
            onChange={(e) => onStatusChange(e.target.value)}
            className="h-7 rounded-lg border border-zinc-200 bg-white px-2 text-[11.5px] dark:border-zinc-700 dark:bg-zinc-900"
          >
            <option value="">{t("center.ledger.statusAll")}</option>
            <option value="BLOCKED">{t("center.ledger.statusBlocked")}</option>
            <option value="ACTIVE">{t("center.ledger.statusActive")}</option>
            <option value="IN_REVIEW">{t("center.ledger.statusInReview")}</option>
            <option value="DONE">{t("center.ledger.statusDone")}</option>
          </select>
        </div>

        <div className="min-h-0 flex-1 space-y-3 overflow-y-auto p-3">
          <SurfaceOverlapAdvisoryStrip
            overlaps={agenda?.surfaceOverlaps ?? []}
            truncated={agenda?.surfaceOverlapsTruncated}
            onAddDependsOn={onAddDependsOn ? (fromId, toId) => onAddDependsOn(fromId, toId) : undefined}
            onSelectTask={onSelectTask}
            busyKey={busyAction}
            testId="center-surface-overlap-strip"
          />
          <div className="flex items-center justify-between text-[11px] font-semibold tracking-wider text-zinc-500 uppercase">
            <span className="inline-flex items-center gap-1">
              <GitBranch className="h-3.5 w-3.5" />
              <span>{t("center.ledger.worksTitle")}</span>
            </span>
            <span data-testid="center-ledger-summary" className="font-mono">
              {t("center.ledger.loadedSummary", {
                count: effectiveScope
                  ? visibleBlockerTree.reduce((sum, n) => sum + n.totalTasks, 0)
                  : loadedTaskCount,
                pages: Math.max(1, loadedPages),
              })}
            </span>
          </div>

          {visibleBlockerTree.length === 0 ? (
            <div className="rounded-xl border border-dashed border-zinc-300/80 p-5 text-center text-[12px] text-zinc-500 dark:border-zinc-700">
              {t("center.ledger.noTasks")}
            </div>
          ) : (
            visibleBlockerTree.map((workNode) => (
              <div
                key={workNode.workId}
                data-testid={`center-work-${workNode.workId}`}
                className="rounded-xl border border-zinc-200/85 bg-white p-2.5 dark:border-zinc-800 dark:bg-zinc-900/75"
              >
                <div className="flex items-center justify-between gap-2 pb-1.5">
                  <div className="flex min-w-0 items-center gap-1.5">
                    <Layers className="h-3.5 w-3.5 shrink-0 text-blue-500" />
                    <span className="truncate text-[12px] font-semibold text-zinc-900 dark:text-zinc-100">
                      {workNode.title}
                    </span>
                  </div>
                  <div className="flex shrink-0 items-center gap-1">
                    {workNode.blockedCount > 0 && (
                      <Badge variant="rose">
                        {t("center.ledger.blockedBadge", { count: workNode.blockedCount })}
                      </Badge>
                    )}
                    <Badge variant="default">{workNode.totalTasks}</Badge>
                  </div>
                </div>

                <div className="space-y-1 pl-2">
                  {(() => {
                    const visibleLimit = visibleLimitByWork[workNode.workId] ?? INITIAL_WORK_VISIBLE_TASKS
                    const visibleTasks = workNode.tasks.slice(0, visibleLimit)
                    const remaining = workNode.tasks.length - visibleTasks.length
                    return (
                      <>
                        {visibleTasks.map((tn) => {
                          const meta = statusMeta(tn.task.status)
                          const isSel = selectedTask?.taskId === tn.task.taskId
                          return (
                            <button
                              key={tn.task.taskId}
                              type="button"
                              data-testid={`center-task-${tn.task.taskId}`}
                              onClick={() => onSelectTask(tn.task.taskId)}
                              className={`flex w-full flex-col gap-0.5 rounded-lg px-2 py-1.5 text-left transition-colors cursor-pointer ${
                                isSel
                                  ? "bg-blue-50/85 ring-1 ring-blue-300 dark:bg-blue-500/15 dark:ring-blue-500/40"
                                  : "hover:bg-zinc-100/80 dark:hover:bg-zinc-800/70"
                              }`}
                            >
                              <div className="flex items-center justify-between gap-1.5">
                                <span className="flex min-w-0 items-center gap-1.5 text-[12px] font-medium text-zinc-800 dark:text-zinc-100">
                                  <ChevronRight className="h-3 w-3 shrink-0 text-zinc-400" />
                                  <span className="truncate">{tn.task.title}</span>
                                </span>
                                <div className="flex shrink-0 items-center gap-1">
                                  {tn.circuitBroken && (
                                    <Badge variant="rose">{t("center.ledger.circuitBrokenBadge")}</Badge>
                                  )}
                                  <Badge variant={meta.variant}>{meta.label}</Badge>
                                </div>
                              </div>
                              {tn.isBlocked && tn.blockerReason && (
                                <div className="truncate pl-4 text-[11px] text-rose-600 dark:text-rose-400">
                                  {tn.blockerReason}
                                </div>
                              )}
                            </button>
                          )
                        })}
                        {remaining > 0 && (
                          <div className="flex items-center gap-1.5 pt-1">
                            <Button
                              size="sm"
                              variant="ghost"
                              className="h-6 flex-1 text-[11px]"
                              onClick={() =>
                                expandWorkTasks(workNode.workId, visibleLimit + WORK_EXPAND_STEP)
                              }
                            >
                              {t("center.ledger.showMoreWorkTasks", {
                                step: Math.min(WORK_EXPAND_STEP, remaining),
                                remaining,
                              })}
                            </Button>
                            <Button
                              size="sm"
                              variant="outline"
                              className="h-6 text-[11px]"
                              onClick={() => expandWorkTasks(workNode.workId, workNode.tasks.length)}
                            >
                              {t("center.ledger.showAllWorkTasks", { count: workNode.tasks.length })}
                            </Button>
                          </div>
                        )}
                      </>
                    )
                  })()}
                </div>
              </div>
            ))
          )}

          {/* Server-Side Cursor Pagination Footer */}
          <div className="pt-1 text-center">
            {hasMoreTasks ? (
              <Button
                size="sm"
                variant="outline"
                data-testid="center-ledger-load-more"
                disabled={loadingPage}
                onClick={onLoadMoreTasks}
                className="w-full"
              >
                {loadingPage && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                <span>
                  {loadingPage ? t("center.ledger.loadingMore") : t("center.ledger.loadMore")}
                </span>
              </Button>
            ) : (
              <span data-testid="center-ledger-end" className="text-[11px] text-zinc-400">
                {t("center.ledger.noMorePages")}
              </span>
            )}
          </div>
        </div>
      </div>

      <ResizeHandle
        edge="grow-right"
        currentSize={leftPane.size}
        minSize={280}
        maxSize={680}
        onResize={leftPane.setSize}
        onReset={leftPane.resetSize}
      />

      {/* Right Pane: Selected Task / Execution Steer + SupervisoryAgenda Queue */}
      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-5">
        {selectedTask ? (
          <div
            data-testid="center-selected-task-card"
            className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
          >
            <div className="flex items-center gap-2">
              <h3 className="text-[14px] font-semibold text-zinc-900 dark:text-zinc-100">
                {selectedTask.title}
              </h3>
              <Badge data-testid="center-selected-task-status" variant={statusMeta(selectedTask.status).variant}>
                {selectedTask.status}
              </Badge>
            </div>
            <div className="mt-1 font-mono text-[11px] text-zinc-500">
              {selectedTask.taskId}
              {selectedTask.scopeKey ? ` · ${selectedTask.scopeKey}` : ""}
              {selectedTask.budgetUsage
                ? ` · ${t("center.ledger.budgetTokens", { tokens: selectedTask.budgetUsage.totalTokens })}`
                : ""}
            </div>

            {selectedTask.blockedReason && (
              <div className="mt-2.5 flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50/75 px-3 py-2 text-[12px] text-rose-800 dark:border-rose-500/30 dark:bg-rose-500/10 dark:text-rose-200">
                <ShieldAlert className="h-4 w-4 shrink-0" />
                <span>{selectedTask.blockedReason}</span>
              </div>
            )}

            {selectedTaskExecs.length > 0 && (
              <div className="mt-3 space-y-1.5">
                {selectedTaskExecs.slice(0, 4).map((ex) => (
                  <div
                    key={ex.executionId}
                    className="flex flex-wrap items-center justify-between gap-2 rounded-lg bg-zinc-50 px-2.5 py-1.5 font-mono text-[11.5px] dark:bg-zinc-950/60"
                  >
                    <span>
                      {ex.executionId} [{ex.status}]
                    </span>
                    <span className="text-zinc-500">
                      {t("center.ledger.leaseInfo", {
                        leaseId: ex.leaseId || "none",
                        epoch: ex.fencingToken ?? 0,
                      })}
                    </span>
                  </div>
                ))}
              </div>
            )}

            {(selectedTaskExecs.length > 0 || selectedTask.lastExecutionId) && (
              <div className="mt-3 flex items-center gap-2">
                <Input
                  data-testid="center-steer-input"
                  value={steerInput}
                  onChange={(e) => setSteerInput(e.target.value)}
                  onKeyDown={(e) => e.key === "Enter" && void submitSteer()}
                  placeholder={t("center.ledger.steerPlaceholder")}
                  className="h-8 text-[12px]"
                />
                <Button
                  size="sm"
                  variant="primary"
                  data-testid="center-steer-send"
                  disabled={!steerInput.trim() || Boolean(busyAction?.startsWith("steer:"))}
                  onClick={() => void submitSteer()}
                >
                  <Send className="h-3.5 w-3.5" />
                  <span>{t("center.ledger.steerSend")}</span>
                </Button>
              </div>
            )}
          </div>
        ) : (
          <div className="rounded-2xl border border-dashed border-zinc-300/80 p-6 text-center text-[12.5px] text-zinc-500 dark:border-zinc-700">
            {t("center.ledger.selectTaskHint")}
          </div>
        )}

        {/* Supervisory Agenda Queue */}
        <div
          data-testid="center-agenda-card"
          className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
        >
          <div className="flex flex-wrap items-center justify-between gap-2 pb-3">
            <h3 className="text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              {t("center.ledger.agendaTitle")}
            </h3>
            <div className="flex items-center gap-1.5">
              <Badge variant="amber">
                {t("center.ledger.awaitingRulingCount", { count: visibleAgenda?.awaitingRuling?.length ?? 0 })}
              </Badge>
              <Badge variant="blue">
                {t("center.ledger.pendingFollowUpCount", {
                  count: visibleAgenda?.answeredPendingFollowUp?.length ?? 0,
                })}
              </Badge>
            </div>
          </div>

          {(visibleAgenda?.awaitingRuling?.length ?? 0) === 0 ? (
            <div className="text-[12px] text-zinc-500">{t("center.ledger.noAgenda")}</div>
          ) : (
            <div className="space-y-3">
              {(visibleAgenda?.awaitingRuling ?? []).map((item) => {
                const escId = item.escalationId || item.itemId
                const isReview = Boolean(item.submissionId) && item.kind !== "ESCALATION"
                return (
                  <div
                    key={item.itemId}
                    data-testid={`center-agenda-item-${item.itemId}`}
                    className="rounded-xl border border-zinc-200/80 bg-zinc-50/70 p-3 dark:border-zinc-800 dark:bg-zinc-950/60"
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-1.5">
                        <Badge variant={isReview ? "amber" : "rose"}>{item.kind}</Badge>
                        <span className="text-[12.5px] font-semibold text-zinc-900 dark:text-zinc-100">
                          {item.title || item.question || item.itemId}
                        </span>
                      </div>
                      {item.taskId && <span className="font-mono text-[11px] text-zinc-500">{item.taskId}</span>}
                    </div>
                    {item.reason && (
                      <p className="mt-1 text-[12px] text-zinc-600 dark:text-zinc-300">{item.reason}</p>
                    )}

                    {isReview ? (
                      <div className="mt-2.5 flex flex-wrap items-center gap-2">
                        <Button
                          size="sm"
                          variant="primary"
                          data-testid={`center-agenda-approve-${item.submissionId}`}
                          disabled={busyAction === `approve:${item.submissionId}`}
                          onClick={() => void onApproveSubmission(item)}
                        >
                          <CheckCircle2 className="h-3.5 w-3.5" />
                          <span>{t("center.ledger.approveComplete")}</span>
                        </Button>
                        <Button
                          size="sm"
                          variant="destructive"
                          disabled={busyAction === `rework:${item.submissionId}`}
                          onClick={() => void onRequestChanges(item)}
                        >
                          <XCircle className="h-3.5 w-3.5" />
                          <span>{t("center.ledger.requestChanges")}</span>
                        </Button>
                      </div>
                    ) : (
                      <div className="mt-2.5 space-y-2">
                        {(item.options?.length ?? 0) > 0 && (
                          <div className="flex flex-wrap gap-1.5">
                            {(item.options ?? []).map((opt) => (
                              <Button
                                key={opt}
                                size="sm"
                                variant={opt === item.recommend ? "primary" : "outline"}
                                onClick={() => void submitEscalation(item, opt)}
                              >
                                {opt}
                              </Button>
                            ))}
                          </div>
                        )}
                        <div className="flex items-center gap-2">
                          <Input
                            data-testid={`center-agenda-escalation-input-${escId}`}
                            value={escalationAnswers[escId] ?? ""}
                            onChange={(e) =>
                              setEscalationAnswers((prev) => ({ ...prev, [escId]: e.target.value }))
                            }
                            placeholder={t("center.ledger.escalationAnswerPlaceholder")}
                            className="h-8 text-[12px]"
                          />
                          <Button
                            size="sm"
                            variant="primary"
                            data-testid={`center-agenda-escalation-submit-${escId}`}
                            onClick={() => void submitEscalation(item)}
                          >
                            {t("center.ledger.escalationSubmit")}
                          </Button>
                        </div>
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
