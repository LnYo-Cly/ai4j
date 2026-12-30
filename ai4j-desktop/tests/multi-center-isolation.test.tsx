import { clearCenterSession, restoreCenterSessions } from "../src/api/centerSessions"
import type { HttpTransport } from "../src/api/http"
import { profileEndpoint } from "../src/api/centerClient"
import { changeHttpTrust, httpGrant } from "../src/api/centerHttpTrust"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"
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

import { HarnessCenterClient } from "../src/api/centerClient"
import { CenterApiError, type ProjectBindingSpec, type ProjectMemberRecord, type ProjectMemberRevokeResponse } from "../src/api/centerTypes"
import { HttpStatusError } from "../src/api/http"
import { CenterAuthShell } from "../src/components/control-plane/CenterAuthShell"
import { CenterFleetTab } from "../src/components/control-plane/CenterFleetTab"
import { CenterLedgerPane } from "../src/components/control-plane/CenterLedgerPane"
import { CenterOpsPanel } from "../src/components/control-plane/CenterOpsPanel"
import { SettingsCenterSyncPanel } from "../src/components/settings/SettingsCenterSyncPanel"
import { CENTER_PROFILES_STORAGE_KEY } from "../src/lib/centerProfiles"
import { MultiCenterProfileBar } from "../src/components/control-plane/members/MultiCenterProfileBar"
import { ProjectBindingDialog } from "../src/components/control-plane/members/ProjectBindingDialog"
import { ProjectMemberPanel } from "../src/components/control-plane/members/ProjectMemberPanel"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { CENTER_BINDINGS_UPDATED_EVENT, emitCenterBindingsUpdated } from "../src/hooks/useCenterBindings"
import i18n from "../src/i18n"
import { centerW08En, centerW08Zh } from "../src/i18n/locales/centerMembers"
import {
  assertCenterAuthority,
  buildProjectScopeKey,
  CenterDisconnectedError,
  CenterScopedBodyCache,
  createProjectBindingEntry,
  filterRecordsByProjectScope,
  isPrivateWorkRecord,
  isRemoteBoundWorkspace,
  parseLocalLedgerChoiceError,
  ProjectScopedDraftStore,
  purgeScopeOnAuthFailure,
} from "../src/lib/centerIsolation"
import { buildWorkBlockerTree } from "../src/lib/centerStore"
import type { SessionSnapshot } from "../src/types"

const SRC_ROOT = resolve(import.meta.dir, "../src")

function jsonResp(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } })
}

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v as Record<string, unknown>, full))
    } else {
      keys.push(full)
    }
  }
  return keys.sort()
}

// Minimal Fake DOM supporting React 18 createRoot + Radix Dialog portals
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
  style?: Record<string, unknown>
  className?: string
  attrs?: Map<string, string>
  listeners?: Map<string, Set<(ev: unknown) => void>>
  firstChild: FakeNode | null
  lastChild: FakeNode | null
  nextSibling: FakeNode | null
  previousSibling: FakeNode | null
  textContent: string
  appendChild: (c: FakeNode) => FakeNode
  insertBefore: (c: FakeNode, ref: FakeNode | null) => FakeNode
  insertAdjacentElement: (pos: string, c: FakeNode) => FakeNode
  removeChild: (c: FakeNode) => FakeNode
  remove: () => void
  contains: (o: FakeNode | null) => boolean
  firstElementChild: FakeNode | null
  lastElementChild: FakeNode | null
  setAttribute: (n: string, v: string) => void
  setAttributeNS: (ns: string | null, n: string, v: string) => void
  getAttribute: (n: string) => string | null
  removeAttribute: (n: string) => void
  hasAttribute: (n: string) => boolean
  addEventListener: (t: string, fn: (ev: unknown) => void) => void
  removeEventListener: (t: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (sel: string) => FakeNode[]
  querySelector: (sel: string) => FakeNode | null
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
  createTextNode: (t: string) => FakeNode
  createComment: (t: string) => FakeNode
  createTreeWalker: () => { nextNode: () => FakeNode | null; currentNode: FakeNode | null }
  addEventListener: (t: string, fn: (ev: unknown) => void) => void
  removeEventListener: (t: string, fn: (ev: unknown) => void) => void
  dispatchEvent: (ev: Record<string, unknown>) => boolean
  querySelectorAll: (sel: string) => FakeNode[]
  querySelector: (sel: string) => FakeNode | null
}

function createDom() {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  function makeNode(nodeType: number, nodeName: string, ownerDocument: FakeDocument, ns?: string): FakeNode {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const childNodes: FakeNode[] = []
    const node: FakeNode = {
      nodeType, nodeName, tagName: nodeType === 1 ? nodeName : undefined, namespaceURI: ns,
      ownerDocument, parentNode: null,
      get parentElement() { return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null },
      childNodes, get children() { return childNodes.filter((c) => c.nodeType === 1) },
      get options() { return childNodes.filter((c) => c.nodeType === 1 && c.tagName === "OPTION") },
      nodeValue: nodeType === 3 || nodeType === 8 ? "" : undefined,
      style: {
        setProperty(p: string, v: string) { (this as Record<string, unknown>)[p] = v },
        removeProperty(p: string) { delete (this as Record<string, unknown>)[p] },
        getPropertyValue(p: string) { return String((this as Record<string, unknown>)[p] ?? "") },
      },
      attrs, listeners,
      get firstChild() { return childNodes[0] ?? null },
      get lastChild() { return childNodes[childNodes.length - 1] ?? null },
      get firstElementChild() { return this.children[0] ?? null },
      get lastElementChild() { return this.children[this.children.length - 1] ?? null },
      get nextSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx >= 0 ? this.parentNode.childNodes[idx + 1] ?? null : null
      },
      get previousSibling() {
        if (!this.parentNode) return null
        const idx = this.parentNode.childNodes.indexOf(this)
        return idx > 0 ? this.parentNode.childNodes[idx - 1] ?? null : null
      },
      get textContent() {
        if (this.nodeType === 3) return this.nodeValue ?? ""
        return childNodes.map((c) => c.textContent).join("")
      },
      set textContent(val: string) {
        if (this.nodeType === 3) { this.nodeValue = val; return }
        childNodes.length = 0
        if (val) this.appendChild(ownerDocument.createTextNode(val))
      },
      appendChild(c) {
        if (c.parentNode) c.parentNode.removeChild(c)
        c.parentNode = this; childNodes.push(c); return c
      },
      insertBefore(c, ref) {
        if (c.parentNode) c.parentNode.removeChild(c)
        c.parentNode = this
        const idx = ref ? childNodes.indexOf(ref) : -1
        if (idx < 0) childNodes.push(c); else childNodes.splice(idx, 0, c)
        return c
      },
      insertAdjacentElement(pos, c) {
        if (pos === "beforeend" || pos === "afterbegin") return this.appendChild(c)
        return this.parentNode ? this.parentNode.appendChild(c) : c
      },
      removeChild(c) {
        const idx = childNodes.indexOf(c)
        if (idx >= 0) { childNodes.splice(idx, 1); c.parentNode = null }
        return c
      },
      remove() { if (this.parentNode) this.parentNode.removeChild(this) },
      contains(other) {
        let cur: FakeNode | null = other
        while (cur) { if (cur === this) return true; cur = cur.parentNode }
        return false
      },
      setAttribute(name, val) {
        attrs.set(name, String(val))
        if (name === "class") this.className = String(val)
        if (name === "value") this.value = String(val)
        if (name === "disabled") this.disabled = true
      },
      setAttributeNS(_ns, name, val) { this.setAttribute(name, val) },
      getAttribute(name) {
        if (name === "class") return this.className ?? attrs.get("class") ?? null
        return attrs.get(name) ?? null
      },
      removeAttribute(name) { attrs.delete(name); if (name === "disabled") this.disabled = false },
      hasAttribute(name) { return attrs.has(name) },
      addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, new Set())
        listeners.get(type)!.add(fn)
      },
      removeEventListener(type, fn) { listeners.get(type)?.delete(fn) },
      dispatchEvent(ev) {
        const event = {
          bubbles: true, cancelable: true, defaultPrevented: false, target: this, currentTarget: this,
          preventDefault() { this.defaultPrevented = true }, stopPropagation() { this._stopped = true },
          _stopped: false, ...ev,
        }
        let cur: FakeNode | null = this
        while (cur) {
          event.currentTarget = cur
          for (const fn of [...(cur.listeners?.get(String(event.type)) ?? [])]) fn(event)
          if (!event.bubbles || event._stopped) break
          cur = cur.parentNode
        }
        if (event.bubbles && !event._stopped) {
          for (const fn of [...(docListeners.get(String(event.type)) ?? [])]) fn(event)
        }
        return !event.defaultPrevented
      },
      querySelectorAll(sel) {
        const out: FakeNode[] = []
        const mAttr = /^\[([^=\]]+)(?:="([^"]*)")?\]$/.exec(sel.trim())
        const walk = (n: FakeNode) => {
          for (const c of n.children) {
            const ok = mAttr
              ? (mAttr[2] === undefined ? c.hasAttribute(mAttr[1]) : c.getAttribute(mAttr[1]) === mAttr[2])
              : c.tagName?.toLowerCase() === sel.trim().toLowerCase()
            if (ok) out.push(c)
            walk(c)
          }
        }
        walk(this)
        return out
      },
      querySelector(sel) { return this.querySelectorAll(sel)[0] ?? null },
      focus() { ownerDocument.activeElement = this },
    }
    return node
  }
  const doc: FakeDocument = {
    nodeType: 9, nodeName: "#document", defaultView: null, activeElement: null,
    head: null as unknown as FakeNode, body: null as unknown as FakeNode, documentElement: null as unknown as FakeNode,
    createElement(tag) { return makeNode(1, tag.toUpperCase(), doc) },
    createElementNS(ns, tag) { return makeNode(1, tag, doc, ns) },
    createTextNode(text) { const n = makeNode(3, "#text", doc); n.nodeValue = text; return n },
    createComment(text) { const n = makeNode(8, "#comment", doc); n.nodeValue = text; return n },
    createTreeWalker() { return { nextNode: () => null, currentNode: null } },
    addEventListener(type, fn) { if (!docListeners.has(type)) docListeners.set(type, new Set()); docListeners.get(type)!.add(fn) },
    removeEventListener(type, fn) { docListeners.get(type)?.delete(fn) },
    dispatchEvent(ev) { for (const fn of [...(docListeners.get(String(ev.type)) ?? [])]) fn(ev); return true },
    querySelectorAll(sel) { return doc.body.querySelectorAll(sel) },
    querySelector(sel) { return doc.body.querySelector(sel) },
  }
  doc.documentElement = makeNode(1, "HTML", doc)
  doc.head = makeNode(1, "HEAD", doc)
  doc.body = makeNode(1, "BODY", doc)
  doc.documentElement.appendChild(doc.head)
  doc.documentElement.appendChild(doc.body)
  const winListeners = new Map<string, Set<(ev: unknown) => void>>()
  const win = {
    document: doc, navigator: { userAgent: "bun-test", clipboard: { writeText: async () => {} } },
    localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    HTMLElement: Object, Element: Object, HTMLIFrameElement: class {}, Node: { ELEMENT_NODE: 1, TEXT_NODE: 3 },
    Event: class { type: string; constructor(t: string) { this.type = t } },
    CustomEvent: class { type: string; detail: unknown; constructor(t: string, o?: { detail?: unknown }) { this.type = t; this.detail = o?.detail } },
    MouseEvent: class { type: string; bubbles = true; constructor(t: string) { this.type = t } },
    KeyboardEvent: class { type: string; key: string; bubbles = true; constructor(t: string, o?: { key?: string }) { this.type = t; this.key = o?.key ?? "" } },
    addEventListener(t: string, fn: (ev: unknown) => void) {
      if (!winListeners.has(t)) winListeners.set(t, new Set())
      winListeners.get(t)!.add(fn)
    },
    removeEventListener(t: string, fn: (ev: unknown) => void) { winListeners.get(t)?.delete(fn) },
    dispatchEvent(ev: { type: string }) {
      for (const fn of [...(winListeners.get(ev.type) ?? [])]) fn(ev)
      return true
    },
    getComputedStyle: () => ({ animationName: "none", getPropertyValue: () => "" }),
    requestAnimationFrame: (cb: () => void) => setTimeout(cb, 0),
    cancelAnimationFrame: (id: ReturnType<typeof setTimeout>) => clearTimeout(id),
    setTimeout, clearTimeout,
  }
  doc.defaultView = win
  return { doc, win }
}

