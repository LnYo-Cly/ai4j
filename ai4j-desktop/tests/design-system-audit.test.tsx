import { describe, expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { compile } from "tailwindcss"
import i18n from "../src/i18n/index"
import { SettingsView } from "../src/components/SettingsView"
import { AppearanceSettingsPanel } from "../src/components/settings/AppearanceSettingsPanel"
import {
  resolveSettingsSection,
  SETTINGS_COMPUTE_POOL_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_HOST_ID,
  SETTINGS_MODELS_ID,
  SETTINGS_NETWORK_ID,
  SETTINGS_SYSTEM_ID,
} from "../src/components/settings/SettingsSidebar"
import { SETTINGS_CARD_CLS, SETTINGS_DIVIDE_CARD_CLS, SettingsSectionHeader } from "../src/components/settings/settingsPrimitives"
import { contrastRatio } from "../src/lib/themeEngine"

const DESKTOP_ROOT = path.resolve(import.meta.dir, "..")
const REPO_ROOT = path.resolve(DESKTOP_ROOT, "..")
const SRC_ROOT = path.join(DESKTOP_ROOT, "src")

describe("Desktop UI Layout, Accessibility & Settings Modal Guardrails", () => {
  test("AGENTS.md retains the layout-first copy principle without overly rigid stylistic rules", () => {
    const agentsMd = fs.readFileSync(path.join(REPO_ROOT, "AGENTS.md"), "utf8")
    expect(agentsMd).toContain("Avoid unnecessary secondary labels and descriptions. Let the layout do the explaining.")
  })

  test("F-03: Solid 600/700 button fills paired with white text satisfy WCAG AA >= 4.5:1", () => {
    const tokensCss = fs.readFileSync(path.join(SRC_ROOT, "styles/tokens.css"), "utf8")
    const stylesCss = fs.readFileSync(path.join(SRC_ROOT, "styles.css"), "utf8")

    expect(stylesCss).toContain("--color-amber-200: var(--radix-amber-6);")
    expect(stylesCss).toContain("--color-amber-600: var(--radix-amber-solid);")
    expect(stylesCss).toContain("--color-blue-600: var(--radix-blue-solid);")
    expect(stylesCss).toContain("--color-rose-600: var(--radix-red-solid);")
    const solidMatches = [...tokensCss.matchAll(/--radix-(?:blue|green|amber|red|violet|cyan|teal)-solid(?:-hover)?:\s*(#[0-9a-fA-F]{6})/g)]
    expect(solidMatches.length).toBeGreaterThanOrEqual(7)
    for (const [, hex] of solidMatches) {
      expect(contrastRatio("#ffffff", hex), `white on ${hex}`).toBeGreaterThanOrEqual(4.5)
    }
  })

  test("F-04: Tailwind v4 compiled border utilities preserve border-0, border-2, border-x-0, border-t-0, border-0 border-t, and sm:border-b-0 cascade", async () => {
    const stylesPath = path.join(SRC_ROOT, "styles.css")
    const rawCss = fs.readFileSync(stylesPath, "utf8")
    const compiled = await compile(rawCss, {
      base: SRC_ROOT,
      loadStylesheet: async (id, base) => {
        const target = id === "tailwindcss"
          ? path.join(DESKTOP_ROOT, "node_modules/tailwindcss/index.css")
          : id === "katex/dist/katex.min.css"
            ? path.join(DESKTOP_ROOT, "node_modules/katex/dist/katex.min.css")
            : path.resolve(base, id)
        return { content: fs.readFileSync(target, "utf8"), base: path.dirname(target) }
      },
    })
    const out = compiled.build([
      "border", "border-0", "border-2", "border-x-0", "border-t-0", "border-t", "border-b", "border-b-2", "sm:border-b-0",
    ])

    const lastIdx = (needle: string) => out.lastIndexOf(needle)
    expect(lastIdx(".border {")).toBeGreaterThan(-1)
    expect(lastIdx(".border-0 {")).toBeGreaterThan(lastIdx(".border {"))
    expect(lastIdx(".border-2 {")).toBeGreaterThan(lastIdx(".border {"))
    expect(lastIdx(".border-x-0 {")).toBeGreaterThan(lastIdx(".border {"))
    expect(lastIdx(".border-t {")).toBeGreaterThan(lastIdx(".border-0 {"))
    expect(lastIdx(".border-t-0 {")).toBeGreaterThan(lastIdx(".border-t {"))
    expect(lastIdx(".border-b-2 {")).toBeGreaterThan(lastIdx(".border-b {"))
    expect(lastIdx(".sm\\:border-b-0 {")).toBeGreaterThan(lastIdx(".border-b {"))
  })

  test("F-02: Full-page Settings stage closes on non-settings navigation, blocks '?' & Escape abort, stays below WindowControls, and renders back-to-chat button", () => {
    const appSrc = fs.readFileSync(path.join(SRC_ROOT, "App.tsx"), "utf8")
    const chromeSrc = fs.readFileSync(path.join(SRC_ROOT, "hooks/useShellChrome.ts"), "utf8")
    const secondarySrc = fs.readFileSync(path.join(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    const sidebarSrc = fs.readFileSync(path.join(SRC_ROOT, "components/LeftSidebar.tsx"), "utf8")
    const tokensCss = fs.readFileSync(path.join(SRC_ROOT, "styles/tokens.css"), "utf8")

    expect(appSrc).toContain("settingsModalOpen")
    expect(appSrc).toContain("setSettingsModalOpen(false)")
    expect(appSrc).toContain("hasBlockingModalOpen: Boolean(settingsModalOpen ||")
    expect(appSrc).toContain("chrome.isSidePanelModal && !settingsModalOpen")
    expect(chromeSrc).toContain("if (cur.hasBlockingModalOpen) return")
    expect(sidebarSrc).toContain("settingsOpen || navPage === \"settings\"")
    expect(secondarySrc).toContain('data-testid="settings-stage"')
    expect(secondarySrc).toContain('role="region"')
    expect(secondarySrc).toContain("fixed inset-0 z-[var(--ai4j-z-settings-stage,60)]")
    expect(secondarySrc).not.toContain('data-testid="settings-modal"')
    expect(secondarySrc).not.toContain("<Dialog open={settingsModalVisible}")

    const zVal = (name: string) => Number(tokensCss.match(new RegExp(`${name}:\\s*(\\d+)`))?.[1] ?? NaN)
    expect(zVal("--ai4j-z-settings-stage")).toBeGreaterThan(zVal("--ai4j-z-drawer"))
    expect(zVal("--ai4j-z-settings-stage")).toBeLessThan(zVal("--ai4j-z-dialog-overlay"))
    expect(zVal("--ai4j-z-settings-stage")).toBeLessThan(zVal("--ai4j-z-window-controls"))

    const fullPageHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SettingsView
          onClose={() => {}}
          client={{} as never}
          connected
          settings={{ revision: 1, values: {}, sections: [] } as never}
          workspaceName="ai4j-sdk"
          activeSessionId="sess-1"
          onUpdateSection={async () => {}}
          onOpenControlPlane={() => {}}
        />
      </I18nextProvider>,
    )
    expect(fullPageHtml).toContain('data-testid="settings-back-btn"')
    expect(fullPageHtml).toContain("返回应用")
    expect(fullPageHtml).not.toContain('data-testid="settings-modal-close"')

    const embeddedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SettingsView
          embeddedInPane
          onClose={() => {}}
          client={{} as never}
          connected
          settings={{ revision: 1, values: {}, sections: [] } as never}
          workspaceName="ai4j-sdk"
          activeSessionId="sess-1"
          onUpdateSection={async () => {}}
          onOpenControlPlane={() => {}}
        />
      </I18nextProvider>,
    )
    expect(embeddedHtml).not.toContain('data-testid="settings-back-btn"')
  })

  test("F-01: Mobile Hub Fleet stacks responsively, return bar docks cleanly, and App root fills parent without 36px bottom clipping", () => {
    const appSrc = fs.readFileSync(path.join(SRC_ROOT, "App.tsx"), "utf8")
    const fleetSrc = fs.readFileSync(path.join(SRC_ROOT, "components/control-plane/CenterFleetTab.tsx"), "utf8")
    const gateSrc = fs.readFileSync(path.join(SRC_ROOT, "components/control-plane/AppEntryGate.tsx"), "utf8")

    expect(appSrc).toContain("relative flex h-full w-full overflow-hidden")
    expect(appSrc).not.toContain("relative flex h-[100dvh] w-screen overflow-hidden")
    expect(fleetSrc).toContain("flex-col gap-2.5 sm:flex-row")
    expect(gateSrc).toContain('data-testid="web-hub-return-console"')
    expect(gateSrc).toContain("h-9 shrink-0")
    expect(gateSrc).toContain('className="h-[100dvh] w-screen overflow-hidden bg-[var(--ai4j-surface-0)]"')
  })

  test("Craft pass: HarnessView eliminates double-sidebar with unified top nav, Settings uses full-page stage without 860x640 modal box, and border restraint favors surfaces and spacing over noisy lines", () => {
    const harnessSrc = fs.readFileSync(path.join(SRC_ROOT, "components/HarnessView.tsx"), "utf8")
    const secondarySrc = fs.readFileSync(path.join(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    const channelSrc = fs.readFileSync(path.join(SRC_ROOT, "components/workbench/AgentChannelTimeline.tsx"), "utf8")
    const segSrc = fs.readFileSync(path.join(SRC_ROOT, "components/ui/segmented-control.tsx"), "utf8")

    expect(harnessSrc).toContain('data-testid="harness-top-nav"')
    expect(harnessSrc).not.toContain("<aside")
    const primaryMatches = harnessSrc.match(/testId:\s*"harness-nav-[a-z]+"/g) ?? []
    expect(primaryMatches.length).toBe(5)
    expect(secondarySrc).toContain('data-testid="settings-stage"')
    expect(secondarySrc).not.toContain("h-[min(82dvh,640px)]")
    expect(secondarySrc).not.toContain("w-[min(92vw,860px)]")
    expect(channelSrc).toContain("space-y-1")
    expect(channelSrc).not.toContain("divide-y")
    expect(channelSrc).toContain("ai4j-scroll-fade-x")
    expect(segSrc).not.toContain("border border-[var(--ai4j-border-subtle)]")
  })

  test("Unslop polish: CJK zh-Hans & strict line-break, Graphite dark/light defaults, quiet monochrome chrome icons, zero AI sparkles/emoji slop, explicit transitions", () => {
    const indexHtml = fs.readFileSync(path.join(DESKTOP_ROOT, "index.html"), "utf8")
    const stylesCss = fs.readFileSync(path.join(SRC_ROOT, "styles.css"), "utf8")
    const tokensCss = fs.readFileSync(path.join(SRC_ROOT, "styles/tokens.css"), "utf8")
    const workBoardSrc = fs.readFileSync(path.join(SRC_ROOT, "components/control-plane/HarnessWorkBoardTab.tsx"), "utf8")
    const channelSrc = fs.readFileSync(path.join(SRC_ROOT, "components/workbench/AgentChannelTimeline.tsx"), "utf8")
    const settingsSrc = fs.readFileSync(path.join(SRC_ROOT, "components/SettingsView.tsx"), "utf8")
    const sidebarSrc = fs.readFileSync(path.join(SRC_ROOT, "components/LeftSidebar.tsx"), "utf8")

    expect(indexHtml).toContain('<html lang="zh-Hans">')
    expect(indexHtml).toContain('"#141415"')
    expect(indexHtml).toContain('"#fafafa"')
    expect(stylesCss).toContain(":lang(zh)")
    expect(stylesCss).toContain("line-break: strict;")
    expect(stylesCss).toContain("text-wrap: balance;")
    expect(tokensCss).toContain("cubic-bezier(0.22, 1, 0.36, 1)")
    expect(workBoardSrc).not.toContain("📌")
    expect(workBoardSrc).not.toContain("Sparkles")
    expect(workBoardSrc).not.toContain("transition-all")
    expect(channelSrc).not.toContain("({feed.length})")
    expect(channelSrc).not.toContain("transition-all")
    expect(settingsSrc).not.toContain('Smartphone className="h-3.5 w-3.5 text-[var(--radix-green-11)]"')
    expect(sidebarSrc).not.toContain("py-[6px]")
  })

  test("Unslop deep audit (Batch A/B/C): zero emoji pins or decorative Sparkles across Control Plane & Secondary Views, no raw API paths in Center labels, no pulsing splash logo", () => {
    const readSrc = (rel: string) => fs.readFileSync(path.join(SRC_ROOT, rel), "utf8")
    const noSparklesFiles = [
      "components/control-plane/HarnessOverviewTab.tsx",
      "components/control-plane/HarnessGovernanceTabs.tsx",
      "components/control-plane/HarnessRuntimeTabs.tsx",
      "components/control-plane/HarnessSystemTabs.tsx",
      "components/models/ProviderModelGrid.tsx",
      "components/StatsView.tsx",
      "components/PluginsView.tsx",
      "components/CommandPaletteModal.tsx",
      "components/TrajectoryView.tsx",
    ]
    for (const rel of noSparklesFiles) {
      expect(readSrc(rel), rel).not.toContain("Sparkles")
    }
    expect(readSrc("components/control-plane/HarnessOverviewTab.tsx")).not.toContain("📌")
    expect(readSrc("components/settings/ModelsAndRuntimesPanel.tsx")).not.toContain("Zap")
    expect(readSrc("i18n/locales/viewsCenter.ts")).not.toContain("/api/auth/methods")
    expect(readSrc("components/control-plane/CenterLedgerPane.tsx")).not.toContain("uppercase tracking-wider")
    expect(readSrc("components/control-plane/CenterLedgerPane.tsx")).not.toContain("#FAFAFB")
    expect(readSrc("components/control-plane/CenterAuthShell.tsx")).not.toContain("zinc-")
    expect(readSrc("App.tsx")).not.toContain('<BrandMark className="h-8 w-8 animate-pulse"')
    expect(readSrc("components/TrajectoryView.tsx")).not.toContain("italic ")
  })

  test("Codex-style flat Settings contract: hairline canvas, zero section subtitles, 1-level grouped rail, and backward-compatible section resolution", () => {
    const readSrc = (rel: string) => fs.readFileSync(path.join(SRC_ROOT, rel), "utf8")

    expect(SETTINGS_CARD_CLS).toBe("border-t border-[var(--ai4j-border-subtle)]")
    expect(SETTINGS_DIVIDE_CARD_CLS).toBe("divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]")
    expect(SETTINGS_CARD_CLS).not.toContain("rounded-2xl")
    expect(SETTINGS_CARD_CLS).not.toContain("bg-[var(--ai4j-surface-1)]")

    const headerHtml = renderToStaticMarkup(<SettingsSectionHeader title="General" subtitle="Hidden subtitle" />)
    expect(headerHtml).toContain("General")
    expect(headerHtml).not.toContain("Hidden subtitle")
    expect(headerHtml).not.toContain("<p")

    const settingsSrc = readSrc("components/SettingsView.tsx")
    expect(settingsSrc).not.toContain("generalSub")
    expect(settingsSrc).not.toContain("systemSub")
    expect(settingsSrc).not.toContain("locSec.description")
    expect(readSrc("components/settings/RagModelsSection.tsx")).not.toMatch(/<p[^>]*>\{t\("ragModels\.sectionSubtitle"\)\}<\/p>/)
    expect(readSrc("components/settings/AppearanceSkinBuilder.tsx")).not.toContain("appearance.builderDesc")
    expect(readSrc("components/center/CenterMeshCard.tsx")).not.toContain("mesh.subtitle")

    expect(resolveSettingsSection(SETTINGS_SYSTEM_ID)).toBe(SETTINGS_DOCTOR_ID)
    expect(resolveSettingsSection("host")).toBe(SETTINGS_HOST_ID)
    expect(resolveSettingsSection("network")).toBe(SETTINGS_NETWORK_ID)
    expect(resolveSettingsSection(SETTINGS_COMPUTE_POOL_ID)).toBe(SETTINGS_MODELS_ID)

    // Appearance presets and themes use flat hairline rows rather than 2-column card grids
    const appearanceHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AppearanceSettingsPanel
          settings={{ revision: 1, values: {}, sections: [] } as never}
          activeLocale="zh-CN"
          onUpdateSection={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(appearanceHtml).toContain('data-testid="appearance-preset-list"')
    expect(appearanceHtml).toContain(`data-testid="appearance-preset-list" class="${SETTINGS_DIVIDE_CARD_CLS}"`)
    expect(appearanceHtml).not.toContain("Aa 01")
    expect(appearanceHtml).not.toContain("border-dashed")
    const presetListStart = appearanceHtml.indexOf('data-testid="appearance-preset-list"')
    const presetListChunk = appearanceHtml.slice(presetListStart, presetListStart + 1200)
    expect(presetListChunk).not.toContain("grid-cols-2")

    const appearanceSrc = readSrc("components/settings/AppearanceSettingsPanel.tsx")
    const builderSrc = readSrc("components/settings/AppearanceSkinBuilder.tsx")
    expect(appearanceSrc).not.toContain("grid-cols-2")
    expect(appearanceSrc).not.toContain("EmptyDashedBox")
    expect(appearanceSrc).not.toContain("tileCls")
    expect(appearanceSrc).not.toContain("text-[12px]")
    expect(builderSrc).not.toContain("text-[12px]")
  })
})
