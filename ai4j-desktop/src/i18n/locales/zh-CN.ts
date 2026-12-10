import { coreCommonZh } from "./coreCommon"
import { coreHarnessZh } from "./coreHarness"
import { centerZh } from "./viewsCenter"
import { decisionsZh } from "./viewsDecisions"
import { dockTrajectoryZh } from "./viewsDockTrajectory"
import { icebergZh } from "./viewsIceberg"
import { pluginsStatsZh } from "./viewsPluginsStats"
import { settingsModelsZh } from "./viewsSettingsModels"
import { workspaceFoldersZh } from "./viewsWorkspace"

export const zhCN = {
  ...coreCommonZh, ...coreHarnessZh, ...centerZh, ...settingsModelsZh,
  ...pluginsStatsZh, ...dockTrajectoryZh, ...workspaceFoldersZh, ...decisionsZh, ...icebergZh,
} as const

export type TranslationSchema = typeof zhCN
