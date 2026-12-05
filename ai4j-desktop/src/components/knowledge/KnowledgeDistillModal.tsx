import {
  AlertTriangle,
  BookOpen,
  CheckCircle2,
  Loader2,
  ShieldAlert,
  Sparkles,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV2ApiClient } from "@/api/knowledgeV2Client"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { useImeGuard } from "@/hooks/useImeGuard"
import {
  applyDistillEntitiesDrafts,
  buildDistillEntitiesDraftMap,
  chatTurnsToDistillTurns,
  filterSelectedDistillCandidates,
  filterWritableDatasets,
  parseCommaList,
  prepareDistillCandidatesForApproval,
} from "@/lib/knowledgeV2Utils"
import { cn } from "@/lib/utils"
import type { ChatTurn } from "@/types"
import type { DatasetView } from "@/types/knowledge"
import type {
  DistillCandidateView,
  DistillCommitResponse,
  DistillPreviewResponse,
} from "@/types/knowledgeV2"

type DistillScopeOption = "all" | "3" | "5" | "10"

export function shouldShowDistillEmptyHint(writableDatasetCount: number, candidateCount: number): boolean {
  return writableDatasetCount > 0 && candidateCount === 0
}

export interface KnowledgeDistillBodyProps {
  kbV2Client: KnowledgeV2ApiClient
  datasets: DatasetView[]
  defaultDatasetId?: string | null
  sessionId: string | null
  turns: ChatTurn[]
  initialPreview?: DistillPreviewResponse | null
  initialError?: string | null
  onCommitted: (res: DistillCommitResponse, datasetName: string) => Promise<void>
  onClose: () => void
}

