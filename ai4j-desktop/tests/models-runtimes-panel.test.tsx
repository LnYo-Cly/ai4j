import { afterEach, describe, expect, test } from "bun:test"
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs"
import { join, resolve } from "node:path"
import type React from "react"
import { act } from "react"
import { createRoot } from "react-dom/client"
import { I18nextProvider } from "react-i18next"
import type { KnowledgeApiClient } from "../src/api/knowledgeClient"
import { AgentSchedulingSection } from "../src/components/agents/AgentSchedulingSection"
import { KnowledgeView } from "../src/components/knowledge/KnowledgeView"
import { MemoryView } from "../src/components/MemoryView"
import { PluginsView } from "../src/components/PluginsView"
import { ModelsAndRuntimesPanel } from "../src/components/settings/ModelsAndRuntimesPanel"
import {
  SETTINGS_ABOUT_ID,
  SETTINGS_APPEARANCE_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_GENERAL_ID,
  SETTINGS_HOST_ID,
  SETTINGS_NETWORK_ID,
  SETTINGS_USAGE_ID,
} from "../src/components/settings/SettingsSidebar"
import { SettingsView } from "../src/components/SettingsView"
import { TooltipProvider } from "../src/components/ui/tooltip"
import i18n from "../src/i18n"
import { m105En, m105Zh } from "../src/i18n/locales/viewsM105"
import type { RuntimeInstanceItem, RuntimePoolSummary } from "../src/runtimeTypes"
import type { ProviderConfigSnapshot } from "../src/types"
import type { DatasetView, KnowledgeDocumentDetail } from "../src/types/knowledge"

const ROOT = resolve(import.meta.dir, "..")

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v as Record<string, unknown>, next))
    } else {
      keys.push(next)
    }
  }
  return keys.sort()
}

import { listCachedFiles } from "./helpers/sourceScanCache"

function walkTsFiles(dir: string): string[] {
  return listCachedFiles(dir, /\.(ts|tsx)$/)
}

function countLines(relPath: string): number {
  const text = readFileSync(resolve(ROOT, relPath), "utf8")
  if (!text) return 0
  return text.replace(/\r\n/g, "\n").replace(/\n$/, "").split("\n").length
}

// ============================================================================
// Lightweight zero-dependency DOM harness for mounted React 19 tests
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
  checked?: boolean
  selected?: boolean
  defaultSelected?: boolean
  disabled?: boolean
  type?: string
  readonly options?: FakeNode[]
  style?: Record<string, unknown>
  className?: string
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
  matches: (selector: string) => boolean
  closest: (selector: string) => FakeNode | null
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
  blur: () => void
  scrollIntoView: () => void
  getBoundingClientRect: () => {
    x: number
    y: number
    top: number
    left: number
    right: number
    bottom: number
    width: number
    height: number
  }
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
  createTreeWalker: (root: FakeNode) => { nextNode: () => FakeNode | null }
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
}

