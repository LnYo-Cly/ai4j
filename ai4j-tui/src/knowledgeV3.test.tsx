import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { App } from "./App.js"
import type { KnowledgeDatasetView } from "./client/knowledgeClient.js"
import { KnowledgeMcpModal } from "./components/KnowledgeMcpModal.js"
import { KnowledgeModelsModal } from "./components/KnowledgeModelsModal.js"
import { KnowledgeWikiModal } from "./components/KnowledgeWikiModal.js"
import { makeFakeAppHarness } from "./knowledgeTestHarness.js"
import { executeKbCommand, parseKbCommand, type KbProgressState } from "./lib/kbCommands.js"
import { formatDatasetV3Badges, formatPlainRetrievalBadge } from "./lib/kbFormat.js"
import { createDemoKnowledgeClient } from "./lib/kbState.js"
import {
  createDemoKnowledgeV2Client,
  type DistillCommitRequest,
  type KnowledgeV2ApiClient,
} from "./lib/kbV2Client.js"
import {
  HttpKnowledgeV3Client,
  WikiCompileCancelledError,
  createDemoKnowledgeV3Client,
  type KnowledgeModelsApplyRequest,
  type KnowledgeV3ApiClient,
  type WikiCompileProgressEvent,
} from "./lib/kbV3Client.js"
import { buildModelsModalOptions } from "./lib/kbV3State.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

function jsonRes(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } })
}

function sseRes(frames: Array<{ event: string; data: unknown }>) {
  const enc = new TextEncoder()
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const f of frames) controller.enqueue(enc.encode(`event: ${f.event}\ndata: ${JSON.stringify(f.data)}\n\n`))
      controller.close()
    },
  })
  return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream; charset=UTF-8" } })
}

