import { RefreshCw } from "lucide-react"
import { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"
import type { AcpPresetItem, DetectedCliInstallation } from "@/types"
import { AgentCliIcon } from "./AgentCliIcon"
import { formatShortVersion } from "./harnessShared"

interface AcpClientDetectionBarProps {
  presets: AcpPresetItem[]
  detectedInstallations: DetectedCliInstallation[]
  isScanning: boolean
  onRescan: () => void
  onSelectPreset: (prefill: { runtimeType: "acp"; name: string; command: string; args: string }) => void
}

function statusOrder(p: AcpPresetItem, isInstalled: boolean): number {
  if (p.builtin || p.id === "ai4j-acp") return 0
  if (p.detectionStatus === "ready" || (isInstalled && p.acpAvailable !== false)) return 1
  if (isInstalled) return 2
  return 3
}

export function AcpClientDetectionBar({
  presets,
  detectedInstallations,
  isScanning,
  onRescan,
  onSelectPreset,
}: AcpClientDetectionBarProps) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")

  const installationByKind = useMemo(() => {
    const map = new Map<string, DetectedCliInstallation>()
    for (const inst of detectedInstallations) {
      if (inst.kindId) map.set(inst.kindId.toLowerCase(), inst)
    }
    return map
  }, [detectedInstallations])

  const enriched = useMemo(() => {
    return presets
      .map((p) => {
        const detected = p.clientKind ? installationByKind.get(p.clientKind.toLowerCase()) : undefined
        const isInstalled = Boolean(p.installed || detected)
        const isCliOnly = isInstalled && !p.builtin && p.detectionStatus === "cli-only"
        const version = formatShortVersion(p.version || detected?.version)
        const rawVersion = p.rawVersion || detected?.rawVersion || detected?.version || null
        const executablePath = p.executablePath || detected?.executablePath || null
        return { preset: p, detected, isInstalled, isCliOnly, version, rawVersion, executablePath }
      })
      .sort((a, b) => statusOrder(a.preset, a.isInstalled) - statusOrder(b.preset, b.isInstalled))
  }, [presets, installationByKind])

  const detectedCount = useMemo(() => enriched.filter((e) => e.isInstalled).length, [enriched])

  if (enriched.length === 0) return null

  return (
    <div className="mt-3 flex flex-wrap items-center gap-1.5">
      <span className="mr-0.5 text-[11px] text-zinc-400">
        {t("harness.runtime.localClients")}
        <span className="ml-1 font-mono text-[10.5px] text-zinc-500 dark:text-zinc-400">
          {detectedCount}/{enriched.length}
        </span>
      </span>

      {enriched.map(({ preset: p, isInstalled, isCliOnly, version, rawVersion, executablePath }) => {
        const label = p.name || p.label || p.id
        const cmdPreview = [p.command, ...(p.args ?? [])].filter(Boolean).join(" ")
        const statusText = p.builtin || p.id === "ai4j-acp"
          ? isEn
            ? "Built-in ACP client"
            : "内置 ACP 客户端"
          : isInstalled
            ? isCliOnly
              ? isEn
                ? `CLI detected (${p.detectedCommand || p.cliCommand}); ACP bridge "${p.command}" not on PATH`
                : `已检测到本地 ${p.detectedCommand || p.cliCommand}（未检测到 ${p.command} ACP 桥接）`
              : isEn
                ? "Installed & ready for ACP"
                : "已安装并支持 ACP"
            : isEn
              ? `Not installed locally (expected "${p.cliCommand || p.command}")`
              : `本地未检测到（需安装 ${p.cliCommand || p.command}）`

        const tipLines = [
          `${label}${version ? ` v${version}` : ""}`,
          statusText,
          rawVersion && rawVersion !== version ? `${isEn ? "Version" : "版本"}: ${rawVersion}` : null,
          executablePath ? `${isEn ? "Path" : "路径"}: ${executablePath}` : null,
          `${isEn ? "ACP" : "启动"}: ${cmdPreview}`,
        ]
          .filter(Boolean)
          .join("\n")

        return (
          <Tip key={p.id} content={<span className="whitespace-pre-line">{tipLines}</span>}>
            <button
              type="button"
              onClick={() =>
                onSelectPreset({
                  runtimeType: "acp",
                  name: label,
                  command: p.command,
                  args: (p.args ?? []).join(" "),
                })
              }
              className={cn(
                "inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-1 text-[11.5px] transition-colors cursor-pointer",
                isInstalled
                  ? "border-zinc-200/90 bg-[#FAFAFB] text-zinc-800 hover:border-blue-400 hover:text-blue-700 dark:hover:text-blue-300 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-100"
                  : "border-zinc-200/60 bg-zinc-50/50 text-zinc-400 hover:border-zinc-300 dark:border-white/[0.07] dark:bg-[#141417] dark:hover:border-white/[0.16]",
              )}
            >
              <AgentCliIcon
                icon={p.icon}
                clientKind={p.clientKind}
                id={p.id}
                command={p.detectedCommand || p.command}
                name={label}
                muted={!isInstalled}
                className="h-3.5 w-3.5 shrink-0"
              />
              <span className={cn(isInstalled ? "font-medium" : "font-normal")}>{label}</span>
              {version ? (
                <span className="inline-flex items-center gap-1 rounded bg-zinc-200/65 px-1.5 py-0.5 font-mono text-[10px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                  <span
                    className={cn(
                      "h-1.5 w-1.5 rounded-full",
                      isCliOnly ? "bg-amber-400" : "bg-emerald-500",
                    )}
                  />
                  <span>v{version}</span>
                </span>
              ) : p.id === "ai4j-acp" || p.builtin ? (
                <span className="font-mono text-[10px] text-emerald-600 dark:text-emerald-400">
                  {t("harness.runtime.builtinBadge")}
                </span>
              ) : isInstalled ? (
                <span
                  className={cn(
                    "h-1.5 w-1.5 rounded-full",
                    isCliOnly ? "bg-amber-400" : "bg-emerald-500",
                  )}
                />
              ) : (
                <span className="text-[10px] text-zinc-400/80 dark:text-zinc-500">
                  {isEn ? "Not found" : "未安装"}
                </span>
              )}
            </button>
          </Tip>
        )
      })}

      <Tip content={isEn ? "Re-scan local ACP agent CLIs & versions" : "重新检测本地 Agent CLI 存在状态与版本"}>
        <button
          type="button"
          disabled={isScanning}
          onClick={onRescan}
          aria-label={isEn ? "Re-scan local ACP agent CLIs" : "重新检测本地 ACP 客户端"}
          className="inline-flex h-6 items-center gap-1 rounded-lg border border-zinc-200/80 bg-white px-2 text-[11px] text-zinc-500 transition-colors hover:border-blue-400 hover:text-blue-600 disabled:opacity-50 dark:border-zinc-700/80 dark:bg-zinc-900 dark:text-zinc-400 dark:hover:text-blue-300 cursor-pointer"
        >
          <RefreshCw className={cn("h-3 w-3", isScanning && "animate-spin text-blue-500")} />
          <span>{isEn ? "Detect" : "检测"}</span>
        </button>
      </Tip>
    </div>
  )
}
