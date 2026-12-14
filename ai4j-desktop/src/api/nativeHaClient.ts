import { buildQuery, HttpStatusError, type HttpTransport, type QueryParams } from "./http"
import type {
  AttentionSummary,
  AuditManifest,
  AuditVerificationResult,
  CapabilityAvailability,
  ContinuationPacketRecord,
  DelegatedExecutionTokenRecord,
  DeliveryCertificateRecord,
  DocConflictResolutionResult,
  DocMaterializeResult,
  DocSyncConflictRecord,
  DocSyncPlan,
  DocSyncResult,
  DocSyncStatusResponse,
  DossierSlotRecord,
  DossierSourcePage,
  DutyGuardrailPolicy,
  DutyStatusSnapshot,
  EvidenceViewModel,
  ExplainEntityResponse,
  FleetViewModel,
  HarnessRelation,
  NativeHaOverview,
  NativeRuntimeInstanceRecord,
  NeedsYouItem,
  PublicLedgerExportResult,
  PublicLedgerImportResult,
  StorageStatusSnapshot,
  TaskViewModel,
  WorkerViewModel,
  WorkViewModel,
  WorktreeMaterializationSpec,
} from "./nativeHaTypes"

export type * from "./nativeHaTypes"

function isMissingRouteError(err: unknown): boolean {
  return err instanceof HttpStatusError && (err.status === 404 || err.status === 405 || err.status === 501)
}

export interface NativeHaClient {
  // Existing live routes on main
  getDutyStatus(): Promise<DutyStatusSnapshot | null>
  pauseAllDuty(reason?: string): Promise<{ ok: boolean; globalPaused: boolean; status?: DutyStatusSnapshot }>
  resumeAllDuty(reason?: string): Promise<{ ok: boolean; globalPaused: boolean; status?: DutyStatusSnapshot }>
  updateDutyPolicy(patch: Partial<DutyGuardrailPolicy>): Promise<{ ok: boolean; policy?: DutyGuardrailPolicy; status?: DutyStatusSnapshot }>
  resetDutyCircuit(scheduleId: string, reason?: string): Promise<{ ok: boolean; scheduleId: string; circuitStatus?: string; status?: DutyStatusSnapshot }>
  getStorageStatus(): Promise<StorageStatusSnapshot | null>
  listDelegations(opts?: { runtimeSessionId?: string; includeAll?: boolean }): Promise<DelegatedExecutionTokenRecord[]>
  issueDelegation(input: {
    runtimeSessionId: string
    allowedActions: string[]
    ttlMillis?: number
    expiresAtEpochMs?: number
    taskId?: string
    executionId?: string
    rationale?: string
  }): Promise<{ ok: boolean; tokenId: string; delegation?: DelegatedExecutionTokenRecord }>
  revokeDelegation(tokenId: string, reason?: string): Promise<{ ok: boolean; revoked: boolean; tokenId: string; delegation?: DelegatedExecutionTokenRecord }>
  steerExecution(executionId: string, instructions: string, expectedVersion?: number): Promise<{ steer: unknown }>
  dispatchWorker(input: {
    taskId?: string
    title?: string
    verticalKind?: string
    agentId?: string
    instructions: string
    runtimeInstanceId?: string
    worktree?: boolean
    branch?: string
    async?: boolean
    maxSteps?: number
    verifyCommand?: string
    autoSubmit?: boolean
    autoReview?: boolean
    primarySessionId?: string
  }): Promise<Record<string, unknown>>
  reckonDecision(input: { decisionId: string; satisfied: boolean; summary?: string; autoRevokeRules?: boolean }): Promise<{ result?: unknown; decision?: unknown }>
  getOverview(actorId?: string): Promise<NativeHaOverview | null>
  listRelations(scope?: string): Promise<HarnessRelation[]>

  // Projections, Attention, Dossier, Capabilities, Explain
  getProjectedTasks(scope?: string): Promise<TaskViewModel[]>
  getProjectedWorks(scope?: string): Promise<WorkViewModel[]>
  getProjectedWorkers(scope?: string): Promise<WorkerViewModel[]>
  getProjectedFleet(scope?: string): Promise<FleetViewModel | null>
  getProjectedEvidence(opts?: { scope?: string; taskId?: string }): Promise<EvidenceViewModel[]>
  getAttention(scope?: string): Promise<{ summary: AttentionSummary | null; needsYou: NeedsYouItem[] }>
  getDossier(opts?: { scope?: string; cursor?: string; limit?: number }): Promise<{
    slots: DossierSlotRecord[]
    sources: unknown[]
    sourcesPage?: DossierSourcePage | null
    sinceWatermark?: number
    nextWatermark?: number
    totalMatching?: number
    hasMore?: boolean
    nextCursor?: string | null
  }>
  upsertDossierSlot(input: {
    slotId?: string
    scopeKey?: string
    title: string
    summary: string
    citations?: string[]
    sourceEntityRefs?: string[]
  }): Promise<{ slot: DossierSlotRecord | null }>
  getTaskCapabilities(taskId: string): Promise<CapabilityAvailability[]>
  explainRef(ref: string): Promise<ExplainEntityResponse>

