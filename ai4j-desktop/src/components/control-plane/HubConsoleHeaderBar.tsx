import {
  Check,
  ChevronDown,
  Copy,
  Cpu,
  FolderKanban,
  Inbox,
  KeyRound,
  Laptop,
  Layers,
  LogOut,
  Plug,
  RefreshCw,
  Server,
  User,
  Users,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterAuthPrincipal, CenterProfile } from "@/api/centerTypes"
import type { HubOrgSection } from "@/components/control-plane/HubProjectSidebar"
import { getTenantRoleMeta } from "@/components/control-plane/hubRoleMeta"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { SegmentedControl } from "@/components/ui/segmented-control"
import type { CenterConnectivityStatus } from "@/lib/centerIsolation"

export type CenterSubTab = "ledger" | "members" | "fleet" | "dispatch" | "peers"

export interface HubConsoleHeaderBarProps {
  activeProfile: CenterProfile
  principal: CenterAuthPrincipal
  activeOrgSection: HubOrgSection | null
  subTab: CenterSubTab
  activeScope: string
  showOnboarding?: boolean
  taskCount: number
  sseStatus: string
  lastEventSeq: number
  connectivity?: CenterConnectivityStatus
  loadingPage: boolean
  onSelectSubTab: (tab: CenterSubTab) => void
  onRefresh: () => void
  onLogout: () => void
  onToast: (msg: string) => void
}

