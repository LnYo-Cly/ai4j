import { Channel, invokeTauri, isTauriRuntime } from "@/lib/tauriBridge"
import { centerSession, requestThroughCenterSession } from "./centerSessions"
import { httpGrant } from "./centerHttpTrust"
import type { ResolvedCenterEndpoint } from "./centerClient"

export function validHubAddress(baseUrl: string): boolean {
  if (!baseUrl || baseUrl === "same-origin") return true
  try {
    const url = new URL(baseUrl)
    return ["http:", "https:"].includes(url.protocol) && !url.username && !url.password && !url.search && !url.hash
  } catch { return false }
}

export function isDiscoveryOnlyHub(baseUrl: string): boolean {
  if (!baseUrl || baseUrl === "same-origin") return false
  try {
    const { protocol, hostname, origin } = new URL(baseUrl)
    if (typeof window !== "undefined" && window.location?.origin === origin) return false
    return protocol === "http:" && hostname !== "localhost" && hostname !== "[::1]" && !/^127\.\d+\.\d+\.\d+$/.test(hostname)
  } catch { return true }
}

type StreamEvent = { type: "start"; status: number } | { type: "chunk"; data: number[] }
  | { type: "end" } | { type: "error"; message: string }

function openStream(request: Record<string, unknown>, signal?: AbortSignal | null): Promise<Response> {
  return new Promise((resolve, reject) => {
    let controller: ReadableStreamDefaultController<Uint8Array> | undefined
    let closed = false
    const finish = (error?: Error) => {
      if (closed) return
      closed = true
      signal?.removeEventListener("abort", abort)
      if (error) {
        if (controller) controller.error(error)
        else reject(error)
      } else controller?.close()
    }
    const abort = () => {
      if (closed) return
      finish(new DOMException("Subscription cancelled", "AbortError"))
      // Closing before the open receipt arrives must also stop the native reader.
      void opened.then((id) => invokeTauri("center_stream_close", { id })).catch(() => {})
    }
    const events = new Channel<StreamEvent>((event) => {
      if (closed) return
      switch (event.type) {
        case "start": {
          const body = new ReadableStream<Uint8Array>({ start(c) { controller = c }, cancel: abort })
          resolve(new Response([204, 205, 304].includes(event.status) ? null : body, { status: event.status }))
          break
        }
        case "chunk": controller?.enqueue(Uint8Array.from(event.data)); break
        case "end": finish(); break
        case "error": finish(new Error(event.message)); break
      }
    })
    const opened = invokeTauri<number>("center_stream_open", { request, events })
    signal?.addEventListener("abort", abort, { once: true })
    void opened.catch((error) => finish(new Error(String(error))))
  })
}

/** Only the Center clients' JSON requests and event stream use this adapter. */
export function centerFetch(getEndpoint: () => ResolvedCenterEndpoint): typeof fetch {
  return async (input, init = {}) => {
    const endpoint = getEndpoint()
    if (endpoint.isSameOrigin || !endpoint.origin) return globalThis.fetch(input, init)
    const url = String(input)
    const headers = new Headers(init.headers)
    const method = init.method ?? "GET"
    if (!validHubAddress(endpoint.origin) || /[?#]/.test(endpoint.basePath)
      || new URL(url).origin !== new URL(endpoint.origin).origin) throw new Error("Invalid Hub address")
    const native = isTauriRuntime()
    const trusted = native && endpoint.httpGeneration !== undefined && endpoint.httpGeneration === httpGrant(endpoint)?.generation
    if (isDiscoveryOnlyHub(endpoint.origin)) {
      const discovery = url === `${endpoint.origin}/api/auth/methods` || url === `${endpoint.apiBaseUrl}/auth/methods`
      if (!trusted && (!discovery || method !== "GET" || init.body != null || headers.has("authorization"))) {
        throw new Error("Use HTTPS, a loopback tunnel, or explicitly trust this HTTP Hub in Desktop")
      }
      if (discovery) headers.delete("x-ai4j-tenant-id")
    }
    const session = centerSession(endpoint, headers.get("x-ai4j-tenant-id") ?? undefined)
    const route = url.startsWith(endpoint.apiBaseUrl + "/") ? url.slice(endpoint.apiBaseUrl.length) : ""
    if (session && route && !headers.has("authorization") && headers.get("accept") !== "text/event-stream"
      && !/^\/auth\/(login|methods|sso\/)/.test(route)) {
      return requestThroughCenterSession(session, endpoint, route, method, headers, init)
    }
    if (!native) return globalThis.fetch(input, { ...init, headers, redirect: "error" })
    init.signal?.throwIfAborted()
    const request = { url, profileId: trusted ? endpoint.profileId : undefined, hubUrl: endpoint.origin, basePath: endpoint.basePath, method, headers: Object.fromEntries(headers), body: init.body }
    if (headers.get("accept") === "text/event-stream") return openStream(request, init.signal)
    const reply = await invokeTauri<{ status: number; body: string; binary: boolean; headers: Record<string, string> }>("center_request", { request })
      .catch((error) => { throw new Error(String(error)) })
    if (trusted && endpoint.httpGeneration !== httpGrant(endpoint)?.generation) throw new Error("Hub HTTP permission changed")
    const body = reply.binary ? Uint8Array.from(atob(reply.body), (c) => c.charCodeAt(0)) : reply.body
    return new Response([204, 205, 304].includes(reply.status) ? null : body, { status: reply.status, headers: reply.headers })
  }
}
