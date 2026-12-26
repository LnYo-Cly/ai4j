import { Tip } from "@/components/ui/tooltip"
import { ArrowLeft, BarChart3, BookOpen, Bot, Brain, Cpu, Globe, Info, Network, Palette, Search, Server, ShieldCheck, Sliders, Smartphone, X, type LucideIcon } from "lucide-react"
import { useTranslation } from "react-i18next"
import {
  getSettingsRailGroupLabel,
  getSettingsSectionLabel,
  resolveSettingsGroup,
  resolveSettingsSection,
  SETTINGS_ABOUT_ID,
  SETTINGS_AGENTS_ID,
  SETTINGS_APPEARANCE_ID,
  SETTINGS_CENTER_ID,
  SETTINGS_COMPUTE_POOL_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_GENERAL_ID,
  SETTINGS_HOST_ID,
  SETTINGS_KNOWLEDGE_SEARCH_ID,
  SETTINGS_MEMORY_ID,
  SETTINGS_MODELS_ID,
  SETTINGS_NETWORK_ID,
  SETTINGS_REMOTE_ID,
  SETTINGS_SYSTEM_ID,
  SETTINGS_USAGE_ID,
  type SettingsGroupId,
  type SettingsRailGroupKey,
  type SettingsSectionId,
} from "@/components/settings/settingsIds"
import { handleTitlebarMouseDown, isMacTauriDesktop, isTauriDesktop } from "@/components/WindowControls"
import { cn } from "@/lib/utils"
import type { RemoteAccessStatus, SettingsSectionDescriptor } from "@/types"

export {
  resolveSettingsGroup,
  resolveSettingsSection,
  SETTINGS_ABOUT_ID,
  SETTINGS_AGENTS_ID,
  SETTINGS_APPEARANCE_ID,
  SETTINGS_CENTER_ID,
  SETTINGS_COMPUTE_POOL_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_GENERAL_ID,
  SETTINGS_HOST_ID,
  SETTINGS_KNOWLEDGE_SEARCH_ID,
  SETTINGS_MEMORY_ID,
  SETTINGS_MODELS_ID,
  SETTINGS_NETWORK_ID,
  SETTINGS_REMOTE_ID,
  SETTINGS_SYSTEM_ID,
  SETTINGS_USAGE_ID,
  type SettingsGroupId,
  type SettingsSectionId,
}

export interface SettingsSidebarProps {
  width: number; sections?: SettingsSectionDescriptor[]; activeId: string; searchQuery: string
  activeLocale?: string; remoteStatus: RemoteAccessStatus | null; poolAlertCount?: number
  hasUsagePanel?: boolean; hasAppearanceInSections?: boolean
  onSelectSection: (id: string) => void; onSearchChange: (q: string) => void
  onBack?: () => void; isMac?: boolean
}

interface RailItemDef {
  id: SettingsSectionId
  icon: LucideIcon
  requiresUsagePanel?: boolean
}

const RAIL_GROUPS: ReadonlyArray<{ key: SettingsRailGroupKey; items: ReadonlyArray<RailItemDef> }> = [
  {
    key: "app",
    items: [
      { id: SETTINGS_GENERAL_ID, icon: Sliders },
      { id: SETTINGS_APPEARANCE_ID, icon: Palette },
      { id: SETTINGS_MODELS_ID, icon: Cpu },
      { id: SETTINGS_AGENTS_ID, icon: Bot },
    ],
  },
  {
    key: "data",
    items: [
      { id: SETTINGS_MEMORY_ID, icon: Brain },
      { id: SETTINGS_KNOWLEDGE_SEARCH_ID, icon: BookOpen },
      { id: SETTINGS_CENTER_ID, icon: Globe },
      { id: SETTINGS_REMOTE_ID, icon: Smartphone },
    ],
  },
  {
    key: "system",
    items: [
      { id: SETTINGS_DOCTOR_ID, icon: ShieldCheck },
      { id: SETTINGS_HOST_ID, icon: Server },
      { id: SETTINGS_NETWORK_ID, icon: Network },
      { id: SETTINGS_USAGE_ID, icon: BarChart3, requiresUsagePanel: true },
      { id: SETTINGS_ABOUT_ID, icon: Info },
    ],
  },
]

