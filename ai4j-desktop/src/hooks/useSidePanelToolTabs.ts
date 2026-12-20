import { useCallback, useEffect, useState } from "react"
import type { SidePanelTarget } from "@/lib/workbenchOverview"

export interface UseSidePanelToolTabsOptions {
  /** Active right-panel target: a tool view key or a `file:<path>` key. */
  activeTarget: string
  /** Targets that render as tool tabs; plugin slot targets are intentionally ignored. */
  toolTargets: readonly string[]
  /** Keys of the currently open file tabs, used as the fallback when the last tool tab closes. */
  fileTabKeys: readonly string[]
  onSelectTarget: (target: SidePanelTarget) => void
  onClosePanel: () => void
}

export interface SidePanelToolTabsState {
  toolTabs: string[]
  closeToolTab: (target: string) => void
}

/**
 * Tracks which right-panel tool views (Changes / Files / Jobs / ...) are open as tabs so they can
 * coexist with file tabs in one strip, be switched, and be closed without losing the file tabs.
 * Closing the active tool tab activates the neighbouring tab; closing the last tab closes the panel.
 */
export function useSidePanelToolTabs({
  activeTarget,
  toolTargets,
  fileTabKeys,
  onSelectTarget,
  onClosePanel,
}: UseSidePanelToolTabsOptions): SidePanelToolTabsState {
  const [toolTabs, setToolTabs] = useState<string[]>([])

  useEffect(() => {
    if (!toolTargets.includes(activeTarget)) return
    setToolTabs((prev) => (prev.includes(activeTarget) ? prev : [...prev, activeTarget]))
  }, [activeTarget, toolTargets])

  const closeToolTab = useCallback(
    (closing: string) => {
      const index = toolTabs.indexOf(closing)
      if (index < 0) return
      const remaining = toolTabs.filter((entry) => entry !== closing)
      setToolTabs(remaining)
      if (closing !== activeTarget) return
      const toolNeighbour = remaining[Math.min(index, remaining.length - 1)]
      if (toolNeighbour) {
        onSelectTarget(toolNeighbour)
        return
      }
      const fileNeighbour = fileTabKeys[Math.min(index, fileTabKeys.length - 1)]
      if (fileNeighbour) {
        onSelectTarget(fileNeighbour)
        return
      }
      onClosePanel()
    },
    [activeTarget, fileTabKeys, onClosePanel, onSelectTarget, toolTabs],
  )

  return { toolTabs, closeToolTab }
}