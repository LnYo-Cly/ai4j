import { describe, expect, test } from "bun:test"
import { DaemonBackendClient } from "./daemonClient.js"
import { HttpDutyGovernanceClient } from "./dutyAndGovernanceClient.js"

describe("HttpDutyGovernanceClient & DaemonBackendClient D5 alignment", () => {
  test("calls duty status, emergency pause/resume, delegations list/revoke, and storage status with auth headers", async () => {
    const seen: Array<{ method: string; path: string; query: string; auth: string | null; body: unknown }> = []
    let globalPaused = false
    const revokedTokens = new Set<string>()

    const server = Bun.serve({
      port: 0,
      hostname: "127.0.0.1",
      async fetch(req) {
        const url = new URL(req.url)
        const auth = req.headers.get("authorization")
        const rawBody = req.method === "POST" ? await req.text() : ""
        const parsedBody = rawBody ? JSON.parse(rawBody) : null
        seen.push({
          method: req.method,
          path: url.pathname,
          query: url.search,
          auth,
          body: parsedBody,
        })

        if (url.pathname === "/health") {
          return Response.json({ ok: true })
        }
        if (url.pathname === "/initialize") {
          return Response.json({
            workspace: "/tmp/ws-tui-d5",
            workspaceName: "ws-tui-d5",
            configured: true,
            config: { provider: "openai", protocol: "chat" },
            session: {
              workspace: "/tmp/ws-tui-d5",
              workspaceName: "ws-tui-d5",
              mode: "harness",
              busy: false,
              configured: true,
              provider: "openai",
              protocol: "chat",
              contextTokens: 0,
              contextLimit: 128000,
              modifiedFiles: [],
              mcpServers: [],
              pendingApprovals: [],
            },
            presets: [],
          })
        }
        if (url.pathname === "/event") {
          return new Response(": keepalive\n\n", {
            headers: { "Content-Type": "text/event-stream; charset=UTF-8" },
          })
        }
        if (url.pathname === "/events/ticket") {
          return Response.json({ ok: true, ticket: "sse-ticket-1" })
        }
        if (auth !== "Bearer owner-secret") {
          return Response.json({ ok: false, errorCode: "WORKER_PRIVILEGE_DENIED", error: "Forbidden" }, { status: 403 })
        }
        if (url.pathname === "/harness/duty/status") {
          return Response.json({
            ok: true,
            globalPaused,
            quietNow: false,
            todayDateKey: "2026-12-13",
            openCircuitsCount: 0,
            policy: {
              globalMaxRunsPerDay: 100,
              globalMaxTokensPerDay: 2000000,
              globalMaxCostUsdPerDay: 10.0,
              defaultScheduleMaxRunsPerDay: 24,
              defaultScheduleMaxTokensPerDay: 500000,
              defaultScheduleMaxCostUsdPerDay: 2.0,
              maxConsecutiveFailures: 3,
              zoneId: "UTC",
              globalPaused,
            },
            globalUsageToday: { dateKey: "2026-12-13", runs: 3, tokens: 4500, costUsd: 0.12 },
            schedules: [],
            needsYouCount: globalPaused ? 1 : 0,
            needsYouItems: [],
            recentBriefings: [],
          })
        }
        if (url.pathname === "/harness/duty/pause-all") {
          globalPaused = true
          return Response.json({
            ok: true,
            globalPaused: true,
            status: {
              ok: true,
              globalPaused: true,
              quietNow: false,
              todayDateKey: "2026-12-13",
              openCircuitsCount: 0,
              policy: {
                globalMaxRunsPerDay: 100,
                globalMaxTokensPerDay: 2000000,
                globalMaxCostUsdPerDay: 10.0,
                defaultScheduleMaxRunsPerDay: 24,
                defaultScheduleMaxTokensPerDay: 500000,
                defaultScheduleMaxCostUsdPerDay: 2.0,
                maxConsecutiveFailures: 3,
                zoneId: "UTC",
                globalPaused: true,
              },
              globalUsageToday: { dateKey: "2026-12-13", runs: 3, tokens: 4500, costUsd: 0.12 },
              schedules: [],
              needsYouCount: 1,
              needsYouItems: [],
              recentBriefings: [],
            },
          })
        }
        if (url.pathname === "/harness/duty/resume-all") {
          globalPaused = false
          return Response.json({
            ok: true,
            globalPaused: false,
            status: {
              ok: true,
              globalPaused: false,
              quietNow: false,
              todayDateKey: "2026-12-13",
              openCircuitsCount: 0,
              policy: {
                globalMaxRunsPerDay: 100,
                globalMaxTokensPerDay: 2000000,
                globalMaxCostUsdPerDay: 10.0,
                defaultScheduleMaxRunsPerDay: 24,
                defaultScheduleMaxTokensPerDay: 500000,
                defaultScheduleMaxCostUsdPerDay: 2.0,
                maxConsecutiveFailures: 3,
                zoneId: "UTC",
                globalPaused: false,
              },
              globalUsageToday: { dateKey: "2026-12-13", runs: 3, tokens: 4500, costUsd: 0.12 },
              schedules: [],
              needsYouCount: 0,
              needsYouItems: [],
              recentBriefings: [],
            },
          })
        }
        if (url.pathname === "/harness/delegations") {
          const all = [
            {
              tokenId: "dtok-1",
              runtimeSessionId: "sess-1",
              allowedActions: ["harness.schedule.reconcile"],
              revoked: revokedTokens.has("dtok-1"),
            },
          ]
          const includeAll = url.searchParams.get("includeAll") === "true"
          const filtered = includeAll ? all : all.filter((d) => !d.revoked)
          return Response.json({ ok: true, count: filtered.length, delegations: filtered })
        }
        if (url.pathname === "/harness/delegations/revoke") {
          const tokenId = String(parsedBody?.tokenId ?? "")
          revokedTokens.add(tokenId)
          return Response.json({
            ok: true,
            revoked: true,
            tokenId,
            delegation: {
              tokenId,
              runtimeSessionId: "sess-1",
              allowedActions: ["harness.schedule.reconcile"],
              revoked: true,
              revokedReason: parsedBody?.reason ?? null,
            },
          })
        }
        if (url.pathname === "/harness/storage/status") {
          return Response.json({
            ok: true,
            mode: "sqlite",
            dialect: "SQLITE",
            workspaceId: "ws-1234",
            harnessId: "ws-1234",
            sqlite: true,
            databasePath: "/home/user/.ai4j/workspaces/ws-1234/harness.db",
            exists: true,
            databaseSizeBytes: 65536,
            walSizeBytes: 0,
            journalMode: "wal",
            migratedFromLegacyFile: true,
            maintenanceRunCount: 2,
          })
        }
        return Response.json({ ok: false, error: "not found" }, { status: 404 })
      },
    })

    const baseUrl = `http://127.0.0.1:${server.port}`
    const daemonClient = new DaemonBackendClient({
      workspace: "/tmp/ws-tui-d5",
      attachUrl: baseUrl,
      attachToken: "owner-secret",
      spawnDaemonIfNeeded: false,
    })

    try {
      await daemonClient.connect()

      const initialDuty = await daemonClient.getDutyStatus()
      expect(initialDuty.ok).toBe(true)
      expect(initialDuty.globalPaused).toBe(false)
      expect(initialDuty.globalUsageToday.runs).toBe(3)

      const paused = await daemonClient.pauseAllDuty("Emergency maintenance")
      expect(paused.ok).toBe(true)
      expect(paused.globalPaused).toBe(true)

      const resumed = await daemonClient.resumeAllDuty("Maintenance done")
      expect(resumed.ok).toBe(true)
      expect(resumed.globalPaused).toBe(false)

      const delegations = await daemonClient.listDelegations({ runtimeSessionId: "sess-1" })
      expect(delegations.count).toBe(1)
      expect(delegations.delegations[0]?.tokenId).toBe("dtok-1")

      const revoked = await daemonClient.revokeDelegation("dtok-1", "No longer needed")
      expect(revoked.revoked).toBe(true)
      expect(revoked.tokenId).toBe("dtok-1")

      const afterRevoke = await daemonClient.listDelegations({ runtimeSessionId: "sess-1" })
      expect(afterRevoke.count).toBe(0)

      const allIncludingRevoked = await daemonClient.listDelegations({ includeAll: true })
      expect(allIncludingRevoked.count).toBe(1)
      expect(allIncludingRevoked.delegations[0]?.revoked).toBe(true)

      const storage = await daemonClient.getStorageStatus()
      expect(storage.ok).toBe(true)
      expect(storage.mode).toBe("sqlite")
      expect(storage.dialect).toBe("SQLITE")
      expect(storage.sqlite).toBe(true)
      expect(storage.journalMode).toBe("wal")

      // Verify 403 fail-closed propagation when unauthorized client calls pauseAllDuty
      const agentClient = new HttpDutyGovernanceClient({
        getConnection: () => ({ baseUrl, workspace: "/tmp/ws-tui-d5", token: "agent-token" }),
      })
      await expect(agentClient.pauseAllDuty("spoof")).rejects.toThrow(/Forbidden|403/i)

      expect(seen.some((r) => r.path === "/harness/duty/pause-all" && r.auth === "Bearer owner-secret")).toBe(true)
      expect(seen.some((r) => r.path === "/harness/storage/status")).toBe(true)
    } finally {
      await daemonClient.disconnect()
      server.stop(true)
    }
  })
})
