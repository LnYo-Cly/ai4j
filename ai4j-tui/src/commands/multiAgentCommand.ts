import type {
  HarnessInboundA2aStatus,
  HarnessOverviewPayload,
  HarnessRuntimeInstanceItem,
  TeamBoardSnapshot,
} from "../client/types.js"

export type MultiAgentSlashCommand =
  | { kind: "team"; action: "status" | "on" | "off" }
  | { kind: "team"; action: "usage"; rawArg: string }
  | { kind: "agents" }
  | { kind: "a2a"; action: "status" }
  | { kind: "a2a"; action: "server-start"; port?: number; name?: string; token?: string; apiKey?: string }
  | { kind: "a2a"; action: "server-stop" }
  | { kind: "a2a"; action: "add"; name: string; baseUrl: string; token?: string; apiKey?: string }
  | { kind: "a2a"; action: "probe"; id: string }
  | { kind: "a2a"; action: "remove"; id: string }
  | { kind: "a2a"; action: "usage"; rawArg: string }

export interface MultiAgentTransport {
  getTeamBoard(): Promise<TeamBoardSnapshot>
  setTeamEnabled(enabled: boolean): Promise<TeamBoardSnapshot>
  getAgentsSnapshot(): Promise<HarnessOverviewPayload["agents"]>
  getInboundA2aStatus(): Promise<HarnessInboundA2aStatus>
  startInboundA2aServer(input: { port?: number; name?: string; token?: string; apiKey?: string; authMode?: string }): Promise<HarnessInboundA2aStatus>
  stopInboundA2aServer(): Promise<HarnessInboundA2aStatus>
  listRuntimes(): Promise<{ runtimes: HarnessRuntimeInstanceItem[]; a2aServer?: HarnessInboundA2aStatus }>
  createA2aRuntime(input: { name: string; baseUrl: string; token?: string; apiKey?: string }): Promise<{ runtime: HarnessRuntimeInstanceItem }>
  probeRuntime(id: string): Promise<{ runtime?: HarnessRuntimeInstanceItem } | void>
  removeRuntime(id: string): Promise<{ id: string; removed: boolean }>
}

export interface MultiAgentDispatchDeps {
  transport: MultiAgentTransport | null
  overview?: HarnessOverviewPayload | null
  liveAgents?: HarnessOverviewPayload["agents"] | null
  onAgentsUpdated?: (agents: HarnessOverviewPayload["agents"]) => void
  onTeamBoardUpdated?: (board: TeamBoardSnapshot) => void
  onHarnessMutated?: () => void
  showToast: (msg: string, level?: "info" | "success" | "error", durationMs?: number) => void
  setLastNotice: (msg: string) => void
}

