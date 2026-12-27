import { expect, test } from "bun:test"
import { readJsonObjectFields, tryParseJsonObject } from "../src/lib/toolParsers"

const KEYS = ["status", "ok", "verifyFailed", "needsRework", "async", "name", "workerName"]

test("reads top-level scalars of a complete object exactly like JSON.parse", () => {
  const object = {
    status: "rework_required", ok: false, verifyFailed: true, needsRework: true, async: false,
    name: 'Edge "quoted"\n\tline', count: -12.5e2, missing: null, output: "tail",
    verifyResult: { status: "failed" }, items: [{ status: "failed" }],
  }
  expect(readJsonObjectFields(JSON.stringify(object), [...KEYS, "count", "missing"])).toEqual({
    status: "rework_required", ok: false, verifyFailed: true, needsRework: true, async: false,
    name: 'Edge "quoted"\n\tline', count: -12.5e2, missing: null,
  })
})

test("keeps members serialized before a truncation point and drops the cut one", () => {
  const full = JSON.stringify({ status: "rework_required", verifyFailed: true, output: "x".repeat(5000), verifyResult: { status: "failed" } })
  const clipped = full.slice(0, 3986) + "\n...(truncated)"
  expect(tryParseJsonObject(clipped)).toBeNull()
  expect(readJsonObjectFields(clipped, KEYS)).toEqual({ status: "rework_required", verifyFailed: true })
})

test("never reports nested members or text inside strings", () => {
  const raw = '{"output":"log said \\"status\\":\\"failed\\"","verifyResult":{"status":"failed"},"items":[{"status":"failed"}]}'
  expect(readJsonObjectFields(raw, KEYS)).toEqual({})
})

test("decodes unicode escapes", () => {
  expect(readJsonObjectFields('{"name":"\\u4e2d\\u6587"}', KEYS)).toEqual({ name: "中文" })
})

test("drops a member whose own value is cut and ignores input that is not an object", () => {
  expect(readJsonObjectFields('{"status":"rework_req', KEYS)).toEqual({})
  expect(readJsonObjectFields('{"ok":tru', KEYS)).toEqual({})
  expect(readJsonObjectFields('[{"status":"failed"}]', KEYS)).toEqual({})
  expect(readJsonObjectFields("plain text", KEYS)).toEqual({})
  expect(readJsonObjectFields(undefined, KEYS)).toEqual({})
})
