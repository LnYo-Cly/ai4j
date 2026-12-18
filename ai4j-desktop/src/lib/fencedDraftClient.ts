import { buildQuery, enc, type HttpTransport } from "@/api/http"
import { isResidentCeoFallbackError } from "@/lib/residentCeoClient"

export interface FencedDraftDiff {
  taskId: string
  patch: string
  files: string[]
  truncated: boolean
  source: "server" | "local-fallback"
}

export interface FencedDraftExport {
  taskId: string
  fileName: string
  patch: string
  source: "server" | "local-fallback"
}

export interface FencedDraftClient {
  getDiff(taskId: string, workspacePath?: string | null): Promise<FencedDraftDiff>
  exportPatch(taskId: string, workspacePath?: string | null): Promise<FencedDraftExport>
  discardDraft(taskId: string, input: { confirmed: boolean; workspacePath?: string | null }): Promise<{ discarded: boolean }>
}

function normalizePatch(raw: unknown): { patch: string; files: string[]; truncated: boolean } {
  if (typeof raw === "string") return { patch: raw, files: [], truncated: false }
  if (!raw || typeof raw !== "object") return { patch: "", files: [], truncated: false }
  const obj = raw as Record<string, unknown>
  const patch = typeof obj.patch === "string" ? obj.patch : typeof obj.diff === "string" ? obj.diff : typeof obj.content === "string" ? obj.content : ""
  const files = Array.isArray(obj.files) ? obj.files.filter((f): f is string => typeof f === "string") : []
  return { patch, files, truncated: Boolean(obj.truncated) }
}

export function defaultPatchFileName(taskId: string): string {
  const safe = taskId.trim().replace(/[^a-zA-Z0-9._-]+/g, "-").replace(/^-+|-+$/g, "") || "fenced-draft"
  return `${safe}.patch`
}

export function triggerBrowserPatchDownload(fileName: string, content: string): void {
  if (typeof document === "undefined" || !document.body) return
  try {
    const canBlob = typeof Blob !== "undefined" && typeof URL !== "undefined" && typeof URL.createObjectURL === "function"
    const url = canBlob
      ? URL.createObjectURL(new Blob([content], { type: "text/x-diff" }))
      : `data:text/plain;charset=utf-8,${encodeURIComponent(content)}`
    const anchor = document.createElement("a")
    anchor.setAttribute("href", url)
    anchor.setAttribute("download", fileName)
    anchor.style.display = "none"
    document.body.appendChild(anchor)
    anchor.click?.()
    anchor.remove?.()
    if (canBlob) setTimeout(() => URL.revokeObjectURL(url), 0)
  } catch {
    // Browser download is best-effort; caller already shows a toast/error.
  }
}

export function createFencedDraftClient(transport: HttpTransport | null | undefined): FencedDraftClient {
  const request = async <T>(method: "GET" | "POST", path: string, body?: Record<string, unknown>): Promise<T> => {
    if (!transport) throw new TypeError("Fenced draft transport unavailable")
    return transport.request<T>(method, path, body)
  }

  const getDiff = async (taskId: string, workspacePath?: string | null): Promise<FencedDraftDiff> => {
    const id = taskId.trim()
    if (!id) throw new Error("taskId is required")
    try {
      const raw = await request<unknown>("GET", `/harness/fenced-drafts/${enc(id)}/diff${buildQuery({ workspacePath })}`)
      const normalized = normalizePatch(raw)
      return { taskId: id, ...normalized, source: "server" }
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      return { taskId: id, patch: "", files: [], truncated: false, source: "local-fallback" }
    }
  }

  const exportPatch = async (taskId: string, workspacePath?: string | null): Promise<FencedDraftExport> => {
    const id = taskId.trim()
    if (!id) throw new Error("taskId is required")
    const fallbackName = defaultPatchFileName(id)
    try {
      const raw = await request<unknown>("POST", `/harness/fenced-drafts/${enc(id)}/export-patch`, { workspacePath: workspacePath ?? null })
      const normalized = normalizePatch(raw)
      const fileName = raw && typeof raw === "object" && typeof (raw as Record<string, unknown>).fileName === "string"
        ? ((raw as Record<string, unknown>).fileName as string)
        : fallbackName
      return { taskId: id, fileName: fileName || fallbackName, patch: normalized.patch, source: "server" }
    } catch (err) {
      if (!isResidentCeoFallbackError(err)) throw err
      const diff = await getDiff(id, workspacePath).catch(() => null)
      return { taskId: id, fileName: fallbackName, patch: diff?.patch ?? "", source: "local-fallback" }
    }
  }

  const discardDraft = async (taskId: string, input: { confirmed: boolean; workspacePath?: string | null }): Promise<{ discarded: boolean }> => {
    const id = taskId.trim()
    if (!id) throw new Error("taskId is required")
    if (input.confirmed !== true) throw new Error("Explicit confirmation is required before discarding a fenced draft")
    const raw = await request<unknown>("POST", `/harness/fenced-drafts/${enc(id)}/discard`, {
      confirmed: true,
      workspacePath: input.workspacePath ?? null,
    })
    const discarded = raw && typeof raw === "object" && "discarded" in (raw as Record<string, unknown>)
      ? Boolean((raw as Record<string, unknown>).discarded)
      : true
    return { discarded }
  }

  return { getDiff, exportPatch, discardDraft }
}
