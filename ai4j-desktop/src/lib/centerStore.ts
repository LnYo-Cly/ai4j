/**
 * Pure state engine, cursor pagination deduplication/merge, SSE incremental patching,
 * Work-to-Task blocker tree aggregation, and conflict alert queue for the AI4J Harness
 * Center Control Plane.
 *
 * Pure domain module: MUST NOT import `@/components/*` or `@/App`.
 */

import {
  type AuthCapabilityManifest,
  type AuthMethodsDiscoveryResponse,
  CenterApiError,
  type CenterAuthPrincipal,
  type CenterConflictAlert,
  type CenterDepartmentInfo,
  type CenterExecutionRecord,
  type CenterFleetNodeRecord,
  type CenterSseEventFrame,
  type CenterSseStatus,
  type CenterSupervisoryAgenda,
  type CenterTaskRecord,
  type CenterWorkRecord,
  type CursorPage,
  type WorkBlockerTaskNode,
  type WorkBlockerTreeNode,
  isConflictErrorCode,
} from "@/api/centerTypes"

export {
  CENTER_ACTIVE_PROFILE_STORAGE_KEY,
  CENTER_PROFILES_STORAGE_KEY,
  detectSameOriginCenterProfile,
  loadCenterProfiles,
  sanitizeCenterProfileForStorage,
  saveCenterProfiles,
  type StorageLike,
  upsertCenterProfile,
} from "./centerProfiles"

export interface PaginatedSlice<T> {
  items: T[]
  nextCursor: string | null
  hasMore: boolean
  loadedPages: number
  totalCount?: number
}

export interface CenterControlPlaneState {
  authDiscovery: AuthMethodsDiscoveryResponse | null
  principal: CenterAuthPrincipal | null
  activeTenantId: string | null
  departments: CenterDepartmentInfo[]
  works: PaginatedSlice<CenterWorkRecord>
  tasks: PaginatedSlice<CenterTaskRecord>
  executions: PaginatedSlice<CenterExecutionRecord>
  agenda: CenterSupervisoryAgenda | null
  nodes: CenterFleetNodeRecord[]
  sseStatus: CenterSseStatus
  lastEventSeq: number
  seenEventKeys: string[]
  recentEvents: CenterSseEventFrame[]
  conflicts: CenterConflictAlert[]
}

export function createEmptyPage<T>(): PaginatedSlice<T> {
  return { items: [], nextCursor: null, hasMore: false, loadedPages: 0 }
}

export function createInitialCenterState(activeTenantId?: string | null): CenterControlPlaneState {
  return {
    authDiscovery: null,
    principal: null,
    activeTenantId: activeTenantId || null,
    departments: [],
    works: createEmptyPage<CenterWorkRecord>(),
    tasks: createEmptyPage<CenterTaskRecord>(),
    executions: createEmptyPage<CenterExecutionRecord>(),
    agenda: null,
    nodes: [],
    sseStatus: "disconnected",
    lastEventSeq: 0,
    seenEventKeys: [],
    recentEvents: [],
    conflicts: [],
  }
}

/**
 * Merges a server-side `CursorPage<T>` into an existing `PaginatedSlice<T>` in O(N + M)
 * with exact ID deduplication. When `append === false`, replaces the slice cleanly.
 */
export function mergeCursorPage<T>(
  current: PaginatedSlice<T>,
  page: CursorPage<T>,
  getId: (item: T) => string,
  append: boolean,
): PaginatedSlice<T> {
  const incoming = Array.isArray(page.items) ? page.items : []
  if (!append) {
    const seen = new Set<string>()
    const deduped: T[] = []
    for (const item of incoming) {
      const id = getId(item)
      if (!seen.has(id)) {
        seen.add(id)
        deduped.push(item)
      }
    }
    return {
      items: deduped,
      nextCursor: page.nextCursor ?? null,
      hasMore: Boolean(page.hasMore),
      loadedPages: 1,
      totalCount: page.totalCount,
    }
  }

  const indexById = new Map<string, number>()
  const merged = current.items.slice()
  for (let i = 0; i < merged.length; i++) {
    indexById.set(getId(merged[i]), i)
  }
  for (const item of incoming) {
    const id = getId(item)
    const existingIdx = indexById.get(id)
    if (existingIdx !== undefined) {
      merged[existingIdx] = item
    } else {
      indexById.set(id, merged.length)
      merged.push(item)
    }
  }
  return {
    items: merged,
    nextCursor: page.nextCursor ?? null,
    hasMore: Boolean(page.hasMore),
    loadedPages: current.loadedPages + 1,
    totalCount: page.totalCount ?? current.totalCount,
  }
}

