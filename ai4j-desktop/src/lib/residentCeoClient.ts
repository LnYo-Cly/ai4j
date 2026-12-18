import { buildQuery, enc, HttpStatusError, type HttpTransport } from "@/api/http"
import {
  defaultResidentCeoProfile,
  normalizeResidentCeoProfile,
  normalizeResidentCeoProposal,
  normalizeResidentCeoProposalList,
  normalizePolicyMode,
  normalizeTrustedSender,
  normalizeTrustLevel,
  type ResidentCeoApproveInput,
  type ResidentCeoClient,
  type ResidentCeoPolicyInput,
  type ResidentCeoProfile,
  type ResidentCeoProposal,
  type ResidentCeoProposalList,
  type TrustedSender,
  type TrustedSenderLevel,
} from "@/lib/residentCeoTypes"

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem?(key: string): void
}

export interface ResidentCeoClientOptions {
  storage?: StorageLike | null
  now?: () => number
}

const PROFILE_KEY_PREFIX = "ai4j.residentCeo.profile::"
const PROPOSALS_KEY_PREFIX = "ai4j.residentCeo.proposals::"
const FALLBACK_HTTP_STATUSES = new Set([404, 405, 501])

export function createMemoryStorage(): StorageLike {
  const map = new Map<string, string>()
  return {
    getItem: (key) => map.get(key) ?? null,
    setItem: (key, value) => { map.set(key, value) },
    removeItem: (key) => { map.delete(key) },
  }
}

function defaultStorage(): StorageLike | null {
  if (typeof window === "undefined") return null
  try {
    return window.localStorage ?? null
  } catch {
    return null
  }
}

function workspaceStorageKey(workspacePath?: string | null): string {
  return (workspacePath || "default").trim().toLowerCase()
}

export function isResidentCeoFallbackError(err: unknown): boolean {
  if (err instanceof HttpStatusError) return FALLBACK_HTTP_STATUSES.has(err.status)
  if (err instanceof TypeError) return true
  const message = err instanceof Error ? err.message : String(err ?? "")
  return /failed to fetch|load failed|network|offline|fetch failed|ECONNREFUSED|ENOTFOUND|ERR_NETWORK/i.test(message)
}

function readStoredJson<T>(storage: StorageLike | null, key: string): T | null {
  if (!storage) return null
  try {
    const raw = storage.getItem(key)
    return raw ? (JSON.parse(raw) as T) : null
  } catch {
    return null
  }
}

function writeStoredJson(storage: StorageLike | null, key: string, value: unknown): void {
  if (!storage) return
  try {
    storage.setItem(key, JSON.stringify(value))
  } catch {
    // ignore storage quota / privacy errors; UI still works in-memory
  }
}

function profileKey(workspacePath?: string | null): string {
  return `${PROFILE_KEY_PREFIX}${workspaceStorageKey(workspacePath)}`
}

function proposalsKey(workspacePath?: string | null): string {
  return `${PROPOSALS_KEY_PREFIX}${workspaceStorageKey(workspacePath)}`
}

