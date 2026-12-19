import { afterEach, describe, expect, mock, test } from "bun:test"
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs"
import { join, resolve } from "node:path"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import { TaskInspectDrawerPane } from "../src/components/iceberg/TaskInspectDrawerPane"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { AsyncDecisionList, type AsyncDecisionListProps } from "../src/components/workbench/AsyncDecisionList"
import { SessionOverviewCard, type SessionOverviewCardProps } from "../src/components/workbench/SessionOverviewCard"
import { SidePanelHost, type SidePanelHostProps } from "../src/components/workbench/SidePanelHost"
import { WorkbenchHeader, type WorkbenchHeaderProps } from "../src/components/workbench/WorkbenchHeader"
import i18n from "../src/i18n"
import { overviewPanelEn, overviewPanelZh } from "../src/i18n/locales/viewsOverviewPanel"
import {
  buildConflictBranchName,
  computeDiffTotals,
  createAutoRevealSnapshot,
  deriveSessionKnowledgeCitations,
  deriveSessionSkillsUsed,
  detectAutoRevealTarget,
  executeSyncConflictResolution,
  isHtmlDeliverable,
  isSyncConflictInboxItem,
  matchesWorkspacePath,
  mergeInboxItems,
  normalizeSidePanelTarget,
  type AsyncSyncConflictItem,
  type SidePanelTarget,
  type SyncConflictResolution,
} from "../src/lib/workbenchOverview"
import type { AgentsSnapshot, BackgroundJobItem, ChatTurn, DeliverableItem, HarnessOverview, JobsSnapshot } from "../src/types"
import type { IcebergInboxItem } from "../src/types/iceberg"
import type { KnowledgeCitationItem } from "../src/types/knowledge"

const SRC_ROOT = resolve(import.meta.dir, "../src")
const FORBIDDEN_JARGON = ["贾维斯", "CEO", "台账"]
const DELETED_LEGACY_FILES = [
  "components/RightDockPanel.tsx",
  "components/dock/RightDockHeader.tsx",
  "components/dock/useRightDockState.ts",
  "components/iceberg/GlobalInboxView.tsx",
  "components/control-plane/TaskDocReaderModal.tsx",
  "components/dock/RightDockTeamBoardSection.tsx",
]
const DELETED_MODULE_STEMS = [
  "RightDockPanel",
  "RightDockHeader",
  "useRightDockState",
  "GlobalInboxView",
  "TaskDocReaderModal",
  "RightDockTeamBoardSection",
]

// ============================================================================
// Lightweight zero-dependency DOM harness for interactive React tests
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
  disabled?: boolean
  style?: Record<string, unknown>
  className?: string
  attrs?: Map<string, string>
  listeners?: Map<string, Set<(ev: unknown) => void>>
  firstChild: FakeNode | null
  lastChild: FakeNode | null
  nextSibling: FakeNode | null
  previousSibling: FakeNode | null
  textContent: string
  appendChild: (child: FakeNode) => FakeNode
  insertBefore: (child: FakeNode, ref: FakeNode | null) => FakeNode
  insertAdjacentElement?: (pos: string, child: FakeNode) => FakeNode
  removeChild: (child: FakeNode) => FakeNode
  firstElementChild?: FakeNode | null
  lastElementChild?: FakeNode | null
  focus?: () => void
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
  createTreeWalker?: () => { nextNode: () => FakeNode | null; currentNode: FakeNode | null }
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent?: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
}

function createMinimalDom(innerWidth = 1440) {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  function makeNode(nodeType: number, nodeName: string, ownerDocument: FakeDocument, ns?: string): FakeNode {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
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
      style: {
        setProperty(prop: string, val: string) { ;(this as Record<string, unknown>)[prop] = val },
        removeProperty(prop: string) { delete (this as Record<string, unknown>)[prop] },
        getPropertyValue(prop: string) { return String((this as Record<string, unknown>)[prop] ?? "") },
      },
      className: "",
      attrs,
      listeners,
      get firstChild() { return this.childNodes[0] ?? null },
      get lastChild() { return this.childNodes[this.childNodes.length - 1] ?? null },
      get firstElementChild() { return this.children[0] ?? null },
      get lastElementChild() { return this.children[this.children.length - 1] ?? null },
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
      insertAdjacentElement(pos: string, child: FakeNode) {
        if (pos === "afterbegin") return this.insertBefore(child, this.firstChild)
        if (pos === "beforeend") return this.appendChild(child)
        if (pos === "beforebegin" && this.parentNode) return this.parentNode.insertBefore(child, this)
        if (pos === "afterend" && this.parentNode) return this.parentNode.insertBefore(child, this.nextSibling)
        return child
      },
      focus() { ownerDocument.activeElement = this },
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
      },
      setAttributeNS(_ns: string | null, name: string, val: string) { attrs.set(name, String(val)) },
      getAttribute(name: string) { return attrs.get(name) ?? null },
      removeAttribute(name: string) { attrs.delete(name) },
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
          for (const fn of n.listeners?.get(String(ev.type)) ?? []) fn(ev)
          if (ev.cancelBubble) break
        }
        return !ev.defaultPrevented
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const attrValMatch = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(selector)
        const attrHasMatch = /^\[([a-zA-Z0-9_-]+)\]$/.exec(selector)
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1) {
            if (attrValMatch) {
              if (n.getAttribute(attrValMatch[1]) === attrValMatch[2]) out.push(n)
            } else if (attrHasMatch) {
              if (n.hasAttribute(attrHasMatch[1])) out.push(n)
            } else if (n.tagName?.toLowerCase() === selector.toLowerCase()) {
              out.push(n)
            }
          }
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
    createTreeWalker() { return { nextNode: () => null, currentNode: null } },
    addEventListener(type: string, fn: (ev: unknown) => void) {
      let set = docListeners.get(type)
      if (!set) { set = new Set(); docListeners.set(type, set) }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) { docListeners.get(type)?.delete(fn) },
    dispatchEvent(ev: Record<string, unknown>) {
      for (const fn of Array.from(docListeners.get(String(ev.type)) ?? [])) fn(ev)
      return !ev.defaultPrevented
    },
    querySelectorAll(selector: string) { return doc.documentElement.querySelectorAll(selector) },
    querySelector(selector: string) { return doc.documentElement.querySelector(selector) },
  }
  doc.documentElement = doc.createElement("html")
  doc.head = doc.createElement("head")
  doc.body = doc.createElement("body")
  doc.documentElement.appendChild(doc.head)
  doc.documentElement.appendChild(doc.body)

  class FakeEvent {
    type: string
    defaultPrevented = false
    constructor(type: string) { this.type = type }
    preventDefault() { this.defaultPrevented = true }
    stopPropagation() {}
  }
  class FakeObserver { observe() {} unobserve() {} disconnect() {} }
  const win = {
    document: doc,
    window: null as unknown,
    innerWidth,
    navigator: { userAgent: "bun-test", platform: "Win32" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    NodeFilter: { SHOW_ELEMENT: 1, SHOW_TEXT: 4, FILTER_ACCEPT: 1, FILTER_REJECT: 2, FILTER_SKIP: 3 },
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
    requestAnimationFrame: (cb: (t: number) => void) => globalThis.setTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => globalThis.clearTimeout(id),
    getComputedStyle: () => ({ getPropertyValue: () => "" }),
    matchMedia: () => ({ matches: false, addEventListener: () => {}, removeEventListener: () => {} }),
  }
  win.window = win
  doc.defaultView = win
  return { doc, win }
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
  const onClick = getReactProps(node!).onClick as ((ev: unknown) => void) | undefined
  expect(typeof onClick).toBe("function")
  await act(async () => {
    onClick?.({ preventDefault() {}, stopPropagation() {}, currentTarget: node, target: node })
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
    "window", "document", "Node", "NodeFilter", "HTMLElement", "HTMLIFrameElement", "HTMLInputElement",
    "Element", "SVGElement", "Event", "CustomEvent", "MouseEvent", "KeyboardEvent",
    "MutationObserver", "ResizeObserver", "getComputedStyle", "IS_REACT_ACT_ENVIRONMENT",
  ]
  const prev = new Map<string, unknown>()
  for (const k of keys) prev.set(k, g[k])
  const restore = () => { for (const [k, v] of prev.entries()) g[k] = v }
  activeDomRestore = restore

  const { doc, win } = createMinimalDom(innerWidth)
  g.window = win
  g.document = doc
  g.Node = win.Node
  g.NodeFilter = win.NodeFilter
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

// ============================================================================
// Fixtures & Helpers
// ============================================================================
function collectLeafEntries(obj: Record<string, unknown>, prefix = ""): Array<[string, string]> {
  const entries: Array<[string, string]> = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      entries.push(...collectLeafEntries(v as Record<string, unknown>, next))
    } else {
      entries.push([next, String(v ?? "")])
    }
  }
  return entries.sort((a, b) => a[0].localeCompare(b[0]))
}

