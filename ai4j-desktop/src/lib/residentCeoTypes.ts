import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export type ResidentCeoPolicyMode = "advisory-only" | "approval-gated"
export type TrustedSenderLevel = "manual" | "auto-delegate"

export const RESIDENT_CEO_PROPOSAL_CODE = "RESIDENT_CEO_PROPOSAL"
export const DEFAULT_RESIDENT_CEO_POLICY: ResidentCeoPolicyMode = "approval-gated"

export interface TrustedSender {
  senderId: string
  displayName?: string | null
  trustLevel: TrustedSenderLevel
}

export interface ResidentCeoWakeReceipt {
  receiptId?: string | null
  atEpochMs?: number | null
  summary?: string | null
  trigger?: string | null
  sessionId?: string | null
}

export interface ResidentCeoProfile {
  workspacePath?: string | null
  projectId?: string | null
  personId?: string | null
  displayName?: string | null
  sandboxMode: string
  status: string
  policy: ResidentCeoPolicyMode
  trustedSenders: TrustedSender[]
  lastWakeReceipt?: ResidentCeoWakeReceipt | null
  sessionId?: string | null
  source?: "server" | "local-fallback"
}

export interface ResidentCeoProposal {
  proposalId: string
  workspacePath?: string | null
  projectId?: string | null
  senderId?: string | null
  senderDisplayName?: string | null
  senderRole?: string | null
  title?: string | null
  intent?: string | null
  riskTier?: string | null
  status?: string | null
  createdAtEpochMs?: number | null
  updatedAtEpochMs?: number | null
  taskId?: string | null
  targetNodeId?: string | null
  agentId?: string | null
  overlaps?: SurfaceOverlapAdvisory[]
  overlapsTruncated?: boolean
  reason?: string | null
}

export interface ResidentCeoProposalList {
  proposals: ResidentCeoProposal[]
  truncated?: boolean
}

export interface ResidentCeoApproveInput {
  workspacePath?: string | null
  targetNodeId?: string
  agentId?: string
}

export interface ResidentCeoPolicyInput {
  workspacePath?: string | null
  policy: ResidentCeoPolicyMode
  trustedSenders: TrustedSender[]
}

export interface ResidentCeoClient {
  getProfile(workspacePath?: string | null): Promise<ResidentCeoProfile>
  saveProfile(input: ResidentCeoPolicyInput): Promise<ResidentCeoProfile>
  resetSession(workspacePath?: string | null): Promise<ResidentCeoProfile>
  listProposals(workspacePath?: string | null): Promise<ResidentCeoProposalList>
  approveProposal(proposalId: string, input?: ResidentCeoApproveInput): Promise<ResidentCeoProposal | null>
  rejectProposal(proposalId: string, reason: string, workspacePath?: string | null): Promise<ResidentCeoProposal | null>
  trustSender(input: {
    workspacePath?: string | null
    senderId: string
    displayName?: string | null
    trustLevel?: TrustedSenderLevel
  }): Promise<ResidentCeoProfile>
}

export function normalizePolicyMode(raw: unknown): ResidentCeoPolicyMode {
  const value = String(raw ?? "").trim().toLowerCase()
  return value === "advisory-only" || value === "advisory" || value === "advisory_only"
    ? "advisory-only"
    : DEFAULT_RESIDENT_CEO_POLICY
}

export function normalizeTrustLevel(raw: unknown): TrustedSenderLevel {
  const value = String(raw ?? "").trim().toLowerCase()
  return value === "auto-delegate" || value === "auto_delegate" || value === "auto" ? "auto-delegate" : "manual"
}

export function normalizeTrustedSender(raw: unknown): TrustedSender | null {
  if (!raw || typeof raw !== "object") return null
  const obj = raw as Record<string, unknown>
  const senderId = String(obj.senderId ?? obj.id ?? obj.actorId ?? "").trim()
  if (!senderId) return null
  return {
    senderId,
    displayName: typeof obj.displayName === "string" ? obj.displayName : typeof obj.name === "string" ? obj.name : null,
    trustLevel: normalizeTrustLevel(obj.trustLevel ?? obj.level),
  }
}

export function defaultResidentCeoProfile(workspacePath?: string | null): ResidentCeoProfile {
  return {
    workspacePath: workspacePath ?? null,
    sandboxMode: "read-only",
    status: "sleeping",
    policy: DEFAULT_RESIDENT_CEO_POLICY,
    trustedSenders: [],
    lastWakeReceipt: null,
    sessionId: null,
  }
}

