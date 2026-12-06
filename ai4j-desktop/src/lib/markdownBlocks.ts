export interface MarkdownBlock {
  index: number
  key: string
  raw: string
  closed: boolean
  hasUnterminatedFence: boolean
  fenceLang: string | null
}

export interface StabilizedMarkdownTail {
  content: string
  unterminatedFenceLang: string | null
}

interface FenceState {
  char: "`" | "~"
  length: number
  lang: string | null
}

const FENCE_OPEN_RE = /^ {0,3}(`{3,}|~{3,})([^\n]*)$/
const MATH_BLOCK_DELIM_RE = /^ {0,3}\$\$[ \t]*$/
const ATX_HEADING_RE = /^ {0,3}#{1,6}(?:[ \t]+|$)/
const SETEXT_UNDERLINE_RE = /^ {0,3}(?:=+|-+)[ \t]*$/
const HR_RE = /^ {0,3}(?:(\*[ \t]*){3,}|(-[ \t]*){3,}|(_[ \t]*){3,})$/
const BLOCKQUOTE_RE = /^ {0,3}>/
const LIST_ITEM_RE = /^ {0,3}(?:[-*+]|\d{1,9}[.)])(?:[ \t]+|$)/
const TABLE_SEP_RE = /^ {0,3}\|?[ \t]*:?-{3,}:?[ \t]*(?:\|[ \t]*:?-{3,}:?[ \t]*)*\|?[ \t]*$/
const PARTIAL_TABLE_SEP_RE = /^ {0,3}\|?[ \t]*:?-{1,}:?[ \t]*(?:\|[ \t]*:?-{0,}:?[ \t]*)*\|?[ \t]*$/
const LINK_REF_DEF_RE = /^ {0,3}\[([^\]]+)\]:[ \t]*\S+/
const FOOTNOTE_DEF_RE = /^ {0,3}\[\^[^\]]+\]:/
const FOOTNOTE_REF_RE = /\[\^[^\]]+\]/

function isClosingFence(line: string, fence: FenceState): boolean {
  const trimmedEnd = line.replace(/[ \t]+$/, "")
  const m = /^ {0,3}(`{3,}|~{3,})$/.exec(trimmedEnd)
  if (!m) return false
  return m[1][0] === fence.char && m[1].length >= fence.length
}

function parseOpenFence(line: string): FenceState | null {
  const m = FENCE_OPEN_RE.exec(line)
  if (!m) return null
  const marker = m[1]
  const info = m[2] ?? ""
  // Backtick info strings cannot contain backticks per CommonMark
  if (marker[0] === "`" && info.includes("`")) return null
  const langToken = info.trim().split(/\s+/)[0]?.toLowerCase() || null
  return {
    char: marker[0] as "`" | "~",
    length: marker.length,
    lang: langToken,
  }
}

function isBlankLine(line: string): boolean {
  return /^[ \t]*$/.test(line)
}

function looksLikeTableHeader(line: string): boolean {
  return line.includes("|") && !isBlankLine(line) && !LIST_ITEM_RE.test(line) && !ATX_HEADING_RE.test(line)
}

function findNextNonBlankIndex(lines: string[], start: number): number {
  for (let i = start; i < lines.length; i++) {
    if (!isBlankLine(lines[i])) return i
  }
  return -1
}

function isIndentedContinuation(line: string): boolean {
  return /^(?: {2,}|\t)/.test(line)
}

/**
 * Splits Markdown into independent top-level CommonMark/GFM blocks in O(n) time so
 * `MarkdownRenderer` can freeze completed blocks via `React.memo` and only re-parse
 * the active tail block while streaming.
 */
