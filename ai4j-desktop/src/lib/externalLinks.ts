import { getTauriInvoke } from "@/lib/nativeDialog"
import type { DeliverableItem } from "@/types"

const EXTERNAL_HTTP_RE = /^https?:\/\//i
const ALLOWED_MARKDOWN_CUSTOM_URL_RE =
  /^(?:mark:\/\/|cite:\/\/|kbcite:\/\/|wikilink:\/\/|wikicite:\/\/|ghref:\/\/|file:\/\/|sandbox:|computer:|attachment:|deliverable:|[a-zA-Z]:[\\/])/i
const BINARY_DELIVERABLE_EXTENSIONS = new Set([
  "docx", "doc", "pptx", "ppt", "key", "xlsx", "xls", "pdf",
  "png", "jpg", "jpeg", "webp", "gif", "zip", "tar", "gz", "7z", "rar", "mp3", "mp4", "wav", "mov",
])
const TEXT_DOWNLOADABLE_EXTENSIONS = new Set(["html", "htm", "csv", "md", "markdown", "txt", "json", "svg"])
const DELIVERABLE_KIND_BY_EXT: Record<string, DeliverableItem["kind"]> = {
  pdf: "pdf", ppt: "ppt", pptx: "ppt", key: "ppt", doc: "doc", docx: "doc",
  xls: "sheet", xlsx: "sheet", csv: "sheet", html: "html", htm: "html",
  png: "image", jpg: "image", jpeg: "image", webp: "image", gif: "image", svg: "image",
}

const pathBase = (raw: string): string => raw.replace(/\\/g, "/").split("/").pop() || raw
const normalizeComparePath = (raw: string): string =>
  (raw || "").trim().replace(/\\/g, "/").replace(/^\.\/+/, "").replace(/^\/+/, "").toLowerCase()

export const isSafeExternalUrl = (rawUrl?: string | null): boolean => Boolean(rawUrl && EXTERNAL_HTTP_RE.test(rawUrl.trim()))

export function transformMarkdownUrl(url: string, defaultTransform: (u: string) => string): string {
  const trimmed = (url || "").trim()
  if (!trimmed) return ""
  return ALLOWED_MARKDOWN_CUSTOM_URL_RE.test(trimmed) ? trimmed : defaultTransform(url)
}

export function extractRawFilePathFromUrl(rawHref: string): { path: string; download: boolean } | null {
  const trimmed = (rawHref || "").trim()
  if (!trimmed) return null
  try {
    const isRelativeRaw = trimmed.startsWith("/files/raw")
    const parsed = isRelativeRaw ? new URL(trimmed, "http://127.0.0.1") : new URL(trimmed)
    if (parsed.pathname !== "/files/raw") return null
    if (!isRelativeRaw && !["127.0.0.1", "localhost", "::1"].includes(parsed.hostname)) return null
    const filePath = (parsed.searchParams.get("path") || "").trim()
    if (!filePath) return null
    const dlRaw = (parsed.searchParams.get("download") || "").trim().toLowerCase()
    return { path: filePath, download: dlRaw === "1" || dlRaw === "true" }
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
      // Fall through to browser open
    }
  }
  const targetWin = win && typeof win === "object"
    ? (win as { open?: typeof window.open })
    : typeof window !== "undefined" ? window : undefined
  if (typeof targetWin?.open === "function") {
    targetWin.open(trimmed, "_blank", "noopener,noreferrer")
    return true
  }
  return false
}

