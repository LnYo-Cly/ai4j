import type {
  A2uiActionResponse,
  A2uiEnvelope,
  A2uiRpcResponse,
  A2uiSurfacesListResponse,
} from "./a2uiTypes.js"

export interface A2uiConnectionInfo {
  baseUrl: string
  workspace: string
  token?: string
}

export interface A2uiApiClient {
  listSurfaces(): Promise<A2uiSurfacesListResponse>
  postAction(envelope: A2uiEnvelope): Promise<A2uiActionResponse>
  callRpc(envelope: A2uiEnvelope): Promise<A2uiRpcResponse>
}

function loopbackFetch(url: string, init: RequestInit = {}): Promise<Response> {
  return fetch(url, {
    ...init,
    proxy: undefined,
  } as RequestInit)
}

/**
 * Authorized HTTP client for daemon `/a2ui/*` endpoints (`A2uiDaemonHandler.java`).
 */
export class HttpA2uiClient implements A2uiApiClient {
  private readonly getConnection: () => A2uiConnectionInfo | null

  constructor(options: { getConnection: () => A2uiConnectionInfo | null }) {
    this.getConnection = options.getConnection
  }

  private resolveRequest(path: string): { url: string; headers: Record<string, string> } {
    const conn = this.getConnection()
    if (!conn || !conn.baseUrl) {
      throw new Error("AI4J daemon is not connected")
    }
    const base = conn.baseUrl.replace(/\/+$/, "")
    const sep = path.includes("?") ? "&" : "?"
    const params = new URLSearchParams()
    if (conn.workspace) params.set("workspace", conn.workspace)
    const url = `${base}${path}${params.toString() ? `${sep}${params.toString()}` : ""}`
    const headers: Record<string, string> = {
      Accept: "application/json",
      "Content-Type": "application/json",
    }
    if (conn.token) {
      headers.Authorization = `Bearer ${conn.token}`
    }
    return { url, headers }
  }

  async listSurfaces(): Promise<A2uiSurfacesListResponse> {
    const { url, headers } = this.resolveRequest("/a2ui/surfaces")
    const res = await loopbackFetch(url, { method: "GET", headers })
    if (!res.ok) {
      throw new Error(`GET /a2ui/surfaces failed (${res.status})`)
    }
    const data = (await res.json()) as Partial<A2uiSurfacesListResponse>
    return {
      version: typeof data.version === "string" ? data.version : "1.0",
      surfaces: Array.isArray(data.surfaces) ? data.surfaces : [],
    }
  }

  async postAction(envelope: A2uiEnvelope): Promise<A2uiActionResponse> {
    const { url, headers } = this.resolveRequest("/a2ui/action")
    const res = await loopbackFetch(url, {
      method: "POST",
      headers,
      body: JSON.stringify(envelope),
    })
    const payload = (await res.json().catch(() => ({}))) as Partial<A2uiActionResponse> & {
      error?: string
    }
    if (!res.ok && payload.ok !== false) {
      return {
        ok: false,
        errorMessage: payload.errorMessage || payload.error || `POST /a2ui/action failed (${res.status})`,
      }
    }
    return {
      ok: Boolean(payload.ok),
      surfaceId: payload.surfaceId,
      state: payload.state,
      actionName: payload.actionName,
      dataModel: payload.dataModel,
      followupMessage: payload.followupMessage,
      errorCode: payload.errorCode,
      errorMessage: payload.errorMessage || payload.error,
    }
  }

  async callRpc(envelope: A2uiEnvelope): Promise<A2uiRpcResponse> {
    const { url, headers } = this.resolveRequest("/a2ui/rpc")
    const res = await loopbackFetch(url, {
      method: "POST",
      headers,
      body: JSON.stringify(envelope),
    })
    const payload = (await res.json().catch(() => ({}))) as Partial<A2uiRpcResponse> & {
      error?: string
    }
    if (!res.ok && payload.ok !== false) {
      return {
        ok: false,
        errorMessage: payload.errorMessage || payload.error || `POST /a2ui/rpc failed (${res.status})`,
      }
    }
    return {
      ok: Boolean(payload.ok),
      callId: payload.callId,
      surfaceId: payload.surfaceId,
      result: payload.result,
      errorCode: payload.errorCode,
      errorMessage: payload.errorMessage || payload.error,
      dataModelUpdates: payload.dataModelUpdates,
      envelope: payload.envelope,
    }
  }
}
