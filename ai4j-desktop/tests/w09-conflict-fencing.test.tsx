import { describe, expect, mock, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import { DesktopDaemonClient } from "../src/api/client"
import { AsyncDecisionList } from "../src/components/workbench/AsyncDecisionList"
import i18n from "../src/i18n"
import { overviewPanelEn, overviewPanelZh } from "../src/i18n/locales/viewsOverviewPanel"
import { mergeGlobalInboxSources } from "../src/lib/icebergInbox"
import {
  executeSyncConflictResolution,
  inboxItemToSyncConflict,
  isSyncConflictInboxItem,
  requiresLocalDiscardConfirmation,
  type AsyncSyncConflictItem,
  type ConflictResolutionDeps,
  type SyncConflictResolutionResult,
} from "../src/lib/workbenchOverview"
import type { IcebergInboxItem } from "../src/types/iceberg"

const SRC_ROOT = resolve(import.meta.dir, "../src")

// Minimal DOM harness supporting React 18 createRoot + Radix Dialog portals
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
  insertAdjacentElement: (pos: string, child: FakeNode) => FakeNode
  removeChild: (child: FakeNode) => FakeNode
  remove: () => void
  contains: (other: FakeNode | null) => boolean
  firstElementChild: FakeNode | null
  lastElementChild: FakeNode | null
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
  focus: () => void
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
  createTreeWalker: () => { nextNode: () => FakeNode | null; currentNode: FakeNode | null }
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
}

