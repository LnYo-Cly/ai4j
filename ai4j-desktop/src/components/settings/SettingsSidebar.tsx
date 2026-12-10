import { Brain, Cpu, Globe, Search, ShieldCheck, Sliders, Smartphone, X } from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import type { RemoteAccessStatus, SettingsSectionDescriptor } from "@/types"

export const SETTINGS_GENERAL_ID = "general"
export const SETTINGS_APPEARANCE_ID = "appearance"
export const SETTINGS_MODELS_ID = "__models__"
export const SETTINGS_COMPUTE_POOL_ID = "__compute_pool__"
export const SETTINGS_MEMORY_ID = "__memory__"
export const SETTINGS_CENTER_ID = "__center__"
export const SETTINGS_REMOTE_ID = "__remote_access__"
export const SETTINGS_SYSTEM_ID = "__system__"
export const SETTINGS_DOCTOR_ID = "__doctor__"
export const SETTINGS_ABOUT_ID = "__about__"
export const SETTINGS_USAGE_ID = "__usage__"

export type SettingsGroupId =
  | typeof SETTINGS_GENERAL_ID
  | typeof SETTINGS_MODELS_ID
  | typeof SETTINGS_MEMORY_ID
  | typeof SETTINGS_CENTER_ID
  | typeof SETTINGS_REMOTE_ID
  | typeof SETTINGS_SYSTEM_ID

export function resolveSettingsGroup(sectionId?: string | null): SettingsGroupId {
  if (!sectionId) return SETTINGS_GENERAL_ID
  if (sectionId === SETTINGS_MODELS_ID || sectionId === SETTINGS_COMPUTE_POOL_ID) return SETTINGS_MODELS_ID
  if (sectionId === SETTINGS_MEMORY_ID) return SETTINGS_MEMORY_ID
  if (sectionId === SETTINGS_CENTER_ID) return SETTINGS_CENTER_ID
  if (sectionId === SETTINGS_REMOTE_ID) return SETTINGS_REMOTE_ID
  if (
    sectionId === SETTINGS_SYSTEM_ID ||
    sectionId === SETTINGS_DOCTOR_ID ||
    sectionId === SETTINGS_ABOUT_ID ||
    sectionId === SETTINGS_USAGE_ID ||
    sectionId === "network"
  ) {
    return SETTINGS_SYSTEM_ID
  }
  return SETTINGS_GENERAL_ID
}

export interface SettingsSidebarProps {
  width: number
  sections?: SettingsSectionDescriptor[]
  activeId: string
  searchQuery: string
  activeLocale?: string
  remoteStatus: RemoteAccessStatus | null
  poolAlertCount?: number
  hasAppearanceInSections?: boolean
  onSelectSection: (id: string) => void
  onSearchChange: (q: string) => void
}

interface NavGroupItem {
  id: SettingsGroupId
  label: string
  icon: React.ReactNode
  dotColor?: string
}

export function SettingsSidebar({
  width,
  activeId,
  searchQuery,
  remoteStatus,
  poolAlertCount = 0,
  onSelectSection,
  onSearchChange,
}: SettingsSidebarProps) {
  const { t } = useTranslation()
  const normalizedQuery = searchQuery.trim().toLowerCase()
  const activeGroup = resolveSettingsGroup(activeId)

  const items: NavGroupItem[] = [
    { id: SETTINGS_GENERAL_ID, label: t("settings6.groupGeneral"), icon: <Sliders className="h-4 w-4 shrink-0" /> },
    {
      id: SETTINGS_MODELS_ID,
      label: t("settings6.groupModels"),
      icon: <Cpu className="h-4 w-4 shrink-0" />,
      dotColor: poolAlertCount > 0 ? "bg-rose-500" : undefined,
    },
    { id: SETTINGS_MEMORY_ID, label: t("settings6.groupMemory"), icon: <Brain className="h-4 w-4 shrink-0" /> },
    { id: SETTINGS_CENTER_ID, label: t("settings6.groupCenter"), icon: <Globe className="h-4 w-4 shrink-0" /> },
    {
      id: SETTINGS_REMOTE_ID,
      label: t("settings6.groupMobile"),
      icon: <Smartphone className="h-4 w-4 shrink-0" />,
      dotColor: remoteStatus?.enabled ? "bg-emerald-500" : undefined,
    },
    { id: SETTINGS_SYSTEM_ID, label: t("settings6.groupSystem"), icon: <ShieldCheck className="h-4 w-4 shrink-0" /> },
  ]

  return (
    <aside
      data-testid="settings-stage-sidebar"
      style={{ ["--settings-rail-w" as string]: `${width}px` }}
      className="flex shrink-0 flex-col border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] select-none sm:h-full sm:w-[var(--settings-rail-w)] sm:border-r sm:border-b-0"
    >
      <div className="flex h-12 shrink-0 items-center px-4">
        <span className="text-[13.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
          {t("settings.title")}
        </span>
      </div>

      <div className="px-3 pb-2.5">
        <div className="relative">
          <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-[var(--ai4j-text-dim)]" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => onSearchChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Escape" && searchQuery) {
                e.stopPropagation()
                onSearchChange("")
              }
            }}
            placeholder={t("settingsNav.searchPlaceholder")}
            className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] pr-7 pl-8 text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] transition-colors focus:border-[var(--ai4j-accent)] focus:outline-none"
          />
          {searchQuery && (
            <button
              type="button"
              onClick={() => onSearchChange("")}
              aria-label={t("common.clearSearch")}
              className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <X className="h-3 w-3" />
            </button>
          )}
        </div>
      </div>

      <nav className="flex items-center gap-1 overflow-x-auto px-2.5 pb-2.5 sm:block sm:flex-1 sm:space-y-1 sm:overflow-y-auto sm:px-2.5 sm:pb-4">
        {items.map((item) => {
          const selected = !normalizedQuery && activeGroup === item.id
          return (
            <button
              key={item.id}
              type="button"
              data-testid={`settings-nav-${item.id}`}
              onClick={() => {
                onSelectSection(item.id)
                if (searchQuery) onSearchChange("")
              }}
              className={cn(
                "flex shrink-0 items-center gap-2.5 rounded-lg px-2.5 py-2 text-left text-[12.5px] transition-colors sm:w-full cursor-pointer",
                selected
                  ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <span className={cn("shrink-0 transition-colors", selected ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]")}>
                {item.icon}
              </span>
              <span className="min-w-0 flex-1 truncate">{item.label}</span>
              {item.dotColor && <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", item.dotColor)} />}
            </button>
          )
        })}
      </nav>
    </aside>
  )
}
