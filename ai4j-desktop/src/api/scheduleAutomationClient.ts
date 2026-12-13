import { normalizeBaseUrl, readDefaultDaemonConfig, requestJson } from "./http"
import type {
  CrossChannelEscalationRecord,
  CrossChannelResolveResponse,
  DailyDigestReport,
  OneShotOverrideGrant,
  ProposeScheduleRequest,
  ProposeScheduleResponse,
  ScheduleDryRunPreview,
  ScheduleLifecycleAction,
  ScheduleLifecycleResult,
  ScheduleOverrideScope,
  SchedulePlanProposal,
} from "./scheduleTypes"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export const SCHEDULE_AUTOMATION_ERROR_CODES = {
  ESCALATION_ALREADY_RESOLVED: "ESCALATION_ALREADY_RESOLVED",
  ESCALATION_VERSION_CONFLICT: "ESCALATION_VERSION_CONFLICT",
  ESCALATION_NOT_FOUND: "ESCALATION_NOT_FOUND",
} as const

export class ScheduleAutomationApiError extends Error {
  status: number
  errorCode: string
  details?: Record<string, unknown>

  constructor(status: number, errorCode: string, message: string, details?: Record<string, unknown>) {
    super(message)
    this.name = "ScheduleAutomationApiError"
    this.status = status
    this.errorCode = errorCode
    this.details = details
  }
}

export interface ScheduleAutomationClientOptions {
  baseUrl?: string
  token?: string
  workspace?: string | null
  daemon?: DaemonClientTargetLike | null
  fetchImpl?: typeof fetch
}

export interface DaemonClientTargetLike {
  getTarget?: () => { baseUrl: string; isLocal?: boolean }
  getAuthToken?: () => string
  getWorkspace?: () => string | null
}

export class ScheduleAutomationClient {
  private readonly fallbackBaseUrl: string
  private readonly fallbackToken: string
  private readonly fallbackWorkspace: string | null
  private readonly daemon: DaemonClientTargetLike | null
  private readonly fetchImpl?: typeof fetch

  constructor(opts: ScheduleAutomationClientOptions = {}) {
    const defaults = readDefaultDaemonConfig()
    this.fallbackBaseUrl = normalizeBaseUrl(opts.baseUrl ?? defaults.baseUrl, "/api")
    this.fallbackToken = (opts.token ?? defaults.token).trim()
    this.fallbackWorkspace = opts.workspace ?? null
    this.daemon = opts.daemon ?? null
    this.fetchImpl = opts.fetchImpl
  }

  private resolveBaseUrl(): string {
    const live = this.daemon?.getTarget?.()?.baseUrl
    return live ? normalizeBaseUrl(live, "/api") : this.fallbackBaseUrl
  }

  private resolveToken(): string {
    if (this.daemon && typeof this.daemon.getAuthToken === "function") {
      return (this.daemon.getAuthToken() ?? "").trim()
    }
    return this.fallbackToken
  }

  private resolveWorkspace(): string | null {
    if (this.daemon && typeof this.daemon.getWorkspace === "function") {
      return this.daemon.getWorkspace() ?? null
    }
    return this.fallbackWorkspace
  }

  private headers(token: string, workspace: string | null): Record<string, string> {
    const base: Record<string, string> = token ? { Authorization: `Bearer ${token}` } : {}
    return applyWorkspaceHeaders(base, workspace)
  }

  private post<T>(path: string, body: unknown): Promise<T> {
    const baseUrl = this.resolveBaseUrl()
    const token = this.resolveToken()
    const workspace = this.resolveWorkspace()
    const url = appendWorkspaceQuery(`${baseUrl}${path}`, workspace)
    return requestJson<T>(url, {
      method: "POST",
      headers: this.headers(token, workspace),
      body,
      fetchImpl: this.fetchImpl,
      onHttpError: (status, parsed, rawText, statusText) => {
        const obj = parsed && typeof parsed === "object" ? (parsed as Record<string, unknown>) : undefined
        const code = typeof obj?.errorCode === "string"
          ? obj.errorCode
          : status === 409
            ? SCHEDULE_AUTOMATION_ERROR_CODES.ESCALATION_ALREADY_RESOLVED
            : `HTTP_${status}`
        const message = typeof obj?.localizedMessageZh === "string"
          ? obj.localizedMessageZh
          : typeof obj?.error === "string"
            ? obj.error
            : typeof obj?.message === "string"
              ? obj.message
              : rawText.trim() || statusText
        return new ScheduleAutomationApiError(status, code, message, obj)
      },
    })
  }

