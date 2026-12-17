import { afterEach, describe, expect, test } from "bun:test"
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs"
import { join, resolve } from "node:path"
import React, { act, createRef } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { TodoToolCard } from "../src/components/ai/TodoToolCard"
import {
  AgentLoopFoldBlock,
  deriveAgentLoopSummary,
  mapWorkerStepsToLoopSteps,
  partitionAssistantTimeline,
  segmentAssistantTimeline,
  type AgentLoopFoldBlockProps,
  type AgentLoopStep,
} from "../src/components/workbench/AgentLoopFoldBlock"
import { ChatMessageStream } from "../src/components/workbench/ChatMessageStream"
import { ComposerInteractionCards } from "../src/components/workbench/ComposerInteractionCards"
import { SessionTodoChecklist } from "../src/components/workbench/SessionTodoChecklist"
import i18n from "../src/i18n"
import { sanitizeSessionTitle } from "../src/lib/sessionTitle"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"
import { hydrateTurnsFromTrajectory, stripTrailingDuplicateSteer } from "../src/lib/trajectoryHydrator"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import type { ChatTimelineItem, ChatToolCall, ChatTurn, DeliverableItem } from "../src/types"

const SRC_ROOT = resolve(import.meta.dir, "../src")
const FORBIDDEN_TERMS = ["贾维斯", "台账"]
const FORBIDDEN_CEO_RE = /(?<![A-Za-z])CEO(?![A-Za-z])/
const FORBIDDEN_PRICE_OR_ETA_RE = /[$¥]\s*\d|USD|\/1M|预计耗时|预计剩余|\bETA\b/i

// ============================================================================
// Lightweight zero-dependency DOM harness for real React click/state tests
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
  disabled?: boolean
  tabIndex?: number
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
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
  contains: (other: FakeNode | null) => boolean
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
      },
      dataset: {},
      className: "",
      attrs,
      listeners,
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
      getBoundingClientRect() { return { top: 0, left: 0, bottom: 20, right: 100, width: 100, height: 20 } },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const attrValMatch = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(selector)
        const classMatch = /^\.([a-zA-Z0-9_-]+)$/.exec(selector)
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1) {
            if (attrValMatch && n.getAttribute(attrValMatch[1]) === attrValMatch[2]) out.push(n)
            else if (classMatch && n.className.split(/\s+/).includes(classMatch[1])) out.push(n)
            else if (!attrValMatch && !classMatch && n.tagName?.toLowerCase() === selector.toLowerCase()) out.push(n)
          }
          for (const c of n.childNodes) walk(c)
        }
        walk(this)
        return out
      },
      querySelector(selector: string) {
        return this.querySelectorAll(selector)[0] ?? null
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
    createElement(tag: string) { return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml") },
    createElementNS(ns: string, tag: string) { return makeNode(1, tag.toUpperCase(), doc, ns) },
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
      let set = docListeners.get(type)
      if (!set) { set = new Set(); docListeners.set(type, set) }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) {
      docListeners.get(type)?.delete(fn)
    },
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
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    Element: function Element() {},
    SVGElement: function SVGElement() {},
    Event: FakeEvent,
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
    getSelection: () => null,
  }
  win.window = win
  doc.defaultView = win
  return { doc, win }
}

const cleanups: Array<() => Promise<void>> = []

function installDom() {
  const { doc, win } = createMinimalDom()
  const g = globalThis as Record<string, unknown>
  const keys = [
    "window", "document", "navigator", "Node", "HTMLElement", "Element", "SVGElement",
    "Event", "MouseEvent", "KeyboardEvent", "MutationObserver", "ResizeObserver",
    "IS_REACT_ACT_ENVIRONMENT",
  ]
  const saved = new Map<string, unknown>()
  for (const k of keys) saved.set(k, g[k])
  g.window = win
  g.document = doc
  g.navigator = win.navigator
  g.Node = win.Node
  g.HTMLElement = win.HTMLElement
  g.Element = win.Element
  g.SVGElement = win.SVGElement
  g.Event = win.Event
  g.MouseEvent = win.MouseEvent
  g.KeyboardEvent = win.KeyboardEvent
  g.MutationObserver = win.MutationObserver
  g.ResizeObserver = win.ResizeObserver
  g.IS_REACT_ACT_ENVIRONMENT = true

  const container = doc.createElement("div")
  doc.body.appendChild(container)
  const root = createRoot(container as unknown as Element)

  const restore = async () => {
    await act(async () => { root.unmount() })
    for (const [k, v] of saved.entries()) {
      if (v === undefined) delete g[k]
      else g[k] = v
    }
  }
  cleanups.push(restore)
  return { doc, container, root }
}

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
})

import { listCachedFiles, readCachedText } from "./helpers/sourceScanCache"

function listTsFilesRecursive(dir: string): string[] {
  return listCachedFiles(dir, /\.(ts|tsx)$/)
}

function build100PlusStepTimeline(options: { runningLastTool?: boolean; includeFinalReply?: boolean } = {}): ChatTimelineItem[] {
  const items: ChatTimelineItem[] = []
  // 105 distinct execution steps: thinking + read/grep exploration + bash/search (no intermediate assistant text)
  for (let i = 1; i <= 105; i++) {
    if (i === 105) {
      const isLastRunning = Boolean(options.runningLastTool)
      const tool: ChatToolCall = {
        id: `tool-${i}`,
        verb: "bash",
        rawName: "bash",
        target: isLastRunning ? "mvn -pl ai4j-cli test" : `bun test step-${i}`,
        arguments: JSON.stringify({ command: isLastRunning ? "mvn -pl ai4j-cli test" : `bun test step-${i}` }),
        status: isLastRunning ? "running" : "success",
        summary: isLastRunning ? "Running Maven tests..." : `STEP_MARKER_${i}_OK`,
        rawOutput: `STEP_MARKER_${i}_OK`,
        durationMs: isLastRunning ? 0 : 40,
      }
      items.push({ id: `tl-tool-${i}`, kind: "tool", tool })
    } else if (i % 25 === 1) {
      items.push({
        id: `think-${i}`,
        kind: "thinking",
        text: `**Step ${i} planning**\nAnalyzing module boundaries for batch ${i}.`,
      })
    } else if (i % 10 === 2 || i % 10 === 3 || i % 10 === 4) {
      const tool: ChatToolCall = {
        id: `tool-${i}`,
        verb: i % 2 === 0 ? "read_file" : "grep",
        rawName: i % 2 === 0 ? "read_file" : "grep",
        target: `src/module_${i}.ts`,
        status: "success",
        summary: `Inspected src/module_${i}.ts`,
        durationMs: 18,
      }
      items.push({ id: `tl-tool-${i}`, kind: "tool", tool })
    } else if (i % 20 === 7) {
      const tool: ChatToolCall = {
        id: `tool-${i}`,
        verb: "web_search",
        rawName: "web_search",
        target: `react 19 fold pattern ${i}`,
        status: "success",
        summary: "Found 3 docs",
        durationMs: 95,
      }
      items.push({ id: `tl-tool-${i}`, kind: "tool", tool })
    } else {
      const tool: ChatToolCall = {
        id: `tool-${i}`,
        verb: "bash",
        rawName: "bash",
        target: `bun test step-${i}`,
        arguments: JSON.stringify({ command: `bun test step-${i}` }),
        status: "success",
        summary: `STEP_MARKER_${i}_OK`,
        rawOutput: `STEP_MARKER_${i}_OK`,
        durationMs: 40,
      }
      items.push({ id: `tl-tool-${i}`, kind: "tool", tool })
    }
  }
  if (options.includeFinalReply) {
    items.push({
      id: "final-reply-1",
      kind: "text",
      text: "FINAL_ASSISTANT_ANSWER: All 105 loop steps completed and the refactored chat stream is verified.",
    })
  }
  return items
}

