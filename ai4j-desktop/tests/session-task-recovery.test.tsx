import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { ArtifactDeliverableCard } from "../src/components/ai/DeliverableCard"
import { RightDockDeliverablesTab } from "../src/components/dock/RightDockDeliverablesTab"
import { TaskInspectDrawerPane } from "../src/components/iceberg/TaskInspectDrawerPane"
import { EmptyLandingHero } from "../src/components/workbench/EmptyLandingHero"
import { SessionOverviewCard, type SessionOverviewCardProps } from "../src/components/workbench/SessionOverviewCard"
import i18n from "../src/i18n"
import {
  buildLocalOnlyExportPatchHint,
  deriveSubmissionDeliverables,
  normalizeDeliverableItem,
  normalizeSubmissionVersion,
  resolveDeliverableAvailabilityScope,
} from "../src/lib/deliverableHonesty"
import { buildTaskResumePrompt, deriveResumableTasks, deriveTaskRecoveryContext } from "../src/lib/sessionTaskRecovery"
import type { DeliverableItem, HarnessOverview, HarnessSubmission, HarnessTask, SessionListItem } from "../src/types"

const SRC_ROOT = resolve(import.meta.dir, "../src")
const FORBIDDEN_JARGON = ["贾维斯", "CEO", "台账"]

// Minimal zero-dependency DOM harness for click tests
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
  style: Record<string, unknown>
  className: string
  attrs: Map<string, string>
  listeners: Map<string, Set<(ev: unknown) => void>>
  firstChild: FakeNode | null
  lastChild: FakeNode | null
  nextSibling: FakeNode | null
  previousSibling: FakeNode | null
  textContent: string
  appendChild: (c: FakeNode) => FakeNode
  insertBefore: (c: FakeNode, ref: FakeNode | null) => FakeNode
  removeChild: (c: FakeNode) => FakeNode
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
  addEventListener: (type: string, fn: (ev: unknown) => void) => void
  removeEventListener: (type: string, fn: (ev: unknown) => void) => void
  querySelectorAll: (selector: string) => FakeNode[]
  querySelector: (selector: string) => FakeNode | null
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
      get parentElement() { return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null },
      childNodes: [],
      get children() { return this.childNodes.filter((c) => c.nodeType === 1) },
      style: {
        setProperty(p: string, v: string) { this[p] = v },
        removeProperty(p: string) { delete this[p] },
        getPropertyValue(p: string) { return String(this[p] ?? "") },
      },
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
      get textContent(): string { return this.nodeType === 3 ? (this.nodeValue ?? "") : this.childNodes.map((c) => c.textContent).join("") },
      set textContent(val: string) {
        if (this.nodeType === 3) this.nodeValue = String(val ?? "")
        else {
          this.childNodes.forEach((c) => { c.parentNode = null })
          this.childNodes = []
          if (val) this.appendChild(ownerDocument.createTextNode(String(val)))
        }
      },
      appendChild(c: FakeNode) { if (c.parentNode) c.parentNode.removeChild(c); c.parentNode = this; this.childNodes.push(c); return c },
      insertBefore(c: FakeNode, ref: FakeNode | null) {
        if (c.parentNode) c.parentNode.removeChild(c)
        if (!ref) return this.appendChild(c)
        const idx = this.childNodes.indexOf(ref)
        if (idx < 0) return this.appendChild(c)
        c.parentNode = this
        this.childNodes.splice(idx, 0, c)
        return c
      },
      removeChild(c: FakeNode) {
        const idx = this.childNodes.indexOf(c)
        if (idx >= 0) { this.childNodes.splice(idx, 1); c.parentNode = null }
        return c
      },
      remove() { if (this.parentNode) this.parentNode.removeChild(this) },
      contains(other: FakeNode | null) { let cur = other; while (cur) { if (cur === this) return true; cur = cur.parentNode } return false },
      setAttribute(name: string, val: string) { attrs.set(name, String(val)); if (name === "value") this.value = String(val); if (name === "class") this.className = String(val) },
      setAttributeNS(_ns: string | null, name: string, val: string) { attrs.set(name, String(val)) },
      getAttribute(name: string) { return attrs.get(name) ?? null },
      removeAttribute(name: string) { attrs.delete(name) },
      hasAttribute(name: string) { return attrs.has(name) },
      addEventListener(type: string, fn: (ev: unknown) => void) { const set = listeners.get(type) ?? new Set(); listeners.set(type, set); set.add(fn) },
      removeEventListener(type: string, fn: (ev: unknown) => void) { listeners.get(type)?.delete(fn) },
      dispatchEvent(ev: Record<string, unknown>) {
        ev.target = ev.target ?? this
        ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
        ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true })
        let cur: FakeNode | null = this
        while (cur) {
          ev.currentTarget = cur
          for (const fn of cur.listeners.get(String(ev.type)) ?? []) fn(ev)
          if (ev.cancelBubble) break
          cur = cur.parentNode
        }
        return !ev.defaultPrevented
      },
      querySelectorAll(selector: string) {
        const out: FakeNode[] = []
        const attrVal = /^\[([a-zA-Z0-9_-]+)="([^"]+)"\]$/.exec(selector)
        const walk = (n: FakeNode) => {
          if (n.nodeType === 1) {
            if (attrVal) { if (n.getAttribute(attrVal[1]) === attrVal[2]) out.push(n) }
            else if (n.tagName?.toLowerCase() === selector.toLowerCase()) out.push(n)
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
    addEventListener(type: string, fn: (ev: unknown) => void) { const set = docListeners.get(type) ?? new Set(); docListeners.set(type, set); set.add(fn) },
    removeEventListener(type: string, fn: (ev: unknown) => void) { docListeners.get(type)?.delete(fn) },
    querySelectorAll(selector: string) { return doc.documentElement.querySelectorAll(selector) },
    querySelector(selector: string) { return doc.documentElement.querySelector(selector) },
  }
  doc.documentElement = doc.createElement("html")
  doc.head = doc.createElement("head")
  doc.body = doc.createElement("body")
  doc.documentElement.appendChild(doc.head)
  doc.documentElement.appendChild(doc.body)
  class FakeEvent { type: string; constructor(type: string) { this.type = type } }
  class FakeObserver { observe() {} unobserve() {} disconnect() {} }
  const win = {
    document: doc, window: null as unknown, innerWidth: 1440,
    navigator: { userAgent: "bun-test", platform: "Win32" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    HTMLElement: function HTMLElement() {}, HTMLIFrameElement: function HTMLIFrameElement() {},
    HTMLInputElement: function HTMLInputElement() {}, Element: function Element() {}, SVGElement: function SVGElement() {},
    Event: FakeEvent, CustomEvent: FakeEvent, MouseEvent: FakeEvent, KeyboardEvent: FakeEvent,
    MutationObserver: FakeObserver, ResizeObserver: FakeObserver,
    addEventListener: doc.addEventListener, removeEventListener: doc.removeEventListener,
    setTimeout: globalThis.setTimeout.bind(globalThis), clearTimeout: globalThis.clearTimeout.bind(globalThis),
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
    const fn = activeDomRestore
    activeDomRestore = null
    fn()
  }
})

