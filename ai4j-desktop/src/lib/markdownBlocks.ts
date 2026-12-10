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

type BlockKind = "none" | "paragraph" | "fence" | "math" | "blockquote" | "list" | "table"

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
const FOOTNOTE_RE = /^ {0,3}\[\^[^\]]+\]:|\[\^[^\]]+\]/

const isBlankLine = (line: string): boolean => /^[ \t]*$/.test(line)
const isIndented = (line: string): boolean => /^(?: {2,}|\t)/.test(line)
const looksLikeTableHeader = (line: string): boolean =>
  line.includes("|") && !isBlankLine(line) && !LIST_ITEM_RE.test(line) && !ATX_HEADING_RE.test(line)

function isClosingFence(line: string, fence: FenceState): boolean {
  const m = /^ {0,3}(`{3,}|~{3,})$/.exec(line.replace(/[ \t]+$/, ""))
  return Boolean(m && m[1][0] === fence.char && m[1].length >= fence.length)
}

function parseOpenFence(line: string): FenceState | null {
  const m = FENCE_OPEN_RE.exec(line)
  if (!m || (m[1][0] === "`" && (m[2] ?? "").includes("`"))) return null
  return { char: m[1][0] as "`" | "~", length: m[1].length, lang: (m[2] ?? "").trim().split(/\s+/)[0]?.toLowerCase() || null }
}

const makeSingleBlock = (raw: string, isStreaming: boolean, fence: FenceState | null): MarkdownBlock[] => [
  { index: 0, key: "md-block-0", raw, closed: !isStreaming, hasUnterminatedFence: Boolean(fence), fenceLang: fence?.lang ?? null },
]

export function splitMarkdownBlocks(markdown: string, isStreaming: boolean): MarkdownBlock[] {
  if (!markdown) return []
  const normalized = markdown.replace(/\r\n?/g, "\n")
  if (!normalized.trim()) return makeSingleBlock(normalized, isStreaming, null)

  const lines = normalized.split("\n")
  const linkRefDefs: string[] = []
  let scanFence: FenceState | null = null
  for (const line of lines) {
    if (scanFence) {
      if (isClosingFence(line, scanFence)) scanFence = null
      continue
    }
    if ((scanFence = parseOpenFence(line))) continue
    if (FOOTNOTE_RE.test(line)) return makeSingleBlock(normalized, isStreaming, detectUnterminatedFence(normalized))
    if (LINK_REF_DEF_RE.test(line)) linkRefDefs.push(line)
  }

  const rawBlocks: Array<{ lines: string[]; hasUnterminatedFence: boolean; fenceLang: string | null }> = []
  const state: { kind: BlockKind; lines: string[]; openFence: FenceState | null; listOpenFence: FenceState | null } = {
    kind: "none", lines: [], openFence: null, listOpenFence: null,
  }

  const flushCurrent = (unterminatedFence: FenceState | null = null) => {
    let start = 0
    let end = state.lines.length
    while (start < end && isBlankLine(state.lines[start])) start++
    while (end > start && isBlankLine(state.lines[end - 1])) end--
    if (start < end) {
      rawBlocks.push({ lines: state.lines.slice(start, end), hasUnterminatedFence: Boolean(unterminatedFence), fenceLang: unterminatedFence?.lang ?? null })
    }
    state.lines = []
    state.kind = "none"
  }

  const startBlock = (kind: BlockKind, initialLines: string[]) => {
    if (state.kind !== "none") flushCurrent()
    state.kind = kind
    state.lines = initialLines
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    if (state.kind === "fence" && state.openFence) {
      state.lines.push(line)
      if (isClosingFence(line, state.openFence)) {
        state.openFence = null
        flushCurrent()
      }
      continue
    }
    if (state.kind === "math") {
      state.lines.push(line)
      if (MATH_BLOCK_DELIM_RE.test(line)) flushCurrent()
      continue
    }
    if (state.kind === "list" && state.listOpenFence) {
      state.lines.push(line)
      if (isClosingFence(line.trimStart(), state.listOpenFence)) state.listOpenFence = null
      continue
    }

    const blank = isBlankLine(line)
    const openedFence = blank ? null : parseOpenFence(line)
    const headingOrFence = ATX_HEADING_RE.test(line) || Boolean(openedFence)

    if (state.kind === "list") {
      if (blank) {
        const nextIdx = lines.findIndex((l, idx) => idx > i && !isBlankLine(l))
        if (nextIdx >= 0 && (LIST_ITEM_RE.test(lines[nextIdx]) || isIndented(lines[nextIdx]))) state.lines.push(line)
        else flushCurrent()
        continue
      }
      if (LIST_ITEM_RE.test(line) || isIndented(line)) {
        state.listOpenFence = parseOpenFence(line.trimStart())
        state.lines.push(line)
        continue
      }
      if (!headingOrFence && !HR_RE.test(line) && !BLOCKQUOTE_RE.test(line)) {
        state.lines.push(line)
        continue
      }
      flushCurrent()
    }
    if (state.kind === "blockquote" || state.kind === "table") {
      const stays =
        !blank &&
        (state.kind === "blockquote"
          ? BLOCKQUOTE_RE.test(line) || (!headingOrFence && !HR_RE.test(line) && !LIST_ITEM_RE.test(line))
          : line.includes("|") && !headingOrFence && !BLOCKQUOTE_RE.test(line))
      if (stays) {
        state.lines.push(line)
        continue
      }
      flushCurrent()
      if (blank) continue
    }

    if (blank) {
      if (state.kind !== "none") flushCurrent()
      continue
    }
    if (openedFence) {
      startBlock("fence", [line])
      state.openFence = openedFence
      continue
    }
    if (state.kind === "paragraph" && SETEXT_UNDERLINE_RE.test(line)) {
      state.lines.push(line)
      flushCurrent()
      continue
    }
    if (ATX_HEADING_RE.test(line) || HR_RE.test(line)) {
      if (state.kind !== "none") flushCurrent()
      rawBlocks.push({ lines: [line], hasUnterminatedFence: false, fenceLang: null })
      continue
    }
    const opener: BlockKind | null =
      MATH_BLOCK_DELIM_RE.test(line) ? "math" : BLOCKQUOTE_RE.test(line) ? "blockquote" : LIST_ITEM_RE.test(line) ? "list" : null
    if (opener) {
      startBlock(opener, [line])
      continue
    }
    if (looksLikeTableHeader(line) && i + 1 < lines.length) {
      const nextLine = lines[i + 1]
      if (TABLE_SEP_RE.test(nextLine) || (isStreaming && i + 1 === lines.length - 1 && PARTIAL_TABLE_SEP_RE.test(nextLine))) {
        startBlock("table", [line, nextLine])
        i += 1
        continue
      }
    }
    if (state.kind === "none") startBlock("paragraph", [line])
    else state.lines.push(line)
  }

  flushCurrent(state.openFence ?? state.listOpenFence)
  const linkRefFooter = linkRefDefs.length > 0 ? `\n\n${linkRefDefs.join("\n")}` : ""
  return rawBlocks.map((blk, index) => {
    const baseRaw = blk.lines.join("\n")
    const needsRefDefs =
      linkRefFooter.length > 0 && !baseRaw.startsWith("```") && !baseRaw.startsWith("~~~") && baseRaw.includes("[") && !LINK_REF_DEF_RE.test(baseRaw)
    return {
      index,
      key: `md-block-${index}`,
      raw: needsRefDefs ? `${baseRaw}${linkRefFooter}` : baseRaw,
      closed: !isStreaming || index < rawBlocks.length - 1,
      hasUnterminatedFence: blk.hasUnterminatedFence,
      fenceLang: blk.fenceLang,
    }
  })
}

export function detectUnterminatedFence(text: string): FenceState | null {
  let open: FenceState | null = null
  for (const line of text.replace(/\r\n?/g, "\n").split("\n")) {
    if (open) {
      if (isClosingFence(line, open) || isClosingFence(line.trimStart(), open)) open = null
    } else open = parseOpenFence(line) ?? parseOpenFence(line.trimStart())
  }
  return open
}

const appendClosingLine = (text: string, closing: string): string =>
  `${text}${text.length > 0 && !text.endsWith("\n") ? "\n" : ""}${closing}`

function closeUnmatchedDelimiter(line: string, token: "`" | "**" | "~~" | "=="): string {
  const source = token === "`" ? line : line.replace(/`[^`]*`/g, "")
  let count = 0
  let idx = 0
  while ((idx = source.indexOf(token, idx)) !== -1) {
    if (idx === 0 || source[idx - 1] !== "\\") count += 1
    idx += token.length
  }
  if (count % 2 === 1) {
    const after = line.slice(line.lastIndexOf(token) + token.length)
    if (token === "`" ? after.length > 0 : after.trim().length > 0 && !after.endsWith(" ")) return `${line}${token}`
  }
  return line
}

