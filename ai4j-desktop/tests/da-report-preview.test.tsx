import { afterEach, describe, expect, test } from "bun:test"
import React, { act } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { DaEvidenceSummaryCard } from "../src/components/iceberg/DaEvidenceSummaryCard"
import { PluginToolCard, dispatchPluginA2uiAction } from "../src/components/ai/tools/PluginToolCard"
import i18n from "../src/i18n"
import { formatDaFailureQuote, isDaEvidence, resolveDaEvidenceView, resolveDaExitSemantics } from "../src/lib/daEvidence"
import { resolveScheduleReportPath, resolveScheduleStability } from "../src/lib/daScheduleMeta"
import { resolveDoAnythingButtonAction } from "../src/lib/doAnythingA2ui"
import { extractPluginA2uiSurface } from "../src/lib/pluginToolParser"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []

afterEach(async () => {
  while (cleanups.length > 0) await cleanups.pop()?.()
})

const REPORT_TOOL = {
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
}

const buttonOf = (surface: { components: Record<string, { component?: string; action?: { "@call": { name: string; args?: Record<string, unknown> } } }> } | null) =>
  Object.values(surface?.components ?? {}).find((comp) => comp.component === "Button") ?? null

describe("do-anything card action routing", () => {
  test("routes html reports to preview, screenshots to zoom and everything else to open_file", () => {
    expect(resolveDoAnythingButtonAction("out/report.html")).toBe("open_in_preview")
    expect(resolveDoAnythingButtonAction("out/REPORT.HTM")).toBe("open_in_preview")
    expect(resolveDoAnythingButtonAction("out/report.html?v=2")).toBe("open_in_preview")
    expect(resolveDoAnythingButtonAction("shots/step-1.PNG")).toBe("zoom_image")
    expect(resolveDoAnythingButtonAction(".da/bundles/order_verify")).toBe("open_file")
    expect(resolveDoAnythingButtonAction("out/summary.json")).toBe("open_file")
  })

  test("synthesized report card emits open_in_preview while failure bundles keep open_file", () => {
    const reportButton = buttonOf(extractPluginA2uiSurface({ toolId: "r1", pluginId: "do-anything", pluginTool: "da_report", rawOutput: REPORT_TOOL.rawOutput }).surface)
    expect(reportButton?.action?.["@call"].name).toBe("open_in_preview")
    expect(reportButton?.action?.["@call"].args?.path).toBe("out/report.html")

    const runButton = buttonOf(
      extractPluginA2uiSurface({
        toolId: "r2",
        pluginId: "do-anything",
        pluginTool: "da_run",
        rawOutput:
          '[do-anything] FAIL\nJSON: {"ok":false,"exitCode":1,"mode":"run","cases":1,"passed":0,"failed":1,"steps":2,"bundles":[".da/bundles/order_verify"],"recordDir":".da/runs/r2"}',
      }).surface,
    )
    expect(runButton?.action?.["@call"].name).toBe("open_file")
  })

  test("dispatcher calls onOpenInLivePreview for open_in_preview and leaves reserved hooks inert", () => {
    const previewed: string[] = []
    expect(dispatchPluginA2uiAction("open_in_preview", { path: " out/report.html " }, { onOpenInLivePreview: (p) => previewed.push(p) })).toBe(true)
    expect(previewed).toEqual(["out/report.html"])
    expect(dispatchPluginA2uiAction("open_in_preview", { path: "out/report.html" }, {})).toBe(false)
    expect(dispatchPluginA2uiAction("open_in_preview", { path: "  " }, { onOpenInLivePreview: () => {} })).toBe(false)
    expect(dispatchPluginA2uiAction("zoom_image", { path: "shots/step-1.png" }, {})).toBe(false)
    expect(dispatchPluginA2uiAction("open_da_session", { sessionId: "s-42" }, {})).toBe(false)
    expect(dispatchPluginA2uiAction("unknown_action", { path: "x" }, { onOpenFile: () => {} })).toBe(false)
  })

  test("clicking the report button invokes onOpenInLivePreview", async () => {
    const { container, root } = installTestDom(cleanups)
    const previewed: string[] = []
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <PluginToolCard tool={REPORT_TOOL} pluginId="do-anything" pluginTool="da_report" onOpenInLivePreview={(p) => previewed.push(p)} />
        </I18nextProvider>,
      )
    })
    const reportButton = container.querySelectorAll("button").find((btn: FakeNode) => btn.textContent.includes("Open report.html"))
    expect(reportButton).toBeTruthy()
    await act(async () => { reportButton!.click() })
    expect(previewed).toEqual(["out/report.html"])
  })
})

