import {
  DECISIONS_VENDORS,
  PROPOSAL_GATE_MODES,
  resolveDecisionsClient,
  type DecisionsApiClient,
  type DecisionsPointsResponse,
  type DecisionsProviderListResponse,
  type DecisionsSettingsView,
  type DecisionsVendorCode,
  type ProbeDecisionsProviderResponse,
  type ProposalGateModeCode,
} from "./decisionsClient.js"

export { resolveDecisionsClient, type DecisionsApiClient }

export type DecisionsToastLevel = "info" | "success" | "warning" | "error"

export type DecisionsSlashCommand =
  | { kind: "provider"; action: "list" }
  | { kind: "provider"; action: "help" }
  | { kind: "provider"; action: "probe" | "default" | "enable" | "disable" | "delete"; providerId: string }
  | { kind: "provider"; action: "add"; vendor: DecisionsVendorCode; providerId: string; model: string; baseUrl?: string; credentialRef?: string }
  | { kind: "gate"; action: "status" }
  | { kind: "gate"; action: "help" }
  | { kind: "gate"; action: "mode"; mode: ProposalGateModeCode }
  | { kind: "gate"; action: "confidence"; minConfidence: number }
  | { kind: "gate"; action: "provider"; providerId: string | null }
  | { kind: "gate"; action: "point"; enable: boolean; pointId: string }
  | { kind: "error"; command: "provider" | "gate"; message: string; usage: string }

export interface DecisionsCommandResult {
  ok: boolean
  level: DecisionsToastLevel
  text: string
  mutated?: boolean
}

const RAW_SECRET_PATTERNS = [
  /\bsk-(?:proj-|ant-|or-v1-)?[A-Za-z0-9_-]{12,}\b/g,
  /\bAIza[0-9A-Za-z_-]{16,}\b/g,
  /\bpplx-[A-Za-z0-9_-]{12,}\b/g,
  /\b(?:ghp|gho|ghu|ghs)_[A-Za-z0-9]{16,}\b/g,
  /\bxox[baprs]-[A-Za-z0-9-]{12,}\b/g,
]
const FORBIDDEN_SECRET_FLAG_RE = /^(?:--?(?:api[-_]?key|key|k|secret|token)(?:=.*)?|(?:api[-_]?key|secret|token)=.+)$/i
const ENV_REF_RE = /^env:([A-Za-z_][A-Za-z0-9_]*)$/
const CRED_V1_REF_RE = /^credential:v1:([A-Za-z0-9._-]+)$/
const FINITE_NUMBER_RE = /^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/
const PLAINTEXT_KEY_GUIDANCE =
  "Refused raw plaintext API key on the command line. Set an environment variable and pass env:<VAR> (e.g. env:OPENAI_API_KEY) or use a stored credential:v1:<id> reference."

export function normalizeDecisionsVendor(raw: string | null | undefined): DecisionsVendorCode | null {
  const norm = (raw ?? "").trim().toLowerCase().replace(/_/g, "-")
  return (DECISIONS_VENDORS as readonly string[]).includes(norm) ? (norm as DecisionsVendorCode) : null
}

export function normalizeProposalGateMode(raw: string | null | undefined): ProposalGateModeCode | null {
  const norm = (raw ?? "").trim().toLowerCase().replace(/_/g, "-")
  return (PROPOSAL_GATE_MODES as readonly string[]).includes(norm) ? (norm as ProposalGateModeCode) : null
}

export function nextProposalGateMode(current: string | null | undefined): ProposalGateModeCode {
  const norm = normalizeProposalGateMode(current) ?? "off"
  return PROPOSAL_GATE_MODES[(PROPOSAL_GATE_MODES.indexOf(norm) + 1) % PROPOSAL_GATE_MODES.length]
}

export function redactSecretTokens(text: string): string {
  let out = text
  for (const re of RAW_SECRET_PATTERNS) out = out.replace(re, "****")
  return out
}

