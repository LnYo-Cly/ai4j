import { AlertTriangle, CheckCircle2, KeyRound, Loader2, RefreshCw, ShieldAlert, ShieldOff, UserPlus, Users } from "lucide-react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterClient } from "@/api/centerClient"
import {
  CenterApiError,
  type ProjectInviteIssueResponse,
  type ProjectMemberRecord,
  type ProjectMemberRevokeResponse,
  type ProjectMemberRole,
} from "@/api/centerTypes"
import { CopyActionButton, useClipboardCopy } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { getProjectRoleMeta } from "@/components/control-plane/hubRoleMeta"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import {
  type CenterScopedBodyCache,
  type ProjectScopeTuple,
  purgeScopeOnAuthFailure,
} from "@/lib/centerIsolation"

const MEMBER_ROLES: readonly ProjectMemberRole[] = [
  "ADMIN",
  "PROJECT_LEAD",
  "REVIEWER",
  "MEMBER",
] as const

const STATUS_VARIANT = {
  ACTIVE: "emerald",
  PENDING_APPROVAL: "amber",
  REVOKED: "rose",
} as const

export interface ProjectMemberPanelProps {
  client: Pick<
    HarnessCenterClient,
    | "createProjectInvite"
    | "acceptProjectInvite"
    | "listProjectMembers"
    | "approveProjectMember"
    | "changeProjectMemberRole"
    | "revokeProjectMember"
  >
  projectId: string
  activeScope: ProjectScopeTuple
  bodyCache: CenterScopedBodyCache
  initialMembers?: ProjectMemberRecord[]
  onProjectIdChange?: (projectId: string) => void
  onAccessRevoked?: (info: { code: string; message: string; purgedCount: number; status?: number; projectId?: string }) => void
  onToast: (msg: string) => void
}

