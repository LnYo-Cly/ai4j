import type {
  DecisionsPointsResponse,
  DecisionsProbeResult,
  DecisionsProviderDeleteResponse,
  DecisionsProviderItem,
  DecisionsProviderProbeResponse,
  DecisionsProviderSaveInput,
  DecisionsProviderSaveResponse,
  DecisionsProvidersResponse,
  DecisionsSettings,
  DecisionsSettingsUpdateInput,
} from "../types/decisions"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export interface DecisionsTransportClient {
  getTarget(): { baseUrl: string; isLocal: boolean }
  getWorkspace(): string | null
  getAuthToken(): string
}

function parseDecisionsError(raw: string, status: number): string {
  const trimmed = raw.trim()
  if (!trimmed) return `HTTP ${status}`
  try {
    const parsed = JSON.parse(trimmed) as { error?: unknown; message?: unknown }
    if (typeof parsed.error === "string" && parsed.error.trim()) {
      return parsed.error.trim()
    }
    if (typeof parsed.message === "string" && parsed.message.trim()) {
      return parsed.message.trim()
    }
  } catch {
    // keep raw response text
  }
  return trimmed.slice(0, 240)
}

export function buildDecisionsHeaders(
  client: DecisionsTransportClient,
  hasBody: boolean,
): Record<string, string> {
  const headers: Record<string, string> = {}
  if (hasBody) {
    headers["Content-Type"] = "application/json"
  }
  const token = client.getAuthToken().trim()
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  return applyWorkspaceHeaders(headers, client.getWorkspace())
}

/**
 * Modular HTTP client for Harness Decisions endpoints (`/harness/decisions/*`).
 *
 * Strictly propagates `client.getAuthToken()` and Unicode-safe workspace headers
 * (`applyWorkspaceHeaders` + `appendWorkspaceQuery`) without growing `client.ts`.
 */
export class DecisionsApiClient {
  private readonly fetchImpl: typeof fetch

  constructor(
    private readonly client: DecisionsTransportClient,
    fetchImpl?: typeof fetch,
  ) {
    this.fetchImpl = fetchImpl ?? ((input, init) => fetch(input, init))
  }

  private async send<T>(method: "GET" | "POST", path: string, body?: unknown): Promise<T> {
    const { baseUrl } = this.client.getTarget()
    const normalizedBase = (baseUrl || "/api").replace(/\/+$/, "")
    const url = appendWorkspaceQuery(`${normalizedBase}${path}`, this.client.getWorkspace())
    const hasBody = body !== undefined
    const res = await this.fetchImpl(url, {
      method,
      headers: buildDecisionsHeaders(this.client, hasBody),
      body: hasBody ? JSON.stringify(body) : undefined,
    })
    const raw = await res.text()
    let parsed: Record<string, unknown> = {}
    if (raw.trim()) {
      try {
        parsed = JSON.parse(raw) as Record<string, unknown>
      } catch {
        if (!res.ok) {
          throw new Error(parseDecisionsError(raw, res.status))
        }
        throw new Error(`Invalid JSON response (HTTP ${res.status})`)
      }
    }
    if (!res.ok) {
      throw new Error(parseDecisionsError(raw, res.status))
    }
    return parsed as unknown as T
  }

  listProviders(): Promise<DecisionsProvidersResponse> {
    return this.send<DecisionsProvidersResponse>("GET", "/harness/decisions/providers")
  }

  saveProvider(input: DecisionsProviderSaveInput): Promise<DecisionsProviderSaveResponse> {
    return this.send<DecisionsProviderSaveResponse>("POST", "/harness/decisions/providers/save", input)
  }

  deleteProvider(providerId: string): Promise<DecisionsProviderDeleteResponse> {
    return this.send<DecisionsProviderDeleteResponse>("POST", "/harness/decisions/providers/delete", {
      providerId,
    })
  }

  probeProvider(providerId: string): Promise<DecisionsProviderProbeResponse> {
    return this.send<DecisionsProviderProbeResponse>("POST", "/harness/decisions/providers/probe", {
      providerId,
    })
  }

  getSettings(): Promise<DecisionsSettings> {
    return this.send<DecisionsSettings>("GET", "/harness/decisions/settings")
  }

  updateSettings(input: DecisionsSettingsUpdateInput): Promise<DecisionsSettings> {
    return this.send<DecisionsSettings>("POST", "/harness/decisions/settings/update", input)
  }

  listPoints(): Promise<DecisionsPointsResponse> {
    return this.send<DecisionsPointsResponse>("GET", "/harness/decisions/points")
  }
}

export function createDecisionsClient(
  client: DecisionsTransportClient,
  fetchImpl?: typeof fetch,
): DecisionsApiClient {
  return new DecisionsApiClient(client, fetchImpl)
}

export interface SaveAndProbeFlowDeps {
  saveProvider: (input: DecisionsProviderSaveInput) => Promise<DecisionsProviderSaveResponse>
  probeProvider: (providerId: string) => Promise<DecisionsProviderProbeResponse>
  updateSettings: (input: DecisionsSettingsUpdateInput) => Promise<DecisionsSettings>
  onSaved?: (provider: DecisionsProviderItem) => void
  onProbeResult?: (providerId: string, probe: DecisionsProbeResult) => void
  onRefreshAfterSave?: () => Promise<void> | void
}

/**
 * Persists a Decisions Provider, binds the server-assigned provider immediately (preventing
 * duplicate registration on retry if probing fails or throws), optionally updates default
 * status / runs live probe, and always refreshes panel state once a save succeeded.
 */
export async function runSaveAndProbeFlow(
  deps: SaveAndProbeFlowDeps,
  payload: DecisionsProviderSaveInput,
  probeAfterSave: boolean,
  wasDefault = false,
): Promise<{ provider: DecisionsProviderItem; probe: DecisionsProbeResult | null }> {
  let savedProvider: DecisionsProviderItem | null = null
  try {
    const saved = await deps.saveProvider(payload)
    savedProvider = saved.provider
    deps.onSaved?.(saved.provider)
    if (wasDefault && payload.setDefault === false) {
      await deps.updateSettings({ defaultProviderId: "" })
    }
    let probe: DecisionsProbeResult | null = null
    if (probeAfterSave && saved.provider?.providerId) {
      const probeRes = await deps.probeProvider(saved.provider.providerId)
      probe = probeRes.probe
      deps.onProbeResult?.(saved.provider.providerId, probeRes.probe)
    }
    return { provider: saved.provider, probe }
  } finally {
    if (savedProvider) {
      await deps.onRefreshAfterSave?.()
    }
  }
}
