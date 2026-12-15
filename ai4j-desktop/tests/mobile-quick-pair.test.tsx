import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { act } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { DesktopDaemonClient } from "../src/api/client"
import { LeftSidebar, type LeftSidebarProps } from "../src/components/LeftSidebar"
import { RemoteAccessPanel } from "../src/components/RemoteAccessPanel"
import { TooltipProvider } from "../src/components/ui/tooltip"
import i18n from "../src/i18n"
import {
  describeImChannel,
  extractHostLabel,
  formatPairingCountdown,
  resolveActiveEndpoint,
} from "../src/lib/remoteAccessHelpers"
import type { RemoteAccessStatus, RemotePairedDevice, RemotePairingCreateResponse } from "../src/types"
import { type FakeNode, installTestDom } from "./helpers/minimalDom"

function getReactProps(node: FakeNode): Record<string, unknown> {
  const key = Object.keys(node).find((k) => k.startsWith("__reactProps$"))
  return key ? ((node as unknown as Record<string, Record<string, unknown>>)[key] ?? {}) : {}
}

async function flushAsync(rounds = 4) {
  for (let i = 0; i < rounds; i++) {
    await act(async () => {
      await new Promise((r) => setTimeout(r, 15))
    })
  }
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  const onClick = getReactProps(node!).onClick as ((ev: unknown) => void) | undefined
  expect(typeof onClick).toBe("function")
  await act(async () => {
    onClick?.({ preventDefault() {}, stopPropagation() {}, currentTarget: node, target: node })
  })
  await flushAsync(3)
}

function makeSidebarProps(overrides: Partial<LeftSidebarProps> = {}): LeftSidebarProps {
  return {
    open: true,
    onToggleOpen: () => {},
    brandSlot: <span>AI4J Studio</span>,
    brandMarkOnly: <span>A</span>,
    navPage: "workbench",
    onSelectNav: () => {},
    pluginMainPanels: [],
    workspaceName: "ai4j-sdk",
    workspacePath: "/repo/ai4j-sdk",
    workspaces: [],
    sessions: [],
    activeSessionId: null,
    activeSessionBusy: false,
    activePendingApprovalCount: 0,
    activePendingQuestionCount: 0,
    connected: true,
    onNewSession: () => {},
    onRefresh: () => {},
    onSwitchWorkspace: () => {},
    onOpenCreateWorkspace: () => {},
    onRemoveWorkspace: async () => {},
    onResumeSession: () => {},
    onRenameSession: async () => {},
    onPinSession: async () => {},
    onArchiveSession: async () => {},
    onAutoTitleSession: async () => {},
    onDeleteSession: async () => {},
    onCopySessionId: () => {},
    ...overrides,
  }
}