/**
 * Applies a single tenant-isolated SSE incremental event frame onto `CenterControlPlaneState`:
 * - Enforces tenant isolation (drops foreign tenant frames).
 * - Deduplicates reconnect replays by monotonic `seq` / `eventId`.
 * - Incrementally patches works, tasks, executions, nodes, and surfaces conflict alerts.
 */
export function applyCenterSseEvent(
  state: CenterControlPlaneState,
  frame: CenterSseEventFrame,
): CenterControlPlaneState {
  if (
    state.activeTenantId &&
    frame.tenantId &&
    frame.tenantId.toLowerCase() !== state.activeTenantId.toLowerCase()
  ) {
    return state
  }

  if (frame.eventType === "connected") {
    return { ...state, sseStatus: "connected" }
  }

  const dedupKey = frame.seq > 0 ? `seq:${frame.seq}` : `id:${frame.eventId}`
  if (state.seenEventKeys.includes(dedupKey)) return state
  if (frame.seq > 0 && frame.seq <= state.lastEventSeq) return state

  const nextSeen = [...state.seenEventKeys, dedupKey].slice(-512)
  const nextSeq = Math.max(state.lastEventSeq, frame.seq || 0)
  const nextRecent = [frame, ...state.recentEvents].slice(0, 100)

  let works = state.works
  let tasks = state.tasks
  let executions = state.executions
  let nodes = state.nodes
  let conflicts = state.conflicts

  const entityType = (frame.entityType || "").toUpperCase()
  const eventType = (frame.eventType || "").toLowerCase()
  const payload = frame.payload || {}

  if (entityType === "TASK" || eventType.startsWith("task.")) {
    const targetId = frame.entityId || asString(payload.taskId)
    if (targetId) {
      tasks = patchItemInSlice(tasks, targetId, (t) => t.taskId, (existing) => ({
        ...(existing || { taskId: targetId, title: asString(payload.title) || targetId, status: "PLANNED" }),
        status: asString(payload.status) || asString(payload.targetStatus) || existing?.status || "PLANNED",
        title: asString(payload.title) || existing?.title || targetId,
        workId: asString(payload.workId) ?? existing?.workId,
        blockedReason:
          payload.blockedReason !== undefined
            ? (asString(payload.blockedReason) ?? null)
            : existing?.blockedReason,
        submissionId: asString(payload.submissionId) ?? existing?.submissionId,
        version: frame.entityVersion ?? existing?.version,
        updatedAtEpochMs: frame.timestampEpochMs ?? Date.now(),
      }))
    }
  } else if (entityType === "WORK" || eventType.startsWith("work.")) {
    const targetId = frame.entityId || asString(payload.workId)
    if (targetId) {
      works = patchItemInSlice(works, targetId, (w) => w.workId, (existing) => ({
        ...(existing || { workId: targetId, title: asString(payload.title) || targetId, status: "ACTIVE" }),
        status: asString(payload.status) || existing?.status || "ACTIVE",
        title: asString(payload.title) || existing?.title || targetId,
        version: frame.entityVersion ?? existing?.version,
        updatedAtEpochMs: frame.timestampEpochMs ?? Date.now(),
      }))
    }
  } else if (
    entityType === "EXECUTION" ||
    eventType.startsWith("execution.") ||
    eventType === "review.dispatched" ||
    eventType === "dispatch.recovered" ||
    eventType.startsWith("steer.")
  ) {
    const isSteerEvent = eventType.startsWith("steer.")
    const isDispatchedEvent = eventType === "execution.dispatched" || eventType === "review.dispatched"
    const isRecoveredEvent = eventType === "dispatch.recovered"
    const targetId = isSteerEvent
      ? asString(payload.executionId) || frame.entityId
      : frame.entityId || asString(payload.executionId)
    if (targetId) {
      const nextVersion =
        typeof frame.entityVersion === "number" && frame.entityVersion > 0
          ? frame.entityVersion
          : eventType === "steer.injected" && typeof payload.expectedVersion === "number"
            ? payload.expectedVersion + 1
            : undefined
      executions = patchItemInSlice(executions, targetId, (e) => e.executionId, (existing) => {
        const recoverFallback =
          payload.markedUnknown === true ||
          asString(payload.mode)?.toUpperCase() === "MARK_UNKNOWN"
            ? "UNKNOWN"
            : "READY"
        const resolvedStatus = isRecoveredEvent
          ? asString(payload.newStatus) || asString(payload.status) || recoverFallback
          : isDispatchedEvent
            ? asString(payload.status) || existing?.status || "READY"
            : asString(payload.status) || existing?.status || "RUNNING"
        return {
          ...(existing || {
            executionId: targetId,
            taskId: asString(payload.taskId) || "",
            status: resolvedStatus,
          }),
          taskId: asString(payload.taskId) || existing?.taskId || "",
          status: resolvedStatus,
          workerId: isRecoveredEvent
            ? (asString(payload.workerId) ?? null)
            : (asString(payload.workerId) ?? existing?.workerId),
          leaseId: isRecoveredEvent
            ? (asString(payload.leaseId) ?? null)
            : (asString(payload.leaseId) ?? existing?.leaseId),
          assignedNodeId: isRecoveredEvent
            ? (asString(payload.assignedNodeId) ?? asString(payload.nodeId) ?? null)
            : (asString(payload.assignedNodeId) ?? asString(payload.nodeId) ?? existing?.assignedNodeId),
          targetNodeId:
            "targetNodeId" in payload
              ? (asString(payload.targetNodeId) ?? null)
              : existing?.targetNodeId,
          requiredTags: asStringList(payload.requiredTags) ?? existing?.requiredTags,
          targetModel: asString(payload.targetModel) ?? existing?.targetModel,
          executionKind:
            asString(payload.executionKind) ??
            (eventType === "review.dispatched" ? "REVIEW" : existing?.executionKind),
          agentId: asString(payload.agentId) ?? asString(payload.reviewerAgentId) ?? existing?.agentId,
          squadId: asString(payload.squadId) ?? existing?.squadId,
          reviewSubmissionId:
            asString(payload.reviewSubmissionId) ??
            asString(payload.submissionId) ??
            existing?.reviewSubmissionId,
          reviewSubmissionDigest:
            asString(payload.reviewSubmissionDigest) ??
            asString(payload.submissionDigest) ??
            existing?.reviewSubmissionDigest,
          excludedActors: asStringList(payload.excludedActors) ?? existing?.excludedActors,
          excludedNodeIds: asStringList(payload.excludedNodeIds) ?? existing?.excludedNodeIds,
          error:
            isRecoveredEvent && resolvedStatus === "UNKNOWN"
              ? (asString(payload.reason) ?? existing?.error ?? null)
              : isRecoveredEvent
                ? null
                : existing?.error,
          fencingToken:
            typeof payload.fencingToken === "number"
              ? payload.fencingToken
              : isRecoveredEvent
                ? 0
                : existing?.fencingToken,
          version:
            nextVersion ??
            (eventType === "steer.injected" && typeof existing?.version === "number"
              ? existing.version + 1
              : existing?.version),
          updatedAtEpochMs: frame.timestampEpochMs ?? Date.now(),
        }
      })
    }
  } else if (entityType === "FLEET_NODE" || eventType.startsWith("fleet.node_")) {
    const nodeId = frame.entityId || asString(payload.nodeId)
    if (nodeId) {
      const idx = nodes.findIndex((n) => n.nodeId === nodeId)
      const nextStatus = asString(payload.status) || (idx >= 0 ? nodes[idx].status : "ACTIVE")
      const nextNode: CenterFleetNodeRecord =
        idx >= 0
          ? { ...nodes[idx], status: nextStatus, lastSyncSeq: nextSeq }
          : { nodeId, displayName: nodeId, status: nextStatus, lastSyncSeq: nextSeq, tags: [] }
      nodes = idx >= 0 ? nodes.map((n, i) => (i === idx ? nextNode : n)) : [nextNode, ...nodes]
    }
  }

  const payloadErrorCode = asString(payload.errorCode)
  if (isConflictErrorCode(payloadErrorCode)) {
    conflicts = appendConflictAlert(conflicts, {
      id: `sse-${frame.eventId || nextSeq}`,
      code: payloadErrorCode!,
      severity: payloadErrorCode === "STALE_READ_SET" ? "warning" : "error",
      message: asString(payload.message) || `${payloadErrorCode} on ${frame.entityId || frame.eventType}`,
      entityId: frame.entityId ?? null,
      occurredAtEpochMs: frame.timestampEpochMs ?? Date.now(),
    })
  }

  return {
    ...state,
    works,
    tasks,
    executions,
    nodes,
    lastEventSeq: nextSeq,
    seenEventKeys: nextSeen,
    recentEvents: nextRecent,
    conflicts,
  }
}

