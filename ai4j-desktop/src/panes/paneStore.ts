import { useCallback, useSyncExternalStore } from "react"
import {
  DEFAULT_SPLIT_RATIO,
  isPrimaryNavPane,
  isValidPaneKind,
  MAX_SPLIT_RATIO,
  MIN_SPLIT_RATIO,
  PANE_LAYOUT_STORAGE_KEY,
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
const RETIRED_PANE_IDS = new Set<string>(["archive"])

function makePrimaryChatTab(title: string): PaneDescriptor {
  return {
    id: PRIMARY_CHAT_PANE_ID,
    kind: "chat",
    title,
    closable: false,
  }
}

function sanitizePersistedLayout(
  raw: unknown,
  initialChatTitle: string,
): { tabs: PaneDescriptor[]; activePaneId: string; splitPaneId: string | null } | null {
  if (!raw || typeof raw !== "object") return null
  const record = raw as Record<string, unknown>
  const rawTabs = Array.isArray(record.tabs) ? record.tabs : []
  const seenIds = new Set<string>([PRIMARY_CHAT_PANE_ID])
  let chatTab = makePrimaryChatTab(initialChatTitle)
  const secondaryTabs: PaneDescriptor[] = []

  for (const entry of rawTabs) {
    if (!entry || typeof entry !== "object") continue
    const item = entry as Record<string, unknown>
    const id = typeof item.id === "string" ? item.id.trim() : ""
    if (!id || RETIRED_PANE_IDS.has(id) || !isValidPaneKind(item.kind)) continue
    const title = typeof item.title === "string" && item.title.trim() ? item.title.trim() : id
    if (id === PRIMARY_CHAT_PANE_ID) {
      chatTab = makePrimaryChatTab(title)
      continue
    }
    if (seenIds.has(id)) continue
    seenIds.add(id)
    secondaryTabs.push({
      id,
      kind: item.kind,
      title,
      closable: item.closable !== false,
      sessionId: typeof item.sessionId === "string" ? item.sessionId : null,
      workspacePath: typeof item.workspacePath === "string" ? item.workspacePath : null,
      resourceId: typeof item.resourceId === "string" ? item.resourceId : null,
      pluginId: typeof item.pluginId === "string" ? item.pluginId : null,
      meta: item.meta && typeof item.meta === "object" ? (item.meta as Record<string, unknown>) : undefined,
    })
  }

  const rawActive = typeof record.activePaneId === "string" ? record.activePaneId.trim() : ""
  const activePaneId = seenIds.has(rawActive) ? rawActive : PRIMARY_CHAT_PANE_ID
  // Drop redundant/stale primary nav tabs (keep at most the active one if activePaneId is a primary nav pane).
  const cleanedSecondary = secondaryTabs.filter((tab) => !isPrimaryNavPane(tab) || tab.id === activePaneId)
  const tabs = [chatTab, ...cleanedSecondary]
  const activeTab = tabs.find((tab) => tab.id === activePaneId) ?? chatTab
  const rawSplit = typeof record.splitPaneId === "string" ? record.splitPaneId.trim() : ""
  const splitTab = rawSplit && rawSplit !== PRIMARY_CHAT_PANE_ID ? tabs.find((tab) => tab.id === rawSplit) : undefined
  const splitPaneId = splitTab && !isPrimaryNavPane(splitTab) && !isPrimaryNavPane(activeTab) ? splitTab.id : null
  return { tabs, activePaneId, splitPaneId }
}

function readPersistedLayout(initialChatTitle: string): { tabs: PaneDescriptor[]; activePaneId: string; splitPaneId: string | null } | null {
  if (typeof window === "undefined") return null
  try {
    const raw = window.localStorage?.getItem(PANE_LAYOUT_STORAGE_KEY)
    if (!raw) return null
    return sanitizePersistedLayout(JSON.parse(raw), initialChatTitle)
  } catch {
    return null
  }
}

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
    const restored = readPersistedLayout(initialChatTitle)
    this.tabs = restored ? restored.tabs : [makePrimaryChatTab(initialChatTitle)]
    this.activePaneId = restored ? restored.activePaneId : PRIMARY_CHAT_PANE_ID
    this.splitPaneId = restored ? restored.splitPaneId : null
    this.splitRatio = readPersistedRatio()
    for (const tab of this.tabs) {
      this.panePayloads.set(tab.id, createEmptyPayload(tab.id, tab.sessionId ?? null))
    }
    this.layoutSnapshot = this.buildLayoutSnapshot()
  }

  hydrateLayout(raw: unknown): SplitLayoutSnapshot {
    const chatTitle = this.tabs[0]?.title || "Chat"
    const sanitized = sanitizePersistedLayout(raw, chatTitle)
    if (!sanitized) return this.layoutSnapshot
    this.tabs = sanitized.tabs
    this.activePaneId = sanitized.activePaneId
    this.splitPaneId = sanitized.splitPaneId
    for (const tab of this.tabs) {
      if (!this.panePayloads.has(tab.id)) {
        this.panePayloads.set(tab.id, createEmptyPayload(tab.id, tab.sessionId ?? null))
      }
    }
    this.emitLayout()
    return this.layoutSnapshot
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

  private prunePrimaryNavPanes(keepId?: string): boolean {
    let removed = false
    const nextTabs: PaneDescriptor[] = []
    for (const tab of this.tabs) {
      if (tab.id !== keepId && isPrimaryNavPane(tab)) {
        this.panePayloads.delete(tab.id)
        if (this.splitPaneId === tab.id) this.splitPaneId = null
        removed = true
      } else {
        nextTabs.push(tab)
      }
    }
    if (removed) this.tabs = nextTabs
    return removed
  }

  openPane(input: OpenPaneInput, opts: OpenPaneOptions = {}): PaneDescriptor {
    if (!isValidPaneKind(input.kind) || RETIRED_PANE_IDS.has(input.id)) {
      return this.tabs.find((t) => t.id === this.activePaneId) ?? this.tabs[0]
    }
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
    const primaryNav = isPrimaryNavPane(descriptor)
    if (primaryNav) {
      // Primary sidebar destinations replace any other primary nav pane cleanly without piling up tabs.
      this.prunePrimaryNavPanes(descriptor.id)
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
      this.prunePrimaryNavPanes()
      this.activePaneId = PRIMARY_CHAT_PANE_ID
    } else if (primaryNav) {
      this.splitPaneId = null
      this.activePaneId = descriptor.id
    } else if (opts.split) {
      this.prunePrimaryNavPanes()
      this.activePaneId = PRIMARY_CHAT_PANE_ID
      this.splitPaneId = descriptor.id
    } else if (opts.focus !== false) {
      this.prunePrimaryNavPanes()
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
    const target = this.tabs.find((t) => t.id === paneId)
    if (!target) return
    if (paneId === PRIMARY_CHAT_PANE_ID) {
      const pruned = this.prunePrimaryNavPanes()
      const splitTab = this.splitPaneId ? this.tabs.find((t) => t.id === this.splitPaneId) : undefined
      const splitWasPrimary = Boolean(splitTab && isPrimaryNavPane(splitTab))
      if (splitWasPrimary) this.splitPaneId = null
      if (!pruned && !splitWasPrimary && this.activePaneId === PRIMARY_CHAT_PANE_ID) return
      this.activePaneId = PRIMARY_CHAT_PANE_ID
      this.emitLayout()
      return
    }
    if (isPrimaryNavPane(target)) {
      this.prunePrimaryNavPanes(target.id)
      this.activePaneId = target.id
      this.splitPaneId = null
      this.emitLayout()
      return
    }
    if (!opts?.forceFull && this.splitPaneId === paneId && this.activePaneId === PRIMARY_CHAT_PANE_ID) {
      return
    }
    this.prunePrimaryNavPanes()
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
    const activeTab = this.tabs.find((t) => t.id === this.activePaneId)
    const activeContextualId = activeTab && activeTab.id !== PRIMARY_CHAT_PANE_ID && !isPrimaryNavPane(activeTab) ? activeTab.id : undefined
    const fallbackContextualId = this.tabs.find((t) => t.id !== PRIMARY_CHAT_PANE_ID && !isPrimaryNavPane(t))?.id
    const targetId = paneId ?? (this.splitPaneId || activeContextualId || fallbackContextualId)
    if (!targetId || targetId === PRIMARY_CHAT_PANE_ID) return
    const target = this.tabs.find((t) => t.id === targetId)
    if (!target || isPrimaryNavPane(target)) return

    if (this.splitPaneId === targetId) {
      this.splitPaneId = null
      this.activePaneId = PRIMARY_CHAT_PANE_ID
    } else {
      this.prunePrimaryNavPanes()
      this.activePaneId = PRIMARY_CHAT_PANE_ID
      this.splitPaneId = targetId
    }
    this.emitLayout()
  }

  expandSplitToFull(paneId?: string): void {
    const targetId = paneId ?? this.splitPaneId
    if (!targetId) return
    const target = this.tabs.find((t) => t.id === targetId)
    if (!target || isPrimaryNavPane(target)) {
      const curSplit = this.splitPaneId ? this.tabs.find((t) => t.id === this.splitPaneId) : undefined
      if (curSplit && isPrimaryNavPane(curSplit)) {
        this.splitPaneId = null
        this.emitLayout()
      }
      return
    }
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
