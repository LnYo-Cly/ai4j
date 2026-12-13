/**
 * Pure CLI argument tokenizer and parser for OpenTUI M2 Control Plane slash commands:
 * `/packages`, `/dispatch`, `/dispatch-review`, `/recover`, and `/peers`.
 */

import type { TuiPackageKind, TuiRecoverMode } from "./centerDispatchTypes.js"

export type CenterM2SlashCommand =
  | { kind: "packages"; action: "all" | "agents" | "squads"; scope?: string }
  | { kind: "packages"; action: "inspect"; packageKind: TuiPackageKind; name: string }
  | { kind: "packages"; action: "usage"; error: string }
  | {
      kind: "dispatch"
      taskId?: string
      agentId?: string
      squadId?: string
      tags?: string[]
      nodeId?: string
      model?: string
      scope?: string
      preview: boolean
      strict?: boolean
      error?: string
    }
  | {
      kind: "dispatch_review"
      taskId?: string
      submissionId?: string
      reviewerAgentId?: string
      strictNode: boolean
      tags?: string[]
      nodeId?: string
      model?: string
      error?: string
    }
  | {
      kind: "recover"
      target?: string
      stale: boolean
      mode?: TuiRecoverMode
      force: boolean
      staleMs?: number
      nodeId?: string
      tags?: string[]
      limit?: number
      reason?: string
      error?: string
    }
  | {
      kind: "peers"
      action: "inbox"
      status?: string
      recipient?: string
      correlationId?: string
      includeExpired?: boolean
      limit?: number
    }
  | {
      kind: "peers"
      action: "send"
      toNode: string
      message: string
      subject?: string
      correlationId?: string
    }
  | {
      kind: "peers"
      action: "reply"
      messageId: string
      message: string
      subject?: string
      correlationId?: string
    }
  | { kind: "peers"; action: "ack"; messageId: string }
  | { kind: "peers"; action: "usage"; error: string }

export function isCenterM2SlashCommand(cmd: { kind: string }): cmd is CenterM2SlashCommand {
  return (
    cmd.kind === "packages" ||
    cmd.kind === "dispatch" ||
    cmd.kind === "dispatch_review" ||
    cmd.kind === "recover" ||
    cmd.kind === "peers"
  )
}

export function tokenizeSlashArgs(raw: string): string[] {
  const tokens: string[] = []
  let current = ""
  let quote: '"' | "'" | null = null
  for (let i = 0; i < raw.length; i++) {
    const ch = raw[i]
    if (quote) {
      if (ch === "\\" && i + 1 < raw.length) current += raw[++i]
      else if (ch === quote) quote = null
      else current += ch
      continue
    }
    if (ch === '"' || ch === "'") {
      quote = ch
      continue
    }
    if (/\s/.test(ch)) {
      if (current.length > 0) {
        tokens.push(current)
        current = ""
      }
      continue
    }
    current += ch
  }
  if (current.length > 0) tokens.push(current)
  return tokens
}

function splitCsv(raw: string | undefined): string[] | undefined {
  if (!raw) return undefined
  const items = raw
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean)
  return items.length > 0 ? items : undefined
}

function readFlags(tokens: string[], booleanFlags: ReadonlySet<string>) {
  const positionals: string[] = []
  const flags = new Map<string, string>()
  const booleans = new Set<string>()
  for (let i = 0; i < tokens.length; i++) {
    const tok = tokens[i]
    if (!tok.startsWith("--")) {
      positionals.push(tok)
      continue
    }
    const eq = tok.indexOf("=")
    if (eq > 2) {
      flags.set(tok.slice(2, eq).toLowerCase(), tok.slice(eq + 1))
      continue
    }
    const key = tok.slice(2).toLowerCase()
    if (booleanFlags.has(key)) {
      booleans.add(key)
    } else if (i + 1 < tokens.length && !tokens[i + 1].startsWith("--")) {
      flags.set(key, tokens[++i])
    } else {
      booleans.add(key)
    }
  }
  return { positionals, flags, booleans }
}