  proposeSchedule(req: ProposeScheduleRequest): Promise<ProposeScheduleResponse> {
    return this.post("/harness/schedule/propose", req)
  }

  dryRunSchedule(input: {
    name?: string
    projectId?: string
    timeZone?: string
    cronExpression?: string
    checkCommand?: string
    allowedOperations?: string[]
    writeCapable?: boolean
    assignedHostId?: string
    maxRunsPerDay?: number
    maxDurationSeconds?: number
  }): Promise<{ ok: boolean; preview: ScheduleDryRunPreview }> {
    return this.post("/harness/schedule/dry-run", input)
  }

  grantOneShotOverride(input: {
    scheduleId: string
    targetRunId?: string
    grantedOperations?: string[]
    approvedBy?: string
    approvedChannel?: string
    reason?: string
    ttlSeconds?: number
  }): Promise<{ ok: boolean; override: OneShotOverrideGrant; baselineMutated: boolean; baselineWriteCapable: boolean }> {
    return this.post("/harness/schedule/override-once", { ...input, mode: "grant" })
  }

  listCrossChannelEscalations(): Promise<{ ok: boolean; escalations: CrossChannelEscalationRecord[] }> {
    return this.post("/harness/escalation/resolve-cross-channel", { op: "list" })
  }

  resolveCrossChannelEscalation(input: {
    escalationId: string
    expectedVersion: number
    action: "approve_once" | "approve" | "reject"
    actorId?: string
    channel?: string
    overrideScope?: ScheduleOverrideScope
    reason?: string
    autoRegister?: boolean
    title?: string
    summary?: string
    scheduleId?: string
    channels?: string[]
  }): Promise<CrossChannelResolveResponse> {
    return this.post("/harness/escalation/resolve-cross-channel", input)
  }

  fetchDailyDigest(input?: {
    dateKey?: string
    timeZone?: string
    quietHours?: { enabled?: boolean; startHour?: number; endHour?: number; zoneId?: string; bypassForCritical?: boolean }
    recordEvent?: {
      category: "ROUTINE_PASS" | "ANOMALY" | "LONG_RUN_COMPLETED" | "PENDING_DECISION"
      entityId?: string
      scheduleId?: string
      title?: string
      summary?: string
      deepLink?: string
      critical?: boolean
      occurredAtEpochMs?: number
    }
  }): Promise<DailyDigestReport> {
    return this.post("/harness/digest/daily", input ?? {})
  }

  deleteOrPauseSchedule(input: {
    scheduleId: string
    action: ScheduleLifecycleAction
    keepHistory?: boolean
  }): Promise<{ ok: boolean; result: ScheduleLifecycleResult }> {
    return this.post("/harness/schedule/delete-or-pause", input)
  }
}

export function createDefaultScheduleAutomationClient(opts?: ScheduleAutomationClientOptions): ScheduleAutomationClient {
  return new ScheduleAutomationClient(opts)
}

export function createScheduleAutomationClientFromDaemon(
  daemon?: DaemonClientTargetLike | null,
  opts?: Pick<ScheduleAutomationClientOptions, "fetchImpl">,
): ScheduleAutomationClient {
  return new ScheduleAutomationClient({
    daemon: daemon ?? null,
    fetchImpl: opts?.fetchImpl,
  })
}

