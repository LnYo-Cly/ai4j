import { Cpu, Puzzle, Server, ShieldCheck, TestTube2, Users } from "lucide-react"
import type React from "react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import {
  HarnessAgentSquadTab,
  HarnessProvidersTab,
} from "@/components/control-plane/HarnessRuntimeTabs"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { Badge } from "@/components/ui/badge"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import type { TrustGrantRecord } from "@/types/nextGenPreview"

type CapabilitiesSubTab = "plugins" | "mcp_da" | "identity" | "compute_trust"

interface NextGenCapabilitiesViewProps {
  pluginsElement: React.ReactNode
  harnessCtx: HarnessSubViewContext | null
  hostAcceptEnabled: boolean
  onToggleHostAccept: (next: boolean) => void
  trustGrants: TrustGrantRecord[]
  onTogglePeerReadAuto: (grantId: string, next: boolean) => void
  mcpServerCount: number
}

export function NextGenCapabilitiesView({
  pluginsElement,
  harnessCtx,
  hostAcceptEnabled,
  onToggleHostAccept,
  trustGrants,
  onTogglePeerReadAuto,
  mcpServerCount,
}: NextGenCapabilitiesViewProps) {
  const { t } = useTranslation()
  const [subTab, setSubTab] = useState<CapabilitiesSubTab>("plugins")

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
          options={[
            { value: "plugins", label: t("nextGenPreview.capabilities.tabPlugins"), icon: Puzzle },
            { value: "mcp_da", label: t("nextGenPreview.capabilities.tabMcpDa"), icon: TestTube2 },
            { value: "identity", label: t("nextGenPreview.capabilities.tabIdentity"), icon: Users },
            {
              value: "compute_trust",
              label: t("nextGenPreview.capabilities.tabComputeTrust"),
              icon: Cpu,
            },
          ]}
        />
      </div>

      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        {subTab === "plugins" && pluginsElement}

        {subTab === "mcp_da" && (
          <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
            <div className="mx-auto max-w-4xl space-y-4">
              <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-5">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                    <TestTube2 className="h-4 w-4 text-[var(--ai4j-accent)]" />
                    <span>{t("nextGenPreview.capabilities.daStatusTitle")}</span>
                  </div>
                  <Badge variant="emerald">Ready · E2E</Badge>
                </div>
                <p className="mt-1.5 text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.capabilities.daStatusDesc")}
                </p>
                <div className="mt-3 flex flex-wrap gap-2 font-mono text-[11.5px]">
                  <span className="rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[var(--ai4j-text-primary)]">
                    browser.* (UI + console)
                  </span>
                  <span className="rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[var(--ai4j-text-primary)]">
                    http.request (REST/SSE)
                  </span>
                  <span className="rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[var(--ai4j-text-primary)]">
                    db.query (Read-only SQL)
                  </span>
                  <span className="rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[var(--ai4j-text-muted)]">
                    MCP Gateway: {mcpServerCount} servers
                  </span>
                </div>
              </div>
            </div>
          </div>
        )}

        {subTab === "identity" && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            {harnessCtx ? (
              <HarnessAgentSquadTab ctx={harnessCtx} />
            ) : (
              <div className="p-6 text-[12.5px] text-[var(--ai4j-text-muted)]">
                Harness runtime not connected.
              </div>
            )}
          </div>
        )}

        {subTab === "compute_trust" && (
          <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
            <div className="mx-auto max-w-5xl space-y-5">
              {/* Single Canonical Host Collaboration Switch */}
              <div className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4">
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

              {/* Peer Trust Grants Table */}
              <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4 space-y-3">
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

              {/* Live Harness Compute Providers */}
              {harnessCtx && (
                <div className="overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)]">
                  <HarnessProvidersTab ctx={harnessCtx} />
                </div>
              )}
            </div>
          </div>
        )}
      </div>
    </div>
  )
}
