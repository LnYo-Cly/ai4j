import { AlertCircle, Check, ChevronDown, ChevronUp, Copy, Database, Edit3, FileAudio, FileText, FileVideo, GitBranch, Loader2, MessagesSquare, RefreshCw, RotateCcw, Scissors, ThumbsDown, ThumbsUp, Undo2 } from "lucide-react"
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
import { AgentDispatchGroup } from "./AgentDispatchGroup"
import { AgentLoopFoldBlock, segmentAssistantTimeline } from "@/components/workbench/AgentLoopFoldBlock"
import { resolveFoldSegmentDurationMs } from "@/lib/foldSegmentDuration"
import { useStreamingTurnOverlay } from "@/hooks/useStreamingTurnOverlay"
import { partitionTurnA2uiSurfaces } from "@/lib/a2uiTimeline"
import { mergeTurnAttachments, parseAttachmentMarkup, resolveAttachmentPreviewUrl } from "@/lib/attachmentBlocks"
import { hasPartialAssistantOutput } from "@/lib/promptRecovery"
import { mergeTurnWithStreamingOverlay, type StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { isInternalHiddenContextSource } from "@/lib/studioGuards"
import { cn, formatDuration, formatTokens } from "@/lib/utils"
import { isWebToolVerb } from "@/lib/webSearchParser"
import { SlotKeyedView, SlotListView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { ChatTimelineItem, ChatToolCall, ChatTurn, ContextInjectionItem, DeliverableItem, ExternalAppTarget, SentMessageSnapshot, SkillItem } from "@/types"
import type { KnowledgeCitationItem } from "@/types/knowledge"

export interface LightboxImageInfo { src: string; name: string; path?: string; downloadUrl?: string }
export interface ChatTurnSharedProps {
  streamingStore: StreamingDeltaStore; busy: boolean; busyElapsedSec?: number; chatProcessMode: ChatProcessMode
  skillsByName: Map<string, SkillItem>; slotRegistry: UiSlotRegistry; sharedSlotProps: Record<string, unknown>
  onToggleCompact: (turnId: string) => void; onCopyTurnText: (turnId: string, text: string, toastMsg: string) => void
  onRequestRewind: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onRequestFork: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onEditResend: (text: string, snapshot?: SentMessageSnapshot) => void; onRegenerate: (prompt: string) => void; onContinueErrorTurn: () => void
  onRetrySnapshot?: (snapshot: SentMessageSnapshot, opts?: { replaceAssistantTurnId?: string; freshRequestId?: boolean }) => void
  onEditSnapshot?: (snapshot: SentMessageSnapshot) => void
  onReconcileTurn?: (assistantTurnId: string, snapshot: SentMessageSnapshot) => void
  onToggleFeedback: (turnId: string, value: "up" | "down") => void; onToggleUsage: (turnId: string) => void; onDisablePlugin: (pluginId: string) => void
  onOpenWorkspaceFile: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean; preferDownload?: boolean }) => void
  onOpenInLivePreview?: (path: string) => void
  onReviewChanges?: () => void; onOpenInApp: (filePath: string, app: ExternalAppTarget, line?: number) => void
  resolveRawFileUrl: (path: string, download?: boolean) => string; onZoomImage: (img: LightboxImageInfo) => void
  onPreviewDeliverable: (item: DeliverableItem) => void; a2uiCallbacks?: A2uiTurnCallbacks
  resolveKnowledgeMediaUrl?: (url: string) => string; onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
}
export interface ChatTurnItemProps extends ChatTurnSharedProps {
  turn: ChatTurn; turnSpacingClass: string; hasFollowingAssistant: boolean; precedingUserPrompt: string
  precedingSentSnapshot?: SentMessageSnapshot | null
  inheritedContexts: ContextInjectionItem[]; isLatestAssistant: boolean; turnDeliverables: DeliverableItem[]
  expandedCompact: boolean; copied: boolean; usageOpen: boolean; feedback?: "up" | "down"
  a2uiSurfaces?: A2uiSurfaceState[]; knowledgeCitations?: KnowledgeCitationItem[]
}

const ACTION_BTN = "inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-1 text-[13px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-45"

