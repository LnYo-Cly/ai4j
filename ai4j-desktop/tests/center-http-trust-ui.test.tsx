import { afterEach, expect, test } from "bun:test"
import React, { act } from "react"
import { I18nextProvider } from "react-i18next"
import { CenterAuthShell, type CenterAuthShellProps } from "../src/components/control-plane/CenterAuthShell"
import i18n from "../src/i18n"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => void | Promise<void>> = []
afterEach(async () => { for (const cleanup of cleanups.splice(0)) await cleanup() })
const hub = { id: "saved", name: "Team", baseUrl: "http://hub.example:8080/gateway", basePath: "/custom" }
const target = `${hub.baseUrl}${hub.basePath}`
const principal = { principalId: "tester", tenantId: "team", displayName: "Tester", roles: [] }
const defaults: CenterAuthShellProps = {
  profiles: [hub], activeProfile: hub, principal: null, discovery: {
    multiTenant: false, minEdgeProtocolVersion: 1, currentEdgeProtocolVersion: 1,
    methods: [{ providerId: "accounts", displayName: "Accounts", authMode: "PASSWORD_TOKEN", loginSupported: true,
      multiTenantSupported: false, logoutSupported: true, tokenRevocationSupported: false, directorySupported: false,
      loginFields: ["username", "password"], metadata: {} }],
  },
  onDiscover() {}, onSelectProfile() {}, onSaveProfile() {}, onLogin() {},
}

function setup() {
  const { root, container, doc } = installTestDom(cleanups)
  // Supply the form properties that the shared minimal DOM does not emulate.
  const create = doc.createElement
  doc.createElement = (tag) => {
    const node = create(tag)
    if (tag === "select") Object.defineProperty(node, "options", { get: () => node.children })
    if (tag === "input") Object.defineProperty(node, "type", { get: () => node.getAttribute("type"), set: v => node.setAttribute("type", v) })
    return node
  }
  const requests: boolean[] = []
  const render = async (props: Partial<CenterAuthShellProps> = {}) => {
    await act(async () => root.render(<I18nextProvider i18n={i18n}>
      <CenterAuthShell {...defaults} onHttpTrustChange={async next => { requests.push(next) }} {...props} />
    </I18nextProvider>))
  }
  const get = (id: string) => container.querySelector(`[data-testid="${id}"]`)
  const box = () => get("center-http-trust") as FakeNode & { checked: boolean }
  const toggle = async () => act(async () => {
    const checkbox = box()
    checkbox.checked = !checkbox.checked
    checkbox.click()
  })
  return { render, get, container, box, requests, toggle }
}

test("Desktop shows the saved API target and waits for the parent to grant and revoke HTTP access", async () => {
  const { render, box, get, container, requests, toggle } = setup()
  await render()
  expect(container.querySelector("code")?.textContent).toBe(target)
  expect(container.textContent).toContain(i18n.t("center.auth.httpRisk"))
  expect(container.textContent).toContain(i18n.t("center.auth.httpTrustDuration"))
  expect(box().checked).toBe(false)
  expect(get("center-auth-field-password")).toBeNull()
  await toggle()
  expect(requests).toEqual([true])
  expect(get("center-auth-submit")).toBeNull()
  await render({ httpTrusted: true })
  expect(get("center-auth-field-password")).not.toBeNull()
  await render({ httpTrusted: true, principal })
  expect(get("center-auth-principal")).not.toBeNull()
  expect(box().checked).toBe(true)
  await toggle()
  expect(requests).toEqual([true, false])
  await render({ httpTrusted: false })
  expect(get("center-auth-submit")).toBeNull()
})

test("drafts cannot be authorized and an open editor keeps the saved target visible", async () => {
  const { render, box, container, get, requests } = setup()
  await render()
  const add = container.querySelectorAll("button").find(node => node.textContent === i18n.t("center.profile.addProfile"))!
  await act(async () => add.click())
  expect(box().hasAttribute("disabled")).toBe(true)
  expect(container.querySelector("code")?.textContent).toBe(target)
  expect(requests).toEqual([])
  await render({ activeProfile: { ...hub, basePath: "/unsaved" }, httpTrusted: true })
  expect(box()).toBeNull()
  expect(get("center-auth-submit")).toBeNull()
})

test("pending and failed updates keep credentials hidden and failed grants do not expose raw errors", async () => {
  const { render, box, container, toggle, get } = setup()
  let reject!: (error: Error) => void
  const pending = new Promise<void>((_, fail) => { reject = fail })
  await render({ onHttpTrustChange: () => pending })
  await toggle()
  expect(box().hasAttribute("disabled")).toBe(true)
  expect(get("center-auth-submit")).toBeNull()
  await act(async () => reject(new Error("raw backend details")))
  expect(container.querySelector('[role="alert"]')?.textContent).toBe(i18n.t("center.auth.httpTrustFailed"))
  expect(container.textContent).not.toContain("raw backend details")
  expect(box().hasAttribute("disabled")).toBe(false)
  expect(get("center-auth-submit")).toBeNull()
  const changed = { ...hub, basePath: "/new" }
  await render({ activeProfile: changed, profiles: [changed] })
  expect(container.querySelector('[role="alert"]')).toBeNull()
})

test("a late failure from another Hub cannot affect this Hub's grant or warning", async () => {
  const { render, box, container, toggle } = setup()
  let reject!: (error: Error) => void
  const pending = new Promise<void>((_, fail) => { reject = fail })
  await render({ principal, httpTrusted: true, onHttpTrustChange: () => pending })
  await toggle()
  const other = { ...hub, id: "other", baseUrl: "http://other.example/custom" }
  await render({ activeProfile: other, profiles: [hub, other] })
  await act(async () => reject(new Error("old request")))
  expect(container.querySelector("code")?.textContent).toBe(other.baseUrl)
  expect(container.querySelector('[role="alert"]')).toBeNull()
  expect(box().checked).toBe(false)
  expect(box().hasAttribute("disabled")).toBe(false)
})

test("only Desktop remote HTTP profiles have trust controls, including embedded settings", async () => {
  const { render, box, get } = setup()
  await render({ webHostedMode: true, embedded: true })
  expect(box()).not.toBeNull()
  for (const props of [{ webHostedMode: true }, { onHttpTrustChange: undefined }]) {
    await render({ ...props, httpTrusted: true })
    expect(box()).toBeNull()
    expect(get("center-auth-submit")).toBeNull()
  }
  for (const baseUrl of ["https://hub.example", "http://127.0.0.1:8080", ""]) {
    const profile = { ...hub, baseUrl }
    await render({ activeProfile: profile, profiles: [profile] })
    expect(box()).toBeNull()
    expect(get("center-auth-submit")).not.toBeNull()
  }
})
