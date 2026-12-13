import { describe, expect, test } from "bun:test"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { PeerMessageRecord } from "../src/api/centerDispatchTypes"
import { groupPeerInboxThreads } from "../src/components/control-plane/CenterPeerInboxTab"
import { LiveFloorPatrolGrid, resolveActivityRuntime } from "../src/components/control-plane/LiveFloorPatrolGrid"
import { AgentChannelTimeline } from "../src/components/workbench/AgentChannelTimeline"
import { SessionOverviewCard } from "../src/components/workbench/SessionOverviewCard"
import { WorkerDetailPane } from "../src/components/workbench/WorkerDetailPane"
import i18n from "../src/i18n"
import {
  buildCollaborationChannelFeed,
  normalizeActivityQuadState,
  resolveAgentEntityKind,
} from "../src/lib/workerRouting"
import type { AgentActivityItem, HarnessOverview, RuntimeInstanceItem } from "../src/types"

function findElement(node: unknown, predicate: (el: React.ReactElement<Record<string, unknown>>) => boolean): React.ReactElement<Record<string, unknown>> | null {
  if (!node || typeof node !== "object") return null
  if (Array.isArray(node)) {
    for (const child of node) {
      const hit = findElement(child, predicate)
      if (hit) return hit
    }
    return null
  }
  const el = node as React.ReactElement<Record<string, unknown>>
  if (el.props && predicate(el)) return el
  return el.props ? findElement(el.props.children, predicate) : null
}

function collectText(node: unknown): string {
  if (node == null || typeof node === "boolean") return ""
  if (typeof node === "string" || typeof node === "number") return String(node)
  if (Array.isArray(node)) return node.map(collectText).join(" ")
  if (typeof node === "object" && "props" in node) return collectText((node as React.ReactElement<{ children?: unknown }>).props?.children)
  return ""
}

function createHookRunner<P>(Component: (props: P) => React.ReactNode) {
  const internals = (React as unknown as { __CLIENT_INTERNALS_DO_NOT_USE_OR_WARN_USERS_THEY_CANNOT_UPGRADE: { H: unknown } })
    .__CLIENT_INTERNALS_DO_NOT_USE_OR_WARN_USERS_THEY_CANNOT_UPGRADE
  const states: unknown[] = []
  const refs: Array<{ current: unknown }> = []
  const memos: Array<{ value: unknown; deps?: unknown[] }> = []
  let latestProps: P
  let latestTree: React.ReactNode = null
  let sIdx = 0
  let rIdx = 0
  let mIdx = 0
  const changed = (a?: unknown[], b?: unknown[]) => !a || !b || a.length !== b.length || b.some((v, i) => !Object.is(a[i], v))
  const dispatcher = {
    readContext: (ctx: { _currentValue: unknown }) => ctx._currentValue,
    useContext: (ctx: { _currentValue: unknown }) => ctx._currentValue,
    useState: <T,>(init: T | (() => T)) => {
      const idx = sIdx++
      if (!(idx in states)) states[idx] = typeof init === "function" ? (init as () => T)() : init
      const setState = (next: T | ((prev: T) => T)) => {
        const prev = states[idx] as T
        const resolved = typeof next === "function" ? (next as (p: T) => T)(prev) : next
        if (!Object.is(prev, resolved)) {
          states[idx] = resolved
          render(latestProps)
        }
      }
      return [states[idx], setState]
    },
    useRef: <T,>(init: T) => {
      const idx = rIdx++
      if (!(idx in refs)) refs[idx] = { current: init }
      return refs[idx]
    },
    useMemo: <T,>(fn: () => T, deps?: unknown[]) => {
      const idx = mIdx++
      if (!memos[idx] || changed(memos[idx].deps, deps)) memos[idx] = { value: fn(), deps }
      return memos[idx].value as T
    },
    useCallback: <T,>(fn: T, deps?: unknown[]) => dispatcher.useMemo(() => fn, deps),
    useEffect: () => {},
    useLayoutEffect: () => {},
    useSyncExternalStore: (_sub: unknown, get: () => unknown) => get(),
    useDebugValue: () => {},
    useId: () => "t-id",
  }
  const render = (props: P) => {
    latestProps = props
    sIdx = 0
    rIdx = 0
    mIdx = 0
    const prev = internals.H
    internals.H = dispatcher
    try {
      latestTree = Component(props)
    } finally {
      internals.H = prev
    }
    return latestTree
  }
  return { render, tree: () => latestTree }
}

