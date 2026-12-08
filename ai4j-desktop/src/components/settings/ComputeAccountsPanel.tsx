import {
  Activity, AlertTriangle, Layers, Lock, Pencil, Play, Plus, RefreshCw, RotateCcw, Trash2, Zap,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  configureAutoClaim, createPoolRuntime, getRuntimePoolStatus, probePoolRuntime,
  removePoolRuntime, resetRuntimeCircuit, triggerAutoClaim, updatePoolRuntime,
  type AutoClaimConfigureInput, type PoolRuntimeUpsertInput,
} from "@/api/computePoolClient"
import { ComputeAccountDialog } from "@/components/settings/ComputeAccountDialog"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { RuntimeHealthState, RuntimeInstanceItem, RuntimePoolSummary } from "@/runtimeTypes"

export interface ComputeAccountsPanelProps {
  client: DesktopDaemonClient
  connected?: boolean
  onToast?: (msg: string) => void
  onPoolChanged?: () => void
  initialRuntimes?: RuntimeInstanceItem[]
  initialPool?: RuntimePoolSummary | null
}

const CONCURRENCY_OPTIONS = [1, 2, 3, 4, 5, 6, 7, 8].map((n) => ({ value: String(n), label: String(n) }))

function resolveHealthState(item: RuntimeInstanceItem): RuntimeHealthState {
  const raw = (item.healthState || "").trim().toUpperCase()
  if (raw) return raw
  if ((item.authState || "").toLowerCase() === "expired") return "AUTH_EXPIRED"
  if (item.health === "blocked") return "CIRCUIT_OPEN"
  return "HEALTHY"
}

function mergeRuntimesWithPool(
  listItems: RuntimeInstanceItem[],
  poolItems?: RuntimeInstanceItem[],
): RuntimeInstanceItem[] {
  if (!poolItems || poolItems.length === 0) return listItems
  if (listItems.length === 0) return poolItems
  const byId = new Map<string, RuntimeInstanceItem>()
  for (const item of listItems) byId.set(item.id, item)
  for (const live of poolItems) {
    const prev = byId.get(live.id)
    byId.set(live.id, prev ? { ...prev, ...live } : live)
  }
  return Array.from(byId.values())
}

