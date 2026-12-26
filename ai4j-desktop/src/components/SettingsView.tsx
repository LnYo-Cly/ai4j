import { TranscriptWidthControl } from "@/components/settings/TranscriptWidthControl"
import { DesktopNotificationRow } from "@/components/settings/DesktopNotificationRow"
import { BookOpen, Check, ChevronRight, Users, X } from "lucide-react"
import type React from "react"
import { Suspense, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { AcpAgentCatalogView } from "@/components/agents/AcpAgentCatalogView"
import { MemoryView } from "@/components/MemoryView"
import { RemoteAccessPanel } from "@/components/RemoteAccessPanel"
import { AboutUpdatesPanel } from "@/components/settings/AboutUpdatesPanel"
import { AppearanceSettingsPanel } from "@/components/settings/AppearanceSettingsPanel"
import { HostLifecyclePanel } from "@/components/settings/HostLifecyclePanel"
import { NetworkProxySettingsPanel } from "@/components/settings/NetworkProxySettingsPanel"
import { SettingsCenterSyncPanel } from "@/components/settings/SettingsCenterSyncPanel"
import { SettingsDoctorPanel } from "@/components/settings/SettingsDoctorPanel"
import {
  getSettingsSectionLabel,
  isSystemSettingsSection,
  resolveSettingsSection,
  SETTINGS_ABOUT_ID,
  SETTINGS_AGENTS_ID,
  SETTINGS_APPEARANCE_ID,
  SETTINGS_CENTER_ID,
  SETTINGS_DOCTOR_ID,
  SETTINGS_GENERAL_ID,
  SETTINGS_HOST_ID,
  SETTINGS_KNOWLEDGE_SEARCH_ID,
  SETTINGS_MEMORY_ID,
  SETTINGS_MODELS_ID,
  SETTINGS_NETWORK_ID,
  SETTINGS_REMOTE_ID,
  SETTINGS_USAGE_ID,
  type SettingsSectionId,
} from "@/components/settings/settingsIds"
import { SettingsSidebar } from "@/components/settings/SettingsSidebar"
import { EmptyDashedBox, SETTINGS_DIVIDE_CARD_CLS, SettingsAlert, SettingsNavContext, SettingsRow, SettingsSectionHeader, toErrMsg } from "@/components/settings/settingsPrimitives"
import { handleTitlebarMouseDown, hasOverlayWindowControls } from "@/components/WindowControls"
import { Button } from "@/components/ui/button"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { setAppLanguage, type AppLocale } from "@/i18n"
import { localizeSettingsField, localizeSettingsOption, localizeSettingsSection } from "@/i18n/settingsSchema"
import { cn } from "@/lib/utils"
import type { DoctorExportResponse, DoctorReportResponse, RemoteAccessStatus, SettingsFieldDescriptor, SettingsSectionDescriptor, SettingsSnapshot, WebConfigSnapshot } from "@/types"

export interface SettingsViewProps {
  client: DesktopDaemonClient; connected?: boolean; authMismatch?: boolean; onRecoverTokenHandshake?: () => Promise<void> | void; onReconnectDaemon?: () => Promise<void> | void
  settings: SettingsSnapshot | null; webConfig?: WebConfigSnapshot | null
  workspaceName?: string; activeSessionId?: string | null; desktopNotificationsEnabled?: boolean
  onToggleDesktopNotifications?: (next: boolean) => void; teamCollaborationEnabled?: boolean
  onToggleTeamCollaboration?: (next: boolean) => void; onUpdateSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onOpenControlPlane?: () => void; onOpenCenterControlPlane?: () => void; initialSection?: string | null; modelsPanel?: React.ReactNode; agentsPanel?: React.ReactNode; usagePanel?: React.ReactNode
  onToast?: (message: string) => void; poolAlertCount?: number; autoCheckUpdateToken?: number; onConsumeUpdateCheckToken?: () => void
  modal?: boolean; embeddedInPane?: boolean; isMac?: boolean; onClose?: () => void
}

const FIELD_INPUT_CLS = "h-[var(--ai4j-control-h)] rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-xs text-[var(--ai4j-text-primary)] outline-none ring-1 ring-[var(--ai4j-border-default)] placeholder:text-[var(--ai4j-text-dim)] focus:ring-[var(--ai4j-accent)]"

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
  onToggleTeamCollaboration, onUpdateSection, onOpenControlPlane, onOpenCenterControlPlane, initialSection = null,
  modelsPanel, agentsPanel, usagePanel, onToast, poolAlertCount = 0, autoCheckUpdateToken = 0, onConsumeUpdateCheckToken, modal = false, embeddedInPane = false, isMac, onClose,
}: SettingsViewProps) {
  const { t, i18n } = useTranslation()
  const activeLocale: AppLocale = i18n.language?.startsWith("en") ? "en" : "zh-CN"
  const sections = settings?.sections ?? []
  const [nav, setNav] = useState<{ section: SettingsSectionId; query: string }>(() => ({ section: resolveSettingsSection(initialSection), query: "" }))
  const [savingKey, setSavingKey] = useState<string | null>(null)
  const [flash, setFlash] = useState<{ kind: "saved" | "error"; text: string } | null>(null)
  const [remoteStatus, setRemoteStatus] = useState<RemoteAccessStatus | null>(null)
  const [doctor, setDoctor] = useState({ report: null as DoctorReportResponse | null, loading: false, exporting: false, exportResult: null as DoctorExportResponse | null, error: null as string | null })
  const railPane = useResizablePane("ai4j:pane:settings-rail", 240, 200, 300)

  useEffect(() => { if (initialSection) setNav({ section: resolveSettingsSection(initialSection), query: "" }) }, [initialSection])
  useEffect(() => {
    let active = true
    void client.getRemoteStatus?.().then((st) => { if (active && st) setRemoteStatus(st) }).catch(() => {})
    return () => { active = false }
  }, [client])
  useEffect(() => {
    if (autoCheckUpdateToken <= 0) return
    setNav((p) => ({ ...p, section: SETTINGS_ABOUT_ID, query: "" }))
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
  useEffect(() => { if (nav.section === SETTINGS_DOCTOR_ID && !doctor.report && !doctor.loading && connected) void runDoctorChecks() }, [nav.section, connected])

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
  const GENERAL_SCHEMA_IDS = useMemo(() => new Set(["general", "shell", "security"]), [])
  const AGENT_SCHEMA_IDS = useMemo(() => new Set(["agent", "harness"]), [])
  const KNOWLEDGE_SEARCH_SCHEMA_IDS = useMemo(() => new Set(["webSearch", "knowledge", "docParser"]), [])
  const MODELS_SCHEMA_IDS = useMemo(() => new Set(["models"]), [])

  const generalSchemaSections = useMemo(
    () => sections
      .filter((s) => GENERAL_SCHEMA_IDS.has(s.id))
      .map((s) => (s.id === "general" ? { ...s, fields: s.fields.filter((f) => f.key !== "theme") } : s))
      .filter((s) => s.fields.length > 0),
    [GENERAL_SCHEMA_IDS, sections],
  )
  const agentSchemaSections = useMemo(() => sections.filter((s) => AGENT_SCHEMA_IDS.has(s.id)), [AGENT_SCHEMA_IDS, sections])
  const knowledgeSearchSchemaSections = useMemo(() => sections.filter((s) => KNOWLEDGE_SEARCH_SCHEMA_IDS.has(s.id)), [KNOWLEDGE_SEARCH_SCHEMA_IDS, sections])
  const modelsSchemaSections = useMemo(() => sections.filter((s) => MODELS_SCHEMA_IDS.has(s.id)), [MODELS_SCHEMA_IDS, sections])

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
    const label = localizeSettingsField(activeLocale, section.id, field.key, field.label).label
    if (section.namespace === "general" && field.key === "transcriptWidthPercent") {
      return <TranscriptWidthControl label={label} value={Number(val ?? 64)} busy={busy} onSave={next => commitField(section.namespace, field.key, next)} />
    }
    if (field.type === "boolean") return <Switch aria-label={label} checked={Boolean(val)} disabled={busy} onCheckedChange={(next) => void commitField(section.namespace, field.key, next)} />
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
    return <SettingsRow key={`${section.namespace}.${field.key}`} title={loc.label} description={loc.description} control={renderField(section, field)} badge={badgeTitle && <span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-xs font-normal text-[var(--ai4j-text-muted)]">{badgeTitle}</span>} />
  }

  const generalCard = "divide-y divide-[var(--ai4j-border-subtle)] rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-4"
  const renderSchemaSectionBlock = (section: SettingsSectionDescriptor) => {
    const locSec = localizeSettingsSection(activeLocale, section.id, section.title, section.description)
    return (
      <div key={section.id} className="space-y-2">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <h3 className="text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{locSec.title}</h3>
          {section.namespace === "web" && webConfig && <span className="font-mono text-xs text-[var(--ai4j-text-dim)]">{t("settingsView.webStrategySummary", { searchMode: webConfig.searchMode, clientProvider: webConfig.effectiveClientSearchProvider, fetchProvider: webConfig.fetchProvider })}</span>}
        </div>
        <div className={GENERAL_SCHEMA_IDS.has(section.id) ? generalCard : SETTINGS_DIVIDE_CARD_CLS}>{section.fields.map((field) => renderSchemaRow(section, field))}</div>
      </div>
    )
  }

  return (
    <div data-testid="settings-view" className="flex min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] sm:flex-row">
      <SettingsSidebar width={modal ? 208 : railPane.size} activeId={nav.section} activeLocale={activeLocale} searchQuery={nav.query} remoteStatus={remoteStatus} poolAlertCount={poolAlertCount} hasUsagePanel={Boolean(usagePanel)} onBack={!embeddedInPane ? onClose : undefined} isMac={isMac} onSelectSection={(id) => setNav((p) => ({ ...p, section: resolveSettingsSection(id), query: "" }))} onSearchChange={(query) => setNav((p) => ({ ...p, query }))} />
      {!modal && <ResizeHandle edge="grow-right" currentSize={railPane.size} minSize={200} maxSize={300} onResize={railPane.setSize} onReset={railPane.resetSize} className="hidden sm:block" />}
      <div className="relative flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        <div
          data-tauri-drag-region={(!modal && !embeddedInPane) || undefined}
          onMouseDown={modal || embeddedInPane ? undefined : handleTitlebarMouseDown}
          className={cn(
            "flex shrink-0 select-none items-center justify-end gap-2 px-6 sm:px-10",
            modal ? "h-10" : "h-11",
            !modal && !embeddedInPane && hasOverlayWindowControls() && "pr-[148px]",
          )}
        >
          {flash?.kind === "saved" && <span className="inline-flex items-center gap-1 rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-xs font-medium text-[var(--ai4j-accent-text)]"><Check className="h-3.5 w-3.5" /><span>{flash.text}</span></span>}
          {modal && onClose && (
            <button type="button" data-testid="settings-modal-close" aria-label={t("common.close")} onClick={onClose} className="flex h-7 w-7 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors duration-200 hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]">
              <X className="h-4 w-4" />
            </button>
          )}
        </div>
        <div className={cn("min-h-0 flex-1 overflow-y-auto px-6 pb-10 sm:px-10", modal ? "pt-0" : "pt-1")}>
          {flash?.kind === "error" && <SettingsAlert tone="danger" className="mx-auto mb-4 max-w-3xl py-2" action={<button type="button" onClick={() => setFlash(null)} className="shrink-0 rounded p-0.5 hover:bg-rose-500/15 cursor-pointer"><X className="h-3 w-3" /></button>}><span className="truncate">{flash.text}</span></SettingsAlert>}

          {q ? (
            <div className="mx-auto max-w-3xl space-y-3">
              <div className="flex items-center justify-between text-xs text-[var(--ai4j-text-muted)]"><span>{t("settingsView.searchResultsTitle")}</span><span className="font-mono tabular-nums">{t("settingsView.searchMatchCount", { count: searchResults.length })}</span></div>
              {searchResults.length === 0 ? <EmptyDashedBox className="rounded-2xl py-12"><p className="text-[14px]">{t("settingsView.noSearchMatch", { query: nav.query })}</p><button type="button" onClick={() => setNav((p) => ({ ...p, query: "" }))} className="mt-2 text-xs font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer">{t("common.clearSearch")}</button></EmptyDashedBox>
                : <div className={SETTINGS_DIVIDE_CARD_CLS}>{searchResults.map(({ section, field, locSec }) => renderSchemaRow(section, field, locSec.title))}</div>}
            </div>
          ) : nav.section === SETTINGS_GENERAL_ID ? (
            <div className="mx-auto max-w-3xl space-y-6">
              <SettingsSectionHeader title={getSettingsSectionLabel(SETTINGS_GENERAL_ID, activeLocale)} />
              <div className="space-y-6">
                <section className="space-y-2">
                  <h3 className="text-[15px] font-semibold tracking-tight">{t("settingsView.languageNotifications")}</h3>
                  <div className={generalCard}>
                    <SettingsRow title={t("settings.displayLanguage")} control={<SegmentedControl<"zh-CN" | "en"> size="sm" value={activeLocale === "en" ? "en" : "zh-CN"} onValueChange={(code) => setAppLanguage(code)} options={[{ value: "zh-CN", label: t("settingsView.localeZh") }, { value: "en", label: "English" }]} />} />
                    {onToggleDesktopNotifications && <DesktopNotificationRow enabled={desktopNotificationsEnabled} onToggle={onToggleDesktopNotifications} />}
                  </div>
                </section>
                {generalSchemaSections.map(renderSchemaSectionBlock)}
              </div>
            </div>
          ) : nav.section === SETTINGS_APPEARANCE_ID ? (
            <AppearanceSettingsPanel settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} />
          ) : nav.section === SETTINGS_MODELS_ID ? (
            <SettingsNavContext.Provider value={(section) => setNav({ section, query: "" })}>
              <div className="mx-auto max-w-4xl space-y-6">
                <Suspense fallback={<div className="p-6 text-xs text-[var(--ai4j-text-dim)]">{t("common.loading")}</div>}>
                  {modelsPanel}
                </Suspense>
                {modelsSchemaSections.length > 0 && (
                  <div className="space-y-6">{modelsSchemaSections.map(renderSchemaSectionBlock)}</div>
                )}
              </div>
            </SettingsNavContext.Provider>
          ) : nav.section === SETTINGS_AGENTS_ID ? (
            <SettingsNavContext.Provider value={(section) => setNav({ section, query: "" })}>
              <div data-testid="settings-agents-panel" className="mx-auto max-w-3xl space-y-6">
                <Suspense fallback={<div className="p-6 text-xs text-[var(--ai4j-text-dim)]">{t("common.loading")}</div>}>
                  {agentsPanel ?? <AcpAgentCatalogView client={client} connected={connected} onToast={onToast} onOpenModels={() => setNav((p) => ({ ...p, section: SETTINGS_MODELS_ID }))} />}
                </Suspense>
                {(onToggleTeamCollaboration || agentSchemaSections.length > 0) && (
                  <div className="space-y-6 pt-2">
                    {onToggleTeamCollaboration && (
                      <div className={SETTINGS_DIVIDE_CARD_CLS}>
                        <SettingsRow icon={<Users className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />} title={t("settingsNav.teamCollabTitle")} control={<Switch checked={teamCollaborationEnabled} onCheckedChange={onToggleTeamCollaboration} />} />
                      </div>
                    )}
                    {agentSchemaSections.map(renderSchemaSectionBlock)}
                  </div>
                )}
              </div>
            </SettingsNavContext.Provider>
          ) : nav.section === SETTINGS_MEMORY_ID ? (
            <div className="-mx-6 -mt-1 sm:-mx-10"><MemoryView client={client} connected={connected} workspaceName={workspaceName} activeSessionId={activeSessionId} onToast={(m) => onToast?.(m)} /></div>
          ) : nav.section === SETTINGS_KNOWLEDGE_SEARCH_ID ? (
            <div data-testid="settings-knowledge-search-panel" className="mx-auto max-w-3xl space-y-6">
              <SettingsSectionHeader icon={<BookOpen className="h-4 w-4 text-[var(--ai4j-text-muted)]" />} title={getSettingsSectionLabel(SETTINGS_KNOWLEDGE_SEARCH_ID, activeLocale)} />
              {knowledgeSearchSchemaSections.length > 0 ? (
                <div className="space-y-6">{knowledgeSearchSchemaSections.map(renderSchemaSectionBlock)}</div>
              ) : (
                <EmptyDashedBox className="rounded-2xl py-8">{t("common.loading")}</EmptyDashedBox>
              )}
            </div>
          ) : nav.section === SETTINGS_CENTER_ID ? (
            <SettingsCenterSyncPanel
              client={client}
              meshCard={<CenterMeshCard transport={client} onToast={onToast} />}
              onOpenControlPlane={onOpenCenterControlPlane ?? onOpenControlPlane}
              onToast={onToast}
            />
          ) : nav.section === SETTINGS_REMOTE_ID ? (
            <div className="mx-auto max-w-3xl"><RemoteAccessPanel client={client} connected={connected} onStatusChange={setRemoteStatus} onToast={onToast} /></div>
          ) : isSystemSettingsSection(nav.section) ? (
            <div data-testid="settings-system-panel" className="mx-auto max-w-3xl space-y-5">
              {nav.section === SETTINGS_DOCTOR_ID && (
                <SettingsDoctorPanel activeLocale={activeLocale} doctorReport={doctor.report} doctorLoading={doctor.loading} doctorExporting={doctor.exporting} doctorExportResult={doctor.exportResult} doctorError={doctor.error} onRunChecks={() => void runDoctorChecks()} onExportDoctor={() => void handleExportDoctor()} />
              )}
              {nav.section === SETTINGS_HOST_ID && <HostLifecyclePanel client={client} connected={connected} authMismatch={authMismatch} onRecoverTokenHandshake={onRecoverTokenHandshake} activeLocale={activeLocale} onToast={onToast} />}
              {nav.section === SETTINGS_NETWORK_ID && <NetworkProxySettingsPanel client={client} connected={connected} settings={settings} activeLocale={activeLocale} onUpdateSection={onUpdateSection} onToast={onToast} />}
              {nav.section === SETTINGS_ABOUT_ID && <AboutUpdatesPanel autoCheckToken={autoCheckUpdateToken} client={client} onReconnectDaemon={onReconnectDaemon} onToast={onToast} />}
              {nav.section === SETTINGS_USAGE_ID && usagePanel && (
                <Suspense fallback={<div className="p-6 text-xs text-[var(--ai4j-text-dim)]">{t("common.loading")}</div>}>
                  {usagePanel}
                </Suspense>
              )}
            </div>
          ) : null}
        </div>
      </div>
    </div>
  )
}
