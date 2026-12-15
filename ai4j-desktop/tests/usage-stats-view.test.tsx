import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import i18n from "../src/i18n/index"
import { StatsView } from "../src/components/StatsView"
import { SETTINGS_CARD_CLS, SETTINGS_DIVIDE_CARD_CLS } from "../src/components/settings/settingsPrimitives"
import {
  buildUsageOverview,
  computeCacheHitPercent,
  formatHourLabel,
  formatUsd,
  resolveTopModel,
} from "../src/lib/usageStats"
import type { StatsHeatmapResponse } from "../src/types"

const DESKTOP_ROOT = resolve(import.meta.dir, "..")
const SRC_ROOT = resolve(DESKTOP_ROOT, "src")
const REF_DATE = new Date(2026, 11, 15) // 2026-12-15

const PRICED_FIXTURE: StatsHeatmapResponse = {
  streakDays: 3,
  peakDate: "2026-12-14",
  peakTokens: 2_430_000,
  totalTokens30d: 2_930_000,
  totalCost30dUsd: 1.75,
  days: [
    {
      date: "2026-10-10",
      totalTokens: 500_000,
      inputTokens: 400_000,
      outputTokens: 100_000,
      cacheReadTokens: 200_000,
      turns: 10,
      estimatedCostUsd: 0.4,
      byModel: {
        "gpt-4.1": {
          totalTokens: 500_000,
          inputTokens: 400_000,
          outputTokens: 100_000,
          cacheReadTokens: 200_000,
          turns: 10,
          estimatedCostUsd: 0.4,
        },
      },
    },
    {
      date: "2026-12-01",
      totalTokens: 200_000,
      inputTokens: 150_000,
      outputTokens: 50_000,
      cacheReadTokens: 60_000,
      turns: 4,
      estimatedCostUsd: 0.35,
      byModel: {
        "claude-sonnet-4": {
          totalTokens: 200_000,
          inputTokens: 150_000,
          outputTokens: 50_000,
          cacheReadTokens: 60_000,
          turns: 4,
          estimatedCostUsd: 0.35,
        },
      },
    },
    {
      date: "2026-12-14",
      totalTokens: 2_430_000,
      inputTokens: 2_100_000,
      outputTokens: 330_000,
      cacheReadTokens: 1_680_000,
      turns: 42,
      estimatedCostUsd: 1.2,
      byModel: {
        "sub2api-61/deepseek-v4.1-flash": {
          totalTokens: 2_000_000,
          inputTokens: 1_750_000,
          outputTokens: 250_000,
          cacheReadTokens: 1_400_000,
          turns: 34,
          estimatedCostUsd: 0.2,
        },
        "claude-sonnet-4": {
          totalTokens: 430_000,
          inputTokens: 350_000,
          outputTokens: 80_000,
          cacheReadTokens: 280_000,
          turns: 8,
          estimatedCostUsd: 1.0,
        },
      },
    },
    {
      date: "2026-12-15",
      totalTokens: 300_000,
      inputTokens: 250_000,
      outputTokens: 50_000,
      cacheReadTokens: 150_000,
      turns: 5,
      estimatedCostUsd: 0.2,
      byModel: {
        "sub2api-61/deepseek-v4.1-flash": {
          totalTokens: 300_000,
          inputTokens: 250_000,
          outputTokens: 50_000,
          cacheReadTokens: 150_000,
          turns: 5,
          estimatedCostUsd: 0.2,
        },
      },
    },
  ],
  allDays: [
    {
      date: "2025-02-01",
      totalTokens: 1_000_000,
      inputTokens: 800_000,
      outputTokens: 200_000,
      cacheReadTokens: 400_000,
      turns: 20,
      estimatedCostUsd: 0.9,
      byModel: {
        "gpt-4o": {
          totalTokens: 1_000_000,
          inputTokens: 800_000,
          outputTokens: 200_000,
          cacheReadTokens: 400_000,
          turns: 20,
          estimatedCostUsd: 0.9,
        },
      },
    },
  ],
  rolling24h: {
    totalTokens: 730_000,
    inputTokens: 600_000,
    outputTokens: 130_000,
    cacheReadTokens: 430_000,
    turns: 13,
    estimatedCostUsd: 1.2,
    hasHourlyData: true,
    byModel: {
      "claude-sonnet-4": {
        totalTokens: 430_000,
        inputTokens: 350_000,
        outputTokens: 80_000,
        cacheReadTokens: 280_000,
        turns: 8,
        estimatedCostUsd: 1.0,
      },
      "sub2api-61/deepseek-v4.1-flash": {
        totalTokens: 300_000,
        inputTokens: 250_000,
        outputTokens: 50_000,
        cacheReadTokens: 150_000,
        turns: 5,
        estimatedCostUsd: 0.2,
      },
    },
    hours: [
      {
        hour: "2026-12-14T20",
        totalTokens: 430_000,
        inputTokens: 350_000,
        outputTokens: 80_000,
        cacheReadTokens: 280_000,
        turns: 8,
        estimatedCostUsd: 1.0,
        byModel: {
          "claude-sonnet-4": {
            totalTokens: 430_000,
            inputTokens: 350_000,
            outputTokens: 80_000,
            cacheReadTokens: 280_000,
            turns: 8,
            estimatedCostUsd: 1.0,
          },
        },
      },
      {
        hour: "2026-12-15T12",
        totalTokens: 300_000,
        inputTokens: 250_000,
        outputTokens: 50_000,
        cacheReadTokens: 150_000,
        turns: 5,
        estimatedCostUsd: 0.2,
        byModel: {
          "sub2api-61/deepseek-v4.1-flash": {
            totalTokens: 300_000,
            inputTokens: 250_000,
            outputTokens: 50_000,
            cacheReadTokens: 150_000,
            turns: 5,
            estimatedCostUsd: 0.2,
          },
        },
      },
    ],
  },
}