function createDom() {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  function makeNode(nodeType: number, nodeName: string, ownerDocument: FakeDocument, ns?: string): FakeNode {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const childNodes: FakeNode[] = []
    const node: FakeNode = {
      nodeType,
      nodeName,
      tagName: nodeType === 1 ? nodeName : undefined,
      namespaceURI: ns,
      ownerDocument,
      parentNode: null,
      get parentElement() { return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null },
      childNodes,
      get children() { return childNodes.filter((c) => c.nodeType === 1) },
      nodeValue: nodeType === 3 || nodeType === 8 ? "" : undefined,
      style: {
        setProperty(prop: string, val: string) { (this as Record<string, unknown>)[prop] = val },
        removeProperty(prop: string) { delete (this as Record<string, unknown>)[prop] },
        getPropertyValue(prop: string) { return String((this as Record<string, unknown>)[prop] ?? "") },
      },
      attrs,
      listeners,
      get firstChild() { return childNodes[0] ?? null },
      get lastChild() { return childNodes[childNodes.length - 1] ?? null },
      get firstElementChild() { return this.children[0] ?? null },
      get lastElementChild() { return this.children[this.children.length - 1] ?? null },
      get nextSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx >= 0 && idx + 1 < this.parentNode.childNodes.length ? this.parentNode.childNodes[idx + 1] : null
      },
      get previousSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx > 0 ? this.parentNode.childNodes[idx - 1] : null
      },
      get textContent() {
        if (this.nodeType === 3) return this.nodeValue ?? ""
        return this.childNodes.map((c) => c.textContent).join("")
      },
      set textContent(v: string) {
        if (this.nodeType === 3) { this.nodeValue = String(v); return }
        while (childNodes.length) {
          const c = childNodes.pop()!
          c.parentNode = null
        }
        if (v) this.appendChild(ownerDocument.createTextNode(String(v)))
      },
      appendChild(child: FakeNode) {
        if (child.parentNode) child.parentNode.removeChild(child)
        child.parentNode = this
        childNodes.push(child)
        return child
      },
      insertBefore(child: FakeNode, ref: FakeNode | null) {
        if (child.parentNode) child.parentNode.removeChild(child)
        child.parentNode = this
        const idx = ref ? childNodes.indexOf(ref) : -1
        if (idx < 0) childNodes.push(child)
        else childNodes.splice(idx, 0, child)
        return child
      },
      insertAdjacentElement(pos: string, child: FakeNode) {
        if (pos === "afterbegin") return this.insertBefore(child, this.firstChild)
        if (pos === "beforeend") return this.appendChild(child)
        if (pos === "beforebegin" && this.parentNode) return this.parentNode.insertBefore(child, this)
        if (pos === "afterend" && this.parentNode) return this.parentNode.insertBefore(child, this.nextSibling)
        return child
      },
      removeChild(child: FakeNode) {
        const idx = childNodes.indexOf(child)
        if (idx >= 0) childNodes.splice(idx, 1)
        child.parentNode = null
        return child
      },
      remove() { this.parentNode?.removeChild(this) },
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
        if (name === "class") this.className = String(val)
        if (name === "disabled") this.disabled = true
      },
      setAttributeNS(_ns: string | null, name: string, val: string) { this.setAttribute(name, val) },
      getAttribute(name: string) { return attrs.get(name) ?? null },
      removeAttribute(name: string) {
        attrs.delete(name)
        if (name === "disabled") this.disabled = false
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
        let cur: FakeNode | null = this
        while (cur) {
          ev.currentTarget = cur
          const fns = cur.listeners?.get(String(ev.type))
          if (fns) for (const fn of Array.from(fns)) fn(ev)
          if (ev.bubbles === false) break
          cur = cur.parentNode
        }
        return true
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const attrMatch = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(selector.trim())
        const walk = (n: FakeNode) => {
          for (const c of n.childNodes) {
            if (c.nodeType === 1) {
              if (attrMatch && c.getAttribute(attrMatch[1]) === attrMatch[2]) out.push(c)
              walk(c)
            }
          }
        }
        walk(this)
        return out
      },
      querySelector(selector: string) { return this.querySelectorAll(selector)[0] ?? null },
      focus() { ownerDocument.activeElement = this },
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
    createTextNode(text: string) { const n = makeNode(3, "#text", doc); n.nodeValue = String(text); return n },
    createComment(text: string) { const n = makeNode(8, "#comment", doc); n.nodeValue = String(text); return n },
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
    querySelectorAll(selector: string) { return this.documentElement.querySelectorAll(selector) },
    querySelector(selector: string) { return this.documentElement.querySelector(selector) },
  }
  doc.documentElement = makeNode(1, "HTML", doc, "http://www.w3.org/1999/xhtml")
  doc.head = makeNode(1, "HEAD", doc, "http://www.w3.org/1999/xhtml")
  doc.body = makeNode(1, "BODY", doc, "http://www.w3.org/1999/xhtml")
  doc.documentElement.appendChild(doc.head)
  doc.documentElement.appendChild(doc.body)
  return doc
}

function getReactProps(node: FakeNode): Record<string, unknown> {
  for (const k of Object.keys(node)) {
    if (k.startsWith("__reactProps$")) return (node as unknown as Record<string, Record<string, unknown>>)[k]
  }
  return {}
}

async function clickNode(node: FakeNode | null) {
  if (!node) throw new Error("Expected node to click, got null")
  const props = getReactProps(node)
  if (typeof props.onClick === "function") {
    await act(async () => {
      await (props.onClick as (ev: unknown) => unknown)({ preventDefault() {}, stopPropagation() {}, currentTarget: node, target: node })
    })
  } else {
    await act(async () => {
      node.dispatchEvent({ type: "click", bubbles: true, preventDefault() {}, stopPropagation() {} })
    })
  }
}

