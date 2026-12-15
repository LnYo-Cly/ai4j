import { AlertCircle, CheckCircle2, Download, ExternalLink, Loader2, ShieldCheck } from "lucide-react"
import { Fragment, useMemo } from "react"
import { useTranslation } from "react-i18next"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { useAppUpdate } from "@/hooks/useAppUpdate"
import { wave3UiEn, wave3UiZh } from "@/i18n/locales/viewsAdeUi"
import { type AggregatedChangelog, aggregateReleaseNotes, type ChangelogItem, formatBytes, type UpdateProgressEvent } from "@/lib/updateNotes"

const isWindowsPlatform = () => typeof navigator !== "undefined" && /Win/i.test(navigator.platform || navigator.userAgent)

function renderInlineCode(text: string) {
  return text.split(/(`[^`]+`)/g).map((part, idx) =>
    part.startsWith("`") && part.endsWith("`") && part.length > 2
      ? <code key={idx} className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-primary)]">{part.slice(1, -1)}</code>
      : <Fragment key={idx}>{part}</Fragment>,
  )
}

function ChangelogSection({ title, items }: { title: string; items: ChangelogItem[] }) {
  if (items.length === 0) return null
  return (
    <section className="space-y-2">
      <div className="flex items-baseline gap-2">
        <h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{title}</h3>
        <span className="font-mono text-[12px] font-medium text-[var(--ai4j-text-dim)]">{items.length}</span>
      </div>
      <ul className="space-y-1.5 pl-4 text-[12px] leading-[1.6] text-[var(--ai4j-text-secondary)]">
        {items.map((item, idx) => (
          <li key={`${item.version}-${idx}`} className="list-disc marker:text-[var(--ai4j-text-dim)]">
            <span>{renderInlineCode(item.text)}</span>
            {item.version && <span className="ml-2 inline-block font-mono text-[12px] text-[var(--ai4j-text-dim)]">v{item.version}</span>}
          </li>
        ))}
      </ul>
    </section>
  )
}

export function UpdateChangelogBody({ changelog, isEn }: { changelog: AggregatedChangelog; isEn: boolean }) {
  const dict = isEn ? wave3UiEn.updateModalWave3 : wave3UiZh.updateModalWave3
  if (changelog.features.length || changelog.improvements.length || changelog.fixes.length) {
    return (
      <>
        <ChangelogSection title={dict.features} items={changelog.features} />
        <ChangelogSection title={dict.improvements} items={changelog.improvements} />
        <ChangelogSection title={dict.fixes} items={changelog.fixes} />
      </>
    )
  }
  if (changelog.rawFallback) {
    return <pre className="whitespace-pre-wrap rounded-xl bg-[var(--ai4j-surface-1)] p-3.5 font-sans text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">{changelog.rawFallback}</pre>
  }
  return <p className="text-[12px] text-[var(--ai4j-text-muted)]">{dict.fallbackHint}</p>
}

const FOOT_BTN = "inline-flex h-8 items-center rounded-lg px-3.5 text-[12px] font-medium transition-colors cursor-pointer"

export function resolveUpdateProgressPercent(progress: UpdateProgressEvent | null, isConnecting: boolean): number | null {
  const stage = progress?.stage
  if (stage === "verifying" || stage === "installing") return 100
  if (isConnecting) return 0
  if (typeof progress?.percent === "number" && Number.isFinite(progress.percent)) {
    return Math.max(0, Math.min(100, progress.percent))
  }
  return null
}

export function UpdateProgressBar({ progress, isConnecting }: { progress: UpdateProgressEvent | null; isConnecting: boolean }) {
  const progressPercent = resolveUpdateProgressPercent(progress, isConnecting)
  return (
    <div
      role="progressbar"
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={progressPercent ?? undefined}
      className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]"
    >
      {progressPercent === null ? (
        <div
          data-testid="update-progress-fill"
          data-indeterminate="true"
          className="ai4j-progress-indeterminate h-full w-1/4 rounded-full bg-[var(--ai4j-accent)]/80"
        />
      ) : (
        <div
          data-testid="update-progress-fill"
          className="h-full rounded-full bg-[var(--ai4j-accent)] transition-[width] duration-150"
          style={{ width: `${progressPercent}%` }}
        />
      )}
    </div>
  )
}

export function UpdateAvailableModal() {
  const { t, i18n } = useTranslation()
  const locale = i18n.language || "zh-CN"
  const { currentVersion, update, modalOpen, installing, progress, installError, installOutcome, setModalOpen, installAndRestart, cancelInstall, openReleasePage } = useAppUpdate()
  const changelog = useMemo(
    () => aggregateReleaseNotes(update?.releases, { locale, fallbackReleaseNotes: update?.releaseNotes, latestVersion: update?.latestVersion }),
    [locale, update?.latestVersion, update?.releaseNotes, update?.releases],
  )
  if (!update) return null

  const publishedDate = update.publishedAt?.slice(0, 10)
  const summaryLine = changelog.versionCount > 1 && changelog.oldestVersion && changelog.newestVersion
    ? t("updateModalWave3.multiSummary", { count: changelog.versionCount, oldest: changelog.oldestVersion, newest: changelog.newestVersion })
    : publishedDate ? t("updateModalWave3.singleDatedSummary", { version: update.latestVersion, date: publishedDate }) : t("updateModalWave3.singleSummary", { version: update.latestVersion })

  const stage = progress?.stage
  const isInstallingHandoff = installing && stage === "installing"
  const isConnecting = installing && stage !== "verifying" && stage !== "extracting" && stage !== "installing" && (!progress || progress.downloadedBytes <= 0)
  const autoReady = Boolean(update.seamlessUpdaterReady || update.canAutoInstall)
  const primaryLabel = installing
    ? stage === "verifying" ? t("updateModalWave3.verifyingBtn")
      : stage === "extracting" ? (typeof progress?.percent === "number" ? t("updateModalWave3.extractingPctBtn", { pct: progress.percent }) : t("updateModalWave3.extractingBtn"))
      : stage === "installing" ? t("updateModalWave3.restartingBtn")
      : typeof progress?.percent === "number" ? t("updateModalWave3.downloadingPctBtn", { pct: progress.percent }) : t("updateModalWave3.downloadingBtn")
    : installError && autoReady ? t("updateModalWave3.retryUpdateBtn") : autoReady ? t(update.seamlessUpdaterReady || isWindowsPlatform() ? "updateModalWave3.restartUpdateBtn" : "updateModalWave3.downloadUpdateBtn") : t("updateModalWave3.downloadReleaseBtn")
  const statusText = stage === "verifying" ? t("updateModalWave3.verifyingStatus")
    : stage === "extracting" ? t("updateModalWave3.extractingStatus")
    : stage === "installing" ? t("updateModalWave3.installingStatus")
    : isConnecting ? t("updateModalWave3.connectingStatus") : t("updateModalWave3.downloadingStatus")

  return (
    <Dialog open={modalOpen} onOpenChange={(next) => { if (next || !isInstallingHandoff) setModalOpen(next) }}>
      <DialogContent className="flex max-h-[84vh] max-w-[540px] flex-col gap-0 overflow-hidden p-0">
        <div className="border-b border-[var(--ai4j-border-subtle)] px-5 pt-4 pb-3.5">
          <DialogHeader>
            <DialogTitle className="flex flex-wrap items-baseline gap-x-2.5 gap-y-1 pr-7 text-[16px] font-semibold text-[var(--ai4j-text-primary)]">
              <span>{t("updateModalWave3.title", { version: update.latestVersion })}</span>
              <span className="text-[12px] font-normal text-[var(--ai4j-text-dim)]">{t("updateModalWave3.changesSince", { version: update.currentVersion || currentVersion })}</span>
            </DialogTitle>
            <DialogDescription className="pt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{summaryLine}</DialogDescription>
          </DialogHeader>
        </div>

        <div className="flex-1 space-y-5 overflow-y-auto px-5 py-4"><UpdateChangelogBody changelog={changelog} isEn={locale.toLowerCase().startsWith("en")} /></div>

        {(installing || installError || installOutcome) && (
          <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-5 py-3">
            {installing && (
              <div className="space-y-1.5">
                <div className="flex items-center justify-between text-[12px] text-[var(--ai4j-text-secondary)]">
                  <span className="inline-flex items-center gap-1.5 font-medium">
                    {stage === "verifying" ? <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /> : <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" />}<span>{statusText}</span>
                  </span>
                  {stage === "extracting" && typeof progress?.percent === "number" ? (
                    <span className="font-mono text-[12px] text-[var(--ai4j-text-muted)]">{progress.percent}%</span>
                  ) : progress && progress.downloadedBytes > 0 ? (
                    <span className="font-mono text-[12px] text-[var(--ai4j-text-muted)]">{progress.totalBytes ? `${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}` : formatBytes(progress.downloadedBytes)}</span>
                  ) : isConnecting && (
                    <button type="button" onClick={() => void openReleasePage()} className="shrink-0 text-[12px] font-medium text-[var(--ai4j-text-muted)] underline underline-offset-2 transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer">{t("updateModalWave3.openReleaseFallback")}</button>
                  )}
                </div>
                <UpdateProgressBar progress={progress} isConnecting={isConnecting} />
              </div>
            )}
            {installOutcome && !installing && (
              <div className="flex items-center gap-2 text-[12px] text-emerald-700 dark:text-emerald-300"><CheckCircle2 className="h-4 w-4 shrink-0" /><span>{t(installOutcome.verified ? "updateModalWave3.openedVerified" : "updateModalWave3.openedUnverified")}</span></div>
            )}
            {installError && (
              <div className="flex items-start justify-between gap-3 text-[12px] text-rose-700 dark:text-rose-300">
                <div className="flex items-start gap-2"><AlertCircle className="mt-0.5 h-4 w-4 shrink-0" /><span className="break-words">{installError}</span></div>
                <button type="button" onClick={() => void openReleasePage()} className="shrink-0 font-medium underline underline-offset-2 cursor-pointer">{t("updateModalWave3.openReleaseFallback")}</button>
              </div>
            )}
          </div>
        )}

        <DialogFooter className="mt-0 flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] px-5 py-3">
          <button type="button" onClick={() => void openReleasePage()} className="inline-flex items-center gap-1 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer">
            <ExternalLink className="h-3.5 w-3.5" /><span>{t("updateModalWave3.releaseNotesLink")}</span>
          </button>
          <div className="flex items-center gap-2">
            {installing && !isInstallingHandoff ? (
              <button type="button" data-testid="update-cancel-download-btn" onClick={() => void cancelInstall()} className={`${FOOT_BTN} border border-[var(--ai4j-border-default)] text-[var(--ai4j-text-secondary)] hover:border-rose-400/50 hover:bg-rose-500/10 hover:text-rose-600 dark:hover:text-rose-300`}>{t("updateModalWave3.cancelDownloadBtn")}</button>
            ) : (
              <button type="button" data-testid="update-later-btn" disabled={isInstallingHandoff} onClick={() => setModalOpen(false)} className={`${FOOT_BTN} text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-50`}>{t("updateModalWave3.laterBtn")}</button>
            )}
            <button type="button" data-testid="update-primary-btn" disabled={installing} onClick={() => void installAndRestart()} className={`${FOOT_BTN} gap-1.5 bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] shadow-xs transition-opacity hover:opacity-90 disabled:opacity-60`}>
              {installing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Download className="h-3.5 w-3.5" />}<span>{primaryLabel}</span>
            </button>
          </div>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
