import { getTauriInvoke } from "@/lib/nativeDialog"
import type { DeliverableItem } from "@/types"

const EXTERNAL_HTTP_RE = /^https?:\/\//i
const ALLOWED_MARKDOWN_CUSTOM_URL_RE =
  /^(?:mark:\/\/|cite:\/\/|kbcite:\/\/|wikilink:\/\/|wikicite:\/\/|ghref:\/\/|file:\/\/|sandbox:|computer:|attachment:|deliverable:|[a-zA-Z]:[\\/])/i

const BINARY_DELIVERABLE_EXTENSIONS = new Set([
  "docx",
  "doc",
  "pptx",
  "ppt",
  "key",
  "xlsx",
  "xls",
  "pdf",
  "png",
  "jpg",
  "jpeg",
  "webp",
  "gif",
  "zip",
  "tar",
  "gz",
  "7z",
  "rar",
  "mp3",
  "mp4",
  "wav",
  "mov",
])

export function isSafeExternalUrl(rawUrl?: string | null): boolean {
  if (!rawUrl) return false
  return EXTERNAL_HTTP_RE.test(rawUrl.trim())
}

/**
 * Preserves local/sandbox file protocols (`file://`, `sandbox:`, `computer:`, `attachment:`,
 * `deliverable:`, Windows drive paths) and internal render schemes (`mark://`, `cite://`,
 * `ghref://`) while keeping `defaultUrlTransform`'s XSS blocking for `javascript:`/`vbscript:`.
 */
export function transformMarkdownUrl(
  url: string,
  defaultTransform: (u: string) => string,
): string {
  const trimmed = (url || "").trim()
  if (!trimmed) return ""
  if (ALLOWED_MARKDOWN_CUSTOM_URL_RE.test(trimmed)) {
    return trimmed
  }
  return defaultTransform(url)
}

/**
 * Recognizes daemon raw-file URLs such as `/files/raw?path=...&download=1`
 * or `http://127.0.0.1:PORT/files/raw?path=...`.
 */
export function extractRawFilePathFromUrl(
  rawHref: string,
): { path: string; download: boolean } | null {
  const trimmed = (rawHref || "").trim()
  if (!trimmed) return null
  try {
    const isRelativeRaw = trimmed.startsWith("/files/raw")
    const parsed = isRelativeRaw
      ? new URL(trimmed, "http://127.0.0.1")
      : new URL(trimmed)
    if (parsed.pathname !== "/files/raw") return null
    if (
      !isRelativeRaw &&
      parsed.hostname !== "127.0.0.1" &&
      parsed.hostname !== "localhost" &&
      parsed.hostname !== "::1"
    ) {
      return null
    }
    const filePath = (parsed.searchParams.get("path") || "").trim()
    if (!filePath) return null
    const dlRaw = (parsed.searchParams.get("download") || "").trim().toLowerCase()
    return {
      path: filePath,
      download: dlRaw === "1" || dlRaw === "true",
    }
  } catch {
    return null
  }
}

export async function openExternalUrl(url: string, win?: unknown): Promise<boolean> {
  const trimmed = (url || "").trim()
  if (!isSafeExternalUrl(trimmed)) return false

  const invoke = getTauriInvoke(win)
  if (invoke) {
    try {
      await invoke("open_external_url", { url: trimmed })
      return true
    } catch {
      // Fall through to browser open when invoke fails
    }
  }

  const targetWin =
    win && typeof win === "object"
      ? (win as { open?: typeof window.open })
      : typeof window !== "undefined"
        ? window
        : undefined
  if (typeof targetWin?.open === "function") {
    targetWin.open(trimmed, "_blank", "noopener,noreferrer")
    return true
  }
  return false
}

