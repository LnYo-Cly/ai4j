import { afterEach, describe, expect, test } from "bun:test"
import { readdirSync, readFileSync } from "node:fs"
import { join, resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { DesktopDaemonClient } from "@/api/client"
import {
  getTauriEventListen,
  getTauriInvoke,
  invokeTauri,
  isTauriRuntime,
  resetTauriBridgeForTests,
  setTauriBridgeForTests,
} from "@/lib/tauriBridge"
import {
  appendSandboxAssetTicket,
  buildThemeSyncMessage,
  collectHostThemePayload,
  handleSandboxBridgeMessage,
  isCapabilityAllowed,
  parseForwardedShortcut,
  resolveAllowedCapabilities,
  SANDBOX_BRIDGE_PROTOCOL,
  SANDBOX_IFRAME_ATTR,
  sanitizeSandboxPluginUrl,
  type ForwardedSandboxShortcut,
  type HostToSandboxMessage,
  type SandboxCapability,
} from "@/slots/sandboxBridge"
import {
  createSandboxIframeLru,
  MAX_ACTIVE_SANDBOX_IFRAMES,
  sandboxIframeLru,
} from "@/slots/sandboxLru"
import { SandboxPluginFrame } from "@/slots/SandboxPluginFrame"
import { renderSlotOutput, SlotKeyedView, UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { GuiPluginBundle, SessionSnapshot } from "@/types"

const DESKTOP_ROOT = resolve(import.meta.dir, "..")
const SRC_ROOT = join(DESKTOP_ROOT, "src")

function collectSourceFiles(dir: string, out: string[] = []): string[] {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name)
    if (entry.isDirectory()) collectSourceFiles(full, out)
    else if (/\.(ts|tsx|js|jsx|mjs)$/.test(entry.name)) out.push(full)
  }
  return out
}

afterEach(() => {
  resetTauriBridgeForTests()
  sandboxIframeLru.reset()
})

