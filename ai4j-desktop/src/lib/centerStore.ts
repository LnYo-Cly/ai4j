import {
  CenterApiError, isConflictErrorCode,
  type AuthCapabilityManifest, type AuthMethodsDiscoveryResponse, type CenterAuthPrincipal,
  type CenterConflictAlert, type CenterDepartmentInfo, type CenterExecutionRecord,
  type CenterFleetNodeRecord, type CenterSseEventFrame, type CenterSseStatus,
  type CenterSupervisoryAgenda, type CenterTaskRecord, type CenterWorkRecord,
  type CursorPage, type WorkBlockerTreeNode,
} from "@/api/centerTypes"
import { applyControlReceiptEvent, type CenterControlReceipt } from "@/lib/centerControlReceipts"

export {
  CENTER_ACTIVE_PROFILE_STORAGE_KEY, CENTER_PROFILES_STORAGE_KEY, detectSameOriginCenterProfile,
  loadCenterProfiles, sanitizeCenterProfileForStorage, saveCenterProfiles, upsertCenterProfile,
  type StorageLike,
} from "./centerProfiles"

export interface PaginatedSlice<T> { items: T[]; nextCursor: string | null; hasMore: boolean; loadedPages: number; totalCount?: number }

export interface CenterControlPlaneState {
  authDiscovery: AuthMethodsDiscoveryResponse | null; principal: CenterAuthPrincipal | null
  activeTenantId: string | null; departments: CenterDepartmentInfo[]
  works: PaginatedSlice<CenterWorkRecord>; tasks: PaginatedSlice<CenterTaskRecord>
  executions: PaginatedSlice<CenterExecutionRecord>; agenda: CenterSupervisoryAgenda | null
  nodes: CenterFleetNodeRecord[]; sseStatus: CenterSseStatus; lastEventSeq: number
  seenEventKeys: string[]; recentEvents: CenterSseEventFrame[]; conflicts: CenterConflictAlert[]
  controlReceipts: CenterControlReceipt[]
}

export const createEmptyPage = <T>(): PaginatedSlice<T> => ({ items: [], nextCursor: null, hasMore: false, loadedPages: 0 })

export function createInitialCenterState(activeTenantId?: string | null): CenterControlPlaneState {
  return {
    authDiscovery: null, principal: null, activeTenantId: activeTenantId || null, departments: [],
    works: createEmptyPage(), tasks: createEmptyPage(), executions: createEmptyPage(),
    agenda: null, nodes: [], sseStatus: "disconnected", lastEventSeq: 0,
    seenEventKeys: [], recentEvents: [], conflicts: [], controlReceipts: [],
  }
}

export function mergeCursorPage<T>(
  current: PaginatedSlice<T>, page: CursorPage<T>, getId: (item: T) => string, append: boolean,
): PaginatedSlice<T> {
  const incoming = Array.isArray(page.items) ? page.items : []
  const merged = append ? current.items.slice() : []
  const indexById = new Map<string, number>(merged.map((item, idx) => [getId(item), idx]))
  for (const item of incoming) {
    const id = getId(item)
    const idx = indexById.get(id)
    if (idx === undefined) {
      indexById.set(id, merged.length)
      merged.push(item)
    } else if (append) {
      merged[idx] = item
    }
  }
  return {
    items: merged, nextCursor: page.nextCursor ?? null, hasMore: Boolean(page.hasMore),
    loadedPages: append ? current.loadedPages + 1 : 1,
    totalCount: append ? (page.totalCount ?? current.totalCount) : page.totalCount,
  }
}

