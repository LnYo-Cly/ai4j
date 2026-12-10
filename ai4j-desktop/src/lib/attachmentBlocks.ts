import type { ChatTurn, TypedBlock } from "@/types"
import { firstString, isRecord, trimmedString } from "./toolParsers"

export type TurnAttachment = NonNullable<ChatTurn["attachments"]>[number]

const ATTACHMENT_BLOCK_RE = /<attachments\b[^>]*>([\s\S]*?)<\/attachments>/gi
const ATTACHMENT_LINE_RE = /^-\s*\[([A-Za-z0-9_-]+)\]\s+(.+)$/
const RENDERABLE_URL_RE = /^(?:data:|blob:|https?:\/\/|\/files\/raw|asset:|tauri:)/
const ATTACHMENT_TYPES = new Set<TurnAttachment["type"]>(["IMAGE", "AUDIO", "VIDEO", "DOCUMENT"])
const NON_ATTACHMENT_BLOCKS = new Set(["TEXT", "REASONING", "TOOL_CALL", "TOOL_RESULT", "CONTEXT"])

function normalizeAttachmentType(raw?: string, mimeType?: string): TurnAttachment["type"] {
  const upper = (raw || "").trim().toUpperCase() as TurnAttachment["type"]
  if (ATTACHMENT_TYPES.has(upper)) return upper
  const mime = (mimeType || "").trim().toLowerCase()
  if (mime.startsWith("image/")) return "IMAGE"
  if (mime.startsWith("audio/")) return "AUDIO"
  return mime.startsWith("video/") ? "VIDEO" : "DOCUMENT"
}

export function isRenderableAttachmentUrl(url?: string | null): boolean {
  const trimmed = trimmedString(url)
  return Boolean(trimmed) && !trimmed.startsWith("[inline data omitted") && RENDERABLE_URL_RE.test(trimmed)
}

function parseAttachmentAttributes(rest: string): { name?: string; mimeType?: string; path?: string; url?: string } {
  const matches = Array.from(rest.matchAll(/\b(name|mimeType|localPath|savedPath|path|url)=/g))
  const out: { name?: string; mimeType?: string; path?: string; url?: string } = {}
  matches.forEach((m, i) => {
    const val = rest.slice(m.index! + m[0].length, i + 1 < matches.length ? matches[i + 1].index! : rest.length).trim()
    if (!val) return
    if (m[1] === "name") out.name = val
    else if (m[1] === "mimeType") out.mimeType = val
    else if (m[1] === "url") {
      if (isRenderableAttachmentUrl(val)) out.url = val
    } else {
      out.path = out.path || val
    }
  })
  return out
}

const basenameOfPath = (filePath?: string): string | undefined =>
  filePath ? filePath.split(/[/\\]/).filter(Boolean).pop() : undefined

export function parseAttachmentMarkup(rawText: string): { cleanText: string; attachments: TurnAttachment[] } {
  if (!rawText || !/<attachments\b/i.test(rawText)) return { cleanText: rawText, attachments: [] }
  const attachments: TurnAttachment[] = []
  const cleanText = rawText
    .replace(ATTACHMENT_BLOCK_RE, (_full, inner: string) => {
      for (const rawLine of String(inner || "").split(/\r?\n/)) {
        const match = ATTACHMENT_LINE_RE.exec(rawLine.trim())
        if (!match) continue
        const attrs = parseAttachmentAttributes(match[2])
        const type = normalizeAttachmentType(match[1], attrs.mimeType)
        attachments.push({ type, name: attrs.name || basenameOfPath(attrs.path) || type.toLowerCase(), mimeType: attrs.mimeType, path: attrs.path, url: attrs.url })
      }
      return ""
    })
    .replace(/^\s*\n+/, "")
    .trim()
  return { cleanText, attachments }
}

export function extractAttachmentsFromTrajectoryBlocks(blocks?: TypedBlock[] | null): TurnAttachment[] {
  if (!Array.isArray(blocks) || blocks.length === 0) return []
  const out: TurnAttachment[] = []
  for (const raw of blocks) {
    if (!isRecord(raw)) continue
    const rawType = String(raw.type || "").trim().toUpperCase()
    if (NON_ATTACHMENT_BLOCKS.has(rawType)) continue
    const mimeType = trimmedString(raw.mimeType) || undefined
    const type = normalizeAttachmentType(rawType, mimeType)
    const path = firstString(raw.savedPath, raw.localPath, raw.path) || undefined
    const rawUrl = firstString(raw.url, raw.dataUrl) || undefined
    const url = isRenderableAttachmentUrl(rawUrl) ? rawUrl : undefined
    const name = firstString(raw.name) || basenameOfPath(path) || type.toLowerCase()
    if (path || url || name) out.push({ type, name, mimeType, path, url })
  }
  return out
}

export function mergeTurnAttachments(...lists: Array<TurnAttachment[] | undefined>): TurnAttachment[] {
  const merged: TurnAttachment[] = []
  const seen = new Set<string>()
  for (const list of lists) {
    if (!Array.isArray(list)) continue
    for (const att of list) {
      if (!att) continue
      const key = att.path ? `p:${att.path}` : att.url ? `u:${att.url.slice(0, 96)}` : `n:${att.type}:${att.name || ""}`
      if (seen.has(key)) continue
      seen.add(key)
      merged.push(att)
    }
  }
  return merged
}

export function hydrateUserTurnInput(
  rawText: string,
  blocks?: TypedBlock[] | null,
): { cleanText: string; attachments: TurnAttachment[] } {
  const parsed = parseAttachmentMarkup(rawText)
  return { cleanText: parsed.cleanText, attachments: mergeTurnAttachments(extractAttachmentsFromTrajectoryBlocks(blocks), parsed.attachments) }
}

export function resolveAttachmentPreviewUrl(
  att: TurnAttachment,
  resolveRawFileUrl?: (path: string, download?: boolean) => string,
): string {
  return isRenderableAttachmentUrl(att.url) ? att.url!.trim() : att.path && resolveRawFileUrl ? resolveRawFileUrl(att.path, false) : ""
}
