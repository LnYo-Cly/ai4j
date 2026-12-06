import { describe, expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { createGitWorktreeClient, normalizeWorkspaceGitState } from "../src/api/gitWorktreeClient"
import { ConversationMinimap } from "../src/components/ai/ConversationMinimap"
import { MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import { ThoughtChainGroup } from "../src/components/ai/ThoughtChainGroup"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { EmptyLandingHero } from "../src/components/workbench/EmptyLandingHero"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import { modernUiEn, modernUiZh } from "../src/i18n/locales/viewsModernUi"
import { zhCN } from "../src/i18n/locales/zh-CN"
import { en } from "../src/i18n/locales/en"
import { splitMarkdownBlocks, stabilizeStreamingMarkdownTail } from "../src/lib/markdownBlocks"
import {
  isNoProjectWorkspace,
  NO_PROJECT_WORKSPACE_ID,
  normalizeReviewPath,
  sanitizeSessionTitle,
} from "../src/lib/sessionTitle"
import {
  BUILTIN_GUI_PRESETS,
  contrastRatio,
  deriveThemeTokens,
} from "../src/lib/themeEngine"
import {
  classifyToolArchetype,
  extractExitCode,
  foldTerminalLines,
  parseGlobFiles,
  parseGrepHits,
  parseKeyValueArgs,
  stripAnsi,
} from "../src/lib/toolParsers"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v, next))
    } else {
      keys.push(next)
    }
  }
  return keys.sort()
}

