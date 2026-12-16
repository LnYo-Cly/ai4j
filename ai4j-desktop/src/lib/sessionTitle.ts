export const NO_PROJECT_WORKSPACE_ID = "__no_project__"

const DEFAULT_WORKSPACE_SENTINELS = new Set(["\u9ed8\u8ba4\u5de5\u4f5c\u533a", "default workspace"])

export const isDefaultWorkspaceName = (name?: string | null): boolean =>
  Boolean(name && DEFAULT_WORKSPACE_SENTINELS.has(name.trim().toLowerCase()))

export function resolveDisplayWorkspaceName(rawName: string | null | undefined, localizedDefault: string): string {
  const trimmed = (rawName || "").trim()
  return !trimmed || isDefaultWorkspaceName(trimmed) ? localizedDefault : trimmed
}

export function isNoProjectWorkspace(workspacePath?: string | null): boolean {
  const trimmed = workspacePath?.trim()
  if (!trimmed) return false
  if (trimmed === NO_PROJECT_WORKSPACE_ID) return true
  const normalized = trimmed.replace(/\\/g, "/").toLowerCase()
  return normalized.endsWith("/.ai4j/general-chat") || normalized === ".ai4j/general-chat"
}

export const normalizeReviewPath = (filePath: string): string =>
  String(filePath || "").replace(/\\/g, "/").replace(/^\.\//, "")

export function sanitizeSessionTitle(
  summary: string | null | undefined, sessionId: string | null | undefined, unnamedFallback: string,
): string {
  const text = String(summary || "")
    .replace(/<\s*[|\uFF5C][^>\r\n]*[|\uFF5C][^>\r\n]*>/g, " ")
    .replace(/<(dsml|tool_call|function_calls?|thought|thinking|context|antml:function_calls|invoke)\b[^>]*>[\s\S]*?<\/\1>/gi, " ")
    .replace(/<(dsml|tool_call|function_calls?|thought|thinking|context|antml:function_calls|invoke)\b[^>]*>[\s\S]*$/gi, " ")
    .replace(/<\/?(?:dsml|tool_call|function_calls?|thought|thinking|a2ui|system|context|invoke)[^>]*>/gi, " ")
    .replace(/```[a-zA-Z0-9_-]*/g, " ")
    .replace(/\r?\n+/g, " ")
    .replace(/^Goal\s+Continue the current coding session\.?\s*/i, "")
    .replace(/^#+\s*/g, "")
    .replace(/\s+/g, " ")
    .trim()
  const isDsmlGarbage = /dsml/i.test(text) && /[|\uFF5C<>]/.test(text)
  return !text || isDsmlGarbage || /^constraints\s*(&|and)\s*preferences/i.test(text) || (sessionId && text === sessionId)
    ? unnamedFallback
    : text
}
