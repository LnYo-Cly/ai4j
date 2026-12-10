import { Activity, AlertTriangle, Cpu, Layers, Lock, Play, Plus, RefreshCw, RotateCcw, Shield, Trash2, Zap } from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  configureAutoClaim, createPoolRuntime, getRuntimePoolStatus, probePoolRuntime, removePoolRuntime,
  resetRuntimeCircuit, toggleWorkerWhitelist, triggerAutoClaim, updateRuntimePoolPolicy, type AutoClaimConfigureInput,
} from "@/api/computePoolClient"
import { ModelConnectionModal } from "@/components/models/ModelConnectionModal"
import { formatHost, protocolLabel, ProviderModelGrid, type ProviderGroup } from "@/components/models/ProviderModelGrid"
import { EmptyDashedBox, SETTINGS_CARD_CLS, SETTINGS_DIVIDE_CARD_CLS, SettingsAlert, SettingsRow, SettingsSectionHeader, toErrMsg, useBusyAction } from "@/components/settings/settingsPrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { RuntimeHealthState, RuntimeInstanceItem, RuntimePoolSummary } from "@/runtimeTypes"
import type { ModelDescriptor, ProviderConfigSnapshot } from "@/types"

export interface ModelsAndRuntimesPanelProps {
  client: DesktopDaemonClient; connected?: boolean; config: ProviderConfigSnapshot | null
  activeModel: string; activeProtocol: string; activeEffort: string | null
  onSelectModel: (input: { provider: string; protocol: string; model: string; baseUrl?: string; apiKey?: string; reasoningEffort?: string; contextWindow?: number; maxOutputTokens?: number }) => Promise<void>
  onFetchModels: (input: { provider?: string; baseUrl: string; apiKey?: string }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  ragModelsSection?: React.ReactNode; onToast?: (msg: string) => void; onPoolChanged?: () => void
  initialRuntimes?: RuntimeInstanceItem[]; initialPool?: RuntimePoolSummary | null
}

const EFFORTS = ["low", "medium", "high", "max"] as const
const CONC_OPTS = [1, 2, 3, 4, 5, 6, 8, 12, 16].map((n) => ({ value: String(n), label: String(n) }))
const HEALTH_KEYS: Record<string, string> = { HEALTHY: "computePool.healthHealthy", COOLDOWN_429: "computePool.healthCooldown429", QUOTA_EXHAUSTED: "computePool.healthQuotaExhausted", AUTH_EXPIRED: "computePool.healthAuthExpired", CIRCUIT_OPEN: "computePool.healthCircuitOpen" }
const EMPTY_CONN = { mode: null as "add" | "edit" | null, title: "", provider: "openai", protocol: "chat", baseUrl: "", apiKey: "", model: "", fetched: [] as string[], fetching: false }
const EMPTY_EXT = { open: false, type: "acp" as "acp" | "a2a", name: "", command: "", args: "", baseUrl: "", token: "", maxConc: "2", isolation: "isolated" as "isolated" | "shared", perm: "safe" as "safe" | "auto" | "read-only" }

const makeDesc = (id: string, protocol: string): ModelDescriptor => {
  const reasoning = /reason|r1|o1|o3|o4|sonnet|opus|gemini-2\.5|thinking|gpt-5|hy4/i.test(id)
  return { id, displayName: id, group: id.split(/[-/]/)[0] || "model", contextWindow: 0, maxOutputTokens: 0, reasoning, reasoningLevels: reasoning ? ["off", "low", "medium", "high"] : [], inputModalities: ["text"], toolCall: true, recommendedProtocol: protocol }
}
const healthOf = (i: RuntimeInstanceItem): RuntimeHealthState => (i.healthState || "").trim().toUpperCase() || ((i.authState || "").toLowerCase() === "expired" ? "AUTH_EXPIRED" : i.health === "blocked" ? "CIRCUIT_OPEN" : "HEALTHY")
const mergeRuntimes = (list: RuntimeInstanceItem[], live?: RuntimeInstanceItem[]) => {
  if (!live?.length) return list
  if (!list.length) return live
  const map = new Map(list.map((i) => [i.id, i]))
  for (const r of live) map.set(r.id, map.has(r.id) ? { ...map.get(r.id)!, ...r } : r)
  return Array.from(map.values())
}

export function ModelsAndRuntimesPanel({ client, connected = true, config, activeModel, activeProtocol, activeEffort, onSelectModel, onFetchModels, ragModelsSection, onToast, onPoolChanged, initialRuntimes, initialPool }: ModelsAndRuntimesPanelProps) {
  const { t } = useTranslation()
  const [fetchedModels, setFetchedModels] = useState<Record<string, ModelDescriptor[]>>({})
  const [expandedLists, setExpandedLists] = useState<Record<string, boolean>>({})
  const [gridUi, setGridUi] = useState({ fetchingId: null as string | null, saving: false, query: "", filter: "all" as "all" | "reasoning" | "multimodal" | "large", refreshing: false })
  const [conn, setConn] = useState(EMPTY_CONN)
  const [ext, setExt] = useState(EMPTY_EXT)
  const [runtimes, setRuntimes] = useState<RuntimeInstanceItem[]>(() => mergeRuntimes(initialRuntimes ?? [], initialPool?.runtimes))
  const [pool, setPool] = useState<RuntimePoolSummary | null>(initialPool ?? null)
  const { busyKey, errorMsg, setErrorMsg, runAction } = useBusyAction(onPoolChanged)

  const patchGrid = useCallback((p: Partial<typeof gridUi>) => setGridUi((prev) => ({ ...prev, ...p })), [])
  const patchConn = (p: Partial<typeof EMPTY_CONN>) => setConn((prev) => ({ ...prev, ...p }))
  const patchExt = (p: Partial<typeof EMPTY_EXT>) => setExt((prev) => ({ ...prev, ...p }))

  const loadPoolData = useCallback(async (silent = false) => {
    if (!connected) return
    if (!silent) patchGrid({ refreshing: true })
    try {
      const [listRes, poolRes] = await Promise.all([
        client.request<{ runtimes?: RuntimeInstanceItem[] }>("GET", "/harness/runtimes").catch(() => ({ runtimes: [] as RuntimeInstanceItem[] })),
        getRuntimePoolStatus(client).catch(() => null),
      ])
      setRuntimes(mergeRuntimes(listRes.runtimes ?? [], poolRes?.runtimes))
      if (poolRes) setPool(poolRes)
      setErrorMsg(null)
    } catch (err) { setErrorMsg(toErrMsg(err)) } finally { patchGrid({ refreshing: false }) }
  }, [client, connected, patchGrid, setErrorMsg])

  useEffect(() => { void loadPoolData(Boolean(initialRuntimes || initialPool)) }, [loadPoolData, initialRuntimes, initialPool])

  const isConfigured = Boolean(activeModel && activeModel !== "not configured")
  const providers = useMemo<ProviderGroup[]>(() => {
    const fbUrl = config?.baseUrl || ""
    const activeProv = (config?.provider || "openai").toLowerCase()
    const rawList = config?.profiles?.length
      ? config.profiles.map((p) => ({ id: `profile-${p.name}`, title: p.name, provider: p.provider || activeProv, protocol: (p.protocol || "chat").toLowerCase(), baseUrl: p.baseUrl || fbUrl, active: Boolean(config.activeProfile) && config.activeProfile === p.name, defaultModel: p.model }))
      : config?.configured || isConfigured ? [{ id: "primary-active", title: config?.activeProfile || config?.provider || t("modelsView.defaultConnection"), provider: activeProv, protocol: (activeProtocol || config?.protocol || "chat").toLowerCase(), baseUrl: fbUrl, active: true, defaultModel: "" }] : []
    return rawList.map(({ defaultModel, ...g }) => {
      const models = fetchedModels[g.id] ? [...fetchedModels[g.id]] : []
      if (defaultModel && !models.some((m) => m.id === defaultModel)) models.unshift(makeDesc(defaultModel, g.protocol))
      if (g.active && isConfigured && !models.some((m) => m.id === activeModel)) models.unshift(makeDesc(activeModel, g.protocol))
      return { ...g, models }
    }).sort((a, b) => Number(b.active) - Number(a.active))
  }, [activeModel, activeProtocol, config, fetchedModels, isConfigured, t])

  const activeGroup = providers.find((p) => p.active) ?? providers[0] ?? null
  const activeDesc = activeGroup?.models.find((m) => m.id.toLowerCase() === (activeModel || "").toLowerCase())
  const activeSupportsReasoning = !activeDesc || activeDesc.reasoning !== false || (activeDesc.reasoningLevels?.length ?? 0) > 0
  const rawEffort = (activeEffort || "medium").trim().toLowerCase()
  const currentEffort = !rawEffort || rawEffort === "default" || rawEffort === "off" ? "medium" : rawEffort

  const { wlKeys, failoverCounts, wlCount, failoverModels } = useMemo(() => {
    const keys = new Set<string>()
    const byModel = new Map<string, Set<string>>()
    const display = new Map<string, string>()
    for (const e of pool?.whitelistEntries ?? runtimes.filter((r) => r.workerWhitelist && r.enabled !== false && r.profileName && r.model)) {
      const p = (e.profileName || "").trim().toLowerCase()
      const raw = (e.model || "").trim()
      const m = raw.toLowerCase()
      if (e.enabled === false || !p || !m) continue
      keys.add(`${p}::${m}`)
      if (!display.has(m)) display.set(m, raw)
      const set = byModel.get(m) ?? new Set<string>()
      set.add(p)
      byModel.set(m, set)
    }
    const counts: Record<string, number> = {}
    const failover = new Map<string, string>()
    for (const [m, set] of byModel.entries()) {
      counts[m] = set.size
      if (set.size >= 2) failover.set(m, display.get(m) ?? m)
    }
    for (const fp of pool?.modelFailoverPools ?? []) {
      const raw = fp.model.trim()
      const m = raw.toLowerCase()
      const n = Math.max(fp.profileNames?.length ?? 0, fp.totalCount ?? 0)
      if (!m) continue
      counts[m] = Math.max(counts[m] ?? 0, n)
      if (n >= 2 && !failover.has(m)) failover.set(m, raw)
    }
    return { wlKeys: keys, failoverCounts: counts, wlCount: pool?.whitelistCount ?? keys.size, failoverModels: Array.from(failover.values()) }
  }, [pool, runtimes])

  const activeAlerts = pool?.activeAlerts ?? []
  const autoClaim = pool?.autoClaim ?? { enabled: false, maxConcurrent: 2, totalClaimed: 0, skippedConflictCount: 0 }
  const acMax = autoClaim.maxConcurrent ?? autoClaim.maxConcurrentWorkers ?? 2
  const machineMax = pool?.machineMaxConcurrent ?? 4
  const allowedProfiles = pool?.projectPolicy?.allowedProfiles ?? []

  const runModelSave = async (fn: () => Promise<void>) => {
    patchGrid({ saving: true })
    try { await fn() } finally { patchGrid({ saving: false }) }
  }
  const handleToggleWhitelist = (profileName: string, modelId: string, enabled: boolean) => runAction(`${profileName.toLowerCase()}::${modelId.toLowerCase()}`, async () => {
    const res = await toggleWorkerWhitelist(client, { profileName, model: modelId, enabled })
    if (res.runtimePool) {
      setPool(res.runtimePool)
      if (res.runtimePool.runtimes) setRuntimes(res.runtimePool.runtimes)
    } else await loadPoolData(true)
    onToast?.(t("modelsRuntimes.whitelistUpdatedToast", { profile: profileName, model: modelId }))
  })
  const handleUpdatePolicy = (patch: { machineMaxConcurrent?: number; allowedProfiles?: string[] }) => runAction("policy", async () => {
    const res = await updateRuntimePoolPolicy(client, patch)
    setPool((prev) => res.runtimePool ?? ({ activeAlerts: prev?.activeAlerts ?? [], ...prev, machineMaxConcurrent: res.machineMaxConcurrent, machineActiveWorkers: res.machineActiveWorkers, machineQueuedWorkers: res.machineQueuedWorkers, projectPolicy: { allowedProfiles: res.allowedProfiles, allowedChannels: res.allowedChannels, restricted: res.restricted, forbidGlobalMemory: prev?.projectPolicy?.forbidGlobalMemory ?? false } }))
    onToast?.(t("modelsRuntimes.policySavedToast"))
  })
  const handleAutoClaim = (input?: AutoClaimConfigureInput) => runAction(input ? "autoclaim" : "autoclaim-run", async () => {
    const res = input ? await configureAutoClaim(client, input) : await triggerAutoClaim(client)
    const nextAc = "autoClaim" in res && res.autoClaim ? res.autoClaim : typeof (res as { enabled?: unknown }).enabled === "boolean" ? (res as typeof autoClaim) : null
    if (nextAc) setPool((prev) => ({ activeAlerts: prev?.activeAlerts ?? [], ...prev, autoClaim: nextAc }))
    onToast?.(t(input ? "computePool.autoClaimUpdated" : "computePool.autoClaimTriggered"))
    if (!input) await loadPoolData(true)
  })
  const handleSaveExternal = () => runAction("ext-save", async () => {
    const name = ext.name.trim()
    if (!name) return
    const maxConcurrent = Math.max(1, Math.min(64, Number.parseInt(ext.maxConc, 10) || 2))
    await createPoolRuntime(client, ext.type === "acp" ? { name, runtimeType: "acp", command: ext.command.trim() || undefined, args: ext.args.trim().split(/\s+/).filter(Boolean), isolationMode: ext.isolation, permissionMode: ext.perm, maxConcurrent, enabled: true } : { name, runtimeType: "a2a", baseUrl: ext.baseUrl.trim() || undefined, token: ext.token.trim() || undefined, maxConcurrent, enabled: true })
    setExt(EMPTY_EXT)
    onToast?.(t("computePool.toastSaved", { name }))
    await loadPoolData(true)
  })
  const runRuntimeOp = (item: RuntimeInstanceItem, op: () => Promise<unknown>, toastKey: string) => void runAction(item.id, async () => {
    await op()
    onToast?.(t(toastKey, { name: item.name }))
    await loadPoolData(true)
  })
  const handleRefreshGroup = async (group: ProviderGroup) => {
    if (!group.baseUrl) return
    patchGrid({ fetchingId: group.id })
    try {
      const res = await onFetchModels({ provider: group.provider, baseUrl: group.baseUrl })
      const descs = res.items?.length ? res.items : (res.models || []).map((id) => makeDesc(id, group.protocol))
      if (descs.length) {
        setFetchedModels((p) => ({ ...p, [group.id]: descs }))
        setExpandedLists((p) => ({ ...p, [group.id]: true }))
      }
    } finally { patchGrid({ fetchingId: null }) }
  }
  const handleFetchInModal = async () => {
    if (!conn.baseUrl.trim()) return
    patchConn({ fetching: true })
    try {
      const res = await onFetchModels({ provider: conn.provider, baseUrl: conn.baseUrl.trim(), apiKey: conn.apiKey.trim() || undefined })
      const ids = res.items?.length ? res.items.map((m) => m.id) : res.models || []
      setConn((p) => ({ ...p, fetched: ids, model: p.model.trim() ? p.model : ids[0] || "" }))
    } finally { patchConn({ fetching: false }) }
  }
  const handleMachineCapChange = (v: string) => {
    const n = Number.parseInt(v, 10)
    if (Number.isFinite(n) && n >= 1) void handleUpdatePolicy({ machineMaxConcurrent: n })
  }
  const extInput = (key: "command" | "args" | "baseUrl" | "token", phKey: string, type?: string) => (
    <Input type={type} autoComplete={type === "password" ? "new-password" : undefined} value={ext[key]} onChange={(e) => patchExt({ [key]: e.target.value })} placeholder={t(phKey)} className="font-mono text-[12px]" />
  )

  return (
    <div data-testid="models-runtimes-panel" className="space-y-5">
      <SettingsSectionHeader
        icon={<Cpu className="h-4 w-4 text-[var(--ai4j-accent)]" />} title={t("modelsRuntimes.title")} subtitle={t("modelsRuntimes.subtitle")}
        actions={
          <>
            <Button variant="outline" size="sm" disabled={gridUi.refreshing || !connected} onClick={() => void loadPoolData(false)}><RefreshCw className={cn("h-3.5 w-3.5", gridUi.refreshing && "animate-spin")} /><span>{t("computePool.refresh")}</span></Button>
            <Button variant="primary" size="sm" data-testid="add-provider-btn" onClick={() => setConn({ ...EMPTY_CONN, mode: "add" })}><Plus className="h-3.5 w-3.5" /><span>{t("modelsView.addConnection")}</span></Button>
          </>
        }
      />
      {errorMsg && <SettingsAlert tone="danger" icon={null}>{errorMsg}</SettingsAlert>}
      {activeAlerts.length > 0 && (
        <div data-testid="compute-pool-exhausted-banner" className="rounded-2xl border border-rose-500/35 bg-rose-500/10 px-4 py-3 text-rose-700 dark:text-rose-300">
          <div className="flex items-center gap-2 text-[12.5px] font-semibold"><AlertTriangle className="h-4 w-4 shrink-0 text-rose-500" /><span>{t("computePool.poolExhaustedTitle")}</span></div>
          <ul className="mt-1 space-y-0.5 text-[11.5px] opacity-90">{activeAlerts.map((a, i) => <li key={a.alertId || `${a.poolGroup}-${i}`}>{t("computePool.poolExhaustedItem", { pool: a.poolGroup, reason: a.reason || a.message ? ` (${a.reason || a.message})` : "" })}</li>)}</ul>
        </div>
      )}

      <section className={cn(SETTINGS_CARD_CLS, "flex flex-wrap items-center justify-between gap-4 px-5 py-4")}>
        <div className="min-w-0">
          <div className="text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">{t("modelsView.currentModel")}</div>
          <div className="mt-1 flex items-center gap-2"><span className={cn("h-2 w-2 shrink-0 rounded-full", isConfigured ? "bg-emerald-500" : "bg-[var(--ai4j-border-strong)]")} /><span className="truncate font-mono text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{isConfigured ? activeModel : t("modelsView.unconfiguredModel")}</span></div>
          <div className="mt-1 flex flex-wrap items-center gap-1.5 text-[12px] text-[var(--ai4j-text-dim)]">
            <span>{activeGroup?.title || config?.provider || t("modelsView.disconnected")}</span><span>·</span><span>{protocolLabel(activeProtocol || config?.protocol || "chat")}</span>
            {(activeGroup?.baseUrl || config?.baseUrl) && <><span>·</span><span className="font-mono text-[11.5px]">{formatHost(activeGroup?.baseUrl || config?.baseUrl)}</span></>}
          </div>
        </div>
        {activeSupportsReasoning && (
          <div className="flex items-center gap-2">
            <span className="text-[12px] text-[var(--ai4j-text-dim)]">{t("modelsView.reasoningEffort")}</span>
            <SegmentedControl size="sm" value={currentEffort} disabled={gridUi.saving || !isConfigured} options={EFFORTS.map((id) => ({ value: id, label: t(`modelsView.effort.${id}`) }))} onValueChange={(next) => { if (isConfigured) void runModelSave(() => onSelectModel({ provider: activeGroup?.provider || config?.provider || "openai", protocol: activeGroup?.protocol || activeProtocol || "chat", model: activeModel, baseUrl: activeGroup?.baseUrl || config?.baseUrl || undefined, reasoningEffort: next })) }} />
          </div>
        )}
      </section>

      <section className={SETTINGS_DIVIDE_CARD_CLS}>
        <div data-testid="worker-whitelist-status" className="flex flex-wrap items-center justify-between gap-2 px-5 py-3 text-[12px]">
          <div className="flex min-w-0 flex-1 items-center gap-2 text-[var(--ai4j-text-secondary)]"><Shield className={cn("h-3.5 w-3.5 shrink-0", wlCount > 0 ? "text-emerald-500" : "text-[var(--ai4j-text-dim)]")} /><span>{wlCount > 0 ? t("modelsRuntimes.whitelistActiveBanner", { count: wlCount }) : t("modelsRuntimes.whitelistFallbackBanner")}</span></div>
          {failoverModels.length > 0 && <Badge variant="emerald" data-testid="failover-pools-summary">{t("modelsRuntimes.failoverPoolSummary", { models: failoverModels.join(", ") })}</Badge>}
        </div>
        <SettingsRow testId="machine-max-concurrent-control" icon={<Layers className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />} title={t("modelsRuntimes.machineCapTitle")} description={t("modelsRuntimes.machineCapDesc")} badge={<span className="font-mono text-[11px] font-normal text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.machineCapLive", { active: pool?.machineActiveWorkers ?? pool?.totalInFlight ?? 0, max: machineMax, queued: pool?.machineQueuedWorkers ?? 0 })}</span>} control={<SelectMenu size="sm" className="w-20" disabled={busyKey === "policy" || !connected} value={String(machineMax)} options={CONC_OPTS} onValueChange={handleMachineCapChange} />} />
        <SettingsRow testId="compute-autoclaim-card" icon={<Zap className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />} title={t("computePool.autoClaimTitle")} description={<span className="font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">{t("computePool.autoClaimStats", { claimed: autoClaim.totalClaimed ?? autoClaim.claimedCount ?? 0, skipped: autoClaim.skippedConflictCount ?? autoClaim.conflictSkippedCount ?? 0 })}</span>} control={
          <>
            <SelectMenu size="sm" className="w-16" disabled={busyKey === "autoclaim" || !connected} value={String(acMax)} options={CONC_OPTS.slice(0, 6)} onValueChange={(v) => void handleAutoClaim({ enabled: autoClaim.enabled, maxConcurrent: Number.parseInt(v, 10) || 2 })} />
            <Button variant="outline" size="sm" data-testid="compute-autoclaim-trigger" disabled={busyKey === "autoclaim-run" || !connected} onClick={() => void handleAutoClaim()}><Play className="h-3 w-3" /><span>{t("computePool.autoClaimRunNow")}</span></Button>
            <Switch data-testid="compute-autoclaim-toggle" checked={Boolean(autoClaim.enabled)} disabled={busyKey === "autoclaim" || !connected} onCheckedChange={(enabled) => void handleAutoClaim({ enabled, maxConcurrent: acMax })} />
          </>
        } />
      </section>