export function SettingsSidebar({
  width, activeId, searchQuery, activeLocale, remoteStatus, poolAlertCount = 0,
  hasUsagePanel = true, onSelectSection, onSearchChange, onBack, isMac,
}: SettingsSidebarProps) {
  const { t, i18n } = useTranslation()
  const locale = activeLocale || i18n.language || "zh-CN"
  const activeSection = resolveSettingsSection(activeId)
  const hasQuery = searchQuery.trim().length > 0
  const macTauriInset = Boolean(onBack) && (isMac !== undefined ? isMac && isTauriDesktop() : isMacTauriDesktop())

  return (
    <aside data-testid="settings-stage-sidebar" style={{ ["--settings-rail-w" as string]: `${width}px` }} className="flex shrink-0 flex-col border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] select-none sm:h-full sm:w-[var(--settings-rail-w)] sm:border-r sm:border-b-0">
      {onBack ? (
        <div
          data-tauri-drag-region
          onMouseDown={handleTitlebarMouseDown}
          className={cn(
            "flex shrink-0 select-none items-center px-2.5",
            macTauriInset ? "min-h-12 pt-9 pb-1.5" : "h-12",
          )}
        >
          <button
            type="button"
            data-testid="settings-back-btn"
            onClick={onBack}
            className="inline-flex h-8 w-full cursor-pointer items-center gap-2 rounded-lg px-2 text-[13px] font-medium text-[var(--ai4j-text-secondary)] transition-colors duration-150 hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
          >
            <ArrowLeft className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
            <span className="truncate">{t("settingsNav.backToApp")}</span>
          </button>
        </div>
      ) : (
        <div className="flex h-12 shrink-0 items-center px-4"><span className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{t("settings.title")}</span></div>
      )}
      <div className="px-3 pb-3">
        <div className="relative">
          <Search className="pointer-events-none absolute top-1/2 left-3 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => onSearchChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key !== "Escape" || !searchQuery) return
              e.preventDefault()
              e.stopPropagation()
              onSearchChange("")
            }}
            placeholder={t("settingsNav.searchPlaceholder")}
            className="h-8 w-full rounded-full bg-[var(--ai4j-surface-0)] pr-7 pl-8 text-xs text-[var(--ai4j-text-primary)] ring-1 ring-[var(--ai4j-border-subtle)] placeholder:text-[var(--ai4j-text-dim)] transition-colors focus:ring-[var(--ai4j-accent)] focus:outline-none"
          />
          {searchQuery && <button type="button" onClick={() => onSearchChange("")} aria-label={t("common.clearSearch")} className="absolute top-1/2 right-2.5 -translate-y-1/2 rounded-full p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><X className="h-3 w-3" /></button>}
        </div>
      </div>
      <nav className="flex items-center gap-1 overflow-x-auto px-2.5 pb-2.5 sm:block sm:flex-1 sm:space-y-4 sm:overflow-y-auto sm:px-2.5 sm:pb-4">
        {RAIL_GROUPS.map((group) => {
          const visibleItems = group.items.filter((item) => !item.requiresUsagePanel || hasUsagePanel)
          return (
            <div key={group.key} data-testid={`settings-rail-group-${group.key}`} className="flex shrink-0 items-center gap-1 sm:block sm:space-y-0.5">
              <div className="hidden px-2.5 pb-1 text-xs font-medium text-[var(--ai4j-text-dim)] sm:block">
                {getSettingsRailGroupLabel(group.key, locale)}
              </div>
              {visibleItems.map(({ id, icon: Icon }) => {
                const selected = !hasQuery && activeSection === id
                const dotColor = id === SETTINGS_MODELS_ID && poolAlertCount > 0 ? "bg-rose-500" : id === SETTINGS_REMOTE_ID && remoteStatus?.enabled ? "bg-emerald-500" : undefined
                const status = dotColor && (id === SETTINGS_MODELS_ID ? t("settingsView.modelAlerts", { count: poolAlertCount }) : t("settingsView.remoteEnabled"))
                return (
                  <Tip key={id} content={status} side="right">
                    <button
                      aria-label={status ? `${getSettingsSectionLabel(id, locale)} · ${status}` : undefined}
                      type="button"
                      data-testid={`settings-nav-${id}`}
                      aria-current={selected ? "page" : undefined}
                      onClick={() => {
                        onSelectSection(id)
                        if (searchQuery) onSearchChange("")
                      }}
                      className={cn(
                        "flex shrink-0 items-center gap-2.5 rounded-lg px-2.5 py-1.5 text-left text-[13px] transition-colors duration-150 sm:w-full cursor-pointer",
                        selected
                          ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                          : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      <Icon className={cn("h-4 w-4 shrink-0 transition-colors", selected ? "text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-dim)]")} />
                      <span className="min-w-0 flex-1 truncate">{getSettingsSectionLabel(id, locale)}</span>
                      {dotColor && <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", dotColor)} />}
                    </button>
                  </Tip>
                )
              })}
            </div>
          )
        })}
      </nav>
    </aside>
  )
}
