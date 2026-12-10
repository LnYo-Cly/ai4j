import {
  Check, ChevronDown, ChevronUp, Copy, Database, Edit3, FileAudio, FileText, FileVideo,
  GitBranch, MessagesSquare, RotateCcw, Scissors, ThumbsDown, ThumbsUp, Undo2,
} from "lucide-react"
import React, { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { A2uiSurfaceState } from "@/a2ui/types"
import { A2uiSurfaceRenderer } from "@/components/a2ui/A2uiSurfaceRenderer"
import { A2uiTurnSurfaces, type A2uiTurnCallbacks } from "@/components/a2ui/A2uiTurnSurfaces"
import { ContextInjectionBlock, splitContextInjections, ToolCallCard, type ChatProcessMode } from "@/components/ai/AgentBlocks"
import { extractTurnSources, SourcesBlock } from "@/components/ai/CitationBlocks"
import { ArtifactDeliverableCard, TurnImageGallery } from "@/components/ai/DeliverableCard"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { QuotedTurnCard, splitLeadingQuotedBlocks } from "@/components/ai/SelectionQuoteToolbar"
import { extractTurnChangedFiles, TurnChangedFilesCard } from "@/components/ai/TurnChangedFilesCard"
import { WebSearchToolCard } from "@/components/ai/WebSearchToolCard"
import { Badge } from "@/components/ui/badge"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { AgentLoopFoldBlock, partitionAssistantTimeline } from "@/components/workbench/AgentLoopFoldBlock"
import { useStreamingTurnOverlay } from "@/hooks/useStreamingTurnOverlay"
import { partitionTurnA2uiSurfaces } from "@/lib/a2uiTimeline"
import { mergeTurnAttachments, parseAttachmentMarkup, resolveAttachmentPreviewUrl } from "@/lib/attachmentBlocks"
import { mergeTurnWithStreamingOverlay, type StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { isInternalHiddenContextSource } from "@/lib/studioGuards"
import { cn, formatDuration, formatTokens } from "@/lib/utils"
import { isWebToolVerb } from "@/lib/webSearchParser"
import { SlotKeyedView, SlotListView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { ChatTimelineItem, ChatToolCall, ChatTurn, ContextInjectionItem, DeliverableItem, ExternalAppTarget, SkillItem } from "@/types"
import type { KnowledgeCitationItem } from "@/types/knowledge"

export interface LightboxImageInfo { src: string; name: string; path?: string; downloadUrl?: string }

export interface ChatTurnItemProps {
  turn: ChatTurn
  turnSpacingClass: string
  streamingStore: StreamingDeltaStore
  hasFollowingAssistant: boolean
  precedingUserPrompt: string
  inheritedContexts: ContextInjectionItem[]
  isLatestAssistant: boolean
  turnDeliverables: DeliverableItem[]
  expandedCompact: boolean
  copied: boolean
  usageOpen: boolean
  feedback?: "up" | "down"
  busy: boolean
  busyElapsedSec?: number
  chatProcessMode: ChatProcessMode
  skillsByName: Map<string, SkillItem>
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  onToggleCompact: (turnId: string) => void
  onCopyTurnText: (turnId: string, text: string, toastMsg: string) => void
  onRequestRewind: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onRequestFork: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onEditResend: (text: string) => void
  onRegenerate: (prompt: string) => void
  onContinueErrorTurn: () => void
  onToggleFeedback: (turnId: string, value: "up" | "down") => void
  onToggleUsage: (turnId: string) => void
  onDisablePlugin: (pluginId: string) => void
  onOpenWorkspaceFile: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean; preferDownload?: boolean }) => void
  onReviewChanges?: () => void
  onOpenInApp: (filePath: string, app: ExternalAppTarget, line?: number) => void
  resolveRawFileUrl: (path: string, download?: boolean) => string
  onZoomImage: (img: LightboxImageInfo) => void
  onPreviewDeliverable: (item: DeliverableItem) => void
  a2uiSurfaces?: A2uiSurfaceState[]
  a2uiCallbacks?: A2uiTurnCallbacks
  knowledgeCitations?: KnowledgeCitationItem[]
  resolveKnowledgeMediaUrl?: (url: string) => string
  onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
}

const ACTION_BTN_CLS = "inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-45 cursor-pointer"

function renderUserTextWithSkills(bodyText: string, skillsByName: Map<string, SkillItem>, onOpenFile: (p: string) => void): React.ReactNode {
  if (!skillsByName || skillsByName.size === 0 || !bodyText.includes("/")) return bodyText
  const parts: React.ReactNode[] = []
  const re = /(^|[\s\n])(\/[a-zA-Z0-9][a-zA-Z0-9._:-]*)/g
  let lastIdx = 0, m: RegExpExecArray | null
  while ((m = re.exec(bodyText)) !== null) {
    const skill = skillsByName.get(m[2].slice(1).toLowerCase())
    if (!skill) continue
    const start = m.index + m[1].length
    if (start > lastIdx) parts.push(bodyText.slice(lastIdx, start))
    parts.push(
      <button key={`sk-${start}`} type="button" onClick={() => onOpenFile(skill.path)} title={`${skill.description || skill.name}\n${skill.path}`} className="mx-0.5 inline-flex items-center gap-1 align-middle rounded-md bg-[var(--ai4j-skill-soft)] px-1.5 py-[1px] text-[13px] font-medium text-[var(--ai4j-skill)] hover:opacity-85 cursor-pointer">
        <MessagesSquare className="h-3.5 w-3.5 shrink-0" /><span>{skill.name}</span>
      </button>,
    )
    lastIdx = start + m[2].length
  }
  if (parts.length === 0) return bodyText
  if (lastIdx < bodyText.length) parts.push(bodyText.slice(lastIdx))
  return parts
}

function renderUserBody(body: string, skillsByName: Map<string, SkillItem>, onOpenFile: (p: string) => void): React.ReactNode {
  if (!body.includes("```")) return renderUserTextWithSkills(body, skillsByName, onOpenFile)
  const segs: Array<{ kind: "text" | "code"; content: string; lang?: string }> = []
  const re = /```([a-zA-Z0-9_+-]*)[ \t]*\n([\s\S]*?)```/g
  let last = 0, m: RegExpExecArray | null
  while ((m = re.exec(body)) !== null) {
    if (m.index > last) segs.push({ kind: "text", content: body.slice(last, m.index) })
    segs.push({ kind: "code", lang: m[1]?.trim() || undefined, content: m[2].replace(/\n$/, "") })
    last = m.index + m[0].length
  }
  if (last < body.length) segs.push({ kind: "text", content: body.slice(last) })
  if (segs.length <= 1 && segs[0]?.kind !== "code") return renderUserTextWithSkills(body, skillsByName, onOpenFile)
  return (
    <div className="space-y-2">
      {segs.map((s, i) => s.kind === "code" ? (
        <div key={i} className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-left">
          {s.lang && <div className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{s.lang}</div>}
          <pre className="max-h-56 overflow-x-auto px-3 py-2 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre"><code>{s.content}</code></pre>
        </div>
      ) : (
        <div key={i} className="whitespace-pre-wrap break-words [overflow-wrap:anywhere]">{renderUserTextWithSkills(s.content.replace(/^\n+|\n+$/g, ""), skillsByName, onOpenFile)}</div>
      ))}
    </div>
  )
}

export function CompactTurnRow({
  turn, turnSpacingClass, expandedCompact, onToggleCompact,
}: { turn: ChatTurn; turnSpacingClass: string; expandedCompact: boolean; onToggleCompact: (turnId: string) => void }) {
  const { t } = useTranslation()
  const cp = turn.compact ?? { compactionId: turn.id, beforeTokens: 0, afterTokens: 0, summary: turn.text }
  const summaryText = (cp.summary || turn.text || "").trim()
  return (
    <div className={cn(turnSpacingClass, "space-y-2.5")}>
      <div className="flex items-center gap-3">
        <div className="h-px flex-1 bg-[var(--ai4j-border-subtle)]" />
        <button type="button" onClick={() => onToggleCompact(turn.id)} className="inline-flex max-w-full flex-wrap items-center justify-center gap-1.5 rounded-full border border-teal-500/30 bg-teal-500/10 px-3 py-1 text-[11.5px] text-teal-800 shadow-2xs transition-colors hover:bg-teal-500/15 dark:text-teal-200 cursor-pointer">
          <Scissors className="h-3 w-3 shrink-0 text-teal-600 dark:text-teal-400" />
          <span className="font-medium">{t("compactTurn.title")}</span>
          {(cp.beforeTokens > 0 || cp.afterTokens > 0) && <span className="font-mono text-[11px] opacity-90">· {formatTokens(cp.beforeTokens)} → {formatTokens(cp.afterTokens)} tok</span>}
          {cp.automatic && <span className="rounded-full bg-teal-500/15 px-1.5 py-0.5 text-[10px] font-medium">{t("compactTurn.automaticBadge")}</span>}
          {cp.fallbackSummary && <span className="rounded-full bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-medium text-amber-800 dark:text-amber-300">{t("compactTurn.fallbackBadge")}</span>}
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
              {cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined && <span className="rounded-md border border-teal-500/25 bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-teal-800 dark:text-teal-200">{t("compactTurn.messageCount", { before: cp.beforeItemCount, after: cp.afterItemCount })}</span>}
              {cp.strategy && <span className="rounded-md border border-teal-500/25 bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-teal-800 dark:text-teal-200">{t("compactTurn.strategy", { strategy: cp.strategy })}</span>}
              <span className="rounded-md bg-teal-500/15 px-2 py-0.5 text-teal-700 dark:text-teal-300">{cp.automatic ? t("compactTurn.autoTrigger") : t("compactTurn.manualTrigger")}</span>
            </div>
            {turn.timestamp && <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{turn.timestamp}</span>}
          </div>
          {summaryText ? <div className="prose-sm max-w-none overflow-x-auto text-[var(--ai4j-text-primary)]"><MarkdownRenderer content={summaryText} /></div> : <div className="text-[12px] text-[var(--ai4j-text-muted)]">{t("compactTurn.emptyFallback")}</div>}
        </div>
      )}
    </div>
  )
}

