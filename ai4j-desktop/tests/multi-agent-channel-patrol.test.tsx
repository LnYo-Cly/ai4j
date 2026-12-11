import { describe, expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { LiveFloorPatrolGrid } from "../src/components/control-plane/LiveFloorPatrolGrid"
import { AgentChannelTimeline } from "../src/components/workbench/AgentChannelTimeline"
import { SessionOverviewCard } from "../src/components/workbench/SessionOverviewCard"
import { WorkerDetailPane } from "../src/components/workbench/WorkerDetailPane"
import i18n from "../src/i18n"
import {
  buildCollaborationChannelFeed,
  normalizeActivityQuadState,
  resolveAgentEntityKind,
} from "../src/lib/workerRouting"
import type { AgentActivityItem, HarnessOverview } from "../src/types"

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
      expect(overviewHtml).toContain("Worker · Worktree")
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
})
