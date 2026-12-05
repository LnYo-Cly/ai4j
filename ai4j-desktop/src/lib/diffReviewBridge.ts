export type DiffLineSide = "deletions" | "additions"

export interface LineRangeInput {
  start: number
  end: number
  side?: DiffLineSide
  endSide?: DiffLineSide
}

export interface NormalizedLineRange {
  startLine: number
  endLine: number
  side?: DiffLineSide
  lineTag: string
}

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

/**
 * Normalizes a potentially reversed `@pierre/diffs` `SelectedLineRange` (`start > end`)
 * into an ordered 1-based line interval and canonical `#Lstart-Lend` label.
 */
export function normalizeLineRange(range: LineRangeInput): NormalizedLineRange {
  const rawStart = Math.max(1, Math.floor(Number(range.start) || 1))
  const rawEnd = Math.max(1, Math.floor(Number(range.end) || rawStart))
  const startLine = Math.min(rawStart, rawEnd)
  const endLine = Math.max(rawStart, rawEnd)
  const side = range.side ?? range.endSide
  const lineTag = startLine === endLine ? `L${startLine}` : `L${startLine}-L${endLine}`
  return { startLine, endLine, side, lineTag }
}

export function inferFenceLangFromPath(filePath: string): string {
  const clean = (filePath || "").replace(/\\/g, "/").split("/").pop() || ""
  const ext = clean.includes(".") ? clean.split(".").pop()?.toLowerCase() || "" : ""
  const alias: Record<string, string> = {
    ts: "ts",
    tsx: "tsx",
    js: "js",
    jsx: "jsx",
    mjs: "js",
    cjs: "js",
    java: "java",
    py: "python",
    rs: "rust",
    go: "go",
    css: "css",
    scss: "scss",
    html: "html",
    htm: "html",
    json: "json",
    yml: "yaml",
    yaml: "yaml",
    md: "markdown",
    sh: "bash",
    ps1: "powershell",
    sql: "sql",
    xml: "xml",
  }
  return alias[ext] ?? ext
}

/**
 * Extracts exact 1-based lines `[startLine, endLine]` from a source file string.
 */
export function extractCodeLines(
  content: string,
  startLine: number,
  endLine: number,
  maxLines = 24,
): { text: string; lineCount: number; truncated: boolean } {
  if (!content) return { text: "", lineCount: 0, truncated: false }
  const lines = content.replace(/\r\n?/g, "\n").split("\n")
  const lo = Math.max(1, Math.min(startLine, lines.length))
  const hi = Math.max(lo, Math.min(endLine, lines.length))
  const sliced = lines.slice(lo - 1, hi)
  const truncated = sliced.length > maxLines
  const kept = truncated ? sliced.slice(0, maxLines) : sliced
  const text = truncated ? `${kept.join("\n")}\n// ... (${sliced.length - maxLines} more lines)` : kept.join("\n")
  return { text, lineCount: sliced.length, truncated }
}

/**
 * Extracts lines matching `[startLine, endLine]` (and optional `deletions` / `additions` side)
 * from a unified diff patch by walking `@@ -old,+new @@` hunk line counters.
 */
export function extractUnifiedDiffLines(
  patch: string,
  startLine: number,
  endLine: number,
  side?: DiffLineSide,
  maxLines = 24,
): { text: string; lineCount: number; truncated: boolean } {
  if (!patch) return { text: "", lineCount: 0, truncated: false }
  const lines = patch.replace(/\r\n?/g, "\n").split("\n")
  const lo = Math.min(startLine, endLine)
  const hi = Math.max(startLine, endLine)
  const preferOld = side === "deletions"

  let inHunk = false
  let oldLine = 0
  let newLine = 0
  const matched: string[] = []

  for (let i = 0; i < lines.length; i++) {
    const raw = lines[i]
    const hunk = HUNK_HEADER_RE.exec(raw)
    if (hunk) {
      inHunk = true
      oldLine = Number(hunk[1]) || 1
      newLine = Number(hunk[3]) || 1
      continue
    }
    if (!inHunk) continue
    if (raw.startsWith("diff --git ") || raw.startsWith("--- ") || raw.startsWith("+++ ")) {
      inHunk = false
      continue
    }
    if (raw.startsWith("\\ No newline")) continue

    if (raw.startsWith("-")) {
      const hit = preferOld && oldLine >= lo && oldLine <= hi
      if (hit) matched.push(raw)
      oldLine += 1
    } else if (raw.startsWith("+")) {
      const hit = !preferOld && newLine >= lo && newLine <= hi
      if (hit) matched.push(raw)
      newLine += 1
    } else {
      const lineNum = preferOld ? oldLine : newLine
      if (lineNum >= lo && lineNum <= hi) {
        matched.push(raw.startsWith(" ") ? raw : ` ${raw}`)
      }
      oldLine += 1
      newLine += 1
    }
  }

  // Fallback when patch had bare +/- lines without `@@` headers
  if (matched.length === 0 && !lines.some((l) => HUNK_HEADER_RE.test(l))) {
    const body = lines.filter(
      (l) => !l.startsWith("diff --git ") && !l.startsWith("--- ") && !l.startsWith("+++ "),
    )
    const fallback = body.slice(Math.max(0, lo - 1), Math.min(body.length, hi))
    const truncated = fallback.length > maxLines
    const kept = truncated ? fallback.slice(0, maxLines) : fallback
    return {
      text: truncated ? `${kept.join("\n")}\n... (+${fallback.length - maxLines} lines)` : kept.join("\n"),
      lineCount: fallback.length,
      truncated,
    }
  }

  const truncated = matched.length > maxLines
  const kept = truncated ? matched.slice(0, maxLines) : matched
  return {
    text: truncated ? `${kept.join("\n")}\n... (+${matched.length - maxLines} lines)` : kept.join("\n"),
    lineCount: matched.length,
    truncated,
  }
}

/**
 * Formats a structured, line-anchored Diff/Code review comment payload ready for
 * `InlineTokenComposer.insertQuoteToken(...)` without disturbing existing drafts.
 */
export function formatDiffReviewQuote(payload: DiffReviewQuotePayload): string {
  const cleanPath = (payload.filePath || "").replace(/\\/g, "/").replace(/^\/+/, "")
  const norm = normalizeLineRange({
    start: payload.startLine,
    end: payload.endLine,
    side: payload.side,
  })
  const sideTag =
    payload.viewMode === "diff"
      ? norm.side === "deletions"
        ? " (diff -)"
        : " (diff +)"
      : ""
  const header = `[Review ${cleanPath}#${norm.lineTag}${sideTag}]`
  const comment = payload.comment.trim()
  const snippet = payload.snippet.trimEnd()
  const fenceLang = payload.viewMode === "diff" ? "diff" : inferFenceLangFromPath(cleanPath)

  const parts: string[] = [header]
  if (comment) {
    parts.push(`Review note: ${comment}`)
  }
  if (snippet) {
    parts.push(`\`\`\`${fenceLang}\n${snippet}\n\`\`\``)
  }
  return parts.join("\n")
}
