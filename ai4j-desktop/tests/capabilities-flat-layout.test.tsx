import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import i18n from "../src/i18n/index"
import { PluginsView } from "../src/components/PluginsView"
import { FLAT_LIST_CLS, ROW_ICON_CLS } from "../src/components/modals/modalFormPrimitives"
import { PluginsMarketplaceTab, PluginsRegistriesTab } from "../src/components/plugins/PluginsMarketTabs"

const DESKTOP_ROOT = resolve(import.meta.dir, "..")
const SRC_ROOT = resolve(DESKTOP_ROOT, "src")

function renderCapabilities(overrides: Partial<React.ComponentProps<typeof PluginsView>> = {}) {
  return renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <PluginsView
        plugins={[
          {
            id: "ask-user",
            name: "Ask User",
            version: "1.2.0",
            description: "Interactive clarification prompt tool",
            enabled: true,
            status: "active",
          },
        ]}
        marketplace={[
          {
            id: "git-helper",
            name: "Git Helper",
            version: "0.9.0",
            description: "Diff and commit assistance",
            installed: false,
          },
        ]}
        skills={[{ name: "review-diff", description: "Audit staged changes", source: "workspace" } as never]}
        mcpGateway={{
          toolMode: "gateway",
          enabledCount: 1,
          connectedCount: 1,
          reuseHits: 2,
          servers: [
            {
              name: "do-anything",
              transport: "stdio",
              command: "da",
              args: ["mcp"],
              enabled: true,
              connected: true,
              toolCount: 6,
            } as never,
          ],
        } as never}
        harnessOverview={{
          scopeKey: "ai4j-sdk",
          schedules: [
            {
              scheduleId: "sch-1",
              name: "Nightly Regression",
              mode: "DETECT",
              cronExpression: "0 2 * * *",
              lastRunSummary: "All 42 checks passed",
              enabled: true,
            },
          ],
          ambient: { enabled: true, quietNow: false },
          agentBlueprints: [
            {
              name: "reviewer",
              version: "1.0.0",
              description: "Independent code reviewer",
              capabilities: ["runtime:ai4j-sdk"],
            },
          ],
          squadRuns: [],
        } as never}
        pluginsDir="~/.ai4j/plugins"
        onToggle={async () => {}}
        onInstall={async () => {}}
        onUpdate={async () => {}}
        onRemove={async () => {}}
        onReload={async () => {}}
        onEnterCreatorMode={() => {}}
        {...overrides}
      />
    </I18nextProvider>,
  )
}

