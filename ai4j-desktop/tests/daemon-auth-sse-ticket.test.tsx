import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { act } from "react"
import { createRoot } from "react-dom/client"
import { DesktopDaemonClient } from "@/api/client"
import { invokeGetDaemonSessionToken, syncLocalDaemonTokenHandshake } from "@/api/hostLifecycleClient"
import { readDefaultDaemonConfig } from "@/api/http"
import { approveAndCompleteTaskAsOwner, rejectTaskForRework } from "@/api/icebergClient"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "@/lib/tauriBridge"
import { SandboxPluginFrame } from "@/slots/SandboxPluginFrame"
import { sandboxIframeLru } from "@/slots/sandboxLru"

const origWindow = globalThis.window
const origDocument = globalThis.document
const origFetch = globalThis.fetch
const origDomGlobals = {
  Element: globalThis.Element,
  HTMLElement: globalThis.HTMLElement,
  HTMLIFrameElement: globalThis.HTMLIFrameElement,
  Node: globalThis.Node,
  getComputedStyle: globalThis.getComputedStyle,
  IS_REACT_ACT_ENVIRONMENT: (globalThis as Record<string, unknown>).IS_REACT_ACT_ENVIRONMENT,
}

function makeSseResponse(frames: string[]): Response {
  const enc = new TextEncoder()
  const stream = new ReadableStream<Uint8Array>({
    start(ctrl) {
      for (const f of frames) ctrl.enqueue(enc.encode(f))
      ctrl.close()
    },
  })
  return new Response(stream, {
    status: 200,
    headers: { "content-type": "text/event-stream; charset=UTF-8" },
  })
}

function makeMockWindow(bootstrap?: Record<string, unknown>, initialStorage: Record<string, string> = {}) {
  const storage = new Map<string, string>(Object.entries(initialStorage))
  return {
    __AI4J_BOOTSTRAP__: bootstrap,
    localStorage: {
      getItem: (k: string) => (storage.has(k) ? storage.get(k)! : null),
      setItem: (k: string, v: string) => { storage.set(k, String(v)) },
      removeItem: (k: string) => { storage.delete(k) },
      snapshot: () => Object.fromEntries(storage.entries()),
    },
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
  }
}

afterEach(() => {
  resetTauriBridgeForTests()
  sandboxIframeLru.reset()
  globalThis.window = origWindow
  globalThis.document = origDocument
  globalThis.fetch = origFetch
  Object.assign(globalThis, origDomGlobals)
})

