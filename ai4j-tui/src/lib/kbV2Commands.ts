import type { KnowledgeDatasetView, KnowledgeSessionMount } from "../client/knowledgeClient.js"
import type { ChatTurn } from "../data/demoSession.js"
import { copyTextToClipboard, type CopyClipboardResult } from "../utils/clipboard.js"
import { isDatasetReadOnly, resolveDatasetByRef } from "./kbFormat.js"
import {
  pairDistillExchanges,
  type DistillConversationTurn,
  type DistillPreviewResponse,
  type KnowledgeV2ApiClient,
  type McpConfigPayload,
  type TuneMode,
} from "./kbV2Client.js"

export type McpCopyTarget =
  | "http"
  | "stdio"
  | "claude"
  | "claude-stdio"
  | "codex"
  | "codex-stdio"
  | "cursor"

export type ParsedKbV2Command =
  | { kind: "tune"; datasetRef?: string; mode: TuneMode; useLlmJudge: boolean; generateQa: boolean; yes?: boolean }
  | { kind: "distill"; lastNTurns?: number; datasetRef?: string }
  | { kind: "mcp"; copyTarget?: McpCopyTarget }
  | { kind: "error"; message: string }

export interface KbV2CommandExtras {
  v2Client: KnowledgeV2ApiClient
  turns?: ChatTurn[]
  onCopyClipboard?: (text: string) => Promise<CopyClipboardResult>
}

export interface KbV2CommandPayload {
  openTune?: {
    dataset: KnowledgeDatasetView
    mode: TuneMode
    useLlmJudge: boolean
    generateQa: boolean
    yes?: boolean
  }
  openDistill?: {
    dataset: KnowledgeDatasetView
    preview: DistillPreviewResponse
  }
  openMcp?: {
    config: McpConfigPayload
  }
  mcpConfig?: McpConfigPayload
  copiedTarget?: McpCopyTarget
  copiedText?: string
}

export interface KbV2CommandContext {
  v2Client: KnowledgeV2ApiClient
  workspacePath: string
  sessionId?: string | null
  datasets: KnowledgeDatasetView[]
  mount: KnowledgeSessionMount
  turns?: ChatTurn[]
  onCopyClipboard?: (text: string) => Promise<CopyClipboardResult>
}

export interface KbV2CommandResult {
  ok: boolean
  message: string
  datasets?: KnowledgeDatasetView[]
  lines?: string[]
  v2?: KbV2CommandPayload
}

const VALID_MCP_TARGETS = new Map<string, McpCopyTarget>([
  ["http", "http"],
  ["stdio", "stdio"],
  ["claude", "claude"],
  ["claude-http", "claude"],
  ["claude-code", "claude"],
  ["claudecode", "claude"],
  ["claude-stdio", "claude-stdio"],
  ["claudestdio", "claude-stdio"],
  ["codex", "codex"],
  ["codex-http", "codex"],
  ["codex-stdio", "codex-stdio"],
  ["codexstdio", "codex-stdio"],
  ["cursor", "cursor"],
  ["cursor-http", "cursor"],
  ["cursor-stdio", "stdio"],
])

