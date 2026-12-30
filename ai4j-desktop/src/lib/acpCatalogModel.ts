import type { AcpPresetItem, DetectedCliInstallation, RuntimeInstanceItem } from "@/runtimeTypes"

export interface AgentPlatformGroup {
  id: string
  kind: string
  icon: string
  name: string
  builtin: boolean
  isCustom: boolean
  installed: boolean
  acpAvailable: boolean
  cliOnly: boolean
  version: string | null
  rawVersion: string | null
  executablePath: string | null
  defaultCommand: string
  defaultArgs: string[]
  cliCommand: string | null
  bridgeInstallHint: string | null
  instances: RuntimeInstanceItem[]
  isActiveInChat: boolean
  activeChatInstanceId: string | null
  workerEnabledCount: number
}

export interface AgentCatalogResult {
  connected: AgentPlatformGroup[]
  detected: AgentPlatformGroup[]
  needsBridge: AgentPlatformGroup[]
  available: AgentPlatformGroup[]
  more: AgentPlatformGroup[]
  remoteA2a: RuntimeInstanceItem[]
}

const norm = (v?: string | null): string => (v || "").trim().toLowerCase()

export function normalizeShortVersion(raw?: string | null): string | null {
  const s = (raw || "").trim()
  if (!s || /^installed$/i.test(s)) return null
  const m = s.match(/(\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?)/)
  return m ? m[1] : s.length <= 24 ? s : null
}

function cmdBase(command?: string | null): string {
  const s = (command || "").trim()
  if (!s) return ""
  return (s.split(/[\\/]/).pop() || "").replace(/\.(exe|cmd|bat|ps1|com)$/i, "").toLowerCase()
}

export function getEnabledInstanceModels(rt: Pick<RuntimeInstanceItem, "model" | "models">): string[] {
  const seen = new Set<string>()
  const out: string[] = []
  const push = (raw?: string | null) => {
    const clean = (raw || "").trim()
    if (!clean) return
    const key = clean.toLowerCase()
    if (seen.has(key)) return
    seen.add(key)
    out.push(clean)
  }
  if (Array.isArray(rt.models) && rt.models.length > 0) {
    for (const m of rt.models) push(m)
    if (rt.model && !seen.has(rt.model.trim().toLowerCase())) {
      out.unshift(rt.model.trim())
    }
    return out
  }
  push(rt.model)
  return out
}

export function getDiscoveredInstanceModels(rt: Pick<RuntimeInstanceItem, "model" | "models" | "availableModels" | "currentModelId">): string[] {
  return getInstanceModels(rt)
}

export function getInstanceModels(rt: Pick<RuntimeInstanceItem, "model" | "models" | "availableModels" | "currentModelId">): string[] {
  const seen = new Set<string>()
  const out: string[] = []
  const push = (raw?: string | null) => {
    const clean = (raw || "").trim()
    if (!clean) return
    const key = clean.toLowerCase()
    if (seen.has(key)) return
    seen.add(key)
    out.push(clean)
  }
  push(rt.model)
  push(rt.currentModelId)
  if (Array.isArray(rt.models)) {
    for (const m of rt.models) push(m)
  }
  if (Array.isArray(rt.availableModels)) {
    for (const m of rt.availableModels) push(m)
  }
  return out
}

export function isIsolatedAccount(rt: Pick<RuntimeInstanceItem, "isolationMode">): boolean {
  return (rt.isolationMode || "").trim().toLowerCase() === "isolated"
}

/**
 * Effective isolation mode of an instance: the stored mode, or the daemon default for legacy
 * entries without one (relay endpoint / own credentials isolate, everything else reuses the
 * host CLI login).
 */
export function resolveInstanceIsolationMode(
  rt: Pick<RuntimeInstanceItem, "isolationMode" | "baseUrl" | "apiKeyConfigured" | "secretEnvKeys">,
): "shared" | "isolated" {
  const mode = norm(rt.isolationMode)
  if (mode === "isolated" || mode === "shared") return mode
  return rt.baseUrl || rt.apiKeyConfigured || (rt.secretEnvKeys?.length ?? 0) > 0 ? "isolated" : "shared"
}

/**
 * Default profile name for a new instance that no existing instance already uses, so an
 * idempotent registration never collapses a deliberate "add account" into an existing profile.
 */