export function suggestDownloadFileName(filePathOrTitle?: string | null, fallbackUrl?: string | null): string {
  const candidate = (filePathOrTitle || "").trim()
  if (candidate) {
    const cleaned = pathBase(candidate).replace(/[<>:"/\\|?*\u0000-\u001F]+/g, "_").trim()
    if (cleaned) return cleaned
  }
  const raw = extractRawFilePathFromUrl(fallbackUrl || "")
  return (raw?.path ? pathBase(raw.path).trim() : "") || "download"
}

export async function downloadFileUrl(
  url: string, fileName?: string, win?: unknown,
): Promise<"saved" | "cancelled" | "browser" | "failed"> {
  const trimmed = (url || "").trim()
  if (!trimmed) return "failed"
  const suggestedName = suggestDownloadFileName(fileName, trimmed)

  const invoke = getTauriInvoke(win)
  if (invoke && isSafeExternalUrl(trimmed)) {
    try {
      const savedPath = await invoke<string | null | undefined>("save_download_url", { url: trimmed, fileName: suggestedName })
      return savedPath ? "saved" : "cancelled"
    } catch (err) {
      if (/\bHTTP\s+\d{3}\b|Failed to (?:fetch|read|write)/i.test(err instanceof Error ? err.message : String(err || ""))) {
        return "failed"
      }
    }
  }

  if (typeof document !== "undefined" && typeof fetch === "function") {
    try {
      const resp = await fetch(trimmed)
      if (!resp.ok) return "failed"
      const objUrl = URL.createObjectURL(await resp.blob())
      try {
        const anchor = document.createElement("a")
        Object.assign(anchor, { href: objUrl, download: suggestedName })
        anchor.style.display = "none"
        document.body.appendChild(anchor)
        anchor.click()
        document.body.removeChild(anchor)
        return "browser"
      } finally {
        window.setTimeout(() => URL.revokeObjectURL(objUrl), 10_000)
      }
    } catch {
      // Fall through to external open
    }
  }
  return isSafeExternalUrl(trimmed) && (await openExternalUrl(trimmed, win)) ? "browser" : "failed"
}

export function extractFileExtension(filePath: string): string {
  const base = pathBase((filePath || "").split("#")[0].split("?")[0])
  const dot = base.lastIndexOf(".")
  return dot > 0 && dot < base.length - 1 ? base.slice(dot + 1).toLowerCase() : ""
}

export const isBinaryDeliverablePath = (filePath: string): boolean => BINARY_DELIVERABLE_EXTENSIONS.has(extractFileExtension(filePath))

export function isDownloadIntentLinkText(linkText: string): boolean {
  const t = (linkText || "").trim()
  if (!t) return false
  if (/下载/.test(t)) return true
  return !/^[a-zA-Z0-9_./\\-]+\.[a-zA-Z0-9]{1,10}$/.test(t) && /\bdownload\b/i.test(t)
}

export function shouldPreferDownloadForFileLink(rawHref: string, parsedPath: string, linkText: string): boolean {
  if (!isDownloadIntentLinkText(linkText)) return false
  return (
    isBinaryDeliverablePath(parsedPath) ||
    /^(?:sandbox|attachment|deliverable):/i.test((rawHref || "").trim()) ||
    TEXT_DOWNLOADABLE_EXTENSIONS.has(extractFileExtension(parsedPath))
  )
}

export function findMatchingDeliverable(filePath: string, deliverables: DeliverableItem[]): DeliverableItem | null {
  if (!filePath || !deliverables?.length) return null
  const targetNorm = normalizeComparePath(filePath)
  const targetStrippedMnt = targetNorm.replace(/^mnt\/data\//, "")
  const targetBase = targetNorm.split("/").pop() || targetNorm

  const exact = deliverables.find((item) => {
    if (!item.path) return false
    const norm = normalizeComparePath(item.path)
    return norm === targetNorm || norm === targetStrippedMnt || targetNorm.endsWith(`/${norm}`) || norm.endsWith(`/${targetNorm}`)
  })
  if (exact) return exact

  if (targetBase) {
    const byBase = deliverables.filter(
      (item) => item.path && (normalizeComparePath(item.path).split("/").pop() || "") === targetBase,
    )
    if (byBase.length === 1) return byBase[0]
  }
  return null
}

export const inferDeliverableKindFromExt = (ext: string): DeliverableItem["kind"] =>
  DELIVERABLE_KIND_BY_EXT[ext.toLowerCase()] ?? "document"

export function buildSyntheticDeliverable(filePath: string, title?: string): DeliverableItem {
  const cleanPath = (filePath || "").trim()
  const ext = extractFileExtension(cleanPath)
  return {
    id: `link-${cleanPath}`, title: (title || pathBase(cleanPath) || "Deliverable").trim(),
    path: cleanPath, kind: inferDeliverableKindFromExt(ext), extension: ext || undefined, createdAtMs: Date.now(),
  }
}