export function parseKbV2Subcommand(sub: string, args: string[]): ParsedKbV2Command | null {
  if (sub === "tune") {
    let datasetRef: string | undefined
    let mode: TuneMode = "FAST_RETRIEVAL"
    let useLlmJudge = false
    let generateQa = false
    let yes = false

    for (let i = 0; i < args.length; i++) {
      const tok = args[i]
      if (tok === "--deep") {
        mode = "DEEP_PIPELINE"
      } else if (tok === "--fast") {
        mode = "FAST_RETRIEVAL"
      } else if (tok === "--judge" || tok === "--llm-judge") {
        useLlmJudge = true
      } else if (tok === "--generate-qa" || tok === "--gen-qa") {
        generateQa = true
      } else if (tok === "--yes" || tok === "-y") {
        yes = true
      } else if (tok === "--dataset" || tok === "-d") {
        const val = args[++i]
        if (!val) return { kind: "error", message: "Missing value for --dataset" }
        datasetRef = val
      } else if (tok.startsWith("--dataset=")) {
        const val = tok.slice("--dataset=".length).trim()
        if (!val) return { kind: "error", message: "Missing value for --dataset" }
        datasetRef = val
      } else if (tok.startsWith("-")) {
        return {
          kind: "error",
          message: `Unknown option for /kb tune: ${tok}. Usage: /kb tune [dataset] [--deep] [--judge] [--generate-qa] [--yes]`,
        }
      } else if (!datasetRef) {
        datasetRef = tok
      } else {
        datasetRef = `${datasetRef} ${tok}`
      }
    }
    return yes
      ? { kind: "tune", datasetRef, mode, useLlmJudge, generateQa, yes: true }
      : { kind: "tune", datasetRef, mode, useLlmJudge, generateQa }
  }

  if (sub === "distill") {
    let lastNTurns: number | undefined
    let datasetRef: string | undefined

    for (let i = 0; i < args.length; i++) {
      const tok = args[i]
      if (tok === "--last" || tok === "-n") {
        const raw = args[++i]
        const n = Number(raw)
        if (!raw || !Number.isFinite(n) || n <= 0) {
          return { kind: "error", message: "Invalid --last value (must be a positive integer)" }
        }
        lastNTurns = Math.floor(n)
      } else if (tok.startsWith("--last=")) {
        const raw = tok.slice("--last=".length)
        const n = Number(raw)
        if (!raw || !Number.isFinite(n) || n <= 0) {
          return { kind: "error", message: "Invalid --last value (must be a positive integer)" }
        }
        lastNTurns = Math.floor(n)
      } else if (tok === "--dataset" || tok === "-d") {
        const val = args[++i]
        if (!val) return { kind: "error", message: "Missing value for --dataset" }
        datasetRef = val
      } else if (tok.startsWith("--dataset=")) {
        const val = tok.slice("--dataset=".length).trim()
        if (!val) return { kind: "error", message: "Missing value for --dataset" }
        datasetRef = val
      } else if (tok.startsWith("-")) {
        return {
          kind: "error",
          message: `Unknown option for /kb distill: ${tok}. Usage: /kb distill [--last N] [--dataset <id>]`,
        }
      } else if (!datasetRef) {
        datasetRef = tok
      } else {
        datasetRef = `${datasetRef} ${tok}`
      }
    }
    return { kind: "distill", lastNTurns, datasetRef }
  }

  if (sub === "mcp") {
    let copyTarget: McpCopyTarget | undefined
    for (let i = 0; i < args.length; i++) {
      const tok = args[i]
      if (tok === "--copy" || tok === "-c") {
        const raw = args[++i]
        if (!raw) {
          return {
            kind: "error",
            message: "Missing target for --copy. Allowed: claude, claude-stdio, codex, codex-stdio, cursor, http, stdio",
          }
        }
        const norm = VALID_MCP_TARGETS.get(raw.trim().toLowerCase())
        if (!norm) {
          return {
            kind: "error",
            message: `Invalid --copy target "${raw}". Allowed: claude, claude-stdio, codex, codex-stdio, cursor, http, stdio`,
          }
        }
        copyTarget = norm
      } else if (tok.startsWith("--copy=")) {
        const raw = tok.slice("--copy=".length)
        const norm = VALID_MCP_TARGETS.get(raw.trim().toLowerCase())
        if (!norm) {
          return {
            kind: "error",
            message: `Invalid --copy target "${raw}". Allowed: claude, claude-stdio, codex, codex-stdio, cursor, http, stdio`,
          }
        }
        copyTarget = norm
      } else {
        return {
          kind: "error",
          message: `Unknown argument for /kb mcp: ${tok}. Usage: /kb mcp [--copy claude|claude-stdio|codex|codex-stdio|cursor|http|stdio]`,
        }
      }
    }
    return { kind: "mcp", copyTarget }
  }

  return null
}

export function extractConversationTurnsForDistill(
  turns: ReadonlyArray<ChatTurn>,
  lastNTurns?: number,
): DistillConversationTurn[] {
  const normalized: DistillConversationTurn[] = []
  for (const t of turns) {
    if (!t || (t.role !== "user" && t.role !== "assistant")) continue
    const text = typeof t.text === "string" ? t.text.trim() : ""
    if (!text) continue
    normalized.push({ role: t.role, content: text, timestamp: t.timestamp })
  }
  const exchanges = pairDistillExchanges(normalized, lastNTurns)
  if (exchanges.length === 0) return []
  const flattened: DistillConversationTurn[] = []
  for (const ex of exchanges) {
    flattened.push(ex.user, ...ex.assistants)
  }
  return flattened
}

