import { Package, RefreshCw, Trash2 } from "lucide-react"
import { useTranslation } from "react-i18next"
import { EmptyStateCard, FLAT_LIST_CLS, ListRow, ROW_ICON_CLS, RowActionMenu } from "@/components/modals/modalFormPrimitives"
import { Button } from "@/components/ui/button"
import { DropdownMenuItem } from "@/components/ui/dropdown-menu"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { PluginItem } from "@/types"

export interface PluginsInstalledTabProps {
  plugins: PluginItem[]; filteredPlugins: PluginItem[]; pluginsDir: string; searchQuery: string
  onClearSearch: () => void; onBrowseMarket?: () => void; onOpenInstall?: () => void
  onToggle: (id: string, enabled: boolean) => Promise<void>
  onUpdate: (id: string) => Promise<void>; onRemove: (id: string) => Promise<void>
}

export function PluginsInstalledTab({ plugins, filteredPlugins, pluginsDir, searchQuery, onClearSearch, onBrowseMarket, onOpenInstall, onToggle, onUpdate, onRemove }: PluginsInstalledTabProps) {
  const { t } = useTranslation()
  return (
    <div className="space-y-3">
      {plugins.length === 0 ? (
        <EmptyStateCard
          variant="flat"
          testId="capabilities-empty-plugins"
          stateKind="missing"
          icon={<Package className="h-5 w-5" />}
          title={t("pluginsView.installed.emptyTitle")}
          description={t("capabilities.emptyPluginsDesc")}
          action={
            <Button variant="primary" size="sm" data-testid="capabilities-empty-plugins-cta" onClick={() => (onBrowseMarket ? onBrowseMarket() : onOpenInstall?.())}>
              <span>{t(onBrowseMarket ? "capabilities.emptyPluginsCta" : "pluginsView.actions.install")}</span>
            </Button>
          }
          className="py-10"
        />
      ) : filteredPlugins.length === 0 ? (
        <EmptyStateCard variant="flat" title={t("pluginsView.installed.noMatch", { query: searchQuery })} clearLabel={t("pluginsView.search.clearFilter")} onClear={onClearSearch} />
      ) : (
        <div className={FLAT_LIST_CLS}>
          {filteredPlugins.map((p) => (
            <ListRow
              key={p.id}
              className="px-3 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
              leading={<div className={ROW_ICON_CLS}><Package className="h-4 w-4" /></div>}
              title={<>
                <span className="truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{p.name}</span>
                <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">v{p.version}</span>
                <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", !p.enabled ? "bg-[var(--ai4j-border-strong)]" : p.error ? "bg-rose-500" : p.status === "active" || p.status === "loaded" ? "bg-emerald-500" : "bg-amber-400")} />
              </>}
              sub={<p className="mt-0.5 truncate text-xs text-[var(--ai4j-text-muted)]">{p.error ? <span className="text-[var(--ai4j-danger)]">{p.error}</span> : p.description || p.id}</p>}
              right={<>
                <Switch checked={p.enabled} aria-label={t("pluginsView.installed.toggleAria", { name: p.name })} onCheckedChange={() => void onToggle(p.id, !p.enabled)} />
                <RowActionMenu title={t("pluginsView.actions.moreActions")}>
                  <DropdownMenuItem onSelect={() => void onUpdate(p.id)}><RefreshCw className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("pluginsView.actions.update")}</span></DropdownMenuItem>
                  <DropdownMenuItem variant="destructive" onSelect={() => void onRemove(p.id)}><Trash2 className="h-3.5 w-3.5" /><span>{t("pluginsView.actions.uninstall")}</span></DropdownMenuItem>
                </RowActionMenu>
              </>}
            />
          ))}
        </div>
      )}
      <p className="pt-1 font-mono text-xs text-[var(--ai4j-text-dim)]">{t("pluginsView.installed.dirLabel", { dir: pluginsDir || "~/.ai4j/plugins" })}</p>
    </div>
  )
}
