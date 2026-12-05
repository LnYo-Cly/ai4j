export type DecisionsVendor =
  | "typesafe"
  | "decisions-http"
  | "openai-compatible"
  | "openrouter"
  | "perplexity"
  | "anthropic"
  | "google"

export type ProposalGateMode = "off" | "secondary-guard" | "auto-promote"

export interface DecisionsVendorMeta {
  code: DecisionsVendor
  defaultBaseUrl: string | null
  defaultModel: string
  chatBacked: boolean
}

export interface DecisionsVendorPreset {
  code: DecisionsVendor
  label: string
  defaultBaseUrl: string
  defaultModel: string
  requiresBaseUrl?: boolean
  badgeVariant: "emerald" | "blue" | "violet" | "amber" | "sky" | "teal" | "default"
}

export const DECISIONS_VENDOR_PRESETS: readonly DecisionsVendorPreset[] = [
  {
    code: "typesafe",
    label: "TypeSafe AI",
    defaultBaseUrl: "https://api.typesafe.ai",
    defaultModel: "jev-latest",
    badgeVariant: "emerald",
  },
  {
    code: "decisions-http",
    label: "Decisions HTTP",
    defaultBaseUrl: "",
    defaultModel: "decisions-default",
    requiresBaseUrl: true,
    badgeVariant: "teal",
  },
  {
    code: "openai-compatible",
    label: "OpenAI Compatible",
    defaultBaseUrl: "https://api.openai.com",
    defaultModel: "gpt-4o-mini",
    badgeVariant: "blue",
  },
  {
    code: "openrouter",
    label: "OpenRouter",
    defaultBaseUrl: "https://openrouter.ai/api",
    defaultModel: "openai/gpt-4o-mini",
    badgeVariant: "violet",
  },
  {
    code: "perplexity",
    label: "Perplexity",
    defaultBaseUrl: "https://api.perplexity.ai",
    defaultModel: "sonar",
    badgeVariant: "sky",
  },
  {
    code: "anthropic",
    label: "Anthropic",
    defaultBaseUrl: "https://api.anthropic.com",
    defaultModel: "claude-3-5-haiku-latest",
    badgeVariant: "amber",
  },
  {
    code: "google",
    label: "Google Gemini",
    defaultBaseUrl: "https://generativelanguage.googleapis.com",
    defaultModel: "gemini-2.5-flash",
    badgeVariant: "default",
  },
] as const

export function getDecisionsVendorPreset(vendor?: string | null): DecisionsVendorPreset {
  const normalized = (vendor || "").trim().toLowerCase().replace(/_/g, "-")
  return (
    DECISIONS_VENDOR_PRESETS.find((item) => item.code === normalized) ??
    DECISIONS_VENDOR_PRESETS[0]
  )
}

export interface DecisionsProviderItem {
  providerId: string
  name: string
  vendor: DecisionsVendor | string
  model: string
  baseUrl?: string | null
  requestTimeoutMs?: number | null
  maxRetries?: number | null
  credentialRef?: string | null
  hasSecret: boolean
  apiKeyMasked?: string | null
  enabled: boolean
  isDefault?: boolean
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  lastProbeAtEpochMs?: number | null
  lastProbeOk?: boolean | null
  lastProbeMessage?: string | null
  headers?: Record<string, string>
}

export interface DecisionsProviderSaveInput {
  providerId?: string
  name?: string
  vendor?: DecisionsVendor
  model?: string
  baseUrl?: string
  apiKey?: string
  credentialRef?: string
  requestTimeoutMs?: number
  maxRetries?: number
  enabled?: boolean
  setDefault?: boolean
  headers?: Record<string, string>
}

export interface DecisionsProbeResult {
  ok: boolean
  vendor?: string | null
  model?: string | null
  latencyMs: number
  statusCode: number
  message?: string | null
}

export interface DecisionsPointBinding {
  pointId: string
  bindingDigestPrefix?: string | null
  providerId?: string | null
}

export interface DecisionsPointQuestion {
  key: string
  type: string
  instructions?: unknown
}

export interface DecisionsPointItem {
  pointId: string
  registered: boolean
  triggerHook?: string | null
  description?: string | null
  declarationDigest?: string | null
  enabled: boolean
  bindingDigestPrefix?: string | null
  digestMatches: boolean
  bindingProviderId?: string | null
  effectiveProviderId?: string | null
  questions?: DecisionsPointQuestion[]
}

export interface DecisionsPointEvaluationRecord {
  eventId?: string
  sequence?: number
  entityId?: string
  occurredAtEpochMs?: number
  pointId?: string
  triggerHook?: string
  status?: string
  declarationDigest?: string
  bindingDigestPrefix?: string
  providerId?: string
  model?: string
  latencyMs?: number
  reason?: string
  answers?: Record<string, unknown>
}

export interface DecisionsSettings {
  defaultProviderId?: string | null
  enabledPoints: DecisionsPointBinding[]
  gateMode: ProposalGateMode
  gateProviderId?: string | null
  gateMinConfidence: number
  proposalGatePolicy?: {
    mode: ProposalGateMode
    providerId?: string | null
    minConfidence: number
  }
  updatedAtEpochMs?: number
}

export interface DecisionsSettingsUpdateInput {
  defaultProviderId?: string | null
  enabledPoints?: DecisionsPointBinding[]
  gateMode?: ProposalGateMode
  gateProviderId?: string | null
  gateMinConfidence?: number
}

export interface DecisionsProvidersResponse {
  ok?: boolean
  defaultProviderId?: string | null
  providers: DecisionsProviderItem[]
  vendors?: DecisionsVendorMeta[]
}

export interface DecisionsProviderSaveResponse {
  ok: boolean
  created?: boolean
  provider: DecisionsProviderItem
  settings: DecisionsSettings
}

export interface DecisionsProviderDeleteResponse {
  ok: boolean
  deleted: boolean
  providerId: string
  settings: DecisionsSettings
}

export interface DecisionsProviderProbeResponse {
  ok: boolean
  providerId: string
  probe: DecisionsProbeResult
  provider?: DecisionsProviderItem | null
}

export interface DecisionsPointsResponse {
  ok?: boolean
  defaultProviderId?: string | null
  points: DecisionsPointItem[]
  recentEvaluations?: DecisionsPointEvaluationRecord[]
}
