import type { KeyEvent } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { For, Show, createEffect, createSignal } from "solid-js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface BackgroundJobRow {
  jobId: string
  command: string
  status: string
  durationMs: number
  preview?: string
}

export interface JobsAndSettingsModalProps {
  open: boolean
  initialTab: "jobs" | "settings"
  theme: ResolvedTheme
  planMode: boolean
  closeoutProfile: "standard" | "strict"
  webSearchMode: string
  webSearchProvider: string
  webFetchProvider: string
  jobs: BackgroundJobRow[]
  onRefreshJobs: () => void
  onKillJob: (jobId: string) => void
  onTogglePlanMode: () => void
  onCycleWebSearchMode: () => void
  onCycleWebSearchProvider: () => void
  onCycleWebFetchProvider: () => void
  onToggleCloseoutProfile: () => void
  onClose: () => void
}

export interface BackgroundJobGroup {
  id: "running" | "failed" | "completed"
  label: string
  items: BackgroundJobRow[]
}

export function groupBackgroundJobs(jobs: BackgroundJobRow[]): BackgroundJobGroup[] {
  const groups: BackgroundJobGroup[] = [
    { id: "running", label: "RUNNING", items: jobs.filter((j) => j.status === "running") },
    {
      id: "failed",
      label: "FAILED / STOPPED",
      items: jobs.filter((j) => j.status !== "running" && j.status !== "completed"),
    },
    { id: "completed", label: "COMPLETED", items: jobs.filter((j) => j.status === "completed") },
  ]
  return groups.filter((g) => g.items.length > 0)
}

