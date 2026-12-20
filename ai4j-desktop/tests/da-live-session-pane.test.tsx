import { afterEach, beforeEach, describe, expect, mock, test } from "bun:test"
import React, { act } from "react"

// Radix resolves `useLayoutEffect` to a no-op when it is imported before a DOM exists; the fake DOM
// installs globals later, so pin it to `useEffect` (same trick as overview-side-panel.test.tsx).
mock.module("@radix-ui/react-use-layout-effect", () => ({ useLayoutEffect: React.useEffect }))

import { createDaSessionClient, readDaSessionError, type DaSessionSummary } from "../src/api/daSessionClient"
import { HttpStatusError } from "../src/api/http"
import { dispatchPluginA2uiAction } from "../src/components/ai/tools/PluginToolCard"
import { DaLiveSessionPane } from "../src/components/workbench/DaLiveSessionPane"
import i18n from "../src/i18n"
import { getDaSessionCopy, type DaSessionLocale } from "../src/i18n/daSessionLocales"
import { requestDaSessionFocus, takePendingDaSessionFocus } from "../src/lib/daSessionFocus"
import { extractPluginA2uiSurface } from "../src/lib/pluginToolParser"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const BASE_URL = "http://127.0.0.1:8791/api"
const PNG_BASE64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

afterEach(async () => {
  while (cleanups.length > 0) await cleanups.pop()?.()
  takePendingDaSessionFocus()
})

beforeEach(() => {
  takePendingDaSessionFocus()
})

const paneLocale = (): DaSessionLocale => ((i18n.language || "").toLowerCase().startsWith("en") ? "en" : "zh-CN")
const copy = () => getDaSessionCopy(paneLocale())

interface RecordedCall {
  method: string
  path: string
  body: Record<string, unknown> | undefined
  headers: Record<string, string>
  workspace: string | null
}

interface StubState {
  paused: boolean
  attached: boolean
  frame: "ok" | "missing"
  exportExists: boolean
}

function jsonResponse(status: number, body: unknown): Response {
  const raw = JSON.stringify(body ?? {})
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: `HTTP ${status}`,
    headers: { get: (name: string) => (name.toLowerCase() === "content-type" ? "application/json" : null) },
    text: async () => raw,
  } as unknown as Response
}

/** In-memory stand-in for the controlled `/harness/da-sessions` proxy exposed by `ai4j-cli`. */
function createDaemonStub(sessions: DaSessionSummary[], overrides: Partial<StubState> = {}) {
  const state: StubState = { paused: false, attached: false, frame: "ok", exportExists: false, ...overrides }
  const calls: RecordedCall[] = []
  const listSessions = () => sessions.map((s) => ({ ...s, paused_for_human: state.paused, bridge_attached: state.attached }))
  const fetchImpl = (async (input: unknown, init?: { method?: string; body?: unknown; headers?: Record<string, string> }) => {
    const url = new URL(String(input))
    const method = String(init?.method ?? "GET")
    const rest = /\/harness\/da-sessions(\/.*)?$/.exec(url.pathname)?.[1] ?? ""
    const body = typeof init?.body === "string" && init.body ? (JSON.parse(init.body) as Record<string, unknown>) : undefined
    calls.push({ method, path: rest, body, headers: init?.headers ?? {}, workspace: url.searchParams.get("workspace") })
    const sessionId = rest.split("/")[1] ?? ""
    const base = sessions.find((s) => s.session_id === sessionId) ?? { session_id: sessionId }
    const statusOf = () => ({
      ok: true,
      known: true,
      session_id: sessionId,
      url: base.url ?? "https://example.test/login",
      title: base.title ?? "Example",
      paused_for_human: state.paused,
      bridge_attached: state.attached,
      bridge_ready: state.attached,
      managed: state.attached,
      preview_available: state.frame === "ok",
    })
    if (method === "GET" && rest === "") return jsonResponse(200, { ok: true, workspace: url.searchParams.get("workspace") ?? "", backend: "da", sessions: listSessions() })
    if (rest === `/${sessionId}/status`) return jsonResponse(200, statusOf())
    if (rest === `/${sessionId}/frame`) {
      if (state.frame === "missing") return jsonResponse(404, { error: "no sanitized frame yet", errorCode: "FRAME_NOT_AVAILABLE" })
      return jsonResponse(200, { ok: true, session_id: sessionId, content_type: "image/png", png_base64: PNG_BASE64, meta: { steps: [{ title: "open https://example.test/login", status: "ok" }, { name: "type username", status: "pending" }] } })
    }
    if (rest === `/${sessionId}/preview`) {
      return jsonResponse(200, { ok: true, session_id: sessionId, available: true, frame_available: state.frame === "ok", meta: { steps: ["preview-only step"] } })
    }
    if (rest === `/${sessionId}/bridge/start`) {
      state.attached = true
      return jsonResponse(200, statusOf())
    }
    if (rest === `/${sessionId}/pause`) {
      state.paused = true
      return jsonResponse(200, statusOf())
    }
    if (rest === `/${sessionId}/resume`) {
      state.paused = false
      return jsonResponse(200, statusOf())
    }
    if (rest === `/${sessionId}/input`) {
      if (!state.paused) return jsonResponse(409, { error: "session is not paused for human", errorCode: "INPUT_REQUIRES_TAKEOVER" })
      return jsonResponse(200, { ok: true, session_id: sessionId, forwarded: true, paused_for_human: true })
    }
    if (rest === `/${sessionId}/export`) {
      if (state.exportExists && body?.overwrite !== true) {
        return jsonResponse(409, { error: "export target already exists", errorCode: "EXPORT_TARGET_EXISTS" })
      }
      state.exportExists = true
      return jsonResponse(200, { ok: true, session_id: sessionId, exported: true, path: String(body?.path ?? `.da/exports/${sessionId}.yaml`), bytes: 128, tokens_used: 0 })
    }
    return jsonResponse(404, { error: `unhandled ${method} ${rest}`, errorCode: "NOT_FOUND" })
  }) as unknown as typeof fetch
  return { fetchImpl, calls, state }
}

