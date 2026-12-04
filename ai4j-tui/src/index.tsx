#!/usr/bin/env bun
import { render } from "@opentui/solid"
import { basename } from "node:path"
import { App } from "./App.js"
import {
  parseTuiLaunchArgs,
  resolveTuiStartupTargets,
  upsertCenterProfileInFile,
} from "./client/centerProfileStore.js"
import { DaemonBackendClient } from "./client/daemonClient.js"
import { StdioBackendClient } from "./client/stdioClient.js"
import type { Ai4jBackendClient } from "./client/types.js"

function printHelp() {
  console.log(`ai4j studio — OpenCode-grade OpenTUI frontend for ai4j-sdk

Usage:
  ai4j [options]

Options:
  --workspace, -w <dir>   Target project workspace (default: current directory)
  --attach <url>          Attach to a running ai4j daemon or Harness Center URL (auto-probed)
  --center <url>          Explicitly attach to a Harness Center Control Plane URL
  --profile, -p <name>    Load or save a named Center profile in ~/.ai4j/center-profiles.json
  --tenant, -t <id>       Target multi-tenant Center tenantId (X-Ai4j-Tenant-Id)
  --base-path <path>      Center Control Plane base path (default: /api/harness)
  --token <token>         Bearer token when attaching to an authenticated daemon/center
  --stdio                 Use isolated per-window STDIO NDJSON bridge (\`ai4j-cli rpc\`)
  --jar <path>            Explicit path to ai4j-cli fat JAR (auto-discovered by default)
  --demo                  Run offline visual showcase without Java backend
  -h, --help              Show this help message

Shortcuts inside TUI:
  Ctrl+K    Connect / switch model provider (saved to ~/.ai4j/providers.json)
  Ctrl+P    Command palette
  Ctrl+G    Harness Control Plane (press 'f' for Fullscreen Center Dual-Pane)
  Ctrl+T    Cycle built-in themes
  Ctrl+B    Toggle right sidebar
  Ctrl+D    Toggle unified / split diff view
  Tab       Toggle BUILD / PLAN mode
  Esc       Close modal or abort active turn
  Ctrl+C    Quit

Center Slash Commands:
  /center              Open Fullscreen Center Dual-Pane (f/n/p/y/x/s/a/l)
  /center status       Show attached profile, auth state, and live SSE sequence
  /center methods      Discover backend /api/auth/methods providers
  /center login        Sign in via Local / Password / OIDC / Device Code
  /center device       Start OIDC Device Code flow (/center device-complete)
  /center token <jwt>  Authenticate with an issued Bearer token
  /decisions           Inspect recorded architecture decisions
  /readset             Inspect causal read-set freshness & STALE_READ_SET state
  /facts               Inspect verified ledger facts
  /blockers            Inspect Work-to-Task blocker tree & open escalations`)
}

const flags = parseTuiLaunchArgs(process.argv.slice(2))
if (flags.help) {
  printHelp()
  process.exit(0)
}

const startup = await resolveTuiStartupTargets(flags)
if (
  startup.mode === "center" &&
  startup.centerProfile &&
  flags.profileName &&
  (flags.centerUrl || flags.attachUrl)
) {
  upsertCenterProfileInFile(startup.centerProfile, { setActive: true })
}

let client: Ai4jBackendClient | undefined
if (startup.mode === "daemon") {
  client = flags.stdio
    ? new StdioBackendClient({ workspace: flags.workspace, jarPath: flags.jarPath })
    : new DaemonBackendClient({
        workspace: flags.workspace,
        attachUrl: startup.daemonAttachUrl,
        attachToken: startup.daemonAttachToken,
        jarPath: flags.jarPath,
      })
}

await render(
  () => (
    <App
      client={client}
      demoMode={flags.demo}
      initialWorkspaceName={basename(flags.workspace) || flags.workspace}
      initialCenterProfile={startup.centerProfile ?? undefined}
      initialCenterOpen={startup.mode === "center"}
    />
  ),
  {
    exitOnCtrlC: true,
    targetFps: 30,
    useMouse: true,
  },
)
