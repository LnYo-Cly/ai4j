import { describe, expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { AppearanceSettingsPanel } from "../src/components/settings/AppearanceSettingsPanel"
import { Button } from "../src/components/ui/button"
import { Input } from "../src/components/ui/input"
import "../src/i18n"
import {
  BUILTIN_GUI_PRESETS,
  DEFAULT_APPEARANCE_SETTINGS,
  RESERVED_BUILTIN_THEME_IDS,
  buildGuiModeChangePatch,
  deriveThemeTokens,
  disambiguateCustomThemeId,
  exportThemeString,
  normalizeAppearanceSettings,
  parseThemeString,
  relativeLuminance,
  resolveGuiThemeSpec,
  resolveTuiEffectivePreset,
} from "../src/lib/themeEngine"
import { cn } from "../src/lib/utils"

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
    expect(light.skill).toBe("#654dc4")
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
    expect(buttonHtml).toContain("--radix-red-11")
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

  test("F-01: custom skin respects Light/Dark toggles, Color Mode changes, and system OS polarity flips", () => {
    const customDark = {
      id: "ocean-night",
      label: "Ocean Night",
      variant: "dark",
      surface: "#0d1b2a",
      ink: "#e0e1dd",
      accent: "#4ea8de",
      contrast: 55,
    }
    const baseDark = {
      ...DEFAULT_APPEARANCE_SETTINGS,
      gui: { ...DEFAULT_APPEARANCE_SETTINGS.gui, mode: "dark", preset: "ocean-night" },
      customThemes: [customDark],
    }

    // Matching polarity uses the active custom dark skin
    const matched = resolveGuiThemeSpec(baseDark, true)
    expect(matched.isCustom).toBe(true)
    expect(matched.resolvedMode).toBe("dark")
    expect(matched.spec.id).toBe("ocean-night")

    // Toggling gui.mode to light (without clearing preset) gracefully falls back to light ai4j-neutral
    const toggledLight = { ...baseDark, gui: { ...baseDark.gui, mode: "light" } }
    const resolvedLight = resolveGuiThemeSpec(toggledLight, true)
    expect(resolvedLight.isCustom).toBe(false)
    expect(resolvedLight.resolvedMode).toBe("light")
    expect(resolvedLight.spec.id).toBe("ai4j-neutral")
    expect(resolvedLight.spec.surface).toBe("#fafafa")

    // buildGuiModeChangePatch resets preset to ai4j-neutral when switching to opposite polarity
    expect(buildGuiModeChangePatch(baseDark, "light", true)).toEqual({
      mode: "light",
      preset: "ai4j-neutral",
    })
    expect(buildGuiModeChangePatch(baseDark, "dark", false)).toEqual({ mode: "dark" })
    expect(buildGuiModeChangePatch(baseDark, "system", false)).toEqual({
      mode: "system",
      preset: "ai4j-neutral",
    })

    // Under mode="system", OS flipping from dark to light falls back cleanly and restores on dark
    const systemWithDarkCustom = { ...baseDark, gui: { ...baseDark.gui, mode: "system" } }
    const osLight = resolveGuiThemeSpec(systemWithDarkCustom, false)
    expect(osLight.resolvedMode).toBe("light")
    expect(osLight.isCustom).toBe(false)
    expect(osLight.spec.id).toBe("ai4j-neutral")

    const osDark = resolveGuiThemeSpec(systemWithDarkCustom, true)
    expect(osDark.resolvedMode).toBe("dark")
    expect(osDark.isCustom).toBe(true)
    expect(osDark.spec.id).toBe("ocean-night")

    // Built-in swatches in AppearanceSettingsPanel follow resolved color mode, not stale custom variant
    const lightPanelHtml = renderToStaticMarkup(
      <AppearanceSettingsPanel
        settings={{
          revision: 2,
          values: {
            appearance: {
              gui: { mode: "light", preset: "ocean-night", density: "compact", contrast: 50, reduceMotion: false },
              tui: { preset: "opencode", followGui: false },
              customThemes: [customDark],
            },
          },
          sections: [],
        }}
        activeLocale="en"
        onUpdateSection={async () => {}}
      />,
    )
    expect(lightPanelHtml).toContain("background-color:#fafafa")
  })

  test("F-02: index.html inline boot script ignores stale boot.bg/boot.fg when OS polarity flips under system mode", () => {
    const indexHtml = fs.readFileSync(path.resolve(import.meta.dir, "../index.html"), "utf8")
    const match = indexHtml.match(/<script>([\s\S]*?)<\/script>/)
    expect(match).not.toBeNull()
    const bootScript = match[1]

    const runBootScript = ({ storage, prefersDark }) => {
      const classes = new Set()
      const cssProps = {}
      const style = {
        colorScheme: "",
        backgroundColor: "",
        color: "",
        setProperty(k, v) {
          cssProps[k] = v
        },
      }
      const root = {
        classList: {
          toggle(name, force) {
            if (force) classes.add(name)
            else classes.delete(name)
          },
          contains(name) {
            return classes.has(name)
          },
        },
        dataset: {},
        style,
      }
      const mockDoc = { documentElement: root }
      const mockStorage = {
        getItem(key) {
          return Object.prototype.hasOwnProperty.call(storage, key) ? storage[key] : null
        },
      }
      const mockWindow = {
        matchMedia() {
          return { matches: prefersDark }
        },
      }
      const fn = new Function("document", "window", "localStorage", bootScript)
      fn(mockDoc, mockWindow, mockStorage)
      return { root, classes, cssProps }
    }

    // System mode + stale light cache + OS now dark => must NOT paint stale #ffffff
    const flippedToDark = runBootScript({
      prefersDark: true,
      storage: {
        "ai4j-desktop-appearance-boot": JSON.stringify({
          mode: "system",
          resolvedMode: "light",
          preset: "ai4j-neutral",
          density: "compact",
          reduceMotion: false,
          bg: "#ffffff",
          fg: "#111113",
        }),
      },
    })
    expect(flippedToDark.root.dataset.mode).toBe("dark")
    expect(flippedToDark.classes.has("dark")).toBe(true)
    expect(flippedToDark.root.style.backgroundColor).toBe("#141415")
    expect(flippedToDark.root.style.color).toBe("#ededed")
    expect(flippedToDark.cssProps["--ai4j-surface-0"]).toBe("#141415")

    // System mode + stale dark cache + OS now light => must NOT paint stale #151412
    const flippedToLight = runBootScript({
      prefersDark: false,
      storage: {
        "ai4j-desktop-appearance-boot": JSON.stringify({
          mode: "system",
          resolvedMode: "dark",
          preset: "claude-warm",
          density: "comfortable",
          reduceMotion: true,
          bg: "#151412",
          fg: "#edeae4",
        }),
      },
    })
    expect(flippedToLight.root.dataset.mode).toBe("light")
    expect(flippedToLight.classes.has("dark")).toBe(false)
    expect(flippedToLight.root.style.backgroundColor).toBe("#fafafa")
    expect(flippedToLight.root.style.color).toBe("#171717")
    expect(flippedToLight.root.dataset.density).toBe("comfortable")

    // Matching polarity preserves custom skin surface color on cold start
    const matchingDark = runBootScript({
      prefersDark: true,
      storage: {
        "ai4j-desktop-appearance-boot": JSON.stringify({
          mode: "system",
          resolvedMode: "dark",
          preset: "claude-warm",
          bg: "#151412",
          fg: "#edeae4",
        }),
      },
    })
    expect(matchingDark.root.dataset.mode).toBe("dark")
    expect(matchingDark.root.style.backgroundColor).toBe("#151412")
    expect(matchingDark.root.style.color).toBe("#edeae4")
  })

  test("F-03 & F-04: wires density tokens into UI/CSS with distinct compact/comfortable values and keeps contrast slider enabled", () => {
    const defaultBtnHtml = renderToStaticMarkup(<Button>Run</Button>)
    const smBtnHtml = renderToStaticMarkup(<Button size="sm">Run</Button>)
    const inputHtml = renderToStaticMarkup(<Input placeholder="Search" />)
    const panelHtml = renderToStaticMarkup(
      <AppearanceSettingsPanel
        settings={{ revision: 1, values: {}, sections: [] }}
        activeLocale="en"
        onUpdateSection={async () => {}}
      />,
    )

    expect(defaultBtnHtml).toContain("h-[var(--ai4j-control-h)]")
    expect(smBtnHtml).toContain("h-[var(--ai4j-control-h-sm)]")
    expect(inputHtml).toContain("h-[var(--ai4j-control-h)]")
    expect(panelHtml).toContain("py-[var(--ai4j-row-py)]")
    expect(panelHtml).toContain("px-[var(--ai4j-panel-px)]")
    expect(panelHtml).toContain("space-y-[var(--ai4j-space-md)]")
    expect(panelHtml).toContain("text-[length:var(--ai4j-font-size-body)]")
    expect(panelHtml).toContain("text-[length:var(--ai4j-font-size-meta)]")
    expect(panelHtml).not.toContain("text-[var(--ai4j-font-size-")

    // F-04: range input must not carry disabled attribute
    const rangeTag = panelHtml.match(/<input[^>]*type="range"[^>]*>/)
    expect(rangeTag).not.toBeNull()
    expect(rangeTag[0]).not.toContain("disabled")

    // Distinct CSS variable values between compact (:root) and comfortable (:root[data-density="comfortable"])
    const tokensCss = fs.readFileSync(path.resolve(import.meta.dir, "../src/styles/tokens.css"), "utf8")
    const compactBlock = tokensCss.match(/:root,\s*:root\[data-mode="light"\]\s*\{([\s\S]*?)\n\}/)
    const comfortableBlock = tokensCss.match(/:root\[data-density="comfortable"\]\s*\{([\s\S]*?)\n\}/)
    expect(compactBlock).not.toBeNull()
    expect(comfortableBlock).not.toBeNull()

    const parseVars = (block) => {
      const out = {}
      for (const m of block.matchAll(/(--ai4j-[a-z-]+):\s*([^;]+);/g)) {
        out[m[1]] = m[2].trim()
      }
      return out
    }
    const compactVars = parseVars(compactBlock[1])
    const comfortableVars = parseVars(comfortableBlock[1])
    for (const key of [
      "--ai4j-control-h",
      "--ai4j-control-h-sm",
      "--ai4j-row-py",
      "--ai4j-panel-px",
      "--ai4j-space-sm",
      "--ai4j-space-md",
      "--ai4j-font-size-body",
      "--ai4j-font-size-meta",
    ]) {
      expect(compactVars[key]).toBeDefined()
      expect(comfortableVars[key]).toBeDefined()
      expect(comfortableVars[key]).not.toBe(compactVars[key])
    }
  })

  test("F-05: exporting and re-importing a built-in preset disambiguates its ID for GUI and TUI parity", () => {
    expect(RESERVED_BUILTIN_THEME_IDS.has("ai4j-neutral")).toBe(true)
    expect(RESERVED_BUILTIN_THEME_IDS.has("opencode")).toBe(true)
    expect(RESERVED_BUILTIN_THEME_IDS.has("midnight-rose")).toBe(true)
    expect(disambiguateCustomThemeId("ai4j-neutral")).toBe("ai4j-neutral-custom")
    expect(disambiguateCustomThemeId("my-custom")).toBe("my-custom")

    const builtinSpec = resolveGuiThemeSpec(
      { ...DEFAULT_APPEARANCE_SETTINGS, gui: { ...DEFAULT_APPEARANCE_SETTINGS.gui, mode: "dark", preset: "ai4j-neutral" } },
      true,
    ).spec
    const exportedAi4j = exportThemeString(builtinSpec, "ai4j-theme-v1")
    const reimportedAi4j = parseThemeString(exportedAi4j)
    expect(reimportedAi4j.ok).toBe(true)
    if (reimportedAi4j.ok) {
      expect(reimportedAi4j.spec.id).toBe("ai4j-neutral-custom")
      expect(RESERVED_BUILTIN_THEME_IDS.has(reimportedAi4j.spec.id)).toBe(false)

      const sharedSettings = {
        gui: { ...DEFAULT_APPEARANCE_SETTINGS.gui, mode: "dark", preset: reimportedAi4j.spec.id },
        tui: { preset: "opencode", followGui: true },
        customThemes: [reimportedAi4j.spec],
      }
      expect(resolveGuiThemeSpec(sharedSettings, true).spec.id).toBe("ai4j-neutral-custom")
      expect(resolveTuiEffectivePreset(sharedSettings, true)).toBe("ai4j-neutral-custom")
    }

    const exportedCodex = exportThemeString({ ...builtinSpec, id: "opencode" }, "codex-theme-v1")
    const reimportedCodex = parseThemeString(exportedCodex)
    expect(reimportedCodex.ok).toBe(true)
    if (reimportedCodex.ok) {
      expect(reimportedCodex.spec.id).toBe("opencode-custom")
    }
  })

  test("F-07: uses Tailwind v4 length-typed font-size vars everywhere and preserves both classes in cn()", () => {
    // tailwind-merge must classify length-typed font-size arbitrary utilities as font-size, not color
    const mergedBody = cn("text-[length:var(--ai4j-font-size-body)]", "text-zinc-500")
    expect(mergedBody.split(/\s+/)).toContain("text-[length:var(--ai4j-font-size-body)]")
    expect(mergedBody.split(/\s+/)).toContain("text-zinc-500")

    const mergedMeta = cn("text-[length:var(--ai4j-font-size-meta)]", "text-zinc-400")
    expect(mergedMeta.split(/\s+/)).toContain("text-[length:var(--ai4j-font-size-meta)]")
    expect(mergedMeta.split(/\s+/)).toContain("text-zinc-400")

    const srcRoot = path.resolve(import.meta.dir, "../src")
    const walk = (dir) =>
      fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
        const full = path.join(dir, entry.name)
        return entry.isDirectory() ? walk(full) : [full]
      })

    const untypedFontSizeMatches = []
    const suspiciousUntypedTextVars = []
    let typedBodyCount = 0
    let typedMetaCount = 0

    for (const file of walk(srcRoot)) {
      if (!/\.(tsx?|jsx?|css)$/.test(file)) continue
      const content = fs.readFileSync(file, "utf8")
      const rel = path.relative(srcRoot, file)
      for (const m of content.matchAll(/text-\[var\((--[^)]+)\)\]/g)) {
        const varName = m[1]
        if (varName.startsWith("--ai4j-font-size-")) {
          untypedFontSizeMatches.push(`${rel}:${m[0]}`)
        } else if (/(size|width|height|space|radius|gap|padding|margin)/i.test(varName)) {
          suspiciousUntypedTextVars.push(`${rel}:${m[0]}`)
        }
      }
      typedBodyCount += (content.match(/text-\[length:var\(--ai4j-font-size-body\)\]/g) || []).length
      typedMetaCount += (content.match(/text-\[length:var\(--ai4j-font-size-meta\)\]/g) || []).length
    }

    expect(untypedFontSizeMatches).toEqual([])
    expect(suspiciousUntypedTextVars).toEqual([])
    expect(typedBodyCount).toBeGreaterThan(0)
    expect(typedMetaCount).toBeGreaterThan(0)
  })
})
