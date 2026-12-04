import { describe, expect, test } from "bun:test"
import { testRender } from "@opentui/solid"
import { mkdtempSync, rmSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { TuiCenterClient } from "./client/centerClient.js"
import { parseCenterSlashCommand } from "./client/centerCommands.js"
import {
  loadCenterProfilesFile,
  parseTuiLaunchArgs,
  resolveTuiStartupTargets,
  type TuiCenterProfile,
} from "./client/centerProfileStore.js"
import { executeCenterSlashCommand } from "./client/centerRuntimeController.js"
import {
  HarnessCenterDualPane,
  computeVisibleWindow,
  createCenterDualPaneState,
  reduceCenterDualPaneKey,
} from "./components/HarnessCenterDualPane.js"
import { getThemeByName } from "./theme/themes.js"

describe("OpenTUI Center runtime regressions (F-01, F-02, F-03, F-05)", () => {
  test("F-01: resolveTuiStartupTargets keeps Harness Center URLs out of DaemonBackendClient while preserving local daemon --attach", async () => {
    const dir = mkdtempSync(join(tmpdir(), "ai4j-tui-f01-"))
    const profilesPath = join(dir, "center-profiles.json")
    try {
      // 1. Explicit Center flags (`--attach` + `--profile` + `--tenant`) -> mode="center", NO daemonAttachUrl
      const explicitFlags = parseTuiLaunchArgs([
        "--attach",
        "https://center.prod.example",
        "--profile",
        "prod",
        "--tenant",
        "tenant-alpha",
      ], {})
      const explicitRes = await resolveTuiStartupTargets(explicitFlags, { profilesPath })
      expect(explicitRes.mode).toBe("center")
      expect(explicitRes.daemonAttachUrl).toBeUndefined()
      expect(explicitRes.centerProfile?.url).toBe("https://center.prod.example")
      expect(explicitRes.centerProfile?.tenantId).toBe("tenant-alpha")

      // 2. AI4J_CENTER_URL env -> mode="center", NO daemonAttachUrl
      const envFlags = parseTuiLaunchArgs([], {
        AI4J_CENTER_URL: "https://center.env.example",
        AI4J_CENTER_TENANT: "tenant-env",
      })
      const envRes = await resolveTuiStartupTargets(envFlags, { profilesPath })
      expect(envRes.mode).toBe("center")
      expect(envRes.daemonAttachUrl).toBeUndefined()
      expect(envRes.centerProfile?.url).toBe("https://center.env.example")

      // 3. Bare `--attach https://center.auto.example` probed via /api/auth/methods -> mode="center"
      const probeCenterFetch = (async (input: string | URL) => {
        const url = String(input)
        if (url.endsWith("/api/auth/methods")) {
          return new Response(JSON.stringify({ methods: [{ providerId: "local", authMode: "LOCAL_SINGLE_OWNER" }] }), {
            status: 200,
            headers: { "Content-Type": "application/json" },
          })
        }
        return new Response("not found", { status: 404 })
      }) as unknown as typeof fetch
      const autoCenter = await resolveTuiStartupTargets(
        parseTuiLaunchArgs(["--attach", "https://center.auto.example"], {}),
        { fetchImpl: probeCenterFetch, profilesPath },
      )
      expect(autoCenter.mode).toBe("center")
      expect(autoCenter.daemonAttachUrl).toBeUndefined()
      expect(autoCenter.centerProfile?.url).toBe("https://center.auto.example")

      // 4. Bare `--attach http://127.0.0.1:4096` returning 404 on /api/auth/methods -> mode="daemon"
      const probeDaemonFetch = (async () => new Response("not found", { status: 404 })) as unknown as typeof fetch
      const localDaemon = await resolveTuiStartupTargets(
        parseTuiLaunchArgs(["--attach", "http://127.0.0.1:4096", "--token", "daemon-tok"], {}),
        { fetchImpl: probeDaemonFetch, profilesPath },
      )
      expect(localDaemon.mode).toBe("daemon")
      expect(localDaemon.daemonAttachUrl).toBe("http://127.0.0.1:4096")
      expect(localDaemon.daemonAttachToken).toBe("daemon-tok")
    } finally {
      rmSync(dir, { recursive: true, force: true })
    }
  })

  test("F-02 & F-03: /center methods/login/device/device-complete, /blockers, /readset, and /center status use live TuiCenterClient & SSE state", async () => {
    const dir = mkdtempSync(join(tmpdir(), "ai4j-tui-f02-"))
    const profilesPath = join(dir, "center-profiles.json")
    try {
      const seenCalls: string[] = []
      const fakeFetch = (async (input: string | URL, init?: RequestInit) => {
        const url = String(input)
        seenCalls.push(`${init?.method || "GET"} ${url}`)
        if (url.endsWith("/api/auth/methods")) {
          return new Response(
            JSON.stringify({
              multiTenant: true,
              methods: [
                {
                  providerId: "corp-oidc",
                  displayName: "Corp SSO",
                  authMode: "OIDC_SSO",
                  loginSupported: true,
                  metadata: {
                    deviceAuthorizationEndpoint: "https://idp.example/device/code",
                    tokenEndpoint: "https://idp.example/oauth/token",
                  },
                },
                {
                  providerId: "pwd-local",
                  displayName: "Local Password",
                  authMode: "PASSWORD_TOKEN",
                  loginSupported: true,
                  loginFields: ["username", "password"],
                  metadata: {},
                },
              ],
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          )
        }
        if (url === "https://idp.example/device/code") {
          return new Response(
            JSON.stringify({
              verification_uri: "https://idp.example/activate",
              user_code: "ABCD-9999",
              device_code: "dev-xyz",
              interval: 5,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          )
        }
        if (url === "https://idp.example/oauth/token") {
          return new Response(JSON.stringify({ id_token: "oidc-id-jwt" }), {
            status: 200,
            headers: { "Content-Type": "application/json" },
          })
        }
        if (url.endsWith("/api/harness/auth/login")) {
          return new Response(
            JSON.stringify({
              accessToken: "center-jwt-99",
              tokenType: "Bearer",
              principal: {
                tenantId: "tenant-alpha",
                principalId: "user-alice",
                displayName: "Alice",
                roles: ["OWNER"],
              },
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          )
        }
        if (url.includes("/api/harness/works")) {
          return new Response(
            JSON.stringify({ items: [{ workId: "work-9", title: "Release V1", status: "ACTIVE" }], hasMore: false }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          )
        }
        if (url.includes("/api/harness/tasks")) {
          return new Response(
            JSON.stringify({
              items: [
                {
                  taskId: "task-blocked-9",
                  workId: "work-9",
                  title: "Approve Prod Migration",
                  status: "BLOCKED",
                  blockedReason: "Waiting on DBA signoff",
                },
              ],
              hasMore: false,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          )
        }
        if (url.includes("/api/harness/executions")) {
          return new Response(
            JSON.stringify({
              items: [{ executionId: "exe-live-9", taskId: "task-blocked-9", status: "RUNNING", version: 3 }],
              hasMore: false,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          )
        }
        if (url.includes("/api/harness/agenda")) {
          return new Response(
            JSON.stringify({
              actorId: "user-alice",
              awaitingRuling: [{ itemId: "esc-9", kind: "ESCALATION", taskId: "task-blocked-9", question: "Proceed?" }],
              answeredPendingFollowUp: [],
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          )
        }
        return new Response("{}", { status: 200, headers: { "Content-Type": "application/json" } })
      }) as unknown as typeof fetch

      const client = new TuiCenterClient({
        baseUrl: "https://center.prod.example",
        tenantId: "tenant-alpha",
        fetchImpl: fakeFetch,
      })
      let currentProfile: TuiCenterProfile = {
        name: "prod",
        url: "https://center.prod.example",
        basePath: "/api/harness",
        tenantId: "tenant-alpha",
      }
      let pendingDevice = null as any
      const persisted: TuiCenterProfile[] = []

      const makeDeps = (sseStatus: "disconnected" | "connected" = "disconnected", lastSeq = 0) => ({
        client,
        profile: currentProfile,
        overview: null, // Remote Center mode: local daemon overview is null!
        liveState: { works: [], tasks: [], executions: [], agenda: null, sseStatus, lastSeq },
        pendingDeviceAuth: pendingDevice,
        onOpenDualPane: () => {},
        onSessionUpdated: (p: TuiCenterProfile) => {
          currentProfile = p
        },
        onPendingDeviceAuth: (p: any) => {
          pendingDevice = p
        },
        persistProfile: (p: TuiCenterProfile) => {
          persisted.push(p)
        },
      })

      // F-02: /center methods
      const methodsRes = await executeCenterSlashCommand(parseCenterSlashCommand("/center methods")!, makeDeps())
      expect(methodsRes.text).toContain("corp-oidc [OIDC_SSO]")
      expect(methodsRes.text).toContain("pwd-local [PASSWORD_TOKEN]")

      // F-02: /center device -> /center device-complete updates client & persists sanitized profile
      const devStart = await executeCenterSlashCommand(parseCenterSlashCommand("/center device corp-oidc")!, makeDeps())
      expect(devStart.text).toContain("ABCD-9999")
      expect(pendingDevice?.deviceCode).toBe("dev-xyz")

      const devDone = await executeCenterSlashCommand(parseCenterSlashCommand("/center device-complete")!, makeDeps())
      expect(devDone.level).toBe("success")
      expect(client.token).toBe("center-jwt-99")
      expect(currentProfile.principalId).toBe("user-alice")
      expect(persisted.length).toBe(1)

      // F-03: /blockers and /readset query activeCenterClient() even when overview is null
      const blockersRes = await executeCenterSlashCommand(parseCenterSlashCommand("/blockers")!, makeDeps("connected", 42))
      expect(blockersRes.text).toContain("task-blocked-9")
      expect(blockersRes.text).toContain("Waiting on DBA signoff")

      const readsetRes = await executeCenterSlashCommand(parseCenterSlashCommand("/readset")!, makeDeps("connected", 42))
      expect(readsetRes.text).toContain("exe-live-9")

      // F-03: /center status reports live SSE status & sequence
      const statusRes = await executeCenterSlashCommand(parseCenterSlashCommand("/center status")!, makeDeps("connected", 42))
      expect(statusRes.text).toContain("SSE: connected (#42)")
      expect(seenCalls.some((c) => c.includes("/api/auth/methods"))).toBe(true)
      expect(loadCenterProfilesFile(profilesPath).profiles.length).toBe(0)
    } finally {
      rmSync(dir, { recursive: true, force: true })
    }
  })

  test("F-05: sliding 18-row viewport window reaches row 45/50 and 3:Works renders right-pane inspector", async () => {
    const fifty = Array.from({ length: 50 }, (_, i) => `item-${i}`)
    const winStart = computeVisibleWindow(fifty, 0, 18)
    expect(winStart.start).toBe(0)
    expect(winStart.end).toBe(18)

    const winMid = computeVisibleWindow(fifty, 25, 18)
    expect(winMid.items).toContain("item-25")
    expect(winMid.items.length).toBe(18)

    const winTail = computeVisibleWindow(fifty, 45, 18)
    expect(winTail.start).toBe(32)
    expect(winTail.end).toBe(50)
    expect(winTail.items).toContain("item-45")

    // Keyboard state machine supports 'l' login trigger
    const st = createCenterDualPaneState()
    expect(reduceCenterDualPaneKey(st, { name: "l" }, 5).action).toBe("login")

    // Render 3:Works and verify right-pane inspector displays Work details & blocker counts
    const setup = await testRender(
      () => (
        <HarnessCenterDualPane
          open={true}
          theme={getThemeByName("opencode")}
          profile={{ name: "prod", url: "https://center.prod.example", basePath: "/api/harness", tenantId: "t1" }}
          client={null}
          initialTasks={[
            { taskId: "t1", workId: "work-alpha", title: "Blocked child", status: "BLOCKED", blockedReason: "Pending" },
          ]}
          initialWorks={[
            {
              workId: "work-alpha",
              title: "PG Multi-Tenant Rollout",
              status: "ACTIVE",
              scopeKey: "repo:ai4j-sdk",
              goal: "Ship zero-downtime RLS migration",
            },
          ]}
          onClose={() => {}}
        />
      ),
      { width: 128, height: 34 },
    )
    await setup.renderOnce()
    // Switch to tab 3:Works
    setup.mockInput.pressKey("3")
    await setup.renderOnce()
    const frame = setup.captureCharFrame()
    expect(frame).toContain("PG Multi-Tenant Rollout")
    expect(frame).toContain("Ship zero-downtime RLS migration")
    expect(frame).toContain("Page Tasks: 1")
    expect(frame).toContain("Blocked: 1")
    setup.renderer.destroy()
  })
})
