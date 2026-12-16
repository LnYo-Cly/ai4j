import { RotateCcw, ShieldCheck } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { ArtifactReviewClient } from "@/api/artifactReviewClient"
import type { HarnessCenterM2Client } from "@/api/centerDispatchClient"
import type { RecoverDispatchReport, RecoverMode, ReviewDispatchResult } from "@/api/centerDispatchTypes"
import type { CenterExecutionRecord, CenterTaskRecord } from "@/api/centerTypes"
import { AlertBanner, DashedEmpty, SelectBox } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { VersionedSubmissionWorkbench } from "@/components/control-plane/review/VersionedSubmissionWorkbench"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"

export interface CenterReviewRecoverSectionProps {
  m2Client: HarnessCenterM2Client
  artifactReviewClient?: ArtifactReviewClient
  tasks: CenterTaskRecord[]
  executions: CenterExecutionRecord[]
  onRefreshCenter: () => Promise<void> | void
  onError: (err: unknown, entityId?: string | null) => void
  onToast: (msg: string) => void
}

const RECOVERABLE = new Set(["CLAIMED", "RUNNING", "UNKNOWN", "WAITING"])

export function CenterReviewRecoverSection({
  m2Client,
  artifactReviewClient,
  tasks,
  executions,
  onRefreshCenter,
  onError,
  onToast,
}: CenterReviewRecoverSectionProps) {
  const { t } = useTranslation()
  const [rev, setRev] = useState({ agentId: "", strict: true, latest: null as ReviewDispatchResult | null })
  const [rec, setRec] = useState({ mode: "REQUEUE" as RecoverMode, threshold: "60000", reason: "", report: null as RecoverDispatchReport | null })
  const [busyKey, setBusyKey] = useState<string | null>(null)

  const reviewClient = useMemo(
    () => artifactReviewClient ?? ArtifactReviewClient.fromM2Client(m2Client),
    [artifactReviewClient, m2Client],
  )
  const inReviewTasks = useMemo(() => tasks.filter((item) => (item.status || "").toUpperCase() === "IN_REVIEW"), [tasks])
  const recoverableExecs = useMemo(() => executions.filter((ex) => RECOVERABLE.has((ex.status || "").toUpperCase())), [executions])
  const parseThreshold = (fallback?: number) => {
    const n = Number(rec.threshold)
    return Number.isFinite(n) && n > 0 ? n : fallback
  }

  const runOp = async (key: string, entityId: string | null, fn: () => Promise<void>) => {
    setBusyKey(key)
    try {
      await fn()
      await onRefreshCenter()
    } catch (err) {
      onError(err, entityId)
    } finally {
      setBusyKey(null)
    }
  }

  const dispatchReview = (task: CenterTaskRecord) =>
    void runOp(`review:${task.taskId}`, task.taskId, async () => {
      const res = await m2Client.dispatchReview(task.taskId, {
        submissionId: task.submissionId || undefined,
        reviewerAgentId: rev.agentId.trim() || undefined,
        strictNodeIsolation: rev.strict,
      })
      setRev((p) => ({ ...p, latest: res.reviewDispatch }))
      const id = res.execution?.executionId || task.taskId
      onToast(res.alreadyDispatched ? t("centerDispatch.review.reusedToast", { id }) : t("centerDispatch.review.dispatchedToast", { id }))
    })

  const recoverExec = (ex: CenterExecutionRecord) =>
    void runOp(`recover:${ex.executionId}`, ex.executionId, async () => {
      const res = await m2Client.recoverExecution(ex.executionId, {
        mode: rec.mode,
        force: true,
        staleNodeThresholdMs: parseThreshold(),
        reason: rec.reason.trim() || undefined,
      })
      onToast(t("centerDispatch.recover.recoveredOneToast", { id: ex.executionId, status: res.execution?.status || rec.mode }))
    })

  const recoverStale = () =>
    void runOp("recover-stale", null, async () => {
      const res = await m2Client.recoverStaleDispatches({
        mode: rec.mode,
        staleNodeThresholdMs: parseThreshold(60_000),
        reason: rec.reason.trim() || undefined,
      })
      setRec((p) => ({ ...p, report: res.report }))
      onToast(t("centerDispatch.recover.recoveredStaleToast", { total: res.recoveredCount, requeued: res.requeuedCount, unknown: res.markedUnknownCount }))
    })

  const rowCls = "flex items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px]"

  return (
    <div className="flex flex-col gap-4">
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        <div data-testid="dispatch-review-section" className={`${CP_CARD_CLASS} flex flex-col gap-3 p-4`}>
          <h3 className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
            <ShieldCheck className="h-4 w-4 text-[var(--radix-green-11)]" />
            <span>{t("centerDispatch.review.title")}</span>
          </h3>
          <div className="flex flex-wrap items-center gap-3">
            <Input
              data-testid="dispatch-reviewer-input"
              value={rev.agentId}
              onChange={(e) => setRev((p) => ({ ...p, agentId: e.target.value }))}
              placeholder={t("centerDispatch.review.reviewerPlaceholder")}
              className="h-8 flex-1 font-mono text-xs"
            />
            <div className="inline-flex items-center gap-2 text-xs text-[var(--ai4j-text-secondary)]">
              <Switch
                size="sm"
                data-testid="dispatch-review-strict-checkbox"
                checked={rev.strict}
                onCheckedChange={(checked) => setRev((p) => ({ ...p, strict: checked }))}
                aria-label={t("centerDispatch.review.strictIsolation")}
              />
              <span>{t("centerDispatch.review.strictIsolation")}</span>
            </div>
          </div>
          <div className="flex flex-col gap-2">
            {inReviewTasks.length === 0 ? (
              <DashedEmpty className="p-3 text-left">{t("centerDispatch.review.noInReviewTasks")}</DashedEmpty>
            ) : (
              inReviewTasks.map((task) => (
                <div key={task.taskId} className={rowCls}>
                  <div className="min-w-0">
                    <div className="truncate font-medium text-[var(--ai4j-text-primary)]">{task.title}</div>
                    <div className="font-mono text-[12px] text-[var(--ai4j-text-muted)]">{task.taskId}</div>
                  </div>
                  <Button
                    size="sm"
                    variant="primary"
                    data-testid={`dispatch-review-btn-${task.taskId}`}
                    disabled={busyKey === `review:${task.taskId}`}
                    onClick={() => dispatchReview(task)}
                  >
                    {busyKey === `review:${task.taskId}` ? t("centerDispatch.review.dispatching") : t("centerDispatch.review.dispatchBtn")}
                  </Button>
                </div>
              ))
            )}
          </div>
          {rev.latest && (
            <AlertBanner tone="emerald" testId="dispatch-review-result">
              {t("centerDispatch.review.resultSummary", {
                executionId: rev.latest.execution?.executionId || "-",
                submissionId: rev.latest.submissionId || "-",
                excluded: (rev.latest.excludedActors?.length ?? 0) + (rev.latest.excludedNodeIds?.length ?? 0),
              })}
            </AlertBanner>
          )}
        </div>

        <div data-testid="dispatch-recover-section" className={`${CP_CARD_CLASS} flex flex-col gap-3 p-4`}>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h3 className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
              <RotateCcw className="h-4 w-4 text-[var(--radix-amber-11)]" />
              <span>{t("centerDispatch.recover.title")}</span>
            </h3>
            <Button
              size="sm"
              variant="outline"
              data-testid="dispatch-recover-stale-btn"
              disabled={busyKey === "recover-stale"}
              onClick={recoverStale}
            >
              <RotateCcw className="h-3.5 w-3.5" />
              <span>{busyKey === "recover-stale" ? t("centerDispatch.recover.recovering") : t("centerDispatch.recover.recoverStaleBtn")}</span>
            </Button>
          </div>
          <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
            <div className="flex flex-col gap-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerDispatch.recover.modeLabel")}</label>
              <SelectBox
                testId="dispatch-recover-mode-select"
                value={rec.mode}
                onChange={(v) => setRec((p) => ({ ...p, mode: v as RecoverMode }))}
                className="h-8 w-full text-xs"
                options={[
                  { value: "REQUEUE", label: t("centerDispatch.recover.modeRequeue") },
                  { value: "MARK_UNKNOWN", label: t("centerDispatch.recover.modeMarkUnknown") },
                ]}
              />
            </div>
            <div className="flex flex-col gap-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerDispatch.recover.thresholdLabel")}</label>
              <Input
                data-testid="dispatch-recover-threshold-input"
                type="number"
                min={1000}
                value={rec.threshold}
                onChange={(e) => setRec((p) => ({ ...p, threshold: e.target.value }))}
                className="h-8 w-full font-mono text-xs tabular-nums"
              />
            </div>
            <div className="flex flex-col gap-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerDispatch.recover.reasonLabel")}</label>
              <Input
                data-testid="dispatch-recover-reason-input"
                value={rec.reason}
                onChange={(e) => setRec((p) => ({ ...p, reason: e.target.value }))}
                placeholder={t("centerDispatch.recover.reasonPlaceholder")}
                className="h-8 w-full text-xs"
              />
            </div>
          </div>
          <div className="flex flex-col gap-2">
            {recoverableExecs.length === 0 ? (
              <DashedEmpty className="p-3 text-left">{t("centerDispatch.recover.noRecoverableExecs")}</DashedEmpty>
            ) : (
              recoverableExecs.map((ex) => (
                <div key={ex.executionId} className={rowCls}>
                  <div className="min-w-0">
                    <div className="flex items-center gap-1.5 font-mono font-semibold text-[var(--ai4j-text-primary)]">
                      <span>{ex.executionId}</span>
                      <Badge variant="amber">{ex.status}</Badge>
                      {ex.executionKind === "REVIEW" && <Badge variant="sky">REVIEW</Badge>}
                    </div>
                    <div className="font-mono text-[12px] text-[var(--ai4j-text-muted)]">
                      {ex.taskId} {ex.assignedNodeId ? ex.assignedNodeId : ""}
                    </div>
                  </div>
                  <Button
                    size="sm"
                    variant="outline"
                    data-testid={`dispatch-recover-exec-btn-${ex.executionId}`}
                    disabled={busyKey === `recover:${ex.executionId}`}
                    onClick={() => recoverExec(ex)}
                  >
                    {t("centerDispatch.recover.recoverOneBtn")}
                  </Button>
                </div>
              ))
            )}
          </div>
          {rec.report && (
            <AlertBanner tone="amber" testId="dispatch-recovery-report" className="flex flex-col gap-1">
              <div>{t("centerDispatch.recover.reportSummary", { total: rec.report.recoveredCount, requeued: rec.report.requeuedCount, unknown: rec.report.markedUnknownCount })}</div>
              {rec.report.fencedLeaseIds?.length > 0 && (
                <div className="font-mono text-[12px]">{t("centerDispatch.recover.fencedLeases", { leases: rec.report.fencedLeaseIds.join(", ") })}</div>
              )}
              {rec.report.staleNodeIds?.length > 0 && (
                <div className="font-mono text-[12px]">{t("centerDispatch.recover.staleNodes", { nodes: rec.report.staleNodeIds.join(", ") })}</div>
              )}
            </AlertBanner>
          )}
        </div>
      </div>

      <VersionedSubmissionWorkbench
        client={reviewClient}
        tasks={tasks}
        onRefreshCenter={onRefreshCenter}
        onToast={onToast}
        onError={onError}
      />
    </div>
  )
}
