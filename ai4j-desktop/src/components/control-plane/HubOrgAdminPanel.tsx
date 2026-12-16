import { CheckCircle2, KeyRound, Plug, RefreshCw, ShieldAlert, Trash2, UserPlus, Users } from "lucide-react"
import { useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterClient } from "@/api/centerClient"
import type {
  HubAdminAccountsResponse, HubAuthAdminConfig, HubBootstrapStatus, HubExternalPluginsResponse,
} from "@/api/centerTypes"
import { AlertBanner, SelectBox } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import type { HubOrgSection } from "@/components/control-plane/HubProjectSidebar"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export interface HubOrgAdminPanelProps {
  client: HarnessCenterClient
  section: HubOrgSection
  currentPrincipalId: string
  bootstrapStatus: HubBootstrapStatus | null
  initialAccounts?: HubAdminAccountsResponse | null
  initialAuthConfig?: HubAuthAdminConfig | null
  initialPlugins?: HubExternalPluginsResponse | null
  onBootstrapStatusChange?: (status: HubBootstrapStatus) => void
  onRefreshAuth?: () => Promise<void> | void
  onRootDeletedSelf?: () => Promise<void> | void
  onToast: (msg: string) => void
}

const TENANT_ROLES = ["TENANT_ADMIN", "WORK_OWNER", "MEMBER", "OBSERVER"] as const

