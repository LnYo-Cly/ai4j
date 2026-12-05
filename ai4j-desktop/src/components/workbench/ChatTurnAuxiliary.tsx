import {
  Check,
  ChevronDown,
  ChevronUp,
  Copy,
  Edit3,
  FileAudio,
  FileText,
  FileVideo,
  GitBranch,
  MessagesSquare,
  Scissors,
  Undo2,
} from "lucide-react"
import React from "react"
import { useTranslation } from "react-i18next"
import {
  ContextInjectionBlock,
  splitContextInjections,
} from "@/components/ai/AgentBlocks"
import type { LightboxImageInfo } from "@/components/ai/AssistantTimelineBlocks"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { QuotedTurnCard, splitLeadingQuotedBlocks } from "@/components/ai/SelectionQuoteToolbar"
import { Badge } from "@/components/ui/badge"
import {
  mergeTurnAttachments,
  parseAttachmentMarkup,
  resolveAttachmentPreviewUrl,
} from "@/lib/attachmentBlocks"
import { isInternalHiddenContextSource } from "@/lib/studioGuards"
import { cn, formatTokens } from "@/lib/utils"
import { SlotListView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { ChatTurn, SkillItem } from "@/types"

function renderUserBodyWithSkills(
  bodyText: string,
  skillsByName: Map<string, SkillItem>,
  onOpenWorkspaceFile: (path: string) => void,
): React.ReactNode {
  if (skillsByName.size === 0 || !bodyText.includes("/")) {
    return bodyText
  }
  const parts: React.ReactNode[] = []
  const regex = /(^|[\s\n])(\/[a-zA-Z0-9][a-zA-Z0-9._:-]*)/g
  let lastIdx = 0
  let match: RegExpExecArray | null
  while ((match = regex.exec(bodyText)) !== null) {
    const prefix = match[1]
    const token = match[2]
    const skillName = token.slice(1).toLowerCase()
    const matchedSkill = skillsByName.get(skillName)
    if (!matchedSkill) continue
    const tokenStart = match.index + prefix.length
    if (tokenStart > lastIdx) {
      parts.push(bodyText.slice(lastIdx, tokenStart))
    }
    parts.push(
      <button
        key={`skill-${tokenStart}-${token}`}
        type="button"
        onClick={() => onOpenWorkspaceFile(matchedSkill.path)}
        title={`${matchedSkill.description || matchedSkill.name}\n${matchedSkill.path}`}
        className="mx-0.5 inline-flex items-center gap-1 align-middle rounded-md bg-zinc-200/85 px-1.5 py-[1px] text-[13px] font-medium text-zinc-900 transition-colors hover:bg-zinc-300/85 dark:bg-zinc-700/85 dark:text-zinc-100 dark:hover:bg-zinc-600/85 cursor-pointer"
      >
        <MessagesSquare className="h-3.5 w-3.5 shrink-0 text-zinc-500 dark:text-zinc-300" />
        <span>{matchedSkill.name}</span>
      </button>,
    )
    lastIdx = tokenStart + token.length
  }
  if (parts.length === 0) return bodyText
  if (lastIdx < bodyText.length) {
    parts.push(bodyText.slice(lastIdx))
  }
  return parts
}

export function CompactTurnRow({
  turn,
  turnSpacingClass,
  expandedCompact,
  onToggleCompact,
}: {
  turn: ChatTurn
  turnSpacingClass: string
  expandedCompact: boolean
  onToggleCompact: (turnId: string) => void
}) {
  const cp = turn.compact ?? {
    compactionId: turn.id,
    beforeTokens: 0,
    afterTokens: 0,
    summary: turn.text,
  }
  const savedPct =
    cp.beforeTokens > 0
      ? Math.max(0, Math.round((1 - cp.afterTokens / cp.beforeTokens) * 100))
      : 0
  const summaryText = (cp.summary || turn.text || "").trim()

  return (
    <div className={cn(turnSpacingClass, "space-y-2.5")}>
      <div className="flex items-center gap-3">
        <div className="h-px flex-1 bg-zinc-200/80 dark:bg-zinc-800" />
        <button
          type="button"
          onClick={() => onToggleCompact(turn.id)}
          className="inline-flex max-w-full flex-wrap items-center justify-center gap-1.5 rounded-full border border-teal-200/80 bg-teal-50/60 px-3 py-1 text-[11.5px] text-teal-800 shadow-2xs transition-colors hover:border-teal-300 hover:bg-teal-50 dark:border-teal-900/70 dark:bg-teal-500/12 dark:text-teal-200 dark:hover:border-teal-800 dark:hover:bg-teal-500/16 cursor-pointer"
        >
          <Scissors className="h-3 w-3 shrink-0 text-teal-600 dark:text-teal-400" />
          <span className="font-medium">上下文已压缩</span>
          {cp.beforeTokens > 0 || cp.afterTokens > 0 ? (
            <span className="font-mono text-[11px] text-teal-700/90 dark:text-teal-300/90">
              · {formatTokens(cp.beforeTokens)} → {formatTokens(cp.afterTokens)} tok
              {savedPct > 0 ? ` (-${savedPct}%)` : ""}
            </span>
          ) : null}
          {cp.automatic && (
            <span className="rounded-full bg-teal-100/90 px-1.5 py-0.5 text-[10px] font-medium text-teal-700 dark:bg-teal-900/70 dark:text-teal-300">
              自动
            </span>
          )}
          {cp.fallbackSummary && (
            <span className="rounded-full bg-amber-100/90 px-1.5 py-0.5 text-[10px] font-medium text-amber-800 dark:bg-amber-500/16 dark:text-amber-300">
              降级摘要
            </span>
          )}
          <span className="inline-flex items-center gap-0.5 pl-0.5 text-[11px] text-teal-600/90 dark:text-teal-400">
            <span>{expandedCompact ? "收起" : "查看摘要"}</span>
            {expandedCompact ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
          </span>
        </button>
        <div className="h-px flex-1 bg-zinc-200/80 dark:bg-zinc-800" />
      </div>

      {expandedCompact && (
        <div className="rounded-xl border border-teal-200/70 bg-teal-50/40 p-3.5 text-[12.5px] dark:border-teal-900/60 dark:bg-teal-500/12">
          <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2 border-b border-teal-200/60 pb-2 text-[11px] dark:border-teal-900/50">
            <div className="flex flex-wrap items-center gap-1.5">
              {cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined && (
                <span className="rounded-md border border-teal-200/80 bg-white/80 px-2 py-0.5 font-mono text-teal-800 dark:border-teal-900/70 dark:bg-[#161619] dark:text-teal-200">
                  消息条数 {cp.beforeItemCount} → {cp.afterItemCount}
                </span>
              )}
              {cp.strategy && (
                <span className="rounded-md border border-teal-200/80 bg-white/80 px-2 py-0.5 font-mono text-teal-800 dark:border-teal-900/70 dark:bg-[#161619] dark:text-teal-200">
                  策略：{cp.strategy}
                </span>
              )}
              <span className="rounded-md bg-teal-100/80 px-2 py-0.5 text-teal-700 dark:bg-teal-900/60 dark:text-teal-300">
                {cp.automatic ? "自动触发" : "手动触发"}
              </span>
              {cp.fallbackSummary && (
                <span className="rounded-md bg-amber-100/90 px-2 py-0.5 text-amber-800 dark:bg-amber-500/16 dark:text-amber-300">
                  降级摘要
                </span>
              )}
            </div>
            {turn.timestamp && (
              <span className="font-mono text-[10.5px] text-zinc-400">{turn.timestamp}</span>
            )}
          </div>
          {summaryText ? (
            <div className="prose-sm max-w-none overflow-x-auto text-zinc-700 dark:text-zinc-200">
              <MarkdownRenderer content={summaryText} />
            </div>
          ) : (
            <div className="text-[12px] text-zinc-500 dark:text-zinc-400">
              已生成压缩检查点，较早对话上下文已折叠。
            </div>
          )}
        </div>
      )}
    </div>
  )
}

export function UserTurnRow({
  turn,
  turnSpacingClass,
  hasFollowingAssistant,
  copied,
  busy,
  skillsByName,
  slotRegistry,
  sharedSlotProps,
  onCopyTurnText,
  onRequestRewind,
  onRequestFork,
  onEditResend,
  onDisablePlugin,
  onOpenWorkspaceFile,
  resolveRawFileUrl,
  onZoomImage,
}: {
  turn: ChatTurn
  turnSpacingClass: string
  hasFollowingAssistant: boolean
  copied: boolean
  busy: boolean
  skillsByName: Map<string, SkillItem>
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  onCopyTurnText: (turnId: string, text: string, toastMsg: string) => void
  onRequestRewind: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onRequestFork: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onEditResend: (text: string) => void
  onDisablePlugin: (pluginId: string) => void
  onOpenWorkspaceFile: (path: string) => void
  resolveRawFileUrl?: (path: string, download?: boolean) => string
  onZoomImage: (img: LightboxImageInfo) => void
}) {
  const { t } = useTranslation()
  const { contexts: inlineCtxs, cleanText: withoutContexts } = splitContextInjections(turn.text)
  const { cleanText, attachments: inlineAttachments } = parseAttachmentMarkup(withoutContexts)
  const mergedAttachments = mergeTurnAttachments(turn.attachments, inlineAttachments)
  const mergedContexts = [...(turn.contexts || [])]
  for (const ic of inlineCtxs) {
    if (!mergedContexts.some((c) => c.source.toLowerCase() === ic.source.toLowerCase())) {
      mergedContexts.push(ic)
    }
  }
  const visibleContexts = !hasFollowingAssistant
    ? mergedContexts.filter((ctx) => !isInternalHiddenContextSource(ctx.source))
    : []

  return (
    <div data-turn-anchor={turn.id} className={cn(turnSpacingClass, "group scroll-mt-4")}>
      <div className="flex flex-col items-end">
        {mergedAttachments.length > 0 && (
          <div className="mb-1.5 flex flex-wrap justify-end gap-2">
            {mergedAttachments.map((att, idx) => {
              const previewUrl = resolveAttachmentPreviewUrl(att, resolveRawFileUrl)
              const downloadUrl = att.path && resolveRawFileUrl ? resolveRawFileUrl(att.path, true) : undefined
              return att.type === "IMAGE" && previewUrl ? (
                <button
                  key={idx}
                  type="button"
                  onClick={() =>
                    onZoomImage({
                      src: previewUrl,
                      name: att.name || "image",
                      path: att.path,
                      downloadUrl,
                    })
                  }
                  className="overflow-hidden rounded-xl border border-zinc-200/90 bg-white shadow-2xs transition-transform hover:scale-[1.02] dark:border-zinc-800 dark:bg-zinc-900 cursor-pointer"
                >
                  <img
                    src={previewUrl}
                    alt={att.name || "image"}
                    className="max-h-36 max-w-[200px] object-cover"
                  />
                </button>
              ) : (
                <Badge key={idx} variant="outline" className="py-1 text-[11px]">
                  {att.type === "AUDIO" ? (
                    <FileAudio className="h-3 w-3 text-amber-500" />
                  ) : att.type === "VIDEO" ? (
                    <FileVideo className="h-3 w-3 text-violet-500" />
                  ) : (
                    <FileText className="h-3 w-3 text-zinc-500" />
                  )}
                  <span>{att.name || att.type}</span>
                </Badge>
              )
            })}
          </div>
        )}
        {cleanText &&
          (() => {
            const { quotes, body } = splitLeadingQuotedBlocks(cleanText)
            return (
              <>
                {quotes.map((qText, qIdx) => (
                  <div key={`${turn.id}-q-${qIdx}`} className={cn(qIdx > 0 && "mt-1.5", body && "mb-1.5")}>
                    <QuotedTurnCard quote={qText} />
                  </div>
                ))}
                {body && (
                  <div className="min-w-0 max-w-[82%] rounded-2xl bg-zinc-100/95 px-4 py-2.5 text-[14px] leading-relaxed text-zinc-900 whitespace-pre-wrap break-words [overflow-wrap:anywhere] dark:bg-zinc-800/90 dark:text-zinc-100">
                    {renderUserBodyWithSkills(body, skillsByName, onOpenWorkspaceFile)}
                  </div>
                )}
              </>
            )
          })()}
        {cleanText && (
          <div className="mt-1.5 -mr-2 flex items-center justify-end gap-0.5 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100">
            <button
              type="button"
              onClick={() => onCopyTurnText(turn.id, cleanText, "已复制消息")}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              {copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
              <span>{copied ? "已复制" : "复制"}</span>
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => {
                const rawTurnId = turn.id.endsWith("-u") ? turn.id.slice(0, -2) : turn.id
                onRequestRewind({ turnId: turn.id, rawTurnId, userText: cleanText })
              }}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 disabled:opacity-45 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              <Undo2 className="h-3.5 w-3.5" />
              <span>{t("chat.rewindAction")}</span>
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => {
                const rawTurnId = turn.id.endsWith("-u") ? turn.id.slice(0, -2) : turn.id
                onRequestFork({ turnId: turn.id, rawTurnId, userText: cleanText })
              }}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 disabled:opacity-45 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              <GitBranch className="h-3.5 w-3.5" />
              <span>{t("chat.forkAction")}</span>
            </button>
            <button
              type="button"
              onClick={() => onEditResend(cleanText)}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
            >
              <Edit3 className="h-3.5 w-3.5" />
              <span>编辑重发</span>
            </button>
            <SlotListView
              registry={slotRegistry}
              slotId="message.user.actions"
              props={{ ...sharedSlotProps, turn, text: cleanText }}
              compact
              onDisablePlugin={onDisablePlugin}
            />
          </div>
        )}
      </div>
      {visibleContexts.length > 0 && (
        <div className="mt-2 space-y-0.5">
          {visibleContexts.map((ctx, cIdx) => (
            <ContextInjectionBlock key={`${turn.id}-ctx-${cIdx}`} block={ctx} />
          ))}
        </div>
      )}
    </div>
  )
}
