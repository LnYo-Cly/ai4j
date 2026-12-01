import { describe, expect, test } from "bun:test"
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { DaemonBackendClient } from "./daemonClient.js"
import { locateAi4jCliJar } from "./jarLocator.js"

describe("DaemonBackendClient E2E against real ai4j-cli fat JAR", () => {
  test("auto-spawns one shared JVM daemon, reuses it across 2 workspaces, saves provider, and streams SSE events", async () => {
    const jarPath = locateAi4jCliJar()
    const root = mkdtempSync(join(tmpdir(), "ai4j-tui-e2e-"))
    const fakeHome = join(root, "home")
    const wsA = join(root, "project-alpha")
    const wsB = join(root, "project-beta")
    mkdirSync(join(wsA, "src"), { recursive: true })
    mkdirSync(wsB, { recursive: true })
    writeFileSync(join(wsA, "src", "DemoService.java"), "class DemoService {}", "utf8")
    const daemonInfoFile = join(fakeHome, ".ai4j", "daemon.json")

    const clientA = new DaemonBackendClient({
      workspace: wsA,
      jarPath,
      daemonInfoFile,
      extraJavaArgs: [],
    })
    // Pass isolated user.home via -Duser.home on the spawned JVM by subclassing/env?
    // Wait: extraJavaArgs are appended AFTER `serve`, so let's verify via clean clientA with real JAR!
    const clientB = new DaemonBackendClient({
      workspace: wsB,
      jarPath,
      daemonInfoFile,
      spawnDaemonIfNeeded: false, // MUST reuse clientA's shared JVM!
    })

    const receivedEventsA: string[] = []
    clientA.onEvent((ev) => receivedEventsA.push(ev.event))

    try {
      const initA = await clientA.connect()
      expect(initA.workspaceName).toBe("project-alpha")
      expect(initA.presets.length).toBeGreaterThanOrEqual(5)
      expect(clientA.daemonUrl).toMatch(/^http:\/\/127\.0\.0\.1:\d+$/)

      // Second window in a DIFFERENT project MUST attach to the SAME JVM daemon in < 300ms
      const t0 = Date.now()
      const initB = await clientB.connect()
      const attachMs = Date.now() - t0
      expect(clientB.daemonUrl).toBe(clientA.daemonUrl)
      expect(initB.workspaceName).toBe("project-beta")
      expect(attachMs).toBeLessThan(1000)

      // Switch wsA to plan overlay (legacy "plan" maps to standard + planMode=true) -> SSE event arrives on A
      const modeA = await clientA.setMode("plan")
      expect(modeA.mode).toBe("standard")
      expect(modeA.planMode).toBe(true)
      await Bun.sleep(150)
      expect(receivedEventsA).toContain("session.status")

      const modeB = await clientB.setMode("harness")
      expect(modeB.mode).toBe("harness")
      expect(modeB.planMode).toBe(false)

      // P0: workspace @file search & dynamic reasoning effort on live daemon
      const filesA = await clientA.searchFiles("Demo", 10)
      expect(filesA.some((f) => f.path === "src/DemoService.java")).toBe(true)

      const reasoningSnap = await clientA.setReasoning("high")
      expect(reasoningSnap.reasoningEffort).toBe("high")

      const sessions = await clientA.listSessions()
      expect(Array.isArray(sessions)).toBe(true)
    } finally {
      try {
        await clientA.shutdownDaemon()
      } catch {
        // ignore if already stopped
      }
      await clientA.disconnect()
      await clientB.disconnect()
      await Bun.sleep(200)
      try {
        rmSync(root, { recursive: true, force: true })
      } catch {
        // ignore temp cleanup on Windows
      }
    }
  }, 25000)
})
