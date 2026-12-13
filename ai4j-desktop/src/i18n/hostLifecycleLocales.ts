export type HostLifecycleLocale = "zh-CN" | "en"

export interface HostLifecycleCopy {
  sectionTitle: string
  subTabLabel: string
  watchStateLabel: string
  watchWatching: string
  watchDegraded: string
  watchNotWatching: string
  modeLabel: string
  modeDesktopManaged: string
  modeStandaloneService: string
  tokenSecurityLabel: string
  tokenSecurityBadge: string
  authMismatchTitle: string
  authMismatchAction: string
  descriptorTitle: string
  descriptorInstallBtn: string
  descriptorInstalledToast: string
  descriptorInstallCmdLabel: string
  quitImpactBtn: string
  refreshBtn: string
  hostsTitle: string
  hostsEmpty: string
  schedulesTitle: string
  schedulesEmpty: string
  colScheduleStatus: string
  colHostHealth: string
  colLastRun: string
  heartbeatPrefix: string
  heartbeatNever: string
  leaseEpochPrefix: string
  policyPrefix: string
  writeCapableBadge: string
  readOnlyBadge: string
  actionPause: string
  actionResume: string
  actionStopRun: string
  actionMigrate: string
  actionRuns: string
  actionReconcile: string
  runsTableTitle: string
  runsEmpty: string
  runsColStatus: string
  runsColScheduled: string
  runsColHost: string
  runsColSummary: string
  humanReviewRequired: string
  migrateDialogTitle: string
  migrateDialogDesc: string
  migrateTargetLabel: string
  migrateConfirmBtn: string
  migrateCancelBtn: string
  migrateNoOnlineHost: string
  quitDialogTitle: string
  quitDialogHideTrayBtn: string
  quitDialogConfirmBtn: string
  quitDialogCancelBtn: string
  quitDialogDismissBtn: string
  quitSafeDetachedMsg: string
  quitImpactActiveRuns: string
  quitImpactSchedules: string
  quitImpactedListTitle: string
  quitActiveRunBadge: string
  colon: string
  openParen: string
  closeParen: string
  locDesktopManaged: string
  locStandaloneService: string
  locRemoteServer: string
  locNotWatching: string
  statusEnabled: string
  statusPaused: string
  healthOnline: string
  healthUnknown: string
  healthOffline: string
  healthUnassigned: string
  runNever: string
  runRunning: string
  runSucceeded: string
  runFailed: string
  runStopped: string
  runMissed: string
  runCatchUpOnce: string
  runMissedWriteSkipped: string
}

export const HOST_LIFECYCLE_ZH: HostLifecycleCopy = {
  sectionTitle: "主机托管与值守",
  subTabLabel: "主机托管",
  watchStateLabel: "值守状态",
  watchWatching: "值守中",
  watchDegraded: "部分离线",
  watchNotWatching: "未在值守",
  modeLabel: "本机守护进程模式",
  modeDesktopManaged: "桌面托盘托管",
  modeStandaloneService: "本机独立服务",
  tokenSecurityLabel: "守护进程鉴权",
  tokenSecurityBadge: "强制随机令牌",
  authMismatchTitle: "守护进程令牌不匹配（HTTP 401），请重新握手同步本机令牌。",
  authMismatchAction: "重新握手",
  descriptorTitle: "系统服务描述文件",
  descriptorInstallBtn: "生成服务描述",
  descriptorInstalledToast: "已生成系统服务描述文件。",
  descriptorInstallCmdLabel: "安装命令",
  quitImpactBtn: "检查退出影响",
  refreshBtn: "刷新",
  hostsTitle: "托管主机健康",
  hostsEmpty: "暂无已注册的托管主机。",
  schedulesTitle: "定时任务主机治理",
  schedulesEmpty: "暂无定时任务记录。",
  colScheduleStatus: "任务状态",
  colHostHealth: "主机健康",
  colLastRun: "最近执行",
  heartbeatPrefix: "最近心跳",
  heartbeatNever: "无心跳记录",
  leaseEpochPrefix: "租约代次",
  policyPrefix: "漏跑策略",
  writeCapableBadge: "含写操作",
  readOnlyBadge: "只读",
  actionPause: "暂停",
  actionResume: "恢复",
  actionStopRun: "停止当前运行",
  actionMigrate: "迁移主机",
  actionRuns: "漏跑记录",
  actionReconcile: "离线恢复核对",
  runsTableTitle: "执行与漏跑账本",
  runsEmpty: "暂无执行或漏跑记录。",
  runsColStatus: "结果",
  runsColScheduled: "计划时间",
  runsColHost: "主机与租约",
  runsColSummary: "说明",
  humanReviewRequired: "需人工复核",
  migrateDialogTitle: "原子迁移定时任务主机",
  migrateDialogDesc: "迁移前会先排空并隔离旧主机租约代次，再激活目标在线主机，避免双跑。",
  migrateTargetLabel: "目标在线主机",
  migrateConfirmBtn: "确认迁移",
  migrateCancelBtn: "取消",
  migrateNoOnlineHost: "暂无可迁移的已授权在线主机。",
  quitDialogTitle: "桌面端退出影响评估",
  quitDialogHideTrayBtn: "最小化到托盘",
  quitDialogConfirmBtn: "确认退出",
  quitDialogCancelBtn: "取消",
  quitDialogDismissBtn: "关闭",
  quitSafeDetachedMsg: "当前为本机独立服务模式，退出桌面端不会停止后台服务与定时巡检。",
  quitImpactActiveRuns: "运行中任务",
  quitImpactSchedules: "受影响定时任务",
  quitImpactedListTitle: "受影响任务清单",
  quitActiveRunBadge: "运行中",
  colon: "：",
  openParen: "（",
  closeParen: "）",
  locDesktopManaged: "依赖此电脑和应用",
  locStandaloneService: "本机独立服务",
  locRemoteServer: "由研发服务器运行",
  locNotWatching: "未在值守",
  statusEnabled: "已启用",
  statusPaused: "已暂停",
  healthOnline: "在线",
  healthUnknown: "状态未知",
  healthOffline: "离线",
  healthUnassigned: "未分配主机",
  runNever: "尚未执行",
  runRunning: "运行中",
  runSucceeded: "成功",
  runFailed: "失败",
  runStopped: "已停止",
  runMissed: "已漏跑",
  runCatchUpOnce: "已补跑一次",
  runMissedWriteSkipped: "写操作已跳过",
}

