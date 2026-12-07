import { describe, expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { NextGenPreviewShell } from "../src/components/next-gen-preview/NextGenPreviewShell"
import { AppearanceSettingsPanel } from "../src/components/settings/AppearanceSettingsPanel"
import { NextGenPreviewToggleCard } from "../src/components/settings/NextGenPreviewToggleCard"
import { nextGenPreviewEn, nextGenPreviewZh } from "../src/i18n/nextGenPreviewLocales"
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
  filterDecisions,
  filterDelegations,
  isValidBotProjectBinding,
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
    expect(html).toContain("信箱")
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
  })
})