function renderSkills(text: string, skills: Map<string, SkillItem>, onOpen: (p: string) => void): React.ReactNode {
  if (!skills.size || !text.includes("/")) return text
  let hit = false
  const nodes = text.split(/((?:^|[\s\n])\/[a-zA-Z0-9][a-zA-Z0-9._:-]*)/g).map((seg, i) => {
    const m = /^([\s\n]*)(\/[a-zA-Z0-9][a-zA-Z0-9._:-]*)$/.exec(seg)
    const skill = m ? skills.get(m[2].slice(1).toLowerCase()) : undefined
    if (!m || !skill) return seg
    hit = true
    return <React.Fragment key={`sk-${i}`}>{m[1]}<button type="button" onClick={() => onOpen(skill.path)} title={`${skill.description || skill.name}\n${skill.path}`} className="mx-0.5 inline-flex cursor-pointer items-center gap-1 rounded-md bg-[var(--ai4j-skill-soft)] px-1.5 py-[1px] align-middle text-[14px] font-medium text-[var(--ai4j-skill)] hover:opacity-85"><MessagesSquare className="h-3.5 w-3.5 shrink-0" /><span>{skill.name}</span></button></React.Fragment>
  })
  return hit ? nodes : text
}

function renderUserBody(body: string, skills: Map<string, SkillItem>, onOpen: (p: string) => void): React.ReactNode {
  const parts = body.includes("```") ? body.split(/```([a-zA-Z0-9_+-]*)[ \t]*\n([\s\S]*?)```/g) : []
  if (parts.length < 3) return renderSkills(body, skills, onOpen)
  const blocks: React.ReactNode[] = []
  for (let i = 0; i < parts.length; i += 3) {
    const text = parts[i]?.replace(/^\n+|\n+$/g, "")
    if (text) blocks.push(<div key={`t-${i}`} className="whitespace-pre-wrap break-words [overflow-wrap:anywhere]">{renderSkills(text, skills, onOpen)}</div>)
    if (i + 2 < parts.length) {
      const lang = parts[i + 1]?.trim()
      blocks.push(<div key={`c-${i}`} className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-left text-[13px]">{lang && <div className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-0.5 font-mono text-[var(--ai4j-text-dim)]">{lang}</div>}<pre className="max-h-56 overflow-x-auto px-3 py-2 font-mono leading-relaxed whitespace-pre text-[var(--ai4j-text-primary)]"><code>{parts[i + 2].replace(/\n$/, "")}</code></pre></div>)
    }
  }
  return <div className="space-y-2">{blocks}</div>
}

export const CompactTurnRow = React.memo(function CompactTurnRow({ turn, turnSpacingClass, expandedCompact, onToggleCompact }: Pick<ChatTurnItemProps, "turn" | "turnSpacingClass" | "expandedCompact" | "onToggleCompact">) {
  const { t } = useTranslation()
  const cp = turn.compact ?? { compactionId: turn.id, beforeTokens: 0, afterTokens: 0, summary: turn.text }
  const summary = (cp.summary || turn.text || "").trim()
  return (
    <div className={cn(turnSpacingClass, "ai4j-turn-settled space-y-2.5 text-[13px]")}>
      <div className="flex items-center gap-3">
        <div className="h-px flex-1 bg-[var(--ai4j-border-subtle)]" />
        <button type="button" onClick={() => onToggleCompact(turn.id)} className="inline-flex max-w-full cursor-pointer flex-wrap items-center justify-center gap-1.5 rounded-full border border-teal-500/30 bg-teal-500/10 px-3 py-1 text-teal-800 shadow-2xs transition-colors hover:bg-teal-500/15 dark:text-teal-200">
          <Scissors className="h-3 w-3 shrink-0 text-teal-600 dark:text-teal-400" /><span className="font-medium">{t("compactTurn.title")}</span>
          {(cp.beforeTokens > 0 || cp.afterTokens > 0) && <span className="font-mono opacity-90"> {formatTokens(cp.beforeTokens)} → {formatTokens(cp.afterTokens)} tok</span>}
          {cp.automatic && <span className="rounded-full bg-teal-500/15 px-1.5 py-0.5 font-medium">{t("compactTurn.automaticBadge")}</span>}
          {cp.fallbackSummary && <span className="rounded-full bg-amber-500/15 px-1.5 py-0.5 font-medium text-amber-800 dark:text-amber-300">{t("compactTurn.fallbackBadge")}</span>}
          <span className="inline-flex items-center gap-0.5 pl-0.5 text-teal-600 dark:text-teal-400"><span>{t(expandedCompact ? "compactTurn.collapse" : "compactTurn.viewSummary")}</span>{expandedCompact ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}</span>
        </button>
        <div className="h-px flex-1 bg-[var(--ai4j-border-subtle)]" />
      </div>
      {expandedCompact && (
        <div className="rounded-xl border border-teal-500/25 bg-teal-500/10 p-3.5">
          <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2 border-b border-teal-500/20 pb-2">
            <div className="flex flex-wrap items-center gap-1.5">
              {cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined && <span className="rounded-md border border-teal-500/25 bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-teal-800 dark:text-teal-200">{t("compactTurn.messageCount", { before: cp.beforeItemCount, after: cp.afterItemCount })}</span>}
              {cp.strategy && <span className="rounded-md border border-teal-500/25 bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-teal-800 dark:text-teal-200">{t("compactTurn.strategy", { strategy: cp.strategy })}</span>}
              <span className="rounded-md bg-teal-500/15 px-2 py-0.5 text-teal-700 dark:text-teal-300">{t(cp.automatic ? "compactTurn.autoTrigger" : "compactTurn.manualTrigger")}</span>
            </div>
            {turn.timestamp && <span className="font-mono text-[var(--ai4j-text-dim)]">{turn.timestamp}</span>}
          </div>
          {summary ? <div className="prose-sm max-w-none overflow-x-auto text-[var(--ai4j-text-primary)]"><MarkdownRenderer content={summary} /></div> : <div className="text-[var(--ai4j-text-muted)]">{t("compactTurn.emptyFallback")}</div>}
        </div>
      )}
    </div>
  )
})

