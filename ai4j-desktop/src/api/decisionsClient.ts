import type * as D from "../types/decisions"
import { normalizeBaseUrl, requestJson } from "./http"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export interface DecisionsTransportClient {
  getTarget(): { baseUrl: string; isLocal: boolean }
  getWorkspace(): string | null
  getAuthToken(): string
}

export function buildDecisionsHeaders(client: DecisionsTransportClient, hasBody: boolean): Record<string, string> {
  const headers: Record<string, string> = {}
  if (hasBody) headers["Content-Type"] = "application/json"
  const token = client.getAuthToken().trim()
  if (token) headers.Authorization = `Bearer ${token}`
  return applyWorkspaceHeaders(headers, client.getWorkspace())
}

export class DecisionsApiClient {
  private readonly fetchImpl: typeof fetch

  constructor(private readonly client: DecisionsTransportClient, fetchImpl?: typeof fetch) {
    this.fetchImpl = fetchImpl ?? ((input, init) => fetch(input, init))
  }

  private send<T>(method: "GET" | "POST", path: string, body?: unknown): Promise<T> {
    const base = normalizeBaseUrl(this.client.getTarget().baseUrl)
    const url = appendWorkspaceQuery(`${base}${path}`, this.client.getWorkspace())
    return requestJson<T>(url, {
      method,
      headers: buildDecisionsHeaders(this.client, body !== undefined),
      body,
      fetchImpl: this.fetchImpl,
      strictJson: true,
    })
  }

  listProviders = (): Promise<D.DecisionsProvidersResponse> => this.send("GET", "/harness/decisions/providers")
  saveProvider = (input: D.DecisionsProviderSaveInput): Promise<D.DecisionsProviderSaveResponse> =>
    this.send("POST", "/harness/decisions/providers/save", input)
  deleteProvider = (providerId: string): Promise<D.DecisionsProviderDeleteResponse> =>
    this.send("POST", "/harness/decisions/providers/delete", { providerId })
  probeProvider = (providerId: string): Promise<D.DecisionsProviderProbeResponse> =>
    this.send("POST", "/harness/decisions/providers/probe", { providerId })
  getSettings = (): Promise<D.DecisionsSettings> => this.send("GET", "/harness/decisions/settings")
  updateSettings = (input: D.DecisionsSettingsUpdateInput): Promise<D.DecisionsSettings> =>
    this.send("POST", "/harness/decisions/settings/update", input)
  listPoints = (): Promise<D.DecisionsPointsResponse> => this.send("GET", "/harness/decisions/points")
}

export const createDecisionsClient = (client: DecisionsTransportClient, fetchImpl?: typeof fetch): DecisionsApiClient =>
  new DecisionsApiClient(client, fetchImpl)

export interface SaveAndProbeFlowDeps {
  saveProvider: (input: D.DecisionsProviderSaveInput) => Promise<D.DecisionsProviderSaveResponse>
  probeProvider: (providerId: string) => Promise<D.DecisionsProviderProbeResponse>
  updateSettings: (input: D.DecisionsSettingsUpdateInput) => Promise<D.DecisionsSettings>
  onSaved?: (provider: D.DecisionsProviderItem) => void
  onProbeResult?: (providerId: string, probe: D.DecisionsProbeResult) => void
  onRefreshAfterSave?: () => Promise<void> | void
}

export async function runSaveAndProbeFlow(
  deps: SaveAndProbeFlowDeps,
  payload: D.DecisionsProviderSaveInput,
  probeAfterSave: boolean,
  wasDefault = false,
): Promise<{ provider: D.DecisionsProviderItem; probe: D.DecisionsProbeResult | null }> {
  let savedProvider: D.DecisionsProviderItem | null = null
  try {
    const saved = await deps.saveProvider(payload)
    savedProvider = saved.provider
    deps.onSaved?.(saved.provider)
    if (wasDefault && payload.setDefault === false) {
      await deps.updateSettings({ defaultProviderId: "" })
    }
    let probe: D.DecisionsProbeResult | null = null
    if (probeAfterSave && saved.provider?.providerId) {
      const probeRes = await deps.probeProvider(saved.provider.providerId)
      probe = probeRes.probe
      deps.onProbeResult?.(saved.provider.providerId, probeRes.probe)
    }
    return { provider: saved.provider, probe }
  } finally {
    if (savedProvider) await deps.onRefreshAfterSave?.()
  }
}