export function applyCenterSseEvent(state: CenterControlPlaneState, frame: CenterSseEventFrame): CenterControlPlaneState {
  if (state.activeTenantId && frame.tenantId && frame.tenantId.toLowerCase() !== state.activeTenantId.toLowerCase()) return state
  if (frame.eventType === "connected") return { ...state, sseStatus: "connected" }

  const dedupKey = frame.seq > 0 ? `seq:${frame.seq}` : `id:${frame.eventId}`
  if (state.seenEventKeys.includes(dedupKey) || (frame.seq > 0 && frame.seq <= state.lastEventSeq)) return state

  const nextSeen = [...state.seenEventKeys, dedupKey].slice(-512)
  const nextSeq = Math.max(state.lastEventSeq, frame.seq || 0)
  const nextRecent = [frame, ...state.recentEvents].slice(0, 100)
  const now = frame.timestampEpochMs ?? Date.now()
  const payload = frame.payload || {}
  const str = (...keys: string[]) => keys.map((k) => asString(payload[k])).find(Boolean)
  const strList = (k: string) => asStringList(payload[k])

  let { works, tasks, executions, nodes, conflicts } = state
  const entityType = (frame.entityType || "").toUpperCase()
  const eventType = (frame.eventType || "").toLowerCase()

  if (entityType === "TASK" || eventType.startsWith("task.")) {
    const targetId = frame.entityId || str("taskId")
    if (targetId) {
      tasks = patchItemInSlice(tasks, targetId, (t) => t.taskId, (existing) => ({
        ...(existing || { taskId: targetId, title: str("title") || targetId, status: "PLANNED" }),
        status: str("status", "targetStatus") || existing?.status || "PLANNED",
        title: str("title") || existing?.title || targetId,
        workId: str("workId") ?? existing?.workId,
        blockedReason: payload.blockedReason !== undefined ? (str("blockedReason") ?? null) : existing?.blockedReason,
        submissionId: str("submissionId") ?? existing?.submissionId,
        version: frame.entityVersion ?? existing?.version,
        updatedAtEpochMs: now,
      }))
    }
  } else if (entityType === "WORK" || eventType.startsWith("work.")) {
    const targetId = frame.entityId || str("workId")
    if (targetId) {
      works = patchItemInSlice(works, targetId, (w) => w.workId, (existing) => ({
        ...(existing || { workId: targetId, title: str("title") || targetId, status: "ACTIVE" }),
        status: str("status") || existing?.status || "ACTIVE",
        title: str("title") || existing?.title || targetId,
        version: frame.entityVersion ?? existing?.version,
        updatedAtEpochMs: now,
      }))
    }
  } else if (
    entityType === "EXECUTION" || eventType.startsWith("execution.") ||
    eventType === "review.dispatched" || eventType === "dispatch.recovered" || eventType.startsWith("steer.")
  ) {
    const isSteer = eventType.startsWith("steer.")
    const isDispatched = eventType === "execution.dispatched" || eventType === "review.dispatched"
    const isRecovered = eventType === "dispatch.recovered"
    const targetId = isSteer ? str("executionId") || frame.entityId : frame.entityId || str("executionId")
    if (targetId) {
      const nextVersion =
        typeof frame.entityVersion === "number" && frame.entityVersion > 0
          ? frame.entityVersion
          : eventType === "steer.injected" && typeof payload.expectedVersion === "number"
            ? payload.expectedVersion + 1
            : undefined
      const rec = (val: string | undefined, prev: string | null | undefined) => (isRecovered ? (val ?? null) : (val ?? prev))
      executions = patchItemInSlice(executions, targetId, (e) => e.executionId, (existing) => {
        const recoverFallback = payload.markedUnknown === true || str("mode")?.toUpperCase() === "MARK_UNKNOWN" ? "UNKNOWN" : "READY"
        const resolvedStatus = isRecovered
          ? str("newStatus", "status") || recoverFallback
          : str("status") || existing?.status || (isDispatched ? "READY" : "RUNNING")
        return {
          ...(existing || { executionId: targetId, taskId: str("taskId") || "", status: resolvedStatus }),
          taskId: str("taskId") || existing?.taskId || "",
          status: resolvedStatus,
          workerId: rec(str("workerId"), existing?.workerId),
          leaseId: rec(str("leaseId"), existing?.leaseId),
          assignedNodeId: rec(str("assignedNodeId", "nodeId"), existing?.assignedNodeId),
          targetNodeId: "targetNodeId" in payload ? (str("targetNodeId") ?? null) : existing?.targetNodeId,
          requiredTags: strList("requiredTags") ?? existing?.requiredTags,
          targetModel: str("targetModel") ?? existing?.targetModel,
          executionKind: str("executionKind") ?? (eventType === "review.dispatched" ? "REVIEW" : existing?.executionKind),
          agentId: str("agentId", "reviewerAgentId") ?? existing?.agentId,
          squadId: str("squadId") ?? existing?.squadId,
          reviewSubmissionId: str("reviewSubmissionId", "submissionId") ?? existing?.reviewSubmissionId,
          reviewSubmissionDigest: str("reviewSubmissionDigest", "submissionDigest") ?? existing?.reviewSubmissionDigest,
          excludedActors: strList("excludedActors") ?? existing?.excludedActors,
          excludedNodeIds: strList("excludedNodeIds") ?? existing?.excludedNodeIds,
          error: isRecovered ? (resolvedStatus === "UNKNOWN" ? (str("reason") ?? existing?.error ?? null) : null) : existing?.error,
          fencingToken: typeof payload.fencingToken === "number" ? payload.fencingToken : isRecovered ? 0 : existing?.fencingToken,
          version: nextVersion ?? (eventType === "steer.injected" && typeof existing?.version === "number" ? existing.version + 1 : existing?.version),
          updatedAtEpochMs: now,
        }
      })
    }
  } else if (entityType === "FLEET_NODE" || eventType.startsWith("fleet.node_")) {
    const nodeId = frame.entityId || str("nodeId")
    if (nodeId) {
      const idx = nodes.findIndex((n) => n.nodeId === nodeId)
      const nextStatus = str("status") || (idx >= 0 ? nodes[idx].status : "ACTIVE")
      const nextNode: CenterFleetNodeRecord = idx >= 0
        ? { ...nodes[idx], status: nextStatus, lastSyncSeq: nextSeq }
        : { nodeId, displayName: nodeId, status: nextStatus, lastSyncSeq: nextSeq, tags: [] }
      nodes = idx >= 0 ? nodes.map((n, i) => (i === idx ? nextNode : n)) : [nextNode, ...nodes]
    }
  }

  const payloadErrorCode = str("errorCode")
  if (isConflictErrorCode(payloadErrorCode)) {
    conflicts = appendConflictAlert(conflicts, {
      id: `sse-${frame.eventId || nextSeq}`, code: payloadErrorCode!,
      severity: payloadErrorCode === "STALE_READ_SET" ? "warning" : "error",
      message: str("message") || `${payloadErrorCode} on ${frame.entityId || frame.eventType}`,
      entityId: frame.entityId ?? null, occurredAtEpochMs: now,
    })
  }

  const controlReceipts = applyControlReceiptEvent(state.controlReceipts ?? [], frame)
  return { ...state, works, tasks, executions, nodes, lastEventSeq: nextSeq, seenEventKeys: nextSeen, recentEvents: nextRecent, conflicts, controlReceipts }
}

