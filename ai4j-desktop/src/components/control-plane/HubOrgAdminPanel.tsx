import { CheckCircle2, KeyRound, Plug, RefreshCw, ShieldAlert, Trash2, Users } from "lucide-react"
import { useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterClient } from "@/api/centerClient"
import type {
  HubAdminAccountsResponse,
  HubAuthAdminConfig,
  HubBootstrapStatus,
  HubExternalPluginsResponse,
} from "@/api/centerTypes"
import { AlertBanner } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { HubOrgAccountsSection, type NewAccountDraft } from "@/components/control-plane/HubOrgAccountsSection"
import { HubOrgSsoSection } from "@/components/control-plane/HubOrgSsoSection"
import type { HubOrgSection } from "@/components/control-plane/HubProjectSidebar"
import { getTenantRoleMeta } from "@/components/control-plane/hubRoleMeta"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"

export interface HubOrgAdminPanelProps {
  client: HarnessCenterClient
  section: HubOrgSection
  currentPrincipalId: string
  bootstrapStatus: HubBootstrapStatus | null
  hideHeader?: boolean
  refreshTick?: number
  initialAccounts?: HubAdminAccountsResponse | null
  initialAuthConfig?: HubAuthAdminConfig | null
  initialPlugins?: HubExternalPluginsResponse | null
  onBootstrapStatusChange?: (status: HubBootstrapStatus) => void
  onRefreshAuth?: () => Promise<void> | void
  onRootDeletedSelf?: () => Promise<void> | void
  onToast: (msg: string) => void
}

const EMPTY_ACCOUNT: NewAccountDraft = {
  username: "",
  displayName: "",
  email: "",
  password: "",
  role: "MEMBER",
}

