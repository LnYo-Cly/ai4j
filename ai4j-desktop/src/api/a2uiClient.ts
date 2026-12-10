import type { A2uiActionResponse, A2uiEnvelope, A2uiLifecycleState, A2uiRpcResponse } from "../a2ui/types"
import type { HttpTransport } from "./http"

export type A2uiHttpTransport = HttpTransport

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

export const postA2uiAction = (transport: A2uiHttpTransport, envelope: A2uiEnvelope): Promise<A2uiActionResponse> =>
  transport.request("POST", "/a2ui/action", envelope)

export const callA2uiAgentFunction = (transport: A2uiHttpTransport, envelope: A2uiEnvelope): Promise<A2uiRpcResponse> =>
  transport.request("POST", "/a2ui/rpc", envelope)

export const fetchA2uiSurfaces = (transport: A2uiHttpTransport): Promise<DaemonSurfacesResponse> =>
  transport.request("GET", "/a2ui/surfaces")