export function splitMarkdownBlocks(markdown: string, isStreaming: boolean): MarkdownBlock[] {
  if (!markdown) return []
  const normalized = markdown.replace(/\r\n?/g, "\n")
  if (!normalized.trim()) {
    return [
      {
        index: 0,
        key: "md-block-0",
        raw: normalized,
        closed: !isStreaming,
        hasUnterminatedFence: false,
        fenceLang: null,
      },
    ]
  }

  const lines = normalized.split("\n")

  // Scan once outside fences for link reference definitions & footnotes.
  // If footnotes are present, keep single-block mode so GFM footnote cross-refs stay intact.
  const linkRefDefs: string[] = []
  let hasFootnotes = false
  let scanFence: FenceState | null = null
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    if (scanFence) {
      if (isClosingFence(line, scanFence)) scanFence = null
      continue
    }
    const opened = parseOpenFence(line)
    if (opened) {
      scanFence = opened
      continue
    }
    if (FOOTNOTE_DEF_RE.test(line) || FOOTNOTE_REF_RE.test(line)) {
      hasFootnotes = true
      break
    }
    if (LINK_REF_DEF_RE.test(line)) {
      linkRefDefs.push(line)
    }
  }

  if (hasFootnotes) {
    const tailFence = detectUnterminatedFence(normalized)
    return [
      {
        index: 0,
        key: "md-block-0",
        raw: normalized,
        closed: !isStreaming,
        hasUnterminatedFence: Boolean(tailFence),
        fenceLang: tailFence?.lang ?? null,
      },
    ]
  }

  const rawBlocks: Array<{
    lines: string[]
    hasUnterminatedFence: boolean
    fenceLang: string | null
  }> = []

  type BlockKind = "none" | "paragraph" | "fence" | "math" | "blockquote" | "list" | "table"

  let curKind: BlockKind = "none"
  let curLines: string[] = []
  let openFence: FenceState | null = null
  let listOpenFence: FenceState | null = null

  const flushCurrent = (unterminatedFence: FenceState | null = null) => {
    if (curLines.length === 0) {
      curKind = "none"
      return
    }
    // Trim leading/trailing blank lines inside a block
    let start = 0
    let end = curLines.length
    while (start < end && isBlankLine(curLines[start])) start++
    while (end > start && isBlankLine(curLines[end - 1])) end--
    if (start < end) {
      rawBlocks.push({
        lines: curLines.slice(start, end),
        hasUnterminatedFence: Boolean(unterminatedFence),
        fenceLang: unterminatedFence?.lang ?? null,
      })
    }
    curLines = []
    curKind = "none"
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]

    // 1. Inside top-level fenced code block
    if (curKind === "fence" && openFence) {
      curLines.push(line)
      if (isClosingFence(line, openFence)) {
        openFence = null
        flushCurrent(null)
      }
      continue
    }

    // 1b. Inside top-level $$ display math block
    if (curKind === "math") {
      curLines.push(line)
      if (MATH_BLOCK_DELIM_RE.test(line)) {
        flushCurrent(null)
      }
      continue
    }

    // 2. Inside list block (may contain nested fenced blocks and loose blank lines)
    if (curKind === "list") {
      if (listOpenFence) {
        curLines.push(line)
        if (isClosingFence(line.trimStart(), listOpenFence)) {
          listOpenFence = null
        }
        continue
      }
      if (isBlankLine(line)) {
        const nextIdx = findNextNonBlankIndex(lines, i + 1)
        if (
          nextIdx >= 0 &&
          (LIST_ITEM_RE.test(lines[nextIdx]) || isIndentedContinuation(lines[nextIdx]))
        ) {
          curLines.push(line)
          continue
        }
        flushCurrent(null)
        continue
      }
      if (LIST_ITEM_RE.test(line) || isIndentedContinuation(line)) {
        const nestedFence = parseOpenFence(line.trimStart())
        if (nestedFence) listOpenFence = nestedFence
        curLines.push(line)
        continue
      }
      // Lazy continuation line inside a list item unless a new block starts
      if (
        !ATX_HEADING_RE.test(line) &&
        !HR_RE.test(line) &&
        !BLOCKQUOTE_RE.test(line) &&
        !parseOpenFence(line)
      ) {
        curLines.push(line)
        continue
      }
      flushCurrent(null)
      // Fall through to classify current line as new block
    }

    // 3. Inside blockquote block
    if (curKind === "blockquote") {
      if (isBlankLine(line)) {
        flushCurrent(null)
        continue
      }
      if (BLOCKQUOTE_RE.test(line)) {
        curLines.push(line)
        continue
      }
      // Lazy continuation inside blockquote unless structural opener
      if (
        !ATX_HEADING_RE.test(line) &&
        !HR_RE.test(line) &&
        !LIST_ITEM_RE.test(line) &&
        !parseOpenFence(line)
      ) {
        curLines.push(line)
        continue
      }
      flushCurrent(null)
    }

    // 4. Inside GFM table block
    if (curKind === "table") {
      if (isBlankLine(line)) {
        flushCurrent(null)
        continue
      }
      if (
        line.includes("|") &&
        !ATX_HEADING_RE.test(line) &&
        !BLOCKQUOTE_RE.test(line) &&
        !parseOpenFence(line)
      ) {
        curLines.push(line)
        continue
      }
      flushCurrent(null)
    }

    // 5. Blank line ends paragraph or is skipped when idle
    if (isBlankLine(line)) {
      if (curKind !== "none") flushCurrent(null)
      continue
    }

    // 6. Opening fenced code block
    const openedFence = parseOpenFence(line)
    if (openedFence) {
      if (curKind !== "none") flushCurrent(null)
      curKind = "fence"
      openFence = openedFence
      curLines = [line]
      continue
    }

    // 6b. Opening $$ display math block
    if (MATH_BLOCK_DELIM_RE.test(line)) {
      if (curKind !== "none") flushCurrent(null)
      curKind = "math"
      curLines = [line]
      continue
    }

    // 7. Setext heading underline immediately following a paragraph
    if (curKind === "paragraph" && SETEXT_UNDERLINE_RE.test(line)) {
      curLines.push(line)
      flushCurrent(null)
      continue
    }

    // 8. ATX Heading -> standalone block
    if (ATX_HEADING_RE.test(line)) {
      if (curKind !== "none") flushCurrent(null)
      rawBlocks.push({ lines: [line], hasUnterminatedFence: false, fenceLang: null })
      continue
    }

    // 9. Thematic break (HR) -> standalone block
    if (HR_RE.test(line)) {
      if (curKind !== "none") flushCurrent(null)
      rawBlocks.push({ lines: [line], hasUnterminatedFence: false, fenceLang: null })
      continue
    }

    // 10. Blockquote start
    if (BLOCKQUOTE_RE.test(line)) {
      if (curKind !== "none") flushCurrent(null)
      curKind = "blockquote"
      curLines = [line]
      continue
    }

    // 11. List start
    if (LIST_ITEM_RE.test(line)) {
      if (curKind !== "none") flushCurrent(null)
      curKind = "list"
      curLines = [line]
      continue
    }

    // 12. GFM Table start (header line + valid or streaming-partial delimiter next line)
    if (looksLikeTableHeader(line) && i + 1 < lines.length) {
      const nextLine = lines[i + 1]
      const isLastPairStreaming = isStreaming && i + 1 === lines.length - 1
      if (TABLE_SEP_RE.test(nextLine) || (isLastPairStreaming && PARTIAL_TABLE_SEP_RE.test(nextLine))) {
        if (curKind !== "none") flushCurrent(null)
        curKind = "table"
        curLines = [line, nextLine]
        i += 1
        continue
      }
    }

    // 13. Paragraph line
    if (curKind === "none") {
      curKind = "paragraph"
      curLines = [line]
    } else {
      curLines.push(line)
    }
  }

  flushCurrent(openFence ?? listOpenFence)

  const linkRefFooter = linkRefDefs.length > 0 ? `\n\n${linkRefDefs.join("\n")}` : ""
  const total = rawBlocks.length
  return rawBlocks.map((blk, index) => {
    const baseRaw = blk.lines.join("\n")
    // Append shared link reference defs only when the block isn't itself a pure fence and uses `[...]`
    const needsRefDefs =
      linkRefFooter.length > 0 &&
      !baseRaw.startsWith("```") &&
      !baseRaw.startsWith("~~~") &&
      baseRaw.includes("[") &&
      !LINK_REF_DEF_RE.test(baseRaw)
    return {
      index,
      key: `md-block-${index}`,
      raw: needsRefDefs ? `${baseRaw}${linkRefFooter}` : baseRaw,
      closed: !isStreaming || index < total - 1,
      hasUnterminatedFence: blk.hasUnterminatedFence,
      fenceLang: blk.fenceLang,
    }
  })
}

