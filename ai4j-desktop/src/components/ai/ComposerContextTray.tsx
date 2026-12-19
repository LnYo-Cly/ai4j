import { BookOpen, ClipboardType, FileAudio, FileVideo, MessageSquareQuote, MessagesSquare, Server, X } from "lucide-react"
import { type ReactNode, useState } from "react"
import { useTranslation } from "react-i18next"
import type { SelectedSkillChip } from "@/components/ai/ComposerParts"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { parseFileLineQuote } from "@/lib/diffReviewBridge"
import { cn, formatFileSize } from "@/lib/utils"
import type { PastedTextChip, QuotedSnippet, TypedBlock } from "@/types"

interface ComposerContextTrayProps {
  mountedDatasets?: Array<{ id: string; name: string }>
  selectedSkills?: SelectedSkillChip[]
  mentionedFiles: string[]
  quotes: QuotedSnippet[]
  pastedTexts?: PastedTextChip[]
  attachments: TypedBlock[]
  onOpenKnowledgeMount?: () => void
  onRemoveKnowledgeDataset?: (datasetId: string) => void
  onOpenFile?: (path: string) => void
  onRemoveSkill?: (cmd: string) => void
  onRemoveMentionedFile: (path: string) => void
  onRemoveQuote: (id: string) => void
  onSendQuoteToSideQuestion?: (quote: QuotedSnippet) => void
  onRemovePastedText?: (id: string) => void
  onRemoveAttachment: (idx: number) => void
  onPreviewImage?: (img: { src: string; name: string; path?: string }) => void
}

const DIM_REMOVE = "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

function RemoveChipBtn({ onClick, label, className }: { onClick: () => void; label: string; className?: string }) {
  return (
    <button type="button" onClick={onClick} title={label} aria-label={label} className={cn("shrink-0 rounded p-0.5 transition-colors cursor-pointer", className)}>
      <X className="h-3 w-3" />
    </button>
  )
}

function HoverPreviewChip({ open, onEnter, onLeave, tooltipCls, tooltip, children }: { open: boolean; onEnter: () => void; onLeave: () => void; tooltipCls: string; tooltip: ReactNode; children: ReactNode }) {
  return (
    <div className="relative max-w-full" onMouseEnter={onEnter} onMouseLeave={onLeave}>
      {open && (
        <div role="tooltip" className={cn("absolute bottom-full left-0 z-[115] mb-2 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-3.5 leading-relaxed text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim", tooltipCls)}>
          {tooltip}
        </div>
      )}
      {children}
    </div>
  )
}

