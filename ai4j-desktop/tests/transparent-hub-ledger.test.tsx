import { describe, expect, test } from "bun:test"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { LeftSidebar } from "@/components/LeftSidebar"
import { HarnessView } from "@/components/HarnessView"
import { TooltipProvider } from "@/components/ui/tooltip"
import i18n from "@/i18n"
import { createProjectBindingEntry } from "@/lib/centerIsolation"
import {
  createHubClientForBinding, fetchHubLedgerOverview, mapHubLedgerToOverview, resolveTransparentHubRoute,
} from "@/lib/transparentHubLedger"
import type { HarnessOverview, SessionSnapshot } from "@/types"

function makeWorkspace(path: string, name: string, sourceType?: string): SessionSnapshot {
  return {
    workspace: path, workspaceName: name, ...(sourceType ? { sourceType } : {}), mode: "standard", busy: false, configured: true,
    provider: "openai", protocol: "chat", model: "gpt-5", contextTokens: 0, contextLimit: 128000,
    modifiedFiles: [], mcpServers: [], pendingApprovals: [],
  }
}

const stubClient = {
  request: async () => ({}),
  getRemoteStatus: async () => ({ enabled: false, bindHost: "127.0.0.1", port: 0, lanUrls: [], allowedHosts: [], pairingActive: false, pairedDeviceCount: 0 }),
} as unknown as DesktopDaemonClient

