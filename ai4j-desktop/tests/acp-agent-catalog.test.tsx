import { describe, expect, test } from "bun:test"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import i18n from "../src/i18n"
import { AcpAgentCatalogView } from "../src/components/agents/AcpAgentCatalogView"
import { ModelConfigPopover } from "../src/components/ModelConfigPopover"
import { SettingsView } from "../src/components/SettingsView"
import { SETTINGS_AGENTS_ID } from "../src/components/settings/settingsIds"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { buildAgentCatalog, getInstanceModels } from "../src/lib/acpCatalogModel"
import type { AcpPresetItem, RuntimeInstanceItem } from "../src/runtimeTypes"

const SAMPLE_PRESETS: AcpPresetItem[] = [
  { id: "ai4j-acp", name: "AI4J Agent", clientKind: "ai4j", icon: "ai4j", command: "java", args: [], builtin: true, installed: true, acpAvailable: true, detectionStatus: "ready", version: "2.8.2-SNAPSHOT" },
  { id: "codex-acp", name: "Codex CLI", clientKind: "codex", icon: "codex", command: "codex-acp", cliCommand: "codex", args: [], installed: true, acpAvailable: true, detectionStatus: "ready", version: "0.177.4" },
  { id: "claude-acp", name: "Claude Code", clientKind: "claude", icon: "claude", command: "claude-code-acp", cliCommand: "claude", args: [], installed: true, acpAvailable: true, detectionStatus: "ready", version: "2.1.337" },
  { id: "opencode-acp", name: "OpenCode", clientKind: "opencode", icon: "opencode", command: "opencode", args: ["acp"], installed: false, acpAvailable: false, detectionStatus: "missing" },
  { id: "pi-acp", name: "Pi", clientKind: "pi", icon: "pi", command: "pi", args: ["acp"], installed: false, acpAvailable: false, detectionStatus: "missing" },
]

const SAMPLE_RUNTIMES: RuntimeInstanceItem[] = [
  { id: "sdk-default", name: "AI4J SDK Built-in Runtime", runtimeType: "ai4j-sdk", builtin: true, health: "ready", enabled: true },
  { id: "rt-codex-1", name: "Codex Account 1", runtimeType: "acp", clientKind: "codex", icon: "codex", command: "codex-acp", args: [], model: "o3", models: ["o3"], isolationMode: "isolated", enabled: true, health: "ready", version: "0.177.4" },
  { id: "rt-codex-2", name: "Codex Account 2", runtimeType: "acp", clientKind: "codex", icon: "codex", command: "codex-acp", args: [], model: "gpt-5.3-codex", models: ["gpt-5.3-codex", "gpt-5.4"], isolationMode: "isolated", enabled: true, health: "ready", version: "0.177.4" },
  { id: "rt-custom-1", name: "My Local Agent", runtimeType: "acp", command: "my-acp-bin", args: ["serve"], enabled: false, health: "ready" },
  { id: "rt-a2a-1", name: "Remote Reviewer", runtimeType: "a2a", baseUrl: "http://127.0.0.1:9090", enabled: true, health: "ready" },
]

describe("ACP Agent Catalog model and UI", () => {
  test("groups built-in, installed/multi-instance, uninstalled, custom ACP, and remote A2A cleanly", () => {
    const res = buildAgentCatalog({
      presets: SAMPLE_PRESETS,
      detectedInstallations: [],
      runtimes: SAMPLE_RUNTIMES,
      activeRuntimeId: "rt-codex-2",
    })

    expect(res.available[0].id).toBe("ai4j-acp")
    expect(res.available[0].isActiveInChat).toBe(false)

    const codex = res.available.find((p) => p.id === "codex-acp")
    expect(codex).toBeDefined()
    expect(codex?.instances.length).toBe(2)
    expect(codex?.isActiveInChat).toBe(true)
    expect(codex?.activeChatInstanceId).toBe("rt-codex-2")
    expect(codex?.workerEnabledCount).toBe(2)

    const custom = res.available.find((p) => p.isCustom)
    expect(custom?.name).toBe("My Local Agent")
    expect(custom?.workerEnabledCount).toBe(0)

    expect(res.more.map((p) => p.id)).toEqual(["opencode-acp", "pi-acp"])
    expect(res.remoteA2a.map((r) => r.id)).toEqual(["rt-a2a-1"])
    expect(getInstanceModels(SAMPLE_RUNTIMES[2])).toEqual(["gpt-5.3-codex", "gpt-5.4"])
  })

  test("AcpAgentCatalogView renders grouped cards with zero header subtitle and shows active/multi-instance badges", () => {
    void i18n.changeLanguage("zh-CN")
    const fakeClient = {} as never
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <AcpAgentCatalogView
            client={fakeClient}
            presets={SAMPLE_PRESETS}
            runtimes={SAMPLE_RUNTIMES}
            activeRuntimeId="rt-codex-1"
            activeRuntimeModel="o3"
            activeBuiltinModel="claude-sonnet-4-5"
          />
        </TooltipProvider>
      </I18nextProvider>,
    )

    expect(html).toContain('data-testid="acp-agent-catalog"')
    expect(html).toContain('data-testid="agent-group-available"')
    expect(html).toContain('data-testid="agent-group-more"')
    expect(html).toContain('data-testid="agent-custom-row"')
    expect(html).toContain('data-testid="agent-in-use-codex-acp"')
    expect(html).toContain("2 个实例")
    expect(html).toContain("Pi")
    expect(html).not.toContain("本机 ·")
  })

  test("SettingsView exposes dedicated Agent rail item and mounts AcpAgentCatalogView", () => {
    void i18n.changeLanguage("zh-CN")
    const fakeClient = {} as never
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <SettingsView
            client={fakeClient}
            settings={null}
            initialSection={SETTINGS_AGENTS_ID}
            onUpdateSection={async () => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )

    expect(html).toContain(`data-testid="settings-nav-${SETTINGS_AGENTS_ID}"`)
    expect(html).toContain('data-testid="settings-agents-panel"')
    expect(html).toContain('data-testid="acp-agent-catalog"')
  })

  test("ModelConfigPopover displays external ACP chip and hides built-in effort pill when driven by ACP", () => {
    void i18n.changeLanguage("zh-CN")
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <ModelConfigPopover
            open={false}
            onToggle={() => {}}
            onClose={() => {}}
            model="not configured"
            protocol="chat"
            reasoningEffort="high"
            config={{ configured: false, provider: "openai", protocol: "chat", model: "", baseUrl: "", apiKeyConfigured: false, profiles: [] }}
            activeRuntimeId="rt-codex-2"
            activeRuntimeName="Codex Account 2"
            activeRuntimeType="acp"
            activeRuntimeIcon="codex"
            activeRuntimeModel="gpt-5.4"
            acpRuntimes={SAMPLE_RUNTIMES.filter((r) => r.runtimeType === "acp")}
            onSelectRuntime={async () => {}}
            onSetReasoning={() => {}}
            onSelectModel={async () => {}}
            onFetchModels={async () => ({ models: [] })}
            onOpenModelsPage={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )

    expect(html).toContain('data-runtime-type="acp"')
    expect(html).toContain('data-configured="true"')
    expect(html).toContain("Codex Account 2")
    expect(html).toContain('data-model-selector-runtime-model="true"')
    expect(html).toContain("gpt-5.4")
    expect(html).not.toContain('data-model-selector-effort="true"')
  })
})
