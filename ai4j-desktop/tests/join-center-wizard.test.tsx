import { afterEach, describe, expect, test } from "bun:test"
import React, { act } from "react"
import { I18nextProvider } from "react-i18next"
import { renderToStaticMarkup } from "react-dom/server"
import {
  normalizeGitRemoteIdentity,
  parseInviteInput,
  probeCenterInvite,
  remotesMatchRepository,
  consumeCenterInvite,
} from "../src/lib/centerInviteClient"
import { JoinCenterWizardDialog, type JoinCenterCompleteResult } from "../src/components/center/JoinCenterWizardDialog"
import { MobileLightApprovalView } from "../src/components/center/MobileLightApprovalView"
import { collabJoinEn, collabJoinZh } from "../src/i18n/collabJoinLocales"
import i18n from "../src/i18n"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const defaultLang = i18n.language

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
  await i18n.changeLanguage(defaultLang)
})

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) keys.push(...collectLeafKeys(v as Record<string, unknown>, full))
    else keys.push(full)
  }
  return keys.sort()
}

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

async function typeInto(node: FakeNode | null, value: string) {
  expect(node).not.toBeNull()
  const props = getReactProps(node!) as { onChange?: (e: { target: { value: string } }) => void }
  await act(async () => {
    ;(node as unknown as Record<string, unknown>).value = value
    props.onChange?.({ target: { value } })
  })
}

async function flushEffects(ticks = 6) {
  for (let i = 0; i < ticks; i++) {
    await act(async () => {
      await Promise.resolve()
      await new Promise<void>((r) => (typeof setImmediate === "function" ? setImmediate(r) : setTimeout(r, 0)))
    })
  }
}

function makeFetch(routes: Record<string, unknown>): typeof fetch {
  return (async (url: string) => {
    const key = Object.keys(routes).find((k) => String(url).endsWith(k))
    const body = key ? routes[key] : { ok: false, errorCode: "INVITE_NOT_FOUND", nextStep: "Ask for a new link" }
    return new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } })
  }) as unknown as typeof fetch
}

describe("parseInviteInput and remote normalization", () => {
  test("parses full invite URL with hub + invite query params and bare token", () => {
    const full = parseInviteInput("https://hub.example.com/?invite=tok123&hub=https://center.example.com/")
    expect(full).toEqual({ baseUrl: "https://center.example.com", token: "tok123" })
    const sameHost = parseInviteInput("http://192.168.1.9:8080/join?invite=abc")
    expect(sameHost).toEqual({ baseUrl: "http://192.168.1.9:8080", token: "abc" })
    const hashOnly = parseInviteInput("https://hub.example.com/#invite=hashTok")
    expect(hashOnly).toEqual({ baseUrl: "https://hub.example.com", token: "hashTok" })
    const bare = parseInviteInput("bare-token-value", "http://10.0.0.2:8080/")
    expect(bare).toEqual({ baseUrl: "http://10.0.0.2:8080", token: "bare-token-value" })
    expect(parseInviteInput("   ")).toEqual({ baseUrl: "", token: "" })
  })

  test("normalizes HTTPS and SSH git remotes to one identity", () => {
    const https = normalizeGitRemoteIdentity("https://github.com/Org/Repo.git")
    const ssh = normalizeGitRemoteIdentity("git@github.com:Org/Repo.git")
    const sshUrl = normalizeGitRemoteIdentity("ssh://git@github.com/org/repo")
    expect(https).toBe("github.com/org/repo")
    expect(ssh).toBe(https)
    expect(sshUrl).toBe(https)
    expect(remotesMatchRepository("git@github.com:org/repo.git", "https://github.com/org/repo.git")).toBe(true)
    expect(remotesMatchRepository("https://github.com/org/repo.git", "https://github.com/org/other.git")).toBe(false)
    expect(remotesMatchRepository("", "https://github.com/org/repo.git")).toBe(false)
    expect(normalizeGitRemoteIdentity("not a url")).toBeNull()
  })

  test("probe/consume clients post the invite token to the unified endpoints", async () => {
    const calls: Array<{ url: string; body: Record<string, unknown> }> = []
    const fetchImpl = (async (url: string, init?: RequestInit) => {
      calls.push({ url: String(url), body: JSON.parse(String(init?.body || "{}")) })
      return new Response(JSON.stringify({ ok: true, inviteId: "inv-1" }), { status: 200 })
    }) as unknown as typeof fetch
    const probe = await probeCenterInvite("http://10.0.0.2:8080/", "tok", fetchImpl)
    expect(probe.ok).toBe(true)
    const consumed = await consumeCenterInvite("http://10.0.0.2:8080", { inviteToken: "tok", tenantId: "t1" }, fetchImpl)
    expect(consumed.ok).toBe(true)
    expect(calls[0].url).toBe("http://10.0.0.2:8080/api/harness/invites/probe")
    expect(calls[0].body.inviteToken).toBe("tok")
    expect(calls[1].url).toBe("http://10.0.0.2:8080/api/harness/invites/consume")
    expect(calls[1].body).toEqual({ inviteToken: "tok", tenantId: "t1" })
  })
})