export function ComposerContextTray(props: ComposerContextTrayProps) {
  const { mountedDatasets = [], selectedSkills = [], mentionedFiles, quotes, pastedTexts = [], attachments, onOpenKnowledgeMount, onRemoveKnowledgeDataset, onOpenFile, onRemoveSkill, onRemoveMentionedFile, onRemoveQuote, onSendQuoteToSideQuestion, onRemovePastedText, onRemoveAttachment, onPreviewImage } = props
  const { t } = useTranslation()
  const [hoveredQuoteId, setHoveredQuoteId] = useState<string | null>(null)
  const [previewPastedId, setPreviewPastedId] = useState<string | null>(null)

  if (mountedDatasets.length + selectedSkills.length + mentionedFiles.length + quotes.length + pastedTexts.length + attachments.length === 0) return null

  return (
    <div data-testid="composer-context-tray" className="mb-2 flex flex-wrap items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] pb-2">
      {attachments.length > 0 && (
        <span data-testid="composer-attachment-count" className="inline-flex shrink-0 items-center rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 font-mono text-[12px] font-medium tabular-nums text-[var(--ai4j-text-secondary)]">
          {t("composer.attachmentCount", { count: attachments.length })}
        </span>
      )}
      {mountedDatasets.map((ds) => (
        <div key={`kb:${ds.id}`} data-testid={`composer-mounted-dataset-${ds.id}`} className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-[var(--ai4j-accent)]/30 bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)]">
          <button type="button" onClick={() => onOpenKnowledgeMount?.()} title={t("knowledge.chat.mountPopoverTitle")} className="inline-flex min-w-0 items-center gap-1.5 text-left cursor-pointer">
            <BookOpen className="h-3 w-3 shrink-0" />
            <span className="max-w-[140px] truncate">{ds.name}</span>
          </button>
          {onRemoveKnowledgeDataset && <RemoveChipBtn onClick={() => onRemoveKnowledgeDataset(ds.id)} label={t("common.remove")} className="opacity-75 hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100" />}
        </div>
      ))}
      {selectedSkills.map((sk) => {
        const isMcp = sk.source === "mcp"
        return (
          <div key={`skill:${sk.cmd}`} title={sk.desc ? `${sk.cmd} — ${sk.desc}` : sk.cmd} className={cn("group inline-flex max-w-full items-center gap-1.5 rounded-md px-2 py-0.5 text-[12px] font-medium transition-colors", isMcp ? "bg-violet-500/15 text-violet-700 dark:text-violet-200" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-primary)]")}>
            <button type="button" onClick={() => sk.path && onOpenFile?.(sk.path)} className={cn("inline-flex min-w-0 items-center gap-1.5 text-left", sk.path ? "cursor-pointer" : "cursor-default")}>
              {isMcp ? <Server className="h-3.5 w-3.5 shrink-0 text-violet-600 dark:text-violet-300" /> : <MessagesSquare className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />}
              <span className="truncate">{sk.name}</span>
            </button>
            {onRemoveSkill && <RemoveChipBtn onClick={() => onRemoveSkill(sk.cmd)} label={t("common.remove")} className="text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-medium)] hover:text-[var(--ai4j-text-primary)]" />}
          </div>
        )
      })}

      {mentionedFiles.map((filePath) => {
        const isMcp = filePath.startsWith("mcp:")
        const parts = filePath.replace(/\\/g, "/").split("/")
        const basename = isMcp ? filePath : parts.pop() || filePath
        const dir = isMcp ? "" : parts.join("/")
        return (
          <div key={`file:${filePath}`} className={cn("group inline-flex max-w-full items-center gap-1.5 rounded-lg border px-2 py-1 text-[12px] transition-colors", isMcp ? "border-violet-500/30 bg-violet-500/10 text-violet-700 dark:text-violet-300" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]")}>
            {isMcp ? (
              <span className="inline-flex min-w-0 items-center gap-1.5 font-mono text-[12px] font-medium"><Server className="h-3.5 w-3.5 shrink-0 text-violet-500" /><span>@{basename}</span></span>
            ) : (
              <button type="button" onClick={() => onOpenFile?.(filePath)} title={`${t("composer.openFileRef")}: ${filePath}`} className="inline-flex min-w-0 items-center gap-1.5 text-left cursor-pointer">
                <WorkspaceFileIcon fileName={basename} className="h-3.5 w-3.5 shrink-0" />
                <span className="font-medium text-[var(--ai4j-text-primary)]">{basename}</span>
                {dir && <span className="max-w-[120px] truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{dir}</span>}
              </button>
            )}
            <RemoveChipBtn onClick={() => onRemoveMentionedFile(filePath)} label={t("composer.removeFileRef")} className={DIM_REMOVE} />
          </div>
        )
      })}

      {quotes.map((q) => {
        const fileRef = parseFileLineQuote(q.text)
        const singleLine = q.text.replace(/\s+/g, " ").trim()
        const preview = singleLine.length > 44 ? `${singleLine.slice(0, 44)}…` : singleLine
        if (fileRef) {
          return (
            <HoverPreviewChip key={q.id} open={hoveredQuoteId === q.id} onEnter={() => setHoveredQuoteId(q.id)} onLeave={() => setHoveredQuoteId((cur) => (cur === q.id ? null : cur))} tooltipCls="pointer-events-none w-[360px] max-w-[min(420px,calc(100vw-48px))] text-[12px]" tooltip={<div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words">{q.text}</div>}>
              <div data-testid="composer-file-line-quote-chip" className="inline-flex max-w-full items-center gap-1.5 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-accent)]/40">
                <WorkspaceFileIcon fileName={fileRef.basename} className="h-3.5 w-3.5 shrink-0" />
                <span className="min-w-0 max-w-[220px] truncate font-medium text-[var(--ai4j-text-primary)]">{fileRef.basename}</span>
                <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">#{fileRef.lineTag}</span>
                {onSendQuoteToSideQuestion && (
                  <button type="button" onClick={() => onSendQuoteToSideQuestion(q)} title={t("composer.quoteSendToSide")} aria-label={t("composer.quoteSendToSide")} className="shrink-0 rounded p-0.5 opacity-75 transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100 cursor-pointer"><MessageSquareQuote className="h-3 w-3" /></button>
                )}
                <RemoveChipBtn onClick={() => onRemoveQuote(q.id)} label={t("composer.quoteRemove")} className="opacity-75 hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100" />
              </div>
            </HoverPreviewChip>
          )
        }
        return (
          <HoverPreviewChip key={q.id} open={hoveredQuoteId === q.id} onEnter={() => setHoveredQuoteId(q.id)} onLeave={() => setHoveredQuoteId((cur) => (cur === q.id ? null : cur))} tooltipCls="pointer-events-none w-[360px] max-w-[min(420px,calc(100vw-48px))] text-[12px]" tooltip={<div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words">{q.text}</div>}>
            <div className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-2.5 py-1 text-[12px] text-[var(--ai4j-accent)] transition-colors">
              <span className="shrink-0 font-serif text-[14px] leading-none font-bold">“</span>
              <span className="min-w-0 max-w-[260px] truncate font-medium">{preview}</span>
              {onSendQuoteToSideQuestion && (
                <button type="button" onClick={() => onSendQuoteToSideQuestion(q)} title={t("composer.quoteSendToSide")} aria-label={t("composer.quoteSendToSide")} className="shrink-0 rounded p-0.5 opacity-75 transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100 cursor-pointer"><MessageSquareQuote className="h-3 w-3" /></button>
              )}
              <RemoveChipBtn onClick={() => onRemoveQuote(q.id)} label={t("composer.quoteRemove")} className="opacity-75 hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100" />
            </div>
          </HoverPreviewChip>
        )
      })}

      {pastedTexts.map((chip) => (
        <HoverPreviewChip
          key={chip.id}
          open={previewPastedId === chip.id}
          onEnter={() => setPreviewPastedId(chip.id)}
          onLeave={() => setPreviewPastedId((cur) => (cur === chip.id ? null : cur))}
          tooltipCls="w-[380px] max-w-[min(440px,calc(100vw-48px))] text-[12px]"
          tooltip={
            <>
              <div className="mb-1.5 flex items-center justify-between text-[12px] font-medium text-[var(--ai4j-text-dim)]">
                <span>{t("composer.pastedTextChip", { count: chip.text.length })}</span>
                <span>{chip.text.split(/\r?\n/).length} lines</span>
              </div>
              <div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words font-mono text-[12px] text-[var(--ai4j-text-secondary)]">
                {chip.text.slice(0, 2400)}{chip.text.length > 2400 ? "\n…" : ""}
              </div>
            </>
          }
        >
          <div className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)] px-2.5 py-1 text-xs text-[var(--ai4j-accent-text)] transition-colors">
            <button type="button" onClick={() => setPreviewPastedId((cur) => (cur === chip.id ? null : chip.id))} title={t("composer.pastedTextHint")} className="inline-flex items-center gap-1.5 font-medium cursor-pointer">
              <ClipboardType className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <span>{t("composer.pastedTextChip", { count: chip.text.length })}</span>
            </button>
            {onRemovePastedText && <RemoveChipBtn onClick={() => onRemovePastedText(chip.id)} label={t("common.remove")} className="opacity-75 hover:bg-[var(--ai4j-alpha-soft)] hover:opacity-100" />}
          </div>
        </HoverPreviewChip>
      ))}

      {attachments.map((att, idx) => {
        if (att.type === "IMAGE" && att.url) {
          return (
            <div key={`att-${idx}`} className="group/thumb relative h-12 w-12 shrink-0">
              <button type="button" onClick={() => onPreviewImage?.({ src: att.url || "", name: att.name || "image", path: att.path })} title={att.name || "image"} aria-label={att.name || "image"} className="h-12 w-12 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] shadow-2xs transition-colors hover:border-[var(--ai4j-border-strong)] cursor-pointer">
                <img src={att.url} alt={att.name || "image"} className="h-full w-full object-cover" />
              </button>
              <button type="button" onClick={() => onRemoveAttachment(idx)} aria-label={t("common.remove")} className="absolute -top-1.5 -right-1.5 flex h-4.5 w-4.5 items-center justify-center rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-muted)] shadow-xs transition-colors hover:border-rose-500/40 hover:bg-rose-500/15 hover:text-rose-600 dark:hover:text-rose-300 cursor-pointer"><X className="h-2.5 w-2.5" /></button>
            </div>
          )
        }
        const isAudio = att.type === "AUDIO" || Boolean(att.mimeType?.startsWith("audio/"))
        const isVideo = att.type === "VIDEO" || Boolean(att.mimeType?.startsWith("video/"))
        const sizeLabel = formatFileSize(att.sizeBytes)
        return (
          <div key={`att-${idx}`} title={att.path || att.name || att.type} className="inline-flex max-w-[230px] items-center gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[12px] text-[var(--ai4j-text-secondary)] shadow-2xs">
            <span className={cn("flex h-7 w-7 shrink-0 items-center justify-center rounded-lg", isAudio ? "bg-amber-500/15 text-amber-600 dark:text-amber-400" : isVideo ? "bg-violet-500/15 text-violet-600 dark:text-violet-400" : "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]")}>
              {isAudio ? <FileAudio className="h-3.5 w-3.5" /> : isVideo ? <FileVideo className="h-3.5 w-3.5" /> : <WorkspaceFileIcon fileName={att.name || "file.txt"} className="h-3.5 w-3.5" />}
            </span>
            <div className="min-w-0 flex-1 leading-tight">
              <div className="truncate font-medium text-[var(--ai4j-text-primary)]">{att.name || att.type}</div>
              {sizeLabel && <div className="mt-0.5 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{sizeLabel}</div>}
            </div>
            <RemoveChipBtn onClick={() => onRemoveAttachment(idx)} label={t("common.remove")} className={DIM_REMOVE} />
          </div>
        )
      })}
    </div>
  )
}
