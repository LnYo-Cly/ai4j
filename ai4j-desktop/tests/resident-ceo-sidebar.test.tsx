import { afterEach, describe, expect, mock, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import { HttpStatusError, type HttpTransport } from "../src/api/http"
import { ResidentCeoSidebarEntry } from "../src/components/workbench/ResidentCeoSidebarEntry"
import i18n from "../src/i18n"
import { residentCeoEn, residentCeoZh } from "../src/i18n/residentCeoLocales"
import {
  createMemoryStorage,
  createResidentCeoClient,
  isResidentCeoFallbackError,
} from "../src/lib/residentCeoClient"
import {
  defaultResidentCeoProfile,
  normalizePolicyMode,
  normalizeResidentCeoProfile,
  normalizeResidentCeoProposalList,
  type ResidentCeoClient,
  type ResidentCeoProfile,
  type ResidentCeoProposal,
} from "../src/lib/residentCeoTypes"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const defaultLang = i18n.language

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
  if (i18n.language !== defaultLang) await i18n.changeLanguage(defaultLang)
})

function getReactProps(node: FakeNode): Record<string, unknown> {
  const key = Object.keys(node).find((k) => k.startsWith("__reactProps$"))
  return key ? ((node as unknown as Record<string, unknown>)[key] as Record<string, unknown>) : {}
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  await act(async () => {
    const props = getReactProps(node!)
    if (typeof props.onClick === "function") {
      ;(props.onClick as (ev: unknown) => void)({ preventDefault() {}, stopPropagation() {}, target: node, currentTarget: node })
    } else {
      node!.click()
    }
  })
}

async function changeNode(node: FakeNode | null, value: string) {
  expect(node).not.toBeNull()
  await act(async () => {
    const props = getReactProps(node!)
    ;(props.onChange as (ev: { target: { value: string } }) => void)({ target: { value } })
  })
}

async function flushEffects(ticks = 5) {
  for (let i = 0; i < ticks; i++) {
    await act(async () => {
      await Promise.resolve()
      await new Promise<void>((r) => (typeof setImmediate === "function" ? setImmediate(r) : setTimeout(r, 0)))
    })
  }
}

function profile(overrides: Partial<ResidentCeoProfile> = {}): ResidentCeoProfile {
  return {
    ...defaultResidentCeoProfile("/ws/orders"),
    status: "running",
    policy: "approval-gated",
    trustedSenders: [{ senderId: "human:bob", displayName: "Bob", trustLevel: "manual" }],
    lastWakeReceipt: { atEpochMs: 1_700_000_000_000, summary: "woke for peer proposal", trigger: "peer_request" },
    sessionId: "rc-session-1",
    source: "server",
    ...overrides,
  }
}

