import { AlertCircle, AlertTriangle, ArrowRight, ArrowUp, Bot, Cpu, Loader2, MessageSquarePlus, MessagesSquare, Users } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { cn } from "@/lib/utils"
import {
  buildCollaborationChannelFeed,
  normalizeActivityQuadState,
  resolveAgentEntityKind,
  resolveWorkerExecution,
  type CollaborationMessageItem,
} from "@/lib/workerRouting"
import type { AgentActivityItem, HarnessOverview } from "@/types"

export interface AgentChannelTimelineProps {
  activities: AgentActivityItem[]
  harnessOverview?: HarnessOverview | null
  sentSteers: Record<string, Array<{ id: string; text: string; timestamp: string }>>
  selectedWorkerId?: string | null
  onSelectWorker: (workerId: string) => void
  onSendDirectSteer: (worker: AgentActivityItem, text: string) => Promise<void>
}

const KIND_BADGE: Record<CollaborationMessageItem["kind"], { key: string; variant: "blue" | "violet" | "emerald" | "amber" }> = {
  steer: { key: "overviewPanel.channelSteerBadge", variant: "blue" },
  handoff: { key: "overviewPanel.channelHandoffBadge", variant: "violet" },
  update: { key: "overviewPanel.channelUpdateBadge", variant: "emerald" },
  escalation: { key: "overviewPanel.channelEscalationBadge", variant: "amber" },
}

