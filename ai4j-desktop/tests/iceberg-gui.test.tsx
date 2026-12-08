import { describe, expect, test } from "bun:test"
import { readdirSync, readFileSync, statSync } from "node:fs"
import { join, resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  HUMAN_OWNER_ACTOR,
  approveAndCompleteTaskAsOwner,
  cancelHarnessWorker,
  rejectTaskForRework,
  saveRuntimeSecretLocally,
} from "../src/api/icebergClient"
import { GlobalInboxView } from "../src/components/iceberg/GlobalInboxView"
import { InlineHarnessMicroCards } from "../src/components/iceberg/InlineHarnessMicroCards"
import { ProjectLedgerView } from "../src/components/iceberg/ProjectLedgerView"
import { TaskInspectDrawerPane } from "../src/components/iceberg/TaskInspectDrawerPane"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { ComposerPlusMenu, normalizeModeKey } from "../src/components/ai/ComposerParts"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import { getBuiltinSlashCmds } from "../src/components/workbench/studioMeta"
import i18n from "../src/i18n"
import { icebergEn, icebergZh } from "../src/i18n/locales/viewsIceberg"
import {
  deriveLocalWorkspaceMicroCards,
  extractCenterInboxItems,
  mergeGlobalInboxSources,
} from "../src/lib/icebergInbox"

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v as Record<string, unknown>, next))
    } else {
      keys.push(next)
    }
  }
  return keys.sort()
}

function listFilesRecursive(dir: string): string[] {
  const out: string[] = []
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry)
    const st = statSync(full)
    if (st.isDirectory()) out.push(...listFilesRecursive(full))
    else if (/\.(ts|tsx)$/.test(entry)) out.push(full)
  }
  return out
}

