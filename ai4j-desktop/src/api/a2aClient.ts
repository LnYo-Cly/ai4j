import type { InboundA2aServerStatus } from "../runtimeTypes"

export interface A2aHttpTransport {
  request<T>(method: string, path: string, body?: unknown): Promise<T>
}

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

export function fetchInboundA2aStatus(
  transport: A2aHttpTransport,
): Promise<InboundA2aServerStatus> {
  return transport.request<InboundA2aServerStatus>("GET", "/a2a/server/status")
}

export function startInboundA2aServer(
  transport: A2aHttpTransport,
  input: StartInboundA2aRequest = {},
): Promise<InboundA2aServerStatus> {
  return transport.request<InboundA2aServerStatus>("POST", "/a2a/server/start", input)
}

export function stopInboundA2aServer(
  transport: A2aHttpTransport,
): Promise<InboundA2aServerStatus> {
  return transport.request<InboundA2aServerStatus>("POST", "/a2a/server/stop", {})
}
