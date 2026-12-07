import {
  AlertCircle,
  ArrowUp,
  CheckCircle2,
  ExternalLink,
  FolderOpen,
  Info,
  Loader2,
  RefreshCw,
  RotateCcw,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  consumeTrayUpdateCheck,
  requestTrayUpdateCheck,
  useAppUpdate,
} from "@/hooks/useAppUpdate"
import { openExternalUrl } from "@/lib/externalLinks"
import { aggregateReleaseNotes, type UpdateCheckResult } from "@/lib/updateNotes"
import { cn } from "@/lib/utils"

export type { UpdateCheckResult }

interface TauriGlobal {
  core?: {
    invoke?: <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T>
  }
  event?: {
    listen?: (
      event: string,
      handler: (payload: unknown) => void,
    ) => Promise<() => void>
  }
}

function getTauriGlobal(): TauriGlobal | undefined {
  if (typeof window === "undefined") return undefined
  return (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__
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
      if (disposed) {
        fn()
      } else {
        unlisten = fn
      }
    })
    return () => {
      disposed = true
      if (unlisten) unlisten()
    }
  }, [onTrigger])
}

interface AboutUpdatesPanelProps {
  autoCheckToken?: number
  onToast?: (message: string) => void
}

export function AboutUpdatesPanel({
  autoCheckToken = 0,
  onToast,
}: AboutUpdatesPanelProps) {
  const { i18n } = useTranslation()
  const locale = i18n.language || "zh-CN"
  const isEn = locale.toLowerCase().startsWith("en")
  const [restarting, setRestarting] = useState(false)

  const {
    currentVersion,
    checking,
    installing,
    progress,
    update: updateResult,
    error: updateError,
    isDesktopApp,
    pendingTrayCheckToken,
    checkNow,
    openModal,
  } = useAppUpdate()

  const tauriInvoke = getTauriGlobal()?.core?.invoke

  const handleCheckUpdate = useCallback(
    async (openModalIfUpdate = false) => {
      const res = await checkNow({ silent: false, openModalIfUpdate })
      if (res && !res.hasUpdate) {
        onToast?.(
          isEn
            ? `AI4J Studio v${res.currentVersion} is up to date`
            : `AI4J Studio v${res.currentVersion} 已是最新版本`,
        )
      }
    },
    [checkNow, isEn, onToast],
  )

  useEffect(() => {
    if (pendingTrayCheckToken > 0) {
      if (consumeTrayUpdateCheck()) {
        void handleCheckUpdate(true)
      }
      return
    }
    if (autoCheckToken > 0) {
      void handleCheckUpdate(true)
    }
  }, [pendingTrayCheckToken, autoCheckToken, handleCheckUpdate])

  const changelog = useMemo(
    () =>
      aggregateReleaseNotes(updateResult?.releases, {
        locale,
        fallbackReleaseNotes: updateResult?.releaseNotes,
        latestVersion: updateResult?.latestVersion,
      }),
    [locale, updateResult?.latestVersion, updateResult?.releaseNotes, updateResult?.releases],
  )

  const handleOpenUrl = async (url: string) => {
    await openExternalUrl(url)
  }

  const handleOpenLogs = async () => {
    if (typeof tauriInvoke !== "function") return
    try {
      const dir = await tauriInvoke<string>("open_logs_dir")
      onToast?.(isEn ? `Opened logs: ${dir}` : `已打开日志目录：${dir}`)
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    }
  }

  const handleRestartEngine = async () => {
    if (typeof tauriInvoke !== "function") return
    setRestarting(true)
    try {
      await tauriInvoke("restart_daemon")
      onToast?.(isEn ? "Local service restarted" : "本地服务已重启")
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setRestarting(false)
    }
  }

  const displayVersion = updateResult?.currentVersion || currentVersion

  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-white/[0.07] dark:bg-[#161619]">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-[16px] font-semibold text-zinc-900 dark:text-zinc-100">
                AI4J Studio
              </h2>
              <span className="rounded-full bg-zinc-100 px-2 py-0.5 font-mono text-[11px] font-medium text-zinc-600 dark:bg-white/[0.08] dark:text-zinc-300">
                v{displayVersion}
              </span>
            </div>
            <p className="mt-1 text-[12px] text-zinc-500 dark:text-zinc-400">
              {isEn
                ? "AI4J Desktop Agent & Engineering Studio. Checks for new versions automatically in the background."
                : "AI4J 桌面端智能体与研发工作空间，支持后台自动检测新版本并一键升级。"}
            </p>
          </div>

          <button
            type="button"
            disabled={checking}
            onClick={() => void handleCheckUpdate(false)}
            className="inline-flex h-9 items-center gap-2 rounded-xl bg-zinc-900 px-4 text-[12.5px] font-medium text-white shadow-xs transition-colors hover:bg-zinc-800 disabled:opacity-50 dark:bg-zinc-100 dark:text-zinc-900 dark:hover:bg-white cursor-pointer"
          >
            <RefreshCw className={cn("h-3.5 w-3.5", checking && "animate-spin")} />
            <span>
              {checking
                ? isEn
                  ? "Checking..."
                  : "正在检查更新..."
                : isEn
                  ? "Check for Updates"
                  : "检查更新"}
            </span>
          </button>
        </div>

        {updateError && (
          <div className="mt-4 flex items-center justify-between gap-3 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-[12px] text-rose-700 dark:border-rose-500/30 dark:bg-rose-500/10 dark:text-rose-300">
            <div className="flex items-center gap-2">
              <AlertCircle className="h-4 w-4 shrink-0" />
              <span>{updateError}</span>
            </div>
            <button
              type="button"
              onClick={() => void handleOpenUrl("https://github.com/LnYo-Cly/ai4j/releases")}
              className="shrink-0 font-medium underline cursor-pointer"
            >
              Releases
            </button>
          </div>
        )}

        {updateResult && !updateError && (
          <div
            className={cn(
              "mt-4 rounded-xl border px-4 py-3 text-[12.5px]",
              updateResult.hasUpdate
                ? "border-indigo-200 bg-indigo-50/70 text-indigo-950 dark:border-indigo-500/30 dark:bg-indigo-500/10 dark:text-indigo-100"
                : "border-emerald-200 bg-emerald-50/60 text-emerald-900 dark:border-emerald-500/25 dark:bg-emerald-500/10 dark:text-emerald-200",
            )}
          >
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="space-y-0.5">
                <div className="flex items-center gap-2 font-medium">
                  {updateResult.hasUpdate ? (
                    <ArrowUp className="h-4 w-4 text-indigo-600 dark:text-indigo-400" />
                  ) : (
                    <CheckCircle2 className="h-4 w-4 text-emerald-600 dark:text-emerald-400" />
                  )}
                  <span>
                    {updateResult.hasUpdate
                      ? isEn
                        ? `New version available: v${updateResult.latestVersion}`
                        : `发现新版本：v${updateResult.latestVersion}`
                      : isEn
                        ? `You are on the latest version (v${updateResult.currentVersion}).`
                        : `当前已是最新版本（v${updateResult.currentVersion}）。`}
                  </span>
                </div>
                {updateResult.hasUpdate && changelog.versionCount > 0 && (
                  <p className="pl-6 text-[11.5px] text-indigo-700/80 dark:text-indigo-300/80">
                    {isEn
                      ? `${changelog.versionCount} release(s) · ${changelog.features.length} features, ${changelog.improvements.length} improvements, ${changelog.fixes.length} fixes`
                      : `包含 ${changelog.versionCount} 个版本更新 · ${changelog.features.length} 项新功能、${changelog.improvements.length} 项改进、${changelog.fixes.length} 项修复`}
                  </p>
                )}
              </div>
              {updateResult.hasUpdate && (
                <button
                  type="button"
                  onClick={openModal}
                  className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-indigo-600 px-3 text-[12px] font-medium text-white shadow-xs transition-colors hover:bg-indigo-500 cursor-pointer"
                >
                  {installing ? (
                    <Loader2 className="h-3.5 w-3.5 animate-spin" />
                  ) : (
                    <ArrowUp className="h-3.5 w-3.5" />
                  )}
                  <span>
                    {installing
                      ? typeof progress?.percent === "number"
                        ? isEn
                          ? `Downloading ${progress.percent}%`
                          : `下载中 ${progress.percent}%`
                        : isEn
                          ? "Updating..."
                          : "更新中..."
                      : isEn
                        ? "View & Update"
                        : "查看更新并升级"}
                  </span>
                </button>
              )}
            </div>
          </div>
        )}
      </div>

      <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-white/[0.07] dark:bg-[#161619]">
        <div className="text-[13px] font-semibold text-zinc-800 dark:text-zinc-100">
          {isEn ? "System Tray & Maintenance" : "系统托盘与维护"}
        </div>
        <p className="mt-1 text-[12px] leading-relaxed text-zinc-500 dark:text-zinc-400">
          {isEn
            ? "Closing the window keeps AI4J Studio in the system tray. Right-click the tray icon to open, check for updates, or quit."
            : "关闭窗口时 AI4J Studio 会最小化到系统托盘；左键托盘图标可快速唤出，右键可打开、检查更新或退出。"}
        </p>

        <div className="mt-3.5 flex flex-wrap items-center gap-2">
          {isDesktopApp && (
            <>
              <button
                type="button"
                onClick={() => void handleOpenLogs()}
                className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-zinc-200 bg-white px-3 text-[12px] font-medium text-zinc-700 hover:bg-zinc-50 dark:border-white/[0.1] dark:bg-[#1b1b20] dark:text-zinc-200 dark:hover:bg-white/[0.06] cursor-pointer"
              >
                <FolderOpen className="h-3.5 w-3.5" />
                <span>{isEn ? "Open Logs Folder" : "打开日志目录"}</span>
              </button>
              <button
                type="button"
                disabled={restarting}
                onClick={() => void handleRestartEngine()}
                className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-zinc-200 bg-white px-3 text-[12px] font-medium text-zinc-700 hover:bg-zinc-50 disabled:opacity-50 dark:border-white/[0.1] dark:bg-[#1b1b20] dark:text-zinc-200 dark:hover:bg-white/[0.06] cursor-pointer"
              >
                <RotateCcw className={cn("h-3.5 w-3.5", restarting && "animate-spin")} />
                <span>{isEn ? "Restart Local Service" : "重启本地服务"}</span>
              </button>
            </>
          )}
          <button
            type="button"
            onClick={() => void handleOpenUrl("https://github.com/LnYo-Cly/ai4j/releases")}
            className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-zinc-200 bg-white px-3 text-[12px] font-medium text-zinc-700 hover:bg-zinc-50 dark:border-white/[0.1] dark:bg-[#1b1b20] dark:text-zinc-200 dark:hover:bg-white/[0.06] cursor-pointer"
          >
            <ExternalLink className="h-3.5 w-3.5" />
            <span>{isEn ? "Release Notes" : "查看发版记录"}</span>
          </button>
        </div>
      </div>

      <div className="flex items-center gap-2 px-1 text-[11.5px] text-zinc-400">
        <Info className="h-3.5 w-3.5 shrink-0" />
        <span>
          {isEn
            ? "Apache-2.0 Open Source · github.com/LnYo-Cly/ai4j"
            : "Apache-2.0 开源协议 · github.com/LnYo-Cly/ai4j"}
        </span>
      </div>
    </div>
  )
}
