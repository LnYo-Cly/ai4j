import type { StorageLike } from "./centerProfiles"
import { normalizeWorkspacePath } from "./centerIsolation"

export const WORKBENCH_DRAFTS_STORAGE_KEY = "ai4j:workbench:drafts:v1"
export const WORKBENCH_SCROLL_STORAGE_KEY = "ai4j:workbench:scroll:v1"

const MAX_PERSISTED_SCOPES = 80
const MAX_DRAFT_CHARS = 120_000

export interface PersistedDraftEntry {
  text: string
  updatedAtMs: number
}

export interface PersistedScrollState {
  scrollTop: number
  pinnedAtBottom: boolean
  scrollHeight?: number
  updatedAtMs: number
}

function safeStorage(kind: "local" | "session"): StorageLike | null {
  if (typeof window === "undefined") return null
  try {
    return kind === "session" ? window.sessionStorage : window.localStorage
  } catch {
    return null
  }
}

export function buildWorkbenchScopeKey(workspacePath?: string | null, sessionId?: string | null): string {
  const ws = normalizeWorkspacePath(workspacePath) || "__default__"
  const sid = (sessionId || "").trim() || "__draft__"
  return `${ws}::${sid}`
}

function buildWorkspacePrefix(workspacePath?: string | null): string {
  const ws = normalizeWorkspacePath(workspacePath) || "__default__"
  return `${ws}::`
}

function pruneMapByRecency<T extends { updatedAtMs: number }>(map: Map<string, T>, maxEntries: number): void {
  if (map.size <= maxEntries) return
  const ordered = Array.from(map.entries()).sort((a, b) => b[1].updatedAtMs - a[1].updatedAtMs)
  map.clear()
  for (const [k, v] of ordered.slice(0, maxEntries)) {
    map.set(k, v)
  }
}

export interface PersistenceStorageLike extends StorageLike {
  removeItem?: (key: string) => void
}

export class WorkbenchPersistenceStore {
  private readonly drafts = new Map<string, PersistedDraftEntry>()
  private readonly scrolls = new Map<string, PersistedScrollState>()
  private readonly primaryStorage: PersistenceStorageLike | null
  private readonly fallbackStorage: PersistenceStorageLike | null

  constructor(primaryStorage?: PersistenceStorageLike | null, fallbackStorage?: PersistenceStorageLike | null) {
    this.primaryStorage = primaryStorage !== undefined ? primaryStorage : safeStorage("local")
    this.fallbackStorage = fallbackStorage !== undefined ? fallbackStorage : safeStorage("session")
    this.hydrate()
  }

