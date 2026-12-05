import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import {
  fetchInboundA2aStatus,
  startInboundA2aServer,
  stopInboundA2aServer,
} from "../src/api/a2aClient"
import { A2aInboundServerCard } from "../src/components/control-plane/A2aInboundServerCard"

test("a2aClient routes status, start, and stop requests to /a2a/server/*", async () => {
  const calls = []
  const transport = {
    async request(method, path, body) {
      calls.push({ method, path, body })
      return { running: path.endsWith("/start"), protocol: "a2a/1.0" }
    },
  }

  await fetchInboundA2aStatus(transport)
  await startInboundA2aServer(transport, { port: 0, name: "StudioPeer", token: "tok-1", authMode: "bearer" })
  await stopInboundA2aServer(transport)

  expect(calls.map((c) => `${c.method} ${c.path}`)).toEqual([
    "GET /a2a/server/status",
    "POST /a2a/server/start",
    "POST /a2a/server/stop",
  ])
  expect(calls[1].body).toEqual({ port: 0, name: "StudioPeer", token: "tok-1", authMode: "bearer" })
})

test("A2aInboundServerCard renders stopped and running A2A 1.0 server states with AgentCard URL and skills", () => {
  const stoppedHtml = renderToStaticMarkup(
    <A2aInboundServerCard
      status={{ running: false, protocol: "a2a/1.0", name: "ai4j-studio-demo" }}
      busyAction={null}
      onStart={async () => {}}
      onStop={async () => {}}
    />,
  )
  expect(stoppedHtml).toContain("a2a-inbound-card")
  expect(stoppedHtml).toContain("a2a-inbound-start-btn")
  expect(stoppedHtml).toContain("a2a/1.0")

  const runningHtml = renderToStaticMarkup(
    <A2aInboundServerCard
      status={{
        running: true,
        protocol: "a2a/1.0",
        name: "ai4j-studio-demo",
        port: 19421,
        baseUrl: "http://localhost:19421",
        agentCardUrl: "http://localhost:19421/.well-known/agent-card.json",
        authMode: "bearer",
        authConfigured: true,
        requestCount: 3,
        skills: [
          { id: "workspace-assistant", name: "workspace-assistant", description: "Workspace Q&A" },
          { id: "team-orchestration", name: "team-orchestration", description: "Team runs" },
        ],
      }}
      busyAction={null}
      onStart={async () => {}}
      onStop={async () => {}}
    />,
  )
  expect(runningHtml).toContain("a2a-inbound-stop-btn")
  expect(runningHtml).toContain("http://localhost:19421/.well-known/agent-card.json")
  expect(runningHtml).toContain("workspace-assistant")
  expect(runningHtml).toContain("team-orchestration")
  expect(runningHtml).toContain("bearer")
})