const transport = {
  getTarget: () => ({ baseUrl: BASE_URL, isLocal: true }),
  getWorkspace: () => "G:/ws/ai4j-sdk",
  getAuthToken: () => "daemon-token",
}

async function renderPane(sessions: DaSessionSummary[], overrides: Partial<StubState> = {}) {
  const stub = createDaemonStub(sessions, overrides)
  const savedFetch = globalThis.fetch
  globalThis.fetch = stub.fetchImpl
  cleanups.push(() => { globalThis.fetch = savedFetch })
  const dom = installTestDom(cleanups)
  await act(async () => { dom.root.render(<DaLiveSessionPane client={transport} />) })
  await settle()
  return { ...dom, stub }
}

async function settle(rounds = 4) {
  for (let i = 0; i < rounds; i++) {
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 5)) })
  }
}

async function click(node: FakeNode | null) {
  if (!node) throw new Error("Expected a clickable node")
  await act(async () => { node.click() })
  await settle(2)
}

async function waitFor(find: () => FakeNode | null, rounds = 20): Promise<FakeNode | null> {
  for (let i = 0; i < rounds; i++) {
    const node = find()
    if (node) return node
    await settle(1)
  }
  return find()
}

/**
 * Drives a controlled input through its real `onChange` handler. The fake DOM has no browser input
 * pipeline, so this uses the same `__reactProps$` shortcut as the other desktop tests.
 */
async function typeInto(node: FakeNode | null, value: string) {
  if (!node) throw new Error("Expected an input node")
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  const props = key ? (rec[key] as { onChange?: (ev: { target: { value: string } }) => void }) : undefined
  if (!props?.onChange) throw new Error("Expected a React onChange handler")
  await act(async () => { props.onChange?.({ target: { value } }) })
  await settle(1)
}

const SESSIONS: DaSessionSummary[] = [
  { session_id: "s-1", url: "https://example.test/login", title: "Login" },
  { session_id: "s-2", url: "https://example.test/checkout", title: "Checkout" },
]

