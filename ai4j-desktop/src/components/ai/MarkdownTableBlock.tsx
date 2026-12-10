import { ArrowLeftRight, Check, Copy, Download, FileSpreadsheet, MoreVertical } from "lucide-react"
import type React from "react"
import { useRef, useState } from "react"
import { createPortal } from "react-dom"
import { useTranslation } from "react-i18next"
import { LightboxFrame, triggerBlobDownload, useEscapeKey } from "@/components/ai/markdown/markdownUiPrimitives"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { cn } from "@/lib/utils"

function extractTableMatrix(tableEl: HTMLTableElement | null): string[][] {
  if (!tableEl) return []
  return Array.from(tableEl.querySelectorAll("tr"))
    .map((tr) => Array.from(tr.querySelectorAll("th, td")).map((c) => (c.textContent || "").replace(/\s+/g, " ").trim()))
    .filter((cells) => cells.length > 0)
}

function serializeTableAsMarkdown(matrix: string[][]): string {
  if (matrix.length === 0) return ""
  const cols = Math.max(...matrix.map((r) => r.length))
  const pad = (row: string[]) => {
    const out = row.map((c) => c.replace(/\|/g, "\\|"))
    while (out.length < cols) out.push("")
    return `| ${out.join(" | ")} |`
  }
  return [pad(matrix[0]), `| ${Array.from({ length: cols }, () => "---").join(" | ")} |`, ...matrix.slice(1).map(pad)].join("\n")
}

function serializeTableAsCsv(matrix: string[][]): string {
  return matrix.map((row) => row.map((cell) => {
    const esc = cell.replace(/"/g, '""')
    return /[",\n]/.test(esc) ? `"${esc}"` : esc
  }).join(",")).join("\n")
}

const MODAL_BTN = "inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"

export function MarkdownTableBlock({ children }: { children?: React.ReactNode }) {
  const { t } = useTranslation()
  const tableRef = useRef<HTMLTableElement | null>(null)
  const [copiedMode, setCopiedMode] = useState<"md" | "csv" | null>(null)
  const [maximized, setMaximized] = useState(false)
  useEscapeKey(maximized, () => setMaximized(false))

  const handleCopy = (mode: "md" | "csv") => {
    const matrix = extractTableMatrix(tableRef.current)
    const text = mode === "md" ? serializeTableAsMarkdown(matrix) : serializeTableAsCsv(matrix)
    if (!text) return
    void navigator.clipboard?.writeText(text)
    setCopiedMode(mode)
    window.setTimeout(() => setCopiedMode(null), 1600)
  }

  const handleDownloadCsv = () => {
    const csv = serializeTableAsCsv(extractTableMatrix(tableRef.current))
    if (csv) triggerBlobDownload(`\uFEFF${csv}`, "text/csv;charset=utf-8;", "table-export.csv")
  }

  const menuActions = [
    { key: "md", icon: Copy, label: "Markdown", onSelect: () => handleCopy("md") },
    { key: "csv", icon: FileSpreadsheet, label: "CSV", onSelect: () => handleCopy("csv") },
    { key: "dl", icon: Download, label: t("chatModern.exportCsv"), onSelect: handleDownloadCsv },
  ]

  const modal = maximized ? (
    <LightboxFrame
      onClose={() => setMaximized(false)} ariaLabel={t("chatModern.expandAll")} dataLightbox="table"
      title={t("chatModern.expandAll")} closeTitle={`${t("common.close")} (Esc)`} closeAriaLabel={t("common.close")}
      overlayClassName="z-[var(--ai4j-z-lightbox,130)] bg-black/45" panelClassName="max-h-[85vh]"
      actions={
        <>
          <button type="button" onClick={() => handleCopy("md")} className={MODAL_BTN}><Copy className="h-3 w-3" /><span>Markdown</span></button>
          <button type="button" onClick={handleDownloadCsv} className={MODAL_BTN}><Download className="h-3 w-3" /><span>{t("chatModern.exportCsv")}</span></button>
        </>
      }
    >
      <div className="ai4j-prose min-h-0 flex-1 overflow-auto p-4">
        <div className="overflow-x-auto rounded-xl border border-[var(--ai4j-border-default)]"><table>{children}</table></div>
      </div>
    </LightboxFrame>
  ) : null

  return (
    <>
      <div className="group/mdtable relative my-3 overflow-visible rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs">
        <div className={cn("absolute top-1.5 right-1.5 z-20 transition-opacity duration-150", copiedMode ? "opacity-100" : "opacity-0 group-hover/mdtable:opacity-100 focus-within:opacity-100")}>
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button type="button" aria-label={t("common.more")} className="flex h-7 w-7 items-center justify-center rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] text-[var(--ai4j-text-muted)] shadow-xs backdrop-blur-xs transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
                {copiedMode ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <MoreVertical className="h-3.5 w-3.5" />}
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-44">
              {menuActions.map(({ key, icon: Icon, label, onSelect }) => (
                <DropdownMenuItem key={key} onSelect={onSelect}><Icon className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{label}</span></DropdownMenuItem>
              ))}
              <DropdownMenuSeparator />
              <DropdownMenuItem onSelect={() => setMaximized(true)}><ArrowLeftRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("chatModern.expandAll")}</span></DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        </div>
        <div className="overflow-x-auto rounded-xl"><table ref={tableRef}>{children}</table></div>
      </div>
      {modal && (typeof document !== "undefined" ? createPortal(modal, document.body) : modal)}
    </>
  )
}
