import type { ChatTurn } from "../types"
import type { DatasetView, RagPipelineProfile } from "../types/knowledge"
import type {
  AutoTuneReport,
  DistillCandidateView,
  DistillConversationTurn,
  EvalCaseItem,
  VariantOutcome,
} from "../types/knowledgeV2"
import { canMutateDataset, profileRequiresReindex } from "./knowledgeUtils"

/**
 * Auto-tune is strictly disabled for REMOTE or read-only datasets (CH2).
 */
export function canAutoTuneDataset(dataset: DatasetView | null | undefined): boolean {
  if (!dataset) return false
  if (dataset.scope === "REMOTE") return false
  return canMutateDataset(dataset)
}

/**
 * Knowledge distillation may only target writable local/workspace datasets (CH3).
 */
export function filterWritableDatasets(datasets: DatasetView[]): DatasetView[] {
  return datasets.filter((ds) => ds.scope !== "REMOTE" && canMutateDataset(ds))
}

/**
 * Extracts non-empty user/assistant turns from the active desktop chat session
 * so `/api/knowledge/distill/preview` works even before disk flush.
 */
export function chatTurnsToDistillTurns(turns: ChatTurn[]): DistillConversationTurn[] {
  const out: DistillConversationTurn[] = []
  for (const t of turns) {
    if (t.role !== "user" && t.role !== "assistant") continue
    const text = (t.text || "").trim()
    if (!text) continue
    out.push({
      role: t.role,
      content: text,
      timestamp: t.timestamp,
    })
  }
  return out
}

/**
 * Prepares previewed candidates for human approval:
 * clean (`NONE`) cards default to checked; `DUPLICATE` and `CONFLICT` cards default to UNCHECKED
 * so users must explicitly review and opt in before committing.
 */
export function prepareDistillCandidatesForApproval(
  candidates: DistillCandidateView[],
): DistillCandidateView[] {
  return candidates.map((c) => {
    const status = c.conflictStatus || "NONE"
    const safeDefault = status === "NONE" ? c.selected !== false : false
    return {
      ...c,
      conflictStatus: status,
      applicabilityEntities: Array.isArray(c.applicabilityEntities) ? c.applicabilityEntities : [],
      layer: c.layer === "VERIFIED_QA" ? "VERIFIED_QA" : "EXPERIENCE",
      version: c.version || "1.0",
      selected: safeDefault,
    }
  })
}

/**
 * Returns ONLY explicitly checked candidates normalized with `selected: true` for `/distill/commit`.
 */
export function filterSelectedDistillCandidates(
  candidates: DistillCandidateView[],
): DistillCandidateView[] {
  return candidates
    .filter((c) => c.selected === true && c.question.trim().length > 0 && c.canonicalAnswer.trim().length > 0)
    .map((c) => ({
      ...c,
      title: c.title.trim(),
      question: c.question.trim(),
      canonicalAnswer: c.canonicalAnswer.trim(),
      selected: true,
    }))
}

export interface ProfileDiffEntry {
  field: keyof RagPipelineProfile
  baseline: string
  candidate: string
  requiresReindex: boolean
}

const PROFILE_DIFF_FIELDS: Array<{ key: keyof RagPipelineProfile; requiresReindex: boolean }> = [
  { key: "preset", requiresReindex: true },
  { key: "chunker", requiresReindex: true },
  { key: "chunkSize", requiresReindex: true },
  { key: "chunkOverlap", requiresReindex: true },
  { key: "embeddingModel", requiresReindex: true },
  { key: "embeddingDimensions", requiresReindex: true },
  { key: "enableVisionDescription", requiresReindex: true },
  { key: "enableRedactor", requiresReindex: true },
  { key: "retrievalMode", requiresReindex: false },
  { key: "topK", requiresReindex: false },
  { key: "searchTopK", requiresReindex: false },
  { key: "hybridVectorWeight", requiresReindex: false },
  { key: "enableQueryPlanner", requiresReindex: false },
  { key: "enableReranker", requiresReindex: false },
  { key: "confidenceThreshold", requiresReindex: false },
  { key: "autoAbstain", requiresReindex: false },
]

function formatProfileVal(v: unknown): string {
  if (v === null || v === undefined || v === "") return "—"
  if (typeof v === "boolean") return v ? "true" : "false"
  if (typeof v === "number") return Number.isInteger(v) ? String(v) : v.toFixed(2)
  return String(v)
}

