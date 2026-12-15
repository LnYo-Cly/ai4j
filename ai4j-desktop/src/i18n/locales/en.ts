import { coreCommonEn } from "./coreCommon"
import { coreHarnessEn } from "./coreHarness"
import { centerEn } from "./viewsCenter"
import { decisionsEn } from "./viewsDecisions"
import { dockTrajectoryEn } from "./viewsDockTrajectory"
import { icebergEn } from "./viewsIceberg"
import { pluginsStatsEn } from "./viewsPluginsStats"
import { settingsModelsEn } from "./viewsSettingsModels"
import { adeFinalEn } from "./viewsAdeFinal"
import { workspaceFoldersEn } from "./viewsWorkspace"
import { agentsViewEn } from "./viewsAgents"

export const en = {
  ...coreCommonEn, ...coreHarnessEn, ...centerEn, ...settingsModelsEn,
  ...pluginsStatsEn, ...dockTrajectoryEn, ...workspaceFoldersEn, ...decisionsEn, ...icebergEn, ...adeFinalEn, ...agentsViewEn,
} as const
