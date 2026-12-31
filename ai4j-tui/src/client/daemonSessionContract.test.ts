import { expect, test } from "bun:test"
import { DaemonBackendClient } from "./daemonClient.js"

test("session reads and resume preserve the workspace and surface failed resumes", async () => {
  const workspace = "/repo/订单 demo"
  const requests: Array<{ method: string; path: string; workspace: string | null; body: string }> = []
  const server = Bun.serve({
    hostname: "127.0.0.1",
    port: 0,
    async fetch(req) {
      const path = new URL(req.url).pathname
      if (path === "/health") return Response.json({ ok: true })
      if (path === "/initialize") return Response.json({ session: { workspace }, presets: [] })
      if (path === "/events/ticket") return Response.json({ ticket: "test-ticket" })
      if (path === "/event") return new Response(new ReadableStream(), { headers: { "Content-Type": "text/event-stream" } })

      const body = await req.text()
      requests.push({ method: req.method, path, workspace: req.headers.get("X-AI4J-Workspace-Utf8"), body })
      if (path === "/sessions") return Response.json({ sessions: [{ sessionId: "orders", summary: "Orders" }] })
      if (path === "/session/resume") {
        const { sessionId } = JSON.parse(body)
        if (!sessionId) return Response.json({ error: "sessionId is required" }, { status: 400 })
        return Response.json({ session: { workspace, sessionId }, turns: [{ text: "saved" }] })
      }
      if (path === "/session/trajectory") return Response.json({ entries: [{ kind: "user", preview: "saved" }] })
      return new Response(null, { status: 405 })
    },
  })
  const client = new DaemonBackendClient({ workspace, attachUrl: server.url.origin })
  try {
    await client.connect()
    expect(await client.listSessions()).toEqual([{ sessionId: "orders", summary: "Orders" }])
    expect(await client.resumeSession("orders")).toMatchObject({
      session: { workspace, sessionId: "orders" }, turns: [{ text: "saved" }],
    })
    await expect(client.resumeSession("")).rejects.toMatchObject({ status: 400, message: "sessionId is required" })
    expect((await client.getTrajectory()).entries).toMatchObject([{ kind: "user", preview: "saved" }])
    expect(requests.map(r => [r.method, r.path, r.body && JSON.parse(r.body)])).toEqual([
      ["GET", "/sessions", ""],
      ["POST", "/session/resume", { sessionId: "orders" }],
      ["POST", "/session/resume", { sessionId: "" }],
      ["GET", "/session/trajectory", ""],
    ])
    for (const req of requests) expect(req.workspace).toBe(encodeURIComponent(workspace))
  } finally {
    await client.disconnect()
    server.stop(true)
  }
})

