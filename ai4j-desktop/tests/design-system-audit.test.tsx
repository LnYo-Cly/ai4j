import { describe, expect, test } from "bun:test"
import fs from "node:fs"
import path from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import i18n from "../src/i18n/index"
import { SettingsView } from "../src/components/SettingsView"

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

      // Allow regex character-class input splitter in harnessShared.ts only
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

  test("tokens.css & styles.css enforce Radix 12-step palette, 0.5px borders, 4-step typography, and 250ms ease-out motion", () => {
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

    expect(stylesCss).toContain(".border { border-width: var(--ai4j-hairline, 0.5px); }")
    expect(stylesCss).toContain(".border-b { border-bottom-width: var(--ai4j-hairline, 0.5px); }")
  })

  test("Settings renders as a popup modal dialog without displacing the active workbench view", () => {
    const appSrc = fs.readFileSync(path.join(SRC_ROOT, "App.tsx"), "utf8")
    const secondarySrc = fs.readFileSync(path.join(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")

    expect(appSrc).toContain("settingsModalOpen")
    expect(secondarySrc).toContain('data-testid="settings-modal"')
    expect(secondarySrc).toContain("<Dialog open={settingsModalVisible}")
    expect(secondarySrc).toContain("<SettingsView")
    expect(secondarySrc).toContain("modal")

    const modalHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SettingsView
          modal
          onClose={() => {}}
          client={{} as never}
          settings={{ revision: 1, values: {}, sections: [] } as never}
          providers={[]}
          models={[]}
          mcpServers={[]}
          plugins={[]}
          activeWorkspacePath="/repo/ai4j-sdk"
          workspaces={[]}
          activeLocale="zh-CN"
          onUpdateSection={async () => {}}
          onSaveProvider={async () => {}}
          onDeleteProvider={async () => {}}
          onTestProvider={async () => ({ ok: true })}
          onRefreshModels={async () => {}}
          onReloadPlugins={async () => {}}
          onSaveMcp={async () => {}}
          onDeleteMcp={async () => {}}
          onToggleMcp={async () => {}}
          onSwitchWorkspace={async () => {}}
          onOpenControlPlane={() => {}}
        />
      </I18nextProvider>,
    )
    expect(modalHtml).toContain('data-testid="settings-modal-close"')
  })

  test("Mobile Hub Fleet cards stack responsively and WebHosted return bar docks cleanly without overlapping headers", () => {
    const fleetSrc = fs.readFileSync(path.join(SRC_ROOT, "components/control-plane/CenterFleetTab.tsx"), "utf8")
    const gateSrc = fs.readFileSync(path.join(SRC_ROOT, "components/control-plane/AppEntryGate.tsx"), "utf8")

    expect(fleetSrc).toContain("flex-col gap-2.5 sm:flex-row")
    expect(gateSrc).toContain('data-testid="web-hub-return-console"')
    expect(gateSrc).toContain("h-9 shrink-0")
  })
})
