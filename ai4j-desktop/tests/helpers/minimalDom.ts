import { act } from "react"
import { createRoot, type Root } from "react-dom/client"
import type { AppSecondaryViewsProps } from "../../src/components/workbench/AppSecondaryViews"
import { createStreamingDeltaStore } from "../../src/lib/streamingDeltaBuffer"
import type { PersistenceStorageLike } from "../../src/lib/workbenchPersistence"
import type { PaneStore } from "../../src/panes/paneStore"
import { UiSlotRegistry } from "../../src/slots/UiSlotRegistry"
import type { ChatTurn, DeliverableItem } from "../../src/types"

export interface FakeNode {
  nodeType: number
  nodeName: string
  tagName?: string
  namespaceURI?: string
  ownerDocument: FakeDocument
  parentNode: FakeNode | null
  childNodes: FakeNode[]
  attrs: Map<string, string>
  listeners: Map<string, Set<(ev: unknown) => void>>
  style: Record<string, unknown>
  className: string
  nodeValue: string | null
  scrollTop: number
  scrollHeight: number
  clientHeight: number
  offsetHeight: number
  textContent: string
  readonly firstChild: FakeNode | null
  readonly lastChild: FakeNode | null
  readonly children: FakeNode[]
  readonly firstElementChild: FakeNode | null
  readonly nextSibling: FakeNode | null
  appendChild: (child: FakeNode) => FakeNode
  insertBefore: (child: FakeNode, ref: FakeNode | null) => FakeNode
  insertAdjacentElement: (pos: string, el: FakeNode) => FakeNode
  removeChild: (child: FakeNode) => FakeNode
  remove: () => void
  contains: (other: FakeNode | null) => boolean
  setAttribute: (name: string, val: string) => void
  setAttributeNS: (ns: string | null, name: string, val: string) => void
  getAttribute: (name: string) => string | null
  removeAttribute: (name: string) => void
  hasAttribute: (name: string) => boolean
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  click: () => void
  scrollIntoView: (opts?: unknown) => void
  focus: () => void
  blur: () => void
  getBoundingClientRect: () => { top: number; left: number; bottom: number; right: number; width: number; height: number }
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
}

export interface FakeDocument {
  nodeType: number
  nodeName: string
  defaultView: unknown
  head: FakeNode
  body: FakeNode
  documentElement: FakeNode
  activeElement: FakeNode | null
  createElement: (tag: string) => FakeNode
  createElementNS: (ns: string, tag: string) => FakeNode
  createTextNode: (text: string) => FakeNode
  createComment: (text: string) => FakeNode
  createTreeWalker: () => { nextNode: () => FakeNode | null; currentNode: FakeNode | null }
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
  contains: (other: FakeNode | null) => boolean
}

export function createMemoryStorage(): PersistenceStorageLike {
  const map = new Map<string, string>()
  return {
    getItem: (k) => map.get(k) ?? null,
    setItem: (k, v) => { map.set(k, v) },
    removeItem: (k) => { map.delete(k) },
  }
}

