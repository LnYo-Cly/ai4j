import { ArrowLeft, Brain, Cpu, Globe, Search, ShieldCheck, Sliders, Smartphone, X } from "lucide-react"
import { useTranslation } from "react-i18next"
import {
  SETTINGS_ABOUT_ID,
  SETTINGS_APPEARANCE_ID,
  SETTINGS_CENTER_ID,
  SETTINGS_COMPUTE_POOL_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_GENERAL_ID,
  SETTINGS_MEMORY_ID,
  SETTINGS_MODELS_ID,
  SETTINGS_REMOTE_ID,
  SETTINGS_SYSTEM_ID,
  SETTINGS_USAGE_ID,
  type SettingsGroupId,
} from "@/components/settings/settingsIds"
import { handleTitlebarMouseDown, isMacTauriDesktop, isTauriDesktop } from "@/components/WindowControls"
import { cn } from "@/lib/utils"
import type { RemoteAccessStatus, SettingsSectionDescriptor } from "@/types"

export {
  SETTINGS_ABOUT_ID,
  SETTINGS_APPEARANCE_ID,
  SETTINGS_CENTER_ID,
  SETTINGS_COMPUTE_POOL_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_GENERAL_ID,
  SETTINGS_MEMORY_ID,
  SETTINGS_MODELS_ID,
  SETTINGS_REMOTE_ID,
  SETTINGS_SYSTEM_ID,
  SETTINGS_USAGE_ID,
  type SettingsGroupId,
}

const GROUP_MAP: Record<string, SettingsGroupId> = {
  [SETTINGS_MODELS_ID]: SETTINGS_MODELS_ID, [SETTINGS_COMPUTE_POOL_ID]: SETTINGS_MODELS_ID, [SETTINGS_MEMORY_ID]: SETTINGS_MEMORY_ID,
  [SETTINGS_CENTER_ID]: SETTINGS_CENTER_ID, [SETTINGS_REMOTE_ID]: SETTINGS_REMOTE_ID, [SETTINGS_SYSTEM_ID]: SETTINGS_SYSTEM_ID,
  [SETTINGS_DOCTOR_ID]: SETTINGS_SYSTEM_ID, [SETTINGS_ABOUT_ID]: SETTINGS_SYSTEM_ID, [SETTINGS_USAGE_ID]: SETTINGS_SYSTEM_ID, network: SETTINGS_SYSTEM_ID,
}
export const resolveSettingsGroup = (sectionId?: string | null): SettingsGroupId => (sectionId && GROUP_MAP[sectionId]) || SETTINGS_GENERAL_ID

export interface SettingsSidebarProps {
  width: number; sections?: SettingsSectionDescriptor[]; activeId: string; searchQuery: string
  activeLocale?: string; remoteStatus: RemoteAccessStatus | null; poolAlertCount?: number
  hasAppearanceInSections?: boolean; onSelectSection: (id: string) => void; onSearchChange: (q: string) => void
  onBack?: () => void; isMac?: boolean
}

const NAV_GROUPS = [
  [SETTINGS_GENERAL_ID, "settings6.groupGeneral", Sliders], [SETTINGS_MODELS_ID, "settings6.groupModels", Cpu],
  [SETTINGS_MEMORY_ID, "settings6.groupMemory", Brain], [SETTINGS_CENTER_ID, "settings6.groupCenter", Globe],
  [SETTINGS_REMOTE_ID, "settings6.groupMobile", Smartphone], [SETTINGS_SYSTEM_ID, "settings6.groupSystem", ShieldCheck],
] as const

export function SettingsSidebar({ width, activeId, searchQuery, remoteStatus, poolAlertCount = 0, onSelectSection, onSearchChange, onBack, isMac }: SettingsSidebarProps) {
  const { t } = useTranslation()
  const activeGroup = resolveSettingsGroup(activeId)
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
            <span className="truncate">{t("harness.backToChat")}</span>
          </button>
        </div>
      ) : (
        <div className="flex h-12 shrink-0 items-center px-4"><span className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{t("settings.title")}</span></div>
      )}
      <div className="px-3 pb-2.5">
        <div className="relative">
          <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
          <input type="text" value={searchQuery} onChange={(e) => onSearchChange(e.target.value)} onKeyDown={(e) => {
            if (e.key !== "Escape" || !searchQuery) return
            e.preventDefault()
            e.stopPropagation()
            onSearchChange("")
          }} placeholder={t("settingsNav.searchPlaceholder")} className="h-8 w-full rounded-lg bg-[var(--ai4j-alpha-soft)] pr-7 pl-8 text-xs text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] transition-colors focus:bg-[var(--ai4j-surface-elevated)] focus:ring-1 focus:ring-[var(--ai4j-accent)] focus:outline-none" />
          {searchQuery && <button type="button" onClick={() => onSearchChange("")} aria-label={t("common.clearSearch")} className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><X className="h-3 w-3" /></button>}
        </div>
      </div>
      <nav className="flex items-center gap-1 overflow-x-auto px-2.5 pb-2.5 sm:block sm:flex-1 sm:space-y-1 sm:overflow-y-auto sm:px-2.5 sm:pb-4">
        {NAV_GROUPS.map(([id, labelKey, Icon]) => {
          const selected = !hasQuery && activeGroup === id
          const dotColor = id === SETTINGS_MODELS_ID && poolAlertCount > 0 ? "bg-rose-500" : id === SETTINGS_REMOTE_ID && remoteStatus?.enabled ? "bg-emerald-500" : undefined
          return (
            <button key={id} type="button" data-testid={`settings-nav-${id}`} onClick={() => {
              onSelectSection(id)
              if (searchQuery) onSearchChange("")
            }} className={cn("flex shrink-0 items-center gap-2.5 rounded-lg px-2.5 py-2 text-left text-[13px] transition-colors duration-150 sm:w-full cursor-pointer", selected ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
              <Icon className={cn("h-4 w-4 shrink-0 transition-colors", selected ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]")} />
              <span className="min-w-0 flex-1 truncate">{t(labelKey)}</span>
              {dotColor && <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", dotColor)} />}
            </button>
          )
        })}
      </nav>
    </aside>
  )
}
