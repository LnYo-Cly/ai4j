import {
  AlertCircle,
  Check,
  ChevronDown,
  ChevronRight,
  Download,
  Edit3,
  Globe,
  MoreHorizontal,
  Package,
  Plug,
  Plus,
  RefreshCw,
  Search,
  Sparkles,
  Tag,
  Trash2,
  X,
} from "lucide-react"
import type { TFunction } from "i18next"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { cn, formatRelativeTime } from "@/lib/utils"
import type {
  MarketplaceItem,
  McpGatewayServerItem,
  McpGatewaySnapshot,
  PluginCatalogItem,
  PluginItem,
  PluginRegistrySource,
} from "@/types"

export interface PluginsViewProps {
  plugins: PluginItem[]
  marketplace: MarketplaceItem[]
  pluginsDir: string
  mcpGateway?: McpGatewaySnapshot | null
  registrySources?: PluginRegistrySource[]
  registryCatalog?: PluginCatalogItem[]
  onAddRegistry?: (url: string, name?: string) => Promise<void>
  onRemoveRegistry?: (id: string) => Promise<void>
  onRefreshRegistries?: (id?: string) => Promise<void>
  onToggle: (id: string, enabled: boolean) => Promise<void>
  onInstall: (source: string) => Promise<void>
  onUpdate: (id: string) => Promise<void>
  onRemove: (id: string) => Promise<void>
  onReload: () => Promise<void>
  onToggleMcp?: (server: string, enabled: boolean) => Promise<void>
  onResetMcpGateway?: () => Promise<void>
  onChangeMcpMode?: (mode: "gateway" | "eager") => Promise<void>
  onSaveMcpServer?: (payload: {
    name?: string
    type?: "stdio" | "sse" | "streamable_http"
    url?: string
    command?: string
    args?: string[]
    enabled?: boolean
    json?: string
  }) => Promise<void>
  onDeleteMcpServer?: (server: string) => Promise<void>
  onRefreshMcpGateway?: () => Promise<void>
  onEnterCreatorMode: () => void
}

interface ParsedSmartMcp {
  kind: "json" | "url" | "command" | "empty"
  name: string
  type: "stdio" | "sse" | "streamable_http"
  url?: string
  command?: string
  args?: string[]
  json?: string
  summary: string
}

