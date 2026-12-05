import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { App } from "./App.js"
import {
  DECISIONS_VENDORS,
  HttpDecisionsClient,
  resolveDecisionsClient,
  type AdvisoryDecisionPointView,
  type DecisionsApiClient,
  type DecisionsProviderView,
  type DecisionsSettingsView,
} from "./client/decisionsClient.js"
import {
  executeDecisionsSlashCommand,
  formatDecisionsGateHelp,
  formatDecisionsProviderHelp,
  nextProposalGateMode,
  parseDecisionsSlashCommand,
} from "./client/decisionsCommands.js"
import { HttpKnowledgeClient } from "./client/knowledgeClient.js"
import { SLASH_COMMANDS } from "./components/Composer.js"
import { HarnessDecisionsTab } from "./components/HarnessDecisionsTab.js"
import { HarnessModal } from "./components/HarnessModal.js"
import { makeFakeAppHarness } from "./knowledgeTestHarness.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

const DARK_THEME = BUILTIN_THEMES[0]
const LIGHT_THEME = BUILTIN_THEMES.find((t) => t.variant === "light") ?? BUILTIN_THEMES[0]
const SYNTHETIC_SK = ["sk", "proj", "unitTestSecretValue0123456789"].join("-")
const SYNTHETIC_GOOGLE_KEY = ["AIza", "SyUnitTestFakeGoogleKey01234567890123"].join("")

