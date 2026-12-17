import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  A2A_DIRECTORY_ERROR_CODES,
  A2aDirectoryApiError,
  A2aDirectoryClient,
  type A2aExpertGrantRecord,
  type A2aExpertServiceRecord,
  type A2aExpertInvocationRecord,
  type FrozenSanitizedPayload,
  freezeSanitizedPayload,
  freezeSanitizedPayloadSync,
  sha256HexSync,
} from "../src/api/a2aDirectoryClient"
import { ExpertFrozenPayloadBody, ExpertFrozenPayloadDialog } from "../src/components/a2a/ExpertFrozenPayloadDialog"
import { ExpertInvocationStatusBanner } from "../src/components/a2a/ExpertInvocationStatusBanner"
import { ExpertSharePanel } from "../src/components/a2a/ExpertSharePanel"
import { A2aInboundServerCard } from "../src/components/control-plane/A2aInboundServerCard"
import { HarnessProvidersTab } from "../src/components/control-plane/HarnessRuntimeTabs"
import type { HarnessSubViewContext } from "../src/components/control-plane/harnessShared"
import { PluginsView } from "../src/components/PluginsView"
import { filterExpertMentions } from "../src/hooks/useComposerController"
import i18n from "../src/i18n"
import { a2aEn, a2aZh } from "../src/i18n/a2aLocales"

const SRC_ROOT = resolve(import.meta.dir, "../src")

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v as Record<string, unknown>, full))
    } else {
      keys.push(full)
    }
  }
  return keys.sort()
}

function makeJsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

const SAMPLE_SERVICE: A2aExpertServiceRecord = {
  serviceId: "svc-sql-ro",
  tenantId: "tenant-a",
  ownerPrincipalId: "alice",
  name: "SQL 诊断专家",
  description: "只读慢查询诊断",
  shareMode: "REMOTE_A2A_INVOCATION",
  status: "ONLINE",
  executionHost: "edge-alice-mac",
  allowedTools: ["read_file", "query_metrics"],
  sharedRuntimeInstanceEnabled: false,
  createdAtEpochMs: 1760000000000,
  updatedAtEpochMs: 1760000000000,
  lastHeartbeatAtEpochMs: 1760000000000,
}

const SAMPLE_DEF_SERVICE: A2aExpertServiceRecord = {
  ...SAMPLE_SERVICE,
  serviceId: "svc-def-copy",
  name: "规范审阅定义副本",
  shareMode: "DEFINITION_SHARE",
}

const SAMPLE_GRANT: A2aExpertGrantRecord = {
  grantId: "a2agrant-1",
  serviceId: "svc-sql-ro",
  tenantId: "tenant-a",
  issuerPrincipalId: "alice",
  granteePrincipalId: "bob",
  projectId: "proj-order",
  expiresAtEpochMs: 1760086400000,
  dailyCallLimit: 20,
  dailyCallsUsed: 3,
  remainingDailyCalls: 17,
  maxConcurrency: 2,
  activeConcurrency: 0,
  maxDurationSeconds: 120,
  quotaGroupLabel: "研发只读配额组",
  allowSharedRuntimeInstance: false,
  revoked: false,
  createdAtEpochMs: 1760000000000,
}

const SAMPLE_INVOCATION: A2aExpertInvocationRecord = {
  invocationId: "a2ainv-1",
  serviceId: "svc-sql-ro",
  grantId: "a2agrant-1",
  tenantId: "tenant-a",
  callerPrincipalId: "bob",
  projectId: "proj-order",
  taskId: "task-parent-1",
  executionId: "exe-parent-1",
  remoteTaskId: "rmt-9001",
  idempotencyKey: "idem-001",
  status: "RUNNING",
  executionHost: "edge-alice-mac",
  payloadDigest: "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
  requestedTools: ["query_metrics"],
  scheduleOnProviderRuntimeInstance: false,
  parentTaskAutoCompleted: false,
  createdAtEpochMs: 1760000000000,
  updatedAtEpochMs: 1760000000000,
}

