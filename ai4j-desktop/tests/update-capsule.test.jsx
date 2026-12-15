import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { join } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { resolveUpdateProgressPercent, UpdateChangelogBody, UpdateProgressBar } from "../src/components/modals/UpdateAvailableModal"
import { UpdateCapsule } from "../src/components/workbench/UpdateCapsule"
import {
  cancelAvailableUpdate,
  checkAppUpdateNow,
  consumeTrayUpdateCheck,
  installAvailableUpdate,
  requestTrayUpdateCheck,
  resetAppUpdateStoreForTests,
  setAppUpdateStateForTests,
} from "../src/hooks/useAppUpdate"
import { resetTauriBridgeForTests, setTauriBridgeForTests } from "../src/lib/tauriBridge"
import {
  aggregateReleaseNotes,
  extractLocalizedReleaseBody,
  formatBytes,
} from "../src/lib/updateNotes"

afterEach(() => {
  resetTauriBridgeForTests()
  resetAppUpdateStoreForTests()
})

describe("updateNotes parser and aggregator", () => {
  test("extracts Chinese section after <!-- lang:zh --> for zh locales and English otherwise", () => {
    const bilingual = [
      "### New Features",
      "- Added update capsule",
      "",
      "<!-- lang:zh -->",
      "### 新功能",
      "- 新增更新胶囊",
    ].join("\n")

    expect(extractLocalizedReleaseBody(bilingual, "zh-CN")).toContain("新增更新胶囊")
    expect(extractLocalizedReleaseBody(bilingual, "zh-CN")).not.toContain("Added update capsule")
    expect(extractLocalizedReleaseBody(bilingual, "en-US")).toContain("Added update capsule")
    expect(extractLocalizedReleaseBody(bilingual, "en-US")).not.toContain("新增更新胶囊")
  })

  test("aggregates multi-version releases newest-first with per-item version tags and dedup", () => {
    const releases = [
      {
        version: "0.2.2",
        tagName: "studio-v0.2.2",
        name: "AI4J Studio studio-v0.2.2",
        htmlUrl: "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.2.2",
        body: [
          "### New Features",
          "- **desktop**: add Magpie-style update capsule (`abc12345`)",
          "### Bug Fixes",
          "- **cli**: fix reconnect race (`def67890`)",
          "",
          "<!-- lang:zh -->",
          "### 新功能",
          "- 新增 Magpie 风格顶部更新胶囊",
          "### 错误修复",
          "- 修复 `ai4j-cli` 重连竞态问题",
        ].join("\n"),
      },
      {
        version: "0.2.1",
        tagName: "studio-v0.2.1",
        name: "AI4J Studio studio-v0.2.1",
        htmlUrl: "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.2.1",
        body: [
          "## What's Changed",
          "- feat(studio): add keyboard shortcut badge by @LnYo-Cly in https://github.com/LnYo-Cly/ai4j/pull/399",
          "- fix(desktop): resolve dark mode header contrast by @LnYo-Cly in https://github.com/LnYo-Cly/ai4j/pull/400",
          "- refactor(desktop): simplify sidebar spacing by @LnYo-Cly in https://github.com/LnYo-Cly/ai4j/pull/401",
          "**Full Changelog**: https://github.com/LnYo-Cly/ai4j/compare/studio-v0.2.0...studio-v0.2.1",
        ].join("\n"),
      },
      {
        version: "0.2.0",
        tagName: "studio-v0.2.0",
        name: "AI4J Studio studio-v0.2.0",
        htmlUrl: "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.2.0",
        body: [
          "### New Features",
          "- **desktop**: add Magpie-style update capsule (`11111111`)",
          "### Improvements",
          "- **studio**: speed up cold start (`22222222`)",
        ].join("\n"),
      },
    ]

    const zhAgg = aggregateReleaseNotes(releases, { locale: "zh-CN" })
    expect(zhAgg.versionCount).toBe(3)
    expect(zhAgg.newestVersion).toBe("0.2.2")
    expect(zhAgg.oldestVersion).toBe("0.2.0")
    expect(zhAgg.features.map((i) => i.version)).toEqual(["0.2.2", "0.2.1", "0.2.0"])
    expect(zhAgg.features[0].text).toBe("新增 Magpie 风格顶部更新胶囊")
    expect(zhAgg.features[1].text).toBe("studio: add keyboard shortcut badge (#399)")
    expect(zhAgg.improvements.map((i) => i.version)).toEqual(["0.2.1", "0.2.0"])
    expect(zhAgg.fixes.map((i) => i.version)).toEqual(["0.2.2", "0.2.1"])
    expect(zhAgg.fixes[0].text).toContain("`ai4j-cli`")

    const enAgg = aggregateReleaseNotes(releases, { locale: "en-US" })
    // Duplicate English bullet across 0.2.2 and 0.2.0 is deduplicated keeping newest (0.2.2)
    expect(enAgg.features).toEqual([
      { text: "desktop: add Magpie-style update capsule", version: "0.2.2" },
      { text: "studio: add keyboard shortcut badge (#399)", version: "0.2.1" },
    ])
  })

  test("formatBytes renders readable sizes", () => {
    expect(formatBytes(0)).toBe("0 B")
    expect(formatBytes(512)).toBe("512 B")
    expect(formatBytes(1536)).toBe("1.5 KB")
    expect(formatBytes(26 * 1024 * 1024)).toBe("26.0 MB")
  })
})

