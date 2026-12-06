import { Download, Plus, RefreshCw, Search, Sparkles, X } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { PluginsInstalledTab } from "@/components/plugins/PluginsInstalledTab"
import {
  PluginsMarketplaceTab,
  PluginsRegistriesTab,
} from "@/components/plugins/PluginsMarketTabs"
import {
  parseSmartMcpInput,
  PluginsMcpTab,
  SmartMcpModal,
} from "@/components/plugins/PluginsMcpTab"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { cn } from "@/lib/utils"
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
  const [registryError, setRegistryError] = useState<string | null>(null)

  const [installModalOpen, setInstallModalOpen] = useState(false)
  const [installSource, setInstallSource] = useState("")

  const [mcpModalOpen, setMcpModalOpen] = useState(false)
  const [editingServerName, setEditingServerName] = useState<string | null>(null)
  const [smartInput, setSmartInput] = useState("")
  const [customOpen, setCustomOpen] = useState(false)
  const [overrideName, setOverrideName] = useState("")
  const [overrideTransport, setOverrideTransport] = useState<"auto" | "stdio" | "streamable_http" | "sse">("auto")
  const [mcpFormError, setMcpFormError] = useState<string | null>(null)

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

  const servers = mcpGateway?.servers ?? []
  const normalizedQuery = searchQuery.trim().toLowerCase()

  const filteredPlugins = useMemo(() => {
    if (!normalizedQuery) return plugins
    return plugins.filter((p) =>
      [p.id, p.name, p.description || "", p.author || "", ...(p.capabilities || []), ...(p.tools || [])]
        .join(" ")
        .toLowerCase()
        .includes(normalizedQuery),
    )
  }, [normalizedQuery, plugins])

  const filteredMarketplace = useMemo(() => {
    if (!normalizedQuery) return marketplace
    return marketplace.filter((item) =>
      [item.id, item.name, item.description || "", item.author || "", ...(item.capabilities || [])]
        .join(" ")
        .toLowerCase()
        .includes(normalizedQuery),
    )
  }, [marketplace, normalizedQuery])

  const filteredServers = useMemo(() => {
    if (!normalizedQuery) return servers
    return servers.filter((srv) =>
      [srv.name, srv.transport || "", srv.url || "", srv.command || "", ...(srv.args || []), ...(srv.tools || [])]
        .join(" ")
        .toLowerCase()
        .includes(normalizedQuery),
    )
  }, [normalizedQuery, servers])

  const filteredRegistryCatalog = useMemo(() => {
    if (!normalizedQuery) return registryCatalog
    return registryCatalog.filter((item) =>
      [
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
        .includes(normalizedQuery),
    )
  }, [normalizedQuery, registryCatalog])

  const installedPluginIds = useMemo(() => new Set(plugins.map((p) => p.id)), [plugins])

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
    <div className="flex-1 overflow-y-auto bg-[var(--ai4j-surface-1)] px-4 py-5 sm:px-8 sm:py-6">
      <div className="mx-auto max-w-3xl space-y-5">
        {/* Clean single-row header: tabs on left, contextual actions on right */}
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ai4j-border-default)] pb-3">
          <div className="flex max-w-full items-center gap-1 overflow-x-auto rounded-xl bg-[var(--ai4j-surface-2)] p-1">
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
                      ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs"
                      : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <span>{label}</span>
                  <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">{count}</span>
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

        {/* Search Bar */}
        <div className="flex items-center gap-2.5">
          <div className="relative flex-1">
            <Search className="pointer-events-none absolute top-1/2 left-3 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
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
              className="h-9 w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] pr-8 pl-9 text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none"
            />
            {searchQuery && (
              <button
                type="button"
                onClick={() => setSearchQuery("")}
                aria-label={t("pluginsView.search.clearAria")}
                className="absolute top-1/2 right-2.5 -translate-y-1/2 rounded-md p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}
          </div>
          {normalizedQuery && (
            <span className="shrink-0 font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
              {t("pluginsView.search.matchCount", {
                matched: activeFilteredCount,
                total: activeTotalCount,
              })}
            </span>
          )}
        </div>

        {tab === "installed" && (
          <PluginsInstalledTab
            plugins={plugins}
            filteredPlugins={filteredPlugins}
            pluginsDir={pluginsDir}
            searchQuery={searchQuery}
            onClearSearch={() => setSearchQuery("")}
            onToggle={onToggle}
            onUpdate={onUpdate}
            onRemove={onRemove}
          />
        )}

        {tab === "market" && (
          <PluginsMarketplaceTab
            filteredMarketplace={filteredMarketplace}
            normalizedQuery={normalizedQuery}
            searchQuery={searchQuery}
            busyKey={busyKey}
            onClearSearch={() => setSearchQuery("")}
            onInstall={handleInstall}
          />
        )}

        {tab === "registries" && (
          <PluginsRegistriesTab
            registrySources={registrySources}
            filteredRegistryCatalog={filteredRegistryCatalog}
            installedPluginIds={installedPluginIds}
            normalizedQuery={normalizedQuery}
            searchQuery={searchQuery}
            busyKey={busyKey}
            registryBusy={registryBusy}
            registryError={registryError}
            onClearSearch={() => setSearchQuery("")}
            onInstall={handleInstall}
            onAddRegistry={onAddRegistry}
            onRemoveRegistry={onRemoveRegistry}
            onRefreshRegistries={onRefreshRegistries}
            onRegistryAction={handleRegistryAction}
          />
        )}

        {tab === "mcp" && (
          <PluginsMcpTab
            mcpGateway={mcpGateway}
            servers={servers}
            filteredServers={filteredServers}
            searchQuery={searchQuery}
            mcpBusy={mcpBusy}
            snapFetchedAt={snapFetchedAt}
            nowMs={nowMs}
            onClearSearch={() => setSearchQuery("")}
            onChangeMcpMode={onChangeMcpMode}
            onToggleMcp={onToggleMcp}
            onDeleteMcpServer={onDeleteMcpServer}
            onOpenEditMcp={openEditMcpModal}
            onMcpAction={handleMcpAction}
          />
        )}
      </div>

      {/* Spotlight-style Plugin Install Modal */}
      <Dialog open={installModalOpen} onOpenChange={setInstallModalOpen}>
        <DialogContent hideClose placement="top" className="max-w-lg overflow-hidden p-0">
          <DialogTitle className="sr-only">{t("pluginsView.installModal.title")}</DialogTitle>
          <div className="flex items-center gap-2.5 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
            <Download className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
            <input
              autoFocus
              value={installSource}
              onChange={(e) => setInstallSource(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && installSource.trim()) void handleInstall(installSource)
              }}
              placeholder={t("pluginsView.installModal.placeholder")}
              className="flex-1 bg-transparent text-[13.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none"
            />
            <button
              type="button"
              onClick={() => setInstallModalOpen(false)}
              className="rounded-lg p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
          <div className="flex items-center justify-between bg-[var(--ai4j-surface-1)] px-4 py-2.5">
            <span className="text-[11.5px] text-[var(--ai4j-text-dim)]">
              {t("pluginsView.installModal.hint")}
            </span>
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

      <SmartMcpModal
        open={mcpModalOpen}
        onOpenChange={setMcpModalOpen}
        editingServerName={editingServerName}
        smartInput={smartInput}
        onSmartInputChange={setSmartInput}
        parsedSmart={parsedSmart}
        customOpen={customOpen}
        onToggleCustomOpen={() => setCustomOpen((v) => !v)}
        overrideName={overrideName}
        onOverrideNameChange={setOverrideName}
        overrideTransport={overrideTransport}
        onOverrideTransportChange={setOverrideTransport}
        mcpFormError={mcpFormError}
        onClearError={() => setMcpFormError(null)}
        saving={mcpBusy === "save"}
        onSave={handleSaveSmartMcp}
      />
    </div>
  )
}