function parseSmartMcpInput(raw: string, t: TFunction): ParsedSmartMcp {
  const trimmed = raw.trim()
  if (!trimmed) {
    return { kind: "empty", name: "", type: "stdio", summary: "" }
  }
  if (trimmed.startsWith("{")) {
    try {
      const obj = JSON.parse(trimmed) as Record<string, unknown>
      const map =
        obj.mcpServers && typeof obj.mcpServers === "object"
          ? (obj.mcpServers as Record<string, unknown>)
          : obj
      const names = Object.keys(map)
      return {
        kind: "json",
        name: names[0] || "mcp-server",
        type: "stdio",
        json: trimmed,
        summary: t("pluginsView.smartMcp.jsonSummary", { count: names.length }),
      }
    } catch {
      return {
        kind: "json",
        name: "",
        type: "stdio",
        json: trimmed,
        summary: t("pluginsView.smartMcp.jsonIncomplete"),
      }
    }
  }
  if (/^https?:\/\//i.test(trimmed)) {
    const isSse = /\/sse(\?|$)/i.test(trimmed)
    let derived = "remote-mcp"
    try {
      const u = new URL(trimmed)
      const segs = u.pathname.split("/").filter(Boolean)
      const tail = segs[segs.length - 1]
      derived =
        tail && tail !== "mcp" && tail !== "sse"
          ? tail.replace(/[^a-zA-Z0-9_-]/g, "-").slice(0, 24)
          : u.hostname.split(".")[0].replace(/[^a-zA-Z0-9_-]/g, "-")
    } catch {
      // fallback name
    }
    return {
      kind: "url",
      name: derived || "remote-mcp",
      type: isSse ? "sse" : "streamable_http",
      url: trimmed,
      summary: `${isSse ? "SSE" : "HTTP"} · ${derived}`,
    }
  }
  const tokens = trimmed.split(/\s+/).filter(Boolean)
  const cmd = tokens[0] || ""
  const args = tokens.slice(1)
  if (cmd.toLowerCase() === "da" && args[0]?.toLowerCase() === "mcp") {
    return {
      kind: "command",
      name: "do-anything",
      type: "stdio",
      command: cmd,
      args,
      summary: "stdio · do-anything",
    }
  }
  const lastArg = args[args.length - 1] || cmd
  const pkgBase = lastArg
    .replace(/^@[^/]+\//, "")
    .replace(/@[^@]+$/, "")
    .replace(/^mcp-server-/, "")
    .replace(/^server-/, "")
    .replace(/[^a-zA-Z0-9_-]/g, "-")
    .replace(/^-+|-+$/g, "")
  const derivedName = pkgBase && pkgBase !== "." ? pkgBase.slice(0, 24) : cmd.replace(/[^a-zA-Z0-9_-]/g, "-")
  return {
    kind: "command",
    name: derivedName || "local-mcp",
    type: "stdio",
    command: cmd,
    args,
    summary: `stdio · ${derivedName || cmd}`,
  }
}

function ToggleSwitch({
  checked,
  disabled,
  onChange,
  label,
}: {
  checked: boolean
  disabled?: boolean
  onChange: () => void
  label: string
}) {
  return (
    <Switch
      checked={checked}
      disabled={disabled}
      aria-label={label}
      onCheckedChange={() => onChange()}
    />
  )
}

export function PluginsView({
  plugins,
  marketplace,
  pluginsDir,
  mcpGateway,
  registrySources = [],
  registryCatalog = [],
  onAddRegistry,
  onRemoveRegistry,
  onRefreshRegistries,
  onToggle,
  onInstall,
  onUpdate,
  onRemove,
  onReload,
  onToggleMcp,
  onResetMcpGateway,
  onChangeMcpMode,
  onSaveMcpServer,
  onDeleteMcpServer,
  onRefreshMcpGateway,
  onEnterCreatorMode,
}: PluginsViewProps) {
  const { t } = useTranslation()
  const [tab, setTab] = useState<"installed" | "market" | "registries" | "mcp">("installed")
  const [searchQuery, setSearchQuery] = useState("")
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [mcpBusy, setMcpBusy] = useState<string | null>(null)
  const [registryBusy, setRegistryBusy] = useState<string | null>(null)
  const [registryUrlDraft, setRegistryUrlDraft] = useState("")
  const [registryNameDraft, setRegistryNameDraft] = useState("")
  const [registryError, setRegistryError] = useState<string | null>(null)
  const [openMenuId, setOpenMenuId] = useState<string | null>(null)

  // Plugin quick-install modal
  const [installModalOpen, setInstallModalOpen] = useState(false)
  const [installSource, setInstallSource] = useState("")

  // Spotlight-style Add/Edit MCP modal
  const [mcpModalOpen, setMcpModalOpen] = useState(false)
  const [editingServerName, setEditingServerName] = useState<string | null>(null)
  const [smartInput, setSmartInput] = useState("")
  const [customOpen, setCustomOpen] = useState(false)
  const [overrideName, setOverrideName] = useState("")
  const [overrideTransport, setOverrideTransport] = useState<"auto" | "stdio" | "streamable_http" | "sse">("auto")
  const [mcpFormError, setMcpFormError] = useState<string | null>(null)

  const menuContainerRef = useRef<HTMLDivElement | null>(null)
  useEffect(() => {
    if (!openMenuId) return
    const onDown = (e: MouseEvent) => {
      if (menuContainerRef.current && !menuContainerRef.current.contains(e.target as Node)) {
        setOpenMenuId(null)
      }
    }
    window.addEventListener("mousedown", onDown)
    return () => window.removeEventListener("mousedown", onDown)
  }, [openMenuId])

  // Live 1s countdown ticker for circuit-open MCP servers
  const [snapFetchedAt, setSnapFetchedAt] = useState(() => Date.now())
  const [nowMs, setNowMs] = useState(() => Date.now())
  useEffect(() => {
    setSnapFetchedAt(Date.now())
    setNowMs(Date.now())
  }, [mcpGateway])

  const hasActiveCircuit = Boolean(
    mcpGateway?.servers?.some((s) => s.circuitOpen && (s.retryAfterMs ?? 0) > 0),
  )
  useEffect(() => {
    if (tab !== "mcp" || !hasActiveCircuit) return
    const timer = window.setInterval(() => {
      const nextNow = Date.now()
      setNowMs(nextNow)
      const elapsed = nextNow - snapFetchedAt
      const allExpired = mcpGateway?.servers?.every(
        (s) => !s.circuitOpen || (s.retryAfterMs ?? 0) <= elapsed,
      )
      if (allExpired && onRefreshMcpGateway) {
        window.clearInterval(timer)
        void onRefreshMcpGateway()
      }
    }, 1000)
    return () => window.clearInterval(timer)
  }, [tab, hasActiveCircuit, snapFetchedAt, mcpGateway, onRefreshMcpGateway])

  const parsedSmart = parseSmartMcpInput(smartInput, t)

  const openAddMcpModal = () => {
    setEditingServerName(null)
    setSmartInput("")
    setOverrideName("")
    setOverrideTransport("auto")
    setCustomOpen(false)
    setMcpFormError(null)
    setMcpModalOpen(true)
  }

  const openEditMcpModal = (srv: McpGatewayServerItem) => {
    setEditingServerName(srv.name)
    const raw = srv.url
      ? srv.url
      : srv.command
        ? `${srv.command}${srv.args && srv.args.length > 0 ? ` ${srv.args.join(" ")}` : ""}`
        : ""
    setSmartInput(raw)
    setOverrideName(srv.name)
    setOverrideTransport(
      srv.transport === "sse" || srv.transport === "streamable_http" ? srv.transport : "stdio",
    )
    setCustomOpen(true)
    setMcpFormError(null)
    setMcpModalOpen(true)
  }

  const handleInstall = async (source: string) => {
    const trimmed = source.trim()
    if (!trimmed) return
    setBusyKey(trimmed)
    try {
      await onInstall(trimmed)
      setInstallSource("")
      setInstallModalOpen(false)
    } finally {
      setBusyKey(null)
    }
  }

  const handleMcpAction = async (key: string, fn: () => Promise<void>) => {
    setMcpBusy(key)
    try {
      await fn()
    } finally {
      setMcpBusy(null)
    }
  }

  const handleSaveSmartMcp = async () => {
    if (!onSaveMcpServer) return
    setMcpFormError(null)
    if (parsedSmart.kind === "empty") {
      setMcpFormError(t("pluginsView.mcpModal.errorEmpty"))
      return
    }
    setMcpBusy("save")
    try {
      if (parsedSmart.kind === "json") {
        JSON.parse(parsedSmart.json || "")
        await onSaveMcpServer({ json: parsedSmart.json, enabled: true })
      } else {
        const finalName = (overrideName.trim() || parsedSmart.name).trim()
        if (!finalName) {
          setMcpFormError(t("pluginsView.mcpModal.errorNameRequired"))
          return
        }
        const finalType = overrideTransport === "auto" ? parsedSmart.type : overrideTransport
        await onSaveMcpServer({
          name: finalName,
          type: finalType,
          url: finalType === "stdio" ? undefined : parsedSmart.url || smartInput.trim(),
          command: finalType === "stdio" ? parsedSmart.command : undefined,
          args: finalType === "stdio" ? parsedSmart.args : undefined,
          enabled: true,
        })
      }
      setMcpModalOpen(false)
    } catch (err) {
      setMcpFormError(err instanceof Error ? err.message : String(err))
    } finally {
      setMcpBusy(null)
    }
  }

  const servers = mcpGateway?.servers ?? []

  const normalizedQuery = searchQuery.trim().toLowerCase()

  const filteredPlugins = useMemo(() => {
    if (!normalizedQuery) return plugins
    return plugins.filter((p) => {
      const hay = [
        p.id,
        p.name,
        p.description || "",
        p.author || "",
        ...(p.capabilities || []),
        ...(p.tools || []),
      ]
        .join(" ")
        .toLowerCase()
      return hay.includes(normalizedQuery)
    })
  }, [normalizedQuery, plugins])

  const filteredMarketplace = useMemo(() => {
    if (!normalizedQuery) return marketplace
    return marketplace.filter((item) => {
      const hay = [
        item.id,
        item.name,
        item.description || "",
        item.author || "",
        ...(item.capabilities || []),
      ]
        .join(" ")
        .toLowerCase()
      return hay.includes(normalizedQuery)
    })
  }, [marketplace, normalizedQuery])

  const filteredServers = useMemo(() => {
    if (!normalizedQuery) return servers
    return servers.filter((srv) => {
      const hay = [
        srv.name,
        srv.transport || "",
        srv.url || "",
        srv.command || "",
        ...(srv.args || []),
        ...(srv.tools || []),
      ]
        .join(" ")
        .toLowerCase()
      return hay.includes(normalizedQuery)
    })
  }, [normalizedQuery, servers])

  const filteredRegistryCatalog = useMemo(() => {
    if (!normalizedQuery) return registryCatalog
    return registryCatalog.filter((item) => {
      const hay = [
        item.id,
        item.name,
        item.description || "",
        item.author || "",
        item.registryName || "",
        item.registryId || "",
        ...(item.tags || []),
        ...(item.capabilities || []),
      ]
        .join(" ")
        .toLowerCase()
      return hay.includes(normalizedQuery)
    })
  }, [normalizedQuery, registryCatalog])

  const installedPluginIds = useMemo(() => new Set(plugins.map((p) => p.id)), [plugins])

  const handleAddRegistrySubmit = async () => {
    if (!onAddRegistry) return
    const url = registryUrlDraft.trim()
    if (!url) return
    setRegistryError(null)
    setRegistryBusy("add")
    try {
      await onAddRegistry(url, registryNameDraft.trim() || undefined)
      setRegistryUrlDraft("")
      setRegistryNameDraft("")
    } catch (err) {
      setRegistryError(err instanceof Error ? err.message : String(err))
    } finally {
      setRegistryBusy(null)
    }
  }

  const handleRegistryAction = async (key: string, fn: () => Promise<void>) => {
    setRegistryError(null)
    setRegistryBusy(key)
    try {
      await fn()
    } catch (err) {
      setRegistryError(err instanceof Error ? err.message : String(err))
    } finally {
      setRegistryBusy(null)
    }
  }

  const activeTotalCount =
    tab === "installed"
      ? plugins.length
      : tab === "market"
        ? marketplace.length
        : tab === "registries"
          ? registryCatalog.length
          : servers.length
  const activeFilteredCount =
    tab === "installed"
      ? filteredPlugins.length
      : tab === "market"
        ? filteredMarketplace.length
        : tab === "registries"
          ? filteredRegistryCatalog.length
          : filteredServers.length

  return (
    <div ref={menuContainerRef} className="flex-1 overflow-y-auto bg-[#FAFAFB] px-4 py-5 sm:px-8 sm:py-6 dark:bg-[#0C0C0E]">
      <div className="mx-auto max-w-3xl space-y-5">
        {/* Clean single-row header: tabs on left, contextual actions on right */}
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-zinc-200/80 pb-3 dark:border-zinc-800">
          <div className="flex max-w-full items-center gap-1 overflow-x-auto rounded-xl bg-zinc-100/90 p-1 dark:bg-zinc-900">
            {(
              [
                ["installed", t("pluginsView.tabs.installed"), plugins.length],
                ["market", t("pluginsView.tabs.market"), marketplace.length],
                ["registries", t("pluginsView.tabs.registries"), registryCatalog.length],
                ["mcp", t("pluginsView.tabs.mcp"), servers.length],
              ] as const
            ).map(([id, label, count]) => {
              const active = tab === id
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => setTab(id)}
                  className={cn(
                    "inline-flex shrink-0 items-center gap-1.5 rounded-lg px-3 py-1.5 text-[12.5px] transition-all cursor-pointer",
                    active
                      ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-zinc-800 dark:text-zinc-100"
                      : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                  )}
                >
                  <span>{label}</span>
                  <span
                    className={cn(
                      "font-mono text-[11px]",
                      active ? "text-zinc-500 dark:text-zinc-400" : "text-zinc-400 dark:text-zinc-500",
                    )}
                  >
                    {count}
                  </span>
                </button>
              )
            })}
          </div>

          <div className="flex items-center gap-2">
            {tab === "mcp" ? (
              <>
                <Button
                  variant="ghost"
                  size="sm"
                  disabled={mcpBusy !== null}
                  onClick={() =>
                    onResetMcpGateway && void handleMcpAction("reset", () => onResetMcpGateway())
                  }
                >
                  <RefreshCw className={cn("h-3.5 w-3.5", mcpBusy === "reset" && "animate-spin")} />
                  <span>{t("pluginsView.actions.reconnect")}</span>
                </Button>
                <Button variant="primary" size="sm" onClick={openAddMcpModal}>
                  <Plus className="h-3.5 w-3.5" />
                  <span>{t("pluginsView.actions.addServer")}</span>
                </Button>
              </>
            ) : tab === "registries" ? (
              <>
                <Button
                  variant="ghost"
                  size="sm"
                  disabled={registryBusy !== null}
                  onClick={() =>
                    onRefreshRegistries &&
                    void handleRegistryAction("refresh-all", () => onRefreshRegistries())
                  }
                >
                  <RefreshCw className={cn("h-3.5 w-3.5", registryBusy === "refresh-all" && "animate-spin")} />
                  <span>{t("pluginsView.registries.refreshAll")}</span>
                </Button>
                <Button variant="outline" size="sm" onClick={() => setInstallModalOpen(true)}>
                  <Download className="h-3.5 w-3.5" />
                  <span>{t("pluginsView.actions.install")}</span>
                </Button>
              </>
            ) : (
              <>
                <Button variant="ghost" size="sm" onClick={() => void onReload()}>
                  <RefreshCw className="h-3.5 w-3.5" />
                  <span>{t("pluginsView.actions.refresh")}</span>
                </Button>
                <Button variant="outline" size="sm" onClick={() => setInstallModalOpen(true)}>
                  <Download className="h-3.5 w-3.5" />
                  <span>{t("pluginsView.actions.install")}</span>
                </Button>
                <Button variant="primary" size="sm" onClick={onEnterCreatorMode}>
                  <Sparkles className="h-3.5 w-3.5" />
                  <span>{t("pluginsView.actions.creatorMode")}</span>
                </Button>
              </>
            )}
          </div>
        </div>

        {/* Search Bar across Plugins / Marketplace / Registries / MCP */}
        <div className="flex items-center gap-2.5">
          <div className="relative flex-1">
            <Search className="pointer-events-none absolute top-1/2 left-3 h-3.5 w-3.5 -translate-y-1/2 text-zinc-400" />
            <input
              type="text"
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
              placeholder={
                tab === "installed"
                  ? t("pluginsView.search.installedPlaceholder")
                  : tab === "market"
                    ? t("pluginsView.search.marketPlaceholder")
                    : tab === "registries"
                      ? t("pluginsView.search.registriesPlaceholder")
                      : t("pluginsView.search.mcpPlaceholder")
              }
              className="h-9 w-full rounded-xl border border-zinc-200/85 bg-white pr-8 pl-9 text-[12.5px] text-zinc-800 placeholder:text-zinc-400 focus:border-blue-400 focus:outline-none dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-100"
            />
            {searchQuery && (
              <button
                type="button"
                onClick={() => setSearchQuery("")}
                aria-label={t("pluginsView.search.clearAria")}
                className="absolute top-1/2 right-2.5 -translate-y-1/2 rounded-md p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}
          </div>
          {normalizedQuery && (
            <span className="shrink-0 font-mono text-[11.5px] text-zinc-400">
              {t("pluginsView.search.matchCount", {
                matched: activeFilteredCount,
                total: activeTotalCount,
              })}
            </span>
          )}
        </div>

        {/* INSTALLED PLUGINS TAB */}
        {tab === "installed" && (
          <div className="space-y-3">
            {plugins.length === 0 ? (
              <div className="rounded-2xl border border-dashed border-zinc-200 bg-white/70 px-6 py-14 text-center dark:border-zinc-800 dark:bg-zinc-900/30">
                <Package className="mx-auto h-6 w-6 text-zinc-300 dark:text-zinc-600" />
                <p className="mt-2.5 text-[13.5px] font-medium text-zinc-700 dark:text-zinc-300">
                  {t("pluginsView.installed.emptyTitle")}
                </p>
                <p className="mt-1 text-[12px] text-zinc-400">
                  {t("pluginsView.installed.emptyDesc")}
                </p>
              </div>
            ) : filteredPlugins.length === 0 ? (
              <div className="rounded-2xl border border-dashed border-zinc-200 bg-white/70 px-6 py-12 text-center dark:border-zinc-800 dark:bg-zinc-900/30">
                <p className="text-[13px] text-zinc-500 dark:text-zinc-400">
                  {t("pluginsView.installed.noMatch", { query: searchQuery })}
                </p>
                <button
                  type="button"
                  onClick={() => setSearchQuery("")}
                  className="mt-2 text-[12px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                >
                  {t("pluginsView.search.clearFilter")}
                </button>
              </div>
            ) : (
              <div className="overflow-visible rounded-2xl border border-zinc-200/80 bg-white divide-y divide-zinc-100 dark:border-zinc-800 dark:bg-zinc-900/70 dark:divide-zinc-800/80">
                {filteredPlugins.map((p) => {
                  const menuKey = `plugin:${p.id}`
                  const isLoaded = p.status === "active" || p.status === "loaded"
                  return (
                    <div
                      key={p.id}
                      className="group flex items-center justify-between gap-4 px-5 py-3.5 transition-colors hover:bg-zinc-50/70 dark:hover:bg-zinc-800/35"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-2">
                          <span
                            className={cn(
                              "h-2 w-2 shrink-0 rounded-full",
                              !p.enabled
                                ? "bg-zinc-300 dark:bg-zinc-600"
                                : p.error
                                  ? "bg-rose-500"
                                  : isLoaded
                                    ? "bg-emerald-500"
                                    : "bg-amber-400",
                            )}
                          />
                          <span className="truncate text-[13.5px] font-medium text-zinc-900 dark:text-zinc-100">
                            {p.name}
                          </span>
                          <span className="font-mono text-[11px] text-zinc-400">v{p.version}</span>
                        </div>
                        <p className="mt-0.5 truncate pl-4 text-[12px] text-zinc-500 dark:text-zinc-400">
                          {p.error ? (
                            <span className="text-rose-600 dark:text-rose-400">{p.error}</span>
                          ) : (
                            p.description || p.id
                          )}
                        </p>
                      </div>

                      <div className="flex shrink-0 items-center gap-2.5">
                        <ToggleSwitch
                          checked={p.enabled}
                          label={t("pluginsView.installed.toggleAria", { name: p.name })}
                          onChange={() => void onToggle(p.id, !p.enabled)}
                        />
                        <div className="relative">
                          <button
                            type="button"
                            onClick={() => setOpenMenuId((cur) => (cur === menuKey ? null : menuKey))}
                            className="rounded-lg p-1.5 text-zinc-400 opacity-60 transition-opacity hover:bg-zinc-100 hover:text-zinc-700 group-hover:opacity-100 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                            title={t("pluginsView.actions.moreActions")}
                          >
                            <MoreHorizontal className="h-4 w-4" />
                          </button>
                          {openMenuId === menuKey && (
                            <div className="absolute right-0 top-8 z-30 w-32 rounded-xl border border-zinc-200 bg-white p-1 shadow-lg dark:border-zinc-800 dark:bg-zinc-900">
                              <button
                                type="button"
                                onClick={() => {
                                  setOpenMenuId(null)
                                  void onUpdate(p.id)
                                }}
                                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-[12px] text-zinc-700 hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
                              >
                                <RefreshCw className="h-3.5 w-3.5 text-zinc-400" />
                                <span>{t("pluginsView.actions.update")}</span>
                              </button>
                              <button
                                type="button"
                                onClick={() => {
                                  setOpenMenuId(null)
                                  void onRemove(p.id)
                                }}
                                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-[12px] text-rose-600 hover:bg-rose-50 dark:text-rose-400 dark:hover:bg-rose-500/12 cursor-pointer"
                              >
                                <Trash2 className="h-3.5 w-3.5" />
                                <span>{t("pluginsView.actions.uninstall")}</span>
                              </button>
                            </div>
                          )}
                        </div>
                      </div>
                    </div>
                  )
                })}
              </div>
            )}
            <p className="px-1 font-mono text-[11px] text-zinc-400">
              {t("pluginsView.installed.dirLabel", { dir: pluginsDir || "~/.ai4j/plugins" })}
            </p>
          </div>
        )}

        {/* MARKETPLACE TAB */}
        {tab === "market" && (
          filteredMarketplace.length === 0 ? (
            <div className="rounded-2xl border border-dashed border-zinc-200 bg-white/70 px-6 py-12 text-center dark:border-zinc-800 dark:bg-zinc-900/30">
              <p className="text-[13px] text-zinc-500 dark:text-zinc-400">
                {normalizedQuery
                  ? t("pluginsView.market.noMatch", { query: searchQuery })
                  : t("pluginsView.market.empty")}
              </p>
              {normalizedQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery("")}
                  className="mt-2 text-[12px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                >
                  {t("pluginsView.search.clearFilter")}
                </button>
              )}
            </div>
          ) : (
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            {filteredMarketplace.map((item) => (
              <div
                key={item.id}
                className="flex flex-col justify-between rounded-2xl border border-zinc-200/80 bg-white p-4 transition-colors hover:border-zinc-300/90 dark:border-zinc-800 dark:bg-zinc-900/70 dark:hover:border-zinc-700"
              >
                <div>
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[13.5px] font-medium text-zinc-900 dark:text-zinc-100">
                      {item.name}
                    </span>
                    <span className="font-mono text-[11px] text-zinc-400">v{item.version}</span>
                  </div>
                  <p className="mt-1.5 text-[12px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                    {item.description}
                  </p>
                </div>
                <div className="mt-4 flex items-center justify-between">
                  <span className="font-mono text-[11px] text-zinc-400">{item.id}</span>
                  <Button
                    variant={item.installed ? "ghost" : "outline"}
                    size="sm"
                    disabled={item.installed || busyKey === item.id}
                    onClick={() => void handleInstall(item.id)}
                  >
                    {item.installed ? (
                      <>
                        <Check className="h-3.5 w-3.5 text-emerald-500" />
                        <span>{t("pluginsView.market.installed")}</span>
                      </>
                    ) : busyKey === item.id ? (
                      t("pluginsView.actions.installing")
                    ) : (
                      t("pluginsView.actions.install")
                    )}
                  </Button>
                </div>
              </div>
            ))}
          </div>
          )
        )}

        {/* DECENTRALIZED PLUGIN REGISTRIES TAB */}
        {tab === "registries" && (
          <div className="space-y-4">
            {/* Configured registry.json Sources Card */}
            <div className="rounded-2xl border border-zinc-200/80 bg-white dark:border-zinc-800 dark:bg-zinc-900/70">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-zinc-100 px-4 py-3 dark:border-zinc-800/80">
                <div className="flex items-center gap-2">
                  <Globe className="h-4 w-4 text-blue-500 dark:text-blue-400" />
                  <span className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                    {t("pluginsView.registries.sourcesTitle")}
                  </span>
                </div>
                <span className="rounded-full bg-zinc-100 px-2 py-0.5 font-mono text-[11px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                  {t("pluginsView.registries.sourcesCount", { count: registrySources.length })}
                </span>
              </div>

              {/* Add Registry URL Form */}
              <div className="flex flex-col gap-2 border-b border-zinc-100 px-4 py-3 sm:flex-row sm:items-center dark:border-zinc-800/80">
                <input
                  type="url"
                  value={registryUrlDraft}
                  onChange={(e) => setRegistryUrlDraft(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && registryUrlDraft.trim()) {
                      void handleAddRegistrySubmit()
                    }
                  }}
                  placeholder={t("pluginsView.registries.addUrlPlaceholder")}
                  className="h-8.5 min-w-0 flex-1 rounded-xl bg-zinc-50 px-3 font-mono text-[12px] text-zinc-800 outline-none ring-1 ring-zinc-200/85 transition-colors placeholder:text-zinc-400 focus:bg-white focus:ring-blue-400/70 dark:bg-[#111114] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:ring-white/[0.09] dark:focus:bg-[#141418] dark:focus:ring-blue-500/60"
                />
                <input
                  type="text"
                  value={registryNameDraft}
                  onChange={(e) => setRegistryNameDraft(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && registryUrlDraft.trim()) {
                      void handleAddRegistrySubmit()
                    }
                  }}
                  placeholder={t("pluginsView.registries.addNamePlaceholder")}
                  className="h-8.5 w-full rounded-xl bg-zinc-50 px-3 text-[12px] text-zinc-800 outline-none ring-1 ring-zinc-200/85 transition-colors placeholder:text-zinc-400 focus:bg-white focus:ring-blue-400/70 sm:w-40 dark:bg-[#111114] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:ring-white/[0.09] dark:focus:bg-[#141418] dark:focus:ring-blue-500/60"
                />
                <Button
                  variant="primary"
                  size="sm"
                  disabled={!registryUrlDraft.trim() || registryBusy !== null || !onAddRegistry}
                  onClick={() => void handleAddRegistrySubmit()}
                >
                  <Plus className="h-3.5 w-3.5" />
                  <span>
                    {registryBusy === "add"
                      ? t("pluginsView.registries.addingAction")
                      : t("pluginsView.registries.addAction")}
                  </span>
                </Button>
              </div>

              {registryError && (
                <div className="flex items-center gap-2 border-b border-rose-100 bg-rose-50/75 px-4 py-2 text-[12px] text-rose-700 dark:border-rose-900/40 dark:bg-rose-500/12 dark:text-rose-300">
                  <AlertCircle className="h-3.5 w-3.5 shrink-0" />
                  <span className="min-w-0 flex-1 break-words">{registryError}</span>
                </div>
              )}

              {registrySources.length === 0 ? (
                <div className="px-4 py-5 text-center text-[12px] text-zinc-400">
                  {t("pluginsView.registries.sourcesEmpty")}
                </div>
              ) : (
                <div className="divide-y divide-zinc-100 dark:divide-zinc-800/80">
                  {registrySources.map((src) => (
                    <div
                      key={src.id}
                      className="flex flex-wrap items-center justify-between gap-3 px-4 py-3"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="flex flex-wrap items-center gap-2">
                          <span className="text-[13px] font-medium text-zinc-900 dark:text-zinc-100">
                            {src.name || src.id}
                          </span>
                          {typeof src.pluginCount === "number" && (
                            <span className="rounded-md bg-zinc-100 px-1.5 py-0.5 font-mono text-[10.5px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                              {t("pluginsView.registries.pluginCount", { count: src.pluginCount })}
                            </span>
                          )}
                          {src.lastRefreshedAtEpochMs && (
                            <span className="text-[11px] text-zinc-400">
                              {t("pluginsView.registries.lastRefreshed", {
                                time: formatRelativeTime(src.lastRefreshedAtEpochMs),
                              })}
                            </span>
                          )}
                        </div>
                        <p className="mt-0.5 truncate font-mono text-[11.5px] text-zinc-400">
                          {src.url}
                        </p>
                        {src.error && (
                          <p className="mt-0.5 truncate text-[11.5px] text-rose-500 dark:text-rose-400">
                            {src.error}
                          </p>
                        )}
                      </div>

                      <div className="flex shrink-0 items-center gap-1">
                        {onRefreshRegistries && (
                          <button
                            type="button"
                            disabled={registryBusy !== null}
                            onClick={() =>
                              void handleRegistryAction(`refresh:${src.id}`, () =>
                                onRefreshRegistries(src.id),
                              )
                            }
                            title={t("pluginsView.registries.refreshSource")}
                            className="rounded-lg p-1.5 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 disabled:opacity-40 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                          >
                            <RefreshCw
                              className={cn(
                                "h-3.5 w-3.5",
                                registryBusy === `refresh:${src.id}` && "animate-spin",
                              )}
                            />
                          </button>
                        )}
                        {onRemoveRegistry && (
                          <button
                            type="button"
                            disabled={registryBusy !== null}
                            onClick={() =>
                              void handleRegistryAction(`remove:${src.id}`, () =>
                                onRemoveRegistry(src.id),
                              )
                            }
                            title={t("pluginsView.registries.removeSource")}
                            className="rounded-lg p-1.5 text-zinc-400 transition-colors hover:bg-rose-50 hover:text-rose-600 disabled:opacity-40 dark:hover:bg-rose-500/15 dark:hover:text-rose-400 cursor-pointer"
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                          </button>
                        )}
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* Remote Catalog Cards */}
            <div className="space-y-2.5">
              <div className="flex items-center justify-between px-1 text-[12px] font-medium text-zinc-500 dark:text-zinc-400">
                <span>{t("pluginsView.registries.catalogTitle")}</span>
                <span className="font-mono text-[11px]">{filteredRegistryCatalog.length}</span>
              </div>

              {filteredRegistryCatalog.length === 0 ? (
                <div className="rounded-2xl border border-dashed border-zinc-200 bg-white/70 px-6 py-12 text-center dark:border-zinc-800 dark:bg-zinc-900/30">
                  <p className="text-[13px] text-zinc-500 dark:text-zinc-400">
                    {normalizedQuery
                      ? t("pluginsView.registries.catalogNoMatch", { query: searchQuery })
                      : t("pluginsView.registries.catalogEmpty")}
                  </p>
                  {normalizedQuery && (
                    <button
                      type="button"
                      onClick={() => setSearchQuery("")}
                      className="mt-2 text-[12px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                    >
                      {t("pluginsView.search.clearFilter")}
                    </button>
                  )}
                </div>
              ) : (
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                  {filteredRegistryCatalog.map((item) => {
                    const isInstalled = Boolean(item.installed || installedPluginIds.has(item.id))
                    const installTarget = (item.installSource || item.id).trim()
                    const isBusy = busyKey === installTarget
                    const tagList = item.tags && item.tags.length > 0 ? item.tags : (item.capabilities ?? [])
                    return (
                      <div
                        key={`${item.registryId || "reg"}:${item.id}`}
                        className="flex flex-col justify-between rounded-2xl border border-zinc-200/80 bg-white p-4 transition-colors hover:border-zinc-300/90 dark:border-zinc-800 dark:bg-zinc-900/70 dark:hover:border-zinc-700"
                      >
                        <div>
                          <div className="flex items-start justify-between gap-2">
                            <div className="min-w-0">
                              <div className="flex flex-wrap items-center gap-1.5">
                                <span className="text-[13.5px] font-medium text-zinc-900 dark:text-zinc-100">
                                  {item.name}
                                </span>
                                <span className="font-mono text-[11px] text-zinc-400">
                                  v{item.version}
                                </span>
                              </div>
                            </div>
                            <span className="shrink-0 rounded-full border border-blue-200/80 bg-blue-50/75 px-2 py-0.5 text-[10.5px] font-medium text-blue-700 dark:border-blue-900/60 dark:bg-blue-500/12 dark:text-blue-300">
                              {item.registryName ||
                                item.registryId ||
                                t("pluginsView.registries.sourceBadgeFallback")}
                            </span>
                          </div>
                          {item.description && (
                            <p className="mt-1.5 text-[12px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                              {item.description}
                            </p>
                          )}
                          {(item.author || tagList.length > 0) && (
                            <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
                              {item.author && (
                                <span className="text-[11px] text-zinc-400">
                                  {t("pluginsView.registries.authorLabel", { author: item.author })}
                                </span>
                              )}
                              {tagList.slice(0, 4).map((tag) => (
                                <span
                                  key={tag}
                                  className="inline-flex items-center gap-0.5 rounded-md bg-zinc-100 px-1.5 py-0.5 text-[10.5px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400"
                                >
                                  <Tag className="h-2.5 w-2.5 opacity-60" />
                                  <span>{tag}</span>
                                </span>
                              ))}
                            </div>
                          )}
                        </div>
                        <div className="mt-4 flex items-center justify-between gap-2">
                          <span className="min-w-0 truncate font-mono text-[11px] text-zinc-400">
                            {item.id}
                          </span>
                          <Button
                            variant={isInstalled ? "ghost" : "outline"}
                            size="sm"
                            disabled={isInstalled || isBusy || !installTarget}
                            onClick={() => void handleInstall(installTarget)}
                          >
                            {isInstalled ? (
                              <>
                                <Check className="h-3.5 w-3.5 text-emerald-500" />
                                <span>{t("pluginsView.market.installed")}</span>
                              </>
                            ) : isBusy ? (
                              t("pluginsView.actions.installing")
                            ) : (
                              t("pluginsView.actions.install")
                            )}
                          </Button>
                        </div>
                      </div>
                    )
                  })}
                </div>
              )}
            </div>
          </div>
        )}

        {/* MCP GATEWAY TAB */}
        {tab === "mcp" && (
          <div className="space-y-3">
            {/* Quiet single-line status + mode bar (no bulky KPI grid) */}
            <div className="flex flex-wrap items-center justify-between gap-3 px-1 text-[12px] text-zinc-500 dark:text-zinc-400">
              <div className="flex flex-wrap items-center gap-2">
                <span>
                  {t("pluginsView.mcp.enabledSummary", {
                    enabled: mcpGateway?.enabledCount ?? 0,
                    total: servers.length,
                  })}
                </span>
                <span className="text-zinc-300 dark:text-zinc-700">·</span>
                <span>
                  {t("pluginsView.mcp.connectedSummary", { count: mcpGateway?.connectedCount ?? 0 })}
                </span>
                {(mcpGateway?.reuseHits ?? 0) > 0 && (
                  <>
                    <span className="text-zinc-300 dark:text-zinc-700">·</span>
                    <span>
                      {t("pluginsView.mcp.reuseHits", { count: mcpGateway?.reuseHits ?? 0 })}
                    </span>
                  </>
                )}
              </div>

              <div className="inline-flex items-center gap-2">
                <span className="text-[11.5px] text-zinc-400">{t("pluginsView.mcp.exposureMode")}</span>
                <SegmentedControl<"gateway" | "eager">
                  size="xs"
                  disabled={mcpBusy !== null}
                  value={mcpGateway?.toolMode === "eager" ? "eager" : "gateway"}
                  onValueChange={(mode) => {
                    if (onChangeMcpMode) {
                      void handleMcpAction(`mode:${mode}`, () => onChangeMcpMode(mode))
                    }
                  }}
                  options={[
                    { value: "gateway", label: t("pluginsView.mcp.modeGateway") },
                    { value: "eager", label: t("pluginsView.mcp.modeEager") },
                  ]}
                />
              </div>
            </div>

            {/* Clean grouped list */}
            {servers.length === 0 ? (
              <div className="rounded-2xl border border-dashed border-zinc-200 bg-white/70 px-6 py-14 text-center dark:border-zinc-800 dark:bg-zinc-900/30">
                <Plug className="mx-auto h-6 w-6 text-zinc-300 dark:text-zinc-600" />
                <p className="mt-2.5 text-[13.5px] font-medium text-zinc-700 dark:text-zinc-300">
                  {t("pluginsView.mcp.emptyTitle")}
                </p>
                <p className="mt-1 text-[12px] text-zinc-400">
                  {t("pluginsView.mcp.emptyDesc")}
                </p>
              </div>
            ) : filteredServers.length === 0 ? (
              <div className="rounded-2xl border border-dashed border-zinc-200 bg-white/70 px-6 py-12 text-center dark:border-zinc-800 dark:bg-zinc-900/30">
                <p className="text-[13px] text-zinc-500 dark:text-zinc-400">
                  {t("pluginsView.mcp.noMatch", { query: searchQuery })}
                </p>
                <button
                  type="button"
                  onClick={() => setSearchQuery("")}
                  className="mt-2 text-[12px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                >
                  {t("pluginsView.search.clearFilter")}
                </button>
              </div>
            ) : (
              <div className="overflow-visible rounded-2xl border border-zinc-200/80 bg-white divide-y divide-zinc-100 dark:border-zinc-800 dark:bg-zinc-900/70 dark:divide-zinc-800/80">
                {filteredServers.map((srv) => {
                  const elapsedMs = Math.max(0, nowMs - snapFetchedAt)
                  const liveRetryMs = srv.circuitOpen ? Math.max(0, (srv.retryAfterMs ?? 0) - elapsedMs) : 0
                  const retrySec = liveRetryMs > 0 ? Math.ceil(liveRetryMs / 1000) : 0
                  const liveCircuitOpen = Boolean(srv.circuitOpen && liveRetryMs > 0)
                  const menuKey = `mcp:${srv.name}`
                  const endpointPreview = srv.url
                    ? srv.url
                    : srv.command
                      ? `${srv.command}${srv.args && srv.args.length > 0 ? ` ${srv.args.join(" ")}` : ""}`
                      : ""

                  const statusLabel = !srv.enabled
                    ? t("pluginsView.mcp.statusDisabled")
                    : srv.connected
                      ? t("pluginsView.mcp.statusTools", { count: srv.toolCount })
                      : liveCircuitOpen
                        ? t("pluginsView.mcp.statusCooldown", { seconds: retrySec })
                        : t("pluginsView.mcp.statusDisconnected")

                  return (
                    <div
                      key={srv.name}
                      className="group flex items-center justify-between gap-4 px-5 py-3.5 transition-colors hover:bg-zinc-50/70 dark:hover:bg-zinc-800/35"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-2">
                          <span
                            className={cn(
                              "h-2 w-2 shrink-0 rounded-full",
                              !srv.enabled
                                ? "bg-zinc-300 dark:bg-zinc-600"
                                : srv.connected
                                  ? "bg-emerald-500"
                                  : liveCircuitOpen
                                    ? "bg-amber-400"
                                    : "bg-rose-500",
                            )}
                          />
                          <span className="truncate text-[13.5px] font-medium text-zinc-900 dark:text-zinc-100">
                            {srv.name}
                          </span>
                          <span className="font-mono text-[11px] text-zinc-400">{srv.transport}</span>
                          <span
                            className={cn(
                              "text-[11.5px]",
                              !srv.enabled
                                ? "text-zinc-400"
                                : srv.connected
                                  ? "text-emerald-600 dark:text-emerald-400"
                                  : liveCircuitOpen
                                    ? "text-amber-600 dark:text-amber-400"
                                    : "text-rose-500 dark:text-rose-400",
                            )}
                          >
                            {statusLabel}
                          </span>
                        </div>

                        {endpointPreview && (
                          <p className="mt-0.5 truncate pl-4 font-mono text-[11.5px] text-zinc-400">
                            {endpointPreview}
                          </p>
                        )}

                        {srv.enabled && srv.lastError && !srv.connected && (
                          <p className="mt-0.5 truncate pl-4 text-[11.5px] text-rose-500/90 dark:text-rose-400">
                            {srv.lastError}
                          </p>
                        )}
                      </div>

                      <div className="flex shrink-0 items-center gap-2.5">
                        <ToggleSwitch
                          checked={srv.enabled}
                          disabled={mcpBusy !== null}
                          label={t("pluginsView.mcp.toggleAria", { name: srv.name })}
                          onChange={() =>
                            onToggleMcp &&
                            void handleMcpAction(`toggle:${srv.name}`, () => onToggleMcp(srv.name, !srv.enabled))
                          }
                        />
                        <div className="relative">
                          <button
                            type="button"
                            onClick={() => setOpenMenuId((cur) => (cur === menuKey ? null : menuKey))}
                            className="rounded-lg p-1.5 text-zinc-400 opacity-60 transition-opacity hover:bg-zinc-100 hover:text-zinc-700 group-hover:opacity-100 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                            title={t("pluginsView.actions.moreActions")}
                          >
                            <MoreHorizontal className="h-4 w-4" />
                          </button>
                          {openMenuId === menuKey && (
                            <div className="absolute right-0 top-8 z-30 w-32 rounded-xl border border-zinc-200 bg-white p-1 shadow-lg dark:border-zinc-800 dark:bg-zinc-900">
                              <button
                                type="button"
                                onClick={() => {
                                  setOpenMenuId(null)
                                  openEditMcpModal(srv)
                                }}
                                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-[12px] text-zinc-700 hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
                              >
                                <Edit3 className="h-3.5 w-3.5 text-zinc-400" />
                                <span>{t("pluginsView.actions.edit")}</span>
                              </button>
                              {onDeleteMcpServer && (
                                <button
                                  type="button"
                                  onClick={() => {
                                    setOpenMenuId(null)
                                    void handleMcpAction(`delete:${srv.name}`, () => onDeleteMcpServer(srv.name))
                                  }}
                                  className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-[12px] text-rose-600 hover:bg-rose-50 dark:text-rose-400 dark:hover:bg-rose-500/12 cursor-pointer"
                                >
                                  <Trash2 className="h-3.5 w-3.5" />
                                  <span>{t("pluginsView.actions.delete")}</span>
                                </button>
                              )}
                            </div>
                          )}
                        </div>
                      </div>
                    </div>
                  )
                })}
              </div>
            )}
          </div>
        )}
      </div>

      {/* Spotlight-style Plugin Install Modal */}
      <Dialog open={installModalOpen} onOpenChange={setInstallModalOpen}>
        <DialogContent hideClose className="top-[16vh] max-w-lg translate-y-0 overflow-hidden p-0">
          <DialogTitle className="sr-only">{t("pluginsView.installModal.title")}</DialogTitle>
          <div className="flex items-center gap-2.5 border-b border-zinc-100 px-4 py-3 dark:border-zinc-800">
            <Download className="h-4 w-4 text-zinc-400" />
            <input
              autoFocus
              value={installSource}
              onChange={(e) => setInstallSource(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && installSource.trim()) void handleInstall(installSource)
              }}
              placeholder={t("pluginsView.installModal.placeholder")}
              className="flex-1 bg-transparent text-[13.5px] text-zinc-900 outline-none placeholder:text-zinc-400 dark:text-zinc-100"
            />
            <button
              type="button"
              onClick={() => setInstallModalOpen(false)}
              className="rounded-lg p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-600 dark:hover:bg-zinc-800 cursor-pointer"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
          <div className="flex items-center justify-between bg-zinc-50/70 px-4 py-2.5 dark:bg-zinc-950/40">
            <span className="text-[11.5px] text-zinc-400">{t("pluginsView.installModal.hint")}</span>
            <Button
              variant="primary"
              size="sm"
              disabled={!installSource.trim() || busyKey !== null}
              onClick={() => void handleInstall(installSource)}
            >
              {busyKey ? t("pluginsView.actions.installing") : t("pluginsView.actions.install")}
            </Button>
          </div>
        </DialogContent>
      </Dialog>

      {/* Spotlight-style Smart Add/Edit MCP Modal */}
      <Dialog open={mcpModalOpen} onOpenChange={setMcpModalOpen}>
        <DialogContent hideClose className="top-[14vh] max-w-lg translate-y-0 overflow-hidden p-0">
          {/* Smart single input */}
          <div className="border-b border-zinc-100 px-4 py-3.5 dark:border-zinc-800">
            <div className="flex items-center justify-between gap-2">
              <DialogTitle className="text-[13.5px]">
                {editingServerName
                  ? t("pluginsView.mcpModal.editTitle", { name: editingServerName })
                  : t("pluginsView.mcpModal.addTitle")}
              </DialogTitle>
              <button
                type="button"
                onClick={() => setMcpModalOpen(false)}
                className="rounded-lg p-1 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-600 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
              <textarea
                autoFocus
                rows={parsedSmart.kind === "json" ? 5 : 2}
                value={smartInput}
                onChange={(e) => setSmartInput(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Escape") setMcpModalOpen(false)
                  if ((e.metaKey || e.ctrlKey) && e.key === "Enter") void handleSaveSmartMcp()
                }}
                placeholder={t("pluginsView.mcpModal.inputPlaceholder")}
                className="mt-2.5 w-full resize-none rounded-xl bg-zinc-50 px-3 py-2.5 font-mono text-[12.5px] text-zinc-900 outline-none ring-1 ring-zinc-200/80 focus:bg-white focus:ring-zinc-400 dark:bg-[#111114] dark:text-zinc-100 dark:ring-white/[0.09] dark:focus:bg-[#141418] dark:focus:ring-blue-500/60"
              />
              {/* Quick Presets Row */}
              <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
                <span className="text-[11px] text-zinc-400">{t("pluginsView.mcpModal.presetsLabel")}</span>
                <button
                  type="button"
                  onClick={() => {
                    setSmartInput("da mcp")
                    setOverrideName("")
                    setOverrideTransport("auto")
                    setMcpFormError(null)
                  }}
                  className={cn(
                    "inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-[11px] transition-colors cursor-pointer",
                    smartInput.trim() === "da mcp"
                      ? "border-blue-300 bg-blue-50 font-medium text-blue-700 dark:border-blue-800 dark:bg-blue-500/16 dark:text-blue-300"
                      : "border-zinc-200/90 bg-zinc-50 text-zinc-600 hover:border-zinc-300 dark:hover:border-white/[0.16] hover:bg-zinc-100 dark:border-zinc-700 dark:bg-zinc-800/70 dark:text-zinc-300 dark:hover:bg-zinc-800",
                  )}
                >
                  <Plug className="h-3 w-3 text-blue-500" />
                  <span className="font-mono">da mcp</span>
                  <span className="text-zinc-400 dark:text-zinc-500">
                    {t("pluginsView.mcpModal.presetDoAnything")}
                  </span>
                </button>
              </div>
              <p className="mt-1.5 text-[11px] text-zinc-400">
                {t("pluginsView.mcpModal.inputHintPrefix")}
                <code className="font-mono">mcpServers</code>
                {t("pluginsView.mcpModal.inputHintSuffix")}
              </p>
              {parsedSmart.summary && (
                <div className="mt-2 flex items-center justify-between text-[11.5px] text-zinc-500">
                  <span>{t("pluginsView.mcpModal.detected", { summary: parsedSmart.summary })}</span>
                  {parsedSmart.kind !== "json" && (
                    <button
                      type="button"
                      onClick={() => setCustomOpen((v) => !v)}
                      className="inline-flex items-center gap-0.5 text-zinc-500 hover:text-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                    >
                      {customOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                      <span>{t("pluginsView.mcpModal.customToggle")}</span>
                    </button>
                  )}
                </div>
              )}
              {customOpen && parsedSmart.kind !== "json" && (
                <div className="mt-2.5 flex flex-wrap items-center gap-2 border-t border-zinc-100 pt-2.5 dark:border-zinc-800">
                  <input
                    value={overrideName}
                    onChange={(e) => setOverrideName(e.target.value)}
                    placeholder={parsedSmart.name || t("pluginsView.mcpModal.namePlaceholder")}
                    className="h-8 flex-1 min-w-[140px] rounded-lg bg-zinc-50 px-2.5 text-[12px] text-zinc-800 outline-none ring-1 ring-zinc-200 focus:ring-zinc-400 dark:bg-zinc-950 dark:text-zinc-100 dark:ring-zinc-700"
                  />
                  <SegmentedControl<"auto" | "stdio" | "streamable_http" | "sse">
                    size="xs"
                    value={overrideTransport}
                    onValueChange={setOverrideTransport}
                    options={[
                      { value: "auto", label: t("pluginsView.mcpModal.transportAuto") },
                      { value: "stdio", label: "stdio" },
                      { value: "streamable_http", label: "HTTP" },
                      { value: "sse", label: "sse" },
                    ]}
                  />
                </div>
              )}
              {mcpFormError && (
                <p className="mt-2 text-[11.5px] text-rose-500">{mcpFormError}</p>
              )}
            </div>

            <div className="flex items-center justify-end gap-2 border-t border-zinc-100 bg-zinc-50/70 px-4 py-2.5 dark:border-zinc-800 dark:bg-zinc-950/40">
              <Button variant="ghost" size="sm" onClick={() => setMcpModalOpen(false)}>
                {t("pluginsView.actions.cancel")}
              </Button>
              <Button
                variant="primary"
                size="sm"
                disabled={parsedSmart.kind === "empty" || mcpBusy === "save"}
                onClick={() => void handleSaveSmartMcp()}
              >
                {mcpBusy === "save" ? t("pluginsView.actions.saving") : t("pluginsView.actions.save")}
              </Button>
            </div>
        </DialogContent>
      </Dialog>
    </div>
  )
}
