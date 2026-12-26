import { X } from "lucide-react"
import React, { useEffect, useRef } from "react"
import { useTranslation } from "react-i18next"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"

export interface SidePanelToolTabItem {
  target: string
  label: string
  icon: React.ComponentType<{ className?: string }>
}

export interface SidePanelTabBarProps {
  toolTabs: SidePanelToolTabItem[]
  fileTabs: OpenFileTabItem[]
  activeKey: string
  onSelect: (key: string) => void
  onCloseTool?: (target: string) => void
  onCloseFile?: (path: string) => void
}

const TAB_CLS = "flex shrink-0 items-center gap-1 rounded-lg py-1 pr-1 pl-2 text-[13px] whitespace-nowrap"
const TAB_ACTIVE = "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
const TAB_IDLE = "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)]"
const CLOSE_CLS = "cursor-pointer rounded p-0.5 text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"

/** Right-panel target key for a file tab, shared by the host and the strip so they never drift. */
export function toFileTabKey(path: string): string {
  return `file:${path.replace(/\\/g, "/")}`
}

/**
 * Unified right-panel tab strip: tool views (Changes / Files / Jobs / ...) and file tabs coexist,
 * each one switchable and closable, so the panel keeps one mental model across tools.
 */
export function SidePanelTabBar({ toolTabs, fileTabs, activeKey, onSelect, onCloseTool, onCloseFile }: SidePanelTabBarProps) {
  const { t } = useTranslation()
  const strip = useRef<HTMLDivElement>(null)
  useEffect(() => {
    strip.current?.querySelector('[aria-selected="true"]')?.parentElement?.scrollIntoView?.({ block: "nearest", inline: "nearest" })
  }, [activeKey])
  return (
    <div ref={strip} data-testid="side-panel-tab-bar" role="tablist" className="flex min-w-0 flex-1 items-center gap-1 overflow-x-auto py-1 [scrollbar-width:none]">
      {toolTabs.map((tab) => {
        const Icon = tab.icon
        const active = activeKey === tab.target
        return (
          <div key={tab.target} role="presentation" className={cn(TAB_CLS, active ? TAB_ACTIVE : TAB_IDLE)}>
            <button type="button" role="tab" aria-selected={active} data-testid={`side-panel-tool-tab-${tab.target}`} onClick={() => onSelect(tab.target)} className="inline-flex cursor-pointer items-center gap-1.5">
              <Icon className="h-3.5 w-3.5" />
              <span className="max-w-[130px] truncate">{tab.label}</span>
            </button>
            {onCloseTool && (
              <button type="button" data-testid={`side-panel-tool-tab-close-${tab.target}`} onClick={() => onCloseTool(tab.target)} aria-label={t("common.close")} title={t("common.close")} className={CLOSE_CLS}>
                <X className="h-2.5 w-2.5" />
              </button>
            )}
          </div>
        )
      })}
      {fileTabs.map((tab) => {
        const key = toFileTabKey(tab.path)
        const active = activeKey === key
        return (
          <div key={key} role="presentation" className={cn(TAB_CLS, active ? TAB_ACTIVE : TAB_IDLE)}>
            <button type="button" role="tab" aria-selected={active} data-testid="side-panel-file-tab" data-file-tab-path={tab.path} onClick={() => onSelect(key)} className="inline-flex cursor-pointer items-center gap-1.5">
              <WorkspaceFileIcon fileName={tab.basename} className="h-3.5 w-3.5" />
              <span className="max-w-[130px] truncate">{tab.basename}</span>
            </button>
            {onCloseFile && (
              <button type="button" data-testid="side-panel-file-tab-close" onClick={() => onCloseFile(tab.path)} aria-label={t("common.close")} title={t("common.close")} className={CLOSE_CLS}>
                <X className="h-2.5 w-2.5" />
              </button>
            )}
          </div>
        )
      })}
    </div>
  )
}