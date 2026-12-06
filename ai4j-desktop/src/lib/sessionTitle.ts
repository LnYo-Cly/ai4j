export const NO_PROJECT_WORKSPACE_ID = "__no_project__"

/**
 * Returns true when the given workspace path represents the sentinel
 * "No Project" (general chat without a bound local repository) workspace.
 */
export function isNoProjectWorkspace(workspacePath?: string | null): boolean {
  if (!workspacePath) return false
  const trimmed = workspacePath.trim()
  if (!trimmed) return false
  if (trimmed === NO_PROJECT_WORKSPACE_ID) return true
  const normalized = trimmed.replace(/\\/g, "/").toLowerCase()
  return normalized.endsWith("/.ai4j/general-chat") || normalized === ".ai4j/general-chat"
}

/**
 * Canonical slash-normalized key for tracking reviewed file paths across
 * Windows and POSIX platforms without key drift between Changes and Files tabs.
 */
export function normalizeReviewPath(filePath: string): string {
  return String(filePath || "").replace(/\\/g, "/").replace(/^\.\//, "")
}

const BOILERPLATE_PREFIXES = [
  /^Goal\s+Continue the current coding session\.?\s*/i,
  /^#+\s*/g,
]

/**
 * Strips leaked model tool-call XML, thinking tags, fenced code headers, and
 * system boilerplate from session summaries so sidebars and command palettes
 * always display clean, human-readable titles.
 */
export function sanitizeSessionTitle(
  summary: string | null | undefined,
  sessionId: string | null | undefined,
  unnamedFallback: string,
): string {
  let text = String(summary || "")
  // Remove complete tool/function/thought/context XML blocks
  text = text.replace(/<(tool_call|function_call|thought|thinking|context|antml:function_calls|invoke)\b[^>]*>[\s\S]*?<\/\1>/gi, " ")
  // Remove truncated/unclosed tool call tags (e.g. `<tool_call>ask_user("q...`)
  text = text.replace(/<(tool_call|function_call|thought|thinking|context|antml:function_calls|invoke)\b[^>]*>[\s\S]*$/gi, " ")
  // Strip stray XML-like wrappers and fenced code ticks
  text = text.replace(/<\/?(?:tool_call|function_call|thought|thinking|a2ui|system|context)[^>]*>/gi, " ")
  text = text.replace(/```[a-zA-Z0-9_-]*/g, " ")
  text = text.replace(/\r?\n+/g, " ")
  for (const re of BOILERPLATE_PREFIXES) {
    text = text.replace(re, "")
  }
  text = text.replace(/\s+/g, " ").trim()

  if (
    !text ||
    /^constraints\s*(&|and)\s*preferences/i.test(text) ||
    (sessionId && text === sessionId)
  ) {
    return unnamedFallback
  }
  return text
}