export function createMinimalDom() {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  const makeNode = (nodeType: number, nodeName: string, ownerDocument: FakeDocument, ns?: string): FakeNode => {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const styleObj: Record<string, unknown> = {
      setProperty(k: string, v: string) { styleObj[k] = v },
      removeProperty(k: string) { delete styleObj[k] },
      getPropertyValue(k: string) { return String(styleObj[k] ?? "") },
    }
    const node: FakeNode = {
      nodeType, nodeName, tagName: nodeType === 1 ? nodeName : undefined, namespaceURI: ns,
      ownerDocument, parentNode: null, childNodes: [], attrs, listeners,
      style: styleObj, className: "", nodeValue: null, scrollTop: 0, scrollHeight: 0, clientHeight: 760, offsetHeight: 120,
      get textContent() {
        return this.nodeType === 3 ? (this.nodeValue ?? "") : this.childNodes.map((c) => c.textContent).join("")
      },
      set textContent(v: string) {
        if (this.nodeType === 3) this.nodeValue = String(v ?? "")
        else { this.childNodes = []; if (v) this.appendChild(ownerDocument.createTextNode(String(v))) }
      },
      get firstChild() { return this.childNodes[0] ?? null },
      get lastChild() { return this.childNodes[this.childNodes.length - 1] ?? null },
      get children() { return this.childNodes.filter((c) => c.nodeType === 1) },
      get firstElementChild() { return this.childNodes.find((c) => c.nodeType === 1) ?? null },
      get nextSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx >= 0 ? (this.parentNode.childNodes[idx + 1] ?? null) : null
      },
      appendChild(child) {
        if (child.parentNode) child.parentNode.removeChild(child)
        child.parentNode = this; this.childNodes.push(child); return child
      },
      insertBefore(child, ref) {
        if (child.parentNode) child.parentNode.removeChild(child)
        if (!ref) return this.appendChild(child)
        const idx = this.childNodes.indexOf(ref)
        if (idx < 0) return this.appendChild(child)
        child.parentNode = this; this.childNodes.splice(idx, 0, child); return child
      },
      insertAdjacentElement(pos: string, el: FakeNode) {
        if (pos === "afterbegin") return this.insertBefore(el, this.firstChild)
        return this.appendChild(el)
      },
      removeChild(child) {
        const idx = this.childNodes.indexOf(child)
        if (idx >= 0) { this.childNodes.splice(idx, 1); child.parentNode = null }
        return child
      },
      remove() { if (this.parentNode) this.parentNode.removeChild(this) },
      contains(other) {
        let cur = other
        while (cur) { if (cur === this) return true; cur = cur.parentNode }
        return false
      },
      setAttribute(name, val) { attrs.set(name, String(val)); if (name === "class") this.className = String(val) },
      setAttributeNS(_ns, name, val) { attrs.set(name, String(val)) },
      getAttribute(name) { return attrs.get(name) ?? null },
      removeAttribute(name) { attrs.delete(name) },
      hasAttribute(name) { return attrs.has(name) },
      addEventListener(type, fn) {
        let set = listeners.get(type)
        if (!set) { set = new Set(); listeners.set(type, set) }
        set.add(fn)
      },
      removeEventListener(type, fn) { listeners.get(type)?.delete(fn) },
      dispatchEvent(ev) {
        try {
          ev.target = ev.target ?? this
          ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
          ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true })
        } catch { /* readonly native Event */ }
        const path: FakeNode[] = []
        let cur: FakeNode | null = this
        while (cur) { path.push(cur); cur = cur.parentNode }
        for (const n of path) {
          try { ev.currentTarget = n } catch { /* readonly */ }
          for (const fn of n.listeners.get(String(ev.type)) ?? []) fn(ev)
          if (ev.cancelBubble) break
        }
        if (!ev.cancelBubble) {
          try { ev.currentTarget = ownerDocument } catch { /* readonly */ }
          for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
        }
        return !ev.defaultPrevented
      },
      click() { this.dispatchEvent({ type: "click", bubbles: true, cancelable: true }) },
      scrollIntoView() {},
      focus() { ownerDocument.activeElement = this },
      blur() { if (ownerDocument.activeElement === this) ownerDocument.activeElement = null },
      getBoundingClientRect() { return { top: 0, left: 0, bottom: 20, right: 100, width: 100, height: 20 } },
      querySelectorAll(selector) {
        const out: FakeNode[] = []
        const attrVal = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(selector)
        const attrOnly = /^\[([a-zA-Z0-9_-]+)\]$/.exec(selector)
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1) {
            if (attrVal && n.getAttribute(attrVal[1]) === attrVal[2]) out.push(n)
            else if (attrOnly && n.hasAttribute(attrOnly[1])) out.push(n)
            else if (!attrVal && !attrOnly && n.tagName?.toLowerCase() === selector.toLowerCase()) out.push(n)
          }
          for (const c of n.childNodes) walk(c)
        }
        walk(this)
        return out
      },
      querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null },
    }
    return node
  }

  const doc: FakeDocument = {
    nodeType: 9, nodeName: "#document", defaultView: null,
    head: null as unknown as FakeNode, body: null as unknown as FakeNode,
    documentElement: null as unknown as FakeNode, activeElement: null,
    createElement: (tag) => makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml"),
    createElementNS: (ns, tag) => makeNode(1, tag.toUpperCase(), doc, ns),
    createTextNode: (text) => { const n = makeNode(3, "#text", doc); n.nodeValue = String(text ?? ""); return n },
    createComment: (text) => { const n = makeNode(8, "#comment", doc); n.nodeValue = String(text ?? ""); return n },
    createTreeWalker: () => ({ nextNode: () => null, currentNode: null }),
    addEventListener: (type, fn) => {
      let set = docListeners.get(type)
      if (!set) { set = new Set(); docListeners.set(type, set) }
      set.add(fn)
    },
    removeEventListener: (type, fn) => { docListeners.get(type)?.delete(fn) },
    dispatchEvent: (ev) => {
      try { ev.target = ev.target ?? doc; ev.currentTarget = doc } catch { /* readonly native Event */ }
      for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
      return !ev.defaultPrevented
    },
    querySelectorAll: (sel) => doc.documentElement.querySelectorAll(sel),
    querySelector: (sel) => doc.documentElement.querySelector(sel),
    contains: (other) => doc.documentElement.contains(other),
  }
  doc.documentElement = doc.createElement("html")
  doc.head = doc.createElement("head")
  doc.body = doc.createElement("body")
  doc.documentElement.appendChild(doc.head)
  doc.documentElement.appendChild(doc.body)

  class FakeEvent {
    type: string; bubbles: boolean; cancelable: boolean
    constructor(type: string, init?: { bubbles?: boolean; cancelable?: boolean }) {
      this.type = type; this.bubbles = Boolean(init?.bubbles); this.cancelable = Boolean(init?.cancelable)
    }
  }
  class FakeObserver { observe() {} unobserve() {} disconnect() {} }
  const clipboardWrites: string[] = []
  const localStorage = createMemoryStorage()
  const sessionStorage = createMemoryStorage()
  const activeTimers = new Set<ReturnType<typeof setTimeout>>()
  const activeIntervals = new Set<ReturnType<typeof setInterval>>()
  const trackTimeout = (fn: (...args: unknown[]) => void, ms?: number, ...args: unknown[]) => {
    const id = globalThis.setTimeout(() => {
      activeTimers.delete(id)
      fn(...args)
    }, ms)
    activeTimers.add(id)
    return id
  }
  const untrackTimeout = (id: ReturnType<typeof setTimeout> | number) => {
    activeTimers.delete(id as ReturnType<typeof setTimeout>)
    globalThis.clearTimeout(id as ReturnType<typeof setTimeout>)
  }
  const trackInterval = (fn: (...args: unknown[]) => void, ms?: number, ...args: unknown[]) => {
    const id = globalThis.setInterval(() => fn(...args), ms)
    activeIntervals.add(id)
    return id
  }
  const untrackInterval = (id: ReturnType<typeof setInterval> | number) => {
    activeIntervals.delete(id as ReturnType<typeof setInterval>)
    globalThis.clearInterval(id as ReturnType<typeof setInterval>)
  }
  const clearAllTimers = () => {
    for (const id of activeTimers) globalThis.clearTimeout(id)
    activeTimers.clear()
    for (const id of activeIntervals) globalThis.clearInterval(id)
    activeIntervals.clear()
  }
  const win = {
    document: doc, window: null as unknown, localStorage, sessionStorage,
    navigator: { userAgent: "bun-test", platform: "Win32", clipboard: { writeText: async (txt: string) => { clipboardWrites.push(txt) } } },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    HTMLTextAreaElement: function HTMLTextAreaElement() {},
    Element: function Element() {},
    SVGElement: function SVGElement() {},
    Event: FakeEvent, MouseEvent: FakeEvent, KeyboardEvent: FakeEvent,
    MutationObserver: FakeObserver, ResizeObserver: FakeObserver,
    addEventListener: doc.addEventListener, removeEventListener: doc.removeEventListener,
    setTimeout: trackTimeout, clearTimeout: untrackTimeout,
    setInterval: trackInterval, clearInterval: untrackInterval,
    requestAnimationFrame: (cb: (t: number) => void) => trackTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => untrackTimeout(id),
    getComputedStyle: () => ({
      animationName: "none", position: "static", overflow: "visible", overflowX: "visible", overflowY: "visible", display: "block",
      getPropertyValue: () => "",
    }),
    NodeFilter: { SHOW_ELEMENT: 1, FILTER_ACCEPT: 1, FILTER_REJECT: 2, FILTER_SKIP: 3 },
    getSelection: () => null,
    matchMedia: () => ({ matches: false, addEventListener: () => {}, removeEventListener: () => {} }),
  }
  win.window = win
  doc.defaultView = win
  return { doc, win, clipboardWrites, clearAllTimers }
}