export function normalizeResidentCeoProfile(raw: unknown, workspacePath?: string | null): ResidentCeoProfile {
  if (!raw || typeof raw !== "object") return defaultResidentCeoProfile(workspacePath)
  const obj = raw as Record<string, unknown>
  const receiptRaw = obj.lastWakeReceipt ?? obj.latestWakeReceipt
  const receipt = receiptRaw && typeof receiptRaw === "object"
    ? {
        receiptId: typeof (receiptRaw as Record<string, unknown>).receiptId === "string" ? ((receiptRaw as Record<string, unknown>).receiptId as string) : null,
        atEpochMs: typeof (receiptRaw as Record<string, unknown>).atEpochMs === "number" ? ((receiptRaw as Record<string, unknown>).atEpochMs as number) : null,
        summary: typeof (receiptRaw as Record<string, unknown>).summary === "string" ? ((receiptRaw as Record<string, unknown>).summary as string) : null,
        trigger: typeof (receiptRaw as Record<string, unknown>).trigger === "string" ? ((receiptRaw as Record<string, unknown>).trigger as string) : null,
        sessionId: typeof (receiptRaw as Record<string, unknown>).sessionId === "string" ? ((receiptRaw as Record<string, unknown>).sessionId as string) : null,
      }
    : null
  const senders = Array.isArray(obj.trustedSenders) ? obj.trustedSenders.map(normalizeTrustedSender).filter(Boolean) as TrustedSender[] : []
  const sandboxRaw = String(obj.sandboxMode ?? "").trim().toLowerCase()
  return {
    workspacePath: typeof obj.workspacePath === "string" ? obj.workspacePath : (workspacePath ?? null),
    projectId: typeof obj.projectId === "string" ? obj.projectId : null,
    personId: typeof obj.personId === "string" ? obj.personId : null,
    displayName: typeof obj.displayName === "string" ? obj.displayName : null,
    sandboxMode: sandboxRaw || "read-only",
    status: String(obj.status ?? "sleeping").trim().toLowerCase() || "sleeping",
    policy: normalizePolicyMode(obj.policy ?? obj.policyMode),
    trustedSenders: senders,
    lastWakeReceipt: receipt,
    sessionId: typeof obj.sessionId === "string" ? obj.sessionId : null,
    source: "server",
  }
}

export function normalizeResidentCeoProposal(raw: unknown): ResidentCeoProposal | null {
  if (!raw || typeof raw !== "object") return null
  const obj = raw as Record<string, unknown>
  const proposalId = String(obj.proposalId ?? obj.id ?? "").trim()
  if (!proposalId) return null
  const overlaps = Array.isArray(obj.overlaps) ? (obj.overlaps as SurfaceOverlapAdvisory[]) : []
  return {
    proposalId,
    workspacePath: typeof obj.workspacePath === "string" ? obj.workspacePath : null,
    projectId: typeof obj.projectId === "string" ? obj.projectId : null,
    senderId: typeof obj.senderId === "string" ? obj.senderId : typeof obj.senderActorId === "string" ? obj.senderActorId : null,
    senderDisplayName: typeof obj.senderDisplayName === "string" ? obj.senderDisplayName : null,
    senderRole: typeof obj.senderRole === "string" ? obj.senderRole : null,
    title: typeof obj.title === "string" ? obj.title : null,
    intent: typeof obj.intent === "string" ? obj.intent : typeof obj.request === "string" ? obj.request : null,
    riskTier: typeof obj.riskTier === "string" ? obj.riskTier : typeof obj.tier === "number" ? `TIER_${obj.tier}` : null,
    status: typeof obj.status === "string" ? obj.status : "OPEN",
    createdAtEpochMs: typeof obj.createdAtEpochMs === "number" ? obj.createdAtEpochMs : null,
    updatedAtEpochMs: typeof obj.updatedAtEpochMs === "number" ? obj.updatedAtEpochMs : null,
    taskId: typeof obj.taskId === "string" ? obj.taskId : null,
    targetNodeId: typeof obj.targetNodeId === "string" ? obj.targetNodeId : typeof obj.nodeId === "string" ? obj.nodeId : null,
    agentId: typeof obj.agentId === "string" ? obj.agentId : null,
    overlaps,
    overlapsTruncated: Boolean(obj.overlapsTruncated),
    reason: typeof obj.reason === "string" ? obj.reason : null,
  }
}

export function normalizeResidentCeoProposalList(raw: unknown): ResidentCeoProposalList {
  const list = Array.isArray(raw)
    ? raw
    : raw && typeof raw === "object" && Array.isArray((raw as Record<string, unknown>).proposals)
      ? ((raw as Record<string, unknown>).proposals as unknown[])
      : []
  return {
    proposals: list.map(normalizeResidentCeoProposal).filter(Boolean) as ResidentCeoProposal[],
    truncated: Boolean(raw && typeof raw === "object" && (raw as Record<string, unknown>).truncated),
  }
}

export function isResidentCeoProposalPending(proposal: ResidentCeoProposal): boolean {
  const status = String(proposal.status ?? "OPEN").trim().toUpperCase()
  return !["APPROVED", "REJECTED", "DISMISSED", "CANCELLED", "PROMOTED", "CLOSED"].includes(status)
}