describe("Desktop UI Modernization (Phases 1-4)", () => {
  test("sanitizeSessionTitle strips raw <tool_call> tags and unclosed XML fragments", () => {
    expect(sanitizeSessionTitle('<tool_call>ask_user("question")</tool_call>', "s1", "Untitled")).toBe("Untitled")
    expect(sanitizeSessionTitle('<tool_call>ask_user("q...', "s1", "Untitled")).toBe("Untitled")
    expect(sanitizeSessionTitle("# Fix Windows path sync", "s2", "Untitled")).toBe("Fix Windows path sync")
    expect(sanitizeSessionTitle("  <context source='x'>ignored</context> Real task  ", "s3", "Untitled")).toBe("Real task")
  })

  test("normalizeReviewPath aligns Windows and POSIX paths and detects No Project sentinel", () => {
    expect(normalizeReviewPath("src\\components\\App.tsx")).toBe("src/components/App.tsx")
    expect(normalizeReviewPath("./src/components/App.tsx")).toBe("src/components/App.tsx")
    expect(isNoProjectWorkspace(NO_PROJECT_WORKSPACE_ID)).toBe(true)
    expect(isNoProjectWorkspace("/repo/ai4j-sdk")).toBe(false)
    expect(isNoProjectWorkspace(null)).toBe(false)
  })

  test("toolParsers handles ANSI stripping, exit codes, 50+ built-in archetypes, grep/glob/tail folding", () => {
    expect(stripAnsi("\x1b[32mPASS\x1b[0m \x1b[1m145/145\x1b[0m")).toBe("PASS 145/145")
    expect(extractExitCode("build failed\nExit code: 1\n")).toBe(1)
    expect(extractExitCode("done exit_code=0")).toBe(0)
    expect(extractExitCode("plain text")).toBeNull()

    expect(classifyToolArchetype("bash").archetype).toBe("terminal")
    expect(classifyToolArchetype("read_file").readOnlyExploration).toBe(true)
    expect(classifyToolArchetype("grep").archetype).toBe("grep")
    expect(classifyToolArchetype("glob").archetype).toBe("glob")
    expect(classifyToolArchetype("run_code").archetype).toBe("script")
    expect(classifyToolArchetype("kb_search").readOnlyExploration).toBe(true)
    expect(classifyToolArchetype("mcp__github__list_prs").archetype).toBe("mcp")
    expect(classifyToolArchetype("harness_dispatch_worker").archetype).toBe("orchestration")
    expect(classifyToolArchetype("enter_worktree").archetype).toBe("workflow")

    const grepHits = parseGrepHits("src/a.ts:12:const a = 1\nsrc/a.ts:24:const b = 2\nsrc/b.ts:5:export {}")
    expect(grepHits.length).toBe(2)
    expect(grepHits[0].file).toBe("src/a.ts")
    expect(grepHits[0].hits.length).toBe(2)

    expect(parseGlobFiles('["a.ts","b.ts"]')).toEqual(["a.ts", "b.ts"])
    expect(parseKeyValueArgs('{"url":"https://example.com","limit":10}').length).toBe(2)

    const longOut = Array.from({ length: 30 }, (_, i) => `line ${i + 1}`).join("\n")
    const folded = foldTerminalLines(longOut, 18)
    expect(folded.totalLines).toBe(30)
    expect(folded.hiddenCount).toBe(12)
    expect(folded.visibleText.startsWith("line 13")).toBe(true)
  })

  test("ThoughtChainGroup preserves both search and non-search tool counts and groups exploration calls", () => {
    const items = [
      { id: "t1", kind: "tool", tool: { id: "t1", verb: "read", target: "a.ts", status: "success", summary: "", durationMs: 10 } },
      { id: "t2", kind: "tool", tool: { id: "t2", verb: "grep", target: "foo", status: "success", summary: "", durationMs: 12 } },
      { id: "t3", kind: "tool", tool: { id: "t3", verb: "bash", target: "mvn test", status: "success", summary: "", durationMs: 100 } },
    ]
    const html = renderToStaticMarkup(
      <ThoughtChainGroup
        items={items}
        hasThinking={false}
        searchCount={2}
        toolCount={5}
        totalDurationMs={1200}
        hasError={false}
        processMode="expanded"
      />,
    )
    expect(html).toContain("2")
    expect(html).toContain("3")
    expect(html).toContain("mvn test")
  })

  test("MarkdownRenderer supports KaTeX math, GitHub callouts, HTML preview CTA, and streaming $$ stabilization", () => {
    const mathTail = stabilizeStreamingMarkdownTail("$$\n\\sum_{i=1}^n i")
    expect(mathTail.content.endsWith("$$")).toBe(true)
    const mathBlocks = splitMarkdownBlocks("$$\na + b\n\nc + d\n$$", false)
    expect(mathBlocks.length).toBe(1)

    const md = [
      "Inline math $E=mc^2$.",
      "",
      "> [!WARNING]",
      "> Use `foo()`, **bold**, [docs](https://example.com), and $E=mc^2$.",
      "",
      "> [!TIP]",
      ">",
      "> Second paragraph with **emphasis**.",
      "",
      "```html",
      "<div>Hello Preview</div>",
      "```",
    ].join("\n")
    const html = renderToStaticMarkup(<MarkdownRenderer content={md} />)
    expect(html).toContain("katex")
    expect(html).toContain('data-callout="warning"')
    expect(html).toContain('data-callout="tip"')
    expect(html).not.toContain("[!WARNING]")
    expect(html).not.toContain("[!TIP]")
    // F-03: Callout first paragraph preserves inline code, bold, links, and KaTeX math
    expect(html).toContain("<code")
    expect(html).toContain("foo()")
    expect(html).toContain("<strong>bold</strong>")
    expect(html).toContain('href="https://example.com"')
    expect(html).toContain("<strong>emphasis</strong>")
    expect(html).toContain('data-testid="code-preview-html-btn"')

    // N-01: Untagged streaming fence reports "" (not null) and activates streaming pulse fast-path
    const untaggedTail = stabilizeStreamingMarkdownTail("```\nconst x = 1")
    expect(untaggedTail.unterminatedFenceLang).toBe("")
    const streamingUntaggedHtml = renderToStaticMarkup(
      <MarkdownRenderer content={"```\nconst x = 1\nconst y = 2"} streaming />,
    )
    expect(streamingUntaggedHtml).toContain("animate-pulse")
    expect(streamingUntaggedHtml).not.toContain("diffs-container")
  })

  test("ALL 10 built-in light and dark theme presets satisfy WCAG AA >= 4.5:1 contrast", () => {
    for (const preset of BUILTIN_GUI_PRESETS) {
      for (const variant of ["light", "dark"]) {
        const pal = preset[variant]
        const tokens = deriveThemeTokens({
          variant,
          surface: pal.surface,
          ink: pal.ink,
          accent: pal.accent,
          contrast: pal.contrast,
          semanticColors: pal.semanticColors,
        })
        const primaryCr = contrastRatio(tokens.textPrimary, tokens.surface0)
        const mutedCr = contrastRatio(tokens.textMuted, tokens.surface0)
        const accentFgCr = contrastRatio(tokens.accentFg, tokens.accent)
        expect(primaryCr, `${preset.id}/${variant} textPrimary`).toBeGreaterThanOrEqual(4.5)
        expect(mutedCr, `${preset.id}/${variant} textMuted`).toBeGreaterThanOrEqual(4.5)
        expect(accentFgCr, `${preset.id}/${variant} accentFg on accent`).toBeGreaterThanOrEqual(4.5)
      }
    }
  })

  test("modernUiZh and modernUiEn have strict 1:1 key parity and retire telemetry wording", () => {
    const zhKeys = collectLeafKeys(modernUiZh)
    const enKeys = collectLeafKeys(modernUiEn)
    expect(zhKeys).toEqual(enKeys)
    expect(zhKeys.length).toBeGreaterThan(100)
    expect(zhCN.sidebar.telemetryStats).toBe("用量与成本")
    expect(en.sidebar.telemetryStats).toBe("Usage & Cost")
    expect(JSON.stringify(zhCN)).not.toContain("遥测统计")
  })

  test("ConversationMinimap suppresses stray dot on short sessions (<4 turns)", () => {
    const emptyHtml = renderToStaticMarkup(
      <ConversationMinimap
        turnPairs={[{ id: "1", index: 0, userText: "Hi", assistantPreview: "Hello", toolCount: 0, hasError: false }]}
        compactBoundaries={[]}
        activeTurnId={null}
        onJumpToTurn={() => {}}
      />,
    )
    expect(emptyHtml).toBe("")
  })

  test("WorkbenchHeader hides on settings/harness pages, renders lean workbench chrome, and EmptyLandingHero exposes WorkspacePickerPopover", () => {
    const baseHeaderProps = {
      workbenchTab: "chat",
      showWorkbenchTabs: false,
      isEmptyLanding: false,
      isMobileViewport: false,
      isMac: false,
      workspaceName: "ai4j-sdk",
      activeWorkspacePath: "/repo/ai4j-sdk",
      sessionTitle: "Refactor Desktop Shell",
      hasPairedDeviceToken: false,
      modeInfo: { label: "Daily Dev", desc: "Dev", icon: null },
      agentsSnapshot: null,
      jobs: { items: [], runningCount: 0, totalCount: 0 },
      files: [],
      deliverables: [],
      activeGoal: null,
      enabledPluginCount: 0,
      turnsCount: 2,
      trajectoryCount: 0,
      pluginConversationViews: [],
      rightDockOpen: false,
      rightDockTab: "changes",
      daemonReconnect: null,
      connectError: null,
      onOpenMobileDrawer: () => {},
      onSelectNavPage: () => {},
      onSelectWorkbenchTab: () => {},
      onOpenRightDockTab: () => {},
      onToggleRightDock: () => {},
      onReconnectDaemon: () => {},
      onExportMarkdown: () => {},
      onOpenDistillKnowledge: () => {},
      onOpenCommandPalette: () => {},
      onUndo: () => {},
    }

    const hiddenHtml = renderToStaticMarkup(
      <TooltipProvider>
        <WorkbenchHeader {...baseHeaderProps} navPage="settings" />
      </TooltipProvider>,
    )
    expect(hiddenHtml).toBe("")

    const visibleHtml = renderToStaticMarkup(
      <TooltipProvider>
        <WorkbenchHeader {...baseHeaderProps} navPage="workbench" />
      </TooltipProvider>,
    )
    expect(visibleHtml).toContain("Refactor Desktop Shell")
    expect(visibleHtml).not.toContain("overview-popover")

    const landingHtml = renderToStaticMarkup(
      <EmptyLandingHero
        workspaceName="ai4j-sdk"
        activeWorkspacePath={NO_PROJECT_WORKSPACE_ID}
        workspaces={[]}
        composerSlot={<div />}
        onSwitchWorkspace={() => {}}
        onSelectNoProject={() => {}}
        onOpenCreateWorkspace={() => {}}
        onPickPrompt={() => {}}
      />,
    )
    expect(landingHtml).toContain('data-testid="workspace-picker-trigger"')
    expect(landingHtml).toContain("不启用工作区")
  })

  test("gitWorktreeClient rejects HTML SPA fallback responses and normalizeWorkspaceGitState guarantees arrays", async () => {
    expect(normalizeWorkspaceGitState({})).toEqual({
      isGitRepo: false,
      repoRoot: undefined,
      mainRepoRoot: undefined,
      currentBranch: undefined,
      detached: undefined,
      dirtyCount: undefined,
      isSecondaryWorktree: undefined,
      branches: [],
      worktrees: [],
    })
    const prevFetch = globalThis.fetch
    globalThis.fetch = async () =>
      new Response("<!doctype html><html><body>SPA</body></html>", {
        status: 200,
        headers: { "content-type": "text/html; charset=utf-8" },
      })
    try {
      const client = createGitWorktreeClient({
        getTarget: () => ({ baseUrl: "http://127.0.0.1:9999", isLocal: true }),
        getWorkspace: () => "/repo/demo",
      })
      await expect(client.getGitState()).rejects.toThrow(/non-JSON/i)
    } finally {
      globalThis.fetch = prevFetch
    }
  })
})
