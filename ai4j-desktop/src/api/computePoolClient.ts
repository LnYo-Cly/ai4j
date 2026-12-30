import type { AutoClaimStatus, ProjectChannelRef, RuntimeInstanceItem, RuntimePoolSummary } from "../runtimeTypes"
import type { HttpTransport } from "./http"

export type ComputePoolTransport = HttpTransport

const CANONICAL_SDK_PROTOCOLS = new Set(["chat", "responses", "messages", "gemini"])

export function normalizeSdkProtocol(raw?: string | null): string {
  const norm = (raw || "").trim().toLowerCase()
  if (!norm || norm === "chat_completions" || norm === "chat-completions" || norm === "openai_chat") return "chat"
  if (norm === "anthropic") return "messages"
  return CANONICAL_SDK_PROTOCOLS.has(norm) ? norm : "chat"
}

export interface PoolRuntimeUpsertInput {
  id?: string; name?: string; runtimeType?: "ai4j-sdk" | "acp" | "a2a" | string
  profileName?: string; workerWhitelist?: boolean; providerId?: string; protocol?: string
  baseUrl?: string; model?: string; models?: string[]; command?: string; args?: string[]; clientKind?: string
  poolGroup?: string; maxConcurrent?: number; weight?: number; tier?: number; enabled?: boolean
  clearRelayCredentials?: boolean; tags?: string[]; authMode?: string; isolationMode?: "isolated" | "shared" | string
  permissionMode?: "safe" | "auto" | "read-only" | string; mcpPolicy?: "inherit" | "none" | string
  apiKey?: string; token?: string; env?: Record<string, string>; secretEnv?: Record<string, string>; description?: string
}

export interface CreatePoolRuntimeInput extends PoolRuntimeUpsertInput { name: string; runtimeType: "ai4j-sdk" | "acp" | "a2a" | string }
export interface UpdatePoolRuntimeInput extends PoolRuntimeUpsertInput { id: string }
export interface AutoClaimConfigureInput { enabled?: boolean; pollIntervalMs?: number; maxConcurrent?: number; defaultPoolGroup?: string }
export type AutoClaimConfigureResponse = AutoClaimStatus | { autoClaim: AutoClaimStatus }

export interface AutoClaimTriggerResult {
  autoClaim?: AutoClaimStatus; enabled?: boolean; maxConcurrent?: number; pollIntervalMs?: number
  totalClaimed?: number; claimedCount?: number; skippedConflictCount?: number
  claimed?: number; skipped?: number; conflictSkipped?: number; results?: unknown[]
}

export interface WorkerWhitelistToggleInput {
  profileName: string; model: string; enabled: boolean
  maxConcurrent?: number; weight?: number; tier?: number; poolGroup?: string; name?: string
}

export interface WorkerWhitelistToggleResponse {
  profileName: string; model: string; enabled: boolean; removed?: boolean
  runtime?: RuntimeInstanceItem | null; whitelistActive: boolean; whitelistCount: number; runtimePool?: RuntimePoolSummary
}

export interface RuntimePoolPolicyInput { machineMaxConcurrent?: number; allowedProfiles?: string[]; allowedChannels?: ProjectChannelRef[] }

export interface RuntimePoolPolicyResponse {
  machineMaxConcurrent: number; machineActiveWorkers: number; machineQueuedWorkers: number
  allowedProfiles: string[]; allowedChannels: ProjectChannelRef[]; restricted: boolean; runtimePool?: RuntimePoolSummary
}

export interface MemoryPolicyResponse {
  forbidGlobalMemory: boolean; workspacePath?: string; allowedProfiles?: string[]; allowedChannels?: ProjectChannelRef[]
}

export interface RuntimeProbeResponse {
  runtime: RuntimeInstanceItem
  ok?: boolean
  testedModel?: string | null
  currentModelId?: string | null
  availableModels?: string[]
  latencyMs?: number
  reply?: string
  error?: string
}

export const getRuntimePoolStatus = (client: ComputePoolTransport): Promise<RuntimePoolSummary> => client.request("GET", "/harness/runtime/pool")
export const createPoolRuntime = (client: ComputePoolTransport, input: CreatePoolRuntimeInput): Promise<{ runtime: RuntimeInstanceItem; existed?: boolean }> => client.request("POST", "/harness/runtime/create", input)
export const updatePoolRuntime = (client: ComputePoolTransport, input: UpdatePoolRuntimeInput): Promise<{ runtime: RuntimeInstanceItem }> => client.request("POST", "/harness/runtime/update", input)
export const removePoolRuntime = (client: ComputePoolTransport, id: string): Promise<{ id: string; removed: boolean }> => client.request("POST", "/harness/runtime/remove", { id })
export const probePoolRuntime = (client: ComputePoolTransport, id: string, opts?: { mode?: "discover" | "test"; model?: string | null }): Promise<RuntimeProbeResponse> => client.request("POST", "/harness/runtime/probe", { id, ...(opts?.mode ? { mode: opts.mode } : {}), ...(opts?.model ? { model: opts.model } : {}) })
export const discoverPoolRuntimeModels = (client: ComputePoolTransport, id: string): Promise<RuntimeProbeResponse> => probePoolRuntime(client, id, { mode: "discover" })
export const testPoolRuntimeConnectivity = (client: ComputePoolTransport, id: string, model?: string | null): Promise<RuntimeProbeResponse> => probePoolRuntime(client, id, { mode: "test", model })
export const resetRuntimeCircuit = (client: ComputePoolTransport, id: string): Promise<{ runtime?: RuntimeInstanceItem; reset?: boolean }> => client.request("POST", "/harness/runtime/circuit/reset", { id })
export const configureAutoClaim = (client: ComputePoolTransport, input: AutoClaimConfigureInput): Promise<AutoClaimConfigureResponse> => client.request("POST", "/harness/autoclaim/configure", input)
export const triggerAutoClaim = (client: ComputePoolTransport): Promise<AutoClaimTriggerResult> => client.request("POST", "/harness/autoclaim/trigger", {})
export const toggleWorkerWhitelist = (client: ComputePoolTransport, input: WorkerWhitelistToggleInput): Promise<WorkerWhitelistToggleResponse> => client.request("POST", "/harness/runtime/whitelist/toggle", input)
export const updateRuntimePoolPolicy = (client: ComputePoolTransport, input: RuntimePoolPolicyInput): Promise<RuntimePoolPolicyResponse> => client.request("POST", "/harness/runtime/pool/policy", input)
export const updateMemoryPolicy = (client: ComputePoolTransport, input: { forbidGlobalMemory?: boolean } = {}): Promise<MemoryPolicyResponse> => client.request("POST", "/harness/memory/policy", input)
