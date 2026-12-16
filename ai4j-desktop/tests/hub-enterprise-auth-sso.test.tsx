import { describe, expect, test } from "bun:test"
import { HarnessCenterClient } from "@/api/centerClient"
import type { AuthCapabilityManifest } from "@/api/centerTypes"
import { consumeSsoCodeFromUrl, runBrowserSsoFlow } from "@/lib/centerBrowserSso"

function jsonResponse(payload: unknown, status = 200): Response {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

describe("Hub enterprise auth client & browser SSO loopback", () => {
  test("centerClient supports SSO exchange, admin config/accounts/roles, root delete, and project registration", async () => {
    const calls: Array<{ url: string; method: string; body?: unknown }> = []
    const mockFetch: typeof fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input)
      const method = init?.method || "GET"
      const body = init?.body ? JSON.parse(String(init.body)) : undefined
      calls.push({ url, method, body })

      if (url.endsWith("/auth/sso/exchange")) {
        return jsonResponse({
          accessToken: "ahub_dGVuYW50MQ.tok123",
          tokenType: "Bearer",
          principal: { principalId: "alice", tenantId: "tenant1", displayName: "Alice", roles: ["TENANT_ADMIN"] },
        })
      }
      if (url.includes("/admin/bootstrap-status")) {
        return jsonResponse({
          tenantId: "tenant1", rootActive: true, hasNonRootAdmin: true, canDeleteRoot: true,
          oidcEnabled: true, proxyEnabled: false,
        })
      }
      if (url.includes("/admin/auth/config") && method === "PUT") {
        return jsonResponse({
          tenantId: "tenant1", oidcEnabled: true, oidcDisplayName: "Entra SSO",
          oidcIssuer: "https://login.corp.test", oidcClientId: "cid-1",
          oidcClientSecretConfigured: true, oidcAuthorizationEndpoint: "", oidcTokenEndpoint: "",
          oidcJwksUri: "", oidcScopes: "openid profile email", oidcAdminGroups: ["admins"],
          proxyEnabled: false, proxyDisplayName: "Beyond", proxyUserHeader: "X-Forwarded-User",
          proxyEmailHeader: "X-Forwarded-Email", proxyNameHeader: "X-Forwarded-Preferred-Username",
          proxyGroupsHeader: "X-Forwarded-Groups", proxyTenantHeader: "X-Ai4j-Tenant-Id",
          proxySharedSecretConfigured: false, proxyAdminGroups: [], bootstrapAdminEmails: [],
        })
      }
      if (url.endsWith("/admin/root/delete")) {
        return jsonResponse({ deleted: true, rootActive: false, hasNonRootAdmin: true, tenantId: "tenant1" })
      }
      if (url.endsWith("/projects") && method === "POST") {
        return jsonResponse({
          project: { centerId: "hub", tenantId: "tenant1", projectId: "payments-api", allowedRepoRemotes: [], boundDeviceIds: [] },
          bindingSpec: { centerId: "hub", tenantId: "tenant1", projectId: "payments-api", allowedRepoRemotes: [], boundDeviceIds: [] },
          owner: { tenantId: "tenant1", projectId: "payments-api", principalId: "alice", role: "ADMIN", status: "ACTIVE" },
        })
      }
      return jsonResponse({})
    }) as typeof fetch

    const client = new HarnessCenterClient({ baseUrl: "https://hub.corp.test", fetchImpl: mockFetch })

    const session = await client.exchangeSsoCode("sso_one_time_abc")
    expect(session.accessToken).toBe("ahub_dGVuYW50MQ.tok123")
    expect(client.getAccessToken()).toBe("ahub_dGVuYW50MQ.tok123")
    expect(client.getTenantId()).toBe("tenant1")

    const boot = await client.getBootstrapStatus()
    expect(boot.canDeleteRoot).toBe(true)

    const saved = await client.updateAuthAdminConfig({ oidcEnabled: true, oidcIssuer: "https://login.corp.test" })
    expect(saved.oidcClientSecretConfigured).toBe(true)

    const deleted = await client.deleteBootstrapRoot()
    expect(deleted.rootActive).toBe(false)

    const proj = await client.createProject({ projectId: "payments-api", approvalRequired: true })
    expect(proj.project.projectId).toBe("payments-api")
    expect(calls.some((c) => c.method === "POST" && c.url.endsWith("/api/harness/projects"))).toBe(true)
  })

  test("consumeSsoCodeFromUrl extracts sso_code and strips it from browser URL", () => {
    let replacedUrl: string | null = null
    const res = consumeSsoCodeFromUrl(
      { pathname: "/console", search: "?sso_code=sso_999&tenantId=acme&tab=ledger", hash: "#top" },
      { replaceState: (_d, _u, url) => { replacedUrl = String(url) } },
    )
    expect(res).toEqual({ code: "sso_999", tenantId: "acme" })
    expect(replacedUrl).toBe("/console?tab=ledger#top")
  })

  test("runBrowserSsoFlow orchestrates Desktop loopback daemon start, browser open, poll, and exchange", async () => {
    const openedUrls: string[] = []
    let pollCount = 0
    const daemonClient = {
      request: async <T,>(method: string, path: string): Promise<T> => {
        if (method === "POST" && path === "/harness/center/sso/start") {
          return {
            ok: true,
            flowId: "ssoflow_1",
            authorizeUrl: "https://hub.corp.test/api/harness/auth/oidc/authorize?client=desktop&state=st1",
          } as T
        }
        if (method === "GET" && path.startsWith("/harness/center/sso/poll?flowId=ssoflow_1")) {
          pollCount += 1
          return (pollCount < 2
            ? { status: "PENDING" }
            : { status: "COMPLETED", ssoCode: "sso_loopback_ok" }) as T
        }
        throw new Error(`Unexpected daemon request: ${method} ${path}`)
      },
    }
    const mockFetch: typeof fetch = (async (input: RequestInfo | URL) => {
      expect(String(input)).toContain("/api/harness/auth/sso/exchange")
      return jsonResponse({
        accessToken: "ahub_YWNtZQ.desktop_sess",
        tokenType: "Bearer",
        principal: { principalId: "dev1", tenantId: "acme", displayName: "Dev One", roles: ["MEMBER"] },
      })
    }) as typeof fetch

    const client = new HarnessCenterClient({ baseUrl: "https://hub.corp.test", fetchImpl: mockFetch })
    const oidcMethod: AuthCapabilityManifest = {
      providerId: "auth-hub-oidc",
      displayName: "Entra ID",
      authMode: "OIDC_SSO",
      loginSupported: false,
      logoutSupported: true,
      tokenRevocationSupported: true,
      directorySupported: false,
      multiTenantSupported: true,
      interactiveLoginUrl: "/api/harness/auth/oidc/authorize",
      loginFields: [],
      metadata: {},
    }

    const res = await runBrowserSsoFlow({
      client,
      method: oidcMethod,
      tenantId: "acme",
      webHostedMode: false,
      daemonClient,
      openUrl: (u) => { openedUrls.push(u); return Promise.resolve(true) },
      pollIntervalMs: 50,
      timeoutMs: 5_000,
    })

    expect(openedUrls).toEqual(["https://hub.corp.test/api/harness/auth/oidc/authorize?client=desktop&state=st1"])
    expect(pollCount).toBe(2)
    expect(res.session?.accessToken).toBe("ahub_YWNtZQ.desktop_sess")
  })

  test("runBrowserSsoFlow handles Web-Hosted Beyond proxy direct exchange and OIDC redirect", async () => {
    const mockFetch: typeof fetch = (async (input: RequestInfo | URL) => {
      expect(String(input)).toContain("/api/harness/auth/proxy/session")
      return jsonResponse({
        accessToken: "ahub_YWNtZQ.proxy_sess",
        tokenType: "Bearer",
        principal: { principalId: "proxy-user", tenantId: "acme", displayName: "Proxy User", roles: ["MEMBER"] },
      })
    }) as typeof fetch

    const client = new HarnessCenterClient({ baseUrl: "https://hub.corp.test", fetchImpl: mockFetch })
    const proxyMethod: AuthCapabilityManifest = {
      providerId: "auth-hub-proxy",
      displayName: "Beyond Gateway",
      authMode: "OIDC_SSO",
      loginSupported: false,
      logoutSupported: true,
      tokenRevocationSupported: true,
      directorySupported: false,
      multiTenantSupported: true,
      interactiveLoginUrl: "/api/harness/auth/proxy/session",
      loginFields: [],
      metadata: {},
    }
    const proxyRes = await runBrowserSsoFlow({
      client, method: proxyMethod, tenantId: "acme", webHostedMode: true,
    })
    expect(proxyRes.session?.principal.principalId).toBe("proxy-user")

    let navTarget = ""
    const oidcMethod: AuthCapabilityManifest = {
      ...proxyMethod,
      providerId: "auth-hub-oidc",
      interactiveLoginUrl: "/api/harness/auth/oidc/authorize",
    }
    const oidcRes = await runBrowserSsoFlow({
      client, method: oidcMethod, tenantId: "acme", webHostedMode: true,
      navigateTo: (u) => { navTarget = u },
    })
    expect(oidcRes.redirected).toBe(true)
    expect(navTarget).toBe("/api/harness/auth/oidc/authorize?client=web&tenantId=acme")
  })
})
