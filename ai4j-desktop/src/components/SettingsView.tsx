import { AlertCircle, Bell, Check, ChevronRight, Globe, Languages, ShieldCheck, Smartphone, Users, X } from "lucide-react"
import type React from "react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { MemoryView } from "@/components/MemoryView"
import { RemoteAccessPanel } from "@/components/RemoteAccessPanel"
import { AboutUpdatesPanel } from "@/components/settings/AboutUpdatesPanel"
import { AppearanceSettingsPanel } from "@/components/settings/AppearanceSettingsPanel"
import { NetworkProxySettingsPanel } from "@/components/settings/NetworkProxySettingsPanel"
import { SettingsDoctorPanel } from "@/components/settings/SettingsDoctorPanel"
import {
  resolveSettingsGroup, SETTINGS_ABOUT_ID, SETTINGS_APPEARANCE_ID, SETTINGS_CENTER_ID,
  SETTINGS_GENERAL_ID, SETTINGS_MEMORY_ID, SETTINGS_MODELS_ID,
  SETTINGS_REMOTE_ID, SETTINGS_SYSTEM_ID, SETTINGS_USAGE_ID, SettingsSidebar, type SettingsGroupId,
} from "@/components/settings/SettingsSidebar"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { Button } from "@/components/ui/button"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { setAppLanguage, type AppLocale } from "@/i18n"
import { localizeSettingsField, localizeSettingsOption, localizeSettingsSection } from "@/i18n/settingsSchema"
import { cn } from "@/lib/utils"
import type {
  DoctorExportResponse, DoctorReportResponse, RemoteAccessStatus,
  SettingsFieldDescriptor, SettingsSectionDescriptor, SettingsSnapshot, WebConfigSnapshot,
} from "@/types"

export interface SettingsViewProps {
  client: DesktopDaemonClient
  connected?: boolean
  settings: SettingsSnapshot | null
  webConfig?: WebConfigSnapshot | null
  workspaceName?: string
  activeSessionId?: string | null
  desktopNotificationsEnabled?: boolean
  onToggleDesktopNotifications?: (next: boolean) => void
  teamCollaborationEnabled?: boolean
  onToggleTeamCollaboration?: (next: boolean) => void
  onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onOpenControlPlane?: () => void
  initialSection?: string | null
  modelsPanel?: React.ReactNode
  usagePanel?: React.ReactNode
  onToast?: (message: string) => void
  poolAlertCount?: number
  autoCheckUpdateToken?: number
  onConsumeUpdateCheckToken?: () => void
}

type GeneralSubTab = "general" | "appearance"
type SystemSubTab = "doctor" | "network" | "about" | "usage"
const ROW_CLS = "flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-[var(--ai4j-panel-px)] py-[var(--ai4j-row-py)]"
const CARD_CLS = "divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"

const initGeneralSub = (sec?: string | null): GeneralSubTab => (sec === SETTINGS_APPEARANCE_ID ? "appearance" : "general")
const initSystemSub = (sec?: string | null): SystemSubTab => (sec === "network" ? "network" : sec === SETTINGS_ABOUT_ID ? "about" : sec === SETTINGS_USAGE_ID ? "usage" : "doctor")