export const HOST_LIFECYCLE_EN: HostLifecycleCopy = {
  sectionTitle: "Host lifecycle & watch",
  subTabLabel: "Host",
  watchStateLabel: "Watch state",
  watchWatching: "Watching",
  watchDegraded: "Degraded",
  watchNotWatching: "Not watching",
  modeLabel: "Local daemon lifecycle",
  modeDesktopManaged: "Desktop tray",
  modeStandaloneService: "Standalone service",
  tokenSecurityLabel: "Daemon auth",
  tokenSecurityBadge: "Token required",
  authMismatchTitle: "Daemon token mismatch (HTTP 401). Re-sync the local token handshake.",
  authMismatchAction: "Re-handshake",
  descriptorTitle: "OS service descriptor",
  descriptorInstallBtn: "Generate descriptor",
  descriptorInstalledToast: "Service descriptor generated.",
  descriptorInstallCmdLabel: "Install command",
  quitImpactBtn: "Quit impact",
  refreshBtn: "Refresh",
  hostsTitle: "Host health",
  hostsEmpty: "No registered hosts.",
  schedulesTitle: "Schedule host governance",
  schedulesEmpty: "No governed schedules.",
  colScheduleStatus: "Schedule",
  colHostHealth: "Host health",
  colLastRun: "Last run",
  heartbeatPrefix: "Heartbeat",
  heartbeatNever: "No heartbeat",
  leaseEpochPrefix: "Lease epoch",
  policyPrefix: "Missed policy",
  writeCapableBadge: "Write-capable",
  readOnlyBadge: "Read-only",
  actionPause: "Pause",
  actionResume: "Resume",
  actionStopRun: "Stop run",
  actionMigrate: "Migrate host",
  actionRuns: "Missed runs",
  actionReconcile: "Reconcile downtime",
  runsTableTitle: "Run & missed-run ledger",
  runsEmpty: "No run or missed-run records.",
  runsColStatus: "Status",
  runsColScheduled: "Scheduled",
  runsColHost: "Host & lease",
  runsColSummary: "Summary",
  humanReviewRequired: "Human review required",
  migrateDialogTitle: "Atomic schedule host migration",
  migrateDialogDesc: "Drains and fences the previous host lease epoch before activating the online target host.",
  migrateTargetLabel: "Authorized online target",
  migrateConfirmBtn: "Confirm migration",
  migrateCancelBtn: "Cancel",
  migrateNoOnlineHost: "No authorized online target hosts available.",
  quitDialogTitle: "Desktop quit impact",
  quitDialogHideTrayBtn: "Hide to tray",
  quitDialogConfirmBtn: "Confirm quit",
  quitDialogCancelBtn: "Cancel",
  quitDialogDismissBtn: "Close",
  quitSafeDetachedMsg: "Running as a detached standalone service. Quitting the desktop app will not stop it.",
  quitImpactActiveRuns: "Active runs",
  quitImpactSchedules: "Impacted schedules",
  quitImpactedListTitle: "Impacted schedules",
  quitActiveRunBadge: "Running",
  colon: ": ",
  openParen: " (",
  closeParen: ")",
  locDesktopManaged: "Depends on this computer & app",
  locStandaloneService: "Standalone local service",
  locRemoteServer: "Running on dev server",
  locNotWatching: "Not watching",
  statusEnabled: "Enabled",
  statusPaused: "Paused",
  healthOnline: "Online",
  healthUnknown: "Unknown",
  healthOffline: "Offline",
  healthUnassigned: "Unassigned host",
  runNever: "Never run",
  runRunning: "Running",
  runSucceeded: "Succeeded",
  runFailed: "Failed",
  runStopped: "Stopped",
  runMissed: "Missed",
  runCatchUpOnce: "Caught up once",
  runMissedWriteSkipped: "Write replay skipped",
}

export function getHostLifecycleCopy(locale: HostLifecycleLocale): HostLifecycleCopy {
  return locale === "en" ? HOST_LIFECYCLE_EN : HOST_LIFECYCLE_ZH
}
