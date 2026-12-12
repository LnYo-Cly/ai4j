import { AlertTriangle, CheckCircle2, Clock, RefreshCw, ShieldCheck, XCircle } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import {
  type ArtifactReviewClient,
  ArtifactReviewApiError,
  type SubmissionDetailResponse,
} from "@/api/artifactReviewClient"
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

export interface GateWitnessCompletionPanelProps {
  client: ArtifactReviewClient
  detail: SubmissionDetailResponse
  onReload: () => Promise<void> | void
  onToast: (msg: string) => void
  onError: (err: unknown) => void
}

export type CompletionFlowOutcome =
  | { status: "confirmed_completed" }
  | { status: "pending_receipt" }
  | { status: "gate_unsatisfied"; missingGates: string[] }
  | { status: "error"; error: ArtifactReviewApiError }

export async function verifyAuthoritativeCompletion(
  client: ArtifactReviewClient,
  taskId: string,
  submissionId: string,
): Promise<boolean> {
  try {
    const readback = await client.getSubmission(submissionId)
    if (readback.completed || readback.status === "COMPLETED") return true
    const taskReadback = await client.getTaskReadback(taskId)
    return Boolean(taskReadback.completed || taskReadback.status === "COMPLETED")
  } catch {
    return false
  }
}

export async function executeCompletionWithReadback(
  client: ArtifactReviewClient,
  detail: SubmissionDetailResponse,
): Promise<CompletionFlowOutcome> {
  try {
    const res = await client.completeTask(detail.taskId, {
      submissionId: detail.submissionId,
      expectedSubmissionVersion: detail.submissionVersion,
      submissionDigest: detail.submissionDigest || undefined,
    })
    if (res.completed || res.status === "COMPLETED") {
      const confirmed = await verifyAuthoritativeCompletion(client, detail.taskId, detail.submissionId)
      return confirmed ? { status: "confirmed_completed" } : { status: "pending_receipt" }
    }
    return { status: "pending_receipt" }
  } catch (err) {
    if (err instanceof ArtifactReviewApiError && err.isGateUnsatisfied()) {
      const fallbackMissing = detail.gateSummary?.missingGates ?? []
      return {
        status: "gate_unsatisfied",
        missingGates: err.missingGates.length > 0 ? err.missingGates : fallbackMissing,
      }
    }
    if (err instanceof ArtifactReviewApiError) {
      return { status: "error", error: err }
    }
    // Network timeout / dropped receipt: stay honest and never fake completion
    return { status: "pending_receipt" }
  }
}