describe("P1-C Iceberg GUI Invariants & Contracts", () => {
  test("icebergZh and icebergEn maintain strict 1:1 key parity", () => {
    expect(collectLeafKeys(icebergZh)).toEqual(collectLeafKeys(icebergEn))
    expect(collectLeafKeys(icebergZh).length).toBeGreaterThan(35)
  })

  test("ai4j-desktop/src has zero external ha-cli references and zero agent:ceo consent calls", () => {
    const srcRoot = resolve(import.meta.dir, "../src")
    const files = listFilesRecursive(srcRoot)
    const forbiddenHaCli: string[] = []
    const forbiddenAgentCeo: string[] = []
    for (const file of files) {
      const text = readFileSync(file, "utf8")
      if (/\bha-cli\b|setHarnessBackend|\/harness\/backend|haLedgerDetected/.test(text)) {
        forbiddenHaCli.push(file)
      }
      if (/["']agent:ceo["']/.test(text)) {
        forbiddenAgentCeo.push(file)
      }
    }
    expect(forbiddenHaCli).toEqual([])
    expect(forbiddenAgentCeo).toEqual([])
  })

  test("approveAndCompleteTaskAsOwner signs ContentPinnedConsent as human:owner before completing", async () => {
    const calls: Array<{ fn: string; args: unknown }> = []
    const stub = {
      signHarnessConsent: async (input: unknown) => {
        calls.push({ fn: "signHarnessConsent", args: input })
        return { consent: { consentId: "con_1", approved: true } }
      },
      completeHarnessTask: async (taskId: string, submissionId?: string, actor?: string) => {
        calls.push({ fn: "completeHarnessTask", args: { taskId, submissionId, actor } })
        return {
          task: { taskId, status: "DONE" },
          deliveryCertificate: { certificateId: "cert_1", issuedAtEpochMs: 1, verified: true },
        }
      },
    }

    const res = await approveAndCompleteTaskAsOwner(stub, {
      taskId: "task_99",
      submissionId: "sub_99",
      submissionDigest: "sha256:abc123",
      rationale: "Verified tests & diff",
    })
    expect(res.deliveryCertificate.verified).toBe(true)
    expect(calls.length).toBe(2)
    expect(calls[0].fn).toBe("signHarnessConsent")
    expect((calls[0].args as { actor: string; submissionDigest: string }).actor).toBe(HUMAN_OWNER_ACTOR)
    expect((calls[0].args as { submissionDigest: string }).submissionDigest).toBe("sha256:abc123")
    expect(calls[1].fn).toBe("completeHarnessTask")
    expect((calls[1].args as { actor: string }).actor).toBe(HUMAN_OWNER_ACTOR)
  })

  test("rejectTaskForRework records owner rejection and transitions task back to ACTIVE", async () => {
    const calls: Array<{ fn: string; args: unknown }> = []
    await rejectTaskForRework(
      {
        signHarnessConsent: async (input) => {
          calls.push({ fn: "signHarnessConsent", args: input })
          return { consent: { approved: false } }
        },
        transitionHarnessTask: async (taskId, status, reason) => {
          calls.push({ fn: "transitionHarnessTask", args: { taskId, status, reason } })
          return { task: { taskId, status } }
        },
      },
      { taskId: "task_7", submissionId: "sub_7", submissionDigest: "sha256:777", reason: "Missing edge test" },
    )
    expect(calls[0]).toEqual({
      fn: "signHarnessConsent",
      args: {
        submissionId: "sub_7",
        submissionDigest: "sha256:777",
        approved: false,
        rationale: "Missing edge test",
        actor: "human:owner",
      },
    })
    expect(calls[1]).toEqual({
      fn: "transitionHarnessTask",
      args: { taskId: "task_7", status: "ACTIVE", reason: "Missing edge test" },
    })
  })

  test("cancelHarnessWorker and saveRuntimeSecretLocally hit daemon endpoints without touching chat history", async () => {
    const reqs: Array<{ method: string; path: string; body: unknown }> = []
    await cancelHarnessWorker(
      {
        request: async <T,>(method: string, path: string, body?: unknown) => {
          reqs.push({ method, path, body })
          return { cancelled: true } as T
        },
      },
      { executionId: "exe_1", taskId: "task_1", reason: "Stop requested" },
    )
    expect(reqs[0]).toEqual({
      method: "POST",
      path: "/harness/runtime/cancel",
      body: { executionId: "exe_1", taskId: "task_1", reason: "Stop requested" },
    })

    let storedRuntime: Record<string, unknown> | null = null
    const saved = await saveRuntimeSecretLocally(
      {
        createRuntimeInstance: async (input) => {
          storedRuntime = input as unknown as Record<string, unknown>
          return { runtime: { id: "rt-secret-1" } }
        },
      },
      { target: "runtime", name: "openai-work", runtimeType: "ai4j-sdk", secret: "sk-local-only-999" },
    )
    expect(saved).toEqual({ saved: true, target: "runtime", name: "openai-work" })
    expect(storedRuntime?.apiKey).toBe("sk-local-only-999")
  })

  test("mergeGlobalInboxSources and extractCenterInboxItems isolate by projectKey and compute exact counts", () => {
    const centerItems = extractCenterInboxItems({
      centerProfileId: "hub-prod",
      centerName: "Prod Hub",
      projectKey: "ai4j-sdk",
      agenda: {
        actorId: "owner",
        awaitingRuling: [
          { itemId: "a1", kind: "ESCALATION", scopeKey: "ai4j-sdk:main", question: "Pick JDK?" },
          { itemId: "a2", kind: "ESCALATION", scopeKey: "unrelated-project", question: "Should be filtered" },
        ],
        answeredPendingFollowUp: [],
      },
      tasks: [
        { taskId: "ct1", scopeKey: "ai4j-sdk", title: "Center Review", status: "IN_REVIEW", submissionId: "csub1" },
        { taskId: "ct2", scopeKey: "other-proj", title: "Other Review", status: "IN_REVIEW", submissionId: "csub2" },
      ],
    })
    expect(centerItems.length).toBe(2)
    expect(centerItems.some((i) => i.title === "Should be filtered")).toBe(false)
    expect(centerItems.some((i) => i.title === "Other Review")).toBe(false)

    const merged = mergeGlobalInboxSources(
      {
        workspacesScanned: 2,
        totalCount: 1,
        counts: { escalation: 0, decision: 1, approval: 0, exception: 0 },
        items: [
          {
            id: "local::ws1::decision::d1",
            category: "decision",
            source: "local",
            workspacePath: "/ws/alpha",
            workspaceName: "alpha",
            title: "Use Java 8",
            status: "PROPOSED",
            updatedAtEpochMs: 200,
          },
        ],
      },
      centerItems,
    )
    expect(merged.workspacesScanned).toBe(2)
    expect(merged.totalCount).toBe(3)
    expect(merged.counts).toEqual({ escalation: 1, decision: 1, approval: 1, exception: 0 })
  })

  test("F-02: extractCenterInboxItems deduplicates PENDING_CONSENT vs IN_REVIEW and maps UNKNOWN_EXECUTION to exception", () => {
    const items = extractCenterInboxItems({
      centerProfileId: "hub-prod",
      centerName: "Prod Hub",
      projectKey: "ai4j-sdk",
      agenda: {
        actorId: "owner",
        awaitingRuling: [
          {
            itemId: "consent_pending:sub_dup_1",
            kind: "PENDING_CONSENT",
            scopeKey: "ai4j-sdk",
            taskId: "task_dup_1",
            submissionId: "sub_dup_1",
            title: "Consent Pending Approval",
          },
          {
            itemId: "unk_1",
            kind: "UNKNOWN_EXECUTION",
            scopeKey: "ai4j-sdk",
            taskId: "task_unk_1",
            summary: "Worker heartbeat lost",
          },
          {
            itemId: "wait_1",
            kind: "USER_INPUT_WAIT",
            scopeKey: "ai4j-sdk",
            taskId: "task_wait_1",
            question: "Confirm rollout region?",
          },
          {
            itemId: "dec_center_1",
            kind: "DECISION",
            scopeKey: "ai4j-sdk",
            decisionId: "dec_center_1",
            title: "Use Redis Streams",
          },
        ],
        answeredPendingFollowUp: [],
      },
      tasks: [
        // Duplicates consent_pending:sub_dup_1 above — must NOT emit a second approval card
        { taskId: "task_dup_1", scopeKey: "ai4j-sdk", title: "Consent Pending Approval", status: "IN_REVIEW", submissionId: "sub_dup_1" },
        // Duplicates unk_1 exception on same taskId — must NOT emit a second exception card
        { taskId: "task_unk_1", scopeKey: "ai4j-sdk", title: "Unknown Execution Task", status: "BLOCKED", blockedReason: "Lost lease" },
      ],
    })

    const approvals = items.filter((i) => i.category === "approval")
    const exceptions = items.filter((i) => i.category === "exception")
    const escalations = items.filter((i) => i.category === "escalation")
    const decisions = items.filter((i) => i.category === "decision")
    expect(approvals.length).toBe(1)
    expect(approvals[0].submissionId).toBe("sub_dup_1")
    expect(exceptions.length).toBe(1)
    expect(exceptions[0].taskId).toBe("task_unk_1")
    expect(escalations.length).toBe(1)
    expect(escalations[0].question).toBe("Confirm rollout region?")
    expect(decisions.length).toBe(1)
    expect(decisions[0].decisionId).toBe("dec_center_1")
  })

  test("F-01 / F-04 / N-01: secret entrypoints wired, harness mode removed from palette/slash, no DEMO_TRAJECTORY fallback", () => {
    const slashCmds = getBuiltinSlashCmds((k) => k)
    expect(slashCmds.some((c) => c.cmd === "/secret")).toBe(true)
    expect(slashCmds.some((c) => c.cmd.includes("harness"))).toBe(false)
    expect(normalizeModeKey("harness")).toBe("standard")

    const plusHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <ComposerPlusMenu
            planMode={false}
            onAttachClick={() => {}}
            onTogglePlanMode={() => {}}
            onOpenRightDock={() => {}}
            onOpenSecretVault={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(plusHtml).toContain('data-testid="composer-plus-trigger"')

    const paletteSrc = readFileSync(resolve(import.meta.dir, "../src/components/CommandPaletteModal.tsx"), "utf8")
    expect(paletteSrc).toContain('id: "quick:secret-vault"')
    expect(paletteSrc).toContain('id: "nav:inbox"')
    expect(paletteSrc).toContain('id: "nav:ledger"')
    expect(paletteSrc).not.toContain('id: "harness" as const')

    const appSrc = readFileSync(resolve(import.meta.dir, "../src/App.tsx"), "utf8")
    expect(appSrc).toContain('lower === "/secret"')
    expect(appSrc).toContain("onOpenSecretVault")
    expect(appSrc).not.toContain("DEMO_TRAJECTORY")
    expect(appSrc).not.toMatch(/\[\s*"standard"\s*,\s*"build"\s*,\s*"minimal"\s*,\s*"ptc"\s*,\s*"creator"\s*,\s*"harness"\s*\]/)

    const ledgerSrc = readFileSync(resolve(import.meta.dir, "../src/components/iceberg/ProjectLedgerView.tsx"), "utf8")
    expect(ledgerSrc).toContain("d.whyNot")
    expect(ledgerSrc).toContain("iceberg.whyNotLabel")
  })

  test("F-02: GlobalInboxView hides local daemon Resolve/Stop buttons on Center decision and exception items", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const centerItems = extractCenterInboxItems({
        centerProfileId: "hub-prod",
        centerName: "Prod Hub",
        projectKey: "ai4j-sdk",
        agenda: {
          actorId: "owner",
          awaitingRuling: [
            { itemId: "cdec_1", kind: "DECISION", scopeKey: "ai4j-sdk", decisionId: "cdec_1", title: "Center Decision Item" },
            { itemId: "cexc_1", kind: "UNKNOWN_EXECUTION", scopeKey: "ai4j-sdk", taskId: "ct_exc_1", title: "Center Exception Item" },
          ],
          answeredPendingFollowUp: [],
        },
        tasks: [],
      })
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <GlobalInboxView
            inbox={mergeGlobalInboxSources(null, centerItems)}
            activeWorkspacePath="/ws/ai4j-sdk"
            onRefresh={() => {}}
            onSelectWorkspace={() => {}}
            onInspectTask={() => {}}
            onApproveItem={async () => {}}
            onRejectItem={async () => {}}
            onAnswerEscalation={async () => {}}
            onResolveDecision={async () => {}}
            onCancelItem={async () => {}}
            onOpenControlPlane={() => {}}
          />
        </I18nextProvider>,
      )
      expect(html).toContain("Center Decision Item")
      expect(html).toContain("Center Exception Item")
      expect(html).toContain("Control Plane")
      expect(html).not.toContain("Reject (Red Line)")
      expect(html).not.toContain("Stop Worker")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Iceberg views SSR cleanly: LeftSidebar, WorkbenchHeader, GlobalInboxView, ProjectLedgerView, InlineHarnessMicroCards, TaskInspectDrawerPane", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const overview = {
        scopeKey: "ai4j-sdk",
        ledgerBackend: "builtin",
        verticals: ["software"],
        stats: {
          totalTasks: 3, activeTasks: 1, inReviewTasks: 1, doneTasks: 1, awaitingRuling: 1,
          openEscalations: 1, facts: 1, decisions: 2, evidence: 1, fleetNodes: 0,
          remoteConnections: 1, blueprints: 0, squadRuns: 0, stateVersion: 5, writerEpoch: 1,
        },
        tasks: [
          {
            taskId: "t-done", title: "Shipped Feature", status: "DONE", updatedAtEpochMs: 100,
          },
          {
            taskId: "t-review", title: "Needs Owner Sign-Off", status: "IN_REVIEW",
            submissionId: "sub-1", submissionDigest: "sha256:deadbeef1234",
            commitSha: "f5d693a661f1", evidenceCount: 2, reviewVerdict: "APPROVED",
            updatedAtEpochMs: 300,
          },
        ],
        executions: [{ executionId: "exe-1", taskId: "t-review", status: "RUNNING" }],
        submissions: [{
          submissionId: "sub-1", taskId: "t-review", submissionDigest: "sha256:deadbeef1234",
          completionClaim: "All tests pass", evidenceIds: ["ev-1", "ev-2"],
        }],
        executionReviews: [{ reviewId: "rev-1", submissionId: "sub-1", taskId: "t-review", verdict: "APPROVED" }],
        consents: [],
        escalations: [{ escalationId: "esc-1", taskId: "t-review", question: "Deploy now?", status: "OPEN", options: ["Yes", "Hold"] }],
        facts: [{ factId: "f-1", statement: "Java 8 baseline required", source: "ci", confidence: "HIGH" }],
        decisions: [
          { decisionId: "d-1", question: "Transport protocol", chosenOption: "SSE ticket", status: "ACCEPTED", rationale: "No URL token leak" },
          { decisionId: "d-2", question: "External ha CLI", chosenOption: "Spawn subprocess", status: "REJECTED", rationale: "Violates zero external CLI rule" },
        ],
        evidence: [{ evidenceId: "ev-1", taskId: "t-review", kind: "test", summary: "1052 tests pass" }],
        relations: [], works: [], todos: [], agentBlueprints: [], squadRuns: [], fleetNodes: [], remoteNodes: [], events: [],
      }

      const microCards = deriveLocalWorkspaceMicroCards(overview as never, "/ws/ai4j-sdk", "ai4j-sdk")
      expect(microCards.length).toBe(2)

      // Idle micro-cards render empty
      const idleMicroHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <InlineHarnessMicroCards
            items={[]}
            workspacePath="/ws/ai4j-sdk"
            onApproveItem={async () => {}}
            onRejectItem={async () => {}}
            onAnswerEscalation={async () => {}}
            onResolveDecision={async () => {}}
            onSaveSecretLocally={async () => {}}
            onInspectTask={() => {}}
          />
        </I18nextProvider>,
      )
      expect(idleMicroHtml).toBe("")

      // Active micro-cards + local secret entry render cleanly with password input
      const activeMicroHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <InlineHarnessMicroCards
            items={microCards}
            workspacePath="/ws/ai4j-sdk"
            showSecretEntry
            onApproveItem={async () => {}}
            onRejectItem={async () => {}}
            onAnswerEscalation={async () => {}}
            onResolveDecision={async () => {}}
            onSaveSecretLocally={async () => {}}
            onInspectTask={() => {}}
          />
        </I18nextProvider>,
      )
      expect(activeMicroHtml).toContain("Needs Owner Sign-Off")
      expect(activeMicroHtml).toContain("Deploy now?")
      expect(activeMicroHtml).toContain('type="password"')
      expect(activeMicroHtml).toContain('data-testid="iceberg-secret-entry-card"')

      // ProjectLedgerView: strictly 2 tabs (Progress / Consensus), zero manual create-task button
      const ledgerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ProjectLedgerView
            client={{ request: async () => ({ query: "", totalMatches: 0, decisions: [], facts: [], tasks: [], evidence: [], submissions: [] }) } as never}
            overview={overview as never}
            activeWorkspacePath="/ws/ai4j-sdk"
            selectedTaskId="t-review"
            onSelectTask={() => {}}
            onRefresh={() => {}}
            onApproveTask={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(ledgerHtml).toContain('data-testid="ledger-subtab-progress"')
      expect(ledgerHtml).toContain('data-testid="ledger-subtab-consensus"')
      expect(ledgerHtml).toContain("Needs Attention")
      expect(ledgerHtml).toContain("Needs Owner Sign-Off")
      expect(ledgerHtml).not.toContain("Create Task")
      expect(ledgerHtml).not.toContain("新建任务")

      // GlobalInboxView
      const inboxHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <GlobalInboxView
            inbox={mergeGlobalInboxSources({
              workspacesScanned: 2, totalCount: microCards.length,
              counts: { escalation: 1, decision: 0, approval: 1, exception: 0 },
              items: microCards,
            })}
            activeWorkspacePath="/ws/ai4j-sdk"
            onRefresh={() => {}}
            onSelectWorkspace={() => {}}
            onInspectTask={() => {}}
            onApproveItem={async () => {}}
            onRejectItem={async () => {}}
            onAnswerEscalation={async () => {}}
            onResolveDecision={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(inboxHtml).toContain('data-testid="iceberg-global-inbox"')
      expect(inboxHtml).toContain("f5d693a")
      expect(inboxHtml).toContain("Approve &amp; Sign")

      // TaskInspectDrawerPane
      const drawerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TaskInspectDrawerPane
            client={{} as never}
            overview={overview as never}
            selectedTaskId="t-review"
            activeWorkspacePath="/ws/ai4j-sdk"
            onSelectTaskId={() => {}}
            onRefresh={() => {}}
          />
        </I18nextProvider>,
      )
      expect(drawerHtml).toContain('data-testid="iceberg-task-drawer"')
      expect(drawerHtml).toContain("f5d693a")
      expect(drawerHtml).toContain("Stop Worker")

      // LeftSidebar unique global Inbox + bottom 3 utility buttons
      const sidebarHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar
              open
              onToggleOpen={() => {}}
              brandSlot={<span>AI4J</span>}
              brandMarkOnly={<span>A</span>}
              navPage="workbench"
              workbenchTab="chat"
              onSelectNav={() => {}}
              pluginMainPanels={[]}
              enabledPluginCount={0}
              harnessAlertCount={2}
              workspaceName="ai4j-sdk"
              workspacePath="/ws/ai4j-sdk"
              workspaces={[]}
              sessions={[]}
              activeSessionId={null}
              activeSessionBusy={false}
              activePendingApprovalCount={0}
              activePendingQuestionCount={0}
              connected
              theme="dark"
              onToggleTheme={() => {}}
              onNewSession={() => {}}
              onRefresh={() => {}}
              onSwitchWorkspace={() => {}}
              onOpenCreateWorkspace={() => {}}
              onRemoveWorkspace={async () => {}}
              onResumeSession={() => {}}
              onRenameSession={async () => {}}
              onPinSession={async () => {}}
              onArchiveSession={async () => {}}
              onAutoTitleSession={async () => {}}
              onDeleteSession={async () => {}}
              onCopySessionId={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(sidebarHtml).toContain('data-testid="nav-global-inbox"')
      expect(sidebarHtml).toContain('data-testid="nav-global-inbox-badge"')
      expect(sidebarHtml).toContain('data-testid="nav-utility-knowledge"')
      expect(sidebarHtml).toContain('data-testid="nav-utility-capabilities"')
      expect(sidebarHtml).toContain('data-testid="nav-utility-settings"')

      // WorkbenchHeader: binary Chat | Ledger + idle-invisible ambient pulse
      const headerIdle = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              navPage="workbench"
              workbenchTab="chat"
              showWorkbenchTabs={false}
              isEmptyLanding={false}
              isMobileViewport={false}
              isMac={false}
              workspaceName="ai4j-sdk"
              activeWorkspacePath="/ws/ai4j-sdk"
              hasPairedDeviceToken={false}
              modeInfo={{ label: "Daily Dev", desc: "", icon: null }}
              agentsSnapshot={null}
              jobs={{ jobs: [], runningCount: 0, totalCount: 0 }}
              files={[]}
              deliverables={[]}
              activeGoal={null}
              enabledPluginCount={0}
              turnsCount={1}
              trajectoryCount={0}
              pluginConversationViews={[]}
              rightDockOpen={false}
              rightDockTab="overview"
              daemonReconnect={null}
              connectError={null}
              ambientRunningCount={0}
              ambientPendingCount={0}
              onOpenMobileDrawer={() => {}}
              onSelectNavPage={() => {}}
              onSelectWorkbenchTab={() => {}}
              onOpenRightDockTab={() => {}}
              onToggleRightDock={() => {}}
              onReconnectDaemon={() => {}}
              onExportMarkdown={() => {}}
              onOpenCommandPalette={() => {}}
              onUndo={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(headerIdle).toContain('data-testid="workbench-tab-chat"')
      expect(headerIdle).toContain('data-testid="workbench-tab-ledger"')
      expect(headerIdle).not.toContain('data-testid="workbench-ambient-pulse"')

      const headerActive = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              navPage="workbench"
              workbenchTab="chat"
              showWorkbenchTabs={false}
              isEmptyLanding={false}
              isMobileViewport={false}
              isMac={false}
              workspaceName="ai4j-sdk"
              activeWorkspacePath="/ws/ai4j-sdk"
              hasPairedDeviceToken={false}
              modeInfo={{ label: "Daily Dev", desc: "", icon: null }}
              agentsSnapshot={null}
              jobs={{ jobs: [], runningCount: 0, totalCount: 0 }}
              files={[]}
              deliverables={[]}
              activeGoal={null}
              enabledPluginCount={0}
              turnsCount={1}
              trajectoryCount={0}
              pluginConversationViews={[]}
              rightDockOpen={false}
              rightDockTab="overview"
              daemonReconnect={null}
              connectError={null}
              ambientRunningCount={2}
              ambientPendingCount={1}
              onOpenMobileDrawer={() => {}}
              onSelectNavPage={() => {}}
              onSelectWorkbenchTab={() => {}}
              onOpenRightDockTab={() => {}}
              onToggleRightDock={() => {}}
              onReconnectDaemon={() => {}}
              onExportMarkdown={() => {}}
              onOpenCommandPalette={() => {}}
              onUndo={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(headerActive).toContain('data-testid="workbench-ambient-pulse"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
