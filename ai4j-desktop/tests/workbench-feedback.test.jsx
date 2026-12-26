import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { ToolCallCard } from "../src/components/ai/AgentBlocks"
import { DesktopNotificationRow } from "../src/components/settings/DesktopNotificationRow"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"

test("collapsed Harness calls resolve CLI verbs without echoing raw tool identifiers", () => {
  for (const [verb, target, args, expected] of [
    ["HarnessTask", "harness_task_manage", { taskId: "task_2120" }, "task_2120"],
    ["Worker", "harness_dispatch_worker", { agentId: "acp-coder" }, "acp-coder"],
    ["WorkerWait", "harness_worker_wait", { activityIds: ["a", "b"] }, "2"],
    ["HarnessFact", "harness_fact_record", {}, ""],
  ]) {
    const tool = { id: verb, verb, target, arguments: JSON.stringify(args), summary: target }
    for (const rawName of [undefined, target]) {
      const html = renderToStaticMarkup(<ToolCallCard tool={{ ...tool, rawName }} />)
      expect(html).not.toContain(target)
      if (expected) expect(html).toContain(expected)
    }
  }
})

test("denied web permission blocks web delivery but preserves native app preferences", () => {
  const original = Object.getOwnPropertyDescriptor(globalThis, "Notification")
  try {
    Object.defineProperty(globalThis, "Notification", { configurable: true, value: { permission: "denied" } })
    const row = () => renderToStaticMarkup(<DesktopNotificationRow enabled onToggle={() => {}} />)
    setTauriBridgeForTests(null)
    expect(row()).toContain('role="status"')
    expect(row()).not.toContain('role="switch"')
    setTauriBridgeForTests({ invoke: async () => true })
    expect(row()).toContain('aria-checked="true"')
  } finally {
    resetTauriBridgeForTests()
    if (original) Object.defineProperty(globalThis, "Notification", original)
    else delete globalThis.Notification
  }
})