function makeStreamProps(turns: ChatTurn[], overrides: Partial<Parameters<typeof ChatMessageStream>[0]> = {}) {
  return {
    turns,
    visibleTurnsWindow: 50,
    loadingOlderHistory: false,
    activeSessionId: "sess-tp-m1-02",
    readingMaxWidthPx: 840,
    streamingStore: createStreamingDeltaStore({ schedule: () => 1, cancel: () => {} }),
    deliverables: [] as DeliverableItem[],
    minimapTurnPairs: [],
    activeMinimapTurnId: null,
    minimapCompactBoundaries: [],
    expandedCompactIds: {},
    copiedTurnId: null,
    openTurnUsageId: null,
    turnFeedback: {},
    busy: false,
    busyElapsedSec: 0,
    compacting: false,
    compactElapsedSec: 0,
    turnRetry: null,
    chatProcessMode: "concise" as const,
    skillsByName: new Map(),
    slotRegistry: new UiSlotRegistry(),
    sharedSlotProps: {},
    chatScrollRef: createRef<HTMLDivElement>(),
    chatBottomRef: createRef<HTMLDivElement>(),
    isNearBottomRef: { current: true },
    showScrollDown: false,
    onShowScrollDownChange: () => {},
    onLoadOlderHistory: () => {},
    onScheduleMinimapSync: () => {},
    onJumpToTurn: () => {},
    onQuoteSelection: () => {},
    onOpenSideQuestion: () => {},
    onToggleCompact: () => {},
    onCopyTurnText: () => {},
    onRequestRewind: () => {},
    onRequestFork: () => {},
    onEditResend: () => {},
    onRegenerate: () => {},
    onContinueErrorTurn: () => {},
    onToggleFeedback: () => {},
    onToggleUsage: () => {},
    onDisablePlugin: () => {},
    onOpenWorkspaceFile: () => {},
    onOpenInApp: () => {},
    resolveRawFileUrl: (p: string) => `/files/raw?path=${encodeURIComponent(p)}`,
    onZoomImage: () => {},
    onPreviewDeliverable: () => {},
    ...overrides,
  }
}