describe("Resident CEO trust policy client & local fallback", () => {
  test("falls back locally on 404/offline with persisted policy, trusted senders, reset and proposal state", async () => {
    const storage = createMemoryStorage()
    const transport: HttpTransport = {
      request: async () => { throw new HttpStatusError(404, "Not Found") },
    }
    const client = createResidentCeoClient(transport, { storage, now: () => 1234 })
    expect(isResidentCeoFallbackError(new HttpStatusError(404, "Not Found"))).toBe(true)
    expect(isResidentCeoFallbackError(new TypeError("Failed to fetch"))).toBe(true)
    expect(isResidentCeoFallbackError(new HttpStatusError(500, "boom"))).toBe(false)

    const initial = await client.getProfile("/ws/orders")
    expect(initial.source).toBe("local-fallback")
    expect(initial.policy).toBe("approval-gated")
    expect(initial.sandboxMode).toBe("read-only")

    const saved = await client.saveProfile({
      workspacePath: "/ws/orders",
      policy: "advisory-only",
      trustedSenders: [{ senderId: "human:bob", displayName: "Bob", trustLevel: "auto-delegate" }],
    })
    expect(saved.policy).toBe("advisory-only")
    expect(saved.trustedSenders).toEqual([{ senderId: "human:bob", displayName: "Bob", trustLevel: "auto-delegate" }])

    const reloaded = await client.getProfile("/ws/orders")
    expect(reloaded.policy).toBe("advisory-only")
    expect(reloaded.trustedSenders).toHaveLength(1)

    const trusted = await client.trustSender({ workspacePath: "/ws/orders", senderId: "human:alice", displayName: "Alice", trustLevel: "auto-delegate" })
    expect(trusted.trustedSenders.map((s) => s.senderId).sort()).toEqual(["human:alice", "human:bob"])

    const reset = await client.resetSession("/ws/orders")
    expect(reset.sessionId).toBeNull()
    expect(reset.status).toBe("sleeping")
    expect(reset.lastWakeReceipt?.trigger).toBe("manual_reset")

    const proposals = await client.listProposals("/ws/orders")
    expect(proposals.proposals).toEqual([])
    await expect(client.rejectProposal("p-1", "   ", "/ws/orders")).rejects.toThrow("Rejection reason is required")
  })

  test("talks to the resident CEO HTTP routes when available and normalizes payloads", async () => {
    const calls: Array<{ method: string; path: string; body?: unknown }> = []
    const transport: HttpTransport = {
      request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
        calls.push({ method, path, body })
        if (method === "GET" && path.startsWith("/harness/resident-ceo/profile")) {
          return { profile: { workspacePath: "/ws/orders", policy: "advisory-only", status: "running", sandboxMode: "read-only", trustedSenders: [{ senderId: "human:bob", trustLevel: "auto-delegate" }], lastWakeReceipt: { summary: "woke" } } } as T
        }
        if (method === "POST" && path === "/harness/resident-ceo/profile") {
          return { profile: { workspacePath: "/ws/orders", policy: "approval-gated", status: "sleeping", trustedSenders: [] } } as T
        }
        if (method === "POST" && path === "/harness/resident-ceo/reset") {
          return { profile: { workspacePath: "/ws/orders", policy: "approval-gated", status: "sleeping", trustedSenders: [], lastWakeReceipt: { trigger: "manual_reset" } } } as T
        }
        if (method === "GET" && path.startsWith("/harness/resident-ceo/proposals")) {
          return { proposals: [{ proposalId: "p-1", senderId: "human:bob", senderDisplayName: "Bob", title: "Delegate fix", intent: "Fix retry", riskTier: "TIER_1", status: "OPEN", overlaps: [] }, { id: "p-2", title: "No id field", tier: 1 }] } as T
        }
        if (method === "POST" && path === "/harness/resident-ceo/proposals/p-1/approve") {
          return { proposal: { proposalId: "p-1", status: "APPROVED", targetNodeId: "edge-2" } } as T
        }
        if (method === "POST" && path === "/harness/resident-ceo/proposals/p-1/reject") {
          return { proposal: { proposalId: "p-1", status: "REJECTED", reason: "not now" } } as T
        }
        throw new HttpStatusError(404, "Not Found")
      },
    }
    const client = createResidentCeoClient(transport, { storage: createMemoryStorage() })

    const fetched = await client.getProfile("/ws/orders")
    expect(fetched.source).toBe("server")
    expect(fetched.policy).toBe("advisory-only")
    expect(fetched.lastWakeReceipt?.summary).toBe("woke")
    expect(calls[0]).toEqual({ method: "GET", path: "/harness/resident-ceo/profile?workspacePath=%2Fws%2Forders", body: undefined })

    const saved = await client.saveProfile({ workspacePath: "/ws/orders", policy: "approval-gated", trustedSenders: [] })
    expect(saved.policy).toBe("approval-gated")

    const reset = await client.resetSession("/ws/orders")
    expect(reset.lastWakeReceipt?.trigger).toBe("manual_reset")

    const list = await client.listProposals("/ws/orders")
    expect(list.proposals).toHaveLength(2)
    expect(list.proposals[1]).toMatchObject({ proposalId: "p-2", riskTier: "TIER_1" })

    const approved = await client.approveProposal("p-1", { workspacePath: "/ws/orders", targetNodeId: "edge-2", agentId: "agent-7" })
    expect(approved?.status).toBe("APPROVED")
    const approveCall = calls.find((c) => c.path === "/harness/resident-ceo/proposals/p-1/approve")
    expect(approveCall?.body).toEqual({ workspacePath: "/ws/orders", targetNodeId: "edge-2", agentId: "agent-7" })

    const rejected = await client.rejectProposal("p-1", "not now", "/ws/orders")
    expect(rejected?.status).toBe("REJECTED")
    const rejectCall = calls.find((c) => c.path === "/harness/resident-ceo/proposals/p-1/reject")
    expect(rejectCall?.body).toEqual({ workspacePath: "/ws/orders", reason: "not now" })
  })

  test("normalizers accept tolerant payload shapes and zh/en residentCeo locale keys stay 1:1", () => {
    expect(normalizePolicyMode("advisory")).toBe("advisory-only")
    expect(normalizePolicyMode("unknown")).toBe("approval-gated")
    const normalized = normalizeResidentCeoProfile({ policyMode: "advisory_only", sandboxMode: "READ_ONLY", trustedSenders: [{ id: "human:bob", level: "auto" }, { nope: true }] }, "/ws/x")
    expect(normalized.policy).toBe("advisory-only")
    expect(normalized.trustedSenders).toEqual([{ senderId: "human:bob", displayName: null, trustLevel: "auto-delegate" }])
    expect(normalizeResidentCeoProposalList([{ id: "p1", request: "do", nodeId: "n1" }]).proposals[0]).toMatchObject({ proposalId: "p1", intent: "do", targetNodeId: "n1" })

    const zhKeys = Object.keys(residentCeoZh.residentCeo).sort()
    const enKeys = Object.keys(residentCeoEn.residentCeo).sort()
    expect(zhKeys).toEqual(enKeys)
    for (const key of zhKeys) {
      expect(String(residentCeoZh.residentCeo[key]).trim().length).toBeGreaterThan(0)
      expect(String(residentCeoEn.residentCeo[key]).trim().length).toBeGreaterThan(0)
    }
  })
})