describe("P0 D3: UiSlotRegistry removes same-origin dynamic ESM and isolates entryUrl in sandbox iframe", () => {
  test("UiSlotRegistry.tsx has ZERO dynamic import() calls and keeps declarative slots as default safe path", async () => {
    const src = readFileSync(join(SRC_ROOT, "slots/UiSlotRegistry.tsx"), "utf8")
    expect(src).not.toMatch(/\bimport\s*\(/)
    expect(src).not.toContain("@vite-ignore")

    const registry = new UiSlotRegistry()
    const bundles: GuiPluginBundle[] = [
      {
        pluginId: "declarative-demo",
        name: "Declarative Demo",
        updatedAt: 1001,
        guiSlots: [
          { slot: "composer.dock", id: "pill-1", text: "Safe Pill" },
          { slot: "rightdock.tab", id: "md-1", title: "Safe Doc", content: "Declarative content" },
        ],
      },
    ]

    await registry.syncPluginBundles(bundles, (u) => u)

    const dockEntries = registry.getList("composer.dock")
    expect(dockEntries.length).toBe(1)
    expect(renderToStaticMarkup(<>{renderSlotOutput(dockEntries[0].render({}))}</>)).toContain("Safe Pill")

    const tabEntry = registry.getKeyed("rightdock.tab", "md-1")
    expect(tabEntry).not.toBeNull()
    expect(renderToStaticMarkup(<SlotKeyedView entry={tabEntry} slotId="rightdock.tab" props={{}} />)).toContain(
      "Declarative content",
    )
  })

  test("entryUrl plugin bundles render inside <iframe sandbox=\"allow-scripts\" referrerPolicy=\"no-referrer\"> WITHOUT allow-same-origin or leaked tokens", async () => {
    const registry = new UiSlotRegistry()
    const client = new DesktopDaemonClient("http://127.0.0.1:4321", "super-secret-bearer-token")

    // Verify client.resolvePluginAssetUrl NEVER appends ?token=
    const resolved = client.resolvePluginAssetUrl("/api/plugins/third-party/assets/panel.html")
    expect(resolved).toBe("http://127.0.0.1:4321/plugins/third-party/assets/panel.html")
    expect(resolved).not.toContain("super-secret-bearer-token")

    await registry.syncPluginBundles(
      [
        {
          pluginId: "third-party",
          name: "Third Party Panel",
          entryUrl: "/api/plugins/third-party/assets/panel.html?token=leaked-tok&tab=1",
          updatedAt: 1700000123,
          capabilities: ["theme.read", "tauri.invoke", "host.token"],
        },
      ],
      (u) => client.resolvePluginAssetUrl(u),
    )

    const keyed = registry.getKeyed("rightdock.tab", "sandbox-third-party")
    expect(keyed).not.toBeNull()
    const html = renderToStaticMarkup(<SlotKeyedView entry={keyed} slotId="rightdock.tab" props={{}} />)

    expect(html).toContain("<iframe")
    expect(html).toContain(`sandbox="${SANDBOX_IFRAME_ATTR}"`)
    expect(html).not.toContain("allow-same-origin")
    expect(html).not.toContain("allow-top-navigation")
    expect(html).toContain('referrerPolicy="no-referrer"')
    expect(html).toContain("http://127.0.0.1:4321/plugins/third-party/assets/panel.html?tab=1&amp;v=1700000123")
    expect(html).not.toContain("leaked-tok")
    expect(html).not.toContain("super-secret-bearer-token")
  })

  test("sanitizeSandboxPluginUrl blocks unsafe schemes and external arbitrary origins fail-closed", () => {
    expect(sanitizeSandboxPluginUrl("javascript:alert(1)")).toBeNull()
    expect(sanitizeSandboxPluginUrl("data:text/html,<script>alert(1)</script>")).toBeNull()
    expect(sanitizeSandboxPluginUrl("blob:http://127.0.0.1/abc")).toBeNull()
    expect(sanitizeSandboxPluginUrl("file:///etc/passwd")).toBeNull()
    expect(sanitizeSandboxPluginUrl("//evil.example/plugin.html")).toBeNull()
    expect(sanitizeSandboxPluginUrl("https://evil.example/plugin.html")).toBeNull()
    expect(sanitizeSandboxPluginUrl("http://evil.example/plugin.html")).toBeNull()

    expect(
      sanitizeSandboxPluginUrl("http://127.0.0.1:18080/plugins/p1/assets/index.html?token=secret&api_key=abc&view=main", 42),
    ).toBe("http://127.0.0.1:18080/plugins/p1/assets/index.html?view=main&v=42")
    expect(sanitizeSandboxPluginUrl("/api/plugins/p1/assets/index.html?access_token=xyz", 7)).toBe(
      "/api/plugins/p1/assets/index.html?v=7",
    )
    // Scoped short-lived assetTicket is preserved while long-lived token is stripped
    expect(
      sanitizeSandboxPluginUrl("/api/plugins/p1/assets/index.html?token=long-lived&assetTicket=ai4j_pat_ok", 7),
    ).toBe("/api/plugins/p1/assets/index.html?assetTicket=ai4j_pat_ok&v=7")
    expect(
      appendSandboxAssetTicket("http://127.0.0.1:18080/plugins/p1/assets/index.html?token=secret&view=main", "ai4j_pat_abc", 42),
    ).toBe("http://127.0.0.1:18080/plugins/p1/assets/index.html?view=main&v=42&assetTicket=ai4j_pat_abc")
    expect(appendSandboxAssetTicket("https://evil.example/plugins/p1/assets/index.html", "ai4j_pat_abc")).toBeNull()
    expect(appendSandboxAssetTicket("/api/plugins/p1/assets/index.html", "   ")).toBeNull()

    const blockedHtml = renderToStaticMarkup(
      <SandboxPluginFrame
        pluginId="evil"
        slotId="rightdock.tab:evil"
        title="Evil Plugin"
        entryUrl="https://evil.example/steal.html"
      />,
    )
    expect(blockedHtml).toContain('data-testid="sandbox-plugin-blocked"')
    expect(blockedHtml).not.toContain("<iframe")
  })
})

describe("P0 D3 + Guardrail #5: postMessage capability bridge, theme sync, shortcut forwarding & 3-iframe LRU", () => {
  test("capability bridge enforces manifest allowlist fail-closed and permanently blocks forbidden capabilities", () => {
    const resolved = resolveAllowedCapabilities({
      capabilities: ["theme.read", "tauri.invoke", "host.token", "shell.exec", "unknown.cap"],
      manifest: { permissions: ["ui.notify", "fs.write", "theme.read"] },
    })
    expect(resolved).toEqual(["theme.read", "ui.notify"])
    expect(resolveAllowedCapabilities(undefined)).toEqual([])

    expect(isCapabilityAllowed("tauri.invoke", ["tauri.invoke"]).allowed).toBe(false)
    expect(isCapabilityAllowed("tauri.invoke", ["tauri.invoke"]).code).toBe("FORBIDDEN_CAPABILITY")
    expect(isCapabilityAllowed("session.read", ["theme.read"]).allowed).toBe(false)
    expect(isCapabilityAllowed("session.read", ["theme.read"]).code).toBe("CAPABILITY_DENIED")
    expect(isCapabilityAllowed("theme.read", ["theme.read"]).allowed).toBe(true)

    const posted: HostToSandboxMessage[] = []
    const notifications: string[] = []
    const resized: number[] = []
    const actions: Array<{ action: string; payload?: Record<string, unknown> }> = []
    const fakeSource = { id: "iframe-win-1" }
    const allowed = new Set<SandboxCapability>(["theme.read", "session.read", "ui.notify", "ui.resize", "plugin.action"])

    const session: SessionSnapshot = {
      workspace: "/secret/local/repo",
      workspaceName: "ai4j-sdk",
      sessionId: "sess-1",
      mode: "standard",
      planMode: false,
      busy: false,
      configured: true,
      provider: "openai",
      protocol: "chat",
      model: "gpt-5",
      contextTokens: 100,
      contextLimit: 128000,
      modifiedFiles: [{ path: "a.ts", added: 1, removed: 0 }],
      mcpServers: [],
      pendingApprovals: [],
    }

    const baseCtx = {
      pluginId: "demo-plugin",
      slotId: "rightdock.tab:demo",
      allowedCapabilities: allowed,
      expectedSource: fakeSource,
      postToFrame: (m: HostToSandboxMessage) => posted.push(m),
      getTheme: () => collectHostThemePayload(null),
      getSession: () => session,
      onNotify: (msg: string) => notifications.push(msg),
      onResize: (h: number) => resized.push(h),
      onAction: (action: string, payload?: Record<string, unknown>) => {
        actions.push({ action, payload })
        return { done: true }
      },
    }

    // 1. Source mismatch & pluginId spoof ignored fail-closed
    expect(
      handleSandboxBridgeMessage(
        baseCtx,
        { protocol: SANDBOX_BRIDGE_PROTOCOL, type: "plugin.ready", pluginId: "demo-plugin" },
        { id: "attacker-win" },
      ).accepted,
    ).toBe(false)
    expect(
      handleSandboxBridgeMessage(
        baseCtx,
        { protocol: SANDBOX_BRIDGE_PROTOCOL, type: "plugin.ready", pluginId: "other-plugin" },
        fakeSource,
      ).accepted,
    ).toBe(false)
    expect(posted.length).toBe(0)

    // 2. Forbidden capability (tauri.invoke) rejected fail-closed
    const forbiddenRes = handleSandboxBridgeMessage(
      baseCtx,
      {
        protocol: SANDBOX_BRIDGE_PROTOCOL,
        type: "capability.request",
        pluginId: "demo-plugin",
        requestId: "req-1",
        capability: "tauri.invoke",
        payload: { cmd: "get_daemon_info" },
      },
      fakeSource,
    )
    expect(forbiddenRes.accepted).toBe(false)
    expect(forbiddenRes.code).toBe("FORBIDDEN_CAPABILITY")
    expect(posted.at(-1)).toMatchObject({
      type: "capability.response",
      requestId: "req-1",
      ok: false,
      error: { code: "FORBIDDEN_CAPABILITY" },
    })

    // 3. Undeclared capability (shortcut.forward not in allowed set) rejected fail-closed
    const deniedRes = handleSandboxBridgeMessage(
      baseCtx,
      {
        protocol: SANDBOX_BRIDGE_PROTOCOL,
        type: "capability.request",
        pluginId: "demo-plugin",
        requestId: "req-2",
        capability: "shortcut.forward",
        payload: { key: "k", ctrlKey: true },
      },
      fakeSource,
    )
    expect(deniedRes.accepted).toBe(false)
    expect(deniedRes.code).toBe("CAPABILITY_DENIED")

    // 4. Allowed capabilities succeed cleanly without exposing sensitive fields
    const readyRes = handleSandboxBridgeMessage(
      baseCtx,
      { protocol: SANDBOX_BRIDGE_PROTOCOL, type: "plugin.ready", pluginId: "demo-plugin" },
      fakeSource,
    )
    expect(readyRes.accepted).toBe(true)
    expect(posted.at(-1)).toMatchObject({
      type: "host.init",
      pluginId: "demo-plugin",
      theme: { mode: "light" },
    })

    const sessRes = handleSandboxBridgeMessage(
      baseCtx,
      {
        protocol: SANDBOX_BRIDGE_PROTOCOL,
        type: "capability.request",
        pluginId: "demo-plugin",
        requestId: "req-3",
        capability: "session.read",
      },
      fakeSource,
    )
    expect(sessRes.accepted).toBe(true)
    const sessPayload = (posted.at(-1) as { result?: Record<string, unknown> }).result
    expect(sessPayload).toEqual({
      connected: true,
      workspaceName: "ai4j-sdk",
      mode: "standard",
      planMode: false,
      busy: false,
      model: "gpt-5",
      modifiedFileCount: 1,
    })
    expect(JSON.stringify(sessPayload)).not.toContain("/secret/local/repo")

    expect(
      handleSandboxBridgeMessage(
        baseCtx,
        {
          protocol: SANDBOX_BRIDGE_PROTOCOL,
          type: "capability.request",
          pluginId: "demo-plugin",
          requestId: "req-4",
          capability: "ui.notify",
          payload: { message: "Build complete" },
        },
        fakeSource,
      ).accepted,
    ).toBe(true)
    expect(notifications).toEqual(["Build complete"])

    expect(
      handleSandboxBridgeMessage(
        baseCtx,
        {
          protocol: SANDBOX_BRIDGE_PROTOCOL,
          type: "capability.request",
          pluginId: "demo-plugin",
          requestId: "req-5",
          capability: "ui.resize",
          payload: { height: 520 },
        },
        fakeSource,
      ).accepted,
    ).toBe(true)
    expect(resized).toEqual([520])

    expect(
      handleSandboxBridgeMessage(
        baseCtx,
        {
          protocol: SANDBOX_BRIDGE_PROTOCOL,
          type: "capability.request",
          pluginId: "demo-plugin",
          requestId: "req-6",
          capability: "plugin.action",
          payload: { action: "refresh-metrics", data: { range: "7d" } },
        },
        fakeSource,
      ).accepted,
    ).toBe(true)
    expect(actions).toEqual([{ action: "refresh-metrics", payload: { range: "7d" } }])
  })

  test("theme CSS token sync reflects Light and Dark host state and shortcut forwarding allows only Cmd/Ctrl+K and Escape", () => {
    const makeMockDoc = (mode: "light" | "dark", customAccent: string) =>
      ({
        documentElement: {
          dataset: { mode, density: "compact", reduceMotion: "false" },
          classList: { contains: (cls: string) => cls === "dark" && mode === "dark" },
          style: {
            getPropertyValue: (name: string) => (name === "--ai4j-accent" ? customAccent : ""),
          },
        },
      }) as unknown as Document

    const lightTheme = collectHostThemePayload(makeMockDoc("light", "#0b69bd"))
    expect(lightTheme.mode).toBe("light")
    expect(lightTheme.tokens["--ai4j-surface-0"]).toBe("#fafafa")
    expect(lightTheme.tokens["--ai4j-accent"]).toBe("#0b69bd")

    const darkTheme = collectHostThemePayload(makeMockDoc("dark", "#3b9eff"))
    expect(darkTheme.mode).toBe("dark")
    expect(darkTheme.tokens["--ai4j-surface-0"]).toBe("#141415")
    expect(darkTheme.tokens["--ai4j-text-primary"]).toBe("#ededed")
    const syncMsg = buildThemeSyncMessage("demo-plugin", darkTheme)
    expect(syncMsg).toMatchObject({
      protocol: SANDBOX_BRIDGE_PROTOCOL,
      type: "theme.sync",
      pluginId: "demo-plugin",
      theme: { mode: "dark" },
    })

    // Shortcut allowlist verification
    expect(parseForwardedShortcut({ key: "k", metaKey: true })).toEqual({
      kind: "command-palette",
      key: "k",
      ctrlKey: false,
      metaKey: true,
    })
    expect(parseForwardedShortcut({ key: "K", ctrlKey: true })).toEqual({
      kind: "command-palette",
      key: "k",
      ctrlKey: true,
      metaKey: false,
    })
    expect(parseForwardedShortcut({ key: "Escape" })).toEqual({
      kind: "escape",
      key: "Escape",
      ctrlKey: false,
      metaKey: false,
    })
    expect(parseForwardedShortcut({ key: "q", metaKey: true })).toBeNull()
    expect(parseForwardedShortcut({ key: "k", altKey: true, ctrlKey: true })).toBeNull()
    expect(parseForwardedShortcut({ key: "Enter" })).toBeNull()

    const dispatched: Array<{ key: string; ctrlKey: boolean; metaKey: boolean }> = []
    const forwarded: ForwardedSandboxShortcut[] = []
    const fakeTarget = new EventTarget()
    fakeTarget.addEventListener("keydown", (ev) => {
      const ke = ev as KeyboardEvent
      dispatched.push({ key: ke.key, ctrlKey: Boolean(ke.ctrlKey), metaKey: Boolean(ke.metaKey) })
    })

    const shortcutCtx = {
      pluginId: "demo-plugin",
      slotId: "rightdock.tab:demo",
      allowedCapabilities: new Set<SandboxCapability>(),
      postToFrame: () => {},
      getTheme: () => darkTheme,
      onShortcut: (s: ForwardedSandboxShortcut) => forwarded.push(s),
      targetWindow: fakeTarget,
    }

    expect(
      handleSandboxBridgeMessage(shortcutCtx, {
        protocol: SANDBOX_BRIDGE_PROTOCOL,
        type: "shortcut.keydown",
        pluginId: "demo-plugin",
        key: "k",
        ctrlKey: true,
      }).accepted,
    ).toBe(true)
    expect(
      handleSandboxBridgeMessage(shortcutCtx, {
        protocol: SANDBOX_BRIDGE_PROTOCOL,
        type: "shortcut.keydown",
        pluginId: "demo-plugin",
        key: "Escape",
      }).accepted,
    ).toBe(true)
    expect(
      handleSandboxBridgeMessage(shortcutCtx, {
        protocol: SANDBOX_BRIDGE_PROTOCOL,
        type: "shortcut.keydown",
        pluginId: "demo-plugin",
        key: "w",
        metaKey: true,
      }).accepted,
    ).toBe(false)

    expect(forwarded.map((s) => s.kind)).toEqual(["command-palette", "escape"])
    expect(dispatched).toEqual([
      { key: "k", ctrlKey: true, metaKey: false },
      { key: "Escape", ctrlKey: false, metaKey: false },
    ])
  })

  test("enforces MAX_ACTIVE_SANDBOX_IFRAMES = 3 LRU keep-alive cap with hibernation and one-click wake", () => {
    expect(MAX_ACTIVE_SANDBOX_IFRAMES).toBe(3)
    const lru = createSandboxIframeLru(MAX_ACTIVE_SANDBOX_IFRAMES)

    expect(lru.touch("p1", { pluginId: "p1", title: "P1" }).evicted).toEqual([])
    expect(lru.touch("p2", { pluginId: "p2", title: "P2" }).evicted).toEqual([])
    expect(lru.touch("p3", { pluginId: "p3", title: "P3" }).evicted).toEqual([])
    expect(lru.getActiveKeys()).toEqual(["p1", "p2", "p3"])

    // Adding 4th iframe hibernates LRU (p1)
    expect(lru.touch("p4", { pluginId: "p4", title: "P4" }).evicted).toEqual(["p1"])
    expect(lru.getActiveKeys()).toEqual(["p2", "p3", "p4"])
    expect(lru.isHibernated("p1")).toBe(true)

    // Touching p2 refreshes its recency; adding p5 evicts p3 (now LRU)
    lru.touch("p2")
    expect(lru.touch("p5", { pluginId: "p5", title: "P5" }).evicted).toEqual(["p3"])
    expect(lru.getActiveKeys()).toEqual(["p4", "p2", "p5"])

    // Hibernated frame renders wake button and NO <iframe>; active frame renders sandboxed <iframe>
    const hibernatedHtml = renderToStaticMarkup(
      <SandboxPluginFrame
        pluginId="p1"
        slotId="rightdock.tab:p1"
        frameKey="p1"
        title="Plugin One"
        entryUrl="/api/plugins/p1/assets/index.html"
        lruManager={lru}
      />,
    )
    expect(hibernatedHtml).toContain('data-testid="sandbox-plugin-hibernated"')
    expect(hibernatedHtml).toContain('data-testid="sandbox-plugin-wake-btn"')
    expect(hibernatedHtml).not.toContain("<iframe")

    // One-click wake restores p1 and hibernates current LRU (p4)
    expect(lru.wake("p1").evicted).toEqual(["p4"])
    expect(lru.isActive("p1")).toBe(true)
    expect(lru.isHibernated("p4")).toBe(true)

    const wokenHtml = renderToStaticMarkup(
      <SandboxPluginFrame
        pluginId="p1"
        slotId="rightdock.tab:p1"
        frameKey="p1"
        title="Plugin One"
        entryUrl="/api/plugins/p1/assets/index.html"
        lruManager={lru}
      />,
    )
    expect(wokenHtml).toContain('data-testid="sandbox-plugin-iframe"')
    expect(wokenHtml).toContain('sandbox="allow-scripts"')
    expect(wokenHtml).not.toContain("allow-same-origin")
  })
})

describe("P0 D3: Tauri v2 hardening — withGlobalTauri: false, strict CSP, least-privilege capabilities, and 0 window.__TAURI__ in src/", () => {
  test("tauri.conf.json disables withGlobalTauri and removes unsafe-inline from script-src", () => {
    const conf = JSON.parse(readFileSync(join(DESKTOP_ROOT, "src-tauri/tauri.conf.json"), "utf8")) as {
      app?: { withGlobalTauri?: boolean; security?: { csp?: string } }
    }
    expect(conf.app?.withGlobalTauri).toBe(false)

    const csp = conf.app?.security?.csp ?? ""
    const directives = Object.fromEntries(
      csp
        .split(";")
        .map((part) => part.trim())
        .filter(Boolean)
        .map((part) => {
          const [name, ...rest] = part.split(/\s+/)
          return [name.toLowerCase(), rest.join(" ")]
        }),
    )

    expect(directives["script-src"]).toBe("'self'")
    expect(directives["script-src"]).not.toContain("unsafe-inline")
    expect(directives["script-src"]).not.toContain("unsafe-eval")
    expect(directives["object-src"]).toBe("'none'")
    expect(directives["base-uri"]).toBe("'self'")
    const frameTokens = (directives["frame-src"] ?? "").split(/\s+/).filter(Boolean)
    expect(frameTokens).toContain("'self'")
    expect(frameTokens).toContain("http://127.0.0.1:*")
    expect(frameTokens).not.toContain("*")
    expect(frameTokens.some((t) => t.startsWith("https:"))).toBe(false)
  })

  test("capabilities/default.json uses least-privilege permissions and denies shell execution", () => {
    const cap = JSON.parse(readFileSync(join(DESKTOP_ROOT, "src-tauri/capabilities/default.json"), "utf8")) as {
      permissions?: string[]
    }
    const perms = cap.permissions ?? []
    expect(perms).not.toContain("shell:default")
    expect(perms).not.toContain("dialog:default")
    expect(perms).not.toContain("updater:default")
    expect(perms).toContain("shell:allow-open")
    expect(perms).toContain("shell:deny-execute")
    expect(perms).toContain("shell:deny-spawn")
    expect(perms).toContain("shell:deny-kill")
    expect(perms).toContain("shell:deny-stdin-write")
    expect(perms).toContain("dialog:allow-open")
    expect(perms).toContain("dialog:allow-save")
  })

  test("production ai4j-desktop/src/ has ZERO window.__TAURI__ reads and tauriBridge works in pure-web & test-hook modes", async () => {
    const files = collectSourceFiles(SRC_ROOT)
    const offenders: string[] = []
    for (const file of files) {
      const content = readFileSync(file, "utf8")
      if (content.includes("__TAURI__")) {
        offenders.push(file)
      }
    }
    expect(offenders).toEqual([])

    const bridgeSrc = readFileSync(join(SRC_ROOT, "lib/tauriBridge.ts"), "utf8")
    expect(bridgeSrc).toContain("@tauri-apps/api/core")
    expect(bridgeSrc).toContain("@tauri-apps/api/event")

    // Pure-web default mode (no Tauri runtime)
    expect(isTauriRuntime()).toBe(false)
    expect(getTauriInvoke()).toBeNull()
    expect(getTauriEventListen()).toBeNull()
    await expect(invokeTauri("get_daemon_info")).rejects.toThrow("unavailable")

    // Explicit test-hook injection mode
    const calls: Array<{ cmd: string; args?: Record<string, unknown> }> = []
    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd, args) => {
        calls.push({ cmd, args })
        return { ok: true } as never
      },
      listen: async () => () => {},
    })
    expect(isTauriRuntime()).toBe(true)
    expect(await invokeTauri("get_daemon_info", { ping: 1 })).toEqual({ ok: true })
    expect(calls).toEqual([{ cmd: "get_daemon_info", args: { ping: 1 } }])
    expect(getTauriEventListen()).not.toBeNull()

    resetTauriBridgeForTests()
    expect(isTauriRuntime()).toBe(false)
  })
})
