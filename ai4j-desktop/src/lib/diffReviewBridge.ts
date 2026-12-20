export type DiffLineSide = "deletions" | "additions"
export interface LineRangeInput { start: number; end: number; side?: DiffLineSide; endSide?: DiffLineSide }
export interface NormalizedLineRange { startLine: number; endLine: number; side?: DiffLineSide; lineTag: string }
export interface DiffReviewQuotePayload {
  filePath: string
  startLine: number
  endLine: number
  side?: DiffLineSide
  viewMode: "code" | "diff"
  snippet: string
  comment: string
}

const HUNK_HEADER_RE = /^@@\s+-(\d+)(?:,(\d+))?\s+\+(\d+)(?:,(\d+))?\s+@@/
const FENCE_ALIAS: Record<string, string> = {
  mjs: "js", cjs: "js", py: "python", rs: "rust", htm: "html", yml: "yaml", md: "markdown", sh: "bash", ps1: "powershell",
}

function formatExcerpt(lines: string[], maxLines: number, suffix: (extra: number) => string) {
  const truncated = lines.length > maxLines
  const kept = truncated ? lines.slice(0, maxLines) : lines
  return {
    text: truncated ? `${kept.join("\n")}\n${suffix(lines.length - maxLines)}` : kept.join("\n"),
    lineCount: lines.length,
    truncated,
  }
}

export function normalizeLineRange(range: LineRangeInput): NormalizedLineRange {
  const rawStart = Math.max(1, Math.floor(Number(range.start) || 1))
  const rawEnd = Math.max(1, Math.floor(Number(range.end) || rawStart))
  const startLine = Math.min(rawStart, rawEnd)
  const endLine = Math.max(rawStart, rawEnd)
  return {
    startLine, endLine, side: range.side ?? range.endSide,
    lineTag: startLine === endLine ? `L${startLine}` : `L${startLine}-L${endLine}`,
  }
}

export function inferFenceLangFromPath(filePath: string): string {
  const clean = (filePath || "").replace(/\\/g, "/").split("/").pop() || ""
  const ext = clean.includes(".") ? clean.split(".").pop()?.toLowerCase() || "" : ""
  return FENCE_ALIAS[ext] ?? ext
}

export function extractCodeLines(content: string, startLine: number, endLine: number, maxLines = 24) {
  if (!content) return { text: "", lineCount: 0, truncated: false }
  const lines = content.replace(/\r\n?/g, "\n").split("\n")
  const lo = Math.max(1, Math.min(startLine, lines.length))
  const hi = Math.max(lo, Math.min(endLine, lines.length))
  return formatExcerpt(lines.slice(lo - 1, hi), maxLines, (n) => `// ... (${n} more lines)`)
}

export function extractUnifiedDiffLines(
  patch: string, startLine: number, endLine: number, side?: DiffLineSide, maxLines = 24,
) {
  if (!patch) return { text: "", lineCount: 0, truncated: false }
  const lines = patch.replace(/\r\n?/g, "\n").split("\n")
  const lo = Math.min(startLine, endLine)
  const hi = Math.max(startLine, endLine)
  const preferOld = side === "deletions"
  const isMetaLine = (l: string) => l.startsWith("diff --git ") || l.startsWith("--- ") || l.startsWith("+++ ")

  let inHunk = false
  let oldLine = 0
  let newLine = 0
  const matched: string[] = []

  for (const raw of lines) {
    const hunk = HUNK_HEADER_RE.exec(raw)
    if (hunk) {
      inHunk = true
      oldLine = Number(hunk[1]) || 1
      newLine = Number(hunk[3]) || 1
      continue
    }
    if (!inHunk) continue
    if (isMetaLine(raw)) {
      inHunk = false
      continue
    }
    if (raw.startsWith("\\ No newline")) continue
    if (raw.startsWith("-")) {
      if (preferOld && oldLine >= lo && oldLine <= hi) matched.push(raw)
      oldLine += 1
    } else if (raw.startsWith("+")) {
      if (!preferOld && newLine >= lo && newLine <= hi) matched.push(raw)
      newLine += 1
    } else {
      const lineNum = preferOld ? oldLine : newLine
      if (lineNum >= lo && lineNum <= hi) matched.push(raw.startsWith(" ") ? raw : ` ${raw}`)
      oldLine += 1
      newLine += 1
    }
  }

  const target = matched.length === 0 && !lines.some((l) => HUNK_HEADER_RE.test(l))
    ? lines.filter((l) => !isMetaLine(l)).slice(Math.max(0, lo - 1), hi)
    : matched
  return formatExcerpt(target, maxLines, (n) => `... (+${n} lines)`)
}

