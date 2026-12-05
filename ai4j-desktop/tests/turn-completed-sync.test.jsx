import { expect, test } from "bun:test"
import {
  applySessionTelemetry,
  computeFallbackTurnUsage,
  refreshPostCompactTelemetry,
  refreshPostTurnTelemetry,
} from "../src/lib/sessionSync"

function deferred() {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

const baseStats = {
  turns: 1,
  steps: 4,
  totalTokens: 10000,
  inputTokens: 8000,
  uncachedInputTokens: 3000,
  cacheReadTokens: 5000,
  outputTokens: 2000,
  tokensPerSec: 120,
  cacheHitPercent: 62,
  contextTokens: 10000,
  contextLimit: 128000,
  toolCalls: 2,
  errorCount: 0,
  byKind: {},
  toolBreakdown: {},
}

test("turn.completed refresh never reverts busy=false back to true when getSession returns a stale busy=true snapshot", async () => {
  const sessionReq = deferred()
  const trajectoryReq = deferred()

  const busyHistory = []
  let busy = true
  const setBusy = (next) => {
    busy = next
    busyHistory.push(next)
  }

  let trajectory = []
  let stats = baseStats
  let turns = [
    { id: "turn-1-u", role: "user", text: "diagnose error", timestamp: "17:15" },
    { id: "turn-1-a", role: "assistant", text: "done", streaming: false, timestamp: "17:16" },
  ]

  // 1. SSE turn.completed arrives -> busy becomes false, parallel telemetry refresh starts
  setBusy(false)
  const refreshPromise = refreshPostTurnTelemetry(
    {
      getSession: () => sessionReq.promise,
      getTrajectory: () => trajectoryReq.promise,
    },
    {
      assistantTurnId: "turn-1-a",
      hasDirectTurnUsage: false,
      startSnap: {
        totalTokens: 10000,
        inputTokens: 8000,
        uncachedInputTokens: 3000,
        cacheReadTokens: 5000,
        outputTokens: 2000,
        startedAtMs: 1000,
      },
      usageModel: "gpt-5.2-codex",
      usageProvider: "openai",
      usageDuration: 4200,
      setTrajectory: (entries) => {
        trajectory = entries
      },
      setStats: (next) => {
        stats = typeof next === "function" ? next(stats) : next
      },
      setTurns: (updater) => {
        turns = updater(turns)
      },
    },
  )

  // 2. getSession() captured a pre-idle snapshot (busy=true) before daemon finished cleanup
  sessionReq.resolve({
    sessionId: "s-1",
    busy: true,
    contextTokens: 67700,
    contextLimit: 128000,
    stats: { ...baseStats, totalTokens: 67700, inputTokens: 60000, outputTokens: 7700 },
  })

  // 3. SSE session.status arrives and confirms idle (busy=false) while trajectory is still in flight
  setBusy(false)

  // 4. Trajectory resolves last, completing Promise.all
  trajectoryReq.resolve({
    entries: [{ id: "e-1", kind: "assistant", title: "reply" }],
    stats: {
      ...baseStats,
      turns: 2,
      totalTokens: 77700,
      inputTokens: 68000,
      uncachedInputTokens: 23000,
      cacheReadTokens: 45000,
      outputTokens: 9700,
      contextTokens: 67700,
    },
  })

  await refreshPromise

  // Exact regression check: sequence stays [false, false], never [false, false, true]
  expect(busy).toBe(false)
  expect(busyHistory).toEqual([false, false])
  expect(trajectory).toHaveLength(1)
  expect(stats.totalTokens).toBe(77700)
  expect(turns[1].turnUsage).toEqual({
    totalTokens: 67700,
    inputTokens: 60000,
    uncachedInputTokens: 20000,
    cacheReadTokens: 40000,
    outputTokens: 7700,
    model: "gpt-5.2-codex",
    provider: "openai",
    durationMs: 4200,
  })
})

test("turn.completed refresh does not clobber busy=true if a next turn already started", async () => {
  const sessionReq = deferred()
  const trajectoryReq = deferred()
  let busy = false

  const refreshPromise = refreshPostTurnTelemetry(
    {
      getSession: () => sessionReq.promise,
      getTrajectory: () => trajectoryReq.promise,
    },
    {
      assistantTurnId: "turn-1-a",
      hasDirectTurnUsage: true,
      setTrajectory: () => {},
      setStats: () => {},
    },
  )

  // Queued turn 2 starts before turn 1's refresh resolves
  busy = true

  sessionReq.resolve({ busy: false, contextTokens: 12000, contextLimit: 128000 })
  trajectoryReq.resolve({ entries: [], stats: { ...baseStats, totalTokens: 12000 } })
  await refreshPromise

  expect(busy).toBe(true)
})

test("session.compacted refresh never overwrites busy with a stale pre-idle snapshot", async () => {
  const sessionReq = deferred()
  const trajectoryReq = deferred()
  let busy = true
  let updatedStats = baseStats
  let updatedEntries = []

  const compactRefresh = refreshPostCompactTelemetry(
    {
      getSession: () => sessionReq.promise,
      getTrajectory: () => trajectoryReq.promise,
    },
    {
      setTrajectory: (entries) => {
        updatedEntries = entries
      },
      setStats: (next) => {
        updatedStats = typeof next === "function" ? next(updatedStats) : next
      },
    },
  )

  // Auto-compact fired right before turn completed -> getSession saw busy=true
  sessionReq.resolve({ busy: true, contextTokens: 18000, contextLimit: 128000 })
  // Turn finishes on SSE
  busy = false
  trajectoryReq.resolve({
    entries: [{ id: "cp-1", kind: "compact", title: "Compacted" }],
    stats: { ...baseStats, contextTokens: 18000 },
  })
  await compactRefresh

  expect(busy).toBe(false)
  expect(updatedEntries).toHaveLength(1)
  expect(updatedStats.contextTokens).toBe(18000)
})

test("stale refresh after workspace or session switch is discarded completely", async () => {
  const sessionReq = deferred()
  const trajectoryReq = deferred()
  let epoch = 1
  let touched = false

  const refreshPromise = refreshPostTurnTelemetry(
    {
      getSession: () => sessionReq.promise,
      getTrajectory: () => trajectoryReq.promise,
    },
    {
      isStale: () => epoch !== 1,
      setTrajectory: () => {
        touched = true
      },
      setStats: () => {
        touched = true
      },
      setTurns: () => {
        touched = true
      },
    },
  )

  // User switches session/workspace before requests return
  epoch = 2
  sessionReq.resolve({ busy: true, stats: baseStats, contextTokens: 5000, contextLimit: 128000 })
  trajectoryReq.resolve({ entries: [{ id: "old" }], stats: baseStats })
  await refreshPromise

  expect(touched).toBe(false)
})

test("applySessionTelemetry falls back to snapshot contextTokens/contextLimit when trajectory fails", () => {
  let stats = { ...baseStats, contextTokens: 1000, contextLimit: 64000 }
  const fresh = applySessionTelemetry(
    { busy: true, contextTokens: 24500, contextLimit: 200000 },
    null,
    {
      setTrajectory: () => {},
      setStats: (next) => {
        stats = typeof next === "function" ? next(stats) : next
      },
    },
  )

  expect(fresh).toBeNull()
  expect(stats.contextTokens).toBe(24500)
  expect(stats.contextLimit).toBe(200000)
  expect(computeFallbackTurnUsage(baseStats, { ...baseStats, startedAtMs: 0 }, {})).toBeUndefined()
})
