import { isIsolatedAccount, type AgentPlatformGroup } from "@/lib/acpCatalogModel"
import type { RuntimeInstanceItem } from "@/runtimeTypes"

export type AcpErrorKind = "auth" | "model" | "timeout" | "generic"

export interface AcpProbeDiagnosis {
  kind: AcpErrorKind
  isIsolated: boolean
  loginCommand: string | null
  rawMessage: string
}

const CLI_LOGIN_COMMANDS: Record<string, string> = {
  opencode: "opencode auth login",
  codex: "codex login",
  claude: "claude login",
  gemini: "gemini",
  kimi: "kimi login",
  qwen: "qwen",
  goose: "goose configure",
}

const AUTH_PATTERN = /authentication required|provider authentication|unauthorized|not logged in|login required|invalid[_\s-]*api[_\s-]*key|missing[_\s-]*api[_\s-]*key|\b401\b|\b403\b|credential/i
const MODEL_PATTERN = /model.*not found|unknown model|unsupported model|model.*unavailable|invalid model|\b404\b/i
const TIMEOUT_PATTERN = /timed out|timeout|closed stdout|broken pipe|not found in path/i

function resolveLoginCommand(platform: Pick<AgentPlatformGroup, "kind" | "cliCommand" | "defaultCommand"> | null, inst: Pick<RuntimeInstanceItem, "clientKind" | "command">): string | null {
  const candidates = [
    inst.clientKind,
    platform?.kind,
    platform?.cliCommand,
    platform?.defaultCommand,
    inst.command,
  ]
  for (const raw of candidates) {
    const clean = (raw || "").trim().toLowerCase()
    if (!clean) continue
    const base = (clean.split(/[\\/]/).pop() || "").replace(/\.(exe|cmd|bat|ps1|com)$/i, "").replace(/-acp$|-agent-acp$/, "")
    if (CLI_LOGIN_COMMANDS[base]) return CLI_LOGIN_COMMANDS[base]
  }
  return null
}

export function diagnoseAcpProbeError(
  probeMessage: string | null | undefined,
  platform: Pick<AgentPlatformGroup, "kind" | "cliCommand" | "defaultCommand"> | null,
  inst: Pick<RuntimeInstanceItem, "isolationMode" | "clientKind" | "command">,
): AcpProbeDiagnosis | null {
  const raw = (probeMessage || "").trim()
  if (!raw) return null
  const isolated = isIsolatedAccount(inst)
  let kind: AcpErrorKind = "generic"
  if (AUTH_PATTERN.test(raw)) kind = "auth"
  else if (MODEL_PATTERN.test(raw)) kind = "model"
  else if (TIMEOUT_PATTERN.test(raw)) kind = "timeout"

  return {
    kind,
    isIsolated: isolated,
    loginCommand: kind === "auth" && !isolated ? resolveLoginCommand(platform, inst) : null,
    rawMessage: raw,
  }
}
