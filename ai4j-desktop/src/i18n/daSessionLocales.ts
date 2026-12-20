export type DaSessionLocale = "zh-CN" | "en"

export interface DaSessionCopy {
  tabTitle: string
  sessionsLabel: string
  refresh: string
  loading: string
  emptySessions: string
  noSelection: string
  statusAttached: string
  statusDetached: string
  statusPaused: string
  statusAgentDriving: string
  startBridge: string
  bridgeStarted: string
  takeover: string
  handBack: string
  takeoverBanner: string
  takeoverNotice: string
  handBackNotice: string
  takeoverConfirmTitle: string
  takeoverConfirmDesc: string
  takeoverConfirm: string
  cancel: string
  exportBtn: string
  exportPathLabel: string
  exportPathPlaceholder: string
  exportDone: (path: string) => string
  exportOverwriteTitle: string
  exportOverwriteDesc: string
  exportOverwriteConfirm: string
  frameFallback: string
  frameHintPaused: string
  inputLockedHint: string
  keyLabel: string
  keyPlaceholder: string
  keySend: string
  stepsTitle: string
  stepsEmpty: string
  stepsShow: string
  stepsHide: string
  urlLabel: string
  unknownSession: string
}

export const DA_SESSION_ZH: DaSessionCopy = {
  tabTitle: "DA 实时会话",
  sessionsLabel: "活跃会话",
  refresh: "刷新",
  loading: "加载中…",
  emptySessions: "当前工作区没有活跃的 da session。",
  noSelection: "选择一个会话以查看实时画面。",
  statusAttached: "已挂接预览桥",
  statusDetached: "未挂接预览桥",
  statusPaused: "人工接管中",
  statusAgentDriving: "Agent 驱动中",
  startBridge: "挂接预览桥",
  bridgeStarted: "已挂接 preview-bridge。",
  takeover: "接管",
  handBack: "交还 Agent",
  takeoverBanner: "人工接管中，Agent 步骤已冻结；键入凭据不会被 Secrets 回溯脱敏。",
  takeoverNotice: "已接管，Agent 步骤已冻结。",
  handBackNotice: "已交还 Agent，步骤继续执行。",
  takeoverConfirmTitle: "接管该 da session？",
  takeoverConfirmDesc: "接管会冻结 Agent 的后续步骤，直到你交还。键入的凭据不会被 Secrets 回溯脱敏。",
  takeoverConfirm: "确认接管",
  cancel: "取消",
  exportBtn: "导出 0-Token YAML",
  exportPathLabel: "导出路径",
  exportPathPlaceholder: ".da/exports/<session>.yaml",
  exportDone: (path: string) => `已导出 0-token 用例：${path}`,
  exportOverwriteTitle: "覆盖已有导出文件？",
  exportOverwriteDesc: "目标文件已存在。继续导出会覆盖它。",
  exportOverwriteConfirm: "覆盖导出",
  frameFallback: "暂无脱敏画面帧，仅显示步骤元数据。",
  frameHintPaused: "点击画面可向浏览器转发鼠标事件。",
  inputLockedHint: "接管后才能向浏览器转发鼠标/键盘事件。",
  keyLabel: "按键",
  keyPlaceholder: "Enter / Tab / 单个字符",
  keySend: "发送按键",
  stepsTitle: "步骤流",
  stepsEmpty: "暂无步骤元数据。",
  stepsShow: "展开",
  stepsHide: "收起",
  urlLabel: "当前页面",
  unknownSession: "守护进程未找到该会话。",
}

export const DA_SESSION_EN: DaSessionCopy = {
  tabTitle: "DA Live Session",
  sessionsLabel: "Active sessions",
  refresh: "Refresh",
  loading: "Loading…",
  emptySessions: "No active da session in this workspace.",
  noSelection: "Pick a session to watch it live.",
  statusAttached: "Bridge attached",
  statusDetached: "Bridge detached",
  statusPaused: "Human takeover",
  statusAgentDriving: "Agent driving",
  startBridge: "Attach bridge",
  bridgeStarted: "preview-bridge attached.",
  takeover: "Take over",
  handBack: "Hand back to Agent",
  takeoverBanner: "Human takeover active: Agent steps are frozen; typed credentials are not retroactively redacted by Secrets.",
  takeoverNotice: "Taken over; Agent steps are frozen.",
  handBackNotice: "Handed back to the Agent; steps resumed.",
  takeoverConfirmTitle: "Take over this da session?",
  takeoverConfirmDesc: "Taking over freezes the Agent's remaining steps until you hand back. Typed credentials are not retroactively redacted by Secrets.",
  takeoverConfirm: "Take over",
  cancel: "Cancel",
  exportBtn: "Export 0-Token YAML",
  exportPathLabel: "Export path",
  exportPathPlaceholder: ".da/exports/<session>.yaml",
  exportDone: (path: string) => `Exported 0-token case: ${path}`,
  exportOverwriteTitle: "Overwrite the existing export?",
  exportOverwriteDesc: "The target file already exists. Continuing replaces it.",
  exportOverwriteConfirm: "Overwrite",
  frameFallback: "No sanitized frame yet; showing step metadata only.",
  frameHintPaused: "Click the frame to forward mouse events to the browser.",
  inputLockedHint: "Mouse/keyboard forwarding requires an active takeover.",
  keyLabel: "Key",
  keyPlaceholder: "Enter / Tab / single character",
  keySend: "Send key",
  stepsTitle: "Steps",
  stepsEmpty: "No step metadata yet.",
  stepsShow: "Show",
  stepsHide: "Hide",
  urlLabel: "Current page",
  unknownSession: "The daemon does not know this session.",
}

export function getDaSessionCopy(locale: DaSessionLocale): DaSessionCopy {
  return locale === "en" ? DA_SESSION_EN : DA_SESSION_ZH
}
