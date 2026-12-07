import { Cpu, Globe, Plus, Radio, Server, ShieldCheck } from "lucide-react"
import type { TFunction } from "i18next"
import type { CenterProfile } from "@/api/centerTypes"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { HarnessProvidersTab } from "@/components/control-plane/HarnessRuntimeTabs"
import { LocalHubCard } from "@/components/control-plane/LocalHubCard"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import type { SettingsExtraNavGroup } from "@/components/settings/SettingsSidebar"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import type { MeshHttpTransport } from "@/services/meshClient"
import type { TrustGrantRecord } from "@/types/nextGenPreview"
import { NextGenCentersView } from "./NextGenCentersView"

export const SETTINGS_NG_RUNTIMES_ID = "__ng_runtimes__"
export const SETTINGS_NG_CENTERS_ID = "__ng_centers__"
export const SETTINGS_NG_LOCAL_HUB_ID = "__ng_local_hub__"
export const SETTINGS_NG_TRUST_ID = "__ng_trust__"

export function buildNextGenSettingsExtraGroups(t: TFunction): SettingsExtraNavGroup[] {
  const iconCls = "h-4 w-4 shrink-0"
  return [
    {
      key: "ng-models-runtimes",
      title: "",
      appendTo: "modelsAi",
      items: [
        {
          id: SETTINGS_NG_RUNTIMES_ID,
          label: t("nextGenPreview.settingsInfra.navRuntimes"),
          icon: <Cpu className={iconCls} />,
        },
      ],
    },
    {
      key: "ng-ledger-network",
      title: t("nextGenPreview.settingsInfra.groupLedgerNetwork"),
      items: [
        {
          id: SETTINGS_NG_CENTERS_ID,
          label: t("nextGenPreview.settingsInfra.navCenters"),
          icon: <Globe className={iconCls} />,
        },
        {
          id: SETTINGS_NG_LOCAL_HUB_ID,
          label: t("nextGenPreview.settingsInfra.navLocalHub"),
          icon: <Radio className={iconCls} />,
        },
      ],
    },
    {
      key: "ng-collab-security",
      title: t("nextGenPreview.settingsInfra.groupCollabSecurity"),
      items: [
        {
          id: SETTINGS_NG_TRUST_ID,
          label: t("nextGenPreview.settingsInfra.navTrust"),
          icon: <ShieldCheck className={iconCls} />,
        },
      ],
    },
  ]
}

interface NextGenSettingsInfraContentProps {
  activeId: string
  harnessCtx: HarnessSubViewContext | null
  daemonClient?: MeshHttpTransport
  remoteCenters: CenterProfile[]
  onOpenAddCenter: (opts?: { initialUrl?: string }) => void
  onRemoveCenter: (centerId: string) => void
  onSelectSettingsSection: (sectionId: string) => void
  hostAcceptEnabled: boolean
  onToggleHostAccept: (next: boolean) => void
  trustGrants: TrustGrantRecord[]
  onTogglePeerReadAuto: (grantId: string, next: boolean) => void
  onToast: (message: string) => void
  t: TFunction
}

export function renderNextGenSettingsInfraSection(
  props: NextGenSettingsInfraContentProps,
): React.ReactNode | null {
  const {
    activeId,
    harnessCtx,
    daemonClient,
    remoteCenters,
    onOpenAddCenter,
    onRemoveCenter,
    onSelectSettingsSection,
    hostAcceptEnabled,
    onToggleHostAccept,
    trustGrants,
    onTogglePeerReadAuto,
    onToast,
    t,
  } = props

  if (activeId === SETTINGS_NG_RUNTIMES_ID) {
    return (
      <div data-testid="nextgen-settings-runtimes" className="mx-auto max-w-4xl space-y-4">
        <div className="px-1">
          <h2 className="text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            {t("nextGenPreview.settingsInfra.runtimesTitle")}
          </h2>
          <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.settingsInfra.runtimesDesc")}
          </p>
        </div>
        {harnessCtx ? (
          <HarnessProvidersTab ctx={harnessCtx} />
        ) : (
          <div className="text-[12.5px] text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.automation.daemonDisconnected")}
          </div>
        )}
      </div>
    )
  }

  if (activeId === SETTINGS_NG_CENTERS_ID) {
    return (
      <div
        data-testid="nextgen-settings-centers"
        className="-mx-[var(--ai4j-panel-px)] -mt-2 flex min-h-[540px] flex-col sm:-mx-8"
      >
        <NextGenCentersView
          remoteCenters={remoteCenters}
          daemonClient={daemonClient}
          onOpenAddCenter={() => onOpenAddCenter()}
          onRemoveCenter={onRemoveCenter}
          onOpenLocalHubDrawer={() => onSelectSettingsSection(SETTINGS_NG_LOCAL_HUB_ID)}
          onToast={onToast}
        />
      </div>
    )
  }

  if (activeId === SETTINGS_NG_LOCAL_HUB_ID) {
    return (
      <div data-testid="nextgen-settings-local-hub" className="mx-auto max-w-3xl space-y-5">
        <div className="px-1">
          <h2 className="text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            {t("nextGenPreview.settingsInfra.localHubTitle")}
          </h2>
          <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.settingsInfra.localHubDesc")}
          </p>
        </div>
        <LocalHubCard
          transport={daemonClient}
          onConnectLocalHub={(hubUrl) => onOpenAddCenter({ initialUrl: hubUrl })}
          onToast={onToast}
        />
        <CenterMeshCard transport={daemonClient} onToast={onToast} />
      </div>
    )
  }

  if (activeId === SETTINGS_NG_TRUST_ID) {
    return (
      <div data-testid="nextgen-settings-trust" className="mx-auto max-w-3xl space-y-5">
        <div className="flex flex-wrap items-start justify-between gap-3 px-1">
          <div>
            <h2 className="text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
              {t("nextGenPreview.settingsInfra.trustTitle")}
            </h2>
            <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.settingsInfra.trustDesc")}
            </p>
          </div>
          {harnessCtx && (
            <Button size="sm" variant="outline" onClick={() => harnessCtx.onOpenNodeModal()}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.settingsInfra.addRemoteNode")}</span>
            </Button>
          )}
        </div>

        <div className="divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)]">
          <div className="flex flex-wrap items-center justify-between gap-3 py-4">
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

          <div className="space-y-3 py-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2 text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
                <ShieldCheck className="h-4 w-4 text-emerald-500" />
                <span>{t("nextGenPreview.capabilities.trustTableTitle")}</span>
              </div>
              <Badge variant="default">{t("nextGenPreview.capabilities.trustWriteRule")}</Badge>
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
        </div>
      </div>
    )
  }

  return null
}