function installIframeTestDom(bootstrap?: Record<string, unknown>) {
  const storage = new Map<string, string>()
  const makeNode = (nodeType: number, nodeName: string, ownerDocument: Record<string, unknown>, ns?: string) => {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const node: Record<string, unknown> = {
      nodeType, nodeName, tagName: nodeType === 1 ? nodeName : undefined, namespaceURI: ns, ownerDocument, parentNode: null,
      childNodes: [] as Record<string, unknown>[],
      style: { setProperty(p: string, v: string) { (this as Record<string, unknown>)[p] = v }, removeProperty(p: string) { delete (this as Record<string, unknown>)[p] } },
      get className() { return attrs.get("class") ?? "" },
      set className(v: string) { attrs.set("class", String(v)) },
      get firstChild() { return (this.childNodes as Record<string, unknown>[])[0] ?? null },
      get textContent(): string { return this.nodeType === 3 ? String(this.nodeValue ?? "") : (this.childNodes as { textContent: string }[]).map((c) => c.textContent).join("") },
      set textContent(v: string) { this.childNodes = []; if (v) (this.appendChild as (c: unknown) => unknown)((ownerDocument.createTextNode as (t: string) => unknown)(String(v))) },
      appendChild(child: Record<string, unknown>) {
        if (child.parentNode) (child.parentNode as { removeChild: (c: unknown) => void }).removeChild(child)
        child.parentNode = this; (this.childNodes as Record<string, unknown>[]).push(child); return child
      },
      insertBefore(child: Record<string, unknown>, ref: Record<string, unknown> | null) {
        if (!ref) return (this.appendChild as (c: unknown) => unknown)(child)
        if (child.parentNode) (child.parentNode as { removeChild: (c: unknown) => void }).removeChild(child)
        const kids = this.childNodes as Record<string, unknown>[]; const idx = kids.indexOf(ref)
        child.parentNode = this; if (idx < 0) kids.push(child); else kids.splice(idx, 0, child); return child
      },
      removeChild(child: Record<string, unknown>) {
        const kids = this.childNodes as Record<string, unknown>[]; const idx = kids.indexOf(child)
        if (idx >= 0) kids.splice(idx, 1); child.parentNode = null; return child
      },
      setAttribute(name: string, val: string) { attrs.set(name, String(val)) },
      setAttributeNS(_ns: string | null, name: string, val: string) { attrs.set(name, String(val)) },
      getAttribute(name: string) { return attrs.has(name) ? attrs.get(name)! : null },
      removeAttribute(name: string) { attrs.delete(name) },
      hasAttribute(name: string) { return attrs.has(name) },
      addEventListener(type: string, fn: (ev: unknown) => void) { let s = listeners.get(type); if (!s) { s = new Set(); listeners.set(type, s) } s.add(fn) },
      removeEventListener(type: string, fn: (ev: unknown) => void) { listeners.get(type)?.delete(fn) },
      querySelector(selector: string) {
        const m = selector.match(/^\[data-testid="([^"]+)"\]$/)
        let found: Record<string, unknown> | null = null
        const walk = (n: Record<string, unknown>) => {
          if (found) return
          if (n.nodeType === 1 && m && (n.getAttribute as (k: string) => string | null)("data-testid") === m[1]) { found = n; return }
          for (const c of (n.childNodes as Record<string, unknown>[])) walk(c)
        }
        walk(this); return found
      },
    }
    return node
  }
  const doc: Record<string, unknown> = {
    nodeType: 9, nodeName: "#document", activeElement: null,
    createElement(tag: string) { return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml") },
    createElementNS(ns: string, tag: string) { return makeNode(1, tag, doc, ns) },
    createTextNode(text: string) { const n = makeNode(3, "#text", doc); n.nodeValue = String(text); return n },
    createComment(text: string) { const n = makeNode(8, "#comment", doc); n.nodeValue = String(text); return n },
    addEventListener() {}, removeEventListener() {},
  }
  const html = makeNode(1, "HTML", doc)
  const body = makeNode(1, "BODY", doc)
  ;(html.appendChild as (c: unknown) => void)(body)
  doc.documentElement = html; doc.body = body; doc.querySelector = body.querySelector
  const win: Record<string, unknown> = {
    __AI4J_BOOTSTRAP__: bootstrap,
    document: doc,
    localStorage: {
      getItem: (k: string) => (storage.has(k) ? storage.get(k)! : null),
      setItem: (k: string, v: string) => { storage.set(k, String(v)) },
      removeItem: (k: string) => { storage.delete(k) },
    },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3 },
    Element: Object, HTMLElement: Object, HTMLIFrameElement: class {},
    addEventListener() {}, removeEventListener() {},
    getComputedStyle: () => ({ getPropertyValue: () => "" }),
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
  }
  doc.defaultView = win
  Object.assign(globalThis, {
    window: win, document: doc, Element: win.Element, HTMLElement: win.HTMLElement,
    HTMLIFrameElement: win.HTMLIFrameElement, Node: win.Node, getComputedStyle: win.getComputedStyle,
    IS_REACT_ACT_ENVIRONMENT: true,
  })
  return { doc, body, win }
}

