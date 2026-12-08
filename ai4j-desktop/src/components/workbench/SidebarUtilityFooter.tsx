import { BookOpen, Languages, Moon, Puzzle, Settings, Sun } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Tip } from "@/components/ui/tooltip"
import { toggleAppLanguage } from "@/i18n"
import { cn } from "@/lib/utils"
import type { NavPage } from "@/types"

interface SidebarUtilityFooterProps {
  open: boolean
  navPage: NavPage
  connected: boolean
  theme: "light" | "dark"
  isEn: boolean
  enabledPluginCount: number
  knowledgeDirtyCount: number
  onSelectNav: (page: NavPage) => void
  onToggleTheme: () => void
}

export function SidebarUtilityFooter({
  open,
  navPage,
  connected,
  theme,
  isEn,
  enabledPluginCount,
  knowledgeDirtyCount,
  onSelectNav,
  onToggleTheme,
}: SidebarUtilityFooterProps) {
  const { t } = useTranslation()

  return (
    <div
      className={cn(
        "flex shrink-0 border-t border-[var(--ai4j-border-subtle)]",
        open ? "flex-col gap-1 px-2.5 py-2" : "flex-col items-center gap-1.5 px-2 py-2.5",
      )}
    >
      {open ? (
        <>
          <div className="grid grid-cols-3 gap-1">
            <button
              type="button"
              data-testid="nav-utility-knowledge"
              onClick={() => onSelectNav("knowledge")}
              className={cn(
                "relative flex h-8 items-center justify-center gap-1.5 rounded-lg px-2 text-[12px] transition-colors cursor-pointer",
                navPage === "knowledge"
                  ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <BookOpen className="h-3.5 w-3.5 shrink-0" />
              <span className="truncate">{t("iceberg.navKnowledge")}</span>
              {knowledgeDirtyCount > 0 && (
                <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500" />
              )}
            </button>
            <button
              type="button"
              data-testid="nav-utility-capabilities"
              onClick={() => onSelectNav("plugins")}
              title={`${t("sidebar.pluginsAndSkills")}${enabledPluginCount > 0 ? ` (${enabledPluginCount})` : ""}`}
              className={cn(
                "flex h-8 items-center justify-center gap-1.5 rounded-lg px-2 text-[12px] transition-colors cursor-pointer",
                navPage === "plugins"
                  ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Puzzle className="h-3.5 w-3.5 shrink-0" />
              <span className="truncate">{t("iceberg.navCapabilities")}</span>
            </button>
            <button
              type="button"
              data-testid="nav-utility-settings"
              onClick={() => onSelectNav("settings")}
              title={connected ? t("sidebar.daemonConnected") : t("sidebar.daemonReconnecting")}
              className={cn(
                "flex h-8 items-center justify-center gap-1.5 rounded-lg px-2 text-[12px] transition-colors cursor-pointer",
                navPage === "settings"
                  ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Settings className="h-3.5 w-3.5 shrink-0" />
              <span className="truncate">{t("iceberg.navSettings")}</span>
              <span
                className={cn(
                  "h-1.5 w-1.5 shrink-0 rounded-full",
                  connected ? "bg-emerald-500" : "bg-amber-400",
                )}
              />
            </button>
          </div>
          <div className="flex items-center justify-between px-0.5">
            <span className="truncate text-[11px] text-[var(--ai4j-text-dim)]">
              {connected ? t("sidebar.daemonConnected") : t("sidebar.daemonReconnecting")}
            </span>
            <div className="flex shrink-0 items-center gap-0.5">
              <Tip content={t("common.switchLanguage")}>
                <button
                  type="button"
                  onClick={() => toggleAppLanguage()}
                  aria-label={t("common.switchLanguage")}
                  className="inline-flex h-7 items-center gap-1 rounded-lg px-1.5 font-mono text-[11px] font-medium text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
                >
                  <Languages className="h-3.5 w-3.5" />
                  <span>{isEn ? "EN" : "中"}</span>
                </button>
              </Tip>
              <Tip content={t("common.toggleTheme")}>
                <button
                  type="button"
                  onClick={onToggleTheme}
                  aria-label={t("common.toggleTheme")}
                  className="flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
                >
                  {theme === "light" ? <Moon className="h-3.5 w-3.5" /> : <Sun className="h-3.5 w-3.5" />}
                </button>
              </Tip>
            </div>
          </div>
        </>
      ) : (
        <>
          <Tip content={t("iceberg.navKnowledge")} side="right">
            <button
              type="button"
              onClick={() => onSelectNav("knowledge")}
              aria-label={t("iceberg.navKnowledge")}
              className={cn(
                "relative flex h-9 w-9 items-center justify-center rounded-xl transition-colors active:scale-95 cursor-pointer",
                navPage === "knowledge"
                  ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <BookOpen className="h-4 w-4" />
              {knowledgeDirtyCount > 0 && (
                <span className="absolute top-1.5 right-1.5 h-1.5 w-1.5 rounded-full bg-amber-500" />
              )}
            </button>
          </Tip>
          <Tip content={t("iceberg.navCapabilities")} side="right">
            <button
              type="button"
              onClick={() => onSelectNav("plugins")}
              aria-label={t("iceberg.navCapabilities")}
              className={cn(
                "flex h-9 w-9 items-center justify-center rounded-xl transition-colors active:scale-95 cursor-pointer",
                navPage === "plugins"
                  ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Puzzle className="h-4 w-4" />
            </button>
          </Tip>
          <Tip content={t("common.switchLanguage")} side="right">
            <button
              type="button"
              onClick={() => toggleAppLanguage()}
              aria-label={t("common.switchLanguage")}
              className="flex h-9 w-9 items-center justify-center rounded-xl font-mono text-[11px] font-semibold text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
            >
              {isEn ? "EN" : "中"}
            </button>
          </Tip>
          <Tip content={t("common.toggleTheme")} side="right">
            <button
              type="button"
              onClick={onToggleTheme}
              aria-label={t("common.toggleTheme")}
              className="flex h-9 w-9 items-center justify-center rounded-xl text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
            >
              {theme === "light" ? <Moon className="h-4 w-4" /> : <Sun className="h-4 w-4" />}
            </button>
          </Tip>
          <Tip content={t("sidebar.settings")} side="right">
            <button
              type="button"
              onClick={() => onSelectNav("settings")}
              aria-label={t("sidebar.settings")}
              className={cn(
                "relative flex h-9 w-9 items-center justify-center rounded-xl transition-colors active:scale-95 cursor-pointer",
                navPage === "settings"
                  ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Settings className="h-4 w-4" />
              <span
                className={cn(
                  "absolute right-1.5 bottom-1.5 h-2 w-2 rounded-full ring-2 ring-[var(--ai4j-surface-1)]",
                  connected ? "bg-emerald-500" : "bg-amber-400",
                )}
              />
            </button>
          </Tip>
        </>
      )}
    </div>
  )
}