export function parseMultiAgentSlashCommand(rawInput: string): MultiAgentSlashCommand | null {
  const trimmed = rawInput.trim()
  if (!trimmed.startsWith("/")) return null
  const parts = trimmed.split(/\s+/)
  const head = parts[0].toLowerCase()
  const rest = parts.slice(1)

  if (head === "/agents" || head === "/subagents" || head === "/subagent") {
    return { kind: "agents" }
  }

  if (head === "/team") {
    const sub = (rest[0] || "status").toLowerCase()
    if (sub === "status" || sub === "board" || sub === "list") return { kind: "team", action: "status" }
    if (sub === "on" || sub === "enable") return { kind: "team", action: "on" }
    if (sub === "off" || sub === "disable") return { kind: "team", action: "off" }
    return { kind: "team", action: "usage", rawArg: rest.join(" ") }
  }

  if (head === "/a2a") {
    const sub = (rest[0] || "status").toLowerCase()
    if (sub === "status" || sub === "list") return { kind: "a2a", action: "status" }
    if (sub === "server") {
      const action = (rest[1] || "status").toLowerCase()
      if (action === "status") return { kind: "a2a", action: "status" }
      if (action === "stop") return { kind: "a2a", action: "server-stop" }
      if (action === "start") {
        let port: number | undefined
        let name: string | undefined
        let token: string | undefined
        let apiKey: string | undefined
        for (let i = 2; i < rest.length; i++) {
          const cur = rest[i]
          if (cur === "--port" && i + 1 < rest.length) {
            const p = Number.parseInt(rest[++i], 10)
            if (Number.isFinite(p) && p >= 0) port = p
          } else if (cur === "--name" && i + 1 < rest.length) {
            name = rest[++i]
          } else if (cur === "--token" && i + 1 < rest.length) {
            token = rest[++i]
          } else if (cur === "--api-key" && i + 1 < rest.length) {
            apiKey = rest[++i]
          } else if (/^\d+$/.test(cur) && port === undefined) {
            port = Number.parseInt(cur, 10)
          }
        }
        return { kind: "a2a", action: "server-start", port, name, token, apiKey }
      }
      return { kind: "a2a", action: "usage", rawArg: rest.join(" ") }
    }
    if (sub === "add") {
      const name = rest[1]
      const baseUrl = rest[2]
      if (!name || !baseUrl || name.startsWith("--") || baseUrl.startsWith("--")) {
        return { kind: "a2a", action: "usage", rawArg: rest.join(" ") }
      }
      let token: string | undefined
      let apiKey: string | undefined
      for (let i = 3; i < rest.length; i++) {
        if (rest[i] === "--token" && i + 1 < rest.length) token = rest[++i]
        else if (rest[i] === "--api-key" && i + 1 < rest.length) apiKey = rest[++i]
      }
      return { kind: "a2a", action: "add", name, baseUrl, token, apiKey }
    }
    if (sub === "probe" && rest[1]) return { kind: "a2a", action: "probe", id: rest[1] }
    if ((sub === "remove" || sub === "rm" || sub === "delete") && rest[1]) {
      return { kind: "a2a", action: "remove", id: rest[1] }
    }
    return { kind: "a2a", action: "usage", rawArg: rest.join(" ") }
  }

  return null
}

export function formatTeamBoardSummary(board: TeamBoardSnapshot): string {
  const state = board.enabled ? "ON" : "OFF"
  const c = board.counts ?? { total: 0, pending: 0, inProgress: 0, completed: 0, failed: 0 }
  const lines = [
    `Agent Team [${state}] · tasks ${c.completed}/${c.total} done (${c.inProgress} active, ${c.pending} pending)`,
  ]
  for (const t of (board.tasks ?? []).slice(0, 8)) {
    const owner = t.owner ? ` @${t.owner}` : ""
    lines.push(`  [${t.status}] #${t.id} ${t.subject}${owner}`)
  }
  if ((board.tasks ?? []).length === 0) {
    lines.push(board.enabled ? "  Shared task board ready (team_task_* mounted)." : "  Run `/team on` to mount team_task_* tools.")
  }
  return lines.join("\n")
}

export function formatAgentsSummary(
  input?: HarnessOverviewPayload | HarnessOverviewPayload["agents"] | null,
): string {
  const agents =
    input && typeof input === "object" && "subagentTotal" in input
      ? (input as HarnessOverviewPayload["agents"])
      : (input as HarnessOverviewPayload | null | undefined)?.agents
  if (!agents) return "No SubAgent/Team/Worker activity recorded yet."
  const lines = [
    `Agents · Sub:${agents.subagentTotal} (${agents.subagentRunning ?? 0} running) · Team:${agents.teamTotal} (${agents.teamRunning ?? 0} running) · Worker:${agents.workerTotal} (${agents.workerRunning ?? 0} running)`,
  ]
  const list = agents.activities ?? []
  for (const act of list.slice(0, 10)) {
    const rt = act.runtimeType ? `[${act.runtimeType}]` : ""
    const dur = typeof act.durationMs === "number" ? ` ${Math.round(act.durationMs)}ms` : ""
    lines.push(`  [${act.category.toUpperCase()}][${act.status}] ${rt} ${act.label}${dur}`)
  }
  if (list.length === 0) lines.push("  No live or recent subagent/team/worker runs.")
  return lines.join("\n")
}

