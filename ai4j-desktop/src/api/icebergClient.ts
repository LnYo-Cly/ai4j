/**
 * Pure API helpers for AI4J Studio Desktop "Iceberg" GUI control-plane endpoints.
 * Enforces real `human:owner` ContentPinnedConsent and local-only encrypted secret storage.
 */

import type { DeliveryCertificate } from "@/types"
import type {
  IcebergGlobalInboxResponse,
  IcebergSecretDraft,
  IcebergTraceResponse,
} from "@/types/iceberg"

export interface IcebergDaemonTransport {
  request<T>(method: string, path: string, body?: unknown, options?: { signal?: AbortSignal }): Promise<T>
  signHarnessConsent(input: {
    submissionId: string
    submissionDigest?: string
    approved: boolean
    rationale?: string
    actor?: string
  }): Promise<{ consent: unknown }>
  completeHarnessTask(
    taskId: string,
    submissionId?: string,
    actor?: string,
  ): Promise<{ task: unknown; deliveryCertificate: DeliveryCertificate }>
  transitionHarnessTask(taskId: string, status: string, reason?: string): Promise<{ task: unknown }>
  createRuntimeInstance(input: {
    id?: string
    name: string
    runtimeType: "ai4j-sdk" | "acp" | "a2a"
    providerId?: string
    model?: string
    command?: string
    args?: string[]
    baseUrl?: string
    token?: string
    apiKey?: string
    description?: string
  }): Promise<{ runtime: unknown }>
  saveProvider?: (input: {
    id?: string
    name?: string
    apiHost?: string
    apiKey?: string
    model?: string
    type?: string
    protocol?: string
  }) => Promise<unknown>
}

export const HUMAN_OWNER_ACTOR = "human:owner"

export function getGlobalHarnessInbox(
  client: Pick<IcebergDaemonTransport, "request">,
  signal?: AbortSignal,
): Promise<IcebergGlobalInboxResponse> {
  return client.request<IcebergGlobalInboxResponse>("GET", "/harness/inbox", undefined, { signal })
}

export function traceHarnessPath(
  client: Pick<IcebergDaemonTransport, "request">,
  query: string,
  limit = 50,
  signal?: AbortSignal,
): Promise<IcebergTraceResponse> {
  return client.request<IcebergTraceResponse>("POST", "/harness/trace", { query, limit }, { signal })
}

export function cancelHarnessWorker(
  client: Pick<IcebergDaemonTransport, "request">,
  input: { executionId?: string; activityId?: string; taskId?: string; reason?: string },
): Promise<Record<string, unknown>> {
  return client.request<Record<string, unknown>>("POST", "/harness/runtime/cancel", input)
}

/**
 * Signs explicit `human:owner` ContentPinnedConsent anchored to the exact `submissionId`
 * and `submissionDigest`, then completes the task as `human:owner` (NEVER `agent:ceo`).
 */
export async function approveAndCompleteTaskAsOwner(
  client: Pick<IcebergDaemonTransport, "signHarnessConsent" | "completeHarnessTask">,
  input: {
    taskId: string
    submissionId: string
    submissionDigest?: string | null
    rationale?: string
  },
): Promise<{ consent: unknown; task: unknown; deliveryCertificate: DeliveryCertificate }> {
  const taskId = (input.taskId || "").trim()
  const submissionId = (input.submissionId || "").trim()
  if (!taskId) {
    throw new Error("taskId is required for owner approval")
  }
  if (!submissionId) {
    throw new Error("submissionId is required for content-pinned owner consent")
  }
  const consentRes = await client.signHarnessConsent({
    submissionId,
    submissionDigest: (input.submissionDigest || "").trim() || undefined,
    approved: true,
    rationale: (input.rationale || "").trim() || "Approved by human owner",
    actor: HUMAN_OWNER_ACTOR,
  })
  const completeRes = await client.completeHarnessTask(taskId, submissionId, HUMAN_OWNER_ACTOR)
  return {
    consent: consentRes.consent,
    task: completeRes.task,
    deliveryCertificate: completeRes.deliveryCertificate,
  }
}

/**
 * Records explicit owner rejection (when a submissionId is present) and transitions
 * the task back to ACTIVE for rework with an auditable reason.
 */
export async function rejectTaskForRework(
  client: Pick<IcebergDaemonTransport, "signHarnessConsent" | "transitionHarnessTask">,
  input: {
    taskId: string
    submissionId?: string | null
    submissionDigest?: string | null
    reason: string
  },
): Promise<{ task: unknown }> {
  const taskId = (input.taskId || "").trim()
  const reason = (input.reason || "").trim() || "Changes requested by human owner"
  if (!taskId) {
    throw new Error("taskId is required for rework rejection")
  }
  const submissionId = (input.submissionId || "").trim()
  if (submissionId) {
    try {
      await client.signHarnessConsent({
        submissionId,
        submissionDigest: (input.submissionDigest || "").trim() || undefined,
        approved: false,
        rationale: reason,
        actor: HUMAN_OWNER_ACTOR,
      })
    } catch {
      // Transition still proceeds even if a previous rejection consent already exists
    }
  }
  return client.transitionHarnessTask(taskId, "ACTIVE", reason)
}

/**
 * Persists a user-supplied API key / token directly into the local daemon encrypted
 * RuntimeSecretVault or provider credential store without ever writing it to chat history or LLM context.
 */
export async function saveRuntimeSecretLocally(
  client: Pick<IcebergDaemonTransport, "createRuntimeInstance" | "saveProvider">,
  draft: IcebergSecretDraft,
): Promise<{ saved: boolean; target: "runtime" | "provider"; name: string }> {
  const secret = (draft.secret || "").trim()
  const name = (draft.name || "").trim()
  if (!secret) {
    throw new Error("Secret value cannot be empty")
  }
  if (!name) {
    throw new Error("Credential name is required")
  }
  if (draft.target === "provider" && typeof client.saveProvider === "function") {
    await client.saveProvider({
      id: (draft.providerId || name).trim(),
      name,
      apiHost: (draft.baseUrl || "").trim() || undefined,
      model: (draft.model || "").trim() || undefined,
      apiKey: secret,
    })
    return { saved: true, target: "provider", name }
  }
  await client.createRuntimeInstance({
    name,
    runtimeType: draft.runtimeType || "ai4j-sdk",
    providerId: (draft.providerId || "").trim() || undefined,
    baseUrl: (draft.baseUrl || "").trim() || undefined,
    model: (draft.model || "").trim() || undefined,
    apiKey: secret,
    token: secret,
  })
  return { saved: true, target: "runtime", name }
}
