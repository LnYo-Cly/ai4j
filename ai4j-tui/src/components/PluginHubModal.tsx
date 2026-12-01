import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createMemo, createSignal, untrack } from "solid-js"
import type {
  MarketplaceCatalogItem,
  McpGatewayServerItem,
  McpGatewaySnapshot,
  PluginViewItem,
  PluginsPayload,
} from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"

type HubTab = "installed" | "marketplace" | "mcp" | "github"

const TAB_ORDER: HubTab[] = ["installed", "marketplace", "mcp", "github"]

export interface PluginHubModalProps {
  open: boolean
  theme: ResolvedTheme
  plugins: PluginViewItem[]
  marketplace: MarketplaceCatalogItem[]
  mcpGateway?: McpGatewaySnapshot | null
  pluginsDir?: string
  onRefresh?: () => Promise<PluginsPayload>
  onInstall?: (source: string) => Promise<PluginsPayload>
  onToggle?: (id: string, enabled: boolean) => Promise<PluginsPayload>
  onReload?: (id?: string) => Promise<PluginsPayload>
  onUpdate?: (id: string) => Promise<PluginsPayload>
  onRemove?: (id: string) => Promise<PluginsPayload>
  onRefreshMcp?: () => Promise<McpGatewaySnapshot | null>
  onToggleMcp?: (server: string, enabled: boolean) => Promise<McpGatewaySnapshot | null>
  onEnterCreatorMode: () => void
  onClose: () => void
}

const DEMO_MARKETPLACE: MarketplaceCatalogItem[] = [
  {
    id: "git-quick-status",
    name: "Git Quick Status",
    version: "1.0.0",
    author: "official",
    description: "Cordis Java plugin: adds git_quick_status tool & /git-status command",
    capabilities: ["TOOL", "COMMAND"],
    source: "git-quick-status",
    installed: false,
  },
  {
    id: "workspace-metrics-widget",
    name: "Workspace Metrics Widget",
    version: "1.0.0",
    author: "official",
    description: "OpenTUI dynamic TSX widget rendered inside Sidebar EXTENSION SLOT",
    capabilities: ["UI_SLOT"],
    source: "workspace-metrics-widget",
    installed: false,
  },
  {
    id: "java-architect-skill",
    name: "Java Architect Skill",
    version: "1.0.0",
    author: "official",
    description: "Java 8/17/21 architecture, SpotBugs & concurrency review skill + /arch-review",
    capabilities: ["SKILL", "COMMAND"],
    source: "java-architect-skill",
    installed: false,
  },
]

function matchesQuery(fields: Array<string | undefined | null>, rawQuery: string): boolean {
  const q = rawQuery.trim().toLowerCase()
  if (!q) return true
  const haystack = fields
    .filter((f): f is string => typeof f === "string" && f.length > 0)
    .join(" ")
    .toLowerCase()
  return haystack.includes(q)
}

