import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { mkdtempSync, rmSync, truncateSync, writeFileSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { App } from "./App.js"
import { buildWorkspaceHeaders } from "./client/httpClientUtils.js"
import {
  HttpKnowledgeClient,
  consumeKnowledgeSseStream,
  type KnowledgeApiClient,
  type KnowledgeDatasetView,
  type KnowledgeProgressEvent,
} from "./client/knowledgeClient.js"
import { KnowledgeModal } from "./components/KnowledgeModal.js"
import { makeFakeAppHarness } from "./knowledgeTestHarness.js"
import {
  executeKbCommand,
  isBinaryDocument,
  parseKbCommand,
  tokenizeCommandArgs,
  type KbProgressState,
} from "./lib/kbCommands.js"
import { createDemoKnowledgeClient, mergeCitations } from "./lib/kbState.js"
import { HttpKnowledgeV2Client, createDemoKnowledgeV2Client, type KnowledgeV2ApiClient } from "./lib/kbV2Client.js"
import { HttpKnowledgeV3Client, createDemoKnowledgeV3Client, type KnowledgeV3ApiClient } from "./lib/kbV3Client.js"
import { SLASH_COMMANDS, filterSlashCommands, isSlashCommandQuery } from "./lib/slashCommands.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

describe("Wave 1 W1-5: OpenTUI Knowledge Base P0/P1 Remediation", () => {
  test("TUI-P0-1: non-ASCII / Chinese workspace paths build valid ByteString headers for V1 & Daemon clients", async () => {
    const zhWs = "/repo/知识库/项目文档"
    const headers = buildWorkspaceHeaders(zhWs, "tok-zh")
    expect(headers["X-AI4J-Workspace-Utf8"]).toBe(encodeURIComponent(zhWs))
    expect(headers["X-AI4J-Workspace"]).toBeUndefined()
    expect(headers["X-AI4J-Token"]).toBe("tok-zh")
    expect(() => new Headers(headers)).not.toThrow()

    const asciiHeaders = buildWorkspaceHeaders("/repo/ascii-ws", "tok-a")
    expect(asciiHeaders["X-AI4J-Workspace"]).toBe("/repo/ascii-ws")
    expect(asciiHeaders["X-AI4J-Workspace-Utf8"]).toBe(encodeURIComponent("/repo/ascii-ws"))

    const seenHeaders: Array<Record<string, string>> = []
    const client = new HttpKnowledgeClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: zhWs, token: "tok-zh" }),
      fetchImpl: (async (_input: string | URL | Request, init?: RequestInit) => {
        const hdrs = (init?.headers ?? {}) as Record<string, string>
        new Headers(hdrs)
        seenHeaders.push(hdrs)
        return new Response(JSON.stringify({ datasets: [] }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        })
      }) as unknown as typeof fetch,
    })
    expect(await client.listDatasets()).toEqual([])
    expect(seenHeaders[0]["X-AI4J-Workspace-Utf8"]).toBe(encodeURIComponent(zhWs))
    expect(seenHeaders[0]["X-AI4J-Workspace"]).toBeUndefined()
  })

  test("TUI-P1-3: V1 SSE rejects premature EOF & supports AbortSignal; V1/V2/V3 handle non-JSON HTTP errors", async () => {
    const enc = new TextEncoder()
    const truncatedRes = new Response(
      new ReadableStream<Uint8Array>({
        start(c) {
          c.enqueue(enc.encode(`event: progress\ndata: ${JSON.stringify({ datasetId: "kb-1", operation: "sync", stage: "indexing", current: 1, total: 3 })}\n\n`))
          c.close()
        },
      }),
      { status: 200, headers: { "Content-Type": "text/event-stream" } },
    )
    const seenProg: KnowledgeProgressEvent[] = []
    await expect(consumeKnowledgeSseStream(truncatedRes, (ev) => seenProg.push(ev))).rejects.toThrow(/missing done/i)
    expect(seenProg.length).toBe(1)

    const abortCtrl = new AbortController()
    const hangingRes = new Response(
      new ReadableStream<Uint8Array>({
        start() {
          setTimeout(() => abortCtrl.abort(), 15)
        },
      }),
      { status: 200, headers: { "Content-Type": "text/event-stream" } },
    )
    await expect(consumeKnowledgeSseStream(hangingRes, undefined, abortCtrl.signal)).rejects.toThrow(/aborted/i)

    const html502Fetch = (async () =>
      new Response("<html><body><h1>502 Bad Gateway</h1></body></html>", {
        status: 502,
        statusText: "Bad Gateway",
        headers: { "Content-Type": "text/html" },
      })) as unknown as typeof fetch
    const conn = () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/repo", token: "t" })
    const v1 = new HttpKnowledgeClient({ getConnection: conn, fetchImpl: html502Fetch })
    const v2 = new HttpKnowledgeV2Client({ getConnection: conn, fetchImpl: html502Fetch })
    const v3 = new HttpKnowledgeV3Client({ getConnection: conn, fetchImpl: html502Fetch })
    await expect(v1.listDatasets()).rejects.toThrow(/HTTP 502.*Bad Gateway/)
    await expect(v2.getMcpConfig()).rejects.toThrow(/HTTP 502.*Bad Gateway/)
    await expect(v3.discoverModels()).rejects.toThrow(/HTTP 502.*Bad Gateway/)
  })

  test("TUI-P0-2: /kb reindex command, KnowledgeModal R hotkey & badge, and ModelsModal post-apply R/y reindex loop", async () => {
    expect(parseKbCommand("/kb reindex")).toEqual({ kind: "reindex", datasetRef: undefined })
    expect(parseKbCommand("/kb reindex project-docs")).toEqual({ kind: "reindex", datasetRef: "project-docs" })

    const baseKb = createDemoKnowledgeClient()
    const reindexed: string[] = []
    const datasets = (await baseKb.listDatasets()).map((d) =>
      d.id === "project-docs" ? { ...d, reindexRequired: true } : d,
    )
    const kbClient: KnowledgeApiClient = {
      ...baseKb,
      listDatasets: async () => datasets,
      reindexDataset: async (id, onProgress) => {
        reindexed.push(id)
        const target = datasets.find((d) => d.id === id)
        if (target) target.reindexRequired = false
        return baseKb.reindexDataset(id, onProgress)
      },
    }
    const mount = await kbClient.getSessionMount("s1")
    const prog: KbProgressState[] = []
    const allRes = await executeKbCommand(parseKbCommand("/kb reindex")!, {
      client: kbClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
      onProgress: (p) => { if (p) prog.push(p) },
    })
    expect(allRes.ok).toBe(true)
    expect(reindexed).toEqual(["project-docs"])
    expect(prog.some((p) => p.operation === "reindex")).toBe(true)

    const roRes = await executeKbCommand(parseKbCommand("/kb reindex corp-wiki")!, {
      client: kbClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
    })
    expect(roRes.ok).toBe(false)
    expect(roRes.message.toLowerCase()).toContain("read-only")

    const dsFlagged: KnowledgeDatasetView[] = datasets.map((d) =>
      d.id === "personal-notes" ? { ...d, reindexRequired: true } : d,
    )
    const modalReindexed: string[] = []
    const modalSetup = await testRender(
      () => (
        <KnowledgeModal
          open={true}
          theme={BUILTIN_THEMES[0]}
          datasets={dsFlagged}
          mountedDatasetIds={[]}
          retrievalMode="TOOL_AUTO"
          onToggleMount={async () => {}}
          onToggleRetrievalMode={async () => {
            throw new Error("Mode switch failed")
          }}
          onSyncDataset={async (id) => `Synced ${id}`}
          onReindexDataset={async (id) => {
            modalReindexed.push(id)
            return `Reindexed ${id}`
          }}
          onSearch={(q) => kbClient.search({ query: q })}
          onInsertCitation={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 96, height: 28 },
    )
    await Bun.sleep(40)
    await modalSetup.renderOnce()
    expect(modalSetup.captureCharFrame()).toContain("[reindex]")
    modalSetup.mockInput.pressKey("r", { shift: true })
    await Bun.sleep(40)
    expect(modalReindexed).toEqual(["personal-notes"])
    modalSetup.mockInput.pressKey("m")
    await Bun.sleep(40)
    await modalSetup.renderOnce()
    expect(modalSetup.captureCharFrame()).toContain("Mode switch failed")
    modalSetup.renderer.destroy()

    reindexed.length = 0
    const v3Client = createDemoKnowledgeV3Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const { client } = makeFakeAppHarness(kbClient)
    const appSetup = await testRender(() => <App client={client} knowledgeV3Client={v3Client} />, {
      width: 110,
      height: 30,
    })
    await Bun.sleep(50)
    appSetup.mockInput.typeText("/kb models")
    await Bun.sleep(20)
    appSetup.mockInput.pressEnter()
    await Bun.sleep(70)
    appSetup.mockInput.pressKey("a")
    await Bun.sleep(80)
    await appSetup.renderOnce()
    expect(appSetup.captureCharFrame()).toContain("Reindex Required")
    appSetup.mockInput.pressKey("y")
    await Bun.sleep(90)
    expect(reindexed.length).toBeGreaterThan(0)
    appSetup.renderer.destroy()
  })

  test("TUI-P1-1: --stdio and --center modes block empty or fake Demo KB modal cleanly", async () => {
    const { client: stdioLikeClient } = makeFakeAppHarness(undefined)
    const stdioSetup = await testRender(() => <App client={stdioLikeClient} />, { width: 100, height: 28 })
    await Bun.sleep(50)
    stdioSetup.mockInput.typeText("/kb")
    await Bun.sleep(20)
    stdioSetup.mockInput.pressEnter()
    await Bun.sleep(50)
    await stdioSetup.renderOnce()
    const stdioFrame = stdioSetup.captureCharFrame()
    expect(stdioFrame).toContain("HTTP daemon")
    expect(stdioFrame).not.toContain("No knowledge datasets yet.")
    stdioSetup.renderer.destroy()

    const centerSetup = await testRender(
      () => (
        <App
          demoMode={false}
          initialCenterOpen={true}
          initialCenterProfile={{ name: "prod", url: "http://127.0.0.1:49999", basePath: "/api/harness" }}
        />
      ),
      { width: 100, height: 28 },
    )
    await Bun.sleep(50)
    centerSetup.mockInput.pressEscape()
    await Bun.sleep(40)
    centerSetup.mockInput.typeText("/kb")
    await Bun.sleep(20)
    centerSetup.mockInput.pressEnter()
    await Bun.sleep(50)
    await centerSetup.renderOnce()
    const centerFrame = centerSetup.captureCharFrame()
    expect(centerFrame).toContain("HTTP daemon")
    expect(centerFrame).not.toContain("Personal Notes")
    centerSetup.renderer.destroy()
  })

  test("TUI-P1-2: `/kb ` space subcommand completion lists all 13 subcommands without wrapping", async () => {
    expect(isSlashCommandQuery("/kb ", SLASH_COMMANDS)).toBe(true)
    const kbSubs = filterSlashCommands("/kb ", SLASH_COMMANDS).map((c) => c.command)
    for (const expected of [
      "/kb use", "/kb off", "/kb add", "/kb sync", "/kb reindex", "/kb search",
      "/kb status", "/kb wiki", "/kb models", "/kb automount", "/kb tune", "/kb distill", "/kb mcp",
    ]) {
      expect(kbSubs).toContain(expected)
    }
    expect(isSlashCommandQuery("/kb use project-docs", SLASH_COMMANDS)).toBe(false)

    const { client } = makeFakeAppHarness(createDemoKnowledgeClient())
    const compSetup = await testRender(() => <App client={client} />, { width: 110, height: 30 })
    await Bun.sleep(50)
    compSetup.mockInput.typeText("/kb ")
    await Bun.sleep(40)
    await compSetup.renderOnce()
    expect(compSetup.captureCharFrame()).toContain("/kb use")
    compSetup.mockInput.typeText("rei")
    await Bun.sleep(40)
    await compSetup.renderOnce()
    expect(compSetup.captureCharFrame()).toContain("/kb reindex")
    compSetup.renderer.destroy()
  })

  test("TUI-P1-4 & TUI-P1-5: /kb tune waits at ready confirm; citations filter by sessionId, dedup/renumber & clear on turn end/error", async () => {
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const baseV2 = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    let runCalls = 0
    let lastReportCalls = 0
    const v2Client: KnowledgeV2ApiClient = {
      ...baseV2,
      getLastAutoTune: async (id) => {
        lastReportCalls++
        return baseV2.getLastAutoTune(id)
      },
      runAutoTune: async (id, req, opts) => {
        runCalls++
        return baseV2.runAutoTune(id, req, opts)
      },
    }
    const { client, emit } = makeFakeAppHarness(kbClient)
    const setup = await testRender(() => <App client={client} knowledgeV2Client={v2Client} />, {
      width: 120,
      height: 34,
    })
    await Bun.sleep(50)

    setup.mockInput.typeText("/kb tune project-docs")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(lastReportCalls).toBe(1)
    expect(runCalls).toBe(0)
    expect(setup.captureCharFrame()).toContain("Ready to Run FAST_RETRIEVAL Evaluation")
    setup.mockInput.pressEscape()
    await Bun.sleep(40)

    emit("knowledge.citations", {
      sessionId: "sess-other",
      citations: [{ citationId: "S1", sourceName: "leaked-other.md", sectionTitle: "Secret" }],
    })
    emit("turn.started", { turnId: "t-iso", input: "Check citations" })
    emit("assistant.delta", { turnId: "t-iso", delta: "Answer [S1] [S2]." })
    emit("knowledge.citations", {
      sessionId: "sess-kb-1",
      turnId: "t-iso",
      citations: [{ citationId: "S1", datasetId: "d1", chunkId: "c1", sourceName: "alpha.md", sectionTitle: "Intro" }],
    })
    emit("knowledge.citations", {
      sessionId: "sess-kb-1",
      turnId: "t-iso",
      citations: [
        { citationId: "S1", datasetId: "d1", chunkId: "c2", sourceName: "beta.md", sectionTitle: "Detail" },
        { citationId: "S2", datasetId: "d1", chunkId: "c1", sourceName: "alpha.md", sectionTitle: "Intro" },
      ],
    })
    emit("turn.completed", { turnId: "t-iso", output: "Answer [S1] [S2].", durationMs: 100 })
    await Bun.sleep(60)
    await setup.renderOnce()
    const frame = setup.captureCharFrame()
    expect(frame).not.toContain("leaked-other.md")
    expect(frame).toContain("[S1]")
    expect(frame).toContain("alpha.md#Intro")
    expect(frame).toContain("[S2]")
    expect(frame).toContain("beta.md#Detail")

    emit("knowledge.citations", {
      sessionId: "sess-kb-1",
      citations: [{ citationId: "S1", sourceName: "stale-before-error.md" }],
    })
    emit("error", { message: "Simulated turn failure" })
    emit("turn.started", { turnId: "t-after-err", input: "Fresh question" })
    emit("assistant.delta", { turnId: "t-after-err", delta: "Clean answer." })
    emit("turn.completed", { turnId: "t-after-err", output: "Clean answer.", durationMs: 50 })
    await Bun.sleep(60)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("stale-before-error.md")
    setup.renderer.destroy()

    const merged = mergeCitations(
      [{ citationId: "S1", datasetId: "d1", chunkId: "c1", sourceName: "a.md" }],
      [
        { citationId: "S1", datasetId: "d1", chunkId: "c2", sourceName: "b.md" },
        { citationId: "S2", datasetId: "d1", chunkId: "c1", sourceName: "a.md" },
      ],
    )
    expect(merged.map((c) => `${c.citationId}:${c.sourceName}`)).toEqual(["S1:a.md", "S2:b.md"])
  })

  test("TUI-P1-9 & TUI-P1-10: res.lines toast, V3 dataset refresh, Windows trailing backslash quote, flags, gif/bmp, 20MiB & file --preset", async () => {
    expect(tokenizeCommandArgs('add "C:\\repo\\知识库\\" --dataset my-docs --preset tech-doc')).toEqual([
      "add", "C:\\repo\\知识库\\", "--dataset", "my-docs", "--preset", "tech-doc",
    ])
    expect(parseKbCommand('/kb search "say \\"hello\\" world" --top-k=5')).toEqual({
      kind: "search", query: 'say "hello" world', datasetRef: undefined, topK: 5,
    })
    expect(parseKbCommand("/kb wiki compile project-docs --language=zh-CN")).toEqual({
      kind: "wiki", action: "compile", datasetRef: "project-docs", full: false, yes: false, language: "zh-CN",
    })
    expect(parseKbCommand("/kb add ./a.md --dataset=")?.kind).toBe("error")
    expect(parseKbCommand("/kb add ./a.md --preset=")?.kind).toBe("error")
    expect(parseKbCommand("/kb search q --dataset=")?.kind).toBe("error")
    expect(parseKbCommand("/kb wiki compile project-docs --language=")?.kind).toBe("error")
    expect(isBinaryDocument("diagram.gif")).toBe(true)
    expect(isBinaryDocument("scan.bmp")).toBe(true)

    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const mount = await kbClient.getSessionMount("s1")
    const tmpDir = mkdtempSync(join(tmpdir(), "ai4j-tui-p1-10-"))
    try {
      const bigFile = join(tmpDir, "huge.bin")
      writeFileSync(bigFile, "")
      truncateSync(bigFile, 21 * 1024 * 1024)
      const bigRes = await executeKbCommand(parseKbCommand(`/kb add "${bigFile}" --dataset personal-notes`)!, {
        client: kbClient, workspacePath: tmpDir, sessionId: "s1", datasets, mount,
      })
      expect(bigRes.ok).toBe(false)
      expect(bigRes.message).toContain("20 MiB")

      const smallFile = join(tmpDir, "note.md")
      writeFileSync(smallFile, "# Note", "utf8")
      const badPresetRes = await executeKbCommand(
        parseKbCommand(`/kb add "${smallFile}" --dataset personal-notes --preset TABULAR_DATA`)!,
        { client: kbClient, workspacePath: tmpDir, sessionId: "s1", datasets, mount },
      )
      expect(badPresetRes.ok).toBe(false)
      expect(badPresetRes.message).toContain("already uses preset")
    } finally {
      rmSync(tmpDir, { recursive: true, force: true })
    }

    let listCalls = 0
    const trackedKb: KnowledgeApiClient = {
      ...kbClient,
      listDatasets: async (scope) => {
        listCalls++
        return kbClient.listDatasets(scope)
      },
    }
    const v3Client: KnowledgeV3ApiClient = createDemoKnowledgeV3Client({
      getDatasets: () => datasets,
      stepDelayMs: 0,
    })
    const { client } = makeFakeAppHarness(trackedKb)
    const appSetup = await testRender(() => <App client={client} knowledgeV3Client={v3Client} />, {
      width: 110,
      height: 30,
    })
    await Bun.sleep(50)
    const beforeCalls = listCalls
    appSetup.mockInput.typeText("/kb wiki mirror project-docs")
    await Bun.sleep(20)
    appSetup.mockInput.pressEnter()
    await Bun.sleep(90)
    await appSetup.renderOnce()
    expect(appSetup.captureCharFrame()).toContain(".ai4j-wiki-managed")
    expect(listCalls).toBeGreaterThan(beforeCalls)
    appSetup.renderer.destroy()
  })
})
