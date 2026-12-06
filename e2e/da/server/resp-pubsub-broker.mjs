/**
 * Minimal, zero-dependency RESP2 TCP Pub/Sub broker compatible with Jedis 4.x/5.x
 * (`JedisPool`, `Jedis.publish`, `JedisPubSub.psubscribe`, Redis 7 `PUBSUB NUMPAT`,
 * optional `AUTH`, and basic wake-queue list commands).
 *
 * Also exports `sendRespCommands(...)` for lightweight Redis readiness & `PUBLISH` probing.
 */

import net from "node:net"

const CRLF = Buffer.from("\r\n")
const encSimple = (s) => Buffer.from(`+${s}\r\n`, "utf8")
const encErr = (s) => Buffer.from(`-${s}\r\n`, "utf8")
const encInt = (n) => Buffer.from(`:${Math.trunc(n)}\r\n`, "utf8")
const encArray = (items) => Buffer.concat([Buffer.from(`*${items.length}\r\n`, "utf8"), ...items])

function encBulk(value) {
  if (value === null || value === undefined) return Buffer.from("$-1\r\n", "utf8")
  const payload = Buffer.isBuffer(value) ? value : Buffer.from(String(value), "utf8")
  return Buffer.concat([Buffer.from(`$${payload.length}\r\n`, "utf8"), payload, CRLF])
}

export const encodeRespCommand = (args) => encArray(args.map((a) => encBulk(String(a))))

function redisGlobToRegExp(pattern) {
  let out = "^"
  for (let i = 0; i < pattern.length; i++) {
    const ch = pattern[i]
    if (ch === "\\" && i + 1 < pattern.length) out += pattern[++i].replace(/[.*+?^${}()|[\]\\]/g, "\\$&")
    else if (ch === "*") out += ".*"
    else if (ch === "?") out += "."
    else if (ch === "[") {
      const close = pattern.indexOf("]", i + 1)
      if (close > i + 1) {
        const body = pattern.slice(i + 1, close)
        out += `[${body.startsWith("!") ? `^${body.slice(1)}` : body}]`
        i = close
      } else out += "\\["
    } else out += ch.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")
  }
  return new RegExp(`${out}$`)
}

function tryParseCommand(buf) {
  if (!buf.length) return null
  const crlf = buf.indexOf(CRLF)
  if (crlf === -1) return null
  if (buf[0] !== 0x2a) {
    const line = buf.subarray(0, crlf).toString("utf8").trim()
    return { args: line ? line.split(/\s+/) : [], rest: buf.subarray(crlf + 2) }
  }
  const count = Number.parseInt(buf.subarray(1, crlf).toString("utf8"), 10)
  if (!Number.isFinite(count) || count < 0) return { args: [], rest: buf.subarray(crlf + 2) }
  let offset = crlf + 2
  const args = []
  for (let i = 0; i < count; i++) {
    if (offset >= buf.length) return null
    if (buf[offset] !== 0x24) throw new Error(`Expected '$' at offset ${offset}`)
    const lenEnd = buf.indexOf(CRLF, offset)
    if (lenEnd === -1) return null
    const byteLen = Number.parseInt(buf.subarray(offset + 1, lenEnd).toString("utf8"), 10)
    offset = lenEnd + 2
    if (byteLen === -1) { args.push(""); continue }
    if (offset + byteLen + 2 > buf.length) return null
    args.push(buf.subarray(offset, offset + byteLen).toString("utf8"))
    offset += byteLen + 2
  }
  return { args, rest: buf.subarray(offset) }
}

function tryParseReply(buf) {
  if (!buf.length) return null
  const prefix = String.fromCharCode(buf[0])
  const end = buf.indexOf(CRLF)
  if (end === -1) return null
  const header = buf.subarray(1, end).toString("utf8")
  const after = buf.subarray(end + 2)
  if (prefix === "+") return { value: header, rest: after }
  if (prefix === "-") return { error: header, rest: after }
  if (prefix === ":") return { value: Number.parseInt(header, 10), rest: after }
  if (prefix === "$") {
    const len = Number.parseInt(header, 10)
    if (len === -1) return { value: null, rest: after }
    if (after.length < len + 2) return null
    return { value: after.subarray(0, len).toString("utf8"), rest: after.subarray(len + 2) }
  }
  if (prefix === "*") {
    const count = Number.parseInt(header, 10)
    if (count === -1) return { value: null, rest: after }
    let cur = after
    const items = []
    for (let i = 0; i < count; i++) {
      const next = tryParseReply(cur)
      if (!next) return null
      if (next.error) return next
      items.push(next.value)
      cur = next.rest
    }
    return { value: items, rest: cur }
  }
  throw new Error(`Unexpected RESP2 reply prefix '${prefix}'`)
}

