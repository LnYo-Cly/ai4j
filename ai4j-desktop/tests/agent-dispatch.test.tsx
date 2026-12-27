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

// TuiBridgeService.clipText cuts tool output at 4000 characters and appends a plain-text marker.
const clipText = (text: string, maxLen = 4000) => (text.length <= maxLen ? text : text.slice(0, maxLen - 14) + "\n...(truncated)")

function workerResult(status: "completed" | "rework_required") {
  const failed = status === "rework_required"
  return JSON.stringify({
    activityId: "act_7f3c", category: "worker", taskId: "task_x", executionId: "exe_1", runtimeInstanceId: "rt_1", runtimeType: "acp",
    status, submitted: false, verifyFailed: failed, needsRework: failed,
    ...(failed ? { reworkGuidance: "Verification gate failed; auto-submit blocked. Fix and re-dispatch: [EXIT 1] npm run build (1200ms) error TS2345" } : {}),
    evidenceId: "ev_1", evidenceIds: ["ev_1", "ev_2", "ev_3"], durationMs: 120000,
    output: "Worker final report. ".repeat(60) + (failed ? "" : 'Tool log quoted {"status":"failed"} inside a line.'),
    worktreePath: "/workspace/.worktrees/task_x", worktreeBranch: "task_x",
    gitDiffStat: " 9 files changed, 120 insertions(+), 8 deletions(-)",
    changedFiles: Array.from({ length: 9 }, (_, i) => `src/components/workbench/file-${i}.tsx`),
    verifyResult: { command: "npm run build", exitCode: failed ? 1 : 0, passed: !failed, durationMs: 1200, outputTail: "error TS2345: Argument of type. ".repeat(80) },
    ...(failed ? {} : { submission: { submissionId: "sub_1", status: "submitted" }, autoReview: { reviewId: "review_1", status: "changes_requested" } }),
  })
}

test("clipped synchronous rework_required result still counts as a failure", () => {
  const full = workerResult("rework_required")
  const clipped = clipText(full)
  expect(full.length).toBeGreaterThan(4000)
  expect(() => JSON.parse(clipped)).toThrow()
  const running = assignment("harness_dispatch_worker", "Edge").tool
  const rework = { ...assignment("harness_dispatch_worker", "Coder").tool, rawOutput: clipped }
  const html = renderToStaticMarkup(<I18nextProvider i18n={i18n}><AgentDispatchGroup tools={[running, rework]} renderDetail={() => "detail"} /></I18nextProvider>)
  expect(html).toContain("Coder")
  expect(html).toMatch(/1 项失败|1 failed/)
  expect(html).toContain("text-destructive")
})

test("clipped completed result with nested failure statuses is not reported as a failure", () => {
  const full = workerResult("completed")
  const clipped = clipText(full)
  expect(full.length).toBeGreaterThan(4000)
  expect(() => JSON.parse(clipped)).toThrow()
  const done = { ...assignment("harness_dispatch_worker", "Coder").tool, rawOutput: clipped }
  const html = renderToStaticMarkup(<I18nextProvider i18n={i18n}><AgentDispatchGroup tools={[done]} renderDetail={() => "detail"} /></I18nextProvider>)
  expect(html).toMatch(/已完成|Completed/)
  expect(html).not.toContain("text-destructive")
  expect(html).not.toMatch(/失败|failed/)
})
