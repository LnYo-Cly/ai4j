import { AlertTriangle, FileText, Info, Link2 } from "lucide-react"
import React, { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import {
  resolveCitationForTag,
  resolveWikiPageSlug,
  splitWikiCalloutBlocks,
} from "@/lib/knowledgeV3Utils"
import { cn } from "@/lib/utils"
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

function renderInlineWikiTokens(
  line: string,
  pages: WikiPageSummary[],
  citations: WikiSourceCitation[] | undefined,
  sourceDocIds: string[] | undefined,
  onNavigateSlug: (slug: string) => void,
  onJumpToSourceDoc?: (target: WikiSourceJumpTarget) => void,
  keyPrefix = "tok",
): React.ReactNode[] {
  const tokenRegex = /(\[\[[^[\]]+\]\]|\[S\d+\])/gi
  const parts = line.split(tokenRegex)
  return parts.map((part, idx) => {
    if (!part) return null
    const wikiMatch = /^\[\[([^[\]|#]+)(?:#[^[\]|]*)?(?:\|([^[\]]+))?\]\]$/.exec(part)
    if (wikiMatch) {
      const targetRaw = (wikiMatch[1] || "").trim()
      const display = (wikiMatch[2] || targetRaw).trim()
      const slug = resolveWikiPageSlug(targetRaw, pages)
      return (
        <button
          key={`${keyPrefix}-wl-${idx}`}
          type="button"
          data-wikilink-slug={slug}
          onClick={() => onNavigateSlug(slug)}
          className="mx-0.5 inline-flex items-center gap-0.5 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)] transition-colors hover:border-[var(--ai4j-accent)] cursor-pointer"
        >
          <Link2 className="h-3 w-3 shrink-0" />
          <span>{display}</span>
        </button>
      )
    }

    const citeMatch = /^\[(S\d+)\]$/i.exec(part)
    if (citeMatch) {
      const tag = citeMatch[1].toUpperCase()
      const resolved = resolveCitationForTag(tag, citations, sourceDocIds)
      if (resolved && onJumpToSourceDoc) {
        return (
          <button
            key={`${keyPrefix}-ct-${idx}`}
            type="button"
            data-wiki-citation={tag}
            title={resolved.sourceName || resolved.documentId}
            onClick={() =>
              onJumpToSourceDoc({
                documentId: resolved.documentId,
                citationId: resolved.citationId,
                startOffset: resolved.startOffset,
                endOffset: resolved.endOffset,
              })
            }
            className="mx-0.5 inline-flex items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[11px] font-semibold text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
          >
            [{tag}]
          </button>
        )
      }
      return (
        <span
          key={`${keyPrefix}-ct-static-${idx}`}
          className="mx-0.5 rounded bg-[var(--ai4j-surface-2)] px-1 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]"
        >
          [{tag}]
        </span>
      )
    }

    return <React.Fragment key={`${keyPrefix}-tx-${idx}`}>{part}</React.Fragment>
  })
}

function hasInteractiveWikiSyntax(text: string): boolean {
  return /\[\[[^[\]]+\]\]|\[S\d+\]/i.test(text)
}

/**
 * Renders Knowledge Wiki prose with:
 * - Prominent styled `> [!warning]` / `> [!caution]` conflict callout boxes
 * - Interactive `[[wikilink]]` buttons navigating between Wiki pages
 * - Interactive `[S1]` provenance tags jumping straight to source documents
 * - Standard GFM Markdown rendering for regular prose blocks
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

  if (!content.trim()) return null

  return (
    <div className="space-y-3" data-testid="kb-wiki-markdown">
      {blocks.map((block, bIdx) => {
        if (block.kind === "callout") {
          const isWarn = block.calloutType === "warning" || block.calloutType === "caution"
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
                <span>{block.title || (isWarn ? t("knowledgeV3.wiki.calloutConflictTitle") : block.calloutType)}</span>
              </div>
              {block.body && (
                <div className="whitespace-pre-wrap text-[12px] text-[var(--ai4j-text-secondary)]">
                  {renderInlineWikiTokens(
                    block.body,
                    pages,
                    citations,
                    sourceDocIds,
                    onNavigateSlug,
                    onJumpToSourceDoc,
                    `c-${bIdx}`,
                  )}
                </div>
              )}
            </div>
          )
        }

        if (!hasInteractiveWikiSyntax(block.markdown)) {
          return <MarkdownRenderer key={`prose-${bIdx}`} content={block.markdown} />
        }

        // Split prose by code fences and lines so code blocks keep full syntax highlighting
        // while lines containing `[[wikilinks]]` or `[S1]` stay directly interactive.
        const lines = block.markdown.split(/\r?\n/)
        const renderedChunks: React.ReactNode[] = []
        let mdAccum: string[] = []
        let inFence = false

        const flushMd = (idxKey: number) => {
          const joined = mdAccum.join("\n")
          if (joined.trim()) {
            renderedChunks.push(
              <MarkdownRenderer key={`md-${bIdx}-${idxKey}`} content={joined} />,
            )
          }
          mdAccum = []
        }

        lines.forEach((line, lIdx) => {
          const trimmed = line.trim()
          if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            inFence = !inFence
            mdAccum.push(line)
            return
          }
          if (!inFence && hasInteractiveWikiSyntax(line)) {
            flushMd(lIdx)
            const headingMatch = /^(#{1,4})\s+(.*)$/.exec(trimmed)
            if (headingMatch) {
              const level = headingMatch[1].length
              renderedChunks.push(
                <div
                  key={`hl-${bIdx}-${lIdx}`}
                  className={cn(
                    "font-semibold text-[var(--ai4j-text-primary)]",
                    level === 1 && "mt-2 text-[17px]",
                    level === 2 && "mt-2 text-[15px]",
                    level >= 3 && "mt-1.5 text-[13.5px]",
                  )}
                >
                  {renderInlineWikiTokens(
                    headingMatch[2],
                    pages,
                    citations,
                    sourceDocIds,
                    onNavigateSlug,
                    onJumpToSourceDoc,
                    `h-${bIdx}-${lIdx}`,
                  )}
                </div>,
              )
              return
            }

            const bulletMatch = /^\s*[-*]\s+(.*)$/.exec(line)
            if (bulletMatch) {
              renderedChunks.push(
                <div
                  key={`li-${bIdx}-${lIdx}`}
                  className="flex items-start gap-2 pl-2 text-[13px] leading-relaxed text-[var(--ai4j-text-primary)]"
                >
                  <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ai4j-text-dim)]" />
                  <div className="min-w-0 flex-1">
                    {renderInlineWikiTokens(
                      bulletMatch[1],
                      pages,
                      citations,
                      sourceDocIds,
                      onNavigateSlug,
                      onJumpToSourceDoc,
                      `b-${bIdx}-${lIdx}`,
                    )}
                  </div>
                </div>,
              )
              return
            }

            renderedChunks.push(
              <p
                key={`p-${bIdx}-${lIdx}`}
                className="text-[13px] leading-relaxed text-[var(--ai4j-text-primary)]"
              >
                {renderInlineWikiTokens(
                  line,
                  pages,
                  citations,
                  sourceDocIds,
                  onNavigateSlug,
                  onJumpToSourceDoc,
                  `p-${bIdx}-${lIdx}`,
                )}
              </p>,
            )
            return
          }
          mdAccum.push(line)
        })
        flushMd(lines.length)

        return (
          <div key={`block-${bIdx}`} className="space-y-1.5">
            {renderedChunks}
          </div>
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
