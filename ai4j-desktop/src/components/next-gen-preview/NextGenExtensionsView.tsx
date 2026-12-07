import { Layers, Puzzle, TestTube2, Users } from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { HarnessAgentSquadTab } from "@/components/control-plane/HarnessRuntimeTabs"
import { HarnessPresetsTab } from "@/components/control-plane/HarnessSystemTabs"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { Badge } from "@/components/ui/badge"
import { SegmentedControl } from "@/components/ui/segmented-control"
import type { NextGenExtensionsSubTab } from "@/types/nextGenPreview"

interface NextGenExtensionsViewProps {
  activeSubTab: NextGenExtensionsSubTab
  onChangeSubTab: (tab: NextGenExtensionsSubTab) => void
  pluginsElement: React.ReactNode
  harnessCtx: HarnessSubViewContext | null
  mcpServerCount: number
}

export function NextGenExtensionsView({
  activeSubTab,
  onChangeSubTab,
  pluginsElement,
  harnessCtx,
  mcpServerCount,
}: NextGenExtensionsViewProps) {
  const { t } = useTranslation()

  return (
    <div
      data-testid="nextgen-extensions-stage"
      className="flex min-h-0 flex-1 flex-col overflow-hidden"
    >
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] px-6 py-3">
        <div>
          <h2 className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("nextGenPreview.extensions.title")}
          </h2>
          <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.extensions.subtitle")}
          </p>
        </div>
        <SegmentedControl<NextGenExtensionsSubTab>
          size="sm"
          value={activeSubTab}
          onValueChange={onChangeSubTab}
          testIdPrefix="nextgen-ext-tab"
          options={[
            { value: "plugins", label: t("nextGenPreview.extensions.tabPlugins"), icon: Puzzle },
            { value: "agents", label: t("nextGenPreview.extensions.tabAgents"), icon: Users },
            { value: "presets", label: t("nextGenPreview.extensions.tabPresets"), icon: Layers },
          ]}
        />
      </div>

      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        {activeSubTab === "plugins" && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-6 py-2 text-[12px] text-[var(--ai4j-text-muted)]">
              <div className="flex flex-wrap items-center gap-2">
                <TestTube2 className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                <span className="font-medium text-[var(--ai4j-text-primary)]">
                  {t("nextGenPreview.capabilities.daStatusTitle")}
                </span>
                <Badge variant="emerald">Ready</Badge>
                <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                  MCP Gateway: {mcpServerCount} servers
                </span>
              </div>
              <span className="hidden font-mono text-[11px] text-[var(--ai4j-text-dim)] md:inline">
                browser.* · http.request · db.query
              </span>
            </div>
            <div className="flex min-h-0 flex-1 flex-col overflow-hidden">{pluginsElement}</div>
          </div>
        )}

        {activeSubTab === "agents" &&
          (harnessCtx ? (
            <HarnessAgentSquadTab ctx={harnessCtx} />
          ) : (
            <div className="p-6 text-[12.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.automation.daemonDisconnected")}
            </div>
          ))}

        {activeSubTab === "presets" &&
          (harnessCtx ? (
            <HarnessPresetsTab ctx={harnessCtx} />
          ) : (
            <div className="p-6 text-[12.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.automation.daemonDisconnected")}
            </div>
          ))}
      </div>
    </div>
  )
}
