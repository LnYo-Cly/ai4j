import type { ChatTurn, TypedBlock } from "@/types"

export type TurnAttachment = NonNullable<ChatTurn["attachments"]>[number]

const ATTACHMENT_BLOCK_RE = /<attachments\b[^>]*>([\s\S]*?)<\/attachments>/gi
const ATTACHMENT_LINE_RE =
  /^-\s*\[([A-Za-z0-9_-]+)\]\s+(.+)$/

function normalizeAttachmentType(raw?: string, mimeType?: string): TurnAttachment["type"] {
  const upper = (raw || "").trim().toUpperCase()
  if (upper === "IMAGE" || upper === "AUDIO" || upper === "VIDEO" || upper === "DOCUMENT") {
    return upper
  }
  const mime = (mimeType || "").trim().toLowerCase()
  if (mime.startsWith("image/")) return "IMAGE"
  if (mime.startsWith("audio/")) return "AUDIO"
  if (mime.startsWith("video/")) return "VIDEO"
  return "DOCUMENT"
}

export function isRenderableAttachmentUrl(url?: string | null): boolean {
  if (!url || typeof url !== "string") return false
  const trimmed = url.trim()
  if (!trimmed) return false
  if (trimmed.startsWith("[inline data omitted")) return false
  return (
    trimmed.startsWith("data:") ||
    trimmed.startsWith("blob:") ||
    trimmed.startsWith("http://") ||
    trimmed.startsWith("https://") ||
    trimmed.startsWith("/files/raw") ||
    trimmed.startsWith("asset:") ||
    trimmed.startsWith("tauri:")
  )
}

function parseAttachmentAttributes(rest: string): {
  name?: string
  mimeType?: string
  path?: string
  url?: string
} {
  // Match known keys in order; localPath/url may contain spaces, so capture until the next known key or end of line.
  const keyRe = /\b(name|mimeType|localPath|savedPath|path|url)=/g
  const matches: Array<{ key: string; valueStart: number; matchStart: number }> = []
  let m: RegExpExecArray | null
  while ((m = keyRe.exec(rest)) !== null) {
    matches.push({ key: m[1], matchStart: m.index, valueStart: m.index + m[0].length })
  }
  const out: { name?: string; mimeType?: string; path?: string; url?: string } = {}
  for (let i = 0; i < matches.length; i++) {
    const cur = matches[i]
    const nextStart = i + 1 < matches.length ? matches[i + 1].matchStart : rest.length
    const val = rest.slice(cur.valueStart, nextStart).trim()
    if (!val) continue
    if (cur.key === "name") out.name = val
    else if (cur.key === "mimeType") out.mimeType = val
    else if (cur.key === "localPath" || cur.key === "savedPath" || cur.key === "path") {
      out.path = out.path || val
    } else if (cur.key === "url") {
      if (isRenderableAttachmentUrl(val)) out.url = val
    }
  }
  return out
}

function basenameOfPath(filePath?: string): string | undefined {
  if (!filePath) return undefined
  const parts = filePath.split(/[/\\]/).filter(Boolean)
  return parts.length > 0 ? parts[parts.length - 1] : undefined
}

/**
 * Strips `<attachments>...</attachments>` blocks injected into historical user prompts
 * and recovers structured attachment descriptors (including `localPath` for image previews).
 */
export function parseAttachmentMarkup(rawText: string): {
  cleanText: string
  attachments: TurnAttachment[]
} {
  if (!rawText || !/<attachments\b/i.test(rawText)) {
    return { cleanText: rawText, attachments: [] }
  }

  const parsed: TurnAttachment[] = []
  const cleaned = rawText
    .replace(ATTACHMENT_BLOCK_RE, (_full, inner: string) => {
      const lines = String(inner || "").split(/\r?\n/)
      for (const rawLine of lines) {
        const line = rawLine.trim()
        if (!line) continue
        const match = ATTACHMENT_LINE_RE.exec(line)
        if (!match) continue
        const attrs = parseAttachmentAttributes(match[2])
        const type = normalizeAttachmentType(match[1], attrs.mimeType)
        const name = attrs.name || basenameOfPath(attrs.path) || type.toLowerCase()
        parsed.push({
          type,
          name,
          mimeType: attrs.mimeType,
          path: attrs.path,
          url: attrs.url,
        })
      }
      return ""
    })
    .replace(/^\s*\n+/, "")
    .trim()

  return { cleanText: cleaned, attachments: parsed }
}

/**
 * Extracts structured attachment descriptors stored in trajectory `blocks`
 * (written by `TrajectoryLedger.recordUserInput` or replayed from `USER_MESSAGE`).
 */
export function extractAttachmentsFromTrajectoryBlocks(
  blocks?: TypedBlock[] | null,
): TurnAttachment[] {
  if (!Array.isArray(blocks) || blocks.length === 0) return []
  const out: TurnAttachment[] = []
  for (const raw of blocks) {
    if (!raw || typeof raw !== "object") continue
    const block = raw as unknown as Record<string, unknown>
    const rawType = String(block.type || "").trim().toUpperCase()
    if (
      rawType === "TEXT" ||
      rawType === "REASONING" ||
      rawType === "TOOL_CALL" ||
      rawType === "TOOL_RESULT" ||
      rawType === "CONTEXT"
    ) {
      continue
    }
    const mimeType = typeof block.mimeType === "string" ? block.mimeType.trim() : undefined
    const type = normalizeAttachmentType(rawType, mimeType)
    const savedPath =
      (typeof block.savedPath === "string" && block.savedPath.trim()) ||
      (typeof block.localPath === "string" && block.localPath.trim()) ||
      (typeof block.path === "string" && block.path.trim()) ||
      undefined
    const rawUrl =
      (typeof block.url === "string" && block.url.trim()) ||
      (typeof block.dataUrl === "string" && block.dataUrl.trim()) ||
      undefined
    const url = isRenderableAttachmentUrl(rawUrl) ? rawUrl : undefined
    const name =
      (typeof block.name === "string" && block.name.trim()) ||
      basenameOfPath(savedPath) ||
      type.toLowerCase()
    if (!savedPath && !url && !name) continue
    out.push({
      type,
      name,
      mimeType,
      path: savedPath,
      url,
    })
  }
  return out
}

export function mergeTurnAttachments(
  ...lists: Array<TurnAttachment[] | undefined>
): TurnAttachment[] {
  const merged: TurnAttachment[] = []
  const seen = new Set<string>()
  for (const list of lists) {
    if (!Array.isArray(list)) continue
    for (const att of list) {
      if (!att) continue
      const key = att.path
        ? `p:${att.path}`
        : att.url
          ? `u:${att.url.slice(0, 96)}`
          : `n:${att.type}:${att.name || ""}`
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
  const blockAttachments = extractAttachmentsFromTrajectoryBlocks(blocks)
  const parsedMarkup = parseAttachmentMarkup(rawText)
  return {
    cleanText: parsedMarkup.cleanText,
    attachments: mergeTurnAttachments(blockAttachments, parsedMarkup.attachments),
  }
}

export function resolveAttachmentPreviewUrl(
  att: TurnAttachment,
  resolveRawFileUrl?: (path: string, download?: boolean) => string,
): string {
  if (isRenderableAttachmentUrl(att.url)) {
    return att.url!.trim()
  }
  if (att.path && resolveRawFileUrl) {
    return resolveRawFileUrl(att.path, false)
  }
  return ""
}
