/**
 * Shared SSE frame reader for Knowledge V1/V2/V3 streams.
 *
 * Guarantees:
 * - Handles both `\r\n\r\n` and `\n\n` frame delimiters (including CRLF split across chunk boundaries).
 * - Flushes trailing `TextDecoder` bytes on EOF.
 * - Cancels the underlying `ReadableStreamDefaultReader` immediately when `AbortSignal` fires
 *   or an abort error interrupts reading.
 */

export interface ParsedSseFrame {
  eventName: string
  rawData: string
}

export function isStreamAbortError(err: unknown, signal?: AbortSignal): boolean {
  if (signal?.aborted) return true
  return (
    typeof err === "object" &&
    err !== null &&
    (err as { name?: unknown }).name === "AbortError"
  )
}

export function createAbortError(message = "Operation aborted"): Error {
  const err = new Error(message)
  err.name = "AbortError"
  return err
}

export function parseSseFrameBlock(frame: string): ParsedSseFrame | null {
  let eventName = "message"
  const dataLines: string[] = []
  for (const line of frame.split(/\r?\n/)) {
    if (line.startsWith("event:")) {
      eventName = line.slice(6).trim()
    } else if (line.startsWith("data:")) {
      dataLines.push(line.slice(5).trim())
    }
  }
  if (dataLines.length === 0) return null
  return {
    eventName,
    rawData: dataLines.join("\n"),
  }
}

export async function consumeSseResponseBody(
  body: ReadableStream<Uint8Array>,
  onFrame: (frame: ParsedSseFrame) => void,
  signal?: AbortSignal,
): Promise<void> {
  const reader = body.getReader()
  const decoder = new TextDecoder("utf-8")
  let buffer = ""

  const cancelReader = () => {
    void reader.cancel().catch(() => {})
  }

  const onAbort = () => {
    cancelReader()
  }

  if (signal) {
    if (signal.aborted) {
      cancelReader()
      throw createAbortError()
    }
    signal.addEventListener("abort", onAbort, { once: true })
  }

  const drainBuffer = () => {
    const sepRe = /\r?\n\r?\n/
    let match = sepRe.exec(buffer)
    while (match !== null) {
      const block = buffer.slice(0, match.index)
      buffer = buffer.slice(match.index + match[0].length)
      if (block.trim()) {
        const parsed = parseSseFrameBlock(block)
        if (parsed) onFrame(parsed)
      }
      match = sepRe.exec(buffer)
    }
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
      drainBuffer()
    }
    buffer += decoder.decode()
    drainBuffer()
    if (buffer.trim()) {
      const parsed = parseSseFrameBlock(buffer)
      if (parsed) onFrame(parsed)
    }
  } catch (err) {
    if (isStreamAbortError(err, signal)) {
      cancelReader()
    }
    throw err
  } finally {
    if (signal) {
      signal.removeEventListener("abort", onAbort)
    }
    try {
      reader.releaseLock()
    } catch {
      // ignore if stream already closed/cancelled
    }
  }
}