describe("W12+W13 Cross-Employee Single-Expert A2A Sharing & Frozen Payload", () => {
  test("sha256HexSync matches NIST SHA-256 vector and freezeSanitizedPayload is deterministic and TOCTOU-free", async () => {
    expect(sha256HexSync("abc")).toBe("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

    const mutableAttachment = {
      id: "att-1",
      name: "slow.log",
      mimeType: "text/plain",
      sanitizedPreview: "SELECT * FROM orders -- Bearer secretToken123 password=topsecret",
    }
    const frozen = await freezeSanitizedPayload({
      serviceId: "svc-sql-ro",
      query: "分析慢查询原因",
      executionPlan: ["读取执行计划", "检查索引命中"],
      attachments: [mutableAttachment],
      requestedTools: ["query_metrics"],
    })

    // Mutating the original object after freeze must NOT affect frozen payload or bytes (zero TOCTOU).
    mutableAttachment.sanitizedPreview = "TAMPERED_AFTER_CONFIRM"

    expect(frozen.payloadDigest).toMatch(/^sha256:[0-9a-f]{64}$/)
    expect(frozen.payloadDigest).toBe(`sha256:${sha256HexSync(frozen.frozenPayload)}`)
    expect(frozen.frozenPayload).not.toContain("secretToken123")
    expect(frozen.frozenPayload).not.toContain("topsecret")
    expect(frozen.frozenPayload).not.toContain("TAMPERED_AFTER_CONFIRM")
    expect(frozen.redactedCount).toBeGreaterThanOrEqual(2)
    expect(frozen.byteLength).toBe(frozen.frozenBytes.byteLength)
  })

  test("A2aDirectoryClient hits exact HarnessA2aDirectoryController endpoints with Idempotency-Key and error mapping", async () => {
    const calls: Array<{ method: string; url: string; headers: Record<string, string>; body?: string }> = []
    const client = new A2aDirectoryClient({
      baseUrl: "http://127.0.0.1:8080/api/harness",
      token: "tok-alice",
      tenantId: "tenant-a",
      fetchImpl: (async (url: string | URL | Request, init?: RequestInit) => {
        const u = String(url)
        const method = init?.method ?? "GET"
        const headers = (init?.headers ?? {}) as Record<string, string>
        calls.push({ method, url: u, headers, body: typeof init?.body === "string" ? init.body : undefined })
        if (u.endsWith("/a2a/invocations") && headers["Idempotency-Key"] === "idem-offline") {
          return makeJsonResponse(
            { errorCode: A2A_DIRECTORY_ERROR_CODES.EXPERT_OFFLINE, message: "offline", silentlyRerouted: false },
            503,
          )
        }
        return makeJsonResponse({
          service: SAMPLE_SERVICE,
          services: [SAMPLE_SERVICE],
          grant: SAMPLE_GRANT,
          grants: [SAMPLE_GRANT],
          revoked: true,
          revokedAtEpochMs: 1760000010000,
          cancelOutcomes: [],
          invocation: SAMPLE_INVOCATION,
          idempotentReplay: false,
          parentTaskAutoCompleted: false,
          tenantId: "tenant-a",
          serviceId: "svc-sql-ro",
          count: 1,
        })
      }) as typeof fetch,
    })

    await client.publishService({
      name: "SQL 诊断专家",
      shareMode: "REMOTE_A2A_INVOCATION",
      executionHost: "edge-alice-mac",
      allowedTools: ["read_file", "query_metrics"],
      sharedRuntimeInstanceEnabled: false,
    })
    await client.listServices({ shareMode: "REMOTE_A2A_INVOCATION" })
    await client.pauseService("svc-sql-ro")
    await client.offlineService("svc-sql-ro")
    await client.heartbeatService("svc-sql-ro", { resume: true })
    await client.createGrant("svc-sql-ro", {
      granteePrincipalId: "bob",
      projectId: "proj-order",
      dailyCallLimit: 20,
      maxConcurrency: 2,
      maxDurationSeconds: 120,
      quotaGroupLabel: "研发只读配额组",
    })
    await client.listGrants("svc-sql-ro")
    await client.revokeGrant("svc-sql-ro", "a2agrant-1", "done")
    const invResp = await client.createInvocation(
      {
        serviceId: "svc-sql-ro",
        taskId: "task-parent-1",
        executionId: "exe-parent-1",
        frozenPayload: "{\"query\":\"check\"}",
        payloadDigest: `sha256:${sha256HexSync("{\"query\":\"check\"}")}`,
      },
      "idem-1",
    )
    expect(invResp.parentTaskAutoCompleted).toBe(false)
    await client.getInvocation("a2ainv-1")
    await client.cancelInvocation("a2ainv-1", "abort")

    expect(calls.map((c) => `${c.method} ${new URL(c.url).pathname}`)).toEqual([
      "POST /api/harness/a2a/services",
      "GET /api/harness/a2a/services",
      "POST /api/harness/a2a/services/svc-sql-ro/pause",
      "POST /api/harness/a2a/services/svc-sql-ro/offline",
      "POST /api/harness/a2a/services/svc-sql-ro/heartbeat",
      "POST /api/harness/a2a/services/svc-sql-ro/grants",
      "GET /api/harness/a2a/services/svc-sql-ro/grants",
      "POST /api/harness/a2a/services/svc-sql-ro/grants/a2agrant-1/revoke",
      "POST /api/harness/a2a/invocations",
      "GET /api/harness/a2a/invocations/a2ainv-1",
      "POST /api/harness/a2a/invocations/a2ainv-1/cancel",
    ])
    expect(calls[8].headers["Idempotency-Key"]).toBe("idem-1")

    let caught: unknown = null
    try {
      await client.createInvocation(
        {
          serviceId: "svc-sql-ro",
          taskId: "task-1",
          executionId: "exe-1",
          frozenPayload: "{}",
          payloadDigest: `sha256:${sha256HexSync("{}")}`,
        },
        "idem-offline",
      )
    } catch (err) {
      caught = err
    }
    expect(caught).toBeInstanceOf(A2aDirectoryApiError)
    expect((caught as A2aDirectoryApiError).status).toBe(503)
    expect((caught as A2aDirectoryApiError).errorCode).toBe("EXPERT_OFFLINE")
    expect((caught as A2aDirectoryApiError).silentlyRerouted).toBe(false)
  })

  const makeProvidersCtx = (): HarnessSubViewContext => ({
    client: {} as HarnessSubViewContext["client"],
    overview: null,
    activeNodeId: "local",
    busyAction: null,
    runAction: async (_key, fn) => { await fn() },
    onNavigate: () => {},
    onSwitchToHarnessChat: () => {},
    onSwitchNode: () => {},
    onOpenRuntimeModal: () => {},
    onOpenNodeModal: () => {},
    onToast: () => {},
  })

  test("ExpertSharePanel separates share modes, shows non-monetary quotas only, and mounts in Control Plane (not Capabilities)", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ExpertSharePanel
          services={[SAMPLE_SERVICE, SAMPLE_DEF_SERVICE]}
          grantsByService={{ [SAMPLE_SERVICE.serviceId]: [SAMPLE_GRANT] }}
          onPublishService={async () => {}}
          onPauseService={async () => {}}
          onOfflineService={async () => {}}
          onCreateGrant={async () => {}}
          onRevokeGrant={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="a2a-expert-share-panel"')
    expect(html).toContain("远程 A2A 调用")
    expect(html).toContain("分享定义副本")
    expect(html).toContain("共享实例：默认关闭")
    expect(html).toContain("研发只读配额组")
    expect(html).toContain("每日次数")
    expect(html).toContain("最大并发")
    expect(html).toContain("单次时长")
    // D22 zero monetary pricing / currency / % / ETA
    expect(html).not.toMatch(/[¥$€£]|ETA|%|预算|单价/)

    const providersHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <HarnessProvidersTab
          ctx={makeProvidersCtx()}
          expertServices={[SAMPLE_SERVICE]}
          expertGrantsByService={{ [SAMPLE_SERVICE.serviceId]: [SAMPLE_GRANT] }}
        />
      </I18nextProvider>,
    )
    expect(providersHtml).toContain('data-testid="a2a-expert-share-panel"')
    expect(providersHtml).toContain('data-testid="a2a-inbound-loopback-badge"')

    const pluginsHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PluginsView
          plugins={[]}
          marketplace={[]}
          pluginsDir="/tmp/plugins"
          onToggle={async () => {}}
          onInstall={async () => {}}
          onUpdate={async () => {}}
          onRemove={async () => {}}
          onReload={async () => {}}
          onEnterCreatorMode={() => {}}
        />
      </I18nextProvider>,
    )
    expect(pluginsHtml).not.toContain('data-testid="capabilities-tab-identities"')
    expect(pluginsHtml).not.toContain('data-testid="a2a-expert-share-panel"')
  })

  test("ExpertInvocationStatusBanner renders offline, timeout, revoked, quota, in-flight, and completed states", () => {
    const renderBanner = (props: React.ComponentProps<typeof ExpertInvocationStatusBanner>) =>
      renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ExpertInvocationStatusBanner {...props} />
        </I18nextProvider>,
      )

    expect(renderBanner({ kind: "offline", serviceName: "SQL 诊断专家" })).toContain("专家离线，未静默改派")
    const timeoutHtml = renderBanner({
      kind: "timeout",
      invocation: SAMPLE_INVOCATION,
      onQueryRemoteStatus: async () => {},
    })
    expect(timeoutHtml).toContain("请求超时，先查询远端任务状态")
    expect(timeoutHtml).toContain('data-testid="a2a-banner-query-status-btn"')
    expect(renderBanner({ kind: "revoked" })).toContain("授权已撤销")
    expect(renderBanner({ kind: "quota_exhausted" })).toContain("每日配额已用尽")

    const inFlightHtml = renderBanner({
      kind: "in_flight",
      invocation: SAMPLE_INVOCATION,
      cancelOutcome: {
        invocationId: "a2ainv-1",
        remoteTaskId: "rmt-9001",
        outcome: "cancel_requested",
        previousStatus: "RUNNING",
        currentStatus: "CANCEL_REQUESTED",
      },
      onCancelInvocation: async () => {},
    })
    expect(inFlightHtml).toContain('data-testid="a2a-banner-cancel-btn"')
    expect(inFlightHtml).toContain("已请求取消")

    const completedHtml = renderBanner({
      kind: "completed",
      invocation: { ...SAMPLE_INVOCATION, status: "COMPLETED", resultSummary: "索引缺失导致全表扫描" },
    })
    expect(completedHtml).toContain("外部专家返回不会自动完成原事项。")
  })

  test("Composer @ experts group filters services cleanly alongside files and skills", () => {
    const all = filterExpertMentions([SAMPLE_SERVICE, SAMPLE_DEF_SERVICE], "", "专家")
    expect(all.length).toBe(2)
    expect(all[0].group).toBe("experts")
    expect(all[0].groupLabel).toBe("专家")
    expect(all[0].mentionValue).toBe("expert:svc-sql-ro")

    const filtered = filterExpertMentions([SAMPLE_SERVICE, SAMPLE_DEF_SERVICE], "sql", "专家")
    expect(filtered.map((item) => item.serviceId)).toEqual(["svc-sql-ro"])
  })

  test("A2aInboundServerCard renders loopback-only indicator with Graphite tokens", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <A2aInboundServerCard
          status={{ running: false, protocol: "a2a/1.0", name: "ai4j-studio" }}
          busyAction={null}
          onStart={async () => {}}
          onStop={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="a2a-inbound-loopback-badge"')
    expect(html).toContain("127.0.0.1")
  })

  test("Zero-rework static guardrails: all var(--*) exist in tokens.css, zero raw Tailwind hues, 1:1 zh/en i18n parity", () => {
    const tokensCss = readFileSync(resolve(SRC_ROOT, "styles/tokens.css"), "utf8")
    const definedVars = new Set<string>()
    for (const match of tokensCss.matchAll(/(--[a-zA-Z0-9-]+)\s*:/g)) {
      definedVars.add(match[1])
    }

    const w12w13Files = [
      "components/control-plane/A2aInboundServerCard.tsx",
      "components/a2a/ExpertSharePanel.tsx",
      "components/a2a/ExpertFrozenPayloadDialog.tsx",
      "components/a2a/ExpertInvocationStatusBanner.tsx",
    ]
    const rawHuePattern = /\b(?:bg|text|border|ring)-(?:zinc|slate|gray|neutral|stone|red|rose|orange|amber|yellow|lime|green|emerald|teal|cyan|sky|blue|indigo|violet|purple|fuchsia|pink)-\d{2,3}\b/
    for (const rel of w12w13Files) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      for (const m of src.matchAll(/var\((--[a-zA-Z0-9-]+)\)/g)) {
        expect(definedVars.has(m[1]), `${rel} uses undefined CSS var ${m[1]}`).toBe(true)
      }
      expect(rawHuePattern.test(src), `${rel} must not contain raw Tailwind hue classes`).toBe(false)
      expect(src, `${rel} must not use #FAFAFB`).not.toContain("#FAFAFB")
      expect(src, `${rel} must not use transition-all`).not.toContain("transition-all")
      expect(src, `${rel} must not use Sparkles`).not.toContain("Sparkles")
    }

    // 1:1 zh/en locale parity in a2aLocales.ts
    expect(collectLeafKeys(a2aZh as Record<string, unknown>)).toEqual(
      collectLeafKeys(a2aEn as Record<string, unknown>),
    )

    // Dialog component exports cleanly and references Radix Dialog + no-autocomplete copy
    expect(typeof ExpertFrozenPayloadDialog).toBe("function")
    const dialogSrc = readFileSync(resolve(SRC_ROOT, "components/a2a/ExpertFrozenPayloadDialog.tsx"), "utf8")
    expect(dialogSrc).toContain('data-testid="a2a-frozen-confirm-btn"')
    expect(dialogSrc).toContain("a2aExperts.frozenNoAutoComplete")
    expect(dialogSrc).toContain("freezeSanitizedPayloadSync")

    // P1 + B1/B2/B3 static wiring assertions
    const panelSrc = readFileSync(resolve(SRC_ROOT, "components/a2a/ExpertSharePanel.tsx"), "utf8")
    expect(panelSrc).toContain('t("a2aExperts.revokeReasonPlaceholder")')
    expect(panelSrc).toContain("ExpertFrozenPayloadDialog")
    expect(panelSrc).toContain("ExpertInvocationStatusBanner")
  })

  test("B1/B2/B3/F4 live wiring: HarnessProvidersTab mounts live publish button without props, ExpertSharePanel scopes invoke button to REMOTE_A2A_INVOCATION", () => {
    const defaultProvidersHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <HarnessProvidersTab ctx={makeProvidersCtx()} />
      </I18nextProvider>,
    )
    expect(defaultProvidersHtml).toContain('data-testid="a2a-expert-share-panel"')
    expect(defaultProvidersHtml).toContain('data-testid="a2a-expert-publish-btn"')

    const panelHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ExpertSharePanel
          services={[SAMPLE_SERVICE, SAMPLE_DEF_SERVICE]}
          grantsByService={{ [SAMPLE_SERVICE.serviceId]: [SAMPLE_GRANT] }}
          onPublishService={async () => {}}
          onInvokeService={async () => {}}
          onCreateGrant={async () => {}}
          onRevokeGrant={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(panelHtml).toContain('data-testid="a2a-expert-invoke-svc-sql-ro"')
    expect(panelHtml).not.toContain('data-testid="a2a-expert-invoke-svc-def-copy"')
    expect(panelHtml).toContain('data-testid="a2a-expert-add-grant-svc-sql-ro"')
    expect(panelHtml).not.toContain('data-testid="a2a-expert-add-grant-svc-def-copy"')
  })

  test("F3 synchronous frozen-payload dialog: immediate remove + confirm and reopen with new props have zero stale preview", async () => {
    const dom = installMinimalDom()
    const host = dom.doc.createElement("div") as unknown as HTMLElement
    dom.body.appendChild(host as unknown as Record<string, unknown>)
    const root = createRoot(host)
    const sent: FrozenSanitizedPayload[] = []

    const renderDialog = (props: {
      open: boolean
      query: string
      attachments: Array<{ id: string; name: string; sanitizedPreview: string }>
    }) => (
      <I18nextProvider i18n={i18n}>
        <ExpertFrozenPayloadBody
          open={props.open}
          onOpenChange={() => {}}
          service={SAMPLE_SERVICE}
          grant={SAMPLE_GRANT}
          initialQuery={props.query}
          initialExecutionPlan={["读取执行计划"]}
          initialAttachments={props.attachments}
          requestedTools={["query_metrics"]}
          onConfirmSend={(frozen) => { sent.push(frozen) }}
        />
      </I18nextProvider>
    )

    try {
      await act(async () => {
        root.render(
          renderDialog({
            open: true,
            query: "第一轮查询",
            attachments: [
              { id: "att-keep", name: "keep.sql", sanitizedPreview: "SELECT 1" },
              { id: "att-drop", name: "drop.log", sanitizedPreview: "DROP_ME_CONTENT" },
            ],
          }),
        )
      })

      const removeBtn = dom.body.querySelector('[data-testid="a2a-frozen-remove-attachment-att-drop"]') as { click: () => void } | null
      expect(removeBtn).not.toBeNull()

      await act(async () => {
        removeBtn!.click()
      })
      const confirmBtn = dom.body.querySelector('[data-testid="a2a-frozen-confirm-btn"]') as { click: () => void } | null
      expect(confirmBtn).not.toBeNull()
      await act(async () => {
        confirmBtn!.click()
      })

      expect(sent.length).toBe(1)
      expect(sent[0].frozenPayload).toContain("keep.sql")
      expect(sent[0].frozenPayload).not.toContain("drop.log")
      expect(sent[0].frozenPayload).not.toContain("DROP_ME_CONTENT")
      expect(sent[0].payloadDigest).toBe(`sha256:${sha256HexSync(sent[0].frozenPayload)}`)
      expect(sent[0].payloadDigest).toBe(
        freezeSanitizedPayloadSync({
          serviceId: SAMPLE_SERVICE.serviceId,
          query: "第一轮查询",
          executionPlan: ["读取执行计划"],
          attachments: [{ id: "att-keep", name: "keep.sql", sanitizedPreview: "SELECT 1" }],
          requestedTools: ["query_metrics"],
        }).payloadDigest,
      )

      // Close and reopen with brand-new props; preview and confirm must immediately reflect round 2.
      await act(async () => {
        root.render(renderDialog({ open: false, query: "第一轮查询", attachments: [] }))
      })
      await act(async () => {
        root.render(
          renderDialog({
            open: true,
            query: "第二轮新查询",
            attachments: [{ id: "att-v2", name: "round2.txt", sanitizedPreview: "ROUND_TWO_PAYLOAD" }],
          }),
        )
      })

      const previewEl = dom.body.querySelector('[data-testid="a2a-frozen-preview"]') as { textContent: string } | null
      expect(previewEl?.textContent).toContain("第二轮新查询")
      expect(previewEl?.textContent).toContain("ROUND_TWO_PAYLOAD")
      expect(previewEl?.textContent).not.toContain("第一轮查询")

      const confirmBtn2 = dom.body.querySelector('[data-testid="a2a-frozen-confirm-btn"]') as { click: () => void } | null
      await act(async () => {
        confirmBtn2!.click()
      })
      expect(sent.length).toBe(2)
      expect(sent[1].frozenPayload).toContain("第二轮新查询")
      expect(sent[1].frozenPayload).toContain("ROUND_TWO_PAYLOAD")
      expect(sent[1].payloadDigest).toBe(`sha256:${sha256HexSync(sent[1].frozenPayload)}`)
    } finally {
      await act(async () => {
        root.unmount()
      })
    }
  })

  test("F6 open-dialog state preservation: parent re-render with fresh inline arrays while open never wipes edits or re-attaches removed files", async () => {
    const dom = installMinimalDom()
    const host = dom.doc.createElement("div") as unknown as HTMLElement
    dom.body.appendChild(host as unknown as Record<string, unknown>)
    const root = createRoot(host)
    const sent: FrozenSanitizedPayload[] = []

    const mountWithFreshArrays = (tick: number) => (
      <I18nextProvider i18n={i18n}>
        <ExpertFrozenPayloadBody
          open={true}
          onOpenChange={() => {}}
          service={SAMPLE_SERVICE}
          grant={SAMPLE_GRANT}
          initialQuery={`初始问题-${tick}`}
          initialExecutionPlan={["读取执行计划", "检查索引命中"]}
          initialAttachments={[
            { id: "att-keep", name: "keep.sql", sanitizedPreview: "SELECT 1" },
            { id: "att-drop", name: "secret-drop.log", sanitizedPreview: "DO_NOT_SEND_REMOVED" },
          ]}
          requestedTools={["query_metrics"]}
          onConfirmSend={(frozen) => { sent.push(frozen) }}
        />
      </I18nextProvider>
    )

    try {
      await act(async () => {
        root.render(mountWithFreshArrays(1))
      })

      // 1. User removes att-drop and edits the query textarea.
      const removeBtn = dom.body.querySelector('[data-testid="a2a-frozen-remove-attachment-att-drop"]') as { click: () => void } | null
      expect(removeBtn).not.toBeNull()
      await act(async () => {
        removeBtn!.click()
      })

      const textarea = dom.body.querySelector('[data-testid="a2a-frozen-query-input"]') as (Record<string, unknown> & { value?: string }) | null
      expect(textarea).not.toBeNull()
      await act(async () => {
        const reactPropsKey = Object.keys(textarea!).find((k) => k.startsWith("__reactProps$"))
        const props = reactPropsKey ? (textarea![reactPropsKey] as { onChange?: (e: { target: { value: string } }) => void }) : undefined
        textarea!.value = "用户手写脱敏问题"
        props?.onChange?.({ target: { value: "用户手写脱敏问题" } })
      })

      // 2. Simulate parent 1s timer re-renders passing brand-new inline arrays/strings while open stays true.
      await act(async () => {
        root.render(mountWithFreshArrays(2))
      })
      await act(async () => {
        root.render(mountWithFreshArrays(3))
      })

      // 3. Confirm immediately — edited query MUST be preserved and removed att-drop MUST NOT be re-attached!
      const confirmBtn = dom.body.querySelector('[data-testid="a2a-frozen-confirm-btn"]') as { click: () => void } | null
      expect(confirmBtn).not.toBeNull()
      await act(async () => {
        confirmBtn!.click()
      })

      expect(sent.length).toBe(1)
      expect(sent[0].frozenPayload).toContain("用户手写脱敏问题")
      expect(sent[0].frozenPayload).not.toContain("初始问题-2")
      expect(sent[0].frozenPayload).not.toContain("初始问题-3")
      expect(sent[0].frozenPayload).toContain("keep.sql")
      expect(sent[0].frozenPayload).not.toContain("secret-drop.log")
      expect(sent[0].frozenPayload).not.toContain("DO_NOT_SEND_REMOVED")
      expect(sent[0].payloadDigest).toBe(`sha256:${sha256HexSync(sent[0].frozenPayload)}`)
    } finally {
      await act(async () => {
        root.unmount()
      })
    }
  })
})