export function parseCenterM2SlashCommand(rawInput: string): CenterM2SlashCommand | null {
  const trimmed = rawInput.trim()
  if (!trimmed.startsWith("/")) return null
  const tokens = tokenizeSlashArgs(trimmed)
  if (tokens.length === 0) return null
  const head = tokens[0].toLowerCase()
  const rest = tokens.slice(1)

  if (head === "/packages" || head === "/package") {
    const { positionals, flags } = readFlags(rest, new Set())
    const sub = (positionals[0] || "all").toLowerCase()
    const scope = flags.get("scope")
    if (sub === "all" || sub === "list") return { kind: "packages", action: "all", scope }
    if (sub === "agents" || sub === "agent") return { kind: "packages", action: "agents", scope }
    if (sub === "squads" || sub === "squad") return { kind: "packages", action: "squads", scope }
    if (sub === "inspect") {
      const kindArg = (positionals[1] || "").toLowerCase()
      const name = positionals[2]
      if ((kindArg === "agent" || kindArg === "squad") && name) {
        return { kind: "packages", action: "inspect", packageKind: kindArg, name }
      }
      return { kind: "packages", action: "usage", error: "Usage: /packages inspect <agent|squad> <name>" }
    }
    return { kind: "packages", action: "usage", error: "Usage: /packages [agents|squads|inspect <agent|squad> <name>]" }
  }

  if (head === "/dispatch") {
    const { positionals, flags, booleans } = readFlags(rest, new Set(["preview", "strict"]))
    const preview = booleans.has("preview")
    const taskId = positionals[0]
    if (!preview && !taskId) {
      return {
        kind: "dispatch",
        preview: false,
        error: "Usage: /dispatch <taskId> [--agent <id>] [--squad <id>] [--tags a,b] [--node <id>] [--model <m>] [--preview]",
      }
    }
    return {
      kind: "dispatch",
      taskId,
      agentId: flags.get("agent"),
      squadId: flags.get("squad"),
      tags: splitCsv(flags.get("tags")),
      nodeId: flags.get("node"),
      model: flags.get("model"),
      scope: flags.get("scope"),
      preview,
      strict: booleans.has("strict"),
    }
  }

  if (head === "/dispatch-review") {
    const { positionals, flags, booleans } = readFlags(rest, new Set(["strict-node"]))
    const taskId = positionals[0]
    if (!taskId) {
      return {
        kind: "dispatch_review",
        strictNode: false,
        error: "Usage: /dispatch-review <taskId> [--submission <id>] [--reviewer <agentId>] [--strict-node]",
      }
    }
    return {
      kind: "dispatch_review",
      taskId,
      submissionId: flags.get("submission"),
      reviewerAgentId: flags.get("reviewer"),
      strictNode: booleans.has("strict-node"),
      tags: splitCsv(flags.get("tags")),
      nodeId: flags.get("node"),
      model: flags.get("model"),
    }
  }

  if (head === "/recover") {
    const { positionals, flags, booleans } = readFlags(rest, new Set(["force"]))
    const target = positionals[0]
    if (!target) {
      return {
        kind: "recover",
        stale: false,
        force: false,
        error: "Usage: /recover <executionId|stale> [--mode REQUEUE|REASSIGN|MARK_UNKNOWN] [--force] [--stale-ms <ms>] [--reason <text>]",
      }
    }
    const rawMode = flags.get("mode")?.toUpperCase()
    if (rawMode && rawMode !== "REQUEUE" && rawMode !== "REASSIGN" && rawMode !== "MARK_UNKNOWN") {
      return {
        kind: "recover",
        target,
        stale: target.toLowerCase() === "stale",
        force: booleans.has("force"),
        error: `Invalid recover mode "${rawMode}". Expected REQUEUE, REASSIGN, or MARK_UNKNOWN.`,
      }
    }
    const staleMsRaw = flags.get("stale-ms")
    let staleMs: number | undefined
    if (staleMsRaw !== undefined) {
      const parsed = Number(staleMsRaw)
      if (!Number.isFinite(parsed) || parsed <= 0) {
        return {
          kind: "recover",
          target,
          stale: target.toLowerCase() === "stale",
          force: booleans.has("force"),
          error: `Invalid --stale-ms "${staleMsRaw}": must be a positive number of milliseconds.`,
        }
      }
      staleMs = Math.round(parsed)
    }
    const limitRaw = flags.get("limit")
    const parsedLimit = limitRaw !== undefined ? Number(limitRaw) : undefined
    return {
      kind: "recover",
      target,
      stale: target.toLowerCase() === "stale",
      mode: rawMode as TuiRecoverMode | undefined,
      force: booleans.has("force"),
      staleMs,
      nodeId: flags.get("node"),
      tags: splitCsv(flags.get("tags")),
      limit: parsedLimit && Number.isFinite(parsedLimit) && parsedLimit > 0 ? Math.round(parsedLimit) : undefined,
      reason: flags.get("reason"),
    }
  }

  if (head === "/peers" || head === "/peer") {
    const sub = (rest[0] || "inbox").toLowerCase()
    const subTokens = rest.length > 0 && !rest[0].startsWith("--") ? rest.slice(1) : rest
    if (sub === "inbox" || rest.length === 0 || rest[0].startsWith("--")) {
      const { flags, booleans } = readFlags(subTokens, new Set(["include-expired"]))
      const limitRaw = flags.get("limit")
      const limit = limitRaw && Number.isFinite(Number(limitRaw)) ? Math.round(Number(limitRaw)) : undefined
      return {
        kind: "peers",
        action: "inbox",
        status: flags.get("status")?.toUpperCase(),
        recipient: flags.get("recipient"),
        correlationId: flags.get("corr") ?? flags.get("correlation"),
        includeExpired: booleans.has("include-expired") ? true : undefined,
        limit,
      }
    }
    if (sub === "send") {
      const { positionals, flags } = readFlags(subTokens, new Set())
      const toNode = positionals[0]
      const message = positionals.slice(1).join(" ").trim()
      if (!toNode || !message) {
        return { kind: "peers", action: "usage", error: "Usage: /peers send <toNode> <message> [--subject <s>] [--corr <id>]" }
      }
      return {
        kind: "peers",
        action: "send",
        toNode,
        message,
        subject: flags.get("subject") ?? flags.get("topic"),
        correlationId: flags.get("corr") ?? flags.get("correlation"),
      }
    }
    if (sub === "reply") {
      const { positionals, flags } = readFlags(subTokens, new Set())
      const messageId = positionals[0]
      const message = positionals.slice(1).join(" ").trim()
      if (!messageId || !message) {
        return { kind: "peers", action: "usage", error: "Usage: /peers reply <msgId> <message> [--subject <s>] [--corr <id>]" }
      }
      return {
        kind: "peers",
        action: "reply",
        messageId,
        message,
        subject: flags.get("subject") ?? flags.get("topic"),
        correlationId: flags.get("corr") ?? flags.get("correlation"),
      }
    }
    if (sub === "ack") {
      const messageId = subTokens[0]
      if (!messageId) return { kind: "peers", action: "usage", error: "Usage: /peers ack <msgId>" }
      return { kind: "peers", action: "ack", messageId }
    }
    return {
      kind: "peers",
      action: "usage",
      error: "Usage: /peers [inbox [--status PENDING|REPLIED|ACKNOWLEDGED] | send <toNode> <message> [--subject <s>] [--corr <id>] | reply <msgId> <message> | ack <msgId>]",
    }
  }

  return null
}
