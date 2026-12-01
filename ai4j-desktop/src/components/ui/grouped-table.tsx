import { ChevronDown } from "lucide-react"
import type React from "react"
import { useEffect, useRef, useState } from "react"
import { cn } from "@/lib/utils"

export interface GroupedTableColumn<T> {
  id: string
  header?: string
  align?: "left" | "right"
  /** Optional Tailwind width / flex class for this column cell */
  className?: string
  /** Hide this column automatically when the table container width drops below this pixel threshold */
  hideBelowPx?: number
  render: (item: T) => React.ReactNode
}

export interface GroupedTableGroup<T> {
  id: string
  label: string
  icon?: React.ReactNode
  count?: number
  defaultOpen?: boolean
  tone?: "default" | "blue" | "amber" | "emerald" | "rose" | "violet"
  items: T[]
}

export interface GroupedTableProps<T> {
  groups: GroupedTableGroup<T>[]
  columns: GroupedTableColumn<T>[]
  getRowKey: (item: T) => string
  selectedKey?: string | null
  onSelectRow?: (item: T) => void
  /** Compact density for narrow panels like RightDockPanel */
  compact?: boolean
  /** Show column header hints on the first expanded group header */
  showColumnHeaders?: boolean
  emptyState?: React.ReactNode
  className?: string
}

const GROUP_HEADER_TONE: Record<NonNullable<GroupedTableGroup<unknown>["tone"]>, string> = {
  default: "text-zinc-600 dark:text-zinc-300",
  blue: "text-blue-700 dark:text-blue-300",
  amber: "text-amber-700 dark:text-amber-300",
  emerald: "text-emerald-700 dark:text-emerald-300",
  rose: "text-rose-700 dark:text-rose-300",
  violet: "text-violet-700 dark:text-violet-300",
}

/**
 * Linear-style collapsible status-grouped table that automatically folds
 * secondary columns as its container narrows (no ugly horizontal scrollbars).
 */
