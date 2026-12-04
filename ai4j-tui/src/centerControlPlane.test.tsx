import { testRender } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import { mkdtempSync, readFileSync, rmSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { TuiCenterClient } from "./client/centerClient.js"
import {
  formatBlockersLookup,
  formatCenterProfileStatus,
  formatDecisionsLookup,
  formatFactsLookup,
  formatReadSetLookup,
  parseCenterSlashCommand,
} from "./client/centerCommands.js"
import {
  deleteCenterProfileInFile,
  loadCenterProfilesFile,
  parseTuiLaunchArgs,
  resolveCenterProfileFromFlags,
  upsertCenterProfileInFile,
} from "./client/centerProfileStore.js"
import {
  type CenterDualPaneState,
  HarnessCenterDualPane,
  createCenterDualPaneState,
  reduceCenterDualPaneKey,
} from "./components/HarnessCenterDualPane.js"
import { getThemeByName } from "./theme/themes.js"

function jsonResp(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

function sseStream(chunks: string[]): ReadableStream<Uint8Array> {
  const enc = new TextEncoder()
  return new ReadableStream({
    start(ctrl) {
      for (const c of chunks) ctrl.enqueue(enc.encode(c))
      ctrl.close()
    },
  })
}

describe("OpenTUI Center Control Plane", () => {
  test("persists multiple Center profiles with Zero-Credential sanitization and parses --attach/--profile/--tenant", () => {
    const dir = mkdtempSync(join(tmpdir(), "ai4j-tui-center-"))
    const file = join(dir, "center-profiles.json")
    try {
      upsertCenterProfileInFile(
        {
          name: "prod",
          url: "https://center.prod.example/",
          basePath: "/api/harness",
          tenantId: "tenant-prod",
          accessToken: "session-tok-1",
          ...({ apiKey: "dummy-key-value", gitToken: "dummy-git-value", password: "secret" } as Record<
            string,
            unknown
          >),
        },
        { filePath: file },
      )
      upsertCenterProfileInFile(
        {
          name: "staging",
          url: "https://center.staging.example",
          basePath: "/api/harness",
          tenantId: "tenant-stage",
        },
        { setActive: false, filePath: file },
      )

      const rawText = readFileSync(file, "utf8")
      expect(rawText).not.toContain("dummy-key-value")
      expect(rawText).not.toContain("dummy-git-value")
      expect(rawText).not.toContain("secret")

      const loaded = loadCenterProfilesFile(file)
      expect(loaded.profiles.length).toBe(2)
      expect(loaded.activeProfile).toBe("prod")

      const flags = parseTuiLaunchArgs(
        ["--profile", "staging", "--tenant", "tenant-override", "--attach", "https://center.custom.example"],
        {},
      )
      expect(flags.profileName).toBe("staging")
      expect(flags.tenantId).toBe("tenant-override")
      expect(flags.attachUrl).toBe("https://center.custom.example")

      const resolved = resolveCenterProfileFromFlags(flags, file)
      expect(resolved?.name).toBe("staging")
      expect(resolved?.url).toBe("https://center.custom.example")
      expect(resolved?.tenantId).toBe("tenant-override")

      const afterDelete = deleteCenterProfileInFile("prod", file)
      expect(afterDelete.profiles.map((p) => p.name)).toEqual(["staging"])
    } finally {
      rmSync(dir, { recursive: true, force: true })
    }
  })

  test("discovers /api/auth/methods, executes Password & Device Code OIDC login, cursor pagination, and SSE reconnect", async () => {
    const seenHeaders: Array<Record<string, string>> = []
    let sseConnects = 0
    const timers: Array<() => void> = []

    const client = new TuiCenterClient({
      baseUrl: "https://center.team.internal",
      setTimeoutFn: (cb) => {
        timers.push(cb)
        return timers.length as unknown as ReturnType<typeof setTimeout>
      },
      clearTimeoutFn: () => {},
      fetchImpl: (async (input: string | URL | Request, init?: RequestInit) => {
        const url = String(input)
        const headers = (init?.headers ?? {}) as Record<string, string>
        if (url.endsWith("/api/auth/methods")) {
          return jsonResp({
            multiTenant: true,
            minEdgeProtocolVersion: 1,
            currentEdgeProtocolVersion: 1,
            methods: [
              {
                providerId: "auth-satoken",
                displayName: "Team Password",
                authMode: "PASSWORD_TOKEN",
                loginSupported: true,
                logoutSupported: true,
                tokenRevocationSupported: true,
                directorySupported: true,
                multiTenantSupported: true,
                loginFields: ["tenantId", "username", "password"],
                metadata: {},
              },
              {
                providerId: "auth-oidc",
                displayName: "Corp OIDC",
                authMode: "OIDC_SSO",
                loginSupported: true,
                logoutSupported: true,
                tokenRevocationSupported: true,
                directorySupported: true,
                multiTenantSupported: true,
                interactiveLoginUrl: "https://sso.corp.example/authorize",
                issuer: "https://sso.corp.example",
                loginFields: ["token"],
                metadata: {
                  deviceAuthorizationEndpoint: "https://sso.corp.example/device/code",
                  tokenEndpoint: "https://sso.corp.example/oauth/token",
                  clientId: "ai4j-tui-client",
                },
              },
            ],
          })
        }
        if (url === "https://sso.corp.example/device/code") {
          return jsonResp({
            device_code: "dev-code-123",
            user_code: "ABCD-1234",
            verification_uri: "https://sso.corp.example/device",
            interval: 5,
            expires_in: 300,
          })
        }
        if (url === "https://sso.corp.example/oauth/token") {
          return jsonResp({ access_token: "oidc-exchanged-jwt" })
        }
        if (url.endsWith("/api/harness/auth/login")) {
          const body = JSON.parse(String(init?.body || "{}")) as Record<string, string>
          return jsonResp({
            accessToken: body.token ? "center-oidc-session" : "center-pwd-session",
            tokenType: "Bearer",
            principal: {
              principalId: "user-alice",
              tenantId: body.tenantId || "tenant-alpha",
              displayName: "Alice",
              roles: ["TENANT_ADMIN"],
            },
          })
        }
        if (url.includes("/api/harness/tasks")) {
          const u = new URL(url)
          const cur = u.searchParams.get("cursor")
          if (!cur) {
            return jsonResp({
              items: [{ taskId: "t-1", title: "Page 1 Task", status: "IN_REVIEW", submissionId: "sub-1" }],
              nextCursor: "cur-p2",
              hasMore: true,
            })
          }
          return jsonResp({
            items: [{ taskId: "t-2", title: "Page 2 Task", status: "ACTIVE" }],
            nextCursor: null,
            hasMore: false,
          })
        }
        if (url.includes("/api/harness/events/stream")) {
          sseConnects += 1
          seenHeaders.push(headers)
          if (sseConnects === 1) {
            return new Response(
              sseStream([
                `id: 7\nevent: task.updated\ndata: ${JSON.stringify({
                  tenantId: "tenant-alpha",
                  seq: 7,
                  eventId: "e-7",
                  entityType: "TASK",
                  entityId: "t-1",
                  eventType: "task.updated",
                  payload: { status: "ACTIVE" },
                })}\n\n`,
              ]),
              { status: 200, headers: { "Content-Type": "text/event-stream" } },
            )
          }
          return new Response(
            sseStream([
              `id: 7\nevent: task.updated\ndata: ${JSON.stringify({
                tenantId: "tenant-alpha",
                seq: 7,
                eventId: "e-7",
                entityType: "TASK",
                entityId: "t-1",
                eventType: "task.updated",
                payload: { status: "ACTIVE" },
              })}\n\n`,
              `id: 8\nevent: task.completed\ndata: ${JSON.stringify({
                tenantId: "tenant-alpha",
                seq: 8,
                eventId: "e-8",
                entityType: "TASK",
                entityId: "t-1",
                eventType: "task.completed",
                payload: { status: "DONE" },
              })}\n\n`,
              `id: 9\nevent: task.created\ndata: ${JSON.stringify({
                tenantId: "tenant-other",
                seq: 9,
                eventId: "e-9-other",
                entityType: "TASK",
                entityId: "t-secret",
                eventType: "task.created",
                payload: { status: "ACTIVE" },
              })}\n\n`,
            ]),
            { status: 200, headers: { "Content-Type": "text/event-stream" } },
          )
        }
        return jsonResp({ ok: true })
      }) as typeof fetch,
    })

    const discovery = await client.discoverAuthMethods()
    expect(discovery.methods.length).toBe(2)

    // Password login
    const pwdSession = await client.login({
      providerId: "auth-satoken",
      tenantId: "tenant-alpha",
      username: "alice",
      password: "pw",
    })
    expect(pwdSession.accessToken).toBe("center-pwd-session")

    // Device Code OIDC login flow
    const oidcManifest = discovery.methods[1]
    const started = await client.startDeviceOrOidcLogin(oidcManifest)
    expect(started.mode).toBe("device_code")
    expect(started.userCode).toBe("ABCD-1234")
    const oidcSession = await client.completeDeviceCodeExchange(started, { tenantId: "tenant-alpha" })
    expect(oidcSession.accessToken).toBe("center-oidc-session")

    // Cursor pagination
    const page1 = await client.listTasks({ limit: 1 })
    expect(page1.hasMore).toBe(true)
    expect(page1.nextCursor).toBe("cur-p2")
    const page2 = await client.listTasks({ cursor: page1.nextCursor, limit: 1 })
    expect(page2.items[0].taskId).toBe("t-2")
    expect(page2.hasMore).toBe(false)

    // SSE reconnect with Last-Event-ID + dedup + tenant fence
    const receivedSeqs: number[] = []
    const sub = client.subscribeEvents({
      afterSeq: 0,
      onEvent: (f) => receivedSeqs.push(f.seq),
    })
    await Bun.sleep(20)
    expect(sub.getLastSeq()).toBe(7)
    timers.shift()?.()
    await Bun.sleep(20)
    sub.close()

    expect(seenHeaders[1]["Last-Event-ID"]).toBe("7")
    expect(receivedSeqs).toEqual([7, 8])
  })

  test("parses and formats /decisions, /readset, /facts, /blockers, and /center lookups", () => {
    expect(parseCenterSlashCommand("/decisions accepted")).toEqual({
      kind: "decisions",
      filter: "accepted",
    })
    expect(parseCenterSlashCommand("/readset exe-42")).toEqual({
      kind: "readset",
      executionId: "exe-42",
    })
    expect(parseCenterSlashCommand("/facts postgres")).toEqual({
      kind: "facts",
      query: "postgres",
    })
    expect(parseCenterSlashCommand("/blockers work-1")).toEqual({
      kind: "blockers",
      targetId: "work-1",
    })
    expect(parseCenterSlashCommand("/center status")).toEqual({
      kind: "center",
      subcommand: "status",
      args: [],
    })

    const snap = {
      overview: {
        decisions: [
          {
            decisionId: "dec-1",
            question: "Center DB engine?",
            chosenOption: "PostgreSQL FORCE RLS",
            status: "ACCEPTED",
            rationale: "Strict tenant isolation",
          },
        ],
        facts: [
          { factId: "fact-1", statement: "PostgreSQL 15 FORCE RLS passed", source: "ci" },
        ],
      },
      works: [{ workId: "work-1", title: "Center V1", status: "ACTIVE" }],
      tasks: [
        {
          taskId: "task-9",
          workId: "work-1",
          title: "Run RLS Suite",
          status: "BLOCKED",
          blockedReason: "Budget cap tripped",
          budgetUsage: { circuitBroken: true, trippedReason: "maxTokens exceeded" },
        },
      ],
      readSets: [
        {
          executionId: "exe-42",
          entityKind: "FACT",
          entityId: "fact-1",
          observedVersion: 1,
          currentVersion: 2,
          stale: true,
        },
      ],
    }

    expect(formatDecisionsLookup(snap, "postgres")).toContain("dec-1")
    expect(formatFactsLookup(snap, "RLS")).toContain("fact-1")
    expect(formatReadSetLookup(snap, "exe-42")).toContain("STALE_READ_SET")
    expect(formatBlockersLookup(snap, "work-1")).toContain("CIRCUIT_BROKEN")
    expect(
      formatCenterProfileStatus(
        {
          name: "prod",
          url: "https://center.prod.example",
          basePath: "/api/harness",
          tenantId: "tenant-a",
          accessToken: "tok",
          displayName: "Alice",
        },
        "connected",
        99,
      ),
    ).toContain("SSE: connected (#99)")
  })

  test("dual-pane keyboard state machine handles f/n/p/y/x/s/a and renders fullscreen dual-pane", async () => {
    let st: CenterDualPaneState = {
      ...createCenterDualPaneState(),
      hasMore: true,
      nextCursor: "cur-2",
    }

    // f toggles fullscreen
    const toggled = reduceCenterDualPaneKey(st, { name: "f" }, 5)
    expect(toggled.state.fullscreen).toBe(false)
    st = reduceCenterDualPaneKey(toggled.state, { name: "f" }, 5).state
    expect(st.fullscreen).toBe(true)

    // n / p cursor pagination
    const nextRes = reduceCenterDualPaneKey(st, { name: "n" }, 5)
    expect(nextRes.action).toBe("next_page")
    expect(nextRes.state.pageIndex).toBe(1)
    expect(nextRes.state.cursorStack).toEqual([null, "cur-2"])

    const prevRes = reduceCenterDualPaneKey(nextRes.state, { name: "p" }, 5)
    expect(prevRes.action).toBe("prev_page")
    expect(prevRes.state.pageIndex).toBe(0)

    // y approve / x reject
    expect(reduceCenterDualPaneKey(st, { name: "y" }, 5).action).toBe("approve")
    expect(reduceCenterDualPaneKey(st, { name: "x" }, 5).action).toBe("reject")

    // s -> steer prompt -> type -> Enter submits steer
    const steerStart = reduceCenterDualPaneKey(st, { name: "s" }, 5)
    expect(steerStart.state.promptMode).toBe("steer")
    const typed = reduceCenterDualPaneKey(steerStart.state, { name: "g", sequence: "g" }, 5)
    const submittedSteer = reduceCenterDualPaneKey(typed.state, { name: "return" }, 5)
    expect(submittedSteer.action).toBe("submit_steer")
    expect(submittedSteer.state.promptBuffer).toBe("g")

    // a -> escalation prompt -> Enter submits escalation
    const escStart = reduceCenterDualPaneKey(st, { name: "a" }, 5)
    expect(escStart.state.promptMode).toBe("escalation")
    expect(reduceCenterDualPaneKey(escStart.state, { name: "return" }, 5).action).toBe(
      "submit_escalation",
    )

    // Visual render check via OpenTUI testRender
    const setup = await testRender(
      () => (
        <HarnessCenterDualPane
          open={true}
          theme={getThemeByName("opencode")}
          profile={{
            name: "prod",
            url: "https://center.prod.example",
            basePath: "/api/harness",
            tenantId: "tenant-alpha",
          }}
          client={null}
          initialTasks={[
            {
              taskId: "task-1",
              workId: "work-1",
              title: "Deploy Multi-Tenant PG",
              status: "BLOCKED",
              blockedReason: "Waiting for approval",
            },
          ]}
          initialWorks={[{ workId: "work-1", title: "Center V1", status: "ACTIVE" }]}
          initialAgenda={{
            actorId: "owner-1",
            awaitingRuling: [
              {
                itemId: "esc-1",
                escalationId: "esc-1",
                kind: "ESCALATION",
                taskId: "task-1",
                question: "Raise token budget?",
                recommend: "Approve 50k",
              },
            ],
            answeredPendingFollowUp: [],
          }}
          initialNodes={[{ nodeId: "edge-gpu-1", status: "ACTIVE", activeExecutions: 1, maxConcurrentExecutions: 4 }]}
          onClose={() => {}}
        />
      ),
      { width: 128, height: 34 },
    )
    await setup.renderOnce()
    const frame = setup.captureCharFrame()
    expect(frame).toContain("FULLSCREEN DUAL-PANE")
    expect(frame).toContain("Deploy Multi-Tenant PG")
    expect(frame).toContain("tenant:tenant-alpha")
    expect(frame).toContain("n/p cursor page")
    setup.renderer.destroy()
  })
})
