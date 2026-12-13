import { Loader2 } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { DialogFooter } from "@/components/ui/dialog"

export interface KnowledgeDistillFooterProps {
  candidateCount: number
  selectedCount: number
  invalidSelectedCount?: number
  committedDone?: boolean
  explicitConfirmed?: boolean
  targetDatasetId: string
  committing: boolean
  extracting: boolean
  mergeToWiki: boolean
  onChangeMergeToWiki: (next: boolean) => void
  onClose: () => void
  onCommit: () => void
}

export function KnowledgeDistillFooter({
  candidateCount,
  selectedCount,
  invalidSelectedCount = 0,
  committedDone = false,
  explicitConfirmed = true,
  targetDatasetId,
  committing,
  extracting,
  mergeToWiki,
  onChangeMergeToWiki,
  onClose,
  onCommit,
}: KnowledgeDistillFooterProps) {
  const { t } = useTranslation()
  const commitDisabled =
    !targetDatasetId ||
    selectedCount === 0 ||
    invalidSelectedCount > 0 ||
    !explicitConfirmed ||
    committing ||
    extracting

  return (
    <div className="mt-4 flex flex-col gap-2.5 border-t border-[var(--ai4j-border-subtle)] pt-3">
      <label className="flex items-center gap-2 text-[12px] text-[var(--ai4j-text-secondary)] cursor-pointer">
        <input
          type="checkbox"
          data-testid="kb-distill-merge-wiki-toggle"
          checked={mergeToWiki}
          disabled={committing || extracting || committedDone}
          onChange={(e) => onChangeMergeToWiki(e.target.checked)}
          className="h-4 w-4 rounded accent-[var(--ai4j-accent)]"
        />
        <span>{t("knowledgeV3.distill.mergeToWikiLabel")}</span>
      </label>

      <DialogFooter className="flex flex-wrap items-center justify-between gap-2">
        <span className="text-[12px] text-[var(--ai4j-text-muted)]">
          {candidateCount > 0
            ? t("knowledgeV2.distill.selectedSummary", {
                selected: selectedCount,
                total: candidateCount,
              })
            : ""}
        </span>
        <div className="flex items-center gap-2">
          <Button variant={committedDone ? "primary" : "ghost"} size="sm" disabled={committing} onClick={onClose}>
            {committedDone ? t("common.close") : t("common.cancel")}
          </Button>
          {!committedDone && (
            <span
              data-testid="w11-distill-confirm-btn"
              data-disabled={commitDisabled ? "true" : "false"}
              className="inline-flex"
            >
              <Button
                variant="primary"
                size="sm"
                data-testid="distill-commit-btn"
                disabled={commitDisabled}
                onClick={onCommit}
              >
                {committing && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                <span>
                  {committing
                    ? t("knowledgeV2.distill.committing")
                    : t("knowledgeV2.distill.commitBtn", { count: selectedCount })}
                </span>
              </Button>
            </span>
          )}
        </div>
      </DialogFooter>
    </div>
  )
}
