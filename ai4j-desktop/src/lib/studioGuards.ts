import type { ModelDescriptor, PendingApproval, SessionSnapshot } from "@/types"

export const INTERNAL_HIDDEN_CONTEXT_SOURCES = new Set([
  "time-context", "skill-delta", "mode-delta", "plugin-delta", "mcp-delta", "memory-context", "harness-context", "user-steer",
])

const DEVICE_PATTERNS: Array<[RegExp, string]> = [
  [/iPhone/i, "iPhone"], [/iPad/i, "iPad"], [/Android/i, "Android Device"],
  [/Macintosh/i, "Mac Browser"], [/Windows/i, "Windows Browser"], [/Linux/i, "Linux Browser"],
]

const HIGH_RISK_TOOL_RE =
  /(^|[_\-:.])(bash|shell|exec|terminal|command|powershell|cmd|write_file|edit_file|apply_patch|patch|delete_file|remove_file|rm|write|edit)($|[_\-:.])/i
const HIGH_RISK_CMD_RE =
  /\b(rm\s+-|rm\s+|del\s+|rmdir\b|git\s+reset|git\s+push\s+(--force|-f)|git\s+clean|drop\s+table|truncate\s+table|chmod\b|chown\b|sudo\b|mkfs\b|dd\s+if=|kill\s+-9|shutdown\b|reboot\b)/i

export const isInternalHiddenContextSource = (source?: string | null): boolean =>
  Boolean(source && INTERNAL_HIDDEN_CONTEXT_SOURCES.has(source.trim().toLowerCase()))

export const getActiveModelMeta = (snapshot: SessionSnapshot): ModelDescriptor | null =>
  snapshot.activeModelMeta?.id?.trim() ? snapshot.activeModelMeta : null

export function detectClientDeviceName(): string {
  const ua = typeof navigator === "undefined" ? "" : navigator.userAgent || ""
  return DEVICE_PATTERNS.find(([re]) => re.test(ua))?.[1] ?? "Mobile Browser"
}

export const isHighRiskApproval = (approval: PendingApproval): boolean =>
  HIGH_RISK_TOOL_RE.test((approval.tool || "").trim()) || HIGH_RISK_CMD_RE.test((approval.command || "").trim())
