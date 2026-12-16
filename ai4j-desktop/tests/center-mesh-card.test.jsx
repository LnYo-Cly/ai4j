import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { CenterMeshCard } from "../src/components/center/CenterMeshCard"
import i18n from "../src/i18n"
import { meshEn, meshZh } from "../src/i18n/meshLocales"
import {
  createDefaultMeshTransport,
  fetchMeshStatus,
  installMesh,
  toggleMesh,
} from "../src/services/meshClient"
import { SettingsCenterSyncPanel } from "../src/components/settings/SettingsCenterSyncPanel"
import { detectSameOriginCenterProfile, loadCenterProfiles } from "../src/lib/centerProfiles"

function collectLeafKeys(obj, prefix = "") {
  const keys = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v, full))
    } else {
      keys.push(full)
    }
  }
  return keys.sort()
}

test("meshZh and meshEn maintain strict 1:1 locale key parity", () => {
  expect(collectLeafKeys(meshZh)).toEqual(collectLeafKeys(meshEn))
  expect(i18n.exists("mesh.title")).toBe(true)
})

test("meshClient fetches status and toggles mesh via /mesh/* transport", async () => {
  const calls = []
  const transport = createDefaultMeshTransport({
    baseUrl: "http://127.0.0.1:4199/api",
    token: "demo-token",
    fetchImpl: async (url, init) => {
      calls.push({ url: String(url), method: init?.method, body: init?.body, auth: init?.headers?.Authorization })
      if (String(url).endsWith("/mesh/status")) {
        return new Response(
          JSON.stringify({
            ok: true,
            state: "STOPPED",
            installed: true,
            enabled: false,
            healthy: false,
            networkName: "studio-mesh",
            peers: [],
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        )
      }
      return new Response(
        JSON.stringify({
          ok: true,
          state: "CONNECTED",
          installed: true,
          enabled: true,
          healthy: true,
          networkName: "studio-mesh",
          virtualIpv4: "10.144.144.1",
          peers: [
            { peerId: "p1", hostname: "studio-alpha", ipv4: "10.144.144.1", cost: "Local", local: true },
            { peerId: "p2", hostname: "studio-beta", ipv4: "10.144.144.2", cost: "p2p", latencyMs: 9.4 },
          ],
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )
    },
  })

  const initial = await fetchMeshStatus(transport)
  expect(initial.state).toBe("STOPPED")
  expect(initial.installed).toBe(true)
  expect(initial.enabled).toBe(false)

  const toggled = await toggleMesh(transport, { enabled: true, networkName: "studio-mesh" })
  expect(toggled.state).toBe("CONNECTED")
  expect(toggled.virtualIpv4).toBe("10.144.144.1")
  expect(toggled.peers.length).toBe(2)
  expect(calls[0].auth).toBe("Bearer demo-token")
  expect(calls[1].method).toBe("POST")
})

test("CenterMeshCard renders graceful UNAVAILABLE hint and CONNECTED peer topology", () => {
  const unavailableHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterMeshCard
        initialStatus={{
          state: "UNAVAILABLE",
          installed: false,
          enabled: false,
          healthy: false,
          networkName: "ai4j-mesh",
          networkSecretEnvRef: "AI4J_EASYTIER_SECRET",
          secretConfigured: false,
          peers: [],
          installGuidance: "Install easytier-core externally.",
        }}
      />
    </I18nextProvider>,
  )
  expect(unavailableHtml).toContain('data-testid="center-mesh-card"')
  expect(unavailableHtml).not.toContain('data-testid="center-mesh-toggle"')
  expect(unavailableHtml).not.toContain('data-testid="center-mesh-peers"')
  expect(unavailableHtml).toContain('data-testid="center-mesh-unavailable-hint"')
  expect(unavailableHtml).toContain('data-testid="center-mesh-install-btn"')
  expect(unavailableHtml).toContain("Install easytier-core externally.")

  const connectedHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <CenterMeshCard
        initialStatus={{
          state: "CONNECTED",
          installed: true,
          enabled: true,
          healthy: true,
          version: "easytier-core 2.2.4",
          networkName: "team-mesh",
          networkSecretEnvRef: "TEAM_MESH_SECRET",
          secretConfigured: true,
          virtualIpv4: "10.144.144.1",
          pid: 5120,
          peers: [
            { peerId: "1", hostname: "node-a", ipv4: "10.144.144.1", cost: "Local", local: true },
            { peerId: "2", hostname: "node-b", ipv4: "10.144.144.2", cost: "p2p", latencyMs: 11.2, tunnelProto: "udp" },
          ],
        }}
      />
    </I18nextProvider>,
  )
  expect(connectedHtml).toContain("10.144.144.1")
  expect(connectedHtml).toContain("node-b")
  expect(connectedHtml).toContain("11.2")
  expect(connectedHtml).toContain('aria-checked="true"')
  expect(connectedHtml).not.toContain('data-testid="center-mesh-unavailable-hint"')
})

test("installMesh posts to /mesh/install and tauri.localhost fake center is never generated", async () => {
  const calls = []
  const transport = createDefaultMeshTransport({
    baseUrl: "http://127.0.0.1:4199/api",
    token: "demo-token",
    fetchImpl: async (url, init) => {
      calls.push({ url: String(url), method: init?.method, body: init?.body })
      return new Response(
        JSON.stringify({
          ok: true,
          state: "STOPPED",
          installed: true,
          enabled: false,
          healthy: false,
          version: "easytier-core 2.2.4",
          installedVersion: "v2.2.4",
          peers: [],
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )
    },
  })
  const res = await installMesh(transport, { mirrorPrefix: "https://gh-proxy.com/" })
  expect(res.installed).toBe(true)
  expect(res.installedVersion).toBe("v2.2.4")
  expect(calls[0].url).toBe("http://127.0.0.1:4199/api/mesh/install")
  expect(calls[0].method).toBe("POST")

  expect(detectSameOriginCenterProfile({ origin: "http://tauri.localhost", protocol: "http:", hostname: "tauri.localhost" })).toBeNull()
  const storeData = {
    "ai4j:center:profiles:v1": JSON.stringify([
      { id: "same-origin", name: "Web Hosted (tauri.localhost)", baseUrl: "", basePath: "/api/harness", isSameOrigin: true },
      { id: "prod", name: "Prod Hub", baseUrl: "http://129.225.166.93:8080", basePath: "/api/harness", isSameOrigin: false },
    ]),
    "ai4j:center:activeProfileId:v1": "same-origin",
  }
  const loaded = loadCenterProfiles(
    { getItem: (k) => storeData[k] ?? null, setItem: (k, v) => { storeData[k] = v } },
    { origin: "http://tauri.localhost", protocol: "http:", hostname: "tauri.localhost" },
  )
  expect(loaded.profiles.some((p) => p.name.includes("tauri.localhost"))).toBe(false)
  expect(loaded.activeProfileId).toBe("prod")

  const settingsHtml = renderToStaticMarkup(
    <I18nextProvider i18n={i18n}>
      <SettingsCenterSyncPanel onOpenControlPlane={() => {}} />
    </I18nextProvider>,
  )
  expect(settingsHtml).toContain('data-testid="settings-center-panel"')
  expect(settingsHtml).toContain('data-testid="settings-add-center-btn"')
  expect(settingsHtml).toContain('data-testid="settings-open-center-ops"')
  expect(settingsHtml).toContain('data-testid="center-mesh-card"')
})
