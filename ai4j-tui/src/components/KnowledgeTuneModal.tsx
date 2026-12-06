import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createMemo } from "solid-js"
import { clipDisplayWidth } from "../lib/displayWidth.js"
import { sliceSlidingWindow } from "../lib/kbFormat.js"
import type { AutoTuneProgressEvent, VariantOutcome } from "../lib/kbV2Client.js"
import type { TuneModalState } from "../lib/kbV2State.js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface KnowledgeTuneModalProps {
  open: boolean
  theme: ResolvedTheme
  state: TuneModalState | null
  onSelectVariant: (idx: number) => void
  onStartRun?: () => void | Promise<void>
  onCancelRun: () => void
  onApply: () => void | Promise<void>
  onConfirmReindex: () => void | Promise<void>
  onCancelReindexConfirm: () => void
  onSwitchMode: () => void
  onRerun: () => void
  onGenerateQa: () => void
  onClose: () => void
}

function pct(value: number | undefined): string {
  if (value == null || !Number.isFinite(value)) return "0.0%"
  return `${(value * 100).toFixed(1)}%`
}

function signedPct(delta: number | undefined): string {
  if (delta == null || !Number.isFinite(delta) || Math.abs(delta) < 0.0005) return " 0.0%"
  const sign = delta > 0 ? "+" : ""
  return `${sign}${(delta * 100).toFixed(1)}%`
}

function buildProgressBar(progress: AutoTuneProgressEvent, width: number): string {
  const ratio = Math.max(0, Math.min(1, (progress.percent ?? 0) / 100))
  const filled = Math.max(ratio > 0 ? 1 : 0, Math.round(ratio * width))
  return `${"█".repeat(filled)}${"░".repeat(Math.max(0, width - filled))}`
}

function formatProfileLine(v: VariantOutcome): string {
  const p = v.profile ?? {}
  const parts: string[] = []
  if (p.chunker) parts.push(`chunker=${p.chunker}${p.chunkSize ? `(${p.chunkSize}/${p.chunkOverlap ?? 0})` : ""}`)
  if (p.retrievalMode) parts.push(`mode=${p.retrievalMode}`)
  if (p.topK != null) parts.push(`topK=${p.topK}`)
  if (p.searchTopK != null) parts.push(`pool=${p.searchTopK}`)
  if (p.hybridVectorWeight != null) parts.push(`vecW=${p.hybridVectorWeight.toFixed(2)}`)
  if (p.enableReranker) parts.push("rerank=on")
  if (p.enableQueryPlanner) parts.push("planner=on")
  return parts.join(" · ") || "default profile"
}

