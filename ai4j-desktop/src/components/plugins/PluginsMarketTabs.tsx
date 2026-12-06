import { AlertCircle, Check, Globe, Plus, RefreshCw, Tag, Trash2 } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { MarketplaceItem, PluginCatalogItem, PluginRegistrySource } from "@/types"

export interface PluginsMarketplaceTabProps {
  filteredMarketplace: MarketplaceItem[]
  normalizedQuery: string
  searchQuery: string
  busyKey: string | null
  onClearSearch: () => void
  onInstall: (source: string) => Promise<void>
}

export function PluginsMarketplaceTab({
  filteredMarketplace,
  normalizedQuery,
  searchQuery,
  busyKey,
  onClearSearch,
  onInstall,
}: PluginsMarketplaceTabProps) {
  const { t } = useTranslation()

  if (filteredMarketplace.length === 0) {
    return (
      <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-12 text-center">
        <p className="text-[13px] text-[var(--ai4j-text-muted)]">
          {normalizedQuery
            ? t("pluginsView.market.noMatch", { query: searchQuery })
            : t("pluginsView.market.empty")}
        </p>
        {normalizedQuery && (
          <button
            type="button"
            onClick={onClearSearch}
            className="mt-2 text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
          >
            {t("pluginsView.search.clearFilter")}
          </button>
        )}
      </div>
    )
  }

  return (
    <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
      {filteredMarketplace.map((item) => (
        <div
          key={item.id}
          className="flex flex-col justify-between rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4 transition-colors hover:border-[var(--ai4j-border-strong)]"
        >
          <div>
            <div className="flex items-center justify-between gap-2">
              <span className="text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">
                {item.name}
              </span>
              <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">v{item.version}</span>
            </div>
            <p className="mt-1.5 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
              {item.description}
            </p>
          </div>
          <div className="mt-4 flex items-center justify-between">
            <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">{item.id}</span>
            <Button
              variant={item.installed ? "ghost" : "outline"}
              size="sm"
              disabled={item.installed || busyKey === item.id}
              onClick={() => void onInstall(item.id)}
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
}

export interface PluginsRegistriesTabProps {
  registrySources: PluginRegistrySource[]
  filteredRegistryCatalog: PluginCatalogItem[]
  installedPluginIds: Set<string>
  normalizedQuery: string
  searchQuery: string
  busyKey: string | null
  registryBusy: string | null
  registryError: string | null
  onClearSearch: () => void
  onInstall: (source: string) => Promise<void>
  onAddRegistry?: (url: string, name?: string) => Promise<void>
  onRemoveRegistry?: (id: string) => Promise<void>
  onRefreshRegistries?: (id?: string) => Promise<void>
  onRegistryAction: (key: string, fn: () => Promise<void>) => Promise<void>
}

export function PluginsRegistriesTab({
  registrySources,
  filteredRegistryCatalog,
  installedPluginIds,
  normalizedQuery,
  searchQuery,
  busyKey,
  registryBusy,
  registryError,
  onClearSearch,
  onInstall,
  onAddRegistry,
  onRemoveRegistry,
  onRefreshRegistries,
  onRegistryAction,
}: PluginsRegistriesTabProps) {
  const { t } = useTranslation()
  const [registryUrlDraft, setRegistryUrlDraft] = useState("")
  const [registryNameDraft, setRegistryNameDraft] = useState("")

  const handleAddSubmit = async () => {
    if (!onAddRegistry) return
    const url = registryUrlDraft.trim()
    if (!url) return
    await onRegistryAction("add", async () => {
      await onAddRegistry(url, registryNameDraft.trim() || undefined)
      setRegistryUrlDraft("")
      setRegistryNameDraft("")
    })
  }

  return (
    <div className="space-y-4">
      <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
          <div className="flex items-center gap-2">
            <Globe className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
              {t("pluginsView.registries.sourcesTitle")}
            </span>
          </div>
          <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
            {t("pluginsView.registries.sourcesCount", { count: registrySources.length })}
          </span>
        </div>

        <div className="flex flex-col gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-3 sm:flex-row sm:items-center">
          <Input
            type="url"
            value={registryUrlDraft}
            onChange={(e) => setRegistryUrlDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && registryUrlDraft.trim()) void handleAddSubmit()
            }}
            placeholder={t("pluginsView.registries.addUrlPlaceholder")}
            className="h-8.5 min-w-0 flex-1 rounded-xl font-mono text-[12px]"
          />
          <Input
            type="text"
            value={registryNameDraft}
            onChange={(e) => setRegistryNameDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && registryUrlDraft.trim()) void handleAddSubmit()
            }}
            placeholder={t("pluginsView.registries.addNamePlaceholder")}
            className="h-8.5 w-full rounded-xl text-[12px] sm:w-40"
          />
          <Button
            variant="primary"
            size="sm"
            disabled={!registryUrlDraft.trim() || registryBusy !== null || !onAddRegistry}
            onClick={() => void handleAddSubmit()}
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
          <div className="flex items-center gap-2 border-b border-rose-500/20 bg-rose-500/10 px-4 py-2 text-[12px] text-[var(--ai4j-danger)]">
            <AlertCircle className="h-3.5 w-3.5 shrink-0" />
            <span className="min-w-0 flex-1 break-words">{registryError}</span>
          </div>
        )}

        {registrySources.length === 0 ? (
          <div className="px-4 py-5 text-center text-[12px] text-[var(--ai4j-text-dim)]">
            {t("pluginsView.registries.sourcesEmpty")}
          </div>
        ) : (
          <div className="divide-y divide-[var(--ai4j-border-subtle)]">
            {registrySources.map((src) => (
              <div
                key={src.id}
                className="flex flex-wrap items-center justify-between gap-3 px-4 py-3"
              >
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">
                      {src.name || src.id}
                    </span>
                    {typeof src.pluginCount === "number" && (
                      <span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                        {t("pluginsView.registries.pluginCount", { count: src.pluginCount })}
                      </span>
                    )}
                    {src.lastRefreshedAtEpochMs && (
                      <span className="text-[11px] text-[var(--ai4j-text-dim)]">
                        {t("pluginsView.registries.lastRefreshed", {
                          time: formatRelativeTime(src.lastRefreshedAtEpochMs),
                        })}
                      </span>
                    )}
                  </div>
                  <p className="mt-0.5 truncate font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
                    {src.url}
                  </p>
                  {src.error && (
                    <p className="mt-0.5 truncate text-[11.5px] text-[var(--ai4j-danger)]">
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
                        void onRegistryAction(`refresh:${src.id}`, () => onRefreshRegistries(src.id))
                      }
                      title={t("pluginsView.registries.refreshSource")}
                      className="rounded-lg p-1.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-40 cursor-pointer"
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
                        void onRegistryAction(`remove:${src.id}`, () => onRemoveRegistry(src.id))
                      }
                      title={t("pluginsView.registries.removeSource")}
                      className="rounded-lg p-1.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] disabled:opacity-40 cursor-pointer"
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
        <div className="flex items-center justify-between px-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">
          <span>{t("pluginsView.registries.catalogTitle")}</span>
          <span className="font-mono text-[11px]">{filteredRegistryCatalog.length}</span>
        </div>

        {filteredRegistryCatalog.length === 0 ? (
          <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-12 text-center">
            <p className="text-[13px] text-[var(--ai4j-text-muted)]">
              {normalizedQuery
                ? t("pluginsView.registries.catalogNoMatch", { query: searchQuery })
                : t("pluginsView.registries.catalogEmpty")}
            </p>
            {normalizedQuery && (
              <button
                type="button"
                onClick={onClearSearch}
                className="mt-2 text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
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
                  className="flex flex-col justify-between rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4 transition-colors hover:border-[var(--ai4j-border-strong)]"
                >
                  <div>
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex min-w-0 flex-wrap items-center gap-1.5">
                        <span className="text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">
                          {item.name}
                        </span>
                        <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                          v{item.version}
                        </span>
                      </div>
                      <span className="shrink-0 rounded-full border border-[var(--ai4j-accent)]/30 bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)]">
                        {item.registryName ||
                          item.registryId ||
                          t("pluginsView.registries.sourceBadgeFallback")}
                      </span>
                    </div>
                    {item.description && (
                      <p className="mt-1.5 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
                        {item.description}
                      </p>
                    )}
                    {(item.author || tagList.length > 0) && (
                      <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
                        {item.author && (
                          <span className="text-[11px] text-[var(--ai4j-text-dim)]">
                            {t("pluginsView.registries.authorLabel", { author: item.author })}
                          </span>
                        )}
                        {tagList.slice(0, 4).map((tag) => (
                          <span
                            key={tag}
                            className="inline-flex items-center gap-0.5 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10.5px] text-[var(--ai4j-text-muted)]"
                          >
                            <Tag className="h-2.5 w-2.5 opacity-60" />
                            <span>{tag}</span>
                          </span>
                        ))}
                      </div>
                    )}
                  </div>
                  <div className="mt-4 flex items-center justify-between gap-2">
                    <span className="min-w-0 truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                      {item.id}
                    </span>
                    <Button
                      variant={isInstalled ? "ghost" : "outline"}
                      size="sm"
                      disabled={isInstalled || isBusy || !installTarget}
                      onClick={() => void onInstall(installTarget)}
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
  )
}
