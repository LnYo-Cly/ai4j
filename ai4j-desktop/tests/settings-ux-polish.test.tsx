import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { AcpAgentCatalogView } from "../src/components/agents/AcpAgentCatalogView"
import { AcpModelAllowlistPicker } from "../src/components/agents/AcpModelAllowlistPicker"
import { ModelsAndRuntimesPanel } from "../src/components/settings/ModelsAndRuntimesPanel"
import { RagModelsDiscoveryBar } from "../src/components/settings/RagModelsDiscoveryBar"
import { RagModelsSection } from "../src/components/settings/RagModelsSection"
import { TooltipProvider } from "../src/components/ui/tooltip"
import i18n from "../src/i18n"
import { getDiscoveredInstanceModels, getEnabledInstanceModels } from "../src/lib/acpCatalogModel"
import { diagnoseAcpProbeError } from "../src/lib/acpDiagnostics"
import type { AcpPresetItem, RuntimeInstanceItem } from "../src/runtimeTypes"
import type { ProviderConfigSnapshot } from "../src/types"

const ROOT = resolve(import.meta.dir, "..")

describe("Settings & Popover UX polish regressions", () => {
  test("1. ModelConfigPopover clamps height to Radix available-height with top collision padding", () => {
    const src = readFileSync(resolve(ROOT, "src/components/ModelConfigPopover.tsx"), "utf8")
    expect(src).toContain("avoidCollisions")
    expect(src).toContain("collisionPadding={{ top: 48")
    expect(src).toContain("--radix-popover-content-available-height")

    const popoverSrc = readFileSync(resolve(ROOT, "src/components/ui/popover.tsx"), "utf8")
    expect(popoverSrc).toContain("collisionPadding = 12")
  })

  test("2. RagModelsSection uses progressive 3-row summary and RagModelsDiscoveryBar displays distinct profile names", () => {
    void i18n.changeLanguage("zh-CN")
    const sectionHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <RagModelsSection
            initialExpanded
            value={{
              embedding: { provider: "", model: "", baseUrl: "", apiKeyRef: "", apiKey: "", dimensions: null },
              reranker: { enabled: false, provider: "jina", model: "", baseUrl: "", apiKeyRef: "", apiKey: "" },
              wikiCompilerModel: "",
            }}
            onSave={async () => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(sectionHtml).toContain('data-testid="rag-row-embedding"')
    expect(sectionHtml).toContain('data-testid="rag-row-reranker"')
    expect(sectionHtml).toContain('data-testid="rag-row-wiki"')
    // No 14-field flat wall dumped inline
    expect(sectionHtml).not.toContain('data-testid="rag-embedding-provider-select"')
    expect(sectionHtml).not.toContain('data-testid="rag-reranker-provider-select"')

    // Two OpenAI-compatible profiles must show their real names, never duplicate "OpenAI / Compatible"
    const discoveryHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <RagModelsDiscoveryBar
          canRefresh={false}
          discovering={false}
          applyingId={null}
          discovery={null}
          providers={[
            { id: "profile:magpie-local", provider: "openai", profileName: "magpie-local", recommendedModel: "text-embedding-3-small", baseUrl: "http://127.0.0.1:3425/v1", reuseProviderProfile: "magpie-local" },
            { id: "profile:magpie-flash", provider: "openai", profileName: "magpie-flash", recommendedModel: "text-embedding-3-small", baseUrl: "http://127.0.0.1:3425/v1", reuseProviderProfile: "magpie-flash" },
          ]}
          onRefresh={() => {}}
          onApplyOption={() => {}}
        />
      </I18nextProvider>,
    )
    expect(discoveryHtml).toContain("magpie-local")
    expect(discoveryHtml).toContain("magpie-flash")
    expect(discoveryHtml).not.toContain("OpenAI / Compatible")
  })

  test("3. ModelsAndRuntimesPanel distinguishes active-model test from backup provider test without duplicating buttons", () => {
    void i18n.changeLanguage("zh-CN")
    const cfg: ProviderConfigSnapshot = {
      configured: true,
      workspace: "/ws",
      provider: "openai",
      protocol: "chat",
      model: "auto/claude-opus-4.1",
      baseUrl: "http://127.0.0.1:3425/v1",
      apiKeyConfigured: true,
      activeProfile: "magpie-local",
      profiles: [
        { name: "magpie-local", provider: "openai", protocol: "chat", baseUrl: "http://127.0.0.1:3425/v1", model: "auto/claude-opus-4.1", apiKeyConfigured: true },
        { name: "magpie-flash", provider: "openai", protocol: "chat", baseUrl: "http://127.0.0.1:3425/v1", model: "auto/gemini-3.8-flash", apiKeyConfigured: true },
      ],
    }
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <ModelsAndRuntimesPanel
            client={{} as never}
            connected
            config={cfg}
            activeModel="auto/claude-opus-4.1"
            activeProtocol="chat"
            activeEffort="high"
            onSelectModel={async () => {}}
            onFetchModels={async () => ({ models: [] })}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="verify-model-connection-btn"')
    expect(html).toContain("测试当前模型")
    // Active provider omits duplicate test button; inactive backup keeps provider test button
    expect(html).not.toContain('data-testid="provider-test-profile-magpie-local"')
    expect(html).toContain('data-testid="provider-test-profile-magpie-flash"')
    expect(html).toContain("测试供应商")
  })

  test("4. ACP auth diagnostics & enabled-models allowlist separate enabled models from discovered availableModels", () => {
    void i18n.changeLanguage("zh-CN")
    const opencodeInst: RuntimeInstanceItem = {
      id: "rt-opencode-1",
      name: "OpenCode",
      runtimeType: "acp",
      clientKind: "opencode",
      command: "opencode",
      args: ["acp"],
      isolationMode: "shared",
      enabled: true,
      health: "blocked",
      model: "opencode/muse-ember-1.1-free",
      models: ["opencode/muse-ember-1.1-free"],
      availableModels: Array.from({ length: 64 }, (_, i) => (i === 0 ? "opencode/muse-ember-1.1-free" : `provider/model-${i}`)),
      probeMessage: "ACP RPC error: Authentication required: provider authentication required",
    }

    expect(getEnabledInstanceModels(opencodeInst)).toEqual(["opencode/muse-ember-1.1-free"])
    expect(getDiscoveredInstanceModels(opencodeInst).length).toBe(64)

    const diag = diagnoseAcpProbeError(opencodeInst.probeMessage, { kind: "opencode", cliCommand: "opencode", defaultCommand: "opencode" }, opencodeInst)
    expect(diag?.kind).toBe("auth")
    expect(diag?.isIsolated).toBe(false)
    expect(diag?.loginCommand).toBe("opencode auth login")

    const isoDiag = diagnoseAcpProbeError(opencodeInst.probeMessage, { kind: "opencode", cliCommand: "opencode", defaultCommand: "opencode" }, { ...opencodeInst, isolationMode: "isolated" })
    expect(isoDiag?.kind).toBe("auth")
    expect(isoDiag?.isIsolated).toBe(true)
    expect(isoDiag?.loginCommand).toBeNull()

    const allowlistHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <AcpModelAllowlistPicker
            instance={opencodeInst}
            busy={false}
            discovering={false}
            onUpdateModels={async () => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(allowlistHtml).toContain("允许派发模型")
    expect(allowlistHtml).toContain("已启用 1 / 64")
    expect(allowlistHtml).toContain("opencode/muse-ember-1.1-free")
    expect(allowlistHtml).not.toContain("provider/model-1")

    const presets: AcpPresetItem[] = [
      { id: "opencode-acp", name: "OpenCode", clientKind: "opencode", icon: "opencode", command: "opencode", args: ["acp"], installed: true, acpAvailable: true, detectionStatus: "ready", version: "2.5.1" },
    ]
    const catalogHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <AcpAgentCatalogView
            client={{} as never}
            presets={presets}
            runtimes={[opencodeInst]}
            activeRuntimeId="sdk-default"
          />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(catalogHtml).toContain("opencode/muse-ember-1.1-free")
    expect(catalogHtml).not.toContain("+63")
  })

  test("5. ACP bridge-required card uses calm neutral surface and monochrome CTA instead of yellow+blue clash", () => {
    const src = readFileSync(resolve(ROOT, "src/components/agents/AcpAgentDetailDrawer.tsx"), "utf8")
    const bridgeIdx = src.indexOf('data-testid="acp-bridge-required-card"')
    expect(bridgeIdx).toBeGreaterThan(-1)
    const bridgeEnd = src.indexOf(") : platform.installed ? (", bridgeIdx)
    const bridgeBlock = src.slice(bridgeIdx, bridgeEnd > bridgeIdx ? bridgeEnd : bridgeIdx + 3000)
    expect(bridgeBlock).toContain("bg-[var(--ai4j-surface-1)]")
    expect(bridgeBlock).not.toContain("bg-[var(--ai4j-warning-soft)]")
    expect(bridgeBlock).toContain('variant="default" data-testid="acp-drawer-rescan-btn"')
    expect(bridgeBlock).not.toContain('variant="primary" data-testid="acp-drawer-rescan-btn"')
  })
})
