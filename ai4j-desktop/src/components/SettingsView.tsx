import {
  AlertCircle,
  Bell,
  Check,
  ChevronRight,
  Languages,
  Smartphone,
  Users,
  X,
} from "lucide-react"
import type React from "react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { RemoteAccessPanel } from "@/components/RemoteAccessPanel"
import { AboutUpdatesPanel } from "@/components/settings/AboutUpdatesPanel"
import { AppearanceSettingsPanel } from "@/components/settings/AppearanceSettingsPanel"
import { NetworkProxySettingsPanel } from "@/components/settings/NetworkProxySettingsPanel"
import { SettingsDoctorPanel } from "@/components/settings/SettingsDoctorPanel"
import {
  SETTINGS_ABOUT_ID,
  SETTINGS_APPEARANCE_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_MODELS_ID,
  SETTINGS_REMOTE_ID,
  SETTINGS_USAGE_ID, SettingsSidebar, type SettingsExtraNavGroup,
} from "@/components/settings/SettingsSidebar"
import {
  handleTitlebarMouseDown,
  hasOverlayWindowControls,
} from "@/components/WindowControls"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { setAppLanguage, type AppLocale } from "@/i18n"
import { localizeSettingsField, localizeSettingsOption, localizeSettingsSection } from "@/i18n/settingsSchema"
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

interface SettingsViewProps {
  client: DesktopDaemonClient
  connected?: boolean
  settings: SettingsSnapshot | null
  webConfig?: WebConfigSnapshot | null
  desktopNotificationsEnabled?: boolean
  onToggleDesktopNotifications?: (next: boolean) => void
  teamCollaborationEnabled?: boolean
  onToggleTeamCollaboration?: (next: boolean) => void
  onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onOpenModels?: () => void
  onBackToWorkbench?: () => void
  initialSection?: string | null
  modelsPanel?: React.ReactNode
  usagePanel?: React.ReactNode
  onToast?: (message: string) => void
  autoCheckUpdateToken?: number
  onConsumeUpdateCheckToken?: () => void
  extraNavGroups?: SettingsExtraNavGroup[]; renderExtraSection?: (activeId: string) => React.ReactNode; sectionRequestToken?: number
}

