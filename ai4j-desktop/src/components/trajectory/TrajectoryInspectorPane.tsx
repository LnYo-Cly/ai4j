import {
  Brain,
  Check,
  ChevronDown,
  ChevronRight,
  Copy,
  MessageSquare,
  X,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { BuiltInToolDetailCard } from "@/components/ai/tools/BuiltInToolCards"
import { TerminalToolCard } from "@/components/ai/tools/TerminalToolCard"
import {
  extractCompactOverview,
  formatSec,
  formatTimestampMs,
  kindMeta,
  statusLabel,
  trajectoryEntryToToolCall,
  type InspectorTab,
} from "@/components/trajectory/trajectoryHelpers"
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

function tryExtractCommand(args?: string): { command: string; cwd?: string } | null {
  if (!args || !args.trim().startsWith("{")) return null
  try {
    const obj = JSON.parse(args) as Record<string, unknown>
    const command =
      typeof obj.command === "string"
        ? obj.command
        : typeof obj.cmd === "string"
          ? obj.cmd
          : ""
    if (!command.trim()) return null
    const cwd = typeof obj.cwd === "string" ? obj.cwd : typeof obj.workdir === "string" ? obj.workdir : undefined
    return { command, cwd }
  } catch {
    return null
  }
}

export function TrajectoryInspectorPane({
  width,
  selectedEntry,
  inspectorTab,
  onSelectTab,
  onClose,
}: TrajectoryInspectorPaneProps) {
  const { t } = useTranslation()
  const [thinkingOpen, setThinkingOpen] = useState(true)
  const [copiedJsonTab, setCopiedJsonTab] = useState<"raw" | "source" | null>(null)

  const selectedThinking = useMemo(() => {
    if (selectedEntry.thinkingPreview) return selectedEntry.thinkingPreview
    const rb = selectedEntry.blocks?.find((b) => b.type === "REASONING")
    return rb?.text || ""
  }, [selectedEntry])

  const selectedSourceJson = useMemo(() => {
    if (selectedEntry.sourceMeta && Object.keys(selectedEntry.sourceMeta).length > 0) {
      return selectedEntry.sourceMeta
    }
    return {
      kind: selectedEntry.source || selectedEntry.kind,
      turnNumber: selectedEntry.turnNumber,
      stepNumber: selectedEntry.stepNumber,
      ...(selectedEntry.requestNumber ? { requestNumber: selectedEntry.requestNumber } : {}),
      ...(selectedEntry.compactionId ? { compactionId: selectedEntry.compactionId } : {}),
      ...(selectedEntry.agentCategory ? { agentCategory: selectedEntry.agentCategory } : {}),
      ...(selectedEntry.runtimeType ? { runtimeType: selectedEntry.runtimeType } : {}),
    }
  }, [selectedEntry])

  const toolCall = useMemo(() => trajectoryEntryToToolCall(selectedEntry), [selectedEntry])
  const toolClassification = useMemo(
    () => (toolCall ? classifyToolArchetype(toolCall.verb, toolCall.rawName) : null),
    [toolCall],
  )
  const terminalCmd = useMemo(
    () =>
      toolCall && toolClassification?.archetype === "terminal"
        ? tryExtractCommand(toolCall.arguments)
        : null,
    [toolCall, toolClassification],
  )

  const copyJsonPayload = (tab: "raw" | "source", payload: unknown) => {
    const text = JSON.stringify(payload, null, 2)
    void navigator.clipboard?.writeText(text)
    setCopiedJsonTab(tab)
    window.setTimeout(() => {
      setCopiedJsonTab((cur) => (cur === tab ? null : cur))
    }, 1500)
  }

  const selMeta = kindMeta(selectedEntry, t)
  const cp = extractCompactOverview(selectedEntry)

  const renderStructuredToolCard = () => {
    if (!toolCall) return null
    return (
      <div className="space-y-1.5" data-testid="trajectory-structured-tool">
        {terminalCmd ? (
          <TerminalToolCard
            command={terminalCmd.command}
            cwd={terminalCmd.cwd}
            output={toolCall.rawOutput}
            summary={toolCall.summary}
            status={toolCall.status}
          />
        ) : (
          <BuiltInToolDetailCard tool={toolCall} />
        )}
      </div>
    )
  }

  return (
    <aside
      style={{ width }}
      className="flex shrink-0 flex-col border-l border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)]"
    >
      {/* Drawer Header */}
      <div className="flex items-center justify-between px-4 pt-3.5 pb-2">
        <div className="flex items-center gap-2">
          <Badge variant={selMeta.badge}>
            {selMeta.icon === "brain" && <Brain className="h-3 w-3 shrink-0" />}
            {selMeta.icon === "reply" && <MessageSquare className="h-3 w-3 shrink-0" />}
            <span>{selMeta.label}</span>
          </Badge>
          <span className="text-[12px] text-[var(--ai4j-text-muted)]">
            {t("trajectoryView.inspector.turnStep", {
              turn: selectedEntry.turnNumber || 1,
              step: selectedEntry.stepNumber || 1,
            })}
          </span>
        </div>
        <button
          type="button"
          onClick={onClose}
          className="rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          aria-label={t("trajectoryView.inspector.close")}
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>

      {/* 4 Sub-tabs */}
      <div className="flex items-center gap-4 border-b border-[var(--ai4j-border-subtle)] px-4">
        {(
          [
            ["overview", t("trajectoryView.inspector.tabs.overview")],
            ["preview", t("trajectoryView.inspector.tabs.preview")],
            ["raw", t("trajectoryView.inspector.tabs.raw")],
            ["source", t("trajectoryView.inspector.tabs.source")],
          ] as const
        ).map(([tabId, label]) => {
          const active = inspectorTab === tabId
          return (
            <button
              key={tabId}
              type="button"
              onClick={() => onSelectTab(tabId)}
              className={cn(
                "relative pb-2 text-[12.5px] transition-colors cursor-pointer",
                active
                  ? "font-medium text-[var(--ai4j-accent)]"
                  : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {label}
              {active && (
                <span className="absolute right-0 bottom-0 left-0 h-[2px] rounded-full bg-[var(--ai4j-accent)]" />
              )}
            </button>
          )
        })}
      </div>

      {/* Drawer Body */}
      <div className="min-h-0 flex-1 overflow-y-auto px-4 py-3.5 text-[12.5px]">
        {inspectorTab === "overview" && (
          <div className="space-y-4">
            <dl className="grid grid-cols-[72px_1fr] gap-y-2 text-[12.5px]">
              <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.inspector.source")}</dt>
              <dd className="font-mono text-[var(--ai4j-text-primary)]">
                {selectedEntry.requestNumber
                  ? t("trajectoryView.requestNumberFull", { number: selectedEntry.requestNumber })
                  : selectedEntry.source || "-"}
              </dd>
              <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.inspector.status")}</dt>
              <dd className="text-[var(--ai4j-text-primary)]">
                {statusLabel(selectedEntry.status, t)}
              </dd>
              {selectedEntry.tokenCount !== undefined && selectedEntry.tokenCount > 0 && (
                <>
                  <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.inspector.tokens")}</dt>
                  <dd className="font-mono text-[var(--ai4j-text-primary)]">
                    {selectedEntry.tokenCount} tok
                  </dd>
                </>
              )}
              <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.inspector.duration")}</dt>
              <dd className="font-mono text-[var(--ai4j-text-primary)]">
                {formatSec(selectedEntry.durationMs ?? 0, t)}
              </dd>
              {selectedEntry.agentCategory && (
                <>
                  <dt className="text-[var(--ai4j-text-dim)]">
                    {t("trajectoryView.inspector.agentType")}
                  </dt>
                  <dd className="font-mono text-[var(--ai4j-text-primary)]">
                    {selectedEntry.agentCategory} ({selectedEntry.runtimeType || "ai4j-sdk"})
                  </dd>
                </>
              )}
            </dl>

            {cp && (
              <div className="rounded-xl border border-teal-500/25 bg-teal-500/10 p-3">
                <div className="mb-2 flex items-center justify-between gap-2 text-[11.5px] font-medium text-teal-700 dark:text-teal-300">
                  <span>{t("trajectoryView.compact.title")}</span>
                  {cp.savedPct > 0 && (
                    <span className="rounded-full bg-teal-500/15 px-2 py-0.5 font-mono text-[10.5px] font-semibold">
                      -{cp.savedPct}%
                    </span>
                  )}
                </div>
                <dl className="grid grid-cols-[72px_1fr] gap-y-1.5 text-[12px]">
                  <dt className="text-[var(--ai4j-text-muted)]">{t("trajectoryView.compact.tokenDelta")}</dt>
                  <dd className="font-mono font-medium text-[var(--ai4j-text-primary)]">
                    {formatTokens(cp.beforeTokens)} → {formatTokens(cp.afterTokens)} tok
                  </dd>
                  {cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined && (
                    <>
                      <dt className="text-[var(--ai4j-text-muted)]">
                        {t("trajectoryView.compact.messageCount")}
                      </dt>
                      <dd className="font-mono text-[var(--ai4j-text-primary)]">
                        {t("trajectoryView.compact.messageDelta", {
                          before: cp.beforeItemCount,
                          after: cp.afterItemCount,
                        })}
                      </dd>
                    </>
                  )}
                  <dt className="text-[var(--ai4j-text-muted)]">{t("trajectoryView.compact.strategy")}</dt>
                  <dd className="flex flex-wrap items-center gap-1.5 font-mono text-[var(--ai4j-text-primary)]">
                    <span>
                      {cp.strategy ||
                        (cp.automatic
                          ? t("trajectoryView.compact.autoStrategy")
                          : t("trajectoryView.compact.manualStrategy"))}
                      {cp.automatic !== undefined && cp.strategy
                        ? cp.automatic
                          ? t("trajectoryView.compact.autoSuffix")
                          : t("trajectoryView.compact.manualSuffix")
                        : ""}
                    </span>
                    {cp.forkedPrefix && (
                      <span
                        title={t("trajectoryView.compact.kvReuseTitle")}
                        className="inline-flex items-center rounded bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 font-sans text-[10.5px] font-medium text-[var(--ai4j-accent)]"
                      >
                        {t("trajectoryView.compact.kvReuse")}
                      </span>
                    )}
                  </dd>
                  <dt className="text-[var(--ai4j-text-muted)]">{t("trajectoryView.compact.fallback")}</dt>
                  <dd>
                    {cp.fallbackSummary ? (
                      <span className="inline-flex items-center rounded bg-amber-500/15 px-1.5 py-0.5 text-[11px] font-medium text-amber-700 dark:text-amber-300">
                        {t("trajectoryView.compact.fallbackYes")}
                      </span>
                    ) : (
                      <span className="inline-flex items-center rounded bg-emerald-500/15 px-1.5 py-0.5 text-[11px] font-medium text-emerald-700 dark:text-emerald-300">
                        {t("trajectoryView.compact.fallbackNo")}
                      </span>
                    )}
                  </dd>
                </dl>
              </div>
            )}

            {/* Preview section: structured tool card for tool entries, collapsible thinking + preview otherwise */}
            <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
              <div className="mb-1.5 flex items-center justify-between text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
                <span>
                  {toolCall
                    ? t("trajectoryModern.structuredPreview")
                    : t("trajectoryView.inspector.tabs.preview")}
                </span>
                <button
                  type="button"
                  onClick={() => onSelectTab(toolCall ? "raw" : "preview")}
                  className="text-[var(--ai4j-accent)] hover:underline cursor-pointer"
                >
                  {toolCall
                    ? t("trajectoryView.inspector.tabs.raw")
                    : t("trajectoryView.inspector.expandFull")}
                </button>
              </div>

              {toolCall ? (
                renderStructuredToolCard()
              ) : (
                <>
                  {selectedThinking && (
                    <div className="mb-2.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5">
                      <button
                        type="button"
                        onClick={() => setThinkingOpen((v) => !v)}
                        className="flex w-full items-center gap-1 text-[11.5px] font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        <span>{t("trajectoryView.kinds.thinking")}</span>
                        {thinkingOpen ? (
                          <ChevronDown className="h-3.5 w-3.5" />
                        ) : (
                          <ChevronRight className="h-3.5 w-3.5" />
                        )}
                      </button>
                      {thinkingOpen && (
                        <div className="mt-1.5 max-h-44 overflow-y-auto text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-words">
                          {selectedThinking}
                        </div>
                      )}
                    </div>
                  )}

                  {(!selectedThinking ||
                    (selectedEntry.preview &&
                      selectedEntry.preview.trim() !== selectedThinking.trim())) && (
                    <div className="max-h-48 overflow-y-auto rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-words">
                      {selectedEntry.preview ||
                        selectedEntry.summary ||
                        t("trajectoryView.inspector.emptyContent")}
                    </div>
                  )}
                </>
              )}
            </div>

            {/* Request Timing */}
            {(selectedEntry.kind === "assistant" ||
              selectedEntry.kind === "thinking" ||
              selectedEntry.startedAtMs ||
              (selectedEntry.ttftMs !== undefined && selectedEntry.ttftMs >= 0)) && (
              <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                <div className="mb-2 text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
                  {t("trajectoryView.timing.title")}
                </div>
                <dl className="grid grid-cols-[88px_1fr] gap-y-2 text-[12px]">
                  <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.timing.startTime")}</dt>
                  <dd className="font-mono text-[var(--ai4j-text-primary)]">
                    {formatTimestampMs(selectedEntry.startedAtMs || selectedEntry.timestampMs)}
                  </dd>
                  <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.timing.totalDuration")}</dt>
                  <dd className="font-mono text-[var(--ai4j-text-primary)]">
                    {formatSec(selectedEntry.durationMs, t)}
                  </dd>
                  <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.timing.ttft")}</dt>
                  <dd className="font-mono text-[var(--ai4j-text-primary)]">
                    {selectedEntry.ttftMs !== undefined && selectedEntry.ttftMs >= 0
                      ? formatSec(selectedEntry.ttftMs, t)
                      : "-"}
                  </dd>
                  <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.timing.generation")}</dt>
                  <dd className="font-mono text-[var(--ai4j-text-primary)]">
                    {selectedEntry.generationMs !== undefined
                      ? formatSec(selectedEntry.generationMs, t)
                      : formatSec(selectedEntry.durationMs, t)}
                  </dd>
                  <dt className="text-[var(--ai4j-text-dim)]">{t("trajectoryView.timing.throughput")}</dt>
                  <dd className="font-mono text-[var(--ai4j-text-primary)]">
                    {selectedEntry.tokensPerSec && selectedEntry.tokensPerSec > 0
                      ? `${selectedEntry.tokensPerSec.toFixed(1)} tok/s`
                      : "-"}
                  </dd>
                </dl>
              </div>
            )}

            {selectedEntry.blocks && selectedEntry.blocks.length > 0 && (
              <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                <div className="mb-1.5 text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
                  {t("trajectoryView.inspector.typedIrBlocks")}
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {selectedEntry.blocks.map((blk, i) => (
                    <Badge key={i} variant="outline" className="font-mono text-[10.5px]">
                      {blk.type}
                      {blk.name ? `:${blk.name}` : ""}
                    </Badge>
                  ))}
                </div>
              </div>
            )}
          </div>
        )}

        {inspectorTab === "preview" && (
          <div className="space-y-3">
            {toolCall ? (
              renderStructuredToolCard()
            ) : (
              <>
                {selectedThinking && (
                  <div>
                    <div className="mb-1 text-[11.5px] font-medium text-sky-600 dark:text-cyan-400">
                      {t("trajectoryView.inspector.thinkingProcess")}
                    </div>
                    <div className="rounded-xl border border-sky-500/25 bg-sky-500/10 p-3 text-[12px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre-wrap break-words">
                      {selectedThinking}
                    </div>
                  </div>
                )}
                {(!selectedThinking ||
                  (selectedEntry.preview &&
                    selectedEntry.preview.trim() !== selectedThinking.trim())) && (
                  <div className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-words">
                    {selectedEntry.preview ||
                      selectedEntry.summary ||
                      t("trajectoryView.inspector.noPreviewContent")}
                  </div>
                )}
              </>
            )}
          </div>
        )}

        {inspectorTab === "raw" && (
          <div className="space-y-2">
            <div className="flex items-center justify-end">
              <button
                type="button"
                onClick={() => copyJsonPayload("raw", selectedEntry.rawContent ?? selectedEntry)}
                className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 py-1 text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                {copiedJsonTab === "raw" ? (
                  <>
                    <Check className="h-3 w-3 text-emerald-500" />
                    <span>{t("common.copied")}</span>
                  </>
                ) : (
                  <>
                    <Copy className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                    <span>{t("trajectoryView.inspector.copyJson")}</span>
                  </>
                )}
              </button>
            </div>
            <pre className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 font-mono text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-all">
              {JSON.stringify(selectedEntry.rawContent ?? selectedEntry, null, 2)}
            </pre>
          </div>
        )}

        {inspectorTab === "source" && (
          <div className="space-y-2">
            <div className="flex items-center justify-end">
              <button
                type="button"
                onClick={() => copyJsonPayload("source", selectedSourceJson)}
                className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2 py-1 text-[11px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                {copiedJsonTab === "source" ? (
                  <>
                    <Check className="h-3 w-3 text-emerald-500" />
                    <span>{t("common.copied")}</span>
                  </>
                ) : (
                  <>
                    <Copy className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                    <span>{t("trajectoryView.inspector.copyJson")}</span>
                  </>
                )}
              </button>
            </div>
            <pre className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3 font-mono text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)] whitespace-pre-wrap break-all">
              {JSON.stringify(selectedSourceJson, null, 2)}
            </pre>
          </div>
        )}
      </div>
    </aside>
  )
}