const SAMPLE_ACTIVITIES: AgentActivityItem[] = [
  {
    id: "w-1",
    category: "worker",
    label: "Backend Auth Worker",
    runtimeType: "acp",
    runtimeInstanceId: "rt-codex",
    taskId: "task_auth01",
    executionId: "exec_auth01",
    status: "running",
    summary: "Refactor token validator in isolated worktree",
    steps: [{ kind: "tool", name: "edit_file", status: "running", summary: "AuthService.java" }],
    changedFiles: ["ai4j-cli/src/main/java/AuthService.java"],
  },
  {
    id: "sub-1",
    category: "subagent",
    label: "Schema Explorer",
    runtimeType: "ai4j-sdk",
    status: "completed",
    summary: "Scan schema endpoints",
    outputPreview: "Found 4 active schema files.",
  },
  {
    id: "sq-1",
    category: "team",
    label: "QA Review Squad",
    taskId: "task_qa02",
    status: "waiting_input",
    summary: "Awaiting confirmation on baseline threshold",
  },
  {
    id: "w-err",
    category: "worker",
    label: "Migration Worker",
    taskId: "task_mig03",
    status: "failed",
    error: "Schema mismatch on v3 column",
  },
]

const SAMPLE_OVERVIEW = {
  workspace: "/repo/ai4j-sdk",
  tasks: [
    { taskId: "task_auth01", title: "Auth refactor", status: "ACTIVE" },
    { taskId: "task_qa02", title: "QA review", status: "IN_REVIEW" },
    { taskId: "task_mig03", title: "DB migration", status: "BLOCKED" },
  ],
  executions: [{ executionId: "exec_auth01", taskId: "task_auth01", status: "RUNNING", version: 2 }],
  escalations: [{ escalationId: "esc_1", taskId: "task_qa02", status: "OPEN", question: "Approve strict threshold?" }],
  runtimes: [{ id: "rt-codex", name: "Codex CLI", runtimeType: "acp", health: "ready", model: "gpt-5.3-codex" }],
  agents: { subagentTotal: 1, subagentRunning: 0, teamTotal: 1, teamRunning: 0, workerTotal: 2, workerRunning: 1, activities: SAMPLE_ACTIVITIES },
} as unknown as HarnessOverview