export function SettingsView({
  client,
  connected = true,
  settings,
  webConfig,
  desktopNotificationsEnabled = true,
  onToggleDesktopNotifications,
  teamCollaborationEnabled = false,
  onToggleTeamCollaboration,
  onUpdateSection,
  onBackToWorkbench,
  initialSection = null,
  modelsPanel,
  usagePanel,
  onToast,
  autoCheckUpdateToken = 0,
  onConsumeUpdateCheckToken,
  extraNavGroups, renderExtraSection, sectionRequestToken = 0,
}: SettingsViewProps) {
  const { t, i18n } = useTranslation()
  const activeLocale: AppLocale = i18n.language?.startsWith("en") ? "en" : "zh-CN"
  const sections = settings?.sections ?? []
  const [activeId, setActiveId] = useState<string>(
    initialSection || sections[0]?.id || SETTINGS_APPEARANCE_ID,
  )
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
    if (initialSection) {
      setActiveId(initialSection)
      setSearchQuery("")
    }
  }, [initialSection, sectionRequestToken])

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
      setActiveId(SETTINGS_ABOUT_ID)
      setSearchQuery("")
      onConsumeUpdateCheckToken?.()
    }
  }, [autoCheckUpdateToken, onConsumeUpdateCheckToken])

  useEffect(() => {
    if (
      activeId === SETTINGS_APPEARANCE_ID ||
      activeId === SETTINGS_MODELS_ID ||
      activeId === SETTINGS_USAGE_ID ||
      activeId === SETTINGS_REMOTE_ID ||
      activeId === SETTINGS_DOCTOR_ID ||
      activeId === SETTINGS_ABOUT_ID
    ) {
      return
    }
    if (sections.length > 0 && !sections.some((s) => s.id === activeId)) {
      setActiveId(sections[0].id)
    }
  }, [sections, activeId])

  const hasAppearanceInSections = sections.some((s) => s.id === SETTINGS_APPEARANCE_ID)
  const isAppearanceSectionActive = activeId === SETTINGS_APPEARANCE_ID
  const isModelsSectionActive = activeId === SETTINGS_MODELS_ID
  const isUsageSectionActive = activeId === SETTINGS_USAGE_ID
  const isRemoteSectionActive = activeId === SETTINGS_REMOTE_ID
  const isDoctorSectionActive = activeId === SETTINGS_DOCTOR_ID
  const isAboutSectionActive = activeId === SETTINGS_ABOUT_ID
  const railPane = useResizablePane("ai4j:pane:settings-rail", 224, 188, 300)
  const activeSection: SettingsSectionDescriptor | undefined =
    isAppearanceSectionActive ||
    isModelsSectionActive ||
    isUsageSectionActive ||
    isRemoteSectionActive ||
    isDoctorSectionActive ||
    isAboutSectionActive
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
      const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
      for (const field of section.fields) {
        const locField = localizeSettingsField(activeLocale, section.id, field.key, field.label, field.description)
        const hay = `${section.title} ${locSec.title} ${section.namespace} ${field.label} ${locField.label} ${field.key} ${field.description || ""} ${locField.description || ""}`.toLowerCase()
        if (hay.includes(normalizedQuery)) matches.push({ section, field })
      }
    }
    return matches
  }, [activeLocale, normalizedQuery, sections])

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
      const localizedOptions = field.options.map((opt) => ({
        value: opt,
        label: localizeSettingsOption(activeLocale, section.id, field.key, opt),
      }))
      if (localizedOptions.length <= 4) {
        return (
          <SegmentedControl
            size="sm"
            disabled={busy}
            value={selected}
            options={localizedOptions}
            onValueChange={(next) => void commitField(section.namespace, field.key, next)}
          />
        )
      }
      return (
        <SelectMenu
          disabled={busy}
          value={selected}
          options={localizedOptions}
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

  const needsWindowControlsInset = hasOverlayWindowControls()

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] sm:flex-row">
      {/* Unified Single-Track Settings Sidebar (replaces LeftSidebar) */}
      <SettingsSidebar
        width={railPane.size}
        sections={sections}
        activeId={activeId}
        searchQuery={searchQuery}
        activeLocale={activeLocale}
        remoteStatus={remoteStatus}
        hasAppearanceInSections={hasAppearanceInSections}
        extraGroups={extraNavGroups}
        onSelectSection={(id) => {
          setActiveId(id)
          setSearchQuery("")
        }}
        onSearchChange={setSearchQuery}
        onBackToWorkbench={onBackToWorkbench}
      />
      <ResizeHandle
        edge="grow-right"
        currentSize={railPane.size}
        minSize={188}
        maxSize={300}
        onResize={railPane.setSize}
        onReset={railPane.resetSize}
        className="hidden sm:block"
      />

      {/* Right Content Canvas */}
      <div className="flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        {/* Subtle Tauri Window Drag Strip (reserves space for overlay window controls) */}
        <div
          data-tauri-drag-region
          onMouseDown={handleTitlebarMouseDown}
          className={cn(
            "flex h-10 shrink-0 select-none items-center justify-end px-6",
            needsWindowControlsInset && "pr-[148px]",
          )}
        >
          {savedToast && (
            <span className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2.5 py-0.5 text-[11.5px] font-medium text-[var(--ai4j-accent)]">
              <Check className="h-3 w-3" />
              <span>{savedToast}</span>
            </span>
          )}
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto px-[var(--ai4j-panel-px)] pb-8 sm:px-8">
          {errorToast && (
            <div className="mx-auto mb-4 flex max-w-2xl items-center justify-between gap-2 rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2 text-[12px] text-rose-600 dark:text-rose-300">
              <div className="flex min-w-0 items-center gap-2">
                <AlertCircle className="h-3.5 w-3.5 shrink-0" />
                <span className="truncate">{errorToast}</span>
              </div>
              <button
                type="button"
                onClick={() => setErrorToast(null)}
                className="shrink-0 rounded p-0.5 hover:bg-rose-500/15 cursor-pointer"
              >
                <X className="h-3 w-3" />
              </button>
            </div>
          )}

          {normalizedQuery ? (
            <div className="mx-auto max-w-2xl space-y-3">
              <div className="flex items-center justify-between px-1 text-[12px] text-[var(--ai4j-text-muted)]">
                <span>{t("settingsView.searchResultsTitle")}</span>
                <span className="font-mono tabular-nums">
                  {t("settingsView.searchMatchCount", { count: searchResults.length })}
                </span>
              </div>
              {searchResults.length === 0 ? (
                <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-6 py-12 text-center">
                  <p className="text-[13px] text-[var(--ai4j-text-muted)]">
                    {t("settingsView.noSearchMatch", { query: searchQuery })}
                  </p>
                  <button
                    type="button"
                    onClick={() => setSearchQuery("")}
                    className="mt-2 text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
                  >
                    {t("common.clearSearch")}
                  </button>
                </div>
              ) : (
                <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
                  {searchResults.map(({ section, field }) => {
                    const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
                    const locField = localizeSettingsField(activeLocale, section.id, field.key, field.label, field.description)
                    return (
                      <div key={`${section.namespace}.${field.key}`} className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                        <div className="min-w-[180px] flex-1">
                          <div className="flex items-center gap-2">
                            <span className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{locField.label}</span>
                            <span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10.5px] text-[var(--ai4j-text-muted)]">{locSec.title}</span>
                          </div>
                          {locField.description && <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-[var(--ai4j-text-muted)]">{locField.description}</div>}
                        </div>
                        <div className="shrink-0">{renderField(section, field)}</div>
                      </div>
                    )
                  })}
                </div>
              )}
            </div>
          ) : isModelsSectionActive && modelsPanel ? (
            <div className="-mx-[var(--ai4j-panel-px)] -mt-2 sm:-mx-8">{modelsPanel}</div>
          ) : isUsageSectionActive && usagePanel ? (
            <div className="-mx-[var(--ai4j-panel-px)] -mt-2 sm:-mx-8">{usagePanel}</div>
          ) : isAppearanceSectionActive ? (
            <AppearanceSettingsPanel
              settings={settings}
              activeLocale={activeLocale}
              onUpdateSection={onUpdateSection}
              onToast={onToast}
            />
          ) : activeSection?.id === "network" ? (
            <NetworkProxySettingsPanel
              client={client}
              connected={connected}
              settings={settings}
              activeLocale={activeLocale}
              onUpdateSection={onUpdateSection}
              onToast={onToast}
            />
          ) : isRemoteSectionActive ? (
            <div className="mx-auto max-w-2xl">
              <RemoteAccessPanel
                client={client}
                connected={connected}
                onStatusChange={setRemoteStatus}
                onToast={onToast}
              />
            </div>
          ) : isAboutSectionActive ? (
            <AboutUpdatesPanel autoCheckToken={autoCheckUpdateToken} onToast={onToast} />
          ) : isDoctorSectionActive ? (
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
          ) : renderExtraSection?.(activeId) ?? (activeSection ? (
            <div className="mx-auto max-w-2xl space-y-5">
              <div className="px-1">
                <h2 className="text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
                  {
                    localizeSettingsSection(
                      activeLocale,
                      activeSection.id,
                      activeSection.title,
                      activeSection.description,
                    ).title
                  }
                </h2>
                {activeSection.description && (
                  <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
                    {
                      localizeSettingsSection(
                        activeLocale,
                        activeSection.id,
                        activeSection.title,
                        activeSection.description,
                      ).description
                    }
                  </p>
                )}
              </div>

              {/* General Quick Preferences Card (Language, Notifications, Agent Team, Remote shortcut) */}
              {activeSection.id === sections[0]?.id && (
                <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
                  <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                    <div className="min-w-[180px] flex-1">
                      <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
                        <Languages className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                        <span>{t("settings.displayLanguage")}</span>
                      </div>
                      <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-[var(--ai4j-text-muted)]">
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

                  {onToggleTeamCollaboration && (
                    <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                      <div className="min-w-[180px] flex-1">
                        <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
                          <Users className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                          <span>{t("settingsNav.teamCollabTitle")}</span>
                        </div>
                        <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-[var(--ai4j-text-muted)]">
                          {t("settingsNav.teamCollabDesc")}
                        </div>
                      </div>
                      <Switch
                        checked={teamCollaborationEnabled}
                        onCheckedChange={(next) => onToggleTeamCollaboration(next)}
                      />
                    </div>
                  )}

                  {onToggleDesktopNotifications && (
                    <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]">
                      <div className="min-w-[180px] flex-1">
                        <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
                          <Bell className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                          <span>{t("settings.desktopNotifications")}</span>
                        </div>
                        <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-[var(--ai4j-text-muted)]">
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
                      <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
                        <Smartphone className="h-3.5 w-3.5 text-emerald-500" />
                        <span>{t("settingsView.remote.title")}</span>
                        <span
                          className={cn(
                            "rounded-full px-1.5 py-0.5 font-mono text-[10px]",
                            remoteStatus?.enabled
                              ? "bg-emerald-500/15 text-emerald-600 dark:text-emerald-300"
                              : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]",
                          )}
                        >
                          {remoteStatus?.enabled ? t("common.enabled") : "127.0.0.1"}
                        </span>
                      </div>
                      <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-[var(--ai4j-text-muted)]">
                        {t("settingsView.remoteAccessQuickDesc")}
                      </div>
                    </div>
                    <button
                      type="button"
                      onClick={() => setActiveId(SETTINGS_REMOTE_ID)}
                      className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <span>{t("settingsView.remoteAccessManage")}</span>
                      <ChevronRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                    </button>
                  </div>
                </div>
              )}

              {activeSection.namespace === "web" && webConfig && (
                <div className="px-1 text-[12px] text-[var(--ai4j-text-muted)]">
                  {t("settingsView.webStrategySummary", {
                    searchMode: webConfig.searchMode,
                    clientProvider: webConfig.effectiveClientSearchProvider,
                    fetchProvider: webConfig.fetchProvider,
                  })}
                </div>
              )}

              <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
                {activeSection.fields.map((field) => {
                  const locField = localizeSettingsField(
                    activeLocale,
                    activeSection.id,
                    field.key,
                    field.label,
                    field.description,
                  )
                  return (
                    <div
                      key={field.key}
                      className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]"
                    >
                      <div className="min-w-[180px] flex-1">
                        <div className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
                          {locField.label}
                        </div>
                        {locField.description && (
                          <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] leading-relaxed text-[var(--ai4j-text-muted)]">
                            {locField.description}
                          </div>
                        )}
                      </div>
                      <div className="shrink-0">{renderField(activeSection, field)}</div>
                    </div>
                  )
                })}
              </div>
            </div>
          ) : (
            <div className="text-[12px] text-[var(--ai4j-text-dim)]">{t("common.loading")}</div>
          ))}
        </div>
      </div>
    </div>
  )
}
