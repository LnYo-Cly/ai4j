import {
  Activity,
  ArrowLeft,
  BarChart3,
  BookOpen,
  Bot,
  Cpu,
  Globe,
  Info,
  Network,
  Palette,
  Puzzle,
  Search,
  Settings,
  ShieldCheck,
  Sliders,
  Smartphone,
  X,
} from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { handleTitlebarMouseDown, isMacTauriDesktop } from "@/components/WindowControls"
import type { AppLocale } from "@/i18n"
import { localizeSettingsSection } from "@/i18n/settingsSchema"
import { cn } from "@/lib/utils"
import type { RemoteAccessStatus, SettingsSectionDescriptor } from "@/types"

export const SETTINGS_APPEARANCE_ID = "appearance"
export const SETTINGS_MODELS_ID = "__models__"
export const SETTINGS_USAGE_ID = "__usage__"
export const SETTINGS_REMOTE_ID = "__remote_access__"
export const SETTINGS_DOCTOR_ID = "__doctor__"
export const SETTINGS_ABOUT_ID = "__about__"

export interface SettingsNavItem {
  id: string
  label: string
  icon: React.ReactNode
  dotColor?: string
}

export interface SettingsExtraNavGroup {
  key: string
  title: string
  appendTo?: "general" | "modelsAi" | "dataSystem"
  items: SettingsNavItem[]
}

interface SettingsSidebarProps {
  width: number
  sections: SettingsSectionDescriptor[]
  activeId: string
  searchQuery: string
  activeLocale: AppLocale
  remoteStatus: RemoteAccessStatus | null
  hasAppearanceInSections: boolean
  extraGroups?: SettingsExtraNavGroup[]
  onSelectSection: (id: string) => void
  onSearchChange: (q: string) => void
  onBackToWorkbench?: () => void
}

function SchemaSectionIcon({ icon }: { icon?: string }) {
  const cls = "h-4 w-4 shrink-0"
  switch (icon) {
    case "globe":
      return <Globe className={cls} />
    case "shield":
      return <ShieldCheck className={cls} />
    case "bot":
      return <Bot className={cls} />
    case "book":
      return <BookOpen className={cls} />
    case "network":
      return <Network className={cls} />
    case "puzzle":
      return <Puzzle className={cls} />
    case "palette":
      return <Palette className={cls} />
    case "sliders":
      return <Sliders className={cls} />
    default:
      return <Settings className={cls} />
  }
}

interface NavRowItem {
  id: string
  label: string
  icon: React.ReactNode
  dotColor?: string
}