type UserTurnRowProps = Pick<ChatTurnItemProps, "turn" | "turnSpacingClass" | "hasFollowingAssistant" | "copied" | "busy" | "skillsByName" | "slotRegistry" | "sharedSlotProps" | "onCopyTurnText" | "onRequestRewind" | "onRequestFork" | "onEditResend" | "onDisablePlugin" | "onZoomImage"> & { onOpenWorkspaceFile: (path: string) => void; resolveRawFileUrl?: (path: string, download?: boolean) => string }

export const UserTurnRow = React.memo(function UserTurnRow(p: UserTurnRowProps) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState(false)
  const { contexts: inlineCtxs, cleanText: withoutCtx } = splitContextInjections(p.turn.text)
  const { cleanText, attachments: inlineAtts } = parseAttachmentMarkup(withoutCtx)
  const mergedAtts = mergeTurnAttachments(p.turn.attachments, inlineAtts)
  const mergedCtxs = [...(p.turn.contexts || []), ...inlineCtxs.filter((ic) => !(p.turn.contexts || []).some((c) => c.source.toLowerCase() === ic.source.toLowerCase()))]
  const visibleCtxs = !p.hasFollowingAssistant ? mergedCtxs.filter((c) => !isInternalHiddenContextSource(c.source)) : []
  const rawTurnId = p.turn.id.endsWith("-u") ? p.turn.id.slice(0, -2) : p.turn.id
  const { quotes, body } = cleanText ? splitLeadingQuotedBlocks(cleanText) : { quotes: [], body: "" }
  const lineCount = body ? body.split(/\r?\n/).length : 0
  const isFolded = lineCount > 8 && !expanded

  return (
    <div data-turn-anchor={p.turn.id} className={cn(p.turnSpacingClass, "ai4j-turn-settled group scroll-mt-4")}>
      <div className="flex flex-col items-end">
        {mergedAtts.length > 0 && (
          <div className="mb-1.5 flex flex-wrap justify-end gap-2">
            {mergedAtts.map((att, idx) => {
              const url = resolveAttachmentPreviewUrl(att, p.resolveRawFileUrl)
              return att.type === "IMAGE" && url ? (
                <button key={idx} type="button" onClick={() => p.onZoomImage({ src: url, name: att.name || "image", path: att.path, downloadUrl: att.path && p.resolveRawFileUrl ? p.resolveRawFileUrl(att.path, true) : undefined })} className="cursor-pointer overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-[var(--ai4j-shadow-sm)] transition-opacity hover:border-[var(--ai4j-border-strong)] hover:opacity-90"><img src={url} alt={att.name || "image"} className="max-h-36 max-w-[200px] object-cover" /></button>
              ) : (
                <Badge key={idx} variant="outline" className="py-1">{att.type === "AUDIO" ? <FileAudio className="h-3 w-3 text-amber-500" /> : att.type === "VIDEO" ? <FileVideo className="h-3 w-3 text-violet-500" /> : <FileText className="h-3 w-3 text-[var(--ai4j-text-muted)]" />}<span>{att.name || att.type}</span></Badge>
              )
            })}
          </div>
        )}
        {quotes.map((qText, i) => <div key={`${p.turn.id}-q-${i}`} className={cn(i > 0 && "mt-1.5", body && "mb-1.5")}><QuotedTurnCard quote={qText} /></div>)}
        {body && (
          <div className="min-w-0 max-w-[88%] rounded-2xl bg-[var(--ai4j-surface-2)] px-3.5 py-2 text-[14px] leading-relaxed whitespace-pre-wrap break-words text-[var(--ai4j-text-primary)] [overflow-wrap:anywhere] sm:max-w-[82%] sm:px-4 sm:py-2.5">
            <div className={cn("relative", isFolded && "max-h-[11.5rem] overflow-hidden")}>{renderUserBody(body, p.skillsByName, p.onOpenWorkspaceFile)}{isFolded && <div className="pointer-events-none absolute inset-x-0 bottom-0 h-10 bg-gradient-to-t from-[var(--ai4j-surface-2)] to-transparent" />}</div>
            {lineCount > 8 && <button type="button" data-testid="user-turn-expand-btn" onClick={() => setExpanded((v) => !v)} className="mt-1.5 inline-flex cursor-pointer items-center gap-1 text-[13px] font-medium text-[var(--ai4j-accent)] hover:underline">{expanded ? <><ChevronUp className="h-3.5 w-3.5" /><span>{t("turnActions.collapsePrompt")}</span></> : <><ChevronDown className="h-3.5 w-3.5" /><span>{t("turnActions.expandFullPrompt", { lines: lineCount })}</span></>}</button>}
          </div>
        )}
        {cleanText && (
          <div className="mt-1.5 -mr-2 flex flex-wrap items-center justify-end gap-0.5 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100">
            <button type="button" onClick={() => p.onCopyTurnText(p.turn.id, cleanText, t("turnActions.copiedMessage"))} className={ACTION_BTN}>{p.copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}<span>{t(p.copied ? "turnActions.copied" : "turnActions.copy")}</span></button>
            <button type="button" disabled={p.busy} onClick={() => p.onRequestRewind({ turnId: p.turn.id, rawTurnId, userText: cleanText })} className={ACTION_BTN}><Undo2 className="h-3.5 w-3.5" /><span>{t("chat.rewindAction")}</span></button>
            <button type="button" disabled={p.busy} onClick={() => p.onRequestFork({ turnId: p.turn.id, rawTurnId, userText: cleanText })} className={ACTION_BTN}><GitBranch className="h-3.5 w-3.5" /><span>{t("chat.forkAction")}</span></button>
            <button type="button" onClick={() => p.onEditResend(cleanText, p.turn.sentSnapshot)} className={ACTION_BTN}><Edit3 className="h-3.5 w-3.5" /><span>{t("turnActions.editResend")}</span></button>
            <SlotListView registry={p.slotRegistry} slotId="message.user.actions" props={{ ...p.sharedSlotProps, turn: p.turn, text: cleanText }} compact onDisablePlugin={p.onDisablePlugin} />
          </div>
        )}
      </div>
      {visibleCtxs.length > 0 && <div className="mt-2 space-y-0.5">{visibleCtxs.map((ctx, i) => <ContextInjectionBlock key={`${p.turn.id}-ctx-${i}`} block={ctx} />)}</div>}
    </div>
  )
})

