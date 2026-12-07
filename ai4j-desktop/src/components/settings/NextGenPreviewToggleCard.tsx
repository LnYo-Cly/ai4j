import { Sparkles } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Switch } from "@/components/ui/switch"
import {
  setNextGenPreviewEnabled,
  useNextGenPreviewEnabled,
} from "@/lib/nextGenPreviewFlag"

export function NextGenPreviewToggleCard({
  onToast,
}: {
  onToast?: (message: string) => void
}) {
  const { t } = useTranslation()
  const enabled = useNextGenPreviewEnabled()

  const handleToggle = (next: boolean) => {
    setNextGenPreviewEnabled(next)
    onToast?.(
      next
        ? t("nextGenPreview.settingsCard.enabledHint")
        : t("nextGenPreview.settingsCard.disabledHint"),
    )
  }

  return (
    <div
      data-testid="nextgen-preview-settings-card"
      className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]"
    >
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-[200px] flex-1">
          <div className="flex items-center gap-2">
            <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
            <span className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
              {t("nextGenPreview.settingsCard.title")}
            </span>
            <Badge variant={enabled ? "blue" : "default"}>
              {t("nextGenPreview.settingsCard.badge")}
            </Badge>
          </div>
          <p className="mt-1 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.settingsCard.desc")}
          </p>
        </div>
        <Switch
          data-testid="nextgen-preview-toggle"
          aria-label={t("nextGenPreview.settingsCard.title")}
          checked={enabled}
          onCheckedChange={handleToggle}
        />
      </div>
      <div className="mt-2.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[11.5px] text-[var(--ai4j-text-muted)]">
        {enabled
          ? t("nextGenPreview.settingsCard.enabledHint")
          : t("nextGenPreview.settingsCard.disabledHint")}
      </div>
    </div>
  )
}
