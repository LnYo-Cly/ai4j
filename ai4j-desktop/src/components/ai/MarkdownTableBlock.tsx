import { ArrowLeftRight, Check, Copy, FileSpreadsheet, MoreVertical, X } from "lucide-react"
import React, { useEffect, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { cn } from "@/lib/utils"

export function extractTableMatrix(tableEl: HTMLTableElement | null): string[][] {
  if (!tableEl) return []
  const rows: string[][] = []
  tableEl.querySelectorAll("tr").forEach((tr) => {
    const cells: string[] = []
    tr.querySelectorAll("th, td").forEach((cell) => {
      cells.push((cell.textContent ?? "").replace(/\s+/g, " ").trim())
    })
    if (cells.length > 0) rows.push(cells)
  })
  return rows
}

export function serializeTableAsMarkdown(rows: string[][]): string {
  if (rows.length === 0) return ""
  const colCount = Math.max(...rows.map((r) => r.length))
  const padRow = (r: string[]) =>
    Array.from({ length: colCount }, (_, i) => (r[i] ?? "").replace(/\|/g, "\\|"))
  const header = padRow(rows[0])
  const sep = Array.from({ length: colCount }, () => "---")
  const body = rows.slice(1).map(padRow)
  return [
    `| ${header.join(" | ")} |`,
    `| ${sep.join(" | ")} |`,
    ...body.map((r) => `| ${r.join(" | ")} |`),
  ].join("\n")
}

export function serializeTableAsCsv(rows: string[][]): string {
  return rows
    .map((r) =>
      r
        .map((cell) => {
          const escaped = cell.replace(/"/g, '""')
          return /[",\n]/.test(escaped) ? `"${escaped}"` : escaped
        })
        .join(","),
    )
    .join("\n")
}

export function MarkdownTableBlock({ children }: { children?: React.ReactNode }) {
  const tableRef = useRef<HTMLTableElement | null>(null)
  const menuRef = useRef<HTMLDivElement | null>(null)
  const [menuOpen, setMenuOpen] = useState(false)
  const [copiedMode, setCopiedMode] = useState<"md" | "csv" | null>(null)
  const [maximized, setMaximized] = useState(false)

  useEffect(() => {
    if (!menuOpen) return
    const onMouseDown = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        setMenuOpen(false)
      }
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setMenuOpen(false)
    }
    window.addEventListener("mousedown", onMouseDown)
    window.addEventListener("keydown", onKeyDown)
    return () => {
      window.removeEventListener("mousedown", onMouseDown)
      window.removeEventListener("keydown", onKeyDown)
    }
  }, [menuOpen])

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
    setMenuOpen(false)
  }

  return (
    <>
      <div className="group/mdtable relative my-3 overflow-visible rounded-xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/90 dark:bg-[#161619]">
        {/* Hover-revealed top-right Table Options trigger */}
        <div
          ref={menuRef}
          className={cn(
            "absolute top-1.5 right-1.5 z-20 transition-opacity duration-150",
            menuOpen || copiedMode ? "opacity-100" : "opacity-0 group-hover/mdtable:opacity-100 focus-within:opacity-100",
          )}
        >
          <button
            type="button"
            onClick={() => setMenuOpen((v) => !v)}
            title="表格选项 (Table options)"
            aria-label="表格选项"
            className="flex h-7 w-7 items-center justify-center rounded-full border border-zinc-200/90 bg-white/95 text-zinc-500 shadow-xs backdrop-blur-xs transition-colors hover:border-zinc-300 dark:hover:border-white/[0.16] hover:bg-zinc-50 hover:text-zinc-900 dark:border-zinc-700/80 dark:bg-zinc-900/95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            {copiedMode ? (
              <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />
            ) : (
              <MoreVertical className="h-3.5 w-3.5" />
            )}
          </button>

          {menuOpen && (
            <div className="absolute top-8 right-0 z-30 w-44 rounded-xl border border-zinc-200/90 bg-white p-1 text-[12.5px] shadow-xl shadow-zinc-900/10 dark:border-zinc-700/90 dark:bg-[#18181C] dark:shadow-black/50">
              <button
                type="button"
                onClick={() => handleCopy("md")}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <Copy className="h-3.5 w-3.5 text-zinc-400" />
                <span>复制为 Markdown</span>
              </button>
              <button
                type="button"
                onClick={() => handleCopy("csv")}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <FileSpreadsheet className="h-3.5 w-3.5 text-zinc-400" />
                <span>复制为 CSV</span>
              </button>
              <div className="my-1 h-px bg-zinc-100 dark:bg-zinc-800" />
              <button
                type="button"
                onClick={() => {
                  setMenuOpen(false)
                  setMaximized(true)
                }}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <ArrowLeftRight className="h-3.5 w-3.5 text-zinc-400" />
                <span>展开全宽视图</span>
              </button>
            </div>
          )}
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
              aria-label="表格全宽视图"
              data-lightbox="table"
              onClick={() => setMaximized(false)}
              className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/45 p-6 backdrop-blur-[2px]"
            >
              <div
                onClick={(e) => e.stopPropagation()}
                className="flex max-h-[85vh] w-full max-w-[92vw] flex-col overflow-hidden rounded-2xl border border-zinc-200/90 bg-white shadow-2xl dark:border-zinc-800 dark:bg-[#161619]"
              >
                <div className="flex shrink-0 items-center justify-between border-b border-zinc-200/80 bg-[#FAFAFB] px-4 py-2.5 dark:border-zinc-800 dark:bg-[#111113]">
                  <span className="text-[12.5px] font-medium text-zinc-700 dark:text-zinc-200">
                    表格全宽视图
                  </span>
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => handleCopy("md")}
                      className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/85 bg-white px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                    >
                      <Copy className="h-3 w-3" />
                      <span>复制 Markdown</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => handleCopy("csv")}
                      className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/85 bg-white px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                    >
                      <FileSpreadsheet className="h-3 w-3" />
                      <span>复制 CSV</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => setMaximized(false)}
                      title="关闭 (Esc)"
                      aria-label="关闭"
                      className="ml-1 rounded-lg p-1 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                    >
                      <X className="h-4 w-4" />
                    </button>
                  </div>
                </div>
                <div className="ai4j-prose min-h-0 flex-1 overflow-auto p-4">
                  <div className="overflow-x-auto rounded-xl border border-zinc-200/85 dark:border-zinc-800">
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
