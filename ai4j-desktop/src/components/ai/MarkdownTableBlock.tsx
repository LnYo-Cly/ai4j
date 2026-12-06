import { ArrowLeftRight, Check, Copy, Download, FileSpreadsheet, MoreVertical, X } from "lucide-react"
import type React from "react"
import { useEffect, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { useTranslation } from "react-i18next"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { cn } from "@/lib/utils"

function extractTableMatrix(tableEl: HTMLTableElement | null): string[][] {
  if (!tableEl) return []
  const rows: string[][] = []
  tableEl.querySelectorAll("tr").forEach((tr) => {
    const cells: string[] = []
    tr.querySelectorAll("th, td").forEach((cell) => {
      cells.push((cell.textContent || "").replace(/\s+/g, " ").trim())
    })
    if (cells.length > 0) rows.push(cells)
  })
  return rows
}

function serializeTableAsMarkdown(matrix: string[][]): string {
  if (matrix.length === 0) return ""
  const colCount = Math.max(...matrix.map((r) => r.length))
  const pad = (row: string[]) => {
    const out = row.map((c) => c.replace(/\|/g, "\\|"))
    while (out.length < colCount) out.push("")
    return `| ${out.join(" | ")} |`
  }
  const sep = `| ${Array.from({ length: colCount }, () => "---").join(" | ")} |`
  return [pad(matrix[0]), sep, ...matrix.slice(1).map(pad)].join("\n")
}

function serializeTableAsCsv(matrix: string[][]): string {
  return matrix
    .map((row) =>
      row
        .map((cell) => {
          const escaped = cell.replace(/"/g, '""')
          return /[",\n]/.test(escaped) ? `"${escaped}"` : escaped
        })
        .join(","),
    )
    .join("\n")
}

export function MarkdownTableBlock({ children }: { children?: React.ReactNode }) {
  const { t } = useTranslation()
  const tableRef = useRef<HTMLTableElement | null>(null)
  const [copiedMode, setCopiedMode] = useState<"md" | "csv" | null>(null)
  const [maximized, setMaximized] = useState(false)

  useEffect(() => {
    if (!maximized) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setMaximized(false)
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [maximized])

  const handleCopy = (mode: "md" | "csv") => {
    const matrix = extractTableMatrix(tableRef.current)
    const text = mode === "md" ? serializeTableAsMarkdown(matrix) : serializeTableAsCsv(matrix)
    if (text) {
      void navigator.clipboard?.writeText(text)
      setCopiedMode(mode)
      window.setTimeout(() => setCopiedMode(null), 1600)
    }
  }

  const handleDownloadCsv = () => {
    const matrix = extractTableMatrix(tableRef.current)
    const csv = serializeTableAsCsv(matrix)
    if (!csv) return
    const blob = new Blob([`\uFEFF${csv}`], { type: "text/csv;charset=utf-8;" })
    const url = URL.createObjectURL(blob)
    const a = document.createElement("a")
    a.href = url
    a.download = "table-export.csv"
    a.click()
    URL.revokeObjectURL(url)
  }

  return (
    <>
      <div className="group/mdtable relative my-3 overflow-visible rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs">
        {/* Hover-revealed Radix Portal Table Menu (never clips near container edges) */}
        <div
          className={cn(
            "absolute top-1.5 right-1.5 z-20 transition-opacity duration-150",
            copiedMode ? "opacity-100" : "opacity-0 group-hover/mdtable:opacity-100 focus-within:opacity-100",
          )}
        >
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button
                type="button"
                aria-label={t("common.more")}
                className="flex h-7 w-7 items-center justify-center rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] text-[var(--ai4j-text-muted)] shadow-xs backdrop-blur-xs transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                {copiedMode ? (
                  <Check className="h-3.5 w-3.5 text-emerald-500" />
                ) : (
                  <MoreVertical className="h-3.5 w-3.5" />
                )}
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-44">
              <DropdownMenuItem onSelect={() => handleCopy("md")}>
                <Copy className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>Markdown</span>
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => handleCopy("csv")}>
                <FileSpreadsheet className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>CSV</span>
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={handleDownloadCsv}>
                <Download className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>{t("chatModern.exportCsv")}</span>
              </DropdownMenuItem>
              <DropdownMenuSeparator />
              <DropdownMenuItem onSelect={() => setMaximized(true)}>
                <ArrowLeftRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>{t("chatModern.expandAll")}</span>
              </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        </div>

        <div className="overflow-x-auto rounded-xl">
          <table ref={tableRef}>{children}</table>
        </div>
      </div>

      {/* Maximized Full-Width Table Lightbox (portaled above Popover & SelectionQuoteToolbar) */}
      {maximized &&
        (() => {
          const modal = (
            <div
              role="dialog"
              aria-modal="true"
              aria-label={t("chatModern.expandAll")}
              data-lightbox="table"
              onClick={() => setMaximized(false)}
              className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/45 p-6 backdrop-blur-[2px]"
            >
              <div
                onClick={(e) => e.stopPropagation()}
                className="flex max-h-[85vh] w-full max-w-[92vw] flex-col overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xl"
              >
                <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2.5">
                  <span className="text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
                    {t("chatModern.expandAll")}
                  </span>
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => handleCopy("md")}
                      className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <Copy className="h-3 w-3" />
                      <span>Markdown</span>
                    </button>
                    <button
                      type="button"
                      onClick={handleDownloadCsv}
                      className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <Download className="h-3 w-3" />
                      <span>{t("chatModern.exportCsv")}</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => setMaximized(false)}
                      title={`${t("common.close")} (Esc)`}
                      aria-label={t("common.close")}
                      className="ml-1 rounded-lg p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <X className="h-4 w-4" />
                    </button>
                  </div>
                </div>
                <div className="ai4j-prose min-h-0 flex-1 overflow-auto p-4">
                  <div className="overflow-x-auto rounded-xl border border-[var(--ai4j-border-default)]">
                    <table>{children}</table>
                  </div>
                </div>
              </div>
            </div>
          )
          return typeof document !== "undefined" ? createPortal(modal, document.body) : modal
        })()}
    </>
  )
}
