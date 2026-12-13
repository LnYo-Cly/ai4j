import { useCallback, useSyncExternalStore } from "react"
import {
  DEFAULT_SPLIT_RATIO,
  MAX_SPLIT_RATIO,
  MIN_SPLIT_RATIO,
  PANE_SPLIT_RATIO_STORAGE_KEY,
  PRIMARY_CHAT_PANE_ID,
  type OpenPaneInput,
  type OpenPaneOptions,
  type PaneDescriptor,
  type PaneKind,
  type PaneStreamPayload,
  type SplitLayoutSnapshot,
} from "./paneTypes"

type Listener = () => void

const WORKSPACE_SCOPED_KINDS = new Set<PaneKind>(["diff", "deliverable", "worker", "trajectory"])

function clampRatio(ratio: number): number {
  if (!Number.isFinite(ratio)) return DEFAULT_SPLIT_RATIO
  return Math.max(MIN_SPLIT_RATIO, Math.min(MAX_SPLIT_RATIO, Number(ratio.toFixed(4))))
}

function readPersistedRatio(): number {
  if (typeof window === "undefined") return DEFAULT_SPLIT_RATIO
  try {
    const raw = window.localStorage?.getItem(PANE_SPLIT_RATIO_STORAGE_KEY)
    if (!raw) return DEFAULT_SPLIT_RATIO
    return clampRatio(Number(raw))
  } catch {
    return DEFAULT_SPLIT_RATIO
  }
}

function writePersistedRatio(ratio: number): void {
  if (typeof window === "undefined") return
  try {
    window.localStorage?.setItem(PANE_SPLIT_RATIO_STORAGE_KEY, String(ratio))
  } catch {
    // Ignore storage failures
  }
}

function createEmptyPayload(paneId: string, sessionId: string | null = null): PaneStreamPayload {
  return {
    paneId,
    sessionId,
    revision: 0,
    text: "",
    status: "idle",
    updatedAtMs: 0,
  }
}

export class PaneStore {
  private tabs: PaneDescriptor[]
  private activePaneId = PRIMARY_CHAT_PANE_ID
  private splitPaneId: string | null = null
  private splitRatio: number
  private layoutVersion = 0
  private layoutSnapshot: SplitLayoutSnapshot

  private readonly layoutListeners = new Set<Listener>()
  private readonly paneListeners = new Map<string, Set<Listener>>()
  private readonly sessionListeners = new Map<string, Set<Listener>>()
  private readonly panePayloads = new Map<string, PaneStreamPayload>()
  private readonly sessionPayloads = new Map<string, PaneStreamPayload>()

  constructor(initialChatTitle = "Chat") {
    this.tabs = [
      {
        id: PRIMARY_CHAT_PANE_ID,
        kind: "chat",
        title: initialChatTitle,
        closable: false,
      },
    ]
    this.splitRatio = readPersistedRatio()
    this.panePayloads.set(PRIMARY_CHAT_PANE_ID, createEmptyPayload(PRIMARY_CHAT_PANE_ID))
    this.layoutSnapshot = this.buildLayoutSnapshot()
  }

  private buildLayoutSnapshot(): SplitLayoutSnapshot {
    return {
      tabs: [...this.tabs],
      activePaneId: this.activePaneId,
      splitPaneId: this.splitPaneId,
      splitRatio: this.splitRatio,
      layoutVersion: this.layoutVersion,
    }
  }

  private emitLayout(): void {
    this.layoutVersion += 1
    this.layoutSnapshot = this.buildLayoutSnapshot()
    for (const fn of this.layoutListeners) fn()
  }

  private emitPane(paneId: string, sessionId?: string | null): void {
    const pSet = this.paneListeners.get(paneId)
    if (pSet) {
      for (const fn of pSet) fn()
    }
    const sid = (sessionId || "").trim()
    if (sid) {
      const sSet = this.sessionListeners.get(sid)
      if (sSet) {
        for (const fn of sSet) fn()
      }
    }
  }

  subscribeLayout = (listener: Listener): (() => void) => {
    this.layoutListeners.add(listener)
    return () => {
      this.layoutListeners.delete(listener)
    }
  }

  getLayoutSnapshot = (): SplitLayoutSnapshot => this.layoutSnapshot

  subscribePane = (paneId: string, listener: Listener): (() => void) => {
    let set = this.paneListeners.get(paneId)
    if (!set) {
      set = new Set<Listener>()
      this.paneListeners.set(paneId, set)
    }
    set.add(listener)
    return () => {
      set?.delete(listener)
      if (set && set.size === 0) this.paneListeners.delete(paneId)
    }
  }

  getPanePayload = (paneId: string): PaneStreamPayload => {
    let payload = this.panePayloads.get(paneId)
    if (!payload) {
      payload = createEmptyPayload(paneId)
      this.panePayloads.set(paneId, payload)
    }
    return payload
  }

