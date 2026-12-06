import { AlertTriangle, FileText, Info } from "lucide-react"
import { useCallback, useMemo } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { resolveCitationForTag, splitWikiCalloutBlocks } from "@/lib/knowledgeV3Utils"
import { cn } from "@/lib/utils"
import { preprocessWikiMarkdown } from "@/lib/wikiMarkdown"
import type { WikiPageSummary, WikiSourceCitation } from "@/types/knowledgeV3"

export interface WikiSourceJumpTarget {
  documentId: string
  citationId?: string
  startOffset?: number | null
  endOffset?: number | null
}

export interface KnowledgeWikiMarkdownProps {
  content: string
  pages: WikiPageSummary[]
  citations?: WikiSourceCitation[]
  sourceDocIds?: string[]
  onNavigateSlug: (slug: string) => void
  onJumpToSourceDoc?: (target: WikiSourceJumpTarget) => void
}

/**
 * Renders Knowledge Wiki prose with:
 * - Prominent styled `> [!warning]` / `> [!caution]` conflict callout boxes
 * - Interactive `[[wikilink]]` buttons navigating between Wiki pages (via `wikilink://`)
 * - Interactive `[S1]` provenance tags jumping straight to source documents (via `wikicite://`)
 * - Full GFM Markdown rendering (tables, inline formatting, lists, code fences, backtick guards)
 *   delegated cleanly to `MarkdownRenderer`.
 */
export function KnowledgeWikiMarkdown({
  content,
  pages,
  citations,
  sourceDocIds,
  onNavigateSlug,
  onJumpToSourceDoc,
}: KnowledgeWikiMarkdownProps) {
  const { t } = useTranslation()
  const blocks = useMemo(() => splitWikiCalloutBlocks(content), [content])

  const wikiContextKey = useMemo(() => {
    const pageSig = pages.map((p) => `${p.slug}:${p.title}`).join("|")
    const citeSig = (citations || [])
      .map((c) => `${c.citationId}:${c.documentId}:${c.startOffset ?? ""}:${c.endOffset ?? ""}`)
      .join("|")
    const srcSig = (sourceDocIds || []).join("|")
    return `${pageSig}#${citeSig}#${srcSig}#${onJumpToSourceDoc ? "1" : "0"}`
  }, [pages, citations, sourceDocIds, onJumpToSourceDoc])

  const resolveWikiCitation = useCallback(
    (tag: string) => resolveCitationForTag(tag, citations, sourceDocIds),
    [citations, sourceDocIds],
  )

  if (!content.trim()) return null

  return (
    <div className="space-y-3" data-testid="kb-wiki-markdown">
      {blocks.map((block, bIdx) => {
        if (block.kind === "callout") {
          const isWarn = block.calloutType === "warning" || block.calloutType === "caution"
          const processedCallout = preprocessWikiMarkdown(block.body, pages)
          return (
            <div
              key={`callout-${bIdx}`}
              data-testid={isWarn ? "kb-wiki-conflict-callout" : "kb-wiki-note-callout"}
              className={cn(
                "rounded-xl border px-3.5 py-3 text-[12.5px] leading-relaxed",
                isWarn
                  ? "border-[var(--ai4j-warning)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-primary)]"
                  : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]",
              )}
            >
              <div
                className={cn(
                  "mb-1 flex items-center gap-1.5 text-[12px] font-semibold",
                  isWarn ? "text-[var(--ai4j-warning)]" : "text-[var(--ai4j-accent)]",
                )}
              >
                {isWarn ? (
                  <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                ) : (
                  <Info className="h-3.5 w-3.5 shrink-0" />
                )}
                <span>
                  {block.title ||
                    (isWarn ? t("knowledgeV3.wiki.calloutConflictTitle") : block.calloutType)}
                </span>
              </div>
              {block.body && (
                <MarkdownRenderer
                  content={processedCallout}
                  className="text-[12px] text-[var(--ai4j-text-secondary)]"
                  wikiContextKey={wikiContextKey}
                  onOpenWikiLink={onNavigateSlug}
                  resolveWikiCitation={resolveWikiCitation}
                  onJumpToWikiSource={onJumpToSourceDoc}
                />
              )}
            </div>
          )
        }

        const processedProse = preprocessWikiMarkdown(block.markdown, pages)
        return (
          <MarkdownRenderer
            key={`prose-${bIdx}`}
            content={processedProse}
            wikiContextKey={wikiContextKey}
            onOpenWikiLink={onNavigateSlug}
            resolveWikiCitation={resolveWikiCitation}
            onJumpToWikiSource={onJumpToSourceDoc}
          />
        )
      })}

      {/* Provenance Citation Chips Bar */}
      {citations && citations.length > 0 && (
        <div className="mt-4 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 space-y-2">
          <div className="flex items-center gap-1.5 text-[11.5px] font-semibold text-[var(--ai4j-text-secondary)]">
            <FileText className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
            <span>{t("knowledgeV3.wiki.citationsHeading")}</span>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {citations.map((c) => (
              <button
                key={`${c.citationId}-${c.documentId}`}
                type="button"
                data-testid={`kb-wiki-citation-${c.citationId}`}
                title={t("knowledgeV3.wiki.jumpToSourceTip")}
                onClick={() =>
                  onJumpToSourceDoc?.({
                    documentId: c.documentId,
                    citationId: c.citationId,
                    startOffset: c.startOffset,
                    endOffset: c.endOffset,
                  })
                }
                className="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-1 text-[11px] text-[var(--ai4j-text-primary)] transition-colors hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-accent)] cursor-pointer"
              >
                <span className="rounded bg-[var(--ai4j-accent-soft)] px-1 py-0.5 font-mono text-[10px] font-semibold text-[var(--ai4j-accent)]">
                  [{c.citationId}]
                </span>
                <span className="max-w-[200px] truncate">{c.sourceName || c.documentId}</span>
              </button>
            ))}
          </div>
        </div>
      )}
    </div>
  )
}
