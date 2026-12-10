import { Bot, Clock, Download, Play, Plus, RefreshCw, Search, Sparkles, Users, X } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { PluginsInstalledTab } from "@/components/plugins/PluginsInstalledTab"
import { PluginsMarketplaceTab, PluginsRegistriesTab } from "@/components/plugins/PluginsMarketTabs"
import { parseSmartMcpInput, PluginsMcpTab, SmartMcpModal } from "@/components/plugins/PluginsMcpTab"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type {
  HarnessOverview, MarketplaceItem, McpGatewayServerItem, McpGatewaySnapshot,
  PluginCatalogItem, PluginItem, PluginRegistrySource, SkillItem,
} from "@/types"

export type CapabilitiesTabId = "plugins" | "mcp" | "automation" | "identities"
type PluginsSubTab = "installed" | "market" | "registries" | "skills"

export interface PluginsViewProps {
  client?: DesktopDaemonClient
  plugins: PluginItem[]
  marketplace: MarketplaceItem[]
  pluginsDir: string
  skills?: SkillItem[]
  harnessOverview?: HarnessOverview | null
  mcpGateway?: McpGatewaySnapshot | null
  registrySources?: PluginRegistrySource[]
  registryCatalog?: PluginCatalogItem[]
  initialTab?: CapabilitiesTabId
  onAddRegistry?: (url: string, name?: string) => Promise<void>
  onRemoveRegistry?: (id: string) => Promise<void>
  onRefreshRegistries?: (id?: string) => Promise<void>
  onRefreshHarnessOverview?: () => Promise<void>
  onToggle: (id: string, enabled: boolean) => Promise<void>
  onInstall: (source: string) => Promise<void>
  onUpdate: (id: string) => Promise<void>
  onRemove: (id: string) => Promise<void>
  onReload: () => Promise<void>
  onToggleMcp?: (server: string, enabled: boolean) => Promise<void>
  onResetMcpGateway?: () => Promise<void>
  onChangeMcpMode?: (mode: "gateway" | "eager") => Promise<void>
  onSaveMcpServer?: (payload: { name?: string; type?: "stdio" | "sse" | "streamable_http"; url?: string; command?: string; args?: string[]; enabled?: boolean; json?: string }) => Promise<void>
  onDeleteMcpServer?: (server: string) => Promise<void>
  onRefreshMcpGateway?: () => Promise<void>
  onDispatchPrompt?: (prompt: string) => void
  onEnterCreatorMode: () => void
  onToast?: (msg: string) => void
}

interface McpFormState {
  open: boolean; editing: string | null; input: string; customOpen: boolean
  overrideName: string; overrideTransport: "auto" | "stdio" | "streamable_http" | "sse"; error: string | null
}
const EMPTY_MCP: McpFormState = { open: false, editing: null, input: "", customOpen: false, overrideName: "", overrideTransport: "auto", error: null }
const EMPTY_SCHED = { open: false, name: "", mode: "DETECT" as "DETECT" | "REMEDIATE", cron: "interval:1800", detail: "" }
const LIST_CARD_CLS = "divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
const EMPTY_CARD_CLS = "rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-10 text-center text-[12.5px] text-[var(--ai4j-text-muted)]"