export function computeProfileDiffEntries(
  baseline: RagPipelineProfile | null | undefined,
  candidate: RagPipelineProfile | null | undefined,
): ProfileDiffEntry[] {
  if (!candidate) return []
  const base = baseline || {}
  const diffs: ProfileDiffEntry[] = []
  for (const { key, requiresReindex } of PROFILE_DIFF_FIELDS) {
    const bStr = formatProfileVal(base[key])
    const cStr = formatProfileVal(candidate[key])
    if (bStr !== cStr) {
      diffs.push({
        field: key,
        baseline: bStr,
        candidate: cStr,
        requiresReindex,
      })
    }
  }
  return diffs
}

export interface AutoTuneApplyPlan {
  variantName: string
  profile: RagPipelineProfile
  requiresReindex: boolean
}

/**
 * Determines whether applying a recommended or selected auto-tune variant can hot-apply
 * directly or must trigger V1's `ConfirmReindexDialog` (`executeShadowReindex`).
 */
export function resolveAutoTuneApplyPlan(
  dataset: DatasetView,
  report: AutoTuneReport,
  selectedVariant?: VariantOutcome | null,
): AutoTuneApplyPlan {
  const baseline = dataset.indexedProfile ?? dataset.profile
  const variant =
    selectedVariant ??
    report.variants.find((v) => v.variantName === report.recommendedVariantName) ??
    report.variants.find((v) => v.recommended) ??
    null
  const profile = variant?.profile ?? report.recommendedProfile
  const requiresReindex =
    Boolean(variant?.requiresReindex) ||
    (!selectedVariant && Boolean(report.reindexRequired)) ||
    profileRequiresReindex(baseline, profile)
  return {
    variantName: variant?.variantName || report.recommendedVariantName,
    profile,
    requiresReindex,
  }
}

export function formatRatioPercent(value: number | null | undefined): string {
  if (typeof value !== "number" || !Number.isFinite(value)) return "0.0%"
  return `${(value * 100).toFixed(1)}%`
}

export function formatSignedRatioDelta(delta: number | null | undefined): string {
  if (typeof delta !== "number" || !Number.isFinite(delta) || Math.abs(delta) < 0.0005) {
    return "0.0%"
  }
  const sign = delta > 0 ? "+" : ""
  return `${sign}${(delta * 100).toFixed(1)}%`
}

export function formatSignedLatencyMs(delta: number | null | undefined): string {
  if (typeof delta !== "number" || !Number.isFinite(delta) || delta === 0) return "0 ms"
  return `${delta > 0 ? "+" : ""}${Math.round(delta)} ms`
}

export function parseCommaList(raw: string): string[] {
  return raw
    .split(/[,，\n]+/)
    .map((s) => s.trim())
    .filter(Boolean)
}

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

/**
 * Converts backend EvalCase items into editable raw-string draft rows while preserving
 * the full original EvalCase payload so non-UI ground-truth fields are never dropped.
 */
export function toEvalDraftRows(cases: EvalCaseItem[] | undefined): EvalDraftCaseRow[] {
  return (cases || []).map((c, idx) => ({
    localKey: c.caseId || `row-${idx}`,
    caseId: c.caseId,
    query: c.query || "",
    referenceAnswer: c.referenceAnswer || "",
    expectedDocIdsText: (c.expectedDocIds || []).join(", "),
    mustContainText: (c.mustContain || []).join(", "),
    difficulty: c.difficulty || "medium",
    originalCase: { ...c },
  }))
}

/**
 * Serializes draft rows back to EvalCaseItem[] for PUT /eval-dataset while preserving
 * expectedChunkIds, targetEntities, mustNotContain, tags, metadata, and any extra fields.
 */
export function draftRowsToEvalCases(
  rows: EvalDraftCaseRow[],
  datasetId: string,
): EvalCaseItem[] {
  return rows
    .filter((r) => r.query.trim().length > 0)
    .map((r) => ({
      ...(r.originalCase || {}),
      caseId: r.caseId ?? r.originalCase?.caseId,
      query: r.query.trim(),
      dataset: datasetId,
      referenceAnswer: r.referenceAnswer.trim() || undefined,
      expectedDocIds: parseCommaList(r.expectedDocIdsText),
      mustContain: parseCommaList(r.mustContainText),
      difficulty: r.difficulty || "medium",
    }))
}

/**
 * Builds a raw-string draft map for candidate applicabilityEntities so typing commas,
 * Chinese commas, and spaces inside multi-word entities is never stripped mid-edit.
 */
