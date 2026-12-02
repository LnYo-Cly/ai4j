import {
  AlertCircle,
  CheckCircle2,
  Cpu,
  Download,
  ExternalLink,
  FolderOpen,
  Info,
  RefreshCw,
  RotateCcw,
  Sparkles,
} from "lucide-react"
import { useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"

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
  return (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__
}

export interface UpdateCheckResult {
  currentVersion: string
  latestVersion: string
  hasUpdate: boolean
  releaseName: string
  releaseNotes: string
  releaseUrl: string
  downloadUrl: string
  publishedAt?: string | null
  source: string
}

interface DaemonRuntimeInfo {
  url?: string
  port?: number
  running?: boolean
  ready?: boolean
  bundledJre?: boolean
  javaMajorVersion?: number | null
}

interface HealthSnapshot {
  javaVersion?: string
  virtualThreads?: boolean
}

export function useTrayCheckUpdateListener(onTrigger: () => void) {
  useEffect(() => {
    const listen = getTauriGlobal()?.event?.listen
    if (typeof listen !== "function") return
    let unlisten: (() => void) | null = null
    let disposed = false
    void listen("studio://check-update", () => {
      if (!disposed) onTrigger()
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
  const isEn = i18n.language?.startsWith("en")
  const [daemonInfo, setDaemonInfo] = useState<DaemonRuntimeInfo | null>(null)
  const [health, setHealth] = useState<HealthSnapshot | null>(null)
  const [checking, setChecking] = useState(false)
  const [restarting, setRestarting] = useState(false)
  const [updateResult, setUpdateResult] = useState<UpdateCheckResult | null>(null)
  const [updateError, setUpdateError] = useState<string | null>(null)

  const tauriInvoke = getTauriGlobal()?.core?.invoke
  const isDesktopApp = typeof tauriInvoke === "function"

  const refreshRuntimeInfo = useCallback(async () => {
    let resolvedUrl = ""
    if (typeof tauriInvoke === "function") {
      try {
        const info = await tauriInvoke<DaemonRuntimeInfo>("get_daemon_info")
        setDaemonInfo(info)
        if (info?.url) resolvedUrl = info.url.replace(/\/+$/, "")
      } catch {
        // Ignore in non-Tauri mode
      }
    }
    try {
      const healthUrl = resolvedUrl ? `${resolvedUrl}/health` : "/api/health"
      const resp = await fetch(healthUrl)
      if (resp.ok) {
        const data = (await resp.json()) as HealthSnapshot
        setHealth(data)
      }
    } catch {
      // Best-effort runtime telemetry
    }
  }, [tauriInvoke])

  useEffect(() => {
    void refreshRuntimeInfo()
  }, [refreshRuntimeInfo])

  const handleCheckUpdate = useCallback(async () => {
    setChecking(true)
    setUpdateError(null)
    try {
      if (typeof tauriInvoke === "function") {
        const res = await tauriInvoke<UpdateCheckResult>("check_app_update")
        setUpdateResult(res)
        if (!res.hasUpdate) {
          onToast?.(
            isEn
              ? `AI4J Studio v${res.currentVersion} is up to date`
              : `AI4J Studio v${res.currentVersion} 已是最新版本`,
          )
        }
      } else {
        setUpdateResult({
          currentVersion: "0.1.0",
          latestVersion: "0.1.0",
          hasUpdate: false,
          releaseName: "AI4J Studio",
          releaseNotes: "",
          releaseUrl: "https://github.com/LnYo-Cly/ai4j/releases",
          downloadUrl: "https://github.com/LnYo-Cly/ai4j/releases",
          source: "web-preview",
        })
      }
    } catch (err) {
      setUpdateError(err instanceof Error ? err.message : String(err))
    } finally {
      setChecking(false)
    }
  }, [isEn, onToast, tauriInvoke])

  useEffect(() => {
    if (autoCheckToken > 0) {
      void handleCheckUpdate()
    }
  }, [autoCheckToken, handleCheckUpdate])

  const handleOpenUrl = async (url: string) => {
    if (typeof tauriInvoke === "function") {
      try {
        await tauriInvoke("open_external_url", { url })
        return
      } catch {
        // Fallback to window.open
      }
    }
    window.open(url, "_blank", "noopener,noreferrer")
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
      await refreshRuntimeInfo()
      onToast?.(isEn ? "Local engine restarted" : "本地引擎已重启")
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setRestarting(false)
    }
  }

  const currentVersion = updateResult?.currentVersion ?? "0.1.0"
  const javaLabel = health?.javaVersion
    ? `JDK ${health.javaVersion}`
    : daemonInfo?.javaMajorVersion
      ? `JDK ${daemonInfo.javaMajorVersion}`
      : "JDK 25 LTS"

  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-white/[0.07] dark:bg-[#161619]">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-[16px] font-semibold text-zinc-900 dark:text-zinc-100">
                AI4J Studio
              </h2>
              <span className="rounded-full bg-indigo-50 px-2.5 py-0.5 font-mono text-[11px] font-semibold text-indigo-600 dark:bg-indigo-500/15 dark:text-indigo-300">
                v{currentVersion}
              </span>
            </div>
            <p className="mt-1 text-[12px] text-zinc-500 dark:text-zinc-400">
              {isEn
                ? "Zero-dependency Java AI Agent Desktop Workbench powered by JDK 25 LTS & Leyden AOT."
                : "免配置 Java AI Agent 桌面工作台，内置 JDK 25 LTS 瘦身运行时与 Leyden AOT 极速启动。"}
            </p>
            <div className="mt-3 flex flex-wrap items-center gap-2">
              <span className="inline-flex items-center gap-1 rounded-md bg-zinc-100 px-2 py-0.5 font-mono text-[11px] text-zinc-700 dark:bg-white/[0.06] dark:text-zinc-300">
                <Cpu className="h-3 w-3 text-indigo-500" />
                {javaLabel}
              </span>
              {health?.virtualThreads && (
                <span className="inline-flex items-center gap-1 rounded-md bg-emerald-50 px-2 py-0.5 font-mono text-[11px] text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300">
                  <Sparkles className="h-3 w-3" />
                  Virtual Threads
                </span>
              )}
              {daemonInfo?.bundledJre && (
                <span className="rounded-md bg-zinc-100 px-2 py-0.5 font-mono text-[11px] text-zinc-600 dark:bg-white/[0.06] dark:text-zinc-400">
                  {isEn ? "Bundled JRE" : "内置免装 JRE"}
                </span>
              )}
            </div>
          </div>

          <button
            type="button"
            disabled={checking}
            onClick={() => void handleCheckUpdate()}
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
              <div className="flex items-center gap-2 font-medium">
                {updateResult.hasUpdate ? (
                  <Download className="h-4 w-4 text-indigo-600 dark:text-indigo-400" />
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
              {updateResult.hasUpdate && (
                <button
                  type="button"
                  onClick={() => void handleOpenUrl(updateResult.downloadUrl)}
                  className="inline-flex h-7 items-center gap-1.5 rounded-lg bg-indigo-600 px-3 text-[11.5px] font-medium text-white hover:bg-indigo-500 cursor-pointer"
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>{isEn ? "Download Installer" : "下载新版安装器"}</span>
                </button>
              )}
            </div>
            {updateResult.hasUpdate && updateResult.releaseNotes && (
              <pre className="mt-2 max-h-36 overflow-y-auto whitespace-pre-wrap rounded-lg bg-white/70 p-2.5 font-sans text-[11.5px] text-zinc-700 dark:bg-black/25 dark:text-zinc-300">
                {updateResult.releaseNotes.slice(0, 800)}
              </pre>
            )}
          </div>
        )}
      </div>

      <div className="rounded-2xl border border-zinc-200/80 bg-white p-5 dark:border-white/[0.07] dark:bg-[#161619]">
        <div className="text-[13px] font-semibold text-zinc-800 dark:text-zinc-100">
          {isEn ? "Desktop Shell & System Tray" : "桌面端与系统托盘"}
        </div>
        <p className="mt-1 text-[12px] leading-relaxed text-zinc-500 dark:text-zinc-400">
          {isEn
            ? "Closing the main window minimizes AI4J Studio to the system tray so the local JDK 25 engine and background tasks stay warm. Right-click the tray icon to check for updates, restart the engine, or quit."
            : "点击窗口右上角关闭按钮时，AI4J Studio 会自动最小化到系统托盘并保持本地 JDK 25 引擎运行；左键托盘图标可秒速唤出，右键可检查更新、重启引擎或彻底退出。"}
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
                <span>{isEn ? "Restart Local Engine" : "重启本地引擎"}</span>
              </button>
            </>
          )}
          <button
            type="button"
            onClick={() => void handleOpenUrl("https://github.com/LnYo-Cly/ai4j/releases")}
            className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-zinc-200 bg-white px-3 text-[12px] font-medium text-zinc-700 hover:bg-zinc-50 dark:border-white/[0.1] dark:bg-[#1b1b20] dark:text-zinc-200 dark:hover:bg-white/[0.06] cursor-pointer"
          >
            <ExternalLink className="h-3.5 w-3.5" />
            <span>{isEn ? "GitHub Releases" : "查看全部发版记录"}</span>
          </button>
        </div>
      </div>

      <div className="flex items-center gap-2 px-1 text-[11.5px] text-zinc-400">
        <Info className="h-3.5 w-3.5 shrink-0" />
        <span>
          {isEn
            ? "Apache-2.0 Open Source · Repository: github.com/LnYo-Cly/ai4j"
            : "Apache-2.0 开源协议 · 源码仓库：github.com/LnYo-Cly/ai4j"}
        </span>
      </div>
    </div>
  )
}
