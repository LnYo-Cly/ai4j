import { History, RefreshCw } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  type ArtifactReviewClient,
  type SubmissionDetailResponse,
  type SubmissionDiffResponse,
  type SubmissionVersionSummary,
  formatActorLabel,
  formatShortDigest,
} from "@/api/artifactReviewClient"
import type { CenterTaskRecord } from "@/api/centerTypes"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { ArtifactAvailabilityList } from "./ArtifactAvailabilityList"
import { GateWitnessCompletionPanel } from "./GateWitnessCompletionPanel"
import { IndependentReviewCard } from "./IndependentReviewCard"

export interface VersionedSubmissionWorkbenchProps {
  client: ArtifactReviewClient
  tasks: CenterTaskRecord[]
  initialDetail?: SubmissionDetailResponse | null
  initialDiff?: SubmissionDiffResponse | null
  onRefreshCenter: () => Promise<void> | void
  onToast: (msg: string) => void
  onError: (err: unknown, entityId?: string | null) => void
}

export function VersionedSubmissionWorkbench({
  client,
  tasks,
  initialDetail = null,
  initialDiff = null,
  onRefreshCenter,
  onToast,
  onError,
}: VersionedSubmissionWorkbenchProps) {
  const { t } = useTranslation()
  const reviewableTasks = useMemo(
    () => tasks.filter((item) => Boolean(item.submissionId) || (item.status || "").toUpperCase() === "IN_REVIEW" || (item.status || "").toUpperCase() === "DONE"),
    [tasks],
  )
  const [selectedTaskId, setSelectedTaskId] = useState<string>(() => initialDetail?.taskId || reviewableTasks[0]?.taskId || "")
  const [versions, setVersions] = useState<SubmissionVersionSummary[]>(() => initialDetail?.versions ?? [])
  const [selectedSubId, setSelectedSubId] = useState<string>(() => initialDetail?.submissionId || reviewableTasks[0]?.submissionId || "")
  const [detail, setDetail] = useState<SubmissionDetailResponse | null>(initialDetail)
  const [diff, setDiff] = useState<SubmissionDiffResponse | null>(initialDiff)
  const [loading, setLoading] = useState(false)
  const skipInitialTaskFetchRef = useRef<string | null>(initialDetail ? initialDetail.taskId : null)
  const requestSeqRef = useRef(0)
  const onErrorRef = useRef(onError)
  onErrorRef.current = onError

  useEffect(() => {
    if (!selectedTaskId && reviewableTasks.length > 0) {
      setSelectedTaskId(reviewableTasks[0].taskId)
    }
  }, [reviewableTasks, selectedTaskId])

  const loadSubmissionById = useCallback(async (submissionId: string) => {
    const reqSeq = ++requestSeqRef.current
    if (!submissionId) {
      setDetail(null)
      setDiff(null)
      return
    }
    setLoading(true)
    try {
      const [nextDetail, nextDiff] = await Promise.all([
        client.getSubmission(submissionId),
        client.getSubmissionDiff(submissionId).catch(() => null),
      ])
      if (requestSeqRef.current !== reqSeq) return
      setDetail(nextDetail)
      setDiff(nextDiff)
      setVersions(nextDetail.versions ?? [])
      setSelectedSubId(nextDetail.submissionId)
    } catch (err) {
      if (requestSeqRef.current === reqSeq) onErrorRef.current(err, submissionId)
    } finally {
      if (requestSeqRef.current === reqSeq) setLoading(false)
    }
  }, [client])

  const loadTaskSubmissions = useCallback(async (taskId: string) => {
    const reqSeq = ++requestSeqRef.current
    if (!taskId) {
      setVersions([])
      setDetail(null)
      setDiff(null)
      return
    }
    setLoading(true)
    try {
      const res = await client.listTaskSubmissions(taskId)
      if (requestSeqRef.current !== reqSeq) return
      const list = res.submissions ?? []
      setVersions(list)
      const target = res.currentSubmissionId || list[list.length - 1]?.submissionId || ""
      setSelectedSubId(target)
      if (target) {
        const [nextDetail, nextDiff] = await Promise.all([
          client.getSubmission(target),
          client.getSubmissionDiff(target).catch(() => null),
        ])
        if (requestSeqRef.current !== reqSeq) return
        setDetail(nextDetail)
        setDiff(nextDiff)
      } else {
        setDetail(null)
        setDiff(null)
      }
    } catch (err) {
      if (requestSeqRef.current === reqSeq) onErrorRef.current(err, taskId)
    } finally {
      if (requestSeqRef.current === reqSeq) setLoading(false)
    }
  }, [client])

  useEffect(() => {
    if (!selectedTaskId) {
      setVersions([])
      setDetail(null)
      setDiff(null)
      return
    }
    if (skipInitialTaskFetchRef.current === selectedTaskId) {
      skipInitialTaskFetchRef.current = null
      return
    }
    void loadTaskSubmissions(selectedTaskId)
  }, [selectedTaskId, loadTaskSubmissions])

  const handleReload = useCallback(async () => {
    if (selectedSubId) {
      await loadSubmissionById(selectedSubId)
    } else if (selectedTaskId) {
      await loadTaskSubmissions(selectedTaskId)
    }
    await onRefreshCenter()
  }, [selectedSubId, selectedTaskId, loadSubmissionById, loadTaskSubmissions, onRefreshCenter])

  return (
    <div
      data-testid="w10-versioned-workbench"
      className="flex flex-col gap-3 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
            <History className="h-4 w-4 text-[var(--ai4j-text-secondary)]" />
            <span>{t("artifactReview.title")}</span>
          </h3>
          {reviewableTasks.length > 0 && (
            <select
              data-testid="w10-task-select"
              aria-label={t("artifactReview.taskLabel")}
              value={selectedTaskId}
              onChange={(e) => setSelectedTaskId(e.target.value)}
              className="h-8 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 font-mono text-[12px] text-[var(--ai4j-text-primary)]"
            >
              {reviewableTasks.map((task) => (
                <option key={task.taskId} value={task.taskId}>
                  {task.taskId} · {task.title}
                </option>
              ))}
            </select>
          )}
        </div>
        <Button
          size="sm"
          variant="outline"
          data-testid="w10-refresh-btn"
          disabled={loading || !selectedTaskId}
          onClick={() => void handleReload()}
        >
          <RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} />
          <span>{t("artifactReview.refreshBtn")}</span>
        </Button>
      </div>

      {reviewableTasks.length === 0 && !detail ? (
        <div className="rounded-[var(--ai4j-radius-md)] border border-dashed border-[var(--ai4j-border-default)] px-3 py-4 text-[12px] text-[var(--ai4j-text-muted)]">
          {t("artifactReview.noTasks")}
        </div>
      ) : loading && !detail ? (
        <div className="px-1 py-2 text-[12px] text-[var(--ai4j-text-muted)]">{t("artifactReview.loading")}</div>
      ) : !detail ? (
        <div className="rounded-[var(--ai4j-radius-md)] border border-dashed border-[var(--ai4j-border-default)] px-3 py-4 text-[12px] text-[var(--ai4j-text-muted)]">
          {t("artifactReview.noSubmissions")}
        </div>
      ) : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-3 py-2">
            <div data-testid="w10-version-tabs" className="flex flex-wrap items-center gap-1.5">
              {versions.map((ver) => {
                const active = ver.submissionId === detail.submissionId
                return (
                  <button
                    key={ver.submissionId}
                    type="button"
                    data-testid={`w10-version-tab-v${ver.submissionVersion}`}
                    onClick={() => void loadSubmissionById(ver.submissionId)}
                    className={`inline-flex h-7 items-center gap-1 rounded-[var(--ai4j-radius-sm)] border px-2 font-mono text-[12px] font-medium tabular-nums transition-colors duration-200 cursor-pointer ${
                      active
                        ? "border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-primary)]"
                        : "border-[var(--ai4j-border-subtle)] bg-transparent text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"
                    }`}
                  >
                    <span>{t("artifactReview.version.badge", { version: ver.submissionVersion })}</span>
                  </button>
                )
              })}
              {detail.completed ? (
                <Badge data-testid="w10-completed-version-badge" variant="emerald">
                  {t("artifactReview.version.completed")}
                </Badge>
              ) : detail.isCurrentSubmission ? (
                <Badge data-testid="w10-current-version-badge" variant="blue">
                  {t("artifactReview.version.current")}
                </Badge>
              ) : (
                <Badge data-testid="w10-readonly-version-badge" variant="outline">
                  {t("artifactReview.version.readonly")}
                </Badge>
              )}
            </div>
            <div className="flex flex-wrap items-center gap-3 font-mono text-[12px] text-[var(--ai4j-text-muted)]">
              <span data-testid="w10-submission-digest">
                {t("artifactReview.version.digest", { digest: formatShortDigest(detail.submissionDigest) })}
              </span>
              <span>
                {t("artifactReview.version.submitter", { actor: formatActorLabel(detail.submitter) })}
              </span>
            </div>
          </div>

          <div className="grid grid-cols-1 gap-3 lg:grid-cols-2">
            <ArtifactAvailabilityList
              key={`artifacts:${detail.taskId}:${detail.submissionId}`}
              client={client}
              artifacts={detail.artifacts ?? []}
              diff={diff}
              onToast={onToast}
              onError={(err) => onError(err, detail.submissionId)}
            />
            <div className="flex flex-col gap-3">
              <IndependentReviewCard
                key={`review:${detail.taskId}:${detail.submissionId}`}
                client={client}
                detail={detail}
                onSelectVersion={(subId) => void loadSubmissionById(subId)}
                onReload={handleReload}
                onToast={onToast}
                onError={(err) => onError(err, detail.submissionId)}
              />
              <GateWitnessCompletionPanel
                key={`completion:${detail.taskId}:${detail.submissionId}`}
                client={client}
                detail={detail}
                onReload={handleReload}
                onToast={onToast}
                onError={(err) => onError(err, detail.taskId)}
              />
            </div>
          </div>
        </>
      )}
    </div>
  )
}