export function installTestDom(cleanups: Array<() => Promise<void> | void>): {
  doc: FakeDocument; container: FakeNode; root: Root; clipboardWrites: string[]
} {
  const { doc, win, clipboardWrites, clearAllTimers } = createMinimalDom()
  const g = globalThis as Record<string, unknown>
  const keys = [
    "window", "document", "navigator", "localStorage", "sessionStorage", "Node", "NodeFilter",
    "HTMLElement", "HTMLIFrameElement", "HTMLInputElement", "HTMLTextAreaElement",
    "Element", "SVGElement", "Event", "MouseEvent", "KeyboardEvent",
    "MutationObserver", "ResizeObserver", "getComputedStyle", "IS_REACT_ACT_ENVIRONMENT",
  ]
  const saved = new Map<string, unknown>()
  for (const k of keys) saved.set(k, g[k])
  Object.assign(g, {
    window: win, document: doc, navigator: win.navigator, localStorage: win.localStorage,
    sessionStorage: win.sessionStorage, Node: win.Node, NodeFilter: win.NodeFilter, HTMLElement: win.HTMLElement,
    HTMLIFrameElement: win.HTMLIFrameElement, HTMLInputElement: win.HTMLInputElement,
    HTMLTextAreaElement: win.HTMLTextAreaElement, Element: win.Element, SVGElement: win.SVGElement,
    Event: win.Event, MouseEvent: win.MouseEvent, KeyboardEvent: win.KeyboardEvent,
    MutationObserver: win.MutationObserver, ResizeObserver: win.ResizeObserver,
    getComputedStyle: win.getComputedStyle, IS_REACT_ACT_ENVIRONMENT: true,
  })
  const container = doc.createElement("div")
  doc.body.appendChild(container)
  const root = createRoot(container as unknown as Element)
  cleanups.push(async () => {
    clearAllTimers()
    await act(async () => { root.unmount() })
    clearAllTimers()
    for (const [k, v] of saved.entries()) {
      if (v === undefined) delete g[k]
      else g[k] = v
    }
  })
  return { doc, container, root, clipboardWrites }
}

