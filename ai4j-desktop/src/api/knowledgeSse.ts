import { drainSseBuffer, extractErrorMessage } from "./http"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export interface ParsedSseFrame { eventName: string; rawData: string }

export interface SseClientTarget {
  getTarget(): { baseUrl: string; isLocal: boolean }
  getWorkspace(): string | null
  getAuthToken(): string
  getAuthMode?(): string
}

export const isStreamAbortError = (err: unknown, signal?: AbortSignal): boolean =>
  Boolean(signal?.aborted) || (typeof err === "object" && err !== null && (err as { name?: unknown }).name === "AbortError")

export function createAbortError(message = "Operation aborted"): Error {
  const err = new Error(message)
  err.name = "AbortError"
  return err
}

export function parseSseFrameBlock(frame: string): ParsedSseFrame | null {
  const first = drainSseBuffer(`${frame}\n\n`, "message").events[0]
  return first ? { eventName: first.event, rawData: first.data } : null
}

export function buildKnowledgeStreamHeaders(client: SseClientTarget): Record<string, string> {
  const token = client.getAuthToken()
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    Accept: "text/event-stream",
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
  }
  return applyWorkspaceHeaders(headers, client.getWorkspace())
}

export async function consumeSseResponseBody(
  body: ReadableStream<Uint8Array>,
  onFrame: (frame: ParsedSseFrame) => void,
  signal?: AbortSignal,
): Promise<void> {
  const reader = body.getReader()
  const decoder = new TextDecoder("utf-8")
  let buffer = ""
  const cancelReader = () => { void reader.cancel().catch(() => {}) }
  if (signal?.aborted) {
    cancelReader()
    throw createAbortError()
  }
  signal?.addEventListener("abort", cancelReader, { once: true })

  const emitChunk = (final = false) => {
    const { events, remainder } = drainSseBuffer(final && buffer.trim() ? `${buffer}\n\n` : buffer, "message")
    buffer = remainder
    for (const ev of events) onFrame({ eventName: ev.event, rawData: ev.data })
  }

  try {
    while (true) {
      if (signal?.aborted) {
        cancelReader()
        throw createAbortError()
      }
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      emitChunk()
    }
    buffer += decoder.decode()
    emitChunk(true)
  } catch (err) {
    if (isStreamAbortError(err, signal)) cancelReader()
    throw err
  } finally {
    signal?.removeEventListener("abort", cancelReader)
    try { reader.releaseLock() } catch { /* already closed */ }
  }
}

export async function runCancellableSsePost<TResult, TProgress>(
  client: SseClientTarget,
  path: string,
  opts: {
    body?: unknown; unwrapDoneResult?: boolean; cancelMessage: string; missingDoneMessage: string
    throwOnAbort?: boolean; onProgress?: (ev: TProgress) => void; signal?: AbortSignal
  },
): Promise<{ status: "completed"; data: TResult } | { status: "cancelled"; data?: TResult; message: string }> {
  const sep = path.includes("?") ? "&" : "?"
  const url = appendWorkspaceQuery(`${client.getTarget().baseUrl}${path}${sep}stream=true`, client.getWorkspace())
  let completed: TResult | null = null
  let cancelledData: TResult | undefined
  let cancelledMsg: string | null = null
  let streamError: string | null = null

  try {
    const credentials: RequestCredentials | undefined =
      !client.getAuthToken() && client.getAuthMode?.() === "cookie" && client.getTarget().isLocal ? "include" : undefined
    const res = await fetch(url, {
      method: "POST",
      headers: buildKnowledgeStreamHeaders(client),
      body: JSON.stringify(opts.body ?? {}),
      ...(credentials ? { credentials } : {}),
      signal: opts.signal,
    })
    if (!res.ok) throw new Error(extractErrorMessage(await res.text().catch(() => ""), res.status))
    if (!(res.headers.get("content-type") || "").toLowerCase().includes("text/event-stream") || !res.body) {
      const text = await res.text()
      const parsed = (text.trim() ? JSON.parse(text) : {}) as TResult & { cancelled?: boolean }
      return !opts.throwOnAbort && parsed?.cancelled
        ? { status: "cancelled", data: parsed, message: opts.cancelMessage }
        : { status: "completed", data: parsed }
    }
    await consumeSseResponseBody(
      res.body,
      ({ eventName, rawData }) => {
        try {
          const parsed = JSON.parse(rawData) as Record<string, unknown>
          const nested = parsed && typeof parsed.result === "object" && parsed.result !== null ? (parsed.result as TResult) : undefined
          if (eventName === "progress") opts.onProgress?.(parsed as unknown as TProgress)
          else if (eventName === "done") completed = opts.unwrapDoneResult && nested ? nested : (parsed as unknown as TResult)
          else if (eventName === "cancelled") {
            if (nested) cancelledData = nested
            cancelledMsg = typeof parsed.message === "string" && parsed.message.trim() ? parsed.message.trim() : opts.cancelMessage
          } else if (eventName === "error") streamError = typeof parsed.error === "string" ? parsed.error : rawData
        } catch {
          if (eventName === "error") streamError = rawData
        }
      },
      opts.signal,
    )
  } catch (err) {
    if (!opts.throwOnAbort && isStreamAbortError(err, opts.signal)) return { status: "cancelled", message: opts.cancelMessage }
    throw err
  }

  if (streamError) throw new Error(streamError)
  if (cancelledMsg !== null) return { status: "cancelled", data: cancelledData, message: cancelledMsg }
  if (!completed) {
    if (isStreamAbortError(null, opts.signal)) {
      if (opts.throwOnAbort) throw createAbortError()
      return { status: "cancelled", message: opts.cancelMessage }
    }
    throw new Error(opts.missingDoneMessage)
  }
  return { status: "completed", data: completed }
}