async function mountInteractive<T>(element: React.ReactElement, run: (ctx: { doc: FakeDocument }) => Promise<T>): Promise<T> {
  const { doc, win } = createDom()
  const prevDoc = globalThis.document
  const prevWin = globalThis.window
  const prevNav = globalThis.navigator
  const prevGcs = globalThis.getComputedStyle
  const prevMo = (globalThis as Record<string, unknown>).MutationObserver
  const prevNf = (globalThis as Record<string, unknown>).NodeFilter
  const prevAct = (globalThis as Record<string, unknown>).IS_REACT_ACT_ENVIRONMENT
  const FakeMutationObserver = class { observe() {} disconnect() {} takeRecords() { return [] } }
  const FakeNodeFilter = { SHOW_ELEMENT: 1, FILTER_ACCEPT: 1, FILTER_REJECT: 2, FILTER_SKIP: 3 }
  Object.assign(globalThis, {
    document: doc, window: win, navigator: win.navigator, getComputedStyle: win.getComputedStyle,
    MutationObserver: FakeMutationObserver, NodeFilter: FakeNodeFilter, IS_REACT_ACT_ENVIRONMENT: true,
    HTMLElement: win.HTMLElement, Element: win.Element,
    HTMLIFrameElement: win.HTMLIFrameElement, Node: win.Node,
  })
  const container = doc.createElement("div")
  doc.body.appendChild(container)
  const root = createRoot(container as unknown as Element)
  try {
    await act(async () => { root.render(element) })
    return await run({ doc })
  } finally {
    await act(async () => { root.unmount() })
    Object.assign(globalThis, {
      document: prevDoc, window: prevWin, navigator: prevNav, getComputedStyle: prevGcs,
      MutationObserver: prevMo, NodeFilter: prevNf, IS_REACT_ACT_ENVIRONMENT: prevAct,
    })
  }
}

function getReactProps(node: FakeNode): Record<string, unknown> {
  const key = Object.keys(node).find((k) => k.startsWith("__reactProps$"))
  return key ? ((node as unknown as Record<string, unknown>)[key] as Record<string, unknown>) : {}
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  await act(async () => {
    const props = getReactProps(node!)
    if (typeof props.onClick === "function") (props.onClick as (ev: unknown) => void)({ preventDefault() {}, stopPropagation() {}, target: node, currentTarget: node })
    else node!.dispatchEvent({ type: "click", bubbles: true })
  })
}

async function changeInput(node: FakeNode | null, value: string) {
  expect(node).not.toBeNull()
  await act(async () => {
    node!.value = value
    const props = getReactProps(node!)
    if (typeof props.onChange === "function") (props.onChange as (ev: unknown) => void)({ target: { value, checked: true }, currentTarget: { value, checked: true } })
  })
}

