import type { InspectedLocalPathItem } from "../types/knowledge"

export type TauriDragDropEventName = "tauri://drag-enter" | "tauri://drag-over" | "tauri://drag-drop" | "tauri://drag-leave"
export type TauriUnlistenFn = () => void
export type TauriEventListenFn = <T = unknown>(
  event: string,
  handler: (event: TauriEventEnvelope<T>) => void,
) => Promise<TauriUnlistenFn> | TauriUnlistenFn
export type LocalAttachmentBlockType = "IMAGE" | "AUDIO" | "VIDEO" | "DOCUMENT"

export interface TauriDragPosition { x: number; y: number }
export interface TauriDragDropPayload { paths?: string[]; position?: TauriDragPosition }
export interface TauriEventEnvelope<T = unknown> { event?: string; id?: number; payload?: T }
export interface TauriDragDropHandlers {
  onDragEnter?: (payload: { paths: string[]; position?: TauriDragPosition }) => void
  onDragOver?: (payload: { position?: TauriDragPosition }) => void
  onDragDrop?: (payload: { paths: string[]; position?: TauriDragPosition }) => void
  onDragLeave?: () => void
}
export interface ClassifiedLocalPaths {
  directories: InspectedLocalPathItem[]
  supportedFiles: InspectedLocalPathItem[]
  unsupported: InspectedLocalPathItem[]
}

interface TauriEventGlobal { __TAURI__?: { event?: { listen?: TauriEventListenFn } } }

function resolveWindow(win?: unknown): TauriEventGlobal | undefined {
  if (win !== undefined) return win && typeof win === "object" ? (win as TauriEventGlobal) : undefined
  return typeof window === "undefined" ? undefined : (window as unknown as TauriEventGlobal)
}

export function getTauriEventListen(win?: unknown): TauriEventListenFn | null {
  const listen = resolveWindow(win)?.__TAURI__?.event?.listen
  return typeof listen === "function" ? listen : null
}

export const canUseTauriNativeDragDrop = (options: { isLocalTarget: boolean; win?: unknown }): boolean =>
  Boolean(options.isLocalTarget) && getTauriEventListen(options.win) !== null

function extractPayload(ev: TauriEventEnvelope<TauriDragDropPayload> | TauriDragDropPayload | undefined): {
  paths: string[]
  position?: TauriDragPosition
} {
  if (!ev || typeof ev !== "object") return { paths: [] }
  const payload = "payload" in ev && ev.payload && typeof ev.payload === "object"
    ? (ev.payload as TauriDragDropPayload)
    : (ev as TauriDragDropPayload)
  const paths = Array.isArray(payload.paths)
    ? payload.paths.filter((p): p is string => typeof p === "string").map((p) => p.trim()).filter(Boolean)
    : []
  const pos = payload.position as Record<string, unknown> | undefined
  const position = pos && typeof pos.x === "number" && typeof pos.y === "number" && Number.isFinite(pos.x) && Number.isFinite(pos.y)
    ? { x: pos.x, y: pos.y }
    : undefined
  return { paths, position }
}

export function subscribeTauriDragDrop(handlers: TauriDragDropHandlers, options?: { win?: unknown }): TauriUnlistenFn {
  const listen = getTauriEventListen(options?.win)
  if (!listen) return () => {}

  let disposed = false
  const unlisteners: TauriUnlistenFn[] = []
  const track = (fn: unknown) => {
    if (typeof fn !== "function") return
    if (disposed) (fn as TauriUnlistenFn)()
    else unlisteners.push(fn as TauriUnlistenFn)
  }

  const events: Array<[TauriDragDropEventName, (ev: TauriEventEnvelope<TauriDragDropPayload>) => void]> = [
    ["tauri://drag-enter", (ev) => handlers.onDragEnter?.(extractPayload(ev))],
    ["tauri://drag-over", (ev) => handlers.onDragOver?.({ position: extractPayload(ev).position })],
    ["tauri://drag-drop", (ev) => handlers.onDragDrop?.(extractPayload(ev))],
    ["tauri://drag-leave", () => handlers.onDragLeave?.()],
  ]

  for (const [name, cb] of events) {
    try {
      const res = listen<TauriDragDropPayload>(name, (ev) => {
        if (!disposed) cb(ev)
      })
      if (typeof res === "function") track(res)
      else if (res && typeof res.then === "function") void res.then(track).catch(() => {})
    } catch {
      // Ignore if Tauri event bridge is unavailable
    }
  }

  return () => {
    if (disposed) return
    disposed = true
    while (unlisteners.length > 0) {
      try {
        unlisteners.pop()?.()
      } catch {
        // ignore unlisten failure during teardown
      }
    }
  }
}

export function isPointInsideElement(
  position: TauriDragPosition | undefined,
  element: { getBoundingClientRect: () => { left: number; right: number; top: number; bottom: number; width: number; height: number } } | null | undefined,
  devicePixelRatio = typeof window !== "undefined" && typeof window.devicePixelRatio === "number" ? window.devicePixelRatio : 1,
): boolean {
  if (!element) return false
  const rect = element.getBoundingClientRect()
  if (rect.width <= 0 || rect.height <= 0) return false
  if (!position) return true
  const inRect = (x: number, y: number) => x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom
  return inRect(position.x, position.y) || (devicePixelRatio > 1 && inRect(position.x / devicePixelRatio, position.y / devicePixelRatio))
}