export function recordCenterConflict(
  state: CenterControlPlaneState,
  err: unknown,
  entityId?: string | null,
): CenterControlPlaneState {
  const now = Date.now()
  if (err instanceof CenterApiError) {
    const alert: CenterConflictAlert = {
      id: `err-${err.errorCode}-${now}-${Math.random().toString(36).slice(2, 6)}`,
      code: err.errorCode,
      severity:
        err.errorCode === "STALE_READ_SET" || err.errorCode === "PROTOCOL_VERSION_UNSUPPORTED"
          ? "warning"
          : "error",
      status: err.status,
      message: err.message,
      entityId: entityId ?? null,
      upgradeGuidance: err.upgradeGuidance ?? null,
      clientProtocolVersion: err.clientProtocolVersion,
      minEdgeProtocolVersion: err.minEdgeProtocolVersion,
      occurredAtEpochMs: now,
    }
    return { ...state, conflicts: appendConflictAlert(state.conflicts, alert) }
  }
  const msg = err instanceof Error ? err.message : String(err)
  return {
    ...state,
    conflicts: appendConflictAlert(state.conflicts, {
      id: `err-generic-${now}`,
      code: "CONTROL_PLANE_ERROR",
      severity: "error",
      message: msg,
      entityId: entityId ?? null,
      occurredAtEpochMs: now,
    }),
  }
}

