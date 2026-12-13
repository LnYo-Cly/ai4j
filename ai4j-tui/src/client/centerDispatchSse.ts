/**
 * Pure incremental M2 SSE state patcher and targeted refresh helper.
 *
 * Handles `package.installed`, `execution.dispatched`, `review.dispatched`,
 * `dispatch.recovered`, `peer.message_received`, `peer.message.sent`,
 * `peer.message.replied`, `peer.message.acknowledged`, and any `peer.*` frame
 * so active M2 views update incrementally without full-overview polling.
 */

import type { TuiCenterExecution, TuiCenterSseFrame } from "./centerClient.js"
import type { TuiCenterM2Client } from "./centerDispatchClient.js"
import type {
  TuiAgentBlueprintRecord,
  TuiPeerMessageRecord,
  TuiSquadPackageRecord,
} from "./centerDispatchTypes.js"

export interface CenterM2LiveState {
  agentPackages: TuiAgentBlueprintRecord[]
  squadPackages: TuiSquadPackageRecord[]
  peerMessages: TuiPeerMessageRecord[]
  executions: TuiCenterExecution[]
  lastEventType?: string
  lastSeq: number
}

export interface CenterM2SsePatchResult {
  state: CenterM2LiveState
  refreshPackages: boolean
  refreshExecutions: boolean
  refreshPeerInbox: boolean
  handled: boolean
}

function asNonEmptyStr(val: unknown): string | undefined {
  return typeof val === "string" && val.trim().length > 0 ? val.trim() : undefined
}

function asStrArray(val: unknown): string[] | undefined {
  if (!Array.isArray(val)) return undefined
  return val.filter((v): v is string => typeof v === "string" && v.trim().length > 0)
}

