import { afterEach, describe, expect, test } from "bun:test"
import React, { act } from "react"
import { I18nextProvider } from "react-i18next"
import { HarnessCenterClient, type CenterSseSubscriptionHandle, type CenterSseSubscriptionOptions } from "../src/api/centerClient"
import type { AuthMethodsDiscoveryResponse } from "../src/api/centerTypes"
import { CenterOpsPanel } from "../src/components/control-plane/CenterOpsPanel"
import i18n from "../src/i18n"
import type { CenterConnectivityStatus } from "../src/lib/centerIsolation"
import { type FakeNode, installTestDom as baseInstallTestDom } from "./helpers/minimalDom"

function installTestDom(cleanups: Array<() => Promise<void>>) {
  const ctx = baseInstallTestDom(cleanups)
  const origCreateElement = ctx.doc.createElement
  ctx.doc.createElement = (tag: string) => {
    const node = origCreateElement(tag)
    Object.defineProperty(node, "options", {
      get: () => node.childNodes.filter((c) => c.nodeType === 1 && c.tagName === "OPTION"),
      configurable: true,
    })
    return node
  }
  return ctx
}

function jsonResp(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

function deferred<T = void>() {
  let resolve!: (value: T | PromiseLike<T>) => void
  const promise = new Promise<T>((res) => {
    resolve = res
  })
  return { promise, resolve }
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
      ;(props.onClick as (ev: unknown) => void)({
        preventDefault() {},
        stopPropagation() {},
        target: node,
        currentTarget: node,
      })
    } else {
      node!.click()
    }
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

const LOCAL_DISCOVERY: AuthMethodsDiscoveryResponse = {
  multiTenant: true,
  minEdgeProtocolVersion: 1,
  currentEdgeProtocolVersion: 1,
  methods: [
    {
      providerId: "local",
      displayName: "Local Owner",
      authMode: "LOCAL_SINGLE_OWNER",
      loginSupported: true,
      logoutSupported: true,
      tokenRevocationSupported: true,
      directorySupported: false,
      multiTenantSupported: true,
      loginFields: [],
      metadata: {},
    },
  ],
}

interface SseSpy {
  subscribeCalls: number
  closeCalls: number
  activeHandles: number
  restore: () => void
}

function spySubscribeEvents(): SseSpy {
  const orig = HarnessCenterClient.prototype.subscribeEvents
  const spy: SseSpy = {
    subscribeCalls: 0,
    closeCalls: 0,
    activeHandles: 0,
    restore() {
      HarnessCenterClient.prototype.subscribeEvents = orig
    },
  }
  HarnessCenterClient.prototype.subscribeEvents = function patchedSubscribe(
    this: HarnessCenterClient,
    options: CenterSseSubscriptionOptions,
  ): CenterSseSubscriptionHandle {
    spy.subscribeCalls += 1
    spy.activeHandles += 1
    let closed = false
    options.onStatusChange?.("connected")
    return {
      close() {
        if (closed) return
        closed = true
        spy.closeCalls += 1
        spy.activeHandles -= 1
        options.onStatusChange?.("disconnected")
      },
      getLastSeq: () => 0,
      getStats: () => ({
        lastSeq: 0,
        activeConnections: closed ? 0 : 1,
        droppedCrossProjectCount: 0,
        droppedStaleCount: 0,
        resyncCount: 0,
      }),
      applySnapshotWatermark: () => {},
    }
  }
  return spy
}

function makeCenterFetch(opts: {
  baseUrl: string
  tenantId: string
  worksGate?: { current: Promise<void> | null }
  failNetwork?: { current: boolean }
}): typeof fetch {
  return (async (input: RequestInfo | URL) => {
    const url = String(input)
    if (opts.failNetwork?.current && url.startsWith(opts.baseUrl)) {
      throw new TypeError("Failed to fetch")
    }
    if (url.includes("/auth/methods")) return jsonResp(LOCAL_DISCOVERY)
    if (url.includes("/auth/login")) {
      return jsonResp({
        principal: { principalId: "human:owner", tenantId: opts.tenantId, displayName: "Owner", roles: ["ADMIN"] },
        accessToken: "tok-live-1",
        tokenType: "Bearer",
      })
    }
    if (url.includes("/auth/me")) {
      return jsonResp({ principalId: "human:owner", tenantId: opts.tenantId, displayName: "Owner", roles: ["ADMIN"] })
    }
    if (url.includes("/auth/directory/departments")) {
      return jsonResp({ tenantId: opts.tenantId, departments: [] })
    }
    if (url.includes("/works")) {
      if (opts.worksGate?.current) await opts.worksGate.current
      return jsonResp({ items: [], nextCursor: null, hasMore: false })
    }
    if (url.includes("/tasks") || url.includes("/executions")) {
      return jsonResp({ items: [], nextCursor: null, hasMore: false })
    }
    if (url.includes("/agenda")) {
      return jsonResp({ actorId: "human:owner", awaitingRuling: [], answeredPendingFollowUp: [] })
    }
    if (url.includes("/nodes")) return jsonResp([])
    return jsonResp({})
  }) as typeof fetch
}

describe("CenterOpsPanel SSE subscription lifecycle on connectivity transitions", () => {
  const cleanups: Array<() => Promise<void>> = []

  afterEach(async () => {
    while (cleanups.length > 0) {
      await cleanups.pop()!()
    }
  })

  test("handleLogin transition undefined -> connected keeps single SSE subscription without teardown or reconnect", async () => {
    const { doc, root } = installTestDom(cleanups)
    const sse = spySubscribeEvents()
    const origFetch = globalThis.fetch
    const firstPagesGate = deferred<void>()
    const worksGate = { current: firstPagesGate.promise as Promise<void> | null }
    globalThis.fetch = makeCenterFetch({ baseUrl: "https://hub-ha.test", tenantId: "tenant-ha", worksGate })
    cleanups.push(async () => {
      globalThis.fetch = origFetch
      sse.restore()
    })

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <CenterOpsPanel
            webHostedMode
            initialAuthDiscovery={LOCAL_DISCOVERY}
            initialProfiles={[
              { id: "hub-ha", name: "Hub HA", baseUrl: "https://hub-ha.test", basePath: "/api/harness", tenantId: "tenant-ha" },
            ]}
            onToast={() => {}}
          />
        </I18nextProvider>,
      )
    })
    await flushEffects(3)
    expect(sse.subscribeCalls).toBe(0)
    expect(doc.querySelector('[data-testid="multi-center-pill-hub-ha"]')?.getAttribute("data-connectivity")).toBe("unknown")

    // Trigger login: hydratePrincipal sets principal (opens SSE #1 while connectivity is still undefined),
    // while loadInitialPages waits on firstPagesGate before marking connectivity "connected".
    await clickNode(doc.querySelector('[data-testid="center-auth-submit"]'))
    await flushEffects(5)
    expect(sse.subscribeCalls).toBe(1)
    expect(sse.closeCalls).toBe(0)
    expect(sse.activeHandles).toBe(1)
    expect(doc.querySelector('[data-testid="multi-center-pill-hub-ha"]')?.getAttribute("data-connectivity")).toBe("unknown")

    // Release initial page load -> markConnectivity("hub-ha", "connected") fires (undefined -> "connected").
    worksGate.current = null
    firstPagesGate.resolve()
    await flushEffects(6)

    expect(doc.querySelector('[data-testid="multi-center-pill-hub-ha"]')?.getAttribute("data-connectivity")).toBe("connected")
    expect(sse.subscribeCalls).toBe(1)
    expect(sse.closeCalls).toBe(0)
    expect(sse.activeHandles).toBe(1)
  })

  test("degraded/unknown -> connected preserves SSE, while disconnected closes it and recovery reconnects once", async () => {
    for (const initialStatus of ["unknown", "degraded"] as Array<CenterConnectivityStatus | "degraded">) {
      const { doc, root } = installTestDom(cleanups)
      const sse = spySubscribeEvents()
      const origFetch = globalThis.fetch
      const pagesGate = deferred<void>()
      const worksGate = { current: pagesGate.promise as Promise<void> | null }
      const failNetwork = { current: false }
      globalThis.fetch = makeCenterFetch({
        baseUrl: "https://center-a.test",
        tenantId: "tenant-a",
        worksGate,
        failNetwork,
      })
      cleanups.push(async () => {
        globalThis.fetch = origFetch
        sse.restore()
      })

      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <CenterOpsPanel
              initialAuthDiscovery={LOCAL_DISCOVERY}
              initialConnectivityByCenter={{ "center-a": initialStatus as CenterConnectivityStatus }}
              initialProfiles={[
                {
                  id: "center-a",
                  name: "Center A",
                  baseUrl: "https://center-a.test",
                  basePath: "/api/harness",
                  tenantId: "tenant-a",
                  accessToken: "tok-a",
                },
              ]}
              onToast={() => {}}
            />
          </I18nextProvider>,
        )
      })
      await flushEffects(5)

      // Principal hydrated while connectivity is still "unknown" or "degraded" -> SSE #1 opens once
      expect(sse.subscribeCalls).toBe(1)
      expect(sse.closeCalls).toBe(0)
      expect(sse.activeHandles).toBe(1)

      // Initial pages complete -> connectivity transitions to "connected"; SSE #1 MUST stay open
      worksGate.current = null
      pagesGate.resolve()
      await flushEffects(6)
      expect(doc.querySelector('[data-testid="multi-center-pill-center-a"]')?.getAttribute("data-connectivity")).toBe("connected")
      expect(sse.subscribeCalls).toBe(1)
      expect(sse.closeCalls).toBe(0)
      expect(sse.activeHandles).toBe(1)

      // Network drops -> connectivity transitions "connected" -> "disconnected"; SSE #1 MUST close
      failNetwork.current = true
      await clickNode(doc.querySelector('[data-testid="center-refresh-btn"]'))
      await flushEffects(6)
      expect(doc.querySelector('[data-testid="multi-center-pill-center-a"]')?.getAttribute("data-connectivity")).toBe("disconnected")
      expect(doc.querySelector('[data-testid="center-ledger-disconnected"]')).not.toBeNull()
      expect(sse.subscribeCalls).toBe(1)
      expect(sse.closeCalls).toBe(1)
      expect(sse.activeHandles).toBe(0)

      // Network recovers -> connectivity transitions "disconnected" -> "connected"; SSE #2 MUST reconnect
      failNetwork.current = false
      await clickNode(doc.querySelector('[data-testid="center-refresh-btn"]'))
      await flushEffects(6)
      expect(doc.querySelector('[data-testid="multi-center-pill-center-a"]')?.getAttribute("data-connectivity")).toBe("connected")
      expect(doc.querySelector('[data-testid="center-ledger-disconnected"]')).toBeNull()
      expect(sse.subscribeCalls).toBe(2)
      expect(sse.closeCalls).toBe(1)
      expect(sse.activeHandles).toBe(1)

      while (cleanups.length > 0) {
        await cleanups.pop()!()
      }
    }
  })
})
