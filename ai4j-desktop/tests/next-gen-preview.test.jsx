import { describe, expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { NextGenAutomationView } from "../src/components/next-gen-preview/NextGenAutomationView"
import { NextGenCentersView } from "../src/components/next-gen-preview/NextGenCentersView"
import { NextGenDecisionCard } from "../src/components/next-gen-preview/NextGenDecisionCard"
import { NextGenExtensionsView } from "../src/components/next-gen-preview/NextGenExtensionsView"
import { NextGenPreviewShell } from "../src/components/next-gen-preview/NextGenPreviewShell"
import { NextGenRightDrawer } from "../src/components/next-gen-preview/NextGenRightDrawer"
import {
  buildNextGenSettingsExtraGroups,
  renderNextGenSettingsInfraSection,
  SETTINGS_NG_CENTERS_ID,
  SETTINGS_NG_LOCAL_HUB_ID,
  SETTINGS_NG_RUNTIMES_ID,
  SETTINGS_NG_TRUST_ID,
} from "../src/components/next-gen-preview/NextGenSettingsInfraPanels"
import { NextGenTasksStage } from "../src/components/next-gen-preview/NextGenTasksAndLedgerStage"
import { AppearanceSettingsPanel } from "../src/components/settings/AppearanceSettingsPanel"
import { NextGenPreviewToggleCard } from "../src/components/settings/NextGenPreviewToggleCard"
import { nextGenPreviewEn, nextGenPreviewZh } from "../src/i18n/nextGenPreviewLocales"
import {
  buildWizardLoginPayload,
  loadProjectLedgerBindings,
  loadRemoteCenters,
  removeRemoteCenter,
  resolveProjectLedgerMode,
  resolveWizardAuthFields,
  saveProjectLedgerBindings,
  saveRemoteCenters,
  upsertRemoteCenter,
} from "../src/lib/nextGenCenterStore"
import {
  readNextGenPreviewEnabled,
  setNextGenPreviewEnabled,
  subscribeNextGenPreview,
} from "../src/lib/nextGenPreviewFlag"
import {
  aggregateProjectWorkspace,
  buildPreviewDaReportHtml,
  buildPreviewExplainerHtml,
  computeSourceHealthAlerts,
  dispatchLiveDecisionAction,
  filterDecisions,
  filterDelegations,
  isValidBotProjectBinding,
  mergeLiveWithOverlays,
} from "../src/lib/projectLedgerSource"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v, next))
    } else {
      keys.push(next)
    }
  }
  return keys.sort()
}

