import type { ResolvedTheme } from "../theme/themes.js"

export type TuiAgentCliKind =
  | "ai4j"
  | "codex"
  | "claude"
  | "gemini"
  | "deepseek"
  | "opencode"
  | "agy"
  | "devin"
  | "kimi"
  | "qwen"
  | "copilot"
  | "cursor"
  | "goose"
  | "kiro"
  | "cline"
  | "a2a"
  | "acp"

export interface TuiAgentCliHints {
  icon?: string | null
  clientKind?: string | null
  id?: string | null
  runtimeType?: string | null
  command?: string | null
  providerId?: string | null
  name?: string | null
}

export interface AgentCliGlyphBadge {
  kind: TuiAgentCliKind
  glyph: string
  color: string
}

function matchKindToken(raw?: string | null): TuiAgentCliKind | null {
  if (!raw) return null
  const s = raw.trim().toLowerCase()
  if (!s) return null
  if (s === "a2a") return "a2a"
  if (s.includes("codex")) return "codex"
  if (s.includes("claude")) return "claude"
  if (s.includes("opencode")) return "opencode"
  if (s.includes("gemini")) return "gemini"
  if (s.includes("deepseek") || s === "dsh" || s.startsWith("dsh-") || s.startsWith("dsh_")) return "deepseek"
  if (s === "agy" || s.startsWith("agy-") || s.startsWith("agy:") || s.includes("antigravity")) return "agy"
  if (s.includes("devin")) return "devin"
  if (s.includes("kimi")) return "kimi"
  if (s.includes("qwen")) return "qwen"
  if (s.includes("copilot")) return "copilot"
  if (s.includes("cursor")) return "cursor"
  if (s.includes("goose")) return "goose"
  if (s.includes("kiro")) return "kiro"
  if (s.includes("cline")) return "cline"
  if (s.includes("ai4j") || s === "sdk-default") return "ai4j"
  return null
}

function commandBaseName(command?: string | null): string | null {
  if (!command) return null
  const base = command.trim().split(/[\\/]/).pop() || ""
  return base.replace(/\.(exe|cmd|bat|ps1|com)$/i, "")
}

export function resolveTuiAgentCliKind(hints: TuiAgentCliHints): TuiAgentCliKind {
  const candidates = [
    hints.icon,
    hints.clientKind,
    commandBaseName(hints.command),
    hints.runtimeType?.replace(/^ha:/i, ""),
    hints.id,
    hints.name,
    hints.providerId,
  ]
  for (const c of candidates) {
    const matched = matchKindToken(c)
    if (matched) return matched
  }
  const rt = (hints.runtimeType || "").trim().toLowerCase()
  if (rt === "ai4j-sdk") return "ai4j"
  if (rt === "a2a") return "a2a"
  return "acp"
}

export function getAgentCliGlyph(
  hints: TuiAgentCliHints,
  theme: ResolvedTheme,
  muted = false,
): AgentCliGlyphBadge {
  const kind = resolveTuiAgentCliKind(hints)
  let glyph = "❯"
  let color = theme.accent

  switch (kind) {
    case "ai4j":
      glyph = "◈"
      color = "#9B94F2"
      break
    case "codex":
      glyph = "❂"
      color = "#10A37F"
      break
    case "claude":
      glyph = "✳"
      color = "#D97757"
      break
    case "gemini":
      glyph = "✦"
      color = "#4285F4"
      break
    case "deepseek":
      glyph = "◆"
      color = "#4D6BFE"
      break
    case "opencode":
      glyph = "▣"
      color = theme.text
      break
    case "agy":
      glyph = "▲"
      color = "#4285F4"
      break
    case "devin":
      glyph = "⬡"
      color = "#12B886"
      break
    case "kimi":
      glyph = "☾"
      color = "#60A5FA"
      break
    case "qwen":
      glyph = "❖"
      color = "#7C6CF6"
      break
    case "copilot":
      glyph = "⊕"
      color = "#A78BFA"
      break
    case "cursor":
      glyph = "▸"
      color = theme.text
      break
    case "goose":
      glyph = "✧"
      color = "#F59E0B"
      break
    case "kiro":
      glyph = "◎"
      color = "#993FF5"
      break
    case "cline":
      glyph = "⊞"
      color = "#38BDF8"
      break
    case "a2a":
      glyph = "⇄"
      color = theme.info
      break
    default:
      glyph = "❯"
      color = theme.accent
      break
  }

  return { kind, glyph, color: muted ? theme.textDim : color }
}

export function formatTuiShortVersion(raw?: string | null): string | null {
  if (!raw) return null
  const match = raw.match(/\d+\.\d+(?:\.\d+)?(?:-[\w.-]+)?/)
  if (match) return match[0]
  return null
}
