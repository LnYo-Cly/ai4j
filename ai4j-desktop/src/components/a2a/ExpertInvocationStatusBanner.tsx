import { AlertTriangle, Ban, CheckCircle2, Clock, RefreshCw, WifiOff, XCircle } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { A2aCancelOutcome, A2aExpertInvocationRecord } from "@/api/a2aDirectoryClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"

export type ExpertBannerKind = "offline" | "timeout" | "revoked" | "quota_exhausted" | "in_flight" | "completed"

export interface ExpertInvocationStatusBannerProps {
  kind: ExpertBannerKind
  invocation?: A2aExpertInvocationRecord | null
  serviceName?: string
  cancelOutcome?: A2aCancelOutcome | null
  busy?: boolean
  onQueryRemoteStatus?: (invocationId: string) => Promise<void> | void
  onCancelInvocation?: (invocationId: string) => Promise<void> | void
}

function resolveOutcomeKey(outcome: A2aCancelOutcome["outcome"]): string {
  if (outcome === "cancelled") return "a2aExperts.outcomeCancelled"
  if (outcome === "cancel_requested") return "a2aExperts.outcomeCancelRequested"
  return "a2aExperts.outcomeAlreadyCompleted"
}

export function ExpertInvocationStatusBanner({
  kind,
  invocation = null,
  serviceName,
  cancelOutcome = null,
  busy = false,
  onQueryRemoteStatus,
  onCancelInvocation,
}: ExpertInvocationStatusBannerProps) {
  const { t } = useTranslation()

  const toneClass =
    kind === "revoked" || kind === "offline"
      ? "border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"
      : kind === "timeout" || kind === "quota_exhausted"
        ? "border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] text-[var(--ai4j-warning)]"
        : kind === "completed"
          ? "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)]"
          : "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent-text)]"

  const Icon =
    kind === "offline"
      ? WifiOff
      : kind === "timeout"
        ? Clock
        : kind === "revoked"
          ? Ban
          : kind === "quota_exhausted"
            ? AlertTriangle
            : kind === "completed"
              ? CheckCircle2
              : RefreshCw

  const title =
    kind === "offline"
      ? t("a2aExperts.bannerOfflineTitle")
      : kind === "timeout"
        ? t("a2aExperts.bannerTimeoutTitle")
        : kind === "revoked"
          ? t("a2aExperts.bannerRevokedTitle")
          : kind === "quota_exhausted"
            ? t("a2aExperts.bannerQuotaTitle")
            : kind === "completed"
              ? (serviceName || invocation?.serviceId || t("a2aExperts.panelTitle"))
              : t("a2aExperts.bannerInFlightTitle")

  const description =
    kind === "offline"
      ? t("a2aExperts.bannerOfflineDesc")
      : kind === "timeout"
        ? t("a2aExperts.bannerTimeoutDesc")
        : kind === "revoked"
          ? t("a2aExperts.bannerRevokedDesc")
          : kind === "quota_exhausted"
            ? t("a2aExperts.bannerQuotaDesc")
            : kind === "completed"
              ? (invocation?.resultSummary || t("a2aExperts.bannerParentNotAutoCompleted"))
              : invocation
                ? `${invocation.executionHost} · ${invocation.remoteTaskId}`
                : ""

  const testId = `a2a-banner-${kind.replace("_", "-")}`

  return (
    <div
      data-testid={testId}
      className={`flex flex-wrap items-center justify-between gap-3 rounded-[var(--ai4j-radius-md)] border px-3.5 py-2.5 text-[12px] ${toneClass}`}
    >
      <div className="flex min-w-0 items-start gap-2.5">
        <Icon className="mt-0.5 h-4 w-4 shrink-0" />
        <div className="flex min-w-0 flex-col gap-0.5">
          <div className="flex flex-wrap items-center gap-2 font-semibold">
            <span>{title}</span>
            {serviceName && kind !== "completed" && <Badge variant="outline">{serviceName}</Badge>}
            {cancelOutcome && (
              <Badge variant="amber" data-testid="a2a-banner-cancel-outcome">
                {t("a2aExperts.bannerCancelResultPrefix")}
                {t(resolveOutcomeKey(cancelOutcome.outcome))}
              </Badge>
            )}
          </div>
          {description && <p className="text-[var(--ai4j-text-secondary)]">{description}</p>}
          {kind === "completed" && (
            <span data-testid="a2a-banner-no-autocomplete" className="text-[var(--ai4j-text-muted)]">
              {t("a2aExperts.bannerParentNotAutoCompleted")}
            </span>
          )}
        </div>
      </div>

      <div className="flex items-center gap-2">
        {kind === "timeout" && invocation && onQueryRemoteStatus && (
          <Button
            variant="outline"
            size="sm"
            data-testid="a2a-banner-query-status-btn"
            disabled={busy}
            onClick={() => void onQueryRemoteStatus(invocation.invocationId)}
          >
            <RefreshCw className="h-3.5 w-3.5" />
            <span>{t("a2aExperts.bannerQueryStatusAction")}</span>
          </Button>
        )}
        {kind === "in_flight" && invocation && onCancelInvocation && (
          <Button
            variant="outline"
            size="sm"
            data-testid="a2a-banner-cancel-btn"
            disabled={busy}
            onClick={() => void onCancelInvocation(invocation.invocationId)}
          >
            <XCircle className="h-3.5 w-3.5" />
            <span>{t("a2aExperts.bannerCancelAction")}</span>
          </Button>
        )}
      </div>
    </div>
  )
}
