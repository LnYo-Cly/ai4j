import { Check, Hash, Inbox, MessageSquareReply, RefreshCw, Send } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterM2Client } from "@/api/centerDispatchClient"
import type { PeerMessageRecord } from "@/api/centerDispatchTypes"
import type { CenterSseEventFrame } from "@/api/centerTypes"
import { badgeFromMap, DashedEmpty, SelectBox, useSseEventRefresh } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"

export interface CenterPeerInboxTabProps {
  m2Client: HarnessCenterM2Client, defaultActorId?: string, recentEvents?: CenterSseEventFrame[]
  onError: (err: unknown, entityId?: string | null) => void, onToast: (msg: string) => void
}

const PEER_BADGE = { UNREAD: "amber", ACKNOWLEDGED: "blue", REPLIED: "emerald", EXPIRED: "rose" } as const
const STATUS_KEYS = [
  ["", "centerPeers.filters.statusAll"], ["UNREAD", "centerPeers.filters.statusUnread"],
  ["ACKNOWLEDGED", "centerPeers.filters.statusAcknowledged"], ["REPLIED", "centerPeers.filters.statusReplied"], ["EXPIRED", "centerPeers.filters.statusExpired"],
] as const
const COMPOSE_FIELDS = [
  ["recipient", "peers-send-recipient", "centerPeers.compose.recipientLabel", "centerPeers.compose.recipientPlaceholder", true],
  ["topic", "peers-send-topic", "centerPeers.compose.topicLabel", "centerPeers.compose.topicPlaceholder", false],
  ["correlation", "peers-send-correlation", "centerPeers.compose.correlationLabel", "centerPeers.compose.correlationPlaceholder", true],
] as const

export interface PeerThreadGroup {
  key: string
  label: string
  isDirect: boolean
  messages: PeerMessageRecord[]
}

export function groupPeerInboxThreads(items: PeerMessageRecord[]): PeerThreadGroup[] {
  const byId = new Map<string, PeerMessageRecord>()
  for (const m of items) byId.set(m.messageId, m)

  const resolveThreadKey = (msg: PeerMessageRecord): { key: string; isDirect: boolean; corr: string } => {
    const directCorr = (msg.correlationId || "").trim()
    if (directCorr) return { key: directCorr, isDirect: false, corr: directCorr }
    let cur: PeerMessageRecord = msg
    const visited = new Set<string>([cur.messageId])
    while (cur.replyToMessageId) {
      const parent = byId.get(cur.replyToMessageId)
      if (!parent) return { key: cur.replyToMessageId, isDirect: true, corr: "" }
      if (visited.has(parent.messageId)) break
      visited.add(parent.messageId)
      const parentCorr = (parent.correlationId || "").trim()
      if (parentCorr) return { key: parentCorr, isDirect: false, corr: parentCorr }
      cur = parent
    }
    return { key: cur.messageId, isDirect: true, corr: "" }
  }

  const groups = new Map<string, PeerThreadGroup>()
  for (const msg of items) {
    const { key, isDirect, corr } = resolveThreadKey(msg)
    const existing = groups.get(key)
    const candidateLabel = corr || (msg.topic || "").trim()
    if (existing) {
      existing.messages.push(msg)
      if (!existing.label && candidateLabel) existing.label = candidateLabel
    } else {
      groups.set(key, { key, label: candidateLabel, isDirect, messages: [msg] })
    }
  }
  return Array.from(groups.values())
}

