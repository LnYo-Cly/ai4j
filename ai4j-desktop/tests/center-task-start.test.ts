import { expect, test } from "bun:test"
import { HarnessCenterClient } from "../src/api/centerClient"

test("Hub start queues one execution and leaves activation to the claim even on retry", async () => {
  const paths: string[] = []
  const hub = new HarnessCenterClient({
    baseUrl: "http://localhost", accessToken: "fixture", tenantId: "example",
    fetchImpl: (async (url, init) => {
      paths.push(new URL(String(url)).pathname)
      expect(init?.method).toBe("POST")
      expect(JSON.parse(String(init?.body))).toEqual({ taskId: "task" })
      if (paths.length === 1) return Response.json({ error: "Blocked", errorCode: "DEPENDENCY_BLOCKED" }, { status: 409 })
      return Response.json({ execution: { executionId: "ex", status: "READY" } })
    }) as typeof fetch,
  })
  await expect(hub.startTask("task")).rejects.toThrow()
  expect((await hub.startTask("task")).execution.status).toBe("READY")
  expect(paths).toEqual(["/api/harness/executions", "/api/harness/executions"])
})
