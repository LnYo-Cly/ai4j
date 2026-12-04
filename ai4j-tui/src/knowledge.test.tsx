import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { mkdtempSync, rmSync, writeFileSync } from "node:fs"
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
import type { Ai4jBackendClient, BackendEvent, InitializeResult } from "./client/types.js"
import { extractActiveHashMention } from "./components/KnowledgeMentionPopup.js"
import { KnowledgeModal } from "./components/KnowledgeModal.js"
import {
  executeKbCommand,
  formatInlineProgressBar,
  formatPipelineChain,
  formatSearchHitHeader,
  formatTopBarKbBadge,
  parseKbCommand,
  type KbProgressState,
} from "./lib/kbCommands.js"
import { createDemoKnowledgeClient } from "./lib/kbState.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

function makeFakeAppHarness(kbClient?: KnowledgeApiClient) {
  const listeners = new Set<(ev: BackendEvent) => void>()
  const emit = (event: string, data: Record<string, unknown>) => {
    for (const l of listeners) l({ event, data })
  }
  const initResult: InitializeResult = {
    workspace: process.cwd(),
    workspaceName: "ai4j-sdk",
    configured: true,
    config: {
      configured: true,
      workspace: process.cwd(),
      provider: "openai",
      protocol: "chat",
      model: "gpt-4o",
      baseUrl: "http://127.0.0.1:4096/",
      apiKeyConfigured: true,
      apiKeyMasked: "sk-***",
      profiles: [],
      presets: [],
    },
    session: {
      sessionId: "sess-kb-1",
      workspace: process.cwd(),
      workspaceName: "ai4j-sdk",
      mode: "standard",
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "chat",
      model: "gpt-4o",
      contextTokens: 1200,
      contextLimit: 128000,
      modifiedFiles: [],
      mcpServers: [],
      pendingApprovals: [],
    },
    presets: [],
  }
  const client: Ai4jBackendClient = {
    transportLabel: "Mock Daemon",
    knowledgeClient: kbClient,
    connect: async () => initResult,
    disconnect: async () => {},
    onEvent: (fn) => {
      listeners.add(fn)
      return () => listeners.delete(fn)
    },
    saveProvider: async () => ({ configured: true, config: initResult.config, session: initResult.session }),
    fetchModels: async () => ({ url: "http://127.0.0.1/v1/models", count: 0, models: [], items: [] }),
    searchFiles: async () => [],
    listSessions: async () => [],
    resumeSession: async () => ({ session: initResult.session, turns: [] }),
    deleteSession: async () => {},
    compactSession: async () => ({ beforeTokens: 0, afterTokens: 0, session: initResult.session }),
    sendPrompt: async () => ({ accepted: true }),
    abort: async () => ({ aborted: true }),
    setMode: async () => initResult.session,
    approve: async () => {},
    clearSession: async () => initResult.session,
  }
  return { client, emit, initResult }
}

describe("Slice 4: OpenTUI Knowledge Base CLI, Dual-Pane Modal, # Autocomplete & Citations", () => {
  test("HttpKnowledgeClient handles /api/knowledge REST endpoints and SSE progress/done/error streams", async () => {
    const calls: Array<{ method: string; url: string; body?: string }> = []
    const fakeFetch = (async (input: string | URL | Request, init?: RequestInit) => {
      const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url
      const method = init?.method ?? "GET"
      calls.push({ method, url, body: typeof init?.body === "string" ? init.body : undefined })

      if (url.endsWith("/api/knowledge/datasets") && method === "GET") {
        return new Response(JSON.stringify({ datasets: [{ id: "kb-1", name: "Docs", scope: "WORKSPACE", sourceType: "LINKED_FOLDER", dirtyCount: 1, documentCount: 2, chunkCount: 8, vectorCount: 0 }] }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        })
      }
      if (url.includes("/api/knowledge/datasets/kb-1/sync?stream=true")) {
        const enc = new TextEncoder()
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(
              enc.encode(
                `event: progress\ndata: ${JSON.stringify({ datasetId: "kb-1", operation: "sync", stage: "indexing", current: 1, total: 2, currentItem: "a.md" })}\n\n`,
              ),
            )
            controller.enqueue(
              enc.encode(
                `event: done\ndata: ${JSON.stringify({ datasetId: "kb-1", indexedCount: 2, deletedCount: 0, unchangedCount: 1, skippedCount: 0 })}\n\n`,
              ),
            )
            controller.close()
          },
        })
        return new Response(stream, {
          status: 200,
          headers: { "Content-Type": "text/event-stream; charset=UTF-8" },
        })
      }
      if (url.includes("/api/knowledge/datasets/bad-sse/sync?stream=true")) {
        const enc = new TextEncoder()
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(enc.encode(`event: error\ndata: ${JSON.stringify({ error: "Disk full" })}\n\n`))
            controller.close()
          },
        })
        return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream" } })
      }
      if (url.endsWith("/api/knowledge/sessions/sess-1/mount") && method === "PUT") {
        return new Response(
          JSON.stringify({ sessionId: "sess-1", mountedDatasetIds: ["kb-1"], retrievalMode: "PRE_RETRIEVE" }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      }
      return new Response(JSON.stringify({ error: "Not found" }), { status: 404 })
    }) as typeof fetch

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
})
