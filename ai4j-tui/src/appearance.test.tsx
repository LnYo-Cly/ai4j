import { testRender, useRenderer } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { App } from "./App.js"
import type { Ai4jBackendClient, BackendEvent, InitializeResult } from "./client/types.js"
import { BrandMark } from "./components/BrandMark.js"
import { MessageStream } from "./components/MessageStream.js"
import {
  deriveTuiThemeFromCustomSpec,
  extractAppearanceState,
  resolveTuiAppearance,
} from "./theme/appearanceState.js"
import { BUILTIN_THEMES, buildSyntaxStyle, getThemeByName } from "./theme/themes.js"

function createMockAppearanceClient(initialSettings: Record<string, unknown>) {
  const listeners: Array<(ev: BackendEvent) => void> = []
  const updates: Array<{ namespace: string; patch: Record<string, unknown> }> = []

  const mockSession = {
    sessionId: "s-app-1",
    workspace: "/tmp/appearance-test",
    workspaceName: "appearance-test",
    mode: "standard" as const,
    busy: false,
    configured: true,
    provider: "openai",
    protocol: "responses",
    model: "gpt-5",
    contextTokens: 1200,
    contextLimit: 128000,
    modifiedFiles: [],
    todos: [],
    stats: {
      turns: 0,
      steps: 0,
      totalTokens: 1200,
      tokensPerSec: 0,
      cacheHitPercent: 0,
      toolCalls: 0,
      errorCount: 0,
    },
    mcpServers: [],
    pendingApprovals: [],
  }

  const mockConfig = {
    configured: true,
    workspace: "/tmp/appearance-test",
    provider: "openai",
    protocol: "responses",
    model: "gpt-5",
    baseUrl: "https://api.openai.com/v1",
    apiKeyConfigured: true,
    apiKeyMasked: "sk-****1234",
    profiles: [],
    presets: [],
  }

  const client: Ai4jBackendClient = {
    transportLabel: "mock-http",
    async connect(): Promise<InitializeResult> {
      return {
        configured: true,
        workspace: "/tmp/appearance-test",
        workspaceName: "appearance-test",
        presets: [],
        config: mockConfig,
        session: mockSession,
      }
    },
    async disconnect() {},
    onEvent(cb) {
      listeners.push(cb)
      return () => {
        const idx = listeners.indexOf(cb)
        if (idx >= 0) listeners.splice(idx, 1)
      }
    },
    async saveProvider() {
      return { configured: true, config: mockConfig, session: mockSession }
    },
    async fetchModels() {
      return { url: "https://api.example.com/v1/models", count: 0, models: [], items: [] }
    },
    async searchFiles() {
      return []
    },
    async listSessions() {
      return []
    },
    async resumeSession() {
      return { session: mockSession, turns: [] }
    },
    async deleteSession() {},
    async compactSession() {
      return { beforeTokens: 0, afterTokens: 0, session: mockSession }
    },
    async sendPrompt() {
      return { accepted: true }
    },
    async abort() {
      return { aborted: true }
    },
    async setMode() {
      return mockSession
    },
    async approve() {},
    async clearSession() {
      return mockSession
    },
    async getSettings() {
      return initialSettings
    },
    async updateSettings(namespace, patch) {
      updates.push({ namespace, patch })
      return initialSettings
    },
  }

  return {
    client,
    updates,
    emit(ev: BackendEvent) {
      for (const l of listeners) l(ev)
    },
  }
}

