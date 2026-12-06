import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { KnowledgeDistillModal } from "./components/KnowledgeDistillModal.js"
import { KnowledgeMcpModal } from "./components/KnowledgeMcpModal.js"
import { KnowledgeModal } from "./components/KnowledgeModal.js"
import { KnowledgeModelsModal } from "./components/KnowledgeModelsModal.js"
import { KnowledgeTuneModal } from "./components/KnowledgeTuneModal.js"
import { KnowledgeWikiModal } from "./components/KnowledgeWikiModal.js"
import { clipDisplayWidth, stringDisplayWidth } from "./lib/displayWidth.js"
import { createDemoKnowledgeClient } from "./lib/kbState.js"
import { createDemoKnowledgeV2Client } from "./lib/kbV2Client.js"
import { createDemoKnowledgeV3Client } from "./lib/kbV3Client.js"
import { buildModelsModalOptions } from "./lib/kbV3State.js"
import { BUILTIN_THEMES } from "./theme/themes.js"

function assertFits80x24(frame: string, expectedFragments: string[]) {
  const lines = frame.replace(/\r?\n$/, "").split(/\r?\n/)
  expect(lines.length).toBeLessThanOrEqual(24)
  for (const line of lines) {
    expect(stringDisplayWidth(line)).toBeLessThanOrEqual(80)
  }
  for (const frag of expectedFragments) {
    expect(frame).toContain(frag)
  }
}

