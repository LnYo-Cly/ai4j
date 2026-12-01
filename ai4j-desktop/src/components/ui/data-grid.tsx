import type React from "react"
import { useState } from "react"
import { cn } from "@/lib/utils"

export type TagTone = "blue" | "emerald" | "amber" | "violet" | "rose" | "neutral"

const TAG_TONE_CLASSES: Record<TagTone, string> = {
  blue: "bg-blue-50 text-blue-700 border-blue-200/70 dark:bg-blue-500/16 dark:text-blue-300 dark:border-blue-900/60",
  emerald:
    "bg-emerald-50 text-emerald-700 border-emerald-200/70 dark:bg-emerald-500/16 dark:text-emerald-300 dark:border-emerald-900/60",
  amber:
    "bg-amber-50 text-amber-700 border-amber-200/70 dark:bg-amber-500/16 dark:text-amber-300 dark:border-amber-900/60",
  violet:
    "bg-violet-50 text-violet-700 border-violet-200/70 dark:bg-violet-500/16 dark:text-violet-300 dark:border-violet-900/60",
  rose: "bg-rose-50 text-rose-700 border-rose-200/70 dark:bg-rose-500/16 dark:text-rose-300 dark:border-rose-900/60",
  neutral:
    "bg-zinc-100 text-zinc-600 border-zinc-200/70 dark:bg-zinc-800 dark:text-zinc-300 dark:border-zinc-700/70",
}

export interface DataGridTagItem {
  label: string
  tone?: TagTone
}

/**
 * Compact multi-tag cell renderer with automatic `+N` overflow badge (Attio / CRM-table style).
 */
export function DataGridTags({
  items,
  maxVisible = 2,
}: {
  items: DataGridTagItem[]
  maxVisible?: number
}) {
  if (items.length === 0) {
    return <span className="text-[11.5px] text-zinc-400">—</span>
  }
  const visible = items.slice(0, maxVisible)
  const overflow = items.length - visible.length
  return (
    <div className="flex flex-nowrap items-center gap-1">
      {visible.map((t, i) => (
        <span
          key={`${t.label}-${i}`}
          className={cn(
            "inline-flex shrink-0 items-center rounded-full border px-2 py-0.5 text-[10.5px] font-medium whitespace-nowrap",
            TAG_TONE_CLASSES[t.tone ?? "neutral"],
          )}
        >
          {t.label}
        </span>
      ))}
      {overflow > 0 && (
        <span
          title={items
            .slice(maxVisible)
            .map((t) => t.label)
            .join(", ")}
          className="inline-flex shrink-0 items-center rounded-full bg-zinc-100 px-1.5 py-0.5 font-mono text-[10px] font-medium text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400"
        >
          +{overflow}
        </span>
      )}
    </div>
  )
}

export interface DataGridColumn<T> {
  id: string
  header: string
  headerIcon?: React.ReactNode
  align?: "left" | "right"
  /** Pin the leftmost column with a subtle scroll shadow when horizontally scrolled */
  pinned?: boolean
  minWidth?: string
  width?: string
  render: (row: T) => React.ReactNode
  footer?: React.ReactNode
}

export interface DataGridProps<T> {
  rows: T[]
  columns: DataGridColumn<T>[]
  getRowKey: (row: T) => string
  isRowActive?: (row: T) => boolean
  onRowClick?: (row: T) => void
  toolbar?: React.ReactNode
  emptyMessage?: string
  maxHeightClass?: string
  className?: string
}

/**
 * Attio / Airtable-inspired multi-column Data Grid with pinned primary column,
 * dynamic horizontal scroll shadow, hairline gridlines, and sticky footer aggregations.
 */