async function withMinimalDom<T>(fn: (ctx: { container: FakeNode; mount: (el: React.ReactElement) => Promise<void> }) => Promise<T>): Promise<T> {
  const g = globalThis as Record<string, unknown>
  const keys = ["window", "document", "Node", "HTMLElement", "HTMLIFrameElement", "HTMLInputElement", "Element", "SVGElement", "Event", "CustomEvent", "MouseEvent", "KeyboardEvent", "MutationObserver", "ResizeObserver", "getComputedStyle", "IS_REACT_ACT_ENVIRONMENT"]
  const prev = new Map<string, unknown>(keys.map((k) => [k, g[k]]))
  const restore = () => { for (const [k, v] of prev.entries()) g[k] = v }
  activeDomRestore = restore
  const { doc, win } = createMinimalDom()
  Object.assign(g, {
    window: win, document: doc, Node: win.Node, HTMLElement: win.HTMLElement, HTMLIFrameElement: win.HTMLIFrameElement,
    HTMLInputElement: win.HTMLInputElement, Element: win.Element, SVGElement: win.SVGElement, Event: win.Event,
    CustomEvent: win.CustomEvent, MouseEvent: win.MouseEvent, KeyboardEvent: win.KeyboardEvent,
    MutationObserver: win.MutationObserver, ResizeObserver: win.ResizeObserver, getComputedStyle: win.getComputedStyle,
    IS_REACT_ACT_ENVIRONMENT: true,
  })
  const container = doc.createElement("div")
  doc.body.appendChild(container)
  const roots: Array<ReturnType<typeof createRoot>> = []
  try {
    return await fn({
      container,
      mount: async (el) => {
        const root = createRoot(container as unknown as Element)
        roots.push(root)
        await act(async () => { root.render(el) })
      },
    })
  } finally {
    for (const r of roots) await act(async () => { r.unmount() })
    restore()
    activeDomRestore = null
  }
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  const onClick = key ? (rec[key] as Record<string, unknown>).onClick as ((ev: unknown) => void) : undefined
  expect(typeof onClick).toBe("function")
  await act(async () => { onClick?.({ preventDefault() {}, stopPropagation() {}, currentTarget: node, target: node }) })
}

