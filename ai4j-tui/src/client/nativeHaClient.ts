import {
  buildWorkspaceHeaders,
  loopbackFetch as sharedLoopbackFetch,
  parseJsonResponse,
} from "./httpClientUtils.js"
import type {
  AttentionSummarySnapshot,
  AuditManifestSnapshot,
  AuditVerificationSnapshot,
  BlockerExplanationSnapshot,
  CapabilityAvailabilityItem,
  ContinuationPacketItem,
  DeliveryCertificateSnapshot,
  DeregisterRuntimeInstanceInput,
  DocConflictResolutionResultSnapshot,
  DocMaterializeResultSnapshot,
  DocStatusReportSnapshot,
  DocSyncPlanSnapshot,
  DocSyncRecordItem,
  DocSyncResultSnapshot,
  DossierSlotItem,
  DossierSourcePage,
  EvidenceProjectionItem,
  FleetProjectionSnapshot,
  HeartbeatRuntimeInstanceInput,
  NativeHaConnectionInfo,
  NeedsYouProjectionItem,
  PeerAcceptInput,
  PeerCheckpointInput,
  PeerHandoffInput,
  PeerTakeoverInput,
  PublicLedgerExportInput,
  PublicLedgerExportResultSnapshot,
  PublicLedgerImportResultSnapshot,
  RegisterRuntimeInstanceInput,
  ResolveDocSyncConflictInput,
  RuntimeInstanceItem,
  RuntimeInstanceStatus,
  TaskProjectionItem,
  UpsertDossierSlotInput,
  WorkerProjectionItem,
  WorkProjectionItem,
} from "./nativeHaTypes.js"

export * from "./nativeHaTypes.js"

export interface TaskProjectionsPayload { ok: boolean; tasks: TaskProjectionItem[]; count: number }
export interface WorkProjectionsPayload { ok: boolean; works: WorkProjectionItem[]; count: number }
export interface WorkerProjectionsPayload { ok: boolean; workers: WorkerProjectionItem[]; count: number }
export interface FleetProjectionPayload { ok: boolean; fleet: FleetProjectionSnapshot }
export interface EvidenceProjectionsPayload { ok: boolean; evidence: EvidenceProjectionItem[]; count: number }
export interface AttentionPayload { ok: boolean; summary: AttentionSummarySnapshot; needsYou: NeedsYouProjectionItem[] }
export interface DossierPayload { ok: boolean; slots: DossierSlotItem[]; sources: DossierSourcePage }
export interface DossierSlotPayload { ok: boolean; slot: DossierSlotItem }
export interface TaskCapabilitiesPayload { ok: boolean; taskId: string; capabilities: CapabilityAvailabilityItem[] }
export interface BlockerExplainPayload { ok: boolean; ref: string; explanation: BlockerExplanationSnapshot }
export interface RuntimeInstancesPayload { ok: boolean; instances: RuntimeInstanceItem[]; count: number }
export interface RuntimeInstancePayload { ok: boolean; instance: RuntimeInstanceItem }
export interface PeerPacketsPayload { ok: boolean; packets: ContinuationPacketItem[]; count: number }
export interface PeerPacketPayload { ok: boolean; packet: ContinuationPacketItem }
export interface AuditCertificatesPayload { ok: boolean; certificates: DeliveryCertificateSnapshot[]; count: number }
export interface AuditCertificatePayload {
  ok: boolean
  certificate: DeliveryCertificateSnapshot
  verification: AuditVerificationSnapshot
  certificateFile?: string
}
export interface AuditExportPayload {
  ok: boolean
  manifest: AuditManifestSnapshot
  entriesFile: string
  manifestFile: string
  entryCount: number
}
export interface AuditVerifyPayload { ok: boolean; verification: AuditVerificationSnapshot }
export interface DocSyncStatusPayload {
  ok: boolean
  report: DocStatusReportSnapshot
  enabled: boolean
  docsDir: string
  pausedByGitLock: boolean
}
export interface DocSyncMaterializePayload { ok: boolean; result: DocMaterializeResultSnapshot; docsDir: string }
export interface DocSyncRunPayload {
  ok: boolean
  dryRun: boolean
  plan?: DocSyncPlanSnapshot
  result?: DocSyncResultSnapshot
  docsDir: string
}
export interface DocSyncConflictsPayload { ok: boolean; conflicts: DocSyncRecordItem[]; count: number }
export interface DocSyncConflictResolvePayload { ok: boolean; result: DocConflictResolutionResultSnapshot }
export interface PublicLedgerExportPayload { ok: boolean; result: PublicLedgerExportResultSnapshot; publicDir: string }
export interface PublicLedgerImportPayload { ok: boolean; result: PublicLedgerImportResultSnapshot; publicDir: string }