function createInMemoryDecisionsBackend() {
  const providers = new Map<string, DecisionsProviderView>()
  let settings: DecisionsSettingsView = {
    ok: true,
    defaultProviderId: null,
    enabledPoints: [{ pointId: "post-submission-risk-audit", bindingDigestPrefix: "sha256:aaa111", providerId: null }],
    gateMode: "off",
    gateProviderId: null,
    gateMinConfidence: 0.85,
    proposalGatePolicy: { mode: "off", providerId: null, minConfidence: 0.85 },
  }
  const declarations: AdvisoryDecisionPointView[] = [
    {
      pointId: "post-submission-risk-audit",
      registered: true,
      triggerHook: "POST_SUBMISSION",
      description: "Post-submission risk triage",
      declarationDigest: "sha256:aaa111",
      enabled: true,
      bindingDigestPrefix: "sha256:aaa111",
      digestMatches: true,
      effectiveProviderId: null,
    },
    {
      pointId: "post-completion-retrospective",
      registered: true,
      triggerHook: "POST_COMPLETION",
      description: "Post-completion retro",
      declarationDigest: "sha256:bbb222",
      enabled: false,
      bindingDigestPrefix: null,
      digestMatches: false,
      effectiveProviderId: null,
    },
  ]
  const calls: Array<{ method: string; url: string; headers: Record<string, string>; body?: Record<string, unknown> }> = []
  let nextProbeBehavior: { ok: boolean; statusCode: number; latencyMs: number; message: string } = {
    ok: true,
    statusCode: 200,
    latencyMs: 42,
    message: "Connected cleanly",
  }

  const syncDefaultFlags = () => {
    for (const p of providers.values()) {
      p.isDefault = Boolean(settings.defaultProviderId && p.providerId === settings.defaultProviderId)
    }
  }
  const buildPoints = (): AdvisoryDecisionPointView[] => {
    const byId = new Map(settings.enabledPoints.map((b) => [b.pointId, b]))
    const fallbackProv = settings.defaultProviderId ?? Array.from(providers.values()).find((p) => p.enabled)?.providerId ?? null
    return declarations.map((d) => {
      const b = byId.get(d.pointId)
      const enabled = Boolean(b)
      return {
        ...d,
        enabled,
        bindingDigestPrefix: b?.bindingDigestPrefix ?? null,
        digestMatches: enabled && Boolean(b?.bindingDigestPrefix && d.declarationDigest?.startsWith(b.bindingDigestPrefix)),
        bindingProviderId: b?.providerId ?? null,
        effectiveProviderId: b?.providerId ?? fallbackProv,
      }
    })
  }

  const fakeFetch = (async (input: string | URL | Request, init?: RequestInit) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url
    const method = init?.method ?? "GET"
    const headers = (init?.headers ?? {}) as Record<string, string>
    const body = typeof init?.body === "string" && init.body ? (JSON.parse(init.body) as Record<string, unknown>) : undefined
    calls.push({ method, url, headers, body })

    if (headers["X-AI4J-Token"] === "expired") {
      return new Response(JSON.stringify({ ok: false, error: "Unauthorized" }), { status: 401 })
    }
    const path = new URL(url).pathname
    if (method === "GET" && path === "/harness/decisions/providers") {
      syncDefaultFlags()
      return Response.json({
        ok: true,
        defaultProviderId: settings.defaultProviderId,
        providers: Array.from(providers.values()),
        vendors: DECISIONS_VENDORS.map((code) => ({ code, defaultModel: "default", chatBacked: code !== "typesafe" && code !== "decisions-http" })),
      })
    }
    if (method === "POST" && path === "/harness/decisions/providers/save") {
      const id = String(body?.providerId ?? "")
      const existing = providers.get(id)
      const created = !existing
      const credRef = body?.credentialRef !== undefined ? (body.credentialRef as string | null) : existing?.credentialRef ?? null
      const saved: DecisionsProviderView = {
        providerId: id,
        name: String(body?.name ?? existing?.name ?? id),
        vendor: String(body?.vendor ?? existing?.vendor ?? "typesafe"),
        model: String(body?.model ?? existing?.model ?? "jev-latest"),
        baseUrl: (body?.baseUrl as string | undefined) ?? existing?.baseUrl ?? "https://api.example.com",
        credentialRef: credRef,
        hasSecret: Boolean(credRef || existing?.hasSecret),
        apiKeyMasked: credRef ? "env****ref" : existing?.apiKeyMasked ?? null,
        enabled: body?.enabled !== undefined ? Boolean(body.enabled) : existing?.enabled ?? true,
        isDefault: Boolean(settings.defaultProviderId && settings.defaultProviderId === id),
        lastProbeOk: existing?.lastProbeOk ?? null,
        lastProbeMessage: existing?.lastProbeMessage ?? null,
      }
      providers.set(id, saved)
      if (body?.setDefault) settings = { ...settings, defaultProviderId: id }
      syncDefaultFlags()
      return Response.json({ ok: true, created, provider: saved, settings })
    }
    if (method === "POST" && path === "/harness/decisions/providers/delete") {
      const id = String(body?.providerId ?? "")
      const deleted = providers.delete(id)
      if (deleted && settings.defaultProviderId === id) settings = { ...settings, defaultProviderId: null }
      if (deleted && settings.gateProviderId === id) {
        settings = { ...settings, gateProviderId: null, proposalGatePolicy: { ...settings.proposalGatePolicy, providerId: null } }
      }
      return Response.json({ ok: true, deleted, providerId: id, settings })
    }
    if (method === "POST" && path === "/harness/decisions/providers/probe") {
      const id = String(body?.providerId ?? "")
      const existing = providers.get(id)
      if (!existing) return new Response(JSON.stringify({ ok: false, error: `decisions provider not found: ${id}` }), { status: 400 })
      existing.lastProbeOk = nextProbeBehavior.ok
      existing.lastProbeMessage = nextProbeBehavior.message
      return Response.json({
        ok: nextProbeBehavior.ok,
        providerId: id,
        probe: {
          ok: nextProbeBehavior.ok,
          vendor: existing.vendor,
          model: existing.model,
          latencyMs: nextProbeBehavior.latencyMs,
          statusCode: nextProbeBehavior.statusCode,
          message: nextProbeBehavior.message,
        },
        provider: { ...existing },
      })
    }
    if (method === "GET" && path === "/harness/decisions/settings") {
      return Response.json({ ...settings, ok: true })
    }
    if (method === "POST" && path === "/harness/decisions/settings/update") {
      const nextDefault = "defaultProviderId" in (body ?? {}) ? ((body?.defaultProviderId as string | null) ?? null) : settings.defaultProviderId
      const nextMode = (body?.gateMode as string | undefined) ?? settings.gateMode
      const nextGateProv = "gateProviderId" in (body ?? {}) ? ((body?.gateProviderId as string | null) ?? null) : settings.gateProviderId
      const nextConf = typeof body?.gateMinConfidence === "number" ? body.gateMinConfidence : settings.gateMinConfidence
      const nextPoints = Array.isArray(body?.enabledPoints)
        ? (body.enabledPoints as Array<string | { pointId: string; bindingDigestPrefix?: string | null; providerId?: string | null }>).map((item) =>
            typeof item === "string" ? { pointId: item, bindingDigestPrefix: "sha256:aaa111", providerId: null } : item,
          )
        : settings.enabledPoints
      settings = {
        ok: true,
        defaultProviderId: nextDefault,
        enabledPoints: nextPoints,
        gateMode: nextMode,
        gateProviderId: nextGateProv,
        gateMinConfidence: nextConf,
        proposalGatePolicy: { mode: nextMode, providerId: nextGateProv, minConfidence: nextConf },
      }
      syncDefaultFlags()
      return Response.json(settings)
    }
    if (method === "GET" && path === "/harness/decisions/points") {
      return Response.json({ ok: true, defaultProviderId: settings.defaultProviderId, points: buildPoints(), recentEvaluations: [] })
    }
    return new Response(JSON.stringify({ ok: false, error: `Unknown route: ${method} ${path}` }), { status: 404 })
  }) as typeof fetch

  return {
    calls,
    fakeFetch,
    providers,
    setNextProbe: (b: typeof nextProbeBehavior) => { nextProbeBehavior = b },
    setSettings: (s: DecisionsSettingsView) => { settings = s },
  }
}

