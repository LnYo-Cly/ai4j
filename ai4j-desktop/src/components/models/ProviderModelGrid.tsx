import { Check, ChevronDown, ChevronRight, Cpu, Layers, Pencil, RefreshCw, Search, Sparkles, Tag } from "lucide-react"
import { useTranslation } from "react-i18next"
import { DataGrid, DataGridTags, type DataGridTagItem } from "@/components/ui/data-grid"
import { HighlightText } from "@/components/ui/marker"
import { cn } from "@/lib/utils"
import type { ModelDescriptor } from "@/types"

export interface ProviderGroup {
  id: string
  title: string
  provider: string
  protocol: string
  baseUrl: string
  active: boolean
  models: ModelDescriptor[]
}

export function protocolLabel(proto: string): string {
  const p = (proto || "chat").toLowerCase()
  if (p === "responses") return "Responses"
  if (p === "messages") return "Anthropic"
  if (p === "gemini") return "Gemini"
  return "Chat"
}

export function formatHost(url?: string | null): string {
  if (!url) return ""
  try {
    return new URL(url).host
  } catch {
    return url.replace(/^https?:\/\//, "").split("/")[0] || url
  }
}

export function formatWindow(n?: number) {
  if (!n || n <= 0) return "—"
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
  return `${Math.round(n / 1000)}K`
}

export interface ProviderModelGridProps {
  group: ProviderGroup
  activeModel: string
  currentEffort: string
  modelQuery: string
  capabilityFilter: "all" | "reasoning" | "multimodal" | "large"
  expanded: boolean
  fetching: boolean
  saving: boolean
  onChangeModelQuery: (q: string) => void
  onChangeCapabilityFilter: (filter: "all" | "reasoning" | "multimodal" | "large") => void
  onToggleExpand: () => void
  onRefresh: () => void
  onEdit: () => void
  workerWhitelistKeys?: Set<string>
  modelFailoverCounts?: Record<string, number>
  busyWhitelistKey?: string | null
  onToggleWorkerWhitelist?: (profileName: string, modelId: string, nextEnabled: boolean) => Promise<void> | void
  onSelectModel: (input: {
    provider: string
    protocol: string
    model: string
    baseUrl?: string
    reasoningEffort?: string
    contextWindow?: number
    maxOutputTokens?: number
  }) => Promise<void>
}

export function ProviderModelGrid({
  group,
  activeModel,
  currentEffort,
  modelQuery,
  capabilityFilter,
  expanded,
  fetching,
  saving,
  onChangeModelQuery,
  onChangeCapabilityFilter,
  onToggleExpand,
  onRefresh,
  onEdit,
  workerWhitelistKeys,
  modelFailoverCounts,
  busyWhitelistKey,
  onToggleWorkerWhitelist,
  onSelectModel,
}: ProviderModelGridProps) {
  const { t } = useTranslation()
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
    expanded || q.length > 0 || capabilityFilter !== "all" ? filteredModels : filteredModels.slice(0, 6)
  const hiddenCount = Math.max(0, filteredModels.length - visibleModels.length)
  const reasoningCount = filteredModels.filter(
    (m) => m.reasoning || (m.reasoningLevels?.length ?? 0) > 0,
  ).length
  const maxCtx = filteredModels.reduce((acc, m) => Math.max(acc, m.contextWindow ?? 0), 0)

  return (
    <div className="space-y-2">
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
                  group.active ? "bg-emerald-500" : "bg-[var(--ai4j-border-strong)]",
                )}
              />
              <span className="truncate text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
                {group.title}
              </span>
              <span className="shrink-0 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-text-secondary)]">
                {protocolLabel(group.protocol)}
              </span>
              {group.baseUrl && (
                <span className="hidden truncate font-mono text-[11px] text-[var(--ai4j-text-dim)] sm:inline">
                  {formatHost(group.baseUrl)}
                </span>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-1.5">
              {group.models.length > 2 && (
                <>
                  <div className="flex h-7 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[11.5px]">
                    <Search className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                    <input
                      type="text"
                      value={modelQuery}
                      onChange={(e) => onChangeModelQuery(e.target.value)}
                      placeholder={t("modelsView.filterModelsPlaceholder")}
                      className="w-24 bg-transparent text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
                    />
                  </div>
                  <div className="inline-flex items-center rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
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
                        onClick={() => onChangeCapabilityFilter(id)}
                        className={cn(
                          "rounded-md px-1.5 py-0.5 text-[10.5px] transition-colors cursor-pointer",
                          capabilityFilter === id
                            ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs"
                            : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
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
                disabled={fetching || !group.baseUrl}
                onClick={onRefresh}
                title={t("modelsView.fetchModelsTooltip")}
                className="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"
              >
                <RefreshCw className={cn("h-3 w-3", fetching && "animate-spin")} />
                <span>{t("modelsView.fetchModels")}</span>
              </button>
              <button
                type="button"
                onClick={onEdit}
                title={t("modelsView.editConnectionTooltip")}
                className="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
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
                      isCurrent ? "bg-emerald-500" : "bg-[var(--ai4j-border-strong)]",
                    )}
                  />
                  <span className="truncate font-mono text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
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
              <div className="font-mono text-[12px] text-[var(--ai4j-text-secondary)]">
                {formatWindow(m.contextWindow)}
                {(m.maxOutputTokens ?? 0) > 0 && (
                  <span className="ml-1 text-[10.5px] text-[var(--ai4j-text-dim)]">
                    / {formatWindow(m.maxOutputTokens)} out
                  </span>
                )}
              </div>
            ),
            footer: <span>{t("modelsView.maxContextFooter", { value: formatWindow(maxCtx) })}</span>,
          },
          ...(onToggleWorkerWhitelist
            ? [
                {
                  id: "worker",
                  header: t("modelsRuntimes.workerCol"),
                  minWidth: "152px",
                  render: (m: ModelDescriptor) => {
                    const wlKey = `${group.title.toLowerCase()}::${m.id.toLowerCase()}`
                    const checked = Boolean(workerWhitelistKeys?.has(wlKey))
                    const failoverCount = modelFailoverCounts?.[m.id.toLowerCase()] ?? 0
                    const isBusy = busyWhitelistKey === wlKey
                    return (
                      <div className="flex items-center gap-1.5">
                        <label
                          title={t("modelsRuntimes.workerAllowTip")}
                          className="inline-flex cursor-pointer items-center gap-1.5 text-[11.5px] text-[var(--ai4j-text-secondary)]"
                        >
                          <input
                            type="checkbox"
                            data-testid={`worker-whitelist-${group.title}-${m.id}`}
                            checked={checked}
                            disabled={isBusy}
                            onChange={(e) => void onToggleWorkerWhitelist(group.title, m.id, e.target.checked)}
                            className="h-3.5 w-3.5 cursor-pointer rounded accent-[var(--ai4j-accent)]"
                          />
                          <span>{checked ? t("modelsRuntimes.workerAllowed") : "Worker"}</span>
                        </label>
                        {checked && failoverCount >= 2 && (
                          <span
                            data-testid={`failover-pool-${m.id}`}
                            className="rounded-full bg-emerald-500/12 px-1.5 py-0.5 font-mono text-[10px] font-medium text-emerald-600 dark:text-emerald-400"
                          >
                            {t("modelsRuntimes.failoverPoolBadge", { count: failoverCount })}
                          </span>
                        )}
                      </div>
                    )
                  },
                },
              ]
            : []),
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
                  className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  {t("modelsView.switchModel")}
                </button>
              )
            },
            footer: (
              <span className="inline-flex items-center gap-1 text-[var(--ai4j-text-dim)]">
                <Sparkles className="h-3 w-3" />
                {protocolLabel(group.protocol)}
              </span>
            ),
          },
        ]}
      />

      {(hiddenCount > 0 || (expanded && filteredModels.length > 6)) && (
        <button
          type="button"
          onClick={onToggleExpand}
          className="flex w-full items-center justify-center gap-1 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] py-2 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          {expanded ? (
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
}