export interface NativeHaApiClient {
  listTaskProjections(opts?: { scope?: string }): Promise<TaskProjectionsPayload>
  listWorkProjections(opts?: { scope?: string }): Promise<WorkProjectionsPayload>
  listWorkerProjections(opts?: { scope?: string }): Promise<WorkerProjectionsPayload>
  getFleetProjection(opts?: { scope?: string }): Promise<FleetProjectionPayload>
  listEvidenceProjections(opts?: { scope?: string; taskId?: string }): Promise<EvidenceProjectionsPayload>
  getAttention(opts?: { scope?: string }): Promise<AttentionPayload>
  getDossier(opts?: { scope?: string; cursor?: number | string; limit?: number }): Promise<DossierPayload>
  upsertDossierSlot(input: UpsertDossierSlotInput): Promise<DossierSlotPayload>
  getTaskCapabilities(taskId: string): Promise<TaskCapabilitiesPayload>
  explainBlocker(ref: string): Promise<BlockerExplainPayload>
  listRuntimeInstances(opts?: { scope?: string; status?: RuntimeInstanceStatus | string }): Promise<RuntimeInstancesPayload>
  registerRuntimeInstance(input: RegisterRuntimeInstanceInput): Promise<RuntimeInstancePayload>
  heartbeatRuntimeInstance(input: HeartbeatRuntimeInstanceInput): Promise<RuntimeInstancePayload>
  deregisterRuntimeInstance(input: DeregisterRuntimeInstanceInput): Promise<RuntimeInstancePayload>
  listPeerPackets(opts?: { executionId?: string; scope?: string }): Promise<PeerPacketsPayload>
  checkpointPeer(input: PeerCheckpointInput): Promise<PeerPacketPayload>
  handoffPeer(input: PeerHandoffInput): Promise<PeerPacketPayload>
  acceptPeerHandoff(input: PeerAcceptInput): Promise<PeerPacketPayload>
  takeoverPeer(input: PeerTakeoverInput): Promise<PeerPacketPayload>
  listAuditCertificates(opts?: { scope?: string }): Promise<AuditCertificatesPayload>
  issueAuditCertificate(input: { taskId: string; outputDir?: string; manifestFile?: string }): Promise<AuditCertificatePayload>
  exportAuditSlice(input?: { afterSeq?: number; limit?: number; outputDir?: string; previousManifestFile?: string }): Promise<AuditExportPayload>
  verifyAuditOffline(input: {
    manifestFile?: string
    entriesFile?: string
    certificateFile?: string
    certificate?: DeliveryCertificateSnapshot
    slices?: Array<{ manifestFile: string; entriesFile: string }>
  }): Promise<AuditVerifyPayload>
  getDocSyncStatus(opts?: { scope?: string; docsDir?: string }): Promise<DocSyncStatusPayload>
  materializeDocs(input?: { scope?: string; docsDir?: string }): Promise<DocSyncMaterializePayload>
  syncDocs(input?: { scope?: string; docsDir?: string; dryRun?: boolean }): Promise<DocSyncRunPayload>
  listDocSyncConflicts(opts?: { scope?: string }): Promise<DocSyncConflictsPayload>
  resolveDocSyncConflict(input: ResolveDocSyncConflictInput): Promise<DocSyncConflictResolvePayload>
  exportPublicLedger(input?: PublicLedgerExportInput): Promise<PublicLedgerExportPayload>
  importPublicLedger(input?: { publicDir?: string }): Promise<PublicLedgerImportPayload>
}

