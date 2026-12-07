import { Cpu, Globe, Puzzle, Server, ShieldCheck, SlidersHorizontal, TestTube2, Users } from "lucide-react"
import type React from "react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterProfile } from "@/api/centerTypes"
import {
  HarnessAgentSquadTab,
  HarnessProvidersTab,
} from "@/components/control-plane/HarnessRuntimeTabs"
import { HarnessPresetsTab } from "@/components/control-plane/HarnessSystemTabs"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { Badge } from "@/components/ui/badge"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import type { MeshHttpTransport } from "@/services/meshClient"
import type { TrustGrantRecord } from "@/types/nextGenPreview"
import { NextGenAutomationView } from "./NextGenAutomationView"
import { NextGenCentersView } from "./NextGenCentersView"

export type CapabilitiesSubTab = "plugins" | "centers" | "identity" | "compute" | "automation"

interface NextGenCapabilitiesViewProps {
  pluginsElement: React.ReactNode
  harnessCtx: HarnessSubViewContext | null
  daemonClient?: MeshHttpTransport
  remoteCenters: CenterProfile[]
  onOpenAddCenter: () => void
  onRemoveCenter: (centerId: string) => void
  onOpenLocalHubDrawer: () => void
  hostAcceptEnabled: boolean
  onToggleHostAccept: (next: boolean) => void
  trustGrants: TrustGrantRecord[]
  onTogglePeerReadAuto: (grantId: string, next: boolean) => void
  mcpServerCount: number
  onToast: (message: string) => void
}

export function NextGenCapabilitiesView({
  pluginsElement,
  harnessCtx,
  daemonClient,
  remoteCenters,
  onOpenAddCenter,
  onRemoveCenter,
  onOpenLocalHubDrawer,
  hostAcceptEnabled,
  onToggleHostAccept,
  trustGrants,
  onTogglePeerReadAuto,
  mcpServerCount,
  onToast,
}: NextGenCapabilitiesViewProps) {
  const { t } = useTranslation()
  const [subTab, setSubTab] = useState<CapabilitiesSubTab>("plugins")
  const [identitySub, setIdentitySub] = useState<"agents" | "presets">("agents")

  return (
    <div
      data-testid="nextgen-capabilities-stage"
      className="flex min-h-0 flex-1 flex-col overflow-hidden"
    >
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] px-6 py-3">
        <div>
          <h2 className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("nextGenPreview.capabilities.title")}
          </h2>
          <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.capabilities.subtitle")}
          </p>
        </div>
        <SegmentedControl<CapabilitiesSubTab>
          size="sm"
          value={subTab}
          onValueChange={setSubTab}
          testIdPrefix="nextgen-cap-tab"
          options={[
            { value: "plugins", label: t("nextGenPreview.capabilities.tabPlugins"), icon: Puzzle },
            {
              value: "centers",
              label: t("nextGenPreview.capabilitiesV2.tabCenters"),
              icon: Globe,
            },
            {
              value: "identity",
              label: t("nextGenPreview.capabilitiesV2.tabIdentityPresets"),
              icon: Users,
            },
            {
              value: "compute",
              label: t("nextGenPreview.capabilitiesV2.tabCompute"),
              icon: Cpu,
            },
            {
              value: "automation",
              label: t("nextGenPreview.capabilitiesV2.tabAutomation"),
              icon: SlidersHorizontal,
            },
          ]}
        />
      </div>

      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        {subTab === "plugins" && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            {/* Compact 1-line MCP & /da ready strip merged cleanly into Plugins */}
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

        {subTab === "centers" && (
          <NextGenCentersView
            remoteCenters={remoteCenters}
            daemonClient={daemonClient}
            onOpenAddCenter={onOpenAddCenter}
            onRemoveCenter={onRemoveCenter}
            onOpenLocalHubDrawer={onOpenLocalHubDrawer}
            onToast={onToast}
          />
        )}

        {subTab === "identity" && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-6 py-2">
              <SegmentedControl<"agents" | "presets">
                size="sm"
                value={identitySub}
                onValueChange={setIdentitySub}
                options={[
                  { value: "agents", label: t("nextGenPreview.capabilitiesV2.subAgents") },
                  { value: "presets", label: t("nextGenPreview.capabilitiesV2.subPresets") },
                ]}
              />
            </div>
            {harnessCtx ? (
              identitySub === "agents" ? (
                <HarnessAgentSquadTab ctx={harnessCtx} />
              ) : (
                <HarnessPresetsTab ctx={harnessCtx} />
              )
            ) : (
              <div className="p-6 text-[12.5px] text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.automation.daemonDisconnected")}
              </div>
            )}
          </div>
        )}

        {subTab === "compute" && (
          <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
            <div className="mx-auto max-w-5xl divide-y divide-[var(--ai4j-border-subtle)]">
              <div className="flex flex-wrap items-center justify-between gap-3 pb-5">
                <div className="min-w-[220px] flex-1">
                  <div className="flex items-center gap-2 text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
                    <Server className="h-4 w-4 text-[var(--ai4j-accent)]" />
                    <span>{t("nextGenPreview.capabilities.hostEdgeTitle")}</span>
                  </div>
                  <p className="mt-1 text-[12px] text-[var(--ai4j-text-muted)]">
                    {t("nextGenPreview.capabilities.hostEdgeDesc")}
                  </p>
                </div>
                <Switch
                  data-testid="nextgen-host-accept-toggle"
                  checked={hostAcceptEnabled}
                  onCheckedChange={onToggleHostAccept}
                />
              </div>

              <div className="space-y-3 py-5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2 text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
                    <ShieldCheck className="h-4 w-4 text-emerald-500" />
                    <span>{t("nextGenPreview.capabilities.trustTableTitle")}</span>
                  </div>
                  <Badge variant="default">
                    {t("nextGenPreview.capabilities.trustWriteRule")}
                  </Badge>
                </div>
                <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                  {trustGrants.map((grant) => (
                    <div
                      key={grant.id}
                      className="flex flex-wrap items-center justify-between gap-3 py-2.5 text-[12.5px]"
                    >
                      <div>
                        <div className="font-medium text-[var(--ai4j-text-primary)]">
                          {grant.peerName}{" "}
                          <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
                            ({grant.peerBot})
                          </span>
                        </div>
                        <div className="text-[11.5px] text-[var(--ai4j-text-muted)]">
                          {grant.projectName} · {grant.lastUsedAt}
                        </div>
                      </div>
                      <label className="flex items-center gap-2 text-[12px] text-[var(--ai4j-text-muted)]">
                        <span>{t("nextGenPreview.capabilities.trustReadAuto")}</span>
                        <Switch
                          checked={grant.readOnlyAutoAllow}
                          onCheckedChange={(v) => onTogglePeerReadAuto(grant.id, v)}
                        />
                      </label>
                    </div>
                  ))}
                </div>
              </div>

              {harnessCtx && (
                <div className="pt-5">
                  <HarnessProvidersTab ctx={harnessCtx} />
                </div>
              )}
            </div>
          </div>
        )}

        {subTab === "automation" && <NextGenAutomationView ctx={harnessCtx} />}
      </div>
    </div>
  )
}
