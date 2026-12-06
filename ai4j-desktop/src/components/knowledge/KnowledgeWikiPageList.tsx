import { AlertTriangle, ShieldCheck } from "lucide-react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import type { WikiPageSummary } from "@/types/knowledgeV3"

export interface KnowledgeWikiPageListProps {
  pages: WikiPageSummary[]
  selectedSlug: string | null
  onSelectIndex: () => void
  onSelectPage: (slug: string) => void
}

export function KnowledgeWikiPageList({
  pages,
  selectedSlug,
  onSelectIndex,
  onSelectPage,
}: KnowledgeWikiPageListProps) {
  const { t } = useTranslation()

  return (
    <div className="space-y-1.5 lg:col-span-4" data-testid="kb-wiki-page-switcher">
      <button
        type="button"
        data-testid="kb-wiki-nav-index"
        onClick={onSelectIndex}
        className={cn(
          "flex w-full items-center justify-between rounded-xl border px-3 py-2 text-left text-[12px] font-semibold transition-colors cursor-pointer",
          selectedSlug === null
            ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
            : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-border-strong)]",
        )}
      >
        <span className="truncate">{t("knowledgeV3.wiki.indexTitle")}</span>
        <span className="font-mono text-[10.5px] opacity-75">{pages.length}</span>
      </button>

      <div className="pt-1 text-[10.5px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-muted)]">
        {t("knowledgeV3.wiki.pagesHeading", { count: pages.length })}
      </div>

      <div className="max-h-[55vh] space-y-1 overflow-y-auto pr-0.5">
        {pages.map((p) => {
          const active = selectedSlug === p.slug
          return (
            <button
              key={p.slug}
              type="button"
              data-testid={`kb-wiki-page-item-${p.slug}`}
              onClick={() => onSelectPage(p.slug)}
              className={cn(
                "w-full rounded-xl border px-2.5 py-2 text-left transition-colors cursor-pointer",
                active
                  ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                  : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] hover:border-[var(--ai4j-border-strong)]",
              )}
            >
              <div className="flex items-center justify-between gap-1.5">
                <span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                  {p.title || p.slug}
                </span>
                {p.humanEdited && (
                  <span
                    title={t("knowledgeV3.wiki.humanEditedTip")}
                    className="shrink-0 rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[9.5px] font-semibold text-[var(--ai4j-success)]"
                  >
                    <ShieldCheck className="mr-0.5 inline h-2.5 w-2.5" />
                    {t("knowledgeV3.wiki.humanShortBadge")}
                  </span>
                )}
              </div>
              <div className="mt-1 flex flex-wrap items-center gap-2 text-[10px] text-[var(--ai4j-text-muted)]">
                {p.conflictCount > 0 && (
                  <span className="inline-flex items-center gap-0.5 font-semibold text-[var(--ai4j-warning)]">
                    <AlertTriangle className="h-2.5 w-2.5" />
                    {t("knowledgeV3.wiki.conflictCountBadge", { count: p.conflictCount })}
                  </span>
                )}
                <span>
                  {t("knowledgeV3.wiki.outboundCount", { count: p.outboundLinks?.length || 0 })}
                </span>
                <span>
                  {t("knowledgeV3.wiki.backlinksCount", { count: p.backlinks?.length || 0 })}
                </span>
              </div>
            </button>
          )
        })}
      </div>
    </div>
  )
}
