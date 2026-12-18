import { afterEach, describe, expect, test } from "bun:test"
import React, { act, createRef } from "react"
import { I18nextProvider } from "react-i18next"
import { renderToStaticMarkup } from "react-dom/server"
import { CollaborationTopologyView, type CollaborationTopologyInput } from "../src/components/center/CollaborationTopologyView"
import { ChatMessageStream } from "../src/components/workbench/ChatMessageStream"
import { AgentLoopFoldBlock } from "../src/components/workbench/AgentLoopFoldBlock"
import { collabJoinEn, collabJoinZh } from "../src/i18n/collabJoinLocales"
import i18n from "../src/i18n"
import { resolveFoldSegmentDurationMs } from "../src/lib/foldSegmentDuration"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import type { ChatTimelineItem, ChatTurn } from "../src/types"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const defaultLang = i18n.language
afterEach(async () => {
  while (cleanups.length > 0) { const fn = cleanups.pop(); if (fn) await fn() }
  await i18n.changeLanguage(defaultLang)
})

const reactProps = (node: FakeNode): Record<string, unknown> => {
  const key = Object.keys(node).find((k) => k.startsWith("__reactProps$"))
  return key ? ((node as unknown as Record<string, unknown>)[key] as Record<string, unknown>) : {}
}
async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  await act(async () => {
    const props = reactProps(node!)
    if (typeof props.onClick === "function") (props.onClick as (ev: unknown) => void)({ preventDefault() {}, stopPropagation() {}, target: node, currentTarget: node })
    else node!.click()
  })
}
async function flush(ticks = 4) {
  for (let i = 0; i < ticks; i++) await act(async () => { await Promise.resolve(); await new Promise<void>((r) => (typeof setImmediate === "function" ? setImmediate(r) : setTimeout(r, 0))) })
}

const TOPOLOGY: CollaborationTopologyInput = {
  nodes: [
    { nodeId: "edge-a", displayName: "Laptop A", status: "online", latencyMs: 12, runningForMs: 0, idleForMs: 45_000, activeWorkers: 0, activeTasks: [] },
    { nodeId: "edge-b", displayName: "Laptop B", status: "busy", latencyMs: 48, runningForMs: 125_000, idleForMs: 0, activeWorkers: 2, activeTasks: [{ taskId: "task-b1", title: "Fix topology drawer", status: "RUNNING", runningForMs: 125_000 }] },
    { nodeId: "edge-c", displayName: "Old Box", status: "offline", latencyMs: null, activeWorkers: 0 },
  ],
  pulseBuckets: [0, 1, 3, 8, 5, 2, 0, 6, 9, 4, 1, 0],
  needsYou: [{ id: "ny-1", title: "Approve PR #12", reason: "Consent required", taskId: "task-b1", nodeId: "edge-b" }],
  parallelTasks: [{ taskId: "task-b1", title: "Fix topology drawer", status: "RUNNING", runningForMs: 125_000, progressPct: 60, nodeId: "edge-b" }],
  peerRequests: [{ id: "pr-1", fromActorId: "coord-a", toActorId: "coord-b", topic: "scope overlap", status: "OPEN" }],
}

