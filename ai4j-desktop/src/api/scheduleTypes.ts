export interface CreateHarnessScheduleInput {
  name: string
  mode: "DETECT" | "REMEDIATE"
  cronExpression: string
  description?: string
  checkCommand?: string
  prompt?: string
  actionType?: string
  daTarget?: string
  daVarsFile?: string
  daCredentialRefs?: Record<string, string>
  daGenerateReport?: boolean
  daNotifyMode?: "on_failure" | "always"
  daTimeoutSeconds?: number
  enabled?: boolean
}
