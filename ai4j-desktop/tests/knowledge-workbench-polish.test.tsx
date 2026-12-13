import { afterEach, expect, mock, test } from "bun:test"
import { readdirSync, readFileSync, statSync } from "node:fs"
import { join } from "node:path"
import React, { act, useState } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"

// Radix @radix-ui/react-use-layout-effect binds `globalThis?.document ? useLayoutEffect : () => {}`
// at import time (before test DOM exists). Use React.useEffect so SSR stays a silent no-op while
// mounted Dialog portals still initialize inside `act()`.
mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import i18n from "../src/i18n"
import { KnowledgeApiClient, type KnowledgeHttpClient } from "../src/api/knowledgeClient"
import { KnowledgeV2ApiClient } from "../src/api/knowledgeV2Client"
import { KnowledgeV3ApiClient } from "../src/api/knowledgeV3Client"
import { CommandPaletteModal } from "../src/components/CommandPaletteModal"
import { InlineCitationPill, SourcesBlock } from "../src/components/ai/CitationBlocks"
import { KnowledgeAutoTuneDrawer } from "../src/components/knowledge/KnowledgeAutoTuneDrawer"
import { KnowledgeCitationDockPane } from "../src/components/knowledge/KnowledgeCitationDockPane"
import { KnowledgeDistillBody } from "../src/components/knowledge/KnowledgeDistillModal"
import { KnowledgeMcpBody } from "../src/components/knowledge/KnowledgeMcpModal"
import { LinkFolderModal } from "../src/components/knowledge/KnowledgeModals"
import { KnowledgeRemoteFolderBrowser } from "../src/components/knowledge/KnowledgeRemoteFolderBrowser"
import { KnowledgeWikiTab } from "../src/components/knowledge/KnowledgeWikiTab"
import { KnowledgeXRayDrawer } from "../src/components/knowledge/KnowledgeXRayDrawer"
import { RagModelsSection } from "../src/components/settings/RagModelsSection"
import { KnowledgeMentionPopup } from "../src/components/workbench/KnowledgeMentionPopup"
import { SidePanelHost } from "../src/components/workbench/SidePanelHost"
import { KnowledgeHeaderBar } from "../src/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeTreeSidebar } from "../src/components/knowledge/KnowledgeTreeSidebar"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import { TooltipProvider } from "../src/components/ui/tooltip"
import {
  uploadKnowledgeFilesBatch,
  useKnowledgeSyncManager,
  type KnowledgeSyncManager,
} from "../src/hooks/useKnowledgeSyncManager"
import { viewsKnowledgeEn } from "../src/i18n/locales/viewsKnowledgeEn"
import { viewsKnowledgeV2En } from "../src/i18n/locales/viewsKnowledgeV2En"
import { viewsKnowledgeV2Zh } from "../src/i18n/locales/viewsKnowledgeV2Zh"
import { viewsKnowledgeV3En } from "../src/i18n/locales/viewsKnowledgeV3En"
import { viewsKnowledgeV3Zh } from "../src/i18n/locales/viewsKnowledgeV3Zh"
import { viewsKnowledgeZh } from "../src/i18n/locales/viewsKnowledgeZh"
import { getPresetDefaultProfile } from "../src/lib/knowledgeUtils"
import { pickNativeFolder } from "../src/lib/nativeDialog"
import {
  BASE_EMBEDDING_PROVIDERS,
  formatRagProviderLabel,
  mergeRagProviderOptions,
  resolveSelectedProviderValue,
} from "../src/lib/ragProviders"
import type { FsBrowseResult } from "../src/types"
import type {
  DatasetView,
  KnowledgeCitationItem,
  KnowledgeSearchResponse,
  RagModelsSettings,
} from "../src/types/knowledge"
import type {
  DistillCandidateView,
  EvalDatasetRecord,
  McpClientConfigPayload,
} from "../src/types/knowledgeV2"
import type {
  DiscoveredProviderOption,
  ModelDiscoveryResponse,
  WikiIndexResponse,
  WikiPageDetail,
  WikiPageSummary,
} from "../src/types/knowledgeV3"

const SRC_ROOT = join(import.meta.dir, "../src")

// ============================================================================
// Lightweight zero-dependency DOM harness (supports Radix Dialog portals)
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
  readonly options: FakeNode[]
  nodeValue?: string
  value?: string
  checked?: boolean
  disabled?: boolean
  selected?: boolean
  defaultSelected?: boolean
  tabIndex?: number
  style?: Record<string, unknown>
  dataset?: Record<string, string>
  className?: string
  classList?: {
    add: (...cls: string[]) => void
    remove: (...cls: string[]) => void
    contains: (cls: string) => boolean
    toggle: (cls: string) => boolean
  }
  attrs?: Map<string, string>
  listeners?: Map<string, Set<(ev: unknown) => void>>
  firstChild: FakeNode | null
  lastChild: FakeNode | null
  readonly firstElementChild: FakeNode | null
  readonly lastElementChild: FakeNode | null
  nextSibling: FakeNode | null
  previousSibling: FakeNode | null
  textContent: string
  appendChild: (child: FakeNode) => FakeNode
  insertBefore: (child: FakeNode, ref: FakeNode | null) => FakeNode
  insertAdjacentElement: (pos: string, child: FakeNode) => FakeNode
  removeChild: (child: FakeNode) => FakeNode
  remove: () => void
  contains: (other: FakeNode | null) => boolean
  setAttribute?: (name: string, val: string) => void
  setAttributeNS?: (ns: string | null, name: string, val: string) => void
  getAttribute?: (name: string) => string | null
  removeAttribute?: (name: string) => void
  hasAttribute?: (name: string) => boolean
  addEventListener?: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener?: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent?: (ev: Record<string, unknown>) => boolean
  focus?: () => void
  blur?: () => void
  scrollIntoView?: (opts?: unknown) => void
  getBoundingClientRect?: () => Record<string, number>
  matches?: (sel: string) => boolean
  closest?: (sel: string) => FakeNode | null
  querySelectorAll?: (selector: string) => FakeNode[]
  querySelector?: (selector: string) => FakeNode | null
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
  createTreeWalker: () => { nextNode: () => null; currentNode: null }
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
  getElementById: (id: string) => FakeNode | null
  contains: (other: FakeNode | null) => boolean
}

