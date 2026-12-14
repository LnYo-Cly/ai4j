import { afterEach, expect, mock, test } from "bun:test"
import React, { act } from "react"
import { renderToStaticMarkup } from "react-dom/server"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import { CreateWorkspaceModal } from "../src/components/CreateWorkspaceModal"
import { LocalFolderWorkspaceSection } from "../src/components/modals/LocalFolderWorkspaceSection"
import { useCreateWorkspaceForm } from "../src/components/modals/useCreateWorkspaceForm"
import {
  canUseNativeFolderPicker,
  inferFolderDisplayName,
  pickNativeFolder,
} from "../src/lib/nativeDialog"
import { installTestDom } from "./helpers/minimalDom"

const domCleanups = []

afterEach(async () => {
  while (domCleanups.length > 0) {
    const fn = domCleanups.pop()
    await fn?.()
  }
})

function makeTauriWindow(invokeImpl) {
  return {
    tauriBridge: {
      invoke: invokeImpl,
    },
  }
}

test("canUseNativeFolderPicker enables native mode only for Tauri local targets", () => {
  const tauriWin = makeTauriWindow(async () => "/tmp/demo")
  expect(canUseNativeFolderPicker({ isLocalTarget: true, win: tauriWin })).toBe(true)
  expect(canUseNativeFolderPicker({ isLocalTarget: false, win: tauriWin })).toBe(false)
  expect(canUseNativeFolderPicker({ isLocalTarget: true, win: {} })).toBe(false)
  expect(canUseNativeFolderPicker({ isLocalTarget: false, win: {} })).toBe(false)
})

test("pickNativeFolder passes normalized args and handles selection, cancellation, and missing runtime", async () => {
  const calls = []
  const tauriWin = makeTauriWindow(async (cmd, args) => {
    calls.push({ cmd, args })
    return "  /Users/demo/projects/ai4j-sdk  "
  })

  const picked = await pickNativeFolder({
    defaultPath: " /Users/demo/projects ",
    title: " 选择本地项目文件夹 ",
    win: tauriWin,
  })
  expect(picked).toBe("/Users/demo/projects/ai4j-sdk")
  expect(calls).toEqual([
    {
      cmd: "pick_folder",
      args: {
        defaultPath: "/Users/demo/projects",
        title: "选择本地项目文件夹",
      },
    },
  ])

  const cancelWin = makeTauriWindow(async () => null)
  expect(await pickNativeFolder({ defaultPath: "   ", win: cancelWin })).toBeNull()

  await expect(pickNativeFolder({ win: {} })).rejects.toThrow("不支持系统原生文件夹选择器")
})

test("inferFolderDisplayName extracts clean folder labels for POSIX and Windows paths", () => {
  expect(inferFolderDisplayName("/Users/demo/work/ai4j-sdk")).toBe("ai4j-sdk")
  expect(inferFolderDisplayName("/Users/demo/work/ai4j-sdk/")).toBe("ai4j-sdk")
  expect(inferFolderDisplayName("/")).toBe("/")
  expect(inferFolderDisplayName("D:\\Projects\\my-service")).toBe("my-service")
  expect(inferFolderDisplayName("D:\\Projects\\my-service\\")).toBe("my-service")
  expect(inferFolderDisplayName("C:\\")).toBe("C:\\")
  expect(inferFolderDisplayName("   ")).toBe("")
})

const noop = () => {}

const baseProps = {
  onToggleManualBrowser: noop,
  onPathInputChange: noop,
  localDisplayName: "",
  onLocalDisplayNameChange: noop,
  pickingNative: false,
  busy: false,
  onPickNativeFolder: noop,
  onSubmitNativePath: noop,
  browseData: {
    currentPath: "/Users/demo",
    parentPath: "/Users",
    roots: ["/"],
    shortcuts: [{ label: "主目录", path: "/Users/demo" }],
    directories: [{ name: "projects", path: "/Users/demo/projects", isGitRepo: true }],
  },
  browseLoading: false,
  showNewFolder: false,
  onToggleNewFolder: noop,
  newFolderName: "",
  onNewFolderNameChange: noop,
  onLoadDirectory: noop,
  onCreateLocalFolder: noop,
}