export async function waitForSelector(container: FakeNode, selector: string, maxTries = 25): Promise<FakeNode | null> {
  for (let i = 0; i < maxTries; i++) {
    const found = container.querySelector(selector)
    if (found) return found
    await act(async () => {
      if (i < 6 && typeof setImmediate === "function") await new Promise<void>((r) => setImmediate(r))
      else await new Promise((r) => setTimeout(r, 10))
    })
  }
  return container.querySelector(selector)
}

export function makeTurns(count: number): ChatTurn[] {
  return Array.from({ length: count }, (_, idx) => ({
    id: `turn-${idx}`, role: idx % 2 === 0 ? "user" : "assistant",
    text: `Turn #${idx} prompt and response detail for scroll & virtualization validation.`,
    streaming: false, timestamp: "10:00",
  }))
}

export function makeMockSession(overrides: Record<string, unknown> = {}) {
  const noop = () => {}
  return {
    activeWorkspacePath: "/ws/orders", activeSessionId: "sess-1", rawWorkspaceName: "orders",
    activeWorkspaceAdditionalFolders: [], workspaces: [],
    sessions: [{ sessionId: "sess-1", summary: "Orders Main" }, { sessionId: "sess-2", summary: "Orders Triage" }],
    sessionsLoading: false, turns: [], trajectory: [],
    stats: { inputTokens: 0, outputTokens: 0, totalTokens: 0, contextTokens: 0, contextLimit: 128000, turns: 0 },
    todos: [], files: [{ path: "src/App.tsx", added: 12, removed: 4 }],
    approvals: [], questions: [], deliverables: [] as DeliverableItem[], selectedDeliverable: null as DeliverableItem | null,
    queuedPrompts: [], jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    teamBoard: null, teamCollaborationEnabled: false, agentsSnapshot: null, activeGoal: null,
    harnessOverview: null, harnessLoading: false, skills: [], plugins: [], marketplace: [], pluginsDir: "",
    registrySources: [], registryCatalog: [], mcpGateway: { servers: [] },
    config: { provider: "openai", model: "gpt-5", protocol: "chat" }, model: "gpt-5", protocol: "chat",
    mode: "standard", planMode: false, approvalMode: "safe", reasoningEffort: null, modelCatalog: [],
    activeModelMeta: null, activeNodeId: "local", settings: { revision: 1, values: {}, sections: [] },
    webConfig: null, busy: false, busyElapsedSec: 0, compacting: false, compactElapsedSec: 0,
    turnRetry: null, interruptedTurn: null, canRedo: false, autoCompactEnabled: false, autoCompactThresholdPercent: 80,
    streamingStore: createStreamingDeltaStore(),
    refs: {
      sessionDataEpochRef: { current: 1 }, connectEpochRef: { current: 1 },
      activeSessionIdRef: { current: "sess-1" }, explicitNewSessionRef: { current: false },
      liveStatusSeqRef: { current: 0 }, pendingOptRef: { current: null }, turnStartStatsRef: { current: null },
      promptHistoryStateRef: { current: { items: [], index: -1, draftBackup: "" } },
    },
    set: {
      setActiveGoal: noop, setCompacting: noop, setTurns: noop, setStats: noop, setSettings: noop,
      setPlanMode: noop, setReasoningEffort: noop, setSessions: noop, setTeamCollaborationEnabled: noop,
      setActiveNodeId: noop, setHarnessLoading: noop, setCanRedo: noop, setInterruptedTurn: noop,
      setSelectedDeliverable: noop, setRegistrySources: noop, setRegistryCatalog: noop, setMcpGateway: noop,
      setModelCatalog: noop, setActiveModelMeta: noop, setConfig: noop, setSkills: noop, setBusy: noop,
      setApprovals: noop, setQuestions: noop, setHarnessOverview: noop, setAgentsSnapshot: noop,
      setJobs: noop, setDeliverables: noop, setTurnRetry: noop, setTrajectory: noop,
    },
    patchState: noop, applySnapshot: noop, applyPlugins: noop, upsertTrajectoryEntry: noop,
    clearTurnRetryIfActive: noop, flushAllStreamingToTurns: noop,
    ...overrides,
  }
}

