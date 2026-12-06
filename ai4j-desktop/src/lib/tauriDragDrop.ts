import type { InspectedLocalPathItem } from "../types/knowledge"

export type TauriDragDropEventName =
  | "tauri://drag-enter"
  | "tauri://drag-over"
  | "tauri://drag-drop"
  | "tauri://drag-leave"

export interface TauriDragPosition {
  x: number
  y: number
}

export interface TauriDragDropPayload {
  paths?: string[]
  position?: TauriDragPosition
}

export interface TauriEventEnvelope<T = unknown> {
  event?: string
  id?: number
  payload?: T
}

export type TauriUnlistenFn = () => void

export type TauriEventListenFn = <T = unknown>(
  event: string,
  handler: (event: TauriEventEnvelope<T>) => void,
) => Promise<TauriUnlistenFn> | TauriUnlistenFn

interface TauriEventGlobal {
  __TAURI__?: {
    event?: {
      listen?: TauriEventListenFn
    }
  }
}

export interface TauriDragDropHandlers {
  onDragEnter?: (payload: { paths: string[]; position?: TauriDragPosition }) => void
  onDragOver?: (payload: { position?: TauriDragPosition }) => void
  onDragDrop?: (payload: { paths: string[]; position?: TauriDragPosition }) => void
  onDragLeave?: () => void
}

function resolveWindow(win?: unknown): TauriEventGlobal | undefined {
  if (win !== undefined) {
    return win && typeof win === "object" ? (win as TauriEventGlobal) : undefined
  }
  if (typeof window === "undefined") return undefined
  return window as unknown as TauriEventGlobal
}

export function getTauriEventListen(win?: unknown): TauriEventListenFn | null {
  const listen = resolveWindow(win)?.__TAURI__?.event?.listen
  return typeof listen === "function" ? listen : null
}

export function canUseTauriNativeDragDrop(options: {
  isLocalTarget: boolean
  win?: unknown
}): boolean {
  return Boolean(options.isLocalTarget) && getTauriEventListen(options.win) !== null
}

function normalizePaths(raw: unknown): string[] {
  if (!Array.isArray(raw)) return []
  return raw
    .filter((item): item is string => typeof item === "string")
    .map((p) => p.trim())
    .filter(Boolean)
}

function normalizePosition(raw: unknown): TauriDragPosition | undefined {
  if (!raw || typeof raw !== "object") return undefined
  const rec = raw as Record<string, unknown>
  if (typeof rec.x === "number" && typeof rec.y === "number" && Number.isFinite(rec.x) && Number.isFinite(rec.y)) {
    return { x: rec.x, y: rec.y }
  }
  return undefined
}

function extractPayload(ev: TauriEventEnvelope<TauriDragDropPayload> | TauriDragDropPayload | undefined): {
  paths: string[]
  position?: TauriDragPosition
} {
  if (!ev || typeof ev !== "object") return { paths: [] }
  const payload =
    "payload" in ev && ev.payload && typeof ev.payload === "object"
      ? (ev.payload as TauriDragDropPayload)
      : (ev as TauriDragDropPayload)
  return {
    paths: normalizePaths(payload.paths),
    position: normalizePosition(payload.position),
  }
}

/**
 * Subscribes to Tauri v2 native window drag-and-drop events via `window.__TAURI__.event.listen`
 * (`withGlobalTauri: true`) without adding extra npm runtime packages.
 * Returns a synchronous cleanup function that safely unsubscribes even if called before
 * async `listen()` promises resolve.
 */
