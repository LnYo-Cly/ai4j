import { Bot, Clock, Download, Lock, Play, Plus, RefreshCw, Users, WifiOff, Wrench } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type {
  A2aExpertGrantRecord,
  A2aExpertServiceRecord,
  A2aRevokeGrantResponse,
  CreateA2aGrantRequest,
  PublishA2aServiceRequest,
} from "@/api/a2aDirectoryClient"
import type { DesktopDaemonClient } from "@/api/client"
import { createScheduleAutomationClientFromDaemon } from "@/api/scheduleAutomationClient"
import { ExpertSharePanel } from "@/components/a2a/ExpertSharePanel"
import { useLiveA2aExpertDirectory } from "@/components/a2a/useLiveA2aExpertDirectory"
import { CreateScheduleModal } from "@/components/control-plane/CreateScheduleModal"
import { CrossChannelEscalationPanel } from "@/components/control-plane/CrossChannelEscalationPanel"
import { ScheduleProposalCard } from "@/components/control-plane/ScheduleProposalCard"
import { ListRow, ModalCloseButton, PillTabBar, ROW_ICON_CLS, SearchBox, SectionList } from "@/components/modals/modalFormPrimitives"
import { PluginsInstalledTab } from "@/components/plugins/PluginsInstalledTab"
import { PluginsMarketplaceTab, PluginsRegistriesTab } from "@/components/plugins/PluginsMarketTabs"
import { parseSmartMcpInput, PluginsMcpTab, SmartMcpModal } from "@/components/plugins/PluginsMcpTab"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { StructuredEmptyState } from "@/components/ui/empty-state"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { HarnessOverview, MarketplaceItem, McpGatewayServerItem, McpGatewaySnapshot, PluginCatalogItem, PluginItem, PluginRegistrySource, SkillItem } from "@/types"

export type CapabilitiesTabId = "plugins" | "mcp" | "automation" | "identities"
type PluginsSubTab = "installed" | "market" | "registries" | "skills"
export interface PluginsViewProps {
  client?: DesktopDaemonClient; connected?: boolean; permissionDenied?: boolean
  onReconnect?: () => void; onRequestPermission?: () => void
  plugins: PluginItem[]; marketplace: MarketplaceItem[]; pluginsDir: string
  skills?: SkillItem[]; harnessOverview?: HarnessOverview | null; mcpGateway?: McpGatewaySnapshot | null
  registrySources?: PluginRegistrySource[]; registryCatalog?: PluginCatalogItem[]; initialTab?: CapabilitiesTabId
  onAddRegistry?: (url: string, name?: string) => Promise<void>; onRemoveRegistry?: (id: string) => Promise<void>
  onRefreshRegistries?: (id?: string) => Promise<void>; onRefreshHarnessOverview?: () => Promise<void>
  onToggle: (id: string, enabled: boolean) => Promise<void>; onInstall: (source: string) => Promise<void>
  onUpdate: (id: string) => Promise<void>; onRemove: (id: string) => Promise<void>; onReload: () => Promise<void>
  onToggleMcp?: (server: string, enabled: boolean) => Promise<void>; onResetMcpGateway?: () => Promise<void>
  onChangeMcpMode?: (mode: "gateway" | "eager") => Promise<void>
  onSaveMcpServer?: (payload: { name?: string; type?: "stdio" | "sse" | "streamable_http"; url?: string; command?: string; args?: string[]; enabled?: boolean; json?: string }) => Promise<void>
  onDeleteMcpServer?: (server: string) => Promise<void>; onRefreshMcpGateway?: () => Promise<void>
  onDispatchPrompt?: (prompt: string) => void; onEnterCreatorMode: () => void; onToast?: (msg: string) => void
  expertServices?: A2aExpertServiceRecord[]
  expertGrantsByService?: Record<string, A2aExpertGrantRecord[]>
  onPublishExpertService?: (req: PublishA2aServiceRequest) => Promise<void>
  onPauseExpertService?: (serviceId: string) => Promise<void>
  onOfflineExpertService?: (serviceId: string) => Promise<void>
  onResumeExpertService?: (serviceId: string) => Promise<void>
  onCreateExpertGrant?: (serviceId: string, req: CreateA2aGrantRequest) => Promise<void>
  onRevokeExpertGrant?: (serviceId: string, grantId: string, reason?: string) => Promise<A2aRevokeGrantResponse | void>
}

