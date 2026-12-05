import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import type { HarnessOverviewPayload } from "./client/types.js"
import { formatTuiShortVersion, getAgentCliGlyph, resolveTuiAgentCliKind } from "./components/AgentCliGlyph.js"
import { HarnessModal } from "./components/HarnessModal.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

const THEME = BUILTIN_THEMES[0]

describe("Harness Runtimes ACP CLI detection, versions, and agent glyphs", () => {
  test("resolves distinct icons and brand colors per agent CLI and formats versions cleanly", () => {
    expect(resolveTuiAgentCliKind({ command: "codex-acp" })).toBe("codex")
    expect(resolveTuiAgentCliKind({ clientKind: "claude" })).toBe("claude")
    expect(resolveTuiAgentCliKind({ runtimeType: "ha:agy" })).toBe("agy")
    expect(resolveTuiAgentCliKind({ command: "dsh" })).toBe("deepseek")
    expect(resolveTuiAgentCliKind({ id: "sdk-default", runtimeType: "ai4j-sdk" })).toBe("ai4j")

    const codex = getAgentCliGlyph({ clientKind: "codex" }, THEME)
    const claude = getAgentCliGlyph({ clientKind: "claude" }, THEME)
    const gemini = getAgentCliGlyph({ clientKind: "gemini" }, THEME)
    const opencode = getAgentCliGlyph({ clientKind: "opencode" }, THEME)
    const deepseek = getAgentCliGlyph({ clientKind: "deepseek-harness" }, THEME)

    expect(codex.glyph).toBe("❂")
    expect(claude.glyph).toBe("✳")
    expect(gemini.glyph).toBe("✦")
    expect(opencode.glyph).toBe("▣")
    expect(deepseek.glyph).toBe("◆")
    expect(getAgentCliGlyph({ clientKind: "codex" }, THEME, true).color).toBe(THEME.textDim)

    expect(formatTuiShortVersion("codex-cli 0.164.0")).toBe("0.164.0")
    expect(formatTuiShortVersion("2.1.296 (Claude Code)")).toBe("2.1.296")
    expect(formatTuiShortVersion("0.2.2-rc.3")).toBe("0.2.2-rc.3")
    expect(formatTuiShortVersion("installed")).toBeNull()
  })

  test("HarnessModal Runtimes tab renders agent glyphs, existence status, local versions, and triggers re-detect on 'd'", async () => {
    const overview: HarnessOverviewPayload = {
      stats: {
        totalTasks: 0,
        activeTasks: 0,
        inReviewTasks: 0,
        doneTasks: 0,
        awaitingRuling: 0,
        openEscalations: 0,
        facts: 0,
        decisions: 0,
        evidence: 0,
        fleetNodes: 0,
        remoteConnections: 0,
        blueprints: 0,
        squadRuns: 0,
        stateVersion: 1,
        writerEpoch: 1,
      },
      acpPresets: [
        {
          id: "ai4j-acp",
          name: "AI4J Agent",
          clientKind: "ai4j",
          icon: "ai4j",
          command: "java",
          args: ["-jar", "ai4j-cli.jar", "acp"],
          builtin: true,
          installed: true,
          acpAvailable: true,
          detectionStatus: "ready",
          version: "2.8.2-SNAPSHOT",
        },
        {
          id: "codex-acp",
          name: "Codex CLI",
          clientKind: "codex",
          icon: "codex",
          command: "codex-acp",
          cliCommand: "codex",
          detectedCommand: "codex",
          installed: true,
          cliInstalled: true,
          acpAvailable: false,
          detectionStatus: "cli-only",
          version: "0.164.0",
        },
        {
          id: "opencode-acp",
          name: "OpenCode",
          clientKind: "opencode",
          icon: "opencode",
          command: "opencode",
          args: ["acp"],
          installed: true,
          acpAvailable: true,
          detectionStatus: "ready",
          version: "1.19.0",
        },
        {
          id: "gemini-acp",
          name: "Gemini CLI",
          clientKind: "gemini",
          icon: "gemini",
          command: "gemini",
          args: ["--experimental-acp"],
          installed: false,
          acpAvailable: false,
          detectionStatus: "missing",
        },
      ],
      runtimes: [
        {
          id: "sdk-default",
          name: "AI4J SDK Built-in Runtime",
          runtimeType: "ai4j-sdk",
          clientKind: "ai4j",
          icon: "ai4j",
          version: "2.8.2-SNAPSHOT",
          health: "ready",
          probeMessage: "Built-in ai4j-sdk runtime ready",
        },
        {
          id: "rt-codex",
          name: "Codex CLI",
          runtimeType: "acp",
          clientKind: "codex",
          icon: "codex",
          command: "codex-acp",
          version: "0.164.0",
          health: "ready",
          probeMessage: "Executable found: codex v0.164.0",
        },
      ],
    }

    let detectCount = 0
    const setup = await testRender(
      () => (
        <HarnessModal
          open={true}
          theme={THEME}
          overview={overview}
          onDetectRuntimes={async () => {
            detectCount += 1
          }}
          onClose={() => {}}
        />
      ),
      { width: 126, height: 36 },
    )
    await setup.renderOnce()

    // Switch to tab 5: Runtimes
    setup.mockInput.pressKey("5")
    await setup.renderOnce()
    const frame = setup.captureCharFrame()

    expect(frame).toContain("Local ACP Agent CLIs (3/4 detected")
    expect(frame).toContain("❂ Codex CLI")
    expect(frame).toContain("[CLI   ]")
    expect(frame).toContain("v0.164.0")
    expect(frame).toContain("▣ OpenCode")
    expect(frame).toContain("[READY ]")
    expect(frame).toContain("v1.19.0")
    expect(frame).toContain("✦ Gemini CLI")
    expect(frame).toContain("[ABSENT]")
    expect(frame).toContain("◈ AI4J SDK Built-in Runtime")

    // Trigger re-detect with 'd'
    setup.mockInput.pressKey("d")
    await setup.renderOnce()
    expect(detectCount).toBe(1)

    setup.renderer.destroy()
  })
})
