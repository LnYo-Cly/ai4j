import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  A2A_DIRECTORY_ERROR_CODES,
  A2aDirectoryApiError,
  A2aDirectoryClient,
  type A2aExpertGrantRecord,
  type A2aExpertServiceRecord,
  type A2aExpertInvocationRecord,
  freezeSanitizedPayload,
  sha256HexSync,
} from "../src/api/a2aDirectoryClient"
import { ExpertFrozenPayloadDialog } from "../src/components/a2a/ExpertFrozenPayloadDialog"
import { ExpertInvocationStatusBanner } from "../src/components/a2a/ExpertInvocationStatusBanner"
import { ExpertSharePanel } from "../src/components/a2a/ExpertSharePanel"
import { A2aInboundServerCard } from "../src/components/control-plane/A2aInboundServerCard"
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

  test("ExpertSharePanel separates share modes, shows non-monetary quotas only, and mounts in PluginsView", () => {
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

    const pluginsHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PluginsView
          plugins={[]}
          marketplace={[]}
          pluginsDir="/tmp/plugins"
          initialTab="identities"
          expertServices={[SAMPLE_SERVICE]}
          expertGrantsByService={{ [SAMPLE_SERVICE.serviceId]: [SAMPLE_GRANT] }}
          onToggle={async () => {}}
          onInstall={async () => {}}
          onUpdate={async () => {}}
          onRemove={async () => {}}
          onReload={async () => {}}
          onEnterCreatorMode={() => {}}
        />
      </I18nextProvider>,
    )
    expect(pluginsHtml).toContain('data-testid="a2a-expert-share-panel"')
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
  })
})
