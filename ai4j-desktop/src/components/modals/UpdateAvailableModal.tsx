import {
  AlertCircle,
  CheckCircle2,
  Download,
  ExternalLink,
  Loader2,
  ShieldCheck,
} from "lucide-react"
import { Fragment, useMemo } from "react"
import { useTranslation } from "react-i18next"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { useAppUpdate } from "@/hooks/useAppUpdate"
import {
  type AggregatedChangelog,
  aggregateReleaseNotes,
  type ChangelogItem,
  formatBytes,
} from "@/lib/updateNotes"

function isWindowsPlatform(): boolean {
  if (typeof navigator === "undefined") return false
  return /Win/i.test(navigator.platform || navigator.userAgent)
}

function renderInlineCode(text: string) {
  const parts = text.split(/(`[^`]+`)/g)
  return parts.map((part, idx) => {
    if (part.startsWith("`") && part.endsWith("`") && part.length > 2) {
      return (
        <code
          key={idx}
          className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[11px] text-zinc-700 dark:bg-white/[0.08] dark:text-zinc-200"
        >
          {part.slice(1, -1)}
        </code>
      )
    }
    return <Fragment key={idx}>{part}</Fragment>
  })
}

function ChangelogSection({
  title,
  items,
}: {
  title: string
  items: ChangelogItem[]
}) {
  if (items.length === 0) return null

  return (
    <section className="space-y-2">
      <div className="flex items-baseline gap-2">
        <h3 className="text-[13px] font-semibold text-zinc-900 dark:text-zinc-100">{title}</h3>
        <span className="font-mono text-[11.5px] font-medium text-zinc-400 dark:text-zinc-500">
          {items.length}
        </span>
      </div>
      <ul className="space-y-1.5 pl-4 text-[12.5px] leading-[1.6] text-zinc-700 dark:text-zinc-300">
        {items.map((item, idx) => (
          <li key={`${item.version}-${idx}`} className="list-disc marker:text-zinc-400">
            <span>{renderInlineCode(item.text)}</span>
            {item.version && (
              <span className="ml-2 inline-block font-mono text-[11px] text-zinc-400 dark:text-zinc-500">
                v{item.version}
              </span>
            )}
          </li>
        ))}
      </ul>
    </section>
  )
}

export function UpdateChangelogBody({
  changelog,
  isEn,
}: {
  changelog: AggregatedChangelog
  isEn: boolean
}) {
  const hasCategorizedItems =
    changelog.features.length > 0 ||
    changelog.improvements.length > 0 ||
    changelog.fixes.length > 0

  if (hasCategorizedItems) {
    return (
      <>
        <ChangelogSection title={isEn ? "New Features" : "新功能"} items={changelog.features} />
        <ChangelogSection title={isEn ? "Improvements" : "改进"} items={changelog.improvements} />
        <ChangelogSection title={isEn ? "Bug Fixes" : "错误修复"} items={changelog.fixes} />
      </>
    )
  }

  if (changelog.rawFallback) {
    return (
      <pre className="whitespace-pre-wrap rounded-xl bg-zinc-50 p-3.5 font-sans text-[12px] leading-relaxed text-zinc-700 dark:bg-white/[0.04] dark:text-zinc-300">
        {changelog.rawFallback}
      </pre>
    )
  }

  return (
    <p className="text-[12.5px] text-zinc-500 dark:text-zinc-400">
      {isEn
        ? "A new version of AI4J Studio is available on GitHub Releases."
        : "GitHub Releases 已有新的 AI4J Studio 版本可供升级。"}
    </p>
  )
}

export function UpdateAvailableModal() {
  const { i18n } = useTranslation()
  const locale = i18n.language || "zh-CN"
  const isEn = locale.toLowerCase().startsWith("en")
  const isWindows = isWindowsPlatform()

  const {
    currentVersion,
    update,
    modalOpen,
    installing,
    progress,
    installError,
    installOutcome,
    setModalOpen,
    installAndRestart,
    openReleasePage,
  } = useAppUpdate()

  const changelog = useMemo(
    () =>
      aggregateReleaseNotes(update?.releases, {
        locale,
        fallbackReleaseNotes: update?.releaseNotes,
        latestVersion: update?.latestVersion,
      }),
    [locale, update?.latestVersion, update?.releaseNotes, update?.releases],
  )

  if (!update) return null

  const fromVersion = update.currentVersion || currentVersion

  const summaryLine = (() => {
    if (changelog.versionCount > 1 && changelog.oldestVersion && changelog.newestVersion) {
      return isEn
        ? `${changelog.versionCount} releases · v${changelog.oldestVersion} – v${changelog.newestVersion}`
        : `${changelog.versionCount} 个版本 · v${changelog.oldestVersion} – v${changelog.newestVersion}`
    }
    const publishedDate = update.publishedAt ? update.publishedAt.slice(0, 10) : null
    if (publishedDate) {
      return isEn
        ? `1 release · v${update.latestVersion} · ${publishedDate}`
        : `1 个版本 · v${update.latestVersion} · ${publishedDate}`
    }
    return isEn ? `1 release · v${update.latestVersion}` : `1 个版本 · v${update.latestVersion}`
  })()

  const primaryButtonLabel = (() => {
    if (installing) {
      if (progress?.stage === "verifying") {
        return isEn ? "Verifying..." : "正在校验..."
      }
      if (progress?.stage === "installing") {
        return isEn ? "Restarting..." : "正在启动安装..."
      }
      if (typeof progress?.percent === "number") {
        return isEn ? `Downloading ${progress.percent}%` : `下载中 ${progress.percent}%`
      }
      return isEn ? "Downloading..." : "正在下载..."
    }
    if (update.seamlessUpdaterReady || update.canAutoInstall) {
      if (update.seamlessUpdaterReady || isWindows) {
        return isEn ? "Restart to Update" : "立即更新并重启"
      }
      return isEn ? "Download & Update" : "下载并更新"
    }
    return isEn ? "Download Release" : "前往下载"
  })()

  return (
    <Dialog
      open={modalOpen}
      onOpenChange={(next) => {
        if (!next && installing && progress?.stage === "installing") return
        setModalOpen(next)
      }}
    >
      <DialogContent className="flex max-h-[84vh] max-w-[540px] flex-col gap-0 overflow-hidden p-0">
        <div className="border-b border-zinc-200/80 px-5 pt-4 pb-3.5 dark:border-white/[0.08]">
          <DialogHeader>
            <DialogTitle className="flex flex-wrap items-baseline gap-x-2.5 gap-y-1 pr-7 text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
              <span>
                {isEn ? `Update to v${update.latestVersion}` : `更新到 v${update.latestVersion}`}
              </span>
              <span className="text-[12px] font-normal text-zinc-400 dark:text-zinc-500">
                {isEn
                  ? `Changes since v${fromVersion}`
                  : `自 v${fromVersion} 以来的更新内容`}
              </span>
            </DialogTitle>
            <DialogDescription className="pt-0.5 text-[11.5px] text-zinc-500 dark:text-zinc-400">
              {summaryLine}
            </DialogDescription>
          </DialogHeader>
        </div>

        <div className="flex-1 space-y-5 overflow-y-auto px-5 py-4">
          <UpdateChangelogBody changelog={changelog} isEn={isEn} />
        </div>

        {(installing || installError || installOutcome) && (
          <div className="border-t border-zinc-200/70 bg-zinc-50/70 px-5 py-3 dark:border-white/[0.07] dark:bg-white/[0.02]">
            {installing && (
              <div className="space-y-1.5">
                <div className="flex items-center justify-between text-[11.5px] text-zinc-600 dark:text-zinc-300">
                  <span className="inline-flex items-center gap-1.5 font-medium">
                    {progress?.stage === "verifying" ? (
                      <ShieldCheck className="h-3.5 w-3.5 text-indigo-500" />
                    ) : (
                      <Loader2 className="h-3.5 w-3.5 animate-spin text-indigo-500" />
                    )}
                    <span>
                      {progress?.stage === "verifying"
                        ? isEn
                          ? "Verifying SHA-256 checksum..."
                          : "正在校验 SHA-256 完整性..."
                        : progress?.stage === "installing"
                          ? isEn
                            ? "Stopping local engine and launching installer..."
                            : "正在停止本地引擎并启动安装程序..."
                          : isEn
                            ? "Downloading update package..."
                            : "正在下载新版安装包..."}
                    </span>
                  </span>
                  {progress && progress.downloadedBytes > 0 && (
                    <span className="font-mono text-[11px] text-zinc-500 dark:text-zinc-400">
                      {progress.totalBytes
                        ? `${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}`
                        : formatBytes(progress.downloadedBytes)}
                    </span>
                  )}
                </div>
                <div className="h-1.5 w-full overflow-hidden rounded-full bg-zinc-200 dark:bg-white/[0.1]">
                  <div
                    className="h-full rounded-full bg-indigo-600 transition-all duration-150 dark:bg-indigo-500"
                    style={{ width: `${progress?.percent ?? 12}%` }}
                  />
                </div>
              </div>
            )}

            {installOutcome && !installing && (
              <div className="flex items-center gap-2 text-[12px] text-emerald-700 dark:text-emerald-300">
                <CheckCircle2 className="h-4 w-4 shrink-0" />
                <span>
                  {isEn
                    ? `Update package opened${installOutcome.verified ? " (SHA-256 verified)" : ""}. Follow the system installer to finish.`
                    : `安装包已打开${installOutcome.verified ? "（已通过 SHA-256 校验）" : ""}，请按系统提示完成替换。`}
                </span>
              </div>
            )}

            {installError && (
              <div className="flex items-start justify-between gap-3 text-[12px] text-rose-700 dark:text-rose-300">
                <div className="flex items-start gap-2">
                  <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
                  <span className="break-words">{installError}</span>
                </div>
                <button
                  type="button"
                  onClick={() => void openReleasePage()}
                  className="shrink-0 font-medium underline underline-offset-2 cursor-pointer"
                >
                  {isEn ? "Open Release" : "浏览器下载"}
                </button>
              </div>
            )}
          </div>
        )}

        <DialogFooter className="mt-0 flex items-center justify-between border-t border-zinc-200/80 px-5 py-3 dark:border-white/[0.08]">
          <button
            type="button"
            onClick={() => void openReleasePage()}
            className="inline-flex items-center gap-1 text-[12px] text-zinc-500 transition-colors hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200 cursor-pointer"
          >
            <ExternalLink className="h-3.5 w-3.5" />
            <span>{isEn ? "Release Notes" : "GitHub 发版页"}</span>
          </button>

          <div className="flex items-center gap-2">
            <button
              type="button"
              disabled={installing && progress?.stage === "installing"}
              onClick={() => setModalOpen(false)}
              className="inline-flex h-8 items-center rounded-lg px-3.5 text-[12.5px] font-medium text-zinc-600 transition-colors hover:bg-zinc-100 hover:text-zinc-900 disabled:opacity-50 dark:text-zinc-300 dark:hover:bg-white/[0.08] dark:hover:text-zinc-100 cursor-pointer"
            >
              {isEn ? "Later" : "稍后"}
            </button>
            <button
              type="button"
              disabled={installing}
              onClick={() => void installAndRestart()}
              className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-indigo-600 px-3.5 text-[12.5px] font-medium text-white shadow-xs transition-colors hover:bg-indigo-500 disabled:opacity-60 cursor-pointer"
            >
              {installing ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Download className="h-3.5 w-3.5" />
              )}
              <span>{primaryButtonLabel}</span>
            </button>
          </div>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
