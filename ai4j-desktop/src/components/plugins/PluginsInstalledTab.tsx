import { MoreHorizontal, Package, RefreshCw, Trash2 } from "lucide-react"
import { useTranslation } from "react-i18next"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { PluginItem } from "@/types"

export interface PluginsInstalledTabProps {
  plugins: PluginItem[]
  filteredPlugins: PluginItem[]
  pluginsDir: string
  searchQuery: string
  onClearSearch: () => void
  onToggle: (id: string, enabled: boolean) => Promise<void>
  onUpdate: (id: string) => Promise<void>
  onRemove: (id: string) => Promise<void>
}

export function PluginsInstalledTab({
  plugins,
  filteredPlugins,
  pluginsDir,
  searchQuery,
  onClearSearch,
  onToggle,
  onUpdate,
  onRemove,
}: PluginsInstalledTabProps) {
  const { t } = useTranslation()

  return (
    <div className="space-y-3">
      {plugins.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-14 text-center">
          <Package className="mx-auto h-6 w-6 text-[var(--ai4j-text-dim)]" />
          <p className="mt-2.5 text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">
            {t("pluginsView.installed.emptyTitle")}
          </p>
          <p className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("pluginsView.installed.emptyDesc")}
          </p>
        </div>
      ) : filteredPlugins.length === 0 ? (
        <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-6 py-12 text-center">
          <p className="text-[13px] text-[var(--ai4j-text-muted)]">
            {t("pluginsView.installed.noMatch", { query: searchQuery })}
          </p>
          <button
            type="button"
            onClick={onClearSearch}
            className="mt-2 text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
          >
            {t("pluginsView.search.clearFilter")}
          </button>
        </div>
      ) : (
        <div className="divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
          {filteredPlugins.map((p) => {
            const isLoaded = p.status === "active" || p.status === "loaded"
            return (
              <div
                key={p.id}
                className="group flex items-center justify-between gap-4 px-5 py-3.5 transition-colors hover:bg-[var(--ai4j-alpha-subtle)]"
              >
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2">
                    <span
                      className={cn(
                        "h-2 w-2 shrink-0 rounded-full",
                        !p.enabled
                          ? "bg-[var(--ai4j-border-strong)]"
                          : p.error
                            ? "bg-rose-500"
                            : isLoaded
                              ? "bg-emerald-500"
                              : "bg-amber-400",
                      )}
                    />
                    <span className="truncate text-[13.5px] font-medium text-[var(--ai4j-text-primary)]">
                      {p.name}
                    </span>
                    <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">v{p.version}</span>
                  </div>
                  <p className="mt-0.5 truncate pl-4 text-[12px] text-[var(--ai4j-text-muted)]">
                    {p.error ? (
                      <span className="text-[var(--ai4j-danger)]">{p.error}</span>
                    ) : (
                      p.description || p.id
                    )}
                  </p>
                </div>

                <div className="flex shrink-0 items-center gap-2.5">
                  <Switch
                    checked={p.enabled}
                    aria-label={t("pluginsView.installed.toggleAria", { name: p.name })}
                    onCheckedChange={() => void onToggle(p.id, !p.enabled)}
                  />
                  <DropdownMenu>
                    <DropdownMenuTrigger asChild>
                      <button
                        type="button"
                        className="rounded-lg p-1.5 text-[var(--ai4j-text-dim)] opacity-60 transition-opacity hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 data-[state=open]:opacity-100 cursor-pointer"
                        title={t("pluginsView.actions.moreActions")}
                      >
                        <MoreHorizontal className="h-4 w-4" />
                      </button>
                    </DropdownMenuTrigger>
                    <DropdownMenuContent align="end" className="w-36">
                      <DropdownMenuItem onSelect={() => void onUpdate(p.id)}>
                        <RefreshCw className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                        <span>{t("pluginsView.actions.update")}</span>
                      </DropdownMenuItem>
                      <DropdownMenuItem variant="destructive" onSelect={() => void onRemove(p.id)}>
                        <Trash2 className="h-3.5 w-3.5" />
                        <span>{t("pluginsView.actions.uninstall")}</span>
                      </DropdownMenuItem>
                    </DropdownMenuContent>
                  </DropdownMenu>
                </div>
              </div>
            )
          })}
        </div>
      )}
      <p className="px-1 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
        {t("pluginsView.installed.dirLabel", { dir: pluginsDir || "~/.ai4j/plugins" })}
      </p>
    </div>
  )
}