export function UserTurnRow({
  turn, turnSpacingClass, hasFollowingAssistant, copied, busy, skillsByName, slotRegistry, sharedSlotProps,
  onCopyTurnText, onRequestRewind, onRequestFork, onEditResend, onDisablePlugin, onOpenWorkspaceFile, resolveRawFileUrl, onZoomImage,
}: {
  turn: ChatTurn; turnSpacingClass: string; hasFollowingAssistant: boolean; copied: boolean; busy: boolean
  skillsByName: Map<string, SkillItem>; slotRegistry: UiSlotRegistry; sharedSlotProps: Record<string, unknown>
  onCopyTurnText: (turnId: string, text: string, toastMsg: string) => void
  onRequestRewind: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onRequestFork: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onEditResend: (text: string) => void; onDisablePlugin: (pluginId: string) => void
  onOpenWorkspaceFile: (path: string) => void; resolveRawFileUrl?: (path: string, download?: boolean) => string
  onZoomImage: (img: LightboxImageInfo) => void
}) {
  const { t } = useTranslation()
  const [promptExpanded, setPromptExpanded] = useState(false)
  const { contexts: inlineCtxs, cleanText: withoutCtx } = splitContextInjections(turn.text)
  const { cleanText, attachments: inlineAtts } = parseAttachmentMarkup(withoutCtx)
  const mergedAtts = mergeTurnAttachments(turn.attachments, inlineAtts)
  const mergedCtxs = [...(turn.contexts || [])]
  for (const ic of inlineCtxs) if (!mergedCtxs.some((c) => c.source.toLowerCase() === ic.source.toLowerCase())) mergedCtxs.push(ic)
  const visibleCtxs = !hasFollowingAssistant ? mergedCtxs.filter((c) => !isInternalHiddenContextSource(c.source)) : []
  const rawTurnId = turn.id.endsWith("-u") ? turn.id.slice(0, -2) : turn.id
  const { quotes, body } = cleanText ? splitLeadingQuotedBlocks(cleanText) : { quotes: [], body: "" }
  const bodyLines = body ? body.split(/\r?\n/) : []
  const isLong = bodyLines.length > 8
  const isFolded = isLong && !promptExpanded

  return (
    <div data-turn-anchor={turn.id} className={cn(turnSpacingClass, "group scroll-mt-4")}>
      <div className="flex flex-col items-end">
        {mergedAtts.length > 0 && (
          <div className="mb-1.5 flex flex-wrap justify-end gap-2">
            {mergedAtts.map((att, idx) => {
              const previewUrl = resolveAttachmentPreviewUrl(att, resolveRawFileUrl)
              const downloadUrl = att.path && resolveRawFileUrl ? resolveRawFileUrl(att.path, true) : undefined
              return att.type === "IMAGE" && previewUrl ? (
                <button key={idx} type="button" onClick={() => onZoomImage({ src: previewUrl, name: att.name || "image", path: att.path, downloadUrl })} className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs transition-transform hover:scale-[1.02] cursor-pointer">
                  <img src={previewUrl} alt={att.name || "image"} className="max-h-36 max-w-[200px] object-cover" />
                </button>
              ) : (
                <Badge key={idx} variant="outline" className="py-1 text-[11px]">
                  {att.type === "AUDIO" ? <FileAudio className="h-3 w-3 text-amber-500" /> : att.type === "VIDEO" ? <FileVideo className="h-3 w-3 text-violet-500" /> : <FileText className="h-3 w-3 text-[var(--ai4j-text-muted)]" />}
                  <span>{att.name || att.type}</span>
                </Badge>
              )
            })}
          </div>
        )}
        {quotes.map((qText, i) => <div key={`${turn.id}-q-${i}`} className={cn(i > 0 && "mt-1.5", body && "mb-1.5")}><QuotedTurnCard quote={qText} /></div>)}
        {body && (
          <div className="min-w-0 max-w-[82%] rounded-2xl bg-[var(--ai4j-surface-2)] px-4 py-2.5 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre-wrap break-words [overflow-wrap:anywhere]">
            <div className={cn("relative", isFolded && "max-h-[11.5rem] overflow-hidden")}>
              {renderUserBody(body, skillsByName, onOpenWorkspaceFile)}
              {isFolded && <div className="pointer-events-none absolute inset-x-0 bottom-0 h-10 bg-gradient-to-t from-[var(--ai4j-surface-2)] to-transparent" />}
            </div>
            {isLong && (
              <button type="button" data-testid="user-turn-expand-btn" onClick={() => setPromptExpanded((v) => !v)} className="mt-1.5 inline-flex items-center gap-1 text-[11.5px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer">
                {promptExpanded ? <><ChevronUp className="h-3.5 w-3.5" /><span>{t("turnActions.collapsePrompt")}</span></> : <><ChevronDown className="h-3.5 w-3.5" /><span>{t("turnActions.expandFullPrompt", { lines: bodyLines.length })}</span></>}
              </button>
            )}
          </div>
        )}
        {cleanText && (
          <div className="mt-1.5 -mr-2 flex items-center justify-end gap-0.5 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100">
            <button type="button" onClick={() => onCopyTurnText(turn.id, cleanText, t("turnActions.copiedMessage"))} className={ACTION_BTN_CLS}>{copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}<span>{copied ? t("turnActions.copied") : t("turnActions.copy")}</span></button>
            <button type="button" disabled={busy} onClick={() => onRequestRewind({ turnId: turn.id, rawTurnId, userText: cleanText })} className={ACTION_BTN_CLS}><Undo2 className="h-3.5 w-3.5" /><span>{t("chat.rewindAction")}</span></button>
            <button type="button" disabled={busy} onClick={() => onRequestFork({ turnId: turn.id, rawTurnId, userText: cleanText })} className={ACTION_BTN_CLS}><GitBranch className="h-3.5 w-3.5" /><span>{t("chat.forkAction")}</span></button>
            <button type="button" onClick={() => onEditResend(cleanText)} className={ACTION_BTN_CLS}><Edit3 className="h-3.5 w-3.5" /><span>{t("turnActions.editResend")}</span></button>
            <SlotListView registry={slotRegistry} slotId="message.user.actions" props={{ ...sharedSlotProps, turn, text: cleanText }} compact onDisablePlugin={onDisablePlugin} />
          </div>
        )}
      </div>
      {visibleCtxs.length > 0 && <div className="mt-2 space-y-0.5">{visibleCtxs.map((ctx, i) => <ContextInjectionBlock key={`${turn.id}-ctx-${i}`} block={ctx} />)}</div>}
    </div>
  )
}

