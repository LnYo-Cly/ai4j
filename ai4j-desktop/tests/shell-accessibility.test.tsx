import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { CommandPaletteModal } from "../src/components/CommandPaletteModal"
import { KnowledgeDocCanvas } from "../src/components/knowledge/KnowledgeDocCanvas"
import { KnowledgeZeroFrictionWelcome } from "../src/components/knowledge/KnowledgeZeroFrictionWelcome"
import { LeftSidebar, type LeftSidebarProps } from "../src/components/LeftSidebar"
import { PluginsView } from "../src/components/PluginsView"
import { TooltipProvider } from "../src/components/ui/tooltip"
import i18n from "../src/i18n"
import { en } from "../src/i18n/locales/en"
import { zhCN } from "../src/i18n/locales/zh-CN"
import { formatPlatformShortcut, formatSearchShortcut, scorePaletteSearchEntry } from "../src/lib/commandPaletteSearch"
import { contrastRatio } from "../src/lib/themeEngine"

const SRC_ROOT = resolve(import.meta.dir, "../src")

function collectKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const out: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      out.push(...collectKeys(v as Record<string, unknown>, next))
    } else {
      out.push(next)
    }
  }
  return out.sort()
}

function makeSidebarProps(overrides: Partial<LeftSidebarProps> = {}): LeftSidebarProps {
  return {
    open: true,
    onToggleOpen: () => {},
    brandSlot: <span>AI4J Studio</span>,
    brandMarkOnly: <span>A</span>,
    navPage: "workbench",
    workbenchTab: "chat",
    onSelectNav: () => {},
    onOpenCommandPalette: () => {},
    pluginMainPanels: [],
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    workspaces: [{ workspace: "/ws/ai4j-sdk", workspaceName: "ai4j-sdk", mode: "standard", busy: false, configured: true, provider: "openai", protocol: "chat", model: "gpt-4.1", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] }],
    sessions: [{ sessionId: "s1", summary: "Verify W04", updatedAt: Date.now() }],
    activeSessionId: "s1",
    activeSessionBusy: false,
    activePendingApprovalCount: 0,
    activePendingQuestionCount: 0,
    connected: true,
    onNewSession: () => {},
    onRefresh: () => {},
    onSwitchWorkspace: () => {},
    onOpenCreateWorkspace: () => {},
    onRemoveWorkspace: async () => {},
    onResumeSession: () => {},
    onRenameSession: async () => {},
    onPinSession: async () => {},
    onArchiveSession: async () => {},
    onAutoTitleSession: async () => {},
    onDeleteSession: async () => {},
    onCopySessionId: () => {},
    ...overrides,
  }
}

