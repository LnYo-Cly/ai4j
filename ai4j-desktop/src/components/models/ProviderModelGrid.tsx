import { Check, ChevronDown, ChevronRight, Pencil, RefreshCw, Search } from "lucide-react"
import { useTranslation } from "react-i18next"
import { DataGridTags, type DataGridTagItem } from "@/components/ui/data-grid"
import { HighlightText } from "@/components/ui/marker"
import type { ModelConnectionState } from "@/lib/modelConnectionState"
import { cn } from "@/lib/utils"
import type { ModelDescriptor } from "@/types"

export interface ProviderGroup {
  id: string; title: string; provider: string; protocol: string; baseUrl: string; active: boolean; models: ModelDescriptor[]
}

const PROTO_LABELS: Record<string, string> = { responses: "Responses", messages: "Anthropic", gemini: "Gemini" }
export const protocolLabel = (proto: string): string => PROTO_LABELS[(proto || "chat").toLowerCase()] ?? "Chat"

export function formatHost(url?: string | null): string {
  if (!url) return ""
  try {
    return new URL(url).host
  } catch {
    return url.replace(/^https?:\/\//, "").split("/")[0] || url
  }
}

export const formatWindow = (n?: number) =>
  !n || n <= 0 ? "—" : n >= 1_000_000 ? `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")}M` : `${Math.round(n / 1000)}K`

export interface ProviderModelGridProps {
  group: ProviderGroup; activeModel: string; currentEffort: string; modelQuery: string
  capabilityFilter: "all" | "reasoning" | "multimodal" | "large"; expanded: boolean; fetching: boolean; saving: boolean
  connectionState?: ModelConnectionState
  onChangeModelQuery: (q: string) => void; onChangeCapabilityFilter: (filter: "all" | "reasoning" | "multimodal" | "large") => void
  onToggleExpand: () => void; onRefresh: () => void; onEdit: () => void
  workerWhitelistKeys?: Set<string>; modelFailoverCounts?: Record<string, number>; busyWhitelistKey?: string | null
  onToggleWorkerWhitelist?: (profileName: string, modelId: string, nextEnabled: boolean) => Promise<void> | void
  onSelectModel: (input: { provider: string; protocol: string; model: string; baseUrl?: string; reasoningEffort?: string; contextWindow?: number; maxOutputTokens?: number }) => Promise<void>
}

const TOOLBAR_BTN_CLS =
  "inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"
const hasReasoning = (m: ModelDescriptor) => Boolean(m.reasoning) || (m.reasoningLevels?.length ?? 0) > 0

function groupDotClass(active: boolean, connectionState?: ModelConnectionState): string {
  if (!active) return "bg-[var(--ai4j-border-strong)]"
  if (connectionState === "verified") return "bg-[var(--ai4j-success-solid)]"
  if (connectionState === "failed") return "bg-[var(--ai4j-danger-solid)]"
  if (connectionState === "configured_unverified") return "bg-[var(--ai4j-warning-solid)]"
  return "bg-[var(--ai4j-border-strong)]"
}

export function ProviderModelGrid({
  group, activeModel, currentEffort, modelQuery, capabilityFilter, expanded, fetching, saving, connectionState,
  onChangeModelQuery, onChangeCapabilityFilter, onToggleExpand, onRefresh, onEdit,
  workerWhitelistKeys, modelFailoverCounts, busyWhitelistKey, onToggleWorkerWhitelist, onSelectModel,
}: ProviderModelGridProps) {
  const { t } = useTranslation()
  const q = modelQuery.trim().toLowerCase()
  const filteredModels = group.models.filter((m) => {
    if (q && !m.id.toLowerCase().includes(q) && !(m.displayName || "").toLowerCase().includes(q)) return false
    if (capabilityFilter === "reasoning" && !hasReasoning(m)) return false
    if (capabilityFilter === "multimodal" && !(m.inputModalities || []).some((mod) => mod === "image" || mod === "pdf" || mod === "audio")) return false
    return capabilityFilter !== "large" || (m.contextWindow ?? 0) >= 128000
  })

  const visibleModels = expanded || q.length > 0 || capabilityFilter !== "all" ? filteredModels : filteredModels.slice(0, 6)
  const hiddenCount = Math.max(0, filteredModels.length - visibleModels.length)
  const reasoningCount = filteredModels.filter(hasReasoning).length
  const maxCtx = filteredModels.reduce((acc, m) => Math.max(acc, m.contextWindow ?? 0), 0)

  return (
    <div data-testid={`provider-model-group-${group.id}`} className="space-y-2">
      <div className="overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-[var(--ai4j-shadow-sm)]">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-4 py-3">
          <div className="flex min-w-0 items-center gap-2">
            <span className={cn("h-2 w-2 shrink-0 rounded-full", groupDotClass(group.active, connectionState))} />
            <span className="truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{group.title}</span>
            <span className="shrink-0 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{protocolLabel(group.protocol)}</span>
            {group.baseUrl && <span className="hidden truncate font-mono text-[12px] text-[var(--ai4j-text-muted)] sm:inline">{formatHost(group.baseUrl)}</span>}
          </div>
          <div className="flex flex-wrap items-center gap-2">
            {group.models.length > 2 && (
              <>
                <div className="flex h-7 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px]">
                  <Search className="h-3 w-3 shrink-0 text-[var(--ai4j-text-muted)]" />
                  <input
                    type="text"
                    value={modelQuery}
                    onChange={(e) => onChangeModelQuery(e.target.value)}
                    placeholder={t("modelsView.filterModelsPlaceholder")}
                    aria-label={t("modelsView.filterModelsPlaceholder")}
                    className="w-24 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-muted)] focus:outline-none"
                  />
                </div>
                <div className="inline-flex items-center rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
                  {([["all", "common.all"], ["reasoning", "modelsView.filterReasoning"], ["multimodal", "modelsView.filterMultimodal"], ["large", "modelsView.filterLarge"]] as const).map(([id, key]) => (
                    <button
                      key={id}
                      type="button"
                      onClick={() => onChangeCapabilityFilter(id)}
                      className={cn(
                        "rounded-md px-2 py-0.5 text-[12px] transition-colors cursor-pointer",
                        capabilityFilter === id
                          ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)]"
                          : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      {t(key)}
                    </button>
                  ))}
                </div>
              </>
            )}
            <button type="button" disabled={fetching || !group.baseUrl} onClick={onRefresh} title={t("modelsView.fetchModelsTooltip")} className={TOOLBAR_BTN_CLS}><RefreshCw className={cn("h-3.5 w-3.5", fetching && "animate-spin")} /><span>{t("modelsView.fetchModels")}</span></button>
            <button type="button" onClick={onEdit} title={t("modelsView.editConnectionTooltip")} className={TOOLBAR_BTN_CLS}><Pencil className="h-3.5 w-3.5" /><span>{t("modelsView.edit")}</span></button>
          </div>
        </div>

        <div className="divide-y divide-[var(--ai4j-border-subtle)]">
          {visibleModels.length === 0 ? (
            <div className="px-4 py-8 text-center text-[12px] text-[var(--ai4j-text-muted)]">{t("modelsView.noMatchingModels")}</div>
          ) : (
            visibleModels.map((m) => {
              const isRowActive = group.active && activeModel === m.id
              const tags: DataGridTagItem[] = []
              if (hasReasoning(m)) tags.push({ label: (m.reasoningLevels?.length ?? 0) > 0 ? t("modelsView.tagReasoningLevels", { count: m.reasoningLevels!.length }) : t("modelsView.tagReasoning"), tone: "violet" })
              if ((m.inputModalities || []).includes("image")) tags.push({ label: t("modelsView.tagVision"), tone: "blue" })
              if ((m.inputModalities || []).includes("pdf")) tags.push({ label: "PDF", tone: "amber" })
              if (m.toolCall) tags.push({ label: "Tools", tone: "emerald" })

              const wlKey = `${group.title.toLowerCase()}::${m.id.toLowerCase()}`
              const checked = Boolean(workerWhitelistKeys?.has(wlKey))
              const failoverCount = modelFailoverCounts?.[m.id.toLowerCase()] ?? 0

              return (
                <div
                  key={m.id}
                  data-active={isRowActive ? "true" : undefined}
                  className={cn(
                    "flex flex-wrap items-center justify-between gap-x-4 gap-y-2 px-4 py-3 transition-colors",
                    isRowActive ? "bg-[var(--ai4j-accent-soft)]" : "bg-[var(--ai4j-surface-elevated)] hover:bg-[var(--ai4j-alpha-subtle)]",
                  )}
                >
                  <div className="min-w-0 flex-1 space-y-1">
                    <div className="flex min-w-0 items-center gap-2">
                      <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", isRowActive ? groupDotClass(true, connectionState) : "bg-[var(--ai4j-border-strong)]")} />
                      <span className="truncate font-mono text-[13px] font-medium text-[var(--ai4j-text-primary)]"><HighlightText text={m.id} query={modelQuery} /></span>
                    </div>
                    <div className="flex flex-wrap items-center gap-2 text-[12px] text-[var(--ai4j-text-muted)]">
                      {tags.length > 0 && <DataGridTags items={tags} maxVisible={2} />}
                      {(m.contextWindow ?? 0) > 0 && (
                        <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                          {formatWindow(m.contextWindow)}
                          {(m.maxOutputTokens ?? 0) > 0 ? ` / ${formatWindow(m.maxOutputTokens)} out` : ""}
                        </span>
                      )}
                    </div>
                  </div>
                  <div className="flex shrink-0 flex-wrap items-center gap-3">
                    {onToggleWorkerWhitelist && (
                      <div className="flex items-center gap-2">
                        <label title={t("modelsRuntimes.workerAllowTip")} className="inline-flex cursor-pointer items-center gap-1.5 text-[12px] text-[var(--ai4j-text-secondary)]">
                          <input
                            type="checkbox"
                            data-testid={`worker-whitelist-${group.title}-${m.id}`}
                            checked={checked}
                            disabled={busyWhitelistKey === wlKey}
                            onChange={(e) => void onToggleWorkerWhitelist(group.title, m.id, e.target.checked)}
                            className="h-3.5 w-3.5 cursor-pointer rounded accent-[var(--ai4j-accent)]"
                          />
                          <span>{checked ? t("modelsRuntimes.workerAllowed") : "Worker"}</span>
                        </label>
                        {checked && failoverCount >= 2 && (
                          <span data-testid={`failover-pool-${m.id}`} className="rounded-full bg-[var(--ai4j-success-soft)] px-2 py-0.5 font-mono text-[12px] font-medium tabular-nums text-[var(--ai4j-success)]">
                            {t("modelsRuntimes.failoverPoolBadge", { count: failoverCount })}
                          </span>
                        )}
                      </div>
                    )}
                    {isRowActive ? (
                      <span className="inline-flex items-center gap-1 text-[12px] font-medium text-[var(--ai4j-success)]"><Check className="h-3.5 w-3.5" />{t("modelsView.inUse")}</span>
                    ) : (
                      <button
                        type="button"
                        disabled={saving}
                        onClick={() => void onSelectModel({ provider: group.provider, protocol: group.protocol, model: m.id, baseUrl: group.baseUrl, reasoningEffort: currentEffort, contextWindow: m.contextWindow || undefined, maxOutputTokens: m.maxOutputTokens || undefined })}
                        className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-1 text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        {t("modelsView.switchModel")}
                      </button>
                    )}
                  </div>
                </div>
              )
            })
          )}
        </div>

        {visibleModels.length > 0 && (
          <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-4 py-2 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-muted)]">
            <div className="flex flex-wrap items-center gap-3">
              <span>{t("modelsView.modelsCount", { count: filteredModels.length })}</span>
              <span>{t("modelsView.reasoningCountFooter", { count: reasoningCount })}</span>
              {maxCtx > 0 && <span>{t("modelsView.maxContextFooter", { value: formatWindow(maxCtx) })}</span>}
            </div>
            <span>{protocolLabel(group.protocol)}</span>
          </div>
        )}
      </div>

      {(hiddenCount > 0 || (expanded && filteredModels.length > 6)) && (
        <button
          type="button"
          onClick={onToggleExpand}
          className="flex w-full items-center justify-center gap-1 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] py-2 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          {expanded ? <><ChevronDown className="h-3.5 w-3.5" /><span>{t("modelsView.collapseList")}</span></> : <><ChevronRight className="h-3.5 w-3.5" /><span>{t("modelsView.expandMoreModels", { count: hiddenCount })}</span></>}
        </button>
      )}
    </div>
  )
}
