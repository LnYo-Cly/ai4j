import { describe, expect, test } from "bun:test"
import { existsSync, readFileSync } from "node:fs"
import { resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { HarnessOverviewTab } from "../src/components/control-plane/HarnessOverviewTab"
import type { HarnessSubViewContext } from "../src/components/control-plane/harnessShared"
import { LeftSidebar, type LeftSidebarProps } from "../src/components/LeftSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { WorkbenchHeader, type WorkbenchHeaderProps } from "../src/components/workbench/WorkbenchHeader"
import i18n from "../src/i18n"

const SRC_ROOT = resolve(import.meta.dir, "../src")
const FORBIDDEN_SHELL_TERMS = ["贾维斯", "CEO", "台账"]

function makeSidebarProps(overrides: Partial<LeftSidebarProps> = {}): LeftSidebarProps {
  return {
    open: true,
    onToggleOpen: () => {},
    brandSlot: <span>AI4J Studio</span>,
    brandMarkOnly: <span>A</span>,
    navPage: "workbench",
    workbenchTab: "chat",
    onSelectNav: () => {},
    onOpenCommandPalette: () => {},
    pluginMainPanels: [],
    enabledPluginCount: 0,
    harnessAlertCount: 3,
    knowledgeDirtyCount: 0,
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    workspaces: [
      {
        workspace: "/ws/ai4j-sdk",
        workspaceName: "ai4j-sdk",
        mode: "standard",
        busy: false,
        configured: true,
        provider: "openai",
        protocol: "chat",
        model: "gpt-4.1",
        contextTokens: 0,
        contextLimit: 128000,
        modifiedFiles: [],
        mcpServers: [],
        pendingApprovals: [],
      },
      {
        workspace: "/ws/remote-hub",
        workspaceName: "remote-hub",
        sourceType: "center",
        mode: "standard",
        busy: false,
        configured: true,
        provider: "openai",
        protocol: "chat",
        model: "gpt-4.1",
        contextTokens: 0,
        contextLimit: 128000,
        modifiedFiles: [],
        mcpServers: [],
        pendingApprovals: [],
      },
    ],
    sessions: [
      {
        sessionId: "sess-login-1",
        summary: "Fix login timeout",
        updatedAt: Date.now() - 60_000,
      },
    ],
    activeSessionId: "sess-login-1",
    activeSessionBusy: false,
    activePendingApprovalCount: 0,
    activePendingQuestionCount: 0,
    connected: true,
    theme: "light",
    onToggleTheme: () => {},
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
    ...overrides,
  }
}

function makeHeaderProps(overrides: Partial<WorkbenchHeaderProps> = {}): WorkbenchHeaderProps {
  return {
    navPage: "workbench",
    workbenchTab: "chat",
    showWorkbenchTabs: false,
    isEmptyLanding: false,
    isMobileViewport: false,
    isMac: false,
    workspaceName: "ai4j-sdk",
    activeWorkspacePath: "/ws/ai4j-sdk",
    sessionTitle: "Fix login timeout",
    hasPairedDeviceToken: false,
    modeInfo: { label: "Standard", desc: "", icon: null },
    agentsSnapshot: null,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    files: [],
    deliverables: [],
    activeGoal: null,
    enabledPluginCount: 0,
    turnsCount: 0,
    trajectoryCount: 0,
    pluginConversationViews: [],
    rightDockOpen: false,
    rightDockTab: "overview",
    daemonReconnect: null,
    connectError: null,
    ambientRunningCount: 0,
    ambientPendingCount: 0,
    onOpenMobileDrawer: () => {},
    onSelectNavPage: () => {},
    onSelectWorkbenchTab: () => {},
    onOpenRightDockTab: () => {},
    onOpenControlPlane: () => {},
    onToggleRightDock: () => {},
    onReconnectDaemon: () => {},
    onExportMarkdown: () => {},
    onOpenCommandPalette: () => {},
    onUndo: () => {},
    ...overrides,
  }
}

describe("TP-M1-01 Shell v4 Contract (D13/D15/D16/D20/D21/D26/D27/D28)", () => {
  test("Deleted legacy files: ProjectLedgerView.tsx, SidebarUtilityFooter.tsx, and ProjectArchivePane.tsx do not exist", () => {
    expect(existsSync(resolve(SRC_ROOT, "components/iceberg/ProjectLedgerView.tsx"))).toBe(false)
    expect(existsSync(resolve(SRC_ROOT, "components/workbench/SidebarUtilityFooter.tsx"))).toBe(false)
    expect(existsSync(resolve(SRC_ROOT, "panes/ProjectArchivePane.tsx"))).toBe(false)
  })

  test("Single persistent LeftSidebar renders exact top rows, workspace tree, and minimal settings footer only", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const connectedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar {...makeSidebarProps({ connected: true })} />
          </TooltipProvider>
        </I18nextProvider>,
      )

      // Top global rows (each full-width row): + 新会话, 搜索 Ctrl K, 知识库, 能力
      expect(connectedHtml).toContain("新会话")
      expect(connectedHtml).toContain('data-testid="nav-sidebar-search"')
      expect(connectedHtml).toContain("搜索")
      expect(connectedHtml).toContain("Ctrl K")
      expect(connectedHtml).toContain('data-testid="nav-utility-knowledge"')
      expect(connectedHtml).toContain("知识库")
      expect(connectedHtml).toContain('data-testid="nav-utility-capabilities"')
      expect(connectedHtml).toContain("能力")

      // Workspace tree & bottom settings footer
      expect(connectedHtml).toContain("ai4j-sdk")
      expect(connectedHtml).toContain("Fix login timeout")
      expect(connectedHtml).toContain('data-testid="nav-utility-settings"')
      expect(connectedHtml).toContain("设置")

      // Removed chrome: no 待决 row, no price text, no normal connected daemon bar, no "本地" badge
      expect(connectedHtml).not.toContain('data-testid="nav-global-inbox"')
      expect(connectedHtml).not.toContain("待决")
      expect(connectedHtml).not.toContain("守护进程已连接")
      expect(connectedHtml).not.toContain('data-testid="sidebar-daemon-disconnected"')
      expect(connectedHtml).not.toMatch(/[$¥]\s*\d|USD|\/1M/i)

      // Forbidden terminology check
      for (const term of FORBIDDEN_SHELL_TERMS) {
        expect(connectedHtml).not.toContain(term)
      }

      // Disconnected warning renders ONLY when connected=false
      const disconnectedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar {...makeSidebarProps({ connected: false })} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(disconnectedHtml).toContain('data-testid="sidebar-daemon-disconnected"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Minimal Gemini/Codex WorkbenchHeader renders clean breadcrumb, no Chat|Ledger tabs, conditional pulse/amber dot, and permanent overflow/overview/side-panel controls", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      // Idle state (turnsCount=0, running=0, pending=0)
      const idleHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              {...makeHeaderProps({
                workspaceName: "ai4j-sdk",
                sessionTitle: "修登录超时",
                turnsCount: 0,
                ambientRunningCount: 0,
                ambientPendingCount: 0,
              })}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )

      expect(idleHtml).toContain('data-testid="header-breadcrumb"')
      expect(idleHtml).toContain("ai4j-sdk")
      expect(idleHtml).toContain("/")
      expect(idleHtml).toContain("修登录超时")
      expect(idleHtml).not.toContain('data-testid="workbench-tab-chat"')
      expect(idleHtml).not.toContain('data-testid="workbench-tab-ledger"')
      expect(idleHtml).not.toContain("对话")
      expect(idleHtml).not.toContain("台账")
      expect(idleHtml).not.toContain('data-testid="workbench-ambient-pulse"')
      expect(idleHtml).not.toContain('data-testid="header-overview-pending-dot"')
      expect(idleHtml).toContain('data-testid="header-session-actions"')
      expect(idleHtml).toContain('data-testid="header-overview-btn"')
      expect(idleHtml).toContain('data-testid="header-side-panel-btn"')

      for (const term of FORBIDDEN_SHELL_TERMS) {
        expect(idleHtml).not.toContain(term)
      }

      // Active running + pending state
      const activeHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              {...makeHeaderProps({
                workspaceName: "ai4j-sdk",
                sessionTitle: "修登录超时",
                turnsCount: 2,
                ambientRunningCount: 3,
                ambientPendingCount: 2,
              })}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )

      expect(activeHtml).toContain('data-testid="workbench-ambient-pulse"')
      expect(activeHtml).not.toContain("◐")
      expect(activeHtml).toContain("animate-spin")
      expect(activeHtml).toContain(">3<")
      expect(activeHtml).toContain('data-testid="header-overview-pending-dot"')

      // Hidden on secondary views that own their stage header
      for (const hiddenPage of ["harness", "settings", "models", "knowledge", "inbox"] as const) {
        const hiddenHtml = renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <WorkbenchHeader {...makeHeaderProps({ navPage: hiddenPage })} />
            </TooltipProvider>
          </I18nextProvider>,
        )
        expect(hiddenHtml).toBe("")
      }

      // Overflow menu exposes Control Plane entry wired to onOpenControlPlane
      const headerSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/WorkbenchHeader.tsx"), "utf8")
      expect(headerSrc).toContain('data-testid="header-open-control-plane"')
      expect(headerSrc).toContain("onOpenControlPlane")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("HarnessOverviewTab shows honest done/total counts with ZERO % completion figures", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const mockCtx = {
        client: {} as never,
        overview: {
          scopeKey: "ai4j-sdk",
          ledgerBackend: "builtin",
          verticals: ["software"],
          stats: {
            totalTasks: 3,
            activeTasks: 1,
            inReviewTasks: 0,
            doneTasks: 2,
            awaitingRuling: 0,
            openEscalations: 0,
            facts: 0,
            decisions: 0,
            evidence: 0,
            fleetNodes: 0,
            remoteConnections: 0,
            blueprints: 0,
            squadRuns: 0,
            stateVersion: 1,
            writerEpoch: 1,
          },
          tasks: [
            { taskId: "t1", title: "Task 1", status: "DONE" },
            { taskId: "t2", title: "Task 2", status: "DONE" },
            { taskId: "t3", title: "Task 3", status: "ACTIVE" },
          ],
          works: [{ workId: "w1", title: "Milestone 1", taskIds: ["t1", "t2", "t3"] }],
          workProgress: {
            w1: {
              doneTasks: 2,
              totalTasks: 3,
              pendingTasks: 0,
              executingTasks: 1,
              blockedTasks: 0,
              completionRatio: 0.6667,
            },
          },
          todos: [],
          runtimes: [],
          executions: [],
          submissions: [],
          executionReviews: [],
          consents: [],
          escalations: [],
          facts: [],
          decisions: [],
          evidence: [],
          relations: [],
          agentBlueprints: [],
          squadRuns: [],
          fleetNodes: [],
          remoteNodes: [],
          events: [],
        },
        loading: false,
        busyAction: null,
        runAction: async () => {},
        onNavigate: () => {},
        onSwitchToHarnessChat: () => {},
      } as unknown as HarnessSubViewContext

      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <HarnessOverviewTab ctx={mockCtx} />
        </I18nextProvider>,
      )

      expect(html).toContain("2/3")
      expect(html).not.toContain("67%")
      expect(html).not.toMatch(/\b\d{1,3}%/)
      expect(html).not.toContain("贾维斯")
      expect(html).not.toContain("CEO")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("App.tsx enforces single persistent LeftSidebar, wires Control Plane & Command Palette, and D27 auto-resumes latest session", () => {
    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    const daemonConnSrc = readFileSync(resolve(SRC_ROOT, "hooks/useDaemonConnection.ts"), "utf8")
    const sessionActionsSrc = readFileSync(resolve(SRC_ROOT, "hooks/useSessionActions.ts"), "utf8")

    // Single persistent LeftSidebar (no navPage !== "harness"/"settings"/"knowledge" hide guard)
    expect(appSrc).not.toMatch(/navPage\s*!==\s*"harness"\s*&&\s*navPage\s*!==\s*"settings"/)
    expect(appSrc).toContain("{!isMobile && (")
    expect(appSrc).toContain("{leftSidebarElement}")

    // Wired command palette & control plane callbacks
    expect(appSrc).toContain("onOpenCommandPalette={() => {")
    expect(appSrc).toMatch(/const openControlPlane = useCallback\(\(\) => \{\s*setNavPage\("harness"\)\s+void daemon\.refreshHarnessOverview\(\)/)
    expect(appSrc).toContain("onOpenControlPlane={openControlPlane}")

    // ProjectLedgerView & ledger branch completely removed
    expect(appSrc).not.toContain("ProjectLedgerView")
    expect(appSrc).not.toContain('workbenchTab === "ledger"')

    // Cold start & workspace switch land cleanly in workspace instead of auto-resuming old sessions
    expect(daemonConnSrc).not.toContain("pickMostRecentSession")
    expect(daemonConnSrc).toContain("startCleanWorkspace")
    expect(daemonConnSrc).toContain("!refs.explicitNewSessionRef.current")
    expect(sessionActionsSrc).toContain("refs.explicitNewSessionRef.current = true")

    // N1 regression: t is stored in tRef and omitted from connectDaemon deps so language toggle never reconnects SSE
    expect(daemonConnSrc).toContain("const tRef = useRef(t)")
    expect(daemonConnSrc).toContain("tRef.current(")
    const connectDaemonSection = daemonConnSrc.slice(daemonConnSrc.indexOf("const connectDaemon = useCallback"))
    expect(connectDaemonSection).not.toMatch(/showToast\(t\(/)
    expect(connectDaemonSection).not.toMatch(/streamingStore,\s*t,\s*\]/)
  })

  test("F1 regression: WorkbenchHeader prioritizes live agentsSnapshot (direct counters & running activities fallback) over stale ambientRunningCount", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const renderHeader = (overrides: Partial<WorkbenchHeaderProps>) =>
        renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <TooltipProvider>
              <WorkbenchHeader {...makeHeaderProps(overrides)} />
            </TooltipProvider>
          </I18nextProvider>,
        )

      // Case 1a: stale ambientRunningCount=0 with active subagentRunning=1 -> shows live pulse with count 1
      const subagentHtml = renderHeader({
        ambientRunningCount: 0,
        agentsSnapshot: {
          subagentTotal: 1,
          subagentRunning: 1,
          teamTotal: 0,
          teamRunning: 0,
          workerTotal: 0,
          workerRunning: 0,
          activities: [],
        },
      })
      expect(subagentHtml).toContain('data-testid="workbench-ambient-pulse"')
      expect(subagentHtml).toContain(">1<")

      // Case 1b: stale ambientRunningCount=0 with workerRunning=2 -> shows live pulse with count 2
      const workerHtml = renderHeader({
        ambientRunningCount: 0,
        agentsSnapshot: {
          subagentTotal: 0,
          subagentRunning: 0,
          teamTotal: 0,
          teamRunning: 0,
          workerTotal: 2,
          workerRunning: 2,
          activities: [],
        },
      })
      expect(workerHtml).toContain('data-testid="workbench-ambient-pulse"')
      expect(workerHtml).toContain(">2<")

      // Case 2: ambientRunningCount=0 with 0 direct counters but running activities -> falls back to running activities count
      const activityFallbackHtml = renderHeader({
        ambientRunningCount: 0,
        agentsSnapshot: {
          subagentTotal: 0,
          subagentRunning: 0,
          teamTotal: 0,
          teamRunning: 0,
          workerTotal: 0,
          workerRunning: 0,
          activities: [
            { id: "a1", category: "worker", label: "Worker 1", status: "running" },
            { id: "a2", category: "subagent", label: "Subagent 2", status: "RUNNING" },
            { id: "a3", category: "worker", label: "Worker 3", status: "completed" },
          ],
        },
      })
      expect(activityFallbackHtml).toContain('data-testid="workbench-ambient-pulse"')
      expect(activityFallbackHtml).toContain(">2<")

      // Case 3: stale ambientRunningCount=2 with agentsSnapshot settled to 0 running & empty activities -> clears pulse
      const settledHtml = renderHeader({
        ambientRunningCount: 2,
        agentsSnapshot: {
          subagentTotal: 1,
          subagentRunning: 0,
          teamTotal: 0,
          teamRunning: 0,
          workerTotal: 1,
          workerRunning: 0,
          activities: [],
        },
      })
      expect(settledHtml).not.toContain('data-testid="workbench-ambient-pulse"')

      // Case 4: ambientRunningCount=2 with agentsSnapshot=null -> falls back to ambientRunningCount=2
      const nullSnapshotHtml = renderHeader({
        ambientRunningCount: 2,
        agentsSnapshot: null,
      })
      expect(nullSnapshotHtml).toContain('data-testid="workbench-ambient-pulse"')
      expect(nullSnapshotHtml).toContain(">2<")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
