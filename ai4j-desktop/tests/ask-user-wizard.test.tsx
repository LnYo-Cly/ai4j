import { afterEach, expect, mock, test } from "bun:test"
import React, { act } from "react"
import { I18nextProvider } from "react-i18next"
import type { A2uiSurfaceState } from "@/a2ui/types"
import { A2uiSurfaceRenderer } from "@/components/a2ui/A2uiSurfaceRenderer"
import i18n from "@/i18n"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
afterEach(async () => { while (cleanups.length) await cleanups.pop()!() })

function props(node: FakeNode | null) {
  expect(node).not.toBeNull()
  const key = Object.keys(node!).find((k) => k.startsWith("__reactProps$"))!
  return (node as any)[key]
}

test("active blocking ask_user form renders stepped 1/2 wizard with Recommended badge and Other custom input", async () => {
  const { container, root } = installTestDom(cleanups)
  const dataModel: Record<string, unknown> = { runtime: "sdk", scope: "both" }
  const updates: Array<[string, unknown]> = []
  const actions: Array<string> = []
  const surface: A2uiSurfaceState = {
    surfaceId: "ask-1",
    catalogId: "https://a2ui.org/specification/v0_10/basic_catalog.json",
    rootId: "root",
    title: "Confirm dispatch",
    blocking: true,
    sendDataModel: true,
    state: "active",
    components: {
      root: { id: "root", component: "Card", child: "form_col" },
      form_col: { id: "form_col", component: "Column", children: ["title_text", "field_runtime", "field_scope", "submit_btn"] },
      title_text: { id: "title_text", component: "Text", text: "Confirm dispatch", variant: "h3" },
      field_runtime: { id: "field_runtime", component: "ChoicePicker", label: "Choose runtime", value: { "@path": "/runtime" }, options: ["sdk", "kimi"] },
      field_scope: { id: "field_scope", component: "ChoicePicker", label: "Choose scope", value: { "@path": "/scope" }, options: ["both", "only-1"] },
      submit_btn: { id: "submit_btn", component: "Button", label: "Submit", variant: "primary" },
    },
    dataModel,
  }
  const onUpdatePath = mock((_sid: string, path: string, val: unknown) => {
    updates.push([path, val])
    dataModel[path.replace(/^\//, "")] = val
  })
  const onAction = mock((_sid: string, name: string) => { actions.push(name) })

  const render = () => act(async () => {
    root.render(<I18nextProvider i18n={i18n}>
      <A2uiSurfaceRenderer surface={{ ...surface, dataModel: { ...dataModel } }} onUpdatePath={onUpdatePath} onAction={onAction} />
    </I18nextProvider>)
  })
  await render()

  const get = (id: string) => container.querySelector(`[data-testid="${id}"]`)
  expect(get("ask-user-wizard")).not.toBeNull()
  expect(get("ask-user-stepper")?.textContent).toContain("1/2")
  expect(get("ask-user-step-title")?.textContent).toBe("Choose runtime")
  expect(get("ask-user-recommended-badge")).not.toBeNull()

  // Activate Other custom input on step 1
  await act(async () => { props(get("ask-user-other-trigger")?.parentNode ?? null).onClick() })
  await act(async () => { props(get("ask-user-other-input")).onChange({ target: { value: "custom-acp" } }) })
  expect(updates.some(([p, v]) => p === "/runtime" && v === "custom-acp")).toBe(true)

  // Continue to step 2 (not submitted yet)
  await act(async () => { props(get("ask-user-continue")).onClick() })
  expect(actions.length).toBe(0)
  expect(get("ask-user-stepper")?.textContent).toContain("2/2")
  expect(get("ask-user-step-title")?.textContent).toBe("Choose scope")

  // Submit on final step
  await act(async () => { props(get("ask-user-continue")).onClick() })
  expect(actions).toEqual(["submitForm"])
})
