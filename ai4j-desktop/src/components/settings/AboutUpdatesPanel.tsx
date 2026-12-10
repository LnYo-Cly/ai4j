import { AlertCircle, ArrowUp, CheckCircle2, ExternalLink, FolderOpen, Info, Loader2, RefreshCw, RotateCcw } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { consumeTrayUpdateCheck, requestTrayUpdateCheck, useAppUpdate } from "@/hooks/useAppUpdate"
import { openExternalUrl } from "@/lib/externalLinks"
import { aggregateReleaseNotes, type UpdateCheckResult } from "@/lib/updateNotes"
import { cn } from "@/lib/utils"

export type { UpdateCheckResult }

interface TauriGlobal {
  core?: { invoke?: <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T> }
  event?: { listen?: (event: string, handler: (payload: unknown) => void) => Promise<() => void> }
}

function getTauriGlobal(): TauriGlobal | undefined {
  return typeof window === "undefined" ? undefined : (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__
}

export function useTrayCheckUpdateListener(onTrigger: () => void) {
  useEffect(() => {
    const listen = getTauriGlobal()?.event?.listen
    if (typeof listen !== "function") return
    let unlisten: (() => void) | null = null
    let disposed = false
    void listen("studio://check-update", () => {
      if (!disposed) {
        requestTrayUpdateCheck()
        onTrigger()
      }
    }).then((fn) => {
      if (disposed) fn()
      else unlisten = fn
    })
    return () => {
      disposed = true
      unlisten?.()
    }
  }, [onTrigger])
}

interface AboutUpdatesPanelProps {
  autoCheckToken?: number
  onToast?: (message: string) => void
}

const RELEASES_URL = "https://github.com/LnYo-Cly/ai4j/releases"
const CARD_CLS = "rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-5"
const BTN_CLS = "inline-flex h-8 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 text-[12px] font-medium text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-50 cursor-pointer"

export function AboutUpdatesPanel({ autoCheckToken = 0, onToast }: AboutUpdatesPanelProps) {
  const { i18n } = useTranslation()
  const locale = i18n.language || "zh-CN"
  const isEn = locale.toLowerCase().startsWith("en")
  const L = (en: string, zh: string) => (isEn ? en : zh)
  const [restarting, setRestarting] = useState(false)
  const { currentVersion, checking, installing, progress, update: updateResult, error: updateError, isDesktopApp, pendingTrayCheckToken, checkNow, openModal } = useAppUpdate()
  const tauriInvoke = getTauriGlobal()?.core?.invoke

  const handleCheckUpdate = useCallback(async (openModalIfUpdate = false) => {
    const res = await checkNow({ silent: false, openModalIfUpdate })
    if (res && !res.hasUpdate) {
      onToast?.(L(`AI4J Studio v${res.currentVersion} is up to date`, `AI4J Studio v${res.currentVersion} 已是最新版本`))
    }
  }, [checkNow, isEn, onToast])

  useEffect(() => {
    if (pendingTrayCheckToken > 0) {
      if (consumeTrayUpdateCheck()) void handleCheckUpdate(true)
      return
    }
    if (autoCheckToken > 0) void handleCheckUpdate(true)
  }, [pendingTrayCheckToken, autoCheckToken, handleCheckUpdate])

  const changelog = useMemo(
    () => aggregateReleaseNotes(updateResult?.releases, { locale, fallbackReleaseNotes: updateResult?.releaseNotes, latestVersion: updateResult?.latestVersion }),
    [locale, updateResult?.latestVersion, updateResult?.releaseNotes, updateResult?.releases],
  )

  const runTauri = async (cmd: string, onOk: (val: unknown) => void, withRestartFlag = false) => {
    if (typeof tauriInvoke !== "function") return
    if (withRestartFlag) setRestarting(true)
    try {
      onOk(await tauriInvoke(cmd))
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      if (withRestartFlag) setRestarting(false)
    }
  }

  const displayVersion = updateResult?.currentVersion || currentVersion

  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <div className={CARD_CLS}>
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-[16px] font-semibold text-[var(--ai4j-text-primary)]">AI4J Studio</h2>
              <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[11px] font-medium text-[var(--ai4j-text-secondary)]">v{displayVersion}</span>
            </div>
            <p className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">
              {L("AI4J Desktop Agent & Engineering Studio. Checks for new versions automatically in the background.", "AI4J 桌面端智能体与研发工作空间，支持后台自动检测新版本并一键升级。")}
            </p>
          </div>
          <button type="button" disabled={checking} onClick={() => void handleCheckUpdate(false)} className="inline-flex h-9 items-center gap-2 rounded-xl bg-[var(--ai4j-accent)] px-4 text-[12.5px] font-medium text-[var(--ai4j-accent-fg)] shadow-xs disabled:opacity-50 cursor-pointer">
            <RefreshCw className={cn("h-3.5 w-3.5", checking && "animate-spin")} />
            <span>{checking ? L("Checking...", "正在检查更新...") : L("Check for Updates", "检查更新")}</span>
          </button>
        </div>

        {updateError && (
          <div className="mt-4 flex items-center justify-between gap-3 rounded-xl border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-3.5 py-2.5 text-[12px] text-[var(--ai4j-danger)]">
            <div className="flex items-center gap-2">
              <AlertCircle className="h-4 w-4 shrink-0" />
              <span>{updateError}</span>
            </div>
            <button type="button" onClick={() => void openExternalUrl(RELEASES_URL)} className="shrink-0 font-medium underline cursor-pointer">Releases</button>
          </div>
        )}

        {updateResult && !updateError && (
          <div className={cn("mt-4 rounded-xl border px-4 py-3 text-[12.5px]", updateResult.hasUpdate ? "border-[var(--ai4j-accent)]/30 bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)]" : "border-emerald-500/25 bg-emerald-500/10 text-emerald-700 dark:text-emerald-200")}>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="space-y-0.5">
                <div className="flex items-center gap-2 font-medium">
                  {updateResult.hasUpdate ? <ArrowUp className="h-4 w-4 text-[var(--ai4j-accent)]" /> : <CheckCircle2 className="h-4 w-4 text-emerald-600 dark:text-emerald-400" />}
                  <span>{updateResult.hasUpdate ? L(`New version available: v${updateResult.latestVersion}`, `发现新版本：v${updateResult.latestVersion}`) : L(`You are on the latest version (v${updateResult.currentVersion}).`, `当前已是最新版本（v${updateResult.currentVersion}）。`)}</span>
                </div>
                {updateResult.hasUpdate && changelog.versionCount > 0 && (
                  <p className="pl-6 text-[11.5px] text-[var(--ai4j-text-muted)]">
                    {L(`${changelog.versionCount} release(s) · ${changelog.features.length} features, ${changelog.improvements.length} improvements, ${changelog.fixes.length} fixes`, `包含 ${changelog.versionCount} 个版本更新 · ${changelog.features.length} 项新功能、${changelog.improvements.length} 项改进、${changelog.fixes.length} 项修复`)}
                  </p>
                )}
              </div>
              {updateResult.hasUpdate && (
                <button type="button" onClick={openModal} className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 text-[12px] font-medium text-[var(--ai4j-accent-fg)] shadow-xs cursor-pointer">
                  {installing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <ArrowUp className="h-3.5 w-3.5" />}
                  <span>
                    {installing
                      ? typeof progress?.percent === "number"
                        ? L(`Downloading ${progress.percent}%`, `下载中 ${progress.percent}%`)
                        : L("Updating...", "更新中...")
                      : L("View & Update", "查看更新并升级")}
                  </span>
                </button>
              )}
            </div>
          </div>
        )}
      </div>

      <div className={CARD_CLS}>
        <div className="text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{L("System Tray & Maintenance", "系统托盘与维护")}</div>
        <p className="mt-1 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
          {L("Closing the window keeps AI4J Studio in the system tray. Right-click the tray icon to open, check for updates, or quit.", "关闭窗口时 AI4J Studio 会最小化到系统托盘；左键托盘图标可快速唤出，右键可打开、检查更新或退出。")}
        </p>
        <div className="mt-3.5 flex flex-wrap items-center gap-2">
          {isDesktopApp && (
            <>
              <button type="button" onClick={() => void runTauri("open_logs_dir", (dir) => onToast?.(L(`Opened logs: ${String(dir)}`, `已打开日志目录：${String(dir)}`)))} className={BTN_CLS}>
                <FolderOpen className="h-3.5 w-3.5" />
                <span>{L("Open Logs Folder", "打开日志目录")}</span>
              </button>
              <button type="button" disabled={restarting} onClick={() => void runTauri("restart_daemon", () => onToast?.(L("Local service restarted", "本地服务已重启")), true)} className={BTN_CLS}>
                <RotateCcw className={cn("h-3.5 w-3.5", restarting && "animate-spin")} />
                <span>{L("Restart Local Service", "重启本地服务")}</span>
              </button>
            </>
          )}
          <button type="button" onClick={() => void openExternalUrl(RELEASES_URL)} className={BTN_CLS}>
            <ExternalLink className="h-3.5 w-3.5" />
            <span>{L("Release Notes", "查看发版记录")}</span>
          </button>
        </div>
      </div>

      <div className="flex items-center gap-2 px-1 text-[11.5px] text-[var(--ai4j-text-dim)]">
        <Info className="h-3.5 w-3.5 shrink-0" />
        <span>{L("Apache-2.0 Open Source · github.com/LnYo-Cly/ai4j", "Apache-2.0 开源协议 · github.com/LnYo-Cly/ai4j")}</span>
      </div>
    </div>
  )
}