describe("Capabilities / Plugins Codex-Style Flat Layout", () => {
  test("renders strict 2-row header with quiet flat primary tabs, inline sub-filters, and same-row compact search", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const html = renderCapabilities()

      // Row 1: quiet flat primary tabs + action bar separated by border-b border-subtle
      expect(html).toContain('data-testid="capabilities-header-row"')
      expect(html).toContain("border-b border-[var(--ai4j-border-subtle)] pb-3")
      expect(html).toContain('role="tablist"')
      expect(html).toContain('data-testid="capabilities-tab-plugins"')
      expect(html).toContain('data-testid="capabilities-tab-mcp"')
      expect(html).toContain('data-testid="capabilities-tab-automation"')
      expect(html).toContain('data-testid="capabilities-tab-identities"')
      expect(html).toContain('data-testid="capabilities-creator-mode-btn"')

      // Row 2: inline flat sub-filter tabs + compact search input on the SAME row
      expect(html).toContain('data-testid="capabilities-filter-row"')
      expect(html).toContain('data-testid="plugins-subtab-installed"')
      expect(html).toContain('data-testid="plugins-subtab-skills"')
      expect(html).toContain('data-testid="plugins-subtab-market"')
      expect(html).toContain('data-testid="plugins-subtab-registries"')
      expect(html).toContain("sm:ml-auto sm:w-64")
      expect(html).toContain("h-8 w-full rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]")

      // Flat hairline installed list with subtle icon square and zero heavy boxed card
      expect(html).toContain(FLAT_LIST_CLS)
      expect(html).toContain(ROW_ICON_CLS)
      expect(html).toContain("Ask User")
      expect(html).not.toContain("bg-[var(--ai4j-surface-2)] p-1")
      expect(html).not.toContain("rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]")
      // No redundant plugins directory path footer
      expect(html).not.toContain("~/.ai4j/plugins")
      expect(html).not.toContain("Directory:")

      const customDirHtml = renderCapabilities({ pluginsDir: "/workspace/.ai4j/plugins" })
      expect(customDirHtml).not.toContain("/workspace/.ai4j/plugins")
      expect(customDirHtml).not.toContain("Directory:")

      await i18n.changeLanguage("zh-CN")
      const zhHtml = renderCapabilities({ pluginsDir: "/workspace/.ai4j/plugins" })
      expect(zhHtml).not.toContain("/workspace/.ai4j/plugins")
      expect(zhHtml).not.toContain("目录：")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("renders flat hairline rows across MCP, Automation, Identities, Marketplace, and Registries tabs", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const mcpHtml = renderCapabilities({ initialTab: "mcp" })
      expect(mcpHtml).toContain('data-testid="capabilities-filter-row"')
      expect(mcpHtml).toContain("do-anything")
      expect(mcpHtml).toContain(FLAT_LIST_CLS)
      expect(mcpHtml).toContain(ROW_ICON_CLS)

      const autoHtml = renderCapabilities({ initialTab: "automation" })
      expect(autoHtml).toContain('data-testid="capabilities-automation-panel"')
      expect(autoHtml).toContain("Nightly Regression")
      expect(autoHtml).toContain(FLAT_LIST_CLS)
      expect(autoHtml).toContain(ROW_ICON_CLS)
      // Automation tab uses flat hairline chrome for NL planner and escalation/digest panel (zero stacked elevated cards)
      expect(autoHtml).toContain('data-testid="schedule-nl-planner"')
      expect(autoHtml).toContain('data-testid="cross-channel-escalation-panel"')
      expect(autoHtml).not.toContain("rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4")

      // Empty automation tab renders quiet single-line empty row without boxed EmptyStateCard or redundant patrol subtitle
      const emptyAutoHtml = renderCapabilities({
        initialTab: "automation",
        harnessOverview: {
          scopeKey: "ai4j-sdk",
          schedules: [],
          ambient: { enabled: false, quietNow: true, quietHours: { enabled: true, startHour: 23, endHour: 8 } },
          agentBlueprints: [],
          squadRuns: [],
        } as never,
      })
      expect(emptyAutoHtml).toContain('data-testid="capabilities-empty-schedules"')
      expect(emptyAutoHtml).not.toContain("py-10 text-center")
      expect(emptyAutoHtml).not.toContain("bg-[var(--ai4j-surface-elevated)] p-4")

      const idHtml = renderCapabilities({ initialTab: "identities" })
      expect(idHtml).toContain('data-testid="capabilities-identities-panel"')
      expect(idHtml).toContain("reviewer")
      expect(idHtml).toContain(FLAT_LIST_CLS)
      expect(idHtml).toContain(ROW_ICON_CLS)

      const marketHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <PluginsMarketplaceTab
            filteredMarketplace={[
              { id: "git-helper", name: "Git Helper", version: "0.9.0", description: "Git tools", installed: false },
            ]}
            normalizedQuery=""
            searchQuery=""
            busyKey={null}
            onClearSearch={() => {}}
            onInstall={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(marketHtml).toContain(FLAT_LIST_CLS)
      expect(marketHtml).toContain(ROW_ICON_CLS)
      expect(marketHtml).toContain("Git Helper")
      expect(marketHtml).not.toContain("rounded-2xl")

      const registriesHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <PluginsRegistriesTab
            registrySources={[{ id: "team", name: "Team Feed", url: "https://example.com/registry.json", pluginCount: 1 }]}
            filteredRegistryCatalog={[
              { id: "remote-1", name: "Remote Tool", version: "2.0.0", description: "Team helper", registryId: "team", registryName: "Team Feed" },
            ]}
            installedPluginIds={new Set()}
            normalizedQuery=""
            searchQuery=""
            busyKey={null}
            registryBusy={null}
            registryError={null}
            onClearSearch={() => {}}
            onInstall={async () => {}}
            onRegistryAction={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(registriesHtml).toContain(FLAT_LIST_CLS)
      expect(registriesHtml).toContain("Team Feed")
      expect(registriesHtml).toContain("Remote Tool")
      expect(registriesHtml).not.toContain("rounded-2xl")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("de-boxification and code-health hygiene hold across PluginsView and plugins/* sources", () => {
    const files = [
      "components/PluginsView.tsx",
      "components/plugins/PluginsInstalledTab.tsx",
      "components/plugins/PluginsMarketTabs.tsx",
      "components/plugins/PluginsMcpTab.tsx",
    ]
    for (const rel of files) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      const lineCount = src.split(/\r?\n/).length
      expect(lineCount, `${rel} <= 600 lines`).toBeLessThanOrEqual(600)
      expect(src, `${rel} must not use LIST_CARD_CLS`).not.toContain("LIST_CARD_CLS")
      expect(src, `${rel} must not use boxed rounded-2xl card chrome`).not.toContain("rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]")
      expect(src, `${rel} must not contain Sparkles`).not.toContain("Sparkles")
      expect(src, `${rel} must not contain transition-all`).not.toContain("transition-all")
      expect(src, `${rel} must not add literal text-[12px]`).not.toContain("text-[12px]")
    }
    expect(readFileSync(resolve(SRC_ROOT, "components/plugins/PluginsInstalledTab.tsx"), "utf8")).not.toContain("dirLabel")
    expect(readFileSync(resolve(SRC_ROOT, "i18n/locales/viewsPluginsStats.ts"), "utf8")).not.toContain("installed.dirLabel")
  })
})