export function makeSecondaryProps(paneStore: PaneStore, overrides: Partial<AppSecondaryViewsProps> = {}): AppSecondaryViewsProps {
  return {
    client: {
      getTarget: () => ({ isLocal: true }), resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
      previewWorkspaceFile: async () => null, getStatsHeatmap: async () => ({ days: [] }),
      getRemoteStatus: async () => null, steerExecution: async () => ({}),
    } as never,
    daemon: { connected: true, connectDaemon: async () => {}, refreshHarnessOverview: async () => {}, handleDisablePlugin: () => {} } as never,
    session: makeMockSession() as never,
    actions: { handleSwitchWorkspace: async () => {}, handleJumpToSession: async () => {}, handleToggleTeamCollaboration: async () => {}, handleCompact: async () => {}, handleResumeSession: async () => {}, handleRefreshModelMeta: async () => {}, handleSwitchNode: async () => {} } as never,
    chrome: { theme: "light", handleToggleTheme: () => {}, handleUpdateSettingsSection: async () => {} } as never,
    conv: { desktopNotificationsEnabled: false, handleToggleDesktopNotifications: () => {}, handleOpenSideQuestion: () => {} } as never,
    composer: { setComposerText: () => {}, handleQuoteSelection: () => {} } as never,
    fileTabs: {
      openFileTabs: [], previewFile: null, sessionFileDiffs: {},
      handleOpenWorkspaceFileCb: () => {}, handleToggleFileTabMode: () => {},
      handleRefreshFileTab: () => {}, handleOpenInAppCb: () => {}, preloadFileDiff: async () => {},
    } as never,
    knowledge: { kbClient: {}, kbV2Client: {}, kbV3Client: {}, datasets: [], sessionMount: { mountedDatasetIds: [] }, refreshDatasets: async () => {}, toggleDatasetMount: async () => {}, ensureDatasetMounted: async () => {} } as never,
    iceberg: { localMicroCards: [], globalInbox: { items: [] }, globalInboxLoading: false, syncConflicts: [], refreshGlobalInbox: async () => {}, handleInspectTask: () => {}, handleApproveItem: () => {}, handleRejectItem: () => {}, handleAnswerEscalation: () => {}, handleResolveDecision: () => {}, handleSteerItem: () => {}, handleCancelItem: () => {} } as never,
    navPage: "workbench", workbenchTab: "chat", workspaceName: "orders", isMac: false,
    paneStore, isCompactCenter: false, effectiveContextLimit: 128000, poolAlertCount: 0,
    settingsOpen: false, settingsInitialSection: null, updateCheckToken: 0, knowledgeFocus: null,
    slotRegistry: new UiSlotRegistry(), sharedSlotProps: {},
    setNavPage: () => {}, setWorkbenchTab: () => {}, onConsumeUpdateCheckToken: () => {},
    onClearKnowledgeFocus: () => {}, onRefreshSettings: async () => {}, onOpenCommandPalette: () => {},
    onOpenInLivePreview: () => {}, onOpenFilesPanel: () => {}, onZoomImage: () => {}, showToast: () => {},
    children: null,
    ...overrides,
  }
}

export function makeSessionActionsBase(overrides: Record<string, unknown> = {}) {
  const noop = () => {}
  return {
    connected: true, goalDraft: "", resetWorkspaceScopedState: noop, connectDaemon: async () => {},
    hydrateA2uiFromResumeTurns: noop, setComposerText: noop, showToast: noop, setNavPage: noop,
    setWorkbenchTab: noop, setRightDockOpen: noop, setShowScrollDown: noop, setQuotedSnippets: noop,
    setMentionedFiles: noop, setPastedTexts: noop, setAttachments: noop, setSideQuestionQuote: noop,
    setSideQuestionTurns: noop, setExpandedCompactIds: noop, setEffortMenuOpen: noop,
    setTeamDisableConfirmOpen: noop, setGoalEditing: noop,
    ...overrides,
  }
}