function withQuery(path: string, entries: Record<string, string | number | undefined>): string {
  const params = new URLSearchParams()
  for (const [k, v] of Object.entries(entries)) {
    if (v !== undefined && String(v).trim() !== "") {
      params.set(k, String(v))
    }
  }
  const qs = params.toString()
  return qs ? `${path}?${qs}` : path
}

export class HttpNativeHaClient implements NativeHaApiClient {
  private readonly getConnection: () => NativeHaConnectionInfo | null
  private readonly fetchImpl: typeof fetch

  constructor(options: {
    getConnection: () => NativeHaConnectionInfo | null
    fetchImpl?: typeof fetch
  }) {
    this.getConnection = options.getConnection
    this.fetchImpl = options.fetchImpl ?? fetch
  }

  private async requestJson<T>(method: "GET" | "POST", path: string, body?: unknown): Promise<T> {
    const conn = this.getConnection()
    if (!conn || !conn.baseUrl) {
      throw new Error("AI4J daemon is not connected")
    }
    const base = conn.baseUrl.replace(/\/+$/, "")
    const headers: Record<string, string> = {
      ...buildWorkspaceHeaders(conn.workspace, conn.token),
    }
    let bodyStr: string | undefined
    if (body !== undefined) {
      headers["Content-Type"] = "application/json; charset=UTF-8"
      bodyStr = JSON.stringify(body)
    }
    const res = await sharedLoopbackFetch(this.fetchImpl, `${base}${path}`, {
      method,
      headers,
      body: bodyStr,
    })
    return parseJsonResponse<T>(res)
  }

  listTaskProjections(opts?: { scope?: string }): Promise<TaskProjectionsPayload> {
    return this.requestJson("GET", withQuery("/harness/projections/tasks", { scope: opts?.scope }))
  }

  listWorkProjections(opts?: { scope?: string }): Promise<WorkProjectionsPayload> {
    return this.requestJson("GET", withQuery("/harness/projections/works", { scope: opts?.scope }))
  }

  listWorkerProjections(opts?: { scope?: string }): Promise<WorkerProjectionsPayload> {
    return this.requestJson("GET", withQuery("/harness/projections/workers", { scope: opts?.scope }))
  }

  getFleetProjection(opts?: { scope?: string }): Promise<FleetProjectionPayload> {
    return this.requestJson("GET", withQuery("/harness/projections/fleet", { scope: opts?.scope }))
  }

  listEvidenceProjections(opts?: { scope?: string; taskId?: string }): Promise<EvidenceProjectionsPayload> {
    return this.requestJson(
      "GET",
      withQuery("/harness/projections/evidence", { scope: opts?.scope, taskId: opts?.taskId }),
    )
  }

  getAttention(opts?: { scope?: string }): Promise<AttentionPayload> {
    return this.requestJson("GET", withQuery("/harness/attention", { scope: opts?.scope }))
  }

  getDossier(opts?: { scope?: string; cursor?: number | string; limit?: number }): Promise<DossierPayload> {
    return this.requestJson(
      "GET",
      withQuery("/harness/dossier", { scope: opts?.scope, cursor: opts?.cursor, limit: opts?.limit }),
    )
  }

  upsertDossierSlot(input: UpsertDossierSlotInput): Promise<DossierSlotPayload> {
    return this.requestJson("POST", "/harness/dossier/slot", input)
  }

  getTaskCapabilities(taskId: string): Promise<TaskCapabilitiesPayload> {
    return this.requestJson("GET", withQuery("/harness/capabilities", { taskId }))
  }

  explainBlocker(ref: string): Promise<BlockerExplainPayload> {
    return this.requestJson("GET", withQuery("/harness/explain", { ref }))
  }

  listRuntimeInstances(opts?: { scope?: string; status?: RuntimeInstanceStatus | string }): Promise<RuntimeInstancesPayload> {
    return this.requestJson(
      "GET",
      withQuery("/harness/runtime-instances", { scope: opts?.scope, status: opts?.status }),
    )
  }

