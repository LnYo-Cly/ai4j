import type {
  A2uiActionResponse,
  A2uiEnvelope,
  A2uiLifecycleState,
  A2uiRpcResponse,
} from "../a2ui/types"

export interface A2uiHttpTransport {
  request<T>(method: string, path: string, body?: unknown): Promise<T>
}

export interface DaemonSurfaceRecord {
  surfaceId: string
  catalogId?: string
  rootId?: string
  title?: string
  blocking?: boolean
  state?: A2uiLifecycleState
  turnId?: string
  callId?: string
  envelope: A2uiEnvelope
}

export interface DaemonSurfacesResponse {
  version: string
  catalogIds: string[]
  surfaces: DaemonSurfaceRecord[]
}

export async function postA2uiAction(
  transport: A2uiHttpTransport,
  envelope: A2uiEnvelope,
): Promise<A2uiActionResponse> {
  return transport.request<A2uiActionResponse>("POST", "/a2ui/action", envelope)
}

export async function callA2uiAgentFunction(
  transport: A2uiHttpTransport,
  envelope: A2uiEnvelope,
): Promise<A2uiRpcResponse> {
  return transport.request<A2uiRpcResponse>("POST", "/a2ui/rpc", envelope)
}

export async function fetchA2uiSurfaces(
  transport: A2uiHttpTransport,
): Promise<DaemonSurfacesResponse> {
  return transport.request<DaemonSurfacesResponse>("GET", "/a2ui/surfaces")
}
