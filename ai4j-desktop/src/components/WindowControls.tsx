import { Minus, Square, X } from "lucide-react"
import type React from "react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"

type TauriInvoke = <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T>
const getTauriInvoke = (): TauriInvoke | undefined =>
  typeof window === "undefined" ? undefined : (window as unknown as { __TAURI__?: { core?: { invoke?: TauriInvoke } } }).__TAURI__?.core?.invoke

export const COLLAPSED_SIDEBAR_WIDTH = 56
export const MAC_COLLAPSED_SIDEBAR_WIDTH = 80
export const WINDOW_CONTROLS_WIDTH = 138

export const isTauriDesktop = (): boolean => typeof getTauriInvoke() === "function"
export const isMacPlatform = (): boolean => typeof navigator !== "undefined" && /Mac|iPhone|iPad/i.test(navigator.platform || navigator.userAgent)
export const isMacTauriDesktop = (): boolean => isTauriDesktop() && isMacPlatform()
export const hasOverlayWindowControls = (): boolean => isTauriDesktop() && !isMacPlatform()
export const getCollapsedSidebarWidth = (): number => (isMacTauriDesktop() ? MAC_COLLAPSED_SIDEBAR_WIDTH : COLLAPSED_SIDEBAR_WIDTH)

export function handleTitlebarMouseDown(e: React.MouseEvent<HTMLElement>) {
  if (e.button !== 0 || !isTauriDesktop()) return
  const target = e.target as HTMLElement | null
  if (target?.closest("button, a, input, textarea, select, [role='button'], [data-no-drag='true']")) return
  const invoke = getTauriInvoke()
  if (invoke) void invoke(e.detail === 2 ? "window_toggle_maximize" : "window_start_dragging").catch(() => {})
}

function WindowRestoreIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 12 12" fill="none" stroke="currentColor" strokeWidth="1.15" aria-hidden="true" data-icon="window-restore" className={className}>
      <path d="M3.5 3.5V1.75h6.75V8.5H8.5" />
      <rect x="1.75" y="3.5" width="6.75" height="6.75" rx="0.5" />
    </svg>
  )
}

const WIN_BTN_CLS = "flex h-12 w-[46px] items-center justify-center rounded-none text-[var(--ai4j-text-muted)] transition-colors cursor-pointer"
const HOVER_SOFT = "hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

export function WindowControls({ placement = "shell", className }: { placement?: "shell" | "inline"; className?: string }) {
  const { i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const [maximized, setMaximized] = useState(false)
  const visible = hasOverlayWindowControls()

  useEffect(() => {
    const invoke = visible ? getTauriInvoke() : undefined
    if (!invoke) return
    const sync = () => void invoke<boolean>("window_is_maximized").then((v) => setMaximized(Boolean(v))).catch(() => {})
    sync()
    window.addEventListener("resize", sync)
    return () => window.removeEventListener("resize", sync)
  }, [visible])

  if (!visible) return null

  const invoke = getTauriInvoke()
  const buttons: ReadonlyArray<[string, string, () => void, string, React.ReactNode]> = [
    ["min", isEn ? "Minimize" : "最小化", () => void invoke?.("window_minimize").catch(() => {}), HOVER_SOFT, <Minus className="h-3.5 w-3.5" />],
    ["max", maximized ? (isEn ? "Restore" : "还原") : isEn ? "Maximize" : "最大化", () => void invoke?.<boolean>("window_toggle_maximize").then((v) => setMaximized(Boolean(v))).catch(() => {}), HOVER_SOFT, maximized ? <WindowRestoreIcon className="h-3 w-3" /> : <Square className="h-3 w-3" />],
    ["close", isEn ? "Close to tray" : "关闭到托盘", () => void invoke?.("window_close").catch(() => {}), "hover:bg-[#e81123] hover:text-white", <X className="h-3.5 w-3.5" />],
  ]

  return (
    <div data-no-drag="true" data-window-chrome="true" data-window-controls="true" data-window-controls-placement={placement}
      className={cn("flex h-12 shrink-0 select-none items-stretch", placement === "shell" ? "fixed top-0 right-0 z-[var(--ai4j-z-window-controls,140)] bg-[var(--ai4j-surface-0)]" : "ml-1 border-l border-[var(--ai4j-border-default)]", className)}>
      <span aria-hidden="true" className="my-auto h-4 w-px shrink-0 bg-[var(--ai4j-border-default)]" />
      {buttons.map(([key, label, onClick, hover, icon]) => (
        <button key={key} type="button" onClick={onClick} aria-label={label} className={cn(WIN_BTN_CLS, hover)}>{icon}</button>
      ))}
    </div>
  )
}
