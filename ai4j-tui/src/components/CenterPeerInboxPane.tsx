import { For, Show, createMemo } from "solid-js"
import type { TuiPeerMessageRecord } from "../client/centerDispatchTypes.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { computeVisibleWindow } from "./centerDualPaneState.js"

export interface CenterPeerInboxPaneProps {
  theme: ResolvedTheme
  selectedIndex: number
  viewportRows?: number
  messages: TuiPeerMessageRecord[]
  feedbackBanner?: string | null
}

function peerSubject(msg: TuiPeerMessageRecord): string {
  if (msg.topic && msg.topic.trim()) return msg.topic.trim()
  if (typeof msg.metadata?.subject === "string" && msg.metadata.subject.trim()) {
    return msg.metadata.subject.trim()
  }
  return "-"
}

function peerSnippet(msg: TuiPeerMessageRecord, maxLen = 42): string {
  const raw = (msg.body || (msg.payload ? JSON.stringify(msg.payload) : "") || "").replace(/\s+/g, " ").trim()
  if (!raw) return "(empty)"
  return raw.length > maxLen ? `${raw.slice(0, maxLen - 1)}…` : raw
}

export function CenterPeerInboxPane(props: CenterPeerInboxPaneProps) {
  const visible = createMemo(() =>
    computeVisibleWindow(props.messages, props.selectedIndex, props.viewportRows ?? 16),
  )
  const selected = createMemo(() => props.messages[props.selectedIndex] ?? props.messages[0] ?? null)
  const unreadCount = createMemo(
    () =>
      props.messages.filter((m) => {
        const st = (m.status || "").toUpperCase()
        return st === "UNREAD" || st === "PENDING"
      }).length,
  )

  return (
    <box flexDirection="row" flexGrow={1} gap={2}>
      {/* Left Pane: PeerInbox Message List */}
      <box flexDirection="column" width="52%" border={true} borderColor={props.theme.border} padding={1}>
        <text fg={props.theme.info}>
          <b>
            PeerInbox ({props.messages.length} · {unreadCount()} unread)
          </b>
        </text>
        <Show
          when={visible().items.length > 0}
          fallback={
            <text fg={props.theme.textDim} marginTop={1}>
              No peer messages in inbox. Use `/peers send &lt;toNode&gt; &lt;message&gt;` to send one.
            </text>
          }
        >
          <box flexDirection="column" marginTop={1}>
            <For each={visible().items}>
              {(msg, idx) => {
                const absIdx = () => visible().start + idx()
                const statusUpper = (msg.status || "UNREAD").toUpperCase()
                const statusColor =
                  statusUpper === "REPLIED"
                    ? props.theme.success
                    : statusUpper === "ACKNOWLEDGED"
                      ? props.theme.info
                      : statusUpper === "EXPIRED"
                        ? props.theme.error
                        : props.theme.warning
                const subj = peerSubject(msg)
                const route = `${msg.senderActorId}->${msg.recipientActorId}`
                return (
                  <box
                    flexDirection="row"
                    gap={1}
                    backgroundColor={absIdx() === props.selectedIndex ? props.theme.backgroundElement : undefined}
                  >
                    <text fg={absIdx() === props.selectedIndex ? props.theme.primary : props.theme.textDim}>
                      {absIdx() === props.selectedIndex ? "▶" : "·"}
                    </text>
                    <text fg={statusColor}>[{statusUpper}]</text>
                    <text fg={props.theme.text}>
                      {`${route}${subj !== "-" ? ` (${subj})` : ""}: ${peerSnippet(msg, 22)}`.slice(0, 44)}
                    </text>
                  </box>
                )
              }}
            </For>
          </box>
        </Show>
      </box>

      {/* Right Pane: Selected Peer Message Details & Actions */}
      <box flexDirection="column" flexGrow={1} border={true} borderColor={props.theme.border} padding={1}>
        <Show when={props.feedbackBanner}>
          <box backgroundColor={props.theme.backgroundElement} paddingLeft={1} paddingRight={1} marginBottom={1}>
            <text fg={props.theme.success}>PeerInbox: {props.feedbackBanner}</text>
          </box>
        </Show>

        <Show
          when={selected()}
          fallback={<text fg={props.theme.textDim}>Select a PeerInbox message to inspect, acknowledge, or reply.</text>}
        >
          {(msg) => (
            <box flexDirection="column">
              <text fg={props.theme.text}>
                <b>
                  {msg().messageId} [{(msg().status || "UNREAD").toUpperCase()}]
                </b>
              </text>
              <text fg={props.theme.info}>
                Route: {msg().senderActorId} -&gt; {msg().recipientActorId}
              </text>
              <text fg={props.theme.textDim}>
                Subject: {peerSubject(msg())} · Corr: {msg().correlationId || "-"}
              </text>
              <Show when={msg().replyToMessageId}>
                <text fg={props.theme.textMuted}>Reply-To: {msg().replyToMessageId}</text>
              </Show>
              <text fg={props.theme.text} marginTop={1}>
                {msg().body || JSON.stringify(msg().payload || {})}
              </text>
              <Show when={msg().acknowledgedBy}>
                <text fg={props.theme.textDim} marginTop={1}>
                  Acknowledged by: {msg().acknowledgedBy}
                </text>
              </Show>
            </box>
          )}
        </Show>

        <text fg={props.theme.textDim} marginTop={1}>
          Keys: c/K ack message · m/Enter inline reply · r refresh · /peers send &lt;to&gt; &lt;msg&gt;
        </text>
      </box>
    </box>
  )
}
