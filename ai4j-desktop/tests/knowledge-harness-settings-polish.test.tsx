import { afterEach, describe, expect, test } from "bun:test"
import { readdirSync, readFileSync } from "node:fs"
import { join } from "node:path"
import React, { act, useEffect, useState } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { DesktopDaemonClient } from "../src/api/client"
import { HarnessView } from "../src/components/HarnessView"
import { SettingsView } from "../src/components/SettingsView"
import { KvGrid } from "../src/components/control-plane/controlPlanePrimitives"
import { KnowledgeHeaderBar } from "../src/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeTreeSidebar } from "../src/components/knowledge/KnowledgeTreeSidebar"
import { AppearanceSettingsPanel } from "../src/components/settings/AppearanceSettingsPanel"
import { SETTINGS_APPEARANCE_ID, SETTINGS_DOCTOR_ID, SETTINGS_GENERAL_ID, SETTINGS_HOST_ID, SETTINGS_MODELS_ID, SETTINGS_NETWORK_ID, SETTINGS_SYSTEM_ID, SETTINGS_USAGE_ID, SETTINGS_ABOUT_ID } from "../src/components/settings/SettingsSidebar"
import { SettingsSectionHeader } from "../src/components/settings/settingsPrimitives"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { AppSecondaryViews } from "../src/components/workbench/AppSecondaryViews"
import i18n from "../src/i18n"
import { getPresetDefaultProfile } from "../src/lib/knowledgeUtils"
import { createPaneStore } from "../src/panes/paneStore"
import type { DatasetView } from "../src/types/knowledge"
import { installTestDom, makeMockSession, makeSecondaryProps, waitForSelector } from "./helpers/minimalDom"

const SRC_ROOT = join(import.meta.dir, "../src")
const cleanups: Array<() => Promise<void>> = []

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
})

const SAMPLE_DATASET: DatasetView = {
  id: "kb-polish",
  name: "Orders Architecture Docs",
  scope: "WORKSPACE",
  sourceType: "UPLOAD",
  profile: getPresetDefaultProfile("TECH_DOC"),
  indexedProfile: getPresetDefaultProfile("TECH_DOC"),
  persistToManifest: false,
  autoSync: false,
  readOnly: false,
  reindexRequired: false,
  dirtyCount: 0,
  documentCount: 2,
  chunkCount: 14,
  vectorCount: 14,
  createdAt: 1700000000000,
  updatedAt: 1700000000000,
}

