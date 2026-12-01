#!/usr/bin/env bun
import { render } from "@opentui/solid"
import { basename, resolve } from "node:path"
import { App } from "./App.js"
import { DaemonBackendClient } from "./client/daemonClient.js"
import { StdioBackendClient } from "./client/stdioClient.js"
import type { Ai4jBackendClient } from "./client/types.js"

interface CliLaunchFlags {
  demo: boolean
  stdio: boolean
  attachUrl?: string
  attachToken?: string
  workspace: string
  jarPath?: string
  help: boolean
}

function parseArgs(argv: string[]): CliLaunchFlags {
  const flags: CliLaunchFlags = {
    demo: false,
    stdio: false,
    workspace: process.cwd(),
    help: false,
  }
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg === "--demo") {
      flags.demo = true
    } else if (arg === "--stdio") {
      flags.stdio = true
    } else if (arg === "-h" || arg === "--help") {
      flags.help = true
    } else if (arg === "--attach" && i + 1 < argv.length) {
      flags.attachUrl = argv[++i]
    } else if (arg.startsWith("--attach=")) {
      flags.attachUrl = arg.slice("--attach=".length)
    } else if (arg === "--token" && i + 1 < argv.length) {
      flags.attachToken = argv[++i]
    } else if (arg.startsWith("--token=")) {
      flags.attachToken = arg.slice("--token=".length)
    } else if ((arg === "--workspace" || arg === "-w") && i + 1 < argv.length) {
      flags.workspace = resolve(argv[++i])
    } else if (arg.startsWith("--workspace=")) {
      flags.workspace = resolve(arg.slice("--workspace=".length))
    } else if (arg === "--jar" && i + 1 < argv.length) {
      flags.jarPath = resolve(argv[++i])
    }
  }
  if (!flags.attachUrl && process.env.AI4J_SERVER_URL) {
    flags.attachUrl = process.env.AI4J_SERVER_URL
  }
  if (!flags.attachToken && process.env.AI4J_SERVER_TOKEN) {
    flags.attachToken = process.env.AI4J_SERVER_TOKEN
  }
  return flags
}

function printHelp() {
  console.log(`ai4j studio — OpenCode-grade OpenTUI frontend for ai4j-sdk

Usage:
  ai4j [options]

Options:
  --workspace, -w <dir>   Target project workspace (default: current directory)
  --attach <url>          Attach to a running \`ai4j-cli serve\` daemon (e.g. http://127.0.0.1:4096)
  --token <token>         Bearer token when attaching to an authenticated daemon
  --stdio                 Use isolated per-window STDIO NDJSON bridge (\`ai4j-cli rpc\`)
  --jar <path>            Explicit path to ai4j-cli fat JAR (auto-discovered by default)
  --demo                  Run offline visual showcase without Java backend
  -h, --help              Show this help message

Shortcuts inside TUI:
  Ctrl+K    Connect / switch model provider (saved to ~/.ai4j/providers.json)
  Ctrl+P    Command palette
  Ctrl+T    Cycle built-in themes
  Ctrl+B    Toggle right sidebar
  Ctrl+D    Toggle unified / split diff view
  Tab       Toggle BUILD / PLAN mode
  Esc       Close modal or abort active turn
  Ctrl+C    Quit`)
}

const flags = parseArgs(process.argv.slice(2))
if (flags.help) {
  printHelp()
  process.exit(0)
}

let client: Ai4jBackendClient | undefined
if (!flags.demo) {
  client = flags.stdio
    ? new StdioBackendClient({ workspace: flags.workspace, jarPath: flags.jarPath })
    : new DaemonBackendClient({
        workspace: flags.workspace,
        attachUrl: flags.attachUrl,
        attachToken: flags.attachToken,
        jarPath: flags.jarPath,
      })
}

await render(
  () => (
    <App
      client={client}
      demoMode={flags.demo}
      initialWorkspaceName={basename(flags.workspace) || flags.workspace}
    />
  ),
  {
    exitOnCtrlC: true,
    targetFps: 30,
    useMouse: true,
  },
)
