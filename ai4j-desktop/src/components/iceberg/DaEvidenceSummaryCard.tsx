import { Globe, MessageSquareQuote } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { formatDaFailureQuote, resolveDaEvidenceView, type DaEvidenceView } from "@/lib/daEvidence"
import { formatRelativeTime } from "@/lib/utils"
import type { HarnessEvidence } from "@/types"

export interface DaEvidenceSummaryCardProps {
  evidence: HarnessEvidence
  onOpenInLivePreview?: (target: string) => void
  onQuoteToComposer?: (text: string) => void
}

const EXIT_TONE: Record<DaEvidenceView["exitTone"], "emerald" | "rose" | "amber"> = { pass: "emerald", fail: "rose", warn: "amber" }
const FAILURE_COLUMNS = ["step", "check", "expected", "actual"] as const
const CARD = "rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3"
const CELL = "px-2 py-1 align-top font-mono text-[var(--ai4j-text-secondary)]"

export function DaEvidenceSummaryCard({ evidence, onOpenInLivePreview, onQuoteToComposer }: DaEvidenceSummaryCardProps) {
  const { t } = useTranslation()
  const view = resolveDaEvidenceView(evidence)
  if (!view) return null
  const canQuote = Boolean(onQuoteToComposer)

  return (
    <div data-testid="da-evidence-card" data-evidence-id={evidence.evidenceId} data-da-exit={view.exitCode ?? ""} data-da-coverage={view.coverageScope ?? ""} className={CARD}>
      <div className="flex flex-wrap items-center gap-1.5">
        <Badge variant="outline">{evidence.kind || "EVIDENCE"}</Badge>
        {view.exitLabel && <Badge data-testid="da-evidence-exit" variant={EXIT_TONE[view.exitTone]}>{view.exitCode !== null ? `exit ${view.exitCode} · ${view.exitLabel}` : view.exitLabel}</Badge>}
        {view.coverageScope && <Badge data-testid="da-evidence-coverage" variant={view.coverageScope === "FULL" ? "emerald" : "blue"}>{view.coverageScope}</Badge>}
        {view.compareRegressed && <Badge variant="rose">{t("daEvidence.compareRegressed")}</Badge>}
        {view.lintFailed && <Badge variant="amber">{t("daEvidence.lintFailed")}</Badge>}
        {view.totalCases !== null && <Badge variant="default">{view.passedCases}/{view.totalCases}</Badge>}
        {evidence.createdAtEpochMs && <span className="text-[var(--ai4j-text-dim)]">{formatRelativeTime(evidence.createdAtEpochMs)}</span>}
      </div>

      {evidence.summary && <div className="mt-1.5 break-all font-mono text-[var(--ai4j-text-secondary)]">{evidence.summary}</div>}
      {evidence.location && <div className="mt-1 break-all font-mono text-[var(--ai4j-text-muted)]">{evidence.location}</div>}

      {view.failures.length > 0 && (
        <div className="mt-2 overflow-x-auto">
          <table data-testid="da-evidence-failures" className="w-full border-collapse text-left">
            <caption className="pb-1 text-left text-[var(--ai4j-text-dim)]">{t("daEvidence.failedAssertions")}</caption>
            <thead>
              <tr className="border-b border-[var(--ai4j-border-subtle)] text-[var(--ai4j-text-dim)]">
                {FAILURE_COLUMNS.map((col) => <th key={col} scope="col" className="px-2 py-1 font-medium">{col}</th>)}
                {canQuote && <th scope="col" className="w-8 px-2 py-1"><span className="sr-only">{t("daEvidence.quoteFailure")}</span></th>}
              </tr>
            </thead>
            <tbody>
              {view.failures.map((row, idx) => (
                <tr key={`${row.step}:${row.check}:${idx}`} className="border-b border-[var(--ai4j-border-subtle)]/60 last:border-b-0">
                  {FAILURE_COLUMNS.map((col) => <td key={col} className={CELL}>{row[col]}</td>)}
                  {canQuote && (
                    <td className="px-2 py-1 align-top">
                      <button type="button" data-testid="da-evidence-quote" title={t("daEvidence.quoteFailure")} aria-label={t("daEvidence.quoteFailure")} onClick={() => onQuoteToComposer?.(formatDaFailureQuote(row, view.target))} className="cursor-pointer rounded p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-accent)]">
                        <MessageSquareQuote className="h-3.5 w-3.5" />
                      </button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {(view.coveredModules.length > 0 || view.coverageExplanation) && (
        <div data-testid="da-evidence-modules" className="mt-2 space-y-1">
          {view.coveredModules.length > 0 && (
            <div className="flex flex-wrap items-center gap-1">
              <span className="text-[var(--ai4j-text-dim)]">{t("daEvidence.coveredModules")}</span>
              {view.coveredModules.map((mod) => <Badge key={mod} variant="outline" className="font-mono">{mod}</Badge>)}
            </div>
          )}
          {view.coverageExplanation && <p className="leading-relaxed text-[var(--ai4j-text-muted)]">{view.coverageExplanation}</p>}
        </div>
      )}

      {view.reportPath && onOpenInLivePreview && (
        <div className="mt-2">
          <Button size="sm" variant="outline" data-testid="da-evidence-open-report" onClick={() => onOpenInLivePreview(view.reportPath!)}>
            <Globe className="h-3.5 w-3.5" />
            <span>{t("daEvidence.openReport")}</span>
          </Button>
        </div>
      )}
    </div>
  )
}
