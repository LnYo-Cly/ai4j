import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import i18n from "../src/i18n"
import { createGitWorktreeClient, normalizeWorkspaceGitState } from "../src/api/gitWorktreeClient"
import { ContextInjectionBlock, UnifiedDiffView } from "../src/components/ai/AgentBlocks"
import { ConversationMinimap } from "../src/components/ai/ConversationMinimap"
import { loadMathPlugins, MarkdownRenderer } from "../src/components/ai/MarkdownRenderer"
import { MermaidDiagramBlock } from "../src/components/ai/MermaidDiagramBlock"
import { SideQuestionPanel } from "../src/components/ai/SideQuestionPanel"
import { TelemetryPopovers } from "../src/components/ai/TelemetryPopovers"
import { AgentLoopFoldBlock } from "../src/components/workbench/AgentLoopFoldBlock"
import { getBuiltinSlashCmds } from "../src/components/workbench/studioMeta"
import { MemoryView } from "../src/components/MemoryView"
import { ModelsAndRuntimesPanel } from "../src/components/settings/ModelsAndRuntimesPanel"
import { PluginsView } from "../src/components/PluginsView"
import { SidePanelHost } from "../src/components/workbench/SidePanelHost"
import { WorkerDetailPane } from "../src/components/workbench/WorkerDetailPane"
import { TrajectoryInspectorPane } from "../src/components/trajectory/TrajectoryInspectorPane"
import { trajectoryEntryToToolCall } from "../src/components/trajectory/trajectoryHelpers"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { UserTurnRow } from "../src/components/workbench/ChatTurnItem"
import { EmptyLandingHero } from "../src/components/workbench/EmptyLandingHero"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import { modernUiEn, modernUiZh } from "../src/i18n/locales/viewsModernUi"
import { wave2UiEn, wave2UiZh } from "../src/i18n/locales/viewsCollaborationUi"
import { wave3UiEn, wave3UiZh } from "../src/i18n/locales/viewsAdeUi"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import { zhCN } from "../src/i18n/locales/zh-CN"
import { en } from "../src/i18n/locales/en"
import { splitMarkdownBlocks, stabilizeStreamingMarkdownTail } from "../src/lib/markdownBlocks"
import {
  isDefaultWorkspaceName,
  isNoProjectWorkspace,
  NO_PROJECT_WORKSPACE_ID,
  normalizeReviewPath,
  resolveDisplayWorkspaceName,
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

  test("AgentLoopFoldBlock preserves both search and non-search tool counts and groups exploration calls", () => {
    const steps = [
      { id: "s1", kind: "tool", tool: { id: "s1", verb: "web_search", target: "ai4j docs", status: "success", summary: "", durationMs: 20 } },
      { id: "s2", kind: "tool", tool: { id: "s2", verb: "web_fetch", target: "https://example.com", status: "success", summary: "", durationMs: 30 } },
      { id: "t1", kind: "tool", tool: { id: "t1", verb: "read", target: "a.ts", status: "success", summary: "", durationMs: 10 } },
      { id: "t2", kind: "tool", tool: { id: "t2", verb: "grep", target: "foo", status: "success", summary: "", durationMs: 12 } },
      { id: "t3", kind: "tool", tool: { id: "t3", verb: "bash", target: "mvn test", status: "success", summary: "", durationMs: 100 } },
    ]
    const html = renderToStaticMarkup(
      <AgentLoopFoldBlock
        steps={steps}
        running={false}
        defaultExpanded={true}
        totalDurationMs={1200}
        processMode="standard"
      />,
    )
    expect(html).toContain("2")
    expect(html).toContain("3")
    expect(html).toContain('data-testid="exploration-group-toggle"')
    expect(html).toContain("mvn test")
  })

  test("MarkdownRenderer supports KaTeX math, GitHub callouts, HTML preview CTA, and streaming $$ stabilization", async () => {
    // MarkdownRenderer only lazy-imports remark-math/rehype-katex, so a synchronous SSR render
    // depends on whatever math plugins happen to be cached by an earlier test file. Preload them
    // here (same pattern as desktop-bundle-diet.test.tsx) so this file passes in any test order.
    const mathPlugins = await loadMathPlugins()
    expect(typeof mathPlugins.remarkMath).toBe("function")
    expect(typeof mathPlugins.rehypeKatex).toBe("function")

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

describe("Desktop UI Modernization (Wave 2)", () => {
  test("wave2UiZh and wave2UiEn have strict 1:1 key parity with non-empty values", () => {
    const zhKeys = collectLeafKeys(wave2UiZh)
    const enKeys = collectLeafKeys(wave2UiEn)
    expect(zhKeys).toEqual(enKeys)
    expect(zhKeys.length).toBeGreaterThan(120)
  })

  test("Wave 2 modernized sources have zero hardcoded Chinese characters and zero legacy raw zinc surfaces", () => {
    const root = resolve(import.meta.dir, "..")
    const noChineseFiles = [
      "src/components/CreateWorkspaceModal.tsx",
      "src/components/modals/useCreateWorkspaceForm.ts",
      "src/components/modals/WorkspaceGitSourceForm.tsx",
      "src/components/modals/WorkspaceCloudUploadForm.tsx",
      "src/components/modals/WorkspaceSshForm.tsx",
      "src/components/ai/SideQuestionPanel.tsx",
      "src/components/workbench/AgentLoopFoldBlock.tsx",
      "src/components/workbench/ChatTurnItem.tsx",
      "src/components/workbench/LivePreviewPane.tsx",
      "src/components/trajectory/TrajectoryInspectorPane.tsx",
    ]
    for (const rel of noChineseFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese characters`).toBe(false)
    }

    const tokenizedFiles = [
      ...noChineseFiles,
      "src/components/PluginsView.tsx",
      "src/components/TrajectoryView.tsx",
      "src/components/settings/ModelsAndRuntimesPanel.tsx",
      "src/components/MemoryView.tsx",
      "src/components/LeftSidebar.tsx",
      "src/components/HarnessView.tsx",
      "src/components/ui/data-grid.tsx",
      "src/components/modals/LocalFolderWorkspaceSection.tsx",
      "src/components/modals/WorkspaceFolderListEditor.tsx",
    ]
    for (const rel of tokenizedFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(/\b(bg|text|border)-zinc-\d{2,3}\b/.test(src), `${rel} must use --ai4j-* tokens instead of raw zinc-*`).toBe(
        false,
      )
    }
  })

  test("UserTurnRow folds long prompts (> 8 lines) and renders fenced code blocks cleanly", () => {
    const slotRegistry = new UiSlotRegistry()
    const baseUserProps = {
      turnSpacingClass: "mb-4",
      hasFollowingAssistant: true,
      copied: false,
      busy: false,
      skillsByName: new Map(),
      slotRegistry,
      sharedSlotProps: {},
      onCopyTurnText: () => {},
      onRequestRewind: () => {},
      onRequestFork: () => {},
      onEditResend: () => {},
      onDisablePlugin: () => {},
      onOpenWorkspaceFile: () => {},
      resolveRawFileUrl: (p) => p,
      onZoomImage: () => {},
    }
    const longPrompt = Array.from({ length: 12 }, (_, idx) => `Line ${idx + 1} content`).join("\n")
    const longHtml = renderToStaticMarkup(
      <UserTurnRow
        {...baseUserProps}
        turn={{ id: "u1", role: "user", text: longPrompt, timestamp: "12:00" }}
      />,
    )
    expect(longHtml).toContain('data-testid="user-turn-expand-btn"')
    expect(longHtml).toContain("max-h-[11.5rem]")
    expect(longHtml).toContain("overflow-hidden")

    const codePrompt = "Check this snippet:\n```ts\nconst answer = 42\n```\nDone."
    const codeHtml = renderToStaticMarkup(
      <UserTurnRow
        {...baseUserProps}
        turn={{ id: "u2", role: "user", text: codePrompt, timestamp: "12:01" }}
      />,
    )
    expect(codeHtml).toContain("<pre")
    expect(codeHtml).toContain("<code")
    expect(codeHtml).toContain("const answer = 42")
    expect(codeHtml).not.toContain('data-testid="user-turn-expand-btn"')
  })

  test("trajectoryEntryToToolCall and TrajectoryInspectorPane render structured TerminalToolCard and BuiltInToolDetailCard", () => {
    const bashEntry = {
      id: "e-bash",
      seq: 1,
      turnIndex: 0,
      stepIndex: 0,
      kind: "tool",
      source: "bash",
      toolName: "bash",
      summary: "bash mvn test",
      status: "completed",
      durationMs: 420,
      blocks: [
        { type: "TOOL_CALL", name: "bash", arguments: '{"command":"mvn test","cwd":"/repo"}' },
        { type: "TOOL_RESULT", name: "bash", text: "BUILD SUCCESS\nExit code: 0" },
      ],
    }
    const converted = trajectoryEntryToToolCall(bashEntry)
    expect(converted).not.toBeNull()
    expect(converted?.status).toBe("success")
    expect(converted?.rawName).toBe("bash")

    const bashHtml = renderToStaticMarkup(
      <TrajectoryInspectorPane
        width={420}
        selectedEntry={bashEntry}
        inspectorTab="overview"
        onSelectTab={() => {}}
        onClose={() => {}}
      />,
    )
    expect(bashHtml).toContain('data-testid="trajectory-structured-tool"')
    expect(bashHtml).toContain("mvn test")
    expect(bashHtml).toContain("BUILD SUCCESS")

    const malformedEntry = {
      id: "e-grep",
      seq: 2,
      turnIndex: 0,
      stepIndex: 1,
      kind: "tool",
      source: "grep",
      toolName: "grep",
      summary: "grep broken",
      status: "failed",
      blocks: [{ type: "TOOL_CALL", name: "grep", arguments: "{not-valid-json" }],
      preview: "src/a.ts:10:hit",
    }
    const grepHtml = renderToStaticMarkup(
      <TrajectoryInspectorPane
        width={420}
        selectedEntry={malformedEntry}
        inspectorTab="preview"
        onSelectTab={() => {}}
        onClose={() => {}}
      />,
    )
    expect(grepHtml).toContain('data-testid="trajectory-structured-tool"')
  })

  test("Wave 2 secondary views SSR cleanly in English without leaking Chinese text", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const dummyClient = {
        listMemories: async () => ({ memories: [], indexLines: 0, globalDir: "", projectDir: "" }),
        getTarget: () => ({ baseUrl: "http://127.0.0.1:9999", isLocal: true }),
      }

      const pluginsHtml = renderToStaticMarkup(
        <PluginsView
          plugins={[]}
          marketplace={[]}
          pluginsDir="/plugins"
          onToggle={async () => {}}
          onInstall={async () => {}}
          onUpdate={async () => {}}
          onRemove={async () => {}}
          onReload={async () => {}}
          onEnterCreatorMode={() => {}}
        />,
      )
      const modelsHtml = renderToStaticMarkup(
        <ModelsAndRuntimesPanel
          client={{ request: async () => ({}) }}
          connected
          config={{ provider: "openai", protocol: "chat", baseUrl: "https://api.openai.com", configured: true, profiles: [] }}
          activeModel="gpt-5"
          activeProtocol="chat"
          activeEffort="high"
          onSelectModel={async () => {}}
          onFetchModels={async () => ({ models: [] })}
          initialRuntimes={[]}
          initialPool={{ activeAlerts: [], autoClaim: { enabled: false } }}
        />,
      )
      const memoryHtml = renderToStaticMarkup(
        <MemoryView
          client={dummyClient}
          connected
          workspaceName="ai4j-sdk"
          activeSessionId={null}
          onToast={() => {}}
        />,
      )
      const sideHtml = renderToStaticMarkup(
        <SideQuestionPanel
          client={dummyClient}
          connected
          activeModel="gpt-5"
          turns={[]}
          onChangeTurns={() => {}}
          pendingQuote={null}
          onClearPendingQuote={() => {}}
          mainContextExcerpt=""
          onPromoteToMainChat={() => {}}
        />,
      )

      for (const [name, html] of [
        ["PluginsView", pluginsHtml],
        ["ModelsView", modelsHtml],
        ["MemoryView", memoryHtml],
        ["SideQuestionPanel", sideHtml],
      ]) {
        expect(html.length, `${name} rendered`).toBeGreaterThan(50)
        expect(/[\u4e00-\u9fff]/.test(html), `${name} leaked CJK in English mode`).toBe(false)
      }
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })
})

describe("Desktop UI Modernization (Wave 3A — SidePanelHost & Overview)", () => {
  test("wave3UiZh and wave3UiEn have strict 1:1 key parity", () => {
    const zhKeys = collectLeafKeys(wave3UiZh)
    const enKeys = collectLeafKeys(wave3UiEn)
    expect(zhKeys).toEqual(enKeys)
    expect(zhKeys.length).toBeGreaterThan(5)
  })

  test("SidePanelHost, SessionOverviewCard, AsyncDecisionList, and dock modules have zero raw zinc-*, zero #hex literals, and zero hardcoded Chinese", () => {
    const root = resolve(import.meta.dir, "..")
    const dockFiles = [
      "src/components/workbench/SessionOverviewCard.tsx",
      "src/components/workbench/SidePanelHost.tsx",
      "src/components/workbench/AsyncDecisionList.tsx",
      "src/components/workbench/WorkerDetailPane.tsx",
      "src/components/ai/OrchestrationCanvas.tsx",
      "src/lib/workbenchOverview.ts",
      "src/lib/workerRouting.ts",
      "src/components/dock/RightDockChangesTab.tsx",
      "src/components/dock/RightDockFilesTab.tsx",
      "src/components/dock/RightDockDeliverablesTab.tsx",
      "src/components/dock/RightDockJobsTab.tsx",
    ]
    for (const rel of dockFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese`).toBe(false)
      expect(/\b(bg|text|border)-zinc-\d{2,3}\b/.test(src), `${rel} must use --ai4j-* tokens instead of zinc-*`).toBe(false)
      expect(/#[0-9a-fA-F]{6}\b/.test(src), `${rel} must not contain raw #hex colors`).toBe(false)
    }
  })

  test("SidePanelHost Changes target shows empty-state Browse Workspace Files CTA without duplicating file tree, and all dock targets SSR cleanly in English", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const baseProps = {
        open: true,
        activeTarget: "overview",
        onSelectTarget: () => {},
        onClose: () => {},
        width: 420,
        onResizeWidth: () => {},
        client: {
          resolveRawFileUrl: (p) => p,
          listFileTree: async () => ({ entries: [] }),
          searchFiles: async () => [],
          getJobOutput: async () => ({ output: "" }),
          previewWorkspaceFile: async () => ({ kind: "text", content: "" }),
        },
        jobs: { runningCount: 0, totalCount: 0, jobs: [] },
        agents: {
          subagentTotal: 0,
          subagentRunning: 0,
          teamTotal: 0,
          teamRunning: 0,
          workerTotal: 0,
          workerRunning: 0,
          activities: [],
        },
        deliverables: [],
        selectedDeliverable: null,
        onSelectDeliverable: () => {},
        previewFile: null,
        modifiedFiles: [],
        onOpenFile: () => {},
        pluginTabs: [],
        slotProps: {},
        onKillJob: () => {},
        onRefreshJobs: () => {},
      }

      const overviewHtml = renderToStaticMarkup(
        <TooltipProvider>
          <SidePanelHost {...baseProps} activeTarget="overview" />
        </TooltipProvider>,
      )
      expect(overviewHtml).toContain('data-testid="dock-empty-browse-files-btn"')
      expect(overviewHtml).toContain("Browse workspace files")
      expect(overviewHtml).not.toContain('data-testid="files-changed-only-toggle"')
      expect(/[\u4e00-\u9fff]/.test(overviewHtml)).toBe(false)

      for (const tab of ["files", "deliverables", "jobs"]) {
        const html = renderToStaticMarkup(
          <TooltipProvider>
            <SidePanelHost {...baseProps} activeTarget={tab} />
          </TooltipProvider>,
        )
        expect(html.length, `SidePanelHost[${tab}] rendered`).toBeGreaterThan(100)
        expect(/[\u4e00-\u9fff]/.test(html), `SidePanelHost[${tab}] leaked CJK in EN`).toBe(false)
      }

      // Canvas mode & WorkerDetailPane list mode must render cleanly with zero CJK in EN.
      const agentsCanvasHtml = renderToStaticMarkup(
        <TooltipProvider>
          <SidePanelHost {...baseProps} activeTarget="agents" />
        </TooltipProvider>,
      )
      expect(agentsCanvasHtml.length, "SidePanelHost[agents] rendered").toBeGreaterThan(100)
      expect(/[\u4e00-\u9fff]/.test(agentsCanvasHtml), "SidePanelHost[agents] leaked CJK in EN").toBe(false)

      const workerListHtml = renderToStaticMarkup(
        <TooltipProvider>
          <WorkerDetailPane
            client={{ steerExecution: async () => ({ steer: {} }) }}
            agents={baseProps.agents}
            initialViewMode="list"
            harnessBlueprints={[]}
            harnessSquadRuns={[]}
            onOpenFile={() => {}}
          />
        </TooltipProvider>,
      )
      expect(workerListHtml.length, "WorkerDetailPane[list] rendered").toBeGreaterThan(100)
      expect(/[\u4e00-\u9fff]/.test(workerListHtml), "WorkerDetailPane[list] leaked CJK in EN").toBe(false)
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })
})

describe("Desktop UI Modernization (Wave 3B — Composer, Popovers, Blocks & Overlays)", () => {
  test("All 17 Wave 3B source files have zero zinc-*, zero hardcoded Chinese, and zero raw #hex surface literals", () => {
    const root = resolve(import.meta.dir, "..")
    const wave3bFiles = [
      "src/components/ai/TelemetryPopovers.tsx",
      "src/components/ai/ComposerParts.tsx",
      "src/components/ai/ComposerContextTray.tsx",
      "src/components/ai/ComposerAutocompletePopups.tsx",
      "src/components/ai/AgentBlocks.tsx",
      "src/components/ai/UnifiedDiffView.tsx",
      "src/components/ai/InlineTokenComposer.tsx",
      "src/components/ai/inlineTokenDom.ts",
      "src/components/CommandPaletteModal.tsx",
      "src/components/ShortcutsModal.tsx",
      "src/components/modals/EditWorkspaceModal.tsx",
      "src/components/modals/SessionActionModals.tsx",
      "src/components/modals/UpdateAvailableModal.tsx",
      "src/components/workbench/AgentLoopFoldBlock.tsx",
      "src/components/ai/ConversationMinimap.tsx",
      "src/components/ai/MermaidDiagramBlock.tsx",
      "src/components/workbench/studioMeta.tsx",
    ]
    for (const rel of wave3bFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese`).toBe(false)
      expect(
        /\b(bg|text|border|divide)-zinc-\d{2,3}\b/.test(src),
        `${rel} must use --ai4j-* tokens instead of zinc-*`,
      ).toBe(false)
      if (rel !== "src/components/workbench/studioMeta.tsx") {
        expect(/#[0-9a-fA-F]{6}\b/.test(src), `${rel} must not contain raw #hex colors`).toBe(false)
      }
    }

    const appSrc = readFileSync(resolve(root, "src/App.tsx"), "utf8")
    expect(appSrc).not.toContain('import { TelemetryPopovers }')
    expect(appSrc).not.toContain('useState("默认工作区")')

    const jobsTabSrc = readFileSync(resolve(root, "src/components/dock/RightDockJobsTab.tsx"), "utf8")
    expect(jobsTabSrc).not.toContain("--ai4j-code-bg")

    // Verify every var(--ai4j-*) token referenced by Wave 3A/3B files is defined in tokens.css / styles.css / themeEngine.ts
    const tokenDefSources = [
      "src/styles/tokens.css",
      "src/styles.css",
      "src/lib/themeEngine.ts",
    ]
      .map((rel) => readFileSync(resolve(root, rel), "utf8"))
      .join("\n")
    const definedTokens = new Set(
      [...tokenDefSources.matchAll(/(--ai4j-[a-z0-9-]+)\s*[:'"]/g)].map((m) => m[1]),
    )
    const tokenAuditFiles = [
      ...wave3bFiles,
      "src/components/dock/RightDockJobsTab.tsx",
      "src/components/dock/RightDockChangesTab.tsx",
      "src/components/dock/RightDockFilesTab.tsx",
      "src/components/dock/RightDockDeliverablesTab.tsx",
      "src/components/workbench/WorkerDetailPane.tsx",
      "src/components/ai/OrchestrationCanvas.tsx",
      "src/components/workbench/SessionOverviewCard.tsx",
      "src/components/workbench/SidePanelHost.tsx",
      "src/components/workbench/AsyncDecisionList.tsx",
    ]
    const undefinedTokenRefs = []
    for (const rel of tokenAuditFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      for (const m of src.matchAll(/var\((--ai4j-[a-z0-9-]+)\)/g)) {
        if (!definedTokens.has(m[1])) {
          undefinedTokenRefs.push(`${rel}: ${m[1]}`)
        }
      }
    }
    expect(undefinedTokenRefs, "all referenced --ai4j-* CSS custom properties must be defined").toEqual([])
  })

  test("resolveDisplayWorkspaceName localizes legacy default workspace sentinel cleanly", () => {
    expect(isDefaultWorkspaceName("默认工作区")).toBe(true)
    expect(isDefaultWorkspaceName("Default Workspace")).toBe(true)
    expect(isDefaultWorkspaceName("ai4j-sdk")).toBe(false)
    expect(resolveDisplayWorkspaceName("默认工作区", "Default Workspace")).toBe("Default Workspace")
    expect(resolveDisplayWorkspaceName("", "Default Workspace")).toBe("Default Workspace")
    expect(resolveDisplayWorkspaceName("ai4j-sdk", "Default Workspace")).toBe("ai4j-sdk")
  })

  test("Wave 3B components SSR cleanly in English without leaking CJK text", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const tpHtml = renderToStaticMarkup(
        <TooltipProvider>
          <TelemetryPopovers
            compactContextOnly
            stats={{
              turns: 2,
              steps: 4,
              totalTokens: 12000,
              inputTokens: 9000,
              outputTokens: 3000,
              contextTokens: 4096,
              contextLimit: 128000,
            }}
            contextTokens={4096}
            contextLimit={128000}
          />
        </TooltipProvider>,
      )
      expect(tpHtml).toContain('data-testid="context-window-trigger"')
      expect(tpHtml).not.toContain("会话统计")
      expect(tpHtml).not.toContain("Token 用量")
      expect(/[\u4e00-\u9fff]/.test(tpHtml)).toBe(false)

      const blocksHtml = renderToStaticMarkup(
        <div>
          <ContextInjectionBlock
            defaultOpen
            block={{ source: "time_snapshot", body: "UTC now", supersedes: true }}
          />
          <UnifiedDiffView
            file="src/App.tsx"
            patch={"--- a/src/App.tsx\n+++ b/src/App.tsx\n@@ -1 +1 @@\n-old\n+new"}
            onOpenInDock={() => {}}
          />
          <AgentLoopFoldBlock
            steps={[
              { id: "w3b-1", kind: "thinking", text: "Checking build steps" },
              { id: "w3b-2", kind: "action", label: "Check build", detail: "Checking build", status: "running" },
            ]}
            running={true}
            elapsedSec={12}
            defaultExpanded={true}
          />
          <ConversationMinimap
            activeTurnId="t1"
            turnPairs={[1, 2, 3, 4].map((n) => ({
              id: `t${n}`,
              index: n - 1,
              userText: `Turn ${n}`,
              assistantPreview: `Reply ${n}`,
              toolCount: 1,
              hasError: false,
            }))}
            onJumpToTurn={() => {}}
          />
          <MermaidDiagramBlock source={"flowchart LR\nA --> B"} />
        </div>,
      )
      expect(blocksHtml).toContain("Context injection")
      expect(blocksHtml).toContain("Review")
      expect(blocksHtml).toContain("Check build")
      expect(i18n.t("taskGoalTray.autoContinueOn")).toContain("Auto-continue")
      expect(/[\u4e00-\u9fff]/.test(blocksHtml)).toBe(false)

      const cmds = getBuiltinSlashCmds((k) => i18n.t(k))
      expect(cmds.length).toBeGreaterThan(15)
      for (const c of cmds) {
        expect(/[\u4e00-\u9fff]/.test(c.desc), `slash cmd ${c.cmd} leaked CJK in EN`).toBe(false)
      }
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })
})
