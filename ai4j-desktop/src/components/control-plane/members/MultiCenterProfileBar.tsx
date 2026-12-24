import { Link2, Server, WifiOff } from "lucide-react"
import { useTranslation } from "react-i18next"
import type { CenterProfile } from "@/api/centerTypes"
import { Button } from "@/components/ui/button"
import type { CenterConnectivityStatus } from "@/lib/centerIsolation"
import { cn } from "@/lib/utils"

export interface MultiCenterProfileBarProps {
  profiles: CenterProfile[]
  activeProfileId: string
  connectivityByCenter?: Record<string, CenterConnectivityStatus>
  onSelectProfile: (profileId: string) => void
  onOpenBindDialog?: () => void
}

export function MultiCenterProfileBar({
  profiles,
  activeProfileId,
  connectivityByCenter = {},
  onSelectProfile,
  onOpenBindDialog,
}: MultiCenterProfileBarProps) {
  const { t } = useTranslation()
  if (profiles.length === 0) return null

  const activeStatus: CenterConnectivityStatus =
    connectivityByCenter[activeProfileId] ??
    profiles.find((p) => p.id === activeProfileId)?.connectivity ??
    "unknown"

  return (
    <div
      data-testid="multi-center-profile-bar"
      className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2.5 py-2"
    >
      <div
        role="tablist"
        aria-label={t("centerW08.multiCenter.switchAria")}
        className="flex min-w-0 flex-1 flex-wrap items-center gap-1.5"
      >
        {profiles.map((profile) => {
          const active = profile.id === activeProfileId
          const status: CenterConnectivityStatus =
            connectivityByCenter[profile.id] ?? profile.connectivity ?? "unknown"
          const dotColor =
            status === "connected"
              ? "bg-[var(--radix-green-9)]"
              : status === "disconnected"
                ? "bg-[var(--radix-red-9)]"
                : "bg-[var(--radix-gray-8)]"

          return (
            <button
              key={profile.id}
              type="button"
              role="tab"
              aria-selected={active}
              data-testid={`multi-center-pill-${profile.id}`}
              data-connectivity={status}
              onClick={() => onSelectProfile(profile.id)}
              className={cn(
                "inline-flex h-7 max-w-[220px] cursor-pointer items-center gap-1.5 rounded-[var(--ai4j-radius-sm)] border px-2 text-[12px] transition-colors",
                active
                  ? "border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)]"
                  : "border-transparent bg-transparent text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", dotColor)} aria-hidden="true" />
              <Server className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" aria-hidden="true" />
              <span className="truncate">{profile.name}</span>
              {status === "connected" && (
                <span className="shrink-0 text-[12px] text-[var(--ai4j-success)]">
                  {t("centerW08.multiCenter.connected")}
                </span>
              )}
            </button>
          )
        })}
      </div>

      <div className="flex shrink-0 flex-wrap items-center gap-2">
        {activeStatus === "disconnected" && (
          <span
            data-testid="multi-center-disconnected-pill"
            role="status"
            className="inline-flex items-center gap-1.5 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2 py-0.5 text-[12px] font-medium text-[var(--ai4j-danger)]"
          >
            <WifiOff className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{t("centerW08.multiCenter.disconnectedNoFallback")}</span>
          </span>
        )}
        {!onOpenBindDialog && (
          <span role="status" data-testid="multi-center-bind-login-required" className="text-xs text-[var(--ai4j-text-muted)]">
            {t("centerW08.binding.signInRequired")}
          </span>
        )}
        <Button
          size="sm"
          variant="outline"
          data-testid="multi-center-open-bind"
          disabled={!onOpenBindDialog || activeStatus === "disconnected"}
          onClick={onOpenBindDialog}
        >
          <Link2 className="h-3.5 w-3.5" aria-hidden="true" />
          <span>{t("centerW08.multiCenter.bindProjectBtn")}</span>
        </Button>
      </div>
    </div>
  )
}
