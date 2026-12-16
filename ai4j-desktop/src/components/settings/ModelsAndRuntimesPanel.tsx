import { Activity, Cpu, Loader2, Plus } from "lucide-react"
import type React from "react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { ModelConnectionModal } from "@/components/models/ModelConnectionModal"
import { ProviderModelGrid, type ProviderGroup, type ProviderProbeFeedback } from "@/components/models/ProviderModelGrid"
import { EmptyDashedBox, SETTINGS_CARD_CLS, SettingsSectionHeader, toErrMsg } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { hasConfiguredProvider, resolveModelConnectionState, type ModelConnectionState, type ModelProbeResult } from "@/lib/modelConnectionState"
import { cn } from "@/lib/utils"
import type { RuntimeInstanceItem, RuntimePoolSummary } from "@/runtimeTypes"
import type { ModelDescriptor, ProviderConfigSnapshot } from "@/types"

export interface ModelsAndRuntimesPanelProps {
  client: DesktopDaemonClient; connected?: boolean; config: ProviderConfigSnapshot | null
  activeModel: string; activeProtocol: string; activeEffort: string | null
  onSelectModel: (input: { provider: string; protocol: string; model: string; baseUrl?: string; apiKey?: string; profileName?: string; previousProfileName?: string; createNew?: boolean; reasoningEffort?: string; contextWindow?: number; maxOutputTokens?: number }) => Promise<void>
  onFetchModels: (input: { profileName?: string; provider?: string; baseUrl: string; apiKey?: string }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  ragModelsSection?: React.ReactNode; onOpenAgents?: () => void; onToast?: (msg: string) => void; onPoolChanged?: () => void
  initialRuntimes?: RuntimeInstanceItem[]; initialPool?: RuntimePoolSummary | null
  initialProbeResult?: ModelProbeResult | null
}

const EFFORTS = ["low", "medium", "high", "max"] as const
const EMPTY_CONN = { mode: null as "add" | "edit" | null, title: "", name: "", provider: "openai", protocol: "chat", baseUrl: "", apiKey: "", model: "", fetched: [] as string[], fetching: false }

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

export function ModelsAndRuntimesPanel({
  client, connected = true, config, activeModel, activeProtocol, activeEffort,
  onSelectModel, onFetchModels, ragModelsSection, onToast, initialRuntimes, initialProbeResult,
}: ModelsAndRuntimesPanelProps) {
  const { t } = useTranslation()
  const [fetchedModels, setFetchedModels] = useState<Record<string, ModelDescriptor[]>>({})
  const [expandedLists, setExpandedLists] = useState<Record<string, boolean>>({})
  const [providerProbes, setProviderProbes] = useState<Record<string, ProviderProbeFeedback>>({})
  const [gridUi, setGridUi] = useState({ fetchingId: null as string | null, testingId: null as string | null, saving: false, verifying: false, query: "", filter: "all" as "all" | "reasoning" | "multimodal" | "large" })
  const [conn, setConn] = useState(EMPTY_CONN)
  const [probeResult, setProbeResult] = useState<ModelProbeResult | null>(initialProbeResult ?? null)

  const patchGrid = useCallback((p: Partial<typeof gridUi>) => setGridUi((prev) => ({ ...prev, ...p })), [])
  const patchConn = (p: Partial<typeof EMPTY_CONN>) => setConn((prev) => ({ ...prev, ...p }))

  useEffect(() => { setProbeResult(initialProbeResult ?? null) }, [config?.configured, config?.activeProfile, config?.baseUrl, activeModel, initialProbeResult])

  const configured = hasConfiguredProvider(config)
  const connectionState = resolveModelConnectionState({ connected, config, activeModel, probeResult, runtimes: initialRuntimes })
  const stateVisual = STATE_STYLE[connectionState]
  const displayActiveModel = configured && activeModel && activeModel !== "not configured" ? activeModel : t("modelsView.unconfiguredModel")

  const providers = useMemo<ProviderGroup[]>(() => {
    const fbUrl = config?.baseUrl || ""
    const activeProv = (config?.provider || "openai").toLowerCase()
    const rawList = config?.profiles?.length
      ? config.profiles.map((p) => ({ id: `profile-${p.name}`, title: p.name, provider: p.provider || activeProv, protocol: (p.protocol || "chat").toLowerCase(), baseUrl: p.baseUrl || fbUrl, apiKeyMasked: p.apiKeyMasked, active: Boolean(config.activeProfile) && config.activeProfile === p.name, defaultModel: p.model }))
      : configured ? [{ id: "primary-active", title: config?.activeProfile || config?.provider || t("modelsView.defaultConnection"), provider: activeProv, protocol: (activeProtocol || config?.protocol || "chat").toLowerCase(), baseUrl: fbUrl, apiKeyMasked: config?.apiKeyMasked, active: true, defaultModel: "" }] : []
    return rawList.map(({ defaultModel, ...g }) => {
      const models = fetchedModels[g.id] ? [...fetchedModels[g.id]] : []
      if (defaultModel && !models.some((m) => m.id === defaultModel)) models.unshift(makeDesc(defaultModel, g.protocol))
      if (g.active && configured && activeModel && activeModel !== "not configured" && !models.some((m) => m.id === activeModel)) models.unshift(makeDesc(activeModel, g.protocol))
      return { ...g, models }
    }).sort((a, b) => Number(b.active) - Number(a.active))
  }, [activeModel, activeProtocol, config, configured, fetchedModels, t])

  const activeGroup = providers.find((p) => p.active) ?? providers[0] ?? null
  const activeDesc = activeGroup?.models.find((m) => m.id.toLowerCase() === (activeModel || "").toLowerCase())
  const activeSupportsReasoning = !activeDesc || activeDesc.reasoning !== false || (activeDesc.reasoningLevels?.length ?? 0) > 0
  const rawEffort = (activeEffort || "medium").trim().toLowerCase()
  const currentEffort = !rawEffort || rawEffort === "default" || rawEffort === "off" ? "medium" : rawEffort

  const runModelSave = async (fn: () => Promise<void>) => {
    patchGrid({ saving: true })
    try { await fn() } finally { patchGrid({ saving: false }) }
  }

  const runProviderProbe = async (
    group: ProviderGroup | null,
    modelId: string,
  ): Promise<{ ok: boolean; model?: string; testedModel?: string; latencyMs?: number; error?: string }> => {
    const probeFn = typeof client.probeModel === "function" ? client.probeModel.bind(client) : null
    if (!probeFn) {
      const baseUrl = (group?.baseUrl || config?.baseUrl || "").trim()
      if (!baseUrl) return { ok: false, error: "Missing baseUrl" }
      await onFetchModels({ profileName: group?.title, provider: group?.provider || config?.provider, baseUrl })
      return { ok: true, model: modelId, testedModel: modelId, latencyMs: 0 }
    }
    return probeFn({
      profileName: group?.title,
      provider: group?.provider || config?.provider,
      protocol: group?.protocol || activeProtocol || config?.protocol,
      baseUrl: group?.baseUrl || config?.baseUrl || undefined,
      model: modelId || undefined,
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
    const targetModel = group.active && activeModel && activeModel !== "not configured" ? activeModel : (group.models[0]?.id ?? "")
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

  const handleFetchInModal = async () => {
    if (!conn.baseUrl.trim()) return
    patchConn({ fetching: true })
    try {
      const res = await onFetchModels({ profileName: conn.mode === "edit" ? conn.title : undefined, provider: conn.provider, baseUrl: conn.baseUrl.trim(), apiKey: conn.apiKey.trim() || undefined })
      const ids = res.items?.length ? res.items.map((m) => m.id) : res.models || []
      setConn((p) => ({ ...p, fetched: ids, model: p.model.trim() ? p.model : ids[0] || "" }))
    } finally { patchConn({ fetching: false }) }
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
              <span data-testid="model-connection-state-badge" className={cn("inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium", stateVisual.pill)}>
                <span data-testid="model-connection-dot" className={cn("h-1.5 w-1.5 shrink-0 rounded-full", stateVisual.dot)} />
                <span>{t(stateVisual.labelKey)}</span>
              </span>
            </div>
            <div className="truncate font-mono text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{displayActiveModel}</div>
            {!configured && <p className="text-[12px] text-[var(--ai4j-text-muted)]">{t("modelsView.unconfiguredBanner")}</p>}
            {probeResult?.status === "failed" && probeResult.error && <p className="truncate font-mono text-[11px] text-[var(--ai4j-danger)]">{probeResult.error}</p>}
          </div>
          <div className="flex shrink-0 flex-wrap items-center gap-2">
            {configured && activeSupportsReasoning && (
              <SegmentedControl size="sm" value={currentEffort} disabled={gridUi.saving} options={EFFORTS.map((id) => ({ value: id, label: t(`modelsView.effort.${id}`) }))} onValueChange={(next) => void runModelSave(() => onSelectModel({ provider: activeGroup?.provider || config?.provider || "openai", protocol: activeGroup?.protocol || activeProtocol || "chat", model: activeModel, baseUrl: activeGroup?.baseUrl || config?.baseUrl || undefined, profileName: activeGroup?.title, reasoningEffort: next }))} />
            )}
            {configured ? (
              <Tip content={t("modelsView.testConnectionTooltip")}>
                <Button variant="outline" size="sm" data-testid="verify-model-connection-btn" disabled={gridUi.verifying || !connected} onClick={() => void handleVerifyConnection()}>
                  {gridUi.verifying ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Activity className="h-3.5 w-3.5" />}
                  <span>{t(gridUi.verifying ? "modelsView.verifyingConnection" : "modelsView.verifyConnection")}</span>
                </Button>
              </Tip>
            ) : (
              <Button variant="primary" size="sm" data-testid="unconfigured-add-connection-btn" onClick={() => setConn({ ...EMPTY_CONN, mode: "add" })}>
                <Plus className="h-3.5 w-3.5" /><span>{t("modelsView.addConnection")}</span>
              </Button>
            )}
          </div>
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
                modelQuery={gridUi.query}
                capabilityFilter={gridUi.filter}
                expanded={Boolean(expandedLists[group.id])}
                fetching={gridUi.fetchingId === group.id}
                testing={gridUi.testingId === group.id}
                saving={gridUi.saving}
                connectionState={connectionState}
                probeFeedback={providerProbes[group.id] ?? null}
                onChangeModelQuery={(query) => patchGrid({ query })}
                onChangeCapabilityFilter={(filter) => patchGrid({ filter })}
                onToggleExpand={() => setExpandedLists((p) => ({ ...p, [group.id]: !p[group.id] }))}
                onRefresh={() => void handleRefreshGroup(group)}
                onTest={() => void handleTestGroup(group)}
                onEdit={() => setConn({ mode: "edit", title: group.title, name: group.title, provider: group.provider, protocol: group.protocol, baseUrl: group.baseUrl, apiKey: "", model: group.active && configured ? activeModel : group.models[0]?.id || "", fetched: [], fetching: false })}
                onSelectModel={onSelectModel}
              />
            ))}
          </div>
        )}
      </section>

