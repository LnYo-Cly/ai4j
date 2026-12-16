import { describe, expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { HarnessCenterClient } from "@/api/centerClient"
import type { AuthMethodsDiscoveryResponse, HubAdminAccountsResponse, HubAuthAdminConfig, ProjectBindingSpec } from "@/api/centerTypes"
import { HubOrgAdminPanel } from "@/components/control-plane/HubOrgAdminPanel"
import { HubProjectSidebar } from "@/components/control-plane/HubProjectSidebar"
import { WebHostedHubShell } from "@/components/control-plane/WebHostedHubShell"
import i18n from "@/i18n"

const SAMPLE_DISCOVERY: AuthMethodsDiscoveryResponse = {
  multiTenant: true,
  minEdgeProtocolVersion: 1,
  currentEdgeProtocolVersion: 1,
  methods: [
    {
      providerId: "auth-hub",
      displayName: "Hub Accounts",
      authMode: "PASSWORD_TOKEN",
      loginSupported: true,
      logoutSupported: true,
      tokenRevocationSupported: true,
      directorySupported: false,
      multiTenantSupported: true,
      loginFields: ["tenantId", "username", "password"],
      metadata: { supportsBootstrapRoot: true },
    },
    {
      providerId: "auth-hub-oidc",
      displayName: "Entra ID SSO",
      authMode: "OIDC_SSO",
      loginSupported: false,
      logoutSupported: true,
      tokenRevocationSupported: true,
      directorySupported: false,
      multiTenantSupported: true,
      interactiveLoginUrl: "/api/harness/auth/oidc/authorize",
      issuer: "https://login.microsoftonline.com/demo/v2.0",
      loginFields: [],
      metadata: {},
    },
  ],
}

const SAMPLE_PROJECTS: ProjectBindingSpec[] = [
  {
    centerId: "hub",
    tenantId: "acme",
    projectId: "core-payments",
    allowedRepoRemotes: ["https://git.corp.internal/acme/core-payments.git"],
    memberRole: "ADMIN",
    memberStatus: "ACTIVE",
    approvalRequired: true,
    boundDeviceIds: [],
  },
  {
    centerId: "hub",
    tenantId: "acme",
    projectId: "mobile-sdk",
    allowedRepoRemotes: [],
    memberRole: "MEMBER",
    memberStatus: "ACTIVE",
    approvalRequired: false,
    boundDeviceIds: [],
  },
]

describe("Enterprise Web Hub Console (PR 2)", () => {
  test("WebHostedHubShell renders clean centered enterprise sign-in without Desktop profile switcher clutter", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <WebHostedHubShell initialAuthDiscovery={SAMPLE_DISCOVERY} />
        </I18nextProvider>,
      )
      expect(html).toContain('data-testid="web-hosted-hub-shell"')
      expect(html).toContain('data-testid="center-auth-shell"')
      expect(html).toContain('data-testid="center-auth-provider-auth-hub"')
      expect(html).toContain('data-testid="center-auth-provider-auth-hub-oidc"')
      expect(html).not.toContain('data-testid="multi-center-profile-bar"')
      expect(html).not.toContain("Add Center Profile")
      expect(html).not.toContain("Local Hub")
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("HubProjectSidebar scopes org admin & register-project actions strictly to TENANT_ADMIN", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const memberHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <HubProjectSidebar
            projects={SAMPLE_PROJECTS}
            activeScope="core-payments"
            isTenantAdmin={false}
            bootstrapStatus={null}
            activeOrgSection={null}
            onSelectProject={() => {}}
            onSelectOrgSection={() => {}}
            onCreateProject={() => {}}
          />
        </I18nextProvider>,
      )
      expect(memberHtml).toContain('data-testid="hub-sidebar-project-core-payments"')
      expect(memberHtml).toContain('data-testid="hub-sidebar-project-mobile-sdk"')
      expect(memberHtml).not.toContain('data-testid="hub-sidebar-org-admin"')
      expect(memberHtml).not.toContain('data-testid="hub-sidebar-new-project-btn"')

      const adminHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <HubProjectSidebar
            projects={SAMPLE_PROJECTS}
            activeScope="core-payments"
            isTenantAdmin
            bootstrapStatus={{
              tenantId: "acme",
              rootActive: true,
              hasNonRootAdmin: false,
              canDeleteRoot: false,
              oidcEnabled: true,
              proxyEnabled: false,
            }}
            activeOrgSection="accounts"
            onSelectProject={() => {}}
            onSelectOrgSection={() => {}}
            onCreateProject={() => {}}
          />
        </I18nextProvider>,
      )
      expect(adminHtml).toContain('data-testid="hub-sidebar-org-admin"')
      expect(adminHtml).toContain('data-testid="hub-sidebar-org-accounts"')
      expect(adminHtml).toContain('data-testid="hub-sidebar-org-sso"')
      expect(adminHtml).toContain('data-testid="hub-sidebar-org-plugins"')
      expect(adminHtml).toContain('data-testid="hub-sidebar-new-project-btn"')
      expect(adminHtml).toContain('data-testid="hub-sidebar-root-dot"')
      // Strict boundary: no manual Work/Task creation button in Hub sidebar
      expect(adminHtml).not.toContain("Create Work")
      expect(adminHtml).not.toContain("Create Task")
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("HubOrgAdminPanel enforces root handover lock, shows masked SSO secrets, and lists loaded plugins", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    const client = new HarnessCenterClient({ baseUrl: "https://hub.corp.test" })
    try {
      const lockedAccounts: HubAdminAccountsResponse = {
        tenantId: "acme",
        rootActive: true,
        hasNonRootAdmin: false,
        canDeleteRoot: false,
        oidcEnabled: false,
        proxyEnabled: false,
        accounts: [
          {
            tenantId: "acme",
            principalId: "root",
            username: "root",
            displayName: "Bootstrap Root Admin",
            roles: ["TENANT_ADMIN"],
            root: true,
            active: true,
          },
        ],
        tenantRoles: [{ principalId: "root", role: "TENANT_ADMIN" }],
      }
      const accountsHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <HubOrgAdminPanel
            client={client}
            section="accounts"
            currentPrincipalId="root"
            bootstrapStatus={lockedAccounts}
            initialAccounts={lockedAccounts}
            onToast={() => {}}
          />
        </I18nextProvider>,
      )
      expect(accountsHtml).toContain('data-testid="hub-org-admin-accounts"')
      expect(accountsHtml).toContain('data-testid="hub-delete-root-btn"')
      expect(accountsHtml).toContain("disabled")
      expect(accountsHtml).toContain("TEMP ROOT")

      const ssoCfg: HubAuthAdminConfig = {
        tenantId: "acme",
        oidcEnabled: true,
        oidcDisplayName: "Entra ID SSO",
        oidcIssuer: "https://login.microsoftonline.com/demo/v2.0",
        oidcClientId: "client-123",
        oidcClientSecretConfigured: true,
        oidcAuthorizationEndpoint: "",
        oidcTokenEndpoint: "",
        oidcJwksUri: "",
        oidcScopes: "openid profile email",
        oidcAdminGroups: ["ai4j-admins"],
        proxyEnabled: true,
        proxyDisplayName: "Beyond Gateway",
        proxyUserHeader: "X-Forwarded-User",
        proxyEmailHeader: "X-Forwarded-Email",
        proxyNameHeader: "X-Forwarded-Preferred-Username",
        proxyGroupsHeader: "X-Forwarded-Groups",
        proxyTenantHeader: "X-Ai4j-Tenant-Id",
        proxySharedSecretConfigured: true,
        proxyAdminGroups: ["beyond-admins"],
        bootstrapAdminEmails: ["cto@acme.io"],
      }
      const ssoHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <HubOrgAdminPanel
            client={client}
            section="sso"
            currentPrincipalId="alice"
            bootstrapStatus={null}
            initialAuthConfig={ssoCfg}
            onToast={() => {}}
          />
        </I18nextProvider>,
      )
      expect(ssoHtml).toContain('data-testid="hub-org-admin-sso"')
      expect(ssoHtml).toContain("Configured (leave blank to keep)")
      expect(ssoHtml).toContain("Entra ID SSO")
      expect(ssoHtml).toContain("Beyond Gateway")

      const pluginsHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <HubOrgAdminPanel
            client={client}
            section="plugins"
            currentPrincipalId="alice"
            bootstrapStatus={null}
            initialPlugins={{
              pluginsDir: "/opt/ai4j/plugins",
              plugins: [
                {
                  id: "acme-corp-sso",
                  name: "Acme Corp SSO",
                  version: "1.2.0",
                  jar: "acme-corp-sso-1.2.0.jar",
                  providesAuth: true,
                  providesDirectory: true,
                },
              ],
            }}
            onToast={() => {}}
          />
        </I18nextProvider>,
      )
      expect(pluginsHtml).toContain("/opt/ai4j/plugins")
      expect(pluginsHtml).toContain("acme-corp-sso-1.2.0.jar")
      expect(pluginsHtml).toContain("AUTH")
      expect(pluginsHtml).toContain("DIRECTORY")
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })
})
