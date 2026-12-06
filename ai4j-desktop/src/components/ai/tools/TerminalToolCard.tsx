import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { extractExitCode, foldTerminalLines, stripAnsi } from "@/lib/toolParsers"
import { cn } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

interface TerminalToolCardProps {
  command: string
  cwd?: string
  output?: string
  summary?: string
  status: ChatToolCall["status"]
}

/**
 * Dedicated terminal command card with semantic exit code pill, ANSI escape cleanup,
 * smart tail folding for verbose logs, and one-click copy for both command and output.
 */
export function TerminalToolCard({
  command,
  cwd,
  output,
  summary,
  status,
}: TerminalToolCardProps) {
  const { t } = useTranslation()
  const [copiedCmd, setCopiedCmd] = useState(false)
  const [copiedOut, setCopiedOut] = useState(false)
  const [showFullOutput, setShowFullOutput] = useState(false)

  const cwdBase = cwd ? cwd.split(/[\\/]/).filter(Boolean).pop() || cwd : undefined
  const cmdLines = command.replace(/\r/g, "").split("\n")
  const exitCode = useMemo(() => extractExitCode(output, summary, status), [output, summary, status])
  const cleanFullOutput = useMemo(() => stripAnsi(output || "").trim(), [output])
  const folded = useMemo(() => foldTerminalLines(output || "", 18), [output])
  const displayOutput = showFullOutput ? cleanFullOutput : folded.visibleText.trim()

  const handleCopyCmd = () => {
    void navigator.clipboard?.writeText(command)
    setCopiedCmd(true)
    window.setTimeout(() => setCopiedCmd(false), 1500)
  }

  const handleCopyOut = () => {
    if (!cleanFullOutput) return
    void navigator.clipboard?.writeText(cleanFullOutput)
    setCopiedOut(true)
    window.setTimeout(() => setCopiedOut(false), 1500)
  }

  return (
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs">
      <div className="bg-[var(--ai4j-surface-1)] px-3.5 py-2.5">
        <div className="flex items-start justify-between gap-2">
          <div className="flex min-w-0 flex-1 items-start gap-2 font-mono text-[12px]">
            <span
              className={cn(
                "mt-1.5 h-2 w-2 shrink-0 rounded-full",
                status === "error"
                  ? "bg-rose-500"
                  : status === "running" || status === "awaiting_approval"
                    ? "animate-pulse bg-[var(--ai4j-accent)]"
                    : "bg-emerald-500",
              )}
            />
            {cwdBase && (
              <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] font-sans text-[11px] text-[var(--ai4j-text-muted)]">
                {cwdBase}
              </span>
            )}
            <span className="min-w-0 flex-1 break-all text-[var(--ai4j-text-primary)]">
              {cmdLines[0]}
            </span>
          </div>

          <div className="flex shrink-0 items-center gap-1.5">
            {exitCode !== null && status !== "running" && status !== "awaiting_approval" && (
              <span
                data-testid="terminal-exit-code"
                className={cn(
                  "rounded px-1.5 py-0.5 font-mono text-[10px] font-medium tabular-nums",
                  exitCode === 0
                    ? "bg-emerald-500/12 text-emerald-600 dark:text-emerald-400"
                    : "bg-rose-500/15 text-rose-600 dark:text-rose-400",
                )}
              >
                {exitCode === 0 ? t("tools.exitCodeOk") : t("tools.exitCodeErr", { code: exitCode })}
              </span>
            )}
            <button
              type="button"
              onClick={handleCopyCmd}
              className="rounded px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {copiedCmd ? t("common.copied") : t("tools.copyCommand")}
            </button>
          </div>
        </div>

        {cmdLines.length > 1 && (
          <div className="mt-1.5 max-h-40 space-y-0.5 overflow-auto pl-0.5 font-mono text-[12px] leading-[1.55] text-[var(--ai4j-text-secondary)]">
            {cmdLines.slice(1).map((line, i) => (
              <div key={i} className="flex gap-2 whitespace-pre-wrap break-all">
                <span className="select-none text-[var(--ai4j-text-dim)]">$</span>
                <span>{line}</span>
              </div>
            ))}
          </div>
        )}
      </div>

      {displayOutput && (
        <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-3.5 py-2.5">
          <div className="mb-1.5 flex items-center justify-between gap-2 text-[10.5px] text-[var(--ai4j-text-dim)]">
            {folded.hiddenCount > 0 ? (
              <button
                type="button"
                onClick={() => setShowFullOutput((v) => !v)}
                className="font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
              >
                {showFullOutput
                  ? t("tools.collapseOutput")
                  : t("tools.tailFoldHint", {
                      hidden: folded.hiddenCount,
                      total: folded.totalLines,
                    })}
              </button>
            ) : (
              <span />
            )}
            <button
              type="button"
              onClick={handleCopyOut}
              className="rounded px-1.5 py-0.5 text-[10.5px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {copiedOut ? t("common.copied") : t("tools.copyOutput")}
            </button>
          </div>
          <pre
            className={cn(
              "max-h-72 overflow-auto whitespace-pre-wrap break-words font-mono text-[12px] leading-[1.6]",
              status === "error"
                ? "text-rose-600 dark:text-rose-400"
                : "text-[var(--ai4j-text-secondary)]",
            )}
          >
            {displayOutput}
          </pre>
        </div>
      )}
    </div>
  )
}