const origDomGlobals = {
  window: globalThis.window,
  document: globalThis.document,
  Element: globalThis.Element,
  HTMLElement: globalThis.HTMLElement,
  HTMLIFrameElement: globalThis.HTMLIFrameElement,
  Node: globalThis.Node,
  getComputedStyle: globalThis.getComputedStyle,
  IS_REACT_ACT_ENVIRONMENT: (globalThis as Record<string, unknown>).IS_REACT_ACT_ENVIRONMENT,
}

afterEach(() => {
  Object.assign(globalThis, origDomGlobals)
})

function installMinimalDom() {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  const makeNode = (nodeType: number, nodeName: string, ownerDocument: Record<string, unknown>, ns?: string) => {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const node: Record<string, unknown> = {
      nodeType,
      nodeName,
      tagName: nodeType === 1 ? nodeName : undefined,
      namespaceURI: ns,
      ownerDocument,
      parentNode: null,
      get parentElement() {
        const p = this.parentNode as Record<string, unknown> | null
        return p && p.nodeType === 1 ? p : null
      },
      childNodes: [] as Record<string, unknown>[],
      get children() {
        return (this.childNodes as Record<string, unknown>[]).filter((c) => c.nodeType === 1)
      },
      style: {
        setProperty(p: string, v: string) { (this as Record<string, unknown>)[p] = v },
        removeProperty(p: string) { delete (this as Record<string, unknown>)[p] },
      },
      get className() { return attrs.get("class") ?? "" },
      set className(v: string) { attrs.set("class", String(v)) },
      get firstChild() { return (this.childNodes as Record<string, unknown>[])[0] ?? null },
      get lastChild() {
        const kids = this.childNodes as Record<string, unknown>[]
        return kids[kids.length - 1] ?? null
      },
      get nextSibling() {
        const p = this.parentNode as { childNodes: unknown[] } | null
        if (!p) return null
        const idx = p.childNodes.indexOf(this)
        return idx >= 0 && idx + 1 < p.childNodes.length ? p.childNodes[idx + 1] : null
      },
      get textContent(): string {
        if (this.nodeType === 3) return String(this.nodeValue ?? "")
        return (this.childNodes as { textContent: string }[]).map((c) => c.textContent).join("")
      },
      set textContent(v: string) {
        this.childNodes = []
        if (v) (this.appendChild as (c: unknown) => unknown)((ownerDocument.createTextNode as (t: string) => unknown)(String(v)))
      },
      appendChild(child: Record<string, unknown>) {
        if (child.parentNode) (child.parentNode as { removeChild: (c: unknown) => void }).removeChild(child)
        child.parentNode = this
        ;(this.childNodes as Record<string, unknown>[]).push(child)
        return child
      },
      insertBefore(child: Record<string, unknown>, ref: Record<string, unknown> | null) {
        if (!ref) return (this.appendChild as (c: unknown) => unknown)(child)
        if (child.parentNode) (child.parentNode as { removeChild: (c: unknown) => void }).removeChild(child)
        const kids = this.childNodes as Record<string, unknown>[]
        const idx = kids.indexOf(ref)
        child.parentNode = this
        if (idx < 0) kids.push(child)
        else kids.splice(idx, 0, child)
        return child
      },
      insertAdjacentElement(position: string, el: Record<string, unknown>) {
        if (position === "afterbegin") {
          return (this.insertBefore as (c: unknown, r: unknown) => unknown)(el, (this.firstChild as unknown) ?? null)
        }
        return (this.appendChild as (c: unknown) => unknown)(el)
      },
      removeChild(child: Record<string, unknown>) {
        const kids = this.childNodes as Record<string, unknown>[]
        const idx = kids.indexOf(child)
        if (idx >= 0) kids.splice(idx, 1)
        child.parentNode = null
        return child
      },
      remove() {
        const p = this.parentNode as { removeChild: (c: unknown) => void } | null
        if (p) p.removeChild(this)
      },
      contains(other: Record<string, unknown> | null): boolean {
        if (!other) return false
        if (other === this) return true
        return (this.childNodes as { contains: (o: unknown) => boolean }[]).some((c) => c.contains(other))
      },
      setAttribute(name: string, val: string) {
        attrs.set(name, String(val))
        if (name === "disabled") this.disabled = true
      },
      setAttributeNS(_ns: string | null, name: string, val: string) { attrs.set(name, String(val)) },
      getAttribute(name: string) { return attrs.has(name) ? attrs.get(name)! : null },
      removeAttribute(name: string) {
        attrs.delete(name)
        if (name === "disabled") this.disabled = false
      },
      hasAttribute(name: string) { return attrs.has(name) },
      addEventListener(type: string, fn: (ev: unknown) => void) {
        let set = listeners.get(type)
        if (!set) { set = new Set(); listeners.set(type, set) }
        set.add(fn)
      },
      removeEventListener(type: string, fn: (ev: unknown) => void) { listeners.get(type)?.delete(fn) },
      dispatchEvent(ev: Record<string, unknown>) {
        ev.target = ev.target ?? this
        let cur: Record<string, unknown> | null = this
        while (cur) {
          ev.currentTarget = cur
          const curListeners = cur === ownerDocument
            ? docListeners.get(String(ev.type))
            : (cur._listeners as Map<string, Set<(e: unknown) => void>> | undefined)?.get(String(ev.type))
          if (curListeners) {
            for (const fn of Array.from(curListeners)) fn(ev)
          }
          if (!ev.bubbles) break
          cur = (cur.parentNode as Record<string, unknown> | null) ?? (cur === ownerDocument ? null : ownerDocument)
        }
        return true
      },
      _listeners: listeners,
      focus() { ownerDocument.activeElement = this },
      blur() { if (ownerDocument.activeElement === this) ownerDocument.activeElement = null },
      getBoundingClientRect() { return { top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0, x: 0, y: 0, toJSON() {} } },
      click() {
        if (this.disabled) return
        ;(this.dispatchEvent as (e: Record<string, unknown>) => boolean)({
          type: "click",
          bubbles: true,
          cancelable: true,
          preventDefault() {},
          stopPropagation() {},
        })
      },
      querySelectorAll(selector: string) {
        const m = selector.match(/^\[data-testid="([^"]+)"\]$/)
        const matches: Record<string, unknown>[] = []
        const walk = (n: Record<string, unknown>) => {
          if (n.nodeType === 1 && m && (n.getAttribute as (k: string) => string | null)("data-testid") === m[1]) {
            matches.push(n)
          }
          for (const c of (n.childNodes as Record<string, unknown>[])) walk(c)
        }
        walk(this)
        return matches
      },
      querySelector(selector: string) {
        return (this.querySelectorAll as (s: string) => Record<string, unknown>[])(selector)[0] ?? null
      },
    }
    return node
  }
  const doc: Record<string, unknown> = {
    nodeType: 9,
    nodeName: "#document",
    activeElement: null,
    createElement(tag: string) { return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml") },
    createElementNS(ns: string, tag: string) { return makeNode(1, tag, doc, ns) },
    createTextNode(text: string) { const n = makeNode(3, "#text", doc); n.nodeValue = String(text); return n },
    createComment(text: string) { const n = makeNode(8, "#comment", doc); n.nodeValue = String(text); return n },
    createTreeWalker(rootNode: Record<string, unknown>) {
      const nodes: Record<string, unknown>[] = []
      const walk = (n: Record<string, unknown>) => {
        for (const c of (n.childNodes as Record<string, unknown>[])) {
          if (c.nodeType === 1) nodes.push(c)
          walk(c)
        }
      }
      walk(rootNode)
      let idx = -1
      return {
        currentNode: rootNode,
        nextNode() { idx += 1; if (idx >= nodes.length) return null; this.currentNode = nodes[idx]; return this.currentNode },
      }
    },
    addEventListener(type: string, fn: (ev: unknown) => void) {
      let set = docListeners.get(type)
      if (!set) { set = new Set(); docListeners.set(type, set) }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) { docListeners.get(type)?.delete(fn) },
  }
  const html = makeNode(1, "HTML", doc)
  const head = makeNode(1, "HEAD", doc)
  const body = makeNode(1, "BODY", doc)
  ;(html.appendChild as (c: unknown) => void)(head)
  ;(html.appendChild as (c: unknown) => void)(body)
  doc.documentElement = html
  doc.head = head
  doc.body = body
  doc.querySelector = body.querySelector
  doc.querySelectorAll = body.querySelectorAll
  const win: Record<string, unknown> = {
    document: doc,
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3 },
    Element: Object,
    HTMLElement: Object,
    SVGElement: Object,
    HTMLIFrameElement: class {},
    HTMLInputElement: class {},
    HTMLButtonElement: class {},
    HTMLSelectElement: class {},
    DocumentFragment: class {},
    Event: class { type: string; constructor(type: string) { this.type = type } },
    CustomEvent: class { type: string; detail: unknown; constructor(type: string, init?: { detail?: unknown }) { this.type = type; this.detail = init?.detail } },
    MouseEvent: class { type: string; constructor(type: string) { this.type = type } },
    PointerEvent: class { type: string; constructor(type: string) { this.type = type } },
    KeyboardEvent: class { type: string; constructor(type: string) { this.type = type } },
    addEventListener() {},
    removeEventListener() {},
    getComputedStyle: () => ({ getPropertyValue: () => "", pointerEvents: "auto" }),
    requestAnimationFrame: (cb: () => void) => setTimeout(cb, 0),
    cancelAnimationFrame: (id: ReturnType<typeof setTimeout>) => clearTimeout(id),
  }
  doc.defaultView = win
  Object.assign(globalThis, {
    window: win,
    document: doc,
    Element: win.Element,
    HTMLElement: win.HTMLElement,
    HTMLIFrameElement: win.HTMLIFrameElement,
    Node: win.Node,
    getComputedStyle: win.getComputedStyle,
    IS_REACT_ACT_ENVIRONMENT: true,
  })
  return { doc, win, body }
}