export function suggestDownloadFileName(
  filePathOrTitle?: string | null,
  fallbackUrl?: string | null,
): string {
  const candidate = (filePathOrTitle || "").trim()
  if (candidate) {
    const base = candidate.replace(/\\/g, "/").split("/").pop() || candidate
    const cleaned = base.replace(/[<>:"/\\|?*\u0000-\u001F]+/g, "_").trim()
    if (cleaned) return cleaned
  }
  const raw = extractRawFilePathFromUrl(fallbackUrl || "")
  if (raw?.path) {
    const base = raw.path.replace(/\\/g, "/").split("/").pop() || raw.path
    if (base.trim()) return base.trim()
  }
  return "download"
}

export async function downloadFileUrl(
  url: string,
  fileName?: string,
  win?: unknown,
): Promise<"saved" | "cancelled" | "browser" | "failed"> {
  const trimmed = (url || "").trim()
  if (!trimmed) return "failed"
  const suggestedName = suggestDownloadFileName(fileName, trimmed)

  // In Tauri Desktop, use native Save As dialog so cross-origin loopback downloads work on macOS WKWebView & Windows WebView2
  const invoke = getTauriInvoke(win)
  if (invoke && isSafeExternalUrl(trimmed)) {
    try {
      const savedPath = await invoke<string | null | undefined>("save_download_url", {
        url: trimmed,
        fileName: suggestedName,
      })
      return savedPath ? "saved" : "cancelled"
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err || "")
      // If the native command ran and failed with an HTTP/IO error, report failure directly instead of opening a 404 URL in the browser.
      if (/\bHTTP\s+\d{3}\b|Failed to (?:fetch|read|write)/i.test(msg)) {
        return "failed"
      }
      // Fall back to blob download or system browser when running against an older Tauri shell without `save_download_url`.
    }
  }

  if (typeof document !== "undefined" && typeof fetch === "function") {
    try {
      const resp = await fetch(trimmed)
      if (!resp.ok) {
        return "failed"
      }
      const blob = await resp.blob()
      const objUrl = URL.createObjectURL(blob)
      try {
        const anchor = document.createElement("a")
        anchor.href = objUrl
        anchor.download = suggestedName
        anchor.style.display = "none"
        document.body.appendChild(anchor)
        anchor.click()
        document.body.removeChild(anchor)
        return "browser"
      } finally {
        window.setTimeout(() => URL.revokeObjectURL(objUrl), 10_000)
      }
    } catch {
      // Fall through to external open on CORS/network fetch errors
    }
  }

  if (isSafeExternalUrl(trimmed)) {
    const opened = await openExternalUrl(trimmed, win)
    return opened ? "browser" : "failed"
  }
  return "failed"
}

export function extractFileExtension(filePath: string): string {
  const normalized = (filePath || "").replace(/\\/g, "/").split("#")[0].split("?")[0]
  const base = normalized.split("/").pop() || ""
  const dot = base.lastIndexOf(".")
  if (dot <= 0 || dot >= base.length - 1) return ""
  return base.slice(dot + 1).toLowerCase()
}

export function isBinaryDeliverablePath(filePath: string): boolean {
  const ext = extractFileExtension(filePath)
  return ext.length > 0 && BINARY_DELIVERABLE_EXTENSIONS.has(ext)
}

const TEXT_DOWNLOADABLE_EXTENSIONS = new Set(["html", "htm", "csv", "md", "markdown", "txt", "json", "svg"])

/**
 * Detects explicit download-intent anchor text such as `下载《报告》` or `Download Report`
 * while avoiding false positives on source code filenames/identifiers like `download.ts` or `downloadFileUrl`.
 */
export function isDownloadIntentLinkText(linkText: string): boolean {
  const t = (linkText || "").trim()
  if (!t) return false
  if (/下载/.test(t)) return true
  if (/^[a-zA-Z0-9_./\\-]+\.[a-zA-Z0-9]{1,10}$/.test(t)) return false
  return /\bdownload\b/i.test(t)
}

export function shouldPreferDownloadForFileLink(
  rawHref: string,
  parsedPath: string,
  linkText: string,
): boolean {
  if (!isDownloadIntentLinkText(linkText)) return false
  if (isBinaryDeliverablePath(parsedPath)) return true
  if (/^(?:sandbox|attachment|deliverable):/i.test((rawHref || "").trim())) return true
  const ext = extractFileExtension(parsedPath)
  return ext.length > 0 && TEXT_DOWNLOADABLE_EXTENSIONS.has(ext)
}

function normalizeDeliverableComparePath(raw: string): string {
  return (raw || "")
    .trim()
    .replace(/\\/g, "/")
    .replace(/^\.\/+/, "")
    .replace(/^\/+/, "")
    .toLowerCase()
}

export function findMatchingDeliverable(
  filePath: string,
  deliverables: DeliverableItem[],
): DeliverableItem | null {
  if (!filePath || !deliverables || deliverables.length === 0) return null
  const targetNorm = normalizeDeliverableComparePath(filePath)
  const targetStrippedMnt = targetNorm.replace(/^mnt\/data\//, "")
  const targetBase = targetNorm.split("/").pop() || targetNorm

  for (const item of deliverables) {
    if (!item.path) continue
    const itemNorm = normalizeDeliverableComparePath(item.path)
    if (
      itemNorm === targetNorm ||
      itemNorm === targetStrippedMnt ||
      targetNorm.endsWith(`/${itemNorm}`) ||
      itemNorm.endsWith(`/${targetNorm}`)
    ) {
      return item
    }
  }

  if (targetBase) {
    const byBase = deliverables.filter(
      (item) => item.path && (normalizeDeliverableComparePath(item.path).split("/").pop() || "") === targetBase,
    )
    if (byBase.length === 1) {
      return byBase[0]
    }
  }

  return null
}

export function inferDeliverableKindFromExt(ext: string): DeliverableItem["kind"] {
  switch (ext.toLowerCase()) {
    case "pdf":
      return "pdf"
    case "ppt":
    case "pptx":
    case "key":
      return "ppt"
    case "doc":
    case "docx":
      return "doc"
    case "xls":
    case "xlsx":
    case "csv":
      return "sheet"
    case "html":
    case "htm":
      return "html"
    case "png":
    case "jpg":
    case "jpeg":
    case "webp":
    case "gif":
    case "svg":
      return "image"
    default:
      return "document"
  }
}

export function buildSyntheticDeliverable(filePath: string, title?: string): DeliverableItem {
  const cleanPath = (filePath || "").trim()
  const base = cleanPath.replace(/\\/g, "/").split("/").pop() || cleanPath
  const ext = extractFileExtension(cleanPath)
  return {
    id: `link-${cleanPath}`,
    title: (title || base || "Deliverable").trim(),
    path: cleanPath,
    kind: inferDeliverableKindFromExt(ext),
    extension: ext || undefined,
    createdAtMs: Date.now(),
  }
}