function createMinimalDom() {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  const scrollCalls: Array<{ id: string; opts: unknown }> = []

  function makeNode(nodeType: number, nodeName: string, ownerDocument: FakeDocument, ns?: string): FakeNode {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const classes = new Set<string>()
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
      get options() {
        const opts: FakeNode[] = []
        const walk = (n: FakeNode) => {
          for (const c of n.childNodes) {
            if (c.tagName === "OPTION") opts.push(c)
            else if (c.tagName === "OPTGROUP") walk(c)
          }
        }
        walk(this)
        return opts
      },
      style: {
        setProperty(prop: string, val: string) {
          ;(this as Record<string, unknown>)[prop] = val
        },
        removeProperty(prop: string) {
          delete (this as Record<string, unknown>)[prop]
        },
        getPropertyValue(prop: string) {
          return String((this as Record<string, unknown>)[prop] ?? "")
        },
      },
      dataset: {},
      className: "",
      classList: {
        add: (...cls) => { for (const c of cls) classes.add(c) },
        remove: (...cls) => { for (const c of cls) classes.delete(c) },
        contains: (c) => classes.has(c),
        toggle: (c) => (classes.has(c) ? (classes.delete(c), false) : (classes.add(c), true)),
      },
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
        if (this.nodeType === 3) {
          this.nodeValue = String(val ?? "")
        } else {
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
      removeChild(child: FakeNode) {
        const idx = this.childNodes.indexOf(child)
        if (idx >= 0) {
          this.childNodes.splice(idx, 1)
          child.parentNode = null
        }
        return child
      },
      remove() {
        if (this.parentNode) this.parentNode.removeChild(this)
      },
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
      setAttributeNS(_ns: string | null, name: string, val: string) {
        attrs.set(name, String(val))
      },
      getAttribute(name: string) {
        return attrs.get(name) ?? null
      },
      removeAttribute(name: string) {
        attrs.delete(name)
      },
      hasAttribute(name: string) {
        return attrs.has(name)
      },
      addEventListener(type: string, fn: (ev: unknown) => void) {
        let set = listeners.get(type)
        if (!set) {
          set = new Set()
          listeners.set(type, set)
        }
        set.add(fn)
      },
      removeEventListener(type: string, fn: (ev: unknown) => void) {
        listeners.get(type)?.delete(fn)
      },
      dispatchEvent(ev: Record<string, unknown>) {
        ev.target = ev.target ?? this
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true })
        const path: FakeNode[] = []
        let cur: FakeNode | null = this
        while (cur) {
          path.push(cur)
          cur = cur.parentNode
        }
        for (const n of path) {
          ev.currentTarget = n
          for (const fn of n.listeners?.get(String(ev.type)) ?? []) fn(ev)
          if (ev.cancelBubble) break
        }
        if (!ev.cancelBubble) {
          ev.currentTarget = ownerDocument
          for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
        }
        return !ev.defaultPrevented
      },
      focus() {
        ownerDocument.activeElement = this
      },
      blur() {
        if (ownerDocument.activeElement === this) ownerDocument.activeElement = null
      },
      scrollIntoView(opts?: unknown) {
        scrollCalls.push({ id: attrs.get("id") || attrs.get("data-testid") || this.nodeName, opts })
      },
      getBoundingClientRect() {
        return { top: 0, left: 0, bottom: 20, right: 100, width: 100, height: 20 }
      },
      matches(sel: string) {
        const attrMatch = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(sel)
        if (attrMatch) return attrs.get(attrMatch[1]) === attrMatch[2]
        return this.tagName?.toLowerCase() === sel.toLowerCase()
      },
      closest(sel: string) {
        let cur: FakeNode | null = this
        while (cur) {
          if (cur.matches?.(sel)) return cur
          cur = cur.parentNode
        }
        return null
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const attrValMatch = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(selector)
        const attrHasMatch = /^\[([a-zA-Z0-9_-]+)\]$/.exec(selector)
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1) {
            if (attrValMatch) {
              if (n.getAttribute?.(attrValMatch[1]) === attrValMatch[2]) out.push(n)
            } else if (attrHasMatch) {
              if (n.hasAttribute?.(attrHasMatch[1])) out.push(n)
            } else if (n.tagName?.toLowerCase() === selector.toLowerCase()) {
              out.push(n)
            }
          }
          for (const c of n.childNodes) walk(c)
        }
        walk(this)
        return out
      },
      querySelector(selector: string) {
        return this.querySelectorAll?.(selector)[0] ?? null
      },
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
    createElement(tag: string) {
      return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml")
    },
    createElementNS(ns: string, tag: string) {
      return makeNode(1, tag.toUpperCase(), doc, ns)
    },
    createTextNode(text: string) {
      const n = makeNode(3, "#text", doc)
      n.nodeValue = String(text ?? "")
      return n
    },
    createComment(text: string) {
      const n = makeNode(8, "#comment", doc)
      n.nodeValue = String(text ?? "")
      return n
    },
    createTreeWalker() {
      return { nextNode: () => null, currentNode: null }
    },
    addEventListener(type: string, fn: (ev: unknown) => void) {
      let set = docListeners.get(type)
      if (!set) {
        set = new Set()
        docListeners.set(type, set)
      }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) {
      docListeners.get(type)?.delete(fn)
    },
    dispatchEvent(ev: Record<string, unknown>) {
      ev.target = ev.target ?? doc
      ev.currentTarget = doc
      ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
      ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true })
      for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
      return !ev.defaultPrevented
    },
    querySelectorAll(selector: string) {
      return doc.documentElement.querySelectorAll?.(selector) ?? []
    },
    querySelector(selector: string) {
      return doc.documentElement.querySelector?.(selector) ?? null
    },
    getElementById(id: string) {
      return doc.documentElement.querySelector?.(`[id="${id}"]`) ?? null
    },
    contains(other: FakeNode | null) {
      return doc.documentElement.contains(other)
    },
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
    detail: unknown
    constructor(type: string, init?: { bubbles?: boolean; cancelable?: boolean; detail?: unknown }) {
      this.type = type
      this.bubbles = Boolean(init?.bubbles)
      this.cancelable = Boolean(init?.cancelable)
      this.detail = init?.detail
    }
  }

  class FakeObserver {
    observe() {}
    unobserve() {}
    disconnect() {}
  }

  const win = {
    document: doc,
    window: null as unknown,
    navigator: { userAgent: "bun-test", platform: "Win32" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    NodeFilter: { SHOW_ELEMENT: 1, FILTER_ACCEPT: 1, FILTER_SKIP: 3 },
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    Element: function Element() {},
    SVGElement: function SVGElement() {},
    Event: FakeEvent,
    CustomEvent: FakeEvent,
    MouseEvent: FakeEvent,
    KeyboardEvent: FakeEvent,
    PointerEvent: FakeEvent,
    FocusEvent: FakeEvent,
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

  return { doc, win, scrollCalls }
}

let activeDomRestore: (() => void) | null = null
afterEach(() => {
  if (activeDomRestore) {
    const restore = activeDomRestore
    activeDomRestore = null
    restore()
  }
})

async function withMinimalDom<T>(
  fn: (ctx: {
    doc: FakeDocument
    container: FakeNode
    scrollCalls: Array<{ id: string; opts: unknown }>
    mount: (el: React.ReactElement) => Promise<ReturnType<typeof createRoot>>
  }) => Promise<T>,
): Promise<T> {
  const g = globalThis as Record<string, unknown>
  const keys = [
    "window",
    "document",
    "Node",
    "NodeFilter",
    "HTMLElement",
    "HTMLIFrameElement",
    "HTMLInputElement",
    "Element",
    "SVGElement",
    "Event",
    "CustomEvent",
    "MouseEvent",
    "KeyboardEvent",
    "PointerEvent",
    "FocusEvent",
    "MutationObserver",
    "ResizeObserver",
    "getComputedStyle",
    "IS_REACT_ACT_ENVIRONMENT",
  ]
  const prev = new Map<string, unknown>()
  for (const k of keys) prev.set(k, g[k])
  const restore = () => {
    for (const [k, v] of prev.entries()) g[k] = v
  }
  activeDomRestore = restore
  const { doc, win, scrollCalls } = createMinimalDom()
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
  g.PointerEvent = win.PointerEvent
  g.FocusEvent = win.FocusEvent
  g.MutationObserver = win.MutationObserver
  g.ResizeObserver = win.ResizeObserver
  g.getComputedStyle = win.getComputedStyle
  g.IS_REACT_ACT_ENVIRONMENT = true
  const container = doc.createElement("div")
  doc.body.appendChild(container)
  const mountedRoots: Array<ReturnType<typeof createRoot>> = []
  const mount = async (el: React.ReactElement) => {
    const root = createRoot(container as unknown as Element)
    mountedRoots.push(root)
    await act(async () => {
      root.render(el)
    })
    return root
  }
  try {
    return await fn({ doc, container, scrollCalls, mount })
  } finally {
    for (const r of mountedRoots) {
      try {
        await act(async () => {
          r.unmount()
        })
      } catch {
        // best-effort cleanup
      }
    }
    if (activeDomRestore === restore) activeDomRestore = null
    restore()
  }
}

function getReactProps(node: FakeNode): Record<string, unknown> {
  const rec = node as unknown as Record<string, unknown>
  const propsKey = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  return propsKey && rec[propsKey] && typeof rec[propsKey] === "object"
    ? (rec[propsKey] as Record<string, unknown>)
    : {}
}

function walkSourceFiles(dir: string, out: string[] = []): string[] {
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry)
    const st = statSync(full)
    if (st.isDirectory()) walkSourceFiles(full, out)
    else if (/\.(ts|tsx)$/.test(entry)) out.push(full)
  }
  return out
}

function collectLeaves(obj: Record<string, unknown>, prefix = ""): Record<string, string> {
  const out: Record<string, string> = {}
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      Object.assign(out, collectLeaves(v as Record<string, unknown>, next))
    } else {
      out[next] = String(v)
    }
  }
  return out
}

function extractPlaceholders(s: string): string[] {
  return [...s.matchAll(/\{\{(\w+)\}\}/g)].map((m) => m[1]).sort()
}

function stripComments(src: string): string {
  return src.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "")
}

function makeMockHttp(responses: Record<string, unknown> = {}) {
  const calls: Array<{ method: string; path: string; body?: unknown }> = []
  const http: KnowledgeHttpClient = {
    request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
      calls.push({ method, path, body })
      return (responses[`${method} ${path}`] ?? {}) as T
    },
    getTarget: () => ({ baseUrl: "http://127.0.0.1:41234/api", isLocal: true }),
    getWorkspace: () => "/repo/w23",
    getAuthToken: () => "tok-w23",
  }
  return { calls, http }
}