export function GroupedTable<T>({
  groups,
  columns,
  getRowKey,
  selectedKey,
  onSelectRow,
  compact = false,
  showColumnHeaders = true,
  emptyState,
  className,
}: GroupedTableProps<T>) {
  const containerRef = useRef<HTMLDivElement | null>(null)
  const [containerWidth, setContainerWidth] = useState<number>(9999)
  const [openMap, setOpenMap] = useState<Record<string, boolean>>({})

  useEffect(() => {
    const el = containerRef.current
    if (!el || typeof ResizeObserver === "undefined") return
    const update = () => {
      const w = el.clientWidth
      if (w > 0) setContainerWidth(w)
    }
    update()
    const ro = new ResizeObserver(update)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  const visibleColumns = columns.filter(
    (col) => !col.hideBelowPx || containerWidth >= col.hideBelowPx,
  )
  const [primaryCol, ...secondaryCols] = visibleColumns

  const nonEmptyGroups = groups.filter((g) => g.items.length > 0)

  if (nonEmptyGroups.length === 0) {
    return (
      <div
        ref={containerRef}
        className={cn(
          "rounded-xl border border-zinc-200/80 bg-white px-4 py-8 text-center text-[12.5px] text-zinc-400 dark:border-zinc-800 dark:bg-[#161619]",
          className,
        )}
      >
        {emptyState ?? "暂无条目"}
      </div>
    )
  }

  return (
    <div
      ref={containerRef}
      className={cn(
        "overflow-hidden rounded-xl border border-zinc-200/80 bg-white dark:border-zinc-800/85 dark:bg-[#161619]",
        className,
      )}
    >
      {nonEmptyGroups.map((group, groupIdx) => {
        const isOpen = openMap[group.id] ?? group.defaultOpen ?? true
        const count = group.count ?? group.items.length
        const tone = group.tone ?? "default"

        return (
          <div
            key={group.id}
            className={cn(
              groupIdx > 0 && "border-t border-zinc-200/75 dark:border-zinc-800/80",
            )}
          >
            {/* Collapsible Group Header */}
            <button
              type="button"
              onClick={() =>
                setOpenMap((prev) => ({
                  ...prev,
                  [group.id]: !(prev[group.id] ?? group.defaultOpen ?? true),
                }))
              }
              className={cn(
                "flex w-full items-center justify-between gap-2 bg-[#F7F8FA]/95 text-left transition-colors hover:bg-zinc-100/90 dark:bg-[#18181C] dark:hover:bg-zinc-800/60 cursor-pointer",
                compact ? "px-2.5 py-1.5" : "px-3.5 py-2",
              )}
            >
              <div className="flex min-w-0 flex-1 items-center gap-2">
                {group.icon && <span className="shrink-0">{group.icon}</span>}
                <span
                  className={cn(
                    "truncate font-medium",
                    compact ? "text-[11.5px]" : "text-[12.5px]",
                    GROUP_HEADER_TONE[tone],
                  )}
                >
                  {group.label}
                </span>
                <span className="inline-flex h-4 min-w-4 shrink-0 items-center justify-center rounded-full bg-zinc-200/75 px-1.5 font-mono text-[10px] font-medium text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                  {count}
                </span>
              </div>

              {/* Optional secondary column headers on the first group */}
              {showColumnHeaders && groupIdx === 0 && secondaryCols.length > 0 && (
                <div className="hidden items-center gap-3 sm:flex">
                  {secondaryCols.map((col) => (
                    <span
                      key={col.id}
                      className={cn(
                        "shrink-0 text-[10.5px] font-medium text-zinc-400 dark:text-zinc-500",
                        col.align === "right" ? "text-right" : "text-left",
                        col.className,
                      )}
                    >
                      {col.header ?? ""}
                    </span>
                  ))}
                </div>
              )}

              <ChevronDown
                className={cn(
                  "h-3.5 w-3.5 shrink-0 text-zinc-400 transition-transform duration-200",
                  !isOpen && "-rotate-90",
                )}
              />
            </button>

            {/* Smooth CSS Grid-Row Animated Body */}
            <div
              className={cn(
                "grid transition-[grid-template-rows] duration-200 ease-out",
                isOpen ? "grid-rows-[1fr]" : "grid-rows-[0fr]",
              )}
            >
              <div className="overflow-hidden">
                <div className="divide-y divide-zinc-100/90 border-t border-zinc-100 dark:divide-zinc-800/70 dark:border-zinc-800/70">
                  {group.items.map((item) => {
                    const key = getRowKey(item)
                    const selected = selectedKey != null && selectedKey === key
                    const clickable = Boolean(onSelectRow)
                    return (
                      <div
                        key={key}
                        role={clickable ? "button" : undefined}
                        tabIndex={clickable ? 0 : undefined}
                        onClick={clickable ? () => onSelectRow?.(item) : undefined}
                        onKeyDown={
                          clickable
                            ? (e) => {
                                if (e.key === "Enter" || e.key === " ") {
                                  e.preventDefault()
                                  onSelectRow?.(item)
                                }
                              }
                            : undefined
                        }
                        className={cn(
                          "flex items-center justify-between gap-2.5 transition-colors",
                          compact ? "px-2.5 py-1.5" : "px-3.5 py-2.5",
                          clickable && "cursor-pointer",
                          selected
                            ? "bg-blue-50/65 dark:bg-blue-500/12"
                            : "hover:bg-zinc-50/90 dark:hover:bg-zinc-800/40",
                        )}
                      >
                        {primaryCol && (
                          <div className={cn("min-w-0 flex-1", primaryCol.className)}>
                            {primaryCol.render(item)}
                          </div>
                        )}
                        {secondaryCols.length > 0 && (
                          <div className="flex shrink-0 items-center gap-3">
                            {secondaryCols.map((col) => (
                              <div
                                key={col.id}
                                className={cn(
                                  "shrink-0",
                                  col.align === "right" ? "text-right" : "text-left",
                                  col.className,
                                )}
                              >
                                {col.render(item)}
                              </div>
                            ))}
                          </div>
                        )}
                      </div>
                    )
                  })}
                </div>
              </div>
            </div>
          </div>
        )
      })}
    </div>
  )
}
