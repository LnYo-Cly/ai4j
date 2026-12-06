export function isIso88591(value: string): boolean {
  for (let i = 0; i < value.length; i++) {
    if (value.charCodeAt(i) > 0xff) return false
  }
  return true
}

export function buildWorkspaceHeaders(
  workspace: string,
  token?: string,
  extra: Record<string, string> = {},
): Record<string, string> {
  const headers: Record<string, string> = {
    "X-AI4J-Workspace-Utf8": encodeURIComponent(workspace),
    ...extra,
  }
  if (isIso88591(workspace)) {
    headers["X-AI4J-Workspace"] = workspace
  }
  if (token) {
    headers["Authorization"] = `Bearer ${token}`
    headers["X-AI4J-Token"] = token
  }
  return headers
}

export function loopbackFetch(
  fetchImpl: typeof fetch,
  url: string,
  init: RequestInit = {},
): Promise<Response> {
  // Explicitly disable HTTP proxy on loopback so system proxies never intercept local daemon calls.
  return fetchImpl(url, {
    ...init,
    proxy: undefined,
  } as RequestInit)
}

function summarizeNonJsonBody(text: string): string {
  const compact = text.replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim()
  if (!compact) return ""
  return compact.length > 140 ? `${compact.slice(0, 139)}…` : compact
}

export function safeParseJsonRecord(
  text: string,
): { ok: true; data: Record<string, unknown> } | { ok: false; snippet: string } {
  const trimmed = text.trim()
  if (!trimmed) {
    return { ok: true, data: {} }
  }
  try {
    const parsed = JSON.parse(trimmed) as unknown
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return { ok: true, data: parsed as Record<string, unknown> }
    }
    return { ok: true, data: { value: parsed } }
  } catch {
    return { ok: false, snippet: summarizeNonJsonBody(trimmed) }
  }
}

export function buildHttpError(status: number, text: string, statusText = ""): Error & { status?: number } {
  const parsed = safeParseJsonRecord(text)
  let msg = `HTTP ${status}`
  if (parsed.ok) {
    const errField = parsed.data.error
    const msgField = parsed.data.message
    if (typeof errField === "string" && errField.trim()) {
      msg = errField.trim()
    } else if (typeof msgField === "string" && msgField.trim()) {
      msg = msgField.trim()
    } else if (statusText.trim()) {
      msg = `HTTP ${status} ${statusText.trim()}`
    }
  } else if (parsed.snippet) {
    msg = `HTTP ${status}: ${parsed.snippet}`
  } else if (statusText.trim()) {
    msg = `HTTP ${status} ${statusText.trim()}`
  }
  const err = new Error(msg) as Error & { status?: number }
  err.status = status
  return err
}

export async function parseJsonResponse<T>(res: Response): Promise<T> {
  const text = await res.text()
  if (!res.ok) {
    throw buildHttpError(res.status, text, res.statusText)
  }
  const parsed = safeParseJsonRecord(text)
  if (!parsed.ok) {
    const err = new Error(
      `Invalid JSON response (HTTP ${res.status})${parsed.snippet ? `: ${parsed.snippet}` : ""}`,
    ) as Error & { status?: number }
    err.status = res.status
    throw err
  }
  return parsed.data as unknown as T
}

export async function extractHttpError(res: Response): Promise<Error & { status?: number }> {
  const text = await res.text().catch(() => "")
  return buildHttpError(res.status, text, res.statusText)
}