function buildOrderedTimeline(turn: ChatTurn, inheritedContexts: ContextInjectionItem[]): ChatTimelineItem[] {
  const out: ChatTimelineItem[] = []
  if (turn.timeline && turn.timeline.length > 0) {
    for (const ctx of inheritedContexts) {
      if (!turn.timeline.some((it) => it.kind === "context" && it.context.source === ctx.source && it.context.body === ctx.body)) {
        out.push({ id: `${turn.id}-inh-ctx-${out.length}`, kind: "context", context: ctx })
      }
    }
    return [...out, ...turn.timeline]
  }
  inheritedContexts.forEach((context, i) => out.push({ id: `${turn.id}-ctx-${i}`, kind: "context", context }))
  if (turn.thinking) out.push({ id: `${turn.id}-thinking`, kind: "thinking", text: turn.thinking })
  for (const tool of turn.tools || []) out.push({ id: tool.id, kind: "tool", tool })
  for (const media of turn.media || []) out.push({ id: `media-${media.id}`, kind: "media", media })
  if (turn.text) out.push({ id: `${turn.id}-text`, kind: "text", text: turn.text })
  return out
}

export const ChatTurnItem = React.memo(function ChatTurnItem(p: ChatTurnItemProps) {
  const {
    turn, turnSpacingClass, streamingStore, hasFollowingAssistant, precedingUserPrompt, inheritedContexts,
    isLatestAssistant, turnDeliverables, expandedCompact, copied, usageOpen, feedback, busy, busyElapsedSec,
    chatProcessMode, skillsByName, slotRegistry, sharedSlotProps, onToggleCompact, onCopyTurnText,
    onRequestRewind, onRequestFork, onEditResend, onRegenerate, onContinueErrorTurn, onToggleFeedback,
    onToggleUsage, onDisablePlugin, onOpenWorkspaceFile, onReviewChanges, onOpenInApp, resolveRawFileUrl,
    onZoomImage, onPreviewDeliverable, a2uiSurfaces, a2uiCallbacks, knowledgeCitations,
    resolveKnowledgeMediaUrl, onOpenKnowledgeCitation,
  } = p
  const { t } = useTranslation()
  const liveOverlay = useStreamingTurnOverlay(streamingStore, turn.role === "assistant" && turn.streaming ? turn.id : null)
  const effectiveTurn = useMemo(() => (turn.role === "assistant" ? mergeTurnWithStreamingOverlay(turn, liveOverlay) : turn), [turn, liveOverlay])
  const orderedTimeline = useMemo(() => (effectiveTurn.role === "assistant" ? buildOrderedTimeline(effectiveTurn, inheritedContexts) : []), [effectiveTurn, inheritedContexts])
  const { loopSteps, replyItems } = useMemo(() => partitionAssistantTimeline(orderedTimeline), [orderedTimeline])
  const a2uiPartition = useMemo(() => partitionTurnA2uiSurfaces(orderedTimeline, a2uiSurfaces), [orderedTimeline, a2uiSurfaces])
  const turnSources = useMemo(() => (effectiveTurn.role === "assistant" ? extractTurnSources(effectiveTurn) : []), [effectiveTurn])
  const turnChangedFiles = useMemo(() => (effectiveTurn.role === "assistant" && !effectiveTurn.streaming ? extractTurnChangedFiles(effectiveTurn) : []), [effectiveTurn])

  if (turn.role === "compact") return <CompactTurnRow turn={turn} turnSpacingClass={turnSpacingClass} expandedCompact={expandedCompact} onToggleCompact={onToggleCompact} />
  if (turn.role === "user") {
    return (
      <UserTurnRow
        turn={turn} turnSpacingClass={turnSpacingClass} hasFollowingAssistant={hasFollowingAssistant} copied={copied} busy={busy}
        skillsByName={skillsByName} slotRegistry={slotRegistry} sharedSlotProps={sharedSlotProps} onCopyTurnText={onCopyTurnText}
        onRequestRewind={onRequestRewind} onRequestFork={onRequestFork} onEditResend={onEditResend} onDisablePlugin={onDisablePlugin}
        onOpenWorkspaceFile={onOpenWorkspaceFile} resolveRawFileUrl={resolveRawFileUrl} onZoomImage={onZoomImage}
      />
    )
  }

  const hasRunningTool = loopSteps.some((s) => s.kind === "tool" && s.tool.status === "running")
  const hasFinalReplyText = replyItems.some((it) => it.kind === "text" && it.text.trim().length > 0)
  const loopRunning = Boolean(effectiveTurn.streaming && (hasRunningTool || !hasFinalReplyText))
  const showFoldBlock = loopSteps.length > 0 || (Boolean(effectiveTurn.streaming) && replyItems.length === 0)
  const renderPluginTool = (tool: ChatToolCall) => {
    const custom = slotRegistry.getKeyed("chat.toolRenderer", tool.verb.toLowerCase())
    if (!custom) return null
    return (
      <SlotKeyedView
        entry={custom} slotId="chat.toolRenderer" props={{ ...sharedSlotProps, tool }} onDisablePlugin={onDisablePlugin}
        fallback={isWebToolVerb(tool.verb) ? <WebSearchToolCard tool={tool} processMode={chatProcessMode} /> : <ToolCallCard tool={tool} processMode={chatProcessMode} onOpenFile={onOpenWorkspaceFile} />}
      />
    )
  }
  const tu = effectiveTurn.turnUsage
  const tuTotal = tu?.totalTokens ?? 0
  const tuProviderModel = [tu?.provider, tu?.model].filter(Boolean).join("/")

  return (
    <div className={cn(turnSpacingClass, "group")}>
      {showFoldBlock && (
        <AgentLoopFoldBlock
          steps={loopSteps} running={loopRunning} elapsedSec={effectiveTurn.streaming ? busyElapsedSec : undefined}
          totalDurationMs={!effectiveTurn.streaming ? tu?.durationMs : undefined} processMode={chatProcessMode}
          renderPluginTool={renderPluginTool} onOpenFile={onOpenWorkspaceFile}
        />
      )}
      {replyItems.map((item, idx) => {
        const gap = idx === 0 && !showFoldBlock ? "" : item.kind === "media" || item.kind === "a2ui" ? "mt-3" : "mt-2"
        if (item.kind === "media") return <div key={item.id} className={gap}><TurnImageGallery items={[item.media]} resolveRawFileUrl={resolveRawFileUrl} onZoomImage={onZoomImage} /></div>
        if (item.kind === "a2ui") {
          const surface = a2uiPartition.byId[item.surfaceId]
          if (!surface || !a2uiCallbacks) return null
          return <div key={item.id} className={gap}><A2uiSurfaceRenderer surface={surface} defaultCollapsed={surface.state !== "active" && surface.state !== "streaming"} {...a2uiCallbacks} onOpenFile={(fp) => onOpenWorkspaceFile(fp)} /></div>
        }
        if (item.kind !== "text") return null
        return (
          <div key={item.id} className={gap}>
            <MarkdownRenderer
              content={item.text} sources={turnSources} knowledgeCitations={knowledgeCitations}
              resolveKnowledgeMediaUrl={resolveKnowledgeMediaUrl} onOpenKnowledgeCitation={onOpenKnowledgeCitation}
              streaming={Boolean(effectiveTurn.streaming && idx === replyItems.length - 1)}
              resolveImageUrl={(src) => resolveRawFileUrl(src, false)} onOpenFile={onOpenWorkspaceFile}
              onImageClick={(info) => onZoomImage({ ...info, downloadUrl: info.path ? resolveRawFileUrl(info.path, true) : undefined })}
            />
          </div>
        )
      })}
      {a2uiCallbacks && a2uiPartition.unplaced.length > 0 && <A2uiTurnSurfaces surfaces={a2uiPartition.unplaced} {...a2uiCallbacks} onOpenFile={(fp) => onOpenWorkspaceFile(fp)} />}
      {!effectiveTurn.streaming && turnSources.length > 0 && <div className="mt-3.5"><SourcesBlock sources={turnSources} onOpenFile={(fp) => onOpenWorkspaceFile(fp)} /></div>}
      {!effectiveTurn.streaming && turnChangedFiles.length > 0 && (
        <div className="mt-3.5">
          <TurnChangedFilesCard
            files={turnChangedFiles} onOpenInApp={onOpenInApp}
            onOpenFileDiff={(item) => onOpenWorkspaceFile(item.path, { diffPatch: item.patch, preferDiff: true })}
            onReviewAll={(all) => onReviewChanges ? onReviewChanges() : all[0] && onOpenWorkspaceFile(all[0].path, { diffPatch: all[0].patch, preferDiff: true })}
          />
        </div>
      )}
      {!effectiveTurn.streaming && turnDeliverables.length > 0 && (
        <div className="mt-3.5 flex flex-wrap gap-2.5">{turnDeliverables.map((d) => <ArtifactDeliverableCard key={d.id} deliverable={d} resolveRawFileUrl={resolveRawFileUrl} onPreview={onPreviewDeliverable} />)}</div>
      )}
      {effectiveTurn.error && !effectiveTurn.streaming && (
        <div className="mt-1.5 flex items-center gap-2 text-xs text-[var(--ai4j-danger)]">
          <span className="truncate">{effectiveTurn.error}</span>
          <button type="button" onClick={onContinueErrorTurn} className="shrink-0 rounded-md border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-danger)] hover:opacity-85 cursor-pointer">{t("turnActions.continueGenerating")}</button>
        </div>
      )}
      {!effectiveTurn.streaming && (effectiveTurn.text || precedingUserPrompt || tuTotal > 0) && (
        <div className={cn("mt-1.5 -ml-2 flex flex-wrap items-center gap-0.5 transition-opacity", usageOpen ? "opacity-100" : isLatestAssistant ? "opacity-75 group-hover:opacity-100 focus-within:opacity-100" : "opacity-0 group-hover:opacity-100 focus-within:opacity-100")}>
          {effectiveTurn.text && <button type="button" onClick={() => onCopyTurnText(effectiveTurn.id, effectiveTurn.text, t("turnActions.copiedAnswer"))} className={ACTION_BTN_CLS}>{copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}<span>{copied ? t("turnActions.copied") : t("turnActions.copyFull")}</span></button>}
          {precedingUserPrompt && <button type="button" disabled={busy} onClick={() => onRegenerate(precedingUserPrompt)} className={ACTION_BTN_CLS}><RotateCcw className="h-3.5 w-3.5" /><span>{t("turnActions.regenerate")}</span></button>}
          <button type="button" title={t("turnActions.helpful")} aria-label={t("turnActions.thumbsUp")} aria-pressed={feedback === "up"} onClick={() => onToggleFeedback(effectiveTurn.id, "up")} className={cn("inline-flex h-7 w-7 items-center justify-center rounded-md transition-colors cursor-pointer", feedback === "up" ? "bg-emerald-500/15 text-emerald-600 dark:text-emerald-400" : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}><ThumbsUp className="h-3.5 w-3.5" /></button>
          <button type="button" title={t("turnActions.needsWork")} aria-label={t("turnActions.thumbsDown")} aria-pressed={feedback === "down"} onClick={() => onToggleFeedback(effectiveTurn.id, "down")} className={cn("inline-flex h-7 w-7 items-center justify-center rounded-md transition-colors cursor-pointer", feedback === "down" ? "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]" : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}><ThumbsDown className="h-3.5 w-3.5" /></button>
          {tuTotal > 0 && (
            <Popover open={usageOpen} onOpenChange={(next) => { if (next !== usageOpen) onToggleUsage(effectiveTurn.id) }}>
              <PopoverTrigger asChild>
                <button type="button" data-turn-usage-popover className={cn(ACTION_BTN_CLS, usageOpen && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]")}><Database className="h-3.5 w-3.5" /><span className="font-mono">{t("turnActions.usagePill", { tokens: formatTokens(tuTotal) })}</span></button>
              </PopoverTrigger>
              <PopoverContent data-turn-usage-popover side="top" align="start" sideOffset={8} className="w-[280px] rounded-2xl p-3.5 text-[12px]">
                <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] pb-2">
                  <span className="font-medium text-[var(--ai4j-text-primary)]">{t("turnActions.usageTitle")}</span>
                  <span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">{Math.round(tuTotal).toLocaleString("en-US")} tok</span>
                </div>
                <div className="mt-2 space-y-1.5 text-[11.5px]">
                  {tuProviderModel && <div className="flex items-center justify-between gap-2"><span className="shrink-0 text-[var(--ai4j-text-muted)]">{t("turnActions.providerModel")}</span><span className="min-w-0 truncate font-mono text-[var(--ai4j-text-primary)]">{tuProviderModel}</span></div>}
                  <div className="flex items-center justify-between gap-2"><span className="text-[var(--ai4j-text-muted)]">{t("turnActions.uncachedInput")}</span><span className="font-mono text-[var(--ai4j-text-primary)]">{Math.round(tu?.uncachedInputTokens ?? Math.max(0, (tu?.inputTokens ?? 0) - (tu?.cacheReadTokens ?? 0))).toLocaleString("en-US")} tok</span></div>
                  {(tu?.cacheReadTokens ?? 0) > 0 && <div className="flex items-center justify-between gap-2"><span className="text-[var(--ai4j-text-muted)]">{t("turnActions.cacheRead")}</span><span className="font-mono text-emerald-600 dark:text-emerald-400">{Math.round(tu?.cacheReadTokens ?? 0).toLocaleString("en-US")} tok</span></div>}
                  <div className="flex items-center justify-between gap-2"><span className="text-[var(--ai4j-text-muted)]">{t("turnActions.output")}</span><span className="font-mono text-[var(--ai4j-text-primary)]">{Math.round(tu?.outputTokens ?? 0).toLocaleString("en-US")} tok</span></div>
                  {(tu?.durationMs ?? 0) > 0 && <div className="flex items-center justify-between gap-2"><span className="text-[var(--ai4j-text-muted)]">{t("turnActions.duration")}</span><span className="font-mono text-[var(--ai4j-text-primary)]">{formatDuration(tu?.durationMs)}</span></div>}
                </div>
              </PopoverContent>
            </Popover>
          )}
          <SlotListView registry={slotRegistry} slotId="message.assistant.actions" props={{ ...sharedSlotProps, turn: effectiveTurn, text: effectiveTurn.text }} compact onDisablePlugin={onDisablePlugin} />
          {effectiveTurn.timestamp && <span className="ml-1 font-mono text-[11px] text-[var(--ai4j-text-dim)]">{effectiveTurn.timestamp}</span>}
        </div>
      )}
    </div>
  )
})