describe("Mobile quick-pair entry & redesigned Mobile & Channels settings", () => {
  test("pure remoteAccessHelpers extract host labels, prioritize tunnel over LAN, and normalize IM channels", () => {
    expect(extractHostLabel("http://192.168.1.108:54358/")).toBe("192.168.1.108:54358")
    expect(extractHostLabel("https://studio.example.com/app")).toBe("studio.example.com")
    expect(formatPairingCountdown(125_000)).toBe("02:05")
    expect(formatPairingCountdown(-100)).toBe("00:00")

    const lanOnly: RemoteAccessStatus = {
      enabled: true,
      bindHost: "0.0.0.0",
      port: 54358,
      lanUrls: ["http://192.168.1.108:54358", "http://192.168.197.1:54358"],
      allowedHosts: [],
      pairingActive: false,
      pairedDeviceCount: 0,
    }
    expect(resolveActiveEndpoint(lanOnly)).toEqual({
      kind: "lan",
      url: "http://192.168.1.108:54358",
      host: "192.168.1.108:54358",
    })

    const withTunnel: RemoteAccessStatus = {
      ...lanOnly,
      publicUrl: "https://my-mac.tailnet.ts.net",
    }
    expect(resolveActiveEndpoint(withTunnel)).toEqual({
      kind: "tunnel",
      url: "https://my-mac.tailnet.ts.net",
      host: "my-mac.tailnet.ts.net",
    })

    expect(describeImChannel("feishu")).toEqual({
      nameKey: "settingsView.remote.channelNameFeishu",
      fallbackName: "feishu",
      protocol: "WS",
    })
    expect(describeImChannel("dingtalk")).toEqual({
      nameKey: "settingsView.remote.channelNameDingtalk",
      fallbackName: "dingtalk",
      protocol: "Stream",
    })
    expect(describeImChannel("telegram")).toEqual({
      nameKey: "settingsView.remote.channelNameTelegram",
      fallbackName: "telegram",
      protocol: "Polling",
    })
  })

  test("LeftSidebar renders mobile quick-pair icon in expanded & collapsed footer and honors showMobileQuickPair=false", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const expandedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar {...makeSidebarProps({ open: true })} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(expandedHtml).toContain('data-testid="nav-utility-settings"')
      expect(expandedHtml).toContain('data-testid="nav-utility-mobile-pair"')
      expect(expandedHtml).toContain('aria-label="连接手机"')

      const collapsedHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar {...makeSidebarProps({ open: false })} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(collapsedHtml).toContain('data-testid="nav-utility-mobile-pair"')
      expect(collapsedHtml).toContain('data-testid="nav-utility-settings"')

      const hiddenHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <LeftSidebar {...makeSidebarProps({ open: true, showMobileQuickPair: false })} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(hiddenHtml).not.toContain('data-testid="nav-utility-mobile-pair"')
      expect(hiddenHtml).toContain('data-testid="nav-utility-settings"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("RemoteAccessPanel puts one-click QR pairing first, collapses advanced network by default, and formats IM channels cleanly", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    const cleanups: Array<() => Promise<void> | void> = []
    const { container, root } = installTestDom(cleanups)
    try {
      let currentStatus: RemoteAccessStatus = {
        enabled: false,
        bindHost: "127.0.0.1",
        port: 54358,
        lanUrls: ["http://192.168.1.108:54358", "http://192.168.197.1:54358"],
        allowedHosts: [],
        pairingActive: false,
        pairedDeviceCount: 0,
      }
      const configCalls: Array<Record<string, unknown>> = []
      let pairCreateCount = 0
      const devices: RemotePairedDevice[] = []

      const mockClient = {
        getRemoteStatus: async () => ({ ...currentStatus }),
        updateRemoteConfig: async (payload: { enabled?: boolean; publicUrl?: string; allowedHosts?: string[] }) => {
          configCalls.push(payload)
          if (typeof payload.enabled === "boolean") currentStatus = { ...currentStatus, enabled: payload.enabled, bindHost: payload.enabled ? "0.0.0.0" : "127.0.0.1" }
          if (payload.publicUrl !== undefined) currentStatus = { ...currentStatus, publicUrl: payload.publicUrl }
          if (payload.allowedHosts !== undefined) currentStatus = { ...currentStatus, allowedHosts: payload.allowedHosts }
          return { ...currentStatus }
        },
        createRemotePairing: async (): Promise<RemotePairingCreateResponse> => {
          pairCreateCount += 1
          return {
            pairingToken: "ai4j_pair_demo123",
            expiresAtEpochMs: Date.now() + 300_000,
            pairUrl: "http://192.168.1.108:54358/?pair=ai4j_pair_demo123",
            qrPayload: "http://192.168.1.108:54358/?pair=ai4j_pair_demo123",
          }
        },
        listRemoteDevices: async () => ({ devices }),
        revokeRemoteDevice: async () => ({ ok: true }),
        listRemoteChannels: async () => ({
          channels: [
            { channelId: "feishu", status: "disconnected", reconnectAttempts: 0 },
            { channelId: "dingtalk", status: "connected", reconnectAttempts: 0 },
            { channelId: "telegram", status: "disconnected", reconnectAttempts: 0 },
          ],
        }),
      } as unknown as DesktopDaemonClient

      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <RemoteAccessPanel client={mockClient} connected={true} />
          </I18nextProvider>,
        )
      })
      await flushAsync(4)

      // 1. Default OFF state: one-click enable & pair CTA visible, advanced network collapsed
      expect(container.querySelector('[data-testid="remote-enable-and-pair"]')).not.toBeNull()
      expect(container.querySelector('[data-testid="remote-advanced-network-content"]')).toBeNull()
      expect(container.textContent).toContain("局域网 · 192.168.1.108:54358")

      // IM channels use human-readable names without raw parenthesized IDs
      expect(container.textContent).toContain("飞书")
      expect(container.textContent).toContain("钉钉")
      expect(container.textContent).toContain("Telegram")
      expect(container.textContent).toContain("1/3 在线")
      expect(container.textContent).not.toContain("Feishu WS (feishu)")
      expect(container.textContent).not.toContain("DingTalk Stream (dingtalk)")

      // 2. Clicking one-click "开启并扫码配对" enables remote access AND creates QR in one flow
      await clickNode(container.querySelector('[data-testid="remote-enable-and-pair"]'))
      expect(configCalls).toEqual([{ enabled: true }])
      expect(pairCreateCount).toBe(1)
      expect(container.textContent).toContain("http://192.168.1.108:54358/?pair=ai4j_pair_demo123")
      expect(container.querySelector('[data-testid="remote-pairing-qr"]')).not.toBeNull()

      // 3. Expanding advanced network disclosure reveals LAN chips & tunnel fields
      await clickNode(container.querySelector('[data-testid="remote-advanced-network-toggle"]'))
      const netBody = container.querySelector('[data-testid="remote-advanced-network-content"]')
      expect(netBody).not.toBeNull()
      expect(netBody?.textContent).toContain("192.168.1.108:54358")
      expect(netBody?.textContent).toContain("默认")
    } finally {
      for (const fn of cleanups.reverse()) await fn()
      await i18n.changeLanguage(prevLang)
    }
  })

  test("MobileQuickPairPopover and RemoteAccessPanel satisfy design-token hygiene (zero zinc-*, zero #hex, zero hardcoded CJK)", () => {
    const root = resolve(import.meta.dir, "..")
    for (const rel of [
      "src/components/RemoteAccessPanel.tsx",
      "src/components/workbench/MobileQuickPairPopover.tsx",
      "src/components/workbench/MobileQuickPairPopoverBody.tsx",
      "src/lib/remoteAccessHelpers.ts",
    ]) {
      const src = readFileSync(resolve(root, rel), "utf8")
      expect(/[\u4e00-\u9fff]/.test(src), `${rel} must not contain hardcoded Chinese`).toBe(false)
      expect(/\b(bg|text|border|divide)-zinc-\d{2,3}\b/.test(src), `${rel} must not use raw zinc-*`).toBe(false)
      expect(/#[0-9a-fA-F]{6}\b/.test(src), `${rel} must not contain raw #hex`).toBe(false)
    }
  })
})