describe("Next-Gen Workbench Preview", () => {
  test("i18n zh-CN and en dictionaries maintain strict 1:1 leaf key parity", () => {
    expect(collectLeafKeys(nextGenPreviewZh)).toEqual(collectLeafKeys(nextGenPreviewEn))
  })

  test("preview flag defaults to false and notifies subscribers on state changes", () => {
    expect(readNextGenPreviewEnabled()).toBe(false)
    const seen = []
    const unsub = subscribeNextGenPreview((val) => seen.push(val))
    setNextGenPreviewEnabled(true)
    setNextGenPreviewEnabled(false)
    unsub()
    expect(seen).toEqual([true, false])
  })

  test("enforces 0-or-1 project boundary per Bot and surfaces offline Hub health alerts", () => {
    expect(isValidBotProjectBinding(null)).toBe(true)
    expect(isValidBotProjectBinding("proj-payment-core")).toBe(true)
    expect(isValidBotProjectBinding(["proj-a"])).toBe(true)
    expect(isValidBotProjectBinding(["proj-a", "proj-b"])).toBe(false)

    const aggregated = aggregateProjectWorkspace({
      workspaceName: "ai4j-sdk",
      activeWorkspacePath: "/repo/ai4j-sdk",
      workspaces: [],
      sessions: [],
      activeSessionId: null,
      liveTurns: [],
      harnessOverview: null,
      includePreviewScenarios: true,
    })

    expect(aggregated.projects.length).toBeGreaterThanOrEqual(3)
    expect(aggregated.healthAlerts.length).toBe(1)
    expect(aggregated.healthAlerts[0].affectedProjects).toContain("partner-risk-engine")

    const onlineOnly = aggregated.projects.map((p) => ({
      ...p,
      sync: { ...p.sync, health: "online" },
    }))
    expect(computeSourceHealthAlerts(onlineOnly)).toEqual([])
  })

  test("filters delegations by pure status/ownership and decisions by project/kind", () => {
    const aggregated = aggregateProjectWorkspace({
      workspaceName: "ai4j-sdk",
      activeWorkspacePath: "/repo/ai4j-sdk",
      workspaces: [],
      sessions: [],
      activeSessionId: null,
      liveTurns: [],
      harnessOverview: null,
      includePreviewScenarios: true,
    })

    const mineInReview = filterDelegations(aggregated.delegations, {
      projectId: "proj-payment-core",
      status: "in_review",
      ownership: "mine",
    })
    expect(mineInReview.map((d) => d.id)).toEqual(["T-204"])

    const peerDecisions = filterDecisions(aggregated.decisions, {
      projectId: "proj-payment-core",
      kind: "peer_trust",
    })
    expect(peerDecisions.length).toBe(1)
    expect(peerDecisions[0].peerRequest?.scope).toBe("read_only_sandbox")
  })

  test("generates self-contained HTML evidence artifacts for HA explainer and da reports", () => {
    const explainer = buildPreviewExplainerHtml({
      taskId: "T-204",
      title: "Idempotency fix",
      submissionDigest: "sha256:abc123",
      reviewer: "luna",
      checksPassed: "18/18",
      summary: "Safe retry guard",
    })
    expect(explainer).toContain("<!doctype html>")
    expect(explainer).toContain("sha256:abc123")
    expect(explainer).toContain("luna")

    const daHtml = buildPreviewDaReportHtml({
      caseName: "retry.yaml",
      passedSteps: 4,
      totalSteps: 4,
      durationMs: 900,
      targetUrl: "http://127.0.0.1:4173",
    })
    expect(daHtml).toContain("PASS 4/4")
    expect(daHtml).toContain("retry.yaml")
  })

  test("mounts canonical Preview toggle inside Settings Appearance panel", () => {
    const cardHtml = renderToStaticMarkup(<NextGenPreviewToggleCard />)
    expect(cardHtml).toContain("nextgen-preview-toggle")

    const appearanceHtml = renderToStaticMarkup(
      <AppearanceSettingsPanel
        settings={null}
        activeLocale="zh-CN"
        onUpdateSection={async () => {}}
      />,
    )
    expect(appearanceHtml).toContain("nextgen-preview-settings-card")
    expect(appearanceHtml).toContain("nextgen-preview-toggle")
  })

  test("renders clean NextGenPreviewShell with collapsed right drawer and zero header preview toggle", () => {
    const html = renderToStaticMarkup(
      <NextGenPreviewShell
        isMac={false}
        workspaceName="ai4j-sdk"
        activeWorkspacePath={null}
        workspaces={[]}
        sessions={[]}
        activeSessionId={null}
        liveTurns={[]}
        harnessOverview={null}
        harnessCtx={null}
        mcpServerCount={2}
        knowledgeElement={<div>KB</div>}
        memoryElement={<div>MEM</div>}
        pluginsElement={<div>PLUGINS</div>}
        settingsElement={<div>SETTINGS</div>}
        liveChatCanvas={<div data-testid="classic-chat-canvas">CLASSIC_STREAM</div>}
        onOpenCommandPalette={() => {}}
        onSwitchWorkspace={() => {}}
        onResumeSession={() => {}}
        onNewSession={() => {}}
        onSendLiveMessage={() => {}}
        onOpenCreateWorkspace={() => {}}
        onToast={() => {}}
      />,
    )

    expect(html).toContain("nextgen-preview-shell")
    expect(html).toContain("nextgen-left-rail")
    expect(html).toContain("nextgen-nav-inbox")
    expect(html).toContain("nextgen-nav-automation")
    expect(html).toContain("nextgen-nav-knowledge")
    expect(html).toContain("nextgen-nav-memory")
    expect(html).toContain("nextgen-nav-extensions")
    expect(html).not.toContain("nextgen-nav-capabilities")
    expect(html).toContain("nextgen-top-header")
    expect(html).toContain("nextgen-nav-settings")
    expect(html).toContain("collapsed-turn-turn-pay-1")
    expect(html).toContain("open-explainer-dec-t204-accept")
    expect(html).toContain("open-da-report-dec-t204-accept")
    expect(html).toContain("flywheel-rework-dec-t204-accept")
    // Right drawer starts strictly collapsed
    expect(html).not.toContain("nextgen-right-drawer")
    // Header must NOT contain a Classic/Preview switch pill
    expect(html).not.toContain("切回经典")

    // When connected to a real workspace, Next-Gen Preview mounts Classic's native chat canvas directly
    const liveHtml = renderToStaticMarkup(
      <NextGenPreviewShell
        isMac={false}
        workspaceName="ai4j-sdk"
        activeWorkspacePath="/repo/ai4j-sdk"
        workspaces={[]}
        sessions={[]}
        activeSessionId={null}
        liveTurns={[]}
        harnessOverview={null}
        harnessCtx={null}
        mcpServerCount={2}
        knowledgeElement={<div>KB</div>}
        memoryElement={<div>MEM</div>}
        pluginsElement={<div>PLUGINS</div>}
        settingsElement={<div>SETTINGS</div>}
        liveChatCanvas={<div data-testid="classic-chat-canvas">CLASSIC_STREAM</div>}
        onOpenCommandPalette={() => {}}
        onSwitchWorkspace={() => {}}
        onResumeSession={() => {}}
        onNewSession={() => {}}
        onSendLiveMessage={() => {}}
        onOpenCreateWorkspace={() => {}}
        onToast={() => {}}
      />,
    )
    expect(liveHtml).toContain("classic-chat-canvas")
    expect(liveHtml).toContain("CLASSIC_STREAM")
  })

  test("B-01: reactively merges late-arriving live turns, sessions, tasks, and decisions while preserving scenario overlays", () => {
    const emptyOverlays = {
      projectSyncOverrides: {},
      localSessionsByProject: {
        "proj-payment-core": [
          {
            sessionId: "sess-user-local-1",
            projectId: "proj-payment-core",
            title: "用户新建场景会话",
            updatedAt: "刚刚",
            active: true,
          },
        ],
      },
      localDelegations: [],
      delegationOverrides: {},
      decisionStatusOverrides: {},
      localTurns: [],
      l0TurnOverrides: {},
    }

    const hydrated = aggregateProjectWorkspace({
      workspaceName: "ai4j-sdk",
      activeWorkspacePath: "/repo/ai4j-sdk",
      workspaces: [],
      sessions: [{ sessionId: "live-sess-42", summary: "真实守护会话", updatedAt: Date.now() }],
      activeSessionId: "live-sess-42",
      liveTurns: [
        { id: "u1", role: "user", timestamp: "16:00", text: "检查支付幂等" },
        { id: "a1", role: "assistant", timestamp: "16:00", text: "已完成真实推理回复" },
      ],
      harnessOverview: {
        tasks: [
          {
            taskId: "task_live_99",
            title: "真实待验收任务",
            status: "IN_REVIEW",
            submissionId: "sub_99",
          },
        ],
        submissions: [
          {
            submissionId: "sub_99",
            taskId: "task_live_99",
            completionClaim: "All tests green",
            submissionDigest: "sha256:live99",
          },
        ],
        escalations: [
          {
            escalationId: "esc_1",
            question: "是否升级协议版本？",
            status: "OPEN",
          },
        ],
        decisions: [
          {
            decisionId: "dec_1",
            question: "选择存储引擎",
            status: "PROPOSED",
          },
        ],
      },
      includePreviewScenarios: true,
    })

    const merged = mergeLiveWithOverlays(hydrated, emptyOverlays)
    expect(merged.turns.some((t) => t.conclusion === "已完成真实推理回复" && t.sessionId === "live-sess-42")).toBe(true)
    expect(merged.delegations.some((d) => d.id === "task_live_99" && d.status === "in_review")).toBe(true)
    expect(merged.decisions.some((d) => d.liveRef?.kind === "escalation" && d.liveRef.id === "esc_1")).toBe(true)
    expect(merged.decisions.some((d) => d.liveRef?.kind === "decision" && d.liveRef.id === "dec_1")).toBe(true)
    expect(
      merged.decisions.some(
        (d) => d.liveRef?.kind === "task" && d.liveRef.id === "task_live_99" && d.liveRef.submissionId === "sub_99",
      ),
    ).toBe(true)
    // Non-live scenario session survives baseData refreshes
    const payProj = merged.projects.find((p) => p.id === "proj-payment-core")
    expect(payProj?.sessions.some((s) => s.sessionId === "sess-user-local-1")).toBe(true)
  })

  test("B-02: dispatches live Harness governance mutations to daemon client and fails closed on error", async () => {
    const calls = []
    const mockClient = {
      answerEscalation: async (payload) => {
        calls.push(["answerEscalation", payload])
      },
      resolveHarnessDecision: async (id, status) => {
        calls.push(["resolveHarnessDecision", id, status])
      },
      completeHarnessTask: async (taskId, submissionId, actor) => {
        calls.push(["completeHarnessTask", taskId, submissionId, actor])
      },
    }

    expect(
      await dispatchLiveDecisionAction(
        {
          id: "live-esc-1",
          kind: "escalation",
          projectId: "/repo",
          projectName: "ai4j-sdk",
          title: "Q",
          summary: "S",
          createdAt: "now",
          status: "pending",
          liveRef: { kind: "escalation", id: "esc_1" },
        },
        "approve",
        mockClient,
      ),
    ).toBe(true)

    expect(
      await dispatchLiveDecisionAction(
        {
          id: "live-dec-1",
          kind: "decision_proposal",
          projectId: "/repo",
          projectName: "ai4j-sdk",
          title: "D",
          summary: "S",
          createdAt: "now",
          status: "pending",
          liveRef: { kind: "decision", id: "dec_1" },
        },
        "reject",
        mockClient,
      ),
    ).toBe(true)

    expect(
      await dispatchLiveDecisionAction(
        {
          id: "live-task-1",
          kind: "acceptance",
          projectId: "/repo",
          projectName: "ai4j-sdk",
          taskId: "task_99",
          title: "T",
          summary: "S",
          createdAt: "now",
          status: "pending",
          liveRef: { kind: "task", id: "task_99", submissionId: "sub_99" },
        },
        "approve",
        mockClient,
      ),
    ).toBe(true)

    expect(calls).toEqual([
      ["answerEscalation", { escalationId: "esc_1", answer: "Approved" }],
      ["resolveHarnessDecision", "dec_1", "REJECTED"],
      ["completeHarnessTask", "task_99", "sub_99", "agent:ceo"],
    ])

    // Fail closed when daemon client is missing or rejects
    await expect(
      dispatchLiveDecisionAction(
        {
          id: "live-esc-fail",
          kind: "escalation",
          projectId: "/repo",
          projectName: "ai4j-sdk",
          title: "Q",
          summary: "S",
          createdAt: "now",
          status: "pending",
          liveRef: { kind: "escalation", id: "esc_2" },
        },
        "approve",
        null,
      ),
    ).rejects.toThrow("not connected")

    // Non-live scenario item returns false without touching daemon client
    expect(
      await dispatchLiveDecisionAction(
        {
          id: "dec-local",
          kind: "acceptance",
          projectId: "proj-payment-core",
          projectName: "payment-core",
          title: "Local",
          summary: "S",
          createdAt: "now",
          status: "pending",
        },
        "approve",
        mockClient,
      ),
    ).toBe(false)
  })

  test("v2 multi-center store defaults to 0 remote centers, supports multiple centers, and strips forbidden credentials", () => {
    const bag = new Map()
    const memStore = {
      getItem: (k) => bag.get(k) ?? null,
      setItem: (k, v) => bag.set(k, v),
    }

    // Always starts empty because Local Ledger is built-in and independent
    expect(loadRemoteCenters(memStore)).toEqual([])

    let centers = upsertRemoteCenter([], {
      id: "c-acme",
      name: "Acme Center",
      baseUrl: "https://hub.acme.internal",
      basePath: "/api/harness",
      isSameOrigin: false,
      password: "must-be-stripped",
      openaiApiKey: "sk-must-not-persist",
    })
    centers = upsertRemoteCenter(centers, {
      id: "c-home",
      name: "Home GPU Hub",
      baseUrl: "http://10.144.0.2:8080",
      basePath: "/api/harness",
      isSameOrigin: false,
    })
    saveRemoteCenters(centers, memStore)

    const reloaded = loadRemoteCenters(memStore)
    expect(reloaded.map((c) => c.id)).toEqual(["c-acme", "c-home"])
    expect("password" in reloaded[0]).toBe(false)
    expect("openaiApiKey" in reloaded[0]).toBe(false)

    const afterRemove = removeRemoteCenter(reloaded, "c-acme")
    expect(afterRemove.map((c) => c.id)).toEqual(["c-home"])

    saveProjectLedgerBindings(
      { "proj-notes-cli": { mode: "remote", centerId: "c-home", projectKey: "personal/notes" } },
      memStore,
    )
    expect(loadProjectLedgerBindings(memStore)["proj-notes-cli"]).toEqual({
      mode: "remote",
      centerId: "c-home",
      projectKey: "personal/notes",
    })
  })

  test("v2 2-step wizard resolves ONLY auth fields required by detected server method", () => {
    expect(
      resolveWizardAuthFields({
        providerId: "local",
        displayName: "Local",
        authMode: "LOCAL_SINGLE_OWNER",
        loginSupported: true,
        logoutSupported: true,
        tokenRevocationSupported: false,
        directorySupported: false,
        multiTenantSupported: false,
        loginFields: [],
        metadata: {},
      }),
    ).toEqual([])

    const oidcManifest = {
      providerId: "oidc",
      displayName: "Company SSO",
      authMode: "OIDC_SSO",
      loginSupported: true,
      logoutSupported: true,
      tokenRevocationSupported: false,
      directorySupported: false,
      multiTenantSupported: false,
      loginFields: ["token"],
      metadata: {},
    }
    expect(resolveWizardAuthFields(oidcManifest, { manualToken: false })).toEqual([])
    expect(resolveWizardAuthFields(oidcManifest, { manualToken: true })).toEqual(["token"])

    const singleTenantPwd = {
      providerId: "pwd",
      displayName: "Password",
      authMode: "PASSWORD_TOKEN",
      loginSupported: true,
      logoutSupported: true,
      tokenRevocationSupported: false,
      directorySupported: false,
      multiTenantSupported: false,
      loginFields: [],
      metadata: {},
    }
    expect(resolveWizardAuthFields(singleTenantPwd)).toEqual(["username", "password"])

    const multiTenantPwd = { ...singleTenantPwd, multiTenantSupported: true }
    expect(resolveWizardAuthFields(multiTenantPwd)).toEqual(["tenantId", "username", "password"])
    expect(
      buildWizardLoginPayload(multiTenantPwd, {
        tenantId: "acme",
        username: "alice",
        password: "secret",
      }),
    ).toEqual({
      providerId: "pwd",
      type: "PASSWORD",
      tenantId: "acme",
      username: "alice",
      password: "secret",
    })
  })

  test("v2 renders quiet default Centers list, collapsed Automation rows, and zero-intrusion opt-in Tasks", () => {
    const uninitLive = {
      id: "/repo/scratch",
      name: "scratch",
      live: true,
      unreadDecisions: 0,
      sync: {
        mode: "local_only",
        hubUrl: "",
        hubLabel: "",
        projectKey: "scratch",
        governanceMode: "lightweight",
        isolatePersonalMemory: true,
        health: "online",
      },
      sessions: [],
    }
    expect(resolveProjectLedgerMode(uninitLive, null, null)).toBe("none")
    expect(
      resolveProjectLedgerMode(uninitLive, null, {
        tasks: [{ taskId: "t1" }],
      }),
    ).toBe("local")

    const centersHtml = renderToStaticMarkup(
      <NextGenCentersView
        remoteCenters={[]}
        onOpenAddCenter={() => {}}
        onRemoveCenter={() => {}}
        onOpenLocalHubDrawer={() => {}}
        onToast={() => {}}
      />,
    )
    expect(centersHtml).toContain("nextgen-local-ledger-row")
    expect(centersHtml).toContain("nextgen-add-center-btn")
    expect(centersHtml).toContain("nextgen-open-local-hub-btn")
    // Auth forms and LocalHub/Mesh cards must NOT render in the quiet default list
    expect(centersHtml).not.toContain("center-auth-shell")
    expect(centersHtml).not.toContain("local-hub-card")

    const autoHtml = renderToStaticMarkup(<NextGenAutomationView ctx={null} />)
    expect(autoHtml).toContain("nextgen-automation-pulse")
    expect(autoHtml).toContain("nextgen-auto-row-ambient")
    expect(autoHtml).toContain("nextgen-auto-row-sentinel")
    expect(autoHtml).toContain("nextgen-auto-row-dream")

    const optInHtml = renderToStaticMarkup(
      <NextGenTasksStage
        projectId="proj-notes-cli"
        projectName="notes-cli"
        ledgerMode="none"
        delegations={[]}
        ledgerEntries={[]}
        selectedTaskId={null}
        onSelectTask={() => {}}
        onOpenCreateTask={() => {}}
      />,
    )
    expect(optInHtml).toContain("nextgen-ledger-optin")
    expect(optInHtml).toContain("nextgen-enable-local-ledger-btn")
    expect(optInHtml).toContain("nextgen-connect-remote-ledger-btn")
  })

  test("v3 separates Extensions, Settings infra panels, Escalation custom reply, and Dual-Layer Right Workspace", async () => {
    // Pure Extensions view (3 tabs only)
    const extHtml = renderToStaticMarkup(
      <NextGenExtensionsView
        activeSubTab="plugins"
        onChangeSubTab={() => {}}
        pluginsElement={<div>PLUGINS_LIST</div>}
        harnessCtx={null}
        mcpServerCount={3}
      />,
    )
    expect(extHtml).toContain("nextgen-extensions-stage")
    expect(extHtml).toContain("nextgen-ext-tab-plugins")
    expect(extHtml).toContain("nextgen-ext-tab-agents")
    expect(extHtml).toContain("nextgen-ext-tab-presets")
    expect(extHtml).toContain("PLUGINS_LIST")

    // Settings infrastructure groups & panels
    const groups = buildNextGenSettingsExtraGroups((k) => k)
    const allIds = groups.flatMap((g) => g.items.map((i) => i.id))
    expect(allIds).toEqual([
      SETTINGS_NG_RUNTIMES_ID,
      SETTINGS_NG_CENTERS_ID,
      SETTINGS_NG_LOCAL_HUB_ID,
      SETTINGS_NG_TRUST_ID,
    ])
    const localHubSettingsHtml = renderToStaticMarkup(
      renderNextGenSettingsInfraSection({
        activeId: SETTINGS_NG_LOCAL_HUB_ID,
        harnessCtx: null,
        remoteCenters: [],
        onOpenAddCenter: () => {},
        onRemoveCenter: () => {},
        onSelectSettingsSection: () => {},
        hostAcceptEnabled: true,
        onToggleHostAccept: () => {},
        trustGrants: [],
        onTogglePeerReadAuto: () => {},
        onToast: () => {},
        t: (k) => k,
      }),
    )
    expect(localHubSettingsHtml).toContain("nextgen-settings-local-hub")

    // Escalation free-text reply UI & live RPC payload
    const escalationDecision = {
      id: "live-esc-v3",
      kind: "escalation",
      projectId: "/repo",
      projectName: "ai4j-sdk",
      title: "是否切到 v2 接口？",
      summary: "等待 CEO 回复",
      createdAt: "now",
      status: "pending",
      liveRef: { kind: "escalation", id: "esc_v3" },
    }
    const cardHtml = renderToStaticMarkup(
      <NextGenDecisionCard
        decision={escalationDecision}
        onOpenEvidence={() => {}}
        onOpenCodeDiff={() => {}}
        onApprove={() => {}}
        onReject={() => {}}
        onFlywheelRework={() => {}}
      />,
    )
    expect(cardHtml).toContain("escalation-reply-input-live-esc-v3")
    expect(cardHtml).toContain("escalation-reply-send-live-esc-v3")

    const sent = []
    await dispatchLiveDecisionAction(
      escalationDecision,
      "approve",
      {
        answerEscalation: async (payload) => sent.push(payload),
        resolveHarnessDecision: async () => {},
        completeHarnessTask: async () => {},
      },
      { replyText: "同意切换到 v2，同时保留 14 天灰度" },
    )
    expect(sent).toEqual([
      { escalationId: "esc_v3", answer: "同意切换到 v2，同时保留 14 天灰度" },
    ])

    // Dual-Layer Right Workspace header (Changes / Files / Preview + Evidence, NO local_hub)
    const drawerHtml = renderToStaticMarkup(
      <NextGenRightDrawer
        open
        width={460}
        dragging={false}
        activeTab="evidence"
        activePluginKey={null}
        isLiveProject={false}
        evidenceArtifacts={[]}
        activeEvidenceId={null}
        diffFiles={[]}
        selectedTask={null}
        activeBot={null}
        activeGroup={null}
        onSelectTab={() => {}}
        onSelectFileTab={() => {}}
        onSelectPluginTab={() => {}}
        onSelectEvidence={() => {}}
        onOpenFullscreenEvidence={() => {}}
        onToggleBotField={() => {}}
        onClose={() => {}}
      />,
    )
    expect(drawerHtml).toContain("drawer-tab-evidence")
    expect(drawerHtml).toContain("drawer-tab-changes")
    expect(drawerHtml).toContain("drawer-tab-files")
    expect(drawerHtml).toContain("drawer-tab-preview")
    expect(drawerHtml).not.toContain("nextgen-local-hub-drawer")
  })
})