function buildTimeline(turn: ChatTurn, inherited: ContextInjectionItem[]): ChatTimelineItem[] {
  if (turn.timeline?.length) return [...inherited.filter((c) => !turn.timeline!.some((it) => it.kind === "context" && it.context.source === c.source && it.context.body === c.body)).map((context, i): ChatTimelineItem => ({ id: `${turn.id}-inh-ctx-${i}`, kind: "context", context })), ...turn.timeline]
  return [
    ...inherited.map((context, i): ChatTimelineItem => ({ id: `${turn.id}-ctx-${i}`, kind: "context", context })),
    ...(turn.thinking ? [{ id: `${turn.id}-thinking`, kind: "thinking" as const, text: turn.thinking }] : []),
    ...(turn.tools || []).map((tool): ChatTimelineItem => ({ id: tool.id, kind: "tool", tool })),
    ...(turn.media || []).map((media): ChatTimelineItem => ({ id: `media-${media.id}`, kind: "media", media })),
    ...(turn.text ? [{ id: `${turn.id}-text`, kind: "text" as const, text: turn.text }] : []),
  ]
}

export const ChatTurnItem = React.memo(function ChatTurnItem(p: ChatTurnItemProps) {
  const { t } = useTranslation()
  const overlay = useStreamingTurnOverlay(p.streamingStore, p.turn.role === "assistant" && p.turn.streaming ? p.turn.id : null)
  const turn = useMemo(() => (p.turn.role === "assistant" ? mergeTurnWithStreamingOverlay(p.turn, overlay) : p.turn), [p.turn, overlay])
  const timeline = useMemo(() => (turn.role === "assistant" ? buildTimeline(turn, p.inheritedContexts) : []), [turn, p.inheritedContexts])
  const segments = useMemo(() => segmentAssistantTimeline(timeline, { streaming: Boolean(turn.streaming) }), [timeline, turn.streaming])
  const a2ui = useMemo(() => partitionTurnA2uiSurfaces(timeline, p.a2uiSurfaces), [timeline, p.a2uiSurfaces])
  const sources = useMemo(() => (turn.role === "assistant" ? extractTurnSources(turn) : []), [turn])
  const changedFiles = useMemo(() => (turn.role === "assistant" && !turn.streaming ? extractTurnChangedFiles(turn) : []), [turn])

  if (p.turn.role === "compact") return <CompactTurnRow turn={p.turn} turnSpacingClass={p.turnSpacingClass} expandedCompact={p.expandedCompact} onToggleCompact={p.onToggleCompact} />
  if (p.turn.role === "user") return <UserTurnRow {...p} />

  const showEmptyLiveFold = Boolean(turn.streaming) && (segments.length === 0 || segments[segments.length - 1]?.kind === "steer")
  const lastSegmentIdx = (() => {
    for (let i = segments.length - 1; i >= 0; i--) if (segments[i].kind !== "steer") return i
    return -1
  })()
  const foldSegmentCount = segments.reduce(
    (count, seg) => count + (seg.kind === "segment" && seg.loopSteps.length > 0 ? 1 : 0),
    0,
  )
  const foldOrdinalBySegIdx = new Map<number, number>()
  {
    let ordinal = 0
    segments.forEach((seg, idx) => {
      if (seg.kind === "segment" && seg.loopSteps.length > 0) foldOrdinalBySegIdx.set(idx, ordinal++)
    })
  }
  const renderPluginTool = (tool: ChatToolCall) => {
    const entry = p.slotRegistry.getKeyed("chat.toolRenderer", tool.verb.toLowerCase())
    return entry ? <SlotKeyedView entry={entry} slotId="chat.toolRenderer" props={{ ...p.sharedSlotProps, tool }} onDisablePlugin={p.onDisablePlugin} fallback={isWebToolVerb(tool.verb) ? <WebSearchToolCard tool={tool} processMode={p.chatProcessMode} /> : <ToolCallCard tool={tool} processMode={p.chatProcessMode} onOpenFile={p.onOpenWorkspaceFile} onOpenInLivePreview={p.onOpenInLivePreview} />} /> : null
  }
  const tu = turn.turnUsage
  const tuTotal = tu?.totalTokens ?? 0
  const usageRows = [
    [tu?.provider || tu?.model ? t("turnActions.providerModel") : "", [tu?.provider, tu?.model].filter(Boolean).join("/"), ""],
    [t("turnActions.uncachedInput"), `${Math.round(tu?.uncachedInputTokens ?? Math.max(0, (tu?.inputTokens ?? 0) - (tu?.cacheReadTokens ?? 0))).toLocaleString("en-US")} tok`, ""],
    [(tu?.cacheReadTokens ?? 0) > 0 ? t("turnActions.cacheRead") : "", `${Math.round(tu?.cacheReadTokens ?? 0).toLocaleString("en-US")} tok`, "text-emerald-600 dark:text-emerald-400"],
    [t("turnActions.output"), `${Math.round(tu?.outputTokens ?? 0).toLocaleString("en-US")} tok`, ""],
    [(tu?.durationMs ?? 0) > 0 ? t("turnActions.duration") : "", formatDuration(tu?.durationMs), ""],
  ].filter(([label]) => Boolean(label))

  return (
    <div className={cn(p.turnSpacingClass, !turn.streaming && "ai4j-turn-settled", "group min-w-0")}>
      {segments.map((seg, segIdx) => {
        if (seg.kind === "dispatch") {
          return <AgentDispatchGroup key={seg.id} tools={seg.tools} renderDetail={tool =>
            renderPluginTool(tool) ?? <ToolCallCard tool={tool} processMode={p.chatProcessMode} onOpenFile={p.onOpenWorkspaceFile} onOpenInLivePreview={p.onOpenInLivePreview} />
          } />
        }
        if (seg.kind === "steer") {
          return (
            <div key={seg.id} data-testid="chat-steer-bubble" data-steer-anchor={seg.id} className="my-4 flex flex-col items-end">
              <div className="min-w-0 max-w-[88%] rounded-2xl bg-[var(--ai4j-surface-2)] px-3.5 py-2 text-[14px] leading-relaxed whitespace-pre-wrap break-words text-[var(--ai4j-text-primary)] [overflow-wrap:anywhere] sm:max-w-[82%] sm:px-4 sm:py-2.5">
                {renderUserBody(seg.text, p.skillsByName, p.onOpenWorkspaceFile)}
              </div>
              <div className="mt-1 flex items-center gap-1.5 px-1 text-xs text-[var(--ai4j-text-dim)]">
                <span>{t("thoughtChain.steeredTag")}</span>
                {seg.timestamp && <span className="font-mono tabular-nums">{seg.timestamp}</span>}
              </div>
            </div>
          )
        }
        const isFinalSeg = segIdx === lastSegmentIdx && !showEmptyLiveFold
        const segLoopRunning = Boolean(
          turn.streaming &&
          isFinalSeg &&
          (seg.loopSteps.some((s) => s.kind === "tool" && s.tool.status === "running") || seg.replyItems.length === 0),
        )
        const segShowFold = seg.loopSteps.length > 0 || (Boolean(turn.streaming) && isFinalSeg && seg.replyItems.length === 0)
        const foldOrdinal = foldOrdinalBySegIdx.get(segIdx)
        return (
          <React.Fragment key={seg.id}>
            {segShowFold && (
              <AgentLoopFoldBlock
                steps={seg.loopSteps}
                running={segLoopRunning}
                elapsedSec={turn.streaming && isFinalSeg ? p.busyElapsedSec : undefined}
                totalDurationMs={resolveFoldSegmentDurationMs({
                  foldSegments: turn.foldSegments,
                  foldOrdinal: foldOrdinal ?? 0,
                  foldSegmentCount,
                  isFinalSeg,
                  streaming: Boolean(turn.streaming),
                  turnDurationMs: tu?.durationMs,
                })}
                processMode={p.chatProcessMode}
                renderPluginTool={renderPluginTool}
                onOpenFile={p.onOpenWorkspaceFile}
                onOpenInLivePreview={p.onOpenInLivePreview}
                className={segIdx > 0 ? "mt-3" : undefined}
              />
            )}
            {seg.replyItems.map((item, idx) => {
              const gap = idx === 0 && !segShowFold && segIdx === 0 ? "" : item.kind === "media" || item.kind === "a2ui" ? "mt-3" : "mt-2.5"
              if (item.kind === "media") return <div key={item.id} className={gap}><TurnImageGallery items={[item.media]} resolveRawFileUrl={p.resolveRawFileUrl} onZoomImage={p.onZoomImage} /></div>
              if (item.kind === "a2ui") {
                const s = a2ui.byId[item.surfaceId]
                return s && p.a2uiCallbacks ? <div key={item.id} className={gap}><A2uiSurfaceRenderer surface={s} defaultCollapsed={s.state !== "active" && s.state !== "streaming"} {...p.a2uiCallbacks} onOpenFile={(fp) => p.onOpenWorkspaceFile(fp)} /></div> : null
              }
              return item.kind === "text" ? <div key={item.id} data-testid="assistant-reply-block" className={cn(gap, "min-w-0")}><MarkdownRenderer content={item.text} sources={sources} knowledgeCitations={p.knowledgeCitations} resolveKnowledgeMediaUrl={p.resolveKnowledgeMediaUrl} onOpenKnowledgeCitation={p.onOpenKnowledgeCitation} streaming={Boolean(turn.streaming && isFinalSeg && idx === seg.replyItems.length - 1)} resolveImageUrl={(src) => p.resolveRawFileUrl(src, false)} onOpenFile={p.onOpenWorkspaceFile} onImageClick={(info) => p.onZoomImage({ ...info, downloadUrl: info.path ? p.resolveRawFileUrl(info.path, true) : undefined })} /></div> : null
            })}
          </React.Fragment>
        )
      })}
      {showEmptyLiveFold && (
        <AgentLoopFoldBlock
          steps={[]}
          running={true}
          elapsedSec={p.busyElapsedSec}
          processMode={p.chatProcessMode}
          renderPluginTool={renderPluginTool}
          onOpenFile={p.onOpenWorkspaceFile}
        />
      )}
      {p.a2uiCallbacks && a2ui.unplaced.length > 0 && <A2uiTurnSurfaces surfaces={a2ui.unplaced} {...p.a2uiCallbacks} onOpenFile={(fp) => p.onOpenWorkspaceFile(fp)} />}
      {!turn.streaming && sources.length > 0 && <div className="mt-3.5"><SourcesBlock sources={sources} onOpenFile={(fp) => p.onOpenWorkspaceFile(fp)} /></div>}
      {!turn.streaming && changedFiles.length > 0 && <div className="mt-3.5"><TurnChangedFilesCard files={changedFiles} onOpenInApp={p.onOpenInApp} onOpenFileDiff={(it) => p.onOpenWorkspaceFile(it.path, { diffPatch: it.patch, preferDiff: true })} onReviewAll={(all) => (p.onReviewChanges ? p.onReviewChanges() : all[0] && p.onOpenWorkspaceFile(all[0].path, { diffPatch: all[0].patch, preferDiff: true }))} /></div>}
      {!turn.streaming && p.turnDeliverables.length > 0 && <div className="mt-3.5 flex flex-wrap gap-2.5">{p.turnDeliverables.map((d) => <ArtifactDeliverableCard key={d.id} deliverable={d} resolveRawFileUrl={p.resolveRawFileUrl} onPreview={p.onPreviewDeliverable} />)}</div>}
      {turn.error && !turn.streaming && (() => {
        const snapshot = turn.sentSnapshot ?? p.precedingSentSnapshot ?? null
        const resolvedKind = turn.failureKind ?? (hasPartialAssistantOutput(turn) ? "partial_interrupted" : snapshot ? "not_accepted" : "partial_interrupted")
        const attCount = snapshot?.attachments.length ?? 0
        const statusTitle = resolvedKind === "unknown_acceptance"
          ? t("turnActions.unknownAcceptance")
          : resolvedKind === "not_accepted"
            ? t("turnActions.sendNotAccepted")
            : t("turnActions.partialInterrupted")
        const handleEdit = () => {
          if (snapshot && p.onEditSnapshot) p.onEditSnapshot(snapshot)
          else if (snapshot) p.onEditResend(snapshot.rawText || snapshot.text, snapshot)
          else if (p.precedingUserPrompt) p.onEditResend(p.precedingUserPrompt)
        }
        return (
          <div
            role="alert"
            data-testid="turn-failure-banner"
            data-failure-kind={resolvedKind}
            className="mt-2 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[13px] text-[var(--ai4j-danger)]"
          >
            <div className="flex min-w-0 flex-1 items-center gap-2">
              <AlertCircle className="h-3.5 w-3.5 shrink-0" />
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2 font-medium">
                  <span>{statusTitle}</span>
                  {attCount > 0 && resolvedKind !== "partial_interrupted" && (
                    <span className="rounded-md bg-[var(--ai4j-surface-elevated)] px-1.5 py-0.5 font-mono font-normal tabular-nums text-[var(--ai4j-text-secondary)]">
                      {t("turnActions.attachmentsPreserved", { count: attCount })}
                    </span>
                  )}
                </div>
                <div className="mt-0.5 truncate opacity-90">{turn.error}</div>
              </div>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              {resolvedKind === "unknown_acceptance" && snapshot && p.onReconcileTurn && (
                <button
                  type="button"
                  data-testid="turn-reconcile-status-btn"
                  disabled={Boolean(turn.reconciling) || p.busy}
                  onClick={() => p.onReconcileTurn!(turn.id, snapshot)}
                  className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-surface-1)] disabled:opacity-50"
                >
                  {turn.reconciling ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />}
                  <span>{t(turn.reconciling ? "turnActions.checkingStatus" : "turnActions.checkStatus")}</span>
                </button>
              )}
              {resolvedKind === "not_accepted" && snapshot && p.onRetrySnapshot && (
                <button
                  type="button"
                  data-testid="turn-retry-original-btn"
                  disabled={p.busy}
                  onClick={() => p.onRetrySnapshot!(snapshot, { replaceAssistantTurnId: turn.id, freshRequestId: Boolean(turn.serverAccepted) })}
                  className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-surface-1)] disabled:opacity-50"
                >
                  <RotateCcw className="h-3.5 w-3.5" />
                  <span>{t("turnActions.retryOriginal")}</span>
                </button>
              )}
              {resolvedKind !== "partial_interrupted" && (snapshot || p.precedingUserPrompt) && (
                <button
                  type="button"
                  data-testid="turn-edit-original-btn"
                  disabled={Boolean(turn.reconciling)}
                  onClick={handleEdit}
                  className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-surface-1)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-50"
                >
                  <Edit3 className="h-3.5 w-3.5" />
                  <span>{t("turnActions.editOriginal")}</span>
                </button>
              )}
              {resolvedKind === "partial_interrupted" && (
                <button
                  type="button"
                  data-testid="turn-continue-generating-btn"
                  disabled={p.busy}
                  onClick={p.onContinueErrorTurn}
                  className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 font-medium text-[var(--ai4j-danger)] transition-colors hover:bg-[var(--ai4j-surface-1)] disabled:opacity-50"
                >
                  <span>{t("turnActions.continueGenerating")}</span>
                </button>
              )}
            </div>
          </div>
        )
      })()}
      {!turn.streaming && (turn.text || p.precedingUserPrompt || tuTotal > 0) && (
        <div className={cn("mt-1.5 -ml-2 flex flex-wrap items-center gap-0.5 transition-opacity", p.usageOpen ? "opacity-100" : p.isLatestAssistant ? "opacity-75 group-hover:opacity-100 focus-within:opacity-100" : "opacity-0 group-hover:opacity-100 focus-within:opacity-100")}>
          {turn.text && <button type="button" onClick={() => p.onCopyTurnText(turn.id, turn.text, t("turnActions.copiedAnswer"))} className={ACTION_BTN}>{p.copied ? <Check className="h-3.5 w-3.5 text-[var(--ai4j-success)]" /> : <Copy className="h-3.5 w-3.5" />}<span>{t(p.copied ? "turnActions.copied" : "turnActions.copyFull")}</span></button>}
          {(p.precedingSentSnapshot || p.precedingUserPrompt) && (
            <button
              type="button"
              disabled={p.busy}
              onClick={() => (p.precedingSentSnapshot && p.onRetrySnapshot ? p.onRetrySnapshot(p.precedingSentSnapshot, { freshRequestId: true }) : p.onRegenerate(p.precedingUserPrompt))}
              className={ACTION_BTN}
            >
              <RotateCcw className="h-3.5 w-3.5" />
              <span>{t("turnActions.regenerate")}</span>
            </button>
          )}
          {([["up", ThumbsUp, "turnActions.helpful", "turnActions.thumbsUp", "bg-emerald-500/15 text-emerald-600 dark:text-emerald-400"], ["down", ThumbsDown, "turnActions.needsWork", "turnActions.thumbsDown", "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"]] as const).map(([val, Icon, titleKey, ariaKey, activeCls]) => (
            <button key={val} type="button" title={t(titleKey)} aria-label={t(ariaKey)} aria-pressed={p.feedback === val} onClick={() => p.onToggleFeedback(turn.id, val)} className={cn("inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-md transition-colors", p.feedback === val ? activeCls : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}><Icon className="h-3.5 w-3.5" /></button>
          ))}
          {tuTotal > 0 && (
            <Popover open={p.usageOpen} onOpenChange={(next) => { if (next !== p.usageOpen) p.onToggleUsage(turn.id) }}>
              <PopoverTrigger asChild><button type="button" data-turn-usage-popover className={cn(ACTION_BTN, p.usageOpen && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]")}><Database className="h-3.5 w-3.5" /><span className="font-mono">{t("turnActions.usagePill", { tokens: formatTokens(tuTotal) })}</span></button></PopoverTrigger>
              <PopoverContent data-turn-usage-popover side="top" align="start" sideOffset={8} className="w-[280px] max-w-[calc(100vw-24px)] rounded-2xl p-3.5 text-[13px]">
                <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] pb-2"><span className="font-medium text-[var(--ai4j-text-primary)]">{t("turnActions.usageTitle")}</span><span className="font-mono font-semibold text-[var(--ai4j-text-primary)]">{Math.round(tuTotal).toLocaleString("en-US")} tok</span></div>
                <div className="mt-2 space-y-1.5">{usageRows.map(([label, val, cls]) => <div key={label} className="flex items-center justify-between gap-2"><span className="shrink-0 text-[var(--ai4j-text-muted)]">{label}</span><span className={cn("min-w-0 truncate font-mono text-[var(--ai4j-text-primary)]", cls)}>{val}</span></div>)}</div>
              </PopoverContent>
            </Popover>
          )}
          <SlotListView registry={p.slotRegistry} slotId="message.assistant.actions" props={{ ...p.sharedSlotProps, turn, text: turn.text }} compact onDisablePlugin={p.onDisablePlugin} />
          {turn.timestamp && <span className="ml-1 font-mono text-xs text-[var(--ai4j-text-dim)]">{turn.timestamp}</span>}
        </div>
      )}
    </div>
  )
})