describe("UpdateCapsule and UpdateChangelogBody SSR rendering", () => {
  test("UpdateCapsule renders nothing when no update is available", () => {
    const html = renderToStaticMarkup(<UpdateCapsule />)
    expect(html).toBe("")
  })

  test("UpdateCapsule renders update pill when a newer Studio release exists", () => {
    setAppUpdateStateForTests({
      currentVersion: "0.1.1",
      update: {
        currentVersion: "0.1.1",
        latestVersion: "0.2.0",
        hasUpdate: true,
        releaseName: "AI4J Studio studio-v0.2.0",
        releaseNotes: "### New Features\n- Added capsule",
        releaseUrl: "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.2.0",
        downloadUrl: "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/AI4J.Studio_0.2.0_x64-setup.exe",
        source: "github-releases",
        canAutoInstall: true,
        releases: [],
      },
    })

    const html = renderToStaticMarkup(<UpdateCapsule />)
    expect(html).toContain('data-update-capsule="true"')
    expect(html).toContain('data-no-drag="true"')
    expect(html).toContain("v0.2.0")
  })

  test("UpdateCapsule displays download percentage while installing", () => {
    setAppUpdateStateForTests({
      installing: true,
      progress: { stage: "downloading", downloadedBytes: 4200, totalBytes: 10000, percent: 42 },
      update: {
        currentVersion: "0.1.1",
        latestVersion: "0.2.0",
        hasUpdate: true,
        releaseName: "AI4J Studio studio-v0.2.0",
        releaseNotes: "",
        releaseUrl: "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.2.0",
        downloadUrl: "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/AI4J.Studio_0.2.0_x64-setup.exe",
        source: "github-releases",
        canAutoInstall: true,
        releases: [],
      },
    })

    const html = renderToStaticMarkup(<UpdateCapsule />)
    expect(html).toContain("42%")
  })

  test("UpdateChangelogBody renders categorized counts, inline code chips, and version tags", () => {
    const agg = aggregateReleaseNotes(
      [
        {
          version: "0.2.0",
          tagName: "studio-v0.2.0",
          name: "AI4J Studio studio-v0.2.0",
          htmlUrl: "",
          body: "### 新功能\n- 新增 `ai4j-cli` 一键更新\n### 错误修复\n- 修复 `@Autowired` 转义",
        },
      ],
      { locale: "zh-CN" },
    )

    const html = renderToStaticMarkup(<UpdateChangelogBody changelog={agg} isEn={false} />)
    expect(html).toContain("新功能")
    expect(html).toContain("错误修复")
    expect(html).toContain("<code")
    expect(html).toContain("ai4j-cli")
    expect(html).toContain("@Autowired")
    expect(html).toContain("v0.2.0")
  })

  test("queued tray check-update request survives navigation until AboutUpdatesPanel consumes it (F-01)", async () => {
    // 1. User clicks tray "检查更新" while on Workbench before AboutUpdatesPanel mounts
    expect(consumeTrayUpdateCheck()).toBe(false)
    requestTrayUpdateCheck()

    // 2. SettingsView switches to About and consumes App's autoCheckUpdateToken -> 0;
    //    the shared store still preserves the pending tray request until AboutUpdatesPanel consumes it.
    expect(consumeTrayUpdateCheck()).toBe(true)
    // Subsequent consume is a no-op so it only triggers once
    expect(consumeTrayUpdateCheck()).toBe(false)

    // 3. Verify checkAppUpdateNow({ openModalIfUpdate: true }) invokes Tauri check_app_update
    //    and opens the update modal when a newer release exists.
    let invokedCmd = null
    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd) => {
        invokedCmd = cmd
        return {
          currentVersion: "0.1.1",
          latestVersion: "0.2.0",
          hasUpdate: true,
          releaseName: "AI4J Studio studio-v0.2.0",
          releaseNotes: "### New Features\n- Added update capsule",
          releaseUrl: "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.2.0",
          downloadUrl: "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.2.0/AI4J.Studio_0.2.0_x64-setup.exe",
          source: "github-releases",
          canAutoInstall: true,
          releases: [],
        }
      },
    })
    try {
      const res = await checkAppUpdateNow({ silent: false, openModalIfUpdate: true })
      expect(invokedCmd).toBe("check_app_update")
      expect(res?.hasUpdate).toBe(true)
      const capsuleHtml = renderToStaticMarkup(<UpdateCapsule />)
      expect(capsuleHtml).toContain('data-update-capsule="true"')
    } finally {
      resetTauriBridgeForTests()
    }
  })

  test("cancelAvailableUpdate aborts stuck download, ignores stale settlement, allows retry, and protects installing stage", async () => {
    const invoked = []
    let resolveFirstDownload = null
    let downloadCallCount = 0

    setTauriBridgeForTests({
      isTauri: () => true,
      invoke: async (cmd, args) => {
        invoked.push({ cmd, args })
        if (cmd === "download_and_install_update") {
          downloadCallCount += 1
          if (downloadCallCount === 1) {
            return new Promise((resolve) => {
              resolveFirstDownload = resolve
            })
          }
          return {
            action: "opened_package",
            filePath: "/tmp/AI4J.Studio_0.8.45.dmg",
            sha256: "abc",
            verified: true,
          }
        }
        if (cmd === "cancel_update_download") {
          return true
        }
        return undefined
      },
    })

    try {
      setAppUpdateStateForTests({
        currentVersion: "0.8.0",
        update: {
          currentVersion: "0.8.0",
          latestVersion: "0.8.45",
          hasUpdate: true,
          releaseName: "AI4J Studio studio-v0.8.45",
          releaseNotes: "",
          releaseUrl: "https://github.com/LnYo-Cly/ai4j/releases/tag/studio-v0.8.45",
          downloadUrl: "https://github.com/LnYo-Cly/ai4j/releases/download/studio-v0.8.45/AI4J.Studio_0.8.45_aarch64.dmg",
          source: "github-releases",
          canAutoInstall: true,
          releases: [],
        },
      })

      // 1. Start first download (simulates stalling at 0%)
      const firstPromise = installAvailableUpdate()
      expect(downloadCallCount).toBe(1)

      // Duplicate call while downloading is ignored
      const dupResult = await installAvailableUpdate()
      expect(dupResult).toBeNull()
      expect(downloadCallCount).toBe(1)

      // Capsule displays 0% while downloading
      expect(renderToStaticMarkup(<UpdateCapsule />)).toContain("0%")

      // 2. Cancel stuck download -> invokes backend cancel & immediately resets UI state
      const cancelled = await cancelAvailableUpdate()
      expect(cancelled).toBe(true)
      expect(invoked.some((entry) => entry.cmd === "cancel_update_download")).toBe(true)
      expect(renderToStaticMarkup(<UpdateCapsule />)).not.toContain("0%")

      // 3. Stale settlement from the cancelled first attempt must not resurrect installing/outcome
      resolveFirstDownload?.({
        action: "restarting",
        filePath: "tauri-updater",
        sha256: "",
        verified: true,
      })
      await firstPromise
      expect(renderToStaticMarkup(<UpdateCapsule />)).not.toContain("0%")

      // 4. Retrying update immediately works cleanly
      const retryOutcome = await installAvailableUpdate()
      expect(downloadCallCount).toBe(2)
      expect(retryOutcome?.action).toBe("opened_package")

      // 5. Negative control: cannot cancel once atomic installing handoff starts
      setAppUpdateStateForTests({
        installing: true,
        progress: { stage: "installing", downloadedBytes: 100, totalBytes: 100, percent: 100 },
      })
      const cancelDuringInstall = await cancelAvailableUpdate()
      expect(cancelDuringInstall).toBe(false)
    } finally {
      resetTauriBridgeForTests()
    }
  })

  test("UpdateAvailableModal mounts once at App shell root and exposes Cancel Download while downloading", () => {
    const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
    const modalsHostSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/AppModalsHost.tsx"), "utf8")
    const capsuleSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/UpdateCapsule.tsx"), "utf8")
    const modalSrc = readFileSync(join(import.meta.dir, "../src/components/modals/UpdateAvailableModal.tsx"), "utf8")

    expect(appSrc).toContain("<AppModalsHost")
    expect(modalsHostSrc).toContain("<UpdateAvailableModal />")
    expect(capsuleSrc).not.toContain("<UpdateAvailableModal")
    expect(modalSrc).toContain('data-testid="update-cancel-download-btn"')
    expect(modalSrc).toContain("cancelInstall")
    expect(modalSrc).toContain("updateModalWave3.connectingStatus")
  })

  test("UpdateProgressBar starts at 0% while connecting, reflects real percent, and uses indeterminate sweep only when total size is unknown", () => {
    expect(resolveUpdateProgressPercent({ stage: "downloading", downloadedBytes: 0, totalBytes: null, percent: 0 }, true)).toBe(0)
    expect(resolveUpdateProgressPercent(null, true)).toBe(0)
    expect(resolveUpdateProgressPercent({ stage: "downloading", downloadedBytes: 4200, totalBytes: 10000, percent: 42 }, false)).toBe(42)
    expect(resolveUpdateProgressPercent({ stage: "downloading", downloadedBytes: 4200, totalBytes: null, percent: null }, false)).toBeNull()
    expect(resolveUpdateProgressPercent({ stage: "verifying", downloadedBytes: 10000, totalBytes: 10000, percent: 100 }, false)).toBe(100)
    expect(resolveUpdateProgressPercent({ stage: "extracting", downloadedBytes: 5000, totalBytes: null, percent: 64 }, false)).toBe(64)
    expect(resolveUpdateProgressPercent({ stage: "installing", downloadedBytes: 0, totalBytes: null, percent: 100 }, false)).toBe(100)

    const connectingHtml = renderToStaticMarkup(
      <UpdateProgressBar progress={{ stage: "downloading", downloadedBytes: 0, totalBytes: null, percent: 0 }} isConnecting />,
    )
    expect(connectingHtml).toContain('aria-valuenow="0"')
    expect(connectingHtml).toContain("width:0%")
    expect(connectingHtml).not.toContain("w-1/3")
    expect(connectingHtml).not.toContain('data-indeterminate="true"')

    const downloadingHtml = renderToStaticMarkup(
      <UpdateProgressBar progress={{ stage: "downloading", downloadedBytes: 4200, totalBytes: 10000, percent: 42 }} isConnecting={false} />,
    )
    expect(downloadingHtml).toContain('aria-valuenow="42"')
    expect(downloadingHtml).toContain("width:42%")

    const extractingHtml = renderToStaticMarkup(
      <UpdateProgressBar progress={{ stage: "extracting", downloadedBytes: 5000, totalBytes: null, percent: 64 }} isConnecting={false} />,
    )
    expect(extractingHtml).toContain('aria-valuenow="64"')
    expect(extractingHtml).toContain("width:64%")
    expect(extractingHtml).not.toContain('data-indeterminate="true"')

    const unknownTotalHtml = renderToStaticMarkup(
      <UpdateProgressBar progress={{ stage: "downloading", downloadedBytes: 4200, totalBytes: null, percent: null }} isConnecting={false} />,
    )
    expect(unknownTotalHtml).toContain('data-indeterminate="true"')
    expect(unknownTotalHtml).toContain("ai4j-progress-indeterminate")
    expect(unknownTotalHtml).not.toContain("width:12%")
  })
})
