import { describe, expect, test } from "bun:test"
import { readdirSync, readFileSync } from "node:fs"
import { join } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { DesktopDaemonClient } from "../src/api/client"
import { HarnessView } from "../src/components/HarnessView"
import { SettingsView } from "../src/components/SettingsView"
import { KvGrid } from "../src/components/control-plane/controlPlanePrimitives"
import { KnowledgeHeaderBar } from "../src/components/knowledge/KnowledgeHeaderBar"
import { KnowledgeTreeSidebar } from "../src/components/knowledge/KnowledgeTreeSidebar"
import { AppearanceSettingsPanel } from "../src/components/settings/AppearanceSettingsPanel"
import { SETTINGS_MODELS_ID, SETTINGS_USAGE_ID } from "../src/components/settings/SettingsSidebar"
import { SettingsSectionHeader } from "../src/components/settings/settingsPrimitives"
import { TooltipProvider } from "../src/components/ui/tooltip"
import i18n from "../src/i18n"
import { getPresetDefaultProfile } from "../src/lib/knowledgeUtils"
import type { DatasetView } from "../src/types/knowledge"

const SRC_ROOT = join(import.meta.dir, "../src")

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

  test("SettingsSectionHeader prevents title wrapping, SettingsView wraps lazy panels in inner Suspense, and Appearance panel trims filler copy", () => {
    const hdrHtml = renderToStaticMarkup(
      <SettingsSectionHeader title="系统与诊断" actions={<button type="button">Tabs</button>} />,
    )
    expect(hdrHtml).toContain("whitespace-nowrap")
    expect(hdrHtml).toContain("shrink-0")

    const settingsSrc = readFileSync(join(SRC_ROOT, "components/SettingsView.tsx"), "utf8")
    expect(settingsSrc).toMatch(/<Suspense[\s\S]*?\{modelsPanel\}[\s\S]*?<\/Suspense>/)
    expect(settingsSrc).toMatch(/<Suspense[\s\S]*?\{usagePanel\}[\s\S]*?<\/Suspense>/)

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
  })
})
