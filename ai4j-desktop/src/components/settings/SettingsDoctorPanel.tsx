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
  return (
    <div className="mx-auto max-w-2xl space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3 px-1">
        <div>
          <h2 className="text-[15px] font-semibold text-zinc-900 dark:text-zinc-100">
            {activeLocale === "en"
              ? "Environment Diagnostics (ai4j doctor)"
              : "环境自检与脱敏诊断 (ai4j doctor)"}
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
            onClick={onRunChecks}
            className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-zinc-200 bg-white px-3 text-[12px] font-medium text-zinc-700 hover:bg-zinc-50 disabled:opacity-50 dark:border-white/[0.1] dark:bg-[#161619] dark:text-zinc-200 dark:hover:bg-white/[0.06] cursor-pointer"
          >
            <RefreshCw className={cn("h-3.5 w-3.5", doctorLoading && "animate-spin")} />
            <span>{activeLocale === "en" ? "Run Checks" : "重新检测"}</span>
          </button>
          <button
            type="button"
            disabled={doctorExporting}
            onClick={onExportDoctor}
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
  )
}
