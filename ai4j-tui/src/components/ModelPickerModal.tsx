import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal, untrack } from "solid-js"
import type {
  ActiveModelMeta,
  FetchModelsInput,
  FetchModelsResult,
  ModelDescriptor,
  ProviderConfigSnapshot,
  SaveProviderInput,
} from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"
import { Spinner } from "./Spinner.js"

export const STANDARD_REASONING_LEVELS = ["low", "medium", "high"] as const

export interface ResolvedReasoningOptions {
  supported: boolean
  levels: string[]
  defaultLevel: string | null
  source: "advertised" | "fallback" | "unsupported"
}

export interface ModelEntry {
  id: string
  displayName: string
  group: string
  ownedBy?: string
  provider: string
  protocol: string
  recommendedProtocol: string
  baseUrl?: string
  profileName?: string
  contextWindow?: number
  maxOutputTokens?: number
  reasoning: boolean
  reasoningLevels: string[]
  defaultReasoningLevel?: string | null
  reasoningLevelDescriptions?: Record<string, string>
  contextWindowSource?: string
  metadataAdvertised?: boolean
  inputModalities: string[]
  toolCall: boolean
  isCurrent: boolean
}

export interface ModelPickerModalProps {
  open: boolean
  theme: ResolvedTheme
  currentModel: string
  currentProtocol: string
  currentReasoningEffort?: string | null
  stickyReasoningEffort?: string | null
  activeModelMeta?: ActiveModelMeta | null
  currentConfig?: ProviderConfigSnapshot | null
  onFetchModels?: (input: FetchModelsInput) => Promise<FetchModelsResult>
  onSelectModel: (input: SaveProviderInput) => Promise<void>
  onOpenConnectProvider: () => void
  onClose: () => void
}

const PROTOCOLS = ["chat", "responses", "messages"] as const

export function formatTokensCompact(tokens?: number): string {
  if (!tokens || tokens <= 0) return ""
  if (tokens >= 1_000_000) {
    const m = tokens / 1_000_000
    return Number.isInteger(m) ? `${m}M` : `${m.toFixed(1).replace(/\.0$/, "")}M`
  }
  if (tokens >= 10_000) {
    return `${Math.round(tokens / 1_000)}K`
  }
  if (tokens >= 1_000) {
    return `${(tokens / 1_000).toFixed(1).replace(/\.0$/, "")}K`
  }
  return String(Math.round(tokens))
}

export function normalizeReasoningLevel(level?: string | null): string | null {
  if (!level) return null
  const trimmed = level.trim()
  if (!trimmed) return null
  const lower = trimmed.toLowerCase()
  if (lower === "default" || lower === "off") return null
  return trimmed
}

export function resolveReasoningOptions(entry: {
  reasoning?: boolean
  reasoningLevels?: string[]
  defaultReasoningLevel?: string | null
  metadataAdvertised?: boolean
}): ResolvedReasoningOptions {
  const advertised = (entry.reasoningLevels ?? [])
    .map((lvl) => lvl.trim())
    .filter((lvl) => {
      const lower = lvl.toLowerCase()
      return lvl.length > 0 && lower !== "default" && lower !== "off"
    })
  const normalizedDefault = normalizeReasoningLevel(entry.defaultReasoningLevel)
  if (advertised.length > 0) {
    const def =
      normalizedDefault && advertised.includes(normalizedDefault)
        ? normalizedDefault
        : advertised.includes("medium")
          ? "medium"
          : advertised.includes("high")
            ? "high"
            : advertised[0]
    return {
      supported: true,
      levels: advertised,
      defaultLevel: def,
      source: "advertised",
    }
  }
  if (entry.metadataAdvertised && entry.reasoning === false) {
    return {
      supported: false,
      levels: [],
      defaultLevel: null,
      source: "unsupported",
    }
  }
  const fallback = [...STANDARD_REASONING_LEVELS]
  const def =
    normalizedDefault &&
    fallback.includes(normalizedDefault as (typeof STANDARD_REASONING_LEVELS)[number])
      ? normalizedDefault
      : "medium"
  return {
    supported: true,
    levels: fallback,
    defaultLevel: def,
    source: "fallback",
  }
}