export function PluginsView({
  client, plugins, marketplace, pluginsDir, skills = [], harnessOverview = null, mcpGateway,
  registrySources = [], registryCatalog = [], initialTab = "plugins",
  onAddRegistry, onRemoveRegistry, onRefreshRegistries, onRefreshHarnessOverview,
  onToggle, onInstall, onUpdate, onRemove, onReload,
  onToggleMcp, onResetMcpGateway, onChangeMcpMode, onSaveMcpServer, onDeleteMcpServer, onRefreshMcpGateway,
  onDispatchPrompt, onEnterCreatorMode, onToast,
}: PluginsViewProps) {
  const { t } = useTranslation()
  const [tab, setTab] = useState<CapabilitiesTabId>(initialTab)
  const [pluginsSub, setPluginsSub] = useState<PluginsSubTab>("installed")
  const [searchQuery, setSearchQuery] = useState("")
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [mcpBusy, setMcpBusy] = useState<string | null>(null)
  const [registryBusy, setRegistryBusy] = useState<string | null>(null)
  const [registryError, setRegistryError] = useState<string | null>(null)
  const [installModalOpen, setInstallModalOpen] = useState(false)
  const [installSource, setInstallSource] = useState("")
  const [mcpForm, setMcpForm] = useState<McpFormState>(EMPTY_MCP)
  const [sched, setSched] = useState(EMPTY_SCHED)

  const [snapFetchedAt, setSnapFetchedAt] = useState(() => Date.now())
  const [nowMs, setNowMs] = useState(() => Date.now())
  useEffect(() => { setSnapFetchedAt(Date.now()); setNowMs(Date.now()) }, [mcpGateway])

  const hasActiveCircuit = Boolean(mcpGateway?.servers?.some((s) => s.circuitOpen && (s.retryAfterMs ?? 0) > 0))
  useEffect(() => {
    if (tab !== "mcp" || !hasActiveCircuit) return
    const timer = window.setInterval(() => {
      const nextNow = Date.now()
      setNowMs(nextNow)
      if (mcpGateway?.servers?.every((s) => !s.circuitOpen || (s.retryAfterMs ?? 0) <= nextNow - snapFetchedAt) && onRefreshMcpGateway) {
        window.clearInterval(timer); void onRefreshMcpGateway()
      }
    }, 1000)
    return () => window.clearInterval(timer)
  }, [tab, hasActiveCircuit, snapFetchedAt, mcpGateway, onRefreshMcpGateway])

  const parsedSmart = parseSmartMcpInput(mcpForm.input, t)
  const servers = mcpGateway?.servers ?? []
  const schedules = harnessOverview?.schedules ?? []
  const blueprints = harnessOverview?.agentBlueprints ?? []
  const squads = harnessOverview?.squadRuns ?? []
  const ambient = harnessOverview?.ambient ?? null
  const q = searchQuery.trim().toLowerCase()
  const match = (parts: Array<string | undefined | null>) => !q || parts.filter(Boolean).join(" ").toLowerCase().includes(q)

  const filteredPlugins = useMemo(() => plugins.filter((p) => match([p.id, p.name, p.description, p.author, ...(p.capabilities || []), ...(p.tools || [])])), [q, plugins])
  const filteredMarketplace = useMemo(() => marketplace.filter((i) => match([i.id, i.name, i.description, i.author, ...(i.capabilities || [])])), [q, marketplace])
  const filteredRegistryCatalog = useMemo(() => registryCatalog.filter((i) => match([i.id, i.name, i.description, i.author, i.registryName, ...(i.tags || []), ...(i.capabilities || [])])), [q, registryCatalog])
  const filteredSkills = useMemo(() => skills.filter((s) => match([s.name, s.description, s.source])), [q, skills])
  const filteredServers = useMemo(() => servers.filter((s) => match([s.name, s.transport, s.url, s.command, ...(s.args || []), ...(s.tools || [])])), [q, servers])
  const filteredSchedules = useMemo(() => schedules.filter((s) => match([s.name, s.mode, s.cronExpression, s.lastRunSummary])), [q, schedules])
  const filteredBlueprints = useMemo(() => blueprints.filter((b) => match([b.name, b.description, ...(b.capabilities || [])])), [q, blueprints])
  const filteredSquads = useMemo(() => squads.filter((sq) => match([sq.objective, sq.squadRunId, sq.leaderId, ...(sq.memberIds || [])])), [q, squads])
  const installedPluginIds = useMemo(() => new Set(plugins.map((p) => p.id)), [plugins])

  const openEditMcp = (srv: McpGatewayServerItem) => setMcpForm({
    open: true, editing: srv.name, customOpen: true, overrideName: srv.name, error: null,
    input: srv.url || (srv.command ? `${srv.command}${srv.args?.length ? ` ${srv.args.join(" ")}` : ""}` : ""),
    overrideTransport: srv.transport === "sse" || srv.transport === "streamable_http" ? srv.transport : "stdio",
  })

  const handleInstall = async (source: string) => {
    const trimmed = source.trim()
    if (!trimmed) return
    setBusyKey(trimmed)
    try { await onInstall(trimmed); setInstallSource(""); setInstallModalOpen(false) } finally { setBusyKey(null) }
  }

  const handleMcpAction = async (key: string, fn: () => Promise<void>) => { setMcpBusy(key); try { await fn() } finally { setMcpBusy(null) } }
  const handleRegistryAction = async (key: string, fn: () => Promise<void>) => {
    setRegistryError(null); setRegistryBusy(key)
    try { await fn() } catch (err) { setRegistryError(err instanceof Error ? err.message : String(err)) } finally { setRegistryBusy(null) }
  }

  const handleSaveSmartMcp = async () => {
    if (!onSaveMcpServer) return
    setMcpForm((p) => ({ ...p, error: null }))
    if (parsedSmart.kind === "empty") { setMcpForm((p) => ({ ...p, error: t("pluginsView.mcpModal.errorEmpty") })); return }
    setMcpBusy("save")
    try {
      if (parsedSmart.kind === "json") { JSON.parse(parsedSmart.json || ""); await onSaveMcpServer({ json: parsedSmart.json, enabled: true }) }
      else {
        const name = (mcpForm.overrideName.trim() || parsedSmart.name).trim()
        if (!name) { setMcpForm((p) => ({ ...p, error: t("pluginsView.mcpModal.errorNameRequired") })); return }
        const type = mcpForm.overrideTransport === "auto" ? parsedSmart.type : mcpForm.overrideTransport
        await onSaveMcpServer({ name, type, url: type === "stdio" ? undefined : parsedSmart.url || mcpForm.input.trim(), command: type === "stdio" ? parsedSmart.command : undefined, args: type === "stdio" ? parsedSmart.args : undefined, enabled: true })
      }
      setMcpForm(EMPTY_MCP)
    } catch (err) { setMcpForm((p) => ({ ...p, error: err instanceof Error ? err.message : String(err) })) } finally { setMcpBusy(null) }
  }

  const runHarnessAction = async (key: string, fn: () => Promise<void>, toastMsg?: string) => {
    setBusyKey(key)
    try { await fn(); await onRefreshHarnessOverview?.(); if (toastMsg) onToast?.(toastMsg) }
    catch (err) { onToast?.(err instanceof Error ? err.message : String(err)) }
    finally { setBusyKey(null) }
  }

  const handleCreateSchedule = () => {
    if (!client || !sched.name.trim()) return
    return runHarnessAction("sched-create", async () => {
      await client.createHarnessSchedule({
        name: sched.name.trim(), mode: sched.mode, cronExpression: sched.cron.trim() || "interval:1800",
        checkCommand: sched.mode === "DETECT" ? sched.detail.trim() || undefined : undefined,
        prompt: sched.mode === "REMEDIATE" ? sched.detail.trim() || undefined : undefined, enabled: true,
      })
      setSched(EMPTY_SCHED)
    }, t("capabilities.scheduleCreatedToast"))
  }

  const searchPlaceholder =
    tab === "mcp" ? t("pluginsView.search.mcpPlaceholder")
      : tab === "automation" ? t("capabilities.automationSearchPlaceholder")
        : tab === "identities" ? t("capabilities.identitiesSearchPlaceholder")
          : pluginsSub === "market" ? t("pluginsView.search.marketPlaceholder")
            : pluginsSub === "registries" ? t("pluginsView.search.registriesPlaceholder")
              : t("pluginsView.search.installedPlaceholder")

  return (
    <div data-testid="capabilities-view" className="flex-1 overflow-y-auto bg-[var(--ai4j-surface-1)] px-4 py-5 sm:px-8 sm:py-6">
      <div className="mx-auto max-w-3xl space-y-5">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ai4j-border-default)] pb-3">
          <div className="flex max-w-full items-center gap-1 overflow-x-auto rounded-xl bg-[var(--ai4j-surface-2)] p-1" role="tablist">
            {([["plugins", t("capabilities.tabPlugins"), plugins.length + skills.length], ["mcp", t("capabilities.tabMcp"), servers.length], ["automation", t("capabilities.tabAutomation"), schedules.length], ["identities", t("capabilities.tabIdentities"), blueprints.length + squads.length]] as const).map(([id, label, count]) => (
              <button key={id} type="button" role="tab" aria-selected={tab === id} data-testid={`capabilities-tab-${id}`} onClick={() => setTab(id)}
                className={cn("inline-flex shrink-0 items-center gap-1.5 rounded-lg px-3 py-1.5 text-[12.5px] transition-all cursor-pointer", tab === id ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
                <span>{label}</span><span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">{count}</span>
              </button>
            ))}
          </div>

          <div className="flex items-center gap-2">
            {tab === "mcp" && (
              <>
                <Button variant="ghost" size="sm" disabled={mcpBusy !== null} onClick={() => onResetMcpGateway && void handleMcpAction("reset", onResetMcpGateway)}>
                  <RefreshCw className={cn("h-3.5 w-3.5", mcpBusy === "reset" && "animate-spin")} /><span>{t("pluginsView.actions.reconnect")}</span>
                </Button>
                <Button variant="outline" size="sm" onClick={() => setMcpForm({ ...EMPTY_MCP, open: true })}><Plus className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.addServer")}</span></Button>
              </>
            )}
            {tab === "plugins" && (
              <>
                <Button variant="ghost" size="sm" onClick={() => void onReload()}><RefreshCw className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.refresh")}</span></Button>
                <Button variant="outline" size="sm" onClick={() => setInstallModalOpen(true)}><Download className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.install")}</span></Button>
              </>
            )}
            {tab === "automation" && client && (
              <Button variant="outline" size="sm" data-testid="capabilities-new-schedule-btn" onClick={() => setSched({ ...EMPTY_SCHED, open: true })}><Plus className="h-3.5 w-3.5" /><span>{t("capabilities.newSchedule")}</span></Button>
            )}
            {tab === "identities" && onDispatchPrompt && (
              <Button variant="outline" size="sm" onClick={() => onDispatchPrompt(t("capabilities.newIdentityPrompt"))}><Plus className="h-3.5 w-3.5" /><span>{t("capabilities.newIdentity")}</span></Button>
            )}
            <Button variant="primary" size="sm" data-testid="capabilities-creator-mode-btn" onClick={onEnterCreatorMode}><Sparkles className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.creatorMode")}</span></Button>
          </div>
        </div>

        {tab === "plugins" && (
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-1 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-1">
              {([["installed", t("capabilities.subInstalled"), plugins.length], ["skills", t("capabilities.subSkills"), skills.length], ["market", t("capabilities.subMarket"), marketplace.length], ["registries", t("capabilities.subRegistries"), registryCatalog.length]] as const).map(([sub, label, count]) => (
                <button key={sub} type="button" data-testid={`plugins-subtab-${sub}`} onClick={() => setPluginsSub(sub)}
                  className={cn("inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1 text-[12px] transition-colors cursor-pointer", pluginsSub === sub ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
                  <span>{label}</span><span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{count}</span>
                </button>
              ))}
            </div>
            {pluginsSub === "registries" && onRefreshRegistries && (
              <Button variant="ghost" size="sm" disabled={registryBusy !== null} onClick={() => void handleRegistryAction("refresh-all", () => onRefreshRegistries())}>
                <RefreshCw className={cn("h-3.5 w-3.5", registryBusy === "refresh-all" && "animate-spin")} /><span>{t("pluginsView.registries.refreshAll")}</span>
              </Button>
            )}
          </div>
        )}

        <div className="relative">
          <Search className="pointer-events-none absolute top-1/2 left-3 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
          <input type="text" value={searchQuery} onChange={(e) => setSearchQuery(e.target.value)} placeholder={searchPlaceholder}
            className="h-9 w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] pr-8 pl-9 text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:outline-none" />
          {searchQuery && (
            <button type="button" onClick={() => setSearchQuery("")} aria-label={t("pluginsView.search.clearAria")}
              className="absolute top-1/2 right-2.5 -translate-y-1/2 rounded-md p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"><X className="h-3.5 w-3.5" /></button>
          )}
        </div>

        {tab === "plugins" && pluginsSub === "installed" && (
          <PluginsInstalledTab plugins={plugins} filteredPlugins={filteredPlugins} pluginsDir={pluginsDir} searchQuery={searchQuery} onClearSearch={() => setSearchQuery("")} onToggle={onToggle} onUpdate={onUpdate} onRemove={onRemove} />
        )}
        {tab === "plugins" && pluginsSub === "skills" && (filteredSkills.length === 0 ? <div className={EMPTY_CARD_CLS}>{t("capabilities.skillsEmpty")}</div> : (
          <div className={LIST_CARD_CLS}>
            {filteredSkills.map((sk) => (
              <div key={sk.name} className="px-4 py-3">
                <div className="flex items-center gap-2"><span className="font-mono text-[13px] font-medium text-[var(--ai4j-text-primary)]">/{sk.name}</span>{sk.source && <Badge variant="outline">{sk.source}</Badge>}</div>
                {sk.description && <p className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-muted)]">{sk.description}</p>}
              </div>
            ))}
          </div>
        ))}
        {tab === "plugins" && pluginsSub === "market" && (
          <PluginsMarketplaceTab filteredMarketplace={filteredMarketplace} normalizedQuery={q} searchQuery={searchQuery} busyKey={busyKey} onClearSearch={() => setSearchQuery("")} onInstall={handleInstall} />
        )}
        {tab === "plugins" && pluginsSub === "registries" && (
          <PluginsRegistriesTab registrySources={registrySources} filteredRegistryCatalog={filteredRegistryCatalog} installedPluginIds={installedPluginIds} normalizedQuery={q} searchQuery={searchQuery} busyKey={busyKey} registryBusy={registryBusy} registryError={registryError} onClearSearch={() => setSearchQuery("")} onInstall={handleInstall} onAddRegistry={onAddRegistry} onRemoveRegistry={onRemoveRegistry} onRefreshRegistries={onRefreshRegistries} onRegistryAction={handleRegistryAction} />
        )}
        {tab === "mcp" && (
          <PluginsMcpTab mcpGateway={mcpGateway} servers={servers} filteredServers={filteredServers} searchQuery={searchQuery} mcpBusy={mcpBusy} snapFetchedAt={snapFetchedAt} nowMs={nowMs} onClearSearch={() => setSearchQuery("")} onChangeMcpMode={onChangeMcpMode} onToggleMcp={onToggleMcp} onDeleteMcpServer={onDeleteMcpServer} onOpenEditMcp={openEditMcp} onMcpAction={handleMcpAction} />
        )}

        {tab === "automation" && (
          <div data-testid="capabilities-automation-panel" className="space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
              <div className="min-w-0 flex-1">
                <div className="flex items-center gap-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
                  <Clock className="h-4 w-4 text-[var(--ai4j-accent)]" /><span>{t("capabilities.patrolTitle")}</span>
                  {ambient?.quietHours?.enabled && <Badge variant="outline">{t("capabilities.patrolQuietHours")} {ambient.quietHours.startHour ?? 22}:00–{ambient.quietHours.endHour ?? 8}:00</Badge>}
                </div>
                <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{t("capabilities.patrolDesc")}</p>
              </div>
              {client && (
                <div className="flex items-center gap-2">
                  <Button variant="outline" size="sm" disabled={busyKey === "patrol-tick"} onClick={() => void runHarnessAction("patrol-tick", async () => { await client.triggerAmbientTick() }, t("capabilities.patrolTickToast"))}><Play className="h-3 w-3" /><span>{t("capabilities.patrolTickNow")}</span></Button>
                  <Switch checked={Boolean(ambient?.enabled)} aria-label={t("capabilities.patrolEnabled")} onCheckedChange={(checked) => void runHarnessAction("patrol-toggle", async () => { await client.updateAmbientConfig({ enabled: checked }) }, t("capabilities.scheduleToggleToast"))} />
                </div>
              )}
            </div>
            <div className="space-y-2">
              <div className="flex items-center justify-between px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]"><span>{t("capabilities.schedulesTitle")}</span><span className="font-mono text-[11px]">{filteredSchedules.length}</span></div>
              {filteredSchedules.length === 0 ? <div className={EMPTY_CARD_CLS}>{t("capabilities.schedulesEmpty")}</div> : (
                <div className={LIST_CARD_CLS}>
                  {filteredSchedules.map((s) => (
                    <div key={s.scheduleId} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
                      <div className="min-w-0 flex-1">
                        <div className="flex flex-wrap items-center gap-2">
                          <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{s.name}</span>
                          <Badge variant={s.mode === "REMEDIATE" ? "amber" : "blue"}>{s.mode}</Badge>
                          <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">{s.cronExpression || "interval:1800"}</span>
                        </div>
                        {s.lastRunSummary && <p className="mt-0.5 truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">{s.lastRunSummary}</p>}
                      </div>
                      {client && (
                        <div className="flex shrink-0 items-center gap-2">
                          <Button variant="outline" size="sm" disabled={busyKey === `run-${s.scheduleId}`} onClick={() => void runHarnessAction(`run-${s.scheduleId}`, async () => { await client.triggerHarnessSchedule(s.scheduleId) }, t("capabilities.scheduleRunToast"))}><Play className="h-3 w-3" /><span>{t("capabilities.scheduleRunNow")}</span></Button>
                          <Switch checked={Boolean(s.enabled)} aria-label={s.name} onCheckedChange={(checked) => void runHarnessAction(`tog-${s.scheduleId}`, async () => { await client.toggleHarnessSchedule(s.scheduleId, checked) }, t("capabilities.scheduleToggleToast"))} />
                        </div>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </div>
          </div>
        )}

        {tab === "identities" && (
          <div data-testid="capabilities-identities-panel" className="space-y-4">
            <div className="space-y-2">
              <div className="flex items-center justify-between px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]"><span>{t("capabilities.identitiesTitle")}</span><span className="font-mono text-[11px]">{filteredBlueprints.length}</span></div>
              {filteredBlueprints.length === 0 ? <div className={EMPTY_CARD_CLS}>{t("capabilities.identitiesEmpty")}</div> : (
                <div className={LIST_CARD_CLS}>
                  {filteredBlueprints.map((bp) => (
                    <div key={bp.name} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
                      <div className="min-w-0 flex-1">
                        <div className="flex flex-wrap items-center gap-2">
                          <Bot className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{bp.name}</span>
                          <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">v{bp.version}</span>
                          {(bp.capabilities || []).slice(0, 3).map((cap) => <Badge key={cap} variant="outline">{cap.replace(/^runtime:/i, "")}</Badge>)}
                        </div>
                        {bp.description && <p className="mt-0.5 truncate text-[12px] text-[var(--ai4j-text-muted)]">{bp.description}</p>}
                      </div>
                      {onDispatchPrompt && <Button variant="outline" size="sm" onClick={() => onDispatchPrompt(t("capabilities.dispatchIdentityPrompt", { name: bp.name }))}><Play className="h-3 w-3" /><span>{t("capabilities.dispatchIdentity")}</span></Button>}
                    </div>
                  ))}
                </div>
              )}
            </div>
            {filteredSquads.length > 0 && (
              <div className="space-y-2">
                <div className="flex items-center justify-between px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]"><span>{t("capabilities.squadsTitle")}</span><span className="font-mono text-[11px]">{filteredSquads.length}</span></div>
                <div className={LIST_CARD_CLS}>
                  {filteredSquads.map((sq) => (
                    <div key={sq.squadRunId} className="px-4 py-3">
                      <div className="flex items-center gap-2"><Users className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span className="truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{sq.objective}</span></div>
                      <p className="mt-0.5 font-mono text-[11px] text-[var(--ai4j-text-dim)]">{[sq.leaderId, ...(sq.memberIds || [])].filter(Boolean).join(" · ")}</p>
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        )}
      </div>

      <Dialog open={installModalOpen} onOpenChange={setInstallModalOpen}>
        <DialogContent hideClose placement="top" className="max-w-lg overflow-hidden p-0">
          <DialogTitle className="sr-only">{t("pluginsView.installModal.title")}</DialogTitle>
          <div className="flex items-center gap-2.5 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
            <Download className="h-4 w-4 text-[var(--ai4j-text-dim)]" />
            <input autoFocus value={installSource} onChange={(e) => setInstallSource(e.target.value)} onKeyDown={(e) => { if (e.key === "Enter" && installSource.trim()) void handleInstall(installSource) }} placeholder={t("pluginsView.installModal.placeholder")} className="flex-1 bg-transparent text-[13.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] outline-none" />
            <button type="button" onClick={() => setInstallModalOpen(false)} className="rounded-lg p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"><X className="h-4 w-4" /></button>
          </div>
          <div className="flex items-center justify-between bg-[var(--ai4j-surface-1)] px-4 py-2.5">
            <span className="text-[11.5px] text-[var(--ai4j-text-dim)]">{t("pluginsView.installModal.hint")}</span>
            <Button variant="primary" size="sm" disabled={!installSource.trim() || busyKey !== null} onClick={() => void handleInstall(installSource)}>{busyKey ? t("pluginsView.actions.installing") : t("pluginsView.actions.install")}</Button>
          </div>
        </DialogContent>
      </Dialog>

      <Dialog open={sched.open} onOpenChange={(open) => setSched((p) => ({ ...p, open }))}>
        <DialogContent className="max-w-md">
          <DialogHeader><DialogTitle>{t("capabilities.newSchedule")}</DialogTitle></DialogHeader>
          <div className="mt-3 space-y-3">
            <Input value={sched.name} onChange={(e) => setSched((p) => ({ ...p, name: e.target.value }))} placeholder={t("capabilities.scheduleNamePlaceholder")} />
            <div className="grid grid-cols-2 gap-2.5">
              <SelectMenu value={sched.mode} onValueChange={(v) => setSched((p) => ({ ...p, mode: v as "DETECT" | "REMEDIATE" }))} options={[{ value: "DETECT", label: "DETECT" }, { value: "REMEDIATE", label: "REMEDIATE" }]} />
              <Input value={sched.cron} onChange={(e) => setSched((p) => ({ ...p, cron: e.target.value }))} placeholder={t("capabilities.scheduleCronPlaceholder")} className="font-mono text-[12px]" />
            </div>
            <Input value={sched.detail} onChange={(e) => setSched((p) => ({ ...p, detail: e.target.value }))} placeholder={t("capabilities.schedulePromptPlaceholder")} />
          </div>
          <DialogFooter className="mt-4">
            <Button variant="ghost" size="sm" onClick={() => setSched(EMPTY_SCHED)}>{t("common.cancel")}</Button>
            <Button variant="primary" size="sm" disabled={!sched.name.trim() || busyKey === "sched-create"} onClick={() => void handleCreateSchedule()}>{t("capabilities.newSchedule")}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <SmartMcpModal
        open={mcpForm.open} onOpenChange={(open) => setMcpForm((p) => ({ ...p, open }))} editingServerName={mcpForm.editing}
        smartInput={mcpForm.input} onSmartInputChange={(input) => setMcpForm((p) => ({ ...p, input }))} parsedSmart={parsedSmart}
        customOpen={mcpForm.customOpen} onToggleCustomOpen={() => setMcpForm((p) => ({ ...p, customOpen: !p.customOpen }))}
        overrideName={mcpForm.overrideName} onOverrideNameChange={(overrideName) => setMcpForm((p) => ({ ...p, overrideName }))}
        overrideTransport={mcpForm.overrideTransport} onOverrideTransportChange={(overrideTransport) => setMcpForm((p) => ({ ...p, overrideTransport }))}
        mcpFormError={mcpForm.error} onClearError={() => setMcpForm((p) => ({ ...p, error: null }))} saving={mcpBusy === "save"} onSave={handleSaveSmartMcp}
      />
    </div>
  )
}
