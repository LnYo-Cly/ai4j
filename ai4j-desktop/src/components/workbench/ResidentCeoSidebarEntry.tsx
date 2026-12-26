import { Bot, ChevronRight, Loader2, RefreshCw, Settings2, ShieldCheck } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HttpTransport } from "@/api/http"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Tip } from "@/components/ui/tooltip"
import { createResidentCeoClient } from "@/lib/residentCeoClient"
import {
  defaultResidentCeoProfile,
  type ResidentCeoClient,
  type ResidentCeoPolicyMode,
  type ResidentCeoProfile,
  type TrustedSender,
} from "@/lib/residentCeoTypes"
import { cn, formatRelativeTime } from "@/lib/utils"
import { ResidentCeoPolicyDialog } from "@/components/workbench/ResidentCeoPolicyDialog"

export interface ResidentCeoSidebarEntryProps {
  daemonClient?: HttpTransport | null
  workspacePath?: string | null
  workspaceName?: string
  client?: ResidentCeoClient
  initialProfile?: ResidentCeoProfile
  onToast?: (message: string) => void
  onPolicyChanged?: (profile: ResidentCeoProfile) => void
}

export function isResidentCeoRunning(profile: Pick<ResidentCeoProfile, "status">): boolean {
  return profile.status === "running" || profile.status === "active" || profile.status === "awake"
}

export function policyLabelKey(policy: ResidentCeoPolicyMode): string {
  return policy === "advisory-only" ? "residentCeo.policyAdvisoryOnly" : "residentCeo.policyApprovalGated"
}