describe("Knowledge, Harness, and Settings GUI simplification & polish", () => {
  test("KnowledgeHeaderBar stays single-row with single primary CTA and subtle mounted pill, and knowledge Sparkles <= 1", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <KnowledgeHeaderBar
            activeDataset={SAMPLE_DATASET}
            isMounted={true}
            rightDrawer="xray"
            syncingDatasetId={null}
            syncProgress={null}
            onToggleMount={() => {}}
            onRequestReindex={() => {}}
            onToggleDrawer={() => {}}
            onOpenMcpModal={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )

    expect(html).toContain("h-12")
    expect(html).not.toContain("flex-wrap")
    expect(html).toContain('data-testid="kb-header-mount-btn"')
    expect(html).toContain("bg-[var(--ai4j-success-soft)]")
    expect(html).toContain('data-testid="kb-header-tuning-menu-btn"')
    expect(html).toContain('data-testid="kb-header-xray-btn"')
    // Single solid primary accent button in header (检索测试 only, not Mounted pill)
    const solidAccentButtons = html.match(/bg-\[var\(--ai4j-accent\)\]/g) ?? []
    expect(solidAccentButtons.length).toBe(1)

    const kbDir = join(SRC_ROOT, "components/knowledge")
    const sparklesFiles = readdirSync(kbDir)
      .filter((f) => f.endsWith(".tsx"))
      .filter((f) => readFileSync(join(kbDir, f), "utf8").includes("Sparkles"))
    expect(sparklesFiles.length).toBeLessThanOrEqual(1)
  })

  test("KnowledgeTreeSidebar hides ready badge on healthy documents while keeping non-ready status badges", () => {
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <KnowledgeTreeSidebar
            width={268}
            datasets={[SAMPLE_DATASET]}
            activeDatasetId={SAMPLE_DATASET.id}
            activeDocumentId="doc-ready"
            documentsByDataset={{
              [SAMPLE_DATASET.id]: [
                {
                  datasetId: SAMPLE_DATASET.id,
                  documentId: "doc-ready",
                  title: "Orders Query SLO & Indexing Guide",
                  sourceName: "orders-slo.md",
                  chunkCount: 8,
                  updatedAt: 1700000000000,
                  indexStatus: "ready",
                } as never,
                {
                  datasetId: SAMPLE_DATASET.id,
                  documentId: "doc-indexing",
                  title: "Zero-Downtime Migration Runbook",
                  sourceName: "migration.md",
                  chunkCount: 0,
                  updatedAt: 1700000000000,
                  indexStatus: "indexing",
                } as never,
                {
                  datasetId: SAMPLE_DATASET.id,
                  documentId: "doc-failed",
                  title: "Broken Spec",
                  sourceName: "broken.pdf",
                  chunkCount: 0,
                  updatedAt: 1700000000000,
                  indexStatus: "failed",
                } as never,
              ],
            }}
            syncingDatasetId={null}
            uploadingDatasetId={null}
            onSelectDataset={() => {}}
            onSelectDocument={() => {}}
            onOpenCreateDataset={() => {}}
            onOpenLinkFolder={() => {}}
            onOpenCreateNote={() => {}}
            onOpenConnectRemote={() => {}}
            onUploadFiles={() => {}}
            onSyncDataset={() => {}}
            onRequestDeleteDataset={() => {}}
            onRequestDeleteDocument={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )

    expect(html).not.toContain('data-testid="w11-index-status-ready"')
    expect(html).toContain('data-testid="w11-index-status-indexing"')
    expect(html).toContain('data-testid="w11-index-status-failed"')
  })

  test("HarnessView deduplicates embedded header chrome and KvGrid uses container-aware auto-fit grid", () => {
    const embeddedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <TooltipProvider>
          <HarnessView
            client={{} as DesktopDaemonClient}
            overview={null}
            activeNodeId="local"
            workspaceName="orders-api"
            embeddedInPane
            onOpenCommandPalette={() => {}}
            onRefresh={() => {}}
            onSwitchNode={() => {}}
            onSwitchToHarnessChat={() => {}}
            onToast={() => {}}
          />
        </TooltipProvider>
      </I18nextProvider>,
    )

    expect(embeddedHtml).not.toContain('data-testid="harness-back-to-chat"')
    expect(embeddedHtml).not.toContain(">Ctrl K<")
    expect(embeddedHtml).toContain("h-11")
    expect(embeddedHtml).toContain('data-testid="harness-top-nav"')
    expect(embeddedHtml).toContain("overflow-x-auto")
    for (const id of ["overview", "work", "live", "approvals", "system"]) {
      expect(embeddedHtml).toContain(`data-testid="harness-nav-${id}"`)
    }

    const kvHtml = renderToStaticMarkup(
      <KvGrid
        items={[
          { key: "a", label: "Pending", value: 3 },
          { key: "b", label: "Active", value: 2 },
          { key: "c", label: "Total", value: "2/4" },
          { key: "d", label: "Runtimes", value: 2 },
        ]}
      />,
    )
    expect(kvHtml).toContain("grid-cols-[repeat(auto-fit,minmax(150px,1fr))]")
    expect(kvHtml).not.toContain("sm:grid-cols-4")
  })

  test("SettingsSectionHeader prevents title wrapping and omits subtitles, SettingsView wraps lazy panels in inner Suspense, and Appearance panel trims filler copy", () => {
    const hdrHtml = renderToStaticMarkup(
      <SettingsSectionHeader title="系统与诊断" subtitle="不应该出现的二级说明" actions={<button type="button">Tabs</button>} />,
    )
    expect(hdrHtml).toContain("whitespace-nowrap")
    expect(hdrHtml).toContain("shrink-0")
    expect(hdrHtml).not.toContain("不应该出现的二级说明")
    expect(hdrHtml).not.toContain("<p")

    const settingsSrc = readFileSync(join(SRC_ROOT, "components/SettingsView.tsx"), "utf8")
    expect(settingsSrc).toMatch(/<Suspense[\s\S]*?\{modelsPanel\}[\s\S]*?<\/Suspense>/)
    expect(settingsSrc).toMatch(/<Suspense[\s\S]*?\{usagePanel\}[\s\S]*?<\/Suspense>/)
    expect(settingsSrc).not.toContain("generalSub")
    expect(settingsSrc).not.toContain("systemSub")

    const settingsGeneralHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SettingsView
          client={{} as DesktopDaemonClient}
          connected
          settings={{
            revision: 1,
            values: {},
            sections: [
              {
                id: "general",
                namespace: "general",
                title: "通用与界面",
                description: "外观、过程折叠密度与工作区布局",
                icon: "sliders",
                order: 10,
                source: "builtin",
                fields: [{ key: "chatProcessMode", label: "过程折叠模式", description: "", type: "select", options: ["concise", "standard"] }],
              },
              {
                id: "agent",
                namespace: "agent",
                title: "Agent 与上下文",
                description: "大输出自动截断、上下文压缩与自动重试重连",
                icon: "bot",
                order: 20,
                source: "builtin",
                fields: [{ key: "autoRetry", label: "自动重试", description: "", type: "boolean" }],
              },
            ],
          } as never}
          initialSection={SETTINGS_GENERAL_ID}
          onUpdateSection={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(settingsGeneralHtml).toContain("语言与通知")
    expect(settingsGeneralHtml).toContain("对话与布局")
    expect(settingsGeneralHtml).not.toContain("通用与界面")
    expect(settingsGeneralHtml).not.toContain("Agent 与上下文")
    expect(settingsGeneralHtml).not.toContain("外观、过程折叠密度与工作区布局")
    expect(settingsGeneralHtml).not.toContain("大输出自动截断、上下文压缩与自动重试重连")

    const settingsModelsHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SettingsView
          client={{} as DesktopDaemonClient}
          connected
          settings={{ revision: 1, values: {}, sections: [] } as never}
          initialSection={SETTINGS_MODELS_ID}
          modelsPanel={<div data-testid="mock-models-panel">Models Ready</div>}
          onUpdateSection={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(settingsModelsHtml).toContain('data-testid="settings-stage-sidebar"')
    expect(settingsModelsHtml).toContain('data-testid="mock-models-panel"')

    const settingsUsageHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SettingsView
          client={{} as DesktopDaemonClient}
          connected
          settings={{ revision: 1, values: {}, sections: [] } as never}
          initialSection={SETTINGS_USAGE_ID}
          usagePanel={<div data-testid="mock-usage-panel">Usage Ready</div>}
          onUpdateSection={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(settingsUsageHtml).toContain('data-testid="settings-stage-sidebar"')
    expect(settingsUsageHtml).toContain('data-testid="mock-usage-panel"')

    const appearanceHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <AppearanceSettingsPanel
          settings={{ revision: 1, values: {}, sections: [] }}
          activeLocale="zh-CN"
          onUpdateSection={async () => {}}
        />
      </I18nextProvider>,
    )
    expect(appearanceHtml).not.toContain("共享参数化皮肤库")
    expect(appearanceHtml).not.toContain("桌面端与终端默认独立切换皮肤")
    expect(appearanceHtml).not.toContain("支持浅色、深色与跟随操作系统偏好")
    expect(appearanceHtml).not.toContain("微调基底色、文字色、强调色与独立 Skill 紫色")
  })

  test("Settings flattens System entries into the 1-level grouped left rail without second-level sub-tabs or duplicated docsync/duty", async () => {
    const settingsSrc = readFileSync(join(SRC_ROOT, "components/SettingsView.tsx"), "utf8")
    expect(settingsSrc).not.toContain("DocSyncConflictPane")
    expect(settingsSrc).not.toContain("DutyGovernancePane")
    expect(settingsSrc).not.toContain("archiveDocSyncBtn")
    expect(settingsSrc).not.toContain("archiveDutyBtn")
    expect(settingsSrc).not.toContain("generalSub")
    expect(settingsSrc).not.toContain("systemSub")

    const prevLang = i18n.language
    try {
      await i18n.changeLanguage("zh-CN")
      const zhSystemHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsView
            client={{} as DesktopDaemonClient}
            connected
            settings={{ revision: 1, values: {}, sections: [] } as never}
            initialSection={SETTINGS_SYSTEM_ID}
            usagePanel={<div data-testid="mock-usage-panel">Usage</div>}
            onUpdateSection={async () => {}}
            onOpenControlPlane={() => {}}
            onClose={() => {}}
          />
        </I18nextProvider>,
      )
      expect(zhSystemHtml).toContain('data-testid="settings-system-panel"')
      expect(zhSystemHtml).toContain('data-testid="settings-back-btn"')
      for (const id of [SETTINGS_APPEARANCE_ID, SETTINGS_DOCTOR_ID, SETTINGS_HOST_ID, SETTINGS_NETWORK_ID, SETTINGS_USAGE_ID, SETTINGS_ABOUT_ID]) {
        expect(zhSystemHtml).toContain(`data-testid="settings-nav-${id}"`)
      }
      expect(zhSystemHtml).toContain("应用")
      expect(zhSystemHtml).toContain("数据与协作")
      expect(zhSystemHtml).toContain("系统")
      expect(zhSystemHtml).toContain("环境自检")
      expect(zhSystemHtml).toContain("后台运行")
      expect(zhSystemHtml).toContain("知识与搜索")
      expect(zhSystemHtml).toContain("网络与代理")
      expect(zhSystemHtml).toContain("更新与关于")
      expect(zhSystemHtml).toContain("用量与统计")
      expect(zhSystemHtml).not.toContain("文档同步")
      expect(zhSystemHtml).not.toContain("值守护栏")

      await i18n.changeLanguage("en")
      const enSystemHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <SettingsView
            client={{} as DesktopDaemonClient}
            connected
            settings={{ revision: 1, values: {}, sections: [] } as never}
            initialSection={SETTINGS_SYSTEM_ID}
            usagePanel={<div data-testid="mock-usage-panel">Usage</div>}
            onUpdateSection={async () => {}}
            onOpenControlPlane={() => {}}
            onClose={() => {}}
          />
        </I18nextProvider>,
      )
      expect(enSystemHtml).toContain("App")
      expect(enSystemHtml).toContain("Data &amp; Sync")
      expect(enSystemHtml).toContain("System")
      expect(enSystemHtml).toContain("Doctor")
      expect(enSystemHtml).toContain("Background Service")
      expect(enSystemHtml).toContain("Knowledge &amp; Search")
      expect(enSystemHtml).toContain("Network &amp; Proxy")
      expect(enSystemHtml).toContain("Updates &amp; About")
      expect(enSystemHtml).toContain("Usage &amp; Cost")
      expect(enSystemHtml).not.toContain("DocSync")
      expect(enSystemHtml).not.toContain("Duty Guard")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("Full-page Settings stage preserves mounted chat state and closes via Back button or Escape while respecting inner overlays and inputs", async () => {
    const { doc, container, root } = installTestDom(cleanups)
    const paneStore = createPaneStore("Chat")
    let chatMountCount = 0
    let chatUnmountCount = 0
    let setOpenFromTest: ((next: boolean) => void) | null = null

    function ChatProbe() {
      useEffect(() => {
        chatMountCount += 1
        return () => { chatUnmountCount += 1 }
      }, [])
      return <div data-testid="chat-probe-mounted">Live Chat Draft</div>
    }

    const baseProps = makeSecondaryProps(paneStore, { session: makeMockSession() as never })

    function Host() {
      const [open, setOpen] = useState(false)
      setOpenFromTest = setOpen
      return (
        <I18nextProvider i18n={i18n}>
          <AppSecondaryViews {...baseProps} settingsOpen={open} onCloseSettings={() => setOpen(false)}>
            <ChatProbe />
          </AppSecondaryViews>
        </I18nextProvider>
      )
    }

    await act(async () => { root.render(<Host />) })
    expect(chatMountCount).toBe(1)
    expect(chatUnmountCount).toBe(0)
    expect(container.querySelector('[data-testid="settings-stage"]')).toBeNull()

    // Open full-page Settings stage: covers window without unmounting chat
    await act(async () => { setOpenFromTest!(true) })
    const stage = await waitForSelector(container, '[data-testid="settings-stage"]')
    expect(stage).not.toBeNull()
    expect(stage?.getAttribute("role")).toBe("region")
    expect(container.querySelector('[data-testid="settings-modal"]')).toBeNull()
    const backBtn = await waitForSelector(container, '[data-testid="settings-back-btn"]')
    expect(backBtn).not.toBeNull()
    expect(container.querySelector('[data-testid="chat-probe-mounted"]')).not.toBeNull()
    expect(chatMountCount).toBe(1)
    expect(chatUnmountCount).toBe(0)

    // Clicking Back returns cleanly to chat with zero unmount
    await act(async () => { backBtn!.click() })
    expect(container.querySelector('[data-testid="settings-stage"]')).toBeNull()
    expect(container.querySelector('[data-testid="chat-probe-mounted"]')).not.toBeNull()
    expect(chatMountCount).toBe(1)
    expect(chatUnmountCount).toBe(0)

    // Re-open and verify Escape ignores input focus / IME composing / inner Radix dialog, then closes on plain Escape
    await act(async () => { setOpenFromTest!(true) })
    await waitForSelector(container, '[data-testid="settings-back-btn"]')

    const makeEscEvent = (extra: Record<string, unknown> = {}) => {
      const ev: Record<string, unknown> = {
        type: "keydown",
        key: "Escape",
        defaultPrevented: false,
        isComposing: false,
        preventDefault() { ev.defaultPrevented = true },
        ...extra,
      }
      return ev
    }

    const searchInput = container.querySelector("input")
    expect(searchInput).not.toBeNull()
    await act(async () => {
      doc.dispatchEvent(makeEscEvent({ target: searchInput }))
    })
    expect(container.querySelector('[data-testid="settings-stage"]')).not.toBeNull()

    await act(async () => {
      doc.dispatchEvent(makeEscEvent({ isComposing: true }))
    })
    expect(container.querySelector('[data-testid="settings-stage"]')).not.toBeNull()

    const innerDialog = doc.createElement("div")
    innerDialog.setAttribute("role", "dialog")
    innerDialog.setAttribute("data-state", "open")
    doc.body.appendChild(innerDialog)
    await act(async () => {
      doc.dispatchEvent(makeEscEvent())
    })
    expect(container.querySelector('[data-testid="settings-stage"]')).not.toBeNull()
    innerDialog.remove()

    const plainEsc = makeEscEvent()
    await act(async () => {
      doc.dispatchEvent(plainEsc)
    })
    expect(plainEsc.defaultPrevented).toBe(true)
    expect(container.querySelector('[data-testid="settings-stage"]')).toBeNull()
    expect(chatMountCount).toBe(1)
    expect(chatUnmountCount).toBe(0)
  })
})