export function subscribeTauriDragDrop(
  handlers: TauriDragDropHandlers,
  options?: { win?: unknown },
): TauriUnlistenFn {
  const listen = getTauriEventListen(options?.win)
  if (!listen) {
    return () => {}
  }

  let disposed = false
  const unlisteners: TauriUnlistenFn[] = []

  const register = (
    eventName: TauriDragDropEventName,
    callback: (ev: TauriEventEnvelope<TauriDragDropPayload>) => void,
  ) => {
    try {
      const maybePromise = listen<TauriDragDropPayload>(eventName, (ev) => {
        if (disposed) return
        callback(ev)
      })
      if (typeof maybePromise === "function") {
        if (disposed) {
          maybePromise()
        } else {
          unlisteners.push(maybePromise)
        }
      } else if (maybePromise && typeof maybePromise.then === "function") {
        void maybePromise
          .then((unlisten) => {
            if (typeof unlisten !== "function") return
            if (disposed) {
              unlisten()
            } else {
              unlisteners.push(unlisten)
            }
          })
          .catch(() => {})
      }
    } catch {
      // Ignore if Tauri event bridge is unavailable in this environment
    }
  }

  register("tauri://drag-enter", (ev) => {
    handlers.onDragEnter?.(extractPayload(ev))
  })
  register("tauri://drag-over", (ev) => {
    const { position } = extractPayload(ev)
    handlers.onDragOver?.({ position })
  })
  register("tauri://drag-drop", (ev) => {
    handlers.onDragDrop?.(extractPayload(ev))
  })
  register("tauri://drag-leave", () => {
    handlers.onDragLeave?.()
  })

  return () => {
    if (disposed) return
    disposed = true
    while (unlisteners.length > 0) {
      const fn = unlisteners.pop()
      try {
        fn?.()
      } catch {
        // ignore unlisten failure during teardown
      }
    }
  }
}

/**
 * Checks whether a Tauri drag position falls inside a target DOM element.
 * Handles both logical CSS coordinates (macOS) and physical pixel coordinates
 * (Windows WebView2 / GTK where Tauri emits `PhysicalPosition`).
 * If `position` is omitted (synthetic/test event), returns `true` when `element` exists.
 */
export function isPointInsideElement(
  position: TauriDragPosition | undefined,
  element: { getBoundingClientRect: () => { left: number; right: number; top: number; bottom: number; width: number; height: number } } | null | undefined,
  devicePixelRatio = typeof window !== "undefined" && typeof window.devicePixelRatio === "number"
    ? window.devicePixelRatio
    : 1,
): boolean {
  if (!element) return false
  const rect = element.getBoundingClientRect()
  if (rect.width <= 0 || rect.height <= 0) return false
  if (!position) return true
  const inRect = (x: number, y: number) =>
    x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom
  if (inRect(position.x, position.y)) return true
  if (devicePixelRatio > 1) {
    return inRect(position.x / devicePixelRatio, position.y / devicePixelRatio)
  }
  return false
}

export interface ClassifiedLocalPaths {
  directories: InspectedLocalPathItem[]
  supportedFiles: InspectedLocalPathItem[]
  unsupported: InspectedLocalPathItem[]
}

export function classifyInspectedLocalPaths(
  items: InspectedLocalPathItem[],
): ClassifiedLocalPaths {
  const directories: InspectedLocalPathItem[] = []
  const supportedFiles: InspectedLocalPathItem[] = []
  const unsupported: InspectedLocalPathItem[] = []

  for (const item of items) {
    if (!item || !item.exists || !item.supported) {
      if (item) unsupported.push(item)
      continue
    }
    if (item.isDir) {
      directories.push(item)
    } else {
      supportedFiles.push(item)
    }
  }

  return { directories, supportedFiles, unsupported }
}

export type LocalAttachmentBlockType = "IMAGE" | "AUDIO" | "VIDEO" | "DOCUMENT"

const IMAGE_MIME_BY_EXT: Record<string, string> = {
  png: "image/png",
  jpg: "image/jpeg",
  jpeg: "image/jpeg",
  gif: "image/gif",
  webp: "image/webp",
  bmp: "image/bmp",
  svg: "image/svg+xml",
}

const AUDIO_MIME_BY_EXT: Record<string, string> = {
  mp3: "audio/mpeg",
  wav: "audio/wav",
  ogg: "audio/ogg",
  m4a: "audio/mp4",
  flac: "audio/flac",
}

const VIDEO_MIME_BY_EXT: Record<string, string> = {
  mp4: "video/mp4",
  mov: "video/quicktime",
  webm: "video/webm",
  mkv: "video/x-matroska",
}

const DOC_MIME_BY_EXT: Record<string, string> = {
  pdf: "application/pdf",
  md: "text/markdown",
  markdown: "text/markdown",
  txt: "text/plain",
  log: "text/plain",
  csv: "text/csv",
  tsv: "text/tab-separated-values",
  json: "application/json",
  xml: "application/xml",
  html: "text/html",
  htm: "text/html",
  yaml: "text/yaml",
  yml: "text/yaml",
  doc: "application/msword",
  docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  xls: "application/vnd.ms-excel",
  xlsx: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
  ppt: "application/vnd.ms-powerpoint",
  pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
  rtf: "application/rtf",
}