describe("ResidentCeoSidebarEntry pinned workspace row", () => {
  test("LeftSidebar pins the Resident CEO entry at the top of each workspace expansion", () => {
    const src = readFileSync(resolve(import.meta.dir, "../src/components/LeftSidebar.tsx"), "utf8")
    expect(src).toContain('import { ResidentCeoSidebarEntry } from "@/components/workbench/ResidentCeoSidebarEntry"')
    const entryIdx = src.indexOf("<ResidentCeoSidebarEntry")
    const sessionListIdx = src.indexOf('renderSessionListBlock(targetWs, active, "sidebar.noHistorySessions")')
    expect(entryIdx).toBeGreaterThan(-1)
    expect(sessionListIdx).toBeGreaterThan(entryIdx)
  })

  test("renders read-only sandbox badge, status, policy and last wake receipt, and manages policy + trustedSenders", async () => {
    await i18n.changeLanguage("en")
    const { doc, container, root } = installTestDom(cleanups)
    const saved: Array<{ policy: string; trustedSenders: unknown[] }> = []
    let resetCalls = 0
    const fakeClient: ResidentCeoClient = {
      getProfile: async () => profile(),
      saveProfile: async (input) => { saved.push({ policy: input.policy, trustedSenders: input.trustedSenders }); return profile({ policy: input.policy, trustedSenders: input.trustedSenders as never }) },
      resetSession: async () => { resetCalls += 1; return profile({ status: "sleeping", sessionId: null }) },
      listProposals: async () => ({ proposals: [] }),
      approveProposal: async () => null,
      rejectProposal: async () => null,
      trustSender: async () => profile(),
    }
    const toasts: string[] = []
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <ResidentCeoSidebarEntry client={fakeClient} workspacePath="/ws/orders" initialProfile={profile()} onToast={(m) => toasts.push(m)} />
        </I18nextProvider>,
      )
    })

    const entry = container.querySelector('[data-testid="sidebar-resident-ceo-entry"]')
    expect(entry).not.toBeNull()
    expect(entry?.textContent).toContain("Resident CEO")
    expect(container.querySelector('[data-testid="resident-ceo-sandbox-badge"]')?.textContent).toContain("Read-only sandbox")
    expect(container.querySelector('[data-testid="resident-ceo-status"]')?.textContent).toContain("Running")
    expect(container.querySelector('[data-testid="resident-ceo-policy-badge"]')?.textContent).toContain("Approval gated")
    expect(container.querySelector('[data-testid="resident-ceo-last-wake"]')?.textContent).toContain("woke for peer proposal")

    await clickNode(container.querySelector('[data-testid="resident-ceo-reset-btn"]'))
    await flushEffects()
    expect(resetCalls).toBe(1)
    expect(toasts).toContain("Resident CEO session reset")

    await clickNode(container.querySelector('[data-testid="resident-ceo-policy-settings-btn"]'))
    await flushEffects()
    const dialog = doc.querySelector('[data-testid="resident-ceo-policy-dialog"]')
    expect(dialog).not.toBeNull()

    await clickNode(doc.querySelector('[data-testid="resident-ceo-policy-advisory-only"]'))
    await changeNode(doc.querySelector('[data-testid="trusted-sender-id-input"]'), "human:carol")
    await changeNode(doc.querySelector('[data-testid="trusted-sender-name-input"]'), "Carol")
    await clickNode(doc.querySelector('[data-testid="trusted-sender-add"]'))
    await flushEffects()
    expect(doc.querySelector('[data-testid="trusted-sender-row-human:carol"]')).not.toBeNull()

    await clickNode(doc.querySelector('[data-testid="resident-ceo-policy-save"]'))
    await flushEffects()
    expect(saved).toHaveLength(1)
    expect(saved[0].policy).toBe("advisory-only")
    expect(saved[0].trustedSenders).toEqual([
      { senderId: "human:bob", displayName: "Bob", trustLevel: "manual" },
      { senderId: "human:carol", displayName: "Carol", trustLevel: "manual" },
    ])
    expect(toasts).toContain("Resident CEO policy updated")
    expect(container.querySelector('[data-testid="resident-ceo-policy-badge"]')?.textContent).toContain("Advisory only")
  })

  test("advisory-only mode is clearly labeled in static render", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ResidentCeoSidebarEntry client={undefined} workspacePath="/ws/orders" initialProfile={profile({ policy: "advisory-only", status: "sleeping" })} />
      </I18nextProvider>,
    )
    expect(html).toContain("sidebar-resident-ceo-entry")
    expect(html).toContain('data-policy="advisory-only"')
    expect(html).toContain('data-testid="resident-ceo-toggle"')
    expect(html).not.toMatch(/<details[^>]*\sopen[ =>]/)
    expect(html).toContain("仅建议")
    expect(html).toContain("只读沙箱")
    expect(html).toContain("休眠中")
  })
})