export function SettingsView({
  client, connected = true, settings, webConfig, workspaceName = "Workspace", activeSessionId = null,
  desktopNotificationsEnabled = true, onToggleDesktopNotifications, teamCollaborationEnabled = false,
  onToggleTeamCollaboration, onUpdateSection, onOpenControlPlane, initialSection = null,
  modelsPanel, usagePanel, onToast, poolAlertCount = 0, autoCheckUpdateToken = 0, onConsumeUpdateCheckToken,
}: SettingsViewProps) {
  const { t, i18n } = useTranslation()
  const activeLocale: AppLocale = i18n.language?.startsWith("en") ? "en" : "zh-CN"
  const sections = settings?.sections ?? []

  const [activeGroup, setActiveGroup] = useState<SettingsGroupId>(() => resolveSettingsGroup(initialSection))
  const [generalSub, setGeneralSub] = useState<GeneralSubTab>(() => initGeneralSub(initialSection))
  const [systemSub, setSystemSub] = useState<SystemSubTab>(() => initSystemSub(initialSection))
  const [savingKey, setSavingKey] = useState<string | null>(null)
  const [savedToast, setSavedToast] = useState<string | null>(null)
  const [errorToast, setErrorToast] = useState<string | null>(null)
  const [searchQuery, setSearchQuery] = useState("")
  const [remoteStatus, setRemoteStatus] = useState<RemoteAccessStatus | null>(null)
  const [doctor, setDoctor] = useState<{
    report: DoctorReportResponse | null; loading: boolean; exporting: boolean
    exportResult: DoctorExportResponse | null; error: string | null
  }>({ report: null, loading: false, exporting: false, exportResult: null, error: null })
  const railPane = useResizablePane("ai4j:pane:settings-rail", 216, 180, 280)

  useEffect(() => {
    if (!initialSection) return
    setActiveGroup(resolveSettingsGroup(initialSection)); setGeneralSub(initGeneralSub(initialSection))
    setSystemSub(initSystemSub(initialSection)); setSearchQuery("")
  }, [initialSection])

  useEffect(() => {
    let active = true
    void client.getRemoteStatus?.().then((st) => { if (active && st) setRemoteStatus(st) }).catch(() => {})
    return () => { active = false }
  }, [client])

  useEffect(() => {
    if (autoCheckUpdateToken > 0) { setActiveGroup(SETTINGS_SYSTEM_ID); setSystemSub("about"); setSearchQuery(""); onConsumeUpdateCheckToken?.() }
  }, [autoCheckUpdateToken, onConsumeUpdateCheckToken])

  const runDoctorChecks = async () => {
    setDoctor((p) => ({ ...p, loading: true, error: null }))
    try { const report = await client.getDoctorReport(); setDoctor((p) => ({ ...p, report })) }
    catch (err) { setDoctor((p) => ({ ...p, error: err instanceof Error ? err.message : String(err) })) }
    finally { setDoctor((p) => ({ ...p, loading: false })) }
  }

  useEffect(() => {
    if (activeGroup === SETTINGS_SYSTEM_ID && systemSub === "doctor" && !doctor.report && !doctor.loading && connected) void runDoctorChecks()
  }, [activeGroup, systemSub, connected])

  const handleExportDoctor = async () => {
    setDoctor((p) => ({ ...p, exporting: true, error: null }))
    try {
      const res = await client.exportDoctorBundle()
      setDoctor((p) => ({ ...p, exportResult: res, report: res.report ?? p.report }))
      if (res.report) {
        const url = URL.createObjectURL(new Blob([JSON.stringify(res.report, null, 2)], { type: "application/json;charset=utf-8" }))
        const a = document.createElement("a"); a.href = url; a.download = res.fileName?.replace(/\.zip$/i, ".json") || "ai4j-doctor-report.json"
        document.body.appendChild(a); a.click(); document.body.removeChild(a); URL.revokeObjectURL(url)
      }
      onToast?.(t("settingsView.saved"))
    } catch (err) { setDoctor((p) => ({ ...p, error: err instanceof Error ? err.message : String(err) })) }
    finally { setDoctor((p) => ({ ...p, exporting: false })) }
  }

  const q = searchQuery.trim().toLowerCase()
  const searchResults = useMemo(() => {
    if (!q) return []
    const matches: Array<{ section: SettingsSectionDescriptor; field: SettingsFieldDescriptor }> = []
    for (const section of sections) {
      const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
      for (const field of section.fields) {
        const locField = localizeSettingsField(activeLocale, section.id, field.key, field.label, field.description)
        if (`${section.title} ${locSec.title} ${section.namespace} ${field.label} ${locField.label} ${field.key} ${field.description || ""} ${locField.description || ""}`.toLowerCase().includes(q)) {
          matches.push({ section, field })
        }
      }
    }
    return matches
  }, [activeLocale, q, sections])

  const generalSchemaSections = useMemo(() => sections.filter((s) => s.id !== SETTINGS_APPEARANCE_ID && s.id !== "network"), [sections])

  const commitField = async (namespace: string, key: string, value: unknown) => {
    setSavingKey(`${namespace}.${key}`); setErrorToast(null)
    try {
      await onUpdateSection(namespace, { [key]: value })
      const savedText = t("settingsView.saved")
      setSavedToast(savedText)
      window.setTimeout(() => setSavedToast((cur) => (cur === savedText ? null : cur)), 1600)
    } catch (err) {
      const errText = t("settingsView.saveFailed", { message: err instanceof Error ? err.message : String(err) })
      setErrorToast(errText)
      window.setTimeout(() => setErrorToast((cur) => (cur === errText ? null : cur)), 3600)
    } finally { setSavingKey(null) }
  }

  const renderField = (section: SettingsSectionDescriptor, field: SettingsFieldDescriptor) => {
    const val = (settings?.values?.[section.namespace] ?? {})[field.key]
    const busy = savingKey === `${section.namespace}.${field.key}`
    const inputKey = `${section.namespace}.${field.key}:${settings?.revision ?? 0}:${String(val ?? "")}`
    if (field.type === "boolean") return <Switch checked={Boolean(val)} disabled={busy} onCheckedChange={(next) => void commitField(section.namespace, field.key, next)} />
    if (field.type === "select" && field.options) {
      const selected = String(val ?? field.options[0] ?? "")
      const opts = field.options.map((opt) => ({ value: opt, label: localizeSettingsOption(activeLocale, section.id, field.key, opt) }))
      return opts.length <= 4
        ? <SegmentedControl size="sm" disabled={busy} value={selected} options={opts} onValueChange={(next) => void commitField(section.namespace, field.key, next)} />
        : <SelectMenu disabled={busy} value={selected} options={opts} onValueChange={(next) => void commitField(section.namespace, field.key, next)} className="min-w-[140px]" />
    }
    if (field.type === "number") {
      const initialNum = val !== undefined ? Number(val) : 0
      return (
        <input key={inputKey} type="number" disabled={busy} min={field.min} max={field.max} defaultValue={initialNum}
          onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); e.currentTarget.blur() } }}
          onBlur={(e) => { const n = Number(e.target.value); if (!Number.isNaN(n) && n !== initialNum) void commitField(section.namespace, field.key, n) }}
          className="h-[var(--ai4j-control-h)] w-24 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-right font-mono text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] focus:ring-[var(--ai4j-accent)]" />
      )
    }
    const initialStr = val !== undefined && val !== null ? String(val) : ""
    return (
      <input key={inputKey} type={field.type === "password" ? "password" : "text"} disabled={busy} defaultValue={initialStr}
        placeholder={field.type === "password" ? t("settingsView.passwordPlaceholder") : t("settingsView.unsetPlaceholder")}
        onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); e.currentTarget.blur() } }}
        onBlur={(e) => { if (e.target.value !== initialStr) void commitField(section.namespace, field.key, e.target.value) }}
        className="h-[var(--ai4j-control-h)] w-56 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] placeholder:text-[var(--ai4j-text-dim)] focus:ring-[var(--ai4j-accent)]" />
    )
  }

  return (
    <div data-testid="settings-view" className="flex min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] sm:flex-row">
      <SettingsSidebar
        width={railPane.size} activeId={activeGroup} searchQuery={searchQuery} remoteStatus={remoteStatus} poolAlertCount={poolAlertCount}
        onSelectSection={(id) => { setActiveGroup(resolveSettingsGroup(id)); setSearchQuery("") }} onSearchChange={setSearchQuery}
      />
      <ResizeHandle edge="grow-right" currentSize={railPane.size} minSize={180} maxSize={280} onResize={railPane.setSize} onReset={railPane.resetSize} className="hidden sm:block" />

      <div className="flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        <div data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("flex h-10 shrink-0 select-none items-center justify-end px-6", hasOverlayWindowControls() && "pr-[148px]")}>
          {savedToast && <span className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2.5 py-0.5 text-[11.5px] font-medium text-[var(--ai4j-accent)]"><Check className="h-3 w-3" /><span>{savedToast}</span></span>}
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto px-[var(--ai4j-panel-px)] pb-8 sm:px-8">
          {errorToast && (
            <div className="mx-auto mb-4 flex max-w-3xl items-center justify-between gap-2 rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2 text-[12px] text-rose-600 dark:text-rose-300">
              <div className="flex min-w-0 items-center gap-2"><AlertCircle className="h-3.5 w-3.5 shrink-0" /><span className="truncate">{errorToast}</span></div>
              <button type="button" onClick={() => setErrorToast(null)} className="shrink-0 rounded p-0.5 hover:bg-rose-500/15 cursor-pointer"><X className="h-3 w-3" /></button>
            </div>
          )}

          {q ? (
            <div className="mx-auto max-w-2xl space-y-3">
              <div className="flex items-center justify-between px-1 text-[12px] text-[var(--ai4j-text-muted)]">
                <span>{t("settingsView.searchResultsTitle")}</span>
                <span className="font-mono tabular-nums">{t("settingsView.searchMatchCount", { count: searchResults.length })}</span>
              </div>
              {searchResults.length === 0 ? (
                <div className="rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-6 py-12 text-center">
                  <p className="text-[13px] text-[var(--ai4j-text-muted)]">{t("settingsView.noSearchMatch", { query: searchQuery })}</p>
                  <button type="button" onClick={() => setSearchQuery("")} className="mt-2 text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer">{t("common.clearSearch")}</button>
                </div>
              ) : (
                <div className={CARD_CLS}>
                  {searchResults.map(({ section, field }) => {
                    const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
                    const locField = localizeSettingsField(activeLocale, section.id, field.key, field.label, field.description)
                    return (
                      <div key={`${section.namespace}.${field.key}`} className={ROW_CLS}>
                        <div className="min-w-[180px] flex-1">
                          <div className="flex items-center gap-2"><span className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{locField.label}</span><span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10.5px] text-[var(--ai4j-text-muted)]">{locSec.title}</span></div>
                          {locField.description && <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{locField.description}</div>}
                        </div>
                        <div className="shrink-0">{renderField(section, field)}</div>
                      </div>
                    )
                  })}
                </div>
              )}
            </div>
          ) : activeGroup === SETTINGS_GENERAL_ID ? (
            <div className="mx-auto max-w-2xl space-y-5">
              <div className="flex flex-wrap items-center justify-between gap-3 px-1">
                <h2 className="text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("settings6.groupGeneral")}</h2>
                <SegmentedControl<GeneralSubTab> size="sm" value={generalSub} onValueChange={setGeneralSub} options={[{ value: "general", label: t("settings6.subGeneral") }, { value: "appearance", label: t("settings6.subAppearance") }]} />
              </div>
              {generalSub === "appearance" ? (
                <AppearanceSettingsPanel settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} />
              ) : (
                <div className="space-y-5">
                  <div className={CARD_CLS}>
                    <div className={ROW_CLS}>
                      <div className="min-w-[180px] flex-1">
                        <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]"><Languages className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("settings.displayLanguage")}</span></div>
                        <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{t("settings.displayLanguageDesc")}</div>
                      </div>
                      <SegmentedControl<"zh-CN" | "en"> size="sm" value={activeLocale === "en" ? "en" : "zh-CN"} onValueChange={(code) => setAppLanguage(code)} options={[{ value: "zh-CN", label: t("settingsView.localeZh") }, { value: "en", label: "English" }]} />
                    </div>
                    {onToggleTeamCollaboration && (
                      <div className={ROW_CLS}>
                        <div className="min-w-[180px] flex-1">
                          <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]"><Users className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("settingsNav.teamCollabTitle")}</span></div>
                          <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{t("settingsNav.teamCollabDesc")}</div>
                        </div>
                        <Switch checked={teamCollaborationEnabled} onCheckedChange={onToggleTeamCollaboration} />
                      </div>
                    )}
                    {onToggleDesktopNotifications && (
                      <div className={ROW_CLS}>
                        <div className="min-w-[180px] flex-1">
                          <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]"><Bell className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("settings.desktopNotifications")}</span></div>
                          <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{typeof window !== "undefined" && "Notification" in window && Notification.permission === "denied" ? t("settings.desktopNotificationsDenied") : t("settings.desktopNotificationsDesc")}</div>
                        </div>
                        <Switch checked={desktopNotificationsEnabled} onCheckedChange={onToggleDesktopNotifications} />
                      </div>
                    )}
                    <div className={ROW_CLS}>
                      <div className="min-w-[180px] flex-1">
                        <div className="flex items-center gap-1.5 text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">
                          <Smartphone className="h-3.5 w-3.5 text-emerald-500" /><span>{t("settingsView.remote.title")}</span>
                          <span className={cn("rounded-full px-1.5 py-0.5 font-mono text-[10px]", remoteStatus?.enabled ? "bg-emerald-500/15 text-emerald-600 dark:text-emerald-300" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]")}>{remoteStatus?.enabled ? t("common.enabled") : "127.0.0.1"}</span>
                        </div>
                        <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{t("settingsView.remoteAccessQuickDesc")}</div>
                      </div>
                      <button type="button" onClick={() => setActiveGroup(SETTINGS_REMOTE_ID)} className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)] cursor-pointer">
                        <span>{t("settingsView.remoteAccessManage")}</span><ChevronRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                      </button>
                    </div>
                  </div>
                  {generalSchemaSections.map((section) => {
                    const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
                    return (
                      <div key={section.id} className="space-y-2">
                        <div className="px-1"><h3 className="text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">{locSec.title}</h3>{locSec.description && <p className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">{locSec.description}</p>}</div>
                        {section.namespace === "web" && webConfig && <div className="px-1 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("settingsView.webStrategySummary", { searchMode: webConfig.searchMode, clientProvider: webConfig.effectiveClientSearchProvider, fetchProvider: webConfig.fetchProvider })}</div>}
                        <div className={CARD_CLS}>
                          {section.fields.map((field) => {
                            const locField = localizeSettingsField(activeLocale, section.id, field.key, field.label, field.description)
                            return (
                              <div key={field.key} className={ROW_CLS}>
                                <div className="min-w-[180px] flex-1"><div className="text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)]">{locField.label}</div>{locField.description && <div className="mt-0.5 text-[length:var(--ai4j-font-size-meta)] text-[var(--ai4j-text-muted)]">{locField.description}</div>}</div>
                                <div className="shrink-0">{renderField(section, field)}</div>
                              </div>
                            )
                          })}
                        </div>
                      </div>
                    )
                  })}
                </div>
              )}
            </div>
          ) : activeGroup === SETTINGS_MODELS_ID ? (
            <div className="mx-auto max-w-4xl">{modelsPanel}</div>
          ) : activeGroup === SETTINGS_MEMORY_ID ? (
            <div className="-mx-[var(--ai4j-panel-px)] -mt-2 sm:-mx-8"><MemoryView client={client} connected={connected} workspaceName={workspaceName} activeSessionId={activeSessionId} onToast={(m) => onToast?.(m)} /></div>
          ) : activeGroup === SETTINGS_CENTER_ID ? (
            <div data-testid="settings-center-panel" className="mx-auto max-w-3xl space-y-4">
              <div className="flex flex-wrap items-start justify-between gap-3 px-1">
                <div><h2 className="flex items-center gap-2 text-[15.5px] font-semibold text-[var(--ai4j-text-primary)]"><Globe className="h-4 w-4 text-[var(--ai4j-accent)]" /><span>{t("settings6.centerTitle")}</span></h2><p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{t("settings6.centerDesc")}</p></div>
                {onOpenControlPlane && <Button variant="outline" size="sm" onClick={onOpenControlPlane}>{t("settings6.centerOpenOps")}</Button>}
              </div>
              <CenterMeshCard onToast={onToast} />
              <div className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-5 py-3.5">
                <div className="min-w-[200px] flex-1"><div className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("settings6.centerChannelsTitle")}</div><p className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("settings6.centerChannelsDesc")}</p></div>
                <Button variant="outline" size="sm" onClick={() => setActiveGroup(SETTINGS_MODELS_ID)}><span>{t("settings6.groupModels")}</span><ChevronRight className="h-3.5 w-3.5" /></Button>
              </div>
            </div>
          ) : activeGroup === SETTINGS_REMOTE_ID ? (
            <div className="mx-auto max-w-2xl"><RemoteAccessPanel client={client} connected={connected} onStatusChange={setRemoteStatus} onToast={onToast} /></div>
          ) : (
            <div data-testid="settings-system-panel" className="mx-auto max-w-3xl space-y-5">
              <div className="flex flex-wrap items-center justify-between gap-3 px-1">
                <h2 className="text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("settings6.groupSystem")}</h2>
                <SegmentedControl<SystemSubTab> size="sm" value={systemSub} onValueChange={setSystemSub} options={[{ value: "doctor", label: t("settings6.subDoctor") }, { value: "network", label: t("settings6.subNetwork") }, { value: "about", label: t("settings6.subAbout") }, ...(usagePanel ? [{ value: "usage" as const, label: t("settings6.subUsage") }] : [])]} />
              </div>
              {onOpenControlPlane && (
                <div className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-5 py-3.5">
                  <div className="min-w-[200px] flex-1"><div className="flex items-center gap-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]"><ShieldCheck className="h-4 w-4 text-[var(--ai4j-accent)]" /><span>{t("settings6.controlPlaneTitle")}</span></div><p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{t("settings6.controlPlaneDesc")}</p></div>
                  <Button variant="outline" size="sm" data-testid="settings-open-control-plane" onClick={onOpenControlPlane}><span>{t("settings6.openControlPlaneBtn")}</span><ChevronRight className="h-3.5 w-3.5" /></Button>
                </div>
              )}
              {systemSub === "doctor" && <SettingsDoctorPanel activeLocale={activeLocale} doctorReport={doctor.report} doctorLoading={doctor.loading} doctorExporting={doctor.exporting} doctorExportResult={doctor.exportResult} doctorError={doctor.error} onRunChecks={() => void runDoctorChecks()} onExportDoctor={() => void handleExportDoctor()} />}
              {systemSub === "network" && <NetworkProxySettingsPanel client={client} connected={connected} settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} />}
              {systemSub === "about" && <AboutUpdatesPanel autoCheckToken={autoCheckUpdateToken} onToast={onToast} />}
              {systemSub === "usage" && usagePanel && <div className="-mx-[var(--ai4j-panel-px)] sm:-mx-8">{usagePanel}</div>}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
