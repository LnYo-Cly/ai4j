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

export type RuntimeHealthState =
  | "HEALTHY"
  | "COOLDOWN_429"
  | "QUOTA_EXHAUSTED"
  | "AUTH_EXPIRED"
  | "CIRCUIT_OPEN"
  | string

export interface RuntimeInstanceItem {
  id: string
  name: string
  runtimeType: "ai4j-sdk" | "acp" | "a2a" | string
  protocol?: string | null
  poolGroup?: string | null
  maxConcurrent?: number
  weight?: number
  tier?: number
  enabled?: boolean
  tags?: string[]
  isolationMode?: "isolated" | "shared" | string
  mcpPolicy?: "inherit" | "none" | string
  secretEnvKeys?: string[]
  inFlight?: number
  healthState?: RuntimeHealthState
  cooldownUntilEpochMs?: number
  emaLatencyMs?: number
  errorRate?: number
  consecutiveFailures?: number
  lastError?: string | null
  agentUri?: string | null
  skills?: A2aSkillSummary[]
  clientKind?: string | null
  icon?: string | null
  version?: string | null
  rawVersion?: string | null
  executablePath?: string | null
  source?: "local" | "builtin" | string
  builtin?: boolean
  profileName?: string | null
  workerWhitelist?: boolean
  credentialSource?: "provider-profile" | "vault" | "builtin" | string
  providerId?: string | null
  authMode?: string | null
  authState?: string | null
  permissionMode?: string | null
  isolationState?: string | null
  apiKeyConfigured?: boolean
  model?: string | null
  models?: string[]
  availableModels?: string[]
  currentModelId?: string | null
  testedModel?: string | null
  probeLatencyMs?: number | null
  capabilities?: string[]
  command?: string | null
  args?: string[]
  env?: Record<string, string>
  baseUrl?: string | null
  description?: string
  health: "ready" | "partial" | "blocked" | string
  probeMessage?: string
  agentCardName?: string | null
  activeSessions?: number
  totalRuns?: number
  lastProbeAt?: number
}

export interface RuntimePoolAlert {
  alertId?: string
  poolGroup: string
  severity?: "warning" | "critical" | string
  code?: string
  reason?: string
  message?: string
  affectedRuntimeIds?: string[]
  taskId?: string | null
  totalAccounts?: number
  availableAccounts?: number
  degradedAccounts?: number
  escalatedTaskId?: string | null
  detectedAtEpochMs?: number
  updatedAtEpochMs?: number
}

export interface RuntimeFailoverEvent {
  eventId?: string
  poolGroup?: string | null
  fromRuntimeId: string
  fromRuntimeName?: string | null
  toRuntimeId: string
  toRuntimeName?: string | null
  reason?: string | null
  error?: string | null
  healthState?: RuntimeHealthState | null
  taskId?: string | null
  executionId?: string | null
  timestampEpochMs?: number
}

export interface AutoClaimStatus {
  enabled: boolean
  pollIntervalMs?: number
  intervalSeconds?: number
  maxConcurrent?: number
  maxConcurrentWorkers?: number
  defaultPoolGroup?: string
  runningWorkers?: number
  totalClaimed?: number
  claimedCount?: number
  skippedConflictCount?: number
  conflictSkippedCount?: number
  poolExhaustedSkippedCount?: number
  lastTickAtEpochMs?: number | null
  lastSweepAtEpochMs?: number | null
  lastTickError?: string | null
  lastError?: string | null
}

export interface RuntimePoolGroupSummary {
  poolGroup: string
  total: number
  enabled: number
  healthy: number
  degraded: number
  inFlight: number
  maxConcurrent: number
  exhausted?: boolean
}

export interface WorkerWhitelistEntry {
  id: string
  profileName: string
  model: string
  enabled: boolean
  providerId?: string | null
  healthState?: RuntimeHealthState
  inFlight?: number
  maxConcurrent?: number
}

export interface ModelFailoverPoolSummary {
  model: string
  runtimeIds: string[]
  profileNames: string[]
  healthyCount: number
  totalCount: number
}

export interface ProjectChannelRef {
  profileName: string
  model?: string
}

export interface ProjectRuntimePolicy {
  allowedProfiles: string[]
  allowedChannels: ProjectChannelRef[]
  restricted: boolean
  forbidGlobalMemory: boolean
}

export interface RuntimePoolSummary {
  totalRuntimes?: number
  enabledRuntimes?: number
  healthyRuntimes?: number
  degradedRuntimes?: number
  totalInFlight?: number
  totalCapacity?: number
  groups?: RuntimePoolGroupSummary[]
  runtimes?: RuntimeInstanceItem[]
  whitelistActive?: boolean
  whitelistCount?: number
  whitelistEntries?: WorkerWhitelistEntry[]
  modelFailoverPools?: ModelFailoverPoolSummary[]
  machineMaxConcurrent?: number
  machineActiveWorkers?: number
  machineQueuedWorkers?: number
  activeByLedger?: Record<string, number>
  projectPolicy?: ProjectRuntimePolicy | null
  activeAlerts: RuntimePoolAlert[]
  recentFailovers?: RuntimeFailoverEvent[]
  autoClaim?: AutoClaimStatus | null
  updatedAtEpochMs?: number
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
  bridgeInstallHint?: string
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
