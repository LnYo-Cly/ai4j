import { LocalTaskClient } from "./client/localTaskClient.js"
import { testRender } from "@opentui/solid"
import { expect, test } from "bun:test"
import { App } from "./App.js"
import { makeFakeAppHarness } from "./knowledgeTestHarness.js"
import { runTaskCommand } from "./commands/taskCommand.js"
import { TuiCenterClient } from "./client/centerClient.js"

test("the composer routes task actions without sending a conversation turn", async () => {
  const { client } = makeFakeAppHarness()
  const titles: string[] = []
  client.tasks = new LocalTaskClient(async () => { throw new Error("unexpected action") })
  client.tasks.createHarnessTask = async (title) => {
    titles.push(title)
    return { task: { taskId: "delivery", status: "PLANNED" } }
  }
  const frame = await testRender(() => <App client={client} />, { width: 128, height: 36 })
  try {
    await Bun.sleep(50)
    frame.mockInput.typeText("/task local create Keep Case")
    await Bun.sleep(30)
    frame.mockInput.pressEnter()
    await Bun.sleep(70)
    await frame.renderOnce()
    expect(titles).toEqual(["Keep Case"])
    expect(frame.captureCharFrame()).toContain("PLANNED delivery")
    await expect(runTaskCommand("/task hub create project Remote", client)).rejects.toThrow("Connect to hub")
    expect(titles).toHaveLength(1)
  } finally {
    frame.renderer.destroy()
  }
})

test("Hub submission preserves the execution and a refused review never signs consent", async () => {
  const calls: string[] = []
  const hub = new TuiCenterClient({
    baseUrl: "http://localhost", accessToken: "fixture", tenantId: "example",
    fetchImpl: (async (url, init) => {
      calls.push(String(url))
      if (String(url).includes("/executions?")) return Response.json({ items: [{ taskId: "task/1", executionId: "ex", status: "SUCCEEDED" }] })
      if (String(url).endsWith("/evidence")) return Response.json({ evidence: { evidenceId: "proof" } })
      if (String(url).endsWith("/reviews")) return Response.json({ error: "Denied", errorCode: "AUTH_SELF_REVIEW_DENIED" }, { status: 403 })
      expect(JSON.parse(String(init?.body))).toEqual({ executionId: "ex", evidenceIds: ["proof"], completionClaim: "All tests passed" })
      return Response.json({ submission: { submissionId: "sub", submissionDigest: "digest" } })
    }) as typeof fetch,
  })
  expect(await runTaskCommand("/task hub submit task/1 ex result.log All tests passed", undefined, hub)).toContain("sub · digest")
  await expect(runTaskCommand("/task hub review sub Looks good", undefined, hub)).rejects.toThrow()
  expect(calls.map(url => new URL(url).pathname)).toEqual(["/api/harness/executions", "/api/harness/evidence", "/api/harness/tasks/task%2F1/submit", "/api/harness/submissions/sub/reviews"])
})

test("a queued edge cannot be submitted and acceptance is a separate explicit check", async () => {
  const calls: string[] = []
  const hub = new TuiCenterClient({
    baseUrl: "http://localhost", accessToken: "fixture", tenantId: "example",
    fetchImpl: (async (url, init) => {
      const path = new URL(String(url)).pathname
      calls.push(path)
      if (path.endsWith("/executions")) return Response.json({ items: [{ taskId: "task", executionId: "ex", status: "READY" }] })
      if (path.endsWith("/bind")) {
        expect(JSON.parse(String(init?.body))).toEqual({ ownerPrincipalId: "alice" })
      } else {
        expect(JSON.parse(String(init?.body))).toEqual({
          submissionDigest: "digest", status: "PASS", checkId: "health", summary: "Readiness verified",
        })
      }
      return Response.json({})
    }) as typeof fetch,
  })
  await expect(runTaskCommand("/task hub submit task ex result.log Done", undefined, hub)).rejects.toThrow("READY")
  await runTaskCommand("/task hub bind delivery edge alice", undefined, hub)
  await runTaskCommand("/task hub accept sub digest health PASS Readiness verified", undefined, hub)
  expect(calls).toEqual(["/api/harness/executions", "/api/harness/projects/delivery/devices/edge/bind", "/api/harness/submissions/sub/acceptances"])
})

test("Hub start queues one execution and leaves activation to the claim even on retry", async () => {
  const paths: string[] = []
  const hub = new TuiCenterClient({
    baseUrl: "http://localhost", accessToken: "fixture", tenantId: "example",
    fetchImpl: (async (url, init) => {
      paths.push(new URL(String(url)).pathname)
      expect(init?.method).toBe("POST")
      expect(JSON.parse(String(init?.body))).toEqual({ taskId: "task" })
      if (paths.length === 1) return Response.json({ error: "Blocked", errorCode: "DEPENDENCY_BLOCKED" }, { status: 409 })
      return Response.json({ execution: { executionId: "ex", status: "READY" } })
    }) as typeof fetch,
  })
  await expect(runTaskCommand("/task hub start task", undefined, hub)).rejects.toThrow()
  expect(await runTaskCommand("/task hub start task", undefined, hub)).toBe("READY ex · task")
  expect(paths).toEqual(["/api/harness/executions", "/api/harness/executions"])
})