export function HubConsoleHeaderBar({
  activeProfile,
  principal,
  activeOrgSection,
  subTab,
  activeScope,
  showOnboarding = false,
  taskCount,
  sseStatus,
  lastEventSeq,
  connectivity,
  loadingPage,
  onSelectSubTab,
  onRefresh,
  onLogout,
  onToast,
}: HubConsoleHeaderBarProps) {
  const { t } = useTranslation()
  const [connectOpen, setConnectOpen] = useState(false)
  const [copiedField, setCopiedField] = useState<"url" | "project" | null>(null)

  const hubOrigin =
    activeProfile.baseUrl?.trim() ||
    (typeof window !== "undefined" ? window.location.origin : "")
  const effectiveConnectivity: CenterConnectivityStatus = connectivity ?? "unknown"
  const sseDot =
    sseStatus === "connected"
      ? "bg-[var(--radix-green-9)]"
      : sseStatus === "reconnecting" || sseStatus === "connecting"
        ? "bg-[var(--radix-amber-9)]"
        : "bg-[var(--radix-gray-8)]"

  const primaryRoleCode = principal.roles?.[0] ?? "MEMBER"
  const primaryRole = getTenantRoleMeta(primaryRoleCode, t)
  const isProjectView = !activeOrgSection && (subTab === "ledger" || subTab === "members")

  const copyValue = async (kind: "url" | "project", val: string) => {
    try {
      await navigator.clipboard.writeText(val)
      setCopiedField(kind)
      onToast(t("common.copied"))
      window.setTimeout(() => setCopiedField(null), 1800)
    } catch {
      onToast(val)
    }
  }

  const renderSectionHeading = () => {
    if (activeOrgSection === "accounts") {
      return (
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <Users className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <span>{t("center.hubConsole.orgAccounts")}</span>
        </div>
      )
    }
    if (activeOrgSection === "sso") {
      return (
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <KeyRound className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <span>{t("center.hubConsole.orgSso")}</span>
        </div>
      )
    }
    if (activeOrgSection === "plugins") {
      return (
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <Plug className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <span>{t("center.hubConsole.orgPlugins")}</span>
        </div>
      )
    }
    if (subTab === "fleet") {
      return (
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <Server className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <span>{t("center.tabs.fleet")}</span>
        </div>
      )
    }
    if (subTab === "dispatch") {
      return (
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <Cpu className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <span>{t("centerDispatch.tabLabel")}</span>
        </div>
      )
    }
    if (subTab === "peers") {
      return (
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <Inbox className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
          <span>{t("centerPeers.tabLabel")}</span>
        </div>
      )
    }
    if (showOnboarding) {
      return (
        <div className="flex min-w-0 items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          <Layers className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
          <span className="truncate">{t("center.hubConsole.allProjects")}</span>
        </div>
      )
    }
    return (
      <div className="flex min-w-0 items-center gap-2.5 overflow-hidden">
        <div className="flex shrink-0 items-center gap-1.5 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          {activeScope ? (
            <FolderKanban className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
          ) : (
            <Layers className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
          )}
          <span className={activeScope ? "max-w-[140px] truncate font-mono" : "max-w-[120px] truncate"}>
            {activeScope || t("center.hubConsole.allProjects")}
          </span>
        </div>
        <div data-testid="center-subtabs" className="shrink-0">
          <SegmentedControl<"ledger" | "members">
            value={subTab === "members" ? "members" : "ledger"}
            onValueChange={(next) => onSelectSubTab(next)}
            testIdPrefix="center-subtab"
            options={[
              { value: "ledger", label: t("center.tabs.ledger"), count: taskCount },
              { value: "members", label: t("centerW08.members.tabLabel") },
            ]}
          />
        </div>
      </div>
    )
  }

  return (
    <>
      <div
        data-testid="hub-console-context-bar"
        className="flex h-12 shrink-0 items-center justify-between gap-3 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-4"
      >
        <div className="flex min-w-0 flex-1 items-center gap-2 overflow-hidden">{renderSectionHeading()}</div>

        <div className="flex shrink-0 items-center gap-1.5">
          {isProjectView && !showOnboarding && (
            <Button
              size="sm"
              variant="outline"
              data-testid="hub-connect-studio-btn"
              title={t("center.hubConsole.connectStudioBtn")}
              onClick={() => setConnectOpen(true)}
            >
              <Laptop className="h-3.5 w-3.5" />
              <span className="hidden xl:inline">{t("center.hubConsole.connectStudioBtn")}</span>
            </Button>
          )}

          <span
            data-testid="center-sse-badge"
            title={`${t(`center.sse.${sseStatus}`)} (${t("center.sse.seqLabel", { seq: lastEventSeq })})`}
            className="inline-flex h-7 items-center gap-1.5 rounded-full border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 text-xs text-[var(--ai4j-text-muted)]"
          >
            <span
              data-testid={`multi-center-pill-${activeProfile.id}`}
              data-connectivity={effectiveConnectivity}
              className={`h-1.5 w-1.5 rounded-full ${sseDot}`}
            />
            <span className="hidden xl:inline">
              {sseStatus === "connected"
                ? t("center.hubConsole.onlineBadge")
                : t(`center.sse.${sseStatus}`)}
            </span>
            <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">
              #{lastEventSeq}
            </span>
          </span>

          <Button
            size="icon-sm"
            variant="ghost"
            data-testid="center-refresh-btn"
            title={t("common.refresh")}
            aria-label={t("common.refresh")}
            onClick={onRefresh}
            disabled={loadingPage}
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loadingPage ? "animate-spin" : ""}`} />
          </Button>

          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button
                type="button"
                data-testid="center-auth-principal"
                className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 text-xs text-[var(--ai4j-text-primary)] transition-colors hover:border-[var(--ai4j-border-default)] hover:bg-[var(--ai4j-surface-2)] cursor-pointer"
              >
                <User className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                <span className="max-w-[96px] truncate font-medium">
                  {principal.displayName || principal.principalId}
                </span>
                <span className="hidden text-[var(--ai4j-text-muted)] lg:inline">
                  {primaryRole.label}
                </span>
                <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-60">
              <DropdownMenuLabel className="space-y-0.5 font-normal">
                <div className="text-xs font-semibold text-[var(--ai4j-text-primary)]">
                  {principal.displayName || principal.principalId}
                </div>
                <div className="font-mono text-xs text-[var(--ai4j-text-muted)]">
                  {principal.principalId} · {principal.tenantId}
                </div>
                <div className="pt-1 text-xs text-[var(--ai4j-text-dim)]">
                  {primaryRole.label} — {primaryRole.description}
                </div>
              </DropdownMenuLabel>
              <DropdownMenuSeparator />
              <DropdownMenuItem
                data-testid="center-logout-btn"
                onSelect={onLogout}
                className="text-[var(--radix-red-11)] focus:text-[var(--radix-red-11)]"
              >
                <LogOut className="h-3.5 w-3.5" />
                <span>{t("center.auth.signOutAction")}</span>
              </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        </div>
      </div>

      <Dialog open={connectOpen} onOpenChange={setConnectOpen}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("center.hubConsole.connectStudioTitle")}</DialogTitle>
            <DialogDescription>{t("center.hubConsole.connectStudioDesc")}</DialogDescription>
          </DialogHeader>
          <div className="mt-4 space-y-3">
            <div className="space-y-1.5">
              <div className="text-xs font-medium text-[var(--ai4j-text-secondary)]">
                Hub URL
              </div>
              <div className="flex items-center gap-2 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                <code className="min-w-0 flex-1 truncate font-mono text-xs text-[var(--ai4j-text-primary)]">
                  {hubOrigin}
                </code>
                <Button
                  size="sm"
                  variant="ghost"
                  className="h-6 px-2 text-xs"
                  onClick={() => void copyValue("url", hubOrigin)}
                >
                  {copiedField === "url" ? (
                    <Check className="h-3 w-3 text-[var(--radix-green-11)]" />
                  ) : (
                    <Copy className="h-3 w-3" />
                  )}
                  <span>{copiedField === "url" ? t("common.copied") : t("common.copy")}</span>
                </Button>
              </div>
            </div>

            {activeScope && (
              <div className="space-y-1.5">
                <div className="text-xs font-medium text-[var(--ai4j-text-secondary)]">
                  {t("center.hubConsole.projectIdLabel")}
                </div>
                <div className="flex items-center gap-2 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                  <code className="min-w-0 flex-1 truncate font-mono text-xs text-[var(--ai4j-text-primary)]">
                    {activeScope}
                  </code>
                  <Button
                    size="sm"
                    variant="ghost"
                    className="h-6 px-2 text-xs"
                    onClick={() => void copyValue("project", activeScope)}
                  >
                    {copiedField === "project" ? (
                      <Check className="h-3 w-3 text-[var(--radix-green-11)]" />
                    ) : (
                      <Copy className="h-3 w-3" />
                    )}
                    <span>{copiedField === "project" ? t("common.copied") : t("common.copy")}</span>
                  </Button>
                </div>
              </div>
            )}
          </div>
        </DialogContent>
      </Dialog>
    </>
  )
}
