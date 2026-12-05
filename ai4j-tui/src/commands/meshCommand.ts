/**
 * OpenTUI `/mesh` slash command family (`/mesh`, `/mesh status`, `/mesh on`, `/mesh off`)
 * talking to the local `ai4j-cli` Daemon EasyTier Mesh routes (`GET /api/mesh/status`,
 * `POST /api/mesh/toggle`).
 */

export type TuiMeshState =
  | "UNAVAILABLE"
  | "STOPPED"
  | "STARTING"
  | "CONNECTED"
  | "DEGRADED"
  | "ERROR"

export interface TuiMeshPeerInfo {
  peerId?: string | null
  hostname?: string | null
  ipv4?: string | null
  cost?: string | null
  latencyMs?: number | null
  lossRate?: number | null
  tunnelProto?: string | null
  local?: boolean
}

export interface TuiMeshStatus {
  ok?: boolean
  state: TuiMeshState
  installed: boolean
  enabled: boolean
  healthy: boolean
  version?: string | null
  coreBinaryPath?: string | null
  cliBinaryPath?: string | null
  networkName?: string | null
  networkSecretEnvRef?: string | null
  secretConfigured?: boolean
  virtualIpv4?: string | null
  hostname?: string | null
  pid?: number | null
  restartCount?: number
  configuredPeers?: string[]
  peers: TuiMeshPeerInfo[]
  message?: string | null
  installGuidance?: string | null
}

export interface MeshToggleOptions {
  enabled: boolean
  networkName?: string
  networkSecretEnvRef?: string
  virtualIpv4?: string
  peers?: string[]
}

export type MeshSlashCommand =
  | { kind: "mesh"; action: "status" }
  | {
      kind: "mesh"
      action: "on"
      networkName?: string
      networkSecretEnvRef?: string
      virtualIpv4?: string
      peers?: string[]
    }
  | { kind: "mesh"; action: "off" }
  | { kind: "mesh"; action: "usage"; rawArg: string }

export interface MeshTransport {
  getStatus(): Promise<TuiMeshStatus>
  toggle(options: MeshToggleOptions): Promise<TuiMeshStatus>
}

export interface MeshCommandDeps {
  transport: MeshTransport | null
  onStatusUpdated?: (status: TuiMeshStatus) => void
}

export interface MeshCommandExecutionResult {
  text: string
  level: "info" | "success" | "error"
  status?: TuiMeshStatus
}

export function parseMeshSlashCommand(rawInput: string): MeshSlashCommand | null {
  const trimmed = rawInput.trim()
  if (!trimmed.startsWith("/")) return null
  const parts = trimmed.split(/\s+/)
  const head = parts[0].toLowerCase()
  if (head !== "/mesh") return null

  const sub = (parts[1] || "status").toLowerCase()
  if (sub === "status" || sub === "info" || sub === "peers") {
    return { kind: "mesh", action: "status" }
  }
  if (sub === "off" || sub === "stop" || sub === "disable") {
    return { kind: "mesh", action: "off" }
  }
  if (sub === "on" || sub === "start" || sub === "enable") {
    const rest = parts.slice(2)
    let networkName: string | undefined
    let networkSecretEnvRef: string | undefined
    let virtualIpv4: string | undefined
    const peers: string[] = []

    for (let i = 0; i < rest.length; i++) {
      const token = rest[i]
      if (token === "--peer" && rest[i + 1]) {
        peers.push(rest[++i])
      } else if (token.startsWith("--peer=")) {
        const val = token.slice("--peer=".length).trim()
        if (val) peers.push(val)
      } else if (token === "--ipv4" && rest[i + 1]) {
        virtualIpv4 = rest[++i]
      } else if (token.startsWith("--ipv4=")) {
        virtualIpv4 = token.slice("--ipv4=".length).trim() || undefined
      } else if (token === "--secret-env" && rest[i + 1]) {
        networkSecretEnvRef = rest[++i]
      } else if (token.startsWith("--secret-env=")) {
        networkSecretEnvRef = token.slice("--secret-env=".length).trim() || undefined
      } else if (!token.startsWith("-") && !networkName) {
        networkName = token
      }
    }
    return {
      kind: "mesh",
      action: "on",
      networkName,
      networkSecretEnvRef,
      virtualIpv4,
      peers: peers.length > 0 ? peers : undefined,
    }
  }
  return { kind: "mesh", action: "usage", rawArg: parts.slice(1).join(" ") }
}