export function extractMcpCopyPayload(
  cfg: McpConfigPayload,
  target: McpCopyTarget,
): { target: McpCopyTarget; label: string; text: string } {
  const httpJson = JSON.stringify(
    cfg.clients?.cursor?.http?.config ?? cfg.clients?.claudeCode?.http?.config ?? {},
    null,
    2,
  )
  const stdioJson = JSON.stringify(
    cfg.clients?.cursor?.stdio?.config ?? cfg.clients?.claudeCode?.stdio?.config ?? {},
    null,
    2,
  )
  if (target === "claude") {
    return {
      target,
      label: "Claude Code (HTTP CLI)",
      text: cfg.clients?.claudeCode?.http?.cliCommand || httpJson,
    }
  }
  if (target === "claude-stdio") {
    return {
      target,
      label: "Claude Code (Stdio CLI)",
      text: cfg.clients?.claudeCode?.stdio?.cliCommand || stdioJson,
    }
  }
  if (target === "codex") {
    return {
      target,
      label: "Codex (HTTP TOML)",
      text: cfg.clients?.codex?.http?.toml || httpJson,
    }
  }
  if (target === "codex-stdio") {
    return {
      target,
      label: "Codex (Stdio TOML)",
      text: cfg.clients?.codex?.stdio?.toml || stdioJson,
    }
  }
  if (target === "cursor") {
    return {
      target,
      label: "Cursor (HTTP mcpServers JSON)",
      text: httpJson,
    }
  }
  if (target === "stdio") {
    return {
      target,
      label: "Stdio Bridge (mcpServers JSON)",
      text: stdioJson,
    }
  }
  return {
    target: "http",
    label: "Streamable HTTP (mcpServers JSON)",
    text: httpJson,
  }
}

export function formatMcpSummaryLines(cfg: McpConfigPayload): string[] {
  const toolNames = (cfg.tools ?? []).map((t) => t.name)
  const lines: string[] = [
    `MCP Server: ${cfg.serverName} v${cfg.serverVersion} (read-only · protocol ${cfg.protocolVersion})`,
    `HTTP Endpoint: ${cfg.endpointUrl}`,
    `Auth: ${cfg.authRequired ? `${cfg.tokenHeader} / $${cfg.tokenEnvVar}` : "optional"}`,
    `Stdio Bridge: ${cfg.stdioCommand} ${(cfg.stdioArgs ?? []).join(" ")}`,
    `Read-Only Tools (${toolNames.length}): ${toolNames.join(", ")}`,
    `Copy templates: /kb mcp --copy claude | claude-stdio | codex | codex-stdio | cursor | stdio`,
  ]
  return lines
}

function resolveWritableLocalDataset(
  datasets: KnowledgeDatasetView[],
  mountedIds: string[],
  datasetRef: string | undefined,
  actionLabel: string,
): { ok: true; dataset: KnowledgeDatasetView } | { ok: false; message: string } {
  if (datasetRef) {
    const found = resolveDatasetByRef(datasets, datasetRef)
    if (!found) {
      const available = datasets.map((d) => d.id).slice(0, 5).join(", ")
      return {
        ok: false,
        message: `Knowledge dataset not found: "${datasetRef}"${available ? ` (available: ${available})` : ""}`,
      }
    }
    if (found.scope === "REMOTE" || isDatasetReadOnly(found)) {
      return {
        ok: false,
        message: `${actionLabel} is not supported for REMOTE read-only dataset "${found.name}" (${found.id}).`,
      }
    }
    return { ok: true, dataset: found }
  }

  const mounted = mountedIds
    .map((id) => datasets.find((d) => d.id === id))
    .filter((d): d is KnowledgeDatasetView => Boolean(d))
  if (mounted.length > 0) {
    const writableMounted = mounted.find((d) => d.scope !== "REMOTE" && !isDatasetReadOnly(d))
    if (!writableMounted) {
      return {
        ok: false,
        message: `${actionLabel} is blocked: mounted dataset "${mounted[0].name}" is REMOTE read-only. Specify a local dataset instead.`,
      }
    }
    return { ok: true, dataset: writableMounted }
  }

  const firstLocal = datasets.find((d) => d.scope !== "REMOTE" && !isDatasetReadOnly(d))
  if (firstLocal) {
    return { ok: true, dataset: firstLocal }
  }
  if (datasets.length > 0 && datasets.every((d) => d.scope === "REMOTE" || isDatasetReadOnly(d))) {
    return {
      ok: false,
      message: `${actionLabel} is not supported for REMOTE read-only datasets. Create a local dataset with /kb add <path> first.`,
    }
  }
  return {
    ok: false,
    message: `No local knowledge dataset found for ${actionLabel}. Create one with /kb add <path> first.`,
  }
}