export function buildClientFallbackProposal(
  intent: string,
  opts?: { projectId?: string; timeZone?: string; availableHostIds?: string[] },
): SchedulePlanProposal {
  const trimmed = intent.trim()
  const tz = opts?.timeZone?.trim() || "Asia/Shanghai"
  const hosts = (opts?.availableHostIds ?? []).map((h) => h.trim()).filter((h) => h && h !== "UNASSIGNED_HOST")
  const assignedHostId = hosts[0] ?? "UNASSIGNED_HOST"
  const canRun = assignedHostId !== "UNASSIGNED_HOST"
  const projectMatch = trimmed.match(/(?:检查|巡检|监控|测试|check|inspect)\s*([\u4e00-\u9fa5A-Za-z0-9._-]{2,32})/i)
  const projectId = opts?.projectId?.trim() || projectMatch?.[1]?.replace(/[，。,；;].*$/, "") || "default-project"
  const minuteMatch = trimmed.match(/每(?:隔)?\s*(\d{1,2})\s*分钟|every\s+(\d{1,2})\s*min/i)
  const cronExpression = minuteMatch ? `*/${minuteMatch[1] || minuteMatch[2]} * * * *` : "0 2 * * *"
  const cadenceSummary = minuteMatch ? `每 ${minuteMatch[1] || minuteMatch[2]} 分钟` : "每天 02:00"
  const nextRun = new Date(Date.now() + 3600_000).toISOString()
  return {
    proposalId: `prop_local_${Date.now().toString(36)}`,
    name: `${projectId} 定时只读巡检（${cadenceSummary}）`,
    originalIntent: trimmed,
    projectId,
    timeZone: tz,
    cronExpression,
    cadenceSummary,
    firstRunAt: nextRun,
    firstRunAtEpochMs: Date.now() + 3600_000,
    nextRuns: [nextRun],
    mode: "DETECT",
    allowedOperations: ["RUN_SPECIFIED_TESTS", "READ_LOGS"],
    writeCapable: false,
    assignedHostId,
    canRun,
    hostWarning: canRun ? null : "未分配可用宿主，保存后暂不会自动运行",
    maxRunsPerDay: 12,
    maxDurationSeconds: 300,
    maxConcurrency: 1,
    notifyTargets: ["desktop"],
    stopConditions: ["STOP_ON_3_CONSECUTIVE_FAILURES", "STOP_ON_DAILY_RUN_LIMIT:12"],
    checkCommand: `inspect --readonly --project ${projectId}`,
  }
}

export function buildClientFallbackDryRun(proposal: SchedulePlanProposal): ScheduleDryRunPreview {
  const hostReady = Boolean(proposal.assignedHostId && proposal.assignedHostId !== "UNASSIGNED_HOST")
  return {
    dryRun: true,
    sideEffectsPerformed: false,
    scheduleName: proposal.name,
    projectId: proposal.projectId,
    timeZone: proposal.timeZone,
    cronExpression: proposal.cronExpression,
    readOnlyBoundary: !proposal.writeCapable,
    writeCapable: proposal.writeCapable,
    allowedOperations: proposal.allowedOperations,
    assignedHostId: proposal.assignedHostId,
    hostReady,
    hostWarning: hostReady ? null : "未分配可用宿主，保存后暂不会自动运行",
    nextTriggers: proposal.nextRuns.length > 0 ? proposal.nextRuns : [proposal.firstRunAt],
    simulatedSteps: [
      `[1/4] 校验只读权限边界：${proposal.allowedOperations.join("、")}（禁止写入与修改）`,
      `[2/4] 检查目标宿主状态：${hostReady ? proposal.assignedHostId : "未分配可用宿主"}`,
      `[3/4] 模拟检查目标：${proposal.checkCommand || "readonly-health-check"}（不执行真实命令、不修改工作区）`,
      `[4/4] 校验配额上限：每日最多 ${proposal.maxRunsPerDay} 次，单次上限 ${proposal.maxDurationSeconds} 秒`,
    ],
    maxRunsPerDay: proposal.maxRunsPerDay,
    maxDurationSeconds: proposal.maxDurationSeconds,
  }
}