describe("CollaborationTopologyView", () => {
  test("renders honeycomb nodes with latency, 3-state badges, running/idle durations, pulse bar, needs-you and peer stream", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}><CollaborationTopologyView data={TOPOLOGY} /></I18nextProvider>,
    )
    expect(html).toContain('data-testid="collaboration-topology-view"')
    for (const id of ["edge-a", "edge-b", "edge-c"]) expect(html).toContain(`data-testid="topology-node-${id}"`)
    expect(html).toContain("12ms")
    expect(html).toContain("48ms")
    expect(html).toContain('data-status="online"')
    expect(html).toContain('data-status="busy"')
    expect(html).toContain('data-status="offline"')
    expect(html).toContain('data-testid="topology-pulse-bar"')
    expect(html).toContain('data-testid="topology-pulse-bar-3"')
    expect(html).toContain('data-testid="topology-needs-you-card"')
    expect(html).toContain("Approve PR #12")
    expect(html).toContain('data-testid="topology-peer-stream"')
    expect(html).toContain("coord-a")
    expect(html).toContain("coord-b")
  })

  test("clicking a node opens the drawer and Steer / Cancel / Takeover invoke callbacks with (nodeId, taskId)", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const calls: string[] = []
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <CollaborationTopologyView
            data={TOPOLOGY}
            onSteerTask={(nodeId, taskId) => calls.push(`steer:${nodeId}:${taskId}`)}
            onCancelTask={(nodeId, taskId) => calls.push(`cancel:${nodeId}:${taskId}`)}
            onTakeoverTask={(nodeId, taskId) => calls.push(`takeover:${nodeId}:${taskId}`)}
          />
        </I18nextProvider>,
      )
    })
    await flush()
    expect(container.querySelector('[data-testid="topology-node-drawer"]')).toBeNull()
    await clickNode(container.querySelector('[data-testid="topology-node-edge-b"]'))
    await flush()
    expect(container.querySelector('[data-testid="topology-node-drawer"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="topology-drawer-task-task-b1"]')).not.toBeNull()
    await clickNode(container.querySelector('[data-testid="topology-steer-task-b1"]'))
    await clickNode(container.querySelector('[data-testid="topology-cancel-task-b1"]'))
    await clickNode(container.querySelector('[data-testid="topology-takeover-task-b1"]'))
    expect(calls).toEqual(["steer:edge-b:task-b1", "cancel:edge-b:task-b1", "takeover:edge-b:task-b1"])
  })
})

describe("resolveFoldSegmentDurationMs", () => {
  test("returns the exact per-segment duration for multi-segment turns", () => {
    const foldSegments = [{ segmentIndex: 0, durationMs: 1200 }, { segmentIndex: 1, durationMs: 4500 }]
    expect(resolveFoldSegmentDurationMs({ foldSegments, foldOrdinal: 0, foldSegmentCount: 2, isFinalSeg: false, streaming: false, turnDurationMs: 9000 })).toBe(1200)
    expect(resolveFoldSegmentDurationMs({ foldSegments, foldOrdinal: 1, foldSegmentCount: 2, isFinalSeg: true, streaming: false, turnDurationMs: 9000 })).toBe(4500)
  })

  test("derives duration from startedAtMs/completedAtMs and falls back to legacy single-segment behavior", () => {
    expect(resolveFoldSegmentDurationMs({ foldSegments: [{ segmentIndex: 0, startedAtMs: 1000, completedAtMs: 2500 }], foldOrdinal: 0, foldSegmentCount: 1, isFinalSeg: true, streaming: false, turnDurationMs: 9999 })).toBe(1500)
    expect(resolveFoldSegmentDurationMs({ foldOrdinal: 0, foldSegmentCount: 1, isFinalSeg: true, streaming: false, turnDurationMs: 6400 })).toBe(6400)
    expect(resolveFoldSegmentDurationMs({ foldOrdinal: 0, foldSegmentCount: 2, isFinalSeg: false, streaming: false, turnDurationMs: 6400 })).toBeUndefined()
  })
})

function makeStreamProps(turns: ChatTurn[]) {
  return {
    turns, visibleTurnsWindow: 50, loadingOlderHistory: false, activeSessionId: "sess-topo", readingMaxWidthPx: 840,
    streamingStore: createStreamingDeltaStore({ schedule: () => 1, cancel: () => {} }),
    deliverables: [], minimapTurnPairs: [], activeMinimapTurnId: null, minimapCompactBoundaries: [], expandedCompactIds: {},
    copiedTurnId: null, openTurnUsageId: null, turnFeedback: {}, busy: false, busyElapsedSec: 0, compacting: false, compactElapsedSec: 0,
    turnRetry: null, chatProcessMode: "concise" as const, skillsByName: new Map(), slotRegistry: new UiSlotRegistry(), sharedSlotProps: {},
    chatScrollRef: createRef<HTMLDivElement>(), chatBottomRef: createRef<HTMLDivElement>(), isNearBottomRef: { current: true },
    showScrollDown: false, onShowScrollDownChange: () => {}, onLoadOlderHistory: () => {}, onScheduleMinimapSync: () => {}, onJumpToTurn: () => {},
    onQuoteSelection: () => {}, onOpenSideQuestion: () => {}, onToggleCompact: () => {}, onCopyTurnText: () => {}, onRequestRewind: () => {},
    onRequestFork: () => {}, onEditResend: () => {}, onRegenerate: () => {}, onContinueErrorTurn: () => {}, onToggleFeedback: () => {},
    onToggleUsage: () => {}, onDisablePlugin: () => {}, onOpenWorkspaceFile: () => {}, onOpenInApp: () => {},
    resolveRawFileUrl: (p: string) => `/files/raw?path=${encodeURIComponent(p)}`, onZoomImage: () => {}, onPreviewDeliverable: () => {},
  }
}