export function CenterPeerInboxTab({ m2Client, defaultActorId = "", recentEvents = [], onError, onToast }: CenterPeerInboxTabProps) {
  const { t } = useTranslation()
  const [filter, setFilter] = useState({ recipient: defaultActorId, status: "", correlation: "", includeExpired: false })
  const [compose, setCompose] = useState({ recipient: "", topic: "", correlation: "", body: "" })
  const [inbox, setInbox] = useState({ items: [] as PeerMessageRecord[], nextCursor: null as string | null, hasMore: false, loading: false, sseSynced: false })
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [reply, setReply] = useState({ targetId: null as string | null, text: "" })
  const callbacksRef = useRef({ onError, onToast })
  callbacksRef.current = { onError, onToast }

  const loadInbox = useCallback(async (opts?: { append?: boolean, cursor?: string | null }) => {
    setInbox((s) => ({ ...s, loading: true }))
    try {
      const page = await m2Client.queryPeerInbox({
        recipient: filter.recipient.trim() || undefined, status: filter.status.trim() || undefined,
        correlationId: filter.correlation.trim() || undefined, includeExpired: filter.includeExpired,
        cursor: opts?.append ? opts.cursor : undefined, limit: 50,
      })
      const incoming = Array.isArray(page.items) ? page.items : []
      setInbox((prev) => {
        const seen = new Set(prev.items.map((m) => m.messageId))
        return { ...prev, items: opts?.append ? [...prev.items, ...incoming.filter((m) => !seen.has(m.messageId))] : incoming, nextCursor: page.nextCursor ?? null, hasMore: Boolean(page.hasMore), loading: false }
      })
    } catch (err) {
      callbacksRef.current.onError(err)
      setInbox((s) => ({ ...s, loading: false }))
    }
  }, [filter.correlation, filter.includeExpired, filter.recipient, filter.status, m2Client])

  useEffect(() => { void loadInbox({ append: false }) }, [loadInbox])
  useSseEventRefresh(recentEvents, "peer.message_received", () => {
    setInbox((s) => ({ ...s, sseSynced: true }))
    void loadInbox({ append: false })
  })

  const runPeerOp = async (key: string, entityId: string, fn: () => Promise<void>) => {
    setBusyKey(key)
    try { await fn() } catch (err) { onError(err, entityId) } finally { setBusyKey(null) }
  }

  const handleSend = () => {
    const recipient = compose.recipient.trim()
    const body = compose.body.trim()
    if (!recipient || !body) return
    void runPeerOp("send", recipient, async () => {
      const res = await m2Client.sendPeerMessage({ recipientActorId: recipient, topic: compose.topic.trim() || undefined, correlationId: compose.correlation.trim() || undefined, body })
      setCompose((c) => ({ ...c, body: "" }))
      onToast(t("centerPeers.compose.sentToast", { id: res.messageId }))
      await loadInbox({ append: false })
    })
  }

  const handleAck = (msg: PeerMessageRecord) => void runPeerOp(`ack:${msg.messageId}`, msg.messageId, async () => {
    const res = await m2Client.ackPeerMessage(msg.messageId)
    setInbox((s) => ({ ...s, items: s.items.map((i) => (i.messageId === msg.messageId ? res.message : i)) }))
    onToast(t("centerPeers.list.ackedToast", { id: msg.messageId }))
  })

  const handleReply = (msg: PeerMessageRecord) => {
    const body = reply.text.trim()
    if (!body) return
    void runPeerOp(`reply:${msg.messageId}`, msg.messageId, async () => {
      const res = await m2Client.replyPeerMessage(msg.messageId, { body, correlationId: msg.correlationId || undefined })
      setReply({ targetId: null, text: "" })
      onToast(t("centerPeers.list.repliedToast", { id: res.messageId }))
      await loadInbox({ append: false })
    })
  }

  const threadGroups = useMemo(() => groupPeerInboxThreads(inbox.items), [inbox.items])

  return (
    <div data-testid="center-peers-tab" className="min-h-0 flex-1 overflow-y-auto p-5">
      <div className="mx-auto w-full max-w-5xl space-y-5">
      <div className="rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/85 p-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]"><Inbox className="h-4 w-4 text-[var(--ai4j-text-muted)]" /><span>{t("centerPeers.compose.title")}</span></h3>
          {inbox.sseSynced && <Badge data-testid="peers-sse-sync-badge" variant="emerald">{t("centerPeers.list.sseRefreshHint")}</Badge>}
        </div>
        <div className="mt-3 grid grid-cols-1 gap-3 md:grid-cols-3">
          {COMPOSE_FIELDS.map(([key, testId, lbl, ph, mono]) => (
            <div key={key} className="space-y-1">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t(lbl)}</label>
              <Input data-testid={testId} value={compose[key]} onChange={(e) => setCompose((c) => ({ ...c, [key]: e.target.value }))} placeholder={t(ph)} className={`h-8 bg-[var(--ai4j-surface-elevated)] text-xs ${mono ? "font-mono" : ""}`} />
            </div>
          ))}
        </div>
        <div className="mt-3 flex flex-wrap items-center gap-2">
          <Input data-testid="peers-send-body" value={compose.body} onChange={(e) => setCompose((c) => ({ ...c, body: e.target.value }))} placeholder={t("centerPeers.compose.bodyPlaceholder")} className="h-8 min-w-[200px] flex-1 bg-[var(--ai4j-surface-elevated)] text-xs" />
          <Button size="sm" variant="primary" data-testid="peers-send-btn" disabled={busyKey === "send" || !compose.recipient.trim() || !compose.body.trim()} onClick={handleSend}><Send className="h-3.5 w-3.5" /><span>{busyKey === "send" ? t("centerPeers.compose.sending") : t("centerPeers.compose.sendBtn")}</span></Button>
        </div>
      </div>

      <div className="space-y-3">
        <div className="flex flex-wrap items-center gap-2">
          <Input data-testid="peers-filter-recipient" aria-label={t("centerPeers.compose.recipientLabel")} value={filter.recipient} onChange={(e) => setFilter((f) => ({ ...f, recipient: e.target.value }))} placeholder={t("centerPeers.filters.recipientPlaceholder")} className="h-8 w-full font-mono text-xs sm:w-52" />
          <SelectBox testId="peers-filter-status" value={filter.status} onChange={(status) => setFilter((f) => ({ ...f, status }))} className="h-8 text-xs" options={STATUS_KEYS.map(([value, key]) => ({ value, label: t(key) }))} />
          <Input data-testid="peers-filter-correlation" value={filter.correlation} onChange={(e) => setFilter((f) => ({ ...f, correlation: e.target.value }))} placeholder={t("centerPeers.filters.correlationPlaceholder")} className="h-8 w-full font-mono text-xs sm:w-44" />
          <div className="inline-flex items-center gap-2 text-xs text-[var(--ai4j-text-secondary)]">
            <Switch size="sm" data-testid="peers-filter-expired" checked={filter.includeExpired} onCheckedChange={(checked) => setFilter((f) => ({ ...f, includeExpired: checked }))} aria-label={t("centerPeers.filters.includeExpired")} />
            <span>{t("centerPeers.filters.includeExpired")}</span>
          </div>
          <Button size="sm" variant="outline" data-testid="peers-refresh-btn" disabled={inbox.loading} onClick={() => void loadInbox({ append: false })}><RefreshCw className={`h-3.5 w-3.5 ${inbox.loading ? "animate-spin" : ""}`} /><span>{t("centerPeers.filters.applyBtn")}</span></Button>
          <span className="ml-auto font-mono text-[12px] tabular-nums text-[var(--ai4j-text-dim)]">{t("centerPeers.list.loadedCount", { count: inbox.items.length })}</span>
        </div>
        <div data-testid="peers-message-list" className="space-y-3">
          {inbox.items.length === 0 ? <DashedEmpty className="p-6 text-[12px]">{t("centerPeers.list.empty")}</DashedEmpty> : threadGroups.map((group) => (
            <div key={group.key} data-testid={`peers-thread-${group.key}`} className="rounded-2xl bg-[var(--ai4j-surface-1)]/85 p-3">
              <div className="mb-2 flex flex-wrap items-center justify-between gap-2 px-1 text-[12px] text-[var(--ai4j-text-dim)]">
                <span className="inline-flex items-center gap-1 font-mono font-medium text-[var(--ai4j-text-secondary)]">
                  <Hash className="h-3 w-3 text-[var(--ai4j-text-dim)]" />
                  <span>{group.label || t("centerPeers.list.directThread")}</span>
                </span>
                <span className="font-mono text-[12px] tabular-nums">{t("centerPeers.list.threadCount", { count: group.messages.length })}</span>
              </div>
              <div className="space-y-2">
                {group.messages.map((msg) => {
                  const status = (msg.status || "UNREAD").toUpperCase()
                  const replying = reply.targetId === msg.messageId
                  const sender = msg.senderActorId || (msg as { sender?: string }).sender || "agent"
                  const recipient = msg.recipientActorId || (msg as { recipient?: string }).recipient || ""
                  const initial = sender.replace(/^(agent|human|node|edge):/i, "").slice(0, 2).toUpperCase() || "AG"
                  return (
                    <div key={msg.messageId} data-testid={`peers-message-${msg.messageId}`} className="rounded-xl bg-[var(--ai4j-surface-elevated)] p-3 shadow-[var(--ai4j-shadow-sm)] ring-1 ring-black/[0.04] dark:ring-white/[0.06]">
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div className="flex min-w-0 flex-1 items-start gap-2.5">
                          <span aria-hidden="true" className="mt-0.5 flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-[var(--ai4j-surface-2)] font-mono text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{initial}</span>
                          <div className="min-w-0 flex-1 space-y-1">
                            <div className="flex flex-wrap items-center gap-1.5 text-[12px]">
                              <span className="font-mono font-medium text-[var(--ai4j-text-primary)]">{t("centerPeers.list.fromTo", { sender, recipient })}</span>
                              <Badge variant={badgeFromMap(PEER_BADGE, status)}>{status}</Badge>
                              {msg.topic && <Badge variant="outline">{msg.topic}</Badge>}
                              {msg.correlationId && <Badge variant="default">{msg.correlationId}</Badge>}
                              {msg.replyToMessageId && <Badge variant="default">{t("centerPeers.list.replyToBadge", { id: msg.replyToMessageId })}</Badge>}
                            </div>
                            <p className="whitespace-pre-wrap break-words text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">{msg.body || JSON.stringify(msg.payload || {})}</p>
                          </div>
                        </div>
                        <div className="flex shrink-0 items-center gap-1.5">
                          {status === "UNREAD" && <Button size="sm" variant="outline" data-testid={`peers-ack-btn-${msg.messageId}`} disabled={busyKey === `ack:${msg.messageId}`} onClick={() => handleAck(msg)}><Check className="h-3.5 w-3.5" /><span>{busyKey === `ack:${msg.messageId}` ? t("centerPeers.list.acking") : t("centerPeers.list.ackBtn")}</span></Button>}
                          <Button size="sm" variant="ghost" data-testid={`peers-reply-toggle-${msg.messageId}`} onClick={() => setReply({ targetId: replying ? null : msg.messageId, text: "" })}><MessageSquareReply className="h-3.5 w-3.5" /><span>{t("centerPeers.list.replyBtn")}</span></Button>
                        </div>
                      </div>
                      {replying && (
                        <div className="mt-2.5 flex flex-wrap items-center gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
                          <Input data-testid={`peers-reply-input-${msg.messageId}`} value={reply.text} onChange={(e) => setReply((r) => ({ ...r, text: e.target.value }))} placeholder={t("centerPeers.list.replyPlaceholder")} className="h-8 flex-1 text-[12px]" />
                          <Button size="sm" variant="primary" data-testid={`peers-reply-submit-${msg.messageId}`} disabled={!reply.text.trim() || busyKey === `reply:${msg.messageId}`} onClick={() => handleReply(msg)}><Send className="h-3.5 w-3.5" /><span>{busyKey === `reply:${msg.messageId}` ? t("centerPeers.list.replying") : t("centerPeers.list.replySubmit")}</span></Button>
                        </div>
                      )}
                    </div>
                  )
                })}
              </div>
            </div>
          ))}
        </div>
        {inbox.hasMore && inbox.nextCursor && (
          <div className="mt-3 flex justify-center"><Button size="sm" variant="outline" data-testid="peers-load-more-btn" disabled={inbox.loading} onClick={() => void loadInbox({ append: true, cursor: inbox.nextCursor })}>{t("centerPeers.list.loadMore")}</Button></div>
        )}
      </div>
      </div>
    </div>
  )
}
