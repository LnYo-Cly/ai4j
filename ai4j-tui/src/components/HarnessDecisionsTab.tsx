import type { KeyEvent } from "@opentui/core"
import { useKeyboard } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal, untrack } from "solid-js"
import {
  extractDecisionsOverviewSnapshot,
  type AdvisoryDecisionPointView,
  type DecisionsApiClient,
  type DecisionsProbeDetail,
  type DecisionsProviderView,
  type DecisionsSettingsView,
} from "../client/decisionsClient.js"
import { nextProposalGateMode, redactSecretTokens } from "../client/decisionsCommands.js"
import type { HarnessOverviewPayload } from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface HarnessDecisionsTabProps {
  active: boolean
  theme: ResolvedTheme
  client?: DecisionsApiClient | null
  overview?: HarnessOverviewPayload | null
  initialProviders?: DecisionsProviderView[]
  initialSettings?: DecisionsSettingsView | null
  initialPoints?: AdvisoryDecisionPointView[]
  onMutated?: () => void
}

function formatCredentialLabel(p: DecisionsProviderView): string {
  const masked = p.apiKeyMasked ? redactSecretTokens(p.apiKeyMasked) : null
  const ref = p.credentialRef ? redactSecretTokens(p.credentialRef) : null
  if (masked && ref) return `${masked} (${ref})`
  if (masked) return masked
  if (ref) return ref
  return p.hasSecret ? "stored-secret" : "no-cred"
}

function fitText(value: string, width: number): string {
  if (value.length <= width) return value.padEnd(width)
  return width <= 1 ? value.slice(0, width) : `${value.slice(0, width - 1)}…`
}

