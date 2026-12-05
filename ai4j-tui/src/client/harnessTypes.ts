export interface HarnessA2aSkillItem {
  id?: string
  name?: string
  description?: string
}

export interface HarnessInboundA2aStatus {
  running: boolean
  protocol?: string
  name?: string
  description?: string
  port?: number | null
  baseUrl?: string | null
  agentCardUrl?: string | null
  legacyCardUrl?: string | null
  authMode?: string
  authConfigured?: boolean
  a2uiEnabled?: boolean
  requestCount?: number
  skills?: HarnessA2aSkillItem[]
}

export interface HarnessAgentActivityItem {
  id: string
  category: string
  label: string
  runtimeType?: string
  status: string
  durationMs?: number
  summary?: string
}

export interface HarnessRuntimeInstanceItem {
  id: string
  name: string
  runtimeType: string
  protocol?: string | null
  baseUrl?: string | null
  skills?: HarnessA2aSkillItem[]
  clientKind?: string | null
  icon?: string | null
  version?: string | null
  rawVersion?: string | null
  executablePath?: string | null
  command?: string | null
  args?: string[]
  providerId?: string | null
  health: string
  probeMessage?: string
  totalRuns?: number
}

export interface HarnessAcpPresetItem {
  id: string
  name?: string
  label?: string
  clientKind?: string
  icon?: string
  command: string
  cliCommand?: string
  detectedCommand?: string
  executablePath?: string
  version?: string
  rawVersion?: string
  args?: string[]
  builtin?: boolean
  installed?: boolean
  acpAvailable?: boolean
  cliInstalled?: boolean
  detectionStatus?: "ready" | "cli-only" | "missing" | string
  description?: string
}

export interface HarnessDetectedCliItem {
  kindId: string
  version: string
  rawVersion?: string
  icon?: string
  command?: string
  executablePath?: string
  source?: string
  defaultModel?: string
}
