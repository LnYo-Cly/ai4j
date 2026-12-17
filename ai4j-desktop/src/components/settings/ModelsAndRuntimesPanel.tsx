import { Activity, Cpu, Loader2, Plus } from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { ModelConnectionModal } from "@/components/models/ModelConnectionModal"
import { isProviderModelEnabled, ProviderModelGrid, type ProviderGroup, type ProviderProbeFeedback } from "@/components/models/ProviderModelGrid"
import { EmptyDashedBox, SETTINGS_CARD_CLS, SettingsSectionHeader, toErrMsg } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { hasConfiguredProvider, resolveModelConnectionState, type ModelConnectionState, type ModelProbeResult } from "@/lib/modelConnectionState"
import { cn } from "@/lib/utils"
import type { RuntimeInstanceItem, RuntimePoolSummary } from "@/runtimeTypes"
import type { ModelDescriptor, ProviderConfigSnapshot } from "@/types"

export interface ModelsAndRuntimesPanelProps {
  client: DesktopDaemonClient; connected?: boolean; config: ProviderConfigSnapshot | null
  activeModel: string; activeProtocol: string; activeEffort: string | null; modelCatalog?: ModelDescriptor[]
  onSelectModel: (input: { provider: string; protocol: string; model?: string; baseUrl?: string; apiKey?: string; customModels?: string[]; enabledModels?: string[]; profileName?: string; previousProfileName?: string; createNew?: boolean; activate?: boolean; reasoningEffort?: string; contextWindow?: number; maxOutputTokens?: number }) => Promise<void>
  onFetchModels: (input: { profileName?: string; provider?: string; baseUrl: string; apiKey?: string }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  onDeleteProvider?: (profileName: string) => Promise<void>
  ragModelsSection?: React.ReactNode; onOpenAgents?: () => void; onToast?: (msg: string) => void; onPoolChanged?: () => void
  initialRuntimes?: RuntimeInstanceItem[]; initialPool?: RuntimePoolSummary | null
  initialProbeResult?: ModelProbeResult | null
}

type CapabilityFilter = "all" | "reasoning" | "multimodal" | "large"
const EFFORTS = ["low", "medium", "high", "max"] as const
const EMPTY_CONN = { mode: null as "add" | "edit" | null, title: "", name: "", provider: "openai", protocol: "chat", baseUrl: "", apiKey: "", customModels: [] as string[], enabledModels: null as string[] | null, fetchedModels: [] as ModelDescriptor[], isActive: false }

const STATE_STYLE: Record<ModelConnectionState, { dot: string; pill: string; labelKey: string }> = {
  verified: { dot: "bg-[var(--ai4j-success-solid)]", pill: "border-[var(--ai4j-success-border)] bg-[var(--ai4j-success-soft)] text-[var(--ai4j-success)]", labelKey: "modelsView.stateVerified" },
  configured_unverified: { dot: "bg-[var(--ai4j-warning-solid)]", pill: "border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] text-[var(--ai4j-warning)]", labelKey: "modelsView.stateConfiguredUnverified" },
  failed: { dot: "bg-[var(--ai4j-danger-solid)]", pill: "border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]", labelKey: "modelsView.stateFailed" },
  unconfigured: { dot: "bg-[var(--ai4j-border-strong)]", pill: "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]", labelKey: "modelsView.stateUnconfigured" },
  unknown: { dot: "bg-[var(--ai4j-border-strong)]", pill: "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]", labelKey: "modelsView.stateUnknown" },
}

const makeDesc = (id: string, protocol: string): ModelDescriptor => {
  const reasoning = /reason|r1|o1|o3|o4|sonnet|opus|gemini-2\.5|thinking|gpt-5|hy4/i.test(id)
  return { id, displayName: id, group: id.split(/[-/]/)[0] || "model", contextWindow: 0, maxOutputTokens: 0, reasoning, reasoningLevels: reasoning ? ["off", "low", "medium", "high"] : [], inputModalities: ["text"], toolCall: false, recommendedProtocol: protocol }
}
const autoFetchKeyFor = (title: string, baseUrl: string, apiKeyMasked?: string) => `${title}::${baseUrl.trim().toLowerCase()}::${apiKeyMasked || ""}`

export function ModelsAndRuntimesPanel({
  client, connected = true, config, activeModel, activeProtocol, activeEffort, modelCatalog,
  onSelectModel, onFetchModels, onDeleteProvider, ragModelsSection, onToast, initialRuntimes, initialProbeResult,
}: ModelsAndRuntimesPanelProps) {
  const { t } = useTranslation()
  const autoFetchedRef = useRef<Set<string>>(new Set())
  const [fetchedModels, setFetchedModels] = useState<Record<string, ModelDescriptor[]>>({})
  const [expandedLists, setExpandedLists] = useState<Record<string, boolean>>({})
  const [queryByGroup, setQueryByGroup] = useState<Record<string, string>>({})
  const [filterByGroup, setFilterByGroup] = useState<Record<string, CapabilityFilter>>({})
  const [providerProbes, setProviderProbes] = useState<Record<string, ProviderProbeFeedback>>({})
  const [gridUi, setGridUi] = useState({ fetchingId: null as string | null, testingId: null as string | null, saving: false, verifying: false, deleting: false })
  const [conn, setConn] = useState(EMPTY_CONN)
  const [deleteTarget, setDeleteTarget] = useState<ProviderGroup | null>(null)
  const [probeResult, setProbeResult] = useState<ModelProbeResult | null>(initialProbeResult ?? null)

  const patchGrid = useCallback((p: Partial<typeof gridUi>) => setGridUi((prev) => ({ ...prev, ...p })), [])
  const patchConn = (p: Partial<typeof EMPTY_CONN>) => setConn((prev) => ({ ...prev, ...p }))

  useEffect(() => { setProbeResult(initialProbeResult ?? null) }, [config?.configured, config?.activeProfile, config?.baseUrl, activeModel, initialProbeResult])

  const configured = hasConfiguredProvider(config)
  const connectionState = resolveModelConnectionState({ connected, config, activeModel, probeResult, runtimes: initialRuntimes })
  const stateVisual = STATE_STYLE[connectionState]
  const displayActiveModel = configured && activeModel && activeModel !== "not configured" ? activeModel : t("modelsView.unconfiguredModel")

  const rawProviders = useMemo(() => {
    const fbUrl = config?.baseUrl || ""
    const activeProv = (config?.provider || "openai").toLowerCase()
    const list = config?.profiles?.length
      ? config.profiles.map((p) => ({
          id: `profile-${p.name}`, title: p.name, provider: p.provider || activeProv, protocol: (p.protocol || "chat").toLowerCase(),
          baseUrl: p.baseUrl || fbUrl, apiKeyMasked: p.apiKeyMasked, active: Boolean(config.activeProfile) && config.activeProfile === p.name,
          defaultModel: p.model || "", customModelIds: Array.isArray(p.customModels) ? p.customModels : [], enabledModels: Array.isArray(p.enabledModels) ? p.enabledModels : null,
        }))
      : configured
        ? [{ id: "primary-active", title: config?.activeProfile || config?.provider || t("modelsView.defaultConnection"), provider: activeProv, protocol: (activeProtocol || config?.protocol || "chat").toLowerCase(), baseUrl: fbUrl, apiKeyMasked: config?.apiKeyMasked, active: true, defaultModel: "", customModelIds: [] as string[], enabledModels: null as string[] | null }]
        : []
    return list.sort((a, b) => Number(b.active) - Number(a.active))
  }, [activeProtocol, config, configured, t])

  useEffect(() => {
    if (!connected || !rawProviders.length) return
    let cancelled = false
    const pending = rawProviders.filter((g) => g.baseUrl && !autoFetchedRef.current.has(autoFetchKeyFor(g.title, g.baseUrl, g.apiKeyMasked)))
    if (!pending.length) return
    for (const g of pending) autoFetchedRef.current.add(autoFetchKeyFor(g.title, g.baseUrl, g.apiKeyMasked))
    void Promise.all(pending.map(async (g) => {
      try {
        const res = await onFetchModels({ profileName: g.title, provider: g.provider, baseUrl: g.baseUrl })
        if (cancelled) return
        const descs = res.items?.length ? res.items : (res.models || []).map((id) => makeDesc(id, g.protocol))
        if (descs.length) setFetchedModels((prev) => ({ ...prev, [g.id]: descs }))
      } catch {
        // Keep silent on background auto-discovery; manual Refresh surfaces errors.
      }
    }))
    return () => { cancelled = true }
  }, [connected, rawProviders, onFetchModels])

  const providers = useMemo<ProviderGroup[]>(() => rawProviders.map(({ defaultModel, ...g }) => {
    const seeded = fetchedModels[g.id] ?? (g.active && modelCatalog?.length ? modelCatalog : [])
    const models = [...seeded]
    const prependUnique = (id: string) => {
      if (id && id !== "not configured" && !models.some((m) => m.id === id)) models.unshift(makeDesc(id, g.protocol))
    }
    for (let i = g.customModelIds.length - 1; i >= 0; i -= 1) prependUnique(g.customModelIds[i])
    if (Array.isArray(g.enabledModels)) {
      for (let i = g.enabledModels.length - 1; i >= 0; i -= 1) prependUnique(g.enabledModels[i])
    }
    prependUnique(defaultModel)
    if (g.active && configured) prependUnique(activeModel)
    return { ...g, models }
  }), [rawProviders, fetchedModels, modelCatalog, configured, activeModel])

  const activeGroup = providers.find((p) => p.active) ?? providers[0] ?? null
  const activeDesc = activeGroup?.models.find((m) => m.id.toLowerCase() === (activeModel || "").toLowerCase())
  const activeSupportsReasoning = !activeDesc || activeDesc.reasoning !== false || (activeDesc.reasoningLevels?.length ?? 0) > 0
  const rawEffort = (activeEffort || "medium").trim().toLowerCase()
  const currentEffort = !rawEffort || rawEffort === "default" || rawEffort === "off" ? "medium" : rawEffort

  const runModelSave = async (fn: () => Promise<void>) => {
    patchGrid({ saving: true })
    try { await fn() } finally { patchGrid({ saving: false }) }
  }

  const runProviderProbe = async (group: ProviderGroup | null, modelId: string): Promise<{ ok: boolean; model?: string; testedModel?: string; latencyMs?: number; error?: string }> => {
    const probeFn = typeof client.probeModel === "function" ? client.probeModel.bind(client) : null
    if (!probeFn) {
      const baseUrl = (group?.baseUrl || config?.baseUrl || "").trim()
      if (!baseUrl) return { ok: false, error: "Missing baseUrl" }
      await onFetchModels({ profileName: group?.title, provider: group?.provider || config?.provider, baseUrl })
      return { ok: true, model: modelId, testedModel: modelId, latencyMs: 0 }
    }
    return probeFn({
      profileName: group?.title, provider: group?.provider || config?.provider, protocol: group?.protocol || activeProtocol || config?.protocol,
      baseUrl: group?.baseUrl || config?.baseUrl || undefined, model: modelId || undefined,
    })
  }

  const handleVerifyConnection = async () => {
    if (!configured) return
    patchGrid({ verifying: true })
    try {
      const targetModel = activeModel && activeModel !== "not configured" ? activeModel : (activeGroup?.models[0]?.id ?? "")
      const res = await runProviderProbe(activeGroup, targetModel)
      if (res.ok) {
        const ms = typeof res.latencyMs === "number" ? res.latencyMs : 0
        setProbeResult({ status: "verified", checkedAtMs: Date.now() })
        if (activeGroup) setProviderProbes((p) => ({ ...p, [activeGroup.id]: { status: "ok", testedModel: res.testedModel || targetModel, latencyMs: ms } }))
        onToast?.(t("modelsView.testPassedToast", { model: res.testedModel || targetModel, ms }))
      } else {
        const msg = res.error || t("modelsView.stateFailed")
        setProbeResult({ status: "failed", checkedAtMs: Date.now(), error: msg })
        if (activeGroup) setProviderProbes((p) => ({ ...p, [activeGroup.id]: { status: "error", testedModel: targetModel, error: msg } }))
        onToast?.(t("modelsView.testFailedToast", { msg }))
      }
    } catch (err) {
      const msg = toErrMsg(err)
      setProbeResult({ status: "failed", checkedAtMs: Date.now(), error: msg })
      if (activeGroup) setProviderProbes((p) => ({ ...p, [activeGroup.id]: { status: "error", error: msg } }))
      onToast?.(t("modelsView.testFailedToast", { msg }))
    } finally { patchGrid({ verifying: false }) }
  }

  const handleTestGroup = async (group: ProviderGroup) => {
    const firstEnabled = group.models.find((m) => isProviderModelEnabled(group.enabledModels, m.id))?.id ?? group.models[0]?.id ?? ""
    const targetModel = group.active && activeModel && activeModel !== "not configured" ? activeModel : firstEnabled
    if (!targetModel) return
    patchGrid({ testingId: group.id })
    try {
      const res = await runProviderProbe(group, targetModel)
      if (res.ok) {
        const ms = typeof res.latencyMs === "number" ? res.latencyMs : 0
        setProviderProbes((p) => ({ ...p, [group.id]: { status: "ok", testedModel: res.testedModel || targetModel, latencyMs: ms } }))
        if (group.active) setProbeResult({ status: "verified", checkedAtMs: Date.now() })
        onToast?.(t("modelsView.testPassedToast", { model: res.testedModel || targetModel, ms }))
      } else {
        const msg = res.error || t("modelsView.stateFailed")
        setProviderProbes((p) => ({ ...p, [group.id]: { status: "error", testedModel: targetModel, error: msg } }))
        if (group.active) setProbeResult({ status: "failed", checkedAtMs: Date.now(), error: msg })
        onToast?.(t("modelsView.testFailedToast", { msg }))
      }
    } catch (err) {
      const msg = toErrMsg(err)
      setProviderProbes((p) => ({ ...p, [group.id]: { status: "error", testedModel: targetModel, error: msg } }))
      if (group.active) setProbeResult({ status: "failed", checkedAtMs: Date.now(), error: msg })
      onToast?.(t("modelsView.testFailedToast", { msg }))
    } finally { patchGrid({ testingId: null }) }
  }

  const handleRefreshGroup = async (group: ProviderGroup) => {
    if (!group.baseUrl) return
    patchGrid({ fetchingId: group.id })
    try {
      const res = await onFetchModels({ profileName: group.title, provider: group.provider, baseUrl: group.baseUrl })
      const descs = res.items?.length ? res.items : (res.models || []).map((id) => makeDesc(id, group.protocol))
      if (descs.length) {
        setFetchedModels((p) => ({ ...p, [group.id]: descs }))
        setExpandedLists((p) => ({ ...p, [group.id]: true }))
      }
      onToast?.(t("modelsView.verifiedToast", { count: descs.length }))
    } catch (err) {
      const msg = toErrMsg(err)
      setProviderProbes((p) => ({ ...p, [group.id]: { status: "error", error: msg } }))
      onToast?.(t("modelsView.verifyFailedToast", { msg }))
    } finally { patchGrid({ fetchingId: null }) }
  }

  const handleConfirmDelete = async () => {
    if (!deleteTarget) return
    const target = deleteTarget
    patchGrid({ deleting: true })
    try {
      if (onDeleteProvider) {
        await onDeleteProvider(target.title)
      } else if (typeof client.deleteProvider === "function") {
        await client.deleteProvider(target.title)
        onToast?.(t("modelsView.deletedToast", { name: target.title }))
      }
      setFetchedModels((p) => { const next = { ...p }; delete next[target.id]; return next })
      setProviderProbes((p) => { const next = { ...p }; delete next[target.id]; return next })
      setDeleteTarget(null)
    } catch (err) {
      onToast?.(t("modelsView.deleteFailedToast", { msg: toErrMsg(err) }))
    } finally { patchGrid({ deleting: false }) }
  }

  const handleRemoveCustomModel = (group: ProviderGroup, modelId: string) => {
    const nextCustom = (group.customModelIds ?? []).filter((id) => id !== modelId)
    const nextEnabled = Array.isArray(group.enabledModels) ? group.enabledModels.filter((id) => id !== modelId) : undefined
    void runModelSave(() => onSelectModel({
      provider: group.provider, protocol: group.protocol, baseUrl: group.baseUrl || undefined,
      profileName: group.title, previousProfileName: group.title, customModels: nextCustom,
      ...(nextEnabled !== undefined ? { enabledModels: nextEnabled } : {}), activate: group.active,
    }))
  }

  const handleToggleModelEnabled = (group: ProviderGroup, modelId: string, nextEnabled: boolean) => {
    const current = Array.isArray(group.enabledModels) ? [...group.enabledModels] : group.models.map((m) => m.id)
    const nextList = nextEnabled ? (current.includes(modelId) ? current : [...current, modelId]) : current.filter((id) => id !== modelId)
    const fallbackModel = !nextEnabled && group.active && activeModel === modelId && nextList.length > 0 ? nextList[0] : undefined
    void runModelSave(() => onSelectModel({
      provider: group.provider, protocol: group.protocol, baseUrl: group.baseUrl || undefined,
      profileName: group.title, previousProfileName: group.title, enabledModels: nextList,
      ...(fallbackModel ? { model: fallbackModel } : {}), activate: group.active,
    }))
  }

  return (
    <div data-testid="models-runtimes-panel" className="min-w-0 space-y-5">
      <SettingsSectionHeader
        icon={<Cpu className="h-4 w-4 text-[var(--ai4j-text-muted)]" />}
        title={t("modelsRuntimes.title")}
        actions={
          <Button variant="primary" size="sm" data-testid="add-provider-btn" onClick={() => setConn({ ...EMPTY_CONN, mode: "add" })}>
            <Plus className="h-3.5 w-3.5" />
            <span>{t("modelsView.addConnection")}</span>
          </Button>
        }
      />

      <section data-testid="model-connection-status-card" data-connection-state={connectionState} className={cn(SETTINGS_CARD_CLS, "space-y-3 py-3.5")}>
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="min-w-0 flex-1 space-y-1">
            <div className="flex flex-wrap items-center gap-2">
              <span className="text-[12px] font-medium text-[var(--ai4j-text-muted)]">{t("modelsView.currentModel")}</span>
              {configured && activeGroup && (
                <span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-secondary)]">{activeGroup.title}</span>
              )}
              <span data-testid="model-connection-state-badge" className={cn("inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium", stateVisual.pill)}>
                <span data-testid="model-connection-dot" className={cn("h-1.5 w-1.5 shrink-0 rounded-full", stateVisual.dot)} />
                <span>
                  {connectionState === "verified" && activeGroup && typeof providerProbes[activeGroup.id]?.latencyMs === "number"
                    ? t("modelsView.testPassedInline", { ms: providerProbes[activeGroup.id].latencyMs })
                    : t(stateVisual.labelKey)}
                </span>
              </span>
            </div>
            <div className="truncate font-mono text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{displayActiveModel}</div>
            {!configured && <p className="text-[12px] text-[var(--ai4j-text-muted)]">{t("modelsView.unconfiguredBanner")}</p>}
            {probeResult?.status === "failed" && probeResult.error && <p className="truncate font-mono text-[11px] text-[var(--ai4j-danger)]">{probeResult.error}</p>}
          </div>
          {configured && (
            <div className="flex shrink-0 flex-wrap items-center gap-2">
              {activeSupportsReasoning && (
                <SegmentedControl size="sm" value={currentEffort} disabled={gridUi.saving} options={EFFORTS.map((id) => ({ value: id, label: t(`modelsView.effort.${id}`) }))} onValueChange={(next) => void runModelSave(() => onSelectModel({ provider: activeGroup?.provider || config?.provider || "openai", protocol: activeGroup?.protocol || activeProtocol || "chat", model: activeModel, baseUrl: activeGroup?.baseUrl || config?.baseUrl || undefined, profileName: activeGroup?.title, reasoningEffort: next }))} />
              )}
              <Tip content={t("modelsView.testActiveModelTooltip", { model: displayActiveModel })}>
                <Button variant="outline" size="sm" data-testid="verify-model-connection-btn" disabled={gridUi.verifying || !connected} onClick={() => void handleVerifyConnection()}>
                  {gridUi.verifying ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Activity className="h-3.5 w-3.5" />}
                  <span>{t(gridUi.verifying ? "modelsView.verifyingConnection" : "modelsView.testActiveModel")}</span>
                </Button>
              </Tip>
            </div>
          )}
        </div>
      </section>