export function DataGrid<T>({
  rows,
  columns,
  getRowKey,
  isRowActive,
  onRowClick,
  toolbar,
  emptyMessage = "暂无匹配数据",
  maxHeightClass,
  className,
}: DataGridProps<T>) {
  const [scrolledX, setScrolledX] = useState(false)
  const hasFooter = columns.some((c) => c.footer !== undefined)

  return (
    <div
      className={cn(
        "overflow-hidden rounded-2xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/85 dark:bg-[#161619]",
        className,
      )}
    >
      {toolbar && (
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-zinc-200/80 bg-[#FAFAFB] px-4 py-2.5 dark:border-zinc-800/80 dark:bg-[#111113]">
          {toolbar}
        </div>
      )}

      <div
        onScroll={(e) => {
          const next = e.currentTarget.scrollLeft > 2
          if (next !== scrolledX) setScrolledX(next)
        }}
        className={cn("overflow-x-auto", maxHeightClass && `overflow-y-auto ${maxHeightClass}`)}
      >
        <table className="w-full border-collapse text-left text-[12.5px]">
          <thead>
            <tr className="border-b border-zinc-200/80 bg-[#F7F8FA] text-[11.5px] font-medium text-zinc-500 dark:border-zinc-800/80 dark:bg-[#18181C] dark:text-zinc-400">
              {columns.map((col, idx) => (
                <th
                  key={col.id}
                  style={{ minWidth: col.minWidth, width: col.width }}
                  className={cn(
                    "whitespace-nowrap px-3.5 py-2.5 font-medium",
                    idx < columns.length - 1 && "border-r border-zinc-200/60 dark:border-zinc-800/70",
                    col.align === "right" && "text-right",
                    col.pinned &&
                      cn(
                        "sticky left-0 z-20 bg-[#F7F8FA] dark:bg-[#18181C]",
                        scrolledX &&
                          "shadow-[6px_0_12px_-6px_rgba(15,23,42,0.16)] dark:shadow-[6px_0_14px_-6px_rgba(0,0,0,0.55)]",
                      ),
                  )}
                >
                  <span
                    className={cn(
                      "inline-flex items-center gap-1.5",
                      col.align === "right" && "justify-end",
                    )}
                  >
                    {col.headerIcon && <span className="text-zinc-400 dark:text-zinc-500">{col.headerIcon}</span>}
                    <span>{col.header}</span>
                  </span>
                </th>
              ))}
            </tr>
          </thead>

          <tbody className="divide-y divide-zinc-100/95 dark:divide-zinc-800/75">
            {rows.length === 0 ? (
              <tr>
                <td
                  colSpan={columns.length}
                  className="px-4 py-10 text-center text-[12.5px] text-zinc-400"
                >
                  {emptyMessage}
                </td>
              </tr>
            ) : (
              rows.map((row) => {
                const active = Boolean(isRowActive?.(row))
                const clickable = Boolean(onRowClick)
                const rowBg = active
                  ? "bg-blue-50/45 dark:bg-blue-500/12"
                  : "bg-white hover:bg-zinc-50/85 dark:bg-[#161619] dark:hover:bg-zinc-800/35"
                const pinnedBg = active
                  ? "bg-[#F4F8FF] dark:bg-[#1B1B1F]"
                  : "bg-white group-hover:bg-[#FAFAFB] dark:bg-[#161619] dark:group-hover:bg-[#161C2A]"

                return (
                  <tr
                    key={getRowKey(row)}
                    onClick={clickable ? () => onRowClick?.(row) : undefined}
                    className={cn("group transition-colors", rowBg, clickable && "cursor-pointer")}
                  >
                    {columns.map((col, idx) => (
                      <td
                        key={col.id}
                        style={{ minWidth: col.minWidth, width: col.width }}
                        className={cn(
                          "px-3.5 py-2.5 align-middle",
                          idx < columns.length - 1 &&
                            "border-r border-zinc-100/90 dark:border-zinc-800/60",
                          col.align === "right" && "text-right",
                          col.pinned &&
                            cn(
                              "sticky left-0 z-10 transition-colors",
                              pinnedBg,
                              scrolledX &&
                                "shadow-[6px_0_12px_-6px_rgba(15,23,42,0.14)] dark:shadow-[6px_0_14px_-6px_rgba(0,0,0,0.5)]",
                            ),
                        )}
                      >
                        {col.render(row)}
                      </td>
                    ))}
                  </tr>
                )
              })
            )}
          </tbody>

          {hasFooter && rows.length > 0 && (
            <tfoot>
              <tr className="border-t border-zinc-200/85 bg-[#FAFAFB] text-[11.5px] text-zinc-500 dark:border-zinc-800/85 dark:bg-[#111113] dark:text-zinc-400">
                {columns.map((col, idx) => (
                  <td
                    key={col.id}
                    className={cn(
                      "whitespace-nowrap px-3.5 py-2 font-mono text-[11.5px]",
                      idx < columns.length - 1 &&
                        "border-r border-zinc-200/60 dark:border-zinc-800/60",
                      col.align === "right" && "text-right",
                      col.pinned &&
                        cn(
                          "sticky left-0 z-10 bg-[#FAFAFB] dark:bg-[#111113]",
                          scrolledX &&
                            "shadow-[6px_0_12px_-6px_rgba(15,23,42,0.14)] dark:shadow-[6px_0_14px_-6px_rgba(0,0,0,0.5)]",
                        ),
                    )}
                  >
                    {col.footer ?? null}
                  </td>
                ))}
              </tr>
            </tfoot>
          )}
        </table>
      </div>
    </div>
  )
}
