import { describe, expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { compile } from "tailwindcss"
import i18n from "../src/i18n/index"
import { SettingsView } from "../src/components/SettingsView"
import { contrastRatio } from "../src/lib/themeEngine"

const DESKTOP_ROOT = path.resolve(import.meta.dir, "..")
const REPO_ROOT = path.resolve(DESKTOP_ROOT, "..")
const SRC_ROOT = path.join(DESKTOP_ROOT, "src")

function listSourceFiles(dir: string, out: string[] = []): string[] {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) listSourceFiles(full, out)
    else if (/\.(ts|tsx)$/.test(entry.name)) out.push(full)
  }
  return out
}

describe("Desktop Radix Design System & Settings Modal Audit", () => {
  test("AGENTS.md enforces minimal-copy layout principle and 10 UI rules", () => {
    const agentsMd = fs.readFileSync(path.join(REPO_ROOT, "AGENTS.md"), "utf8")
    expect(agentsMd).toContain("Avoid unnecessary secondary labels and descriptions. Let the layout do the explaining.")
    expect(agentsMd).toContain("Radix UI Colors")
    expect(agentsMd).toContain("0.5px")
    expect(agentsMd).toContain("250ms ease-out")
    expect(agentsMd).toContain("12px")
  })

  test("Zero middot separators, zero sub-12px font classes, and zero colored left-edge card bars across src/", () => {
    const files = listSourceFiles(SRC_ROOT)
    const middotViolations: string[] = []
    const sub12Violations: string[] = []
    const leftBarViolations: string[] = []

    const sub12Re = /\btext-\[(?:[0-9]|1[01])(?:\.[0-9]+)?px\]/g
    const leftBarRe = /\bborder-l-[24]\b/g

    for (const file of files) {
      const rel = path.relative(SRC_ROOT, file).replace(/\\/g, "/")
      const src = fs.readFileSync(file, "utf8")

      if (rel !== "components/control-plane/harnessShared.ts" && src.includes("·")) {
        middotViolations.push(rel)
      }
      if (sub12Re.test(src)) {
        sub12Violations.push(rel)
      }
      if (leftBarRe.test(src)) {
        leftBarViolations.push(rel)
      }
    }

    expect(middotViolations).toEqual([])
    expect(sub12Violations).toEqual([])
    expect(leftBarViolations).toEqual([])
  })

  test("tokens.css & styles.css enforce Radix 12-step palette, WCAG-AA solid fills, 4-step typography, and 250ms ease-out motion", () => {
    const tokensCss = fs.readFileSync(path.join(SRC_ROOT, "styles/tokens.css"), "utf8")
    const stylesCss = fs.readFileSync(path.join(SRC_ROOT, "styles.css"), "utf8")

    for (const token of [
      "--radix-gray-1:",
      "--radix-gray-12:",
      "--radix-blue-9:",
      "--radix-blue-11:",
      "--radix-green-11:",
      "--radix-amber-11:",
      "--radix-red-11:",
      "--radix-violet-11:",
      "--ai4j-hairline: 0.5px",
      "--ai4j-text-xs: 12px",
      "--ai4j-text-sm: 14px",
      "--ai4j-text-md: 16px",
      "--ai4j-text-lg: 20px",
      "--ai4j-dur-base: 250ms",
      "--ai4j-ease-standard: ease-out",
      "--ai4j-shadow-sm: none",
    ]) {
      expect(tokensCss).toContain(token)
    }

    // F-03: All 600/700 solid fills paired with text-white satisfy WCAG AA >= 4.5:1 in both Light & Dark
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

  test("F-04: Tailwind v4 compiled 0.5px hairlines preserve border-0, border-2, border-x-0, border-t-0, border-0 border-t, and sm:border-b-0 cascade", async () => {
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

  test("F-02 & N-02: Settings modal closes on non-settings navigation, blocks '?' & Escape abort, and renders clean modal chrome", () => {
    const appSrc = fs.readFileSync(path.join(SRC_ROOT, "App.tsx"), "utf8")
    const chromeSrc = fs.readFileSync(path.join(SRC_ROOT, "hooks/useShellChrome.ts"), "utf8")
    const secondarySrc = fs.readFileSync(path.join(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    const sidebarSrc = fs.readFileSync(path.join(SRC_ROOT, "components/LeftSidebar.tsx"), "utf8")

    expect(appSrc).toContain("settingsModalOpen")
    expect(appSrc).toContain("setSettingsModalOpen(false)")
    expect(appSrc).toContain("hasBlockingModalOpen: Boolean(settingsModalOpen ||")
    expect(chromeSrc).toContain("if (cur.hasBlockingModalOpen) return")
    expect(sidebarSrc).toContain("settingsOpen || navPage === \"settings\"")
    expect(secondarySrc).toContain('data-testid="settings-modal"')
    expect(secondarySrc).toContain("<Dialog open={settingsModalVisible}")

    const modalHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SettingsView
          modal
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
    expect(modalHtml).toContain('data-testid="settings-modal-close"')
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
})