export function HubOrgAdminPanel({
  client, section, currentPrincipalId, bootstrapStatus,
  initialAccounts = null, initialAuthConfig = null, initialPlugins = null,
  onBootstrapStatusChange, onRefreshAuth, onRootDeletedSelf, onToast,
}: HubOrgAdminPanelProps) {
  const { t } = useTranslation()
  const [loading, setLoading] = useState(false)
  const [busy, setBusy] = useState<string | null>(null)
  const [accountsData, setAccountsData] = useState<HubAdminAccountsResponse | null>(initialAccounts)
  const [authConfig, setAuthConfig] = useState<HubAuthAdminConfig | null>(initialAuthConfig)
  const [pluginsData, setPluginsData] = useState<HubExternalPluginsResponse | null>(initialPlugins)

  // Account creation draft
  const [newAcc, setNewAcc] = useState({ username: "", displayName: "", email: "", password: "", role: "MEMBER" })
  const [grantForm, setGrantForm] = useState({ principalId: "", role: "TENANT_ADMIN" })

  // SSO write-only secret inputs & CSV inputs
  const [oidcSecretInput, setOidcSecretInput] = useState("")
  const [proxySecretInput, setProxySecretInput] = useState("")
  const [oidcGroupsCsv, setOidcGroupsCsv] = useState((initialAuthConfig?.oidcAdminGroups ?? []).join(", "))
  const [proxyGroupsCsv, setProxyGroupsCsv] = useState((initialAuthConfig?.proxyAdminGroups ?? []).join(", "))
  const [bootstrapEmailsCsv, setBootstrapEmailsCsv] = useState((initialAuthConfig?.bootstrapAdminEmails ?? []).join(", "))

  const loadSection = useCallback(async () => {
    setLoading(true)
    try {
      if (section === "accounts") {
        const res = await client.listAdminAccounts()
        setAccountsData(res)
        onBootstrapStatusChange?.(res)
      } else if (section === "sso") {
        const cfg = await client.getAuthAdminConfig()
        setAuthConfig(cfg)
        setOidcGroupsCsv((cfg.oidcAdminGroups ?? []).join(", "))
        setProxyGroupsCsv((cfg.proxyAdminGroups ?? []).join(", "))
        setBootstrapEmailsCsv((cfg.bootstrapAdminEmails ?? []).join(", "))
      } else {
        setPluginsData(await client.listAuthPlugins())
      }
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setLoading(false)
    }
  }, [client, onBootstrapStatusChange, onToast, section])

  useEffect(() => {
    if (section === "accounts" && initialAccounts) return
    if (section === "sso" && initialAuthConfig) return
    if (section === "plugins" && initialPlugins) return
    void loadSection()
  }, [initialAccounts, initialAuthConfig, initialPlugins, loadSection, section])

  const effectiveBoot = accountsData ?? bootstrapStatus

  const runBusy = async (key: string, fn: () => Promise<void>) => {
    setBusy(key)
    try {
      await fn()
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusy(null)
    }
  }

  const handleCreateAccount = () => runBusy("create-account", async () => {
    await client.upsertAdminAccount({
      username: newAcc.username.trim(),
      displayName: newAcc.displayName.trim() || undefined,
      email: newAcc.email.trim() || undefined,
      password: newAcc.password,
      role: newAcc.role,
    })
    setNewAcc({ username: "", displayName: "", email: "", password: "", role: "MEMBER" })
    onToast(t("center.hubConsole.accountSavedToast"))
    await loadSection()
  })

  const handleGrantRole = () => runBusy("grant-role", async () => {
    const res = await client.grantTenantRole({ principalId: grantForm.principalId.trim(), role: grantForm.role })
    onBootstrapStatusChange?.(res)
    setGrantForm((f) => ({ ...f, principalId: "" }))
    onToast(t("center.hubConsole.roleGrantedToast", { principal: grantForm.principalId.trim(), role: grantForm.role }))
    await loadSection()
  })

  const handleRevokeRole = (principalId: string, role: string) => runBusy(`revoke:${principalId}:${role}`, async () => {
    await client.revokeTenantRole({ principalId, role })
    onToast(t("center.hubConsole.roleRevokedToast", { principal: principalId, role }))
    await loadSection()
  })

  const handleDeleteRoot = () => runBusy("delete-root", async () => {
    await client.deleteBootstrapRoot()
    onToast(t("center.hubConsole.rootDeletedToast"))
    if (currentPrincipalId === "root") {
      await onRootDeletedSelf?.()
      return
    }
    await loadSection()
  })

  const handleSaveSso = () => {
    if (!authConfig) return
    return runBusy("save-sso", async () => {
      const splitCsv = (raw: string) => raw.split(",").map((s) => s.trim()).filter(Boolean)
      const saved = await client.updateAuthAdminConfig({
        oidcEnabled: authConfig.oidcEnabled,
        oidcDisplayName: authConfig.oidcDisplayName,
        oidcIssuer: authConfig.oidcIssuer,
        oidcClientId: authConfig.oidcClientId,
        oidcClientSecret: oidcSecretInput.trim() || undefined,
        oidcAuthorizationEndpoint: authConfig.oidcAuthorizationEndpoint,
        oidcTokenEndpoint: authConfig.oidcTokenEndpoint,
        oidcJwksUri: authConfig.oidcJwksUri,
        oidcScopes: authConfig.oidcScopes,
        oidcAdminGroups: splitCsv(oidcGroupsCsv),
        proxyEnabled: authConfig.proxyEnabled,
        proxyDisplayName: authConfig.proxyDisplayName,
        proxyUserHeader: authConfig.proxyUserHeader,
        proxyEmailHeader: authConfig.proxyEmailHeader,
        proxyNameHeader: authConfig.proxyNameHeader,
        proxyGroupsHeader: authConfig.proxyGroupsHeader,
        proxyTenantHeader: authConfig.proxyTenantHeader,
        proxySharedSecret: proxySecretInput.trim() || undefined,
        proxyAdminGroups: splitCsv(proxyGroupsCsv),
        bootstrapAdminEmails: splitCsv(bootstrapEmailsCsv),
      })
      setAuthConfig(saved)
      setOidcSecretInput("")
      setProxySecretInput("")
      onToast(t("center.hubConsole.ssoSavedToast"))
      await onRefreshAuth?.()
    })
  }

  return (
    <div data-testid={`hub-org-admin-${section}`} className="min-h-0 flex-1 space-y-4 overflow-y-auto p-5">
      <div className="flex items-center justify-between gap-2">
        <h2 className="flex items-center gap-2 text-sm font-semibold text-[var(--ai4j-text-primary)]">
          {section === "accounts" ? <Users className="h-4 w-4" /> : section === "sso" ? <KeyRound className="h-4 w-4" /> : <Plug className="h-4 w-4" />}
          <span>
            {section === "accounts"
              ? t("center.hubConsole.orgAccounts")
              : section === "sso"
                ? t("center.hubConsole.orgSso")
                : t("center.hubConsole.orgPlugins")}
          </span>
        </h2>
        <Button size="sm" variant="ghost" disabled={loading} onClick={() => void loadSection()}>
          <RefreshCw className={`h-3.5 w-3.5 ${loading ? "animate-spin" : ""}`} />
          <span>{t("common.refresh")}</span>
        </Button>
      </div>

      {effectiveBoot?.rootActive && (
        <AlertBanner
          tone={effectiveBoot.canDeleteRoot ? "emerald" : "amber"}
          className="flex flex-wrap items-center justify-between gap-3"
        >
          <div className="flex items-center gap-2 text-xs">
            {effectiveBoot.canDeleteRoot ? <CheckCircle2 className="h-4 w-4 shrink-0" /> : <ShieldAlert className="h-4 w-4 shrink-0" />}
            <span>
              {effectiveBoot.canDeleteRoot
                ? t("center.hubConsole.rootReadyToDelete")
                : t("center.hubConsole.rootHandoverRequired")}
            </span>
          </div>
          <Button
            size="sm"
            variant="destructive"
            data-testid="hub-delete-root-btn"
            disabled={!effectiveBoot.canDeleteRoot || busy === "delete-root"}
            onClick={() => void handleDeleteRoot()}
          >
            <Trash2 className="h-3.5 w-3.5" />
            <span>{t("center.hubConsole.deleteRootAction")}</span>
          </Button>
        </AlertBanner>
      )}

      {section === "accounts" && (
        <div className="space-y-4">
          <div className={`${CP_CARD_CLASS} space-y-3 p-4`}>
            <div className="flex items-center gap-1.5 text-xs font-semibold text-[var(--ai4j-text-primary)]">
              <UserPlus className="h-3.5 w-3.5" />
              <span>{t("center.hubConsole.addAccountTitle")}</span>
            </div>
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-5">
              <Input data-testid="hub-new-account-username" value={newAcc.username} onChange={(e) => setNewAcc((a) => ({ ...a, username: e.target.value }))} placeholder={t("center.auth.fields.username")} className="h-8 font-mono text-xs" />
              <Input value={newAcc.displayName} onChange={(e) => setNewAcc((a) => ({ ...a, displayName: e.target.value }))} placeholder={t("center.hubConsole.displayNamePlaceholder")} className="h-8 text-xs" />
              <Input value={newAcc.email} onChange={(e) => setNewAcc((a) => ({ ...a, email: e.target.value }))} placeholder={t("center.hubConsole.emailPlaceholder")} className="h-8 font-mono text-xs" />
              <Input data-testid="hub-new-account-password" type="password" value={newAcc.password} onChange={(e) => setNewAcc((a) => ({ ...a, password: e.target.value }))} placeholder={t("center.hubConsole.passwordMinPlaceholder")} className="h-8 font-mono text-xs" />
              <div className="flex items-center gap-1.5">
                <SelectBox value={newAcc.role} onChange={(role) => setNewAcc((a) => ({ ...a, role }))} options={TENANT_ROLES.map((r) => ({ value: r, label: r }))} className="h-8 flex-1 px-2 text-xs" />
                <Button size="sm" variant="primary" data-testid="hub-create-account-submit" disabled={busy === "create-account" || !newAcc.username.trim() || newAcc.password.length < 8} onClick={() => void handleCreateAccount()}>
                  {t("common.save")}
                </Button>
              </div>
            </div>
          </div>

          <div className={`${CP_CARD_CLASS} space-y-2.5 p-4`}>
            <div className="text-xs font-semibold text-[var(--ai4j-text-primary)]">{t("center.hubConsole.managedAccountsTitle")}</div>
            <div className="divide-y divide-[var(--ai4j-border-subtle)]">
              {(accountsData?.accounts ?? []).map((acc) => (
                <div key={acc.principalId} data-testid={`hub-account-row-${acc.principalId}`} className="flex flex-wrap items-center justify-between gap-2 py-2 text-xs">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-semibold text-[var(--ai4j-text-primary)]">{acc.displayName || acc.username}</span>
                    <span className="font-mono text-[var(--ai4j-text-muted)]">{acc.username}</span>
                    {acc.email && <span className="font-mono text-[var(--ai4j-text-dim)]">{acc.email}</span>}
                    {acc.root && <Badge variant="amber">TEMP ROOT</Badge>}
                  </div>
                  <div className="flex flex-wrap items-center gap-1">
                    {acc.roles.map((r) => <Badge key={r} variant="outline">{r}</Badge>)}
                  </div>
                </div>
              ))}
            </div>
          </div>

          <div className={`${CP_CARD_CLASS} space-y-3 p-4`}>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="text-xs font-semibold text-[var(--ai4j-text-primary)]">{t("center.hubConsole.roleBindingsTitle")}</span>
              <div className="flex items-center gap-1.5">
                <Input value={grantForm.principalId} onChange={(e) => setGrantForm((f) => ({ ...f, principalId: e.target.value }))} placeholder={t("center.hubConsole.principalIdPlaceholder")} className="h-7 w-44 font-mono text-xs" />
                <SelectBox value={grantForm.role} onChange={(role) => setGrantForm((f) => ({ ...f, role }))} options={TENANT_ROLES.map((r) => ({ value: r, label: r }))} className="h-7 px-2 text-xs" />
                <Button size="sm" variant="outline" disabled={busy === "grant-role" || !grantForm.principalId.trim()} onClick={() => void handleGrantRole()}>
                  {t("center.hubConsole.grantRoleAction")}
                </Button>
              </div>
            </div>
            <div className="divide-y divide-[var(--ai4j-border-subtle)]">
              {(accountsData?.tenantRoles ?? []).map((b) => (
                <div key={`${b.principalId}:${b.role}`} className="flex items-center justify-between gap-2 py-1.5 text-xs">
                  <div className="flex items-center gap-2">
                    <span className="font-mono text-[var(--ai4j-text-primary)]">{b.principalId}</span>
                    <Badge variant={b.role === "TENANT_ADMIN" ? "blue" : "outline"}>{b.role}</Badge>
                  </div>
                  <Button size="sm" variant="ghost" disabled={busy === `revoke:${b.principalId}:${b.role}`} onClick={() => void handleRevokeRole(b.principalId, b.role)}>
                    {t("center.hubConsole.revokeRoleAction")}
                  </Button>
                </div>
              ))}
            </div>
          </div>
        </div>
      )}

      {section === "sso" && authConfig && (
        <div className="space-y-4">
          <div className={`${CP_CARD_CLASS} space-y-3 p-4`}>
            <div className="flex items-center justify-between">
              <span className="text-xs font-semibold text-[var(--ai4j-text-primary)]">OIDC PKCE (Entra ID / Okta / Keycloak / Feishu)</span>
              <label className="flex items-center gap-1.5 text-xs cursor-pointer">
                <input data-testid="hub-sso-oidc-enabled" type="checkbox" checked={authConfig.oidcEnabled} onChange={(e) => setAuthConfig((c) => c ? { ...c, oidcEnabled: e.target.checked } : c)} />
                <span>{t("center.hubConsole.enabledLabel")}</span>
              </label>
            </div>
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              <Input value={authConfig.oidcDisplayName} onChange={(e) => setAuthConfig((c) => c ? { ...c, oidcDisplayName: e.target.value } : c)} placeholder="Display Name" className="h-8 text-xs" />
              <Input value={authConfig.oidcIssuer} onChange={(e) => setAuthConfig((c) => c ? { ...c, oidcIssuer: e.target.value } : c)} placeholder="Issuer URL (https://login.microsoftonline.com/.../v2.0)" className="h-8 font-mono text-xs" />
              <Input value={authConfig.oidcClientId} onChange={(e) => setAuthConfig((c) => c ? { ...c, oidcClientId: e.target.value } : c)} placeholder="Client ID" className="h-8 font-mono text-xs" />
              <Input type="password" value={oidcSecretInput} onChange={(e) => setOidcSecretInput(e.target.value)} placeholder={authConfig.oidcClientSecretConfigured ? t("center.hubConsole.secretConfiguredPlaceholder") : "Client Secret"} className="h-8 font-mono text-xs" />
              <Input value={oidcGroupsCsv} onChange={(e) => setOidcGroupsCsv(e.target.value)} placeholder="Admin Groups (CSV)" className="h-8 font-mono text-xs" />
              <Input value={bootstrapEmailsCsv} onChange={(e) => setBootstrapEmailsCsv(e.target.value)} placeholder="Bootstrap Admin Emails / IDs (CSV)" className="h-8 font-mono text-xs" />
            </div>
          </div>

          <div className={`${CP_CARD_CLASS} space-y-3 p-4`}>
            <div className="flex items-center justify-between">
              <span className="text-xs font-semibold text-[var(--ai4j-text-primary)]">Beyond / Zero-Trust Trusted Proxy</span>
              <label className="flex items-center gap-1.5 text-xs cursor-pointer">
                <input data-testid="hub-sso-proxy-enabled" type="checkbox" checked={authConfig.proxyEnabled} onChange={(e) => setAuthConfig((c) => c ? { ...c, proxyEnabled: e.target.checked } : c)} />
                <span>{t("center.hubConsole.enabledLabel")}</span>
              </label>
            </div>
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              <Input value={authConfig.proxyDisplayName} onChange={(e) => setAuthConfig((c) => c ? { ...c, proxyDisplayName: e.target.value } : c)} placeholder="Display Name" className="h-8 text-xs" />
              <Input type="password" value={proxySecretInput} onChange={(e) => setProxySecretInput(e.target.value)} placeholder={authConfig.proxySharedSecretConfigured ? t("center.hubConsole.secretConfiguredPlaceholder") : "X-Ai4j-Proxy-Secret"} className="h-8 font-mono text-xs" />
              <Input value={authConfig.proxyUserHeader} onChange={(e) => setAuthConfig((c) => c ? { ...c, proxyUserHeader: e.target.value } : c)} placeholder="X-Forwarded-User" className="h-8 font-mono text-xs" />
              <Input value={proxyGroupsCsv} onChange={(e) => setProxyGroupsCsv(e.target.value)} placeholder="Proxy Admin Groups (CSV)" className="h-8 font-mono text-xs" />
            </div>
          </div>

          <div className="flex justify-end">
            <Button size="sm" variant="primary" data-testid="hub-sso-save-btn" disabled={busy === "save-sso"} onClick={() => void handleSaveSso()}>
              {t("center.hubConsole.saveSsoAction")}
            </Button>
          </div>
        </div>
      )}

      {section === "plugins" && (
        <div className={`${CP_CARD_CLASS} space-y-3 p-4`}>
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
            <span className="font-semibold text-[var(--ai4j-text-primary)]">{t("center.hubConsole.pluginsDirLabel")}</span>
            <code className="rounded bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[11px]">{pluginsData?.pluginsDir || "/opt/ai4j/plugins"}</code>
          </div>
          {(pluginsData?.plugins ?? []).length === 0 ? (
            <div className="rounded-lg border border-dashed border-[var(--ai4j-border-default)] p-4 text-xs text-[var(--ai4j-text-muted)]">
              {t("center.hubConsole.noPluginsLoaded")}
            </div>
          ) : (
            <div className="divide-y divide-[var(--ai4j-border-subtle)]">
              {(pluginsData?.plugins ?? []).map((p) => (
                <div key={p.id} className="flex items-center justify-between gap-2 py-2 text-xs">
                  <div>
                    <div className="font-semibold text-[var(--ai4j-text-primary)]">{p.name} <span className="font-mono text-[var(--ai4j-text-dim)]">{p.version}</span></div>
                    <div className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">{p.jar}</div>
                  </div>
                  <div className="flex items-center gap-1">
                    {p.providesAuth && <Badge variant="blue">AUTH</Badge>}
                    {p.providesDirectory && <Badge variant="outline">DIRECTORY</Badge>}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      )}
    </div>
  )
}