export function JobsAndSettingsModal(props: JobsAndSettingsModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(76, Math.max(48, dims().width - 6))
  const modalMaxHeight = () => Math.min(22, Math.max(12, dims().height - 4))

  const [tab, setTab] = createSignal<"jobs" | "settings">(props.initialTab)
  const [selectedIdx, setSelectedIdx] = createSignal(0)
  const jobGroups = () => groupBackgroundJobs(props.jobs)
  const orderedJobs = () => jobGroups().flatMap((g) => g.items)
  const selectedJob = () => orderedJobs()[selectedIdx()] ?? null

  createEffect(() => {
    if (props.open) {
      setTab(props.initialTab)
      setSelectedIdx(0)
      if (props.initialTab === "jobs") {
        props.onRefreshJobs()
      }
    }
  })

  createEffect(() => {
    const len = props.jobs.length
    if (len === 0) {
      setSelectedIdx(0)
    } else if (selectedIdx() >= len) {
      setSelectedIdx(len - 1)
    }
  })

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape") {
      key.preventDefault()
      props.onClose()
      return
    }
    if (key.name === "tab" || key.name === "1" || key.name === "2") {
      key.preventDefault()
      const next = key.name === "1" ? "jobs" : key.name === "2" ? "settings" : tab() === "jobs" ? "settings" : "jobs"
      setTab(next)
      if (next === "jobs") props.onRefreshJobs()
      return
    }
    if (tab() === "jobs") {
      if (key.name === "up" || key.name === "k") {
        key.preventDefault()
        setSelectedIdx((i) => Math.max(0, i - 1))
        return
      }
      if (key.name === "down" || key.name === "j") {
        key.preventDefault()
        setSelectedIdx((i) => Math.min(Math.max(0, props.jobs.length - 1), i + 1))
        return
      }
      if (key.name === "r") {
        key.preventDefault()
        props.onRefreshJobs()
        return
      }
      if (key.name === "x") {
        key.preventDefault()
        const target = orderedJobs()[selectedIdx()]
        if (target && target.status === "running") {
          props.onKillJob(target.jobId)
        }
      }
      return
    }
    // Settings tab shortcuts
    if (key.name === "p") props.onTogglePlanMode()
    else if (key.name === "w") props.onCycleWebSearchMode()
    else if (key.name === "s") props.onCycleWebSearchProvider()
    else if (key.name === "f") props.onCycleWebFetchProvider()
    else if (key.name === "c") props.onToggleCloseoutProfile()
  })

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={0}
        left={0}
        width="100%"
        height="100%"
        justifyContent="center"
        alignItems="center"
        zIndex={35}
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          maxHeight={modalMaxHeight()}
          backgroundColor={props.theme.backgroundPanel}
          border
          borderColor={props.theme.primary}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <box flexDirection="row" gap={2}>
              <text fg={tab() === "jobs" ? props.theme.primary : props.theme.textDim}>
                <b>
                  {modalWidth() < 68
                    ? `[1] Jobs (${props.jobs.length})`
                    : `[1] Background Jobs (${props.jobs.length})`}
                </b>
              </text>
              <text fg={tab() === "settings" ? props.theme.primary : props.theme.textDim}>
                <b>{modalWidth() < 68 ? "[2] Settings" : "[2] Runtime Settings"}</b>
              </text>
            </box>
            <text fg={props.theme.textDim}>{modalWidth() < 68 ? "tab · esc" : "tab switch · esc close"}</text>
          </box>

          <Show
            when={tab() === "jobs"}
            fallback={
              <box flexDirection="column" gap={1}>
                <box flexDirection="row" justifyContent="space-between">
                  <text fg={props.theme.text}>[p] Plan Overlay (KV-Cache Safe, not a mode)</text>
                  <text fg={props.planMode ? props.theme.accent : props.theme.textDim}>
                    <b>{props.planMode ? "ON" : "OFF"}</b>
                  </text>
                </box>
                <box flexDirection="row" justifyContent="space-between">
                  <text fg={props.theme.text}>[w] Web Search Priority</text>
                  <text fg={props.theme.info}>
                    <b>{props.webSearchMode}</b>
                  </text>
                </box>
                <box flexDirection="row" justifyContent="space-between">
                  <text fg={props.theme.text}>[s] Client Search Provider</text>
                  <text fg={props.theme.primary}>
                    <b>{props.webSearchProvider}</b>
                  </text>
                </box>
                <box flexDirection="row" justifyContent="space-between">
                  <text fg={props.theme.text}>[f] Web Fetch Backend</text>
                  <text fg={props.theme.primary}>
                    <b>{props.webFetchProvider}</b>
                  </text>
                </box>
                <box flexDirection="row" justifyContent="space-between">
                  <text fg={props.theme.text}>[c] Harness Closeout Profile</text>
                  <text fg={props.closeoutProfile === "strict" ? props.theme.warning : props.theme.success}>
                    <b>{props.closeoutProfile}</b>
                  </text>
                </box>
                <text fg={props.theme.textDim}>
                  Press p / w / s / f / c to toggle live settings persisted in ~/.ai4j/settings.json
                </text>
              </box>
            }
          >
            <box flexDirection="column" gap={0}>
              <Show
                when={props.jobs.length > 0}
                fallback={
                  <text fg={props.theme.textDim}>
                    No background jobs yet. Start one via job_start or bash(run_in_background=true).
                  </text>
                }
              >
                <For each={jobGroups()}>
                  {(group) => {
                    const groupColor = () =>
                      group.id === "running"
                        ? props.theme.success
                        : group.id === "failed"
                          ? props.theme.error
                          : props.theme.textMuted
                    return (
                      <box flexDirection="column">
                        <text fg={groupColor()}>
                          <b>▾ {group.label} ({group.items.length})</b>
                        </text>
                        <For each={group.items.slice(0, 6)}>
                          {(job) => {
                            const maxCmdLen = () => Math.max(16, modalWidth() - 32)
                            const flatIdx = () => orderedJobs().findIndex((x) => x.jobId === job.jobId)
                            const isSel = () => flatIdx() === selectedIdx()
                            return (
                              <box
                                flexDirection="row"
                                justifyContent="space-between"
                                backgroundColor={isSel() ? props.theme.backgroundElement : undefined}
                                paddingLeft={2}
                                paddingRight={1}
                              >
                                <text fg={isSel() ? props.theme.primary : props.theme.text}>
                                  {isSel() ? "▶ " : "· "}
                                  {job.jobId} {job.command.slice(0, maxCmdLen())}
                                </text>
                                <text fg={props.theme.textDim}>{(job.durationMs / 1000).toFixed(1)}s</text>
                              </box>
                            )
                          }}
                        </For>
                      </box>
                    )
                  }}
                </For>
                <Show when={selectedJob()?.preview}>
                  {(preview) => (
                    <box
                      marginTop={1}
                      border={["left"]}
                      borderColor={props.theme.borderSubtle}
                      paddingLeft={1}
                    >
                      <text fg={props.theme.textMuted}>{preview().slice(0, Math.max(30, modalWidth() - 10))}</text>
                    </box>
                  )}
                </Show>
              </Show>
              <text fg={props.theme.textDim}>↑/↓/j/k select · x kill running job · r refresh</text>
            </box>
          </Show>
        </box>
      </box>
    </Show>
  )
}