  // Peer Continuation Handoff
  listPeerPackets(opts?: { executionId?: string; scope?: string }): Promise<ContinuationPacketRecord[]>
  checkpointPeer(input: {
    executionId: string
    expectedStewardshipEpoch?: number
    branchName?: string
    baseCommitSha?: string
    wipCommitSha?: string
    bundlePath?: string
    summary?: string
    receiptRefs?: string[]
  }): Promise<{ packet: ContinuationPacketRecord }>
  handoffPeer(input: {
    executionId: string
    expectedStewardshipEpoch?: number
    toNodeId?: string
    branchName?: string
    baseCommitSha?: string
    wipCommitSha?: string
    bundlePath?: string
    materializeWorktree?: WorktreeMaterializationSpec
    summary?: string
    reason?: string
  }): Promise<{ packet: ContinuationPacketRecord }>
  acceptPeerHandoff(input: {
    packetId: string
    expectedStewardshipEpoch?: number
    workerId?: string
    targetNodeId?: string
    leaseDurationMillis?: number
    materializeWorktree?: WorktreeMaterializationSpec
  }): Promise<{ packet: ContinuationPacketRecord }>
  forceTakeoverPeer(input: {
    packetId?: string
    executionId: string
    expectedStewardshipEpoch?: number
    humanConfirmed: boolean
    reason: string
    newWorkerId?: string
    targetNodeId?: string
  }): Promise<{ packet: ContinuationPacketRecord }>

  // Offline Hash-Chain Audit & Certificate
  listAuditCertificates(scope?: string): Promise<DeliveryCertificateRecord[]>
  issueAuditCertificate(input: { taskId: string; outputDir?: string; manifestFile?: string }): Promise<{ certificate: DeliveryCertificateRecord | null; verification: AuditVerificationResult | null }>
  exportAuditSlice(input?: { afterSeq?: number; limit?: number; outputDir?: string }): Promise<{ manifest: AuditManifest | null; entriesFile?: string; manifestFile?: string; entryCount: number }>
  verifyAuditOffline(input: {
    manifestFile?: string
    entriesFile?: string
    certificateFile?: string
    certificate?: DeliveryCertificateRecord
  }): Promise<{ verification: AuditVerificationResult }>

  // Runtime Instances
  listRuntimeInstances(opts?: { scope?: string; status?: string }): Promise<NativeRuntimeInstanceRecord[]>
  registerRuntimeInstance(input: {
    instanceId?: string
    scopeKey?: string
    nodeId?: string
    displayName: string
    runtimeKind: string
    model?: string
    endpointUrl?: string
    permissionMode?: string
    isolationMode?: string
    maxConcurrentExecutions?: number
    tags?: string[]
  }): Promise<{ instance: NativeRuntimeInstanceRecord }>
  heartbeatRuntimeInstance(input: {
    instanceId: string
    status?: string
    activeExecutions?: number
  }): Promise<{ instance: NativeRuntimeInstanceRecord }>
  deregisterRuntimeInstance(input: { instanceId: string; reason?: string }): Promise<{ instance: NativeRuntimeInstanceRecord }>

  // Bidirectional Markdown DocSync & Open-Source Public Ledger
  getDocSyncStatus(opts?: { scope?: string; docsDir?: string }): Promise<DocSyncStatusResponse | null>
  materializeDocSync(input?: { scope?: string; docsDir?: string }): Promise<{ result: DocMaterializeResult }>
  syncDocSync(input?: { scope?: string; docsDir?: string; dryRun?: boolean }): Promise<{ dryRun: boolean; plan?: DocSyncPlan; result?: DocSyncResult }>
  listDocSyncConflicts(scope?: string): Promise<DocSyncConflictRecord[]>
  resolveDocSyncConflict(input: {
    docId: string
    strategy: "resolve" | "discard_local" | "overwrite_center"
    resolvedBody?: string
    docsDir?: string
  }): Promise<{ result: DocConflictResolutionResult }>
  exportPublicLedger(input?: { scope?: string; publicDir?: string }): Promise<{ result: PublicLedgerExportResult; publicDir?: string }>
  importPublicLedger(input?: { publicDir?: string }): Promise<{ result: PublicLedgerImportResult; publicDir?: string }>
}

