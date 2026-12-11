export const SETTINGS_GENERAL_ID = "general"
export const SETTINGS_APPEARANCE_ID = "appearance"
export const SETTINGS_MODELS_ID = "__models__"
export const SETTINGS_COMPUTE_POOL_ID = "__compute_pool__"
export const SETTINGS_MEMORY_ID = "__memory__"
export const SETTINGS_CENTER_ID = "__center__"
export const SETTINGS_REMOTE_ID = "__remote_access__"
export const SETTINGS_SYSTEM_ID = "__system__"
export const SETTINGS_DOCTOR_ID = "__doctor__"
export const SETTINGS_ABOUT_ID = "__about__"
export const SETTINGS_USAGE_ID = "__usage__"

export type SettingsGroupId =
  | typeof SETTINGS_GENERAL_ID
  | typeof SETTINGS_MODELS_ID
  | typeof SETTINGS_MEMORY_ID
  | typeof SETTINGS_CENTER_ID
  | typeof SETTINGS_REMOTE_ID
  | typeof SETTINGS_SYSTEM_ID