export function applyCenterM2SseEvent(
  state: CenterM2LiveState,
  frame: TuiCenterSseFrame,
  activeTenantId?: string | null,
): CenterM2SsePatchResult {
  if (
    activeTenantId &&
    frame.tenantId &&
    frame.tenantId.toLowerCase() !== activeTenantId.toLowerCase()
  ) {
    return { state, refreshPackages: false, refreshExecutions: false, refreshPeerInbox: false, handled: false }
  }
  if (frame.eventType === "connected") {
    return { state, refreshPackages: false, refreshExecutions: false, refreshPeerInbox: false, handled: false }
  }
  if (frame.seq > 0 && frame.seq <= state.lastSeq) {
    return { state, refreshPackages: false, refreshExecutions: false, refreshPeerInbox: false, handled: false }
  }

  const nextSeq = Math.max(state.lastSeq, frame.seq || 0)
  const eventType = (frame.eventType || "").toLowerCase()
  const entityType = (frame.entityType || "").toUpperCase()
  const payload = frame.payload || {}

  if (
    eventType === "package.installed" ||
    entityType === "AGENT_BLUEPRINT" ||
    entityType === "SQUAD_PACKAGE"
  ) {
    const pkgType = (asNonEmptyStr(payload.packageType) || asNonEmptyStr(payload.kind) || entityType).toUpperCase()
    const name = asNonEmptyStr(payload.name) || asNonEmptyStr(frame.entityId)
    let agentPackages = state.agentPackages
    let squadPackages = state.squadPackages
    if (name && pkgType.includes("SQUAD")) {
      const idx = squadPackages.findIndex((p) => p.name === name)
      const existing = idx >= 0 ? squadPackages[idx] : undefined
      const rec: TuiSquadPackageRecord = {
        ...(existing || { squadPackageId: frame.entityId || name, name, version: 1, active: true }),
        squadPackageId: asNonEmptyStr(payload.squadPackageId) || existing?.squadPackageId || frame.entityId || name,
        name,
        version: typeof payload.version === "number" ? payload.version : existing?.version ?? 1,
        leaderAgentId: "leaderAgentId" in payload ? (asNonEmptyStr(payload.leaderAgentId) ?? null) : (existing?.leaderAgentId ?? null),
        memberAgentIds: "memberAgentIds" in payload ? asStrArray(payload.memberAgentIds) : existing?.memberAgentIds,
        requiredTags: "requiredTags" in payload ? asStrArray(payload.requiredTags) : existing?.requiredTags,
        active: true,
      }
      squadPackages = idx >= 0 ? squadPackages.map((p, i) => (i === idx ? rec : p)) : [rec, ...squadPackages]
    } else if (name) {
      const idx = agentPackages.findIndex((p) => p.name === name)
      const existing = idx >= 0 ? agentPackages[idx] : undefined
      const rec: TuiAgentBlueprintRecord = {
        ...(existing || { blueprintId: frame.entityId || name, name, version: 1, active: true }),
        blueprintId: asNonEmptyStr(payload.blueprintId) || existing?.blueprintId || frame.entityId || name,
        name,
        version: typeof payload.version === "number" ? payload.version : existing?.version ?? 1,
        model: "model" in payload ? (asNonEmptyStr(payload.model) ?? null) : (existing?.model ?? null),
        capabilities: "capabilities" in payload ? asStrArray(payload.capabilities) : existing?.capabilities,
        active: true,
      }
      agentPackages = idx >= 0 ? agentPackages.map((p, i) => (i === idx ? rec : p)) : [rec, ...agentPackages]
    }
    return {
      state: { ...state, agentPackages, squadPackages, lastEventType: frame.eventType, lastSeq: nextSeq },
      refreshPackages: true,
      refreshExecutions: false,
      refreshPeerInbox: false,
      handled: true,
    }
  }

  if (
    eventType === "execution.dispatched" ||
    eventType === "review.dispatched" ||
    eventType === "dispatch.recovered"
  ) {
    const execId = frame.entityId || asNonEmptyStr(payload.executionId)
    let executions = state.executions
    if (execId) {
      const isRecovered = eventType === "dispatch.recovered"
      const recoverFallback =
        payload.markedUnknown === true || asNonEmptyStr(payload.mode)?.toUpperCase() === "MARK_UNKNOWN"
          ? "UNKNOWN"
          : "READY"
      const idx = executions.findIndex((e) => e.executionId === execId)
      const existing = idx >= 0 ? executions[idx] : undefined
      const resolvedStatus = isRecovered
        ? asNonEmptyStr(payload.newStatus) || asNonEmptyStr(payload.status) || recoverFallback
        : asNonEmptyStr(payload.status) || existing?.status || "READY"
      const patched: TuiCenterExecution = {
        ...(existing || { executionId: execId, taskId: asNonEmptyStr(payload.taskId) || "", status: resolvedStatus }),
        taskId: asNonEmptyStr(payload.taskId) || existing?.taskId || "",
        status: resolvedStatus,
        workerId: isRecovered ? (asNonEmptyStr(payload.workerId) ?? null) : (asNonEmptyStr(payload.workerId) ?? existing?.workerId),
        leaseId: isRecovered ? (asNonEmptyStr(payload.leaseId) ?? null) : (asNonEmptyStr(payload.leaseId) ?? existing?.leaseId),
        assignedNodeId: isRecovered
          ? (asNonEmptyStr(payload.assignedNodeId) ?? asNonEmptyStr(payload.nodeId) ?? null)
          : (asNonEmptyStr(payload.assignedNodeId) ?? asNonEmptyStr(payload.nodeId) ?? existing?.assignedNodeId),
        targetNodeId: "targetNodeId" in payload ? (asNonEmptyStr(payload.targetNodeId) ?? null) : existing?.targetNodeId,
        requiredTags: asStrArray(payload.requiredTags) ?? existing?.requiredTags,
        targetModel: asNonEmptyStr(payload.targetModel) ?? existing?.targetModel,
        executionKind:
          asNonEmptyStr(payload.executionKind) ??
          (eventType === "review.dispatched" ? "REVIEW" : existing?.executionKind),
        agentId: asNonEmptyStr(payload.agentId) ?? asNonEmptyStr(payload.reviewerAgentId) ?? existing?.agentId,
        squadId: asNonEmptyStr(payload.squadId) ?? existing?.squadId,
        reviewSubmissionId: asNonEmptyStr(payload.reviewSubmissionId) ?? asNonEmptyStr(payload.submissionId) ?? existing?.reviewSubmissionId,
        fencingToken: typeof payload.fencingToken === "number" ? payload.fencingToken : isRecovered ? 0 : existing?.fencingToken,
        version: typeof frame.entityVersion === "number" && frame.entityVersion > 0 ? frame.entityVersion : existing?.version,
      }
      executions = idx >= 0 ? executions.map((e, i) => (i === idx ? patched : e)) : [patched, ...executions]
    }
    return {
      state: { ...state, executions, lastEventType: frame.eventType, lastSeq: nextSeq },
      refreshPackages: false,
      refreshExecutions: true,
      refreshPeerInbox: false,
      handled: true,
    }
  }

  if (eventType.startsWith("peer.") || entityType === "PEER_MESSAGE") {
    const msgId = asNonEmptyStr(payload.messageId) || asNonEmptyStr(frame.entityId)
    let peerMessages = state.peerMessages
    if (msgId) {
      const idx = peerMessages.findIndex((m) => m.messageId === msgId)
      const existing = idx >= 0 ? peerMessages[idx] : undefined
      const defaultStatus = eventType.includes("ack")
        ? "ACKNOWLEDGED"
        : eventType.includes("repl")
          ? "REPLIED"
          : "UNREAD"
      const nextMsg: TuiPeerMessageRecord = {
        ...(existing || {
          messageId: msgId,
          senderActorId: asNonEmptyStr(payload.senderActorId) || asNonEmptyStr(payload.fromNodeId) || "peer",
          recipientActorId: asNonEmptyStr(payload.recipientActorId) || asNonEmptyStr(payload.toNodeId) || "self",
          status: defaultStatus,
        }),
        senderActorId: asNonEmptyStr(payload.senderActorId) || asNonEmptyStr(payload.fromNodeId) || existing?.senderActorId || "peer",
        recipientActorId: asNonEmptyStr(payload.recipientActorId) || asNonEmptyStr(payload.toNodeId) || existing?.recipientActorId || "self",
        topic: asNonEmptyStr(payload.topic) ?? asNonEmptyStr(payload.subject) ?? existing?.topic ?? null,
        status: asNonEmptyStr(payload.status) || (eventType.includes("ack") ? "ACKNOWLEDGED" : existing?.status || defaultStatus),
        correlationId: asNonEmptyStr(payload.correlationId) ?? existing?.correlationId ?? null,
        replyToMessageId: asNonEmptyStr(payload.replyToMessageId) ?? existing?.replyToMessageId ?? null,
        body: asNonEmptyStr(payload.body) ?? existing?.body ?? null,
        acknowledgedBy: asNonEmptyStr(payload.acknowledgedBy) ?? existing?.acknowledgedBy ?? null,
        createdAtEpochMs: typeof payload.createdAtEpochMs === "number" ? payload.createdAtEpochMs : existing?.createdAtEpochMs ?? frame.timestampEpochMs,
      }
      peerMessages = idx >= 0 ? peerMessages.map((m, i) => (i === idx ? nextMsg : m)) : [nextMsg, ...peerMessages]
      const parentId = nextMsg.replyToMessageId
      if (parentId) {
        peerMessages = peerMessages.map((m) => (m.messageId === parentId ? { ...m, status: "REPLIED" } : m))
      }
    }
    return {
      state: { ...state, peerMessages, lastEventType: frame.eventType, lastSeq: nextSeq },
      refreshPackages: false,
      refreshExecutions: false,
      refreshPeerInbox: true,
      handled: true,
    }
  }

  return { state: { ...state, lastSeq: nextSeq }, refreshPackages: false, refreshExecutions: false, refreshPeerInbox: false, handled: false }
}

