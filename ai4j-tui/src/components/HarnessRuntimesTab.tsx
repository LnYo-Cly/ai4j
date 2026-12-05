import { For, Show, createMemo } from "solid-js"
import type {
  HarnessAcpPresetItem,
  HarnessAgentActivityItem,
  HarnessDetectedCliItem,
  HarnessInboundA2aStatus,
  HarnessRuntimeInstanceItem,
} from "../client/harnessTypes.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { formatTuiShortVersion, getAgentCliGlyph } from "./AgentCliGlyph.js"

export interface HarnessRuntimesTabProps {
  theme: ResolvedTheme
  runtimes: HarnessRuntimeInstanceItem[]
  acpPresets: HarnessAcpPresetItem[]
  detectedInstallations: HarnessDetectedCliItem[]
  a2aServer?: HarnessInboundA2aStatus | null
  activities?: HarnessAgentActivityItem[]
  selectedIdx: number
}

function presetOrder(p: HarnessAcpPresetItem, installed: boolean): number {
  if (p.builtin || p.id === "ai4j-acp") return 0
  if (p.detectionStatus === "ready" || (installed && p.acpAvailable !== false)) return 1
  if (installed) return 2
  return 3
}

export function HarnessRuntimesTab(props: HarnessRuntimesTabProps) {
  const installByKind = createMemo(() => {
    const map = new Map<string, HarnessDetectedCliItem>()
    for (const inst of props.detectedInstallations) {
      if (inst.kindId) map.set(inst.kindId.toLowerCase(), inst)
    }
    return map
  })

  const enrichedPresets = createMemo(() =>
    props.acpPresets
      .map((p) => {
        const detected = p.clientKind ? installByKind().get(p.clientKind.toLowerCase()) : undefined
        const installed = Boolean(p.installed || detected)
        const cliOnly = installed && !p.builtin && p.detectionStatus === "cli-only"
        const version = formatTuiShortVersion(p.version || detected?.version)
        return { preset: p, installed, cliOnly, version }
      })
      .sort((a, b) => presetOrder(a.preset, a.installed) - presetOrder(b.preset, b.installed)),
  )

  const detectedCount = createMemo(() => enrichedPresets().filter((e) => e.installed).length)

  return (
    <box flexDirection="column" flexGrow={1}>
      <box flexDirection="row" gap={1} marginBottom={0}>
        <text fg={props.theme.accent}>
          <b>Inbound A2A 1.0:</b>
        </text>
        <text fg={props.a2aServer?.running ? props.theme.success : props.theme.textDim}>
          [{props.a2aServer?.running ? "RUNNING" : "STOPPED"}]
        </text>
        <Show
          when={props.a2aServer?.running}
          fallback={<text fg={props.theme.textDim}>[i] Start · /a2a server start · /a2a add &lt;name&gt; &lt;url&gt;</text>}
        >
          <text fg={props.theme.info}>
            {(props.a2aServer?.agentCardUrl || props.a2aServer?.baseUrl || "").slice(0, 64)}
          </text>
          <text fg={props.theme.textDim}>
            auth:{props.a2aServer?.authMode || "none"} req:{props.a2aServer?.requestCount ?? 0} [i] Stop
          </text>
        </Show>
      </box>
      <Show when={enrichedPresets().length > 0}>
        <text fg={props.theme.info}>
          <b>
            Local ACP Agent CLIs ({detectedCount()}/{enrichedPresets().length} detected · [d] Re-detect)
          </b>
        </text>
        <For each={enrichedPresets().slice(0, 8)}>
          {(item) => {
            const p = item.preset
            const label = p.name || p.label || p.id
            const badge = getAgentCliGlyph(
              {
                icon: p.icon,
                clientKind: p.clientKind,
                id: p.id,
                command: p.detectedCommand || p.command,
                name: label,
              },
              props.theme,
              !item.installed,
            )
            const statusLabel = item.installed
              ? item.cliOnly
                ? "[CLI   ]"
                : "[READY ]"
              : "[ABSENT]"
            const statusColor = item.installed
              ? item.cliOnly
                ? props.theme.warning
                : props.theme.success
              : props.theme.textDim
            const verText = item.version ? `v${item.version}` : p.builtin ? "builtin" : "—"
            const cmdHint = item.cliOnly
              ? `${p.detectedCommand || p.cliCommand} (bridge: ${p.command})`
              : [p.command, ...(p.args ?? [])].filter(Boolean).join(" ")

            return (
              <box flexDirection="row" gap={1} paddingLeft={1} paddingRight={1}>
                <text fg={badge.color}>
                  <b>{badge.glyph}</b>
                </text>
                <text fg={item.installed ? props.theme.text : props.theme.textDim}>
                  {label.padEnd(16).slice(0, 16)}
                </text>
                <text fg={statusColor}>{statusLabel}</text>
                <text fg={item.version ? props.theme.primary : props.theme.textDim}>
                  {verText.padEnd(11).slice(0, 11)}
                </text>
                <text fg={props.theme.textDim}>{cmdHint.slice(0, 34)}</text>
              </box>
            )
          }}
        </For>
      </Show>

      <text fg={props.theme.success} marginTop={enrichedPresets().length > 0 ? 1 : 0}>
        <b>Runtime Instances — SDK / ACP / A2A (↑/↓ select · [p] Probe · [d] Re-detect)</b>
      </text>
      <Show
        when={props.runtimes.length > 0}
        fallback={<text fg={props.theme.textDim}>  No runtime instances configured.</text>}
      >
        <For each={props.runtimes.slice(0, 8)}>
          {(rt, idx) => {
            const isSel = () => idx() === props.selectedIdx
            const badge = getAgentCliGlyph(
              {
                icon: rt.icon,
                clientKind: rt.clientKind,
                id: rt.id,
                runtimeType: rt.runtimeType,
                command: rt.command,
                providerId: rt.providerId,
                name: rt.name,
              },
              props.theme,
            )
            const ver = formatTuiShortVersion(rt.version)
            return (
              <box
                flexDirection="row"
                gap={1}
                backgroundColor={isSel() ? props.theme.backgroundElement : undefined}
                paddingLeft={1}
                paddingRight={1}
              >
                <text fg={isSel() ? props.theme.primary : props.theme.textDim}>
                  {isSel() ? "▶" : "·"}
                </text>
                <text fg={badge.color}>
                  <b>{badge.glyph}</b>
                </text>
                <text fg={props.theme.text}>{rt.name}</text>
                <text
                  fg={
                    rt.health === "ready"
                      ? props.theme.success
                      : rt.health === "partial"
                        ? props.theme.warning
                        : props.theme.error
                  }
                >
                  [{(rt.health || "unknown").toUpperCase().padEnd(7)}]
                </text>
                <text fg={props.theme.accent}>[{rt.protocol || rt.runtimeType}]</text>
                <Show when={ver}>
                  <text fg={props.theme.primary}>v{ver}</text>
                </Show>
                <Show when={(rt.skills?.length ?? 0) > 0}>
                  <text fg={props.theme.info}>{rt.skills!.length}sk</text>
                </Show>
                <text fg={props.theme.textDim}>
                  runs:{rt.totalRuns ?? 0} · {(rt.probeMessage || "").slice(0, 32)}
                </text>
              </box>
            )
          }}
        </For>
      </Show>

      <Show when={(props.activities ?? []).length > 0}>
        <text fg={props.theme.info} marginTop={1}>
          <b>Recent SubAgent / Team / Worker Runs ({(props.activities ?? []).length})</b>
        </text>
        <For each={(props.activities ?? []).slice(0, 5)}>
          {(act) => (
            <box flexDirection="row" gap={1} paddingLeft={1}>
              <text fg={act.category === "team" ? props.theme.accent : act.category === "subagent" ? props.theme.info : props.theme.primary}>
                [{act.category.toUpperCase().slice(0, 4)}]
              </text>
              <text fg={act.status === "completed" ? props.theme.success : act.status === "running" ? props.theme.warning : props.theme.error}>
                [{act.status}]
              </text>
              <text fg={props.theme.text}>{act.label.slice(0, 28)}</text>
              <text fg={props.theme.textDim}>
                {act.runtimeType ? `${act.runtimeType} · ` : ""}
                {typeof act.durationMs === "number" ? `${Math.round(act.durationMs)}ms` : ""}
              </text>
            </box>
          )}
        </For>
      </Show>
    </box>
  )
}
