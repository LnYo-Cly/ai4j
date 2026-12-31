import assert from "node:assert/strict"
import { existsSync } from "node:fs"
import path from "node:path"
import test from "node:test"
import { fileURLToPath } from "node:url"
import { parseArgs } from "./run-da-e2e.mjs"

test("cli-session runs only the daemon API case", () => {
  const expected = fileURLToPath(new URL("../ai4j-desktop/tests/da/daemon-session-api.yaml", import.meta.url))
  assert.ok(existsSync(expected))
  assert.deepEqual(parseArgs(["--mode", "cli-session"]).casesPaths, [expected])
  assert.throws(() => parseArgs(["--mode=cli-session", "--cases", "e2e/da/cases"]), /Omit --cases/)
})

test("the default and each existing suite keep their own cases", () => {
  const suites = {
    sqlite: ["01-center-auth-and-ledger.yaml", "02-center-governance-and-db.yaml"],
    hub: ["03-hub-real-pg-e2e.yaml", "04-hub-dispatch-peer-e2e.yaml"],
    knowledge: ["05-knowledge-workbench-e2e.yaml"],
    "hub-ha": ["06-hub-cluster-ha-redis-sse-e2e.yaml"],
    "hub-collab": ["07-hub-multi-edge-collab-e2e.yaml"],
  }
  assert.deepEqual(parseArgs([]).casesPaths, parseArgs(["--mode", "sqlite"]).casesPaths)
  for (const [mode, expected] of Object.entries(suites)) {
    const files = parseArgs(["--mode", mode]).casesPaths
    assert.deepEqual(files.map((file) => path.basename(file)), expected, mode)
  }
})
