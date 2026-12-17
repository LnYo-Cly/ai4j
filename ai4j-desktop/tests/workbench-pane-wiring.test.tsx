import { afterEach, describe, expect, mock, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act, useState } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))
import type { DesktopDaemonClient } from "../src/api/client"
import { HttpStatusError, type HttpTransport } from "../src/api/http"
import { createNativeHaClient } from "../src/api/nativeHaClient"
import { createScheduleAutomationClientFromDaemon } from "../src/api/scheduleAutomationClient"
import { HarnessLedgerTab } from "../src/components/control-plane/HarnessGovernanceTabs"
import type { HarnessSubViewContext } from "../src/components/control-plane/harnessShared"
import { HarnessView } from "../src/components/HarnessView"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { ModelConfigPopover } from "../src/components/ModelConfigPopover"
import { ModelsAndRuntimesPanel } from "../src/components/settings/ModelsAndRuntimesPanel"
import { KnowledgeHeaderBar } from "../src/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeTreeSidebar } from "../src/components/knowledge/KnowledgeTreeSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { AppSecondaryViews } from "../src/components/workbench/AppSecondaryViews"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import i18n from "../src/i18n"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"
import { formatFileSize } from "../src/lib/utils"
import { DeliverablePackPane } from "../src/panes/DeliverablePackPane"
import { buildFleetEdgeJoinCommand, FleetTopologyPane } from "../src/panes/FleetTopologyPane"
import { createPaneStore } from "../src/panes/paneStore"
import type { DeliverableItem } from "../src/types"
import { installTestDom, makeMockSession, makeSecondaryProps, waitForSelector } from "./helpers/minimalDom"

const SRC_ROOT = resolve(import.meta.dir, "../src")
const cleanups: Array<() => Promise<void> | void> = []
const defaultLang = i18n.language

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
  resetTauriBridgeForTests()
  if (i18n.language !== defaultLang) await i18n.changeLanguage(defaultLang)
})

