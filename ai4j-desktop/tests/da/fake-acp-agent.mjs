// Deterministic, model-free ACP stdio agent used as the "detected CLI" of the ACP onboarding
// acceptance case. It answers `--version` for the local detector and speaks the newline-delimited
// JSON-RPC subset the daemon uses for a connectivity test, echoing how it was launched:
//   home=host|isolated  -> whether HOME was redirected into an acp-profiles/<id> directory
//   key=<last4>|none    -> whether the relay API key reached the process as KIMI_API_KEY
//   base=<host>|none    -> whether the relay Base URL reached the process as KIMI_BASE_URL
import { createInterface } from "node:readline"

const argv = process.argv.slice(2)
if (argv.includes("--version") || argv.includes("-V")) {
  process.stdout.write("kimi 9.9.9\n")
  process.exit(0)
}

const home = process.env.HOME || process.env.USERPROFILE || ""
const key = process.env.KIMI_API_KEY || ""
const baseUrl = process.env.KIMI_BASE_URL || ""
let baseHost = "none"
if (baseUrl) {
  try {
    baseHost = new URL(baseUrl).host
  } catch {
    baseHost = "set"
  }
}
const reply = `OK home=${home.includes("acp-profiles") ? "isolated" : "host"} key=${key ? key.slice(-4) : "none"} base=${baseHost}`

let currentModel = "fake-model"
const write = (frame) => process.stdout.write(`${JSON.stringify(frame)}\n`)
const result = (id, payload) => write({ jsonrpc: "2.0", id, result: payload })

const rl = createInterface({ input: process.stdin })
rl.on("line", (line) => {
  const text = line.trim()
  if (!text) return
  let msg
  try {
    msg = JSON.parse(text)
  } catch {
    return
  }
  const { id, method } = msg
  if (method === "initialize") {
    result(id, { protocolVersion: 1, agentInfo: { name: "fake-acp", version: "9.9.9" } })
  } else if (method === "session/new") {
    result(id, { sessionId: "fake-session-1" })
  } else if (method === "session/set_model") {
    currentModel = msg.params?.modelId || currentModel
    result(id, { modelId: currentModel })
  } else if (method === "session/prompt") {
    write({
      jsonrpc: "2.0",
      method: "session/update",
      params: { update: { sessionUpdate: "agent_message_chunk", content: { type: "text", text: reply } } },
    })
    result(id, { stopReason: "end_turn" })
  } else if (id !== undefined && id !== null) {
    result(id, {})
  }
})
rl.on("close", () => process.exit(0))
