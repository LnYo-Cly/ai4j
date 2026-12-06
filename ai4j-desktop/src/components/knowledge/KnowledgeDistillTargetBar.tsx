import { Loader2, Sparkles } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import type { DatasetView } from "@/types/knowledge"

export type DistillScopeOption = "all" | "3" | "5" | "10"

export interface KnowledgeDistillTargetBarProps {
  writableDatasets: DatasetView[]
  targetDatasetId: string
  scope: DistillScopeOption
  hasTurns: boolean
  extracting: boolean
  committing: boolean
  candidateCount: number
  onChangeTargetDataset: (datasetId: string) => void
  onChangeScope: (scope: DistillScopeOption) => void
  onExtract: () => void
}

export function KnowledgeDistillTargetBar({
  writableDatasets,
  targetDatasetId,
  scope,
  hasTurns,
  extracting,
  committing,
  candidateCount,
  onChangeTargetDataset,
  onChangeScope,
  onExtract,
}: KnowledgeDistillTargetBarProps) {
  const { t } = useTranslation()

  if (writableDatasets.length === 0) {
    return (
      <div
        role="alert"
        className="rounded-xl border border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-1)] p-3 text-[12px] text-[var(--ai4j-warning)]"
      >
        {t("knowledgeV2.distill.noWritableDataset")}
      </div>
    )
  }

  return (
    <div className="grid grid-cols-1 gap-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 sm:grid-cols-12">
      <div className="sm:col-span-5">
        <label className="mb-1 block text-[11px] font-medium text-[var(--ai4j-text-muted)]">
          {t("knowledgeV2.distill.targetDatasetLabel")}
        </label>
        <select
          data-testid="distill-dataset-select"
          disabled={extracting || committing}
          value={targetDatasetId}
          onChange={(e) => onChangeTargetDataset(e.target.value)}
          className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px] text-[var(--ai4j-text-primary)]"
        >
          {writableDatasets.map((ds) => (
            <option key={ds.id} value={ds.id}>
              {ds.name} ({ds.scope})
            </option>
          ))}
        </select>
      </div>

      <div className="sm:col-span-4">
        <label className="mb-1 block text-[11px] font-medium text-[var(--ai4j-text-muted)]">
          {t("knowledgeV2.distill.scopeLabel")}
        </label>
        <select
          data-testid="distill-scope-select"
          disabled={extracting || committing}
          value={scope}
          onChange={(e) => onChangeScope(e.target.value as DistillScopeOption)}
          className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px] text-[var(--ai4j-text-primary)]"
        >
          <option value="all">{t("knowledgeV2.distill.scopeFull")}</option>
          <option value="3">{t("knowledgeV2.distill.scopeLastN", { count: 3 })}</option>
          <option value="5">{t("knowledgeV2.distill.scopeLastN", { count: 5 })}</option>
          <option value="10">{t("knowledgeV2.distill.scopeLastN", { count: 10 })}</option>
        </select>
      </div>

      <div className="flex items-end sm:col-span-3">
        <Button
          variant="secondary"
          size="sm"
          className="w-full"
          data-testid="distill-extract-btn"
          disabled={!targetDatasetId || !hasTurns || extracting || committing}
          onClick={onExtract}
        >
          {extracting ? (
            <Loader2 className="h-3.5 w-3.5 animate-spin" />
          ) : (
            <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
          )}
          <span>
            {extracting
              ? t("knowledgeV2.distill.extracting")
              : candidateCount > 0
                ? t("knowledgeV2.distill.reExtractBtn")
                : t("knowledgeV2.distill.extractBtn")}
          </span>
        </Button>
      </div>
    </div>
  )
}
