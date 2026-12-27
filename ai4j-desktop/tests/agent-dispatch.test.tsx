import { expect, test } from "bun:test"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import i18n from "../src/i18n"
import { AgentDispatchGroup } from "../src/components/workbench/AgentDispatchGroup"
import { segmentAssistantTimeline } from "../src/components/workbench/AgentLoopFoldBlock"

function assignment(verb: string, name: string) {
  return { kind: "tool" as const, id: name, tool: { id: name, verb, arguments: JSON.stringify({ name, agentId: name }),
    status: "success" as const, rawOutput: '{"status":"running"}', target: "", durationMs: 0, summary: "" } }
}

test("group adjacent dispatches but never merge across tools, replies or steering", () => {
  const a = assignment("Worker", "Edge")
  const b = assignment("SubAgent", "Hub")
  const segments = segmentAssistantTimeline([a, b, assignment("WorkerWait", "poll"), a,
    { kind: "text", id: "reply", text: "ok" }, b, { kind: "steer", id: "user", text: "stop" }, a])
  expect(segments.map(s => s.kind)).toEqual(["dispatch", "segment", "dispatch", "segment", "dispatch", "steer", "dispatch"])
  expect(segments[0]).toMatchObject({ kind: "dispatch", tools: [a.tool, b.tool] })
})

test("collapsed group surfaces failed assignments and keeps prompts private", () => {
  const first = assignment("harness_dispatch_worker", "Edge").tool
  const second = { ...assignment("subagent_fork", "Hub").tool, status: "error" as const, arguments: '{"name":"Hub","task":"hidden instructions"}' }
  const html = renderToStaticMarkup(<I18nextProvider i18n={i18n}><AgentDispatchGroup tools={[first,second]} renderDetail={() => "detail"} /></I18nextProvider>)
  expect(html).toContain("Edge")
  expect(html).toContain("Hub")
  expect(html).toMatch(/失败|failed/)
  expect(html).toContain('aria-expanded="false"')
  expect(html).not.toContain("hidden instructions")
})

test("synchronous worker rework_required/verifyFailed counts as failure instead of started", () => {
  const running = assignment("harness_dispatch_worker", "Edge").tool
  const rework = {
    ...assignment("harness_dispatch_worker", "Coder").tool,
    status: "success" as const,
    rawOutput: JSON.stringify({ status: "rework_required", verifyFailed: true, needsRework: true, taskId: "task_x" }),
  }
  const html = renderToStaticMarkup(<I18nextProvider i18n={i18n}><AgentDispatchGroup tools={[running, rework]} renderDetail={() => "detail"} /></I18nextProvider>)
  expect(html).toContain("Edge")
  expect(html).toContain("Coder")
  expect(html).toMatch(/1 项失败|1 failed/)
  expect(html).toContain("text-destructive")
})
