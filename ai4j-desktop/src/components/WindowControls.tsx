import { Copy, Minus, Square, X } from "lucide-react"
import type React from "react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"

interface TauriInvokeGlobal {
  core?: {
    invoke?: <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T>
  }
}

function getTauriInvoke() {
  if (typeof window === "undefined") return undefined
  return (window as unknown as { __TAURI__?: TauriInvokeGlobal }).__TAURI__?.core?.invoke
}

export const COLLAPSED_SIDEBAR_WIDTH = 56
export const MAC_COLLAPSED_SIDEBAR_WIDTH = 80

export function isTauriDesktop(): boolean {
  return typeof getTauriInvoke() === "function"
}

export function isMacPlatform(): boolean {
  if (typeof navigator === "undefined") return false
  return /Mac|iPhone|iPad/i.test(navigator.platform || navigator.userAgent)
}

export function isMacTauriDesktop(): boolean {
  return isTauriDesktop() && isMacPlatform()
}

export function getCollapsedSidebarWidth(): number {
  return isMacTauriDesktop() ? MAC_COLLAPSED_SIDEBAR_WIDTH : COLLAPSED_SIDEBAR_WIDTH
}

/**
 * Initiates native frameless window dragging when the user presses down on empty titlebar space,
 * ignoring interactive children (buttons, inputs, links, dropdowns).
 */
export function handleTitlebarMouseDown(e: React.MouseEvent<HTMLElement>) {
  if (e.button !== 0 || !isTauriDesktop()) return
  const target = e.target as HTMLElement | null
  if (target?.closest("button, a, input, textarea, select, [role='button'], [data-no-drag='true']")) {
    return
  }
  const invoke = getTauriInvoke()
  if (!invoke) return
  if (e.detail === 2) {
    void invoke("window_toggle_maximize").catch(() => {})
  } else {
    void invoke("window_start_dragging").catch(() => {})
  }
}

export function WindowControls() {
  const { i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const [maximized, setMaximized] = useState(false)
  const visible = isTauriDesktop() && !isMacPlatform()

  useEffect(() => {
    if (!visible) return
    const invoke = getTauriInvoke()
    if (!invoke) return
    const sync = () => {
      void invoke<boolean>("window_is_maximized")
        .then((val) => setMaximized(Boolean(val)))
        .catch(() => {})
    }
    sync()
    window.addEventListener("resize", sync)
    return () => window.removeEventListener("resize", sync)
  }, [visible])

  if (!visible) return null

  const invoke = getTauriInvoke()
  return (
    <div
      data-no-drag="true"
      className="ml-1 flex h-full shrink-0 items-center border-l border-zinc-200/70 pl-1.5 dark:border-zinc-800/80"
    >
      <button
        type="button"
        onClick={() => void invoke?.("window_minimize").catch(() => {})}
        aria-label={isEn ? "Minimize" : "最小化"}
        className="flex h-7 w-8 items-center justify-center rounded-md text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
      >
        <Minus className="h-3.5 w-3.5" />
      </button>
      <button
        type="button"
        onClick={() =>
          void invoke?.<boolean>("window_toggle_maximize")
            .then((val) => setMaximized(Boolean(val)))
            .catch(() => {})
        }
        aria-label={maximized ? (isEn ? "Restore" : "还原") : isEn ? "Maximize" : "最大化"}
        className="flex h-7 w-8 items-center justify-center rounded-md text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
      >
        {maximized ? <Copy className="h-3 w-3" /> : <Square className="h-3 w-3" />}
      </button>
      <button
        type="button"
        onClick={() => void invoke?.("window_close").catch(() => {})}
        aria-label={isEn ? "Close to tray" : "关闭到托盘"}
        className="flex h-7 w-8 items-center justify-center rounded-md text-zinc-500 transition-colors hover:bg-rose-500 hover:text-white dark:text-zinc-400 dark:hover:bg-rose-600 dark:hover:text-white cursor-pointer"
      >
        <X className="h-3.5 w-3.5" />
      </button>
    </div>
  )
}