function listSrcFiles(dir: string): string[] {
  const out: string[] = []
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry)
    const st = statSync(full)
    if (st.isDirectory()) out.push(...listSrcFiles(full))
    else if (/\.(ts|tsx)$/.test(entry)) out.push(full)
  }
  return out
}

function makeStubClient() {
  return {
    resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
    listFileTree: async () => ({ entries: [] }),
    searchFiles: async () => [],
    getJobOutput: async () => ({ output: "ok" }),
    previewWorkspaceFile: async () => ({ kind: "text", content: "" }),
    getHarnessTaskDocs: async () => ({ docs: [], packageDir: null }),
    getHarnessTaskExplain: async () => null,
  } as never
}

function makeEmptyOverviewProps(overrides: Partial<SessionOverviewCardProps> = {}): SessionOverviewCardProps {
  return {
    modifiedFiles: [],
    deliverables: [],
    agents: null,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    harnessOverview: null,
    pendingItems: [],
    syncConflicts: [],
    turns: [],
    availableSkills: [],
    citationsByTurn: {},
    datasets: [],
    onOpenTarget: () => {},
    onOpenFile: () => {},
    onOpenControlPlane: () => {},
    ...overrides,
  }
}

function makeSidePanelProps(overrides: Partial<SidePanelHostProps> = {}): SidePanelHostProps {
  return {
    open: true,
    activeTarget: "changes",
    onSelectTarget: () => {},
    onClose: () => {},
    width: 420,
    maxWidth: 1040,
    onResizeWidth: () => {},
    client: makeStubClient(),
    sessionId: "sess-1",
    connected: true,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    agents: {
      subagentTotal: 1,
      subagentRunning: 1,
      teamTotal: 0,
      teamRunning: 0,
      workerTotal: 1,
      workerRunning: 1,
      activities: [
        {
          id: "worker-alpha",
          kind: "worker",
          label: "UI Slimmer Worker",
          role: "frontend",
          status: "running",
          runtimeType: "ai4j-sdk",
          durationMs: 12_500,
          summary: "Refactoring right side panel host",
          outputPreview: "tsc --noEmit: 0 errors",
        },
      ],
    },
    deliverables: [],
    selectedDeliverable: null,
    onSelectDeliverable: () => {},
    previewFile: null,
    modifiedFiles: [],
    onOpenFile: () => {},
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    onKillJob: () => {},
    onRefreshJobs: () => {},
    ...overrides,
  }
}

const SAMPLE_APPROVAL_LOCAL: IcebergInboxItem = {
  id: "local::ws1::approval::sub-1",
  category: "approval",
  source: "local",
  workspacePath: "/ws/ai4j-sdk",
  workspaceName: "ai4j-sdk",
  taskId: "task_1",
  submissionId: "sub-1",
  title: "Approve TP-M1-03 side panel submission",
  summary: "All unit tests and typecheck passed",
  status: "IN_REVIEW",
  updatedAtEpochMs: Date.now() - 30_000,
}

const SAMPLE_DECISION_OTHER_WS: IcebergInboxItem = {
  id: "local::ws2::decision::dec-9",
  category: "decision",
  source: "local",
  workspacePath: "/ws/other-repo",
  workspaceName: "other-repo",
  decisionId: "dec-9",
  title: "Adopt SQLite WAL mode",
  summary: "Cross-workspace architecture decision",
  status: "PROPOSED",
  updatedAtEpochMs: Date.now() - 60_000,
}

const SAMPLE_ESCALATION_LOCAL: IcebergInboxItem = {
  id: "local::ws1::escalation::esc-2",
  category: "escalation",
  source: "local",
  workspacePath: "/ws/ai4j-sdk",
  workspaceName: "ai4j-sdk",
  escalationId: "esc-2",
  title: "Select default side panel width?",
  options: ["420px", "480px"],
  recommendedOption: "420px",
  status: "OPEN",
  updatedAtEpochMs: Date.now() - 10_000,
}

const SAMPLE_SYNC_CONFLICT: AsyncSyncConflictItem = {
  id: "conflict-epoch-1",
  code: "EPOCH_FENCED",
  title: "Remote ledger epoch advanced while offline",
  summary: "Writer epoch 7 fenced local epoch 6 on task_1",
  workspacePath: "/ws/ai4j-sdk",
  workspaceName: "ai4j-sdk",
  taskId: "task_1",
  localBranch: "feature/side-panel",
  remoteBranch: "origin/main",
  centerName: "Prod Hub",
  occurredAtEpochMs: Date.now() - 5_000,
}

