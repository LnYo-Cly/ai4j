import {
  AlertTriangle, CheckCircle2, ChevronDown, ChevronRight, ExternalLink, FileDiff, GitCommit,
  GitPullRequest, Loader2, RefreshCw, ShieldCheck, X,
} from "lucide-react"
import { Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  type ArtifactReviewClient, type SubmissionDetailResponse, type SubmissionDiffResponse, formatShortDigest,
} from "@/api/artifactReviewClient"
import { PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { ControlReceiptList } from "@/components/workbench/ControlReceiptList"
import type { CenterControlReceipt } from "@/lib/centerControlReceipts"
import { formatActorIdentity } from "@/lib/identityCard"
import {
  buildFullDiffUrl, deriveConsentAvailability, formatDiffByteCount, parseUnifiedDiffFiles,
  partitionReviewDiffFiles, resolveMergeStateGuidance, resolveReviewDiffTruncation,
  type ReviewDiffFile,
} from "@/lib/reviewDiffModel"
import { cn } from "@/lib/utils"

export interface SubmissionReviewDrawerProps {
  open: boolean
  taskId?: string | null
  submissionId?: string | null
  taskTitle?: string | null
  profileName?: string | null
  reviewClient: ArtifactReviewClient | null
  receipts?: ReadonlyArray<CenterControlReceipt>
  initialDetail?: SubmissionDetailResponse | null
  initialDiff?: SubmissionDiffResponse | null
  onClose: () => void
  onRefresh?: () => Promise<void> | void
  onToast?: (msg: string) => void
  onError?: (err: unknown) => void
}

const errMsg = (err: unknown): string => (err instanceof Error ? err.message : String(err))

function verdictVariant(verdict?: string | null): "emerald" | "amber" | "rose" | "default" {
  const upper = (verdict || "").toUpperCase()
  if (upper === "APPROVED") return "emerald"
  if (upper === "CHANGES_REQUESTED") return "amber"
  if (upper === "DISMISSED" || upper === "REJECTED") return "rose"
  return "default"
}

function DiffFileBlock({ file, diffStyle }: { file: ReviewDiffFile; diffStyle: "unified" | "split" }) {
  return (
    <div data-testid={`review-file-${file.path}`} className="overflow-hidden rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]">
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-xs">
        <span className="flex min-w-0 items-center gap-1.5 font-mono text-[var(--ai4j-text-primary)]">
          <FileDiff className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
          <span className="truncate">{file.path}</span>
        </span>
        <span className="shrink-0 font-mono tabular-nums text-[var(--ai4j-text-dim)]">
          <span className="text-emerald-600 dark:text-emerald-400">+{file.added}</span>{" "}
          <span className="text-rose-600 dark:text-rose-400">-{file.removed}</span>
        </span>
      </div>
      {file.binary ? (
        <div className="px-3 py-2 text-xs text-[var(--ai4j-text-muted)]">BINARY</div>
      ) : (
        <div className="max-h-96 overflow-auto">
          <Suspense fallback={<pre className="m-0 overflow-x-auto px-3 py-2 font-mono text-xs text-[var(--ai4j-text-secondary)]">{file.patch}</pre>}>
            <PierreDiffSurface patch={file.patch} fileName={file.path} diffStyle={diffStyle} wrap={false} />
          </Suspense>
        </div>
      )}
    </div>
  )
}

export function SubmissionReviewDrawer({
  open, taskId = null, submissionId = null, taskTitle = null, profileName = null,
  reviewClient, receipts = [], initialDetail = null, initialDiff = null, onClose, onRefresh, onToast, onError,
}: SubmissionReviewDrawerProps) {
  const { t } = useTranslation()
  const [detail, setDetail] = useState<SubmissionDetailResponse | null>(initialDetail)
  const [diff, setDiff] = useState<SubmissionDiffResponse | null>(initialDiff)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [diffStyle, setDiffStyle] = useState<"unified" | "split">("unified")
  const [showCollapsed, setShowCollapsed] = useState(false)
  const [activeSubmissionId, setActiveSubmissionId] = useState<string | null>(submissionId)
  const reqSeqRef = useRef(0)
  const onErrorRef = useRef(onError)
  onErrorRef.current = onError

  useEffect(() => {
    setActiveSubmissionId(submissionId)
    setShowCollapsed(false)
    setError(null)
  }, [submissionId, taskId, open])

  const load = useCallback(async (targetSubId?: string | null) => {
    if (!reviewClient) { setDetail(null); setDiff(null); setError("REVIEW_CLIENT_MISSING"); return }
    const seq = ++reqSeqRef.current
    setLoading(true)
    setError(null)
    try {
      let subId = (targetSubId ?? activeSubmissionId ?? submissionId ?? "").trim()
      if (!subId && taskId) {
        const list = await reviewClient.listTaskSubmissions(taskId)
        subId = list.currentSubmissionId || list.submissions?.[list.submissions.length - 1]?.submissionId || ""
      }
      if (!subId) { setDetail(null); setDiff(null); return }
      const [nextDetail, nextDiff] = await Promise.all([
        reviewClient.getSubmission(subId),
        reviewClient.getSubmissionDiff(subId).catch(() => null),
      ])
      if (reqSeqRef.current !== seq) return
      setDetail(nextDetail)
      setDiff(nextDiff)
      setActiveSubmissionId(nextDetail.submissionId || subId)
    } catch (err) {
      if (reqSeqRef.current !== seq) return
      setError(errMsg(err))
      onErrorRef.current?.(err)
    } finally {
      if (reqSeqRef.current === seq) setLoading(false)
    }
  }, [activeSubmissionId, reviewClient, submissionId, taskId])

  useEffect(() => {
    if (!open) return
    void load(submissionId)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, submissionId, taskId, reviewClient])

  useEffect(() => {
    if (!open || typeof window === "undefined") return
    const onKeyDown = (e: KeyboardEvent) => { if (e.key === "Escape") onClose() }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [open, onClose])

  const files = useMemo(() => parseUnifiedDiffFiles(diff?.diffText), [diff?.diffText])
  const partitioned = useMemo(() => partitionReviewDiffFiles(files), [files])
  const truncation = useMemo(() => resolveReviewDiffTruncation(diff), [diff])
  const mergeGuidance = useMemo(() => resolveMergeStateGuidance(detail?.mergeStateStatus), [detail?.mergeStateStatus])
  const consent = useMemo(() => deriveConsentAvailability(detail), [detail])
  const fullDiffUrl = useMemo(() => buildFullDiffUrl(detail?.prUrl), [detail?.prUrl])
  const hasApprovedConsent = Boolean(detail?.consents?.some((c) => c.approved))

  const runBusy = async (key: string, fn: () => Promise<void>, successMsg?: string) => {
    setBusy(key)
    setError(null)
    try {
      await fn()
      if (successMsg) onToast?.(successMsg)
    } catch (err) {
      setError(errMsg(err))
      onErrorRef.current?.(err)
    } finally {
      setBusy(null)
    }
  }

  const handleSyncPullRequest = () => void runBusy("sync-pr", async () => {
    await load(activeSubmissionId)
    await onRefresh?.()
  }, t("transparentHub.review.syncPrToast"))

  const handleSyncLatest = () => void runBusy("sync-latest", async () => {
    if (!reviewClient || !taskId) return
    const res = await reviewClient.syncLatestCommitAndResubmit(taskId, { currentSubmissionId: detail?.submissionId })
    onToast?.(res.alreadyDispatched
      ? t("transparentHub.review.syncLatestAlreadyDispatched", { version: res.submissionVersion })
      : t("transparentHub.review.syncLatestReviewToast", { version: res.submissionVersion }))
    await load(res.submissionId)
    await onRefresh?.()
  })

  const handleGrantConsent = () => void runBusy("consent", async () => {
    if (!reviewClient || !detail) return
    await reviewClient.grantConsent(detail.submissionId, {
      approved: true,
      expectedSubmissionVersion: detail.submissionVersion,
      submissionDigest: detail.submissionDigest || undefined,
    })
    await load(detail.submissionId)
    await onRefresh?.()
  }, t("transparentHub.review.consentToast"))

  const handleComplete = () => void runBusy("complete", async () => {
    if (!reviewClient || !detail) return
    await reviewClient.completeTask(detail.taskId, {
      submissionId: detail.submissionId,
      expectedSubmissionVersion: detail.submissionVersion,
      submissionDigest: detail.submissionDigest || undefined,
    })
    await load(detail.submissionId)
    await onRefresh?.()
    onToast?.(t("transparentHub.review.completeToast", { taskId: detail.taskId }))
  })

  if (!open) return null

  const rejectedReasons = truncation.reasons.map((reason) => {
    const upper = reason.toUpperCase()
    if (upper.includes("LINE")) return t("transparentHub.review.truncationReasonLines")
    if (upper.includes("BYTE")) return t("transparentHub.review.truncationReasonBytes")
    return reason
  })
  const maxDiffMb = (truncation.maxDiffBytes / (1024 * 1024)).toFixed(0)

  return (
    <div data-testid="submission-review-drawer" role="dialog" aria-label={t("transparentHub.review.title")} className="fixed inset-0 z-[var(--ai4j-z-dialog,105)] flex justify-end bg-black/35">
      <div className="flex h-full w-full max-w-[760px] flex-col overflow-hidden border-l border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] shadow-[var(--ai4j-shadow-lg)]">
        <header className="flex shrink-0 items-start justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-3">
          <div className="min-w-0">
            <h2 className="truncate text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{taskTitle || detail?.taskId || taskId || t("transparentHub.review.title")}</h2>
            <div className="mt-0.5 flex flex-wrap items-center gap-2 text-xs text-[var(--ai4j-text-muted)]">
              <span>{t("transparentHub.review.title")}</span>
              {detail && <span data-testid="review-version-badge" className="font-mono">{t("transparentHub.review.subtitle", { version: detail.submissionVersion, digest: formatShortDigest(detail.submissionDigest) })}</span>}
              {profileName && <Badge variant="blue">{profileName}</Badge>}
            </div>
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            <Button size="sm" variant="outline" data-testid="review-sync-pr-btn" disabled={busy !== null || !detail} onClick={handleSyncPullRequest}>
              <RefreshCw className={cn("h-3.5 w-3.5", busy === "sync-pr" && "animate-spin")} />
              <span>{busy === "sync-pr" ? t("transparentHub.review.syncingPr") : t("transparentHub.review.syncPr")}</span>
            </Button>
            <Button size="sm" variant="outline" data-testid="review-sync-latest-btn" disabled={busy !== null || !detail || !taskId} onClick={handleSyncLatest}>
              <GitCommit className="h-3.5 w-3.5" />
              <span>{busy === "sync-latest" ? t("transparentHub.review.syncingLatestReview") : t("transparentHub.review.syncLatestReview")}</span>
            </Button>
            <Button size="icon-sm" variant="ghost" data-testid="review-drawer-close" aria-label={t("transparentHub.review.close")} onClick={onClose}>
              <X className="h-4 w-4" />
            </Button>
          </div>
        </header>

        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-4 py-3">
          {loading && !detail && (
            <div className="flex items-center gap-2 text-xs text-[var(--ai4j-text-muted)]"><Loader2 className="h-3.5 w-3.5 animate-spin" /><span>{t("transparentHub.review.loading")}</span></div>
          )}
          {error && (
            <div data-testid="review-error-banner" role="alert" className="flex items-center gap-2 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-xs font-medium text-[var(--ai4j-danger)]">
              <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
              <span>{t("transparentHub.review.error", { message: error })}</span>
            </div>
          )}

          {detail && (
            <>
              <section data-testid="review-pr-section" className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className="flex items-center gap-1.5 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                    <GitPullRequest className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
                    <span>{t("transparentHub.review.pushTitle")}</span>
                  </h3>
                  {detail.prUrl ? (
                    <a data-testid="review-pr-link" href={detail.prUrl} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1 text-xs font-medium text-[var(--ai4j-accent)] hover:underline">
                      <span>{t("transparentHub.review.prLink")}</span><ExternalLink className="h-3 w-3" />
                    </a>
                  ) : (
                    <span data-testid="review-pr-missing" className="text-xs text-[var(--ai4j-text-dim)]">{t("transparentHub.review.noGithubLink")}</span>
                  )}
                </div>
                <div className="grid grid-cols-2 gap-2 text-xs sm:grid-cols-4">
                  <div><div className="text-[var(--ai4j-text-dim)]">{t("transparentHub.review.headCommit")}</div><div data-testid="review-head-commit" className="truncate font-mono text-[var(--ai4j-text-primary)]">{detail.headCommitSha || detail.commitSha || "-"}</div></div>
                  <div><div className="text-[var(--ai4j-text-dim)]">{t("transparentHub.review.baseCommit")}</div><div data-testid="review-base-commit" className="truncate font-mono text-[var(--ai4j-text-primary)]">{detail.baseCommitSha || "-"}</div></div>
                  <div><div className="text-[var(--ai4j-text-dim)]">{t("transparentHub.review.ciStatus")}</div><div data-testid="review-ci-status" className="truncate font-mono text-[var(--ai4j-text-primary)]">{detail.ciStatus || "-"}</div></div>
                  <div>
                    <div className="text-[var(--ai4j-text-dim)]">{t("transparentHub.review.mergeState")}</div>
                    <div data-testid="review-merge-state" className="flex items-center gap-1.5">
                      <Badge variant={mergeGuidance.variant} className="font-mono">{mergeGuidance.state}</Badge>
                      <span className={cn("truncate", mergeGuidance.requiresRebase ? "font-medium text-amber-700 dark:text-amber-300" : "text-[var(--ai4j-text-muted)]")}>{t(mergeGuidance.labelKey)}</span>
                    </div>
                  </div>
                </div>
                {mergeGuidance.requiresRebase && (
                  <div data-testid="review-rebase-hint" role="status" className="flex items-center gap-1.5 rounded-md border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-2.5 py-1.5 text-xs font-medium text-[var(--ai4j-warning)]">
                    <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                    <span>{t(mergeGuidance.labelKey)}</span>
                  </div>
                )}
              </section>

              {truncation.truncated && (
                <section data-testid="review-diff-truncated" role="status" className="space-y-1 rounded-xl border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] p-3 text-xs text-[var(--ai4j-warning)]">
                  <div className="flex items-center gap-1.5 font-semibold">
                    <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                    <span>{t("transparentHub.review.truncatedTitle", { lines: truncation.maxDiffLines, mb: maxDiffMb })}</span>
                  </div>
                  <div data-testid="review-diff-truncated-detail">
                    {t("transparentHub.review.truncatedDetail", { originalLines: truncation.originalLineCount ?? "-", returnedLines: diff?.returnedLineCount ?? "-" })}
                  </div>
                  {rejectedReasons.length > 0 && <div className="font-mono">{rejectedReasons.join(" · ")}</div>}
                  <div className="flex flex-wrap items-center gap-2 pt-1">
                    {fullDiffUrl ? (
                      <a data-testid="review-full-diff-link" href={fullDiffUrl} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1 font-medium text-[var(--ai4j-accent)] hover:underline">
                        <span>{t("transparentHub.review.fullDiffLink")}</span><ExternalLink className="h-3 w-3" />
                      </a>
                    ) : <span>{t("transparentHub.review.noGithubLink")}</span>}
                  </div>
                </section>
              )}

              <section data-testid="review-diff-section" className="space-y-2">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-1.5 text-xs text-[var(--ai4j-text-muted)]">
                    <span>{t("transparentHub.review.evidenceTitle")}</span>
                    <span className="font-mono tabular-nums">{diff?.fromVersion ?? "-"} → {diff?.toVersion ?? "-"}</span>
                    {truncation.binarySkipped && <Badge variant="amber" data-testid="review-binary-skipped">{t("transparentHub.review.binarySkipped", { count: diff?.binaryArtifactsSkipped?.length ?? 0 })}</Badge>}
                  </div>
                  <div className="inline-flex items-center rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
                    {(["unified", "split"] as const).map((mode) => (
                      <button key={mode} type="button" data-testid={`review-diff-mode-${mode}`} data-active={diffStyle === mode ? "true" : undefined} onClick={() => setDiffStyle(mode)} className={cn("rounded-md px-2 py-0.5 text-xs transition-colors cursor-pointer", diffStyle === mode ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)]")}>
                        {t(mode === "unified" ? "transparentHub.review.unified" : "transparentHub.review.split")}
                      </button>
                    ))}
                  </div>
                </div>
                {files.length === 0 ? (
                  <div data-testid="review-diff-empty" className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] px-3 py-4 text-xs text-[var(--ai4j-text-muted)]">{t("transparentHub.review.noDiff")}</div>
                ) : (
                  <div className="space-y-2">
                    {partitioned.primary.map((file) => <DiffFileBlock key={file.path} file={file} diffStyle={diffStyle} />)}
                    {partitioned.collapsed.length > 0 && (
                      <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
                        <button type="button" data-testid="review-collapsed-toggle" aria-expanded={showCollapsed} onClick={() => setShowCollapsed((v) => !v)} className="flex w-full cursor-pointer items-center justify-between gap-2 px-3 py-2 text-left text-xs text-[var(--ai4j-text-secondary)]">
                          <span className="flex items-center gap-1.5">
                            {showCollapsed ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                            <span>{t("transparentHub.review.collapsedFiles", { count: partitioned.collapsed.length })}</span>
                          </span>
                          <span className="text-[var(--ai4j-text-dim)]">{showCollapsed ? t("transparentHub.review.collapseFiles") : t("transparentHub.review.expandCollapsed")}</span>
                        </button>
                        {showCollapsed && <div className="space-y-2 border-t border-[var(--ai4j-border-subtle)] p-2">{partitioned.collapsed.map((file) => <DiffFileBlock key={file.path} file={file} diffStyle={diffStyle} />)}</div>}
                      </div>
                    )}
                  </div>
                )}
              </section>

              <section data-testid="review-evidence-section" className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3">
                <h3 className="text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{t("transparentHub.review.evidenceTitle")}</h3>
                <div className="text-xs text-[var(--ai4j-text-muted)]">{t("transparentHub.review.completionClaim")}</div>
                <div className="text-[13px] text-[var(--ai4j-text-secondary)]">{detail.completionClaim || t("transparentHub.review.claimMissing")}</div>
                {detail.verificationNotes && (
                  <>
                    <div className="text-xs text-[var(--ai4j-text-muted)]">{t("transparentHub.review.verificationNotes")}</div>
                    <pre className="m-0 whitespace-pre-wrap rounded-lg bg-[var(--ai4j-surface-0)] px-2.5 py-2 font-mono text-xs text-[var(--ai4j-text-secondary)]">{detail.verificationNotes}</pre>
                  </>
                )}
                {detail.artifacts.length === 0 ? (
                  <div className="text-xs text-[var(--ai4j-text-dim)]">{t("transparentHub.review.evidenceEmpty")}</div>
                ) : (
                  <ul data-testid="review-artifact-list" className="space-y-1 text-xs">
                    {detail.artifacts.map((art) => (
                      <li key={art.artifactId} className="flex items-center justify-between gap-2 rounded-md bg-[var(--ai4j-surface-0)] px-2.5 py-1.5">
                        <span className="min-w-0 truncate font-mono text-[var(--ai4j-text-primary)]">{art.name}</span>
                        <span className="flex shrink-0 items-center gap-1.5 text-[var(--ai4j-text-muted)]">
                          <Badge variant="outline">{art.availabilityScope}</Badge>
                          <span className="font-mono tabular-nums">{formatDiffByteCount(art.sizeBytes)}</span>
                        </span>
                      </li>
                    ))}
                  </ul>
                )}
              </section>

              <section data-testid="review-independent-section" className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3">
                <h3 className="flex items-center gap-1.5 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                  <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
                  <span>{t("transparentHub.review.reviewReportTitle")}</span>
                </h3>
                {detail.reviews.length === 0 ? (
                  <div className="text-xs text-[var(--ai4j-text-muted)]">{t("transparentHub.review.noReviews")}</div>
                ) : (
                  <ul data-testid="review-independent-list" className="space-y-1.5">
                    {detail.reviews.map((rev) => (
                      <li key={rev.reviewId} data-testid={`review-verdict-${rev.reviewId}`} className="rounded-lg bg-[var(--ai4j-surface-0)] px-2.5 py-2 text-xs">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <span className="font-medium text-[var(--ai4j-text-primary)]">{formatActorIdentity(rev.reviewer)}</span>
                          <Badge variant={verdictVariant(rev.verdict)} className="font-mono">{String(rev.verdict || "").toUpperCase()}</Badge>
                        </div>
                        {rev.findingsSummary && <div className="mt-1 text-[var(--ai4j-text-secondary)]">{rev.findingsSummary}</div>}
                      </li>
                    ))}
                  </ul>
                )}
              </section>

              <section data-testid="review-owner-consent-section" className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className="flex items-center gap-1.5 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                    <CheckCircle2 className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
                    <span>{t("transparentHub.review.ownerConsentTitle")}</span>
                  </h3>
                  {consent.alreadyConsented && <Badge variant="emerald" data-testid="review-consented-badge">{t("transparentHub.review.consentedBadge")}</Badge>}
                </div>
                <p className="text-xs text-[var(--ai4j-text-muted)]">{t("transparentHub.review.ownerConsentDesc")}</p>
                {detail.submissionDigest && (
                  <div data-testid="review-pinned-digest" className="font-mono text-xs text-[var(--ai4j-text-secondary)]">{t("transparentHub.review.pinnedDigest", { digest: detail.submissionDigest })}</div>
                )}
                {!consent.canConsent && !consent.alreadyConsented && consent.reasonKey && (
                  <div data-testid="review-consent-blocked-reason" role="status" className="rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 text-xs text-[var(--ai4j-text-muted)]">{t(consent.reasonKey)}</div>
                )}
                <div className="flex flex-wrap items-center gap-2">
                  <Button size="sm" variant="primary" data-testid="review-consent-btn" disabled={!consent.canConsent || busy !== null} onClick={handleGrantConsent}>
                    {busy === "consent" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <CheckCircle2 className="h-3.5 w-3.5" />}
                    <span>{busy === "consent" ? t("transparentHub.review.consenting") : t("transparentHub.review.consentBtn")}</span>
                  </Button>
                  <Button size="sm" variant="outline" data-testid="review-complete-btn" disabled={!hasApprovedConsent || detail.completed || !detail.isCurrentSubmission || busy !== null} onClick={handleComplete}>
                    {busy === "complete" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <CheckCircle2 className="h-3.5 w-3.5" />}
                    <span>{busy === "complete" ? t("transparentHub.review.completing") : t("transparentHub.review.completeBtn")}</span>
                  </Button>
                </div>
              </section>
            </>
          )}

          {receipts.length > 0 && (
            <section data-testid="review-receipts-section" className="space-y-1.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3">
              <h3 className="text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{t("transparentHub.receipt.title")}</h3>
              <ControlReceiptList receipts={receipts} testIdPrefix="review-receipt" />
            </section>
          )}
        </div>
      </div>
    </div>
  )
}
