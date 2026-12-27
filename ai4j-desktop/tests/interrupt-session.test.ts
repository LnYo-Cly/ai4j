import { expect, test } from "bun:test"
import { interruptionForSession } from "../src/lib/interruptedTurn"

test("interrupted turn is only visible in its own session, including stale click checks", () => {
  const marker = { sessionId: "alpha", turnId: "turn-one", userText: "resume old task", stepCount: 1, interruptedAtMs: 1 }
  expect(interruptionForSession("alpha", marker)).toBe(marker)
  expect(interruptionForSession("beta", marker)).toBeNull()
  expect(interruptionForSession(null, marker)).toBeNull()
  expect(interruptionForSession("alpha", { ...marker, sessionId: "" })).toBeNull()
  expect(interruptionForSession("alpha", undefined)).toBeNull()
})