export function createResidentCeoClient(
  transport: HttpTransport | null | undefined,
  options: ResidentCeoClientOptions = {},
): ResidentCeoClient {
  const storage = options.storage === undefined ? defaultStorage() : options.storage
  const now = options.now ?? (() => Date.now())

  const readLocalProfile = (workspacePath?: string | null): ResidentCeoProfile => {
    const stored = readStoredJson<unknown>(storage, profileKey(workspacePath))
    const normalized = stored ? normalizeResidentCeoProfile(stored, workspacePath) : defaultResidentCeoProfile(workspacePath)
    return { ...normalized, source: "local-fallback" }
  }

  const writeLocalProfile = (profile: ResidentCeoProfile): ResidentCeoProfile => {
    const next: ResidentCeoProfile = { ...profile, source: "local-fallback" }
    writeStoredJson(storage, profileKey(next.workspacePath), next)
    return next
  }

  const readLocalProposals = (workspacePath?: string | null): ResidentCeoProposal[] => {
    const stored = readStoredJson<unknown>(storage, proposalsKey(workspacePath))
    return normalizeResidentCeoProposalList(stored).proposals
  }

  const writeLocalProposals = (workspacePath: string | null | undefined, proposals: ResidentCeoProposal[]): void => {
    writeStoredJson(storage, proposalsKey(workspacePath), { proposals })
  }

  const request = async <T>(method: "GET" | "POST", path: string, body?: Record<string, unknown>): Promise<T> => {
    if (!transport) throw new TypeError("Resident CEO transport unavailable")
    return transport.request<T>(method, path, body)
  }

  const getProfile = async (workspacePath?: string | null): Promise<ResidentCeoProfile> => {
    try {
      const raw = await request<unknown>("GET", `/harness/resident-ceo/profile${buildQuery({ workspacePath })}`)
      const envelope = raw && typeof raw === "object" && "profile" in (raw as Record<string, unknown>)
        ? (raw as Record<string, unknown>).profile
        : raw
      const profile = normalizeResidentCeoProfile(envelope, workspacePath)
      writeStoredJson(storage, profileKey(workspacePath), { ...profile, source: undefined })
      return profile
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      return readLocalProfile(workspacePath)
    }
  }

  const saveProfile = async (input: ResidentCeoPolicyInput): Promise<ResidentCeoProfile> => {
    const payload = {
      workspacePath: input.workspacePath ?? null,
      policy: normalizePolicyMode(input.policy),
      trustedSenders: input.trustedSenders,
    }
    try {
      const raw = await request<unknown>("POST", "/harness/resident-ceo/profile", payload)
      const envelope = raw && typeof raw === "object" && "profile" in (raw as Record<string, unknown>)
        ? (raw as Record<string, unknown>).profile
        : raw
      const hasPolicyFields = Boolean(envelope && typeof envelope === "object" && ("policy" in (envelope as Record<string, unknown>) || "trustedSenders" in (envelope as Record<string, unknown>)))
      const profile = normalizeResidentCeoProfile(hasPolicyFields ? envelope : payload, input.workspacePath)
      writeStoredJson(storage, profileKey(input.workspacePath), { ...profile, source: undefined })
      return profile
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      const current = readLocalProfile(input.workspacePath)
      return writeLocalProfile({
        ...current,
        policy: payload.policy,
        trustedSenders: payload.trustedSenders.map(normalizeTrustedSender).filter(Boolean) as TrustedSender[],
      })
    }
  }

  const resetSession = async (workspacePath?: string | null): Promise<ResidentCeoProfile> => {
    try {
      const raw = await request<unknown>("POST", "/harness/resident-ceo/reset", { workspacePath: workspacePath ?? null })
      const envelope = raw && typeof raw === "object" && "profile" in (raw as Record<string, unknown>)
        ? (raw as Record<string, unknown>).profile
        : raw
      const hasProfileFields = Boolean(envelope && typeof envelope === "object" && ("policy" in (envelope as Record<string, unknown>) || "status" in (envelope as Record<string, unknown>)))
      const profile = hasProfileFields
        ? normalizeResidentCeoProfile(envelope, workspacePath)
        : { ...readLocalProfile(workspacePath), sessionId: null, status: "sleeping", lastWakeReceipt: { atEpochMs: now(), trigger: "manual_reset", summary: null } }
      writeStoredJson(storage, profileKey(workspacePath), { ...profile, source: undefined })
      return { ...profile, source: "server" }
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      const current = readLocalProfile(workspacePath)
      return writeLocalProfile({
        ...current,
        sessionId: null,
        status: "sleeping",
        lastWakeReceipt: { atEpochMs: now(), trigger: "manual_reset", summary: null },
      })
    }
  }

  const listProposals = async (workspacePath?: string | null): Promise<ResidentCeoProposalList> => {
    try {
      const raw = await request<unknown>("GET", `/harness/resident-ceo/proposals${buildQuery({ workspacePath })}`)
      return normalizeResidentCeoProposalList(raw)
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      return { proposals: readLocalProposals(workspacePath), truncated: false }
    }
  }

  const approveProposal = async (proposalId: string, input: ResidentCeoApproveInput = {}): Promise<ResidentCeoProposal | null> => {
    const id = proposalId.trim()
    if (!id) throw new Error("proposalId is required")
    const body: Record<string, unknown> = { workspacePath: input.workspacePath ?? null }
    if (input.targetNodeId?.trim()) body.targetNodeId = input.targetNodeId.trim()
    if (input.agentId?.trim()) body.agentId = input.agentId.trim()
    try {
      const raw = await request<unknown>("POST", `/harness/resident-ceo/proposals/${enc(id)}/approve`, body)
      const envelope = raw && typeof raw === "object" && "proposal" in (raw as Record<string, unknown>)
        ? (raw as Record<string, unknown>).proposal
        : raw
      return normalizeResidentCeoProposal(envelope) ?? normalizeResidentCeoProposal({ proposalId: id, status: "APPROVED" })
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      const proposals = readLocalProposals(input.workspacePath)
      let updated: ResidentCeoProposal | null = null
      const next = proposals.map((proposal) => {
        if (proposal.proposalId !== id) return proposal
        updated = {
          ...proposal,
          status: "APPROVED",
          updatedAtEpochMs: now(),
          targetNodeId: input.targetNodeId?.trim() || proposal.targetNodeId,
          agentId: input.agentId?.trim() || proposal.agentId,
        }
        return updated
      })
      if (updated) writeLocalProposals(input.workspacePath, next)
      return updated
    }
  }

  const rejectProposal = async (proposalId: string, reason: string, workspacePath?: string | null): Promise<ResidentCeoProposal | null> => {
    const id = proposalId.trim()
    const cleanedReason = (reason || "").trim()
    if (!id) throw new Error("proposalId is required")
    if (!cleanedReason) throw new Error("Rejection reason is required")
    try {
      const raw = await request<unknown>("POST", `/harness/resident-ceo/proposals/${enc(id)}/reject`, {
        workspacePath: workspacePath ?? null,
        reason: cleanedReason,
      })
      const envelope = raw && typeof raw === "object" && "proposal" in (raw as Record<string, unknown>)
        ? (raw as Record<string, unknown>).proposal
        : raw
      return normalizeResidentCeoProposal(envelope) ?? normalizeResidentCeoProposal({ proposalId: id, status: "REJECTED", reason: cleanedReason })
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      const proposals = readLocalProposals(workspacePath)
      let updated: ResidentCeoProposal | null = null
      const next = proposals.map((proposal) => {
        if (proposal.proposalId !== id) return proposal
        updated = { ...proposal, status: "REJECTED", reason: cleanedReason, updatedAtEpochMs: now() }
        return updated
      })
      if (updated) writeLocalProposals(workspacePath, next)
      return updated
    }
  }

  const trustSender = async (input: {
    workspacePath?: string | null
    senderId: string
    displayName?: string | null
    trustLevel?: TrustedSenderLevel
  }): Promise<ResidentCeoProfile> => {
    const senderId = input.senderId.trim()
    if (!senderId) throw new Error("senderId is required")
    const entry: TrustedSender = {
      senderId,
      displayName: input.displayName ?? null,
      trustLevel: normalizeTrustLevel(input.trustLevel ?? "auto-delegate"),
    }
    const profile = await getProfile(input.workspacePath)
    const merged = profile.trustedSenders.filter((item) => item.senderId !== senderId)
    merged.push(entry)
    return saveProfile({ workspacePath: input.workspacePath, policy: profile.policy, trustedSenders: merged })
  }

  return { getProfile, saveProfile, resetSession, listProposals, approveProposal, rejectProposal, trustSender }
}
