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
  totalTokens30d: 2_630_000,
  totalCost30dUsd: 1.55,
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
  ],
}

const UNPRICED_FIXTURE: StatsHeatmapResponse = {
  streakDays: 0,
  peakDate: "2026-12-14",
  peakTokens: 2_430_000,
  totalTokens30d: 2_520_000,
  totalCost30dUsd: 0,
  days: [
    {
      date: "2026-12-10",
      totalTokens: 90_000,
      inputTokens: 70_000,
      outputTokens: 20_000,
      cacheReadTokens: 35_000,
      turns: 3,
      estimatedCostUsd: 0,
      byModel: {
        "sub2api-61/deepseek-v4.1-flash": {
          totalTokens: 90_000,
          inputTokens: 70_000,
          outputTokens: 20_000,
          cacheReadTokens: 35_000,
          turns: 3,
          estimatedCostUsd: 0,
        },
      },
    },
    {
      date: "2026-12-14",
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

describe("Global Usage Stats aggregation & StatsView", () => {
  test("aggregates 7d, 30d, and 182d windows accurately and derives topModel from byModel", () => {
    expect(computeCacheHitPercent(1000, 800)).toBe(80)
    expect(computeCacheHitPercent(0, 0)).toBe(0)
    expect(formatUsd(0)).toBe("$0.00")
    expect(formatUsd(0.0042)).toBe("$0.0042")
    expect(formatUsd(1.55)).toBe("$1.55")
    expect(resolveTopModel(PRICED_FIXTURE.days[2])).toBe("sub2api-61/deepseek-v4.1-flash")

    const w7 = buildUsageOverview(PRICED_FIXTURE, "7d", REF_DATE)
    expect(w7.summary.totalTokens).toBe(2_430_000)
    expect(w7.summary.turns).toBe(42)
    expect(w7.summary.activeDays).toBe(1)
    expect(w7.summary.cacheHitPercent).toBe(80)
    expect(w7.models.map((m) => m.model)).toEqual([
      "sub2api-61/deepseek-v4.1-flash",
      "claude-sonnet-4",
    ])
    expect(w7.activeDays[0]?.topModel).toBe("sub2api-61/deepseek-v4.1-flash")

    const w30 = buildUsageOverview(PRICED_FIXTURE, "30d", REF_DATE)
    expect(w30.summary.totalTokens).toBe(2_630_000)
    expect(w30.summary.activeDays).toBe(2)
    expect(w30.activeDays.map((d) => d.date)).toEqual(["2026-12-14", "2026-12-01"])
    const claude30 = w30.models.find((m) => m.model === "claude-sonnet-4")
    expect(claude30?.totalTokens).toBe(630_000)
    expect(claude30?.turns).toBe(12)

    const w182 = buildUsageOverview(PRICED_FIXTURE, "182d", REF_DATE)
    expect(w182.summary.totalTokens).toBe(3_130_000)
    expect(w182.models).toHaveLength(3)
  })

  test("renders pure global hairline view with priced models and zero single-session or subtitle leakage", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <StatsView initialData={PRICED_FIXTURE} referenceDate={REF_DATE} />
        </I18nextProvider>,
      )

      expect(html).toContain('data-testid="global-usage-view"')
      expect(html).toContain('data-testid="usage-summary-strip"')
      expect(html).toContain('data-testid="usage-heatmap-section"')
      expect(html).toContain('data-testid="usage-model-breakdown"')
      expect(html).toContain('data-testid="usage-daily-breakdown"')
      expect(html).toContain('data-testid="usage-range-7d"')
      expect(html).toContain('data-testid="usage-range-30d"')
      expect(html).toContain('data-testid="usage-range-182d"')
      expect(html).toContain('data-testid="usage-heatmap-metric-cost"')
      expect(html).toContain('data-testid="usage-model-sort-cost"')
      expect(html).toContain("$1.55")
      expect(html).toContain("sub2api-61/deepseek-v4.1-flash")
      expect(html).toContain("claude-sonnet-4")
      expect(html).toContain("2026-12-14")
      expect(html).toContain(SETTINGS_CARD_CLS)
      expect(html).toContain(SETTINGS_DIVIDE_CARD_CLS)

      // Zero subtitles (<p>) and zero single-session leakage
      expect(html).not.toMatch(/<p[\s>]/)
      expect(html).not.toContain("当前激活模型")
      expect(html).not.toContain("同步元数据")
      expect(html).not.toContain("近期会话上下文水位")
      expect(html).not.toContain("轨迹实体分布")
      expect(html).not.toContain("工具调用频次")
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
      expect(html).toContain("2026-12-14")
      expect(html).not.toContain("$0.00")
      expect(html).not.toContain('data-testid="usage-heatmap-metric-cost"')
      expect(html).not.toContain('data-testid="usage-model-sort-cost"')
      expect(html).not.toContain("Recent Session Context Watermarks")
      expect(html).not.toContain("Trajectory Entity Distribution")
      expect(html).not.toContain("Tool Call Frequency")
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("StatsView source satisfies flat Settings hygiene and single-session decoupling", () => {
    const src = readFileSync(resolve(SRC_ROOT, "components/StatsView.tsx"), "utf8")
    expect(src.split(/\r?\n/).length).toBeLessThanOrEqual(600)
    expect(src).not.toContain("SessionStats")
    expect(src).not.toContain("SessionListItem")
    expect(src).not.toContain("SectionCard")
    expect(src).not.toContain("PageShell")
    expect(src).not.toContain("byKind")
    expect(src).not.toContain("toolBreakdown")
    expect(src).not.toContain("Sparkles")
    expect(src).not.toContain("transition-all")
    expect(src).not.toContain("text-[12px]")
  })
})