const ARCHIVED_SESSIONS: SessionListItem[] = [
  {
    sessionId: "sess-archived-09",
    summary: "Checkout retry storm investigation",
    archived: true,
    archivedAt: 1735001200000,
    lastTaskId: "task_t09_1",
    linkedTaskIds: ["task_t09_1"],
  },
]

const T09_TASK: HarnessTask = {
  taskId: "task_t09_1",
  title: "Stabilize checkout retry storm",
  goal: "Eliminate duplicate payment retries with jittered backoff",
  plan: "- [x] Add idempotency check\n- [ ] Run 503 soak test in staging",
  status: "IN_REVIEW",
  primarySessionId: "sess-archived-09",
  primarySessionArchived: true,
  primarySessionArchivedAt: 1735001200000,
  linkedSessionIds: ["sess-archived-09"],
  latestSubmissionVersion: "v2",
  metadata: { constraints: ["Keep Java 8 compatibility", "Never change webhook signature"] },
}

const T09_SUBMISSION_V2: HarnessSubmission = {
  submissionId: "sub_v2",
  taskId: "task_t09_1",
  submissionVersion: "v2",
  submitter: { kind: "agent", id: "terra" },
  completionClaim: "Added jittered exponential backoff and verified unit suite",
  verificationNotes: "mvn test RetryPolicyTest: 14 passed",
  deliverables: [
    "reports/local-trace.html",
    "https://center.ai4j.io/artifacts/checkout-retry-v2.html",
    "commit:a1b2c3d4e5",
  ],
  evidenceIds: ["ev_t09_1"],
  residualRisks: ["Staging 503 soak test still pending"],
  createdAtEpochMs: 1735001100000,
}

const T09_OVERVIEW: HarnessOverview = {
  verticals: ["general"],
  stats: {
    totalTasks: 1, activeTasks: 0, inReviewTasks: 1, doneTasks: 0, awaitingRuling: 1,
    openEscalations: 0, facts: 1, decisions: 1, evidence: 1, fleetNodes: 1,
    remoteConnections: 1, blueprints: 0, squadRuns: 0, stateVersion: 4, writerEpoch: 1,
  },
  tasks: [T09_TASK],
  executions: [],
  submissions: [T09_SUBMISSION_V2],
  executionReviews: [],
  consents: [],
  escalations: [],
  facts: [{ factId: "fact_1", taskId: "task_t09_1", statement: "HTTP 503 burst caused synchronized client retries." }],
  decisions: [{ decisionId: "dec_1", taskId: "task_t09_1", question: "Backoff cap", chosenOption: "8s exponential jitter", status: "ACCEPTED" }],
  evidence: [{ evidenceId: "ev_t09_1", taskId: "task_t09_1", kind: "test_report", summary: "RetryPolicyTest 14/14 pass", location: "target/surefire-reports/RetryPolicyTest.txt" }],
  relations: [],
  works: [],
  todos: [],
  agentBlueprints: [],
  squadRuns: [],
  fleetNodes: [],
  remoteNodes: [],
  events: [],
}

