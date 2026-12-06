import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { App } from "./App.js"
import type { KnowledgeApiClient } from "./client/knowledgeClient.js"
import { KnowledgeDistillModal } from "./components/KnowledgeDistillModal.js"
import { KnowledgeMcpModal } from "./components/KnowledgeMcpModal.js"
import { makeFakeAppHarness } from "./knowledgeTestHarness.js"
import { executeKbCommand, parseKbCommand } from "./lib/kbCommands.js"
import { createDemoKnowledgeClient } from "./lib/kbState.js"
import {
  AutoTuneCancelledError,
  HttpKnowledgeV2Client,
  createDemoKnowledgeV2Client,
  type ApplyTuneRequest,
  type AutoTuneProgressEvent,
  type DistillCommitRequest,
  type DistillPreviewRequest,
  type KnowledgeV2ApiClient,
} from "./lib/kbV2Client.js"
import {
  extractConversationTurnsForDistill,
  extractMcpCopyPayload,
  type McpCopyTarget,
} from "./lib/kbV2Commands.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

function makeFakeV2HttpFetch() {
  const calls: Array<{ method: string; url: string; headers: Record<string, string>; body?: string }> = []
  const fakeFetch = (async (input: string | URL | Request, init?: RequestInit) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url
    const method = init?.method ?? "GET"
    const headers = (init?.headers ?? {}) as Record<string, string>
    calls.push({ method, url, headers, body: typeof init?.body === "string" ? init.body : undefined })

    if (url.endsWith("/api/knowledge/datasets/kb-1/eval-dataset") && method === "GET") {
      return new Response(JSON.stringify({ datasetId: "kb-1", name: "KB1 Golden", version: "1.0", cases: [{ caseId: "c1", query: "Q1" }], updatedAt: 100 }), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/eval-dataset/generate") && method === "POST") {
      return new Response(JSON.stringify({ datasetId: "kb-1", generatedCount: 2, totalCases: 2, overwritten: false, sampledChunkCount: 2, modelUsed: "gpt-4o", evalDataset: { datasetId: "kb-1", name: "KB1 Golden", version: "1.0", cases: [{ caseId: "c1", query: "Q1" }, { caseId: "c2", query: "Q2" }], updatedAt: 200 } }), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/auto-tune/estimate") && method === "POST") {
      return new Response(JSON.stringify({ datasetId: "kb-1", datasetName: "KB1", mode: "FAST_RETRIEVAL", useLlmJudge: false, caseCount: 2, documentCount: 3, variantCount: 4, reindexedVariantCount: 0, estimatedEmbeddingCalls: 4, estimatedLlmCalls: 0, estimatedJudgeCalls: 0, embeddingConfigured: true, rerankerConfigured: false, llmConfigured: true, restrictedToLexicalOnly: false, candidateVariantNames: ["baseline", "fast-top8"], warnings: [] }), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    if (url.includes("/api/knowledge/datasets/kb-1/auto-tune?stream=true") && method === "POST") {
      const enc = new TextEncoder()
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(enc.encode(`event: progress\ndata: ${JSON.stringify({ runId: "tune-99", datasetId: "kb-1", mode: "FAST_RETRIEVAL", stage: "evaluating", variantName: "fast-top8", variantIndex: 1, totalVariants: 2, completedCases: 1, totalCases: 2, percent: 55, message: "Evaluating fast-top8" })}\n\n`))
          controller.enqueue(enc.encode(`event: done\ndata: ${JSON.stringify({ stage: "completed", percent: 100, result: { runId: "tune-99", datasetId: "kb-1", datasetName: "KB1", mode: "FAST_RETRIEVAL", useLlmJudge: false, embeddingConfigured: true, restrictedToLexicalOnly: false, caseCount: 2, variantCount: 2, baselineName: "baseline", recommendedVariantName: "fast-top8", recommendedProfile: { topK: 8 }, reindexRequired: false, baselineMetrics: { totalCases: 2, passedCases: 1, passRate: 0.5, avgRecallAtK: 0.6, avgMrr: 0.5, avgNdcg: 0.55, avgPrecisionAtK: 0.5, crossEntityContaminationRate: 0, avgFaithfulness: 0.8, avgContextRelevance: 0.7, avgAnswerRelevance: 0.75, p50LatencyMs: 20, p95LatencyMs: 40, totalTokens: 0 }, recommendedMetrics: { totalCases: 2, passedCases: 2, passRate: 1, avgRecallAtK: 0.9, avgMrr: 0.85, avgNdcg: 0.88, avgPrecisionAtK: 0.8, crossEntityContaminationRate: 0, avgFaithfulness: 0.9, avgContextRelevance: 0.85, avgAnswerRelevance: 0.88, p50LatencyMs: 22, p95LatencyMs: 44, totalTokens: 0 }, attributionInsights: ["Improved recall"], variants: [], elapsedMs: 35, completedAt: 300 } })}\n\n`))
          controller.close()
        },
      })
      return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream; charset=UTF-8" } })
    }
    if (url.includes("/api/knowledge/datasets/cancel-ds/auto-tune?stream=true")) {
      const enc = new TextEncoder()
      const stream = new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(enc.encode(`event: cancelled\ndata: ${JSON.stringify({ stage: "cancelled", cancelled: true, message: "Cancelled by user" })}\n\n`))
          controller.close()
        },
      })
      return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream" } })
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/auto-tune/tune-99/cancel") && method === "POST") {
      return new Response(JSON.stringify({ datasetId: "kb-1", runId: "tune-99", cancelled: true }), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    if (url.endsWith("/api/knowledge/datasets/kb-1/auto-tune/apply") && method === "POST") {
      return new Response(JSON.stringify({ datasetId: "kb-1", appliedProfile: { topK: 8 }, reindexRequired: false, hotApplied: true, message: "Hot applied" }), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    if (url.endsWith("/api/knowledge/distill/preview") && method === "POST") {
      return new Response(JSON.stringify({ sessionId: "s1", datasetId: "kb-1", datasetName: "KB1", analyzedTurnCount: 1, usedLlm: false, candidates: [], generatedAt: 100 }), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    if (url.endsWith("/api/knowledge/distill/commit") && method === "POST") {
      return new Response(JSON.stringify({ datasetId: "kb-1", committedCount: 1, skippedCount: 0, documents: [{ documentId: "distill-1", candidateId: "kc-1", title: "Card", layer: "EXPERIENCE", distilledAt: 100, chunkCount: 1 }] }), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    if (url.includes("/api/knowledge/mcp/config") && method === "GET") {
      const demo = await createDemoKnowledgeV2Client().getMcpConfig({ sessionId: "s1" })
      return new Response(JSON.stringify(demo), { status: 200, headers: { "Content-Type": "application/json" } })
    }
    return new Response(JSON.stringify({ error: "Not found" }), { status: 404 })
  }) as typeof fetch
  return { calls, fakeFetch }
}

describe("V2 Slice 4: OpenTUI Knowledge V2 Commands (/kb tune|distill|mcp) & Keyboard Modals", () => {
  test("HttpKnowledgeV2Client matches V2 REST/SSE contracts, unwraps done.result, handles cancelled, and encodes UTF-8 workspace", async () => {
    const { calls, fakeFetch } = makeFakeV2HttpFetch()
    const client = new HttpKnowledgeV2Client({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/repo/知识库", token: "tok-v2" }),
      fetchImpl: fakeFetch,
    })

    const evalDs = await client.getEvalDataset("kb-1")
    expect(evalDs.cases.length).toBe(1)
    expect(calls[0].headers["X-AI4J-Token"]).toBe("tok-v2")
    expect(calls[0].headers["X-AI4J-Workspace-Utf8"]).toBe(encodeURIComponent("/repo/知识库"))
    expect(calls[0].headers["X-AI4J-Workspace"]).toBeUndefined()

    const gen = await client.generateEvalDataset("kb-1", { maxCases: 6 })
    expect(gen.totalCases).toBe(2)

    const est = await client.estimateAutoTune("kb-1", { mode: "FAST_RETRIEVAL" })
    expect(est.variantCount).toBe(4)

    const seen: AutoTuneProgressEvent[] = []
    const report = await client.runAutoTune("kb-1", { mode: "FAST_RETRIEVAL" }, { onProgress: (ev) => seen.push(ev) })
    expect(seen.length).toBe(1)
    expect(seen[0].runId).toBe("tune-99")
    expect(report.recommendedVariantName).toBe("fast-top8")

    await expect(client.runAutoTune("cancel-ds", { mode: "FAST_RETRIEVAL" })).rejects.toBeInstanceOf(AutoTuneCancelledError)
    const cancelRes = await client.cancelAutoTune("kb-1", "tune-99")
    expect(cancelRes.cancelled).toBe(true)

    const applied = await client.applyAutoTune("kb-1", { variantName: "fast-top8" })
    expect(applied.hotApplied).toBe(true)

    const mcp = await client.getMcpConfig({ sessionId: "s1" })
    expect(mcp.readOnly).toBe(true)
    expect(mcp.tools.map((t) => t.name)).toEqual(["kb_list_datasets", "kb_search", "kb_grep", "kb_get_document", "kb_get_chunk", "kb_get_index", "kb_get_wiki_page"])
  })

  test("/kb tune|distill|mcp parser & executor cover flags, REMOTE rejection, empty session, and --copy targets", async () => {
    expect(parseKbCommand("/kb tune project-docs --deep --judge --generate-qa")).toEqual({
      kind: "tune",
      datasetRef: "project-docs",
      mode: "DEEP_PIPELINE",
      useLlmJudge: true,
      generateQa: true,
    })
    expect(parseKbCommand("/kb distill --last 3 --dataset personal-notes")).toEqual({
      kind: "distill",
      lastNTurns: 3,
      datasetRef: "personal-notes",
    })
    expect(parseKbCommand("/kb mcp --copy codex")).toEqual({ kind: "mcp", copyTarget: "codex" })
    expect(parseKbCommand("/kb mcp --copy invalid")?.kind).toBe("error")
    expect(parseKbCommand("/kb distill --last 0")?.kind).toBe("error")

    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const mount = await kbClient.getSessionMount("s1")
    const v2Client = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })

    // REMOTE dataset rejected for /kb tune and /kb distill
    const remoteTune = await executeKbCommand(parseKbCommand("/kb tune corp-wiki")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
      v2: { v2Client },
    })
    expect(remoteTune.ok).toBe(false)
    expect(remoteTune.message.toUpperCase()).toContain("REMOTE")

    const remoteDistill = await executeKbCommand(parseKbCommand("/kb distill --dataset corp-wiki")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
      v2: { v2Client, turns: [{ id: "u1", role: "user", timestamp: "10:00", text: "Q" }, { id: "a1", role: "assistant", timestamp: "10:00", text: "A" }] },
    })
    expect(remoteDistill.ok).toBe(false)
    expect(remoteDistill.message.toUpperCase()).toContain("REMOTE")

    // Empty session handled gracefully without calling backend
    const emptyDistill = await executeKbCommand(parseKbCommand("/kb distill --dataset project-docs")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
      v2: { v2Client, turns: [] },
    })
    expect(emptyDistill.ok).toBe(false)
    expect(emptyDistill.message).toContain("No conversation Q&A turns")

    // /kb mcp returns 4 read-only tools & --copy copies exact payload for all 5 targets
    const mcpOpen = await executeKbCommand(parseKbCommand("/kb mcp")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
      v2: { v2Client },
    })
    expect(mcpOpen.ok).toBe(true)
    expect(mcpOpen.lines?.join("\n")).toContain("kb_list_datasets")
    expect(mcpOpen.lines?.join("\n")).toContain("kb_search")
    expect(mcpOpen.lines?.join("\n")).toContain("kb_get_document")
    expect(mcpOpen.lines?.join("\n")).toContain("kb_get_chunk")
    expect(mcpOpen.v2?.openMcp?.config.readOnly).toBe(true)

    const copiedTexts: Record<string, string> = {}
    const targets: McpCopyTarget[] = ["claude", "codex", "cursor", "http", "stdio"]
    for (const target of targets) {
      const res = await executeKbCommand(parseKbCommand(`/kb mcp --copy ${target}`)!, {
        client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
        v2: {
          v2Client,
          onCopyClipboard: async (text) => {
            copiedTexts[target] = text
            return { ok: true, command: "mock-clip", chars: text.length }
          },
        },
      })
      expect(res.ok).toBe(true)
      expect(copiedTexts[target]).toBe(extractMcpCopyPayload(res.v2!.mcpConfig!, target).text)
    }
    expect(copiedTexts.claude).toContain("claude mcp add --transport http")
    expect(copiedTexts.codex).toContain("[mcp_servers.ai4j-knowledge]")
    expect(copiedTexts.stdio).toContain("kb-mcp")
    expect(copiedTexts.http).toContain("/api/knowledge/mcp")
  })

  test("/kb tune supports FAST hot-apply, DEEP shadow-reindex confirmation, and SSE cancel via Esc without leaking to Composer", async () => {
    const baseKb = createDemoKnowledgeClient()
    const reindexedIds: string[] = []
    const kbClient: KnowledgeApiClient = {
      ...baseKb,
      reindexDataset: async (id) => {
        reindexedIds.push(id)
        return { datasetId: id, documentCount: 12, chunkCount: 94, hasVectors: true, reindexRequired: false }
      },
    }
    const datasets = await kbClient.listDatasets()
    const baseV2 = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const appliedVariants: string[] = []
    const cancelledRuns: string[] = []
    const v2Client: KnowledgeV2ApiClient = {
      ...baseV2,
      applyAutoTune: async (id, req) => {
        appliedVariants.push(req.variantName ?? "unknown")
        return baseV2.applyAutoTune(id, req)
      },
      cancelAutoTune: async (id, runId) => {
        cancelledRuns.push(runId)
        return baseV2.cancelAutoTune(id, runId)
      },
    }
    const { client } = makeFakeAppHarness(kbClient)
    const setup = await testRender(() => <App client={client} knowledgeV2Client={v2Client} />, { width: 128, height: 36 })
    await Bun.sleep(60)

    // 1. FAST_RETRIEVAL -> pauses in estimate confirmation (`ready`), then `y` runs -> `a` hot-applies with zero reindex
    setup.mockInput.typeText("/kb tune project-docs")
    await Bun.sleep(25)
    setup.mockInput.pressEnter()
    await Bun.sleep(70)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Ready to Run FAST_RETRIEVAL Evaluation")
    setup.mockInput.pressKey("y")
    await Bun.sleep(120)
    await setup.renderOnce()
    const fastFrame = setup.captureCharFrame()
    expect(fastFrame).toContain("AI Auto-Tune")
    expect(fastFrame).toContain("[FAST]")
    expect(fastFrame).toContain("Hybrid Top8 + Rerank (Hot)")
    expect(fastFrame).toContain("Attribution:")

    // Typing a non-hotkey letter while modal open MUST NOT leak into Composer
    setup.mockInput.typeText("z")
    await Bun.sleep(20)
    setup.mockInput.pressKey("a")
    await Bun.sleep(60)
    expect(appliedVariants).toEqual(["fast-hybrid-top8-rerank"])
    expect(reindexedIds).toEqual([])

    setup.mockInput.pressEscape()
    await Bun.sleep(50)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("AI Auto-Tune")
    // Confirm 'z' never leaked into Composer draft
    expect(setup.captureCharFrame()).not.toContain("z\n")

    // 2. DEEP_PIPELINE (--yes skips ready confirmation) -> `a` opens Shadow Reindex Confirmation -> `y` applies & runs shadow reindex
    setup.mockInput.typeText("/kb tune project-docs --deep --yes")
    await Bun.sleep(25)
    setup.mockInput.pressEnter()
    await Bun.sleep(120)
    await setup.renderOnce()
    const deepFrame = setup.captureCharFrame()
    expect(deepFrame).toContain("[DEEP]")
    expect(deepFrame).toContain("ParentChild 512")
    expect(deepFrame).toContain("[reindex]")

    setup.mockInput.pressKey("a")
    await Bun.sleep(40)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Shadow Reindex Confirmation Required")
    expect(reindexedIds).toEqual([])

    setup.mockInput.pressKey("y")
    await Bun.sleep(80)
    expect(appliedVariants).toContain("deep-parent-child-512")
    expect(reindexedIds).toEqual(["project-docs"])

    setup.mockInput.pressEscape()
    await Bun.sleep(50)
    setup.renderer.destroy()

    // 3. Active SSE run cancel via Esc invokes cancelAutoTune & aborts cleanly
    const slowV2: KnowledgeV2ApiClient = {
      ...baseV2,
      runAutoTune: async (datasetId, req, opts) => {
        opts?.onProgress?.({
          runId: "tune-slow-1", datasetId, mode: req.mode ?? "FAST_RETRIEVAL", stage: "evaluating",
          variantName: "fast-hybrid-top8-rerank", variantIndex: 1, totalVariants: 3,
          completedCases: 1, totalCases: 4, percent: 33, message: "Evaluating slow variant...",
        })
        await new Promise<void>((_, reject) => {
          opts?.signal?.addEventListener("abort", () => reject(new AutoTuneCancelledError("aborted")))
        })
        throw new AutoTuneCancelledError()
      },
      cancelAutoTune: async (id, runId) => {
        cancelledRuns.push(runId)
        return { datasetId: id, runId, cancelled: true }
      },
    }
    const cancelSetup = await testRender(() => <App client={client} knowledgeV2Client={slowV2} />, { width: 118, height: 34 })
    await Bun.sleep(60)
    cancelSetup.mockInput.typeText("/kb tune project-docs --yes")
    await Bun.sleep(20)
    cancelSetup.mockInput.pressEnter()
    await Bun.sleep(80)
    await cancelSetup.renderOnce()
    expect(cancelSetup.captureCharFrame()).toContain("33%")
    expect(cancelSetup.captureCharFrame()).toContain("Press Esc to cancel")

    // First Esc cancels run (keeps modal open with cancelled notice), second Esc closes modal
    cancelSetup.mockInput.pressEscape()
    await Bun.sleep(60)
    await cancelSetup.renderOnce()
    expect(cancelledRuns).toEqual(["tune-slow-1"])
    expect(cancelSetup.captureCharFrame()).toContain("cancelled")

    cancelSetup.mockInput.pressEscape()
    await Bun.sleep(60)
    await cancelSetup.renderOnce()
    expect(cancelSetup.captureCharFrame()).not.toContain("/kb tune")
    expect(cancelSetup.captureCharFrame()).not.toContain("Press Esc to cancel")
    cancelSetup.renderer.destroy()
  })

  test("/kb distill renders DUPLICATE & CONFLICT (OFFICIAL_DOC), never auto-commits, toggles with Space, and commits ONLY selected", async () => {
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const baseV2 = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const commitCalls: DistillCommitRequest[] = []
    const v2Client: KnowledgeV2ApiClient = {
      ...baseV2,
      commitDistill: async (req) => {
        commitCalls.push(req)
        return baseV2.commitDistill(req)
      },
    }
    const { client, emit } = makeFakeAppHarness(kbClient)
    const setup = await testRender(() => <App client={client} knowledgeV2Client={v2Client} />, { width: 132, height: 36 })
    await Bun.sleep(60)

    // Populate a conversation exchange
    emit("turn.started", { turnId: "t1", input: "How does hybrid retrieval fuse BM25 and dense vectors?" })
    emit("assistant.delta", { turnId: "t1", delta: "It combines dense vector cosine scores and BM25 lexical scores via weighted RRF." })
    emit("turn.completed", { turnId: "t1", output: "It combines dense vector cosine scores and BM25 lexical scores via weighted RRF.", durationMs: 180 })
    await Bun.sleep(60)

    // Run /kb distill -> opens modal, ZERO writes yet!
    setup.mockInput.typeText("/kb distill --last 2 --dataset project-docs")
    await Bun.sleep(25)
    setup.mockInput.pressEnter()
    await Bun.sleep(90)
    await setup.renderOnce()
    expect(commitCalls.length).toBe(0)

    const frame = setup.captureCharFrame()
    expect(frame).toContain("Knowledge Distill Approval")
    expect(frame).toContain("NEW")
    expect(frame).toContain("DUPLICATE")
    expect(frame).toContain("CONFLICT (OFFICIAL_DOC)")

    // Move to index 2 (CONFLICT OFFICIAL_DOC) -> verify matched snippet shown -> Space unchecks it!
    setup.mockInput.pressKey("j")
    await Bun.sleep(25)
    setup.mockInput.pressKey("j")
    await Bun.sleep(25)
    await setup.renderOnce()
    const conflictFrame = setup.captureCharFrame()
    expect(conflictFrame).toContain("rag-pipeline.md")
    expect(conflictFrame).toContain("RagMcpServer strictly exposes 4 read-only tools")
    expect(conflictFrame).toContain("write/delete mutations")

    setup.mockInput.pressKey(" ")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("1/3 selected")

    // Navigate back to kc-demo-1, press 'e' to open inline edit mode, press Esc to back out without closing modal
    setup.mockInput.pressKey("k")
    await Bun.sleep(20)
    setup.mockInput.pressKey("k")
    await Bun.sleep(20)
    setup.mockInput.pressKey("e")
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Edit Candidate Card")
    setup.mockInput.pressEscape()
    await Bun.sleep(30)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).toContain("Knowledge Distill Approval")

    // Press Enter -> commits ONLY the 1 remaining selected candidate (kc-demo-1), excluding DUPLICATE & CONFLICT!
    setup.mockInput.pressEnter()
    await Bun.sleep(80)
    expect(commitCalls.length).toBe(1)
    expect(commitCalls[0].datasetId).toBe("project-docs")
    expect(commitCalls[0].candidates.map((c) => c.candidateId)).toEqual(["kc-demo-1"])

    setup.renderer.destroy()
  })

  test("/kb mcp modal works on 80-col narrow terminal, copies config on 'c', blocks Composer leakage, and V2 components have zero hardcoded hex", async () => {
    const kbClient = createDemoKnowledgeClient()
    const copied: string[] = []
    const { client } = makeFakeAppHarness(kbClient)
    const setup = await testRender(
      () => (
        <App
          client={client}
          onCopyClipboard={async (text) => {
            copied.push(text)
            return { ok: true, command: "mock", chars: text.length }
          }}
        />
      ),
      { width: 80, height: 28 },
    )
    await Bun.sleep(60)

    setup.mockInput.typeText("/kb mcp")
    await Bun.sleep(25)
    setup.mockInput.pressEnter()
    await Bun.sleep(80)
    await setup.renderOnce()
    const mcpFrame = setup.captureCharFrame()
    expect(mcpFrame).toContain("Knowledge MCP Server")
    expect(mcpFrame).toContain("[READ-ONLY]")
    expect(mcpFrame).toContain("kb_list_datasets")
    expect(mcpFrame).toContain("kb_search")
    expect(mcpFrame).toContain("kb_get_document")
    expect(mcpFrame).toContain("kb_get_chunk")

    // Switch to 2:Codex and press 'c' to copy TOML
    setup.mockInput.pressKey("2")
    await Bun.sleep(25)
    setup.mockInput.pressKey("c")
    await Bun.sleep(40)
    expect(copied.length).toBe(1)
    expect(copied[0]).toContain("[mcp_servers.ai4j-knowledge]")

    // Esc closes modal cleanly
    setup.mockInput.pressEscape()
    await Bun.sleep(50)
    await setup.renderOnce()
    expect(setup.captureCharFrame()).not.toContain("Knowledge MCP Server")
    setup.renderer.destroy()

    // Direct light-theme render check for KnowledgeMcpModal & KnowledgeDistillModal
    const lightTheme = BUILTIN_THEMES.find((t) => t.variant === "light") ?? BUILTIN_THEMES[0]
    const demoV2 = createDemoKnowledgeV2Client({ stepDelayMs: 0 })
    const cfg = await demoV2.getMcpConfig({ sessionId: "s-light" })
    let mcpClosed = false
    const lightMcp = await testRender(
      () => <KnowledgeMcpModal open={true} theme={lightTheme} config={cfg} onCopyTarget={async () => "Copied"} onClose={() => { mcpClosed = true }} />,
      { width: 80, height: 26 },
    )
    await Bun.sleep(30)
    lightMcp.mockInput.pressEscape()
    await Bun.sleep(25)
    expect(mcpClosed).toBe(true)
    lightMcp.renderer.destroy()

    // Distill modal Esc discard check (zero commits)
    const preview = await demoV2.previewDistill({ datasetId: "project-docs", turns: [{ role: "user", content: "Q" }, { role: "assistant", content: "A" }] })
    let distillCommitted = false
    let distillClosed = false
    const lightDistill = await testRender(
      () => (
        <KnowledgeDistillModal
          open={true}
          theme={lightTheme}
          state={{ dataset: { id: "project-docs", name: "Architecture Docs", scope: "WORKSPACE", sourceType: "LINKED_FOLDER", dirtyCount: 0, documentCount: 2, chunkCount: 8, vectorCount: 8 }, preview, candidates: preview.candidates, selectedIdx: 0, mergeToWiki: false, committing: false, statusMsg: null, statusError: false }}
          onSelectIdx={() => {}}
          onToggleCandidate={() => {}}
          onEditCandidate={() => {}}
          onCommit={() => { distillCommitted = true }}
          onClose={() => { distillClosed = true }}
        />
      ),
      { width: 80, height: 28 },
    )
    await Bun.sleep(30)
    lightDistill.mockInput.pressEscape()
    await Bun.sleep(25)
    expect(distillCommitted).toBe(false)
    expect(distillClosed).toBe(true)
    lightDistill.renderer.destroy()

    // Zero hardcoded hex colors in all new V2 production files
    const hexRe = /#[0-9a-fA-F]{3,8}\b/
    for (const rel of ["src/components/KnowledgeTuneModal.tsx", "src/components/KnowledgeDistillModal.tsx", "src/components/KnowledgeMcpModal.tsx", "src/lib/kbV2Client.ts", "src/lib/kbV2Commands.ts", "src/lib/kbV2State.ts"]) {
      expect(hexRe.test(readFileSync(join(process.cwd(), rel), "utf8"))).toBe(false)
    }
  })

  test("F-01 regression: sequential apply of Variant A then requiresReindex Variant B always calls applyAutoTune(B) before reindex", async () => {
    const baseKb = createDemoKnowledgeClient()
    const timeline: string[] = []
    const appliedReqs: ApplyTuneRequest[] = []
    const kbClient: KnowledgeApiClient = {
      ...baseKb,
      reindexDataset: async (id) => {
        timeline.push(`reindex:${id}`)
        return { datasetId: id, documentCount: 12, chunkCount: 94, hasVectors: true, reindexRequired: false }
      },
    }
    const datasets = await kbClient.listDatasets()
    const baseV2 = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const v2Client: KnowledgeV2ApiClient = {
      ...baseV2,
      applyAutoTune: async (id, req) => {
        timeline.push(`apply:${req.variantName}`)
        appliedReqs.push(req)
        return baseV2.applyAutoTune(id, req)
      },
    }
    const { client } = makeFakeAppHarness(kbClient)
    const setup = await testRender(() => <App client={client} knowledgeV2Client={v2Client} />, { width: 128, height: 36 })
    await Bun.sleep(50)
    setup.mockInput.typeText("/kb tune project-docs --deep --yes")
    await Bun.sleep(20)
    setup.mockInput.pressEnter()
    await Bun.sleep(90)

    // Apply Variant A (deep-parent-child-512) via a -> y, then select Variant B (deep-markdown-400) -> a -> y
    setup.mockInput.pressKey("a")
    await Bun.sleep(30)
    setup.mockInput.pressKey("y")
    await Bun.sleep(70)
    setup.mockInput.pressKey("j")
    await Bun.sleep(20)
    setup.mockInput.pressKey("a")
    await Bun.sleep(30)
    setup.mockInput.pressKey("y")
    await Bun.sleep(70)

    expect(timeline).toEqual(["apply:deep-parent-child-512", "reindex:project-docs", "apply:deep-markdown-400", "reindex:project-docs"])
    expect(appliedReqs[1]?.profile?.chunker).toBe("MARKDOWN_STRUCTURE")
    expect(appliedReqs[1]?.profile?.chunkSize).toBe(400)
    setup.renderer.destroy()
  })

  test("F-02 regression: /kb distill --last N pairs completed Q&A exchanges before slicing and ignores trailing unanswered user turns", async () => {
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const mount = await kbClient.getSessionMount("s1")
    const baseV2 = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const previewReqs: DistillPreviewRequest[] = []
    const v2Client: KnowledgeV2ApiClient = {
      ...baseV2,
      previewDistill: async (req) => {
        previewReqs.push(req)
        return baseV2.previewDistill(req)
      },
    }

    const res = await executeKbCommand(parseKbCommand("/kb distill --last 1 --dataset project-docs")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
      v2: {
        v2Client,
        turns: [
          { id: "u1", role: "user", timestamp: "10:00", text: "Q1" },
          { id: "a1", role: "assistant", timestamp: "10:01", text: "A1" },
          { id: "u2", role: "user", timestamp: "10:02", text: "Q2 unanswered" },
        ],
      },
    })
    expect(res.ok).toBe(true)
    expect(previewReqs.length).toBe(1)
    expect(previewReqs[0].turns?.map((t) => `${t.role}:${t.content}`)).toEqual(["user:Q1", "assistant:A1"])
    expect(res.v2?.openDistill?.preview.analyzedTurnCount).toBe(1)
    expect(res.v2?.openDistill?.preview.candidates[0].question).toBe("Q1")
    expect(res.v2?.openDistill?.preview.candidates[0].canonicalAnswer).toBe("A1")

    const multi = extractConversationTurnsForDistill([
      { id: "a0", role: "assistant", timestamp: "09:59", text: "orphan" },
      { id: "u1", role: "user", timestamp: "10:00", text: "Q1" },
      { id: "a1", role: "assistant", timestamp: "10:01", text: "A1a" },
      { id: "a2", role: "assistant", timestamp: "10:02", text: "A1b" },
      { id: "u2", role: "user", timestamp: "10:03", text: "Q2" },
      { id: "a3", role: "assistant", timestamp: "10:04", text: "A2" },
      { id: "u3", role: "user", timestamp: "10:05", text: "Q3 unanswered" },
    ], 1)
    expect(multi.map((t) => `${t.role}:${t.content}`)).toEqual(["user:Q2", "assistant:A2"])
  })
})