export function ComputeAccountsPanel({
  client,
  connected = true,
  onToast,
  onPoolChanged,
  initialRuntimes,
  initialPool,
}: ComputeAccountsPanelProps) {
  const { t } = useTranslation()
  const [runtimes, setRuntimes] = useState<RuntimeInstanceItem[]>(() =>
    mergeRuntimesWithPool(initialRuntimes ?? [], initialPool?.runtimes),
  )
  const [pool, setPool] = useState<RuntimePoolSummary | null>(initialPool ?? null)
  const [loading, setLoading] = useState(!initialRuntimes && !initialPool)
  const [refreshing, setRefreshing] = useState(false)
  const [busyId, setBusyId] = useState<string | null>(null)
  const [autoClaimBusy, setAutoClaimBusy] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [dialogOpen, setDialogOpen] = useState(false)
  const [editingItem, setEditingItem] = useState<RuntimeInstanceItem | null>(null)
  const [savingDialog, setSavingDialog] = useState(false)

  const loadData = useCallback(
    async (silent = false) => {
      if (!connected) return
      if (!silent) setRefreshing(true)
      try {
        const [listRes, poolRes] = await Promise.all([
          client
            .request<{ runtimes?: RuntimeInstanceItem[] }>("GET", "/harness/runtimes")
            .catch(() => ({ runtimes: [] as RuntimeInstanceItem[] })),
          getRuntimePoolStatus(client).catch(() => null),
        ])
        setRuntimes(mergeRuntimesWithPool(listRes.runtimes ?? [], poolRes?.runtimes))
        if (poolRes) setPool(poolRes)
        setErrorMsg(null)
      } catch (err) {
        setErrorMsg(err instanceof Error ? err.message : String(err))
      } finally {
        setLoading(false)
        setRefreshing(false)
      }
    },
    [client, connected],
  )

  useEffect(() => {
    void loadData(Boolean(initialRuntimes || initialPool))
  }, [loadData, initialRuntimes, initialPool])

  const activeAlerts = pool?.activeAlerts ?? []
  const autoClaim = pool?.autoClaim ?? {
    enabled: false, maxConcurrent: 2, totalClaimed: 0, skippedConflictCount: 0,
  }
  const effectiveAutoClaimMax = autoClaim.maxConcurrent ?? autoClaim.maxConcurrentWorkers ?? 2
  const effectiveAutoClaimClaimed = autoClaim.totalClaimed ?? autoClaim.claimedCount ?? 0
  const effectiveAutoClaimSkipped = autoClaim.skippedConflictCount ?? autoClaim.conflictSkippedCount ?? 0
  const effectiveAutoClaimIntervalSec =
    typeof autoClaim.pollIntervalMs === "number" && autoClaim.pollIntervalMs > 0
      ? Math.max(1, Math.round(autoClaim.pollIntervalMs / 1000))
      : autoClaim.intervalSeconds

  const groupedAccounts = useMemo(() => {
    const groups = new Map<string, RuntimeInstanceItem[]>()
    for (const item of runtimes) {
      const key = (item.poolGroup || "").trim() || "default"
      const bucket = groups.get(key)
      if (bucket) bucket.push(item)
      else groups.set(key, [item])
    }
    return Array.from(groups.entries()).sort(([a], [b]) =>
      a === "default" ? -1 : b === "default" ? 1 : a.localeCompare(b),
    )
  }, [runtimes])

  const runRowAction = async (id: string, fn: () => Promise<void>) => {
    setBusyId(id)
    setErrorMsg(null)
    try {
      await fn()
      await loadData(true)
      onPoolChanged?.()
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyId(null)
    }
  }

  const updateAutoClaim = async (input: AutoClaimConfigureInput) => {
    setAutoClaimBusy(true)
    setErrorMsg(null)
    try {
      const res = await configureAutoClaim(client, input)
      const nextAc = "autoClaim" in res && res.autoClaim ? res.autoClaim : (res as typeof autoClaim)
      setPool((prev) => ({ activeAlerts: prev?.activeAlerts ?? [], ...prev, autoClaim: nextAc }))
      onToast?.(t("computePool.autoClaimUpdated"))
      onPoolChanged?.()
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setAutoClaimBusy(false)
    }
  }

  const handleTriggerAutoClaim = async () => {
    setAutoClaimBusy(true)
    setErrorMsg(null)
    try {
      const res = await triggerAutoClaim(client)
      const nextAc = res.autoClaim ?? (typeof res.enabled === "boolean" ? res : null)
      if (nextAc) {
        setPool((prev) => ({ activeAlerts: prev?.activeAlerts ?? [], ...prev, autoClaim: nextAc as typeof autoClaim }))
      }
      onToast?.(t("computePool.autoClaimTriggered"))
      await loadData(true)
      onPoolChanged?.()
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setAutoClaimBusy(false)
    }
  }

  const handleSaveAccount = async (payload: PoolRuntimeUpsertInput, isEdit: boolean) => {
    setSavingDialog(true)
    setErrorMsg(null)
    try {
      if (isEdit && payload.id) {
        await updatePoolRuntime(client, { ...payload, id: payload.id })
      } else {
        await createPoolRuntime(client, {
          ...payload, name: payload.name || "account", runtimeType: payload.runtimeType || "ai4j-sdk",
        })
      }
      setDialogOpen(false)
      setEditingItem(null)
      onToast?.(t("computePool.toastSaved", { name: payload.name || payload.id || "" }))
      await loadData(true)
      onPoolChanged?.()
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
      throw err
    } finally {
      setSavingDialog(false)
    }
  }

  const renderHealthBadge = (item: RuntimeInstanceItem) => {
    const state = resolveHealthState(item)
    const variant = state === "HEALTHY" ? "emerald" : state === "COOLDOWN_429" ? "amber" : "rose"
    const dot = state === "HEALTHY" ? "bg-emerald-500" : state === "COOLDOWN_429" ? "bg-amber-500" : "bg-rose-500"
    const label =
      state === "HEALTHY" ? t("computePool.healthHealthy")
        : state === "COOLDOWN_429" ? t("computePool.healthCooldown429")
          : state === "QUOTA_EXHAUSTED" ? t("computePool.healthQuotaExhausted")
            : state === "AUTH_EXPIRED" ? t("computePool.healthAuthExpired")
              : state === "CIRCUIT_OPEN" ? t("computePool.healthCircuitOpen") : state
    return (
      <Badge variant={variant} data-testid={`compute-health-${item.id}`}>
        <span className={cn("h-1.5 w-1.5 rounded-full", dot)} />
        <span>{label}</span>
      </Badge>
    )
  }

  const renderTypeBadge = (runtimeType: string) => {
    const rt = (runtimeType || "").toLowerCase()
    if (rt === "acp") return <Badge variant="violet">{t("computePool.typeAcp")}</Badge>
    if (rt === "a2a") return <Badge variant="teal">{t("computePool.typeA2a")}</Badge>
    return <Badge variant="blue">{t("computePool.typeSdk")}</Badge>
  }

  return (
    <div data-testid="compute-accounts-panel" className="mx-auto max-w-2xl space-y-[var(--ai4j-space-md)]">
      {/* Top Header */}
      <div className="flex flex-wrap items-start justify-between gap-[var(--ai4j-space-sm)] px-1">
        <div className="min-w-0 flex-1">
          <h2 className="flex items-center gap-2 text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
            <Layers className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("computePool.title")}</span>
          </h2>
          <p className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">
            {t("computePool.subtitle")}
          </p>
        </div>
        <div className="flex shrink-0 items-center gap-1.5">
          <Button variant="outline" size="sm" disabled={refreshing || !connected} onClick={() => void loadData(false)}>
            <RefreshCw className={cn("h-3.5 w-3.5", refreshing && "animate-spin")} />
            <span>{t("computePool.refresh")}</span>
          </Button>
          <Button
            variant="primary" size="sm" data-testid="compute-pool-add-btn"
            onClick={() => { setEditingItem(null); setDialogOpen(true) }}
          >
            <Plus className="h-3.5 w-3.5" />
            <span>{t("computePool.addAccount")}</span>
          </Button>
        </div>
      </div>

      {errorMsg && (
        <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2 text-[12px] text-rose-600 dark:text-rose-300">
          {errorMsg}
        </div>
      )}

      {/* Pool-Exhausted Alert Banner (only when activeAlerts.length > 0) */}
      {activeAlerts.length > 0 && (
        <div
          data-testid="compute-pool-exhausted-banner"
          className="rounded-2xl border border-rose-500/35 bg-rose-500/10 px-4 py-3 text-rose-700 dark:text-rose-300"
        >
          <div className="flex items-center gap-2 text-[12.5px] font-semibold">
            <AlertTriangle className="h-4 w-4 shrink-0 text-rose-500" />
            <span>{t("computePool.poolExhaustedTitle")}</span>
          </div>
          <ul className="mt-1.5 space-y-1 text-[11.5px] opacity-90">
            {activeAlerts.map((alert, idx) => (
              <li key={alert.alertId || `${alert.poolGroup}-${idx}`}>
                {t("computePool.poolExhaustedItem", {
                  pool: alert.poolGroup,
                  reason: alert.reason || alert.message ? ` (${alert.reason || alert.message})` : "",
                })}
              </li>
            ))}
          </ul>
        </div>
      )}

      {/* Compact Auto-Schedule (AutoClaim) Row */}
      <div
        data-testid="compute-autoclaim-card"
        className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]"
      >
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="min-w-[200px] flex-1">
            <div className="flex items-center gap-2 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
              <Zap className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
              <span>{t("computePool.autoClaimTitle")}</span>
            </div>
            <p className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">
              {t("computePool.autoClaimDesc")}
            </p>
            <div className="mt-1.5 flex flex-wrap items-center gap-2 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">
              <span>{t("computePool.autoClaimStats", { claimed: effectiveAutoClaimClaimed, skipped: effectiveAutoClaimSkipped })}</span>
              {effectiveAutoClaimIntervalSec ? <span>· {t("computePool.autoClaimInterval", { sec: effectiveAutoClaimIntervalSec })}</span> : null}
            </div>
          </div>

          <div className="flex shrink-0 items-center gap-2">
            <div className="flex items-center gap-1.5">
              <span className="text-[11px] text-[var(--ai4j-text-muted)]">{t("computePool.autoClaimConcurrency")}</span>
              <SelectMenu
                size="sm" className="w-16" disabled={autoClaimBusy || !connected}
                value={String(effectiveAutoClaimMax)} options={CONCURRENCY_OPTIONS}
                onValueChange={(v) => {
                  const parsed = Number.parseInt(v, 10)
                  if (Number.isFinite(parsed) && parsed >= 1) void updateAutoClaim({ enabled: autoClaim.enabled, maxConcurrent: parsed })
                }}
              />
            </div>
            <Button
              variant="outline" size="sm" data-testid="compute-autoclaim-trigger"
              disabled={autoClaimBusy || !connected} onClick={() => void handleTriggerAutoClaim()}
            >
              <Play className="h-3 w-3" />
              <span>{t("computePool.autoClaimRunNow")}</span>
            </Button>
            <Switch
              data-testid="compute-autoclaim-toggle" checked={Boolean(autoClaim.enabled)} disabled={autoClaimBusy || !connected}
              onCheckedChange={(next) => void updateAutoClaim({ enabled: next, maxConcurrent: effectiveAutoClaimMax })}
            />
          </div>
        </div>
      </div>

      {/* Grouped Account Cards */}
      {loading ? (
        <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-8 text-center text-[12px] text-[var(--ai4j-text-muted)]">
          {t("computePool.loading")}
        </div>
      ) : groupedAccounts.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-6 py-10 text-center">
          <div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("computePool.emptyTitle")}</div>
          <p className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">{t("computePool.emptyDesc")}</p>
        </div>
      ) : (
        groupedAccounts.map(([groupName, items]) => {
          const healthyCount = items.filter((r) => r.enabled !== false && resolveHealthState(r) === "HEALTHY").length
          const groupInFlight = items.reduce((s, r) => s + (r.inFlight ?? r.activeSessions ?? 0), 0)
          const groupCapacity = items.reduce((s, r) => s + (r.enabled === false ? 0 : (r.maxConcurrent ?? 1)), 0)
          return (
            <section
              key={groupName} data-testid={`compute-pool-group-${groupName}`}
              className="overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
            >
              <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-[var(--ai4j-panel-px)] py-2">
                <div className="flex items-center gap-2">
                  <span className="font-mono text-[12px] font-semibold text-[var(--ai4j-text-primary)]">{groupName}</span>
                  <Badge variant={healthyCount > 0 ? "emerald" : "rose"}>
                    {t("computePool.poolGroupCount", { healthy: healthyCount, total: items.length })}
                  </Badge>
                </div>
                <span className="font-mono text-[11px] tabular-nums text-[var(--ai4j-text-muted)]">
                  {t("computePool.loadLabel", { inFlight: groupInFlight, max: groupCapacity })}
                </span>
              </div>

              <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                {items.map((item) => {
                  const degraded = resolveHealthState(item) !== "HEALTHY"
                  const rowBusy = busyId === item.id
                  const tierVal = item.tier ?? 5
                  const tierVariant = tierVal <= 3 ? "sky" : tierVal <= 6 ? "blue" : "skill"
                  const vaultStored = Boolean(item.apiKeyConfigured) || (Array.isArray(item.secretEnvKeys) && item.secretEnvKeys.length > 0)
                  const inFlight = item.inFlight ?? item.activeSessions ?? 0
                  const errPct = typeof item.errorRate === "number" && item.errorRate > 0 ? Math.round(item.errorRate * 100) : 0

                  return (
                    <div
                      key={item.id} data-testid={`compute-account-${item.id}`}
                      className={cn(
                        "flex flex-wrap items-center justify-between gap-3 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]",
                        item.enabled === false && "opacity-60",
                      )}
                    >
                      <div className="min-w-[210px] flex-1 space-y-1">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{item.name}</span>
                          {renderTypeBadge(item.runtimeType)}
                          <Badge variant={tierVariant}>{t("computePool.tierShort", { tier: tierVal })}</Badge>
                          {renderHealthBadge(item)}
                          {vaultStored && (
                            <Badge variant="outline" className="gap-1">
                              <Lock className="h-2.5 w-2.5 text-emerald-500" />
                              <span>{t("computePool.vaultStored")}</span>
                            </Badge>
                          )}
                          {item.builtin && <Badge variant="default">{t("computePool.builtinBadge")}</Badge>}
                          {item.enabled === false && <Badge variant="default">{t("computePool.disabledBadge")}</Badge>}
                        </div>

                        <div className="flex flex-wrap items-center gap-x-2.5 gap-y-0.5 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-muted)]">
                          {(item.model || item.command) && (
                            <span className="text-[var(--ai4j-text-secondary)]">{item.model || item.command}</span>
                          )}
                          <span>{t("computePool.loadLabel", { inFlight, max: item.maxConcurrent ?? 1 })}</span>
                          <span>{t("computePool.weightLabel", { weight: item.weight ?? 1 })}</span>
                          {typeof item.emaLatencyMs === "number" && item.emaLatencyMs > 0 && (
                            <span>{t("computePool.latencyLabel", { ms: Math.round(item.emaLatencyMs) })}</span>
                          )}
                          {errPct > 0 && (
                            <span className="text-amber-600 dark:text-amber-400">{t("computePool.errorRateLabel", { pct: errPct })}</span>
                          )}
                        </div>

                        {degraded && item.lastError && (
                          <div className="truncate text-[11px] text-rose-600 dark:text-rose-300">{item.lastError}</div>
                        )}
                      </div>

                      <div className="flex shrink-0 items-center gap-1">
                        <Button
                          variant="outline" size="sm" data-testid={`compute-probe-${item.id}`} disabled={rowBusy || !connected}
                          onClick={() => void runRowAction(item.id, async () => { await probePoolRuntime(client, item.id); onToast?.(t("computePool.toastProbed", { name: item.name })) })}
                        >
                          <Activity className="h-3 w-3" />
                          <span>{t("computePool.probe")}</span>
                        </Button>
                        {degraded && (
                          <Button
                            variant="outline" size="sm" data-testid={`compute-reset-${item.id}`} disabled={rowBusy || !connected}
                            onClick={() => void runRowAction(item.id, async () => { await resetRuntimeCircuit(client, item.id); onToast?.(t("computePool.toastReset", { name: item.name })) })}
                          >
                            <RotateCcw className="h-3 w-3 text-amber-500" />
                            <span>{t("computePool.resetCircuit")}</span>
                          </Button>
                        )}
                        <Button
                          variant="ghost" size="icon-sm" data-testid={`compute-edit-${item.id}`} title={t("computePool.editAccount")} aria-label={t("computePool.editAccount")} disabled={rowBusy || Boolean(item.builtin)}
                          onClick={() => { setEditingItem(item); setDialogOpen(true) }}
                        >
                          <Pencil className="h-3.5 w-3.5" />
                        </Button>
                        <Button
                          variant="destructive" size="icon-sm" title={t("computePool.removeAccount")} aria-label={t("computePool.removeAccount")}
                          disabled={rowBusy || Boolean(item.builtin)}
                          onClick={() => void runRowAction(item.id, async () => { await removePoolRuntime(client, item.id); onToast?.(t("computePool.toastRemoved", { name: item.name })) })}
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                        </Button>
                      </div>
                    </div>
                  )
                })}
              </div>
            </section>
          )
        })
      )}

      <ComputeAccountDialog
        open={dialogOpen} initialItem={editingItem} saving={savingDialog}
        onOpenChange={(next) => { setDialogOpen(next); if (!next) setEditingItem(null) }}
        onSubmit={handleSaveAccount}
      />
    </div>
  )
}