const UNPRICED_FIXTURE: StatsHeatmapResponse = {
  streakDays: 0,
  peakDate: "2026-12-15",
  peakTokens: 2_430_000,
  totalTokens30d: 2_520_000,
  totalCost30dUsd: 0,
  days: [
    {
      date: "2026-12-15",
      totalTokens: 2_430_000,
      inputTokens: 2_000_000,
      outputTokens: 430_000,
      cacheReadTokens: 1_500_000,
      turns: 28,
      estimatedCostUsd: 0,
      byModel: {
        "sub2api-61/deepseek-v4.1-flash": {
          totalTokens: 2_430_000,
          inputTokens: 2_000_000,
          outputTokens: 430_000,
          cacheReadTokens: 1_500_000,
          turns: 28,
          estimatedCostUsd: 0,
        },
      },
    },
  ],
}

describe("Global Usage Stats aggregation & StatsView (53w + ranges)", () => {
  test("aggregates today, 24h, 7d, 30d, all, and custom windows accurately", () => {
    expect(computeCacheHitPercent(1000, 800)).toBe(80)
    expect(formatUsd(0.0042)).toBe("$0.0042")
    expect(formatHourLabel("2026-12-15T12")).toBe("12-15 12:00")
    expect(resolveTopModel(PRICED_FIXTURE.days[2])).toBe("sub2api-61/deepseek-v4.1-flash")

    const wToday = buildUsageOverview(PRICED_FIXTURE, "today", { referenceDate: REF_DATE })
    expect(wToday.summary.totalTokens).toBe(300_000)
    expect(wToday.summary.turns).toBe(5)
    expect(wToday.breakdownKind).toBe("daily")
    expect(wToday.breakdownRows.map((r) => r.key)).toEqual(["2026-12-15"])

    const w24h = buildUsageOverview(PRICED_FIXTURE, "24h", { referenceDate: REF_DATE })
    expect(w24h.summary.totalTokens).toBe(730_000)
    expect(w24h.summary.turns).toBe(13)
    expect(w24h.summary.activeHours).toBe(2)
    expect(w24h.breakdownKind).toBe("hourly")
    expect(w24h.breakdownRows.map((r) => r.label)).toEqual(["12-15 12:00", "12-14 20:00"])

    const w7 = buildUsageOverview(PRICED_FIXTURE, "7d", { referenceDate: REF_DATE })
    expect(w7.summary.totalTokens).toBe(2_730_000)
    expect(w7.summary.activeDays).toBe(2)

    const w30 = buildUsageOverview(PRICED_FIXTURE, "30d", { referenceDate: REF_DATE })
    expect(w30.summary.totalTokens).toBe(2_930_000)
    expect(w30.summary.activeDays).toBe(3)

    const wAll = buildUsageOverview(PRICED_FIXTURE, "all", { referenceDate: REF_DATE })
    expect(wAll.summary.totalTokens).toBe(4_430_000)
    expect(wAll.models.map((m) => m.model)).toContain("gpt-4o")

    const wCustom = buildUsageOverview(PRICED_FIXTURE, "custom", {
      referenceDate: REF_DATE,
      customRange: { start: "2026-10-01", end: "2026-12-05" },
    })
    expect(wCustom.summary.totalTokens).toBe(700_000)
    expect(wCustom.breakdownRows.map((r) => r.key)).toEqual(["2026-12-01", "2026-10-10"])
  })

  test("defaults to today, exposes today/24h/7d/30d/all/custom without 26w, and renders 53-week heatmap with zero subtitles", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <StatsView initialData={PRICED_FIXTURE} referenceDate={REF_DATE} />
        </I18nextProvider>,
      )

      expect(html).toContain('data-testid="usage-range-today"')
      expect(html).toContain('data-testid="usage-range-24h"')
      expect(html).toContain('data-testid="usage-range-7d"')
      expect(html).toContain('data-testid="usage-range-30d"')
      expect(html).toContain('data-testid="usage-range-all"')
      expect(html).toContain('data-testid="usage-range-custom"')
      expect(html).not.toContain('data-testid="usage-range-182d"')
      expect(html).not.toContain("26 周")

      // Default range is today (300.0K tokens)
      expect(html).toContain("300.0K")
      expect(html).toContain('data-testid="usage-heatmap-grid" data-weeks="53"')
      expect(html).toContain("活跃热力图（近 53 周）")
      expect(html).toContain(SETTINGS_CARD_CLS)
      expect(html).toContain(SETTINGS_DIVIDE_CARD_CLS)
      expect(html).not.toMatch(/<p[\s>]/)

      const customHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <StatsView
            initialData={PRICED_FIXTURE}
            initialRange="custom"
            initialCustomRange={{ start: "2026-10-01", end: "2026-12-05" }}
            referenceDate={REF_DATE}
          />
        </I18nextProvider>,
      )
      expect(customHtml).toContain('data-testid="usage-custom-range-bar"')
      expect(customHtml).toContain('data-testid="usage-custom-start"')
      expect(customHtml).toContain('data-testid="usage-custom-end"')
      expect(customHtml).toContain("700.0K")

      const h24Html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <StatsView initialData={PRICED_FIXTURE} initialRange="24h" referenceDate={REF_DATE} />
        </I18nextProvider>,
      )
      expect(h24Html).toContain("按小时明细")
      expect(h24Html).toContain("12-15 12:00")
      expect(h24Html).toContain("730.0K")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("replaces $0.00 cost slot with Peak Day and hides empty cost controls when custom models have no pricing", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <StatsView initialData={UNPRICED_FIXTURE} referenceDate={REF_DATE} />
        </I18nextProvider>,
      )
      expect(html).toContain("Peak Day")
      expect(html).toContain("2.43M")
      expect(html).toContain("Activity Heatmap (53 Weeks)")
      expect(html).not.toContain("$0.00")
      expect(html).not.toContain('data-testid="usage-heatmap-metric-cost"')
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("StatsView source satisfies flat Settings hygiene and single-session decoupling", () => {
    const src = readFileSync(resolve(SRC_ROOT, "components/StatsView.tsx"), "utf8")
    expect(src.split(/\r?\n/).length).toBeLessThanOrEqual(600)
    expect(src).not.toContain("SessionStats")
    expect(src).not.toContain("SectionCard")
    expect(src).not.toContain("PageShell")
    expect(src).not.toContain("Sparkles")
    expect(src).not.toContain("transition-all")
    expect(src).not.toContain("text-[12px]")
  })
})