const BASE_DATASET: DatasetView = {
  id: "kb-w23-1",
  name: "Architecture Notes",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("TECH_DOC"),
  indexedProfile: getPresetDefaultProfile("TECH_DOC"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 4,
  chunkCount: 16,
  vectorCount: 0,
  effectiveRetrievalMode: "LEXICAL_ONLY",
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

const BASE_RAG_MODELS: RagModelsSettings = {
  embedding: {
    provider: "openai",
    model: "text-embedding-3-small",
    baseUrl: "",
    apiKeyRef: "",
    apiKey: "",
    dimensions: 1536,
    reuseProviderProfile: "",
  },
  reranker: {
    enabled: false,
    provider: "jina",
    model: "",
    baseUrl: "",
    apiKeyRef: "",
    apiKey: "",
  },
  wikiCompilerModel: "",
}

// ============================================================================
// Positive Control 1: i18n 1:1 parity, zero unused keys, zero hardcoded CJK, a11y
// ============================================================================
test("PC-1 (GUI-P3-1/P3-2): EN/ZH 1:1 key & placeholder parity, zero unused knowledge keys, zero hardcoded CJK, and DialogDescription a11y", async () => {
  const bundles: Array<[string, Record<string, unknown>, Record<string, unknown>]> = [
    ["V1", viewsKnowledgeEn as unknown as Record<string, unknown>, viewsKnowledgeZh as unknown as Record<string, unknown>],
    ["V2", viewsKnowledgeV2En as unknown as Record<string, unknown>, viewsKnowledgeV2Zh as unknown as Record<string, unknown>],
    ["V3", viewsKnowledgeV3En as unknown as Record<string, unknown>, viewsKnowledgeV3Zh as unknown as Record<string, unknown>],
  ]

  const allSourceFiles = walkSourceFiles(SRC_ROOT)
  const nonLocaleSrc = allSourceFiles
    .filter((f) => !f.replace(/\\/g, "/").includes("/i18n/locales/"))
    .map((f) => readFileSync(f, "utf8"))
    .join("\n")

  for (const [label, enObj, zhObj] of bundles) {
    const enLeaves = collectLeaves(enObj)
    const zhLeaves = collectLeaves(zhObj)
    const enKeys = Object.keys(enLeaves).sort()
    const zhKeys = Object.keys(zhLeaves).sort()

    // 1:1 key parity
    expect(enKeys, `${label} EN/ZH key mismatch`).toEqual(zhKeys)

    // 1:1 placeholder parity & non-empty values
    for (const key of enKeys) {
      expect(enLeaves[key].trim().length, `${label} empty EN: ${key}`).toBeGreaterThan(0)
      expect(zhLeaves[key].trim().length, `${label} empty ZH: ${key}`).toBeGreaterThan(0)
      expect(extractPlaceholders(enLeaves[key]), `${label} placeholder mismatch: ${key}`).toEqual(
        extractPlaceholders(zhLeaves[key]),
      )

      // Zero unused/dead keys
      const isDynamicPreset = /^knowledge\.pipeline\.presets\.(AUTO_ROUTING|TECH_DOC|TABULAR_DATA|MULTIMODAL_DOC)\.(name|desc)$/.test(key)
      const isDynamicChunker = /^knowledge\.pipeline\.chunkers\.(AUTO_ROUTING|RECURSIVE|SENTENCE|MARKDOWN_STRUCTURE|PARENT_CHILD|TABLE_AWARE|TABULAR_SCHEMA|DELIMITER_QA)$/.test(key)
      const isDynamicV3Mode = /^knowledgeV3\.modes\.(LOCAL_FAST|WIKI_INDEX|SEMANTIC_ENHANCED)(_DESC)?$/.test(key)
      if (isDynamicPreset) {
        expect(nonLocaleSrc).toContain("knowledge.pipeline.presets.")
      } else if (isDynamicChunker) {
        expect(nonLocaleSrc).toContain("knowledge.pipeline.chunkers.")
      } else if (isDynamicV3Mode) {
        expect(nonLocaleSrc).toContain("knowledgeV3.modes.")
      } else {
        expect(nonLocaleSrc.includes(key), `${label} unused dead i18n key: ${key}`).toBe(true)
      }
    }
  }

  // Confirm all 17 previously audited dead keys stay removed
  const allDefinedKeys = new Set([
    ...Object.keys(collectLeaves(viewsKnowledgeEn as unknown as Record<string, unknown>)),
    ...Object.keys(collectLeaves(viewsKnowledgeV2En as unknown as Record<string, unknown>)),
    ...Object.keys(collectLeaves(viewsKnowledgeV3En as unknown as Record<string, unknown>)),
  ])
  const removedDeadKeys = [
    "knowledge.subtitle",
    "knowledge.modes.indexing",
    "knowledge.actions.refresh",
    "knowledge.actions.runSearch",
    "knowledge.xray.scoreTotal",
    "knowledge.modals.actionFailed",
    "knowledgeV2.autoTune.run.estimateLoading",
    "knowledgeV2.autoTune.run.runningBtn",
    "knowledgeV2.autoTune.results.paramField",
    "knowledgeV2.autoTune.results.paramCurrent",
    "knowledgeV2.autoTune.results.paramNext",
    "knowledgeV2.mcp.readOnlyBadge",
    "knowledgeV3.welcome.dropZoneTitle",
    "knowledgeV3.wiki.compilingBtn",
    "knowledgeV3.wiki.strategyDirectContext",
    "knowledgeV3.wiki.strategyWikiIndex",
    "knowledgeV3.wiki.strategyHybridBm25",
  ]
  for (const dead of removedDeadKeys) {
    expect(allDefinedKeys.has(dead), `Dead key resurrected: ${dead}`).toBe(false)
  }

  // Zero hardcoded CJK characters in non-comment code across citation, knowledge, & dialog files
  const guardedFiles = [
    join(SRC_ROOT, "components/ai/CitationBlocks.tsx"),
    join(SRC_ROOT, "components/ai/inlineTokenDom.ts"),
    join(SRC_ROOT, "lib/nativeDialog.ts"),
    join(SRC_ROOT, "components/settings/RagModelsSection.tsx"),
    join(SRC_ROOT, "components/settings/RagModelsDiscoveryBar.tsx"),
    join(SRC_ROOT, "hooks/useKnowledgeSyncManager.ts"),
    join(SRC_ROOT, "hooks/useKnowledgeV3Actions.ts"),
    join(SRC_ROOT, "hooks/useComposerKnowledgeDrop.ts"),
    ...walkSourceFiles(join(SRC_ROOT, "components/knowledge")),
    join(SRC_ROOT, "components/workbench/KnowledgeMentionPopup.tsx"),
    join(SRC_ROOT, "components/workbench/KnowledgeMountPill.tsx"),
    join(SRC_ROOT, "components/workbench/KnowledgeComposerDropDialog.tsx"),
  ]
  for (const file of guardedFiles) {
    const codeOnly = stripComments(readFileSync(file, "utf8"))
    const cjkMatch = codeOnly.match(/[\u4e00-\u9fff]+/)
    expect(cjkMatch, `Hardcoded CJK found in ${file}: ${cjkMatch?.[0] ?? ""}`).toBeNull()
  }

  // Runtime EN/ZH switch verification for CitationBlocks + nativeDialog
  const prevLang = i18n.language
  try {
    await i18n.changeLanguage("en")
    const sourcesHtmlEn = renderToStaticMarkup(
      <SourcesBlock
        sources={[{ id: "s1", index: 1, title: "Spec", url: "https://example.com/spec", domain: "example.com", kind: "web" }]}
      />,
    )
    expect(sourcesHtmlEn).toContain("Sources")
    expect(sourcesHtmlEn).not.toContain("参考来源")

    const pillHtmlEn = renderToStaticMarkup(
      <InlineCitationPill
        sources={[
          { id: "s1", index: 1, title: "A", url: "https://a.example.com", domain: "a.example.com", kind: "web" },
          { id: "s2", index: 2, title: "B", url: "https://b.example.com", domain: "b.example.com", kind: "web" },
        ]}
      />,
    )
    expect(pillHtmlEn).toContain("a.example.com +1")
    expect(pillHtmlEn).not.toMatch(/[\u4e00-\u9fff]/)

    await expect(pickNativeFolder({ win: {} })).rejects.toThrow(/Native OS folder picker is not supported/i)

    await i18n.changeLanguage("zh-CN")
    const sourcesHtmlZh = renderToStaticMarkup(
      <SourcesBlock
        sources={[{ id: "s1", index: 1, title: "Spec", url: "https://example.com/spec", domain: "example.com", kind: "web" }]}
      />,
    )
    expect(sourcesHtmlZh).toContain("参考来源")
    await expect(pickNativeFolder({ win: {} })).rejects.toThrow("不支持系统原生文件夹选择器")
  } finally {
    await i18n.changeLanguage(prevLang)
  }

  // Radix a11y: all 4 previously missing Knowledge Dialogs now render <DialogDescription>
  const modalsSrc = readFileSync(join(SRC_ROOT, "components/knowledge/KnowledgeModals.tsx"), "utf8")
  const confirmSrc = readFileSync(join(SRC_ROOT, "components/knowledge/KnowledgeConfirmModals.tsx"), "utf8")
  expect(modalsSrc).toContain("<DialogDescription>{t(\"knowledge.modals.createDesc\")}</DialogDescription>")
  expect(modalsSrc).toContain("<DialogDescription>{t(\"knowledge.modals.linkFolderDesc\")}</DialogDescription>")
  expect(modalsSrc).toContain("<DialogDescription>{t(\"knowledge.modals.newNoteDesc\")}</DialogDescription>")
  expect(confirmSrc).toContain("<DialogDescription>{t(\"knowledge.modals.remoteDesc\")}</DialogDescription>")

  // inlineTokenDom.ts uses i18n rather than literal "移除"
  const inlineDomSrc = readFileSync(join(SRC_ROOT, "components/ai/inlineTokenDom.ts"), "utf8")
  expect(inlineDomSrc).toContain('i18n.t("common.remove")')
})

// ============================================================================
// Positive Control 2: Dynamic V3 Provider options in RagModelsSection
// ============================================================================
test("PC-2 (GUI-P2-1): RagModelsSection dynamically renders V3-discovered providers (deepseek/openrouter/gemini/custom) without falling back to OpenAI", async () => {
  const discovered: DiscoveredProviderOption[] = [
    {
      id: "prof-ds",
      provider: "deepseek",
      profileName: "DeepSeek Prod",
      recommendedModel: "deepseek-embedding",
      baseUrl: "https://api.deepseek.com/v1",
      dimensions: 1024,
      reuseProviderProfile: "deepseek-prod",
    },
    {
      id: "prof-or",
      provider: "openrouter",
      profileName: "OpenRouter",
      recommendedModel: "openai/text-embedding-3-small",
      baseUrl: "https://openrouter.ai/api/v1",
      dimensions: 1536,
      reuseProviderProfile: "openrouter-main",
    },
    {
      id: "prof-gm",
      provider: "gemini",
      profileName: "Google Gemini",
      recommendedModel: "text-embedding-004",
      dimensions: 768,
      apiKeyRef: "GEMINI_API_KEY",
    },
    {
      id: "prof-custom",
      provider: "custom-vllm",
      profileName: "Internal vLLM",
      recommendedModel: "bge-m3",
      baseUrl: "http://10.0.0.5:8000/v1",
    },
  ]

  // 1) Pure helper guarantees
  const merged = mergeRagProviderOptions({
    baseOptions: BASE_EMBEDDING_PROVIDERS,
    currentProvider: "deepseek",
    discoveredProviders: discovered,
  })
  expect(merged.map((o) => o.id)).toContain("deepseek")
  expect(merged.map((o) => o.id)).toContain("openrouter")
  expect(merged.map((o) => o.id)).toContain("gemini")
  expect(merged.map((o) => o.id)).toContain("custom-vllm")
  expect(formatRagProviderLabel("deepseek")).toBe("DeepSeek")
  expect(formatRagProviderLabel("openrouter")).toBe("OpenRouter")
  expect(formatRagProviderLabel("gemini")).toBe("Google Gemini")
  expect(resolveSelectedProviderValue("deepseek", merged, "openai")).toBe("deepseek")
  expect(resolveSelectedProviderValue("openrouter", merged, "openai")).toBe("openrouter")
  expect(resolveSelectedProviderValue("gemini", merged, "openai")).toBe("gemini")

  // 2) Component rendering positive control for each non-OpenAI provider
  for (const [providerId, expectedLabel] of [
    ["deepseek", "DeepSeek"],
    ["openrouter", "OpenRouter"],
    ["gemini", "Google Gemini"],
  ] as const) {
    const html = renderToStaticMarkup(
      <RagModelsSection
        value={{
          ...BASE_RAG_MODELS,
          embedding: { ...BASE_RAG_MODELS.embedding, provider: providerId, model: `${providerId}-embed` },
        }}
        discoveredProviders={discovered}
        onSave={async () => {}}
      />,
    )
    const selectMatch = html.match(/<select[^>]*data-testid="rag-embedding-provider-select"[^>]*>([\s\S]*?)<\/select>/)
    expect(selectMatch).not.toBeNull()
    const selectInner = selectMatch![1]
    // The selected option MUST be the real provider, NEVER "openai"!
    expect(selectInner).toContain(`<option value="${providerId}" selected="">`)
    expect(selectInner).not.toContain('<option value="openai" selected="">')
    expect(selectInner).toContain(expectedLabel)
  }

  // 3) Interactive 1-click discovery apply inside RagModelsSection
  const initialDiscovery: ModelDiscoveryResponse = {
    ollama: { reachable: true, baseUrl: "http://127.0.0.1:11434", installedModels: ["nomic-embed-text"] },
    reusableProviders: discovered,
    hasActiveEmbedding: false,
  }
  const { http } = makeMockHttp()
  const kbV3Client = new KnowledgeV3ApiClient(http)
  const appliedPayloads: unknown[] = []
  kbV3Client.applyDiscoveredModel = async (req) => {
    appliedPayloads.push(req)
    return {
      applied: true,
      ragModels: {
        ...BASE_RAG_MODELS,
        embedding: {
          ...BASE_RAG_MODELS.embedding,
          provider: req.provider || "deepseek",
          model: req.model || "deepseek-embedding",
          baseUrl: req.baseUrl || "",
          reuseProviderProfile: req.reuseProviderProfile || "",
        },
      },
      datasetsMarkedReindex: 1,
    }
  }
  const toasts: string[] = []
  await withMinimalDom(async ({ container, mount }) => {
    await mount(
      <RagModelsSection
        value={BASE_RAG_MODELS}
        kbV3Client={kbV3Client}
        initialDiscovery={initialDiscovery}
        onSave={async () => {}}
        onToast={(m) => toasts.push(m)}
      />,
    )

    const dsBtn = container.querySelector?.('[data-testid="rag-discovered-provider-deepseek"]')
    const ollamaBtn = container.querySelector?.('[data-testid="rag-discovered-ollama-nomic-embed-text"]')
    expect(dsBtn).not.toBeNull()
    expect(ollamaBtn).not.toBeNull()

    await act(async () => {
      ;(getReactProps(dsBtn!).onClick as () => void)?.()
    })
    expect(appliedPayloads.length).toBe(1)
    expect((appliedPayloads[0] as { provider?: string }).provider).toBe("deepseek")
    expect(toasts.length).toBe(1)

    const embSelect = container.querySelector?.('[data-testid="rag-embedding-provider-select"]')
    expect(getReactProps(embSelect!).value).toBe("deepseek")
  })

  // 4) Navigation copy alignment: points to Models (not Settings)
  expect(viewsKnowledgeV3En.knowledgeV3.upgrade.openSettingsBtn).toContain("Models")
  expect(viewsKnowledgeV3En.knowledgeV3.upgrade.openSettingsBtn).not.toContain("Open Settings")
  expect(viewsKnowledgeV3Zh.knowledgeV3.upgrade.openSettingsBtn).toContain("模型配置")
})

// ============================================================================
// Positive Control 3: Unsaved edit confirmation guard (Wiki & Eval)
// ============================================================================
test("PC-3 (GUI-P2-2): Dirty Wiki page & Eval dataset edits trigger confirmation dialog instead of silently discarding drafts", async () => {
  const pageArch: WikiPageSummary = {
    slug: "arch",
    title: "Architecture",
    summary: "Arch summary",
    aliases: [],
    tags: [],
    humanEdited: false,
    conflictCount: 0,
    outboundLinks: [],
    backlinks: [],
    sourceDocIds: ["doc-1"],
  }
  const pageOverview: WikiPageSummary = {
    ...pageArch,
    slug: "overview",
    title: "Overview",
    summary: "Overview summary",
  }
  const sampleIndex: WikiIndexResponse = {
    datasetId: BASE_DATASET.id,
    datasetName: BASE_DATASET.name,
    wikiRevision: 2,
    pageCount: 2,
    obsidianVault: false,
    indexMarkdown: "# Index",
    pages: [pageArch, pageOverview],
  }
  const pageDetails: Record<string, WikiPageDetail> = {
    arch: {
      datasetId: BASE_DATASET.id,
      slug: "arch",
      title: "Architecture",
      summary: "Arch summary",
      markdownBody: "Original arch content",
      humanEdited: false,
      wikiRevision: 2,
      aliases: [],
      tags: [],
      outboundLinks: [],
      backlinks: [],
      sourceDocIds: ["doc-1"],
      sourceCitations: [],
      conflicts: [],
    },
    overview: {
      datasetId: BASE_DATASET.id,
      slug: "overview",
      title: "Overview",
      summary: "Overview summary",
      markdownBody: "Original overview content",
      humanEdited: false,
      wikiRevision: 2,
      aliases: [],
      tags: [],
      outboundLinks: [],
      backlinks: [],
      sourceDocIds: ["doc-1"],
      sourceCitations: [],
      conflicts: [],
    },
  }

  // Part A: Wiki unsaved edit guard
  await withMinimalDom(async ({ doc, container, mount }) => {
    const { http } = makeMockHttp()
    const kbClient = new KnowledgeApiClient(http)
    const kbV3Client = new KnowledgeV3ApiClient(http)
    const loadedSlugs: string[] = []
    kbV3Client.getWikiIndex = async () => sampleIndex
    kbV3Client.getWikiPage = async (_dsId, slug) => {
      loadedSlugs.push(slug)
      return pageDetails[slug]
    }

    const dirtyStates: boolean[] = []
    await mount(
      <KnowledgeWikiTab
        dataset={BASE_DATASET}
        kbClient={kbClient}
        kbV3Client={kbV3Client}
        isLocalTarget={true}
        initialIndex={sampleIndex}
        onRefreshDatasets={async () => {}}
        onDirtyChange={(d) => dirtyStates.push(d)}
        onToast={() => {}}
      />,
    )

    // Select `arch` and enter edit mode
    const archBtn = (container.querySelectorAll?.("button") ?? []).find((b) =>
      b.textContent.includes("Architecture"),
    )
    expect(archBtn).toBeDefined()
    await act(async () => {
      ;(getReactProps(archBtn!).onClick as () => void)?.()
    })
    expect(loadedSlugs).toEqual(["arch"])

    const editBtn = container.querySelector?.('[data-testid="kb-wiki-edit-btn"]')
    expect(editBtn).not.toBeNull()
    await act(async () => {
      ;(getReactProps(editBtn!).onClick as () => void)?.()
    })

    // Modify body to create dirty state
    const textarea = container.querySelector?.("textarea")
    expect(textarea).not.toBeNull()
    await act(async () => {
      ;(getReactProps(textarea!).onChange as (e: { target: { value: string } }) => void)?.({
        target: { value: "Modified unsaved Wiki draft" },
      })
    })
    expect(dirtyStates[dirtyStates.length - 1]).toBe(true)

    // Attempt switching to `overview` -> MUST prompt confirm dialog and NOT discard draft
    const overviewBtn = (container.querySelectorAll?.("button") ?? []).find((b) =>
      b.textContent.includes("Overview"),
    )
    expect(overviewBtn).toBeDefined()
    await act(async () => {
      ;(getReactProps(overviewBtn!).onClick as () => void)?.()
    })

    expect(doc.querySelector('[data-testid="kb-unsaved-confirm-dialog"]')).not.toBeNull()
    expect(loadedSlugs).toEqual(["arch"])
    expect(getReactProps(container.querySelector!("textarea")!).value).toBe("Modified unsaved Wiki draft")

    // Click "Stay" -> dialog closes, draft stays intact
    const stayBtn = doc.querySelector('[data-testid="kb-unsaved-stay-btn"]')
    expect(stayBtn).not.toBeNull()
    await act(async () => {
      ;(getReactProps(stayBtn!).onClick as () => void)?.()
    })
    expect(doc.querySelector('[data-testid="kb-unsaved-confirm-dialog"]')).toBeNull()
    expect(loadedSlugs).toEqual(["arch"])
    expect(getReactProps(container.querySelector!("textarea")!).value).toBe("Modified unsaved Wiki draft")

    // Trigger switch again and click "Discard" -> switches to `overview`
    await act(async () => {
      ;(getReactProps(overviewBtn!).onClick as () => void)?.()
    })
    const discardBtn = doc.querySelector('[data-testid="kb-unsaved-discard-btn"]')
    expect(discardBtn).not.toBeNull()
    await act(async () => {
      ;(getReactProps(discardBtn!).onClick as () => void)?.()
    })
    expect(loadedSlugs).toEqual(["arch", "overview"])
  })

  // Part B: Eval editor unsaved edit guard on tab switch
  await withMinimalDom(async ({ doc, container, mount }) => {
    const { http } = makeMockHttp()
    const kbV2Client = new KnowledgeV2ApiClient(http)
    const initialEval: EvalDatasetRecord = {
      datasetId: BASE_DATASET.id,
      updatedAt: 1700000001000,
      cases: [
        {
          caseId: "case-1",
          query: "Original eval question?",
          expectedDocumentIds: ["doc-1"],
          expectedKeywords: ["architecture"],
          difficulty: "medium",
        },
      ],
    }
    kbV2Client.getEvalDataset = async () => initialEval
    kbV2Client.getLastAutoTuneReport = async () => ({ hasReport: false })
    kbV2Client.estimateAutoTune = async () => ({
      datasetId: BASE_DATASET.id,
      datasetName: BASE_DATASET.name,
      mode: "FAST_RETRIEVAL",
      useLlmJudge: false,
      caseCount: 1,
      documentCount: 4,
      variantCount: 4,
      reindexedVariantCount: 0,
      estimatedEmbeddingCalls: 0,
      estimatedLlmCalls: 0,
      estimatedJudgeCalls: 0,
      embeddingConfigured: false,
      rerankerConfigured: false,
      llmConfigured: true,
      restrictedToLexicalOnly: true,
      candidateVariantNames: ["baseline", "bm25-tight"],
      warnings: [],
    })

    const evalDirtyEvents: boolean[] = []
    await mount(
      <KnowledgeAutoTuneDrawer
        width={380}
        dataset={BASE_DATASET}
        kbV2Client={kbV2Client}
        initialTab="eval"
        initialEvalDataset={initialEval}
        onRefreshDatasets={async () => {}}
        onRequestShadowReindex={() => {}}
        onEvalDirtyChange={(d) => evalDirtyEvents.push(d)}
        onToast={() => {}}
        onClose={() => {}}
      />,
    )

    // Edit case query to make Eval editor dirty
    const caseCard = container.querySelector?.('[data-testid="kb-eval-case-0"]')
    expect(caseCard).not.toBeNull()
    const queryInput = caseCard!.querySelector?.("input")
    expect(queryInput).not.toBeNull()
    await act(async () => {
      ;(getReactProps(queryInput!).onChange as (e: { target: { value: string } }) => void)?.({
        target: { value: "Dirty unsaved eval question?" },
      })
    })
    expect(evalDirtyEvents[evalDirtyEvents.length - 1]).toBe(true)

    // Attempt switching to Run tab -> MUST prompt confirm dialog and stay on Eval tab
    const runTabBtn = container.querySelector?.('[data-testid="kb-autotune-tab-run"]')
    expect(runTabBtn).not.toBeNull()
    await act(async () => {
      ;(getReactProps(runTabBtn!).onClick as () => void)?.()
    })

    expect(doc.querySelector('[data-testid="kb-unsaved-confirm-dialog"]')).not.toBeNull()
    const caseCardStill = container.querySelector?.('[data-testid="kb-eval-case-0"]')
    expect(caseCardStill).not.toBeNull()
    expect(getReactProps(caseCardStill!.querySelector!("input")!).value).toBe(
      "Dirty unsaved eval question?",
    )

    // Click "Stay" -> keeps dirty draft on Eval tab
    const stayBtn = doc.querySelector('[data-testid="kb-unsaved-stay-btn"]')
    await act(async () => {
      ;(getReactProps(stayBtn!).onClick as () => void)?.()
    })
    expect(doc.querySelector('[data-testid="kb-unsaved-confirm-dialog"]')).toBeNull()
    expect(container.querySelector?.('[data-testid="kb-eval-case-0"]')).not.toBeNull()

    // Trigger tab switch again and click "Discard" -> switches to Run tab and clears dirty
    await act(async () => {
      ;(getReactProps(runTabBtn!).onClick as () => void)?.()
    })
    const discardBtn = doc.querySelector('[data-testid="kb-unsaved-discard-btn"]')
    await act(async () => {
      ;(getReactProps(discardBtn!).onClick as () => void)?.()
    })
    expect(container.querySelector?.('[data-testid="kb-eval-case-0"]')).toBeNull()
    expect(evalDirtyEvents[evalDirtyEvents.length - 1]).toBe(false)
  })
})

// ============================================================================
// Group 1 (GUI-P2-1): WorkbenchHeader, CommandPalette, RightDock & Citation Batch
// ============================================================================
test("GUI-P2-1: Single-track Knowledge header/naming, CommandPalette knowledge entry, RightDock switch-back, and multi-citation batch stepping", async () => {
  // 1) Knowledge is a single-track view: WorkbenchHeader hides cleanly (no double top bar),
  //    KnowledgeHeaderBar owns the single localized title ("知识库" / "Knowledge"), and
  //    KnowledgeTreeSidebar owns the aligned top-left Back button.
  const baseHeaderProps = {
    navPage: "knowledge" as const,
    workbenchTab: "chat" as const,
    showWorkbenchTabs: false,
    isEmptyLanding: true,
    isMobileViewport: false,
    isMac: false,
    workspaceName: "ai4j-sdk",
    sessionTitle: "",
    hasPairedDeviceToken: false,
    modeInfo: { label: "Standard", desc: "General", icon: null },
    agentsSnapshot: null,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    files: [],
    deliverables: [],
    activeGoal: null,
    enabledPluginCount: 0,
    turnsCount: 0,
    trajectoryCount: 0,
    pluginConversationViews: [],
    rightDockOpen: false,
    rightDockTab: "overview" as const,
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
  }
  const kbHeaderProps = {
    activeDataset: null,
    isMounted: false,
    rightDrawer: "none" as const,
    syncingDatasetId: null,
    syncProgress: null,
    onToggleMount: () => {},
    onRequestReindex: () => {},
    onToggleDrawer: () => {},
    onOpenCommandPalette: () => {},
  }
  const prevLang = i18n.language
  try {
    // Unified naming: navTitle === pageTitle with zero "知识库工作台" / "Knowledge Workspace" drift
    expect(viewsKnowledgeZh.knowledge.navTitle).toBe("知识库")
    expect(viewsKnowledgeZh.knowledge.pageTitle).toBe("知识库")
    expect(viewsKnowledgeEn.knowledge.navTitle).toBe("Knowledge")
    expect(viewsKnowledgeEn.knowledge.pageTitle).toBe("Knowledge")
    expect(JSON.stringify(viewsKnowledgeZh)).not.toContain("知识库工作台")
    expect(JSON.stringify(viewsKnowledgeEn)).not.toContain("Knowledge Workspace")

    await i18n.changeLanguage("en")
    const workbenchHeaderEn = renderToStaticMarkup(
      <TooltipProvider>
        <WorkbenchHeader {...baseHeaderProps} />
      </TooltipProvider>,
    )
    expect(workbenchHeaderEn).toBe("")

    const kbHeaderEn = renderToStaticMarkup(
      <TooltipProvider>
        <KnowledgeHeaderBar {...kbHeaderProps} />
      </TooltipProvider>,
    )
    expect(kbHeaderEn).toContain("<h1")
    expect(kbHeaderEn).toContain(viewsKnowledgeEn.knowledge.pageTitle)
    expect(kbHeaderEn).not.toContain("Knowledge Workspace")

    await i18n.changeLanguage("zh-CN")
    const kbHeaderZh = renderToStaticMarkup(
      <TooltipProvider>
        <KnowledgeHeaderBar {...kbHeaderProps} />
      </TooltipProvider>,
    )
    expect(kbHeaderZh).toContain(viewsKnowledgeZh.knowledge.pageTitle)
    expect(kbHeaderZh).not.toContain("知识库工作台")

    const kbSidebarZh = renderToStaticMarkup(
      <TooltipProvider>
        <KnowledgeTreeSidebar
          width={268}
          datasets={[]}
          activeDatasetId={null}
          activeDocumentId={null}
          documentsByDataset={{}}
          syncingDatasetId={null}
          uploadingDatasetId={null}
          onSelectDataset={() => {}}
          onSelectDocument={() => {}}
          onOpenCreateDataset={() => {}}
          onOpenLinkFolder={() => {}}
          onOpenCreateNote={() => {}}
          onOpenConnectRemote={() => {}}
          onUploadFiles={() => {}}
          onSyncDataset={() => {}}
          onRequestDeleteDataset={() => {}}
          onRequestDeleteDocument={() => {}}
          onBackToWorkbench={() => {}}
        />
      </TooltipProvider>,
    )
    expect(kbSidebarZh).toContain('data-testid="knowledge-back-to-workbench"')
  } finally {
    await i18n.changeLanguage(prevLang)
  }

  // 2) CommandPaletteModal includes `nav:knowledge` entry & invokes onNavigate("knowledge")
  await withMinimalDom(async ({ doc, container }) => {
    const navigated: string[] = []
    let closed = false
    const root = createRoot(container as unknown as Element)
    await act(async () => {
      root.render(
        <CommandPaletteModal
          open={true}
          onClose={() => { closed = true }}
          theme="light"
          mode="standard"
          sidebarOpen={true}
          sessions={[]}
          activeSessionId={null}
          onNewSession={() => {}}
          onResumeSession={() => {}}
          onNavigate={(page) => navigated.push(page)}
          onChangeMode={() => {}}
          onToggleTheme={() => {}}
          onToggleSidebar={() => {}}
          onToggleRightDock={() => {}}
          onOpenPreview={() => {}}
          onCompact={() => {}}
          onUndo={() => {}}
          onExportMarkdown={() => {}}
          onOpenShortcuts={() => {}}
        />,
      )
    })

    const buttons = doc.querySelectorAll("button")
    const kbBtn = buttons.find((b) =>
      b.textContent.includes(i18n.t("knowledge.pageTitle")) &&
      b.textContent.includes(i18n.t("knowledge.chat.paletteSubtitle")),
    )
    expect(kbBtn).toBeDefined()
    await act(async () => {
      ;(getReactProps(kbBtn!).onClick as () => void)?.()
    })
    expect(navigated).toEqual(["knowledge"])
    expect(closed).toBe(true)

    await act(async () => { root.unmount() })
  })

  // 3) SidePanelHost exposes knowledge switch-back button when citations exist & hides when none
  const dockTabsSelected: string[] = []
  const sampleKbCitation: KnowledgeCitationItem = {
    citationId: "S1",
    datasetId: BASE_DATASET.id,
    documentId: "doc-1",
    chunkId: "c-1",
    sourceName: "alpha.md",
    snippet: "Alpha passage",
    scope: "REMOTE",
  }
  const { http: dockKbHttp } = makeMockHttp()
  const dockKbClient = new KnowledgeApiClient(dockKbHttp)
  const stubDockClient = {
    resolveRawFileUrl: (p: string) => p,
    listFileTree: async () => ({ entries: [] }),
    searchFiles: async () => [],
    getJobOutput: async () => ({ output: "" }),
  } as never
  await withMinimalDom(async ({ container, mount }) => {
    await mount(
      <TooltipProvider>
        <SidePanelHost
          open={true}
          activeTarget="changes"
          onSelectTarget={(tab) => dockTabsSelected.push(tab)}
          onClose={() => {}}
          width={420}
          onResizeWidth={() => {}}
          client={stubDockClient}
          jobs={{ runningCount: 0, totalCount: 0, jobs: [] }}
          agents={null}
          deliverables={[]}
          selectedDeliverable={null}
          onSelectDeliverable={() => {}}
          previewFile={null}
          modifiedFiles={[]}
          onOpenFile={() => {}}
          onKillJob={() => {}}
          onRefreshJobs={() => {}}
          kbClient={dockKbClient}
          knowledgeCitationTarget={{ citation: sampleKbCitation, allCitations: [sampleKbCitation] }}
        />
      </TooltipProvider>,
    )
    const kbTabBtn = container.querySelector?.('[data-testid="side-panel-knowledge-btn"]')
    expect(kbTabBtn).not.toBeNull()
    await act(async () => {
      ;(getReactProps(kbTabBtn!).onClick as () => void)?.()
    })
    expect(dockTabsSelected).toEqual(["knowledge"])
  })

  const headerWithoutCitationHtml = renderToStaticMarkup(
    <TooltipProvider>
      <SidePanelHost
        open={true}
        activeTarget="changes"
        onSelectTarget={() => {}}
        onClose={() => {}}
        width={420}
        onResizeWidth={() => {}}
        client={stubDockClient}
        jobs={{ runningCount: 0, totalCount: 0, jobs: [] }}
        agents={null}
        deliverables={[]}
        selectedDeliverable={null}
        onSelectDeliverable={() => {}}
        previewFile={null}
        modifiedFiles={[]}
        onOpenFile={() => {}}
        onKillJob={() => {}}
        onRefreshJobs={() => {}}
        kbClient={dockKbClient}
        knowledgeCitationTarget={null}
      />
    </TooltipProvider>,
  )
  expect(headerWithoutCitationHtml).not.toContain('data-testid="side-panel-knowledge-btn"')

  // 4) KnowledgeCitationDockPane steps through multi-citation batch (Next / Prev / Chip)
  const c1: KnowledgeCitationItem = {
    citationId: "S1",
    datasetId: BASE_DATASET.id,
    documentId: "doc-1",
    chunkId: "c-1",
    sourceName: "alpha.md",
    snippet: "Alpha passage",
    scope: "REMOTE",
  }
  const c2: KnowledgeCitationItem = { ...c1, citationId: "S2", documentId: "doc-2", chunkId: "c-2", sourceName: "beta.md", snippet: "Beta passage" }
  const c3: KnowledgeCitationItem = { ...c1, citationId: "S3", documentId: "doc-3", chunkId: "c-3", sourceName: "gamma.md", snippet: "Gamma passage" }
  const { http } = makeMockHttp()
  const kbClient = new KnowledgeApiClient(http)
  const selectedTargets: string[] = []

  await withMinimalDom(async ({ container }) => {
    const root = createRoot(container as unknown as Element)
    await act(async () => {
      root.render(
        <KnowledgeCitationDockPane
          kbClient={kbClient}
          target={{ citation: c1, allCitations: [c1, c2, c3] }}
          onSelectTarget={(next) => selectedTargets.push(next.citation.citationId)}
        />,
      )
    })

    expect(container.querySelector?.('[data-testid="kb-dock-citation-batch-bar"]')).not.toBeNull()
    expect(container.querySelector?.('[data-testid="kb-dock-citation-counter"]')?.textContent).toBe("1/3")
    expect(container.textContent).toContain("alpha.md")

    await act(async () => {
      ;(getReactProps(container.querySelector!('[data-testid="kb-dock-citation-next"]')!).onClick as () => void)?.()
    })
    expect(container.querySelector?.('[data-testid="kb-dock-citation-counter"]')?.textContent).toBe("2/3")
    expect(container.textContent).toContain("beta.md")

    await act(async () => {
      ;(getReactProps(container.querySelector!('[data-testid="kb-dock-citation-chip-S3"]')!).onClick as () => void)?.()
    })
    expect(container.querySelector?.('[data-testid="kb-dock-citation-counter"]')?.textContent).toBe("3/3")
    expect(container.textContent).toContain("gamma.md")

    await act(async () => {
      ;(getReactProps(container.querySelector!('[data-testid="kb-dock-citation-prev"]')!).onClick as () => void)?.()
    })
    expect(container.querySelector?.('[data-testid="kb-dock-citation-counter"]')?.textContent).toBe("2/3")
    expect(selectedTargets).toEqual(["S2", "S3", "S2"])

    await act(async () => { root.unmount() })
  })
})

// ============================================================================
// Group 2 (GUI-P2-2): Per-dataset Sync AbortController, partial upload, loadDocuments
// ============================================================================
test("GUI-P2-2: Per-dataset sync concurrency & cancel, partial multi-file upload refresh, and decoupled KnowledgeView.loadDocuments", async () => {
  // 1) Per-dataset concurrent sync & isolated abort
  const signals = new Map<string, AbortSignal>()
  const resolvers = new Map<string, { resolve: () => void; reject: (err: unknown) => void }>()
  let manager!: KnowledgeSyncManager
  const toasts: string[] = []
  let refreshedCount = 0

  function SyncHarness() {
    manager = useKnowledgeSyncManager({
      kbClient: {
        syncDatasetStream: (datasetId, _onProgress, signal) => {
          if (signal) signals.set(datasetId, signal)
          return new Promise<void>((resolve, reject) => {
            resolvers.set(datasetId, { resolve, reject })
            signal?.addEventListener("abort", () => {
              const err = new Error("Aborted")
              err.name = "AbortError"
              reject(err)
            })
          })
        },
      },
      onRefreshDatasets: async () => { refreshedCount += 1 },
      onLoadDocuments: async () => {},
      onToast: (m) => toasts.push(m),
    })
    return <div data-sync-count={Object.keys(manager.syncingByDataset).length} />
  }

  await withMinimalDom(async ({ container }) => {
    const root = createRoot(container as unknown as Element)
    await act(async () => { root.render(<SyncHarness />) })

    let pA!: Promise<void>
    let pB!: Promise<void>
    await act(async () => {
      pA = manager.startSync("ds-a")
      pB = manager.startSync("ds-b")
    })
    expect(manager.isSyncing("ds-a")).toBe(true)
    expect(manager.isSyncing("ds-b")).toBe(true)

    // Cancel dataset A only -> dataset B must remain active and un-aborted!
    await act(async () => {
      manager.cancelSync("ds-a")
      await pA
    })
    expect(signals.get("ds-a")?.aborted).toBe(true)
    expect(signals.get("ds-b")?.aborted).toBe(false)
    expect(manager.isSyncing("ds-a")).toBe(false)
    expect(manager.isSyncing("ds-b")).toBe(true)
    expect(toasts).toContain(i18n.t("knowledge.modals.syncCancelled"))

    await act(async () => {
      resolvers.get("ds-b")?.resolve()
      await pB
    })
    expect(manager.isSyncing("ds-b")).toBe(false)
    expect(refreshedCount).toBeGreaterThanOrEqual(2)

    await act(async () => { root.unmount() })
  })

  // 2) Partial multi-file upload failure STILL refreshes datasets & documents
  let refreshCalls = 0
  let loadDocCalls = 0
  let uploadAttempt = 0
  const fakeFiles = [
    { name: "ok.md", type: "text/markdown" } as File,
    { name: "bad.pdf", type: "application/pdf" } as File,
  ]
  const batchRes = await uploadKnowledgeFilesBatch(
    {
      uploadDocument: async () => {
        uploadAttempt += 1
        if (uploadAttempt === 2) throw new Error("PDF parse error")
      },
      refreshDatasets: async () => { refreshCalls += 1 },
      loadDocuments: async () => { loadDocCalls += 1 },
      readFileBase64: async () => "Zm9v",
    },
    BASE_DATASET.id,
    fakeFiles,
  )
  expect(batchRes).toEqual({ uploadedCount: 1, totalCount: 2, errorMessage: "PDF parse error" })
  expect(refreshCalls).toBe(1)
  expect(loadDocCalls).toBe(1)

  // 3) KnowledgeView.loadDocuments uses datasetsRef (decoupled from datasets array churn)
  const kvSrc = readFileSync(join(SRC_ROOT, "components/knowledge/KnowledgeView.tsx"), "utf8")
  expect(kvSrc).toMatch(/const loadDocuments = useCallback\(\s*async \(datasetId: string\) => \{\s*const ds = datasetsRef\.current\.find/)
  expect(kvSrc).toMatch(/\[kbClient\],\s*\)/)
})

// ============================================================================
// Group 2 (GUI-P2-2/P2-3/P2-4): Wiki 404 & incremental error, Distill, X-Ray,
// MentionPopup, Web browseDirectory, MCP copy error
// ============================================================================
test("GUI-P2-2/P2-3/P2-4: Wiki 404 clears stale page & incremental error toast; Distill scroll/validation/banner; X-Ray warnings/errors; MentionPopup; Remote Folder Browser; MCP copy failure", async () => {
  // 1) Wiki 404 clears stale pageDetail & handleToggleIncremental shows error toast
  const pageArch: WikiPageSummary = {
    slug: "arch",
    title: "Architecture",
    summary: "Arch summary",
    aliases: [],
    tags: [],
    humanEdited: false,
    conflictCount: 0,
    outboundLinks: [],
    backlinks: [],
    sourceDocIds: ["doc-1"],
  }
  const pageGhost: WikiPageSummary = { ...pageArch, slug: "ghost", title: "Ghost Page" }
  const idxData: WikiIndexResponse = {
    datasetId: BASE_DATASET.id,
    datasetName: BASE_DATASET.name,
    wikiRevision: 1,
    pageCount: 2,
    obsidianVault: false,
    indexMarkdown: "# Index",
    pages: [pageArch, pageGhost],
  }
  await withMinimalDom(async ({ container, mount }) => {
    const { http } = makeMockHttp()
    const kbClient = new KnowledgeApiClient(http)
    const kbV3Client = new KnowledgeV3ApiClient(http)
    kbV3Client.getWikiIndex = async () => idxData
    kbV3Client.getWikiPage = async (_dsId, slug) => {
      if (slug === "ghost") throw new Error("404 Wiki page not found")
      return {
        datasetId: BASE_DATASET.id,
        slug: "arch",
        title: "Architecture",
        summary: "Arch summary",
        markdownBody: "Stale arch content that must disappear on 404",
        humanEdited: false,
        wikiRevision: 1,
        aliases: [],
        tags: [],
        outboundLinks: [],
        backlinks: [],
        sourceDocIds: ["doc-1"],
        sourceCitations: [],
        conflicts: [],
      }
    }
    let estimateCall = 0
    kbV3Client.estimateWikiCompile = async () => {
      estimateCall += 1
      if (estimateCall === 1) {
        return {
          datasetId: BASE_DATASET.id,
          incremental: true,
          docsToProcess: 2,
          totalDocs: 4,
          docsSkipped: 2,
          estimatedLlmCalls: 2,
          estimatedInputTokens: 900,
          estimatedOutputTokens: 300,
          llmAvailable: true,
        }
      }
      throw new Error("Estimate endpoint failed")
    }

    const wikiToasts: string[] = []
    await mount(
      <KnowledgeWikiTab
        dataset={BASE_DATASET}
        kbClient={kbClient}
        kbV3Client={kbV3Client}
        isLocalTarget={true}
        initialIndex={idxData}
        onRefreshDatasets={async () => {}}
        onToast={(m) => wikiToasts.push(m)}
      />,
    )

    // Load arch, then load 404 ghost -> stale arch content MUST be cleared & not-found shown
    const archBtn = (container.querySelectorAll?.("button") ?? []).find((b) => b.textContent.includes("Architecture"))
    await act(async () => { ;(getReactProps(archBtn!).onClick as () => void)?.() })
    expect(container.textContent).toContain("Stale arch content that must disappear on 404")

    const ghostBtn = (container.querySelectorAll?.("button") ?? []).find((b) => b.textContent.includes("Ghost Page"))
    await act(async () => { ;(getReactProps(ghostBtn!).onClick as () => void)?.() })
    expect(container.textContent).not.toContain("Stale arch content that must disappear on 404")
    expect(container.querySelector?.('[data-testid="kb-wiki-page-not-found"]')).not.toBeNull()

    // Open estimate bar, then toggle incremental Switch -> rejects and surfaces toast + alert
    const openEstBtn = container.querySelector?.('[data-testid="kb-wiki-compile-btn"]')
    await act(async () => { ;(getReactProps(openEstBtn!).onClick as () => void)?.() })
    const incSwitch = container.querySelector?.('[role="switch"]')
    expect(incSwitch).not.toBeNull()
    await act(async () => {
      ;(getReactProps(incSwitch!).onClick as () => void)?.()
    })
    expect(wikiToasts).toContain("Estimate endpoint failed")
    expect(container.textContent).toContain("Estimate endpoint failed")
  })

  // 2) KnowledgeDistillModal: scroll classes, empty-turns check, selection validation, persistent commitBanner
  const distillSrc = readFileSync(join(SRC_ROOT, "components/knowledge/KnowledgeDistillModal.tsx"), "utf8")
  expect(distillSrc).toContain("max-h-[88vh] overflow-y-auto")

  const { http: distillHttp } = makeMockHttp()
  const distillV2 = new KnowledgeV2ApiClient(distillHttp)
  distillV2.commitDistill = async () => ({
    datasetId: BASE_DATASET.id,
    committedCount: 1,
    skippedCount: 0,
    documents: [],
  })

  // Empty turns with non-empty sessionId MUST disable Extract and display noTurnsHint
  const emptyDistillHtml = renderToStaticMarkup(
    <KnowledgeDistillBody
      kbV2Client={distillV2}
      datasets={[BASE_DATASET]}
      sessionId="sess-empty-1"
      turns={[]}
      onCommitted={async () => {}}
      onClose={() => {}}
    />,
  )
  expect(emptyDistillHtml).toContain(i18n.t("knowledgeV2.distill.noTurnsHint"))
  expect(emptyDistillHtml).toMatch(/data-testid="distill-extract-btn"[^>]*disabled=""/)

  // Checked candidate missing answer triggers validation warning; valid commit keeps banner without auto-closing
  const invalidCand: DistillCandidateView = {
    candidateId: "cand-1",
    title: "Caching rule",
    question: "How is cache invalidated?",
    canonicalAnswer: "",
    layer: "EXPERIENCE",
    applicabilityEntities: ["cache"],
    conflictStatus: "NONE",
    selected: true,
  }
  await withMinimalDom(async ({ container }) => {
    let closeCalled = false
    const root = createRoot(container as unknown as Element)
    await act(async () => {
      root.render(
        <KnowledgeDistillBody
          kbV2Client={distillV2}
          datasets={[BASE_DATASET]}
          sessionId="sess-1"
          turns={[{ id: "t1", role: "user", text: "hi", createdAt: 1 }]}
          initialPreview={{
            datasetId: BASE_DATASET.id,
            datasetName: BASE_DATASET.name,
            analyzedTurnCount: 1,
            candidates: [invalidCand],
          }}
          onCommitted={async () => {}}
          onClose={() => { closeCalled = true }}
        />,
      )
    })

    expect(container.querySelector?.('[data-testid="distill-validation-warning"]')).not.toBeNull()
    const commitBtn = container.querySelector?.('[data-testid="distill-commit-btn"]')
    expect(getReactProps(commitBtn!).disabled).toBe(true)

    // Fill canonicalAnswer -> validation clears, commit succeeds, commitBanner stays visible & onClose NOT called
    const answerArea = container.querySelector?.("textarea")
    await act(async () => {
      ;(getReactProps(answerArea!).onChange as (e: { target: { value: string } }) => void)?.({
        target: { value: "Invalidate by revision tag." },
      })
    })
    expect(container.querySelector?.('[data-testid="distill-validation-warning"]')).toBeNull()
    await act(async () => {
      ;(getReactProps(container.querySelector!('[data-testid="distill-commit-btn"]')!).onClick as () => void)?.()
    })
    expect(container.querySelector?.('[data-testid="distill-commit-banner"]')).not.toBeNull()
    expect(closeCalled).toBe(false)

    await act(async () => { root.unmount() })
  })

  // 3) KnowledgeXRayDrawer renders datasetErrors, trace.warnings, candidateEntities, fallback datasetId & localized Rewrite
  const xrayRes: KnowledgeSearchResponse = {
    query: "oauth timeout",
    elapsedMs: 42,
    degradedToLexical: false,
    confidenceStatus: "AMBIGUOUS_ENTITIES",
    candidateEntities: ["AuthService", "GatewayProxy"],
    datasetErrors: { "kb-remote-1": "504 Gateway Timeout" },
    trace: {
      planningDurationMs: 5,
      retrieveDurationMs: 25,
      rerankDurationMs: 12,
      queryPlan: { rewrittenQuery: "oauth token refresh timeout" },
      warnings: ["Reranker budget exceeded; top-6 truncated"],
    },
    hits: [
      {
        citationId: "S1",
        datasetId: "kb-fallback-id",
        datasetName: "",
        documentId: "doc-1",
        chunkId: "chunk-1",
        sourceName: "auth.md",
        content: "Timeout is 30s",
        score: 0.912,
      },
    ],
  }
  const xrayHtml = renderToStaticMarkup(
    <KnowledgeXRayDrawer
      width={360}
      activeDataset={BASE_DATASET}
      allDatasetIds={[BASE_DATASET.id]}
      selectedHitChunkId={null}
      searching={false}
      result={xrayRes}
      resolveMediaUrl={(u) => u}
      onRunSearch={async () => {}}
      onSelectHit={() => {}}
      onClose={() => {}}
    />,
  )
  expect(xrayHtml).toContain('data-testid="xray-dataset-errors"')
  expect(xrayHtml).toContain("504 Gateway Timeout")
  expect(xrayHtml).toContain('data-testid="xray-trace-warnings"')
  expect(xrayHtml).toContain("Reranker budget exceeded; top-6 truncated")
  expect(xrayHtml).toContain('data-testid="xray-candidate-entities"')
  expect(xrayHtml).toContain("AuthService")
  expect(xrayHtml).toContain('data-testid="xray-hit-dataset-name">kb-fallback-id</span>')
  expect(xrayHtml).toContain(i18n.t("knowledge.xray.rewriteLabel"))

  // 4) KnowledgeMentionPopup fixes DENSE_ONLY badge, ARIA listbox/option, & scrollIntoView
  const denseDataset: DatasetView = { ...BASE_DATASET, id: "kb-dense", name: "DenseKB", effectiveRetrievalMode: "DENSE_ONLY" }
  const hybridDataset: DatasetView = { ...BASE_DATASET, id: "kb-hybrid", name: "HybridKB", effectiveRetrievalMode: "HYBRID" }
  await withMinimalDom(async ({ container, scrollCalls }) => {
    function MentionHarness() {
      const [idx, setIdx] = useState(0)
      return (
        <div>
          <button type="button" data-testid="bump-idx" onClick={() => setIdx(1)}>next</button>
          <KnowledgeMentionPopup
            query="kb"
            datasets={[denseDataset, hybridDataset]}
            mountedDatasetIds={[denseDataset.id]}
            activeIndex={idx}
            onHoverIndex={setIdx}
            onPick={() => {}}
          />
        </div>
      )
    }
    const root = createRoot(container as unknown as Element)
    await act(async () => { root.render(<MentionHarness />) })

    const denseBadge = container.querySelector?.('[data-testid="kb-mention-mode-kb-dense"]')
    expect(denseBadge?.textContent).toBe(i18n.t("knowledge.modes.dense"))
    expect(denseBadge?.textContent).not.toBe(i18n.t("knowledge.modes.bm25"))

    const listbox = container.querySelector?.('[role="listbox"]')
    expect(listbox).not.toBeNull()
    const options = container.querySelectorAll?.('[role="option"]') ?? []
    expect(options.length).toBe(2)
    expect(options[0].getAttribute?.("aria-selected")).toBe("true")
    expect(options[1].getAttribute?.("aria-selected")).toBe("false")

    await act(async () => {
      ;(getReactProps(container.querySelector!('[data-testid="bump-idx"]')!).onClick as () => void)?.()
    })
    const optionsAfter = container.querySelectorAll?.('[role="option"]') ?? []
    expect(optionsAfter[1].getAttribute?.("aria-selected")).toBe("true")
    expect(scrollCalls.some((c) => c.id === "kb-mention-option-kb-hybrid")).toBe(true)

    await act(async () => { root.unmount() })
  })

  // 5) Web/remote folder browser via browseDirectory() + LinkFolderModal fallback
  const browseCalls: Array<string | undefined> = []
  const mockBrowse = async (path?: string): Promise<FsBrowseResult> => {
    browseCalls.push(path)
    if (path === "/srv/docs") {
      return {
        currentPath: "/srv/docs",
        parentPath: "/srv",
        roots: ["/"],
        shortcuts: [],
        directories: [],
      }
    }
    return {
      currentPath: "/srv",
      parentPath: "/",
      roots: ["/"],
      shortcuts: [],
      directories: [{ name: "docs", path: "/srv/docs", isGitRepo: false }],
    }
  }
  await withMinimalDom(async ({ doc, container }) => {
    const pickedPaths: string[] = []
    const root = createRoot(container as unknown as Element)
    await act(async () => {
      root.render(
        <KnowledgeRemoteFolderBrowser
          browseDirectory={mockBrowse}
          onSelectPath={(p) => pickedPaths.push(p)}
          onClose={() => {}}
        />,
      )
    })
    expect(container.querySelector?.('[data-testid="kb-folder-browser-current"]')?.textContent).toBe("/srv")
    const docsDirBtn = container.querySelector?.('[data-testid="kb-folder-entry-docs"]')
    await act(async () => { ;(getReactProps(docsDirBtn!).onClick as () => void)?.() })
    expect(container.querySelector?.('[data-testid="kb-folder-browser-current"]')?.textContent).toBe("/srv/docs")

    const selectBtn = container.querySelector?.('[data-testid="kb-folder-browser-select-btn"]')
    await act(async () => { ;(getReactProps(selectBtn!).onClick as () => void)?.() })
    expect(pickedPaths).toEqual(["/srv/docs"])

    // LinkFolderModal in remote mode (isLocalTarget=false) keeps Browse button visible & opens browser
    await act(async () => {
      root.render(
        <LinkFolderModal
          open={true}
          onOpenChange={() => {}}
          isLocalTarget={false}
          browseDirectory={mockBrowse}
          onSubmit={async () => {}}
        />,
      )
    })
    const linkBrowseBtn = doc.querySelector('[data-testid="kb-link-folder-browse-btn"]')
    expect(linkBrowseBtn).not.toBeNull()
    await act(async () => { ;(getReactProps(linkBrowseBtn!).onClick as () => void)?.() })
    expect(doc.querySelector('[data-testid="kb-remote-folder-browser"]')).not.toBeNull()

    await act(async () => { root.unmount() })
  })
  expect(browseCalls.length).toBeGreaterThanOrEqual(3)

  // 6) KnowledgeMcpBody surfaces copy failure alert + toast
  const mcpConfig: McpClientConfigPayload = {
    endpointUrl: "http://127.0.0.1:41234/mcp",
    tokenEnvVar: "AI4J_DAEMON_TOKEN",
    tokenHeader: "X-AI4J-Token",
    tools: [{ name: "kb_search", description: "Search KB" }],
    clients: {
      claudeCode: {
        http: { cliCommand: "claude mcp add kb http://127.0.0.1:41234/mcp", config: { mcpServers: {} } },
        stdio: { config: { mcpServers: {} } },
      },
      codex: { http: { config: {} }, stdio: { config: {} } },
      cursor: { http: { config: {} }, stdio: { config: {} } },
    },
  }
  await withMinimalDom(async ({ container }) => {
    const mcpToasts: string[] = []
    const root = createRoot(container as unknown as Element)
    await act(async () => {
      root.render(
        <KnowledgeMcpBody
          kbV2Client={distillV2}
          initialConfig={mcpConfig}
          onCopy={() => false}
          onToast={(m) => mcpToasts.push(m)}
          onClose={() => {}}
        />,
      )
    })
    const copyCliBtn = container.querySelector?.('[data-testid="kb-mcp-copy-cli"]')
    expect(copyCliBtn).not.toBeNull()
    await act(async () => { ;(getReactProps(copyCliBtn!).onClick as () => void)?.() })
    expect(container.querySelector?.('[data-testid="kb-mcp-copy-error"]')).not.toBeNull()
    expect(mcpToasts).toContain(i18n.t("knowledgeV2.mcp.copyFailed"))

    await act(async () => { root.unmount() })
  })
})
