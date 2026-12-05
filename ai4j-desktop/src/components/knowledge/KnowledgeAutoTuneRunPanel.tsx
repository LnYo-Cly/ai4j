import {
  AlertTriangle,
  FlaskConical,
  HeartPulse,
  Loader2,
  Play,
  Square,
  Zap,
} from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type {
  AutoTuneEstimate,
  AutoTuneProgressEvent,
  TuneMode,
} from "@/types/knowledgeV2"

export interface KnowledgeAutoTuneRunPanelProps {
  mode: TuneMode
  useLlmJudge: boolean
  autoGenerateEvalIfEmpty: boolean
  estimate: AutoTuneEstimate | null
  estimateLoading: boolean
  estimateError: string | null
  running: boolean
  cancelling: boolean
  progress: AutoTuneProgressEvent | null
  runError: string | null
  cancelledNotice: string | null
  onChangeMode: (mode: TuneMode) => void
  onChangeUseLlmJudge: (v: boolean) => void
  onChangeAutoGenerateEvalIfEmpty: (v: boolean) => void
  onStart: () => void
  onOneClickHealthCheck?: () => void
  onCancel: () => void
}

export function KnowledgeAutoTuneRunPanel({
  mode,
  useLlmJudge,
  autoGenerateEvalIfEmpty,
  estimate,
  estimateLoading,
  estimateError,
  running,
  cancelling,
  progress,
  runError,
  cancelledNotice,
  onChangeMode,
  onChangeUseLlmJudge,
  onChangeAutoGenerateEvalIfEmpty,
  onStart,
  onOneClickHealthCheck,
  onCancel,
}: KnowledgeAutoTuneRunPanelProps) {
  const { t } = useTranslation()
  const pct = Math.max(0, Math.min(100, progress?.percent ?? (running ? 5 : 0)))

  return (
    <div className="space-y-3.5" data-testid="kb-autotune-run-panel">
      {/* V3 1-Click Health Check & Optimize Shortcut */}
      <div className="rounded-xl border border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] p-3 space-y-2">
        <div className="flex items-center gap-1.5 text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
          <HeartPulse className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
          <span>{t("knowledgeV3.autoTune.healthCheckTitle")}</span>
        </div>
        <p className="text-[11px] leading-relaxed text-[var(--ai4j-text-secondary)]">
          {t("knowledgeV3.autoTune.healthCheckDesc")}
        </p>
        <Button
          variant="primary"
          size="sm"
          className="w-full"
          disabled={running}
          data-testid="kb-health-check-btn"
          onClick={() => (onOneClickHealthCheck ? onOneClickHealthCheck() : onStart())}
        >
          {running ? (
            <Loader2 className="h-3.5 w-3.5 animate-spin" />
          ) : (
            <HeartPulse className="h-3.5 w-3.5" />
          )}
          <span>
            {running
              ? t("knowledgeV3.autoTune.healthCheckRunning")
              : t("knowledgeV3.autoTune.healthCheckBtn")}
          </span>
        </Button>
      </div>
      <div className="space-y-2">
        <div className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
          {t("knowledgeV2.autoTune.run.modeHeading")}
        </div>
        {[
          {
            id: "FAST_RETRIEVAL" as TuneMode,
            icon: <Zap className="h-3.5 w-3.5 text-[var(--ai4j-success)]" />,
            title: t("knowledgeV2.autoTune.run.fastTitle"),
            badge: t("knowledgeV2.autoTune.run.fastBadge"),
            desc: t("knowledgeV2.autoTune.run.fastDesc"),
          },
          {
            id: "DEEP_PIPELINE" as TuneMode,
            icon: <FlaskConical className="h-3.5 w-3.5 text-[var(--ai4j-warning)]" />,
            title: t("knowledgeV2.autoTune.run.deepTitle"),
            badge: t("knowledgeV2.autoTune.run.deepBadge"),
            desc: t("knowledgeV2.autoTune.run.deepDesc"),
          },
        ].map((opt) => {
          const selected = mode === opt.id
          return (
            <button
              key={opt.id}
              type="button"
              disabled={running}
              data-testid={`kb-autotune-mode-${opt.id}`}
              onClick={() => onChangeMode(opt.id)}
              className={cn(
                "w-full rounded-xl border p-2.5 text-left transition-colors cursor-pointer disabled:opacity-60",
                selected
                  ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                  : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]",
              )}
            >
              <div className="flex flex-wrap items-center justify-between gap-1.5">
                <span className="inline-flex items-center gap-1.5 text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                  {opt.icon}
                  {opt.title}
                </span>
                <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10px] font-medium text-[var(--ai4j-text-secondary)]">
                  {opt.badge}
                </span>
              </div>
              <p className="mt-1 text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
                {opt.desc}
              </p>
            </button>
          )
        })}
      </div>

      {/* Options */}
      <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 space-y-2.5">
        <label className="flex items-center justify-between gap-2 text-[11.5px] text-[var(--ai4j-text-secondary)] cursor-pointer">
          <span>{t("knowledgeV2.autoTune.run.useLlmJudgeLabel")}</span>
          <Switch
            disabled={running || estimate?.llmConfigured === false}
            checked={useLlmJudge}
            onCheckedChange={onChangeUseLlmJudge}
          />
        </label>
        {estimate?.llmConfigured === false && (
          <div className="text-[10.5px] text-[var(--ai4j-text-muted)]">
            {t("knowledgeV2.autoTune.run.useLlmJudgeNoModel")}
          </div>
        )}
        <label className="flex items-center justify-between gap-2 text-[11.5px] text-[var(--ai4j-text-secondary)] cursor-pointer">
          <span>{t("knowledgeV2.autoTune.run.autoGenIfEmptyLabel")}</span>
          <Switch
            disabled={running}
            checked={autoGenerateEvalIfEmpty}
            onCheckedChange={onChangeAutoGenerateEvalIfEmpty}
          />
        </label>
      </div>

      {/* Pre-flight Estimate */}
      <div
        className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 space-y-2"
        data-testid="kb-autotune-estimate"
      >
        <div className="flex items-center justify-between">
          <span className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
            {t("knowledgeV2.autoTune.run.estimateHeading")}
          </span>
          {estimateLoading && (
            <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" />
          )}
        </div>
        {estimateError && (
          <div
            role="alert"
            className="rounded-lg border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[11px] text-[var(--ai4j-danger)]"
          >
            {estimateError}
          </div>
        )}
        {estimate && (
          <>
            <div className="grid grid-cols-2 gap-2 text-[11px]">
              <div className="rounded-lg bg-[var(--ai4j-surface-1)] px-2 py-1.5">
                <div className="text-[10px] text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV2.autoTune.run.estVariants")}
                </div>
                <div className="font-mono text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                  {estimate.variantCount}
                </div>
              </div>
              <div className="rounded-lg bg-[var(--ai4j-surface-1)] px-2 py-1.5">
                <div className="text-[10px] text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV2.autoTune.run.estCases")}
                </div>
                <div className="font-mono text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                  {estimate.caseCount}
                </div>
              </div>
              <div className="rounded-lg bg-[var(--ai4j-surface-1)] px-2 py-1.5">
                <div className="text-[10px] text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV2.autoTune.run.estEmbeddingCalls")}
                </div>
                <div className="font-mono text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                  {estimate.estimatedEmbeddingCalls}
                </div>
              </div>
              <div className="rounded-lg bg-[var(--ai4j-surface-1)] px-2 py-1.5">
                <div className="text-[10px] text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV2.autoTune.run.estLlmCalls")}
                </div>
                <div className="font-mono text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                  {estimate.estimatedLlmCalls}
                </div>
              </div>
            </div>
            {estimate.reindexedVariantCount > 0 && (
              <div className="text-[11px] text-[var(--ai4j-warning)]">
                {t("knowledgeV2.autoTune.run.estReindexVariants")}:{" "}
                <span className="font-mono font-semibold">{estimate.reindexedVariantCount}</span>
              </div>
            )}
            {estimate.candidateVariantNames.length > 0 && (
              <div className="flex flex-wrap items-center gap-1 pt-0.5">
                <span className="text-[10.5px] text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV2.autoTune.run.estCandidatesLabel")}
                </span>
                {estimate.candidateVariantNames.map((name) => (
                  <span
                    key={name}
                    className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10px] text-[var(--ai4j-text-secondary)]"
                  >
                    {name}
                  </span>
                ))}
              </div>
            )}
            {estimate.warnings.map((w, idx) => (
              <div
                key={idx}
                className="flex items-start gap-1.5 rounded-lg bg-[var(--ai4j-surface-2)] px-2.5 py-1.5 text-[10.5px] text-[var(--ai4j-warning)]"
              >
                <AlertTriangle className="mt-0.5 h-3 w-3 shrink-0" />
                <span>{w}</span>
              </div>
            ))}
          </>
        )}
      </div>

      {/* Live SSE Progress */}
      {running && (
        <div
          className="rounded-xl border border-[var(--ai4j-accent)] bg-[var(--ai4j-surface-0)] p-3 space-y-2"
          data-testid="kb-autotune-progress"
        >
          <div className="flex items-center justify-between text-[11px] text-[var(--ai4j-text-secondary)]">
            <span className="truncate">
              {t("knowledgeV2.autoTune.run.progressLabel", {
                stage: progress?.stage || "preparing",
                vIdx: progress?.variantIndex ?? 0,
                vTotal: progress?.totalVariants ?? estimate?.variantCount ?? 0,
                cDone: progress?.completedCases ?? 0,
                cTotal: progress?.totalCases ?? estimate?.caseCount ?? 0,
              })}
            </span>
            <span className="font-mono font-semibold text-[var(--ai4j-accent)]">{pct}%</span>
          </div>
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ai4j-surface-3)]">
            <div
              className="h-full rounded-full bg-[var(--ai4j-accent)] transition-all duration-200"
              style={{ width: `${pct}%` }}
            />
          </div>
          {progress?.message && (
            <div className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
              {progress.message}
            </div>
          )}
        </div>
      )}

      {cancelledNotice && !running && (
        <div className="rounded-xl border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-0)] px-3 py-2 text-[11.5px] text-[var(--ai4j-warning)]">
          {cancelledNotice}
        </div>
      )}

      {runError && !running && (
        <div
          role="alert"
          className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[11.5px] text-[var(--ai4j-danger)]"
        >
          {runError}
        </div>
      )}

      {/* Run / Cancel CTA */}
      <div className="flex items-center gap-2">
        {running ? (
          <Button
            variant="destructive"
            size="sm"
            className="w-full"
            disabled={cancelling}
            data-testid="kb-autotune-cancel-btn"
            onClick={onCancel}
          >
            <Square className="h-3.5 w-3.5" />
            <span>
              {cancelling
                ? t("knowledgeV2.autoTune.run.cancelling")
                : t("knowledgeV2.autoTune.run.cancelBtn")}
            </span>
          </Button>
        ) : (
          <Button
            variant="primary"
            size="sm"
            className="w-full"
            data-testid="kb-autotune-start-btn"
            onClick={onStart}
          >
            <Play className="h-3.5 w-3.5" />
            <span>{t("knowledgeV2.autoTune.run.startBtn")}</span>
          </Button>
        )}
      </div>
    </div>
  )
}
