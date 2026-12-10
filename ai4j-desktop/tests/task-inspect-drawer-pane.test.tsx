import { afterEach, describe, expect, test } from "bun:test"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { I18nextProvider } from "react-i18next"
import { TaskInspectDrawerPane } from "../src/components/iceberg/TaskInspectDrawerPane"
import i18n from "../src/i18n"
import type { HarnessBlockerExplanation, HarnessOverview, HarnessTaskDocsResponse } from "../src/types"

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
  style: Record<string, unknown>
  className: string
  attrs: Map<string, string>
  listeners: Map<string, Set<(ev: unknown) => void>>
  readonly firstChild: FakeNode | null
  readonly lastChild: FakeNode | null
  readonly nextSibling: FakeNode | null
  readonly previousSibling: FakeNode | null
  textContent: string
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
  querySelectorAll: (selector: string) => FakeNode[]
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
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  querySelectorAll: (selector: string) => FakeNode[]
}

function createMinimalDom() {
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
        setProperty(prop: string, val: string) {
          this[prop] = val
        },
        removeProperty(prop: string) {
          delete this[prop]
        },
        getPropertyValue(prop: string) {
          return String(this[prop] ?? "")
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
          this.childNodes.forEach((c) => {
            c.parentNode = null
          })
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
        const set = listeners.get(type) ?? new Set()
        listeners.set(type, set)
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
          for (const fn of n.listeners.get(String(ev.type)) ?? []) fn(ev)
          if (ev.cancelBubble) break
        }
        return !ev.defaultPrevented
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1 && n.tagName?.toLowerCase() === selector.toLowerCase()) out.push(n)
          for (const c of n.childNodes) walk(c)
        }
        walk(this)
        return out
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
    addEventListener(type: string, fn: (ev: unknown) => void) {
      const set = docListeners.get(type) ?? new Set()
      docListeners.set(type, set)
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) {
      docListeners.get(type)?.delete(fn)
    },
    querySelectorAll(selector: string) {
      return doc.documentElement.querySelectorAll(selector)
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
  const win = {
    document: doc,
    window: null as unknown,
    innerWidth: 1440,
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

function deferred<T>() {
  let resolve!: (val: T) => void
  let reject!: (err: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

async function flushMicrotasks() {
  await act(async () => {
    await Promise.resolve()
    await new Promise((r) => setTimeout(r, 10))
  })
}

async function clickTab(container: FakeNode, label: string) {
  const btn = container
    .querySelectorAll("button")
    .find((b) => b.textContent.trim() === label)
  expect(btn, `expected tab button "${label}"`).toBeDefined()
  const rec = btn as unknown as Record<string, unknown>
  const propsKey = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  const onClick = propsKey ? (rec[propsKey] as Record<string, unknown>).onClick : undefined
  expect(typeof onClick).toBe("function")
  await act(async () => {
    ;(onClick as (ev: unknown) => void)({ preventDefault() {}, stopPropagation() {}, currentTarget: btn, target: btn })
  })
}

async function withMinimalDom<T>(
  fn: (ctx: {
    container: FakeNode
    mount: (el: React.ReactElement) => Promise<ReturnType<typeof createRoot>>
  }) => Promise<T>,
): Promise<T> {
  const g = globalThis as Record<string, unknown>
  const keys = [
    "window", "document", "Node", "HTMLElement", "HTMLIFrameElement", "HTMLInputElement",
    "Element", "SVGElement", "Event", "CustomEvent", "MouseEvent", "KeyboardEvent",
    "MutationObserver", "ResizeObserver", "getComputedStyle", "IS_REACT_ACT_ENVIRONMENT",
  ]
  const prev = new Map<string, unknown>()
  for (const k of keys) prev.set(k, g[k])
  const restore = () => {
    for (const [k, v] of prev.entries()) g[k] = v
  }
  activeDomRestore = restore

  const { doc, win } = createMinimalDom()
  g.window = win
  g.document = doc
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
  g.IS_REACT_ACT_ENVIRONMENT = true

  const container = doc.createElement("div")
  doc.body.appendChild(container)
  const roots: Array<ReturnType<typeof createRoot>> = []
  try {
    return await fn({
      container,
      mount: async (el) => {
        const root = createRoot(container as unknown as Element)
        roots.push(root)
        await act(async () => {
          root.render(el)
        })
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

const OVERVIEW = {
  tasks: [{ taskId: "task_race_1", title: "Per-tab state isolation", status: "ACTIVE" }],
  executions: [],
  submissions: [],
  executionReviews: [],
  consents: [],
  evidence: [],
} as unknown as HarnessOverview

const SAMPLE_DOCS: HarnessTaskDocsResponse = {
  taskId: "task_race_1",
  packageDir: "/ws/ai4j-sdk/harness/tasks/task_race_1",
  docs: [{ name: "plan.md", relativePath: "plan.md", kind: "markdown", content: "Cached Docs Body Content" }],
}

const SAMPLE_EXPLAIN: { explanation: HarnessBlockerExplanation } = {
  explanation: { blocked: false, status: "ACTIVE", summary: "Cached Explain Summary OK" },
}

describe("TaskInspectDrawerPane F-1 per-tab loading and error isolation", () => {
  test("switching tabs while an RPC is pending does not wedge Loading… or hide cached content on the other tab", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // Direction 1: Explain loaded -> switch to Docs (pending) -> back to Explain
      const pendingDocs1 = deferred<HarnessTaskDocsResponse>()
      let docsCalls = 0
      const client1 = {
        explainEntity: async () => SAMPLE_EXPLAIN,
        getHarnessTaskDocs: async () => {
          docsCalls += 1
          return docsCalls === 1 ? pendingDocs1.promise : SAMPLE_DOCS
        },
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TaskInspectDrawerPane
              client={client1}
              overview={OVERVIEW}
              selectedTaskId="task_race_1"
              activeWorkspacePath="/ws/ai4j-sdk"
              initialTab="explain"
              onSelectTaskId={() => {}}
              onRefresh={() => {}}
            />
          </I18nextProvider>,
        )
        await flushMicrotasks()
        expect(container.textContent).toContain("Cached Explain Summary OK")
        expect(container.textContent).not.toContain("Loading…")

        await clickTab(container, i18n.t("iceberg.drawerDocs"))
        expect(docsCalls).toBe(1)
        expect(container.textContent).toContain("Loading…")

        await clickTab(container, i18n.t("iceberg.drawerExplain"))
        expect(container.textContent).not.toContain("Loading…")
        expect(container.textContent).toContain("Cached Explain Summary OK")

        // Late resolution of cancelled Docs promise must not disturb Explain
        pendingDocs1.resolve(SAMPLE_DOCS)
        await flushMicrotasks()
        expect(container.textContent).not.toContain("Loading…")
        expect(container.textContent).toContain("Cached Explain Summary OK")

        // Re-opening Docs after prior cancellation cleanly fetches and renders
        await clickTab(container, i18n.t("iceberg.drawerDocs"))
        await flushMicrotasks()
        expect(docsCalls).toBe(2)
        expect(container.textContent).not.toContain("Loading…")
        expect(container.textContent).toContain("Cached Docs Body Content")
      })

      // Direction 2 (symmetric): Docs loaded -> switch to Explain (pending) -> back to Docs
      const pendingExplain = deferred<{ explanation: HarnessBlockerExplanation }>()
      let explainCalls = 0
      const client2 = {
        getHarnessTaskDocs: async () => SAMPLE_DOCS,
        explainEntity: async () => {
          explainCalls += 1
          return explainCalls === 1 ? pendingExplain.promise : SAMPLE_EXPLAIN
        },
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TaskInspectDrawerPane
              client={client2}
              overview={OVERVIEW}
              selectedTaskId="task_race_1"
              activeWorkspacePath="/ws/ai4j-sdk"
              initialTab="docs"
              onSelectTaskId={() => {}}
              onRefresh={() => {}}
            />
          </I18nextProvider>,
        )
        await flushMicrotasks()
        expect(container.textContent).toContain("Cached Docs Body Content")
        expect(container.textContent).not.toContain("Loading…")

        await clickTab(container, i18n.t("iceberg.drawerExplain"))
        expect(explainCalls).toBe(1)
        expect(container.textContent).toContain("Loading…")

        await clickTab(container, i18n.t("iceberg.drawerDocs"))
        expect(container.textContent).not.toContain("Loading…")
        expect(container.textContent).toContain("Cached Docs Body Content")

        pendingExplain.resolve(SAMPLE_EXPLAIN)
        await flushMicrotasks()
        expect(container.textContent).not.toContain("Loading…")
        expect(container.textContent).toContain("Cached Docs Body Content")
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("error on Docs or Explain never leaks onto the other healthy tab and remains visible when returning", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // Direction 1: Explain healthy, Docs rejects
      const client1 = {
        explainEntity: async () => SAMPLE_EXPLAIN,
        getHarnessTaskDocs: async () => {
          throw new Error("Docs RPC rejected: 500")
        },
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TaskInspectDrawerPane
              client={client1}
              overview={OVERVIEW}
              selectedTaskId="task_race_1"
              activeWorkspacePath="/ws/ai4j-sdk"
              initialTab="explain"
              onSelectTaskId={() => {}}
              onRefresh={() => {}}
            />
          </I18nextProvider>,
        )
        await flushMicrotasks()
        expect(container.textContent).toContain("Cached Explain Summary OK")

        await clickTab(container, i18n.t("iceberg.drawerDocs"))
        await flushMicrotasks()
        expect(container.textContent).toContain("Docs RPC rejected: 500")

        await clickTab(container, i18n.t("iceberg.drawerExplain"))
        expect(container.textContent).not.toContain("Docs RPC rejected: 500")
        expect(container.textContent).toContain("Cached Explain Summary OK")

        await clickTab(container, i18n.t("iceberg.drawerDocs"))
        expect(container.textContent).toContain("Docs RPC rejected: 500")
      })

      // Direction 2: Docs healthy, Explain rejects
      const client2 = {
        getHarnessTaskDocs: async () => SAMPLE_DOCS,
        explainEntity: async () => {
          throw new Error("Explain RPC rejected: 503")
        },
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TaskInspectDrawerPane
              client={client2}
              overview={OVERVIEW}
              selectedTaskId="task_race_1"
              activeWorkspacePath="/ws/ai4j-sdk"
              initialTab="docs"
              onSelectTaskId={() => {}}
              onRefresh={() => {}}
            />
          </I18nextProvider>,
        )
        await flushMicrotasks()
        expect(container.textContent).toContain("Cached Docs Body Content")

        await clickTab(container, i18n.t("iceberg.drawerExplain"))
        await flushMicrotasks()
        expect(container.textContent).toContain("Explain RPC rejected: 503")

        await clickTab(container, i18n.t("iceberg.drawerDocs"))
        expect(container.textContent).not.toContain("Explain RPC rejected: 503")
        expect(container.textContent).toContain("Cached Docs Body Content")

        await clickTab(container, i18n.t("iceberg.drawerExplain"))
        expect(container.textContent).toContain("Explain RPC rejected: 503")
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
