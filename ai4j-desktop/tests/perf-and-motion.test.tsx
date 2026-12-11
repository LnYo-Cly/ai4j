import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { WorkspaceFileIcon, WorkspaceFolderIcon } from "../src/components/ui/file-icon"
import { ChatTurnItem } from "../src/components/workbench/ChatTurnItem"
import i18n from "../src/i18n"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"

const ROOT = resolve(import.meta.dir, "..")
const readSrc = (rel: string) => readFileSync(resolve(ROOT, rel), "utf8")

describe("Desktop performance bundle diet & restrained micro-motion", () => {
  test("WorkspaceFileIcon and WorkspaceFolderIcon SSR synchronously and lazy-load @react-symbols/icons", () => {
    const src = readSrc("src/components/ui/file-icon.tsx")
    expect(src).not.toMatch(/^\s*import\s+.*from\s+["']@react-symbols\/icons\/utils["']/m)
    expect(src).toContain('import("@react-symbols/icons/utils")')

    const fileHtml = renderToStaticMarkup(<WorkspaceFileIcon fileName="App.tsx" />)
    const folderHtml = renderToStaticMarkup(<WorkspaceFolderIcon folderName="src" />)
    expect(fileHtml).toContain("svg")
    expect(folderHtml).toContain("svg")
  })

  test("Entry, App, ModalsHost, SecondaryViews, and MarkdownRichBlocks lazy-split heavy non-initial chunks", () => {
    const indexSrc = readSrc("src/index.tsx")
    const entryGateSrc = readSrc("src/components/control-plane/AppEntryGate.tsx")
    const appSrc = readSrc("src/App.tsx")
    const modalsSrc = readSrc("src/components/workbench/AppModalsHost.tsx")
    const secondarySrc = readSrc("src/components/workbench/AppSecondaryViews.tsx")
    const richBlocksSrc = readSrc("src/components/ai/markdown/MarkdownRichBlocks.tsx")

    expect(indexSrc).toContain("@/components/control-plane/AppEntryGate")
    expect(entryGateSrc).toContain('import("@/App")')
    expect(entryGateSrc).toContain('import("@/components/control-plane/WebHostedHubShell")')

    expect(appSrc).toContain('lazy(() => import("@/components/workbench/ChatMessageStream")')
    expect(appSrc).toContain('lazy(() => import("@/components/workbench/ComposerInteractionCards")')
    expect(appSrc).toContain('lazy(() => import("@/components/workbench/SessionOverviewCard")')
    expect(appSrc).toContain('lazy(() => import("@/components/workbench/SidePanelHost")')
    expect(appSrc).not.toContain('from "@/components/settings/AboutUpdatesPanel"')
    expect(appSrc).not.toContain('from "@/components/settings/SettingsSidebar"')

    for (const mod of [
      "@/components/CommandPaletteModal",
      "@/components/ShortcutsModal",
      "@/components/modals/SessionActionModals",
      "@/components/modals/UpdateAvailableModal",
      "@/components/workbench/KnowledgeComposerDropDialog",
      "@/components/ai/DeliverableCard",
    ]) {
      expect(modalsSrc).toContain(`import("${mod}")`)
    }

    expect(secondarySrc).toContain('import("@/components/settings/RagModelsSection")')
    expect(secondarySrc).toContain('import("@/components/workbench/AsyncDecisionList")')
    expect(richBlocksSrc).toContain('import("@/components/ai/MermaidDiagramBlock")')
  })

  test("ChatMessageStream isolates ChatTurnItem memo props, coalesces streaming RAF, and avoids array clone", () => {
    const streamSrc = readSrc("src/components/workbench/ChatMessageStream.tsx")
    expect(streamSrc).not.toContain("<ChatTurnItem\n                {...p}")
    expect(streamSrc).not.toContain("{...p} key={turn.id}")
    expect(streamSrc).not.toContain("[...turns].reverse()")
    expect(streamSrc).toContain("scrollRafRef")
    expect(streamSrc).toContain("cancelAnimationFrame")
    const appSrc = readSrc("src/App.tsx")
    expect(appSrc).toContain("[openDock, setActiveCitationTarget]")
    expect(appSrc).not.toContain("[openDock, knowledge]")
    expect(appSrc).toContain("[openDock, setSelectedDeliverable]")
    expect(appSrc).not.toContain("[openDock, session.set]")
  })

  test("ChatTurnItem applies content-visibility containment to settled turns only, never streaming turns", () => {
    const store = createStreamingDeltaStore()
    const registry = new UiSlotRegistry()
    const baseProps = {
      streamingStore: store,
      busy: false,
      chatProcessMode: "concise" as const,
      skillsByName: new Map(),
      slotRegistry: registry,
      sharedSlotProps: {},
      onToggleCompact: () => {},
      onCopyTurnText: () => {},
      onRequestRewind: () => {},
      onRequestFork: () => {},
      onEditResend: () => {},
      onRegenerate: () => {},
      onContinueErrorTurn: () => {},
      onToggleFeedback: () => {},
      onToggleUsage: () => {},
      onDisablePlugin: () => {},
      onOpenWorkspaceFile: () => {},
      onOpenInApp: () => {},
      resolveRawFileUrl: (p: string) => p,
      onZoomImage: () => {},
      onPreviewDeliverable: () => {},
      turnSpacingClass: "mt-4",
      hasFollowingAssistant: false,
      precedingUserPrompt: "hello",
      inheritedContexts: [],
      isLatestAssistant: true,
      turnDeliverables: [],
      expandedCompact: false,
      copied: false,
      usageOpen: false,
    }

    const settledHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <ChatTurnItem {...baseProps} turn={{ id: "a-1", role: "assistant", text: "Done reply", streaming: false }} />
        </TooltipProvider>
      </I18nextProvider>,
    )
    const streamingHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <ChatTurnItem {...baseProps} turn={{ id: "a-2", role: "assistant", text: "Streaming...", streaming: true }} />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(settledHtml).toContain("ai4j-turn-settled")
    expect(streamingHtml).not.toContain("ai4j-turn-settled")
  })

  test("Design tokens and restrained micro-motion classes respect reduced-motion in both attribute and media query", () => {
    const tokensCss = readSrc("src/styles/tokens.css")
    const stylesCss = readSrc("src/styles.css")

    for (const tok of ["--ai4j-shadow-composer", "--ai4j-shadow-composer-focus", "--ai4j-surface-highlight", "--ai4j-ease-spring"]) {
      expect(tokensCss).toContain(tok)
    }
    expect(stylesCss).toContain(".ai4j-reveal-up")
    expect(stylesCss).toContain(".ai4j-collapse-in")
    expect(stylesCss).toContain(".ai4j-composer-shell")
    expect(stylesCss).toContain(".ai4j-turn-settled")
    expect(stylesCss).toContain("content-visibility: auto")
    expect(stylesCss).toMatch(/:root\[data-reduce-motion="true"\]\s+\.ai4j-reveal-up/)
    expect(stylesCss).toMatch(/:root\[data-reduce-motion="true"\]\s+\.ai4j-collapse-in/)
    expect(stylesCss).toMatch(/@media\s*\(prefers-reduced-motion:\s*reduce\)[\s\S]*\.ai4j-reveal-up[\s\S]*\.ai4j-collapse-in/)
  })
})
