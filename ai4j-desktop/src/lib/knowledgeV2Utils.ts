import type { ChatTurn } from "../types"
import type { DatasetView, RagPipelineProfile } from "../types/knowledge"
import type { AutoTuneReport, DistillCandidateView, DistillConversationTurn, EvalCaseItem, VariantOutcome } from "../types/knowledgeV2"
import {
  canMutateDataset, createDatasetChannelGuard, profileRequiresReindex, REINDEX_PROFILE_KEYS, trimStr,
  type DatasetRequestToken,
} from "./knowledgeUtils"

export const canAutoTuneDataset = (dataset: DatasetView | null | undefined): boolean =>
  Boolean(dataset && dataset.scope !== "REMOTE" && canMutateDataset(dataset))

export const filterWritableDatasets = (datasets: DatasetView[]): DatasetView[] => datasets.filter(canAutoTuneDataset)

export const chatTurnsToDistillTurns = (turns: ChatTurn[]): DistillConversationTurn[] =>
  turns.flatMap((t) => {
    const content = t.role === "user" || t.role === "assistant" ? trimStr(t.text) : ""
    return content ? [{ role: t.role, content, timestamp: t.timestamp }] : []
  })

export function prepareDistillCandidatesForApproval(candidates: DistillCandidateView[]): DistillCandidateView[] {
  return candidates.map((c) => {
    const conflictStatus = c.conflictStatus || "NONE"
    return {
      ...c, conflictStatus,
      applicabilityEntities: Array.isArray(c.applicabilityEntities) ? c.applicabilityEntities : [],
      layer: c.layer === "VERIFIED_QA" ? "VERIFIED_QA" : "EXPERIENCE",
      version: c.version || "1.0",
      selected: conflictStatus === "NONE" ? c.selected !== false : false,
    }
  })
}

export const filterSelectedDistillCandidates = (candidates: DistillCandidateView[]): DistillCandidateView[] =>
  candidates
    .filter((c) => c.selected === true && c.question.trim().length > 0 && c.canonicalAnswer.trim().length > 0)
    .map((c) => ({ ...c, title: c.title.trim(), question: c.question.trim(), canonicalAnswer: c.canonicalAnswer.trim(), selected: true }))

export type ProfileDiffEntry = { field: keyof RagPipelineProfile; baseline: string; candidate: string; requiresReindex: boolean }

const RETRIEVAL_PROFILE_KEYS: readonly (keyof RagPipelineProfile)[] = [
  "retrievalMode", "topK", "searchTopK", "hybridVectorWeight",
  "enableQueryPlanner", "enableReranker", "confidenceThreshold", "autoAbstain",
]

const formatProfileVal = (v: unknown): string =>
  v === null || v === undefined || v === ""
    ? "—"
    : typeof v === "boolean" ? (v ? "true" : "false")
    : typeof v === "number" ? (Number.isInteger(v) ? String(v) : v.toFixed(2)) : String(v)

export function computeProfileDiffEntries(
  baseline: RagPipelineProfile | null | undefined, candidate: RagPipelineProfile | null | undefined,
): ProfileDiffEntry[] {
  if (!candidate) return []
  const base = baseline || {}
  const groups: ReadonlyArray<readonly [readonly (keyof RagPipelineProfile)[], boolean]> = [
    [REINDEX_PROFILE_KEYS, true],
    [RETRIEVAL_PROFILE_KEYS, false],
  ]
  return groups.flatMap(([keys, requiresReindex]) =>
    keys.flatMap((field) => {
      const bStr = formatProfileVal(base[field])
      const cStr = formatProfileVal(candidate[field])
      return bStr !== cStr ? [{ field, baseline: bStr, candidate: cStr, requiresReindex }] : []
    }),
  )
}

export type AutoTuneApplyPlan = { variantName: string; profile: RagPipelineProfile; requiresReindex: boolean }

export function resolveAutoTuneApplyPlan(
  dataset: DatasetView, report: AutoTuneReport, selectedVariant?: VariantOutcome | null,
): AutoTuneApplyPlan {
  const variant =
    selectedVariant ??
    report.variants.find((v) => v.variantName === report.recommendedVariantName) ??
    report.variants.find((v) => v.recommended) ??
    null
  const profile = variant?.profile ?? report.recommendedProfile
  const requiresReindex =
    Boolean(variant?.requiresReindex) ||
    (!selectedVariant && Boolean(report.reindexRequired)) ||
    profileRequiresReindex(dataset.indexedProfile ?? dataset.profile, profile)
  return { variantName: variant?.variantName || report.recommendedVariantName, profile, requiresReindex }
}

export const formatRatioPercent = (value: number | null | undefined): string =>
  typeof value === "number" && Number.isFinite(value) ? `${(value * 100).toFixed(1)}%` : "0.0%"

export const formatSignedRatioDelta = (delta: number | null | undefined): string =>
  typeof delta !== "number" || !Number.isFinite(delta) || Math.abs(delta) < 0.0005
    ? "0.0%"
    : `${delta > 0 ? "+" : ""}${(delta * 100).toFixed(1)}%`