test("LocalFolderWorkspaceSection defaults to native picker card in Tauri local mode", () => {
  const emptyHtml = renderToStaticMarkup(
    <LocalFolderWorkspaceSection
      {...baseProps}
      nativeAvailable={true}
      useManualBrowser={false}
      pathInput=""
    />,
  )
  expect(emptyHtml).toContain("选择本地文件夹...")
  expect(emptyHtml).toContain("改用内置目录浏览器")
  expect(emptyHtml).not.toContain("快捷位置")

  const selectedHtml = renderToStaticMarkup(
    <LocalFolderWorkspaceSection
      {...baseProps}
      nativeAvailable={true}
      useManualBrowser={false}
      pathInput="/Users/demo/projects/ai4j-sdk"
    />,
  )
  expect(selectedHtml).toContain("ai4j-sdk")
  expect(selectedHtml).toContain("/Users/demo/projects/ai4j-sdk")
  expect(selectedHtml).toContain("重新选择...")
  expect(selectedHtml).toContain("留空则默认使用「ai4j-sdk」")
})

test("LocalFolderWorkspaceSection supports manual toggle in Tauri and automatic fallback in Web/remote mode", () => {
  const manualHtml = renderToStaticMarkup(
    <LocalFolderWorkspaceSection
      {...baseProps}
      nativeAvailable={true}
      useManualBrowser={true}
      pathInput="/Users/demo"
    />,
  )
  expect(manualHtml).toContain("快捷位置")
  expect(manualHtml).toContain("调用系统选择...")
  expect(manualHtml).toContain("返回原生选择")

  const webFallbackHtml = renderToStaticMarkup(
    <LocalFolderWorkspaceSection
      {...baseProps}
      nativeAvailable={false}
      useManualBrowser={false}
      pathInput="/Users/demo"
    />,
  )
  expect(webFallbackHtml).toContain("快捷位置")
  expect(webFallbackHtml).not.toContain("返回原生选择")
  expect(webFallbackHtml).not.toContain("调用系统选择...")
})

test("useCreateWorkspaceForm and CreateWorkspaceModal tolerate missing currentPath and identityFiles from daemon", async () => {
  let browseCalls = 0
  let sshPresetCalls = 0
  const fallbackClient = {
    getTarget: () => ({ isLocal: true }),
    browseDirectory: async () => {
      browseCalls += 1
      return {}
    },
    getSshPresets: async () => {
      sshPresetCalls += 1
      return {}
    },
    addWorkspace: async () => ({ workspace: { path: "/tmp/ws" }, workspaces: [] }),
  }

  let latestForm = null
  function HookProbe({ open }) {
    latestForm = useCreateWorkspaceForm({
      open,
      client: fallbackClient,
      onClose: noop,
      onCreated: noop,
    })
    return React.createElement("div", { "data-testid": "hook-probe" }, latestForm.pathInput)
  }

  const dom = installTestDom(domCleanups)
  await act(async () => {
    dom.root.render(React.createElement(HookProbe, { open: true }))
  })
  await act(async () => {
    await Promise.resolve()
    await Promise.resolve()
  })

  expect(browseCalls).toBe(1)
  expect(sshPresetCalls).toBe(1)
  expect(latestForm).not.toBeNull()
  expect(latestForm.pathInput).toBe("")
  expect(latestForm.sshProps.sshIdentityFile).toBe("")

  // Preserves user-entered pathInput if a subsequent browseDirectory omits currentPath
  await act(async () => {
    latestForm.localProps.onPathInputChange("/ws/custom")
  })
  await act(async () => {
    latestForm.localProps.onLoadDirectory("/ws/custom")
    await Promise.resolve()
    await Promise.resolve()
  })
  expect(latestForm.pathInput).toBe("/ws/custom")

  // Guarded submit on empty path reports a validation error instead of throwing
  await act(async () => {
    latestForm.localProps.onPathInputChange("")
  })
  await act(async () => {
    latestForm.handlePrimarySubmit()
    await Promise.resolve()
  })
  expect(latestForm.error).toBeTruthy()

  // Full CreateWorkspaceModal mounts and survives async partial daemon responses without throwing
  const modalBrowseBefore = browseCalls
  const modalSshBefore = sshPresetCalls
  await act(async () => {
    dom.root.render(
      React.createElement(CreateWorkspaceModal, {
        open: true,
        client: fallbackClient,
        onClose: noop,
        onCreated: noop,
      }),
    )
  })
  await act(async () => {
    await Promise.resolve()
    await Promise.resolve()
  })

  expect(browseCalls).toBe(modalBrowseBefore + 1)
  expect(sshPresetCalls).toBe(modalSshBefore + 1)
  expect(dom.doc.querySelector('[role="dialog"]')).not.toBeNull()
  expect(dom.doc.body.textContent).toContain("快捷位置")
  expect(dom.doc.body.textContent).toContain("当前目录下无子文件夹")
})
