import { BookOpen, Edit3, Link2, Loader2, Save, ShieldCheck } from "lucide-react"
import { useTranslation } from "react-i18next"
import {
  KnowledgeWikiMarkdown,
  type WikiSourceJumpTarget,
} from "@/components/knowledge/KnowledgeWikiMarkdown"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { useImeGuard } from "@/hooks/useImeGuard"
import type { WikiIndexResponse, WikiPageDetail, WikiPageSummary } from "@/types/knowledgeV3"

export interface KnowledgeWikiPagePaneProps {
  loadingPage: boolean
  selectedSlug: string | null
  scopedIndex: WikiIndexResponse | null
  scopedPage: WikiPageDetail | null
  pages: WikiPageSummary[]
  writable: boolean
  editing: boolean
  draftTitle: string
  draftSummary: string
  draftBody: string
  savingPage: boolean
  onChangeDraftTitle: (val: string) => void
  onChangeDraftSummary: (val: string) => void
  onChangeDraftBody: (val: string) => void
  onStartEdit: () => void
  onCancelEdit: () => void
  onSavePage: () => void
  onNavigateSlug: (slug: string) => void
  onBackToIndex?: () => void
  onJumpToSourceDoc?: (target: WikiSourceJumpTarget) => void
}

export function KnowledgeWikiPagePane({
  loadingPage,
  selectedSlug,
  scopedIndex,
  scopedPage,
  pages,
  writable,
  editing,
  draftTitle,
  draftSummary,
  draftBody,
  savingPage,
  onChangeDraftTitle,
  onChangeDraftSummary,
  onChangeDraftBody,
  onStartEdit,
  onCancelEdit,
  onSavePage,
  onNavigateSlug,
  onBackToIndex,
  onJumpToSourceDoc,
}: KnowledgeWikiPagePaneProps) {
  const { t } = useTranslation()
  const ime = useImeGuard()

  return (
    <div className="min-w-0 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4 lg:col-span-8">
      {loadingPage ? (
        <div className="flex items-center justify-center py-12 text-[12px] text-[var(--ai4j-text-muted)]">
          <Loader2 className="mr-2 h-4 w-4 animate-spin text-[var(--ai4j-accent)]" />
          <span>{t("common.loading")}</span>
        </div>
      ) : selectedSlug && scopedPage ? (
        <div className="space-y-3">
          {/* Page Header & Edit Controls */}
          <div className="flex flex-wrap items-start justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2.5">
            <div className="min-w-0 space-y-1">
              <div className="flex flex-wrap items-center gap-2">
                <h3 className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
                  {scopedPage.title || scopedPage.slug}
                </h3>
                {scopedPage.humanEdited && (
                  <span
                    data-testid="kb-wiki-human-edited-badge"
                    title={t("knowledgeV3.wiki.humanEditedTip")}
                    className="inline-flex items-center gap-1 rounded-full border border-[var(--ai4j-success)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--ai4j-success)]"
                  >
                    <ShieldCheck className="h-3 w-3" />
                    {t("knowledgeV3.wiki.humanEditedBadge")}
                  </span>
                )}
              </div>
              {scopedPage.summary && !editing && (
                <p className="text-[12px] text-[var(--ai4j-text-muted)]">
                  {scopedPage.summary}
                </p>
              )}
            </div>

            {writable && !editing && (
              <Button
                variant="secondary"
                size="sm"
                data-testid="kb-wiki-edit-btn"
                onClick={onStartEdit}
              >
                <Edit3 className="h-3.5 w-3.5" />
                <span>{t("knowledgeV3.wiki.editBtn")}</span>
              </Button>
            )}
          </div>

          {editing ? (
            <div className="space-y-2.5" data-testid="kb-wiki-editor">
              <Input
                value={draftTitle}
                onChange={(e) => onChangeDraftTitle(e.target.value)}
                {...ime.compositionProps}
                placeholder={t("knowledgeV3.wiki.editTitlePlaceholder")}
              />
              <Input
                value={draftSummary}
                onChange={(e) => onChangeDraftSummary(e.target.value)}
                {...ime.compositionProps}
                placeholder={t("knowledgeV3.wiki.editSummaryPlaceholder")}
              />
              <textarea
                rows={14}
                value={draftBody}
                onChange={(e) => onChangeDraftBody(e.target.value)}
                {...ime.compositionProps}
                placeholder={t("knowledgeV3.wiki.editBodyPlaceholder")}
                className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-3 font-mono text-[12.5px] leading-relaxed text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
              />
              <div className="flex items-center justify-end gap-2">
                <Button variant="ghost" size="sm" onClick={onCancelEdit}>
                  {t("knowledgeV3.wiki.cancelEditBtn")}
                </Button>
                <Button
                  variant="primary"
                  size="sm"
                  data-testid="kb-wiki-save-btn"
                  disabled={savingPage || !draftBody.trim()}
                  onClick={onSavePage}
                >
                  {savingPage ? (
                    <Loader2 className="h-3.5 w-3.5 animate-spin" />
                  ) : (
                    <Save className="h-3.5 w-3.5" />
                  )}
                  <span>
                    {savingPage
                      ? t("knowledgeV3.wiki.savingBtn")
                      : t("knowledgeV3.wiki.saveBtn")}
                  </span>
                </Button>
              </div>
            </div>
          ) : (
            <>
              <KnowledgeWikiMarkdown
                content={scopedPage.markdownBody || ""}
                pages={pages}
                citations={scopedPage.citations}
                sourceDocIds={scopedPage.sourceDocIds}
                onNavigateSlug={onNavigateSlug}
                onJumpToSourceDoc={onJumpToSourceDoc}
              />
              {scopedPage.neighbors && scopedPage.neighbors.length > 0 && (
                <div className="mt-4 border-t border-[var(--ai4j-border-subtle)] pt-3 space-y-1.5">
                  <div className="text-[11px] font-semibold text-[var(--ai4j-text-secondary)]">
                    {t("knowledgeV3.wiki.neighborsHeading")}
                  </div>
                  <div className="flex flex-wrap gap-1.5">
                    {scopedPage.neighbors.map((n) => (
                      <button
                        key={n.slug}
                        type="button"
                        onClick={() => onNavigateSlug(n.slug)}
                        className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-1 text-[11px] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-accent)] cursor-pointer"
                      >
                        <Link2 className="h-3 w-3 text-[var(--ai4j-accent)]" />
                        <span>{n.title || n.slug}</span>
                      </button>
                    ))}
                  </div>
                </div>
              )}
            </>
          )}
        </div>
      ) : selectedSlug && !scopedPage ? (
        <div className="py-10 text-center space-y-2.5" data-testid="kb-wiki-page-not-found">
          <BookOpen className="mx-auto h-8 w-8 text-[var(--ai4j-text-dim)]" />
          <h4 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledgeV3.wiki.pageNotFoundTitle")}
          </h4>
          <p className="mx-auto max-w-md text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("knowledgeV3.wiki.pageNotFoundDesc", { slug: selectedSlug })}
          </p>
          {onBackToIndex && (
            <Button variant="secondary" size="sm" onClick={onBackToIndex}>
              {t("knowledgeV3.wiki.backToIndexBtn")}
            </Button>
          )}
        </div>
      ) : scopedIndex?.indexMarkdown ? (
        <div className="space-y-3" data-testid="kb-wiki-index-view">
          {scopedIndex.recommendedStrategy === "DIRECT_CONTEXT" && (
            <div className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2 text-[11.5px] text-[var(--ai4j-text-secondary)]">
              {t("knowledgeV3.wiki.directContextNote", {
                chars: scopedIndex.totalChars ?? 0,
              })}
            </div>
          )}
          <KnowledgeWikiMarkdown
            content={scopedIndex.indexMarkdown}
            pages={pages}
            onNavigateSlug={onNavigateSlug}
            onJumpToSourceDoc={onJumpToSourceDoc}
          />
        </div>
      ) : (
        <div className="py-10 text-center space-y-2">
          <BookOpen className="mx-auto h-8 w-8 text-[var(--ai4j-text-dim)]" />
          <h4 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("knowledgeV3.wiki.noPagesTitle")}
          </h4>
          <p className="mx-auto max-w-md text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("knowledgeV3.wiki.noPagesDesc")}
          </p>
        </div>
      )}
    </div>
  )
}
