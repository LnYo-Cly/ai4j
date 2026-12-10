import { AlertCircle, Download, RefreshCw } from "lucide-react"
import type { AppLocale } from "@/i18n"
import { cn } from "@/lib/utils"
import type { DoctorExportResponse, DoctorReportResponse } from "@/types"

interface SettingsDoctorPanelProps {
  activeLocale: AppLocale
  doctorReport: DoctorReportResponse | null
  doctorLoading: boolean
  doctorExporting: boolean
  doctorExportResult: DoctorExportResponse | null
  doctorError: string | null
  onRunChecks: () => void
  onExportDoctor: () => void
}

export function SettingsDoctorPanel({
  activeLocale,
  doctorReport,
  doctorLoading,
  doctorExporting,
  doctorExportResult,
  doctorError,
  onRunChecks,
  onExportDoctor,
}: SettingsDoctorPanelProps) {
  const L = (en: string, zh: string) => (activeLocale === "en" ? en : zh)
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3 px-1">
        <div>
          <h2 className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">{L("Environment Diagnostics (ai4j doctor)", "环境自检与脱敏诊断 (ai4j doctor)")}</h2>
          <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-dim)]">{L("Check JVM, active shell profile, providers, memory, MCP, and export a secret-redacted bundle.", "一键检测 JVM、终端 Profile、模型配置、双作用域记忆与 MCP 状态，并导出自动脱敏诊断包。")}</p>
        </div>
        <div className="flex items-center gap-2">
          <button type="button" disabled={doctorLoading} onClick={onRunChecks} className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 text-[12px] font-medium text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-soft)] disabled:opacity-50 cursor-pointer">
            <RefreshCw className={cn("h-3.5 w-3.5", doctorLoading && "animate-spin")} />
            <span>{L("Run Checks", "重新检测")}</span>
          </button>
          <button type="button" disabled={doctorExporting} onClick={onExportDoctor} className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-[var(--ai4j-accent)] px-3 text-[12px] font-medium text-[var(--ai4j-accent-fg)] disabled:opacity-50 cursor-pointer">
            <Download className="h-3.5 w-3.5" />
            <span>{L("Export Redacted Bundle", "导出脱敏诊断包")}</span>
          </button>
        </div>
      </div>

      {doctorError && (
        <div className="flex items-center gap-2 rounded-xl border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-4 py-2.5 text-[12px] text-[var(--ai4j-danger)]">
          <AlertCircle className="h-4 w-4 shrink-0" />
          <span>{doctorError}</span>
        </div>
      )}

      {doctorExportResult?.path && (
        <div className="rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-4 py-2.5 text-[12px] text-emerald-700 dark:text-emerald-200">
          <span className="font-medium">{L("Saved redacted ZIP: ", "已保存脱敏 ZIP：")}</span>
          <span className="font-mono text-[11.5px] break-all">{doctorExportResult.path}</span>
        </div>
      )}

      <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        {doctorLoading && !doctorReport ? (
          <div className="px-5 py-8 text-center text-[12.5px] text-[var(--ai4j-text-dim)]">{L("Running environment checks…", "正在执行环境诊断…")}</div>
        ) : doctorReport?.checks?.length ? (
          doctorReport.checks.map((item) => {
            const s = item.status.toLowerCase()
            const badgeCls = s === "ok" || s === "healthy" ? "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300" : s === "warn" ? "bg-amber-500/15 text-amber-700 dark:text-amber-300" : "bg-rose-500/15 text-[var(--ai4j-danger)]"
            return (
              <div key={item.id} className="flex items-start justify-between gap-4 px-5 py-3.5">
                <div className="min-w-0 flex-1">
                  <div className="flex items-center gap-2">
                    <span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{item.name}</span>
                    {item.category && <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10px] text-[var(--ai4j-text-muted)]">{item.category}</span>}
                  </div>
                  <div className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{item.summary}</div>
                  {item.remediation && <div className="mt-1 text-[11.5px] text-amber-600 dark:text-amber-400">{item.remediation}</div>}
                </div>
                <span className={cn("shrink-0 rounded-full px-2 py-0.5 font-mono text-[10.5px] font-medium uppercase", badgeCls)}>{item.status}</span>
              </div>
            )
          })
        ) : (
          <div className="px-5 py-8 text-center text-[12.5px] text-[var(--ai4j-text-dim)]">{L("Click 'Run Checks' to inspect your local environment.", "点击「重新检测」运行环境自检。")}</div>
        )}
      </div>
    </div>
  )
}
