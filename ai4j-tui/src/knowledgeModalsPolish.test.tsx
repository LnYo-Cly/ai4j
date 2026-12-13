import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { createRoot, createSignal } from "solid-js"
import { App } from "./App.js"
import type { KnowledgeCitationItem } from "./client/knowledgeClient.js"
import { Composer } from "./components/Composer.js"
import { KnowledgeV2Modals } from "./components/KnowledgeMcpModal.js"
import {
  applyHashMentionSelectionWithCursor,
  extractActiveHashMention,
  filterDatasetsForHashMention,
} from "./components/KnowledgeMentionPopup.js"
import { KnowledgeModal } from "./components/KnowledgeModal.js"
import { KnowledgeV3Modals } from "./components/KnowledgeModelsModal.js"
import { makeFakeAppHarness } from "./knowledgeTestHarness.js"
import { createDemoKnowledgeClient, createTuiKnowledgeController } from "./lib/kbState.js"
import { createDemoKnowledgeV2Client } from "./lib/kbV2Client.js"
import { createDemoKnowledgeV3Client, type KnowledgeV3ApiClient } from "./lib/kbV3Client.js"
import { BUILTIN_THEMES } from "./theme/themes.js"
import type { ChatTurn } from "./data/demoSession.js"
import { appendMissingCitationsToExport } from "./utils/sessionHelpers.js"

function deferred<T>() {
  let resolveFn!: (value: T) => void
  let rejectFn!: (err: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolveFn = res
    rejectFn = rej
  })
  return { promise, resolve: resolveFn, reject: rejectFn }
}