function looksLikeRawSecretToken(token: string): boolean {
  const trimmed = token.trim()
  if (!trimmed) return false
  if (FORBIDDEN_SECRET_FLAG_RE.test(trimmed) || /^bearer\s+/i.test(trimmed)) return true
  return RAW_SECRET_PATTERNS.some((re) => {
    re.lastIndex = 0
    return re.test(trimmed)
  })
}

function isValidHttpUrl(raw: string): boolean {
  if (!/^https?:\/\//i.test(raw)) return false
  try {
    const parsed = new URL(raw)
    return (parsed.protocol === "http:" || parsed.protocol === "https:") && Boolean(parsed.hostname)
  } catch {
    return false
  }
}

function parseCredentialRefArg(raw: string): { ok: true; ref: string } | { ok: false; error: string } {
  const trimmed = raw.trim()
  if (looksLikeRawSecretToken(trimmed)) return { ok: false, error: PLAINTEXT_KEY_GUIDANCE }
  if (ENV_REF_RE.test(trimmed) || CRED_V1_REF_RE.test(trimmed)) return { ok: true, ref: trimmed }
  if (trimmed.startsWith("env:")) {
    return { ok: false, error: "Invalid env credential reference. Expected env:<VAR_NAME> (letters, digits, underscore)." }
  }
  if (trimmed.startsWith("credential:")) {
    return { ok: false, error: "Invalid stored credential reference. Expected credential:v1:<id>." }
  }
  return { ok: false, error: PLAINTEXT_KEY_GUIDANCE }
}

export function formatDecisionsProviderHelp(): string {
  return [
    "Decisions Provider Commands (/decisions-provider):",
    "  /decisions-provider [list]                                  List configured providers & probe status",
    "  /decisions-provider add <vendor> <id> <model> [baseUrl] [credentialRef]",
    `      Vendors: ${DECISIONS_VENDORS.join(", ")}`,
    "      Credentials: use env:<VAR> or credential:v1:<id> (raw plaintext API keys are rejected)",
    "  /decisions-provider probe <id>                              Run live connectivity probe",
    "  /decisions-provider default <id>                            Set default Decisions provider",
    "  /decisions-provider enable <id> | disable <id>              Enable or disable a provider",
    "  /decisions-provider delete <id>                             Delete a registered provider",
  ].join("\n")
}

export function formatDecisionsGateHelp(): string {
  return [
    "Decisions Gate Commands (/decisions-gate):",
    "  /decisions-gate [status]                                    Show gate policy & advisory decision points",
    "  /decisions-gate mode <off|secondary-guard|auto-promote>     Set proposal confidence gate mode",
    "  /decisions-gate confidence <0.5..1.0>                       Set minimum confidence threshold",
    "  /decisions-gate provider <id|none>                          Set gate provider override or reset to default",
    "  /decisions-gate point enable <pointId> | disable <pointId>  Enable or disable an advisory decision point",
  ].join("\n")
}

const providerError = (message: string): DecisionsSlashCommand => ({ kind: "error", command: "provider", message, usage: formatDecisionsProviderHelp() })
const gateError = (message: string): DecisionsSlashCommand => ({ kind: "error", command: "gate", message, usage: formatDecisionsGateHelp() })

function parseProviderAdd(args: string[]): DecisionsSlashCommand {
  if (args.some(looksLikeRawSecretToken)) return providerError(PLAINTEXT_KEY_GUIDANCE)
  if (args.length < 3) return providerError("Missing required arguments. Usage: /decisions-provider add <vendor> <id> <model> [baseUrl] [credentialRef]")
  if (args.length > 5) return providerError("Too many arguments. Usage: /decisions-provider add <vendor> <id> <model> [baseUrl] [credentialRef]")
  const [rawVendor, providerId, model, arg4, arg5] = args
  const vendor = normalizeDecisionsVendor(rawVendor)
  if (!vendor) return providerError(`Unsupported vendor '${rawVendor}'. Valid vendors: ${DECISIONS_VENDORS.join(", ")}`)

  let baseUrl: string | undefined
  let credentialRef: string | undefined
  if (arg4 !== undefined && arg5 === undefined) {
    if (arg4.startsWith("env:") || arg4.startsWith("credential:")) {
      const parsed = parseCredentialRefArg(arg4)
      if (!parsed.ok) return providerError(parsed.error)
      credentialRef = parsed.ref
    } else if (/^https?:\/\//i.test(arg4)) {
      if (!isValidHttpUrl(arg4)) return providerError(`Invalid baseUrl '${arg4}'. Expected a valid http(s):// URL.`)
      baseUrl = arg4
    } else {
      return providerError("Invalid 4th argument: expected an http(s):// baseUrl or env:<VAR> / credential:v1:<id>. Never pass raw plaintext API keys on the command line.")
    }
  } else if (arg4 !== undefined && arg5 !== undefined) {
    if (!isValidHttpUrl(arg4)) return providerError(`Invalid baseUrl '${arg4}'. Expected an http(s):// URL before [credentialRef].`)
    baseUrl = arg4
    const parsed = parseCredentialRefArg(arg5)
    if (!parsed.ok) return providerError(parsed.error)
    credentialRef = parsed.ref
  }
  if (vendor === "decisions-http" && !baseUrl) {
    return providerError("Vendor 'decisions-http' requires an explicit http(s):// baseUrl.")
  }
  return { kind: "provider", action: "add", vendor, providerId, model, baseUrl, credentialRef }
}

export function parseDecisionsSlashCommand(rawInput: string): DecisionsSlashCommand | null {
  const trimmed = rawInput.trim()
  if (!trimmed.startsWith("/")) return null
  const parts = trimmed.split(/\s+/)
  const head = parts[0].toLowerCase()
  const rest = parts.slice(1)

  if (head === "/decisions-provider") {
    const sub = (rest[0] ?? "list").toLowerCase()
    if (sub === "list") return rest.length <= 1 ? { kind: "provider", action: "list" } : providerError("Usage: /decisions-provider [list]")
    if (sub === "help" || sub === "--help" || sub === "-h") return { kind: "provider", action: "help" }
    if (sub === "add") return parseProviderAdd(rest.slice(1))
    if (sub === "probe" || sub === "default" || sub === "enable" || sub === "disable" || sub === "delete") {
      if (rest.slice(1).some(looksLikeRawSecretToken)) return providerError(PLAINTEXT_KEY_GUIDANCE)
      const providerId = rest[1]?.trim()
      return providerId && rest.length === 2 ? { kind: "provider", action: sub, providerId } : providerError(`Usage: /decisions-provider ${sub} <id>`)
    }
    if (rest.some(looksLikeRawSecretToken)) return providerError(PLAINTEXT_KEY_GUIDANCE)
    return providerError(`Unknown /decisions-provider subcommand '${rest[0]}'.`)
  }

  if (head === "/decisions-gate") {
    const sub = (rest[0] ?? "status").toLowerCase()
    if (sub === "status") return rest.length <= 1 ? { kind: "gate", action: "status" } : gateError("Usage: /decisions-gate [status]")
    if (sub === "help" || sub === "--help" || sub === "-h") return { kind: "gate", action: "help" }
    if (sub === "mode") {
      const mode = normalizeProposalGateMode(rest[1])
      return mode && rest.length === 2
        ? { kind: "gate", action: "mode", mode }
        : gateError(`Invalid gate mode${rest[1] ? ` '${rest[1]}'` : ""}. Expected one of: ${PROPOSAL_GATE_MODES.join(" | ")}`)
    }
    if (sub === "confidence") {
      const raw = rest[1]?.trim() ?? ""
      const val = FINITE_NUMBER_RE.test(raw) ? Number(raw) : Number.NaN
      return rest.length === 2 && Number.isFinite(val) && val >= 0.5 && val <= 1.0
        ? { kind: "gate", action: "confidence", minConfidence: val }
        : gateError(`Invalid confidence '${raw || "(missing)"}'. Expected a finite number within [0.5, 1.0].`)
    }
    if (sub === "provider") {
      const id = rest[1]?.trim()
      return id && rest.length === 2
        ? { kind: "gate", action: "provider", providerId: id.toLowerCase() === "none" ? null : id }
        : gateError("Usage: /decisions-gate provider <id|none>")
    }
    if (sub === "point") {
      const act = rest[1]?.toLowerCase()
      const pointId = rest[2]?.trim()
      return (act === "enable" || act === "disable") && pointId && rest.length === 3
        ? { kind: "gate", action: "point", enable: act === "enable", pointId }
        : gateError("Usage: /decisions-gate point enable <pointId> | /decisions-gate point disable <pointId>")
    }
    return gateError(`Unknown /decisions-gate subcommand '${rest[0]}'.`)
  }
  return null
}

function padCell(value: string, width: number): string {
  return value.length > width ? `${value.slice(0, Math.max(1, width - 1))}…` : value.padEnd(width)
}

export function formatDecisionsProvidersTable(res: DecisionsProviderListResponse): string {
  const providers = res.providers ?? []
  if (providers.length === 0) {
    return "Decisions Providers (0): none registered. Use `/decisions-provider add <vendor> <id> <model> [baseUrl] [env:VAR]`."
  }
  const lines = [
    `Decisions Providers (${providers.length} · default: ${res.defaultProviderId ?? "none"}):`,
    `  ${padCell("ID", 18)} ${padCell("VENDOR", 17)} ${padCell("MODEL", 22)} ${padCell("CREDENTIAL", 20)} ${padCell("STATE", 6)} PROBE`,
  ]
  for (const p of providers) {
    const idLabel = p.isDefault ? `*${p.providerId}` : p.providerId
    const cred = p.apiKeyMasked
      ? p.credentialRef ? `${p.apiKeyMasked} (${p.credentialRef})` : p.apiKeyMasked
      : p.credentialRef ?? (p.hasSecret ? "stored" : "none")
    const probe =
      p.lastProbeOk === true
        ? `OK${p.lastProbeMessage ? ` · ${redactSecretTokens(p.lastProbeMessage).slice(0, 28)}` : ""}`
        : p.lastProbeOk === false
          ? `FAIL${p.lastProbeMessage ? ` · ${redactSecretTokens(p.lastProbeMessage).slice(0, 28)}` : ""}`
          : "unprobed"
    lines.push(`  ${padCell(idLabel, 18)} ${padCell(String(p.vendor), 17)} ${padCell(p.model ?? "-", 22)} ${padCell(redactSecretTokens(cred), 20)} ${padCell(p.enabled ? "ON" : "OFF", 6)} ${probe}`)
  }
  return lines.join("\n")
}

export function formatDecisionsProbeResult(res: ProbeDecisionsProviderResponse): string {
  const p = res.probe
  const detail = p.message ? ` — ${redactSecretTokens(p.message)}` : ""
  return `Probe [${p.ok ? "OK" : "FAIL"}] ${res.providerId} (${p.vendor ?? "?"}/${p.model ?? "?"}) · ${p.latencyMs}ms · HTTP ${p.statusCode}${detail}`
}

export function formatDecisionsGateStatus(settings: DecisionsSettingsView, pointsRes: DecisionsPointsResponse): string {
  const mode = settings.proposalGatePolicy?.mode ?? settings.gateMode ?? "off"
  const minConf = settings.proposalGatePolicy?.minConfidence ?? settings.gateMinConfidence ?? 0.85
  const gateProv = settings.proposalGatePolicy?.providerId ?? settings.gateProviderId ?? null
  const providerDisplay = gateProv ?? (settings.defaultProviderId ? `default (${settings.defaultProviderId})` : "none")
  const points = pointsRes.points ?? []
  const enabledCount = points.filter((pt) => pt.enabled).length
  const lines = [
    `Decisions Gate: mode=${mode} · provider=${providerDisplay} · minConfidence=${Number(minConf).toFixed(2)}`,
    `Advisory Decision Points (${enabledCount}/${points.length} enabled):`,
  ]
  if (points.length === 0) {
    lines.push("  (no advisory decision points registered)")
  } else {
    lines.push(`  ${padCell("POINT ID", 30)} ${padCell("HOOK", 16)} ${padCell("ENABLED", 8)} ${padCell("DIGEST", 12)} PROVIDER`)
    for (const pt of points) {
      const digestStatus = !pt.registered ? "UNREGISTERED" : !pt.enabled ? "-" : pt.digestMatches ? "MATCH" : "DRIFT"
      lines.push(`  ${padCell(pt.pointId, 30)} ${padCell(pt.triggerHook ?? "-", 16)} ${padCell(pt.enabled ? "yes" : "no", 8)} ${padCell(digestStatus, 12)} ${pt.effectiveProviderId ?? "none"}`)
    }
  }
  return lines.join("\n")
}

export async function executeDecisionsSlashCommand(
  cmd: DecisionsSlashCommand,
  client: DecisionsApiClient | null,
): Promise<DecisionsCommandResult> {
  if (cmd.kind === "error") return { ok: false, level: "error", text: `${cmd.message}\n${cmd.usage}` }
  if (cmd.kind === "provider" && cmd.action === "help") return { ok: true, level: "info", text: formatDecisionsProviderHelp() }
  if (cmd.kind === "gate" && cmd.action === "help") return { ok: true, level: "info", text: formatDecisionsGateHelp() }
  if (!client) return { ok: false, level: "error", text: "AI4J daemon is not connected. Start or attach a daemon to use Decisions commands." }

  try {
    if (cmd.kind === "provider") {
      if (cmd.action === "list") return { ok: true, level: "info", text: formatDecisionsProvidersTable(await client.listProviders()) }
      if (cmd.action === "probe") {
        const res = await client.probeProvider(cmd.providerId)
        return { ok: res.probe.ok, level: res.probe.ok ? "success" : "warning", text: formatDecisionsProbeResult(res), mutated: true }
      }
      if (cmd.action === "default") {
        const updated = await client.updateSettings({ defaultProviderId: cmd.providerId })
        return { ok: true, level: "success", text: `Default Decisions provider set to '${updated.defaultProviderId ?? cmd.providerId}'.`, mutated: true }
      }
      if (cmd.action === "enable" || cmd.action === "disable") {
        const enabled = cmd.action === "enable"
        const res = await client.saveProvider({ providerId: cmd.providerId, enabled })
        return { ok: true, level: "success", text: `Decisions provider '${res.provider.providerId}' ${enabled ? "enabled" : "disabled"}.`, mutated: true }
      }
      if (cmd.action === "delete") {
        const res = await client.deleteProvider(cmd.providerId)
        return res.deleted
          ? { ok: true, level: "success", text: `Deleted Decisions provider '${cmd.providerId}'.`, mutated: true }
          : { ok: false, level: "warning", text: `Decisions provider '${cmd.providerId}' was not found.` }
      }
      if (cmd.action === "add") {
        const res = await client.saveProvider({
          providerId: cmd.providerId,
          name: cmd.providerId,
          vendor: cmd.vendor,
          model: cmd.model,
          ...(cmd.baseUrl ? { baseUrl: cmd.baseUrl } : {}),
          ...(cmd.credentialRef ? { credentialRef: cmd.credentialRef } : {}),
          enabled: true,
        })
        const credNote = res.provider.credentialRef ? ` · ref=${res.provider.credentialRef}` : ""
        return {
          ok: true,
          level: "success",
          text: `${res.created ? "Added" : "Updated"} Decisions provider '${res.provider.providerId}' (${res.provider.vendor}/${res.provider.model ?? cmd.model}${credNote}).`,
          mutated: true,
        }
      }
      return { ok: false, level: "error", text: formatDecisionsProviderHelp() }
    }

    if (cmd.action === "status") {
      const [settings, points] = await Promise.all([client.getSettings(), client.listPoints()])
      return { ok: true, level: "info", text: formatDecisionsGateStatus(settings, points) }
    }
    if (cmd.action === "mode") {
      const updated = await client.updateSettings({ gateMode: cmd.mode })
      return { ok: true, level: "success", text: `Decisions gate mode set to '${updated.gateMode}'.`, mutated: true }
    }
    if (cmd.action === "confidence") {
      const updated = await client.updateSettings({ gateMinConfidence: cmd.minConfidence })
      return { ok: true, level: "success", text: `Decisions gate minConfidence set to ${Number(updated.gateMinConfidence).toFixed(2)}.`, mutated: true }
    }
    if (cmd.action === "provider") {
      const updated = await client.updateSettings({ gateProviderId: cmd.providerId })
      const label = updated.gateProviderId ? `'${updated.gateProviderId}'` : "default Decisions provider (override cleared)"
      return { ok: true, level: "success", text: `Decisions gate provider set to ${label}.`, mutated: true }
    }

    const [settings, pointsRes] = await Promise.all([client.getSettings(), client.listPoints()])
    const current = settings.enabledPoints ?? []
    if (cmd.enable) {
      const target = pointsRes.points.find((pt) => pt.pointId === cmd.pointId && pt.registered)
      if (!target) {
        const available = pointsRes.points.filter((pt) => pt.registered).map((pt) => pt.pointId)
        return { ok: false, level: "error", text: `Unknown advisory decision point '${cmd.pointId}'. Available: ${available.length > 0 ? available.join(", ") : "(none)"}` }
      }
      const existing = current.find((b) => b.pointId === cmd.pointId)
      const next = [...current.filter((b) => b.pointId !== cmd.pointId), { pointId: target.pointId, bindingDigestPrefix: target.declarationDigest ?? undefined, providerId: existing?.providerId ?? null }]
      await client.updateSettings({ enabledPoints: next })
      return { ok: true, level: "success", text: `Enabled advisory decision point '${target.pointId}' (digest pinned).`, mutated: true }
    }
    if (!current.some((b) => b.pointId === cmd.pointId)) {
      return { ok: true, level: "info", text: `Advisory decision point '${cmd.pointId}' is already disabled.` }
    }
    await client.updateSettings({ enabledPoints: current.filter((b) => b.pointId !== cmd.pointId) })
    return { ok: true, level: "success", text: `Disabled advisory decision point '${cmd.pointId}'.`, mutated: true }
  } catch (err) {
    return { ok: false, level: "error", text: `Decisions error: ${redactSecretTokens(err instanceof Error ? err.message : String(err))}` }
  }
}

export function tryDispatchDecisionsSlashCommand(
  rawInput: string,
  deps: {
    client: DecisionsApiClient | null
    setLastNotice: (notice: string) => void
    showToast: (text: string, level?: DecisionsToastLevel, durationMs?: number) => void
    onMutated?: () => void
  },
): boolean {
  const parsed = parseDecisionsSlashCommand(rawInput)
  if (!parsed) return false
  void executeDecisionsSlashCommand(parsed, deps.client).then((res) => {
    deps.setLastNotice(res.text.split("\n")[0] || res.text)
    deps.showToast(res.text, res.level, res.ok ? 5200 : 6000)
    if (res.mutated) deps.onMutated?.()
  })
  return true
}
