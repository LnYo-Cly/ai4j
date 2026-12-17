import { Activity, Check, ChevronDown, ChevronRight, Loader2, Pencil, RefreshCw, Search, Trash2, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import { DataGridTags, type DataGridTagItem } from "@/components/ui/data-grid"
import { HighlightText } from "@/components/ui/marker"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import type { ModelConnectionState } from "@/lib/modelConnectionState"
import { cn } from "@/lib/utils"
import type { ModelDescriptor } from "@/types"

export interface ProviderGroup {
  id: string; title: string; provider: string; protocol: string; baseUrl: string; apiKeyMasked?: string; active: boolean; customModelIds?: string[]; enabledModels?: string[] | null; models: ModelDescriptor[]
}

export const isProviderModelEnabled = (enabledModels: string[] | null | undefined, modelId: string): boolean =>
  !Array.isArray(enabledModels) || enabledModels.includes(modelId)

export interface ProviderProbeFeedback {
  status: "ok" | "error"
  testedModel?: string
  latencyMs?: number
  error?: string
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
  capabilityFilter: "all" | "reasoning" | "multimodal" | "large"; expanded: boolean; fetching: boolean; testing?: boolean; saving: boolean
  connectionState?: ModelConnectionState
  probeFeedback?: ProviderProbeFeedback | null
  onChangeModelQuery: (q: string) => void; onChangeCapabilityFilter: (filter: "all" | "reasoning" | "multimodal" | "large") => void
  onToggleExpand: () => void; onRefresh: () => void; onTest?: () => void; onEdit: () => void; onDelete?: () => void
  onRemoveCustomModel?: (modelId: string) => void
  onToggleModelEnabled?: (modelId: string, enabled: boolean) => void
  onSelectModel: (input: { provider: string; protocol: string; model: string; baseUrl?: string; profileName?: string; reasoningEffort?: string; contextWindow?: number; maxOutputTokens?: number }) => Promise<void>
}

const TOOLBAR_BTN_CLS =
  "inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"
const hasReasoning = (m: ModelDescriptor) => Boolean(m.reasoning) || (m.reasoningLevels?.length ?? 0) > 0

function groupDotClass(active: boolean, connectionState?: ModelConnectionState, feedback?: ProviderProbeFeedback | null): string {
  if (feedback?.status === "ok") return "bg-[var(--ai4j-success-solid)]"
  if (feedback?.status === "error") return "bg-[var(--ai4j-danger-solid)]"
  if (!active) return "bg-[var(--ai4j-border-strong)]"
  if (connectionState === "verified") return "bg-[var(--ai4j-success-solid)]"
  if (connectionState === "failed") return "bg-[var(--ai4j-danger-solid)]"
  if (connectionState === "configured_unverified") return "bg-[var(--ai4j-warning-solid)]"
  return "bg-[var(--ai4j-border-strong)]"
}

export function ProviderModelGrid({
  group, activeModel, currentEffort, modelQuery, capabilityFilter, expanded, fetching, testing = false, saving, connectionState, probeFeedback,
  onChangeModelQuery, onChangeCapabilityFilter, onToggleExpand, onRefresh, onTest, onEdit, onDelete, onRemoveCustomModel, onToggleModelEnabled, onSelectModel,
}: ProviderModelGridProps) {
  const { t } = useTranslation()
  const q = modelQuery.trim().toLowerCase()
  const customSet = new Set(group.customModelIds ?? [])
  const enabledCount = group.models.reduce((acc, m) => acc + (isProviderModelEnabled(group.enabledModels, m.id) ? 1 : 0), 0)
  const probeModelId = group.models.find((m) => isProviderModelEnabled(group.enabledModels, m.id))?.id ?? group.models[0]?.id ?? ""
  const filteredModels = group.models.filter((m) => {
    if (q && !m.id.toLowerCase().includes(q) && !(m.displayName || "").toLowerCase().includes(q)) return false
    if (capabilityFilter === "reasoning" && !hasReasoning(m)) return false
    if (capabilityFilter === "multimodal" && !(m.inputModalities || []).some((mod) => mod === "image" || mod === "pdf" || mod === "audio")) return false
    return capabilityFilter !== "large" || (m.contextWindow ?? 0) >= 128000
  })

  const visibleModels = expanded || q.length > 0 || capabilityFilter !== "all" ? filteredModels : filteredModels.slice(0, 6)
  const hiddenCount = Math.max(0, filteredModels.length - visibleModels.length)

  return (
    <div data-testid={`provider-model-group-${group.id}`} className="space-y-2">
      <div className="overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-[var(--ai4j-shadow-sm)]">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2.5">
          <div className="flex min-w-0 items-center gap-2">
            <span className={cn("h-2 w-2 shrink-0 rounded-full", groupDotClass(group.active, connectionState, probeFeedback))} />
            <span className="truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{group.title}</span>
            <span className="shrink-0 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-secondary)]">{protocolLabel(group.protocol)}</span>
            {group.baseUrl && <span className="hidden truncate font-mono text-[12px] text-[var(--ai4j-text-muted)] sm:inline">{formatHost(group.baseUrl)}</span>}
            {group.apiKeyMasked && (
              <Tip content={t("modelsView.apiKeyMaskedTooltip")}>
                <span data-testid={`provider-key-mask-${group.id}`} className="hidden shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-dim)] md:inline">{group.apiKeyMasked}</span>
              </Tip>
            )}
            {Array.isArray(group.enabledModels) && group.models.length > 0 ? (
              <span data-testid={`provider-enabled-count-${group.id}`} className="hidden shrink-0 text-[11px] tabular-nums text-[var(--ai4j-text-dim)] lg:inline">
                {t("modelsView.enabledCountBadge", { enabled: enabledCount, total: group.models.length })}
              </span>
            ) : group.models.length > 1 ? (
              <span className="hidden shrink-0 text-[11px] tabular-nums text-[var(--ai4j-text-dim)] lg:inline">{t("modelsView.modelsCount", { count: group.models.length })}</span>
            ) : null}
            {probeFeedback?.status === "ok" && typeof probeFeedback.latencyMs === "number" && (
              <span data-testid={`provider-probe-ok-${group.id}`} className="shrink-0 rounded-full bg-[var(--ai4j-success-soft)] px-2 py-0.5 font-mono text-[11px] font-medium text-[var(--ai4j-success)]">
                {t("modelsView.testPassedInline", { ms: probeFeedback.latencyMs })}
              </span>
            )}
          </div>
          <div className="flex flex-wrap items-center gap-1">
            {group.models.length > 3 && (
              <>
                <div className="mr-1 flex h-7 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-[12px]">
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
                <div className="mr-1 inline-flex items-center rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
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
            <Tip content={t("modelsView.fetchModelsTooltip")}>
              <button type="button" data-testid={`provider-fetch-${group.id}`} disabled={fetching || !group.baseUrl} onClick={onRefresh} aria-label={t("modelsView.fetchModels")} className={TOOLBAR_BTN_CLS}>
                <RefreshCw className={cn("h-3.5 w-3.5", fetching && "animate-spin")} />
                <span>{t("modelsView.fetchModels")}</span>
              </button>
            </Tip>
            {onTest && (
              <Tip content={t("modelsView.testProviderTooltip", { model: probeModelId })}>
                <button type="button" data-testid={`provider-test-${group.id}`} disabled={testing || group.models.length === 0} onClick={onTest} aria-label={t("modelsView.testProvider")} className={TOOLBAR_BTN_CLS}>
                  {testing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Activity className="h-3.5 w-3.5" />}
                  <span>{t(testing ? "modelsView.verifyingConnection" : "modelsView.testProvider")}</span>
                </button>
              </Tip>
            )}
            <Tip content={t("modelsView.editConnectionTooltip")}>
              <button type="button" data-testid={`provider-edit-${group.id}`} onClick={onEdit} aria-label={t("modelsView.edit")} className={TOOLBAR_BTN_CLS}>
                <Pencil className="h-3.5 w-3.5" />
                <span>{t("modelsView.edit")}</span>
              </button>
            </Tip>
            {onDelete && (
              <Tip content={t("modelsView.deleteProviderTooltip")}>
                <button
                  type="button"
                  data-testid={`provider-delete-${group.id}`}
                  disabled={saving}
                  onClick={onDelete}
                  aria-label={t("modelsView.delete")}
                  className={cn(TOOLBAR_BTN_CLS, "hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)]")}
                >
                  <Trash2 className="h-3.5 w-3.5" />
                </button>
              </Tip>
            )}
          </div>
        </div>

        {probeFeedback?.status === "error" && probeFeedback.error && (
          <div data-testid={`provider-probe-err-${group.id}`} className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-danger-soft)] px-4 py-1.5 font-mono text-[11px] text-[var(--ai4j-danger)]">
            {probeFeedback.error}
          </div>
        )}

        <div className="divide-y divide-[var(--ai4j-border-subtle)]">
          {visibleModels.length === 0 ? (
            <div className="px-4 py-6 text-center text-[12px] text-[var(--ai4j-text-muted)]">
              {group.models.length === 0 ? t("modelsView.noModelsFetchedYet") : t("modelsView.noMatchingModels")}
            </div>
          ) : (
            visibleModels.map((m) => {
              const isRowActive = group.active && activeModel === m.id
              const isCustom = customSet.has(m.id)
              const isEnabled = isProviderModelEnabled(group.enabledModels, m.id)
              const tags: DataGridTagItem[] = []
              if (hasReasoning(m)) tags.push({ label: (m.reasoningLevels?.length ?? 0) > 0 ? t("modelsView.tagReasoningLevels", { count: m.reasoningLevels!.length }) : t("modelsView.tagReasoning"), tone: "violet" })
              if ((m.inputModalities || []).includes("image")) tags.push({ label: t("modelsView.tagVision"), tone: "blue" })
              if ((m.inputModalities || []).includes("pdf")) tags.push({ label: "PDF", tone: "amber" })

              return (
                <div
                  key={m.id}
                  data-active={isRowActive ? "true" : undefined}
                  data-enabled={isEnabled ? "true" : "false"}
                  className={cn(
                    "flex flex-wrap items-center justify-between gap-x-4 gap-y-1.5 px-4 py-2.5 transition-colors",
                    isRowActive ? "bg-[var(--ai4j-alpha-subtle)]" : "bg-[var(--ai4j-surface-elevated)] hover:bg-[var(--ai4j-alpha-subtle)]",
                  )}
                >
                  <div className="flex min-w-0 flex-1 flex-wrap items-center gap-2">
                    <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", isRowActive ? groupDotClass(true, connectionState, probeFeedback) : isEnabled ? "bg-[var(--ai4j-border-strong)]" : "bg-[var(--ai4j-border-subtle)]")} />
                    <span className={cn("truncate font-mono text-[13px] font-medium", isEnabled ? "text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)]")}><HighlightText text={m.id} query={modelQuery} /></span>
                    {isCustom && (
                      <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-text-muted)]">
                        {t("modelsView.customModelBadge")}
                      </span>
                    )}
                    {tags.length > 0 && <DataGridTags items={tags} maxVisible={2} />}
                    {(m.contextWindow ?? 0) > 0 && (
                      <span className="font-mono text-[11px] tabular-nums text-[var(--ai4j-text-muted)]">
                        {formatWindow(m.contextWindow)}
                        {(m.maxOutputTokens ?? 0) > 0 ? ` / ${formatWindow(m.maxOutputTokens)} out` : ""}
                      </span>
                    )}
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    {isCustom && !isRowActive && onRemoveCustomModel && (
                      <Tip content={t("modelsView.removeCustomModelTooltip")}>
                        <button
                          type="button"
                          disabled={saving}
                          onClick={() => onRemoveCustomModel(m.id)}
                          aria-label={`${t("modelsView.removeCustomModelTooltip")}: ${m.id}`}
                          className="inline-flex h-6 w-6 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] disabled:opacity-40 cursor-pointer"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      </Tip>
                    )}
                    {isRowActive ? (
                      <span className="inline-flex items-center gap-1 text-[12px] font-medium text-[var(--ai4j-success)]"><Check className="h-3.5 w-3.5" />{t("modelsView.inUse")}</span>
                    ) : isEnabled ? (
                      <button
                        type="button"
                        disabled={saving}
                        onClick={() => void onSelectModel({ provider: group.provider, protocol: group.protocol, model: m.id, baseUrl: group.baseUrl, profileName: group.title, reasoningEffort: currentEffort, contextWindow: m.contextWindow || undefined, maxOutputTokens: m.maxOutputTokens || undefined })}
                        className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        {t("modelsView.switchModel")}
                      </button>
                    ) : null}
                    {onToggleModelEnabled && (
                      <Tip content={t(isEnabled ? "modelsView.disableModelTooltip" : "modelsView.enableModelTooltip")}>
                        <Switch
                          size="sm"
                          checked={isEnabled}
                          disabled={saving}
                          data-testid={`model-enable-switch-${group.id}-${m.id}`}
                          aria-label={`${t(isEnabled ? "modelsView.disableModelTooltip" : "modelsView.enableModelTooltip")}: ${m.id}`}
                          onCheckedChange={(next) => onToggleModelEnabled(m.id, next)}
                        />
                      </Tip>
                    )}
                  </div>
                </div>
              )
            })
          )}
        </div>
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
