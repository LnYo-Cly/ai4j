import type { ModelDescriptor, PendingApproval, SessionSnapshot } from "@/types"

export const INTERNAL_HIDDEN_CONTEXT_SOURCES = new Set([
  "time-context",
  "skill-delta",
  "mode-delta",
  "plugin-delta",
  "mcp-delta",
  "memory-context",
  "harness-context",
])

export function isInternalHiddenContextSource(source?: string | null): boolean {
  if (!source) return false
  return INTERNAL_HIDDEN_CONTEXT_SOURCES.has(source.trim().toLowerCase())
}

export function getActiveModelMeta(snapshot: SessionSnapshot): ModelDescriptor | null {
  const meta = snapshot.activeModelMeta
  return meta?.id?.trim() ? meta : null
}

export function detectClientDeviceName(): string {
  if (typeof navigator === "undefined") return "Mobile Browser"
  const ua = navigator.userAgent || ""
  if (/iPhone/i.test(ua)) return "iPhone"
  if (/iPad/i.test(ua)) return "iPad"
  if (/Android/i.test(ua)) return "Android Device"
  if (/Macintosh/i.test(ua)) return "Mac Browser"
  if (/Windows/i.test(ua)) return "Windows Browser"
  if (/Linux/i.test(ua)) return "Linux Browser"
  return "Mobile Browser"
}

const HIGH_RISK_TOOL_RE =
  /(^|[_\-:.])(bash|shell|exec|terminal|command|powershell|cmd|write_file|edit_file|apply_patch|patch|delete_file|remove_file|rm|write|edit)($|[_\-:.])/i

const HIGH_RISK_CMD_RE =
  /\b(rm\s+-|rm\s+|del\s+|rmdir\b|git\s+reset|git\s+push\s+(--force|-f)|git\s+clean|drop\s+table|truncate\s+table|chmod\b|chown\b|sudo\b|mkfs\b|dd\s+if=|kill\s+-9|shutdown\b|reboot\b)/i

export function isHighRiskApproval(approval: PendingApproval): boolean {
  const tool = (approval.tool || "").trim()
  const cmd = (approval.command || "").trim()
  return HIGH_RISK_TOOL_RE.test(tool) || HIGH_RISK_CMD_RE.test(cmd)
}
