import { AlertTriangle, CheckCircle2, Lock, ShieldAlert, UserCheck } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import {
  type ArtifactReviewClient,
  ArtifactReviewApiError,
  type ReviewVerdict,
  type SubmissionDetailResponse,
  formatActorLabel,
} from "@/api/artifactReviewClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export interface IndependentReviewCardProps {
  client: ArtifactReviewClient
  detail: SubmissionDetailResponse
  onSelectVersion: (submissionId: string) => void
  onReload: () => Promise<void> | void
  onToast: (msg: string) => void
  onError: (err: unknown) => void
}

interface StaleBannerState {
  submittedVersion: number
  currentVersion: number
  currentSubmissionId?: string
}

export function IndependentReviewCard({
  client,
  detail,
  onSelectVersion,
  onReload,
  onToast,
  onError,
}: IndependentReviewCardProps) {
  const { t } = useTranslation()
  const [verdict, setVerdict] = useState<ReviewVerdict>("APPROVED")
  const [summary, setSummary] = useState("")
  const [busy, setBusy] = useState<"review" | "consent" | null>(null)
  const [selfReviewError, setSelfReviewError] = useState<string | null>(null)
  const [staleRaceError, setStaleRaceError] = useState<StaleBannerState | null>(null)

  const isStale = !detail.isCurrentSubmission || Boolean(detail.supersededBySubmissionId)
  const isLocked = isStale || detail.completed
  const currentVersionNum = detail.currentSubmissionVersion || detail.submissionVersion
  const targetCurrentId = detail.currentSubmissionId || detail.supersededBySubmissionId || undefined

  const handleSubmitReview = async () => {
    if (isLocked) return
    setBusy("review")
    setSelfReviewError(null)
    setStaleRaceError(null)
    try {
      await client.submitReview(detail.submissionId, {
        verdict,
        expectedSubmissionVersion: detail.submissionVersion,
        submissionDigest: detail.submissionDigest || undefined,
        findingsSummary: summary.trim() || verdict,
        executionReview: true,
      })
      setSummary("")
      onToast(t("artifactReview.review.submittedToast", { verdict }))
      await onReload()
    } catch (err) {
      if (err instanceof ArtifactReviewApiError && err.isSelfReviewForbidden()) {
        setSelfReviewError(t("artifactReview.review.selfReviewBlocked"))
      } else if (err instanceof ArtifactReviewApiError && err.isStaleSubmissionVersion()) {
        setStaleRaceError({
          submittedVersion: err.submittedVersion ?? detail.submissionVersion,
          currentVersion: err.currentVersion ?? currentVersionNum,
          currentSubmissionId: err.currentSubmissionId ?? targetCurrentId,
        })
      } else {
        onError(err)
      }
    } finally {
      setBusy(null)
    }
  }

  const handleGrantConsent = async () => {
    if (isLocked) return
    setBusy("consent")
    setSelfReviewError(null)
    setStaleRaceError(null)
    try {
      await client.grantConsent(detail.submissionId, {
        approved: true,
        expectedSubmissionVersion: detail.submissionVersion,
        submissionDigest: detail.submissionDigest || undefined,
        rationale: summary.trim() || undefined,
      })
      onToast(t("artifactReview.review.consentedToast"))
      await onReload()
    } catch (err) {
      if (err instanceof ArtifactReviewApiError && err.isSelfReviewForbidden()) {
        setSelfReviewError(t("artifactReview.review.selfReviewBlocked"))
      } else if (err instanceof ArtifactReviewApiError && err.isStaleSubmissionVersion()) {
        setStaleRaceError({
          submittedVersion: err.submittedVersion ?? detail.submissionVersion,
          currentVersion: err.currentVersion ?? currentVersionNum,
          currentSubmissionId: err.currentSubmissionId ?? targetCurrentId,
        })
      } else {
        onError(err)
      }
    } finally {
      setBusy(null)
    }
  }

  return (
    <section
      data-testid="w10-review-panel"
      className="flex flex-col gap-3 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
          <UserCheck className="h-4 w-4 text-[var(--ai4j-text-secondary)]" />
          <span>{t("artifactReview.review.title")}</span>
        </h4>
        <Badge variant="default" className="tabular-nums">
          {t("artifactReview.review.consentsCount", { count: detail.consents.length })}
        </Badge>
      </div>

      {isStale && (
        <div
          data-testid="w10-stale-version-banner"
          role="status"
          className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-warning)]"
        >
          <span className="flex items-center gap-1.5 font-medium">
            <Lock className="h-3.5 w-3.5 shrink-0" />
            <span>{t("artifactReview.version.staleBanner", { version: currentVersionNum })}</span>
          </span>
          {targetCurrentId && (
            <Button
              size="sm"
              variant="outline"
              data-testid="w10-switch-current-version-btn"
              onClick={() => onSelectVersion(targetCurrentId)}
            >
              {t("artifactReview.version.switchToCurrent", { version: currentVersionNum })}
            </Button>
          )}
        </div>
      )}

      {selfReviewError && (
        <div
          data-testid="w10-self-review-error"
          role="alert"
          className="flex items-center gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] font-medium text-[var(--ai4j-danger)]"
        >
          <ShieldAlert className="h-4 w-4 shrink-0" />
          <span>{selfReviewError}</span>
        </div>
      )}

      {staleRaceError && (
        <div
          data-testid="w10-stale-review-error"
          role="alert"
          className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-warning)]"
        >
          <span className="flex items-center gap-1.5 font-medium">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
            <span>
              {t("artifactReview.review.staleConflict", {
                submitted: staleRaceError.submittedVersion,
                current: staleRaceError.currentVersion,
              })}
            </span>
          </span>
          {staleRaceError.currentSubmissionId && (
            <Button
              size="sm"
              variant="outline"
              data-testid="w10-stale-race-switch-btn"
              onClick={() => onSelectVersion(staleRaceError.currentSubmissionId!)}
            >
              {t("artifactReview.version.switchToCurrent", { version: staleRaceError.currentVersion })}
            </Button>
          )}
        </div>
      )}

      <div className="flex flex-wrap items-center gap-2">
        <select
          data-testid="w10-verdict-select"
          aria-label={t("artifactReview.review.title")}
          value={verdict}
          disabled={isLocked || busy !== null}
          onChange={(e) => setVerdict(e.target.value as ReviewVerdict)}
          className="h-8 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] disabled:opacity-45"
        >
          <option value="APPROVED">{t("artifactReview.review.verdictApproved")}</option>
          <option value="CHANGES_REQUESTED">{t("artifactReview.review.verdictChanges")}</option>
          <option value="DISMISSED">{t("artifactReview.review.verdictDismissed")}</option>
        </select>
        <Input
          data-testid="w10-review-summary-input"
          value={summary}
          disabled={isLocked || busy !== null}
          onChange={(e) => setSummary(e.target.value)}
          placeholder={t("artifactReview.review.summaryPlaceholder")}
          className="h-8 min-w-[160px] flex-1 text-[12px]"
        />
        <Button
          size="sm"
          variant="primary"
          data-testid="w10-submit-review-btn"
          disabled={isLocked || busy !== null}
          onClick={() => void handleSubmitReview()}
        >
          {busy === "review" ? t("artifactReview.review.submitting") : t("artifactReview.review.submitBtn")}
        </Button>
        <Button
          size="sm"
          variant="outline"
          data-testid="w10-grant-consent-btn"
          disabled={isLocked || busy !== null}
          onClick={() => void handleGrantConsent()}
        >
          <CheckCircle2 className="h-3.5 w-3.5" />
          <span>{busy === "consent" ? t("artifactReview.review.consenting") : t("artifactReview.review.consentBtn")}</span>
        </Button>
      </div>

      <div data-testid="w10-review-list" className="flex flex-col gap-1.5">
        {detail.reviews.length === 0 ? (
          <div className="rounded-[var(--ai4j-radius-md)] border border-dashed border-[var(--ai4j-border-default)] px-3 py-2.5 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("artifactReview.review.noReviews")}
          </div>
        ) : (
          detail.reviews.map((rev) => (
            <div
              key={rev.reviewId}
              className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px]"
            >
              <div className="min-w-0 flex-1">
                <div className="flex items-center gap-2">
                  <span className="font-mono font-medium text-[var(--ai4j-text-primary)]">
                    {formatActorLabel(rev.reviewer)}
                  </span>
                  <VerdictBadge verdict={rev.verdict} />
                </div>
                {rev.findingsSummary && (
                  <div className="mt-0.5 truncate text-[var(--ai4j-text-secondary)]">{rev.findingsSummary}</div>
                )}
              </div>
            </div>
          ))
        )}
      </div>
    </section>
  )
}

function VerdictBadge({ verdict }: { verdict: string }) {
  const upper = (verdict || "").toUpperCase()
  if (upper === "APPROVED") return <Badge variant="emerald">{upper}</Badge>
  if (upper === "CHANGES_REQUESTED") return <Badge variant="amber">{upper}</Badge>
  if (upper === "DISMISSED" || upper === "REJECTED") return <Badge variant="rose">{upper}</Badge>
  return <Badge variant="default">{upper || "-"}</Badge>
}
