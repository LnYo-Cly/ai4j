import { Plus, Trash2, X } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { LabeledField } from "@/components/settings/settingsPrimitives"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"

export const MODEL_PROTOCOL_OPTIONS = [
  { id: "chat", label: "OpenAI Chat", provider: "openai" },
  { id: "responses", label: "Responses", provider: "openai" },
  { id: "messages", label: "Anthropic", provider: "anthropic" },
  { id: "gemini", label: "Gemini", provider: "gemini" },
] as const

export interface ModelConnectionModalProps {
  open: boolean; title: string; mode?: "add" | "edit" | null; draftName?: string; draftProtocol: string; draftBaseUrl: string; draftApiKey: string
  draftCustomModels?: string[]; saving: boolean
  onClose: () => void; onChangeName?: (v: string) => void; onSelectProtocol: (protocol: string, provider: string) => void
  onChangeBaseUrl: (v: string) => void; onChangeApiKey: (v: string) => void; onChangeCustomModels?: (models: string[]) => void
  onSave: (customModels: string[]) => Promise<void>; onDelete?: () => void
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

export function ModelConnectionModal({
  open, title, mode = "add", draftName = "", draftProtocol, draftBaseUrl, draftApiKey, draftCustomModels = [], saving,
  onClose, onChangeName, onSelectProtocol, onChangeBaseUrl, onChangeApiKey, onChangeCustomModels, onSave, onDelete,
}: ModelConnectionModalProps) {
  const { t } = useTranslation()
  const [customInput, setCustomInput] = useState("")

  const handleClose = () => {
    setCustomInput("")
    onClose()
  }

  const commitCustomInput = (): string[] => {
    const tokens = splitModelTokens(customInput)
    if (!tokens.length) return draftCustomModels
    const merged = mergeUniqueModels(draftCustomModels, tokens)
    onChangeCustomModels?.(merged)
    setCustomInput("")
    return merged
  }

  const removeCustomModel = (id: string) => {
    onChangeCustomModels?.(draftCustomModels.filter((m) => m !== id))
  }

  const handleSubmit = async () => {
    if (!draftBaseUrl.trim()) return
    const finalCustomModels = commitCustomInput()
    await onSave(finalCustomModels)
  }

  const submitLabel = mode === "add" ? t("modelsView.addProviderSubmit") : t("modelsView.saveProvider")

  return (
    <Dialog open={open} onOpenChange={(next) => !next && handleClose()}>
      <DialogContent className="max-w-md">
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
