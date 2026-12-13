import { AlertTriangle, ArrowRightLeft, FileCode2, Pause, Play, RefreshCw, Server, ShieldCheck, Square } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import {
  fetchHostHealth, fetchQuitImpactSummary, fetchScheduleRuns, hasTauriIpc, invokeConfirmFullQuit,
  invokeGetHostLifecycleMode, invokeHideMainWindowToTray, invokeInstallStandaloneServiceDescriptor,
  invokeSetHostLifecycleMode, isDaemonAuthMismatchError, migrateScheduleHost, pauseGovernedSchedule,
  reconcileScheduleDowntime, resumeGovernedSchedule, stopGovernedScheduleRun, syncLocalDaemonTokenHandshake,
  type HostHealthOverview, type HostHealthStatus, type HostLifecycleConfig, type HostLifecycleMode,
  type InstalledServiceDescriptor, type LastRunStatus, type QuitImpactSummary,
  type ScheduleEnabledStatus, type ScheduleGovernanceItem, type ScheduleRunsResponse,
} from "@/api/hostLifecycleClient"
import {
  EmptyDashedBox, SETTINGS_BTN_CLS, SETTINGS_CARD_CLS, SETTINGS_DIVIDE_CARD_CLS,
  SettingsAlert, SettingsRow, SettingsSectionHeader, toErrMsg,
} from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { getHostLifecycleCopy, type HostLifecycleLocale } from "@/i18n/hostLifecycleLocales"
import { cn } from "@/lib/utils"

export interface HostLifecyclePanelProps {
  client: DesktopDaemonClient
  connected?: boolean
  activeLocale: HostLifecycleLocale
  onToast?: (message: string) => void
  initialOverview?: HostHealthOverview | null
  initialLifecycleConfig?: HostLifecycleConfig | null
}

const BADGE_BASE = "inline-flex items-center gap-1 rounded-[var(--ai4j-radius-sm)] border px-2 py-0.5 text-[12px] font-medium whitespace-nowrap"
const TONE_GREEN = "border-[var(--radix-green-6)] bg-[var(--radix-green-3)] text-[var(--radix-green-11)]"
const TONE_AMBER = "border-[var(--radix-amber-6)] bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)]"
const TONE_RED = "border-[var(--radix-red-6)] bg-[var(--radix-red-3)] text-[var(--radix-red-11)]"
const TONE_NEUTRAL = "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]"
const TONE_ACCENT = "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent-text)]"

