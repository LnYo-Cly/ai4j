import { describe, expect, test } from "bun:test"
import { resolveAgentCliKind } from "../src/components/control-plane/AgentCliIcon"
import { nextAvailableDesktopNodeId } from "../src/components/control-plane/LocalEdgeConnectCard"
import { changeHttpTrust } from "../src/api/centerHttpTrust"
import { profileEndpoint } from "../src/api/centerClient"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"
import { ensureLocalEdgeConnected } from "../src/lib/autoConnectLocalEdge"

describe("LocalEdgeConnectCard and ACP icon helpers", () => {
  test("nextAvailableDesktopNodeId skips already registered desktop node ids", () => {
    expect(nextAvailableDesktopNodeId([])).toBe("edge-desktop-01")
    expect(nextAvailableDesktopNodeId([{ nodeId: "edge-desktop-01" }, { nodeId: "edge-desktop-02" }])).toBe("edge-desktop-03")
    expect(nextAvailableDesktopNodeId([{ nodeId: "EDGE-DESKTOP-01" }, { nodeId: "edge-desktop-03" }])).toBe("edge-desktop-02")
  })

  test("ensureLocalEdgeConnected returns already_connected when runner is healthy and auto-attaches when idle", async () => {
    const requests: Array<{ method: string; path: string; body?: unknown }> = []
    const alreadyRes = await ensureLocalEdgeConnected({
      daemonClient: {
        request: async <T,>(method: string, path: string) => {
          requests.push({ method, path })
          return { ok: true, fleetEdge: { centers: { "c-1": { nodeId: "edge-desktop-08", running: true, halted: false } } } } as T
        },
      },
      profile: {
        id: "c-1", name: "Hub", baseUrl: "https://hub.example", basePath: "/api/harness",
        tenantId: "default", accessToken: "tok",
      },
    })
    expect(alreadyRes).toEqual({ status: "already_connected", nodeId: "edge-desktop-08" })

    const attached: Array<Record<string, unknown>> = []
    const fakeHub = {
      listNodes: async () => [{ nodeId: "edge-desktop-01" }, { nodeId: "edge-desktop-02" }],
      issueNodeInvite: async (opts: { preboundNodeId?: string }) => ({ inviteCode: "inv_1", nodeId: opts.preboundNodeId || "edge-desktop-03" }),
      enrollNode: async (payload: { nodeId?: string }) => ({ nodeId: payload.nodeId || "edge-desktop-03" }),
      approveNode: async (nodeId: string) => ({ credentialToken: "cred_1", node: { nodeId } }),
    }
    const connect = () => ensureLocalEdgeConnected({
      daemonClient: {
        request: async <T,>(method: string, path: string, body?: unknown) => {
          if (method === "GET" && path === "/harness/center/edge") {
            return { ok: true, fleetEdge: { centers: {} } } as T
          }
          if (method === "POST" && path === "/harness/center/edge/attach") {
            attached.push(body as Record<string, unknown>)
            return { ok: true } as T
          }
          return {} as T
        },
      },
      profile: {
        id: "c-2", name: "Hub2", baseUrl: "http://10.0.0.5:8080", basePath: "/api/harness",
        tenantId: "default", httpTrusted: true, accessToken: "tok-2",
      },
      centerClient: fakeHub as never,
    })
    const endpoint = profileEndpoint({ id: "c-2", baseUrl: "http://10.0.0.5:8080", basePath: "/api/harness" })
    setTauriBridgeForTests({ isTauri: () => true, invoke: async <T,>() => undefined as T })
    try {
      expect(await connect()).toEqual({ status: "skipped" })
      await changeHttpTrust(endpoint, true)
      expect(await connect()).toEqual({ status: "connected", nodeId: "edge-desktop-03" })
    } finally {
      await changeHttpTrust(endpoint, false)
      resetTauriBridgeForTests()
    }
    expect(attached).toHaveLength(1)
    expect(attached[0].nodeId).toBe("edge-desktop-03")
    expect(attached[0].credentialToken).toBe("cred_1")
  })

  test("resolveAgentCliKind resolves brand icon from ACP command even with generic label", () => {
    expect(
      resolveAgentCliKind({
        runtimeType: "acp",
        command: "kimi",
        id: "edge-acp:acp-coder",
        name: "fleet-edge [acp · wt]",
      }),
    ).toBe("kimi")
    expect(
      resolveAgentCliKind({
        runtimeType: "acp",
        command: "claude-agent-acp",
        id: "edge-acp:acp-reviewer",
        name: "fleet-edge [acp · ro]",
      }),
    ).toBe("claude")
  })
})
