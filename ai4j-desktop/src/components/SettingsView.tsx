import {
  Activity,
  AlertCircle,
  Bell,
  Bot,
  Check,
  ChevronRight,
  Download,
  Globe,
  Languages,
  Puzzle,
  RefreshCw,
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
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { setAppLanguage, type AppLocale } from "@/i18n"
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

const REMOTE_ACCESS_SECTION_ID = "__remote_access__"
const DOCTOR_SECTION_ID = "__doctor__"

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
}

function SectionIcon({ icon }: { icon?: string }) {
  if (icon === "bot") return <Bot className="h-4 w-4" />
  if (icon === "shield") return <ShieldCheck className="h-4 w-4" />
  if (icon === "globe") return <Globe className="h-4 w-4" />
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
    if (activeId === REMOTE_ACCESS_SECTION_ID || activeId === DOCTOR_SECTION_ID) return
    if (sections.length > 0 && !sections.some((s) => s.id === activeId)) {
      setActiveId(sections[0].id)
    }
  }, [sections, activeId])

  const isRemoteSectionActive = activeId === REMOTE_ACCESS_SECTION_ID
  const isDoctorSectionActive = activeId === DOCTOR_SECTION_ID
  const railPane = useResizablePane("ai4j:pane:settings-rail", 208, 176, 320)
  const activeSection: SettingsSectionDescriptor | undefined =
    isRemoteSectionActive || isDoctorSectionActive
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
          className="h-8 w-24 rounded-lg bg-zinc-50 px-2.5 text-right font-mono text-[12px] text-zinc-800 outline-none ring-1 ring-zinc-200/80 transition-colors focus:bg-white focus:ring-blue-400/70 dark:bg-[#111114] dark:text-zinc-100 dark:ring-white/[0.09] dark:focus:bg-[#141418] dark:focus:ring-blue-500/60"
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
        className="h-8 w-56 rounded-lg bg-zinc-50 px-2.5 text-[12px] text-zinc-800 outline-none ring-1 ring-zinc-200/80 transition-colors placeholder:text-zinc-400 focus:bg-white focus:ring-blue-400/70 dark:bg-[#111114] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:ring-white/[0.09] dark:focus:bg-[#141418] dark:focus:ring-blue-500/60"
      />
    )
  }

  return (
    <div className="flex h-full min-h-0 flex-col bg-[#FAFAFB] sm:flex-row dark:bg-[#0C0C0E]">
      {/* Settings Section Sidebar (Horizontal scrollable tabs on mobile <640px, resizable vertical rail on sm+) */}
      <div
        style={{ ["--settings-rail-w" as string]: `${railPane.size}px` }}
        className="shrink-0 border-b border-zinc-200/75 bg-white/70 p-2.5 sm:w-[var(--settings-rail-w)] sm:border-r sm:border-b-0 sm:p-3 dark:border-white/[0.07] dark:bg-[#111113]"
      >
        <div className="flex items-center gap-1 overflow-x-auto sm:block sm:space-y-0.5">
          {sections.map((s) => (
            <button
              key={s.id}
              type="button"
              onClick={() => {
                setActiveId(s.id)
                setSearchQuery("")
              }}
              className={cn(
                "flex shrink-0 items-center gap-2 rounded-lg px-2.5 py-2 text-left text-[12.5px] transition-colors sm:w-full sm:gap-2.5 cursor-pointer",
                !normalizedQuery && activeSection?.id === s.id
                  ? "bg-zinc-100 font-medium text-zinc-900 dark:bg-white/[0.08] dark:text-zinc-100"
                  : "text-zinc-500 hover:bg-zinc-100/60 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-white/[0.04] dark:hover:text-zinc-200",
              )}
            >
              <SectionIcon icon={s.icon} />
              <span className="truncate">{s.title}</span>
            </button>
          ))}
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
      <div className="min-w-0 flex-1 overflow-y-auto px-4 py-5 sm:px-8 sm:py-6">
        {isRemoteSectionActive && !normalizedQuery ? (
          <div className="mx-auto max-w-2xl">
            <RemoteAccessPanel
              client={client}
              connected={connected}
              onStatusChange={setRemoteStatus}
              onToast={onToast}
            />
          </div>
        ) : isDoctorSectionActive && !normalizedQuery ? (
          <div className="mx-auto max-w-2xl space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-3 px-1">
              <div>
                <h2 className="text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
                  {activeLocale === "en" ? "Environment Diagnostics (ai4j doctor)" : "环境自检与脱敏诊断 (ai4j doctor)"}
                </h2>
                <p className="mt-0.5 text-[12px] text-zinc-400">
                  {activeLocale === "en"
                    ? "Check JVM, active shell profile, providers, memory, MCP, and export a secret-redacted bundle."
                    : "一键检测 JVM、终端 Profile、模型配置、双作用域记忆与 MCP 状态，并导出自动脱敏诊断包。"}
                </p>
              </div>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={doctorLoading}
                  onClick={() => void runDoctorChecks()}
                  className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-zinc-200 bg-white px-3 text-[12px] font-medium text-zinc-700 hover:bg-zinc-50 disabled:opacity-50 dark:border-white/[0.1] dark:bg-[#161619] dark:text-zinc-200 dark:hover:bg-white/[0.06] cursor-pointer"
                >
                  <RefreshCw className={cn("h-3.5 w-3.5", doctorLoading && "animate-spin")} />
                  <span>{activeLocale === "en" ? "Run Checks" : "重新检测"}</span>
                </button>
                <button
                  type="button"
                  disabled={doctorExporting}
                  onClick={() => void handleExportDoctor()}
                  className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-zinc-900 px-3 text-[12px] font-medium text-white hover:bg-zinc-800 disabled:opacity-50 dark:bg-zinc-100 dark:text-zinc-900 dark:hover:bg-white cursor-pointer"
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>{activeLocale === "en" ? "Export Redacted Bundle" : "导出脱敏诊断包"}</span>
                </button>
              </div>
            </div>

            {doctorError && (
              <div className="flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-2.5 text-[12px] text-rose-700 dark:border-rose-500/30 dark:bg-rose-500/10 dark:text-rose-300">
                <AlertCircle className="h-4 w-4 shrink-0" />
                <span>{doctorError}</span>
              </div>
            )}

            {doctorExportResult?.path && (
              <div className="rounded-xl border border-emerald-200 bg-emerald-50/70 px-4 py-2.5 text-[12px] text-emerald-800 dark:border-emerald-500/30 dark:bg-emerald-500/10 dark:text-emerald-200">
                <span className="font-medium">
                  {activeLocale === "en" ? "Saved redacted ZIP: " : "已保存脱敏 ZIP："}
                </span>
                <span className="font-mono text-[11.5px] break-all">{doctorExportResult.path}</span>
              </div>
            )}

            <div className="divide-y divide-zinc-100 rounded-2xl border border-zinc-200/80 bg-white dark:divide-white/[0.06] dark:border-white/[0.07] dark:bg-[#161619]">
              {doctorLoading && !doctorReport ? (
                <div className="px-5 py-8 text-center text-[12.5px] text-zinc-400">
                  {activeLocale === "en" ? "Running environment checks…" : "正在执行环境诊断…"}
                </div>
              ) : doctorReport?.checks?.length ? (
                doctorReport.checks.map((item) => {
                  const s = item.status.toLowerCase()
                  const badgeCls =
                    s === "ok" || s === "healthy"
                      ? "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/15 dark:text-emerald-300"
                      : s === "warn"
                        ? "bg-amber-50 text-amber-700 dark:bg-amber-500/15 dark:text-amber-300"
                        : "bg-rose-50 text-rose-700 dark:bg-rose-500/15 dark:text-rose-300"
                  return (
                    <div key={item.id} className="flex items-start justify-between gap-4 px-5 py-3.5">
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-2">
                          <span className="text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                            {item.name}
                          </span>
                          {item.category && (
                            <span className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                              {item.category}
                            </span>
                          )}
                        </div>
                        <div className="mt-0.5 text-[12px] text-zinc-500 dark:text-zinc-400">
                          {item.summary}
                        </div>
                        {item.remediation && (
                          <div className="mt-1 text-[11.5px] text-amber-600 dark:text-amber-400">
                            {item.remediation}
                          </div>
                        )}
                      </div>
                      <span
                        className={cn(
                          "shrink-0 rounded-full px-2 py-0.5 font-mono text-[10.5px] font-medium uppercase",
                          badgeCls,
                        )}
                      >
                        {item.status}
                      </span>
                    </div>
                  )
                })
              ) : (
                <div className="px-5 py-8 text-center text-[12.5px] text-zinc-400">
                  {activeLocale === "en"
                    ? "Click 'Run Checks' to inspect your local environment."
                    : "点击「重新检测」运行环境自检。"}
                </div>
              )}
            </div>
          </div>
        ) : activeSection ? (
          <div className="mx-auto max-w-2xl space-y-4">
            {/* Appearance & Display Language + Desktop Notifications + Mobile Remote Quick Entry Card */}
            {!normalizedQuery && activeSection.id === sections[0]?.id && (
              <div className="divide-y divide-zinc-100 rounded-2xl border border-zinc-200/80 bg-white dark:divide-white/[0.06] dark:border-white/[0.07] dark:bg-[#161619]">
                <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-5 py-3.5">
                  <div className="min-w-[180px] flex-1">
                    <div className="flex items-center gap-1.5 text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                      <Languages className="h-3.5 w-3.5 text-blue-500 dark:text-blue-400" />
                      <span>{t("settings.displayLanguage")}</span>
                    </div>
                    <div className="mt-0.5 text-[11.5px] leading-relaxed text-zinc-400">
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
                  <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-5 py-3.5">
                    <div className="min-w-[180px] flex-1">
                      <div className="flex items-center gap-1.5 text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                        <Bell className="h-3.5 w-3.5 text-indigo-500 dark:text-indigo-400" />
                        <span>{t("settings.desktopNotifications")}</span>
                      </div>
                      <div className="mt-0.5 text-[11.5px] leading-relaxed text-zinc-400">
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
                <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-5 py-3.5">
                  <div className="min-w-[180px] flex-1">
                    <div className="flex items-center gap-1.5 text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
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
                    <div className="mt-0.5 text-[11.5px] leading-relaxed text-zinc-400">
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
                  className="h-9 w-full rounded-xl border border-zinc-200/85 bg-white pr-8 pl-9 text-[12.5px] text-zinc-800 placeholder:text-zinc-400 transition-colors focus:border-blue-400 focus:outline-none dark:border-white/[0.08] dark:bg-[#141417] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:focus:border-blue-500/70"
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
                  <div className="rounded-2xl border border-dashed border-zinc-200 bg-white/70 px-6 py-12 text-center dark:border-white/[0.08] dark:bg-[#141417]">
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
                  <div className="rounded-2xl border border-zinc-200/80 bg-white divide-y divide-zinc-100 dark:border-white/[0.07] dark:bg-[#161619] dark:divide-white/[0.06]">
                    {searchResults.map(({ section, field }) => (
                      <div key={`${section.namespace}.${field.key}`} className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-5 py-3.5">
                        <div className="min-w-[180px] flex-1">
                          <div className="flex items-center gap-2">
                            <span className="text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                              {field.label}
                            </span>
                            <span className="rounded-md bg-zinc-100 px-1.5 py-0.5 text-[10.5px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                              {section.title}
                            </span>
                          </div>
                          {field.description && (
                            <div className="mt-0.5 text-[11.5px] leading-relaxed text-zinc-400">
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
                      {activeSection.title}
                    </h2>
                    {activeSection.description && (
                      <p className="mt-0.5 text-[12px] text-zinc-400">{activeSection.description}</p>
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

                <div className="rounded-2xl border border-zinc-200/80 bg-white divide-y divide-zinc-100 dark:border-white/[0.07] dark:bg-[#161619] dark:divide-white/[0.06]">
                  {activeSection.fields.map((field) => (
                    <div key={field.key} className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2.5 px-5 py-3.5">
                      <div className="min-w-[180px] flex-1">
                        <div className="text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                          {field.label}
                        </div>
                        {field.description && (
                          <div className="mt-0.5 text-[11.5px] leading-relaxed text-zinc-400">
                            {field.description}
                          </div>
                        )}
                      </div>
                      <div className="shrink-0">{renderField(activeSection, field)}</div>
                    </div>
                  ))}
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