describe("W08 Multi-Center Access, Project Binding Isolation & Team Work Records (T12, T13)", () => {
  test("T12: HarnessCenterClient implements all 7 W07 project member routes and separate enrollNode", async () => {
    const calls: Array<{ method: string; url: string; headers: Record<string, string>; body: unknown }> = []
    const client = new HarnessCenterClient({
      baseUrl: "https://center-a.corp.internal",
      accessToken: "bearer-admin",
      tenantId: "tenant-alpha",
      fetchImpl: async (input, init) => {
        const url = String(input)
        const method = init?.method || "GET"
        const headers = (init?.headers ?? {}) as Record<string, string>
        const body = init?.body ? JSON.parse(String(init.body)) : null
        calls.push({ method, url, headers, body })

        if (url.endsWith("/nodes/enroll")) return jsonResp({ nodeId: "edge-mac-1", status: "PENDING_APPROVAL" })
        if (url.endsWith("/projects/proj-app/invites")) {
          return jsonResp({ invite: { inviteId: "inv-1", projectId: "proj-app", role: "MEMBER", status: "PENDING", expiresAtEpochMs: 9999999999999 }, token: "tok-one-time", expiresAtEpochMs: 9999999999999 })
        }
        if (url.endsWith("/projects/invites/tok-expired/accept")) {
          return jsonResp({ errorCode: "INVITE_EXPIRED", message: "Invite expired", reinviteHint: "Ask an ADMIN to issue a fresh invite." }, 410)
        }
        if (url.endsWith("/projects/invites/tok-valid/accept")) {
          return jsonResp({ member: { tenantId: "tenant-alpha", projectId: "proj-app", principalId: "user-bob", role: "MEMBER", status: "PENDING_APPROVAL" }, projectId: "proj-app", principalId: "user-bob", role: "MEMBER", status: "PENDING_APPROVAL", grantGeneration: 1 })
        }
        if (url.includes("/projects/proj-app/members?")) {
          return jsonResp({ tenantId: "tenant-alpha", projectId: "proj-app", count: 1, members: [{ tenantId: "tenant-alpha", projectId: "proj-app", principalId: "user-bob", role: "MEMBER", status: "PENDING_APPROVAL" }], privateSessionsIsolated: true })
        }
        if (url.endsWith("/projects/proj-app/members/user-bob/approve")) {
          return jsonResp({ member: { tenantId: "tenant-alpha", projectId: "proj-app", principalId: "user-bob", role: "MEMBER", status: "ACTIVE" }, approved: true })
        }
        if (url.endsWith("/projects/proj-app/members/user-bob/role")) {
          return jsonResp({ member: { tenantId: "tenant-alpha", projectId: "proj-app", principalId: "user-bob", role: "REVIEWER", status: "ACTIVE" } })
        }
        if (url.endsWith("/projects/proj-app/members/user-bob/revoke")) {
          return jsonResp({
            member: { tenantId: "tenant-alpha", projectId: "proj-app", principalId: "user-bob", role: "REVIEWER", status: "REVOKED" },
            sessionsRevoked: true, rbacGrantsRevoked: true, blockedDeviceIds: ["edge-bob-1"],
            handoffExports: [{ exportId: "handoff_1", taskId: "task-9", executionId: "exe-9", previousNodeId: "edge-bob-1", status: "PENDING_TAKEOVER" }],
            activeTaskCount: 1, handoffSummary: "1 active task exported for takeover", revokedAtEpochMs: Date.now(),
          })
        }
        if (url.includes("/projects/proj-app/binding-spec?")) {
          return jsonResp({ centerId: "center-a", tenantId: "tenant-alpha", projectId: "proj-app", allowedRepoRemotes: ["https://git.corp/app.git"], memberStatus: "ACTIVE", memberRole: "ADMIN", deviceBound: true, boundDeviceIds: ["edge-mac-1"], privateSessionsIsolated: true })
        }
        return jsonResp({}, 404)
      },
    })

    const enrolled = await client.enrollNode({ inviteCode: "node-inv-1", nodeId: "edge-mac-1", tags: ["gpu"] })
    expect(enrolled.status).toBe("PENDING_APPROVAL")
    expect(calls[0].headers.Authorization).toBeUndefined()
    expect(calls[0].headers["X-Ai4j-Protocol-Version"]).toBe("1")

    const issued = await client.createProjectInvite("proj-app", { role: "MEMBER", ttlSeconds: 3600, requiresApproval: true })
    expect(issued.token).toBe("tok-one-time")

    let expiredErr: unknown = null
    try { await client.acceptProjectInvite("tok-expired") } catch (e) { expiredErr = e }
    expect(expiredErr).toBeInstanceOf(CenterApiError)
    expect((expiredErr as CenterApiError).status).toBe(410)
    expect((expiredErr as CenterApiError).errorCode).toBe("INVITE_EXPIRED")
    expect((expiredErr as CenterApiError).reinviteHint).toContain("fresh invite")

    const accepted = await client.acceptProjectInvite("tok-valid")
    expect(accepted.principalId).toBe("user-bob")
    const listed = await client.listProjectMembers("proj-app")
    expect(listed.privateSessionsIsolated).toBe(true)
    const approved = await client.approveProjectMember("proj-app", "user-bob")
    expect(approved.approved).toBe(true)
    const changed = await client.changeProjectMemberRole("proj-app", "user-bob", { role: "REVIEWER" })
    expect(changed.member.role).toBe("REVIEWER")
    const revoked = await client.revokeProjectMember("proj-app", "user-bob", { reason: "left team" })
    expect(revoked.sessionsRevoked).toBe(true)
    expect(revoked.handoffExports[0].exportId).toBe("handoff_1")
    const spec = await client.getProjectBindingSpec("proj-app")
    expect(spec.centerId).toBe("center-a")
    expect(spec.privateSessionsIsolated).toBe(true)

    // Authorized remote ledger listing & project-scoped SSE URL/ticket helpers
    const projectListCalls: Array<{ method: string; url: string; body?: string }> = []
    const scopedClient = new HarnessCenterClient({
      baseUrl: "http://center.local:8080",
      accessToken: "tok-user",
      tenantId: "t1",
      fetchImpl: (async (url: string | URL | Request, init?: RequestInit) => {
        const u = String(url)
        projectListCalls.push({ method: init?.method || "GET", url: u, body: typeof init?.body === "string" ? init.body : undefined })
        if (u.includes("/events/ticket")) {
          return new Response(JSON.stringify({ ticket: "sse_proj_1", projectId: "proj-alpha" }), { status: 200, headers: { "Content-Type": "application/json" } })
        }
        return new Response(JSON.stringify({
          tenantId: "t1",
          principalId: "user-bob",
          count: 1,
          projects: [{ centerId: "center-a", tenantId: "t1", projectId: "proj-alpha", allowedRepoRemotes: [], memberRole: "MEMBER", memberStatus: "ACTIVE", boundDeviceIds: [] }],
        }), { status: 200, headers: { "Content-Type": "application/json" } })
      }) as typeof fetch,
    })
    const authorized = await scopedClient.listAuthorizedProjects()
    expect(authorized.count).toBe(1)
    expect(authorized.projects[0].projectId).toBe("proj-alpha")
    const ticket = await scopedClient.requestSseTicket({ projectId: "proj-alpha" })
    expect(ticket.ticket).toBe("sse_proj_1")
    expect(projectListCalls[1].body).toContain("proj-alpha")
    const streamUrl = scopedClient.buildStreamUrl({ projectId: "proj-alpha", ticket: "sse_proj_1", afterSeq: 5 })
    expect(streamUrl).toContain("projectId=proj-alpha")
    expect(streamUrl).toContain("ticket=sse_proj_1")
  })

  test("T13: Composite 4-tuple isolates same-basename Center A, Center B, and Personal drafts/caches/searches & enforces no-local-fallback", () => {
    const scopeA = { centerId: "center-a", tenantId: "tenant-a", projectId: "proj-app", workspacePath: "C:\\work\\center-a\\app" }
    const scopeB = { centerId: "center-b", tenantId: "tenant-b", projectId: "proj-app", workspacePath: "C:\\work\\center-b\\app" }
    const scopePersonal = { workspacePath: "C:\\work\\personal\\app" }

    const keyA = buildProjectScopeKey(scopeA)
    const keyB = buildProjectScopeKey(scopeB)
    const keyP = buildProjectScopeKey(scopePersonal)
    expect(new Set([keyA, keyB, keyP]).size).toBe(3)
    expect(keyA).toBe(buildProjectScopeKey({ ...scopeA, workspacePath: "c:/work/center-a/app/" }))
    expect(keyP.startsWith("local::")).toBe(true)

    const drafts = new ProjectScopedDraftStore(null)
    drafts.setDraft(scopeA, "Center A draft")
    drafts.setDraft(scopeB, "Center B draft")
    drafts.setDraft(scopePersonal, "Personal draft")
    expect(drafts.getDraft(scopeA)).toBe("Center A draft")
    expect(drafts.getDraft(scopeB)).toBe("Center B draft")
    expect(drafts.getDraft(scopePersonal)).toBe("Personal draft")

    const cache = new CenterScopedBodyCache()
    const storedA = cache.set(scopeA, "tasks", [
      { taskId: "ta-1", title: "Release alpha rollout", scope: "team" },
      { taskId: "ta-priv", title: "My private scratchpad rollout", private: true, scope: "personal" },
    ])
    expect(storedA).toBe(1) // Private session stripped from remote cache
    cache.set(scopeB, "tasks", [{ taskId: "tb-1", title: "Release beta rollout", scope: "team" }])
    cache.set(scopePersonal, "tasks", [{ taskId: "tp-1", title: "Personal local rollout" }])

    expect(cache.search(scopeA, "rollout").map((x) => x.taskId)).toEqual(["ta-1"])
    expect(cache.search(scopeB, "rollout").map((x) => x.taskId)).toEqual(["tb-1"])
    expect(cache.search(scopePersonal, "rollout").map((x) => x.taskId)).toEqual(["tp-1"])

    // Strict filterRecordsByProjectScope drops private items & cross-center records
    const filtered = filterRecordsByProjectScope([
      { taskId: "ta-1", centerId: "center-a", tenantId: "tenant-a", projectId: "proj-app", workspacePath: "C:/work/center-a/app" },
      { taskId: "tb-1", centerId: "center-b", tenantId: "tenant-b", projectId: "proj-app", workspacePath: "C:/work/center-b/app" },
      { taskId: "priv-1", centerId: "center-a", tenantId: "tenant-a", projectId: "proj-app", workspacePath: "C:/work/center-a/app", private: true },
    ], scopeA)
    expect(filtered.map((x) => x.taskId)).toEqual(["ta-1"])
    expect(isPrivateWorkRecord({ scope: "personal" })).toBe(true)

    // Disconnecting Center A throws CenterDisconnectedError (degradedToLocal=false) while Center B & Personal succeed
    const bindingA = createProjectBindingEntry({ ...scopeA, centerName: "Center A" })
    const bindingB = createProjectBindingEntry({ ...scopeB, centerName: "Center B" })
    const bindingP = createProjectBindingEntry({ workspacePath: scopePersonal.workspacePath })
    const connectivity = { "center-a": "disconnected" as const, "center-b": "connected" as const }

    let thrown: unknown = null
    try { assertCenterAuthority(bindingA, connectivity) } catch (e) { thrown = e }
    expect(thrown).toBeInstanceOf(CenterDisconnectedError)
    expect((thrown as CenterDisconnectedError).status).toBe(503)
    expect((thrown as CenterDisconnectedError).degradedToLocal).toBe(false)
    expect((thrown as CenterDisconnectedError).authority).toBe("REMOTE_CENTER_REQUIRED")

    expect(() => assertCenterAuthority(bindingB, connectivity)).not.toThrow()
    expect(() => assertCenterAuthority(bindingP, connectivity)).not.toThrow()

    // T12: 403 MEMBER_NOT_ACTIVE immediately purges cached remote bodies for Center A while leaving Center B intact
    const purgeRes = purgeScopeOnAuthFailure(cache, scopeA, new CenterApiError(403, { errorCode: "MEMBER_NOT_ACTIVE", message: "Revoked" }))
    expect(purgeRes.purged).toBe(true)
    expect(purgeRes.purgedCount).toBe(1)
    expect(cache.sizeForScope(scopeA)).toBe(0)
    expect(cache.sizeForScope(scopeB)).toBe(1)
  })

  test("T12 Interactive UI: Member invite, expired token retry, approve, role change, Radix Dialog revoke + OrphanHandoffExport & 403 cache purge", async () => {
    const scopeA = { centerId: "center-a", tenantId: "t1", projectId: "proj-app", workspacePath: "/work/center-a/app" }
    const cache = new CenterScopedBodyCache()
    cache.set(scopeA, "tasks", [{ taskId: "t-cached-1", title: "Sensitive cached body" }])

    const initialMembers: ProjectMemberRecord[] = [
      { tenantId: "t1", projectId: "proj-app", principalId: "user-alice", displayName: "Alice", role: "MEMBER", status: "PENDING_APPROVAL", boundDeviceIds: ["dev-a1"] },
    ]
    let revokeCalled = false
    let revokedNotified = false
    const fakeClient = {
      createProjectInvite: async () => ({
        invite: { inviteId: "inv-new", tenantId: "t1", projectId: "proj-app", role: "MEMBER", status: "PENDING", expiresAtEpochMs: Date.now() + 3600_000 },
        token: "tok-fresh-123", expiresAtEpochMs: Date.now() + 3600_000,
      }),
      acceptProjectInvite: async (tok: string) => {
        if (tok === "tok-expired") {
          throw new CenterApiError(410, { errorCode: "INVITE_EXPIRED", message: "Invite expired", reinviteHint: "Ask admin for a fresh invite" })
        }
        return { member: initialMembers[0], projectId: "proj-app", principalId: "user-alice", role: "MEMBER", status: "PENDING_APPROVAL" }
      },
      listProjectMembers: async () => {
        if (revokeCalled) {
          throw new CenterApiError(403, { errorCode: "MEMBER_NOT_ACTIVE", message: "Member revoked" })
        }
        return { tenantId: "t1", projectId: "proj-app", count: initialMembers.length, members: initialMembers, privateSessionsIsolated: true }
      },
      approveProjectMember: async () => ({ member: { ...initialMembers[0], status: "ACTIVE" }, approved: true }),
      changeProjectMemberRole: async (_p: string, _u: string, b: { role: ProjectMemberRecord["role"] }) => ({ member: { ...initialMembers[0], status: "ACTIVE", role: b.role } }),
      revokeProjectMember: async (): Promise<ProjectMemberRevokeResponse> => ({
        member: { ...initialMembers[0], status: "REVOKED" },
        sessionsRevoked: true, rbacGrantsRevoked: true, blockedDeviceIds: ["dev-a1"],
        handoffExports: [{ exportId: "handoff_42", taskId: "task-42", executionId: "exe-42", previousNodeId: "dev-a1", status: "PENDING_TAKEOVER" }],
        activeTaskCount: 1, handoffSummary: "1 active task pending takeover", revokedAtEpochMs: Date.now(),
      }),
    }

    await mountInteractive(
      <I18nextProvider i18n={i18n}>
        <ProjectMemberPanel
          client={fakeClient}
          projectId="proj-app"
          activeScope={scopeA}
          bodyCache={cache}
          initialMembers={initialMembers}
          onAccessRevoked={() => { revokedNotified = true }}
          onToast={() => {}}
        />
      </I18nextProvider>,
      async ({ doc }) => {
        // F1: Role selectors strictly expose the 4 valid W07 backend roles (no CONTRIBUTOR / VIEWER)
        const inviteRoles = (doc.querySelector('[data-testid="project-member-invite-role"]')?.querySelectorAll("option") ?? []).map((o) => String(o.value || o.getAttribute("value") || ""))
        const rowRoles = (doc.querySelector('[data-testid="project-member-role-user-alice"]')?.querySelectorAll("option") ?? []).map((o) => String(o.value || o.getAttribute("value") || ""))
        expect(inviteRoles).toEqual(["ADMIN", "PROJECT_LEAD", "REVIEWER", "MEMBER"])
        expect(rowRoles).toEqual(["ADMIN", "PROJECT_LEAD", "REVIEWER", "MEMBER"])

        // 1. Expired invite token shows error + retry button -> clears and accepts fresh token
        await changeInput(doc.querySelector('[data-testid="project-member-accept-token"]'), "tok-expired")
        await clickNode(doc.querySelector('[data-testid="project-member-accept-submit"]'))
        expect(doc.querySelector('[data-testid="project-member-accept-error"]')).not.toBeNull()
        await clickNode(doc.querySelector('[data-testid="project-member-retry-token"]'))
        expect(doc.querySelector('[data-testid="project-member-accept-error"]')).toBeNull()

        // 2. Approve pending member, change role, open Radix Dialog revoke & view OrphanHandoffExport
        await clickNode(doc.querySelector('[data-testid="project-member-approve-user-alice"]'))
        await changeInput(doc.querySelector('[data-testid="project-member-role-user-alice"]'), "REVIEWER")
        await clickNode(doc.querySelector('[data-testid="project-member-revoke-user-alice"]'))
        expect(doc.querySelector('[data-testid="project-member-revoke-dialog"]')).not.toBeNull()
        await clickNode(doc.querySelector('[data-testid="project-member-revoke-confirm"]'))
        expect(doc.querySelector('[data-testid="project-member-handoff-summary"]')).not.toBeNull()
        expect(doc.querySelector('[data-testid="orphan-handoff-handoff_42"]')).not.toBeNull()

        // 3. Subsequent 403 MEMBER_NOT_ACTIVE immediately purges cache and shows revoked notice
        revokeCalled = true
        await changeInput(doc.querySelector('[data-testid="project-member-accept-token"]'), "tok-valid")
        await clickNode(doc.querySelector('[data-testid="project-member-accept-submit"]'))
        expect(revokedNotified).toBe(true)
        expect(cache.sizeForScope(scopeA)).toBe(0)
        expect(doc.querySelector('[data-testid="project-member-revoked-notice"]')).not.toBeNull()
      },
    )
  })

  test("Discovery without a session cannot open binding or restore credentials over HTTP", async () => {
    const requests: string[] = []
    const original = globalThis.fetch
    let finishRestore!: (response: Response) => void
    const pendingRestore = new Promise<Response>((resolve) => { finishRestore = resolve })
    globalThis.fetch = (async (input: RequestInfo | URL) => {
      requests.push(String(input))
      if (String(input).startsWith("https://previous.test/api/harness/auth/me")) return pendingRestore
      return jsonResp({ methods: [{ providerId: "hub", authMode: "PASSWORD_TOKEN" }] })
    }) as typeof fetch
    try {
      await mountInteractive(
        <I18nextProvider i18n={i18n}>
          <CenterOpsPanel initialProfiles={[
            { id: "prev", name: "Previous", baseUrl: "https://previous.test", basePath: "/api/harness", accessToken: "test" },
            { id: "a", name: "A", baseUrl: "https://a.test", basePath: "/api/harness" },
            { id: "b", name: "B", baseUrl: "http://b.test", basePath: "/api/harness", accessToken: "stale" },
          ]} onToast={() => {}} />
        </I18nextProvider>, async ({ doc }) => {
          expect(requests).toContain("https://previous.test/api/harness/auth/me")
          for (const id of ["a", "b"]) {
            await clickNode(doc.querySelector(`[data-testid="multi-center-pill-${id}"]`))
            if (id === "a") await act(async () => { finishRestore(jsonResp({ principalId: "previous", tenantId: "old" })) })
            expect(doc.querySelector('[data-testid="center-auth-principal"]')).toBeNull()
            const button = doc.querySelector('[data-testid="multi-center-open-bind"]')
            expect(button?.disabled).toBe(true)
            expect(doc.querySelector('[data-testid="multi-center-bind-login-required"]')?.textContent).toContain(i18n.t("centerW08.binding.signInRequired"))
            await clickNode(button)
            expect(doc.querySelector('[data-testid="project-binding-dialog"]')).toBeNull()
          }
          expect(requests.filter((url) => url.startsWith("http://b.test"))).toEqual(["http://b.test/api/auth/methods"])
        },
      )
    } finally { globalThis.fetch = original }
  })

  test("Settings ignores insecure saved sessions and does not report a bind when the local service is unavailable", async () => {
    const stored = JSON.stringify(["https", "http"].map((scheme) => ({ id: scheme, name: scheme, baseUrl: `${scheme}://hub.test`,
      basePath: "/api/harness", tenantId: "t", principal: { tenantId: "t", principalId: "reader" } })))
    const spec = { centerId: "hub", tenantId: "t", projectId: "proj", memberStatus: "ACTIVE", allowedRepoRemotes: [], boundDeviceIds: [] }
    const requests: string[] = []
    const daemon: HttpTransport = {
      async request<T>(method: string, path: string, body?: unknown) {
        if (method === "GET" && path === "/harness/center/session") {
          return { sessions: Object.fromEntries(["http", "https"].map(centerId => [centerId, {
            centerId, baseUrl: centerId + "://hub.test", basePath: "/api/harness", principalId: "reader",
            tenantId: "t", updatedAtEpochMs: 1, authenticated: true,
          }])) } as T
        }
        if (path === "/harness/center/session/request") {
          const input = body as { path: string; baseUrl: string; basePath: string }
          requests.push(input.baseUrl + input.basePath + input.path)
          return { status: 200, body: JSON.stringify(input.path.includes("binding-spec") ? spec : { projects: [spec] }) } as T
        }
        if (method !== "DELETE") throw new Error("unexpected request")
        return {} as T
      },
    }
    await restoreCenterSessions(daemon)
    function Settings() {
      window.localStorage.getItem = (key) => key === CENTER_PROFILES_STORAGE_KEY ? stored : null
      return <SettingsCenterSyncPanel meshCard={<span />} workspacePath="/workspace" />
    }
    try {
      await mountInteractive(<I18nextProvider i18n={i18n}><Settings /></I18nextProvider>, async ({ doc }) => {
        expect(doc.querySelector('[data-testid="settings-center-bind-http"]')).toBeNull()
        expect(doc.querySelector('[data-testid="settings-center-signin-http"]')).not.toBeNull()
        await clickNode(doc.querySelector('[data-testid="settings-center-bind-https"]'))
        await clickNode(doc.querySelector('[data-testid="project-binding-authorized-item-proj"]'))
        await clickNode(doc.querySelector('[data-testid="project-binding-submit"]'))
        expect(requests).toEqual(["https://hub.test/api/harness/projects?tenantId=t", "https://hub.test/api/harness/projects/proj/binding-spec?tenantId=t"])
        expect(doc.querySelector('[data-testid="project-binding-error"]')?.textContent).toContain(i18n.t("centerW08.binding.localFailed"))
      })
    } finally {
      await clearCenterSession(daemon, "http")
      await clearCenterSession(daemon, "https")
    }
  })

  test("Settings alone purges the daemon on HTTP revocation, sign-out and profile removal", async () => {
    setTauriBridgeForTests({ isTauri: () => true, invoke: async <T,>() => undefined as T })
    try {
      for (const action of ["revoke-http", "center-logout", "center-remove"]) {
        const revoke = action === "revoke-http"
        const id = "settings-only"
        const profile = { id, name: "Office", baseUrl: revoke ? "http://hub.test" : "https://hub.test",
          basePath: "/api/harness", tenantId: "t", httpTrusted: revoke, principal: { tenantId: "t", principalId: "reader" } }
        const endpoint = profileEndpoint(profile)
        if (revoke) await changeHttpTrust(endpoint, true)
        const deleted: string[] = []
        const daemon: HttpTransport = {
          async request<T>(method: string, path: string, body?: unknown) {
            if (method === "GET") return { sessions: { [id]: {
              ...profile, centerId: id, principalId: "reader", authenticated: true, updatedAtEpochMs: 1,
            } } } as T
            if (method === "DELETE" && path === "/harness/center/session") deleted.push((body as { centerId: string }).centerId)
            return { status: 200, body: "{}" } as T
          },
        }
        if (action !== "center-remove") await restoreCenterSessions(daemon)
        function Settings() {
          window.localStorage.getItem = key => key === CENTER_PROFILES_STORAGE_KEY ? JSON.stringify([profile]) : null
          return <SettingsCenterSyncPanel client={daemon} meshCard={<span />} workspacePath="/workspace" />
        }
        await mountInteractive(<I18nextProvider i18n={i18n}><Settings /></I18nextProvider>, async ({ doc }) => {
          await clickNode(doc.querySelector('[data-testid="settings-' + action + '-' + id + '"]'))
          expect(deleted).toEqual([id])
          expect(httpGrant(endpoint)).toBeUndefined()
          expect(doc.querySelector('[data-testid="settings-center-bind-settings-only"]')).toBeNull()
          if (action !== "center-remove") expect(doc.querySelector('[data-testid="settings-center-signin-settings-only"]')).not.toBeNull()
        })
      }
    } finally { resetTauriBridgeForTests() }
  })

  test("Binding keeps drafts after failed list refresh and rejects stale projects, tenants and memberships", async () => {
    const project: ProjectBindingSpec = { centerId: "hub", tenantId: "t1", projectId: "alpha", memberStatus: "ACTIVE", allowedRepoRemotes: [], boundDeviceIds: [] }
    let loads = 0, binds = 0
    let response = project
    function Parent() {
      const [version, redraw] = React.useState(0)
      return <><button data-testid="redraw" onClick={() => redraw(version + 1)} />
        <ProjectBindingDialog open onOpenChange={() => {}} centerId="a" tenantId="t1" defaultWorkspacePath="/start"
          onListAuthorizedProjects={async () => { if (++loads === 1) throw new Error("offline"); return [project] }}
          onFetchBindingSpec={async () => response} onBindProject={async () => { binds++; return { bound: true } }} />
      </>
    }
    await mountInteractive(<I18nextProvider i18n={i18n}><Parent /></I18nextProvider>, async ({ doc }) => {
      const field = (id: string) => doc.querySelector(`[data-testid="project-binding-${id}"]`)
      expect(field("list-error")?.textContent).toContain(i18n.t("centerW08.binding.listFailed"))
      await changeInput(field("workspace-path"), "/edited")
      await changeInput(field("project-id"), "typed")
      await clickNode(doc.querySelector('[data-testid="redraw"]'))
      expect(loads).toBe(1)
      await clickNode(field("refresh-projects"))
      expect(loads).toBe(2)
      expect(field("list-error")).toBeNull()
      expect(field("workspace-path")?.value).toBe("/edited")
      expect(field("project-id")?.value).toBe("typed")
      await clickNode(field("authorized-item-alpha"))
      response = { ...project, memberStatus: "REVOKED" }
      await clickNode(field("submit"))
      expect(field("error")?.textContent).toContain(i18n.t("centerW08.binding.accessDenied"))
      await clickNode(field("authorized-item-alpha"))
      await changeInput(field("project-id"), "manual")
      expect(field("spec-preview")).toBeNull()
      for (const patch of [{ projectId: "alpha" }, { tenantId: "other" }, { memberStatus: "REVOKED" as const }]) {
        response = { ...project, projectId: "manual", ...patch }
        await clickNode(field("submit"))
        expect(field("error")?.textContent).toContain(i18n.t("centerW08.binding.accessDenied"))
      }
      expect(binds).toBe(0)
    })
  })

  test("Switching centers discards outstanding list and authorization responses before local binding", async () => {
    const old = { centerId: "hub", tenantId: "t", projectId: "old", memberStatus: "ACTIVE" as const, allowedRepoRemotes: [], boundDeviceIds: [] }
    let resolveOld!: (spec: ProjectBindingSpec) => void
    const pending = new Promise<ProjectBindingSpec>((resolve) => { resolveOld = resolve })
    let binds = 0
    function Switcher() {
      const [id, switchCenter] = React.useState("a")
      return <><button data-testid="switch" onClick={() => switchCenter("b")} />
        <ProjectBindingDialog open onOpenChange={() => {}} centerId={id} tenantId="t" defaultWorkspacePath="/work" defaultProjectId={id === "a" ? "old" : "new"}
          onListAuthorizedProjects={async () => id === "a" ? [await pending] : []}
          onFetchBindingSpec={async () => pending} onBindProject={async () => { binds++; return { bound: true } }} />
      </>
    }
    await mountInteractive(<I18nextProvider i18n={i18n}><Switcher /></I18nextProvider>, async ({ doc }) => {
      await clickNode(doc.querySelector('[data-testid="project-binding-submit"]'))
      await clickNode(doc.querySelector('[data-testid="switch"]'))
      await act(async () => { resolveOld(old) })
      expect(binds).toBe(0)
      expect(doc.querySelector('[data-testid="project-binding-authorized-item-old"]')).toBeNull()
      expect(doc.querySelector('[data-testid="project-binding-project-id"]')?.value).toBe("new")
    })
  })

  test("T13 Interactive UI: ProjectBindingDialog fetches spec and presents 3 explicit choices on LOCAL_LEDGER_CHOICE_REQUIRED", async () => {
    const submittedResolutions: string[] = []
    const spec: ProjectBindingSpec = {
      centerId: "center-a", tenantId: "t1", projectId: "proj-app",
      allowedRepoRemotes: ["https://git.corp/app.git"], memberRole: "ADMIN",
      memberStatus: "ACTIVE", deviceBound: true, boundDeviceIds: ["dev-1"], privateSessionsIsolated: true,
    }

    await mountInteractive(
      <I18nextProvider i18n={i18n}>
        <ProjectBindingDialog
          open
          onOpenChange={() => {}}
          centerId="center-a"
          tenantId="t1"
          defaultProjectId="proj-app"
          defaultWorkspacePath="/work/personal/app"
          onFetchBindingSpec={async () => spec}
          onBindProject={async (req) => {
            if (!req.localLedgerResolution) {
              throw { code: "LOCAL_LEDGER_CHOICE_REQUIRED", hasLocalLedger: true, choices: ["KEEP_PERSONAL", "PICK_ANOTHER_DIR", "MIGRATE_PLANNED"] }
            }
            submittedResolutions.push(req.localLedgerResolution)
            return { bound: true, migrationPlanned: req.localLedgerResolution === "MIGRATE_PLANNED", resolution: req.localLedgerResolution }
          }}
        />
      </I18nextProvider>,
      async ({ doc }) => {
        await clickNode(doc.querySelector('[data-testid="project-binding-fetch-spec"]'))
        expect(doc.querySelector('[data-testid="project-binding-spec-preview"]')?.textContent).toContain("center-a")

        // First submit triggers 409 LOCAL_LEDGER_CHOICE_REQUIRED -> renders 3 explicit choices
        await clickNode(doc.querySelector('[data-testid="project-binding-submit"]'))
        expect(doc.querySelector('[data-testid="project-binding-local-ledger-conflict"]')).not.toBeNull()
        expect(doc.querySelector('[data-testid="project-binding-choice-KEEP_PERSONAL"]')).not.toBeNull()
        expect(doc.querySelector('[data-testid="project-binding-choice-PICK_ANOTHER_DIR"]')).not.toBeNull()
        expect(doc.querySelector('[data-testid="project-binding-choice-MIGRATE_PLANNED"]')).not.toBeNull()

        // Pick MIGRATE_PLANNED explicitly and confirm
        const migRadio = doc.querySelector('[data-testid="project-binding-choice-MIGRATE_PLANNED"]')?.querySelector("input") ?? null
        await changeInput(migRadio, "MIGRATE_PLANNED")
        await clickNode(doc.querySelector('[data-testid="project-binding-submit"]'))
        expect(submittedResolutions).toEqual(["MIGRATE_PLANNED"])
      },
    )
  })

  test("Interactive UI: ProjectBindingDialog lists authorized remote ledgers and populates spec on click", async () => {
    const authorized: ProjectBindingSpec[] = [
      {
        centerId: "center-ent", tenantId: "t-ent", projectId: "proj-alpha",
        allowedRepoRemotes: ["https://git.corp/alpha.git"], memberRole: "MEMBER",
        memberStatus: "ACTIVE", deviceBound: true, boundDeviceIds: ["node-1"], privateSessionsIsolated: true,
      },
      {
        centerId: "center-ent", tenantId: "t-ent", projectId: "proj-ops",
        allowedRepoRemotes: [], memberRole: "REVIEWER",
        memberStatus: "ACTIVE", deviceBound: false, boundDeviceIds: [], privateSessionsIsolated: true,
      },
    ]

    await mountInteractive(
      <I18nextProvider i18n={i18n}>
        <ProjectBindingDialog
          open
          onOpenChange={() => {}}
          centerId="center-ent"
          tenantId="t-ent"
          defaultWorkspacePath="/work/alpha"
          onListAuthorizedProjects={async () => authorized}
          onFetchBindingSpec={async () => authorized[0]}
          onBindProject={async () => ({ bound: true })}
        />
      </I18nextProvider>,
      async ({ doc }) => {
        await new Promise((r) => setTimeout(r, 20))
        expect(doc.querySelector('[data-testid="project-binding-authorized-list"]')).not.toBeNull()
        const alphaBtn = doc.querySelector('[data-testid="project-binding-authorized-item-proj-alpha"]')
        expect(alphaBtn).not.toBeNull()
        expect(alphaBtn?.textContent).toContain("proj-alpha")
        expect(alphaBtn?.textContent).toContain("MEMBER")

        await clickNode(alphaBtn)
        const input = doc.querySelector('[data-testid="project-binding-project-id"]') as HTMLInputElement | null
        expect(input?.value).toBe("proj-alpha")
        expect(doc.querySelector('[data-testid="project-binding-spec-preview"]')?.textContent).toContain("center-ent")
      },
    )
  })

  test("T12 & T13 Render Surfaces: LeftSidebar remote-only 中心 badge, CenterFleetTab separation + enrollNode, MultiCenterProfileBar & CenterLedgerPane honest states", () => {
    const wsA: SessionSnapshot = { workspace: "C:\\work\\center-a\\app", workspaceName: "app", sourceType: "center", mode: "standard", busy: false, configured: true, provider: "", protocol: "", model: "", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] }
    const wsB: SessionSnapshot = { ...wsA, workspace: "C:\\work\\center-b\\app", sourceType: "center" }
    const wsLocal: SessionSnapshot = { ...wsA, workspace: "C:\\work\\personal\\app", sourceType: "local" }

    const bindings = [
      createProjectBindingEntry({ centerId: "center-a", centerName: "Center A", tenantId: "t-a", projectId: "proj-app", workspacePath: wsA.workspace }),
      createProjectBindingEntry({ centerId: "center-b", centerName: "Center B", tenantId: "t-b", projectId: "proj-app", workspacePath: wsB.workspace }),
    ]
    expect(isRemoteBoundWorkspace(wsA, bindings)).toBe(true)
    expect(isRemoteBoundWorkspace(wsB, bindings)).toBe(true)
    expect(isRemoteBoundWorkspace(wsLocal, bindings)).toBe(false)

    const sidebarHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <LeftSidebar
            open
            onToggleOpen={() => {}}
            brandSlot={<span>AI4J</span>}
            brandMarkOnly={<span>A</span>}
            navPage="workbench"
            onSelectNav={() => {}}
            pluginMainPanels={[]}
            workspaceName="app"
            workspacePath={wsB.workspace}
            workspaces={[wsA, wsB, wsLocal]}
            sessions={[]}
            activeSessionId={null}
            activeSessionBusy={false}
            activePendingApprovalCount={0}
            activePendingQuestionCount={0}
            projectBindings={bindings}
            centerConnectivity={{ "center-a": "disconnected", "center-b": "connected" }}
            connected
            onNewSession={() => {}}
            onRefresh={() => {}}
            onSwitchWorkspace={() => {}}
            onOpenCreateWorkspace={() => {}}
            onRemoveWorkspace={async () => {}}
            onResumeSession={() => {}}
            onRenameSession={async () => {}}
            onPinSession={async () => {}}
            onArchiveSession={async () => {}}
            onAutoTitleSession={async () => {}}
            onDeleteSession={async () => {}}
            onCopySessionId={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    const remoteBadgeCount = (sidebarHtml.match(/data-testid="sidebar-remote-center-badge"/g) ?? []).length
    expect(remoteBadgeCount).toBe(1) // Only Center B is online.
    expect(sidebarHtml).toContain('data-workspace-remote="false"')
    const offlineCount = (sidebarHtml.match(/data-testid="sidebar-center-disconnected"/g) ?? []).length
    expect(offlineCount).toBe(1) // ONLY Center A!

    // MultiCenterProfileBar shows honest disconnected status with zero local fallback
    const barHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <MultiCenterProfileBar
          profiles={[
            { id: "center-a", name: "Center A", baseUrl: "https://a.test", basePath: "/api/harness" },
            { id: "center-b", name: "Center B", baseUrl: "https://b.test", basePath: "/api/harness" },
          ]}
          activeProfileId="center-a"
          connectivityByCenter={{ "center-a": "disconnected", "center-b": "connected" }}
          onSelectProfile={() => {}}
          onOpenBindDialog={() => {}}
        />
      </I18nextProvider>,
    )
    expect(barHtml).toContain('data-testid="multi-center-disconnected-pill"')
    expect(barHtml).toContain('data-connectivity="connected"')

    // CenterFleetTab shows device-vs-member separation notice & enrollNode form
    const fleetHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <CenterFleetTab
          nodes={[]}
          busyAction={null}
          hideLocalMesh
          onRefreshNodes={() => {}}
          onIssueInvite={async () => null}
          onEnrollNode={async () => null}
          onApproveNode={async () => null}
          onDrainNode={async () => {}}
          onRevokeNode={async () => {}}
          onToast={() => {}}
        />
      </I18nextProvider>,
    )
    expect(fleetHtml).toContain('data-testid="center-fleet-separation-notice"')
    expect(fleetHtml).toContain('data-testid="center-fleet-enroll-card"')

    // CenterLedgerPane excludes private sessions & shows honest disconnected / revoked states
    const tree = buildWorkBlockerTree(
      [{ workId: "w1", scopeKey: "proj-app", title: "Team Work", status: "ACTIVE" }],
      [
        { taskId: "t-team", workId: "w1", scopeKey: "proj-app", title: "Shared Team Task", status: "ACTIVE" },
        { taskId: "t-private", workId: "w1", scopeKey: "proj-app", title: "Secret Private Session", status: "ACTIVE", metadata: { private: true, scope: "personal" } },
      ],
      [],
      null,
    )
    const ledgerProps = {
      blockerTree: tree, loadedTaskCount: 2, loadedPages: 1, hasMoreTasks: false, loadingPage: false,
      projectKey: "proj-app", scopeFilter: "proj-app", statusFilter: "", selectedTask: null, selectedTaskExecs: [],
      agenda: null, busyAction: null, onScopeChange: () => {}, onStatusChange: () => {}, onApplyFilters: () => {},
      onSelectTask: () => {}, onLoadMoreTasks: () => {}, onSendSteer: async () => {},
      onApproveSubmission: async () => {}, onRequestChanges: async () => {}, onAnswerEscalation: async () => {},
    }
    const teamHtml = renderToStaticMarkup(<I18nextProvider i18n={i18n}><CenterLedgerPane {...ledgerProps} /></I18nextProvider>)
    expect(teamHtml).toContain("Shared Team Task")
    expect(teamHtml).not.toContain("Secret Private Session")

    const disconnectedHtml = renderToStaticMarkup(<I18nextProvider i18n={i18n}><CenterLedgerPane {...ledgerProps} centerConnectivity="disconnected" /></I18nextProvider>)
    expect(disconnectedHtml).toContain('data-testid="center-ledger-disconnected"')
    expect(disconnectedHtml).not.toContain("Shared Team Task")

    const revokedHtml = renderToStaticMarkup(<I18nextProvider i18n={i18n}><CenterLedgerPane {...ledgerProps} accessRevoked={{ code: "MEMBER_NOT_ACTIVE", purgedCount: 3 }} /></I18nextProvider>)
    expect(revokedHtml).toContain('data-testid="center-ledger-revoked"')
    expect(revokedHtml).not.toContain("Shared Team Task")
  })

  test("B1/B2/B3/B4 & P1-P3 regressions: LeftSidebar daemon binding fetch + refresh event, HttpStatusError 409 rawBody + real daemon bind, blank projectId remote isolation, per-center scopeFilter, and quiet header", async () => {
    // B4: blank projectId with non-empty centerId MUST stay remote:: and NEVER collide with local::
    const blankA = buildProjectScopeKey({ centerId: "center-a", tenantId: "tenant-a", projectId: "", workspacePath: "" })
    const blankB = buildProjectScopeKey({ centerId: "center-b", tenantId: "tenant-b", projectId: "", workspacePath: "" })
    const blankLocal = buildProjectScopeKey({ workspacePath: "" })
    expect(blankA).toBe("remote::center-a::tenant-a::_default_::")
    expect(blankB).toBe("remote::center-b::tenant-b::_default_::")
    expect(blankLocal).toBe("local::")
    expect(new Set([blankA, blankB, blankLocal]).size).toBe(3)

    // B2: parseLocalLedgerChoiceError parses HttpStatusError.rawBody JSON string on 409
    const httpErr = new HttpStatusError(
      409,
      "Local ledger choice required",
      JSON.stringify({
        code: "LOCAL_LEDGER_CHOICE_REQUIRED",
        hasLocalLedger: true,
        workspacePath: "C:/work/personal/app",
        detectedMarkers: [".harness"],
        choices: ["KEEP_PERSONAL", "PICK_ANOTHER_DIR", "MIGRATE_PLANNED"],
      }),
    )
    const parsedConflict = parseLocalLedgerChoiceError(httpErr)
    expect(parsedConflict).not.toBeNull()
    expect(parsedConflict?.code).toBe("LOCAL_LEDGER_CHOICE_REQUIRED")
    expect(parsedConflict?.hasLocalLedger).toBe(true)
    expect(parsedConflict?.choices).toEqual(["KEEP_PERSONAL", "PICK_ANOTHER_DIR", "MIGRATE_PLANNED"])

    // B1: LeftSidebar auto-fetches GET /harness/center/bindings via daemonClient and refreshes on ai4j:center-bindings-updated
    let bindingFetchCount = 0
    let centerAOnline = false
    const fakeDaemon = {
      request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
        if (method === "GET" && path === "/harness/center/bindings") {
          bindingFetchCount++
          return {
            bindings: [
              { scopeKey: "remote::center-a::t-a::proj-app::c:/work/center-a/app", centerId: "center-a", centerName: "Center A", tenantId: "t-a", projectId: "proj-app", workspacePath: "C:/work/center-a/app", authority: "REMOTE_CENTER_REQUIRED", centerReachable: centerAOnline },
              { scopeKey: "remote::center-b::t-b::proj-app::c:/work/center-b/app", centerId: "center-b", centerName: "Center B", tenantId: "t-b", projectId: "proj-app", workspacePath: "C:/work/center-b/app", authority: "REMOTE_CENTER_REQUIRED", centerReachable: true },
            ],
            connectivity: {
              "center-a": { centerId: "center-a", reachable: centerAOnline },
              "center-b": { centerId: "center-b", reachable: true },
            },
          } as unknown as T
        }
        if (method === "POST" && path === "/harness/center/bindings/bind") {
          const payload = body as Record<string, unknown>
          if (!payload.localLedgerResolution) throw httpErr
          return { bound: true, migrationPlanned: payload.localLedgerResolution === "MIGRATE_PLANNED", localLedgerPreserved: true } as unknown as T
        }
        return {} as T
      },
    }
    const wsA: SessionSnapshot = { workspace: "C:/work/center-a/app", workspaceName: "app", sourceType: "center", mode: "standard", busy: false, configured: true, provider: "", protocol: "", model: "", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] }
    const wsB: SessionSnapshot = { ...wsA, workspace: "C:/work/center-b/app" }
    const wsLocal: SessionSnapshot = { ...wsA, workspace: "C:/work/personal/app", sourceType: "local" }

    await mountInteractive(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <LeftSidebar
            open onToggleOpen={() => {}} brandSlot={<span>AI4J</span>} brandMarkOnly={<span>A</span>}
            navPage="workbench" onSelectNav={() => {}} pluginMainPanels={[]}
            workspaceName="app" workspacePath={wsB.workspace} workspaces={[wsA, wsB, wsLocal]}
            sessions={[]} activeSessionId={null} activeSessionBusy={false}
            activePendingApprovalCount={0} activePendingQuestionCount={0}
            daemonClient={fakeDaemon} connected
            onNewSession={() => {}} onRefresh={() => {}} onSwitchWorkspace={() => {}}
            onOpenCreateWorkspace={() => {}} onRemoveWorkspace={async () => {}}
            onResumeSession={() => {}} onRenameSession={async () => {}}
            onPinSession={async () => {}} onArchiveSession={async () => {}}
            onAutoTitleSession={async () => {}} onDeleteSession={async () => {}} onCopySessionId={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
      async ({ doc }) => {
        await act(async () => { await Promise.resolve() })
        expect(bindingFetchCount).toBeGreaterThanOrEqual(1)
        expect(doc.querySelectorAll('[data-testid="sidebar-remote-center-badge"]').length).toBe(1)
        expect(doc.querySelectorAll('[data-testid="sidebar-center-disconnected"]').length).toBe(1)
        expect(doc.querySelectorAll('[data-testid="sidebar-workspace-qualifier"]').length).toBe(3)

        // Dispatch ai4j:center-bindings-updated with Center A now back online -> disconnected pill disappears
        centerAOnline = true
        await act(async () => {
          emitCenterBindingsUpdated()
          await Promise.resolve()
        })
        expect(bindingFetchCount).toBeGreaterThanOrEqual(2)
        expect(doc.querySelectorAll('[data-testid="sidebar-remote-center-badge"]').length).toBe(2)
        expect(doc.querySelectorAll('[data-testid="sidebar-center-disconnected"]').length).toBe(0)
      },
    )

    // B2 + B4 + P1: CenterOpsPanel invokes real daemonClient.request("POST", "/harness/center/bindings/bind"), isolates scopeFilter per center & marks SSE disconnected on disconnect
    const bindRequests: Array<Record<string, unknown>> = []
    const checks: string[] = []
    let failCenterA = false
    const origFetch = globalThis.fetch
    globalThis.fetch = (async (input: RequestInfo | URL) => {
      const url = String(input)
      if (failCenterA && url.startsWith("https://a.test")) {
        throw new TypeError("Failed to fetch")
      }
      if (url.includes("/binding-spec")) {
        checks.push(url)
        if (!url.includes("/projects/proj-app/")) return jsonResp({ errorCode: "MEMBER_NOT_ACTIVE" }, 403)
        return jsonResp({ centerId: "hub-default", tenantId: "t-a", projectId: "proj-app", memberStatus: "ACTIVE",
          allowedRepoRemotes: ["https://git.test/app"], repoFingerprint: "latest", boundDeviceIds: [] })
      }
      if (url.includes("/projects?")) return jsonResp({ projects: [] })
      if (url.includes("/auth/methods")) return jsonResp({ methods: [{ providerId: "local", displayName: "Local", authMode: "LOCAL_SINGLE_OWNER", loginSupported: true, logoutSupported: true, tokenRevocationSupported: true, directorySupported: false, multiTenantSupported: true, loginFields: [], metadata: {} }], multiTenant: true, minEdgeProtocolVersion: 1, currentEdgeProtocolVersion: 1 })
      if (url.includes("/auth/me")) return jsonResp({ principalId: "human:admin", tenantId: url.startsWith("https://b.test/") ? "t-b" : "t-a", displayName: "Admin", roles: ["ADMIN"] })
      if (url.includes("/works") || url.includes("/tasks") || url.includes("/executions")) return jsonResp({ items: [], nextCursor: null, hasMore: false })
      if (url.includes("/agenda")) return jsonResp({ actorId: "human:admin", awaitingRuling: [], answeredPendingFollowUp: [] })
      if (url.includes("/nodes")) return jsonResp([])
      if (url.includes("/events/ticket")) return jsonResp({ ticket: "sse-1" })
      return jsonResp({})
    }) as typeof fetch
    const opsDaemon = {
      request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
        if (method === "POST" && path === "/harness/center/bindings/bind") {
          bindRequests.push(body as Record<string, unknown>)
          if (!(body as Record<string, unknown>).localLedgerResolution) throw httpErr
          return { bound: true, migrationPlanned: true, localLedgerPreserved: true } as unknown as T
        }
        return {} as T
      },
    }
    try {
      await mountInteractive(
        <I18nextProvider i18n={i18n}>
          <CenterOpsPanel
            daemonClient={opsDaemon}
            workspacePath="C:/work/personal/app"
            initialProfiles={[
              { id: "center-a", name: "Center A", baseUrl: "https://a.test", basePath: "/api/harness", tenantId: "t-a", accessToken: "tok-a" },
              { id: "center-b", name: "Center B", baseUrl: "https://b.test", basePath: "/api/harness", tenantId: "t-b", accessToken: "tok-b" },
            ]}
            onToast={() => {}}
          />
        </I18nextProvider>,
        async ({ doc }) => {
          const waitForScope = async (tenant: string) => {
            const deadline = Date.now() + 3000
            while (Date.now() < deadline) {
              const principal = doc.querySelector('[data-testid="center-auth-principal"]')
              const scope = doc.querySelector(`[placeholder="${i18n.t("center.ledger.scopePlaceholder")}"]`)
              if (principal?.textContent?.includes(tenant) && scope) return scope
              await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)) })
            }
            throw new Error(`Timed out waiting for the signed-in scope filter for ${tenant}`)
          }
          // B4: Set scopeFilter in Center A, switch to Center B -> Center B starts clean (no Center A scope leak)
          await changeInput(await waitForScope("t-a"), "alpha-only")
          expect((await waitForScope("t-a")).value).toBe("alpha-only")
          await clickNode(doc.querySelector('[data-testid="multi-center-pill-center-b"]'))
          expect((await waitForScope("t-b")).value).toBe("")
          await clickNode(doc.querySelector('[data-testid="multi-center-pill-center-a"]'))
          expect((await waitForScope("t-a")).value).toBe("alpha-only")

          // B2: Open binding dialog, submit -> hits real daemonClient.request and surfaces 409 conflict
          await clickNode(doc.querySelector('[data-testid="multi-center-open-bind"]'))
          await changeInput(doc.querySelector('[data-testid="project-binding-project-id"]'), "not-authorized")
          await clickNode(doc.querySelector('[data-testid="project-binding-submit"]'))
          expect(bindRequests).toHaveLength(0)
          expect(doc.querySelector('[data-testid="project-binding-error"]')?.textContent).toContain(i18n.t("centerW08.binding.accessDenied"))
          await changeInput(doc.querySelector('[data-testid="project-binding-project-id"]'), "proj-app")
          await clickNode(doc.querySelector('[data-testid="project-binding-submit"]'))
          expect(bindRequests.length).toBe(1)
          expect(checks[1]).toBe("https://a.test/api/harness/projects/proj-app/binding-spec?tenantId=t-a")
          expect(bindRequests[0]).toMatchObject({ centerId: "center-a", tenantId: "t-a", projectId: "proj-app",
            centerName: "Center A", allowedRepoRemotes: ["https://git.test/app"], repoFingerprint: "latest" })
          expect(bindRequests[0]).not.toHaveProperty("bearerToken")
          expect(doc.querySelector('[data-testid="project-binding-local-ledger-conflict"]')).not.toBeNull()

          // Select MIGRATE_PLANNED and confirm -> submits second real daemon call
          const migRadio = doc.querySelector('[data-testid="project-binding-choice-MIGRATE_PLANNED"]')?.querySelector("input") ?? null
          await changeInput(migRadio, "MIGRATE_PLANNED")
          await clickNode(doc.querySelector('[data-testid="project-binding-submit"]'))
          expect(bindRequests.length).toBe(2)
          expect(bindRequests[1].localLedgerResolution).toBe("MIGRATE_PLANNED")
          expect(checks).toHaveLength(3)

          // P1: When Center A disconnects on refresh, ledger shows disconnected state AND SSE badge is NOT connected
          failCenterA = true
          await clickNode(doc.querySelector('[data-testid="center-refresh-btn"]'))
          await act(async () => { await new Promise((r) => setTimeout(r, 15)) })
          expect(doc.querySelector('[data-testid="center-ledger-disconnected"]')).not.toBeNull()
          const sseText = doc.querySelector('[data-testid="center-sse-badge"]')?.textContent ?? ""
          expect(sseText).not.toContain(i18n.t("center.sse.connected"))
          expect(sseText).toContain(i18n.t("center.sse.disconnected"))
        },
      )
    } finally {
      globalThis.fetch = origFetch
    }

    // P3: CenterAuthShell hides duplicate profile <select> when showMultiBar && principal
    const authHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <CenterAuthShell
          profiles={[
            { id: "center-a", name: "Center A", baseUrl: "https://a.test", basePath: "/api/harness" },
            { id: "center-b", name: "Center B", baseUrl: "https://b.test", basePath: "/api/harness" },
          ]}
          activeProfile={{ id: "center-a", name: "Center A", baseUrl: "https://a.test", basePath: "/api/harness" }}
          discovery={null}
          principal={{ principalId: "human:admin", tenantId: "t-a", displayName: "Admin", roles: ["ADMIN"] }}
          onSelectProfile={() => {}}
          onSaveProfile={() => {}}
          onDiscover={() => {}}
          onLogin={() => {}}
        />
      </I18nextProvider>,
    )
    expect(authHtml).toContain('data-testid="multi-center-profile-bar"')
    expect(authHtml).not.toContain("<select")

    // B3: WebHostedHubShell clears inline theme vars on live toggle & P2 solid danger revoke CTA
    const hubSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/WebHostedHubShell.tsx"), "utf8")
    expect(hubSrc).toContain('root.style.removeProperty("--ai4j-surface-0")')
    expect(hubSrc).toContain('root.style.removeProperty("--ai4j-text-primary")')
    expect(CENTER_BINDINGS_UPDATED_EVENT).toBe("ai4j:center-bindings-updated")
    const memberPanelSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/members/ProjectMemberPanel.tsx"), "utf8")
    expect(memberPanelSrc).toContain("bg-[var(--radix-red-solid)] text-white hover:bg-[var(--radix-red-solid-hover)]")
  })

  test("F1/F2/F3 closeout-reviewer regressions: ProjectMemberPanel keeps mount/focus/state across typing & clearing, and CenterOpsPanel syncs connectivity & purge-cache to daemon", async () => {
    const connectivityCalls: Array<Record<string, unknown>> = []
    const purgeCalls: Array<Record<string, unknown>> = []
    const memberFetchPaths: string[] = []
    let mode: "ok" | "offline" | "revoked" = "ok"
    const origFetch = globalThis.fetch
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      const method = init?.method || "GET"
      if (mode === "offline" && url.startsWith("https://a.test")) {
        throw new TypeError("Failed to fetch")
      }
      if (url.includes("/auth/methods")) return jsonResp({ methods: [{ providerId: "local", displayName: "Local", authMode: "LOCAL_SINGLE_OWNER", loginSupported: true, logoutSupported: true, tokenRevocationSupported: true, directorySupported: false, multiTenantSupported: true, loginFields: [], metadata: {} }], multiTenant: true, minEdgeProtocolVersion: 1, currentEdgeProtocolVersion: 1 })
      if (url.includes("/auth/me")) return jsonResp({ principalId: "human:admin", tenantId: "t-a", displayName: "Admin", roles: ["ADMIN"] })
      if (url.includes("/projects/") && url.includes("/invites") && method === "POST") {
        return jsonResp({ invite: { inviteId: "inv-keep", tenantId: "t-a", projectId: "default", role: "MEMBER", status: "PENDING", expiresAtEpochMs: Date.now() + 3600_000 }, token: "tok-keep-me", expiresAtEpochMs: Date.now() + 3600_000 })
      }
      if (url.includes("/projects/") && url.includes("/members")) {
        memberFetchPaths.push(url)
        if (mode === "revoked") return jsonResp({ errorCode: "MEMBER_NOT_ACTIVE", message: "Member revoked" }, 403)
        return jsonResp({ tenantId: "t-a", projectId: "default", count: 0, members: [], privateSessionsIsolated: true })
      }
      if (mode === "revoked" && (url.includes("/works") || url.includes("/tasks") || url.includes("/executions"))) {
        return jsonResp({ errorCode: "MEMBER_NOT_ACTIVE", message: "Member revoked" }, 403)
      }
      if (url.includes("/works") || url.includes("/tasks") || url.includes("/executions")) return jsonResp({ items: [], nextCursor: null, hasMore: false })
      if (url.includes("/agenda")) return jsonResp({ actorId: "human:admin", awaitingRuling: [], answeredPendingFollowUp: [] })
      if (url.includes("/nodes")) return jsonResp([])
      if (url.includes("/events/ticket")) return jsonResp({ ticket: "sse-1" })
      return jsonResp({})
    }) as typeof fetch
    const syncDaemon = {
      request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
        if (method === "POST" && path === "/harness/center/connectivity") {
          connectivityCalls.push(body as Record<string, unknown>)
          return { ok: true } as unknown as T
        }
        if (method === "POST" && path === "/harness/center/bindings/purge-cache") {
          purgeCalls.push(body as Record<string, unknown>)
          return { ok: true, purged: true } as unknown as T
        }
        return {} as T
      },
    }
    let bindingEventsFired = 0
    const onBindingEvent = () => { bindingEventsFired++ }
    try {
      await mountInteractive(
        <I18nextProvider i18n={i18n}>
          <CenterOpsPanel
            daemonClient={syncDaemon}
            workspacePath="C:/work/center-a/app"
            initialProfiles={[
              { id: "center-a", name: "Center A", baseUrl: "https://a.test", basePath: "/api/harness", tenantId: "t-a", accessToken: "tok-a" },
            ]}
            onToast={() => {}}
          />
        </I18nextProvider>,
        async ({ doc }) => {
          window.addEventListener(CENTER_BINDINGS_UPDATED_EVENT, onBindingEvent)
          await act(async () => { await new Promise((r) => setTimeout(r, 15)) })
          // Initial connect synced reachable: true to daemon
          expect(connectivityCalls.some((c) => c.centerId === "center-a" && c.reachable === true)).toBe(true)

          // F2: Switch to Members tab, issue invite, then clear & type multi-char projectId without unmounting or losing state
          await clickNode(doc.querySelector('[data-testid="center-subtab-members"]'))
          await act(async () => { await new Promise((r) => setTimeout(r, 15)) })
          expect(memberFetchPaths.length).toBe(1)
          await clickNode(doc.querySelector('[data-testid="project-member-create-invite"]'))
          expect(doc.querySelector('[data-testid="project-member-issued-token"]')).not.toBeNull()

          const projectInputBefore = doc.querySelector('[data-testid="project-member-project-input"]') as HTMLInputElement | null
          expect(projectInputBefore).not.toBeNull()
          // Clearing input MUST stay "" (no snap back to "default") and keep same mounted DOM node & issuedInvite
          await changeInput(projectInputBefore, "")
          const projectInputAfterClear = doc.querySelector('[data-testid="project-member-project-input"]') as HTMLInputElement | null
          expect(projectInputAfterClear).toBe(projectInputBefore)
          expect(projectInputAfterClear?.value).toBe("")
          expect(doc.querySelector('[data-testid="project-member-issued-token"]')).not.toBeNull()

          // Typing multi-character projectId MUST NOT remount or fire per-keystroke GET /members
          await changeInput(projectInputAfterClear, "p")
          await changeInput(projectInputAfterClear, "pr")
          await changeInput(projectInputAfterClear, "proj-beta")
          const projectInputAfterType = doc.querySelector('[data-testid="project-member-project-input"]') as HTMLInputElement | null
          expect(projectInputAfterType).toBe(projectInputBefore)
          expect(projectInputAfterType?.value).toBe("proj-beta")
          expect(doc.querySelector('[data-testid="project-member-issued-token"]')).not.toBeNull()
          expect(memberFetchPaths.length).toBe(1) // zero keystroke spam!

          // Explicit Refresh triggers intentional GET /projects/proj-beta/members
          await clickNode(doc.querySelector('[data-testid="project-member-refresh"]'))
          expect(memberFetchPaths.length).toBe(2)
          expect(memberFetchPaths[1]).toContain("/projects/proj-beta/members")

          // F3 (purge-cache): 403 MEMBER_NOT_ACTIVE in ProjectMemberPanel purges daemon cache too
          mode = "revoked"
          await clickNode(doc.querySelector('[data-testid="project-member-refresh"]'))
          await act(async () => { await new Promise((r) => setTimeout(r, 15)) })
          expect(doc.querySelector('[data-testid="project-member-revoked-notice"]')).not.toBeNull()
          expect(purgeCalls.some((p) => p.centerId === "center-a" && p.projectId === "proj-beta" && p.errorCode === "MEMBER_NOT_ACTIVE" && p.httpStatus === 403)).toBe(true)

          // F3 (connectivity): Center A disconnects on refresh -> syncs POST /harness/center/connectivity { reachable: false } & emits bindings update
          const eventsBeforeDisconnect = bindingEventsFired
          mode = "offline"
          await clickNode(doc.querySelector('[data-testid="center-refresh-btn"]'))
          await act(async () => { await new Promise((r) => setTimeout(r, 20)) })
          expect(connectivityCalls.some((c) => c.centerId === "center-a" && c.reachable === false)).toBe(true)
          expect(bindingEventsFired).toBeGreaterThan(eventsBeforeDisconnect)

          window.removeEventListener(CENTER_BINDINGS_UPDATED_EVENT, onBindingEvent)
        },
      )
    } finally {
      globalThis.fetch = origFetch
    }
  })

  test("Craft & i18n guardrails: 1:1 zh/en W08 locale parity, Graphite tokens only in new member components, zero Sparkles/transition-all", () => {
    expect(collectLeafKeys(centerW08Zh as Record<string, unknown>)).toEqual(
      collectLeafKeys(centerW08En as Record<string, unknown>),
    )
    const newFiles = [
      "components/control-plane/members/MultiCenterProfileBar.tsx",
      "components/control-plane/members/ProjectBindingDialog.tsx",
      "components/control-plane/members/ProjectMemberPanel.tsx",
    ]
    for (const rel of newFiles) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      expect(src, rel).not.toContain("Sparkles")
      expect(src, rel).not.toContain("transition-all")
      expect(src, rel).not.toMatch(/\b(?:bg|text|border|ring)-(?:zinc|slate|gray|blue|rose|emerald|amber|purple|violet)-\d/)
    }
  })
})