export function SettingsSidebar({
  width,
  sections,
  activeId,
  searchQuery,
  activeLocale,
  remoteStatus,
  hasAppearanceInSections,
  extraGroups,
  onSelectSection,
  onSearchChange,
  onBackToWorkbench,
}: SettingsSidebarProps) {
  const { t } = useTranslation()
  const isMacTauri = isMacTauriDesktop()
  const normalizedQuery = searchQuery.trim().toLowerCase()

  const generalItems: NavRowItem[] = []
  const modelsAiItems: NavRowItem[] = []
  const dataSystemItems: NavRowItem[] = []

  // First schema section goes to General; network/web/tools/agent go to Models & AI
  sections.forEach((sec, index) => {
    const loc = localizeSettingsSection(activeLocale, sec.id, sec.title, sec.description)
    const item: NavRowItem = {
      id: sec.id,
      label: loc.title,
      icon: <SchemaSectionIcon icon={sec.icon} />,
    }
    if (sec.id === SETTINGS_APPEARANCE_ID || sec.id === "appearance") {
      generalItems.push(item)
    } else if (index === 0 || sec.id === "general") {
      generalItems.unshift(item)
    } else {
      modelsAiItems.push(item)
    }
  })

  if (!hasAppearanceInSections) {
    generalItems.push({
      id: SETTINGS_APPEARANCE_ID,
      label: t("appearance.navTitle"),
      icon: <Palette className="h-4 w-4 shrink-0" />,
    })
  }

  // Models & Gateway leads the Models & AI group
  modelsAiItems.unshift({
    id: SETTINGS_MODELS_ID,
    label: t("sidebar.modelsAndGateway"),
    icon: <Cpu className="h-4 w-4 shrink-0" />,
  })

  dataSystemItems.push(
    {
      id: SETTINGS_USAGE_ID,
      label: t("settingsNav.usageAndCost"),
      icon: <BarChart3 className="h-4 w-4 shrink-0" />,
    },
    {
      id: SETTINGS_REMOTE_ID,
      label: t("settingsView.remoteAccessNav"),
      icon: <Smartphone className="h-4 w-4 shrink-0" />,
      dotColor: remoteStatus?.enabled ? "bg-emerald-500" : undefined,
    },
    {
      id: SETTINGS_DOCTOR_ID,
      label: t("settingsNav.diagnostics"),
      icon: <Activity className="h-4 w-4 shrink-0" />,
    },
    {
      id: SETTINGS_ABOUT_ID,
      label: t("settingsNav.aboutUpdates"),
      icon: <Info className="h-4 w-4 shrink-0" />,
    },
  )

  const standaloneExtraGroups: Array<{ key: string; title: string; items: NavRowItem[] }> = []
  for (const eg of extraGroups ?? []) {
    if (eg.appendTo === "general") generalItems.push(...eg.items)
    else if (eg.appendTo === "modelsAi") modelsAiItems.push(...eg.items)
    else if (eg.appendTo === "dataSystem") dataSystemItems.push(...eg.items)
    else standaloneExtraGroups.push({ key: eg.key, title: eg.title, items: eg.items })
  }

  const groups = [
    { key: "general", title: t("settingsNav.groupGeneral"), items: generalItems },
    { key: "modelsAi", title: t("settingsNav.groupModelsAi"), items: modelsAiItems },
    ...standaloneExtraGroups,
    { key: "dataSystem", title: t("settingsNav.groupDataSystem"), items: dataSystemItems },
  ].filter((g) => g.items.length > 0)

  const renderNavButton = (item: NavRowItem) => {
    const selected = !normalizedQuery && activeId === item.id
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
          "flex shrink-0 items-center gap-2.5 rounded-lg px-2.5 py-[7px] text-left text-[12.5px] transition-colors sm:w-full cursor-pointer",
          selected
            ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
            : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
        )}
      >
        <span
          className={cn(
            "shrink-0 transition-colors",
            selected ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]",
          )}
        >
          {item.icon}
        </span>
        <span className="min-w-0 flex-1 truncate">{item.label}</span>
        {item.dotColor && <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", item.dotColor)} />}
      </button>
    )
  }

  return (
    <aside
      style={{ ["--settings-rail-w" as string]: `${width}px` }}
      className="flex shrink-0 flex-col border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] select-none sm:h-full sm:w-[var(--settings-rail-w)] sm:border-r sm:border-b-0"
    >
      {/* Dedicated macOS traffic-light safe inset (36px) so Back button aligns flush-left below traffic lights */}
      {isMacTauri && (
        <div
          data-macos-titlebar-inset="true"
          data-tauri-drag-region
          onMouseDown={handleTitlebarMouseDown}
          className="h-9 w-full shrink-0 select-none"
        />
      )}

      {/* Top Bar with Back-to-App + Tauri Drag Region */}
      <div
        data-tauri-drag-region
        onMouseDown={handleTitlebarMouseDown}
        className={cn(
          "flex shrink-0 items-center gap-2 px-3",
          isMacTauri ? "h-10" : "h-12",
        )}
      >
        {onBackToWorkbench ? (
          <button
            type="button"
            data-testid="settings-back-to-workbench"
            onClick={onBackToWorkbench}
            className="inline-flex items-center gap-1.5 rounded-lg px-2 py-1.5 text-[12.5px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] active:scale-[0.98] cursor-pointer"
          >
            <ArrowLeft className="h-3.5 w-3.5 shrink-0" />
            <span>{t("settingsNav.backToApp")}</span>
          </button>
        ) : (
          <span className="px-1.5 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("settings.title")}
          </span>
        )}
      </div>

      {/* Pinned Global Settings Search Input */}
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

      {/* Grouped Navigation Items */}
      <nav className="flex items-center gap-1 overflow-x-auto px-2.5 pb-2.5 sm:block sm:flex-1 sm:space-y-4 sm:overflow-y-auto sm:px-2.5 sm:pb-4">
        {groups.map((group) => (
          <div key={group.key} className="flex items-center gap-1 sm:block">
            <div className="hidden px-2.5 pb-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase sm:block">
              {group.title}
            </div>
            <div className="flex items-center gap-1 sm:block sm:space-y-0.5">
              {group.items.map(renderNavButton)}
            </div>
          </div>
        ))}
      </nav>
    </aside>
  )
}