      <section className="space-y-3">
        <h3 className="text-[14px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("modelsView.configuredConnectionsCount", { count: providers.length })}</h3>
        {providers.length === 0 ? (
          <EmptyDashedBox className="rounded-2xl bg-[var(--ai4j-surface-elevated)] py-8">
            <div className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{t("modelsView.emptyTitle")}</div>
            <p className="mt-1 text-xs text-[var(--ai4j-text-muted)]">{t("modelsView.emptyDesc")}</p>
          </EmptyDashedBox>
        ) : (
          <div className="space-y-3">
            {providers.map((group) => (
              <ProviderModelGrid
                key={group.id}
                group={group}
                activeModel={configured ? activeModel : ""}
                currentEffort={currentEffort}
                modelQuery={queryByGroup[group.id] ?? ""}
                capabilityFilter={filterByGroup[group.id] ?? "all"}
                expanded={Boolean(expandedLists[group.id])}
                fetching={gridUi.fetchingId === group.id}
                testing={gridUi.testingId === group.id}
                saving={gridUi.saving}
                connectionState={connectionState}
                probeFeedback={providerProbes[group.id] ?? null}
                onChangeModelQuery={(q) => setQueryByGroup((p) => ({ ...p, [group.id]: q }))}
                onChangeCapabilityFilter={(f) => setFilterByGroup((p) => ({ ...p, [group.id]: f }))}
                onToggleExpand={() => setExpandedLists((p) => ({ ...p, [group.id]: !p[group.id] }))}
                onRefresh={() => void handleRefreshGroup(group)}
                onTest={group.active ? undefined : () => void handleTestGroup(group)}
                onEdit={() => setConn({ mode: "edit", title: group.title, name: group.title, provider: group.provider, protocol: group.protocol, baseUrl: group.baseUrl, apiKey: "", customModels: [...(group.customModelIds ?? [])], enabledModels: Array.isArray(group.enabledModels) ? [...group.enabledModels] : null, fetchedModels: [...group.models], isActive: group.active })}
                onDelete={() => setDeleteTarget(group)}
                onRemoveCustomModel={(modelId) => handleRemoveCustomModel(group, modelId)}
                onToggleModelEnabled={(modelId, next) => handleToggleModelEnabled(group, modelId, next)}
                onSelectModel={(inp) => runModelSave(() => onSelectModel({ ...inp, activate: true }))}
              />
            ))}
          </div>
        )}
      </section>

