import { a2aZh } from "./a2aLocales"
import { artifactReviewZh } from "./artifactReviewLocales"
import { centerM2Zh } from "./centerDispatchLocales"
import { localHubZh } from "./localHubLocales"
import { centerW08Zh } from "./locales/centerMembers"
import { wave3UiZh } from "./locales/viewsAdeUi"
import { appearanceZh } from "./locales/viewsAppearance"
import { chatAiZh } from "./locales/viewsChatAi"
import { wave2UiZh } from "./locales/viewsCollaborationUi"
import { viewsKnowledgeZh } from "./locales/viewsKnowledge"
import { viewsKnowledgeV2Zh } from "./locales/viewsKnowledgeV2"
import { viewsKnowledgeV3Zh } from "./locales/viewsKnowledgeV3"
import { m105Zh } from "./locales/viewsM105"
import { modernUiZh } from "./locales/viewsModernUi"
import { overviewPanelZh } from "./locales/viewsOverviewPanel"
import { zhCN } from "./locales/zh-CN"
import { meshZh } from "./meshLocales"
import { collabJoinZh } from "./collabJoinLocales"
import { residentCeoZh } from "./residentCeoLocales"
import { transparentHubZh } from "./transparentHubLocales"

export const zhLocaleBundle: Record<string, unknown> = Object.assign(
  {},
  artifactReviewZh,
  zhCN,
  chatAiZh,
  appearanceZh,
  modernUiZh,
  m105Zh,
  overviewPanelZh,
  wave2UiZh,
  wave3UiZh,
  { palette: { ...zhCN.palette, ...modernUiZh.palette } },
  viewsKnowledgeZh,
  viewsKnowledgeV2Zh,
  viewsKnowledgeV3Zh,
  meshZh,
  localHubZh,
  a2aZh,
  centerM2Zh,
  centerW08Zh,
  residentCeoZh,
  transparentHubZh,
  collabJoinZh,
)