describe("multi-segment fold duration in ChatTurnItem", () => {
  test("two interleaved segments each display their own independent duration (1.2 秒 and 4.5 秒)", async () => {
    await i18n.changeLanguage("zh-CN")
    const { container, root } = installTestDom(cleanups)
    const timeline: ChatTimelineItem[] = [
      { id: "tool-1", kind: "tool", tool: { id: "tool-1", verb: "bash", rawName: "bash", target: "bun test", status: "success", summary: "ok", durationMs: 400 } },
      { id: "text-1", kind: "text", text: "first answer segment" },
      { id: "steer-1", kind: "steer", text: "continue with the second part", timestamp: "17:02" },
      { id: "tool-2", kind: "tool", tool: { id: "tool-2", verb: "edit_file", rawName: "edit_file", target: "Topology.tsx", status: "success", summary: "ok", durationMs: 600 } },
      { id: "text-2", kind: "text", text: "second answer segment" },
    ]
    const turn: ChatTurn = {
      id: "a-1", role: "assistant", text: "", timestamp: "17:01", streaming: false, timeline,
      foldSegments: [{ segmentIndex: 0, durationMs: 1200 }, { segmentIndex: 1, durationMs: 4500 }],
      turnUsage: { totalTokens: 100, durationMs: 5700 },
    }
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <ChatMessageStream {...(makeStreamProps([turn]) as unknown as Parameters<typeof ChatMessageStream>[0])} />
        </I18nextProvider>,
      )
    })
    await flush()
    const foldBlocks = container.querySelectorAll('[data-testid="agent-loop-fold-block"]')
    expect(foldBlocks).toHaveLength(2)
    expect(foldBlocks[0].textContent).toContain("1.2 秒")
    expect(foldBlocks[1].textContent).toContain("4.5 秒")
    expect(foldBlocks[0].textContent).not.toContain("5.7 秒")
  })

  test("AgentLoopFoldBlock still renders single-segment total duration fallback", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AgentLoopFoldBlock steps={[{ id: "s1", kind: "thinking", text: "plan" }]} running={false} totalDurationMs={6400} renderPluginTool={() => null} />
      </I18nextProvider>,
    )
    expect(html).toContain("6.4 秒")
  })
})

describe("collabTopology locales", () => {
  function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
    const keys: string[] = []
    for (const [k, v] of Object.entries(obj)) {
      const full = prefix ? `${prefix}.${k}` : k
      if (v && typeof v === "object" && !Array.isArray(v)) keys.push(...collectLeafKeys(v as Record<string, unknown>, full))
      else keys.push(full)
    }
    return keys.sort()
  }
  test("zh/en parity holds and zh-CN contains no forbidden terms", () => {
    expect(collectLeafKeys(collabJoinZh as Record<string, unknown>)).toEqual(collectLeafKeys(collabJoinEn as Record<string, unknown>))
    const zhText = JSON.stringify(collabJoinZh)
    for (const banned of ["贾维斯", "CEO", "台账"]) expect(zhText).not.toContain(banned)
    expect(i18n.exists("collabTopology.title")).toBe(true)
    expect(i18n.exists("collabTopology.needsYouTitle")).toBe(true)
  })
})
