import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { ComposerContextTray } from "../src/components/ai/ComposerContextTray"
import { DiffCommentPopover } from "../src/components/ai/DiffCommentPopover"
import { QuoteChipList } from "../src/components/ai/SelectionQuoteToolbar"
import { FloatingMiniComposer } from "../src/components/workbench/FloatingMiniComposer"
import { SidePanelHost, type SidePanelHostProps } from "../src/components/workbench/SidePanelHost"
import { SidePanelNewTabLauncher } from "../src/components/workbench/SidePanelNewTabLauncher"
import i18n from "../src/i18n"
import { buildSelectionQuoteText, formatFileLineChipLabel, formatQuoteTokenLabel, parseFileLineQuote } from "../src/lib/diffReviewBridge"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    await fn?.()
  }
})

function getReactProps(node: FakeNode): Record<string, unknown> {
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  return key ? (rec[key] as Record<string, unknown>) : {}
}

async function clickNode(el: FakeNode | null) {
  if (!el) throw new Error("Expected clickable element")
  await act(async () => { el.click() })
}

function makeStubClient() {
  return {
    resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
    listFileTree: async () => ({ entries: [] }),
    searchFiles: async () => [],
    getJobOutput: async () => ({ output: "ok" }),
  } as never
}

function makeSidePanelProps(overrides: Partial<SidePanelHostProps> = {}): SidePanelHostProps {
  return {
    open: true,
    activeTarget: "changes",
    onSelectTarget: () => {},
    onClose: () => {},
    width: 420,
    maxWidth: 1040,
    onResizeWidth: () => {},
    client: makeStubClient(),
    sessionId: "sess-1",
    connected: true,
    jobs: { jobs: [], runningCount: 0, totalCount: 0 },
    agents: null,
    deliverables: [],
    selectedDeliverable: null,
    onSelectDeliverable: () => {},
    previewFile: null,
    modifiedFiles: [],
    onOpenFile: () => {},
    workspaceName: "ai4j-sdk",
    workspacePath: "/ws/ai4j-sdk",
    onKillJob: () => {},
    onRefreshJobs: () => {},
    ...overrides,
  }
}

