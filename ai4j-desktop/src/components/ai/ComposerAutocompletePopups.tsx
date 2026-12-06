import { Code2, FolderOpen, Loader2, Puzzle, Server, Terminal } from "lucide-react"
import { useEffect, useRef } from "react"
import { useTranslation } from "react-i18next"
import type { SlashCmdItem } from "@/components/ai/ComposerParts"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { HighlightText } from "@/components/ui/marker"
import { cn } from "@/lib/utils"

/** Unified 3-Section `/` Slash Command Floating Popup: Built-in + Skills + MCP */
export function SlashCommandPopup({
  query,
  items,
  activeIndex,
  onHoverIndex,
  onPick,
}: {
  query: string
  items: SlashCmdItem[]
  activeIndex: number
  onHoverIndex: (idx: number) => void
  onPick: (item: SlashCmdItem) => void
}) {
  const { t } = useTranslation()
  const activeItemRef = useRef<HTMLButtonElement | null>(null)

  useEffect(() => {
    activeItemRef.current?.scrollIntoView({ block: "nearest" })
  }, [activeIndex, items.length])

  const searchTerm = query.replace(/^\//, "")

  const sections: Array<{
    key: string
    label: string
    entries: Array<{ item: SlashCmdItem; flatIdx: number }>
  }> = []
  const sectionOf = (src: SlashCmdItem["source"]) =>
    src === "skill" ? "skills" : src === "mcp" ? "mcp" : "builtin"
  const sectionLabel = (key: string) =>
    key === "skills"
      ? t("composer.slashSectionSkills")
      : key === "mcp"
        ? t("composer.slashSectionMcp")
        : t("composer.slashSectionBuiltin")

  for (let i = 0; i < items.length; i++) {
    const item = items[i]
    const secKey = sectionOf(item.source)
    let bucket = sections.find((s) => s.key === secKey)
    if (!bucket) {
      bucket = { key: secKey, label: sectionLabel(secKey), entries: [] }
      sections.push(bucket)
    }
    bucket.entries.push({ item, flatIdx: i })
  }

  return (
    <div className="absolute right-0 bottom-full left-0 z-40 mb-2 overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim">
      <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-3 py-2 text-[11px]">
        <span className="font-medium text-[var(--ai4j-text-muted)]">{t("composer.slashHeader")}</span>
        <span className="text-[10.5px] text-[var(--ai4j-text-dim)]">{t("composer.slashHint")}</span>
      </div>
      <div className="max-h-72 overflow-y-auto p-1.5">
        {items.length === 0 ? (
          <div className="py-6 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("composer.slashEmpty")}</div>
        ) : (
          sections.map((sec, secIdx) => (
            <div key={sec.key} className={cn(secIdx > 0 && "mt-1.5 border-t border-[var(--ai4j-border-subtle)] pt-1.5")}>
              <div className="px-2.5 py-1 text-[10.5px] font-semibold tracking-wide text-[var(--ai4j-text-dim)] uppercase">
                {sec.label}
              </div>
              {sec.entries.map(({ item, flatIdx }) => {
                const isSelected = flatIdx === activeIndex
                return (
                  <button
                    key={`${item.source}:${item.cmd}`}
                    ref={isSelected ? activeItemRef : undefined}
                    type="button"
                    onMouseEnter={() => onHoverIndex(flatIdx)}
                    onClick={() => onPick(item)}
                    className={cn(
                      "flex w-full items-center justify-between gap-3 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors cursor-pointer",
                      isSelected
                        ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                        : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
                    )}
                  >
                    <span className="flex min-w-0 shrink-0 items-center gap-2 font-mono font-medium">
                      {item.source === "skill" ? (
                        <Code2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                      ) : item.source === "mcp" ? (
                        <Server className="h-3.5 w-3.5 shrink-0 text-emerald-500 dark:text-emerald-400" />
                      ) : item.source === "plugin" ? (
                        <Puzzle className="h-3.5 w-3.5 shrink-0 text-violet-500" />
                      ) : (
                        <Terminal className="h-3.5 w-3.5 shrink-0 opacity-65" />
                      )}
                      <HighlightText text={item.cmd.trim()} query={searchTerm} />
                    </span>
                    <span className="min-w-0 flex-1 truncate text-right text-[11.5px] text-[var(--ai4j-text-dim)]">
                      <HighlightText text={item.desc} query={item.source === "skill" || item.source === "mcp" ? "" : searchTerm} />
                    </span>
                  </button>
                )
              })}
            </div>
          ))
        )}
      </div>
    </div>
  )
}

/** Rich `@` Workspace File + MCP Resource Mention Floating Popup */
export function FileMentionPopup({
  token,
  files,
  mcpResources = [],
  loading,
  activeIndex,
  onHoverIndex,
  onPick,
}: {
  token: string
  files: Array<{ path: string; size: number; displayPath?: string; rootName?: string; writable?: boolean }>
  mcpResources?: Array<{ name: string; description: string }>
  loading: boolean
  activeIndex: number
  onHoverIndex: (idx: number) => void
  onPick: (value: string) => void
}) {
  const { t } = useTranslation()
  const activeItemRef = useRef<HTMLButtonElement | null>(null)
  const totalCount = files.length + mcpResources.length

  useEffect(() => {
    activeItemRef.current?.scrollIntoView({ block: "nearest" })
  }, [activeIndex, totalCount])

  return (
    <div className="absolute right-0 bottom-full left-0 z-40 mb-2 overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim">
      <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-3 py-2 text-[11px]">
        <span className="inline-flex items-center gap-1.5 font-medium text-[var(--ai4j-text-muted)]">
          <FolderOpen className="h-3 w-3 text-[var(--ai4j-accent)]" />
          <span>{t("composer.mentionHeader")}</span>
          {token && <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 font-mono text-[10.5px]">@{token}</span>}
        </span>
        <span className="text-[10.5px] text-[var(--ai4j-text-dim)]">{t("composer.mentionHint")}</span>
      </div>
      <div className="max-h-64 overflow-y-auto p-1.5">
        {loading && totalCount === 0 ? (
          <div className="flex items-center justify-center gap-2 py-6 text-[12px] text-[var(--ai4j-text-dim)]">
            <Loader2 className="h-3.5 w-3.5 animate-spin" />
            <span>{t("composer.mentionLoading")}</span>
          </div>
        ) : totalCount === 0 ? (
          <div className="py-6 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("composer.mentionEmpty")}</div>
        ) : (
          <>
            {files.length > 0 && (
              <div>
                {mcpResources.length > 0 && (
                  <div className="px-2.5 py-1 text-[10.5px] font-semibold tracking-wide text-[var(--ai4j-text-dim)] uppercase">
                    {t("composer.mentionSectionFiles")}
                  </div>
                )}
                {files.map((f, idx) => {
                  const shown = (f.displayPath || f.path).replace(/\\/g, "/")
                  const parts = shown.split("/")
                  const basename = parts.pop() || shown
                  const dir = parts.join("/")
                  const isSelected = idx === activeIndex
                  return (
                    <button
                      key={f.path}
                      ref={isSelected ? activeItemRef : undefined}
                      type="button"
                      onMouseEnter={() => onHoverIndex(idx)}
                      onClick={() => onPick(f.path)}
                      className={cn(
                        "flex w-full items-center gap-2 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                        isSelected
                          ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                          : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
                      )}
                    >
                      <WorkspaceFileIcon fileName={basename} className="h-4 w-4 shrink-0" />
                      <span className="shrink-0 text-[12.5px] font-medium"><HighlightText text={basename} query={token} /></span>
                      {dir && <span className="min-w-0 flex-1 truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]"><HighlightText text={dir} query={token} /></span>}
                      {f.rootName && <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10px] font-medium text-[var(--ai4j-text-secondary)]">{f.rootName}</span>}
                    </button>
                  )
                })}
              </div>
            )}
            {mcpResources.length > 0 && (
              <div className={cn(files.length > 0 && "mt-1.5 border-t border-[var(--ai4j-border-subtle)] pt-1.5")}>
                <div className="px-2.5 py-1 text-[10.5px] font-semibold tracking-wide text-[var(--ai4j-text-dim)] uppercase">
                  {t("composer.mentionSectionMcp")}
                </div>
                {mcpResources.map((res, rIdx) => {
                  const flatIdx = files.length + rIdx
                  const isSelected = flatIdx === activeIndex
                  const value = `mcp:${res.name}`
                  return (
                    <button
                      key={value}
                      ref={isSelected ? activeItemRef : undefined}
                      type="button"
                      onMouseEnter={() => onHoverIndex(flatIdx)}
                      onClick={() => onPick(value)}
                      className={cn(
                        "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                        isSelected
                          ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                          : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
                      )}
                    >
                      <span className="inline-flex shrink-0 items-center gap-2 font-mono text-[12.5px] font-medium">
                        <Server className="h-3.5 w-3.5 shrink-0 text-violet-500" />
                        <HighlightText text={value} query={token} />
                      </span>
                      <span className="min-w-0 flex-1 truncate text-right text-[11px] text-[var(--ai4j-text-dim)]">
                        {res.description}
                      </span>
                    </button>
                  )
                })}
              </div>
            )}
          </>
        )}
      </div>
    </div>
  )
}
