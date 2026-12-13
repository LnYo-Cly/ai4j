import { getTauriInvoke, hasTauriInvoke } from "../lib/tauriBridge"
import type { DesktopDaemonClient } from "./client"
import { enc, HttpStatusError } from "./http"

export type HostLifecycleMode = "desktop_managed" | "standalone_local_service"
export type ScheduleEnabledStatus = "ENABLED" | "PAUSED"
export type HostHealthStatus = "ONLINE" | "UNKNOWN" | "OFFLINE" | "UNASSIGNED_HOST"
export type MissedRunPolicy = "SKIP" | "CATCH_UP_ONCE" | "MARK_MISSED"
export type WatchState = "WATCHING" | "DEGRADED" | "NOT_WATCHING"
export type LastRunStatus =
  | "NEVER_RUN"
  | "RUNNING"
  | "SUCCEEDED"
  | "FAILED"
  | "STOPPED"
  | "MISSED"
  | "CATCH_UP_ONCE"
  | "MISSED_WRITE_SKIPPED"

export interface DaemonLockFile {
  url: string
  port: number
  pid: number
  mode: HostLifecycleMode
  tokenPath: string
  startedAt: number
  version: string
}

export interface StandaloneLockDiscovery {
  found: boolean
  alive: boolean
  healthy: boolean
  stalePidCleaned: boolean
  upgradeRequired: boolean
  lock: DaemonLockFile | null
  authToken: string | null
  tokenPath: string
  lockPath: string
}

export interface InstalledServiceDescriptor {
  platform: string
  fileName: string
  filePath: string
  helperScriptName?: string | null
  helperScriptPath?: string | null
  content: string
  helperScriptContent?: string | null
  installCommand: string
  uninstallCommand: string
  neverPassesNoAuth: boolean
}

export interface HostLifecycleConfig {
  mode: HostLifecycleMode
  platform: string
  tokenPath: string
  lockPath: string
  supportedModes: string[]
  neverPassesNoAuth: boolean
  descriptorPreview: InstalledServiceDescriptor
}

export interface ImpactedScheduleSummary {
  id: string
  name: string
  activeRun: boolean
  nextRunAt?: number | null
  hostLocation: string
}

export interface QuitImpactSummary {
  mode: HostLifecycleMode
  willKillDaemon: boolean
  daemonRunning: boolean
  activeRunCount: number
  enabledScheduleCount: number
  impactedSchedules: ImpactedScheduleSummary[]
  recommendedAction: "hide_to_tray" | "confirm_quit" | "safe_quit_detached" | string
  summaryMessage: string
}

export interface TauriDaemonSessionAuth {
  url?: string
  port?: number
  running?: boolean
  ready?: boolean
  authToken?: string | null
  authMode?: "tauri" | string
  lifecycleMode?: HostLifecycleMode
}

export interface TauriDaemonHandshakeInfo {
  url?: string
  port?: number
  running?: boolean
  ready?: boolean
  authToken?: string | null
  lifecycleMode?: HostLifecycleMode
  detached?: boolean
  tokenPath?: string | null
  lockPath?: string | null
}

export interface HostRecordView {
  hostId: string
  displayName: string
  hostKind: string
  locationLabel: string
  authorized: boolean
  hostHealthStatus: HostHealthStatus
  lastHeartbeatAt: number
}

export interface ScheduleGovernanceItem {
  scheduleId: string
  name: string
  intervalMs: number
  cronExpr?: string | null
  scheduleEnabledStatus: ScheduleEnabledStatus
  hostHealthStatus: HostHealthStatus
  lastRunStatus: LastRunStatus
  assignedHostId?: string | null
  hostKind?: string | null
  hostLocationLabel: string
  lastHeartbeatAt?: number | null
  hostLeaseEpoch: number
  lastScheduledTickAt: number
  missedRunPolicy: MissedRunPolicy
  writeCapable: boolean
  activeRunId?: string | null
  runHistoryCount: number
}

export interface HostHealthOverview {
  ok: boolean
  checkedAt: number
  watchState: WatchState
  watchLabel: string
  activeWatchPromised: boolean
  onlineHostCount: number
  unknownHostCount: number
  offlineHostCount: number
  hosts: HostRecordView[]
  schedules: ScheduleGovernanceItem[]
}

export interface ScheduleRunItem {
  runId: string
  scheduleId: string
  triggerKey: string
  hostId?: string | null
  hostLeaseEpoch: number
  status: LastRunStatus
  scheduledAt: number
  startedAt: number
  finishedAt: number
  requiresHumanReview: boolean
  summary: string
}