describe("Phase 2: Worker/SubAgent clarity, unified channel & Rex patrol grid", () => {
  test("normalizeActivityQuadState and resolveAgentEntityKind classify all 4 states and 3 entity kinds accurately", () => {
    expect(normalizeActivityQuadState(SAMPLE_ACTIVITIES[0], SAMPLE_OVERVIEW)).toBe("working")
    expect(normalizeActivityQuadState(SAMPLE_ACTIVITIES[1], SAMPLE_OVERVIEW)).toBe("done")
    expect(normalizeActivityQuadState(SAMPLE_ACTIVITIES[2], SAMPLE_OVERVIEW)).toBe("needs_you")
    expect(normalizeActivityQuadState(SAMPLE_ACTIVITIES[3], SAMPLE_OVERVIEW)).toBe("blocked")

    expect(resolveAgentEntityKind(SAMPLE_ACTIVITIES[0])).toEqual({
      kind: "worker",
      labelKey: "overviewPanel.entityWorkerWorktree",
      isolatedWorktree: true,
    })
    expect(resolveAgentEntityKind(SAMPLE_ACTIVITIES[1])).toEqual({
      kind: "subagent",
      labelKey: "overviewPanel.entitySubagent",
      isolatedWorktree: false,
    })
    expect(resolveAgentEntityKind(SAMPLE_ACTIVITIES[2])).toEqual({
      kind: "squad",
      labelKey: "overviewPanel.entitySquad",
      isolatedWorktree: true,
    })
  })

  test("buildCollaborationChannelFeed aggregates handoffs, steers, outputs, and open escalations", () => {
    const feed = buildCollaborationChannelFeed({
      activities: SAMPLE_ACTIVITIES,
      sentSteers: { "w-1": [{ id: "st-1", text: "Keep Java 8 compat", timestamp: "15:10" }] },
      overview: SAMPLE_OVERVIEW,
    })
    expect(feed.some((m) => m.kind === "handoff" && m.workerId === "w-1")).toBe(true)
    expect(feed.some((m) => m.kind === "steer" && m.text.includes("Java 8"))).toBe(true)
    expect(feed.some((m) => m.kind === "update" && m.workerId === "sub-1")).toBe(true)
    expect(feed.some((m) => m.kind === "escalation" && m.taskId === "task_qa02")).toBe(true)
  })

  test("SessionOverviewCard, WorkerDetailPane Channel mode, and LiveFloorPatrolGrid SSR cleanly in English without CJK leaks", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const overviewHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SessionOverviewCard
            modifiedFiles={[]}
            deliverables={[]}
            agents={SAMPLE_OVERVIEW.agents}
            jobs={{ runningCount: 0, totalCount: 0, jobs: [] }}
            harnessOverview={SAMPLE_OVERVIEW}
            onOpenTarget={() => {}}
            onOpenFile={() => {}}
            onOpenControlPlane={() => {}}
          />
        </I18nextProvider>,
      )
      expect(overviewHtml).toContain("Worker / Worktree")
      expect(overviewHtml).toContain("SubAgent")
      expect(overviewHtml).toContain("Squad")
      expect(/[\u4e00-\u9fff]/.test(overviewHtml)).toBe(false)

      const channelHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <WorkerDetailPane
            client={{ steerExecution: async () => ({}) }}
            agents={SAMPLE_OVERVIEW.agents}
            harnessOverview={SAMPLE_OVERVIEW}
            initialViewMode="channel"
          />
        </I18nextProvider>,
      )
      expect(channelHtml).toContain('data-testid="agent-channel-timeline"')
      expect(channelHtml).toContain('data-testid="channel-steer-input"')
      expect(/[\u4e00-\u9fff]/.test(channelHtml)).toBe(false)

      const patrolHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <LiveFloorPatrolGrid
            client={{ steerExecution: async () => ({}) }}
            overview={SAMPLE_OVERVIEW}
            onInspectActivity={() => {}}
            onContinueInChat={() => {}}
            onToast={() => {}}
          />
        </I18nextProvider>,
      )
      expect(patrolHtml).toContain('data-testid="live-floor-patrol-grid"')
      expect(patrolHtml).toContain('data-testid="patrol-card-w-1"')
      expect(patrolHtml).toContain('data-quad-state="working"')
      expect(patrolHtml).toContain('data-quad-state="needs_you"')
      expect(patrolHtml).toContain('data-quad-state="blocked"')
      expect(patrolHtml).toContain('data-quad-state="done"')
      expect(patrolHtml).toContain('data-testid="patrol-steer-input-w-1"')
      expect(/[\u4e00-\u9fff]/.test(patrolHtml)).toBe(false)

      const standaloneChannel = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <AgentChannelTimeline
            activities={SAMPLE_ACTIVITIES}
            harnessOverview={SAMPLE_OVERVIEW}
            sentSteers={{}}
            onSelectWorker={() => {}}
            onSendDirectSteer={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(standaloneChannel).toContain("Approve strict threshold?")
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("F1: AgentChannelTimeline handles direct-steer rejection without unhandled rejection, preserves draft, and displays error banner", async () => {
    const unhandled: unknown[] = []
    const onUnhandled = (reason: unknown) => unhandled.push(reason)
    process.on("unhandledRejection", onUnhandled)
    try {
      const runner = createHookRunner(AgentChannelTimeline)
      runner.render({
        activities: SAMPLE_ACTIVITIES,
        harnessOverview: SAMPLE_OVERVIEW,
        sentSteers: {},
        selectedWorkerId: "w-1",
        onSelectWorker: () => {},
        onSendDirectSteer: async () => {
          throw new Error("Version conflict 409")
        },
      })
      const input = findElement(runner.tree(), (el) => el.props["data-testid"] === "channel-steer-input")
      expect(input).not.toBeNull()
      ;(input!.props.onChange as (e: { target: { value: string } }) => void)({ target: { value: "Keep Java 8 compat" } })

      const sendBtn = findElement(runner.tree(), (el) => el.props["data-testid"] === "channel-steer-send-btn")
      expect(sendBtn).not.toBeNull()
      ;(sendBtn!.props.onClick as () => void)()
      await new Promise((r) => setTimeout(r, 15))

      expect(unhandled).toHaveLength(0)
      const errBanner = findElement(runner.tree(), (el) => el.props["data-testid"] === "channel-steer-error")
      expect(errBanner).not.toBeNull()
      expect(collectText(errBanner)).toContain("Version conflict 409")
      const inputAfter = findElement(runner.tree(), (el) => el.props["data-testid"] === "channel-steer-input")
      expect(inputAfter?.props.value).toBe("Keep Java 8 compat")
    } finally {
      process.off("unhandledRejection", onUnhandled)
    }
  })

  test("F2: resolveActivityRuntime matches instance ID before runtimeType across multi-ACP runtimes", () => {
    const multiAcpRuntimes = [
      { id: "rt-claude", name: "Claude Code", runtimeType: "acp", health: "ready", command: "claude" },
      { id: "rt-codex", name: "Codex CLI", runtimeType: "acp", health: "ready", command: "codex" },
      { id: "rt-gemini", name: "Gemini CLI", runtimeType: "acp", health: "ready", command: "gemini" },
    ] as unknown as RuntimeInstanceItem[]

    expect(resolveActivityRuntime(SAMPLE_ACTIVITIES[0], multiAcpRuntimes)?.id).toBe("rt-codex")
    expect(
      resolveActivityRuntime(
        { id: "w-gem", category: "worker", runtimeType: "acp", runtimeInstanceId: "Gemini CLI", status: "running" },
        multiAcpRuntimes,
      )?.id,
    ).toBe("rt-gemini")
    expect(
      resolveActivityRuntime(
        { id: "w-fb", category: "worker", runtimeType: "acp", status: "running" },
        multiAcpRuntimes,
      )?.id,
    ).toBe("rt-claude")

    const patrolHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <LiveFloorPatrolGrid
          client={{ steerExecution: async () => ({}) }}
          overview={{ ...SAMPLE_OVERVIEW, runtimes: multiAcpRuntimes }}
          onInspectActivity={() => {}}
          onContinueInChat={() => {}}
          onToast={() => {}}
        />
      </I18nextProvider>,
    )
    expect(patrolHtml).toContain("Codex CLI")
  })

  test("F3 & N2: Open escalations resolve owning workerId, remain visible under @worker filter, and localize You in zh-CN", async () => {
    const feed = buildCollaborationChannelFeed({
      activities: SAMPLE_ACTIVITIES,
      overview: SAMPLE_OVERVIEW,
      youLabel: "你",
    })
    const escItem = feed.find((m) => m.kind === "escalation")
    expect(escItem?.workerId).toBe("sq-1")
    expect(escItem?.recipient).toBe("你")

    const runner = createHookRunner(AgentChannelTimeline)
    runner.render({
      activities: SAMPLE_ACTIVITIES,
      harnessOverview: SAMPLE_OVERVIEW,
      sentSteers: {},
      onSelectWorker: () => {},
      onSendDirectSteer: async () => {},
    })
    const sqFilterBtn = findElement(
      runner.tree(),
      (el) => el.type === "button" && collectText(el).includes("QA Review Squad"),
    )
    expect(sqFilterBtn).not.toBeNull()
    ;(sqFilterBtn!.props.onClick as () => void)()

    const escCard = findElement(runner.tree(), (el) => el.props["data-testid"] === "channel-msg-escalation")
    expect(escCard).not.toBeNull()
    expect(collectText(escCard)).toContain("Approve strict threshold?")
    expect(findElement(escCard, (el) => el.type === "button")).not.toBeNull()

    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const zhHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <AgentChannelTimeline
            activities={SAMPLE_ACTIVITIES}
            harnessOverview={SAMPLE_OVERVIEW}
            sentSteers={{ "w-1": [{ id: "st-zh", text: "保持兼容", timestamp: "16:25" }] }}
            onSelectWorker={() => {}}
            onSendDirectSteer={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(zhHtml).toContain(">你<")
      expect(zhHtml).not.toContain(">You<")
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("N1: groupPeerInboxThreads collapses multi-hop reply chains and backfills topic from root", () => {
    const msgs = [
      { messageId: "m3", sender: "a", recipient: "b", replyToMessageId: "m2", body: "third" },
      { messageId: "m2", sender: "b", recipient: "a", replyToMessageId: "m1", body: "second" },
      { messageId: "m1", sender: "a", recipient: "b", topic: "Release Gate", body: "root" },
    ] as unknown as PeerMessageRecord[]

    const groups = groupPeerInboxThreads(msgs)
    expect(groups).toHaveLength(1)
    expect(groups[0].key).toBe("m1")
    expect(groups[0].label).toBe("Release Gate")
    expect(groups[0].messages).toHaveLength(3)
  })
})
