import { Bell, Check, ChevronRight, Globe, Languages, ShieldCheck, Smartphone, Users, X } from "lucide-react"
import type React from "react"
import { lazy, Suspense, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { MemoryView } from "@/components/MemoryView"
import { RemoteAccessPanel } from "@/components/RemoteAccessPanel"
import { AboutUpdatesPanel } from "@/components/settings/AboutUpdatesPanel"
import { AppearanceSettingsPanel } from "@/components/settings/AppearanceSettingsPanel"
import { HostLifecyclePanel } from "@/components/settings/HostLifecyclePanel"
import { NetworkProxySettingsPanel } from "@/components/settings/NetworkProxySettingsPanel"
import { SettingsDoctorPanel } from "@/components/settings/SettingsDoctorPanel"
import { resolveSettingsGroup, SETTINGS_ABOUT_ID, SETTINGS_APPEARANCE_ID, SETTINGS_CENTER_ID, SETTINGS_GENERAL_ID, SETTINGS_MEMORY_ID, SETTINGS_MODELS_ID, SETTINGS_REMOTE_ID, SETTINGS_SYSTEM_ID, SETTINGS_USAGE_ID, SettingsSidebar, type SettingsGroupId } from "@/components/settings/SettingsSidebar"
import { EmptyDashedBox, SETTINGS_CARD_CLS, SETTINGS_DIVIDE_CARD_CLS, SettingsAlert, SettingsRow, SettingsSectionHeader, toErrMsg } from "@/components/settings/settingsPrimitives"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { Button } from "@/components/ui/button"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { setAppLanguage, type AppLocale } from "@/i18n"
import { getHostLifecycleCopy } from "@/i18n/hostLifecycleLocales"
import { localizeSettingsField, localizeSettingsOption, localizeSettingsSection } from "@/i18n/settingsSchema"
import { cn } from "@/lib/utils"
import type { DoctorExportResponse, DoctorReportResponse, RemoteAccessStatus, SettingsFieldDescriptor, SettingsSectionDescriptor, SettingsSnapshot, WebConfigSnapshot } from "@/types"

export interface SettingsViewProps {
  client: DesktopDaemonClient; connected?: boolean; authMismatch?: boolean; onRecoverTokenHandshake?: () => Promise<void> | void; onReconnectDaemon?: () => Promise<void> | void
  settings: SettingsSnapshot | null; webConfig?: WebConfigSnapshot | null
  workspaceName?: string; activeSessionId?: string | null; desktopNotificationsEnabled?: boolean
  onToggleDesktopNotifications?: (next: boolean) => void; teamCollaborationEnabled?: boolean
  onToggleTeamCollaboration?: (next: boolean) => void; onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onOpenControlPlane?: () => void; initialSection?: string | null; modelsPanel?: React.ReactNode; usagePanel?: React.ReactNode
  onToast?: (message: string) => void; poolAlertCount?: number; autoCheckUpdateToken?: number; onConsumeUpdateCheckToken?: () => void
  modal?: boolean; embeddedInPane?: boolean; onClose?: () => void
}

const DocSyncConflictPane = lazy(() => import("@/panes/DocSyncConflictPane").then((m) => ({ default: m.DocSyncConflictPane })))
const DutyGovernancePane = lazy(() => import("@/panes/DutyGovernancePane").then((m) => ({ default: m.DutyGovernancePane })))

type GeneralSubTab = "general" | "appearance"
type SystemSubTab = "doctor" | "host" | "network" | "docsync" | "duty" | "about" | "usage"

const initGeneralSub = (sec?: string | null): GeneralSubTab => (sec === SETTINGS_APPEARANCE_ID ? "appearance" : "general")
const initSystemSub = (sec?: string | null): SystemSubTab => (sec === "host" ? "host" : sec === "network" ? "network" : sec === "docsync" ? "docsync" : sec === "duty" ? "duty" : sec === SETTINGS_ABOUT_ID ? "about" : sec === SETTINGS_USAGE_ID ? "usage" : "doctor")
const resolveGroup = (sec?: string | null): SettingsGroupId => (sec === "host" ? SETTINGS_SYSTEM_ID : resolveSettingsGroup(sec))
const FIELD_INPUT_CLS = "h-[var(--ai4j-control-h)] rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] placeholder:text-[var(--ai4j-text-dim)] focus:ring-[var(--ai4j-accent)]"

function downloadJsonFile(data: unknown, fileName: string) {
  const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: "application/json;charset=utf-8" }))
  const a = Object.assign(document.createElement("a"), { href: url, download: fileName })
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}