export function detectUnterminatedFence(text: string): FenceState | null {
  const lines = text.replace(/\r\n?/g, "\n").split("\n")
  let open: FenceState | null = null
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    if (open) {
      if (isClosingFence(line, open) || isClosingFence(line.trimStart(), open)) {
        open = null
      }
    } else {
      const parsed = parseOpenFence(line) ?? parseOpenFence(line.trimStart())
      if (parsed) open = parsed
    }
  }
  return open
}

function countPipeColumns(row: string): number {
  const trimmed = row.trim().replace(/^\|/, "").replace(/\|$/, "")
  if (!trimmed) return 0
  return trimmed.split("|").length
}

function stabilizePartialTableTail(text: string): string {
  const lines = text.split("\n")
  if (lines.length === 2 && looksLikeTableHeader(lines[0])) {
    const second = lines[1]
    if (!TABLE_SEP_RE.test(second) && PARTIAL_TABLE_SEP_RE.test(second)) {
      const cols = Math.max(1, countPipeColumns(lines[0]))
      const completedSep = `| ${Array.from({ length: cols }, () => "---").join(" | ")} |`
      return `${lines[0]}\n${completedSep}`
    }
  }
  return text
}

function closeUnmatchedInlineToken(line: string, token: "**" | "~~" | "=="): string {
  // Strip inline code spans before counting emphasis delimiters so code content is untouched
  const withoutCode = line.replace(/`[^`]*`/g, "")
  let count = 0
  let idx = 0
  while ((idx = withoutCode.indexOf(token, idx)) !== -1) {
    if (idx === 0 || withoutCode[idx - 1] !== "\\") {
      count += 1
    }
    idx += token.length
  }
  if (count % 2 === 1) {
    const lastPos = line.lastIndexOf(token)
    const after = line.slice(lastPos + token.length)
    // Only close if non-whitespace content already started after the opening delimiter
    if (after.trim().length > 0 && !after.endsWith(" ")) {
      return `${line}${token}`
    }
  }
  return line
}

function closeUnmatchedInlineBacktick(line: string): string {
  let count = 0
  for (let i = 0; i < line.length; i++) {
    if (line[i] === "`" && (i === 0 || line[i - 1] !== "\\")) {
      count += 1
    }
  }
  if (count % 2 === 1) {
    const lastPos = line.lastIndexOf("`")
    const after = line.slice(lastPos + 1)
    if (after.length > 0) {
      return `${line}\``
    }
  }
  return line
}