export async function syncCenterM2SseIncrementally(opts: {
  patch: CenterM2SsePatchResult
  activeSection: string
  m2Client: TuiCenterM2Client | null
  onPackagesRefreshed?: (agents?: TuiAgentBlueprintRecord[], squads?: TuiSquadPackageRecord[]) => void
  onPeerInboxRefreshed?: (messages: TuiPeerMessageRecord[]) => void
}): Promise<void> {
  if (!opts.m2Client || !opts.patch.handled) return
  if (opts.patch.refreshPackages && opts.activeSection === "dispatch") {
    const [agentsRes, squadsRes] = await Promise.all([
      opts.m2Client.listAgentPackages().catch(() => null),
      opts.m2Client.listSquadPackages().catch(() => null),
    ])
    if (agentsRes || squadsRes) {
      opts.onPackagesRefreshed?.(
        agentsRes ? (agentsRes.packages ?? []) : undefined,
        squadsRes ? (squadsRes.packages ?? []) : undefined,
      )
    }
  }
  if (opts.patch.refreshPeerInbox && opts.activeSection === "peers") {
    const inbox = await opts.m2Client.listPeerInbox({ limit: 50 }).catch(() => null)
    if (inbox) {
      opts.onPeerInboxRefreshed?.(inbox.items ?? [])
    }
  }
}