export function PluginHubModal(props: PluginHubModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(86, Math.max(52, dims().width - 6))
  const modalMaxHeight = () => Math.min(28, Math.max(14, dims().height - 4))
  const detailMaxLen = () => Math.max(24, modalWidth() - 14)

  const [activeTab, setActiveTab] = createSignal<HubTab>("installed")
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const [filterQuery, setFilterQuery] = createSignal("")
  const [filterFocused, setFilterFocused] = createSignal(false)
  const [githubInput, setGithubInput] = createSignal("")
  const [busyMessage, setBusyMessage] = createSignal<string | null>(null)
  const [statusMessage, setStatusMessage] = createSignal<string | null>(null)
  const [errorMessage, setErrorMessage] = createSignal<string | null>(null)

  const marketplaceItems = createMemo(() =>
    props.marketplace.length > 0 ? props.marketplace : DEMO_MARKETPLACE,
  )

  const mcpServers = createMemo<McpGatewayServerItem[]>(() => props.mcpGateway?.servers ?? [])

  const filteredPlugins = createMemo(() =>
    props.plugins.filter((p) =>
      matchesQuery(
        [p.id, p.name, p.description, p.source, p.author, ...(p.capabilities ?? []), ...(p.tools ?? [])],
        filterQuery(),
      ),
    ),
  )

  const filteredMarketplace = createMemo(() =>
    marketplaceItems().filter((item) =>
      matchesQuery(
        [item.id, item.name, item.description, item.author, item.source, ...(item.capabilities ?? [])],
        filterQuery(),
      ),
    ),
  )

  const filteredMcpServers = createMemo(() =>
    mcpServers().filter((srv) =>
      matchesQuery(
        [srv.name, srv.transport, srv.state, srv.url, srv.command, ...(srv.tools ?? [])],
        filterQuery(),
      ),
    ),
  )

  createEffect(() => {
    if (!props.open) return
    untrack(() => {
      setErrorMessage(null)
      setStatusMessage(null)
      setFilterQuery("")
      setFilterFocused(false)
      setSelectedIdx(0)
      if (props.plugins.length === 0) {
        setActiveTab("marketplace")
      } else {
        setActiveTab("installed")
      }
      if (props.onRefresh) {
        void props.onRefresh().catch(() => {})
      }
      if (props.onRefreshMcp) {
        void props.onRefreshMcp().catch(() => {})
      }
    })
  })

  const activeListLen = () =>
    activeTab() === "installed"
      ? filteredPlugins().length
      : activeTab() === "marketplace"
        ? filteredMarketplace().length
        : activeTab() === "mcp"
          ? filteredMcpServers().length
          : 0

  createEffect(() => {
    const len = activeListLen()
    if (len === 0) {
      setSelectedIdx(0)
    } else if (selectedIdx() >= len) {
      setSelectedIdx(len - 1)
    }
  })

  const switchTab = (next: HubTab) => {
    setActiveTab(next)
    setSelectedIdx(0)
    setErrorMessage(null)
    if (next === "github") {
      setFilterFocused(false)
    }
  }

  const runAction = async (label: string, fn: () => Promise<unknown>, successText: string) => {
    setBusyMessage(label)
    setErrorMessage(null)
    setStatusMessage(null)
    try {
      await fn()
      setStatusMessage(successText)
    } catch (err) {
      setErrorMessage(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyMessage(null)
    }
  }

  const submitGithubInstall = () => {
    const src = githubInput().trim()
    if (!src) {
      setErrorMessage("Enter a GitHub URL (https://github.com/owner/repo), owner/repo, or local directory")
      return
    }
    if (!props.onInstall) {
      setStatusMessage(`Demo install preview: ${src}`)
      return
    }
    void runAction(`Installing ${src}...`, () => props.onInstall!(src), `Installed ${src}`).then(() => {
      setGithubInput("")
      setActiveTab("installed")
      setSelectedIdx(0)
    })
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return

    if (key.name === "escape") {
      key.preventDefault()
      if (filterFocused()) {
        if (filterQuery().length > 0) {
          setFilterQuery("")
          setSelectedIdx(0)
        }
        setFilterFocused(false)
        return
      }
      if (filterQuery().length > 0) {
        setFilterQuery("")
        setSelectedIdx(0)
        return
      }
      props.onClose()
      return
    }

    if (key.ctrl && key.name === "g") {
      key.preventDefault()
      props.onClose()
      props.onEnterCreatorMode()
      return
    }

    if (key.name === "tab" || key.name === "backtab") {
      key.preventDefault()
      const idx = TAB_ORDER.indexOf(activeTab())
      const delta = key.shift || key.name === "backtab" ? TAB_ORDER.length - 1 : 1
      switchTab(TAB_ORDER[(idx + delta) % TAB_ORDER.length])
      return
    }

    // While filter bar is focused, allow arrow navigation + Enter to confirm, but let all typing hit <input>
    if (filterFocused()) {
      if (key.name === "return") {
        key.preventDefault()
        setFilterFocused(false)
        return
      }
      const len = activeListLen()
      if (key.name === "up" && len > 0) {
        key.preventDefault()
        setSelectedIdx((i) => (i - 1 + len) % len)
        return
      }
      if (key.name === "down" && len > 0) {
        key.preventDefault()
        setSelectedIdx((i) => (i + 1) % len)
        return
      }
      return
    }

    if (activeTab() === "github") {
      if (key.name === "return") {
        key.preventDefault()
        submitGithubInstall()
      }
      return
    }

    // Quick-filter activation on Installed / Marketplace / MCP tabs
    if (key.name === "/" || key.name === "slash") {
      key.preventDefault()
      setFilterFocused(true)
      return
    }

    // Direct 1-4 tab switching
    if (key.name === "1") {
      key.preventDefault()
      switchTab("installed")
      return
    }
    if (key.name === "2") {
      key.preventDefault()
      switchTab("marketplace")
      return
    }
    if (key.name === "3") {
      key.preventDefault()
      switchTab("mcp")
      return
    }
    if (key.name === "4") {
      key.preventDefault()
      switchTab("github")
      return
    }

    if (key.name === "left") {
      key.preventDefault()
      const idx = TAB_ORDER.indexOf(activeTab())
      switchTab(TAB_ORDER[(idx - 1 + TAB_ORDER.length) % TAB_ORDER.length])
      return
    }
    if (key.name === "right") {
      key.preventDefault()
      const idx = TAB_ORDER.indexOf(activeTab())
      switchTab(TAB_ORDER[(idx + 1) % TAB_ORDER.length])
      return
    }

    const len = activeListLen()
    if ((key.name === "up" || key.name === "k") && len > 0) {
      key.preventDefault()
      setSelectedIdx((i) => (i - 1 + len) % len)
      return
    }
    if ((key.name === "down" || key.name === "j") && len > 0) {
      key.preventDefault()
      setSelectedIdx((i) => (i + 1) % len)
      return
    }

    if (activeTab() === "installed" && len > 0) {
      const item = filteredPlugins()[selectedIdx()]
      if (!item) return
      if (key.name === "space" || key.name === "return") {
        key.preventDefault()
        if (props.onToggle) {
          const nextEnabled = !item.enabled
          void runAction(
            `${nextEnabled ? "Enabling" : "Disabling"} ${item.id}...`,
            () => props.onToggle!(item.id, nextEnabled),
            `${nextEnabled ? "Enabled" : "Disabled"} ${item.id}`,
          )
        }
        return
      }
      if (key.name === "r" && props.onReload) {
        key.preventDefault()
        void runAction(`Reloading ${item.id}...`, () => props.onReload!(item.id), `Reloaded ${item.id}`)
        return
      }
      if (key.name === "u" && props.onUpdate) {
        key.preventDefault()
        void runAction(`Updating ${item.id}...`, () => props.onUpdate!(item.id), `Updated ${item.id}`)
        return
      }
      if ((key.name === "d" || key.name === "delete") && props.onRemove) {
        key.preventDefault()
        void runAction(`Removing ${item.id}...`, () => props.onRemove!(item.id), `Removed ${item.id}`).then(() => {
          setSelectedIdx((i) => Math.max(0, Math.min(i, filteredPlugins().length - 1)))
        })
      }
      return
    }

    if (activeTab() === "marketplace" && len > 0 && key.name === "return") {
      key.preventDefault()
      const entry = filteredMarketplace()[selectedIdx()]
      if (!entry) return
      if (!props.onInstall) {
        setStatusMessage(`Demo install: ${entry.id}`)
        return
      }
      void runAction(
        `Installing ${entry.name}...`,
        () => props.onInstall!(entry.source),
        `Installed & activated ${entry.name}`,
      )
      return
    }

    if (activeTab() === "mcp") {
      if (key.name === "r" && props.onRefreshMcp) {
        key.preventDefault()
        void runAction("Refreshing MCP gateway...", () => props.onRefreshMcp!(), "MCP gateway refreshed")
        return
      }
      if (len > 0 && (key.name === "space" || key.name === "return")) {
        key.preventDefault()
        const server = filteredMcpServers()[selectedIdx()]
        if (!server) return
        const nextEnabled = !server.enabled
        if (!props.onToggleMcp) {
          setStatusMessage(`Demo MCP toggle: ${server.name} -> ${nextEnabled ? "enabled" : "disabled"}`)
          return
        }
        void runAction(
          `${nextEnabled ? "Enabling" : "Disabling"} MCP ${server.name}...`,
          () => props.onToggleMcp!(server.name, nextEnabled),
          `${nextEnabled ? "Enabled" : "Disabled"} MCP ${server.name}`,
        )
      }
    }
  })

  const tabColor = (tab: HubTab) =>
    activeTab() === tab ? props.theme.primary : props.theme.textMuted

  const mcpDot = (srv: McpGatewayServerItem) => {
    if (srv.circuitOpen || srv.state === "paused") return { glyph: "⚠", color: props.theme.warning }
    if (srv.state === "error" || srv.state === "missing") return { glyph: "✗", color: props.theme.error }
    if (srv.connected) return { glyph: "●", color: props.theme.success }
    return { glyph: "○", color: props.theme.textDim }
  }

  const mcpStatusLabel = (srv: McpGatewayServerItem) => {
    if (srv.circuitOpen) {
      return srv.retryAfterMs && srv.retryAfterMs > 0
        ? `CIRCUIT OPEN (${Math.ceil(srv.retryAfterMs / 1000)}s)`
        : "CIRCUIT OPEN"
    }
    if (!srv.enabled) return "disabled"
    return srv.state || (srv.connected ? "connected" : "idle")
  }

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={0}
        left={0}
        width="100%"
        height="100%"
        zIndex={55}
        justifyContent="center"
        alignItems="center"
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          maxHeight={modalMaxHeight()}
          backgroundColor={props.theme.backgroundElement}
          border={["top", "bottom", "left", "right"]}
          borderStyle="rounded"
          borderColor={props.theme.primary}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={props.theme.primary}>
              <b>Plugin Hub · Extensions & MCP</b>
            </text>
            <text fg={props.theme.textDim}>1-4/tab switch · / filter · esc close</text>
          </box>

          {/* 4-Tab Switcher */}
          <box flexDirection="row" gap={2} width="100%">
            <text fg={tabColor("installed")}>
              <b>
                {activeTab() === "installed" ? "▸" : " "}[1] Installed ({filteredPlugins().length})
              </b>
            </text>
            <text fg={tabColor("marketplace")}>
              <b>
                {activeTab() === "marketplace" ? "▸" : " "}[2] Marketplace ({filteredMarketplace().length})
              </b>
            </text>
            <text fg={tabColor("mcp")}>
              <b>
                {activeTab() === "mcp" ? "▸" : " "}[3] MCP ({filteredMcpServers().length})
              </b>
            </text>
            <text fg={tabColor("github")}>
              <b>
                {activeTab() === "github" ? "▸" : " "}[4] GitHub
              </b>
            </text>
          </box>

          {/* Compact Quick-Filter Bar (active on Installed / Marketplace / MCP) */}
          <Show when={activeTab() !== "github" && (filterFocused() || filterQuery().length > 0)}>
            <box
              flexDirection="row"
              justifyContent="space-between"
              width="100%"
              backgroundColor={props.theme.backgroundPanel}
              border={["left"]}
              borderColor={filterFocused() ? props.theme.primary : props.theme.accent}
              paddingLeft={1}
              paddingRight={1}
              gap={1}
            >
              <Show
                when={filterFocused()}
                fallback={
                  <box flexDirection="row" justifyContent="space-between" width="100%">
                    <text fg={props.theme.accent}>Filter: "{filterQuery()}"</text>
                    <text fg={props.theme.textDim}>/ edit · esc clear</text>
                  </box>
                }
              >
                <text fg={props.theme.primary}>/</text>
                <input
                  value={filterQuery()}
                  focused={props.open && filterFocused()}
                  placeholder="Filter by name, id, description, or capability..."
                  backgroundColor={props.theme.backgroundPanel}
                  focusedBackgroundColor={props.theme.backgroundPanel}
                  textColor={props.theme.text}
                  focusedTextColor={props.theme.text}
                  placeholderColor={props.theme.textDim}
                  width="100%"
                  onInput={(val: string) => {
                    setFilterQuery(val)
                    setSelectedIdx(0)
                  }}
                />
                <text fg={props.theme.textDim}>enter ok · esc clear</text>
              </Show>
            </box>
          </Show>

          {/* Tab 1: Installed Plugins */}
          <Show when={activeTab() === "installed"}>
            <box flexDirection="column" width="100%" gap={0}>
              <Show
                when={filteredPlugins().length > 0}
                fallback={
                  <box flexDirection="column" paddingTop={1} paddingBottom={1} gap={0}>
                    <text fg={props.theme.textMuted}>
                      {filterQuery().trim().length > 0
                        ? `No installed plugins match "${filterQuery()}". Press Esc to clear filter.`
                        : "No global plugins installed yet (~/.ai4j/plugins/)."}
                    </text>
                    <Show when={filterQuery().trim().length === 0}>
                      <text fg={props.theme.textDim}>
                        Press Tab for Marketplace / MCP / GitHub install, or Ctrl+G for Creator Mode.
                      </text>
                    </Show>
                  </box>
                }
              >
                <For each={filteredPlugins()}>
                  {(plugin, idx) => {
                    const sel = () => selectedIdx() === idx()
                    const dotColor = () =>
                      plugin.status === "active"
                        ? props.theme.success
                        : plugin.status === "error"
                          ? props.theme.error
                          : props.theme.textDim
                    const dot = () =>
                      plugin.status === "active" ? "●" : plugin.status === "error" ? "✗" : "○"
                    return (
                      <box
                        flexDirection="column"
                        width="100%"
                        backgroundColor={sel() ? props.theme.backgroundPanel : props.theme.backgroundElement}
                        paddingLeft={1}
                        paddingRight={1}
                      >
                        <box flexDirection="row" justifyContent="space-between" width="100%">
                          <box flexDirection="row" gap={1}>
                            <text fg={sel() ? props.theme.primary : props.theme.textDim}>
                              {sel() ? "▸" : " "}
                            </text>
                            <text fg={dotColor()}>{dot()}</text>
                            <text fg={sel() ? props.theme.text : props.theme.textMuted}>
                              <b>{plugin.name}</b>
                            </text>
                            <text fg={props.theme.textDim}>v{plugin.version}</text>
                          </box>
                          <text fg={props.theme.accent}>
                            [{plugin.capabilities.join("·") || "EXT"}]
                          </text>
                        </box>
                        <box flexDirection="row" gap={1} paddingLeft={4}>
                          <text fg={props.theme.textDim}>
                            {(plugin.error
                              ? `Error: ${plugin.error}`
                              : `${plugin.source ?? plugin.id}${plugin.tools && plugin.tools.length > 0 ? ` · tools: ${plugin.tools.join(", ")}` : ""}`
                            ).slice(0, detailMaxLen())}
                          </text>
                        </box>
                      </box>
                    )
                  }}
                </For>
              </Show>
              <text fg={props.theme.textDim}>
                ↑/↓/j/k select · space toggle · r reload · u update · d remove · / filter
              </text>
            </box>
          </Show>

          {/* Tab 2: Official Marketplace */}
          <Show when={activeTab() === "marketplace"}>
            <box flexDirection="column" width="100%" gap={0}>
              <Show
                when={filteredMarketplace().length > 0}
                fallback={
                  <box paddingTop={1} paddingBottom={1}>
                    <text fg={props.theme.textMuted}>
                      No marketplace items match "{filterQuery()}". Press Esc to clear filter.
                    </text>
                  </box>
                }
              >
                <For each={filteredMarketplace()}>
                  {(item, idx) => {
                    const sel = () => selectedIdx() === idx()
                    return (
                      <box
                        flexDirection="column"
                        width="100%"
                        backgroundColor={sel() ? props.theme.backgroundPanel : props.theme.backgroundElement}
                        paddingLeft={1}
                        paddingRight={1}
                      >
                        <box flexDirection="row" justifyContent="space-between" width="100%">
                          <box flexDirection="row" gap={1}>
                            <text fg={sel() ? props.theme.primary : props.theme.textDim}>
                              {sel() ? "▸" : " "}
                            </text>
                            <text fg={sel() ? props.theme.text : props.theme.textMuted}>
                              <b>{item.name}</b>
                            </text>
                            <text fg={props.theme.textDim}>({item.id})</text>
                            <Show when={item.installed}>
                              <text fg={props.theme.success}>[installed]</text>
                            </Show>
                          </box>
                          <text fg={props.theme.accent}>[{item.capabilities.join("·")}]</text>
                        </box>
                        <box paddingLeft={2}>
                          <text fg={props.theme.textDim}>{item.description.slice(0, detailMaxLen())}</text>
                        </box>
                      </box>
                    )
                  }}
                </For>
              </Show>
              <text fg={props.theme.textDim}>
                ↑/↓/j/k select · enter install · / filter · ctrl+g creator mode
              </text>
            </box>
          </Show>

          {/* Tab 3: MCP Servers Gateway */}
          <Show when={activeTab() === "mcp"}>
            <box flexDirection="column" width="100%" gap={0}>
              <Show when={props.mcpGateway}>
                {(gw) => (
                  <box flexDirection="row" justifyContent="space-between" width="100%" paddingBottom={0}>
                    <text fg={props.theme.textMuted}>
                      mode: {gw().toolMode} · {gw().connectedCount}/{gw().servers.length} connected · {gw().enabledCount} enabled
                    </text>
                    <Show when={gw().circuitOpenCount > 0}>
                      <text fg={props.theme.warning}>
                        <b>{gw().circuitOpenCount} circuit-open</b>
                      </text>
                    </Show>
                  </box>
                )}
              </Show>

              <Show
                when={filteredMcpServers().length > 0}
                fallback={
                  <box flexDirection="column" paddingTop={1} paddingBottom={1} gap={0}>
                    <text fg={props.theme.textMuted}>
                      {filterQuery().trim().length > 0
                        ? `No MCP servers match "${filterQuery()}". Press Esc to clear filter.`
                        : "No MCP servers configured for this workspace."}
                    </text>
                    <Show when={filterQuery().trim().length === 0}>
                      <text fg={props.theme.textDim}>
                        Configure MCP servers in ~/.ai4j/mcp.json or press r to refresh from daemon.
                      </text>
                    </Show>
                  </box>
                }
              >
                <For each={filteredMcpServers()}>
                  {(server, idx) => {
                    const sel = () => selectedIdx() === idx()
                    const indicator = () => mcpDot(server)
                    const statusLabel = () => mcpStatusLabel(server)
                    const detailLine = () => {
                      if (server.lastError) return `Error: ${server.lastError}`
                      if (server.url) return server.url
                      if (server.command) {
                        return [server.command, ...(server.args ?? [])].join(" ")
                      }
                      return ""
                    }
                    return (
                      <box
                        flexDirection="column"
                        width="100%"
                        backgroundColor={sel() ? props.theme.backgroundPanel : props.theme.backgroundElement}
                        paddingLeft={1}
                        paddingRight={1}
                      >
                        <box flexDirection="row" justifyContent="space-between" width="100%">
                          <box flexDirection="row" gap={1}>
                            <text fg={sel() ? props.theme.primary : props.theme.textDim}>
                              {sel() ? "▸" : " "}
                            </text>
                            <text fg={indicator().color}>{indicator().glyph}</text>
                            <text fg={sel() ? props.theme.text : props.theme.textMuted}>
                              <b>{server.name}</b>
                            </text>
                            <text fg={props.theme.textDim}>({server.transport})</text>
                          </box>
                          <box flexDirection="row" gap={1}>
                            <text fg={props.theme.info}>{server.toolCount} tools</text>
                            <text fg={indicator().color}>[{statusLabel()}]</text>
                          </box>
                        </box>
                        <Show when={detailLine().length > 0}>
                          <box paddingLeft={4}>
                            <text fg={server.lastError ? props.theme.error : props.theme.textDim}>
                              {detailLine().slice(0, detailMaxLen())}
                            </text>
                          </box>
                        </Show>
                      </box>
                    )
                  }}
                </For>
              </Show>
              <text fg={props.theme.textDim}>
                ↑/↓/j/k select · space/enter toggle · r refresh · / filter
              </text>
            </box>
          </Show>

          {/* Tab 4: Install from GitHub URL or Local Path */}
          <Show when={activeTab() === "github"}>
            <box flexDirection="column" width="100%" gap={1}>
              <text fg={props.theme.textMuted}>
                Paste a GitHub repository URL, shorthand, monorepo subpath, or local directory:
              </text>
              <box
                flexDirection="row"
                width="100%"
                backgroundColor={props.theme.backgroundPanel}
                border={["left"]}
                borderColor={props.theme.primary}
                paddingLeft={1}
                paddingRight={1}
              >
                <input
                  value={githubInput()}
                  focused={props.open && activeTab() === "github"}
                  placeholder="https://github.com/owner/repo  or  owner/repo#main:plugins/foo"
                  backgroundColor={props.theme.backgroundPanel}
                  focusedBackgroundColor={props.theme.backgroundPanel}
                  textColor={props.theme.text}
                  focusedTextColor={props.theme.text}
                  placeholderColor={props.theme.textDim}
                  width="100%"
                  onInput={(val: string) => setGithubInput(val)}
                />
              </box>
              <text fg={props.theme.textDim}>
                Examples: owner/repo · https://github.com/owner/repo/tree/main/my-plugin · ./local-plugin
              </text>
              <text fg={props.theme.accent}>
                Enter to download, compile & hot-load · or press Ctrl+G to create a plugin with AI
              </text>
            </box>
          </Show>

          {/* Status / Error Footer */}
          <Show when={busyMessage()}>
            {(msg) => <text fg={props.theme.primary}>⟳ {msg()}</text>}
          </Show>
          <Show when={statusMessage()}>
            {(msg) => <text fg={props.theme.success}>✓ {msg()}</text>}
          </Show>
          <Show when={errorMessage()}>
            {(msg) => <text fg={props.theme.error}>✗ {msg()}</text>}
          </Show>
        </box>
      </box>
    </Show>
  )
}
