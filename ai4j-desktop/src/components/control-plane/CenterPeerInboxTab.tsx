import { Check, Inbox, MessageSquareReply, RefreshCw, Send } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterM2Client } from "@/api/centerM2Client"
import type { PeerMessageRecord } from "@/api/centerM2Types"
import type { CenterSseEventFrame } from "@/api/centerTypes"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export interface CenterPeerInboxTabProps {
  m2Client: HarnessCenterM2Client
  defaultActorId?: string
  recentEvents?: CenterSseEventFrame[]
  onError: (err: unknown, entityId?: string | null) => void
  onToast: (msg: string) => void
}

function peerStatusVariant(status: string): "amber" | "emerald" | "blue" | "rose" | "default" {
  switch ((status || "").toUpperCase()) {
    case "UNREAD":
      return "amber"
    case "ACKNOWLEDGED":
      return "blue"
    case "REPLIED":
      return "emerald"
    case "EXPIRED":
      return "rose"
    default:
      return "default"
  }
}

export function CenterPeerInboxTab({
  m2Client,
  defaultActorId = "",
  recentEvents = [],
  onError,
  onToast,
}: CenterPeerInboxTabProps) {
  const { t } = useTranslation()

  const [recipientFilter, setRecipientFilter] = useState(defaultActorId)
  const [statusFilter, setStatusFilter] = useState("")
  const [correlationFilter, setCorrelationFilter] = useState("")
  const [includeExpired, setIncludeExpired] = useState(false)

  const [messages, setMessages] = useState<PeerMessageRecord[]>([])
  const [nextCursor, setNextCursor] = useState<string | null>(null)
  const [hasMore, setHasMore] = useState(false)
  const [loading, setLoading] = useState(false)
  const [sseSynced, setSseSynced] = useState(false)

  const [composeRecipient, setComposeRecipient] = useState("")
  const [composeTopic, setComposeTopic] = useState("")
  const [composeCorrelation, setComposeCorrelation] = useState("")
  const [composeBody, setComposeBody] = useState("")
  const [sending, setSending] = useState(false)

  const [busyMessageId, setBusyMessageId] = useState<string | null>(null)
  const [replyTargetId, setReplyTargetId] = useState<string | null>(null)
  const [replyText, setReplyText] = useState("")
  const callbacksRef = useRef({ onError, onToast })
  callbacksRef.current = { onError, onToast }
  const latestPeerEventKey = useMemo(() => {
    const ev = recentEvents.find((item) => item.eventType === "peer.message_received")
    return ev ? `${ev.eventId}:${ev.seq}` : ""
  }, [recentEvents])
  const lastSeenPeerEventRef = useRef<string>(latestPeerEventKey)

  const loadInbox = useCallback(
    async (opts?: { append?: boolean; cursor?: string | null }) => {
      setLoading(true)
      try {
        const page = await m2Client.queryPeerInbox({
          recipient: recipientFilter.trim() || undefined,
          status: statusFilter.trim() || undefined,
          correlationId: correlationFilter.trim() || undefined,
          includeExpired,
          cursor: opts?.append ? opts.cursor : undefined,
          limit: 50,
        })
        const incoming = Array.isArray(page.items) ? page.items : []
        setMessages((prev) => {
          if (!opts?.append) return incoming
          const seen = new Set(prev.map((m) => m.messageId))
          return [...prev, ...incoming.filter((m) => !seen.has(m.messageId))]
        })
        setNextCursor(page.nextCursor ?? null)
        setHasMore(Boolean(page.hasMore))
      } catch (err) {
        callbacksRef.current.onError(err)
      } finally {
        setLoading(false)
      }
    },
    [correlationFilter, includeExpired, m2Client, recipientFilter, statusFilter],
  )

  useEffect(() => {
    void loadInbox({ append: false })
  }, [loadInbox])

  useEffect(() => {
    if (latestPeerEventKey && latestPeerEventKey !== lastSeenPeerEventRef.current) {
      lastSeenPeerEventRef.current = latestPeerEventKey
      setSseSynced(true)
      void loadInbox({ append: false })
    }
  }, [latestPeerEventKey, loadInbox])

  const handleSend = async () => {
    const recipient = composeRecipient.trim()
    const body = composeBody.trim()
    if (!recipient || !body) return
    setSending(true)
    try {
      const res = await m2Client.sendPeerMessage({
        recipientActorId: recipient,
        topic: composeTopic.trim() || undefined,
        correlationId: composeCorrelation.trim() || undefined,
        body,
      })
      setComposeBody("")
      onToast(t("centerPeers.compose.sentToast", { id: res.messageId }))
      await loadInbox({ append: false })
    } catch (err) {
      onError(err, recipient)
    } finally {
      setSending(false)
    }
  }

  const handleAck = async (msg: PeerMessageRecord) => {
    setBusyMessageId(`ack:${msg.messageId}`)
    try {
      const res = await m2Client.ackPeerMessage(msg.messageId)
      setMessages((prev) =>
        prev.map((item) => (item.messageId === msg.messageId ? res.message : item)),
      )
      onToast(t("centerPeers.list.ackedToast", { id: msg.messageId }))
    } catch (err) {
      onError(err, msg.messageId)
    } finally {
      setBusyMessageId(null)
    }
  }

  const handleReply = async (msg: PeerMessageRecord) => {
    const body = replyText.trim()
    if (!body) return
    setBusyMessageId(`reply:${msg.messageId}`)
    try {
      const res = await m2Client.replyPeerMessage(msg.messageId, {
        body,
        correlationId: msg.correlationId || undefined,
      })
      setReplyTargetId(null)
      setReplyText("")
      onToast(t("centerPeers.list.repliedToast", { id: res.messageId }))
      await loadInbox({ append: false })
    } catch (err) {
      onError(err, msg.messageId)
    } finally {
      setBusyMessageId(null)
    }
  }

  return (
    <div data-testid="center-peers-tab" className="min-h-0 flex-1 space-y-4 overflow-y-auto p-5">
      {/* Compose & Send Card */}
      <div className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h3 className="flex items-center gap-1.5 text-[13.5px] font-semibold text-zinc-900 dark:text-zinc-100">
              <Inbox className="h-4 w-4 text-blue-500" />
              <span>{t("centerPeers.compose.title")}</span>
            </h3>
            <p className="text-[12px] text-zinc-500 dark:text-zinc-400">
              {t("centerPeers.subtitle")}
            </p>
          </div>
          {sseSynced && (
            <Badge data-testid="peers-sse-sync-badge" variant="emerald">
              {t("centerPeers.list.sseRefreshHint")}
            </Badge>
          )}
        </div>

        <div className="mt-3 grid grid-cols-1 gap-2 md:grid-cols-3">
          <Input
            data-testid="peers-send-recipient"
            value={composeRecipient}
            onChange={(e) => setComposeRecipient(e.target.value)}
            placeholder={t("centerPeers.compose.recipientPlaceholder")}
            className="h-8 font-mono text-[12px]"
          />
          <Input
            data-testid="peers-send-topic"
            value={composeTopic}
            onChange={(e) => setComposeTopic(e.target.value)}
            placeholder={t("centerPeers.compose.topicPlaceholder")}
            className="h-8 text-[12px]"
          />
          <Input
            data-testid="peers-send-correlation"
            value={composeCorrelation}
            onChange={(e) => setComposeCorrelation(e.target.value)}
            placeholder={t("centerPeers.compose.correlationPlaceholder")}
            className="h-8 font-mono text-[12px]"
          />
        </div>
        <div className="mt-2 flex flex-wrap items-center gap-2">
          <Input
            data-testid="peers-send-body"
            value={composeBody}
            onChange={(e) => setComposeBody(e.target.value)}
            placeholder={t("centerPeers.compose.bodyPlaceholder")}
            className="h-8 min-w-[240px] flex-1 text-[12px]"
          />
          <Button
            size="sm"
            variant="primary"
            data-testid="peers-send-btn"
            disabled={sending || !composeRecipient.trim() || !composeBody.trim()}
            onClick={() => void handleSend()}
          >
            <Send className="h-3.5 w-3.5" />
            <span>
              {sending ? t("centerPeers.compose.sending") : t("centerPeers.compose.sendBtn")}
            </span>
          </Button>
        </div>
      </div>

      {/* Filter Bar & Message List */}
      <div className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70">
        <div className="flex flex-wrap items-center gap-2">
          <Input
            data-testid="peers-filter-recipient"
            value={recipientFilter}
            onChange={(e) => setRecipientFilter(e.target.value)}
            placeholder={t("centerPeers.filters.recipientPlaceholder")}
            className="h-8 w-52 font-mono text-[12px]"
          />
          <select
            data-testid="peers-filter-status"
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
            className="h-8 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] dark:border-zinc-700 dark:bg-zinc-950"
          >
            <option value="">{t("centerPeers.filters.statusAll")}</option>
            <option value="UNREAD">{t("centerPeers.filters.statusUnread")}</option>
            <option value="ACKNOWLEDGED">{t("centerPeers.filters.statusAcknowledged")}</option>
            <option value="REPLIED">{t("centerPeers.filters.statusReplied")}</option>
            <option value="EXPIRED">{t("centerPeers.filters.statusExpired")}</option>
          </select>
          <Input
            data-testid="peers-filter-correlation"
            value={correlationFilter}
            onChange={(e) => setCorrelationFilter(e.target.value)}
            placeholder={t("centerPeers.filters.correlationPlaceholder")}
            className="h-8 w-44 font-mono text-[12px]"
          />
          <label className="inline-flex items-center gap-1.5 text-[11.5px] text-zinc-600 dark:text-zinc-300">
            <input
              type="checkbox"
              data-testid="peers-filter-expired"
              checked={includeExpired}
              onChange={(e) => setIncludeExpired(e.target.checked)}
            />
            <span>{t("centerPeers.filters.includeExpired")}</span>
          </label>
          <Button
            size="sm"
            variant="outline"
            data-testid="peers-refresh-btn"
            disabled={loading}
            onClick={() => void loadInbox({ append: false })}
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} />
            <span>{t("centerPeers.filters.applyBtn")}</span>
          </Button>
          <span className="ml-auto text-[11.5px] text-zinc-500">
            {t("centerPeers.list.loadedCount", { count: messages.length })}
          </span>
        </div>

        <div data-testid="peers-message-list" className="mt-3 space-y-2.5">
          {messages.length === 0 ? (
            <div className="rounded-xl border border-dashed border-zinc-300/80 p-6 text-center text-[12.5px] text-zinc-500 dark:border-zinc-700">
              {t("centerPeers.list.empty")}
            </div>
          ) : (
            messages.map((msg) => {
              const status = (msg.status || "UNREAD").toUpperCase()
              const isReplyingHere = replyTargetId === msg.messageId
              return (
                <div
                  key={msg.messageId}
                  data-testid={`peers-message-${msg.messageId}`}
                  className="rounded-xl border border-zinc-200/85 bg-zinc-50/70 p-3 dark:border-zinc-800 dark:bg-zinc-950/60"
                >
                  <div className="flex flex-wrap items-start justify-between gap-2">
                    <div className="min-w-0 space-y-1">
                      <div className="flex flex-wrap items-center gap-1.5 text-[12px]">
                        <span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">
                          {t("centerPeers.list.fromTo", {
                            sender: msg.senderActorId,
                            recipient: msg.recipientActorId,
                          })}
                        </span>
                        <Badge variant={peerStatusVariant(status)}>{status}</Badge>
                        {msg.topic && <Badge variant="outline">{msg.topic}</Badge>}
                        {msg.correlationId && <Badge variant="sky">{msg.correlationId}</Badge>}
                        {msg.replyToMessageId && (
                          <Badge variant="default">
                            {t("centerPeers.list.replyToBadge", { id: msg.replyToMessageId })}
                          </Badge>
                        )}
                      </div>
                      <p className="text-[12.5px] text-zinc-800 dark:text-zinc-200">
                        {msg.body || JSON.stringify(msg.payload || {})}
                      </p>
                    </div>

                    <div className="flex shrink-0 items-center gap-1.5">
                      {status === "UNREAD" && (
                        <Button
                          size="sm"
                          variant="outline"
                          data-testid={`peers-ack-btn-${msg.messageId}`}
                          disabled={busyMessageId === `ack:${msg.messageId}`}
                          onClick={() => void handleAck(msg)}
                        >
                          <Check className="h-3.5 w-3.5" />
                          <span>
                            {busyMessageId === `ack:${msg.messageId}`
                              ? t("centerPeers.list.acking")
                              : t("centerPeers.list.ackBtn")}
                          </span>
                        </Button>
                      )}
                      <Button
                        size="sm"
                        variant="ghost"
                        data-testid={`peers-reply-toggle-${msg.messageId}`}
                        onClick={() => {
                          setReplyTargetId(isReplyingHere ? null : msg.messageId)
                          setReplyText("")
                        }}
                      >
                        <MessageSquareReply className="h-3.5 w-3.5" />
                        <span>{t("centerPeers.list.replyBtn")}</span>
                      </Button>
                    </div>
                  </div>

                  {isReplyingHere && (
                    <div className="mt-2.5 flex flex-wrap items-center gap-2 border-t border-zinc-200/70 pt-2.5 dark:border-zinc-800">
                      <Input
                        data-testid={`peers-reply-input-${msg.messageId}`}
                        value={replyText}
                        onChange={(e) => setReplyText(e.target.value)}
                        placeholder={t("centerPeers.list.replyPlaceholder")}
                        className="h-8 flex-1 text-[12px]"
                      />
                      <Button
                        size="sm"
                        variant="primary"
                        data-testid={`peers-reply-submit-${msg.messageId}`}
                        disabled={!replyText.trim() || busyMessageId === `reply:${msg.messageId}`}
                        onClick={() => void handleReply(msg)}
                      >
                        <Send className="h-3.5 w-3.5" />
                        <span>
                          {busyMessageId === `reply:${msg.messageId}`
                            ? t("centerPeers.list.replying")
                            : t("centerPeers.list.replySubmit")}
                        </span>
                      </Button>
                    </div>
                  )}
                </div>
              )
            })
          )}
        </div>

        {hasMore && nextCursor && (
          <div className="mt-3 flex justify-center">
            <Button
              size="sm"
              variant="outline"
              data-testid="peers-load-more-btn"
              disabled={loading}
              onClick={() => void loadInbox({ append: true, cursor: nextCursor })}
            >
              {t("centerPeers.list.loadMore")}
            </Button>
          </div>
        )}
      </div>
    </div>
  )
}