      {ragModelsSection}

      <ModelConnectionModal
        open={conn.mode !== null}
        mode={conn.mode}
        title={conn.mode === "edit" ? t("modelsView.editConnectionTitle", { name: conn.title }) : t("modelsView.addConnectionTitle")}
        draftName={conn.name}
        draftProtocol={conn.protocol}
        draftBaseUrl={conn.baseUrl}
        draftApiKey={conn.apiKey}
        draftModel={conn.model}
        modalFetched={conn.fetched}
        modalFetching={conn.fetching}
        saving={gridUi.saving}
        onClose={() => setConn(EMPTY_CONN)}
        onChangeName={(name) => patchConn({ name })}
        onSelectProtocol={(protocol, provider) => patchConn({ protocol, provider })}
        onChangeBaseUrl={(baseUrl) => patchConn({ baseUrl })}
        onChangeApiKey={(apiKey) => patchConn({ apiKey })}
        onChangeModel={(model) => patchConn({ model })}
        onFetchModels={handleFetchInModal}
        onSave={() => !conn.model.trim() ? Promise.resolve() : runModelSave(async () => {
          const trimmedName = conn.name.trim()
          await onSelectModel({
            provider: conn.provider,
            protocol: conn.protocol,
            model: conn.model.trim(),
            baseUrl: conn.baseUrl.trim() || undefined,
            apiKey: conn.apiKey.trim() || undefined,
            profileName: trimmedName || (conn.mode === "edit" ? conn.title : undefined),
            previousProfileName: conn.mode === "edit" ? conn.title : undefined,
            createNew: conn.mode === "add",
            reasoningEffort: currentEffort,
          })
          setConn(EMPTY_CONN)
        })}
      />
    </div>
  )
}