  subscribeSession = (sessionId: string, listener: Listener): (() => void) => {
    const sid = sessionId.trim()
    if (!sid) return () => {}
    let set = this.sessionListeners.get(sid)
    if (!set) {
      set = new Set<Listener>()
      this.sessionListeners.set(sid, set)
    }
    set.add(listener)
    return () => {
      set?.delete(listener)
      if (set && set.size === 0) this.sessionListeners.delete(sid)
    }
  }

  getSessionPayload = (sessionId: string | null): PaneStreamPayload | null => {
    const sid = (sessionId || "").trim()
    if (!sid) return null
    return this.sessionPayloads.get(sid) ?? null
  }

  /**
   * High-frequency delta publisher: notifies ONLY subscribers of `paneId` (and optional `sessionId`).
   * NEVER triggers layout listeners, sibling panes, or whole-App re-renders.
   */
  publishPaneDelta(
    paneId: string,
    delta: string,
    opts?: { sessionId?: string | null; status?: PaneStreamPayload["status"]; meta?: Record<string, unknown> },
  ): PaneStreamPayload {
    const prev = this.getPanePayload(paneId)
    const nextSessionId = opts?.sessionId !== undefined ? opts.sessionId : prev.sessionId
    const next: PaneStreamPayload = {
      paneId,
      sessionId: nextSessionId,
      revision: prev.revision + 1,
      text: `${prev.text}${delta}`,
      status: opts?.status ?? "streaming",
      updatedAtMs: Date.now(),
      meta: opts?.meta ? { ...(prev.meta ?? {}), ...opts.meta } : prev.meta,
    }
    this.panePayloads.set(paneId, next)
    if (nextSessionId) this.sessionPayloads.set(nextSessionId, next)
    this.emitPane(paneId, nextSessionId)
    return next
  }

  setPanePayload(
    paneId: string,
    patch: Partial<Omit<PaneStreamPayload, "paneId" | "revision">>,
  ): PaneStreamPayload {
    const prev = this.getPanePayload(paneId)
    const nextSessionId = patch.sessionId !== undefined ? patch.sessionId : prev.sessionId
    const next: PaneStreamPayload = {
      paneId,
      sessionId: nextSessionId,
      revision: prev.revision + 1,
      text: patch.text !== undefined ? patch.text : prev.text,
      status: patch.status !== undefined ? patch.status : prev.status,
      updatedAtMs: patch.updatedAtMs ?? Date.now(),
      meta: patch.meta !== undefined ? patch.meta : prev.meta,
    }
    this.panePayloads.set(paneId, next)
    if (nextSessionId) this.sessionPayloads.set(nextSessionId, next)
    this.emitPane(paneId, nextSessionId)
    return next
  }

  setPrimaryChatTitle(title: string): void {
    const trimmed = title.trim()
    if (!trimmed) return
    const cur = this.tabs[0]
    if (!cur || cur.id !== PRIMARY_CHAT_PANE_ID || cur.title === trimmed) return
    this.tabs = [{ ...cur, title: trimmed }, ...this.tabs.slice(1)]
    this.emitLayout()
  }

  openPane(input: OpenPaneInput, opts: OpenPaneOptions = {}): PaneDescriptor {
    const closable = input.id === PRIMARY_CHAT_PANE_ID ? false : (input.closable ?? true)
    const descriptor: PaneDescriptor = {
      id: input.id,
      kind: input.kind,
      title: input.title,
      closable,
      sessionId: input.sessionId ?? null,
      workspacePath: input.workspacePath ?? null,
      resourceId: input.resourceId ?? null,
      pluginId: input.pluginId ?? null,
      meta: input.meta,
    }
    const idx = this.tabs.findIndex((t) => t.id === descriptor.id)
    if (idx >= 0) {
      this.tabs = this.tabs.map((t, i) => (i === idx ? { ...t, ...descriptor, closable: t.closable } : t))
    } else {
      this.tabs = [...this.tabs, descriptor]
    }
    if (!this.panePayloads.has(descriptor.id)) {
      this.panePayloads.set(descriptor.id, createEmptyPayload(descriptor.id, descriptor.sessionId ?? null))
    }

    if (descriptor.id === PRIMARY_CHAT_PANE_ID) {
      this.activePaneId = PRIMARY_CHAT_PANE_ID
    } else if (opts.split) {
      this.activePaneId = PRIMARY_CHAT_PANE_ID
      this.splitPaneId = descriptor.id
    } else if (opts.focus !== false) {
      this.activePaneId = descriptor.id
      if (this.splitPaneId === descriptor.id || opts.split === false) this.splitPaneId = null
    }
    this.emitLayout()
    return descriptor
  }

  updatePane(paneId: string, patch: Partial<Pick<PaneDescriptor, "title" | "resourceId" | "meta">>): void {
    const idx = this.tabs.findIndex((t) => t.id === paneId)
    if (idx < 0) return
    const cur = this.tabs[idx]
    const nextTitle = patch.title !== undefined ? patch.title : cur.title
    const nextRes = patch.resourceId !== undefined ? patch.resourceId : cur.resourceId
    const nextMeta = patch.meta !== undefined ? patch.meta : cur.meta
    if (nextTitle === cur.title && nextRes === cur.resourceId && nextMeta === cur.meta) return
    this.tabs = this.tabs.map((t, i) => (i === idx ? { ...t, title: nextTitle, resourceId: nextRes, meta: nextMeta } : t))
    this.emitLayout()
  }