describe("da evidence summary", () => {
  const witness = (overrides: Record<string, unknown> = {}) => ({
    evidenceId: "evidence_gaterun_1",
    kind: "witness-gate-run",
    location: ".da/witness-runs/gate-1",
    summary: "da witness FAIL `cases/order.yaml` (exit=1) 0/1 cases",
    ...overrides,
  })

  test("detects da evidence and degrades gracefully when coverage fields are absent", () => {
    expect(isDaEvidence(witness())).toBe(true)
    expect(isDaEvidence({ evidenceId: "e2", kind: "verify-command", summary: "[EXIT 0] mvn test" })).toBe(false)

    const view = resolveDaEvidenceView(witness())
    expect(view).not.toBeNull()
    expect(view?.exitCode).toBe(1)
    expect(view?.exitLabel).toBe("FAIL")
    expect(view?.target).toBe("cases/order.yaml")
    expect(view?.passedCases).toBe(0)
    expect(view?.totalCases).toBe(1)
    expect(view?.coverageScope).toBeNull()
    expect(view?.coveredModules).toEqual([])
    expect(view?.failures).toEqual([])
    expect(view?.reportPath).toBeNull()

    const html = renderToStaticMarkup(<I18nextProvider i18n={i18n}><DaEvidenceSummaryCard evidence={witness()} /></I18nextProvider>)
    expect(html).toContain('data-testid="da-evidence-card"')
    expect(html).toContain("exit 1 · FAIL")
    expect(html).not.toContain("da-evidence-coverage")
    expect(html).not.toContain("da-evidence-open-report")
    expect(html).not.toContain("da-evidence-failures")
  })

  test("renders every exit code verdict from the da contract", () => {
    expect(resolveDaExitSemantics(0)).toEqual({ label: "PASS", tone: "pass" })
    expect(resolveDaExitSemantics(1)).toEqual({ label: "FAIL", tone: "fail" })
    expect(resolveDaExitSemantics(2)).toEqual({ label: "USAGE", tone: "warn" })
    expect(resolveDaExitSemantics(3)).toEqual({ label: "INVALID", tone: "warn" })
    expect(resolveDaExitSemantics(4)).toEqual({ label: "ENV", tone: "fail" })
    expect(resolveDaExitSemantics(5)).toEqual({ label: "TIMEOUT", tone: "fail" })
    expect(resolveDaExitSemantics(null)).toEqual({ label: "", tone: "warn" })
    expect(resolveDaEvidenceView(witness({ summary: "da witness PASS `cases/order.yaml` (exit=0) 4/4 cases" }))?.exitLabel).toBe("PASS")
  })

  test("renders PARTIAL/FULL coverage, matched modules, compare tag and failed assertions", () => {
    const partial = witness({
      summary: [
        "da witness compare regressed `cases/order.yaml` (exit=1) 0/2 cases",
        '  └─ step 2 (check_db): rows[0].status equals "paid" (actual "pending")',
      ].join("\n"),
      da: {
        coverageScope: "PARTIAL",
        coveredModules: ["ai4j-desktop", "ai4j-cli"],
        coverageExplanation: "coverageScope=PARTIAL: 2 impacted module(s)",
        reportPath: ".da/witness-runs/gate-1/report.html",
      },
    })
    const view = resolveDaEvidenceView(partial)
    expect(view?.coverageScope).toBe("PARTIAL")
    expect(view?.coveredModules).toEqual(["ai4j-desktop", "ai4j-cli"])
    expect(view?.compareRegressed).toBe(true)
    expect(view?.reportPath).toBe(".da/witness-runs/gate-1/report.html")
    expect(view?.failures).toEqual([{ step: "step 2 (check_db)", check: "rows[0].status equals", expected: '"paid"', actual: '"pending"' }])
    expect(formatDaFailureQuote(view!.failures[0], view!.target)).toBe('da cases/order.yaml · step 2 (check_db) · rows[0].status equals · expected "paid" · actual "pending"')

    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}><DaEvidenceSummaryCard evidence={partial} onOpenInLivePreview={() => {}} onQuoteToComposer={() => {}} /></I18nextProvider>,
    )
    expect(html).toContain('data-da-coverage="PARTIAL"')
    expect(html).toContain("ai4j-desktop")
    expect(html).toContain("coverageScope=PARTIAL: 2 impacted module(s)")
    expect(html).toContain('data-testid="da-evidence-failures"')
    expect(html).toContain('data-testid="da-evidence-quote"')
    expect(html).toContain('data-testid="da-evidence-open-report"')

    const full = resolveDaEvidenceView(witness({ da: { coverageScope: "FULL", coveredModules: [] } }))
    expect(full?.coverageScope).toBe("FULL")
    expect(full?.coveredModules).toEqual([])
  })

  test("prefers the projected gate-run exit code and never infers coverage from summary text", () => {
    const legacy = witness({
      summary: "legacy gate passed; plan mentions PARTIAL coverage of every module (exit=1)",
      da: { exitCode: 0 },
    })
    const view = resolveDaEvidenceView(legacy)
    expect(view?.exitCode).toBe(0)
    expect(view?.exitLabel).toBe("PASS")
    expect(view?.coverageScope).toBeNull()
    expect(view?.coveredModules).toEqual([])

    const html = renderToStaticMarkup(<I18nextProvider i18n={i18n}><DaEvidenceSummaryCard evidence={legacy} /></I18nextProvider>)
    expect(html).toContain("exit 0 · PASS")
    expect(html).not.toContain("da-evidence-coverage")
    expect(html).not.toContain("da-evidence-modules")
  })

  test("quote button hands the failed assertion back to the composer", async () => {
    const { container, root } = installTestDom(cleanups)
    const quoted: string[] = []
    const evidence = witness({
      summary: 'da witness FAIL `cases/order.yaml` (exit=1)\n  └─ step 1 (open): url equals "https://a" (actual "https://b")',
    })
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <DaEvidenceSummaryCard evidence={evidence} onQuoteToComposer={(text) => quoted.push(text)} />
        </I18nextProvider>,
      )
    })
    const quoteButton = container.querySelector('[data-testid="da-evidence-quote"]')
    expect(quoteButton).toBeTruthy()
    await act(async () => { quoteButton!.click() })
    expect(quoted).toEqual(['da cases/order.yaml · step 1 (open) · url equals · expected "https://a" · actual "https://b"'])
  })
})

