import { ArrowUp, Loader2 } from "lucide-react"
import { useTranslation } from "react-i18next"
import { UpdateAvailableModal } from "@/components/modals/UpdateAvailableModal"
import { useAppUpdate } from "@/hooks/useAppUpdate"

export function UpdateCapsule() {
  const { i18n } = useTranslation()
  const isEn = (i18n.language || "").toLowerCase().startsWith("en")
  const { update, modalOpen, installing, progress, openModal } = useAppUpdate()

  const hasUpdate = Boolean(update?.hasUpdate)
  if (!hasUpdate && !modalOpen) {
    return null
  }

  const label = installing
    ? typeof progress?.percent === "number"
      ? `${progress.percent}%`
      : isEn
        ? "Updating"
        : "更新中"
    : isEn
      ? "Update"
      : "更新"

  return (
    <>
      {hasUpdate && update && (
        <button
          type="button"
          data-no-drag="true"
          data-update-capsule="true"
          onClick={openModal}
          title={
            isEn
              ? `Update available: v${update.latestVersion}`
              : `发现新版本 v${update.latestVersion}，点击查看更新内容`
          }
          className="inline-flex h-7 shrink-0 items-center gap-1 rounded-full border border-indigo-300/75 bg-indigo-500/12 px-2.5 text-[11.5px] font-medium text-indigo-600 transition-colors hover:border-indigo-400/80 hover:bg-indigo-500/20 dark:border-indigo-400/35 dark:bg-indigo-500/20 dark:text-indigo-300 dark:hover:bg-indigo-500/30 cursor-pointer"
        >
          {installing ? (
            <Loader2 className="h-3 w-3 animate-spin" />
          ) : (
            <ArrowUp className="h-3 w-3" />
          )}
          <span>{label}</span>
        </button>
      )}
      <UpdateAvailableModal />
    </>
  )
}
