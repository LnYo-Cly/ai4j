/**
 * Pure API wrappers for P2-A Compute Pool, multi-account runtime orchestration,
 * circuit breaker reset, and AutoClaim scheduling endpoints.
 */

import type {
  AutoClaimStatus,
  ProjectChannelRef,
  RuntimeInstanceItem,
  RuntimePoolSummary,
} from "../runtimeTypes"

export interface ComputePoolTransport {
  request<T>(method: string, path: string, body?: unknown): Promise<T>
}

const CANONICAL_SDK_PROTOCOLS = new Set(["chat", "responses", "messages", "gemini"])

export function normalizeSdkProtocol(raw?: string | null): string {
  const norm = (raw || "").trim().toLowerCase()
  if (!norm || norm === "chat_completions" || norm === "chat-completions" || norm === "openai_chat") return "chat"
  if (norm === "anthropic") return "messages"
  return CANONICAL_SDK_PROTOCOLS.has(norm) ? norm : "chat"
}

export interface PoolRuntimeUpsertInput {
  id?: string
  name?: string
  runtimeType?: "ai4j-sdk" | "acp" | "a2a" | string
  profileName?: string
  workerWhitelist?: boolean
  providerId?: string
  protocol?: string
  baseUrl?: string
  model?: string
  command?: string
  args?: string[]
  poolGroup?: string
  maxConcurrent?: number
  weight?: number
  tier?: number
  enabled?: boolean
  tags?: string[]
  authMode?: string
  isolationMode?: "isolated" | "shared" | string
  permissionMode?: "safe" | "auto" | "read-only" | string
  mcpPolicy?: "inherit" | "none" | string
  apiKey?: string
  token?: string
  secretEnv?: Record<string, string>
  description?: string
}

export interface CreatePoolRuntimeInput extends PoolRuntimeUpsertInput {
  name: string
  runtimeType: "ai4j-sdk" | "acp" | "a2a" | string
}

export interface UpdatePoolRuntimeInput extends PoolRuntimeUpsertInput {
  id: string
}

export interface AutoClaimConfigureInput {
  enabled?: boolean
  pollIntervalMs?: number
  maxConcurrent?: number
  defaultPoolGroup?: string
}

export type AutoClaimConfigureResponse = AutoClaimStatus | { autoClaim: AutoClaimStatus }

export interface AutoClaimTriggerResult {
  autoClaim?: AutoClaimStatus
  enabled?: boolean
  maxConcurrent?: number
  pollIntervalMs?: number
  totalClaimed?: number
  claimedCount?: number
  skippedConflictCount?: number
  claimed?: number
  skipped?: number
  conflictSkipped?: number
  results?: unknown[]
}

export function getRuntimePoolStatus(
  client: ComputePoolTransport,
): Promise<RuntimePoolSummary> {
  return client.request<RuntimePoolSummary>("GET", "/harness/runtime/pool")
}

export function createPoolRuntime(
  client: ComputePoolTransport,
  input: CreatePoolRuntimeInput,
): Promise<{ runtime: RuntimeInstanceItem }> {
  return client.request<{ runtime: RuntimeInstanceItem }>(
    "POST",
    "/harness/runtime/create",
    input,
  )
}

export function updatePoolRuntime(
  client: ComputePoolTransport,
  input: UpdatePoolRuntimeInput,
): Promise<{ runtime: RuntimeInstanceItem }> {
  return client.request<{ runtime: RuntimeInstanceItem }>(
    "POST",
    "/harness/runtime/update",
    input,
  )
}

export function removePoolRuntime(
  client: ComputePoolTransport,
  id: string,
): Promise<{ id: string; removed: boolean }> {
  return client.request<{ id: string; removed: boolean }>(
    "POST",
    "/harness/runtime/remove",
    { id },
  )
}

export function probePoolRuntime(
  client: ComputePoolTransport,
  id: string,
): Promise<{ runtime: RuntimeInstanceItem }> {
  return client.request<{ runtime: RuntimeInstanceItem }>(
    "POST",
    "/harness/runtime/probe",
    { id },
  )
}

export function resetRuntimeCircuit(
  client: ComputePoolTransport,
  id: string,
): Promise<{ runtime?: RuntimeInstanceItem; reset?: boolean }> {
  return client.request<{ runtime?: RuntimeInstanceItem; reset?: boolean }>(
    "POST",
    "/harness/runtime/circuit/reset",
    { id },
  )
}

export function configureAutoClaim(
  client: ComputePoolTransport,
  input: AutoClaimConfigureInput,
): Promise<AutoClaimConfigureResponse> {
  return client.request<AutoClaimConfigureResponse>(
    "POST",
    "/harness/autoclaim/configure",
    input,
  )
}

export function triggerAutoClaim(
  client: ComputePoolTransport,
): Promise<AutoClaimTriggerResult> {
  return client.request<AutoClaimTriggerResult>(
    "POST",
    "/harness/autoclaim/trigger",
    {},
  )
}

export interface WorkerWhitelistToggleInput {
  profileName: string
  model: string
  enabled: boolean
  maxConcurrent?: number
  weight?: number
  tier?: number
  poolGroup?: string
  name?: string
}

export interface WorkerWhitelistToggleResponse {
  profileName: string
  model: string
  enabled: boolean
  removed?: boolean
  runtime?: RuntimeInstanceItem | null
  whitelistActive: boolean
  whitelistCount: number
  runtimePool?: RuntimePoolSummary
}

export interface RuntimePoolPolicyInput {
  machineMaxConcurrent?: number
  allowedProfiles?: string[]
  allowedChannels?: ProjectChannelRef[]
}

export interface RuntimePoolPolicyResponse {
  machineMaxConcurrent: number
  machineActiveWorkers: number
  machineQueuedWorkers: number
  allowedProfiles: string[]
  allowedChannels: ProjectChannelRef[]
  restricted: boolean
  runtimePool?: RuntimePoolSummary
}

export interface MemoryPolicyResponse {
  forbidGlobalMemory: boolean
  workspacePath?: string
  allowedProfiles?: string[]
  allowedChannels?: ProjectChannelRef[]
}

export function toggleWorkerWhitelist(
  client: ComputePoolTransport,
  input: WorkerWhitelistToggleInput,
): Promise<WorkerWhitelistToggleResponse> {
  return client.request<WorkerWhitelistToggleResponse>("POST", "/harness/runtime/whitelist/toggle", input)
}

export function updateRuntimePoolPolicy(
  client: ComputePoolTransport,
  input: RuntimePoolPolicyInput,
): Promise<RuntimePoolPolicyResponse> {
  return client.request<RuntimePoolPolicyResponse>("POST", "/harness/runtime/pool/policy", input)
}

export function updateMemoryPolicy(
  client: ComputePoolTransport,
  input: { forbidGlobalMemory?: boolean } = {},
): Promise<MemoryPolicyResponse> {
  return client.request<MemoryPolicyResponse>("POST", "/harness/memory/policy", input)
}
