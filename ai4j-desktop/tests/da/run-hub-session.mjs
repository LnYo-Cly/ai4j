// Run from ai4j-desktop with a packaged CLI. Use --explore to export a fresh da recording.
import { spawn } from "node:child_process"
import { createServer } from "node:http"
import { randomUUID } from "node:crypto"
import { once } from "node:events"
import { copyFile, mkdir, mkdtemp, readdir, rm } from "node:fs/promises"
import { tmpdir } from "node:os"
import { join, resolve } from "node:path"
import { build } from "vite"
import assert from "node:assert/strict"

const target = resolve("../ai4j-cli/target")
const jar = join(target, (await readdir(target)).find(f => f.endsWith("-jar-with-dependencies.jar")))
const outDir = resolve(".da/hub-session")
const caseFile = resolve("tests/da/hub-session.yaml")
if (!process.argv.includes("--reuse-build")) {
  await build({ logLevel: "error", build: { outDir, rollupOptions: { input: resolve("tests/da/hub-session.html") } } })
  await copyFile(join(outDir, "tests/da/hub-session.html"), join(outDir, "index.html"))
}
const home = await mkdtemp(join(tmpdir(), "studio-hub-"))
const workspace = join(home, "workspace")
await mkdir(workspace)
const session = "/api/harness/center/session"
const key = randomUUID()
let reads = 0
const hub = createServer((req, res) => {
  const url = new URL(req.url, "http://localhost")
  const valid = req.headers.authorization === "Bearer " + key && req.headers["x-ai4j-tenant-id"] === "team"
    && url.searchParams.get("scope") === "project"
  res.writeHead(valid ? 200 : 401, { "Content-Type": "application/json" })
  if (!valid) return res.end("{}")
  const task = url.pathname === "/api/harness/tasks"
  if (task) reads++
  res.end(JSON.stringify(task ? { items: [{ taskId: "remote-task", title: "Restored from Hub", scopeKey: "project" }] }
    : url.pathname.endsWith("/agenda") ? { awaitingRuling: [], answeredPendingFollowUp: [] } : { items: [] }))
})
let daemon
async function start() {
  daemon = spawn("java", ["-Duser.home=" + home, "-jar", jar, "serve", "--host", "127.0.0.1", "--port", "0",
    "--workspace", workspace, "--no-auth", "--no-daemon-file", "--web-dir", outDir],
  { env: { ...process.env, HOME: home, USERPROFILE: home }, stdio: ["ignore", "pipe", "ignore"] })
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error("Daemon startup timeout")), 90000)
    let data = ""
    daemon.stdout.on("data", chunk => {
      data += chunk
      for (const line of data.split(/\r?\n/)) {
        try {
          const { url } = JSON.parse(line)
          if (url) { clearTimeout(timeout); resolve(url) }
        } catch { /* non-JSON startup line */ }
      }
    })
    daemon.once("exit", code => { clearTimeout(timeout); reject(new Error("Daemon exited " + code)) })
  })
}
async function stop() {
  if (!daemon || daemon.exitCode !== null || daemon.signalCode !== null) return
  const done = once(daemon, "exit")
  daemon.kill()
  await done
}
async function da(...args) {
  const child = spawn("da", args, { stdio: ["ignore", "pipe", "pipe"] })
  let output = ""
  child.stdout.on("data", chunk => { output += chunk })
  child.stderr.on("data", () => {})
  const [code] = await once(child, "exit")
  if (code !== 0) {
    if (args[0] === "run") console.error(JSON.parse(output).summary)
    throw new Error("da " + args.slice(0, 2).join(" ") + " exit " + code)
  }
  return output
}
async function readStatus(base) {
  const res = await fetch(base + session)
  assert.equal(res.status, 200)
  const body = await res.text()
  assert.ok(!body.includes(key) && !body.includes("tokenRef"))
  return JSON.parse(body).sessions
}
async function explore(url) {
  const { session_id: id } = JSON.parse(await da("session", "start", "--output", "json"))
  const step = (op, arg) => da("session", "step", id, op, "--arg", arg)
  try {
    await step("browser.open", "url=" + url)
    await step("browser.wait", "testid=remote-task")
    await step("browser.read", "testid=remote-task")
    await step("browser.click", "testid=settings-revoke-http-office")
    await step("browser.wait", "testid=settings-center-signin-office")
    await da("session", "export", id, "-o", join(outDir, "explored.yaml"), "--name", "Restored Hub login and revocation")
    console.log("Exported the browser flow to .da/hub-session/explored.yaml")
  } finally { await da("session", "stop", id) }
}
try {
  hub.listen(0, "127.0.0.1")
  await once(hub, "listening")
  // A local IPv4-mapped IPv6 address exercises the Desktop HTTP trust gate.
  const baseUrl = "http://[::ffff:127.0.0.1]:" + hub.address().port
  const profile = { centerId: "office", baseUrl, basePath: "/api/harness", tenantId: "team", principalId: "reader" }
  let base = await start()
  const res = await fetch(base + session, { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ ...profile, accessToken: key }) })
  assert.equal(res.status, 200)
  assert.ok(!(await res.text()).includes(key))
  await stop()
  base = await start()
  assert.equal((await readStatus(base)).office?.signedIn, true)
  console.log("Daemon restart restored redacted status")
  const url = base + "/?hub=" + encodeURIComponent(baseUrl)
  if (process.argv.includes("--explore")) await explore(url)
  else {
    console.log((await da("lint", caseFile)).trim())
    const record = process.env.AI4J_DA_RECORD || join(target, "da-hub-" + Date.now())
    const result = JSON.parse(await da("run", caseFile, "--var", "base=" + url, "--record", record, "--output", "json", "--trace-steps"))
    console.log(JSON.stringify(result.summary))
  }
  assert.equal(reads, 1)
  assert.deepEqual(Object.keys(await readStatus(base)), [])
  await stop()
  base = await start()
  assert.deepEqual(Object.keys(await readStatus(base)), [])
  const denied = await fetch(base + session + "/request", { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ ...profile, method: "GET", path: "/tasks?scope=project" }) })
  assert.equal(denied.status, 401)
  assert.equal(reads, 1)
  console.log("Confirmed one authenticated remote task read, durable revocation and 401 after restart")
} finally {
  await stop()
  hub.close()
  await rm(home, { recursive: true, force: true, maxRetries: 5 })
}
