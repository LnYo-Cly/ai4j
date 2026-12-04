import { useMemo } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import type { AcpPresetItem, DetectedCliInstallation } from "@/types"
import { AgentCliIcon } from "./AgentCliIcon"
import { formatShortVersion } from "./harnessShared"

interface AcpPresetPickerProps {
  presets: AcpPresetItem[]
  detectedInstallations?: DetectedCliInstallation[]
  currentCommand: string
  onPick: (preset: { name: string; command: string; args: string }) => void
}

export function AcpPresetPicker({
  presets,
  detectedInstallations = [],
  currentCommand,
  onPick,
}: AcpPresetPickerProps) {
  const { i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")

  const installByKind = useMemo(() => {
    const map = new Map<string, DetectedCliInstallation>()
    for (const inst of detectedInstallations) {
      if (inst.kindId) map.set(inst.kindId.toLowerCase(), inst)
    }
    return map
  }, [detectedInstallations])

  const matchedPreset = useMemo(() => {
    const norm = currentCommand.trim().toLowerCase()
    if (!norm) return null
    return (
      presets.find(
        (p) =>
          p.command.toLowerCase() === norm ||
          (p.cliCommand && p.cliCommand.toLowerCase() === norm) ||
          (p.detectedCommand && p.detectedCommand.toLowerCase() === norm),
      ) ?? null
    )
  }, [presets, currentCommand])

  if (presets.length === 0) return null

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap gap-1.5">
        {presets.map((p) => {
          const label = p.name || p.label || p.id
          const detected = p.clientKind ? installByKind.get(p.clientKind.toLowerCase()) : undefined
          const isInstalled = Boolean(p.installed || detected)
          const isCliOnly = isInstalled && !p.builtin && p.detectionStatus === "cli-only"
          const ver = formatShortVersion(p.version || detected?.version)
          const selected = currentCommand.trim().toLowerCase() === p.command.toLowerCase()
          return (
            <button
              key={p.id}
              type="button"
              onClick={() =>
                onPick({
                  name: label,
                  command: p.command,
                  args: (p.args ?? []).join(" "),
                })
              }
              className={cn(
                "inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-1 text-[11.5px] transition-colors cursor-pointer",
                selected
                  ? "border-blue-400 bg-blue-50/70 text-blue-700 dark:border-blue-500/70 dark:bg-blue-500/15 dark:text-blue-300"
                  : isInstalled
                    ? "border-zinc-200 bg-white text-zinc-700 hover:border-blue-400 hover:text-blue-600 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-200 dark:hover:text-blue-300"
                    : "border-zinc-200/70 bg-zinc-50/60 text-zinc-400 hover:border-zinc-300 dark:border-zinc-800 dark:bg-zinc-950/40 dark:text-zinc-500",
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
              <span>{label}</span>
              {ver ? (
                <span className="inline-flex items-center gap-1 font-mono text-[10px] text-zinc-400">
                  <span className={cn("h-1.5 w-1.5 rounded-full", isCliOnly ? "bg-amber-400" : "bg-emerald-500")} />
                  <span>v{ver}</span>
                </span>
              ) : (
                <span className={cn("h-1.5 w-1.5 rounded-full", isInstalled ? "bg-emerald-500" : "bg-zinc-300 dark:bg-zinc-600")} />
              )}
            </button>
          )
        })}
      </div>

      {matchedPreset && (
        <div className="rounded-xl border border-zinc-200/80 bg-[#FAFAFB] px-3 py-2 text-[11px] text-zinc-500 dark:border-zinc-800 dark:bg-zinc-900/60 dark:text-zinc-400">
          {matchedPreset.installed ? (
            <div className="flex flex-wrap items-center gap-1.5">
              <span
                className={cn(
                  "h-1.5 w-1.5 rounded-full",
                  matchedPreset.detectionStatus === "cli-only" ? "bg-amber-400" : "bg-emerald-500",
                )}
              />
              <span>
                {matchedPreset.detectionStatus === "cli-only"
                  ? isEn
                    ? `Local CLI detected (${matchedPreset.detectedCommand})${matchedPreset.version ? ` v${matchedPreset.version}` : ""}; ACP bridge "${matchedPreset.command}" not yet on PATH.`
                    : `已检测到本地 ${matchedPreset.detectedCommand}${matchedPreset.version ? ` v${matchedPreset.version}` : ""}（尚未在 PATH 检测到 ${matchedPreset.command} ACP 桥接）`
                  : isEn
                    ? `Detected locally${matchedPreset.version ? ` v${matchedPreset.version}` : ""}`
                    : `本地已就绪${matchedPreset.version ? ` v${matchedPreset.version}` : ""}`}
              </span>
              {matchedPreset.executablePath && (
                <span className="truncate font-mono text-[10.5px] text-zinc-400">
                  · {matchedPreset.executablePath}
                </span>
              )}
            </div>
          ) : (
            <div>
              {isEn
                ? `Command "${matchedPreset.command}" was not found on local PATH.`
                : `未在本地 PATH 检测到 ${matchedPreset.command}，保存后可点击“检测连通性”复查。`}
            </div>
          )}
        </div>
      )}
    </div>
  )
}
