import assert from "node:assert/strict"
import test from "node:test"
import {
  appendWorkspaceQuery,
  applyWorkspaceHeaders,
  isPrintableAscii,
} from "./workspaceTransport.ts"

const ISO_8859_1_RE = /^[\x00-\xFF]*$/

test("applyWorkspaceHeaders keeps all header values strictly ISO-8859-1 for Chinese paths", () => {
  const ws = "/Users/dev/工作区/数据中心创新项目申请"
  const headers = applyWorkspaceHeaders({ "Content-Type": "application/json" }, ws)

  assert.equal(headers["x-ai4j-workspace"], undefined)
  assert.equal(headers["x-ai4j-workspace-utf8"], encodeURIComponent(ws))
  for (const [k, v] of Object.entries(headers)) {
    assert.match(v, ISO_8859_1_RE, `Header ${k} must be ISO-8859-1 safe`)
  }
})

test("applyWorkspaceHeaders preserves legacy x-ai4j-workspace header for ASCII paths", () => {
  const ws = "/Users/dev/meteorology-viewer"
  const headers = applyWorkspaceHeaders({}, ws)

  assert.equal(headers["x-ai4j-workspace"], ws)
  assert.equal(headers["x-ai4j-workspace-utf8"], encodeURIComponent(ws))
  assert.equal(isPrintableAscii(ws), true)
  assert.equal(isPrintableAscii("/Users/dev/数据中心"), false)
})

test("appendWorkspaceQuery encodes Unicode, spaces, and percent signs without duplicating param", () => {
  const ws = "G:\\项目\\数据中心 100% 申请"
  const withQuery = appendWorkspaceQuery("http://127.0.0.1:8080/initialize", ws)
  assert.equal(
    withQuery,
    `http://127.0.0.1:8080/initialize?workspace=${encodeURIComponent(ws)}`,
  )
  assert.equal(
    appendWorkspaceQuery("http://127.0.0.1:8080/files/tree?depth=2", ws),
    `http://127.0.0.1:8080/files/tree?depth=2&workspace=${encodeURIComponent(ws)}`,
  )
  assert.equal(appendWorkspaceQuery(withQuery, ws), withQuery)
  assert.equal(
    appendWorkspaceQuery("http://127.0.0.1:8080/event?workspace=already", ws),
    "http://127.0.0.1:8080/event?workspace=already",
  )
})
