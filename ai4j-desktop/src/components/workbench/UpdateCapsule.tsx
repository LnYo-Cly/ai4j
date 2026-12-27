import { ArrowUp, Loader2 } from "lucide-react"
import { useTranslation } from "react-i18next"
import { useAppUpdate } from "@/hooks/useAppUpdate"

export function UpdateCapsule({ compact = false }: { compact?: boolean }) {
  const { i18n } = useTranslation()
  const isEn = (i18n.language || "").toLowerCase().startsWith("en")
  const { update, installing, progress, openModal } = useAppUpdate()
  if (!update?.hasUpdate) return null
  const label = installing
    ? typeof progress?.percent === "number" ? `${progress.percent}%` : isEn ? "Updating" : "更新中"
    : isEn ? "Update" : "更新"
  return (
    <button type="button" data-no-drag="true" data-testid="sidebar-update" data-update-capsule="true" onClick={openModal} title={isEn ? `Update available: v${update.latestVersion}` : `发现新版本 v${update.latestVersion}，点击查看更新内容`} aria-label={label} className="inline-flex h-7 shrink-0 cursor-pointer items-center justify-center gap-1 rounded-lg bg-[var(--ai4j-accent-soft)] px-2 text-xs font-medium text-[var(--ai4j-accent-text)] hover:bg-[var(--ai4j-alpha-medium)]">
      {installing ? <Loader2 className="h-3 w-3 animate-spin" /> : <ArrowUp className="h-3 w-3" />}{!compact && <span>{label}</span>}
    </button>
  )
}
