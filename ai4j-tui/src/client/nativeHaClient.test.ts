import { describe, expect, test } from "bun:test"
import { DaemonBackendClient } from "./daemonClient.js"
import { HttpNativeHaClient } from "./nativeHaClient.js"

describe("HttpNativeHaClient & DaemonBackendClient Wave 3-B alignment", () => {
  test("dispatches projections, attention, dossier, capabilities, explain, runtime instances, peer, audit, docsync, and public ledger requests with auth headers", async () => {
    const seen: Array<{ method: string; path: string; query: string; auth: string | null; body: unknown }> = []

    const server = Bun.serve({
      port: 0,
      hostname: "127.0.0.1",
      async fetch(req) {
        const url = new URL(req.url)
        const auth = req.headers.get("authorization")
        const rawBody = req.method === "POST" ? await req.text() : ""
        const parsedBody = rawBody ? JSON.parse(rawBody) : null
        seen.push({ method: req.method, path: url.pathname, query: url.search, auth, body: parsedBody })

        if (url.pathname === "/health") return Response.json({ ok: true })
        if (url.pathname === "/initialize") {
          return Response.json({
            workspace: "/tmp/ws-tui-ha",
            workspaceName: "ws-tui-ha",
            configured: true,
            config: { provider: "openai", protocol: "chat" },
            session: {
              workspace: "/tmp/ws-tui-ha",
              workspaceName: "ws-tui-ha",
              mode: "harness",
              busy: false,
              configured: true,
              provider: "openai",
              protocol: "chat",
              contextTokens: 0,
              contextLimit: 128000,
              modifiedFiles: [],
              mcpServers: [],
              pendingApprovals: [],
            },
            presets: [],
          })
        }
        if (url.pathname === "/events/ticket") return Response.json({ ok: true, ticket: "sse-ha-1" })
        if (url.pathname === "/event") {
          return new Response(": keepalive\n\n", {
            headers: { "Content-Type": "text/event-stream; charset=UTF-8" },
          })
        }
        if (auth === null) {
          return Response.json({ ok: false, errorCode: "UNAUTHENTICATED", error: "Authentication required" }, { status: 401 })
        }
        if (
          auth !== "Bearer owner-secret" &&
          (url.pathname === "/harness/peer/takeover" ||
            url.pathname === "/harness/docsync/materialize" ||
            url.pathname === "/harness/docsync/sync" ||
            url.pathname === "/harness/docsync/conflicts/resolve" ||
            url.pathname === "/harness/public-ledger/export" ||
            url.pathname === "/harness/public-ledger/import" ||
            url.pathname === "/harness/runtime-instances/register" ||
            url.pathname === "/harness/runtime-instances/deregister")
        ) {
          return Response.json(
            { ok: false, errorCode: "WORKER_PRIVILEGE_DENIED", error: "Forbidden: owner credential required" },
            { status: 403 },
          )
        }

        switch (url.pathname) {
          case "/harness/projections/tasks":
            return Response.json({ ok: true, tasks: [{ taskId: "task_1", title: "Ship Wave 3-B", status: "ACTIVE" }], count: 1 })
          case "/harness/projections/works":
            return Response.json({
              ok: true,
              works: [{ workId: "work_1", title: "Wave 3", status: "OPEN", totalTasks: 1, completedTasks: 0, runningTasks: 1, blockedTasks: 0, failedTasks: 0, openEscalations: 0, progressRatio: 0 }],
              count: 1,
            })
          case "/harness/projections/workers":
            return Response.json({ ok: true, workers: [{ workerId: "wrk-1", status: "READY" }], count: 1 })
          case "/harness/projections/fleet":
            return Response.json({ ok: true, fleet: { totalNodes: 1, onlineNodes: 1, totalRuntimeInstances: 1 } })
          case "/harness/projections/evidence":
            return Response.json({ ok: true, evidence: [{ evidenceId: "ev_1", taskId: "task_1", summary: "tests passed" }], count: 1 })
          case "/harness/attention":
            return Response.json({ ok: true, summary: { totalNeedsYou: 1, openEscalations: 0 }, needsYou: [{ itemId: "ny_1", title: "Review task_1" }] })
          case "/harness/dossier":
            return Response.json({
              ok: true,
              slots: [{ slotId: "slot_1", slotKey: "arch", title: "Arch", watermark: 10, contentMarkdown: "brief" }],
              sources: { sinceWatermark: 0, nextWatermark: 10, totalMatching: 1, hasMore: false, items: [{ entityType: "TASK", entityId: "task_1", updatedAtEpochMs: 10, version: 1 }] },
            })
          case "/harness/dossier/slot":
            return Response.json({
              ok: true,
              slot: { slotId: "slot_2", slotKey: parsedBody?.title ?? "slot", title: parsedBody?.title ?? "slot", watermark: 11, contentMarkdown: parsedBody?.summary ?? "" },
            })
          case "/harness/capabilities":
            return Response.json({
              ok: true,
              taskId: url.searchParams.get("taskId"),
              capabilities: [{ action: "dispatch", available: true }, { action: "complete", available: false, reasonCode: "NO_SUBMISSION" }],
            })
          case "/harness/explain":
            return Response.json({
              ok: true,
              ref: url.searchParams.get("ref"),
              explanation: { entityRef: url.searchParams.get("ref"), blocked: false, summary: "Clear" },
            })
          case "/harness/runtime-instances":
            return Response.json({
              ok: true,
              instances: [{ instanceId: "rti_1", runtimeKind: "local-cli", status: "READY", maxConcurrentExecutions: 2, activeExecutions: 0 }],
              count: 1,
            })
          case "/harness/runtime-instances/register":
            return Response.json({
              ok: true,
              instance: { instanceId: parsedBody?.instanceId ?? "rti_1", runtimeKind: parsedBody?.runtimeKind ?? "local-cli", status: "READY", maxConcurrentExecutions: 2, activeExecutions: 0 },
            })
          case "/harness/runtime-instances/heartbeat":
            return Response.json({
              ok: true,
              instance: { instanceId: parsedBody?.instanceId ?? "rti_1", runtimeKind: "local-cli", status: "BUSY", maxConcurrentExecutions: 2, activeExecutions: parsedBody?.activeExecutions ?? 1 },
            })
          case "/harness/runtime-instances/deregister":
            return Response.json({
              ok: true,
              instance: { instanceId: parsedBody?.instanceId ?? "rti_1", runtimeKind: "local-cli", status: "DEREGISTERED", maxConcurrentExecutions: 2, activeExecutions: 0 },
            })
          case "/harness/peer/packets":
            return Response.json({ ok: true, packets: [{ packetId: "cpkt_1", executionId: "exec_1", stewardshipEpoch: 1, status: "CHECKPOINTED" }], count: 1 })
          case "/harness/peer/checkpoint":
            return Response.json({ ok: true, packet: { packetId: "cpkt_1", executionId: parsedBody?.executionId, stewardshipEpoch: 1, status: "CHECKPOINTED" } })
          case "/harness/peer/handoff":
            return Response.json({ ok: true, packet: { packetId: "cpkt_2", executionId: parsedBody?.executionId, stewardshipEpoch: 2, status: "HANDOFF_PENDING" } })
          case "/harness/peer/accept":
            return Response.json({ ok: true, packet: { packetId: parsedBody?.packetId, executionId: "exec_1", stewardshipEpoch: 3, status: "ACCEPTED" } })
          case "/harness/peer/takeover":
            return Response.json({ ok: true, packet: { packetId: "cpkt_3", executionId: parsedBody?.executionId, stewardshipEpoch: 4, status: "TAKEN_OVER" } })
          case "/harness/audit/certificates":
            return Response.json({
              ok: true,
              certificates: [{ certificateId: "cert_1", taskId: "task_1", taskStatus: "DONE", submissionId: "sub_1", submissionDigest: "abc", allGatesPassed: true, completionDigest: "def" }],
              count: 1,
            })
          case "/harness/audit/certificate":
            return Response.json({
              ok: true,
              certificate: { certificateId: "cert_1", taskId: parsedBody?.taskId, taskStatus: "DONE", submissionId: "sub_1", submissionDigest: "abc", allGatesPassed: true, completionDigest: "def" },
              verification: { valid: true, verifiedSliceCount: 0, verifiedEntryCount: 0, certificateVerified: true, failures: [] },
            })
          case "/harness/audit/export":
            return Response.json({
              ok: true,
              manifest: { sliceId: "slice_1_5", entriesFileName: "slice_1_5.jsonl", firstSeq: 1, lastSeq: 5, entryCount: 5, prevRootHash: "00", firstPrevChainHash: "00", lastChainHash: "aa", entriesDigest: "bb", rootHash: "cc" },
              entriesFile: ".ai4j/audit-exports/slice_1_5.jsonl",
              manifestFile: ".ai4j/audit-exports/slice_1_5.manifest.json",
              entryCount: 5,
            })
          case "/harness/audit/verify":
            if (parsedBody?.entriesFile === "tampered.jsonl") {
              return Response.json({
                ok: true,
                verification: { valid: false, verifiedSliceCount: 0, verifiedEntryCount: 0, certificateVerified: false, failures: ["entriesDigest mismatch"] },
              })
            }
            return Response.json({
              ok: true,
              verification: { valid: true, verifiedSliceCount: 1, verifiedEntryCount: 5, certificateVerified: false, failures: [] },
            })
          case "/harness/docsync/status":
            return Response.json({
              ok: true,
              report: { gitLocked: false, cleanCount: 1, localModifiedCount: 0, centerModifiedCount: 0, conflictCount: 0, frontmatterViolationCount: 0, missingLocalCount: 0, entries: [] },
              enabled: true,
              docsDir: "/tmp/ws-tui-ha/.ai4j/docsync",
              pausedByGitLock: false,
            })
          case "/harness/docsync/materialize":
            return Response.json({ ok: true, result: { materializedCount: 2, unchangedCount: 0 }, docsDir: "/tmp/ws-tui-ha/.ai4j/docsync" })
          case "/harness/docsync/sync":
            return parsedBody?.dryRun
              ? Response.json({ ok: true, dryRun: true, plan: { pushCount: 1, pullCount: 0, conflictCount: 0 }, docsDir: "/tmp/ws-tui-ha/.ai4j/docsync" })
              : Response.json({ ok: true, dryRun: false, result: { clean: true, pushedToCenterCount: 1 }, docsDir: "/tmp/ws-tui-ha/.ai4j/docsync" })
          case "/harness/docsync/conflicts":
            return Response.json({ ok: true, conflicts: [{ docId: "doc_1", entityType: "TASK", entityId: "task_1", relativePath: "tasks/task_1.md", status: "CONFLICT" }], count: 1 })
          case "/harness/docsync/conflicts/resolve":
            return Response.json({ ok: true, result: { docId: parsedBody?.docId, strategy: parsedBody?.strategy, resultingStatus: "CLEAN" } })
          case "/harness/public-ledger/export":
            return Response.json({ ok: true, result: { exportedCount: 3, redactedCount: 1 }, publicDir: "/tmp/ws-tui-ha/.harness-public" })
          case "/harness/public-ledger/import":
            return Response.json({ ok: true, result: { importedCount: 2, updatedCount: 1, unchangedCount: 0 }, publicDir: "/tmp/ws-tui-ha/.harness-public" })
          default:
            return Response.json({ ok: false, error: "not found" }, { status: 404 })
        }
      },
    })

    const baseUrl = `http://127.0.0.1:${server.port}`
    const daemonClient = new DaemonBackendClient({
      workspace: "/tmp/ws-tui-ha",
      attachUrl: baseUrl,
      attachToken: "owner-secret",
      spawnDaemonIfNeeded: false,
    })

    try {
      await daemonClient.connect()
      const ha = daemonClient.nativeHaClient

      expect((await ha.listTaskProjections({ scope: "repo-a" })).count).toBe(1)
      expect((await ha.listWorkProjections({ scope: "repo-a" })).works[0]?.workId).toBe("work_1")
      expect((await ha.listWorkerProjections()).count).toBe(1)
      expect((await ha.getFleetProjection()).fleet.onlineNodes).toBe(1)
      expect((await ha.listEvidenceProjections({ taskId: "task_1" })).evidence[0]?.evidenceId).toBe("ev_1")
      expect((await ha.getAttention()).needsYou.length).toBe(1)
      expect((await ha.getDossier({ cursor: 0, limit: 20 })).slots[0]?.slotId).toBe("slot_1")
      expect((await ha.upsertDossierSlot({ title: "Decision Summary", summary: "Use SQLite", citations: ["fact_1"] })).slot.slotId).toBe("slot_2")
      expect((await ha.getTaskCapabilities("task_1")).capabilities[0]?.action).toBe("dispatch")
      expect((await ha.explainBlocker("task_1")).explanation.blocked).toBe(false)

      expect((await ha.listRuntimeInstances({ status: "READY" })).count).toBe(1)
      expect((await ha.registerRuntimeInstance({ instanceId: "rti_1", runtimeKind: "local-cli" })).instance.status).toBe("READY")
      expect((await ha.heartbeatRuntimeInstance({ instanceId: "rti_1", activeExecutions: 1 })).instance.status).toBe("BUSY")
      expect((await ha.deregisterRuntimeInstance({ instanceId: "rti_1", reason: "maintenance" })).instance.status).toBe("DEREGISTERED")

      expect((await ha.listPeerPackets({ executionId: "exec_1" })).count).toBe(1)
      expect((await ha.checkpointPeer({ executionId: "exec_1", wipCommitSha: "abc123" })).packet.status).toBe("CHECKPOINTED")
      expect((await ha.handoffPeer({ executionId: "exec_1", wipCommitSha: "abc123", toNodeId: "node-2" })).packet.status).toBe("HANDOFF_PENDING")
      expect((await ha.acceptPeerHandoff({ packetId: "cpkt_2", workerId: "wrk-2" })).packet.status).toBe("ACCEPTED")
      expect((await ha.takeoverPeer({ executionId: "exec_1", humanConfirmed: true, reason: "stalled worker" })).packet.status).toBe("TAKEN_OVER")

      expect((await ha.listAuditCertificates()).count).toBe(1)
      expect((await ha.issueAuditCertificate({ taskId: "task_1" })).verification.certificateVerified).toBe(true)
      const exported = await ha.exportAuditSlice({ afterSeq: 0, limit: 100 })
      expect(exported.entryCount).toBe(5)
      expect((await ha.verifyAuditOffline({ manifestFile: exported.manifestFile, entriesFile: exported.entriesFile })).verification.valid).toBe(true)
      expect((await ha.verifyAuditOffline({ manifestFile: exported.manifestFile, entriesFile: "tampered.jsonl" })).verification.valid).toBe(false)

      expect((await ha.getDocSyncStatus()).enabled).toBe(true)
      expect((await ha.materializeDocs()).ok).toBe(true)
      expect((await ha.syncDocs({ dryRun: true })).dryRun).toBe(true)
      expect((await ha.syncDocs({ dryRun: false })).dryRun).toBe(false)
      expect((await ha.listDocSyncConflicts()).count).toBe(1)
      expect((await ha.resolveDocSyncConflict({ docId: "doc_1", strategy: "resolve", resolvedBody: "merged" })).ok).toBe(true)
      expect((await ha.exportPublicLedger({ mode: "PUBLIC_EXPORT_REDACT" })).publicDir).toContain(".harness-public")
      expect((await ha.importPublicLedger()).ok).toBe(true)

      // Verify query string encoding and auth header propagation
      expect(seen.some((r) => r.path === "/harness/projections/tasks" && r.query === "?scope=repo-a" && r.auth === "Bearer owner-secret")).toBe(true)
      expect(seen.some((r) => r.path === "/harness/projections/evidence" && r.query === "?taskId=task_1")).toBe(true)
      expect(seen.some((r) => r.path === "/harness/dossier" && r.query === "?cursor=0&limit=20")).toBe(true)
      expect(seen.some((r) => r.path === "/harness/peer/takeover" && (r.body as { humanConfirmed?: boolean })?.humanConfirmed === true)).toBe(true)

      // Verify 401 and 403 fail-closed error propagation
      const unauthClient = new HttpNativeHaClient({
        getConnection: () => ({ baseUrl, workspace: "/tmp/ws-tui-ha" }),
      })
      await expect(unauthClient.listTaskProjections()).rejects.toThrow(/Authentication required|401/i)

      const agentClient = new HttpNativeHaClient({
        getConnection: () => ({ baseUrl, workspace: "/tmp/ws-tui-ha", token: "agent-scoped-token" }),
      })
      await expect(
        agentClient.takeoverPeer({ executionId: "exec_1", humanConfirmed: true, reason: "spoof" }),
      ).rejects.toThrow(/Forbidden|403/i)
      await expect(agentClient.materializeDocs()).rejects.toThrow(/Forbidden|403/i)
      await expect(agentClient.exportPublicLedger()).rejects.toThrow(/Forbidden|403/i)
      await expect(agentClient.registerRuntimeInstance({ runtimeKind: "local-cli" })).rejects.toThrow(/Forbidden|403/i)

      // Verify disconnected client guard
      const disconnectedClient = new HttpNativeHaClient({ getConnection: () => null })
      await expect(disconnectedClient.getAttention()).rejects.toThrow(/not connected/i)
    } finally {
      await daemonClient.disconnect()
      server.stop(true)
    }
  })
})
