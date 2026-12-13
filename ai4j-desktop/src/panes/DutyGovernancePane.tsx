import { Database, KeyRound, Loader2, Moon, PauseCircle, PlayCircle, RefreshCw, RotateCcw, ShieldAlert, ShieldCheck, Trash2 } from "lucide-react"
import type { TFunction } from "i18next"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  createNativeHaClient,
  type DelegatedExecutionTokenRecord,
  type DutyStatusSnapshot,
  type NativeHaClient,
  type StorageStatusSnapshot,
} from "@/api/nativeHaClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"

export interface DutyGovernancePaneProps {
  client?: DesktopDaemonClient
  haClient?: NativeHaClient
  hideTitle?: boolean
  initialDuty?: DutyStatusSnapshot | null
  initialDelegations?: DelegatedExecutionTokenRecord[]
  initialStorage?: StorageStatusSnapshot | null
  onToast?: (msg: string) => void
}

export function formatDelegationExpiry(expiresAtEpochMs: number | undefined, t: TFunction, nowMs = Date.now()): string {
  if (!expiresAtEpochMs || expiresAtEpochMs <= 0) return "—"
  const diffMs = expiresAtEpochMs - nowMs
  if (diffMs <= 0) return t("ade.dutyExpired")
  const diffMin = Math.max(1, Math.round(diffMs / 60_000))
  if (diffMin < 60) return t("ade.dutyExpiresInMinutes", { count: diffMin })
  const diffHours = Math.round(diffMin / 60)
  if (diffHours < 24) return t("ade.dutyExpiresInHours", { count: diffHours })
  return t("ade.dutyExpiresInDays", { count: Math.round(diffHours / 24) })
}