describe("Wave 1 W1-5: 80x24 Terminal Geometry, CJK Display Width & Wiki Scroll/Links", () => {
  test("TUI-P1-7: East Asian display width & all 6 Knowledge modals fit 80x24 with header/body/footer visible", async () => {
    expect(stringDisplayWidth("知识库")).toBe(6)
    expect(stringDisplayWidth("🔒测试")).toBe(6)
    const clippedZh = clipDisplayWidth("企业架构知识库检索系统设计文档", 10)
    expect(stringDisplayWidth(clippedZh)).toBeLessThanOrEqual(10)
    expect(clippedZh.endsWith("…")).toBe(true)

    const theme = BUILTIN_THEMES[0]
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const v2Demo = createDemoKnowledgeV2Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const v3Demo = createDemoKnowledgeV3Client({ getDatasets: () => datasets, stepDelayMs: 0 })

    // 1. KnowledgeModal at 80x24
    const s1 = await testRender(
      () => (
        <KnowledgeModal
          open={true} theme={theme} datasets={datasets} mountedDatasetIds={["project-docs"]}
          retrievalMode="TOOL_AUTO" onToggleMount={async () => {}} onSyncDataset={async () => "ok"}
          onSearch={(q) => kbClient.search({ query: q })} onInsertCitation={() => {}} onClose={() => {}}
        />
      ),
      { width: 80, height: 24 },
    )
    await Bun.sleep(30); await s1.renderOnce()
    assertFits80x24(s1.captureCharFrame(), ["Knowledge Base", "Pipeline:", "/kb"])
    s1.renderer.destroy()

    // 2. KnowledgeMcpModal at 80x24
    const mcpCfg = await v2Demo.getMcpConfig({ sessionId: "s-80" })
    const s2 = await testRender(
      () => <KnowledgeMcpModal open={true} theme={theme} config={mcpCfg} onCopyTarget={async () => "ok"} onClose={() => {}} />,
      { width: 80, height: 24 },
    )
    await Bun.sleep(30); await s2.renderOnce()
    assertFits80x24(s2.captureCharFrame(), ["Knowledge MCP Server", "kb_get_wiki_page", "/kb mcp"])
    s2.renderer.destroy()

    // 3. KnowledgeDistillModal at 80x24
    const preview = await v2Demo.previewDistill({
      datasetId: "project-docs",
      turns: [{ role: "user", content: "Q" }, { role: "assistant", content: "A" }],
    })
    const s3 = await testRender(
      () => (
        <KnowledgeDistillModal
          open={true} theme={theme}
          state={{ dataset: datasets[1], preview, candidates: preview.candidates, selectedIdx: 0, mergeToWiki: false, committing: false, statusMsg: null, statusError: false }}
          onSelectIdx={() => {}} onToggleCandidate={() => {}} onEditCandidate={() => {}} onCommit={() => {}} onClose={() => {}}
        />
      ),
      { width: 80, height: 24 },
    )
    await Bun.sleep(30); await s3.renderOnce()
    assertFits80x24(s3.captureCharFrame(), ["Knowledge Distill Approval", "Candidates", "/kb distill"])
    s3.renderer.destroy()

    // 4. KnowledgeTuneModal at 80x24
    const est = await v2Demo.estimateAutoTune("project-docs", { mode: "FAST_RETRIEVAL" })
    const rep = await v2Demo.runAutoTune("project-docs", { mode: "FAST_RETRIEVAL" })
    const s4 = await testRender(
      () => (
        <KnowledgeTuneModal
          open={true} theme={theme}
          state={{ dataset: datasets[1], mode: "FAST_RETRIEVAL", useLlmJudge: false, generateQa: false, phase: "report", evalDataset: null, estimate: est, progress: null, report: rep, selectedVariantIdx: 0, pendingApplyVariant: null, pendingApplySaved: false, applyResult: null, statusMsg: null, statusError: false }}
          onSelectVariant={() => {}} onCancelRun={() => {}} onApply={() => {}} onConfirmReindex={() => {}}
          onCancelReindexConfirm={() => {}} onSwitchMode={() => {}} onRerun={() => {}} onGenerateQa={() => {}} onClose={() => {}}
        />
      ),
      { width: 80, height: 24 },
    )
    await Bun.sleep(30); await s4.renderOnce()
    assertFits80x24(s4.captureCharFrame(), ["AI Auto-Tune", "Estimate:", "/kb tune"])
    s4.renderer.destroy()

    // 5. KnowledgeModelsModal at 80x24
    const disc = await v3Demo.discoverModels()
    const s5 = await testRender(
      () => (
        <KnowledgeModelsModal
          open={true} theme={theme}
          state={{ loading: false, applying: false, pendingReindexDatasetIds: ["project-docs"], discovered: disc, options: buildModelsModalOptions(disc), selectedIdx: 0, statusMsg: null, statusError: false }}
          onSelectIdx={() => {}} onApply={() => {}} onReindexPending={() => {}} onRefresh={() => {}} onClose={() => {}}
        />
      ),
      { width: 80, height: 24 },
    )
    await Bun.sleep(30); await s5.renderOnce()
    assertFits80x24(s5.captureCharFrame(), ["Knowledge Models & Discovery", "Reindex Required", "/kb models"])
    s5.renderer.destroy()

    // 6. Zero hardcoded hex colors across all newly added/updated production files
    const hexRe = /#[0-9a-fA-F]{3,8}\b/
    for (const rel of [
      "src/client/httpClientUtils.ts",
      "src/lib/displayWidth.ts",
      "src/lib/slashCommands.ts",
      "src/lib/kbIngestHelpers.ts",
      "src/components/KnowledgeModalSearchPane.tsx",
      "src/components/KnowledgeWikiBanners.tsx",
      "src/components/ToastOverlay.tsx",
    ]) {
      expect(hexRe.test(readFileSync(join(process.cwd(), rel), "utf8"))).toBe(false)
    }
  })

  test("TUI-P1-8: KnowledgeWikiModal 80x24 layout, PageUp/PageDown/Ctrl+D/U scrolling, [[wikilink]] jump & mirroring lock", async () => {
    const theme = BUILTIN_THEMES[0]
    const kbClient = createDemoKnowledgeClient()
    const datasets = await kbClient.listDatasets()
    const v3Demo = createDemoKnowledgeV3Client({ getDatasets: () => datasets, stepDelayMs: 0 })
    const idx = await v3Demo.getWikiIndex("project-docs")
    const basePage = await v3Demo.getWikiPage("project-docs", "hybrid-retrieval", true)
    const longPage = {
      ...basePage,
      markdownBody: Array.from({ length: 18 }, (_, i) => `BodyLine-${i + 1}: 知识图谱与混合检索说明`).join("\n"),
    }

    const jumpedSlugs: string[] = []
    const s6 = await testRender(
      () => (
        <KnowledgeWikiModal
          open={true} theme={theme}
          state={{ dataset: datasets[1], phase: "browse", index: idx, selectedIdx: 1, selectedPage: longPage, pageLoading: false, estimate: null, incremental: true, progress: null, compileResult: null, mirrorResult: null, statusMsg: null, statusError: false }}
          onSelectRow={() => {}} onOpenSlug={(slug) => jumpedSlugs.push(slug)}
          onRequestEstimate={() => {}} onStartCompile={() => {}} onCancelCompile={() => {}}
          onDismissCompileConfirm={() => {}} onSyncMirror={() => {}} onRefresh={() => {}} onClose={() => {}}
        />
      ),
      { width: 80, height: 24 },
    )
    await Bun.sleep(30); await s6.renderOnce()
    const wikiTop = s6.captureCharFrame()
    assertFits80x24(wikiTop, ["Knowledge Wiki", "BodyLine-1:", "/kb wiki"])
    expect(wikiTop).not.toContain("BodyLine-18:")

    for (let i = 0; i < 9; i++) {
      s6.mockInput.pressKey("d", { ctrl: true })
      await Bun.sleep(10)
    }
    await s6.renderOnce()
    expect(s6.captureCharFrame()).toContain("BodyLine-18:")

    for (let i = 0; i < 9; i++) {
      s6.mockInput.pressKey("u", { ctrl: true })
      await Bun.sleep(10)
    }
    await s6.renderOnce()
    expect(s6.captureCharFrame()).toContain("BodyLine-1:")

    s6.mockInput.pressKey("1")
    await Bun.sleep(20)
    expect(jumpedSlugs).toEqual(["knowledge-wiki"])
    s6.renderer.destroy()

    let lockedActionFired = false
    const sMirror = await testRender(
      () => (
        <KnowledgeWikiModal
          open={true} theme={theme}
          state={{ dataset: datasets[1], phase: "mirroring", index: idx, selectedIdx: 0, selectedPage: null, pageLoading: false, estimate: null, incremental: true, progress: null, compileResult: null, mirrorResult: null, statusMsg: "Syncing...", statusError: false }}
          onSelectRow={() => { lockedActionFired = true }} onRequestEstimate={() => {}} onStartCompile={() => {}}
          onCancelCompile={() => {}} onDismissCompileConfirm={() => {}} onSyncMirror={() => {}} onRefresh={() => {}}
          onClose={() => { lockedActionFired = true }}
        />
      ),
      { width: 80, height: 24 },
    )
    await Bun.sleep(25)
    sMirror.mockInput.pressEscape()
    sMirror.mockInput.pressKey("j")
    await Bun.sleep(25)
    expect(lockedActionFired).toBe(false)
    sMirror.renderer.destroy()
  })
})
