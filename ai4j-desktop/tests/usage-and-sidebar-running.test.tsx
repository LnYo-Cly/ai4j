import { afterEach, describe, expect, mock, test } from "bun:test"
import React, { act } from "react"
import { I18nextProvider } from "react-i18next"

// Radix popovers mount their portal through a layout effect that the minimal fake DOM cannot flush.
// Alias it to useEffect so the usage popover content mounts inside act() regardless of test order
// (same mock as overview-side-panel.test.tsx).
mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))
import type { DesktopDaemonClient } from "@/api/client"
import type { HttpTransport } from "@/api/http"
import { LeftSidebar, type LeftSidebarProps } from "@/components/LeftSidebar"
import { TooltipProvider } from "@/components/ui/tooltip"
import { ChatTurnItem } from "@/components/workbench/ChatTurnItem"
import { useAppSessionState } from "@/hooks/useAppSessionState"
import { useDaemonSseHandler } from "@/hooks/useDaemonSseHandler"
import { buildIcebergInboxSyncKey } from "@/hooks/useIcebergWorkbench"
import { useWorkspaceTreeSessions } from "@/hooks/useWorkspaceTreeSessions"
import i18n from "@/i18n"
import { reconcileSessionRowRuntime } from "@/lib/sessionAttention"
import { createStreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { hydrateTurnsFromTrajectory, parseUsageCounts } from "@/lib/trajectoryHydrator"
import { computeSessionRoutingMap } from "@/lib/workerRouting"
import { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { AgentsSnapshot, ChatTurn, HarnessOverview, SessionListItem, SessionSnapshot, TrajectoryEntry } from "@/types"
import type { IcebergWorkspaceInboxSummary } from "@/types/iceberg"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
afterEach(async () => {
  while (cleanups.length > 0) await cleanups.pop()?.()
})

async function flushMicrotasks(rounds = 3) {
  for (let i = 0; i < rounds; i++) {
    await act(async () => {
      await Promise.resolve()
      await new Promise<void>((r) => (typeof setImmediate === "function" ? setImmediate(r) : setTimeout(r, 0)))
    })
  }
}

async function withMockDom(fn: (ctx: { container: FakeNode; mount: (el: React.ReactElement) => Promise<void> }) => Promise<void>) {
  const { container, root } = installTestDom(cleanups)
  const mount = async (el: React.ReactElement) => {
    await act(async () => { root.render(el) })
    await flushMicrotasks(2)
  }
  await fn({ container, mount })
}

function makeWorkspace(path: string, name: string): SessionSnapshot {
  return {
    workspace: path,
    workspaceName: name,
    mode: "standard",
    busy: false,
    configured: true,
    provider: "openai",
    protocol: "chat",
    model: "specai-hy/hy4",
    contextTokens: 0,
    contextLimit: 128000,
    modifiedFiles: [],
    mcpServers: [],
    pendingApprovals: [],
  }
}

function makeStubClient(): DesktopDaemonClient {
  return {
    getWorkspace: () => "/ws/ai4j-sdk",
    getSession: async () => makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"),
    getTrajectory: async () => ({ entries: [], stats: { turns: 0, steps: 0, totalTokens: 0, tokensPerSec: 0, cacheHitPercent: 0, contextTokens: 0, contextLimit: 128000, toolCalls: 0, errorCount: 0, byKind: {}, toolBreakdown: {} } }),
    getSkills: async () => [],
    getHarnessOverview: async () => null,
    resolvePluginAssetUrl: (u: string) => u,
  } as unknown as DesktopDaemonClient
}

describe("Turn token usage hydration & provider attribution", () => {
  test("hydrates structured multi-step turn usage + provider without double-counting intermediate step tokenCount", () => {
    const entries: TrajectoryEntry[] = [
      {
        id: "e-u1", seq: 1, kind: "user", role: "USER", source: "user-input", turnNumber: 1, stepNumber: 0,
        turnId: "turn-1", status: "completed", durationMs: 0, timestampMs: 1700000000000,
        summary: "Analyze usage bug", preview: "Analyze usage bug", blocks: [{ type: "TEXT", text: "Analyze usage bug" }],
      },
      {
        id: "e-step1", seq: 2, kind: "assistant", role: "ASSISTANT", source: "请求 #1", turnNumber: 1, stepNumber: 1,
        turnId: "turn-1", status: "completed", durationMs: 12000, timestampMs: 1700000012000,
        tokenCount: 180, toolCallOnly: true, summary: "(仅工具调用)", preview: "(仅工具调用)",
        sourceMeta: { kind: "model-request", provider: "openai", model: "specai-hy/hy4", durationMs: 12000, usageScope: "step-estimate" },
      },
      {
        id: "e-final", seq: 3, kind: "assistant", role: "ASSISTANT", source: "回复 · 请求 #2", turnNumber: 1, stepNumber: 2,
        turnId: "turn-1", status: "completed", durationMs: 15000, timestampMs: 1700000067000,
        tokenCount: 823, summary: "Root cause fixed.", preview: "Root cause fixed.",
        blocks: [{ type: "TEXT", text: "Root cause fixed." }],
        sourceMeta: {
          kind: "model-request",
          provider: "openai",
          model: "specai-hy/hy4",
          durationMs: 15000,
          turnDurationMs: 67000,
          usageScope: "turn",
          usage: {
            totalTokens: 4023,
            inputTokens: 3200,
            uncachedInputTokens: 2000,
            cacheReadTokens: 1200,
            outputTokens: 823,
          },
        },
      },
    ]

    const turns = hydrateTurnsFromTrajectory(entries)
    const assistant = turns.find((t) => t.role === "assistant")
    expect(assistant).toBeDefined()
    expect(assistant!.turnUsage).toEqual({
      totalTokens: 4023,
      inputTokens: 3200,
      uncachedInputTokens: 2000,
      cacheReadTokens: 1200,
      outputTokens: 823,
      provider: "openai",
      model: "specai-hy/hy4",
      durationMs: 67000,
    })
  })

  test("legacy trajectory entry with output-only tokenCount never fabricates 0 uncached input and 0 output alongside non-zero total", () => {
    const legacyCounts = parseUsageCounts({ kind: "model-request", model: "specai-hy/hy4", tokenCount: 420 }, 420)
    expect(legacyCounts.totalTokens).toBe(420)
    expect(legacyCounts.outputTokens).toBe(420)

    const entries: TrajectoryEntry[] = [
      {
        id: "e-u-legacy", seq: 1, kind: "user", role: "USER", source: "user-input", turnNumber: 1, stepNumber: 0,
        turnId: "turn-legacy", status: "completed", durationMs: 0, timestampMs: 1700000000000,
        summary: "Legacy prompt", preview: "Legacy prompt", blocks: [{ type: "TEXT", text: "Legacy prompt" }],
      },
      {
        id: "e-a-legacy", seq: 2, kind: "assistant", role: "ASSISTANT", source: "回复 · 请求 #1", turnNumber: 1, stepNumber: 1,
        turnId: "turn-legacy", status: "completed", durationMs: 5000, timestampMs: 1700000005000,
        tokenCount: 420, summary: "Legacy reply", preview: "Legacy reply",
        blocks: [{ type: "TEXT", text: "Legacy reply" }],
        sourceMeta: { kind: "model-request", model: "specai-hy/hy4", durationMs: 5000, tokenCount: 420 },
      },
    ]

    const turns = hydrateTurnsFromTrajectory(entries)
    const assistant = turns.find((t) => t.role === "assistant")
    expect(assistant?.turnUsage?.totalTokens).toBe(420)
    expect(assistant?.turnUsage?.outputTokens).toBe(420)
    expect((assistant?.turnUsage?.uncachedInputTokens ?? 0) + (assistant?.turnUsage?.outputTokens ?? 0)).toBe(420)
  })

  test("parseUsageCounts accepts Responses/Anthropic alias keys", () => {
    const counts = parseUsageCounts({
      usage: { input_tokens: 1800, output_tokens: 420, total_tokens: 2220, cache_read_input_tokens: 500 },
    })
    expect(counts).toEqual({
      totalTokens: 2220,
      inputTokens: 1800,
      cacheReadTokens: 500,
      uncachedInputTokens: 1300,
      outputTokens: 420,
    })
  })

  test("ChatTurnItem usage popover renders provider/model and non-zero uncached input + cache + output breakdown", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const turn: ChatTurn = {
        id: "turn-1-a",
        role: "assistant",
        timestamp: "10:15",
        text: "All done.",
        streaming: false,
        turnUsage: {
          totalTokens: 4023,
          inputTokens: 3200,
          uncachedInputTokens: 2000,
          cacheReadTokens: 1200,
          outputTokens: 823,
          provider: "openai",
          model: "specai-hy/hy4",
          durationMs: 67000,
        },
      }
      await withMockDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <ChatTurnItem
              turn={turn}
              turnSpacingClass=""
              hasFollowingAssistant={false}
              precedingUserPrompt="check"
              inheritedContexts={[]}
              isLatestAssistant={true}
              turnDeliverables={[]}
              expandedCompact={false}
              copied={false}
              usageOpen={true}
              streamingStore={createStreamingDeltaStore()}
              busy={false}
              chatProcessMode="compact"
              skillsByName={new Map()}
              slotRegistry={new UiSlotRegistry()}
              sharedSlotProps={{}}
              onToggleCompact={() => {}}
              onCopyTurnText={() => {}}
              onRequestRewind={() => {}}
              onRequestFork={() => {}}
              onEditResend={() => {}}
              onRegenerate={() => {}}
              onContinueErrorTurn={() => {}}
              onToggleFeedback={() => {}}
              onToggleUsage={() => {}}
              onDisablePlugin={() => {}}
              onOpenWorkspaceFile={() => {}}
              onOpenInApp={() => {}}
              resolveRawFileUrl={(p) => p}
              onZoomImage={() => {}}
              onPreviewDeliverable={() => {}}
            />
          </I18nextProvider>,
        )
        const docText = container.ownerDocument.body.textContent
        expect(docText).toContain("4,023 tok")
        expect(docText).toContain("openai/specai-hy/hy4")
        expect(docText).toContain("2,000 tok")
        expect(docText).toContain("1,200 tok")
        expect(docText).toContain("823 tok")
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})

describe("Sidebar running spinner reconciliation & stale summary guards", () => {
  test("buildIcebergInboxSyncKey reacts to running execution and agent count transitions", () => {
    const runningOverview = {
      stats: { stateVersion: 42 },
      tasks: [{ taskId: "t1", title: "Work", status: "ACTIVE" }],
      escalations: [],
      decisions: [],
      consents: [],
      executions: [{ executionId: "ex1", taskId: "t1", status: "RUNNING", version: 1 }],
      agents: { workerRunning: 1, subagentRunning: 0, teamRunning: 0, activities: [{ id: "a1", status: "running" }] },
    } as unknown as HarnessOverview
    const idleOverview = {
      ...runningOverview,
      executions: [{ executionId: "ex1", taskId: "t1", status: "SUCCEEDED", version: 2 }],
      agents: { workerRunning: 0, subagentRunning: 0, teamRunning: 0, activities: [{ id: "a1", status: "completed" }] },
    } as unknown as HarnessOverview

    expect(buildIcebergInboxSyncKey(runningOverview)).not.toBe(buildIcebergInboxSyncKey(idleOverview))
  })

  test("computeSessionRoutingMap ignores stale workspaceSummaries.runningSessionIds when live overview/agents report zero running", () => {
    const summaries: IcebergWorkspaceInboxSummary[] = [
      {
        workspacePath: "/ws/ai4j-sdk",
        workspaceName: "ai4j-sdk",
        runningSessionIds: ["sess-active"],
        pendingSessionIds: [],
        runningTaskCount: 1,
        pendingItemCount: 0,
      },
    ]
    const liveEmpty = computeSessionRoutingMap({
      workspacePath: "/ws/ai4j-sdk",
      harnessOverview: { tasks: [], executions: [] } as unknown as HarnessOverview,
      agents: { subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 0, workerRunning: 0, activities: [] },
      workspaceSummaries: summaries,
    })
    expect(liveEmpty["sess-active"]).toBeUndefined()

    // Fallback still works before live overview/agents load
    const preHydration = computeSessionRoutingMap({
      workspacePath: "/ws/ai4j-sdk",
      harnessOverview: null,
      agents: null,
      workspaceSummaries: summaries,
    })
    expect(preHydration["sess-active"]?.hasRunningWorker).toBe(true)
  })

  test("useDaemonSseHandler clears orphan streaming turns and reconciles session rows on session.status(busy=false) and cancelled turn.completed", async () => {
    const client = makeStubClient()
    const slotRegistry = new UiSlotRegistry()
    const noopT = ((k: string) => k) as Parameters<typeof useDaemonSseHandler>[0]["t"]
    let latestSession!: ReturnType<typeof useAppSessionState>
    let dispatchSse!: (event: string, data: Record<string, unknown>) => void

    function HarnessProbe() {
      const session = useAppSessionState(client, slotRegistry)
      const handler = useDaemonSseHandler({
        client,
        t: noopT,
        session,
        workspaceName: "ai4j-sdk",
        handleA2uiSseEvent: () => false,
        handleKnowledgeTurnStarted: () => {},
        handleKnowledgeTurnFinished: () => {},
        recordKnowledgeCitations: () => {},
        refreshGlobalInbox: () => {},
        sendDesktopNotification: () => {},
        showToast: () => {},
        setRightDockTab: () => {},
        setRightDockOpen: () => {},
      })
      latestSession = session
      dispatchSse = handler
      return null
    }

    await withMockDom(async ({ mount }) => {
      await mount(<HarnessProbe />)

      // Seed active busy session + streaming assistant turn + background running session
      await act(async () => {
        latestSession.patchState({
          activeSessionId: "sess-a",
          busy: true,
          sessions: [
            { sessionId: "sess-a", summary: "Active", running: true, status: "running", updatedAt: 1000 },
            { sessionId: "sess-bg", summary: "Background", running: true, status: "running", updatedAt: 900 },
          ],
          turns: [
            { id: "t1-u", role: "user", text: "hi", timestamp: "10:00" },
            { id: "t1-a", role: "assistant", text: "partial", streaming: true, timestamp: "10:00" },
          ],
        })
      })
      latestSession.refs.activeSessionIdRef.current = "sess-a"

      // 1) session.status(busy=false) must clear orphaned streaming: true AND reconcile active session row immediately
      await act(async () => {
        dispatchSse("session.status", { ...makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"), sessionId: "sess-a", busy: false })
      })
      expect(latestSession.busy).toBe(false)
      expect(latestSession.turns.find((t) => t.id === "t1-a")?.streaming).toBe(false)
      expect(latestSession.sessions.find((s) => s.sessionId === "sess-a")).toMatchObject({ running: false, status: "idle" })

      // 2) Background session.status(busy=false) reconciles background row without disturbing active session
      await act(async () => {
        dispatchSse("session.status", { ...makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk"), sessionId: "sess-bg", busy: false })
      })
      expect(latestSession.activeSessionId).toBe("sess-a")
      expect(latestSession.sessions.find((s) => s.sessionId === "sess-bg")).toMatchObject({ running: false, status: "idle" })

      // 3) Cancelled turn.completed without turnId clears orphaned streaming turn + marks row idle
      await act(async () => {
        latestSession.patchState({
          busy: true,
          sessions: reconcileSessionRowRuntime(latestSession.sessions, "sess-a", true),
          turns: [
            { id: "opt-u", role: "user", text: "abort me", timestamp: "10:01" },
            { id: "opt-a", role: "assistant", text: "", streaming: true, timestamp: "10:01" },
          ],
        })
      })
      await act(async () => {
        dispatchSse("turn.completed", { sessionId: "sess-a", turnId: "", cancelled: true, output: "" })
      })
      expect(latestSession.busy).toBe(false)
      expect(latestSession.turns.find((t) => t.id === "opt-a")?.streaming).toBe(false)
      expect(latestSession.sessions.find((s) => s.sessionId === "sess-a")).toMatchObject({ running: false, status: "idle" })
    })
  })

  test("useWorkspaceTreeSessions reconciles stale running: true cached on previously active workspace on switch", async () => {
    const requestedPaths: string[] = []
    const peekTransport: HttpTransport = {
      async request<T>(_method: string, path: string): Promise<T> {
        requestedPaths.push(path)
        if (path.includes("workspace=%2Fws%2Falpha")) {
          return {
            sessions: [{ sessionId: "s-alpha-1", summary: "Alpha Done", running: false, status: "idle", updatedAt: 2000 }] as SessionListItem[],
          } as T
        }
        return { sessions: [] } as T
      },
    }

    let latestTree!: ReturnType<typeof useWorkspaceTreeSessions>
    function TreeProbe({ activeWs, activeSessions }: { activeWs: string; activeSessions: SessionListItem[] }) {
      latestTree = useWorkspaceTreeSessions({
        daemonClient: peekTransport,
        connected: true,
        activeWorkspacePath: activeWs,
        activeSessions,
        activeSessionsLoading: false,
        workspacePaths: ["/ws/alpha", "/ws/beta"],
      })
      return null
    }

    await withMockDom(async ({ mount }) => {
      await mount(
        <TreeProbe
          activeWs="/ws/alpha"
          activeSessions={[{ sessionId: "s-alpha-1", summary: "Alpha Busy", running: true, status: "running", updatedAt: 1000 }]}
        />,
      )
      expect(latestTree.getSessions("/ws/alpha")[0]?.running).toBe(true)

      // Switch to /ws/beta -> must force-refresh /ws/alpha via peek=1 and clear stale running: true
      await mount(
        <TreeProbe
          activeWs="/ws/beta"
          activeSessions={[{ sessionId: "s-beta-1", summary: "Beta Idle", running: false, status: "idle", updatedAt: 1500 }]}
        />,
      )
      await flushMicrotasks(3)

      expect(requestedPaths.some((p) => p.includes("workspace=%2Fws%2Falpha") && p.includes("peek=1"))).toBe(true)
      expect(latestTree.getSessions("/ws/alpha")[0]).toMatchObject({ sessionId: "s-alpha-1", running: false, status: "idle" })
    })
  })

  test("LeftSidebar removes spinning ◐ immediately when active turn stops even if stale workspaceSummaries still lists the session", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const staleSummaries: IcebergWorkspaceInboxSummary[] = [
        {
          workspacePath: "/ws/ai4j-sdk",
          workspaceName: "ai4j-sdk",
          runningSessionIds: ["sess-main"],
          pendingSessionIds: [],
          runningTaskCount: 1,
          pendingItemCount: 0,
        },
      ]
      const emptyOverview = { tasks: [], executions: [] } as unknown as HarnessOverview
      const emptyAgents: AgentsSnapshot = {
        subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 0, workerRunning: 0, activities: [],
      }
      const makeProps = (busy: boolean): LeftSidebarProps => ({
        open: true,
        onToggleOpen: () => {},
        brandSlot: <span>AI4J</span>,
        brandMarkOnly: <span>A</span>,
        navPage: "workbench",
        onSelectNav: () => {},
        pluginMainPanels: [],
        workspaceName: "ai4j-sdk",
        workspacePath: "/ws/ai4j-sdk",
        workspaces: [makeWorkspace("/ws/ai4j-sdk", "ai4j-sdk")],
        sessions: [{ sessionId: "sess-main", summary: "Main Thread", running: busy, status: busy ? "running" : "idle", updatedAt: Date.now() }],
        activeSessionId: "sess-main",
        activeSessionBusy: busy,
        activePendingApprovalCount: 0,
        activePendingQuestionCount: 0,
        harnessOverview: emptyOverview,
        agentsSnapshot: emptyAgents,
        pendingDecisions: [],
        workspaceInboxSummaries: staleSummaries,
        connected: true,
        onNewSession: () => {},
        onRefresh: () => {},
        onSwitchWorkspace: () => {},
        onOpenCreateWorkspace: () => {},
        onRemoveWorkspace: async () => {},
        onResumeSession: () => {},
        onRenameSession: async () => {},
        onPinSession: async () => {},
        onArchiveSession: async () => {},
        onAutoTitleSession: async () => {},
        onDeleteSession: async () => {},
        onCopySessionId: () => {},
      })

      await withMockDom(async ({ container, mount }) => {
        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <LeftSidebar {...makeProps(true)} />
            </TooltipProvider>
          </I18nextProvider>,
        )
        expect(container.querySelector('[data-attention-level="running"]')?.textContent).toBe("◐")

        await mount(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <LeftSidebar {...makeProps(false)} />
            </TooltipProvider>
          </I18nextProvider>,
        )
        expect(container.querySelector('[data-attention-level="running"]')).toBeNull()
        expect(container.querySelector('[data-testid="session-route-running-sess-main"]')).toBeNull()
        expect(container.textContent).not.toContain("◐")
      })
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
