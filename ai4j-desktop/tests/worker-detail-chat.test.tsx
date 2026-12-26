import { afterEach, describe, expect, test } from "bun:test"
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs"
import { join, resolve } from "node:path"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { OrchestrationCanvas } from "../src/components/ai/OrchestrationCanvas"
import { LeftSidebar, type LeftSidebarProps } from "../src/components/LeftSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { AsyncDecisionList, type AsyncDecisionListProps } from "../src/components/workbench/AsyncDecisionList"
import { SidePanelHost, type SidePanelHostProps } from "../src/components/workbench/SidePanelHost"
import { WorkbenchHeader, type WorkbenchHeaderProps } from "../src/components/workbench/WorkbenchHeader"
import { WorkerDetailPane, type WorkerDetailPaneProps } from "../src/components/workbench/WorkerDetailPane"
import i18n from "../src/i18n"
import { overviewPanelEn, overviewPanelZh } from "../src/i18n/locales/viewsOverviewPanel"
import {
  computeSessionRoutingMap,
  normalizePrimarySessionId,
  resolveWorkerExecution,
  resolveWorkerLockedModel,
} from "../src/lib/workerRouting"
import type { AgentsSnapshot, HarnessOverview, SessionListItem, SessionSnapshot } from "../src/types"
import type { IcebergInboxItem, IcebergWorkspaceInboxSummary } from "../src/types/iceberg"

const DESKTOP_ROOT = resolve(import.meta.dir, "..")
const SRC_ROOT = resolve(DESKTOP_ROOT, "src")
const FORBIDDEN_JARGON = ["贾维斯", "台账"]
const FORBIDDEN_CEO_RE = /(?<![A-Za-z])CEO(?![A-Za-z])/
const FORBIDDEN_PRICE_OR_ETA_RE = /[$¥€]\s*\d|USD|\/1M|预计耗时|预计剩余|\bETA\b/i
const SYNTHETIC_LEASE_SID = "session_0123456789abcdef0123456789abcdef"

// ============================================================================
// Lightweight zero-dependency DOM harness matching overview-side-panel & chat-loop-fold
// ============================================================================
interface FakeNode {
  nodeType: number
  nodeName: string
  tagName?: string
  namespaceURI?: string
  ownerDocument: FakeDocument
  parentNode: FakeNode | null
  readonly parentElement: FakeNode | null
  childNodes: FakeNode[]
  readonly children: FakeNode[]
  nodeValue?: string
  value?: string
  disabled: boolean
  tabIndex?: number
  contentEditable?: string
  style: Record<string, unknown>
  dataset: Record<string, string>
  className: string
  attrs: Map<string, string>
  listeners: Map<string, Set<(ev: unknown) => void>>
  readonly firstChild: FakeNode | null
  readonly lastChild: FakeNode | null
  readonly nextSibling: FakeNode | null
  readonly previousSibling: FakeNode | null
  textContent: string
  innerHTML: string
  clientWidth: number
  clientHeight: number
  appendChild: (child: FakeNode) => FakeNode
  insertBefore: (child: FakeNode, ref: FakeNode | null) => FakeNode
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
  focus: () => void
  blur: () => void
  getBoundingClientRect: () => Record<string, number>
  closest: (selector: string) => FakeNode | null
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
}

interface FakeDocument {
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
  createRange: () => {
    selectNodeContents: () => void
    collapse: () => void
    cloneRange: () => unknown
  }
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
  contains: (other: FakeNode | null) => boolean
}

function matchesSimpleSelector(n: FakeNode, selector: string): boolean {
  if (n.nodeType !== 1) return false
  const trimmed = selector.trim()
  const attrVal = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(trimmed)
  if (attrVal) return n.getAttribute(attrVal[1]) === attrVal[2]
  const attrHas = /^\[([a-zA-Z0-9_-]+)\]$/.exec(trimmed)
  if (attrHas) return n.hasAttribute(attrHas[1])
  const classM = /^\.([a-zA-Z0-9_-]+)$/.exec(trimmed)
  if (classM) return n.className.split(/\s+/).includes(classM[1])
  return n.tagName?.toLowerCase() === trimmed.toLowerCase()
}

