import { useEffect } from "react"
import type { QuitImpactSummary } from "@/api/hostLifecycleClient"
import { getTauriEventListen } from "@/lib/tauriDragDrop"

export function useTrayRequestQuitListener(onRequestQuit: (payload?: Partial<QuitImpactSummary> | null) => void) {
  useEffect(() => {
    const listen = getTauriEventListen()
    if (typeof listen !== "function") return
    let unlisten: (() => void) | null = null
    let disposed = false
    void Promise.resolve(
      listen<Partial<QuitImpactSummary> | null>("studio://request-quit", (evt) => {
        if (disposed) return
        const payload = evt && typeof evt === "object" && "payload" in evt ? evt.payload : null
        onRequestQuit(payload && typeof payload === "object" ? payload : null)
      }),
    ).then((fn) => {
      if (typeof fn !== "function") return
      if (disposed) fn()
      else unlisten = fn
    }).catch(() => {})
    return () => {
      disposed = true
      unlisten?.()
    }
  }, [onRequestQuit])
}
