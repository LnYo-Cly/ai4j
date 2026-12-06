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
import React, { useState } from "react"
import { useTranslation } from "react-i18next"
import { ContextInjectionBlock, splitContextInjections } from "@/components/ai/AgentBlocks"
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

const LONG_PROMPT_LINE_THRESHOLD = 8

interface UserBodySegment {
  kind: "text" | "code"
  content: string
  lang?: string
}

function splitUserFencedCode(body: string): UserBodySegment[] {
  if (!body.includes("```")) {
    return [{ kind: "text", content: body }]
  }
  const segments: UserBodySegment[] = []
  const re = /```([a-zA-Z0-9_+-]*)[ \t]*\n([\s\S]*?)```/g
  let lastIdx = 0
  let match: RegExpExecArray | null
  while ((match = re.exec(body)) !== null) {
    if (match.index > lastIdx) {
      const before = body.slice(lastIdx, match.index)
      if (before) segments.push({ kind: "text", content: before })
    }
    segments.push({
      kind: "code",
      lang: match[1]?.trim() || undefined,
      content: match[2].replace(/\n$/, ""),
    })
    lastIdx = match.index + match[0].length
  }
  if (lastIdx < body.length) {
    segments.push({ kind: "text", content: body.slice(lastIdx) })
  }
  return segments.length > 0 ? segments : [{ kind: "text", content: body }]
}