function createMinimalDom(innerWidth = 1440) {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  const intervals = new Set<ReturnType<typeof setInterval>>()

  function makeNode(nodeType: number, nodeName: string, ownerDocument: FakeDocument, ns?: string): FakeNode {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const dataset: Record<string, string> = {}
    let disabledFlag = false

    const node: FakeNode = {
      nodeType,
      nodeName,
      tagName: nodeType === 1 ? nodeName : undefined,
      namespaceURI: ns,
      ownerDocument,
      parentNode: null,
      get parentElement() {
        return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null
      },
      childNodes: [],
      get children() {
        return this.childNodes.filter((c) => c.nodeType === 1)
      },
      get disabled() {
        return disabledFlag || attrs.has("disabled")
      },
      set disabled(val: boolean) {
        disabledFlag = Boolean(val)
        if (disabledFlag) attrs.set("disabled", "")
        else attrs.delete("disabled")
      },
      style: {
        setProperty(prop: string, val: string) { ;(this as Record<string, unknown>)[prop] = val },
        removeProperty(prop: string) { delete (this as Record<string, unknown>)[prop] },
        getPropertyValue(prop: string) { return String((this as Record<string, unknown>)[prop] ?? "") },
      },
      dataset,
      className: "",
      attrs,
      listeners,
      clientWidth: 640,
      clientHeight: 420,
      get firstChild() { return this.childNodes[0] ?? null },
      get lastChild() { return this.childNodes[this.childNodes.length - 1] ?? null },
      get nextSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx >= 0 ? (this.parentNode.childNodes[idx + 1] ?? null) : null
      },
      get previousSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx > 0 ? (this.parentNode.childNodes[idx - 1] ?? null) : null
      },
      get textContent(): string {
        if (this.nodeType === 3) return this.nodeValue ?? ""
        return this.childNodes.map((c) => c.textContent).join("")
      },
      set textContent(val: string) {
        if (this.nodeType === 3) this.nodeValue = String(val ?? "")
        else {
          this.childNodes.forEach((c) => { c.parentNode = null })
          this.childNodes = []
          if (val) this.appendChild(ownerDocument.createTextNode(String(val)))
        }
      },
      get innerHTML(): string {
        return this.textContent
      },
      set innerHTML(val: string) {
        this.childNodes.forEach((c) => { c.parentNode = null })
        this.childNodes = []
        if (val) this.appendChild(ownerDocument.createTextNode(String(val)))
      },
      appendChild(child: FakeNode) {
        if (child.parentNode) child.parentNode.removeChild(child)
        child.parentNode = this
        this.childNodes.push(child)
        return child
      },
      insertBefore(child: FakeNode, ref: FakeNode | null) {
        if (child.parentNode) child.parentNode.removeChild(child)
        if (!ref) return this.appendChild(child)
        const idx = this.childNodes.indexOf(ref)
        if (idx < 0) return this.appendChild(child)
        child.parentNode = this
        this.childNodes.splice(idx, 0, child)
        return child
      },
      removeChild(child: FakeNode) {
        const idx = this.childNodes.indexOf(child)
        if (idx >= 0) {
          this.childNodes.splice(idx, 1)
          child.parentNode = null
        }
        return child
      },
      remove() { if (this.parentNode) this.parentNode.removeChild(this) },
      contains(other: FakeNode | null) {
        let cur: FakeNode | null = other
        while (cur) {
          if (cur === this) return true
          cur = cur.parentNode
        }
        return false
      },
      setAttribute(name: string, val: string) {
        attrs.set(name, String(val))
        if (name === "value") this.value = String(val)
        if (name === "class") this.className = String(val)
        if (name === "disabled") disabledFlag = true
        if (name === "contenteditable") this.contentEditable = String(val)
        if (name.startsWith("data-")) {
          const camel = name.slice(5).replace(/-([a-z])/g, (_, ch: string) => ch.toUpperCase())
          dataset[camel] = String(val)
        }
      },
      setAttributeNS(_ns: string | null, name: string, val: string) { attrs.set(name, String(val)) },
      getAttribute(name: string) { return attrs.get(name) ?? null },
      removeAttribute(name: string) {
        attrs.delete(name)
        if (name === "disabled") disabledFlag = false
        if (name.startsWith("data-")) {
          const camel = name.slice(5).replace(/-([a-z])/g, (_, ch: string) => ch.toUpperCase())
          delete dataset[camel]
        }
      },
      hasAttribute(name: string) { return attrs.has(name) },
      addEventListener(type: string, fn: (ev: unknown) => void) {
        let set = listeners.get(type)
        if (!set) { set = new Set(); listeners.set(type, set) }
        set.add(fn)
      },
      removeEventListener(type: string, fn: (ev: unknown) => void) { listeners.get(type)?.delete(fn) },
      dispatchEvent(ev: Record<string, unknown>) {
        ev.target = ev.target ?? this
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true })
        const path: FakeNode[] = []
        let cur: FakeNode | null = this
        while (cur) { path.push(cur); cur = cur.parentNode }
        for (const n of path) {
          ev.currentTarget = n
          for (const fn of n.listeners.get(String(ev.type)) ?? []) fn(ev)
          if (ev.cancelBubble) break
        }
        if (!ev.cancelBubble) {
          ev.currentTarget = ownerDocument
          for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
        }
        return !ev.defaultPrevented
      },
      focus() { ownerDocument.activeElement = this },
      blur() { if (ownerDocument.activeElement === this) ownerDocument.activeElement = null },
      getBoundingClientRect() { return { top: 0, left: 0, bottom: 24, right: 120, width: 120, height: 24 } },
      closest(selector: string) {
        const parts = selector.split(",").map((p) => p.trim()).filter(Boolean)
        let cur: FakeNode | null = this
        while (cur) {
          if (parts.some((p) => matchesSimpleSelector(cur!, p))) return cur
          cur = cur.parentNode
        }
        return null
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const walk = (n: FakeNode) => {
          if (matchesSimpleSelector(n, selector)) out.push(n)
          for (const c of n.childNodes) walk(c)
        }
        walk(this)
        return out
      },
      querySelector(selector: string) { return this.querySelectorAll(selector)[0] ?? null },
    }
    return node
  }

  const doc: FakeDocument = {
    nodeType: 9,
    nodeName: "#document",
    defaultView: null,
    head: null as unknown as FakeNode,
    body: null as unknown as FakeNode,
    documentElement: null as unknown as FakeNode,
    activeElement: null,
    createElement(tag: string) { return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml") },
    createElementNS(ns: string, tag: string) { return makeNode(1, tag.toUpperCase(), doc, ns) },
    createTextNode(text: string) { const n = makeNode(3, "#text", doc); n.nodeValue = String(text ?? ""); return n },
    createComment(text: string) { const n = makeNode(8, "#comment", doc); n.nodeValue = String(text ?? ""); return n },
    createRange() {
      const r = { selectNodeContents() {}, collapse() {}, cloneRange() { return r } }
      return r
    },
    addEventListener(type: string, fn: (ev: unknown) => void) {
      let set = docListeners.get(type)
      if (!set) { set = new Set(); docListeners.set(type, set) }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) { docListeners.get(type)?.delete(fn) },
    dispatchEvent(ev: Record<string, unknown>) {
      ev.target = ev.target ?? doc
      ev.currentTarget = doc
      for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
      return !ev.defaultPrevented
    },
    querySelectorAll(selector: string) { return doc.documentElement.querySelectorAll(selector) },
    querySelector(selector: string) { return doc.documentElement.querySelector(selector) },
    contains(other: FakeNode | null) { return doc.documentElement.contains(other) },
  }
  doc.documentElement = doc.createElement("html")
  doc.head = doc.createElement("head")
  doc.body = doc.createElement("body")
  doc.documentElement.appendChild(doc.head)
  doc.documentElement.appendChild(doc.body)

  class FakeEvent {
    type: string
    bubbles: boolean
    cancelable: boolean
    constructor(type: string, init?: { bubbles?: boolean; cancelable?: boolean }) {
      this.type = type
      this.bubbles = Boolean(init?.bubbles)
      this.cancelable = Boolean(init?.cancelable)
    }
  }
  class FakeObserver { observe() {} unobserve() {} disconnect() {} }
  const win = {
    document: doc,
    window: null as unknown,
    innerWidth,
    navigator: { userAgent: "bun-test", platform: "Win32" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    Element: function Element() {},
    SVGElement: function SVGElement() {},
    Event: FakeEvent,
    CustomEvent: FakeEvent,
    MouseEvent: FakeEvent,
    KeyboardEvent: FakeEvent,
    MutationObserver: FakeObserver,
    ResizeObserver: FakeObserver,
    addEventListener: doc.addEventListener,
    removeEventListener: doc.removeEventListener,
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
    setInterval: (fn: () => void, ms?: number) => {
      const id = globalThis.setInterval(fn, ms)
      intervals.add(id)
      return id
    },
    clearInterval: (id: ReturnType<typeof setInterval>) => {
      intervals.delete(id)
      globalThis.clearInterval(id)
    },
    requestAnimationFrame: (cb: (t: number) => void) => globalThis.setTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => globalThis.clearTimeout(id),
    getComputedStyle: () => ({ getPropertyValue: () => "" }),
    getSelection: () => ({ rangeCount: 0, removeAllRanges() {}, addRange() {} }),
    matchMedia: () => ({ matches: false, addEventListener: () => {}, removeEventListener: () => {} }),
  }
  win.window = win
  doc.defaultView = win
  return {
    doc,
    win,
    clearAllIntervals: () => {
      for (const id of intervals) globalThis.clearInterval(id)
      intervals.clear()
    },
  }
}

let activeDomRestore: (() => void) | null = null
afterEach(() => {
  if (activeDomRestore) {
    const restore = activeDomRestore
    activeDomRestore = null
    restore()
  }
})

function getReactProps(node: FakeNode): Record<string, unknown> {
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  return key ? (rec[key] as Record<string, unknown>) : {}
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  if (node!.disabled) return
  const onClick = getReactProps(node!).onClick as ((ev: unknown) => void) | undefined
  expect(typeof onClick).toBe("function")
  await act(async () => {
    onClick?.({ preventDefault() {}, stopPropagation() {}, currentTarget: node, target: node })
  })
}

async function typeIntoInlineComposer(editorNode: FakeNode | null, text: string) {
  expect(editorNode).not.toBeNull()
  const onInput = getReactProps(editorNode!).onInput as ((ev: unknown) => void) | undefined
  expect(typeof onInput).toBe("function")
  await act(async () => {
    editorNode!.textContent = text
    onInput?.({
      target: editorNode,
      currentTarget: editorNode,
      nativeEvent: { isComposing: false },
      preventDefault() {},
      stopPropagation() {},
    })
  })
}

async function pressEnterOnInlineComposer(editorNode: FakeNode | null) {
  expect(editorNode).not.toBeNull()
  const onKeyDown = getReactProps(editorNode!).onKeyDown as ((ev: unknown) => void) | undefined
  expect(typeof onKeyDown).toBe("function")
  await act(async () => {
    onKeyDown?.({
      key: "Enter",
      shiftKey: false,
      metaKey: false,
      ctrlKey: false,
      altKey: false,
      keyCode: 13,
      nativeEvent: { isComposing: false, keyCode: 13 },
      preventDefault() {},
      stopPropagation() {},
      target: editorNode,
      currentTarget: editorNode,
    })
    await Promise.resolve()
  })
}

async function withMinimalDom<T>(
  fn: (ctx: {
    doc: FakeDocument
    container: FakeNode
    mount: (el: React.ReactElement) => Promise<ReturnType<typeof createRoot>>
  }) => Promise<T>,
  innerWidth = 1440,
): Promise<T> {
  const g = globalThis as Record<string, unknown>
  const keys = [
    "window", "document", "navigator", "Node", "HTMLElement", "HTMLIFrameElement", "HTMLInputElement",
    "Element", "SVGElement", "Event", "CustomEvent", "MouseEvent", "KeyboardEvent",
    "MutationObserver", "ResizeObserver", "getComputedStyle", "requestAnimationFrame",
    "cancelAnimationFrame", "IS_REACT_ACT_ENVIRONMENT",
  ]
  const prev = new Map<string, unknown>()
  for (const k of keys) prev.set(k, g[k])
  const { doc, win, clearAllIntervals } = createMinimalDom(innerWidth)
  const restore = () => {
    clearAllIntervals()
    for (const [k, v] of prev.entries()) {
      if (v === undefined) delete g[k]
      else g[k] = v
    }
  }
  activeDomRestore = restore

  g.window = win
  g.document = doc
  g.navigator = win.navigator
  g.Node = win.Node
  g.HTMLElement = win.HTMLElement
  g.HTMLIFrameElement = win.HTMLIFrameElement
  g.HTMLInputElement = win.HTMLInputElement
  g.Element = win.Element
  g.SVGElement = win.SVGElement
  g.Event = win.Event
  g.CustomEvent = win.CustomEvent
  g.MouseEvent = win.MouseEvent
  g.KeyboardEvent = win.KeyboardEvent
  g.MutationObserver = win.MutationObserver
  g.ResizeObserver = win.ResizeObserver
  g.getComputedStyle = win.getComputedStyle
  g.requestAnimationFrame = win.requestAnimationFrame
  g.cancelAnimationFrame = win.cancelAnimationFrame
  g.IS_REACT_ACT_ENVIRONMENT = true

  const container = doc.createElement("div")
  doc.body.appendChild(container)
  const roots: Array<ReturnType<typeof createRoot>> = []
  try {
    return await fn({
      doc,
      container,
      mount: async (el) => {
        const root = createRoot(container as unknown as Element)
        roots.push(root)
        await act(async () => { root.render(el) })
        return root
      },
    })
  } finally {
    for (const r of roots) {
      await act(async () => { r.unmount() })
    }
    restore()
    activeDomRestore = null
  }
}

import { listCachedFiles, readCachedText } from "./helpers/sourceScanCache"

// ============================================================================
// Fixtures
// ============================================================================
function listFilesRecursive(dir: string): string[] {
  return listCachedFiles(dir, /\.(ts|tsx|js|jsx|mjs|md)$/)
}

function makeAgentsFixture(): AgentsSnapshot {
  const now = Date.now()
  return {
    subagentTotal: 1,
    subagentRunning: 0,
    teamTotal: 0,
    teamRunning: 0,
    workerTotal: 2,
    workerRunning: 1,
    activities: [
      {
        id: "worker-run-1",
        kind: "worker",
        category: "worker",
        label: "Auth Refactor Worker",
        role: "backend-worker",
        status: "running",
        taskId: "task_auth_1",
        executionId: "exec_run_1",
        primarySessionId: "sess-origin-alpha",
        runtimeInstanceId: "rt-pool-alpha",
        runtimeType: "ai4j-sdk",
        model: "claude-sonnet-4",
        startedAtEpochMs: now - 15_000,
        durationMs: 15_000,
        summary: "Extract token refresh guard and add regression tests",
        liveOutput: "Refactored `TokenGuard.java` and running targeted JUnit checks.",
        changedFiles: ["ai4j-cli/src/main/java/TokenGuard.java"],
        steps: [
          { kind: "read", name: "Inspect TokenGuard.java", status: "completed", summary: "Read 142 lines", ts: now - 12_000 },
          { kind: "edit", name: "Patch refresh guard", status: "completed", summary: "Updated retry window", ts: now - 8_000 },
          { kind: "test", name: "Run JUnit suite", status: "running", summary: "mvn -pl ai4j-cli test", ts: now - 3_000 },
        ],
      },
      {
        id: "worker-done-2",
        kind: "worker",
        category: "subagent",
        label: "Docs Audit Worker",
        role: "reviewer",
        status: "completed",
        taskId: "task_docs_2",
        executionId: "exec_done_2",
        primarySessionId: "sess-origin-beta",
        runtimeInstanceId: "sdk-default",
        runtimeType: "ai4j-sdk",
        model: "gpt-4.1",
        durationMs: 8_400,
        summary: "Verify module boundary documentation",
        outputPreview: "Verified all module links and Java 8 baselines.",
        changedFiles: ["ai4j-desktop/ARCHITECTURE.md"],
        steps: [
          { kind: "read", name: "Check ARCHITECTURE.md", status: "completed", summary: "All entries valid", ts: now - 25_000 },
        ],
      },
    ],
  }
}

function makeHarnessOverviewFixture(): HarnessOverview {
  return {
    scopeKey: "ws:ai4j-sdk",
    tasks: [
      {
        taskId: "task_auth_1",
        title: "Refactor auth guard",
        status: "ACTIVE",
        lastExecutionId: "exec_run_1",
        primarySessionId: "sess-origin-alpha",
      },
      {
        taskId: "task_review_2",
        title: "Approve routing PR",
        status: "IN_REVIEW",
        submissionId: "sub_2",
        primarySessionId: "sess-origin-beta",
      },
      {
        taskId: "task_synthetic_only",
        title: "Legacy synthetic lease task",
        status: "ACTIVE",
        lastExecutionId: "exec_synth_3",
      },
    ],
    executions: [
      {
        executionId: "exec_run_1",
        taskId: "task_auth_1",
        sessionId: SYNTHETIC_LEASE_SID,
        status: "RUNNING",
        version: 7,
      },
      {
        executionId: "exec_done_2",
        taskId: "task_docs_2",
        sessionId: "sess-origin-beta",
        status: "SUCCEEDED",
        version: 3,
      },
      {
        executionId: "exec_synth_3",
        taskId: "task_synthetic_only",
        sessionId: SYNTHETIC_LEASE_SID,
        status: "RUNNING",
        version: 1,
      },
    ],
    runtimes: [
      {
        id: "rt-pool-alpha",
        name: "pool-alpha",
        model: "claude-sonnet-4",
        type: "sdk",
        status: "READY",
      },
    ],
    agentBlueprints: [],
    squadRuns: [],
    submissions: [],
    executionReviews: [],
    consents: [],
    escalations: [],
    decisions: [],
    evidence: [],
  } as unknown as HarnessOverview
}

function makeStubClient(steerLog: Array<{ executionId: string; instructions: string; expectedVersion?: number }> = []) {
  return {
    steerExecution: async (executionId: string, instructions: string, expectedVersion?: number) => {
      steerLog.push({ executionId, instructions, expectedVersion })
      return { steer: { ok: true, executionId, instructions } }
    },
    resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
    listFileTree: async () => ({ entries: [] }),
    searchFiles: async () => [],
    getJobOutput: async () => ({ output: "ok" }),
    previewWorkspaceFile: async () => ({ kind: "text", content: "" }),
    getHarnessTaskDocs: async () => ({ docs: [], packageDir: null }),
    getHarnessTaskExplain: async () => null,
  } as never
}

function makeSidePanelProps(overrides: Partial<SidePanelHostProps> = {}): SidePanelHostProps {
  return {
    open: true,
    activeTarget: "worker",
    onSelectTarget: () => {},
    onClose: () => {},
    width: 440,
    maxWidth: 1040,
    onResizeWidth: () => {},
    client: makeStubClient(),
    sessionId: "sess-origin-alpha",
    connected: true,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    agents: makeAgentsFixture(),
    deliverables: [],
    selectedDeliverable: null,
    onSelectDeliverable: () => {},
    previewFile: null,
    modifiedFiles: [],
    onOpenFile: () => {},
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    harnessOverview: makeHarnessOverviewFixture(),
    onKillJob: () => {},
    onRefreshJobs: () => {},
    ...overrides,
  }
}

function makeHeaderProps(overrides: Partial<WorkbenchHeaderProps> = {}): WorkbenchHeaderProps {
  return {
    navPage: "workbench",
    workbenchTab: "chat",
    showWorkbenchTabs: false,
    isEmptyLanding: false,
    isMobileViewport: false,
    isMac: false,
    workspaceName: "ai4j-sdk",
    activeWorkspacePath: "/ws/ai4j-sdk",
    sessionTitle: "Auth refactor",
    hasPairedDeviceToken: false,
    modeInfo: { label: "Standard", desc: "", icon: null },
    agentsSnapshot: null,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    files: [],
    deliverables: [],
    activeGoal: null,
    enabledPluginCount: 0,
    turnsCount: 2,
    trajectoryCount: 2,
    pluginConversationViews: [],
    rightDockOpen: false,
    rightDockTab: "changes",
    daemonReconnect: null,
    connectError: null,
    onOpenMobileDrawer: () => {},
    onSelectNavPage: () => {},
    onSelectWorkbenchTab: () => {},
    onOpenRightDockTab: () => {},
    onToggleRightDock: () => {},
    onReconnectDaemon: () => {},
    onExportMarkdown: () => {},
    onOpenCommandPalette: () => {},
    onUndo: () => {},
    ...overrides,
  }
}

function assertHonestText(htmlOrText: string, label: string) {
  expect(htmlOrText, `${label} must not contain % progress`).not.toMatch(/\b\d{1,3}%/)
  expect(htmlOrText, `${label} must not contain price or ETA`).not.toMatch(FORBIDDEN_PRICE_OR_ETA_RE)
  expect(htmlOrText, `${label} must not contain standalone CEO`).not.toMatch(FORBIDDEN_CEO_RE)
  for (const term of FORBIDDEN_JARGON) {
    expect(htmlOrText, `${label} must not contain forbidden term ${term}`).not.toContain(term)
  }
}

// ============================================================================
// TP-M1-04 Independent Verification Suite
// ============================================================================
describe("TP-M1-04: WorkerDetailPane (Chat style, InlineTokenComposer steer, D24 locked model) & primarySessionId routing", () => {
  test("Deleted RightDockAgentsTab.tsx has zero remaining references across ai4j-desktop/ and slimming budgets hold", () => {
    expect(existsSync(resolve(SRC_ROOT, "components/dock/RightDockAgentsTab.tsx"))).toBe(false)

    const allFiles = listFilesRecursive(DESKTOP_ROOT).filter((f) => !f.endsWith("worker-detail-chat.test.tsx"))
    const refs: string[] = []
    for (const file of allFiles) {
      const content = readCachedText(file)
      if (content.includes("RightDockAgentsTab")) refs.push(file)
    }
    expect(refs).toEqual([])

    const workerPaneSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/WorkerDetailPane.tsx"), "utf8")
    const canvasSrc = readFileSync(resolve(SRC_ROOT, "components/ai/OrchestrationCanvas.tsx"), "utf8")
    const routingSrc = readFileSync(resolve(SRC_ROOT, "lib/workerRouting.ts"), "utf8")

    expect(workerPaneSrc.split(/\r?\n/).length).toBeLessThanOrEqual(320)
    expect(canvasSrc.split(/\r?\n/).length).toBeLessThanOrEqual(600)
    expect(canvasSrc).not.toContain("steerInput")
    expect(canvasSrc).not.toMatch(FORBIDDEN_CEO_RE)
    expect(routingSrc).not.toMatch(/from\s+["']@\/components\//)
    expect(routingSrc).not.toMatch(/from\s+["']@\/App["']/)

    const zhKeys = Object.keys(overviewPanelZh.overviewPanel).sort()
    const enKeys = Object.keys(overviewPanelEn.overviewPanel).sort()
    expect(zhKeys).toEqual(enKeys)
    for (const val of [...Object.values(overviewPanelZh.overviewPanel), ...Object.values(overviewPanelEn.overviewPanel)]) {
      assertHonestText(val, "viewsOverviewPanel locale")
    }
  })

  test("WorkerDetailPane: renders main-chat-style Worker transcript reusing AgentLoopFoldBlock with zero %/ETA/prices/forbidden jargon", async () => {
    const prevLang = i18n.language
    try {
      for (const lang of ["zh-CN", "en"] as const) {
        await i18n.changeLanguage(lang)
        const openedFiles: Array<{ path: string; preferDiff?: boolean }> = []
        await withMinimalDom(async ({ container, mount }) => {
          await mount(
            <I18nextProvider i18n={i18n}>
              <WorkerDetailPane
                client={makeStubClient()}
                agents={makeAgentsFixture()}
                selectedWorkerId="worker-run-1"
                harnessOverview={makeHarnessOverviewFixture()}
                onOpenFile={(path, opts) => openedFiles.push({ path, preferDiff: opts?.preferDiff })}
              />
            </I18nextProvider>,
          )

          const pane = container.querySelector('[data-testid="worker-detail-pane"]')
          expect(pane).not.toBeNull()
          expect(pane!.getAttribute("data-view-mode")).toBe("detail")

          const transcript = container.querySelector('[data-testid="worker-transcript"]')
          expect(transcript).not.toBeNull()
          expect(transcript!.textContent).toContain("Extract token refresh guard and add regression tests")

          // Reuses AgentLoopFoldBlock with mapped worker steps
          const foldBlock = container.querySelector('[data-testid="agent-loop-fold-block"]')
          expect(foldBlock).not.toBeNull()
          expect(foldBlock!.getAttribute("data-running")).toBe("true")
          expect(Number(foldBlock!.getAttribute("data-step-count"))).toBe(3)

          expect(container.querySelector('[data-testid="worker-last-step"]')?.textContent).toContain(lang === "en" ? "Last step" : "最近步骤")
          // Expand fold block and verify worker steps appear cleanly
          const foldToggle = container.querySelector('[data-testid="agent-loop-fold-toggle"]')
          expect(foldToggle).not.toBeNull()
          await clickNode(foldToggle)
          const foldBody = container.querySelector('[data-testid="agent-loop-fold-body"]')
          expect(foldBody).not.toBeNull()
          expect(foldBody!.textContent).toContain("Inspect TokenGuard.java")
          expect(foldBody!.textContent).toContain("Run JUnit suite")

          // Output prose rendered via MarkdownRenderer
          const prose = container.querySelector('[data-testid="worker-output-prose"]')
          expect(prose).not.toBeNull()
          expect(prose!.textContent).toContain("TokenGuard.java")

          // Changed file button invokes onOpenFile(..., { preferDiff: true })
          const fileBtn = container
            .querySelectorAll("button")
            .find((b) => b.textContent.includes("TokenGuard.java"))
          expect(fileBtn).toBeDefined()
          await clickNode(fileBtn!)

          // Honest status audit: zero %, ETA, prices, forbidden jargon
          assertHonestText(container.textContent, `WorkerDetailPane[${lang}]`)
        })
        expect(openedFiles).toEqual([{ path: "ai4j-cli/src/main/java/TokenGuard.java", preferDiff: true }])
      }
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("WorkerDetailPane: reuses InlineTokenComposer for direct steerExecution while running, and strictly locks model selector (D24)", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const steerCalls: Array<{ executionId: string; instructions: string; expectedVersion?: number }> = []
      const toasts: string[] = []
      let refreshed = 0
      const followUps: string[] = []

      await withMinimalDom(async ({ container, mount }) => {
        const baseProps: WorkerDetailPaneProps = {
          client: makeStubClient(steerCalls),
          agents: makeAgentsFixture(),
          selectedWorkerId: "worker-run-1",
          harnessOverview: makeHarnessOverviewFixture(),
          activeModel: "fallback-model",
          onToast: (m) => toasts.push(m),
          onRefreshAgents: () => { refreshed += 1 },
          onFollowUpAgent: (p) => followUps.push(p),
        }

        const root = await mount(
          <I18nextProvider i18n={i18n}>
            <WorkerDetailPane {...baseProps} />
          </I18nextProvider>,
        )

        // 1) Locked model selector is strictly disabled / read-only and displays locked model · runtime
        const lockedModelBtn = container.querySelector('[data-testid="worker-locked-model"]')
        expect(lockedModelBtn).not.toBeNull()
        expect(lockedModelBtn!.tagName.toLowerCase()).toBe("span")
        expect(lockedModelBtn!.getAttribute("aria-disabled")).toBeNull()
        expect(lockedModelBtn!.textContent).toContain("claude-sonnet-4 pool-alpha")
        expect(getReactProps(lockedModelBtn!).onClick).toBeUndefined()

        // Clicking locked model must not open any menu or change text
        lockedModelBtn!.dispatchEvent(new MouseEvent("click", { bubbles: true }))
        expect(container.querySelector('[role="menu"]')).toBeNull()
        expect(container.querySelector('[role="listbox"]')).toBeNull()
        expect(lockedModelBtn!.textContent).toContain("claude-sonnet-4 pool-alpha")

        // 2) Reused InlineTokenComposer is active for running Worker; send button disabled until text typed
        const editor = container.querySelector('[role="textbox"]')
        expect(editor).not.toBeNull()
        expect(editor!.getAttribute("aria-disabled")).toBeNull()
        expect(editor!.getAttribute("data-disabled")).toBeNull()

        const sendBtn = container.querySelector('[data-testid="worker-steer-send-btn"]')
        expect(sendBtn).not.toBeNull()
        expect(sendBtn!.disabled).toBe(true)

        // Type steer instruction and submit via button click
        await typeIntoInlineComposer(editor, "Keep Java 8 compatibility strictly")
        expect(sendBtn!.disabled).toBe(false)
        await clickNode(sendBtn)
        await act(async () => { await Promise.resolve() })

        expect(steerCalls).toEqual([
          { executionId: "exec_run_1", instructions: "Keep Java 8 compatibility strictly", expectedVersion: 7 },
        ])
        expect(toasts.length).toBe(1)
        expect(refreshed).toBe(1)
        expect(editor!.textContent).toBe("")
        const sentItems1 = container.querySelectorAll('[data-testid="worker-steer-sent-item"]')
        expect(sentItems1).toHaveLength(1)
        expect(sentItems1[0].textContent).toContain("Keep Java 8 compatibility strictly")

        // Submit second steer via Enter key directly on InlineTokenComposer
        await typeIntoInlineComposer(editor, "Add null check on refresh token")
        await pressEnterOnInlineComposer(editor)
        expect(steerCalls).toHaveLength(2)
        expect(steerCalls[1]).toEqual({
          executionId: "exec_run_1",
          instructions: "Add null check on refresh token",
          expectedVersion: 7,
        })
        expect(container.querySelectorAll('[data-testid="worker-steer-sent-item"]')).toHaveLength(2)

        // 3) Completed Worker: InlineTokenComposer becomes disabled, locked model remains read-only, follow-up button works
        await act(async () => {
          root.render(
            <I18nextProvider i18n={i18n}>
              <WorkerDetailPane {...baseProps} selectedWorkerId="worker-done-2" />
            </I18nextProvider>,
          )
        })
        const doneEditor = container.querySelector('[role="textbox"]')
        expect(doneEditor!.getAttribute("aria-disabled")).toBe("true")
        expect(doneEditor!.getAttribute("data-disabled")).toBe("true")
        expect(container.querySelector('[data-testid="worker-steer-send-btn"]')!.disabled).toBe(true)
        const doneLocked = container.querySelector('[data-testid="worker-locked-model"]')
        expect(doneLocked!.tagName.toLowerCase()).toBe("span")
        expect(doneLocked!.textContent).toContain("gpt-4.1 sdk-default")

        const followBtn = container
          .querySelectorAll("button")
          .find((b) => b.textContent.includes("Continue in chat"))
        expect(followBtn).toBeDefined()
        await clickNode(followBtn!)
        expect(followUps).toEqual(["Docs Audit Worker"])
      })

      // Pure helper coverage for resolveWorkerExecution & resolveWorkerLockedModel
      expect(resolveWorkerExecution(makeAgentsFixture().activities[0], makeHarnessOverviewFixture())).toMatchObject({
        executionId: "exec_run_1",
        version: 7,
      })
      expect(
        resolveWorkerLockedModel(
          { id: "w-fb", kind: "worker", label: "Fallback", status: "running", runtimeInstanceId: "sdk-default" },
          [],
          "gpt-5",
        ).label,
      ).toBe("gpt-5 / sdk-default")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("WorkerDetailPane + OrchestrationCanvas + SidePanelHost: toggles Detail/List/Canvas, node click opens Worker detail, zero duplicate inspector/steerInput, wide toggle works", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const selectedIds: Array<string | null> = []
      const wideHistory: boolean[] = []

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <SidePanelHost
                {...makeSidePanelProps({
                  activeTarget: "worker",
                  selectedWorkerId: "worker-run-1",
                  onSelectWorkerId: (id) => selectedIds.push(id),
                  onWideChange: (w) => wideHistory.push(w),
                })}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )

        const pane = container.querySelector('[data-testid="worker-detail-pane"]')
        expect(pane!.getAttribute("data-view-mode")).toBe("detail")

        // Wide-screen toggle on SidePanelHost works cleanly while viewing WorkerDetailPane
        const host = container.querySelector('[data-testid="side-panel-host"]')
        expect(host!.getAttribute("data-side-panel-wide")).toBe("false")
        await clickNode(container.querySelector('[data-testid="side-panel-wide-toggle"]'))
        expect(host!.getAttribute("data-side-panel-wide")).toBe("true")
        expect(wideHistory).toEqual([true])

        // Toggle to List view via SegmentedControl tab
        const tabs = container.querySelectorAll('[role="tab"]')
        expect(tabs).toHaveLength(4)
        await clickNode(tabs[1]) // List
        expect(pane!.getAttribute("data-view-mode")).toBe("list")
        const listItem2 = container.querySelector('[data-testid="worker-list-item-worker-done-2"]')
        expect(listItem2).not.toBeNull()
        await clickNode(listItem2)
        expect(pane!.getAttribute("data-view-mode")).toBe("detail")
        expect(container.textContent).toContain("Docs Audit Worker")
        expect(selectedIds).toEqual(["worker-done-2"])

        // Toggle to Topology Canvas view -> OrchestrationCanvas mounts with ZERO duplicate steerInput/inspector
        const tabsAfter = container.querySelectorAll('[role="tab"]')
        await clickNode(tabsAfter[2]) // Canvas
        expect(pane!.getAttribute("data-view-mode")).toBe("canvas")

        const canvas = container.querySelector('[data-testid="orchestration-canvas"]')
        expect(canvas).not.toBeNull()
        expect(canvas!.querySelectorAll("input")).toHaveLength(0)
        expect(canvas!.querySelectorAll("textarea")).toHaveLength(0)
        expect(canvas!.querySelector('[role="textbox"]')).toBeNull()

        // Click running worker node on OrchestrationCanvas -> opens WorkerDetailPane detail view for that worker
        const workerNode = canvas!.querySelector('[data-testid="canvas-worker-node-worker-run-1"]')
        expect(workerNode).not.toBeNull()
        await clickNode(workerNode)
        expect(pane!.getAttribute("data-view-mode")).toBe("detail")
        expect(container.textContent).toContain("Auth Refactor Worker")
        expect(selectedIds).toEqual(["worker-done-2", "worker-run-1"])
      })

      // Standalone OrchestrationCanvas click contract
      const clickedNodes: string[] = []
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <OrchestrationCanvas
              agents={makeAgentsFixture()}
              workspaceName="ai4j-sdk"
              onSelectWorker={(wid) => clickedNodes.push(wid)}
            />
          </I18nextProvider>,
        )
        const node = container.querySelector('[data-testid="canvas-worker-node-worker-done-2"]')
        await clickNode(node)
        expect(container.querySelectorAll("input")).toHaveLength(0)
        expect(container.querySelectorAll("textarea")).toHaveLength(0)
      })
      expect(clickedNodes).toEqual(["worker-done-2"])

      // Mount SidePanelHost directly into target="agents" (Canvas) while selectedWorkerId is already set
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <SidePanelHost
                {...makeSidePanelProps({
                  activeTarget: "agents",
                  selectedWorkerId: "worker-run-1",
                })}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )
        const pane = container.querySelector('[data-testid="worker-detail-pane"]')
        expect(pane!.getAttribute("data-view-mode")).toBe("canvas")
        expect(container.querySelector('[data-testid="orchestration-canvas"]')).not.toBeNull()
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("WorkbenchHeader: [◐ N] appears ONLY when running Worker count > 0 and routes to SidePanelHost 'worker' slot", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // 1) Zero running workers -> [◐ N] hidden
      const zeroHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              {...makeHeaderProps({
                agentsSnapshot: {
                  subagentTotal: 1,
                  subagentRunning: 0,
                  teamTotal: 0,
                  teamRunning: 0,
                  workerTotal: 1,
                  workerRunning: 0,
                  activities: [makeAgentsFixture().activities[1]],
                },
                ambientRunningCount: 0,
              })}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(zeroHtml).not.toContain('data-testid="workbench-ambient-pulse"')

      // 2) Running workers > 0 -> renders [◐ N] with exact count and routes click to "worker"
      const openedTabs: string[] = []
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <WorkbenchHeader
                {...makeHeaderProps({
                  agentsSnapshot: {
                    ...makeAgentsFixture(),
                    workerRunning: 2,
                    subagentRunning: 1,
                  },
                  onOpenRightDockTab: (tab) => openedTabs.push(tab),
                })}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )

        const pulse = container.querySelector('[data-testid="workbench-ambient-pulse"]')
        expect(pulse).not.toBeNull()
        expect(pulse!.querySelector("svg")).not.toBeNull()
        expect(pulse!.textContent).not.toContain("◐")
        expect(pulse!.textContent).toContain("3")
        await clickNode(pulse)
      })
      expect(openedTabs).toEqual(["worker"])

      // 3) No-project workspace hides [◐ N] even when running count > 0
      const noProjHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              {...makeHeaderProps({
                activeWorkspacePath: "__no_project__",
                agentsSnapshot: makeAgentsFixture(),
              })}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(noProjHtml).not.toContain('data-testid="workbench-ambient-pulse"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("primarySessionId routing: synthetic lease filtering, LeftSidebar ●/◐ markers on exact sessions, and AsyncDecisionList Jump-to-Session", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // 1) Pure normalizePrimarySessionId + computeSessionRoutingMap
      expect(normalizePrimarySessionId(SYNTHETIC_LEASE_SID)).toBeNull()
      expect(normalizePrimarySessionId("   ")).toBeNull()
      expect(normalizePrimarySessionId("sess-origin-alpha")).toBe("sess-origin-alpha")

      const pendingItems: IcebergInboxItem[] = [
        {
          id: "local::ws::approval::sub_2",
          category: "approval",
          source: "local",
          workspacePath: "/ws/ai4j-sdk",
          workspaceName: "ai4j-sdk",
          taskId: "task_review_2",
          submissionId: "sub_2",
          primarySessionId: "sess-origin-beta",
          title: "Approve routing PR",
          status: "IN_REVIEW",
        },
        {
          id: "local::ws::decision::dec_legacy",
          category: "decision",
          source: "local",
          workspacePath: "/ws/ai4j-sdk",
          workspaceName: "ai4j-sdk",
          decisionId: "dec_legacy",
          title: "Legacy decision without session",
          status: "PROPOSED",
        },
        {
          id: "local::other::escalation::esc_other",
          category: "escalation",
          source: "local",
          workspacePath: "/ws/other-repo",
          workspaceName: "other-repo",
          escalationId: "esc_other",
          primarySessionId: "sess-other-ws",
          title: "Other repo escalation",
          status: "OPEN",
        },
      ]
      const summaries: IcebergWorkspaceInboxSummary[] = [
        {
          workspacePath: "/ws/ai4j-sdk",
          workspaceName: "ai4j-sdk",
          runningSessionIds: ["sess-origin-alpha", SYNTHETIC_LEASE_SID],
          pendingSessionIds: ["sess-origin-beta", SYNTHETIC_LEASE_SID],
          runningTaskCount: 1,
          pendingItemCount: 2,
        },
      ]

      const routingMap = computeSessionRoutingMap({
        workspacePath: "/ws/ai4j-sdk",
        harnessOverview: makeHarnessOverviewFixture(),
        agents: makeAgentsFixture(),
        pendingDecisions: pendingItems,
        workspaceSummaries: summaries,
      })

      expect(routingMap[SYNTHETIC_LEASE_SID]).toBeUndefined()
      expect(routingMap["sess-other-ws"]).toBeUndefined()
      expect(routingMap["sess-origin-alpha"]).toEqual({
        hasRunningWorker: true,
        runningCount: 1,
        hasPendingDecision: false,
        pendingCount: 0,
      })
      expect(routingMap["sess-origin-beta"]).toEqual({
        hasRunningWorker: false,
        runningCount: 0,
        hasPendingDecision: true,
        pendingCount: 1,
      })

      // Idle durable ACTIVE tasks or READY executions must NOT falsely render a spinning running badge
      const idleActiveMap = computeSessionRoutingMap({
        workspacePath: "/ws/ai4j-sdk",
        harnessOverview: {
          ...makeHarnessOverviewFixture(),
          tasks: [
            {
              taskId: "task_idle_active",
              title: "验证标准收口交付",
              status: "ACTIVE",
              primarySessionId: "sess-idle-active",
            },
          ],
          executions: [
            {
              executionId: "exec_ready_only",
              taskId: "task_idle_active",
              sessionId: "sess-idle-active",
              status: "READY",
              version: 1,
            },
          ],
        },
        agents: { subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 0, workerRunning: 0, activities: [] },
        pendingDecisions: [],
        workspaceSummaries: [],
      })
      expect(idleActiveMap["sess-idle-active"]).toBeUndefined()

      // Negative control: stale polled workspaceSummaries.runningSessionIds must NOT override live empty harnessOverview/agents
      const staleSummaryMap = computeSessionRoutingMap({
        workspacePath: "/ws/ai4j-sdk",
        harnessOverview: {
          ...makeHarnessOverviewFixture(),
          tasks: [{ taskId: "task_done_1", title: "Finished task", status: "COMPLETED", primarySessionId: "sess-origin-alpha" }],
          executions: [{ executionId: "exec_done_1", taskId: "task_done_1", sessionId: "sess-origin-alpha", status: "SUCCEEDED", version: 2 }],
          agents: { subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 1, workerRunning: 0, activities: [] },
        },
        agents: { subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 1, workerRunning: 0, activities: [] },
        pendingDecisions: [],
        workspaceSummaries: [
          {
            workspacePath: "/ws/ai4j-sdk",
            workspaceName: "ai4j-sdk",
            runningSessionIds: ["sess-origin-alpha"],
            pendingSessionIds: [],
            runningTaskCount: 1,
            pendingItemCount: 0,
          },
        ],
      })
      expect(staleSummaryMap["sess-origin-alpha"]?.hasRunningWorker).not.toBe(true)

      // 2) Mounted LeftSidebar renders ● and ◐ strictly on originating session rows
      const nowMs = Date.now()
      const sessions: SessionListItem[] = [
        { sessionId: "sess-origin-alpha", summary: "Alpha Auth Session", updatedAt: nowMs - 5_000, model: "claude-sonnet-4" },
        { sessionId: "sess-origin-beta", summary: "Beta Review Session", updatedAt: nowMs - 120_000, model: "gpt-4.1" },
        { sessionId: "sess-idle-gamma", summary: "Gamma Idle Session", updatedAt: nowMs - 300_000, model: "gpt-4.1" },
      ]
      const workspaces: SessionSnapshot[] = [
        {
          workspace: "/ws/ai4j-sdk",
          workspaceName: "ai4j-sdk",
          mode: "standard",
          busy: false,
          configured: true,
          provider: "anthropic",
          protocol: "messages",
          model: "claude-sonnet-4",
          contextTokens: 0,
          contextLimit: 128000,
          modifiedFiles: [],
          mcpServers: [],
          pendingApprovals: [],
        },
      ]
      const sidebarProps: LeftSidebarProps = {
        open: true,
        onToggleOpen: () => {},
        brandSlot: <span>AI4J</span>,
        brandMarkOnly: <span>A</span>,
        navPage: "workbench",
        onSelectNav: () => {},
        pluginMainPanels: [],
        workspaceName: "ai4j-sdk",
        workspacePath: "/ws/ai4j-sdk",
        workspaces,
        sessions,
        activeSessionId: "sess-idle-gamma",
        activeSessionBusy: false,
        activePendingApprovalCount: 0,
        activePendingQuestionCount: 0,
        harnessOverview: makeHarnessOverviewFixture(),
        agentsSnapshot: makeAgentsFixture(),
        pendingDecisions: pendingItems,
        workspaceInboxSummaries: summaries,
        connected: true,
        onNewSession: () => {},
        onRefresh: () => {},
        onSwitchWorkspace: () => {},
        onOpenCreateWorkspace: () => {},
        onRemoveWorkspace: async () => {},
        onResumeSession: () => {},
        onRenameSession: async () => {},
        onPinSession: async () => {},
        onArchiveSession: async () => {},
        onAutoTitleSession: async () => {},
        onDeleteSession: async () => {},
        onCopySessionId: () => {},
      }

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <LeftSidebar {...sidebarProps} />
            </TooltipProvider>
          </I18nextProvider>,
        )

        const alphaRun = container.querySelector('[data-testid="session-route-running-sess-origin-alpha"]')
        const alphaPend = container.querySelector('[data-testid="session-route-pending-sess-origin-alpha"]')
        expect(alphaRun).not.toBeNull()
        expect(alphaRun!.textContent).toBe("◐")
        expect(alphaPend).toBeNull()

        const betaPend = container.querySelector('[data-testid="session-route-pending-sess-origin-beta"]')
        const betaRun = container.querySelector('[data-testid="session-route-running-sess-origin-beta"]')
        expect(betaPend).not.toBeNull()
        expect(betaPend!.textContent).toBe("●")
        expect(betaRun).toBeNull()

        expect(container.querySelector('[data-testid="session-route-running-sess-idle-gamma"]')).toBeNull()
        expect(container.querySelector('[data-testid="session-route-pending-sess-idle-gamma"]')).toBeNull()
      })

      // 3) Mounted AsyncDecisionList renders decision-jump-session-<id> when primarySessionId is present and invokes onJumpToSession
      const jumps: Array<{ sid: string; ws?: string | null }> = []
      const decisionProps: AsyncDecisionListProps = {
        items: pendingItems,
        syncConflicts: [
          {
            id: "conflict-1",
            code: "EPOCH_FENCED",
            title: "Epoch fenced on beta",
            workspacePath: "/ws/ai4j-sdk",
            workspaceName: "ai4j-sdk",
            taskId: "task_review_2",
            primarySessionId: "sess-origin-beta",
          },
        ],
        activeWorkspacePath: "/ws/ai4j-sdk",
        hasRemoteCenter: true,
        defaultScope: "workspace",
        onJumpToSession: (sid, ws) => { jumps.push({ sid, ws }) },
        onApproveItem: () => {},
        onRejectItem: () => {},
        onAnswerEscalation: () => {},
        onResolveDecision: () => {},
      }

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <AsyncDecisionList {...decisionProps} />
          </I18nextProvider>,
        )

        const jumpApproval = container.querySelector('[data-testid="decision-jump-session-local::ws::approval::sub_2"]')
        const jumpConflict = container.querySelector('[data-testid="decision-jump-session-conflict-1"]')
        const jumpLegacy = container.querySelector('[data-testid="decision-jump-session-local::ws::decision::dec_legacy"]')

        expect(jumpApproval).not.toBeNull()
        expect(jumpConflict).not.toBeNull()
        expect(jumpLegacy).toBeNull()

        await clickNode(jumpApproval)
        await clickNode(jumpConflict)
      })

      expect(jumps).toEqual([
        { sid: "sess-origin-beta", ws: "/ws/ai4j-sdk" },
        { sid: "sess-origin-beta", ws: "/ws/ai4j-sdk" },
      ])
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
