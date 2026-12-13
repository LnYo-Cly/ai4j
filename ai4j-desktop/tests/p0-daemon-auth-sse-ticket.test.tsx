import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { DesktopDaemonClient } from "@/api/client"
import { invokeGetDaemonSessionToken, syncLocalDaemonTokenHandshake } from "@/api/hostLifecycleClient"
import { readDefaultDaemonConfig } from "@/api/http"
import { approveAndCompleteTaskAsOwner, rejectTaskForRework } from "@/api/icebergClient"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "@/lib/tauriBridge"

const origWindow = globalThis.window
const origFetch = globalThis.fetch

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
  globalThis.window = origWindow
  globalThis.fetch = origFetch
})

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
})