/**
 * Stabilizes an actively streaming trailing Markdown block so unterminated fences,
 * partial table delimiter rows, and unclosed inline delimiters (`code`, `**bold**`,
 * `~~strike~~`, `==highlight==`) render cleanly without visual flicker.
 */
export function stabilizeStreamingMarkdownTail(raw: string): StabilizedMarkdownTail {
  if (!raw) return { content: raw, unterminatedFenceLang: null }
  const normalized = raw.replace(/\r\n?/g, "\n")

  // 1. Unterminated fenced code block (including inside a list item)
  const openFence = detectUnterminatedFence(normalized)
  if (openFence) {
    const closing = openFence.char.repeat(openFence.length)
    const needsNewline = normalized.length > 0 && !normalized.endsWith("\n")
    return {
      content: `${normalized}${needsNewline ? "\n" : ""}${closing}`,
      unterminatedFenceLang: openFence.lang ?? "",
    }
  }

  // 1b. Unterminated $$ display math block — close cleanly to avoid partial KaTeX error flash
  const mathFenceLines = normalized.split("\n").filter((l) => MATH_BLOCK_DELIM_RE.test(l))
  if (mathFenceLines.length % 2 === 1) {
    const needsNewline = normalized.length > 0 && !normalized.endsWith("\n")
    return {
      content: `${normalized}${needsNewline ? "\n" : ""}$$`,
      unterminatedFenceLang: null,
    }
  }

  // 2. Partial table separator stabilization
  let out = stabilizePartialTableTail(normalized)

  // 3. Stabilize inline code & symmetric emphasis on the active trailing line only
  const lines = out.split("\n")
  const lastIdx = lines.length - 1
  let tailLine = lines[lastIdx]
  if (tailLine && !TABLE_SEP_RE.test(tailLine) && !HR_RE.test(tailLine)) {
    tailLine = closeUnmatchedInlineBacktick(tailLine)
    tailLine = closeUnmatchedInlineToken(tailLine, "**")
    tailLine = closeUnmatchedInlineToken(tailLine, "~~")
    tailLine = closeUnmatchedInlineToken(tailLine, "==")
    lines[lastIdx] = tailLine
    out = lines.join("\n")
  }

  return {
    content: out,
    unterminatedFenceLang: null,
  }
}