export async function executeKbV2Command(
  parsed: ParsedKbV2Command,
  ctx: KbV2CommandContext,
): Promise<KbV2CommandResult> {
  if (parsed.kind === "error") {
    return { ok: false, message: parsed.message }
  }

  if (parsed.kind === "tune") {
    const resolved = resolveWritableLocalDataset(
      ctx.datasets,
      ctx.mount.mountedDatasetIds,
      parsed.datasetRef,
      "Auto-tune",
    )
    if (!resolved.ok) return resolved
    const modeLabel = parsed.mode === "DEEP_PIPELINE" ? "DEEP_PIPELINE" : "FAST_RETRIEVAL"
    return {
      ok: true,
      message: `Opening AI Auto-Tune (${modeLabel}) for "${resolved.dataset.name}"`,
      datasets: ctx.datasets,
      v2: {
        openTune: {
          dataset: resolved.dataset,
          mode: parsed.mode,
          useLlmJudge: parsed.useLlmJudge,
          generateQa: parsed.generateQa,
          ...(parsed.yes ? { yes: true } : {}),
        },
      },
    }
  }

  if (parsed.kind === "distill") {
    const resolved = resolveWritableLocalDataset(
      ctx.datasets,
      ctx.mount.mountedDatasetIds,
      parsed.datasetRef,
      "Knowledge distillation",
    )
    if (!resolved.ok) return resolved

    const conversationTurns = extractConversationTurnsForDistill(ctx.turns ?? [], parsed.lastNTurns)
    if (conversationTurns.length === 0) {
      return {
        ok: false,
        message: "No conversation Q&A turns in current session to distill. Ask a question first, then run /kb distill.",
      }
    }

    const preview = await ctx.v2Client.previewDistill({
      sessionId: ctx.sessionId,
      datasetId: resolved.dataset.id,
      lastNTurns: parsed.lastNTurns,
      turns: conversationTurns,
    })
    if (!preview.candidates || preview.candidates.length === 0) {
      return {
        ok: false,
        message: `No knowledge candidates extracted from the last ${preview.analyzedTurnCount || 1} exchange(s).`,
      }
    }
    return {
      ok: true,
      message: `Distilled ${preview.candidates.length} candidate(s) for "${resolved.dataset.name}" — review & confirm in modal`,
      datasets: ctx.datasets,
      v2: {
        openDistill: {
          dataset: resolved.dataset,
          preview,
        },
      },
    }
  }

  // parsed.kind === "mcp"
  const cfg = await ctx.v2Client.getMcpConfig({ sessionId: ctx.sessionId })
  const lines = formatMcpSummaryLines(cfg)
  if (parsed.copyTarget) {
    const payload = extractMcpCopyPayload(cfg, parsed.copyTarget)
    const copyFn = ctx.onCopyClipboard ?? ((text: string) => copyTextToClipboard(text))
    const copyRes = await copyFn(payload.text)
    if (!copyRes.ok) {
      return {
        ok: false,
        message: `Clipboard copy failed for ${payload.label}: ${copyRes.error ?? "unavailable"}`,
        lines,
        v2: { mcpConfig: cfg, copiedTarget: parsed.copyTarget, copiedText: payload.text },
      }
    }
    return {
      ok: true,
      message: `Copied MCP ${payload.label} config (${copyRes.chars} chars) · ${cfg.endpointUrl}`,
      lines,
      v2: { mcpConfig: cfg, copiedTarget: parsed.copyTarget, copiedText: payload.text },
    }
  }

  const toolList = (cfg.tools ?? []).map((t) => t.name).join(", ")
  return {
    ok: true,
    message: `Knowledge MCP (read-only): ${cfg.endpointUrl} · tools: ${toolList}`,
    lines,
    v2: {
      mcpConfig: cfg,
      openMcp: { config: cfg },
    },
  }
}