export function KnowledgeTuneModal(props: KnowledgeTuneModalProps) {
  const dims = useTerminalDimensions()
  const isNarrow = () => dims().width < 98
  const isShort = () => dims().height <= 26
  const isCompact = () => isNarrow() || isShort()
  const innerWidth = () => Math.max(40, dims().width - (isCompact() ? 6 : 12))

  const selectedVariant = createMemo<VariantOutcome | null>(() => {
    const rep = props.state?.report
    if (!rep || rep.variants.length === 0) return null
    return rep.variants[props.state?.selectedVariantIdx ?? 0] ?? rep.variants[0] ?? null
  })

  const visibleVariants = createMemo(() => {
    const variants = props.state?.report?.variants ?? []
    const maxRows = isShort() ? (props.state?.phase === "ready" ? 3 : 4) : 7
    return sliceSlidingWindow(variants, props.state?.selectedVariantIdx ?? 0, maxRows)
  })

  useKeyboard((key: KeyEvent) => {
    if (!props.open || !props.state) return
    const phase = props.state.phase

    if (phase === "running") {
      if (key.name === "escape") {
        key.preventDefault()
        props.onCancelRun()
      }
      return
    }

    if (phase === "applying") {
      return
    }

    if (phase === "loading") {
      if (key.name === "escape" || key.name === "q") {
        key.preventDefault()
        props.onClose()
      }
      return
    }

    if (phase === "confirm_reindex") {
      if (key.name === "y" || key.name === "return" || key.name === "enter") {
        key.preventDefault()
        void props.onConfirmReindex()
        return
      }
      if (key.name === "n" || key.name === "escape") {
        key.preventDefault()
        props.onCancelReindexConfirm()
      }
      return
    }

    if (key.name === "escape" || key.name === "q") {
      key.preventDefault()
      props.onClose()
      return
    }

    if (
      (phase === "ready" || phase === "error") &&
      (key.name === "y" || key.name === "return" || key.name === "enter")
    ) {
      key.preventDefault()
      if (props.onStartRun) void props.onStartRun()
      else props.onRerun()
      return
    }

    const variants = props.state.report?.variants ?? []
    if ((key.name === "down" || key.name === "j") && variants.length > 0) {
      key.preventDefault()
      props.onSelectVariant(Math.min(variants.length - 1, props.state.selectedVariantIdx + 1))
      return
    }
    if ((key.name === "up" || key.name === "k") && variants.length > 0) {
      key.preventDefault()
      props.onSelectVariant(Math.max(0, props.state.selectedVariantIdx - 1))
      return
    }
    if (
      (key.name === "a" || (phase === "report" && (key.name === "return" || key.name === "enter"))) &&
      props.state.report
    ) {
      key.preventDefault()
      void props.onApply()
      return
    }
    if (key.name === "d") {
      key.preventDefault()
      props.onSwitchMode()
      return
    }
    if (key.name === "r") {
      key.preventDefault()
      props.onRerun()
      return
    }
    if (key.name === "g") {
      key.preventDefault()
      props.onGenerateQa()
    }
  })

  return (
    <Show when={props.open && props.state}>
      {(st) => (
        <box
          position="absolute"
          top={isCompact() ? 1 : 2}
          left={isCompact() ? 1 : 3}
          right={isCompact() ? 1 : 3}
          bottom={isCompact() ? 1 : 2}
          border={true}
          borderStyle="rounded"
          borderColor={st().mode === "DEEP_PIPELINE" ? props.theme.accent : props.theme.primary}
          backgroundColor={props.theme.backgroundOverlay}
          flexDirection="column"
          paddingLeft={1}
          paddingRight={1}
          paddingTop={isShort() ? 0 : 1}
          paddingBottom={isShort() ? 0 : 1}
          gap={isShort() ? 0 : 1}
          zIndex={62}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <box flexDirection="row" gap={1} flexShrink={1}>
              <text fg={props.theme.primary} flexShrink={0}>
                <b>AI Auto-Tune</b>
              </text>
              <text fg={props.theme.text}>{clipDisplayWidth(st().dataset.name, isNarrow() ? 18 : 26)}</text>
              <text fg={st().mode === "DEEP_PIPELINE" ? props.theme.accent : props.theme.info} flexShrink={0}>
                [{st().mode === "DEEP_PIPELINE" ? "DEEP" : "FAST"}]
              </text>
              <Show when={st().useLlmJudge}>
                <text fg={props.theme.warning} flexShrink={0}>[Judge]</text>
              </Show>
            </box>
            <text fg={props.theme.textDim} flexShrink={0}>
              {st().phase === "running"
                ? "Esc cancel"
                : st().phase === "applying"
                  ? "Applying..."
                  : "Esc close"}
            </text>
          </box>

          {/* Estimate Strip */}
          <Show when={st().estimate}>
            {(est) => (
              <box
                flexDirection="column"
                width="100%"
                backgroundColor={props.theme.backgroundPanel}
                border={["left"]}
                borderColor={props.theme.info}
                paddingLeft={1}
                paddingRight={1}
                flexShrink={0}
              >
                <text fg={props.theme.info}>
                  <b>Estimate:</b>{" "}
                  {clipDisplayWidth(
                    `${est().caseCount} cases · ${est().documentCount} docs · ${est().variantCount} variants (${est().reindexedVariantCount} shadow) · emb=${est().estimatedEmbeddingCalls} llm=${est().estimatedLlmCalls}`,
                    Math.max(20, innerWidth() - 12),
                  )}
                </text>
                <Show when={est().restrictedToLexicalOnly}>
                  <text fg={props.theme.warning}>
                    {clipDisplayWidth(
                      "Lexical-only mode (BM25): embedding index not configured for this dataset.",
                      Math.max(20, innerWidth() - 3),
                    )}
                  </text>
                </Show>
                <Show when={!isShort() && est().warnings.length > 0 && !est().restrictedToLexicalOnly}>
                  <text fg={props.theme.textDim}>
                    {clipDisplayWidth(est().warnings[0], Math.max(20, innerWidth() - 3))}
                  </text>
                </Show>
              </box>
            )}
          </Show>

          {/* Ready Estimate Confirmation Banner */}
          <Show when={st().phase === "ready"}>
            <box
              flexDirection="column"
              width="100%"
              backgroundColor={props.theme.backgroundPanel}
              border={["left"]}
              borderColor={props.theme.primary}
              paddingLeft={1}
              paddingRight={1}
              flexShrink={0}
            >
              <text fg={props.theme.primary}>
                <b>
                  {clipDisplayWidth(
                    `Ready to Run ${st().mode === "DEEP_PIPELINE" ? "DEEP_PIPELINE" : "FAST_RETRIEVAL"} Evaluation`,
                    Math.max(24, innerWidth() - 3),
                  )}
                </b>
              </text>
              <text fg={props.theme.textMuted}>
                {clipDisplayWidth(
                  "Press y / Enter to start benchmark · d switch FAST/DEEP · g regen QA · Esc close",
                  Math.max(24, innerWidth() - 3),
                )}
              </text>
            </box>
          </Show>

          {/* Progress View */}
          <Show when={st().phase === "loading" || st().phase === "running" || st().phase === "applying"}>
            <box
              flexDirection="column"
              width="100%"
              backgroundColor={props.theme.backgroundPanel}
              border={true}
              borderStyle="single"
              borderColor={props.theme.primary}
              paddingLeft={1}
              paddingRight={1}
              paddingTop={isShort() ? 0 : 1}
              paddingBottom={isShort() ? 0 : 1}
              gap={0}
              flexShrink={0}
            >
              <Show
                when={st().progress}
                fallback={
                  <text fg={props.theme.info}>
                    {clipDisplayWidth(st().statusMsg || "Preparing auto-tune...", Math.max(24, innerWidth() - 4))}
                  </text>
                }
              >
                {(prog) => (
                  <>
                    <text fg={props.theme.primary}>
                      <b>
                        {clipDisplayWidth(
                          `${buildProgressBar(prog(), isNarrow() ? 16 : 28)} ${prog().percent}% · ${prog().stage}`,
                          Math.max(24, innerWidth() - 4),
                        )}
                      </b>
                    </text>
                    <text fg={props.theme.text}>
                      {clipDisplayWidth(
                        `Variant ${prog().variantIndex}/${Math.max(1, prog().totalVariants)}${prog().variantName ? ` (${prog().variantName})` : ""} · Cases ${prog().completedCases}/${prog().totalCases}`,
                        Math.max(24, innerWidth() - 4),
                      )}
                    </text>
                    <text fg={props.theme.textMuted}>
                      {clipDisplayWidth(prog().message || "", Math.max(24, innerWidth() - 4))}
                    </text>
                  </>
                )}
              </Show>
              <Show when={st().phase === "running"}>
                <text fg={props.theme.warning}>
                  {clipDisplayWidth(
                    "Press Esc to cancel active run cleanly (zero live index mutation).",
                    Math.max(24, innerWidth() - 4),
                  )}
                </text>
              </Show>
            </box>
          </Show>

          {/* Shadow Reindex Confirmation Banner */}
          <Show when={st().phase === "confirm_reindex"}>
            <box
              flexDirection="column"
              width="100%"
              backgroundColor={props.theme.toolErrorBg}
              border={["left"]}
              borderColor={props.theme.warning}
              paddingLeft={1}
              paddingRight={1}
              flexShrink={0}
            >
              <text fg={props.theme.warning}>
                <b>⚠ Shadow Reindex Confirmation Required</b>
              </text>
              <text fg={props.theme.text}>
                {clipDisplayWidth(
                  `Variant "${st().pendingApplyVariant?.label ?? st().report?.recommendedVariantName}" updates chunking/ingestion parameters.`,
                  Math.max(24, innerWidth() - 3),
                )}
              </text>
              <text fg={props.theme.textMuted}>
                {clipDisplayWidth(
                  "Press y / Enter to confirm isolated shadow rebuild, or n / Esc to cancel.",
                  Math.max(24, innerWidth() - 3),
                )}
              </text>
            </box>
          </Show>

          {/* Ranked Variants Comparison Table */}
          <Show when={st().report}>
            {(rep) => (
              <box flexDirection="column" flexGrow={1} flexShrink={1} width="100%" gap={isShort() ? 0 : 1}>
                <box flexDirection="column" width="100%" gap={0}>
                  <box flexDirection="row" justifyContent="space-between" width="100%" paddingLeft={1} paddingRight={1}>
                    <text fg={props.theme.accent}>
                      <b>
                        {clipDisplayWidth(
                          `${st().phase === "ready" ? "[Last] " : ""}Ranked Variants vs Baseline (${rep().caseCount} cases · ${rep().elapsedMs}ms)`,
                          Math.max(20, innerWidth() - (isNarrow() ? 22 : 42)),
                        )}
                      </b>
                    </text>
                    <text fg={props.theme.textDim} flexShrink={0}>
                      {isNarrow() ? "Recall/MRR/P95" : "Recall@K  MRR    nDCG   P95    ΔRecall"}
                    </text>
                  </box>
                  <For each={visibleVariants().items}>
                    {(variant, localIdx) => {
                      const active = () => visibleVariants().start + localIdx() === st().selectedVariantIdx
                      const delta = variant.diffVsBaseline?.recallAtKDelta ?? 0
                      const deltaColor = () =>
                        delta > 0.001
                          ? props.theme.success
                          : delta < -0.001
                            ? props.theme.error
                            : props.theme.textDim
                      const tag = variant.recommended ? "★ " : variant.baseline ? "• " : "  "
                      const reindexBadge = variant.requiresReindex ? "[reindex]" : ""
                      const nameMax = isNarrow() ? Math.max(14, innerWidth() - 40) : Math.max(22, innerWidth() - 56)
                      return (
                        <box
                          flexDirection="row"
                          justifyContent="space-between"
                          width="100%"
                          backgroundColor={active() ? props.theme.backgroundElement : props.theme.backgroundOverlay}
                          paddingLeft={1}
                          paddingRight={1}
                        >
                          <box flexDirection="row" gap={1} flexShrink={1}>
                            <text fg={active() ? props.theme.primary : props.theme.textDim} flexShrink={0}>
                              {active() ? "▶" : " "}#{variant.rank}
                            </text>
                            <text fg={variant.recommended ? props.theme.success : active() ? props.theme.text : props.theme.textMuted}>
                              <b>
                                {tag}
                                {clipDisplayWidth(variant.label || variant.variantName, nameMax)}
                              </b>
                            </text>
                            <Show when={variant.baseline && !isNarrow()}>
                              <text fg={props.theme.textDim} flexShrink={0}>[base]</text>
                            </Show>
                            <Show when={reindexBadge.length > 0}>
                              <text fg={props.theme.warning} flexShrink={0}>{reindexBadge}</text>
                            </Show>
                          </box>
                          <box flexDirection="row" gap={1} flexShrink={0}>
                            <Show
                              when={!isNarrow()}
                              fallback={
                                <text fg={active() ? props.theme.text : props.theme.textMuted}>
                                  {pct(variant.metrics.avgRecallAtK)}/{pct(variant.metrics.avgMrr)}/{variant.metrics.p95LatencyMs}ms
                                </text>
                              }
                            >
                              <text fg={active() ? props.theme.text : props.theme.textMuted}>
                                {pct(variant.metrics.avgRecallAtK).padStart(6)}{" "}
                                {pct(variant.metrics.avgMrr).padStart(6)}{" "}
                                {pct(variant.metrics.avgNdcg).padStart(6)}{" "}
                                {`${variant.metrics.p95LatencyMs}ms`.padStart(6)}
                              </text>
                              <text fg={deltaColor()}>{signedPct(delta).padStart(7)}</text>
                            </Show>
                          </box>
                        </box>
                      )
                    }}
                  </For>
                </box>

                {/* Selected Variant Profile + Failure Attribution */}
                <Show when={selectedVariant()}>
                  {(sv) => (
                    <box
                      flexDirection="column"
                      width="100%"
                      backgroundColor={props.theme.backgroundPanel}
                      border={["left"]}
                      borderColor={sv().recommended ? props.theme.success : props.theme.borderSubtle}
                      paddingLeft={1}
                      paddingRight={1}
                      gap={0}
                    >
                      <text fg={props.theme.primary}>
                        <b>Profile:</b> {clipDisplayWidth(formatProfileLine(sv()), Math.max(20, innerWidth() - 12))}
                      </text>
                      <Show when={!isShort() && sv().attributionExplanation}>
                        <text fg={props.theme.textMuted}>
                          <b>Why:</b> {clipDisplayWidth(sv().attributionExplanation!, Math.max(20, innerWidth() - 8))}
                        </text>
                      </Show>
                      <Show when={rep().attributionInsights.length > 0}>
                        <text fg={props.theme.info}>
                          <b>Attribution:</b> {clipDisplayWidth(rep().attributionInsights[0], Math.max(20, innerWidth() - 16))}
                        </text>
                      </Show>
                    </box>
                  )}
                </Show>
              </box>
            )}
          </Show>

          {/* Status line */}
          <Show when={st().statusMsg && st().phase !== "running"}>
            <text fg={st().statusError ? props.theme.error : props.theme.success} flexShrink={0}>
              {clipDisplayWidth(st().statusMsg!, innerWidth())}
            </text>
          </Show>

          {/* Footer keybindings */}
          <box flexDirection="row" justifyContent="space-between" width="100%" flexShrink={0}>
            <text fg={props.theme.textDim}>
              {clipDisplayWidth(
                st().phase === "running"
                  ? "Esc cancel active run"
                  : st().phase === "applying"
                    ? "Applying profile & updating index... please wait"
                    : st().phase === "loading"
                      ? "Loading estimate & report... · Esc close"
                      : st().phase === "confirm_reindex"
                        ? "y/Enter confirm shadow reindex · n/Esc back"
                        : st().phase === "ready"
                          ? "y/Enter start run · d fast/deep · g gen-qa · Esc close"
                          : "j/k variant · a/Enter apply · d fast/deep · g gen-qa · r rerun · Esc",
                Math.max(24, innerWidth() - 10),
              )}
            </text>
            <text fg={props.theme.textDim} flexShrink={0}>/kb tune</text>
          </box>
        </box>
      )}
    </Show>
  )
}