      <section className="space-y-3">
        <div className="px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">{t("modelsView.configuredConnectionsCount", { count: providers.length })}</div>
        {providers.length === 0 ? (
          <EmptyDashedBox className="rounded-2xl bg-[var(--ai4j-surface-elevated)] py-10">
            <div className="text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">{t("modelsView.emptyTitle")}</div>
            <p className="mt-1 text-[12px] text-[var(--ai4j-text-dim)]">{t("modelsView.emptyDesc")}</p>
            <Button variant="primary" size="sm" className="mt-3" onClick={() => setConn({ ...EMPTY_CONN, mode: "add" })}><Plus className="h-3.5 w-3.5" /><span>{t("modelsView.addConnection")}</span></Button>
          </EmptyDashedBox>
        ) : (
          <div className="space-y-3">
            {providers.map((group) => (
              <ProviderModelGrid key={group.id} group={group} activeModel={activeModel} currentEffort={currentEffort} modelQuery={gridUi.query} capabilityFilter={gridUi.filter} expanded={Boolean(expandedLists[group.id])} fetching={gridUi.fetchingId === group.id} saving={gridUi.saving} onChangeModelQuery={(query) => patchGrid({ query })} onChangeCapabilityFilter={(filter) => patchGrid({ filter })} onToggleExpand={() => setExpandedLists((p) => ({ ...p, [group.id]: !p[group.id] }))} onRefresh={() => void handleRefreshGroup(group)} onEdit={() => setConn({ mode: "edit", title: group.title, provider: group.provider, protocol: group.protocol, baseUrl: group.baseUrl, apiKey: "", model: group.active && isConfigured ? activeModel : group.models[0]?.id || "", fetched: [], fetching: false })} onSelectModel={onSelectModel} workerWhitelistKeys={wlKeys} modelFailoverCounts={failoverCounts} busyWhitelistKey={busyKey} onToggleWorkerWhitelist={handleToggleWhitelist} />
            ))}
          </div>
        )}
      </section>

