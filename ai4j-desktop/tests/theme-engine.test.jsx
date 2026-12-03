import { describe, expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { AppearanceSettingsPanel } from "../src/components/settings/AppearanceSettingsPanel"
import { Button } from "../src/components/ui/button"
import "../src/i18n"
import {
  BUILTIN_GUI_PRESETS,
  DEFAULT_APPEARANCE_SETTINGS,
  deriveThemeTokens,
  exportThemeString,
  normalizeAppearanceSettings,
  parseThemeString,
  relativeLuminance,
  resolveGuiThemeSpec,
  resolveTuiEffectivePreset,
} from "../src/lib/themeEngine"

describe("Parametric Theme Engine & Dual-Surface Isolation", () => {
  test("derives strictly monotonic 4-level elevation surfaces and auto-inverting alphas", () => {
    const darkLow = deriveThemeTokens({
      variant: "dark",
      surface: "#0c0c0e",
      ink: "#f4f4f5",
      accent: "#60a5fa",
      contrast: 20,
      semanticColors: { skill: "#a78bfa", diffAdded: "#4ade80", diffRemoved: "#fb7185" },
    })
    const darkHigh = deriveThemeTokens({
      variant: "dark",
      surface: "#0c0c0e",
      ink: "#f4f4f5",
      accent: "#60a5fa",
      contrast: 90,
      semanticColors: { skill: "#a78bfa", diffAdded: "#4ade80", diffRemoved: "#fb7185" },
    })
    // Monotonic dark elevation: L0 < L1 < L2 < L3
    expect(relativeLuminance(darkLow.surface0)).toBeLessThan(relativeLuminance(darkLow.surface1))
    expect(relativeLuminance(darkLow.surface1)).toBeLessThan(relativeLuminance(darkLow.surface2))
    expect(relativeLuminance(darkLow.surface2)).toBeLessThan(relativeLuminance(darkLow.surface3))
    // Higher contrast widens elevation separation
    expect(relativeLuminance(darkHigh.surface3)).toBeGreaterThan(relativeLuminance(darkLow.surface3))
    // Dark alpha uses white base; independent skill purple is preserved
    expect(darkHigh.alphaSubtle).toContain("rgba(255, 255, 255,")
    expect(darkHigh.skill).toBe("#a78bfa")
    expect(darkHigh.cssVars["--ai4j-skill"]).toBe("#a78bfa")

    const light = deriveThemeTokens({
      variant: "light",
      surface: "#ffffff",
      ink: "#111113",
      accent: "#2563eb",
      contrast: 50,
    })
    // Monotonic light elevation: L0 > L1 > L2 > L3
    expect(relativeLuminance(light.surface0)).toBeGreaterThan(relativeLuminance(light.surface1))
    expect(relativeLuminance(light.surface1)).toBeGreaterThan(relativeLuminance(light.surface2))
    expect(relativeLuminance(light.surface2)).toBeGreaterThan(relativeLuminance(light.surface3))
    // Light alpha auto-inverts to ink RGB
    expect(light.alphaSubtle).toContain("rgba(17, 17, 19,")
    expect(light.skill).toBe("#7c3aed")
  })

  test("round-trips ai4j-theme-v1 and codex-theme-v1 export/import strings", () => {
    const spec = {
      id: "midnight-blue",
      label: "Midnight Blue",
      variant: "dark",
      surface: "#0f141e",
      ink: "#e6edf7",
      accent: "#3b82f6",
      contrast: 64,
      semanticColors: {
        diffAdded: "#22c55e",
        diffRemoved: "#f43f5e",
        skill: "#a855f7",
      },
      fonts: { ui: "Inter", code: "JetBrains Mono" },
    }

    const ai4jStr = exportThemeString(spec, "ai4j-theme-v1")
    expect(ai4jStr.startsWith("ai4j-theme-v1:")).toBe(true)
    const parsedAi4j = parseThemeString(ai4jStr)
    expect(parsedAi4j.ok).toBe(true)
    if (parsedAi4j.ok) {
      expect(parsedAi4j.format).toBe("ai4j-theme-v1")
      expect(parsedAi4j.spec.id).toBe("midnight-blue")
      expect(parsedAi4j.spec.surface).toBe("#0f141e")
      expect(parsedAi4j.spec.contrast).toBe(64)
      expect(parsedAi4j.spec.semanticColors?.skill).toBe("#a855f7")
    }

    const codexStr = exportThemeString(spec, "codex-theme-v1")
    expect(codexStr.startsWith("codex-theme-v1:")).toBe(true)
    const parsedCodex = parseThemeString(codexStr)
    expect(parsedCodex.ok).toBe(true)
    if (parsedCodex.ok) {
      expect(parsedCodex.format).toBe("codex-theme-v1")
      expect(parsedCodex.spec.id).toBe("midnight-blue")
      expect(parsedCodex.spec.accent).toBe("#3b82f6")
      expect(parsedCodex.spec.semanticColors?.diffRemoved).toBe("#f43f5e")
    }
  })

  test("safely rejects malformed ai4j-theme-v1 and codex-theme-v1 strings without mutating state", () => {
    const baseline = structuredClone(DEFAULT_APPEARANCE_SETTINGS)
    const malformedInputs = [
      "",
      "unknown-prefix:{}",
      "codex-theme-v1:{not-json",
      "ai4j-theme-v1:[]",
      'codex-theme-v1:{"theme":{"surface":"red","ink":"#ffffff","accent":"#2563eb"}}',
      'ai4j-theme-v1:{"variant":"sepia","theme":{"surface":"#0c0c0e","ink":"#ffffff","accent":"#2563eb"}}',
      'codex-theme-v1:{"theme":{"surface":"#0c0c0e","ink":"#ffffff","accent":"#2563eb","contrast":999}}',
      'ai4j-theme-v1:{"theme":{"surface":"#0c0c0e","ink":"#ffffff","accent":"#2563eb","semanticColors":{"skill":"purple"}}}',
    ]

    for (const bad of malformedInputs) {
      const res = parseThemeString(bad)
      expect(res.ok).toBe(false)
      if (!res.ok) {
        expect(res.error.length).toBeGreaterThan(5)
      }
    }
    expect(baseline).toEqual(DEFAULT_APPEARANCE_SETTINGS)
  })

  test("maps legacy general.theme=dark cleanly and enforces GUI/TUI independence when followGui=false", () => {
    const legacy = normalizeAppearanceSettings({
      general: { theme: "dark" },
    })
    expect(legacy.gui.mode).toBe("dark")
    expect(legacy.gui.preset).toBe("ai4j-neutral")
    expect(legacy.gui.density).toBe("compact")
    expect(legacy.tui.preset).toBe("opencode")
    expect(legacy.tui.followGui).toBe(false)

    // Changing GUI mode & preset must NOT alter TUI effective preset when followGui=false
    const afterGuiChange = {
      ...legacy,
      gui: { ...legacy.gui, mode: "light", preset: "claude-warm" },
    }
    expect(resolveTuiEffectivePreset(afterGuiChange, false)).toBe("opencode")

    // Changing TUI preset must NOT alter GUI config
    const afterTuiChange = {
      ...afterGuiChange,
      tui: { preset: "ai4j-light", followGui: false },
    }
    expect(afterTuiChange.gui.preset).toBe("claude-warm")
    expect(afterTuiChange.gui.mode).toBe("light")
    expect(resolveTuiEffectivePreset(afterTuiChange, false)).toBe("ai4j-light")

    // Enabling followGui=true maps TUI to GUI preset/mode
    const followEnabled = {
      ...afterTuiChange,
      gui: { ...afterTuiChange.gui, mode: "system", preset: "ai4j-neutral" },
      tui: { preset: "opencode", followGui: true },
    }
    expect(resolveTuiEffectivePreset(followEnabled, false)).toBe("ai4j-neutral-light")
    expect(resolveTuiEffectivePreset(followEnabled, true)).toBe("ai4j-neutral")
    expect(resolveGuiThemeSpec(followEnabled, true).resolvedMode).toBe("dark")
    expect(resolveGuiThemeSpec(followEnabled, false).resolvedMode).toBe("light")
  })

  test("exposes 5 built-in GUI skins, unified rose destructive button, and anti-flash index.html", () => {
    expect(BUILTIN_GUI_PRESETS.map((p) => p.id)).toEqual([
      "ai4j-neutral",
      "claude-warm",
      "opencode",
      "catppuccin",
      "tokyo-night",
    ])

    const buttonHtml = renderToStaticMarkup(<Button variant="destructive">Delete</Button>)
    expect(buttonHtml).toContain("text-rose-600")
    expect(buttonHtml).not.toContain("text-red-600")

    const panelHtml = renderToStaticMarkup(
      <AppearanceSettingsPanel
        settings={{ revision: 1, values: {}, sections: [] }}
        activeLocale="zh-CN"
        onUpdateSection={async () => {}}
      />,
    )
    expect(panelHtml).toContain("AI4J Neutral")
    expect(panelHtml).toContain("Claude Warm")
    expect(panelHtml).toContain("Tokyo Night")

    const indexHtml = fs.readFileSync(path.resolve(import.meta.dir, "../index.html"), "utf8")
    expect(indexHtml).toContain("ai4j-desktop-appearance-boot")
    expect(indexHtml).toContain("prefers-color-scheme: dark")
    expect(indexHtml).not.toContain("dark:bg-[#0D1017]")
  })
})
