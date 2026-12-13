import { afterEach, beforeEach, describe, expect, mock, test } from "bun:test"
import React, { act, useState } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

// Radix @radix-ui/react-use-layout-effect binds `globalThis?.document ? useLayoutEffect : () => {}`
// at import time before the test DOM exists. Map it to React.useEffect so SSR stays a no-op while
// mounted Dialog portals initialize cleanly inside `act()`.
mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import { HttpStatusError, type HttpTransport } from "../src/api/http"
import {
  createNativeHaClient,
  type AuditVerificationResult,
  type ContinuationPacketRecord,
  type DeliveryCertificateRecord,
} from "../src/api/nativeHaClient"
import {
  canAcceptPeerHandoff,
  canForceTakeoverPeer,
  PeerHandoffAndDossierSection,
} from "../src/components/workbench/PeerHandoffAndDossierSection"
import i18n from "../src/i18n"
import { DeliverablePackPane } from "../src/panes/DeliverablePackPane"
import type { DeliverableItem } from "../src/types"

type Listener = (ev: unknown) => void
const NOOP = () => {}

function matchSelector(n: MockNode, selector: string): boolean {
  if (n.nodeType !== 1) return false
  if (selector.includes(",")) return selector.split(",").some((part) => matchSelector(n, part))
  const s = selector.trim()
  const av = /^\[([a-zA-Z0-9_-]+)(?:="([^"]+)")?\]$/.exec(s)
  return av
    ? av[2] !== undefined
      ? n.getAttribute(av[1]) === av[2]
      : n.attrs.has(av[1])
    : n.tagName?.toLowerCase() === s.toLowerCase()
}

