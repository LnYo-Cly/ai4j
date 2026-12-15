import { Activity, AlertTriangle, ChevronDown, ChevronRight, Layers, Lock, Play, Shield, SlidersHorizontal } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  configureAutoClaim, getRuntimePoolStatus, toggleWorkerWhitelist, triggerAutoClaim,
  updateRuntimePoolPolicy, type AutoClaimConfigureInput,
} from "@/api/computePoolClient"
import { protocolLabel } from "@/components/models/ProviderModelGrid"
import { SETTINGS_CARD_CLS, SettingsRow, toErrMsg, useBusyAction } from "@/components/settings/settingsPrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { RuntimeInstanceItem, RuntimePoolSummary } from "@/runtimeTypes"
import type { ProviderConfigSnapshot } from "@/types"

export interface AgentSchedulingSectionProps {
  client: DesktopDaemonClient
  connected?: boolean
  config?: ProviderConfigSnapshot | null
  runtimes?: RuntimeInstanceItem[]
  initialPool?: RuntimePoolSummary | null
  defaultOpen?: boolean
  onChanged?: () => Promise<void> | void
  onToast?: (msg: string) => void
}

const CONC_OPTS = [1, 2, 3, 4, 5, 6, 8, 12, 16].map((n) => ({ value: String(n), label: String(n) }))