describe("TUI Independent Appearance, Light Skins, Custom Derivation & Compact BrandMark", () => {
  test("includes light and neutral built-in themes with opencode kept as default index 0", () => {
    expect(BUILTIN_THEMES[0].name).toBe("opencode")
    expect(BUILTIN_THEMES[0].variant).toBe("dark")
    expect(getThemeByName("ai4j-neutral").variant).toBe("dark")
    expect(getThemeByName("ai4j-neutral-light").variant).toBe("light")
    expect(getThemeByName("ai4j-light").variant).toBe("light")
    expect(getThemeByName("ai4j-neutral-light").background).toBe("#ffffff")
  })

  test("derives a complete ResolvedTheme from shared appearance.customThemes", () => {
    const derived = deriveTuiThemeFromCustomSpec({
      id: "solar-sand",
      label: "Solar Sand",
      variant: "light",
      surface: "#fdf6e3",
      ink: "#073642",
      accent: "#268bd2",
      contrast: 60,
      semanticColors: {
        diffAdded: "#2aa198",
        diffRemoved: "#dc322f",
        skill: "#6c71c4",
      },
    })
    expect(derived.name).toBe("solar-sand")
    expect(derived.label).toBe("Solar Sand")
    expect(derived.variant).toBe("light")
    expect(derived.background).toBe("#fdf6e3")
    expect(derived.text).toBe("#073642")
    expect(derived.primary).toBe("#268bd2")
    expect(derived.accent).toBe("#6c71c4")
    expect(derived.diffAddedSign).toBe("#2aa198")
    expect(derived.diffRemovedSign).toBe("#dc322f")
  })

  test("preserves TUI independence when followGui=false and follows GUI when followGui=true", () => {
    const base = extractAppearanceState({
      values: {
        appearance: {
          gui: { mode: "light", preset: "claude-warm" },
          tui: { preset: "opencode", followGui: false },
          customThemes: [
            {
              id: "ocean-custom",
              label: "Ocean Custom",
              variant: "dark",
              surface: "#0d1b2a",
              ink: "#e0e1dd",
              accent: "#4ea8de",
              contrast: 55,
            },
          ],
        },
      },
    })
    // Changing GUI preset/mode must NOT alter TUI when followGui=false
    const resolvedIndependent = resolveTuiAppearance(base)
    expect(resolvedIndependent.activeTheme.name).toBe("opencode")
    expect(resolvedIndependent.themes.some((t) => t.name === "ocean-custom")).toBe(true)

    const afterGuiMutated = {
      ...base,
      gui: { mode: "dark" as const, preset: "tokyo-night" },
    }
    expect(resolveTuiAppearance(afterGuiMutated).activeTheme.name).toBe("opencode")

    // When followGui=true, TUI tracks GUI light/dark/custom skin
    const followLight = {
      ...base,
      gui: { mode: "light" as const, preset: "ai4j-neutral" },
      tui: { preset: "opencode", followGui: true },
    }
    expect(resolveTuiAppearance(followLight).activeTheme.name).toBe("ai4j-neutral-light")

    const followCustom = {
      ...base,
      gui: { mode: "dark" as const, preset: "ocean-custom" },
      tui: { preset: "opencode", followGui: true },
    }
    expect(resolveTuiAppearance(followCustom).activeTheme.name).toBe("ocean-custom")

    // Built-in ID collision in customThemes is disambiguated to *-custom so GUI & TUI stay aligned
    const withCollidingCustom = extractAppearanceState({
      values: {
        appearance: {
          gui: { mode: "dark", preset: "ai4j-neutral-custom" },
          tui: { preset: "ai4j-neutral-custom", followGui: false },
          customThemes: [
            {
              id: "ai4j-neutral",
              label: "AI4J Neutral Fork",
              variant: "dark",
              surface: "#12151f",
              ink: "#eef2ff",
              accent: "#38bdf8",
              contrast: 60,
            },
          ],
        },
      },
    })
    const resolvedColliding = resolveTuiAppearance(withCollidingCustom)
    expect(resolvedColliding.activeTheme.name).toBe("ai4j-neutral-custom")
    expect(resolvedColliding.activeTheme.background).toBe("#12151f")
    expect(resolvedColliding.themes.some((t) => t.name === "ai4j-neutral")).toBe(true)
  })

  test("hydrates persisted TUI theme on startup and writes back only appearance.tui on Ctrl+T", async () => {
    const mock = createMockAppearanceClient({
      revision: 4,
      values: {
        appearance: {
          gui: { mode: "light", preset: "claude-warm" },
          tui: { preset: "ai4j-light", followGui: false },
          customThemes: [],
        },
      },
    })
    const setup = await testRender(() => <App client={mock.client} />, { width: 110, height: 34 })
    await Bun.sleep(40)
    await setup.renderOnce()

    // Pressing Ctrl+T cycles to next theme and persists ONLY appearance.tui (never gui)
    setup.mockInput.pressKey("t", { ctrl: true })
    await Bun.sleep(20)
    await setup.renderOnce()

    expect(mock.updates.length).toBeGreaterThanOrEqual(1)
    const last = mock.updates[mock.updates.length - 1]
    expect(last.namespace).toBe("appearance")
    expect(last.patch.gui).toBeUndefined()
    expect((last.patch.tui as { preset: string; followGui: boolean }).followGui).toBe(false)
    expect((last.patch.tui as { preset: string }).preset).toBe("claude-warm")

    setup.renderer.destroy()
  })

  test("BrandMark collapses 10-row logo to 1 row in compact mode and folds in MessageStream when turns > 0", async () => {
    const fullSetup = await testRender(
      () => <BrandMark theme={getThemeByName("ai4j-light")} compact={false} />,
      { width: 48, height: 14 },
    )
    await fullSetup.renderOnce()
    const fullNonEmptyRows = fullSetup
      .captureCharFrame()
      .split("\n")
      .filter((line) => line.trim().length > 0)
    expect(fullNonEmptyRows.length).toBe(10)
    fullSetup.renderer.destroy()

    const compactSetup = await testRender(
      () => <BrandMark theme={getThemeByName("ai4j-light")} compact={true} />,
      { width: 48, height: 6 },
    )
    await compactSetup.renderOnce()
    const compactFrame = compactSetup.captureCharFrame()
    const compactNonEmptyRows = compactFrame.split("\n").filter((line) => line.trim().length > 0)
    expect(compactNonEmptyRows.length).toBe(1)
    expect(compactFrame).toContain("AI4J")
    compactSetup.renderer.destroy()

    // MessageStream renders full 10-row Braille BrandMark when turns.length === 0
    const lightTheme = getThemeByName("ai4j-light")
    const emptyStream = await testRender(
      () => {
        const renderer = useRenderer()
        return (
          <MessageStream
            theme={lightTheme}
            syntaxStyle={buildSyntaxStyle(lightTheme, renderer)}
            turns={[]}
            diffView="unified"
            toolsExpanded={false}
            workspaceName="appearance-test"
            providerSummary="openai/responses · gpt-5"
            configured={true}
          />
        )
      },
      { width: 100, height: 24 },
    )
    await emptyStream.renderOnce()
    const emptyFrame = emptyStream.captureCharFrame()
    expect(emptyFrame).toContain("⢀⣠⣶⣾⣿⣿⣿⣿⣿⣿⣷⣦⡀")
    emptyStream.renderer.destroy()

    // MessageStream collapses 10-row logo to 1-row compact BrandMark once turns.length > 0
    const activeStream = await testRender(
      () => {
        const renderer = useRenderer()
        return (
          <MessageStream
            theme={lightTheme}
            syntaxStyle={buildSyntaxStyle(lightTheme, renderer)}
            turns={[
              { id: "u-1", role: "user", timestamp: "12:00", text: "Hello AI4J" },
              { id: "a-1", role: "assistant", timestamp: "12:00", text: "Hi there!" },
            ]}
            diffView="unified"
            toolsExpanded={false}
            workspaceName="appearance-test"
            providerSummary="openai/responses · gpt-5"
            configured={true}
          />
        )
      },
      { width: 100, height: 24 },
    )
    await activeStream.renderOnce()
    const activeFrame = activeStream.captureCharFrame()
    expect(activeFrame).not.toContain("⢀⣠⣶⣾⣿⣿⣿⣿⣿⣿⣷⣦⡀")
    expect(activeFrame).toContain("◆ AI4J")
    expect(activeFrame).toContain("AI4J Studio Light")
    activeStream.renderer.destroy()
  })
})
