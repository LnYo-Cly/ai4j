import { trimStr, type SliceOverlayBlock } from "./knowledgeUtils"
import { resolveWikiPageSlug, WIKI_CODE_SEGMENT_RE, WIKI_LINK_RE } from "./knowledgeV3Utils"
import type { WikiPageSummary } from "../types/knowledgeV3"

const WIKICITE_RE = /(?<!\\)(?<!\[)\[(S\d+)\](?!\s*[\(:])/gi
const escapeLinkText = (text: string) => text.replace(/\\/g, "\\\\").replace(/\[/g, "\\[").replace(/\]/g, "\\]")

export function preprocessWikiMarkdown(markdown: string, pages: WikiPageSummary[]): string {
  if (!markdown) return ""
  return markdown
    .split(WIKI_CODE_SEGMENT_RE)
    .map((seg, idx) =>
      idx % 2 === 1
        ? seg
        : seg
            .replace(WIKI_LINK_RE, (full, targetRaw: string, aliasRaw?: string) => {
              const target = trimStr(targetRaw)
              if (!target) return full
              return `[${escapeLinkText(trimStr(aliasRaw || target))}](wikilink://${encodeURIComponent(resolveWikiPageSlug(target, pages))})`
            })
            .replace(WIKICITE_RE, (_full, tag: string) => `[${tag.toUpperCase()}](wikicite://${tag.toUpperCase()})`),
    )
    .join("")
}

export function findFirstMatchingSliceId(
  blocks: SliceOverlayBlock[],
  highlightedChunkId: string | null | undefined,
  highlightedRange?: { start: number; end: number } | null,
): string | null {
  if (highlightedChunkId) return highlightedChunkId
  if (!highlightedRange || !Number.isFinite(highlightedRange.start) || !Number.isFinite(highlightedRange.end) || highlightedRange.end <= highlightedRange.start) {
    return null
  }
  const overlaps = (b: SliceOverlayBlock) =>
    b.chunkRole !== "GAP" && Boolean(b.chunkId) && b.startOffset < highlightedRange.end && b.endOffset > highlightedRange.start
  for (const block of blocks) {
    const match = block.children?.find(overlaps) ?? (overlaps(block) ? block : null)
    if (match?.chunkId) return match.chunkId
  }
  return null
}