describe("Slice 4: OpenTUI Decisions Client, Slash Commands & HarnessDecisionsTab", () => {
  test("HttpDecisionsClient supports all 7 vendors CRUD, probe OK/FAIL, HTTP errors, and Unicode workspace/auth headers", async () => {
    const backend = createInMemoryDecisionsBackend()
    const unicodeWorkspace = "G:/工作区/决策测试"
    const client = new HttpDecisionsClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234/", workspace: unicodeWorkspace, token: "tok-dec-1" }),
      fetchImpl: backend.fakeFetch,
    })

    for (const vendor of DECISIONS_VENDORS) {
      const saved = await client.saveProvider({
        providerId: `p-${vendor}`,
        vendor,
        model: `model-${vendor}`,
        baseUrl: vendor === "decisions-http" ? "https://decisions.internal/eval" : undefined,
        credentialRef: "env:DECISIONS_KEY",
      })
      expect(saved.ok).toBe(true)
      expect(saved.created).toBe(true)
      expect(saved.provider.vendor).toBe(vendor)
    }
    // Unicode workspace header uses X-AI4J-Workspace-Utf8 and omits non-ISO-8859-1 X-AI4J-Workspace
    expect(backend.calls[0].headers["X-AI4J-Workspace-Utf8"]).toBe(encodeURIComponent(unicodeWorkspace))
    expect(backend.calls[0].headers["X-AI4J-Workspace"]).toBeUndefined()
    expect(backend.calls[0].headers["Authorization"]).toBe("Bearer tok-dec-1")
    expect(backend.calls[0].headers["X-AI4J-Token"]).toBe("tok-dec-1")

    const listed = await client.listProviders()
    expect(listed.providers.length).toBe(7)

    // Probe OK and Probe FAIL (HTTP 200 with ok=false)
    const okProbe = await client.probeProvider("p-typesafe")
    expect(okProbe.ok).toBe(true)
    expect(okProbe.probe.latencyMs).toBe(42)

    backend.setNextProbe({ ok: false, statusCode: 502, latencyMs: 185, message: "Upstream 502" })
    const failProbe = await client.probeProvider("p-google")
    expect(failProbe.ok).toBe(false)
    expect(failProbe.probe.statusCode).toBe(502)

    // Update settings & list points
    const updated = await client.updateSettings({ defaultProviderId: "p-anthropic", gateMode: "secondary-guard", gateMinConfidence: 0.9 })
    expect(updated.defaultProviderId).toBe("p-anthropic")
    expect(updated.gateMode).toBe("secondary-guard")
    const pts = await client.listPoints()
    expect(pts.points.length).toBe(2)

    // Delete & 401 error propagation
    const del = await client.deleteProvider("p-perplexity")
    expect(del.deleted).toBe(true)
    expect((await client.listProviders()).providers.length).toBe(6)

    const unauthClient = new HttpDecisionsClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/ascii/ws", token: "expired" }),
      fetchImpl: backend.fakeFetch,
    })
    await expect(unauthClient.listProviders()).rejects.toThrow("Unauthorized")
    expect(backend.calls[backend.calls.length - 1].headers["X-AI4J-Workspace"]).toBe("/ascii/ws")

    // resolveDecisionsClient reuses knowledgeClient HTTP connection
    const kb = new HttpKnowledgeClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/ws", token: "tok-kb" }),
      fetchImpl: backend.fakeFetch,
    })
    const { client: appClient } = makeFakeAppHarness(kb)
    const resolved = resolveDecisionsClient(appClient)
    expect(resolved).not.toBeNull()
    expect((await resolved!.getSettings()).gateMode).toBe("secondary-guard")
  })

  test("/decisions-provider & /decisions-gate parse, execute, format help, and reject invalid args & plaintext API keys", async () => {
    // Does not hijack /decisions (architecture ledger command)
    expect(parseDecisionsSlashCommand("/decisions")).toBeNull()
    expect(parseDecisionsSlashCommand("/decisions auth")).toBeNull()
    expect(parseDecisionsSlashCommand("plain text")).toBeNull()

    // Negative controls: invalid vendor, missing args, invalid confidence, invalid mode, raw plaintext API keys
    const badVendor = parseDecisionsSlashCommand("/decisions-provider add ollama p1 llama3")
    expect(badVendor?.kind).toBe("error")
    expect(badVendor?.kind === "error" && badVendor.message).toContain("Unsupported vendor")

    const httpMissingUrl = parseDecisionsSlashCommand("/decisions-provider add decisions-http d1 default")
    expect(httpMissingUrl?.kind).toBe("error")
    expect(httpMissingUrl?.kind === "error" && httpMissingUrl.message).toContain("baseUrl")

    const missingArgs = parseDecisionsSlashCommand("/decisions-provider probe")
    expect(missingArgs?.kind).toBe("error")

    for (const rawKeyCmd of [
      `/decisions-provider add openai-compatible p1 gpt-4o-mini --api-key ${SYNTHETIC_SK}`,
      `/decisions-provider add openai-compatible p1 gpt-4o-mini ${SYNTHETIC_SK}`,
      `/decisions-provider add openai-compatible p1 gpt-4o-mini https://api.openai.com ${SYNTHETIC_SK}`,
      `/decisions-provider add google g1 gemini-2.5-flash ${SYNTHETIC_GOOGLE_KEY}`,
      `/decisions-provider add anthropic a1 claude-3-5-haiku-latest https://api.anthropic.com not-an-env-ref`,
    ]) {
      const parsed = parseDecisionsSlashCommand(rawKeyCmd)
      expect(parsed?.kind).toBe("error")
      const res = await executeDecisionsSlashCommand(parsed!, null)
      expect(res.ok).toBe(false)
      expect(res.text).toContain("env:<VAR>")
      // Plaintext secret MUST NEVER be echoed in error output!
      expect(res.text).not.toContain(SYNTHETIC_SK)
      expect(res.text).not.toContain(SYNTHETIC_GOOGLE_KEY)
    }

    for (const badConf of ["0.49", "1.01", "-0.5", "NaN", "Infinity", "abc", "0.85foo", ""]) {
      const parsed = parseDecisionsSlashCommand(`/decisions-gate confidence ${badConf}`)
      expect(parsed?.kind).toBe("error")
      expect(parsed?.kind === "error" && parsed.message).toContain("[0.5, 1.0]")
    }
    expect(parseDecisionsSlashCommand("/decisions-gate mode turbo")?.kind).toBe("error")
    expect(parseDecisionsSlashCommand("/decisions-gate point")?.kind).toBe("error")
    expect(parseDecisionsSlashCommand("/decisions-gate provider")?.kind).toBe("error")

    // Help outputs
    const provHelp = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider help")!, null)
    expect(provHelp.ok).toBe(true)
    expect(provHelp.text).toBe(formatDecisionsProviderHelp())
    expect(provHelp.text).toContain("openai-compatible")

    const gateHelp = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-gate --help")!, null)
    expect(gateHelp.ok).toBe(true)
    expect(gateHelp.text).toBe(formatDecisionsGateHelp())
    expect(gateHelp.text).toContain("secondary-guard")

    // Disconnected client error
    const noDaemon = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider")!, null)
    expect(noDaemon.ok).toBe(false)
    expect(noDaemon.text).toContain("not connected")

    // Full execution flow across all subcommands
    const backend = createInMemoryDecisionsBackend()
    const client = new HttpDecisionsClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/repo", token: "tok" }),
      fetchImpl: backend.fakeFetch,
    })

    const add1 = await executeDecisionsSlashCommand(
      parseDecisionsSlashCommand("/decisions-provider add openrouter or-fast openai/gpt-4o-mini env:OPENROUTER_API_KEY")!,
      client,
    )
    expect(add1.ok).toBe(true)
    expect(add1.text).toContain("Added")
    expect(add1.text).toContain("env:OPENROUTER_API_KEY")

    const add2 = await executeDecisionsSlashCommand(
      parseDecisionsSlashCommand("/decisions-provider add decisions-http d-http dec-v1 https://dec.local/v1 credential:v1:d-http")!,
      client,
    )
    expect(add2.ok).toBe(true)

    const defRes = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider default or-fast")!, client)
    expect(defRes.ok).toBe(true)
    expect(defRes.text).toContain("or-fast")

    const probeRes = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider probe or-fast")!, client)
    expect(probeRes.ok).toBe(true)
    expect(probeRes.text).toContain("42ms")

    const disRes = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider disable d-http")!, client)
    expect(disRes.ok).toBe(true)
    expect(disRes.text).toContain("disabled")

    const enRes = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider enable d-http")!, client)
    expect(enRes.ok).toBe(true)
    expect(enRes.text).toContain("enabled")

    const listRes = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider")!, client)
    expect(listRes.ok).toBe(true)
    expect(listRes.text).toContain("*or-fast")
    expect(listRes.text).toContain("openrouter")
    expect(listRes.text).toContain("decisions-http")

    // Gate commands
    expect((await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-gate mode auto-promote")!, client)).ok).toBe(true)
    expect((await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-gate confidence 0.92")!, client)).text).toContain("0.92")
    expect((await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-gate provider d-http")!, client)).text).toContain("d-http")
    expect((await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-gate provider none")!, client)).text).toContain("override cleared")

    const enablePt = await executeDecisionsSlashCommand(
      parseDecisionsSlashCommand("/decisions-gate point enable post-completion-retrospective")!,
      client,
    )
    expect(enablePt.ok).toBe(true)
    expect(enablePt.text).toContain("digest pinned")

    const badPt = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-gate point enable nope")!, client)
    expect(badPt.ok).toBe(false)
    expect(badPt.text).toContain("post-submission-risk-audit")

    const gateStatus = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-gate")!, client)
    expect(gateStatus.ok).toBe(true)
    expect(gateStatus.text).toContain("mode=auto-promote")
    expect(gateStatus.text).toContain("minConfidence=0.92")
    expect(gateStatus.text).toContain("MATCH")

    const disablePt = await executeDecisionsSlashCommand(
      parseDecisionsSlashCommand("/decisions-gate point disable post-submission-risk-audit")!,
      client,
    )
    expect(disablePt.ok).toBe(true)

    const delRes = await executeDecisionsSlashCommand(parseDecisionsSlashCommand("/decisions-provider delete d-http")!, client)
    expect(delRes.ok).toBe(true)
    expect(delRes.text).toContain("Deleted")
  })

  test("HarnessDecisionsTab renders redacted providers, gate & digest drift, handles p/d/e/g/arrows, and has zero hardcoded hex", async () => {
    expect(nextProposalGateMode("off")).toBe("secondary-guard")
    expect(nextProposalGateMode("secondary-guard")).toBe("auto-promote")
    expect(nextProposalGateMode("auto-promote")).toBe("off")

    const backend = createInMemoryDecisionsBackend()
    const decisionsClient: DecisionsApiClient = new HttpDecisionsClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/repo", token: "tok" }),
      fetchImpl: backend.fakeFetch,
    })
    await decisionsClient.saveProvider({ providerId: "ts-main", vendor: "typesafe", model: "jev-latest", credentialRef: "env:TS_KEY", setDefault: true })
    await decisionsClient.saveProvider({ providerId: "or-backup", vendor: "openrouter", model: "openai/gpt-4o-mini", credentialRef: "env:OR_KEY" })
    // Introduce a digest drift on post-completion-retrospective so both MATCH and DRIFT render
    await decisionsClient.updateSettings({
      enabledPoints: [
        { pointId: "post-submission-risk-audit", bindingDigestPrefix: "sha256:aaa111", providerId: null },
        { pointId: "post-completion-retrospective", bindingDigestPrefix: "sha256:stale000", providerId: null },
      ],
    })
    // Probe message intentionally contains a synthetic raw key to verify redaction guard in UI
    backend.setNextProbe({ ok: true, statusCode: 200, latencyMs: 37, message: `Healthy (${SYNTHETIC_SK})` })

    let mutations = 0
    const setup = await testRender(
      () => (
        <HarnessModal
          open={true}
          theme={DARK_THEME}
          overview={null}
          decisionsClient={decisionsClient}
          onRefresh={async () => {
            mutations += 1
            return null
          }}
          onClose={() => {}}
        />
      ),
      { width: 126, height: 34 },
    )
    await Bun.sleep(25)
    // Switch to Tab 7: Decisions
    setup.mockInput.pressKey("7")
    await Bun.sleep(40)
    await setup.renderOnce()

    const initialFrame = setup.captureCharFrame()
    expect(initialFrame).toContain("7:Decisions")
    expect(initialFrame).toContain("ts-main")
    expect(initialFrame).toContain("or-backup")
    expect(initialFrame).toContain("env:TS_KEY")
    expect(initialFrame).toContain("[OFF]")
    expect(initialFrame).toContain("[DIGEST MATCH]")
    expect(initialFrame).toContain("[DIGEST DRIFT]")

    // Move selection down with 'j' to or-backup -> press 'p' to probe -> verify latency & secret redaction!
    setup.mockInput.pressKey("j")
    await Bun.sleep(20)
    setup.mockInput.pressKey("p")
    await Bun.sleep(50)
    await setup.renderOnce()
    const probedFrame = setup.captureCharFrame()
    expect(probedFrame).toContain("37ms")
    expect(probedFrame).toContain("Probe OK (or-backup)")
    expect(probedFrame).not.toContain(SYNTHETIC_SK)
    expect(probedFrame).toContain("****")

    // Press 'd' to set or-backup as default
    setup.mockInput.pressKey("d")
    await Bun.sleep(50)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Default Decisions provider set to 'or-backup'")
    expect((await decisionsClient.getSettings()).defaultProviderId).toBe("or-backup")

    // Press 'e' to disable or-backup
    setup.mockInput.pressKey("e")
    await Bun.sleep(50)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Provider 'or-backup' disabled")
    expect((await decisionsClient.listProviders()).providers.find((p) => p.providerId === "or-backup")?.enabled).toBe(false)

    // Press 'g' three times: off -> secondary-guard -> auto-promote -> off
    setup.mockInput.pressKey("g")
    await Bun.sleep(50)
    expect((await decisionsClient.getSettings()).gateMode).toBe("secondary-guard")
    setup.mockInput.pressKey("g")
    await Bun.sleep(50)
    expect((await decisionsClient.getSettings()).gateMode).toBe("auto-promote")
    setup.mockInput.pressKey("g")
    await Bun.sleep(50)
    expect((await decisionsClient.getSettings()).gateMode).toBe("off")
    expect(mutations).toBeGreaterThanOrEqual(4)
    setup.renderer.destroy()

    // Light theme standalone render check + App slash command integration + Composer autocomplete entries
    const lightSetup = await testRender(
      () => <HarnessDecisionsTab active={true} theme={LIGHT_THEME} client={decisionsClient} />,
      { width: 112, height: 26 },
    )
    await Bun.sleep(40)
    await lightSetup.renderOnce()
    expect(lightSetup.captureCharFrame()).toContain("Proposal Gate:")
    expect(lightSetup.captureCharFrame()).not.toContain(SYNTHETIC_SK)
    lightSetup.renderer.destroy()

    expect(SLASH_COMMANDS.some((c) => c.command === "/decisions-provider")).toBe(true)
    expect(SLASH_COMMANDS.some((c) => c.command === "/decisions-gate")).toBe(true)

    const { client: appClient } = makeFakeAppHarness()
    const appSetup = await testRender(() => <App client={appClient} decisionsClient={decisionsClient} />, { width: 124, height: 34 })
    await Bun.sleep(50)
    appSetup.mockInput.typeText("/decisions-gate mode secondary-guard")
    await Bun.sleep(25)
    appSetup.mockInput.pressEnter()
    await Bun.sleep(60)
    expect((await decisionsClient.getSettings()).gateMode).toBe("secondary-guard")
    appSetup.renderer.destroy()

    // Zero hardcoded hex colors across all new production files
    const hexRe = /#[0-9a-fA-F]{3,8}\b/
    for (const rel of ["src/client/decisionsClient.ts", "src/client/decisionsCommands.ts", "src/components/HarnessDecisionsTab.tsx"]) {
      expect(hexRe.test(readFileSync(join(process.cwd(), rel), "utf8"))).toBe(false)
    }
  })
})