function createMinimalDom(innerWidth = 1440) {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  const storage = new Map<string, string>()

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
      get options() {
        return this.querySelectorAll("option")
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
      className: "",
      attrs,
      listeners,
      get firstChild() {
        return this.childNodes[0] ?? null
      },
      get lastChild() {
        return this.childNodes[this.childNodes.length - 1] ?? null
      },
      get firstElementChild() {
        return this.children[0] ?? null
      },
      get lastElementChild() {
        const els = this.children
        return els[els.length - 1] ?? null
      },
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
          for (const c of this.childNodes) c.parentNode = null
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
        return this.appendChild(child)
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
      matches(selector: string) {
        if (this.nodeType !== 1) return false
        const multiAttrMatches = [...selector.matchAll(/\[([a-zA-Z0-9_-]+)(?:="([^"]*)")?\]/g)]
        const tagPrefixMatch = /^([a-zA-Z0-9_-]+)/.exec(selector)
        const expectedTag = tagPrefixMatch ? tagPrefixMatch[1].toLowerCase() : null
        if (expectedTag && this.tagName?.toLowerCase() !== expectedTag) return false
        for (const m of multiAttrMatches) {
          const [, attr, expected] = m
          if (expected !== undefined) {
            if (this.getAttribute(attr) !== expected) return false
          } else if (!this.hasAttribute(attr)) {
            return false
          }
        }
        return Boolean(expectedTag || multiAttrMatches.length > 0)
      },
      closest(selector: string) {
        let cur: FakeNode | null = this
        while (cur) {
          if (cur.matches(selector)) return cur
          cur = cur.parentElement
        }
        return null
      },
      setAttribute(name: string, val: string) {
        attrs.set(name, String(val))
        if (name === "value") this.value = String(val)
        if (name === "class") this.className = String(val)
        if (name === "disabled") this.disabled = true
        if (name === "type") this.type = String(val)
      },
      setAttributeNS(_ns: string | null, name: string, val: string) {
        attrs.set(name, String(val))
      },
      getAttribute(name: string) {
        return attrs.get(name) ?? null
      },
      removeAttribute(name: string) {
        attrs.delete(name)
        if (name === "disabled") this.disabled = false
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
        ev.preventDefault = ev.preventDefault ?? (() => {
          ev.defaultPrevented = true
        })
        ev.stopPropagation = ev.stopPropagation ?? (() => {
          ev.cancelBubble = true
        })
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
        return !ev.defaultPrevented
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const multiAttrMatches = [...selector.matchAll(/\[([a-zA-Z0-9_-]+)(?:="([^"]*)")?\]/g)]
        const tagPrefixMatch = /^([a-zA-Z0-9_-]+)/.exec(selector)
        const expectedTag = tagPrefixMatch ? tagPrefixMatch[1].toLowerCase() : null
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1) {
            let ok = true
            if (expectedTag && n.tagName?.toLowerCase() !== expectedTag) ok = false
            for (const m of multiAttrMatches) {
              const [, attr, expected] = m
              if (expected !== undefined) {
                if (n.getAttribute(attr) !== expected) ok = false
              } else if (!n.hasAttribute(attr)) {
                ok = false
              }
            }
            if (ok && (expectedTag || multiAttrMatches.length > 0)) out.push(n)
          }
          for (const c of n.childNodes) walk(c)
        }
        walk(this)
        return out
      },
      querySelector(selector: string) {
        return this.querySelectorAll(selector)[0] ?? null
      },
      focus() {
        ownerDocument.activeElement = this
      },
      blur() {
        if (ownerDocument.activeElement === this) ownerDocument.activeElement = null
      },
      scrollIntoView() {},
      getBoundingClientRect() {
        return { x: 0, y: 0, top: 0, left: 0, right: 120, bottom: 32, width: 120, height: 32 }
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
    createTreeWalker(root: FakeNode) {
      const nodes: FakeNode[] = []
      const walk = (n: FakeNode) => {
        for (const c of n.childNodes) {
          if (c.nodeType === 1) nodes.push(c)
          walk(c)
        }
      }
      walk(root)
      let idx = 0
      const walker: { currentNode: FakeNode | null; nextNode: () => FakeNode | null } = {
        currentNode: root,
        nextNode: () => {
          const next = idx < nodes.length ? nodes[idx++] : null
          if (next) walker.currentNode = next
          return next
        },
      }
      return walker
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
      for (const fn of docListeners.get(String(ev.type)) ?? []) fn(ev)
      return !ev.defaultPrevented
    },
    querySelectorAll(selector: string) {
      return doc.documentElement.querySelectorAll(selector)
    },
    querySelector(selector: string) {
      return doc.documentElement.querySelector(selector)
    },
  }
  doc.documentElement = doc.createElement("html")
  doc.head = doc.createElement("head")
  doc.body = doc.createElement("body")
  doc.documentElement.appendChild(doc.head)
  doc.documentElement.appendChild(doc.body)

  class FakeEvent {
    type: string
    constructor(type: string) {
      this.type = type
    }
  }
  class FakeObserver {
    observe() {}
    unobserve() {}
    disconnect() {}
  }

  const localStorage = {
    getItem: (k: string) => storage.get(k) ?? null,
    setItem: (k: string, v: string) => {
      storage.set(k, String(v))
    },
    removeItem: (k: string) => {
      storage.delete(k)
    },
    clear: () => {
      storage.clear()
    },
  }

  const win = {
    document: doc,
    window: null as unknown,
    innerWidth,
    innerHeight: 900,
    localStorage,
    navigator: { userAgent: "bun-test", platform: "Win32" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    NodeFilter: { SHOW_ELEMENT: 1, FILTER_ACCEPT: 1, FILTER_REJECT: 2, FILTER_SKIP: 3 },
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    HTMLTextAreaElement: function HTMLTextAreaElement() {},
    HTMLButtonElement: function HTMLButtonElement() {},
    Element: function Element() {},
    SVGElement: function SVGElement() {},
    Event: FakeEvent,
    CustomEvent: FakeEvent,
    MouseEvent: FakeEvent,
    PointerEvent: FakeEvent,
    KeyboardEvent: FakeEvent,
    FocusEvent: FakeEvent,
    MutationObserver: FakeObserver,
    ResizeObserver: FakeObserver,
    addEventListener: doc.addEventListener,
    removeEventListener: doc.removeEventListener,
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
    setInterval: globalThis.setInterval.bind(globalThis),
    clearInterval: globalThis.clearInterval.bind(globalThis),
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

function getReactFiber(node: FakeNode): Record<string, unknown> | null {
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactFiber$"))
  return key ? (rec[key] as Record<string, unknown>) : null
}

function findAncestorFiber(
  node: FakeNode,
  predicate: (fiber: Record<string, unknown>) => boolean,
): Record<string, unknown> | null {
  let cur = getReactFiber(node)
  while (cur) {
    if (predicate(cur)) return cur
    cur = (cur.return as Record<string, unknown> | null) ?? null
  }
  return null
}

async function flushAsync(turns = 4) {
  for (let i = 0; i < turns; i += 1) {
    await act(async () => {
      await Promise.resolve()
    })
  }
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  const onClick = getReactProps(node!).onClick as ((ev: unknown) => void) | undefined
  expect(typeof onClick).toBe("function")
  await act(async () => {
    onClick?.({ preventDefault() {}, stopPropagation() {}, currentTarget: node, target: node })
  })
  await flushAsync(2)
}

async function toggleCheckbox(node: FakeNode | null, nextChecked: boolean) {
  expect(node).not.toBeNull()
  const onChange = getReactProps(node!).onChange as ((ev: unknown) => void) | undefined
  expect(typeof onChange).toBe("function")
  node!.checked = nextChecked
  await act(async () => {
    onChange?.({
      preventDefault() {},
      stopPropagation() {},
      currentTarget: { ...node, checked: nextChecked },
      target: { ...node, checked: nextChecked },
    })
  })
  await flushAsync(3)
}

function getCurrentRootFiber(node: FakeNode): Record<string, unknown> | null {
  let cur = getReactFiber(node)
  while (cur?.return) cur = cur.return as Record<string, unknown>
  const stateNode = cur?.stateNode as { current?: Record<string, unknown> } | undefined
  return stateNode?.current ?? cur
}

function findDescendantFiber(
  root: Record<string, unknown> | null,
  predicate: (fiber: Record<string, unknown>) => boolean,
): Record<string, unknown> | null {
  if (!root) return null
  const stack: Array<Record<string, unknown>> = [root]
  while (stack.length > 0) {
    const cur = stack.pop()!
    if (predicate(cur)) return cur
    if (cur.sibling) stack.push(cur.sibling as Record<string, unknown>)
    if (cur.child) stack.push(cur.child as Record<string, unknown>)
  }
  return null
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
    "window",
    "document",
    "localStorage",
    "Node",
    "NodeFilter",
    "HTMLElement",
    "HTMLIFrameElement",
    "HTMLInputElement",
    "HTMLTextAreaElement",
    "HTMLButtonElement",
    "Element",
    "SVGElement",
    "Event",
    "CustomEvent",
    "MouseEvent",
    "PointerEvent",
    "KeyboardEvent",
    "FocusEvent",
    "MutationObserver",
    "ResizeObserver",
    "getComputedStyle",
    "matchMedia",
    "IS_REACT_ACT_ENVIRONMENT",
  ]
  const prev = new Map<string, unknown>()
  for (const k of keys) prev.set(k, g[k])
  const restore = () => {
    for (const [k, v] of prev.entries()) g[k] = v
  }
  activeDomRestore = restore

  const { doc, win } = createMinimalDom(innerWidth)
  g.window = win
  g.document = doc
  g.localStorage = win.localStorage
  g.Node = win.Node
  g.NodeFilter = win.NodeFilter
  g.HTMLElement = win.HTMLElement
  g.HTMLIFrameElement = win.HTMLIFrameElement
  g.HTMLInputElement = win.HTMLInputElement
  g.HTMLTextAreaElement = win.HTMLTextAreaElement
  g.HTMLButtonElement = win.HTMLButtonElement
  g.Element = win.Element
  g.SVGElement = win.SVGElement
  g.Event = win.Event
  g.CustomEvent = win.CustomEvent
  g.MouseEvent = win.MouseEvent
  g.PointerEvent = win.PointerEvent
  g.KeyboardEvent = win.KeyboardEvent
  g.FocusEvent = win.FocusEvent
  g.MutationObserver = win.MutationObserver
  g.ResizeObserver = win.ResizeObserver
  g.getComputedStyle = win.getComputedStyle
  g.matchMedia = win.matchMedia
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
        await act(async () => {
          root.render(el)
        })
        await flushAsync(4)
        return root
      },
    })
  } finally {
    for (const r of roots) {
      await act(async () => {
        r.unmount()
      })
    }
    restore()
    activeDomRestore = null
  }
}

const SAMPLE_CONFIG: ProviderConfigSnapshot = {
  configured: true,
  workspace: "/ws/ai4j-sdk",
  provider: "openai",
  protocol: "chat",
  model: "gpt-5",
  baseUrl: "https://api.openai.com/v1",
  apiKeyConfigured: true,
  apiKeyMasked: "sk-***",
  activeProfile: "OpenAI-Direct",
  profiles: [
    {
      name: "OpenAI-Direct",
      provider: "openai",
      protocol: "chat",
      baseUrl: "https://api.openai.com/v1",
      model: "gpt-5",
      apiKeyConfigured: true,
    },
    {
      name: "OpenRouter",
      provider: "openrouter",
      protocol: "chat",
      baseUrl: "https://openrouter.ai/api/v1",
      model: "gpt-5",
      apiKeyConfigured: true,
    },
  ],
}

describe("TP-M1-05 Secondary Views Slimming, Models & Runtimes Whitelist, and D23 Isolation", () => {
  test("viewsM105 i18n has strict 1:1 zh-CN/en parity, zero forbidden jargon (D20), and zero cost/budget terms (D8/D22)", () => {
    const zhKeys = collectLeafKeys(m105Zh as unknown as Record<string, unknown>)
    const enKeys = collectLeafKeys(m105En as unknown as Record<string, unknown>)
    expect(zhKeys).toEqual(enKeys)
    expect(zhKeys.length).toBeGreaterThan(45)

    const allStrings = JSON.stringify({ zh: m105Zh, en: m105En })
    expect(allStrings).not.toMatch(/贾维斯|\bCEO\b|台账/i)
    expect(allStrings).not.toMatch(/\$|¥|\bUSD\b|费用|预算|\bbudget\b|\bcost\b|\bprice\b/i)
  })

  test("line-count ceilings hold for PluginsView <= 520, SettingsView <= 450, ModelsAndRuntimesPanel <= 550", () => {
    expect(countLines("src/components/PluginsView.tsx")).toBeLessThanOrEqual(520)
    expect(countLines("src/components/SettingsView.tsx")).toBeLessThanOrEqual(450)
    expect(countLines("src/components/settings/ModelsAndRuntimesPanel.tsx")).toBeLessThanOrEqual(550)
  })

  test("KnowledgeView mounted DOM: zero Back-to-Workbench & Ctrl+K, collapsible tree toggle, and citation deep-link highlights cited slice", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const detailCalls: Array<{ datasetId: string; documentId: string }> = []
      let consumedFocusCount = 0

      const sampleDataset: DatasetView = {
        id: "ds-1",
        name: "Architecture",
        description: "Core design docs",
        scope: "WORKSPACE",
        sourceType: "UPLOADED",
        documentCount: 1,
        chunkCount: 2,
        dirtyCount: 0,
        reindexRequired: false,
      } as unknown as DatasetView

      const docDetail: KnowledgeDocumentDetail = {
        documentId: "doc-9",
        datasetId: "ds-1",
        title: "Single GUI Blueprint",
        sourceName: "ui-blueprint.md",
        normalizedContent:
          "First chunk introduces the workbench layout. Second cited chunk defines D22 Worker whitelist and D23 memory isolation.",
        chunks: [
          {
            chunkId: "chunk-41",
            index: 0,
            chunkIndex: 0,
            startOffset: 0,
            endOffset: 44,
            content: "First chunk introduces the workbench layout.",
            sectionTitle: "Overview",
          },
          {
            chunkId: "chunk-42",
            index: 1,
            chunkIndex: 1,
            startOffset: 45,
            endOffset: 118,
            content:
              "Second cited chunk defines D22 Worker whitelist and D23 memory isolation.",
            sectionTitle: "D22 & D23",
          },
        ],
      } as unknown as KnowledgeDocumentDetail

      const kbClient = {
        listDocuments: async () => [
          {
            documentId: "doc-9",
            title: "Single GUI Blueprint",
            sourceName: "ui-blueprint.md",
            chunkCount: 2,
          },
        ],
        getDocumentDetail: async (datasetId: string, documentId: string) => {
          detailCalls.push({ datasetId, documentId })
          return docDetail
        },
        resolveMediaUrl: (url: string) => url,
      } as unknown as KnowledgeApiClient

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <KnowledgeView
                kbClient={kbClient}
                isLocalTarget
                datasets={[sampleDataset]}
                mountedDatasetIds={[]}
                initialDatasetId="ds-1"
                initialDocumentId="doc-9"
                initialChunkId="chunk-42"
                initialRange={{ start: 45, end: 118 }}
                onConsumeInitialFocus={() => {
                  consumedFocusCount += 1
                }}
                onRefreshDatasets={async () => {}}
                onToggleMountDataset={async () => {}}
                onToast={() => {}}
              />
            </TooltipProvider>
          </I18nextProvider>,
        )

        // Zero Back-to-Workbench & zero duplicate Ctrl+K pill
        expect(container.querySelector('[data-testid="knowledge-back-to-workbench"]')).toBeNull()
        const allButtons = container.querySelectorAll("button")
        expect(
          allButtons.some((b) => (b.getAttribute("title") || "").includes("Ctrl+K") || b.textContent.includes("Ctrl K")),
        ).toBe(false)

        // Citation deep-link fetched doc-9, consumed focus, landed on slices tab & highlighted chunk-42
        expect(consumedFocusCount).toBe(1)
        expect(detailCalls).toEqual([{ datasetId: "ds-1", documentId: "doc-9" }])
        const sliceOverlay = container.querySelector('[data-testid="knowledge-slice-overlay"]')
        expect(sliceOverlay).not.toBeNull()
        const citedSlice = container.querySelector('[data-slice-id="chunk-42"]')
        const uncitedSlice = container.querySelector('[data-slice-id="chunk-41"]')
        expect(citedSlice?.getAttribute("data-highlighted")).toBe("true")
        expect(uncitedSlice?.getAttribute("data-highlighted")).toBe("false")

        // Collapsible KnowledgeTreeSidebar toggle collapses and re-expands cleanly
        const initialAsides = container.querySelectorAll("aside").length
        expect(initialAsides).toBeGreaterThanOrEqual(1)
        const toggleBefore = container.querySelector('[data-testid="knowledge-tree-toggle"]')
        expect(toggleBefore?.getAttribute("aria-label")).toContain("Collapse")
        await clickNode(toggleBefore)
        expect(container.querySelectorAll("aside").length).toBe(initialAsides - 1)
        const toggleCollapsed = container.querySelector('[data-testid="knowledge-tree-toggle"]')
        expect(toggleCollapsed?.getAttribute("aria-label")).toContain("Expand")
        await clickNode(toggleCollapsed)
        expect(container.querySelectorAll("aside").length).toBe(initialAsides)
        expect(container.querySelector('[data-testid="knowledge-tree-toggle"]')?.getAttribute("aria-label")).toContain(
          "Collapse",
        )
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("PluginsView mounted DOM: switches cleanly across all 4 Capabilities tabs + subtabs + Creator Mode toggle", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      let creatorModeClicks = 0
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <PluginsView
              plugins={[]}
              marketplace={[]}
              pluginsDir="/plugins"
              skills={[{ name: "review-diff", description: "Audit changes", source: "workspace" } as never]}
              mcpGateway={{ mode: "gateway", servers: [] } as never}
              harnessOverview={{
                schedules: [
                  {
                    scheduleId: "sch-1",
                    name: "Nightly Regression",
                    mode: "DETECT",
                    cronExpression: "interval:1800",
                    enabled: true,
                  },
                ],
                agentBlueprints: [
                  { name: "reviewer", version: "1.0.0", description: "Independent code reviewer", capabilities: ["runtime:ai4j-sdk"] },
                ],
                squadRuns: [],
              } as never}
              onToggle={async () => {}}
              onInstall={async () => {}}
              onUpdate={async () => {}}
              onRemove={async () => {}}
              onReload={async () => {}}
              onEnterCreatorMode={() => {
                creatorModeClicks += 1
              }}
            />
          </I18nextProvider>,
        )

        expect(container.querySelector('[data-testid="capabilities-view"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="capabilities-tab-plugins"]')?.getAttribute("aria-selected")).toBe("true")

        // Plugins sub-tabs (skills -> market -> registries -> installed)
        await clickNode(container.querySelector('[data-testid="plugins-subtab-skills"]'))
        expect(container.textContent).toContain("/review-diff")
        await clickNode(container.querySelector('[data-testid="plugins-subtab-market"]'))
        await clickNode(container.querySelector('[data-testid="plugins-subtab-registries"]'))
        await clickNode(container.querySelector('[data-testid="plugins-subtab-installed"]'))

        // Switch to MCP tab
        await clickNode(container.querySelector('[data-testid="capabilities-tab-mcp"]'))
        expect(container.querySelector('[data-testid="capabilities-tab-mcp"]')?.getAttribute("aria-selected")).toBe("true")

        // Switch to Automation & Schedules tab
        await clickNode(container.querySelector('[data-testid="capabilities-tab-automation"]'))
        expect(container.querySelector('[data-testid="capabilities-tab-automation"]')?.getAttribute("aria-selected")).toBe("true")
        expect(container.querySelector('[data-testid="capabilities-automation-panel"]')).not.toBeNull()
        expect(container.textContent).toContain("Nightly Regression")

        // Switch to Specialist Identities tab
        await clickNode(container.querySelector('[data-testid="capabilities-tab-identities"]'))
        expect(container.querySelector('[data-testid="capabilities-tab-identities"]')?.getAttribute("aria-selected")).toBe("true")
        expect(container.querySelector('[data-testid="capabilities-identities-panel"]')).not.toBeNull()
        expect(container.textContent).toContain("reviewer")

        // Creator Mode button
        await clickNode(container.querySelector('[data-testid="capabilities-creator-mode-btn"]'))
        expect(creatorModeClicks).toBe(1)

        // Zero CJK & zero forbidden jargon
        expect(/[\u4e00-\u9fff]/.test(container.textContent)).toBe(false)
        expect(container.textContent).not.toMatch(/贾维斯|\bCEO\b|台账/i)
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("SettingsView mounted DOM: switches across all 11 flat grouped rail pages without sub-tab bars, omits Back button, and triggers settings-open-control-plane", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      let controlPlaneOpened = 0
      const dummyClient = {
        getTarget: () => ({ baseUrl: "http://127.0.0.1:9999", isLocal: true }),
        getAuthToken: () => "",
        getRemoteStatus: async () => ({ enabled: false, devices: [] }),
        getDoctorReport: async () => ({ ok: true, checks: [] }),
        listMemories: async () => ({
          memories: [],
          indexLines: 0,
          globalDir: "/g",
          projectDir: "/p",
          forbidGlobalMemory: false,
        }),
        request: async () => ({}),
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <SettingsView
              client={dummyClient}
              connected
              settings={{ revision: 1, sections: [], values: {} }}
              initialSection={SETTINGS_GENERAL_ID}
              modelsPanel={<div data-testid="mounted-models-slot">Models Slot</div>}
              usagePanel={<div data-testid="mounted-usage-slot">Usage Slot</div>}
              onUpdateSection={async () => {}}
              onOpenControlPlane={() => {
                controlPlaneOpened += 1
              }}
            />
          </I18nextProvider>,
        )

        expect(container.querySelector('[data-testid="settings-stage-sidebar"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="settings-back-to-workbench"]')).toBeNull()
        expect(container.querySelector('[data-macos-titlebar-inset="true"]')).toBeNull()
        expect(container.querySelector('[data-testid="settings-rail-group-app"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="settings-rail-group-data"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="settings-rail-group-system"]')).not.toBeNull()

        // 1. General -> 2. Appearance -> 3. Models & Runtimes
        await clickNode(container.querySelector(`[data-testid="settings-nav-${SETTINGS_APPEARANCE_ID}"]`))
        expect(container.textContent).toContain("Appearance & Themes")

        await clickNode(container.querySelector('[data-testid="settings-nav-__models__"]'))
        expect(container.querySelector('[data-testid="mounted-models-slot"]')).not.toBeNull()

        // 4. Memory
        await clickNode(container.querySelector('[data-testid="settings-nav-__memory__"]'))
        expect(container.querySelector('[data-testid="memory-view"]')).not.toBeNull()

        // 5. Center & Sync + Center Ops button
        await clickNode(container.querySelector('[data-testid="settings-nav-__center__"]'))
        expect(container.querySelector('[data-testid="settings-center-panel"]')).not.toBeNull()
        await clickNode(container.querySelector('[data-testid="settings-open-center-ops"]'))
        expect(controlPlaneOpened).toBe(1)

        // 5b. Knowledge & Search
        await clickNode(container.querySelector('[data-testid="settings-nav-__knowledge_search__"]'))
        expect(container.querySelector('[data-testid="settings-knowledge-search-panel"]')).not.toBeNull()

        // 6. Mobile & Channels
        await clickNode(container.querySelector('[data-testid="settings-nav-__remote_access__"]'))
        expect(container.querySelector('[data-testid="settings-center-panel"]')).toBeNull()
        expect(container.querySelector('[data-testid="remote-access-panel"]')).not.toBeNull()

        // 7. Doctor (clean diagnostics without unrelated Control Plane jump)
        await clickNode(container.querySelector(`[data-testid="settings-nav-${SETTINGS_DOCTOR_ID}"]`))
        expect(container.querySelector('[data-testid="settings-system-panel"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="settings-open-control-plane"]')).toBeNull()

        // 8. Host Service
        await clickNode(container.querySelector(`[data-testid="settings-nav-${SETTINGS_HOST_ID}"]`))
        expect(container.querySelector('[data-testid="settings-system-panel"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="host-lifecycle-panel"]')).not.toBeNull()

        // 9. Network & Proxy
        await clickNode(container.querySelector(`[data-testid="settings-nav-${SETTINGS_NETWORK_ID}"]`))
        expect(container.querySelector('[data-testid="settings-system-panel"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="network-proxy-system-status"]')).not.toBeNull()

        // 10. Usage & Cost
        await clickNode(container.querySelector(`[data-testid="settings-nav-${SETTINGS_USAGE_ID}"]`))
        expect(container.querySelector('[data-testid="settings-system-panel"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="mounted-usage-slot"]')).not.toBeNull()

        // 11. Updates & About
        await clickNode(container.querySelector(`[data-testid="settings-nav-${SETTINGS_ABOUT_ID}"]`))
        expect(container.querySelector('[data-testid="settings-system-panel"]')).not.toBeNull()
        expect(container.textContent).toContain("AI4J Studio")

        // Switch back to General
        await clickNode(container.querySelector('[data-testid="settings-nav-general"]'))
        expect(container.textContent).toContain("General")
        expect(container.textContent).not.toContain("General & Appearance")
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("ModelsAndRuntimesPanel mounted DOM: whitelist toggle, same-model failover badge, machineMaxConcurrent policy, project channel restriction, single key entry, zero cost UI", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const apiCalls: Array<{ method: string; path: string; body: unknown }> = []
      const whitelistMap = new Map<string, { id: string; profileName: string; model: string }>()
      let machineMaxConcurrent = 4
      let allowedProfiles: string[] = []

      const buildPool = (): RuntimePoolSummary => {
        const entries = Array.from(whitelistMap.values()).map((e) => ({
          id: e.id,
          profileName: e.profileName,
          model: e.model,
          enabled: true,
        }))
        const runtimes: RuntimeInstanceItem[] = Array.from(whitelistMap.values()).map((e) => ({
          id: e.id,
          name: `${e.profileName} · ${e.model}`,
          runtimeType: "ai4j-sdk",
          profileName: e.profileName,
          model: e.model,
          workerWhitelist: true,
          credentialSource: "provider-profile",
          apiKeyConfigured: true,
          healthState: "HEALTHY",
          maxConcurrent: 4,
          inFlight: 0,
          enabled: true,
        }))
        const byModel = new Map<string, { ids: string[]; profiles: string[] }>()
        for (const e of entries) {
          const cur = byModel.get(e.model) ?? { ids: [], profiles: [] }
          cur.ids.push(e.id)
          cur.profiles.push(e.profileName)
          byModel.set(e.model, cur)
        }
        const modelFailoverPools = Array.from(byModel.entries())
          .filter(([, v]) => v.profiles.length >= 2)
          .map(([model, v]) => ({
            model,
            runtimeIds: v.ids,
            profileNames: v.profiles,
            healthyCount: v.ids.length,
            totalCount: v.ids.length,
          }))
        return {
          runtimes,
          whitelistActive: entries.length > 0,
          whitelistCount: entries.length,
          whitelistEntries: entries,
          modelFailoverPools,
          machineMaxConcurrent,
          machineActiveWorkers: 1,
          machineQueuedWorkers: 0,
          projectPolicy: {
            allowedProfiles: [...allowedProfiles],
            allowedChannels: [],
            restricted: allowedProfiles.length > 0,
            forbidGlobalMemory: false,
          },
          activeAlerts: [],
        }
      }

      const mockClient = {
        request: async (method: string, path: string, body?: unknown) => {
          apiCalls.push({ method, path, body })
          if (method === "GET" && path === "/harness/runtimes") {
            return { runtimes: buildPool().runtimes ?? [] }
          }
          if (method === "GET" && path === "/harness/runtime/pool") {
            return buildPool()
          }
          if (method === "POST" && path === "/harness/runtime/whitelist/toggle") {
            const p = body as { profileName: string; model: string; enabled: boolean }
            const key = `${p.profileName}::${p.model}`
            if (p.enabled) {
              whitelistMap.set(key, {
                id: `wl-${p.profileName.toLowerCase()}--${p.model}`,
                profileName: p.profileName,
                model: p.model,
              })
            } else {
              whitelistMap.delete(key)
            }
            const nextPool = buildPool()
            return {
              profileName: p.profileName,
              model: p.model,
              enabled: p.enabled,
              whitelistActive: nextPool.whitelistActive,
              whitelistCount: nextPool.whitelistCount,
              runtimePool: nextPool,
            }
          }
          if (method === "POST" && path === "/harness/runtime/pool/policy") {
            const p = body as { machineMaxConcurrent?: number; allowedProfiles?: string[] }
            if (typeof p.machineMaxConcurrent === "number") machineMaxConcurrent = p.machineMaxConcurrent
            if (Array.isArray(p.allowedProfiles)) allowedProfiles = [...p.allowedProfiles]
            const nextPool = buildPool()
            return {
              machineMaxConcurrent,
              machineActiveWorkers: 1,
              machineQueuedWorkers: 0,
              allowedProfiles: [...allowedProfiles],
              allowedChannels: [],
              restricted: allowedProfiles.length > 0,
              runtimePool: nextPool,
            }
          }
          return {}
        },
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <div>
              <ModelsAndRuntimesPanel
                client={mockClient}
                connected
                config={SAMPLE_CONFIG}
                activeModel="gpt-5"
                activeProtocol="chat"
                activeEffort="high"
                onSelectModel={async () => {}}
                onFetchModels={async () => ({ models: [] })}
              />
              <AgentSchedulingSection
                client={mockClient}
                connected
                config={SAMPLE_CONFIG}
              />
            </div>
          </I18nextProvider>,
        )

        // Scheduling section starts collapsed when no pool alerts are active, then expands on toggle
        expect(container.querySelector('[data-testid="worker-whitelist-status"]')).toBeNull()
        const advToggle = container.querySelector('[data-testid="agent-scheduling-toggle"]')
        expect(advToggle).not.toBeNull()
        expect(advToggle?.getAttribute("aria-expanded")).toBe("false")
        await clickNode(advToggle)
        expect(advToggle?.getAttribute("aria-expanded")).toBe("true")

        // Initial zero-config fallback mode inside expanded Agent Scheduling section
        expect(container.querySelector('[data-testid="worker-whitelist-status"]')?.textContent).toContain("sdk-default")
        expect(container.querySelector('[data-testid="add-provider-btn"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="failover-pools-summary"]')).toBeNull()

        // 1) Toggle (OpenAI-Direct, gpt-5) Worker whitelist ON -> POST /harness/runtime/whitelist/toggle
        await clickNode(container.querySelector('[data-testid="worker-whitelist-OpenAI-Direct-gpt-5"]'))
        expect(apiCalls.some((c) =>
          c.method === "POST"
          && c.path === "/harness/runtime/whitelist/toggle"
          && (c.body as Record<string, unknown>).profileName === "OpenAI-Direct"
          && (c.body as Record<string, unknown>).model === "gpt-5"
          && (c.body as Record<string, unknown>).enabled === true
        )).toBe(true)
        expect(container.querySelector('[data-testid="worker-whitelist-status"]')?.textContent).toContain(
          "Strict Worker whitelist active (1 authorized)",
        )
        expect(container.querySelector('[data-testid="failover-pools-summary"]')).toBeNull()

        // 2) Toggle (OpenRouter, gpt-5) Worker whitelist ON -> same-model failover summary appears!
        await clickNode(container.querySelector('[data-testid="worker-whitelist-OpenRouter-gpt-5"]'))
        expect(apiCalls.some((c) =>
          c.method === "POST"
          && c.path === "/harness/runtime/whitelist/toggle"
          && (c.body as Record<string, unknown>).profileName === "OpenRouter"
          && (c.body as Record<string, unknown>).model === "gpt-5"
          && (c.body as Record<string, unknown>).enabled === true
        )).toBe(true)
        expect(container.querySelector('[data-testid="failover-pools-summary"]')).not.toBeNull()

        // 3) Update machineMaxConcurrent -> POST /harness/runtime/pool/policy
        const capControl = container.querySelector('[data-testid="machine-max-concurrent-control"]')
        const capButton = capControl?.querySelector("button") ?? null
        expect(capButton).not.toBeNull()
        const selectMenuFiber = findAncestorFiber(capButton!, (f) => {
          const props = f.memoizedProps as Record<string, unknown> | undefined
          return typeof props?.onValueChange === "function" && Array.isArray(props?.options)
        })
        expect(selectMenuFiber).not.toBeNull()
        await act(async () => {
          ;((selectMenuFiber!.memoizedProps as Record<string, unknown>).onValueChange as (v: string) => void)("8")
        })
        await flushAsync(4)
        expect(apiCalls.some((c) =>
          c.method === "POST"
          && c.path === "/harness/runtime/pool/policy"
          && (c.body as Record<string, unknown>).machineMaxConcurrent === 8
        )).toBe(true)
        expect(capControl?.textContent).toContain("Active 1/8")

        // 4) Per-project channel restriction -> POST /harness/runtime/pool/policy (add & clear)
        await clickNode(container.querySelector('[data-testid="project-channel-toggle-OpenAI-Direct"]'))
        expect(apiCalls.some((c) =>
          c.method === "POST"
          && c.path === "/harness/runtime/pool/policy"
          && JSON.stringify((c.body as Record<string, unknown>).allowedProfiles) === JSON.stringify(["OpenAI-Direct"])
        )).toBe(true)
        expect(container.querySelector('[data-testid="project-channel-restriction-card"]')?.textContent).toContain(
          "Restricted to 1 profile(s)",
        )
        const clearBtn =
          container
            .querySelector('[data-testid="project-channel-restriction-card"]')
            ?.querySelectorAll("button")
            .find((b) => b.textContent.includes("Clear restriction")) ?? null
        await clickNode(clearBtn)
        expect(apiCalls.some((c) =>
          c.method === "POST"
          && c.path === "/harness/runtime/pool/policy"
          && JSON.stringify((c.body as Record<string, unknown>).allowedProfiles) === JSON.stringify([])
        )).toBe(true)

        // 5) Single API key entry per provider: add-provider-btn opens ModelConnectionModal
        await clickNode(container.querySelector('[data-testid="add-provider-btn"]'))
        const panelRoot = container.querySelector('[data-testid="models-runtimes-panel"]')!
        const connModalFiber = findDescendantFiber(getCurrentRootFiber(panelRoot), (f) => {
          const p = f.memoizedProps as Record<string, unknown> | undefined
          return typeof p?.onChangeApiKey === "function" && typeof p?.onSave === "function"
        })
        expect(Boolean(connModalFiber)).toBe(true)
        expect((connModalFiber!.memoizedProps as { open: boolean }).open).toBe(true)

        // 6) ZERO cost/money/price/budget UI & ZERO forbidden jargon
        const fullText = container.textContent
        expect(fullText).not.toMatch(/\$|¥|\bUSD\b|\bbudget\b|\bcost\b|\bprice\b/i)
        expect(fullText).not.toMatch(/贾维斯|\bCEO\b|台账/i)
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("MemoryView mounted DOM: D23 memory-forbid-global-toggle calls POST /harness/memory/policy and blocks GLOBAL creation when enabled", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const policyCalls: Array<{ method: string; path: string; body: unknown }> = []
      const savedPayloads: Array<Record<string, unknown>> = []
      const toasts: string[] = []
      let forbidGlobal = false

      const mockClient = {
        listMemories: async () => ({
          memories: [],
          indexLines: 0,
          globalDir: "/home/user/.ai4j/memory",
          projectDir: "/ws/sensitive/.ai4j/memory",
          forbidGlobalMemory: forbidGlobal,
        }),
        saveMemory: async (payload: Record<string, unknown>) => {
          savedPayloads.push(payload)
          return { saved: true, memory: { id: "m-1", name: String(payload.name || "") } }
        },
        request: async (method: string, path: string, body?: unknown) => {
          policyCalls.push({ method, path, body })
          if (method === "POST" && path === "/harness/memory/policy") {
            forbidGlobal = Boolean((body as { forbidGlobalMemory?: boolean }).forbidGlobalMemory)
            return { forbidGlobalMemory: forbidGlobal, workspacePath: "/ws/sensitive" }
          }
          return {}
        },
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <MemoryView
              client={mockClient}
              connected
              workspaceName="sensitive-corp"
              activeSessionId="sess-1"
              onToast={(msg) => toasts.push(msg)}
            />
          </I18nextProvider>,
        )

        expect(container.querySelector('[data-testid="memory-forbid-global-badge"]')).toBeNull()

        // 1) Toggle D23 forbidGlobalMemory ON -> POST /harness/memory/policy
        await clickNode(container.querySelector('[data-testid="memory-forbid-global-toggle"]'))
        expect(policyCalls).toEqual([
          { method: "POST", path: "/harness/memory/policy", body: { forbidGlobalMemory: true } },
        ])
        expect(container.querySelector('[data-testid="memory-forbid-global-badge"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="memory-forbid-global-toggle"]')?.getAttribute("aria-checked")).toBe(
          "true",
        )

        // 2) Open Create Memory modal: defaults to PROJECT scope even if global filter selected, and blocks GLOBAL save
        const globalFilterBtn =
          container.querySelectorAll("button").find((b) => b.textContent.trim() === "Global") ?? null
        await clickNode(globalFilterBtn)
        const newMemBtn = container.querySelectorAll("button").find((b) => b.textContent.includes("New Memory")) ?? null
        await clickNode(newMemBtn)

        const memViewNode = container.querySelector('[data-testid="memory-view"]')!
        const getModalProps = () => {
          const modalFiber = findDescendantFiber(getCurrentRootFiber(memViewNode), (f) => {
            const p = f.memoizedProps as Record<string, unknown> | undefined
            return typeof p?.onChangeScope === "function" && typeof p?.onSave === "function"
          })
          expect(Boolean(modalFiber)).toBe(true)
          return modalFiber!.memoizedProps as {
            open: boolean
            draftScope: string
            onChangeName: (v: string) => void
            onChangeBody: (v: string) => void
            onChangeScope: (v: "project" | "global") => void
            onSave: () => Promise<void>
          }
        }

        const initialModal = getModalProps()
        expect(initialModal.open).toBe(true)
        expect(initialModal.draftScope).toBe("project")

        // Switch modal scope to GLOBAL and attempt save -> BLOCKED by D23 guard!
        await act(async () => {
          initialModal.onChangeScope("global")
          initialModal.onChangeName("corp-secret")
          initialModal.onChangeBody("Sensitive internal detail")
        })
        await flushAsync(2)
        expect(getModalProps().draftScope).toBe("global")
        await act(async () => {
          await getModalProps().onSave()
        })
        await flushAsync(2)

        expect(savedPayloads.length).toBe(0)
        expect(toasts.some((m) => m.includes("forbids creating GLOBAL memory"))).toBe(true)

        // 3) Switch modal scope back to PROJECT and save -> ALLOWED!
        await act(async () => {
          getModalProps().onChangeScope("project")
        })
        await flushAsync(2)
        await act(async () => {
          await getModalProps().onSave()
        })
        await flushAsync(3)

        expect(savedPayloads.length).toBe(1)
        expect(savedPayloads[0].scope).toBe("project")
        expect(savedPayloads[0].name).toBe("corp-secret")
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("3 legacy files are permanently deleted with ZERO remaining imports across ai4j-desktop/src/", () => {
    const deletedPaths = [
      "src/components/ModelsView.tsx",
      "src/components/settings/ComputeAccountsPanel.tsx",
      "src/components/settings/ComputeAccountDialog.tsx",
    ]
    for (const rel of deletedPaths) {
      expect(existsSync(resolve(ROOT, rel)), `${rel} must be deleted`).toBe(false)
    }
    const srcFiles = walkTsFiles(resolve(ROOT, "src"))
    for (const file of srcFiles) {
      const src = readFileSync(file, "utf8")
      expect(src, `${file} must not reference ModelsView`).not.toMatch(/\bModelsView\b/)
      expect(src, `${file} must not reference ComputeAccountsPanel`).not.toMatch(/\bComputeAccountsPanel\b/)
      expect(src, `${file} must not reference ComputeAccountDialog`).not.toMatch(/\bComputeAccountDialog\b/)
    }
  })
})
