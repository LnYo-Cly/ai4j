import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  configureAutoClaim,
  createPoolRuntime,
  getRuntimePoolStatus,
  normalizeSdkProtocol,
  probePoolRuntime,
  removePoolRuntime,
  resetRuntimeCircuit,
  toggleWorkerWhitelist,
  triggerAutoClaim,
  updateMemoryPolicy,
  updatePoolRuntime,
  updateRuntimePoolPolicy,
} from "../src/api/computePoolClient"
import { ModelsAndRuntimesPanel } from "../src/components/settings/ModelsAndRuntimesPanel"
import { SETTINGS_MODELS_ID, SettingsSidebar } from "../src/components/settings/SettingsSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import i18n from "../src/i18n"
import { icebergEn, icebergZh } from "../src/i18n/locales/viewsIceberg"
import type { RuntimeInstanceItem, RuntimePoolSummary } from "../src/runtimeTypes"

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

describe("P2-A Compute Pool & Unified Models/Runtimes UI (CH5 + TP-M1-05)", () => {
  test("computePool i18n maintains strict 1:1 zh-CN / en key parity with non-empty values", () => {
    const zhKeys = collectLeafKeys(icebergZh.computePool as unknown as Record<string, unknown>)
    const enKeys = collectLeafKeys(icebergEn.computePool as unknown as Record<string, unknown>)
    expect(zhKeys).toEqual(enKeys)
    expect(zhKeys.length).toBeGreaterThan(50)
    for (const key of zhKeys) {
      const zhVal = (icebergZh.computePool as Record<string, string>)[key]
      const enVal = (icebergEn.computePool as Record<string, string>)[key]
      expect(zhVal.trim().length).toBeGreaterThan(0)
      expect(enVal.trim().length).toBeGreaterThan(0)
    }
  })

  test("Unified Settings/Models/Runtimes source files satisfy design-token hygiene (zero zinc-*, zero #hex, zero hardcoded CJK)", () => {
    const root = resolve(import.meta.dir, "..")
    const noCjkFiles = [
      "src/api/computePoolClient.ts",
      "src/components/settings/ModelsAndRuntimesPanel.tsx",
      "src/components/settings/SettingsSidebar.tsx",
      "src/components/SettingsView.tsx",
      "src/components/MemoryView.tsx",
      "src/components/RemoteAccessPanel.tsx",
      "src/components/PluginsView.tsx",
    ]
    for (const rel of noCjkFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese`).toBe(false)
    }

    const tokenFiles = [...noCjkFiles, "src/components/workbench/WorkbenchHeader.tsx"]
    for (const rel of tokenFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(
        /\b(bg|text|border|divide)-zinc-\d{2,3}\b/.test(src),
        `${rel} must use --ai4j-* tokens instead of raw zinc-*`,
      ).toBe(false)
      expect(/#[0-9a-fA-F]{6}\b/.test(src), `${rel} must not contain raw #hex colors`).toBe(false)
    }
  })

  test("computePoolClient hits exact HTTP methods, paths, and payloads for all 11 endpoints", async () => {
    const calls: Array<{ method: string; path: string; body: unknown }> = []
    const mockTransport = {
      request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
        calls.push({ method, path, body })
        return {} as T
      },
    }

    await getRuntimePoolStatus(mockTransport)
    await createPoolRuntime(mockTransport, {
      name: "openai-acct-1",
      runtimeType: "ai4j-sdk",
      providerId: "openai",
      protocol: "responses",
      poolGroup: "coding",
      maxConcurrent: 4,
      weight: 20,
      tier: 8,
      apiKey: "dummy-vault-secret-create",
    })
    await updatePoolRuntime(mockTransport, {
      id: "rt-1",
      maxConcurrent: 6,
      weight: 30,
      enabled: true,
    })
    await removePoolRuntime(mockTransport, "rt-1")
    await probePoolRuntime(mockTransport, "rt-2")
    await resetRuntimeCircuit(mockTransport, "rt-2")
    await configureAutoClaim(mockTransport, {
      enabled: true,
      pollIntervalMs: 15000,
      maxConcurrent: 4,
    })
    await triggerAutoClaim(mockTransport)
    await toggleWorkerWhitelist(mockTransport, {
      profileName: "OpenAI",
      model: "gpt-5",
      enabled: true,
    })
    await updateRuntimePoolPolicy(mockTransport, {
      machineMaxConcurrent: 6,
      allowedProfiles: ["OpenAI"],
    })
    await updateMemoryPolicy(mockTransport, { forbidGlobalMemory: true })

    expect(calls).toEqual([
      { method: "GET", path: "/harness/runtime/pool", body: undefined },
      {
        method: "POST",
        path: "/harness/runtime/create",
        body: {
          name: "openai-acct-1",
          runtimeType: "ai4j-sdk",
          providerId: "openai",
          protocol: "responses",
          poolGroup: "coding",
          maxConcurrent: 4,
          weight: 20,
          tier: 8,
          apiKey: "dummy-vault-secret-create",
        },
      },
      {
        method: "POST",
        path: "/harness/runtime/update",
        body: { id: "rt-1", maxConcurrent: 6, weight: 30, enabled: true },
      },
      { method: "POST", path: "/harness/runtime/remove", body: { id: "rt-1" } },
      { method: "POST", path: "/harness/runtime/probe", body: { id: "rt-2" } },
      { method: "POST", path: "/harness/runtime/circuit/reset", body: { id: "rt-2" } },
      {
        method: "POST",
        path: "/harness/autoclaim/configure",
        body: { enabled: true, pollIntervalMs: 15000, maxConcurrent: 4 },
      },
      { method: "POST", path: "/harness/autoclaim/trigger", body: {} },
      {
        method: "POST",
        path: "/harness/runtime/whitelist/toggle",
        body: { profileName: "OpenAI", model: "gpt-5", enabled: true },
      },
      {
        method: "POST",
        path: "/harness/runtime/pool/policy",
        body: { machineMaxConcurrent: 6, allowedProfiles: ["OpenAI"] },
      },
      {
        method: "POST",
        path: "/harness/memory/policy",
        body: { forbidGlobalMemory: true },
      },
    ])
  })

  test("ModelsAndRuntimesPanel SSR renders runtime pool, health badges, Vault Stored, Reset Circuit, AutoClaim, exhausted banner, and NEVER leaks secrets", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const leakedSecretSentinel = "DO-NOT-RENDER-RAW-VAULT-SECRET-XYZ"
      const leakedTokenSentinel = "DO-NOT-RENDER-RAW-BEARER-TOKEN-ABC"
      const runtimes: Array<RuntimeInstanceItem & Record<string, unknown>> = [
        {
          id: "rt-sdk-1",
          name: "OpenAI Main",
          runtimeType: "ai4j-sdk",
          providerId: "openai",
          protocol: "responses",
          model: "gpt-5",
          poolGroup: "default",
          maxConcurrent: 4,
          inFlight: 1,
          weight: 20,
          tier: 8,
          enabled: true,
          health: "ready",
          healthState: "HEALTHY",
          emaLatencyMs: 840,
          apiKeyConfigured: true,
          builtin: true,
          apiKey: leakedSecretSentinel,
          secretEnv: { OPENAI_API_KEY: leakedSecretSentinel },
        },
        {
          id: "rt-sdk-2",
          name: "DeepSeek Burst",
          runtimeType: "ai4j-sdk",
          providerId: "deepseek",
          model: "deepseek-reasoner",
          poolGroup: "coding",
          maxConcurrent: 2,
          inFlight: 2,
          weight: 10,
          tier: 5,
          enabled: true,
          health: "partial",
          healthState: "COOLDOWN_429",
          errorRate: 0.25,
          apiKeyConfigured: true,
        },
        {
          id: "rt-acp-3",
          name: "Claude ACP Work",
          runtimeType: "acp",
          command: "claude",
          poolGroup: "coding",
          maxConcurrent: 1,
          inFlight: 0,
          weight: 10,
          tier: 9,
          enabled: true,
          isolationMode: "isolated",
          mcpPolicy: "inherit",
          health: "blocked",
          healthState: "AUTH_EXPIRED",
          lastError: "Token expired",
          secretEnvKeys: ["ANTHROPIC_API_KEY"],
          token: leakedTokenSentinel,
        },
      ]

      const pool: RuntimePoolSummary = {
        activeAlerts: [
          {
            alertId: "alert-1",
            poolGroup: "coding",
            severity: "critical",
            reason: "all accounts in cooldown or expired",
          },
        ],
        autoClaim: {
          enabled: true,
          intervalSeconds: 20,
          maxConcurrentWorkers: 4,
          claimedCount: 12,
          conflictSkippedCount: 3,
        },
      }

      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ModelsAndRuntimesPanel
            client={{ request: async () => ({}) } as never}
            connected
            config={{ provider: "openai", protocol: "chat", baseUrl: "https://api.openai.com", configured: true, profiles: [] }}
            activeModel="gpt-5"
            activeProtocol="chat"
            activeEffort="high"
            onSelectModel={async () => {}}
            onFetchModels={async () => ({ models: [] })}
            initialRuntimes={runtimes}
            initialPool={pool}
          />
        </I18nextProvider>,
      )

      expect(html).toContain('data-testid="models-runtimes-panel"')
      expect(html).toContain('data-testid="add-external-runtime-btn"')
      expect(html).toContain('data-testid="compute-pool-exhausted-banner"')
      expect(html).toContain('data-testid="compute-autoclaim-card"')
      expect(html).toContain('data-testid="compute-autoclaim-toggle"')
      expect(html).toContain('data-testid="compute-autoclaim-trigger"')
      expect(html).toContain('data-testid="compute-account-rt-sdk-1"')
      expect(html).toContain('data-testid="compute-account-rt-sdk-2"')
      expect(html).toContain('data-testid="compute-account-rt-acp-3"')
      expect(html).toContain('data-testid="compute-health-rt-sdk-1"')
      expect(html).toContain('data-testid="compute-health-rt-sdk-2"')
      expect(html).toContain('data-testid="compute-health-rt-acp-3"')
      expect(html).toContain("Healthy")
      expect(html).toContain("429 Cooldown")
      expect(html).toContain("Auth Expired")
      expect(html).toContain("Vault Stored")
      expect(html).toContain("Claimed 12")
      expect(html).toContain("Conflict-skipped 3")

      // Reset Circuit only on degraded accounts, NOT healthy
      expect(html).not.toContain('data-testid="compute-reset-rt-sdk-1"')
      expect(html).toContain('data-testid="compute-reset-rt-sdk-2"')
      expect(html).toContain('data-testid="compute-reset-rt-acp-3"')

      // Zero plaintext secret leakage & zero CJK leakage in English mode
      expect(html).not.toContain(leakedSecretSentinel)
      expect(html).not.toContain(leakedTokenSentinel)
      expect(/[\u4e00-\u9fff]/.test(html)).toBe(false)

      // No exhausted banner when activeAlerts is empty
      const healthyHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ModelsAndRuntimesPanel
            client={{ request: async () => ({}) } as never}
            connected
            config={{ provider: "openai", protocol: "chat", baseUrl: "https://api.openai.com", configured: true, profiles: [] }}
            activeModel="gpt-5"
            activeProtocol="chat"
            activeEffort="high"
            onSelectModel={async () => {}}
            onFetchModels={async () => ({ models: [] })}
            initialRuntimes={[runtimes[0]]}
            initialPool={{ activeAlerts: [], autoClaim: { enabled: false } }}
          />
        </I18nextProvider>,
      )
      expect(healthyHtml).not.toContain('data-testid="compute-pool-exhausted-banner"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("SettingsSidebar renders Models & Runtimes nav entry and shows rose dot only when poolAlertCount > 0", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const commonProps = {
        width: 224,
        sections: [],
        activeId: SETTINGS_MODELS_ID,
        searchQuery: "",
        activeLocale: "en" as const,
        remoteStatus: null,
        hasAppearanceInSections: false,
        onSelectSection: () => {},
        onSearchChange: () => {},
      }

      const healthySidebar = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsSidebar {...commonProps} poolAlertCount={0} />
        </I18nextProvider>,
      )
      expect(healthySidebar).toContain('data-testid="settings-nav-__models__"')
      expect(healthySidebar).toContain("Models &amp; Providers")
      expect(healthySidebar).not.toContain("bg-rose-500")

      const alertSidebar = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsSidebar {...commonProps} poolAlertCount={2} />
        </I18nextProvider>,
      )
      expect(alertSidebar).toContain('data-testid="settings-nav-__models__"')
      expect(alertSidebar).toContain("bg-rose-500")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("WorkbenchHeader renders ZERO pool chrome when poolAlertCount = 0 and high-signal rose alert pill when > 0", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const baseProps = {
        navPage: "workbench" as const,
        workbenchTab: "chat" as const,
        showWorkbenchTabs: false,
        isEmptyLanding: false,
        isMobileViewport: false,
        isMac: false,
        workspaceName: "ai4j-sdk",
        activeWorkspacePath: "/ws/ai4j-sdk",
        hasPairedDeviceToken: false,
        modeInfo: { label: "Daily Dev", desc: "", icon: null },
        agentsSnapshot: null,
        jobs: { jobs: [], runningCount: 0, totalCount: 0 },
        files: [],
        deliverables: [],
        activeGoal: null,
        enabledPluginCount: 0,
        turnsCount: 1,
        trajectoryCount: 0,
        pluginConversationViews: [],
        rightDockOpen: false,
        rightDockTab: "overview" as const,
        daemonReconnect: null,
        connectError: null,
        ambientRunningCount: 0,
        ambientPendingCount: 0,
        onOpenMobileDrawer: () => {},
        onSelectNavPage: () => {},
        onSelectWorkbenchTab: () => {},
        onOpenRightDockTab: () => {},
        onToggleRightDock: () => {},
        onReconnectDaemon: () => {},
        onExportMarkdown: () => {},
        onOpenCommandPalette: () => {},
        onUndo: () => {},
      }

      const healthyHeader = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader {...baseProps} poolAlertCount={0} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(healthyHeader).not.toContain('data-testid="workbench-pool-alert"')

      const alertHeader = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <WorkbenchHeader
              {...baseProps}
              poolAlertCount={1}
              poolAlertLabel="Pool coding exhausted"
              onOpenComputePool={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(alertHeader).toContain('data-testid="workbench-pool-alert"')
      expect(alertHeader).toContain("Pool coding exhausted")
      expect(alertHeader).toContain("bg-rose-500")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("normalizeSdkProtocol maps legacy aliases to canonical CliProtocol values (F-01)", () => {
    expect(normalizeSdkProtocol(undefined)).toBe("chat")
    expect(normalizeSdkProtocol("")).toBe("chat")
    expect(normalizeSdkProtocol("chat_completions")).toBe("chat")
    expect(normalizeSdkProtocol("chat-completions")).toBe("chat")
    expect(normalizeSdkProtocol("openai_chat")).toBe("chat")
    expect(normalizeSdkProtocol("chat")).toBe("chat")
    expect(normalizeSdkProtocol("responses")).toBe("responses")
    expect(normalizeSdkProtocol("messages")).toBe("messages")
    expect(normalizeSdkProtocol("anthropic")).toBe("messages")
    expect(normalizeSdkProtocol("gemini")).toBe("gemini")
    expect(normalizeSdkProtocol("unknown-proto")).toBe("chat")
  })

  test("ModelsAndRuntimesPanel disables Remove button for built-in sdk-default but keeps custom runtimes removable (F-04)", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const runtimes: RuntimeInstanceItem[] = [
        {
          id: "sdk-default",
          name: "Built-in ai4j-sdk",
          runtimeType: "ai4j-sdk",
          builtin: true,
          providerId: "openai",
          protocol: "chat",
          poolGroup: "default",
          maxConcurrent: 4,
          weight: 100,
          tier: 5,
          enabled: true,
          health: "ready",
          healthState: "HEALTHY",
        },
        {
          id: "rt-custom-1",
          name: "Custom ACP",
          runtimeType: "acp",
          builtin: false,
          command: "claude",
          poolGroup: "default",
          maxConcurrent: 2,
          weight: 100,
          tier: 5,
          enabled: true,
          health: "ready",
          healthState: "HEALTHY",
        },
      ]
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ModelsAndRuntimesPanel
            client={{ request: async () => ({}) } as never}
            connected
            config={{ provider: "openai", protocol: "chat", baseUrl: "https://api.openai.com", configured: true, profiles: [] }}
            activeModel="gpt-5"
            activeProtocol="chat"
            activeEffort="high"
            onSelectModel={async () => {}}
            onFetchModels={async () => ({ models: [] })}
            initialRuntimes={runtimes}
            initialPool={{ activeAlerts: [], autoClaim: { enabled: false } }}
          />
        </I18nextProvider>,
      )
      const builtinRemoveBtn = html.match(/<button[^>]*data-testid="compute-remove-sdk-default"[^>]*>/)?.[0] ?? ""
      const customRemoveBtn = html.match(/<button[^>]*data-testid="compute-remove-rt-custom-1"[^>]*>/)?.[0] ?? ""
      expect(builtinRemoveBtn).toContain('data-testid="compute-remove-sdk-default"')
      expect(builtinRemoveBtn).toMatch(/\sdisabled(?:=""|(?=\s|>))/)
      expect(customRemoveBtn).toContain('data-testid="compute-remove-rt-custom-1"')
      expect(customRemoveBtn).not.toMatch(/\sdisabled(?:=""|(?=\s|>))/)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