export function recordCenterConflict(state: CenterControlPlaneState, err: unknown, entityId?: string | null): CenterControlPlaneState {
  const now = Date.now()
  const alert: CenterConflictAlert =
    err instanceof CenterApiError
      ? {
          id: `err-${err.errorCode}-${now}-${Math.random().toString(36).slice(2, 6)}`, code: err.errorCode,
          severity: err.errorCode === "STALE_READ_SET" || err.errorCode === "PROTOCOL_VERSION_UNSUPPORTED" ? "warning" : "error",
          status: err.status, message: err.message, entityId: entityId ?? null,
          upgradeGuidance: err.upgradeGuidance ?? null, clientProtocolVersion: err.clientProtocolVersion,
          minEdgeProtocolVersion: err.minEdgeProtocolVersion, occurredAtEpochMs: now,
        }
      : {
          id: `err-generic-${now}`, code: "CONTROL_PLANE_ERROR", severity: "error",
          message: err instanceof Error ? err.message : String(err), entityId: entityId ?? null, occurredAtEpochMs: now,
        }
  return { ...state, conflicts: appendConflictAlert(state.conflicts, alert) }
}

export const dismissCenterConflict = (state: CenterControlPlaneState, alertId: string): CenterControlPlaneState => ({
  ...state, conflicts: state.conflicts.filter((c) => c.id !== alertId),
})

