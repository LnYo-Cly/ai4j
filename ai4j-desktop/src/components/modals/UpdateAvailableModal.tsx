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
import { wave3UiEn, wave3UiZh } from "@/i18n/locales/viewsWave3Ui"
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
          className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-primary)]"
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
        <h3 className="text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{title}</h3>
        <span className="font-mono text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
          {items.length}
        </span>
      </div>
      <ul className="space-y-1.5 pl-4 text-[12.5px] leading-[1.6] text-[var(--ai4j-text-secondary)]">
        {items.map((item, idx) => (
          <li key={`${item.version}-${idx}`} className="list-disc marker:text-[var(--ai4j-text-dim)]">
            <span>{renderInlineCode(item.text)}</span>
            {item.version && (
              <span className="ml-2 inline-block font-mono text-[11px] text-[var(--ai4j-text-dim)]">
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
  const dict = isEn ? wave3UiEn.updateModalWave3 : wave3UiZh.updateModalWave3
  const hasCategorizedItems =
    changelog.features.length > 0 ||
    changelog.improvements.length > 0 ||
    changelog.fixes.length > 0

  if (hasCategorizedItems) {
    return (
      <>
        <ChangelogSection title={dict.features} items={changelog.features} />
        <ChangelogSection title={dict.improvements} items={changelog.improvements} />
        <ChangelogSection title={dict.fixes} items={changelog.fixes} />
      </>
    )
  }

  if (changelog.rawFallback) {
    return (
      <pre className="whitespace-pre-wrap rounded-xl bg-[var(--ai4j-surface-1)] p-3.5 font-sans text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">
        {changelog.rawFallback}
      </pre>
    )
  }

  return (
    <p className="text-[12.5px] text-[var(--ai4j-text-muted)]">
      {dict.fallbackHint}
    </p>
  )
}

export function UpdateAvailableModal() {
  const { t, i18n } = useTranslation()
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
    cancelInstall,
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
      return t("updateModalWave3.multiSummary", {
        count: changelog.versionCount,
        oldest: changelog.oldestVersion,
        newest: changelog.newestVersion,
      })
    }
    const publishedDate = update.publishedAt ? update.publishedAt.slice(0, 10) : null
    if (publishedDate) {
      return t("updateModalWave3.singleDatedSummary", {
        version: update.latestVersion,
        date: publishedDate,
      })
    }
    return t("updateModalWave3.singleSummary", { version: update.latestVersion })
  })()

  const isInstallingHandoff = installing && progress?.stage === "installing"
  const canCancelDownload = installing && !isInstallingHandoff
  const isConnecting =
    installing &&
    progress?.stage !== "verifying" &&
    progress?.stage !== "installing" &&
    (!progress || progress.downloadedBytes <= 0)

  const primaryButtonLabel = (() => {
    if (installing) {
      if (progress?.stage === "verifying") return t("updateModalWave3.verifyingBtn")
      if (progress?.stage === "installing") return t("updateModalWave3.restartingBtn")
      if (typeof progress?.percent === "number") {
        return t("updateModalWave3.downloadingPctBtn", { pct: progress.percent })
      }
      return t("updateModalWave3.downloadingBtn")
    }
    if (installError && (update.seamlessUpdaterReady || update.canAutoInstall)) {
      return t("updateModalWave3.retryUpdateBtn")
    }
    if (update.seamlessUpdaterReady || update.canAutoInstall) {
      if (update.seamlessUpdaterReady || isWindows) {
        return t("updateModalWave3.restartUpdateBtn")
      }
      return t("updateModalWave3.downloadUpdateBtn")
    }
    return t("updateModalWave3.downloadReleaseBtn")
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
        <div className="border-b border-[var(--ai4j-border-subtle)] px-5 pt-4 pb-3.5">
          <DialogHeader>
            <DialogTitle className="flex flex-wrap items-baseline gap-x-2.5 gap-y-1 pr-7 text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
              <span>{t("updateModalWave3.title", { version: update.latestVersion })}</span>
              <span className="text-[12px] font-normal text-[var(--ai4j-text-dim)]">
                {t("updateModalWave3.changesSince", { version: fromVersion })}
              </span>
            </DialogTitle>
            <DialogDescription className="pt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">
              {summaryLine}
            </DialogDescription>
          </DialogHeader>
        </div>

        <div className="flex-1 space-y-5 overflow-y-auto px-5 py-4">
          <UpdateChangelogBody changelog={changelog} isEn={isEn} />
        </div>

        {(installing || installError || installOutcome) && (
          <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-5 py-3">
            {installing && (
              <div className="space-y-1.5">
                <div className="flex items-center justify-between text-[11.5px] text-[var(--ai4j-text-secondary)]">
                  <span className="inline-flex items-center gap-1.5 font-medium">
                    {progress?.stage === "verifying" ? (
                      <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                    ) : (
                      <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" />
                    )}
                    <span>
                      {progress?.stage === "verifying"
                        ? t("updateModalWave3.verifyingStatus")
                        : progress?.stage === "installing"
                          ? t("updateModalWave3.installingStatus")
                          : isConnecting
                            ? t("updateModalWave3.connectingStatus")
                            : t("updateModalWave3.downloadingStatus")}
                    </span>
                  </span>
                  {progress && progress.downloadedBytes > 0 ? (
                    <span className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                      {progress.totalBytes
                        ? `${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}`
                        : formatBytes(progress.downloadedBytes)}
                    </span>
                  ) : (
                    isConnecting && (
                      <button
                        type="button"
                        onClick={() => void openReleasePage()}
                        className="shrink-0 text-[11px] font-medium text-[var(--ai4j-text-muted)] underline underline-offset-2 transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        {t("updateModalWave3.openReleaseFallback")}
                      </button>
                    )
                  )}
                </div>
                <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]">
                  <div
                    className={
                      isConnecting
                        ? "h-full w-1/3 animate-pulse rounded-full bg-[var(--ai4j-accent)]/75"
                        : "h-full rounded-full bg-[var(--ai4j-accent)] transition-all duration-150"
                    }
                    style={isConnecting ? undefined : { width: `${progress?.percent ?? 12}%` }}
                  />
                </div>
              </div>
            )}

            {installOutcome && !installing && (
              <div className="flex items-center gap-2 text-[12px] text-emerald-700 dark:text-emerald-300">
                <CheckCircle2 className="h-4 w-4 shrink-0" />
                <span>
                  {installOutcome.verified
                    ? t("updateModalWave3.openedVerified")
                    : t("updateModalWave3.openedUnverified")}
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
                  {t("updateModalWave3.openReleaseFallback")}
                </button>
              </div>
            )}
          </div>
        )}

        <DialogFooter className="mt-0 flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] px-5 py-3">
          <button
            type="button"
            onClick={() => void openReleasePage()}
            className="inline-flex items-center gap-1 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <ExternalLink className="h-3.5 w-3.5" />
            <span>{t("updateModalWave3.releaseNotesLink")}</span>
          </button>

          <div className="flex items-center gap-2">
            {canCancelDownload ? (
              <button
                type="button"
                data-testid="update-cancel-download-btn"
                onClick={() => void cancelInstall()}
                className="inline-flex h-8 items-center rounded-lg border border-[var(--ai4j-border-default)] px-3.5 text-[12.5px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:border-rose-400/50 hover:bg-rose-500/10 hover:text-rose-600 dark:hover:text-rose-300 cursor-pointer"
              >
                {t("updateModalWave3.cancelDownloadBtn")}
              </button>
            ) : (
              <button
                type="button"
                data-testid="update-later-btn"
                disabled={isInstallingHandoff}
                onClick={() => setModalOpen(false)}
                className="inline-flex h-8 items-center rounded-lg px-3.5 text-[12.5px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-50 cursor-pointer"
              >
                {t("updateModalWave3.laterBtn")}
              </button>
            )}
            <button
              type="button"
              data-testid="update-primary-btn"
              disabled={installing}
              onClick={() => void installAndRestart()}
              className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3.5 text-[12.5px] font-medium text-[var(--ai4j-accent-fg)] shadow-xs transition-opacity hover:opacity-90 disabled:opacity-60 cursor-pointer"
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
