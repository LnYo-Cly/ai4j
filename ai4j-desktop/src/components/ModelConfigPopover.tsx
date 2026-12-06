import {
  Check,
  ChevronUp,
  Loader2,
  Search,
  Settings2,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { SegmentedControl } from "@/components/ui/segmented-control"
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
  teamCollaborationEnabled?: boolean
  onToggleTeamCollaboration?: (next: boolean) => void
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
): EffortOptionItem {
  const trimmed = rawLevel.trim()
  const lower = trimmed.toLowerCase()
  const isKnown = KNOWN_EFFORT_KEYS.has(lower)
  const gatewayDesc =
    descriptions?.[trimmed] ?? descriptions?.[lower] ?? descriptions?.[trimmed.toUpperCase()]
  const label = isKnown
    ? t(`modelConfig.effortLevels.${lower}.label`)
    : lower.charAt(0).toUpperCase() + lower.slice(1)
  const desc =
    gatewayDesc ||
    (isKnown ? t(`modelConfig.effortLevels.${lower}.desc`) : t("modelConfig.gatewayDeclaredEffort"))
  return {
    value: lower === "none" ? "off" : lower,
    label,
    desc,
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
  onSetReasoning,
  onSelectModel,
  onFetchModels,
  onOpenModelsPage,
}: ModelConfigPopoverProps) {
  const { t } = useTranslation()
  const containerRef = useRef<HTMLDivElement | null>(null)
  const searchInputRef = useRef<HTMLInputElement | null>(null)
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
    if (rawLevels.length === 0) return defaultEffortOptions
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

  // Reset search on close, focus + lazily fetch catalog immediately on open (single-level!)
  useEffect(() => {
    if (!open) {
      setSearch("")
      return
    }
    const timer = window.setTimeout(() => searchInputRef.current?.focus(), 25)
    const baseUrl = config?.baseUrl?.trim()
    if (baseUrl && !(fetchedBaseRef.current === baseUrl && effectiveCatalog.length > 0)) {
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
    }
    return () => window.clearTimeout(timer)
  }, [
    open,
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
        {/* Clean Trigger Pill (no internal profile noise -> never truncates model name unnecessarily) */}
        <Tip content={t("modelConfig.triggerTooltip")}>
          <PopoverTrigger asChild>
            <button
              type="button"
              data-testid="model-config-trigger"
              className={cn(
                "inline-flex h-7 min-w-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 text-[12px] transition-colors cursor-pointer",
                open
                  ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                  : "bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <span className="max-w-[160px] truncate font-medium text-[var(--ai4j-text-primary)] sm:max-w-[210px]">
                {model}
              </span>
              {!reasoningDeclaredUnsupported && effectiveReasoningEffort !== "off" && (
                <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                  {formatEffortBadge(effectiveReasoningEffort)}
                </span>
              )}
              <ChevronUp
                className={cn(
                  "h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform",
                  !open && "rotate-180",
                )}
              />
            </button>
          </PopoverTrigger>
        </Tip>

        {/* Single-Level Instant Model & Effort Popover */}
        <PopoverContent
          side="top"
          align="end"
          sideOffset={8}
          className="w-[348px] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
        >
          <div className="flex max-h-[420px] flex-col">
            {/* Top Search Bar + Subtle Settings Shortcut */}
            <div className="flex items-center gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
              <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
              <input
                ref={searchInputRef}
                type="text"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                placeholder={t("modelConfig.searchModelsPlaceholder")}
                className="min-w-0 flex-1 bg-transparent text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
              />
              {loadingCatalog && (
                <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-text-dim)]" />
              )}
              <Tip content={t("modelConfig.manageModelsAndKeys")}>
                <button
                  type="button"
                  onClick={() => {
                    onClose()
                    onOpenModelsPage()
                  }}
                  aria-label={t("modelConfig.manageModelsAndKeys")}
                  className="flex h-6 w-6 shrink-0 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <Settings2 className="h-3.5 w-3.5" />
                </button>
              </Tip>
            </div>

            {/* Grouped Models List (1-click switch) */}
            <div className="min-h-0 flex-1 overflow-y-auto p-1.5">
              {groupedOptions.length === 0 ? (
                <div className="px-3 py-6 text-center text-[12px] text-[var(--ai4j-text-dim)]">
                  {t("modelConfig.noMatchingModels")}
                </div>
              ) : (
                groupedOptions.map(([group, opts]) => (
                  <div key={group} className="mb-1.5 last:mb-0">
                    <div className="px-2.5 py-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">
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
                              "flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] transition-colors cursor-pointer",
                              isActive
                                ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                                : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                            )}
                          >
                            <span className="min-w-0 flex-1 truncate">
                              <span>{opt.displayName}</span>
                              {opt.sourceLabel && (
                                <span className="ml-1.5 text-[11px] font-normal text-[var(--ai4j-text-dim)]">
                                  {opt.sourceLabel}
                                </span>
                              )}
                            </span>
                            <span className="flex shrink-0 items-center gap-1">
                              {ctxBadge && (
                                <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10px] font-medium tabular-nums text-[var(--ai4j-text-muted)]">
                                  {ctxBadge}
                                </span>
                              )}
                              {isBusy ? (
                                <Loader2 className="ml-0.5 h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
                              ) : isActive ? (
                                <Check className="ml-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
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

            {/* Inline Reasoning Effort Bar (1-click, no drill-in!) */}
            {!reasoningDeclaredUnsupported && dynamicEffortOptions.length > 0 && (
              <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                <div className="mb-1.5 flex items-center justify-between text-[11px] text-[var(--ai4j-text-muted)]">
                  <span>{t("modelConfig.reasoningEffortLabel")}</span>
                  <span className="font-mono text-[10px] text-[var(--ai4j-text-dim)]">
                    {formatEffortBadge(effectiveReasoningEffort)}
                  </span>
                </div>
                <SegmentedControl<string>
                  size="sm"
                  className="w-full"
                  value={effectiveReasoningEffort}
                  onValueChange={(val) => onSetReasoning(val)}
                  options={dynamicEffortOptions.slice(0, 5).map((opt) => ({
                    value: opt.value,
                    label: opt.label,
                  }))}
                />
              </div>
            )}
          </div>
        </PopoverContent>
      </Popover>
    </div>
  )
}