export function KnowledgeDistillBody({
  kbV2Client,
  datasets,
  defaultDatasetId,
  sessionId,
  turns,
  initialPreview = null,
  initialError = null,
  onCommitted,
  onClose,
}: KnowledgeDistillBodyProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const writableDatasets = useMemo(() => filterWritableDatasets(datasets), [datasets])
  const distillTurns = useMemo(() => chatTurnsToDistillTurns(turns), [turns])

  const [targetDatasetId, setTargetDatasetId] = useState<string>(() => {
    if (defaultDatasetId && writableDatasets.some((d) => d.id === defaultDatasetId)) {
      return defaultDatasetId
    }
    return writableDatasets[0]?.id || ""
  })
  const [scope, setScope] = useState<DistillScopeOption>("all")
  const [extracting, setExtracting] = useState(false)
  const [committing, setCommitting] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(initialError)
  const [previewMeta, setPreviewMeta] = useState<{
    analyzedTurnCount: number
    datasetName: string
  } | null>(() =>
    initialPreview
      ? {
          analyzedTurnCount: initialPreview.analyzedTurnCount,
          datasetName: initialPreview.datasetName,
        }
      : null,
  )
  const [candidates, setCandidates] = useState<DistillCandidateView[]>(() =>
    initialPreview ? prepareDistillCandidatesForApproval(initialPreview.candidates) : [],
  )
  const [entitiesDrafts, setEntitiesDrafts] = useState<Record<string, string>>(() =>
    buildDistillEntitiesDraftMap(
      initialPreview ? prepareDistillCandidatesForApproval(initialPreview.candidates) : [],
    ),
  )
  const [commitBanner, setCommitBanner] = useState<string | null>(null)

  useEffect(() => {
    if (!targetDatasetId && writableDatasets.length > 0) {
      setTargetDatasetId(writableDatasets[0].id)
    } else if (targetDatasetId && !writableDatasets.some((d) => d.id === targetDatasetId)) {
      setTargetDatasetId(writableDatasets[0]?.id || "")
    }
  }, [targetDatasetId, writableDatasets])

  const selectedCandidates = useMemo(
    () => filterSelectedDistillCandidates(candidates),
    [candidates],
  )

  const activeDatasetName =
    writableDatasets.find((d) => d.id === targetDatasetId)?.name ||
    previewMeta?.datasetName ||
    targetDatasetId

  const updateCandidate = (candidateId: string, patch: Partial<DistillCandidateView>) => {
    setCandidates((prev) =>
      prev.map((c) => (c.candidateId === candidateId ? { ...c, ...patch } : c)),
    )
    setErrorMsg(null)
  }

  const handleExtract = async () => {
    if (!targetDatasetId || extracting) return
    setExtracting(true)
    setErrorMsg(null)
    setCommitBanner(null)
    try {
      const resp = await kbV2Client.previewDistill({
        sessionId: sessionId || undefined,
        datasetId: targetDatasetId,
        lastNTurns: scope === "all" ? undefined : Number(scope),
        maxCandidates: 5,
        turns: distillTurns.length > 0 ? distillTurns : undefined,
      })
      setPreviewMeta({
        analyzedTurnCount: resp.analyzedTurnCount,
        datasetName: resp.datasetName,
      })
      const prepared = prepareDistillCandidatesForApproval(resp.candidates || [])
      setCandidates(prepared)
      setEntitiesDrafts(buildDistillEntitiesDraftMap(prepared))
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setExtracting(false)
    }
  }

  const handleCommit = async () => {
    const resolvedSelected = filterSelectedDistillCandidates(
      applyDistillEntitiesDrafts(candidates, entitiesDrafts),
    )
    if (!targetDatasetId || resolvedSelected.length === 0 || committing) return
    setCommitting(true)
    setErrorMsg(null)
    try {
      const res = await kbV2Client.commitDistill({
        datasetId: targetDatasetId,
        sourceSessionId: sessionId || undefined,
        approvedBy: "user",
        candidates: resolvedSelected,
      })
      setCommitBanner(
        t("knowledgeV2.distill.commitDoneBanner", {
          committed: res.committedCount,
          skipped: Math.max(0, candidates.length - resolvedSelected.length + (res.skippedCount || 0)),
        }),
      )
      await onCommitted(res, activeDatasetName)
      onClose()
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setCommitting(false)
    }
  }

  const hasTurns = distillTurns.length > 0 || Boolean(sessionId)

  return (
    <div className="mt-3 space-y-3" data-testid="kb-distill-body">
      {/* Target Dataset & Scope Bar */}
      {writableDatasets.length === 0 ? (
        <div
          role="alert"
          className="rounded-xl border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-1)] p-3 text-[12px] text-[var(--ai4j-warning)]"
        >
          {t("knowledgeV2.distill.noWritableDataset")}
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 sm:grid-cols-12">
          <div className="sm:col-span-5">
            <label className="mb-1 block text-[11px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledgeV2.distill.targetDatasetLabel")}
            </label>
            <select
              data-testid="distill-dataset-select"
              disabled={extracting || committing}
              value={targetDatasetId}
              onChange={(e) => {
                setTargetDatasetId(e.target.value)
                setCandidates([])
                setEntitiesDrafts({})
                setPreviewMeta(null)
                setCommitBanner(null)
                setErrorMsg(null)
              }}
              className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px] text-[var(--ai4j-text-primary)]"
            >
              {writableDatasets.map((ds) => (
                <option key={ds.id} value={ds.id}>
                  {ds.name} ({ds.scope})
                </option>
              ))}
            </select>
          </div>

          <div className="sm:col-span-4">
            <label className="mb-1 block text-[11px] font-medium text-[var(--ai4j-text-muted)]">
              {t("knowledgeV2.distill.scopeLabel")}
            </label>
            <select
              data-testid="distill-scope-select"
              disabled={extracting || committing}
              value={scope}
              onChange={(e) => setScope(e.target.value as DistillScopeOption)}
              className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px] text-[var(--ai4j-text-primary)]"
            >
              <option value="all">{t("knowledgeV2.distill.scopeFull")}</option>
              <option value="3">{t("knowledgeV2.distill.scopeLastN", { count: 3 })}</option>
              <option value="5">{t("knowledgeV2.distill.scopeLastN", { count: 5 })}</option>
              <option value="10">{t("knowledgeV2.distill.scopeLastN", { count: 10 })}</option>
            </select>
          </div>

          <div className="flex items-end sm:col-span-3">
            <Button
              variant="secondary"
              size="sm"
              className="w-full"
              data-testid="distill-extract-btn"
              disabled={!targetDatasetId || !hasTurns || extracting || committing}
              onClick={() => void handleExtract()}
            >
              {extracting ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              )}
              <span>
                {extracting
                  ? t("knowledgeV2.distill.extracting")
                  : candidates.length > 0
                    ? t("knowledgeV2.distill.reExtractBtn")
                    : t("knowledgeV2.distill.extractBtn")}
              </span>
            </Button>
          </div>
        </div>
      )}

      {!hasTurns && (
        <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[11.5px] text-[var(--ai4j-text-muted)]">
          {t("knowledgeV2.distill.noTurnsHint")}
        </div>
      )}

      {errorMsg && (
        <div
          role="alert"
          data-testid="distill-error-alert"
          className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      {commitBanner && (
        <div className="rounded-xl border border-[var(--ai4j-success)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px] text-[var(--ai4j-success)]">
          {commitBanner}
        </div>
      )}

      {/* Candidate Approval List */}
      <div className="max-h-[46vh] space-y-3 overflow-y-auto pr-1">
        {previewMeta && (
          <div className="text-[11px] text-[var(--ai4j-text-muted)]">
            {t("knowledgeV2.distill.analyzedMeta", {
              turns: previewMeta.analyzedTurnCount,
              count: candidates.length,
            })}
          </div>
        )}

        {candidates.length === 0 ? (
          shouldShowDistillEmptyHint(writableDatasets.length, candidates.length) && (
            <div data-testid="distill-empty-candidates" className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-5 text-center text-[12px] text-[var(--ai4j-text-muted)]">
              {t("knowledgeV2.distill.emptyCandidates")}
            </div>
          )
        ) : (
          candidates.map((cand, idx) => {
            const isConflict = cand.conflictStatus === "CONFLICT"
            const isDuplicate = cand.conflictStatus === "DUPLICATE"
            return (
              <div
                key={cand.candidateId}
                data-testid={`distill-card-${cand.candidateId}`}
                data-conflict-status={cand.conflictStatus}
                className={cn(
                  "rounded-xl border p-3 space-y-2.5 transition-colors",
                  isConflict
                    ? "border-[var(--ai4j-danger)] bg-[var(--ai4j-surface-0)]"
                    : isDuplicate
                      ? "border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-0)]"
                      : cand.selected
                        ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-surface-0)]"
                        : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] opacity-80",
                )}
              >
                {/* Card Header with Checkbox & Conflict Status Badge */}
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <label className="inline-flex items-center gap-2 text-[12px] font-semibold text-[var(--ai4j-text-primary)] cursor-pointer">
                    <input
                      type="checkbox"
                      data-testid={`distill-check-${cand.candidateId}`}
                      checked={cand.selected}
                      disabled={committing}
                      onChange={(e) =>
                        updateCandidate(cand.candidateId, { selected: e.target.checked })
                      }
                      className="h-4 w-4 rounded accent-[var(--ai4j-accent)]"
                    />
                    <span>
                      #{idx + 1} · {cand.title || cand.candidateId}
                    </span>
                  </label>

                  <div className="flex items-center gap-1.5">
                    {typeof cand.confidence === "number" && (
                      <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[10px] text-[var(--ai4j-text-muted)]">
                        {(cand.confidence * 100).toFixed(0)}%
                      </span>
                    )}
                    {isConflict ? (
                      <span
                        data-testid={`distill-badge-conflict-${cand.candidateId}`}
                        className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-danger-soft)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--ai4j-danger)]"
                      >
                        <ShieldAlert className="h-3 w-3" />
                        {t("knowledgeV2.distill.statusConflict")}
                      </span>
                    ) : isDuplicate ? (
                      <span
                        data-testid={`distill-badge-duplicate-${cand.candidateId}`}
                        className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--ai4j-warning)]"
                      >
                        <AlertTriangle className="h-3 w-3" />
                        {t("knowledgeV2.distill.statusDuplicate")}
                      </span>
                    ) : (
                      <span className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-success)]">
                        <CheckCircle2 className="h-3 w-3" />
                        {t("knowledgeV2.distill.statusNone")}
                      </span>
                    )}
                  </div>
                </div>

                {/* Authoritative OFFICIAL_DOC / Duplicate Excerpt Comparison */}
                {(isConflict || isDuplicate) && (
                  <div
                    data-testid={`distill-conflict-box-${cand.candidateId}`}
                    className={cn(
                      "rounded-lg border p-2.5 text-[11px] space-y-1",
                      isConflict
                        ? "border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"
                        : "border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-warning)]",
                    )}
                  >
                    <div className="font-semibold">
                      {t("knowledgeV2.distill.conflictMatchedHeader", {
                        title: cand.matchedDocumentTitle || cand.matchedDocumentId || "Existing Doc",
                        layer: cand.matchedKnowledgeLayer || "OFFICIAL_DOC",
                        score: (cand.conflictScore || 0).toFixed(2),
                      })}
                    </div>
                    {cand.conflictReason && (
                      <div className="text-[var(--ai4j-text-secondary)]">{cand.conflictReason}</div>
                    )}
                    {cand.matchedSnippet && (
                      <blockquote className="rounded border-l-2 border-current bg-[var(--ai4j-surface-0)] px-2 py-1 font-mono text-[10.5px] text-[var(--ai4j-text-primary)]">
                        {cand.matchedSnippet}
                      </blockquote>
                    )}
                    <div className="text-[10.5px] text-[var(--ai4j-text-muted)]">
                      {t("knowledgeV2.distill.conflictUncheckedHint")}
                    </div>
                  </div>
                )}

                {/* Editable Card Fields */}
                <div className="grid grid-cols-1 gap-2 sm:grid-cols-12">
                  <div className="sm:col-span-7">
                    <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                      {t("knowledgeV2.distill.fieldTitle")}
                    </label>
                    <Input
                      disabled={committing}
                      value={cand.title}
                      onChange={(e) => updateCandidate(cand.candidateId, { title: e.target.value })}
                      {...ime.compositionProps}
                      className="h-8 text-[12px]"
                    />
                  </div>
                  <div className="sm:col-span-5">
                    <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                      {t("knowledgeV2.distill.fieldLayer")}
                    </label>
                    <select
                      disabled={committing}
                      value={cand.layer === "VERIFIED_QA" ? "VERIFIED_QA" : "EXPERIENCE"}
                      onChange={(e) => updateCandidate(cand.candidateId, { layer: e.target.value })}
                      className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-[12px] text-[var(--ai4j-text-primary)]"
                    >
                      <option value="EXPERIENCE">{t("knowledgeV2.distill.layerExperience")}</option>
                      <option value="VERIFIED_QA">{t("knowledgeV2.distill.layerVerifiedQa")}</option>
                    </select>
                  </div>
                </div>

                <div>
                  <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                    {t("knowledgeV2.distill.fieldQuestion")}
                  </label>
                  <Input
                    disabled={committing}
                    value={cand.question}
                    onChange={(e) => updateCandidate(cand.candidateId, { question: e.target.value })}
                    {...ime.compositionProps}
                    className="h-8 text-[12px]"
                  />
                </div>

                <div>
                  <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                    {t("knowledgeV2.distill.fieldAnswer")}
                  </label>
                  <textarea
                    rows={3}
                    disabled={committing}
                    value={cand.canonicalAnswer}
                    onChange={(e) =>
                      updateCandidate(cand.candidateId, { canonicalAnswer: e.target.value })
                    }
                    {...ime.compositionProps}
                    className="w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[12px] text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
                  />
                </div>

                <div>
                  <label className="mb-0.5 block text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                    {t("knowledgeV2.distill.fieldEntities")}
                  </label>
                  <Input
                    data-testid={`distill-entities-${cand.candidateId}`}
                    disabled={committing}
                    value={entitiesDrafts[cand.candidateId] ?? (cand.applicabilityEntities || []).join(", ")}
                    onChange={(e) => {
                      const raw = e.target.value
                      setEntitiesDrafts((prev) => ({ ...prev, [cand.candidateId]: raw }))
                      setErrorMsg(null)
                    }}
                    onBlur={() => {
                      const raw = entitiesDrafts[cand.candidateId]
                      if (raw === undefined) return
                      const parsed = parseCommaList(raw)
                      updateCandidate(cand.candidateId, { applicabilityEntities: parsed })
                      setEntitiesDrafts((prev) => ({ ...prev, [cand.candidateId]: parsed.join(", ") }))
                    }}
                    {...ime.compositionProps}
                    className="h-7 text-[11.5px]"
                  />
                </div>
              </div>
            )
          })
        )}
      </div>

      {/* Footer Approval Actions */}
      <DialogFooter className="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
        <span className="text-[11.5px] text-[var(--ai4j-text-muted)]">
          {candidates.length > 0
            ? t("knowledgeV2.distill.selectedSummary", {
                selected: selectedCandidates.length,
                total: candidates.length,
              })
            : ""}
        </span>
        <div className="flex items-center gap-2">
          <Button variant="ghost" size="sm" disabled={committing} onClick={onClose}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            data-testid="distill-commit-btn"
            disabled={
              !targetDatasetId ||
              selectedCandidates.length === 0 ||
              committing ||
              extracting
            }
            onClick={() => void handleCommit()}
          >
            {committing && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>
              {committing
                ? t("knowledgeV2.distill.committing")
                : t("knowledgeV2.distill.commitBtn", { count: selectedCandidates.length })}
            </span>
          </Button>
        </div>
      </DialogFooter>
    </div>
  )
}