describe("Desktop ADE pane wiring, dossier unwrap, dynamic schedule client, chrome insets, onboarding, and perf", () => {
  test("DeliverablePackPane switches deliverables inside PaneManager and disables Verify Offline without task/certificate", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    const delA: DeliverableItem = {
      id: "del_1",
      title: "First Report",
      kind: "report",
      content: "Alpha body content",
      createdAtMs: 1_000,
    }
    const delB: DeliverableItem = {
      id: "del_2",
      title: "Second Report",
      kind: "report",
      content: "Beta body content",
      createdAtMs: 2_000,
    }

    paneStore.openPane({
      id: "deliverable:del_1",
      kind: "deliverable",
      title: delA.title,
      workspacePath: "/ws/orders",
      resourceId: "del_1",
    })

    function Host() {
      const [selected, setSelected] = useState<DeliverableItem | null>(delA)
      const session = makeMockSession({
        deliverables: [delA, delB],
        selectedDeliverable: selected,
        set: { ...makeMockSession().set, setSelectedDeliverable: setSelected },
      })
      return (
        <I18nextProvider i18n={i18n}>
          <AppSecondaryViews {...makeSecondaryProps(paneStore, { session: session as never })} />
        </I18nextProvider>
      )
    }

    await act(async () => { root.render(<Host />) })
    const tabB = await waitForSelector(container, '[data-testid="deliverable-pack-tab-del_2"]')
    expect(tabB).toBeTruthy()
    expect(container.textContent).toContain("Alpha body content")

    // Clicking another deliverable tab must update pane.resourceId and switch preview immediately
    await act(async () => {
      tabB!.click()
      await new Promise((r) => setTimeout(r, 20))
    })
    const activeTab = paneStore.getLayoutSnapshot().tabs.find((t) => t.id === "deliverable:del_1")
    expect(activeTab?.resourceId).toBe("del_2")
    expect(activeTab?.title).toBe("Second Report")
    expect(container.textContent).toContain("Beta body content")

    // Verify Offline button is disabled with helpful tooltip when neither certificate nor taskId exists
    const verifyCalls: unknown[] = []
    const transport: HttpTransport = {
      request: async <R,>(method: string, path: string, body?: unknown): Promise<R> => {
        if (method === "GET" && path.startsWith("/harness/audit/certificates")) return { certificates: [] } as R
        if (method === "POST" && path === "/harness/audit/verify") {
          verifyCalls.push(body)
          return { verification: { valid: true, verifiedSliceCount: 0, verifiedEntryCount: 0, certificateVerified: false, failures: [] } } as R
        }
        throw new HttpStatusError(404, `Unhandled ${method} ${path}`)
      },
    }
    const haClient = createNativeHaClient(transport)
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <DeliverablePackPane
            haClient={haClient}
            deliverables={[delA]}
            selectedDeliverable={delA}
            onSelectDeliverable={() => {}}
          />
        </I18nextProvider>,
      )
      await Promise.resolve()
    })

    const verifyBtn = container.querySelector('[data-testid="deliverable-audit-verify-btn"]')
    expect(verifyBtn).toBeTruthy()
    expect(verifyBtn?.hasAttribute("disabled") || verifyBtn?.getAttribute("disabled") !== null).toBe(true)
    expect(verifyBtn?.getAttribute("title")).toContain("certificate")
    await act(async () => { verifyBtn!.click() })
    expect(verifyCalls).toHaveLength(0)
  })

  test("nativeHaClient.getDossier unwraps DossierSourcePage { items } and preserves pagination metadata", async () => {
    const pagedTransport: HttpTransport = {
      request: async <R,>() => ({
        slots: [{ slotId: "slot_1", title: "Architecture", watermark: 12, contentMarkdown: "Stable" }],
        sources: {
          scopeKey: "/ws/orders",
          sinceWatermark: 0,
          nextWatermark: 12,
          totalMatching: 2,
          hasMore: true,
          items: [
            { entityRef: "fact:f1", summary: "SQLite WAL enabled" },
            { entityRef: "decision:d1", summary: "Use PaneStore" },
          ],
        },
      }) as R,
    }
    const haPaged = createNativeHaClient(pagedTransport)
    const pagedRes = await haPaged.getDossier({ scope: "/ws/orders", limit: 2 })
    expect(pagedRes.slots).toHaveLength(1)
    expect(pagedRes.sources).toHaveLength(2)
    expect(pagedRes.nextWatermark).toBe(12)
    expect(pagedRes.totalMatching).toBe(2)
    expect(pagedRes.hasMore).toBe(true)
    expect(pagedRes.sourcesPage?.items).toHaveLength(2)

    // Plain array fallback remains supported
    const arrayTransport: HttpTransport = {
      request: async <R,>() => ({ slots: [], sources: [{ entityRef: "fact:legacy" }] }) as R,
    }
    const arrayRes = await createNativeHaClient(arrayTransport).getDossier()
    expect(arrayRes.sources).toEqual([{ entityRef: "fact:legacy" }])
  })

  test("FleetTopologyPane generates real ai4j-cli serve --fleet-center command (never bogus ai4j fleet join)", async () => {
    await i18n.changeLanguage("en")
    const { container, root, clipboardWrites } = installTestDom(cleanups)

    const built = buildFleetEdgeJoinCommand({
      centerUrl: "https://center.ai4j.internal/",
      token: "fleet-secret-123",
      nodeId: "gpu worker 01",
    })
    expect(built).toBe("ai4j-cli serve --fleet-center https://center.ai4j.internal --fleet-token fleet-secret-123 --fleet-node-id gpu-worker-01")
    expect(built).not.toContain("ai4j fleet join")

    const stubClient = {
      getTarget: () => ({ baseUrl: "http://127.0.0.1:18080", isLocal: true }),
      getAuthToken: () => "live-bearer-token-abc",
      getRemoteStatus: async () => ({ enabled: true, bindHost: "0.0.0.0", port: 18080, publicUrl: "https://hub.example.com", lanUrls: [], allowedHosts: [], pairingActive: false, pairedDeviceCount: 0 }),
    } as unknown as DesktopDaemonClient

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <FleetTopologyPane client={stubClient} initialFleet={null} initialInstances={[]} />
        </I18nextProvider>,
      )
    })

    // Guided onboarding starts collapsed in local standalone mode (zero SVG topology, zero always-open form)
    expect(container.querySelector('[data-testid="fleet-local-mode"]')).toBeTruthy()
    expect(container.querySelector('[data-testid="fleet-topology-svg"]')).toBeNull()
    expect(container.querySelector('[data-testid="fleet-pairing-section"]')).toBeNull()

    const toggleBtn = container.querySelector('[data-testid="fleet-toggle-onboarding-btn"]')
    expect(toggleBtn).toBeTruthy()
    await act(async () => { toggleBtn!.click() })

    // Defaults to Tab 1 (One-click join command)
    const genBtn = container.querySelector('[data-testid="fleet-generate-pair-btn"]')
    expect(genBtn).toBeTruthy()
    await act(async () => {
      genBtn!.click()
      await new Promise((r) => setTimeout(r, 20))
    })

    const cmdEl = container.querySelector('[data-testid="fleet-join-command"]')
    expect(cmdEl?.textContent).toBe("ai4j-cli serve --fleet-center https://hub.example.com --fleet-token live-bearer-token-abc --fleet-node-id edge-node-1")
    expect(container.textContent).not.toContain("ai4j fleet join")

    const copyBtn = container.querySelector('[data-testid="fleet-copy-join-cmd-btn"]')
    await act(async () => { copyBtn!.click() })
    expect(clipboardWrites[0]).toBe("ai4j-cli serve --fleet-center https://hub.example.com --fleet-token live-bearer-token-abc --fleet-node-id edge-node-1")

    // Switch to Manual tab: ACP quick presets prefill defaults and hide unnecessary endpoint URL
    const manualTab = container.querySelector('[data-testid="fleet-onboard-tab-manual"]')
    expect(manualTab).toBeTruthy()
    await act(async () => { manualTab!.click() })
    expect(container.querySelector('[data-testid="fleet-acp-presets"]')).toBeTruthy()
    expect(container.querySelector('[data-testid="fleet-register-endpoint-input"]')).toBeNull()

    const claudePreset = container.querySelector('[data-testid="fleet-preset-claude"]')
    await act(async () => { claudePreset!.click() })
    const nameInput = container.querySelector('[data-testid="fleet-register-name-input"]') as HTMLInputElement | null
    expect(nameInput?.value).toBe("Claude Code")

    // Switching protocol to A2A reveals endpoint URL and hides ACP presets
    const a2aBtn = container.querySelector('[data-testid="fleet-protocol-a2a"]')
    await act(async () => { a2aBtn!.click() })
    expect(container.querySelector('[data-testid="fleet-acp-presets"]')).toBeNull()
    expect(container.querySelector('[data-testid="fleet-register-endpoint-input"]')).toBeTruthy()
  })

  test("HarnessLedgerTab fetches Relations via nativeHaClient.listRelations and LeftSidebar enforces 2-icon workspace toolbar without archive/inline-search", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const navigated: Array<{ nav: string; taskId?: string }> = []
    let relationRequests = 0

    const mockClient = {
      request: async <R,>(method: string, path: string): Promise<R> => {
        if (method === "GET" && path.startsWith("/harness/relations")) {
          relationRequests += 1
          return {
            relations: [
              { relationId: "rel_live_1", type: "DEPENDS_ON", fromKind: "task", fromId: "t2", toKind: "task", toId: "t1" },
            ],
          } as R
        }
        throw new HttpStatusError(404, `Unhandled ${method} ${path}`)
      },
    } as unknown as DesktopDaemonClient

    const ledgerCtx = {
      client: mockClient,
      overview: {
        verticals: [],
        stats: { totalTasks: 2, activeTasks: 1, inReviewTasks: 0, doneTasks: 1, awaitingRuling: 0, openEscalations: 0, facts: 1, decisions: 1, evidence: 0, fleetNodes: 0, remoteConnections: 0, blueprints: 0, squadRuns: 0, stateVersion: 3, writerEpoch: 1 },
        tasks: [
          { taskId: "t1", title: "Retire ProjectArchivePane", status: "DONE", version: 2 },
          { taskId: "t2", title: "Mount Relations in HarnessLedgerTab", status: "ACTIVE", version: 1 },
        ],
        executions: [], submissions: [], executionReviews: [], consents: [], escalations: [],
        facts: [{ factId: "f1", taskId: "t1", statement: "LeftSidebar toolbar reduced to 2 icons" }],
        decisions: [{ decisionId: "d1", question: "Single search entry in LeftSidebar?", chosenOption: "Command Palette (Ctrl K)", status: "ACCEPTED" }],
        evidence: [], relations: [], works: [], todos: [], agentBlueprints: [], squadRuns: [], fleetNodes: [], remoteNodes: [], events: [],
      },
      activeNodeId: "local",
      busyAction: null,
      runAction: async () => {},
      onNavigate: (nav: string, opts?: { taskId?: string }) => navigated.push({ nav, taskId: opts?.taskId }),
      onSwitchToHarnessChat: () => {},
      onSwitchNode: () => {},
      onOpenRuntimeModal: () => {},
      onOpenNodeModal: () => {},
      onToast: () => {},
    } as unknown as HarnessSubViewContext

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <HarnessLedgerTab ctx={ledgerCtx} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 20))
    })

    expect(relationRequests).toBe(1)
    expect(container.querySelector('[data-testid="harness-ledger-relations"]')).toBeTruthy()
    expect(container.querySelector('[data-testid="archive-causal-svg"]')).toBeTruthy()
    const relRow = container.querySelector('[data-testid="harness-relation-row-rel_live_1"]')
    expect(relRow).toBeTruthy()
    expect(relRow?.textContent).toContain("DEPENDS_ON")
    expect(relRow?.textContent).toContain("Retire ProjectArchivePane")
    expect(relRow?.textContent).toContain("Mount Relations in HarnessLedgerTab")

    const taskBtn = relRow?.querySelector("button")
    expect(taskBtn).toBeTruthy()
    await act(async () => { taskBtn!.click() })
    expect(navigated[0]).toEqual({ nav: "work", taskId: "t2" })

    // Verify LeftSidebar workspace toolbar has strictly 2 icon triggers (FolderPlus + MoreHorizontal) and no archive/inline-search buttons
    let createClicked = 0
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar
              open
              onToggleOpen={() => {}}
              brandSlot={<span>AI4J Studio</span>}
              brandMarkOnly={<span>A</span>}
              navPage="workbench"
              workbenchTab="chat"
              onSelectNav={() => {}}
              onOpenCommandPalette={() => {}}
              pluginMainPanels={[]}
              workspaceName="ai4j-sdk"
              workspacePath="/ws/ai4j-sdk"
              workspaces={[]}
              sessions={[{ sessionId: "s1", summary: "Clean sidebar", updatedAt: Date.now() }]}
              activeSessionId="s1"
              activeSessionBusy={false}
              activePendingApprovalCount={0}
              activePendingQuestionCount={0}
              connected
              onNewSession={() => {}}
              onRefresh={() => {}}
              onSwitchWorkspace={() => {}}
              onOpenCreateWorkspace={() => { createClicked += 1 }}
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
    })

    const wsToolbar = container.querySelector('[data-testid="sidebar-workspace-toolbar"]')
    expect(wsToolbar).toBeTruthy()
    expect(wsToolbar!.querySelectorAll("button")).toHaveLength(2)
    expect(wsToolbar!.querySelector('[data-testid="sidebar-create-workspace"]')).toBeTruthy()
    expect(wsToolbar!.querySelector('[data-testid="sidebar-workspace-more"]')).toBeTruthy()
    expect(container.querySelector('[data-testid="nav-project-archive"]')).toBeNull()
    expect(container.querySelector('[aria-label="Search sessions"]')).toBeNull()
    await act(async () => { wsToolbar!.querySelector('[data-testid="sidebar-create-workspace"]')!.click() })
    expect(createClicked).toBe(1)
  })

  test("ScheduleAutomationClient dynamically resolves baseUrl, auth token, and workspace per request", async () => {
    let curBaseUrl = "http://127.0.0.1:18080"
    let curToken = "tok-v1"
    let curWorkspace: string | null = "/ws/alpha"
    const seen: Array<{ url: string; auth: string; workspaceHeader: string }> = []

    const fakeFetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const headers = (init?.headers ?? {}) as Record<string, string>
      seen.push({
        url: String(input),
        auth: headers.Authorization || "",
        workspaceHeader: headers["x-ai4j-workspace"] || headers["X-AI4J-Workspace"] || "",
      })
      return new Response(JSON.stringify({ ok: true, escalations: [] }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      })
    }) as typeof fetch

    const client = createScheduleAutomationClientFromDaemon(
      {
        getTarget: () => ({ baseUrl: curBaseUrl, isLocal: true }),
        getAuthToken: () => curToken,
        getWorkspace: () => curWorkspace,
      },
      { fetchImpl: fakeFetch },
    )

    await client.listCrossChannelEscalations()
    // Mutate daemon target/token/workspace after construction (simulates daemon restart + workspace switch)
    curBaseUrl = "http://127.0.0.1:54321"
    curToken = "tok-v2"
    curWorkspace = "/ws/beta"
    await client.listCrossChannelEscalations()

    expect(seen).toHaveLength(2)
    expect(seen[0].url).toContain("http://127.0.0.1:18080/harness/escalation/resolve-cross-channel")
    expect(seen[0].url).toContain("workspace=%2Fws%2Falpha")
    expect(seen[0].auth).toBe("Bearer tok-v1")
    expect(seen[0].workspaceHeader).toBe("/ws/alpha")

    expect(seen[1].url).toContain("http://127.0.0.1:54321/harness/escalation/resolve-cross-channel")
    expect(seen[1].url).toContain("workspace=%2Fws%2Fbeta")
    expect(seen[1].auth).toBe("Bearer tok-v2")
    expect(seen[1].workspaceHeader).toBe("/ws/beta")
  })

  test("ModelConfigPopover omits placeholder 'not configured' rows and renders Configure Provider CTA calling onOpenModelsPage", async () => {
    await i18n.changeLanguage("en")
    const { doc, root } = installTestDom(cleanups)
    let openedModels = 0
    let closedCount = 0

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelConfigPopover
              open
              onToggle={() => {}}
              onClose={() => { closedCount += 1 }}
              model="not configured"
              protocol="chat"
              reasoningEffort="medium"
              config={{ configured: false, provider: "openai", protocol: "chat", model: "not configured", baseUrl: "" }}
              onSetReasoning={() => {}}
              onSelectModel={async () => {}}
              onFetchModels={async () => ({ models: [] })}
              onOpenModelsPage={() => { openedModels += 1 }}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 30))
    })

    const ctaBtn = await waitForSelector(doc.body, '[data-testid="model-config-configure-provider-btn"]')
    expect(ctaBtn).toBeTruthy()
    expect(ctaBtn?.textContent).toContain("Configure Provider / API Key")
    expect(doc.body.textContent).not.toContain("not configured")

    await act(async () => { ctaBtn!.click() })
    expect(closedCount).toBe(1)
    expect(openedModels).toBe(1)
  })

  test("ModelConfigPopover never fabricates a ghost openai-default model or reasoning footer after all providers are deleted", async () => {
    await i18n.changeLanguage("zh-CN")
    const { doc, root } = installTestDom(cleanups)

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelConfigPopover
              open
              onToggle={() => {}}
              onClose={() => {}}
              model="specai-hy/hy4"
              protocol="responses"
              reasoningEffort="high"
              config={{ configured: false, workspace: "/ws", provider: "openai", protocol: "responses", model: null, baseUrl: null, apiKeyConfigured: false, apiKeyMasked: "", profiles: [] }}
              onSetReasoning={() => {}}
              onSelectModel={async () => {}}
              onFetchModels={async () => ({ models: [] })}
              onOpenModelsPage={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 30))
    })

    const ctaBtn = await waitForSelector(doc.body, '[data-testid="model-config-configure-provider-btn"]')
    expect(ctaBtn).toBeTruthy()
    expect(doc.body.textContent).not.toContain("specai-hy/hy4")
    expect(doc.body.textContent).not.toContain("openai-default")
    expect(doc.body.textContent).not.toContain("推理等级")
    expect(doc.body.querySelector('input[type="text"]')).toBeNull()
  })

  test("ModelConfigPopover groups strictly by provider profile, distinguishes multiple keys on same host, and marks only the active profile model", async () => {
    await i18n.changeLanguage("zh-CN")
    const { doc, root } = installTestDom(cleanups)
    const fetchedProfiles: string[] = []
    const picked: Array<Record<string, unknown>> = []

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelConfigPopover
              open
              onToggle={() => {}}
              onClose={() => {}}
              model="deepseek-v4.1-flash"
              protocol="chat"
              reasoningEffort="medium"
              config={{
                configured: true,
                workspace: "/ws/demo",
                provider: "openai",
                protocol: "chat",
                model: "deepseek-v4.1-flash",
                baseUrl: "https://sub2api.example.com/v1",
                apiKeyConfigured: true,
                apiKeyMasked: "sk-aa...11",
                activeProfile: "sub2api",
                profiles: [
                  { name: "sub2api", provider: "openai", protocol: "chat", model: "deepseek-v4.1-flash", baseUrl: "https://sub2api.example.com/v1", apiKeyConfigured: true, apiKeyMasked: "sk-aa...11" },
                  { name: "sub2api-2", provider: "openai", protocol: "chat", model: "deepseek-v4.1-flash", baseUrl: "https://sub2api.example.com/v1", apiKeyConfigured: true, apiKeyMasked: "sk-bb...22" },
                ],
              }}
              onSetReasoning={() => {}}
              onSelectModel={async (inp) => { picked.push(inp) }}
              onFetchModels={async (inp) => {
                fetchedProfiles.push(inp.profileName || "")
                if (inp.profileName === "sub2api") {
                  return {
                    models: ["deepseek-v4.1-flash", "minimax-m4"],
                    items: [
                      { id: "deepseek-v4.1-flash", displayName: "deepseek-v4.1-flash", group: "DeepSeek", reasoning: true, reasoningLevels: ["low", "medium", "high"], inputModalities: ["text"], toolCall: true, recommendedProtocol: "chat" },
                      { id: "minimax-m4", displayName: "minimax-m4", group: "Other", reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: "chat" },
                    ],
                  }
                }
                return {
                  models: ["deepseek-v4.1-flash", "claude-sonnet-4-6"],
                  items: [
                    { id: "deepseek-v4.1-flash", displayName: "deepseek-v4.1-flash", group: "DeepSeek", reasoning: true, reasoningLevels: ["low", "medium", "high"], inputModalities: ["text"], toolCall: true, recommendedProtocol: "chat" },
                    { id: "claude-sonnet-4-6", displayName: "claude-sonnet-4-6", group: "Anthropic", reasoning: true, reasoningLevels: ["low", "medium", "high"], inputModalities: ["text", "image"], toolCall: true, recommendedProtocol: "chat" },
                  ],
                }
              }}
              onOpenModelsPage={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 60))
    })

    const g1 = await waitForSelector(doc.body, '[data-testid="model-provider-group-sub2api"]')
    const g2 = await waitForSelector(doc.body, '[data-testid="model-provider-group-sub2api-2"]')
    expect(g1).toBeTruthy()
    expect(g2).toBeTruthy()
    expect(fetchedProfiles).toContain("sub2api")
    expect(fetchedProfiles).toContain("sub2api-2")
    // Both groups share the same host, so both display their masked API key to distinguish them
    expect(g1!.textContent).toContain("sk-aa...11")
    expect(g2!.textContent).toContain("sk-bb...22")
    // Models are grouped by provider profile, never fragmented into bogus "Openai Chat" or "Other" headers
    expect(doc.body.textContent).not.toContain("Openai Chat")
    expect(doc.body.textContent).not.toContain("Other")
    // Trigger shows provider prefix when multiple providers exist
    const providerPrefix = doc.body.querySelector('[data-model-selector-provider="true"]')
    expect(providerPrefix?.textContent).toContain("sub2api")
    // Clicking claude-sonnet-4-6 under sub2api-2 selects profileName="sub2api-2"
    const targetBtn = Array.from(g2!.querySelectorAll("button")).find((b) => b.textContent?.includes("claude-sonnet-4-6"))
    expect(targetBtn).toBeTruthy()
    await act(async () => { targetBtn!.click() })
    expect(picked[0]).toMatchObject({ profileName: "sub2api-2", model: "claude-sonnet-4-6" })
  })

  test("ModelConfigPopover renders raw model IDs, preserves provider protocol, shows provider tabs and caps multi-provider overflow", async () => {
    await i18n.changeLanguage("zh-CN")
    const { doc, root } = installTestDom(cleanups)
    const picked: Array<Record<string, unknown>> = []

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelConfigPopover
              open
              onToggle={() => {}}
              onClose={() => {}}
              model="sub2api-61/deepseek-v4.1-flash"
              protocol="chat"
              reasoningEffort="max"
              config={{
                configured: true,
                workspace: "/ws/demo",
                provider: "openai",
                protocol: "chat",
                model: "sub2api-61/deepseek-v4.1-flash",
                baseUrl: "http://127.0.0.1:3425/v1",
                apiKeyConfigured: true,
                apiKeyMasked: "k***1",
                activeProfile: "magpie-local",
                profiles: [
                  { name: "magpie-local", provider: "openai", protocol: "chat", model: "sub2api-61/deepseek-v4.1-flash", baseUrl: "http://127.0.0.1:3425/v1", apiKeyConfigured: true, apiKeyMasked: "k***1", customModels: ["custom/my-private-r1"] },
                  { name: "magpie-flash", provider: "openai", protocol: "chat", model: "auto/gemini-3.8-flash", baseUrl: "http://127.0.0.1:3425/v1", apiKeyConfigured: true, apiKeyMasked: "k***1" },
                ],
              }}
              onSetReasoning={() => {}}
              onSelectModel={async (inp) => { picked.push(inp) }}
              onFetchModels={async (inp) => {
                if (inp.profileName === "magpie-local") {
                  return {
                    models: ["auto/claude-3-5-haiku", "auto/claude-3-7-sonnet", "auto/claude-opus-4-1", "auto/claude-opus-4-5", "auto/claude-opus-4-6", "group/anygpt-compact"],
                    items: [
                      { id: "auto/claude-3-5-haiku", displayName: "Claude 3.5 Haiku", group: "Claude", reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: "messages" },
                      { id: "auto/claude-3-7-sonnet", displayName: "Claude 3.7 Sonnet", group: "Claude", reasoning: true, reasoningLevels: ["low", "high"], inputModalities: ["text"], toolCall: true, recommendedProtocol: "messages" },
                      { id: "auto/claude-opus-4-1", displayName: "Claude Opus 4.1", group: "Claude", reasoning: true, reasoningLevels: ["low", "high"], inputModalities: ["text"], toolCall: true, recommendedProtocol: "messages" },
                      { id: "auto/claude-opus-4-5", displayName: "Claude Opus 4.5", group: "Claude", reasoning: true, reasoningLevels: ["low", "high"], inputModalities: ["text"], toolCall: true, recommendedProtocol: "messages" },
                      { id: "auto/claude-opus-4-6", displayName: "Claude Fable 5.2", group: "Claude", reasoning: true, reasoningLevels: ["low", "high"], inputModalities: ["text"], toolCall: true, recommendedProtocol: "messages" },
                      { id: "group/anygpt-compact", displayName: "anygpt-compact", group: "Routing", reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: "chat" },
                    ],
                  }
                }
                return { models: ["auto/gemini-3.8-flash"], items: [{ id: "auto/gemini-3.8-flash", displayName: "Gemini 3.8 Flash", group: "Gemini", reasoning: false, reasoningLevels: [], inputModalities: ["text"], toolCall: true, recommendedProtocol: "chat" }] }
              }}
              onOpenModelsPage={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 60))
    })

    const gLocal = await waitForSelector(doc.body, '[data-testid="model-provider-group-magpie-local"]')
    const gFlash = await waitForSelector(doc.body, '[data-testid="model-provider-group-magpie-flash"]')
    expect(gLocal).toBeTruthy()
    expect(gFlash).toBeTruthy()
    // Provider tabs exist for immediate multi-provider switching
    expect(doc.body.querySelector('[data-testid="model-provider-tab-magpie-flash"]')).toBeTruthy()
    // Renders real model IDs & customModels instead of mismatched displayName strings
    expect(gLocal!.textContent).toContain("custom/my-private-r1")
    expect(gLocal!.textContent).toContain("auto/claude-3-5-haiku")
    expect(gLocal!.textContent).not.toContain("Claude 3.5 Haiku")
    expect(gLocal!.textContent).not.toContain("Claude Fable 5.2")
    // Identical masked key across same-host profiles is suppressed to avoid noisy ****** clutter
    expect(gLocal!.textContent).not.toContain("k***1")
    // Capped in All view with expand toggle so the second provider stays visible immediately
    expect(doc.body.querySelector('[data-testid="model-provider-expand-magpie-local"]')).toBeTruthy()
    // Picking auto/claude-3-5-haiku preserves provider protocol "chat" (never overwritten by recommendedProtocol "messages")
    const claudeBtn = Array.from(gLocal!.querySelectorAll("button")).find((b) => b.textContent?.includes("auto/claude-3-5-haiku"))
    expect(claudeBtn).toBeTruthy()
    await act(async () => { claudeBtn!.click() })
    expect(picked[0]).toMatchObject({ profileName: "magpie-local", model: "auto/claude-3-5-haiku", protocol: "chat" })
  })

  test("ModelsAndRuntimesPanel supports optional custom model IDs without forced Save & Switch and confirms provider deletion", async () => {
    await i18n.changeLanguage("zh-CN")
    const { doc, root } = installTestDom(cleanups)
    const saved: Array<Record<string, unknown>> = []
    const deleted: string[] = []

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelsAndRuntimesPanel
              client={{} as DesktopDaemonClient}
              connected
              activeModel="sub2api-61/deepseek-v4.1-flash"
              activeProtocol="chat"
              activeEffort="max"
              config={{
                configured: true,
                workspace: "/ws/demo",
                provider: "openai",
                protocol: "chat",
                model: "sub2api-61/deepseek-v4.1-flash",
                baseUrl: "http://127.0.0.1:3425/v1",
                apiKeyConfigured: true,
                apiKeyMasked: "k***1",
                activeProfile: "magpie-local",
                profiles: [
                  { name: "magpie-local", provider: "openai", protocol: "chat", model: "sub2api-61/deepseek-v4.1-flash", baseUrl: "http://127.0.0.1:3425/v1", apiKeyConfigured: true, apiKeyMasked: "k***1" },
                  { name: "magpie-flash", provider: "openai", protocol: "chat", model: "auto/gemini-3.8-flash", baseUrl: "http://127.0.0.1:3425/v1", apiKeyConfigured: true, apiKeyMasked: "k***2" },
                ],
              }}
              onSelectModel={async (inp) => { saved.push(inp) }}
              onFetchModels={async () => ({ models: ["auto/gemini-3.8-flash"], items: [] })}
              onDeleteProvider={async (name) => { deleted.push(name) }}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 60))
    })

    // 1) Open Add Provider modal: submit says "添加" (not "保存并切换"), allows saving with Base URL + custom IDs without switching active model
    const addBtn = await waitForSelector(doc.body, '[data-testid="add-provider-btn"]')
    await act(async () => { addBtn!.click() })
    const submitBtn = await waitForSelector(doc.body, '[data-testid="model-conn-submit-btn"]')
    expect(submitBtn!.textContent).toBe("添加")
    expect(doc.body.textContent).not.toContain("保存并切换")

    const nameInput = doc.body.querySelector('[data-testid="model-conn-name-input"]')
    const urlInput = doc.body.querySelector('[data-testid="model-conn-baseurl-input"]')
    const customInput = doc.body.querySelector('[data-testid="model-conn-custom-input"]')
    const setVal = (el: unknown, val: string) => {
      const rec = el as Record<string, unknown>
      rec.value = val
      const propsKey = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
      const onChange = propsKey ? (rec[propsKey] as { onChange?: (e: { target: { value: string } }) => void })?.onChange : undefined
      onChange?.({ target: { value: val } })
    }
    await act(async () => {
      setVal(nameInput, "发算法")
      setVal(urlInput, "https://api.example.com/v1")
      setVal(customInput, "custom-deepseek-r2")
    })
    await act(async () => { doc.body.querySelector('[data-testid="model-conn-submit-btn"]')!.click() })
    expect(saved[0]).toMatchObject({
      profileName: "发算法",
      baseUrl: "https://api.example.com/v1",
      customModels: ["custom-deepseek-r2"],
      createNew: true,
      activate: false,
    })

    // 2) Delete secondary provider via card delete button + confirmation dialog
    const delBtn = await waitForSelector(doc.body, '[data-testid="provider-delete-profile-magpie-flash"]')
    await act(async () => { delBtn!.click() })
    const confirmBtn = await waitForSelector(doc.body, '[data-testid="confirm-delete-provider-btn"]')
    expect(confirmBtn).toBeTruthy()
    await act(async () => { confirmBtn!.click() })
    expect(deleted).toEqual(["magpie-flash"])
  })

  test("PaneManager embedded views suppress Tauri window-chrome drag regions and insets; Settings CenterMeshCard, polish & perf guards hold", () => {
    const prevWin = Object.getOwnPropertyDescriptor(globalThis, "window")
    const prevNav = Object.getOwnPropertyDescriptor(globalThis, "navigator")
    setTauriBridgeForTests({ isTauri: () => true, invoke: async () => null as never })
    Object.defineProperty(globalThis, "window", { value: { innerWidth: 1440, addEventListener: () => {}, removeEventListener: () => {} }, configurable: true, writable: true })

    try {
      // Windows Tauri embedded checks: no pr-[148px] or data-tauri-drag-region
      Object.defineProperty(globalThis, "navigator", { value: { platform: "Win32", userAgent: "Windows" }, configurable: true, writable: true })
      const winHarnessEmbedded = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <HarnessView
              client={{} as DesktopDaemonClient} overview={null} activeNodeId="local" embeddedInPane
              onRefresh={() => {}} onSwitchNode={() => {}} onSwitchToHarnessChat={() => {}} onToast={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(winHarnessEmbedded).not.toContain("pr-[148px]")
      expect(winHarnessEmbedded).not.toContain("data-tauri-drag-region")

      const winKbHeaderEmbedded = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <KnowledgeHeaderBar
              activeDataset={null} isMounted={false} rightDrawer="none" syncingDatasetId={null}
              syncProgress={null} embeddedInPane onToggleMount={() => {}} onRequestReindex={() => {}} onToggleDrawer={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(winKbHeaderEmbedded).not.toContain("pr-[148px]")
      expect(winKbHeaderEmbedded).not.toContain("data-tauri-drag-region")
      expect(winKbHeaderEmbedded).not.toContain('data-window-controls-inset="true"')

      // macOS Tauri embedded checks: no pt-9 or h-9 macOS titlebar spacer
      Object.defineProperty(globalThis, "navigator", { value: { platform: "MacIntel", userAgent: "Macintosh" }, configurable: true, writable: true })
      const macHarnessEmbedded = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <HarnessView
              client={{} as DesktopDaemonClient} overview={null} activeNodeId="local" embeddedInPane
              onRefresh={() => {}} onSwitchNode={() => {}} onSwitchToHarnessChat={() => {}} onToast={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(macHarnessEmbedded).not.toContain("pt-9")

      const macKbSidebarEmbedded = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <KnowledgeTreeSidebar
              width={268} embeddedInPane datasets={[]} activeDatasetId={null} activeDocumentId={null}
              documentsByDataset={{}} syncingDatasetId={null} uploadingDatasetId={null}
              onSelectDataset={() => {}} onSelectDocument={() => {}} onOpenCreateDataset={() => {}}
              onOpenLinkFolder={() => {}} onOpenCreateNote={() => {}} onOpenConnectRemote={() => {}}
              onUploadFiles={() => {}} onSyncDataset={() => {}} onRequestDeleteDataset={() => {}}
              onRequestDeleteDocument={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(macKbSidebarEmbedded).not.toContain('data-macos-titlebar-inset="true"')
      expect(macKbSidebarEmbedded).not.toContain("data-tauri-drag-region")
    } finally {
      if (prevWin) Object.defineProperty(globalThis, "window", prevWin)
      else delete (globalThis as Record<string, unknown>).window
      if (prevNav) Object.defineProperty(globalThis, "navigator", prevNav)
      else delete (globalThis as Record<string, unknown>).navigator
    }

    // SettingsView passes transport={client} to CenterMeshCard; polish & perf invariants
    const settingsSrc = readFileSync(resolve(SRC_ROOT, "components/SettingsView.tsx"), "utf8")
    expect(settingsSrc).toContain("<CenterMeshCard transport={client}")

    const secondarySrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    expect(secondarySrc).not.toContain("settings6.title")
    expect(secondarySrc).toContain('t("settings.title")')

    const catalogSrc = readFileSync(resolve(SRC_ROOT, "components/a2ui/studioCatalog.tsx"), "utf8")
    expect(catalogSrc).not.toContain("--ai4j-surface-code")
    expect(catalogSrc).toContain("var(--ai4j-surface-0)")

    const traySrc = readFileSync(resolve(SRC_ROOT, "components/ai/ComposerContextTray.tsx"), "utf8")
    expect(traySrc).not.toContain("@/components/ai/DeliverableCard")
    expect(formatFileSize(2048)).toBe("2.0 KB")

    // LeftSidebar & WorkbenchHeader are React.memo wrapped; root session hook has no 1s busyElapsedSec interval
    expect((LeftSidebar as { $$typeof?: symbol }).$$typeof).toBe(Symbol.for("react.memo"))
    expect((WorkbenchHeader as { $$typeof?: symbol }).$$typeof).toBe(Symbol.for("react.memo"))
    const sessionStateSrc = readFileSync(resolve(SRC_ROOT, "hooks/useAppSessionState.ts"), "utf8")
    expect(sessionStateSrc).not.toContain("setInterval")
  })

  test("Add provider modal fetches models before saving, supports per-model enable switches, and ModelConfigPopover filters to enabled models without showing Base URL", async () => {
    await i18n.changeLanguage("zh-CN")
    const { doc, root } = installTestDom(cleanups)
    const savedPayloads: Array<Record<string, unknown>> = []
    const fetchCalls: Array<Record<string, unknown>> = []

    const fourModels = ["DeepSeek-V4.1-Flash", "Deepseek-V4-Pro", "deepseek-v4-pro", "deepseek-v4.1-flash"]
    const fourItems = fourModels.map((id) => ({
      id, displayName: id, group: "DeepSeek", contextWindow: 1_000_000, maxOutputTokens: 65536,
      reasoning: true, reasoningLevels: ["low", "medium", "high"], inputModalities: ["text"], toolCall: true, recommendedProtocol: "chat",
    }))

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelsAndRuntimesPanel
              client={{} as DesktopDaemonClient}
              connected
              config={{ configured: false, workspace: "/ws", provider: "openai", protocol: "chat", model: null, baseUrl: null, apiKeyConfigured: false, apiKeyMasked: "", profiles: [] }}
              activeModel=""
              activeProtocol="chat"
              activeEffort="medium"
              onSelectModel={async (inp) => { savedPayloads.push(inp as unknown as Record<string, unknown>) }}
              onFetchModels={async (inp) => {
                fetchCalls.push(inp as unknown as Record<string, unknown>)
                return { models: fourModels, items: fourItems }
              }}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 30))
    })

    // 1) Open Add Provider modal, fill fields, fetch models BEFORE saving, enable 2 of 4 models
    const addBtn = await waitForSelector(doc.body, '[data-testid="add-provider-btn"]')
    await act(async () => { addBtn!.click() })

    const setInput = async (sel: string, val: string) => {
      const el = (await waitForSelector(doc.body, sel)) as unknown as Record<string, unknown>
      await act(async () => {
        el.value = val
        const propsKey = Object.keys(el).find((k) => k.startsWith("__reactProps$"))
        const onChange = propsKey ? (el[propsKey] as { onChange?: (e: { target: { value: string } }) => void })?.onChange : undefined
        onChange?.({ target: { value: val } })
      })
    }
    await setInput('[data-testid="model-conn-name-input"]', "speacai-ds")
    await setInput('[data-testid="model-conn-baseurl-input"]', "https://codex.trovebox.online/")
    await setInput('[data-testid="model-conn-apikey-input"]', "sk-test-58ad")

    const modalFetchBtn = await waitForSelector(doc.body, '[data-testid="model-conn-fetch-btn"]')
    await act(async () => { modalFetchBtn!.click(); await new Promise((r) => setTimeout(r, 30)) })

    expect(fetchCalls.length).toBe(1)
    expect(fetchCalls[0].baseUrl).toBe("https://codex.trovebox.online/")
    expect(fetchCalls[0].apiKey).toBe("sk-test-58ad")
    const countBadge = await waitForSelector(doc.body, '[data-testid="model-conn-enabled-count"]')
    expect(countBadge?.textContent).toContain("0 / 4")

    const toggleFlash = await waitForSelector(doc.body, '[data-testid="model-conn-toggle-deepseek-v4.1-flash"]')
    const togglePro = await waitForSelector(doc.body, '[data-testid="model-conn-toggle-deepseek-v4-pro"]')
    await act(async () => { toggleFlash!.click(); togglePro!.click() })
    expect(countBadge?.textContent).toContain("2 / 4")

    const submitBtn = await waitForSelector(doc.body, '[data-testid="model-conn-submit-btn"]')
    await act(async () => { submitBtn!.click(); await new Promise((r) => setTimeout(r, 30)) })
    expect(savedPayloads.length).toBe(1)
    expect(savedPayloads[0].enabledModels).toEqual(["deepseek-v4.1-flash", "deepseek-v4-pro"])
    expect(savedPayloads[0].model).toBe("deepseek-v4.1-flash")
    expect(savedPayloads[0].activate).toBe(true)

    // 2) Provider card shows per-model switches and hides Switch button for disabled rows; toggling updates enabledModels
    const curatedConfig = {
      configured: true, workspace: "/ws", provider: "openai", protocol: "chat",
      model: "deepseek-v4.1-flash", baseUrl: "https://codex.trovebox.online/",
      apiKeyConfigured: true, apiKeyMasked: "sk-****58ad", activeProfile: "speacai-ds",
      profiles: [{
        name: "speacai-ds", provider: "openai", protocol: "chat", model: "deepseek-v4.1-flash",
        baseUrl: "https://codex.trovebox.online/", apiKeyConfigured: true, apiKeyMasked: "sk-****58ad",
        enabledModels: ["deepseek-v4.1-flash", "deepseek-v4-pro"],
      }],
    }
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelsAndRuntimesPanel
              client={{} as DesktopDaemonClient}
              connected
              config={curatedConfig}
              activeModel="deepseek-v4.1-flash"
              activeProtocol="chat"
              activeEffort="medium"
              modelCatalog={fourItems}
              onSelectModel={async (inp) => { savedPayloads.push(inp as unknown as Record<string, unknown>) }}
              onFetchModels={async () => ({ models: fourModels, items: fourItems })}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 30))
    })

    const disabledSwitch = await waitForSelector(doc.body, '[data-testid="model-enable-switch-profile-speacai-ds-DeepSeek-V4.1-Flash"]')
    expect(disabledSwitch?.getAttribute("aria-checked")).toBe("false")
    const enabledSwitch = await waitForSelector(doc.body, '[data-testid="model-enable-switch-profile-speacai-ds-deepseek-v4-pro"]')
    expect(enabledSwitch?.getAttribute("aria-checked")).toBe("true")

    await act(async () => { disabledSwitch!.click(); await new Promise((r) => setTimeout(r, 30)) })
    expect(savedPayloads[savedPayloads.length - 1].enabledModels).toEqual(["deepseek-v4.1-flash", "deepseek-v4-pro", "DeepSeek-V4.1-Flash"])

    // 3) ModelConfigPopover shows ONLY enabled models and NEVER displays Base URL host
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelConfigPopover
              open
              onToggle={() => {}}
              onClose={() => {}}
              model="deepseek-v4.1-flash"
              protocol="chat"
              reasoningEffort="low"
              config={curatedConfig}
              catalog={fourItems}
              onSetReasoning={() => {}}
              onSelectModel={async () => {}}
              onFetchModels={async () => ({ models: fourModels, items: fourItems })}
              onOpenModelsPage={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      await new Promise((r) => setTimeout(r, 40))
    })

    const groupEl = await waitForSelector(doc.body, '[data-testid="model-provider-group-speacai-ds"]')
    expect(groupEl).toBeTruthy()
    expect(groupEl!.textContent).toContain("deepseek-v4.1-flash")
    expect(groupEl!.textContent).toContain("deepseek-v4-pro")
    expect(groupEl!.textContent).not.toContain("DeepSeek-V4.1-Flash")
    expect(groupEl!.textContent).not.toContain("Deepseek-V4-Pro")
    expect(groupEl!.textContent).not.toContain("codex.trovebox.online")
  })
})