export function createNativeHaClient(transport: HttpTransport): NativeHaClient {
  const get = <R>(path: string, params?: QueryParams): Promise<R> =>
    transport.request<R>("GET", `${path}${buildQuery(params)}`)
  const post = <R>(path: string, body: unknown = {}): Promise<R> =>
    transport.request<R>("POST", path, body)

  const getOrFallback = async <R>(path: string, params: QueryParams | undefined, fallback: R): Promise<R> => {
    try {
      return await get<R>(path, params)
    } catch (err) {
      if (isMissingRouteError(err)) return fallback
      throw err
    }
  }

  return {
    // Existing live routes on main
    getDutyStatus: () => getOrFallback<DutyStatusSnapshot | null>("/harness/duty/status", undefined, null),
    pauseAllDuty: (reason) => post("/harness/duty/pause-all", reason ? { reason } : {}),
    resumeAllDuty: (reason) => post("/harness/duty/resume-all", reason ? { reason } : {}),
    updateDutyPolicy: (patch) => post("/harness/duty/policy", patch),
    resetDutyCircuit: (scheduleId, reason) => post("/harness/duty/circuit/reset", { scheduleId, ...(reason ? { reason } : {}) }),
    getStorageStatus: () => getOrFallback<StorageStatusSnapshot | null>("/harness/storage/status", undefined, null),
    listDelegations: async (opts) => {
      const res = await getOrFallback<{ delegations?: DelegatedExecutionTokenRecord[] }>(
        "/harness/delegations",
        { runtimeSessionId: opts?.runtimeSessionId, includeAll: opts?.includeAll ? true : undefined },
        {},
      )
      return Array.isArray(res.delegations) ? res.delegations : []
    },
    issueDelegation: (input) => post("/harness/delegations", input),
    revokeDelegation: (tokenId, reason) => post("/harness/delegations/revoke", { tokenId, ...(reason ? { reason } : {}) }),
    steerExecution: (executionId, instructions, expectedVersion) =>
      post("/harness/steer", { executionId, instructions, ...(expectedVersion !== undefined ? { expectedVersion } : {}) }),
    dispatchWorker: (input) => post("/harness/worker/dispatch", input),
    reckonDecision: (input) => post("/harness/decision/reckon", input),
    getOverview: (actorId = "owner") => getOrFallback<NativeHaOverview | null>("/harness/overview", { actorId }, null),
    listRelations: async (scope) => {
      try {
        const res = await get<{ relations?: HarnessRelation[] }>("/harness/relations", { scope })
        if (Array.isArray(res.relations)) return res.relations
      } catch (err) {
        if (!isMissingRouteError(err)) throw err
      }
      const ov = await getOrFallback<NativeHaOverview | null>("/harness/overview", { actorId: "owner" }, null)
      return Array.isArray(ov?.relations) ? ov.relations : []
    },

    // Projections, Attention, Dossier, Capabilities, Explain
    getProjectedTasks: async (scope) => {
      const res = await getOrFallback<{ tasks?: TaskViewModel[] }>("/harness/projections/tasks", { scope }, {})
      return Array.isArray(res.tasks) ? res.tasks : []
    },
    getProjectedWorks: async (scope) => {
      const res = await getOrFallback<{ works?: WorkViewModel[] }>("/harness/projections/works", { scope }, {})
      return Array.isArray(res.works) ? res.works : []
    },
    getProjectedWorkers: async (scope) => {
      const res = await getOrFallback<{ workers?: WorkerViewModel[] }>("/harness/projections/workers", { scope }, {})
      return Array.isArray(res.workers) ? res.workers : []
    },
    getProjectedFleet: async (scope) => {
      const res = await getOrFallback<{ fleet?: FleetViewModel | null }>("/harness/projections/fleet", { scope }, {})
      return res.fleet ?? null
    },
    getProjectedEvidence: async (opts) => {
      const res = await getOrFallback<{ evidence?: EvidenceViewModel[] }>(
        "/harness/projections/evidence",
        { scope: opts?.scope, taskId: opts?.taskId },
        {},
      )
      return Array.isArray(res.evidence) ? res.evidence : []
    },
    getAttention: async (scope) => {
      const res = await getOrFallback<{ summary?: AttentionSummary | null; needsYou?: NeedsYouItem[] }>(
        "/harness/attention",
        { scope },
        {},
      )
      return {
        summary: res.summary ?? null,
        needsYou: Array.isArray(res.needsYou) ? res.needsYou : [],
      }
    },
    getDossier: async (opts) => {
      const res = await getOrFallback<{ slots?: DossierSlotRecord[]; sources?: unknown[] | DossierSourcePage }>(
        "/harness/dossier",
        { scope: opts?.scope, cursor: opts?.cursor, limit: opts?.limit },
        {},
      )
      const rawSources = res.sources
      const sourcePage = rawSources && !Array.isArray(rawSources) && typeof rawSources === "object" ? rawSources : null
      const sources = Array.isArray(rawSources)
        ? rawSources
        : Array.isArray(sourcePage?.items)
          ? sourcePage.items
          : []
      return {
        slots: Array.isArray(res.slots) ? res.slots : [],
        sources,
        ...(sourcePage
          ? {
              sourcesPage: sourcePage,
              ...(typeof sourcePage.sinceWatermark === "number" ? { sinceWatermark: sourcePage.sinceWatermark } : {}),
              ...(typeof sourcePage.nextWatermark === "number" ? { nextWatermark: sourcePage.nextWatermark } : {}),
              ...(typeof sourcePage.totalMatching === "number" ? { totalMatching: sourcePage.totalMatching } : {}),
              ...(typeof sourcePage.hasMore === "boolean" ? { hasMore: sourcePage.hasMore } : {}),
              ...(sourcePage.nextCursor !== undefined ? { nextCursor: sourcePage.nextCursor } : {}),
            }
          : {}),
      }
    },
    upsertDossierSlot: (input) => post("/harness/dossier/slot", input),
    getTaskCapabilities: async (taskId) => {
      const res = await getOrFallback<{ capabilities?: CapabilityAvailability[] }>(
        "/harness/capabilities",
        { taskId },
        {},
      )
      return Array.isArray(res.capabilities) ? res.capabilities : []
    },
    explainRef: async (ref) => {
      try {
        return await get<ExplainEntityResponse>("/harness/explain", { ref })
      } catch (err) {
        if (isMissingRouteError(err)) {
          try {
            return await post<ExplainEntityResponse>("/harness/explain", { entityRef: ref })
          } catch (postErr) {
            if (isMissingRouteError(postErr)) return { ref, explanation: null }
            throw postErr
          }
        }
        throw err
      }
    },

    // Peer Continuation Handoff
    listPeerPackets: async (opts) => {
      const res = await getOrFallback<{ packets?: ContinuationPacketRecord[] }>(
        "/harness/peer/packets",
        { executionId: opts?.executionId, scope: opts?.scope },
        {},
      )
      return Array.isArray(res.packets) ? res.packets : []
    },
    checkpointPeer: (input) => post("/harness/peer/checkpoint", input),
    handoffPeer: (input) => post("/harness/peer/handoff", input),
    acceptPeerHandoff: (input) => post("/harness/peer/accept", input),
    forceTakeoverPeer: (input) => post("/harness/peer/takeover", input),

    // Offline Hash-Chain Audit & Certificate
    listAuditCertificates: async (scope) => {
      const res = await getOrFallback<{ certificates?: DeliveryCertificateRecord[] }>(
        "/harness/audit/certificates",
        { scope },
        {},
      )
      return Array.isArray(res.certificates) ? res.certificates : []
    },
    issueAuditCertificate: (input) => post("/harness/audit/certificate", input),
    exportAuditSlice: (input) => post("/harness/audit/export", input ?? {}),
    verifyAuditOffline: (input) => post("/harness/audit/verify", input),

    // Runtime Instances
    listRuntimeInstances: async (opts) => {
      const res = await getOrFallback<{ instances?: NativeRuntimeInstanceRecord[] }>(
        "/harness/runtime-instances",
        { scope: opts?.scope, status: opts?.status },
        {},
      )
      return Array.isArray(res.instances) ? res.instances : []
    },
    registerRuntimeInstance: (input) => post("/harness/runtime-instances/register", input),
    heartbeatRuntimeInstance: (input) => post("/harness/runtime-instances/heartbeat", input),
    deregisterRuntimeInstance: (input) => post("/harness/runtime-instances/deregister", input),

    // Bidirectional Markdown DocSync & Open-Source Public Ledger
    getDocSyncStatus: (opts) =>
      getOrFallback<DocSyncStatusResponse | null>(
        "/harness/docsync/status",
        { scope: opts?.scope, docsDir: opts?.docsDir },
        null,
      ),
    materializeDocSync: (input) => post("/harness/docsync/materialize", input ?? {}),
    syncDocSync: (input) => post("/harness/docsync/sync", input ?? {}),
    listDocSyncConflicts: async (scope) => {
      const res = await getOrFallback<{ conflicts?: DocSyncConflictRecord[] }>(
        "/harness/docsync/conflicts",
        { scope },
        {},
      )
      return Array.isArray(res.conflicts) ? res.conflicts : []
    },
    resolveDocSyncConflict: (input) => post("/harness/docsync/conflicts/resolve", input),
    exportPublicLedger: (input) => post("/harness/public-ledger/export", input ?? {}),
    importPublicLedger: (input) => post("/harness/public-ledger/import", input ?? {}),
  }
}
