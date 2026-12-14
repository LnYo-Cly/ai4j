import { SlidersHorizontal, X } from "lucide-react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeV2ApiClient } from "@/api/knowledgeV2Client"
import { KnowledgeAutoTuneResults } from "@/components/knowledge/KnowledgeAutoTuneResults"
import { KnowledgeAutoTuneRunPanel } from "@/components/knowledge/KnowledgeAutoTuneRunPanel"
import { KnowledgeEvalEditor } from "@/components/knowledge/KnowledgeEvalEditor"
import { KnowledgeUnsavedConfirmDialog } from "@/components/knowledge/KnowledgeUnsavedConfirmDialog"
import {
  canAutoTuneDataset,
  createAutoTuneDatasetGuard,
  resolveAutoTuneApplyPlan,
} from "@/lib/knowledgeV2Utils"
import { cn } from "@/lib/utils"
import type { DatasetView, RagPipelineProfile } from "@/types/knowledge"
import type {
  AutoTuneEstimate,
  AutoTuneProgressEvent,
  AutoTuneReport,
  EvalDatasetRecord,
  EvalDatasetSaveRequest,
  GenerateEvalRequest,
  TuneMode,
  VariantOutcome,
} from "@/types/knowledgeV2"

export type AutoTuneTab = "eval" | "run" | "results"

export interface KnowledgeAutoTuneDrawerProps {
  width: number
  dataset: DatasetView
  kbV2Client: KnowledgeV2ApiClient
  initialTab?: AutoTuneTab
  initialReport?: AutoTuneReport | null
  initialEstimate?: AutoTuneEstimate | null
  initialEvalDataset?: EvalDatasetRecord | null
  initialMode?: TuneMode
  onRefreshDatasets: () => Promise<void>
  onRequestShadowReindex: (profile: RagPipelineProfile) => void
  onEvalDirtyChange?: (dirty: boolean) => void
  onToast: (msg: string) => void
  onClose: () => void
}

