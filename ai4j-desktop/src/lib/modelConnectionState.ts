import type { RuntimeInstanceItem } from "@/runtimeTypes"
import type { ProviderConfigSnapshot } from "@/types"

export type ModelConnectionState = "unconfigured" | "configured_unverified" | "verified" | "failed" | "unknown"

export interface ModelProbeResult {
  status: "verified" | "failed"
  checkedAtMs?: number
  error?: string
  modelCount?: number
}

export interface ResolveModelConnectionInput {
  connected: boolean
  config: ProviderConfigSnapshot | null
  activeModel?: string | null
  probeResult?: ModelProbeResult | null
  runtimes?: RuntimeInstanceItem[]
}

const DEGRADED_HEALTH = new Set(["COOLDOWN_429", "QUOTA_EXHAUSTED", "AUTH_EXPIRED", "CIRCUIT_OPEN"])

export function hasConfiguredProvider(config: ProviderConfigSnapshot | null): boolean {
  return Boolean(config && config.configured === true)
}

export function resolveModelConnectionState(input: ResolveModelConnectionInput): ModelConnectionState {
  const { connected, config, activeModel, probeResult, runtimes = [] } = input
  if (!config) return "unknown"
  if (config.configured !== true) return "unconfigured"
  if (!connected) return "unknown"
  if (probeResult?.status === "failed") return "failed"
  if (probeResult?.status === "verified") return "verified"

  const cleanModel = (activeModel || config.model || "").trim().toLowerCase()
  const activeProfile = (config.activeProfile || "").trim().toLowerCase()
  const matchingRuntime = runtimes.find((rt) => {
    if (rt.enabled === false) return false
    const rtModel = (rt.model || "").trim().toLowerCase()
    const rtProfile = (rt.profileName || "").trim().toLowerCase()
    if (activeProfile && rtProfile && rtProfile === activeProfile && (!cleanModel || !rtModel || rtModel === cleanModel)) return true
    if (cleanModel && rtModel && rtModel === cleanModel) return true
    return Boolean(rt.builtin && rt.runtimeType === "ai4j-sdk")
  })

  if (matchingRuntime) {
    const hs = (matchingRuntime.healthState || "").trim().toUpperCase()
    if (DEGRADED_HEALTH.has(hs) || matchingRuntime.health === "blocked" || (matchingRuntime.authState || "").toLowerCase() === "expired") {
      return "failed"
    }
    const hasProbeEvidence =
      (typeof matchingRuntime.emaLatencyMs === "number" && matchingRuntime.emaLatencyMs > 0) ||
      Boolean((matchingRuntime as unknown as Record<string, unknown>).lastProbedAt)
    if (hasProbeEvidence && (hs === "HEALTHY" || matchingRuntime.health === "ready")) {
      return "verified"
    }
  }

  return "configured_unverified"
}