describe("Transparent Hub ledger routing and fail-closed mode badge", () => {
  test("resolveTransparentHubRoute never falls back to local for disconnected Hub-bound workspaces", () => {
    const binding = createProjectBindingEntry({
      centerId: "hub-a", centerName: "Hub A", centerUrl: "https://hub-a.test", tenantId: "t1", projectId: "proj-1",
      workspacePath: "C:\\work\\repo-a",
    })
    expect(resolveTransparentHubRoute({ workspacePath: "C:\\work\\repo-a", bindings: [] })).toEqual({
      mode: "local", binding: null, localFallbackAllowed: true, failClosed: false,
    })
    const connected = resolveTransparentHubRoute({
      workspacePath: "C:\\work\\repo-a", bindings: [binding], connectivity: { "hub-a": "connected" },
    })
    expect(connected.mode).toBe("center")
    expect(connected.localFallbackAllowed).toBe(false)
    expect(connected.projectId).toBe("proj-1")
    expect(connected.failClosed).toBe(false)

    const disconnected = resolveTransparentHubRoute({
      workspacePath: "C:\\work\\repo-a", bindings: [binding], connectivity: { "hub-a": "disconnected" },
    })
    expect(disconnected.mode).toBe("center_disconnected")
    expect(disconnected.localFallbackAllowed).toBe(false)
    expect(disconnected.failClosed).toBe(true)

    const unknown = resolveTransparentHubRoute({
      workspacePath: "C:\\work\\repo-a", bindings: [binding], connectivity: {},
    })
    expect(unknown.mode).toBe("center")
    expect(unknown.localFallbackAllowed).toBe(false)
  })

  test("mapHubLedgerToOverview maps Hub works/tasks/executions/agenda into HarnessOverview without local reads", () => {
    const binding = createProjectBindingEntry({
      centerId: "hub-a", centerName: "Hub A", tenantId: "t1", projectId: "proj-1", workspacePath: "C:\\work\\repo-a",
    })
    const overview = mapHubLedgerToOverview({
      binding,
      works: [{ workId: "w1", title: "Work One", status: "ACTIVE", scopeKey: "proj-1" }],
      tasks: [
        { taskId: "t1", workId: "w1", title: "Implement", status: "ACTIVE", scopeKey: "proj-1", version: 2 },
        { taskId: "t2", workId: "w1", title: "Review", status: "IN_REVIEW", submissionId: "sub-1", scopeKey: "proj-1" },
        { taskId: "t3", workId: "w1", title: "Blocked", status: "BLOCKED", blockedReason: "ESCALATION", scopeKey: "proj-1" },
      ],
      executions: [{ executionId: "e1", taskId: "t1", status: "RUNNING", agentId: "reviewer-agent", assignedNodeId: "node-a", runningForMs: 61000 }],
      agenda: {
        actorId: "human:owner",
        awaitingRuling: [
          { itemId: "esc-1", kind: "ESCALATION", escalationId: "esc-1", taskId: "t3", question: "Ship or wait?", options: ["Ship", "Wait"], status: "OPEN" },
          { itemId: "consent_pending:sub-1", kind: "PENDING_CONSENT", submissionId: "sub-1", taskId: "t2", title: "Submission awaiting ContentPinnedConsent", status: "PENDING_CONSENT" },
        ],
        answeredPendingFollowUp: [],
      },
    })
    expect(overview.ledgerBackend).toBe("center-hub")
    expect(overview.scopeKey).toBe(binding.scopeKey)
    expect(overview.tasks.map((task) => task.taskId)).toEqual(["t1", "t2", "t3"])
    expect(overview.tasks[2].blockedReason).toBe("ESCALATION")
    expect(overview.works[0].taskIds).toEqual(["t1", "t2", "t3"])
    expect(overview.executions[0]).toMatchObject({ executionId: "e1", status: "RUNNING", targetNodeId: "node-a" })
    expect(overview.submissions.map((sub) => sub.submissionId)).toEqual(["sub-1"])
    expect(overview.escalations).toHaveLength(1)
    expect(overview.escalations[0]).toMatchObject({ escalationId: "esc-1", question: "Ship or wait?", status: "OPEN" })
    expect(overview.stats).toMatchObject({ totalTasks: 3, activeTasks: 1, inReviewTasks: 1, doneTasks: 0, awaitingRuling: 2, openEscalations: 1 })
  })

  test("createHubClientForBinding reports missing profile / auth honestly instead of inventing endpoints", () => {
    const binding = createProjectBindingEntry({
      centerId: "hub-a", centerName: "Hub A", centerUrl: "https://hub-a.test", tenantId: "t1", projectId: "proj-1", workspacePath: "C:\\work\\repo-a",
    })
    const noProfile = createHubClientForBinding(createProjectBindingEntry({ centerId: "hub-a", tenantId: "t1", projectId: "proj-1", workspacePath: "C:\\work\\repo-a" }), [])
    expect(noProfile.error).toBe("HUB_PROFILE_MISSING")
    const noAuth = createHubClientForBinding(binding, [])
    expect(noAuth.error).toBe("HUB_AUTH_REQUIRED")
    const tokenlessProfile = createHubClientForBinding(binding, [{ id: "hub-a", name: "Hub A", baseUrl: "https://hub-a.test", basePath: "/api/harness", tenantId: "t1" }])
    expect(tokenlessProfile.error).toBe("HUB_AUTH_REQUIRED")
    const ok = createHubClientForBinding(binding, [{ id: "hub-a", name: "Hub A", baseUrl: "https://hub-a.test", basePath: "/api/harness", tenantId: "t1", accessToken: "tok-test" }])
    expect(ok.error).toBeUndefined()
    expect(ok.client.getEndpoint().apiBaseUrl).toBe("https://hub-a.test/api/harness")
  })

  test("fetchHubLedgerOverview reads Hub ledger endpoints with project scope instead of local daemon", async () => {
    const binding = createProjectBindingEntry({
      centerId: "hub-a", centerName: "Hub A", centerUrl: "https://hub-a.test", tenantId: "t1", projectId: "proj-1", workspacePath: "C:\\work\\repo-a",
    })
    const requested: string[] = []
    const originalFetch = globalThis.fetch
    globalThis.fetch = (async (input: RequestInfo | URL) => {
      const url = String(input)
      requested.push(url)
      const records: Record<string, unknown[]> = {
        facts: [{ factId: "f1", taskId: "ht-1", statement: "verified", valid: true, evidenceIds: ["ev1"] },
          { factId: "f2", statement: "old", valid: false }],
        decisions: [{ decisionId: "d1", question: "Ship?", chosenOption: "wait", status: "PROPOSED" }],
        evidence: [{ evidenceId: "ev1", taskId: "ht-1", summary: "build passed", kind: "test" }],
      }
      const rows = records[new URL(url).pathname.split("/").pop()!]
      const body = rows ? { items: rows, count: rows.length } : url.includes("/works")
        ? { items: [{ workId: "w1", title: "Hub Work", status: "ACTIVE", scopeKey: "proj-1" }], nextCursor: null, hasMore: false }
        : url.includes("/tasks")
          ? { items: [{ taskId: "ht-1", workId: "w1", title: "Hub Task", status: "ACTIVE", scopeKey: "proj-1" }], nextCursor: null, hasMore: false }
          : url.includes("/executions")
            ? { items: [], nextCursor: null, hasMore: false }
            : { actorId: "human:owner", awaitingRuling: [], answeredPendingFollowUp: [] }
      return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } })
    }) as typeof fetch
    try {
      const overview = await fetchHubLedgerOverview(binding, [{ id: "hub-a", name: "Hub A", baseUrl: "https://hub-a.test", basePath: "/api/harness", tenantId: "t1", accessToken: "tok-test" }])
      expect(overview.tasks[0]).toMatchObject({ taskId: "ht-1", title: "Hub Task" })
      expect(overview.stats).toMatchObject({ facts: 2, decisions: 1, evidence: 1 })
      expect(overview.facts.map(f => f.status)).toEqual(["VALID", "INVALIDATED"])
      expect(overview.facts[0].evidenceIds).toEqual(["ev1"])
      expect(overview.decisions[0]).toMatchObject({ question: "Ship?", status: "PROPOSED" })
      expect(overview.evidence[0]).toMatchObject({ taskId: "ht-1", summary: "build passed" })
      expect(requested.length).toBe(7)
      expect(requested.every((u) => u.startsWith("https://hub-a.test/api/harness/"))).toBe(true)
      expect(requested.every((u) => u.includes("scope=proj-1"))).toBe(true)
    } finally {
      globalThis.fetch = originalFetch
    }
  })

  test("only a missing legacy evidence endpoint can be omitted from a bound overview", async () => {
    const binding = createProjectBindingEntry({
      centerId: "hub-a", centerUrl: "https://hub-a.test", tenantId: "t1", projectId: "proj-1", workspacePath: "/repo",
    })
    const original = globalThis.fetch
    const load = () => fetchHubLedgerOverview(binding, [{ id: "hub-a", name: "Hub A", baseUrl: "https://hub-a.test", basePath: "/api/harness", tenantId: "t1", accessToken: "tok-test" }])
    try {
      for (const [route, status] of [["evidence", 404], ["evidence", 405], ["evidence", 401], ["evidence", 403],
        ["evidence", 500], ["facts", 404], ["decisions", 405]] as const) {
        globalThis.fetch = (async (input: RequestInfo | URL) => {
          const path = new URL(String(input)).pathname
          const failed = path.endsWith("/" + route)
          return new Response(JSON.stringify(failed ? { message: "Hub denied" }
            : { items: [], awaitingRuling: [], answeredPendingFollowUp: [] }), {
            status: failed ? status : 200, headers: { "Content-Type": "application/json" },
          })
        }) as typeof fetch
        if (route === "evidence" && (status === 404 || status === 405)) {
          expect((await load()).evidence).toEqual([])
        } else {
          await expect(load()).rejects.toMatchObject({ status })
        }
      }
    } finally {
      globalThis.fetch = original
    }
  })

  test("LeftSidebar shows 本地 and replaces 已连中心 when disconnected", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const wsRemote = makeWorkspace("C:\\work\\hub-repo", "hub-repo")
      const wsLocal = makeWorkspace("C:\\work\\local-repo", "local-repo")
      const bindings = [createProjectBindingEntry({ centerId: "hub-a", centerName: "Hub A", tenantId: "t1", projectId: "proj-1", workspacePath: wsRemote.workspace })]
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar
              open onToggleOpen={() => {}} brandSlot={<span>AI4J</span>} brandMarkOnly={<span>A</span>}
              navPage="workbench" onSelectNav={() => {}} pluginMainPanels={[]}
              workspaceName="hub-repo" workspacePath={wsRemote.workspace}
              workspaces={[wsRemote, wsLocal]} sessions={[]} activeSessionId={null} activeSessionBusy={false}
              activePendingApprovalCount={0} activePendingQuestionCount={0}
              projectBindings={bindings} centerConnectivity={{ "hub-a": "disconnected" }} connected
              onNewSession={() => {}} onRefresh={() => {}} onSwitchWorkspace={() => {}} onOpenCreateWorkspace={() => {}}
              onRemoveWorkspace={async () => {}} onResumeSession={() => {}} onRenameSession={async () => {}}
              onPinSession={async () => {}} onArchiveSession={async () => {}} onAutoTitleSession={async () => {}}
              onDeleteSession={async () => {}} onCopySessionId={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(html).not.toContain('data-testid="sidebar-remote-center-badge"')
      expect(html).not.toContain("已连中心")
      expect(html).toContain('data-testid="sidebar-local-ledger-badge"')
      expect(html).toContain("本地")
      expect(html).toContain('data-testid="sidebar-center-disconnected"')
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("HarnessView bound to a disconnected Hub renders the fail-closed reconnect panel and never local ledger data", () => {
    const binding = createProjectBindingEntry({
      centerId: "hub-a", centerName: "Hub A", tenantId: "t1", projectId: "proj-1", workspacePath: "C:\\work\\hub-repo",
    })
    const localOverview = {
      harnessId: "local", scopeKey: "proj-1", ledgerBackend: "builtin", verticals: [],
      stats: { totalTasks: 1, activeTasks: 1, inReviewTasks: 0, doneTasks: 0, awaitingRuling: 0, openEscalations: 0, facts: 0, decisions: 0, evidence: 0, fleetNodes: 0, remoteConnections: 0, blueprints: 0, squadRuns: 0, stateVersion: 1, writerEpoch: 0 },
      tasks: [{ taskId: "local-secret-task", title: "LOCAL_LEDGER_SHOULD_NOT_RENDER", status: "ACTIVE" }],
      executions: [], submissions: [], executionReviews: [], consents: [], escalations: [], facts: [], decisions: [], evidence: [], relations: [], works: [], todos: [], agentBlueprints: [], squadRuns: [], fleetNodes: [], remoteNodes: [], events: [],
    } as HarnessOverview
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <HarnessView
          client={stubClient} overview={localOverview} activeNodeId="local" workspaceName="hub-repo" workspacePath="C:\\work\\hub-repo"
          workspaces={[makeWorkspace("C:\\work\\hub-repo", "hub-repo")]}
          projectBindingsOverride={[binding]} centerConnectivityOverride={{ "hub-a": "disconnected" }}
          onRefresh={() => {}} onSwitchNode={() => {}} onSwitchToHarnessChat={() => {}} onToast={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="harness-hub-disconnected"')
    expect(html).toContain('data-testid="harness-hub-retry-btn"')
    expect(html).toContain('data-testid="harness-mode-badge"')
    expect(html).toContain("已连中心")
    expect(html).not.toContain("LOCAL_LEDGER_SHOULD_NOT_RENDER")
  })

  test("CenterSubTabsBar narrows bound-workspace Center panel to admin (members/fleet) while web host keeps ledger", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const { CenterSubTabsBar } = await import("@/components/control-plane/CenterSubTabsBar")
      const adminHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <CenterSubTabsBar current="ledger" adminOnly webHostedMode={false} taskCount={12} nodeCount={2} onChange={() => {}} />
        </I18nextProvider>,
      )
      expect(adminHtml).toContain('data-testid="center-subtab-members"')
      expect(adminHtml).toContain('data-testid="center-subtab-fleet"')
      expect(adminHtml).not.toContain('data-testid="center-subtab-ledger"')
      expect(adminHtml).toContain('data-testid="center-subtab-dispatch"')
      expect(adminHtml).not.toContain('data-testid="center-subtab-peers"')

      const webHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <CenterSubTabsBar current="ledger" adminOnly webHostedMode taskCount={12} nodeCount={2} onChange={() => {}} />
        </I18nextProvider>,
      )
      expect(webHtml).toContain('data-testid="center-subtab-ledger"')
      expect(webHtml).toContain('data-testid="center-subtab-dispatch"')
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("Needs-you list exposes one-click review drawer action and inline Steer/Cancel receipts", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const { AsyncDecisionList } = await import("@/components/workbench/AsyncDecisionList")
      const { extractCenterInboxItems } = await import("@/lib/icebergInbox")
      const items = extractCenterInboxItems({
        centerProfileId: "hub-a", centerName: "Hub A",
        agenda: {
          actorId: "human:owner",
          awaitingRuling: [
            { itemId: "consent_pending:sub-7", kind: "PENDING_CONSENT", submissionId: "sub-7", taskId: "task-7", title: "Submission awaiting ContentPinnedConsent", status: "PENDING_CONSENT" },
            { itemId: "unknown:exec-9", kind: "UNKNOWN_EXECUTION", executionId: "exec-9", taskId: "task-9", status: "UNKNOWN", reason: "edge lost" },
          ],
          answeredPendingFollowUp: [],
        },
      })
      const receipts = [{ id: "steer-9", kind: "steer" as const, executionId: "exec-9", status: "rejected" as const, reason: "lease fenced", updatedAtEpochMs: 1 }]
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <AsyncDecisionList
            items={items} activeWorkspacePath="/e2e-workspace" defaultScope="all"
            onApproveItem={() => {}} onRejectItem={() => {}} onAnswerEscalation={() => {}} onResolveDecision={() => {}}
            onOpenReviewDrawer={() => {}} controlReceipts={receipts}
          />
        </I18nextProvider>,
      )
      expect(html).toContain('data-testid="decision-review-center::hub-a::approval::consent_pending:sub-7"')
      expect(html).toContain("审阅 Diff")
      expect(html).toMatch(/decision-receipt-center::hub-a::exception::unknown:exec-9-steer-9[^>]*data-status="rejected"/)
      expect(html).toContain("lease fenced")
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })
})