class MockNode {
  tagName?: string; parentNode: MockNode | null = null; childNodes: MockNode[] = []
  attrs = new Map<string, string>(); listeners = new Map<string, Set<Listener>>(); classes = new Set<string>()
  style: Record<string, unknown> = { setProperty: NOOP, removeProperty: NOOP, getPropertyValue: () => "" }
  dataset: Record<string, string> = {}; className = ""; nodeValue?: string; value?: string; checked?: boolean; tabIndex?: number
  classList = {
    add: (...cls: string[]) => cls.forEach((c) => this.classes.add(c)),
    remove: (...cls: string[]) => cls.forEach((c) => this.classes.delete(c)),
    contains: (c: string) => this.classes.has(c),
    toggle: (c: string) => (this.classes.has(c) ? (this.classes.delete(c), false) : (this.classes.add(c), true)),
  }
  constructor(public nodeType: number, public nodeName: string, public ownerDocument: Record<string, unknown>, public namespaceURI?: string) {
    if (nodeType === 1) this.tagName = nodeName
  }
  get parentElement() { return this.parentNode?.nodeType === 1 ? this.parentNode : null }
  get children() { return this.childNodes.filter((c) => c.nodeType === 1) }
  get firstChild() { return this.childNodes[0] ?? null }
  get lastChild() { return this.childNodes[this.childNodes.length - 1] ?? null }
  get firstElementChild() { return this.children[0] ?? null }
  get lastElementChild() { return this.children[this.children.length - 1] ?? null }
  get nextSibling() { return this.parentNode ? (this.parentNode.childNodes[this.parentNode.childNodes.indexOf(this) + 1] ?? null) : null }
  get previousSibling() { return this.parentNode ? (this.parentNode.childNodes[this.parentNode.childNodes.indexOf(this) - 1] ?? null) : null }
  get disabled() { return this.attrs.has("disabled") }
  set disabled(v: boolean) { v ? this.attrs.set("disabled", "") : this.attrs.delete("disabled") }
  get textContent(): string { return this.nodeType === 3 ? (this.nodeValue ?? "") : this.childNodes.map((c) => c.textContent).join("") }
  set textContent(v: string) {
    if (this.nodeType === 3) { this.nodeValue = String(v ?? ""); return }
    this.childNodes.forEach((c) => { c.parentNode = null })
    this.childNodes = []
    if (v) this.appendChild((this.ownerDocument.createTextNode as (t: string) => MockNode)(String(v)))
  }
  appendChild(child: MockNode) { return this.insertBefore(child, null) }
  insertBefore(child: MockNode, ref: MockNode | null) {
    child.parentNode?.removeChild(child)
    const idx = ref ? this.childNodes.indexOf(ref) : -1
    child.parentNode = this
    if (idx < 0) this.childNodes.push(child)
    else this.childNodes.splice(idx, 0, child)
    return child
  }
  insertAdjacentElement(pos: string, child: MockNode) {
    if (pos === "afterbegin") return this.insertBefore(child, this.firstChild)
    if (pos === "beforeend") return this.appendChild(child)
    if (pos === "beforebegin" && this.parentNode) return this.parentNode.insertBefore(child, this)
    if (pos === "afterend" && this.parentNode) return this.parentNode.insertBefore(child, this.nextSibling)
    return child
  }
  removeChild(child: MockNode) {
    const idx = this.childNodes.indexOf(child)
    if (idx >= 0) this.childNodes.splice(idx, 1)[0].parentNode = null
    return child
  }
  remove() { this.parentNode?.removeChild(this) }
  contains(other: MockNode | null) { for (let cur = other; cur; cur = cur.parentNode) if (cur === this) return true; return false }
  setAttribute(name: string, val: string) { this.attrs.set(name, String(val)); if (name === "value") this.value = String(val); if (name === "class") this.className = String(val) }
  setAttributeNS(_ns: string | null, name: string, val: string) { this.attrs.set(name, String(val)) }
  getAttribute(name: string) { return this.attrs.get(name) ?? null }
  removeAttribute(name: string) { this.attrs.delete(name) }
  hasAttribute(name: string) { return this.attrs.has(name) }
  addEventListener(type: string, fn: Listener) { (this.listeners.get(type) ?? this.listeners.set(type, new Set()).get(type)!).add(fn) }
  removeEventListener(type: string, fn: Listener) { this.listeners.get(type)?.delete(fn) }
  dispatchEvent(ev: Record<string, unknown>) {
    ev.target = ev.target ?? this; ev.currentTarget = this
    ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
    ev.stopPropagation = ev.stopPropagation ?? (() => { ev.cancelBubble = true })
    for (const cb of [...(this.listeners.get(String(ev.type)) ?? [])]) cb(ev)
    return !ev.defaultPrevented
  }
  focus() { this.ownerDocument.activeElement = this }
  blur() { if (this.ownerDocument.activeElement === this) this.ownerDocument.activeElement = null }
  matches(sel: string) { return matchSelector(this, sel) }
  closest(sel: string) { for (let cur: MockNode | null = this; cur; cur = cur.parentNode) if (cur.matches(sel)) return cur; return null }
  getBoundingClientRect() { return { top: 0, left: 0, bottom: 24, right: 120, width: 120, height: 24 } }
  querySelectorAll(selector: string): MockNode[] { return (matchSelector(this, selector) ? [this] : []).concat(...this.childNodes.map((c) => c.querySelectorAll(selector))) }
  querySelector(selector: string) { return this.querySelectorAll(selector)[0] ?? null }
}

let restoreDom: (() => void) | null = null
let prevLang = "zh-CN"
beforeEach(() => { prevLang = i18n.language || "zh-CN" })
afterEach(async () => { restoreDom?.(); restoreDom = null; await i18n.changeLanguage(prevLang) })

function getReactProps(node: MockNode | null): Record<string, unknown> {
  if (!node) return {}
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  return key && rec[key] && typeof rec[key] === "object" ? (rec[key] as Record<string, unknown>) : {}
}

async function clickNode(node: MockNode | null) {
  expect(node).not.toBeNull()
  const onClick = getReactProps(node).onClick as ((ev: unknown) => void | Promise<void>) | undefined
  expect(typeof onClick).toBe("function")
  await act(async () => { await onClick?.({ preventDefault: NOOP, stopPropagation: NOOP, currentTarget: node, target: node }) })
}

async function changeInput(node: MockNode | null, next: { value?: string; checked?: boolean }) {
  expect(node).not.toBeNull()
  const onChange = getReactProps(node).onChange as ((ev: unknown) => void) | undefined
  expect(typeof onChange).toBe("function")
  if (next.value !== undefined) node!.value = next.value
  if (next.checked !== undefined) node!.checked = next.checked
  await act(async () => {
    onChange?.({
      preventDefault: NOOP, stopPropagation: NOOP, currentTarget: node,
      target: { value: next.value ?? node!.value ?? "", checked: next.checked ?? Boolean(node!.checked) },
    })
  })
}

