import {
  Check,
  ChevronDown,
  ClipboardType,
  Code2,
  Compass,
  FileAudio,
  FileVideo,
  FolderOpen,
  Loader2,
  MessagesSquare,
  MessageSquareQuote,
  PanelRight,
  Paperclip,
  Plus,
  Puzzle,
  Server,
  Shield,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Terminal,
  X,
  Zap,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { formatFileSize } from "@/components/ai/DeliverableCard"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { HighlightText } from "@/components/ui/marker"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { AgentMode, ApprovalMode, PastedTextChip, QuotedSnippet, TypedBlock } from "@/types"

export interface SlashCmdItem {
  cmd: string
  desc: string
  source: "builtin" | "plugin" | "skill" | "mcp"
  category?: "session" | "workflow" | "tools" | "plugin" | "skill" | "mcp"
  skillPath?: string
}

export interface SelectedSkillChip {
  cmd: string
  name: string
  source: "skill" | "mcp"
  desc?: string
  path?: string
}

export interface MentionPopupItem {
  kind: "file" | "mcp"
  value: string
  label: string
  sub?: string
}

export function getModeIcon(mode: AgentMode) {
  switch (mode) {
    case "harness":
      return <ShieldCheck className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />
    case "ptc":
      return <Code2 className="h-3.5 w-3.5 text-indigo-600 dark:text-indigo-400" />
    case "minimal":
      return <Zap className="h-3.5 w-3.5 text-amber-500" />
    case "creator":
      return <Sparkles className="h-3.5 w-3.5 text-violet-500" />
    default:
      return <ShieldCheck className="h-3.5 w-3.5 text-blue-600 dark:text-blue-400" />
  }
}

export function normalizeModeKey(mode: AgentMode): "standard" | "harness" | "ptc" | "minimal" | "creator" {
  if (mode === "harness" || mode === "ptc" || mode === "minimal" || mode === "creator") return mode
  return "standard"
}

const CORE_MODES: Array<"standard" | "harness"> = ["standard", "harness"]
const ADVANCED_MODES: Array<"ptc" | "minimal" | "creator"> = ["ptc", "minimal", "creator"]

/** Radix DropdownMenu Mode Switcher — zero outside-click conflicts, grouped Core + Specialized */
export function ModeDropdownButton({
  mode,
  switching = false,
  bordered = false,
  side = "top",
  onSelectMode,
}: {
  mode: AgentMode
  switching?: boolean
  bordered?: boolean
  side?: "top" | "bottom"
  onSelectMode: (mode: AgentMode) => void
}) {
  const { t } = useTranslation()
  const activeKey = normalizeModeKey(mode)

  const renderItem = (m: "standard" | "harness" | "ptc" | "minimal" | "creator") => {
    const active = activeKey === m
    return (
      <DropdownMenuItem
        key={m}
        onSelect={() => onSelectMode(m)}
        className={cn(
          "items-start gap-2.5 px-2.5 py-2",
          active && "bg-blue-50/80 text-blue-700 focus:bg-blue-50 dark:bg-blue-500/16 dark:text-blue-300",
        )}
      >
        <span className="mt-0.5 shrink-0">{getModeIcon(m)}</span>
        <span className="min-w-0 flex-1">
          <span className="flex items-center justify-between gap-2">
            <span className="text-[12.5px] font-medium">{t(`modes.${m}.label`)}</span>
            {active && <Check className="h-3.5 w-3.5 shrink-0 text-blue-600 dark:text-blue-400" />}
          </span>
          <span className="mt-0.5 block text-[11px] leading-snug text-zinc-400 dark:text-zinc-500">
            {t(`modes.${m}.desc`)}
          </span>
        </span>
      </DropdownMenuItem>
    )
  }

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          className={cn(
            "inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg text-[12px] transition-colors active:scale-[0.98] cursor-pointer",
            bordered
              ? "border border-zinc-200/85 bg-white px-2.5 text-zinc-700 hover:border-zinc-300 hover:bg-zinc-50 dark:border-zinc-800 dark:bg-[#161619] dark:text-zinc-200 dark:hover:border-zinc-700 dark:hover:bg-zinc-800/80"
              : "px-2 text-zinc-600 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:text-zinc-100 dark:text-zinc-300 dark:hover:bg-zinc-800",
          )}
        >
          {switching ? (
            <Loader2 className="h-3.5 w-3.5 animate-spin text-blue-500" />
          ) : (
            getModeIcon(activeKey)
          )}
          <span className="font-medium">{t(`modes.${activeKey}.label`)}</span>
          <ChevronDown className="h-3.5 w-3.5 text-zinc-400" />
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent side={side} align="start" className="w-[312px]">
        <DropdownMenuLabel>{t("modes.coreGroup")}</DropdownMenuLabel>
        {CORE_MODES.map(renderItem)}
        <DropdownMenuSeparator />
        <DropdownMenuLabel>{t("modes.advancedGroup")}</DropdownMenuLabel>
        {ADVANCED_MODES.map(renderItem)}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

/** Radix DropdownMenu 3-Tier Execution Permission Picker */
export function PermissionDropdownButton({
  approvalMode,
  onSelectApprovalMode,
}: {
  approvalMode: ApprovalMode
  onSelectApprovalMode: (next: ApprovalMode) => void
}) {
  const { t } = useTranslation()
  const iconFor = (id: ApprovalMode, cls = "h-3.5 w-3.5 text-zinc-500 dark:text-zinc-400") => {
    if (id === "manual") return <ShieldCheck className={cls} />
    if (id === "auto") return <ShieldAlert className={cls} />
    return <Shield className={cls} />
  }

  return (
    <DropdownMenu>
      <Tip content={t("permissions.tooltip")}>
        <DropdownMenuTrigger asChild>
          <button
            type="button"
            className="inline-flex h-7 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg px-2 text-[12px] text-zinc-600 transition-colors hover:bg-zinc-100 hover:text-zinc-900 active:scale-[0.98] dark:text-zinc-300 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            {iconFor(approvalMode)}
            <span>{t(`permissions.${approvalMode}.label`)}</span>
            <ChevronDown className="h-3.5 w-3.5 text-zinc-400" />
          </button>
        </DropdownMenuTrigger>
      </Tip>
      <DropdownMenuContent side="top" align="start" className="w-[248px]">
        <DropdownMenuLabel>{t("permissions.ariaLabel")}</DropdownMenuLabel>
        {(["manual", "safe", "auto"] as const).map((id) => {
          const selected = approvalMode === id
          return (
            <DropdownMenuItem
              key={id}
              onSelect={() => onSelectApprovalMode(id)}
              className={cn(
                "items-start gap-2.5 px-2.5 py-2",
                selected && "bg-zinc-100/90 font-medium dark:bg-zinc-800/80",
              )}
            >
              <span className="mt-0.5 shrink-0">{iconFor(id, "h-4 w-4 text-zinc-500 dark:text-zinc-400")}</span>
              <span className="min-w-0 flex-1">
                <span className="flex items-center justify-between gap-2">
                  <span className="text-[12.5px] font-medium text-zinc-900 dark:text-zinc-100">
                    {t(`permissions.${id}.label`)}
                  </span>
                  {selected && <Check className="h-3.5 w-3.5 shrink-0 text-blue-600 dark:text-blue-400" />}
                </span>
                <span className="mt-0.5 block text-[11px] leading-snug text-zinc-400">
                  {t(`permissions.${id}.desc`)}
                </span>
              </span>
            </DropdownMenuItem>
          )
        })}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

/** Radix DropdownMenu Composer `+` Quick Actions */
export function ComposerPlusMenu({
  planMode,
  onAttachClick,
  onTogglePlanMode,
  onOpenRightDock,
}: {
  planMode: boolean
  onAttachClick: () => void
  onTogglePlanMode: () => void
  onOpenRightDock: () => void
}) {
  const { t } = useTranslation()
  return (
    <DropdownMenu>
      <Tip content={t("composer.plusTooltip")}>
        <DropdownMenuTrigger asChild>
          <button
            type="button"
            aria-label={t("composer.plusTooltip")}
            className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-900 active:scale-95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            <Plus className="h-4 w-4" />
          </button>
        </DropdownMenuTrigger>
      </Tip>
      <DropdownMenuContent side="top" align="start" className="w-52">
        <DropdownMenuItem onSelect={onAttachClick}>
          <Paperclip className="h-3.5 w-3.5 text-zinc-400" />
          <span>{t("composer.attachFile")}</span>
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={onTogglePlanMode}>
          <Compass className="h-3.5 w-3.5 text-blue-500" />
          <span>{planMode ? t("composer.exitPlanMode") : t("composer.enterPlanMode")}</span>
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={onOpenRightDock}>
          <PanelRight className="h-3.5 w-3.5 text-zinc-400" />
          <span>{t("composer.openRightDock")}</span>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}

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
    <div className="mb-2 flex flex-wrap items-center gap-1.5 border-b border-zinc-100 pb-2 dark:border-zinc-800/80">
      {/* Selected / Skill & MCP Pills (clean inline chip style) */}
      {selectedSkills.map((sk) => {
        const isMcp = sk.source === "mcp"
        return (
          <div
            key={`skill:${sk.cmd}`}
            title={sk.desc ? `${sk.cmd} — ${sk.desc}` : sk.cmd}
            className={cn(
              "group inline-flex max-w-full items-center gap-1.5 rounded-md px-2 py-0.5 text-[12.5px] font-medium transition-colors",
              isMcp
                ? "bg-violet-100/80 text-violet-800 dark:bg-violet-500/20 dark:text-violet-200"
                : "bg-zinc-200/75 text-zinc-900 dark:bg-zinc-700/80 dark:text-zinc-100",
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
                <MessagesSquare className="h-3.5 w-3.5 shrink-0 text-zinc-500 dark:text-zinc-300" />
              )}
              <span className="truncate">{sk.name}</span>
            </button>
            {onRemoveSkill && (
              <button
                type="button"
                onClick={() => onRemoveSkill(sk.cmd)}
                title={t("common.remove", "移除")}
                aria-label={t("common.remove", "移除")}
                className="shrink-0 rounded p-0.5 text-zinc-400 transition-colors hover:bg-zinc-300/75 hover:text-zinc-800 dark:hover:bg-zinc-600 dark:hover:text-zinc-100 cursor-pointer"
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
                ? "border-violet-200/85 bg-violet-50/75 text-violet-700 dark:border-violet-800/70 dark:bg-violet-500/15 dark:text-violet-300"
                : "border-zinc-200/90 bg-zinc-50/90 text-zinc-700 hover:border-blue-300 hover:bg-blue-50/40 dark:hover:bg-blue-500/15 dark:border-zinc-700/80 dark:bg-zinc-900/90 dark:text-zinc-200 dark:hover:border-blue-800",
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
                <span className="font-medium text-zinc-800 dark:text-zinc-100">{basename}</span>
                {dir && (
                  <span className="max-w-[120px] truncate font-mono text-[10.5px] text-zinc-400">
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
              className="shrink-0 rounded p-0.5 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-700 dark:hover:bg-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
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
                className="pointer-events-none absolute bottom-full left-0 z-[115] mb-2 w-[360px] max-w-[min(420px,calc(100vw-48px))] rounded-2xl border border-zinc-200/90 bg-white/98 p-3.5 text-[12.5px] leading-relaxed text-zinc-700 shadow-[0_14px_38px_rgba(15,23,42,0.14)] backdrop-blur-md ai4j-popover-anim dark:border-zinc-700/90 dark:bg-[#18181C]/98 dark:text-zinc-200 dark:shadow-[0_14px_38px_rgba(0,0,0,0.5)]"
              >
                <div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words">
                  {q.text}
                </div>
              </div>
            )}
            <div className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-blue-200/80 bg-blue-50/85 px-2.5 py-1 text-[11.5px] text-blue-700 transition-colors hover:border-blue-300 dark:border-blue-900/70 dark:bg-blue-500/16 dark:text-blue-300">
              <span className="shrink-0 font-serif text-[14px] leading-none font-bold text-blue-500 dark:text-blue-400">
                “
              </span>
              <span className="min-w-0 max-w-[260px] truncate font-medium">{preview}</span>
              {onSendQuoteToSideQuestion && (
                <button
                  type="button"
                  onClick={() => onSendQuoteToSideQuestion(q)}
                  title={t("composer.quoteSendToSide")}
                  className="shrink-0 rounded p-0.5 text-blue-400 transition-colors hover:bg-blue-200/60 hover:text-blue-700 dark:hover:bg-blue-900/70 dark:hover:text-blue-200 cursor-pointer"
                >
                  <MessageSquareQuote className="h-3 w-3" />
                </button>
              )}
              <button
                type="button"
                onClick={() => onRemoveQuote(q.id)}
                title={t("composer.quoteRemove")}
                aria-label={t("composer.quoteRemove")}
                className="shrink-0 rounded p-0.5 text-blue-400 transition-colors hover:bg-blue-200/60 hover:text-blue-700 dark:hover:bg-blue-900/70 dark:hover:text-blue-200 cursor-pointer"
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
                className="absolute bottom-full left-0 z-[115] mb-2 w-[380px] max-w-[min(440px,calc(100vw-48px))] rounded-2xl border border-zinc-200/90 bg-white/98 p-3.5 text-[12px] leading-relaxed text-zinc-700 shadow-[0_14px_38px_rgba(15,23,42,0.14)] backdrop-blur-md ai4j-popover-anim dark:border-zinc-700/90 dark:bg-[#18181C]/98 dark:text-zinc-200 dark:shadow-[0_14px_38px_rgba(0,0,0,0.5)]"
              >
                <div className="mb-1.5 flex items-center justify-between text-[11px] font-medium text-zinc-400">
                  <span>{t("composer.pastedTextChip", { count: chip.text.length })}</span>
                  <span>{chip.text.split(/\r?\n/).length} lines</span>
                </div>
                <div className="max-h-[220px] overflow-y-auto whitespace-pre-wrap break-words font-mono text-[11.5px] text-zinc-700 dark:text-zinc-300">
                  {chip.text.slice(0, 2400)}
                  {chip.text.length > 2400 ? "\n…" : ""}
                </div>
              </div>
            )}
            <div className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-indigo-200/85 bg-indigo-50/75 px-2.5 py-1 text-[11.5px] text-indigo-700 transition-colors hover:border-indigo-300 dark:border-indigo-800/70 dark:bg-indigo-500/15 dark:text-indigo-300">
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
                  className="shrink-0 rounded p-0.5 text-indigo-400 transition-colors hover:bg-indigo-200/60 hover:text-indigo-700 dark:hover:bg-indigo-900/70 dark:hover:text-indigo-200 cursor-pointer"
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
                className="h-12 w-12 overflow-hidden rounded-xl border border-zinc-200/90 bg-zinc-50 shadow-2xs transition-transform hover:scale-[1.03] dark:border-zinc-700 dark:bg-zinc-900 cursor-pointer"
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
                className="absolute -top-1.5 -right-1.5 flex h-4.5 w-4.5 items-center justify-center rounded-full border border-zinc-200 bg-white text-zinc-500 shadow-xs transition-colors hover:border-rose-300 hover:bg-rose-50 hover:text-rose-600 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-rose-950 dark:hover:text-rose-300 cursor-pointer"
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
            className="inline-flex max-w-[230px] items-center gap-2 rounded-xl border border-zinc-200/90 bg-zinc-50/90 px-2.5 py-1.5 text-[11.5px] text-zinc-700 shadow-2xs dark:border-zinc-700/85 dark:bg-zinc-900/90 dark:text-zinc-200"
          >
            <span
              className={cn(
                "flex h-7 w-7 shrink-0 items-center justify-center rounded-lg",
                isAudio
                  ? "bg-amber-50 text-amber-600 dark:bg-amber-500/15 dark:text-amber-400"
                  : isVideo
                    ? "bg-violet-50 text-violet-600 dark:bg-violet-500/15 dark:text-violet-400"
                    : "bg-blue-50 text-blue-600 dark:bg-blue-500/15 dark:text-blue-400",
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
              <div className="truncate font-medium text-zinc-800 dark:text-zinc-100">
                {att.name || att.type}
              </div>
              {sizeLabel && (
                <div className="mt-0.5 font-mono text-[10px] text-zinc-400">{sizeLabel}</div>
              )}
            </div>
            <button
              type="button"
              onClick={() => onRemoveAttachment(idx)}
              aria-label={t("common.remove")}
              className="shrink-0 rounded p-0.5 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-700 dark:hover:bg-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
            >
              <X className="h-3 w-3" />
            </button>
          </div>
        )
      })}
    </div>
  )
}

/** Unified 3-Section `/` Slash Command Floating Popup: Built-in + Skills + MCP */
export function SlashCommandPopup({
  query,
  items,
  activeIndex,
  onHoverIndex,
  onPick,
}: {
  query: string
  items: SlashCmdItem[]
  activeIndex: number
  onHoverIndex: (idx: number) => void
  onPick: (item: SlashCmdItem) => void
}) {
  const { t } = useTranslation()
  const activeItemRef = useRef<HTMLButtonElement | null>(null)

  useEffect(() => {
    activeItemRef.current?.scrollIntoView({ block: "nearest" })
  }, [activeIndex, items.length])

  const searchTerm = query.replace(/^\//, "")

  // Group while preserving exact flat index order for synchronized keyboard navigation
  const sections: Array<{
    key: string
    label: string
    entries: Array<{ item: SlashCmdItem; flatIdx: number }>
  }> = []
  const sectionOf = (src: SlashCmdItem["source"]) =>
    src === "skill" ? "skills" : src === "mcp" ? "mcp" : "builtin"
  const sectionLabel = (key: string) =>
    key === "skills"
      ? t("composer.slashSectionSkills")
      : key === "mcp"
        ? t("composer.slashSectionMcp")
        : t("composer.slashSectionBuiltin")

  for (let i = 0; i < items.length; i++) {
    const item = items[i]
    const secKey = sectionOf(item.source)
    let bucket = sections.find((s) => s.key === secKey)
    if (!bucket) {
      bucket = { key: secKey, label: sectionLabel(secKey), entries: [] }
      sections.push(bucket)
    }
    bucket.entries.push({ item, flatIdx: i })
  }

  return (
    <div className="absolute right-0 bottom-full left-0 z-40 mb-2 overflow-hidden rounded-2xl border border-zinc-200/90 bg-white/98 shadow-[0_14px_40px_rgba(15,23,42,0.12)] backdrop-blur-md ai4j-popover-anim dark:border-zinc-800 dark:bg-[#161619]/98 dark:shadow-[0_14px_40px_rgba(0,0,0,0.5)]">
      <div className="flex items-center justify-between border-b border-zinc-100 px-3 py-2 text-[11px] dark:border-zinc-800/80">
        <span className="font-medium text-zinc-500 dark:text-zinc-400">{t("composer.slashHeader")}</span>
        <span className="text-[10.5px] text-zinc-400">{t("composer.slashHint")}</span>
      </div>
      <div className="max-h-72 overflow-y-auto p-1.5">
        {items.length === 0 ? (
          <div className="py-6 text-center text-[12px] text-zinc-400">{t("composer.slashEmpty")}</div>
        ) : (
          sections.map((sec, secIdx) => (
            <div key={sec.key} className={cn(secIdx > 0 && "mt-1.5 border-t border-zinc-100 pt-1.5 dark:border-zinc-800/80")}>
              <div className="px-2.5 py-1 text-[10.5px] font-semibold tracking-wide text-zinc-400 uppercase dark:text-zinc-500">
                {sec.label}
              </div>
              {sec.entries.map(({ item, flatIdx }) => {
                const isSelected = flatIdx === activeIndex
                return (
                  <button
                    key={`${item.source}:${item.cmd}`}
                    ref={isSelected ? activeItemRef : undefined}
                    type="button"
                    onMouseEnter={() => onHoverIndex(flatIdx)}
                    onClick={() => onPick(item)}
                    className={cn(
                      "flex w-full items-center justify-between gap-3 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                      isSelected
                        ? "bg-blue-50 text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                        : "text-zinc-700 hover:bg-zinc-100/80 dark:text-zinc-300 dark:hover:bg-zinc-800/70",
                    )}
                  >
                    <span className="flex min-w-0 shrink-0 items-center gap-2 font-mono font-medium">
                      {item.source === "skill" ? (
                        <Code2 className="h-3.5 w-3.5 shrink-0 text-blue-500 dark:text-blue-400" />
                      ) : item.source === "mcp" ? (
                        <Server className="h-3.5 w-3.5 shrink-0 text-emerald-500 dark:text-emerald-400" />
                      ) : item.source === "plugin" ? (
                        <Puzzle className="h-3.5 w-3.5 shrink-0 text-violet-500" />
                      ) : (
                        <Terminal className="h-3.5 w-3.5 shrink-0 opacity-65" />
                      )}
                      <HighlightText text={item.cmd.trim()} query={searchTerm} />
                    </span>
                    <span className="min-w-0 flex-1 truncate text-right text-[11.5px] text-zinc-400">
                      <HighlightText text={item.desc} query={item.source === "skill" || item.source === "mcp" ? "" : searchTerm} />
                    </span>
                  </button>
                )
              })}
            </div>
          ))
        )}
      </div>
    </div>
  )
}

/** Rich `@` Workspace File + MCP Resource Mention Floating Popup */
export function FileMentionPopup({
  token,
  files,
  mcpResources = [],
  loading,
  activeIndex,
  onHoverIndex,
  onPick,
}: {
  token: string
  files: Array<{ path: string; size: number; displayPath?: string; rootName?: string; writable?: boolean }>
  mcpResources?: Array<{ name: string; description: string }>
  loading: boolean
  activeIndex: number
  onHoverIndex: (idx: number) => void
  onPick: (value: string) => void
}) {
  const { t } = useTranslation()
  const activeItemRef = useRef<HTMLButtonElement | null>(null)
  const totalCount = files.length + mcpResources.length

  useEffect(() => {
    activeItemRef.current?.scrollIntoView({ block: "nearest" })
  }, [activeIndex, totalCount])

  return (
    <div className="absolute right-0 bottom-full left-0 z-40 mb-2 overflow-hidden rounded-2xl border border-zinc-200/90 bg-white/98 shadow-[0_14px_40px_rgba(15,23,42,0.12)] backdrop-blur-md ai4j-popover-anim dark:border-zinc-800 dark:bg-[#161619]/98 dark:shadow-[0_14px_40px_rgba(0,0,0,0.5)]">
      <div className="flex items-center justify-between border-b border-zinc-100 px-3 py-2 text-[11px] dark:border-zinc-800/80">
        <span className="inline-flex items-center gap-1.5 font-medium text-zinc-500 dark:text-zinc-400">
          <FolderOpen className="h-3 w-3 text-blue-500" />
          <span>{t("composer.mentionHeader")}</span>
          {token && <span className="rounded bg-zinc-100 px-1.5 font-mono text-[10.5px] dark:bg-zinc-800">@{token}</span>}
        </span>
        <span className="text-[10.5px] text-zinc-400">{t("composer.mentionHint")}</span>
      </div>
      <div className="max-h-64 overflow-y-auto p-1.5">
        {loading && totalCount === 0 ? (
          <div className="flex items-center justify-center gap-2 py-6 text-[12px] text-zinc-400">
            <Loader2 className="h-3.5 w-3.5 animate-spin" />
            <span>{t("composer.mentionLoading")}</span>
          </div>
        ) : totalCount === 0 ? (
          <div className="py-6 text-center text-[12px] text-zinc-400">{t("composer.mentionEmpty")}</div>
        ) : (
          <>
            {files.length > 0 && (
              <div>
                {mcpResources.length > 0 && (
                  <div className="px-2.5 py-1 text-[10.5px] font-semibold tracking-wide text-zinc-400 uppercase dark:text-zinc-500">
                    {t("composer.mentionSectionFiles")}
                  </div>
                )}
                {files.map((f, idx) => {
                  const shown = (f.displayPath || f.path).replace(/\\/g, "/")
                  const parts = shown.split("/")
                  const basename = parts.pop() || shown
                  const dir = parts.join("/")
                  const isSelected = idx === activeIndex
                  return (
                    <button
                      key={f.path}
                      ref={isSelected ? activeItemRef : undefined}
                      type="button"
                      onMouseEnter={() => onHoverIndex(idx)}
                      onClick={() => onPick(f.path)}
                      className={cn(
                        "flex w-full items-center gap-2 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                        isSelected ? "bg-blue-50 text-blue-700 dark:bg-blue-500/16 dark:text-blue-300" : "text-zinc-700 hover:bg-zinc-100/80 dark:text-zinc-300 dark:hover:bg-zinc-800/70",
                      )}
                    >
                      <WorkspaceFileIcon fileName={basename} className="h-4 w-4 shrink-0" />
                      <span className="shrink-0 text-[12.5px] font-medium"><HighlightText text={basename} query={token} /></span>
                      {dir && <span className="min-w-0 flex-1 truncate font-mono text-[11px] text-zinc-400"><HighlightText text={dir} query={token} /></span>}
                      {f.rootName && <span className="shrink-0 rounded bg-zinc-200/75 px-1.5 py-0.5 text-[10px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">{f.rootName}</span>}
                    </button>
                  )
                })}
              </div>
            )}
            {mcpResources.length > 0 && (
              <div className={cn(files.length > 0 && "mt-1.5 border-t border-zinc-100 pt-1.5 dark:border-zinc-800/80")}>
                <div className="px-2.5 py-1 text-[10.5px] font-semibold tracking-wide text-zinc-400 uppercase dark:text-zinc-500">
                  {t("composer.mentionSectionMcp")}
                </div>
                {mcpResources.map((res, rIdx) => {
                  const flatIdx = files.length + rIdx
                  const isSelected = flatIdx === activeIndex
                  const value = `mcp:${res.name}`
                  return (
                    <button
                      key={value}
                      ref={isSelected ? activeItemRef : undefined}
                      type="button"
                      onMouseEnter={() => onHoverIndex(flatIdx)}
                      onClick={() => onPick(value)}
                      className={cn(
                        "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                        isSelected
                          ? "bg-blue-50 text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                          : "text-zinc-700 hover:bg-zinc-100/80 dark:text-zinc-300 dark:hover:bg-zinc-800/70",
                      )}
                    >
                      <span className="inline-flex shrink-0 items-center gap-2 font-mono text-[12.5px] font-medium">
                        <Server className="h-3.5 w-3.5 shrink-0 text-violet-500" />
                        <HighlightText text={value} query={token} />
                      </span>
                      <span className="min-w-0 flex-1 truncate text-right text-[11px] text-zinc-400">
                        {res.description}
                      </span>
                    </button>
                  )
                })}
              </div>
            )}
          </>
        )}
      </div>
    </div>
  )
}