export function AgentSchedulingSection({
  client, connected = true, config, runtimes = [], initialPool = null, defaultOpen, onChanged, onToast,
}: AgentSchedulingSectionProps) {
  const { t } = useTranslation()
  const [pool, setPool] = useState<RuntimePoolSummary | null>(initialPool)
  const [open, setOpen] = useState(() => defaultOpen ?? Boolean(initialPool?.activeAlerts?.length))
  const { busyKey, runAction } = useBusyAction(onChanged)

  const loadPool = useCallback(async () => {
    if (!connected || initialPool) return
    try {
      const res = await getRuntimePoolStatus(client)
      if (res) setPool(res)
    } catch {
      // keep existing state when daemon is unreachable
    }
  }, [client, connected, initialPool])

  useEffect(() => { void loadPool() }, [loadPool])

  const profiles = useMemo(() => {
    const list = config?.profiles ?? []
    return list.map((p) => ({
      name: p.name,
      protocol: (p.protocol || "chat").toLowerCase(),
      model: (p.model || "").trim(),
    }))
  }, [config?.profiles])

  const wlKeys = useMemo(() => {
    const keys = new Set<string>()
    for (const e of pool?.whitelistEntries ?? runtimes.filter((r) => r.workerWhitelist && r.enabled !== false && r.profileName && r.model)) {
      const p = (e.profileName || "").trim().toLowerCase()
      const m = (e.model || "").trim().toLowerCase()
      if (e.enabled !== false && p && m) keys.add(`${p}::${m}`)
    }
    return keys
  }, [pool, runtimes])

  const wlCount = pool?.whitelistCount ?? wlKeys.size
  const activeAlerts = pool?.activeAlerts ?? []
  const failoverModels = useMemo(() => {
    const out: string[] = []
    for (const fp of pool?.modelFailoverPools ?? []) {
      const n = Math.max(fp.profileNames?.length ?? 0, fp.totalCount ?? 0)
      if (n >= 2 && fp.model.trim()) out.push(fp.model.trim())
    }
    return out
  }, [pool])
  const machineMax = pool?.machineMaxConcurrent ?? 4
  const machineActive = pool?.machineActiveWorkers ?? pool?.totalInFlight ?? 0
  const machineQueued = pool?.machineQueuedWorkers ?? 0
  const autoClaim = pool?.autoClaim ?? { enabled: false, maxConcurrent: 2, totalClaimed: 0, skippedConflictCount: 0 }
  const acMax = autoClaim.maxConcurrent ?? autoClaim.maxConcurrentWorkers ?? 2
  const allowedProfiles = pool?.projectPolicy?.allowedProfiles ?? []

  const handleUpdatePolicy = (patch: { machineMaxConcurrent?: number; allowedProfiles?: string[] }) =>
    runAction("policy", async () => {
      try {
        const res = await updateRuntimePoolPolicy(client, patch)
        setPool((prev) => res.runtimePool ?? ({
          activeAlerts: prev?.activeAlerts ?? [],
          ...prev,
          machineMaxConcurrent: res.machineMaxConcurrent,
          machineActiveWorkers: res.machineActiveWorkers,
          machineQueuedWorkers: res.machineQueuedWorkers,
          projectPolicy: {
            allowedProfiles: res.allowedProfiles,
            allowedChannels: res.allowedChannels,
            restricted: res.restricted,
            forbidGlobalMemory: prev?.projectPolicy?.forbidGlobalMemory ?? false,
          },
        }))
        onToast?.(t("modelsRuntimes.policySavedToast"))
      } catch (err) {
        onToast?.(toErrMsg(err))
      }
    })

  const handleAutoClaim = (input?: AutoClaimConfigureInput) =>
    runAction(input ? "autoclaim" : "autoclaim-run", async () => {
      try {
        const res = input ? await configureAutoClaim(client, input) : await triggerAutoClaim(client)
        const nextAc = "autoClaim" in res && res.autoClaim
          ? res.autoClaim
          : typeof (res as { enabled?: unknown }).enabled === "boolean"
            ? (res as typeof autoClaim)
            : null
        if (nextAc) setPool((prev) => ({ activeAlerts: prev?.activeAlerts ?? [], ...prev, autoClaim: nextAc }))
        onToast?.(t(input ? "computePool.autoClaimUpdated" : "computePool.autoClaimTriggered"))
        if (!input) await loadPool()
      } catch (err) {
        onToast?.(toErrMsg(err))
      }
    })

  const handleToggleWhitelist = (profileName: string, modelId: string, enabled: boolean) =>
    runAction(`${profileName.toLowerCase()}::${modelId.toLowerCase()}`, async () => {
      try {
        const res = await toggleWorkerWhitelist(client, { profileName, model: modelId, enabled })
        if (res.runtimePool) setPool(res.runtimePool)
        else await loadPool()
        onToast?.(t("modelsRuntimes.whitelistUpdatedToast", { profile: profileName, model: modelId }))
      } catch (err) {
        onToast?.(toErrMsg(err))
      }
    })

  return (
    <section data-testid="agent-scheduling-section" className={cn(SETTINGS_CARD_CLS, "overflow-hidden")}>
      <button
        type="button"
        data-testid="agent-scheduling-toggle"
        aria-expanded={open}
        onClick={() => setOpen((v) => !v)}
        className="flex w-full cursor-pointer items-center justify-between gap-3 py-3.5 text-left transition-colors hover:text-[var(--ai4j-text-primary)]"
      >
        <span className="flex min-w-0 items-center gap-2">
          <SlidersHorizontal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
          <span className="text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("agentsView.schedulingSectionTitle")}</span>
        </span>
        <span className="flex shrink-0 items-center gap-2 text-xs text-[var(--ai4j-text-muted)]">
          <span className="hidden font-mono tabular-nums sm:inline">{t("agentsView.schedulingSummary", { max: machineMax, wl: wlCount })}</span>
          {open ? <ChevronDown className="h-4 w-4" /> : <ChevronRight className="h-4 w-4" />}
        </span>
      </button>

      {open && (
        <div className="divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
          {activeAlerts.length > 0 && (
            <div data-testid="compute-pool-exhausted-banner" className="my-3 rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3.5 py-2.5 text-[var(--ai4j-danger)]">
              <div className="flex items-center gap-2 text-[12px] font-semibold"><AlertTriangle className="h-4 w-4 shrink-0" /><span>{t("computePool.poolExhaustedTitle")}</span></div>
              <ul className="mt-1 space-y-1 text-[12px]">{activeAlerts.map((a, i) => <li key={a.alertId || `${a.poolGroup}-${i}`}>{t("computePool.poolExhaustedItem", { pool: a.poolGroup, reason: a.reason || a.message ? ` (${a.reason || a.message})` : "" })}</li>)}</ul>
            </div>
          )}
          <SettingsRow
            testId="machine-max-concurrent-control"
            icon={<Layers className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
            title={t("modelsRuntimes.machineCapTitle")}
            badge={<span className="font-mono text-[12px] font-normal tabular-nums text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.machineCapLive", { active: machineActive, max: machineMax, queued: machineQueued })}</span>}
            control={<SelectMenu size="sm" className="w-20" disabled={busyKey === "policy" || !connected} value={String(machineMax)} options={CONC_OPTS} onValueChange={(v) => { const n = Number.parseInt(v, 10); if (Number.isFinite(n) && n >= 1) void handleUpdatePolicy({ machineMaxConcurrent: n }) }} />}
          />

          <SettingsRow
            testId="compute-autoclaim-card"
            icon={<Activity className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
            title={t("computePool.autoClaimTitle")}
            description={<span className="font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]">{t("computePool.autoClaimStats", { claimed: autoClaim.totalClaimed ?? autoClaim.claimedCount ?? 0, skipped: autoClaim.skippedConflictCount ?? autoClaim.conflictSkippedCount ?? 0 })}</span>}
            control={
              <>
                <SelectMenu size="sm" className="w-16" disabled={busyKey === "autoclaim" || !connected} value={String(acMax)} options={CONC_OPTS.slice(0, 6)} onValueChange={(v) => void handleAutoClaim({ enabled: autoClaim.enabled, maxConcurrent: Number.parseInt(v, 10) || 2 })} />
                <Tip content={t("computePool.autoClaimRunNow")}>
                  <Button variant="outline" size="sm" data-testid="compute-autoclaim-trigger" disabled={busyKey === "autoclaim-run" || !connected} onClick={() => void handleAutoClaim()}>
                    <Play className="h-3 w-3" /><span>{t("computePool.autoClaimRunNow")}</span>
                  </Button>
                </Tip>
                <Switch data-testid="compute-autoclaim-toggle" checked={Boolean(autoClaim.enabled)} disabled={busyKey === "autoclaim" || !connected} onCheckedChange={(enabled) => void handleAutoClaim({ enabled, maxConcurrent: acMax })} />
              </>
            }
          />

          <SettingsRow
            testId="worker-whitelist-status"
            icon={<Shield className={cn("h-3.5 w-3.5", wlCount > 0 ? "text-[var(--ai4j-success)]" : "text-[var(--ai4j-text-muted)]")} />}
            title={t("agentsView.workerWhitelistTitle")}
            badge={
              <span className="inline-flex flex-wrap items-center gap-1.5">
                <Badge variant={wlCount > 0 ? "emerald" : "default"}>{wlCount > 0 ? t("modelsRuntimes.whitelistActiveBanner", { count: wlCount }) : t("modelsRuntimes.whitelistFallbackBanner")}</Badge>
                {failoverModels.length > 0 && <Badge variant="emerald" data-testid="failover-pools-summary">{t("modelsRuntimes.failoverPoolSummary", { models: failoverModels.join(", ") })}</Badge>}
              </span>
            }
          >
            {profiles.filter((p) => p.model).length === 0 ? (
              <p className="mt-2 text-xs text-[var(--ai4j-text-muted)]">{t("agentsView.workerWhitelistEmpty")}</p>
            ) : (
              <div className="mt-2 flex flex-wrap gap-2">
                {profiles.filter((p) => p.model).map((p) => {
                  const key = `${p.name.toLowerCase()}::${p.model.toLowerCase()}`
                  const checked = wlKeys.has(key)
                  return (
                    <Tip key={key} content={t("modelsRuntimes.workerAllowTip")}>
                      <button
                        type="button"
                        data-testid={`worker-whitelist-${p.name}-${p.model}`}
                        disabled={busyKey === key || !connected}
                        onClick={() => void handleToggleWhitelist(p.name, p.model, !checked)}
                        className={cn(
                          "inline-flex cursor-pointer items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-[12px] transition-colors",
                          checked
                            ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)] ring-1 ring-[var(--ai4j-accent-border)]"
                            : "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] ring-1 ring-[var(--ai4j-border-default)] hover:bg-[var(--ai4j-surface-2)]",
                        )}
                      >
                        <span className="font-medium">{p.name}</span>
                        <span className="font-mono text-[11px] opacity-80">{p.model}</span>
                      </button>
                    </Tip>
                  )
                })}
              </div>
            )}
          </SettingsRow>

          {profiles.length > 0 && (
            <SettingsRow
              testId="project-channel-restriction-card"
              icon={<Lock className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
              title={t("modelsRuntimes.projectChannelTitle")}
              badge={<Badge variant={allowedProfiles.length > 0 ? "amber" : "default"}>{allowedProfiles.length > 0 ? t("modelsRuntimes.projectChannelRestricted", { count: allowedProfiles.length }) : t("modelsRuntimes.projectChannelUnrestricted")}</Badge>}
              control={allowedProfiles.length > 0 ? <Button variant="ghost" size="sm" disabled={busyKey === "policy"} onClick={() => void handleUpdatePolicy({ allowedProfiles: [] })}>{t("modelsRuntimes.projectChannelClear")}</Button> : undefined}
            >
              <div className="mt-2 flex flex-wrap gap-2">
                {profiles.map((g) => {
                  const selected = allowedProfiles.includes(g.name)
                  return (
                    <button
                      key={g.name}
                      type="button"
                      data-testid={`project-channel-toggle-${g.name}`}
                      disabled={busyKey === "policy" || !connected}
                      onClick={() => void handleUpdatePolicy({ allowedProfiles: selected ? allowedProfiles.filter((p) => p !== g.name) : [...allowedProfiles, g.name] })}
                      className={cn(
                        "inline-flex cursor-pointer items-center gap-1.5 rounded-lg px-3 py-1.5 text-[12px] transition-colors",
                        selected
                          ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)] ring-1 ring-[var(--ai4j-accent-border)]"
                          : "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-sm)] hover:bg-[var(--ai4j-surface-2)]",
                      )}
                    >
                      <span>{g.name}</span>
                      <span className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">{protocolLabel(g.protocol)}</span>
                    </button>
                  )
                })}
              </div>
            </SettingsRow>
          )}
        </div>
      )}
    </section>
  )
}