export function HarnessDecisionsTab(props: HarnessDecisionsTabProps) {
  const overviewSeed = () => extractDecisionsOverviewSnapshot(props.overview)
  const [providers, setProviders] = createSignal<DecisionsProviderView[]>(
    props.initialProviders ?? overviewSeed().providers,
  )
  const [settings, setSettings] = createSignal<DecisionsSettingsView | null>(
    props.initialSettings ?? overviewSeed().settings,
  )
  const [points, setPoints] = createSignal<AdvisoryDecisionPointView[]>(
    props.initialPoints ?? overviewSeed().points,
  )
  const [probeCache, setProbeCache] = createSignal<Record<string, DecisionsProbeDetail>>({})
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [loading, setLoading] = createSignal(false)
  const [busyAction, setBusyAction] = createSignal(false)
  const [statusMsg, setStatusMsg] = createSignal<string | null>(null)
  const [statusKind, setStatusKind] = createSignal<"info" | "success" | "warning" | "error">("info")

  const setNotice = (msg: string, kind: "info" | "success" | "warning" | "error" = "info") => {
    setStatusMsg(redactSecretTokens(msg))
    setStatusKind(kind)
  }

  const clampSelection = (listLen: number) => {
    setSelectedIdx((idx) => (listLen <= 0 ? 0 : Math.min(Math.max(0, idx), listLen - 1)))
  }

  const applySettings = (nextSettings: DecisionsSettingsView) => {
    setSettings(nextSettings)
    const defId = nextSettings.defaultProviderId ?? null
    setProviders((prev) => prev.map((p) => ({ ...p, isDefault: Boolean(defId && p.providerId === defId) })))
  }

  const refreshLive = async () => {
    const client = props.client
    if (!client) {
      const seed = overviewSeed()
      if (!props.initialProviders) setProviders(seed.providers)
      if (!props.initialSettings) setSettings(seed.settings)
      if (!props.initialPoints) setPoints(seed.points)
      clampSelection(providers().length)
      return
    }
    setLoading(true)
    try {
      const [provRes, setRes, ptsRes] = await Promise.all([
        client.listProviders(),
        client.getSettings(),
        client.listPoints(),
      ])
      setProviders(provRes.providers ?? [])
      setSettings(setRes)
      setPoints(ptsRes.points ?? [])
      clampSelection((provRes.providers ?? []).length)
    } catch (err) {
      setNotice(`Failed to load Decisions state: ${err instanceof Error ? err.message : String(err)}`, "error")
    } finally {
      setLoading(false)
    }
  }

  createEffect(() => {
    if (!props.active) return
    untrack(() => {
      void refreshLive()
    })
  })

  createEffect(() => {
    if (props.client || !props.overview) return
    const seed = overviewSeed()
    if (!props.initialProviders && seed.providers.length > 0) setProviders(seed.providers)
    if (!props.initialSettings && seed.settings) setSettings(seed.settings)
    if (!props.initialPoints && seed.points.length > 0) setPoints(seed.points)
  })

  const selectedProvider = createMemo(() => {
    const list = providers()
    if (list.length === 0) return null
    return list[selectedIdx()] ?? list[0] ?? null
  })

  const gateMode = () => settings()?.proposalGatePolicy?.mode ?? settings()?.gateMode ?? "off"
  const gateMinConfidence = () => settings()?.proposalGatePolicy?.minConfidence ?? settings()?.gateMinConfidence ?? 0.85
  const gateProviderDisplay = () => {
    const explicit = settings()?.proposalGatePolicy?.providerId ?? settings()?.gateProviderId
    if (explicit) return explicit
    const defId = settings()?.defaultProviderId
    return defId ? `default (${defId})` : "none"
  }

  const runAction = (fn: (client: DecisionsApiClient) => Promise<void>) => {
    const client = props.client
    if (!client) {
      setNotice("Daemon not connected — start ai4j daemon to modify Decisions providers or gate.", "warning")
      return
    }
    if (busyAction()) return
    setBusyAction(true)
    void fn(client)
      .catch((err) => setNotice(`Error: ${err instanceof Error ? err.message : String(err)}`, "error"))
      .finally(() => setBusyAction(false))
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.active) return
    const list = providers()
    if (key.name === "up" || key.name === "k") {
      setSelectedIdx((i) => Math.max(0, i - 1))
      return
    }
    if (key.name === "down" || key.name === "j") {
      setSelectedIdx((i) => Math.min(Math.max(0, list.length - 1), i + 1))
      return
    }
    if (key.name === "r") {
      void refreshLive()
      return
    }
    if (key.name === "g") {
      const next = nextProposalGateMode(gateMode())
      setNotice(`Switching Proposal Gate mode to ${next}...`, "info")
      runAction(async (client) => {
        const updated = await client.updateSettings({ gateMode: next })
        applySettings(updated)
        setNotice(`Proposal Gate mode set to ${updated.gateMode}`, "success")
        props.onMutated?.()
      })
      return
    }

    const target = selectedProvider()
    if (!target) return

    if (key.name === "p") {
      setNotice(`Probing Decisions provider '${target.providerId}'...`, "info")
      runAction(async (client) => {
        const res = await client.probeProvider(target.providerId)
        setProbeCache((prev) => ({ ...prev, [target.providerId]: res.probe }))
        if (res.provider) {
          setProviders((prev) => prev.map((p) => (p.providerId === target.providerId ? res.provider! : p)))
        }
        const detail = res.probe.message ? ` — ${res.probe.message}` : ""
        setNotice(
          `Probe ${res.probe.ok ? "OK" : "FAIL"} (${target.providerId}): ${res.probe.latencyMs}ms · HTTP ${res.probe.statusCode}${detail}`,
          res.probe.ok ? "success" : "warning",
        )
        props.onMutated?.()
      })
      return
    }
    if (key.name === "d") {
      setNotice(`Setting '${target.providerId}' as default Decisions provider...`, "info")
      runAction(async (client) => {
        const updated = await client.updateSettings({ defaultProviderId: target.providerId })
        applySettings(updated)
        setNotice(`Default Decisions provider set to '${target.providerId}'`, "success")
        props.onMutated?.()
      })
      return
    }
    if (key.name === "e") {
      const nextEnabled = !target.enabled
      setNotice(`${nextEnabled ? "Enabling" : "Disabling"} '${target.providerId}'...`, "info")
      runAction(async (client) => {
        const res = await client.saveProvider({ providerId: target.providerId, enabled: nextEnabled })
        setProviders((prev) => prev.map((p) => (p.providerId === target.providerId ? res.provider : p)))
        if (res.settings) applySettings(res.settings)
        setNotice(`Provider '${target.providerId}' ${nextEnabled ? "enabled" : "disabled"}`, "success")
        props.onMutated?.()
      })
    }
  })

  const gateModeColor = () => {
    const mode = gateMode()
    if (mode === "auto-promote") return props.theme.success
    if (mode === "secondary-guard") return props.theme.warning
    return props.theme.textDim
  }

  const noticeColor = () => {
    const k = statusKind()
    if (k === "success") return props.theme.success
    if (k === "error") return props.theme.error
    if (k === "warning") return props.theme.warning
    return props.theme.info
  }

  return (
    <box flexDirection="column" flexGrow={1}>
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <text fg={props.theme.info}>
          <b>
            Decisions Providers ({providers().length})
            {loading() ? " · syncing..." : busyAction() ? " · working..." : ""}
          </b>
        </text>
        <text fg={props.theme.warning}>
          ↑/↓(j/k) select · [p] Probe · [d] Default · [e] Enable/Off · [g] Gate
        </text>
      </box>

      <Show
        when={providers().length > 0}
        fallback={
          <text fg={props.theme.textDim}>
            {"  "}No Decisions providers registered. Run `/decisions-provider add &lt;vendor&gt; &lt;id&gt; &lt;model&gt; [baseUrl] [env:VAR]`.
          </text>
        }
      >
        <For each={providers().slice(0, 7)}>
          {(p, idx) => {
            const isSel = () => idx() === selectedIdx()
            const liveProbe = () => probeCache()[p.providerId]
            const probeOk = () => (liveProbe() ? liveProbe()!.ok : p.lastProbeOk)
            const probeLabel = () => {
              const lp = liveProbe()
              if (lp) return `[${lp.ok ? "OK" : "FAIL"} ${lp.latencyMs}ms]`
              if (p.lastProbeOk === true) return "[OK]"
              if (p.lastProbeOk === false) return "[FAIL]"
              return "[UNPROBED]"
            }
            const probeColor = () =>
              probeOk() === true ? props.theme.success : probeOk() === false ? props.theme.error : props.theme.textDim
            return (
              <box
                flexDirection="row"
                gap={1}
                backgroundColor={isSel() ? props.theme.backgroundElement : undefined}
                paddingLeft={1}
                paddingRight={1}
              >
                <text fg={isSel() ? props.theme.primary : props.theme.textDim}>{isSel() ? "▶" : "·"}</text>
                <text fg={p.isDefault ? props.theme.success : props.theme.textDim}>
                  {p.isDefault ? "[DEF]" : "     "}
                </text>
                <text fg={props.theme.text}>
                  <b>{fitText(p.providerId, 16)}</b>
                </text>
                <text fg={props.theme.accent}>[{fitText(String(p.vendor), 17).trim()}]</text>
                <text fg={props.theme.textMuted}>{fitText(p.model ?? "-", 18)}</text>
                <text fg={props.theme.textDim}>{fitText(formatCredentialLabel(p), 18)}</text>
                <text fg={p.enabled ? props.theme.success : props.theme.textDim}>{p.enabled ? "[ON ]" : "[OFF]"}</text>
                <text fg={probeColor()}>{probeLabel()}</text>
              </box>
            )
          }}
        </For>
      </Show>

      <Show when={selectedProvider()}>
        {(sel) => {
          const lp = () => probeCache()[sel().providerId]
          const probeMsg = () => {
            const live = lp()
            if (live) {
              return `${live.ok ? "OK" : "FAIL"} ${live.latencyMs}ms (HTTP ${live.statusCode})${live.message ? ` · ${redactSecretTokens(live.message)}` : ""}`
            }
            if (sel().lastProbeMessage) return redactSecretTokens(sel().lastProbeMessage!)
            return "not probed yet (press 'p')"
          }
          return (
            <box
              flexDirection="column"
              marginTop={1}
              backgroundColor={props.theme.backgroundElement}
              border={["left"]}
              borderColor={props.theme.primary}
              paddingLeft={1}
              paddingRight={1}
            >
              <text fg={props.theme.textMuted}>
                Endpoint: {(sel().baseUrl ?? "vendor default").slice(0, 56)} · Cred: {formatCredentialLabel(sel())}
              </text>
              <text fg={props.theme.textDim}>Probe: {probeMsg().slice(0, 92)}</text>
            </box>
          )
        }}
      </Show>

      {/* Proposal Confidence Gate */}
      <box
        flexDirection="row"
        justifyContent="space-between"
        marginTop={1}
        backgroundColor={props.theme.backgroundElement}
        border={["left"]}
        borderColor={gateModeColor()}
        paddingLeft={1}
        paddingRight={1}
      >
        <box flexDirection="row" gap={1}>
          <text fg={props.theme.info}>
            <b>Proposal Gate:</b>
          </text>
          <text fg={gateModeColor()}>
            <b>[{String(gateMode()).toUpperCase()}]</b>
          </text>
          <text fg={props.theme.textMuted}>
            provider={gateProviderDisplay()} · minConfidence={Number(gateMinConfidence()).toFixed(2)}
          </text>
        </box>
        <text fg={props.theme.textDim}>[g] cycle mode</text>
      </box>

      {/* Advisory Decision Points */}
      <text fg={props.theme.accent} marginTop={1}>
        <b>
          Advisory Decision Points ({points().filter((pt) => pt.enabled).length}/{points().length} enabled)
        </b>
      </text>
      <Show
        when={points().length > 0}
        fallback={<text fg={props.theme.textDim}>{"  "}No advisory decision points registered.</text>}
      >
        <For each={points().slice(0, 5)}>
          {(pt) => {
            const digestBadge = !pt.registered
              ? "[UNREGISTERED]"
              : !pt.enabled
                ? "[DIGEST —]"
                : pt.digestMatches
                  ? "[DIGEST MATCH]"
                  : "[DIGEST DRIFT]"
            const digestColor = !pt.registered
              ? props.theme.error
              : !pt.enabled
                ? props.theme.textDim
                : pt.digestMatches
                  ? props.theme.success
                  : props.theme.warning
            return (
              <box flexDirection="row" gap={1} paddingLeft={1}>
                <text fg={pt.enabled ? props.theme.success : props.theme.textDim}>
                  {pt.enabled ? "[ON ]" : "[OFF]"}
                </text>
                <text fg={props.theme.text}>{fitText(pt.pointId, 28)}</text>
                <text fg={props.theme.textMuted}>{fitText(pt.triggerHook ?? "-", 16)}</text>
                <text fg={digestColor}>
                  <b>{digestBadge}</b>
                </text>
                <text fg={props.theme.textDim}>→ {pt.effectiveProviderId ?? "none"}</text>
              </box>
            )
          }}
        </For>
      </Show>

      <Show when={statusMsg()}>
        <text fg={noticeColor()} marginTop={1}>
          {statusMsg()}
        </text>
      </Show>
    </box>
  )
}
