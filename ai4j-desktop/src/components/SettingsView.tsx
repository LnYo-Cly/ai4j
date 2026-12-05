import {
  Activity,
  AlertCircle,
  Bell,
  BookOpen,
  Bot,
  Check,
  ChevronRight,
  Globe,
  Info,
  Languages,
  Network,
  Palette,
  Puzzle,
  Search,
  ShieldCheck,
  Sliders,
  Smartphone,
  X,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { RemoteAccessPanel } from "@/components/RemoteAccessPanel"
import { AboutUpdatesPanel } from "@/components/settings/AboutUpdatesPanel"
import { AppearanceSettingsPanel } from "@/components/settings/AppearanceSettingsPanel"
import { NetworkProxySettingsPanel } from "@/components/settings/NetworkProxySettingsPanel"
import { SettingsDoctorPanel } from "@/components/settings/SettingsDoctorPanel"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { setAppLanguage, type AppLocale } from "@/i18n"
import { localizeSettingsField, localizeSettingsSection } from "@/i18n/settingsSchema"
import { cn } from "@/lib/utils"
import type {
  DoctorExportResponse,
  DoctorReportResponse,
  RemoteAccessStatus,
  SettingsFieldDescriptor,
  SettingsSectionDescriptor,
  SettingsSnapshot,
  WebConfigSnapshot,
} from "@/types"

const APPEARANCE_SECTION_ID = "appearance"
const REMOTE_ACCESS_SECTION_ID = "__remote_access__"
const DOCTOR_SECTION_ID = "__doctor__"
const ABOUT_SECTION_ID = "__about__"

interface SettingsViewProps {
  client: DesktopDaemonClient
  connected?: boolean
  settings: SettingsSnapshot | null
  webConfig?: WebConfigSnapshot | null
  desktopNotificationsEnabled?: boolean
  onToggleDesktopNotifications?: (next: boolean) => void
  onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onOpenModels: () => void
  onToast?: (message: string) => void
  autoCheckUpdateToken?: number
  onConsumeUpdateCheckToken?: () => void
}

function SectionIcon({ icon }: { icon?: string }) {
  if (icon === "palette") return <Palette className="h-4 w-4" />
  if (icon === "bot") return <Bot className="h-4 w-4" />
  if (icon === "shield") return <ShieldCheck className="h-4 w-4" />
  if (icon === "globe") return <Globe className="h-4 w-4" />
  if (icon === "book") return <BookOpen className="h-4 w-4" />
  if (icon === "network") return <Network className="h-4 w-4" />
  if (icon === "puzzle") return <Puzzle className="h-4 w-4" />
  return <Sliders className="h-4 w-4" />
}

export function SettingsView({
  client,
  connected = true,
  settings,
  webConfig,
  desktopNotificationsEnabled = true,
  onToggleDesktopNotifications,
  onUpdateSection,
  onOpenModels,
  onToast,
  autoCheckUpdateToken = 0,
  onConsumeUpdateCheckToken,
}: SettingsViewProps) {
  const { t, i18n } = useTranslation()
  const activeLocale: AppLocale = i18n.language?.startsWith("en") ? "en" : "zh-CN"
  const sections = settings?.sections ?? []
  const [activeId, setActiveId] = useState<string>(sections[0]?.id ?? REMOTE_ACCESS_SECTION_ID)
  const [savingKey, setSavingKey] = useState<string | null>(null)
  const [savedToast, setSavedToast] = useState<string | null>(null)
  const [errorToast, setErrorToast] = useState<string | null>(null)
  const [searchQuery, setSearchQuery] = useState("")
  const [remoteStatus, setRemoteStatus] = useState<RemoteAccessStatus | null>(null)
  const [doctorReport, setDoctorReport] = useState<DoctorReportResponse | null>(null)
  const [doctorLoading, setDoctorLoading] = useState(false)
  const [doctorExporting, setDoctorExporting] = useState(false)
  const [doctorExportResult, setDoctorExportResult] = useState<DoctorExportResponse | null>(null)
  const [doctorError, setDoctorError] = useState<string | null>(null)

  useEffect(() => {
    let active = true
    void client.getRemoteStatus().then((st) => {
      if (active) setRemoteStatus(st)
    })
    return () => {
      active = false
    }
  }, [client])

  useEffect(() => {
    if (autoCheckUpdateToken > 0) {
      setActiveId(ABOUT_SECTION_ID)
      setSearchQuery("")
      onConsumeUpdateCheckToken?.()
    }
  }, [autoCheckUpdateToken, onConsumeUpdateCheckToken])

  useEffect(() => {
    if (
      activeId === APPEARANCE_SECTION_ID ||
      activeId === REMOTE_ACCESS_SECTION_ID ||
      activeId === DOCTOR_SECTION_ID ||
      activeId === ABOUT_SECTION_ID
    ) {
      return
    }
    if (sections.length > 0 && !sections.some((s) => s.id === activeId)) {
      setActiveId(sections[0].id)
    }
  }, [sections, activeId])

  const hasAppearanceInSections = sections.some((s) => s.id === APPEARANCE_SECTION_ID)
  const isAppearanceSectionActive = activeId === APPEARANCE_SECTION_ID
  const isRemoteSectionActive = activeId === REMOTE_ACCESS_SECTION_ID
  const isDoctorSectionActive = activeId === DOCTOR_SECTION_ID
  const isAboutSectionActive = activeId === ABOUT_SECTION_ID
  const railPane = useResizablePane("ai4j:pane:settings-rail", 208, 176, 320)
  const activeSection: SettingsSectionDescriptor | undefined =
    isAppearanceSectionActive || isRemoteSectionActive || isDoctorSectionActive || isAboutSectionActive
      ? undefined
      : (sections.find((s) => s.id === activeId) ?? sections[0])

  const runDoctorChecks = async () => {
    setDoctorLoading(true)
    setDoctorError(null)
    try {
      const report = await client.getDoctorReport()
      setDoctorReport(report)
    } catch (err) {
      setDoctorError(err instanceof Error ? err.message : String(err))
    } finally {
      setDoctorLoading(false)
    }
  }

  const handleExportDoctor = async () => {
    setDoctorExporting(true)
    setDoctorError(null)
    try {
      const res = await client.exportDoctorBundle()
      setDoctorExportResult(res)
      if (res.report) {
        setDoctorReport(res.report)
        const blob = new Blob([JSON.stringify(res.report, null, 2)], {
          type: "application/json;charset=utf-8",
        })
        const url = URL.createObjectURL(blob)
        const a = document.createElement("a")
        a.href = url
        a.download = res.fileName?.replace(/\.zip$/i, ".json") || "ai4j-doctor-report.json"
        document.body.appendChild(a)
        a.click()
        document.body.removeChild(a)
        URL.revokeObjectURL(url)
      }
      onToast?.(
        activeLocale === "en"
          ? `Exported redacted diagnostics${res.path ? `: ${res.path}` : ""}`
          : `已导出脱敏诊断包${res.path ? `：${res.path}` : ""}`,
      )
    } catch (err) {
      setDoctorError(err instanceof Error ? err.message : String(err))
    } finally {
      setDoctorExporting(false)
    }
  }

  useEffect(() => {
    if (isDoctorSectionActive && !doctorReport && !doctorLoading && connected) {
      void runDoctorChecks()
    }
  }, [isDoctorSectionActive, connected])

  const normalizedQuery = searchQuery.trim().toLowerCase()

  const searchResults = useMemo(() => {
    if (!normalizedQuery) return []
    const matches: Array<{ section: SettingsSectionDescriptor; field: SettingsFieldDescriptor }> = []
    for (const section of sections) {
      for (const field of section.fields) {
        const hay = `${section.title} ${section.namespace} ${field.label} ${field.key} ${field.description || ""}`.toLowerCase()
        if (hay.includes(normalizedQuery)) {
          matches.push({ section, field })
        }
      }
    }
    return matches
  }, [normalizedQuery, sections])

  const commitField = async (namespace: string, key: string, value: unknown) => {
    setSavingKey(`${namespace}.${key}`)
    setErrorToast(null)
    try {
      await onUpdateSection(namespace, { [key]: value })
      const savedText = t("settingsView.saved")
      setSavedToast(savedText)
      window.setTimeout(() => setSavedToast((cur) => (cur === savedText ? null : cur)), 1600)
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err)
      const errText = t("settingsView.saveFailed", { message: msg })
      setErrorToast(errText)
      window.setTimeout(() => setErrorToast((cur) => (cur === errText ? null : cur)), 3600)
    } finally {
      setSavingKey(null)
    }
  }

  const renderField = (section: SettingsSectionDescriptor, field: SettingsFieldDescriptor) => {
    const sectionValues = settings?.values?.[section.namespace] ?? {}
    const val = sectionValues[field.key]
    const busy = savingKey === `${section.namespace}.${field.key}`
    const inputKey = `${section.namespace}.${field.key}:${settings?.revision ?? 0}:${String(val ?? "")}`

    if (field.type === "boolean") {
      const checked = Boolean(val)
      return (
        <Switch
          checked={checked}
          disabled={busy}
          onCheckedChange={(next) => void commitField(section.namespace, field.key, next)}
        />
      )
    }

    if (field.type === "select" && field.options) {
      const selected = String(val ?? field.options[0] ?? "")
      if (field.options.length <= 4) {
        return (
          <SegmentedControl
            size="sm"
            disabled={busy}
            value={selected}
            options={field.options.map((opt) => ({ value: opt, label: opt }))}
            onValueChange={(next) => void commitField(section.namespace, field.key, next)}
          />
        )
      }
      return (
        <SelectMenu
          disabled={busy}
          value={selected}
          options={field.options}
          onValueChange={(next) => void commitField(section.namespace, field.key, next)}
          className="min-w-[140px]"
        />
      )
    }

    if (field.type === "number") {
      const initialNum = val !== undefined ? Number(val) : 0
      return (
        <input
          key={inputKey}
          type="number"
          disabled={busy}
          min={field.min}
          max={field.max}
          defaultValue={initialNum}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault()
              e.currentTarget.blur()
            }
          }}
          onBlur={(e) => {
            const num = Number(e.target.value)
            if (!Number.isNaN(num) && num !== initialNum) {
              void commitField(section.namespace, field.key, num)
            }
          }}
          className="h-[var(--ai4j-control-h)] w-24 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-right font-mono text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] transition-colors focus:bg-[var(--ai4j-surface-elevated)] focus:ring-[var(--ai4j-accent)]"
        />
      )
    }

    const initialStr = val !== undefined && val !== null ? String(val) : ""
    return (
      <input
        key={inputKey}
        type={field.type === "password" ? "password" : "text"}
        disabled={busy}
        defaultValue={initialStr}
        placeholder={
          field.type === "password"
            ? t("settingsView.passwordPlaceholder")
            : t("settingsView.unsetPlaceholder")
        }
        onKeyDown={(e) => {
          if (e.key === "Enter") {
            e.preventDefault()
            e.currentTarget.blur()
          }
        }}
        onBlur={(e) => {
          if (e.target.value !== initialStr) {
            void commitField(section.namespace, field.key, e.target.value)
          }
        }}
        className="h-[var(--ai4j-control-h)] w-56 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] transition-colors placeholder:text-[var(--ai4j-text-dim)] focus:bg-[var(--ai4j-surface-elevated)] focus:ring-[var(--ai4j-accent)]"
      />
    )
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] sm:flex-row">
      {/* Settings Section Sidebar (Horizontal scrollable tabs on mobile <640px, resizable vertical rail on sm+) */}
      <div
        style={{ ["--settings-rail-w" as string]: `${railPane.size}px` }}
        className="shrink-0 border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-2.5 sm:w-[var(--settings-rail-w)] sm:border-r sm:border-b-0 sm:p-3"
      >
        <div className="flex items-center gap-1 overflow-x-auto sm:block sm:space-y-0.5">
          {sections.map((s) => {
            const locSec = localizeSettingsSection(activeLocale, s.id, s.title, s.description)
            const isSelected = !normalizedQuery && (s.id === APPEARANCE_SECTION_ID ? isAppearanceSectionActive : activeSection?.id === s.id)
            return (
              <button
                key={s.id}
                type="button"
                onClick={() => {
                  setActiveId(s.id)
                  setSearchQuery("")
                }}
                className={cn(
                  "flex shrink-0 items-center gap-2 rounded-lg px-2.5 py-2 text-left text-[12.5px] transition-colors sm:w-full sm:gap-2.5 cursor-pointer",
                  isSelected
                    ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <SectionIcon icon={s.icon} />
                <span className="truncate">{locSec.title}</span>
              </button>
            )
          })}
          {!hasAppearanceInSections && (
            <button
              type="button"
              onClick={() => {
                setActiveId(APPEARANCE_SECTION_ID)
                setSearchQuery("")
              }}
              className={cn(
                "flex shrink-0 items-center gap-2 rounded-lg px-2.5 py-2 text-left text-[12.5px] transition-colors sm:w-full sm:gap-2.5 cursor-pointer",
                !normalizedQuery && isAppearanceSectionActive
                  ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Palette className="h-4 w-4 shrink-0" />
              <span className="min-w-0 flex-1 truncate">{t("appearance.navTitle")}</span>
            </button>
          )}
          <button
            type="button"
            onClick={() => {
              setActiveId(REMOTE_ACCESS_SECTION_ID)
              setSearchQuery("")
            }}
            className={cn(
              "flex shrink-0 items-center gap-2 rounded-lg px-2.5 py-2 text-left text-[12.5px] transition-colors sm:w-full sm:gap-2.5 cursor-pointer",
              !normalizedQuery && isRemoteSectionActive
                ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-white/[0.08] dark:text-zinc-100"
                : "text-zinc-500 hover:bg-zinc-100/60 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-white/[0.04] dark:hover:text-zinc-200",
            )}
          >
            <Smartphone className="h-4 w-4 shrink-0" />
            <span className="min-w-0 flex-1 truncate">{t("settingsView.remoteAccessNav")}</span>
            {remoteStatus?.enabled && (
              <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-emerald-500" />
            )}
          </button>
          <button
            type="button"
            onClick={() => {
              setActiveId(DOCTOR_SECTION_ID)
              setSearchQuery("")
            }}
            className={cn(
              "flex shrink-0 items-center gap-2 rounded-lg px-2.5 py-2 text-left text-[12.5px] transition-colors sm:w-full sm:gap-2.5 cursor-pointer",
              !normalizedQuery && isDoctorSectionActive
                ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-white/[0.08] dark:text-zinc-100"
                : "text-zinc-500 hover:bg-zinc-100/60 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-white/[0.04] dark:hover:text-zinc-200",
            )}
          >
            <Activity className="h-4 w-4 shrink-0" />
            <span className="min-w-0 flex-1 truncate">
              {activeLocale === "en" ? "Diagnostics (Doctor)" : "环境诊断 (Doctor)"}
            </span>
          </button>
          <button
            type="button"
            onClick={() => {
              setActiveId(ABOUT_SECTION_ID)
              setSearchQuery("")
            }}
            className={cn(
              "flex shrink-0 items-center gap-2 rounded-lg px-2.5 py-2 text-left text-[12.5px] transition-colors sm:w-full sm:gap-2.5 cursor-pointer",
              !normalizedQuery && isAboutSectionActive
                ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-white/[0.08] dark:text-zinc-100"
                : "text-zinc-500 hover:bg-zinc-100/60 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-white/[0.04] dark:hover:text-zinc-200",
            )}
          >
            <Info className="h-4 w-4 shrink-0" />
            <span className="min-w-0 flex-1 truncate">
              {activeLocale === "en" ? "About & Updates" : "关于与更新"}
            </span>
          </button>
        </div>
        <div className="mt-3 hidden border-t border-zinc-100 pt-3 sm:block dark:border-white/[0.07]">
          <button
            type="button"
            onClick={onOpenModels}
            className="flex w-full items-center justify-between rounded-lg px-2.5 py-2 text-[12.5px] text-zinc-500 transition-colors hover:bg-zinc-100/60 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-white/[0.04] dark:hover:text-zinc-200 cursor-pointer"
          >
            <span>{t("sidebar.modelsAndGateway")}</span>
            <ChevronRight className="h-3.5 w-3.5 text-zinc-400" />
          </button>
        </div>
      </div>
      <ResizeHandle
        edge="grow-right"
        currentSize={railPane.size}
        minSize={176}
        maxSize={320}
        onResize={railPane.setSize}
        onReset={railPane.resetSize}
        className="hidden sm:block"
      />

      {/* Active Section Panel */}
      <div className="min-w-0 flex-1 overflow-y-auto px-[var(--ai4j-panel-px)] py-5 sm:px-8 sm:py-6">
        {isAppearanceSectionActive && !normalizedQuery ? (
          <AppearanceSettingsPanel settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} />
        ) : activeSection?.id === "network" && !normalizedQuery ? (
          <NetworkProxySettingsPanel client={client} connected={connected} settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} />
        ) : isRemoteSectionActive && !normalizedQuery ? (
          <div className="mx-auto max-w-2xl">
            <RemoteAccessPanel
              client={client}
              connected={connected}
              onStatusChange={setRemoteStatus}
              onToast={onToast}
            />
          </div>
        ) : isAboutSectionActive && !normalizedQuery ? (
          <AboutUpdatesPanel
            autoCheckToken={autoCheckUpdateToken}
            onToast={onToast}
          />
        ) : isDoctorSectionActive && !normalizedQuery ? (
          <SettingsDoctorPanel
            activeLocale={activeLocale}
            doctorReport={doctorReport}
            doctorLoading={doctorLoading}
            doctorExporting={doctorExporting}
            doctorExportResult={doctorExportResult}
            doctorError={doctorError}
            onRunChecks={() => void runDoctorChecks()}
            onExportDoctor={() => void handleExportDoctor()}
          />
        ) : activeSection ? (
          <div className="mx-auto max-w-2xl space-y-4">
            {/* Appearance & Display Language + Desktop Notifications + Mobile Remote Quick Entry Card */}
            {!normalizedQuery && activeSection.id === sections[0]?.id && (
              <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
                <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                  <div className="min-w-[180px] flex-1">
                    <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-800 dark:text-zinc-100">
                      <Languages className="h-3.5 w-3.5 text-blue-500 dark:text-blue-400" />
                      <span>{t("settings.displayLanguage")}</span>
                    </div>
                    <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-zinc-400">
                      {t("settings.displayLanguageDesc")}
                    </div>
                  </div>
                  <SegmentedControl<"zh-CN" | "en">
                    size="sm"
                    value={activeLocale === "en" ? "en" : "zh-CN"}
                    onValueChange={(code) => setAppLanguage(code)}
                    options={[
                      { value: "zh-CN", label: t("settingsView.localeZh") },
                      { value: "en", label: "English" },
                    ]}
                  />
                </div>
                {onToggleDesktopNotifications && (
                  <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                    <div className="min-w-[180px] flex-1">
                      <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-800 dark:text-zinc-100">
                        <Bell className="h-3.5 w-3.5 text-indigo-500 dark:text-indigo-400" />
                        <span>{t("settings.desktopNotifications")}</span>
                      </div>
                      <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-zinc-400">
                        {typeof window !== "undefined" &&
                        "Notification" in window &&
                        Notification.permission === "denied"
                          ? t("settings.desktopNotificationsDenied")
                          : t("settings.desktopNotificationsDesc")}
                      </div>
                    </div>
                    <Switch
                      checked={desktopNotificationsEnabled}
                      onCheckedChange={(next) => onToggleDesktopNotifications(next)}
                    />
                  </div>
                )}
                <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                  <div className="min-w-[180px] flex-1">
                    <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-800 dark:text-zinc-100">
                      <Smartphone className="h-3.5 w-3.5 text-emerald-500 dark:text-emerald-400" />
                      <span>{t("settingsView.remote.title")}</span>
                      <span
                        className={cn(
                          "rounded-full px-1.5 py-0.5 font-mono text-[10px]",
                          remoteStatus?.enabled
                            ? "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300"
                            : "bg-zinc-100 text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400",
                        )}
                      >
                        {remoteStatus?.enabled ? t("common.enabled") : "127.0.0.1"}
                      </span>
                    </div>
                    <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-zinc-400">
                      {t("settingsView.remoteAccessQuickDesc")}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => setActiveId(REMOTE_ACCESS_SECTION_ID)}
                    className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/85 bg-zinc-50 px-2.5 py-1.5 text-[12px] font-medium text-zinc-700 transition-colors hover:border-zinc-300 hover:bg-zinc-100 hover:text-zinc-900 dark:border-white/[0.08] dark:bg-zinc-900 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
                  >
                    <span>{t("settingsView.remoteAccessManage")}</span>
                    <ChevronRight className="h-3.5 w-3.5 text-zinc-400" />
                  </button>
                </div>
              </div>
            )}
            {/* Filter Search Bar across all settings */}
            <div className="flex items-center gap-2.5">
              <div className="relative flex-1">
                <Search className="pointer-events-none absolute top-1/2 left-3 h-3.5 w-3.5 -translate-y-1/2 text-zinc-400" />
                <input
                  type="text"
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  placeholder={t("settingsView.searchPlaceholder")}
                  className="h-9 w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] pr-8 pl-9 text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] transition-colors focus:border-[var(--ai4j-accent)] focus:outline-none"
                />
                {searchQuery && (
                  <button
                    type="button"
                    onClick={() => setSearchQuery("")}
                    aria-label={t("common.clearSearch")}
                    className="absolute top-1/2 right-2.5 -translate-y-1/2 rounded-md p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                  >
                    <X className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
              {savedToast && (
                <span className="inline-flex shrink-0 items-center gap-1 text-[12px] text-emerald-600 dark:text-emerald-400">
                  <Check className="h-3.5 w-3.5" />
                  <span>{savedToast}</span>
                </span>
              )}
            </div>

            {errorToast && (
              <div className="flex items-center justify-between gap-2 rounded-xl border border-rose-200/90 bg-rose-50/80 px-3.5 py-2 text-[12px] text-rose-700 dark:border-rose-900/60 dark:bg-rose-500/12 dark:text-rose-300">
                <div className="flex min-w-0 items-center gap-2">
                  <AlertCircle className="h-3.5 w-3.5 shrink-0" />
                  <span className="truncate">{errorToast}</span>
                </div>
                <button
                  type="button"
                  onClick={() => setErrorToast(null)}
                  className="shrink-0 rounded p-0.5 hover:bg-rose-100 dark:hover:bg-rose-900/50 cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              </div>
            )}

            {normalizedQuery ? (
              <div className="space-y-3">
                <div className="flex items-center justify-between px-1 text-[12px] text-zinc-400">
                  <span>{t("settingsView.searchResultsTitle")}</span>
                  <span className="font-mono">
                    {t("settingsView.searchMatchCount", { count: searchResults.length })}
                  </span>
                </div>
                {searchResults.length === 0 ? (
                  <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-6 py-12 text-center">
                    <p className="text-[13px] text-zinc-500 dark:text-zinc-400">
                      {t("settingsView.noSearchMatch", { query: searchQuery })}
                    </p>
                    <button
                      type="button"
                      onClick={() => setSearchQuery("")}
                      className="mt-2 text-[12px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                    >
                      {t("common.clearSearch")}
                    </button>
                  </div>
                ) : (
                  <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] divide-y divide-[var(--ai4j-border-subtle)]">
                    {searchResults.map(({ section, field }) => (
                      <div key={`${section.namespace}.${field.key}`} className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                        <div className="min-w-[180px] flex-1">
                          <div className="flex items-center gap-2">
                            <span className="text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-800 dark:text-zinc-100">
                              {field.label}
                            </span>
                            <span className="rounded-md bg-zinc-100 px-1.5 py-0.5 text-[10.5px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                              {section.title}
                            </span>
                          </div>
                          {field.description && (
                            <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-zinc-400">
                              {field.description}
                            </div>
                          )}
                        </div>
                        <div className="shrink-0">{renderField(section, field)}</div>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            ) : (
              <>
                <div className="flex items-center justify-between px-1">
                  <div>
                    <h2 className="text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
                      {localizeSettingsSection(activeLocale, activeSection.id, activeSection.title, activeSection.description).title}
                    </h2>
                    {activeSection.description && (
                      <p className="mt-0.5 text-[12px] text-zinc-400">
                        {localizeSettingsSection(activeLocale, activeSection.id, activeSection.title, activeSection.description).description}
                      </p>
                    )}
                  </div>
                </div>

                {activeSection.namespace === "web" && webConfig && (
                  <div className="px-1 text-[12px] text-zinc-500 dark:text-zinc-400">
                    {t("settingsView.webStrategySummary", {
                      searchMode: webConfig.searchMode,
                      clientProvider: webConfig.effectiveClientSearchProvider,
                      fetchProvider: webConfig.fetchProvider,
                    })}
                  </div>
                )}

                <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] divide-y divide-[var(--ai4j-border-subtle)]">
                  {activeSection.fields.map((field) => {
                    const locField = localizeSettingsField(activeLocale, activeSection.id, field.key, field.label, field.description)
                    return (
                      <div key={field.key} className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                        <div className="min-w-[180px] flex-1">
                          <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-zinc-800 dark:text-zinc-100">
                            {locField.label}
                          </div>
                          {locField.description && (
                            <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-zinc-400">
                              {locField.description}
                            </div>
                          )}
                        </div>
                        <div className="shrink-0">{renderField(activeSection, field)}</div>
                      </div>
                    )
                  })}
                </div>
              </>
            )}
          </div>
        ) : (
          <div className="text-[12px] text-zinc-400">{t("common.loading")}</div>
        )}
      </div>
    </div>
  )
}
