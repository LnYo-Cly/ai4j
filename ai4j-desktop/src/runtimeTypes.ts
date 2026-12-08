export interface A2aSkillSummary {
  id?: string
  name?: string
  description?: string
}

export interface InboundA2aServerStatus {
  running: boolean
  protocol: string
  name?: string
  description?: string
  port?: number | null
  baseUrl?: string | null
  agentCardUrl?: string | null
  legacyCardUrl?: string | null
  authMode?: "none" | "bearer" | "api-key" | string
  authConfigured?: boolean
  a2uiEnabled?: boolean
  requestCount?: number
  startedAt?: number
  lastRequestAt?: number
  lastError?: string | null
  skills?: A2aSkillSummary[]
}

export interface RuntimeInstanceItem {
  id: string
  name: string
  runtimeType: "ai4j-sdk" | "acp" | "a2a" | string
  protocol?: string | null
  agentUri?: string | null
  skills?: A2aSkillSummary[]
  clientKind?: string | null
  icon?: string | null
  version?: string | null
  rawVersion?: string | null
  executablePath?: string | null
  source?: "local" | "builtin" | string
  builtin?: boolean
  providerId?: string | null
  authMode?: string | null
  authState?: string | null
  permissionMode?: string | null
  isolationState?: string | null
  apiKeyConfigured?: boolean
  model?: string | null
  models?: string[]
  capabilities?: string[]
  command?: string | null
  args?: string[]
  baseUrl?: string | null
  description?: string
  health: "ready" | "partial" | "blocked" | string
  probeMessage?: string
  agentCardName?: string | null
  activeSessions?: number
  totalRuns?: number
  lastProbeAt?: number
}

export interface AcpPresetItem {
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
  args: string[]
  builtin?: boolean
  installed?: boolean
  acpAvailable?: boolean
  cliInstalled?: boolean
  detectionStatus?: "ready" | "cli-only" | "missing" | string
  description?: string
}

export interface DetectedCliInstallation {
  kindId: string
  version: string
  rawVersion?: string
  icon?: string
  command?: string
  executablePath?: string
  source?: string
  defaultModel?: string
}
