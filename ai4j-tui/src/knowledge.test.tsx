import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { App } from "./App.js"
import {
  HttpKnowledgeClient,
  type KnowledgeApiClient,
  type KnowledgeDatasetView,
  type KnowledgeProgressEvent,
  type KnowledgeSearchResponse,
  type KnowledgeSessionMount,
} from "./client/knowledgeClient.js"
import { extractActiveHashMention } from "./components/KnowledgeMentionPopup.js"
import { KnowledgeModal } from "./components/KnowledgeModal.js"
import { makeFakeAppHarness, makeFakeKnowledgeHttpFetch } from "./knowledgeTestHarness.js"
import {
  executeKbCommand,
  formatInlineProgressBar,
  formatPipelineChain,
  formatTopBarKbBadge,
  parseKbCommand,
  type KbProgressState,
} from "./lib/kbCommands.js"
import { sliceSlidingWindow } from "./lib/kbFormat.js"
import { createDemoKnowledgeClient } from "./lib/kbState.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

describe("Slice 4: OpenTUI Knowledge Base CLI, Dual-Pane Modal, # Autocomplete & Citations", () => {
  test("HttpKnowledgeClient handles /api/knowledge REST endpoints and SSE progress/done/error streams", async () => {
    const { calls, fakeFetch } = makeFakeKnowledgeHttpFetch()
    const client = new HttpKnowledgeClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:4096", workspace: "/repo", token: "tok-1" }),
      fetchImpl: fakeFetch,
    })

    const ds = await client.listDatasets()
    expect(ds.length).toBe(1)
    expect(ds[0].id).toBe("kb-1")

    const events: KnowledgeProgressEvent[] = []
    const syncRes = await client.syncDataset("kb-1", (ev) => events.push(ev))
    expect(events.length).toBe(1)
    expect(events[0].currentItem).toBe("a.md")
    expect(syncRes.indexedCount).toBe(2)

    await expect(client.syncDataset("bad-sse")).rejects.toThrow("Disk full")

    const mount = await client.setSessionMount("sess-1", ["kb-1"], "PRE_RETRIEVE")
    expect(mount.mountedDatasetIds).toEqual(["kb-1"])
    expect(mount.retrievalMode).toBe("PRE_RETRIEVE")
    expect(calls.some((c) => c.url.includes("/api/knowledge/sessions/sess-1/mount"))).toBe(true)
  })

  test("/kb command parser & executor cover all subcommands and negative error/read-only cases", async () => {
    expect(parseKbCommand("/kb")).toEqual({ kind: "open" })
    expect(parseKbCommand("/kb use project-docs")).toEqual({ kind: "use", datasetRefs: ["project-docs"] })
    expect(parseKbCommand("/kb off")).toEqual({ kind: "off", datasetRef: undefined })
    expect(parseKbCommand('/kb add "docs/my guide.md" --dataset personal-notes --preset tech-doc')).toEqual({
      kind: "add",
      path: "docs/my guide.md",
      datasetRef: "personal-notes",
      preset: "TECH_DOC",
    })
    expect(parseKbCommand("/kb sync project-docs")).toEqual({ kind: "sync", datasetRef: "project-docs" })
    expect(parseKbCommand("/kb search hybrid fusion --top-k 4")).toEqual({
      kind: "search",
      query: "hybrid fusion",
      datasetRef: undefined,
      topK: 4,
    })
    expect(parseKbCommand("/kb status")).toEqual({ kind: "status" })
    expect(parseKbCommand("/kb unknown")?.kind).toBe("error")
    expect(parseKbCommand("/kb add ./a.md --preset bad-one")?.kind).toBe("error")

    const demoClient = createDemoKnowledgeClient()
    const datasets = await demoClient.listDatasets()
    let mount: KnowledgeSessionMount = await demoClient.getSessionMount("s1")

    // Negative #1a: /kb use <non-existent ID>
    const badUse = await executeKbCommand(parseKbCommand("/kb use nonexistent-ds")!, {
      client: demoClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
    })
    expect(badUse.ok).toBe(false)
    expect(badUse.message).toContain("not found")

    // Negative #1b: /kb add <non-existent path>
    const badAdd = await executeKbCommand(parseKbCommand("/kb add ./definitely-does-not-exist-xyz.md")!, {
      client: demoClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
    })
    expect(badAdd.ok).toBe(false)
    expect(badAdd.message).toContain("Path not found")

    // Positive mount & status
    const okUse = await executeKbCommand(parseKbCommand("/kb use project-docs")!, {
      client: demoClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
    })
    expect(okUse.ok).toBe(true)
    mount = okUse.mount!
    expect(mount.mountedDatasetIds).toEqual(["project-docs"])
    expect(formatTopBarKbBadge(datasets, mount.mountedDatasetIds)).toBe("[KB: Architecture Docs (1)]")

    const statusRes = await executeKbCommand(parseKbCommand("/kb status")!, {
      client: demoClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
    })
    expect(statusRes.ok).toBe(true)
    expect(statusRes.message).toContain("Architecture Docs")
    expect(statusRes.message).toContain("HYBRID")

    // Negative #3: read-only remote dataset blocks both /kb add and /kb sync
    const tmpDir = mkdtempSync(join(tmpdir(), "ai4j-tui-kb-test-"))
    try {
      const sampleFile = join(tmpDir, "spec.md")
      writeFileSync(sampleFile, "# Spec\nHello RAG", "utf8")

      const roAdd = await executeKbCommand(
        parseKbCommand(`/kb add "${sampleFile}" --dataset corp-wiki`)!,
        { client: demoClient, workspacePath: tmpDir, sessionId: "s1", datasets, mount },
      )
      expect(roAdd.ok).toBe(false)
      expect(roAdd.message.toLowerCase()).toContain("read-only")

      const roSync = await executeKbCommand(parseKbCommand("/kb sync corp-wiki")!, {
        client: demoClient,
        workspacePath: tmpDir,
        sessionId: "s1",
        datasets,
        mount,
      })
      expect(roSync.ok).toBe(false)
      expect(roSync.message.toLowerCase()).toContain("read-only")

      // Positive /kb add on writable dataset emits inline single-line progress bar states
      const seenProgress: KbProgressState[] = []
      const okAdd = await executeKbCommand(
        parseKbCommand(`/kb add "${sampleFile}" --dataset personal-notes`)!,
        {
          client: demoClient,
          workspacePath: tmpDir,
          sessionId: "s1",
          datasets,
          mount,
          onProgress: (p) => {
            if (p) seenProgress.push(p)
          },
        },
      )
      expect(okAdd.ok).toBe(true)
      expect(seenProgress.length).toBeGreaterThan(0)
      expect(formatInlineProgressBar(seenProgress[0])).toContain("[KB add] Personal Notes")
    } finally {
      rmSync(tmpDir, { recursive: true, force: true })
    }

    // Pipeline & Search hit formatting
    expect(formatPipelineChain(datasets[0])).toContain("Routing → LocalBM25")
    expect(formatPipelineChain(datasets[1])).toContain("ParentChild → Hybrid(Vec+BM25) → Rerank")
    const searchRes = await executeKbCommand(parseKbCommand("/kb search atomic swap")!, {
      client: demoClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
    })
    expect(searchRes.ok).toBe(true)
    expect(searchRes.lines?.[0]).toBe("[0.91 | Vec / BM25] rag-pipeline.md#Hybrid Retrieval")
  })

  test("extractActiveHashMention protects Markdown '# Heading' while completing '#query'", () => {
    // Negative #2: `# ` followed by space & Markdown headings MUST NEVER trigger
    expect(extractActiveHashMention("# ")).toBeNull()
    expect(extractActiveHashMention("# Heading")).toBeNull()
    expect(extractActiveHashMention("## Subheading")).toBeNull()
    expect(extractActiveHashMention("### H3")).toBeNull()
    expect(extractActiveHashMention("write # Heading")).toBeNull()
    expect(extractActiveHashMention("foo#bar")).toBeNull()

    // Positive triggers
    expect(extractActiveHashMention("#")).toEqual({ query: "", startIdx: 0 })
    expect(extractActiveHashMention("#proj")).toEqual({ query: "proj", startIdx: 0 })
    expect(extractActiveHashMention("explain #arch")).toEqual({ query: "arch", startIdx: 8 })
    expect(extractActiveHashMention("# Heading\nask #notes")).toEqual({ query: "notes", startIdx: 14 })
  })

  test("KnowledgeModal supports grouped panes, j/k nav, Space mount, read-only r guard, / inline search, Enter insert, and light theme", async () => {
    const demoClient = createDemoKnowledgeClient()
    const datasets = await demoClient.listDatasets()
    let mounted: string[] = []
    const syncedIds: string[] = []
    let insertedCitation = ""
    let closed = false

    const lightTheme = BUILTIN_THEMES.find((t) => t.variant === "light") ?? BUILTIN_THEMES[0]
    const setup = await testRender(
      () => (
        <KnowledgeModal
          open={true}
          theme={lightTheme}
          datasets={datasets}
          mountedDatasetIds={mounted}
          retrievalMode="TOOL_AUTO"
          onLoadDocuments={(id) => demoClient.listDocuments(id)}
          onToggleMount={async (id) => {
            mounted = mounted.includes(id) ? mounted.filter((x) => x !== id) : [...mounted, id]
          }}
          onSyncDataset={async (id) => {
            syncedIds.push(id)
            return `Synced ${id}`
          }}
          onSearch={(q, ids) => demoClient.search({ query: q, datasetIds: ids })}
          onInsertCitation={(text) => {
            insertedCitation = text
          }}
          onClose={() => {
            closed = true
          }}
        />
      ),
      { width: 118, height: 34 },
    )
    await Bun.sleep(40)
    await setup.renderOnce()
    const f1 = setup.captureCharFrame()
    expect(f1).toContain("Knowledge Base")
    expect(f1).toContain("Personal / 个人")
    expect(f1).toContain("Workspace / 项目")
    expect(f1).toContain("Remote Shared / 远端共享")
    expect(f1).toContain("↻ 2")
    expect(f1).toContain("🔒")
    expect(f1).toContain("Routing → LocalBM25")

    // j -> Architecture Docs, Space -> mount, r -> sync
    setup.mockInput.pressKey("j")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("ParentChild → Hybrid(Vec+BM25) → Rerank")

    setup.mockInput.pressKey(" ")
    await Bun.sleep(30)
    expect(mounted).toEqual(["project-docs"])

    setup.mockInput.pressKey("r")
    await Bun.sleep(30)
    expect(syncedIds).toEqual(["project-docs"])

    // j -> Enterprise Shared Wiki (read-only remote), r -> blocked with clear read-only message!
    setup.mockInput.pressKey("j")
    await Bun.sleep(30)
    setup.mockInput.pressKey("r")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(syncedIds).toEqual(["project-docs"])
    expect(setup.captureCharFrame().toLowerCase()).toContain("read-only")

    // `/` -> inline search -> query + Enter -> hit rendered -> Enter inserts citation back into composer!
    setup.mockInput.pressKey("/")
    await Bun.sleep(30)
    setup.mockInput.typeText("hybrid")
    await Bun.sleep(30)
    setup.mockInput.pressEnter()
    await Bun.sleep(50)
    await setup.renderOnce()
    const searchFrame = setup.captureCharFrame()
    expect(searchFrame).toContain("[0.91 | Vec / BM25] rag-pipeline.md#Hybrid Retrieval")

    setup.mockInput.pressEnter()
    await Bun.sleep(30)
    expect(insertedCitation).toContain("[S1 rag-pipeline.md#Hybrid Retrieval]")
    expect(closed).toBe(true)

    setup.renderer.destroy()
  })

  test("App integrates Command Palette, Shortcuts, # completion with space guard, TopBar [KB] badge, and [S1] citations", async () => {
    const demoClient = createDemoKnowledgeClient()
    const { client, emit } = makeFakeAppHarness(demoClient)

    const setup = await testRender(() => <App client={client} />, { width: 136, height: 38 })
    await Bun.sleep(60)
    await setup.renderOnce()

    // 1. Ctrl+P Command Palette exposes Knowledge Base
    setup.mockInput.pressKey("p", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Knowledge Base")
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()

    // 2. Shortcuts modal documents /kb and #kb
    setup.mockInput.pressKey("/", { ctrl: true })
    await Bun.sleep(30)
    await setup.renderOnce()
    const shortcutsFrame = setup.captureCharFrame()
    expect(shortcutsFrame).toContain("/kb")
    expect(shortcutsFrame).toContain("#kb")
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()

    // 3. Negative #2 in live Composer: `# Heading` MUST NOT open `# Knowledge Base` popup
    setup.mockInput.typeText("# Heading")
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("# Knowledge Base")

    // 4. Positive `#proj` opens `# Knowledge Base` popup and Enter mounts & displays TopBar `[KB: ... (1)]`
    setup.mockInput.typeText(" #proj")
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("# Knowledge Base")
    expect(setup.captureCharFrame()).toContain("Architecture Docs")

    setup.mockInput.pressEnter()
    await Bun.sleep(60)
    await setup.renderOnce()
    const afterMountFrame = setup.captureCharFrame()
    expect(afterMountFrame).toContain("#project-docs")
    expect(afterMountFrame).toContain("[KB: Architecture Docs (1)]")

    // 5. knowledge.citations SSE event renders concise [S1] source lines in MessageStream
    emit("turn.started", { turnId: "t1", input: "Explain hybrid retrieval" })
    emit("assistant.delta", { turnId: "t1", delta: "Hybrid retrieval combines vector and BM25 [S1]." })
    emit("knowledge.citations", {
      sessionId: "sess-kb-1",
      citations: [
        {
          citationId: "S1",
          datasetId: "project-docs",
          datasetName: "Architecture Docs",
          sourceName: "rag-pipeline.md",
          sectionTitle: "Hybrid Retrieval",
          pageNumber: 3,
          score: 0.92,
        },
      ],
    })
    emit("turn.completed", { turnId: "t1", output: "Hybrid retrieval combines vector and BM25 [S1].", durationMs: 420 })
    await Bun.sleep(80)
    await setup.renderOnce()
    const citedFrame = setup.captureCharFrame()
    expect(citedFrame).toContain("Sources")
    expect(citedFrame).toContain("[S1]")
    expect(citedFrame).toContain("rag-pipeline.md#Hybrid Retrieval")

    setup.renderer.destroy()
  })

  test("Composer suppresses # popup completely when no knowledge datasets exist", async () => {
    const emptyKb: KnowledgeApiClient = {
      ...createDemoKnowledgeClient(),
      listDatasets: async (): Promise<KnowledgeDatasetView[]> => [],
      search: async (): Promise<KnowledgeSearchResponse> => ({
        query: "",
        searchedDatasetIds: [],
        hits: [],
      }),
    }
    const { client } = makeFakeAppHarness(emptyKb)
    const setup = await testRender(() => <App client={client} />, { width: 110, height: 32 })
    await Bun.sleep(50)
    setup.mockInput.typeText("#any")
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("# Knowledge Base")
    setup.renderer.destroy()
  })

  test("/kb search opens modal hits without polluting chat turns and /kb off removes TopBar badge", async () => {
    const demoClient = createDemoKnowledgeClient()
    const { client } = makeFakeAppHarness(demoClient)
    const setup = await testRender(() => <App client={client} />, { width: 136, height: 36 })
    await Bun.sleep(60)

    // Mount via /kb use
    setup.mockInput.typeText("/kb use project-docs")
    await Bun.sleep(30)
    setup.mockInput.pressEnter()
    await Bun.sleep(60)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[KB: Architecture Docs (1)]")

    // /kb search displays scored hit inside modal without creating user/assistant chat bubbles
    setup.mockInput.typeText("/kb search hybrid")
    await Bun.sleep(30)
    setup.mockInput.pressEnter()
    await Bun.sleep(80)
    await setup.renderOnce()
    const searchFrame = setup.captureCharFrame()
    expect(searchFrame).toContain("[0.91 | Vec / BM25] rag-pipeline.md#Hybrid Retrieval")

    // Esc exits search mode, second Esc closes modal -> Welcome Box still visible (0 chat turns!)
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    setup.mockInput.pressEscape()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Quick Commands")

    // /kb off unmounts and clears TopBar badge
    setup.mockInput.typeText("/kb off")
    await Bun.sleep(30)
    setup.mockInput.pressEnter()
    await Bun.sleep(60)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("[KB:")

    setup.renderer.destroy()
  })

  test("F-01: session switch, /clear, and daemon.reconnected refresh mounts without cross-session leakage", async () => {
    const demoClient = createDemoKnowledgeClient()
    await demoClient.setSessionMount("sess-kb-1", ["project-docs"], "TOOL_AUTO")
    const { client, emit, baseSession } = makeFakeAppHarness(demoClient)
    const setup = await testRender(() => <App client={client} />, { width: 136, height: 34 })
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[KB: Architecture Docs (1)]")

    // Switch to sess-kb-2 (no mounts on server) -> badge clears immediately, /kb use writes ONLY new dataset
    emit("session.status", { ...baseSession, sessionId: "sess-kb-2" })
    await Bun.sleep(60)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("[KB:")

    setup.mockInput.typeText("/kb use personal-notes")
    await Bun.sleep(30)
    setup.mockInput.pressEnter()
    await Bun.sleep(60)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[KB: Personal Notes (1)]")
    expect((await demoClient.getSessionMount("sess-kb-2")).mountedDatasetIds).toEqual(["personal-notes"])
    expect((await demoClient.getSessionMount("sess-kb-1")).mountedDatasetIds).toEqual(["project-docs"])
    expect((await demoClient.getSessionMount("_default")).mountedDatasetIds).toEqual([])

    // /clear transitions to _default (empty) -> TopBar clears & #proj mounts ONLY project-docs on _default
    setup.mockInput.typeText("/clear")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("[KB:")

    // Simulate external mount change on server + daemon.reconnected -> TopBar refreshes
    await demoClient.setSessionMount("_default", ["corp-wiki"], "PRE_RETRIEVE")
    emit("daemon.reconnected", {})
    await Bun.sleep(60)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[KB: Enterprise Shared… (1)]")
    setup.renderer.destroy()
  })

  test("F-02 & N-02: /kb add <dir> --dataset rejects UPLOAD/mismatched-folder/preset and /kb use discovers external datasets", async () => {
    const demoClient = createDemoKnowledgeClient()
    const syncCalls: string[] = []
    const wrapped: KnowledgeApiClient = {
      ...demoClient,
      syncDataset: async (id, onProgress) => {
        syncCalls.push(id)
        return demoClient.syncDataset(id, onProgress)
      },
    }
    const tmpRoot = mkdtempSync(join(tmpdir(), "ai4j-tui-f02-"))
    try {
      const archDir = join(tmpRoot, "docs", "architecture")
      const otherDir = join(tmpRoot, "other-folder")
      mkdirSync(archDir, { recursive: true })
      mkdirSync(otherDir, { recursive: true })
      const datasets = await wrapped.listDatasets()
      const mount = await wrapped.getSessionMount("s1")

      const uploadReject = await executeKbCommand(parseKbCommand(`/kb add "${otherDir}" --dataset personal-notes`)!, {
        client: wrapped, workspacePath: tmpRoot, sessionId: "s1", datasets, mount,
      })
      expect(uploadReject.ok).toBe(false)
      expect(uploadReject.message).toContain("UPLOAD")

      const folderMismatch = await executeKbCommand(parseKbCommand(`/kb add "${otherDir}" --dataset project-docs`)!, {
        client: wrapped, workspacePath: tmpRoot, sessionId: "s1", datasets, mount,
      })
      expect(folderMismatch.ok).toBe(false)
      expect(folderMismatch.message).toContain("already linked")

      const presetMismatch = await executeKbCommand(
        parseKbCommand(`/kb add "${archDir}" --dataset project-docs --preset TABULAR_DATA`)!,
        { client: wrapped, workspacePath: tmpRoot, sessionId: "s1", datasets, mount },
      )
      expect(presetMismatch.ok).toBe(false)
      expect(presetMismatch.message).toContain("preset")
      expect(syncCalls).toEqual([])

      const matchingSync = await executeKbCommand(parseKbCommand(`/kb add "${archDir}" --dataset project-docs`)!, {
        client: wrapped, workspacePath: tmpRoot, sessionId: "s1", datasets, mount,
      })
      expect(matchingSync.ok).toBe(true)
      expect(syncCalls).toEqual(["project-docs"])

      // N-02: Dataset created externally (e.g. from ai4j-desktop) is discovered without stale cache failure
      await wrapped.createDataset({ id: "desktop-kb", name: "Desktop Created", scope: "PERSONAL", sourceType: "UPLOAD" })
      const useExternal = await executeKbCommand(parseKbCommand("/kb use desktop-kb")!, {
        client: wrapped, workspacePath: tmpRoot, sessionId: "s1", datasets, mount,
      })
      expect(useExternal.ok).toBe(true)
      expect(useExternal.mount?.mountedDatasetIds).toContain("desktop-kb")
    } finally {
      rmSync(tmpRoot, { recursive: true, force: true })
    }
  })

  test("F-03 & N-01: pre-retrieval citations buffer for Turn 2 instead of overwriting completed Turn 1, and modal search scrolls", async () => {
    const demoClient = createDemoKnowledgeClient()
    const { client, emit } = makeFakeAppHarness(demoClient)
    const setup = await testRender(() => <App client={client} />, { width: 136, height: 38 })
    await Bun.sleep(60)

    // Turn 1 completes without citations
    emit("turn.started", { turnId: "t1", input: "First question" })
    emit("assistant.delta", { turnId: "t1", delta: "First answer without KB." })
    emit("turn.completed", { turnId: "t1", output: "First answer without KB.", durationMs: 200 })
    await Bun.sleep(50)

    // Turn 2 pre-retrieval emits knowledge.citations BEFORE turn.started (external ACP / shared daemon)
    emit("knowledge.citations", {
      sessionId: "sess-kb-1",
      citations: [{ citationId: "S1", sourceName: "turn2-doc.md", sectionTitle: "Pre-Retrieval" }],
    })
    await Bun.sleep(40)
    await setup.renderOnce()
    // Completed Turn 1 MUST NOT receive Turn 2's pre-retrieval citations
    expect(setup.captureCharFrame()).not.toContain("turn2-doc.md#Pre-Retrieval")

    // Turn 2 starts & completes -> receives buffered Turn 2 citations
    emit("turn.started", { turnId: "t2", input: "Second question" })
    emit("assistant.delta", { turnId: "t2", delta: "Second answer [S1]." })
    emit("turn.completed", { turnId: "t2", output: "Second answer [S1].", durationMs: 210 })
    await Bun.sleep(60)
    await setup.renderOnce()
    const frame = setup.captureCharFrame()
    expect(frame).toContain("First answer without KB.")
    expect(frame).toContain("Second answer [S1].")
    expect(frame).toContain("turn2-doc.md#Pre-Retrieval")
    setup.renderer.destroy()

    // N-01: sliding window scrolls beyond 6 search hits
    const hits = Array.from({ length: 8 }, (_, idx) => ({
      citationId: `S${idx + 1}`, datasetId: "project-docs", sourceName: `doc-${idx + 1}.md`, score: 0.9 - idx * 0.05,
    }))
    const win = sliceSlidingWindow(hits, 7, 6)
    expect(win.start).toBe(2)
    expect(win.items.map((h) => h.sourceName)).toEqual(["doc-3.md", "doc-4.md", "doc-5.md", "doc-6.md", "doc-7.md", "doc-8.md"])
  })
})