export async function sendRespCommands({ host, port, password = "", commands, timeoutMs = 5000 }) {
  const queue = password ? [["AUTH", String(password)], ...commands] : [...commands]
  return new Promise((resolve, reject) => {
    const socket = net.createConnection({ host, port })
    let buf = Buffer.alloc(0)
    const results = []
    let settled = false
    const finish = (err, val) => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      try { socket.destroy() } catch { /* ignore */ }
      err ? reject(err) : resolve(val)
    }
    const timer = setTimeout(() => finish(new Error(`Timed out waiting for RESP2 reply from ${host}:${port}`)), timeoutMs)
    socket.on("error", (err) => finish(err))
    socket.on("connect", () => socket.write(Buffer.concat(queue.map(encodeRespCommand))))
    socket.on("data", (chunk) => {
      buf = Buffer.concat([buf, chunk])
      try {
        while (results.length < queue.length) {
          const parsed = tryParseReply(buf)
          if (!parsed) break
          buf = parsed.rest
          if (parsed.error) return finish(new Error(`Redis error from ${host}:${port}: ${parsed.error}`))
          results.push(parsed.value)
        }
        if (results.length === queue.length) finish(null, password ? results.slice(1) : results)
      } catch (err) { finish(err) }
    })
  })
}

function sliceRedisList(list, rawStart, rawStop) {
  const len = list.length
  let start = Number.parseInt(rawStart || "0", 10)
  let stop = Number.parseInt(rawStop || "-1", 10)
  if (start < 0) start = Math.max(0, len + start)
  if (stop < 0) stop = len + stop
  return start > stop || start >= len ? [] : list.slice(start, Math.min(len, stop + 1))
}