function formatBytes(bytes?: number): string {
  if (!bytes || bytes <= 0) return "0 B"
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

function formatTokens(n?: number): string {
  const v = n ?? 0
  if (v >= 1_000_000) return `${(v / 1_000_000).toFixed(1)}M`
  if (v >= 1_000) return `${(v / 1_000).toFixed(1)}k`
  return String(v)
}

export function DutyGovernancePane({
  client,
  haClient: injectedHaClient,
  hideTitle = false,
  initialDuty = null,
  initialDelegations,
  initialStorage = null,
  onToast,
}: DutyGovernancePaneProps) {
  const { t } = useTranslation()
  const ha = useMemo(() => injectedHaClient ?? (client ? createNativeHaClient(client) : null), [client, injectedHaClient])

  const [duty, setDuty] = useState<DutyStatusSnapshot | null>(initialDuty)
  const [delegations, setDelegations] = useState<DelegatedExecutionTokenRecord[]>(initialDelegations ?? [])
  const [storage, setStorage] = useState<StorageStatusSnapshot | null>(initialStorage)
  const [pauseReason, setPauseReason] = useState("")
  const [capDraft, setCapDraft] = useState({
    runs: String(initialDuty?.policy?.globalMaxRunsPerDay ?? 50),
    cost: String(initialDuty?.policy?.globalMaxCostUsdPerDay ?? 10),
  })
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const syncCapDraft = (snap: DutyStatusSnapshot | null) => {
    if (!snap?.policy) return
    setCapDraft({
      runs: String(snap.policy.globalMaxRunsPerDay ?? 50),
      cost: String(snap.policy.globalMaxCostUsdPerDay ?? 10),
    })
  }

  const refresh = useCallback(async () => {
    if (!ha) return
    setBusy("refresh")
    setError(null)
    try {
      const [d, del, st] = await Promise.all([
        ha.getDutyStatus(),
        ha.listDelegations(),
        ha.getStorageStatus(),
      ])
      setDuty(d)
      syncCapDraft(d)
      setDelegations(del)
      setStorage(st)
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(null)
    }
  }, [ha])

  useEffect(() => {
    if (!ha || initialDuty !== null || initialDelegations !== undefined || initialStorage !== null) return
    void refresh()
  }, [ha, initialDuty, initialDelegations, initialStorage, refresh])

  const runOp = async (key: string, fn: () => Promise<void>) => {
    setBusy(key)
    setError(null)
    try {
      await fn()
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(null)
    }
  }

  const isPaused = Boolean(duty?.globalPaused)

  const handleToggleKillSwitch = () =>
    void runOp("kill-switch", async () => {
      if (!ha) return
      if (isPaused) {
        const res = await ha.resumeAllDuty(pauseReason.trim() || undefined)
        if (res.status) setDuty(res.status)
        else setDuty((prev) => (prev ? { ...prev, globalPaused: false, globalPauseReason: null } : prev))
        onToast?.(t("ade.dutyResumedToast"))
      } else {
        const res = await ha.pauseAllDuty(pauseReason.trim() || undefined)
        if (res.status) setDuty(res.status)
        else setDuty((prev) => (prev ? { ...prev, globalPaused: true, globalPauseReason: pauseReason.trim() || "Owner pause" } : prev))
        onToast?.(t("ade.dutyPausedToast"))
      }
      setPauseReason("")
    })

  const handleSavePolicy = () =>
    void runOp("policy", async () => {
      if (!ha) return
      const runs = Math.max(0, Math.floor(Number(capDraft.runs) || 0))
      const cost = Math.max(0, Number(capDraft.cost) || 0)
      const res = await ha.updateDutyPolicy({ globalMaxRunsPerDay: runs, globalMaxCostUsdPerDay: cost })
      if (res.status) {
        setDuty(res.status)
        syncCapDraft(res.status)
      }
      onToast?.(t("ade.dutyPolicySavedToast"))
    })

  const handleResetCircuit = (scheduleId: string) =>
    void runOp(`circuit:${scheduleId}`, async () => {
      if (!ha) return
      const res = await ha.resetDutyCircuit(scheduleId, "Reset via Studio")
      if (res.status) setDuty(res.status)
      onToast?.(t("ade.dutyCircuitResetToast"))
    })

  const handleRevokeDelegation = (tokenId: string) =>
    void runOp(`revoke:${tokenId}`, async () => {
      if (!ha) return
      await ha.revokeDelegation(tokenId, "Revoked by owner")
      setDelegations((prev) => prev.filter((d) => d.tokenId !== tokenId))
      onToast?.(t("ade.dutyRevokedToast"))
    })

  const usage = duty?.globalUsageToday
  const policy = duty?.policy
  const schedules = duty?.schedules ?? []
  const quiet = policy?.quietHours

  return (
    <div data-testid="duty-governance-pane" className="flex h-full min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      {!hideTitle && (
        <header className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-2.5">
          <div className="flex min-w-0 items-center gap-2">
            {isPaused ? (
              <ShieldAlert className="h-4 w-4 shrink-0 text-[var(--ai4j-danger)]" />
            ) : (
              <ShieldCheck className="h-4 w-4 shrink-0 text-[var(--ai4j-success)]" />
            )}
            <h2 className="truncate text-[14px] font-semibold">{t("ade.dutyTitle")}</h2>
          </div>
          <Button size="icon-sm" variant="ghost" disabled={!ha || busy !== null} onClick={() => void refresh()} aria-label={t("common.refresh")}>
            <RefreshCw className={cn("h-3.5 w-3.5", busy === "refresh" && "animate-spin")} />
          </Button>
        </header>
      )}

      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-4 text-xs">
        {error && (
          <div role="alert" className="rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[var(--ai4j-danger)]">
            {error}
          </div>
        )}

        <section
          data-testid="duty-kill-switch-card"
          data-duty-state={isPaused ? "paused" : "active"}
          className={cn(
            "flex flex-wrap items-center justify-between gap-3 rounded-xl border p-4",
            isPaused
              ? "border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)]/70"
              : "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)]/50",
          )}
        >
          <div className="min-w-0 space-y-1">
            <div className="flex items-center gap-2">
              <span className={cn("h-2.5 w-2.5 shrink-0 rounded-full", isPaused ? "bg-[var(--ai4j-danger-solid)]" : "bg-[var(--ai4j-success-solid)]")} />
              <span data-testid="duty-state-label" className="text-[14px] font-semibold">
                {t(isPaused ? "ade.dutyStatePaused" : "ade.dutyStateActive")}
              </span>
            </div>
            {isPaused && duty?.globalPauseReason && (
              <div className="font-mono text-[var(--ai4j-danger)]">{duty.globalPauseReason}</div>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <Input
              value={pauseReason}
              onChange={(e) => setPauseReason(e.target.value)}
              placeholder={t("ade.dutyPauseReasonPlaceholder")}
              className="h-8 w-40 text-xs"
            />
            <Button
              size="sm"
              variant={isPaused ? "primary" : "destructive"}
              data-testid="duty-kill-switch-btn"
              disabled={!ha || busy !== null}
              onClick={handleToggleKillSwitch}
            >
              {busy === "kill-switch" ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : isPaused ? (
                <PlayCircle className="h-3.5 w-3.5" />
              ) : (
                <PauseCircle className="h-3.5 w-3.5" />
              )}
              <span>{t(isPaused ? "ade.dutyKillSwitchResume" : "ade.dutyKillSwitchPause")}</span>
            </Button>
            {hideTitle && (
              <Button size="icon-sm" variant="ghost" disabled={!ha || busy !== null} onClick={() => void refresh()} aria-label={t("common.refresh")}>
                <RefreshCw className={cn("h-3.5 w-3.5", busy === "refresh" && "animate-spin")} />
              </Button>
            )}
          </div>
        </section>

        <section className="grid [grid-template-columns:repeat(auto-fit,minmax(148px,1fr))] gap-2.5">
          <div className="min-w-0 overflow-hidden rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="truncate text-[var(--ai4j-text-muted)]">{t("ade.dutyMetricRuns")}</div>
            <div data-testid="duty-runs-metric" className="mt-1 truncate font-mono text-[14px] font-semibold tabular-nums">
              {usage?.runs ?? 0}/{policy?.globalMaxRunsPerDay ?? 0}
            </div>
          </div>
          <div className="min-w-0 overflow-hidden rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="truncate text-[var(--ai4j-text-muted)]">{t("ade.dutyMetricTokens")}</div>
            <div className="mt-1 truncate font-mono text-[14px] font-semibold tabular-nums">
              {formatTokens(usage?.tokens)}/{formatTokens(policy?.globalMaxTokensPerDay)}
            </div>
          </div>
          <div className="min-w-0 overflow-hidden rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="truncate text-[var(--ai4j-text-muted)]">{t("ade.dutyMetricCost")}</div>
            <div className="mt-1 truncate font-mono text-[14px] font-semibold tabular-nums">
              ${(usage?.costUsd ?? 0).toFixed(2)}/${(policy?.globalMaxCostUsdPerDay ?? 0).toFixed(2)}
            </div>
          </div>
          <div className="min-w-0 overflow-hidden rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div className="truncate text-[var(--ai4j-text-muted)]">{t("ade.dutyMetricCircuits")}</div>
            <div className={cn("mt-1 truncate font-mono text-[14px] font-semibold tabular-nums", (duty?.openCircuitsCount ?? 0) > 0 && "text-[var(--ai4j-danger)]")}>
              {duty?.openCircuitsCount ?? 0}
            </div>
          </div>
        </section>

        <section className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-4 py-3">
          <div className="flex items-center gap-2">
            <Moon className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span className="font-medium">{t("ade.dutyQuietHours")}</span>
            <span className="font-mono tabular-nums text-[var(--ai4j-text-secondary)]">
              {quiet?.enabled ? `${String(quiet.startHour).padStart(2, "0")}:00–${String(quiet.endHour).padStart(2, "0")}:00` : "—"}
            </span>
            <Badge variant={duty?.quietNow ? "amber" : "outline"}>{t(duty?.quietNow ? "ade.dutyQuietNow" : "ade.dutyQuietIdle")}</Badge>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <label className="inline-flex items-center gap-1.5 text-[var(--ai4j-text-muted)]">
              <span className="whitespace-nowrap">{t("ade.dutyCapRunsUnit")}</span>
              <Input
                type="number"
                min={0}
                aria-label={t("ade.dutyMetricRuns")}
                value={capDraft.runs}
                onChange={(e) => setCapDraft((d) => ({ ...d, runs: e.target.value }))}
                className="h-7 w-18 font-mono text-xs tabular-nums"
              />
            </label>
            <label className="inline-flex items-center gap-1.5 text-[var(--ai4j-text-muted)]">
              <span className="whitespace-nowrap">{t("ade.dutyCapCostUnit")}</span>
              <Input
                type="number"
                min={0}
                step="0.5"
                aria-label={t("ade.dutyMetricCost")}
                value={capDraft.cost}
                onChange={(e) => setCapDraft((d) => ({ ...d, cost: e.target.value }))}
                className="h-7 w-18 font-mono text-xs tabular-nums"
              />
            </label>
            <Button size="sm" variant="outline" data-testid="duty-save-policy-btn" disabled={!ha || busy !== null} onClick={handleSavePolicy}>
              {t("ade.dutySavePolicy")}
            </Button>
          </div>
        </section>

        <section className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
          <div className="text-[13px] font-semibold">{t("ade.dutyCircuitsTitle")}</div>
          {schedules.length === 0 ? (
            <div className="py-3 text-[var(--ai4j-text-dim)]">{t("ade.dutyNoSchedules")}</div>
          ) : (
            <div className="divide-y divide-[var(--ai4j-border-subtle)]">
              {schedules.map((row) => {
                const open = row.circuitStatus === "PAUSED_CIRCUIT_OPEN"
                return (
                  <div key={row.scheduleId} className="flex flex-wrap items-center justify-between gap-2 py-2.5">
                    <div className="min-w-0">
                      <div className="flex items-center gap-2">
                        <span className="font-medium">{row.scheduleName || row.scheduleId}</span>
                        <Badge variant={open ? "rose" : "emerald"}>{row.circuitStatus}</Badge>
                      </div>
                      <div className="mt-0.5 font-mono tabular-nums text-[var(--ai4j-text-dim)]">
                        {t("ade.dutyScheduleStats", {
                          runs: row.runsToday,
                          maxRuns: row.maxRunsPerDay,
                          fails: row.consecutiveFailures,
                          maxFails: row.maxConsecutiveFailures,
                        })}
                      </div>
                    </div>
                    {open && (
                      <Button
                        size="sm"
                        variant="outline"
                        data-testid={`duty-reset-circuit-${row.scheduleId}`}
                        disabled={busy !== null}
                        onClick={() => handleResetCircuit(row.scheduleId)}
                      >
                        <RotateCcw className="h-3 w-3" />
                        <span>{t("ade.dutyResetCircuit")}</span>
                      </Button>
                    )}
                  </div>
                )
              })}
            </div>
          )}
        </section>

        <section data-testid="duty-delegations-section" className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
          <div className="flex items-center gap-2 text-[13px] font-semibold">
            <KeyRound className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span>{t("ade.dutyDelegationsTitle")}</span>
            <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">{delegations.length}</span>
          </div>
          {delegations.length === 0 ? (
            <div className="py-3 text-[var(--ai4j-text-dim)]">{t("ade.dutyNoDelegations")}</div>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full border-collapse text-left text-xs">
                <thead>
                  <tr className="border-b border-[var(--ai4j-border-subtle)] text-[var(--ai4j-text-muted)]">
                    <th className="py-2 pr-3 font-medium whitespace-nowrap">{t("ade.dutyColToken")}</th>
                    <th className="py-2 pr-3 font-medium whitespace-nowrap">{t("ade.dutyColScope")}</th>
                    <th className="py-2 pr-3 font-medium whitespace-nowrap">{t("ade.dutyColActions")}</th>
                    <th className="py-2 pr-3 font-medium whitespace-nowrap">{t("ade.dutyColExpiry")}</th>
                    <th className="py-2 text-right font-medium" />
                  </tr>
                </thead>
                <tbody className="divide-y divide-[var(--ai4j-border-subtle)]">
                  {delegations.map((tok) => (
                    <tr key={tok.tokenId} data-testid={`delegation-row-${tok.tokenId}`}>
                      <td className="py-2 pr-3 font-mono tabular-nums whitespace-nowrap">{tok.tokenId}</td>
                      <td className="py-2 pr-3 font-mono text-[var(--ai4j-text-secondary)]">
                        {tok.runtimeSessionId || tok.scopeKey || "—"}
                      </td>
                      <td className="py-2 pr-3">
                        <div className="flex flex-wrap gap-1">
                          {(tok.allowedActions ?? []).map((act) => (
                            <span key={act} className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[var(--ai4j-text-secondary)]">
                              {act}
                            </span>
                          ))}
                        </div>
                      </td>
                      <td data-testid={`delegation-expiry-${tok.tokenId}`} className="py-2 pr-3 font-mono tabular-nums whitespace-nowrap text-[var(--ai4j-text-muted)]">
                        {formatDelegationExpiry(tok.expiresAtEpochMs, t)}
                      </td>
                      <td className="py-2 text-right">
                        <Button
                          size="sm"
                          variant="destructive"
                          data-testid={`delegation-revoke-${tok.tokenId}`}
                          disabled={busy !== null}
                          onClick={() => handleRevokeDelegation(tok.tokenId)}
                        >
                          <Trash2 className="h-3 w-3" />
                          <span>{t("ade.dutyRevokeBtn")}</span>
                        </Button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>

        <section data-testid="duty-storage-health" className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-[13px] font-semibold">
              <Database className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
              <span>{t("ade.dutyStorageTitle")}</span>
            </div>
            <Badge variant={storage?.sqlite ? "emerald" : "outline"} className="font-mono">
              {storage?.dialect || storage?.mode || "SQLITE"} · {(storage?.journalMode || "wal").toUpperCase()}
            </Badge>
          </div>
          <div className="mt-2.5 grid grid-cols-3 gap-2 font-mono tabular-nums">
            <div className="rounded-lg bg-[var(--ai4j-surface-0)] px-2.5 py-1.5">
              <div className="text-[var(--ai4j-text-muted)]">{t("ade.dutyStorageDbSize")}</div>
              <div className="mt-0.5 font-semibold">{formatBytes(storage?.databaseSizeBytes)}</div>
            </div>
            <div className="rounded-lg bg-[var(--ai4j-surface-0)] px-2.5 py-1.5">
              <div className="text-[var(--ai4j-text-muted)]">{t("ade.dutyStorageWalSize")}</div>
              <div className="mt-0.5 font-semibold">{formatBytes(storage?.walSizeBytes)}</div>
            </div>
            <div className="rounded-lg bg-[var(--ai4j-surface-0)] px-2.5 py-1.5">
              <div className="text-[var(--ai4j-text-muted)]">{t("ade.dutyStorageMaintRuns")}</div>
              <div className="mt-0.5 font-semibold">{storage?.maintenanceRunCount ?? 0}</div>
            </div>
          </div>
        </section>
      </div>
    </div>
  )
}