const BLOCKED_LOCAL_MEDIA_REASON_RE =
  /exceeds|too\s+large|limit|empty|unable\s+to\s+read|unreadable|not\s+a\s+regular|permission|denied/i

function extractLowerExtension(fileName: string): string {
  const dot = fileName.lastIndexOf(".")
  return dot > 0 ? fileName.slice(dot + 1).toLowerCase() : ""
}

export function inferLocalBlockType(fileName: string): LocalAttachmentBlockType {
  const ext = extractLowerExtension(fileName)
  if (ext in IMAGE_MIME_BY_EXT) return "IMAGE"
  if (ext in AUDIO_MIME_BY_EXT) return "AUDIO"
  if (ext in VIDEO_MIME_BY_EXT) return "VIDEO"
  return "DOCUMENT"
}

export function inferLocalMimeType(fileName: string): string {
  const ext = extractLowerExtension(fileName)
  return (
    IMAGE_MIME_BY_EXT[ext] ??
    AUDIO_MIME_BY_EXT[ext] ??
    VIDEO_MIME_BY_EXT[ext] ??
    DOC_MIME_BY_EXT[ext] ??
    "application/octet-stream"
  )
}

/**
 * Converts a local POSIX, Windows drive, or Windows UNC path into a RFC 8089 `file://` URI
 * with proper per-segment percent-encoding so `TuiBridgeService.materializeAndFormatAttachments`
 * preserves the local path via `url=file:///...`.
 */
export function toLocalFileUrl(filePath: string): string {
  const trimmed = (filePath || "").trim()
  if (!trimmed) return ""
  if (/^file:\/\//i.test(trimmed)) return trimmed
  const normalized = trimmed.replace(/\\/g, "/")
  if (normalized.startsWith("//")) {
    const rest = normalized.slice(2)
    const slashIdx = rest.indexOf("/")
    if (slashIdx < 0) return `file://${encodeURIComponent(rest)}`
    const host = rest.slice(0, slashIdx)
    const segments = rest
      .slice(slashIdx + 1)
      .split("/")
      .map((seg) => encodeURIComponent(seg))
      .join("/")
    return `file://${host}/${segments}`
  }
  if (/^[a-zA-Z]:(?:\/|$)/.test(normalized)) {
    const drive = normalized.slice(0, 2)
    const rest = normalized.slice(2).replace(/^\/+/, "")
    if (!rest) return `file:///${drive}/`
    const encoded = rest
      .split("/")
      .map((seg) => encodeURIComponent(seg))
      .join("/")
    return `file:///${drive}/${encoded}`
  }
  const withoutLeading = normalized.replace(/^\/+/, "")
  const encoded = withoutLeading
    .split("/")
    .map((seg) => encodeURIComponent(seg))
    .join("/")
  return `file:///${encoded}`
}

export function isChatOnlyLocalMediaItem(item: InspectedLocalPathItem): boolean {
  if (!item || !item.exists || item.isDir) return false
  if (typeof item.sizeBytes !== "number" || item.sizeBytes <= 0) return false
  const blockType = inferLocalBlockType(item.name)
  if (blockType !== "IMAGE" && blockType !== "AUDIO" && blockType !== "VIDEO") return false
  if (item.reason && BLOCKED_LOCAL_MEDIA_REASON_RE.test(item.reason)) return false
  return true
}

export function partitionUnsupportedLocalPaths(items: InspectedLocalPathItem[]): {
  chatOnlyMedia: InspectedLocalPathItem[]
  rejected: InspectedLocalPathItem[]
} {
  const chatOnlyMedia: InspectedLocalPathItem[] = []
  const rejected: InspectedLocalPathItem[] = []
  for (const item of items) {
    if (isChatOnlyLocalMediaItem(item)) {
      chatOnlyMedia.push(item)
    } else {
      rejected.push(item)
    }
  }
  return { chatOnlyMedia, rejected }
}

export function buildLocalChatAttachmentBlock(item: InspectedLocalPathItem): {
  type: LocalAttachmentBlockType
  name: string
  mimeType: string
  url: string
  path: string
  sizeBytes: number
} {
  return {
    type: inferLocalBlockType(item.name),
    name: item.name,
    mimeType: inferLocalMimeType(item.name),
    url: toLocalFileUrl(item.path),
    path: item.path,
    sizeBytes: item.sizeBytes,
  }
}
