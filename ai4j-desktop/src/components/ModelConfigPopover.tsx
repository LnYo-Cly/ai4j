import {
  Check,
  ChevronLeft,
  ChevronRight,
  ChevronUp,
  Cpu,
  Info,
  Loader2,
  Search,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { ModelDescriptor, ProviderConfigSnapshot, ProviderProfileItem } from "@/types"

interface ModelConfigPopoverProps {
  open: boolean
  onToggle: () => void
  onClose: () => void
  model: string
  protocol: string
  reasoningEffort: string | null
  config: ProviderConfigSnapshot | null
  activeModelMeta?: ModelDescriptor | null
  catalog?: ModelDescriptor[]
  onCatalogSynced?: (items: ModelDescriptor[]) => void
  teamCollaborationEnabled: boolean
  onToggleTeamCollaboration: (next: boolean) => void
  onSetReasoning: (effort: string) => void
  onSelectModel: (input: {
    provider: string
    protocol?: string
    model: string
    baseUrl?: string
    profileName?: string
  }) => Promise<void>
  onFetchModels: (input: { provider?: string; baseUrl: string }) => Promise<{
    models: string[]
    items?: ModelDescriptor[]
  }>
  onOpenModelsPage: () => void
}

type PopoverView = "root" | "models" | "effort"

interface SelectableModelOption {
  key: string
  group: string
  displayName: string
  sourceLabel: string
  provider: string
  protocol: string
  model: string
  baseUrl?: string
  profileName?: string
  contextWindow?: number
  reasoning?: boolean
}

interface EffortOptionItem {
  value: string
  label: string
  desc: string
  isDefault?: boolean
}

const KNOWN_EFFORT_KEYS = new Set(["off", "none", "minimal", "low", "medium", "high", "xhigh", "max"])
const DEFAULT_EFFORT_LEVELS = ["low", "medium", "high", "max"] as const

function formatContextWindowBadge(tokens?: number): string | null {
  if (!tokens || tokens <= 0) return null
  if (tokens >= 1_000_000) {
    return `${(tokens / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
  }
  if (tokens >= 1_000) {
    return `${Math.round(tokens / 1_000)}K`
  }
  return String(tokens)
}

function formatEffortBadge(effort: string | null, fallback = "Medium"): string {
  const clean = (effort || "").trim().toLowerCase()
  if (!clean || clean === "default") return fallback
  if (clean === "off" || clean === "none") return "Off"
  if (clean === "xhigh") return "Xhigh"
  return clean.charAt(0).toUpperCase() + clean.slice(1)
}

function protocolGroupTitle(provider: string, protocol?: string): string {
  const p = (provider || "openai").trim()
  const proto = (protocol || "chat").trim().toLowerCase()
  const protoLabel =
    proto === "responses"
      ? "Responses"
      : proto === "messages" || proto === "anthropic"
        ? "Anthropic"
        : proto === "gemini"
          ? "Gemini"
          : "Chat"
  const providerLabel = p.charAt(0).toUpperCase() + p.slice(1)
  return `${providerLabel} · ${protoLabel}`
}

function buildEffortOption(
  rawLevel: string,
  t: (key: string) => string,
  descriptions?: Record<string, string>,
  defaultLevel?: string,
): EffortOptionItem {
  const trimmed = rawLevel.trim()
  const lower = trimmed.toLowerCase()
  const isKnown = KNOWN_EFFORT_KEYS.has(lower)
  const gatewayDesc =
    descriptions?.[trimmed] ??
    descriptions?.[lower] ??
    descriptions?.[trimmed.toUpperCase()]
  const label = isKnown
    ? t(`modelConfig.effortLevels.${lower}.label`)
    : lower.charAt(0).toUpperCase() + lower.slice(1)
  const desc =
    gatewayDesc ||
    (isKnown ? t(`modelConfig.effortLevels.${lower}.desc`) : t("modelConfig.gatewayDeclaredEffort"))
  const isDefault = Boolean(defaultLevel && defaultLevel.trim().toLowerCase() === lower)
  return {
    value: lower === "none" ? "off" : lower,
    label,
    desc,
    isDefault,
  }
}

export function ModelConfigPopover({
  open,
  onToggle,
  onClose,
  model,
  protocol,
  reasoningEffort,
  config,
  activeModelMeta,
  catalog: externalCatalog,
  onCatalogSynced,
  teamCollaborationEnabled,
  onToggleTeamCollaboration,
  onSetReasoning,
  onSelectModel,
  onFetchModels,
  onOpenModelsPage,
}: ModelConfigPopoverProps) {
  const { t } = useTranslation()
  const containerRef = useRef<HTMLDivElement | null>(null)
  const searchInputRef = useRef<HTMLInputElement | null>(null)
  const [view, setView] = useState<PopoverView>("root")
  const [search, setSearch] = useState("")
  const [localCatalog, setLocalCatalog] = useState<ModelDescriptor[]>([])
  const [loadingCatalog, setLoadingCatalog] = useState(false)
  const [switchingKey, setSwitchingKey] = useState<string | null>(null)
  const fetchedBaseRef = useRef<string | null>(null)

  const effectiveCatalog = useMemo(() => {
    const map = new Map<string, ModelDescriptor>()
    for (const item of externalCatalog ?? []) {
      map.set(item.id, item)
    }
    for (const item of localCatalog) {
      if (!map.has(item.id) || (item.contextWindow && !map.get(item.id)?.contextWindow)) {
        map.set(item.id, item)
      }
    }
    return Array.from(map.values())
  }, [externalCatalog, localCatalog])

  const catalogById = useMemo(() => {
    const exact = new Map<string, ModelDescriptor>()
    const lower = new Map<string, ModelDescriptor>()
    for (const item of effectiveCatalog) {
      exact.set(item.id, item)
      lower.set(item.id.toLowerCase(), item)
    }
    return { exact, lower }
  }, [effectiveCatalog])

  const resolvedActiveMeta = useMemo<ModelDescriptor | null>(() => {
    if (activeModelMeta && (!model || activeModelMeta.id.toLowerCase() === model.toLowerCase())) {
      return activeModelMeta
    }
    if (model) {
      const fromCat = catalogById.exact.get(model) ?? catalogById.lower.get(model.toLowerCase())
      if (fromCat) return fromCat
    }
    return activeModelMeta ?? null
  }, [activeModelMeta, catalogById, model])

  const activeCtxBadge = formatContextWindowBadge(resolvedActiveMeta?.contextWindow)

  const reasoningDeclaredUnsupported = useMemo(() => {
    if (!resolvedActiveMeta) return false
    return (
      resolvedActiveMeta.reasoning === false &&
      (!resolvedActiveMeta.reasoningLevels || resolvedActiveMeta.reasoningLevels.length === 0)
    )
  }, [resolvedActiveMeta])

  const defaultEffortOptions = useMemo<EffortOptionItem[]>(
    () => DEFAULT_EFFORT_LEVELS.map((lvl) => buildEffortOption(lvl, t)),
    [t],
  )

  const dynamicEffortOptions = useMemo<EffortOptionItem[]>(() => {
    const rawLevels = (resolvedActiveMeta?.reasoningLevels ?? []).filter((l) => {
      const low = l.trim().toLowerCase()
      return low.length > 0 && low !== "default" && low !== "auto" && low !== "off" && low !== "none"
    })
    if (rawLevels.length === 0) {
      return defaultEffortOptions
    }
    const descriptions = resolvedActiveMeta?.reasoningLevelDescriptions
    const result: EffortOptionItem[] = []
    const seen = new Set<string>()

    for (const lvl of rawLevels) {
      const opt = buildEffortOption(lvl, t, descriptions)
      if (seen.has(opt.value)) continue
      seen.add(opt.value)
      result.push(opt)
    }
    return result.length > 0 ? result : defaultEffortOptions
  }, [resolvedActiveMeta, defaultEffortOptions, t])

  const effectiveReasoningEffort = useMemo(() => {
    const clean = (reasoningEffort || "").trim().toLowerCase()
    if (!clean || clean === "default" || clean === "auto") return "medium"
    return clean
  }, [reasoningEffort])

  // Reset sub-view when popover closes
  useEffect(() => {
    if (!open) {
      setView("root")
      setSearch("")
    }
  }, [open])

  // Autofocus search & lazily fetch gateway models when entering Level 2 model picker
  useEffect(() => {
    if (!open || view !== "models") return
    setTimeout(() => searchInputRef.current?.focus(), 20)
    const baseUrl = config?.baseUrl?.trim()
    if (!baseUrl) return
    if (fetchedBaseRef.current === baseUrl && effectiveCatalog.length > 0) return
    fetchedBaseRef.current = baseUrl
    setLoadingCatalog(true)
    void onFetchModels({ provider: config?.provider, baseUrl })
      .then((res) => {
        if (Array.isArray(res.items) && res.items.length > 0) {
          setLocalCatalog(res.items)
          onCatalogSynced?.(res.items)
        } else if (Array.isArray(res.models)) {
          const fallbackItems: ModelDescriptor[] = res.models.map((id) => ({
            id,
            displayName: id,
            group: protocolGroupTitle(config?.provider || "openai", config?.protocol || protocol),
            reasoning: false,
            reasoningLevels: [],
            inputModalities: ["text"],
            toolCall: true,
            recommendedProtocol: config?.protocol || protocol || "chat",
          }))
          setLocalCatalog(fallbackItems)
          onCatalogSynced?.(fallbackItems)
        }
      })
      .catch(() => {
        // Keep saved profiles even if remote /models listing fails
      })
      .finally(() => setLoadingCatalog(false))
  }, [
    open,
    view,
    config?.baseUrl,
    config?.provider,
    config?.protocol,
    protocol,
    effectiveCatalog.length,
    onFetchModels,
    onCatalogSynced,
  ])

  const activeProfileLabel = useMemo(() => {
    if (config?.activeProfile) return config.activeProfile
    if (config?.provider) return config.provider
    return protocol || "chat"
  }, [config?.activeProfile, config?.provider, protocol])

  const groupedOptions = useMemo(() => {
    const items: SelectableModelOption[] = []
    const seen = new Set<string>()

    const lookupMeta = (id: string) =>
      catalogById.exact.get(id) ?? catalogById.lower.get(id.toLowerCase())

    // 1. Saved profiles first
    const profiles: ProviderProfileItem[] = config?.profiles ?? []
    for (const p of profiles) {
      if (!p.model) continue
      const key = `profile:${p.name}:${p.model}`
      if (seen.has(key)) continue
      seen.add(key)
      const meta = lookupMeta(p.model)
      items.push({
        key,
        group: protocolGroupTitle(p.provider, p.protocol),
        displayName: p.model,
        sourceLabel: p.name,
        provider: p.provider,
        protocol: p.protocol || "chat",
        model: p.model,
        baseUrl: p.baseUrl,
        profileName: p.name,
        contextWindow: meta?.contextWindow,
        reasoning: meta?.reasoning,
      })
    }

    // 2. Current active model (ensure always listed)
    const curGroup = protocolGroupTitle(config?.provider || "openai", protocol)
    const curKey = `active:${config?.provider || "openai"}:${model}`
    if (model && !items.some((i) => i.model === model && i.protocol === protocol)) {
      seen.add(curKey)
      const meta = resolvedActiveMeta ?? lookupMeta(model)
      items.push({
        key: curKey,
        group: curGroup,
        displayName: model,
        sourceLabel: activeProfileLabel,
        provider: config?.provider || "openai",
        protocol: protocol || "chat",
        model,
        baseUrl: config?.baseUrl || undefined,
        profileName: config?.activeProfile || undefined,
        contextWindow: meta?.contextWindow,
        reasoning: meta?.reasoning,
      })
    }

    // 3. Dynamically discovered models from active gateway
    for (const m of effectiveCatalog) {
      if (items.some((i) => i.model === m.id && i.provider === (config?.provider || "openai"))) {
        continue
      }
      const group = m.group && m.group.trim() ? m.group : curGroup
      items.push({
        key: `cat:${m.id}`,
        group,
        displayName: m.displayName || m.id,
        sourceLabel: m.ownedBy || activeProfileLabel,
        provider: config?.provider || "openai",
        protocol: m.recommendedProtocol || protocol || "chat",
        model: m.id,
        baseUrl: config?.baseUrl || undefined,
        profileName: config?.activeProfile || undefined,
        contextWindow: m.contextWindow,
        reasoning: m.reasoning,
      })
    }

    const q = search.trim().toLowerCase()
    const filtered = q
      ? items.filter(
          (i) =>
            i.displayName.toLowerCase().includes(q) ||
            i.model.toLowerCase().includes(q) ||
            i.sourceLabel.toLowerCase().includes(q) ||
            i.group.toLowerCase().includes(q),
        )
      : items

    const map = new Map<string, SelectableModelOption[]>()
    for (const item of filtered) {
      const list = map.get(item.group) ?? []
      list.push(item)
      map.set(item.group, list)
    }
    return Array.from(map.entries())
  }, [config, model, protocol, effectiveCatalog, catalogById, resolvedActiveMeta, search, activeProfileLabel])

  const handlePickModel = async (opt: SelectableModelOption) => {
    setSwitchingKey(opt.key)
    try {
      await onSelectModel({
        provider: opt.provider,
        protocol: opt.protocol,
        model: opt.model,
        baseUrl: opt.baseUrl,
        profileName: opt.profileName,
      })
      onClose()
    } finally {
      setSwitchingKey(null)
    }
  }

  return (
    <div ref={containerRef} className="relative flex min-w-0 items-center">
      <Popover
        open={open}
        onOpenChange={(next) => {
          if (next && !open) onToggle()
          else if (!next && open) onClose()
        }}
      >
        {/* Trigger Pill */}
        <Tip content={t("modelConfig.triggerTooltip")}>
          <PopoverTrigger asChild>
            <button
              type="button"
              className={cn(
                "inline-flex h-7 min-w-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 text-[12px] transition-colors cursor-pointer",
                open
                  ? "bg-zinc-200/80 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                  : "bg-zinc-100/75 text-zinc-600 hover:bg-zinc-200/70 hover:text-zinc-900 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 dark:hover:text-zinc-100",
              )}
            >
              <span className="max-w-[110px] truncate font-medium text-zinc-800 sm:max-w-[150px] xl:max-w-[200px] dark:text-zinc-100">
                {model}
              </span>
              <span className="hidden max-w-[90px] truncate text-zinc-400 xl:inline">
                · {activeProfileLabel}
              </span>
              {!reasoningDeclaredUnsupported && effectiveReasoningEffort !== "off" && (
                <span className="shrink-0 font-medium text-zinc-500 dark:text-zinc-400">
                  {formatEffortBadge(effectiveReasoningEffort)}
                </span>
              )}
              <ChevronUp
                className={cn(
                  "h-3.5 w-3.5 shrink-0 text-zinc-400 transition-transform",
                  !open && "rotate-180",
                )}
              />
            </button>
          </PopoverTrigger>
        </Tip>

        {/* Level 1 & Level 2 Floating Radix Popover */}
        <PopoverContent
          side="top"
          align="end"
          sideOffset={8}
          onEscapeKeyDown={(e) => {
            if (view !== "root") {
              e.preventDefault()
              setView("root")
              setSearch("")
            }
          }}
          className={cn(
            "overflow-hidden rounded-2xl p-0",
            view === "models" ? "w-[356px]" : "w-[318px]",
          )}
        >
          {view === "root" && (
            <div className="p-1.5">
              {/* Row 1: Model selector drill-in */}
              <button
                type="button"
                onClick={() => setView("models")}
                className="flex w-full items-center justify-between gap-2.5 rounded-xl px-3 py-2.5 text-left transition-colors hover:bg-zinc-100/80 dark:hover:bg-zinc-800/80 cursor-pointer"
              >
                <span className="shrink-0 text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                  {t("modelConfig.modelLabel")}
                </span>
                <span className="flex min-w-0 items-center gap-1.5 text-[12.5px] text-zinc-500 dark:text-zinc-400">
                  <span className="truncate">
                    {model} · {activeProfileLabel}
                  </span>
                  {activeCtxBadge && (
                    <span className="shrink-0 rounded-md bg-zinc-100 px-1.5 py-0.5 font-mono text-[10.5px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                      {activeCtxBadge}
                    </span>
                  )}
                  <ChevronRight className="h-3.5 w-3.5 shrink-0 opacity-70" />
                </span>
              </button>

              {/* Row 2: Reasoning effort drill-in (hidden cleanly when model does not support reasoning) */}
              {!reasoningDeclaredUnsupported && (
                <button
                  type="button"
                  onClick={() => setView("effort")}
                  className="flex w-full items-center justify-between gap-3 rounded-xl px-3 py-2.5 text-left transition-colors hover:bg-zinc-100/80 dark:hover:bg-zinc-800/80 cursor-pointer"
                >
                  <span className="shrink-0 text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                    {t("modelConfig.reasoningEffortLabel")}
                  </span>
                  <span className="flex items-center gap-1.5 text-[12.5px] text-zinc-500 dark:text-zinc-400">
                    <span>{formatEffortBadge(effectiveReasoningEffort)}</span>
                    <ChevronRight className="h-3.5 w-3.5 shrink-0 opacity-70" />
                  </span>
                </button>
              )}

              {/* Row 3: Enable Agent Team Collaboration toggle */}
              <div className="flex w-full items-center justify-between gap-3 rounded-xl px-3 py-2.5">
                <div className="flex items-center gap-1.5">
                  <span className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                    {t("modelConfig.enableTeamCollaboration")}
                  </span>
                  <span
                    title={t("modelConfig.teamCollaborationTooltip")}
                    className="inline-flex text-zinc-400 hover:text-zinc-600 dark:hover:text-zinc-300"
                  >
                    <Info className="h-3.5 w-3.5" />
                  </span>
                </div>
                <Switch
                  checked={teamCollaborationEnabled}
                  onCheckedChange={(v) => onToggleTeamCollaboration(v)}
                />
              </div>

              <div className="mt-1 border-t border-zinc-100 pt-1 dark:border-zinc-800">
                <button
                  type="button"
                  onClick={() => {
                    onClose()
                    onOpenModelsPage()
                  }}
                  className="flex w-full items-center justify-between rounded-xl px-3 py-2 text-[12px] text-zinc-500 transition-colors hover:bg-zinc-100/80 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                >
                  <span>{t("modelConfig.manageModelsAndKeys")}</span>
                  <Cpu className="h-3.5 w-3.5 opacity-70" />
                </button>
              </div>
            </div>
          )}

          {view === "models" && (
            <div className="flex max-h-[380px] flex-col">
              {/* Top Search Bar */}
              <div className="flex items-center gap-1.5 border-b border-zinc-100 px-2.5 py-2 dark:border-zinc-800">
                <button
                  type="button"
                  onClick={() => {
                    setView("root")
                    setSearch("")
                  }}
                  title={t("common.back")}
                  className="rounded-lg p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                >
                  <ChevronLeft className="h-4 w-4" />
                </button>
                <Search className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                <input
                  ref={searchInputRef}
                  type="text"
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  placeholder={t("modelConfig.searchModelsPlaceholder")}
                  className="min-w-0 flex-1 bg-transparent text-[13px] text-zinc-900 placeholder:text-zinc-400 focus:outline-none dark:text-zinc-100"
                />
                {loadingCatalog && <Loader2 className="h-3.5 w-3.5 animate-spin text-zinc-400" />}
              </div>

              {/* Grouped Model List */}
              <div className="flex-1 overflow-y-auto p-1.5">
                {groupedOptions.length === 0 ? (
                  <div className="px-3 py-6 text-center text-[12px] text-zinc-400">
                    {t("modelConfig.noMatchingModels")}
                  </div>
                ) : (
                  groupedOptions.map(([group, opts]) => (
                    <div key={group} className="mb-1.5 last:mb-0">
                      <div className="px-2.5 py-1 text-[11px] font-medium text-zinc-400 dark:text-zinc-500">
                        {group}
                      </div>
                      <div className="space-y-0.5">
                        {opts.map((opt) => {
                          const isActive = opt.model === model && opt.protocol === protocol
                          const isBusy = switchingKey === opt.key
                          const ctxBadge = formatContextWindowBadge(opt.contextWindow)
                          return (
                            <button
                              key={opt.key}
                              type="button"
                              disabled={switchingKey !== null}
                              onClick={() => void handlePickModel(opt)}
                              className={cn(
                                "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                                isActive
                                  ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                                  : "text-zinc-700 hover:bg-zinc-100/75 dark:text-zinc-200 dark:hover:bg-zinc-800/75",
                              )}
                            >
                              <span className="min-w-0 flex-1 truncate">
                                {opt.displayName}
                                <span className="text-zinc-400"> · {opt.sourceLabel}</span>
                              </span>
                              <span className="flex shrink-0 items-center gap-1">
                                {ctxBadge && (
                                  <span className="rounded bg-zinc-200/70 px-1.5 py-0.5 font-mono text-[10px] font-medium text-zinc-600 dark:bg-zinc-700/80 dark:text-zinc-300">
                                    {ctxBadge}
                                  </span>
                                )}
                                {opt.reasoning && (
                                  <span className="rounded bg-indigo-50 px-1.5 py-0.5 text-[10px] font-medium text-indigo-600 dark:bg-indigo-500/16 dark:text-indigo-300">
                                    {t("modelConfig.reasoningBadge")}
                                  </span>
                                )}
                                {isBusy ? (
                                  <Loader2 className="ml-0.5 h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                                ) : isActive ? (
                                  <Check className="ml-0.5 h-3.5 w-3.5 shrink-0 text-blue-600 dark:text-blue-400" />
                                ) : null}
                              </span>
                            </button>
                          )
                        })}
                      </div>
                    </div>
                  ))
                )}
              </div>
            </div>
          )}

          {view === "effort" && !reasoningDeclaredUnsupported && (
            <div className="p-1.5">
              <div className="mb-1 flex items-center justify-between gap-1 border-b border-zinc-100 px-1.5 pb-1.5 dark:border-zinc-800">
                <div className="flex items-center gap-1">
                  <button
                    type="button"
                    onClick={() => setView("root")}
                    title={t("common.back")}
                    className="rounded-lg p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                  >
                    <ChevronLeft className="h-4 w-4" />
                  </button>
                  <span className="text-[12.5px] font-medium text-zinc-700 dark:text-zinc-200">
                    {t("modelConfig.effortHeaderWithProtocol", { protocol })}
                  </span>
                </div>
                {resolvedActiveMeta && resolvedActiveMeta.reasoningLevels.length > 0 && (
                  <span className="rounded bg-zinc-100 px-1.5 py-0.5 text-[10px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                    {t("modelConfig.syncedFromMetadata")}
                  </span>
                )}
              </div>

              <div className="max-h-[300px] space-y-0.5 overflow-y-auto">
                {dynamicEffortOptions.map((opt) => {
                  const active = effectiveReasoningEffort === opt.value
                  return (
                    <button
                      key={opt.value}
                      type="button"
                      onClick={() => {
                        onSetReasoning(opt.value)
                        onClose()
                      }}
                      className={cn(
                        "flex w-full items-center justify-between gap-2 rounded-xl px-3 py-2 text-left transition-colors cursor-pointer",
                        active
                          ? "bg-zinc-100 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                          : "text-zinc-700 hover:bg-zinc-100/75 dark:text-zinc-200 dark:hover:bg-zinc-800/75",
                      )}
                    >
                      <div className="min-w-0">
                        <div className="flex items-center gap-1.5 text-[13px] font-medium">
                          <span>{opt.label}</span>
                        </div>
                        <div className="text-[11px] text-zinc-400">{opt.desc}</div>
                      </div>
                      {active && <Check className="h-3.5 w-3.5 shrink-0 text-blue-600 dark:text-blue-400" />}
                    </button>
                  )
                })}
              </div>
            </div>
          )}
        </PopoverContent>
      </Popover>
    </div>
  )
}
