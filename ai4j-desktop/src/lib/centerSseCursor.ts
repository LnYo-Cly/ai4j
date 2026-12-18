import type { StorageLike } from "@/lib/centerProfiles"

export const CENTER_SSE_CURSOR_STORAGE_KEY = "ai4j:center:sseCursor:v1"

export type CenterSseCursorMap = Record<string, number>

function resolveStore(storage?: StorageLike | null): StorageLike | null {
  if (storage !== undefined) return storage
  if (typeof window === "undefined") return null
  try { return window.localStorage } catch { return null }
}

export function loadCenterSseCursors(storage?: StorageLike | null): CenterSseCursorMap {
  const store = resolveStore(storage)
  if (!store) return {}
  try {
    const parsed = JSON.parse(store.getItem(CENTER_SSE_CURSOR_STORAGE_KEY) || "{}") as Record<string, unknown>
    const out: CenterSseCursorMap = {}
    for (const [key, value] of Object.entries(parsed || {})) {
      if (typeof value === "number" && Number.isFinite(value) && value >= 0) out[key] = Math.floor(value)
    }
    return out
  } catch {
    return {}
  }
}

export function saveCenterSseCursor(
  centerProfileId: string, seq: number, storage?: StorageLike | null,
): void {
  const id = (centerProfileId || "").trim()
  if (!id || !Number.isFinite(seq) || seq < 0) return
  const store = resolveStore(storage)
  if (!store) return
  try {
    const current = loadCenterSseCursors(store)
    if ((current[id] ?? -1) >= seq) return
    current[id] = Math.floor(seq)
    store.setItem(CENTER_SSE_CURSOR_STORAGE_KEY, JSON.stringify(current))
  } catch { /* ignore */ }
}

export function getCenterSseCursor(centerProfileId: string, storage?: StorageLike | null): number {
  const id = (centerProfileId || "").trim()
  if (!id) return 0
  return loadCenterSseCursors(storage)[id] ?? 0
}