describe("Focus workspace, New Tab launcher, inline diff comment & file-line quote chips", () => {
  test("four-column coexistence: the overview stage lays chat and the Overview column out side by side", () => {
    // Regression: a column-direction stage stacks the 264px Overview column under the chat and collapses
    // the chat pane to 0px, so the wide 4-column layout only exists on paper.
    const appSrc = readFileSync(resolve(import.meta.dir, "../src/App.tsx"), "utf8")
    expect(appSrc).toContain('overviewLayout === "column" ? "flex-row" : "flex-col"')
    expect(appSrc).not.toContain('className="relative flex min-h-0 flex-1 flex-col overflow-hidden"')
  })

  test("quote model: review header round-trips into a compact file#line chip label", () => {
    const parsed = parseFileLineQuote("[Review ai4j-cli/src/main/java/HarnessCenterPeerRequestHandler.java#L344-L348]\n```java\nfoo\n```")
    expect(parsed).not.toBeNull()
    expect(parsed?.basename).toBe("HarnessCenterPeerRequestHandler.java")
    expect(parsed?.startLine).toBe(344)
    expect(parsed?.endLine).toBe(348)
    expect(formatFileLineChipLabel(parsed!)).toBe("HarnessCenterPeerRequestHandler.java#L344-348")

    expect(parseFileLineQuote("[Review src/App.tsx#L12 (diff -)]")?.side).toBe("deletions")
    expect(parseFileLineQuote("plain quote without header")).toBeNull()
    expect(parseFileLineQuote("[src/App.tsx]\nfoo")).toBeNull()

    expect(buildSelectionQuoteText({ filePath: "src/App.tsx", rawText: "const a = 1" })).toBe("[src/App.tsx]\nconst a = 1")
    expect(buildSelectionQuoteText({ filePath: "src/App.tsx", rawText: "const a = 1", range: { start: 9, end: 7 } }))
      .toBe("[Review src/App.tsx#L7-L9]\nconst a = 1")
  })

  test("composer quote token label: review quotes collapse to the compact file#line chip", () => {
    // Diff-review quotes reach the composer through insertQuoteToken, which is the only chip the user sees there.
    expect(formatQuoteTokenLabel("[Review src/HarnessCenterPeerRequestHandler.java#L344-L348]\n```java\nfoo\n```"))
      .toBe("HarnessCenterPeerRequestHandler.java#L344-348")
    expect(formatQuoteTokenLabel("[Review src/App.tsx#L12 (diff +)]\nReview note: tighten this")).toBe("App.tsx#L12")
    // Plain chat quotes keep the truncated single-line preview.
    expect(formatQuoteTokenLabel("a plain quote that is definitely longer than the preview budget"))
      .toBe("a plain quote that is defi ...")
    expect(formatQuoteTokenLabel("   ")).toBe("")
  })

  test("inline diff comment: disabled while empty, IME-safe, submits a formatted review quote", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const staticHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <DiffCommentPopover
            filePath="src/App.tsx" viewMode="code" selectedRange={{ start: 10, end: 12 }} content={"a\nb\nc\nd\ne\nf\ng\nh\ni\nj\nk\nl\n"}
            onSubmitToComposer={() => {}} onCancel={() => {}}
          />
        </I18nextProvider>,
      )
      expect(staticHtml).toContain('data-testid="diff-inline-comment"')
      expect(staticHtml).toContain("Leave a comment...")
      expect(staticHtml).toContain("Add Comment")
      expect(staticHtml).toContain("Cancel")
      // No duplicated code preview block and no bottom bar markup
      expect(staticHtml).not.toContain("<pre")

      const { container, root } = installTestDom(cleanups)
      const submitted: string[] = []
      let cancelled = 0
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <DiffCommentPopover
              filePath="src/App.tsx" viewMode="code" selectedRange={{ start: 10, end: 12 }} content={"a\nb\nc\nd\ne\nf\ng\nh\ni\nj\nk\nl\n"}
              onSubmitToComposer={(q) => submitted.push(q)} onCancel={() => { cancelled += 1 }}
            />
          </I18nextProvider>,
        )
      })
      const submitBtn = container.querySelector('[data-testid="diff-inline-comment-submit"]')!
      expect(getReactProps(submitBtn).disabled).toBe(true)

      const textarea = container.querySelector("textarea")!
      // IME composition must not submit
      await act(async () => { (getReactProps(textarea).onCompositionStart as () => void)() })
      await act(async () => {
        (getReactProps(textarea).onKeyDown as (e: unknown) => void)({ key: "Enter", shiftKey: false, nativeEvent: { isComposing: true }, preventDefault() {} })
      })
      expect(submitted).toEqual([])
      await act(async () => { (getReactProps(textarea).onCompositionEnd as () => void)() })

      await act(async () => {
        (getReactProps(textarea).onChange as (e: unknown) => void)({ target: { value: "please extract this" } })
      })
      expect(getReactProps(container.querySelector('[data-testid="diff-inline-comment-submit"]')!).disabled).toBe(false)

      await clickNode(container.querySelector('[data-testid="diff-inline-comment-submit"]'))
      expect(submitted.length).toBe(1)
      expect(submitted[0]).toContain("[Review src/App.tsx#L10-L12]")
      expect(submitted[0]).toContain("Review note: please extract this")
      expect(cancelled).toBe(1)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("composer chips render a compact file#line chip for review quotes", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const quote = { id: "q1", text: "[Review ai4j-cli/src/main/java/HarnessCenterPeerRequestHandler.java#L344-L348]\n```java\nfoo\n```" }
      const trayHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ComposerContextTray mentionedFiles={[]} quotes={[quote]} attachments={[]} onRemoveMentionedFile={() => {}} onRemoveQuote={() => {}} />
        </I18nextProvider>,
      )
      expect(trayHtml).toContain('data-testid="composer-file-line-quote-chip"')
      expect(trayHtml).toContain("HarnessCenterPeerRequestHandler.java")
      expect(trayHtml).toContain("#L344-L348")

      const chipHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <QuoteChipList quotes={[quote]} onRemove={() => {}} />
        </I18nextProvider>,
      )
      expect(chipHtml).toContain('data-testid="quote-file-line-chip"')
      expect(chipHtml).toContain("#L344-L348")

      const plainHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <QuoteChipList quotes={[{ id: "q2", text: "just some selected prose" }]} onRemove={() => {}} />
        </I18nextProvider>,
      )
      expect(plainHtml).not.toContain('data-testid="quote-file-line-chip"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("New Tab launcher: search filters tools, tool click selects a target, URL opens preview", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const { container, root } = installTestDom(cleanups)
      const selected: string[] = []
      const previews: string[] = []
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SidePanelNewTabLauncher
              tools={[
                { target: "changes", label: "Review Changes", icon: () => null },
                { target: "files", label: "Workspace Files", icon: () => null },
              ]}
              onSelectTarget={(tgt) => selected.push(tgt)}
              onOpenFile={() => {}}
              onOpenInLivePreview={(raw) => previews.push(raw)}
              runningSubagents={2}
              runningJobs={1}
              modifiedFiles={[{ path: "src/App.tsx", added: 12, removed: 4 }]}
            />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="side-panel-launcher-tool-changes"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-launcher-tool-files"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-launcher-subagents"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-launcher-jobs"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-launcher-file"]')).not.toBeNull()

      await clickNode(container.querySelector('[data-testid="side-panel-launcher-tool-files"]'))
      expect(selected).toEqual(["files"])

      const input = container.querySelector('[data-testid="side-panel-launcher-search"]')!
      await act(async () => { (getReactProps(input).onChange as (e: unknown) => void)({ target: { value: "Review" } }) })
      expect(container.querySelector('[data-testid="side-panel-launcher-tool-files"]')).toBeNull()
      expect(container.querySelector('[data-testid="side-panel-launcher-tool-changes"]')).not.toBeNull()

      await act(async () => { (getReactProps(input).onChange as (e: unknown) => void)({ target: { value: "http://127.0.0.1:4173" } }) })
      expect(container.querySelector('[data-testid="side-panel-launcher-open-url"]')).not.toBeNull()
      await clickNode(container.querySelector('[data-testid="side-panel-launcher-open-url"]'))
      expect(previews).toEqual(["http://127.0.0.1:4173"])
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("floating mini composer: IME-safe Enter send, restore button, running badge", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const { container, root } = installTestDom(cleanups)
      const sent: string[] = []
      let restored = 0
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <FloatingMiniComposer runningCount={3} onSend={(text) => sent.push(text)} onRestore={() => { restored += 1 }} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="floating-mini-composer"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="floating-mini-composer-running"]')?.textContent).toContain("3 tasks running")

      const input = container.querySelector('[data-testid="floating-mini-composer-input"]')!
      await act(async () => { (getReactProps(input).onCompositionStart as () => void)() })
      await act(async () => {
        (getReactProps(input).onKeyDown as (e: unknown) => void)({ key: "Enter", shiftKey: false, nativeEvent: { isComposing: true }, preventDefault() {} })
      })
      expect(sent).toEqual([])
      await act(async () => { (getReactProps(input).onCompositionEnd as () => void)() })

      await act(async () => { (getReactProps(input).onChange as (e: unknown) => void)({ target: { value: "  ship it  " } }) })
      await act(async () => {
        (getReactProps(input).onKeyDown as (e: unknown) => void)({ key: "Enter", shiftKey: false, nativeEvent: { isComposing: false }, preventDefault() {} })
      })
      expect(sent).toEqual(["ship it"])

      await clickNode(container.querySelector('[data-testid="floating-mini-composer-restore"]'))
      expect(restored).toBe(1)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("SidePanelHost focus mode drops the dark backdrop, mounts the mini composer, and opens the New Tab launcher", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const sent: string[] = []
      const focusHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SidePanelHost {...makeSidePanelProps({ wide: true, canExpandWide: true, wideWidth: 616, isOverlay: false, onSendFromFocus: (txt) => sent.push(txt) })} />
        </I18nextProvider>,
      )
      expect(focusHtml).toContain('data-side-panel-focus="true"')
      expect(focusHtml).not.toContain('data-side-panel-backdrop="true"')
      expect(focusHtml).toContain('data-testid="floating-mini-composer"')
      expect(focusHtml).toContain('data-testid="side-panel-new-tab-btn"')

      const inlineHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SidePanelHost {...makeSidePanelProps({ wide: false, canExpandWide: true, isOverlay: false })} />
        </I18nextProvider>,
      )
      expect(inlineHtml).toContain('data-side-panel-focus="false"')
      expect(inlineHtml).not.toContain('data-testid="floating-mini-composer"')

      const { container, root } = installTestDom(cleanups)
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SidePanelHost {...makeSidePanelProps({ wide: true, canExpandWide: true, wideWidth: 616, isOverlay: false, onSendFromFocus: (txt) => sent.push(txt) })} />
          </I18nextProvider>,
        )
      })
      expect(container.querySelector('[data-testid="side-panel-new-tab-launcher"]')).toBeNull()
      await clickNode(container.querySelector('[data-testid="side-panel-new-tab-btn"]'))
      expect(container.querySelector('[data-testid="side-panel-new-tab-launcher"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-launcher-search"]')).not.toBeNull()
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("F-01: focus mode traps Tab inside one dialog that contains the panel and the floating mini composer", async () => {
    // Regression: role=dialog/aria-modal + the Tab trap lived on <aside> while the mini composer was a sibling,
    // so Tab from the composer input jumped back into the panel header and the next Enter exited focus mode
    // and silently discarded the typed prompt.
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const sent: string[] = []
      const wideChanges: boolean[] = []
      const { container, root, doc } = installTestDom(cleanups)
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <SidePanelHost {...makeSidePanelProps({ wide: true, canExpandWide: true, wideWidth: 616, isOverlay: false, onSendFromFocus: (txt) => sent.push(txt), onWideChange: (w) => wideChanges.push(w) })} />
          </I18nextProvider>,
        )
      })

      const dialog = container.querySelector('[data-testid="side-panel-focus-dialog"]')
      const panel = container.querySelector('[data-testid="side-panel-host"]')
      const composer = container.querySelector('[data-testid="floating-mini-composer"]')
      const input = container.querySelector('[data-testid="floating-mini-composer-input"]')
      expect(dialog).not.toBeNull()
      expect(panel).not.toBeNull()
      expect(composer).not.toBeNull()
      expect(input).not.toBeNull()
      // One dialog box owns the modal semantics and encloses both the panel and the mini composer.
      expect(dialog!.getAttribute("role")).toBe("dialog")
      expect(dialog!.getAttribute("aria-modal")).toBe("true")
      expect(dialog!.contains(panel)).toBe(true)
      expect(dialog!.contains(composer)).toBe(true)
      expect(panel!.getAttribute("aria-modal")).toBeNull()

      // Tab from the composer input must stay inside that dialog, never fall back into the panel header.
      input!.focus()
      expect(doc.activeElement).toBe(input)
      await act(async () => { doc.dispatchEvent({ type: "keydown", key: "Tab", shiftKey: false, preventDefault() {} }) })
      const afterTab = doc.activeElement
      expect(afterTab).not.toBeNull()
      expect(dialog!.contains(afterTab)).toBe(true)
      expect(afterTab === panel || panel!.contains(afterTab)).toBe(false)

      await act(async () => { doc.dispatchEvent({ type: "keydown", key: "Tab", shiftKey: true, preventDefault() {} }) })
      const afterShiftTab = doc.activeElement
      expect(dialog!.contains(afterShiftTab)).toBe(true)
      expect(afterShiftTab === panel || panel!.contains(afterShiftTab)).toBe(false)

      // The composer is still mounted and still owns the typed prompt, and Enter sends instead of exiting focus mode.
      const liveInput = container.querySelector('[data-testid="floating-mini-composer-input"]')!
      expect(liveInput).not.toBeNull()
      await act(async () => { (getReactProps(liveInput).onChange as (e: unknown) => void)({ target: { value: "keep steering while I review" } }) })
      await act(async () => {
        (getReactProps(container.querySelector('[data-testid="floating-mini-composer-input"]')!).onKeyDown as (e: unknown) => void)({ key: "Enter", shiftKey: false, nativeEvent: { isComposing: false }, preventDefault() {} })
      })
      expect(sent).toEqual(["keep steering while I review"])
      expect(wideChanges).toEqual([])
      expect(container.querySelector('[data-testid="floating-mini-composer"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="side-panel-host"]')?.getAttribute("data-side-panel-focus")).toBe("true")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})