export function suggestInstanceName(platform: Pick<AgentPlatformGroup, "name" | "instances">): string {
  const count = platform.instances.length
  if (count === 0) return platform.name
  const taken = new Set(platform.instances.map((inst) => norm(inst.name)))
  for (let n = count + 1; n <= count + 50; n += 1) {
    const candidate = `${platform.name} #${n}`
    if (!taken.has(norm(candidate))) return candidate
  }
  return `${platform.name} #${count + 1}`
}

export function formatInstanceDisplayName(rt: Pick<RuntimeInstanceItem, "name">, platformName?: string | null): string {
  const raw = (rt.name || "").trim()
  if (!raw) return (platformName || "Agent").trim()
  const cleaned = raw
    .replace(/\s*\(External CLI\)\s*$/i, "")
    .replace(/\s+ACP\s*$/i, "")
    .trim()
  if (!cleaned) return (platformName || raw).trim()
  return cleaned
}

function matchesPreset(rt: RuntimeInstanceItem, preset: AcpPresetItem): boolean {
  if (preset.builtin || preset.id === "ai4j-acp") {
    return Boolean(rt.builtin || rt.id === "sdk-default" || norm(rt.runtimeType) === "ai4j-sdk")
  }
  if (norm(rt.runtimeType) !== "acp") return false
  const pKind = norm(preset.clientKind || preset.icon)
  const rKind = norm(rt.clientKind || rt.icon)
  if (pKind && rKind && (pKind === rKind || (pKind === "deepseek-harness" && rKind === "deepseek") || (pKind === "deepseek" && rKind === "deepseek-harness"))) {
    return true
  }
  const rCmd = cmdBase(rt.command)
  if (!rCmd) return false
  const pCmds = [cmdBase(preset.command), cmdBase(preset.cliCommand), cmdBase(preset.detectedCommand)].filter(Boolean)
  return pCmds.includes(rCmd)
}