      {providers.length > 0 && (
        <section className={SETTINGS_CARD_CLS}>
          <SettingsRow testId="project-channel-restriction-card" icon={<Lock className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />} title={t("modelsRuntimes.projectChannelTitle")} description={t("modelsRuntimes.projectChannelDesc")} badge={<Badge variant={allowedProfiles.length > 0 ? "amber" : "default"}>{allowedProfiles.length > 0 ? t("modelsRuntimes.projectChannelRestricted", { count: allowedProfiles.length }) : t("modelsRuntimes.projectChannelUnrestricted")}</Badge>} control={allowedProfiles.length > 0 ? <Button variant="ghost" size="sm" disabled={busyKey === "policy"} onClick={() => void handleUpdatePolicy({ allowedProfiles: [] })}>{t("modelsRuntimes.projectChannelClear")}</Button> : undefined}>
            <div className="mt-3 flex flex-wrap gap-2">
              {providers.map((g) => {
                const selected = allowedProfiles.includes(g.title)
                return <button key={g.id} type="button" data-testid={`project-channel-toggle-${g.title}`} disabled={busyKey === "policy" || !connected} onClick={() => void handleUpdatePolicy({ allowedProfiles: selected ? allowedProfiles.filter((p) => p !== g.title) : [...allowedProfiles, g.title] })} className={cn("inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-[12px] transition-colors cursor-pointer", selected ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]")}><span>{g.title}</span><span className="font-mono text-[10.5px] opacity-70">{protocolLabel(g.protocol)}</span></button>
              })}
            </div>
          </SettingsRow>
        </section>
      )}

      <section className="space-y-2.5">
        <SettingsSectionHeader title={t("modelsRuntimes.externalRuntimesTitle")} subtitle={t("modelsRuntimes.externalRuntimesDesc")} actions={<Button variant="outline" size="sm" data-testid="add-external-runtime-btn" onClick={() => setExt({ ...EMPTY_EXT, open: true })}><Plus className="h-3.5 w-3.5" /><span>{t("modelsRuntimes.addExternalBtn")}</span></Button>} />
        {runtimes.length === 0 ? <EmptyDashedBox className="rounded-2xl">{t("modelsRuntimes.externalEmpty")}</EmptyDashedBox> : (
          <div className={cn(SETTINGS_DIVIDE_CARD_CLS, "overflow-hidden")}>
            {runtimes.map((item) => {
              const state = healthOf(item)
              const degraded = state !== "HEALTHY"
              const rowBusy = busyKey === item.id
              return (
                <div key={item.id} data-testid={`compute-account-${item.id}`} className={cn("flex flex-wrap items-center justify-between gap-3 px-5 py-3", item.enabled === false && "opacity-60")}>
                  <div className="min-w-[200px] flex-1 space-y-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{item.name}</span>
                      <Badge variant={item.runtimeType === "acp" ? "violet" : item.runtimeType === "a2a" ? "teal" : "blue"}>{item.runtimeType}</Badge>
                      <Badge variant={state === "HEALTHY" ? "emerald" : state === "COOLDOWN_429" ? "amber" : "rose"} data-testid={`compute-health-${item.id}`}>{HEALTH_KEYS[state] ? t(HEALTH_KEYS[state]) : state}</Badge>
                      {item.credentialSource === "provider-profile" ? <Badge variant="outline">{t("modelsRuntimes.credFromProfile")}</Badge> : (Boolean(item.apiKeyConfigured) || Boolean(item.secretEnvKeys?.length)) ? <Badge variant="outline" className="gap-1"><Lock className="h-2.5 w-2.5 text-emerald-500" /><span>{t("computePool.vaultStored")}</span></Badge> : null}
                      {item.builtin && <Badge variant="default">{t("computePool.builtinBadge")}</Badge>}
                    </div>
                    <div className="flex flex-wrap items-center gap-x-2.5 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-muted)]">
                      {(item.profileName || item.model || item.command) && <span className="text-[var(--ai4j-text-secondary)]">{[item.profileName, item.model || item.command].filter(Boolean).join(" / ")}</span>}
                      <span>{t("computePool.loadLabel", { inFlight: item.inFlight ?? item.activeSessions ?? 0, max: item.maxConcurrent ?? 1 })}</span>
                      {typeof item.emaLatencyMs === "number" && item.emaLatencyMs > 0 && <span>{t("computePool.latencyLabel", { ms: Math.round(item.emaLatencyMs) })}</span>}
                    </div>
                    {degraded && item.lastError && <div className="truncate text-[11px] text-rose-600 dark:text-rose-300">{item.lastError}</div>}
                  </div>
                  <div className="flex shrink-0 items-center gap-1">
                    <Button variant="outline" size="sm" data-testid={`compute-probe-${item.id}`} disabled={rowBusy || !connected} onClick={() => runRuntimeOp(item, () => probePoolRuntime(client, item.id), "computePool.toastProbed")}><Activity className="h-3 w-3" /><span>{t("computePool.probe")}</span></Button>
                    {degraded && <Button variant="outline" size="sm" data-testid={`compute-reset-${item.id}`} disabled={rowBusy || !connected} onClick={() => runRuntimeOp(item, () => resetRuntimeCircuit(client, item.id), "computePool.toastReset")}><RotateCcw className="h-3 w-3 text-amber-500" /><span>{t("computePool.resetCircuit")}</span></Button>}
                    <Button variant="destructive" size="icon-sm" data-testid={`compute-remove-${item.id}`} title={t("computePool.removeAccount")} aria-label={t("computePool.removeAccount")} disabled={rowBusy || Boolean(item.builtin)} onClick={() => runRuntimeOp(item, () => removePoolRuntime(client, item.id), "computePool.toastRemoved")}><Trash2 className="h-3.5 w-3.5" /></Button>
                  </div>
                </div>
              )
            })}
          </div>
        )}
      </section>

      {ragModelsSection}

      <ModelConnectionModal open={conn.mode !== null} title={conn.mode === "edit" ? t("modelsView.editConnectionTitle", { name: conn.title }) : t("modelsView.addConnectionTitle")} draftProtocol={conn.protocol} draftBaseUrl={conn.baseUrl} draftApiKey={conn.apiKey} draftModel={conn.model} modalFetched={conn.fetched} modalFetching={conn.fetching} saving={gridUi.saving} onClose={() => setConn(EMPTY_CONN)} onSelectProtocol={(protocol, provider) => patchConn({ protocol, provider })} onChangeBaseUrl={(baseUrl) => patchConn({ baseUrl })} onChangeApiKey={(apiKey) => patchConn({ apiKey })} onChangeModel={(model) => patchConn({ model })} onFetchModels={handleFetchInModal} onSave={() => !conn.model.trim() ? Promise.resolve() : runModelSave(async () => {
        await onSelectModel({ provider: conn.provider, protocol: conn.protocol, model: conn.model.trim(), baseUrl: conn.baseUrl.trim() || undefined, apiKey: conn.apiKey.trim() || undefined, reasoningEffort: currentEffort })
        setConn(EMPTY_CONN)
      })} />

      <Dialog open={ext.open} onOpenChange={(open) => patchExt({ open })}>
        <DialogContent data-testid="external-runtime-dialog" className="max-w-md">
          <DialogHeader><DialogTitle>{t("modelsRuntimes.addExternalBtn")}</DialogTitle><DialogDescription>{t("modelsRuntimes.externalRuntimesDesc")}</DialogDescription></DialogHeader>
          <div className="mt-3 space-y-3">
            <SegmentedControl<"acp" | "a2a"> fullWidth size="sm" value={ext.type} onValueChange={(type) => patchExt({ type })} options={[{ value: "acp", label: t("computePool.typeAcp") }, { value: "a2a", label: t("computePool.typeA2a") }]} />
            <div className="grid grid-cols-3 gap-2"><div className="col-span-2"><Input value={ext.name} onChange={(e) => patchExt({ name: e.target.value })} placeholder={t("computePool.fieldNamePlaceholder")} /></div><Input type="number" min={1} max={64} value={ext.maxConc} onChange={(e) => patchExt({ maxConc: e.target.value })} placeholder="2" /></div>
            {ext.type === "acp" ? (
              <>
                <div className="grid grid-cols-2 gap-2">{extInput("command", "computePool.fieldCommandPlaceholder")}{extInput("args", "computePool.fieldArgsPlaceholder")}</div>
                <div className="grid grid-cols-2 gap-2">
                  <SegmentedControl<"isolated" | "shared"> fullWidth size="sm" value={ext.isolation} onValueChange={(isolation) => patchExt({ isolation })} options={[{ value: "isolated", label: t("computePool.isolationIsolated") }, { value: "shared", label: t("computePool.isolationShared") }]} />
                  <SegmentedControl<"safe" | "auto" | "read-only"> fullWidth size="sm" value={ext.perm} onValueChange={(perm) => patchExt({ perm })} options={[{ value: "safe", label: t("computePool.permSafe") }, { value: "auto", label: t("computePool.permAuto") }, { value: "read-only", label: t("computePool.permReadOnly") }]} />
                </div>
              </>
            ) : <>{extInput("baseUrl", "computePool.fieldBaseUrlPlaceholder")}{extInput("token", "computePool.fieldTokenPlaceholder", "password")}</>}
          </div>
          <DialogFooter className="mt-4">
            <Button variant="ghost" size="sm" onClick={() => setExt(EMPTY_EXT)}>{t("computePool.cancel")}</Button>
            <Button variant="primary" size="sm" disabled={!ext.name.trim() || busyKey === "ext-save"} onClick={() => void handleSaveExternal()}>{t("computePool.save")}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