export function ProjectMemberPanel({
  client,
  projectId,
  activeScope,
  bodyCache,
  initialMembers,
  onProjectIdChange,
  onAccessRevoked,
  onToast,
}: ProjectMemberPanelProps) {
  const { t } = useTranslation()
  const [activeProject, setActiveProject] = useState(() => (projectId || "").trim() || "default")
  const [members, setMembers] = useState<ProjectMemberRecord[]>(initialMembers ?? [])
  const [privateIsolated, setPrivateIsolated] = useState(true)
  const [loading, setLoading] = useState(false)
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [inviteRole, setInviteRole] = useState<ProjectMemberRole>("MEMBER")
  const [inviteTtl, setInviteTtl] = useState("60")
  const [targetPrincipal, setTargetPrincipal] = useState("")
  const [requiresApproval, setRequiresApproval] = useState(true)
  const [issuedInvite, setIssuedInvite] = useState<ProjectInviteIssueResponse | null>(null)
  const [acceptToken, setAcceptToken] = useState("")
  const [acceptError, setAcceptError] = useState<{ code: string; message: string; hint?: string } | null>(null)
  const [revokeTarget, setRevokeTarget] = useState<ProjectMemberRecord | null>(null)
  const [revokeReason, setRevokeReason] = useState("")
  const [latestRevoke, setLatestRevoke] = useState<ProjectMemberRevokeResponse | null>(null)
  const [revokedNotice, setRevokedNotice] = useState<{ code: string; message: string; purgedCount: number } | null>(null)
  const acceptInputRef = useRef<HTMLInputElement | null>(null)
  const lastNotifiedProjectRef = useRef<string | null>(null)
  const prevExternalProjectRef = useRef(projectId)
  const didAutoLoadRef = useRef(false)
  const { copiedKey, copy } = useClipboardCopy(onToast, t("common.copied"))

  const handleFailure = useCallback(
    (err: unknown, pidOverride?: string) => {
      const pid = (pidOverride ?? activeProject).trim() || activeScope.projectId
      const effectiveScope: ProjectScopeTuple = { ...activeScope, projectId: pid }
      const purge = purgeScopeOnAuthFailure(bodyCache, effectiveScope, err)
      if (purge.purged) {
        const info = {
          code: purge.errorCode || "MEMBER_NOT_ACTIVE",
          message: err instanceof Error ? err.message : String(err),
          purgedCount: purge.purgedCount,
          status: err instanceof CenterApiError ? err.status : 403,
          projectId: pid ?? undefined,
        }
        setMembers([])
        setIssuedInvite(null)
        setRevokedNotice(info)
        onAccessRevoked?.(info)
        return true
      }
      return false
    },
    [activeProject, activeScope, bodyCache, onAccessRevoked],
  )

  const refreshMembers = useCallback(
    async (pidOverride?: string) => {
      const pid = (pidOverride ?? activeProject).trim()
      if (!pid) return
      setLoading(true)
      try {
        const res = await client.listProjectMembers(pid)
        setMembers(res.members ?? [])
        setPrivateIsolated(res.privateSessionsIsolated !== false)
        setRevokedNotice(null)
        bodyCache.set({ ...activeScope, projectId: pid }, "members", res.members ?? [])
      } catch (err) {
        if (!handleFailure(err, pid)) {
          onToast(err instanceof Error ? err.message : String(err))
        }
      } finally {
        setLoading(false)
      }
    },
    [activeProject, activeScope, bodyCache, client, handleFailure, onToast],
  )

  useEffect(() => {
    if (lastNotifiedProjectRef.current === projectId) {
      lastNotifiedProjectRef.current = null
      prevExternalProjectRef.current = projectId
      return
    }
    if (projectId !== prevExternalProjectRef.current) {
      prevExternalProjectRef.current = projectId
      setActiveProject(projectId)
      if (!initialMembers && projectId.trim()) {
        void refreshMembers(projectId)
      }
    }
  }, [initialMembers, projectId, refreshMembers])

  useEffect(() => {
    if (didAutoLoadRef.current || initialMembers) return
    didAutoLoadRef.current = true
    const pid = activeProject.trim()
    if (pid) void refreshMembers(pid)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const handleCreateInvite = async () => {
    const pid = activeProject.trim()
    if (!pid || busyKey) return
    setBusyKey("create-invite")
    try {
      const mins = Number(inviteTtl)
      const res = await client.createProjectInvite(pid, {
        role: inviteRole,
        ttlSeconds: Number.isFinite(mins) && mins > 0 ? Math.round(mins * 60) : 3600,
        targetPrincipalId: targetPrincipal.trim() || undefined,
        requiresApproval,
      })
      setIssuedInvite(res)
      setTargetPrincipal("")
      onToast(t("centerW08.members.inviteCreatedToast"))
    } catch (err) {
      if (!handleFailure(err)) onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyKey(null)
    }
  }

  const handleAcceptInvite = async () => {
    const token = acceptToken.trim()
    if (!token || busyKey) return
    setBusyKey("accept-invite")
    setAcceptError(null)
    try {
      const res = await client.acceptProjectInvite(token)
      setAcceptToken("")
      onToast(t("centerW08.members.acceptedToast", { project: res.projectId, status: res.status }))
      await refreshMembers(res.projectId)
    } catch (err) {
      if (err instanceof CenterApiError && (err.errorCode === "INVITE_EXPIRED" || err.errorCode === "INVITE_USED" || err.errorCode === "INVITE_PRINCIPAL_MISMATCH")) {
        setAcceptError({ code: err.errorCode, message: err.message, hint: err.reinviteHint })
      } else if (!handleFailure(err)) {
        setAcceptError({ code: "ACCEPT_FAILED", message: err instanceof Error ? err.message : String(err) })
      }
    } finally {
      setBusyKey(null)
    }
  }

  const handleApprove = async (principalId: string) => {
    const pid = activeProject.trim()
    if (!pid || busyKey) return
    setBusyKey(`approve:${principalId}`)
    try {
      const res = await client.approveProjectMember(pid, principalId)
      setMembers((prev) => prev.map((m) => (m.principalId === principalId ? res.member : m)))
      onToast(t("centerW08.members.approvedToast", { principal: principalId }))
    } catch (err) {
      if (!handleFailure(err)) onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyKey(null)
    }
  }

  const handleRoleChange = async (principalId: string, role: ProjectMemberRole) => {
    const pid = activeProject.trim()
    if (!pid || busyKey) return
    setBusyKey(`role:${principalId}`)
    try {
      const res = await client.changeProjectMemberRole(pid, principalId, { role })
      setMembers((prev) => prev.map((m) => (m.principalId === principalId ? res.member : m)))
      onToast(t("centerW08.members.roleChangedToast", { principal: principalId, role }))
    } catch (err) {
      if (!handleFailure(err)) onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyKey(null)
    }
  }

  const handleConfirmRevoke = async () => {
    const pid = activeProject.trim()
    if (!pid || !revokeTarget || busyKey) return
    const targetId = revokeTarget.principalId
    setBusyKey(`revoke:${targetId}`)
    try {
      const res = await client.revokeProjectMember(pid, targetId, { reason: revokeReason.trim() || undefined })
      setMembers((prev) => prev.map((m) => (m.principalId === targetId ? res.member : m)))
      setLatestRevoke(res)
      setRevokeTarget(null)
      setRevokeReason("")
      onToast(t("centerW08.members.revokedToast", { principal: targetId }))
    } catch (err) {
      if (!handleFailure(err)) onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyKey(null)
    }
  }

  const selectedInviteRoleMeta = getProjectRoleMeta(inviteRole, t)

  return (
    <div data-testid="project-member-panel" className="min-h-0 flex-1 overflow-y-auto p-5">
      <div className="mx-auto flex w-full max-w-5xl flex-col gap-5">
      <div className="flex flex-wrap items-center justify-between gap-3 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-3 text-xs text-[var(--ai4j-text-secondary)]">
        <div className="flex items-center gap-2">
          <Users className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" aria-hidden="true" />
          <span>{t("centerW08.members.separationNotice")}</span>
        </div>
        <div className="flex items-center gap-1.5">
          <Input
            aria-label={t("centerW08.members.projectIdLabel")}
            data-testid="project-member-project-input"
            value={activeProject}
            onChange={(e) => {
              const nextVal = e.target.value
              lastNotifiedProjectRef.current = nextVal
              setActiveProject(nextVal)
              onProjectIdChange?.(nextVal)
            }}
            onKeyDown={(e) => {
              if (e.key === "Enter" && activeProject.trim()) void refreshMembers()
            }}
            className="h-8 w-40 bg-[var(--ai4j-surface-elevated)] font-mono text-xs"
          />
          <Button size="sm" variant="ghost" data-testid="project-member-refresh" disabled={loading || !activeProject.trim()} onClick={() => void refreshMembers()}>
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} aria-hidden="true" />
            <span>{t("centerW08.members.loadBtn")}</span>
          </Button>
        </div>
      </div>

      {revokedNotice ? (
        <div
          role="alert"
          data-testid="project-member-revoked-notice"
          className="rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-4 text-[12px] text-[var(--ai4j-danger)]"
        >
          <div className="flex items-center gap-2 font-semibold">
            <ShieldAlert className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{t("centerW08.members.revokedAccessTitle")}</span>
            <Badge variant="rose" className="font-mono">{revokedNotice.code}</Badge>
          </div>
          <p className="mt-1.5 leading-relaxed">
            {t("centerW08.members.revokedAccessBody", { count: revokedNotice.purgedCount })}
          </p>
        </div>
      ) : (
        <>
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            <section className={`${CP_CARD_CLASS} flex flex-col gap-3 p-4`}>
              <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
                <UserPlus className="h-4 w-4 text-[var(--ai4j-text-muted)]" aria-hidden="true" />
                <span>{t("centerW08.members.inviteTitle")}</span>
              </div>
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                <div className="space-y-1">
                  <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerW08.members.roleLabel")}</label>
                  <select aria-label={t("centerW08.members.roleLabel")} data-testid="project-member-invite-role" value={inviteRole} onChange={(e) => setInviteRole(e.target.value as ProjectMemberRole)} className="h-8 w-full rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-xs text-[var(--ai4j-text-primary)]">
                    {MEMBER_ROLES.map((r) => (<option key={r} value={r}>{getProjectRoleMeta(r, t).label}</option>))}
                  </select>
                </div>
                <div className="space-y-1">
                  <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerW08.members.ttlLabel")}</label>
                  <Input type="number" min={1} max={10080} aria-label={t("centerW08.members.ttlLabel")} value={inviteTtl} onChange={(e) => setInviteTtl(e.target.value)} className="h-8 w-full font-mono text-xs tabular-nums" />
                </div>
                <div className="space-y-1">
                  <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">{t("centerW08.members.targetPrincipalPlaceholder")}</label>
                  <Input value={targetPrincipal} onChange={(e) => setTargetPrincipal(e.target.value)} placeholder={t("centerW08.members.targetPrincipalPlaceholder")} className="h-8 w-full font-mono text-xs" />
                </div>
              </div>
              {selectedInviteRoleMeta.description && (
                <p className="text-xs leading-relaxed text-[var(--ai4j-text-muted)]">
                  {selectedInviteRoleMeta.label}：{selectedInviteRoleMeta.description}
                </p>
              )}
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="inline-flex items-center gap-2 text-xs text-[var(--ai4j-text-secondary)]">
                  <Switch size="sm" checked={requiresApproval} onCheckedChange={setRequiresApproval} aria-label={t("centerW08.members.requiresApproval")} />
                  <span>{t("centerW08.members.requiresApproval")}</span>
                </div>
                <Button size="sm" variant="primary" data-testid="project-member-create-invite" disabled={!activeProject.trim() || busyKey === "create-invite"} onClick={() => void handleCreateInvite()}>
                  <KeyRound className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{busyKey === "create-invite" ? t("centerW08.members.creatingInvite") : t("centerW08.members.createInviteBtn")}</span>
                </Button>
              </div>
              {issuedInvite && (
                <div
                  data-testid="project-member-issued-token"
                  className="flex flex-col gap-1.5 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] p-3 text-[12px] text-[var(--ai4j-warning)]"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-mono font-medium">{issuedInvite.invite.inviteId}</span>
                    <CopyActionButton
                      copied={copiedKey === "member-invite"}
                      label={t("common.copy")}
                      copiedLabel={t("common.copied")}
                      onClick={() => void copy("member-invite", issuedInvite.token)}
                    />
                  </div>
                  <div className="select-all break-all rounded-[var(--ai4j-radius-xs)] bg-[var(--ai4j-surface-elevated)] px-2 py-1 font-mono text-[var(--ai4j-text-primary)]">
                    {issuedInvite.token}
                  </div>
                  <span>{t("centerW08.members.oneTimeTokenNote")}</span>
                </div>
              )}
            </section>

            <section className={`${CP_CARD_CLASS} flex flex-col gap-3 p-4`}>
              <div className="flex items-center gap-2 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                <CheckCircle2 className="h-4 w-4 text-[var(--ai4j-text-muted)]" aria-hidden="true" />
                <span>{t("centerW08.members.acceptTitle")}</span>
              </div>
              <div className="flex items-center gap-2">
                <Input
                  ref={acceptInputRef}
                  data-testid="project-member-accept-token"
                  value={acceptToken}
                  onChange={(e) => setAcceptToken(e.target.value)}
                  placeholder={t("centerW08.members.acceptTokenPlaceholder")}
                  className="h-8 flex-1 font-mono text-[12px]"
                />
                <Button
                  size="sm"
                  variant="outline"
                  data-testid="project-member-accept-submit"
                  disabled={!acceptToken.trim() || busyKey === "accept-invite"}
                  onClick={() => void handleAcceptInvite()}
                >
                  <span>{busyKey === "accept-invite" ? t("centerW08.members.accepting") : t("centerW08.members.acceptBtn")}</span>
                </Button>
              </div>
              {acceptError && (
                <div
                  role="alert"
                  data-testid="project-member-accept-error"
                  className="flex flex-col gap-1.5 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-3 text-[12px] text-[var(--ai4j-danger)]"
                >
                  <div className="flex items-center justify-between gap-2 font-semibold">
                    <span className="inline-flex items-center gap-1.5">
                      <AlertTriangle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                      <span>{acceptError.code === "INVITE_EXPIRED" ? t("centerW08.members.inviteExpiredTitle") : acceptError.code}</span>
                    </span>
                    <Button
                      size="sm"
                      variant="outline"
                      data-testid="project-member-retry-token"
                      onClick={() => {
                        setAcceptToken("")
                        setAcceptError(null)
                        acceptInputRef.current?.focus()
                      }}
                    >
                      {t("centerW08.members.inviteRetryBtn")}
                    </Button>
                  </div>
                  <span>{acceptError.hint || acceptError.message}</span>
                </div>
              )}
            </section>
          </div>

          {latestRevoke && (
            <section
              data-testid="project-member-handoff-summary"
              className="rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] p-4 text-[12px] text-[var(--ai4j-warning)]"
            >
              <div className="flex flex-wrap items-center justify-between gap-2 font-semibold">
                <span>{t("centerW08.members.handoffTitle")}</span>
                <Badge variant="amber" className="tabular-nums">
                  {t("centerW08.members.handoffActiveCount", { count: latestRevoke.activeTaskCount })}
                </Badge>
              </div>
              {latestRevoke.handoffSummary && <p className="mt-1">{latestRevoke.handoffSummary}</p>}
              {latestRevoke.blockedDeviceIds.length > 0 && (
                <div className="mt-1 font-mono">
                  {t("centerW08.members.handoffBlockedDevices", { devices: latestRevoke.blockedDeviceIds.join(", ") })}
                </div>
              )}
              {latestRevoke.handoffExports.length === 0 ? (
                <div className="mt-2 text-[var(--ai4j-text-muted)]">{t("centerW08.members.handoffEmpty")}</div>
              ) : (
                <div className="mt-2 flex flex-col gap-1.5">
                  {latestRevoke.handoffExports.map((exp) => (
                    <div
                      key={exp.exportId}
                      data-testid={`orphan-handoff-${exp.exportId}`}
                      className="flex flex-wrap items-center justify-between gap-2 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1.5 font-mono text-[var(--ai4j-text-primary)]"
                    >
                      <span>{exp.taskId || exp.executionId || exp.exportId}</span>
                      <span className="text-[var(--ai4j-text-muted)]">{exp.previousNodeId || exp.previousWorkerId || "-"}</span>
                      <Badge variant="amber">{exp.status}</Badge>
                    </div>
                  ))}
                </div>
              )}
            </section>
          )}

          <section className={`${CP_CARD_CLASS} overflow-hidden`}>
            <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
              <div className="flex items-center gap-2 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                <span>{t("centerW08.members.listTitle")}</span>
                <span className="font-mono text-[12px] font-normal tabular-nums text-[var(--ai4j-text-muted)]">{members.length}</span>
              </div>
              {privateIsolated && <Badge variant="outline">{t("centerW08.members.privateIsolatedBadge")}</Badge>}
            </div>

            {members.length === 0 ? (
              <div className="p-6 text-center text-[12px] text-[var(--ai4j-text-muted)]">{t("centerW08.members.empty")}</div>
            ) : (
              <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                {members.map((member) => {
                  const status = (member.status || "").toUpperCase()
                  const badgeVar = STATUS_VARIANT[status as keyof typeof STATUS_VARIANT] ?? "default"
                  return (
                    <div
                      key={member.principalId}
                      data-testid={`project-member-row-${member.principalId}`}
                      className="flex flex-wrap items-center justify-between gap-3 px-4 py-3 text-[12px]"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="flex flex-wrap items-center gap-2">
                          <span className="font-medium text-[var(--ai4j-text-primary)]">{member.displayName || member.principalId}</span>
                          <span className="font-mono text-[var(--ai4j-text-muted)]">{member.principalId}</span>
                          <Badge variant={badgeVar}>{status}</Badge>
                          {(member.boundDeviceIds?.length ?? 0) > 0 && (
                            <Badge variant="outline" className="tabular-nums">
                              {t("centerW08.members.boundDevices", { count: member.boundDeviceIds!.length })}
                            </Badge>
                          )}
                        </div>
                      </div>
                      <div className="flex shrink-0 flex-wrap items-center gap-2">
                        <select
                          aria-label={`${member.principalId} ${t("centerW08.members.roleLabel")}`}
                          data-testid={`project-member-role-${member.principalId}`}
                          value={member.role}
                          title={getProjectRoleMeta(member.role, t).description}
                          disabled={status === "REVOKED" || busyKey === `role:${member.principalId}`}
                          onChange={(e) => void handleRoleChange(member.principalId, e.target.value as ProjectMemberRole)}
                          className="h-7 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 text-xs text-[var(--ai4j-text-primary)]"
                        >
                          {MEMBER_ROLES.map((r) => (
                            <option key={r} value={r}>{getProjectRoleMeta(r, t).label}</option>
                          ))}
                        </select>
                        {status === "PENDING_APPROVAL" && (
                          <Button
                            size="sm"
                            variant="outline"
                            data-testid={`project-member-approve-${member.principalId}`}
                            disabled={busyKey === `approve:${member.principalId}`}
                            onClick={() => void handleApprove(member.principalId)}
                          >
                            <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
                            <span>{t("centerW08.members.approveBtn")}</span>
                          </Button>
                        )}
                        {status !== "REVOKED" && (
                          <Button
                            size="sm"
                            variant="destructive"
                            data-testid={`project-member-revoke-${member.principalId}`}
                            disabled={Boolean(busyKey)}
                            onClick={() => {
                              setRevokeTarget(member)
                              setRevokeReason("")
                            }}
                          >
                            <ShieldOff className="h-3.5 w-3.5" aria-hidden="true" />
                            <span>{t("centerW08.members.revokeBtn")}</span>
                          </Button>
                        )}
                      </div>
                    </div>
                  )
                })}
              </div>
            )}
          </section>
        </>
      )}

      <Dialog open={revokeTarget !== null} onOpenChange={(o) => { if (!o && !busyKey) setRevokeTarget(null) }}>
        <DialogContent data-testid="project-member-revoke-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("centerW08.members.revokeDialogTitle")}</DialogTitle>
            <DialogDescription>{t("centerW08.members.revokeDialogDesc", { principal: revokeTarget?.principalId ?? "" })}</DialogDescription>
          </DialogHeader>
          <div className="mt-3">
            <Input data-testid="project-member-revoke-reason" value={revokeReason} onChange={(e) => setRevokeReason(e.target.value)} placeholder={t("centerW08.members.revokeReasonPlaceholder")} className="h-8 text-xs" />
          </div>
          <DialogFooter>
            <Button size="sm" variant="outline" disabled={Boolean(busyKey)} onClick={() => setRevokeTarget(null)}>{t("common.cancel")}</Button>
            <Button size="sm" variant="destructive" data-testid="project-member-revoke-confirm" disabled={Boolean(busyKey)} className="bg-[var(--radix-red-solid)] text-white hover:bg-[var(--radix-red-solid-hover)]" onClick={() => void handleConfirmRevoke()}>
              {busyKey?.startsWith("revoke:") && <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />}
              <span>{busyKey?.startsWith("revoke:") ? t("centerW08.members.revoking") : t("centerW08.members.confirmRevokeBtn")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
      </div>
    </div>
  )
}