async function withDom<T>(fn: (ctx: { doc: FakeDocument; container: FakeNode; mount: (el: React.ReactElement) => Promise<void> }) => Promise<T>): Promise<T> {
  const doc = createDom()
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
    innerWidth: 1440,
    innerHeight: 900,
    navigator: { userAgent: "bun-test", platform: "Win32" },
    addEventListener: doc.addEventListener,
    removeEventListener: doc.removeEventListener,
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
    requestAnimationFrame: (cb: FrameRequestCallback) => setTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => clearTimeout(id),
    getComputedStyle: () => ({ getPropertyValue: () => "" }),
    matchMedia: () => ({ matches: false, addEventListener: () => {}, removeEventListener: () => {} }),
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    NodeFilter: { SHOW_ELEMENT: 1, SHOW_TEXT: 4, FILTER_ACCEPT: 1, FILTER_REJECT: 2, FILTER_SKIP: 3 },
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    HTMLTextAreaElement: function HTMLTextAreaElement() {},
    Element: function Element() {},
    SVGElement: function SVGElement() {},
    MutationObserver: FakeObserver,
    ResizeObserver: FakeObserver,
    KeyboardEvent: FakeEvent,
    MouseEvent: FakeEvent,
    PointerEvent: FakeEvent,
    Event: FakeEvent,
    CustomEvent: FakeEvent,
  }
  win.window = win
  doc.defaultView = win
  const g = globalThis as Record<string, unknown>
  const keys = [
    "window", "document", "Node", "NodeFilter", "HTMLElement", "HTMLIFrameElement", "HTMLInputElement",
    "HTMLTextAreaElement", "Element", "SVGElement", "Event", "CustomEvent", "MouseEvent",
    "KeyboardEvent", "PointerEvent", "MutationObserver", "ResizeObserver", "getComputedStyle",
    "IS_REACT_ACT_ENVIRONMENT",
  ]
  const saved = new Map<string, unknown>()
  for (const k of keys) saved.set(k, g[k])
  g.window = win
  g.document = doc
  g.Node = win.Node
  g.NodeFilter = win.NodeFilter
  g.HTMLElement = win.HTMLElement
  g.HTMLIFrameElement = win.HTMLIFrameElement
  g.HTMLInputElement = win.HTMLInputElement
  g.HTMLTextAreaElement = win.HTMLTextAreaElement
  g.Element = win.Element
  g.SVGElement = win.SVGElement
  g.Event = win.Event
  g.CustomEvent = win.CustomEvent
  g.MouseEvent = win.MouseEvent
  g.KeyboardEvent = win.KeyboardEvent
  g.PointerEvent = win.PointerEvent
  g.MutationObserver = win.MutationObserver
  g.ResizeObserver = win.ResizeObserver
  g.getComputedStyle = win.getComputedStyle
  g.IS_REACT_ACT_ENVIRONMENT = true
  const container = doc.createElement("div")
  doc.body.appendChild(container)
  let root: ReturnType<typeof createRoot> | null = null
  try {
    const mount = async (el: React.ReactElement) => {
      await act(async () => {
        if (!root) root = createRoot(container as unknown as Element)
        root.render(el)
      })
    }
    return await fn({ doc, container, mount })
  } finally {
    if (root) {
      await act(async () => { root!.unmount() })
    }
    for (const [k, v] of saved.entries()) g[k] = v
  }
}

const MESSAGES: ConflictResolutionDeps["messages"] = {
  branchCreated: (b) => `branch:${b}`,
  branchFallback: "fallback:non-git",
  adoptedRemote: "toast:adopted",
  keptLocal: "toast:kept",
  acceptedSyncing: "toast:accepted_syncing",
  fieldsMerged: "toast:fields_merged",
  resolutionFailed: (e) => `toast:failed:${e}`,
}

const SAMPLE_CONFLICT: AsyncSyncConflictItem = {
  id: "conflict-w09-1",
  code: "EPOCH_FENCED",
  title: "Lease epoch fenced after offline partition",
  summary: "Edge workstation took over task_w09 at epoch 4",
  workspacePath: "/ws/ai4j-sdk",
  workspaceName: "ai4j-sdk",
  taskId: "task_w09",
  localBranch: "feature/w09-local",
  remoteBranch: "origin/main",
  centerName: "Prod Center",
  takenOverBy: "edge-workstation",
  staleLeaseEpoch: 3,
  currentLeaseEpoch: 4,
  localWorkPreserved: true,
  fieldConflicts: [
    {
      field: "description",
      baseValue: "Original spec",
      localValue: "Local updated spec with cache",
      remoteValue: "Remote updated spec with fencing",
      localAuthor: "alice-laptop",
      remoteAuthor: "bob-workstation",
      diffSummary: "description: local vs remote diverged from base",
    },
  ],
}

