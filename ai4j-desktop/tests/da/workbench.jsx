import React, { useEffect, useState } from "react"
import { createRoot } from "react-dom/client"
import { TooltipProvider } from "@/components/ui/tooltip"
import { TranscriptWidthControl } from "@/components/settings/TranscriptWidthControl"
import { PermissionDropdownButton } from "@/components/ai/ComposerParts"
import { LeftSidebar } from "@/components/LeftSidebar"
import { AgentDispatchGroup } from "@/components/workbench/AgentDispatchGroup"
import { AgentLoopFoldBlock, segmentAssistantTimeline } from "@/components/workbench/AgentLoopFoldBlock"
import { setAppUpdateStateForTests, useAppUpdate } from "@/hooks/useAppUpdate"
import { ToolCallCard } from "@/components/ai/AgentBlocks"
import { DesktopNotificationRow } from "@/components/settings/DesktopNotificationRow"
import { GitWorktreePopover } from "@/components/workbench/GitWorktreePopover"
import { SessionTodoChecklist } from "@/components/workbench/SessionTodoChecklist"
import { SidePanelHost } from "@/components/workbench/SidePanelHost"
import { useAppSessionState } from "@/hooks/useAppSessionState"
import { createProjectBindingEntry } from "@/lib/centerIsolation"
import { setAppLanguage } from "@/i18n"
import "@/styles.css"

setAppLanguage("zh-CN")
Object.defineProperty(window, "Notification", { configurable: true, value: { permission: "denied" } })
const workspace = "/workspace"
const client = { getWorkspace: () => workspace }
const gitClient = { getGitState: async () => ({
  isGitRepo: true, currentBranch: "main", dirtyCount: 3, branches: ["main", "feature"],
  worktrees: [{ branch: "main", path: workspace, isMain: true, isCurrent: true }, { branch: "feature", path: "/feature" }],
}) }
const worker = { id: "worker-1", label: "Reviewer [acp · wt]", category: "worker", taskId: "task_2120f75816dd495f8b78027b7b4573ac", status: "running", steps: [{ kind: "tool", name: "read", status: "running", ts: Date.now() }] }
const steps = ["git show HEAD", "git show HEAD~1"].map(command => ({
  id: command, kind: "tool", tool: { id: command, verb: "bash", target: command, status: "success", rawOutput: "commit detail" },
}))
setAppUpdateStateForTests({ update: { hasUpdate: true, latestVersion: "0.2.0" } })
const binding = createProjectBindingEntry({ centerId: "hub", tenantId: "team", projectId: "demo", workspacePath: workspace })
const snapshot = { sessionId: "chat", workspace, workspaceName: "Demo", todos: [
  { id: "1", label: "准备工作区", status: "done" }, { id: "2", label: "检查变更", status: "active" },
] }
const noop = () => {}

const assignments = segmentAssistantTimeline(["Edge", "Hub", "Resume"].map((name, i) => ({
  kind: "tool", id: name, tool: {
    id: name, verb: i === 1 ? "SubAgent" : "Worker", status: i === 1 ? "running" : "success",
    arguments: JSON.stringify(i === 1 ? { name } : { agentId: name }),
    rawOutput: i === 1 ? "" : '{"async":true,"status":"running"}',
    target: name, durationMs: 0, summary: name,
  },
})))

// The daemon clips tool output at 4000 characters, so a long rework result arrives without its tail.
const clipText = (text, maxLen = 4000) => (text.length <= maxLen ? text : text.slice(0, maxLen - 14) + "\n...(truncated)")
const clippedTools = ["Patch", "Coder"].map(name => ({
  id: name, verb: "Worker", status: "success", arguments: JSON.stringify({ agentId: name }), target: name, durationMs: 0, summary: name,
  rawOutput: name === "Patch" ? '{"async":true,"status":"running"}' : clipText(JSON.stringify({
    activityId: "act_7f3c", category: "worker", taskId: "task_2120", executionId: "exe_1", runtimeInstanceId: "rt_1", runtimeType: "acp",
    status: "rework_required", submitted: false, verifyFailed: true, needsRework: true,
    reworkGuidance: "Verification gate failed; auto-submit blocked. Fix and re-dispatch: [EXIT 1] npm run build (1200ms)",
    evidenceId: "ev_1", evidenceIds: ["ev_1", "ev_2"], durationMs: 120000,
    output: "Worker final report. ".repeat(60),
    gitDiffStat: " 9 files changed, 120 insertions(+), 8 deletions(-)",
    changedFiles: Array.from({ length: 9 }, (_, i) => `src/components/workbench/file-${i}.tsx`),
    verifyResult: { command: "npm run build", exitCode: 1, passed: false, durationMs: 1200, outputTail: "error TS2345: Argument of type. ".repeat(80) },
  })),
}))
const clippedAssignments = segmentAssistantTimeline(clippedTools.map(tool => ({ kind: "tool", id: tool.id, tool })))

