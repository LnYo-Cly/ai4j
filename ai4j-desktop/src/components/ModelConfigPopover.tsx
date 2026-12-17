import { Check, ChevronDown, ChevronRight, ChevronUp, Loader2, RefreshCw, Search, Settings2 } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { formatHost, formatWindow, protocolLabel } from "@/components/models/ProviderModelGrid"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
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
  onFetchModels: (input: { profileName?: string; provider?: string; baseUrl: string }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  onOpenModelsPage: () => void
}

interface ModelOpt {
  key: string; displayName: string; provider: string; protocol: string; model: string
  baseUrl?: string; profileName?: string; contextWindow?: number
}
interface ProviderSection {
  id: string; name: string; provider: string; protocol: string; baseUrl?: string
  host: string; apiKeyMasked?: string; isActive: boolean; models: ModelOpt[]
}

const KNOWN_EFFORTS = new Set(["off", "none", "minimal", "low", "medium", "high", "xhigh", "max"])
const DEFAULT_EFFORTS = ["low", "medium", "high", "max"] as const
const PREVIEW_PER_PROVIDER = 5
const isPlaceholderModelId = (raw?: string | null): boolean => {
  const clean = (raw || "").trim().toLowerCase()
  return !clean || clean === "not configured" || clean === "unconfigured" || clean === "none"
}
const formatCtx = (n?: number) => (!n || n <= 0 ? null : n >= 1000 ? formatWindow(n) : String(n))
const formatEffort = (e: string | null) => {
  const c = (e || "").trim().toLowerCase()
  return !c || c === "default" ? "Medium" : c === "off" || c === "none" ? "Off" : c.charAt(0).toUpperCase() + c.slice(1)
}
const cacheKeyFor = (name: string, baseUrl?: string | null, apiKeyMasked?: string | null) =>
  `${name}::${(baseUrl || "").trim().toLowerCase()}::${(apiKeyMasked || "").trim()}`

