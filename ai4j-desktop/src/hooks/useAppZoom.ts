import { useEffect } from "react"
import { getTauriInvoke, useLatestRef, useWindowListener } from "@/hooks/hookUtils"
import { DEFAULT_GUI_ZOOM, clampZoomPercent, stepZoomPercent } from "@/lib/themeEngine"

export async function applyAppZoom(zoomPercent: number): Promise<number> {
  const clamped = clampZoomPercent(zoomPercent)
  if (typeof window === "undefined") return clamped
  const invoke = getTauriInvoke()
  if (invoke) {
    try {
      await invoke<number>("window_set_zoom", { factor: clamped / 100 })
      if (typeof document !== "undefined") document.documentElement.style.zoom = ""
      return clamped
    } catch { /* fall through to CSS zoom */ }
  }
  if (typeof document !== "undefined") document.documentElement.style.zoom = clamped === DEFAULT_GUI_ZOOM ? "" : `${clamped}%`
  return clamped
}

export interface UseAppZoomOptions {
  zoom: number, onZoomChange: (nextZoom: number, options?: { notify?: boolean }) => void, onToast?: (message: string) => void
}

const ZOOM_IN = new Set(["+", "=", "Equal", "NumpadAdd"])
const ZOOM_OUT = new Set(["-", "_", "Minus", "NumpadSubtract"])
const ZOOM_RESET = new Set(["0", "Digit0", "Numpad0"])

export function useAppZoom({ zoom, onZoomChange, onToast }: UseAppZoomOptions) {
  const clampedZoom = clampZoomPercent(zoom)
  const stateRef = useLatestRef({ zoom: clampedZoom, onZoomChange, onToast })
  useEffect(() => { void applyAppZoom(clampedZoom) }, [clampedZoom])

  useWindowListener("keydown", (e) => {
    if (!(e.ctrlKey || e.metaKey) || e.altKey) return
    const isReset = ZOOM_RESET.has(e.key) || ZOOM_RESET.has(e.code)
    const isIn = ZOOM_IN.has(e.key) || ZOOM_IN.has(e.code)
    const isOut = ZOOM_OUT.has(e.key) || ZOOM_OUT.has(e.code)
    if (!isReset && !isIn && !isOut) return
    e.preventDefault()
    const next = clampZoomPercent(isReset ? DEFAULT_GUI_ZOOM : stepZoomPercent(stateRef.current.zoom, isIn ? 1 : -1))
    stateRef.current.zoom = next
    void applyAppZoom(next)
    stateRef.current.onZoomChange(next, { notify: true })
    stateRef.current.onToast?.(`界面缩放 ${next}%`)
  })
}
