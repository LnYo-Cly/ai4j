import type { KnowledgeHttpConnection } from "./knowledgeClient.js"
import type { Ai4jBackendClient, HarnessOverviewPayload } from "./types.js"

export const DECISIONS_VENDORS = [
  "typesafe", "decisions-http", "openai-compatible", "openrouter", "perplexity", "anthropic", "google",
] as const
export type DecisionsVendorCode = (typeof DECISIONS_VENDORS)[number]

export const PROPOSAL_GATE_MODES = ["off", "secondary-guard", "auto-promote"] as const
export type ProposalGateModeCode = (typeof PROPOSAL_GATE_MODES)[number]

export interface DecisionsVendorInfo {
  code: DecisionsVendorCode | string
  defaultBaseUrl?: string | null
  defaultModel?: string | null
  chatBacked: boolean
}

export interface DecisionsProviderView {
  providerId: string
  name?: string | null
  vendor: DecisionsVendorCode | string
  model?: string | null
  baseUrl?: string | null
  requestTimeoutMs?: number | null
  maxRetries?: number | null
  credentialRef?: string | null
  hasSecret: boolean
  apiKeyMasked?: string | null
  enabled: boolean
  isDefault: boolean
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  lastProbeAtEpochMs?: number | null
  lastProbeOk?: boolean | null
  lastProbeMessage?: string | null
  headers?: Record<string, string>
}

export interface DecisionPointBindingView {
  pointId: string
  bindingDigestPrefix?: string | null
  providerId?: string | null
}

export interface ProposalGatePolicyView {
  mode: ProposalGateModeCode | string
  providerId?: string | null
  minConfidence: number
}

export interface DecisionsSettingsView {
  ok?: boolean
  defaultProviderId?: string | null
  enabledPoints: DecisionPointBindingView[]
  gateMode: ProposalGateModeCode | string
  gateProviderId?: string | null
  gateMinConfidence: number
  proposalGatePolicy: ProposalGatePolicyView
  updatedAtEpochMs?: number
}

export interface AdvisoryDecisionPointView {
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
  questions?: Array<{ key: string; type: string; instructions?: string | null }>
}

export interface DecisionPointEvaluationView {
  eventId?: string
  sequence?: number
  entityId?: string
  occurredAtEpochMs?: number
  pointId?: string
  providerId?: string
  [key: string]: unknown
}

export interface DecisionsProviderListResponse {
  ok: boolean
  defaultProviderId?: string | null
  providers: DecisionsProviderView[]
  vendors: DecisionsVendorInfo[]
}

export interface SaveDecisionsProviderRequest {
  providerId?: string
  name?: string
  vendor?: DecisionsVendorCode | string
  model?: string
  baseUrl?: string
  requestTimeoutMs?: number
  maxRetries?: number
  credentialRef?: string | null
  enabled?: boolean
  setDefault?: boolean
  headers?: Record<string, string>
}

export interface SaveDecisionsProviderResponse { ok: boolean; created: boolean; provider: DecisionsProviderView; settings: DecisionsSettingsView }
export interface DeleteDecisionsProviderResponse { ok: boolean; deleted: boolean; providerId: string; settings: DecisionsSettingsView }
export interface DecisionsProbeDetail { ok: boolean; vendor?: string | null; model?: string | null; latencyMs: number; statusCode: number; message?: string | null }
export interface ProbeDecisionsProviderResponse { ok: boolean; providerId: string; probe: DecisionsProbeDetail; provider?: DecisionsProviderView | null }

export interface UpdateDecisionsSettingsRequest {
  defaultProviderId?: string | null
  enabledPoints?: Array<string | DecisionPointBindingView>
  gateMode?: ProposalGateModeCode
  gateProviderId?: string | null
  gateMinConfidence?: number
  proposalGatePolicy?: Partial<ProposalGatePolicyView>
}

export interface DecisionsPointsResponse {
  ok: boolean
  defaultProviderId?: string | null
  points: AdvisoryDecisionPointView[]
  recentEvaluations: DecisionPointEvaluationView[]
}

export interface DecisionsApiClient {
  listProviders(): Promise<DecisionsProviderListResponse>
  saveProvider(req: SaveDecisionsProviderRequest): Promise<SaveDecisionsProviderResponse>
  deleteProvider(providerId: string): Promise<DeleteDecisionsProviderResponse>
  probeProvider(providerId: string): Promise<ProbeDecisionsProviderResponse>
  getSettings(): Promise<DecisionsSettingsView>
  updateSettings(req: UpdateDecisionsSettingsRequest): Promise<DecisionsSettingsView>
  listPoints(): Promise<DecisionsPointsResponse>
}

export interface HttpDecisionsClientOptions {
  getConnection: () => KnowledgeHttpConnection | null
  fetchImpl?: typeof fetch
}

export interface HarnessDecisionsOverviewSnapshot {
  providers: DecisionsProviderView[]
  settings: DecisionsSettingsView | null
  points: AdvisoryDecisionPointView[]
  recentEvaluations: DecisionPointEvaluationView[]
}

