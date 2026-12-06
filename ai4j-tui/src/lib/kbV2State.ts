import { createSignal, type Accessor } from "solid-js"
import type { KnowledgeApiClient, KnowledgeDatasetView } from "../client/knowledgeClient.js"
import type { ToastLevel } from "../components/ToastOverlay.js"
import { copyTextToClipboard, type CopyClipboardResult } from "../utils/clipboard.js"
import {
  AutoTuneCancelledError,
  resolveKnowledgeV2Client,
  type ApplyTuneResponse,
  type AutoTuneEstimate,
  type AutoTuneProgressEvent,
  type AutoTuneReport,
  type DistillCandidateView,
  type DistillModalState,
  type DistillPreviewResponse,
  type EvalDatasetRecord,
  type KnowledgeV2ApiClient,
  type McpConfigPayload,
  type TuneModalPhase,
  type TuneModalState,
  type TuneMode,
  type VariantOutcome,
} from "./kbV2Client.js"
import {
  extractMcpCopyPayload,
  type KbV2CommandPayload,
  type McpCopyTarget,
} from "./kbV2Commands.js"

export type { DistillModalState, TuneModalPhase, TuneModalState }

export interface CreateKnowledgeV2ControllerDeps {
  getKbApi: () => KnowledgeApiClient | null
  v2ClientOverride?: KnowledgeV2ApiClient | null
  datasets: Accessor<KnowledgeDatasetView[]>
  workspacePath: Accessor<string>
  sessionId: Accessor<string | null>
  refreshDatasets: () => Promise<void>
  reindexDataset: (datasetId: string) => Promise<void>
  onCopyClipboard?: (text: string) => Promise<CopyClipboardResult>
  onBeforeOpenModal?: () => void
  showToast: (text: string, level?: ToastLevel, durationMs?: number) => void
  setLastNotice: (notice: string) => void
}

