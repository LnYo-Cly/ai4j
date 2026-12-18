import { a2aEn } from "./a2aLocales"
import { artifactReviewEn } from "./artifactReviewLocales"
import { centerM2En } from "./centerDispatchLocales"
import { localHubEn } from "./localHubLocales"
import { centerW08En } from "./locales/centerMembers"
import { en } from "./locales/en"
import { wave3UiEn } from "./locales/viewsAdeUi"
import { appearanceEn } from "./locales/viewsAppearance"
import { chatAiEn } from "./locales/viewsChatAi"
import { wave2UiEn } from "./locales/viewsCollaborationUi"
import { viewsKnowledgeEn } from "./locales/viewsKnowledge"
import { viewsKnowledgeV2En } from "./locales/viewsKnowledgeV2"
import { viewsKnowledgeV3En } from "./locales/viewsKnowledgeV3"
import { m105En } from "./locales/viewsM105"
import { modernUiEn } from "./locales/viewsModernUi"
import { overviewPanelEn } from "./locales/viewsOverviewPanel"
import { meshEn } from "./meshLocales"
import { collabJoinEn } from "./collabJoinLocales"
import { residentCeoEn } from "./residentCeoLocales"
import { transparentHubEn } from "./transparentHubLocales"

export const enLocaleBundle: Record<string, unknown> = Object.assign(
  {},
  artifactReviewEn,
  en,
  chatAiEn,
  appearanceEn,
  modernUiEn,
  m105En,
  overviewPanelEn,
  wave2UiEn,
  wave3UiEn,
  { palette: { ...en.palette, ...modernUiEn.palette } },
  viewsKnowledgeEn,
  viewsKnowledgeV2En,
  viewsKnowledgeV3En,
  meshEn,
  localHubEn,
  a2aEn,
  centerM2En,
  centerW08En,
  residentCeoEn,
  transparentHubEn,
  collabJoinEn,
)


