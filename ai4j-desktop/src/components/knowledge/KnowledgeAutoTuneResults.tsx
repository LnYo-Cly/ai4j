import {
  AlertCircle,
  CheckCircle2,
  Loader2,
  RefreshCw,
  Sparkles,
  Zap,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import {
  computeProfileDiffEntries,
  formatRatioPercent,
  formatSignedLatencyMs,
  formatSignedRatioDelta,
  resolveAutoTuneApplyPlan,
} from "@/lib/knowledgeV2Utils"
import { buildPlainHealthCheckSummary } from "@/lib/knowledgeV3Utils"
import { cn } from "@/lib/utils"
import type { DatasetView } from "@/types/knowledge"
import type { AutoTuneReport, VariantOutcome } from "@/types/knowledgeV2"

export interface KnowledgeAutoTuneResultsProps {
  dataset: DatasetView
  report: AutoTuneReport | null
  applying: boolean
  applyError: string | null
  onApplyVariant: (variant: VariantOutcome | null) => Promise<void>
  onGoToRun: () => void
}

function deltaToneClass(delta: number | null | undefined, invert = false): string {
  if (typeof delta !== "number" || !Number.isFinite(delta) || Math.abs(delta) < 0.0005) {
    return "text-[var(--ai4j-text-muted)]"
  }
  const good = invert ? delta < 0 : delta > 0
  return good ? "text-[var(--ai4j-success)]" : "text-[var(--ai4j-danger)]"
}

export function KnowledgeAutoTuneResults({
  dataset,
  report,
  applying,
  applyError,
  onApplyVariant,
  onGoToRun,
}: KnowledgeAutoTuneResultsProps) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")

  const sortedVariants = useMemo(
    () =>
      report
        ? [...(report.variants || [])].sort((a, b) => (a.rank || 99) - (b.rank || 99))
        : [],
    [report],
  )

  const [selectedVariantName, setSelectedVariantName] = useState<string | null>(null)

  useEffect(() => {
    setSelectedVariantName(report?.recommendedVariantName ?? null)
  }, [report?.runId, report?.recommendedVariantName])

  if (!report) {
    return (
      <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-5 text-center space-y-2.5">
        <Sparkles className="mx-auto h-5 w-5 text-[var(--ai4j-accent)]" />
        <div className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
          {t("knowledgeV2.autoTune.results.emptyTitle")}
        </div>
        <p className="text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
          {t("knowledgeV2.autoTune.results.emptyDesc")}
        </p>
        <Button variant="primary" size="sm" onClick={onGoToRun}>
          {t("knowledgeV2.autoTune.results.goToRun")}
        </Button>
      </div>
    )
  }

  const selectedVariant =
    sortedVariants.find((v) => v.variantName === selectedVariantName) ??
    sortedVariants.find((v) => v.recommended) ??
    sortedVariants[0] ??
    null

  const applyPlan = resolveAutoTuneApplyPlan(dataset, report, selectedVariant)
  const diffEntries = computeProfileDiffEntries(dataset.profile, applyPlan.profile)
  const activeMetrics = selectedVariant?.metrics ?? report.recommendedMetrics
  const activeDiff = selectedVariant
    ? (selectedVariant.diffVsBaseline ?? null)
    : (report.recommendedDiff ?? null)
  const attributionEntries = Object.entries(activeMetrics?.attributionBreakdown || {}).filter(
    ([, count]) => count > 0,
  )
  const summaryText = isEn
    ? report.summaryEn || report.summaryZh
    : report.summaryZh || report.summaryEn
  const plainSummary = buildPlainHealthCheckSummary(report, i18n.language)

  return (
    <div className="space-y-3.5" data-testid="kb-autotune-results">
      {/* V3 Plain-Language Health Check Summary */}
      {plainSummary && (
        <div
          data-testid="kb-autotune-plain-summary"
          className="rounded-xl border border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] px-3 py-2.5 space-y-1"
        >
          <div className="text-[11px] font-semibold text-[var(--ai4j-accent)]">
            {t("knowledgeV3.autoTune.plainSummaryTitle")}
          </div>
          <p className="text-[11.5px] leading-relaxed text-[var(--ai4j-text-primary)]">
            {plainSummary}
          </p>
        </div>
      )}
      {/* Summary Header Card */}
      <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 space-y-1.5">
        <div className="flex flex-wrap items-center justify-between gap-1.5">
          <span className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--ai4j-accent)]">
            <Sparkles className="h-3 w-3" />
            {t("knowledgeV2.autoTune.results.recommendedBadge")}: {report.recommendedVariantName}
          </span>
          <span className="font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
            {t("knowledgeV2.autoTune.results.elapsedMeta", {
              ms: report.elapsedMs ?? 0,
              cases: report.caseCount ?? 0,
              variants: report.variantCount ?? sortedVariants.length,
            })}
          </span>
        </div>
        {summaryText && (
          <p className="text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">
            {summaryText}
          </p>
        )}
        {report.restrictedToLexicalOnly && (
          <div className="rounded-lg bg-[var(--ai4j-surface-2)] px-2.5 py-1.5 text-[10.5px] text-[var(--ai4j-warning)]">
            {t("knowledgeV2.autoTune.run.lexicalOnlyNote")}
          </div>
        )}
      </div>

      {/* Baseline vs Selected KPI Diff Cards */}
      {activeMetrics && (
        <div className="grid grid-cols-2 gap-2 sm:grid-cols-3" data-testid="kb-autotune-kpis">
          {[
            {
              label: t("knowledgeV2.autoTune.results.kpiRecall"),
              value: formatRatioPercent(activeMetrics.avgRecallAtK),
              delta: formatSignedRatioDelta(activeDiff?.recallAtKDelta),
              tone: deltaToneClass(activeDiff?.recallAtKDelta),
            },
            {
              label: t("knowledgeV2.autoTune.results.kpiMrr"),
              value: formatRatioPercent(activeMetrics.avgMrr),
              delta: formatSignedRatioDelta(activeDiff?.mrrDelta),
              tone: deltaToneClass(activeDiff?.mrrDelta),
            },
            {
              label: t("knowledgeV2.autoTune.results.kpiNdcg"),
              value: formatRatioPercent(activeMetrics.avgNdcg),
              delta: formatSignedRatioDelta(activeDiff?.ndcgDelta),
              tone: deltaToneClass(activeDiff?.ndcgDelta),
            },
            {
              label: t("knowledgeV2.autoTune.results.kpiPassRate"),
              value: formatRatioPercent(activeMetrics.passRate),
              delta: formatSignedRatioDelta(activeDiff?.passRateDelta),
              tone: deltaToneClass(activeDiff?.passRateDelta),
            },
            {
              label: t("knowledgeV2.autoTune.results.kpiLatency"),
              value: `${Math.round(activeMetrics.p95LatencyMs ?? 0)} ms`,
              delta: formatSignedLatencyMs(activeDiff?.p95LatencyMsDelta),
              tone: deltaToneClass(activeDiff?.p95LatencyMsDelta, true),
            },
          ].map((kpi) => (
            <div
              key={kpi.label}
              className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2.5 py-2"
            >
              <div className="text-[10px] font-medium text-[var(--ai4j-text-muted)]">
                {kpi.label}
              </div>
              <div className="mt-0.5 font-mono text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                {kpi.value}
              </div>
              <div className={cn("font-mono text-[10.5px]", kpi.tone)}>{kpi.delta}</div>
            </div>
          ))}
        </div>
      )}

      {/* Ranked Variant List */}
      <div className="space-y-1.5">
        <div className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
          {t("knowledgeV2.autoTune.results.variantsHeading")}
        </div>
        <div className="space-y-1.5">
          {sortedVariants.map((v) => {
            const active = selectedVariant?.variantName === v.variantName
            return (
              <button
                key={v.variantName}
                type="button"
                data-testid={`kb-autotune-variant-${v.variantName}`}
                onClick={() => setSelectedVariantName(v.variantName)}
                className={cn(
                  "w-full rounded-xl border p-2.5 text-left transition-colors cursor-pointer",
                  active
                    ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                    : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] hover:border-[var(--ai4j-border-strong)]",
                )}
              >
                <div className="flex flex-wrap items-center justify-between gap-1.5">
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span className="font-mono text-[11px] font-semibold text-[var(--ai4j-text-muted)]">
                      #{v.rank}
                    </span>
                    <span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                      {v.label || v.variantName}
                    </span>
                  </div>
                  <div className="flex items-center gap-1">
                    {v.recommended && (
                      <span className="rounded-full bg-[var(--ai4j-accent)] px-1.5 py-0.5 text-[9.5px] font-semibold text-[var(--ai4j-accent-fg)]">
                        {t("knowledgeV2.autoTune.results.recommendedBadge")}
                      </span>
                    )}
                    {v.baseline && (
                      <span className="rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[9.5px] font-medium text-[var(--ai4j-text-muted)]">
                        {t("knowledgeV2.autoTune.results.baselineBadge")}
                      </span>
                    )}
                    <span
                      className={cn(
                        "rounded-full px-1.5 py-0.5 text-[9.5px] font-medium",
                        v.requiresReindex
                          ? "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-warning)]"
                          : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-success)]",
                      )}
                    >
                      {v.requiresReindex
                        ? t("knowledgeV2.autoTune.results.reindexBadge")
                        : t("knowledgeV2.autoTune.results.hotApplyBadge")}
                    </span>
                  </div>
                </div>
                <div className="mt-1.5 flex flex-wrap gap-x-3 gap-y-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-secondary)]">
                  <span>Recall {formatRatioPercent(v.metrics.avgRecallAtK)}</span>
                  <span>MRR {formatRatioPercent(v.metrics.avgMrr)}</span>
                  <span>nDCG {formatRatioPercent(v.metrics.avgNdcg)}</span>
                  <span>P95 {Math.round(v.metrics.p95LatencyMs)}ms</span>
                </div>
              </button>
            )
          })}
        </div>
      </div>

      {/* Failure Attribution Breakdown & Insights */}
      <div
        className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 space-y-2"
        data-testid="kb-autotune-attributions"
      >
        <div className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
          {t("knowledgeV2.autoTune.results.attributionHeading")}
        </div>
        {attributionEntries.length > 0 ? (
          <div className="flex flex-wrap gap-1.5">
            {attributionEntries.map(([cause, count]) => (
              <span
                key={cause}
                className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-primary)]"
              >
                <AlertCircle className="h-3 w-3 text-[var(--ai4j-warning)]" />
                <span>{cause}</span>
                <span className="text-[var(--ai4j-text-muted)]">×{count}</span>
              </span>
            ))}
          </div>
        ) : (
          <div className="flex items-center gap-1.5 text-[11px] text-[var(--ai4j-success)]">
            <CheckCircle2 className="h-3.5 w-3.5" />
            <span>{t("knowledgeV2.autoTune.results.attributionEmpty")}</span>
          </div>
        )}
        {selectedVariant?.attributionExplanation && (
          <p className="text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {selectedVariant.attributionExplanation}
          </p>
        )}
        {(report.attributionInsights || []).length > 0 && (
          <ul className="space-y-1 text-[11px] text-[var(--ai4j-text-secondary)]">
            {report.attributionInsights.map((insight, idx) => (
              <li key={idx} className="leading-relaxed">
                • {insight}
              </li>
            ))}
          </ul>
        )}
      </div>

      {/* Parameter Diff Table */}
      <div
        className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 space-y-2"
        data-testid="kb-autotune-param-diff"
      >
        <div className="text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
          {t("knowledgeV2.autoTune.results.paramDiffHeading")}
        </div>
        {diffEntries.length === 0 ? (
          <div className="text-[11px] text-[var(--ai4j-text-muted)]">
            {t("knowledgeV2.autoTune.results.paramDiffEmpty")}
          </div>
        ) : (
          <div className="space-y-1">
            {diffEntries.map((d) => (
              <div
                key={String(d.field)}
                className="flex items-center justify-between gap-2 rounded-lg bg-[var(--ai4j-surface-1)] px-2 py-1 text-[11px]"
              >
                <span className="font-mono text-[var(--ai4j-text-secondary)]">{String(d.field)}</span>
                <div className="flex items-center gap-1.5 font-mono">
                  <span className="text-[var(--ai4j-text-muted)] line-through">{d.baseline}</span>
                  <span className="text-[var(--ai4j-text-dim)]">→</span>
                  <span className="font-semibold text-[var(--ai4j-accent)]">{d.candidate}</span>
                  {d.requiresReindex && (
                    <span className="rounded bg-[var(--ai4j-surface-2)] px-1 text-[9.5px] text-[var(--ai4j-warning)]">
                      {t("knowledgeV2.autoTune.results.reindexBadge")}
                    </span>
                  )}
                </div>
              </div>
            ))}
          </div>
        )}
      </div>

      {applyError && (
        <div
          role="alert"
          className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[11.5px] text-[var(--ai4j-danger)]"
        >
          {applyError}
        </div>
      )}

      {/* Apply CTA */}
      <Button
        variant="primary"
        size="sm"
        className="w-full"
        disabled={applying}
        data-testid="kb-autotune-apply-btn"
        onClick={() => void onApplyVariant(selectedVariant)}
      >
        {applying ? (
          <Loader2 className="h-3.5 w-3.5 animate-spin" />
        ) : applyPlan.requiresReindex ? (
          <RefreshCw className="h-3.5 w-3.5" />
        ) : (
          <Zap className="h-3.5 w-3.5" />
        )}
        <span>
          {applying
            ? t("knowledgeV2.autoTune.results.applying")
            : applyPlan.requiresReindex
              ? t("knowledgeV2.autoTune.results.applyReindexBtn")
              : t("knowledgeV2.autoTune.results.applyHotBtn")}
        </span>
      </Button>
    </div>
  )
}