export function formatA2aStatus(
  server: HarnessInboundA2aStatus | undefined | null,
  runtimes: HarnessRuntimeInstanceItem[],
): string {
  const a2aRuntimes = runtimes.filter((r) => (r.runtimeType || "").toLowerCase() === "a2a")
  const lines: string[] = []
  if (server?.running) {
    lines.push(
      `Inbound A2A 1.0 [RUNNING] ${server.agentCardUrl || server.baseUrl || ""} (auth:${server.authMode || "none"}, req:${server.requestCount ?? 0})`,
    )
  } else {
    lines.push("Inbound A2A 1.0 [STOPPED] — run `/a2a server start [--port 0] [--token <secret>]`")
  }
  lines.push(`Outbound A2A Peers (${a2aRuntimes.length}):`)
  for (const rt of a2aRuntimes.slice(0, 8)) {
    const proto = rt.protocol || "a2a"
    const skillsCount = rt.skills?.length ?? 0
    lines.push(`  ${rt.id} · ${rt.name} [${rt.health}] (${proto}${skillsCount ? `, ${skillsCount} skills` : ""}) ${rt.baseUrl || ""}`)
  }
  if (a2aRuntimes.length === 0) {
    lines.push("  None configured. Run `/a2a add <name> <baseUrl> [--token <secret>]`.")
  }
  return lines.join("\n")
}

export async function executeMultiAgentSlashCommand(
  cmd: MultiAgentSlashCommand,
  deps: {
    transport: MultiAgentTransport | null
    overview?: HarnessOverviewPayload | null
    liveAgents?: HarnessOverviewPayload["agents"] | null
    onAgentsUpdated?: (agents: HarnessOverviewPayload["agents"]) => void
    onTeamBoardUpdated?: (board: TeamBoardSnapshot) => void
    onHarnessMutated?: () => void
  },
): Promise<{ text: string; level: "info" | "success" | "error" }> {
  if (cmd.kind === "agents") {
    const cached = deps.liveAgents ?? deps.overview?.agents ?? null
    if (deps.transport) {
      try {
        const fetched = await deps.transport.getAgentsSnapshot()
        if (fetched) {
          deps.onAgentsUpdated?.(fetched)
          return { text: formatAgentsSummary(fetched), level: "info" }
        }
      } catch (err) {
        if (cached) {
          return { text: formatAgentsSummary(cached), level: "info" }
        }
        return { text: `Command failed: ${err instanceof Error ? err.message : String(err)}`, level: "error" }
      }
    }
    return { text: formatAgentsSummary(cached), level: "info" }
  }
  if (cmd.kind === "team" && cmd.action === "usage") {
    return { text: `Usage: /team [status|board|on|off] (got: ${cmd.rawArg})`, level: "error" }
  }
  if (cmd.kind === "a2a" && cmd.action === "usage") {
    return {
      text: "Usage: /a2a [status | server start [--port N] [--name X] [--token T] | server stop | add <name> <url> [--token T] | probe <id> | remove <id>]",
      level: "error",
    }
  }
  if (!deps.transport) {
    return { text: "Backend daemon is not connected.", level: "error" }
  }

  try {
    if (cmd.kind === "team") {
      const board =
        cmd.action === "status"
          ? await deps.transport.getTeamBoard()
          : await deps.transport.setTeamEnabled(cmd.action === "on")
      deps.onTeamBoardUpdated?.(board)
      return {
        text: formatTeamBoardSummary(board),
        level: cmd.action === "status" ? "info" : "success",
      }
    }

    if (cmd.kind === "a2a") {
      if (cmd.action === "status") {
        const [srv, list] = await Promise.all([
          deps.transport.getInboundA2aStatus().catch(() => null),
          deps.transport.listRuntimes().catch(() => ({ runtimes: [], a2aServer: undefined })),
        ])
        return { text: formatA2aStatus(srv ?? list.a2aServer, list.runtimes ?? []), level: "info" }
      }
      if (cmd.action === "server-start") {
        const status = await deps.transport.startInboundA2aServer({
          port: cmd.port,
          name: cmd.name,
          token: cmd.token,
          apiKey: cmd.apiKey,
          authMode: cmd.token ? "bearer" : cmd.apiKey ? "api-key" : "none",
        })
        deps.onHarnessMutated?.()
        return {
          text: `Inbound A2A 1.0 Server started: ${status.agentCardUrl || status.baseUrl || "ready"}`,
          level: "success",
        }
      }
      if (cmd.action === "server-stop") {
        await deps.transport.stopInboundA2aServer()
        deps.onHarnessMutated?.()
        return { text: "Inbound A2A 1.0 Server stopped.", level: "success" }
      }
      if (cmd.action === "add") {
        const res = await deps.transport.createA2aRuntime({
          name: cmd.name,
          baseUrl: cmd.baseUrl,
          token: cmd.token,
          apiKey: cmd.apiKey,
        })
        deps.onHarnessMutated?.()
        const rt = res.runtime
        return {
          text: `Added A2A runtime ${rt.name} (${rt.id}) [${rt.health}]: ${rt.probeMessage || rt.baseUrl || ""}`,
          level: rt.health === "ready" ? "success" : "info",
        }
      }
      if (cmd.action === "probe") {
        const res = await deps.transport.probeRuntime(cmd.id)
        deps.onHarnessMutated?.()
        const rt = res && "runtime" in res ? res.runtime : undefined
        return {
          text: rt ? `Probed ${rt.name} [${rt.health}]: ${rt.probeMessage || "ok"}` : `Probed runtime ${cmd.id}`,
          level: "info",
        }
      }
      if (cmd.action === "remove") {
        const res = await deps.transport.removeRuntime(cmd.id)
        deps.onHarnessMutated?.()
        return {
          text: res.removed ? `Removed A2A runtime ${cmd.id}` : `Runtime ${cmd.id} not found`,
          level: res.removed ? "success" : "error",
        }
      }
    }
    return { text: "Unsupported command.", level: "error" }
  } catch (err) {
    return { text: `Command failed: ${err instanceof Error ? err.message : String(err)}`, level: "error" }
  }
}