export function AgentChannelTimeline({
  activities,
  harnessOverview,
  sentSteers,
  selectedWorkerId,
  onSelectWorker,
  onSendDirectSteer,
}: AgentChannelTimelineProps) {
  const { t } = useTranslation()
  const [filterWorkerId, setFilterWorkerId] = useState<string>("all")
  const [targetWorkerId, setTargetWorkerId] = useState<string>(() => selectedWorkerId || "")
  const [draft, setDraft] = useState("")
  const [sending, setSending] = useState(false)
  const [sendError, setSendError] = useState<string | null>(null)

  const steerableWorkers = useMemo(
    () =>
      activities.filter(
        (act) => normalizeActivityQuadState(act, harnessOverview) === "working" && Boolean(resolveWorkerExecution(act, harnessOverview).executionId),
      ),
    [activities, harnessOverview],
  )
  const resolvedTarget = useMemo(
    () => steerableWorkers.find((w) => w.id === targetWorkerId) ?? steerableWorkers.find((w) => w.id === selectedWorkerId) ?? steerableWorkers[0] ?? null,
    [steerableWorkers, targetWorkerId, selectedWorkerId],
  )

  const feed = useMemo(
    () =>
      buildCollaborationChannelFeed({
        activities,
        sentSteers,
        overview: harnessOverview,
        youLabel: t("overviewPanel.channelYou"),
        leadLabel: t("overviewPanel.mainSessionNode"),
      }),
    [activities, sentSteers, harnessOverview, t],
  )

  const visibleFeed = useMemo(() => {
    if (filterWorkerId === "all") return feed
    const filterAct = activities.find((a) => a.id === filterWorkerId)
    return feed.filter(
      (item) => item.workerId === filterWorkerId || Boolean(filterAct?.taskId && item.taskId === filterAct.taskId),
    )
  }, [feed, filterWorkerId, activities])

  const handleSubmit = async () => {
    const clean = draft.trim()
    if (!resolvedTarget || !clean || sending) return
    setSending(true)
    setSendError(null)
    try {
      await onSendDirectSteer(resolvedTarget, clean)
      setDraft("")
    } catch (err) {
      setSendError(err instanceof Error ? err.message : String(err))
    } finally {
      setSending(false)
    }
  }

  return (
    <div data-testid="agent-channel-timeline" className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="ai4j-scroll-fade-x flex shrink-0 items-center gap-1 overflow-x-auto border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/50 px-3 py-2 [scrollbar-width:none]">
        <button
          type="button"
          onClick={() => setFilterWorkerId("all")}
          className={cn(
            "shrink-0 cursor-pointer rounded-lg px-2.5 py-1 text-[12px] font-medium transition-all duration-150",
            filterWorkerId === "all"
              ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)] ring-1 ring-[var(--ai4j-border-default)]"
              : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
          )}
        >
          {t("overviewPanel.channelAllTargets")} ({feed.length})
        </button>
        {activities.map((act) => {
          const meta = resolveAgentEntityKind(act)
          return (
            <button
              key={act.id}
              type="button"
              onClick={() => {
                setFilterWorkerId(act.id)
                setTargetWorkerId(act.id)
              }}
              className={cn(
                "inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-lg px-2 py-1 text-[12px] transition-all duration-150",
                filterWorkerId === act.id
                  ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)] ring-1 ring-[var(--ai4j-border-default)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {meta.kind === "squad" ? <Users className="h-3 w-3" /> : meta.kind === "subagent" ? <Bot className="h-3 w-3" /> : <Cpu className="h-3 w-3" />}
              <span className="max-w-[120px] truncate">{act.label || act.id}</span>
            </button>
          )
        })}
      </div>

      <div className="min-h-0 flex-1 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
        {visibleFeed.length === 0 ? (
          <div className="flex flex-col items-center justify-center gap-2 py-10 text-center text-[12px] text-[var(--ai4j-text-dim)]">
            <MessagesSquare className="h-5 w-5 opacity-60" />
            <span>{t("overviewPanel.channelEmpty")}</span>
          </div>
        ) : (
          visibleFeed.map((msg) => {
            const badge = KIND_BADGE[msg.kind]
            const isOutbound = msg.kind === "steer"
            return (
              <div
                key={msg.id}
                data-testid={`channel-msg-${msg.kind}`}
                className={cn(
                  "group px-3.5 py-2.5 text-[12px] transition-colors",
                  isOutbound
                    ? "bg-[var(--ai4j-accent-soft)]/50 hover:bg-[var(--ai4j-accent-soft)]/70"
                    : msg.kind === "escalation"
                      ? "bg-[var(--radix-amber-3)]/55 hover:bg-[var(--radix-amber-3)]/75"
                      : "hover:bg-[var(--ai4j-alpha-subtle)]",
                )}
              >
                <div className="flex items-center justify-between gap-2 text-[12px]">
                  <div className="flex min-w-0 items-center gap-1.5 font-medium text-[var(--ai4j-text-primary)]">
                    {msg.kind === "escalation" ? <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-warning)]" /> : msg.kind === "steer" ? <MessageSquarePlus className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /> : null}
                    <span className="truncate">{msg.sender}</span>
                    <ArrowRight className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                    <span className="truncate font-normal text-[var(--ai4j-text-muted)]">{msg.recipient}</span>
                  </div>
                  <div className="flex shrink-0 items-center gap-1.5">
                    <Badge variant={badge.variant} className="text-[12px]">{t(badge.key)}</Badge>
                    {msg.timestamp && <span className="font-mono text-[12px] tabular-nums text-[var(--ai4j-text-dim)]">{msg.timestamp}</span>}
                  </div>
                </div>
                <p className="mt-1 whitespace-pre-wrap break-words leading-relaxed text-[var(--ai4j-text-secondary)]">{msg.text}</p>
                {msg.workerId && (
                  <div className="mt-1 flex justify-end">
                    <button
                      type="button"
                      onClick={() => onSelectWorker(msg.workerId!)}
                      className="cursor-pointer text-[12px] font-medium text-[var(--ai4j-text-dim)] opacity-0 transition-all hover:text-[var(--ai4j-accent)] group-hover:opacity-100 focus-visible:opacity-100"
                    >
                      {t("overviewPanel.workerViewDetail")} →
                    </button>
                  </div>
                )}
              </div>
            )
          })
        )}
      </div>

      <div className="shrink-0 space-y-1.5 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2.5">
        {sendError && (
          <div data-testid="channel-steer-error" role="alert" className="flex items-start gap-1.5 rounded-xl border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[12px] text-[var(--ai4j-danger)]">
            <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
            <span className="min-w-0 flex-1 break-words">{sendError}</span>
          </div>
        )}
        {resolvedTarget ? (
          <div className="flex items-center gap-1.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1.5 focus-within:border-[var(--ai4j-accent)]">
            {steerableWorkers.length > 1 ? (
              <select
                aria-label={t("overviewPanel.workerViewChannel")}
                value={resolvedTarget.id}
                onChange={(e) => setTargetWorkerId(e.target.value)}
                className="max-w-[110px] shrink-0 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-accent)] focus:outline-none"
              >
                {steerableWorkers.map((w) => (
                  <option key={w.id} value={w.id}>@{w.label || w.id}</option>
                ))}
              </select>
            ) : (
              <span className="max-w-[110px] shrink-0 truncate rounded-md bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 font-mono text-[12px] font-medium text-[var(--ai4j-accent)]">
                @{resolvedTarget.label || resolvedTarget.id}
              </span>
            )}
            <input
              type="text"
              data-testid="channel-steer-input"
              value={draft}
              disabled={sending}
              onChange={(e) => {
                setDraft(e.target.value)
                if (sendError) setSendError(null)
              }}
              onKeyDown={(e) => {
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault()
                  void handleSubmit()
                }
              }}
              placeholder={t("overviewPanel.channelPlaceholder", { target: resolvedTarget.label || resolvedTarget.id })}
              className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
            />
            <button
              type="button"
              data-testid="channel-steer-send-btn"
              disabled={sending || !draft.trim()}
              onClick={() => void handleSubmit()}
              aria-label={t("overviewPanel.channelSendBtn")}
              className="flex h-6 w-6 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] transition-colors hover:bg-[var(--ai4j-accent-hover)] disabled:cursor-not-allowed disabled:bg-[var(--ai4j-surface-2)] disabled:text-[var(--ai4j-text-dim)]"
            >
              {sending ? <Loader2 className="h-3 w-3 animate-spin" /> : <ArrowUp className="h-3 w-3" />}
            </button>
          </div>
        ) : (
          <div className="px-1 py-0.5 text-center text-[12px] text-[var(--ai4j-text-dim)]">
            {t("overviewPanel.channelReadonlyHint")}
          </div>
        )}
      </div>
    </div>
  )
}