async function withDom<T>(fn: (ctx: { html: MockNode; mount: (el: React.ReactElement) => Promise<void> }) => Promise<T>): Promise<T> {
  const docListeners = new Map<string, Set<Listener>>()
  const doc: Record<string, unknown> = {
    nodeType: 9, nodeName: "#document", defaultView: null, activeElement: null,
    createElement: (tag: string) => new MockNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml"),
    createElementNS: (ns: string, tag: string) => new MockNode(1, tag.toUpperCase(), doc, ns),
    createTextNode: (text: string) => Object.assign(new MockNode(3, "#text", doc), { nodeValue: String(text ?? "") }),
    createComment: (text: string) => Object.assign(new MockNode(8, "#comment", doc), { nodeValue: String(text ?? "") }),
    createTreeWalker: () => ({ nextNode: () => null, currentNode: null }),
    addEventListener: (t: string, cb: Listener) => (docListeners.get(t) ?? docListeners.set(t, new Set()).get(t)!).add(cb),
    removeEventListener: (t: string, cb: Listener) => docListeners.get(t)?.delete(cb),
    dispatchEvent: (ev: Record<string, unknown>) => { for (const cb of [...(docListeners.get(String(ev.type)) ?? [])]) cb(ev); return true },
  }
  const html = new MockNode(1, "HTML", doc, "http://www.w3.org/1999/xhtml")
  const head = html.appendChild(new MockNode(1, "HEAD", doc, "http://www.w3.org/1999/xhtml"))
  const body = html.appendChild(new MockNode(1, "BODY", doc, "http://www.w3.org/1999/xhtml"))
  Object.assign(doc, {
    documentElement: html, head, body,
    querySelector: (s: string) => html.querySelector(s),
    querySelectorAll: (s: string) => html.querySelectorAll(s),
    getElementById: (id: string) => html.querySelector(`[id="${id}"]`),
    contains: (o: MockNode | null) => html.contains(o),
  })
  class FakeEvent { constructor(public type: string) {} }
  class FakeObserver { observe = NOOP; unobserve = NOOP; disconnect = NOOP }
  const StubCtor = function () {}
  const win: Record<string, unknown> = {
    document: doc, navigator: { userAgent: "bun-test", platform: "Win32" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    NodeFilter: { SHOW_ELEMENT: 1, FILTER_ACCEPT: 1, FILTER_SKIP: 3 },
    HTMLElement: StubCtor, HTMLIFrameElement: StubCtor, HTMLInputElement: StubCtor, Element: StubCtor, SVGElement: StubCtor,
    Event: FakeEvent, CustomEvent: FakeEvent, MouseEvent: FakeEvent, KeyboardEvent: FakeEvent, PointerEvent: FakeEvent, FocusEvent: FakeEvent,
    MutationObserver: FakeObserver, ResizeObserver: FakeObserver,
    addEventListener: doc.addEventListener, removeEventListener: doc.removeEventListener,
    setTimeout: globalThis.setTimeout.bind(globalThis), clearTimeout: globalThis.clearTimeout.bind(globalThis),
    requestAnimationFrame: (cb: (t: number) => void) => globalThis.setTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => globalThis.clearTimeout(id),
    getComputedStyle: () => ({ getPropertyValue: () => "" }),
    matchMedia: () => ({ matches: false, addEventListener: NOOP, removeEventListener: NOOP }),
  }
  win.window = win; doc.defaultView = win
  const g = globalThis as Record<string, unknown>
  const patchKeys = ["navigator", "Node", "NodeFilter", "HTMLElement", "HTMLIFrameElement", "HTMLInputElement", "Element", "SVGElement", "Event", "CustomEvent", "MouseEvent", "KeyboardEvent", "PointerEvent", "FocusEvent", "MutationObserver", "ResizeObserver", "getComputedStyle", "requestAnimationFrame", "cancelAnimationFrame"]
  const patch: Record<string, unknown> = { window: win, document: doc, IS_REACT_ACT_ENVIRONMENT: true, ...Object.fromEntries(patchKeys.map((k) => [k, win[k]])) }
  const prev = new Map<string, unknown>(Object.keys(patch).map((k) => [k, g[k]]))
  const restore = () => prev.forEach((v, k) => (v === undefined ? delete g[k] : (g[k] = v)))
  restoreDom = restore
  Object.assign(g, patch)
  const container = body.appendChild(new MockNode(1, "DIV", doc, "http://www.w3.org/1999/xhtml"))
  const roots: Array<ReturnType<typeof createRoot>> = []
  try {
    return await fn({
      html,
      mount: async (el) => {
        const root = createRoot(container as unknown as Element)
        roots.push(root)
        await act(async () => { root.render(el) })
      },
    })
  } finally {
    for (const r of roots) { try { await act(async () => { r.unmount() }) } catch { /* best-effort */ } }
    if (restoreDom === restore) restoreDom = null
    restore()
  }
}

interface RecordedCall {
  method: string
  path: string
  body?: unknown
}

function createMockTransport(
  handler: (method: string, path: string, body?: unknown) => unknown | Promise<unknown>,
): { transport: HttpTransport; calls: RecordedCall[] } {
  const calls: RecordedCall[] = []
  const transport: HttpTransport = {
    async request<T>(method: string, path: string, body?: unknown): Promise<T> {
      calls.push({ method, path, body })
      return (await handler(method, path, body)) as T
    },
  }
  return { transport, calls }
}

describe("Wave 3-B HA Closeout-Reviewer Blocking Fixes (F-01 & F-02)", () => {
  test("F-01a: Accept handoff renders ONLY for HANDOFF_PENDING (case-insensitive), never CHECKPOINTED, while Force Takeover remains available for non-terminal packets", async () => {
    await i18n.changeLanguage("en")
    expect(canAcceptPeerHandoff({ status: "HANDOFF_PENDING" })).toBe(true)
    expect(canAcceptPeerHandoff({ status: "handoff_pending" })).toBe(true)
    expect(canAcceptPeerHandoff({ status: "CHECKPOINTED" })).toBe(false)
    expect(canAcceptPeerHandoff({ status: "ACCEPTED" })).toBe(false)
    expect(canAcceptPeerHandoff({ status: "TAKEN_OVER" })).toBe(false)
    expect(canForceTakeoverPeer({ status: "CHECKPOINTED" })).toBe(true)
    expect(canForceTakeoverPeer({ status: "HANDOFF_PENDING" })).toBe(true)
    expect(canForceTakeoverPeer({ status: "ACCEPTED" })).toBe(true)
    expect(canForceTakeoverPeer({ status: "SUPERSEDED" })).toBe(false)
    expect(canForceTakeoverPeer({ status: "REVOKED" })).toBe(false)

    const packets: ContinuationPacketRecord[] = [
      { packetId: "cpkt_ckpt", executionId: "ex_1", stewardshipEpoch: 1, status: "CHECKPOINTED", summary: "Checkpoint only" },
      { packetId: "cpkt_pend", executionId: "ex_2", stewardshipEpoch: 2, status: "HANDOFF_PENDING", summary: "Awaiting peer" },
      { packetId: "cpkt_lower", executionId: "ex_3", stewardshipEpoch: 3, status: "handoff_pending", summary: "Lowercase status" },
      { packetId: "cpkt_acc", executionId: "ex_4", stewardshipEpoch: 4, status: "ACCEPTED", summary: "Accepted by peer" },
      { packetId: "cpkt_sup", executionId: "ex_5", stewardshipEpoch: 5, status: "SUPERSEDED", summary: "Old packet" },
    ]
    const markup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PeerHandoffAndDossierSection initialPackets={packets} initialDossierSlots={[]} />
      </I18nextProvider>,
    )

    // CHECKPOINTED: NO Accept handoff button, YES Force Takeover button
    expect(markup).toContain('data-testid="peer-handoff-card-cpkt_ckpt"')
    expect(markup).not.toContain('data-testid="peer-accept-cpkt_ckpt"')
    expect(markup).toContain('data-testid="peer-takeover-cpkt_ckpt"')

    // HANDOFF_PENDING (both upper and lower case): YES Accept handoff AND Force Takeover
    expect(markup).toContain('data-testid="peer-accept-cpkt_pend"')
    expect(markup).toContain('data-testid="peer-takeover-cpkt_pend"')
    expect(markup).toContain('data-testid="peer-accept-cpkt_lower"')
    expect(markup).toContain('data-testid="peer-takeover-cpkt_lower"')

    // ACCEPTED: NO Accept handoff, YES Force Takeover
    expect(markup).toContain('data-testid="peer-handoff-card-cpkt_acc"')
    expect(markup).not.toContain('data-testid="peer-accept-cpkt_acc"')
    expect(markup).toContain('data-testid="peer-takeover-cpkt_acc"')

    // SUPERSEDED filtered out
    expect(markup).not.toContain('data-testid="peer-handoff-card-cpkt_sup"')
  })

  test("F-01b: handleConfirmTakeover omits packetId so PeerContinuationService generates a fresh takeover packet ID without 409 VERSION_CONFLICT", async () => {
    await i18n.changeLanguage("en")
    const { transport, calls } = createMockTransport((method, path, body) => {
      if (method === "POST" && path === "/harness/peer/takeover") {
        const req = (body ?? {}) as Record<string, unknown>
        if ("packetId" in req && req.packetId !== undefined) {
          throw new HttpStatusError(409, "VERSION_CONFLICT: duplicate packetId")
        }
        return {
          packet: {
            packetId: "cpkt_takeover_fresh",
            executionId: req.executionId,
            stewardshipEpoch: Number(req.expectedStewardshipEpoch ?? 0) + 1,
            status: "TAKEN_OVER",
            summary: "Force takeover confirmed",
          },
        }
      }
      throw new HttpStatusError(404, `Unhandled ${method} ${path}`)
    })
    const haClient = createNativeHaClient(transport)
    const checkpointPacket: ContinuationPacketRecord = {
      packetId: "cpkt_existing_1",
      executionId: "ex_9",
      stewardshipEpoch: 4,
      status: "CHECKPOINTED",
      summary: "Worker stalled after checkpoint",
    }

    await withDom(async ({ html, mount }) => {
      await mount(
        <I18nextProvider i18n={i18n}>
          <PeerHandoffAndDossierSection haClient={haClient} initialPackets={[checkpointPacket]} initialDossierSlots={[]} />
        </I18nextProvider>,
      )

      // CHECKPOINTED packet must not render Accept handoff, only Force Takeover
      expect(html.querySelector('[data-testid="peer-accept-cpkt_existing_1"]')).toBeNull()
      const takeoverBtn = html.querySelector('[data-testid="peer-takeover-cpkt_existing_1"]')
      expect(takeoverBtn).not.toBeNull()

      await clickNode(takeoverBtn)
      const reasonInput = html.querySelector('[data-testid="peer-takeover-reason-input"]')
      const confirmCheckbox = html.querySelector('[data-testid="peer-takeover-confirm-checkbox"]')
      const confirmBtn = html.querySelector('[data-testid="peer-takeover-confirm-btn"]')
      expect(reasonInput).not.toBeNull()
      expect(confirmCheckbox).not.toBeNull()
      expect(confirmBtn).not.toBeNull()

      await changeInput(reasonInput, { value: "Peer node lost power" })
      await changeInput(confirmCheckbox, { checked: true })
      await clickNode(confirmBtn)

      const takeoverCall = calls.find((c) => c.method === "POST" && c.path === "/harness/peer/takeover")
      expect(takeoverCall).toBeDefined()
      const payload = takeoverCall!.body as Record<string, unknown>
      expect("packetId" in payload).toBe(false)
      expect(payload.packetId).toBeUndefined()
      expect(payload).toEqual({
        executionId: "ex_9",
        expectedStewardshipEpoch: 4,
        humanConfirmed: true,
        reason: "Peer node lost power",
      })
      expect(html.querySelector('[data-testid="peer-handoff-card-cpkt_takeover_fresh"]')).not.toBeNull()
      expect(html.querySelector('[data-testid="peer-takeover-error"]')).toBeNull()
    })
  })

  test("F-02a: switching from Deliverable A (task t1, verified cert) to Deliverable B (task t2, no cert) leaks zero certificate, badge, or offline HTML proof", async () => {
    await i18n.changeLanguage("en")
    const deliverableA: DeliverableItem = {
      id: "del_a",
      taskId: "t1",
      title: "Task 1 Release Report",
      kind: "report",
      content: "Release report body for t1",
      createdAtMs: 1_000,
    }
    const deliverableB: DeliverableItem = {
      id: "del_b",
      taskId: "t2",
      title: "Task 2 Uncertified Draft",
      kind: "document",
      content: "Draft body for t2",
      createdAtMs: 2_000,
    }
    const certT1: DeliveryCertificateRecord = {
      certificateId: "cert_t1_unique",
      taskId: "t1",
      taskTitle: "Task 1 Completed",
      allGatesPassed: true,
      auditRootHash: "1111aaaa2222bbbb3333cccc4444dddd",
      completionDigest: "eeee5555ffff6666aaaa7777bbbb8888",
      issuedBy: "human:owner",
    }
    const verifiedT1: AuditVerificationResult = {
      valid: true,
      verifiedSliceCount: 1,
      verifiedEntryCount: 9,
      certificateVerified: true,
      latestRootHash: certT1.auditRootHash,
      failures: [],
    }
    const { transport } = createMockTransport((method, path) => {
      if (method === "GET" && path.startsWith("/harness/audit/certificates")) return { certificates: [certT1], count: 1 }
      if (method === "POST" && path === "/harness/audit/verify") return { verification: verifiedT1 }
      throw new HttpStatusError(404, `Unhandled ${method} ${path}`)
    })
    const haClient = createNativeHaClient(transport)
    const exports: Array<{ html: string; fileName: string }> = []

    function HarnessWrapper() {
      const [selected, setSelected] = useState<DeliverableItem | null>(deliverableA)
      return (
        <I18nextProvider i18n={i18n}>
          <DeliverablePackPane
            haClient={haClient}
            workspaceName="orders"
            deliverables={[deliverableA, deliverableB]}
            selectedDeliverable={selected}
            tasks={[
              { taskId: "t1", title: "Task 1 Completed", status: "DONE", deliverableItems: [deliverableA] },
              { taskId: "t2", title: "Task 2 Active", status: "ACTIVE", deliverableItems: [deliverableB] },
            ]}
            onSelectDeliverable={setSelected}
            onExportHtml={(exportedHtml, fileName) => exports.push({ html: exportedHtml, fileName })}
          />
        </I18nextProvider>
      )
    }

    await withDom(async ({ html, mount }) => {
      await mount(<HarnessWrapper />)
      await act(async () => { await Promise.resolve() })

      // 1. Deliverable A matches certT1 and verifies cleanly
      expect(html.querySelector('[data-testid="deliverable-cert-root-hash"]')?.textContent).toContain("1111aaaa22")
      await clickNode(html.querySelector('[data-testid="deliverable-audit-verify-btn"]'))
      expect(html.querySelector('[data-testid="deliverable-audit-bar"]')?.getAttribute("data-audit-state")).toBe("verified")

      await clickNode(html.querySelector('[data-testid="deliverable-export-offline-html"]'))
      expect(exports).toHaveLength(1)
      expect(exports[0].html).toContain("AUDIT VERIFIED (9 entries)")
      expect(exports[0].html).toContain(certT1.certificateId)
      expect(exports[0].html).toContain(certT1.auditRootHash!)

      // 2. Switch to Deliverable B (task t2, no cert): zero cert/badge/HTML leak from t1
      await clickNode(html.querySelector('[data-testid="deliverable-pack-tab-del_b"]'))
      expect(html.querySelector('[data-testid="deliverable-cert-root-hash"]')).toBeNull()
      expect(html.querySelector('[data-testid="deliverable-audit-bar"]')?.getAttribute("data-audit-state")).toBe("unverified")
      expect(html.textContent).not.toContain("1111aaaa22")
      expect(html.textContent).not.toContain("9 entries verified")

      await clickNode(html.querySelector('[data-testid="deliverable-export-offline-html"]'))
      expect(exports).toHaveLength(2)
      const exportedB = exports[1].html
      expect(exportedB).toContain("Task 2 Uncertified Draft")
      expect(exportedB).toContain("Draft body for t2")
      expect(exportedB).toContain("UNVERIFIED")
      expect(exportedB).not.toContain("Delivery Certificate")
      expect(exportedB).not.toContain("AUDIT VERIFIED")
      expect(exportedB).not.toContain(certT1.certificateId)
      expect(exportedB).not.toContain(certT1.auditRootHash!)
      expect(exportedB).not.toContain(certT1.completionDigest!)
      expect(exportedB).not.toContain("Task 1 Completed")

      // 3. Switch back to Deliverable A: its verified state & cert remain intact
      await clickNode(html.querySelector('[data-testid="deliverable-pack-tab-del_a"]'))
      expect(html.querySelector('[data-testid="deliverable-audit-bar"]')?.getAttribute("data-audit-state")).toBe("verified")
      expect(html.querySelector('[data-testid="deliverable-cert-root-hash"]')?.textContent).toContain("1111aaaa22")
    })
  })

  test("F-02b: tampered badges, verify errors, unrelated DONE tasks, and certificates[0] never leak onto another deliverable", async () => {
    await i18n.changeLanguage("en")
    const deliverableA: DeliverableItem = {
      id: "del_tampered",
      taskId: "t1",
      title: "Tampered Deliverable",
      kind: "report",
      content: "A body",
      createdAtMs: 1_000,
    }
    const deliverableNoTask: DeliverableItem = {
      id: "del_orphan",
      title: "Orphan Draft Without TaskId",
      kind: "document",
      content: "B body",
      createdAtMs: 2_000,
    }
    const certT1: DeliveryCertificateRecord = {
      certificateId: "cert_only_t1",
      taskId: "t1",
      allGatesPassed: true,
      auditRootHash: "deadbeef1234567890abcdef12345678",
      completionDigest: "cafebabe0987654321fedcba09876543",
    }
    const { transport } = createMockTransport((method, path) => {
      if (method === "GET" && path.startsWith("/harness/audit/certificates")) return { certificates: [certT1], count: 1 }
      if (method === "POST" && path === "/harness/audit/verify") throw new Error("audit backend unreachable")
      throw new HttpStatusError(404, `Unhandled ${method} ${path}`)
    })
    const haClient = createNativeHaClient(transport)

    function Wrapper() {
      const [selected, setSelected] = useState<DeliverableItem | null>(deliverableA)
      return (
        <I18nextProvider i18n={i18n}>
          <DeliverablePackPane
            haClient={haClient}
            deliverables={[deliverableA, deliverableNoTask]}
            selectedDeliverable={selected}
            tasks={[{ taskId: "t1", title: "Unrelated Done Task", status: "DONE" }]}
            initialVerification={{ valid: false, verifiedSliceCount: 0, verifiedEntryCount: 0, certificateVerified: false, failures: ["entriesDigest mismatch on t1"] }}
            onSelectDeliverable={setSelected}
          />
        </I18nextProvider>
      )
    }

    await withDom(async ({ html, mount }) => {
      await mount(<Wrapper />)
      await act(async () => { await Promise.resolve() })

      // Deliverable A shows tampered state and then a verify error
      expect(html.querySelector('[data-testid="deliverable-audit-bar"]')?.getAttribute("data-audit-state")).toBe("tampered")
      expect(html.querySelector('[data-testid="deliverable-audit-failures"]')?.textContent).toContain("entriesDigest mismatch on t1")
      await clickNode(html.querySelector('[data-testid="deliverable-audit-verify-btn"]'))
      expect(html.querySelector('[data-testid="deliverable-audit-error"]')?.textContent).toContain("audit backend unreachable")

      // Switch to Deliverable without taskId: must NOT pick unrelated DONE task t1, certificates[0], tampered badge, or error banner
      await clickNode(html.querySelector('[data-testid="deliverable-pack-tab-del_orphan"]'))
      expect(html.querySelector('[data-testid="deliverable-audit-bar"]')?.getAttribute("data-audit-state")).toBe("unverified")
      expect(html.querySelector('[data-testid="deliverable-cert-root-hash"]')).toBeNull()
      expect(html.querySelector('[data-testid="deliverable-audit-failures"]')).toBeNull()
      expect(html.querySelector('[data-testid="deliverable-audit-error"]')).toBeNull()
    })
  })
})
