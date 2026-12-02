import { Globe, Loader2 } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { SettingsSnapshot, WebConfigSnapshot } from "@/types"

export function resolveWebSearchEnabled(
  webConfig: WebConfigSnapshot | null | undefined,
  settings: SettingsSnapshot | null | undefined,
): boolean {
  if (webConfig && typeof webConfig.searchEnabled === "boolean") {
    return webConfig.searchEnabled
  }
  const section = settings?.values?.webSearch
  const mode = typeof section?.searchMode === "string" ? section.searchMode.toLowerCase() : "auto"
  if (mode === "off") return false
  if (typeof section?.searchEnabled === "boolean") return section.searchEnabled
  return true
}

export function resolveWebSearchMode(
  webConfig: WebConfigSnapshot | null | undefined,
  settings: SettingsSnapshot | null | undefined,
): string {
  if (webConfig?.searchMode) return webConfig.searchMode
  const raw = settings?.values?.webSearch?.searchMode
  return typeof raw === "string" && raw.trim() ? raw.trim() : "auto"
}

export function WebSearchToggleChip({
  webConfig,
  settings,
  connected,
  saving = false,
  onToggle,
}: {
  webConfig?: WebConfigSnapshot | null
  settings?: SettingsSnapshot | null
  connected: boolean
  saving?: boolean
  onToggle: (nextEnabled: boolean) => void
}) {
  const { t } = useTranslation()
  const enabled = resolveWebSearchEnabled(webConfig, settings)
  const mode = resolveWebSearchMode(webConfig, settings)
  const provider = webConfig?.effectiveClientSearchProvider || webConfig?.searchProvider || "auto"
  const detail = mode === "auto" ? `${mode} · ${provider}` : mode

  const tooltip = !connected
    ? t("composerWebSearch.offlineTooltip")
    : enabled
      ? t("composerWebSearch.enabledTooltip", { detail })
      : t("composerWebSearch.disabledTooltip")

  return (
    <Tip content={tooltip}>
      <button
        type="button"
        disabled={!connected || saving}
        aria-pressed={enabled}
        onClick={() => onToggle(!enabled)}
        className={cn(
          "inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2 text-[12px] font-medium transition-colors active:scale-[0.98]",
          !connected || saving ? "cursor-not-allowed opacity-50" : "cursor-pointer",
          enabled
            ? "bg-blue-50/90 text-blue-600 hover:bg-blue-100/80 dark:bg-blue-500/16 dark:text-blue-400 dark:hover:bg-blue-500/24"
            : "text-zinc-500 hover:bg-zinc-100 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
        )}
      >
        {saving ? (
          <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin" />
        ) : (
          <Globe className={cn("h-3.5 w-3.5 shrink-0", !enabled && "opacity-75")} />
        )}
        <span className="hidden sm:inline">{t("composerWebSearch.label")}</span>
      </button>
    </Tip>
  )
}
