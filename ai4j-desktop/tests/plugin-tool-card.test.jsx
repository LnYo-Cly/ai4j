import { describe, expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { ToolCallCard } from "../src/components/ai/AgentBlocks"
import { BuiltInToolDetailCard } from "../src/components/ai/tools/BuiltInToolCards"
import { dispatchPluginA2uiAction } from "../src/components/ai/tools/PluginToolCard"
import {
  extractPluginA2uiSurface,
  formatPluginCollapsedSubtitle,
  parsePluginArgPills,
  splitPluginOutput,
} from "../src/lib/pluginToolParser"
import { classifyToolArchetype } from "../src/lib/toolParsers"

describe("Plugin Tool Classification, Compact Card & A2UI Rendering", () => {
  test("classifies plugin__* distinctly from mcp__* without regressing MCP", () => {
    const pluginCls = classifyToolArchetype("plugin__do-anything__da_run", "plugin__do-anything__da_run")
    expect(pluginCls.archetype).toBe("plugin")
    expect(pluginCls.verbKey).toBe("tools.verbs.plugin_call")
    expect(pluginCls.pluginId).toBe("do-anything")
    expect(pluginCls.pluginTool).toBe("da_run")
    expect(pluginCls.mcpServer).toBeUndefined()

    const mcpCls = classifyToolArchetype("mcp__github__list_prs", "mcp__github__list_prs")
    expect(mcpCls.archetype).toBe("mcp")
    expect(mcpCls.verbKey).toBe("tools.verbs.mcp_call")
    expect(mcpCls.mcpServer).toBe("github")
    expect(mcpCls.mcpTool).toBe("list_prs")
    expect(mcpCls.pluginId).toBeUndefined()
  })

  test("parsePluginArgPills collapses shallow objects like vars into compact inline pills", () => {
    const pills = parsePluginArgPills(
      JSON.stringify({
        mode: "run",
        target: "cases/checkout.yaml",
        vars: { env: "staging", user: "qa_bot" },
        traceSteps: true,
      }),
    )
    expect(pills.map((p) => p.key)).toEqual(["mode", "target", "vars", "traceSteps"])
    const varsPill = pills.find((p) => p.key === "vars")
    expect(varsPill?.display).toBe("env=staging, user=qa_bot")
    expect(varsPill?.isLong).toBe(false)
  })

  test("splitPluginOutput strips ANSI, decorative rules, and tucks trailing JSON trailer cleanly", () => {
    const raw = [
      "\x1b[32m[do-anything] PASS · 1/1 cases · 3/3 steps · 42 ms (exit 0)\x1b[0m",
      "────────────────────────────────────────────────────────────",
      "✓ PASS  cases/checkout.yaml [checkout] 42 ms (3 steps)",
      'JSON: {"ok":true,"exitCode":0,"mode":"run","cases":1,"passed":1,"failed":0,"steps":3,"durationMs":42}',
    ].join("\n")

    const split = splitPluginOutput(raw)
    expect(split.cleanText).not.toContain("────")
    expect(split.cleanText).not.toContain("JSON:")
    expect(split.cleanText).toContain("checkout")
    expect(split.structuredJson?.ok).toBe(true)
    expect(split.structuredJson?.durationMs).toBe(42)
    expect(split.rawJsonText).toContain('"durationMs": 42')
  })

  test("extractPluginA2uiSurface renders explicit A2UI envelopes and rejects non-A2UI components arrays", () => {
    const envelopeOutput = JSON.stringify({
      ok: true,
      a2ui: {
        version: "1.0",
        createSurface: {
          surfaceId: "custom-plugin-view",
          title: "Custom Plugin Report",
          rootId: "root",
          components: [
            { id: "root", component: "Card", children: ["b1", "m1"] },
            { id: "b1", component: "FormStatusBanner", tone: "success", message: "Synced 12 records" },
            { id: "m1", component: "KeyValueMetric", label: "Synced", value: "12", tone: "pass" },
          ],
        },
      },
    })

    const res = extractPluginA2uiSurface({
      toolId: "c1",
      pluginId: "custom-sync",
      pluginTool: "sync_now",
      rawOutput: envelopeOutput,
    })
    expect(res.surface).not.toBeNull()
    expect(res.surface?.surfaceId).toBe("custom-plugin-view")

    const html = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "c1",
          verb: "plugin__custom-sync__sync_now",
          rawName: "plugin__custom-sync__sync_now",
          target: "sync_now",
          arguments: '{"dryRun":false}',
          rawOutput: envelopeOutput,
          summary: "",
          status: "done",
          durationMs: 28,
        }}
      />,
    )
    expect(html).toContain('data-plugin-tool-card="custom-sync"')
    expect(html).toContain('data-plugin-a2ui="true"')
    expect(html).toContain("Synced 12 records")
    expect(html).toContain('data-plugin-raw-json-toggle="true"')
    expect(html).not.toContain("MCP ·")
    expect(html).not.toContain('data-plugin-raw-json-body="true"')

    // Negative control (F-02): non-A2UI plugin JSON with arbitrary `components` arrays (strings or Jira-style `{id, name}` objects)
    for (const payload of [
      { components: ["auth", "billing"], summary: "2 components healthy" },
      { components: [{ id: "1001", name: "auth" }], summary: "1 Jira component" },
    ]) {
      const nonA2ui = extractPluginA2uiSurface({
        toolId: "c2",
        pluginId: "service-health",
        pluginTool: "inspect",
        rawOutput: JSON.stringify(payload),
      })
      expect(nonA2ui.surface).toBeNull()
    }

    // Negative control (F-01): unrelated plugins with common keys must NOT synthesize do-anything cards
    for (const payload of [
      { mode: "run", jobId: "123" },
      { ok: true, action: "doctor", healthy: true },
      { action: "export", file: "out.csv" },
      { report: "All 5 checks passed." },
    ]) {
      const unrelated = extractPluginA2uiSurface({
        toolId: "c3",
        pluginId: "other-tool",
        pluginTool: "check_env",
        rawOutput: JSON.stringify(payload),
      })
      expect(unrelated.surface).toBeNull()
    }
  })

  test("renders do-anything da_run, da_session, and da_report through real A2UI SurfaceRenderer without dropping diagnostics", () => {
    const failOutput = [
      "[do-anything] FAIL · 0/1 cases · 1 failed · 1/2 steps · 118 ms (exit 1)",
      "────────────────────────────────────────────────────────────",
      "✗ FAIL  cases/order_verify.yaml [order_verify] 118 ms (2 steps)",
      '  └─ step 2 (check_db): rows[0].status equals "paid" (actual "pending")',
      "  └─ bundle: .da/bundles/order_verify",
      'JSON: {"ok":false,"exitCode":1,"mode":"run","cases":1,"passed":0,"failed":1,"errored":0,"steps":2,"durationMs":118,"bundles":[".da/bundles/order_verify"]}',
    ].join("\n")

    const tool = {
      id: "da-fail-1",
      verb: "plugin__do-anything__da_run",
      rawName: "plugin__do-anything__da_run",
      target: "cases/order_verify.yaml",
      arguments: '{"mode":"run","target":"cases/order_verify.yaml","vars":{"env":"staging"}}',
      rawOutput: failOutput,
      summary: "",
      status: "error",
      durationMs: 118,
    }

    const collapsedHtml = renderToStaticMarkup(<ToolCallCard tool={tool} processMode="concise" />)
    expect(collapsedHtml).toContain("do-anything / da_run")
    expect(collapsedHtml).toContain("cases/order_verify.yaml")
    expect(collapsedHtml).not.toContain("MCP")

    const expandedHtml = renderToStaticMarkup(<BuiltInToolDetailCard tool={tool} />)
    expect(expandedHtml).toContain('data-plugin-arg-pills="true"')
    expect(expandedHtml).toContain("env=staging")
    expect(expandedHtml).toContain('data-plugin-a2ui="true"')
    expect(expandedHtml).toContain('data-a2ui-grid="metrics"')
    expect(expandedHtml).toContain('role="progressbar"')
    expect(expandedHtml).toContain("Failed Assertions")
    expect(expandedHtml).toContain("rows[0].status")
    expect(expandedHtml).toContain("pending")
    expect(expandedHtml).toContain("Bundle: order_verify")
    expect(expandedHtml).not.toContain("MCP ·")

    // cases === 0 filterError preserves diagnostics text
    const zeroCaseHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "da-err-0",
          verb: "plugin__do-anything__da_run",
          rawName: "plugin__do-anything__da_run",
          target: "cases/",
          arguments: '{"mode":"run","target":"cases/","tag":"missing"}',
          rawOutput:
            '[do-anything] INVALID (exit 3)\n! No cases matched tag "missing"\nJSON: {"ok":false,"exitCode":3,"mode":"run","cases":0,"passed":0,"failed":0,"errored":0,"filterError":"No cases matched tag missing"}',
          summary: "",
          status: "error",
          durationMs: 4,
        }}
      />,
    )
    expect(zeroCaseHtml).toContain("No cases matched tag")

    // da_session list & step preserve body lines inside synthesized surface
    const listHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "da-list-1",
          verb: "plugin__do-anything__da_session",
          rawName: "plugin__do-anything__da_session",
          target: "list",
          arguments: '{"action":"list"}',
          rawOutput:
            '[do-anything session] OK · list (exit 0)\nActive:  1 session(s)\n  • s-42\nJSON: {"ok":true,"exitCode":0,"action":"list","count":1}',
          summary: "",
          status: "done",
          durationMs: 6,
        }}
      />,
    )
    expect(listHtml).toContain("s-42")

    // da_report HTML build renders Open report.html A2UI button and open_file dispatch invokes callback
    const reportHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "da-rep-1",
          verb: "plugin__do-anything__da_report",
          rawName: "plugin__do-anything__da_report",
          target: "out/rec",
          arguments: '{"action":"build","recordDir":"out/rec","outPath":"out/report.html"}',
          rawOutput:
            '[do-anything report] OK\nJSON: {"ok":true,"report":"out/report.html","passed":3,"failed":0,"images_embedded":4,"bytes":15360}',
          summary: "",
          status: "done",
          durationMs: 35,
        }}
      />,
    )
    expect(reportHtml).toContain("Open report.html")
    expect(reportHtml).toContain("15.0 KB")

    const openedPaths = []
    expect(dispatchPluginA2uiAction("open_file", { path: "out/report.html" }, { onOpenFile: (p) => openedPaths.push(p) })).toBe(true)
    expect(openedPaths).toEqual(["out/report.html"])
    expect(dispatchPluginA2uiAction("open_file", { path: "out/report.html" }, {})).toBe(false)

    // da_report doctor (installed & missing) + da_session replay
    const doctorReadyHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "da-doc-1",
          verb: "plugin__do-anything__da_report",
          rawName: "plugin__do-anything__da_report",
          target: "doctor",
          arguments: '{"action":"doctor"}',
          rawOutput:
            '[do-anything doctor] READY\nJSON: {"ok":true,"action":"doctor","installed":true,"version":"da 0.3.0","binary":"da","drivers":["http","browser","desktop","redis"]}',
          summary: "",
          status: "done",
          durationMs: 12,
        }}
      />,
    )
    expect(doctorReadyHtml).toContain("READY da 0.3.0")
    expect(doctorReadyHtml).toContain("browser")
    expect(doctorReadyHtml).toContain("redis")

    const doctorMissingHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "da-doc-2",
          verb: "plugin__do-anything__da_report",
          rawName: "plugin__do-anything__da_report",
          target: "doctor",
          arguments: '{"action":"doctor"}',
          rawOutput:
            '[do-anything doctor] NOT INSTALLED\nJSON: {"ok":false,"action":"doctor","installed":false,"error":"da_not_found"}',
          summary: "",
          status: "error",
          durationMs: 5,
        }}
      />,
    )
    expect(doctorMissingHtml).toContain("Install do-anything (da)")

    const replayHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "da-sess-1",
          verb: "plugin__do-anything__da_session",
          rawName: "plugin__do-anything__da_session",
          target: "cases/erp.yaml",
          arguments: '{"action":"replay","sessionId":"s-42","casePath":"cases/erp.yaml","onFailure":"ai-heal"}',
          rawOutput:
            '[do-anything session] OK\nJSON: {"ok":true,"action":"replay","sessionId":"s-42","caseName":"erp_sync","replayedSteps":5,"healedSteps":1,"sessionAlive":true}',
          summary: "",
          status: "done",
          durationMs: 920,
        }}
      />,
    )
    expect(replayHtml).toContain("0-Token Replayed")
    expect(replayHtml).toContain("AI-Healed")
    expect(replayHtml).toContain("5 0-token 1 healed")
  })

  test("degrades gracefully on plain text, pure JSON without summary, malformed args, and preserves MCP card", () => {
    const plainHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "plain-1",
          verb: "plugin__jina-reader__jina_read_url",
          rawName: "plugin__jina-reader__jina_read_url",
          target: "https://example.com",
          arguments: "{bad json",
          rawOutput: "# Example Page\nClean markdown body.",
          summary: "",
          status: "done",
          durationMs: 50,
        }}
      />,
    )
    expect(plainHtml).toContain('data-plugin-tool-card="jina-reader"')
    expect(plainHtml).toContain("Clean markdown body.")
    expect(plainHtml).not.toContain('data-plugin-a2ui="true"')
    expect(plainHtml).not.toContain("MCP ·")

    // Pure JSON with no string summary/content/a2ui (including object/array values for `summary`/`content`)
    // must never coerce to "[object Object]" and auto-expands raw JSON body so the card is never blank
    const bareJsonHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "bare-json-1",
          verb: "plugin__github-ops__github_repo_inspect",
          rawName: "plugin__github-ops__github_repo_inspect",
          target: "LnYo-Cly/ai4j",
          arguments: '{"repo":"LnYo-Cly/ai4j"}',
          rawOutput: '{"stars":128,"openIssues":4,"summary":{"total":3},"content":[{"type":"text","text":"ok"}]}',
          summary: "",
          status: "done",
          durationMs: 30,
        }}
      />,
    )
    expect(bareJsonHtml).toContain('data-plugin-raw-json-body="true"')
    expect(bareJsonHtml).toContain("128")
    expect(bareJsonHtml).not.toContain("[object Object]")

    // Negative control: mcp__* still renders as MCP card
    const mcpHtml = renderToStaticMarkup(
      <BuiltInToolDetailCard
        tool={{
          id: "mcp-1",
          verb: "mcp__github__list_prs",
          rawName: "mcp__github__list_prs",
          target: "list_prs",
          arguments: '{"repo":"LnYo-Cly/ai4j"}',
          rawOutput: "[]",
          summary: "",
          status: "done",
          durationMs: 20,
        }}
      />,
    )
    expect(mcpHtml).toContain("MCP / github / list_prs")
    expect(mcpHtml).not.toContain("data-plugin-tool-card=")

    expect(
      formatPluginCollapsedSubtitle({
        id: "s1",
        verb: "plugin__do-anything__da_session",
        rawName: "plugin__do-anything__da_session",
        arguments: '{"action":"replay","casePath":"cases/erp.yaml"}',
        rawOutput: 'JSON: {"ok":true,"action":"replay","replayedSteps":5,"healedSteps":1,"sessionAlive":true}',
      }),
    ).toContain("5 0-token 1 healed")
  })
})