export const formatSignedLatencyMs = (delta: number | null | undefined): string =>
  typeof delta !== "number" || !Number.isFinite(delta) || delta === 0
    ? "0 ms"
    : `${delta > 0 ? "+" : ""}${Math.round(delta)} ms`

export const parseCommaList = (raw: string): string[] =>
  raw.split(/[,，\n]+/).map((s) => s.trim()).filter(Boolean)

export interface EvalDraftCaseRow {
  localKey: string
  caseId?: string
  query: string
  referenceAnswer: string
  expectedDocIdsText: string
  mustContainText: string
  difficulty: string
  originalCase?: EvalCaseItem
}

export const toEvalDraftRows = (cases: EvalCaseItem[] | undefined): EvalDraftCaseRow[] =>
  (cases || []).map((c, idx) => ({
    localKey: c.caseId || `row-${idx}`, caseId: c.caseId, query: c.query || "",
    referenceAnswer: c.referenceAnswer || "",
    expectedDocIdsText: (c.expectedDocIds || []).join(", "),
    mustContainText: (c.mustContain || []).join(", "),
    difficulty: c.difficulty || "medium", originalCase: { ...c },
  }))

export const draftRowsToEvalCases = (rows: EvalDraftCaseRow[], datasetId: string): EvalCaseItem[] =>
  rows.filter((r) => r.query.trim().length > 0).map((r) => ({
    ...(r.originalCase || {}),
    caseId: r.caseId ?? r.originalCase?.caseId,
    query: r.query.trim(),
    dataset: datasetId,
    referenceAnswer: r.referenceAnswer.trim() || undefined,
    expectedDocIds: parseCommaList(r.expectedDocIdsText),
    mustContain: parseCommaList(r.mustContainText),
    difficulty: r.difficulty || "medium",
  }))

export const buildDistillEntitiesDraftMap = (candidates: DistillCandidateView[]): Record<string, string> =>
  Object.fromEntries(candidates.map((c) => [c.candidateId, (c.applicabilityEntities || []).join(", ")]))

export const applyDistillEntitiesDrafts = (
  candidates: DistillCandidateView[], drafts: Record<string, string>,
): DistillCandidateView[] =>
  candidates.map((c) =>
    c.candidateId in drafts ? { ...c, applicabilityEntities: parseCommaList(drafts[c.candidateId] ?? "") } : c,
  )

export type AutoTuneRequestToken = DatasetRequestToken
export type AutoTuneRunHandle = AutoTuneRequestToken & {
  readonly signal: AbortSignal
  setRunId: (runId: string) => void
  clearIfCurrent: () => void
}
type CancelRunCb = (datasetId: string, runId: string) => void

export interface AutoTuneDatasetGuard {
  getDatasetId: () => string
  beginLoad: (datasetId: string) => AutoTuneRequestToken
  beginEstimate: (datasetId: string) => AutoTuneRequestToken
  beginRun: (datasetId: string) => AutoTuneRunHandle
  abortActiveRun: (onCancelServerRun?: CancelRunCb) => void
  switchDataset: (nextDatasetId: string, onCancelServerRun?: CancelRunCb) => void
  dispose: (onCancelServerRun?: CancelRunCb) => void
}

export function createAutoTuneDatasetGuard(initialDatasetId: string): AutoTuneDatasetGuard {
  const g = createDatasetChannelGuard<"load" | "estimate" | "run">(initialDatasetId, ["load", "estimate", "run"])
  let activeRun: { ctrl: AbortController; datasetId: string; runId: string | null } | null = null

  const abortActiveRun = (onCancelServerRun?: CancelRunCb) => {
    const prev = activeRun
    activeRun = null
    if (prev?.runId && onCancelServerRun) onCancelServerRun(prev.datasetId || g.getDatasetId(), prev.runId)
    prev?.ctrl.abort()
  }

  return {
    getDatasetId: g.getDatasetId,
    beginLoad: (datasetId) => g.begin("load", datasetId),
    beginEstimate: (datasetId) => g.begin("estimate", datasetId),
    beginRun(datasetId: string): AutoTuneRunHandle {
      abortActiveRun()
      const token = g.begin("run", datasetId)
      const run = { ctrl: new AbortController(), datasetId, runId: null as string | null }
      activeRun = run
      return {
        ...token,
        signal: run.ctrl.signal,
        setRunId: (runId) => { if (token.isCurrent() && activeRun === run) run.runId = runId },
        clearIfCurrent: () => { if (activeRun === run) activeRun = null },
      }
    },
    abortActiveRun,
    switchDataset(nextDatasetId, onCancelServerRun) {
      abortActiveRun(onCancelServerRun)
      g.setDatasetId(nextDatasetId, true)
    },
    dispose(onCancelServerRun) {
      abortActiveRun(onCancelServerRun)
      g.invalidate()
    },
  }
}