describe("W09: Conflict resolution honesty, accepted_syncing, three-way diff & Radix discard confirmation", () => {
  test("T14: executeSyncConflictResolution NEVER swallows errors from transitionHarnessTask, steerExecution, gitClient, or refreshAll", async () => {
    const toasts: string[] = []
    let openedControlPlane = 0

    // 1) transitionHarnessTask failure on adopt-remote -> handled: false, status: failed, card stays open
    const failAdopt = await executeSyncConflictResolution(SAMPLE_CONFLICT, "adopt-remote", {
      daemonClient: {
        transitionHarnessTask: async () => { throw new Error("HTTP 409 EPOCH_FENCED: stale write rejected") },
      },
      refreshAll: async () => {},
      openControlPlane: () => { openedControlPlane++ },
      showToast: (m) => toasts.push(m),
      messages: MESSAGES,
    })
    expect(failAdopt).toEqual({
      handled: false,
      status: "failed",
      error: "HTTP 409 EPOCH_FENCED: stale write rejected",
    })
    expect(openedControlPlane).toBe(0)
    expect(toasts).toEqual(["toast:failed:HTTP 409 EPOCH_FENCED: stale write rejected"])

    // 2) steerExecution failure on keep-local -> handled: false, status: failed
    const failSteer = await executeSyncConflictResolution(SAMPLE_CONFLICT, "keep-local", {
      daemonClient: {
        steerExecution: async () => { throw new Error("Network timeout on steer") },
      },
      activeExecutionId: "exec-9",
      refreshAll: async () => {},
      openControlPlane: () => { openedControlPlane++ },
      showToast: () => {},
      messages: MESSAGES,
    })
    expect(failSteer).toEqual({
      handled: false,
      status: "failed",
      error: "Network timeout on steer",
    })

    // 3) gitClient.getGitState throws on branch-resolve -> MUST NOT fall back silently!
    const failGitState = await executeSyncConflictResolution(SAMPLE_CONFLICT, "branch-resolve", {
      gitClient: {
        getGitState: async () => { throw new Error("git binary unavailable") },
        createWorktree: async () => ({}),
        checkoutBranch: async () => ({}),
      },
      refreshAll: async () => {},
      openControlPlane: () => { openedControlPlane++ },
      showToast: () => {},
      messages: MESSAGES,
    })
    expect(failGitState).toEqual({
      handled: false,
      status: "failed",
      error: "git binary unavailable",
    })
    expect(openedControlPlane).toBe(0)

    // 4) gitClient createWorktree + checkoutBranch both fail -> handled: false, status: failed
    const failGitOps = await executeSyncConflictResolution(SAMPLE_CONFLICT, "branch-resolve", {
      gitClient: {
        getGitState: async () => ({ isGitRepo: true }),
        createWorktree: async () => { throw new Error("worktree locked") },
        checkoutBranch: async () => { throw new Error("dirty index cannot checkout") },
      },
      refreshAll: async () => {},
      openControlPlane: () => { openedControlPlane++ },
      showToast: () => {},
      messages: MESSAGES,
    })
    expect(failGitOps).toEqual({
      handled: false,
      status: "failed",
      error: "dirty index cannot checkout",
    })

    // 5) refreshAll throws after server call -> handled: false, status: failed
    const failRefresh = await executeSyncConflictResolution(SAMPLE_CONFLICT, "keep-local", {
      daemonClient: {
        steerExecution: async () => ({ ok: true }),
      },
      activeExecutionId: "exec-9",
      refreshAll: async () => { throw new Error("projection refresh failed") },
      openControlPlane: () => {},
      showToast: () => {},
      messages: MESSAGES,
    })
    expect(failRefresh).toEqual({
      handled: false,
      status: "failed",
      error: "projection refresh failed",
    })
  })

  test("T14/T15: accepted_syncing returns handled: false and pauses resubmission; real confirmation returns handled: true", async () => {
    const toasts: string[] = []
    const syncingRes = await executeSyncConflictResolution(SAMPLE_CONFLICT, "adopt-remote", {
      daemonClient: {
        transitionHarnessTask: async () => ({ syncState: "ACCEPTED_SYNCING", acceptedEventSeq: 77 }),
      },
      refreshAll: async () => {},
      openControlPlane: () => { throw new Error("Must not open control plane while still syncing") },
      showToast: (m) => toasts.push(m),
      messages: MESSAGES,
    })
    expect(syncingRes).toEqual({
      handled: false,
      status: "accepted_syncing",
      acceptedEventSeq: 77,
    })
    expect(toasts).toEqual(["toast:accepted_syncing"])

    // Real confirmation succeeds -> handled: true, status: resolved
    const okRes = await executeSyncConflictResolution(SAMPLE_CONFLICT, "keep-local", {
      daemonClient: {
        steerExecution: async () => ({ ok: true }),
      },
      activeExecutionId: "exec-9",
      refreshAll: async () => {},
      openControlPlane: () => {},
      showToast: () => {},
      messages: MESSAGES,
    })
    expect(okRes).toEqual({ handled: true, status: "resolved" })
  })

  test("UI: failure keeps conflict card open with inline alert; accepted_syncing disables all submit buttons; three-way diff & Radix Dialog guard destructive adopt-remote", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      expect(requiresLocalDiscardConfirmation(SAMPLE_CONFLICT, "adopt-remote")).toBe(true)
      expect(requiresLocalDiscardConfirmation(SAMPLE_CONFLICT, "keep-local")).toBe(false)

      const calls: Array<{ res: string; fieldChoice?: string }> = []
      let nextResult: SyncConflictResolutionResult = {
        handled: false,
        status: "failed",
        error: "Server returned 409 EPOCH_FENCED",
      }

      await withDom(async ({ doc, container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <AsyncDecisionList
              items={[]}
              syncConflicts={[SAMPLE_CONFLICT]}
              activeWorkspacePath="/ws/ai4j-sdk"
              hasRemoteCenter={true}
              onApproveItem={() => {}}
              onRejectItem={() => {}}
              onAnswerEscalation={() => {}}
              onResolveDecision={() => {}}
              onResolveConflict={async (_c, res, opts) => {
                calls.push({ res, fieldChoice: opts?.fieldDecisions?.description?.choice })
                return nextResult
              }}
            />
          </I18nextProvider>,
        )

        // 1) Takeover reassurance & three-way diff rendered cleanly in zh-CN
        const banner = container.querySelector(`[data-testid="conflict-takeover-banner-${SAMPLE_CONFLICT.id}"]`)
        expect(banner?.textContent).toContain("edge-workstation 已接手，你的本地修改已保留")
        expect(banner?.textContent).toContain("3")
        expect(banner?.textContent).toContain("4")

        const localDiff = container.querySelector(`[data-testid="conflict-field-local-${SAMPLE_CONFLICT.id}-description"]`)
        const remoteDiff = container.querySelector(`[data-testid="conflict-field-remote-${SAMPLE_CONFLICT.id}-description"]`)
        expect(localDiff?.textContent).toContain("Local updated spec with cache")
        expect(remoteDiff?.textContent).toContain("Remote updated spec with fencing")

        // 2) Failed keep-local keeps conflict card open and displays inline error alert
        await clickNode(container.querySelector(`[data-testid="conflict-keep-local-${SAMPLE_CONFLICT.id}"]`))
        const cardAfterFail = container.querySelector(`[data-testid="sync-conflict-${SAMPLE_CONFLICT.id}"]`)
        expect(cardAfterFail).not.toBeNull()
        const errAlert = container.querySelector(`[data-testid="conflict-error-${SAMPLE_CONFLICT.id}"]`)
        expect(errAlert?.textContent).toContain("Server returned 409 EPOCH_FENCED")

        // 3) Clicking destructive adopt-remote opens Radix Dialog (does NOT resolve immediately!)
        const callCountBeforeAdopt = calls.length
        await clickNode(container.querySelector(`[data-testid="conflict-adopt-remote-${SAMPLE_CONFLICT.id}"]`))
        expect(calls.length).toBe(callCountBeforeAdopt)
        const dialog = doc.querySelector('[data-testid="conflict-adopt-confirm-dialog"]')
        expect(dialog).not.toBeNull()

        // Clicking Cancel closes dialog without calling onResolveConflict
        await clickNode(doc.querySelector('[data-testid="conflict-adopt-cancel"]'))
        expect(calls.length).toBe(callCountBeforeAdopt)

        // 4) Pick remote value in 3-way diff and apply merge -> accepted_syncing locks buttons!
        nextResult = { handled: false, status: "accepted_syncing", acceptedEventSeq: 99 }
        await clickNode(container.querySelector(`[data-testid="conflict-pick-remote-${SAMPLE_CONFLICT.id}-description"]`))
        await clickNode(container.querySelector(`[data-testid="conflict-merge-fields-${SAMPLE_CONFLICT.id}"]`))
        expect(calls[calls.length - 1]).toEqual({ res: "merge-fields", fieldChoice: "remote" })

        const syncingBadge = container.querySelector(`[data-testid="conflict-accepted-syncing-${SAMPLE_CONFLICT.id}"]`)
        expect(syncingBadge?.textContent).toContain("已接收，正在同步")

        // All resolution buttons MUST be disabled during accepted_syncing to block duplicate submit
        const adoptBtn = container.querySelector(`[data-testid="conflict-adopt-remote-${SAMPLE_CONFLICT.id}"]`)
        const keepBtn = container.querySelector(`[data-testid="conflict-keep-local-${SAMPLE_CONFLICT.id}"]`)
        const mergeBtn = container.querySelector(`[data-testid="conflict-merge-fields-${SAMPLE_CONFLICT.id}"]`)
        expect(Boolean(getReactProps(adoptBtn!).disabled)).toBe(true)
        expect(Boolean(getReactProps(keepBtn!).disabled)).toBe(true)
        expect(Boolean(getReactProps(mergeBtn!).disabled)).toBe(true)
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Unslop, D22 honest-status, tokens.css & i18n 1:1 parity guardrails on W09 surfaces", () => {
    const overviewSrc = readFileSync(resolve(SRC_ROOT, "lib/workbenchOverview.ts"), "utf8")
    const cardSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/SyncConflictCard.tsx"), "utf8")
    const listSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AsyncDecisionList.tsx"), "utf8")
    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")

    // Zero swallowed .catch(() => {}) in executeSyncConflictResolution
    const fnStart = overviewSrc.indexOf("export async function executeSyncConflictResolution")
    const fnBody = overviewSrc.slice(fnStart, overviewSrc.indexOf("export function resolveLivePreviewSource"))
    expect(fnBody).not.toContain(".catch(() =>")

    // App.tsx locked <= 595 lines, SyncConflictCard.tsx <= 600 lines
    expect(appSrc.split(/\r?\n/).length).toBeLessThanOrEqual(595)
    expect(cardSrc.split(/\r?\n/).length).toBeLessThanOrEqual(600)

    // Unslop: zero Sparkles, zero hardcoded tailwind palette colors, zero space-y-*, zero transition-all
    for (const [name, src] of [["SyncConflictCard.tsx", cardSrc], ["AsyncDecisionList.tsx", listSrc]] as const) {
      expect(src, `${name} must not use Sparkles`).not.toContain("Sparkles")
      expect(src, `${name} must not hardcode zinc/rose/amber/emerald`).not.toMatch(/\b(?:zinc|rose|amber|emerald)-\d{2,3}\b/)
      expect(src, `${name} must not use space-y-*`).not.toMatch(/\bspace-y-\d/)
      expect(src, `${name} must not use transition-all`).not.toContain("transition-all")
    }

    // D22: zero fake % progress bars, ETA, or currency prices in conflict SSR output
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AsyncDecisionList
          items={[]}
          syncConflicts={[{ ...SAMPLE_CONFLICT, syncState: "accepted_syncing" }]}
          activeWorkspacePath="/ws/ai4j-sdk"
          hasRemoteCenter={true}
          onApproveItem={() => {}}
          onRejectItem={() => {}}
          onAnswerEscalation={() => {}}
          onResolveDecision={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).not.toMatch(/\b\d+%\b/)
    expect(html).not.toMatch(/\bETA\b|¥|\$\d/)

    // 1:1 zh-CN & en i18n key parity
    const zhKeys = Object.keys(overviewPanelZh.overviewPanel).sort()
    const enKeys = Object.keys(overviewPanelEn.overviewPanel).sort()
    expect(zhKeys).toEqual(enKeys)

    // B3 & polish guardrails: never style adopt-remote as primary, no opacity-75 on scope counts, full-width CJK colons
    expect(cardSrc).not.toContain('["adopt-remote", "primary"')
    expect(listSrc).not.toContain("opacity-75")
    expect(overviewPanelZh.overviewPanel.localBranchTag).toContain("本地：")
    expect(overviewPanelZh.overviewPanel.remoteBranchTag).toContain("远端：")
    expect(overviewPanelZh.overviewPanel.conflictFieldBaseTag).toContain("基线：")
  })

  test("B1/B2/B3 regression: mergeGlobalInboxSources + AsyncDecisionList preserve takeover/3-way/diffLines/centerValue metadata, resolveSyncConflict transmits fieldDecisions, and max 1 primary button per card", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      // B1: mergeGlobalInboxSources preserves syncConflicts[] from /api/harness/inbox
      const t15Conflict: AsyncSyncConflictItem = {
        id: "conflict-t15-1",
        code: "FIELD_CONFLICT",
        title: "Concurrent description edit (DETECT_AND_REPORT)",
        summary: "Both local laptop and remote workstation edited description",
        workspacePath: "/ws/ai4j-sdk",
        workspaceName: "ai4j-sdk",
        taskId: "task_t15",
        localBranch: "feature/t15-local",
        remoteBranch: "origin/main",
        takenOverBy: "edge-workstation",
        staleLeaseEpoch: 3,
        currentLeaseEpoch: 4,
        localWorkPreserved: true,
        fieldConflicts: [
          {
            field: "description",
            baseValue: "Base spec line",
            localValue: "Local spec addition",
            centerValue: "Center spec addition",
            localAuthor: "alice-laptop",
            remoteAuthor: "carol-center",
            diffSummary: "description: local (2L) vs remote (2L) diverged from base",
            diffLines: ["base: Base spec line", "local: Local spec addition", "remote: Center spec addition"],
          },
        ],
      }

      const inboxItemConflict: IcebergInboxItem = {
        id: "conflict-t14-inbox",
        category: "exception",
        source: "center",
        workspacePath: "/ws/ai4j-sdk",
        workspaceName: "ai4j-sdk",
        title: "Takeover via inbox item",
        status: "FIELD_CONFLICT",
        code: "EPOCH_FENCED",
        taskId: "task_t14",
        takenOverBy: "edge-workstation",
        staleLeaseEpoch: 3,
        currentLeaseEpoch: 4,
        localBranch: "feature/t14-local",
        remoteBranch: "origin/main",
        localWorkPreserved: true,
        fieldConflicts: t15Conflict.fieldConflicts,
      }

      expect(isSyncConflictInboxItem({ ...inboxItemConflict, code: "FIELD_CONFLICT", status: "DETECT_AND_REPORT", fieldConflicts: undefined })).toBe(true)
      const converted = inboxItemToSyncConflict(inboxItemConflict)
      expect(converted.takenOverBy).toBe("edge-workstation")
      expect(converted.staleLeaseEpoch).toBe(3)
      expect(converted.currentLeaseEpoch).toBe(4)
      expect(converted.localBranch).toBe("feature/t14-local")
      expect(converted.fieldConflicts?.[0]?.diffLines?.length).toBe(3)

      const mergedInbox = mergeGlobalInboxSources({
        workspacesScanned: 1,
        totalCount: 1,
        counts: { escalation: 0, decision: 0, approval: 0, exception: 1 },
        items: [inboxItemConflict, { ...inboxItemConflict, id: t15Conflict.id }],
        syncConflicts: [t15Conflict],
      })
      expect(mergedInbox.syncConflicts?.length).toBe(1)
      expect(mergedInbox.syncConflicts?.[0]?.id).toBe("conflict-t15-1")

      // B1 + B2 + B3 live render: preserves takeover + epoch + full-width CJK colons + centerValue fallback + diffLines, deduplicates id, max 1 primary CTA
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <AsyncDecisionList
            items={mergedInbox.items}
            syncConflicts={mergedInbox.syncConflicts}
            activeWorkspacePath="/ws/ai4j-sdk"
            hasRemoteCenter={true}
            onApproveItem={() => {}}
            onRejectItem={() => {}}
            onAnswerEscalation={() => {}}
            onResolveDecision={() => {}}
            onResolveConflict={async () => ({ handled: true, status: "resolved" })}
          />
        </I18nextProvider>,
      )
      expect(html).toContain('data-testid="conflict-field-diff-conflict-t15-1"')
      expect(html).toContain('data-testid="conflict-field-difflines-conflict-t15-1-description"')
      expect(html).toContain("Center spec addition")
      expect(html).toContain("edge-workstation 已接手，你的本地修改已保留")
      expect(html).toContain("代际 3 → 4")
      expect(html).toContain("本地：feature/t15-local")
      expect(html).toContain("基线：Base spec line")
      // Same id in both items[] and syncConflicts[] renders strictly once
      expect(html.match(/data-testid="sync-conflict-conflict-t15-1"/g)?.length).toBe(1)

      // B2: DesktopDaemonClient exposes resolveSyncConflict and executeSyncConflictResolution sends fieldDecisions!
      expect(typeof DesktopDaemonClient.prototype.resolveSyncConflict).toBe("function")
      const posted: Array<{ id: string; payload: Record<string, unknown> }> = []
      const mergeRes = await executeSyncConflictResolution(
        t15Conflict,
        "merge-fields",
        {
          daemonClient: {
            resolveSyncConflict: async (id, payload) => {
              posted.push({ id, payload })
              return { status: "resolved" }
            },
            transitionHarnessTask: async () => {
              throw new Error("merge-fields must prefer resolveSyncConflict over transitionHarnessTask")
            },
          },
          refreshAll: async () => {},
          openControlPlane: () => {},
          showToast: () => {},
          messages: MESSAGES,
        },
        {
          fieldDecisions: {
            description: { choice: "custom", value: "Merged local + center spec" },
          },
        },
      )
      expect(mergeRes).toEqual({ handled: true, status: "resolved" })
      expect(posted).toEqual([
        {
          id: "conflict-t15-1",
          payload: {
            conflictId: "conflict-t15-1",
            resolution: "merge-fields",
            taskId: "task_t15",
            fieldDecisions: {
              description: { choice: "custom", value: "Merged local + center spec" },
            },
            branch: "feature/t15-local",
          },
        },
      ])
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