export function createDaemonMeshTransport(
  getEndpoint: () => { baseUrl: string; token?: string } | null,
  fetchImpl: typeof fetch = fetch,
): MeshTransport {
  const requestJson = async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
    const ep = getEndpoint()
    if (!ep || !ep.baseUrl) {
      throw new Error("Local ai4j daemon is not connected.")
    }
    const headers: Record<string, string> = { "Content-Type": "application/json" }
    if (ep.token) {
      headers.Authorization = `Bearer ${ep.token}`
    }
    const url = `${ep.baseUrl.replace(/\/+$/, "")}${path}`
    const res = await fetchImpl(url, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
      proxy: undefined,
    } as RequestInit)
    const text = await res.text()
    let parsed: Record<string, unknown> = {}
    if (text) {
      try {
        parsed = JSON.parse(text) as Record<string, unknown>
      } catch {
        parsed = { error: text }
      }
    }
    if (!res.ok) {
      const errMsg =
        typeof parsed.error === "string" && parsed.error.trim()
          ? parsed.error
          : `Mesh daemon HTTP ${res.status}`
      throw new Error(errMsg)
    }
    return parsed as T
  }

  return {
    getStatus: () => requestJson<TuiMeshStatus>("GET", "/api/mesh/status"),
    toggle: (options) => requestJson<TuiMeshStatus>("POST", "/api/mesh/toggle", options),
  }
}

export function formatMeshStatus(status: TuiMeshStatus): string {
  const peers = status.peers ?? []
  const lines: string[] = [
    `EasyTier Mesh [${status.state}] · installed=${status.installed ? "yes" : "no"} · enabled=${status.enabled ? "on" : "off"}${status.version ? ` · ${status.version}` : ""}`,
  ]
  if (status.state === "UNAVAILABLE" || !status.installed) {
    lines.push(`  Notice: ${status.message || "easytier-core was not found on this host."}`)
    if (status.installGuidance) {
      lines.push(`  Install: ${status.installGuidance}`)
    }
    return lines.join("\n")
  }
  lines.push(
    `  Network: ${status.networkName || "ai4j-mesh"} · IPv4: ${status.virtualIpv4 || "unassigned"} · SecretRef: ${status.networkSecretEnvRef || "AI4J_EASYTIER_SECRET"} (${status.secretConfigured ? "set" : "unset"})${status.pid ? ` · PID ${status.pid}` : ""}`,
  )
  if (peers.length === 0) {
    lines.push(`  Peers (0): ${status.message || "no active peers"}`)
  } else {
    lines.push(`  Peers (${peers.length}):`)
    for (const p of peers.slice(0, 8)) {
      const tag = p.local ? "LOCAL" : (p.cost || "peer").toUpperCase()
      const lat = typeof p.latencyMs === "number" ? ` ${p.latencyMs.toFixed(1)}ms` : ""
      const proto = p.tunnelProto ? `/${p.tunnelProto}` : ""
      lines.push(`    • [${tag}] ${p.hostname || p.peerId || "peer"} (${p.ipv4 || "-"}${proto})${lat}`)
    }
    if (peers.length > 8) {
      lines.push(`    ... +${peers.length - 8} more peer(s)`)
    }
  }
  return lines.join("\n")
}

export async function executeMeshSlashCommand(
  cmd: MeshSlashCommand,
  deps: MeshCommandDeps,
): Promise<MeshCommandExecutionResult> {
  if (cmd.action === "usage") {
    return {
      text: `Unknown /mesh subcommand "${cmd.rawArg}". Usage: /mesh | /mesh status | /mesh on [networkName] [--peer <uri>] [--ipv4 <cidr>] [--secret-env <ENV>] | /mesh off`,
      level: "error",
    }
  }
  if (!deps.transport) {
    return {
      text: "EasyTier Mesh requires a connected ai4j-cli daemon (unavailable in offline demo mode).",
      level: "error",
    }
  }
  try {
    const status =
      cmd.action === "status"
        ? await deps.transport.getStatus()
        : cmd.action === "off"
          ? await deps.transport.toggle({ enabled: false })
          : await deps.transport.toggle({
              enabled: true,
              networkName: cmd.networkName,
              networkSecretEnvRef: cmd.networkSecretEnvRef,
              virtualIpv4: cmd.virtualIpv4,
              peers: cmd.peers,
            })
    deps.onStatusUpdated?.(status)
    const level =
      status.state === "ERROR"
        ? "error"
        : status.state === "CONNECTED" || (cmd.action === "off" && status.state === "STOPPED")
          ? "success"
          : "info"
    return {
      text: formatMeshStatus(status),
      level,
      status,
    }
  } catch (err) {
    return {
      text: `EasyTier Mesh error: ${err instanceof Error ? err.message : String(err)}`,
      level: "error",
    }
  }
}
