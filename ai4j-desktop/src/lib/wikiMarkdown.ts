import type { SliceOverlayBlock } from "./knowledgeUtils"
import { resolveWikiPageSlug } from "./knowledgeV3Utils"
import type { WikiPageSummary } from "../types/knowledgeV3"

const CODE_SEGMENT_RE = /(```[\s\S]*?```|~~~[\s\S]*?~~~|`+[^`\n]+`+)/g
const WIKILINK_RE = /\[\[([^[\]|#]+)(?:#[^[\]|]*)?(?:\|([^[\]]+))?\]\]/g
const WIKICITE_RE = /(?<!\\)(?<!\[)\[(S\d+)\](?!\s*[\(:])/gi

function escapeMarkdownLinkText(text: string): string {
  return text.replace(/\\/g, "\\\\").replace(/\[/g, "\\[").replace(/\]/g, "\\]")
}

/**
 * Rewrites Obsidian `[[Page]]` / `[[Page|Alias]]` wikilinks and `[S1]` provenance tags
 * outside fenced code blocks and inline backtick code spans into `wikilink://` and
 * `wikicite://` Markdown links so `MarkdownRenderer` (`remark-gfm`) renders GFM tables,
 * bold/italic, inline code, ordered/nested lists, and headings without tearing blocks.
 */
export function preprocessWikiMarkdown(
  markdown: string,
  pages: WikiPageSummary[],
): string {
  if (!markdown) return ""
  const segments = markdown.split(CODE_SEGMENT_RE)
  return segments
    .map((seg, idx) => {
      if (idx % 2 === 1) return seg
      let out = seg.replace(
        WIKILINK_RE,
        (_full, targetRaw: string, aliasRaw?: string) => {
          const cleanTarget = (targetRaw || "").trim()
          if (!cleanTarget) return _full
          const display = escapeMarkdownLinkText((aliasRaw || cleanTarget).trim())
          const slug = resolveWikiPageSlug(cleanTarget, pages)
          return `[${display}](wikilink://${encodeURIComponent(slug)})`
        },
      )
      out = out.replace(WIKICITE_RE, (_full, rawTag: string) => {
        const tag = rawTag.toUpperCase()
        return `[${tag}](wikicite://${tag})`
      })
      return out
    })
    .join("")
}

/**
 * Finds the DOM `sliceRefs` key of the first slice block matching either an explicit
 * `highlightedChunkId` or an overlapping `highlightedRange`. Checks child slices before
 * their parent container so parent-child documents scroll directly to the matching child.
 */
export function findFirstMatchingSliceId(
  blocks: SliceOverlayBlock[],
  highlightedChunkId: string | null | undefined,
  highlightedRange?: { start: number; end: number } | null,
): string | null {
  if (highlightedChunkId) {
    return highlightedChunkId
  }
  if (
    !highlightedRange ||
    !Number.isFinite(highlightedRange.start) ||
    !Number.isFinite(highlightedRange.end) ||
    highlightedRange.end <= highlightedRange.start
  ) {
    return null
  }
  const overlaps = (b: SliceOverlayBlock) =>
    b.chunkRole !== "GAP" &&
    b.startOffset < highlightedRange.end &&
    b.endOffset > highlightedRange.start

  for (const block of blocks) {
    if (block.children && block.children.length > 0) {
      for (const child of block.children) {
        if (overlaps(child) && child.chunkId) {
          return child.chunkId
        }
      }
    }
    if (overlaps(block) && block.chunkId) {
      return block.chunkId
    }
  }
  return null
}
