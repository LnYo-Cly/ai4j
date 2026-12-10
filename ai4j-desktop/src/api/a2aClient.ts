import type { InboundA2aServerStatus } from "../runtimeTypes"
import type { HttpTransport } from "./http"

export type A2aHttpTransport = HttpTransport

export interface StartInboundA2aRequest {
  port?: number
  name?: string
  description?: string
  token?: string
  apiKey?: string
  authMode?: "none" | "bearer" | "api-key"
  a2uiEnabled?: boolean
  restart?: boolean
}

export const fetchInboundA2aStatus = (transport: A2aHttpTransport): Promise<InboundA2aServerStatus> =>
  transport.request("GET", "/a2a/server/status")

export const startInboundA2aServer = (
  transport: A2aHttpTransport,
  input: StartInboundA2aRequest = {},
): Promise<InboundA2aServerStatus> => transport.request("POST", "/a2a/server/start", input)

export const stopInboundA2aServer = (transport: A2aHttpTransport): Promise<InboundA2aServerStatus> =>
  transport.request("POST", "/a2a/server/stop", {})