export interface KnowledgeDistillModalProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  kbV2Client: KnowledgeV2ApiClient
  datasets: DatasetView[]
  defaultDatasetId?: string | null
  sessionId: string | null
  turns: ChatTurn[]
  onRefreshDatasets: () => Promise<void>
  onToast: (msg: string) => void
}

export function KnowledgeDistillModal({
  open,
  onOpenChange,
  kbV2Client,
  datasets,
  defaultDatasetId,
  sessionId,
  turns,
  onRefreshDatasets,
  onToast,
}: KnowledgeDistillModalProps) {
  const { t } = useTranslation()

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-2xl">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <BookOpen className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("knowledgeV2.distill.title")}</span>
          </DialogTitle>
          <DialogDescription>{t("knowledgeV2.distill.subtitle")}</DialogDescription>
        </DialogHeader>

        {open && (
          <KnowledgeDistillBody
            kbV2Client={kbV2Client}
            datasets={datasets}
            defaultDatasetId={defaultDatasetId}
            sessionId={sessionId}
            turns={turns}
            onCommitted={async (res, datasetName) => {
              await onRefreshDatasets()
              onToast(
                t("knowledgeV2.distill.commitSuccessToast", {
                  count: res.committedCount,
                  dataset: datasetName,
                }),
              )
            }}
            onClose={() => onOpenChange(false)}
          />
        )}
      </DialogContent>
    </Dialog>
  )
}
