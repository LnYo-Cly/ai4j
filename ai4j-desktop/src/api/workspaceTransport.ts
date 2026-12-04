const PRINTABLE_ASCII_RE = /^[\x20-\x7E]+$/

/**
 * Returns true when every code unit is printable ASCII (0x20-0x7E),
 * safe for legacy raw HTTP header values under the Fetch ByteString contract.
 */
export function isPrintableAscii(value: string): boolean {
  return value.length > 0 && PRINTABLE_ASCII_RE.test(value)
}

/**
 * Appends `?workspace=<utf8-encoded>` (or `&workspace=...`) when the URL does
 * not already declare a `workspace` query parameter.
 */
export function appendWorkspaceQuery(url: string, workspace?: string | null): string {
  if (!workspace || !workspace.trim()) return url
  const hashIndex = url.indexOf("#")
  const base = hashIndex >= 0 ? url.slice(0, hashIndex) : url
  const fragment = hashIndex >= 0 ? url.slice(hashIndex) : ""
  const qIndex = base.indexOf("?")
  if (qIndex >= 0) {
    const query = base.slice(qIndex + 1)
    if (/(?:^|&)workspace=/.test(query)) return url
    const sep = query.length > 0 ? "&" : ""
    return `${base}${sep}workspace=${encodeURIComponent(workspace)}${fragment}`
  }
  return `${base}?workspace=${encodeURIComponent(workspace)}${fragment}`
}

/**
 * Attaches workspace selection headers without ever putting non-ISO-8859-1
 * code points into HTTP headers (which causes Fetch/WebView to throw TypeError).
 */
export function applyWorkspaceHeaders(
  headers: Record<string, string>,
  workspace?: string | null,
): Record<string, string> {
  if (!workspace || !workspace.trim()) return headers
  headers["x-ai4j-workspace-utf8"] = encodeURIComponent(workspace)
  if (isPrintableAscii(workspace)) {
    headers["x-ai4j-workspace"] = workspace
  }
  return headers
}
