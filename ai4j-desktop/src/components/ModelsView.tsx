import { Check, ChevronDown, ChevronRight, Cpu, Layers, Pencil, Plus, RefreshCw, Search, Sparkles, Tag, X } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { DataGrid, DataGridTags, type DataGridTagItem } from "@/components/ui/data-grid"
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { HighlightText } from "@/components/ui/marker"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { cn } from "@/lib/utils"
import type { ModelDescriptor, ProviderConfigSnapshot } from "@/types"

export interface ModelsViewProps {
  config: ProviderConfigSnapshot | null
  activeModel: string
  activeProtocol: string
  activeEffort: string | null
  onSelectModel: (input: {
    provider: string
    protocol: string
    model: string
    baseUrl?: string
    apiKey?: string
    reasoningEffort?: string
    contextWindow?: number
    maxOutputTokens?: number
  }) => Promise<void>
  onFetchModels: (input: { provider?: string; baseUrl: string; apiKey?: string }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  ragModelsSection?: React.ReactNode
}

interface ProviderGroup {
  id: string
  title: string
  provider: string
  protocol: string
  baseUrl: string
  active: boolean
  models: ModelDescriptor[]
}

const PROTOCOL_OPTIONS = [
  { id: "chat", label: "OpenAI Chat", provider: "openai" },
  { id: "responses", label: "Responses", provider: "openai" },
  { id: "messages", label: "Anthropic", provider: "anthropic" },
  { id: "gemini", label: "Gemini", provider: "gemini" },
] as const

const EFFORT_IDS = ["low", "medium", "high", "max"] as const

function protocolLabel(proto: string): string {
  const p = (proto || "chat").toLowerCase()
  if (p === "responses") return "Responses"
  if (p === "messages") return "Anthropic"
  if (p === "gemini") return "Gemini"
  return "Chat"
}

function formatHost(url?: string | null): string {
  if (!url) return ""
  try {
    const parsed = new URL(url)
    return parsed.host
  } catch {
    return url.replace(/^https?:\/\//, "").split("/")[0] || url
  }
}

function makeDescriptor(id: string, protocol: string, reasoning?: boolean): ModelDescriptor {
  const inferredReasoning =
    reasoning ?? /reason|r1|o1|o3|o4|sonnet|opus|gemini-2\.5|thinking|gpt-5|hy4/i.test(id)
  return {
    id,
    displayName: id,
    group: id.split(/[-/]/)[0] || "model",
    contextWindow: 0,
    maxOutputTokens: 0,
    reasoning: inferredReasoning,
    reasoningLevels: inferredReasoning ? ["off", "low", "medium", "high"] : [],
    inputModalities: ["text"],
    toolCall: true,
    recommendedProtocol: protocol,
  }
}

export function ModelsView({ config, activeModel, activeProtocol, activeEffort, onSelectModel, onFetchModels, ragModelsSection }: ModelsViewProps) {
  const { t } = useTranslation()
  const [fetchedModels, setFetchedModels] = useState<Record<string, ModelDescriptor[]>>({})
  const [fetchingId, setFetchingId] = useState<string | null>(null)
  const [expandedLists, setExpandedLists] = useState<Record<string, boolean>>({})
  const [saving, setSaving] = useState(false)
  const [modelQuery, setModelQuery] = useState("")
  const [capabilityFilter, setCapabilityFilter] = useState<"all" | "reasoning" | "multimodal" | "large">("all")

  // Clean modal for adding or editing a provider connection
  const [modalMode, setModalMode] = useState<"add" | "edit" | null>(null)
  const [editingGroupTitle, setEditingGroupTitle] = useState("")
  const [draftProvider, setDraftProvider] = useState("openai")
  const [draftProtocol, setDraftProtocol] = useState("chat")
  const [draftBaseUrl, setDraftBaseUrl] = useState("")
  const [draftApiKey, setDraftApiKey] = useState("")
  const [draftModel, setDraftModel] = useState("")
  const [modalFetched, setModalFetched] = useState<string[]>([])
  const [modalFetching, setModalFetching] = useState(false)

  const providers = useMemo<ProviderGroup[]>(() => {
    const fallbackUrl = config?.baseUrl || ""
    const activeProv = (config?.provider || "openai").toLowerCase()
    const activeProto = (activeProtocol || config?.protocol || "chat").toLowerCase()
    const list: ProviderGroup[] = []

    if (config?.profiles && config.profiles.length > 0) {
      for (const prof of config.profiles) {
        const proto = (prof.protocol || "chat").toLowerCase()
        const id = `profile-${prof.name}`
        const isCurrentProfile =
          Boolean(config.activeProfile) && config.activeProfile === prof.name
        const models: ModelDescriptor[] = fetchedModels[id] ? [...fetchedModels[id]] : []
        if (prof.model && !models.some((m) => m.id === prof.model)) {
          models.unshift(makeDescriptor(prof.model, proto))
        }
        if (isCurrentProfile && activeModel && activeModel !== "not configured") {
          if (!models.some((m) => m.id === activeModel)) {
            models.unshift(makeDescriptor(activeModel, proto))
          }
        }
        list.push({
          id,
          title: prof.name,
          provider: prof.provider || activeProv,
          protocol: proto,
          baseUrl: prof.baseUrl || fallbackUrl,
          active: isCurrentProfile,
          models,
        })
      }
    } else if (config?.configured || (activeModel && activeModel !== "not configured")) {
      const id = "primary-active"
      const models: ModelDescriptor[] = fetchedModels[id] ? [...fetchedModels[id]] : []
      if (activeModel && activeModel !== "not configured" && !models.some((m) => m.id === activeModel)) {
        models.unshift(makeDescriptor(activeModel, activeProto))
      }
      list.push({
        id,
        title: config?.activeProfile || config?.provider || t("modelsView.defaultConnection"),
        provider: activeProv,
        protocol: activeProto,
        baseUrl: fallbackUrl,
        active: true,
        models,
      })
    }

    // Active provider first, stable order for the rest
    return list.sort((a, b) => Number(b.active) - Number(a.active))
  }, [activeModel, activeProtocol, config, fetchedModels, t])

  const activeGroup = providers.find((p) => p.active) ?? providers[0] ?? null
  const activeDescriptor = activeGroup?.models.find(
    (m) => m.id.toLowerCase() === (activeModel || "").toLowerCase(),
  )
  const activeSupportsReasoning =
    !activeDescriptor ||
    activeDescriptor.reasoning !== false ||
    (activeDescriptor.reasoningLevels?.length ?? 0) > 0
  const rawEffort = (activeEffort || "medium").trim().toLowerCase()
  const currentEffort = !rawEffort || rawEffort === "default" || rawEffort === "off" ? "medium" : rawEffort

  const modalTitle =
    modalMode === "edit"
      ? t("modelsView.editConnectionTitle", { name: editingGroupTitle })
      : t("modelsView.addConnectionTitle")

  const openAddModal = () => {
    setModalMode("add")
    setEditingGroupTitle("")
    setDraftProvider("openai")
    setDraftProtocol("chat")
    setDraftBaseUrl("")
    setDraftApiKey("")
    setDraftModel("")
    setModalFetched([])
  }

  const openEditModal = (group: ProviderGroup) => {
    setModalMode("edit")
    setEditingGroupTitle(group.title)
    setDraftProvider(group.provider)
    setDraftProtocol(group.protocol)
    setDraftBaseUrl(group.baseUrl)
    setDraftApiKey("")
    setDraftModel(group.active && activeModel !== "not configured" ? activeModel : group.models[0]?.id || "")
    setModalFetched([])
  }

  const handleRefreshGroup = async (group: ProviderGroup) => {
    if (!group.baseUrl) return
    setFetchingId(group.id)
    try {
      const res = await onFetchModels({
        provider: group.provider,
        baseUrl: group.baseUrl,
      })
      const descriptors: ModelDescriptor[] =
        res.items && res.items.length > 0
          ? res.items
          : (res.models || []).map((id) => makeDescriptor(id, group.protocol))
      if (descriptors.length > 0) {
        setFetchedModels((prev) => ({ ...prev, [group.id]: descriptors }))
        setExpandedLists((prev) => ({ ...prev, [group.id]: true }))
      }
    } finally {
      setFetchingId(null)
    }
  }

  const handleFetchInModal = async () => {
    if (!draftBaseUrl.trim()) return
    setModalFetching(true)
    try {
      const res = await onFetchModels({
        provider: draftProvider,
        baseUrl: draftBaseUrl.trim(),
        apiKey: draftApiKey.trim() || undefined,
      })
      const ids =
        res.items && res.items.length > 0
          ? res.items.map((m) => m.id)
          : res.models || []
      setModalFetched(ids)
      if (!draftModel.trim() && ids.length > 0) {
        setDraftModel(ids[0])
      }
    } finally {
      setModalFetching(false)
    }
  }

  const handleSaveModal = async () => {
    if (!draftModel.trim()) return
    setSaving(true)
    try {
      await onSelectModel({
        provider: draftProvider,
        protocol: draftProtocol,
        model: draftModel.trim(),
        baseUrl: draftBaseUrl.trim() || undefined,
        apiKey: draftApiKey.trim() || undefined,
        reasoningEffort: currentEffort,
      })
      setModalMode(null)
    } finally {
      setSaving(false)
    }
  }

  const handleEffortSwitch = async (nextEffort: string) => {
    if (!activeModel || activeModel === "not configured") return
    setSaving(true)
    try {
      await onSelectModel({
        provider: activeGroup?.provider || config?.provider || "openai",
        protocol: activeGroup?.protocol || activeProtocol || "chat",
        model: activeModel,
        baseUrl: activeGroup?.baseUrl || config?.baseUrl || undefined,
        reasoningEffort: nextEffort,
      })
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="flex-1 overflow-y-auto bg-[#FAFAFB] px-8 py-7 dark:bg-[#0C0C0E]">
      <div className="mx-auto max-w-4xl space-y-6">
        {/* Hero: Currently Active Model & Reasoning Effort */}
        <section className="rounded-2xl border border-zinc-200/85 bg-white px-5 py-4 shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/80 dark:bg-zinc-900/75">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <div className="min-w-0">
              <div className="text-[11.5px] font-medium text-zinc-400">{t("modelsView.currentModel")}</div>
              <div className="mt-1 flex items-center gap-2">
                <span
                  className={cn(
                    "h-2 w-2 shrink-0 rounded-full",
                    activeModel && activeModel !== "not configured"
                      ? "bg-emerald-500"
                      : "bg-zinc-300 dark:bg-zinc-700",
                  )}
                />
                <span className="truncate font-mono text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
                  {activeModel && activeModel !== "not configured"
                    ? activeModel
                    : t("modelsView.unconfiguredModel")}
                </span>
              </div>
              <div className="mt-1 flex flex-wrap items-center gap-1.5 text-[12px] text-zinc-400">
                <span>{activeGroup?.title || config?.provider || t("modelsView.disconnected")}</span>
                <span>·</span>
                <span>{protocolLabel(activeProtocol || config?.protocol || "chat")}</span>
                {(activeGroup?.baseUrl || config?.baseUrl) && (
                  <>
                    <span>·</span>
                    <span className="font-mono text-[11.5px]">
                      {formatHost(activeGroup?.baseUrl || config?.baseUrl)}
                    </span>
                  </>
                )}
              </div>
            </div>

            {activeSupportsReasoning && (
              <div className="flex items-center gap-2.5">
                <span className="text-[12px] text-zinc-400">{t("modelsView.reasoningEffort")}</span>
                <SegmentedControl
                  size="sm"
                  value={currentEffort}
                  disabled={saving || !activeModel || activeModel === "not configured"}
                  onValueChange={(id) => void handleEffortSwitch(id)}
                  options={EFFORT_IDS.map((id) => ({ value: id, label: t(`modelsView.effort.${id}`) }))}
                />
              </div>
            )}
          </div>
        </section>

        {/* Configured Providers List */}
        <section className="space-y-3">
          <div className="flex items-center justify-between px-1">
            <div className="text-[12.5px] text-zinc-500 dark:text-zinc-400">
              {t("modelsView.configuredConnectionsCount", { count: providers.length })}
            </div>
            <Button variant="primary" size="sm" onClick={openAddModal}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("modelsView.addConnection")}</span>
            </Button>
          </div>

          {providers.length === 0 ? (
            <div className="flex flex-col items-center justify-center rounded-2xl border border-dashed border-zinc-200/90 bg-white/70 px-6 py-12 text-center dark:border-zinc-800 dark:bg-zinc-900/40">
              <div className="text-[14px] font-medium text-zinc-800 dark:text-zinc-200">
                {t("modelsView.emptyTitle")}
              </div>
              <p className="mt-1 text-[12.5px] text-zinc-400">
                {t("modelsView.emptyDesc")}
              </p>
              <Button variant="primary" size="sm" className="mt-4" onClick={openAddModal}>
                <Plus className="h-3.5 w-3.5" />
                <span>{t("modelsView.addConnection")}</span>
              </Button>
            </div>
          ) : (
            <div className="space-y-4">
              {providers.map((group) => {
                const showAll = Boolean(expandedLists[group.id])
                const q = modelQuery.trim().toLowerCase()
                const filteredModels = group.models.filter((m) => {
                  if (q && !m.id.toLowerCase().includes(q) && !(m.displayName || "").toLowerCase().includes(q)) {
                    return false
                  }
                  if (capabilityFilter === "reasoning" && !m.reasoning && (m.reasoningLevels?.length ?? 0) === 0) {
                    return false
                  }
                  if (
                    capabilityFilter === "multimodal" &&
                    !(m.inputModalities || []).some((mod) => mod === "image" || mod === "pdf" || mod === "audio")
                  ) {
                    return false
                  }
                  if (capabilityFilter === "large" && (m.contextWindow ?? 0) < 128000) {
                    return false
                  }
                  return true
                })
                const visibleModels =
                  showAll || q.length > 0 || capabilityFilter !== "all"
                    ? filteredModels
                    : filteredModels.slice(0, 6)
                const hiddenCount = Math.max(0, filteredModels.length - visibleModels.length)
                const reasoningCount = filteredModels.filter(
                  (m) => m.reasoning || (m.reasoningLevels?.length ?? 0) > 0,
                ).length
                const maxCtx = filteredModels.reduce((acc, m) => Math.max(acc, m.contextWindow ?? 0), 0)

                const formatWindow = (n?: number) => {
                  if (!n || n <= 0) return "—"
                  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
                  return `${Math.round(n / 1000)}K`
                }

                return (
                  <div key={group.id} className="space-y-2">
                    <DataGrid
                      rows={visibleModels}
                      getRowKey={(m) => m.id}
                      isRowActive={(m) => group.active && activeModel === m.id}
                      emptyMessage={t("modelsView.noMatchingModels")}
                      toolbar={
                        <>
                          <div className="flex min-w-0 items-center gap-2.5">
                            <span
                              className={cn(
                                "h-2 w-2 shrink-0 rounded-full",
                                group.active ? "bg-emerald-500" : "bg-zinc-300 dark:bg-zinc-700",
                              )}
                            />
                            <span className="truncate text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
                              {group.title}
                            </span>
                            <span className="shrink-0 rounded-md bg-zinc-200/75 px-1.5 py-0.5 text-[10.5px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                              {protocolLabel(group.protocol)}
                            </span>
                            {group.baseUrl && (
                              <span className="hidden truncate font-mono text-[11px] text-zinc-400 sm:inline">
                                {formatHost(group.baseUrl)}
                              </span>
                            )}
                          </div>

                          <div className="flex flex-wrap items-center gap-1.5">
                            {group.models.length > 2 && (
                              <>
                                <div className="flex h-7 items-center gap-1.5 rounded-lg border border-zinc-200/90 bg-white px-2 text-[11.5px] dark:border-zinc-700/80 dark:bg-zinc-900">
                                  <Search className="h-3 w-3 shrink-0 text-zinc-400" />
                                  <input
                                    type="text"
                                    value={modelQuery}
                                    onChange={(e) => setModelQuery(e.target.value)}
                                    placeholder={t("modelsView.filterModelsPlaceholder")}
                                    className="w-24 bg-transparent text-[11.5px] text-zinc-800 placeholder:text-zinc-400 focus:outline-none dark:text-zinc-100"
                                  />
                                </div>
                                <div className="inline-flex items-center rounded-lg bg-zinc-200/60 p-0.5 dark:bg-zinc-800/80">
                                  {(
                                    [
                                      ["all", t("common.all")],
                                      ["reasoning", t("modelsView.filterReasoning")],
                                      ["multimodal", t("modelsView.filterMultimodal")],
                                      ["large", t("modelsView.filterLarge")],
                                    ] as const
                                  ).map(([id, label]) => (
                                    <button
                                      key={id}
                                      type="button"
                                      onClick={() => setCapabilityFilter(id)}
                                      className={cn(
                                        "rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                                        capabilityFilter === id
                                          ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-zinc-700 dark:text-zinc-100"
                                          : "text-zinc-500 hover:text-zinc-800 dark:hover:text-zinc-100 dark:text-zinc-400",
                                      )}
                                    >
                                      {label}
                                    </button>
                                  ))}
                                </div>
                              </>
                            )}
                            <button
                              type="button"
                              disabled={fetchingId === group.id || !group.baseUrl}
                              onClick={() => void handleRefreshGroup(group)}
                              title={t("modelsView.fetchModelsTooltip")}
                              className="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11.5px] text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-900 disabled:opacity-40 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                            >
                              <RefreshCw
                                className={cn("h-3 w-3", fetchingId === group.id && "animate-spin")}
                              />
                              <span>{t("modelsView.fetchModels")}</span>
                            </button>
                            <button
                              type="button"
                              onClick={() => openEditModal(group)}
                              title={t("modelsView.editConnectionTooltip")}
                              className="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11.5px] text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                            >
                              <Pencil className="h-3 w-3" />
                              <span>{t("modelsView.edit")}</span>
                            </button>
                          </div>
                        </>
                      }
                      columns={[
                        {
                          id: "model",
                          header: t("modelsView.colModelId"),
                          headerIcon: <Cpu className="h-3.5 w-3.5" />,
                          pinned: true,
                          minWidth: "210px",
                          render: (m) => {
                            const isCurrent = group.active && activeModel === m.id
                            return (
                              <div className="flex min-w-0 items-center gap-2">
                                <span
                                  className={cn(
                                    "h-1.5 w-1.5 shrink-0 rounded-full",
                                    isCurrent ? "bg-emerald-500" : "bg-zinc-300 dark:bg-zinc-600",
                                  )}
                                />
                                <span className="truncate font-mono text-[12.5px] font-medium text-zinc-800 dark:text-zinc-100">
                                  <HighlightText text={m.id} query={modelQuery} />
                                </span>
                              </div>
                            )
                          },
                          footer: <span>{t("modelsView.modelsCount", { count: filteredModels.length })}</span>,
                        },
                        {
                          id: "capabilities",
                          header: t("modelsView.colCapabilities"),
                          headerIcon: <Tag className="h-3.5 w-3.5" />,
                          minWidth: "180px",
                          render: (m) => {
                            const tags: DataGridTagItem[] = []
                            if (m.reasoning || (m.reasoningLevels?.length ?? 0) > 0) {
                              tags.push({
                                label:
                                  (m.reasoningLevels?.length ?? 0) > 0
                                    ? t("modelsView.tagReasoningLevels", { count: m.reasoningLevels!.length })
                                    : t("modelsView.tagReasoning"),
                                tone: "violet",
                              })
                            }
                            if ((m.inputModalities || []).includes("image")) {
                              tags.push({ label: t("modelsView.tagVision"), tone: "blue" })
                            }
                            if ((m.inputModalities || []).includes("pdf")) {
                              tags.push({ label: "PDF", tone: "amber" })
                            }
                            if (m.toolCall) {
                              tags.push({ label: "Tools", tone: "emerald" })
                            }
                            return <DataGridTags items={tags} maxVisible={2} />
                          },
                          footer: <span>{t("modelsView.reasoningCountFooter", { count: reasoningCount })}</span>,
                        },
                        {
                          id: "context",
                          header: t("modelsView.colContextWindow"),
                          headerIcon: <Layers className="h-3.5 w-3.5" />,
                          align: "right",
                          minWidth: "110px",
                          render: (m) => (
                            <div className="font-mono text-[12px] text-zinc-700 dark:text-zinc-300">
                              {formatWindow(m.contextWindow)}
                              {(m.maxOutputTokens ?? 0) > 0 && (
                                <span className="ml-1 text-[10.5px] text-zinc-400">
                                  / {formatWindow(m.maxOutputTokens)} out
                                </span>
                              )}
                            </div>
                          ),
                          footer: <span>{t("modelsView.maxContextFooter", { value: formatWindow(maxCtx) })}</span>,
                        },
                        {
                          id: "action",
                          header: t("modelsView.colStatus"),
                          align: "right",
                          minWidth: "96px",
                          render: (m) => {
                            const isCurrent = group.active && activeModel === m.id
                            return isCurrent ? (
                              <span className="inline-flex items-center justify-end gap-1 text-[12px] font-medium text-emerald-600 dark:text-emerald-400">
                                <Check className="h-3.5 w-3.5" />
                                {t("modelsView.inUse")}
                              </span>
                            ) : (
                              <button
                                type="button"
                                disabled={saving}
                                onClick={() =>
                                  void onSelectModel({
                                    provider: group.provider,
                                    protocol: group.protocol,
                                    model: m.id,
                                    baseUrl: group.baseUrl,
                                    reasoningEffort: currentEffort,
                                    contextWindow: m.contextWindow || undefined,
                                    maxOutputTokens: m.maxOutputTokens || undefined,
                                  })
                                }
                                className="rounded-lg border border-zinc-200/90 bg-white px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:border-zinc-300 dark:hover:border-white/[0.16] hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                              >
                                {t("modelsView.switchModel")}
                              </button>
                            )
                          },
                          footer: (
                            <span className="inline-flex items-center gap-1 text-zinc-400">
                              <Sparkles className="h-3 w-3" />
                              {protocolLabel(group.protocol)}
                            </span>
                          ),
                        },
                      ]}
                    />

                    {(hiddenCount > 0 || (showAll && filteredModels.length > 6)) && (
                      <button
                        type="button"
                        onClick={() =>
                          setExpandedLists((prev) => ({ ...prev, [group.id]: !prev[group.id] }))
                        }
                        className="flex w-full items-center justify-center gap-1 rounded-xl border border-zinc-200/80 bg-white py-2 text-[12px] text-zinc-500 transition-colors hover:bg-zinc-50 hover:text-zinc-800 dark:border-zinc-800 dark:bg-[#161619] dark:hover:bg-zinc-800/50 dark:hover:text-zinc-200 cursor-pointer"
                      >
                        {showAll ? (
                          <>
                            <ChevronDown className="h-3.5 w-3.5" />
                            <span>{t("modelsView.collapseList")}</span>
                          </>
                        ) : (
                          <>
                            <ChevronRight className="h-3.5 w-3.5" />
                            <span>{t("modelsView.expandMoreModels", { count: hiddenCount })}</span>
                          </>
                        )}
                      </button>
                    )}
                  </div>
                )
              })}
            </div>
          )}
        </section>
        {ragModelsSection}
      </div>

      {/* Add / Edit Connection Modal */}
      <Dialog open={modalMode !== null} onOpenChange={(next) => !next && setModalMode(null)}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>{modalTitle}</DialogTitle>
          </DialogHeader>

          <div className="mt-4 space-y-3.5">
            {/* Protocol Segmented Picker */}
            <div>
              <div className="mb-1.5 text-[12px] font-medium text-zinc-500">
                {t("modelsView.protocolLabel")}
              </div>
              <SegmentedControl
                fullWidth
                size="md"
                value={draftProtocol}
                options={PROTOCOL_OPTIONS.map((opt) => ({ value: opt.id, label: opt.label }))}
                onValueChange={(nextProto) => {
                  const matched = PROTOCOL_OPTIONS.find((opt) => opt.id === nextProto)
                  setDraftProtocol(nextProto)
                  if (matched) setDraftProvider(matched.provider)
                }}
              />
            </div>

              <div>
                <div className="mb-1 text-[12px] font-medium text-zinc-500">Base URL</div>
                <Input
                  value={draftBaseUrl}
                  onChange={(e) => setDraftBaseUrl(e.target.value)}
                  placeholder="https://api.openai.com/v1"
                  className="font-mono text-[12.5px]"
                />
              </div>

              <div>
                <div className="mb-1 text-[12px] font-medium text-zinc-500">API Key</div>
                <Input
                  type="password"
                  value={draftApiKey}
                  onChange={(e) => setDraftApiKey(e.target.value)}
                  placeholder={t("modelsView.apiKeyPlaceholder")}
                  className="font-mono text-[12.5px]"
                />
              </div>

              <div>
                <div className="mb-1 flex items-center justify-between">
                  <span className="text-[12px] font-medium text-zinc-500">
                    {t("modelsView.colModelId")}
                  </span>
                  <button
                    type="button"
                    disabled={modalFetching || !draftBaseUrl.trim()}
                    onClick={() => void handleFetchInModal()}
                    className="inline-flex items-center gap-1 text-[11.5px] text-blue-600 hover:underline disabled:opacity-40 dark:text-blue-400 cursor-pointer"
                  >
                    <RefreshCw className={cn("h-3 w-3", modalFetching && "animate-spin")} />
                    <span>{t("modelsView.fetchAvailableModels")}</span>
                  </button>
                </div>
                <Input
                  value={draftModel}
                  onChange={(e) => setDraftModel(e.target.value)}
                  placeholder={t("modelsView.modelIdPlaceholder")}
                  className="font-mono text-[12.5px]"
                />
                {modalFetched.length > 0 && (
                  <div className="mt-2 flex max-h-28 flex-wrap gap-1.5 overflow-y-auto">
                    {modalFetched.slice(0, 24).map((id) => (
                      <button
                        key={id}
                        type="button"
                        onClick={() => setDraftModel(id)}
                        className={cn(
                          "rounded-md border px-2 py-0.5 font-mono text-[11px] transition-colors cursor-pointer",
                          draftModel === id
                            ? "border-blue-400 bg-blue-50 text-blue-700 dark:border-blue-600 dark:bg-blue-500/16 dark:text-blue-300"
                            : "border-zinc-200 bg-zinc-50 text-zinc-600 hover:border-zinc-300 dark:hover:border-white/[0.16] dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-300",
                        )}
                      >
                        {id}
                      </button>
                    ))}
                  </div>
                )}
              </div>
            </div>

            <div className="mt-5 flex items-center justify-end gap-2">
              <Button variant="ghost" size="sm" onClick={() => setModalMode(null)}>
                {t("common.cancel")}
              </Button>
              <Button
                variant="primary"
                size="sm"
                disabled={saving || !draftModel.trim()}
                onClick={() => void handleSaveModal()}
              >
                {t("modelsView.saveAndSwitch")}
              </Button>
            </div>
        </DialogContent>
      </Dialog>
    </div>
  )
}
