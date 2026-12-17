import { Check, ChevronDown, ChevronUp, Plus, RefreshCw, Search, X } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Tip } from "@/components/ui/tooltip"
import { getDiscoveredInstanceModels, getEnabledInstanceModels } from "@/lib/acpCatalogModel"
import { cn } from "@/lib/utils"
import type { RuntimeInstanceItem } from "@/runtimeTypes"

interface AcpModelAllowlistPickerProps {
  instance: RuntimeInstanceItem
  busy: boolean
  discovering: boolean
  onDiscoverModels?: (instance: RuntimeInstanceItem) => Promise<void>
  onUpdateModels: (instance: RuntimeInstanceItem, nextModels: string[], nextPrimary: string) => Promise<void>
}

export function AcpModelAllowlistPicker({
  instance,
  busy,
  discovering,
  onDiscoverModels,
  onUpdateModels,
}: AcpModelAllowlistPickerProps) {
  const { t } = useTranslation()
  const [pickerOpen, setPickerOpen] = useState(false)
  const [query, setQuery] = useState("")
  const [onlySelected, setOnlySelected] = useState(false)
  const [customDraft, setCustomDraft] = useState("")

  const enabledModels = useMemo(() => getEnabledInstanceModels(instance), [instance])
  const discoveredModels = useMemo(() => getDiscoveredInstanceModels(instance), [instance])
  const enabledSet = useMemo(() => new Set(enabledModels.map((m) => m.toLowerCase())), [enabledModels])
  const primaryModel = (instance.model || enabledModels[0] || "").trim()

  const filteredDiscovered = useMemo(() => {
    const q = query.trim().toLowerCase()
    return discoveredModels.filter((m) => {
      if (onlySelected && !enabledSet.has(m.toLowerCase())) return false
      return !q || m.toLowerCase().includes(q)
    })
  }, [discoveredModels, enabledSet, onlySelected, query])

  const handleToggleModel = async (modelId: string) => {
    const low = modelId.toLowerCase()
    const exists = enabledSet.has(low)
    let nextModels: string[]
    if (exists) {
      nextModels = enabledModels.filter((m) => m.toLowerCase() !== low)
    } else {
      nextModels = [...enabledModels, modelId]
    }
    const nextPrimary = nextModels.some((m) => m.toLowerCase() === primaryModel.toLowerCase())
      ? primaryModel
      : (nextModels[0] || "")
    await onUpdateModels(instance, nextModels, nextPrimary)
  }

  const handleSetPrimary = async (modelId: string) => {
    const low = modelId.toLowerCase()
    const nextModels = enabledSet.has(low) ? enabledModels : [modelId, ...enabledModels]
    await onUpdateModels(instance, nextModels, modelId)
  }

  const handleAddCustom = async () => {
    const clean = customDraft.trim()
    if (!clean) return
    const nextModels = enabledSet.has(clean.toLowerCase()) ? enabledModels : [...enabledModels, clean]
    const nextPrimary = primaryModel || clean
    setCustomDraft("")
    await onUpdateModels(instance, nextModels, nextPrimary)
  }

  const totalDiscovered = discoveredModels.length

  return (
    <div data-testid={`acp-model-allowlist-${instance.id}`} className="space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
          <span className="font-medium text-[var(--ai4j-text-secondary)]">{t("agentsView.allowedDispatchModels")}</span>
          <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10px] tabular-nums text-[var(--ai4j-text-muted)]">
            {totalDiscovered > 0
              ? t("agentsView.selectedOfTotal", { selected: enabledModels.length, total: totalDiscovered })
              : t("agentsView.selectedCount", { count: enabledModels.length })}
          </span>
        </div>
        <div className="flex items-center gap-1">
          {onDiscoverModels && (
            <Tip content={t("agentsView.fetchModelsTip")}>
              <Button
                size="sm"
                variant="ghost"
                data-testid={`acp-discover-models-${instance.id}`}
                disabled={busy}
                onClick={() => void onDiscoverModels(instance)}
                className="h-6 px-2 text-[11px] text-[var(--ai4j-text-muted)]"
              >
                <RefreshCw className={cn("h-3 w-3", discovering && "animate-spin")} />
                <span>{t("agentsView.fetchModels")}</span>
              </Button>
            </Tip>
          )}
          <Button
            size="sm"
            variant="outline"
            data-testid={`acp-manage-models-btn-${instance.id}`}
            disabled={busy}
            onClick={() => setPickerOpen((v) => !v)}
            className="h-6 px-2 text-[11px]"
          >
            <span>{t(pickerOpen ? "agentsView.doneSelectModels" : "agentsView.selectModelsBtn")}</span>
            {pickerOpen ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
          </Button>
        </div>
      </div>

      <div className="flex flex-wrap items-center gap-1.5">
        {enabledModels.length === 0 ? (
          <span className="rounded-md border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
            {t("agentsView.defaultModelChip")}
          </span>
        ) : (
          enabledModels.map((m) => {
            const isPrimary = primaryModel.toLowerCase() === m.toLowerCase()
            return (
              <span
                key={m}
                data-testid={`acp-enabled-model-chip-${m}`}
                className={cn(
                  "inline-flex max-w-full items-center gap-1 rounded-md border px-2 py-0.5 font-mono text-[11px] transition-colors",
                  isPrimary
                    ? "border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-2)] font-medium text-[var(--ai4j-text-primary)]"
                    : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]",
                )}
              >
                <Tip content={isPrimary ? t("agentsView.primaryModelTip") : t("agentsView.setPrimaryModelTip")}>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => void handleSetPrimary(m)}
                    className="inline-flex min-w-0 cursor-pointer items-center gap-1 truncate text-left"
                  >
                    {isPrimary && <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ai4j-accent)]" />}
                    <span className="truncate">{m}</span>
                  </button>
                </Tip>
                <Tip content={t("agentsView.disableModelTip")}>
                  <button
                    type="button"
                    aria-label={`disable ${m}`}
                    disabled={busy}
                    onClick={() => void handleToggleModel(m)}
                    className="ml-0.5 shrink-0 cursor-pointer rounded p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-surface-0)] hover:text-[var(--ai4j-text-primary)]"
                  >
                    <X className="h-2.5 w-2.5" />
                  </button>
                </Tip>
              </span>
            )
          })
        )}
      </div>

      {pickerOpen && (
        <div data-testid={`acp-model-picker-panel-${instance.id}`} className="space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5">
          <div className="flex flex-wrap items-center gap-1.5">
            <div className="flex h-7 min-w-[140px] flex-1 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2">
              <Search className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
              <input
                type="text"
                data-testid={`acp-model-search-${instance.id}`}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder={t("modelConfig.searchModelsPlaceholder")}
                className="min-w-0 flex-1 bg-transparent text-[11px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
              />
            </div>
            {discoveredModels.length > 0 && (
              <button
                type="button"
                onClick={() => setOnlySelected((v) => !v)}
                className={cn(
                  "h-7 cursor-pointer rounded-lg border px-2 text-[11px] transition-colors",
                  onlySelected
                    ? "border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)]"
                    : "border-transparent text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                {t("agentsView.onlySelectedModels")}
              </button>
            )}
          </div>

          {filteredDiscovered.length > 0 ? (
            <div className="max-h-[188px] space-y-0.5 overflow-y-auto pr-0.5">
              {filteredDiscovered.map((m) => {
                const checked = enabledSet.has(m.toLowerCase())
                const isPrimary = primaryModel.toLowerCase() === m.toLowerCase()
                return (
                  <button
                    key={m}
                    type="button"
                    disabled={busy}
                    data-testid={`acp-model-option-${m}`}
                    onClick={() => void handleToggleModel(m)}
                    className={cn(
                      "flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg px-2 py-1.5 text-left transition-colors",
                      checked
                        ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)]"
                        : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    <span className="flex min-w-0 flex-1 items-center gap-2">
                      <span
                        className={cn(
                          "flex h-3.5 w-3.5 shrink-0 items-center justify-center rounded border transition-colors",
                          checked
                            ? "border-[var(--ai4j-text-primary)] bg-[var(--ai4j-text-primary)] text-[var(--ai4j-surface-0)]"
                            : "border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-0)]",
                        )}
                      >
                        {checked && <Check className="h-2.5 w-2.5" />}
                      </span>
                      <span className="truncate font-mono text-[11px]">{m}</span>
                    </span>
                    {isPrimary && (
                      <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10px] font-medium text-[var(--ai4j-text-muted)]">
                        {t("agentsView.primaryTag")}
                      </span>
                    )}
                  </button>
                )
              })}
            </div>
          ) : (
            <div className="py-3 text-center text-[11px] text-[var(--ai4j-text-dim)]">
              {discoveredModels.length === 0 ? t("agentsView.fetchModelsToSelectHint") : t("modelConfig.noMatchingModels")}
            </div>
          )}

          <div className="flex items-center gap-1.5 border-t border-[var(--ai4j-border-subtle)] pt-2">
            <input
              type="text"
              value={customDraft}
              onChange={(e) => setCustomDraft(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault()
                  void handleAddCustom()
                }
              }}
              placeholder={t("agentsView.modelPlaceholder")}
              className="h-7 min-w-0 flex-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 font-mono text-[11px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
            />
            <Button
              type="button"
              size="sm"
              variant="outline"
              disabled={busy || !customDraft.trim()}
              onClick={() => void handleAddCustom()}
              className="h-7 px-2 text-[11px]"
            >
              <Plus className="h-3 w-3" />
              <span>{t("agentsView.addModel")}</span>
            </Button>
          </div>
        </div>
      )}
    </div>
  )
}
