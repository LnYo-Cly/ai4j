import { afterEach, beforeEach, expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { HarnessCenterClient, profileEndpoint } from "../src/api/centerClient"
import { changeHttpTrust, httpGrant } from "../src/api/centerHttpTrust"
import { loadCenterProfiles, saveCenterProfiles, upsertCenterProfile } from "../src/lib/centerProfiles"
import { ArtifactReviewClient } from "../src/api/artifactReviewClient"
import { probeCenterInvite } from "../src/lib/centerInviteClient"
import { sanitizeCenterProfileForStorage } from "../src/lib/centerProfiles"
import { HarnessCenterM2Client } from "../src/api/centerDispatchClient"
import { isDiscoveryOnlyHub } from "../src/api/centerTransport"
import { setCenterHttpTrust } from "../src/hooks/useCenterHttpTrust"
import { CenterAuthShell } from "../src/components/control-plane/CenterAuthShell"
import i18n from "../src/i18n"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"

const originalFetch = globalThis.fetch
const originalWindow = Object.getOwnPropertyDescriptor(globalThis, "window")
const calls: { cmd: string; args: any }[] = []
const replies: unknown[] = []
let browserCalls = 0
beforeEach(() => {
  browserCalls = 0
  calls.length = replies.length = 0
  Object.defineProperty(globalThis, "window", { configurable: true, value: {
    location: { origin: "http://tauri.localhost", protocol: "http:" },
    __TAURI_INTERNALS__: { transformCallback: () => 7 },
  } })
  globalThis.fetch = (async () => { browserCalls++; throw new Error("unexpected browser request") }) as typeof fetch
  setTauriBridgeForTests({ isTauri: () => true, invoke: async <T,>(cmd: string, args?: Record<string, unknown>) => {
    calls.push({ cmd, args })
    const reply = replies.shift()
    if (reply instanceof Error) throw reply
    return reply as T
  } })
})
afterEach(() => {
  globalThis.fetch = originalFetch
  if (originalWindow) Object.defineProperty(globalThis, "window", originalWindow)
  else Reflect.deleteProperty(globalThis, "window")
  resetTauriBridgeForTests()
})

test("public discovery falls back only on 404 and carries neither stored credentials nor tenant", async () => {
  const client = new HarnessCenterClient({ baseUrl: "http://hub.example:8080", accessToken: "old", tenantId: "team" })
  replies.push({ status: 404, body: "" }, { status: 200, body: '{"methods":[]}' })
  expect(await client.discoverAuthMethods()).toEqual({ methods: [] })
  expect(calls.map(({ args }) => args.request.url)).toEqual(["http://hub.example:8080/api/auth/methods", "http://hub.example:8080/api/harness/auth/methods"])
  for (const { args } of calls) expect(args.request.headers).toEqual({ accept: "application/json" })
  await expect(client.login({ username: "fixture" })).rejects.toThrow("HTTPS")
  await expect(client.me()).rejects.toThrow("HTTPS")
  await expect(client.exchangeSsoCode("fixture")).rejects.toThrow("HTTPS")
  await expect(HarnessCenterM2Client.fromCenterClient(client).listAgentPackages()).rejects.toThrow("HTTPS")
  expect(calls).toHaveLength(2)
  expect(browserCalls).toBe(0)
})

test("removing the destination invalidates an outstanding native grant", async () => {
  const endpoint = profileEndpoint({ id: "pending", baseUrl: "http://hub.example", basePath: "/api/harness" })
  const receipt = changeHttpTrust(endpoint, true)
  saveCenterProfiles([], "", null)
  await receipt
  expect(httpGrant(endpoint)).toBeUndefined()
  expect(calls.map(c => c.args.trusted)).toEqual([true, false])
})

test("trust revocation clears local grant and profile even when daemon deletion fails", async () => {
  const p = { id: "offline-revoke", name: "Offline", baseUrl: "http://hub.example", basePath: "/api/harness", accessToken: "secret" }
  const endpoint = profileEndpoint(p)
  saveCenterProfiles([{ ...p, httpTrusted: true }], p.id)
  await changeHttpTrust(endpoint, true)
  const daemon = { request: async () => { throw new Error("daemon offline") } }
  await expect(setCenterHttpTrust(daemon, p, false)).rejects.toThrow("daemon offline")
  expect(httpGrant(endpoint)).toBeUndefined()
  const stored = loadCenterProfiles().profiles.find((item) => item.id === p.id)
  expect(stored?.httpTrusted).toBeUndefined()
  expect(stored?.accessToken).toBeUndefined()
})

test("Desktop grants are explicit, isolated, and remember trust+session only when explicitly trusted", async () => {
  const p = { id: "office", name: "Office", baseUrl: "http://10.10.0.2:8080/team", basePath: "/api/harness" }
  const endpoint = profileEndpoint(p)
  const store = new Map<string, string>()
  const storage = { getItem: (key: string) => store.get(key) ?? null, setItem: (key: string, value: string) => { store.set(key, value) } }
  const options = { ...p, profileId: p.id }
  await expect(new HarnessCenterClient(options).login({})).rejects.toThrow("HTTPS")
  replies.push(new Error("denied"))
  await expect(changeHttpTrust(endpoint, true)).rejects.toThrow("denied")
  expect(httpGrant(endpoint)).toBeUndefined()
  // Untrusted HTTP profile still strips credentials on storage
  saveCenterProfiles([{ ...p, accessToken: "untrusted-secret" }], p.id, storage)
  expect([...store.values()].join("")).not.toContain("untrusted-secret")
  await changeHttpTrust(endpoint, true)
  try {
    expect(calls.at(-1)).toMatchObject({ cmd: "center_set_http_trust", args: { profileId: p.id, hubUrl: p.baseUrl, basePath: p.basePath, trusted: true } })
    for (const change of [{ profileId: "other" }, { basePath: "/other" }, { baseUrl: p.baseUrl + "2" }, { baseUrl: "http://10.10.0.2:8081/team" }]) {
      await expect(new HarnessCenterClient({ ...options, ...change }).login({})).rejects.toThrow("HTTPS")
    }
    const client = new HarnessCenterClient(options)
    replies.push({ status: 200, body: '{"accessToken":"fixture-secret","principal":{"principalId":"person","tenantId":"team"}}' }, { status: 200, body: '{}' })
    const session = await client.login({ providerId: "fixture" })
    await HarnessCenterM2Client.fromCenterClient(client).dispatchReview("task", {}, "unique")
    expect(calls.at(-1)?.args.request).toMatchObject({ profileId: p.id, headers: { authorization: "Bearer fixture-secret" } })
    const profiles = upsertCenterProfile([p], { ...p, accessToken: session.accessToken, principal: session.principal })
    saveCenterProfiles(profiles, p.id, storage)
    expect([...store.values()].join("")).not.toContain(session.accessToken)
    // The live grant may hold credentials during this process only.
    expect(loadCenterProfiles(storage).profiles[0].httpTrusted).toBe(true)
    expect(loadCenterProfiles(storage).profiles[0].accessToken).toBe(session.accessToken)
    // Revoking trust clears native grant and credentials when saved untrusted
    await changeHttpTrust(endpoint, false)
    saveCenterProfiles([{ ...profiles[0], httpTrusted: undefined }], p.id, storage)
    expect(loadCenterProfiles(storage).profiles[0].accessToken).toBeUndefined()
    await changeHttpTrust(endpoint, true)
    await expect(client.me()).rejects.toThrow("HTTPS")
    // Changing baseUrl immediately drops trust and saved session
    const moved = upsertCenterProfile(profiles, { ...profiles[0], baseUrl: p.baseUrl + "2" })
    saveCenterProfiles(moved, p.id, storage)
    expect(httpGrant(endpoint)).toBeUndefined()
    expect(loadCenterProfiles(storage).profiles[0].httpTrusted).toBeUndefined()
    expect(loadCenterProfiles(storage).profiles[0].accessToken).toBeUndefined()
    expect(browserCalls).toBe(0)
  } finally { await changeHttpTrust(endpoint, false) }
})

test("gateway prefix stays separate from the Hub API base path", async () => {
  const hubUrl = "https://hub.example/gateway"
  const client = new HarnessCenterClient({ baseUrl: hubUrl, basePath: "/control" })
  replies.push({ status: 404, body: "" }, { status: 200, body: '{"methods":[]}' }, { status: 200, body: '{"enabled":true}' })
  await client.discoverAuthMethods()
  expect(await client.fetchPublicBoard()).toMatchObject({ enabled: true })
  expect(calls.map(({ args }) => args.request.url)).toEqual([`${hubUrl}/api/auth/methods`, `${hubUrl}/control/auth/methods`, `${hubUrl}/api/public/harness/board`])
  for (const { args } of calls) expect(args.request).toMatchObject({ hubUrl, basePath: "/control" })
})

test("native login and dispatch use current endpoint, tenant, token and idempotency key", async () => {
  const client = new HarnessCenterClient({ baseUrl: "https://first.example", accessToken: "previous", tenantId: "old-team" })
  const dispatch = HarnessCenterM2Client.fromCenterClient(client)
  client.configure({ baseUrl: "https://hub.example", basePath: "/control" })
  expect(client.getAccessToken()).toBe("")
  expect(client.getTenantId()).toBe("")
  replies.push({ status: 200, body: '{"accessToken":"fixture","principal":{"tenantId":"team"}}' }, { status: 409, body: '{"code":"EPOCH_FENCED"}' })
  await client.login({ providerId: "local" })
  expect(calls[0].args.request).toMatchObject({ method: "POST", url: "https://hub.example/control/auth/login", body: '{"providerId":"local"}' })
  await expect(dispatch.dispatchReview("task", {}, "unique")).rejects.toMatchObject({ status: 409 })
  expect(calls[1]).toMatchObject({ cmd: "center_request", args: { request: {
    url: "https://hub.example/control/tasks/task/dispatch-review", basePath: "/control", method: "POST",
    headers: { authorization: "Bearer fixture", "x-ai4j-tenant-id": "team", "idempotency-key": "unique", "content-type": "application/json" },
  } } })
  replies.push(new Error("native offline"))
  await expect(client.discoverAuthMethods()).rejects.toThrow("native offline")
  expect(calls).toHaveLength(3)
  expect(browserCalls).toBe(0)
})

test("invitation and review clients follow the same Hub policy, preserving artifact bytes and metadata", async () => {
  const baseUrl = "http://hub.example"
  const saved = sanitizeCenterProfileForStorage({ id: "old", name: "old", baseUrl, basePath: "/api/harness", accessToken: "old" })
  expect(saved.accessToken).toBeUndefined()
  const denied = await probeCenterInvite(baseUrl, "fixture")
  expect(denied.ok).toBe(false)
  expect(denied.nextStep).toContain("HTTPS")
  expect(calls).toHaveLength(0)
  replies.push({ status: 200, body: '{"ok":true}' }, { status: 200, binary: true, body: "AP+A", headers: { etag: "v1", "content-type": "image/png" } })
  expect((await probeCenterInvite("https://hub.example", "fixture")).ok).toBe(true)
  const client = new HarnessCenterClient({ baseUrl: "https://hub.example", accessToken: "fixture" })
  const artifact = await ArtifactReviewClient.fromCenterClient(client).downloadArtifactContent("a")
  expect(calls[0].args.request.url).toBe("https://hub.example/api/harness/invites/probe")
  expect(calls[1].args.request.headers.authorization).toBe("Bearer fixture")
  expect([...artifact.bytes]).toEqual([0, 255, 128])
  expect(artifact.etag).toBe("v1")
  expect(artifact.contentType).toBe("image/png")
  expect(browserCalls).toBe(0)
})

test("native SSE preserves split UTF-8, cursor, project and cancellation", async () => {
  const client = new HarnessCenterClient({ baseUrl: "http://127.0.0.1:8600", accessToken: "fixture", tenantId: "team" })
  replies.push(7)
  const frames: unknown[] = []
  const sub = client.subscribeEvents({ afterSeq: 8, projectId: "p", onEvent: (event) => frames.push(event) })
  const { cmd, args } = calls[0]
  expect(cmd).toBe("center_stream_open")
  expect(args.request.headers).toMatchObject({ accept: "text/event-stream", "last-event-id": "8", "x-ai4j-project-id": "p", authorization: "Bearer fixture" })
  const send = (event: unknown) => args.events.onmessage(event)
  send({ type: "start", status: 200 })
  const bytes = new TextEncoder().encode('id: 9\nevent: task.created\ndata: {"tenantId":"team","projectId":"p","seq":9,"entityType":"TASK","entityId":"t","eventType":"task.created","payload":{"title":"公告"}}\n\n')
  const split = bytes.indexOf(0xe5) + 1
  send({ type: "chunk", data: bytes.slice(0, split) })
  send({ type: "chunk", data: bytes.slice(split) })
  await Bun.sleep(10)
  sub.close()
  await Promise.resolve()
  expect(sub.getLastSeq()).toBe(9)
  expect(JSON.stringify(frames)).toContain("公告")
  expect(calls[1]).toEqual({ cmd: "center_stream_close", args: { id: 7 } })
  expect(browserCalls).toBe(0)
})

test("closing before stream startup still cancels the native request", async () => {
  const client = new HarnessCenterClient({ baseUrl: "https://hub.example" })
  replies.push(14)
  client.subscribeEvents({ onEvent() {} }).close()
  await Bun.sleep(5)
  expect(calls[1]).toEqual({ cmd: "center_stream_close", args: { id: 14 } })
})

test("same-origin Web and explicit test fetch stay on their existing paths", async () => {
  const web = (async () => new Response('{"methods":[]}')) as typeof fetch
  globalThis.fetch = web
  await new HarnessCenterClient({ baseUrl: "same-origin" }).discoverAuthMethods()
  await new HarnessCenterClient({ baseUrl: "https://hub.example", fetchImpl: web }).discoverAuthMethods()
  setTauriBridgeForTests(null)
  await new HarnessCenterClient({ baseUrl: "https://hub.example" }).discoverAuthMethods()
  expect(calls).toHaveLength(0)
})

test("HTTP profiles show discovered providers and a secure sign-in hint without credential fields", () => {
  for (const url of ["https://hub.example", "http://localhost:8080", "http://127.0.0.1", "http://[::1]", ""]) expect(isDiscoveryOnlyHub(url)).toBe(false)
  const profile = { id: "one", name: "Test", basePath: "/api/harness", baseUrl: "http://hub.example" }
  const markup = renderToStaticMarkup(<I18nextProvider i18n={i18n}><CenterAuthShell
    activeProfile={profile} profiles={[profile]} principal={null} connectivityByCenter={{}}
    onSelectProfile={() => {}} onSaveProfile={() => {}} onDiscover={() => {}} onLogin={() => {}}
    discovery={{ multiTenant: false, minEdgeProtocolVersion: 1, currentEdgeProtocolVersion: 1, methods: [{
      providerId: "local", displayName: "Hub Accounts", authMode: "PASSWORD_TOKEN", loginSupported: true,
      multiTenantSupported: false, logoutSupported: true, tokenRevocationSupported: false, directorySupported: false,
      loginFields: ["username", "password"], metadata: {},
    }] }} /></I18nextProvider>)
  expect(markup).toContain("Hub Accounts")
  expect(markup).toContain("HTTPS")
  expect(markup).toContain("multi-center-open-bind")
  expect(markup).not.toContain("center-auth-submit")
  expect(markup).not.toContain("center-auth-field-password")
})