describe("W06: Session-Task Recovery (T09), Honest Deliverables (T11) & Overview Craft", () => {
  test("T11 pure logic: classifies LOCAL_ONLY, CENTER_PUBLISHED, REPO_REF honestly and blocks local path spoofing", () => {
    expect(resolveDeliverableAvailabilityScope({ path: "reports/preview.html" })).toBe("LOCAL_ONLY")
    expect(resolveDeliverableAvailabilityScope({ path: "C:\\tmp\\report.pdf", availabilityScope: "CENTER_PUBLISHED" })).toBe("LOCAL_ONLY")
    expect(resolveDeliverableAvailabilityScope({ accessibleLocation: "http://127.0.0.1:4173/api/files/raw?path=a.html", path: "a.html" })).toBe("LOCAL_ONLY")
    expect(resolveDeliverableAvailabilityScope({ accessibleLocation: "https://center.ai4j.io/artifacts/report.html" })).toBe("CENTER_PUBLISHED")
    expect(resolveDeliverableAvailabilityScope({ accessibleLocation: "center://acme/artifacts/art-1" })).toBe("CENTER_PUBLISHED")
    expect(resolveDeliverableAvailabilityScope({ accessibleLocation: "commit:a1b2c3d" })).toBe("REPO_REF")
    expect(resolveDeliverableAvailabilityScope({ accessibleLocation: "https://github.com/acme/ai4j-sdk/pull/42" })).toBe("REPO_REF")

    expect(normalizeSubmissionVersion(1)).toBe("v1")
    expect(normalizeSubmissionVersion("2")).toBe("v2")
    expect(normalizeSubmissionVersion("V3")).toBe("v3")

    const localView = normalizeDeliverableItem({
      id: "d1", title: "Local Trace", path: "reports/local-trace.html", kind: "html",
      availabilityScope: "CENTER_PUBLISHED", submissionVersion: "2", producer: "agent:terra",
      verificationSummary: "bun test pass", uncoveredItems: ["Mobile Safari"], createdAtMs: 1000,
    })
    expect(localView.availabilityScope).toBe("LOCAL_ONLY")
    expect(localView.isLocalOnly).toBe(true)
    expect(localView.isShareableUrl).toBe(false)
    expect(localView.submissionVersion).toBe("v2")
    expect(localView.producer).toBe("agent:terra")
    expect(localView.uncoveredItems).toEqual(["Mobile Safari"])
    expect(buildLocalOnlyExportPatchHint(localView)).toContain('git diff -- "reports/local-trace.html"')

    const subDelivs = deriveSubmissionDeliverables(T09_SUBMISSION_V2)
    expect(subDelivs.map((d) => d.availabilityScope)).toEqual(["LOCAL_ONLY", "CENTER_PUBLISHED", "REPO_REF"])
    expect(subDelivs.every((d) => d.submissionVersion === "v2" && d.producer === "agent:terra")).toBe(true)
  })

  test("T11 UI: LOCAL_ONLY card displays '仅在本机'/'Local only' + upload/push/patch hint and NEVER renders raw local path as remote link; hides absent verification/uncovered boxes", async () => {
    const prevLang = i18n.language
    try {
      const localItem: DeliverableItem = {
        id: "deliv-local-1",
        title: "checkout-trace.html",
        path: "reports/checkout-trace.html",
        kind: "html",
        submissionVersion: "v2",
        availabilityScope: "LOCAL_ONLY",
        producer: "agent:terra",
        accessibleLocation: "reports/checkout-trace.html",
        verificationSummary: "mvn test PASS (14/14)",
        uncoveredItems: ["Staging soak test not executed"],
        createdAtMs: 1735001100000,
      }
      const publishedItem: DeliverableItem = {
        id: "deliv-center-1",
        title: "checkout-report.html",
        kind: "html",
        submissionVersion: "v2",
        availabilityScope: "CENTER_PUBLISHED",
        producer: "agent:terra",
        accessibleLocation: "https://center.ai4j.io/artifacts/checkout-report.html",
        createdAtMs: 1735001100000,
      }
      const repoItem: DeliverableItem = {
        id: "deliv-repo-1",
        title: "commit:a1b2c3d",
        kind: "diff",
        submissionVersion: "v2",
        availabilityScope: "REPO_REF",
        producer: "agent:terra",
        accessibleLocation: "commit:a1b2c3d",
        createdAtMs: 1735001100000,
      }

      await i18n.changeLanguage("zh-CN")
      const localHtmlZh = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ArtifactDeliverableCard deliverable={localItem} resolveRawFileUrl={(p) => `/api/files/raw?path=${p}`} onPreview={() => {}} />
        </I18nextProvider>,
      )
      expect(localHtmlZh).toContain('data-availability-scope="LOCAL_ONLY"')
      expect(localHtmlZh).toContain('data-testid="deliverable-details-disclosure"')
      expect(localHtmlZh).not.toMatch(/<details\b[^>]*\bopen(?:=|\s|>)/)
      expect(localHtmlZh).toContain("仅在本机")
      expect(localHtmlZh).toContain("v2")
      expect(localHtmlZh).toContain("agent:terra")
      expect(localHtmlZh).toContain('data-testid="deliverable-local-only-hint"')
      expect(localHtmlZh).toContain("补传")
      expect(localHtmlZh).toContain("mvn test PASS (14/14)")
      expect(localHtmlZh).toContain("Staging soak test not executed")
      // NEVER render a raw local disk path as a cross-device <a href> link
      expect(localHtmlZh).not.toContain('data-testid="deliverable-remote-link"')
      expect(localHtmlZh).not.toMatch(/<a\b[^>]*href="reports\/checkout-trace\.html"/)

      await i18n.changeLanguage("en")
      const localHtmlEn = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ArtifactDeliverableCard deliverable={localItem} onPreview={() => {}} />
        </I18nextProvider>,
      )
      expect(localHtmlEn).toContain("Local only")
      expect(localHtmlEn).toContain("upload, push to repo, or export a patch")

      // Published item has remote link and NO empty verification/uncovered placeholder boxes
      const centerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ArtifactDeliverableCard deliverable={publishedItem} onPreview={() => {}} />
        </I18nextProvider>,
      )
      expect(centerHtml).toContain('data-availability-scope="CENTER_PUBLISHED"')
      expect(centerHtml).toContain("Center published")
      expect(centerHtml).toContain('data-testid="deliverable-remote-link"')
      expect(centerHtml).toContain('href="https://center.ai4j.io/artifacts/checkout-report.html"')
      expect(centerHtml).not.toContain('data-testid="deliverable-local-only-hint"')
      expect(centerHtml).not.toContain('data-testid="deliverable-verification-summary"')
      expect(centerHtml).not.toContain('data-testid="deliverable-uncovered-items"')

      // Repo ref renders honestly in RightDockDeliverablesTab with multi-deliverable switcher & collapsed details
      const dockHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <RightDockDeliverablesTab
            client={{ resolveRawFileUrl: (p: string) => `/raw/${p}`, previewWorkspaceFile: async () => ({ kind: "text", content: "" }) } as never}
            deliverables={[localItem, publishedItem, repoItem]}
            selectedDeliverable={repoItem}
            previewFile={null}
            onSelectDeliverable={() => {}}
            onOpenFile={() => {}}
            onOpenInLivePreview={() => {}}
          />
        </I18nextProvider>,
      )
      expect(dockHtml).toContain('data-testid="right-dock-deliverable-switcher"')
      expect(dockHtml).toContain("[scrollbar-width:none]")
      expect(dockHtml).toContain("[&amp;::-webkit-scrollbar]:hidden")
      expect(dockHtml).toContain('data-testid="right-dock-deliverable-header"')
      expect(dockHtml).toContain('data-testid="right-dock-deliverable-details"')
      expect(dockHtml).not.toMatch(/<details\b[^>]*\bopen(?:=|\s|>)/)
      expect(dockHtml).toContain('data-availability-scope="REPO_REF"')
      expect(dockHtml).toContain("Repo ref")
      expect(dockHtml).toContain("commit:a1b2c3d")
      expect(dockHtml).toContain("v2")
      expect(dockHtml).toContain('data-testid="deliverable-producer"')

      // Single deliverable hides redundant switcher strip, keeps compact header + collapsed details with all metadata testids intact
      await i18n.changeLanguage("zh-CN")
      const singleLocalDockHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <RightDockDeliverablesTab
            client={{ resolveRawFileUrl: (p: string) => `/raw/${p}`, previewWorkspaceFile: async () => ({ kind: "text", content: "" }) } as never}
            deliverables={[{ ...localItem, sizeBytes: 18432 }]}
            selectedDeliverable={{ ...localItem, sizeBytes: 18432 }}
            previewFile={null}
            onSelectDeliverable={() => {}}
            onOpenFile={() => {}}
            onOpenInLivePreview={() => {}}
          />
        </I18nextProvider>,
      )
      expect(singleLocalDockHtml).not.toContain('data-testid="right-dock-deliverable-switcher"')
      expect(singleLocalDockHtml).toContain('data-testid="right-dock-deliverable-header"')
      expect(singleLocalDockHtml).toContain('data-testid="deliverable-copy-btn"')
      expect(singleLocalDockHtml).toContain('data-testid="right-dock-deliverable-details"')
      expect(singleLocalDockHtml).not.toMatch(/<details\b[^>]*\bopen(?:=|\s|>)/)
      expect(singleLocalDockHtml).toContain("已验证 · 1 项待确认")
      expect(singleLocalDockHtml).toContain("18.0 KB")
      expect(singleLocalDockHtml).toContain("仅在本机")
      expect(singleLocalDockHtml).toContain('data-testid="deliverable-producer"')
      expect(singleLocalDockHtml).toContain('data-testid="deliverable-local-only-hint"')
      expect(singleLocalDockHtml).toContain('data-testid="deliverable-verification-summary"')
      expect(singleLocalDockHtml).toContain('data-testid="deliverable-uncovered-items"')

      // Center-published deliverable exposes compact remote link in header and full remote link inside collapsed details
      const publishedDockHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <RightDockDeliverablesTab
            client={{ resolveRawFileUrl: (p: string) => `/raw/${p}`, previewWorkspaceFile: async () => ({ kind: "text", content: "" }) } as never}
            deliverables={[publishedItem]}
            selectedDeliverable={publishedItem}
            previewFile={null}
            onSelectDeliverable={() => {}}
            onOpenFile={() => {}}
            onOpenInLivePreview={() => {}}
          />
        </I18nextProvider>,
      )
      expect(publishedDockHtml).not.toContain('data-testid="right-dock-deliverable-switcher"')
      expect(publishedDockHtml).toContain('data-testid="deliverable-header-remote-link"')
      expect(publishedDockHtml).toContain('data-testid="deliverable-remote-link"')
      expect(publishedDockHtml).toContain("已发布")
      expect(publishedDockHtml).toContain("来源与详情")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Overview: hides empty groups completely, renders honest real counts, has zero <Sparkles>, and surfaces archived-session task recovery", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const emptyProps: SessionOverviewCardProps = {
        modifiedFiles: [], deliverables: [], agents: null,
        jobs: { jobs: [], runningCount: 0, totalCount: 0 },
        harnessOverview: null, sessions: [], pendingItems: [], syncConflicts: [],
        turns: [], availableSkills: [], citationsByTurn: {}, datasets: [],
        onOpenTarget: () => {}, onOpenFile: () => {}, onOpenControlPlane: () => {},
      }
      const emptyHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SessionOverviewCard {...emptyProps} />
        </I18nextProvider>,
      )
      expect(emptyHtml).not.toContain('data-testid="overview-section-workers"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-jobs"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-deliverables"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-files"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-tasks"')
      expect(emptyHtml).not.toContain('data-testid="overview-section-skills-knowledge"')

      const populatedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SessionOverviewCard
            {...emptyProps}
            harnessOverview={{
              ...T09_OVERVIEW,
              runtimes: [{ id: "rt-codex", name: "Codex CLI", runtimeType: "acp", health: "ready", model: "gpt-5.3-codex" }],
            }}
            agents={{
              subagentTotal: 1,
              subagentRunning: 0,
              teamTotal: 0,
              teamRunning: 0,
              workerTotal: 1,
              workerRunning: 1,
              activities: [
                { id: "w-codex", category: "worker", label: "SKU Cache Refactor", runtimeType: "acp", runtimeInstanceId: "rt-codex", taskId: "task_t09_1", status: "running" },
                { id: "sub-sdk", category: "subagent", label: "Local Helper", runtimeType: "ai4j-sdk", status: "completed" },
              ],
            }}
            sessions={ARCHIVED_SESSIONS}
            deliverables={[{
              id: "d-ov-1", title: "local-trace.html", path: "reports/local-trace.html",
              kind: "html", submissionVersion: "v2", availabilityScope: "LOCAL_ONLY", createdAtMs: 1000,
            }]}
            usedSkills={[{ name: "review", count: 2 }]}
          />
        </I18nextProvider>,
      )
      expect(populatedHtml).toContain('data-testid="overview-section-workers"')
      expect(populatedHtml).toContain('data-testid="overview-entity-kind-w-codex"')
      expect(populatedHtml).toContain("text-[#10A37F]")
      expect(populatedHtml).toContain("ai4j-mark-lav-outer")
      expect(populatedHtml).not.toContain(">Worker / Worktree<")
      expect(populatedHtml).toContain('data-testid="overview-section-tasks"')
      expect(populatedHtml).toContain('data-testid="overview-task-archived-task_t09_1"')
      expect(populatedHtml).toContain("原会话已归档")
      expect(populatedHtml).toContain('data-testid="overview-section-deliverables"')
      expect(populatedHtml).toContain("仅在本机")
      expect(populatedHtml).toContain("v2")
      expect(populatedHtml).toContain('data-testid="overview-section-skills-knowledge"')
      expect(populatedHtml).toContain("/review")
      expect(populatedHtml).not.toContain("lucide-sparkles")
      expect(populatedHtml).not.toMatch(/\b\d{1,3}%/)
      expect(populatedHtml).not.toMatch(/\bETA\b/i)
      for (const term of FORBIDDEN_JARGON) expect(populatedHtml).not.toContain(term)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("T09 Cross-Session Recovery UI: archived session preserves task, new session displays results, constraints, evidence, deliverables & unfinished items and resumes in 1 click", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      // 1. Archive/delete copy guarantees non-cascading preservation
      expect(i18n.t("appWave3.sessionArchived")).toContain("保留")
      expect(i18n.t("appWave3.sessionDeleted")).toContain("保留")
      expect(i18n.t("sidebar.deleteSessionDesc")).toContain("不会关闭或删除")
      for (const term of FORBIDDEN_JARGON) {
        expect(i18n.t("appWave3.sessionArchived")).not.toContain(term)
        expect(i18n.t("sidebar.deleteSessionDesc")).not.toContain(term)
      }

      // 2. Pure recovery derivation + resume prompt
      const resumables = deriveResumableTasks(T09_OVERVIEW, ARCHIVED_SESSIONS, "sess-new-10")
      expect(resumables.length).toBe(1)
      const rec = deriveTaskRecoveryContext(T09_TASK, T09_OVERVIEW, ARCHIVED_SESSIONS)
      expect(rec.originSessionArchived).toBe(true)
      expect(rec.results).toContain("Added jittered exponential backoff and verified unit suite")
      expect(rec.results).toContain("HTTP 503 burst caused synchronized client retries.")
      expect(rec.constraints).toContain("Keep Java 8 compatibility")
      expect(rec.constraints.some((c) => c.includes("8s exponential jitter"))).toBe(true)
      expect(rec.evidence.length).toBe(1)
      expect(rec.deliverables.map((d) => d.availabilityScope)).toEqual(["LOCAL_ONLY", "CENTER_PUBLISHED", "REPO_REF"])
      expect(rec.unfinishedItems).toContain("Staging 503 soak test still pending")
      expect(rec.unfinishedItems).toContain("Run 503 soak test in staging")
      const prompt = buildTaskResumePrompt(rec)
      expect(prompt).toContain("task_t09_1")
      expect(prompt).toContain("Keep Java 8 compatibility")
      expect(prompt).toContain("Staging 503 soak test still pending")

      // 3. Brand-new session EmptyLandingHero surfaces 1-click resume pill and passes exact taskId on click
      const openedTaskIds: Array<string | undefined> = []
      const multiTaskOverview: HarnessOverview = {
        ...T09_OVERVIEW,
        tasks: [
          {
            taskId: "task_other_old",
            title: "Older unrelated task",
            status: "OPEN",
            priority: "P2",
            updatedAt: "2026-06-09T09:00:00Z",
          },
          T09_TASK,
        ],
      }
      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <EmptyLandingHero
              harnessOverview={multiTaskOverview}
              workspaceName="ai4j-sdk"
              activeWorkspacePath="/ws/ai4j-sdk"
              activeWorkspaceBranch="main"
              gitChangedFilesCount={0}
              canRedo={false}
              redoing={false}
              busy={false}
              isMac={false}
              composerCard={<div />}
              onOpenHarnessBrief={(tid) => { openedTaskIds.push(tid) }}
              onOpenRightWorkspaceFiles={() => {}}
              onRedo={() => {}}
              onSelectStarterPrompt={() => {}}
            />
          </I18nextProvider>,
        )
        const pill = container.querySelector('[data-testid="landing-resume-task-pill"]')
        expect(pill).not.toBeNull()
        expect(pill?.textContent).toContain("Stabilize checkout retry storm")
        await clickNode(pill)
      })
      expect(openedTaskIds).toEqual(["task_t09_1"])
      const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
      expect(appSrc).toContain("iceberg.setSelectedDrawerTaskId(tid)")
      expect(i18n.t("iceberg.recoveryCrossSessionBanner")).toContain("项目任务")
      expect(i18n.t("iceberg.recoveryCrossSessionBanner")).not.toContain("受治理任务")

      // 4. TaskInspectDrawerPane shows all preserved recovery sections and fires onResumeTaskInSession on click
      const resumedPayloads: Array<{ taskId: string; prompt: string }> = []
      const stubClient = {
        resolveRawFileUrl: (p: string) => `/api/files/raw?path=${p}`,
        getHarnessTaskDocs: async () => ({ taskId: "task_t09_1", docs: [] }),
        explainEntity: async () => ({ explanation: { blocked: false, summary: "Clear" } }),
      } as never

      await withMinimalDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TaskInspectDrawerPane
              client={stubClient}
              overview={T09_OVERVIEW}
              selectedTaskId="task_t09_1"
              activeWorkspacePath="/ws/ai4j-sdk"
              activeSessionId="sess-new-10"
              sessions={ARCHIVED_SESSIONS}
              onSelectTaskId={() => {}}
              onRefresh={() => {}}
              onResumeTaskInSession={(task, p) => { resumedPayloads.push({ taskId: task.taskId, prompt: p }) }}
            />
          </I18nextProvider>,
        )
        const text = container.textContent
        expect(container.querySelector('[data-testid="task-cross-session-recovery"]')).not.toBeNull()
        expect(container.querySelector('[data-testid="task-recovery-results"]')?.textContent).toContain("HTTP 503 burst")
        expect(container.querySelector('[data-testid="task-recovery-constraints"]')?.textContent).toContain("Keep Java 8 compatibility")
        expect(container.querySelector('[data-testid="task-recovery-deliverables"]')?.textContent).toContain("仅在本机")
        expect(container.querySelector('[data-testid="task-recovery-deliverables"]')?.textContent).toContain("中心已发布")
        expect(container.querySelector('[data-testid="task-recovery-deliverables"]')?.textContent).toContain("仓库引用")
        expect(container.querySelector('[data-testid="task-recovery-unfinished"]')?.textContent).toContain("Staging 503 soak test still pending")
        expect(text).toContain("在当前会话续接")

        await clickNode(container.querySelector('[data-testid="task-resume-in-session-btn"]'))
      })

      expect(resumedPayloads.length).toBe(1)
      expect(resumedPayloads[0].taskId).toBe("task_t09_1")
      expect(resumedPayloads[0].prompt).toContain("Stabilize checkout retry storm")
      expect(resumedPayloads[0].prompt).toContain("Keep Java 8 compatibility")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Unslop & Architecture guardrails: zero Sparkles, zero zinc-*/#hex, zero hardcoded Chinese, pure lib layering", () => {
    const pureLibs = ["lib/deliverableHonesty.ts", "lib/sessionTaskRecovery.ts"]
    for (const rel of pureLibs) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      expect(src, `${rel} must not import components`).not.toMatch(/from\s+["']@\/components\//)
      expect(src, `${rel} must not import App`).not.toMatch(/from\s+["']@\/App["']/)
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese`).toBe(false)
    }

    const uiFiles = [
      "components/workbench/SessionOverviewCard.tsx",
      "components/ai/DeliverableCard.tsx",
      "components/dock/RightDockDeliverablesTab.tsx",
      "components/iceberg/TaskInspectDrawerPane.tsx",
    ]
    for (const rel of uiFiles) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      expect(src, `${rel} must not contain Sparkles`).not.toContain("Sparkles")
      expect(src, `${rel} must not contain transition-all`).not.toContain("transition-all")
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese`).toBe(false)
      expect(/\b(bg|text|border)-zinc-\d{2,3}\b/.test(src), `${rel} must use Graphite --ai4j-* tokens`).toBe(false)
      expect(/#[0-9a-fA-F]{6}\b/.test(src), `${rel} must not contain raw #hex`).toBe(false)
    }

    const deliverableCardSrc = readFileSync(resolve(SRC_ROOT, "components/ai/DeliverableCard.tsx"), "utf8")
    expect(deliverableCardSrc).toContain('data-testid="deliverable-local-only-hint"')
    expect(deliverableCardSrc).toMatch(/data-testid="deliverable-local-only-hint"\s+className="flex flex-col gap-2/)

    const tokensCss = readFileSync(resolve(SRC_ROOT, "styles/tokens.css"), "utf8")
    expect(tokensCss).toContain("--radix-green-11: #1c744d;")
    expect(tokensCss).toContain("--radix-amber-11: #985700;")
  })
})