export function ResidentCeoSidebarEntry({
  daemonClient,
  workspacePath,
  client: injectedClient,
  initialProfile,
  onToast,
  onPolicyChanged,
}: ResidentCeoSidebarEntryProps) {
  const { t } = useTranslation()
  const client = useMemo(() => injectedClient ?? createResidentCeoClient(daemonClient), [injectedClient, daemonClient])
  const [profile, setProfile] = useState<ResidentCeoProfile>(() => initialProfile ?? defaultResidentCeoProfile(workspacePath))
  const [loading, setLoading] = useState(!initialProfile)
  const [busy, setBusy] = useState<"reset" | "save" | null>(null)
  const [dialogOpen, setDialogOpen] = useState(false)
  const [dialogError, setDialogError] = useState<string | null>(null)

  useEffect(() => {
    if (initialProfile) {
      setProfile(initialProfile)
      setLoading(false)
      return
    }
    let cancelled = false
    setLoading(true)
    client.getProfile(workspacePath)
      .then((next) => { if (!cancelled) setProfile(next) })
      .catch(() => { if (!cancelled) setProfile({ ...defaultResidentCeoProfile(workspacePath), source: "local-fallback" }) })
      .finally(() => { if (!cancelled) setLoading(false) })
    return () => { cancelled = true }
  }, [client, workspacePath, initialProfile])

  const handleReset = async () => {
    if (busy) return
    setBusy("reset")
    try {
      const next = await client.resetSession(workspacePath)
      setProfile(next)
      onPolicyChanged?.(next)
      onToast?.(t("residentCeo.resetDone"))
    } catch (err) {
      onToast?.(t("residentCeo.resetFailed", { message: err instanceof Error ? err.message : String(err) }))
    } finally {
      setBusy(null)
    }
  }

  const handleSavePolicy = async (input: { policy: ResidentCeoPolicyMode; trustedSenders: TrustedSender[] }) => {
    if (busy) return
    setBusy("save")
    setDialogError(null)
    try {
      const next = await client.saveProfile({ workspacePath, policy: input.policy, trustedSenders: input.trustedSenders })
      setProfile(next)
      setDialogOpen(false)
      onPolicyChanged?.(next)
      onToast?.(t("residentCeo.savedToast"))
    } catch (err) {
      setDialogError(t("residentCeo.saveFailed", { message: err instanceof Error ? err.message : String(err) }))
    } finally {
      setBusy(null)
    }
  }

  const running = isResidentCeoRunning(profile)
  const receipt = profile.lastWakeReceipt
  const wakeText = receipt
    ? receipt.summary
      ? t("residentCeo.lastWake", { summary: receipt.summary })
      : t("residentCeo.lastWakeAt", { time: formatRelativeTime(receipt.atEpochMs ?? undefined) || "—" })
    : t("residentCeo.noWakeReceipt")

  return (
    <>
      <details
        data-testid="sidebar-resident-ceo-entry"
        data-policy={profile.policy}
        data-status={profile.status}
        className="group/ceo rounded-lg px-2 open:bg-[var(--ai4j-surface-0)] open:pb-2"
      >
        <summary data-testid="resident-ceo-toggle" className="flex h-8 cursor-pointer list-none items-center gap-1.5 rounded-md hover:bg-[var(--ai4j-alpha-soft)] focus-visible:outline-current">
          <ChevronRight className="size-3 shrink-0 text-[var(--ai4j-text-muted)] group-open/ceo:rotate-90" />
          <Bot className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
          <span className="min-w-0 flex-1 truncate text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("residentCeo.title")}</span>
          {loading && <Loader2 className="h-3 w-3 shrink-0 animate-spin text-[var(--ai4j-text-dim)]" />}
          <span data-testid="resident-ceo-status" className="inline-flex shrink-0 items-center gap-1 text-xs text-[var(--ai4j-text-muted)]">
            <span className={cn("h-1.5 w-1.5 rounded-full", running ? "bg-[var(--ai4j-success)]" : "bg-[var(--ai4j-text-dim)]")} />
            {t(running ? "residentCeo.statusRunning" : "residentCeo.statusSleeping")}
          </span>
          {profile.source === "local-fallback" && (
            <span className="shrink-0 text-xs text-[var(--ai4j-warning)]" data-testid="resident-ceo-fallback-badge">{t("residentCeo.localFallback")}</span>
          )}
        </summary>
        <div className="mt-1 flex flex-wrap items-center gap-1">
          <Badge variant="outline" data-testid="resident-ceo-sandbox-badge">
            <ShieldCheck className="h-3 w-3" />
            {t("residentCeo.sandboxReadOnly")}
          </Badge>
          <Badge variant={profile.policy === "advisory-only" ? "amber" : "blue"} data-testid="resident-ceo-policy-badge">
            {t(policyLabelKey(profile.policy))}
          </Badge>
        </div>
        <div data-testid="resident-ceo-last-wake" className="mt-1 truncate text-xs text-[var(--ai4j-text-dim)]" title={wakeText}>{wakeText}</div>
        <div className="mt-1.5 flex items-center gap-1">
          <Button
            size="sm"
            variant="outline"
            data-testid="resident-ceo-reset-btn"
            className="h-6 gap-1 px-1.5 text-xs"
            disabled={busy !== null || loading}
            onClick={() => void handleReset()}
          >
            {busy === "reset" ? <Loader2 className="h-3 w-3 animate-spin" /> : <RefreshCw className="h-3 w-3" />}
            <span>{t("residentCeo.reset")}</span>
          </Button>
          <Tip content={t("residentCeo.settings")}>
            <Button
              size="icon-sm"
              variant="ghost"
              data-testid="resident-ceo-policy-settings-btn"
              aria-label={t("residentCeo.settings")}
              className="h-6 w-6"
              disabled={busy !== null}
              onClick={() => { setDialogError(null); setDialogOpen(true) }}
            >
              <Settings2 className="h-3.5 w-3.5" />
            </Button>
          </Tip>
        </div>
      </details>
      <ResidentCeoPolicyDialog
        open={dialogOpen}
        onOpenChange={setDialogOpen}
        profile={profile}
        busy={busy === "save"}
        error={dialogError}
        onSave={handleSavePolicy}
      />
    </>
  )
}