describe("JoinCenterWizardDialog", () => {
  const PROJECTS = [
    { projectId: "orders-api", gitRemotes: ["https://github.com/acme/orders-api.git"], defaultBranch: "main" },
    { projectId: "web-ui", gitRemotes: ["git@github.com:acme/web-ui.git"], defaultBranch: "develop" },
  ]

  test("positive 2-step flow: probe -> SSO consume -> bind project + auto-claim -> onComplete", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const completed: JoinCenterCompleteResult[] = []
    const ssoCalls: string[] = []
    const fetchImpl = makeFetch({
      "/invites/probe": { ok: true, inviteId: "inv-9", centerUrl: "http://10.0.0.5:8080", loopbackWarning: false, authorizedProjects: PROJECTS },
      "/invites/consume": { ok: true, consumed: true, inviteId: "inv-9", centerUrl: "http://10.0.0.5:8080", authorizedProjects: PROJECTS },
    })
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <JoinCenterWizardDialog
            open={true}
            onOpenChange={() => {}}
            fallbackBaseUrl="http://10.0.0.5:8080"
            fetchImpl={fetchImpl}
            localRemotes={{ "orders-api": "git@github.com:acme/orders-api.git" }}
            onTriggerSso={(url) => { ssoCalls.push(url) }}
            onComplete={(r) => { completed.push(r) }}
          />
        </I18nextProvider>,
      )
    })
    await flushEffects()

    await typeInto(container.querySelector('[data-testid="join-invite-input"]'), "http://10.0.0.5:8080/?invite=invite-tok-1")
    await clickNode(container.querySelector('[data-testid="join-probe-btn"]'))
    await flushEffects()
    expect(container.querySelector('[data-testid="join-invite-error"]')).toBeNull()
    expect(container.textContent).toContain("Invite verified")

    await clickNode(container.querySelector('[data-testid="join-consume-btn"]'))
    await flushEffects()
    expect(ssoCalls).toEqual(["http://10.0.0.5:8080"])

    // Step 2: orders-api remote matches via SSH/HTTPS equivalence; web-ui shows guided clone command
    expect(container.querySelector('[data-testid="join-project-matched-orders-api"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="join-project-matched-web-ui"]')).toBeNull()
    expect(container.textContent).toContain("git clone git@github.com:acme/web-ui.git")

    const toggle = container.querySelector('[data-testid="join-autoclaim-toggle"]')
    expect(toggle).not.toBeNull()
    await clickNode(container.querySelector('[data-testid="join-finish-btn"]'))
    await flushEffects()
    expect(completed).toHaveLength(1)
    expect(completed[0].baseUrl).toBe("http://10.0.0.5:8080")
    expect(completed[0].autoClaim).toBe(true)
    expect(completed[0].inviteToken).toBe("invite-tok-1")
    expect(completed[0].projects.map((p) => p.projectId)).toEqual(["orders-api", "web-ui"])
  })

  test.each([
    ["INVITE_EXPIRED", "72-hour"],
    ["INVITE_ALREADY_CONSUMED", "One-time link already used"],
    ["INVITE_REVOKED", "Link was revoked"],
    ["INVITE_FINGERPRINT_MISMATCH", "Hub fingerprint does not match"],
    ["INVITE_CONSUMED", "One-time link already used"],
    ["FINGERPRINT_MISMATCH", "Hub fingerprint does not match"],
    ["INVITE_NOT_FOUND", "invalid or unknown"],
  ])("negative control: %s shows errorCode + actionable nextStep", async (code, expectedHint) => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const fetchImpl = makeFetch({
      "/invites/probe": { ok: false, errorCode: code, message: "rejected" },
    })
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <JoinCenterWizardDialog
            open={true}
            onOpenChange={() => {}}
            fallbackBaseUrl="http://10.0.0.5:8080"
            fetchImpl={fetchImpl}
            onComplete={() => {}}
          />
        </I18nextProvider>,
      )
    })
    await flushEffects()
    await typeInto(container.querySelector('[data-testid="join-invite-input"]'), "bad-token")
    await clickNode(container.querySelector('[data-testid="join-probe-btn"]'))
    await flushEffects()
    const errBox = container.querySelector('[data-testid="join-invite-error"]')
    expect(errBox).not.toBeNull()
    const text = errBox!.textContent
    expect(text).toContain(code)
    expect(text).toContain(expectedHint)
    // Consume button stays disabled until a valid probe succeeds
    const consumeProps = getReactProps(container.querySelector('[data-testid="join-consume-btn"]')!)
    expect(consumeProps.disabled).toBe(true)
  })

  test("negative control: loopback 127.0.0.1 invite surfaces a prominent warning banner", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const fetchImpl = makeFetch({
      "/invites/probe": { ok: true, inviteId: "inv-1", centerUrl: "http://127.0.0.1:8080", loopbackWarning: true, authorizedProjects: PROJECTS },
    })
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <JoinCenterWizardDialog
            open={true}
            onOpenChange={() => {}}
            fallbackBaseUrl="http://127.0.0.1:8080"
            fetchImpl={fetchImpl}
            onComplete={() => {}}
          />
        </I18nextProvider>,
      )
    })
    await flushEffects()
    await typeInto(container.querySelector('[data-testid="join-invite-input"]'), "loop-token")
    await clickNode(container.querySelector('[data-testid="join-probe-btn"]'))
    await flushEffects()
    const banner = container.querySelector('[data-testid="join-loopback-warning"]')
    expect(banner).not.toBeNull()
    expect(banner!.textContent).toContain("127.0.0.1")
    expect(banner!.textContent.toLowerCase()).toContain("mesh")
  })
})

