import { Brain, ChevronDown, ChevronRight, MessageSquare, X } from "lucide-react"
import { Fragment, type ReactNode, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { BuiltInToolDetailCard } from "@/components/ai/tools/BuiltInToolCards"
import { TerminalToolCard } from "@/components/ai/tools/TerminalToolCard"
import { CopyButton } from "@/components/control-plane/controlPlanePrimitives"
import { extractCompactOverview, formatSec, formatTimestampMs, kindMeta, statusLabel, trajectoryEntryToToolCall, tryParseJsonObj, type InspectorTab } from "@/components/trajectory/trajectoryHelpers"
import { Badge } from "@/components/ui/badge"
import { classifyToolArchetype } from "@/lib/toolParsers"
import { cn, formatTokens } from "@/lib/utils"
import type { TrajectoryEntry } from "@/types"

export interface TrajectoryInspectorPaneProps {
  width: number
  selectedEntry: TrajectoryEntry
  inspectorTab: InspectorTab
  onSelectTab: (tab: InspectorTab) => void
  onClose: () => void
}

function MetaRows({ rows, colWidth = "72px", className }: { rows: Array<[string, ReactNode, boolean?] | null | false>; colWidth?: string; className?: string }) {
  return (
    <dl style={{ gridTemplateColumns: `${colWidth} 1fr` }} className={cn("grid gap-y-2 text-[12px]", className)}>
      {rows.filter(Boolean).map((r) => {
        const [label, value, mono = true] = r as [string, ReactNode, boolean?]
        return <Fragment key={label}><dt className="text-[var(--ai4j-text-dim)]">{label}</dt><dd className={cn("text-[var(--ai4j-text-primary)]", mono && "font-mono")}>{value}</dd></Fragment>
      })}
    </dl>
  )
}

export function TrajectoryInspectorPane({ width, selectedEntry: e, inspectorTab, onSelectTab, onClose }: TrajectoryInspectorPaneProps) {
  const { t } = useTranslation()
  const [thinkingOpen, setThinkingOpen] = useState(true)
  const thinking = useMemo(() => e.thinkingPreview || e.blocks?.find((b) => b.type === "REASONING")?.text || "", [e])
  const sourceJson = useMemo(() => (
    e.sourceMeta && Object.keys(e.sourceMeta).length > 0
      ? e.sourceMeta
      : Object.fromEntries(Object.entries({ kind: e.source || e.kind, turnNumber: e.turnNumber, stepNumber: e.stepNumber, requestNumber: e.requestNumber, compactionId: e.compactionId, agentCategory: e.agentCategory, runtimeType: e.runtimeType }).filter(([, v]) => v !== undefined && v !== ""))
  ), [e])
  const toolCall = useMemo(() => trajectoryEntryToToolCall(e), [e])
  const terminalCmd = useMemo(() => {
    if (!toolCall || classifyToolArchetype(toolCall.verb, toolCall.rawName).archetype !== "terminal") return null
    const p = tryParseJsonObj(toolCall.arguments)
    const command = typeof p?.command === "string" ? p.command : typeof p?.cmd === "string" ? p.cmd : ""
    return command.trim() ? { command, cwd: typeof p?.cwd === "string" ? p.cwd : typeof p?.workdir === "string" ? p.workdir : undefined } : null
  }, [toolCall])
  const selMeta = kindMeta(e, t)
  const cp = extractCompactOverview(e)
  const showPreview = !thinking || Boolean(e.preview && e.preview.trim() !== thinking.trim())
  const showTiming = e.kind === "assistant" || e.kind === "thinking" || Boolean(e.startedAtMs) || (e.ttftMs !== undefined && e.ttftMs >= 0)
  const jsonText = JSON.stringify(inspectorTab === "raw" ? (e.rawContent ?? e) : sourceJson, null, 2)

  const renderPreview = (full: boolean) => toolCall ? (
    <div className="space-y-1.5" data-testid="trajectory-structured-tool">
      {terminalCmd ? <TerminalToolCard command={terminalCmd.command} cwd={terminalCmd.cwd} output={toolCall.rawOutput} summary={toolCall.summary} status={toolCall.status} /> : <BuiltInToolDetailCard tool={toolCall} />}
    </div>
  ) : (
    <>
      {thinking && (full ? (
        <div>
          <div className="mb-1 text-[11.5px] font-medium text-sky-600 dark:text-cyan-400">{t("trajectoryView.inspector.thinkingProcess")}</div>
          <div className="rounded-xl border border-sky-500/25 bg-sky-500/10 p-3 text-[12px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre-wrap break-words">{thinking}</div>
        </div>
      ) : (
        <div className="mb-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5">
          <button type="button" onClick={() => setThinkingOpen((v) => !v)} className="flex w-full cursor-pointer items-center gap-1 text-[11.5px] font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]">
            <span>{t("trajectoryView.kinds.thinking")}</span>{thinkingOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
          </button>
          {thinkingOpen && <div className="mt-1.5 max-h-44 overflow-y-auto text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-words">{thinking}</div>}
        </div>
      ))}
      {showPreview && <div className={cn(!full && "max-h-48 overflow-y-auto", "rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-words")}>{e.preview || e.summary || t(full ? "trajectoryView.inspector.noPreviewContent" : "trajectoryView.inspector.emptyContent")}</div>}
    </>
  )

  return (
    <aside style={{ width }} className="flex shrink-0 flex-col border-l border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]">
      <div className="flex items-center justify-between px-4 pt-3.5 pb-2">
        <div className="flex items-center gap-2">
          <Badge variant={selMeta.badge}>{selMeta.icon === "brain" && <Brain className="h-3 w-3 shrink-0" />}{selMeta.icon === "reply" && <MessageSquare className="h-3 w-3 shrink-0" />}<span>{selMeta.label}</span></Badge>
          <span className="text-[12px] text-[var(--ai4j-text-muted)]">{t("trajectoryView.inspector.turnStep", { turn: e.turnNumber || 1, step: e.stepNumber || 1 })}</span>
        </div>
        <button type="button" onClick={onClose} aria-label={t("trajectoryView.inspector.close")} className="cursor-pointer rounded-md p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><X className="h-3.5 w-3.5" /></button>
      </div>
      <div className="flex items-center gap-4 border-b border-[var(--ai4j-border-subtle)] px-4">
        {(["overview", "preview", "raw", "source"] as const).map((tabId) => (
          <button key={tabId} type="button" onClick={() => onSelectTab(tabId)} className={cn("relative cursor-pointer pb-2 text-[12.5px] transition-colors", inspectorTab === tabId ? "font-medium text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
            {t(`trajectoryView.inspector.tabs.${tabId}`)}
            {inspectorTab === tabId && <span className="absolute right-0 bottom-0 left-0 h-[2px] rounded-full bg-[var(--ai4j-accent)]" />}
          </button>
        ))}
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto px-4 py-3.5 text-[12.5px]">
        {inspectorTab === "overview" && (
          <div className="space-y-4">
            <MetaRows className="text-[12.5px]" rows={[
              [t("trajectoryView.inspector.source"), e.requestNumber ? t("trajectoryView.requestNumberFull", { number: e.requestNumber }) : e.source || "-"],
              [t("trajectoryView.inspector.status"), statusLabel(e.status, t), false],
              e.tokenCount ? [t("trajectoryView.inspector.tokens"), `${e.tokenCount} tok`] : null,
              [t("trajectoryView.inspector.duration"), formatSec(e.durationMs ?? 0, t)],
              e.agentCategory ? [t("trajectoryView.inspector.agentType"), `${e.agentCategory} (${e.runtimeType || "ai4j-sdk"})`] : null,
            ]} />
            {cp && (
              <div className="rounded-xl border border-teal-500/25 bg-teal-500/10 p-3">
                <div className="mb-2 flex items-center justify-between gap-2 text-[11.5px] font-medium text-teal-700 dark:text-teal-300">
                  <span>{t("trajectoryView.compact.title")}</span>
                  {cp.savedPct > 0 && <span className="rounded-full bg-teal-500/15 px-2 py-0.5 font-mono text-[10.5px] font-semibold">-{cp.savedPct}%</span>}
                </div>
                <MetaRows className="gap-y-1.5" rows={[
                  [t("trajectoryView.compact.tokenDelta"), `${formatTokens(cp.beforeTokens)} → ${formatTokens(cp.afterTokens)} tok`],
                  cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined ? [t("trajectoryView.compact.messageCount"), t("trajectoryView.compact.messageDelta", { before: cp.beforeItemCount, after: cp.afterItemCount })] : null,
                  [t("trajectoryView.compact.strategy"), <span className="inline-flex flex-wrap items-center gap-1.5"><span>{(cp.strategy || t(cp.automatic ? "trajectoryView.compact.autoStrategy" : "trajectoryView.compact.manualStrategy")) + (cp.automatic !== undefined && cp.strategy ? t(cp.automatic ? "trajectoryView.compact.autoSuffix" : "trajectoryView.compact.manualSuffix") : "")}</span>{cp.forkedPrefix && <span title={t("trajectoryView.compact.kvReuseTitle")} className="rounded bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 font-sans text-[10.5px] font-medium text-[var(--ai4j-accent)]">{t("trajectoryView.compact.kvReuse")}</span>}</span>],
                  [t("trajectoryView.compact.fallback"), <span className={cn("inline-flex rounded px-1.5 py-0.5 text-[11px] font-medium", cp.fallbackSummary ? "bg-amber-500/15 text-amber-700 dark:text-amber-300" : "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300")}>{t(cp.fallbackSummary ? "trajectoryView.compact.fallbackYes" : "trajectoryView.compact.fallbackNo")}</span>, false],
                ]} />
              </div>
            )}
            <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
              <div className="mb-1.5 flex items-center justify-between text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
                <span>{t(toolCall ? "trajectoryModern.structuredPreview" : "trajectoryView.inspector.tabs.preview")}</span>
                <button type="button" onClick={() => onSelectTab(toolCall ? "raw" : "preview")} className="cursor-pointer text-[var(--ai4j-accent)] hover:underline">{t(toolCall ? "trajectoryView.inspector.tabs.raw" : "trajectoryView.inspector.expandFull")}</button>
              </div>
              {renderPreview(false)}
            </div>
            {showTiming && (
              <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                <div className="mb-2 text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">{t("trajectoryView.timing.title")}</div>
                <MetaRows colWidth="88px" rows={[[t("trajectoryView.timing.startTime"), formatTimestampMs(e.startedAtMs || e.timestampMs)], [t("trajectoryView.timing.totalDuration"), formatSec(e.durationMs, t)], [t("trajectoryView.timing.ttft"), e.ttftMs !== undefined && e.ttftMs >= 0 ? formatSec(e.ttftMs, t) : "-"], [t("trajectoryView.timing.generation"), formatSec(e.generationMs ?? e.durationMs, t)], [t("trajectoryView.timing.throughput"), e.tokensPerSec && e.tokensPerSec > 0 ? `${e.tokensPerSec.toFixed(1)} tok/s` : "-"]]} />
              </div>
            )}
            {e.blocks && e.blocks.length > 0 && (
              <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                <div className="mb-1.5 text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">{t("trajectoryView.inspector.typedIrBlocks")}</div>
                <div className="flex flex-wrap gap-1.5">{e.blocks.map((blk, i) => <Badge key={i} variant="outline" className="font-mono text-[10.5px]">{blk.type}{blk.name ? `:${blk.name}` : ""}</Badge>)}</div>
              </div>
            )}
          </div>
        )}
        {inspectorTab === "preview" && <div className="space-y-3">{renderPreview(true)}</div>}
        {(inspectorTab === "raw" || inspectorTab === "source") && (
          <div className="space-y-2">
            <div className="flex justify-end"><CopyButton text={jsonText} label={t("trajectoryView.inspector.copyJson")} copiedLabel={t("common.copied")} className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 py-1 text-[var(--ai4j-text-secondary)]" /></div>
            <pre className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 font-mono text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-all">{jsonText}</pre>
          </div>
        )}
      </div>
    </aside>
  )
}