describe("da live session pane: discovery, selection and bridge lifecycle", () => {
  test("lists workspace sessions, auto-selects the first one and renders the sanitized frame", async () => {
    const { container, stub } = await renderPane(SESSIONS)

    expect(container.querySelector('[data-testid="da-session-option-s-1"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="da-session-option-s-2"]')).not.toBeNull()
    expect(container.querySelector('[data-testid="da-session-option-s-1"]')?.getAttribute("aria-pressed")).toBe("true")

    const frame = await waitFor(() => container.querySelector('[data-testid="da-session-frame"]'))
    expect(frame).not.toBeNull()
    expect(frame?.getAttribute("src") ?? "").toContain("data:image/png;base64,")
    expect(container.querySelector('[data-testid="da-session-connection"]')?.textContent).toContain(copy().statusDetached)
    expect(container.querySelector('[data-testid="da-session-drive"]')?.textContent).toContain(copy().statusAgentDriving)

    const listCall = stub.calls.find((c) => c.method === "GET" && c.path === "")
    expect(listCall?.workspace).toBe("G:/ws/ai4j-sdk")
    expect(listCall?.headers.Authorization).toBe("Bearer daemon-token")
    expect(stub.calls.some((c) => c.path === "/s-1/status")).toBe(true)
    expect(stub.calls.some((c) => c.path === "/s-1/frame")).toBe(true)
    expect(stub.calls.some((c) => c.path === "/s-2/status")).toBe(false)
  })

  test("selecting another session re-targets status and frame polling", async () => {
    const { container, stub } = await renderPane(SESSIONS)
    await click(container.querySelector('[data-testid="da-session-option-s-2"]'))

    expect(container.querySelector('[data-testid="da-session-option-s-2"]')?.getAttribute("aria-pressed")).toBe("true")
    expect(stub.calls.some((c) => c.path === "/s-2/status")).toBe(true)
    expect(stub.calls.some((c) => c.path === "/s-2/frame")).toBe(true)
    expect(container.textContent).toContain("https://example.test/checkout")
  })

  test("attaching the preview bridge posts bridge/start and flips the connection badge", async () => {
    const { container, stub } = await renderPane(SESSIONS)
    expect(container.querySelector('[data-testid="da-session-start-bridge"]')).not.toBeNull()

    await click(container.querySelector('[data-testid="da-session-start-bridge"]'))

    const startCall = stub.calls.find((c) => c.path === "/s-1/bridge/start")
    expect(startCall?.method).toBe("POST")
    expect(container.querySelector('[data-testid="da-session-connection"]')?.textContent).toContain(copy().statusAttached)
    expect(container.querySelector('[data-testid="da-session-notice"]')?.textContent).toContain(copy().bridgeStarted)
    expect(container.querySelector('[data-testid="da-session-start-bridge"]')).toBeNull()
  })

  test("takeover needs the confirm dialog, freezes the agent and hands back", async () => {
    const { container, doc, stub } = await renderPane(SESSIONS, { attached: true })
    expect(container.querySelector('[data-testid="da-session-takeover"]')).not.toBeNull()

    await click(container.querySelector('[data-testid="da-session-takeover"]'))
    expect(stub.calls.some((c) => c.path === "/s-1/pause")).toBe(false)
    const dialog = doc.querySelector('[data-testid="da-session-takeover-dialog"]')
    expect(dialog).not.toBeNull()
    expect(dialog?.textContent).toContain(copy().takeoverConfirmDesc)

    await click(doc.querySelector('[data-testid="da-session-takeover-confirm"]'))
    expect(stub.calls.some((c) => c.method === "POST" && c.path === "/s-1/pause")).toBe(true)
    expect(container.querySelector('[data-testid="da-session-takeover-banner"]')?.textContent).toContain(copy().takeoverBanner)
    expect(container.querySelector('[data-testid="da-session-notice"]')?.textContent).toContain(copy().takeoverNotice)
    expect(container.querySelector('[data-testid="da-session-drive"]')?.textContent).toContain(copy().statusPaused)
    expect(container.querySelector('[data-testid="da-session-handback"]')).not.toBeNull()

    await click(container.querySelector('[data-testid="da-session-handback"]'))
    expect(stub.calls.some((c) => c.method === "POST" && c.path === "/s-1/resume")).toBe(true)
    expect(container.querySelector('[data-testid="da-session-takeover-banner"]')).toBeNull()
    expect(container.querySelector('[data-testid="da-session-notice"]')?.textContent).toContain(copy().handBackNotice)
  })

  test("canceling the takeover dialog never pauses the session", async () => {
    const { container, doc, stub } = await renderPane(SESSIONS, { attached: true })
    await click(container.querySelector('[data-testid="da-session-takeover"]'))
    await click(doc.querySelector('[data-testid="da-session-takeover-cancel"]'))

    expect(stub.calls.some((c) => c.path === "/s-1/pause")).toBe(false)
    expect(doc.querySelector('[data-testid="da-session-takeover-dialog"]')).toBeNull()
  })
})

