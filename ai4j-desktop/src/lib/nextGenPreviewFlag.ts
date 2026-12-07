import { useEffect, useState } from "react"

export const NEXTGEN_PREVIEW_STORAGE_KEY = "ai4j:ui:nextgen-preview:v1"
export const NEXTGEN_PREVIEW_EVENT = "ai4j:nextgen-preview-changed"

const listeners = new Set<(enabled: boolean) => void>()

export function readNextGenPreviewEnabled(): boolean {
  if (typeof window === "undefined") return false
  try {
    return window.localStorage.getItem(NEXTGEN_PREVIEW_STORAGE_KEY) === "1"
  } catch {
    return false
  }
}

export function setNextGenPreviewEnabled(next: boolean): void {
  if (typeof window !== "undefined") {
    try {
      window.localStorage.setItem(NEXTGEN_PREVIEW_STORAGE_KEY, next ? "1" : "0")
    } catch {
      // ignore storage errors in restricted environments
    }
    try {
      window.dispatchEvent(new CustomEvent<boolean>(NEXTGEN_PREVIEW_EVENT, { detail: next }))
    } catch {
      // ignore CustomEvent errors in non-DOM runtimes
    }
  }
  for (const listener of listeners) {
    listener(next)
  }
}

export function subscribeNextGenPreview(listener: (enabled: boolean) => void): () => void {
  listeners.add(listener)
  if (typeof window === "undefined") {
    return () => {
      listeners.delete(listener)
    }
  }
  const onCustom = (event: Event) => {
    const detail = (event as CustomEvent<boolean>).detail
    listener(typeof detail === "boolean" ? detail : readNextGenPreviewEnabled())
  }
  const onStorage = (event: StorageEvent) => {
    if (event.key === NEXTGEN_PREVIEW_STORAGE_KEY) {
      listener(event.newValue === "1")
    }
  }
  window.addEventListener(NEXTGEN_PREVIEW_EVENT, onCustom)
  window.addEventListener("storage", onStorage)
  return () => {
    listeners.delete(listener)
    window.removeEventListener(NEXTGEN_PREVIEW_EVENT, onCustom)
    window.removeEventListener("storage", onStorage)
  }
}

export function useNextGenPreviewEnabled(): boolean {
  const [enabled, setEnabled] = useState<boolean>(() => readNextGenPreviewEnabled())

  useEffect(() => {
    setEnabled(readNextGenPreviewEnabled())
    return subscribeNextGenPreview(setEnabled)
  }, [])

  return enabled
}