function makeFakeV3HttpFetch() {
  const demo = createDemoKnowledgeV3Client({ stepDelayMs: 0 })
  const calls: Array<{ method: string; url: string; headers: Record<string, string>; body?: string }> = []
  const fakeFetch = (async (input: string | URL | Request, init?: RequestInit) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url
    const method = init?.method ?? "GET"
    const headers = (init?.headers ?? {}) as Record<string, string>
    calls.push({ method, url, headers, body: typeof init?.body === "string" ? init.body : undefined })

    if (url.endsWith("/api/knowledge/models/discover") && method === "GET") return jsonRes(await demo.discoverModels())
    if (url.endsWith("/api/knowledge/models/apply") && method === "POST") {
      return jsonRes(await demo.applyModels(JSON.parse(String(init?.body ?? "{}")) as KnowledgeModelsApplyRequest))
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1") && method === "PATCH") {
      const body = JSON.parse(String(init?.body ?? "{}")) as { autoMountWorkspace?: boolean }
      return jsonRes({ id: "kb-1", name: "KB One", scope: "WORKSPACE", sourceType: "LINKED_FOLDER", dirtyCount: 0, documentCount: 4, chunkCount: 16, vectorCount: 0, autoMountWorkspace: Boolean(body.autoMountWorkspace) })
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/wiki/index") && method === "GET") return jsonRes(await demo.getWikiIndex("kb-1"))
    if (url.endsWith("/api/knowledge/datasets/kb-1/wiki/pages") && method === "GET") return jsonRes(await demo.listWikiPages("kb-1"))
    if (url.includes("/api/knowledge/datasets/kb-1/wiki/pages/hybrid-retrieval") && method === "GET") {
      return jsonRes(await demo.getWikiPage("kb-1", "hybrid-retrieval", true))
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/wiki/estimate") && method === "POST") return jsonRes(await demo.estimateWikiCompile("kb-1", true))
    if (url.includes("/api/knowledge/datasets/kb-1/wiki/compile?stream=true") && method === "POST") {
      return sseRes([
        { event: "progress", data: { runId: "wiki-77", datasetId: "kb-1", phase: "SYNTHESIZING", processedDocs: 1, totalDocs: 2, skippedDocs: 3, compiledPages: 3, preservedHumanPages: 1, currentDocName: "rag-pipeline.md", message: "Synthesizing rag-pipeline.md", progressPercent: 55 } },
        { event: "done", data: { phase: "DONE", progressPercent: 100, result: { runId: "wiki-77", datasetId: "kb-1", compilerModel: "gpt-4o-mini", wikiRevision: 4, pageCount: 3, processedDocCount: 2, skippedDocCount: 3, createdPageCount: 0, updatedPageCount: 2, preservedHumanPageCount: 1, cancelled: false, warnings: [], mirrorSynced: true } } },
      ])
    }
    if (url.includes("/api/knowledge/datasets/cancel-ds/wiki/compile?stream=true")) {
      return sseRes([{ event: "cancelled", data: { phase: "CANCELLED", cancelled: true } }])
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/wiki/wiki-77/cancel") && method === "POST") {
      return jsonRes({ datasetId: "kb-1", runId: "wiki-77", cancelled: true })
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/wiki/mirror/sync") && method === "POST") {
      return jsonRes({ datasetId: "kb-1", mirrorDir: "/vault/ai4j-wiki", sentinelPath: "/vault/ai4j-wiki/.ai4j-wiki-managed", pulledHumanEdits: ["hybrid-retrieval"], pushedPages: ["hybrid-retrieval", "knowledge-wiki"], wikiRevision: 5, managedStoreUpdated: true })
    }
    return jsonRes({ error: "Not found" }, 404)
  }) as typeof fetch
  return { calls, fakeFetch }
}

describe("V3 Slice 4: OpenTUI /kb wiki, /kb models, /kb automount, Modals & 7-Tool MCP Parity", () => {
  test("HttpKnowledgeV3Client matches all Slice 2 V3 REST/SSE routes, headers, cancel, and PATCH automount", async () => {
    const { calls, fakeFetch } = makeFakeV3HttpFetch()
    const client = new HttpKnowledgeV3Client({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/repo/知识库", token: "tok-v3" }),
      fetchImpl: fakeFetch,
    })

    const disc = await client.discoverModels()
    expect(disc.reusableProviders.length).toBe(2)
    expect(disc.ollama.reachable).toBe(true)
    expect(calls[0].headers["X-AI4J-Token"]).toBe("tok-v3")
    expect(calls[0].headers["X-AI4J-Workspace-Utf8"]).toBe(encodeURIComponent("/repo/知识库"))
    expect(calls[0].headers["X-AI4J-Workspace"]).toBeUndefined()

    const applied = await client.applyModels({ reuseProviderProfile: "openai-main", provider: "openai", model: "text-embedding-3-small" })
    expect(applied.applied).toBe(true)
    expect(applied.ragModels.embedding.reuseProviderProfile).toBe("openai-main")

    const patched = await client.updateDataset("kb-1", { autoMountWorkspace: true })
    expect(patched.autoMountWorkspace).toBe(true)

    const idx = await client.getWikiIndex("kb-1")
    expect(idx.wikiRevision).toBe(3)
    expect(idx.indexMarkdown).toContain("[[hybrid-retrieval]]")

    const pages = await client.listWikiPages("kb-1")
    expect(pages.pageCount).toBe(3)

    const page = await client.getWikiPage("kb-1", "hybrid-retrieval", true)
    expect(page.humanEdited).toBe(true)
    expect(page.citations[0]?.citationId).toBe("S1")

    const est = await client.estimateWikiCompile("kb-1", true)
    expect(est.estimatedLlmCalls).toBeGreaterThan(0)

    const seen: WikiCompileProgressEvent[] = []
    const compiled = await client.compileWiki("kb-1", { incremental: true }, { onProgress: (ev) => seen.push(ev) })
    expect(seen.length).toBe(1)
    expect(seen[0].runId).toBe("wiki-77")
    expect(compiled.wikiRevision).toBe(4)
    expect(compiled.preservedHumanPageCount).toBe(1)

    await expect(client.compileWiki("cancel-ds", { incremental: true })).rejects.toBeInstanceOf(WikiCompileCancelledError)
    const cancelled = await client.cancelWikiCompile("kb-1", "wiki-77")
    expect(cancelled.cancelled).toBe(true)

    const mirror = await client.syncWikiMirror("kb-1", "/vault/ai4j-wiki")
    expect(mirror.sentinelPath).toContain(".ai4j-wiki-managed")
    expect(mirror.pulledHumanEdits).toEqual(["hybrid-retrieval"])
  })

  test("/kb wiki|models|automount|status parser & executor cover all subcommands, plain-language badges, and zero plaintext keys", async () => {
    expect(parseKbCommand("/kb wiki")).toEqual({ kind: "wiki", action: "open" })
    expect(parseKbCommand("/kb wiki index project-docs")).toEqual({ kind: "wiki", action: "index", datasetRef: "project-docs" })
    expect(parseKbCommand("/kb wiki page hybrid-retrieval project-docs")).toEqual({
      kind: "wiki",
      action: "page",
      slug: "hybrid-retrieval",
      datasetRef: "project-docs",
    })
    expect(parseKbCommand("/kb wiki compile project-docs --full --yes")).toEqual({
      kind: "wiki",
      action: "compile",
      datasetRef: "project-docs",
      full: true,
      yes: true,
      language: undefined,
    })
    expect(parseKbCommand("/kb wiki mirror project-docs --dir /vault/ai4j-wiki")).toEqual({
      kind: "wiki",
      action: "mirror",
      datasetRef: "project-docs",
      mirrorDir: "/vault/ai4j-wiki",
    })
    expect(parseKbCommand("/kb models")).toEqual({ kind: "models", action: "open" })
    expect(parseKbCommand("/kb models apply nomic-embed-text")).toEqual({
      kind: "models",
      action: "apply",
      target: "nomic-embed-text",
      compilerModel: undefined,
    })
    expect(parseKbCommand("/kb automount project-docs on")).toEqual({
      kind: "automount",
      datasetRef: "project-docs",
      enabled: true,
    })
    expect(parseKbCommand("/kb automount project-docs maybe")?.kind).toBe("error")

    const kbClient = createDemoKnowledgeClient()
    let datasets = await kbClient.listDatasets()
    const mount = await kbClient.setSessionMount("s1", ["personal-notes", "project-docs"], "TOOL_AUTO")
    const applyRequests: KnowledgeModelsApplyRequest[] = []
    const baseV3 = createDemoKnowledgeV3Client({
      getDatasets: () => datasets,
      onDatasetUpdated: (u) => {
        datasets = datasets.map((d) => (d.id === u.id ? u : d))
      },
      stepDelayMs: 0,
    })
    const v3Client: KnowledgeV3ApiClient = {
      ...baseV3,
      applyModels: async (req) => {
        applyRequests.push(req)
        return baseV3.applyModels(req)
      },
    }

    // Plain-language badges & /kb status
    const wikiOnlyDs: KnowledgeDatasetView = {
      ...datasets[0],
      id: "wiki-only",
      name: "Wiki Notes",
      hasWiki: true,
      wikiRevision: 2,
      vectorCount: 0,
      effectiveRetrievalMode: "LEXICAL_ONLY",
    }
    expect(formatPlainRetrievalBadge(datasets[0])).toBe("Local Fast")
    expect(formatPlainRetrievalBadge(wikiOnlyDs)).toBe("Knowledge Wiki")
    expect(formatPlainRetrievalBadge(datasets[1])).toBe("Semantic Enhanced")
    expect(formatDatasetV3Badges(datasets[1])).toContain("Obsidian Vault")
    expect(formatDatasetV3Badges(datasets[1])).toContain("wiki r3")

    const statusRes = await executeKbCommand(parseKbCommand("/kb status")!, {
      client: kbClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
      v3: { v3Client },
    })
    expect(statusRes.ok).toBe(true)
    expect(statusRes.message).toContain("Local Fast")
    expect(statusRes.message).toContain("Semantic Enhanced")
    expect(statusRes.message).toContain("Obsidian Vault")
    expect(statusRes.message).toContain("wiki r3")

    // /kb wiki index, page, compile (estimate vs --yes with progress), mirror
    const idxRes = await executeKbCommand(parseKbCommand("/kb wiki index project-docs")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(idxRes.ok).toBe(true)
    expect(idxRes.v3?.openWiki?.initialView).toBe("index")
    expect(idxRes.lines?.join("\n")).toContain("[[hybrid-retrieval]]")

    const pageRes = await executeKbCommand(parseKbCommand("/kb wiki page hybrid-retrieval project-docs")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(pageRes.ok).toBe(true)
    expect(pageRes.message).toContain("[humanEdited]")
    expect(pageRes.lines?.join("\n")).toContain("[S1]")
    expect(pageRes.lines?.join("\n")).toContain("[[knowledge-wiki]]")

    const estRes = await executeKbCommand(parseKbCommand("/kb wiki compile project-docs")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(estRes.ok).toBe(true)
    expect(estRes.v3?.openWiki?.initialView).toBe("compile")
    expect(estRes.v3?.wikiEstimate?.estimatedLlmCalls).toBeGreaterThan(0)

    const progEvents: KbProgressState[] = []
    const yesRes = await executeKbCommand(parseKbCommand("/kb wiki compile project-docs --yes")!, {
      client: kbClient,
      workspacePath: process.cwd(),
      sessionId: "s1",
      datasets,
      mount,
      onProgress: (p) => {
        if (p) progEvents.push(p)
      },
      v3: { v3Client },
    })
    expect(yesRes.ok).toBe(true)
    expect(progEvents.length).toBeGreaterThan(0)
    expect(yesRes.v3?.wikiCompileResult?.wikiRevision).toBe(4)

    const mirrorRes = await executeKbCommand(parseKbCommand("/kb wiki mirror project-docs --dir /vault/wiki")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(mirrorRes.ok).toBe(true)
    expect(mirrorRes.lines?.join("\n")).toContain(".ai4j-wiki-managed")

    // /kb models & /kb models apply (Chat Provider reuse + Ollama, zero raw API key)
    const modelsRes = await executeKbCommand(parseKbCommand("/kb models")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(modelsRes.ok).toBe(true)
    expect(modelsRes.lines?.join("\n")).toContain("openai-main")
    expect(modelsRes.lines?.join("\n")).toContain("nomic-embed-text")
    expect(modelsRes.lines?.join("\n")).not.toMatch(/sk-[A-Za-z0-9]{20,}/)

    const applyProfile = await executeKbCommand(parseKbCommand("/kb models apply openai-main")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(applyProfile.ok).toBe(true)
    expect(applyRequests[0]?.reuseProviderProfile).toBe("openai-main")
    expect("apiKey" in (applyRequests[0] as Record<string, unknown>)).toBe(false)

    const applyOllama = await executeKbCommand(parseKbCommand("/kb models apply nomic-embed-text")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(applyOllama.ok).toBe(true)
    expect(applyRequests[1]?.provider).toBe("ollama")
    expect(applyRequests[1]?.model).toBe("nomic-embed-text:latest")

    // /kb automount on|off + REMOTE rejection
    const autoOff = await executeKbCommand(parseKbCommand("/kb automount project-docs off")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(autoOff.ok).toBe(true)
    expect(autoOff.v3?.updatedDataset?.autoMountWorkspace).toBe(false)

    const remoteAuto = await executeKbCommand(parseKbCommand("/kb automount corp-wiki on")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount, v3: { v3Client },
    })
    expect(remoteAuto.ok).toBe(false)
    expect(remoteAuto.message.toUpperCase()).toContain("REMOTE")
  })

  test("KnowledgeWikiModal renders INDEX.md, switches to page with humanEdited/citations/conflicts, runs compile & mirror, and cancels SSE", async () => {
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const baseV3 = createDemoKnowledgeV3Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const { client } = makeFakeAppHarness(kbClient)

    const setup = await testRender(() => <App client={client} knowledgeV3Client={baseV3} />, {
      width: 128,
      height: 36,
    })
    await Bun.sleep(60)

    // Open via /kb wiki project-docs
    setup.mockInput.typeText("/kb wiki project-docs")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(100)
    await setup.renderOnce()

    const indexFrame = setup.captureCharFrame()
    expect(indexFrame).toContain("Knowledge Wiki")
    expect(indexFrame).toContain("INDEX.md")
    expect(indexFrame).toContain("[Obsidian Vault]")
    expect(indexFrame).toContain("[rev 3]")

    // Switch to first Wiki page via 'j'
    setup.mockInput.pressKey("j")
    await Bun.sleep(60)
    await setup.renderOnce()
    const pageFrame = setup.captureCharFrame()
    expect(pageFrame).toContain("Hybrid Retrieval Pipeline")
    expect(pageFrame).toContain("[humanEdited]")
    expect(pageFrame).toContain("Conflicts (1)")
    expect(pageFrame).toContain("[S1]")
    expect(pageFrame).toContain("[[knowledge-wiki]]")

    // Press 'c' for estimate confirmation, then 'y' to run SSE compile
    setup.mockInput.pressKey("c")
    await Bun.sleep(60)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Compile Estimate")

    setup.mockInput.pressKey("y")
    await Bun.sleep(110)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[rev 4]")

    // Press 'm' for Obsidian mirror sync
    setup.mockInput.pressKey("m")
    await Bun.sleep(80)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Mirror synced")

    setup.mockInput.pressEscape()
    await Bun.sleep(50)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("Knowledge Wiki")
    setup.renderer.destroy()

    // Active SSE cancel via Esc invokes cancelWikiCompile
    const cancelledRuns: string[] = []
    const slowV3: KnowledgeV3ApiClient = {
      ...baseV3,
      compileWiki: async (datasetId, _req, opts) => {
        opts?.onProgress?.({
          runId: "wiki-slow-9",
          datasetId,
          phase: "SYNTHESIZING",
          processedDocs: 1,
          totalDocs: 4,
          skippedDocs: 0,
          compiledPages: 2,
          preservedHumanPages: 1,
          currentDocName: "rag-pipeline.md",
          message: "Synthesizing slowly...",
          progressPercent: 40,
        })
        await new Promise<void>((_, reject) => {
          opts?.signal?.addEventListener("abort", () => reject(new WikiCompileCancelledError("aborted")))
        })
        throw new WikiCompileCancelledError()
      },
      cancelWikiCompile: async (id, runId) => {
        cancelledRuns.push(runId)
        return { datasetId: id, runId, cancelled: true }
      },
    }
    const cancelSetup = await testRender(() => <App client={client} knowledgeV3Client={slowV3} />, {
      width: 120,
      height: 34,
    })
    await Bun.sleep(50)
    cancelSetup.mockInput.typeText("/kb wiki compile project-docs")
    await Bun.sleep(20)
    cancelSetup.mockInput.pressEnter()
    await Bun.sleep(80)
    cancelSetup.mockInput.pressKey("y")
    await Bun.sleep(60)
    await cancelSetup.renderOnce()
    expect(cancelSetup.captureCharFrame()).toContain("40%")

    cancelSetup.mockInput.pressEscape()
    await Bun.sleep(60)
    expect(cancelledRuns).toEqual(["wiki-slow-9"])
    cancelSetup.renderer.destroy()
  })

  test("KnowledgeModelsModal, 7-tool KnowledgeMcpModal, Distill mergeToWiki toggle, and zero hardcoded hex colors", async () => {
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const baseV3 = createDemoKnowledgeV3Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const appliedReqs: KnowledgeModelsApplyRequest[] = []
    const v3Client: KnowledgeV3ApiClient = {
      ...baseV3,
      applyModels: async (req) => {
        appliedReqs.push(req)
        return baseV3.applyModels(req)
      },
    }
    const baseV2 = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const distillCommits: DistillCommitRequest[] = []
    const v2Client: KnowledgeV2ApiClient = {
      ...baseV2,
      commitDistill: async (req) => {
        distillCommits.push(req)
        return baseV2.commitDistill(req)
      },
    }

    const { client, emit } = makeFakeAppHarness(kbClient)
    const setup = await testRender(
      () => <App client={client} knowledgeV2Client={v2Client} knowledgeV3Client={v3Client} />,
      { width: 124, height: 34 },
    )
    await Bun.sleep(50)

    // 1. /kb models opens KnowledgeModelsModal with Chat Provider + Ollama & zero plaintext secrets
    setup.mockInput.typeText("/kb models")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(80)
    await setup.renderOnce()
    const modelsFrame = setup.captureCharFrame()
    expect(modelsFrame).toContain("Knowledge Models & Discovery")
    expect(modelsFrame).toContain("openai-main")
    expect(modelsFrame).toContain("nomic-embed-text:latest")
    expect(modelsFrame).toContain("[Zero Plaintext Keys]")
    expect(modelsFrame).not.toMatch(/sk-[A-Za-z0-9]{20,}/)

    // Press 'a' to apply first preset (openai-main via reuseProviderProfile)
    setup.mockInput.pressKey("a")
    await Bun.sleep(80)
    expect(appliedReqs.length).toBe(1)
    expect(appliedReqs[0].reuseProviderProfile).toBe("openai-main")

    setup.mockInput.pressEscape()
    await Bun.sleep(40)

    // 2. /kb distill with 'w' mergeToWiki toggle
    emit("turn.started", { turnId: "t-v3", input: "How does Wiki protect human edits?" })
    emit("assistant.delta", { turnId: "t-v3", delta: "By hashing pages and preserving humanEdited=true." })
    emit("turn.completed", { turnId: "t-v3", output: "By hashing pages and preserving humanEdited=true.", durationMs: 50 })
    await Bun.sleep(50)

    setup.mockInput.typeText("/kb distill --last 1 --dataset project-docs")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(80)
    setup.mockInput.pressKey("w")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("[✓ Merge to Wiki]")
    setup.mockInput.pressEnter()
    await Bun.sleep(80)
    expect(distillCommits.length).toBe(1)
    expect(distillCommits[0].mergeToWiki).toBe(true)
    setup.renderer.destroy()

    // 3. 7 strictly read-only MCP tools render visibly in KnowledgeMcpModal on 80-col narrow terminal
    const lightTheme = BUILTIN_THEMES.find((t) => t.variant === "light") ?? BUILTIN_THEMES[0]
    const mcpCfg = await baseV2.getMcpConfig({ sessionId: "s-mcp-7" })
    expect(mcpCfg.tools.length).toBe(7)
    const mcpSetup = await testRender(
      () => <KnowledgeMcpModal open={true} theme={lightTheme} config={mcpCfg} onCopyTarget={async () => "ok"} onClose={() => {}} />,
      { width: 84, height: 28 },
    )
    await Bun.sleep(30)
    await mcpSetup.renderOnce()
    const mcpFrame = mcpSetup.captureCharFrame()
    expect(mcpFrame).toContain("Read-Only Tools (7)")
    for (const tool of [
      "kb_list_datasets",
      "kb_search",
      "kb_grep",
      "kb_get_document",
      "kb_get_chunk",
      "kb_get_index",
      "kb_get_wiki_page",
    ]) {
      expect(mcpFrame).toContain(tool)
    }
    mcpSetup.renderer.destroy()

    // 4. Direct light-theme render for KnowledgeModelsModal & KnowledgeWikiModal
    const disc = await baseV3.discoverModels()
    const lightModels = await testRender(
      () => (
        <KnowledgeModelsModal
          open={true}
          theme={lightTheme}
          state={{ loading: false, applying: false, discovered: disc, options: buildModelsModalOptions(disc), selectedIdx: 0, statusMsg: null, statusError: false }}
          onSelectIdx={() => {}}
          onApply={() => {}}
          onRefresh={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 84, height: 26 },
    )
    await Bun.sleep(25)
    expect(lightModels.captureCharFrame()).toContain("Knowledge Models & Discovery")
    lightModels.renderer.destroy()

    const idx = await baseV3.getWikiIndex("project-docs")
    const lightWiki = await testRender(
      () => (
        <KnowledgeWikiModal
          open={true}
          theme={lightTheme}
          state={{ dataset: datasets[1], phase: "browse", index: idx, selectedIdx: 0, selectedPage: null, pageLoading: false, estimate: null, incremental: true, progress: null, compileResult: null, mirrorResult: null, statusMsg: null, statusError: false }}
          onSelectRow={() => {}}
          onRequestEstimate={() => {}}
          onStartCompile={() => {}}
          onCancelCompile={() => {}}
          onDismissCompileConfirm={() => {}}
          onSyncMirror={() => {}}
          onRefresh={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 84, height: 26 },
    )
    await Bun.sleep(25)
    expect(lightWiki.captureCharFrame()).toContain("INDEX.md")
    lightWiki.renderer.destroy()

    // 5. Zero hardcoded hex color literals in all new V3 files
    const hexRe = /#[0-9a-fA-F]{3,8}\b/
    for (const rel of [
      "src/lib/kbV3Types.ts",
      "src/lib/kbV3Client.ts",
      "src/lib/kbV3DemoClient.ts",
      "src/lib/kbV3State.ts",
      "src/lib/kbV3Commands.ts",
      "src/components/KnowledgeWikiModal.tsx",
      "src/components/KnowledgeModelsModal.tsx",
    ]) {
      expect(hexRe.test(readFileSync(join(process.cwd(), rel), "utf8"))).toBe(false)
    }
  })
})
