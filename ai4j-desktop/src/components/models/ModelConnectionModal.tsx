import { RefreshCw } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { cn } from "@/lib/utils"

export const MODEL_PROTOCOL_OPTIONS = [
  { id: "chat", label: "OpenAI Chat", provider: "openai" },
  { id: "responses", label: "Responses", provider: "openai" },
  { id: "messages", label: "Anthropic", provider: "anthropic" },
  { id: "gemini", label: "Gemini", provider: "gemini" },
] as const

export interface ModelConnectionModalProps {
  open: boolean
  title: string
  draftProtocol: string
  draftBaseUrl: string
  draftApiKey: string
  draftModel: string
  modalFetched: string[]
  modalFetching: boolean
  saving: boolean
  onClose: () => void
  onSelectProtocol: (protocol: string, provider: string) => void
  onChangeBaseUrl: (v: string) => void
  onChangeApiKey: (v: string) => void
  onChangeModel: (v: string) => void
  onFetchModels: () => Promise<void>
  onSave: () => Promise<void>
}

export function ModelConnectionModal({
  open,
  title,
  draftProtocol,
  draftBaseUrl,
  draftApiKey,
  draftModel,
  modalFetched,
  modalFetching,
  saving,
  onClose,
  onSelectProtocol,
  onChangeBaseUrl,
  onChangeApiKey,
  onChangeModel,
  onFetchModels,
  onSave,
}: ModelConnectionModalProps) {
  const { t } = useTranslation()

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
        </DialogHeader>

        <div className="mt-4 space-y-3.5">
          <div>
            <div className="mb-1.5 text-[12px] font-medium text-[var(--ai4j-text-muted)]">
              {t("modelsView.protocolLabel")}
            </div>
            <SegmentedControl
              fullWidth
              size="md"
              value={draftProtocol}
              options={MODEL_PROTOCOL_OPTIONS.map((opt) => ({ value: opt.id, label: opt.label }))}
              onValueChange={(nextProto) => {
                const matched = MODEL_PROTOCOL_OPTIONS.find((opt) => opt.id === nextProto)
                onSelectProtocol(nextProto, matched ? matched.provider : "openai")
              }}
            />
          </div>

          <div>
            <div className="mb-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">Base URL</div>
            <Input
              value={draftBaseUrl}
              onChange={(e) => onChangeBaseUrl(e.target.value)}
              placeholder="https://api.openai.com/v1"
              className="font-mono text-[12.5px]"
            />
          </div>

          <div>
            <div className="mb-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">API Key</div>
            <Input
              type="password"
              value={draftApiKey}
              onChange={(e) => onChangeApiKey(e.target.value)}
              placeholder={t("modelsView.apiKeyPlaceholder")}
              className="font-mono text-[12.5px]"
            />
          </div>

          <div>
            <div className="mb-1 flex items-center justify-between">
              <span className="text-[12px] font-medium text-[var(--ai4j-text-muted)]">
                {t("modelsView.colModelId")}
              </span>
              <button
                type="button"
                disabled={modalFetching || !draftBaseUrl.trim()}
                onClick={() => void onFetchModels()}
                className="inline-flex items-center gap-1 text-[11.5px] text-[var(--ai4j-accent)] hover:underline disabled:opacity-40 cursor-pointer"
              >
                <RefreshCw className={cn("h-3 w-3", modalFetching && "animate-spin")} />
                <span>{t("modelsView.fetchAvailableModels")}</span>
              </button>
            </div>
            <Input
              value={draftModel}
              onChange={(e) => onChangeModel(e.target.value)}
              placeholder={t("modelsView.modelIdPlaceholder")}
              className="font-mono text-[12.5px]"
            />
            {modalFetched.length > 0 && (
              <div className="mt-2 flex max-h-28 flex-wrap gap-1.5 overflow-y-auto">
                {modalFetched.slice(0, 24).map((id) => (
                  <button
                    key={id}
                    type="button"
                    onClick={() => onChangeModel(id)}
                    className={cn(
                      "rounded-md border px-2 py-0.5 font-mono text-[11px] transition-colors cursor-pointer",
                      draftModel === id
                        ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                        : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]",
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
          <Button variant="ghost" size="sm" onClick={onClose}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={saving || !draftModel.trim()}
            onClick={() => void onSave()}
          >
            {t("modelsView.saveAndSwitch")}
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  )
}