export async function startRespPubSubBroker({ host = "127.0.0.1", port = 0, password = "" } = {}) {
  const requiredPassword = password ? String(password) : ""
  const clients = new Set()
  const kvStore = new Map()
  const listStore = new Map()
  const send = (sock, buf) => { if (!sock.destroyed && sock.writable) sock.write(buf) }
  const totalSubs = (c) => c.channels.size + c.patterns.size
  const countUniquePatterns = () => {
    const unique = new Set()
    for (const peer of clients) for (const pat of peer.patterns.keys()) unique.add(pat)
    return unique.size
  }
  const emitUnsub = (conn, kind, targets, removeFn) => {
    if (!targets.length) { send(conn.socket, encArray([encBulk(kind), encBulk(null), encInt(totalSubs(conn))])); return }
    for (const key of targets) { removeFn(key); send(conn.socket, encArray([encBulk(kind), encBulk(key), encInt(totalSubs(conn))])) }
  }

  const handleCommand = (conn, args) => {
    if (!args.length) return
    const cmd = args[0].toUpperCase()
    if (cmd === "QUIT") { send(conn.socket, encSimple("OK")); conn.socket.end(); return }
    if (cmd === "HELLO") { send(conn.socket, encErr("ERR unknown command 'HELLO'")); return }
    if (cmd === "AUTH") {
      const provided = args.length >= 3 ? args[2] : args[1] || ""
      if (!requiredPassword || provided === requiredPassword) { conn.authenticated = true; send(conn.socket, encSimple("OK")) }
      else send(conn.socket, encErr("WRONGPASS invalid username-password pair or user is disabled."))
      return
    }
    if (requiredPassword && !conn.authenticated) { send(conn.socket, encErr("NOAUTH Authentication required.")); return }

    switch (cmd) {
      case "PING":
        send(conn.socket, totalSubs(conn) > 0
          ? encArray([encBulk("pong"), encBulk(args[1] ?? "")])
          : args[1] !== undefined ? encBulk(args[1]) : encSimple("PONG"))
        return
      case "ECHO": send(conn.socket, encBulk(args[1] ?? "")); return
      case "SELECT": send(conn.socket, encSimple("OK")); return
      case "INFO": send(conn.socket, encBulk("# Server\r\nredis_version:7.0.0-ephemeral-resp2\r\n")); return
      case "CLIENT": {
        const sub = (args[1] || "").toUpperCase()
        if (sub === "ID") send(conn.socket, encInt(conn.id))
        else if (sub === "GETNAME") send(conn.socket, encBulk(conn.name))
        else { if (sub === "SETNAME") conn.name = args[2] || null; send(conn.socket, encSimple("OK")) }
        return
      }
      case "SUBSCRIBE":
        for (const ch of args.slice(1)) { conn.channels.add(ch); send(conn.socket, encArray([encBulk("subscribe"), encBulk(ch), encInt(totalSubs(conn))])) }
        return
      case "UNSUBSCRIBE":
        emitUnsub(conn, "unsubscribe", args.length > 1 ? args.slice(1) : Array.from(conn.channels), (k) => conn.channels.delete(k))
        return
      case "PSUBSCRIBE":
        for (const pat of args.slice(1)) { conn.patterns.set(pat, redisGlobToRegExp(pat)); send(conn.socket, encArray([encBulk("psubscribe"), encBulk(pat), encInt(totalSubs(conn))])) }
        return
      case "PUNSUBSCRIBE":
        emitUnsub(conn, "punsubscribe", args.length > 1 ? args.slice(1) : Array.from(conn.patterns.keys()), (k) => conn.patterns.delete(k))
        return
      case "PUBLISH": {
        const channel = args[1] ?? ""
        const message = args[2] ?? ""
        let delivered = 0
        for (const peer of clients) {
          if (peer.channels.has(channel)) { send(peer.socket, encArray([encBulk("message"), encBulk(channel), encBulk(message)])); delivered++ }
          for (const [pat, regex] of peer.patterns.entries()) {
            if (regex.test(channel)) { send(peer.socket, encArray([encBulk("pmessage"), encBulk(pat), encBulk(channel), encBulk(message)])); delivered++ }
          }
        }
        send(conn.socket, encInt(delivered))
        return
      }
      case "PUBSUB": {
        const sub = (args[1] || "").toUpperCase()
        if (sub === "NUMPAT") send(conn.socket, encInt(countUniquePatterns()))
        else if (sub === "CHANNELS") {
          const re = args[2] ? redisGlobToRegExp(args[2]) : null
          const active = new Set()
          for (const peer of clients) for (const ch of peer.channels) if (!re || re.test(ch)) active.add(ch)
          send(conn.socket, encArray(Array.from(active).map(encBulk)))
        } else send(conn.socket, encErr(`ERR unknown PUBSUB subcommand '${sub}'`))
        return
      }
      case "RPUSH": {
        const list = listStore.get(args[1]) || []
        list.push(...args.slice(2))
        listStore.set(args[1], list)
        send(conn.socket, encInt(list.length))
        return
      }
      case "LTRIM": listStore.set(args[1], sliceRedisList(listStore.get(args[1]) || [], args[2], args[3])); send(conn.socket, encSimple("OK")); return
      case "LRANGE": send(conn.socket, encArray(sliceRedisList(listStore.get(args[1]) || [], args[2], args[3]).map(encBulk))); return
      case "EXPIRE": send(conn.socket, encInt(1)); return
      case "GET": send(conn.socket, encBulk(kvStore.has(args[1]) ? kvStore.get(args[1]) : null)); return
      case "SET": kvStore.set(args[1], args[2] ?? ""); send(conn.socket, encSimple("OK")); return
      case "SETEX": kvStore.set(args[1], args[3] ?? ""); send(conn.socket, encSimple("OK")); return
      case "DEL": { let c = 0; for (const k of args.slice(1)) if (kvStore.delete(k) || listStore.delete(k)) c++; send(conn.socket, encInt(c)); return }
      default: send(conn.socket, encErr(`ERR unknown command '${cmd}'`))
    }
  }

  let nextClientId = 1
  const server = net.createServer((socket) => {
    socket.setNoDelay(true)
    const conn = {
      id: nextClientId++, name: null, socket,
      authenticated: !requiredPassword, channels: new Set(), patterns: new Map(), buf: Buffer.alloc(0),
    }
    clients.add(conn)
    socket.on("data", (chunk) => {
      conn.buf = Buffer.concat([conn.buf, chunk])
      try {
        while (true) {
          const parsed = tryParseCommand(conn.buf)
          if (!parsed) break
          conn.buf = parsed.rest
          handleCommand(conn, parsed.args)
        }
      } catch (err) {
        send(socket, encErr(`ERR protocol error: ${err instanceof Error ? err.message : String(err)}`))
        socket.destroy()
      }
    })
    const detach = () => clients.delete(conn)
    socket.on("close", detach)
    socket.on("error", detach)
  })

  await new Promise((resolve, reject) => {
    server.once("error", reject)
    server.listen(port, host, () => { server.removeListener("error", reject); resolve() })
  })
  const addr = server.address()
  return {
    host,
    port: typeof addr === "object" && addr ? addr.port : port,
    password: requiredPassword,
    getUniquePatternCount: countUniquePatterns,
    close: async () => {
      for (const peer of Array.from(clients)) { try { peer.socket.destroy() } catch { /* ignore */ } }
      clients.clear()
      await new Promise((resolve) => server.close(() => resolve()))
    },
  }
}
