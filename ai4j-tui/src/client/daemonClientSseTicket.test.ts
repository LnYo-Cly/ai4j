import { afterEach, describe, expect, test } from "bun:test"
import { DaemonBackendClient } from "./daemonClient.js"

const origFetch = globalThis.fetch

function makeSseStream(frames: string[]): Response {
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

afterEach(() => {
  globalThis.fetch = origFetch
})

describe("OpenTUI DaemonBackendClient SSE ticket & server-side actor derivation", () => {
  test("requests short-lived /events/ticket instead of placing ?token= in SSE URL and omits spoofed actor in governance calls", async () => {
    const calls: Array<{ url: string; method: string; headers: Record<string, string>; body?: string }> = []
    const secretToken = "tui-owner-token-never-in-sse-url"

    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      calls.push({
        url,
        method: init?.method || "GET",
        headers: (init?.headers as Record<string, string>) || {},
        body: typeof init?.body === "string" ? init.body : undefined,
      })
      if (url.endsWith("/health")) {
        return new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "content-type": "application/json" } })
      }
      if (url.endsWith("/initialize")) {
        return new Response(JSON.stringify({ workspaceName: "demo", presets: [], session: {} }), {
          status: 200,
          headers: { "content-type": "application/json" },
        })
      }
      if (url.endsWith("/events/ticket")) {
        return new Response(JSON.stringify({ ok: true, ticket: "ai4j_sse_tui_ticket_1", ttlSeconds: 20 }), {
          status: 200,
          headers: { "content-type": "application/json" },
        })
      }
      if (url.includes("/event?")) {
        return makeSseStream([`event: ready\ndata: {"ok":true}\n\n`])
      }
      return new Response(JSON.stringify({ ok: true }), { status: 200, headers: { "content-type": "application/json" } })
    }) as typeof fetch

    const client = new DaemonBackendClient({
      workspace: "/repo/tui-demo",
      attachUrl: "http://127.0.0.1:18777",
      attachToken: secretToken,
    })

    const events: string[] = []
    client.onEvent((ev) => events.push(ev.event))

    await client.connect()
    await Bun.sleep(40)
    await client.approveAndCompleteHarnessTask("task-1", "sub-1", "sha256:123")
    await client.reworkHarnessSubmission("sub-1")
    await client.disconnect()

    const ticketCall = calls.find((c) => c.url.endsWith("/events/ticket"))
    const sseCall = calls.find((c) => c.url.includes("/event?"))
    expect(ticketCall).toBeDefined()
    expect(ticketCall?.method).toBe("POST")
    expect(ticketCall?.headers.Authorization).toBe(`Bearer ${secretToken}`)
    expect(sseCall).toBeDefined()
    expect(sseCall?.url).toContain("ticket=ai4j_sse_tui_ticket_1")
    expect(sseCall?.url).not.toContain("token=")
    expect(sseCall?.url).not.toContain(secretToken)
    expect(events).toContain("ready")

    const govCalls = calls.filter(
      (c) =>
        c.url.endsWith("/harness/review/submit") ||
        c.url.endsWith("/harness/consent/sign") ||
        c.url.endsWith("/harness/task/complete"),
    )
    expect(govCalls.length).toBe(4)
    for (const c of govCalls) {
      const parsed = JSON.parse(c.body || "{}") as Record<string, unknown>
      expect("actor" in parsed).toBe(false)
    }
  })
})