      {ragModelsSection}

      <ModelConnectionModal
        open={conn.mode !== null}
        mode={conn.mode}
        profileTitle={conn.title}
        title={conn.mode === "edit" ? t("modelsView.editConnectionTitle", { name: conn.title }) : t("modelsView.addConnectionTitle")}
        draftName={conn.name}
        draftProvider={conn.provider}
        draftProtocol={conn.protocol}
        draftBaseUrl={conn.baseUrl}
        draftApiKey={conn.apiKey}
        draftCustomModels={conn.customModels}
        draftEnabledModels={conn.enabledModels}
        initialFetchedModels={conn.fetchedModels}
        saving={gridUi.saving}
        onClose={() => setConn(EMPTY_CONN)}
        onChangeName={(name) => patchConn({ name })}
        onSelectProtocol={(protocol, provider) => patchConn({ protocol, provider })}
        onChangeBaseUrl={(baseUrl) => patchConn({ baseUrl })}
        onChangeApiKey={(apiKey) => patchConn({ apiKey })}
        onChangeCustomModels={(customModels) => patchConn({ customModels })}
        onFetchModels={onFetchModels}
        onDelete={conn.mode === "edit" ? () => {
          const matched = providers.find((g) => g.title === conn.title)
          setConn(EMPTY_CONN)
          if (matched) setDeleteTarget(matched)
        } : undefined}
        onSave={({ customModels: finalCustomModels, enabledModels: finalEnabledModels, fetchedModels: modalFetched }) => !conn.baseUrl.trim() ? Promise.resolve() : runModelSave(async () => {
          const trimmedName = conn.name.trim()
          const isAdd = conn.mode === "add"
          const initialModel = isAdd ? (finalEnabledModels?.[0] || finalCustomModels[0]) : undefined
          const shouldActivate = isAdd ? (!configured && Boolean(initialModel)) : conn.isActive
          const profileName = trimmedName || (conn.mode === "edit" ? conn.title : undefined)
          await onSelectModel({
            provider: conn.provider,
            protocol: conn.protocol,
            ...(initialModel ? { model: initialModel } : {}),
            baseUrl: conn.baseUrl.trim(),
            apiKey: conn.apiKey.trim() || undefined,
            customModels: finalCustomModels,
            ...(finalEnabledModels !== undefined ? { enabledModels: finalEnabledModels } : {}),
            profileName,
            previousProfileName: conn.mode === "edit" ? conn.title : undefined,
            createNew: isAdd,
            activate: shouldActivate,
            reasoningEffort: currentEffort,
          })
          if (modalFetched?.length && profileName) {
            setFetchedModels((prev) => ({ ...prev, [`profile-${profileName}`]: modalFetched }))
          }
          setConn(EMPTY_CONN)
        })}
      />

      <Dialog open={deleteTarget !== null} onOpenChange={(next) => !next && !gridUi.deleting && setDeleteTarget(null)}>
        <DialogContent data-testid="delete-provider-confirm-dialog" className="max-w-sm">
          <DialogHeader><DialogTitle>{t("modelsView.deleteConfirmTitle", { name: deleteTarget?.title ?? "" })}</DialogTitle></DialogHeader>
          <p className="mt-2 text-[13px] leading-relaxed text-[var(--ai4j-text-secondary)]">
            {deleteTarget?.active ? t("modelsView.deleteConfirmActiveHint") : t("modelsView.deleteConfirmDesc")}
          </p>
          <div className="mt-5 flex items-center justify-end gap-2">
            <Button type="button" variant="ghost" size="sm" disabled={gridUi.deleting} onClick={() => setDeleteTarget(null)}>{t("common.cancel")}</Button>
            <Button
              type="button"
              variant="destructive"
              size="sm"
              data-testid="confirm-delete-provider-btn"
              disabled={gridUi.deleting}
              onClick={() => void handleConfirmDelete()}
            >
              {gridUi.deleting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{t("modelsView.delete")}</span>
            </Button>
          </div>
        </DialogContent>
      </Dialog>
    </div>
  )
}