// ============================================================================
// TP-M1-03 Exit Gate Suite
// ============================================================================
describe("TP-M1-03: Gemini-style SessionOverviewCard, SidePanelHost & AsyncDecisionList", () => {
  test("Deleted legacy files: all 6 files removed and zero imports exist anywhere in src/", () => {
    for (const rel of DELETED_LEGACY_FILES) {
      const fullPath = resolve(SRC_ROOT, rel)
      expect(existsSync(fullPath), `${rel} must be deleted`).toBe(false)
    }

    const srcFiles = listSrcFiles(SRC_ROOT)
    const danglingImports: string[] = []
    for (const file of srcFiles) {
      const content = readFileSync(file, "utf8")
      for (const stem of DELETED_MODULE_STEMS) {
        const importRe = new RegExp(`(?:from|import)\\s*["'][^"']*\\b${stem}\\b["']`)
        if (importRe.test(content)) danglingImports.push(`${file} imports ${stem}`)
      }
    }
    expect(danglingImports).toEqual([])
  })

  test("i18n parity & pure-layer contract: overviewPanelZh/En 1:1 parity, zero %/ETA/price/forbidden terms, pure helper layering", () => {
    const zhEntries = collectLeafEntries(overviewPanelZh as unknown as Record<string, unknown>)
    const enEntries = collectLeafEntries(overviewPanelEn as unknown as Record<string, unknown>)
    expect(zhEntries.map(([k]) => k)).toEqual(enEntries.map(([k]) => k))
    expect(zhEntries.length).toBeGreaterThan(40)

    for (const [key, val] of [...zhEntries, ...enEntries]) {
      expect(val.trim().length, `empty locale value for ${key}`).toBeGreaterThan(0)
      expect(val, `${key} must not contain %`).not.toContain("%")
      expect(val, `${key} must not contain ETA`).not.toMatch(/\bETA\b/i)
      expect(val, `${key} must not contain currency/price`).not.toMatch(/[$¥€]\s*\d/)
      for (const term of FORBIDDEN_JARGON) {
        expect(val, `${key} must not contain forbidden term ${term}`).not.toContain(term)
      }
    }

    const helperSrc = readFileSync(resolve(SRC_ROOT, "lib/workbenchOverview.ts"), "utf8")
    expect(helperSrc).not.toMatch(/from\s+["']@\/components\//)
    expect(helperSrc).not.toMatch(/from\s+["']@\/App["']/)
    expect(normalizeSidePanelTarget("overview")).toBe("changes")
    expect(normalizeSidePanelTarget("harness")).toBe("task")
    expect(normalizeSidePanelTarget("worker")).toBe("worker")
    expect(computeDiffTotals([{ path: "a.ts", added: 12, removed: 4 }, { path: "b.ts", added: 3, removed: 1 }])).toEqual({
      fileCount: 2,
      added: 15,
      removed: 5,
    })
    expect(matchesWorkspacePath("G:\\repo\\ai4j-sdk", "g:/repo/ai4j-sdk")).toBe(true)
    expect(matchesWorkspacePath("/ws/a", "/ws/b")).toBe(false)
  })

  test("SessionOverviewCard: renders top 4 quick entries, hides all empty sections, and pins pending decisions at top with honest real counts", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      // 1) Empty session: top 4 quick entries visible; all collapsible sections & pending section hidden
      const emptyHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SessionOverviewCard {...makeEmptyOverviewProps()} />
        </I18nextProvider>,
      )
      expect(emptyHtml).toContain('data-testid="session-overview-card"')
      expect(emptyHtml).toContain('data-testid="overview-quick-grid"')
      expect(emptyHtml).toContain('data-testid="overview-quick-review"')
      expect(emptyHtml).toContain('data-testid="overview-quick-files"')
      expect(emptyHtml).toContain('data-testid="overview-quick-preview"')
      expect(emptyHtml).toContain('data-testid="overview-quick-control-plane"')
      expect(emptyHtml).toContain("变更审查")
      expect(emptyHtml).toContain("文件")
      expect(emptyHtml).toContain("终端 / 预览")
      expect(emptyHtml).toContain("高级控制台")

      expect(emptyHtml).not.toContain('data-testid="overview-pending-section"')
      expect(emptyHtml).not.toContain('data-testid="overview-review-diff-stat"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-workers"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-jobs"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-deliverables"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-files"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-tasks"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-skills-knowledge"')

      // 2) Populated session: pending decisions pinned ABOVE quick grid; all 6 collapsible sections render honest real counts
      const turns: ChatTurn[] = [
        {
          id: "t-user-1",
          role: "user",
          text: "/review check side panel",
          tools: [],
          timeline: [],
        } as unknown as ChatTurn,
        {
          id: "t-asst-1",
          role: "assistant",
          text: "Checked.",
          tools: [
            { id: "tool-skill-1", rawName: "skill:frontend-design", verb: "skill", target: "frontend-design" },
          ],
          timeline: [],
        } as unknown as ChatTurn,
      ]
      const citation: KnowledgeCitationItem = {
        citationId: "S1",
        datasetId: "ds-1",
        documentId: "doc-1",
        chunkId: "chk-1",
        sourceName: "ui-blueprint.md",
        snippet: "D28 overview index card",
        scope: "LOCAL",
      }
      const populatedProps = makeEmptyOverviewProps({
        pendingItems: [SAMPLE_APPROVAL_LOCAL],
        syncConflicts: [SAMPLE_SYNC_CONFLICT],
        modifiedFiles: [
          { path: "src/components/workbench/SessionOverviewCard.tsx", added: 251, removed: 0 },
          { path: "src/App.tsx", added: 18, removed: 43 },
        ],
        deliverables: [
          { id: "deliv-html", title: "Release Preview Report", path: "reports/preview.html", kind: "html", extension: "html" } as DeliverableItem,
        ],
        agents: {
          subagentTotal: 1,
          subagentRunning: 1,
          teamTotal: 0,
          teamRunning: 0,
          workerTotal: 1,
          workerRunning: 1,
          activities: [
            { id: "w-1", kind: "worker", label: "Panel Builder", status: "running", durationMs: 4200 },
          ],
        } as AgentsSnapshot,
        jobs: {
          runningCount: 1,
          totalCount: 1,
          jobs: [{ jobId: "job-1", command: "bun test tests/", status: "running", durationMs: 3200 } as BackgroundJobItem],
        } as JobsSnapshot,
        harnessOverview: {
          tasks: [{ taskId: "task_b00a", title: "TP-M1-03 Side Panel", status: "ACTIVE" }],
          evidence: [{ evidenceId: "ev-1", taskId: "task_b00a", kind: "test", summary: "ok" }],
        } as unknown as HarnessOverview,
        turns,
        availableSkills: [{ name: "review", description: "Code review" } as never],
        citationsByTurn: { "t-asst-1": [citation] },
        datasets: [{ id: "ds-1", name: "Architecture Docs" } as never],
      })

      const fullHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SessionOverviewCard {...populatedProps} />
        </I18nextProvider>,
      )

      // Pending pinned BEFORE quick grid
      const pendingIdx = fullHtml.indexOf('data-testid="overview-pending-section"')
      const quickIdx = fullHtml.indexOf('data-testid="overview-quick-grid"')
      expect(pendingIdx).toBeGreaterThan(-1)
      expect(quickIdx).toBeGreaterThan(pendingIdx)
      expect(fullHtml).toContain("EPOCH_FENCED")
      expect(fullHtml).toContain("Approve TP-M1-03 side panel submission")

      // Real diff totals on Review quick entry (+269 -43, 2 files)
      expect(fullHtml).toContain('data-testid="overview-review-diff-stat"')
      expect(fullHtml).toContain("+269")
      expect(fullHtml).toContain("-43")

      // All populated collapsible groups rendered with real counts
      expect(fullHtml).toContain('data-testid="overview-section-workers"')
      expect(fullHtml).toContain('data-testid="overview-section-jobs"')
      expect(fullHtml).toContain('data-testid="overview-section-deliverables"')
      expect(fullHtml).toContain('data-testid="overview-section-files"')
      expect(fullHtml).toContain('data-testid="overview-section-tasks"')
      expect(fullHtml).toContain('data-testid="overview-section-skills-knowledge"')
      expect(fullHtml).toContain("HTML")
      expect(fullHtml).toContain("/review")
      expect(fullHtml).toContain("/frontend-design")
      expect(fullHtml).toContain("ui-blueprint.md")

      // Honest status: zero %, zero ETA, zero prices, zero forbidden jargon
      expect(fullHtml).not.toMatch(/\b\d{1,3}%/)
      expect(fullHtml).not.toMatch(/\bETA\b/i)
      expect(fullHtml).not.toMatch(/[$¥€]\s*\d/)
      for (const term of FORBIDDEN_JARGON) {
        expect(fullHtml).not.toContain(term)
      }

      // Pure derivation helpers sanity
      expect(deriveSessionSkillsUsed(turns, [{ name: "review" } as never]).map((s) => s.name)).toEqual(["review", "frontend-design"])
      expect(deriveSessionKnowledgeCitations({ "t-asst-1": [citation] }, [{ id: "ds-1", name: "Architecture Docs" } as never])[0].datasetName).toBe("Architecture Docs")

      // Interactive clicks on top 4 quick entries + pending CTA
      const openedTargets: SidePanelTarget[] = []
      let controlPlaneOpened = 0
      let closedCount = 0
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <SessionOverviewCard
              {...populatedProps}
              onOpenTarget={(tgt) => openedTargets.push(tgt)}
              onOpenControlPlane={() => { controlPlaneOpened += 1 }}
              onClose={() => { closedCount += 1 }}
            />
          </I18nextProvider>,
        )
        await clickNode(container.querySelector('[data-testid="overview-quick-review"]'))
        await clickNode(container.querySelector('[data-testid="overview-quick-files"]'))
        await clickNode(container.querySelector('[data-testid="overview-quick-preview"]'))
        await clickNode(container.querySelector('[data-testid="overview-pending-open-btn"]'))
        await clickNode(container.querySelector('[data-testid="overview-quick-control-plane"]'))
      })
      expect(openedTargets).toEqual(["changes", "files", "preview", "decisions"])
      expect(controlPlaneOpened).toBe(1)
      expect(closedCount).toBe(5)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("AsyncDecisionList: one-click adopt/reject/EPOCH_FENCED conflict actions, workspace vs cross-ledger filter, and zero sync noise for pure-local projects", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // 1) Pure-local project: ZERO sync noise (no sync-conflict-section, no remote badge, no EPOCH_FENCED)
      const pureLocalHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <AsyncDecisionList
            items={[SAMPLE_APPROVAL_LOCAL]}
            syncConflicts={[]}
            activeWorkspacePath="/ws/ai4j-sdk"
            hasRemoteCenter={false}
            onApproveItem={() => {}}
            onRejectItem={() => {}}
            onAnswerEscalation={() => {}}
            onResolveDecision={() => {}}
          />
        </I18nextProvider>,
      )
      expect(pureLocalHtml).toContain('data-testid="async-decision-list"')
      expect(pureLocalHtml).toContain(`data-testid="decision-item-${SAMPLE_APPROVAL_LOCAL.id}"`)
      expect(pureLocalHtml).not.toContain('data-testid="sync-conflict-section"')
      expect(pureLocalHtml).not.toContain('data-testid="decision-remote-badge"')
      expect(pureLocalHtml).not.toContain("EPOCH_FENCED")
      expect(pureLocalHtml).not.toContain("Sync Conflict")

      // 2) Interactive test: workspace vs cross-ledger filter + one-click callbacks for adopt, reject, escalation, decision & EPOCH_FENCED conflict
      const approved: string[] = []
      const rejected: Array<{ id: string; reason: string }> = []
      const answered: Array<{ id: string; answer: string }> = []
      const resolvedDecisions: Array<{ id: string; status: string }> = []
      const resolvedConflicts: Array<{ id: string; resolution: SyncConflictResolution }> = []

      const baseDecisionProps: AsyncDecisionListProps = {
        items: [SAMPLE_APPROVAL_LOCAL, SAMPLE_ESCALATION_LOCAL, SAMPLE_DECISION_OTHER_WS],
        syncConflicts: [SAMPLE_SYNC_CONFLICT],
        activeWorkspacePath: "/ws/ai4j-sdk",
        hasRemoteCenter: true,
        defaultScope: "workspace",
        onApproveItem: (item) => { approved.push(item.id) },
        onRejectItem: (item, reason) => { rejected.push({ id: item.id, reason }) },
        onAnswerEscalation: (item, answer) => { answered.push({ id: item.id, answer }) },
        onResolveDecision: (item, status) => { resolvedDecisions.push({ id: item.id, status }) },
        onResolveConflict: (conflict, resolution) => { resolvedConflicts.push({ id: conflict.id, resolution }) },
      }

      await withMinimalDom(async ({ doc, container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <AsyncDecisionList {...baseDecisionProps} />
          </I18nextProvider>,
        )

        // Default workspace scope includes local items + local conflict, excludes other-repo decision
        expect(container.querySelector('[data-testid="sync-conflict-section"]')).not.toBeNull()
        expect(container.querySelector(`[data-testid="sync-conflict-${SAMPLE_SYNC_CONFLICT.id}"]`)).not.toBeNull()
        expect(container.querySelector(`[data-testid="decision-item-${SAMPLE_APPROVAL_LOCAL.id}"]`)).not.toBeNull()
        expect(container.querySelector(`[data-testid="decision-item-${SAMPLE_DECISION_OTHER_WS.id}"]`)).toBeNull()

        // Destructive adopt-remote opens controlled Radix Dialog before mutating; keep-local & branch-resolve trigger directly
        await clickNode(container.querySelector(`[data-testid="conflict-adopt-remote-${SAMPLE_SYNC_CONFLICT.id}"]`))
        const confirmAdopt = doc.querySelector('[data-testid="conflict-adopt-confirm"]')
        expect(confirmAdopt).not.toBeNull()
        await clickNode(confirmAdopt)
        await clickNode(container.querySelector(`[data-testid="conflict-keep-local-${SAMPLE_SYNC_CONFLICT.id}"]`))
        await clickNode(container.querySelector(`[data-testid="conflict-branch-resolve-${SAMPLE_SYNC_CONFLICT.id}"]`))

        // One-click approval adopt & reject + escalation recommended option submit
        await clickNode(container.querySelector(`[data-testid="decision-adopt-${SAMPLE_APPROVAL_LOCAL.id}"]`))
        await clickNode(container.querySelector(`[data-testid="decision-reject-${SAMPLE_APPROVAL_LOCAL.id}"]`))
        await clickNode(container.querySelector(`[data-testid="decision-adopt-${SAMPLE_ESCALATION_LOCAL.id}"]`))

        // Switch scope to cross-ledger ("all") -> other-repo decision becomes visible & actionable
        await clickNode(container.querySelector('[data-testid="decisions-scope-all"]'))
        expect(container.querySelector(`[data-testid="decision-item-${SAMPLE_DECISION_OTHER_WS.id}"]`)).not.toBeNull()
        await clickNode(container.querySelector(`[data-testid="decision-adopt-${SAMPLE_DECISION_OTHER_WS.id}"]`))
        await clickNode(container.querySelector(`[data-testid="decision-reject-${SAMPLE_DECISION_OTHER_WS.id}"]`))

        // Switch back to workspace scope -> other-repo hidden again
        await clickNode(container.querySelector('[data-testid="decisions-scope-workspace"]'))
        expect(container.querySelector(`[data-testid="decision-item-${SAMPLE_DECISION_OTHER_WS.id}"]`)).toBeNull()
      })

      expect(resolvedConflicts).toEqual([
        { id: "conflict-epoch-1", resolution: "adopt-remote" },
        { id: "conflict-epoch-1", resolution: "keep-local" },
        { id: "conflict-epoch-1", resolution: "branch-resolve" },
      ])
      expect(approved).toEqual([SAMPLE_APPROVAL_LOCAL.id])
      expect(rejected.length).toBe(1)
      expect(rejected[0].id).toBe(SAMPLE_APPROVAL_LOCAL.id)
      expect(answered).toEqual([{ id: SAMPLE_ESCALATION_LOCAL.id, answer: "420px" }])
      expect(resolvedDecisions).toEqual([
        { id: SAMPLE_DECISION_OTHER_WS.id, status: "ACCEPTED" },
        { id: SAMPLE_DECISION_OTHER_WS.id, status: "REJECTED" },
      ])
      expect(isSyncConflictInboxItem({ ...SAMPLE_APPROVAL_LOCAL, blockedReason: "EPOCH_FENCED by remote" })).toBe(true)
      expect(isSyncConflictInboxItem(SAMPLE_APPROVAL_LOCAL)).toBe(false)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("SidePanelHost: defaults collapsed, switches across all targets, supports wide toggle, D17 auto-slide-out, and preserves SideQuestion + ConversationMinimap", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // 1) Defaults collapsed when open=false
      const closedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <SidePanelHost {...makeSidePanelProps({ open: false })} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(closedHtml).toBe("")

      // 2) Target switching across all required targets
      const targets: SidePanelTarget[] = [
        "changes", "files", "preview", "deliverables", "task",
        "jobs", "decisions", "side-question", "worker",
      ]
      const decisionsProps: AsyncDecisionListProps = {
        items: [SAMPLE_APPROVAL_LOCAL],
        syncConflicts: [],
        activeWorkspacePath: "/ws/ai4j-sdk",
        onApproveItem: () => {},
        onRejectItem: () => {},
        onAnswerEscalation: () => {},
        onResolveDecision: () => {},
      }
      for (const tgt of targets) {
        const html = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <SidePanelHost
                {...makeSidePanelProps({
                  activeTarget: tgt,
                  decisionsProps,
                  selectedWorkerId: "worker-alpha",
                })}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )
        expect(html).toContain('data-testid="side-panel-host"')
        expect(html).toContain(`data-side-panel-target="${tgt}"`)
        expect(html).toContain('data-testid="side-panel-wide-toggle"')
        expect(html).toContain('data-testid="side-panel-close-btn"')
        if (tgt === "decisions") expect(html).toContain('data-testid="async-decision-list"')
        if (tgt === "worker") {
          expect(html).toContain('data-testid="side-panel-worker-slot"')
          expect(html).toContain("UI Slimmer Worker")
        }
        if (tgt === "side-question") expect(html.length).toBeGreaterThan(200)
      }

      // 3) Interactive wide-screen toggle (side-panel-wide-toggle)
      const wideEvents: boolean[] = []
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <SidePanelHost
                {...makeSidePanelProps({
                  activeTarget: "changes",
                  width: 420,
                  onWideChange: (next) => wideEvents.push(next),
                })}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )
        const hostBefore = container.querySelector('[data-testid="side-panel-host"]')
        expect(hostBefore?.getAttribute("data-side-panel-wide")).toBe("false")
        expect(hostBefore?.style?.width).toBe("420px")

        await clickNode(container.querySelector('[data-testid="side-panel-wide-toggle"]'))
        const hostAfter = container.querySelector('[data-testid="side-panel-host"]')
        expect(hostAfter?.getAttribute("data-side-panel-wide")).toBe("true")
        // Maximized = borderless full-width focus workspace (no inline width, no dark backdrop) + floating mini composer
        expect(hostAfter?.getAttribute("data-side-panel-focus")).toBe("true")
        expect(String(hostAfter?.style?.width ?? "")).toBe("")
        expect(container.querySelector('[data-side-panel-backdrop="true"]')).toBeNull()
        expect(container.querySelector('[data-testid="floating-mini-composer"]')).not.toBeNull()

        await clickNode(container.querySelector('[data-testid="side-panel-wide-toggle"]'))
        expect(container.querySelector('[data-testid="side-panel-host"]')?.getAttribute("data-side-panel-wide")).toBe("false")
      })
      expect(wideEvents).toEqual([true, false])

      // 4) D17 Auto-slide-out behavior: pure detection + mounted SidePanelHost effect
      const htmlDeliv = { id: "d-html-1", title: "Dashboard", path: "out/dashboard.html", kind: "html", extension: "html" } as DeliverableItem
      const txtDeliv = { id: "d-txt-1", title: "Notes", path: "out/notes.txt", kind: "file", extension: "txt" } as DeliverableItem
      expect(isHtmlDeliverable(htmlDeliv)).toBe(true)
      expect(isHtmlDeliverable(txtDeliv)).toBe(false)

      const snap0 = createAutoRevealSnapshot([], [])
      expect(detectAutoRevealTarget(snap0, [txtDeliv], [])).toBeNull()
      expect(detectAutoRevealTarget(snap0, [htmlDeliv], [])).toEqual({ target: "deliverables", deliverable: htmlDeliv })
      expect(detectAutoRevealTarget(snap0, [], [{ path: "src/App.tsx", added: 5, removed: 2 }])).toEqual({ target: "changes" })

      const autoReveals: Array<{ target: string; deliverableId?: string }> = []
      const selectedDeliverables: string[] = []
      await withMinimalDom(async ({ mount }) => {
        const base = makeSidePanelProps({
          open: false,
          sessionId: "sess-d17",
          deliverables: [],
          modifiedFiles: [],
          onSelectDeliverable: (d) => { if (d) selectedDeliverables.push(d.id) },
          onAutoReveal: (target, d) => { autoReveals.push({ target, deliverableId: d?.id }) },
        })
        const root = await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <SidePanelHost {...base} />
            </TooltipProvider>
          </I18nextProvider>,
        )
        // Non-HTML deliverable should NOT auto-reveal
        await act(async () => {
          root.render(
            <I18nextProvider i18n={i18n}>
              <TooltipProvider>
                <SidePanelHost {...base} deliverables={[txtDeliv]} />
              </TooltipProvider>
            </I18nextProvider>,
          )
        })
        expect(autoReveals).toEqual([])

        // New HTML deliverable triggers D17 auto-reveal -> deliverables
        await act(async () => {
          root.render(
            <I18nextProvider i18n={i18n}>
              <TooltipProvider>
                <SidePanelHost {...base} deliverables={[txtDeliv, htmlDeliv]} />
              </TooltipProvider>
            </I18nextProvider>,
          )
        })
        expect(autoReveals).toEqual([{ target: "deliverables", deliverableId: "d-html-1" }])
        expect(selectedDeliverables).toEqual(["d-html-1"])

        // New code diff triggers D17 auto-reveal -> changes
        await act(async () => {
          root.render(
            <I18nextProvider i18n={i18n}>
              <TooltipProvider>
                <SidePanelHost
                  {...base}
                  deliverables={[txtDeliv, htmlDeliv]}
                  modifiedFiles={[{ path: "src/App.tsx", added: 10, removed: 4 }]}
                />
              </TooltipProvider>
            </I18nextProvider>,
          )
        })
        expect(autoReveals).toEqual([
          { target: "deliverables", deliverableId: "d-html-1" },
          { target: "changes", deliverableId: undefined },
        ])

        // Switching session with pre-existing diff must NOT falsely auto-reveal
        await act(async () => {
          root.render(
            <I18nextProvider i18n={i18n}>
              <TooltipProvider>
                <SidePanelHost
                  {...base}
                  sessionId="sess-other"
                  deliverables={[{ ...htmlDeliv, id: "d-hist-html" }]}
                  modifiedFiles={[{ path: "src/other.ts", added: 1, removed: 0 }]}
                />
              </TooltipProvider>
            </I18nextProvider>,
          )
        })
        expect(autoReveals.length).toBe(2)
      })

      // 5) SideQuestionPanel & ConversationMinimap preserved intact in App & ChatMessageStream
      const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
      const streamSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/ChatMessageStream.tsx"), "utf8")
      const hostSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/SidePanelHost.tsx"), "utf8")
      expect(hostSrc).toContain("SideQuestionPanel")
      expect(appSrc).toContain("sideQuestionTurns={conv.sideQuestionTurns}")
      expect(appSrc).toContain("minimapTurnPairs={conv.minimapTurnPairs}")
      expect(streamSrc).toContain("<ConversationMinimap")

      // 6) WorkbenchHeader [📄] pending dot reflects ambientPendingCount cleanly
      const hdrProps = {
        navPage: "workbench",
        workbenchTab: "chat",
        showWorkbenchTabs: false,
        isEmptyLanding: false,
        isMobileViewport: false,
        isMac: false,
        workspaceName: "ai4j-sdk",
        activeWorkspacePath: "/ws/ai4j-sdk",
        sessionTitle: "Side panel check",
        hasPairedDeviceToken: false,
        modeInfo: { label: "Standard", desc: "", icon: null },
        agentsSnapshot: null,
        jobs: { jobs: [], runningCount: 0, totalCount: 0 },
        files: [],
        deliverables: [],
        activeGoal: null,
        enabledPluginCount: 0,
        turnsCount: 1,
        trajectoryCount: 0,
        pluginConversationViews: [],
        rightDockOpen: false,
        rightDockTab: "changes",
        daemonReconnect: null,
        connectError: null,
        ambientPendingCount: 2,
        overviewCardSlot: <SessionOverviewCard {...makeEmptyOverviewProps({ pendingItems: [SAMPLE_APPROVAL_LOCAL] })} />,
        onOpenMobileDrawer: () => {},
        onSelectNavPage: () => {},
        onSelectWorkbenchTab: () => {},
        onOpenRightDockTab: () => {},
        onOpenControlPlane: () => {},
        onToggleRightDock: () => {},
        onReconnectDaemon: () => {},
        onExportMarkdown: () => {},
        onOpenCommandPalette: () => {},
        onUndo: () => {},
      } as WorkbenchHeaderProps
      const hdrHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader {...hdrProps} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(hdrHtml).toContain('data-testid="header-overview-btn"')
      expect(hdrHtml).toContain('data-testid="header-overview-pending-dot"')
      expect(hdrHtml).toContain('data-testid="header-side-panel-btn"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("F1 & N1 regression: TaskInspectDrawerPane preserves initialTab='docs' across mount effects and loads getHarnessTaskDocs; HarnessWorkBoardTab Dialog includes sr-only DialogTitle", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const docCalls: string[] = []
      const docsClient = {
        getHarnessTaskDocs: async (taskId: string) => {
          docCalls.push(taskId)
          return {
            taskId,
            packageDir: "/ws/ai4j-sdk/harness/tasks/task_docs_1",
            docs: [
              {
                name: "task_plan.md",
                relativePath: "task_plan.md",
                kind: "markdown",
                content: "# TP-M1-03 Execution Plan\nVerify docs tab stays active.",
              },
            ],
          }
        },
        explainEntity: async () => ({ explanation: { blocked: false, summary: "clear" } }),
      } as never
      const overview = {
        tasks: [{ taskId: "task_docs_1", title: "Inspectable Task Docs", status: "ACTIVE" }],
        executions: [],
        submissions: [],
        executionReviews: [],
        consents: [],
        evidence: [],
      } as unknown as HarnessOverview

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TaskInspectDrawerPane
              client={docsClient}
              overview={overview}
              selectedTaskId="task_docs_1"
              activeWorkspacePath="/ws/ai4j-sdk"
              initialTab="docs"
              onSelectTaskId={() => {}}
              onRefresh={() => {}}
            />
          </I18nextProvider>,
        )
        // Flush async getHarnessTaskDocs resolution
        await act(async () => {
          await Promise.resolve()
          await new Promise((r) => setTimeout(r, 15))
        })
        expect(docCalls).toEqual(["task_docs_1"])
        expect(container.textContent).toContain("task_plan.md")
        expect(container.textContent).toContain("Verify docs tab stays active.")
      })

      // N1: Radix DialogContent in HarnessWorkBoardTab includes accessible DialogTitle
      const boardSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/HarnessWorkBoardTab.tsx"), "utf8")
      expect(boardSrc).toContain('<DialogTitle className="sr-only">')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("F2 regression: mergeInboxItems preserves local items alongside globalInbox and AsyncDecisionList auto-switches to 'all' when active workspace has 0 items", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // 1) Pure merge retains localMicroCards even when globalInbox is non-empty and deduplicates identical entries
      const dupApproval = { ...SAMPLE_APPROVAL_LOCAL, id: "global::ws1::approval::sub-1" }
      const merged = mergeInboxItems([SAMPLE_APPROVAL_LOCAL, SAMPLE_ESCALATION_LOCAL], [dupApproval, SAMPLE_DECISION_OTHER_WS])
      expect(merged.length).toBe(3)
      expect(merged.some((it) => it.escalationId === "esc-2")).toBe(true)
      expect(merged.some((it) => it.decisionId === "dec-9")).toBe(true)
      expect(merged.filter((it) => it.submissionId === "sub-1").length).toBe(1)

      // 2) Mounted AsyncDecisionList with 0 items in activeWorkspacePath and 1 item in another workspace -> displays item immediately
      const makeListProps = (items: IcebergInboxItem[]): AsyncDecisionListProps => ({
        items,
        syncConflicts: [],
        activeWorkspacePath: "/ws/ai4j-sdk",
        defaultScope: "workspace",
        onApproveItem: () => {},
        onRejectItem: () => {},
        onAnswerEscalation: () => {},
        onResolveDecision: () => {},
      })

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <AsyncDecisionList {...makeListProps([SAMPLE_DECISION_OTHER_WS])} />
          </I18nextProvider>,
        )
        expect(container.querySelector(`[data-testid="decision-item-${SAMPLE_DECISION_OTHER_WS.id}"]`)).not.toBeNull()
        expect(container.textContent).toContain("Adopt SQLite WAL mode")
        expect(container.textContent).not.toContain("No pending decisions")

        // Explicit click on workspace scope is respected (does not fight user choice)
        await clickNode(container.querySelector('[data-testid="decisions-scope-workspace"]'))
        expect(container.querySelector(`[data-testid="decision-item-${SAMPLE_DECISION_OTHER_WS.id}"]`)).toBeNull()
        expect(container.textContent).toContain("No pending decisions")
      })

      // 3) Async hydration from [] -> [SAMPLE_DECISION_OTHER_WS] auto-selects "all"
      await withMinimalDom(async ({ container, mount }) => {
        const root = await mount(
          <I18nextProvider i18n={i18n}>
            <AsyncDecisionList {...makeListProps([])} />
          </I18nextProvider>,
        )
        expect(container.textContent).toContain("No pending decisions")
        await act(async () => {
          root.render(
            <I18nextProvider i18n={i18n}>
              <AsyncDecisionList {...makeListProps([SAMPLE_DECISION_OTHER_WS])} />
            </I18nextProvider>,
          )
        })
        expect(container.querySelector(`[data-testid="decision-item-${SAMPLE_DECISION_OTHER_WS.id}"]`)).not.toBeNull()
      })

      // 4) SessionOverviewCard opens decisions in "all" scope when clicking pinned pending CTA
      const requestedScopes: Array<"workspace" | "all"> = []
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <SessionOverviewCard
              {...makeEmptyOverviewProps({
                pendingItems: [SAMPLE_DECISION_OTHER_WS],
                onOpenDecisions: (sc) => requestedScopes.push(sc),
              })}
            />
          </I18nextProvider>,
        )
        await clickNode(container.querySelector('[data-testid="overview-pending-open-btn"]'))
      })
      expect(requestedScopes).toEqual(["all"])
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("F3 & N2 regression: EPOCH_FENCED conflict card retains Inspect Task & Control Plane buttons, executes real resolution wiring in both SidePanelHost and AppSecondaryViews, and Overview wires job inspect + skills capabilities", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // 1) Mounted AsyncDecisionList conflict card retains Inspect Task + Open Control Plane & disables resolution buttons when onResolveConflict omitted
      const inspected: Array<{ taskId: string; source: string }> = []
      let controlPlaneClicks = 0
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <AsyncDecisionList
              items={[]}
              syncConflicts={[SAMPLE_SYNC_CONFLICT]}
              activeWorkspacePath="/ws/ai4j-sdk"
              hasRemoteCenter={true}
              onInspectTask={(target) => inspected.push({ taskId: target.taskId, source: target.source })}
              onOpenControlPlane={() => { controlPlaneClicks += 1 }}
              onApproveItem={() => {}}
              onRejectItem={() => {}}
              onAnswerEscalation={() => {}}
              onResolveDecision={() => {}}
            />
          </I18nextProvider>,
        )
        const inspectBtn = container.querySelector(`[data-testid="conflict-inspect-${SAMPLE_SYNC_CONFLICT.id}"]`)
        const cpBtn = container.querySelector(`[data-testid="conflict-control-plane-${SAMPLE_SYNC_CONFLICT.id}"]`)
        const adoptBtn = container.querySelector(`[data-testid="conflict-adopt-remote-${SAMPLE_SYNC_CONFLICT.id}"]`)
        const keepBtn = container.querySelector(`[data-testid="conflict-keep-local-${SAMPLE_SYNC_CONFLICT.id}"]`)
        const branchBtn = container.querySelector(`[data-testid="conflict-branch-resolve-${SAMPLE_SYNC_CONFLICT.id}"]`)
        expect(inspectBtn).not.toBeNull()
        expect(cpBtn).not.toBeNull()
        expect(adoptBtn?.hasAttribute("disabled") || Boolean(getReactProps(adoptBtn!).disabled)).toBe(true)
        expect(keepBtn?.hasAttribute("disabled") || Boolean(getReactProps(keepBtn!).disabled)).toBe(true)
        expect(branchBtn?.hasAttribute("disabled") || Boolean(getReactProps(branchBtn!).disabled)).toBe(true)

        await clickNode(inspectBtn)
        await clickNode(cpBtn)
      })
      expect(inspected).toEqual([{ taskId: "task_1", source: "center" }])
      expect(controlPlaneClicks).toBe(1)

      // 2) Pure executeSyncConflictResolution verifies branch-resolve (git & non-git fallback), adopt-remote, and keep-local
      expect(buildConflictBranchName(SAMPLE_SYNC_CONFLICT)).toBe("resolve/task_1")
      const events: string[] = []
      const msgs = {
        branchCreated: (b: string) => `branch:${b}`,
        branchFallback: "fallback:non-git",
        adoptedRemote: "toast:adopted-remote",
        keptLocal: "toast:kept-local",
      }
      const resBranch = await executeSyncConflictResolution(SAMPLE_SYNC_CONFLICT, "branch-resolve", {
        gitClient: {
          getGitState: async () => ({ isGitRepo: true }),
          createWorktree: async (branch, base) => { events.push(`worktree:${branch}:${base}`); return { worktree: { branch } } },
          checkoutBranch: async (branch) => { events.push(`checkout:${branch}`); return { checkedOut: branch } },
        },
        refreshAll: async () => { events.push("refresh") },
        openControlPlane: () => { events.push("control-plane") },
        showToast: (m) => { events.push(m) },
        messages: msgs,
      })
      expect(resBranch).toEqual({ handled: true, status: "resolved", branch: "resolve/task_1" })
      expect(events).toEqual(["worktree:resolve/task_1:feature/side-panel", "refresh", "branch:resolve/task_1"])

      const nonGitEvents: string[] = []
      await executeSyncConflictResolution(SAMPLE_SYNC_CONFLICT, "branch-resolve", {
        gitClient: {
          getGitState: async () => ({ isGitRepo: false }),
          createWorktree: async () => ({}),
          checkoutBranch: async () => ({}),
        },
        refreshAll: async () => { nonGitEvents.push("refresh") },
        openControlPlane: () => { nonGitEvents.push("control-plane") },
        showToast: (m) => { nonGitEvents.push(m) },
        messages: msgs,
      })
      expect(nonGitEvents).toEqual(["refresh", "fallback:non-git", "control-plane"])

      const adoptEvents: string[] = []
      await executeSyncConflictResolution(SAMPLE_SYNC_CONFLICT, "adopt-remote", {
        daemonClient: {
          transitionHarnessTask: async (tid, status) => { adoptEvents.push(`transition:${tid}:${status}`) },
        },
        refreshAll: async () => { adoptEvents.push("refresh") },
        openControlPlane: () => { adoptEvents.push("control-plane") },
        showToast: (m) => { adoptEvents.push(m) },
        messages: msgs,
      })
      expect(adoptEvents).toEqual(["transition:task_1:ACTIVE", "refresh", "toast:adopted-remote", "control-plane"])

      const keepEvents: string[] = []
      await executeSyncConflictResolution(SAMPLE_SYNC_CONFLICT, "keep-local", {
        daemonClient: {
          steerExecution: async (eid) => { keepEvents.push(`steer:${eid}`) },
        },
        activeExecutionId: "exec_7",
        inspectTask: (tid) => { keepEvents.push(`inspect:${tid}`) },
        refreshAll: async () => { keepEvents.push("refresh") },
        openControlPlane: () => { keepEvents.push("control-plane") },
        showToast: (m) => { keepEvents.push(m) },
        messages: msgs,
      })
      expect(keepEvents).toEqual(["steer:exec_7", "refresh", "inspect:task_1", "toast:kept-local"])

      // 3) Verify BOTH App.tsx (SidePanelHost.decisionsProps) & AppSecondaryViews wire onResolveConflict
      const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
      const secondarySrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
      expect(appSrc).toContain("onResolveConflict={handleResolveConflict}")
      expect(appSrc).toContain("onResolveConflict: handleResolveConflict")
      expect(appSrc).toContain("mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items)")
      expect(secondarySrc).toContain("onResolveConflict={onResolveConflict}")
      expect(secondarySrc).toContain("mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items)")

      // 4) N2: SessionOverviewCard wires onInspectJob + onOpenCapabilities, and SidePanelHost auto-fetches initialInspectJob output
      const job: BackgroundJobItem = { jobId: "job-n2", command: "mvn test", status: "running", durationMs: 1800 } as BackgroundJobItem
      const inspectedJobs: string[] = []
      let capabilitiesClicks = 0
      const jobOutputCalls: string[] = []
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <SessionOverviewCard
              {...makeEmptyOverviewProps({
                jobs: { runningCount: 1, totalCount: 1, jobs: [job] },
                usedSkills: [{ name: "review", count: 1 }],
                onInspectJob: (j) => inspectedJobs.push(j.jobId),
                onOpenCapabilities: () => { capabilitiesClicks += 1 },
              })}
            />
          </I18nextProvider>,
        )
        const jobBtns = container.querySelector('[data-testid="overview-section-jobs"]')?.querySelectorAll("button") ?? []
        const skillBtns = container.querySelector('[data-testid="overview-section-skills-knowledge"]')?.querySelectorAll("button") ?? []
        await clickNode(jobBtns[jobBtns.length - 1] ?? null)
        await clickNode(skillBtns[skillBtns.length - 1] ?? null)
      })
      expect(inspectedJobs).toEqual(["job-n2"])
      expect(capabilitiesClicks).toBe(1)

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <SidePanelHost
                {...makeSidePanelProps({
                  activeTarget: "jobs",
                  jobs: { runningCount: 1, totalCount: 1, jobs: [job] },
                  initialInspectJob: job,
                  client: {
                    ...(makeStubClient() as Record<string, unknown>),
                    getJobOutput: async (jid: string) => {
                      jobOutputCalls.push(jid)
                      return { output: "BUILD SUCCESS (job-n2)" }
                    },
                  } as never,
                })}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )
        await act(async () => {
          await Promise.resolve()
          await new Promise((r) => setTimeout(r, 15))
        })
        expect(jobOutputCalls).toEqual(["job-n2"])
        expect(container.textContent).toContain("BUILD SUCCESS (job-n2)")
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
