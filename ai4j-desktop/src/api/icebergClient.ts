import type { DeliveryCertificate } from "@/types"
import type { IcebergGlobalInboxResponse, IcebergSecretDraft } from "@/types/iceberg"
import type { HttpTransport } from "./http"

export interface IcebergDaemonTransport extends HttpTransport {
  signHarnessConsent(input: {
    submissionId: string; submissionDigest?: string; approved: boolean; rationale?: string; actor?: string
  }): Promise<{ consent: unknown }>
  completeHarnessTask(
    taskId: string,
    submissionId?: string,
    actor?: string,
  ): Promise<{ task: unknown; deliveryCertificate: DeliveryCertificate }>
  transitionHarnessTask(taskId: string, status: string, reason?: string): Promise<{ task: unknown }>
  createRuntimeInstance(input: {
    id?: string; name: string; runtimeType: "ai4j-sdk" | "acp" | "a2a"
    providerId?: string; model?: string; command?: string; args?: string[]
    baseUrl?: string; token?: string; apiKey?: string; description?: string
  }): Promise<{ runtime: unknown }>
  saveProvider?: (input: {
    id?: string; name?: string; apiHost?: string; apiKey?: string; model?: string; type?: string; protocol?: string
  }) => Promise<unknown>
}

export const HUMAN_OWNER_ACTOR = "human:owner"

export const getGlobalHarnessInbox = (
  client: Pick<IcebergDaemonTransport, "request">,
  signal?: AbortSignal,
): Promise<IcebergGlobalInboxResponse> => client.request("GET", "/harness/inbox", undefined, { signal })

export const cancelHarnessWorker = (
  client: Pick<IcebergDaemonTransport, "request">,
  input: { executionId?: string; activityId?: string; taskId?: string; reason?: string },
): Promise<Record<string, unknown>> => client.request("POST", "/harness/runtime/cancel", input)

export async function approveAndCompleteTaskAsOwner(
  client: Pick<IcebergDaemonTransport, "signHarnessConsent" | "completeHarnessTask">,
  input: { taskId: string; submissionId: string; submissionDigest?: string | null; rationale?: string },
): Promise<{ consent: unknown; task: unknown; deliveryCertificate: DeliveryCertificate }> {
  const taskId = (input.taskId || "").trim()
  const submissionId = (input.submissionId || "").trim()
  if (!taskId) throw new Error("taskId is required for owner approval")
  if (!submissionId) throw new Error("submissionId is required for content-pinned owner consent")
  const consentRes = await client.signHarnessConsent({
    submissionId,
    submissionDigest: (input.submissionDigest || "").trim() || undefined,
    approved: true,
    rationale: (input.rationale || "").trim() || "Approved by human owner",
    actor: HUMAN_OWNER_ACTOR,
  })
  const completeRes = await client.completeHarnessTask(taskId, submissionId, HUMAN_OWNER_ACTOR)
  return { consent: consentRes.consent, task: completeRes.task, deliveryCertificate: completeRes.deliveryCertificate }
}

export async function rejectTaskForRework(
  client: Pick<IcebergDaemonTransport, "signHarnessConsent" | "transitionHarnessTask">,
  input: { taskId: string; submissionId?: string | null; submissionDigest?: string | null; reason: string },
): Promise<{ task: unknown }> {
  const taskId = (input.taskId || "").trim()
  const reason = (input.reason || "").trim() || "Changes requested by human owner"
  if (!taskId) throw new Error("taskId is required for rework rejection")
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
    } catch { /* transition proceeds even if rejection consent already exists */ }
  }
  return client.transitionHarnessTask(taskId, "ACTIVE", reason)
}

export async function saveRuntimeSecretLocally(
  client: Pick<IcebergDaemonTransport, "createRuntimeInstance" | "saveProvider">,
  draft: IcebergSecretDraft,
): Promise<{ saved: boolean; target: "runtime" | "provider"; name: string }> {
  const secret = (draft.secret || "").trim()
  const name = (draft.name || "").trim()
  if (!secret) throw new Error("Secret value cannot be empty")
  if (!name) throw new Error("Credential name is required")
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