  registerRuntimeInstance(input: RegisterRuntimeInstanceInput): Promise<RuntimeInstancePayload> {
    return this.requestJson("POST", "/harness/runtime-instances/register", input)
  }

  heartbeatRuntimeInstance(input: HeartbeatRuntimeInstanceInput): Promise<RuntimeInstancePayload> {
    return this.requestJson("POST", "/harness/runtime-instances/heartbeat", input)
  }

  deregisterRuntimeInstance(input: DeregisterRuntimeInstanceInput): Promise<RuntimeInstancePayload> {
    return this.requestJson("POST", "/harness/runtime-instances/deregister", input)
  }

  listPeerPackets(opts?: { executionId?: string; scope?: string }): Promise<PeerPacketsPayload> {
    return this.requestJson(
      "GET",
      withQuery("/harness/peer/packets", { executionId: opts?.executionId, scope: opts?.scope }),
    )
  }

  checkpointPeer(input: PeerCheckpointInput): Promise<PeerPacketPayload> {
    return this.requestJson("POST", "/harness/peer/checkpoint", input)
  }

  handoffPeer(input: PeerHandoffInput): Promise<PeerPacketPayload> {
    return this.requestJson("POST", "/harness/peer/handoff", input)
  }

  acceptPeerHandoff(input: PeerAcceptInput): Promise<PeerPacketPayload> {
    return this.requestJson("POST", "/harness/peer/accept", input)
  }

  takeoverPeer(input: PeerTakeoverInput): Promise<PeerPacketPayload> {
    return this.requestJson("POST", "/harness/peer/takeover", input)
  }

  listAuditCertificates(opts?: { scope?: string }): Promise<AuditCertificatesPayload> {
    return this.requestJson("GET", withQuery("/harness/audit/certificates", { scope: opts?.scope }))
  }

  issueAuditCertificate(input: { taskId: string; outputDir?: string; manifestFile?: string }): Promise<AuditCertificatePayload> {
    return this.requestJson("POST", "/harness/audit/certificate", input)
  }

  exportAuditSlice(input?: {
    afterSeq?: number
    limit?: number
    outputDir?: string
    previousManifestFile?: string
  }): Promise<AuditExportPayload> {
    return this.requestJson("POST", "/harness/audit/export", input ?? {})
  }

  verifyAuditOffline(input: {
    manifestFile?: string
    entriesFile?: string
    certificateFile?: string
    certificate?: DeliveryCertificateSnapshot
    slices?: Array<{ manifestFile: string; entriesFile: string }>
  }): Promise<AuditVerifyPayload> {
    return this.requestJson("POST", "/harness/audit/verify", input)
  }

  getDocSyncStatus(opts?: { scope?: string; docsDir?: string }): Promise<DocSyncStatusPayload> {
    return this.requestJson(
      "GET",
      withQuery("/harness/docsync/status", { scope: opts?.scope, docsDir: opts?.docsDir }),
    )
  }

  materializeDocs(input?: { scope?: string; docsDir?: string }): Promise<DocSyncMaterializePayload> {
    return this.requestJson("POST", "/harness/docsync/materialize", input ?? {})
  }

  syncDocs(input?: { scope?: string; docsDir?: string; dryRun?: boolean }): Promise<DocSyncRunPayload> {
    return this.requestJson("POST", "/harness/docsync/sync", input ?? {})
  }

  listDocSyncConflicts(opts?: { scope?: string }): Promise<DocSyncConflictsPayload> {
    return this.requestJson("GET", withQuery("/harness/docsync/conflicts", { scope: opts?.scope }))
  }

  resolveDocSyncConflict(input: ResolveDocSyncConflictInput): Promise<DocSyncConflictResolvePayload> {
    return this.requestJson("POST", "/harness/docsync/conflicts/resolve", input)
  }

  exportPublicLedger(input?: PublicLedgerExportInput): Promise<PublicLedgerExportPayload> {
    return this.requestJson("POST", "/harness/public-ledger/export", input ?? {})
  }

  importPublicLedger(input?: { publicDir?: string }): Promise<PublicLedgerImportPayload> {
    return this.requestJson("POST", "/harness/public-ledger/import", input ?? {})
  }
}
