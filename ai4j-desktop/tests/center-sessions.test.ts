import { expect, test } from "bun:test"
import { HarnessCenterClient, profileEndpoint } from "../src/api/centerClient"
import { centerSession, clearCenterSession, persistCenterSession, restoreCenterSessions, subscribeSessions } from "../src/api/centerSessions"
import { HttpStatusError, type HttpTransport } from "../src/api/http"
import { createProjectBindingEntry } from "../src/lib/centerIsolation"
import { hasCenterAuth, loadCenterProfiles, saveCenterProfiles } from "../src/lib/centerProfiles"
import { fetchHubLedgerOverview } from "../src/lib/transparentHubLedger"

const profile = { id: "resume-office", name: "Office", tenantId: "team", baseUrl: "https://hub.test", basePath: "/api/harness" }
const endpoint = profileEndpoint(profile)
const binding = createProjectBindingEntry({
  centerId: profile.id, tenantId: "team", projectId: "repo", centerUrl: profile.baseUrl, workspacePath: "D:/work",
})
const status = { ...profile, centerId: profile.id, updatedAtEpochMs: 42, authenticated: true }
const sessionPath = "/harness/center/session"

test("a restarted client reads the bound remote ledger using only daemon status", async () => {
  const requests: string[] = []
  const daemon: HttpTransport = {
    async request<T>(method: string, path: string, body?: unknown) {
      if (method === "DELETE") return {} as T
      if (method === "GET" && path === sessionPath) return { sessions: { [profile.id]: status } } as T
      expect(path).toBe(sessionPath + "/request")
      const query = body as { path: string }
      expect(query).toMatchObject({ tenantId: "team", centerId: profile.id, baseUrl: profile.baseUrl, method: "GET" })
      expect(query).not.toHaveProperty("accessToken")
      requests.push(query.path)
      const data = query.path.startsWith("/tasks") ? { items: [{ taskId: "from-hub", scopeKey: "repo" }] }
        : query.path.startsWith("/agenda") ? { awaitingRuling: [], answeredPendingFollowUp: [] } : { items: [] }
      return { status: 200, body: JSON.stringify(data) } as T
    },
  }
  const map = new Map<string, string>()
  const store = { getItem: (k: string) => map.get(k) ?? null, setItem: (k: string, v: string) => { map.set(k, v) } }
  const secret = crypto.randomUUID()
  saveCenterProfiles([{ ...profile, accessToken: secret }], profile.id, store)
  expect([...map.values()].every(v => !v.includes(secret))).toBe(true)
  const { profiles } = loadCenterProfiles(store, null)
  expect(hasCenterAuth(profiles[0])).toBe(false)
  await restoreCenterSessions(daemon)
  try {
    expect((await fetchHubLedgerOverview(binding, profiles)).tasks.map(t => t.taskId)).toEqual(["from-hub"])
    const fetched = requests.slice()
    expect(fetched.map(path => path.split("?")[0])).toEqual(expect.arrayContaining(["/works", "/tasks", "/executions", "/agenda"]))
    expect(new Set(fetched).size).toBe(fetched.length)
    expect(requests.every(route => route.includes("scope=repo"))).toBe(true)
    for (const change of [{ baseUrl: "https://changed.test" }, { basePath: "/elsewhere" }, { tenantId: "elsewhere" }]) {
      expect(hasCenterAuth({ ...profile, ...change })).toBe(false)
    }
    await expect(fetchHubLedgerOverview({ ...binding, centerUrl: "https://other.test" }, profiles)).rejects.toThrow("HUB_BINDING_MISMATCH")
    await expect(fetchHubLedgerOverview({ ...binding, tenantId: "other" }, profiles)).rejects.toThrow("HUB_AUTH_REQUIRED")
    expect(requests).toEqual(fetched)
  } finally { await clearCenterSession(daemon, profile.id) }
  await expect(fetchHubLedgerOverview(binding, profiles)).rejects.toThrow("HUB_AUTH_REQUIRED")
})

test("both an upstream 401 and a missing daemon session drop authentication, 403 keeps the login", async () => {
  for (const failure of ["proxy", "daemon", "forbidden"]) {
    const daemon: HttpTransport = {
      async request<T>(method: string, path: string) {
        if (method === "DELETE") return {} as T
        if (path === sessionPath) return { session: status } as T
        if (failure === "daemon") throw new HttpStatusError(401, "HUB_AUTH_REQUIRED")
        return { status: failure === "proxy" ? 401 : 403, body: "{}" } as T
      },
    }
    const saved = await persistCenterSession(daemon, { ...profile, accessToken: crypto.randomUUID() }, endpoint)
    expect(saved.accessToken).toBeUndefined()
    expect(hasCenterAuth(saved)).toBe(true)
    const client = new HarnessCenterClient({ ...saved, profileId: profile.id })
    await expect(client.me()).rejects.toThrow()
    expect(hasCenterAuth(saved)).toBe(failure === "forbidden")
    await clearCenterSession(daemon, profile.id)
  }
})

test("expiry updates subscribers and a late restore cannot resurrect a cleared session", async () => {
  let complete!: (reply: unknown) => void
  let calls = 0
  const daemon: HttpTransport = {
    async request<T>(method: string) {
      if (method === "DELETE") return {} as T
      calls++
      if (calls === 1) return { sessions: { [profile.id]: { ...status, expiresAtEpochMs: Date.now() + 70 } } } as T
      if (calls === 2) return { sessions: {} } as T
      return new Promise<T>(resolve => { complete = reply => resolve(reply as T) })
    },
  }
  await restoreCenterSessions(daemon)
  expect(hasCenterAuth(profile)).toBe(true)
  let changes = 0
  const stop = subscribeSessions(() => { changes++ })
  try {
    await new Promise(resolve => setTimeout(resolve, 120))
    expect(changes).toBe(1)
    expect(calls).toBe(2)
    const late = restoreCenterSessions(daemon)
    await clearCenterSession(daemon, profile.id)
    complete({ sessions: { [profile.id]: status } })
    await late
    expect(centerSession(endpoint, profile.tenantId)).toBeUndefined()
  } finally { stop() }
})