export function KnowledgeAutoTuneDrawer({
  width,
  dataset,
  kbV2Client,
  initialTab = "run",
  initialReport = null,
  initialEstimate = null,
  initialEvalDataset = null,
  initialMode = "FAST_RETRIEVAL",
  onRefreshDatasets,
  onRequestShadowReindex,
  onEvalDirtyChange,
  onToast,
  onClose,
}: KnowledgeAutoTuneDrawerProps) {
  const { t, i18n } = useTranslation()
  const tunable = canAutoTuneDataset(dataset)

  const [tab, setTab] = useState<AutoTuneTab>(initialTab)
  const [evalDataset, setEvalDataset] = useState<EvalDatasetRecord | null>(initialEvalDataset)
  const [evalLoading, setEvalLoading] = useState(false)
  const [report, setReport] = useState<AutoTuneReport | null>(initialReport)

  const [mode, setMode] = useState<TuneMode>(initialMode)
  const [useLlmJudge, setUseLlmJudge] = useState(false)
  const [autoGenerateEvalIfEmpty, setAutoGenerateEvalIfEmpty] = useState(false)
  const [estimate, setEstimate] = useState<AutoTuneEstimate | null>(initialEstimate)
  const [estimateLoading, setEstimateLoading] = useState(false)
  const [estimateError, setEstimateError] = useState<string | null>(null)

  const [running, setRunning] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [progress, setProgress] = useState<AutoTuneProgressEvent | null>(null)
  const [runError, setRunError] = useState<string | null>(null)
  const [cancelledNotice, setCancelledNotice] = useState<string | null>(null)
  const guardRef = useRef(createAutoTuneDatasetGuard(dataset.id))

  const [applying, setApplying] = useState(false)
  const [applyError, setApplyError] = useState<string | null>(null)
  const [evalDirty, setEvalDirty] = useState(false)
  const [pendingDiscardAction, setPendingDiscardAction] = useState<(() => void) | null>(null)

  const handleEvalDirtyChange = useCallback(
    (dirty: boolean) => {
      setEvalDirty(dirty)
      onEvalDirtyChange?.(dirty)
    },
    [onEvalDirtyChange],
  )

  const guardEvalUnsaved = (action: () => void) => {
    if (tab === "eval" && evalDirty) {
      setPendingDiscardAction(() => action)
      return
    }
    action()
  }

  const cancelServerRun = useCallback(
    (targetId: string, runId: string) => {
      void kbV2Client.cancelAutoTune(targetId, runId).catch(() => {})
    },
    [kbV2Client],
  )

  useEffect(() => {
    const guard = guardRef.current
    if (guard.getDatasetId() !== dataset.id) {
      guard.switchDataset(dataset.id, cancelServerRun)
      setEvalDataset(null)
      setEstimate(null)
      setReport(null)
      setProgress(null)
      setRunning(false)
      setCancelling(false)
      setRunError(null)
      setEstimateError(null)
      setCancelledNotice(null)
      setApplyError(null)
      setApplying(false)
      setEstimateLoading(false)
      setEvalLoading(false)
    }
    return () => {
      guard.dispose(cancelServerRun)
    }
  }, [dataset.id, cancelServerRun])

  const loadEstimate = useCallback(
    async (
      targetId: string,
      nextMode: TuneMode,
      nextJudge: boolean,
      nextAutoGen: boolean,
    ) => {
      if (!tunable) return
      const token = guardRef.current.beginEstimate(targetId)
      setEstimateLoading(true)
      setEstimateError(null)
      try {
        const est = await kbV2Client.estimateAutoTune(targetId, {
          mode: nextMode,
          useLlmJudge: nextJudge,
          autoGenerateEvalIfEmpty: nextAutoGen,
        })
        if (!token.isCurrent()) return
        setEstimate(est)
      } catch (err) {
        if (!token.isCurrent()) return
        setEstimateError(err instanceof Error ? err.message : String(err))
      } finally {
        if (token.isCurrent()) setEstimateLoading(false)
      }
    },
    [kbV2Client, tunable],
  )

  useEffect(() => {
    if (!tunable) return
    const token = guardRef.current.beginLoad(dataset.id)
    setEvalLoading(true)
    setRunError(null)
    setCancelledNotice(null)
    setApplyError(null)

    void Promise.allSettled([
      kbV2Client.getEvalDataset(dataset.id),
      kbV2Client.getLastAutoTuneReport(dataset.id),
    ])
      .then(([evRes, lastRes]) => {
        if (!token.isCurrent()) return
        if (evRes.status === "fulfilled" && evRes.value) {
          setEvalDataset(evRes.value)
        } else if (evRes.status === "rejected") {
          const msg = evRes.reason instanceof Error ? evRes.reason.message : String(evRes.reason)
          setRunError(msg)
        }
        if (lastRes.status === "fulfilled" && lastRes.value?.hasReport && lastRes.value.report) {
          setReport(lastRes.value.report)
        } else if (!initialReport) {
          setReport(null)
        }
      })
      .finally(() => {
        if (token.isCurrent()) setEvalLoading(false)
      })
  }, [dataset.id, kbV2Client, tunable, initialReport])

  useEffect(() => {
    if (!tunable) return
    void loadEstimate(dataset.id, mode, useLlmJudge, autoGenerateEvalIfEmpty)
  }, [dataset.id, mode, useLlmJudge, autoGenerateEvalIfEmpty, evalDataset?.updatedAt, loadEstimate, tunable])

  const handleSaveEval = async (req: EvalDatasetSaveRequest) => {
    const targetId = dataset.id
    const saved = await kbV2Client.saveEvalDataset(targetId, req)
    if (guardRef.current.getDatasetId() !== targetId) return
    setEvalDataset(saved)
    onToast(t("knowledgeV2.autoTune.eval.savedToast", { count: saved.cases.length }))
  }

  const handleGenerateEval = async (req: GenerateEvalRequest) => {
    const targetId = dataset.id
    const res = await kbV2Client.generateEvalDataset(targetId, req)
    if (guardRef.current.getDatasetId() !== targetId) return
    setEvalDataset(res.evalDataset)
    onToast(
      t("knowledgeV2.autoTune.eval.generatedToast", {
        generated: res.generatedCount,
        total: res.totalCases,
      }),
    )
  }

  const handleStartAutoTune = async (overrides?: {
    mode?: TuneMode
    autoGenerateEvalIfEmpty?: boolean
  }) => {
    if (!tunable || running) return
    const effectiveMode = overrides?.mode ?? mode
    const effectiveAutoGen = overrides?.autoGenerateEvalIfEmpty ?? autoGenerateEvalIfEmpty
    if (overrides?.mode) setMode(overrides.mode)
    if (overrides?.autoGenerateEvalIfEmpty !== undefined) {
      setAutoGenerateEvalIfEmpty(overrides.autoGenerateEvalIfEmpty)
    }
    const targetId = dataset.id
    const runHandle = guardRef.current.beginRun(targetId)
    setRunning(true)
    setCancelling(false)
    setRunError(null)
    setCancelledNotice(null)
    setProgress(null)

    try {
      const outcome = await kbV2Client.runAutoTuneStream(
        targetId,
        {
          mode: effectiveMode,
          useLlmJudge,
          autoGenerateEvalIfEmpty: effectiveAutoGen,
          locale: i18n.language,
        },
        (ev) => {
          if (!runHandle.isCurrent()) return
          if (ev.runId) runHandle.setRunId(ev.runId)
          setProgress(ev)
        },
        runHandle.signal,
      )
      if (!runHandle.isCurrent()) return
      if (outcome.status === "completed") {
        setReport(outcome.report)
        setTab("results")
      } else {
        setCancelledNotice(outcome.message || t("knowledgeV2.autoTune.run.cancelledBanner"))
      }
    } catch (err) {
      if (!runHandle.isCurrent()) return
      setRunError(err instanceof Error ? err.message : String(err))
    } finally {
      runHandle.clearIfCurrent()
      if (runHandle.isCurrent()) {
        setRunning(false)
        setCancelling(false)
      }
    }
  }

  const handleCancelAutoTune = async () => {
    if (!running || cancelling) return
    setCancelling(true)
    guardRef.current.abortActiveRun(cancelServerRun)
  }

  const handleApplyVariant = async (variant: VariantOutcome | null) => {
    if (!report || applying) return
    if (report.datasetId && report.datasetId !== dataset.id) return
    const targetId = dataset.id
    setApplyError(null)
    const plan = resolveAutoTuneApplyPlan(dataset, report, variant)
    if (plan.requiresReindex) {
      onToast(t("knowledgeV2.autoTune.results.appliedReindexNotice"))
      onRequestShadowReindex(plan.profile)
      return
    }
    setApplying(true)
    try {
      const resp = await kbV2Client.applyAutoTune(targetId, {
        profile: plan.profile,
        variantName: plan.variantName,
      })
      if (guardRef.current.getDatasetId() !== targetId) return
      if (resp.reindexRequired) {
        onToast(t("knowledgeV2.autoTune.results.appliedReindexNotice"))
        onRequestShadowReindex(resp.appliedProfile || plan.profile)
        return
      }
      await onRefreshDatasets()
      if (guardRef.current.getDatasetId() !== targetId) return
      onToast(t("knowledgeV2.autoTune.results.appliedHotToast"))
    } catch (err) {
      if (guardRef.current.getDatasetId() !== targetId) return
      const msg = err instanceof Error ? err.message : String(err)
      setApplyError(msg)
      onToast(msg)
    } finally {
      if (guardRef.current.getDatasetId() === targetId) setApplying(false)
    }
  }

  return (
    <aside
      style={{ width }}
      data-testid="kb-autotune-drawer"
      className="flex h-full shrink-0 flex-col border-l border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]"
    >
      {/* Header */}
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
        <div className="flex min-w-0 items-center gap-1.5">
          <SlidersHorizontal className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledgeV2.autoTune.title")}
          </span>
        </div>
        <button
          type="button"
          aria-label={t("common.close")}
          onClick={() => guardEvalUnsaved(onClose)}
          className="rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>

      {!tunable ? (
        <div className="p-4">
          <div
            role="alert"
            className="rounded-xl border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-0)] p-3 text-[12px] text-[var(--ai4j-warning)]"
          >
            {t("knowledgeV2.actions.aiAutoTuneRemoteDisabled")}
          </div>
        </div>
      ) : (
        <>
          {/* Tab Switcher */}
          <div className="flex shrink-0 items-center gap-1 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-3 py-1.5">
            {(
              [
                ["eval", t("knowledgeV2.autoTune.tabs.eval")],
                ["run", t("knowledgeV2.autoTune.tabs.run")],
                ["results", t("knowledgeV2.autoTune.tabs.results")],
              ] as const
            ).map(([id, label]) => (
              <button
                key={id}
                type="button"
                data-testid={`kb-autotune-tab-${id}`}
                onClick={() => {
                  if (id === tab) return
                  guardEvalUnsaved(() => setTab(id))
                }}
                className={cn(
                  "rounded-lg px-2.5 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                  tab === id
                    ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                {label}
                {id === "eval" && evalDataset && (
                  <span className="ml-1 font-mono text-[12px] opacity-75">
                    {evalDataset.cases.length}
                  </span>
                )}
              </button>
            ))}
          </div>

          {/* Tab Content */}
          <div className="min-h-0 flex-1 overflow-y-auto p-3.5">
            {tab === "eval" && (
              <KnowledgeEvalEditor
                datasetId={dataset.id}
                evalDataset={evalDataset}
                loading={evalLoading}
                disabled={running}
                onDirtyChange={handleEvalDirtyChange}
                onSave={handleSaveEval}
                onGenerate={handleGenerateEval}
              />
            )}

            {tab === "run" && (
              <KnowledgeAutoTuneRunPanel
                mode={mode}
                useLlmJudge={useLlmJudge}
                autoGenerateEvalIfEmpty={autoGenerateEvalIfEmpty}
                estimate={estimate}
                estimateLoading={estimateLoading}
                estimateError={estimateError}
                running={running}
                cancelling={cancelling}
                progress={progress}
                runError={runError}
                cancelledNotice={cancelledNotice}
                onChangeMode={setMode}
                onChangeUseLlmJudge={setUseLlmJudge}
                onChangeAutoGenerateEvalIfEmpty={setAutoGenerateEvalIfEmpty}
                onStart={() => void handleStartAutoTune()}
                onOneClickHealthCheck={() =>
                  void handleStartAutoTune({
                    mode: "FAST_RETRIEVAL",
                    autoGenerateEvalIfEmpty: true,
                  })
                }
                onCancel={() => void handleCancelAutoTune()}
              />
            )}

            {tab === "results" && (
              <KnowledgeAutoTuneResults
                dataset={dataset}
                report={report}
                applying={applying}
                applyError={applyError}
                onApplyVariant={handleApplyVariant}
                onGoToRun={() => setTab("run")}
              />
            )}
          </div>
        </>
      )}
      <KnowledgeUnsavedConfirmDialog
        open={pendingDiscardAction !== null}
        onStay={() => setPendingDiscardAction(null)}
        onDiscard={() => {
          const next = pendingDiscardAction
          setPendingDiscardAction(null)
          handleEvalDirtyChange(false)
          next?.()
        }}
      />
    </aside>
  )
}
