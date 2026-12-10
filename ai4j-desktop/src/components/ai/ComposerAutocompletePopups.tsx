import { Code2, FolderOpen, Loader2, Puzzle, Server, Terminal } from "lucide-react"
import { type ReactNode, useEffect, useRef } from "react"
import { useTranslation } from "react-i18next"
import type { SlashCmdItem } from "@/components/ai/ComposerParts"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { HighlightText } from "@/components/ui/marker"
import { cn } from "@/lib/utils"

const SLASH_ICONS: Record<SlashCmdItem["source"], { Icon: typeof Terminal; cls: string }> = {
  skill: { Icon: Code2, cls: "text-[var(--ai4j-accent)]" },
  mcp: { Icon: Server, cls: "text-emerald-500 dark:text-emerald-400" },
  plugin: { Icon: Puzzle, cls: "text-violet-500" },
  builtin: { Icon: Terminal, cls: "opacity-65" },
}
const SECTION_KEYS: Record<string, string> = { skills: "composer.slashSectionSkills", mcp: "composer.slashSectionMcp", builtin: "composer.slashSectionBuiltin" }
const HEADING_CLS = "px-2.5 py-1 text-[10.5px] font-semibold tracking-wide text-[var(--ai4j-text-dim)] uppercase"
const rowCls = (active: boolean, extra: string) =>
  cn("flex w-full items-center rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer", active ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]", extra)

function useActiveItemRef(activeIndex: number, count: number) {
  const ref = useRef<HTMLButtonElement | null>(null)
  useEffect(() => { ref.current?.scrollIntoView({ block: "nearest" }) }, [activeIndex, count])
  return ref
}
function PopupShell({ left, right, maxH, children }: { left: ReactNode; right: ReactNode; maxH: string; children: ReactNode }) {
  return (
    <div className="absolute right-0 bottom-full left-0 z-40 mb-2 overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md ai4j-popover-anim">
      <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-3 py-2 text-[11px]">{left}<span className="text-[10.5px] text-[var(--ai4j-text-dim)]">{right}</span></div>
      <div className={cn("overflow-y-auto p-1.5", maxH)}>{children}</div>
    </div>
  )
}

export function SlashCommandPopup({ query, items, activeIndex, onHoverIndex, onPick }: { query: string; items: SlashCmdItem[]; activeIndex: number; onHoverIndex: (idx: number) => void; onPick: (item: SlashCmdItem) => void }) {
  const { t } = useTranslation()
  const activeRef = useActiveItemRef(activeIndex, items.length)
  const searchTerm = query.replace(/^\//, "")
  const buckets = new Map<string, Array<{ item: SlashCmdItem; flatIdx: number }>>()
  items.forEach((item, flatIdx) => {
    const key = item.source === "skill" ? "skills" : item.source === "mcp" ? "mcp" : "builtin"
    const list = buckets.get(key) ?? []
    list.push({ item, flatIdx })
    buckets.set(key, list)
  })
  return (
    <PopupShell maxH="max-h-72" left={<span className="font-medium text-[var(--ai4j-text-muted)]">{t("composer.slashHeader")}</span>} right={t("composer.slashHint")}>
      {items.length === 0 ? (
        <div className="py-6 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("composer.slashEmpty")}</div>
      ) : (
        Array.from(buckets.entries()).map(([key, entries], secIdx) => (
          <div key={key} className={cn(secIdx > 0 && "mt-1.5 border-t border-[var(--ai4j-border-subtle)] pt-1.5")}>
            <div className={HEADING_CLS}>{t(SECTION_KEYS[key])}</div>
            {entries.map(({ item, flatIdx }) => {
              const { Icon, cls } = SLASH_ICONS[item.source]
              const active = flatIdx === activeIndex
              return (
                <button key={`${item.source}:${item.cmd}`} ref={active ? activeRef : undefined} type="button" onMouseEnter={() => onHoverIndex(flatIdx)} onClick={() => onPick(item)} className={rowCls(active, "justify-between gap-3 text-[12.5px]")}>
                  <span className="flex min-w-0 shrink-0 items-center gap-2 font-mono font-medium"><Icon className={cn("h-3.5 w-3.5 shrink-0", cls)} /><HighlightText text={item.cmd.trim()} query={searchTerm} /></span>
                  <span className="min-w-0 flex-1 truncate text-right text-[11.5px] text-[var(--ai4j-text-dim)]"><HighlightText text={item.desc} query={item.source === "skill" || item.source === "mcp" ? "" : searchTerm} /></span>
                </button>
              )
            })}
          </div>
        ))
      )}
    </PopupShell>
  )
}

export function FileMentionPopup({ token, files, mcpResources = [], loading, activeIndex, onHoverIndex, onPick }: { token: string; files: Array<{ path: string; size: number; displayPath?: string; rootName?: string; writable?: boolean }>; mcpResources?: Array<{ name: string; description: string }>; loading: boolean; activeIndex: number; onHoverIndex: (idx: number) => void; onPick: (value: string) => void }) {
  const { t } = useTranslation()
  const totalCount = files.length + mcpResources.length
  const activeRef = useActiveItemRef(activeIndex, totalCount)
  return (
    <PopupShell maxH="max-h-64" left={<span className="inline-flex items-center gap-1.5 font-medium text-[var(--ai4j-text-muted)]"><FolderOpen className="h-3 w-3 text-[var(--ai4j-accent)]" /><span>{t("composer.mentionHeader")}</span>{token && <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 font-mono text-[10.5px]">@{token}</span>}</span>} right={t("composer.mentionHint")}>
      {loading && totalCount === 0 ? (
        <div className="flex items-center justify-center gap-2 py-6 text-[12px] text-[var(--ai4j-text-dim)]"><Loader2 className="h-3.5 w-3.5 animate-spin" /><span>{t("composer.mentionLoading")}</span></div>
      ) : totalCount === 0 ? (
        <div className="py-6 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("composer.mentionEmpty")}</div>
      ) : (
        <>
          {files.length > 0 && (
            <div>
              {mcpResources.length > 0 && <div className={HEADING_CLS}>{t("composer.mentionSectionFiles")}</div>}
              {files.map((f, idx) => {
                const parts = (f.displayPath || f.path).replace(/\\/g, "/").split("/")
                const basename = parts.pop() || f.path
                const dir = parts.join("/")
                return (
                  <button key={f.path} ref={idx === activeIndex ? activeRef : undefined} type="button" onMouseEnter={() => onHoverIndex(idx)} onClick={() => onPick(f.path)} className={rowCls(idx === activeIndex, "gap-2")}>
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
              <div className={HEADING_CLS}>{t("composer.mentionSectionMcp")}</div>
              {mcpResources.map((res, rIdx) => {
                const flatIdx = files.length + rIdx
                const value = `mcp:${res.name}`
                return (
                  <button key={value} ref={flatIdx === activeIndex ? activeRef : undefined} type="button" onMouseEnter={() => onHoverIndex(flatIdx)} onClick={() => onPick(value)} className={rowCls(flatIdx === activeIndex, "justify-between gap-2")}>
                    <span className="inline-flex shrink-0 items-center gap-2 font-mono text-[12.5px] font-medium"><Server className="h-3.5 w-3.5 shrink-0 text-violet-500" /><HighlightText text={value} query={token} /></span>
                    <span className="min-w-0 flex-1 truncate text-right text-[11px] text-[var(--ai4j-text-dim)]">{res.description}</span>
                  </button>
                )
              })}
            </div>
          )}
        </>
      )}
    </PopupShell>
  )
}