describe("da schedule row metadata", () => {
  const schedule = (overrides: Record<string, unknown> = {}) => ({
    scheduleId: "sched-1",
    name: "Nightly RPA",
    mode: "DETECT",
    enabled: true,
    metadata: { actionType: "do-anything", daTarget: "cases/order.yaml" },
    ...overrides,
  })

  test("reads the report path from metadata or the last run summary", () => {
    expect(resolveScheduleReportPath(schedule({ metadata: { lastReportPath: "runs/a/report.html" } }))).toBe("runs/a/report.html")
    expect(resolveScheduleReportPath(schedule({ lastRunSummary: "RPA PASS `cases/order.yaml` (1/1 cases) · report=runs/b/report.html" }))).toBe("runs/b/report.html")
    expect(resolveScheduleReportPath(schedule({ lastRunSummary: "RPA PASS `cases/order.yaml` (1/1 cases)" }))).toBeNull()
    expect(resolveScheduleReportPath(schedule())).toBeNull()
  })

  test("derives stability from recent finished runs unless metadata declares it", () => {
    const run = (status: string, createdAtEpochMs: number) => ({ scheduleRunId: `run-${createdAtEpochMs}`, scheduleId: "sched-1", status, createdAtEpochMs })
    expect(resolveScheduleStability(schedule(), [run("COMPLETED", 3), run("COMPLETED", 2)])).toBe("stable_pass")
    expect(resolveScheduleStability(schedule(), [run("FAILED", 3), run("FAILED", 2)])).toBe("stable_fail")
    expect(resolveScheduleStability(schedule(), [run("FAILED", 3), run("COMPLETED", 2)])).toBe("flaky")
    expect(resolveScheduleStability(schedule(), [run("SKIPPED", 1)])).toBeNull()
    expect(resolveScheduleStability(schedule(), [])).toBeNull()
    expect(resolveScheduleStability(schedule({ metadata: { stability: "flaky" } }), [run("COMPLETED", 1)])).toBe("flaky")
    expect(resolveScheduleStability(schedule(), [run("COMPLETED", 1), { scheduleRunId: "other", scheduleId: "sched-2", status: "FAILED", createdAtEpochMs: 9 }])).toBe("stable_pass")
  })
})
