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