export function createDaemonMultiAgentTransport(
  getConfig: () => { baseUrl?: string; token?: string },
): MultiAgentTransport | null {
  const cfg = getConfig()
  if (!cfg.baseUrl) return null
  const req = async <T>(method: string, path: string, body?: unknown): Promise<T> => {
    const base = (getConfig().baseUrl || "").replace(/\/+$/, "")
    const tok = getConfig().token
    const headers: Record<string, string> = { Accept: "application/json" }
    if (body !== undefined) headers["Content-Type"] = "application/json"
    if (tok) headers.Authorization = `Bearer ${tok}`
    const res = await fetch(`${base}${path}`, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    })
    const text = await res.text()
    const parsed = text ? JSON.parse(text) : {}
    if (!res.ok) {
      throw new Error((parsed as { error?: string }).error || `HTTP ${res.status}`)
    }
    return parsed as T
  }
  return {
    getTeamBoard: () => req<TeamBoardSnapshot>("GET", "/team/board"),
    setTeamEnabled: (enabled) => req<TeamBoardSnapshot>("POST", "/team/enabled", { enabled }),
    getAgentsSnapshot: () => req<HarnessOverviewPayload["agents"]>("GET", "/harness/agents"),
    getInboundA2aStatus: () => req<HarnessInboundA2aStatus>("GET", "/a2a/server/status"),
    startInboundA2aServer: (input) => req<HarnessInboundA2aStatus>("POST", "/a2a/server/start", input),
    stopInboundA2aServer: () => req<HarnessInboundA2aStatus>("POST", "/a2a/server/stop", {}),
    listRuntimes: () => req<{ runtimes: HarnessRuntimeInstanceItem[]; a2aServer?: HarnessInboundA2aStatus }>("GET", "/harness/runtimes"),
    createA2aRuntime: (input) => req<{ runtime: HarnessRuntimeInstanceItem }>("POST", "/harness/runtime/create", { ...input, runtimeType: "a2a" }),
    probeRuntime: (id) => req<{ runtime?: HarnessRuntimeInstanceItem }>("POST", "/harness/runtime/probe", { id }),
    removeRuntime: (id) => req<{ id: string; removed: boolean }>("POST", "/harness/runtime/remove", { id }),
  }
}

export function tryDispatchMultiAgentSlashCommand(rawInput: string, deps: MultiAgentDispatchDeps): boolean {
  const cmd = parseMultiAgentSlashCommand(rawInput)
  if (!cmd) return false
  void executeMultiAgentSlashCommand(cmd, deps).then((res) => {
    deps.setLastNotice(res.text.split("\n")[0] || res.text)
    deps.showToast(res.text, res.level, 5000)
  })
  return true
}
