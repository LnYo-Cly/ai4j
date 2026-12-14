import { afterEach, beforeEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { HttpStatusError, type HttpTransport } from "../src/api/http"
import { createNativeHaClient } from "../src/api/nativeHaClient"
import { HarnessLedgerTab } from "../src/components/control-plane/HarnessGovernanceTabs"
import type { HarnessSubViewContext } from "../src/components/control-plane/harnessShared"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { PeerHandoffAndDossierSection } from "../src/components/workbench/PeerHandoffAndDossierSection"
import { WorkerDetailPane } from "../src/components/workbench/WorkerDetailPane"
import i18n from "../src/i18n"
import { adeFinalEn, adeFinalZh } from "../src/i18n/locales/viewsAdeFinal"
import { buildOfflineDeliverableHtml, sanitizeOfflineFileName } from "../src/lib/deliverableOfflineHtml"
import { ArchiveCausalGraph } from "../src/panes/ArchiveCausalGraph"
import { DeliverablePackPane } from "../src/panes/DeliverablePackPane"
import { computeSideBySideDiff, DocSyncConflictPane } from "../src/panes/DocSyncConflictPane"
import { DutyGovernancePane, formatDelegationExpiry } from "../src/panes/DutyGovernancePane"
import { FleetTopologyPane, isDistributedFleetMode } from "../src/panes/FleetTopologyPane"

const DESKTOP_ROOT = resolve(import.meta.dir, "..")
const SRC_ROOT = resolve(DESKTOP_ROOT, "src")

interface RecordedCall {
  method: string
  path: string
  body?: unknown
}

function createMockTransport(
  handler: (method: string, path: string, body?: unknown) => unknown | Promise<unknown>,
): { transport: HttpTransport; calls: RecordedCall[] } {
  const calls: RecordedCall[] = []
  const transport: HttpTransport = {
    async request<T>(method: string, path: string, body?: unknown): Promise<T> {
      calls.push({ method, path, body })
      return (await handler(method, path, body)) as T
    },
  }
  return { transport, calls }
}

describe("Wave 3-B Track J: Native HA Client & ADE Final Panes", () => {
  let prevLang = "zh-CN"
  beforeEach(() => { prevLang = i18n.language || "zh-CN" })
  afterEach(async () => { await i18n.changeLanguage(prevLang) })

  test("nativeHaClient wires all existing + Track I routes with exact paths, payloads, and 404 fallback", async () => {
    const { transport, calls } = createMockTransport((method, path) => {
      if (path === "/harness/duty/status") return { ok: true, globalPaused: false, quietNow: false, openCircuitsCount: 0, policy: { globalMaxRunsPerDay: 50 }, globalUsageToday: { runs: 2, tokens: 1000, costUsd: 0.2 }, schedules: [] }
      if (path === "/harness/duty/pause-all") return { ok: true, globalPaused: true }
      if (path === "/harness/duty/resume-all") return { ok: true, globalPaused: false }
      if (path === "/harness/duty/policy") return { ok: true }
      if (path === "/harness/duty/circuit/reset") return { ok: true, scheduleId: "sched_1", circuitStatus: "HEALTHY" }
      if (path === "/harness/storage/status") return { ok: true, mode: "sqlite", dialect: "SQLITE", sqlite: true }
      if (path.startsWith("/harness/delegations") && method === "GET") return { delegations: [{ tokenId: "dt_1", allowedActions: ["harness.conflict.resolve"], expiresAtEpochMs: 2_000_000, revoked: false }] }
      if (path === "/harness/delegations" && method === "POST") return { ok: true, tokenId: "dt_2" }
      if (path === "/harness/delegations/revoke") return { ok: true, revoked: true, tokenId: "dt_1" }
      if (path === "/harness/steer") return { steer: { steerId: "st_1" } }
      if (path === "/harness/worker/dispatch") return { ok: true, activityId: "act_1" }
      if (path === "/harness/decision/reckon") return { decision: { decisionId: "dec_1", reckonStatus: "CONFIRMED" } }
      if (path.startsWith("/harness/relations")) return { relations: [{ relationId: "rel_1", type: "BLOCKS", fromKind: "task", fromId: "t_1", toKind: "task", toId: "t_2" }] }
      if (path.startsWith("/harness/projections/tasks")) return { tasks: [{ taskId: "t_1", title: "T1", status: "ACTIVE" }], count: 1 }
      if (path.startsWith("/harness/projections/works")) return { works: [{ workId: "w_1", title: "W1", status: "ACTIVE", totalTasks: 2, completedTasks: 1, runningTasks: 1, blockedTasks: 0, failedTasks: 0, openEscalations: 0, progressRatio: 0.5 }], count: 1 }
      if (path.startsWith("/harness/projections/workers")) return { workers: [{ workerId: "wk_1", status: "READY", activeExecutions: 1, maxConcurrentExecutions: 2 }], count: 1 }
      if (path.startsWith("/harness/projections/fleet")) return { fleet: { totalNodes: 2, activeNodes: 2, pendingApprovalNodes: 0, drainingNodes: 0, revokedNodes: 0, totalRuntimeInstances: 2, readyRuntimeInstances: 2, busyRuntimeInstances: 1, totalCapacitySlots: 6, usedCapacitySlots: 2, workers: [] } }
      if (path.startsWith("/harness/projections/evidence")) return { evidence: [{ evidenceId: "ev_1", taskId: "t_1" }], count: 1 }
      if (path.startsWith("/harness/attention")) return { summary: { totalNeedsYouCount: 1 }, needsYou: [{ itemId: "ny_1", kind: "PENDING_HANDOFF", urgency: "HIGH", title: "Accept handoff" }] }
      if (path.startsWith("/harness/dossier") && method === "GET") return { slots: [{ slotId: "slot_1", title: "Summary", watermark: 3, contentMarkdown: "Ready" }], sources: [] }
      if (path === "/harness/dossier/slot") return { slot: { slotId: "slot_1", title: "Summary", watermark: 4, contentMarkdown: "Updated" } }
      if (path.startsWith("/harness/capabilities")) return { taskId: "t_1", capabilities: [{ action: "complete", available: false, reasonCode: "CONSENT_MISSING", explanation: "Needs human sign-off", nextStep: "Sign consent" }] }
      if (path.startsWith("/harness/explain") && method === "GET") throw new HttpStatusError(404, "Not Found")
      if (path === "/harness/explain" && method === "POST") return { ref: "task/t_1", explanation: { blocked: true, summary: "Waiting on gate" } }
      if (path.startsWith("/harness/peer/packets")) return { packets: [{ packetId: "cpkt_1", executionId: "ex_1", stewardshipEpoch: 2, status: "HANDOFF_PENDING" }], count: 1 }
      if (path === "/harness/peer/checkpoint" || path === "/harness/peer/handoff" || path === "/harness/peer/accept" || path === "/harness/peer/takeover") {
        return { packet: { packetId: "cpkt_1", executionId: "ex_1", stewardshipEpoch: 3, status: "ACCEPTED" } }
      }
      if (path.startsWith("/harness/audit/certificates")) return { certificates: [{ certificateId: "cert_1", taskId: "t_1", allGatesPassed: true, auditRootHash: "abc123" }], count: 1 }
      if (path === "/harness/audit/certificate") return { certificate: { certificateId: "cert_1", taskId: "t_1", allGatesPassed: true }, verification: { valid: true, verifiedSliceCount: 1, verifiedEntryCount: 5, certificateVerified: true, failures: [] } }
      if (path === "/harness/audit/export") return { manifest: { sliceId: "sl_1", firstSeq: 1, lastSeq: 5, entryCount: 5 }, entryCount: 5 }
      if (path === "/harness/audit/verify") return { verification: { valid: true, verifiedSliceCount: 1, verifiedEntryCount: 5, certificateVerified: true, latestRootHash: "root_hash_ok", failures: [] } }
      if (path.startsWith("/harness/runtime-instances") && method === "GET") return { instances: [{ instanceId: "rt_1", status: "READY", maxConcurrentExecutions: 4, activeExecutions: 1 }], count: 1 }
      if (path.startsWith("/harness/runtime-instances/")) return { instance: { instanceId: "rt_2", status: "READY", maxConcurrentExecutions: 2, activeExecutions: 0 } }
      if (path.startsWith("/harness/docsync/status")) return { report: { gitLocked: false, cleanCount: 3, localModifiedCount: 1, centerModifiedCount: 0, conflictCount: 0, frontmatterViolationCount: 0, missingLocalCount: 0, entries: [] }, enabled: true, pausedByGitLock: false }
      if (path === "/harness/docsync/materialize") return { result: { pausedByGitLock: false, materializedCount: 3, unchangedCount: 0 } }
      if (path === "/harness/docsync/sync") return { dryRun: false, result: { pausedByGitLock: false, clean: true, pushedToCenterCount: 1, pulledToLocalCount: 0, conflictCount: 0, frontmatterViolationCount: 0 } }
      if (path === "/harness/docsync/conflicts/resolve") return { result: { docId: "doc_1", strategy: "resolve", resultingStatus: "CLEAN" } }
      if (path.startsWith("/harness/docsync/conflicts")) return { conflicts: [{ docId: "doc_1", entityType: "task", entityId: "t_1", relativePath: "tasks/t_1.md", status: "CONFLICT" }], count: 1 }
      if (path === "/harness/public-ledger/export") return { result: { pausedByGitLock: false, exportedCount: 4, redactedCount: 1 }, publicDir: ".harness-public" }
      if (path === "/harness/public-ledger/import") return { result: { pausedByGitLock: false, importedCount: 2, updatedCount: 1, unchangedCount: 1, skippedNonWhitelistedCount: 0 }, publicDir: ".harness-public" }
      throw new HttpStatusError(404, `Unhandled ${method} ${path}`)
    })

    const ha = createNativeHaClient(transport)
    expect((await ha.getDutyStatus())?.globalPaused).toBe(false)
    expect((await ha.pauseAllDuty("maintenance")).globalPaused).toBe(true)
    expect((await ha.resumeAllDuty()).globalPaused).toBe(false)
    expect((await ha.updateDutyPolicy({ globalMaxRunsPerDay: 25 })).ok).toBe(true)
    expect((await ha.resetDutyCircuit("sched_1")).circuitStatus).toBe("HEALTHY")
    expect((await ha.getStorageStatus())?.dialect).toBe("SQLITE")
    expect(await ha.listDelegations()).toHaveLength(1)
    expect((await ha.issueDelegation({ runtimeSessionId: "s1", allowedActions: ["harness.conflict.resolve"] })).tokenId).toBe("dt_2")
    expect((await ha.revokeDelegation("dt_1", "done")).revoked).toBe(true)
    expect(await ha.steerExecution("ex_1", "use SQLite")).toHaveProperty("steer")
    expect(await ha.dispatchWorker({ instructions: "run tests", worktree: true })).toHaveProperty("ok", true)
    expect(await ha.reckonDecision({ decisionId: "dec_1", satisfied: true })).toHaveProperty("decision")
    expect(await ha.listRelations("ws")).toHaveLength(1)

    expect(await ha.getProjectedTasks("ws")).toHaveLength(1)
    expect(await ha.getProjectedWorks("ws")).toHaveLength(1)
    expect(await ha.getProjectedWorkers("ws")).toHaveLength(1)
    expect((await ha.getProjectedFleet("ws"))?.activeNodes).toBe(2)
    expect(await ha.getProjectedEvidence({ taskId: "t_1" })).toHaveLength(1)
    expect((await ha.getAttention("ws")).needsYou).toHaveLength(1)
    expect((await ha.getDossier({ limit: 5 })).slots).toHaveLength(1)
    expect((await ha.upsertDossierSlot({ title: "S", summary: "ok" })).slot?.watermark).toBe(4)
    expect(await ha.getTaskCapabilities("t_1")).toHaveLength(1)

    // Verify GET /harness/explain?ref=... falls back cleanly to POST /harness/explain on 404
    const exp = await ha.explainRef("task/t_1")
    expect(exp.explanation?.blocked).toBe(true)
    expect(calls.some((c) => c.method === "GET" && c.path === "/harness/explain?ref=task%2Ft_1")).toBe(true)
    expect(calls.some((c) => c.method === "POST" && c.path === "/harness/explain")).toBe(true)

    expect(await ha.listPeerPackets({ executionId: "ex_1" })).toHaveLength(1)
    expect((await ha.checkpointPeer({ executionId: "ex_1", wipCommitSha: "abc" })).packet.packetId).toBe("cpkt_1")
    expect((await ha.handoffPeer({ executionId: "ex_1", summary: "handoff" })).packet.packetId).toBe("cpkt_1")
    expect((await ha.acceptPeerHandoff({ packetId: "cpkt_1" })).packet.status).toBe("ACCEPTED")
    expect((await ha.forceTakeoverPeer({ executionId: "ex_1", humanConfirmed: true, reason: "node offline" })).packet.stewardshipEpoch).toBe(3)

    expect(await ha.listAuditCertificates()).toHaveLength(1)
    expect((await ha.issueAuditCertificate({ taskId: "t_1" })).certificate?.certificateId).toBe("cert_1")
    expect((await ha.exportAuditSlice({ limit: 20 })).entryCount).toBe(5)
    expect((await ha.verifyAuditOffline({})).verification.valid).toBe(true)

    expect(await ha.listRuntimeInstances()).toHaveLength(1)
    expect((await ha.registerRuntimeInstance({ displayName: "runner-2", runtimeKind: "acp" })).instance.instanceId).toBe("rt_2")
    expect((await ha.heartbeatRuntimeInstance({ instanceId: "rt_2" })).instance.status).toBe("READY")
    expect((await ha.deregisterRuntimeInstance({ instanceId: "rt_2" })).instance.instanceId).toBe("rt_2")

    expect((await ha.getDocSyncStatus())?.report.cleanCount).toBe(3)
    expect((await ha.materializeDocSync()).result.materializedCount).toBe(3)
    expect((await ha.syncDocSync()).result?.pushedToCenterCount).toBe(1)
    expect(await ha.listDocSyncConflicts()).toHaveLength(1)
    expect((await ha.resolveDocSyncConflict({ docId: "doc_1", strategy: "resolve", resolvedBody: "merged" })).result.resultingStatus).toBe("CLEAN")
    expect((await ha.exportPublicLedger()).result.exportedCount).toBe(4)
    expect((await ha.importPublicLedger()).result.importedCount).toBe(2)

    // Graceful 404 fallback on mock server without Track I routes
    const missing = createNativeHaClient(createMockTransport(() => { throw new HttpStatusError(404, "Not Found") }).transport)
    expect(await missing.getDutyStatus()).toBeNull()
    expect(await missing.getStorageStatus()).toBeNull()
    expect(await missing.listPeerPackets()).toEqual([])
    expect(await missing.getDocSyncStatus()).toBeNull()
    expect(await missing.listRuntimeInstances()).toEqual([])
    expect(await missing.listRelations()).toEqual([])

    // listRelations falls back cleanly to /harness/overview when /harness/relations is 404
    const overviewFallback = createNativeHaClient(createMockTransport((_m, path) => {
      if (path.startsWith("/harness/relations")) throw new HttpStatusError(404, "Not Found")
      if (path.startsWith("/harness/overview")) {
        return { relations: [{ relationId: "rel_ov", type: "DEPENDS_ON", fromKind: "task", fromId: "t_2", toKind: "task", toId: "t_1" }] }
      }
      throw new HttpStatusError(404, "Not Found")
    }).transport)
    expect(await overviewFallback.listRelations()).toEqual([
      { relationId: "rel_ov", type: "DEPENDS_ON", fromKind: "task", fromId: "t_2", toKind: "task", toId: "t_1" },
    ])
  })

  test("DeliverablePackPane enforces zero-script sandbox iframe, offline HTML export hygiene, and audit-verify states", async () => {
    await i18n.changeLanguage("en")
    const deliverable = {
      id: "del_html_1",
      title: "Release Report <script>alert(1)</script>",
      kind: "report" as const,
      path: "reports/release.html",
      content: "<!doctype html><html><body><h1>Benchmark</h1><script>alert('xss')</script></body></html>",
      summary: "P99 reduced to 18ms",
      submissionVersion: "v2",
    }
    const cert = {
      certificateId: "cert_99",
      taskId: "task_1",
      taskTitle: "Optimize query",
      allGatesPassed: true,
      auditRootHash: "abcdef1234567890abcdef1234567890",
      completionDigest: "99887766554433221100fedcba987654",
      issuedBy: "human:owner",
    }

    // 1. Standalone Offline HTML export contains embedded CSS, CSP, certificate proofs, escaped XSS, and 0 external CDNs/scripts
    const exportedHtml = buildOfflineDeliverableHtml({
      deliverable,
      workspaceName: "orders",
      certificate: cert,
      verification: { valid: true, verifiedSliceCount: 1, verifiedEntryCount: 12, certificateVerified: true, latestRootHash: cert.auditRootHash, failures: [] },
      exportedAtIso: "2026-12-13T00:00:00Z",
    })
    expect(exportedHtml).toContain("<!DOCTYPE html>")
    expect(exportedHtml).toContain("default-src 'none'")
    expect(exportedHtml).toContain("AUDIT VERIFIED (12 entries)")
    expect(exportedHtml).toContain(cert.auditRootHash)
    expect(exportedHtml).toContain("&lt;script&gt;alert(1)&lt;/script&gt;")
    expect(exportedHtml).not.toMatch(/<script\b/i)
    expect(exportedHtml).not.toMatch(/https?:\/\//i)
    expect(sanitizeOfflineFileName("Release Report / v2")).toBe("Release-Report-v2.offline.html")

    // 2. DeliverablePackPane renders strictly `<iframe ... sandbox=""` (NO allow-scripts!) + verified audit state
    const verifiedMarkup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <DeliverablePackPane
          workspaceName="orders"
          deliverables={[deliverable]}
          selectedDeliverable={deliverable}
          initialCertificate={cert}
          initialVerification={{ valid: true, verifiedSliceCount: 1, verifiedEntryCount: 12, certificateVerified: true, latestRootHash: cert.auditRootHash, failures: [] }}
          onSelectDeliverable={() => {}}
        />
      </I18nextProvider>,
    )
    expect(verifiedMarkup).toContain('data-testid="deliverable-pack-pane"')
    expect(verifiedMarkup).toContain('data-testid="deliverable-sandbox-iframe"')
    expect(verifiedMarkup).toContain('sandbox=""')
    expect(verifiedMarkup).not.toContain("allow-scripts")
    expect(verifiedMarkup).toContain('data-audit-state="verified"')
    expect(verifiedMarkup).toContain("12 entries verified")
    expect(verifiedMarkup).toContain("abcdef1234…567890")
    expect(verifiedMarkup).toContain('data-testid="deliverable-export-offline-html"')

    // 3. Tampered audit verification surfaces failure reasons fail-closed
    const tamperedMarkup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <DeliverablePackPane
          workspaceName="orders"
          deliverables={[deliverable]}
          selectedDeliverable={deliverable}
          initialCertificate={cert}
          initialVerification={{ valid: false, verifiedSliceCount: 0, verifiedEntryCount: 0, certificateVerified: false, failures: ["slice[0] entriesDigest mismatch"] }}
          onSelectDeliverable={() => {}}
        />
      </I18nextProvider>,
    )
    expect(tamperedMarkup).toContain('data-audit-state="tampered"')
    expect(tamperedMarkup).toContain("slice[0] entriesDigest mismatch")
  })

  test("DocSyncConflictPane renders inline status strip, dry-run action, 2-column side-by-side line diff, conditional base disclosure, and public ledger", async () => {
    await i18n.changeLanguage("en")

    // Unit-check LCS side-by-side line diff alignment
    const diff = computeSideBySideDiff("line1\nlocal edit\nlocal extra", "line1\ncenter edit\ncenter extra\nfourth")
    expect(diff[0]).toMatchObject({ kind: "same", localLineNo: 1, centerLineNo: 1, localText: "line1" })
    expect(diff.some((r) => r.kind === "changed" && r.localText === "local edit" && r.centerText === "center edit")).toBe(true)
    expect(diff.some((r) => r.kind === "center-only" && r.centerText === "fourth")).toBe(true)

    const markup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <DocSyncConflictPane
          initialStatus={{
            enabled: true,
            pausedByGitLock: true,
            docsDir: ".ai4j/docsync",
            report: {
              gitLocked: true,
              cleanCount: 4,
              localModifiedCount: 2,
              centerModifiedCount: 1,
              conflictCount: 1,
              frontmatterViolationCount: 0,
              missingLocalCount: 0,
              entries: [],
            },
          }}
          initialConflicts={[
            {
              docId: "doc_plan_1",
              entityType: "task",
              entityId: "t_1",
              relativePath: "tasks/t_1.md",
              status: "CONFLICT",
              conflictBaseBody: "Base paragraph v1",
              conflictLocalBody: "Local editor update",
              conflictCenterBody: "Center ledger update",
            },
          ]}
        />
      </I18nextProvider>,
    )
    expect(markup).toContain('data-testid="docsync-conflict-pane"')
    expect(markup).toContain('data-testid="docsync-status-strip"')
    expect(markup).toContain('data-testid="docsync-git-lock-badge"')
    expect(markup).toContain('data-testid="docsync-dry-run-btn"')
    expect(markup).not.toContain('type="checkbox"')
    expect(markup).toContain('data-testid="docsync-three-way-editor"')
    expect(markup).toContain('data-testid="docsync-side-by-side-diff"')
    expect(markup).toContain('data-testid="docsync-col-local"')
    expect(markup).toContain('data-testid="docsync-col-center"')
    expect(markup).toContain('data-testid="docsync-base-disclosure"')
    expect(markup).toContain("Base paragraph v1")
    expect(markup).toContain("Local editor update")
    expect(markup).toContain("Center ledger update")
    expect(markup).toContain('data-testid="docsync-resolve-btn"')
    expect(markup).toContain('data-testid="docsync-discard-local-btn"')
    expect(markup).toContain('data-testid="docsync-overwrite-center-btn"')
    expect(markup).toContain('data-testid="public-ledger-export-btn"')
    expect(markup).toContain('data-testid="public-ledger-import-btn"')

    // When Base is empty, base disclosure is completely omitted so no column or row is wasted
    const noBaseMarkup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <DocSyncConflictPane
          initialConflicts={[
            {
              docId: "doc_plan_2",
              entityType: "task",
              entityId: "t_2",
              relativePath: "tasks/t_2.md",
              status: "CONFLICT",
              conflictBaseBody: "",
              conflictLocalBody: "Local A",
              conflictCenterBody: "Center B",
            },
          ]}
        />
      </I18nextProvider>,
    )
    expect(noBaseMarkup).not.toContain('data-testid="docsync-base-disclosure"')
    expect(noBaseMarkup).not.toContain('data-testid="docsync-col-base"')
  })

  test("DutyGovernancePane renders global kill-switch state, daily budgets, circuit reset, delegation revoke table, and SQLite health", async () => {
    await i18n.changeLanguage("en")
    const baseDuty = {
      ok: true,
      globalPaused: true,
      globalPauseReason: "Owner emergency pause",
      quietNow: true,
      openCircuitsCount: 1,
      policy: {
        globalMaxRunsPerDay: 40,
        globalMaxTokensPerDay: 200_000,
        globalMaxCostUsdPerDay: 15,
        defaultScheduleMaxRunsPerDay: 10,
        defaultScheduleMaxTokensPerDay: 50_000,
        defaultScheduleMaxCostUsdPerDay: 5,
        maxConsecutiveFailures: 3,
        globalPaused: true,
        quietHours: { enabled: true, startHour: 23, endHour: 8, bypassForCritical: true },
      },
      globalUsageToday: { runs: 12, tokens: 48_000, costUsd: 3.45 },
      schedules: [
        {
          scheduleId: "sched_patrol",
          scheduleName: "Nightly Patrol",
          circuitStatus: "PAUSED_CIRCUIT_OPEN",
          consecutiveFailures: 3,
          maxConsecutiveFailures: 3,
          runsToday: 4,
          maxRunsPerDay: 10,
          tokensToday: 12_000,
          maxTokensPerDay: 50_000,
          costUsdToday: 0.8,
          maxCostUsdPerDay: 5,
        },
      ],
    }

    const markup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <DutyGovernancePane
          initialDuty={baseDuty}
          initialDelegations={[
            {
              tokenId: "dt_alpha",
              runtimeSessionId: "sess_99",
              allowedActions: ["harness.conflict.resolve", "harness.worktree.merge"],
              expiresAtEpochMs: Date.now() + 3_600_000,
              revoked: false,
            },
          ]}
          initialStorage={{
            mode: "sqlite",
            dialect: "SQLITE",
            sqlite: true,
            databaseSizeBytes: 512 * 1024,
            walSizeBytes: 64 * 1024,
            journalMode: "wal",
            maintenanceRunCount: 7,
          }}
        />
      </I18nextProvider>,
    )
    expect(markup).toContain('data-testid="duty-governance-pane"')
    expect(markup).toContain('data-duty-state="paused"')
    expect(markup).toContain("Owner emergency pause")
    expect(markup).toContain("Resume all")
    expect(markup).toContain("12/40")
    expect(markup).toContain("tabular-nums")
    expect(markup).toContain('data-testid="duty-reset-circuit-sched_patrol"')
    expect(markup).toContain('data-testid="delegation-row-dt_alpha"')
    expect(markup).toContain('data-testid="delegation-revoke-dt_alpha"')
    expect(markup).toContain("harness.conflict.resolve")
    expect(markup).toContain("SQLITE · WAL")
    expect(markup).toContain("512.0 KB")
    expect(markup).toContain("in 1h")
    expect(markup).toContain("runs/d")
    expect(markup).toContain("$/d")
    expect(markup).toContain("Runs 4/10 · Fails 3/3")
    expect(markup).not.toContain("sm:grid-cols-4")

    // Future delegation expiry helper (B-01) formats future & expired timestamps accurately in both zh-CN and en
    const now = 1_700_000_000_000
    await i18n.changeLanguage("zh-CN")
    const tZh = i18n.t.bind(i18n)
    expect(formatDelegationExpiry(now + 25 * 60_000, tZh, now)).toBe("25 分钟后")
    expect(formatDelegationExpiry(now + 2 * 3_600_000, tZh, now)).toBe("2 小时后")
    expect(formatDelegationExpiry(now + 3 * 86_400_000, tZh, now)).toBe("3 天后")
    expect(formatDelegationExpiry(now - 5_000, tZh, now)).toBe("已过期")
    await i18n.changeLanguage("en")
    const tEn = i18n.t.bind(i18n)
    expect(formatDelegationExpiry(now + 15 * 60_000, tEn, now)).toBe("in 15m")
    expect(formatDelegationExpiry(now - 1_000, tEn, now)).toBe("Expired")
  })

  test("PeerHandoffAndDossierSection renders ContinuationPacket cards + Dossier briefings and collapses cleanly when empty", async () => {
    await i18n.changeLanguage("en")
    const emptyMarkup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PeerHandoffAndDossierSection initialPackets={[]} initialDossierSlots={[]} />
      </I18nextProvider>,
    )
    expect(emptyMarkup).toBe("")

    const markup = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PeerHandoffAndDossierSection
          initialDossierSlots={[
            { slotId: "slot_arch", title: "Migration State", watermark: 14, contentMarkdown: "SQLite WAL enabled across all workspaces" },
          ]}
          initialPackets={[
            {
              packetId: "cpkt_77",
              executionId: "ex_77",
              stewardshipEpoch: 4,
              status: "HANDOFF_PENDING",
              branchName: "feature/sqlite-wal",
              wipCommitSha: "9091a4b2c3d4e5f6",
              materializeWorktree: { enabled: true, targetWorktreePath: ".worktrees/task_77" },
              summary: "Ready for peer continuation",
            },
          ]}
        />
      </I18nextProvider>,
    )
    expect(markup).toContain('data-testid="dossier-briefing-card-slot_arch"')
    expect(markup).toContain("#14")
    expect(markup).toContain('data-testid="peer-handoff-card-cpkt_77"')
    expect(markup).toContain("feature/sqlite-wal")
    expect(markup).toContain("9091a4b2c3")
    expect(markup).toContain(".worktrees/task_77")
    expect(markup).toContain('data-testid="peer-accept-cpkt_77"')
    expect(markup).toContain('data-testid="peer-takeover-cpkt_77"')
  })

  test("FleetTopologyPane distinguishes local standalone vs distributed fleet mode, caps SVG width, and collapses onboarding behind trigger", async () => {
    await i18n.changeLanguage("en")

    expect(isDistributedFleetMode({ fleet: null, instances: [] })).toBe(false)
    expect(isDistributedFleetMode({
      fleet: { totalNodes: 1, activeNodes: 1, pendingApprovalNodes: 0, drainingNodes: 0, revokedNodes: 0, totalRuntimeInstances: 1, readyRuntimeInstances: 1, busyRuntimeInstances: 0, totalCapacitySlots: 4, usedCapacitySlots: 1, workers: [] },
      instances: [{ instanceId: "rt_local", displayName: "Claude Code", runtimeKind: "acp", status: "READY", activeExecutions: 1, maxConcurrentExecutions: 4 }],
    })).toBe(false)
    expect(isDistributedFleetMode({
      fleet: { totalNodes: 2, activeNodes: 2, pendingApprovalNodes: 0, drainingNodes: 0, revokedNodes: 0, totalRuntimeInstances: 2, readyRuntimeInstances: 2, busyRuntimeInstances: 0, totalCapacitySlots: 8, usedCapacitySlots: 2, workers: [] },
      instances: [],
    })).toBe(true)
    expect(isDistributedFleetMode({
      fleet: { centerUrl: "https://hub.example.com", totalNodes: 1, activeNodes: 1, pendingApprovalNodes: 0, drainingNodes: 0, revokedNodes: 0, totalRuntimeInstances: 1, readyRuntimeInstances: 1, busyRuntimeInstances: 0, totalCapacitySlots: 4, usedCapacitySlots: 0, workers: [] },
      instances: [],
    })).toBe(true)

    const emptyHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <FleetTopologyPane initialFleet={null} initialInstances={[]} />
      </I18nextProvider>,
    )
    expect(emptyHtml).toContain('data-testid="fleet-local-mode"')
    expect(emptyHtml).toContain('data-testid="fleet-topology-empty"')
    expect(emptyHtml).toContain('data-testid="fleet-toggle-onboarding-btn"')
    expect(emptyHtml).not.toContain('data-testid="fleet-topology-svg"')
    expect(emptyHtml).not.toContain('data-testid="fleet-pairing-section"')

    // Distributed mode (>1 node): renders fixed max-width topology SVG with zero receipt-tag spam
    const distributedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <FleetTopologyPane
          initialFleet={{
            totalNodes: 2,
            activeNodes: 2,
            pendingApprovalNodes: 0,
            drainingNodes: 0,
            revokedNodes: 0,
            totalRuntimeInstances: 2,
            readyRuntimeInstances: 1,
            busyRuntimeInstances: 1,
            totalCapacitySlots: 8,
            usedCapacitySlots: 3,
            workers: [],
            receiptFacets: { accepted: true, durable: true, projected: true, centerConfirmed: true, replicaCaughtUp: true, revision: 9 },
          }}
          initialInstances={[
            { instanceId: "rt_mac", displayName: "Mac Studio ACP", runtimeKind: "acp", model: "claude-sonnet", status: "READY", permissionMode: "SAFE", isolationMode: "WORKTREE", activeExecutions: 1, maxConcurrentExecutions: 4 },
            { instanceId: "rt_gpu", displayName: "Linux GPU Runner", runtimeKind: "a2a", model: "gpt-5", status: "BUSY", permissionMode: "AUTO", isolationMode: "CONTAINER", activeExecutions: 2, maxConcurrentExecutions: 4 },
          ]}
        />
      </I18nextProvider>,
    )
    expect(distributedHtml).toContain('data-testid="fleet-distributed-mode"')
    expect(distributedHtml).toContain('data-testid="fleet-topology-svg"')
    expect(distributedHtml).toContain("max-w-[680px]")
    expect(distributedHtml).toContain('data-testid="fleet-node-rt_mac"')
    expect(distributedHtml).toContain('data-testid="fleet-node-rt_gpu"')
    expect(distributedHtml).not.toContain('data-testid="fleet-receipt-facets"')
    expect(distributedHtml).toContain("1/4")
    expect(distributedHtml).toContain("2/4")
    expect(distributedHtml).not.toContain("min-w-[520px]")

    // Local standalone mode in zh-CN: renders Local Runtime list with product icon & localized slots, NO topology SVG
    await i18n.changeLanguage("zh-CN")
    const zhLocalHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <FleetTopologyPane
          hideTitle
          initialFleet={{ totalNodes: 1, activeNodes: 1, pendingApprovalNodes: 0, drainingNodes: 0, revokedNodes: 0, totalRuntimeInstances: 1, readyRuntimeInstances: 1, busyRuntimeInstances: 0, totalCapacitySlots: 4, usedCapacitySlots: 1, workers: [] }}
          initialInstances={[{ instanceId: "rt_mac", displayName: "Claude Code", runtimeKind: "acp", model: "claude-sonnet-4-5", status: "READY", activeExecutions: 1, maxConcurrentExecutions: 4 }]}
        />
      </I18nextProvider>,
    )
    expect(zhLocalHtml).toContain('data-testid="fleet-local-mode"')
    expect(zhLocalHtml).toContain('data-testid="fleet-local-instance-rt_mac"')
    expect(zhLocalHtml).not.toContain('data-testid="fleet-topology-svg"')
    expect(zhLocalHtml).toContain("1 运行中")
    expect(zhLocalHtml).toContain("1/4 槽位")
    expect(zhLocalHtml).not.toContain("1 active")
    expect(zhLocalHtml).not.toContain("1/4 slots")
    await i18n.changeLanguage("en")
  })

  test("Worker worktree/@worker dispatch, HarnessLedgerTab Decisions/Facts/Relations consolidation, bilingual parity & security guardrails", async () => {
    await i18n.changeLanguage("en")

    const workerHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <WorkerDetailPane
          client={{ steerExecution: async () => ({ steer: {} }), dispatchWorker: async () => ({ ok: true }) }}
          agents={{
            subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 1, workerRunning: 1,
            activities: [{ id: "w1", category: "worker", label: "Worker W1", status: "running", taskId: "t1", executionId: "ex1" }],
          }}
          harnessOverview={{
            verticals: [], stats: { totalTasks: 1, activeTasks: 1, inReviewTasks: 0, doneTasks: 0, awaitingRuling: 0, openEscalations: 0, facts: 0, decisions: 0, evidence: 0, fleetNodes: 0, remoteConnections: 0, blueprints: 0, squadRuns: 0, stateVersion: 1, writerEpoch: 1 },
            tasks: [{ taskId: "t1", title: "Task 1", status: "ACTIVE", metadata: { worktreePath: ".worktrees/task_w1" } }],
            executions: [{ executionId: "ex1", taskId: "t1", status: "RUNNING" }],
            submissions: [], executionReviews: [], consents: [], escalations: [], facts: [], decisions: [], evidence: [], relations: [], works: [], todos: [], agentBlueprints: [], squadRuns: [], fleetNodes: [], remoteNodes: [], events: [],
          }}
        />
      </I18nextProvider>,
    )
    expect(workerHtml).toContain('data-testid="worker-worktree-badge"')
    expect(workerHtml).toContain(".worktrees/task_w1")
    expect(workerHtml).toContain('data-testid="worker-quick-dispatch-btn"')

    const graphHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ArchiveCausalGraph
          tasks={[
            { taskId: "t1", title: "Schema migration", status: "DONE" },
            { taskId: "t2", title: "HTTP routes for causal relation graph explorer", status: "ACTIVE" },
          ]}
          relations={[{ relationId: "r1", type: "BLOCKS", fromKind: "task", fromId: "t1", toKind: "task", toId: "t2" }]}
        />
      </I18nextProvider>,
    )
    expect(graphHtml).toContain('data-testid="archive-causal-svg"')
    expect(graphHtml).toContain("max-w-[680px]")
    expect(graphHtml).toContain('data-testid="causal-node-t1"')
    expect(graphHtml).toContain('data-testid="causal-node-t2"')
    expect(graphHtml).toContain('data-testid="causal-edge-label-r1"')
    expect(graphHtml).toContain("BLOCKS")
    expect(graphHtml).toContain("…")
    expect(graphHtml).not.toContain('font-family="monospace"')

    const ledgerCtx = {
      client: {} as never,
      overview: {
        verticals: [], stats: { totalTasks: 2, activeTasks: 1, inReviewTasks: 0, doneTasks: 1, awaitingRuling: 0, openEscalations: 0, facts: 1, decisions: 1, evidence: 0, fleetNodes: 0, remoteConnections: 0, blueprints: 0, squadRuns: 0, stateVersion: 1, writerEpoch: 1 },
        tasks: [
          { taskId: "t1", title: "Land SQLite", status: "DONE", version: 2 },
          { taskId: "t2", title: "Expose relations graph", status: "ACTIVE", version: 1 },
        ],
        executions: [], submissions: [], executionReviews: [], consents: [], escalations: [],
        facts: [{ factId: "f1", taskId: "t1", statement: "WAL journal mode enabled", confidence: "HIGH" }],
        decisions: [{ decisionId: "d1", question: "Consolidate archive into HarnessView?", chosenOption: "Yes — single Control Plane", status: "ACCEPTED" }],
        evidence: [],
        relations: [{ relationId: "r1", type: "BLOCKS", fromKind: "task", fromId: "t1", toKind: "task", toId: "t2" }],
        works: [], todos: [], agentBlueprints: [], squadRuns: [], fleetNodes: [], remoteNodes: [], events: [],
      },
      activeNodeId: "local",
      busyAction: null,
      runAction: async () => {},
      onNavigate: () => {},
      onSwitchToHarnessChat: () => {},
      onSwitchNode: () => {},
      onOpenRuntimeModal: () => {},
      onOpenNodeModal: () => {},
      onToast: () => {},
    } as unknown as HarnessSubViewContext

    const ledgerHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <HarnessLedgerTab ctx={ledgerCtx} />
        </TooltipProvider>
      </I18nextProvider>,
    )
    expect(ledgerHtml).toContain("Consolidate archive into HarnessView?")
    expect(ledgerHtml).toContain("WAL journal mode enabled")
    expect(ledgerHtml).toContain('data-testid="harness-ledger-relations"')
    expect(ledgerHtml).toContain('data-testid="archive-causal-svg"')
    expect(ledgerHtml).toContain('data-testid="harness-relations-list"')
    expect(ledgerHtml).toContain('data-testid="harness-relation-row-r1"')
    expect(ledgerHtml).toContain("BLOCKS")

    // Strict 1:1 zh-CN / en key parity for all ade.* strings
    expect(Object.keys(adeFinalZh.ade).sort()).toEqual(Object.keys(adeFinalEn.ade).sort())

    // Security & code-splitting guardrails across all owned pane files
    const newFiles = [
      "api/nativeHaTypes.ts", "api/nativeHaClient.ts", "lib/deliverableOfflineHtml.ts",
      "panes/SplitPaneLayout.tsx", "panes/PaneManager.tsx",
      "panes/DeliverablePackPane.tsx", "panes/DocSyncConflictPane.tsx", "panes/FleetTopologyPane.tsx",
      "panes/FleetOnboardingPanel.tsx", "panes/DutyGovernancePane.tsx", "panes/ArchiveCausalGraph.tsx",
      "components/control-plane/HarnessRelationsSection.tsx",
      "components/workbench/PeerHandoffAndDossierSection.tsx",
    ]
    for (const rel of newFiles) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      for (const forbidden of ["window.__TAURI__", "__AI4J_BOOTSTRAP__.token", "@vite-ignore", "text-[12px]", "transition-all", "Sparkles"]) {
        expect(src, `${rel}:${forbidden}`).not.toContain(forbidden)
      }
    }
    const appSecondarySrc = readFileSync(resolve(SRC_ROOT, "components/workbench/AppSecondaryViews.tsx"), "utf8")
    for (const lazyPane of ["DeliverablePackPane", "DocSyncConflictPane", "FleetTopologyPane", "DutyGovernancePane", "PeerHandoffAndDossierSection"]) {
      expect(appSecondarySrc).toContain(lazyPane)
      expect(appSecondarySrc).toContain(`import(`)
    }

    // B-04: Force Takeover dialog renders takeoverError inside <DialogContent> instead of hiding behind modal
    const peerSrc = readFileSync(resolve(SRC_ROOT, "components/workbench/PeerHandoffAndDossierSection.tsx"), "utf8")
    expect(peerSrc).toContain('data-testid="peer-takeover-error"')
    expect(peerSrc).toContain("setTakeoverError(")
    const dialogIdx = peerSrc.indexOf('data-testid="peer-takeover-dialog"')
    expect(dialogIdx).toBeGreaterThan(-1)
    expect(peerSrc.indexOf('data-testid="peer-takeover-error"')).toBeGreaterThan(dialogIdx)
  })
})
