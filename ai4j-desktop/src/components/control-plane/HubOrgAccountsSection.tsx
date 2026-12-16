import { UserPlus } from "lucide-react"
import type { FormEvent } from "react"
import { useTranslation } from "react-i18next"
import type { HubAdminAccountsResponse } from "@/api/centerTypes"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { getTenantRoleMeta, TENANT_ROLE_ORDER } from "@/components/control-plane/hubRoleMeta"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SelectMenu } from "@/components/ui/select-menu"

export interface NewAccountDraft {
  username: string
  displayName: string
  email: string
  password: string
  role: string
}

export interface HubOrgAccountsSectionProps {
  accountsData: HubAdminAccountsResponse | null
  busy: string | null
  newAcc: NewAccountDraft
  grantForm: { principalId: string; role: string }
  onNewAccChange: (updater: (prev: NewAccountDraft) => NewAccountDraft) => void
  onGrantFormChange: (updater: (prev: { principalId: string; role: string }) => { principalId: string; role: string }) => void
  onCreateAccount: (e?: FormEvent) => void
  onGrantRole: () => void
  onRevokeRole: (principalId: string, role: string) => void
}

export function HubOrgAccountsSection({
  accountsData,
  busy,
  newAcc,
  grantForm,
  onNewAccChange,
  onGrantFormChange,
  onCreateAccount,
  onGrantRole,
  onRevokeRole,
}: HubOrgAccountsSectionProps) {
  const { t } = useTranslation()
  const roleMenuOptions = TENANT_ROLE_ORDER.map((code) => {
    const meta = getTenantRoleMeta(code, t)
    return { value: code, label: meta.label, hint: code }
  })

  return (
    <div className="space-y-6">
      <form onSubmit={onCreateAccount} className={`${CP_CARD_CLASS} space-y-4 p-5`}>
        <div className="space-y-0.5">
          <div className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
            <UserPlus className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
            <span>{t("center.hubConsole.addAccountTitle")}</span>
          </div>
          <p className="text-xs text-[var(--ai4j-text-muted)]">{t("center.hubConsole.addAccountDesc")}</p>
        </div>

        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.auth.fields.username")}
            </label>
            <Input
              data-testid="hub-new-account-username"
              value={newAcc.username}
              onChange={(e) => onNewAccChange((a) => ({ ...a, username: e.target.value }))}
              placeholder="alice"
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.displayNameLabel")}
            </label>
            <Input
              value={newAcc.displayName}
              onChange={(e) => onNewAccChange((a) => ({ ...a, displayName: e.target.value }))}
              placeholder={t("center.hubConsole.displayNamePlaceholder")}
              className="h-9 text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.emailLabel")}
            </label>
            <Input
              value={newAcc.email}
              onChange={(e) => onNewAccChange((a) => ({ ...a, email: e.target.value }))}
              placeholder={t("center.hubConsole.emailPlaceholder")}
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.passwordLabel")}
            </label>
            <Input
              data-testid="hub-new-account-password"
              type="password"
              value={newAcc.password}
              onChange={(e) => onNewAccChange((a) => ({ ...a, password: e.target.value }))}
              placeholder={t("center.hubConsole.passwordMinPlaceholder")}
              className="h-9 font-mono text-xs"
            />
          </div>
        </div>

        <div className="space-y-2">
          <div className="text-xs font-medium text-[var(--ai4j-text-secondary)]">
            {t("center.hubConsole.roleSelectLabel")}
          </div>
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            {TENANT_ROLE_ORDER.map((code) => {
              const meta = getTenantRoleMeta(code, t)
              const selected = newAcc.role === code
              return (
                <button
                  key={code}
                  type="button"
                  onClick={() => onNewAccChange((a) => ({ ...a, role: code }))}
                  className={`flex flex-col items-start gap-1 rounded-xl border p-3 text-left transition-colors cursor-pointer ${
                    selected
                      ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]/50"
                      : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 hover:border-[var(--ai4j-border-default)]"
                  }`}
                >
                  <div className="flex w-full items-center justify-between gap-2">
                    <span className="text-xs font-semibold text-[var(--ai4j-text-primary)]">{meta.label}</span>
                  </div>
                  <span className="text-xs leading-relaxed text-[var(--ai4j-text-muted)]">{meta.description}</span>
                </button>
              )
            })}
          </div>
        </div>

        <div className="flex justify-end">
          <Button
            type="submit"
            size="sm"
            variant="primary"
            data-testid="hub-create-account-submit"
            disabled={busy === "create-account" || !newAcc.username.trim() || newAcc.password.length < 8}
          >
            {t("common.save")}
          </Button>
        </div>
      </form>

      <div className={`${CP_CARD_CLASS} overflow-hidden`}>
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-5 py-3">
          <span className="text-sm font-semibold text-[var(--ai4j-text-primary)]">
            {t("center.hubConsole.managedAccountsTitle")}
          </span>
          <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
            {(accountsData?.accounts ?? []).length}
          </span>
        </div>
        <div className="divide-y divide-[var(--ai4j-border-subtle)]">
          {(accountsData?.accounts ?? []).length === 0 ? (
            <div className="px-5 py-4 text-xs text-[var(--ai4j-text-muted)]">
              {t("center.hubConsole.noAccountsYet")}
            </div>
          ) : (accountsData?.accounts ?? []).map((acc) => (
            <div
              key={acc.principalId}
              data-testid={`hub-account-row-${acc.principalId}`}
              className="flex flex-wrap items-center justify-between gap-3 px-5 py-3 text-xs"
            >
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-medium text-[var(--ai4j-text-primary)]">
                  {acc.displayName || acc.username}
                </span>
                <span className="font-mono text-[var(--ai4j-text-muted)]">{acc.username}</span>
                {acc.email && <span className="font-mono text-[var(--ai4j-text-dim)]">{acc.email}</span>}
                {acc.root && <Badge variant="amber">{t("center.hubConsole.tempRootBadge")}</Badge>}
              </div>
              <div className="flex flex-wrap items-center gap-1.5">
                {acc.roles.map((r) => {
                  const meta = getTenantRoleMeta(r, t)
                  return (
                    <Badge key={r} variant={meta.variant} title={meta.description || meta.code}>
                      {meta.label}
                    </Badge>
                  )
                })}
              </div>
            </div>
          ))}
        </div>
      </div>

      <div className={`${CP_CARD_CLASS} space-y-4 p-5`}>
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="space-y-0.5">
            <div className="text-sm font-semibold text-[var(--ai4j-text-primary)]">
              {t("center.hubConsole.roleBindingsTitle")}
            </div>
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("center.hubConsole.roleBindingsDesc")}</p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Input
              value={grantForm.principalId}
              onChange={(e) => onGrantFormChange((f) => ({ ...f, principalId: e.target.value }))}
              placeholder={t("center.hubConsole.principalIdPlaceholder")}
              className="h-8 w-48 font-mono text-xs"
            />
            <SelectMenu
              value={grantForm.role}
              onValueChange={(role) => onGrantFormChange((f) => ({ ...f, role }))}
              options={roleMenuOptions}
              className="w-40"
              contentClassName="w-60"
            />
            <Button
              size="sm"
              variant="outline"
              disabled={busy === "grant-role" || !grantForm.principalId.trim()}
              onClick={onGrantRole}
            >
              {t("center.hubConsole.grantRoleAction")}
            </Button>
          </div>
        </div>

        {(accountsData?.tenantRoles ?? []).length > 0 && (
          <div className="divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
            {(accountsData?.tenantRoles ?? []).map((b) => {
              const meta = getTenantRoleMeta(b.role, t)
              return (
                <div key={`${b.principalId}:${b.role}`} className="flex items-center justify-between gap-3 py-2.5 text-xs">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-mono text-[var(--ai4j-text-primary)]">{b.principalId}</span>
                    <Badge variant={meta.variant} title={meta.description || meta.code}>
                      {meta.label}
                    </Badge>
                    {meta.description && (
                      <span className="hidden text-[var(--ai4j-text-dim)] md:inline">{meta.description}</span>
                    )}
                  </div>
                  <Button
                    size="sm"
                    variant="ghost"
                    disabled={busy === `revoke:${b.principalId}:${b.role}`}
                    onClick={() => onRevokeRole(b.principalId, b.role)}
                  >
                    {t("center.hubConsole.revokeRoleAction")}
                  </Button>
                </div>
              )
            })}
          </div>
        )}
      </div>
    </div>
  )
}
