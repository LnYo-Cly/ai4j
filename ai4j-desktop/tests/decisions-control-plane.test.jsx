import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  DecisionsApiClient,
  buildDecisionsHeaders,
  runSaveAndProbeFlow,
} from "../src/api/decisionsClient"
import {
  bindPersistedProviderToForm,
  buildProviderSavePayload,
  createInitialProviderForm,
  DecisionsProviderFormBody,
  shouldResetProviderModal,
} from "../src/components/control-plane/DecisionsProviderModal"
import {
  DecisionsProvidersPanelView,
  formatSentinelBackendBadge,
} from "../src/components/control-plane/DecisionsProvidersPanel"
import i18n from "../src/i18n"
import { en } from "../src/i18n/locales/en"
import { decisionsEn, decisionsZh } from "../src/i18n/locales/viewsDecisions"
import { zhCN } from "../src/i18n/locales/zh-CN"
import { DECISIONS_VENDOR_PRESETS } from "../src/types/decisions"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v, full))
    } else {
      keys.push(full)
    }
  }
  return keys.sort()
}

function makeJsonResponse(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

test("DecisionsApiClient propagates Bearer auth and Unicode-safe workspace headers across all 7 endpoints", async () => {
  const calls = []
  const transport = {
    getTarget: () => ({ baseUrl: "http://127.0.0.1:43120/", isLocal: true }),
    getWorkspace: () => "G:\\工作区\\决策测试",
    getAuthToken: () => "tok-secret-123",
  }

  const client = new DecisionsApiClient(transport, async (input, init) => {
    calls.push({
      url: String(input),
      method: init?.method,
      headers: init?.headers,
      body: init?.body ? JSON.parse(String(init.body)) : undefined,
    })
    return makeJsonResponse({ ok: true, providers: [], points: [], settings: { gateMode: "off" } })
  })

  await client.listProviders()
  await client.saveProvider({ name: "OR", vendor: "openrouter", model: "openai/gpt-4o-mini" })
  await client.probeProvider("dprov_1")
  await client.deleteProvider("dprov_1")
  await client.getSettings()
  await client.updateSettings({ gateMode: "auto-promote", gateMinConfidence: 0.9 })
  await client.listPoints()

  expect(calls.length).toBe(7)
  expect(calls.map((c) => new URL(c.url).pathname)).toEqual([
    "/harness/decisions/providers",
    "/harness/decisions/providers/save",
    "/harness/decisions/providers/probe",
    "/harness/decisions/providers/delete",
    "/harness/decisions/settings",
    "/harness/decisions/settings/update",
    "/harness/decisions/points",
  ])

  for (const call of calls) {
    const parsedUrl = new URL(call.url)
    expect(parsedUrl.searchParams.get("workspace")).toBe("G:\\工作区\\决策测试")
    expect(call.headers.Authorization).toBe("Bearer tok-secret-123")
    expect(call.headers["x-ai4j-workspace-utf8"]).toBe(encodeURIComponent("G:\\工作区\\决策测试"))
    // Non-ASCII workspace must NOT be put into raw ISO-8859-1 x-ai4j-workspace header
    expect(call.headers["x-ai4j-workspace"]).toBeUndefined()
  }

  const asciiHeaders = buildDecisionsHeaders(
    { ...transport, getWorkspace: () => "G:/repo/demo" },
    true,
  )
  expect(asciiHeaders["x-ai4j-workspace"]).toBe("G:/repo/demo")
  expect(asciiHeaders["x-ai4j-workspace-utf8"]).toBe(encodeURIComponent("G:/repo/demo"))
  expect(asciiHeaders["Content-Type"]).toBe("application/json")
})

test("DecisionsApiClient surfaces structured server error messages", async () => {
  const client = new DecisionsApiClient(
    {
      getTarget: () => ({ baseUrl: "/api", isLocal: true }),
      getWorkspace: () => null,
      getAuthToken: () => "",
    },
    async () => makeJsonResponse({ error: "gateMinConfidence must be in [0.0, 1.0]" }, 400),
  )

  await expect(client.updateSettings({ gateMinConfidence: 1.5 })).rejects.toThrow(
    "gateMinConfidence must be in [0.0, 1.0]",
  )
})

test("Provider form keeps write-only API key blank in edit mode and omits it unless modified", () => {
  expect(DECISIONS_VENDOR_PRESETS.length).toBe(7)

  const existing = {
    providerId: "dprov_or",
    name: "OpenRouter Primary",
    vendor: "openrouter",
    model: "openai/gpt-4o-mini",
    baseUrl: "https://openrouter.ai/api",
    hasSecret: true,
    apiKeyMasked: "sk-****9999",
    enabled: true,
    isDefault: true,
  }

  const editForm = createInitialProviderForm(existing)
  expect(editForm.apiKey).toBe("")

  const keepPayload = buildProviderSavePayload(editForm, existing)
  expect(keepPayload.providerId).toBe("dprov_or")
  expect(keepPayload.apiKey).toBeUndefined()

  const rotatedPayload = buildProviderSavePayload({ ...editForm, apiKey: "sk-new-secret" }, existing)
  expect(rotatedPayload.apiKey).toBe("sk-new-secret")
})

test("SSR renders empty state, multi-vendor list with redacted keys, digest drift, and gate modes", async () => {
  const prevLang = i18n.language
  await i18n.changeLanguage("zh-CN")
  try {
  const noop = () => {}
  const emptyHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <DecisionsProvidersPanelView
        providers={[]}
        settings={{
          defaultProviderId: null,
          enabledPoints: [],
          gateMode: "off",
          gateProviderId: null,
          gateMinConfidence: 0.85,
        }}
        points={[]}
        recentEvaluations={[]}
        probeResults={{}}
        busyAction={null}
        onAddClick={noop}
        onEditClick={noop}
        onDeleteClick={noop}
        onProbeClick={noop}
        onSetDefaultClick={noop}
        onToggleEnabled={noop}
        onTogglePoint={noop}
        onSyncPointDigest={noop}
        onSaveGate={noop}
      />
    </I18nextProvider>,
  )
  expect(emptyHtml).toContain("尚未配置决策模型 Provider")
  expect(emptyHtml).toContain("添加决策模型")

  const populatedHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <DecisionsProvidersPanelView
        providers={[
          {
            providerId: "dprov_ts",
            name: "TypeSafe Prod",
            vendor: "typesafe",
            model: "jev-latest",
            baseUrl: "https://api.typesafe.ai",
            hasSecret: true,
            apiKeyMasked: "ts-****8842",
            enabled: true,
            isDefault: true,
            lastProbeOk: true,
          },
          {
            providerId: "dprov_or",
            name: "OpenRouter Guard",
            vendor: "openrouter",
            model: "openai/gpt-4o-mini",
            baseUrl: "https://openrouter.ai/api",
            hasSecret: false,
            credentialRef: "env:OPENROUTER_API_KEY",
            enabled: true,
            isDefault: false,
            lastProbeOk: false,
            lastProbeMessage: "401 Unauthorized",
          },
        ]}
        settings={{
          defaultProviderId: "dprov_ts",
          enabledPoints: [
            { pointId: "task_submission_review", bindingDigestPrefix: "aaaa1111bbbb" },
            { pointId: "task_completion_audit", bindingDigestPrefix: "old000000000" },
          ],
          gateMode: "auto-promote",
          gateProviderId: "dprov_or",
          gateMinConfidence: 0.9,
        }}
        points={[
          {
            pointId: "task_submission_review",
            registered: true,
            triggerHook: "after_task_submit",
            description: "Assess submission readiness",
            declarationDigest: "aaaa1111bbbbccccdddd",
            enabled: true,
            bindingDigestPrefix: "aaaa1111bbbb",
            digestMatches: true,
            effectiveProviderId: "dprov_ts",
          },
          {
            pointId: "task_completion_audit",
            registered: true,
            triggerHook: "after_task_complete",
            description: "Audit closeout quality",
            declarationDigest: "9999888877776666",
            enabled: true,
            bindingDigestPrefix: "old000000000",
            digestMatches: false,
            effectiveProviderId: "dprov_ts",
          },
        ]}
        recentEvaluations={[
          {
            eventId: "ev_1",
            pointId: "task_submission_review",
            status: "EVALUATED",
            model: "jev-latest",
            latencyMs: 142,
          },
        ]}
        probeResults={{
          dprov_ts: { ok: true, vendor: "typesafe", model: "jev-latest", latencyMs: 118, statusCode: 200 },
        }}
        busyAction={null}
        onAddClick={noop}
        onEditClick={noop}
        onDeleteClick={noop}
        onProbeClick={noop}
        onSetDefaultClick={noop}
        onToggleEnabled={noop}
        onTogglePoint={noop}
        onSyncPointDigest={noop}
        onSaveGate={noop}
      />
    </I18nextProvider>,
  )

  expect(populatedHtml).toContain("TypeSafe Prod")
  expect(populatedHtml).toContain("ts-****8842")
  expect(populatedHtml).toContain("env:OPENROUTER_API_KEY")
  expect(populatedHtml).toContain("连通正常 · 118ms")
  expect(populatedHtml).toContain("401 Unauthorized")
  expect(populatedHtml).toContain("摘要一致")
  expect(populatedHtml).toContain("摘要已漂移")
  expect(populatedHtml).toContain("同步摘要")
  expect(populatedHtml).toContain("0.90")
  expect(populatedHtml).toContain("EVALUATED")
  } finally {
    await i18n.changeLanguage(prevLang)
  }
})

