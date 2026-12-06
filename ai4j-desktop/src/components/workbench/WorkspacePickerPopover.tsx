import {
  Check,
  ChevronDown,
  Cloud,
  Folder,
  FolderPlus,
  FolderX,
  GitBranch,
  Loader2,
  Search,
  Server,
  Upload,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { isNoProjectWorkspace, resolveDisplayWorkspaceName } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type { SessionSnapshot } from "@/types"

interface WorkspacePickerPopoverProps {
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  switchingWorkspacePath?: string | null
  bordered?: boolean
  side?: "top" | "bottom"
  align?: "start" | "end"
  compact?: boolean
  onSwitchWorkspace: (workspacePath: string) => void
  onSelectNoProject: () => void
  onOpenCreateWorkspace: () => void
}

function WorkspaceSourceGlyph({ sourceType, className }: { sourceType?: string; className?: string }) {
  const cls = cn("h-3.5 w-3.5 shrink-0", className)
  switch (sourceType) {
    case "ssh":
      return <Server className={cls} />
    case "github":
      return <GitBranch className={cls} />
    case "cloud":
      return <Cloud className={cls} />
    case "upload":
      return <Upload className={cls} />
    default:
      return <Folder className={cls} />
  }
}

export function WorkspacePickerPopover({
  workspaceName,
  activeWorkspacePath,
  workspaces,
  switchingWorkspacePath,
  bordered = false,
  side = "bottom",
  align = "start",
  compact = false,
  onSwitchWorkspace,
  onSelectNoProject,
  onOpenCreateWorkspace,
}: WorkspacePickerPopoverProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState("")
  const inputRef = useRef<HTMLInputElement | null>(null)

  const isNoProject = isNoProjectWorkspace(activeWorkspacePath)
  const activeKey = (activeWorkspacePath || "").replace(/\\/g, "/").toLowerCase()
  const isSwitching = Boolean(switchingWorkspacePath)

  useEffect(() => {
    if (!open) {
      setQuery("")
      return
    }
    const id = window.setTimeout(() => inputRef.current?.focus(), 30)
    return () => window.clearTimeout(id)
  }, [open])

  const filteredWorkspaces = useMemo(() => {
    const cleanList = workspaces.filter((ws) => ws.workspace && !isNoProjectWorkspace(ws.workspace))
    const q = query.trim().toLowerCase()
    if (!q) return cleanList
    return cleanList.filter((ws) => {
      const name = (ws.workspaceName || "").toLowerCase()
      const p = (ws.workspace || "").toLowerCase()
      return name.includes(q) || p.includes(q)
    })
  }, [workspaces, query])

  const defaultWsLabel = t("appWave3.defaultWorkspace")
  const displayLabel = isNoProject
    ? t("workspacePicker.noProject")
    : resolveDisplayWorkspaceName(workspaceName, defaultWsLabel)

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button
          type="button"
          data-testid="workspace-picker-trigger"
          title={
            isNoProject
              ? t("workspacePicker.noProjectDesc")
              : activeWorkspacePath || t("workspacePicker.triggerTip")
          }
          className={cn(
            "inline-flex min-w-0 items-center gap-1.5 rounded-lg text-[12px] transition-colors active:scale-[0.98] cursor-pointer",
            compact ? "h-6 px-2" : "h-7 px-2.5",
            bordered
              ? "border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)]"
              : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            open && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]",
          )}
        >
          {isSwitching ? (
            <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
          ) : isNoProject ? (
            <FolderX className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
          ) : (
            <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
          )}
          <span className="max-w-[160px] truncate font-medium">{displayLabel}</span>
          <ChevronDown
            className={cn(
              "h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)] transition-transform",
              open && "rotate-180",
            )}
          />
        </button>
      </PopoverTrigger>

      <PopoverContent
        side={side}
        align={align}
        sideOffset={6}
        className="w-[268px] overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
      >
        {/* Search Input */}
        <div className="flex items-center gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
          <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
          <input
            ref={inputRef}
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={t("workspacePicker.searchPlaceholder")}
            className="min-w-0 flex-1 bg-transparent text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
          />
        </div>

        {/* Workspaces List */}
        <div className="max-h-[248px] overflow-y-auto p-1">
          {filteredWorkspaces.length === 0 ? (
            <div className="px-3 py-4 text-center text-[12px] text-[var(--ai4j-text-dim)]">
              {t("workspacePicker.emptySearch")}
            </div>
          ) : (
            filteredWorkspaces.map((ws) => {
              const wsPath = ws.workspace || ""
              const wsKey = wsPath.replace(/\\/g, "/").toLowerCase()
              const selected = !isNoProject && wsKey === activeKey
              const label = ws.workspaceName
                ? resolveDisplayWorkspaceName(ws.workspaceName, defaultWsLabel)
                : wsPath.split(/[\\/]/).filter(Boolean).pop() || wsPath
              return (
                <button
                  key={wsPath}
                  type="button"
                  title={wsPath}
                  onClick={() => {
                    setOpen(false)
                    if (!selected) onSwitchWorkspace(wsPath)
                  }}
                  className={cn(
                    "flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] transition-colors cursor-pointer",
                    selected
                      ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                      : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <WorkspaceSourceGlyph
                    sourceType={ws.sourceType}
                    className={selected ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]"}
                  />
                  <span className="min-w-0 flex-1 truncate">{label}</span>
                  {selected && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
                </button>
              )
            })
          )}
        </div>

        {/* Footer Actions: New Project + No Project */}
        <div className="border-t border-[var(--ai4j-border-subtle)] p-1">
          <button
            type="button"
            data-testid="workspace-picker-new-project"
            onClick={() => {
              setOpen(false)
              onOpenCreateWorkspace()
            }}
            className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <FolderPlus className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
            <span>{t("workspacePicker.newProject")}</span>
          </button>

          <button
            type="button"
            data-testid="workspace-picker-no-project"
            onClick={() => {
              setOpen(false)
              if (!isNoProject) onSelectNoProject()
            }}
            className={cn(
              "mt-0.5 flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] transition-colors cursor-pointer",
              isNoProject
                ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <FolderX
              className={cn(
                "h-3.5 w-3.5 shrink-0",
                isNoProject ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]",
              )}
            />
            <span className="min-w-0 flex-1 truncate">{t("workspacePicker.noProject")}</span>
            {isNoProject && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
          </button>
        </div>
      </PopoverContent>
    </Popover>
  )
}
