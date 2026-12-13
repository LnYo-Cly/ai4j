import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { TuiCenterClient, TuiCenterApiError } from "./client/centerClient.js"
import { parseCenterSlashCommand } from "./client/centerCommands.js"
import { TuiCenterM2Client } from "./client/centerDispatchClient.js"
import { isTuiM2ConflictError } from "./client/centerDispatchTypes.js"
import {
  applyCenterM2SseEvent,
  executeCenterSlashCommand,
  syncCenterM2SseIncrementally,
  type CenterM2LiveState,
} from "./client/centerRuntimeController.js"
import {
  HarnessCenterDualPane,
  createCenterDualPaneState,
  getCenterViewMode,
  reduceCenterDualPaneKey,
} from "./components/HarnessCenterDualPane.js"
import { SLASH_COMMANDS } from "./lib/slashCommands.js"
import { getThemeByName } from "./theme/themes.js"

function jsonResp(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

describe("OpenTUI M2 Control Plane (Packages, Dispatch, Review, Recovery, PeerInbox)", () => {
  test("centerM2Client sends auth/tenant/idempotency headers, exact REST paths & queries, and parses 409 conflicts", async () => {
    const calls: Array<{ method: string; url: string; headers: Record<string, string>; body?: unknown }> = []
    const fetchImpl = (async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input)
      const method = init?.method || "GET"
      const headers = (init?.headers ?? {}) as Record<string, string>
      const body = init?.body ? JSON.parse(String(init.body)) : undefined
      calls.push({ method, url, headers, body })

      if (url.includes("/dispatch/conflict-node")) {
        return jsonResp({ errorCode: "NO_ELIGIBLE_NODE", message: "No GPU node matches tags" }, 409)
      }
      if (url.endsWith("/tasks/t-self/dispatch-review")) {
        return jsonResp({ errorCode: "SELF_REVIEW_FORBIDDEN", message: "Submitter cannot review own work" }, 409)
      }
      if (url.endsWith("/executions/exe-fenced/recover")) {
        return jsonResp({ errorCode: "EPOCH_FENCED", message: "Stale writer epoch fenced" }, 409)
      }
      if (url.includes("/packages/agents/validate")) return jsonResp({ valid: true, packageType: "AGENT", errors: [], warnings: [] })
      if (url.includes("/packages/squads/validate")) return jsonResp({ valid: true, packageType: "SQUAD", errors: [], warnings: [] })
      if (url.includes("/packages/agents/install")) return jsonResp({ package: { blueprintId: "bp-1", name: "coder", version: 2, active: true } })
      if (url.includes("/packages/squads/install")) return jsonResp({ package: { squadPackageId: "sq-1", name: "core", version: 1, active: true } })
      if (url.includes("/packages/agents/coder")) return jsonResp({ name: "coder", active: { blueprintId: "bp-1", name: "coder", version: 2, active: true }, versions: [] })
      if (url.includes("/packages/squads/core")) return jsonResp({ name: "core", active: { squadPackageId: "sq-1", name: "core", version: 1, active: true }, versions: [] })
      if (url.includes("/packages/agents")) return jsonResp({ tenantId: "tenant-m2", packages: [], count: 0 })
      if (url.includes("/packages/squads")) return jsonResp({ tenantId: "tenant-m2", packages: [], count: 0 })
      if (url.includes("/dispatch/candidates")) return jsonResp({ tenantId: "tenant-m2", eligibleCount: 1, totalCount: 1, candidates: [] })
      if (url.endsWith("/dispatch/recover")) return jsonResp({ report: { recoveredCount: 1, requeuedCount: 1, markedUnknownCount: 0, fencedLeaseIds: ["l1"], staleNodeIds: ["n1"], recoveredExecutions: [] }, recoveredCount: 1, requeuedCount: 1, markedUnknownCount: 0, fencedLeaseIds: ["l1"], staleNodeIds: ["n1"], recoveredExecutions: [] })
      if (url.endsWith("/dispatch")) {
        if ((body as { taskId?: string })?.taskId === "t-no-node") {
          return jsonResp({ errorCode: "NO_ELIGIBLE_NODE", message: "No eligible GPU node" }, 409)
        }
        return jsonResp({ execution: { executionId: "exe-1", taskId: "t-1", status: "READY" }, dispatch: { execution: { executionId: "exe-1", taskId: "t-1", status: "READY" }, eligibleNodeCount: 1, effectiveRequiredTags: ["gpu"], candidates: [] } })
      }
      if (url.endsWith("/tasks/t-1/dispatch-review")) return jsonResp({ alreadyDispatched: false, execution: { executionId: "exe-rev-1", taskId: "t-1", status: "READY", executionKind: "REVIEW" }, reviewDispatch: { execution: { executionId: "exe-rev-1", taskId: "t-1", status: "READY" }, taskId: "t-1", alreadyDispatched: false, eligibleNodeCount: 1, excludedActors: ["agent-a"], excludedNodeIds: ["n-1"], candidates: [] } })
      if (url.endsWith("/executions/exe-1/recover")) return jsonResp({ execution: { executionId: "exe-1", taskId: "t-1", status: "READY" }, recovery: { execution: { executionId: "exe-1", taskId: "t-1", status: "READY" }, mode: "REQUEUE", requeued: true, markedUnknown: false } })
      if (url.includes("/peers/inbox")) return jsonResp({ items: [], nextCursor: null, hasMore: false })
      if (url.endsWith("/peers/messages")) return jsonResp({ messageId: "pm-1", status: "UNREAD", message: { messageId: "pm-1", senderActorId: "a", recipientActorId: "b", status: "UNREAD" } })
      if (url.endsWith("/peers/messages/pm-1/reply")) return jsonResp({ messageId: "pm-2", replyToMessageId: "pm-1", status: "UNREAD", message: { messageId: "pm-2", senderActorId: "b", recipientActorId: "a", status: "UNREAD" } })
      if (url.endsWith("/peers/messages/pm-1/ack")) return jsonResp({ messageId: "pm-1", status: "ACKNOWLEDGED", message: { messageId: "pm-1", senderActorId: "a", recipientActorId: "b", status: "ACKNOWLEDGED" } })
      return jsonResp({})
    }) as typeof fetch

    const baseClient = new TuiCenterClient({ baseUrl: "https://center.m2.example", tenantId: "tenant-m2", fetchImpl })
    const m2 = TuiCenterM2Client.fromCenterClient(baseClient)
    baseClient.setSession("jwt-live-m2", "tenant-m2")

    await m2.listAgentPackages({ scope: "repo:a" })
    await m2.inspectAgentPackage("coder")
    await m2.validateAgentPackage({ name: "coder" })
    await m2.installAgentPackage({ name: "coder" }, "idem-agent-1")
    await m2.listSquadPackages({ scope: "repo:a" })
    await m2.inspectSquadPackage("core")
    await m2.validateSquadPackage({ name: "core" })
    await m2.installSquadPackage({ name: "core" })
    await m2.previewDispatchCandidates({ agentId: "coder", requiredTags: ["gpu", "linux"], excludedNodeIds: ["n-bad"] })
    await m2.dispatchTask({ taskId: "t-1", requiredTags: ["gpu"] })
    await m2.dispatchReview("t-1", { reviewerAgentId: "reviewer", strictNodeIsolation: true })
    await m2.recoverExecution("exe-1", { mode: "REQUEUE", force: true })
    await m2.recoverStaleDispatches({ mode: "MARK_UNKNOWN", staleNodeThresholdMs: 30000 })
    await m2.listPeerInbox({ recipient: "node-b", status: "UNREAD", correlationId: "corr-1", includeExpired: false, limit: 25 })
    await m2.sendPeerMessage({ recipientActorId: "node-b", topic: "sync", body: "hi" })
    await m2.replyPeerMessage("pm-1", { body: "ack-reply" })
    await m2.ackPeerMessage("pm-1")

    expect(calls.length).toBe(17)
    for (const c of calls) {
      expect(c.headers.Authorization).toBe("Bearer jwt-live-m2")
      expect(c.headers["X-Ai4j-Tenant-Id"]).toBe("tenant-m2")
    }
    expect(calls[3].headers["Idempotency-Key"]).toBe("idem-agent-1")
    expect(calls[7].headers["Idempotency-Key"]).toMatch(/^tui_pkg_squad_/)
    expect(calls[8].url).toContain("requiredTags=gpu%2Clinux")
    expect(calls[8].url).toContain("excludedNodeIds=n-bad")
    expect(calls[9].headers["Idempotency-Key"]).toMatch(/^tui_dispatch_/)
    expect(calls[10].headers["Idempotency-Key"]).toMatch(/^tui_dispatch_rev_/)
    expect(calls[11].headers["Idempotency-Key"]).toMatch(/^tui_recover_exec_/)
    expect(calls[12].headers["Idempotency-Key"]).toMatch(/^tui_recover_stale_/)
    expect(calls[13].url).toContain("recipient=node-b")
    expect(calls[13].url).toContain("status=UNREAD")
    expect(calls[13].url).toContain("correlationId=corr-1")
    expect(calls[14].headers["Idempotency-Key"]).toMatch(/^tui_peer_send_/)
    expect(calls[15].headers["Idempotency-Key"]).toMatch(/^tui_peer_reply_/)

    // 409 structured conflict parsing: NO_ELIGIBLE_NODE, SELF_REVIEW_FORBIDDEN, EPOCH_FENCED
    for (const [fn, expectedCode] of [
      [() => m2.dispatchTask({ taskId: "t-no-node" }), "NO_ELIGIBLE_NODE"],
      [() => m2.dispatchReview("t-self"), "SELF_REVIEW_FORBIDDEN"],
      [() => m2.recoverExecution("exe-fenced"), "EPOCH_FENCED"],
    ] as const) {
      let caught: unknown
      try {
        await fn()
      } catch (err) {
        caught = err
      }
      expect(caught).toBeInstanceOf(TuiCenterApiError)
      expect(isTuiM2ConflictError(caught)).toBe(true)
      expect((caught as TuiCenterApiError).status).toBe(409)
      expect((caught as TuiCenterApiError).errorCode).toBe(expectedCode)
    }
  })

  test("centerM2Commands parses and executes /packages, /dispatch, /dispatch-review, /recover, /peers and offline fallback", async () => {
    const seenUrls: string[] = []
    const fetchImpl = (async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input)
      seenUrls.push(`${init?.method || "GET"} ${url}`)
      if (url.endsWith("/packages/agents")) {
        return jsonResp({ tenantId: "t1", count: 1, packages: [{ blueprintId: "bp-1", name: "coder", version: 3, model: "gpt-4o", active: true, metadata: { reviewEligible: true } }] })
      }
      if (url.endsWith("/packages/squads")) {
        return jsonResp({ tenantId: "t1", count: 1, packages: [{ squadPackageId: "sq-1", name: "backend", version: 2, leaderAgentId: "coder", memberAgentIds: ["coder", "rev"], active: true }] })
      }
      if (url.endsWith("/packages/agents/coder")) {
        return jsonResp({ name: "coder", active: { blueprintId: "bp-1", name: "coder", version: 3, model: "gpt-4o", capabilities: ["java"], active: true, metadata: { reviewEligible: true, requiredTags: ["jdk8"] } }, versions: [{}, {}] })
      }
      if (url.includes("/dispatch/candidates")) {
        return jsonResp({ tenantId: "t1", eligibleCount: 1, totalCount: 2, candidates: [{ nodeId: "edge-gpu-1", status: "ACTIVE", eligible: true, stale: false, activeExecutions: 1, maxConcurrentExecutions: 4, remainingCapacity: 3, tags: ["gpu"], mismatchReasons: [] }] })
      }
      if (url.endsWith("/dispatch")) {
        return jsonResp({ execution: { executionId: "exe-99", taskId: "task-9", status: "READY", targetNodeId: "edge-gpu-1" }, dispatch: { execution: { executionId: "exe-99", taskId: "task-9", status: "READY" }, resolvedAgentId: "coder", effectiveTargetModel: "gpt-4o", eligibleNodeCount: 1, effectiveRequiredTags: ["gpu"], candidates: [] } })
      }
      if (url.endsWith("/tasks/task-9/dispatch-review")) {
        return jsonResp({ alreadyDispatched: false, execution: { executionId: "exe-rev-9", taskId: "task-9", status: "READY" }, reviewDispatch: { execution: { executionId: "exe-rev-9", taskId: "task-9", status: "READY" }, taskId: "task-9", submissionId: "sub-9", reviewerAgentId: "auditor", submitterActor: "agent:coder", alreadyDispatched: false, eligibleNodeCount: 1, excludedActors: ["agent:coder"], excludedNodeIds: ["edge-gpu-1"], candidates: [] } })
      }
      if (url.endsWith("/executions/exe-99/recover")) {
        return jsonResp({ execution: { executionId: "exe-99", taskId: "task-9", status: "READY" }, recovery: { execution: { executionId: "exe-99", taskId: "task-9", status: "READY" }, mode: "REASSIGN", previousLeaseId: "lease-7", previousFencingToken: 4, previousNodeId: "edge-dead", recoveryReason: "node lost", requeued: true, markedUnknown: false } })
      }
      if (url.endsWith("/dispatch/recover")) {
        return jsonResp({ report: { recoveredCount: 2, requeuedCount: 1, markedUnknownCount: 1, fencedLeaseIds: ["l-1", "l-2"], staleNodeIds: ["edge-dead"], recoveredExecutions: [] }, recoveredCount: 2, requeuedCount: 1, markedUnknownCount: 1, fencedLeaseIds: ["l-1", "l-2"], staleNodeIds: ["edge-dead"], recoveredExecutions: [] })
      }
      if (url.includes("/peers/inbox")) {
        return jsonResp({ items: [{ messageId: "msg-1", senderActorId: "node-a", recipientActorId: "node-b", topic: "sync", correlationId: "c-1", status: "UNREAD", body: "Ready for merge" }], nextCursor: null, hasMore: false })
      }
      if (url.endsWith("/peers/messages")) {
        return jsonResp({ messageId: "msg-2", status: "UNREAD", correlationId: "c-2", message: { messageId: "msg-2", senderActorId: "me", recipientActorId: "node-b", status: "UNREAD" } })
      }
      if (url.endsWith("/peers/messages/msg-1/reply")) {
        return jsonResp({ messageId: "msg-3", replyToMessageId: "msg-1", status: "UNREAD", message: { messageId: "msg-3", senderActorId: "me", recipientActorId: "node-a", status: "UNREAD" } })
      }
      if (url.endsWith("/peers/messages/msg-1/ack")) {
        return jsonResp({ messageId: "msg-1", status: "ACKNOWLEDGED", acknowledgedBy: "user-alice", message: { messageId: "msg-1", senderActorId: "node-a", recipientActorId: "node-b", status: "ACKNOWLEDGED" } })
      }
      return jsonResp({})
    }) as typeof fetch

    const client = new TuiCenterClient({ baseUrl: "https://center.m2.example", accessToken: "tok", tenantId: "t1", fetchImpl })
    const makeDeps = (c: TuiCenterClient | null) => ({
      client: c,
      profile: c ? { name: "prod", url: "https://center.m2.example", basePath: "/api/harness", tenantId: "t1", accessToken: "tok" } : null,
      overview: null,
      liveState: { works: [], tasks: [], executions: [], agenda: null, sseStatus: "connected" as const, lastSeq: 1 },
      pendingDeviceAuth: null,
      onOpenDualPane: () => {},
      onSessionUpdated: () => {},
      onPendingDeviceAuth: () => {},
    })

    // Offline graceful handling
    const offline = await executeCenterSlashCommand(parseCenterSlashCommand("/packages")!, makeDeps(null))
    expect(offline.level).toBe("error")
    expect(offline.text).toContain("No Harness Center attached")

    // /packages all & inspect
    const pkgAll = await executeCenterSlashCommand(parseCenterSlashCommand("/packages")!, makeDeps(client))
    expect(pkgAll.text).toContain("coder v3")
    expect(pkgAll.text).toContain("backend v2")
    const pkgInspect = await executeCenterSlashCommand(parseCenterSlashCommand("/packages inspect agent coder")!, makeDeps(client))
    expect(pkgInspect.text).toContain("Agent Package: coder")
    expect(pkgInspect.text).toContain("jdk8")

    // /dispatch --preview & submit
    const preview = await executeCenterSlashCommand(parseCenterSlashCommand("/dispatch task-9 --tags gpu --preview")!, makeDeps(client))
    expect(preview.text).toContain("edge-gpu-1")
    expect(preview.text).toContain("[ELIGIBLE]")
    const dispatched = await executeCenterSlashCommand(parseCenterSlashCommand("/dispatch task-9 --agent coder --tags gpu --node edge-gpu-1 --model gpt-4o")!, makeDeps(client))
    expect(dispatched.level).toBe("success")
    expect(dispatched.text).toContain("exe-99")

    // /dispatch-review
    const rev = await executeCenterSlashCommand(parseCenterSlashCommand("/dispatch-review task-9 --submission sub-9 --reviewer auditor --strict-node")!, makeDeps(client))
    expect(rev.level).toBe("success")
    expect(rev.text).toContain("exe-rev-9")
    expect(rev.text).toContain("ExcludedNodes: edge-gpu-1")

    // /recover single & stale
    const recOne = await executeCenterSlashCommand(parseCenterSlashCommand('/recover exe-99 --mode REASSIGN --force --reason "node lost"')!, makeDeps(client))
    expect(recOne.level).toBe("success")
    expect(recOne.text).toContain("mode=REASSIGN")
    const recStale = await executeCenterSlashCommand(parseCenterSlashCommand("/recover stale --mode MARK_UNKNOWN --stale-ms 30000")!, makeDeps(client))
    expect(recStale.level).toBe("success")
    expect(recStale.text).toContain("recovered=2")

    // /peers inbox (PENDING -> UNREAD), send, reply, ack
    const inbox = await executeCenterSlashCommand(parseCenterSlashCommand("/peers inbox --status PENDING")!, makeDeps(client))
    expect(inbox.text).toContain("msg-1")
    expect(seenUrls.some((u) => u.includes("/peers/inbox") && u.includes("status=UNREAD"))).toBe(true)
    const sent = await executeCenterSlashCommand(parseCenterSlashCommand('/peers send node-b "Check GPU metrics" --subject health --corr c-2')!, makeDeps(client))
    expect(sent.text).toContain("msg-2")
    const replied = await executeCenterSlashCommand(parseCenterSlashCommand('/peers reply msg-1 "Looks good"')!, makeDeps(client))
    expect(replied.text).toContain("msg-3")
    const acked = await executeCenterSlashCommand(parseCenterSlashCommand("/peers ack msg-1")!, makeDeps(client))
    expect(acked.text).toContain("ACKNOWLEDGED")

    // Slash completion registry contains all 5 M2 commands
    const names = new Set(SLASH_COMMANDS.map((c) => c.command))
    for (const cmd of ["/packages", "/dispatch", "/dispatch-review", "/recover", "/peers"]) {
      expect(names.has(cmd)).toBe(true)
    }
  })

  test("centerRuntimeController applies M2 SSE events incrementally without full-overview polling", async () => {
    let state: CenterM2LiveState = { agentPackages: [], squadPackages: [], peerMessages: [], executions: [], lastSeq: 0 }

    const p1 = applyCenterM2SseEvent(state, { tenantId: "t1", seq: 10, eventId: "e10", eventType: "package.installed", entityType: "AGENT_BLUEPRINT", entityId: "bp-1", payload: { name: "reviewer", version: 2, model: "o3" } }, "t1")
    expect(p1.refreshPackages).toBe(true)
    expect(p1.state.agentPackages[0]?.name).toBe("reviewer")
    state = p1.state

    const p2 = applyCenterM2SseEvent(state, { tenantId: "t1", seq: 11, eventId: "e11", eventType: "execution.dispatched", entityType: "EXECUTION", entityId: "exe-1", payload: { taskId: "t-1", status: "READY", requiredTags: ["gpu"] } }, "t1")
    expect(p2.refreshExecutions).toBe(true)
    expect(p2.state.executions[0]?.executionId).toBe("exe-1")
    state = p2.state

    const p3 = applyCenterM2SseEvent(state, { tenantId: "t1", seq: 12, eventId: "e12", eventType: "review.dispatched", entityType: "EXECUTION", entityId: "exe-rev-1", payload: { taskId: "t-1", reviewerAgentId: "reviewer", submissionId: "sub-1" } }, "t1")
    expect(p3.state.executions.find((e) => e.executionId === "exe-rev-1")?.executionKind).toBe("REVIEW")
    state = p3.state

    const p4 = applyCenterM2SseEvent(state, { tenantId: "t1", seq: 13, eventId: "e13", eventType: "dispatch.recovered", entityType: "EXECUTION", entityId: "exe-1", payload: { mode: "MARK_UNKNOWN", markedUnknown: true } }, "t1")
    expect(p4.state.executions.find((e) => e.executionId === "exe-1")?.status).toBe("UNKNOWN")
    state = p4.state

    const p5 = applyCenterM2SseEvent(state, { tenantId: "t1", seq: 14, eventId: "e14", eventType: "peer.message.sent", entityType: "PEER_MESSAGE", entityId: "pm-1", payload: { messageId: "pm-1", senderActorId: "node-a", recipientActorId: "node-b", topic: "sync", body: "hello" } }, "t1")
    expect(p5.refreshPeerInbox).toBe(true)
    expect(p5.state.peerMessages[0]?.status).toBe("UNREAD")
    state = p5.state

    const p6 = applyCenterM2SseEvent(state, { tenantId: "t1", seq: 15, eventId: "e15", eventType: "peer.message.acknowledged", entityType: "PEER_MESSAGE", entityId: "pm-1", payload: { messageId: "pm-1", acknowledgedBy: "node-b" } }, "t1")
    expect(p6.state.peerMessages[0]?.status).toBe("ACKNOWLEDGED")
    state = p6.state

    const p7 = applyCenterM2SseEvent(state, { tenantId: "t1", seq: 16, eventId: "e16", eventType: "peer.message.replied", entityType: "PEER_MESSAGE", entityId: "pm-2", payload: { messageId: "pm-2", replyToMessageId: "pm-1", senderActorId: "node-b", recipientActorId: "node-a", body: "done" } }, "t1")
    expect(p7.state.peerMessages.find((m) => m.messageId === "pm-1")?.status).toBe("REPLIED")
    state = p7.state

    // Foreign tenant frame is strictly dropped
    const foreign = applyCenterM2SseEvent(state, { tenantId: "tenant-other", seq: 17, eventId: "e17", eventType: "peer.message.sent", payload: { messageId: "pm-secret" } }, "t1")
    expect(foreign.handled).toBe(false)

    // Incremental sync calls ONLY targeted endpoints (never full overview /works or /tasks)
    const calledPaths: string[] = []
    const m2 = new TuiCenterM2Client({
      baseUrl: "https://center.m2.example",
      accessToken: "tok",
      tenantId: "t1",
      fetchImpl: (async (input: string | URL | Request) => {
        calledPaths.push(String(input))
        if (String(input).includes("/peers/inbox")) return jsonResp({ items: state.peerMessages, nextCursor: null, hasMore: false })
        return jsonResp({ tenantId: "t1", packages: [], count: 0 })
      }) as typeof fetch,
    })
    let refreshedInboxCount = 0
    await syncCenterM2SseIncrementally({
      patch: p5,
      activeSection: "peers",
      m2Client: m2,
      onPeerInboxRefreshed: (msgs) => {
        refreshedInboxCount = msgs.length
      },
    })
    expect(refreshedInboxCount).toBe(2)
    expect(calledPaths.every((p) => p.includes("/peers/inbox"))).toBe(true)
  })

  test("HarnessCenterDualPane renders Dispatch & Peers views and handles keyboard navigation/actions without hotkey collisions", async () => {
    // Pure key reducer collision check: d -> dispatch, i -> peers, j/k still scroll, c/K ack in peers, R recover vs r refresh
    let st = createCenterDualPaneState()
    expect(getCenterViewMode(st.section)).toBe("ledger")
    st = reduceCenterDualPaneKey(st, { name: "d" }, 4).state
    expect(st.section).toBe("dispatch")
    expect(getCenterViewMode(st.section)).toBe("dispatch")
    expect(reduceCenterDualPaneKey(st, { name: "v" }, 4).action).toBe("dispatch_review")
    expect(reduceCenterDualPaneKey(st, { name: "r" }, 4).action).toBe("refresh")
    expect(reduceCenterDualPaneKey(st, { name: "r", shift: true, sequence: "R" }, 4).action).toBe("recover_dispatch")
    st = reduceCenterDualPaneKey(st, { name: "i" }, 2).state
    expect(st.section).toBe("peers")
    st = reduceCenterDualPaneKey(st, { name: "j" }, 2).state
    expect(st.selectedIndex).toBe(1)
    st = reduceCenterDualPaneKey(st, { name: "k" }, 2).state
    expect(st.selectedIndex).toBe(0)
    expect(reduceCenterDualPaneKey(st, { name: "c" }, 2).action).toBe("ack_peer")
    expect(reduceCenterDualPaneKey(st, { name: "k", shift: true, sequence: "K" }, 2).action).toBe("ack_peer")

    const m2Actions: string[] = []
    const m2Client = new TuiCenterM2Client({
      baseUrl: "https://center.m2.example",
      accessToken: "tok",
      tenantId: "t1",
      fetchImpl: (async (input: string | URL | Request, init?: RequestInit) => {
        const url = String(input)
        m2Actions.push(`${init?.method || "GET"} ${url}`)
        if (url.endsWith("/tasks/task-rev/dispatch-review")) {
          return jsonResp({ alreadyDispatched: false, execution: { executionId: "exe-rev-88", taskId: "task-rev", status: "READY" }, reviewDispatch: { execution: { executionId: "exe-rev-88", taskId: "task-rev", status: "READY" }, taskId: "task-rev", alreadyDispatched: false, eligibleNodeCount: 1, excludedActors: [], excludedNodeIds: [], candidates: [] } })
        }
        if (url.endsWith("/executions/exe-stale/recover")) {
          return jsonResp({ execution: { executionId: "exe-stale", taskId: "task-rev", status: "READY" }, recovery: { execution: { executionId: "exe-stale", taskId: "task-rev", status: "READY" }, mode: "REQUEUE", requeued: true, markedUnknown: false } })
        }
        if (url.endsWith("/peers/messages/pm-77/ack")) {
          return jsonResp({ messageId: "pm-77", status: "ACKNOWLEDGED", acknowledgedBy: "operator", message: { messageId: "pm-77", senderActorId: "edge-1", recipientActorId: "edge-2", topic: "handoff", correlationId: "corr-77", status: "ACKNOWLEDGED", body: "Please verify PR #42" } })
        }
        if (url.endsWith("/peers/messages/pm-77/reply")) {
          return jsonResp({ messageId: "pm-78", replyToMessageId: "pm-77", status: "UNREAD", message: { messageId: "pm-78", senderActorId: "edge-2", recipientActorId: "edge-1", status: "UNREAD", body: "ok" } })
        }
        if (url.includes("/peers/inbox")) {
          return jsonResp({ items: [{ messageId: "pm-77", senderActorId: "edge-1", recipientActorId: "edge-2", topic: "handoff", correlationId: "corr-77", status: "REPLIED", body: "Please verify PR #42" }], nextCursor: null, hasMore: false })
        }
        return jsonResp({ tenantId: "t1", packages: [], count: 0 })
      }) as typeof fetch,
    })

    const setup = await testRender(
      () => (
        <HarnessCenterDualPane
          open={true}
          theme={getThemeByName("opencode")}
          profile={{ name: "prod", url: "https://center.m2.example", basePath: "/api/harness", tenantId: "t1" }}
          client={null}
          m2Client={m2Client}
          initialAgentPackages={[{ blueprintId: "bp-1", name: "java-coder", version: 2, model: "gpt-4o", active: true }]}
          initialSquadPackages={[{ squadPackageId: "sq-1", name: "release-squad", version: 1, leaderAgentId: "java-coder", memberAgentIds: ["java-coder"], active: true }]}
          initialTasks={[{ taskId: "task-rev", title: "Audit M2 Routes", status: "IN_REVIEW", submissionId: "sub-7" }]}
          initialExecutions={[{ executionId: "exe-stale", taskId: "task-rev", status: "RUNNING", assignedNodeId: "edge-1", leaseId: "lease-1" }]}
          initialPeerMessages={[{ messageId: "pm-77", senderActorId: "edge-1", recipientActorId: "edge-2", topic: "handoff", correlationId: "corr-77", status: "UNREAD", body: "Please verify PR #42" }]}
          onClose={() => {}}
        />
      ),
      { width: 132, height: 34 },
    )
    try {
      await setup.renderOnce()

      // Switch to Dispatch view via 'd'
      setup.mockInput.pressKey("d")
      await setup.renderOnce()
      const dispatchFrame = setup.captureCharFrame()
      expect(dispatchFrame).toContain("5:Dispatch")
      expect(dispatchFrame).toContain("java-coder")
      expect(dispatchFrame).toContain("release-squad")
      expect(dispatchFrame).toContain("Audit M2 Routes")

      // Trigger dispatch-review via 'v'
      setup.mockInput.pressKey("v")
      await Bun.sleep(20)
      await setup.renderOnce()
      expect(m2Actions.some((a) => a.includes("/tasks/task-rev/dispatch-review"))).toBe(true)
      expect(setup.captureCharFrame()).toContain("exe-rev-88")

      // Navigate down to execution row (index 3) and recover via Shift+R
      setup.mockInput.pressKey("j")
      setup.mockInput.pressKey("j")
      setup.mockInput.pressKey("j")
      setup.mockInput.pressKey("r", { shift: true })
      await Bun.sleep(20)
      await setup.renderOnce()
      expect(m2Actions.some((a) => a.includes("/executions/exe-stale/recover"))).toBe(true)

      // Switch to PeerInbox view via 'i', verify message, Ack via 'c', and inline Reply via 'm' + Enter
      setup.mockInput.pressKey("i")
      await setup.renderOnce()
      const peersFrame = setup.captureCharFrame()
      expect(peersFrame).toContain("PeerInbox")
      expect(peersFrame).toContain("edge-1->edge-2")
      expect(peersFrame).toContain("handoff")
      expect(peersFrame).toContain("corr-77")

      setup.mockInput.pressKey("c")
      await Bun.sleep(20)
      await setup.renderOnce()
      expect(m2Actions.some((a) => a.includes("/peers/messages/pm-77/ack"))).toBe(true)
      expect(setup.captureCharFrame()).toContain("ACKNOWLEDGED")

      setup.mockInput.pressKey("m")
      setup.mockInput.pressKey("o")
      setup.mockInput.pressKey("k")
      setup.mockInput.pressEnter()
      await Bun.sleep(20)
      await setup.renderOnce()
      expect(m2Actions.some((a) => a.includes("/peers/messages/pm-77/reply"))).toBe(true)
      expect(setup.captureCharFrame()).toContain("pm-78")
    } finally {
      setup.renderer.destroy()
    }
  })
})