const makeWorkNode = (
  workId: string, title: string, status: string, scopeKey: string | null | undefined, work: CenterWorkRecord | null,
): WorkBlockerTreeNode => ({
  workId, title, status, scopeKey: scopeKey ?? undefined, work,
  totalTasks: 0, blockedCount: 0, activeCount: 0, inReviewCount: 0, doneCount: 0, circuitBrokenCount: 0, tasks: [],
})

function groupByKey<T>(items: T[], getKey: (item: T) => string | null | undefined): Map<string, T[]> {
  const map = new Map<string, T[]>()
  for (const item of items) {
    const key = getKey(item)
    if (!key) continue
    const list = map.get(key)
    if (list) list.push(item)
    else map.set(key, [item])
  }
  return map
}

export function buildWorkBlockerTree(
  works: CenterWorkRecord[], tasks: CenterTaskRecord[],
  executions: CenterExecutionRecord[], agenda: CenterSupervisoryAgenda | null,
): WorkBlockerTreeNode[] {
  const execByTask = groupByKey(executions, (ex) => ex.taskId)
  const agendaByTask = groupByKey(agenda?.awaitingRuling ?? [], (item) => item.taskId)
  const workMap = new Map<string, WorkBlockerTreeNode>(
    works.map((w) => [w.workId, makeWorkNode(w.workId, w.title || w.workId, w.status || "ACTIVE", w.scopeKey, w)]),
  )

  for (const task of tasks) {
    const wId = task.workId || "__unassigned__"
    let node = workMap.get(wId)
    if (!node) {
      node = makeWorkNode(wId, wId === "__unassigned__" ? "Standalone Tasks" : wId, "ACTIVE", task.scopeKey, null)
      workMap.set(wId, node)
    }
    const pendingRulings = agendaByTask.get(task.taskId) ?? []
    const circuitBroken = Boolean(task.budgetUsage?.circuitBroken)
    const isBlocked = task.status === "BLOCKED" || circuitBroken || Boolean(task.blockedReason) || pendingRulings.some((a) => a.kind === "ESCALATION")
    const blockerReason = task.blockedReason || task.budgetUsage?.trippedReason || pendingRulings[0]?.question || pendingRulings[0]?.reason || null

    node.tasks.push({ task, isBlocked, blockerReason, circuitBroken, activeExecutions: execByTask.get(task.taskId) ?? [], pendingRulings })
    node.totalTasks += 1
    if (isBlocked) node.blockedCount += 1
    if (task.status === "ACTIVE") node.activeCount += 1
    if (task.status === "IN_REVIEW") node.inReviewCount += 1
    if (task.status === "DONE") node.doneCount += 1
    if (circuitBroken) node.circuitBrokenCount += 1
  }

  return Array.from(workMap.values()).sort(
    (a, b) => b.blockedCount - a.blockedCount || b.inReviewCount - a.inReviewCount || b.totalTasks - a.totalTasks,
  )
}

export function selectDefaultAuthMethod(methods: AuthCapabilityManifest[], preferredProviderId?: string): AuthCapabilityManifest | null {
  if (!methods.length) return null
  if (preferredProviderId) {
    const matched = methods.find((m) => m.providerId.toLowerCase() === preferredProviderId.toLowerCase())
    if (matched) return matched
  }
  return methods.find((m) => m.loginSupported) ?? methods[0]
}

function patchItemInSlice<T>(
  slice: PaginatedSlice<T>, id: string, getId: (item: T) => string, updater: (existing: T | undefined) => T,
): PaginatedSlice<T> {
  const idx = slice.items.findIndex((item) => getId(item) === id)
  if (idx < 0) return { ...slice, items: [updater(undefined), ...slice.items] }
  const nextItems = slice.items.slice()
  nextItems[idx] = updater(nextItems[idx])
  return { ...slice, items: nextItems }
}

const appendConflictAlert = (list: CenterConflictAlert[], incoming: CenterConflictAlert): CenterConflictAlert[] =>
  [incoming, ...list.filter((c) => !(c.code === incoming.code && c.message === incoming.message))].slice(0, 12)
const asString = (value: unknown): string | undefined => (typeof value === "string" && value.trim() ? value : undefined)
const asStringList = (value: unknown): string[] | undefined =>
  Array.isArray(value) ? value.filter((item): item is string => typeof item === "string" && item.trim().length > 0) : undefined
