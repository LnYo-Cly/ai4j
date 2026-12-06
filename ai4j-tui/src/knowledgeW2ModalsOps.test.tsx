import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join, resolve } from "node:path"
import { createSignal } from "solid-js"
import { App } from "./App.js"
import { HttpKnowledgeClient } from "./client/knowledgeClient.js"
import { KnowledgeDistillModal } from "./components/KnowledgeDistillModal.js"
import { KnowledgeMcpModal } from "./components/KnowledgeMcpModal.js"
import { KnowledgeModal } from "./components/KnowledgeModal.js"
import { KnowledgeTuneModal } from "./components/KnowledgeTuneModal.js"
import { formatCliHelp } from "./index.js"
import { makeFakeAppHarness } from "./knowledgeTestHarness.js"
import { executeKbCommand, parseKbCommand } from "./lib/kbCommands.js"
import { createDemoKnowledgeClient } from "./lib/kbState.js"
import { createDemoKnowledgeV2Client } from "./lib/kbV2Client.js"
import { extractMcpCopyPayload, type McpCopyTarget } from "./lib/kbV2Commands.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

describe("Wave 2 W2-4: Modal Polish, /kb inspect|delete, Discoverability & Bilingual Docs Drift Gate", () => {
  test("KnowledgeModal V3 badges/scope/non-LINKED_FOLDER r guard, Tune loading/Enter/applying, MCP reopen/Shift+Tab/6 deduped, Distill textarea", async () => {
    const theme = BUILTIN_THEMES[0]
    const kbClient = createDemoKnowledgeClient()
    const datasets = (await kbClient.listDatasets()).map((d) =>
      d.id === "project-docs" ? { ...d, reindexRequired: true } : d,
    )

    // 1. KnowledgeModal: V3 badges, non-LINKED_FOLDER 'r' guard, and search scope toggle
    const syncCalls: string[] = []
    const searchScopes: Array<string[] | undefined> = []
    const kmSetup = await testRender(
      () => (
        <KnowledgeModal
          open={true}
          theme={theme}
          datasets={datasets}
          mountedDatasetIds={["project-docs"]}
          retrievalMode="TOOL_AUTO"
          onToggleMount={async () => {}}
          onSyncDataset={async (id) => { syncCalls.push(id); return `Synced ${id}` }}
          onReindexDataset={async (id) => `Reindexed ${id}`}
          onSearch={async (q, ids) => {
            searchScopes.push(ids)
            return kbClient.search({ query: q, datasetIds: ids })
          }}
          onInsertCitation={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 136, height: 32 },
    )
    await Bun.sleep(40)
    await kmSetup.renderOnce()
    // Selected index 0 is Personal Notes (UPLOAD, Local Fast)
    expect(kmSetup.captureCharFrame()).toContain("Local Fast")
    kmSetup.mockInput.pressKey("r")
    await Bun.sleep(30)
    await kmSetup.renderOnce()
    expect(syncCalls).toEqual([])
    expect(kmSetup.captureCharFrame()).toContain("not a linked folder")

    // Move to project-docs -> V3 badges + Reindex Required visible
    kmSetup.mockInput.pressKey("j")
    await Bun.sleep(30)
    await kmSetup.renderOnce()
    const dsFrame = kmSetup.captureCharFrame()
    expect(dsFrame).toContain("Semantic Enhanced")
    expect(dsFrame).toContain("Obsidian Vault")
    expect(dsFrame).toContain("wiki r3")
    expect(dsFrame).toContain("Reindex Required")

    // Back to personal-notes, press '/' to search -> Ctrl+S switches scope to All mounted (1)
    kmSetup.mockInput.pressKey("k")
    await Bun.sleep(25)
    kmSetup.mockInput.pressKey("/")
    await Bun.sleep(25)
    await kmSetup.renderOnce()
    expect(kmSetup.captureCharFrame()).toContain("Scope: Personal Notes")
    kmSetup.mockInput.pressKey("s", { ctrl: true })
    await Bun.sleep(25)
    await kmSetup.renderOnce()
    expect(kmSetup.captureCharFrame()).toContain("Scope: All mounted (1)")
    kmSetup.mockInput.typeText("fusion")
    await Bun.sleep(20)
    kmSetup.mockInput.pressEnter()
    await Bun.sleep(50)
    expect(searchScopes).toEqual([["project-docs"]])
    kmSetup.renderer.destroy()

    // 2. KnowledgeTuneModal: loading blocks d/r/g, applying footer consistent, Enter applies in report
    const v2Demo = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const est = await v2Demo.estimateAutoTune("project-docs", { mode: "FAST_RETRIEVAL" })
    const rep = await v2Demo.runAutoTune("project-docs", { mode: "FAST_RETRIEVAL" })
    let tuneBlockedCalls = 0
    let tuneApplyCalls = 0
    const [tunePhase, setTunePhase] = createSignal<"loading" | "applying" | "report">("loading")
    const tuneSetup = await testRender(
      () => (
        <KnowledgeTuneModal
          open={true}
          theme={theme}
          state={{
            dataset: datasets[1], mode: "FAST_RETRIEVAL", useLlmJudge: false, generateQa: false,
            phase: tunePhase(), evalDataset: null, estimate: est, progress: null, report: rep,
            selectedVariantIdx: 0, pendingApplyVariant: null, pendingApplySaved: false, applyResult: null,
            statusMsg: null, statusError: false,
          }}
          onSelectVariant={() => {}}
          onCancelRun={() => {}}
          onApply={() => { tuneApplyCalls++ }}
          onConfirmReindex={() => {}}
          onCancelReindexConfirm={() => {}}
          onSwitchMode={() => { tuneBlockedCalls++ }}
          onRerun={() => { tuneBlockedCalls++ }}
          onGenerateQa={() => { tuneBlockedCalls++ }}
          onClose={() => {}}
        />
      ),
      { width: 108, height: 30 },
    )
    await Bun.sleep(30)
    tuneSetup.mockInput.pressKey("d")
    tuneSetup.mockInput.pressKey("r")
    tuneSetup.mockInput.pressKey("g")
    await Bun.sleep(30)
    expect(tuneBlockedCalls).toBe(0)

    setTunePhase("applying")
    await Bun.sleep(25)
    await tuneSetup.renderOnce()
    expect(tuneSetup.captureCharFrame()).toContain("Applying profile")

    setTunePhase("report")
    await Bun.sleep(25)
    tuneSetup.mockInput.pressEnter()
    await Bun.sleep(30)
    expect(tuneApplyCalls).toBe(1)
    tuneSetup.renderer.destroy()

    // 3. KnowledgeMcpModal: reopen resets state, Shift+Tab cycles backward, 6 deduplicated targets incl. Claude/Codex Stdio
    const mcpCfg = await v2Demo.getMcpConfig({ sessionId: "s-mcp" })
    const modalTargets: McpCopyTarget[] = ["claude", "codex", "claude-stdio", "codex-stdio", "cursor", "stdio"]
    const payloadTexts = modalTargets.map((t) => extractMcpCopyPayload(mcpCfg, t).text)
    expect(new Set(payloadTexts).size).toBe(6)
    expect(extractMcpCopyPayload(mcpCfg, "claude-stdio").text).toContain("claude mcp add --transport stdio")
    expect(extractMcpCopyPayload(mcpCfg, "codex-stdio").text).toContain('command = "ai4j-cli"')

    const [mcpOpen, setMcpOpen] = createSignal(true)
    const copiedOrder: McpCopyTarget[] = []
    const mcpSetup = await testRender(
      () => (
        <KnowledgeMcpModal
          open={mcpOpen()}
          theme={theme}
          config={mcpCfg}
          onCopyTarget={async (t) => { copiedOrder.push(t); return `Copied ${t}` }}
          onClose={() => setMcpOpen(false)}
        />
      ),
      { width: 100, height: 28 },
    )
    await Bun.sleep(30)
    // Shift+Tab from index 0 wraps to last target (stdio)
    mcpSetup.mockInput.pressTab({ shift: true })
    await Bun.sleep(25)
    mcpSetup.mockInput.pressKey("c")
    await Bun.sleep(30)
    await mcpSetup.renderOnce()
    expect(copiedOrder).toEqual(["stdio"])
    expect(mcpSetup.captureCharFrame()).toContain("Copied stdio")

    // Close & reopen -> resets targetIdx to 0 (claude) and clears stale "Copied stdio" status
    setMcpOpen(false)
    await Bun.sleep(20)
    setMcpOpen(true)
    await Bun.sleep(30)
    await mcpSetup.renderOnce()
    expect(mcpSetup.captureCharFrame()).not.toContain("Copied stdio")
    mcpSetup.mockInput.pressKey("c")
    await Bun.sleep(30)
    expect(copiedOrder).toEqual(["stdio", "claude"])
    mcpSetup.renderer.destroy()

    // 4. KnowledgeDistillModal: Enter on title moves focus to multiline <textarea> answer editor
    const preview = await v2Demo.previewDistill({
      datasetId: "project-docs",
      turns: [{ role: "user", content: "Q" }, { role: "assistant", content: "Line 1" }],
    })
    const edits: Array<{ title?: string; canonicalAnswer?: string }> = []
    const distillSetup = await testRender(
      () => (
        <KnowledgeDistillModal
          open={true}
          theme={theme}
          state={{
            dataset: datasets[1], preview, candidates: preview.candidates, selectedIdx: 0,
            mergeToWiki: false, committing: false, statusMsg: null, statusError: false,
          }}
          onSelectIdx={() => {}}
          onToggleCandidate={() => {}}
          onEditCandidate={(_idx, patch) => edits.push(patch)}
          onCommit={() => {}}
          onClose={() => {}}
        />
      ),
      { width: 104, height: 30 },
    )
    await Bun.sleep(30)
    distillSetup.mockInput.pressKey("e")
    await Bun.sleep(30)
    distillSetup.mockInput.pressEnter() // moves focus from title -> multiline answer textarea
    await Bun.sleep(30)
    expect(edits.length).toBe(0)
    distillSetup.mockInput.pressEnter() // inserts newline inside textarea
    distillSetup.mockInput.typeText("Line 2 multiline")
    await Bun.sleep(30)
    distillSetup.mockInput.pressKey("s", { ctrl: true })
    await Bun.sleep(30)
    expect(edits.length).toBe(1)
    expect(edits[0].canonicalAnswer).toContain("\n")
    expect(edits[0].canonicalAnswer).toContain("Line 2 multiline")
    distillSetup.renderer.destroy()
  })

  test("/kb inspect, /kb delete, discoverability (Ctrl+P, Ctrl+/, Sidebar, --help), and PC-3 bilingual docs drift gate", async () => {
    expect(parseKbCommand("/kb inspect project-docs")).toEqual({ kind: "inspect", datasetRef: "project-docs" })
    expect(parseKbCommand("/kb delete project-docs --yes")).toEqual({ kind: "delete", datasetRef: "project-docs" })
    expect(parseKbCommand("/kb delete")?.kind).toBe("error")

    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const mount = await kbClient.setSessionMount("s1", ["project-docs"], "TOOL_AUTO")

    const inspectRes = await executeKbCommand(parseKbCommand("/kb inspect project-docs")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
    })
    expect(inspectRes.ok).toBe(true)
    expect(inspectRes.lines?.join("\n")).toContain("ParentChild → Hybrid(Vec+BM25) → Rerank")
    expect(inspectRes.lines?.join("\n")).toContain("Obsidian Vault")
    expect(inspectRes.lines?.join("\n")).toContain("rag-pipeline.md")

    const delRes = await executeKbCommand(parseKbCommand("/kb delete project-docs")!, {
      client: kbClient, workspacePath: process.cwd(), sessionId: "s1", datasets, mount,
    })
    expect(delRes.ok).toBe(true)
    expect(delRes.datasets?.some((d) => d.id === "project-docs")).toBe(false)
    expect(delRes.mount?.mountedDatasetIds).toEqual([])

    // HttpKnowledgeClient.deleteDataset issues DELETE /api/knowledge/datasets/<id>
    const seenMethods: string[] = []
    const httpKb = new HttpKnowledgeClient({
      getConnection: () => ({ baseUrl: "http://127.0.0.1:41234", workspace: "/repo", token: "tok" }),
      fetchImpl: (async (input: string | URL | Request, init?: RequestInit) => {
        seenMethods.push(`${init?.method ?? "GET"} ${String(input)}`)
        return new Response(JSON.stringify({ datasetId: "ds-1", deleted: true }), {
          status: 200, headers: { "Content-Type": "application/json" },
        })
      }) as unknown as typeof fetch,
    })
    expect((await httpKb.deleteDataset("ds-1")).deleted).toBe(true)
    expect(seenMethods[0]).toContain("DELETE http://127.0.0.1:41234/api/knowledge/datasets/ds-1")

    // CLI --help discoverability
    const helpText = formatCliHelp()
    for (const token of ["/kb", "/kb sync|reindex", "/kb inspect|delete", "/kb wiki", "/kb models", "/kb tune|distill", "/kb mcp"]) {
      expect(helpText).toContain(token)
    }

    // App discoverability: Sidebar, Ctrl+P palette, Ctrl+/ shortcuts
    const freshKb = createDemoKnowledgeClient()
    const { client } = makeFakeAppHarness(freshKb)
    const appSetup = await testRender(() => <App client={client} />, { width: 140, height: 38 })
    await Bun.sleep(60)
    await appSetup.renderOnce()
    expect(appSetup.captureCharFrame()).toContain("KB")
    expect(appSetup.captureCharFrame()).toContain("/kb")

    appSetup.mockInput.pressKey("p", { ctrl: true })
    await Bun.sleep(30)
    appSetup.mockInput.typeText("Knowledge")
    await Bun.sleep(30)
    await appSetup.renderOnce()
    const palFrame = appSetup.captureCharFrame()
    expect(palFrame).toContain("Knowledge Wiki")
    expect(palFrame).toContain("Knowledge Models")
    expect(palFrame).toContain("Knowledge AI Auto-Tune")
    expect(palFrame).toContain("Knowledge MCP Server")
    appSetup.mockInput.pressEscape()
    await Bun.sleep(40)

    appSetup.mockInput.pressKey("/", { ctrl: true })
    await Bun.sleep(30)
    await appSetup.renderOnce()
    const scFrame = appSetup.captureCharFrame()
    expect(scFrame).toContain("/kb wiki")
    expect(scFrame).toContain("/kb tune")
    expect(scFrame).toContain("/kb reindex")
    appSetup.renderer.destroy()

    // PC-3: Bilingual docs drift positive control (ZH & EN knowledge-base.md)
    const repoRoot = resolve(process.cwd(), "..")
    const docPaths = [
      join(repoRoot, "docs-site", "docs", "products", "coding-agent", "knowledge-base.md"),
      join(repoRoot, "docs-site", "i18n", "en", "docusaurus-plugin-content-docs", "current", "products", "coding-agent", "knowledge-base.md"),
    ]
    for (const p of docPaths) {
      const content = readFileSync(p, "utf8")
      expect(content).not.toContain("maxMatches")
      for (const req of [
        "maxResults", "documentId", "outputMode",
        "/kb reindex", "/kb delete", "/kb inspect",
        "ai4j-cli doctor", "GET /doctor",
        "/api/knowledge/paths/inspect", "localFilePath", "20 MiB",
        "KnowledgeMountPill", "TOOL_AUTO", "PRE_RETRIEVE",
      ]) {
        expect(content).toContain(req)
      }
    }

    // Zero hardcoded hex colors in new W2-4 production files
    const hexRe = /#[0-9a-fA-F]{3,8}\b/
    for (const rel of [
      "src/components/MessageCitationsBlock.tsx",
      "src/lib/kbOpsCommands.ts",
      "src/components/KnowledgeModal.tsx",
      "src/components/KnowledgeModalSearchPane.tsx",
    ]) {
      expect(hexRe.test(readFileSync(join(process.cwd(), rel), "utf8"))).toBe(false)
    }
  })
})