export function formatDiffReviewQuote(payload: DiffReviewQuotePayload): string {
  const cleanPath = (payload.filePath || "").replace(/\\/g, "/").replace(/^\/+/, "")
  const norm = normalizeLineRange({ start: payload.startLine, end: payload.endLine, side: payload.side })
  const sideTag = payload.viewMode === "diff" ? (norm.side === "deletions" ? " (diff -)" : " (diff +)") : ""
  const parts = [`[Review ${cleanPath}#${norm.lineTag}${sideTag}]`]
  const comment = payload.comment.trim()
  const snippet = payload.snippet.trimEnd()
  if (comment) parts.push(`Review note: ${comment}`)
  if (snippet) parts.push(`\`\`\`${payload.viewMode === "diff" ? "diff" : inferFenceLangFromPath(cleanPath)}\n${snippet}\n\`\`\``)
  return parts.join("\n")
}

export interface FileLineQuoteRef {
  filePath: string
  basename: string
  startLine: number
  endLine: number
  side?: DiffLineSide
  lineTag: string
}

const REVIEW_HEADER_RE = /^\[Review\s+([^\]]+?)(?:#(L\d+(?:-L\d+)?))?\s*(\(diff [+-]\))?\]$/

/** Parses the `[Review path#L344-L348 (diff +)]` header emitted by {@link formatDiffReviewQuote}. */
export function parseFileLineQuote(rawText: string): FileLineQuoteRef | null {
  const firstLine = (rawText || "").replace(/\r\n?/g, "\n").split("\n")[0]?.trim() ?? ""
  const match = REVIEW_HEADER_RE.exec(firstLine)
  if (!match || !match[1]) return null
  const cleanPath = match[1].replace(/\\/g, "/").replace(/^\/+/, "").trim()
  if (!cleanPath) return null
  const tag = match[2] ?? ""
  const nums = tag.replace(/L/g, "").split("-").map((n) => Number.parseInt(n, 10)).filter((n) => Number.isFinite(n))
  const startLine = nums[0] ?? 0
  const endLine = nums.length > 1 ? nums[nums.length - 1] : startLine
  if (startLine <= 0) return null
  return {
    filePath: cleanPath,
    basename: cleanPath.split("/").pop() || cleanPath,
    startLine,
    endLine: endLine > 0 ? endLine : startLine,
    side: match[3] === "(diff -)" ? "deletions" : match[3] === "(diff +)" ? "additions" : undefined,
    lineTag: tag || `L${startLine}`,
  }
}

/** Compact chip label, e.g. `HarnessCenterPeerRequestHandler.java#L344-348`. */
export function formatFileLineChipLabel(ref: Pick<FileLineQuoteRef, "basename" | "startLine" | "endLine">): string {
  const range = ref.startLine === ref.endLine ? `L${ref.startLine}` : `L${ref.startLine}-${ref.endLine}`
  return `${ref.basename}#${range}`
}

/**
 * Composer inline-token label for a quote: review quotes collapse to the compact `File.java#L344-348`
 * chip label, plain chat quotes keep the truncated single-line preview.
 */
export function formatQuoteTokenLabel(rawText: string, maxChars = 26): string {
  const singleLine = (rawText || "").replace(/\s+/g, " ").trim()
  if (!singleLine) return ""
  const ref = parseFileLineQuote(rawText)
  if (ref) return formatFileLineChipLabel(ref)
  return singleLine.length > maxChars ? `${singleLine.slice(0, maxChars)} ...` : singleLine
}

/** Header for a plain text selection quote so Composer can render a compact file+line chip. */
export function buildSelectionQuoteText(params: {
  filePath: string
  rawText: string
  range?: { start: number; end: number; side?: DiffLineSide } | null
}): string {
  const cleanPath = (params.filePath || "").replace(/\\/g, "/").replace(/^\/+/, "")
  const raw = params.rawText ?? ""
  if (!params.range || !cleanPath) return cleanPath ? `[${cleanPath}]\n${raw}` : raw
  const norm = normalizeLineRange(params.range)
  return `[Review ${cleanPath}#${norm.lineTag}]\n${raw}`
}