describe("TP-M1-02 Chat Loop Fold Block, Pure Props Contract & Banner Slimming", () => {
  test("100+ step agent loop renders strictly 1 AgentLoopFoldBlock, updates live shimmer title while running, collapses by default on completion, expands on click, and shows full final reply", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const { container, root } = installDom()
      const userTurn: ChatTurn = { id: "t1-u", role: "user", text: "Refactor chat stream loop", timestamp: "17:00" }

      // Phase 1: Running with 105 steps (last step is an active bash tool)
      const runningTimeline = build100PlusStepTimeline({ runningLastTool: true, includeFinalReply: false })
      const runningTurn: ChatTurn = {
        id: "t1-a",
        role: "assistant",
        text: "",
        streaming: true,
        timeline: runningTimeline,
        timestamp: "17:01",
      }

      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <ChatMessageStream {...makeStreamProps([userTurn, runningTurn], { busy: true, busyElapsedSec: 18 })} />
          </I18nextProvider>,
        )
      })

      const runningFoldBlocks = container.querySelectorAll('[data-testid="agent-loop-fold-block"]')
      expect(runningFoldBlocks).toHaveLength(1)
      expect(runningFoldBlocks[0].getAttribute("data-running")).toBe("true")
      expect(Number(runningFoldBlocks[0].getAttribute("data-step-count"))).toBeGreaterThanOrEqual(90)

      // Live action title reflects latest running tool and uses Shimmer
      const titleEl1 = container.querySelector('[data-testid="agent-loop-fold-title"]')
      expect(titleEl1).not.toBeNull()
      expect(titleEl1!.textContent).toContain("mvn -pl ai4j-cli test")
      expect(titleEl1!.querySelector(".ai4j-shimmer")).not.toBeNull()
      // No duplicate ActiveTurnStatusBar while assistant streaming turn is active
      expect(container.querySelector('[data-testid="active-turn-status-bar"]')).toBeNull()

      // Phase 1b: Live action title updates dynamically when next tool starts running
      const updatedRunningTimeline: ChatTimelineItem[] = [
        ...runningTimeline.slice(0, -1),
        {
          id: "tl-tool-105-done",
          kind: "tool",
          tool: { id: "tool-105", verb: "bash", rawName: "bash", target: "mvn -pl ai4j-cli test", status: "success", summary: "PASS", durationMs: 420 },
        },
        {
          id: "tl-tool-106-live",
          kind: "tool",
          tool: { id: "tool-106", verb: "edit_file", rawName: "edit_file", target: "AgentLoopFoldBlock.tsx", status: "running", summary: "", durationMs: 0 },
        },
      ]
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <ChatMessageStream
              {...makeStreamProps([userTurn, { ...runningTurn, timeline: updatedRunningTimeline }], { busy: true, busyElapsedSec: 25 })}
            />
          </I18nextProvider>,
        )
      })
      const titleEl2 = container.querySelector('[data-testid="agent-loop-fold-title"]')
      expect(titleEl2!.textContent).toContain("AgentLoopFoldBlock.tsx")
      expect(titleEl2!.querySelector(".ai4j-shimmer")).not.toBeNull()

      // Phase 2: Completed turn (105 steps + final assistant reply + DeliverableCard)
      const completedTimeline = build100PlusStepTimeline({ runningLastTool: false, includeFinalReply: true })
      const completedTurn: ChatTurn = {
        id: "t1-a",
        role: "assistant",
        text: "FINAL_ASSISTANT_ANSWER: All 105 loop steps completed and the refactored chat stream is verified.",
        streaming: false,
        timeline: completedTimeline,
        timestamp: "17:03",
        turnUsage: { totalTokens: 4800, inputTokens: 3200, outputTokens: 1600, durationMs: 6400 },
      }
      const deliverable: DeliverableItem = {
        id: "deliv-1",
        sessionId: "sess-tp-m1-02",
        turnId: "t1",
        title: "TP-M1-02 Verification Report",
        path: "docs/report.md",
        kind: "doc",
        createdAtMs: 1_700_000_000_000,
      }

      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <ChatMessageStream {...makeStreamProps([userTurn, completedTurn], { deliverables: [deliverable] })} />
          </I18nextProvider>,
        )
      })

      // Still strictly 1 fold block, now completed & collapsed by default
      const doneFoldBlocks = container.querySelectorAll('[data-testid="agent-loop-fold-block"]')
      expect(doneFoldBlocks).toHaveLength(1)
      expect(doneFoldBlocks[0].getAttribute("data-running")).toBe("false")

      const toggleBtn = container.querySelector('[data-testid="agent-loop-fold-toggle"]')
      expect(toggleBtn).not.toBeNull()
      expect(toggleBtn!.getAttribute("aria-expanded")).toBe("false")
      expect(container.querySelector('[data-testid="agent-loop-fold-body"]')).toBeNull()

      // Completed title no longer shimmers and never displays `N 个步骤` / `N steps`
      const doneTitle = container.querySelector('[data-testid="agent-loop-fold-title"]')
      expect(doneTitle!.querySelector(".ai4j-shimmer")).toBeNull()
      expect(doneTitle!.textContent).toContain("已深度思考")
      expect(toggleBtn!.textContent).not.toContain("个步骤")
      expect(toggleBtn!.textContent).not.toMatch(/\d+\s*(个步骤|steps)/i)

      // Final assistant reply + DeliverableCard render expanded in full OUTSIDE fold block,
      // while raw thinking & tool outputs remain hidden inside the collapsed fold block
      expect(container.textContent).toContain("FINAL_ASSISTANT_ANSWER: All 105 loop steps completed")
      expect(container.textContent).toContain("TP-M1-02 Verification Report")
      expect(container.textContent).not.toContain("Step 1 planning")
      expect(container.textContent).not.toContain("STEP_MARKER_105_OK")

      // Phase 3: Click fold toggle to expand all 105 structured steps
      await act(async () => {
        toggleBtn!.dispatchEvent(new MouseEvent("click", { bubbles: true }))
      })
      expect(toggleBtn!.getAttribute("aria-expanded")).toBe("true")
      const foldBody = container.querySelector('[data-testid="agent-loop-fold-body"]')
      expect(foldBody).not.toBeNull()
      expect(foldBody!.textContent).toContain("Step 1 planning")
      expect(foldBody!.textContent).toContain("bun test step-105")

      // Thinking steps inside the expanded fold start collapsed and toggle open/closed on click
      const thinkingToggles = foldBody!.querySelectorAll('[data-testid="thinking-step-toggle"]')
      expect(thinkingToggles.length).toBeGreaterThan(0)
      for (const tBtn of thinkingToggles) {
        expect(tBtn.getAttribute("aria-expanded")).toBe("false")
      }
      expect(foldBody!.querySelectorAll('[data-testid="thinking-step-body"]')).toHaveLength(0)
      expect(foldBody!.textContent).not.toContain("Analyzing module boundaries for batch 1.")

      await act(async () => {
        thinkingToggles[0].dispatchEvent(new MouseEvent("click", { bubbles: true }))
      })
      expect(thinkingToggles[0].getAttribute("aria-expanded")).toBe("true")
      const thinkingBodies = foldBody!.querySelectorAll('[data-testid="thinking-step-body"]')
      expect(thinkingBodies).toHaveLength(1)
      expect(thinkingBodies[0].textContent).toContain("Analyzing module boundaries for batch 1.")

      await act(async () => {
        thinkingToggles[0].dispatchEvent(new MouseEvent("click", { bubbles: true }))
      })
      expect(thinkingToggles[0].getAttribute("aria-expanded")).toBe("false")
      expect(foldBody!.querySelectorAll('[data-testid="thinking-step-body"]')).toHaveLength(0)

      // Consecutive read-only exploration steps cluster cleanly and expand on click
      const explorationToggles = foldBody!.querySelectorAll('[data-testid="exploration-group-toggle"]')
      expect(explorationToggles.length).toBeGreaterThan(0)
      expect(explorationToggles[0].getAttribute("aria-expanded")).toBe("false")
      await act(async () => {
        explorationToggles[0].dispatchEvent(new MouseEvent("click", { bubbles: true }))
      })
      expect(explorationToggles[0].getAttribute("aria-expanded")).toBe("true")

      // Click fold toggle again collapses cleanly
      await act(async () => {
        toggleBtn!.dispatchEvent(new MouseEvent("click", { bubbles: true }))
      })
      expect(toggleBtn!.getAttribute("aria-expanded")).toBe("false")
      expect(container.querySelector('[data-testid="agent-loop-fold-body"]')).toBeNull()

      // Auto-collapse transition: when defaultExpanded=true while running, finishing collapses automatically
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <AgentLoopFoldBlock
              steps={[{ id: "s1", kind: "action", label: "Compile", detail: "mvn test", status: "running" }]}
              running={true}
              defaultExpanded={true}
              elapsedSec={4}
            />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="agent-loop-fold-toggle"]')?.getAttribute("aria-expanded")).toBe("true")

      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <AgentLoopFoldBlock
              steps={[{ id: "s1", kind: "action", label: "Compile", detail: "mvn test", status: "success", durationMs: 4000 }]}
              running={false}
              defaultExpanded={true}
              totalDurationMs={4000}
            />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="agent-loop-fold-toggle"]')?.getAttribute("aria-expanded")).toBe("false")
    } finally {
      while (cleanups.length > 0) await cleanups.pop()?.()
      await i18n.changeLanguage(prevLang)
    }
  })

  test("AgentLoopFoldBlock exports pure decoupled props contract reusable for TP-M1-04 Worker detail views", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      // Pure source boundary: zero imports from ChatMessageStream / ChatTurnItem / UiSlotRegistry / StreamingDeltaStore
      const foldSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AgentLoopFoldBlock.tsx"), "utf8")
      expect(foldSrc).not.toMatch(/from\s+["'][^"']*(ChatMessageStream|ChatTurnItem|UiSlotRegistry|streamingDeltaBuffer)/)

      // Convert raw Worker activity steps without any chat-stream structures
      const workerSteps: AgentLoopStep[] = mapWorkerStepsToLoopSteps([
        { kind: "checkout", name: "Prepare worktree", status: "completed", summary: "branch fix/auth", ts: 100 },
        { kind: "test", name: "Run verification", status: "running", summary: "mvn -pl ai4j-cli test", ts: 200 },
        { kind: "audit", name: "Check diff", status: "failed", summary: "1 assertion failed", ts: 300 },
      ])
      expect(workerSteps).toHaveLength(3)
      expect(workerSteps[0]).toMatchObject({ kind: "action", label: "Prepare worktree", status: "success" })
      expect(workerSteps[1]).toMatchObject({ kind: "action", label: "Run verification", status: "running" })
      expect(workerSteps[2]).toMatchObject({ kind: "action", label: "Check diff", status: "error" })

      // Summary derives live action title cleanly from running worker action
      const summary = deriveAgentLoopSummary(workerSteps, true, i18n.t.bind(i18n))
      expect(summary.title).toContain("Run verification")
      expect(summary.title).toContain("mvn -pl ai4j-cli test")
      expect(summary.hasRunningTool).toBe(true)
      expect(summary.hasError).toBe(true)

      // Pure props rendering with controlled expanded + liveTitle override
      const expandedChanges: boolean[] = []
      const pureProps: AgentLoopFoldBlockProps = {
        steps: workerSteps,
        running: true,
        liveTitle: "Worker-2 · Running JUnit regression",
        elapsedSec: 75,
        expanded: true,
        onExpandedChange: (next) => expandedChanges.push(next),
      }

      const { container, root } = installDom()
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <AgentLoopFoldBlock {...pureProps} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="agent-loop-fold-title"]')?.textContent).toBe("Worker-2 · Running JUnit regression")
      expect(container.querySelector('[data-testid="agent-loop-fold-title"]')?.querySelector(".ai4j-shimmer")).not.toBeNull()
      expect(container.textContent).toContain("1m 15s")
      expect(container.querySelector('[data-testid="agent-loop-fold-body"]')?.textContent).toContain("Prepare worktree")

      await act(async () => {
        container.querySelector('[data-testid="agent-loop-fold-toggle"]')?.dispatchEvent(new MouseEvent("click", { bubbles: true }))
      })
      expect(expandedChanges).toEqual([false])

      // Verify partitionAssistantTimeline excludes todo_write from loopSteps, never swallows assistant text as note, and preserves inline A2UI
      const partitioned = partitionAssistantTimeline([
        { id: "n1", kind: "text", text: "Scanning workspace first." },
        { id: "td1", kind: "tool", tool: { id: "td1", verb: "Todo", rawName: "todo_write", target: "1/2", status: "success", summary: "ok", durationMs: 5 } },
        { id: "t1", kind: "tool", tool: { id: "t1", verb: "read_file", target: "pom.xml", status: "success", summary: "ok", durationMs: 10 } },
        { id: "a1", kind: "a2ui", surfaceId: "surf_1" },
        { id: "r1", kind: "text", text: "Final concise answer." },
      ])
      expect(partitioned.loopSteps.map((s) => s.kind)).toEqual(["tool"])
      expect(partitioned.replyItems.map((i) => i.kind)).toEqual(["text", "a2ui", "text"])
    } finally {
      while (cleanups.length > 0) await cleanups.pop()?.()
      await i18n.changeLanguage(prevLang)
    }
  })

  test("InlineHarnessMicroCards and FloatingTaskGoalTray are deleted with zero workspace-wide pending banners above composer (no cross-session bleed)", () => {
    // Deleted legacy files
    expect(existsSync(resolve(SRC_ROOT, "components/iceberg/InlineHarnessMicroCards.tsx"))).toBe(false)
    expect(existsSync(resolve(SRC_ROOT, "components/workbench/FloatingTaskGoalTray.tsx"))).toBe(false)
    expect(existsSync(resolve(SRC_ROOT, "components/ai/ThoughtChainGroup.tsx"))).toBe(false)
    expect(existsSync(resolve(SRC_ROOT, "components/ai/AssistantTimelineBlocks.tsx"))).toBe(false)
    expect(existsSync(resolve(SRC_ROOT, "components/workbench/ChatTurnAuxiliary.tsx"))).toBe(false)
    expect(existsSync(resolve(SRC_ROOT, "components/ai/tools/ExplorationGroupRow.tsx"))).toBe(false)

    // Zero imports/mounts anywhere under src/
    for (const file of listTsFilesRecursive(SRC_ROOT)) {
      const content = readCachedText(file)
      expect(content, `${file} must not reference InlineHarnessMicroCards`).not.toContain("InlineHarnessMicroCards")
      expect(content, `${file} must not reference FloatingTaskGoalTray`).not.toContain("FloatingTaskGoalTray")
    }

    // App.tsx removes both composer banners, preserves session-scoped goal gate and on-demand Secret Vault dialog
    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    expect(appSrc).not.toContain("<InlineHarnessMicroCards")
    expect(appSrc).not.toContain("<FloatingTaskGoalTray")
    expect(appSrc).toContain("sessionHasGoalInteraction")
    expect(appSrc).toContain("secretVaultOpen={iceberg.showSecretEntryCard}")

    // ComposerInteractionCards renders nothing when current session has no live approval/question/queue
    const idleComposerCards = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ComposerInteractionCards
          queuedPrompts={[]}
          queuedTrayExpanded={false}
          onToggleQueuedTray={() => {}}
          onSteerQueued={() => {}}
          onEditQueued={() => {}}
          onRemoveQueued={() => {}}
          activeApproval={null}
          approvalsCount={0}
          isMobileViewport={false}
          hasPairedDeviceToken={false}
          pendingHighRiskApproval={null}
          onSetPendingHighRisk={() => {}}
          onApprove={() => {}}
          activeQuestion={null}
          questionDraft=""
          onChangeQuestionDraft={() => {}}
          onAnswerQuestion={() => {}}
          canRedo={false}
          redoing={false}
          busy={false}
          onRedo={() => {}}
        />
      </I18nextProvider>,
    )
    expect(idleComposerCards).toBe("")

    // Current-session D19 boundary approval & ask_user question render strictly scoped cards
    const activeInteractionHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ComposerInteractionCards
          queuedPrompts={[]}
          queuedTrayExpanded={false}
          onToggleQueuedTray={() => {}}
          onSteerQueued={() => {}}
          onEditQueued={() => {}}
          onRemoveQueued={() => {}}
          activeApproval={{ approvalId: "ap-1", tool: "bash", command: "git push origin main" }}
          approvalsCount={1}
          isMobileViewport={false}
          hasPairedDeviceToken={false}
          pendingHighRiskApproval={null}
          onSetPendingHighRisk={() => {}}
          onApprove={() => {}}
          activeQuestion={{ questionId: "q-1", question: "Choose storage engine?", options: ["SQLite", "PostgreSQL"] }}
          questionDraft=""
          onChangeQuestionDraft={() => {}}
          onAnswerQuestion={() => {}}
          canRedo={false}
          redoing={false}
          busy={false}
          onRedo={() => {}}
        />
      </I18nextProvider>,
    )
    expect(activeInteractionHtml).toContain('data-testid="session-approval-card"')
    expect(activeInteractionHtml).toContain('data-testid="session-question-card"')
    expect(activeInteractionHtml).toContain("Choose storage engine?")
    expect(activeInteractionHtml).not.toContain('data-testid="iceberg-micro-cards"')
    expect(activeInteractionHtml).not.toContain('data-testid="floating-todo-tray"')
  })

  test("Refactored chat stream enforces honest status: zero % progress bars, zero ETAs/prices, and zero forbidden terms (贾维斯/CEO/台账)", async () => {
    const prevLang = i18n.language
    try {
      const completedTurn: ChatTurn = {
        id: "t-honest-a",
        role: "assistant",
        text: "Updated stream components cleanly.",
        streaming: false,
        timeline: build100PlusStepTimeline({ runningLastTool: false, includeFinalReply: true }),
        turnUsage: { totalTokens: 1200, inputTokens: 800, outputTokens: 400, durationMs: 2100 },
      }
      const todoTool: ChatToolCall = {
        id: "todo-1",
        verb: "todo_write",
        rawName: "todo_write",
        target: "2/4 · Verifying tests",
        status: "success",
        durationMs: 15,
        arguments: JSON.stringify({
          todos: [
            { id: "1", label: "Build fold block", status: "done" },
            { id: "2", label: "Slim turn item", status: "done" },
            { id: "3", label: "Verify tests", activeForm: "Verifying tests", status: "active" },
            { id: "4", label: "Run E2E", status: "pending" },
          ],
        }),
      }

      for (const lang of ["zh-CN", "en"] as const) {
        await i18n.changeLanguage(lang)
        const streamHtml = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <ChatMessageStream {...makeStreamProps([completedTurn])} />
          </I18nextProvider>,
        )
        const foldExpandedHtml = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <AgentLoopFoldBlock
              steps={[
                { id: "th-1", kind: "thinking", text: "Checking honest status rules" },
                { id: "tl-todo", kind: "tool", tool: todoTool },
              ]}
              running={false}
              defaultExpanded={true}
              totalDurationMs={1250}
              processMode="expanded"
            />
          </I18nextProvider>,
        )
        const todoHtml = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <TodoToolCard tool={todoTool} processMode="expanded" />
          </I18nextProvider>,
        )

        for (const html of [streamHtml, foldExpandedHtml, todoHtml]) {
          expect(html).not.toContain('role="progressbar"')
          // Strip style/class attributes so CSS layout widths like max-w-[82%] are not confused with progress text
          const visibleText = html.replace(/<[^>]+>/g, " ")
          expect(visibleText).not.toMatch(/\b\d{1,3}%/)
          expect(visibleText).not.toMatch(FORBIDDEN_PRICE_OR_ETA_RE)
          expect(visibleText).not.toMatch(FORBIDDEN_CEO_RE)
          for (const term of FORBIDDEN_TERMS) {
            expect(visibleText).not.toContain(term)
          }
        }
        expect(todoHtml).toContain("2/4")
        expect(todoHtml).not.toContain("50%")
      }

      // Source audit across refactored chat-stream files
      const refactoredFiles = [
        "components/workbench/AgentLoopFoldBlock.tsx",
        "components/workbench/ChatMessageStream.tsx",
        "components/workbench/ChatTurnItem.tsx",
        "components/workbench/ComposerInteractionCards.tsx",
        "components/workbench/FloatingComposerCard.tsx",
        "components/ai/TodoToolCard.tsx",
        "components/ai/AgentBlocks.tsx",
        "components/ai/DeliverableCard.tsx",
      ]
      for (const rel of refactoredFiles) {
        const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
        expect(src, `${rel} must not contain role="progressbar"`).not.toContain('role="progressbar"')
        expect(src, `${rel} must not contain forbidden CEO term`).not.toMatch(FORBIDDEN_CEO_RE)
        for (const term of FORBIDDEN_TERMS) {
          expect(src, `${rel} must not contain forbidden term ${term}`).not.toContain(term)
        }
      }
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Codex-style segmented timeline renders mid-turn steer outside thinking fold, hides User-steer context, promotes trailing replies, and sanitizes DSML titles", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const timeline: ChatTimelineItem[] = [
        { id: "th-1", kind: "thinking", text: "Checking git status first." },
        { id: "txt-1", kind: "text", text: "`git status` 显示分支与 `origin/main` 同步，没有未暂存修改。" },
        { id: "st-1", kind: "steer", text: "介绍一下这个项目", timestamp: "17:41" },
        { id: "ctx-steer", kind: "context", context: { source: "User-steer", body: "Queued prompt steered immediately: 介绍一下这个项目" } },
        { id: "th-2", kind: "thinking", text: "Inspecting project structure after steer." },
        { id: "txt-2", kind: "text", text: "这是一个 AI 模型路由网关项目。" },
      ]

      const segments = segmentAssistantTimeline(timeline, { streaming: false })
      expect(segments.map((s) => s.kind)).toEqual(["segment", "steer", "segment"])
      const firstSeg = segments[0] as Extract<(typeof segments)[number], { kind: "segment" }>
      const steerSeg = segments[1] as Extract<(typeof segments)[number], { kind: "steer" }>
      const secondSeg = segments[2] as Extract<(typeof segments)[number], { kind: "segment" }>

      // First segment promotes assistant answer outside fold; second segment hides User-steer context
      expect(firstSeg.replyItems.map((it) => it.kind)).toEqual(["text"])
      expect(steerSeg.text).toBe("介绍一下这个项目")
      expect(secondSeg.loopSteps.some((s) => s.kind === "context")).toBe(false)
      expect(secondSeg.replyItems.map((it) => it.kind)).toEqual(["text"])

      // Turn ending on trailing thinking preserves earlier assistant reply outside the fold block chronologically
      const trailingThinkingSegments = segmentAssistantTimeline(
        [
          { id: "th-a", kind: "thinking", text: "Initial reasoning" },
          { id: "txt-a", kind: "text", text: "最终答复正文不应被折叠吞没。" },
          { id: "th-b", kind: "thinking", text: "Trailing reflection without new text" },
        ],
        { streaming: false },
      )
      expect(trailingThinkingSegments).toHaveLength(2)
      const firstTrailingSeg = trailingThinkingSegments[0] as Extract<(typeof trailingThinkingSegments)[number], { kind: "segment" }>
      const secondTrailingSeg = trailingThinkingSegments[1] as Extract<(typeof trailingThinkingSegments)[number], { kind: "segment" }>
      expect(firstTrailingSeg.replyItems.some((it) => it.kind === "text" && it.text.includes("最终答复正文不应被折叠吞没"))).toBe(true)
      expect(secondTrailingSeg.loopSteps.map((s) => s.kind)).toEqual(["thinking"])
      expect(secondTrailingSeg.replyItems).toEqual([])

      // Mounted ChatMessageStream renders steer as a first-class right-aligned bubble outside AgentLoopFoldBlock
      const turn: ChatTurn = {
        id: "turn-codex-steer-a",
        role: "assistant",
        text: "这是一个 AI 模型路由网关项目。",
        thinking: "",
        tools: [],
        timeline,
        streaming: false,
        timestamp: "17:41",
      }
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ChatMessageStream {...makeStreamProps([turn])} />
        </I18nextProvider>,
      )
      expect(html).toContain('data-testid="chat-steer-bubble"')
      expect(html).toContain("介绍一下这个项目")
      expect(html).toContain("中途插话")
      expect(html).not.toContain("User-steer")
      expect(html).toContain("这是一个 AI 模型路由网关项目")

      // Trajectory hydration converts User-steer context into steer & deduplicates when promoted to next user turn
      const hydrated = hydrateTurnsFromTrajectory([
        { id: "u1", kind: "user", turnId: "t1", rawContent: "当前两处改动是什么？", timestampMs: 1000 },
        { id: "a1", kind: "assistant", turnId: "t1", rawContent: "没有未暂存修改。", timestampMs: 2000 },
        { id: "c1", kind: "context", turnId: "t1", source: "User-steer", preview: "Queued prompt steered immediately: 介绍一下这个项目", sourceMeta: { input: "介绍一下这个项目" }, timestampMs: 2500 },
        { id: "u2", kind: "user", turnId: "t2", rawContent: "介绍一下这个项目", timestampMs: 3000 },
      ])
      expect(hydrated.map((item) => item.role)).toEqual(["user", "assistant", "user"])
      expect(hydrated[1].timeline?.some((it) => it.kind === "steer")).toBe(false)

      // Live stripTrailingDuplicateSteer helper removes trailing steer when next turn starts with same text
      const deduped = stripTrailingDuplicateSteer(
        [{ id: "t1-a", role: "assistant", text: "ok", timeline: [{ id: "st-tail", kind: "steer", text: "介绍一下这个项目" }] }],
        "介绍一下这个项目",
      )
      expect(deduped[0].timeline).toEqual([])

      // DSML token corruption never leaks into sidebar or header session title
      expect(sanitizeSessionTitle("< | DSML | calls>", "sess-1", "未命名会话")).toBe("未命名会话")
      expect(sanitizeSessionTitle("<\uFF5CDSML\uFF5Cfunction_calls>", "sess-1", "未命名会话")).toBe("未命名会话")
      expect(sanitizeSessionTitle("ModelHarbor 架构介绍", "sess-1", "未命名会话")).toBe("ModelHarbor 架构介绍")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Antigravity-style interleaved timeline renders intermediate assistant replies outside collapsed fold blocks and excludes todo_write from agent-loop-fold-body", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const todoTool: ChatToolCall = {
        id: "tool-todo-1",
        verb: "Todo",
        rawName: "todo_write",
        target: "1/3 · Reading routes",
        status: "success",
        summary: "Updated checklist",
        durationMs: 8,
        arguments: JSON.stringify({
          todos: [
            { id: "1", label: "Scan workspace", status: "done" },
            { id: "2", label: "Read HTTP routes", activeForm: "Reading HTTP routes", status: "active" },
            { id: "3", label: "Summarize architecture", status: "pending" },
          ],
        }),
      }
      const multiStepTimeline: ChatTimelineItem[] = [
        { id: "th-1", kind: "thinking", text: "PLAN_THOUGHT_ALPHA: Inspect workspace first." },
        { id: "tl-todo", kind: "tool", tool: todoTool },
        { id: "txt-1", kind: "text", text: "Step 1 done: Bash 输出被截断，我直接读取完整扫描结果文件。" },
        {
          id: "tl-read",
          kind: "tool",
          tool: { id: "read-1", verb: "read_file", rawName: "read_file", target: "src/routes.ts", status: "success", summary: "ok", durationMs: 320 },
        },
        { id: "th-2", kind: "thinking", text: "PLAN_THOUGHT_BETA: Cross-check handlers and frontend." },
        {
          id: "tl-bash",
          kind: "tool",
          tool: { id: "bash-1", verb: "bash", rawName: "bash", target: "bun test", status: "success", summary: "PASS", durationMs: 680 },
        },
        { id: "txt-2", kind: "text", text: "Final answer: 所有模块与路由已核对完成。" },
      ]

      // Pure segmentation check
      const segs = segmentAssistantTimeline(multiStepTimeline, { streaming: false })
      expect(segs).toHaveLength(2)
      const s0 = segs[0] as Extract<(typeof segs)[number], { kind: "segment" }>
      const s1 = segs[1] as Extract<(typeof segs)[number], { kind: "segment" }>
      expect(s0.loopSteps.map((s) => s.kind)).toEqual(["thinking"])
      expect(s0.replyItems.map((i) => i.kind)).toEqual(["text"])
      expect(s1.loopSteps.map((s) => s.kind)).toEqual(["tool", "thinking", "tool"])
      expect(s1.replyItems.map((i) => i.kind)).toEqual(["text"])
      // Zero todo_write tools or swallowed note steps in either segment
      for (const seg of [s0, s1]) {
        expect(seg.loopSteps.some((s) => s.kind === "note")).toBe(false)
        expect(seg.loopSteps.some((s) => s.kind === "tool" && s.tool.rawName === "todo_write")).toBe(false)
      }

      // Live DOM check: both intermediate and final replies are visible while every fold block is collapsed
      const { container, root } = installDom()
      const turn: ChatTurn = {
        id: "t-interleaved-a",
        role: "assistant",
        text: "Step 1 done: Bash 输出被截断，我直接读取完整扫描结果文件。\n\nFinal answer: 所有模块与路由已核对完成。",
        streaming: false,
        timeline: multiStepTimeline,
        timestamp: "18:10",
        turnUsage: { totalTokens: 3200, inputTokens: 2000, outputTokens: 1200, durationMs: 9500 },
      }

      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <ChatMessageStream {...makeStreamProps([turn])} />
          </I18nextProvider>,
        )
      })

      const foldBlocks = container.querySelectorAll('[data-testid="agent-loop-fold-block"]')
      expect(foldBlocks).toHaveLength(2)
      // Multi-segment completed turns use per-segment durations instead of repeating the whole-turn 9.5s duration
      expect(foldBlocks[0].textContent).not.toContain("9.5")
      expect(foldBlocks[1].textContent).not.toContain("9.5")
      expect(foldBlocks[1].textContent).toContain("1.0")

      const replyBlocks = container.querySelectorAll('[data-testid="assistant-reply-block"]')
      expect(replyBlocks).toHaveLength(2)
      expect(replyBlocks[0].textContent).toContain("Step 1 done: Bash 输出被截断")
      expect(replyBlocks[1].textContent).toContain("Final answer: 所有模块与路由已核对完成")
      // Neither reply block is nested inside any fold block
      for (const rb of replyBlocks) {
        for (const fb of foldBlocks) {
          expect(fb.contains(rb)).toBe(false)
        }
      }
      // Every fold block starts collapsed, hiding raw thinking/tools while replies stay visible
      expect(container.querySelectorAll('[data-testid="agent-loop-fold-body"]')).toHaveLength(0)
      expect(container.textContent).not.toContain("PLAN_THOUGHT_ALPHA")
      expect(container.textContent).not.toContain("PLAN_THOUGHT_BETA")
      expect(container.textContent).not.toContain("routes.ts")
      // Strict chronological DOM order: Fold 0 -> Reply 0 -> Fold 1 -> Reply 1
      const renderedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ChatMessageStream {...makeStreamProps([turn])} />
        </I18nextProvider>,
      )
      const iFold0 = renderedHtml.indexOf('data-testid="agent-loop-fold-block"')
      const iRep0 = renderedHtml.indexOf("Step 1 done: Bash 输出被截断")
      const iFold1 = renderedHtml.indexOf('data-testid="agent-loop-fold-block"', iFold0 + 1)
      const iRep1 = renderedHtml.indexOf("Final answer: 所有模块与路由已核对完成")
      expect(iFold0).toBeGreaterThan(-1)
      expect(iRep0).toBeGreaterThan(iFold0)
      expect(iFold1).toBeGreaterThan(iRep0)
      expect(iRep1).toBeGreaterThan(iFold1)

      // Expand BOTH fold blocks and verify ZERO todo_write cards appear inside any agent-loop-fold-body
      const toggles = container.querySelectorAll('[data-testid="agent-loop-fold-toggle"]')
      expect(toggles).toHaveLength(2)
      for (const btn of toggles) {
        await act(async () => {
          btn.dispatchEvent(new MouseEvent("click", { bubbles: true }))
        })
      }
      const bodies = container.querySelectorAll('[data-testid="agent-loop-fold-body"]')
      expect(bodies).toHaveLength(2)
      expect(bodies[0].textContent).toContain("PLAN_THOUGHT_ALPHA")
      expect(bodies[1].textContent).toContain("routes.ts")
      expect(bodies[1].textContent).toContain("PLAN_THOUGHT_BETA")
      expect(bodies[1].textContent).toContain("bun test")
      for (const body of bodies) {
        expect(body.querySelector('[data-testid="todo-tool-card"]')).toBeNull()
        expect(body.textContent).not.toContain("todo_write")
        expect(body.textContent).not.toContain("更新任务清单")
      }

      // Live streaming transition: segment 0 settles as soon as intermediate text streams, and segment 1 becomes live
      const streamingMidTurn: ChatTurn = {
        id: "t-interleaved-a",
        role: "assistant",
        text: "Step 1 done: Bash 输出被截断",
        streaming: true,
        timeline: [
          { id: "th-1", kind: "thinking", text: "Initial thinking" },
          { id: "txt-1", kind: "text", text: "Step 1 done: Bash 输出被截断" },
          { id: "tl-run", kind: "tool", tool: { id: "run-2", verb: "bash", target: "npm run build", status: "running", summary: "", durationMs: 0 } },
        ],
        timestamp: "18:11",
      }
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <ChatMessageStream {...makeStreamProps([streamingMidTurn], { busy: true, busyElapsedSec: 12 })} />
          </I18nextProvider>,
        )
      })
      const liveFolds = container.querySelectorAll('[data-testid="agent-loop-fold-block"]')
      expect(liveFolds).toHaveLength(2)
      expect(liveFolds[0].getAttribute("data-running")).toBe("false")
      expect(liveFolds[1].getAttribute("data-running")).toBe("true")
      expect(liveFolds[1].textContent).toContain("npm run build")
      expect(container.textContent).toContain("Step 1 done: Bash 输出被截断")
    } finally {
      while (cleanups.length > 0) await cleanups.pop()?.()
      await i18n.changeLanguage(prevLang)
    }
  })

  test("SessionTodoChecklist stays strictly session-scoped, supports toggle without cross-session bleed, and obeys honest-status and token rules", async () => {
    const prevLang = i18n.language
    try {
      const { container, root } = installDom()
      const todosSessionA = [
        { id: "a1", label: "Inspect AgentLoopFoldBlock", status: "done" as const },
        { id: "a2", label: "Lift session todo checklist", activeForm: "Lifting session todo checklist", status: "active" as const },
        { id: "a3", label: "Verify E2E in browser", status: "pending" as const },
      ]
      const todosSessionB = [
        { id: "b1", label: "Session B isolated task", status: "pending" as const },
      ]

      // 1. Empty todos renders nothing (zero chrome when session has no todos)
      await i18n.changeLanguage("zh-CN")
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SessionTodoChecklist sessionId="sess-empty" todos={[]} open={true} onToggleOpen={() => {}} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="session-todo-checklist"]')).toBeNull()

      // 2. Session A renders expanded checklist with honest 1/3 counter (no progressbar, no %)
      let toggleClicks = 0
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SessionTodoChecklist
              sessionId="sess-A"
              todos={todosSessionA}
              open={true}
              onToggleOpen={() => { toggleClicks += 1 }}
            />
          </I18nextProvider>,
        )
      })
      const cardA = container.querySelector('[data-testid="session-todo-checklist"]')
      expect(cardA).not.toBeNull()
      expect(cardA!.getAttribute("data-session-id")).toBe("sess-A")
      expect(container.querySelector('[data-testid="session-todo-counter"]')?.textContent).toBe("1/3")
      expect(container.querySelectorAll('[data-testid="session-todo-item"]')).toHaveLength(3)
      expect(cardA!.textContent).toContain("Lifting session todo checklist")
      expect(cardA!.textContent).not.toMatch(/\b\d{1,3}%/)
      expect(container.querySelector('[role="progressbar"]')).toBeNull()

      // Clicking toggle fires callback cleanly
      await act(async () => {
        container.querySelector('[data-testid="session-todo-toggle"]')?.dispatchEvent(new MouseEvent("click", { bubbles: true }))
      })
      expect(toggleClicks).toBe(1)

      // Collapsed view hides full list and surfaces current active focus label cleanly
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SessionTodoChecklist sessionId="sess-A" todos={todosSessionA} open={false} onToggleOpen={() => {}} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="session-todo-list"]')).toBeNull()
      expect(container.textContent).toContain("Lifting session todo checklist")

      // 3. Switching to Session B swaps strictly to Session B todos (zero Session A bleed)
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SessionTodoChecklist sessionId="sess-B" todos={todosSessionB} open={true} onToggleOpen={() => {}} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="session-todo-checklist"]')?.getAttribute("data-session-id")).toBe("sess-B")
      expect(container.textContent).toContain("Session B isolated task")
      expect(container.textContent).not.toContain("Inspect AgentLoopFoldBlock")
      expect(container.textContent).not.toContain("Lifting session todo checklist")

      // 4. Switching to Session C with empty todos clears the checklist completely
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SessionTodoChecklist sessionId="sess-C" todos={[]} open={false} onToggleOpen={() => {}} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="session-todo-checklist"]')).toBeNull()

      // 5. English localization has zero CJK leak
      await act(async () => {
        await i18n.changeLanguage("en")
      })
      const enHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SessionTodoChecklist
            sessionId="sess-en"
            todos={[{ id: "e1", label: "Ship fix", status: "done" }]}
            open={false}
            onToggleOpen={() => {}}
          />
        </I18nextProvider>,
      )
      expect(enHtml).toContain("Tasks")
      expect(enHtml).toContain("1/1")
      expect(enHtml).toContain("All completed")
      expect(/[\u4e00-\u9fff]/.test(enHtml)).toBe(false)

      // 6. Source audit on SessionTodoChecklist.tsx and PrimaryChatPane.tsx
      const checklistSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/SessionTodoChecklist.tsx"), "utf8")
      expect(/[\u4e00-\u9fff]/.test(checklistSrc)).toBe(false)
      expect(/\b(bg|text|border)-zinc-\d{2,3}\b/.test(checklistSrc)).toBe(false)
      expect(/#[0-9a-fA-F]{6}\b/.test(checklistSrc)).toBe(false)
      expect(checklistSrc).not.toContain('role="progressbar"')
      expect(checklistSrc).not.toContain("text-[12px]")
      const primaryPaneSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/PrimaryChatPane.tsx"), "utf8")
      expect(primaryPaneSrc).toContain("<SessionTodoChecklist")
      expect(primaryPaneSrc).toContain("session.todos")
    } finally {
      while (cleanups.length > 0) await cleanups.pop()?.()
      await i18n.changeLanguage(prevLang)
    }
  })

  test("AgentLoopFoldBlock hides stepCountMeta in fold header and makes thinking steps collapsed by default and toggleable", async () => {
    const prevLang = i18n.language
    try {
      const longHeadline =
        "Inspecting every workbench component layout constraint and comparing fold header metadata across desktop views"
      const steps: AgentLoopStep[] = [
        {
          id: "think-a",
          kind: "thinking",
          text: `**${longHeadline}**\nDetailed paragraph alpha that stays hidden until toggled open.`,
          durationMs: 1200,
        },
        {
          id: "tool-web",
          kind: "tool",
          tool: {
            id: "web-1",
            verb: "web_search",
            rawName: "web_search",
            target: "react disclosure pattern",
            status: "success",
            summary: "Found 2 docs",
            durationMs: 300,
          },
        },
        {
          id: "tool-bash",
          kind: "tool",
          tool: {
            id: "bash-1",
            verb: "bash",
            rawName: "bash",
            target: "bun test tests/chat-loop-fold.test.tsx",
            status: "success",
            summary: "PASS",
            durationMs: 250,
          },
        },
        {
          id: "think-b",
          kind: "thinking",
          text: "Second reflection headline\nDetailed paragraph beta for independent toggle check.",
          durationMs: 0,
        },
      ]

      for (const lang of ["zh-CN", "en"] as const) {
        await i18n.changeLanguage(lang)
        const summary = deriveAgentLoopSummary(steps, false, i18n.t.bind(i18n))
        expect(summary.stepCount).toBe(2)
        expect(summary.searchCount).toBe(1)
        expect(summary.thinkingCount).toBe(2)

        const { container, root } = installDom()
        await act(async () => {
          root.render(
            <I18nextProvider i18n={i18n}>
              <AgentLoopFoldBlock steps={steps} running={false} totalDurationMs={1800} />
            </I18nextProvider>,
          )
        })

        const foldBlock = container.querySelector('[data-testid="agent-loop-fold-block"]')
        expect(foldBlock).not.toBeNull()
        expect(foldBlock!.getAttribute("data-step-count")).toBe("2")

        const foldToggle = container.querySelector('[data-testid="agent-loop-fold-toggle"]')
        expect(foldToggle).not.toBeNull()
        const headerText = foldToggle!.textContent
        expect(headerText).toContain(lang === "zh-CN" ? "已深度思考" : "Thought deeply")
        expect(headerText).toContain("1.8 秒")
        expect(headerText).toContain(lang === "zh-CN" ? "1 次联网搜索" : "1 web searches")
        expect(headerText).not.toContain("个步骤")
        expect(headerText).not.toMatch(/\d+\s*(个步骤|steps)/i)

        // Expand the fold block: both thinking items start collapsed
        await act(async () => {
          foldToggle!.dispatchEvent(new MouseEvent("click", { bubbles: true }))
        })
        const foldBody = container.querySelector('[data-testid="agent-loop-fold-body"]')
        expect(foldBody).not.toBeNull()

        const thinkingToggles = foldBody!.querySelectorAll('[data-testid="thinking-step-toggle"]')
        expect(thinkingToggles).toHaveLength(2)
        expect(thinkingToggles[0].getAttribute("aria-expanded")).toBe("false")
        expect(thinkingToggles[1].getAttribute("aria-expanded")).toBe("false")
        expect(foldBody!.querySelectorAll('[data-testid="thinking-step-body"]')).toHaveLength(0)

        const expectedLabel = lang === "zh-CN" ? "思考内容" : "Thinking"
        expect(thinkingToggles[0].textContent).toContain(expectedLabel)
        expect(thinkingToggles[0].textContent).toContain("…")
        expect(thinkingToggles[0].textContent).toContain("1.2 秒")
        expect(thinkingToggles[1].textContent).toContain("Second reflection headline")
        expect(thinkingToggles[1].textContent).not.toMatch(/0$/)
        expect(foldBody!.textContent).not.toContain("Detailed paragraph alpha")
        expect(foldBody!.textContent).not.toContain("Detailed paragraph beta")

        // Clicking first thinking toggle expands only the first body and hides its inline collapsed preview
        await act(async () => {
          thinkingToggles[0].dispatchEvent(new MouseEvent("click", { bubbles: true }))
        })
        expect(thinkingToggles[0].getAttribute("aria-expanded")).toBe("true")
        expect(thinkingToggles[1].getAttribute("aria-expanded")).toBe("false")
        expect(thinkingToggles[0].textContent).not.toContain("…")

        const expandedBodies = foldBody!.querySelectorAll('[data-testid="thinking-step-body"]')
        expect(expandedBodies).toHaveLength(1)
        expect(expandedBodies[0].textContent).toContain("Detailed paragraph alpha")
        expect(foldBody!.textContent).not.toContain("Detailed paragraph beta")

        // Clicking first thinking toggle again collapses it cleanly
        await act(async () => {
          thinkingToggles[0].dispatchEvent(new MouseEvent("click", { bubbles: true }))
        })
        expect(thinkingToggles[0].getAttribute("aria-expanded")).toBe("false")
        expect(foldBody!.querySelectorAll('[data-testid="thinking-step-body"]')).toHaveLength(0)
        expect(thinkingToggles[0].textContent).toContain("…")

        while (cleanups.length > 0) await cleanups.pop()?.()
      }
    } finally {
      while (cleanups.length > 0) await cleanups.pop()?.()
      await i18n.changeLanguage(prevLang)
    }
  })
})