describe("W04: D09 Command Palette Synonyms, D10 Contrast & A11y, D11 Empty States & i18n Parity", () => {
  test("D09: cross-platform Win (Ctrl K) / macOS (⌘ K) shortcuts and synonym resolution", () => {
    expect(formatSearchShortcut(false)).toBe("Ctrl K")
    expect(formatSearchShortcut(true)).toBe("⌘ K")
    expect(formatPlatformShortcut(false, ["MOD", "B"])).toBe("Ctrl B")
    expect(formatPlatformShortcut(true, ["MOD", "B"])).toBe("⌘ B")
    expect(formatPlatformShortcut(false, ["MOD", "SHIFT", "N"])).toBe("Ctrl Shift N")
    expect(formatPlatformShortcut(true, ["MOD", "SHIFT", "N"])).toBe("⌘ ⇧ N")

    const entries = [
      { id: "nav:inbox", title: "待决" },
      { id: "nav:automation", title: "能力 / 自动化与定时" },
      { id: "nav:identities", title: "能力 / 专家身份" },
      { id: "nav:models", title: "设置 / 模型与运行实例" },
      { id: "nav:harness", title: "高级控制台" },
      { id: "quick:open-file", title: "打开工作区文件" },
    ]
    const bestFor = (q: string) =>
      entries
        .map((e) => ({ id: e.id, score: scorePaletteSearchEntry(e, q) }))
        .sort((a, b) => b.score - a.score)[0]

    expect(bestFor("收件箱").id).toBe("nav:inbox")
    expect(bestFor("自动化").id).toBe("nav:automation")
    expect(bestFor("Squad").id).toBe("nav:identities")
    expect(bestFor("Runtime").id).toBe("nav:models")
    expect(bestFor("高级控制台").id).toBe("nav:harness")
    expect(bestFor("关系图谱").id).toBe("nav:harness")
    expect(bestFor("打开文件").id).toBe("quick:open-file")

    const searchLibSrc = readFileSync(resolve(SRC_ROOT, "lib/commandPaletteSearch.ts"), "utf8")
    expect(searchLibSrc).not.toMatch(/from\s+["']@\/components\//)
    expect(searchLibSrc).not.toMatch(/from\s+["']@\/App["']/)
  })

  test("D10: tokens.css Light & Dark readable text tokens satisfy WCAG AA >= 4.5:1 across surfaces and focus rings >= 3:1", () => {
    const tokensCss = readFileSync(resolve(SRC_ROOT, "styles/tokens.css"), "utf8")
    const [lightSection, darkSection] = tokensCss.split(':root[data-mode="dark"]')
    expect(lightSection).toBeTruthy()
    expect(darkSection).toBeTruthy()

    const readHex = (section: string, varName: string) => {
      const m = new RegExp(`${varName}:\\s*(#[0-9a-fA-F]{6})`).exec(section)
      expect(m, `missing ${varName}`).not.toBeNull()
      return m![1]
    }

    // Light surfaces & text tokens
    const lightSurfaces = [
      readHex(lightSection, "--ai4j-surface-0"),
      readHex(lightSection, "--ai4j-surface-1"),
      readHex(lightSection, "--ai4j-surface-2"),
      readHex(lightSection, "--ai4j-surface-elevated"),
    ]
    const lightText = [
      readHex(lightSection, "--ai4j-text-primary"),
      readHex(lightSection, "--ai4j-text-secondary"),
      readHex(lightSection, "--ai4j-text-muted"),
      readHex(lightSection, "--ai4j-text-dim"),
      readHex(lightSection, "--radix-blue-11"),
    ]
    for (const fg of lightText) {
      for (const bg of lightSurfaces) {
        expect(contrastRatio(fg, bg), `Light ${fg} on ${bg}`).toBeGreaterThanOrEqual(4.5)
      }
    }

    // Dark surfaces & text tokens
    const darkSurfaces = [
      readHex(darkSection, "--ai4j-surface-0"),
      readHex(darkSection, "--ai4j-surface-1"),
      readHex(darkSection, "--ai4j-surface-2"),
      readHex(darkSection, "--ai4j-surface-elevated"),
    ]
    const darkText = [
      readHex(darkSection, "--ai4j-text-primary"),
      readHex(darkSection, "--ai4j-text-secondary"),
      readHex(darkSection, "--ai4j-text-muted"),
      readHex(darkSection, "--ai4j-text-dim"),
      readHex(darkSection, "--radix-blue-10"),
      readHex(darkSection, "--radix-blue-11"),
    ]
    for (const fg of darkText) {
      for (const bg of darkSurfaces) {
        expect(contrastRatio(fg, bg), `Dark ${fg} on ${bg}`).toBeGreaterThanOrEqual(4.5)
      }
    }

    // Focus ring / active control tokens >= 3:1 (WCAG 1.4.11 Non-text Contrast)
    const lightFocus = readHex(lightSection, "--radix-blue-9")
    const lightSolid = readHex(lightSection, "--radix-blue-solid")
    expect(contrastRatio(lightFocus, lightSurfaces[0])).toBeGreaterThanOrEqual(3.0)
    expect(contrastRatio(lightSolid, lightSurfaces[0])).toBeGreaterThanOrEqual(4.5)
    expect(contrastRatio("#ffffff", lightSolid)).toBeGreaterThanOrEqual(4.5)
    const darkFocus = readHex(darkSection, "--radix-blue-9")
    expect(contrastRatio(darkFocus, darkSurfaces[0])).toBeGreaterThanOrEqual(3.0)
  })

  test("D10: LeftSidebar toolbar & workspace action icon buttons all expose readable aria-label", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar {...makeSidebarProps()} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(html).toContain('aria-label="添加工作区"')
      expect(html).toContain('aria-label="工作区选项"')
      expect(html).toContain('aria-label="新会话"')
      expect(html).not.toContain('aria-label="搜索会话"')
      expect(html).not.toContain('aria-label="归档筛选"')
      expect(html).not.toContain('data-testid="nav-project-archive"')
      expect(html).toContain("<kbd")
      expect(html).not.toContain("Sparkles")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("D11: KnowledgeView & PluginsView render calm single-CTA empty states for missing, no-permission, and disconnected", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const renderWelcome = (props: Partial<React.ComponentProps<typeof KnowledgeZeroFrictionWelcome>>) =>
        renderToStaticMarkup(
          <I18nextProvider i18n={i18n}>
            <KnowledgeZeroFrictionWelcome
              onDropAutoCreate={async () => {}}
              onOpenLinkFolder={() => {}}
              onOpenCreateDataset={() => {}}
              {...props}
            />
          </I18nextProvider>,
        )

      const kbMissing = renderWelcome({ connected: true, accessDenied: false })
      expect(kbMissing).toContain('data-empty-state-kind="missing"')
      expect(kbMissing).toContain('data-testid="kb-empty-add-materials-btn"')

      const kbNoPerm = renderWelcome({ connected: true, accessDenied: true })
      expect(kbNoPerm).toContain('data-empty-state-kind="no-permission"')
      expect(kbNoPerm).toContain('data-testid="kb-empty-request-access-btn"')

      const kbDisconnected = renderWelcome({ connected: false })
      expect(kbDisconnected).toContain('data-empty-state-kind="disconnected"')
      expect(kbDisconnected).toContain('data-testid="kb-empty-reconnect-btn"')

      const canvasDisconnected = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <KnowledgeDocCanvas
            dataset={null}
            document={null}
            loading={false}
            activeTab="source"
            onTabChange={() => {}}
            livePreview={null}
            previewLoading={false}
            highlightedChunkId={null}
            connected={false}
            resolveMediaUrl={(u) => u}
            onSaveInlineNote={async () => {}}
            onOpenCreateNote={() => {}}
            onTriggerUpload={() => {}}
            onOpenCreateDataset={() => {}}
          />
        </I18nextProvider>,
      )
      expect(canvasDisconnected).toContain('data-empty-state-kind="disconnected"')

      const basePlugins = {
        plugins: [],
        marketplace: [],
        pluginsDir: "~/.ai4j/plugins",
        onToggle: async () => {},
        onInstall: async () => {},
        onUpdate: async () => {},
        onRemove: async () => {},
        onReload: async () => {},
        onEnterCreatorMode: () => {},
      }
      const capMissing = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <PluginsView {...basePlugins} connected={true} />
        </I18nextProvider>,
      )
      expect(capMissing).toContain('data-empty-state-kind="missing"')
      expect(capMissing).toContain('data-testid="capabilities-empty-plugins-cta"')

      const capDisconnected = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <PluginsView {...basePlugins} connected={false} />
        </I18nextProvider>,
      )
      expect(capDisconnected).toContain('data-empty-state-kind="disconnected"')
      expect(capDisconnected).toContain('data-testid="capabilities-empty-reconnect-btn"')

      const capNoPerm = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <PluginsView {...basePlugins} connected={true} permissionDenied={true} />
        </I18nextProvider>,
      )
      expect(capNoPerm).toContain('data-empty-state-kind="no-permission"')
      expect(capNoPerm).toContain('data-testid="capabilities-empty-request-access-btn"')

      // CommandPaletteModal exports cleanly and includes scope/synonym wiring
      expect(typeof CommandPaletteModal).toBe("function")
      const welcomeSrc = readFileSync(resolve(SRC_ROOT, "components/knowledge/KnowledgeZeroFrictionWelcome.tsx"), "utf8")
      expect(welcomeSrc).not.toContain("Sparkles")
      expect(welcomeSrc).not.toContain("transition-all")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("i18n 1:1 parity between zh-CN and en bundles", () => {
    const zhKeys = collectKeys(zhCN as unknown as Record<string, unknown>)
    const enKeys = collectKeys(en as unknown as Record<string, unknown>)
    expect(zhKeys).toEqual(enKeys)
  })

  test("F-01 & N-02 regressions: CommandPalette onOpenFile switches to workbench and KnowledgeView resets accessDenied on REMOTE dataset", () => {
    const appSrc = readFileSync(resolve(SRC_ROOT, "App.tsx"), "utf8")
    expect(appSrc).toMatch(/onOpenFile=\{\(fp\)\s*=>\s*\{\s*setNavPage\("workbench"\);\s*fileTabs\.handleOpenWorkspaceFileCb\(fp\)\s*\}\}/)

    const kbSrc = readFileSync(resolve(SRC_ROOT, "components/knowledge/KnowledgeView.tsx"), "utf8")
    expect(kbSrc).toMatch(/if\s*\(ds\?\.scope\s*===\s*"REMOTE"\)\s*\{\s*setLoadAccessDenied\(false\)/)
  })
})