  private readJsonRecord(key: string): Record<string, unknown> {
    for (const store of [this.primaryStorage, this.fallbackStorage]) {
      if (!store) continue
      try {
        const raw = store.getItem(key)
        if (!raw) continue
        const parsed = JSON.parse(raw) as unknown
        if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
          return parsed as Record<string, unknown>
        }
      } catch {
        // Ignore corrupted or inaccessible storage
      }
    }
    return {}
  }

  private writeJsonRecord(key: string, payload: Record<string, unknown>, mirrorToFallback = false): void {
    const serialized = JSON.stringify(payload)
    const targets = mirrorToFallback ? [this.primaryStorage, this.fallbackStorage] : [this.primaryStorage]
    for (const store of targets) {
      if (!store) continue
      try {
        if (Object.keys(payload).length === 0) {
          if (store.removeItem) store.removeItem(key)
          else store.setItem(key, "{}")
        } else {
          store.setItem(key, serialized)
        }
      } catch {
        // Ignore quota / privacy mode errors
      }
    }
  }

  hydrate(): void {
    this.drafts.clear()
    this.scrolls.clear()

    const rawDrafts = this.readJsonRecord(WORKBENCH_DRAFTS_STORAGE_KEY)
    for (const [scopeKey, val] of Object.entries(rawDrafts)) {
      if (!scopeKey || !val || typeof val !== "object") continue
      const rec = val as Record<string, unknown>
      if (typeof rec.text === "string" && rec.text.length > 0) {
        this.drafts.set(scopeKey, {
          text: rec.text.slice(0, MAX_DRAFT_CHARS),
          updatedAtMs: typeof rec.updatedAtMs === "number" && Number.isFinite(rec.updatedAtMs) ? rec.updatedAtMs : 0,
        })
      }
    }

    const rawScrolls = this.readJsonRecord(WORKBENCH_SCROLL_STORAGE_KEY)
    for (const [scopeKey, val] of Object.entries(rawScrolls)) {
      if (!scopeKey || !val || typeof val !== "object") continue
      const rec = val as Record<string, unknown>
      const scrollTop = typeof rec.scrollTop === "number" && Number.isFinite(rec.scrollTop) ? Math.max(0, Math.round(rec.scrollTop)) : null
      if (scrollTop === null) continue
      this.scrolls.set(scopeKey, {
        scrollTop,
        pinnedAtBottom: Boolean(rec.pinnedAtBottom),
        scrollHeight: typeof rec.scrollHeight === "number" && Number.isFinite(rec.scrollHeight) ? Math.max(0, Math.round(rec.scrollHeight)) : undefined,
        updatedAtMs: typeof rec.updatedAtMs === "number" && Number.isFinite(rec.updatedAtMs) ? rec.updatedAtMs : 0,
      })
    }
  }

  private persistDrafts(): void {
    pruneMapByRecency(this.drafts, MAX_PERSISTED_SCOPES)
    const out: Record<string, PersistedDraftEntry> = {}
    for (const [k, v] of this.drafts.entries()) out[k] = v
    this.writeJsonRecord(WORKBENCH_DRAFTS_STORAGE_KEY, out, false)
  }

  private persistScrolls(): void {
    pruneMapByRecency(this.scrolls, MAX_PERSISTED_SCOPES)
    const out: Record<string, PersistedScrollState> = {}
    for (const [k, v] of this.scrolls.entries()) out[k] = v
    this.writeJsonRecord(WORKBENCH_SCROLL_STORAGE_KEY, out, true)
  }

  getDraft(workspacePath?: string | null, sessionId?: string | null): string {
    const key = buildWorkbenchScopeKey(workspacePath, sessionId)
    return this.drafts.get(key)?.text ?? ""
  }

  setDraft(workspacePath: string | null | undefined, sessionId: string | null | undefined, text: string, nowMs = Date.now()): void {
    const key = buildWorkbenchScopeKey(workspacePath, sessionId)
    if (!text) {
      if (!this.drafts.delete(key)) return
      this.persistDrafts()
      return
    }
    const bounded = text.length > MAX_DRAFT_CHARS ? text.slice(0, MAX_DRAFT_CHARS) : text
    const existing = this.drafts.get(key)
    if (existing && existing.text === bounded) return
    this.drafts.set(key, { text: bounded, updatedAtMs: nowMs })
    this.persistDrafts()
  }

  clearDraft(workspacePath?: string | null, sessionId?: string | null): void {
    const key = buildWorkbenchScopeKey(workspacePath, sessionId)
    if (!this.drafts.delete(key)) return
    this.persistDrafts()
  }

  getScrollState(workspacePath?: string | null, sessionId?: string | null): PersistedScrollState | null {
    const key = buildWorkbenchScopeKey(workspacePath, sessionId)
    const entry = this.scrolls.get(key)
    return entry ? { ...entry } : null
  }

  setScrollState(
    workspacePath: string | null | undefined,
    sessionId: string | null | undefined,
    state: { scrollTop: number; pinnedAtBottom: boolean; scrollHeight?: number },
    nowMs = Date.now(),
  ): void {
    const key = buildWorkbenchScopeKey(workspacePath, sessionId)
    const next: PersistedScrollState = {
      scrollTop: Math.max(0, Math.round(Number.isFinite(state.scrollTop) ? state.scrollTop : 0)),
      pinnedAtBottom: Boolean(state.pinnedAtBottom),
      ...(typeof state.scrollHeight === "number" && Number.isFinite(state.scrollHeight) ? { scrollHeight: Math.max(0, Math.round(state.scrollHeight)) } : {}),
      updatedAtMs: nowMs,
    }
    const existing = this.scrolls.get(key)
    if (existing && existing.scrollTop === next.scrollTop && existing.pinnedAtBottom === next.pinnedAtBottom) return
    this.scrolls.set(key, next)
    this.persistScrolls()
  }

  clearScrollState(workspacePath?: string | null, sessionId?: string | null): void {
    const key = buildWorkbenchScopeKey(workspacePath, sessionId)
    if (!this.scrolls.delete(key)) return
    this.persistScrolls()
  }

  clearWorkspace(workspacePath?: string | null): void {
    const prefix = buildWorkspacePrefix(workspacePath)
    let draftChanged = false
    let scrollChanged = false
    for (const k of Array.from(this.drafts.keys())) {
      if (k.startsWith(prefix)) {
        this.drafts.delete(k)
        draftChanged = true
      }
    }
    for (const k of Array.from(this.scrolls.keys())) {
      if (k.startsWith(prefix)) {
        this.scrolls.delete(k)
        scrollChanged = true
      }
    }
    if (draftChanged) this.persistDrafts()
    if (scrollChanged) this.persistScrolls()
  }

  listDraftScopes(): string[] {
    return Array.from(this.drafts.keys())
  }

  listScrollScopes(): string[] {
    return Array.from(this.scrolls.keys())
  }
}

let defaultStore: WorkbenchPersistenceStore | null = null

export function getDefaultWorkbenchPersistenceStore(): WorkbenchPersistenceStore {
  if (!defaultStore) defaultStore = new WorkbenchPersistenceStore()
  return defaultStore
}

export function resetDefaultWorkbenchPersistenceStoreForTests(): void {
  defaultStore = null
}