export function createTuiKnowledgeV2Controller(deps: CreateKnowledgeV2ControllerDeps) {
  let cachedDemoClient: KnowledgeV2ApiClient | null = null
  const getV2Client = (): KnowledgeV2ApiClient => {
    if (deps.v2ClientOverride) return deps.v2ClientOverride
    const api = deps.getKbApi()
    if (api?.getHttpConnection) {
      return resolveKnowledgeV2Client(api)
    }
    if (!cachedDemoClient) {
      cachedDemoClient = resolveKnowledgeV2Client(null, {
        demoOptions: {
          getDatasets: () => deps.datasets(),
          getWorkspacePath: () => deps.workspacePath(),
        },
      })
    }
    return cachedDemoClient
  }

  const [tuneOpen, setTuneOpen] = createSignal(false)
  const [tuneState, setTuneState] = createSignal<TuneModalState | null>(null)
  const patchTune = (patch: Partial<TuneModalState>) =>
    setTuneState((prev) => (prev ? { ...prev, ...patch } : prev))
  const [distillOpen, setDistillOpen] = createSignal(false)
  const [distillState, setDistillState] = createSignal<DistillModalState | null>(null)
  const [mcpOpen, setMcpOpen] = createSignal(false)
  const [mcpConfig, setMcpConfig] = createSignal<McpConfigPayload | null>(null)

  let activeTuneAbort: AbortController | null = null
  let activeTuneRunId: string | null = null
  let tuneSeq = 0

  const anyModalOpen = () => tuneOpen() || distillOpen() || mcpOpen()

  const cancelActiveTuneRun = () => {
    const st = tuneState()
    const runId = activeTuneRunId
    activeTuneRunId = null
    if (activeTuneAbort) {
      activeTuneAbort.abort()
      activeTuneAbort = null
    }
    if (runId && st) {
      void getV2Client().cancelAutoTune(st.dataset.id, runId).catch(() => {})
    }
  }

  const executeTuneRun = async (
    dataset: KnowledgeDatasetView,
    mode: TuneMode,
    useLlmJudge: boolean,
    generateQa: boolean,
    preloadedEval?: EvalDatasetRecord | null,
    preloadedEstimate?: AutoTuneEstimate | null,
  ): Promise<void> => {
    cancelActiveTuneRun()
    const seq = ++tuneSeq
    const v2 = getV2Client()

    try {
      let evalDs = preloadedEval ?? (await v2.getEvalDataset(dataset.id).catch(() => null))
      if (seq !== tuneSeq || !tuneOpen()) return

      if (generateQa || !evalDs || evalDs.cases.length === 0) {
        patchTune({ phase: "loading", statusMsg: "Generating golden QA evaluation dataset...", statusError: false })
        const gen = await v2.generateEvalDataset(dataset.id, { overwrite: false }).catch((err) => {
          if (evalDs && evalDs.cases.length > 0) return null
          throw err
        })
        if (gen?.evalDataset) evalDs = gen.evalDataset
      }
      if (seq !== tuneSeq || !tuneOpen()) return

      const autoGen = generateQa || !evalDs || evalDs.cases.length === 0
      const estimate =
        preloadedEstimate ??
        (await v2.estimateAutoTune(dataset.id, { mode, useLlmJudge, autoGenerateEvalIfEmpty: autoGen }).catch(() => null))
      if (seq !== tuneSeq || !tuneOpen()) return

      const abortCtrl = new AbortController()
      activeTuneAbort = abortCtrl
      activeTuneRunId = null

      patchTune({
        evalDataset: evalDs,
        estimate,
        phase: "running",
        progress: {
          runId: "", datasetId: dataset.id, mode, stage: "preparing", variantName: null,
          variantIndex: 0, totalVariants: estimate?.variantCount ?? 1,
          completedCases: 0, totalCases: evalDs?.cases.length ?? estimate?.caseCount ?? 0,
          percent: 2, message: `Starting ${mode} auto-tune...`,
        },
        statusMsg: `Running ${mode}... press Esc to cancel`,
        statusError: false,
      })

      const report = await v2.runAutoTune(
        dataset.id,
        { mode, useLlmJudge, autoGenerateEvalIfEmpty: autoGen },
        {
          signal: abortCtrl.signal,
          onProgress: (ev) => {
            if (seq !== tuneSeq) return
            if (ev.runId) activeTuneRunId = ev.runId
            patchTune({ progress: ev })
          },
        },
      )

      if (seq !== tuneSeq || !tuneOpen()) return
      activeTuneAbort = null
      activeTuneRunId = null
      const recIdx = Math.max(0, report.variants.findIndex((v) => v.recommended || v.variantName === report.recommendedVariantName))
      patchTune({
        phase: "report", report, selectedVariantIdx: recIdx,
        statusMsg: report.summaryEn || `Recommended: ${report.recommendedVariantName}`, statusError: false,
      })
      deps.setLastNotice(`Auto-Tune done: ${report.recommendedVariantName}`)
    } catch (err) {
      if (seq !== tuneSeq) return
      activeTuneAbort = null
      activeTuneRunId = null
      if (err instanceof AutoTuneCancelledError) {
        setTuneState((prev) =>
          prev ? { ...prev, phase: prev.report ? "report" : "ready", statusMsg: "Auto-tune cancelled by user (press y/r to re-run, Esc to close)", statusError: false } : prev,
        )
        deps.setLastNotice("Auto-tune cancelled")
        deps.showToast("Auto-tune cancelled", "warning")
        return
      }
      const msg = err instanceof Error ? err.message : String(err)
      patchTune({ phase: "error", statusMsg: msg, statusError: true })
      deps.showToast(`Auto-tune error: ${msg}`, "error", 4800)
    }
  }

  const prepareTuneSession = async (
    dataset: KnowledgeDatasetView,
    mode: TuneMode,
    useLlmJudge: boolean,
    generateQa: boolean,
    autoRun: boolean,
  ): Promise<void> => {
    cancelActiveTuneRun()
    const seq = ++tuneSeq
    const v2 = getV2Client()

    setTuneState({
      dataset, mode, useLlmJudge, generateQa, phase: "loading",
      evalDataset: null, estimate: null, progress: null, report: null,
      selectedVariantIdx: 0, pendingApplyVariant: null, pendingApplySaved: false, applyResult: null,
      statusMsg: `Loading last report & cost estimate (${mode})...`, statusError: false,
    })

    const [evalDs, lastRes] = await Promise.all([
      v2.getEvalDataset(dataset.id).catch(() => null),
      v2.getLastAutoTune(dataset.id).catch(() => null),
    ])
    if (seq !== tuneSeq || !tuneOpen()) return

    const autoGen = generateQa || !evalDs || evalDs.cases.length === 0
    const estimate = await v2
      .estimateAutoTune(dataset.id, { mode, useLlmJudge, autoGenerateEvalIfEmpty: autoGen })
      .catch(() => null)
    if (seq !== tuneSeq || !tuneOpen()) return

    const lastReport = lastRes?.hasReport && lastRes.report ? lastRes.report : null
    const recIdx = lastReport
      ? Math.max(0, lastReport.variants.findIndex((v) => v.recommended || v.variantName === lastReport.recommendedVariantName))
      : 0

    if (autoRun) {
      patchTune({ evalDataset: evalDs, estimate, report: lastReport, selectedVariantIdx: recIdx })
      await executeTuneRun(dataset, mode, useLlmJudge, generateQa, evalDs, estimate)
      return
    }

    patchTune({
      phase: "ready", evalDataset: evalDs, estimate, report: lastReport, selectedVariantIdx: recIdx,
      statusMsg: `Estimate ready (${mode}): press y/Enter to run · d switch mode · Esc close`,
      statusError: false,
    })
  }

  const openTuneModal = (opts: {
    dataset: KnowledgeDatasetView
    mode: TuneMode
    useLlmJudge: boolean
    generateQa: boolean
    yes?: boolean
  }) => {
    deps.onBeforeOpenModal?.()
    closeDistillModal()
    closeMcpModal()
    setTuneOpen(true)
    void prepareTuneSession(opts.dataset, opts.mode, opts.useLlmJudge, opts.generateQa, Boolean(opts.yes))
  }

  const startTuneRun = () => {
    const st = tuneState()
    if (!st || st.phase === "running" || st.phase === "applying" || st.phase === "loading") return
    void executeTuneRun(st.dataset, st.mode, st.useLlmJudge, st.generateQa, st.evalDataset, st.estimate)
  }

  const closeTuneModal = () => {
    cancelActiveTuneRun()
    tuneSeq++
    setTuneOpen(false)
    setTuneState(null)
  }

  const cancelTune = () => {
    const st = tuneState()
    if (!st || st.phase !== "running") return
    setTuneState((prev) =>
      prev ? { ...prev, statusMsg: "Cancelling auto-tune run...", statusError: false } : prev,
    )
    cancelActiveTuneRun()
  }

  const selectTuneVariant = (idx: number) => {
    setTuneState((prev) => {
      if (!prev || !prev.report) return prev
      const clamped = Math.max(0, Math.min(prev.report.variants.length - 1, idx))
      return { ...prev, selectedVariantIdx: clamped }
    })
  }

  const switchTuneModeAndRerun = () => {
    const st = tuneState()
    if (!st || st.phase === "loading" || st.phase === "running" || st.phase === "applying") return
    const nextMode: TuneMode = st.mode === "FAST_RETRIEVAL" ? "DEEP_PIPELINE" : "FAST_RETRIEVAL"
    void prepareTuneSession(st.dataset, nextMode, st.useLlmJudge, false, false)
  }

  const rerunTune = () => {
    const st = tuneState()
    if (!st || st.phase === "loading" || st.phase === "running" || st.phase === "applying") return
    void executeTuneRun(st.dataset, st.mode, st.useLlmJudge, false, st.evalDataset, st.estimate)
  }

  const generateEvalQaAndRerun = () => {
    const st = tuneState()
    if (!st || st.phase === "loading" || st.phase === "running" || st.phase === "applying") return
    void executeTuneRun(st.dataset, st.mode, st.useLlmJudge, true)
  }

  const applySelectedOrRecommended = async (explicitVariant?: VariantOutcome) => {
    const st = tuneState()
    if (!st || !st.report || st.phase === "loading" || st.phase === "running" || st.phase === "applying") return
    const variant =
      explicitVariant ??
      st.report.variants[st.selectedVariantIdx] ??
      st.report.variants.find((v) => v.recommended) ??
      st.report.variants[0]
    if (!variant) return

    const needsReindex = Boolean(
      variant.requiresReindex || (variant.recommended && st.report.reindexRequired),
    )
    if (needsReindex && st.phase !== "confirm_reindex") {
      patchTune({
        phase: "confirm_reindex",
        pendingApplyVariant: variant,
        pendingApplySaved: false,
        applyResult: null,
        statusMsg: `Variant "${variant.label}" changes chunking/ingestion and requires shadow reindex. Press y/Enter to confirm, n/Esc to back.`,
        statusError: false,
      })
      return
    }

    patchTune({
      phase: "applying",
      pendingApplyVariant: null,
      pendingApplySaved: false,
      applyResult: null,
      statusMsg: `Applying ${variant.label}...`,
      statusError: false,
    })
    try {
      const res = await getV2Client().applyAutoTune(st.dataset.id, {
        profile: variant.profile,
        variantName: variant.variantName,
      })
      if (res.reindexRequired && !needsReindex) {
        patchTune({
          phase: "confirm_reindex",
          pendingApplyVariant: variant,
          pendingApplySaved: true,
          applyResult: res,
          statusMsg: "Profile saved; shadow reindex required. Press y/Enter to start shadow reindex or n/Esc to skip.",
          statusError: false,
        })
        return
      }
      await deps.refreshDatasets()
      const msg = res.message || `Hot-applied ${variant.label} with zero reindex`
      patchTune({
        phase: "report",
        pendingApplyVariant: null,
        pendingApplySaved: false,
        applyResult: res,
        statusMsg: msg,
        statusError: false,
      })
      deps.setLastNotice(msg)
      deps.showToast(msg, "success", 4200)
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      patchTune({ phase: "report", pendingApplyVariant: null, pendingApplySaved: false, applyResult: null, statusMsg: msg, statusError: true })
      deps.showToast(msg, "error", 4800)
    }
  }

  const confirmShadowReindex = async () => {
    const st = tuneState()
    if (!st || st.phase !== "confirm_reindex") return
    const variant = st.pendingApplyVariant ?? st.report?.variants[st.selectedVariantIdx]
    const alreadySaved = st.pendingApplySaved && Boolean(st.applyResult)
    patchTune({ phase: "applying", statusMsg: `Applying ${variant?.label ?? "profile"} & running shadow reindex...`, statusError: false })
    try {
      let applyRes = alreadySaved ? st.applyResult : null
      if (!alreadySaved && variant) {
        applyRes = await getV2Client().applyAutoTune(st.dataset.id, {
          profile: variant.profile,
          variantName: variant.variantName,
        })
      }
      await deps.reindexDataset(st.dataset.id)
      await deps.refreshDatasets()
      const msg = `Applied ${variant?.label ?? "recommended profile"} & completed shadow reindex`
      patchTune({ phase: "report", pendingApplyVariant: null, pendingApplySaved: false, applyResult: applyRes, statusMsg: msg, statusError: false })
      deps.setLastNotice(msg)
      deps.showToast(msg, "success", 4500)
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      patchTune({ phase: "report", pendingApplyVariant: null, pendingApplySaved: false, applyResult: null, statusMsg: msg, statusError: true })
      deps.showToast(msg, "error", 4800)
    }
  }

  const cancelReindexConfirm = () => {
    if (tuneState()?.phase !== "confirm_reindex") return
    patchTune({
      phase: "report",
      pendingApplyVariant: null,
      pendingApplySaved: false,
      applyResult: null,
      statusMsg: "Cancelled reindex confirmation",
      statusError: false,
    })
  }

  // --- Distill Modal State ---
  const openDistillModal = (opts: { dataset: KnowledgeDatasetView; preview: DistillPreviewResponse }) => {
    deps.onBeforeOpenModal?.()
    closeTuneModal()
    closeMcpModal()
    const copied = opts.preview.candidates.map((c) => ({
      ...c,
      selected: c.selected !== false,
    }))
    setDistillState({
      dataset: opts.dataset,
      preview: opts.preview,
      candidates: copied,
      selectedIdx: 0,
      mergeToWiki: false,
      committing: false,
      statusMsg: null,
      statusError: false,
    })
    setDistillOpen(true)
  }

  const closeDistillModal = () => {
    setDistillOpen(false)
    setDistillState(null)
  }

  const selectDistillIdx = (idx: number) => {
    setDistillState((prev) => {
      if (!prev || prev.candidates.length === 0) return prev
      return { ...prev, selectedIdx: Math.max(0, Math.min(prev.candidates.length - 1, idx)) }
    })
  }

  const toggleDistillCandidate = (idx: number) => {
    setDistillState((prev) => {
      if (!prev || idx < 0 || idx >= prev.candidates.length) return prev
      const next = prev.candidates.map((c, i) => (i === idx ? { ...c, selected: c.selected === false } : c))
      return { ...prev, candidates: next, statusMsg: null, statusError: false }
    })
  }

  const updateDistillCandidate = (idx: number, patch: { title?: string; canonicalAnswer?: string }) => {
    setDistillState((prev) => {
      if (!prev || idx < 0 || idx >= prev.candidates.length) return prev
      const next = prev.candidates.map((c, i) =>
        i === idx
          ? {
              ...c,
              ...(patch.title !== undefined ? { title: patch.title } : {}),
              ...(patch.canonicalAnswer !== undefined ? { canonicalAnswer: patch.canonicalAnswer } : {}),
            }
          : c,
      )
      return { ...prev, candidates: next, statusMsg: "Updated candidate draft", statusError: false }
    })
  }

  const toggleDistillMergeToWiki = () => {
    setDistillState((prev) =>
      prev
        ? {
            ...prev,
            mergeToWiki: !prev.mergeToWiki,
            statusMsg: !prev.mergeToWiki
              ? "Merge approved cards into Knowledge Wiki enabled"
              : "Merge into Knowledge Wiki disabled",
            statusError: false,
          }
        : prev,
    )
  }

  const commitDistill = async () => {
    const st = distillState()
    if (!st || st.committing) return
    const approved = st.candidates.filter((c) => c.selected !== false)
    if (approved.length === 0) {
      setDistillState((prev) =>
        prev
          ? {
              ...prev,
              statusMsg: "No candidates selected — press Space to select at least one, or Esc to discard",
              statusError: true,
            }
          : prev,
      )
      return
    }
    setDistillState((prev) => (prev ? { ...prev, committing: true, statusMsg: "Committing approved cards...", statusError: false } : prev))
    try {
      const res = await getV2Client().commitDistill({
        datasetId: st.dataset.id,
        sourceSessionId: st.preview.sessionId ?? deps.sessionId(),
        approvedBy: "tui-user",
        ...(st.mergeToWiki ? { mergeToWiki: true } : {}),
        candidates: approved,
      })
      await deps.refreshDatasets()
      const wikiNote = res.wikiMerged ? ` · merged to Wiki rev ${res.wikiRevision ?? "?"}` : ""
      const msg = `Committed ${res.committedCount} knowledge card(s) into "${st.dataset.name}"${wikiNote}`
      deps.setLastNotice(msg)
      deps.showToast(msg, "success", 4200)
      closeDistillModal()
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      setDistillState((prev) => (prev ? { ...prev, committing: false, statusMsg: msg, statusError: true } : prev))
      deps.showToast(msg, "error", 4800)
    }
  }

  // --- MCP Modal State ---
  const openMcpModal = (cfg: McpConfigPayload) => {
    deps.onBeforeOpenModal?.()
    closeTuneModal()
    closeDistillModal()
    setMcpConfig(cfg)
    setMcpOpen(true)
  }

  const closeMcpModal = () => {
    setMcpOpen(false)
  }

  const closeAllModals = () => {
    closeTuneModal()
    closeDistillModal()
    closeMcpModal()
  }

  const copyMcpTarget = async (target: McpCopyTarget): Promise<string> => {
    const cfg = mcpConfig()
    if (!cfg) throw new Error("MCP config not loaded")
    const payload = extractMcpCopyPayload(cfg, target)
    const copyFn = deps.onCopyClipboard ?? ((text: string) => copyTextToClipboard(text))
    const res = await copyFn(payload.text)
    if (!res.ok) {
      const errMsg = `Clipboard copy failed: ${res.error ?? "unavailable"}`
      deps.showToast(errMsg, "error", 4200)
      throw new Error(errMsg)
    }
    const msg = `Copied ${payload.label} (${res.chars} chars)`
    deps.setLastNotice(msg)
    deps.showToast(msg, "success", 3600)
    return msg
  }

  const handleV2CommandPayload = (payload?: KbV2CommandPayload) => {
    if (!payload) return
    if (payload.openTune) openTuneModal(payload.openTune)
    if (payload.openDistill) openDistillModal(payload.openDistill)
    if (payload.openMcp) openMcpModal(payload.openMcp.config)
  }

  return {
    getV2Client,
    anyModalOpen,
    closeAllModals,
    tuneOpen,
    tuneState,
    openTuneModal,
    startTuneRun,
    closeTuneModal,
    cancelTune,
    selectTuneVariant,
    switchTuneModeAndRerun,
    rerunTune,
    generateEvalQaAndRerun,
    applySelectedOrRecommended,
    confirmShadowReindex,
    cancelReindexConfirm,
    distillOpen,
    distillState,
    openDistillModal,
    closeDistillModal,
    selectDistillIdx,
    toggleDistillCandidate,
    toggleDistillMergeToWiki,
    updateDistillCandidate,
    commitDistill,
    mcpOpen,
    mcpConfig,
    openMcpModal,
    closeMcpModal,
    copyMcpTarget,
    handleV2CommandPayload,
  }
}

export type TuiKnowledgeV2Controller = ReturnType<typeof createTuiKnowledgeV2Controller>
