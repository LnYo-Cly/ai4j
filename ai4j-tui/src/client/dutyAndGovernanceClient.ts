import {
  buildWorkspaceHeaders,
  loopbackFetch as sharedLoopbackFetch,
  parseJsonResponse,
} from "./httpClientUtils.js"

export interface DutyGovernanceConnectionInfo {
  baseUrl: string
  workspace: string
  token?: string
}

export interface DutyQuietHoursPolicy {
  enabled: boolean
  startHour: number
  endHour: number
  zoneId: string
  bypassForCritical?: boolean
}

export interface DutyGuardrailPolicySnapshot {
  globalMaxRunsPerDay: number
  globalMaxTokensPerDay: number
  globalMaxCostUsdPerDay: number
  defaultScheduleMaxRunsPerDay: number
  defaultScheduleMaxTokensPerDay: number
  defaultScheduleMaxCostUsdPerDay: number
  maxConsecutiveFailures: number
  zoneId: string
  globalPaused: boolean
  quietHours?: DutyQuietHoursPolicy
}

export interface DutyDailyUsageSnapshot {
  dateKey: string
  runs: number
  tokens: number
  costUsd: number
  lastRecordedAtEpochMs?: number
}

export interface DutyScheduleStatusItem {
  scheduleId: string
  scheduleName?: string
  circuitStatus: "HEALTHY" | "PAUSED_CIRCUIT_OPEN" | string
  consecutiveFailures: number
  maxConsecutiveFailures: number
  totalFailures?: number
  totalSuccesses?: number
  lastFailureReason?: string | null
  openedAtEpochMs?: number
  runsToday: number
  maxRunsPerDay: number
  tokensToday: number
  maxTokensPerDay: number
  costUsdToday: number
  maxCostUsdPerDay: number
}

export interface DutyBriefingItem {
  itemId: string
  scheduleId?: string | null
  scheduleName?: string | null
  severity: "INFO" | "WARNING" | "CRITICAL" | string
  code: string
  title: string
  summary: string
  requiresHumanAction: boolean
  occurredAtEpochMs: number
  metadata?: Record<string, unknown>
}

export interface DutyStatusPayload {
  ok: boolean
  globalPaused: boolean
  globalPauseReason?: string | null
  globalPausedBy?: string | null
  globalPausedAtEpochMs?: number
  quietNow: boolean
  todayDateKey: string
  openCircuitsCount: number
  policy: DutyGuardrailPolicySnapshot
  globalUsageToday: DutyDailyUsageSnapshot
  schedules: DutyScheduleStatusItem[]
  needsYouCount: number
  needsYouItems: DutyBriefingItem[]
  recentBriefings: DutyBriefingItem[]
}

export interface DutyToggleResult {
  ok: boolean
  globalPaused: boolean
  status: DutyStatusPayload
}

export interface DelegationTokenItem {
  tokenId: string
  scopeKey?: string | null
  taskId?: string | null
  executionId?: string | null
  runtimeSessionId?: string | null
  allowedActions: string[]
  issuedBy?: string | null
  rationale?: string | null
  createdAtEpochMs?: number
  expiresAtEpochMs?: number
  revoked: boolean
  revokedBy?: string | null
  revokedReason?: string | null
  revokedAtEpochMs?: number
}

export interface DelegationsListPayload {
  ok: boolean
  count: number
  delegations: DelegationTokenItem[]
}

export interface DelegationRevokeResult {
  ok: boolean
  revoked: boolean
  tokenId: string
  delegation: DelegationTokenItem
}

export interface StorageMaintenanceReport {
  journalMode?: string
  autoVacuumMode?: number
  checkpointBusy?: number
  walLogFrames?: number
  walCheckpointedFrames?: number
}

export interface HarnessStorageStatusPayload {
  ok: boolean
  mode: "sqlite" | "file" | "custom" | string
  dialect: string
  workspaceId: string
  harnessId: string
  sqlite: boolean
  databasePath?: string
  exists?: boolean
  databaseSizeBytes?: number
  walSizeBytes?: number
  shmExists?: boolean
  journalMode?: string
  autoVacuumMode?: number
  migratedFromLegacyFile?: boolean
  migratedOnThisOpen?: boolean
  migrationMarkerPath?: string
  migrationReceipt?: Record<string, unknown>
  maintenanceRunCount?: number
  lastMaintenanceAtEpochMs?: number
  lastMaintenanceReport?: StorageMaintenanceReport
  lastMaintenanceError?: string
}

export interface DutyGovernanceApiClient {
  getDutyStatus(): Promise<DutyStatusPayload>
  pauseAllDuty(reason?: string): Promise<DutyToggleResult>
  resumeAllDuty(reason?: string): Promise<DutyToggleResult>
  listDelegations(opts?: { runtimeSessionId?: string; includeAll?: boolean }): Promise<DelegationsListPayload>
  revokeDelegation(tokenId: string, reason?: string): Promise<DelegationRevokeResult>
  getStorageStatus(): Promise<HarnessStorageStatusPayload>
}

export class HttpDutyGovernanceClient implements DutyGovernanceApiClient {
  private readonly getConnection: () => DutyGovernanceConnectionInfo | null
  private readonly fetchImpl: typeof fetch

  constructor(options: {
    getConnection: () => DutyGovernanceConnectionInfo | null
    fetchImpl?: typeof fetch
  }) {
    this.getConnection = options.getConnection
    this.fetchImpl = options.fetchImpl ?? fetch
  }

  private async requestJson<T>(method: "GET" | "POST", path: string, body?: unknown): Promise<T> {
    const conn = this.getConnection()
    if (!conn || !conn.baseUrl) {
      throw new Error("AI4J daemon is not connected")
    }
    const base = conn.baseUrl.replace(/\/+$/, "")
    const headers: Record<string, string> = {
      ...buildWorkspaceHeaders(conn.workspace, conn.token),
    }
    let bodyStr: string | undefined
    if (body !== undefined) {
      headers["Content-Type"] = "application/json; charset=UTF-8"
      bodyStr = JSON.stringify(body)
    }
    const res = await sharedLoopbackFetch(this.fetchImpl, `${base}${path}`, {
      method,
      headers,
      body: bodyStr,
    })
    return parseJsonResponse<T>(res)
  }

  getDutyStatus(): Promise<DutyStatusPayload> {
    return this.requestJson("GET", "/harness/duty/status")
  }

  pauseAllDuty(reason?: string): Promise<DutyToggleResult> {
    return this.requestJson("POST", "/harness/duty/pause-all", reason ? { reason } : {})
  }

  resumeAllDuty(reason?: string): Promise<DutyToggleResult> {
    return this.requestJson("POST", "/harness/duty/resume-all", reason ? { reason } : {})
  }

  listDelegations(opts?: { runtimeSessionId?: string; includeAll?: boolean }): Promise<DelegationsListPayload> {
    const params = new URLSearchParams()
    if (opts?.runtimeSessionId) params.set("runtimeSessionId", opts.runtimeSessionId)
    if (opts?.includeAll) params.set("includeAll", "true")
    const qs = params.toString()
    return this.requestJson("GET", `/harness/delegations${qs ? `?${qs}` : ""}`)
  }

  revokeDelegation(tokenId: string, reason?: string): Promise<DelegationRevokeResult> {
    return this.requestJson("POST", "/harness/delegations/revoke", {
      tokenId,
      ...(reason ? { reason } : {}),
    })
  }

  getStorageStatus(): Promise<HarnessStorageStatusPayload> {
    return this.requestJson("GET", "/harness/storage/status")
  }
}
