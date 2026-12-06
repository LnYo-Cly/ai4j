import { Plus } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { ModelConnectionModal } from "@/components/models/ModelConnectionModal"
import {
  formatHost,
  protocolLabel,
  ProviderModelGrid,
  type ProviderGroup,
} from "@/components/models/ProviderModelGrid"
import { Button } from "@/components/ui/button"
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
  onFetchModels: (input: {
    provider?: string
    baseUrl: string
    apiKey?: string
  }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  ragModelsSection?: React.ReactNode
}

const EFFORT_IDS = ["low", "medium", "high", "max"] as const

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

export function ModelsView({
  config,
  activeModel,
  activeProtocol,
  activeEffort,
  onSelectModel,
  onFetchModels,
  ragModelsSection,
}: ModelsViewProps) {
  const { t } = useTranslation()
  const [fetchedModels, setFetchedModels] = useState<Record<string, ModelDescriptor[]>>({})
  const [fetchingId, setFetchingId] = useState<string | null>(null)
  const [expandedLists, setExpandedLists] = useState<Record<string, boolean>>({})
  const [saving, setSaving] = useState(false)
  const [modelQuery, setModelQuery] = useState("")
  const [capabilityFilter, setCapabilityFilter] = useState<"all" | "reasoning" | "multimodal" | "large">("all")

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
        const isCurrentProfile = Boolean(config.activeProfile) && config.activeProfile === prof.name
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
      const res = await onFetchModels({ provider: group.provider, baseUrl: group.baseUrl })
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
        res.items && res.items.length > 0 ? res.items.map((m) => m.id) : res.models || []
      setModalFetched(ids)
      if (!draftModel.trim() && ids.length > 0) setDraftModel(ids[0])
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
    <div className="flex-1 overflow-y-auto bg-[var(--ai4j-surface-1)] px-8 py-7">
      <div className="mx-auto max-w-4xl space-y-6">
        {/* Hero: Currently Active Model & Reasoning Effort */}
        <section className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-5 py-4 shadow-[var(--ai4j-shadow-sm)]">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <div className="min-w-0">
              <div className="text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
                {t("modelsView.currentModel")}
              </div>
              <div className="mt-1 flex items-center gap-2">
                <span
                  className={cn(
                    "h-2 w-2 shrink-0 rounded-full",
                    activeModel && activeModel !== "not configured"
                      ? "bg-emerald-500"
                      : "bg-[var(--ai4j-border-strong)]",
                  )}
                />
                <span className="truncate font-mono text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
                  {activeModel && activeModel !== "not configured"
                    ? activeModel
                    : t("modelsView.unconfiguredModel")}
                </span>
              </div>
              <div className="mt-1 flex flex-wrap items-center gap-1.5 text-[12px] text-[var(--ai4j-text-dim)]">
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
                <span className="text-[12px] text-[var(--ai4j-text-dim)]">
                  {t("modelsView.reasoningEffort")}
                </span>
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
            <div className="text-[12.5px] text-[var(--ai4j-text-muted)]">
              {t("modelsView.configuredConnectionsCount", { count: providers.length })}
            </div>
            <Button variant="primary" size="sm" onClick={openAddModal}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("modelsView.addConnection")}</span>
            </Button>
          </div>

          {providers.length === 0 ? (
            <div className="flex flex-col items-center justify-center rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-12 text-center">
              <div className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">
                {t("modelsView.emptyTitle")}
              </div>
              <p className="mt-1 text-[12.5px] text-[var(--ai4j-text-dim)]">
                {t("modelsView.emptyDesc")}
              </p>
              <Button variant="primary" size="sm" className="mt-4" onClick={openAddModal}>
                <Plus className="h-3.5 w-3.5" />
                <span>{t("modelsView.addConnection")}</span>
              </Button>
            </div>
          ) : (
            <div className="space-y-4">
              {providers.map((group) => (
                <ProviderModelGrid
                  key={group.id}
                  group={group}
                  activeModel={activeModel}
                  currentEffort={currentEffort}
                  modelQuery={modelQuery}
                  capabilityFilter={capabilityFilter}
                  expanded={Boolean(expandedLists[group.id])}
                  fetching={fetchingId === group.id}
                  saving={saving}
                  onChangeModelQuery={setModelQuery}
                  onChangeCapabilityFilter={setCapabilityFilter}
                  onToggleExpand={() =>
                    setExpandedLists((prev) => ({ ...prev, [group.id]: !prev[group.id] }))
                  }
                  onRefresh={() => void handleRefreshGroup(group)}
                  onEdit={() => openEditModal(group)}
                  onSelectModel={onSelectModel}
                />
              ))}
            </div>
          )}
        </section>
        {ragModelsSection}
      </div>

      <ModelConnectionModal
        open={modalMode !== null}
        title={modalTitle}
        draftProtocol={draftProtocol}
        draftBaseUrl={draftBaseUrl}
        draftApiKey={draftApiKey}
        draftModel={draftModel}
        modalFetched={modalFetched}
        modalFetching={modalFetching}
        saving={saving}
        onClose={() => setModalMode(null)}
        onSelectProtocol={(proto, prov) => {
          setDraftProtocol(proto)
          setDraftProvider(prov)
        }}
        onChangeBaseUrl={setDraftBaseUrl}
        onChangeApiKey={setDraftApiKey}
        onChangeModel={setDraftModel}
        onFetchModels={handleFetchInModal}
        onSave={handleSaveModal}
      />
    </div>
  )
}
