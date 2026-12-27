import { PermissionDropdownButton } from "../src/components/ai/ComposerParts"
import { SettingsSidebar } from "../src/components/settings/SettingsSidebar"
import { Switch } from "../src/components/ui/switch"
import { localizeSettingsField } from "../src/i18n/settingsSchema"
import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { AgentLoopFoldBlock } from "../src/components/workbench/AgentLoopFoldBlock"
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

const call = (id, command, status = "success", verb = "bash") => ({
  id, kind: "tool", tool: { id, verb, target: command, status, rawOutput: "detail-output", durationMs: 1 },
})
const renderLoop = (steps, processMode, props) =>
  renderToStaticMarkup(<AgentLoopFoldBlock steps={steps} processMode={processMode} {...props} />)

test("each process density changes what is initially visible", () => {
  const steps = [call("a", "git show HEAD"), call("b", "git show HEAD~1")]
  expect(renderLoop(steps, "concise")).not.toContain("agent-loop-fold-body")
  expect(renderLoop(steps, "standard")).toContain('data-cluster="gitShow"')
  const detailed = renderLoop(steps, "detailed")
  expect(detailed).toContain("git show HEAD~1")
  expect(detailed).not.toContain("detail-output")
  expect(renderLoop(steps, "expanded")).toContain("detail-output")
  expect(renderLoop(steps, "expanded", { expanded: false })).not.toContain("agent-loop-fold-body")
})

test("waits and reads cluster separately, leaving errors, approvals and compound commands visible", () => {
  const wait = (id, status) => call(id, "harness_worker_wait", status, "WorkerWait")
  const steps = [
    wait("a"), wait("b"), call("c", "one", "success", "read"), call("d", "two", "success", "read"),
    call("e", "git show HEAD"), call("f", "git show HEAD && git add ."),
    wait("g"), wait("h", "awaiting_approval"), wait("i"), wait("j", "error"), wait("k"),
  ]
  const html = renderLoop(steps, "concise")
  expect(html.match(/data-cluster="wait"/g)).toHaveLength(1)
  expect(html.match(/data-cluster="explore"/g)).toHaveLength(1)
  expect(html).not.toContain('data-cluster="gitShow"')
  expect(html).toContain("git add .")
  expect(renderLoop([wait("a"), wait("b")], "standard", { renderPluginTool: () => <span>custom</span> })).not.toContain("exploration-group-toggle")
})

test("settings statuses are named and full access alone uses a warning icon", () => {
  const nav = renderToStaticMarkup(<SettingsSidebar width={208} activeId="general" searchQuery="" activeLocale="zh-CN"
    remoteStatus={{ enabled: true }} poolAlertCount={2} />)
  expect(nav).toContain("远程访问已启用")
  expect(nav).toContain("模型池有 2 条提醒")
  for (const mode of ["auto", "manual", "safe"]) {
    const trigger = renderToStaticMarkup(<PermissionDropdownButton approvalMode={mode} />)
    expect(trigger.includes("--ai4j-warning")).toBe(mode === "auto")
  }
  expect(renderToStaticMarkup(<Switch checked />)).toContain("bg-[var(--ai4j-accent)]")
  for (const locale of ["zh-CN", "en"]) {
    expect(localizeSettingsField(locale, "shell", "profile", "", "pwsh / cmd").description ?? "").toBe("")
    expect(localizeSettingsField(locale, "security", "piiMaskEnabled", "", "默认关闭").description).not.toMatch(/默认关闭|off by default/)
  }
})