describe("MobileLightApprovalView", () => {
  const nodes = [
    { nodeId: "n-online", label: "laptop-a", status: "online" as const, latencyMs: 12 },
    { nodeId: "n-busy", label: "laptop-b", status: "busy" as const, latencyMs: 48 },
    { nodeId: "n-off", label: "laptop-c", status: "offline" as const, latencyMs: null },
  ]

  test("renders all three crisp panels and handles approve/consent/reject callbacks", async () => {
    await i18n.changeLanguage("en")
    const { container, root } = installTestDom(cleanups)
    const calls: string[] = []
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <MobileLightApprovalView
            approvals={[
              { id: "a1", title: "Approve PR #12", kind: "approval" },
              { id: "a2", title: "Allow remote steer", kind: "consent" },
            ]}
            nodes={nodes}
            activity={[{ id: "act1", text: "laptop-b finished task", time: "2m" }]}
            onApprove={(id) => calls.push(`approve:${id}`)}
            onConsent={(id) => calls.push(`consent:${id}`)}
            onReject={(id) => calls.push(`reject:${id}`)}
          />
        </I18nextProvider>,
      )
    })
    await flushEffects()
    expect(container.querySelector('[data-testid="mobile-needs-you-panel"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="mobile-nodes-panel"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="mobile-activity-panel"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="mobile-approval-item-a1"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="mobile-node-pill-n-online"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="mobile-activity-panel"]')!.textContent).toContain("laptop-b finished task")

    await clickNode(container.querySelector('[data-testid="mobile-approve-a1"]'))
    await clickNode(container.querySelector('[data-testid="mobile-approve-a2"]'))
    await clickNode(container.querySelector('[data-testid="mobile-reject-a1"]'))
    expect(calls).toEqual(["approve:a1", "consent:a2", "reject:a1"])
  })

  test("390px mobile viewport: overflow-x-hidden container, no fixed desktop widths, 44px touch targets", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <MobileLightApprovalView
          approvals={[{ id: "a1", title: "Approve PR #12", kind: "approval" }]}
          nodes={nodes}
          activity={[{ id: "act1", text: "done", time: "1m" }]}
        />
      </I18nextProvider>,
    )
    expect(html).toContain("overflow-x-hidden")
    expect(html).toContain("max-w-[430px]")
    expect(html).not.toContain("min-w-[")
    expect(html).not.toMatch(/(?<!max-)w-\[\d{3,}px\]/)
    expect(html).toContain("min-h-[44px]")
    // no raw 12px utility that affects the desktopText12Count ratchet
    expect(html).not.toContain("text-[12px]")
  })

  test("locales keep strict 1:1 zh/en parity and avoid forbidden zh-CN terms", () => {
    expect(collectLeafKeys(collabJoinZh as Record<string, unknown>)).toEqual(
      collectLeafKeys(collabJoinEn as Record<string, unknown>),
    )
    const zhText = JSON.stringify(collabJoinZh)
    for (const banned of ["贾维斯", "CEO", "台账"]) {
      expect(zhText).not.toContain(banned)
    }
    expect(i18n.exists("collabJoin.title")).toBe(true)
    expect(i18n.exists("mobileApproval.needsYou")).toBe(true)
  })
})


