import {
  Activity, AlertTriangle, Cpu, Layers, Lock, Play, Plus, RefreshCw, RotateCcw, Shield, Trash2, Zap,
} from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  configureAutoClaim, createPoolRuntime, getRuntimePoolStatus, probePoolRuntime, removePoolRuntime,
  resetRuntimeCircuit, toggleWorkerWhitelist, triggerAutoClaim, updateRuntimePoolPolicy,
  type AutoClaimConfigureInput,
} from "@/api/computePoolClient"
import { ModelConnectionModal } from "@/components/models/ModelConnectionModal"
import { formatHost, protocolLabel, ProviderModelGrid, type ProviderGroup } from "@/components/models/ProviderModelGrid"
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
  client: DesktopDaemonClient
  connected?: boolean
  config: ProviderConfigSnapshot | null
  activeModel: string
  activeProtocol: string
  activeEffort: string | null
  onSelectModel: (input: {
    provider: string; protocol: string; model: string; baseUrl?: string; apiKey?: string
    reasoningEffort?: string; contextWindow?: number; maxOutputTokens?: number
  }) => Promise<void>
  onFetchModels: (input: {
    provider?: string; baseUrl: string; apiKey?: string
  }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  ragModelsSection?: React.ReactNode
  onToast?: (msg: string) => void
  onPoolChanged?: () => void
  initialRuntimes?: RuntimeInstanceItem[]
  initialPool?: RuntimePoolSummary | null
}

const EFFORT_IDS = ["low", "medium", "high", "max"] as const
const CONCURRENCY_OPTIONS = [1, 2, 3, 4, 5, 6, 8, 12, 16].map((n) => ({ value: String(n), label: String(n) }))
const CARD_CLS = "rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"

interface ConnDraft {
  mode: "add" | "edit" | null; title: string; provider: string; protocol: string
  baseUrl: string; apiKey: string; model: string; fetched: string[]; fetching: boolean
}
interface ExtDraft {
  open: boolean; type: "acp" | "a2a"; name: string; command: string; args: string
  baseUrl: string; token: string; maxConc: string; isolation: "isolated" | "shared"; perm: "safe" | "auto" | "read-only"
}
const EMPTY_CONN: ConnDraft = { mode: null, title: "", provider: "openai", protocol: "chat", baseUrl: "", apiKey: "", model: "", fetched: [], fetching: false }
const EMPTY_EXT: ExtDraft = { open: false, type: "acp", name: "", command: "", args: "", baseUrl: "", token: "", maxConc: "2", isolation: "isolated", perm: "safe" }

function makeDescriptor(id: string, protocol: string, reasoning?: boolean): ModelDescriptor {
  const inferred = reasoning ?? /reason|r1|o1|o3|o4|sonnet|opus|gemini-2\.5|thinking|gpt-5|hy4/i.test(id)
  return {
    id, displayName: id, group: id.split(/[-/]/)[0] || "model", contextWindow: 0, maxOutputTokens: 0,
    reasoning: inferred, reasoningLevels: inferred ? ["off", "low", "medium", "high"] : [],
    inputModalities: ["text"], toolCall: true, recommendedProtocol: protocol,
  }
}

function resolveHealthState(item: RuntimeInstanceItem): RuntimeHealthState {
  const raw = (item.healthState || "").trim().toUpperCase()
  if (raw) return raw
  if ((item.authState || "").toLowerCase() === "expired") return "AUTH_EXPIRED"
  return item.health === "blocked" ? "CIRCUIT_OPEN" : "HEALTHY"
}

function mergeRuntimesWithPool(listItems: RuntimeInstanceItem[], poolItems?: RuntimeInstanceItem[]): RuntimeInstanceItem[] {
  if (!poolItems?.length) return listItems
  if (!listItems.length) return poolItems
  const byId = new Map<string, RuntimeInstanceItem>(listItems.map((item) => [item.id, item]))
  for (const live of poolItems) byId.set(live.id, byId.has(live.id) ? { ...byId.get(live.id)!, ...live } : live)
  return Array.from(byId.values())
}