export function GateWitnessCompletionPanel({
  client,
  detail,
  onReload,
  onToast,
  onError,
}: GateWitnessCompletionPanelProps) {
  const { t } = useTranslation()
  const [dialogOpen, setDialogOpen] = useState(false)
  const [completing, setCompleting] = useState(false)
  const [missingGatesError, setMissingGatesError] = useState<string[]>([])
  const [pendingReceipt, setPendingReceipt] = useState(false)
  const [rechecking, setRechecking] = useState(false)
  const [recheckNotice, setRecheckNotice] = useState<string | null>(null)
  const [confirmedCompleted, setConfirmedCompleted] = useState(false)

  const summary = detail.gateSummary || {
    ready: false,
    requiredCount: 0,
    satisfiedCount: 0,
    missingGates: [],
    failedGates: [],
    gates: [],
  }
  const isCompleted = detail.completed || confirmedCompleted
  const isStale = !detail.isCurrentSubmission || Boolean(detail.supersededBySubmissionId)

  const handleRecheck = async () => {
    setRechecking(true)
    setRecheckNotice(null)
    try {
      const confirmed = await verifyAuthoritativeCompletion(client, detail.taskId, detail.submissionId)
      if (confirmed) {
        setPendingReceipt(false)
        setConfirmedCompleted(true)
        onToast(t("artifactReview.completion.completedToast", { taskId: detail.taskId }))
        await onReload()
      } else {
        setRecheckNotice(t("artifactReview.completion.notConfirmedYet"))
      }
    } finally {
      setRechecking(false)
    }
  }

  const handleComplete = async () => {
    setDialogOpen(false)
    setCompleting(true)
    setMissingGatesError([])
    setRecheckNotice(null)
    try {
      const outcome = await executeCompletionWithReadback(client, detail)
      if (outcome.status === "confirmed_completed") {
        setPendingReceipt(false)
        setConfirmedCompleted(true)
        onToast(t("artifactReview.completion.completedToast", { taskId: detail.taskId }))
        await onReload()
      } else if (outcome.status === "pending_receipt") {
        setPendingReceipt(true)
      } else if (outcome.status === "gate_unsatisfied") {
        setMissingGatesError(outcome.missingGates)
      } else {
        onError(outcome.error)
      }
    } finally {
      setCompleting(false)
    }
  }

  return (
    <section
      data-testid="w10-completion-panel"
      className="flex flex-col gap-3 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <h4 className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
            <ShieldCheck className="h-4 w-4 text-[var(--ai4j-text-secondary)]" />
            <span>{t("artifactReview.completion.title")}</span>
          </h4>
          <span
            data-testid="w10-gates-ratio"
            className="font-mono text-[12px] text-[var(--ai4j-text-muted)] tabular-nums"
          >
            {t("artifactReview.completion.gatesRatio", {
              satisfied: summary.satisfiedCount,
              required: summary.requiredCount,
            })}
          </span>
        </div>
        {isCompleted ? (
          <Badge data-testid="w10-completion-status-badge" variant="emerald">
            {t("artifactReview.completion.doneBadge")}
          </Badge>
        ) : summary.ready ? (
          <Badge data-testid="w10-completion-status-badge" variant="emerald">
            {t("artifactReview.completion.readyBadge")}
          </Badge>
        ) : (
          <Badge data-testid="w10-completion-status-badge" variant="amber">
            {t("artifactReview.completion.blockedBadge")}
          </Badge>
        )}
      </div>

      {summary.gates.length > 0 && (
        <div className="flex flex-col gap-1.5">
          {summary.gates.map((item, idx) => {
            const gateName = item.name || item.gate || `gate-${idx}`
            return (
              <div
                key={`${gateName}:${idx}`}
                data-testid={`w10-gate-row-${gateName}`}
                className="flex items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px]"
              >
                <div className="flex min-w-0 items-center gap-2">
                  {item.satisfied ? (
                    <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-[var(--radix-green-11)]" />
                  ) : item.status === "FAIL" ? (
                    <XCircle className="h-3.5 w-3.5 shrink-0 text-[var(--radix-red-11)]" />
                  ) : (
                    <Clock className="h-3.5 w-3.5 shrink-0 text-[var(--radix-amber-11)]" />
                  )}
                  <span className="truncate font-mono font-medium text-[var(--ai4j-text-primary)]">{gateName}</span>
                </div>
                <Badge variant={item.satisfied ? "emerald" : item.status === "FAIL" ? "rose" : "amber"}>
                  {item.satisfied
                    ? t("artifactReview.completion.gatePassed")
                    : item.status === "FAIL"
                      ? t("artifactReview.completion.gateFailed")
                      : t("artifactReview.completion.gateMissing")}
                </Badge>
              </div>
            )
          })}
        </div>
      )}

      {missingGatesError.length > 0 && (
        <div
          data-testid="w10-gate-unsatisfied-error"
          role="alert"
          className="flex flex-col gap-1.5 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
        >
          <div className="flex items-center gap-1.5 font-medium">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
            <span>{t("artifactReview.completion.gateUnsatisfiedTitle")}</span>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {missingGatesError.map((gate) => (
              <Badge key={gate} variant="rose" className="font-mono">
                {gate}
              </Badge>
            ))}
          </div>
        </div>
      )}

      {pendingReceipt && !isCompleted && (
        <div
          data-testid="w10-pending-receipt-banner"
          role="status"
          className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-warning)]"
        >
          <div className="flex flex-col gap-0.5">
            <span className="font-medium">{t("artifactReview.completion.pendingReceipt")}</span>
            {recheckNotice && <span>{recheckNotice}</span>}
          </div>
          <Button
            size="sm"
            variant="outline"
            data-testid="w10-recheck-status-btn"
            disabled={rechecking}
            onClick={() => void handleRecheck()}
          >
            <RefreshCw className={`h-3.5 w-3.5 ${rechecking ? "animate-spin" : ""}`} />
            <span>
              {rechecking ? t("artifactReview.completion.rechecking") : t("artifactReview.completion.recheckBtn")}
            </span>
          </Button>
        </div>
      )}

      {isCompleted ? (
        <div
          data-testid="w10-completed-confirmed-banner"
          className="flex items-center gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)] px-3 py-2 text-[12px] font-medium text-[var(--ai4j-success)]"
        >
          <CheckCircle2 className="h-4 w-4 shrink-0" />
          <span>{t("artifactReview.completion.completedMeta")}</span>
        </div>
      ) : (
        <div className="flex items-center justify-end">
          <Button
            size="sm"
            variant="primary"
            data-testid="w10-open-complete-dialog-btn"
            disabled={isStale || completing || pendingReceipt}
            onClick={() => setDialogOpen(true)}
          >
            {completing ? t("artifactReview.completion.completing") : t("artifactReview.completion.completeBtn")}
          </Button>
        </div>
      )}

      <Dialog open={dialogOpen} onOpenChange={setDialogOpen}>
        <DialogContent data-testid="w10-complete-confirm-dialog">
          <DialogHeader>
            <DialogTitle>{t("artifactReview.completion.dialogTitle", { taskId: detail.taskId })}</DialogTitle>
            <DialogDescription>
              {t("artifactReview.completion.dialogWarning", { version: detail.submissionVersion })}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button size="sm" variant="outline" onClick={() => setDialogOpen(false)}>
              {t("artifactReview.completion.dialogCancel")}
            </Button>
            <Button
              size="sm"
              variant="primary"
              data-testid="w10-complete-confirm-btn"
              onClick={() => void handleComplete()}
            >
              {t("artifactReview.completion.dialogConfirm")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </section>
  )
}