export function formatCapabilityBadges(
  entry: Pick<ModelEntry, "contextWindow" | "maxOutputTokens" | "reasoning" | "reasoningLevels" | "inputModalities">,
): string {
  const parts: string[] = []
  const ctx = formatTokensCompact(entry.contextWindow)
  if (ctx) parts.push(ctx)
  const out = formatTokensCompact(entry.maxOutputTokens)
  if (out) parts.push(`${out} out`)
  if (entry.reasoning || entry.reasoningLevels.length > 0) {
    parts.push("[reasoning]")
  }
  if (entry.inputModalities.includes("image")) {
    parts.push("img")
  }
  if (entry.inputModalities.includes("pdf")) {
    parts.push("pdf")
  }
  return parts.join(" · ")
}

export function ModelPickerModal(props: ModelPickerModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(86, Math.max(48, dims().width - 6))

  const [query, setQuery] = createSignal("")
  const [activeGroup, setActiveGroup] = createSignal("All")
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [loading, setLoading] = createSignal(false)
  const [switching, setSwitching] = createSignal(false)
  const [fetchedItems, setFetchedItems] = createSignal<Array<ModelDescriptor & { _advertised?: boolean }>>([])
  const [fetchSourceUrl, setFetchSourceUrl] = createSignal<string | null>(null)
  const [errorMsg, setErrorMsg] = createSignal<string | null>(null)

  const [selectedProtocol, setSelectedProtocol] = createSignal<string>("chat")
  const [selectedEffort, setSelectedEffort] = createSignal<string | null>(null)
  const [stickyEffort, setStickyEffort] = createSignal<string | null>(null)

  const loadModels = async () => {
    const cfg = props.currentConfig
    if (!props.onFetchModels || !cfg?.baseUrl) {
      setFetchedItems([])
      setFetchSourceUrl(null)
      return
    }
    setLoading(true)
    setErrorMsg(null)
    try {
      const res = await props.onFetchModels({
        provider: cfg.provider,
        baseUrl: cfg.baseUrl,
      })
      if (Array.isArray(res.items) && res.items.length > 0) {
        setFetchedItems(res.items.map((item) => ({ ...item, _advertised: true })))
      } else {
        setFetchedItems(
          (res.models ?? []).map((id) => ({
            id,
            displayName: id,
            group: "Models",
            reasoning: false,
            reasoningLevels: [],
            inputModalities: ["text"],
            toolCall: true,
            recommendedProtocol: "chat",
            _advertised: false,
          })),
        )
      }
      setFetchSourceUrl(res.url)
    } catch (err) {
      setFetchedItems([])
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setLoading(false)
    }
  }

  createEffect(() => {
    if (props.open) {
      setQuery("")
      setActiveGroup("All")
      setSelectedIdx(0)
      setSwitching(false)
      setErrorMsg(null)
      setSelectedProtocol(props.currentProtocol || props.currentConfig?.protocol || "chat")
      const rawCurrent =
        props.currentReasoningEffort?.trim().toLowerCase() === "off"
          ? "off"
          : normalizeReasoningLevel(props.currentReasoningEffort)
      const rawSticky =
        props.stickyReasoningEffort?.trim().toLowerCase() === "off"
          ? "off"
          : normalizeReasoningLevel(props.stickyReasoningEffort)
      const initialSticky = rawCurrent ?? rawSticky
      setStickyEffort(initialSticky)
      setSelectedEffort(initialSticky === "off" ? null : initialSticky)
      void loadModels()
    }
  })

  const allEntries = createMemo<ModelEntry[]>(() => {
    const cfg = props.currentConfig
    const provider = cfg?.provider || "openai"
    const protocol = cfg?.protocol || "chat"
    const baseUrl = cfg?.baseUrl || undefined
    const activeProfile = cfg?.activeProfile || undefined
    const current = props.currentModel

    const activeMeta = props.activeModelMeta
    const activeMetaMatchesCurrent =
      Boolean(activeMeta) && (!activeMeta?.id || activeMeta.id === current)

    const byId = new Map<string, ModelEntry>()

    // First populate from rich live /v1/models descriptors
    for (const item of fetchedItems()) {
      const isCurrent = item.id === current
      const meta = isCurrent && activeMetaMatchesCurrent ? activeMeta : null
      const itemLevels = item.reasoningLevels ?? []
      const mergedLevels = itemLevels.length > 0 ? itemLevels : (meta?.reasoningLevels ?? [])
      const itemAdvertised = item._advertised !== false
      const metaReasoningAdvertised =
        Boolean(meta) && (meta?.reasoning !== undefined || Array.isArray(meta?.reasoningLevels))
      const mergedReasoning =
        itemAdvertised
          ? Boolean(item.reasoning) || mergedLevels.length > 0
          : Boolean(meta?.reasoning) || mergedLevels.length > 0
      byId.set(item.id, {
        id: item.id,
        displayName: item.displayName || meta?.displayName || item.id,
        group: item.group || meta?.group || "Other",
        ownedBy: item.ownedBy || meta?.ownedBy,
        provider,
        protocol,
        recommendedProtocol: item.recommendedProtocol || meta?.recommendedProtocol || "chat",
        baseUrl,
        profileName: activeProfile,
        contextWindow: item.contextWindow || meta?.contextWindow,
        maxOutputTokens: item.maxOutputTokens || meta?.maxOutputTokens,
        reasoning: mergedReasoning,
        reasoningLevels: mergedLevels,
        defaultReasoningLevel: item.defaultReasoningLevel ?? meta?.defaultReasoningLevel ?? null,
        reasoningLevelDescriptions: item.reasoningLevelDescriptions ?? meta?.reasoningLevelDescriptions,
        contextWindowSource: item.contextWindowSource ?? meta?.contextWindowSource,
        metadataAdvertised: itemAdvertised || metaReasoningAdvertised,
        inputModalities: item.inputModalities ?? meta?.inputModalities ?? ["text"],
        toolCall: Boolean(item.toolCall ?? meta?.toolCall ?? true),
        isCurrent,
      })
    }

    // Merge saved profiles if their model wasn't in live fetch
    if (cfg?.profiles) {
      for (const p of cfg.profiles) {
        if (!p.model || byId.has(p.model)) continue
        const isCurrent = p.model === current
        const meta = isCurrent && activeMetaMatchesCurrent ? activeMeta : null
        const metaLevels = meta?.reasoningLevels ?? []
        const metaReasoningAdvertised =
          Boolean(meta) && (meta?.reasoning !== undefined || Array.isArray(meta?.reasoningLevels))
        byId.set(p.model, {
          id: p.model,
          displayName: meta?.displayName || p.model,
          group: meta?.group || "Profiles",
          ownedBy: meta?.ownedBy || p.name,
          provider: p.provider || provider,
          protocol: p.protocol || protocol,
          recommendedProtocol: meta?.recommendedProtocol || p.protocol || "chat",
          baseUrl: p.baseUrl || baseUrl,
          profileName: p.name,
          contextWindow: meta?.contextWindow,
          maxOutputTokens: meta?.maxOutputTokens,
          reasoning: Boolean(meta?.reasoning) || metaLevels.length > 0,
          reasoningLevels: metaLevels,
          defaultReasoningLevel: meta?.defaultReasoningLevel ?? null,
          reasoningLevelDescriptions: meta?.reasoningLevelDescriptions,
          contextWindowSource: meta?.contextWindowSource,
          metadataAdvertised: metaReasoningAdvertised,
          inputModalities: meta?.inputModalities ?? ["text"],
          toolCall: Boolean(meta?.toolCall ?? true),
          isCurrent,
        })
      }
    }

    // Ensure current model is always present (enriched with synced activeModelMeta)
    if (current && current !== "not configured" && !byId.has(current)) {
      const meta = activeMetaMatchesCurrent ? activeMeta : null
      const metaLevels = meta?.reasoningLevels ?? []
      const metaReasoningAdvertised =
        Boolean(meta) && (meta?.reasoning !== undefined || Array.isArray(meta?.reasoningLevels))
      byId.set(current, {
        id: current,
        displayName: meta?.displayName || current,
        group: meta?.group || "Active",
        ownedBy: meta?.ownedBy || activeProfile || provider,
        provider,
        protocol,
        recommendedProtocol: meta?.recommendedProtocol || protocol,
        baseUrl,
        profileName: activeProfile,
        contextWindow: meta?.contextWindow,
        maxOutputTokens: meta?.maxOutputTokens,
        reasoning: Boolean(meta?.reasoning) || metaLevels.length > 0,
        reasoningLevels: metaLevels,
        defaultReasoningLevel: meta?.defaultReasoningLevel ?? null,
        reasoningLevelDescriptions: meta?.reasoningLevelDescriptions,
        contextWindowSource: meta?.contextWindowSource,
        metadataAdvertised: metaReasoningAdvertised,
        inputModalities: meta?.inputModalities ?? ["text"],
        toolCall: Boolean(meta?.toolCall ?? true),
        isCurrent: true,
      })
    }

    // Sort: active first, then auto/* routing groups, then alphabetical by group & id
    const list = Array.from(byId.values())
    list.sort((a, b) => {
      if (a.isCurrent !== b.isCurrent) return a.isCurrent ? -1 : 1
      const aAuto = a.id.startsWith("auto/") ? 0 : 1
      const bAuto = b.id.startsWith("auto/") ? 0 : 1
      if (aAuto !== bAuto) return aAuto - bAuto
      if (a.group !== b.group) return a.group.localeCompare(b.group)
      return a.id.localeCompare(b.id)
    })
    return list
  })

  const availableGroups = createMemo<string[]>(() => {
    const counts = new Map<string, number>()
    for (const item of allEntries()) {
      counts.set(item.group, (counts.get(item.group) ?? 0) + 1)
    }
    const order = ["Claude", "GPT", "Gemini", "DeepSeek", "Qwen", "GLM", "Routing"]
    const groups = Array.from(counts.keys()).sort((a, b) => {
      const ia = order.indexOf(a)
      const ib = order.indexOf(b)
      if (ia !== -1 && ib !== -1) return ia - ib
      if (ia !== -1) return -1
      if (ib !== -1) return 1
      return a.localeCompare(b)
    })
    return ["All", ...groups]
  })

  const filteredEntries = createMemo(() => {
    const grp = activeGroup()
    const q = query().trim().toLowerCase()
    return allEntries().filter((item) => {
      if (grp !== "All" && item.group !== grp) return false
      if (!q) return true
      return (
        item.id.toLowerCase().includes(q) ||
        item.displayName.toLowerCase().includes(q) ||
        item.group.toLowerCase().includes(q) ||
        (item.ownedBy ?? "").toLowerCase().includes(q)
      )
    })
  })

  const highlightedEntry = createMemo<ModelEntry | null>(() => {
    const list = filteredEntries()
    return list[selectedIdx()] ?? list[0] ?? null
  })

  createEffect(() => {
    const len = filteredEntries().length
    if (len === 0) {
      setSelectedIdx(0)
    } else if (selectedIdx() >= len) {
      setSelectedIdx(len - 1)
    }
  })

  // Sync thinking effort preview when moving across models, preserving sticky selection
  createEffect(() => {
    const entry = highlightedEntry()
    if (!entry) return
    const opts = resolveReasoningOptions(entry)
    if (!opts.supported || opts.levels.length === 0) {
      setSelectedEffort(null)
      return
    }
    const sticky = untrack(stickyEffort)
    if (sticky === "off") {
      setSelectedEffort(null)
      return
    }
    if (sticky && opts.levels.includes(sticky)) {
      setSelectedEffort(sticky)
      return
    }
    const normalizedCurrent = normalizeReasoningLevel(props.currentReasoningEffort)
    if (entry.isCurrent && normalizedCurrent && opts.levels.includes(normalizedCurrent)) {
      setSelectedEffort(normalizedCurrent)
      return
    }
    setSelectedEffort(opts.defaultLevel)
  })

  const visibleWindow = createMemo(() => {
    const items = filteredEntries()
    const maxVisible = Math.min(10, Math.max(4, dims().height - 18))
    if (items.length <= maxVisible) {
      return { items, offset: 0 }
    }
    const idx = selectedIdx()
    const start = Math.max(0, Math.min(idx - Math.floor(maxVisible / 2), items.length - maxVisible))
    return { items: items.slice(start, start + maxVisible), offset: start }
  })

  const applySelection = async () => {
    if (switching()) return
    const chosen = highlightedEntry()
    if (!chosen) return
    const opts = resolveReasoningOptions(chosen)
    setSwitching(true)
    setErrorMsg(null)
    try {
      await props.onSelectModel({
        provider: chosen.provider,
        protocol: selectedProtocol(),
        model: chosen.id,
        baseUrl: chosen.baseUrl,
        profileName: chosen.profileName,
        reasoningEffort: opts.supported ? (selectedEffort() ?? "off") : "off",
        contextWindow: chosen.contextWindow,
        maxOutputTokens: chosen.maxOutputTokens,
      })
      setSwitching(false)
      props.onClose()
    } catch (err) {
      setSwitching(false)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape") {
      props.onClose()
      return
    }
    if (key.ctrl && key.name === "k") {
      props.onClose()
      props.onOpenConnectProvider()
      return
    }
    if (key.ctrl && key.name === "r") {
      void loadModels()
      return
    }
    if (key.name === "tab") {
      const groups = availableGroups()
      if (groups.length > 1) {
        const idx = groups.indexOf(activeGroup())
        const next = key.shift
          ? (idx - 1 + groups.length) % groups.length
          : (idx + 1) % groups.length
        setActiveGroup(groups[next])
        setSelectedIdx(0)
      }
      return
    }
    if (key.ctrl && key.name === "g") {
      const idx = PROTOCOLS.indexOf(selectedProtocol() as (typeof PROTOCOLS)[number])
      setSelectedProtocol(PROTOCOLS[(idx + 1) % PROTOCOLS.length])
      return
    }
    if (key.name === "left" || key.name === "right") {
      const entry = highlightedEntry()
      if (entry) {
        const opts = resolveReasoningOptions(entry)
        if (opts.supported && opts.levels.length > 0) {
          const levels = ["off", ...opts.levels]
          const curr = selectedEffort() ?? "off"
          const idx = Math.max(0, levels.indexOf(curr))
          const nextIdx =
            key.name === "right"
              ? (idx + 1) % levels.length
              : (idx - 1 + levels.length) % levels.length
          const nextVal = levels[nextIdx]
          setSelectedEffort(nextVal === "off" ? null : nextVal)
          setStickyEffort(nextVal)
        }
      }
      return
    }
    const len = filteredEntries().length
    if (len === 0) return
    if (key.name === "down") {
      setSelectedIdx((i) => (i + 1) % len)
      return
    }
    if (key.name === "up") {
      setSelectedIdx((i) => (i - 1 + len) % len)
      return
    }
  })

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={0}
        left={0}
        width="100%"
        height="100%"
        justifyContent="center"
        alignItems="center"
        zIndex={70}
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          backgroundColor={props.theme.backgroundOverlay}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.border}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <box flexDirection="row" gap={1}>
              <text fg={props.theme.primary}>
                <b>Select Model</b>
              </text>
              <Show
                when={loading()}
                fallback={
                  <text fg={props.theme.textDim}>
                    ({filteredEntries().length} / {allEntries().length})
                  </text>
                }
              >
                <Spinner fg={props.theme.primary} />
                <text fg={props.theme.textDim}>discovering capabilities...</text>
              </Show>
            </box>
            <box flexDirection="row" gap={2}>
              <text fg={props.theme.accent}>protocol:{selectedProtocol()}</text>
              <text fg={props.theme.textDim}>esc close</text>
            </box>
          </box>

          {/* Category filter chips (Tab to cycle) */}
          <box flexDirection="row" gap={1} width="100%">
            <For each={availableGroups().slice(0, 8)}>
              {(grp) => {
                const isActive = () => activeGroup() === grp
                return (
                  <text
                    fg={isActive() ? props.theme.background : props.theme.textMuted}
                    bg={isActive() ? props.theme.primary : props.theme.backgroundElement}
                  >
                    {` ${grp} `}
                  </text>
                )
              }}
            </For>
          </box>

          {/* OpenCode-style live fuzzy search input */}
          <box
            flexDirection="row"
            width="100%"
            backgroundColor={props.theme.backgroundElement}
            border={["left"]}
            borderColor={props.theme.primary}
            paddingLeft={1}
            paddingRight={1}
          >
            <input
              focused={props.open}
              value={query()}
              placeholder="Search models... (Tab switches category · ←/→ thinking · Ctrl+G protocol)"
              placeholderColor={props.theme.textDim}
              backgroundColor={props.theme.backgroundElement}
              focusedBackgroundColor={props.theme.backgroundElement}
              textColor={props.theme.text}
              focusedTextColor={props.theme.text}
              width="100%"
              onInput={(v: string) => {
                setQuery(v)
                setSelectedIdx(0)
              }}
              onSubmit={() => void applySelection()}
            />
          </box>

          {/* Filtered categorized model list */}
          <box flexDirection="column" width="100%" gap={0}>
            <Show
              when={filteredEntries().length > 0}
              fallback={
                <text fg={props.theme.textDim}>
                  {loading()
                    ? `  Loading models from ${props.currentConfig?.baseUrl ?? "provider"}...`
                    : "  No matching models. Press Tab to switch category or Ctrl+K for providers."}
                </text>
              }
            >
              <For each={visibleWindow().items}>
                {(item, localIdx) => {
                  const isSelected = () => visibleWindow().offset + localIdx() === selectedIdx()
                  const badges = () => formatCapabilityBadges(item)
                  return (
                    <box
                      flexDirection="row"
                      justifyContent="space-between"
                      width="100%"
                      backgroundColor={
                        isSelected() ? props.theme.backgroundElement : props.theme.backgroundOverlay
                      }
                      paddingLeft={1}
                      paddingRight={1}
                    >
                      <box flexDirection="row" gap={1}>
                        <text
                          fg={
                            isSelected()
                              ? props.theme.primary
                              : item.isCurrent
                                ? props.theme.success
                                : props.theme.textDim
                          }
                        >
                          {isSelected() ? "▶" : item.isCurrent ? "●" : " "}
                        </text>
                        <text fg={isSelected() ? props.theme.primary : props.theme.text}>
                          <b>{item.id}</b>
                        </text>
                        <text fg={props.theme.textDim}>[{item.group}]</text>
                      </box>
                      <text fg={isSelected() ? props.theme.textMuted : props.theme.textDim}>
                        {badges() || item.ownedBy || item.provider}
                      </text>
                    </box>
                  )
                }}
              </For>
            </Show>
          </box>

          {/* DeepSeek Harness-style Model Capabilities Inspector for highlighted model */}
          <Show when={highlightedEntry()}>
            {(entry) => (
              <box
                flexDirection="column"
                width="100%"
                backgroundColor={props.theme.backgroundPanel}
                border={["left"]}
                borderColor={props.theme.accent}
                paddingLeft={2}
                paddingRight={2}
                paddingTop={0}
                paddingBottom={0}
                gap={0}
              >
                <box flexDirection="row" justifyContent="space-between" width="100%">
                  <text fg={props.theme.text}>
                    <b>{entry().displayName}</b>
                  </text>
                  <text fg={props.theme.textDim}>
                    {entry().ownedBy ? `route:${entry().ownedBy}` : entry().provider} · rec:{entry().recommendedProtocol}
                  </text>
                </box>

                <box flexDirection="row" gap={2} width="100%">
                  <text fg={props.theme.textMuted}>
                    上下文 {formatTokensCompact(entry().contextWindow) || "128K"}
                    {entry().contextWindowSource ? ` (${entry().contextWindowSource})` : ""}
                  </text>
                  <text fg={props.theme.textMuted}>
                    最大输出 {formatTokensCompact(entry().maxOutputTokens) || "auto"}
                  </text>
                  <text fg={props.theme.textMuted}>
                    输入 {entry().inputModalities.join("/")}
                  </text>
                  <text fg={entry().toolCall ? props.theme.success : props.theme.textDim}>
                    工具 {entry().toolCall ? "✓" : "—"}
                  </text>
                </box>

                {(() => {
                  const reasoningOpts = () => resolveReasoningOptions(entry())
                  const effortDesc = () => {
                    const eff = selectedEffort()
                    return eff ? entry().reasoningLevelDescriptions?.[eff] : undefined
                  }
                  return (
                    <box flexDirection="column" gap={0} width="100%">
                      <box flexDirection="row" gap={1} width="100%">
                        <text fg={props.theme.textDim}>思考等级 (←/→):</text>
                        <Show
                          when={reasoningOpts().supported && reasoningOpts().levels.length > 0}
                          fallback={
                            <text fg={props.theme.textDim}>
                              not supported (no reasoning levels)
                            </text>
                          }
                        >
                          <For each={["off", ...reasoningOpts().levels]}>
                            {(lvl) => {
                              const isLvlActive = () => (selectedEffort() ?? "off") === lvl
                              return (
                                <text
                                  fg={isLvlActive() ? props.theme.background : props.theme.textMuted}
                                  bg={isLvlActive() ? props.theme.accent : props.theme.backgroundPanel}
                                >
                                  {` ${lvl} `}
                                </text>
                              )
                            }}
                          </For>
                          <Show when={reasoningOpts().source === "fallback"}>
                            <text fg={props.theme.textDim}>(standard levels)</text>
                          </Show>
                        </Show>
                      </box>
                      <Show when={effortDesc()}>
                        {(desc) => <text fg={props.theme.textDim}>  {desc()}</text>}
                      </Show>
                    </box>
                  )
                })()}
              </box>
            )}
          </Show>

          <Show when={errorMsg()}>
            {(err) => <text fg={props.theme.warning}>! {err()}</text>}
          </Show>

          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={switching() ? props.theme.primary : props.theme.textDim}>
              {switching()
                ? "Switching model..."
                : "↑/↓ model · tab group · ←/→ think · ctrl+g protocol · enter apply · ctrl+k providers"}
            </text>
            <Show when={fetchSourceUrl()}>
              <text fg={props.theme.success}>live</text>
            </Show>
          </box>
        </box>
      </box>
    </Show>
  )
}