const EMPTY_MCP = { open: false, editing: null as string | null, input: "", customOpen: false, overrideName: "", overrideTransport: "auto" as "auto" | "stdio" | "streamable_http" | "sse", error: null as string | null }
const SEARCH_KEY = { mcp: "pluginsView.search.mcpPlaceholder", automation: "capabilities.automationSearchPlaceholder", identities: "capabilities.identitiesSearchPlaceholder", market: "pluginsView.search.marketPlaceholder", registries: "pluginsView.search.registriesPlaceholder", installed: "pluginsView.search.installedPlaceholder", skills: "pluginsView.search.installedPlaceholder" } as const

export function PluginsView(props: PluginsViewProps) {
  const { client, connected = true, permissionDenied = false, onReconnect, onRequestPermission, plugins, marketplace, pluginsDir, skills = [], harnessOverview = null, mcpGateway, registrySources = [], registryCatalog = [], initialTab = "plugins", onAddRegistry, onRemoveRegistry, onRefreshRegistries, onRefreshHarnessOverview, onToggle, onInstall, onUpdate, onRemove, onReload, onToggleMcp, onResetMcpGateway, onChangeMcpMode, onSaveMcpServer, onDeleteMcpServer, onRefreshMcpGateway, onDispatchPrompt, onEnterCreatorMode, onToast, expertServices, expertGrantsByService, onPublishExpertService, onPauseExpertService, onOfflineExpertService, onResumeExpertService, onCreateExpertGrant, onRevokeExpertGrant } = props
  const { t } = useTranslation()
  const [tab, setTab] = useState<CapabilitiesTabId>(initialTab)
  useEffect(() => { setTab(initialTab) }, [initialTab])
  const liveA2a = useLiveA2aExpertDirectory(tab === "identities", expertServices !== undefined)
  const [pluginsSub, setPluginsSub] = useState<PluginsSubTab>("installed")
  const [searchQuery, setSearchQuery] = useState("")
  const [busy, setBusy] = useState({ main: null as string | null, mcp: null as string | null, reg: null as string | null })
  const [registryError, setRegistryError] = useState<string | null>(null)
  const [install, setInstall] = useState({ open: false, source: "" })
  const [mcpForm, setMcpForm] = useState(EMPTY_MCP)
  const [schedModalOpen, setSchedModalOpen] = useState(false)
  const automationClient = useMemo(() => createScheduleAutomationClientFromDaemon(client), [client])
  const [clock, setClock] = useState(() => ({ fetchedAt: Date.now(), now: Date.now() }))
  const servers = mcpGateway?.servers ?? []
  const schedules = harnessOverview?.schedules ?? []
  const blueprints = harnessOverview?.agentBlueprints ?? []
  const squads = harnessOverview?.squadRuns ?? []
  const ambient = harnessOverview?.ambient ?? null

  useEffect(() => {
    const ts = Date.now()
    setClock({ fetchedAt: ts, now: ts })
  }, [mcpGateway])

  const hasActiveCircuit = Boolean(mcpGateway?.servers?.some((s) => s.circuitOpen && (s.retryAfterMs ?? 0) > 0))
  useEffect(() => {
    if (tab !== "mcp" || !hasActiveCircuit) return
    const timer = window.setInterval(() => {
      const nextNow = Date.now()
      setClock((p) => ({ ...p, now: nextNow }))
      if (mcpGateway?.servers?.every((s) => !s.circuitOpen || (s.retryAfterMs ?? 0) <= nextNow - clock.fetchedAt) && onRefreshMcpGateway) {
        window.clearInterval(timer)
        void onRefreshMcpGateway()
      }
    }, 1000)
    return () => window.clearInterval(timer)
  }, [tab, hasActiveCircuit, clock.fetchedAt, mcpGateway, onRefreshMcpGateway])

  const parsedSmart = parseSmartMcpInput(mcpForm.input, t)
  const q = searchQuery.trim().toLowerCase()
  const filtered = useMemo(() => {
    const has = (parts: Array<string | undefined | null>) => !q || parts.filter(Boolean).join(" ").toLowerCase().includes(q)
    return {
      plugins: plugins.filter((p) => has([p.id, p.name, p.description, p.author, ...(p.capabilities || []), ...(p.tools || [])])),
      marketplace: marketplace.filter((i) => has([i.id, i.name, i.description, i.author, ...(i.capabilities || [])])),
      registryCatalog: registryCatalog.filter((i) => has([i.id, i.name, i.description, i.author, i.registryName, ...(i.tags || []), ...(i.capabilities || [])])),
      skills: skills.filter((s) => has([s.name, s.description, s.source])),
      servers: servers.filter((s) => has([s.name, s.transport, s.url, s.command, ...(s.args || []), ...(s.tools || [])])),
      schedules: schedules.filter((s) => has([s.name, s.mode, s.cronExpression, s.lastRunSummary])),
      blueprints: blueprints.filter((b) => has([b.name, b.description, ...(b.capabilities || [])])),
      squads: squads.filter((sq) => has([sq.objective, sq.squadRunId, sq.leaderId, ...(sq.memberIds || [])])),
    }
  }, [q, plugins, marketplace, registryCatalog, skills, servers, schedules, blueprints, squads])
  const installedIds = useMemo(() => new Set(plugins.map((p) => p.id)), [plugins])
  const patchMcp = (p: Partial<typeof EMPTY_MCP>) => setMcpForm((prev) => ({ ...prev, ...p }))
  const runBusy = async (slot: keyof typeof busy, key: string, fn: () => Promise<void>, onErr?: (msg: string) => void) => {
    setBusy((p) => ({ ...p, [slot]: key }))
    try { await fn() } catch (e) {
      if (onErr) onErr(e instanceof Error ? e.message : String(e))
      else throw e
    } finally { setBusy((p) => ({ ...p, [slot]: null })) }
  }
  const handleInstall = (source: string) => source.trim() ? runBusy("main", source.trim(), async () => {
    await onInstall(source.trim())
    setInstall({ open: false, source: "" })
  }) : Promise.resolve()
  const handleMcpAction = (key: string, fn: () => Promise<void>) => runBusy("mcp", key, fn)
  const handleRegistryAction = (key: string, fn: () => Promise<void>) => {
    setRegistryError(null)
    return runBusy("reg", key, fn, setRegistryError)
  }
  const runHarness = (key: string, fn: () => Promise<void>, toastKey?: string) => runBusy("main", key, async () => {
    await fn()
    await onRefreshHarnessOverview?.()
    if (toastKey) onToast?.(t(toastKey))
  }, (m) => onToast?.(m))
  const handleSaveSmartMcp = async () => {
    if (!onSaveMcpServer) return
    patchMcp({ error: null })
    if (parsedSmart.kind === "empty") return patchMcp({ error: t("pluginsView.mcpModal.errorEmpty") })
    await runBusy("mcp", "save", async () => {
      if (parsedSmart.kind === "json") {
        JSON.parse(parsedSmart.json || "")
        await onSaveMcpServer({ json: parsedSmart.json, enabled: true })
      } else {
        const name = (mcpForm.overrideName.trim() || parsedSmart.name).trim()
        if (!name) return patchMcp({ error: t("pluginsView.mcpModal.errorNameRequired") })
        const type = mcpForm.overrideTransport === "auto" ? parsedSmart.type : mcpForm.overrideTransport
        await onSaveMcpServer({ name, type, url: type === "stdio" ? undefined : parsedSmart.url || mcpForm.input.trim(), command: type === "stdio" ? parsedSmart.command : undefined, args: type === "stdio" ? parsedSmart.args : undefined, enabled: true })
      }
      setMcpForm(EMPTY_MCP)
    }, (error) => patchMcp({ error }))
  }
  const openEditMcp = (srv: McpGatewayServerItem) => setMcpForm({
    open: true, editing: srv.name, customOpen: true, overrideName: srv.name, error: null,
    input: srv.url || (srv.command ? `${srv.command}${srv.args?.length ? ` ${srv.args.join(" ")}` : ""}` : ""),
    overrideTransport: srv.transport === "sse" || srv.transport === "streamable_http" ? srv.transport : "stdio",
  })

  return (
    <div data-testid="capabilities-view" className="flex-1 overflow-y-auto bg-[var(--ai4j-surface-0)] px-5 py-6 sm:px-8 sm:py-7">
      <div className="mx-auto max-w-4xl space-y-4">
        <div data-testid="capabilities-header-row" className="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] pb-3">
          <PillTabBar variant="flat" role="tablist" testIdPrefix="capabilities-tab-" value={tab} onChange={setTab} btnCls="px-2.5 py-1.5 text-[14px]" activeCls="bg-[var(--ai4j-alpha-subtle)] font-semibold text-[var(--ai4j-text-primary)]" items={[
            { id: "plugins", label: t("capabilities.tabPlugins"), count: plugins.length + skills.length }, { id: "mcp", label: t("capabilities.tabMcp"), count: servers.length },
            { id: "automation", label: t("capabilities.tabAutomation"), count: schedules.length }, { id: "identities", label: t("capabilities.tabIdentities"), count: blueprints.length + squads.length },
          ]} />
          <div className="flex items-center gap-2">
            {tab === "mcp" && <>
              <Button variant="ghost" size="sm" disabled={busy.mcp !== null} onClick={() => onResetMcpGateway && void handleMcpAction("reset", onResetMcpGateway)}><RefreshCw className={cn("h-3.5 w-3.5", busy.mcp === "reset" && "animate-spin")} /><span>{t("pluginsView.actions.reconnect")}</span></Button>
              <Button variant="outline" size="sm" onClick={() => setMcpForm({ ...EMPTY_MCP, open: true })}><Plus className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.addServer")}</span></Button>
            </>}
            {tab === "plugins" && <>
              <Button variant="ghost" size="sm" onClick={() => void onReload()}><RefreshCw className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.refresh")}</span></Button>
              <Button variant="outline" size="sm" onClick={() => setInstall((p) => ({ ...p, open: true }))}><Download className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.install")}</span></Button>
            </>}
            {tab === "automation" && client && <Button variant="outline" size="sm" data-testid="capabilities-new-schedule-btn" onClick={() => setSchedModalOpen(true)}><Plus className="h-3.5 w-3.5" /><span>{t("capabilities.newSchedule")}</span></Button>}
            {tab === "identities" && onDispatchPrompt && <Button variant="outline" size="sm" onClick={() => onDispatchPrompt(t("capabilities.newIdentityPrompt"))}><Plus className="h-3.5 w-3.5" /><span>{t("capabilities.newIdentity")}</span></Button>}
            <Button variant="default" size="sm" className="rounded-full px-3" data-testid="capabilities-creator-mode-btn" onClick={onEnterCreatorMode}><Plus className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.creatorMode")}</span></Button>
          </div>
        </div>
        <div data-testid="capabilities-filter-row" className="flex flex-wrap items-center justify-between gap-2.5">
          {tab === "plugins" ? (
            <div className="flex flex-wrap items-center gap-2">
              <PillTabBar variant="flat" testIdPrefix="plugins-subtab-" value={pluginsSub} onChange={setPluginsSub} btnCls="px-2.5 py-1 text-xs" items={[
                { id: "installed", label: t("capabilities.subInstalled"), count: plugins.length }, { id: "skills", label: t("capabilities.subSkills"), count: skills.length },
                { id: "market", label: t("capabilities.subMarket"), count: marketplace.length }, { id: "registries", label: t("capabilities.subRegistries"), count: registryCatalog.length },
              ]} />
              {pluginsSub === "registries" && onRefreshRegistries && (
                <Button variant="ghost" size="sm" disabled={busy.reg !== null} onClick={() => void handleRegistryAction("refresh-all", () => onRefreshRegistries())}>
                  <RefreshCw className={cn("h-3.5 w-3.5", busy.reg === "refresh-all" && "animate-spin")} /><span>{t("pluginsView.registries.refreshAll")}</span>
                </Button>
              )}
            </div>
          ) : tab === "mcp" ? (
            <div className="flex flex-wrap items-center gap-3 text-xs text-[var(--ai4j-text-muted)]">
              <span>{t("pluginsView.mcp.enabledSummary", { enabled: mcpGateway?.enabledCount ?? 0, total: servers.length })}</span>
              <span>{t("pluginsView.mcp.connectedSummary", { count: mcpGateway?.connectedCount ?? 0 })}</span>
              {(mcpGateway?.reuseHits ?? 0) > 0 && <span>{t("pluginsView.mcp.reuseHits", { count: mcpGateway?.reuseHits ?? 0 })}</span>}
              <SegmentedControl<"gateway" | "eager"> size="xs" disabled={busy.mcp !== null} value={mcpGateway?.toolMode === "eager" ? "eager" : "gateway"}
                onValueChange={(mode) => { if (onChangeMcpMode) void handleMcpAction(`mode:${mode}`, () => onChangeMcpMode(mode)) }}
                options={[{ value: "gateway", label: t("pluginsView.mcp.modeGateway") }, { value: "eager", label: t("pluginsView.mcp.modeEager") }]} />
            </div>
          ) : (
            <div className="flex items-center gap-2 text-xs font-medium text-[var(--ai4j-text-muted)]">
              <span>{t(tab === "automation" ? "capabilities.schedulesTitle" : "capabilities.identitiesTitle")}</span>
              <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{tab === "automation" ? filtered.schedules.length : filtered.blueprints.length}</span>
            </div>
          )}
          <SearchBox variant="compact" value={searchQuery} onChange={setSearchQuery} placeholder={t(SEARCH_KEY[tab === "plugins" ? pluginsSub : tab])} clearAriaLabel={t("pluginsView.search.clearAria")} className="w-full sm:ml-auto sm:w-64" />
        </div>
        {!connected ? (
          <StructuredEmptyState
            kind="disconnected"
            testId="capabilities-empty-disconnected"
            icon={<WifiOff className="h-5 w-5" />}
            title={t("capabilities.emptyDisconnectedTitle")}
            description={t("capabilities.emptyDisconnectedDesc")}
            className="rounded-xl border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-alpha-subtle)]"
            primaryAction={<Button variant="primary" size="sm" data-testid="capabilities-empty-reconnect-btn" onClick={() => (onReconnect ? onReconnect() : void onReload())}>{t("capabilities.emptyDisconnectedCta")}</Button>}
          />
        ) : permissionDenied ? (
          <StructuredEmptyState
            kind="no-permission"
            testId="capabilities-empty-no-permission"
            icon={<Lock className="h-5 w-5" />}
            title={t("capabilities.emptyNoPermTitle")}
            description={t("capabilities.emptyNoPermDesc")}
            className="rounded-xl border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-alpha-subtle)]"
            primaryAction={<Button variant="primary" size="sm" data-testid="capabilities-empty-request-access-btn" onClick={() => (onRequestPermission ? onRequestPermission() : onToast?.(t("capabilities.emptyNoPermToast")))}>{t("capabilities.emptyNoPermCta")}</Button>}
          />
        ) : (
        <>
        {tab === "plugins" && pluginsSub === "installed" && <PluginsInstalledTab plugins={plugins} filteredPlugins={filtered.plugins} pluginsDir={pluginsDir} searchQuery={searchQuery} onClearSearch={() => setSearchQuery("")} onBrowseMarket={() => setPluginsSub("market")} onOpenInstall={() => setInstall({ open: true, source: "" })} onToggle={onToggle} onUpdate={onUpdate} onRemove={onRemove} />}
        {tab === "plugins" && pluginsSub === "skills" && (
          <SectionList
            variant="flat"
            count={filtered.skills.length}
            emptyIcon={<Wrench className="h-5 w-5" />}
            emptyText={t("capabilities.skillsEmpty")}
            emptyDescription={t("capabilities.emptySkillsDesc")}
            emptyTestId="capabilities-empty-skills"
            emptyAction={q ? <Button variant="primary" size="sm" onClick={() => setSearchQuery("")}>{t("pluginsView.search.clearFilter")}</Button> : <Button variant="primary" size="sm" onClick={onEnterCreatorMode}><Plus className="h-3.5 w-3.5" /><span>{t("capabilities.emptySkillsCta")}</span></Button>}
          >
            {filtered.skills.map((sk) => (
              <ListRow
                key={sk.name}
                className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                leading={<div className={ROW_ICON_CLS}><Wrench className="h-4 w-4" /></div>}
                title={<><span className="font-mono text-[14px] font-medium text-[var(--ai4j-text-primary)]">/{sk.name}</span>{sk.source && <Badge variant="outline">{sk.source}</Badge>}</>}
                sub={sk.description && <p className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{sk.description}</p>}
              />
            ))}
          </SectionList>
        )}
        {tab === "plugins" && pluginsSub === "market" && <PluginsMarketplaceTab filteredMarketplace={filtered.marketplace} normalizedQuery={q} searchQuery={searchQuery} busyKey={busy.main} onClearSearch={() => setSearchQuery("")} onRefresh={() => void onReload()} onInstall={handleInstall} />}
        {tab === "plugins" && pluginsSub === "registries" && <PluginsRegistriesTab registrySources={registrySources} filteredRegistryCatalog={filtered.registryCatalog} installedPluginIds={installedIds} normalizedQuery={q} searchQuery={searchQuery} busyKey={busy.main} registryBusy={busy.reg} registryError={registryError} onClearSearch={() => setSearchQuery("")} onInstall={handleInstall} onAddRegistry={onAddRegistry} onRemoveRegistry={onRemoveRegistry} onRefreshRegistries={onRefreshRegistries} onRegistryAction={handleRegistryAction} />}
        {tab === "mcp" && <PluginsMcpTab hideToolbar mcpGateway={mcpGateway} servers={servers} filteredServers={filtered.servers} searchQuery={searchQuery} mcpBusy={busy.mcp} snapFetchedAt={clock.fetchedAt} nowMs={clock.now} onClearSearch={() => setSearchQuery("")} onOpenAddServer={() => setMcpForm({ ...EMPTY_MCP, open: true })} onChangeMcpMode={onChangeMcpMode} onToggleMcp={onToggleMcp} onDeleteMcpServer={onDeleteMcpServer} onOpenEditMcp={openEditMcp} onMcpAction={handleMcpAction} />}
        {tab === "automation" && (
          <div data-testid="capabilities-automation-panel" className="space-y-4">
            <div className={filtered.schedules.length > 0 ? "" : "space-y-4"}>
              <div className={cn("border-t border-[var(--ai4j-border-subtle)]", filtered.schedules.length === 0 && "border-b")}>
                <ListRow
                  className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                  leading={<div className={ROW_ICON_CLS}><Clock className="h-4 w-4" /></div>}
                  title={<><span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{t("capabilities.patrolTitle")}</span>{ambient?.quietHours?.enabled && <Badge variant="outline">{t("capabilities.patrolQuietHours")} {ambient.quietHours.startHour ?? 22}:00–{ambient.quietHours.endHour ?? 8}:00</Badge>}</>}
                  sub={<p className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{t("capabilities.patrolDesc")}</p>}
                  right={client && <>
                    <Button variant="outline" size="sm" disabled={busy.main === "patrol-tick"} onClick={() => void runHarness("patrol-tick", async () => { await client.triggerAmbientTick() }, "capabilities.patrolTickToast")}><Play className="h-3 w-3" /><span>{t("capabilities.patrolTickNow")}</span></Button>
                    <Switch checked={Boolean(ambient?.enabled)} aria-label={t("capabilities.patrolEnabled")} onCheckedChange={(enabled) => void runHarness("patrol-toggle", async () => { await client.updateAmbientConfig({ enabled }) }, "capabilities.scheduleToggleToast")} />
                  </>}
                />
              </div>
              <SectionList
                variant="flat"
                count={filtered.schedules.length}
                emptyIcon={<Clock className="h-5 w-5" />}
                emptyText={t("capabilities.schedulesEmpty")}
                emptyDescription={t("capabilities.emptySchedulesDesc")}
                emptyTestId="capabilities-empty-schedules"
                emptyAction={q ? <Button variant="primary" size="sm" onClick={() => setSearchQuery("")}>{t("pluginsView.search.clearFilter")}</Button> : client ? <Button variant="primary" size="sm" onClick={() => setSchedModalOpen(true)}><Plus className="h-3.5 w-3.5" /><span>{t("capabilities.newSchedule")}</span></Button> : undefined}
              >
                {filtered.schedules.map((s) => (
                  <ListRow
                    key={s.scheduleId}
                    className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                    leading={<div className={ROW_ICON_CLS}><Clock className="h-4 w-4" /></div>}
                    title={<><span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{s.name}</span><Badge variant={s.mode === "REMEDIATE" ? "amber" : "blue"}>{s.mode}</Badge><span className="font-mono text-xs text-[var(--ai4j-text-dim)]">{s.cronExpression || "interval:1800"}</span></>}
                    sub={s.lastRunSummary && <p className="mt-0.5 truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{s.lastRunSummary}</p>}
                    right={client && <>
                      <Button variant="outline" size="sm" disabled={busy.main === `run-${s.scheduleId}`} onClick={() => void runHarness(`run-${s.scheduleId}`, async () => { await client.triggerHarnessSchedule(s.scheduleId) }, "capabilities.scheduleRunToast")}><Play className="h-3 w-3" /><span>{t("capabilities.scheduleRunNow")}</span></Button>
                      <Switch checked={Boolean(s.enabled)} aria-label={s.name} onCheckedChange={(checked) => void runHarness(`tog-${s.scheduleId}`, async () => { await client.toggleHarnessSchedule(s.scheduleId, checked) }, "capabilities.scheduleToggleToast")} />
                    </>}
                  />
                ))}
              </SectionList>
            </div>
            <ScheduleProposalCard
              automationClient={automationClient}
              availableHostIds={(harnessOverview?.fleetNodes ?? [])
                .filter((n) => !n.status || n.status.toUpperCase() === "ONLINE")
                .map((n) => n.nodeId)
                .filter(Boolean)}
              defaultProjectId={harnessOverview?.scopeKey}
              busy={busy.main === "sched-create"}
              onEnableProposal={client ? async (proposal) => {
                await runHarness("sched-create", async () => {
                  await client.createHarnessSchedule({
                    name: proposal.name,
                    mode: "DETECT",
                    cronExpression: proposal.cronExpression,
                    description: proposal.originalIntent,
                    checkCommand: proposal.checkCommand,
                    targetNodeId: proposal.canRun && proposal.assignedHostId !== "UNASSIGNED_HOST" ? proposal.assignedHostId : undefined,
                    enabled: proposal.canRun,
                  })
                }, "capabilities.scheduleCreatedToast")
              } : undefined}
            />
            <CrossChannelEscalationPanel
              automationClient={automationClient}
              quietNow={Boolean(ambient?.quietNow)}
              schedules={schedules.map((s) => ({ scheduleId: s.scheduleId, name: s.name, enabled: s.enabled }))}
              onOpenDeepLink={(link) => onToast?.(`${t("harness.system.deepLinkOpenedToast")}：${link}`)}
              onLifecycleApplied={async () => { await onRefreshHarnessOverview?.() }}
              onToast={onToast}
            />
          </div>
        )}
        {tab === "identities" && (
          <div data-testid="capabilities-identities-panel" className="space-y-4">
            <SectionList
              variant="flat"
              count={filtered.blueprints.length}
              emptyIcon={<Bot className="h-5 w-5" />}
              emptyText={t("capabilities.identitiesEmpty")}
              emptyDescription={t("capabilities.emptyIdentitiesDesc")}
              emptyTestId="capabilities-empty-identities"
              emptyAction={q ? <Button variant="primary" size="sm" onClick={() => setSearchQuery("")}>{t("pluginsView.search.clearFilter")}</Button> : onDispatchPrompt ? <Button variant="primary" size="sm" onClick={() => onDispatchPrompt(t("capabilities.newIdentityPrompt"))}><Plus className="h-3.5 w-3.5" /><span>{t("capabilities.newIdentity")}</span></Button> : undefined}
            >
              {filtered.blueprints.map((bp) => (
                <ListRow
                  key={bp.name}
                  className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                  leading={<div className={ROW_ICON_CLS}><Bot className="h-4 w-4" /></div>}
                  title={<><span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{bp.name}</span><span className="font-mono text-xs text-[var(--ai4j-text-dim)]">v{bp.version}</span>{(bp.capabilities || []).slice(0, 3).map((cap) => <Badge key={cap} variant="outline">{cap.replace(/^runtime:/i, "")}</Badge>)}</>}
                  sub={bp.description && <p className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{bp.description}</p>}
                  right={onDispatchPrompt && <Button variant="outline" size="sm" onClick={() => onDispatchPrompt(t("capabilities.dispatchIdentityPrompt", { name: bp.name }))}><Play className="h-3 w-3" /><span>{t("capabilities.dispatchIdentity")}</span></Button>}
                />
              ))}
            </SectionList>
            {filtered.squads.length > 0 && (
              <SectionList variant="flat" title={t("capabilities.squadsTitle")} count={filtered.squads.length} emptyText="">
                {filtered.squads.map((sq) => (
                  <ListRow
                    key={sq.squadRunId}
                    className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                    leading={<div className={ROW_ICON_CLS}><Users className="h-4 w-4" /></div>}
                    title={<span className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{sq.objective}</span>}
                    sub={<p className="mt-0.5 truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{[sq.leaderId, ...(sq.memberIds || [])].filter(Boolean).join(" / ")}</p>}
                  />
                ))}
              </SectionList>
            )}
            <ExpertSharePanel
              services={expertServices ?? liveA2a.services}
              grantsByService={expertGrantsByService ?? liveA2a.grantsByService}
              busyAction={busy.main ?? liveA2a.busyAction}
              invocationBanner={liveA2a.banner}
              onPublishService={onPublishExpertService ?? liveA2a.publishService}
              onPauseService={onPauseExpertService ?? liveA2a.pauseService}
              onOfflineService={onOfflineExpertService ?? liveA2a.offlineService}
              onResumeService={onResumeExpertService ?? liveA2a.resumeService}
              onCreateGrant={onCreateExpertGrant ?? liveA2a.createGrant}
              onRevokeGrant={onRevokeExpertGrant ?? liveA2a.revokeGrant}
              onInvokeService={liveA2a.invokeFrozenService}
              onQueryRemoteStatus={liveA2a.queryRemoteStatus}
              onCancelInvocation={liveA2a.cancelInvocation}
            />
          </div>
        )}
        </>
        )}
      </div>
      <Dialog open={install.open} onOpenChange={(open) => setInstall((p) => ({ ...p, open }))}>
        <DialogContent hideClose placement="top" className="max-w-lg overflow-hidden p-0">
          <DialogTitle className="sr-only">{t("pluginsView.installModal.title")}</DialogTitle>
          <div className="flex items-center gap-2.5 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
            <Download className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
            <input autoFocus value={install.source} onChange={(e) => setInstall((p) => ({ ...p, source: e.target.value }))} onKeyDown={(e) => { if (e.key === "Enter" && install.source.trim()) void handleInstall(install.source) }} placeholder={t("pluginsView.installModal.placeholder")} className="flex-1 bg-transparent text-[14px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none" />
            <ModalCloseButton ariaLabel={t("common.close")} onClick={() => setInstall((p) => ({ ...p, open: false }))} />
          </div>
          <div className="flex items-center justify-between bg-[var(--ai4j-surface-1)] px-4 py-2.5">
            <span className="text-xs text-[var(--ai4j-text-dim)]">{t("pluginsView.installModal.hint")}</span>
            <Button variant="primary" size="sm" disabled={!install.source.trim() || busy.main !== null} onClick={() => void handleInstall(install.source)}>{t(busy.main ? "pluginsView.actions.installing" : "pluginsView.actions.install")}</Button>
          </div>
        </DialogContent>
      </Dialog>
      {client && (
        <CreateScheduleModal
          open={schedModalOpen}
          onOpenChange={setSchedModalOpen}
          automationClient={automationClient}
          ctx={{
            overview: harnessOverview,
            activeNodeId: "local",
            client,
            busyAction: busy.main,
            runAction: (key, fn, toastMsg) =>
              runBusy("main", key, async () => {
                await fn()
                await onRefreshHarnessOverview?.()
                if (toastMsg) onToast?.(toastMsg)
              }, (m) => onToast?.(m)),
            onNavigate: () => {},
            onSwitchNode: () => {},
            onOpenNodeModal: () => {},
            onOpenRuntimeModal: () => {},
            onSwitchToHarnessChat: (prompt) => { if (prompt) onDispatchPrompt?.(prompt) },
            onToast: (msg) => onToast?.(msg),
          }}
        />
      )}
      <SmartMcpModal open={mcpForm.open} onOpenChange={(open) => patchMcp({ open })} editingServerName={mcpForm.editing} smartInput={mcpForm.input} onSmartInputChange={(input) => patchMcp({ input })} parsedSmart={parsedSmart} customOpen={mcpForm.customOpen} onToggleCustomOpen={() => patchMcp({ customOpen: !mcpForm.customOpen })} overrideName={mcpForm.overrideName} onOverrideNameChange={(overrideName) => patchMcp({ overrideName })} overrideTransport={mcpForm.overrideTransport} onOverrideTransportChange={(overrideTransport) => patchMcp({ overrideTransport })} mcpFormError={mcpForm.error} onClearError={() => patchMcp({ error: null })} saving={busy.mcp === "save"} onSave={handleSaveSmartMcp} />
    </div>
  )
}