function renderUserTextWithSkills(
  bodyText: string,
  skillsByName: Map<string, SkillItem>,
  onOpenWorkspaceFile: (path: string) => void,
): React.ReactNode {
  if (!skillsByName || skillsByName.size === 0 || !bodyText.includes("/")) {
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
        className="mx-0.5 inline-flex items-center gap-1 align-middle rounded-md bg-[var(--ai4j-skill-soft)] px-1.5 py-[1px] text-[13px] font-medium text-[var(--ai4j-skill)] transition-colors hover:opacity-85 cursor-pointer"
      >
        <MessagesSquare className="h-3.5 w-3.5 shrink-0" />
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

function renderUserBodyContent(
  bodyText: string,
  skillsByName: Map<string, SkillItem>,
  onOpenWorkspaceFile: (path: string) => void,
): React.ReactNode {
  const segments = splitUserFencedCode(bodyText)
  if (segments.length === 1 && segments[0].kind === "text") {
    return renderUserTextWithSkills(segments[0].content, skillsByName, onOpenWorkspaceFile)
  }
  return (
    <div className="space-y-2">
      {segments.map((seg, i) =>
        seg.kind === "code" ? (
          <div
            key={`code-${i}`}
            className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-left"
          >
            {seg.lang && (
              <div className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                {seg.lang}
              </div>
            )}
            <pre className="max-h-56 overflow-x-auto px-3 py-2 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre">
              <code>{seg.content}</code>
            </pre>
          </div>
        ) : (
          <div key={`txt-${i}`} className="whitespace-pre-wrap break-words [overflow-wrap:anywhere]">
            {renderUserTextWithSkills(seg.content.replace(/^\n+|\n+$/g, ""), skillsByName, onOpenWorkspaceFile)}
          </div>
        ),
      )}
    </div>
  )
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
  const { t } = useTranslation()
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
        <div className="h-px flex-1 bg-[var(--ai4j-border-subtle)]" />
        <button
          type="button"
          onClick={() => onToggleCompact(turn.id)}
          className="inline-flex max-w-full flex-wrap items-center justify-center gap-1.5 rounded-full border border-teal-500/30 bg-teal-500/10 px-3 py-1 text-[11.5px] text-teal-800 shadow-2xs transition-colors hover:bg-teal-500/15 dark:text-teal-200 cursor-pointer"
        >
          <Scissors className="h-3 w-3 shrink-0 text-teal-600 dark:text-teal-400" />
          <span className="font-medium">{t("compactTurn.title")}</span>
          {cp.beforeTokens > 0 || cp.afterTokens > 0 ? (
            <span className="font-mono text-[11px] opacity-90">
              · {formatTokens(cp.beforeTokens)} → {formatTokens(cp.afterTokens)} tok
              {savedPct > 0 ? ` (-${savedPct}%)` : ""}
            </span>
          ) : null}
          {cp.automatic && (
            <span className="rounded-full bg-teal-500/15 px-1.5 py-0.5 text-[10px] font-medium">
              {t("compactTurn.automaticBadge")}
            </span>
          )}
          {cp.fallbackSummary && (
            <span className="rounded-full bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-medium text-amber-800 dark:text-amber-300">
              {t("compactTurn.fallbackBadge")}
            </span>
          )}
          <span className="inline-flex items-center gap-0.5 pl-0.5 text-[11px] text-teal-600 dark:text-teal-400">
            <span>{expandedCompact ? t("compactTurn.collapse") : t("compactTurn.viewSummary")}</span>
            {expandedCompact ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
          </span>
        </button>
        <div className="h-px flex-1 bg-[var(--ai4j-border-subtle)]" />
      </div>

      {expandedCompact && (
        <div className="rounded-xl border border-teal-500/25 bg-teal-500/10 p-3.5 text-[12.5px]">
          <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2 border-b border-teal-500/20 pb-2 text-[11px]">
            <div className="flex flex-wrap items-center gap-1.5">
              {cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined && (
                <span className="rounded-md border border-teal-500/25 bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-teal-800 dark:text-teal-200">
                  {t("compactTurn.messageCount", {
                    before: cp.beforeItemCount,
                    after: cp.afterItemCount,
                  })}
                </span>
              )}
              {cp.strategy && (
                <span className="rounded-md border border-teal-500/25 bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-teal-800 dark:text-teal-200">
                  {t("compactTurn.strategy", { strategy: cp.strategy })}
                </span>
              )}
              <span className="rounded-md bg-teal-500/15 px-2 py-0.5 text-teal-700 dark:text-teal-300">
                {cp.automatic ? t("compactTurn.autoTrigger") : t("compactTurn.manualTrigger")}
              </span>
              {cp.fallbackSummary && (
                <span className="rounded-md bg-amber-500/15 px-2 py-0.5 text-amber-800 dark:text-amber-300">
                  {t("compactTurn.fallbackBadge")}
                </span>
              )}
            </div>
            {turn.timestamp && (
              <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{turn.timestamp}</span>
            )}
          </div>
          {summaryText ? (
            <div className="prose-sm max-w-none overflow-x-auto text-[var(--ai4j-text-primary)]">
              <MarkdownRenderer content={summaryText} />
            </div>
          ) : (
            <div className="text-[12px] text-[var(--ai4j-text-muted)]">
              {t("compactTurn.emptyFallback")}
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
  const [promptExpanded, setPromptExpanded] = useState(false)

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
                  className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs transition-transform hover:scale-[1.02] cursor-pointer"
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
                    <FileText className="h-3 w-3 text-[var(--ai4j-text-muted)]" />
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
            const bodyLines = body ? body.split(/\r?\n/) : []
            const isLongPrompt = bodyLines.length > LONG_PROMPT_LINE_THRESHOLD
            const isFolded = isLongPrompt && !promptExpanded
            return (
              <>
                {quotes.map((qText, qIdx) => (
                  <div key={`${turn.id}-q-${qIdx}`} className={cn(qIdx > 0 && "mt-1.5", body && "mb-1.5")}>
                    <QuotedTurnCard quote={qText} />
                  </div>
                ))}
                {body && (
                  <div className="min-w-0 max-w-[82%] rounded-2xl bg-[var(--ai4j-surface-2)] px-4 py-2.5 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre-wrap break-words [overflow-wrap:anywhere]">
                    <div className={cn("relative", isFolded && "max-h-[11.5rem] overflow-hidden")}>
                      {renderUserBodyContent(body, skillsByName, onOpenWorkspaceFile)}
                      {isFolded && (
                        <div className="pointer-events-none absolute inset-x-0 bottom-0 h-10 bg-gradient-to-t from-[var(--ai4j-surface-2)] to-transparent" />
                      )}
                    </div>
                    {isLongPrompt && (
                      <button
                        type="button"
                        data-testid="user-turn-expand-btn"
                        onClick={() => setPromptExpanded((v) => !v)}
                        className="mt-1.5 inline-flex items-center gap-1 text-[11.5px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
                      >
                        {promptExpanded ? (
                          <>
                            <ChevronUp className="h-3.5 w-3.5" />
                            <span>{t("turnActions.collapsePrompt")}</span>
                          </>
                        ) : (
                          <>
                            <ChevronDown className="h-3.5 w-3.5" />
                            <span>{t("turnActions.expandFullPrompt", { lines: bodyLines.length })}</span>
                          </>
                        )}
                      </button>
                    )}
                  </div>
                )}
              </>
            )
          })()}
        {cleanText && (
          <div className="mt-1.5 -mr-2 flex items-center justify-end gap-0.5 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100">
            <button
              type="button"
              onClick={() => onCopyTurnText(turn.id, cleanText, t("turnActions.copiedMessage"))}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
              <span>{copied ? t("turnActions.copied") : t("turnActions.copy")}</span>
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => {
                const rawTurnId = turn.id.endsWith("-u") ? turn.id.slice(0, -2) : turn.id
                onRequestRewind({ turnId: turn.id, rawTurnId, userText: cleanText })
              }}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-45 cursor-pointer"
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
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-45 cursor-pointer"
            >
              <GitBranch className="h-3.5 w-3.5" />
              <span>{t("chat.forkAction")}</span>
            </button>
            <button
              type="button"
              onClick={() => onEditResend(cleanText)}
              className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <Edit3 className="h-3.5 w-3.5" />
              <span>{t("turnActions.editResend")}</span>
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