function Workbench() {
  const [width, setWidth] = useState(64)
  const [mode, setMode] = useState("concise")
  const [showClipped, setShowClipped] = useState(false)
  const [target, setTarget] = useState("worker")
  const { modalOpen } = useAppUpdate()
  const session = useAppSessionState(client, {})
  const [connected, setConnected] = useState(false)
  const [opened, setOpened] = useState("")
  const [enabled, setEnabled] = useState(true)
  useEffect(() => { session.applySnapshot(snapshot) }, [])
  return <div className="flex h-screen">
    <LeftSidebar open navPage="workbench" workspacePath={workspace} workspaceName="Demo" workspaces={[snapshot]}
      activeSessionId="chat" sessions={[{ sessionId: "chat", workspace, summary: "当前会话", updatedAt: Date.now() }]} pluginMainPanels={[]} projectBindings={[binding]} connected
      centerConnectivity={{ hub: connected ? "connected" : "disconnected" }} onSelectNav={noop}
      onRefresh={noop} onToggleOpen={noop} onNewSession={noop} onSwitchWorkspace={noop} />
    <main className="flex-1 space-y-4 p-6">
      <TranscriptWidthControl value={width} label="对话栏宽度" onSave={async next => {
        await new Promise(resolve => setTimeout(resolve, 800))
        setWidth(next)
      }} />
      <output data-testid="saved-width">已存宽度 {width}</output>
      <PermissionDropdownButton approvalMode="auto" compact onSelectApprovalMode={noop} />
      <button data-testid="reconnect" onClick={() => setConnected(true)}>重新连接</button>
      <GitWorktreePopover gitClient={gitClient} workspacePath={workspace} onSwitchWorkspace={noop} />
      <DesktopNotificationRow enabled={enabled} onToggle={setEnabled} />
      <div data-testid="tools">
        {[
          ["HarnessTask", "harness_task_manage", { taskId: "task_2120" }],
          ["Worker", "harness_dispatch_worker", { agentId: "acp-coder" }],
          ["WorkerWait", "harness_worker_wait", { activityIds: ["a", "b"] }],
        ].map(([verb, target, args]) => <ToolCallCard key={verb} tool={{ id: verb, verb, target, arguments: JSON.stringify(args), status: "done" }} />)}
      </div>
      <SessionTodoChecklist sessionId={session.activeSessionId} todos={session.todos} open={session.taskTrayOpen}
        onToggleOpen={() => session.set.setTaskTrayOpen(v => !v)} />
      <button data-testid="refresh" onClick={() => session.applySnapshot(snapshot)}>刷新任务</button>
      <button data-testid="switch" onClick={() => session.applySnapshot({ ...snapshot, sessionId: "next" })}>切换会话</button>
      <output data-testid="opened">{opened}</output>
      {modalOpen && <output data-testid="update-open">已打开更新</output>}
      <div className="flex gap-4">
        {["concise", "standard", "detailed", "expanded"].map(value =>
          <button key={value} data-testid={value} onClick={() => setMode(value)}>{value}</button>)}
      </div>
      {assignments.map(group => group.kind === "dispatch" && <AgentDispatchGroup key={group.id}
        tools={group.tools} renderDetail={tool => <ToolCallCard tool={tool} processMode={mode} />} />)}
      <button data-testid="show-clipped-dispatch" onClick={() => setShowClipped(true)}>显示截断派工</button>
      {showClipped && <div data-testid="clipped-dispatch">
        {clippedAssignments.map(group => group.kind === "dispatch" && <AgentDispatchGroup key={group.id}
          tools={group.tools} renderDetail={tool => <ToolCallCard tool={tool} processMode={mode} />} />)}
      </div>}
      <section data-testid="process">
        <AgentLoopFoldBlock steps={steps} processMode={mode} />
      </section>
    </main>
    <SidePanelHost open activeTarget={target} width={480} openFileTabs={[{ path: "README.md", basename: "README.md" }]} client={client} selectedWorkerId={worker.id}
      deliverables={[]} agents={{ activities: [worker] }} onOpenWorkerPane={item => setOpened(item.id)} onClose={noop} onSelectTarget={setTarget} />
  </div>
}
createRoot(document.getElementById("root")).render(<TooltipProvider><Workbench /></TooltipProvider>)