describe("da live session pane: human input gating", () => {
  const clickFrame = async (frame: FakeNode) => {
    await act(async () => {
      frame.dispatchEvent({ type: "click", bubbles: true, cancelable: true, clientX: 40, clientY: 10 })
    })
    await settle(2)
  }

  test("refuses mouse and key forwarding while the agent is driving", async () => {
    const { container, stub } = await renderPane(SESSIONS, { attached: true })
    const frame = await waitFor(() => container.querySelector('[data-testid="da-session-frame"]'))
    await clickFrame(frame!)

    expect(stub.calls.some((c) => c.path === "/s-1/input")).toBe(false)
    expect(container.querySelector('[data-testid="da-session-notice"]')?.textContent).toContain(copy().inputLockedHint)

    await typeInto(container.querySelector('[data-testid="da-session-key-input"]'), "Enter")
    await click(container.querySelector('[data-testid="da-session-key-send"]'))

    expect(stub.calls.some((c) => c.path === "/s-1/input")).toBe(false)
    expect(container.querySelector('[data-testid="da-session-notice"]')?.textContent).toContain(copy().inputLockedHint)
  })

  test("forwards mouse and key events once the human has taken over", async () => {
    const { container, doc, stub } = await renderPane(SESSIONS, { attached: true })
    await click(container.querySelector('[data-testid="da-session-takeover"]'))
    await click(doc.querySelector('[data-testid="da-session-takeover-confirm"]'))

    const frame = await waitFor(() => container.querySelector('[data-testid="da-session-frame"]'))
    await clickFrame(frame!)

    const mouseCall = stub.calls.find((c) => c.path === "/s-1/input")
    expect(mouseCall?.method).toBe("POST")
    expect(mouseCall?.body?.event).toEqual({ type: "mouse", x: 40, y: 10 })

    await typeInto(container.querySelector('[data-testid="da-session-key-input"]'), "Enter")
    await click(container.querySelector('[data-testid="da-session-key-send"]'))

    const keyCall = stub.calls.filter((c) => c.path === "/s-1/input").pop()
    expect(keyCall?.body?.event).toEqual({ type: "key", key: "Enter" })
    expect(stub.calls.some((c) => c.path === "/s-1/input" && c.method === "POST")).toBe(true)
  })
})

describe("da live session pane: export and frame fallback", () => {
  test("export asks before overwriting an existing 0-token YAML", async () => {
    const { container, doc, stub } = await renderPane(SESSIONS, { attached: true, exportExists: true })

    await click(container.querySelector('[data-testid="da-session-export"]'))
    const first = stub.calls.find((c) => c.path === "/s-1/export")
    expect(first?.body).toEqual({ overwrite: false })
    expect(stub.calls.filter((c) => c.path === "/s-1/export")).toHaveLength(1)

    const dialog = doc.querySelector('[data-testid="da-session-export-overwrite-dialog"]')
    expect(dialog).not.toBeNull()
    expect(dialog?.textContent).toContain(copy().exportOverwriteDesc)
    expect(container.querySelector('[data-testid="da-session-error"]')).toBeNull()

    await click(doc.querySelector('[data-testid="da-session-export-overwrite-confirm"]'))
    const second = stub.calls.filter((c) => c.path === "/s-1/export").pop()
    expect(second?.body).toEqual({ overwrite: true })
    expect(container.querySelector('[data-testid="da-session-notice"]')?.textContent).toContain(".da/exports/s-1.yaml")
    expect(doc.querySelector('[data-testid="da-session-export-overwrite-dialog"]')).toBeNull()
  })

  test("a plain export succeeds without a dialog and keeps the requested path", async () => {
    const { container, doc, stub } = await renderPane(SESSIONS, { attached: true })
    await typeInto(container.querySelector('[data-testid="da-session-export-path"]'), ".da/exports/custom.yaml")

    await click(container.querySelector('[data-testid="da-session-export"]'))
    const call = stub.calls.find((c) => c.path === "/s-1/export")
    expect(call?.body).toEqual({ overwrite: false, path: ".da/exports/custom.yaml" })
    expect(doc.querySelector('[data-testid="da-session-export-overwrite-dialog"]')).toBeNull()
    expect(container.querySelector('[data-testid="da-session-notice"]')?.textContent).toContain(".da/exports/custom.yaml")
  })

  test("falls back to sanitized preview metadata when no frame is available", async () => {
    const { container, stub } = await renderPane(SESSIONS, { frame: "missing" })

    const fallback = await waitFor(() => container.querySelector('[data-testid="da-session-frame-fallback"]'))
    expect(fallback?.textContent).toContain(copy().frameFallback)
    expect(container.querySelector('[data-testid="da-session-frame"]')).toBeNull()
    expect(stub.calls.some((c) => c.path === "/s-1/preview")).toBe(true)

    await click(container.querySelector('[data-testid="da-session-steps-toggle"]'))
    expect(container.querySelector('[data-testid="da-session-steps"]')?.textContent).toContain("preview-only step")
  })
})