  focusPane(paneId: string, opts?: { forceFull?: boolean }): void {
    const exists = this.tabs.some((t) => t.id === paneId)
    if (!exists) return
    if (paneId === PRIMARY_CHAT_PANE_ID) {
      if (this.activePaneId === PRIMARY_CHAT_PANE_ID) return
      this.activePaneId = PRIMARY_CHAT_PANE_ID
      this.emitLayout()
      return
    }
    if (!opts?.forceFull && this.splitPaneId === paneId && this.activePaneId === PRIMARY_CHAT_PANE_ID) {
      return
    }
    this.activePaneId = paneId
    if (this.splitPaneId === paneId || opts?.forceFull) this.splitPaneId = null
    this.emitLayout()
  }

  closePane(paneId: string): void {
    if (paneId === PRIMARY_CHAT_PANE_ID) return
    const idx = this.tabs.findIndex((t) => t.id === paneId)
    if (idx < 0 || !this.tabs[idx].closable) return
    this.tabs = this.tabs.filter((t) => t.id !== paneId)
    this.panePayloads.delete(paneId)
    if (this.splitPaneId === paneId) {
      this.splitPaneId = null
    }
    if (this.activePaneId === paneId) {
      const fallback = this.tabs[Math.max(0, idx - 1)]?.id ?? PRIMARY_CHAT_PANE_ID
      this.activePaneId = fallback
    }
    this.emitLayout()
  }

  toggleSplitPane(paneId?: string): void {
    const targetId = paneId ?? (this.splitPaneId || (this.activePaneId !== PRIMARY_CHAT_PANE_ID ? this.activePaneId : this.tabs.find((t) => t.id !== PRIMARY_CHAT_PANE_ID)?.id))
    if (!targetId || targetId === PRIMARY_CHAT_PANE_ID) return
    if (!this.tabs.some((t) => t.id === targetId)) return

    if (this.splitPaneId === targetId) {
      this.splitPaneId = null
      this.activePaneId = PRIMARY_CHAT_PANE_ID
    } else {
      this.activePaneId = PRIMARY_CHAT_PANE_ID
      this.splitPaneId = targetId
    }
    this.emitLayout()
  }

  expandSplitToFull(paneId?: string): void {
    const targetId = paneId ?? this.splitPaneId
    if (!targetId || !this.tabs.some((t) => t.id === targetId)) return
    this.splitPaneId = null
    this.activePaneId = targetId
    this.emitLayout()
  }

  setSplitRatio(ratio: number): void {
    const next = clampRatio(ratio)
    if (next === this.splitRatio) return
    this.splitRatio = next
    writePersistedRatio(next)
    this.emitLayout()
  }

  resetSplitRatio(): void {
    this.setSplitRatio(DEFAULT_SPLIT_RATIO)
  }

  resetForWorkspace(workspacePath: string | null): void {
    const kept = this.tabs.filter((t) => t.id === PRIMARY_CHAT_PANE_ID || !WORKSPACE_SCOPED_KINDS.has(t.kind) || (workspacePath && t.workspacePath === workspacePath))
    const removedIds = new Set(this.tabs.filter((t) => !kept.some((k) => k.id === t.id)).map((t) => t.id))
    if (removedIds.size === 0) return
    this.tabs = kept
    for (const id of removedIds) this.panePayloads.delete(id)
    if (this.splitPaneId && removedIds.has(this.splitPaneId)) this.splitPaneId = null
    if (removedIds.has(this.activePaneId)) this.activePaneId = PRIMARY_CHAT_PANE_ID
    this.emitLayout()
  }
}

export function createPaneStore(initialChatTitle = "Chat"): PaneStore {
  return new PaneStore(initialChatTitle)
}

export function usePaneLayout(store: PaneStore): SplitLayoutSnapshot {
  return useSyncExternalStore(store.subscribeLayout, store.getLayoutSnapshot, store.getLayoutSnapshot)
}

export function usePaneState(store: PaneStore, paneId: string): PaneStreamPayload {
  const subscribe = useCallback((listener: Listener) => store.subscribePane(paneId, listener), [store, paneId])
  const getSnapshot = useCallback(() => store.getPanePayload(paneId), [store, paneId])
  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot)
}

export function useSessionPaneState(store: PaneStore, sessionId: string | null): PaneStreamPayload | null {
  const subscribe = useCallback((listener: Listener) => (sessionId ? store.subscribeSession(sessionId, listener) : () => {}), [store, sessionId])
  const getSnapshot = useCallback(() => store.getSessionPayload(sessionId), [store, sessionId])
  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot)
}
