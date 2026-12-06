import { Loader2, Sparkles } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import type { WikiCompileEstimate, WikiCompileProgressEvent } from "@/types/knowledgeV3"

export interface KnowledgeWikiCompileBarProps {
  estimate: WikiCompileEstimate | null
  estimating?: boolean
  incremental: boolean
  compiling: boolean
  progress: WikiCompileProgressEvent | null
  onToggleIncremental: (next: boolean) => void
  onDismissEstimate: () => void
  onConfirmCompile: () => void
}

export function KnowledgeWikiCompileBar({
  estimate,
  estimating = false,
  incremental,
  compiling,
  progress,
  onToggleIncremental,
  onDismissEstimate,
  onConfirmCompile,
}: KnowledgeWikiCompileBarProps) {
  const { t } = useTranslation()
  const pct = Math.max(0, Math.min(100, progress?.progressPercent ?? (compiling ? 8 : 0)))

  return (
    <>
      {estimate && !compiling && (
        <div
          data-testid="kb-wiki-estimate-banner"
          className="rounded-xl border border-[var(--ai4j-accent)] bg-[var(--ai4j-surface-1)] p-3.5 space-y-2.5"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <div className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
                {t("knowledgeV3.wiki.estimateTitle")}
              </div>
              <p className="text-[11px] text-[var(--ai4j-text-muted)]">
                {t("knowledgeV3.wiki.estimateDesc")}
              </p>
            </div>
            <label className="inline-flex items-center gap-2 text-[11px] text-[var(--ai4j-text-secondary)] cursor-pointer">
              {estimating && (
                <Loader2
                  data-testid="kb-wiki-estimate-loading"
                  className="h-3 w-3 animate-spin text-[var(--ai4j-accent)]"
                />
              )}
              <span>{t("knowledgeV3.wiki.incrementalToggle")}</span>
              <Switch
                disabled={estimating}
                checked={incremental}
                onCheckedChange={onToggleIncremental}
              />
            </label>
          </div>

          <div className="flex flex-wrap gap-3 text-[11.5px] text-[var(--ai4j-text-secondary)]">
            <span>
              {t("knowledgeV3.wiki.estimateDocs", {
                toProcess: estimate.docsToProcess,
                total: estimate.totalDocs,
                skipped: estimate.docsSkipped,
              })}
            </span>
            <span className="font-mono">
              {t("knowledgeV3.wiki.estimateCalls", {
                calls: estimate.estimatedLlmCalls,
                inTok: estimate.estimatedInputTokens,
                outTok: estimate.estimatedOutputTokens,
              })}
            </span>
            {estimate.compilerModel && (
              <span className="font-mono text-[var(--ai4j-text-muted)]">
                {t("knowledgeV3.wiki.estimateModel", { model: estimate.compilerModel })}
              </span>
            )}
          </div>

          {!estimate.llmAvailable && (
            <div
              role="alert"
              className="rounded-lg border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5 text-[11.5px] text-[var(--ai4j-warning)]"
            >
              {t("knowledgeV3.wiki.estimateNoLlm")}
            </div>
          )}

          <div className="flex items-center justify-end gap-2">
            <Button variant="ghost" size="sm" onClick={onDismissEstimate}>
              {t("common.cancel")}
            </Button>
            <Button
              variant="primary"
              size="sm"
              data-testid="kb-wiki-confirm-compile-btn"
              disabled={!estimate.llmAvailable || estimating}
              onClick={onConfirmCompile}
            >
              <Sparkles className="h-3.5 w-3.5" />
              <span>{t("knowledgeV3.wiki.confirmCompileBtn")}</span>
            </Button>
          </div>
        </div>
      )}

      {compiling && (
        <div
          data-testid="kb-wiki-compile-progress"
          className="rounded-xl border border-[var(--ai4j-accent)] bg-[var(--ai4j-surface-1)] p-3 space-y-2"
        >
          <div className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
            <span className="truncate">
              {t("knowledgeV3.wiki.compileProgress", {
                phase: progress?.phase || "PLANNING",
                done: progress?.processedDocs ?? 0,
                total: progress?.totalDocs ?? estimate?.totalDocs ?? 0,
                pages: progress?.compiledPages ?? 0,
                percent: pct,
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
    </>
  )
}