export function classifyInspectedLocalPaths(items: InspectedLocalPathItem[]): ClassifiedLocalPaths {
  const directories: InspectedLocalPathItem[] = []
  const supportedFiles: InspectedLocalPathItem[] = []
  const unsupported: InspectedLocalPathItem[] = []
  for (const item of items) {
    if (!item) continue
    if (!item.exists || !item.supported) unsupported.push(item)
    else if (item.isDir) directories.push(item)
    else supportedFiles.push(item)
  }
  return { directories, supportedFiles, unsupported }
}

const IMAGE_MIME: Record<string, string> = {
  png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", gif: "image/gif", webp: "image/webp", bmp: "image/bmp", svg: "image/svg+xml",
}
const AUDIO_MIME: Record<string, string> = { mp3: "audio/mpeg", wav: "audio/wav", ogg: "audio/ogg", m4a: "audio/mp4", flac: "audio/flac" }
const VIDEO_MIME: Record<string, string> = { mp4: "video/mp4", mov: "video/quicktime", webm: "video/webm", mkv: "video/x-matroska" }
const DOC_MIME: Record<string, string> = {
  pdf: "application/pdf", md: "text/markdown", markdown: "text/markdown", txt: "text/plain", log: "text/plain",
  csv: "text/csv", tsv: "text/tab-separated-values", json: "application/json", xml: "application/xml",
  html: "text/html", htm: "text/html", yaml: "text/yaml", yml: "text/yaml", doc: "application/msword",
  docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  xls: "application/vnd.ms-excel", xlsx: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
  ppt: "application/vnd.ms-powerpoint", pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation", rtf: "application/rtf",
}
const BLOCKED_MEDIA_REASON_RE = /exceeds|too\s+large|limit|empty|unable\s+to\s+read|unreadable|not\s+a\s+regular|permission|denied/i

const extractExt = (fileName: string): string => {
  const dot = fileName.lastIndexOf(".")
  return dot > 0 ? fileName.slice(dot + 1).toLowerCase() : ""
}

export function inferLocalBlockType(fileName: string): LocalAttachmentBlockType {
  const ext = extractExt(fileName)
  if (ext in IMAGE_MIME) return "IMAGE"
  if (ext in AUDIO_MIME) return "AUDIO"
  return ext in VIDEO_MIME ? "VIDEO" : "DOCUMENT"
}

export function inferLocalMimeType(fileName: string): string {
  const ext = extractExt(fileName)
  return IMAGE_MIME[ext] ?? AUDIO_MIME[ext] ?? VIDEO_MIME[ext] ?? DOC_MIME[ext] ?? "application/octet-stream"
}

const encodeSegments = (pathStr: string): string => pathStr.split("/").map((seg) => encodeURIComponent(seg)).join("/")

export function toLocalFileUrl(filePath: string): string {
  const trimmed = (filePath || "").trim()
  if (!trimmed || /^file:\/\//i.test(trimmed)) return trimmed
  const normalized = trimmed.replace(/\\/g, "/")
  if (normalized.startsWith("//")) {
    const rest = normalized.slice(2)
    const slashIdx = rest.indexOf("/")
    return slashIdx < 0
      ? `file://${encodeURIComponent(rest)}`
      : `file://${rest.slice(0, slashIdx)}/${encodeSegments(rest.slice(slashIdx + 1))}`
  }
  if (/^[a-zA-Z]:(?:\/|$)/.test(normalized)) {
    const rest = normalized.slice(2).replace(/^\/+/, "")
    return `file:///${normalized.slice(0, 2)}/${rest ? encodeSegments(rest) : ""}`
  }
  return `file:///${encodeSegments(normalized.replace(/^\/+/, ""))}`
}

export const isChatOnlyLocalMediaItem = (item: InspectedLocalPathItem): boolean =>
  Boolean(
    item && item.exists && !item.isDir && typeof item.sizeBytes === "number" && item.sizeBytes > 0 &&
    inferLocalBlockType(item.name) !== "DOCUMENT" && !(item.reason && BLOCKED_MEDIA_REASON_RE.test(item.reason)),
  )

export function partitionUnsupportedLocalPaths(items: InspectedLocalPathItem[]): {
  chatOnlyMedia: InspectedLocalPathItem[]
  rejected: InspectedLocalPathItem[]
} {
  const chatOnlyMedia: InspectedLocalPathItem[] = []
  const rejected: InspectedLocalPathItem[] = []
  for (const item of items) {
    if (isChatOnlyLocalMediaItem(item)) chatOnlyMedia.push(item)
    else rejected.push(item)
  }
  return { chatOnlyMedia, rejected }
}

export const buildLocalChatAttachmentBlock = (item: InspectedLocalPathItem) => ({
  type: inferLocalBlockType(item.name),
  name: item.name,
  mimeType: inferLocalMimeType(item.name),
  url: toLocalFileUrl(item.path),
  path: item.path,
  sizeBytes: item.sizeBytes,
})
