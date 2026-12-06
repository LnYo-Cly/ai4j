import {
  AlertCircle,
  Check,
  ChevronDown,
  ChevronRight,
  Loader2,
  Sliders,
  Sparkles,
  X,
  Zap,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { useImeGuard } from "@/hooks/useImeGuard"
import {
  canMutateDataset,
  getPresetDefaultProfile,
  profileRequiresReindex,
} from "@/lib/knowledgeUtils"
import {
  buildPipelineNumericDrafts,
  PIPELINE_PREVIEW_DEBOUNCE_MS,
  validatePipelineNumericInput,
  type PipelineNumericDrafts,
} from "@/lib/pipelineValidation"
import { cn } from "@/lib/utils"
import type {
  ChunkerStrategy,
  DatasetView,
  RagPipelineProfile,
  RagPresetId,
  RetrievalMode,
} from "@/types/knowledge"

const PRESETS: RagPresetId[] = ["AUTO_ROUTING", "TECH_DOC", "TABULAR_DATA", "MULTIMODAL_DOC"]

const CHUNKERS: ChunkerStrategy[] = [
  "AUTO_ROUTING",
  "RECURSIVE",
  "SENTENCE",
  "MARKDOWN_STRUCTURE",
  "PARENT_CHILD",
  "TABLE_AWARE",
  "TABULAR_SCHEMA",
  "DELIMITER_QA",
]

export interface KnowledgePipelineDrawerProps {
  width: number
  dataset: DatasetView
  previewLoading: boolean
  saving: boolean
  onPreviewChange: (draft: RagPipelineProfile) => void
  onApplyHot: (draft: RagPipelineProfile) => Promise<void>
  onRequestShadowReindex: (draft: RagPipelineProfile) => void
  onOpenAutoTune?: () => void
  onClose: () => void
}

export function KnowledgePipelineDrawer({
  width,
  dataset,
  previewLoading,
  saving,
  onPreviewChange,
  onApplyHot,
  onRequestShadowReindex,
  onOpenAutoTune,
  onClose,
}: KnowledgePipelineDrawerProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()
  const [draft, setDraft] = useState<RagPipelineProfile>(
    () => dataset.profile || getPresetDefaultProfile("AUTO_ROUTING"),
  )
  const draftRef = useRef<RagPipelineProfile>(draft)
  draftRef.current = draft
  const [numDrafts, setNumDrafts] = useState<PipelineNumericDrafts>(() =>
    buildPipelineNumericDrafts(dataset.profile || getPresetDefaultProfile("AUTO_ROUTING")),
  )
  const [validationError, setValidationError] = useState<string | null>(null)
  const [builderOpen, setBuilderOpen] = useState(false)
  const [applyError, setApplyError] = useState<string | null>(null)
  const previewTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)
  const onPreviewChangeRef = useRef(onPreviewChange)
  onPreviewChangeRef.current = onPreviewChange

  const clearPreviewTimer = () => {
    if (previewTimerRef.current !== null) {
      clearTimeout(previewTimerRef.current)
      previewTimerRef.current = null
    }
  }

  useEffect(() => () => clearPreviewTimer(), [])

  useEffect(() => {
    clearPreviewTimer()
    const next = dataset.profile || getPresetDefaultProfile("AUTO_ROUTING")
    draftRef.current = next
    setDraft(next)
    setNumDrafts(buildPipelineNumericDrafts(next))
    setValidationError(null)
    setApplyError(null)
  }, [dataset.id, dataset.updatedAt])

  const baseline = dataset.indexedProfile ?? dataset.profile
  const needsReindex = profileRequiresReindex(baseline, draft)
  const writable = canMutateDataset(dataset)

  const scheduleDebouncedPreview = (next: RagPipelineProfile) => {
    clearPreviewTimer()
    previewTimerRef.current = setTimeout(() => {
      previewTimerRef.current = null
      onPreviewChangeRef.current(next)
    }, PIPELINE_PREVIEW_DEBOUNCE_MS)
  }

  const patchDraft = (
    patch: Partial<RagPipelineProfile>,
    previewMode: false | "immediate" | "debounced",
  ) => {
    const next: RagPipelineProfile = { ...draftRef.current, ...patch }
    draftRef.current = next
    setDraft(next)
    setApplyError(null)
    if (previewMode === "immediate") {
      clearPreviewTimer()
      onPreviewChangeRef.current(next)
    } else if (previewMode === "debounced") {
      scheduleDebouncedPreview(next)
    }
  }

  const handleNumericChange = (field: keyof PipelineNumericDrafts, raw: string) => {
    setNumDrafts((prev) => ({ ...prev, [field]: raw }))
    setApplyError(null)
    const check = validatePipelineNumericInput(field, raw, draftRef.current)
    if (!check.valid || check.value === undefined) {
      setValidationError(
        check.errorKind === "overlap"
          ? t("knowledge.pipeline.invalidOverlapError", { max: check.max })
          : t("knowledge.pipeline.invalidNumberError", { min: check.min, max: check.max }),
      )
      return
    }
    const patch: Partial<RagPipelineProfile> = { [field]: check.value }
    if (field === "chunkSize") {
      const curOverlap = draftRef.current.chunkOverlap ?? 150
      if (curOverlap >= check.value) {
        const clampedOverlap = Math.max(0, check.value - 1)
        patch.chunkOverlap = clampedOverlap
        setNumDrafts((prev) => ({ ...prev, chunkSize: raw, chunkOverlap: String(clampedOverlap) }))
      }
    }
    setValidationError(null)
    const isIngestion = field === "chunkSize" || field === "chunkOverlap"
    patchDraft(patch, isIngestion ? "debounced" : false)
  }

  const handleNumericBlur = (field: keyof PipelineNumericDrafts) => {
    const raw = numDrafts[field]
    const check = validatePipelineNumericInput(field, raw, draftRef.current)
    if (check.valid && check.value !== undefined) {
      setNumDrafts((prev) => ({ ...prev, [field]: String(check.value) }))
      setValidationError(null)
      return
    }
    const parsedNum = Number(raw.trim())
    const currentVal =
      field === "chunkSize"
        ? (draftRef.current.chunkSize ?? 1000)
        : field === "chunkOverlap"
          ? (draftRef.current.chunkOverlap ?? 150)
          : field === "topK"
            ? (draftRef.current.topK ?? 5)
            : (draftRef.current.searchTopK ?? 20)
    const clamped = Number.isFinite(parsedNum) && raw.trim() !== ""
      ? Math.max(check.min, Math.min(check.max, Math.floor(parsedNum)))
      : currentVal
    const patch: Partial<RagPipelineProfile> = { [field]: clamped }
    const nextDrafts: PipelineNumericDrafts = { ...numDrafts, [field]: String(clamped) }
    if (field === "chunkSize" && (draftRef.current.chunkOverlap ?? 150) >= clamped) {
      const clampedOverlap = Math.max(0, clamped - 1)
      patch.chunkOverlap = clampedOverlap
      nextDrafts.chunkOverlap = String(clampedOverlap)
    }
    setNumDrafts(nextDrafts)
    setValidationError(null)
    const isIngestion = field === "chunkSize" || field === "chunkOverlap"
    if (clamped !== currentVal || patch.chunkOverlap !== undefined) {
      patchDraft(patch, isIngestion ? "debounced" : false)
    }
  }

  const handleSelectPreset = (presetId: RagPresetId) => {
    clearPreviewTimer()
    const presetProfile = getPresetDefaultProfile(presetId)
    const merged: RagPipelineProfile = {
      ...presetProfile,
      embeddingModel: draftRef.current.embeddingModel,
      embeddingDimensions: draftRef.current.embeddingDimensions,
    }
    draftRef.current = merged
    setDraft(merged)
    setNumDrafts(buildPipelineNumericDrafts(merged))
    setValidationError(null)
    setApplyError(null)
    onPreviewChangeRef.current(merged)
  }

  const handleApply = async () => {
    if (!writable || saving || validationError) return
    setApplyError(null)
    if (needsReindex) {
      onRequestShadowReindex(draftRef.current)
      return
    }
    try {
      await onApplyHot(draftRef.current)
    } catch (err) {
      setApplyError(err instanceof Error ? err.message : String(err))
    }
  }

  return (
    <aside
      style={{ width }}
      className="flex h-full shrink-0 flex-col border-l border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]"
    >
      {/* Header */}
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
        <div className="flex min-w-0 items-center gap-1.5">
          <Sliders className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="truncate text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledge.pipeline.title")}
          </span>
        </div>
        <button
          type="button"
          aria-label={t("common.close")}
          onClick={onClose}
          className="rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>

      {/* Body */}
      <div className="min-h-0 flex-1 overflow-y-auto p-3.5 space-y-4">
        {onOpenAutoTune && writable && (
          <Button
            variant="secondary"
            size="sm"
            className="w-full justify-center"
            onClick={onOpenAutoTune}
          >
            <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
            <span>{t("knowledgeV2.actions.openAutoTuneFromPipeline")}</span>
          </Button>
        )}
        {/* Step 1: 4 Curated Human-Readable Presets */}
        <div className="space-y-2">
          <div className="flex items-center justify-between">
            <span className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
              {t("knowledge.pipeline.presetsHeading")}
            </span>
            {previewLoading && (
              <span className="inline-flex items-center gap-1 text-[10.5px] text-[var(--ai4j-accent)]">
                <Loader2 className="h-3 w-3 animate-spin" />
                {t("knowledge.pipeline.previewing")}
              </span>
            )}
          </div>
          <div className="grid grid-cols-1 gap-2">
            {PRESETS.map((pid) => {
              const active = (draft.preset || "AUTO_ROUTING") === pid
              return (
                <button
                  key={pid}
                  type="button"
                  disabled={!writable}
                  onClick={() => handleSelectPreset(pid)}
                  className={cn(
                    "rounded-xl border p-2.5 text-left transition-colors disabled:opacity-60 cursor-pointer",
                    active
                      ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                      : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]",
                  )}
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                      {t(`knowledge.pipeline.presets.${pid}.name`)}
                    </span>
                    {active && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}
                  </div>
                  <p className="mt-0.5 text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
                    {t(`knowledge.pipeline.presets.${pid}.desc`)}
                  </p>
                </button>
              )
            })}
          </div>
        </div>

        {/* Step 2: Progressive Disclosure Custom Pipeline Builder */}
        <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]">
          <button
            type="button"
            onClick={() => setBuilderOpen((v) => !v)}
            className="flex w-full items-center justify-between gap-2 px-3 py-2.5 text-[12px] font-semibold text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <span className="inline-flex items-center gap-1.5">
              <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              <span>
                {builderOpen
                  ? t("knowledge.pipeline.customBuilderCollapse")
                  : t("knowledge.pipeline.customBuilderToggle")}
              </span>
            </span>
            {builderOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
          </button>

          {builderOpen && (
            <div className="space-y-4 border-t border-[var(--ai4j-border-subtle)] p-3">
              {/* Ingestion Stage (Requires Shadow Rebuild) */}
              <div className="space-y-2.5">
                <div className="flex items-center justify-between">
                  <span className="text-[11.5px] font-semibold text-[var(--ai4j-text-primary)]">
                    {t("knowledge.pipeline.ingestionStage")}
                  </span>
                  <span className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10px] font-medium text-[var(--ai4j-warning)]">
                    <AlertCircle className="h-2.5 w-2.5" />
                    {t("knowledge.pipeline.ingestionTag")}
                  </span>
                </div>

                <div>
                  <label className="mb-1 block text-[11px] text-[var(--ai4j-text-muted)]">
                    {t("knowledge.pipeline.chunkerLabel")}
                  </label>
                  <select
                    disabled={!writable}
                    value={draft.chunker || "AUTO_ROUTING"}
                    onChange={(e) => patchDraft({ chunker: e.target.value as ChunkerStrategy }, "immediate")}
                    className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-[12px] text-[var(--ai4j-text-primary)]"
                  >
                    {CHUNKERS.map((c) => (
                      <option key={c} value={c}>
                        {t(`knowledge.pipeline.chunkers.${c}`)}
                      </option>
                    ))}
                  </select>
                </div>

                <div className="grid grid-cols-2 gap-2">
                  <div>
                    <label className="mb-1 block text-[11px] text-[var(--ai4j-text-muted)]">
                      {t("knowledge.pipeline.chunkSizeLabel")}
                    </label>
                    <Input
                      type="text"
                      inputMode="numeric"
                      data-testid="kb-pipeline-chunk-size"
                      disabled={!writable}
                      value={numDrafts.chunkSize}
                      onChange={(e) => handleNumericChange("chunkSize", e.target.value)}
                      onBlur={() => handleNumericBlur("chunkSize")}
                      {...ime.compositionProps}
                      className="h-8 font-mono text-[12px]"
                    />
                  </div>
                  <div>
                    <label className="mb-1 block text-[11px] text-[var(--ai4j-text-muted)]">
                      {t("knowledge.pipeline.chunkOverlapLabel")}
                    </label>
                    <Input
                      type="text"
                      inputMode="numeric"
                      data-testid="kb-pipeline-chunk-overlap"
                      disabled={!writable}
                      value={numDrafts.chunkOverlap}
                      onChange={(e) => handleNumericChange("chunkOverlap", e.target.value)}
                      onBlur={() => handleNumericBlur("chunkOverlap")}
                      {...ime.compositionProps}
                      className="h-8 font-mono text-[12px]"
                    />
                  </div>
                </div>

                <label className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
                  <span>{t("knowledge.pipeline.visionDescLabel")}</span>
                  <Switch
                    disabled={!writable}
                    checked={Boolean(draft.enableVisionDescription)}
                    onCheckedChange={(v) => patchDraft({ enableVisionDescription: v }, false)}
                  />
                </label>

                <label className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
                  <span>{t("knowledge.pipeline.redactorLabel")}</span>
                  <Switch
                    disabled={!writable}
                    checked={Boolean(draft.enableRedactor)}
                    onCheckedChange={(v) => patchDraft({ enableRedactor: v }, false)}
                  />
                </label>
              </div>

              {/* Retrieval Stage (Hot Apply) */}
              <div className="space-y-2.5 border-t border-[var(--ai4j-border-subtle)] pt-3">
                <div className="flex items-center justify-between">
                  <span className="text-[11.5px] font-semibold text-[var(--ai4j-text-primary)]">
                    {t("knowledge.pipeline.retrievalStage")}
                  </span>
                  <span className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10px] font-medium text-[var(--ai4j-success)]">
                    <Zap className="h-2.5 w-2.5" />
                    {t("knowledge.pipeline.retrievalTag")}
                  </span>
                </div>

                <div>
                  <label className="mb-1 block text-[11px] text-[var(--ai4j-text-muted)]">
                    {t("knowledge.pipeline.retrievalModeLabel")}
                  </label>
                  <select
                    disabled={!writable}
                    value={draft.retrievalMode || "HYBRID"}
                    onChange={(e) => patchDraft({ retrievalMode: e.target.value as RetrievalMode }, false)}
                    className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-[12px] text-[var(--ai4j-text-primary)]"
                  >
                    <option value="HYBRID">{t("knowledge.modes.hybrid")}</option>
                    <option value="LEXICAL_ONLY">{t("knowledge.modes.bm25")}</option>
                    <option value="DENSE_ONLY">{t("knowledge.modes.dense")}</option>
                  </select>
                </div>

                <div className="grid grid-cols-2 gap-2">
                  <div>
                    <label className="mb-1 block text-[11px] text-[var(--ai4j-text-muted)]">
                      {t("knowledge.pipeline.topKLabel")}
                    </label>
                    <Input
                      type="text"
                      inputMode="numeric"
                      data-testid="kb-pipeline-topk"
                      disabled={!writable}
                      value={numDrafts.topK}
                      onChange={(e) => handleNumericChange("topK", e.target.value)}
                      onBlur={() => handleNumericBlur("topK")}
                      {...ime.compositionProps}
                      className="h-8 font-mono text-[12px]"
                    />
                  </div>
                  <div>
                    <label className="mb-1 block text-[11px] text-[var(--ai4j-text-muted)]">
                      {t("knowledge.pipeline.searchTopKLabel")}
                    </label>
                    <Input
                      type="text"
                      inputMode="numeric"
                      data-testid="kb-pipeline-search-topk"
                      disabled={!writable}
                      value={numDrafts.searchTopK}
                      onChange={(e) => handleNumericChange("searchTopK", e.target.value)}
                      onBlur={() => handleNumericBlur("searchTopK")}
                      {...ime.compositionProps}
                      className="h-8 font-mono text-[12px]"
                    />
                  </div>
                </div>

                <div>
                  <div className="mb-1 flex items-center justify-between text-[11px] text-[var(--ai4j-text-muted)]">
                    <span>{t("knowledge.pipeline.hybridWeightLabel")}</span>
                    <span className="font-mono">{(draft.hybridVectorWeight ?? 0.6).toFixed(2)}</span>
                  </div>
                  <input
                    type="range"
                    min={0}
                    max={1}
                    step={0.05}
                    disabled={!writable}
                    value={draft.hybridVectorWeight ?? 0.6}
                    onChange={(e) => patchDraft({ hybridVectorWeight: Number(e.target.value) }, false)}
                    className="w-full accent-[var(--ai4j-accent)]"
                  />
                </div>

                <div>
                  <div className="mb-1 flex items-center justify-between text-[11px] text-[var(--ai4j-text-muted)]">
                    <span>{t("knowledge.pipeline.confidenceLabel")}</span>
                    <span className="font-mono">{(draft.confidenceThreshold ?? 0.25).toFixed(2)}</span>
                  </div>
                  <input
                    type="range"
                    min={0}
                    max={1}
                    step={0.05}
                    disabled={!writable}
                    value={draft.confidenceThreshold ?? 0.25}
                    onChange={(e) => patchDraft({ confidenceThreshold: Number(e.target.value) }, false)}
                    className="w-full accent-[var(--ai4j-accent)]"
                  />
                </div>

                <label className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
                  <span>{t("knowledge.pipeline.queryPlannerLabel")}</span>
                  <Switch
                    disabled={!writable}
                    checked={Boolean(draft.enableQueryPlanner)}
                    onCheckedChange={(v) => patchDraft({ enableQueryPlanner: v }, false)}
                  />
                </label>

                <label className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
                  <span>{t("knowledge.pipeline.rerankerLabel")}</span>
                  <Switch
                    disabled={!writable}
                    checked={Boolean(draft.enableReranker)}
                    onCheckedChange={(v) => patchDraft({ enableReranker: v }, false)}
                  />
                </label>

                <label className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
                  <span>{t("knowledge.pipeline.autoAbstainLabel")}</span>
                  <Switch
                    disabled={!writable}
                    checked={Boolean(draft.autoAbstain)}
                    onCheckedChange={(v) => patchDraft({ autoAbstain: v }, false)}
                  />
                </label>
              </div>
            </div>
          )}
        </div>
      </div>

      {/* Footer Apply CTA */}
      <div className="space-y-2 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3">
        {(validationError || applyError) && (
          <div
            role="alert"
            className="rounded-lg border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[11.5px] text-[var(--ai4j-danger)]"
          >
            {validationError || applyError}
          </div>
        )}
        <Button
          variant="primary"
          size="sm"
          className="w-full"
          disabled={!writable || saving || Boolean(validationError)}
          onClick={() => void handleApply()}
        >
          {saving && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
          <span>
            {needsReindex
              ? t("knowledge.actions.confirmReindex")
              : t("knowledge.actions.applyChanges")}
          </span>
        </Button>
      </div>
    </aside>
  )
}
