import { Check, ChevronUp, Loader2, Search, Settings2 } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import { formatWindow, protocolLabel } from "@/components/models/ProviderModelGrid"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { getInstanceModels } from "@/lib/acpCatalogModel"
import { cn } from "@/lib/utils"
import type { RuntimeInstanceItem } from "@/runtimeTypes"
import type { ModelDescriptor, ProviderConfigSnapshot } from "@/types"

interface ModelConfigPopoverProps {
  open: boolean; onToggle: () => void; onClose: () => void; model: string; protocol: string; reasoningEffort: string | null
  config: ProviderConfigSnapshot | null; activeModelMeta?: ModelDescriptor | null; catalog?: ModelDescriptor[]
  activeRuntimeId?: string | null; activeRuntimeName?: string | null; activeRuntimeType?: string | null
  activeRuntimeIcon?: string | null; activeRuntimeModel?: string | null; acpRuntimes?: RuntimeInstanceItem[]
  onSelectRuntime?: (runtimeId: string, model?: string | null) => Promise<void>
  onCatalogSynced?: (items: ModelDescriptor[]) => void; teamCollaborationEnabled?: boolean
  onToggleTeamCollaboration?: (next: boolean) => void; onSetReasoning: (effort: string) => void
  onSelectModel: (input: { provider: string; protocol?: string; model: string; baseUrl?: string; profileName?: string }) => Promise<void>
  onFetchModels: (input: { provider?: string; baseUrl: string }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  onOpenModelsPage: () => void
}

interface ModelOpt { key: string; group: string; displayName: string; sourceLabel: string; provider: string; protocol: string; model: string; baseUrl?: string; profileName?: string; contextWindow?: number }

const KNOWN_EFFORTS = new Set(["off", "none", "minimal", "low", "medium", "high", "xhigh", "max"])
const DEFAULT_EFFORTS = ["low", "medium", "high", "max"] as const
const isPlaceholderModelId = (raw?: string | null): boolean => {
  const clean = (raw || "").trim().toLowerCase()
  return !clean || clean === "not configured" || clean === "unconfigured" || clean === "none"
}
const formatCtx = (n?: number) => (!n || n <= 0 ? null : n >= 1000 ? formatWindow(n) : String(n))
const formatEffort = (e: string | null) => {
  const c = (e || "").trim().toLowerCase()
  return !c || c === "default" ? "Medium" : c === "off" || c === "none" ? "Off" : c.charAt(0).toUpperCase() + c.slice(1)
}
const groupTitle = (provider: string, protocol?: string) => {
  const p = (provider || "openai").trim()
  const proto = (protocol || "chat").trim().toLowerCase()
  return `${p.charAt(0).toUpperCase() + p.slice(1)} ${proto === "anthropic" ? "Anthropic" : protocolLabel(proto)}`
}

export function ModelConfigPopover({
  open, onToggle, onClose, model, protocol, reasoningEffort, config, activeModelMeta,
  activeRuntimeId = "sdk-default", activeRuntimeName, activeRuntimeType, activeRuntimeIcon, activeRuntimeModel,
  acpRuntimes = [], onSelectRuntime,
  catalog: externalCatalog, onCatalogSynced, onSetReasoning, onSelectModel, onFetchModels, onOpenModelsPage,
}: ModelConfigPopoverProps) {
  const { t } = useTranslation()
  const searchInputRef = useRef<HTMLInputElement | null>(null)
  const fetchedBaseRef = useRef<string | null>(null)
  const [search, setSearch] = useState("")
  const [localCatalog, setLocalCatalog] = useState<ModelDescriptor[]>([])
  const [loadingCatalog, setLoadingCatalog] = useState(false)
  const [switchingKey, setSwitchingKey] = useState<string | null>(null)

  const { effectiveCatalog, lookupMeta } = useMemo(() => {
    const map = new Map<string, ModelDescriptor>((externalCatalog ?? []).map((i) => [i.id, i]))
    for (const item of localCatalog) if (!map.has(item.id) || (item.contextWindow && !map.get(item.id)?.contextWindow)) map.set(item.id, item)
    const list = Array.from(map.values())
    const byKey = new Map<string, ModelDescriptor>(list.flatMap((i) => [[i.id, i], [i.id.toLowerCase(), i]]))
    return { effectiveCatalog: list, lookupMeta: (id: string) => byKey.get(id) ?? byKey.get(id.toLowerCase()) }
  }, [externalCatalog, localCatalog])

  const resolvedMeta = (activeModelMeta && (!model || activeModelMeta.id.toLowerCase() === model.toLowerCase())) ? activeModelMeta : (model ? lookupMeta(model) : undefined) ?? activeModelMeta ?? null
  const reasoningUnsupported = Boolean(resolvedMeta && resolvedMeta.reasoning === false && !resolvedMeta.reasoningLevels?.length)

  const effortOptions = useMemo(() => {
    const raw = (resolvedMeta?.reasoningLevels ?? []).filter((l) => {
      const low = l.trim().toLowerCase()
      return low.length > 0 && !["default", "auto", "off", "none"].includes(low)
    })
    const seen = new Set<string>()
    const build = (lvl: string) => {
      const low = lvl.trim().toLowerCase()
      return { value: low === "none" ? "off" : low, label: KNOWN_EFFORTS.has(low) ? t(`modelConfig.effortLevels.${low}.label`) : low.charAt(0).toUpperCase() + low.slice(1) }
    }
    const list = (raw.length > 0 ? raw : DEFAULT_EFFORTS).map(build).filter((o) => !seen.has(o.value) && Boolean(seen.add(o.value)))
    return list.length > 0 ? list : DEFAULT_EFFORTS.map(build)
  }, [resolvedMeta, t])

  const cleanEffort = (reasoningEffort || "").trim().toLowerCase()
  const effectiveEffort = !cleanEffort || cleanEffort === "default" || cleanEffort === "auto" ? "medium" : cleanEffort

  useEffect(() => {
    if (!open) return setSearch("")
    const timer = window.setTimeout(() => searchInputRef.current?.focus(), 25)
    const baseUrl = config?.baseUrl?.trim()
    if (baseUrl && !(fetchedBaseRef.current === baseUrl && effectiveCatalog.length > 0)) {
      fetchedBaseRef.current = baseUrl
      setLoadingCatalog(true)
      void onFetchModels({ provider: config?.provider, baseUrl }).then((res) => {
        const items: ModelDescriptor[] | null = res.items?.length ? res.items : Array.isArray(res.models) ? res.models.map((id) => ({ id, displayName: id, group: groupTitle(config?.provider || "openai", config?.protocol || protocol), reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: config?.protocol || protocol || "chat" })) : null
        if (items) {
          setLocalCatalog(items)
          onCatalogSynced?.(items)
        }
      }).catch(() => {}).finally(() => setLoadingCatalog(false))
    }
    return () => window.clearTimeout(timer)
  }, [open, config?.baseUrl, config?.provider, config?.protocol, protocol, effectiveCatalog.length, onFetchModels, onCatalogSynced])

  const isExternalAcp = Boolean(activeRuntimeId && activeRuntimeId !== "sdk-default" && activeRuntimeType === "acp")
  const isUnconfigured = !isExternalAcp && (Boolean(config && config.configured !== true) || isPlaceholderModelId(model))

  const acpSwitchOptions = useMemo(() => {
    const q = search.trim().toLowerCase()
    const out: Array<{ key: string; runtime: RuntimeInstanceItem; model: string | null; label: string; sub: string }> = []
    for (const rt of acpRuntimes) {
      if ((rt.runtimeType || "").toLowerCase() !== "acp") continue
      const models = getInstanceModels(rt)
      if (models.length === 0) {
        out.push({ key: `acp:${rt.id}`, runtime: rt, model: null, label: rt.name, sub: rt.version ? `v${rt.version}` : "ACP" })
      } else {
        for (const m of models) {
          out.push({ key: `acp:${rt.id}:${m}`, runtime: rt, model: m, label: models.length > 1 ? `${rt.name} · ${m}` : rt.name, sub: models.length === 1 ? m : (rt.version ? `v${rt.version}` : "ACP") })
        }
      }
    }
    return q ? out.filter((i) => `${i.label} ${i.sub} ${i.runtime.name}`.toLowerCase().includes(q)) : out
  }, [acpRuntimes, search])

  const groupedOptions = useMemo(() => {
    const items: ModelOpt[] = []
    const seen = new Set<string>()
    const activeProv = config?.provider || "openai"
    const activeLabel = config?.activeProfile || config?.provider || protocol || "chat"
    const curGroup = groupTitle(activeProv, protocol)
    for (const p of config?.profiles ?? []) {
      const key = `profile:${p.name}:${p.model}`
      if (p.model && !isPlaceholderModelId(p.model) && !seen.has(key)) {
        seen.add(key)
        items.push({ key, group: groupTitle(p.provider, p.protocol), displayName: p.model, sourceLabel: p.name, provider: p.provider, protocol: p.protocol || "chat", model: p.model, baseUrl: p.baseUrl, profileName: p.name, contextWindow: lookupMeta(p.model)?.contextWindow })
      }
    }
    if (!isUnconfigured && model && !isPlaceholderModelId(model) && !items.some((i) => i.model === model && i.protocol === protocol)) {
      items.push({ key: `active:${activeProv}:${model}`, group: curGroup, displayName: model, sourceLabel: activeLabel, provider: activeProv, protocol: protocol || "chat", model, baseUrl: config?.baseUrl || undefined, profileName: config?.activeProfile || undefined, contextWindow: (resolvedMeta ?? lookupMeta(model))?.contextWindow })
    }
    for (const m of effectiveCatalog) {
      if (!isPlaceholderModelId(m.id) && !items.some((i) => i.model === m.id && i.provider === activeProv)) {
        items.push({ key: `cat:${m.id}`, group: m.group?.trim() || curGroup, displayName: m.displayName || m.id, sourceLabel: m.ownedBy || activeLabel, provider: activeProv, protocol: m.recommendedProtocol || protocol || "chat", model: m.id, baseUrl: config?.baseUrl || undefined, profileName: config?.activeProfile || undefined, contextWindow: m.contextWindow })
      }
    }
    const q = search.trim().toLowerCase()
    const map = new Map<string, ModelOpt[]>()
    for (const item of q ? items.filter((i) => `${i.displayName} ${i.model} ${i.sourceLabel} ${i.group}`.toLowerCase().includes(q)) : items) (map.get(item.group) ?? map.set(item.group, []).get(item.group)!).push(item)
    return Array.from(map.entries())
  }, [config, model, protocol, effectiveCatalog, isUnconfigured, lookupMeta, resolvedMeta, search])

  const handlePickModel = async (opt: ModelOpt) => {
    setSwitchingKey(opt.key)
    try {
      if (isExternalAcp && onSelectRuntime) await onSelectRuntime("sdk-default")
      await onSelectModel({ provider: opt.provider, protocol: opt.protocol, model: opt.model, baseUrl: opt.baseUrl, profileName: opt.profileName })
      onClose()
    } finally { setSwitchingKey(null) }
  }
  const handlePickAcp = async (key: string, runtimeId: string, modelId: string | null) => {
    if (!onSelectRuntime) return
    setSwitchingKey(key)
    try {
      await onSelectRuntime(runtimeId, modelId)
      onClose()
    } finally { setSwitchingKey(null) }
  }
  const openModelsSettings = () => {
    onClose()
    onOpenModelsPage()
  }

  const triggerLabel = isExternalAcp
    ? (activeRuntimeModel ? `${activeRuntimeName || activeRuntimeId} · ${activeRuntimeModel}` : (activeRuntimeName || activeRuntimeId || "ACP"))
    : (isUnconfigured ? t("modelsView.unconfiguredModel") : model)

  return (
    <div className="relative flex min-w-0 items-center">
      <Popover open={open} onOpenChange={(next) => (next && !open ? onToggle() : !next && open ? onClose() : undefined)}>
        <Tip content={t("modelConfig.triggerTooltip")}>
          <PopoverTrigger asChild>
            <button type="button" data-testid="model-config-trigger" data-configured={isUnconfigured ? "false" : "true"} data-runtime-type={isExternalAcp ? "acp" : "ai4j-sdk"} aria-label={`${t("modelConfig.triggerTooltip")}: ${triggerLabel}`} className={cn("inline-flex h-7 min-w-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 text-[12px] transition-colors cursor-pointer", open ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}>
              {isExternalAcp ? (
                <>
                  <AgentCliIcon icon={activeRuntimeIcon} id={activeRuntimeId} name={activeRuntimeName} className="h-3.5 w-3.5 shrink-0" />
                  <span data-model-selector-label="true" className="max-w-[120px] truncate font-medium text-[var(--ai4j-text-primary)] sm:max-w-[160px]">{activeRuntimeName || activeRuntimeId || "ACP"}</span>
                  {activeRuntimeModel && <span data-model-selector-runtime-model="true" className="max-w-[110px] shrink-0 truncate rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] font-mono text-[11px] font-medium text-[var(--ai4j-text-muted)] sm:max-w-[160px]">{activeRuntimeModel}</span>}
                </>
              ) : (
                <>
                  <span data-model-selector-label="true" className={cn("max-w-[160px] truncate font-medium sm:max-w-[210px]", isUnconfigured ? "text-[var(--ai4j-text-muted)]" : "text-[var(--ai4j-text-primary)]")}>{triggerLabel}</span>
                  {!isUnconfigured && !reasoningUnsupported && effectiveEffort !== "off" && <span data-model-selector-effort="true" className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] text-[12px] font-medium text-[var(--ai4j-text-muted)]">{formatEffort(effectiveEffort)}</span>}
                </>
              )}
              <ChevronUp className={cn("h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)] transition-transform", !open && "rotate-180")} />
            </button>
          </PopoverTrigger>
        </Tip>
        <PopoverContent side="top" align="end" sideOffset={8} className="w-[348px] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
          <div className="flex max-h-[420px] flex-col">
            <div className="flex items-center gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
              <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
              <input ref={searchInputRef} type="text" value={search} onChange={(e) => setSearch(e.target.value)} placeholder={t("modelConfig.searchModelsPlaceholder")} className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none" />
              {loadingCatalog && <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-text-dim)]" />}
              <Tip content={t("modelConfig.manageModelsAndKeys")}><button type="button" aria-label={t("modelConfig.manageModelsAndKeys")} onClick={openModelsSettings} className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><Settings2 className="h-3.5 w-3.5" /></button></Tip>
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto p-1.5">
              {acpSwitchOptions.length > 0 && onSelectRuntime && (
                <div data-testid="model-config-acp-group" className="mb-2 border-b border-[var(--ai4j-border-subtle)] pb-1.5">
                  <div className="px-2.5 py-1 text-[12px] font-medium text-[var(--ai4j-text-dim)]">{t("agentsView.chatSwitcherAgentsGroup")}</div>
                  <div className="space-y-0.5">
                    {acpSwitchOptions.map((opt) => {
                      const isActive = isExternalAcp && activeRuntimeId === opt.runtime.id && (!opt.model || !activeRuntimeModel || activeRuntimeModel.toLowerCase() === opt.model.toLowerCase())
                      return (
                        <button key={opt.key} type="button" data-testid={`model-config-acp-${opt.runtime.id}`} disabled={switchingKey !== null} onClick={() => void handlePickAcp(opt.key, opt.runtime.id, opt.model)} className={cn("flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12px] transition-colors cursor-pointer", isActive ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
                          <span className="flex min-w-0 flex-1 items-center gap-2">
                            <AgentCliIcon icon={opt.runtime.icon} clientKind={opt.runtime.clientKind} id={opt.runtime.id} command={opt.runtime.command} name={opt.runtime.name} className="h-3.5 w-3.5 shrink-0" />
                            <span className="truncate">{opt.label}</span>
                            {opt.sub && <span className="truncate font-mono text-[11px] font-normal text-[var(--ai4j-text-dim)]">{opt.sub}</span>}
                          </span>
                          <span className="flex shrink-0 items-center">
                            {switchingKey === opt.key ? <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" /> : isActive ? <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /> : null}
                          </span>
                        </button>
                      )
                    })}
                  </div>
                </div>
              )}
              {groupedOptions.length === 0 ? (
                <div className="flex flex-col items-center gap-2.5 px-3 py-5 text-center text-xs text-[var(--ai4j-text-dim)]">
                  <span>{isUnconfigured ? t("modelsView.unconfiguredModel") : t("modelConfig.noMatchingModels")}</span>
                  <button
                    type="button"
                    data-testid="model-config-configure-provider-btn"
                    onClick={openModelsSettings}
                    className="inline-flex h-8 cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 text-xs font-medium text-[var(--ai4j-accent-fg)] shadow-xs transition-colors hover:bg-[var(--ai4j-accent-hover)]"
                  >
                    <Settings2 className="h-3.5 w-3.5" />
                    <span>{t("modelConfig.configureProviderCta")}</span>
                  </button>
                </div>
              ) : groupedOptions.map(([group, opts]) => (
                <div key={group} className="mb-1.5 last:mb-0">
                  <div className="px-2.5 py-1 text-[12px] font-medium text-[var(--ai4j-text-dim)]">{group}</div>
                  <div className="space-y-0.5">
                    {opts.map((opt) => {
                      const isActive = !isExternalAcp && opt.model === model && opt.protocol === protocol
                      const ctxBadge = formatCtx(opt.contextWindow)
                      return (
                        <button key={opt.key} type="button" disabled={switchingKey !== null} onClick={() => void handlePickModel(opt)} className={cn("flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12px] transition-colors cursor-pointer", isActive ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
                          <span className="min-w-0 flex-1 truncate"><span>{opt.displayName}</span>{opt.sourceLabel && <span className="ml-1.5 text-[12px] font-normal text-[var(--ai4j-text-dim)]">{opt.sourceLabel}</span>}</span>
                          <span className="flex shrink-0 items-center gap-1">{ctxBadge && <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] font-medium tabular-nums text-[var(--ai4j-text-muted)]">{ctxBadge}</span>}{switchingKey === opt.key ? <Loader2 className="ml-0.5 h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : isActive ? <Check className="ml-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /> : null}</span>
                        </button>
                      )
                    })}
                  </div>
                </div>
              ))}
              {isUnconfigured && groupedOptions.length > 0 && (
                <div className="mt-1 border-t border-[var(--ai4j-border-subtle)] pt-1.5">
                  <button
                    type="button"
                    data-testid="model-config-configure-provider-btn"
                    onClick={openModelsSettings}
                    className="flex h-8 w-full cursor-pointer items-center justify-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 text-xs font-medium text-[var(--ai4j-accent-fg)] shadow-xs transition-colors hover:bg-[var(--ai4j-accent-hover)]"
                  >
                    <Settings2 className="h-3.5 w-3.5" />
                    <span>{t("modelConfig.configureProviderCta")}</span>
                  </button>
                </div>
              )}
            </div>
            {!isExternalAcp && !reasoningUnsupported && effortOptions.length > 0 && (
              <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                <div className="mb-1.5 flex items-center justify-between text-[12px] text-[var(--ai4j-text-muted)]"><span>{t("modelConfig.reasoningEffortLabel")}</span><span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">{formatEffort(effectiveEffort)}</span></div>
                <SegmentedControl<string> size="sm" className="w-full" value={effectiveEffort} onValueChange={onSetReasoning} options={effortOptions.slice(0, 5)} />
              </div>
            )}
          </div>
        </PopoverContent>
      </Popover>
    </div>
  )
}
