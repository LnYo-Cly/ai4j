import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { CenterLedgerPane } from "../src/components/control-plane/CenterLedgerPane"
import {
  resolveRecommendedDependsOrder,
  splitOverlapPath,
  SurfaceOverlapAdvisoryStrip,
} from "../src/components/control-plane/SurfaceOverlapAdvisoryStrip"
import { ProjectLedgerView } from "../src/components/iceberg/ProjectLedgerView"
import { TaskInspectDrawerPane } from "../src/components/iceberg/TaskInspectDrawerPane"
import i18n from "../src/i18n"
import { icebergEn, icebergZh } from "../src/i18n/locales/viewsIceberg"
import {
  executeOverlapDependsOn,
  executeOverlapSteer,
  OverlapNoActiveExecutionError,
  resolveTargetActiveExecution,
} from "../src/lib/surfaceOverlapActions"
import { matchLocalPreCreateOverlaps, parseDraftSurfacePaths } from "../src/lib/surfaceOverlapPreview"

describe("Built-in SDK Harness Surface Overlap Governance UI (#4998)", () => {
  test("i18n overlap locale keys have strict 1:1 zh/en parity and overlap sources satisfy Wave 3B hygiene", () => {
    const zhKeys = Object.keys(icebergZh.overlap).sort()
    const enKeys = Object.keys(icebergEn.overlap).sort()
    expect(zhKeys).toEqual(enKeys)
    expect(zhKeys.length).toBeGreaterThanOrEqual(25)
    for (const k of zhKeys) {
      expect(icebergZh.overlap[k].trim().length).toBeGreaterThan(0)
      expect(icebergEn.overlap[k].trim().length).toBeGreaterThan(0)
    }

    const root = resolve(import.meta.dir, "..")
    const cleanFiles = [
      "src/components/control-plane/SurfaceOverlapAdvisoryStrip.tsx",
      "src/lib/surfaceOverlapActions.ts",
      "src/lib/surfaceOverlapPreview.ts",
      "src/components/iceberg/ProjectLedgerView.tsx",
      "src/components/iceberg/TaskInspectDrawerPane.tsx",
    ]
    for (const rel of cleanFiles) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese`).toBe(false)
      expect(/\b(bg|text|border|divide)-zinc-\d{2,3}\b/.test(src), `${rel} must use --ai4j-* tokens`).toBe(false)
      expect(/#[0-9a-fA-F]{6}\b/.test(src), `${rel} must not contain raw #hex colors`).toBe(false)
    }
  })

  test("SurfaceOverlapAdvisoryStrip collapses to 1-line summary by default, orders IN_REVIEW before ACTIVE, and shows clear details when expanded", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      expect(splitOverlapPath("payment-core/src/main/java/com/acme/pay/RetryIdempotencyGuard.java")).toEqual({
        name: "RetryIdempotencyGuard.java",
        dir: "payment-core/…/pay",
      })
      expect(
        resolveRecommendedDependsOrder({
          taskId: "T-204",
          status: "IN_REVIEW",
          targetTaskId: "T-211",
          targetStatus: "ACTIVE",
          paths: [],
          confidence: "high",
          source: "submit_bundle",
        }),
      ).toEqual({ waiterId: "T-211", leaderId: "T-204" })

      const sampleOverlaps = [
        {
          taskId: "T-204",
          title: "Fix retry idempotency",
          status: "IN_REVIEW",
          nodeId: "local-worktree",
          targetTaskId: "T-211",
          targetTitle: "Currency export",
          targetStatus: "ACTIVE",
          targetNodeId: "edge-build-2",
          paths: ["payment-core/src/main/java/com/acme/pay/RetryIdempotencyGuard.java"],
          confidence: "high",
          source: "submit_bundle",
        },
        {
          taskId: "T-211",
          title: "Currency export",
          status: "ACTIVE",
          nodeId: "edge-build-2",
          targetTaskId: "T-215",
          targetTitle: "Remove webhook V1",
          targetStatus: "PLANNED",
          targetNodeId: "local",
          paths: ["payment-core/pom.xml"],
          confidence: "low",
          source: "active_plan",
        },
      ]

      const collapsedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SurfaceOverlapAdvisoryStrip
            overlaps={sampleOverlaps}
            truncated={true}
            cap={64}
            onAddDependsOn={() => {}}
            onSteerOverlap={() => {}}
          />
        </I18nextProvider>,
      )
      expect(collapsedHtml).toContain("surface-overlap-strip")
      expect(collapsedHtml).toContain("RetryIdempotencyGuard.java")
      expect(collapsedHtml).toContain("surface-overlap-expand")
      expect(collapsedHtml).toContain("surface-overlap-truncated")
      expect(collapsedHtml).not.toContain("surface-overlap-details")
      expect(collapsedHtml).not.toContain("pom.xml")
      expect(/[\u4e00-\u9fff]/.test(collapsedHtml)).toBe(false)

      const expandedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SurfaceOverlapAdvisoryStrip
            overlaps={sampleOverlaps}
            defaultExpanded={true}
            onAddDependsOn={() => {}}
            onSteerOverlap={() => {}}
          />
        </I18nextProvider>,
      )
      expect(expandedHtml).toContain("surface-overlap-details")
      expect(expandedHtml).toContain("Fix retry idempotency")
      expect(expandedHtml).toContain("Currency export")
      expect(expandedHtml).toContain("overlap-depends-on-T-204-T-211")
      expect(expandedHtml).toContain("overlap-steer-T-204-T-211")
      expect(expandedHtml).toContain("surface-overlap-toggle-low")
      expect(expandedHtml).not.toContain("payment-core/pom.xml")
      expect(/[\u4e00-\u9fff]/.test(expandedHtml)).toBe(false)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("matchLocalPreCreateOverlaps matches exact paths, directory prefixes, and CJK tokens without matching done tasks", () => {
    expect(parseDraftSurfacePaths("a/b.java, c/d.ts\npom.xml")).toEqual([
      "a/b.java",
      "c/d.ts",
      "pom.xml",
    ])

    const candidates = [
      {
        taskId: "T-204",
        projectId: "proj-payment-core",
        title: "支付回调超时幂等重放与并发防重扣修复",
        status: "IN_REVIEW",
        nodeId: "local-worktree",
        goal: "消除并发重扣竞态",
        paths: ["payment-core/src/main/java/com/acme/pay/RetryIdempotencyGuard.java"],
      },
      {
        taskId: "T-DONE",
        projectId: "proj-payment-core",
        title: "支付回调历史任务",
        status: "DONE",
        nodeId: "local",
        goal: "",
        paths: ["payment-core/src/main/java/com/acme/pay/RetryIdempotencyGuard.java"],
      },
    ]

    const exact = matchLocalPreCreateOverlaps(
      candidates,
      "proj-payment-core",
      "增加重试指标",
      "",
      "RetryIdempotencyGuard.java",
    )
    expect(exact).toHaveLength(1)
    expect(exact[0].targetTaskId).toBe("T-204")
    expect(exact[0].confidence).toBe("high")

    const dirMatch = matchLocalPreCreateOverlaps(
      candidates,
      "proj-payment-core",
      "重构目录",
      "",
      "payment-core/src/main/java/**",
    )
    expect(dirMatch).toHaveLength(1)
    expect(dirMatch[0].confidence).toBe("medium")

    const tokenMatch = matchLocalPreCreateOverlaps(
      candidates,
      "proj-payment-core",
      "支付回调幂等监控报警增强",
      "防重扣指标",
      "",
    )
    expect(tokenMatch).toHaveLength(1)
    expect(tokenMatch[0].source).toBe("token_hint")
    expect(tokenMatch[0].tokenOverlapScore).toBeGreaterThanOrEqual(2)
  })

  test("B-02 Regression: executeOverlapDependsOn is fail-closed and executeOverlapSteer calls real client.steerExecution", async () => {
    const relCalls = []
    const okClient = {
      addHarnessRelation: async (input) => {
        relCalls.push(input)
        return { relation: { relationId: "rel-1" } }
      },
    }
    await executeOverlapDependsOn(okClient, "T-211", "T-204")
    expect(relCalls).toEqual([{ type: "DEPENDS_ON", fromId: "T-211", toId: "T-204" }])

    const failingClient = {
      addHarnessRelation: async () => {
        throw new Error("daemon relation conflict")
      },
    }
    let mutatedOptimistically = false
    let caught = null
    try {
      await executeOverlapDependsOn(failingClient, "T-211", "T-204")
      mutatedOptimistically = true
    } catch (err) {
      caught = err
    }
    expect(mutatedOptimistically).toBe(false)
    expect(caught?.message).toBe("daemon relation conflict")

    const overview = {
      verticals: ["general"],
      tasks: [{ taskId: "T-211", title: "Currency export", status: "ACTIVE", lastExecutionId: "exec_211" }],
      executions: [
        { executionId: "exec_old", taskId: "T-211", status: "COMPLETED", version: 1 },
        { executionId: "exec_211", taskId: "T-211", status: "RUNNING", version: 3 },
      ],
    }
    const overlap = {
      taskId: "T-204",
      targetTaskId: "T-211",
      paths: ["src/RetryGuard.java"],
      confidence: "high",
      source: "active_plan",
    }

    expect(resolveTargetActiveExecution(overview, "T-211")?.executionId).toBe("exec_211")
    expect(resolveTargetActiveExecution(overview, "T-NONE")).toBeNull()

    const steerCalls = []
    const steerClient = {
      steerExecution: async (executionId, instructions, expectedVersion) => {
        steerCalls.push({ executionId, instructions, expectedVersion })
        return {}
      },
    }
    const steeredExec = await executeOverlapSteer(steerClient, overview, overlap, "Coordinate RetryGuard.java edits")
    expect(steeredExec.executionId).toBe("exec_211")
    expect(steerCalls).toEqual([
      { executionId: "exec_211", instructions: "Coordinate RetryGuard.java edits", expectedVersion: 3 },
    ])

    // Honest failure when target task has no active execution
    let noExecErr = null
    try {
      await executeOverlapSteer(steerClient, { ...overview, executions: [] }, overlap, "Coordinate")
    } catch (err) {
      noExecErr = err
    }
    expect(noExecErr).toBeInstanceOf(OverlapNoActiveExecutionError)
    expect(noExecErr.targetTaskId).toBe("T-211")
  })

  test("B-01 & Iceberg Integration: ProjectLedgerView, TaskInspectDrawerPane, and CenterLedgerPane render overlap UI cleanly across null/live/empty transitions", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const sampleOverlap = {
        taskId: "T-204",
        title: "Fix retry",
        status: "IN_REVIEW",
        nodeId: "local",
        targetTaskId: "T-211",
        targetTitle: "Currency export",
        targetStatus: "ACTIVE",
        targetNodeId: "edge-2",
        paths: ["RetryIdempotencyGuard.java"],
        confidence: "high",
        source: "submit_bundle",
      }
      const liveOverview = {
        verticals: ["software"],
        tasks: [
          { taskId: "T-204", title: "Fix retry", status: "IN_REVIEW", goal: "Fix idempotency" },
          { taskId: "T-211", title: "Currency export", status: "ACTIVE", goal: "Export currency" },
        ],
        executions: [{ executionId: "exec_211", taskId: "T-211", status: "RUNNING", version: 2 }],
        submissions: [],
        executionReviews: [],
        consents: [],
        evidence: [],
        decisions: [],
        facts: [],
        surfaceOverlaps: [sampleOverlap],
        surfaceOverlapsTruncated: false,
      }
      const noopClient = {}

      // Transition 1: overview = null (empty) -> no overlap strip, no hook crash
      const emptyLedgerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ProjectLedgerView
            client={noopClient}
            overview={null}
            activeWorkspacePath="/ws/ai4j-sdk"
            onSelectTask={() => {}}
            onRefresh={() => {}}
            onApproveTask={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(emptyLedgerHtml).toContain("iceberg-project-ledger")
      expect(emptyLedgerHtml).not.toContain("iceberg-surface-overlap-strip")

      // Transition 2: live overview with surfaceOverlaps -> strip + task row badges
      const liveLedgerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ProjectLedgerView
            client={noopClient}
            overview={liveOverview}
            activeWorkspacePath="/ws/ai4j-sdk"
            onSelectTask={() => {}}
            onRefresh={() => {}}
            onApproveTask={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(liveLedgerHtml).toContain("iceberg-surface-overlap-strip")
      expect(liveLedgerHtml).toContain("RetryIdempotencyGuard.java")
      expect(liveLedgerHtml).toContain("ledger-task-overlap-T-204")
      expect(liveLedgerHtml).toContain("ledger-task-overlap-T-211")
      expect(/[\u4e00-\u9fff]/.test(liveLedgerHtml)).toBe(false)

      // TaskInspectDrawerPane transitions cleanly from null overview to focused overlap drawer
      const emptyDrawerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TaskInspectDrawerPane
            client={noopClient}
            overview={null}
            selectedTaskId={null}
            activeWorkspacePath="/ws/ai4j-sdk"
            onSelectTaskId={() => {}}
            onRefresh={() => {}}
          />
        </I18nextProvider>,
      )
      expect(emptyDrawerHtml).toContain("iceberg-task-drawer")
      expect(emptyDrawerHtml).not.toContain("drawer-surface-overlap-strip")

      const liveDrawerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TaskInspectDrawerPane
            client={noopClient}
            overview={liveOverview}
            selectedTaskId="T-204"
            activeWorkspacePath="/ws/ai4j-sdk"
            onSelectTaskId={() => {}}
            onRefresh={() => {}}
          />
        </I18nextProvider>,
      )
      expect(liveDrawerHtml).toContain("drawer-surface-overlap-strip")
      expect(liveDrawerHtml).toContain("RetryIdempotencyGuard.java")
      expect(liveDrawerHtml).toContain("drawer-depends-on-T-204-T-211")
      expect(liveDrawerHtml).toContain("drawer-steer-T-204-T-211")
      expect(/[\u4e00-\u9fff]/.test(liveDrawerHtml)).toBe(false)

      // CenterLedgerPane renders remote Center agenda overlaps cleanly
      const centerHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <CenterLedgerPane
            blockerTree={[]}
            loadedTaskCount={0}
            loadedPages={1}
            hasMoreTasks={false}
            loadingPage={false}
            scopeFilter=""
            statusFilter=""
            selectedTask={null}
            selectedTaskExecs={[]}
            agenda={{
              actorId: "alice",
              awaitingRuling: [],
              answeredPendingFollowUp: [],
              surfaceOverlaps: [sampleOverlap],
              surfaceOverlapsTruncated: false,
            }}
            busyAction={null}
            onScopeChange={() => {}}
            onStatusChange={() => {}}
            onApplyFilters={() => {}}
            onSelectTask={() => {}}
            onLoadMoreTasks={() => {}}
            onSendSteer={async () => {}}
            onApproveSubmission={async () => {}}
            onRequestChanges={async () => {}}
            onAnswerEscalation={async () => {}}
            onAddDependsOn={async () => {}}
          />
        </I18nextProvider>,
      )
      expect(centerHtml).toContain("center-surface-overlap-strip")
      expect(centerHtml).toContain("RetryIdempotencyGuard.java")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })
})
