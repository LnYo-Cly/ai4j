import { useCallback, useEffect, useRef } from "react"
import {
  DEFAULT_GUI_ZOOM,
  clampZoomPercent,
  stepZoomPercent,
} from "@/lib/themeEngine"

interface TauriInvokeGlobal {
  __TAURI__?: {
    core?: {
      invoke?: <T>(cmd: string, args?: Record<string, unknown>) => Promise<T>
    }
  }
}

function getTauriInvoke() {
  if (typeof window === "undefined") return null
  const fn = (window as unknown as TauriInvokeGlobal).__TAURI__?.core?.invoke
  return typeof fn === "function" ? fn : null
}

/**
 * Applies whole-UI zoom natively via Tauri v2 `window_set_zoom` when running inside
 * the desktop shell, falling back to CSS `documentElement.style.zoom` in browser mode.
 */
export async function applyAppZoom(zoomPercent: number): Promise<number> {
  const clamped = clampZoomPercent(zoomPercent)
  if (typeof window === "undefined") return clamped
  const invoke = getTauriInvoke()
  if (invoke) {
    try {
      await invoke<number>("window_set_zoom", { factor: clamped / 100 })
      if (typeof document !== "undefined") {
        document.documentElement.style.zoom = ""
      }
      return clamped
    } catch {
      // Fall through to CSS zoom if native command is unavailable in dev shell
    }
  }
  if (typeof document !== "undefined") {
    document.documentElement.style.zoom = clamped === DEFAULT_GUI_ZOOM ? "" : `${clamped}%`
  }
  return clamped
}

export interface UseAppZoomOptions {
  zoom: number
  onZoomChange: (nextZoom: number, options?: { notify?: boolean }) => void
  onToast?: (message: string) => void
}

/**
 * Synchronizes WebView zoom with `appearance.gui.zoom` and handles global
 * `Ctrl/Cmd + +/-/0` shortcuts across Windows, macOS, and Linux.
 */
export function useAppZoom({ zoom, onZoomChange, onToast }: UseAppZoomOptions) {
  const clampedZoom = clampZoomPercent(zoom)
  const zoomRef = useRef(clampedZoom)
  zoomRef.current = clampedZoom

  const onZoomChangeRef = useRef(onZoomChange)
  onZoomChangeRef.current = onZoomChange
  const onToastRef = useRef(onToast)
  onToastRef.current = onToast

  useEffect(() => {
    void applyAppZoom(clampedZoom)
  }, [clampedZoom])

  const commitZoom = useCallback((nextZoom: number, notify = true) => {
    const clamped = clampZoomPercent(nextZoom)
    zoomRef.current = clamped
    void applyAppZoom(clamped)
    onZoomChangeRef.current(clamped, { notify })
    if (notify) {
      onToastRef.current?.(`界面缩放 ${clamped}%`)
    }
  }, [])

  useEffect(() => {
    if (typeof window === "undefined") return
    const onKeyDown = (e: KeyboardEvent) => {
      if (!(e.ctrlKey || e.metaKey) || e.altKey) return
      const isZoomIn =
        e.key === "+" ||
        e.key === "=" ||
        e.code === "Equal" ||
        e.code === "NumpadAdd"
      const isZoomOut =
        e.key === "-" ||
        e.key === "_" ||
        e.code === "Minus" ||
        e.code === "NumpadSubtract"
      const isZoomReset =
        e.key === "0" ||
        e.code === "Digit0" ||
        e.code === "Numpad0"

      if (!isZoomIn && !isZoomOut && !isZoomReset) return
      e.preventDefault()

      if (isZoomReset) {
        commitZoom(DEFAULT_GUI_ZOOM, true)
      } else if (isZoomIn) {
        commitZoom(stepZoomPercent(zoomRef.current, 1), true)
      } else {
        commitZoom(stepZoomPercent(zoomRef.current, -1), true)
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [commitZoom])
}