export function buildDistillEntitiesDraftMap(
  candidates: DistillCandidateView[],
): Record<string, string> {
  const drafts: Record<string, string> = {}
  for (const c of candidates) {
    drafts[c.candidateId] = (c.applicabilityEntities || []).join(", ")
  }
  return drafts
}

/**
 * Applies raw entities draft strings onto candidate DTOs right before blur/commit.
 */
export function applyDistillEntitiesDrafts(
  candidates: DistillCandidateView[],
  drafts: Record<string, string>,
): DistillCandidateView[] {
  return candidates.map((c) => {
    if (!(c.candidateId in drafts)) return c
    return {
      ...c,
      applicabilityEntities: parseCommaList(drafts[c.candidateId] ?? ""),
    }
  })
}

export interface AutoTuneRequestToken {
  readonly seq: number
  readonly datasetId: string
  isCurrent: () => boolean
}

export interface AutoTuneRunHandle extends AutoTuneRequestToken {
  readonly signal: AbortSignal
  setRunId: (runId: string) => void
  clearIfCurrent: () => void
}

export interface AutoTuneDatasetGuard {
  getDatasetId: () => string
  beginLoad: (datasetId: string) => AutoTuneRequestToken
  beginEstimate: (datasetId: string) => AutoTuneRequestToken
  beginRun: (datasetId: string) => AutoTuneRunHandle
  abortActiveRun: (onCancelServerRun?: (datasetId: string, runId: string) => void) => void
  switchDataset: (
    nextDatasetId: string,
    onCancelServerRun?: (prevDatasetId: string, runId: string) => void,
  ) => void
  dispose: (onCancelServerRun?: (datasetId: string, runId: string) => void) => void
}

/**
 * Isolates per-dataset async requests and SSE streams inside KnowledgeAutoTuneDrawer:
 * enforces monotonic sequence guards and aborts/cancels stale runs on dataset switch or unmount.
 */
export function createAutoTuneDatasetGuard(initialDatasetId: string): AutoTuneDatasetGuard {
  let activeDatasetId = initialDatasetId
  let loadSeq = 0
  let estimateSeq = 0
  let runSeq = 0
  let activeController: AbortController | null = null
  let activeRunId: string | null = null
  let activeRunDatasetId: string | null = null

  const abortActiveRun = (onCancelServerRun?: (datasetId: string, runId: string) => void) => {
    const runId = activeRunId
    const runDatasetId = activeRunDatasetId || activeDatasetId
    const ctrl = activeController
    activeRunId = null
    activeRunDatasetId = null
    activeController = null
    if (runId && onCancelServerRun) {
      onCancelServerRun(runDatasetId, runId)
    }
    ctrl?.abort()
  }

  return {
    getDatasetId: () => activeDatasetId,
    beginLoad(datasetId: string): AutoTuneRequestToken {
      const seq = ++loadSeq
      return {
        seq,
        datasetId,
        isCurrent: () => seq === loadSeq && activeDatasetId === datasetId,
      }
    },
    beginEstimate(datasetId: string): AutoTuneRequestToken {
      const seq = ++estimateSeq
      return {
        seq,
        datasetId,
        isCurrent: () => seq === estimateSeq && activeDatasetId === datasetId,
      }
    },
    beginRun(datasetId: string): AutoTuneRunHandle {
      abortActiveRun()
      const seq = ++runSeq
      const ctrl = new AbortController()
      activeController = ctrl
      activeRunDatasetId = datasetId
      activeRunId = null
      return {
        seq,
        datasetId,
        signal: ctrl.signal,
        isCurrent: () => seq === runSeq && activeDatasetId === datasetId,
        setRunId(runId: string) {
          if (seq === runSeq && activeDatasetId === datasetId) {
            activeRunId = runId
          }
        },
        clearIfCurrent() {
          if (seq === runSeq && activeController === ctrl) {
            activeController = null
            activeRunId = null
            activeRunDatasetId = null
          }
        },
      }
    },
    abortActiveRun,
    switchDataset(
      nextDatasetId: string,
      onCancelServerRun?: (prevDatasetId: string, runId: string) => void,
    ) {
      abortActiveRun(onCancelServerRun)
      loadSeq += 1
      estimateSeq += 1
      runSeq += 1
      activeDatasetId = nextDatasetId
    },
    dispose(onCancelServerRun?: (datasetId: string, runId: string) => void) {
      abortActiveRun(onCancelServerRun)
      loadSeq += 1
      estimateSeq += 1
      runSeq += 1
    },
  }
}
