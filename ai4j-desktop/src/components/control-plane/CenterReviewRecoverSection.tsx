import { RotateCcw, ShieldCheck } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterM2Client } from "@/api/centerM2Client"
import type {
  RecoverDispatchReport,
  RecoverMode,
  ReviewDispatchResult,
} from "@/api/centerM2Types"
import type { CenterExecutionRecord, CenterTaskRecord } from "@/api/centerTypes"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export interface CenterReviewRecoverSectionProps {
  m2Client: HarnessCenterM2Client
  tasks: CenterTaskRecord[]
  executions: CenterExecutionRecord[]
  onRefreshCenter: () => Promise<void> | void
  onError: (err: unknown, entityId?: string | null) => void
  onToast: (msg: string) => void
}

export function CenterReviewRecoverSection({
  m2Client,
  tasks,
  executions,
  onRefreshCenter,
  onError,
  onToast,
}: CenterReviewRecoverSectionProps) {
  const { t } = useTranslation()

  const [reviewerAgentId, setReviewerAgentId] = useState("")
  const [strictNodeIsolation, setStrictNodeIsolation] = useState(true)
  const [latestReviewDispatch, setLatestReviewDispatch] = useState<ReviewDispatchResult | null>(null)

  const [recoverMode, setRecoverMode] = useState<RecoverMode>("REQUEUE")
  const [staleThresholdMs, setStaleThresholdMs] = useState("60000")
  const [recoverReason, setRecoverReason] = useState("")
  const [recoveryReport, setRecoveryReport] = useState<RecoverDispatchReport | null>(null)
  const [busyKey, setBusyKey] = useState<string | null>(null)

  const inReviewTasks = useMemo(
    () => tasks.filter((item) => (item.status || "").toUpperCase() === "IN_REVIEW"),
    [tasks],
  )

  const recoverableExecutions = useMemo(
    () =>
      executions.filter((ex) => {
        const st = (ex.status || "").toUpperCase()
        return st === "CLAIMED" || st === "RUNNING" || st === "UNKNOWN" || st === "WAITING"
      }),
    [executions],
  )

  const handleDispatchReview = async (targetTask: CenterTaskRecord) => {
    setBusyKey(`review:${targetTask.taskId}`)
    try {
      const res = await m2Client.dispatchReview(targetTask.taskId, {
        submissionId: targetTask.submissionId || undefined,
        reviewerAgentId: reviewerAgentId.trim() || undefined,
        strictNodeIsolation,
      })
      setLatestReviewDispatch(res.reviewDispatch)
      const execId = res.execution?.executionId || targetTask.taskId
      onToast(
        res.alreadyDispatched
          ? t("centerDispatch.review.reusedToast", { id: execId })
          : t("centerDispatch.review.dispatchedToast", { id: execId }),
      )
      await onRefreshCenter()
    } catch (err) {
      onError(err, targetTask.taskId)
    } finally {
      setBusyKey(null)
    }
  }

  const handleRecoverExecution = async (exec: CenterExecutionRecord) => {
    setBusyKey(`recover:${exec.executionId}`)
    try {
      const threshold = Number(staleThresholdMs)
      const res = await m2Client.recoverExecution(exec.executionId, {
        mode: recoverMode,
        force: true,
        staleNodeThresholdMs: Number.isFinite(threshold) && threshold > 0 ? threshold : undefined,
        reason: recoverReason.trim() || undefined,
      })
      const nextStatus = res.execution?.status || recoverMode
      onToast(
        t("centerDispatch.recover.recoveredOneToast", {
          id: exec.executionId,
          status: nextStatus,
        }),
      )
      await onRefreshCenter()
    } catch (err) {
      onError(err, exec.executionId)
    } finally {
      setBusyKey(null)
    }
  }

  const handleRecoverStale = async () => {
    setBusyKey("recover-stale")
    try {
      const threshold = Number(staleThresholdMs)
      const res = await m2Client.recoverStaleDispatches({
        mode: recoverMode,
        staleNodeThresholdMs: Number.isFinite(threshold) && threshold > 0 ? threshold : 60_000,
        reason: recoverReason.trim() || undefined,
      })
      setRecoveryReport(res.report)
      onToast(
        t("centerDispatch.recover.recoveredStaleToast", {
          total: res.recoveredCount,
          requeued: res.requeuedCount,
          unknown: res.markedUnknownCount,
        }),
      )
      await onRefreshCenter()
    } catch (err) {
      onError(err)
    } finally {
      setBusyKey(null)
    }
  }

  return (
    <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
      {/* IN_REVIEW Independent Review Dispatch */}
      <div
        data-testid="dispatch-review-section"
        className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
      >
        <h3 className="flex items-center gap-1.5 text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
          <ShieldCheck className="h-4 w-4 text-emerald-500" />
          <span>{t("centerDispatch.review.title")}</span>
        </h3>
        <div className="mt-2.5 flex flex-wrap items-center gap-2">
          <Input
            data-testid="dispatch-reviewer-input"
            value={reviewerAgentId}
            onChange={(e) => setReviewerAgentId(e.target.value)}
            placeholder={t("centerDispatch.review.reviewerPlaceholder")}
            className="h-8 flex-1 font-mono text-[12px]"
          />
          <label className="inline-flex items-center gap-1.5 text-[11.5px] text-zinc-600 dark:text-zinc-300">
            <input
              type="checkbox"
              data-testid="dispatch-review-strict-checkbox"
              checked={strictNodeIsolation}
              onChange={(e) => setStrictNodeIsolation(e.target.checked)}
            />
            <span>{t("centerDispatch.review.strictIsolation")}</span>
          </label>
        </div>
        <div className="mt-3 space-y-2">
          {inReviewTasks.length === 0 ? (
            <p className="rounded-xl border border-dashed border-zinc-300/80 p-3 text-[12px] text-zinc-500 dark:border-zinc-700">
              {t("centerDispatch.review.noInReviewTasks")}
            </p>
          ) : (
            inReviewTasks.map((task) => (
              <div
                key={task.taskId}
                className="flex items-center justify-between gap-2 rounded-xl border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 text-[12px] dark:border-zinc-800 dark:bg-zinc-950/60"
              >
                <div className="min-w-0">
                  <div className="truncate font-medium text-zinc-900 dark:text-zinc-100">
                    {task.title}
                  </div>
                  <div className="font-mono text-[11px] text-zinc-500">{task.taskId}</div>
                </div>
                <Button
                  size="sm"
                  variant="primary"
                  data-testid={`dispatch-review-btn-${task.taskId}`}
                  disabled={busyKey === `review:${task.taskId}`}
                  onClick={() => void handleDispatchReview(task)}
                >
                  {busyKey === `review:${task.taskId}`
                    ? t("centerDispatch.review.dispatching")
                    : t("centerDispatch.review.dispatchBtn")}
                </Button>
              </div>
            ))
          )}
        </div>
        {latestReviewDispatch && (
          <div
            data-testid="dispatch-review-result"
            className="mt-3 rounded-xl border border-emerald-300/80 bg-emerald-50/70 px-3 py-2 text-[12px] text-emerald-900 dark:border-emerald-500/35 dark:bg-emerald-500/10 dark:text-emerald-200"
          >
            {t("centerDispatch.review.resultSummary", {
              executionId: latestReviewDispatch.execution?.executionId || "-",
              submissionId: latestReviewDispatch.submissionId || "-",
              excluded:
                (latestReviewDispatch.excludedActors?.length ?? 0) +
                (latestReviewDispatch.excludedNodeIds?.length ?? 0),
            })}
          </div>
        )}
      </div>

      {/* Disconnected / Stale Execution Recovery */}
      <div
        data-testid="dispatch-recover-section"
        className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
      >
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="flex items-center gap-1.5 text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
            <RotateCcw className="h-4 w-4 text-amber-500" />
            <span>{t("centerDispatch.recover.title")}</span>
          </h3>
          <Button
            size="sm"
            variant="outline"
            data-testid="dispatch-recover-stale-btn"
            disabled={busyKey === "recover-stale"}
            onClick={() => void handleRecoverStale()}
          >
            <RotateCcw className="h-3.5 w-3.5" />
            <span>
              {busyKey === "recover-stale"
                ? t("centerDispatch.recover.recovering")
                : t("centerDispatch.recover.recoverStaleBtn")}
            </span>
          </Button>
        </div>
        <div className="mt-2.5 flex flex-wrap items-center gap-2">
          <select
            data-testid="dispatch-recover-mode-select"
            value={recoverMode}
            onChange={(e) => setRecoverMode(e.target.value as RecoverMode)}
            className="h-8 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] dark:border-zinc-700 dark:bg-zinc-950"
          >
            <option value="REQUEUE">{t("centerDispatch.recover.modeRequeue")}</option>
            <option value="MARK_UNKNOWN">{t("centerDispatch.recover.modeMarkUnknown")}</option>
          </select>
          <Input
            data-testid="dispatch-recover-threshold-input"
            type="number"
            min={1000}
            value={staleThresholdMs}
            onChange={(e) => setStaleThresholdMs(e.target.value)}
            className="h-8 w-28 font-mono text-[12px]"
          />
          <Input
            data-testid="dispatch-recover-reason-input"
            value={recoverReason}
            onChange={(e) => setRecoverReason(e.target.value)}
            placeholder={t("centerDispatch.recover.reasonPlaceholder")}
            className="h-8 min-w-[160px] flex-1 text-[12px]"
          />
        </div>
        <div className="mt-3 space-y-2">
          {recoverableExecutions.length === 0 ? (
            <p className="rounded-xl border border-dashed border-zinc-300/80 p-3 text-[12px] text-zinc-500 dark:border-zinc-700">
              {t("centerDispatch.recover.noRecoverableExecs")}
            </p>
          ) : (
            recoverableExecutions.map((ex) => (
              <div
                key={ex.executionId}
                className="flex items-center justify-between gap-2 rounded-xl border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 text-[12px] dark:border-zinc-800 dark:bg-zinc-950/60"
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-1.5 font-mono font-semibold text-zinc-900 dark:text-zinc-100">
                    <span>{ex.executionId}</span>
                    <Badge variant="amber">{ex.status}</Badge>
                    {ex.executionKind === "REVIEW" && <Badge variant="sky">REVIEW</Badge>}
                  </div>
                  <div className="font-mono text-[11px] text-zinc-500">
                    {ex.taskId} {ex.assignedNodeId ? `· ${ex.assignedNodeId}` : ""}
                  </div>
                </div>
                <Button
                  size="sm"
                  variant="outline"
                  data-testid={`dispatch-recover-exec-btn-${ex.executionId}`}
                  disabled={busyKey === `recover:${ex.executionId}`}
                  onClick={() => void handleRecoverExecution(ex)}
                >
                  {t("centerDispatch.recover.recoverOneBtn")}
                </Button>
              </div>
            ))
          )}
        </div>
        {recoveryReport && (
          <div
            data-testid="dispatch-recovery-report"
            className="mt-3 space-y-1 rounded-xl border border-amber-300/80 bg-amber-50/70 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-500/35 dark:bg-amber-500/10 dark:text-amber-200"
          >
            <div>
              {t("centerDispatch.recover.reportSummary", {
                total: recoveryReport.recoveredCount,
                requeued: recoveryReport.requeuedCount,
                unknown: recoveryReport.markedUnknownCount,
              })}
            </div>
            {recoveryReport.fencedLeaseIds?.length > 0 && (
              <div className="font-mono text-[11px]">
                {t("centerDispatch.recover.fencedLeases", {
                  leases: recoveryReport.fencedLeaseIds.join(", "),
                })}
              </div>
            )}
            {recoveryReport.staleNodeIds?.length > 0 && (
              <div className="font-mono text-[11px]">
                {t("centerDispatch.recover.staleNodes", {
                  nodes: recoveryReport.staleNodeIds.join(", "),
                })}
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  )
}
