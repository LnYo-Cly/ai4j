import { describe, expect, test } from "bun:test"
import { resolveAgentCliKind } from "../src/components/control-plane/AgentCliIcon"
import { nextAvailableDesktopNodeId } from "../src/components/control-plane/LocalEdgeConnectCard"

describe("LocalEdgeConnectCard and ACP icon helpers", () => {
  test("nextAvailableDesktopNodeId skips already registered desktop node ids", () => {
    expect(nextAvailableDesktopNodeId([])).toBe("edge-desktop-01")
    expect(nextAvailableDesktopNodeId([{ nodeId: "edge-desktop-01" }, { nodeId: "edge-desktop-02" }])).toBe("edge-desktop-03")
    expect(nextAvailableDesktopNodeId([{ nodeId: "EDGE-DESKTOP-01" }, { nodeId: "edge-desktop-03" }])).toBe("edge-desktop-02")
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