export function stabilizeStreamingMarkdownTail(raw: string): StabilizedMarkdownTail {
  if (!raw) return { content: raw, unterminatedFenceLang: null }
  const normalized = raw.replace(/\r\n?/g, "\n")
  const openFence = detectUnterminatedFence(normalized)
  if (openFence) {
    return { content: appendClosingLine(normalized, openFence.char.repeat(openFence.length)), unterminatedFenceLang: openFence.lang ?? "" }
  }
  if (normalized.split("\n").filter((l) => MATH_BLOCK_DELIM_RE.test(l)).length % 2 === 1) {
    return { content: appendClosingLine(normalized, "$$"), unterminatedFenceLang: null }
  }
  const lines = normalized.split("\n")
  if (lines.length === 2 && looksLikeTableHeader(lines[0]) && !TABLE_SEP_RE.test(lines[1]) && PARTIAL_TABLE_SEP_RE.test(lines[1])) {
    const trimmed = lines[0].trim().replace(/^\|/, "").replace(/\|$/, "")
    const cols = Math.max(1, trimmed ? trimmed.split("|").length : 0)
    lines[1] = `| ${Array.from({ length: cols }, () => "---").join(" | ")} |`
  }
  const lastIdx = lines.length - 1
  if (lines[lastIdx] && !TABLE_SEP_RE.test(lines[lastIdx]) && !HR_RE.test(lines[lastIdx])) {
    for (const token of ["`", "**", "~~", "=="] as const) lines[lastIdx] = closeUnmatchedDelimiter(lines[lastIdx], token)
  }
  return { content: lines.join("\n"), unterminatedFenceLang: null }
}