function isIso88591(value: string): boolean {
  for (let i = 0; i < value.length; i++) {
    if (value.charCodeAt(i) > 0xff) return false
  }
  return true
}

export class HttpDecisionsClient implements DecisionsApiClient {
  private readonly getConnection: () => KnowledgeHttpConnection | null
  private readonly fetchImpl: typeof fetch

  constructor(options: HttpDecisionsClientOptions) {
    this.getConnection = options.getConnection
    this.fetchImpl = options.fetchImpl ?? fetch
  }

  private requireConnection(): KnowledgeHttpConnection {
    const conn = this.getConnection()
    if (!conn || !conn.baseUrl) throw new Error("AI4J daemon is not connected")
    return { ...conn, baseUrl: conn.baseUrl.replace(/\/+$/, "") }
  }

  private buildHeaders(conn: KnowledgeHttpConnection, extra: Record<string, string> = {}): Record<string, string> {
    const headers: Record<string, string> = { "X-AI4J-Workspace-Utf8": encodeURIComponent(conn.workspace), ...extra }
    if (isIso88591(conn.workspace)) headers["X-AI4J-Workspace"] = conn.workspace
    if (conn.token) {
      headers["Authorization"] = `Bearer ${conn.token}`
      headers["X-AI4J-Token"] = conn.token
    }
    return headers
  }

  private async requestJson<T>(method: "GET" | "POST", path: string, body?: unknown): Promise<T> {
    const conn = this.requireConnection()
    const extra: Record<string, string> = body !== undefined ? { "Content-Type": "application/json; charset=UTF-8" } : {}
    const res = await this.fetchImpl(`${conn.baseUrl}${path}`, {
      method,
      headers: this.buildHeaders(conn, extra),
      body: body !== undefined ? JSON.stringify(body) : undefined,
      proxy: undefined,
    } as RequestInit)
    const text = await res.text()
    let parsed: Record<string, unknown> = {}
    if (text) {
      try { parsed = JSON.parse(text) as Record<string, unknown> } catch { parsed = {} }
    }
    if (!res.ok) {
      const msg = typeof parsed.error === "string" && parsed.error.trim() ? parsed.error : `HTTP ${res.status}`
      const err = new Error(msg) as Error & { status?: number }
      err.status = res.status
      throw err
    }
    return parsed as unknown as T
  }

  listProviders(): Promise<DecisionsProviderListResponse> { return this.requestJson("GET", "/harness/decisions/providers") }
  saveProvider(req: SaveDecisionsProviderRequest): Promise<SaveDecisionsProviderResponse> { return this.requestJson("POST", "/harness/decisions/providers/save", req) }
  deleteProvider(providerId: string): Promise<DeleteDecisionsProviderResponse> { return this.requestJson("POST", "/harness/decisions/providers/delete", { providerId }) }
  probeProvider(providerId: string): Promise<ProbeDecisionsProviderResponse> { return this.requestJson("POST", "/harness/decisions/providers/probe", { providerId }) }
  getSettings(): Promise<DecisionsSettingsView> { return this.requestJson("GET", "/harness/decisions/settings") }
  updateSettings(req: UpdateDecisionsSettingsRequest): Promise<DecisionsSettingsView> { return this.requestJson("POST", "/harness/decisions/settings/update", req) }
  listPoints(): Promise<DecisionsPointsResponse> { return this.requestJson("GET", "/harness/decisions/points") }
}

export function resolveDecisionsClient(
  client: Ai4jBackendClient | null | undefined,
  opts: { override?: DecisionsApiClient | null; workspace?: () => string } = {},
): DecisionsApiClient | null {
  if (opts.override) return opts.override
  if (client?.knowledgeClient?.getHttpConnection) {
    return new HttpDecisionsClient({
      getConnection: () => client.knowledgeClient!.getHttpConnection!(),
      fetchImpl: client.knowledgeClient.getFetchImpl?.(),
    })
  }
  if (client?.daemonUrl) {
    return new HttpDecisionsClient({
      getConnection: () => (client.daemonUrl ? { baseUrl: client.daemonUrl, workspace: opts.workspace?.() ?? process.cwd() } : null),
    })
  }
  return null
}

export function extractDecisionsOverviewSnapshot(overview: HarnessOverviewPayload | null | undefined): HarnessDecisionsOverviewSnapshot {
  const raw = overview as (HarnessOverviewPayload & {
    decisionsProviders?: DecisionsProviderView[]
    decisionsSettings?: DecisionsSettingsView | null
    decisionsPoints?: AdvisoryDecisionPointView[]
    recentDecisionPointEvaluations?: DecisionPointEvaluationView[]
  }) | null | undefined
  return {
    providers: Array.isArray(raw?.decisionsProviders) ? raw.decisionsProviders : [],
    settings: raw?.decisionsSettings ?? null,
    points: Array.isArray(raw?.decisionsPoints) ? raw.decisionsPoints : [],
    recentEvaluations: Array.isArray(raw?.recentDecisionPointEvaluations) ? raw.recentDecisionPointEvaluations : [],
  }
}
