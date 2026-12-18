import { afterEach, describe, expect, test } from "bun:test"
import { dispatchOsNotification } from "../src/lib/osNotification"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"

describe("OS native notification bridge for high-priority blockers", () => {
  afterEach(() => resetTauriBridgeForTests())

  test("uses Tauri notification plugin channel when available", async () => {
    const invoked: Array<{ cmd: string; args?: Record<string, unknown> }> = []
    setTauriBridgeForTests({ invoke: async <T,>(cmd: string, args?: Record<string, unknown>) => { invoked.push({ cmd, args }); return true as T } })
    const res = await dispatchOsNotification({ title: "需要你处理 2 项", body: "EPOCH_FENCED · exec-1", onlyWhenHidden: true, documentHidden: false })
    expect(res.channel).toBe("tauri")
    expect(invoked[0]).toEqual({ cmd: "plugin:notification|notify", args: { title: "需要你处理 2 项", body: "EPOCH_FENCED · exec-1" } })
  })

  test("falls back to browser Notification only when hidden & permitted, and respects disabled toggle", async () => {
    setTauriBridgeForTests(null)
    const disabled = await dispatchOsNotification({ title: "x", body: "y", desktopEnabled: false })
    expect(disabled).toMatchObject({ channel: "skipped", reason: "disabled" })
    const unsupported = await dispatchOsNotification({ title: "x", body: "y", browserPermission: "unsupported", documentHidden: true })
    expect(unsupported).toMatchObject({ channel: "skipped", reason: "unsupported" })
    setTauriBridgeForTests({ invoke: async () => { throw new Error("plugin missing") } })
    const visible = await dispatchOsNotification({ title: "x", body: "y", browserPermission: "granted", documentHidden: false })
    expect(visible).toMatchObject({ channel: "skipped", reason: "visible" })
    const denied = await dispatchOsNotification({ title: "x", body: "y", browserPermission: "denied", documentHidden: true })
    expect(denied).toMatchObject({ channel: "skipped", reason: "permission" })
  })
})