describe("P0 Guardrail #3 + D2: Dual runtime auth (HttpOnly cookie + Tauri IPC closure) & SSE tickets", () => {
  test("DesktopDaemonClient and http.ts NEVER read window.__AI4J_BOOTSTRAP__.token", () => {
    const mockWin = makeMockWindow({ baseUrl: "/api", authMode: "cookie", token: "injected-attacker-token" })
    globalThis.window = mockWin as unknown as Window & typeof globalThis

    const defaults = readDefaultDaemonConfig()
    expect(defaults.token).toBe("")
    expect(defaults.authMode).toBe("cookie")

    const client = new DesktopDaemonClient()
    expect(client.getAuthToken()).toBe("")
    expect(client.getAuthMode()).toBe("cookie")

    // Static check: production client.ts & http.ts must not reference boot.token / __AI4J_BOOTSTRAP__.token
    const apiDir = resolve(import.meta.dir, "../src/api")
    const clientSrc = readFileSync(resolve(apiDir, "client.ts"), "utf8")
    const httpSrc = readFileSync(resolve(apiDir, "http.ts"), "utf8")
    expect(clientSrc).not.toMatch(/boot\.token|__AI4J_BOOTSTRAP__\.token|readWindowBootstrap\(\)\.token/)
    expect(httpSrc).not.toMatch(/boot\.token|__AI4J_BOOTSTRAP__\.token/)
  })

  test("Web-hosted cookie mode sends credentials:include without Authorization header and uses /events/ticket for SSE", async () => {
    const mockWin = makeMockWindow({ baseUrl: "/api", authMode: "cookie" })
    globalThis.window = mockWin as unknown as Window & typeof globalThis

    const calls: Array<{ url: string; method: string; headers: Record<string, string>; credentials?: RequestCredentials }> = []
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      calls.push({
        url,
        method: init?.method || "GET",
        headers: (init?.headers as Record<string, string>) || {},
        credentials: init?.credentials,
      })
      if (url.includes("/events/ticket")) {
        return new Response(JSON.stringify({ ok: true, ticket: "ai4j_sse_cookie_ticket_1", ttlSeconds: 20 }), {
          status: 200,
          headers: { "content-type": "application/json" },
        })
      }
      if (url.includes("/event")) {
        return makeSseResponse([`id: 1\nevent: ready\ndata: {"ok":true}\n\n`])
      }
      return new Response(JSON.stringify({ ok: true }), {
        status: 200,
        headers: { "content-type": "application/json" },
      })
    }) as typeof fetch

    const client = new DesktopDaemonClient()
    client.setWorkspace("/repo/app")
    await client.request("GET", "/config")
    expect(calls[0].credentials).toBe("include")
    expect(calls[0].headers.Authorization).toBeUndefined()

    const received: string[] = []
    const stop = client.subscribeEvents((ev) => {
      received.push(ev.event)
      stop()
    })
    await new Promise((r) => setTimeout(r, 40))
    stop()

    const ticketCall = calls.find((c) => c.url.includes("/events/ticket"))
    const sseCall = calls.find((c) => c.url.includes("/event?"))
    expect(ticketCall).toBeDefined()
    expect(ticketCall?.method).toBe("POST")
    expect(ticketCall?.credentials).toBe("include")
    expect(sseCall).toBeDefined()
    expect(sseCall?.url).toContain("ticket=ai4j_sse_cookie_ticket_1")
    expect(sseCall?.url).not.toContain("token=")
    expect(sseCall?.credentials).toBe("include")
    expect(received).toContain("ready")
  })

  test("Tauri IPC mode stores session token strictly in private WeakMap closure (never window/localStorage/enumerable) and never puts ?token= in SSE URL", async () => {
    const mockWin = makeMockWindow()
    globalThis.window = mockWin as unknown as Window & typeof globalThis

    const tauriSecret = "tauri-ipc-private-session-secret-xyz987"
    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd) => {
        if (cmd === "get_daemon_session_token") {
          return {
            url: "http://127.0.0.1:18444",
            port: 18444,
            running: true,
            ready: true,
            authToken: tauriSecret,
            authMode: "tauri",
            lifecycleMode: "desktop_managed",
          } as never
        }
        if (cmd === "discover_standalone_daemon_lock") {
          return { found: false, alive: false, healthy: false } as never
        }
        throw new Error(`Unexpected IPC cmd: ${cmd}`)
      },
    })

    const calls: Array<{ url: string; method: string; headers: Record<string, string> }> = []
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      calls.push({ url, method: init?.method || "GET", headers: (init?.headers as Record<string, string>) || {} })
      if (url.includes("/events/ticket")) {
        return new Response(JSON.stringify({ ok: true, ticket: "ai4j_sse_tauri_ticket_2", ttlSeconds: 20 }), {
          status: 200,
          headers: { "content-type": "application/json" },
        })
      }
      if (url.includes("/event")) {
        return makeSseResponse([`id: 2\nevent: ready\ndata: {"ok":true}\n\n`])
      }
      return new Response(JSON.stringify({ ok: true }), {
        status: 200,
        headers: { "content-type": "application/json" },
      })
    }) as typeof fetch

    const sessionInfo = await invokeGetDaemonSessionToken()
    expect(sessionInfo?.authToken).toBe(tauriSecret)

    const client = new DesktopDaemonClient()
    await syncLocalDaemonTokenHandshake(client)

    expect(client.getAuthMode()).toBe("tauri")
    expect(client.getAuthToken()).toBe(tauriSecret)
    // Token MUST NOT leak onto enumerable instance fields, JSON serialization, window, or localStorage
    expect(JSON.stringify(client)).not.toContain(tauriSecret)
    expect(Object.keys(client)).not.toContain("token")
    expect(Object.keys(client)).not.toContain("defaultToken")
    expect(JSON.stringify(mockWin.localStorage.snapshot())).not.toContain(tauriSecret)
    expect(JSON.stringify(mockWin.__AI4J_BOOTSTRAP__ ?? {})).not.toContain(tauriSecret)

    const stop = client.subscribeEvents(() => { stop() })
    await new Promise((r) => setTimeout(r, 40))
    stop()

    const ticketCall = calls.find((c) => c.url.includes("/events/ticket"))
    const sseCall = calls.find((c) => !c.url.includes("/events/ticket") && c.url.includes("/event"))
    expect(ticketCall?.headers.Authorization).toBe(`Bearer ${tauriSecret}`)
    expect(sseCall?.url).toContain("ticket=ai4j_sse_tauri_ticket_2")
    expect(sseCall?.url).not.toContain("token=")
    expect(sseCall?.url).not.toContain(tauriSecret)
  })

  test("Governance client methods omit spoofed actor=human:owner from wire payloads", async () => {
    const bodies: Array<{ path: string; body: Record<string, unknown> }> = []
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      const parsed = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : {}
      bodies.push({ path: url, body: parsed })
      return new Response(
        JSON.stringify({
          consent: { approved: true },
          review: { verdict: "APPROVED" },
          task: { taskId: "t1", status: "DONE" },
          deliveryCertificate: { certificateId: "c1", issuedAtEpochMs: 1, verified: true },
        }),
        { status: 200, headers: { "content-type": "application/json" } },
      )
    }) as typeof fetch

    const client = new DesktopDaemonClient("http://127.0.0.1:18555", "owner-tok")
    await client.submitExecutionReview({ submissionId: "sub-1", verdict: "APPROVED", actor: "human:owner" })
    await approveAndCompleteTaskAsOwner(client, {
      taskId: "t1",
      submissionId: "sub-1",
      submissionDigest: "sha256:aaa",
      rationale: "Looks good",
    })
    await rejectTaskForRework(client, {
      taskId: "t1",
      submissionId: "sub-1",
      submissionDigest: "sha256:aaa",
      reason: "Needs tests",
    })

    expect(bodies.length).toBeGreaterThanOrEqual(5)
    for (const entry of bodies) {
      expect("actor" in entry.body).toBe(false)
    }
  })

  test("B-02: SandboxPluginFrame mints short-lived plugin-scoped assetTicket before setting iframe src in BOTH Cookie and Tauri modes (never ?token=)", async () => {
    // 1. Web-hosted HttpOnly Cookie mode
    const dom = installIframeTestDom({ baseUrl: "/api", authMode: "cookie" })
    const calls: Array<{ url: string; method: string; headers: Record<string, string>; credentials?: RequestCredentials }> = []
    let resolveTicket!: (res: Response) => void
    globalThis.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      calls.push({
        url,
        method: init?.method || "GET",
        headers: (init?.headers as Record<string, string>) || {},
        credentials: init?.credentials,
      })
      return new Promise<Response>((r) => { resolveTicket = r })
    }) as typeof fetch

    const cookieClient = new DesktopDaemonClient()
    const host = (dom.doc.createElement as (t: string) => unknown)("div") as HTMLElement
    ;(dom.body.appendChild as (c: unknown) => void)(host)
    const root = createRoot(host)
    try {
      await act(async () => {
        root.render(
          <SandboxPluginFrame
            pluginId="demo-plugin"
            slotId="rightdock.tab:demo"
            title="Demo Plugin"
            entryUrl="/api/plugins/demo-plugin/assets/panel.html?token=leaked-tok&tab=1"
            updatedAt={1700000123}
            daemonClient={cookieClient}
          />,
        )
      })
      const iframeBefore = (dom.body.querySelector as (s: string) => Record<string, unknown> | null)('[data-testid="sandbox-plugin-iframe"]')
      expect(iframeBefore).not.toBeNull()
      // MUST NOT set src before assetTicket resolves (prevents 401 flash in opaque-origin iframe)
      expect((iframeBefore?.getAttribute as (k: string) => string | null)("src")).toBeNull()
      expect(calls.length).toBe(1)
      expect(calls[0].method).toBe("POST")
      expect(calls[0].url).toBe("/api/plugins/demo-plugin/asset-ticket")
      expect(calls[0].credentials).toBe("include")
      expect(calls[0].headers.Authorization).toBeUndefined()

      await act(async () => {
        resolveTicket(new Response(JSON.stringify({ ok: true, pluginId: "demo-plugin", assetTicket: "ai4j_pat_cookie_123", ttlSeconds: 60 }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }))
        await Promise.resolve()
      })

      const iframeAfter = (dom.body.querySelector as (s: string) => Record<string, unknown> | null)('[data-testid="sandbox-plugin-iframe"]')
      const cookieSrc = (iframeAfter?.getAttribute as (k: string) => string | null)("src") || ""
      expect(cookieSrc).toBe("/api/plugins/demo-plugin/assets/panel.html?tab=1&v=1700000123&assetTicket=ai4j_pat_cookie_123")
      expect(cookieSrc).not.toContain("token=")
      expect(cookieSrc).not.toContain("leaked-tok")
      expect((iframeAfter?.getAttribute as (k: string) => string | null)("sandbox")).toBe("allow-scripts")
    } finally {
      await act(async () => { root.unmount() })
    }

    // 2. Tauri Desktop IPC bearer mode: uses Authorization header for ticket minting, NEVER puts bearer token into iframe src
    const tauriCalls: Array<{ url: string; method: string; headers: Record<string, string> }> = []
    const tauriSecret = "tauri-long-lived-secret-never-in-iframe-url"
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      tauriCalls.push({ url, method: init?.method || "GET", headers: (init?.headers as Record<string, string>) || {} })
      if (url.includes("/plugins/tauri-plugin/asset-ticket")) {
        return new Response(JSON.stringify({ ok: true, pluginId: "tauri-plugin", assetTicket: "ai4j_pat_tauri_456", ttlSeconds: 60 }), {
          status: 200,
          headers: { "content-type": "application/json" },
        })
      }
      return new Response(JSON.stringify({ ok: false }), { status: 401 })
    }) as typeof fetch

    const tauriClient = new DesktopDaemonClient("http://127.0.0.1:18444", tauriSecret)
    const issued = await tauriClient.issuePluginAssetTicket("tauri-plugin")
    expect(issued?.assetTicket).toBe("ai4j_pat_tauri_456")
    expect(tauriCalls[0].headers.Authorization).toBe(`Bearer ${tauriSecret}`)

    const host2 = (dom.doc.createElement as (t: string) => unknown)("div") as HTMLElement
    ;(dom.body.appendChild as (c: unknown) => void)(host2)
    const root2 = createRoot(host2)
    try {
      await act(async () => {
        root2.render(
          <SandboxPluginFrame
            pluginId="tauri-plugin"
            slotId="rightdock.tab:tauri-plugin"
            title="Tauri Plugin"
            entryUrl={tauriClient.resolvePluginAssetUrl("/api/plugins/tauri-plugin/assets/index.html")}
            updatedAt={42}
          />,
        )
        await Promise.resolve()
      })
      const iframeTauri = (dom.body.querySelector as (s: string) => Record<string, unknown> | null)('[data-testid="sandbox-plugin-iframe"]')
      const tauriSrc = (iframeTauri?.getAttribute as (k: string) => string | null)("src") || ""
      expect(tauriSrc).toBe("http://127.0.0.1:18444/plugins/tauri-plugin/assets/index.html?v=42&assetTicket=ai4j_pat_tauri_456")
      expect(tauriSrc).not.toContain(tauriSecret)
      expect(tauriSrc).not.toContain("token=")
    } finally {
      await act(async () => { root2.unmount() })
    }

    // 3. Failed ticket request shows retry fallback and NEVER sets unticketed or ?token= iframe src
    const host3 = (dom.doc.createElement as (t: string) => unknown)("div") as HTMLElement
    ;(dom.body.appendChild as (c: unknown) => void)(host3)
    const root3 = createRoot(host3)
    try {
      await act(async () => {
        root3.render(
          <SandboxPluginFrame
            pluginId="denied-plugin"
            slotId="rightdock.tab:denied-plugin"
            title="Denied Plugin"
            entryUrl="http://127.0.0.1:18444/plugins/denied-plugin/assets/index.html"
          />,
        )
        await Promise.resolve()
      })
      expect((dom.body.querySelector as (s: string) => Record<string, unknown> | null)('[data-testid="sandbox-plugin-ticket-error"]')).not.toBeNull()
      expect((dom.body.querySelector as (s: string) => Record<string, unknown> | null)('[data-testid="sandbox-plugin-iframe"]')).toBeNull()
    } finally {
      await act(async () => { root3.unmount() })
    }
  })
})
