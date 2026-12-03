import { Minus, Square, X } from "lucide-react"
import type React from "react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"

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
export const WINDOW_CONTROLS_WIDTH = 138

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

export function hasOverlayWindowControls(): boolean {
  return isTauriDesktop() && !isMacPlatform()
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

/** Crisp native Windows-style overlapping squares icon for Restore state */
function WindowRestoreIcon({ className }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 12 12"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.15"
      aria-hidden="true"
      data-icon="window-restore"
      className={className}
    >
      <path d="M3.5 3.5V1.75h6.75V8.5H8.5" />
      <rect x="1.75" y="3.5" width="6.75" height="6.75" rx="0.5" />
    </svg>
  )
}

export function WindowControls({
  placement = "shell",
  className,
}: {
  placement?: "shell" | "inline"
  className?: string
}) {
  const { i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const [maximized, setMaximized] = useState(false)
  const visible = hasOverlayWindowControls()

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
      data-window-chrome="true"
      data-window-controls="true"
      data-window-controls-placement={placement}
      className={cn(
        "flex h-12 shrink-0 select-none items-stretch",
        placement === "shell"
          ? "fixed top-0 right-0 z-[var(--ai4j-z-window-controls,140)] bg-[var(--ai4j-surface-0)]"
          : "ml-1 border-l border-[var(--ai4j-border-default)]",
        className,
      )}
    >
      <span
        aria-hidden="true"
        className="my-auto h-4 w-px shrink-0 bg-[var(--ai4j-border-default)]"
      />
      <button
        type="button"
        onClick={() => void invoke?.("window_minimize").catch(() => {})}
        aria-label={isEn ? "Minimize" : "最小化"}
        className="flex h-12 w-[46px] items-center justify-center rounded-none text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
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
        className="flex h-12 w-[46px] items-center justify-center rounded-none text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
      >
        {maximized ? <WindowRestoreIcon className="h-3 w-3" /> : <Square className="h-3 w-3" />}
      </button>
      <button
        type="button"
        onClick={() => void invoke?.("window_close").catch(() => {})}
        aria-label={isEn ? "Close to tray" : "关闭到托盘"}
        className="flex h-12 w-[46px] items-center justify-center rounded-none text-[var(--ai4j-text-muted)] transition-colors hover:bg-[#e81123] hover:text-white cursor-pointer"
      >
        <X className="h-3.5 w-3.5" />
      </button>
    </div>
  )
}
