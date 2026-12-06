import {
  ClipboardType,
  FileAudio,
  FileVideo,
  MessageSquareQuote,
  MessagesSquare,
  Server,
  X,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { SelectedSkillChip } from "@/components/ai/ComposerParts"
import { formatFileSize } from "@/components/ai/DeliverableCard"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"
import type { PastedTextChip, QuotedSnippet, TypedBlock } from "@/types"

/** Unified Context Chip Tray inside Composer: / Skills + @ Files / MCP + Quoted Snippets + Folded Pasted Texts + Rich Attachments */
export function ComposerContextTray({
  selectedSkills = [],
  mentionedFiles,
  quotes,
  pastedTexts = [],
  attachments,
  onOpenFile,
  onRemoveSkill,
  onRemoveMentionedFile,
  onRemoveQuote,
  onSendQuoteToSideQuestion,
  onRemovePastedText,
  onRemoveAttachment,
  onPreviewImage,
}: {
  selectedSkills?: SelectedSkillChip[]
  mentionedFiles: string[]
  quotes: QuotedSnippet[]
  pastedTexts?: PastedTextChip[]
  attachments: TypedBlock[]
  onOpenFile?: (path: string) => void
  onRemoveSkill?: (cmd: string) => void
  onRemoveMentionedFile: (path: string) => void
  onRemoveQuote: (id: string) => void
  onSendQuoteToSideQuestion?: (quote: QuotedSnippet) => void
  onRemovePastedText?: (id: string) => void
  onRemoveAttachment: (idx: number) => void
  onPreviewImage?: (img: { src: string; name: string; path?: string }) => void
}) {
  const { t } = useTranslation()
  const [hoveredQuoteId, setHoveredQuoteId] = useState<string | null>(null)
  const [previewPastedId, setPreviewPastedId] = useState<string | null>(null)

  if (
    selectedSkills.length === 0 &&
    mentionedFiles.length === 0 &&
    quotes.length === 0 &&
    pastedTexts.length === 0 &&
    attachments.length === 0
  ) {
    return null
  }

  return (
    <div className="mb-2 flex flex-wrap items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] pb-2">
      {/* Selected / Skill & MCP Pills */}
      {selectedSkills.map((sk) => {
        const isMcp = sk.source === "mcp"
        return (
          <div
            key={`skill:${sk.cmd}`}
            title={sk.desc ? `${sk.cmd} — ${sk.desc}` : sk.cmd}
            className={cn(
              "group inline-flex max-w-full items-center gap-1.5 rounded-md px-2 py-0.5 text-[12.5px] font-medium transition-colors",
              isMcp
                ? "bg-violet-500/15 text-violet-700 dark:text-violet-200"
                : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-primary)]",
            )}
          >
            <button
              type="button"
              onClick={() => {
                if (sk.path) onOpenFile?.(sk.path)
              }}
              className={cn(
                "inline-flex min-w-0 items-center gap-1.5 text-left",
                sk.path ? "cursor-pointer" : "cursor-default",
              )}
            >
              {isMcp ? (
                <Server className="h-3.5 w-3.5 shrink-0 text-violet-600 dark:text-violet-300" />
              ) : (
                <MessagesSquare className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              )}
              <span className="truncate">{sk.name}</span>
            </button>
            {onRemoveSkill && (
              <button
                type="button"
                onClick={() => onRemoveSkill(sk.cmd)}
                title={t("common.remove")}
                aria-label={t("common.remove")}
                className="shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-medium)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <X className="h-3 w-3" />
              </button>
            )}
          </div>
        )
      })}

      {/* Mentioned @ Workspace Files & MCP Resources */}
      {mentionedFiles.map((filePath) => {
        const isMcp = filePath.startsWith("mcp:")
        const parts = filePath.replace(/\\/g, "/").split("/")
        const basename = isMcp ? filePath : parts.pop() || filePath
        const dir = isMcp ? "" : parts.join("/")
        return (
          <div
            key={`file:${filePath}`}
            className={cn(
              "group inline-flex max-w-full items-center gap-1.5 rounded-lg border px-2 py-1 text-[11.5px] transition-colors",
              isMcp
                ? "border-violet-500/30 bg-violet-500/10 text-violet-700 dark:text-violet-300"
                : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]",
            )}
          >
            {isMcp ? (
              <span className="inline-flex min-w-0 items-center gap-1.5 font-mono text-[11px] font-medium">
                <Server className="h-3.5 w-3.5 shrink-0 text-violet-500" />
                <span>@{basename}</span>
              </span>
            ) : (
              <button
                type="button"
                onClick={() => onOpenFile?.(filePath)}
                title={`${t("composer.openFileRef")}: ${filePath}`}
                className="inline-flex min-w-0 items-center gap-1.5 text-left cursor-pointer"
              >
                <WorkspaceFileIcon fileName={basename} className="h-3.5 w-3.5 shrink-0" />
                <span className="font-medium text-[var(--ai4j-text-primary)]">{basename}</span>
                {dir && (
                  <span className="max-w-[120px] truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                    {dir}
                  </span>
                )}
              </button>
            )}
            <button
              type="button"
              onClick={() => onRemoveMentionedFile(filePath)}
              title={t("composer.removeFileRef")}
              aria-label={t("composer.removeFileRef")}
              className="shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <X className="h-3 w-3" />
            </button>
          </div>
        )
      })}

      {/* Quoted Snippets with Hover Full-Text Preview */}
      {quotes.map((q) => {
        const singleLine = q.text.replace(/\s+/g, " ").trim()
        const preview = singleLine.length > 44 ? `${singleLine.slice(0, 44)}…` : singleLine
        const isHovered = hoveredQuoteId === q.id
        return (
          <div
            key={q.id}
            className="relative max-w-full"
            onMouseEnter={() => setHoveredQuoteId(q.id)}
            onMouseLeave={() => setHoveredQuoteId((cur) => (cur === q.id ? null : cur))}
          >
            {isHovered && (
              <div
                role="tooltip"
                className="pointer-events-none absolute bottom-full left-0 z-[115] mb-2 w-[360px] max-w-[min(420px,calc(100vw-48px))] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-3.5 text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim"
              >
                <div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words">
                  {q.text}
                </div>
              </div>
            )}
            <div className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-accent)] transition-colors">
              <span className="shrink-0 font-serif text-[14px] leading-none font-bold">“</span>
              <span className="min-w-0 max-w-[260px] truncate font-medium">{preview}</span>
              {onSendQuoteToSideQuestion && (
                <button
                  type="button"
                  onClick={() => onSendQuoteToSideQuestion(q)}
                  title={t("composer.quoteSendToSide")}
                  className="shrink-0 rounded p-0.5 opacity-75 transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100 cursor-pointer"
                >
                  <MessageSquareQuote className="h-3 w-3" />
                </button>
              )}
              <button
                type="button"
                onClick={() => onRemoveQuote(q.id)}
                title={t("composer.quoteRemove")}
                aria-label={t("composer.quoteRemove")}
                className="shrink-0 rounded p-0.5 opacity-75 transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100 cursor-pointer"
              >
                <X className="h-3 w-3" />
              </button>
            </div>
          </div>
        )
      })}

      {/* Folded Long Pasted Text Chips (>500 chars) */}
      {pastedTexts.map((chip) => {
        const isOpen = previewPastedId === chip.id
        return (
          <div
            key={chip.id}
            className="relative max-w-full"
            onMouseEnter={() => setPreviewPastedId(chip.id)}
            onMouseLeave={() => setPreviewPastedId((cur) => (cur === chip.id ? null : cur))}
          >
            {isOpen && (
              <div
                role="tooltip"
                className="absolute bottom-full left-0 z-[115] mb-2 w-[380px] max-w-[min(440px,calc(100vw-48px))] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-3.5 text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim"
              >
                <div className="mb-1.5 flex items-center justify-between text-[11px] font-medium text-[var(--ai4j-text-dim)]">
                  <span>{t("composer.pastedTextChip", { count: chip.text.length })}</span>
                  <span>{chip.text.split(/\r?\n/).length} lines</span>
                </div>
                <div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words font-mono text-[11.5px] text-[var(--ai4j-text-secondary)]">
                  {chip.text.slice(0, 2400)}
                  {chip.text.length > 2400 ? "\n…" : ""}
                </div>
              </div>
            )}
            <div className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-indigo-500/30 bg-indigo-500/10 px-2.5 py-1 text-[11.5px] text-indigo-700 transition-colors dark:text-indigo-300">
              <button
                type="button"
                onClick={() => setPreviewPastedId((cur) => (cur === chip.id ? null : chip.id))}
                title={t("composer.pastedTextHint")}
                className="inline-flex items-center gap-1.5 font-medium cursor-pointer"
              >
                <ClipboardType className="h-3.5 w-3.5 shrink-0 text-indigo-500" />
                <span>{t("composer.pastedTextChip", { count: chip.text.length })}</span>
              </button>
              {onRemovePastedText && (
                <button
                  type="button"
                  onClick={() => onRemovePastedText(chip.id)}
                  aria-label={t("common.remove")}
                  className="shrink-0 rounded p-0.5 opacity-75 transition-colors hover:bg-indigo-500/20 hover:opacity-100 cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              )}
            </div>
          </div>
        )
      })}

      {/* Rich Uploaded File / Image Attachments */}
      {attachments.map((att, idx) => {
        if (att.type === "IMAGE" && att.url) {
          return (
            <div key={`att-${idx}`} className="group/thumb relative h-12 w-12 shrink-0">
              <button
                type="button"
                onClick={() =>
                  onPreviewImage?.({
                    src: att.url || "",
                    name: att.name || "image",
                    path: att.path,
                  })
                }
                title={att.name || "image"}
                className="h-12 w-12 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] shadow-2xs transition-transform hover:scale-[1.03] cursor-pointer"
              >
                <img
                  src={att.url}
                  alt={att.name || "image"}
                  className="h-full w-full object-cover"
                />
              </button>
              <button
                type="button"
                onClick={() => onRemoveAttachment(idx)}
                aria-label={t("common.remove")}
                className="absolute -top-1.5 -right-1.5 flex h-4.5 w-4.5 items-center justify-center rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-muted)] shadow-xs transition-colors hover:border-rose-500/40 hover:bg-rose-500/15 hover:text-rose-600 dark:hover:text-rose-300 cursor-pointer"
              >
                <X className="h-2.5 w-2.5" />
              </button>
            </div>
          )
        }

        const isAudio = att.type === "AUDIO" || Boolean(att.mimeType?.startsWith("audio/"))
        const isVideo = att.type === "VIDEO" || Boolean(att.mimeType?.startsWith("video/"))
        const sizeLabel = formatFileSize(att.sizeBytes)
        return (
          <div
            key={`att-${idx}`}
            title={att.path || att.name || att.type}
            className="inline-flex max-w-[230px] items-center gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[11.5px] text-[var(--ai4j-text-secondary)] shadow-2xs"
          >
            <span
              className={cn(
                "flex h-7 w-7 shrink-0 items-center justify-center rounded-lg",
                isAudio
                  ? "bg-amber-500/15 text-amber-600 dark:text-amber-400"
                  : isVideo
                    ? "bg-violet-500/15 text-violet-600 dark:text-violet-400"
                    : "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]",
              )}
            >
              {isAudio ? (
                <FileAudio className="h-3.5 w-3.5" />
              ) : isVideo ? (
                <FileVideo className="h-3.5 w-3.5" />
              ) : (
                <WorkspaceFileIcon fileName={att.name || "file.txt"} className="h-3.5 w-3.5" />
              )}
            </span>
            <div className="min-w-0 flex-1 leading-tight">
              <div className="truncate font-medium text-[var(--ai4j-text-primary)]">
                {att.name || att.type}
              </div>
              {sizeLabel && (
                <div className="mt-0.5 font-mono text-[10px] text-[var(--ai4j-text-dim)]">{sizeLabel}</div>
              )}
            </div>
            <button
              type="button"
              onClick={() => onRemoveAttachment(idx)}
              aria-label={t("common.remove")}
              className="shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <X className="h-3 w-3" />
            </button>
          </div>
        )
      })}
    </div>
  )
}
