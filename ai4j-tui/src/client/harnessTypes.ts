export interface HarnessRuntimeInstanceItem {
  id: string
  name: string
  runtimeType: string
  clientKind?: string | null
  icon?: string | null
  version?: string | null
  rawVersion?: string | null
  executablePath?: string | null
  command?: string | null
  args?: string[]
  providerId?: string | null
  health: string
  probeMessage?: string
  totalRuns?: number
}

export interface HarnessAcpPresetItem {
  id: string
  name?: string
  label?: string
  clientKind?: string
  icon?: string
  command: string
  cliCommand?: string
  detectedCommand?: string
  executablePath?: string
  version?: string
  rawVersion?: string
  args?: string[]
  builtin?: boolean
  installed?: boolean
  acpAvailable?: boolean
  cliInstalled?: boolean
  detectionStatus?: "ready" | "cli-only" | "missing" | string
  description?: string
}

export interface HarnessDetectedCliItem {
  kindId: string
  version: string
  rawVersion?: string
  icon?: string
  command?: string
  executablePath?: string
  source?: string
  defaultModel?: string
}