describe("da live session pane: open_da_session focus wiring", () => {
  test("a pending focus request selects that session on mount", async () => {
    requestDaSessionFocus("s-2")
    const { container } = await renderPane(SESSIONS)

    expect(container.querySelector('[data-testid="da-session-option-s-2"]')?.getAttribute("aria-pressed")).toBe("true")
    expect(container.querySelector('[data-testid="da-session-option-s-1"]')?.getAttribute("aria-pressed")).toBe("false")
  })

  test("a focus request while mounted switches the pane to the requested session", async () => {
    const { container } = await renderPane(SESSIONS)
    expect(container.querySelector('[data-testid="da-session-option-s-1"]')?.getAttribute("aria-pressed")).toBe("true")

    await act(async () => { requestDaSessionFocus("s-2") })
    await settle(2)

    expect(container.querySelector('[data-testid="da-session-option-s-2"]')?.getAttribute("aria-pressed")).toBe("true")
  })

  test("chat cards emit open_da_session only for live sessions and the dispatcher honors the handler", () => {
    const sessionButton = (rawOutput: string) =>
      Object.values(extractPluginA2uiSurface({ toolId: "t1", pluginId: "do-anything", pluginTool: "da_session", rawOutput }).surface?.components ?? {}).find(
        (comp) => comp.component === "Button" && comp.action?.["@call"]?.name === "open_da_session",
      )

    const live = sessionButton('[do-anything session] OK\nJSON: {"ok":true,"action":"start","sessionId":"s-42"}')
    expect(live?.action?.["@call"].args?.sessionId).toBe("s-42")
    expect(sessionButton('[do-anything session] OK\nJSON: {"ok":true,"action":"stop","sessionId":"s-42"}')).toBeUndefined()
    expect(sessionButton('[do-anything session] OK\nJSON: {"ok":true,"action":"export","sessionId":"s-42","outPath":"cases/erp.yaml"}')).toBeUndefined()

    const focused: string[] = []
    expect(dispatchPluginA2uiAction("open_da_session", { sessionId: " s-42 " }, { onOpenDaSession: (id) => focused.push(id) })).toBe(true)
    expect(focused).toEqual(["s-42"])
    expect(dispatchPluginA2uiAction("open_da_session", { sessionId: "s-42" }, {})).toBe(false)
    expect(dispatchPluginA2uiAction("open_da_session", { sessionId: "   " }, { onOpenDaSession: () => {} })).toBe(false)
  })
})

describe("da session client transport", () => {
  test("builds same-origin workspace-scoped URLs and never carries a bridge token", async () => {
    const seen: Array<{ url: string; headers: Record<string, string> }> = []
    const client = createDaSessionClient(transport, (async (input: unknown, init?: { headers?: Record<string, string> }) => {
      seen.push({ url: String(input), headers: init?.headers ?? {} })
      return jsonResponse(200, { ok: true, sessions: [] })
    }) as unknown as typeof fetch)

    await client.list()
    await client.forwardInput("s-1", { type: "key", key: "Enter" })
    await client.exportSession("s-1", { path: ".da/exports/s-1.yaml" })

    expect(seen[0].url).toBe(`${BASE_URL}/harness/da-sessions?workspace=G%3A%2Fws%2Fai4j-sdk`)
    expect(seen[1].url).toContain("/harness/da-sessions/s-1/input")
    expect(seen[2].url).toContain("/harness/da-sessions/s-1/export")
    expect(Object.keys(seen[0].headers).sort()).toEqual(["Authorization", "x-ai4j-workspace", "x-ai4j-workspace-utf8"])
    expect(JSON.stringify(seen)).not.toContain("bridge")
  })

  test("normalizes daemon error bodies into { status, errorCode, message }", () => {
    const info = readDaSessionError(new HttpStatusError(409, "conflict", '{"errorCode":"EXPORT_TARGET_EXISTS","error":"target exists"}'))
    expect(info).toEqual({ status: 409, errorCode: "EXPORT_TARGET_EXISTS", message: "target exists" })
    expect(readDaSessionError(new Error("network down"))).toEqual({ status: 0, errorCode: "REQUEST_FAILED", message: "network down" })
  })
})