export function HubOrgAdminPanel({
  client,
  section,
  currentPrincipalId,
  bootstrapStatus,
  hideHeader = false,
  refreshTick = 0,
  initialAccounts = null,
  initialAuthConfig = null,
  initialPlugins = null,
  onBootstrapStatusChange,
  onRefreshAuth,
  onRootDeletedSelf,
  onToast,
}: HubOrgAdminPanelProps) {
  const { t } = useTranslation()
  const [loading, setLoading] = useState(false)
  const [busy, setBusy] = useState<string | null>(null)
  const [accountsData, setAccountsData] = useState<HubAdminAccountsResponse | null>(initialAccounts)
  const [authConfig, setAuthConfig] = useState<HubAuthAdminConfig | null>(initialAuthConfig)
  const [pluginsData, setPluginsData] = useState<HubExternalPluginsResponse | null>(initialPlugins)
  const [newAcc, setNewAcc] = useState<NewAccountDraft>(EMPTY_ACCOUNT)
  const [grantForm, setGrantForm] = useState({ principalId: "", role: "TENANT_ADMIN" })
  const [oidcSecretInput, setOidcSecretInput] = useState("")
  const [proxySecretInput, setProxySecretInput] = useState("")
  const [oidcGroupsCsv, setOidcGroupsCsv] = useState((initialAuthConfig?.oidcAdminGroups ?? []).join(", "))
  const [proxyGroupsCsv, setProxyGroupsCsv] = useState((initialAuthConfig?.proxyAdminGroups ?? []).join(", "))
  const [bootstrapEmailsCsv, setBootstrapEmailsCsv] = useState(
    (initialAuthConfig?.bootstrapAdminEmails ?? []).join(", "),
  )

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
    if (refreshTick === 0) {
      if (section === "accounts" && initialAccounts) return
      if (section === "sso" && initialAuthConfig) return
      if (section === "plugins" && initialPlugins) return
    }
    void loadSection()
  }, [initialAccounts, initialAuthConfig, initialPlugins, loadSection, refreshTick, section])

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

  const handleCreateAccount = (e?: React.FormEvent) => {
    e?.preventDefault()
    void runBusy("create-account", async () => {
      await client.upsertAdminAccount({
        username: newAcc.username.trim(),
        displayName: newAcc.displayName.trim() || undefined,
        email: newAcc.email.trim() || undefined,
        password: newAcc.password,
        role: newAcc.role,
      })
      setNewAcc(EMPTY_ACCOUNT)
      onToast(t("center.hubConsole.accountSavedToast"))
      await loadSection()
    })
  }

  const handleGrantRole = () =>
    void runBusy("grant-role", async () => {
      const target = grantForm.principalId.trim()
      const res = await client.grantTenantRole({ principalId: target, role: grantForm.role })
      onBootstrapStatusChange?.(res)
      setGrantForm((f) => ({ ...f, principalId: "" }))
      onToast(
        t("center.hubConsole.roleGrantedToast", {
          principal: target,
          role: getTenantRoleMeta(grantForm.role, t).label,
        }),
      )
      await loadSection()
    })

  const handleRevokeRole = (principalId: string, role: string) =>
    void runBusy(`revoke:${principalId}:${role}`, async () => {
      await client.revokeTenantRole({ principalId, role })
      onToast(
        t("center.hubConsole.roleRevokedToast", {
          principal: principalId,
          role: getTenantRoleMeta(role, t).label,
        }),
      )
      await loadSection()
    })

  const handleDeleteRoot = () =>
    void runBusy("delete-root", async () => {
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
    void runBusy("save-sso", async () => {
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
    <div data-testid={`hub-org-admin-${section}`} className="min-h-0 flex-1 overflow-y-auto p-6">
      <div className="mx-auto w-full max-w-4xl space-y-6">
        {!hideHeader && (
          <div className="flex items-center justify-between gap-3">
            <h2 className="flex items-center gap-2 text-base font-semibold text-[var(--ai4j-text-primary)]">
              {section === "accounts" ? (
                <Users className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
              ) : section === "sso" ? (
                <KeyRound className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
              ) : (
                <Plug className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
              )}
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
        )}

        {effectiveBoot?.rootActive && (
          <AlertBanner
            tone={effectiveBoot.canDeleteRoot ? "emerald" : "amber"}
            className="flex flex-wrap items-center justify-between gap-3"
          >
            <div className="flex items-center gap-2 text-xs leading-relaxed">
              {effectiveBoot.canDeleteRoot ? (
                <CheckCircle2 className="h-4 w-4 shrink-0" />
              ) : (
                <ShieldAlert className="h-4 w-4 shrink-0" />
              )}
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
              onClick={handleDeleteRoot}
            >
              <Trash2 className="h-3.5 w-3.5" />
              <span>{t("center.hubConsole.deleteRootAction")}</span>
            </Button>
          </AlertBanner>
        )}

        {section === "accounts" && (
          <HubOrgAccountsSection
            accountsData={accountsData}
            busy={busy}
            newAcc={newAcc}
            grantForm={grantForm}
            onNewAccChange={setNewAcc}
            onGrantFormChange={setGrantForm}
            onCreateAccount={handleCreateAccount}
            onGrantRole={handleGrantRole}
            onRevokeRole={handleRevokeRole}
          />
        )}

        {section === "sso" && authConfig && (
          <HubOrgSsoSection
            authConfig={authConfig}
            oidcSecretInput={oidcSecretInput}
            proxySecretInput={proxySecretInput}
            oidcGroupsCsv={oidcGroupsCsv}
            proxyGroupsCsv={proxyGroupsCsv}
            bootstrapEmailsCsv={bootstrapEmailsCsv}
            busy={busy}
            onAuthConfigChange={(updater) => setAuthConfig((c) => (c ? updater(c) : c))}
            onOidcSecretChange={setOidcSecretInput}
            onProxySecretChange={setProxySecretInput}
            onOidcGroupsChange={setOidcGroupsCsv}
            onProxyGroupsChange={setProxyGroupsCsv}
            onBootstrapEmailsChange={setBootstrapEmailsCsv}
            onSave={handleSaveSso}
          />
        )}

        {section === "plugins" && (
          <div className={`${CP_CARD_CLASS} space-y-4 p-5`}>
            <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
              <span className="font-semibold text-[var(--ai4j-text-primary)]">
                {t("center.hubConsole.pluginsDirLabel")}
              </span>
              <code className="rounded-md bg-[var(--ai4j-surface-2)] px-2.5 py-1 font-mono text-xs text-[var(--ai4j-text-primary)]">
                {pluginsData?.pluginsDir || "/opt/ai4j/plugins"}
              </code>
            </div>
            {(pluginsData?.plugins ?? []).length === 0 ? (
              <div className="rounded-xl border border-dashed border-[var(--ai4j-border-default)] p-5 text-xs leading-relaxed text-[var(--ai4j-text-muted)]">
                {t("center.hubConsole.noPluginsLoaded")}
              </div>
            ) : (
              <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                {(pluginsData?.plugins ?? []).map((p) => (
                  <div key={p.id} className="flex items-center justify-between gap-3 py-3 text-xs">
                    <div className="space-y-0.5">
                      <div className="font-semibold text-[var(--ai4j-text-primary)]">
                        {p.name}{" "}
                        <span className="font-mono font-normal text-[var(--ai4j-text-dim)]">{p.version}</span>
                      </div>
                      <div className="font-mono text-xs text-[var(--ai4j-text-muted)]">{p.jar}</div>
                    </div>
                    <div className="flex items-center gap-1.5">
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
    </div>
  )
}
