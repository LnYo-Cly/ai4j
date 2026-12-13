export const MAX_ACTIVE_SANDBOX_IFRAMES = 3

export type SandboxFrameLifecycle = "active" | "hibernated"

export interface SandboxFrameEntry {
  key: string
  pluginId: string
  title: string
  state: SandboxFrameLifecycle
  lastUsedAt: number
  seq: number
}

export interface SandboxLruSnapshot {
  maxActive: number
  activeKeys: string[]
  hibernatedKeys: string[]
  entries: Readonly<Record<string, SandboxFrameEntry>>
}

export interface SandboxLruTouchResult {
  state: "active"
  evicted: string[]
}

export class SandboxIframeLruManager {
  readonly maxActive: number
  private entries = new Map<string, SandboxFrameEntry>()
  private listeners = new Set<() => void>()
  private seq = 0
  private snapshotCache: SandboxLruSnapshot | null = null

  constructor(maxActive = MAX_ACTIVE_SANDBOX_IFRAMES) {
    this.maxActive = Math.max(1, Math.floor(maxActive))
  }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  private emit() {
    this.snapshotCache = null
    for (const fn of this.listeners) {
      try {
        fn()
      } catch {
        // isolate subscriber errors
      }
    }
  }

  touch(key: string, meta?: { pluginId?: string; title?: string }): SandboxLruTouchResult {
    const now = Date.now()
    const nextSeq = ++this.seq
    const existing = this.entries.get(key)
    const entry: SandboxFrameEntry = {
      key,
      pluginId: meta?.pluginId ?? existing?.pluginId ?? key,
      title: meta?.title ?? existing?.title ?? key,
      state: "active",
      lastUsedAt: now,
      seq: nextSeq,
    }
    this.entries.set(key, entry)

    const active = Array.from(this.entries.values())
      .filter((item) => item.state === "active")
      .sort((a, b) => a.seq - b.seq)

    const evicted: string[] = []
    while (active.length > this.maxActive) {
      const oldest = active.shift()
      if (!oldest || oldest.key === key) continue
      this.entries.set(oldest.key, { ...oldest, state: "hibernated" })
      evicted.push(oldest.key)
    }

    this.emit()
    return { state: "active", evicted }
  }

  wake(key: string, meta?: { pluginId?: string; title?: string }): SandboxLruTouchResult {
    return this.touch(key, meta)
  }

  hibernate(key: string): boolean {
    const existing = this.entries.get(key)
    if (!existing || existing.state === "hibernated") return false
    this.entries.set(key, { ...existing, state: "hibernated" })
    this.emit()
    return true
  }

  remove(key: string): boolean {
    if (!this.entries.delete(key)) return false
    this.emit()
    return true
  }

  removeByPlugin(pluginId: string): number {
    let removed = 0
    for (const [key, entry] of Array.from(this.entries.entries())) {
      if (entry.pluginId === pluginId) {
        this.entries.delete(key)
        removed += 1
      }
    }
    if (removed > 0) this.emit()
    return removed
  }

  getStatus(key: string): SandboxFrameLifecycle | "unregistered" {
    return this.entries.get(key)?.state ?? "unregistered"
  }

  isActive(key: string): boolean {
    return this.entries.get(key)?.state === "active"
  }

  isHibernated(key: string): boolean {
    return this.entries.get(key)?.state === "hibernated"
  }

  getActiveKeys(): string[] {
    return Array.from(this.entries.values())
      .filter((item) => item.state === "active")
      .sort((a, b) => a.seq - b.seq)
      .map((item) => item.key)
  }

  getHibernatedKeys(): string[] {
    return Array.from(this.entries.values())
      .filter((item) => item.state === "hibernated")
      .sort((a, b) => b.seq - a.seq)
      .map((item) => item.key)
  }

  getSnapshot = (): SandboxLruSnapshot => {
    if (this.snapshotCache) return this.snapshotCache
    const entriesObj: Record<string, SandboxFrameEntry> = {}
    for (const [k, v] of this.entries) entriesObj[k] = v
    this.snapshotCache = {
      maxActive: this.maxActive,
      activeKeys: this.getActiveKeys(),
      hibernatedKeys: this.getHibernatedKeys(),
      entries: entriesObj,
    }
    return this.snapshotCache
  }

  reset(): void {
    this.entries.clear()
    this.seq = 0
    this.emit()
  }
}

export function createSandboxIframeLru(maxActive = MAX_ACTIVE_SANDBOX_IFRAMES): SandboxIframeLruManager {
  return new SandboxIframeLruManager(maxActive)
}

export const sandboxIframeLru = createSandboxIframeLru(MAX_ACTIVE_SANDBOX_IFRAMES)
