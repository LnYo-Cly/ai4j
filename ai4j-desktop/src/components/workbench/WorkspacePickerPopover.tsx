import { Check, ChevronDown, Cloud, Folder, FolderPlus, FolderX, GitBranch, Loader2, Server, Upload } from "lucide-react"
import { useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { MENU_ROW_BASE, POPOVER_PANEL_CLS, PopoverSearchHeader, popoverTriggerCls, ROW_TONE_ACTIVE, ROW_TONE_IDLE, usePopoverAutoFocus } from "@/components/workbench/workbenchLeafParts"
import { isNoProjectWorkspace, resolveDisplayWorkspaceName } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type { SessionSnapshot } from "@/types"

export interface WorkspacePickerPopoverProps {
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  switchingWorkspacePath?: string | null
  bordered?: boolean
  side?: "top" | "bottom"
  align?: "start" | "end"
  compact?: boolean
  dense?: boolean
  onSwitchWorkspace: (workspacePath: string) => void
  onSelectNoProject: () => void
  onOpenCreateWorkspace: () => void
}
const SOURCE_ICONS: Record<string, typeof Folder> = { ssh: Server, github: GitBranch, cloud: Cloud, upload: Upload }

export function WorkspacePickerPopover({ workspaceName, activeWorkspacePath, workspaces, switchingWorkspacePath, bordered = false, side = "bottom", align = "start", compact = false, dense = false, onSwitchWorkspace, onSelectNoProject, onOpenCreateWorkspace }: WorkspacePickerPopoverProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState("")
  const inputRef = useRef<HTMLInputElement | null>(null)
  const isNoProject = isNoProjectWorkspace(activeWorkspacePath)
  const activeKey = (activeWorkspacePath || "").replace(/\\/g, "/").toLowerCase()
  usePopoverAutoFocus(open, inputRef, () => setQuery(""))

  const filteredWorkspaces = useMemo(() => {
    const clean = workspaces.filter((ws) => ws.workspace && !isNoProjectWorkspace(ws.workspace))
    const q = query.trim().toLowerCase()
    return q ? clean.filter((ws) => (ws.workspaceName || "").toLowerCase().includes(q) || (ws.workspace || "").toLowerCase().includes(q)) : clean
  }, [workspaces, query])
  const defaultWsLabel = t("appWave3.defaultWorkspace")
  const displayLabel = isNoProject ? t("workspacePicker.noProject") : resolveDisplayWorkspaceName(workspaceName, defaultWsLabel)
  const TriggerIcon = switchingWorkspacePath ? Loader2 : isNoProject ? FolderX : Folder
  const closeAnd = (fn?: () => void) => {
    setOpen(false)
    fn?.()
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button type="button" data-testid="workspace-picker-trigger" title={isNoProject ? t("workspacePicker.noProjectDesc") : activeWorkspacePath || t("workspacePicker.triggerTip")} className={popoverTriggerCls(compact, bordered, open, "text-[var(--ai4j-text-primary)]", dense ? "text-[11px] sm:text-[12px]" : "text-[12px]", dense)}>
          <TriggerIcon className={cn("shrink-0", dense ? "h-3 w-3 sm:h-3.5 sm:w-3.5" : "h-3.5 w-3.5", switchingWorkspacePath ? "animate-spin text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-muted)]")} />
          <span className={cn("truncate font-medium", dense ? "max-w-[84px] sm:max-w-[150px]" : "max-w-[110px] sm:max-w-[160px]")}>{displayLabel}</span>
          <ChevronDown className={cn("shrink-0 text-[var(--ai4j-text-dim)] transition-transform", dense ? "h-2.5 w-2.5 sm:h-3 sm:w-3" : "h-3 w-3", open && "rotate-180")} />
        </button>
      </PopoverTrigger>
      <PopoverContent side={side} align={align} sideOffset={6} className={cn("w-[268px] max-w-[calc(100vw-24px)]", POPOVER_PANEL_CLS)}>
        <PopoverSearchHeader inputRef={inputRef} value={query} onChange={setQuery} placeholder={t("workspacePicker.searchPlaceholder")} />
        <div className="max-h-[248px] overflow-y-auto p-1">
          {filteredWorkspaces.length === 0 ? (
            <div className="px-3 py-4 text-center text-[12px] text-[var(--ai4j-text-dim)]">{t("workspacePicker.emptySearch")}</div>
          ) : filteredWorkspaces.map((ws) => {
            const wsPath = ws.workspace || ""
            const selected = !isNoProject && wsPath.replace(/\\/g, "/").toLowerCase() === activeKey
            const label = ws.workspaceName ? resolveDisplayWorkspaceName(ws.workspaceName, defaultWsLabel) : wsPath.split(/[\\/]/).filter(Boolean).pop() || wsPath
            const Icon = SOURCE_ICONS[ws.sourceType || ""] ?? Folder
            return (
              <button key={wsPath} type="button" title={wsPath} onClick={() => closeAnd(selected ? undefined : () => onSwitchWorkspace(wsPath))} className={cn(MENU_ROW_BASE, "px-2.5 py-1.5 text-[12.5px]", selected ? ROW_TONE_ACTIVE : ROW_TONE_IDLE)}>
                <Icon className={cn("h-3.5 w-3.5 shrink-0", selected ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]")} />
                <span className="min-w-0 flex-1 truncate">{label}</span>
                {selected && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
              </button>
            )
          })}
        </div>
        <div className="border-t border-[var(--ai4j-border-subtle)] p-1">
          <button type="button" data-testid="workspace-picker-new-project" onClick={() => closeAnd(onOpenCreateWorkspace)} className={cn(MENU_ROW_BASE, "px-2.5 py-1.5 text-[12.5px]", ROW_TONE_IDLE)}><FolderPlus className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /><span>{t("workspacePicker.newProject")}</span></button>
          <button type="button" data-testid="workspace-picker-no-project" onClick={() => closeAnd(isNoProject ? undefined : onSelectNoProject)} className={cn(MENU_ROW_BASE, "mt-0.5 px-2.5 py-1.5 text-[12.5px]", isNoProject ? ROW_TONE_ACTIVE : ROW_TONE_IDLE)}>
            <FolderX className={cn("h-3.5 w-3.5 shrink-0", isNoProject ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]")} />
            <span className="min-w-0 flex-1 truncate">{t("workspacePicker.noProject")}</span>
            {isNoProject && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
          </button>
        </div>
      </PopoverContent>
    </Popover>
  )
}
