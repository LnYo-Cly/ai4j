import { Check, Globe, Plus, RefreshCw, Tag, Trash2 } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { EmptyStateCard, ListRow, ModalAlert } from "@/components/modals/modalFormPrimitives"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { MarketplaceItem, PluginCatalogItem, PluginRegistrySource } from "@/types"

function CatalogPluginCard({ id, name, version, description, badge, author, tags, installed, busy, canInstall, onInstall }: {
  id: string; name: string; version: string; description?: string; badge?: string
  author?: string; tags?: string[]; installed: boolean; busy: boolean; canInstall: boolean; onInstall: () => void
}) {
  const { t } = useTranslation()
  return (
    <div className="flex flex-col justify-between rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4 transition-colors hover:border-[var(--ai4j-border-strong)]">
      <div>
        <div className="flex items-start justify-between gap-2">
          <div className="flex min-w-0 flex-wrap items-center gap-1.5">
            <span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{name}</span>
            <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">v{version}</span>
          </div>
          {badge && <span className="shrink-0 rounded-full border border-[var(--ai4j-accent)]/30 bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)]">{badge}</span>}
        </div>
        {description && <p className="mt-1.5 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">{description}</p>}
        {(author || (tags && tags.length > 0)) && (
          <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
            {author && <span className="text-[12px] text-[var(--ai4j-text-dim)]">{t("pluginsView.registries.authorLabel", { author })}</span>}
            {(tags ?? []).slice(0, 4).map((tag) => <span key={tag} className="inline-flex items-center gap-0.5 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[12px] text-[var(--ai4j-text-muted)]"><Tag className="h-2.5 w-2.5 opacity-60" /><span>{tag}</span></span>)}
          </div>
        )}
      </div>
      <div className="mt-4 flex items-center justify-between gap-2">
        <span className="min-w-0 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{id}</span>
        <Button variant={installed ? "ghost" : "outline"} size="sm" disabled={installed || busy || !canInstall} onClick={onInstall}>
          {installed ? <><Check className="h-3.5 w-3.5 text-emerald-500" /><span>{t("pluginsView.market.installed")}</span></> : t(busy ? "pluginsView.actions.installing" : "pluginsView.actions.install")}
        </Button>
      </div>
    </div>
  )
}

export interface PluginsMarketplaceTabProps {
  filteredMarketplace: MarketplaceItem[]; normalizedQuery: string; searchQuery: string
  busyKey: string | null; onClearSearch: () => void; onRefresh?: () => void; onInstall: (source: string) => Promise<void>
}