test("DecisionsProviderFormBody renders all 7 vendors and Sentinel badge reflects Harness takeover", async () => {
  const prevLang = i18n.language
  await i18n.changeLanguage("en")
  try {
  const formHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <DecisionsProviderFormBody
        form={createInitialProviderForm({
          providerId: "dprov_1",
          name: "Anthropic Fast",
          vendor: "anthropic",
          model: "claude-3-5-haiku-latest",
          baseUrl: "https://api.anthropic.com",
          hasSecret: true,
          apiKeyMasked: "sk-a****1234",
          enabled: true,
          isDefault: false,
        })}
        editing={{
          providerId: "dprov_1",
          name: "Anthropic Fast",
          vendor: "anthropic",
          model: "claude-3-5-haiku-latest",
          hasSecret: true,
          apiKeyMasked: "sk-a****1234",
          enabled: true,
        }}
        advancedOpen={true}
        probeFeedback={{
          ok: false,
          vendor: "anthropic",
          model: "claude-3-5-haiku-latest",
          latencyMs: 320,
          statusCode: 401,
          message: "Invalid API key",
        }}
        onChange={() => {}}
        onSelectVendor={() => {}}
        onToggleAdvanced={() => {}}
      />
    </I18nextProvider>,
  )

  for (const preset of DECISIONS_VENDOR_PRESETS) {
    expect(formHtml).toContain(`decisions-vendor-option-${preset.code}`)
  }
  expect(formHtml).toContain("sk-a****1234")
  expect(formHtml).toContain("Invalid API key")

  const t = i18n.t.bind(i18n)
  const managedBadge = formatSentinelBackendBadge(
    {
      enabled: true,
      backend: "harness-decisions",
      backendUsed: "harness-decisions",
      managedByHarnessDecisions: true,
      vendor: "openrouter",
      model: "openai/gpt-4o-mini",
      totalTicks: 5,
      zeroCostFilteredCount: 2,
      systemOneEvaluatedCount: 3,
      ignoredCount: 2,
      digestCount: 1,
      wakeupCount: 0,
      escalateCount: 0,
      filterRatio: 0.4,
    },
    t,
  )
  expect(managedBadge.variant).toBe("teal")
  expect(managedBadge.label).toContain("OpenRouter")
  expect(managedBadge.label).toContain("openai/gpt-4o-mini")

  const rulesBadge = formatSentinelBackendBadge(undefined, t)
  expect(rulesBadge.variant).toBe("blue")
  } finally {
    await i18n.changeLanguage(prevLang)
  }
})