describe("Wave 2 W2-4: Modal Mutual Exclusion, # Mention Noise Suppression & Citation Expansion/Export", () => {
  test("PC-1: strict 6-modal mutual exclusion & V3 monotonic async sequence guards", async () => {
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const v2Demo = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const baseV3 = createDemoKnowledgeV3Client({ getDatasets: () => datasets, stepDelayMs: 0 })

    const estSlow = deferred<Awaited<ReturnType<KnowledgeV3ApiClient["estimateWikiCompile"]>>>()
    const estFast = deferred<Awaited<ReturnType<KnowledgeV3ApiClient["estimateWikiCompile"]>>>()
    let estCall = 0
    const discSlow = deferred<Awaited<ReturnType<KnowledgeV3ApiClient["discoverModels"]>>>()
    const discFast = deferred<Awaited<ReturnType<KnowledgeV3ApiClient["discoverModels"]>>>()
    let discCall = 0
    const mirrorSlow = deferred<Awaited<ReturnType<KnowledgeV3ApiClient["syncWikiMirror"]>>>()

    const v3Client: KnowledgeV3ApiClient = {
      ...baseV3,
      estimateWikiCompile: () => (++estCall === 1 ? estSlow.promise : estFast.promise),
      discoverModels: () => (++discCall === 1 ? discSlow.promise : discFast.promise),
      syncWikiMirror: () => mirrorSlow.promise,
    }

    const mcpCfg = await v2Demo.getMcpConfig({ sessionId: "s1" })
    const distillPrev = await v2Demo.previewDistill({
      datasetId: "project-docs",
      turns: [{ role: "user", content: "Q" }, { role: "assistant", content: "A" }],
    })
    const wikiIdx = await baseV3.getWikiIndex("project-docs")
    const baseEst = await baseV3.estimateWikiCompile("project-docs", true)
    const baseDisc = await baseV3.discoverModels()

    await createRoot(async (dispose) => {
      try {
        const [ws] = createSignal(process.cwd())
        const [sid] = createSignal<string | null>("s1")
        const [, setTurns] = createSignal<ChatTurn[]>([])
        const { client } = makeFakeAppHarness(kbClient)
        const ctrl = createTuiKnowledgeController({
          client,
          v2Client: v2Demo,
          v3Client,
          workspacePath: ws,
          sessionId: sid,
          setTurns,
          showToast: () => {},
          setLastNotice: () => {},
        })

        const openCount = () =>
          [
            ctrl.modalOpen(),
            ctrl.v2.tuneOpen(),
            ctrl.v2.distillOpen(),
            ctrl.v2.mcpOpen(),
            ctrl.v3.wikiOpen(),
            ctrl.v3.modelsOpen(),
          ].filter(Boolean).length

        // Opening each of the 6 Knowledge modals strictly closes any previously open modal
        ctrl.openModal()
        expect(openCount()).toBe(1)
        expect(ctrl.modalOpen()).toBe(true)

        ctrl.v2.openMcpModal(mcpCfg)
        expect(openCount()).toBe(1)
        expect(ctrl.modalOpen()).toBe(false)
        expect(ctrl.v2.mcpOpen()).toBe(true)

        ctrl.v2.openDistillModal({ dataset: datasets[1], preview: distillPrev })
        expect(openCount()).toBe(1)
        expect(ctrl.v2.mcpOpen()).toBe(false)
        expect(ctrl.v2.distillOpen()).toBe(true)

        ctrl.v2.openTuneModal({ dataset: datasets[1], mode: "FAST_RETRIEVAL", useLlmJudge: false, generateQa: false })
        expect(openCount()).toBe(1)
        expect(ctrl.v2.distillOpen()).toBe(false)
        expect(ctrl.v2.tuneOpen()).toBe(true)

        await ctrl.v3.openWikiModal({ dataset: datasets[1], index: wikiIdx })
        expect(openCount()).toBe(1)
        expect(ctrl.v2.tuneOpen()).toBe(false)
        expect(ctrl.v3.wikiOpen()).toBe(true)

        // Stale Wiki estimate response MUST NOT overwrite newer estimate
        const pSlow = ctrl.v3.requestWikiCompileEstimate(true)
        const pFast = ctrl.v3.requestWikiCompileEstimate(false)
        estFast.resolve({
          ...baseEst, incremental: false, totalDocs: 12, docsToProcess: 12, docsSkipped: 0, estimatedLlmCalls: 12,
        })
        await pFast
        expect(ctrl.v3.wikiState()?.estimate?.docsToProcess).toBe(12)
        expect(ctrl.v3.wikiState()?.incremental).toBe(false)

        estSlow.resolve({
          ...baseEst, incremental: true, totalDocs: 12, docsToProcess: 2, docsSkipped: 10, estimatedLlmCalls: 2,
        })
        await pSlow
        expect(ctrl.v3.wikiState()?.estimate?.docsToProcess).toBe(12)
        expect(ctrl.v3.wikiState()?.incremental).toBe(false)

        // Opening Models modal closes Wiki modal & invalidates in-flight mirror sync
        const pMirror = ctrl.v3.triggerWikiMirrorSync()
        void ctrl.v3.openModelsModal(baseDisc)
        expect(openCount()).toBe(1)
        expect(ctrl.v3.wikiOpen()).toBe(false)
        expect(ctrl.v3.modelsOpen()).toBe(true)
        mirrorSlow.resolve({
          datasetId: "project-docs", mirrorDir: "/vault/wiki", sentinelPath: "/vault/wiki/.ai4j-wiki-managed",
          pulledHumanEdits: [], pushedPages: ["a"], wikiRevision: 9, managedStoreUpdated: true,
        })
        await pMirror
        expect(ctrl.v3.wikiOpen()).toBe(false)

        // Stale refreshModels response MUST NOT overwrite newer refreshModels response
        const mSlow = ctrl.v3.refreshModels()
        const mFast = ctrl.v3.refreshModels()
        discFast.resolve({
          ...baseDisc,
          current: { ...baseDisc.current, embedding: { ...baseDisc.current.embedding, provider: "ollama", model: "bge-m3" } },
        })
        await mFast
        expect(ctrl.v3.modelsState()?.discovered?.current.embedding.model).toBe("bge-m3")
        discSlow.resolve({
          ...baseDisc,
          current: { ...baseDisc.current, embedding: { ...baseDisc.current.embedding, provider: "openai", model: "stale-model" } },
        })
        await mSlow
        expect(ctrl.v3.modelsState()?.discovered?.current.embedding.model).toBe("bge-m3")
      } finally {
        dispose()
      }
    })

    // Live testRender positive control: opening a second Knowledge modal closes the first with zero key stealing
    const copiedMcp: string[] = []
    const syncedOnFirst: string[] = []
    let liveCtrl!: ReturnType<typeof createTuiKnowledgeController>
    const modalStackSetup = await testRender(
      () => {
        const [ws] = createSignal(process.cwd())
        const [sid] = createSignal<string | null>("s1")
        const [, setTurns] = createSignal<ChatTurn[]>([])
        const { client } = makeFakeAppHarness(kbClient)
        liveCtrl = createTuiKnowledgeController({
          client,
          v2Client: v2Demo,
          v3Client: baseV3,
          workspacePath: ws,
          sessionId: sid,
          setTurns,
          onCopyClipboard: async (text) => {
            copiedMcp.push(text)
            return { ok: true, command: "mock", chars: text.length }
          },
          showToast: () => {},
          setLastNotice: () => {},
        })
        return (
          <box width="100%" height="100%">
            <KnowledgeModal
              open={liveCtrl.modalOpen()}
              theme={BUILTIN_THEMES[0]}
              datasets={datasets}
              mountedDatasetIds={[]}
              retrievalMode="TOOL_AUTO"
              onToggleMount={async () => {}}
              onSyncDataset={async (id) => { syncedOnFirst.push(id); return id }}
              onSearch={(q) => kbClient.search({ query: q })}
              onInsertCitation={() => {}}
              onClose={() => liveCtrl.closeModal()}
            />
            <KnowledgeV2Modals theme={BUILTIN_THEMES[0]} v2={liveCtrl.v2} />
            <KnowledgeV3Modals theme={BUILTIN_THEMES[0]} v3={liveCtrl.v3} />
          </box>
        )
      },
      { width: 112, height: 30 },
    )
    await Bun.sleep(30)
    liveCtrl.openModal()
    await Bun.sleep(30)
    await modalStackSetup.renderOnce()
    expect(modalStackSetup.captureCharFrame()).toContain("Personal / 个人")

    // Open MCP modal while KnowledgeModal is still open -> KnowledgeModal MUST close immediately
    liveCtrl.v2.openMcpModal(mcpCfg)
    await Bun.sleep(30)
    await modalStackSetup.renderOnce()
    const mcpOnlyFrame = modalStackSetup.captureCharFrame()
    expect(liveCtrl.modalOpen()).toBe(false)
    expect(liveCtrl.v2.mcpOpen()).toBe(true)
    expect(mcpOnlyFrame).toContain("Knowledge MCP Server")
    expect(mcpOnlyFrame).not.toContain("Personal / 个人")

    // Keys go ONLY to MCP modal (no key stealing by closed KnowledgeModal)
    modalStackSetup.mockInput.pressKey("r")
    modalStackSetup.mockInput.pressKey("c")
    await Bun.sleep(30)
    expect(syncedOnFirst).toEqual([])
    expect(copiedMcp.length).toBe(1)

    // Single Esc closes MCP modal leaving 0 Knowledge modals open
    modalStackSetup.mockInput.pressEscape()
    await Bun.sleep(30)
    expect(liveCtrl.anyModalOpen()).toBe(false)
    modalStackSetup.renderer.destroy()
  })

  test("PC-2: # mention ignores scope, suppresses blocking #TODO/#123 popup without hijacking Esc/history, and inserts mid-text cleanly", async () => {
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()

    // Scope field MUST NOT match (no dataset id/name contains "workspace" or "remote")
    expect(filterDatasetsForHashMention(datasets, "workspace")).toEqual([])
    expect(filterDatasetsForHashMention(datasets, "remote")).toEqual([])
    expect(filterDatasetsForHashMention(datasets, "TODO")).toEqual([])
    expect(filterDatasetsForHashMention(datasets, "123")).toEqual([])
    expect(filterDatasetsForHashMention(datasets, "arch").map((d) => d.id)).toEqual(["project-docs"])

    // Cursor-aware mid-text extraction & replacement preserves trailing text
    const midDraft = "compare #proj with architecture"
    const mention = extractActiveHashMention(midDraft, 13)
    expect(mention).toEqual({ query: "proj", startIdx: 8 })
    const applied = applyHashMentionSelectionWithCursor(midDraft, mention!, datasets[1], 13)
    expect(applied.text).toBe("compare #project-docs with architecture")
    expect(applied.cursorIdx).toBe("compare #project-docs ".length)

    // Live Composer testRender positive control
    const submitted: string[] = []
    const mountedIds: string[] = []
    let lastPopupOpen = false
    const setup = await testRender(
      () => (
        <Composer
          theme={BUILTIN_THEMES[0]}
          mode="standard"
          model="gpt-4o"
          provider="openai"
          focused={true}
          busy={false}
          knowledgeDatasets={datasets}
          mountedKnowledgeIds={mountedIds}
          onPopupOpenChange={(open) => { lastPopupOpen = open }}
          onSelectKnowledgeDataset={(ds) => mountedIds.push(ds.id)}
          onSubmit={(val) => submitted.push(val)}
        />
      ),
      { width: 100, height: 18 },
    )
    await Bun.sleep(40)

    // Seed 1 prompt into Composer input history
    setup.mockInput.typeText("previous history item")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    expect(submitted).toEqual(["previous history item"])

    // Type #TODO -> MUST NOT open popup or block ArrowUp history
    setup.mockInput.typeText("#TODO")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(lastPopupOpen).toBe(false)
    expect(setup.captureCharFrame()).not.toContain("# Knowledge Base")
    expect(setup.captureCharFrame()).not.toContain("No matching knowledge dataset")

    setup.mockInput.pressArrow("up")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("previous history item")

    // Return to live draft, submit to clear, and verify #123 also suppresses popup
    setup.mockInput.pressArrow("down")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    setup.mockInput.typeText("#123")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(lastPopupOpen).toBe(false)
    expect(setup.captureCharFrame()).not.toContain("# Knowledge Base")

    // Clear and test mid-line cursor insertion: "ask  please" -> move left 7 -> type "#proj" -> Enter
    setup.mockInput.pressEnter()
    await Bun.sleep(20)
    setup.mockInput.typeText("ask  please")
    await Bun.sleep(20)
    for (let i = 0; i < 7; i++) setup.mockInput.pressArrow("left")
    await Bun.sleep(25)
    setup.mockInput.typeText("#proj")
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(lastPopupOpen).toBe(true)
    expect(setup.captureCharFrame()).toContain("# Knowledge Base")
    expect(setup.captureCharFrame()).toContain("Architecture Docs")

    setup.mockInput.pressEnter()
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(mountedIds).toEqual(["project-docs"])
    expect(setup.captureCharFrame()).toContain("ask #project-docs please")
    setup.renderer.destroy()
  })

  test("MessageStream Ctrl+O expands citation snippet/sourcePath & >6 overflow (+N more), and /export preserves full citations", async () => {
    const kbClient = createDemoKnowledgeClient()
    const { client, emit } = makeFakeAppHarness(kbClient)
    const exportedFiles: Array<{ filename: string; content: string }> = []
    const setup = await testRender(
      () => (
        <App
          client={client}
          onExportFile={async (filename, content) => {
            exportedFiles.push({ filename, content })
            return `/tmp/${filename}`
          }}
        />
      ),
      { width: 130, height: 42 },
    )
    await Bun.sleep(60)

    const citations: KnowledgeCitationItem[] = Array.from({ length: 8 }, (_, idx) => ({
      citationId: `S${idx + 1}`,
      datasetId: "project-docs",
      datasetName: "Architecture Docs",
      documentId: `doc-${idx + 1}`,
      chunkId: `chunk-${idx + 1}`,
      sourceName: `guide-${idx + 1}.md`,
      sourcePath: `docs/architecture/guide-${idx + 1}.md`,
      sectionTitle: `Sec ${idx + 1}`,
      score: 0.95 - idx * 0.03,
      snippet: `Detailed snippet evidence number ${idx + 1} for verification.`,
    }))

    emit("turn.started", { turnId: "t-cit", input: "Explain all 8 sources" })
    emit("assistant.delta", { turnId: "t-cit", delta: "Summary citing [S1] through [S8]." })
    emit("knowledge.citations", { sessionId: "sess-kb-1", turnId: "t-cit", citations })
    emit("turn.completed", { turnId: "t-cit", output: "Summary citing [S1] through [S8].", durationMs: 120 })
    await Bun.sleep(80)
    await setup.renderOnce()

    const collapsed = setup.captureCharFrame()
    expect(collapsed).toContain("[S1]")
    expect(collapsed).toContain("+2 more")
    expect(collapsed).not.toContain("docs/architecture/guide-1.md")
    expect(collapsed).not.toContain("Detailed snippet evidence number 1")

    // Ctrl+O expands full citations with sourcePath and snippet
    setup.mockInput.pressKey("o", { ctrl: true })
    await Bun.sleep(60)
    await setup.renderOnce()
    const expanded = setup.captureCharFrame()
    expect(expanded).toContain("docs/architecture/guide-1.md")
    expect(expanded).toContain("Detailed snippet evidence number 1")
    expect(expanded).toContain("[S8]")
    expect(expanded).not.toContain("+2 more")

    // /export preserves ALL 8 citations including sourcePath and snippet
    setup.mockInput.typeText("/export")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(80)
    expect(exportedFiles.length).toBe(1)
    expect(exportedFiles[0].content).toContain("### Sources")
    expect(exportedFiles[0].content).toContain("**[S1]**")
    expect(exportedFiles[0].content).toContain("**[S8]**")
    expect(exportedFiles[0].content).toContain("docs/architecture/guide-8.md")
    expect(exportedFiles[0].content).toContain("Detailed snippet evidence number 8")
    setup.renderer.destroy()

    // Server-export fallback helper also preserves missing citations
    const patched = appendMissingCitationsToExport("# Server Export\n\nBody\n", [
      { id: "a-1", role: "assistant", timestamp: "12:00", text: "Body", citations },
    ])
    expect(patched).toContain("## Knowledge Sources")
    expect(patched).toContain("**[S8]**")
  })
})