export function dismissCenterConflict(
  state: CenterControlPlaneState,
  alertId: string,
): CenterControlPlaneState {
  return { ...state, conflicts: state.conflicts.filter((c) => c.id !== alertId) }
}

/**
 * Aggregates Works -> Tasks -> Active Executions & Blockers/Escalations into a navigable tree.
 */
export function buildWorkBlockerTree(
  works: CenterWorkRecord[],
  tasks: CenterTaskRecord[],
  executions: CenterExecutionRecord[],
  agenda: CenterSupervisoryAgenda | null,
): WorkBlockerTreeNode[] {
  const execByTask = new Map<string, CenterExecutionRecord[]>()
  for (const ex of executions) {
    const list = execByTask.get(ex.taskId) ?? []
    list.push(ex)
    execByTask.set(ex.taskId, list)
  }

  const agendaByTask = new Map<string, CenterSupervisoryAgenda["awaitingRuling"]>()
  for (const item of agenda?.awaitingRuling ?? []) {
    if (!item.taskId) continue
    const list = agendaByTask.get(item.taskId) ?? []
    list.push(item)
    agendaByTask.set(item.taskId, list)
  }

  const workMap = new Map<string, WorkBlockerTreeNode>()
  for (const w of works) {
    workMap.set(w.workId, {
      workId: w.workId,
      title: w.title || w.workId,
      status: w.status || "ACTIVE",
      scopeKey: w.scopeKey,
      work: w,
      totalTasks: 0,
      blockedCount: 0,
      activeCount: 0,
      inReviewCount: 0,
      doneCount: 0,
      circuitBrokenCount: 0,
      tasks: [],
    })
  }

  for (const task of tasks) {
    const wId = task.workId || "__unassigned__"
    let node = workMap.get(wId)
    if (!node) {
      node = {
        workId: wId,
        title: wId === "__unassigned__" ? "Standalone Tasks" : wId,
        status: "ACTIVE",
        scopeKey: task.scopeKey,
        work: null,
        totalTasks: 0,
        blockedCount: 0,
        activeCount: 0,
        inReviewCount: 0,
        doneCount: 0,
        circuitBrokenCount: 0,
        tasks: [],
      }
      workMap.set(wId, node)
    }

    const pendingRulings = agendaByTask.get(task.taskId) ?? []
    const circuitBroken = Boolean(task.budgetUsage?.circuitBroken)
    const isBlocked =
      task.status === "BLOCKED" ||
      circuitBroken ||
      Boolean(task.blockedReason) ||
      pendingRulings.some((a) => a.kind === "ESCALATION")
    const blockerReason =
      task.blockedReason ||
      task.budgetUsage?.trippedReason ||
      pendingRulings[0]?.question ||
      pendingRulings[0]?.reason ||
      null

    const taskNode: WorkBlockerTaskNode = {
      task,
      isBlocked,
      blockerReason,
      circuitBroken,
      activeExecutions: execByTask.get(task.taskId) ?? [],
      pendingRulings,
    }
    node.tasks.push(taskNode)
    node.totalTasks += 1
    if (isBlocked) node.blockedCount += 1
    if (task.status === "ACTIVE") node.activeCount += 1
    if (task.status === "IN_REVIEW") node.inReviewCount += 1
    if (task.status === "DONE") node.doneCount += 1
    if (circuitBroken) node.circuitBrokenCount += 1
  }

  return Array.from(workMap.values()).sort((a, b) => {
    if (b.blockedCount !== a.blockedCount) return b.blockedCount - a.blockedCount
    if (b.inReviewCount !== a.inReviewCount) return b.inReviewCount - a.inReviewCount
    return b.totalTasks - a.totalTasks
  })
}