function formatTs(ts?: number | null): string {
  if (!ts || ts <= 0) return "—"
  const d = new Date(ts)
  const pad = (n: number) => String(n).padStart(2, "0")
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

function scheduleBadgeTone(status: ScheduleEnabledStatus): string {
  return status === "ENABLED" ? TONE_ACCENT : TONE_NEUTRAL
}

function hostHealthTone(status: HostHealthStatus): string {
  if (status === "ONLINE") return TONE_GREEN
  if (status === "UNKNOWN") return TONE_AMBER
  return TONE_RED
}

function lastRunTone(status: LastRunStatus): string {
  if (status === "SUCCEEDED" || status === "CATCH_UP_ONCE") return TONE_GREEN
  if (status === "RUNNING") return TONE_ACCENT
  if (status === "MISSED" || status === "MISSED_WRITE_SKIPPED" || status === "STOPPED") return TONE_AMBER
  if (status === "FAILED") return TONE_RED
  return TONE_NEUTRAL
}

export function HostLifecyclePanel({
  client,
  connected = true,
  activeLocale,
  onToast,
  initialOverview = null,
  initialLifecycleConfig = null,
}: HostLifecyclePanelProps) {
  const copy = useMemo(() => getHostLifecycleCopy(activeLocale), [activeLocale])
  const [mode, setMode] = useState<HostLifecycleMode>(initialLifecycleConfig?.mode ?? "desktop_managed")
  const [overview, setOverview] = useState<HostHealthOverview | null>(initialOverview)
  const [loading, setLoading] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [authMismatch, setAuthMismatch] = useState(false)
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [descriptor, setDescriptor] = useState<InstalledServiceDescriptor | null>(
    initialLifecycleConfig?.descriptorPreview ?? null,
  )
  const [selectedScheduleId, setSelectedScheduleId] = useState<string | null>(null)
  const [runsData, setRunsData] = useState<ScheduleRunsResponse | null>(null)
  const [runsLoading, setRunsLoading] = useState(false)
  const [migrateTargetSchedule, setMigrateTargetSchedule] = useState<ScheduleGovernanceItem | null>(null)
  const [migrateHostId, setMigrateHostId] = useState<string>("")
  const [quitDialogOpen, setQuitDialogOpen] = useState(false)
  const [quitSummary, setQuitSummary] = useState<QuitImpactSummary | null>(null)

  const runBusy = async (key: string, fn: () => Promise<void>) => {
    setBusyKey(key)
    setErrorMsg(null)
    try { await fn() } catch (err) { setErrorMsg(toErrMsg(err)) } finally { setBusyKey(null) }
  }

  const loadAll = useCallback(async () => {
    if (!connected) return
    setLoading(true)
    setErrorMsg(null)
    try {
      const [cfg, health] = await Promise.all([
        hasTauriIpc() ? invokeGetHostLifecycleMode().catch(() => null) : Promise.resolve(null),
        fetchHostHealth(client),
      ])
      if (cfg) {
        setMode(cfg.mode)
        setDescriptor(cfg.descriptorPreview)
      }
      setOverview(health)
      setAuthMismatch(false)
    } catch (err) {
      if (isDaemonAuthMismatchError(err)) setAuthMismatch(true)
      setErrorMsg(toErrMsg(err))
    } finally {
      setLoading(false)
    }
  }, [client, connected])

  useEffect(() => {
    if (!initialOverview && connected) void loadAll()
  }, [connected, initialOverview, loadAll])

  const handleModeChange = (nextMode: HostLifecycleMode) => runBusy("mode", async () => {
    if (hasTauriIpc()) {
      const updated = await invokeSetHostLifecycleMode(nextMode)
      if (updated) { setMode(updated.mode); setDescriptor(updated.descriptorPreview) }
      else setMode(nextMode)
    } else setMode(nextMode)
    onToast?.(nextMode === "standalone_local_service" ? copy.modeStandaloneService : copy.modeDesktopManaged)
  })

  const handleInstallDescriptor = () => runBusy("descriptor", async () => {
    const installed = await invokeInstallStandaloneServiceDescriptor()
    if (installed) { setDescriptor(installed); onToast?.(copy.descriptorInstalledToast) }
  })

  const handleOpenRuns = async (scheduleId: string) => {
    setSelectedScheduleId(scheduleId)
    setRunsLoading(true)
    setErrorMsg(null)
    try { setRunsData(await fetchScheduleRuns(client, scheduleId)) }
    catch (err) { setErrorMsg(toErrMsg(err)) }
    finally { setRunsLoading(false) }
  }

  const handleReconcile = (scheduleId: string) => runBusy(`reconcile:${scheduleId}`, async () => {
    await reconcileScheduleDowntime(client, scheduleId)
    await loadAll()
    if (selectedScheduleId === scheduleId) setRunsData(await fetchScheduleRuns(client, scheduleId))
  })

  const handleTogglePause = (item: ScheduleGovernanceItem) => runBusy(`toggle:${item.scheduleId}`, async () => {
    if (item.scheduleEnabledStatus === "ENABLED") await pauseGovernedSchedule(client, item.scheduleId)
    else await resumeGovernedSchedule(client, item.scheduleId)
    await loadAll()
  })

  const handleStopActiveRun = (scheduleId: string) => runBusy(`stop:${scheduleId}`, async () => {
    await stopGovernedScheduleRun(client, scheduleId)
    await loadAll()
  })

  const eligibleTargetHosts = useMemo(() => {
    if (!overview || !migrateTargetSchedule) return []
    return overview.hosts.filter(
      (h) => h.authorized && h.hostHealthStatus === "ONLINE" && h.hostId !== migrateTargetSchedule.assignedHostId,
    )
  }, [migrateTargetSchedule, overview])

  const openMigrateDialog = (item: ScheduleGovernanceItem) => {
    setMigrateTargetSchedule(item)
    const firstOnline = (overview?.hosts ?? []).find(
      (h) => h.authorized && h.hostHealthStatus === "ONLINE" && h.hostId !== item.assignedHostId,
    )
    setMigrateHostId(firstOnline?.hostId ?? "")
  }

  const confirmMigration = () => runBusy(`migrate:${migrateTargetSchedule?.scheduleId ?? ""}`, async () => {
    if (!migrateTargetSchedule || !migrateHostId) return
    await migrateScheduleHost(client, migrateTargetSchedule.scheduleId, migrateHostId)
    setMigrateTargetSchedule(null)
    await loadAll()
  })

  const handleRehandshake = () => runBusy("rehandshake", async () => {
    const syncedMode = await syncLocalDaemonTokenHandshake(client)
    if (syncedMode) setMode(syncedMode)
    await loadAll()
  })

  const handleCheckQuitImpact = () => runBusy("quit-impact", async () => {
    setQuitSummary(await fetchQuitImpactSummary(client, mode, activeLocale))
    setQuitDialogOpen(true)
  })

  const handleHideToTray = async () => {
    setQuitDialogOpen(false)
    if (hasTauriIpc()) await invokeHideMainWindowToTray().catch((err) => setErrorMsg(toErrMsg(err)))
  }

  const handleConfirmQuit = async () => {
    setQuitDialogOpen(false)
    if (hasTauriIpc()) await invokeConfirmFullQuit().catch((err) => setErrorMsg(toErrMsg(err)))
  }

  const watchBadge = useMemo(() => {
    const state = overview?.watchState ?? "NOT_WATCHING"
    if (state === "WATCHING") return { text: copy.watchWatching, cls: TONE_GREEN }
    if (state === "DEGRADED") return { text: copy.watchDegraded, cls: TONE_AMBER }
    return { text: copy.watchNotWatching, cls: TONE_RED }
  }, [copy, overview])

  const scheduleStatusText = (s: ScheduleEnabledStatus) => (s === "ENABLED" ? copy.statusEnabled : copy.statusPaused)
  const hostHealthText = (s: HostHealthStatus) =>
    s === "ONLINE" ? copy.healthOnline : s === "UNKNOWN" ? copy.healthUnknown : s === "OFFLINE" ? copy.healthOffline : copy.healthUnassigned
  const lastRunText = (s: LastRunStatus) => {
    const map: Record<LastRunStatus, string> = {
      NEVER_RUN: copy.runNever,
      RUNNING: copy.runRunning,
      SUCCEEDED: copy.runSucceeded,
      FAILED: copy.runFailed,
      STOPPED: copy.runStopped,
      MISSED: copy.runMissed,
      CATCH_UP_ONCE: copy.runCatchUpOnce,
      MISSED_WRITE_SKIPPED: copy.runMissedWriteSkipped,
    }
    return map[s] ?? s
  }

  return (
    <div data-testid="host-lifecycle-panel" className="flex flex-col gap-5">
      <SettingsSectionHeader
        icon={<Server className="h-4 w-4 text-[var(--ai4j-text-muted)]" />}
        title={copy.sectionTitle}
        actions={
          <div className="flex items-center gap-2">
            <Button type="button" variant="outline" size="sm" data-testid="host-check-quit-impact" disabled={busyKey === "quit-impact"} onClick={() => void handleCheckQuitImpact()}>
              {copy.quitImpactBtn}
            </Button>
            <Button type="button" variant="outline" size="sm" data-testid="host-refresh-btn" disabled={loading} onClick={() => void loadAll()}>
              <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
              <span>{copy.refreshBtn}</span>
            </Button>
          </div>
        }
      />

      {authMismatch && (
        <SettingsAlert tone="danger" testId="host-auth-mismatch-alert" action={<Button type="button" variant="outline" size="sm" data-testid="host-rehandshake-btn" disabled={busyKey === "rehandshake"} onClick={() => void handleRehandshake()}>{copy.authMismatchAction}</Button>}>
          {copy.authMismatchTitle}
        </SettingsAlert>
      )}
      {errorMsg && !authMismatch && <SettingsAlert tone="danger" testId="host-lifecycle-error">{errorMsg}</SettingsAlert>}

      <div className={SETTINGS_DIVIDE_CARD_CLS}>
        <SettingsRow
          testId="host-watch-state-row"
          title={copy.watchStateLabel}
          badge={<span data-testid="host-watch-state-badge" className={cn(BADGE_BASE, watchBadge.cls)}>{watchBadge.text}</span>}
          control={
            <span className={cn(BADGE_BASE, TONE_ACCENT)}>
              <ShieldCheck className="h-3.5 w-3.5" />
              <span>{copy.tokenSecurityBadge}</span>
            </span>
          }
        />
        <SettingsRow
          testId="host-mode-selector-row"
          title={copy.modeLabel}
          control={
            <SegmentedControl<HostLifecycleMode>
              size="sm"
              disabled={busyKey === "mode"}
              value={mode}
              onValueChange={(next) => void handleModeChange(next)}
              options={[
                { value: "desktop_managed", label: copy.modeDesktopManaged },
                { value: "standalone_local_service", label: copy.modeStandaloneService },
              ]}
            />
          }
        />
        {descriptor && (
          <SettingsRow
            testId="host-descriptor-row"
            icon={<FileCode2 className="h-4 w-4 text-[var(--ai4j-text-muted)]" />}
            title={copy.descriptorTitle}
            badge={<span className={cn(BADGE_BASE, TONE_NEUTRAL, "font-mono")}>{descriptor.platform} · {descriptor.fileName}</span>}
            control={
              hasTauriIpc() ? (
                <Button type="button" variant="outline" size="sm" data-testid="host-install-descriptor-btn" disabled={busyKey === "descriptor"} onClick={() => void handleInstallDescriptor()}>
                  {copy.descriptorInstallBtn}
                </Button>
              ) : undefined
            }
          >
            <div className="mt-3 flex flex-col gap-2">
              <div className="text-[12px] font-medium text-[var(--ai4j-text-muted)]">{copy.descriptorInstallCmdLabel}</div>
              <pre className="overflow-x-auto rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-3 py-2 font-mono text-[12px] text-[var(--ai4j-text-primary)]">
                {descriptor.installCommand}
              </pre>
            </div>
          </SettingsRow>
        )}
      </div>

      <div className="flex flex-col gap-2">
        <h3 className="px-1 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{copy.schedulesTitle}</h3>
        {!overview || overview.schedules.length === 0 ? (
          <EmptyDashedBox>{copy.schedulesEmpty}</EmptyDashedBox>
        ) : (
          <div data-testid="host-schedules-list" className={SETTINGS_DIVIDE_CARD_CLS}>
            {overview.schedules.map((item) => (
              <div key={item.scheduleId} data-testid={`host-schedule-row-${item.scheduleId}`} className="flex flex-col gap-3 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <div className="flex min-w-[200px] flex-1 flex-col gap-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{item.name}</span>
                      <span className={cn(BADGE_BASE, item.writeCapable ? TONE_AMBER : TONE_NEUTRAL)}>
                        {item.writeCapable ? copy.writeCapableBadge : copy.readOnlyBadge}
                      </span>
                      <span className="font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]">
                        {copy.leaseEpochPrefix} #{item.hostLeaseEpoch}
                      </span>
                    </div>
                    <div className="flex flex-wrap items-center gap-3 text-[12px] text-[var(--ai4j-text-muted)]">
                      <span data-testid={`schedule-location-${item.scheduleId}`}>{item.hostLocationLabel}</span>
                      <span className="font-mono tabular-nums">
                        {copy.heartbeatPrefix}{copy.colon}{item.lastHeartbeatAt ? formatTs(item.lastHeartbeatAt) : copy.heartbeatNever}
                      </span>
                      <span className="font-mono">{copy.policyPrefix}{copy.colon}{item.missedRunPolicy}</span>
                    </div>
                  </div>
                  <div className="flex flex-wrap items-center gap-2">
                    <span data-testid={`badge-enabled-${item.scheduleId}`} className={cn(BADGE_BASE, scheduleBadgeTone(item.scheduleEnabledStatus))}>
                      {copy.colScheduleStatus}{copy.colon}{scheduleStatusText(item.scheduleEnabledStatus)}
                    </span>
                    <span data-testid={`badge-health-${item.scheduleId}`} className={cn(BADGE_BASE, hostHealthTone(item.hostHealthStatus))}>
                      {copy.colHostHealth}{copy.colon}{hostHealthText(item.hostHealthStatus)}
                    </span>
                    <span data-testid={`badge-lastrun-${item.scheduleId}`} className={cn(BADGE_BASE, lastRunTone(item.lastRunStatus))}>
                      {copy.colLastRun}{copy.colon}{lastRunText(item.lastRunStatus)}
                    </span>
                  </div>
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <button type="button" data-testid={`schedule-toggle-${item.scheduleId}`} className={SETTINGS_BTN_CLS} disabled={busyKey === `toggle:${item.scheduleId}`} onClick={() => void handleTogglePause(item)}>
                    {item.scheduleEnabledStatus === "ENABLED" ? <Pause className="h-3.5 w-3.5" /> : <Play className="h-3.5 w-3.5" />}
                    <span>{item.scheduleEnabledStatus === "ENABLED" ? copy.actionPause : copy.actionResume}</span>
                  </button>
                  {item.activeRunId && (
                    <button type="button" data-testid={`schedule-stop-${item.scheduleId}`} className={SETTINGS_BTN_CLS} disabled={busyKey === `stop:${item.scheduleId}`} onClick={() => void handleStopActiveRun(item.scheduleId)}>
                      <Square className="h-3.5 w-3.5" />
                      <span>{copy.actionStopRun}</span>
                    </button>
                  )}
                  <button type="button" data-testid={`schedule-migrate-${item.scheduleId}`} className={SETTINGS_BTN_CLS} onClick={() => openMigrateDialog(item)}>
                    <ArrowRightLeft className="h-3.5 w-3.5" />
                    <span>{copy.actionMigrate}</span>
                  </button>
                  <button type="button" data-testid={`schedule-runs-${item.scheduleId}`} className={SETTINGS_BTN_CLS} onClick={() => void handleOpenRuns(item.scheduleId)}>
                    <span>{copy.actionRuns} ({item.runHistoryCount})</span>
                  </button>
                  <button type="button" data-testid={`schedule-reconcile-${item.scheduleId}`} className={SETTINGS_BTN_CLS} disabled={busyKey === `reconcile:${item.scheduleId}`} onClick={() => void handleReconcile(item.scheduleId)}>
                    <span>{copy.actionReconcile}</span>
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>

      {selectedScheduleId && (
        <div data-testid="missed-run-ledger-card" className={cn(SETTINGS_CARD_CLS, "flex flex-col gap-3 p-4")}>
          <div className="flex items-center justify-between gap-2">
            <h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{copy.runsTableTitle}</h3>
            <span className="font-mono text-[12px] text-[var(--ai4j-text-muted)]">{selectedScheduleId}</span>
          </div>
          {runsLoading ? (
            <div className="py-4 text-center text-[12px] text-[var(--ai4j-text-muted)]">...</div>
          ) : !runsData || runsData.runs.length === 0 ? (
            <EmptyDashedBox>{copy.runsEmpty}</EmptyDashedBox>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full border-collapse text-left text-[12px]">
                <thead>
                  <tr className="border-b border-[var(--ai4j-border-default)] text-[var(--ai4j-text-muted)]">
                    <th className="py-2 pr-3 font-medium">{copy.runsColStatus}</th>
                    <th className="py-2 pr-3 font-medium">{copy.runsColScheduled}</th>
                    <th className="py-2 pr-3 font-medium">{copy.runsColHost}</th>
                    <th className="py-2 font-medium">{copy.runsColSummary}</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[var(--ai4j-border-subtle)]">
                  {runsData.runs.map((r) => (
                    <tr key={r.runId} data-testid={`missed-run-row-${r.status}`}>
                      <td className="py-2 pr-3">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className={cn(BADGE_BASE, lastRunTone(r.status))}>{lastRunText(r.status)}</span>
                          {r.requiresHumanReview && <span className={cn(BADGE_BASE, TONE_RED)}>{copy.humanReviewRequired}</span>}
                        </div>
                      </td>
                      <td className="py-2 pr-3 font-mono tabular-nums text-[var(--ai4j-text-secondary)]">{formatTs(r.scheduledAt)}</td>
                      <td className="py-2 pr-3 font-mono text-[var(--ai4j-text-secondary)]">{r.hostId || "—"} #{r.hostLeaseEpoch}</td>
                      <td className="py-2 text-[var(--ai4j-text-primary)]">{r.summary}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      <Dialog open={migrateTargetSchedule !== null} onOpenChange={(open) => { if (!open) setMigrateTargetSchedule(null) }}>
        <DialogContent data-testid="migrate-host-dialog">
          <DialogHeader>
            <DialogTitle>{copy.migrateDialogTitle}</DialogTitle>
            <DialogDescription>{copy.migrateDialogDesc}</DialogDescription>
          </DialogHeader>
          <div className="mt-3 flex flex-col gap-3">
            {eligibleTargetHosts.length === 0 ? (
              <SettingsAlert tone="warning">{copy.migrateNoOnlineHost}</SettingsAlert>
            ) : (
              <label className="flex flex-col gap-1.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
                <span>{copy.migrateTargetLabel}</span>
                <select
                  data-testid="migrate-host-select"
                  value={migrateHostId}
                  onChange={(e) => setMigrateHostId(e.target.value)}
                  className="h-9 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 text-[14px] text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-accent)]"
                >
                  {eligibleTargetHosts.map((h) => (
                    <option key={h.hostId} value={h.hostId}>
                      {h.displayName}{copy.openParen}{h.locationLabel}{copy.closeParen}
                    </option>
                  ))}
                </select>
              </label>
            )}
          </div>
          <DialogFooter>
            <Button type="button" variant="outline" size="sm" onClick={() => setMigrateTargetSchedule(null)}>
              {copy.migrateCancelBtn}
            </Button>
            <Button type="button" variant="primary" size="sm" data-testid="migrate-host-confirm" disabled={!migrateHostId || eligibleTargetHosts.length === 0} onClick={() => void confirmMigration()}>
              {copy.migrateConfirmBtn}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={quitDialogOpen} onOpenChange={setQuitDialogOpen}>
        <DialogContent data-testid="quit-impact-dialog">
          <DialogHeader>
            <DialogTitle className="flex items-center gap-2">
              <AlertTriangle className="h-4 w-4 text-[var(--radix-amber-11)]" />
              <span>{copy.quitDialogTitle}</span>
            </DialogTitle>
            <DialogDescription>{quitSummary?.summaryMessage ?? copy.quitSafeDetachedMsg}</DialogDescription>
          </DialogHeader>
          {quitSummary && (
            <div className="mt-3 flex flex-col gap-2 text-[12px] text-[var(--ai4j-text-secondary)]">
              <div className="flex items-center justify-between rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                <span>{copy.quitImpactActiveRuns}</span>
                <span className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">{quitSummary.activeRunCount}</span>
              </div>
              <div className="flex items-center justify-between rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                <span>{copy.quitImpactSchedules}</span>
                <span className="font-mono font-semibold tabular-nums text-[var(--ai4j-text-primary)]">{quitSummary.enabledScheduleCount}</span>
              </div>
              {quitSummary.impactedSchedules.length > 0 && (
                <div data-testid="quit-impacted-schedules-list" className="mt-1 flex flex-col gap-1.5 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5">
                  <div className="text-[12px] font-medium text-[var(--ai4j-text-muted)]">{copy.quitImpactedListTitle}</div>
                  {quitSummary.impactedSchedules.map((sched) => (
                    <div key={sched.id} data-testid={`quit-impacted-item-${sched.id}`} className="flex items-center justify-between gap-2 text-[12px]">
                      <span className="truncate font-medium text-[var(--ai4j-text-primary)]">{sched.name}</span>
                      <div className="flex shrink-0 items-center gap-1.5">
                        {sched.activeRun && <span className={cn(BADGE_BASE, TONE_AMBER)}>{copy.quitActiveRunBadge}</span>}
                        <span className="text-[var(--ai4j-text-muted)]">{sched.hostLocation}</span>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
          <DialogFooter>
            {hasTauriIpc() ? (
              <>
                <Button type="button" variant="outline" size="sm" onClick={() => setQuitDialogOpen(false)}>
                  {copy.quitDialogCancelBtn}
                </Button>
                {quitSummary?.willKillDaemon && (
                  <Button type="button" variant="outline" size="sm" data-testid="quit-impact-hide-tray" onClick={() => void handleHideToTray()}>
                    {copy.quitDialogHideTrayBtn}
                  </Button>
                )}
                <Button
                  type="button"
                  variant={quitSummary?.willKillDaemon ? "destructive" : "primary"}
                  size="sm"
                  data-testid="quit-impact-confirm"
                  className={quitSummary?.willKillDaemon ? "bg-[var(--radix-red-solid)] text-white hover:bg-[var(--radix-red-solid-hover)]" : undefined}
                  onClick={() => void handleConfirmQuit()}
                >
                  {copy.quitDialogConfirmBtn}
                </Button>
              </>
            ) : (
              <Button type="button" variant="primary" size="sm" data-testid="quit-impact-confirm" onClick={() => setQuitDialogOpen(false)}>
                {copy.quitDialogDismissBtn}
              </Button>
            )}
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