export interface ScheduleRunsResponse {
  ok: boolean
  scheduleId: string
  schedule: ScheduleGovernanceItem
  count: number
  missedCount: number
  pendingHumanReviewCount: number
  runs: ScheduleRunItem[]
}

export interface MigrateScheduleResponse {
  ok: boolean
  scheduleId: string
  previousHostId?: string | null
  targetHostId: string
  fencedLeaseEpoch: number
  hostLeaseEpoch: number
  drainedActiveRunId?: string | null
  migratedAt: number
  schedule: ScheduleGovernanceItem
}

export function hasTauriIpc(): boolean {
  return hasTauriInvoke()
}

export async function invokeGetDaemonSessionToken(): Promise<TauriDaemonSessionAuth | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  try {
    const res = await invoke<TauriDaemonSessionAuth>("get_daemon_session_token")
    if (res && (res.authToken || res.url || typeof res.running === "boolean")) return res
  } catch {
    // Fallback to get_daemon_info for older hosts or test mocks
  }
  const info = await invokeGetDaemonInfoWithToken()
  return info
    ? {
        url: info.url,
        port: info.port,
        running: info.running,
        ready: info.ready,
        authToken: info.authToken,
        authMode: "tauri",
        lifecycleMode: info.lifecycleMode,
      }
    : null
}

export async function invokeRestartDaemon(): Promise<TauriDaemonHandshakeInfo | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<TauriDaemonHandshakeInfo>("restart_daemon")
}

export async function invokeGetDaemonInfoWithToken(): Promise<TauriDaemonHandshakeInfo | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  try {
    return await invoke<TauriDaemonHandshakeInfo>("get_daemon_info")
  } catch {
    return null
  }
}

export async function invokeDiscoverStandaloneDaemonLock(): Promise<StandaloneLockDiscovery | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  try {
    return await invoke<StandaloneLockDiscovery>("discover_standalone_daemon_lock")
  } catch {
    return null
  }
}

export async function invokeGetHostLifecycleMode(): Promise<HostLifecycleConfig | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<HostLifecycleConfig>("get_host_lifecycle_mode")
}

export async function invokeSetHostLifecycleMode(mode: HostLifecycleMode): Promise<HostLifecycleConfig | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<HostLifecycleConfig>("set_host_lifecycle_mode", { mode })
}

export async function invokeGetQuitImpactSummary(): Promise<QuitImpactSummary | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<QuitImpactSummary>("get_quit_impact_summary")
}

export async function invokeInstallStandaloneServiceDescriptor(
  platform?: string,
  installDir?: string,
): Promise<InstalledServiceDescriptor | null> {
  const invoke = getTauriInvoke()
  if (!invoke) return null
  return invoke<InstalledServiceDescriptor>("install_standalone_service_descriptor", {
    ...(platform ? { platform } : {}),
    ...(installDir ? { installDir } : {}),
  })
}

export async function invokeHideMainWindowToTray(): Promise<boolean> {
  const invoke = getTauriInvoke()
  if (!invoke) return false
  await invoke<void>("hide_main_window_to_tray")
  return true
}

export async function invokeConfirmFullQuit(): Promise<boolean> {
  const invoke = getTauriInvoke()
  if (!invoke) return false
  await invoke<void>("confirm_full_quit")
  return true
}

export async function syncLocalDaemonTokenHandshake(
  client: Pick<DesktopDaemonClient, "getTarget" | "setTarget"> & {
    setTauriSessionAuth?: (url: string, token: string) => void
  },
): Promise<HostLifecycleMode | null> {
  if (!hasTauriIpc() || client.getTarget?.().isLocal === false) return null
  const applyAuth = (url: string, token: string) => {
    if (typeof client.setTauriSessionAuth === "function") client.setTauriSessionAuth(url, token)
    else client.setTarget?.(url, token)
  }
  const discovered = await invokeDiscoverStandaloneDaemonLock()
  if (discovered?.found && discovered.alive && discovered.healthy && discovered.lock?.url && discovered.authToken) {
    applyAuth(discovered.lock.url, discovered.authToken)
    return discovered.lock.mode
  }
  const sessionAuth = await invokeGetDaemonSessionToken()
  if (sessionAuth?.url && sessionAuth.authToken) {
    applyAuth(sessionAuth.url, sessionAuth.authToken)
  }
  return sessionAuth?.lifecycleMode ?? null
}

export function isDaemonAuthMismatchError(err: unknown): boolean {
  if (err instanceof HttpStatusError && err.status === 401) return true
  if (err && typeof err === "object" && "status" in err && (err as { status?: number }).status === 401) return true
  const msg = err instanceof Error ? err.message : String(err ?? "")
  return /\b401\b/i.test(msg) || /unauthorized/i.test(msg) || /authorization token/i.test(msg)
}