export function selectDefaultAuthMethod(
  methods: AuthCapabilityManifest[],
  preferredProviderId?: string,
): AuthCapabilityManifest | null {
  if (!methods.length) return null
  if (preferredProviderId) {
    const matched = methods.find(
      (m) => m.providerId.toLowerCase() === preferredProviderId.toLowerCase(),
    )
    if (matched) return matched
  }
  return methods.find((m) => m.loginSupported) ?? methods[0]
}

function patchItemInSlice<T>(
  slice: PaginatedSlice<T>,
  id: string,
  getId: (item: T) => string,
  updater: (existing: T | undefined) => T,
): PaginatedSlice<T> {
  const idx = slice.items.findIndex((item) => getId(item) === id)
  if (idx >= 0) {
    const nextItems = slice.items.slice()
    nextItems[idx] = updater(nextItems[idx])
    return { ...slice, items: nextItems }
  }
  return { ...slice, items: [updater(undefined), ...slice.items] }
}

function appendConflictAlert(
  list: CenterConflictAlert[],
  incoming: CenterConflictAlert,
): CenterConflictAlert[] {
  const deduped = list.filter(
    (item) => !(item.code === incoming.code && item.message === incoming.message),
  )
  return [incoming, ...deduped].slice(0, 12)
}

function asString(value: unknown): string | undefined {
  return typeof value === "string" && value.trim() ? value : undefined
}

function asStringList(value: unknown): string[] | undefined {
  if (!Array.isArray(value)) return undefined
  return value.filter((item): item is string => typeof item === "string" && item.trim().length > 0)
}