export function ModelConfigPopover({
  open, onToggle, onClose, model, protocol, reasoningEffort, config, activeModelMeta,
  activeRuntimeId = "sdk-default", activeRuntimeType,
  onSelectRuntime,
  catalog: externalCatalog, onCatalogSynced, onSetReasoning, onSelectModel, onFetchModels, onOpenModelsPage,
}: ModelConfigPopoverProps) {
  const { t } = useTranslation()
  const searchInputRef = useRef<HTMLInputElement | null>(null)
  const fetchedKeysRef = useRef<Set<string>>(new Set())
  const [search, setSearch] = useState("")
  const [selectedProviderTab, setSelectedProviderTab] = useState<string | null>(null)
  const [expandedSections, setExpandedSections] = useState<Record<string, boolean>>({})
  const [catalogByProfile, setCatalogByProfile] = useState<Record<string, ModelDescriptor[]>>({})
  const [loadingCatalog, setLoadingCatalog] = useState(false)
  const [switchingKey, setSwitchingKey] = useState<string | null>(null)

  const activeProfileName = (config?.activeProfile || "").trim()
  const activeProv = (config?.provider || "openai").trim()
  const activeBaseUrl = (config?.baseUrl || "").trim()
  const activeProfileKey = activeProfileName || `${activeProv}-default`
  const activeKeyMasked = config?.apiKeyMasked

  const { effectiveActiveCatalog, lookupMeta } = useMemo(() => {
    const map = new Map<string, ModelDescriptor>((externalCatalog ?? []).map((i) => [i.id, i]))
    const activeLocal = catalogByProfile[cacheKeyFor(activeProfileKey, activeBaseUrl, activeKeyMasked)] ?? []
    for (const item of activeLocal) if (!map.has(item.id) || (item.contextWindow && !map.get(item.id)?.contextWindow)) map.set(item.id, item)
    const list = Array.from(map.values())
    const byKey = new Map<string, ModelDescriptor>()
    for (const item of list) { byKey.set(item.id, item); byKey.set(item.id.toLowerCase(), item) }
    for (const items of Object.values(catalogByProfile)) {
      for (const item of items) {
        if (!byKey.has(item.id)) byKey.set(item.id, item)
        if (!byKey.has(item.id.toLowerCase())) byKey.set(item.id.toLowerCase(), item)
      }
    }
    return { effectiveActiveCatalog: list, lookupMeta: (id: string) => byKey.get(id) ?? byKey.get(id.toLowerCase()) }
  }, [externalCatalog, catalogByProfile, activeProfileKey, activeBaseUrl, activeKeyMasked])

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

  const isExternalAcp = Boolean(activeRuntimeId && activeRuntimeId !== "sdk-default" && activeRuntimeType === "acp")
  const isUnconfigured = Boolean(config && config.configured !== true) || isPlaceholderModelId(model)

  const rawProfiles = useMemo(() => {
    const list = config?.profiles ?? []
    if (list.length > 0) {
      return list.map((p) => ({
        name: p.name,
        provider: p.provider || activeProv,
        protocol: (p.protocol || protocol || "chat").toLowerCase(),
        baseUrl: (p.baseUrl || "").trim() || undefined,
        model: p.model,
        customModels: Array.isArray(p.customModels) ? p.customModels : [],
        enabledModels: Array.isArray(p.enabledModels) ? p.enabledModels : null,
        apiKeyMasked: p.apiKeyMasked,
        isActive: activeProfileName ? p.name === activeProfileName : p.provider === activeProv && (!p.baseUrl || p.baseUrl === activeBaseUrl),
      })).sort((a, b) => Number(b.isActive) - Number(a.isActive))
    }
    if (isUnconfigured) return []
    return [{
      name: activeProfileKey,
      provider: activeProv,
      protocol: (protocol || config?.protocol || "chat").toLowerCase(),
      baseUrl: activeBaseUrl || undefined,
      model: isPlaceholderModelId(model) ? undefined : model,
      customModels: [] as string[],
      enabledModels: null as string[] | null,
      apiKeyMasked: config?.apiKeyMasked,
      isActive: true,
    }]
  }, [config, activeProv, activeBaseUrl, activeProfileName, activeProfileKey, protocol, model, isUnconfigured])

  const fetchProfilesCatalogs = useCallback((targets: typeof rawProfiles) => {
    if (!targets.length) return
    setLoadingCatalog(true)
    void Promise.all(targets.map(async (p) => {
      const key = cacheKeyFor(p.name, p.baseUrl, p.apiKeyMasked)
      fetchedKeysRef.current.add(key)
      try {
        const res = await onFetchModels({ profileName: p.name, provider: p.provider, baseUrl: p.baseUrl! })
        const items: ModelDescriptor[] | null = res.items?.length
          ? res.items
          : Array.isArray(res.models)
            ? res.models.map((id) => ({ id, displayName: id, group: p.name, reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: p.protocol || "chat" }))
            : null
        if (items && items.length > 0) {
          setCatalogByProfile((prev) => ({ ...prev, [key]: items }))
          if (p.isActive) onCatalogSynced?.(items)
        }
      } catch {
        fetchedKeysRef.current.delete(key)
      }
    })).finally(() => setLoadingCatalog(false))
  }, [onFetchModels, onCatalogSynced])

  useEffect(() => {
    if (!open) {
      setSearch("")
      return
    }
    const timer = window.setTimeout(() => searchInputRef.current?.focus(), 25)
    const targets = rawProfiles.filter((p) => p.baseUrl && !fetchedKeysRef.current.has(cacheKeyFor(p.name, p.baseUrl, p.apiKeyMasked)))
    fetchProfilesCatalogs(targets)
    return () => window.clearTimeout(timer)
  }, [open, rawProfiles, fetchProfilesCatalogs])

  useEffect(() => {
    const validKeys = new Set(rawProfiles.map((p) => cacheKeyFor(p.name, p.baseUrl, p.apiKeyMasked)))
    for (const k of Array.from(fetchedKeysRef.current)) {
      if (!validKeys.has(k)) fetchedKeysRef.current.delete(k)
    }
    setCatalogByProfile((prev) => {
      const keys = Object.keys(prev)
      if (keys.every((k) => validKeys.has(k))) return prev
      const next: Record<string, ModelDescriptor[]> = {}
      for (const k of keys) if (validKeys.has(k)) next[k] = prev[k]
      return next
    })
    if (selectedProviderTab && !rawProfiles.some((p) => p.name === selectedProviderTab)) {
      setSelectedProviderTab(null)
    }
  }, [rawProfiles, selectedProviderTab])

  const { hostCounts, hostDistinctMasks } = useMemo(() => {
    const counts = new Map<string, number>()
    const masks = new Map<string, Set<string>>()
    for (const p of rawProfiles) {
      const h = formatHost(p.baseUrl).toLowerCase()
      if (!h) continue
      counts.set(h, (counts.get(h) ?? 0) + 1)
      if (p.apiKeyMasked) {
        let set = masks.get(h)
        if (!set) { set = new Set<string>(); masks.set(h, set) }
        set.add(p.apiKeyMasked)
      }
    }
    return { hostCounts: counts, hostDistinctMasks: masks }
  }, [rawProfiles])

  const providerSections = useMemo<ProviderSection[]>(() => {
    const q = search.trim().toLowerCase()
    const sections: ProviderSection[] = []

    for (const p of rawProfiles) {
      if (selectedProviderTab && p.name !== selectedProviderTab) continue
      const key = cacheKeyFor(p.name, p.baseUrl, p.apiKeyMasked)
      const fetched = p.isActive
        ? (catalogByProfile[key]?.length ? catalogByProfile[key] : effectiveActiveCatalog)
        : (catalogByProfile[key] ?? [])
      const seenIds = new Set<string>()
      const enabledSet = Array.isArray(p.enabledModels) ? new Set(p.enabledModels) : null
      const opts: ModelOpt[] = []
      const pushModel = (id: string, displayName: string, optProto: string, ctxWin?: number) => {
        if (!id || isPlaceholderModelId(id) || seenIds.has(id) || (enabledSet && !enabledSet.has(id))) return
        seenIds.add(id)
        opts.push({
          key: `${p.name}::${optProto}::${id}`,
          displayName: displayName || id,
          provider: p.provider,
          protocol: optProto || p.protocol || "chat",
          model: id,
          baseUrl: p.baseUrl,
          profileName: p.name,
          contextWindow: ctxWin ?? lookupMeta(id)?.contextWindow,
        })
      }
      if (p.isActive && !isUnconfigured && model && !isPlaceholderModelId(model)) {
        pushModel(model, model, protocol || p.protocol || "chat", (resolvedMeta ?? lookupMeta(model))?.contextWindow)
      }
      if (p.model && !isPlaceholderModelId(p.model)) {
        pushModel(p.model, p.model, p.protocol || "chat")
      }
      for (const customId of p.customModels) {
        pushModel(customId, customId, p.protocol || "chat")
      }
      for (const m of fetched) {
        pushModel(m.id, m.displayName || m.id, p.protocol || m.recommendedProtocol || "chat", m.contextWindow)
      }
      for (const enabledId of p.enabledModels ?? []) {
        pushModel(enabledId, enabledId, p.protocol || "chat")
      }
      const host = formatHost(p.baseUrl)
      const sectionMatchesQuery = !q || `${p.name} ${p.provider} ${protocolLabel(p.protocol)} ${host} ${p.apiKeyMasked || ""}`.toLowerCase().includes(q)
      const filteredOpts = q && !sectionMatchesQuery
        ? opts.filter((o) => `${o.model} ${o.displayName}`.toLowerCase().includes(q))
        : opts
      if (filteredOpts.length > 0) {
        sections.push({
          id: p.name,
          name: p.name,
          provider: p.provider,
          protocol: p.protocol,
          baseUrl: p.baseUrl,
          host,
          apiKeyMasked: p.apiKeyMasked,
          isActive: p.isActive,
          models: filteredOpts,
        })
      }
    }
    return sections
  }, [rawProfiles, selectedProviderTab, catalogByProfile, effectiveActiveCatalog, isUnconfigured, model, protocol, resolvedMeta, lookupMeta, search])

  const handlePickModel = async (opt: ModelOpt) => {
    setSwitchingKey(opt.key)
    try {
      if (isExternalAcp && onSelectRuntime) await onSelectRuntime("sdk-default")
      await onSelectModel({ provider: opt.provider, protocol: opt.protocol, model: opt.model, baseUrl: opt.baseUrl, profileName: opt.profileName })
      onClose()
    } finally { setSwitchingKey(null) }
  }
  const openModelsSettings = () => {
    onClose()
    onOpenModelsPage()
  }
  const handleManualRefresh = () => {
    const targets = rawProfiles.filter((p) => p.baseUrl)
    for (const p of targets) fetchedKeysRef.current.delete(cacheKeyFor(p.name, p.baseUrl, p.apiKeyMasked))
    fetchProfilesCatalogs(targets)
  }

  const triggerLabel = isUnconfigured ? t("modelsView.unconfiguredModel") : model
  const hasMultipleProviders = rawProfiles.length > 1
  const activeSectionName = rawProfiles.find((p) => p.isActive)?.name || activeProfileName
  const shouldCapSections = hasMultipleProviders && !selectedProviderTab && !search.trim()

  return (
    <div className="relative flex min-w-0 items-center">
      <Popover open={open} onOpenChange={(next) => (next && !open ? onToggle() : !next && open ? onClose() : undefined)}>
        <Tip content={activeSectionName && !isUnconfigured ? `${activeSectionName} · ${triggerLabel}` : t("modelConfig.triggerTooltip")}>
          <PopoverTrigger asChild>
            <button type="button" data-testid="model-config-trigger" data-configured={isUnconfigured ? "false" : "true"} data-runtime-type="ai4j-sdk" aria-label={`${t("modelConfig.triggerTooltip")}: ${triggerLabel}`} className={cn("inline-flex h-7 min-w-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 text-[12px] transition-colors cursor-pointer", open ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}>
              {!isUnconfigured && hasMultipleProviders && activeSectionName && (
                <span data-model-selector-provider="true" className="hidden max-w-[90px] truncate text-[12px] font-normal text-[var(--ai4j-text-dim)] sm:inline">{activeSectionName} /</span>
              )}
              <span data-model-selector-label="true" className={cn("max-w-[160px] truncate font-medium sm:max-w-[210px]", isUnconfigured ? "text-[var(--ai4j-text-muted)]" : "text-[var(--ai4j-text-primary)]")}>{triggerLabel}</span>
              {!isUnconfigured && !reasoningUnsupported && effectiveEffort !== "off" && <span data-model-selector-effort="true" className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] text-[12px] font-medium text-[var(--ai4j-text-muted)]">{formatEffort(effectiveEffort)}</span>}
              <ChevronUp className={cn("h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)] transition-transform", !open && "rotate-180")} />
            </button>
          </PopoverTrigger>
        </Tip>
        <PopoverContent
          side="top"
          align="end"
          sideOffset={8}
          avoidCollisions
          collisionPadding={{ top: 48, right: 12, bottom: 12, left: 12 }}
          className="w-[384px] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
        >
          <div className="flex max-h-[min(420px,calc(var(--radix-popover-content-available-height,420px)-8px))] flex-col">
            {rawProfiles.length > 0 && (
              <div className="flex items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
                <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                <input ref={searchInputRef} type="text" value={search} onChange={(e) => setSearch(e.target.value)} placeholder={t("modelConfig.searchModelsPlaceholder")} className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none" />
                <Tip content={t("modelConfig.refreshModelsTooltip")}>
                  <button type="button" aria-label={t("modelConfig.refreshModelsTooltip")} disabled={loadingCatalog} onClick={handleManualRefresh} className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer">
                    <RefreshCw className={cn("h-3.5 w-3.5", loadingCatalog && "animate-spin")} />
                  </button>
                </Tip>
                <Tip content={t("modelConfig.manageModelsAndKeys")}>
                  <button type="button" aria-label={t("modelConfig.manageModelsAndKeys")} onClick={openModelsSettings} className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
                    <Settings2 className="h-3.5 w-3.5" />
                  </button>
                </Tip>
              </div>
            )}
            {hasMultipleProviders && (
              <div data-testid="model-provider-tabs" className="flex items-center gap-1 overflow-x-auto border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/70 px-2 py-1.5">
                <button
                  type="button"
                  data-testid="model-provider-tab-all"
                  onClick={() => setSelectedProviderTab(null)}
                  className={cn(
                    "shrink-0 rounded-md px-2 py-0.5 text-[11px] font-medium transition-colors cursor-pointer",
                    selectedProviderTab === null
                      ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)]"
                      : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  {t("modelConfig.allProvidersTab")}
                </button>
                {rawProfiles.map((p) => (
                  <button
                    key={p.name}
                    type="button"
                    data-testid={`model-provider-tab-${p.name}`}
                    onClick={() => setSelectedProviderTab(p.name)}
                    className={cn(
                      "inline-flex shrink-0 items-center gap-1.5 rounded-md px-2 py-0.5 text-[11px] font-medium transition-colors cursor-pointer",
                      selectedProviderTab === p.name
                        ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)]"
                        : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", p.isActive ? "bg-[var(--ai4j-accent)]" : "bg-[var(--ai4j-border-strong)]")} />
                    <span className="max-w-[110px] truncate">{p.name}</span>
                  </button>
                ))}
              </div>
            )}
            <div className="min-h-0 flex-1 overflow-y-auto p-1.5">
              {providerSections.length === 0 ? (
                <div className="flex flex-col items-center gap-2.5 px-3 py-5 text-center text-xs text-[var(--ai4j-text-dim)]">
                  <span>{isUnconfigured ? t("modelsView.unconfiguredModel") : !search.trim() && rawProfiles.length > 0 ? t("modelConfig.noEnabledModels") : t("modelConfig.noMatchingModels")}</span>
                  <button
                    type="button"
                    data-testid="model-config-configure-provider-btn"
                    onClick={openModelsSettings}
                    className="inline-flex h-8 cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 text-xs font-medium text-[var(--ai4j-accent-fg)] shadow-xs transition-colors hover:bg-[var(--ai4j-accent-hover)]"
                  >
                    <Settings2 className="h-3.5 w-3.5" />
                    <span>{!isUnconfigured && rawProfiles.length > 0 ? t("modelConfig.manageModelsAndKeys") : t("modelConfig.configureProviderCta")}</span>
                  </button>
                </div>
              ) : providerSections.map((section, sectionIdx) => {
                const hostLower = section.host.toLowerCase()
                const showDistinctMask = Boolean(
                  section.host
                  && section.apiKeyMasked
                  && (hostCounts.get(hostLower) ?? 0) > 1
                  && (hostDistinctMasks.get(hostLower)?.size ?? 0) > 1,
                )
                const isExpanded = Boolean(expandedSections[section.id])
                const visibleModels = shouldCapSections && !isExpanded ? section.models.slice(0, PREVIEW_PER_PROVIDER) : section.models
                const hiddenCount = Math.max(0, section.models.length - visibleModels.length)

                return (
                  <div key={section.id} data-testid={`model-provider-group-${section.id}`} className={cn(sectionIdx > 0 && "mt-2 border-t border-[var(--ai4j-border-subtle)] pt-2")}>
                    <div className="flex items-center justify-between gap-2 px-2.5 py-1">
                      <div className="flex min-w-0 items-center gap-1.5">
                        <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", section.isActive ? "bg-[var(--ai4j-accent)]" : "bg-[var(--ai4j-border-strong)]")} />
                        <span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">{section.name}</span>
                        <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] text-[11px] font-medium text-[var(--ai4j-text-muted)]">{protocolLabel(section.protocol)}</span>
                      </div>
                      {showDistinctMask && (
                        <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1 py-[1px] font-mono text-[11px] text-[var(--ai4j-text-dim)]">{section.apiKeyMasked}</span>
                      )}
                    </div>
                    <div className="space-y-0.5">
                      {visibleModels.map((opt) => {
                        const isActive = !isExternalAcp && section.isActive && opt.model === model
                        const ctxBadge = formatCtx(opt.contextWindow)
                        const hasAltTitle = opt.displayName && opt.displayName.toLowerCase() !== opt.model.toLowerCase()
                        return (
                          <button
                            key={opt.key}
                            type="button"
                            disabled={switchingKey !== null}
                            title={hasAltTitle ? opt.displayName : undefined}
                            onClick={() => void handlePickModel(opt)}
                            className={cn(
                              "flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12px] transition-colors cursor-pointer",
                              isActive ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                            )}
                          >
                            <span className="min-w-0 flex-1 truncate font-mono text-[12px]">{opt.model}</span>
                            <span className="flex shrink-0 items-center gap-1">
                              {ctxBadge && <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[11px] font-medium tabular-nums text-[var(--ai4j-text-muted)]">{ctxBadge}</span>}
                              {switchingKey === opt.key ? <Loader2 className="ml-0.5 h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : isActive ? <Check className="ml-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /> : null}
                            </span>
                          </button>
                        )
                      })}
                      {shouldCapSections && (hiddenCount > 0 || (isExpanded && section.models.length > PREVIEW_PER_PROVIDER)) && (
                        <button
                          type="button"
                          data-testid={`model-provider-expand-${section.id}`}
                          onClick={() => setExpandedSections((p) => ({ ...p, [section.id]: !p[section.id] }))}
                          className="flex w-full items-center gap-1 rounded-lg px-2.5 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                        >
                          {isExpanded
                            ? <><ChevronDown className="h-3 w-3" /><span>{t("modelConfig.collapseProviderModels")}</span></>
                            : <><ChevronRight className="h-3 w-3" /><span>{t("modelConfig.expandMoreModels", { count: hiddenCount })}</span></>}
                        </button>
                      )}
                    </div>
                  </div>
                )
              })}
              {isUnconfigured && providerSections.length > 0 && (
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
            {!isUnconfigured && !reasoningUnsupported && effortOptions.length > 0 && (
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