export function fetchHostHealth(client: Pick<DesktopDaemonClient, "request">): Promise<HostHealthOverview> {
  return client.request<HostHealthOverview>("GET", "/harness/host/health")
}

export function fetchScheduleRuns(
  client: Pick<DesktopDaemonClient, "request">,
  scheduleId: string,
): Promise<ScheduleRunsResponse> {
  return client.request<ScheduleRunsResponse>("GET", `/harness/schedules/${enc(scheduleId)}/runs`)
}

export function reconcileScheduleDowntime(
  client: Pick<DesktopDaemonClient, "request">,
  scheduleId: string,
): Promise<{ ok: boolean; missedTickCount: number; catchUpTriggered: boolean; writeReviewRequired: boolean; schedule: ScheduleGovernanceItem }> {
  return client.request("POST", `/harness/schedules/${enc(scheduleId)}/reconcile`, {})
}

export function migrateScheduleHost(
  client: Pick<DesktopDaemonClient, "request">,
  scheduleId: string,
  targetHostId: string,
): Promise<MigrateScheduleResponse> {
  return client.request<MigrateScheduleResponse>("POST", `/harness/schedules/${enc(scheduleId)}/migrate`, { targetHostId })
}

export function pauseGovernedSchedule(
  client: Pick<DesktopDaemonClient, "request">,
  scheduleId: string,
): Promise<{ ok: boolean; schedule: ScheduleGovernanceItem; preservedRunHistoryCount: number }> {
  return client.request("POST", `/harness/schedules/${enc(scheduleId)}/pause`, {})
}

export function resumeGovernedSchedule(
  client: Pick<DesktopDaemonClient, "request">,
  scheduleId: string,
): Promise<{ ok: boolean; schedule: ScheduleGovernanceItem }> {
  return client.request("POST", `/harness/schedules/${enc(scheduleId)}/resume`, {})
}

export function stopGovernedScheduleRun(
  client: Pick<DesktopDaemonClient, "request">,
  scheduleId: string,
): Promise<{ ok: boolean; stopped: boolean; stoppedRunId?: string | null; schedule: ScheduleGovernanceItem }> {
  return client.request("POST", `/harness/schedules/${enc(scheduleId)}/stop-run`, {})
}

export async function fetchQuitImpactSummary(
  client: Pick<DesktopDaemonClient, "request">,
  fallbackMode: HostLifecycleMode = "desktop_managed",
  locale: "zh-CN" | "en" = "zh-CN",
): Promise<QuitImpactSummary> {
  const nativeSummary = await invokeGetQuitImpactSummary().catch(() => null)
  if (nativeSummary) return nativeSummary
  const isEn = locale === "en"
  if (fallbackMode === "standalone_local_service") {
    return {
      mode: "standalone_local_service",
      willKillDaemon: false,
      daemonRunning: true,
      activeRunCount: 0,
      enabledScheduleCount: 0,
      impactedSchedules: [],
      recommendedAction: "safe_quit_detached",
      summaryMessage: isEn
        ? "Running as a detached standalone service. Quitting the desktop app will not stop the background daemon or scheduled tasks."
        : "当前由本机独立服务托管，退出桌面端不会停止后台守护进程与定时巡检。",
    }
  }
  const res = await client.request<{
    activeRunCount?: number
    enabledScheduleCount?: number
    impactedSchedules?: ImpactedScheduleSummary[]
  }>("GET", "/harness/host/quit-impact").catch(() => ({
    activeRunCount: 0,
    enabledScheduleCount: 0,
    impactedSchedules: [],
  }))
  const impacted = Array.isArray(res.impactedSchedules) ? res.impactedSchedules : []
  const activeRunCount = typeof res.activeRunCount === "number" ? res.activeRunCount : 0
  const enabledScheduleCount = typeof res.enabledScheduleCount === "number" ? res.enabledScheduleCount : impacted.length
  const hasImpact = activeRunCount > 0 || enabledScheduleCount > 0
  return {
    mode: "desktop_managed",
    willKillDaemon: true,
    daemonRunning: true,
    activeRunCount,
    enabledScheduleCount,
    impactedSchedules: impacted,
    recommendedAction: hasImpact ? "hide_to_tray" : "confirm_quit",
    summaryMessage: hasImpact
      ? (isEn
        ? `Full quit will stop ${activeRunCount} active run(s) and take ${enabledScheduleCount} enabled schedule(s) offline.`
        : `完全退出将中断 ${activeRunCount} 个运行中任务，并使 ${enabledScheduleCount} 个已启用定时任务离线。`)
      : (isEn
        ? "Full quit will stop the desktop-managed local daemon."
        : "完全退出将停止桌面托管的本机守护进程。"),
  }
}