export function PluginsMarketplaceTab({ filteredMarketplace, normalizedQuery, searchQuery, busyKey, onClearSearch, onRefresh, onInstall }: PluginsMarketplaceTabProps) {
  const { t } = useTranslation()
  if (filteredMarketplace.length === 0) {
    return (
      <EmptyStateCard
        testId="capabilities-empty-market"
        stateKind="missing"
        icon={<Globe className="h-5 w-5" />}
        title={normalizedQuery ? t("pluginsView.market.noMatch", { query: searchQuery }) : t("pluginsView.market.empty")}
        action={normalizedQuery ? <Button variant="primary" size="sm" onClick={onClearSearch}>{t("pluginsView.search.clearFilter")}</Button> : onRefresh ? <Button variant="primary" size="sm" onClick={onRefresh}><RefreshCw className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.refresh")}</span></Button> : undefined}
      />
    )
  }
  return (
    <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
      {filteredMarketplace.map((item) => <CatalogPluginCard key={item.id} id={item.id} name={item.name} version={item.version} description={item.description} installed={Boolean(item.installed)} busy={busyKey === item.id} canInstall onInstall={() => void onInstall(item.id)} />)}
    </div>
  )
}

export interface PluginsRegistriesTabProps {
  registrySources: PluginRegistrySource[]; filteredRegistryCatalog: PluginCatalogItem[]; installedPluginIds: Set<string>
  normalizedQuery: string; searchQuery: string; busyKey: string | null; registryBusy: string | null; registryError: string | null
  onClearSearch: () => void; onInstall: (source: string) => Promise<void>
  onAddRegistry?: (url: string, name?: string) => Promise<void>; onRemoveRegistry?: (id: string) => Promise<void>
  onRefreshRegistries?: (id?: string) => Promise<void>; onRegistryAction: (key: string, fn: () => Promise<void>) => Promise<void>
}

export function PluginsRegistriesTab({
  registrySources, filteredRegistryCatalog, installedPluginIds, normalizedQuery, searchQuery,
  busyKey, registryBusy, registryError, onClearSearch, onInstall, onAddRegistry, onRemoveRegistry, onRefreshRegistries, onRegistryAction,
}: PluginsRegistriesTabProps) {
  const { t } = useTranslation()
  const [urlDraft, setUrlDraft] = useState("")
  const [nameDraft, setNameDraft] = useState("")
  const handleAdd = async () => {
    const url = urlDraft.trim()
    if (!onAddRegistry || !url) return
    await onRegistryAction("add", async () => {
      await onAddRegistry(url, nameDraft.trim() || undefined)
      setUrlDraft("")
      setNameDraft("")
    })
  }
  const onEnterAdd = (e: React.KeyboardEvent) => { if (e.key === "Enter" && urlDraft.trim()) void handleAdd() }

  return (
    <div className="space-y-4">
      <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
          <div className="flex items-center gap-2"><Globe className="h-4 w-4 text-[var(--ai4j-accent)]" /><span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{t("pluginsView.registries.sourcesTitle")}</span></div>
          <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">{t("pluginsView.registries.sourcesCount", { count: registrySources.length })}</span>
        </div>
        <div className="flex flex-col gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-3 sm:flex-row sm:items-center">
          <Input type="url" value={urlDraft} onChange={(e) => setUrlDraft(e.target.value)} onKeyDown={onEnterAdd} placeholder={t("pluginsView.registries.addUrlPlaceholder")} className="h-8.5 min-w-0 flex-1 rounded-xl font-mono text-[12px]" />
          <Input type="text" value={nameDraft} onChange={(e) => setNameDraft(e.target.value)} onKeyDown={onEnterAdd} placeholder={t("pluginsView.registries.addNamePlaceholder")} className="h-8.5 w-full rounded-xl text-[12px] sm:w-40" />
          <Button variant="primary" size="sm" disabled={!urlDraft.trim() || registryBusy !== null || !onAddRegistry} onClick={() => void handleAdd()}>
            <Plus className="h-3.5 w-3.5" /><span>{t(registryBusy === "add" ? "pluginsView.registries.addingAction" : "pluginsView.registries.addAction")}</span>
          </Button>
        </div>
        {registryError && <ModalAlert className="rounded-none border-x-0 border-t-0">{registryError}</ModalAlert>}
        {registrySources.length === 0 ? (
          <div className="px-4 py-5 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("pluginsView.registries.sourcesEmpty")}</div>
        ) : (
          <div className="divide-y divide-[var(--ai4j-border-subtle)]">
            {registrySources.map((src) => (
              <ListRow key={src.id}
                title={<>
                  <span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{src.name || src.id}</span>
                  {typeof src.pluginCount === "number" && <span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">{t("pluginsView.registries.pluginCount", { count: src.pluginCount })}</span>}
                  {src.lastRefreshedAtEpochMs && <span className="text-[12px] text-[var(--ai4j-text-dim)]">{t("pluginsView.registries.lastRefreshed", { time: formatRelativeTime(src.lastRefreshedAtEpochMs) })}</span>}
                </>}
                sub={<><p className="mt-0.5 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{src.url}</p>{src.error && <p className="mt-0.5 truncate text-[12px] text-[var(--ai4j-danger)]">{src.error}</p>}</>}
                right={<div className="flex items-center gap-1">
                  {onRefreshRegistries && <button type="button" disabled={registryBusy !== null} onClick={() => void onRegistryAction(`refresh:${src.id}`, () => onRefreshRegistries(src.id))} title={t("pluginsView.registries.refreshSource")} aria-label={t("pluginsView.registries.refreshSource")} className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"><RefreshCw className={cn("h-3.5 w-3.5", registryBusy === `refresh:${src.id}` && "animate-spin")} /></button>}
                  {onRemoveRegistry && <button type="button" disabled={registryBusy !== null} onClick={() => void onRegistryAction(`remove:${src.id}`, () => onRemoveRegistry(src.id))} title={t("pluginsView.registries.removeSource")} aria-label={t("pluginsView.registries.removeSource")} className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] disabled:opacity-40 cursor-pointer"><Trash2 className="h-3.5 w-3.5" /></button>}
                </div>} />
            ))}
          </div>
        )}
      </div>

      <div className="space-y-2.5">
        <div className="flex items-center justify-between px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]"><span>{t("pluginsView.registries.catalogTitle")}</span><span className="font-mono text-[12px]">{filteredRegistryCatalog.length}</span></div>
        {filteredRegistryCatalog.length === 0 ? (
          <EmptyStateCard title={normalizedQuery ? t("pluginsView.registries.catalogNoMatch", { query: searchQuery }) : t("pluginsView.registries.catalogEmpty")} clearLabel={normalizedQuery ? t("pluginsView.search.clearFilter") : undefined} onClear={onClearSearch} />
        ) : (
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            {filteredRegistryCatalog.map((item) => {
              const target = (item.installSource || item.id).trim()
              return <CatalogPluginCard key={`${item.registryId || "reg"}:${item.id}`} id={item.id} name={item.name} version={item.version} description={item.description}
                badge={item.registryName || item.registryId || t("pluginsView.registries.sourceBadgeFallback")} author={item.author} tags={item.tags?.length ? item.tags : item.capabilities}
                installed={Boolean(item.installed || installedPluginIds.has(item.id))} busy={busyKey === target} canInstall={Boolean(target)} onInstall={() => void onInstall(target)} />
            })}
          </div>
        )}
      </div>
    </div>
  )
}