export function buildAgentCatalog(input: {
  presets?: AcpPresetItem[] | null
  detectedInstallations?: DetectedCliInstallation[] | null
  runtimes?: RuntimeInstanceItem[] | null
  activeRuntimeId?: string | null
}): AgentCatalogResult {
  const presets = input.presets ?? []
  const detected = input.detectedInstallations ?? []
  const runtimes = input.runtimes ?? []
  const activeId = (input.activeRuntimeId || "sdk-default").trim() || "sdk-default"

  const byKind = new Map<string, DetectedCliInstallation>()
  for (const item of detected) {
    const k = norm(item.kindId)
    if (k && !byKind.has(k)) byKind.set(k, item)
  }

  const assignedRuntimeIds = new Set<string>()
  const available: AgentPlatformGroup[] = []
  const more: AgentPlatformGroup[] = []

  const builtinRuntime = runtimes.find((r) => r.id === "sdk-default" || r.builtin)
  const builtinPreset = presets.find((p) => p.builtin || p.id === "ai4j-acp")
  if (builtinRuntime) assignedRuntimeIds.add(builtinRuntime.id)

  const builtinActive = activeId === "sdk-default" || activeId === "ai4j-acp" || !runtimes.some((r) => r.id === activeId && norm(r.runtimeType) === "acp")
  available.push({
    id: "ai4j-acp",
    kind: "ai4j",
    icon: "ai4j",
    name: "AI4J Agent",
    builtin: true,
    isCustom: false,
    installed: true,
    acpAvailable: true,
    cliOnly: false,
    version: normalizeShortVersion(builtinRuntime?.version || builtinPreset?.version),
    rawVersion: builtinRuntime?.rawVersion || builtinPreset?.rawVersion || null,
    executablePath: builtinRuntime?.executablePath || builtinPreset?.executablePath || null,
    defaultCommand: builtinPreset?.command || "ai4j",
    defaultArgs: builtinPreset?.args ?? [],
    cliCommand: "ai4j",
    bridgeInstallHint: null,
    instances: builtinRuntime ? [builtinRuntime] : [],
    isActiveInChat: builtinActive,
    activeChatInstanceId: builtinActive ? "sdk-default" : null,
    workerEnabledCount: builtinRuntime && builtinRuntime.enabled !== false ? 1 : 0,
  })

  for (const preset of presets) {
    if (preset.builtin || preset.id === "ai4j-acp") continue
    const d = preset.clientKind ? byKind.get(norm(preset.clientKind)) : undefined
    const matched = runtimes.filter((r) => !assignedRuntimeIds.has(r.id) && matchesPreset(r, preset))
    for (const r of matched) assignedRuntimeIds.add(r.id)

    const installed = Boolean(preset.installed || d || matched.some((m) => m.health === "ready"))
    const cliOnly = Boolean(installed && preset.detectionStatus === "cli-only" && !matched.some((m) => m.health === "ready"))
    const acpAvailable = Boolean(preset.acpAvailable !== false && !cliOnly && installed)
    const activeInst = matched.find((r) => r.id === activeId) ?? null

    const group: AgentPlatformGroup = {
      id: preset.id,
      kind: preset.clientKind || preset.icon || preset.id,
      icon: preset.icon || preset.clientKind || "acp",
      name: preset.name || preset.label || preset.id,
      builtin: false,
      isCustom: false,
      installed,
      acpAvailable,
      cliOnly,
      version: normalizeShortVersion(preset.version || d?.version || matched[0]?.version),
      rawVersion: preset.rawVersion || d?.rawVersion || matched[0]?.rawVersion || null,
      executablePath: preset.executablePath || d?.executablePath || matched[0]?.executablePath || null,
      defaultCommand: preset.command,
      defaultArgs: preset.args ?? [],
      cliCommand: preset.cliCommand || null,
      bridgeInstallHint: preset.bridgeInstallHint || null,
      instances: matched,
      isActiveInChat: Boolean(activeInst),
      activeChatInstanceId: activeInst?.id ?? null,
      workerEnabledCount: matched.filter((r) => r.enabled !== false).length,
    }

    if (installed || matched.length > 0) {
      available.push(group)
    } else {
      more.push(group)
    }
  }

  // Group remaining custom ACP instances by command/name
  const customAcp = runtimes.filter((r) => !assignedRuntimeIds.has(r.id) && norm(r.runtimeType) === "acp")
  const customByCmd = new Map<string, RuntimeInstanceItem[]>()
  for (const rt of customAcp) {
    assignedRuntimeIds.add(rt.id)
    const key = cmdBase(rt.command) || rt.id
    const bucket = customByCmd.get(key) ?? []
    bucket.push(rt)
    customByCmd.set(key, bucket)
  }
  for (const [key, list] of customByCmd.entries()) {
    const first = list[0]
    const activeInst = list.find((r) => r.id === activeId) ?? null
    const anyReady = list.some((r) => r.health === "ready")
    available.push({
      id: `custom-${key}`,
      kind: first.clientKind || "acp",
      icon: first.icon || "acp",
      name: list.length === 1 ? first.name : (cmdBase(first.command) || first.name),
      builtin: false,
      isCustom: true,
      installed: anyReady || Boolean(first.executablePath),
      acpAvailable: anyReady,
      cliOnly: false,
      version: normalizeShortVersion(first.version),
      rawVersion: first.rawVersion || null,
      executablePath: first.executablePath || null,
      defaultCommand: first.command || "",
      defaultArgs: first.args ?? [],
      cliCommand: first.command || null,
      bridgeInstallHint: null,
      instances: list,
      isActiveInChat: Boolean(activeInst),
      activeChatInstanceId: activeInst?.id ?? null,
      workerEnabledCount: list.filter((r) => r.enabled !== false).length,
    })
  }

  const connected: AgentPlatformGroup[] = []
  const detectedGroups: AgentPlatformGroup[] = []
  const needsBridge: AgentPlatformGroup[] = []

  for (const g of available) {
    if (g.builtin || g.instances.length > 0) {
      connected.push(g)
    } else if (g.cliOnly) {
      needsBridge.push(g)
    } else {
      detectedGroups.push(g)
    }
  }

  connected.sort((a, b) => {
    if (a.isActiveInChat !== b.isActiveInChat) return a.isActiveInChat ? -1 : 1
    if (a.builtin !== b.builtin) return a.builtin ? -1 : 1
    return 0
  })

  const orderedAvailable = [...connected, ...detectedGroups, ...needsBridge]
  const remoteA2a = runtimes.filter((r) => norm(r.runtimeType) === "a2a")
  return { connected, detected: detectedGroups, needsBridge, available: orderedAvailable, more, remoteA2a }
}