test("B1 & N1 regression: failed or throwing Save & Probe binds persisted providerId, refreshes panel, prevents duplicates on retry, and clears default when toggled off", async () => {
  const savedRequests = []
  let probeCalls = 0
  let refreshCount = 0
  let boundEditing = null
  let form = {
    ...createInitialProviderForm(null, true),
    vendor: "openrouter",
    name: "OpenRouter Sentinel",
    model: "openai/gpt-4o-mini",
    baseUrl: "https://openrouter.ai/api",
    apiKey: "sk-or-bad-0000",
    setDefault: true,
  }

  const fakeApi = {
    saveProvider: async (input) => {
      savedRequests.push(input)
      const providerId = input.providerId || `dprov_gen_${savedRequests.length}`
      return {
        ok: true,
        created: !input.providerId,
        provider: {
          providerId,
          name: input.name || providerId,
          vendor: input.vendor || "openrouter",
          model: input.model || "openai/gpt-4o-mini",
          baseUrl: input.baseUrl || "https://openrouter.ai/api",
          hasSecret: true,
          apiKeyMasked: input.apiKey ? `sk-****${input.apiKey.slice(-4)}` : "sk-****0000",
          enabled: input.enabled !== false,
          isDefault: Boolean(input.setDefault),
        },
        settings: {
          defaultProviderId: providerId,
          enabledPoints: [],
          gateMode: "off",
          gateProviderId: null,
          gateMinConfidence: 0.85,
        },
      }
    },
    probeProvider: async (providerId) => {
      probeCalls += 1
      if (probeCalls === 1) {
        return {
          ok: false,
          providerId,
          probe: {
            ok: false,
            vendor: "openrouter",
            model: "openai/gpt-4o-mini",
            latencyMs: 95,
            statusCode: 401,
            message: "Invalid OpenRouter key",
          },
        }
      }
      if (probeCalls === 2) {
        throw new Error("HTTP 503 Upstream Timeout")
      }
      return {
        ok: true,
        providerId,
        probe: {
          ok: true,
          vendor: "openrouter",
          model: "openai/gpt-4o-mini",
          latencyMs: 42,
          statusCode: 200,
          message: "OK",
        },
      }
    },
    updateSettings: async (input) => ({
      defaultProviderId: input.defaultProviderId || null,
      enabledPoints: [],
      gateMode: "off",
      gateProviderId: null,
      gateMinConfidence: 0.85,
    }),
  }

  // Attempt 1: create -> probe fails (401). Must bind generated providerId immediately and keep user fields.
  const firstRes = await runSaveAndProbeFlow(
    {
      ...fakeApi,
      onSaved: (saved) => {
        boundEditing = saved
        form = bindPersistedProviderToForm(form, saved)
      },
      onRefreshAfterSave: () => {
        refreshCount += 1
      },
    },
    buildProviderSavePayload(form, boundEditing),
    true,
  )
  expect(firstRes.probe?.ok).toBe(false)
  expect(boundEditing?.providerId).toBe("dprov_gen_1")
  expect(form.providerId).toBe("dprov_gen_1")
  expect(form.apiKey).toBe("")
  expect(form.vendor).toBe("openrouter")
  expect(form.name).toBe("OpenRouter Sentinel")
  expect(refreshCount).toBe(1)

  // Attempt 2: retry with fixed key -> probe throws 503. Must update dprov_gen_1 (NO duplicate) AND still refresh.
  form = { ...form, apiKey: "sk-or-good-4321" }
  await expect(
    runSaveAndProbeFlow(
      {
        ...fakeApi,
        onSaved: (saved) => {
          boundEditing = saved
          form = bindPersistedProviderToForm(form, saved)
        },
        onRefreshAfterSave: () => {
          refreshCount += 1
        },
      },
      buildProviderSavePayload(form, boundEditing),
      true,
    ),
  ).rejects.toThrow("HTTP 503 Upstream Timeout")
  expect(savedRequests[1].providerId).toBe("dprov_gen_1")
  expect(refreshCount).toBe(2)

  // Attempt 3: retry without re-typing key -> updates dprov_gen_1, omits apiKey (keeps stored secret), probe passes.
  const thirdRes = await runSaveAndProbeFlow(
    {
      ...fakeApi,
      onSaved: (saved) => {
        boundEditing = saved
        form = bindPersistedProviderToForm(form, saved)
      },
      onRefreshAfterSave: () => {
        refreshCount += 1
      },
    },
    buildProviderSavePayload(form, boundEditing),
    true,
  )
  expect(thirdRes.probe?.ok).toBe(true)
  expect(savedRequests[2].providerId).toBe("dprov_gen_1")
  expect(savedRequests[2].apiKey).toBeUndefined()
  expect(refreshCount).toBe(3)

  // N1: unsetting default on an existing default provider explicitly clears defaultProviderId
  const settingsCalls = []
  await runSaveAndProbeFlow(
    {
      ...fakeApi,
      updateSettings: async (input) => {
        settingsCalls.push(input)
        return fakeApi.updateSettings(input)
      },
    },
    { ...buildProviderSavePayload({ ...form, setDefault: false }, boundEditing), setDefault: false },
    false,
    true,
  )
  expect(settingsCalls).toEqual([{ defaultProviderId: "" }])
})

test("B2 regression: modal only resets on closed-to-open transition, never when isFirstProvider flips while open", () => {
  expect(shouldResetProviderModal(false, true)).toBe(true)
  expect(shouldResetProviderModal(true, true)).toBe(false)
  expect(shouldResetProviderModal(true, false)).toBe(false)
  expect(shouldResetProviderModal(false, false)).toBe(false)
})

test("decisionsZh and decisionsEn maintain 1:1 i18n key parity and are wired into root locales", () => {
  const zhDecisionKeys = collectLeafKeys(decisionsZh)
  const enDecisionKeys = collectLeafKeys(decisionsEn)
  expect(zhDecisionKeys).toEqual(enDecisionKeys)
  expect(zhDecisionKeys.length).toBeGreaterThanOrEqual(60)

  const zhRootKeys = collectLeafKeys(zhCN)
  const enRootKeys = collectLeafKeys(en)
  expect(zhRootKeys).toEqual(enRootKeys)
})
