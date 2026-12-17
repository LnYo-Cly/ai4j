import { Plus, RefreshCw, Search, Trash2, X } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { formatWindow } from "@/components/models/ProviderModelGrid"
import { LabeledField, toErrMsg } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { ModelDescriptor } from "@/types"

export const MODEL_PROTOCOL_OPTIONS = [
  { id: "chat", label: "OpenAI Chat", provider: "openai" },
  { id: "responses", label: "Responses", provider: "openai" },
  { id: "messages", label: "Anthropic", provider: "anthropic" },
  { id: "gemini", label: "Gemini", provider: "gemini" },
] as const

export interface ModelConnectionSavePayload {
  customModels: string[]
  enabledModels?: string[]
  fetchedModels?: ModelDescriptor[]
}

export interface ModelConnectionModalProps {
  open: boolean; title: string; mode?: "add" | "edit" | null; profileTitle?: string
  draftName?: string; draftProvider?: string; draftProtocol: string; draftBaseUrl: string; draftApiKey: string
  draftCustomModels?: string[]; draftEnabledModels?: string[] | null; initialFetchedModels?: ModelDescriptor[]; saving: boolean
  onClose: () => void; onChangeName?: (v: string) => void; onSelectProtocol: (protocol: string, provider: string) => void
  onChangeBaseUrl: (v: string) => void; onChangeApiKey: (v: string) => void; onChangeCustomModels?: (models: string[]) => void
  onFetchModels?: (input: { profileName?: string; provider?: string; baseUrl: string; apiKey?: string }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  onSave: (payload: ModelConnectionSavePayload) => Promise<void>; onDelete?: () => void
}

function splitModelTokens(raw: string): string[] {
  return raw.split(/[\n,]+/).map((s) => s.trim()).filter(Boolean)
}

function mergeUniqueModels(existing: string[], additions: string[]): string[] {
  const seen = new Set(existing)
  const next = [...existing]
  for (const item of additions) {
    if (item && !seen.has(item)) {
      seen.add(item)
      next.push(item)
    }
  }
  return next
}

function toModalDescriptors(res: { models: string[]; items?: ModelDescriptor[] }, protocol: string): ModelDescriptor[] {
  if (Array.isArray(res.items) && res.items.length > 0) return res.items
  return (res.models || []).filter(Boolean).map((id) => ({
    id, displayName: id, group: id.split(/[-/]/)[0] || "model",
    reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: protocol,
  }))
}

export function ModelConnectionModal({
  open, title, mode = "add", profileTitle = "", draftName = "", draftProvider = "openai", draftProtocol, draftBaseUrl, draftApiKey,
  draftCustomModels = [], draftEnabledModels = null, initialFetchedModels = [], saving,
  onClose, onChangeName, onSelectProtocol, onChangeBaseUrl, onChangeApiKey, onChangeCustomModels, onFetchModels, onSave, onDelete,
}: ModelConnectionModalProps) {
  const { t } = useTranslation()
  const [customInput, setCustomInput] = useState("")
  const [modelFilter, setModelFilter] = useState("")
  const [fetching, setFetching] = useState(false)
  const [fetchError, setFetchError] = useState<string | null>(null)
  const [fetchedModels, setFetchedModels] = useState<ModelDescriptor[]>([])
  const [enabledSelection, setEnabledSelection] = useState<string[] | null>(null)

  useEffect(() => {
    if (!open) return
    setCustomInput("")
    setModelFilter("")
    setFetchError(null)
    setFetchedModels(initialFetchedModels)
    setEnabledSelection(Array.isArray(draftEnabledModels) ? [...draftEnabledModels] : null)
  }, [open]) // eslint-disable-line react-hooks/exhaustive-deps

  const modalModels = useMemo(() => {
    const seen = new Set<string>()
    const list: ModelDescriptor[] = []
    for (const m of fetchedModels) {
      if (m.id && !seen.has(m.id)) { seen.add(m.id); list.push(m) }
    }
    for (const id of draftCustomModels) {
      if (id && !seen.has(id)) {
        seen.add(id)
        list.push({ id, displayName: id, group: "custom", reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: draftProtocol })
      }
    }
    return list
  }, [fetchedModels, draftCustomModels, draftProtocol])

  const customSet = useMemo(() => new Set(draftCustomModels), [draftCustomModels])
  const filteredModels = useMemo(() => {
    const q = modelFilter.trim().toLowerCase()
    return q ? modalModels.filter((m) => m.id.toLowerCase().includes(q) || (m.displayName || "").toLowerCase().includes(q)) : modalModels
  }, [modalModels, modelFilter])

  const isRowEnabled = (id: string) => (enabledSelection === null ? true : enabledSelection.includes(id))
  const enabledCount = modalModels.reduce((acc, m) => acc + (isRowEnabled(m.id) ? 1 : 0), 0)

  const handleClose = () => {
    setCustomInput("")
    setModelFilter("")
    setFetchError(null)
    onClose()
  }

  const commitCustomInput = (): { custom: string[]; added: string[] } => {
    const tokens = splitModelTokens(customInput)
    if (!tokens.length) return { custom: draftCustomModels, added: [] }
    const merged = mergeUniqueModels(draftCustomModels, tokens)
    onChangeCustomModels?.(merged)
    setEnabledSelection((prev) => (prev === null ? null : mergeUniqueModels(prev, tokens)))
    setCustomInput("")
    return { custom: merged, added: tokens }
  }

  const removeCustomModel = (id: string) => {
    onChangeCustomModels?.(draftCustomModels.filter((m) => m !== id))
    setEnabledSelection((prev) => (prev === null ? null : prev.filter((m) => m !== id)))
  }

  const toggleModelEnabled = (id: string, next: boolean) => {
    setEnabledSelection((prev) => {
      const base = prev === null ? modalModels.map((m) => m.id) : prev
      return next ? mergeUniqueModels(base, [id]) : base.filter((item) => item !== id)
    })
  }

  const handleFetchInModal = async () => {
    if (!onFetchModels || !draftBaseUrl.trim()) return
    setFetching(true)
    setFetchError(null)
    try {
      const res = await onFetchModels({
        profileName: mode === "edit" && profileTitle ? profileTitle : undefined,
        provider: draftProvider,
        baseUrl: draftBaseUrl.trim(),
        apiKey: draftApiKey.trim() || undefined,
      })
      const descs = toModalDescriptors(res, draftProtocol)
      setFetchedModels(descs)
      if (mode === "add") {
        setEnabledSelection((prev) => (prev === null ? [...draftCustomModels] : prev))
      }
    } catch (err) {
      setFetchError(toErrMsg(err))
    } finally {
      setFetching(false)
    }
  }

  const handleSubmit = async () => {
    if (!draftBaseUrl.trim()) return
    const { custom: finalCustomModels, added } = commitCustomInput()
    const finalEnabled = enabledSelection === null
      ? undefined
      : mergeUniqueModels(enabledSelection, added)
    await onSave({
      customModels: finalCustomModels,
      enabledModels: finalEnabled,
      fetchedModels: fetchedModels.length > 0 ? fetchedModels : undefined,
    })
  }

  const submitLabel = mode === "add" ? t("modelsView.addProviderSubmit") : t("modelsView.saveProvider")

  return (
    <Dialog open={open} onOpenChange={(next) => !next && handleClose()}>
      <DialogContent className="max-h-[85vh] max-w-lg overflow-y-auto">
        <DialogHeader><DialogTitle>{title}</DialogTitle></DialogHeader>
        <div className="mt-4 space-y-3.5">
          {onChangeName && (
            <LabeledField label={t("modelsView.connectionNameLabel")}>
              <Input data-testid="model-conn-name-input" value={draftName} onChange={(e) => onChangeName(e.target.value)} placeholder={t("modelsView.connectionNamePlaceholder")} className="text-[12px]" />
            </LabeledField>
          )}
          <LabeledField label={t("modelsView.protocolLabel")}>
            <SegmentedControl
              fullWidth size="md" value={draftProtocol}
              options={MODEL_PROTOCOL_OPTIONS.map((o) => ({ value: o.id, label: o.label }))}
              onValueChange={(nextProto) => {
                const matched = MODEL_PROTOCOL_OPTIONS.find((o) => o.id === nextProto)
                onSelectProtocol(nextProto, matched ? matched.provider : "openai")
              }}
            />
          </LabeledField>
          <LabeledField label="Base URL">
            <Input data-testid="model-conn-baseurl-input" value={draftBaseUrl} onChange={(e) => onChangeBaseUrl(e.target.value)} placeholder="https://api.openai.com/v1" className="font-mono text-[12px]" />
          </LabeledField>
          <LabeledField label="API Key">
            <Input data-testid="model-conn-apikey-input" type="password" value={draftApiKey} onChange={(e) => onChangeApiKey(e.target.value)} placeholder={t(mode === "edit" ? "modelsView.apiKeyPlaceholder" : "modelsView.apiKeyNewPlaceholder")} className="font-mono text-[12px]" />
          </LabeledField>
          {onFetchModels && (
            <div className="space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2">
                  <span className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{t("modelsView.modalModelsLabel")}</span>
                  {modalModels.length > 0 && (
                    <span data-testid="model-conn-enabled-count" className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[11px] tabular-nums text-[var(--ai4j-text-muted)]">
                      {t("modelsView.enabledCountBadge", { enabled: enabledCount, total: modalModels.length })}
                    </span>
                  )}
                </div>
                <div className="flex items-center gap-1.5">
                  {modalModels.length > 1 && (
                    <>
                      <button
                        type="button"
                        data-testid="model-conn-select-all-btn"
                        onClick={() => setEnabledSelection(modalModels.map((m) => m.id))}
                        className="rounded-md px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        {t("modelsView.selectAllModels")}
                      </button>
                      <button
                        type="button"
                        data-testid="model-conn-clear-all-btn"
                        onClick={() => setEnabledSelection([])}
                        className="rounded-md px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        {t("modelsView.clearAllModels")}
                      </button>
                    </>
                  )}
                  <Tip content={t("modelsView.fetchModelsTooltip")}>
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      data-testid="model-conn-fetch-btn"
                      disabled={fetching || !draftBaseUrl.trim()}
                      onClick={() => void handleFetchInModal()}
                    >
                      <RefreshCw className={cn("h-3.5 w-3.5", fetching && "animate-spin")} />
                      <span>{t(fetching ? "modelsView.fetchingModels" : "modelsView.fetchModels")}</span>
                    </Button>
                  </Tip>
                </div>
              </div>
              {fetchError && (
                <div data-testid="model-conn-fetch-error" className="rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 font-mono text-[11px] text-[var(--ai4j-danger)]">
                  {fetchError}
                </div>
              )}
              {modalModels.length > 0 && (
                <div data-testid="model-conn-models-list" className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
                  {modalModels.length > 6 && (
                    <div className="flex items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2.5 py-1.5">
                      <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                      <input
                        type="text"
                        value={modelFilter}
                        onChange={(e) => setModelFilter(e.target.value)}
                        placeholder={t("modelsView.filterModalModelsPlaceholder")}
                        className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
                      />
                    </div>
                  )}
                  <div className="max-h-44 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
                    {filteredModels.length === 0 ? (
                      <div className="px-3 py-4 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("modelsView.noMatchingModels")}</div>
                    ) : filteredModels.map((m) => {
                      const enabled = isRowEnabled(m.id)
                      const isCustom = customSet.has(m.id)
                      return (
                        <div key={m.id} className="flex items-center justify-between gap-2 px-3 py-2">
                          <div className="flex min-w-0 flex-1 items-center gap-1.5">
                            <span className={cn("truncate font-mono text-[12px]", enabled ? "font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)]")}>{m.id}</span>
                            {isCustom && <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1 py-[1px] text-[11px] text-[var(--ai4j-text-muted)]">{t("modelsView.customModelBadge")}</span>}
                            {(m.contextWindow ?? 0) > 0 && <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] font-mono text-[11px] tabular-nums text-[var(--ai4j-text-muted)]">{formatWindow(m.contextWindow)}</span>}
                          </div>
                          <Switch
                            size="sm"
                            checked={enabled}
                            disabled={saving}
                            data-testid={`model-conn-toggle-${m.id}`}
                            aria-label={`${t(enabled ? "modelsView.disableModelTooltip" : "modelsView.enableModelTooltip")}: ${m.id}`}
                            onCheckedChange={(next) => toggleModelEnabled(m.id, next)}
                          />
                        </div>
                      )
                    })}
                  </div>
                </div>
              )}
            </div>
          )}
          <LabeledField
            label={(
              <Tip content={t("modelsView.customModelsTooltip")}>
                <span className="cursor-help border-b border-dotted border-[var(--ai4j-border-strong)]">{t("modelsView.customModelsLabel")}</span>
              </Tip>
            )}
          >
            <div className="flex items-center gap-1.5">
              <Input
                data-testid="model-conn-custom-input"
                value={customInput}
                onChange={(e) => setCustomInput(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" && !e.nativeEvent.isComposing) {
                    e.preventDefault()
                    commitCustomInput()
                  }
                }}
                placeholder={t("modelsView.customModelsPlaceholder")}
                className="min-w-0 flex-1 font-mono text-[12px]"
              />
              <Button
                type="button"
                variant="outline"
                size="sm"
                data-testid="model-conn-add-custom-btn"
                disabled={!customInput.trim()}
                onClick={() => { commitCustomInput() }}
                className="shrink-0"
              >
                <Plus className="h-3.5 w-3.5" />
                <span>{t("modelsView.addCustomModel")}</span>
              </Button>
            </div>
            {draftCustomModels.length > 0 && (
              <div data-testid="model-conn-custom-list" className="mt-2 flex max-h-28 flex-wrap gap-1.5 overflow-y-auto">
                {draftCustomModels.map((id) => (
                  <span
                    key={id}
                    className="inline-flex max-w-full items-center gap-1 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-primary)]"
                  >
                    <span className="truncate">{id}</span>
                    <button
                      type="button"
                      aria-label={`${t("modelsView.removeCustomModelTooltip")}: ${id}`}
                      onClick={() => removeCustomModel(id)}
                      className="shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-danger)] cursor-pointer"
                    >
                      <X className="h-3 w-3" />
                    </button>
                  </span>
                ))}
              </div>
            )}
          </LabeledField>
        </div>
        <div className="mt-5 flex items-center justify-between gap-2">
          <div>
            {mode === "edit" && onDelete && (
              <Tip content={t("modelsView.deleteProviderTooltip")}>
                <Button
                  type="button"
                  variant="ghost"
                  size="sm"
                  data-testid="model-conn-delete-btn"
                  disabled={saving}
                  onClick={onDelete}
                  className="text-[var(--ai4j-danger)] hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)]"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  <span>{t("modelsView.delete")}</span>
                </Button>
              </Tip>
            )}
          </div>
          <div className="flex items-center gap-2">
            <Button type="button" variant="ghost" size="sm" onClick={handleClose}>{t("common.cancel")}</Button>
            <Button
              type="button"
              variant="primary"
              size="sm"
              data-testid="model-conn-submit-btn"
              disabled={saving || !draftBaseUrl.trim()}
              onClick={() => void handleSubmit()}
            >
              {submitLabel}
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  )
}
