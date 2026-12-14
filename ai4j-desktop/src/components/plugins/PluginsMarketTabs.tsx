import { Check, Globe, Package, Plus, RefreshCw, Tag, Trash2 } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { EmptyStateCard, FLAT_LIST_CLS, ListRow, ModalAlert, ROW_ICON_CLS } from "@/components/modals/modalFormPrimitives"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { MarketplaceItem, PluginCatalogItem, PluginRegistrySource } from "@/types"

function CatalogPluginRow({ id, name, version, description, badge, author, tags, remote, installed, busy, canInstall, onInstall }: {
  id: string; name: string; version: string; description?: string; badge?: string
  author?: string; tags?: string[]; remote?: boolean; installed: boolean; busy: boolean; canInstall: boolean; onInstall: () => void
}) {
  const { t } = useTranslation()
  return (
    <ListRow
      className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
      leading={<div className={ROW_ICON_CLS}>{remote ? <Globe className="h-4 w-4" /> : <Package className="h-4 w-4" />}</div>}
      title={<>
        <span className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{name}</span>
        <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">v{version}</span>
        {badge && <span className="shrink-0 rounded-md bg-[var(--ai4j-alpha-soft)] px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-text-secondary)]">{badge}</span>}
        {author && <span className="text-xs text-[var(--ai4j-text-dim)]">{t("pluginsView.registries.authorLabel", { author })}</span>}
        {(tags ?? []).slice(0, 2).map((tag) => (
          <span key={tag} className="inline-flex items-center gap-0.5 rounded-md bg-[var(--ai4j-surface-1)] px-1.5 py-0.5 text-xs text-[var(--ai4j-text-muted)]">
            <Tag className="h-2.5 w-2.5 opacity-60" /><span>{tag}</span>
          </span>
        ))}
      </>}
      sub={<p className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{description || id}</p>}
      right={
        <Button variant={installed ? "ghost" : "outline"} size="sm" disabled={installed || busy || !canInstall} onClick={onInstall}>
          {installed ? <><Check className="h-3.5 w-3.5 text-emerald-500" /><span>{t("pluginsView.market.installed")}</span></> : t(busy ? "pluginsView.actions.installing" : "pluginsView.actions.install")}
        </Button>
      }
    />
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
        variant="flat"
        testId="capabilities-empty-market"
        stateKind="missing"
        icon={<Globe className="h-5 w-5" />}
        title={normalizedQuery ? t("pluginsView.market.noMatch", { query: searchQuery }) : t("pluginsView.market.empty")}
        action={normalizedQuery ? <Button variant="primary" size="sm" onClick={onClearSearch}>{t("pluginsView.search.clearFilter")}</Button> : onRefresh ? <Button variant="primary" size="sm" onClick={onRefresh}><RefreshCw className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.refresh")}</span></Button> : undefined}
      />
    )
  }
  return (
    <div className={FLAT_LIST_CLS}>
      {filteredMarketplace.map((item) => (
        <CatalogPluginRow key={item.id} id={item.id} name={item.name} version={item.version} description={item.description} installed={Boolean(item.installed)} busy={busyKey === item.id} canInstall onInstall={() => void onInstall(item.id)} />
      ))}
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
    <div className="space-y-5">
      <div className="space-y-2.5">
        <div className="flex flex-wrap items-center justify-between gap-2 text-xs font-medium text-[var(--ai4j-text-muted)]">
          <span>{t("pluginsView.registries.sourcesTitle")}</span>
          <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{t("pluginsView.registries.sourcesCount", { count: registrySources.length })}</span>
        </div>
        <div className="flex flex-col gap-2 sm:flex-row sm:items-center">
          <Input type="url" value={urlDraft} onChange={(e) => setUrlDraft(e.target.value)} onKeyDown={onEnterAdd} placeholder={t("pluginsView.registries.addUrlPlaceholder")} className="h-8 min-w-0 flex-1 rounded-lg border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] font-mono text-xs" />
          <Input type="text" value={nameDraft} onChange={(e) => setNameDraft(e.target.value)} onKeyDown={onEnterAdd} placeholder={t("pluginsView.registries.addNamePlaceholder")} className="h-8 w-full rounded-lg border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] text-xs sm:w-40" />
          <Button variant="outline" size="sm" disabled={!urlDraft.trim() || registryBusy !== null || !onAddRegistry} onClick={() => void handleAdd()}>
            <Plus className="h-3.5 w-3.5" /><span>{t(registryBusy === "add" ? "pluginsView.registries.addingAction" : "pluginsView.registries.addAction")}</span>
          </Button>
        </div>
        {registryError && <ModalAlert>{registryError}</ModalAlert>}
        {registrySources.length === 0 ? (
          <EmptyStateCard variant="flat" title={t("pluginsView.registries.sourcesEmpty")} className="py-6" />
        ) : (
          <div className={FLAT_LIST_CLS}>
            {registrySources.map((src) => (
              <ListRow
                key={src.id}
                className="px-3 py-3 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
                leading={<div className={ROW_ICON_CLS}><Globe className="h-4 w-4" /></div>}
                title={<>
                  <span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{src.name || src.id}</span>
                  {typeof src.pluginCount === "number" && <span className="rounded-md bg-[var(--ai4j-surface-1)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">{t("pluginsView.registries.pluginCount", { count: src.pluginCount })}</span>}
                  {src.lastRefreshedAtEpochMs && <span className="text-xs text-[var(--ai4j-text-dim)]">{t("pluginsView.registries.lastRefreshed", { time: formatRelativeTime(src.lastRefreshedAtEpochMs) })}</span>}
                </>}
                sub={<p className="mt-0.5 truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{src.error ? <span className="font-sans text-[var(--ai4j-danger)]">{src.error}</span> : src.url}</p>}
                right={<div className="flex items-center gap-1">
                  {onRefreshRegistries && <button type="button" disabled={registryBusy !== null} onClick={() => void onRegistryAction(`refresh:${src.id}`, () => onRefreshRegistries(src.id))} title={t("pluginsView.registries.refreshSource")} aria-label={t("pluginsView.registries.refreshSource")} className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"><RefreshCw className={cn("h-3.5 w-3.5", registryBusy === `refresh:${src.id}` && "animate-spin")} /></button>}
                  {onRemoveRegistry && <button type="button" disabled={registryBusy !== null} onClick={() => void onRegistryAction(`remove:${src.id}`, () => onRemoveRegistry(src.id))} title={t("pluginsView.registries.removeSource")} aria-label={t("pluginsView.registries.removeSource")} className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] disabled:opacity-40 cursor-pointer"><Trash2 className="h-3.5 w-3.5" /></button>}
                </div>}
              />
            ))}
          </div>
        )}
      </div>

      <div className="space-y-2">
        <div className="flex items-center justify-between text-xs font-medium text-[var(--ai4j-text-muted)]"><span>{t("pluginsView.registries.catalogTitle")}</span><span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{filteredRegistryCatalog.length}</span></div>
        {filteredRegistryCatalog.length === 0 ? (
          <EmptyStateCard variant="flat" title={normalizedQuery ? t("pluginsView.registries.catalogNoMatch", { query: searchQuery }) : t("pluginsView.registries.catalogEmpty")} clearLabel={normalizedQuery ? t("pluginsView.search.clearFilter") : undefined} onClear={onClearSearch} />
        ) : (
          <div className={FLAT_LIST_CLS}>
            {filteredRegistryCatalog.map((item) => {
              const target = (item.installSource || item.id).trim()
              return <CatalogPluginRow key={`${item.registryId || "reg"}:${item.id}`} remote id={item.id} name={item.name} version={item.version} description={item.description}
                badge={item.registryName || item.registryId || t("pluginsView.registries.sourceBadgeFallback")} author={item.author} tags={item.tags?.length ? item.tags : item.capabilities}
                installed={Boolean(item.installed || installedPluginIds.has(item.id))} busy={busyKey === target} canInstall={Boolean(target)} onInstall={() => void onInstall(target)} />
            })}
          </div>
        )}
      </div>
    </div>
  )
}