export function SettingsView({
  client, connected = true, authMismatch = false, onRecoverTokenHandshake, onReconnectDaemon, settings, webConfig, workspaceName = "Workspace", activeSessionId = null,
  desktopNotificationsEnabled = true, onToggleDesktopNotifications, teamCollaborationEnabled = false,
  onToggleTeamCollaboration, onUpdateSection, onOpenControlPlane, initialSection = null,
  modelsPanel, usagePanel, onToast, poolAlertCount = 0, autoCheckUpdateToken = 0, onConsumeUpdateCheckToken, modal = false, embeddedInPane = false, onClose,
}: SettingsViewProps) {
  const { t, i18n } = useTranslation()
  const activeLocale: AppLocale = i18n.language?.startsWith("en") ? "en" : "zh-CN"
  const sections = settings?.sections ?? []
  const [nav, setNav] = useState<{ group: SettingsGroupId; generalSub: GeneralSubTab; systemSub: SystemSubTab; query: string }>(() => ({ group: resolveGroup(initialSection), generalSub: initGeneralSub(initialSection), systemSub: initSystemSub(initialSection), query: "" }))
  const [savingKey, setSavingKey] = useState<string | null>(null)
  const [flash, setFlash] = useState<{ kind: "saved" | "error"; text: string } | null>(null)
  const [remoteStatus, setRemoteStatus] = useState<RemoteAccessStatus | null>(null)
  const [doctor, setDoctor] = useState({ report: null as DoctorReportResponse | null, loading: false, exporting: false, exportResult: null as DoctorExportResponse | null, error: null as string | null })
  const railPane = useResizablePane("ai4j:pane:settings-rail", 216, 180, 280)

  useEffect(() => { if (initialSection) setNav({ group: resolveGroup(initialSection), generalSub: initGeneralSub(initialSection), systemSub: initSystemSub(initialSection), query: "" }) }, [initialSection])
  useEffect(() => {
    let active = true
    void client.getRemoteStatus?.().then((st) => { if (active && st) setRemoteStatus(st) }).catch(() => {})
    return () => { active = false }
  }, [client])
  useEffect(() => {
    if (autoCheckUpdateToken <= 0) return
    setNav((p) => ({ ...p, group: SETTINGS_SYSTEM_ID, systemSub: "about", query: "" }))
    onConsumeUpdateCheckToken?.()
  }, [autoCheckUpdateToken, onConsumeUpdateCheckToken])

  const runDoctorOp = async (flag: "loading" | "exporting", fn: () => Promise<void>) => {
    setDoctor((p) => ({ ...p, [flag]: true, error: null }))
    try { await fn() } catch (err) { setDoctor((p) => ({ ...p, error: toErrMsg(err) })) } finally { setDoctor((p) => ({ ...p, [flag]: false })) }
  }
  const runDoctorChecks = () => runDoctorOp("loading", async () => {
    const report = await client.getDoctorReport()
    setDoctor((p) => ({ ...p, report }))
  })
  useEffect(() => { if (nav.group === SETTINGS_SYSTEM_ID && nav.systemSub === "doctor" && !doctor.report && !doctor.loading && connected) void runDoctorChecks() }, [nav.group, nav.systemSub, connected])

  const handleExportDoctor = () => runDoctorOp("exporting", async () => {
    const res = await client.exportDoctorBundle()
    setDoctor((p) => ({ ...p, exportResult: res, report: res.report ?? p.report }))
    if (res.report) downloadJsonFile(res.report, res.fileName?.replace(/\.zip$/i, ".json") || "ai4j-doctor-report.json")
    onToast?.(t("settingsView.saved"))
  })

  const q = nav.query.trim().toLowerCase()
  const searchResults = useMemo(() => !q ? [] : sections.flatMap((section) => {
    const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
    return section.fields.filter((field) => {
      const locField = localizeSettingsField(activeLocale, section.id, field.key, field.label, field.description)
      return `${section.title} ${locSec.title} ${section.namespace} ${field.label} ${locField.label} ${field.key} ${field.description || ""} ${locField.description || ""}`.toLowerCase().includes(q)
    }).map((field) => ({ section, field, locSec }))
  }), [activeLocale, q, sections])
  const generalSchemaSections = useMemo(() => sections.filter((s) => s.id !== SETTINGS_APPEARANCE_ID && s.id !== "network"), [sections])

  const showFlash = (kind: "saved" | "error", text: string, ms: number) => {
    setFlash({ kind, text })
    window.setTimeout(() => setFlash((cur) => (cur?.text === text ? null : cur)), ms)
  }
  const commitField = async (namespace: string, key: string, value: unknown) => {
    setSavingKey(`${namespace}.${key}`)
    try {
      await onUpdateSection(namespace, { [key]: value })
      showFlash("saved", t("settingsView.saved"), 1600)
    } catch (err) { showFlash("error", t("settingsView.saveFailed", { message: toErrMsg(err) }), 3600) } finally { setSavingKey(null) }
  }

  const renderField = (section: SettingsSectionDescriptor, field: SettingsFieldDescriptor) => {
    const val = (settings?.values?.[section.namespace] ?? {})[field.key]
    const busy = savingKey === `${section.namespace}.${field.key}`
    if (field.type === "boolean") return <Switch checked={Boolean(val)} disabled={busy} onCheckedChange={(next) => void commitField(section.namespace, field.key, next)} />
    if (field.type === "select" && field.options) {
      const selected = String(val ?? field.options[0] ?? "")
      const opts = field.options.map((opt) => ({ value: opt, label: localizeSettingsOption(activeLocale, section.id, field.key, opt) }))
      return opts.length <= 4
        ? <SegmentedControl size="sm" disabled={busy} value={selected} options={opts} onValueChange={(next) => void commitField(section.namespace, field.key, next)} />
        : <SelectMenu disabled={busy} value={selected} options={opts} onValueChange={(next) => void commitField(section.namespace, field.key, next)} className="min-w-[140px]" />
    }
    const isNum = field.type === "number"
    const initial = isNum ? (val !== undefined ? Number(val) : 0) : (val !== undefined && val !== null ? String(val) : "")
    return (
      <input key={`${section.namespace}.${field.key}:${settings?.revision ?? 0}:${String(val ?? "")}`} type={isNum ? "number" : field.type === "password" ? "password" : "text"} disabled={busy} min={isNum ? field.min : undefined} max={isNum ? field.max : undefined} defaultValue={initial} placeholder={isNum ? undefined : t(field.type === "password" ? "settingsView.passwordPlaceholder" : "settingsView.unsetPlaceholder")} onKeyDown={(e) => {
        if (e.key !== "Enter") return
        e.preventDefault()
        e.currentTarget.blur()
      }} onBlur={(e) => {
        if (isNum) {
          const n = Number(e.target.value)
          if (!Number.isNaN(n) && n !== initial) void commitField(section.namespace, field.key, n)
        } else if (e.target.value !== initial) void commitField(section.namespace, field.key, e.target.value)
      }} className={cn(FIELD_INPUT_CLS, isNum ? "w-24 text-right font-mono" : "w-56")} />
    )
  }

  const renderSchemaRow = (section: SettingsSectionDescriptor, field: SettingsFieldDescriptor, badgeTitle?: string) => {
    const loc = localizeSettingsField(activeLocale, section.id, field.key, field.label, field.description)
    return <SettingsRow key={`${section.namespace}.${field.key}`} title={loc.label} description={loc.description} control={renderField(section, field)} badge={badgeTitle && <span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[12px] font-normal text-[var(--ai4j-text-muted)]">{badgeTitle}</span>} />
  }

  return (
    <div data-testid="settings-view" className="flex min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] sm:flex-row">
      <SettingsSidebar width={modal ? 208 : railPane.size} activeId={nav.group} searchQuery={nav.query} remoteStatus={remoteStatus} poolAlertCount={poolAlertCount} onSelectSection={(id) => setNav((p) => ({ ...p, group: resolveSettingsGroup(id), query: "" }))} onSearchChange={(query) => setNav((p) => ({ ...p, query }))} />
      {!modal && <ResizeHandle edge="grow-right" currentSize={railPane.size} minSize={180} maxSize={280} onResize={railPane.setSize} onReset={railPane.resetSize} className="hidden sm:block" />}
      <div className="relative flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        <div
          data-tauri-drag-region={(!modal && !embeddedInPane) || undefined}
          onMouseDown={modal || embeddedInPane ? undefined : handleTitlebarMouseDown}
          className={cn(
            "flex shrink-0 select-none items-center justify-end gap-2 px-5 sm:px-6",
            modal ? "h-10" : "h-11",
            !modal && !embeddedInPane && hasOverlayWindowControls() && "pr-[148px]",
          )}
        >
          {flash?.kind === "saved" && <span className="inline-flex items-center gap-1 rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent-text)]"><Check className="h-3.5 w-3.5" /><span>{flash.text}</span></span>}
          {modal && onClose && (
            <button type="button" data-testid="settings-modal-close" aria-label={t("common.close")} onClick={onClose} className="flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors duration-200 hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]">
              <X className="h-4 w-4" />
            </button>
          )}
        </div>
        <div className={cn("min-h-0 flex-1 overflow-y-auto px-5 pb-6 sm:px-6", modal ? "pt-0" : "pt-1")}>
          {flash?.kind === "error" && <SettingsAlert tone="danger" className="mx-auto mb-4 max-w-3xl py-2" action={<button type="button" onClick={() => setFlash(null)} className="shrink-0 rounded p-0.5 hover:bg-rose-500/15 cursor-pointer"><X className="h-3 w-3" /></button>}><span className="truncate">{flash.text}</span></SettingsAlert>}

          {q ? (
            <div className="mx-auto max-w-2xl space-y-3">
              <div className="flex items-center justify-between px-1 text-[12px] text-[var(--ai4j-text-muted)]"><span>{t("settingsView.searchResultsTitle")}</span><span className="font-mono tabular-nums">{t("settingsView.searchMatchCount", { count: searchResults.length })}</span></div>
              {searchResults.length === 0 ? <EmptyDashedBox className="rounded-2xl py-12"><p className="text-[14px]">{t("settingsView.noSearchMatch", { query: nav.query })}</p><button type="button" onClick={() => setNav((p) => ({ ...p, query: "" }))} className="mt-2 text-[12px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer">{t("common.clearSearch")}</button></EmptyDashedBox>
                : <div className={SETTINGS_DIVIDE_CARD_CLS}>{searchResults.map(({ section, field, locSec }) => renderSchemaRow(section, field, locSec.title))}</div>}
            </div>
          ) : nav.group === SETTINGS_GENERAL_ID ? (
            <div className="mx-auto max-w-2xl space-y-5">
              <SettingsSectionHeader title={t("settings6.groupGeneral")} actions={<SegmentedControl<GeneralSubTab> size="sm" value={nav.generalSub} onValueChange={(generalSub) => setNav((p) => ({ ...p, generalSub }))} options={[{ value: "general", label: t("settings6.subGeneral") }, { value: "appearance", label: t("settings6.subAppearance") }]} />} />
              {nav.generalSub === "appearance" ? <AppearanceSettingsPanel settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} /> : (
                <div className="space-y-5">
                  <div className={SETTINGS_DIVIDE_CARD_CLS}>
                    <SettingsRow icon={<Languages className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} title={t("settings.displayLanguage")} control={<SegmentedControl<"zh-CN" | "en"> size="sm" value={activeLocale === "en" ? "en" : "zh-CN"} onValueChange={(code) => setAppLanguage(code)} options={[{ value: "zh-CN", label: t("settingsView.localeZh") }, { value: "en", label: "English" }]} />} />
                    {onToggleTeamCollaboration && <SettingsRow icon={<Users className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} title={t("settingsNav.teamCollabTitle")} control={<Switch checked={teamCollaborationEnabled} onCheckedChange={onToggleTeamCollaboration} />} />}
                    {onToggleDesktopNotifications && <SettingsRow icon={<Bell className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} title={t("settings.desktopNotifications")} description={typeof window !== "undefined" && "Notification" in window && Notification.permission === "denied" ? t("settings.desktopNotificationsDenied") : undefined} control={<Switch checked={desktopNotificationsEnabled} onCheckedChange={onToggleDesktopNotifications} />} />}
                    <SettingsRow icon={<Smartphone className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} title={t("settingsView.remote.title")} badge={<span className={cn("rounded-[var(--ai4j-radius-sm)] px-1.5 py-0.5 font-mono text-[12px]", remoteStatus?.enabled ? "bg-[var(--radix-green-3)] text-[var(--radix-green-11)]" : "bg-[var(--radix-gray-3)] text-[var(--radix-gray-11)]")}>{remoteStatus?.enabled ? t("common.enabled") : "127.0.0.1"}</span>} control={<button type="button" onClick={() => setNav((p) => ({ ...p, group: SETTINGS_REMOTE_ID }))} className="inline-flex items-center gap-1 rounded-lg bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 text-[12px] font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)] transition-colors duration-200 hover:bg-[var(--ai4j-surface-2)] cursor-pointer"><span>{t("settingsView.remoteAccessManage")}</span><ChevronRight className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /></button>} />
                  </div>
                  {generalSchemaSections.map((section) => {
                    const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
                    return (
                      <div key={section.id} className="space-y-2">
                        <div className="px-1"><h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{locSec.title}</h3>{locSec.description && <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{locSec.description}</p>}</div>
                        {section.namespace === "web" && webConfig && <div className="px-1 text-[12px] text-[var(--ai4j-text-muted)]">{t("settingsView.webStrategySummary", { searchMode: webConfig.searchMode, clientProvider: webConfig.effectiveClientSearchProvider, fetchProvider: webConfig.fetchProvider })}</div>}
                        <div className={SETTINGS_DIVIDE_CARD_CLS}>{section.fields.map((field) => renderSchemaRow(section, field))}</div>
                      </div>
                    )
                  })}
                </div>
              )}
            </div>
          ) : nav.group === SETTINGS_MODELS_ID ? (
            <div className="mx-auto max-w-4xl">
              <Suspense fallback={<div className="p-6 text-xs text-[var(--ai4j-text-dim)]">{t("common.loading")}</div>}>
                {modelsPanel}
              </Suspense>
            </div>
          )
            : nav.group === SETTINGS_MEMORY_ID ? <div className="-mx-[var(--ai4j-panel-px)] -mt-2 sm:-mx-8"><MemoryView client={client} connected={connected} workspaceName={workspaceName} activeSessionId={activeSessionId} onToast={(m) => onToast?.(m)} /></div>
            : nav.group === SETTINGS_CENTER_ID ? (
              <div data-testid="settings-center-panel" className="mx-auto max-w-3xl space-y-4">
                <SettingsSectionHeader icon={<Globe className="h-4 w-4 text-[var(--ai4j-text-muted)]" />} title={t("settings6.centerTitle")} actions={onOpenControlPlane && <Button variant="outline" size="sm" onClick={onOpenControlPlane}>{t("settings6.centerOpenOps")}</Button>} />
                <CenterMeshCard transport={client} onToast={onToast} />
                <div className={SETTINGS_CARD_CLS}><SettingsRow title={t("settings6.centerChannelsTitle")} control={<Button variant="outline" size="sm" onClick={() => setNav((p) => ({ ...p, group: SETTINGS_MODELS_ID }))}><span>{t("settings6.groupModels")}</span><ChevronRight className="h-3.5 w-3.5" /></Button>} /></div>
              </div>
            ) : nav.group === SETTINGS_REMOTE_ID ? <div className="mx-auto max-w-2xl"><RemoteAccessPanel client={client} connected={connected} onStatusChange={setRemoteStatus} onToast={onToast} /></div> : (
              <div data-testid="settings-system-panel" className="mx-auto max-w-3xl space-y-5">
                <SettingsSectionHeader title={t("settings6.groupSystem")} actions={<SegmentedControl<SystemSubTab> size="sm" value={nav.systemSub} onValueChange={(systemSub) => setNav((p) => ({ ...p, systemSub }))} options={[{ value: "doctor", label: t("settings6.subDoctor") }, { value: "host", label: getHostLifecycleCopy(activeLocale).subTabLabel }, { value: "network", label: t("settings6.subNetwork") }, { value: "docsync", label: t("ade.archiveDocSyncBtn") }, { value: "duty", label: t("ade.archiveDutyBtn") }, { value: "about", label: t("settings6.subAbout") }, ...(usagePanel ? [{ value: "usage" as const, label: t("settings6.subUsage") }] : [])]} />} />
                {onOpenControlPlane && <div className={SETTINGS_CARD_CLS}><SettingsRow icon={<ShieldCheck className="h-4 w-4 text-[var(--ai4j-text-muted)]" />} title={t("settings6.controlPlaneTitle")} control={<Button variant="outline" size="sm" data-testid="settings-open-control-plane" onClick={onOpenControlPlane}><span>{t("settings6.openControlPlaneBtn")}</span><ChevronRight className="h-3.5 w-3.5" /></Button>} /></div>}
                {nav.systemSub === "doctor" && <SettingsDoctorPanel activeLocale={activeLocale} doctorReport={doctor.report} doctorLoading={doctor.loading} doctorExporting={doctor.exporting} doctorExportResult={doctor.exportResult} doctorError={doctor.error} onRunChecks={() => void runDoctorChecks()} onExportDoctor={() => void handleExportDoctor()} />}
                {nav.systemSub === "host" && <HostLifecyclePanel client={client} connected={connected} authMismatch={authMismatch} onRecoverTokenHandshake={onRecoverTokenHandshake} activeLocale={activeLocale} onToast={onToast} />}
                {nav.systemSub === "network" && <NetworkProxySettingsPanel client={client} connected={connected} settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} />}
                {nav.systemSub === "docsync" && <Suspense fallback={<div className="py-8 text-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}><DocSyncConflictPane client={client} onToast={onToast} /></Suspense>}
                {nav.systemSub === "duty" && <Suspense fallback={<div className="py-8 text-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}><DutyGovernancePane client={client} onToast={onToast} /></Suspense>}
                {nav.systemSub === "about" && <AboutUpdatesPanel autoCheckToken={autoCheckUpdateToken} client={client} onReconnectDaemon={onReconnectDaemon} onToast={onToast} />}
                {nav.systemSub === "usage" && usagePanel && (
                  <div className="-mx-[var(--ai4j-panel-px)] sm:-mx-8">
                    <Suspense fallback={<div className="p-6 text-xs text-[var(--ai4j-text-dim)]">{t("common.loading")}</div>}>
                      {usagePanel}
                    </Suspense>
                  </div>
                )}
              </div>
            )}
        </div>
      </div>
    </div>
  )
}