export function ModelsAndRuntimesPanel({
  client, connected = true, config, activeModel, activeProtocol, activeEffort,
  onSelectModel, onFetchModels, ragModelsSection, onToast, onPoolChanged, initialRuntimes, initialPool,
}: ModelsAndRuntimesPanelProps) {
  const { t } = useTranslation()
  const [fetchedModels, setFetchedModels] = useState<Record<string, ModelDescriptor[]>>({})
  const [fetchingId, setFetchingId] = useState<string | null>(null)
  const [expandedLists, setExpandedLists] = useState<Record<string, boolean>>({})
  const [saving, setSaving] = useState(false)
  const [modelQuery, setModelQuery] = useState("")
  const [capabilityFilter, setCapabilityFilter] = useState<"all" | "reasoning" | "multimodal" | "large">("all")
  const [conn, setConn] = useState<ConnDraft>(EMPTY_CONN)
  const [ext, setExt] = useState<ExtDraft>(EMPTY_EXT)
  const [runtimes, setRuntimes] = useState<RuntimeInstanceItem[]>(() => mergeRuntimesWithPool(initialRuntimes ?? [], initialPool?.runtimes))
  const [pool, setPool] = useState<RuntimePoolSummary | null>(initialPool ?? null)
  const [refreshingPool, setRefreshingPool] = useState(false)
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  const loadPoolData = useCallback(async (silent = false) => {
    if (!connected) return
    if (!silent) setRefreshingPool(true)
    try {
      const [listRes, poolRes] = await Promise.all([
        client.request<{ runtimes?: RuntimeInstanceItem[] }>("GET", "/harness/runtimes").catch(() => ({ runtimes: [] as RuntimeInstanceItem[] })),
        getRuntimePoolStatus(client).catch(() => null),
      ])
      setRuntimes(mergeRuntimesWithPool(listRes.runtimes ?? [], poolRes?.runtimes))
      if (poolRes) setPool(poolRes)
      setErrorMsg(null)
    } catch (err) { setErrorMsg(err instanceof Error ? err.message : String(err)) } finally { setRefreshingPool(false) }
  }, [client, connected])

  useEffect(() => { void loadPoolData(Boolean(initialRuntimes || initialPool)) }, [loadPoolData, initialRuntimes, initialPool])

  const providers = useMemo<ProviderGroup[]>(() => {
    const fallbackUrl = config?.baseUrl || ""
    const activeProv = (config?.provider || "openai").toLowerCase()
    const activeProto = (activeProtocol || config?.protocol || "chat").toLowerCase()
    const list: ProviderGroup[] = []
    if (config?.profiles?.length) {
      for (const prof of config.profiles) {
        const proto = (prof.protocol || "chat").toLowerCase()
        const id = `profile-${prof.name}`
        const isCurrent = Boolean(config.activeProfile) && config.activeProfile === prof.name
        const models: ModelDescriptor[] = fetchedModels[id] ? [...fetchedModels[id]] : []
        if (prof.model && !models.some((m) => m.id === prof.model)) models.unshift(makeDescriptor(prof.model, proto))
        if (isCurrent && activeModel && activeModel !== "not configured" && !models.some((m) => m.id === activeModel)) models.unshift(makeDescriptor(activeModel, proto))
        list.push({ id, title: prof.name, provider: prof.provider || activeProv, protocol: proto, baseUrl: prof.baseUrl || fallbackUrl, active: isCurrent, models })
      }
    } else if (config?.configured || (activeModel && activeModel !== "not configured")) {
      const models: ModelDescriptor[] = fetchedModels["primary-active"] ? [...fetchedModels["primary-active"]] : []
      if (activeModel && activeModel !== "not configured" && !models.some((m) => m.id === activeModel)) models.unshift(makeDescriptor(activeModel, activeProto))
      list.push({ id: "primary-active", title: config?.activeProfile || config?.provider || t("modelsView.defaultConnection"), provider: activeProv, protocol: activeProto, baseUrl: fallbackUrl, active: true, models })
    }
    return list.sort((a, b) => Number(b.active) - Number(a.active))
  }, [activeModel, activeProtocol, config, fetchedModels, t])

  const activeGroup = providers.find((p) => p.active) ?? providers[0] ?? null
  const activeDesc = activeGroup?.models.find((m) => m.id.toLowerCase() === (activeModel || "").toLowerCase())
  const activeSupportsReasoning = !activeDesc || activeDesc.reasoning !== false || (activeDesc.reasoningLevels?.length ?? 0) > 0
  const rawEffort = (activeEffort || "medium").trim().toLowerCase()
  const currentEffort = !rawEffort || rawEffort === "default" || rawEffort === "off" ? "medium" : rawEffort

  const { workerWhitelistKeys, modelFailoverCounts, whitelistCount, failoverModelList } = useMemo(() => {
    const keys = new Set<string>()
    const providersByModel = new Map<string, Set<string>>()
    const entries = pool?.whitelistEntries ?? runtimes.filter((r) => r.workerWhitelist && r.enabled !== false && r.profileName && r.model)
    for (const e of entries) {
      if (e.enabled === false) continue
      const p = (e.profileName || "").trim().toLowerCase()
      const m = (e.model || "").trim().toLowerCase()
      if (!p || !m) continue
      keys.add(`${p}::${m}`)
      ;(providersByModel.get(m) ?? providersByModel.set(m, new Set()).get(m)!).add(p)
    }
    const counts: Record<string, number> = {}
    const failoverModels: string[] = []
    for (const [m, set] of providersByModel.entries()) { counts[m] = set.size; if (set.size >= 2) failoverModels.push(m) }
    for (const fp of pool?.modelFailoverPools ?? []) {
      const m = fp.model.toLowerCase()
      const n = Math.max(fp.profileNames?.length ?? 0, fp.totalCount ?? 0)
      counts[m] = Math.max(counts[m] ?? 0, n)
      if (n >= 2 && !failoverModels.includes(fp.model)) failoverModels.push(fp.model)
    }
    return { workerWhitelistKeys: keys, modelFailoverCounts: counts, whitelistCount: pool?.whitelistCount ?? keys.size, failoverModelList: failoverModels }
  }, [pool, runtimes])

  const activeAlerts = pool?.activeAlerts ?? []
  const autoClaim = pool?.autoClaim ?? { enabled: false, maxConcurrent: 2, totalClaimed: 0, skippedConflictCount: 0 }
  const effectiveAutoClaimMax = autoClaim.maxConcurrent ?? autoClaim.maxConcurrentWorkers ?? 2
  const effectiveAutoClaimClaimed = autoClaim.totalClaimed ?? autoClaim.claimedCount ?? 0
  const effectiveAutoClaimSkipped = autoClaim.skippedConflictCount ?? autoClaim.conflictSkippedCount ?? 0
  const machineMax = pool?.machineMaxConcurrent ?? 4
  const machineActive = pool?.machineActiveWorkers ?? pool?.totalInFlight ?? 0
  const machineQueued = pool?.machineQueuedWorkers ?? 0
  const allowedProfiles = pool?.projectPolicy?.allowedProfiles ?? []

  const runAction = async (key: string, fn: () => Promise<void>) => {
    setBusyKey(key); setErrorMsg(null)
    try { await fn(); onPoolChanged?.() } catch (err) { setErrorMsg(err instanceof Error ? err.message : String(err)) } finally { setBusyKey(null) }
  }

  const handleToggleWhitelist = (profileName: string, modelId: string, enabled: boolean) =>
    runAction(`${profileName.toLowerCase()}::${modelId.toLowerCase()}`, async () => {
      const res = await toggleWorkerWhitelist(client, { profileName, model: modelId, enabled })
      if (res.runtimePool) { setPool(res.runtimePool); if (res.runtimePool.runtimes) setRuntimes(res.runtimePool.runtimes) }
      else await loadPoolData(true)
      onToast?.(t("modelsRuntimes.whitelistUpdatedToast", { profile: profileName, model: modelId }))
    })

  const handleUpdatePolicy = (patch: { machineMaxConcurrent?: number; allowedProfiles?: string[] }) =>
    runAction("policy", async () => {
      const res = await updateRuntimePoolPolicy(client, patch)
      if (res.runtimePool) setPool(res.runtimePool)
      else setPool((prev) => ({
        activeAlerts: prev?.activeAlerts ?? [], ...prev,
        machineMaxConcurrent: res.machineMaxConcurrent, machineActiveWorkers: res.machineActiveWorkers, machineQueuedWorkers: res.machineQueuedWorkers,
        projectPolicy: { allowedProfiles: res.allowedProfiles, allowedChannels: res.allowedChannels, restricted: res.restricted, forbidGlobalMemory: prev?.projectPolicy?.forbidGlobalMemory ?? false },
      }))
      onToast?.(t("modelsRuntimes.policySavedToast"))
    })

  const handleUpdateAutoClaim = (input: AutoClaimConfigureInput) => runAction("autoclaim", async () => {
    const res = await configureAutoClaim(client, input)
    const nextAc = "autoClaim" in res && res.autoClaim ? res.autoClaim : (res as typeof autoClaim)
    setPool((prev) => ({ activeAlerts: prev?.activeAlerts ?? [], ...prev, autoClaim: nextAc }))
    onToast?.(t("computePool.autoClaimUpdated"))
  })

  const handleTriggerAutoClaim = () => runAction("autoclaim-run", async () => {
    const res = await triggerAutoClaim(client)
    const nextAc = res.autoClaim ?? (typeof res.enabled === "boolean" ? res : null)
    if (nextAc) setPool((prev) => ({ activeAlerts: prev?.activeAlerts ?? [], ...prev, autoClaim: nextAc as typeof autoClaim }))
    onToast?.(t("computePool.autoClaimTriggered"))
    await loadPoolData(true)
  })

  const handleSaveExternal = () => runAction("ext-save", async () => {
    const name = ext.name.trim()
    if (!name) return
    const maxConcurrent = Math.max(1, Math.min(64, Number.parseInt(ext.maxConc, 10) || 2))
    await createPoolRuntime(client, ext.type === "acp"
      ? { name, runtimeType: "acp", command: ext.command.trim() || undefined, args: ext.args.trim().split(/\s+/).filter(Boolean), isolationMode: ext.isolation, permissionMode: ext.perm, maxConcurrent, enabled: true }
      : { name, runtimeType: "a2a", baseUrl: ext.baseUrl.trim() || undefined, token: ext.token.trim() || undefined, maxConcurrent, enabled: true })
    setExt(EMPTY_EXT)
    onToast?.(t("computePool.toastSaved", { name }))
    await loadPoolData(true)
  })

  const handleRefreshGroup = async (group: ProviderGroup) => {
    if (!group.baseUrl) return
    setFetchingId(group.id)
    try {
      const res = await onFetchModels({ provider: group.provider, baseUrl: group.baseUrl })
      const descs = res.items?.length ? res.items : (res.models || []).map((id) => makeDescriptor(id, group.protocol))
      if (descs.length) { setFetchedModels((p) => ({ ...p, [group.id]: descs })); setExpandedLists((p) => ({ ...p, [group.id]: true })) }
    } finally { setFetchingId(null) }
  }

  const handleFetchInModal = async () => {
    if (!conn.baseUrl.trim()) return
    setConn((p) => ({ ...p, fetching: true }))
    try {
      const res = await onFetchModels({ provider: conn.provider, baseUrl: conn.baseUrl.trim(), apiKey: conn.apiKey.trim() || undefined })
      const ids = res.items?.length ? res.items.map((m) => m.id) : res.models || []
      setConn((p) => ({ ...p, fetched: ids, model: p.model.trim() ? p.model : ids[0] || "" }))
    } finally { setConn((p) => ({ ...p, fetching: false })) }
  }

  const handleSaveModal = async () => {
    if (!conn.model.trim()) return
    setSaving(true)
    try {
      await onSelectModel({ provider: conn.provider, protocol: conn.protocol, model: conn.model.trim(), baseUrl: conn.baseUrl.trim() || undefined, apiKey: conn.apiKey.trim() || undefined, reasoningEffort: currentEffort })
      setConn(EMPTY_CONN)
    } finally { setSaving(false) }
  }

  const handleEffortSwitch = async (nextEffort: string) => {
    if (!activeModel || activeModel === "not configured") return
    setSaving(true)
    try {
      await onSelectModel({ provider: activeGroup?.provider || config?.provider || "openai", protocol: activeGroup?.protocol || activeProtocol || "chat", model: activeModel, baseUrl: activeGroup?.baseUrl || config?.baseUrl || undefined, reasoningEffort: nextEffort })
    } finally { setSaving(false) }
  }

  const renderHealthBadge = (item: RuntimeInstanceItem) => {
    const state = resolveHealthState(item)
    const variant = state === "HEALTHY" ? "emerald" : state === "COOLDOWN_429" ? "amber" : "rose"
    const labelMap: Record<string, string> = {
      HEALTHY: t("computePool.healthHealthy"), COOLDOWN_429: t("computePool.healthCooldown429"),
      QUOTA_EXHAUSTED: t("computePool.healthQuotaExhausted"), AUTH_EXPIRED: t("computePool.healthAuthExpired"),
      CIRCUIT_OPEN: t("computePool.healthCircuitOpen"),
    }
    return <Badge variant={variant} data-testid={`compute-health-${item.id}`}>{labelMap[state] || state}</Badge>
  }

  return (
    <div data-testid="models-runtimes-panel" className="space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-3 px-1">
        <div className="min-w-0 flex-1">
          <h2 className="flex items-center gap-2 text-[15.5px] font-semibold text-[var(--ai4j-text-primary)]"><Cpu className="h-4 w-4 text-[var(--ai4j-accent)]" /><span>{t("modelsRuntimes.title")}</span></h2>
          <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.subtitle")}</p>
        </div>
        <div className="flex shrink-0 items-center gap-1.5">
          <Button variant="outline" size="sm" disabled={refreshingPool || !connected} onClick={() => void loadPoolData(false)}>
            <RefreshCw className={cn("h-3.5 w-3.5", refreshingPool && "animate-spin")} /><span>{t("computePool.refresh")}</span>
          </Button>
          <Button variant="primary" size="sm" data-testid="add-provider-btn" onClick={() => setConn({ ...EMPTY_CONN, mode: "add" })}>
            <Plus className="h-3.5 w-3.5" /><span>{t("modelsView.addConnection")}</span>
          </Button>
        </div>
      </div>

      {errorMsg && <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2 text-[12px] text-rose-600 dark:text-rose-300">{errorMsg}</div>}

      {activeAlerts.length > 0 && (
        <div data-testid="compute-pool-exhausted-banner" className="rounded-2xl border border-rose-500/35 bg-rose-500/10 px-4 py-3 text-rose-700 dark:text-rose-300">
          <div className="flex items-center gap-2 text-[12.5px] font-semibold"><AlertTriangle className="h-4 w-4 shrink-0 text-rose-500" /><span>{t("computePool.poolExhaustedTitle")}</span></div>
          <ul className="mt-1 space-y-0.5 text-[11.5px] opacity-90">
            {activeAlerts.map((a, idx) => <li key={a.alertId || `${a.poolGroup}-${idx}`}>{t("computePool.poolExhaustedItem", { pool: a.poolGroup, reason: a.reason || a.message ? ` (${a.reason || a.message})` : "" })}</li>)}
          </ul>
        </div>
      )}

      {/* Active Chat Model Hero */}
      <section className={cn(CARD_CLS, "px-5 py-4")}>
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="min-w-0">
            <div className="text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">{t("modelsView.currentModel")}</div>
            <div className="mt-1 flex items-center gap-2">
              <span className={cn("h-2 w-2 shrink-0 rounded-full", activeModel && activeModel !== "not configured" ? "bg-emerald-500" : "bg-[var(--ai4j-border-strong)]")} />
              <span className="truncate font-mono text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{activeModel && activeModel !== "not configured" ? activeModel : t("modelsView.unconfiguredModel")}</span>
            </div>
            <div className="mt-1 flex flex-wrap items-center gap-1.5 text-[12px] text-[var(--ai4j-text-dim)]">
              <span>{activeGroup?.title || config?.provider || t("modelsView.disconnected")}</span><span>·</span>
              <span>{protocolLabel(activeProtocol || config?.protocol || "chat")}</span>
              {(activeGroup?.baseUrl || config?.baseUrl) && <><span>·</span><span className="font-mono text-[11.5px]">{formatHost(activeGroup?.baseUrl || config?.baseUrl)}</span></>}
            </div>
          </div>
          {activeSupportsReasoning && (
            <div className="flex items-center gap-2">
              <span className="text-[12px] text-[var(--ai4j-text-dim)]">{t("modelsView.reasoningEffort")}</span>
              <SegmentedControl size="sm" value={currentEffort} disabled={saving || !activeModel || activeModel === "not configured"} onValueChange={(id) => void handleEffortSwitch(id)} options={EFFORT_IDS.map((id) => ({ value: id, label: t(`modelsView.effort.${id}`) }))} />
            </div>
          )}
        </div>
      </section>

      {/* D22: Worker Whitelist Status + Machine Global Concurrency Cap + AutoClaim */}
      <section className={cn(CARD_CLS, "divide-y divide-[var(--ai4j-border-subtle)]")}>
        <div data-testid="worker-whitelist-status" className="flex flex-wrap items-center justify-between gap-2 px-5 py-3 text-[12px]">
          <div className="flex min-w-0 flex-1 items-center gap-2 text-[var(--ai4j-text-secondary)]">
            <Shield className={cn("h-3.5 w-3.5 shrink-0", whitelistCount > 0 ? "text-emerald-500" : "text-[var(--ai4j-text-dim)]")} />
            <span>{whitelistCount > 0 ? t("modelsRuntimes.whitelistActiveBanner", { count: whitelistCount }) : t("modelsRuntimes.whitelistFallbackBanner")}</span>
          </div>
          {failoverModelList.length > 0 && <Badge variant="emerald" data-testid="failover-pools-summary">{t("modelsRuntimes.failoverPoolSummary", { models: failoverModelList.join(", ") })}</Badge>}
        </div>

        <div data-testid="machine-max-concurrent-control" className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5">
          <div className="min-w-[200px] flex-1">
            <div className="flex items-center gap-2 text-[13px] font-medium text-[var(--ai4j-text-primary)]">
              <Layers className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("modelsRuntimes.machineCapTitle")}</span>
              <span className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.machineCapLive", { active: machineActive, max: machineMax, queued: machineQueued })}</span>
            </div>
            <p className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.machineCapDesc")}</p>
          </div>
          <SelectMenu size="sm" className="w-20" disabled={busyKey === "policy" || !connected} value={String(machineMax)} options={CONCURRENCY_OPTIONS}
            onValueChange={(v) => { const n = Number.parseInt(v, 10); if (Number.isFinite(n) && n >= 1) void handleUpdatePolicy({ machineMaxConcurrent: n }) }} />
        </div>

        <div data-testid="compute-autoclaim-card" className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5">
          <div className="min-w-[200px] flex-1">
            <div className="flex items-center gap-2 text-[13px] font-medium text-[var(--ai4j-text-primary)]"><Zap className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("computePool.autoClaimTitle")}</span></div>
            <div className="mt-0.5 font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">{t("computePool.autoClaimStats", { claimed: effectiveAutoClaimClaimed, skipped: effectiveAutoClaimSkipped })}</div>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            <SelectMenu size="sm" className="w-16" disabled={busyKey === "autoclaim" || !connected} value={String(effectiveAutoClaimMax)} options={CONCURRENCY_OPTIONS.slice(0, 6)} onValueChange={(v) => void handleUpdateAutoClaim({ enabled: autoClaim.enabled, maxConcurrent: Number.parseInt(v, 10) || 2 })} />
            <Button variant="outline" size="sm" data-testid="compute-autoclaim-trigger" disabled={busyKey === "autoclaim-run" || !connected} onClick={() => void handleTriggerAutoClaim()}><Play className="h-3 w-3" /><span>{t("computePool.autoClaimRunNow")}</span></Button>
            <Switch data-testid="compute-autoclaim-toggle" checked={Boolean(autoClaim.enabled)} disabled={busyKey === "autoclaim" || !connected} onCheckedChange={(next) => void handleUpdateAutoClaim({ enabled: next, maxConcurrent: effectiveAutoClaimMax })} />
          </div>
        </div>
      </section>

      {/* Model Providers & (Profile, model) Worker Whitelist */}
      <section className="space-y-3">
        <div className="px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">{t("modelsView.configuredConnectionsCount", { count: providers.length })}</div>
        {providers.length === 0 ? (
          <div className="flex flex-col items-center justify-center rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-10 text-center">
            <div className="text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">{t("modelsView.emptyTitle")}</div>
            <p className="mt-1 text-[12px] text-[var(--ai4j-text-dim)]">{t("modelsView.emptyDesc")}</p>
            <Button variant="primary" size="sm" className="mt-3" onClick={() => setConn({ ...EMPTY_CONN, mode: "add" })}><Plus className="h-3.5 w-3.5" /><span>{t("modelsView.addConnection")}</span></Button>
          </div>
        ) : (
          <div className="space-y-3">
            {providers.map((group) => (
              <ProviderModelGrid
                key={group.id} group={group} activeModel={activeModel} currentEffort={currentEffort} modelQuery={modelQuery} capabilityFilter={capabilityFilter}
                expanded={Boolean(expandedLists[group.id])} fetching={fetchingId === group.id} saving={saving}
                onChangeModelQuery={setModelQuery} onChangeCapabilityFilter={setCapabilityFilter}
                onToggleExpand={() => setExpandedLists((p) => ({ ...p, [group.id]: !p[group.id] }))} onRefresh={() => void handleRefreshGroup(group)}
                onEdit={() => setConn({ mode: "edit", title: group.title, provider: group.provider, protocol: group.protocol, baseUrl: group.baseUrl, apiKey: "", model: group.active && activeModel !== "not configured" ? activeModel : group.models[0]?.id || "", fetched: [], fetching: false })}
                onSelectModel={onSelectModel} workerWhitelistKeys={workerWhitelistKeys} modelFailoverCounts={modelFailoverCounts}
                busyWhitelistKey={busyKey} onToggleWorkerWhitelist={handleToggleWhitelist}
              />
            ))}
          </div>
        )}
      </section>

      {/* D23: Per-Project Channel Restriction */}
      {providers.length > 0 && (
        <section data-testid="project-channel-restriction-card" className={cn(CARD_CLS, "px-5 py-4")}>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <div className="flex items-center gap-2 text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                <Lock className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("modelsRuntimes.projectChannelTitle")}</span>
                <Badge variant={allowedProfiles.length > 0 ? "amber" : "default"}>
                  {allowedProfiles.length > 0 ? t("modelsRuntimes.projectChannelRestricted", { count: allowedProfiles.length }) : t("modelsRuntimes.projectChannelUnrestricted")}
                </Badge>
              </div>
              <p className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.projectChannelDesc")}</p>
            </div>
            {allowedProfiles.length > 0 && (
              <Button variant="ghost" size="sm" disabled={busyKey === "policy"} onClick={() => void handleUpdatePolicy({ allowedProfiles: [] })}>{t("modelsRuntimes.projectChannelClear")}</Button>
            )}
          </div>
          <div className="mt-3 flex flex-wrap gap-2">
            {providers.map((g) => {
              const selected = allowedProfiles.includes(g.title)
              return (
                <button key={g.id} type="button" data-testid={`project-channel-toggle-${g.title}`} disabled={busyKey === "policy" || !connected}
                  onClick={() => void handleUpdatePolicy({ allowedProfiles: selected ? allowedProfiles.filter((p) => p !== g.title) : [...allowedProfiles, g.title] })}
                  className={cn("inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-[12px] transition-colors cursor-pointer",
                    selected ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]")}>
                  <span>{g.title}</span><span className="font-mono text-[10.5px] opacity-70">{protocolLabel(g.protocol)}</span>
                </button>
              )
            })}
          </div>
        </section>
      )}

      {/* External CLI (ACP) & A2A Runtimes + Active Runtime Pool */}
      <section className="space-y-2.5">
        <div className="flex flex-wrap items-center justify-between gap-2 px-1">
          <div>
            <div className="text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{t("modelsRuntimes.externalRuntimesTitle")}</div>
            <p className="text-[11.5px] text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.externalRuntimesDesc")}</p>
          </div>
          <Button variant="outline" size="sm" data-testid="add-external-runtime-btn" onClick={() => setExt({ ...EMPTY_EXT, open: true })}>
            <Plus className="h-3.5 w-3.5" /><span>{t("modelsRuntimes.addExternalBtn")}</span>
          </Button>
        </div>

        {runtimes.length === 0 ? (
          <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-5 py-6 text-center text-[12px] text-[var(--ai4j-text-muted)]">{t("modelsRuntimes.externalEmpty")}</div>
        ) : (
          <div className={cn(CARD_CLS, "divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden")}>
            {runtimes.map((item) => {
              const degraded = resolveHealthState(item) !== "HEALTHY"
              const rowBusy = busyKey === item.id
              const vaultStored = Boolean(item.apiKeyConfigured) || Boolean(item.secretEnvKeys?.length)
              return (
                <div key={item.id} data-testid={`compute-account-${item.id}`} className={cn("flex flex-wrap items-center justify-between gap-3 px-5 py-3", item.enabled === false && "opacity-60")}>
                  <div className="min-w-[200px] flex-1 space-y-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{item.name}</span>
                      <Badge variant={item.runtimeType === "acp" ? "violet" : item.runtimeType === "a2a" ? "teal" : "blue"}>{item.runtimeType}</Badge>
                      {renderHealthBadge(item)}
                      {item.credentialSource === "provider-profile" ? <Badge variant="outline">{t("modelsRuntimes.credFromProfile")}</Badge>
                        : vaultStored ? <Badge variant="outline" className="gap-1"><Lock className="h-2.5 w-2.5 text-emerald-500" /><span>{t("computePool.vaultStored")}</span></Badge> : null}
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
                    <Button variant="outline" size="sm" data-testid={`compute-probe-${item.id}`} disabled={rowBusy || !connected}
                      onClick={() => void runAction(item.id, async () => { await probePoolRuntime(client, item.id); onToast?.(t("computePool.toastProbed", { name: item.name })); await loadPoolData(true) })}>
                      <Activity className="h-3 w-3" /><span>{t("computePool.probe")}</span>
                    </Button>
                    {degraded && (
                      <Button variant="outline" size="sm" data-testid={`compute-reset-${item.id}`} disabled={rowBusy || !connected}
                        onClick={() => void runAction(item.id, async () => { await resetRuntimeCircuit(client, item.id); onToast?.(t("computePool.toastReset", { name: item.name })); await loadPoolData(true) })}>
                        <RotateCcw className="h-3 w-3 text-amber-500" /><span>{t("computePool.resetCircuit")}</span>
                      </Button>
                    )}
                    <Button variant="destructive" size="icon-sm" data-testid={`compute-remove-${item.id}`} title={t("computePool.removeAccount")} aria-label={t("computePool.removeAccount")} disabled={rowBusy || Boolean(item.builtin)}
                      onClick={() => void runAction(item.id, async () => { await removePoolRuntime(client, item.id); onToast?.(t("computePool.toastRemoved", { name: item.name })); await loadPoolData(true) })}>
                      <Trash2 className="h-3.5 w-3.5" />
                    </Button>
                  </div>
                </div>
              )
            })}
          </div>
        )}
      </section>

      {ragModelsSection}

      <ModelConnectionModal
        open={conn.mode !== null} title={conn.mode === "edit" ? t("modelsView.editConnectionTitle", { name: conn.title }) : t("modelsView.addConnectionTitle")}
        draftProtocol={conn.protocol} draftBaseUrl={conn.baseUrl} draftApiKey={conn.apiKey} draftModel={conn.model}
        modalFetched={conn.fetched} modalFetching={conn.fetching} saving={saving} onClose={() => setConn(EMPTY_CONN)}
        onSelectProtocol={(protocol, provider) => setConn((p) => ({ ...p, protocol, provider }))}
        onChangeBaseUrl={(baseUrl) => setConn((p) => ({ ...p, baseUrl }))} onChangeApiKey={(apiKey) => setConn((p) => ({ ...p, apiKey }))}
        onChangeModel={(model) => setConn((p) => ({ ...p, model }))} onFetchModels={handleFetchInModal} onSave={handleSaveModal}
      />

      <Dialog open={ext.open} onOpenChange={(open) => setExt((p) => ({ ...p, open }))}>
        <DialogContent data-testid="external-runtime-dialog" className="max-w-md">
          <DialogHeader><DialogTitle>{t("modelsRuntimes.addExternalBtn")}</DialogTitle><DialogDescription>{t("modelsRuntimes.externalRuntimesDesc")}</DialogDescription></DialogHeader>
          <div className="mt-3 space-y-3">
            <SegmentedControl<"acp" | "a2a"> fullWidth size="sm" value={ext.type} onValueChange={(type) => setExt((p) => ({ ...p, type }))} options={[{ value: "acp", label: t("computePool.typeAcp") }, { value: "a2a", label: t("computePool.typeA2a") }]} />
            <div className="grid grid-cols-3 gap-2">
              <div className="col-span-2"><Input value={ext.name} onChange={(e) => setExt((p) => ({ ...p, name: e.target.value }))} placeholder={t("computePool.fieldNamePlaceholder")} /></div>
              <Input type="number" min={1} max={64} value={ext.maxConc} onChange={(e) => setExt((p) => ({ ...p, maxConc: e.target.value }))} placeholder="2" />
            </div>
            {ext.type === "acp" ? (
              <>
                <div className="grid grid-cols-2 gap-2">
                  <Input value={ext.command} onChange={(e) => setExt((p) => ({ ...p, command: e.target.value }))} placeholder={t("computePool.fieldCommandPlaceholder")} className="font-mono text-[12px]" />
                  <Input value={ext.args} onChange={(e) => setExt((p) => ({ ...p, args: e.target.value }))} placeholder={t("computePool.fieldArgsPlaceholder")} className="font-mono text-[12px]" />
                </div>
                <div className="grid grid-cols-2 gap-2">
                  <SegmentedControl<"isolated" | "shared"> fullWidth size="sm" value={ext.isolation} onValueChange={(isolation) => setExt((p) => ({ ...p, isolation }))} options={[{ value: "isolated", label: t("computePool.isolationIsolated") }, { value: "shared", label: t("computePool.isolationShared") }]} />
                  <SegmentedControl<"safe" | "auto" | "read-only"> fullWidth size="sm" value={ext.perm} onValueChange={(perm) => setExt((p) => ({ ...p, perm }))} options={[{ value: "safe", label: t("computePool.permSafe") }, { value: "auto", label: t("computePool.permAuto") }, { value: "read-only", label: t("computePool.permReadOnly") }]} />
                </div>
              </>
            ) : (
              <>
                <Input value={ext.baseUrl} onChange={(e) => setExt((p) => ({ ...p, baseUrl: e.target.value }))} placeholder={t("computePool.fieldBaseUrlPlaceholder")} className="font-mono text-[12px]" />
                <Input type="password" autoComplete="new-password" value={ext.token} onChange={(e) => setExt((p) => ({ ...p, token: e.target.value }))} placeholder={t("computePool.fieldTokenPlaceholder")} className="font-mono text-[12px]" />
              </>
            )}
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
