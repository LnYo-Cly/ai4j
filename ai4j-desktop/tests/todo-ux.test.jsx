import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import { ToolCallCard } from "../src/components/ai/AgentBlocks"
import { TodoToolCard } from "../src/components/ai/TodoToolCard"
import { FloatingTaskGoalTray } from "../src/components/workbench/FloatingTaskGoalTray"
import { computeTodoProgress, isTodoToolVerb, parseTodoToolItems } from "../src/lib/todoHelpers"

test("todoHelpers identifies verbs, parses normalized items, and computes progress", () => {
  expect(isTodoToolVerb("Todo")).toBe(true)
  expect(isTodoToolVerb("todo_write")).toBe(true)
  expect(isTodoToolVerb("bash")).toBe(false)

  const parsed = parseTodoToolItems(
    JSON.stringify({
      todos: [
        { id: "1", label: "Inspect files", status: "completed" },
        { id: "2", content: "Fix auth", activeForm: "Fixing auth filter", status: "in_progress" },
        { id: "3", title: "Run tests", status: "pending" },
      ],
    }),
  )
  expect(parsed).toHaveLength(3)
  expect(parsed[0].status).toBe("done")
  expect(parsed[1].status).toBe("active")
  expect(parsed[1].activeForm).toBe("Fixing auth filter")
  expect(parsed[2].status).toBe("pending")

  const prog = computeTodoProgress(parsed)
  expect(prog.done).toBe(1)
  expect(prog.active).toBe(1)
  expect(prog.pending).toBe(1)
  expect(prog.total).toBe(3)
  expect(prog.percent).toBe(33)
  expect(prog.allDone).toBe(false)
  expect(prog.focusText).toBe("Fixing auth filter")
})

test("FloatingTaskGoalTray surfaces activeForm focus text, progress counter, and checklist rows", () => {
  const todos = [
    { id: "1", label: "Parse schema", status: "done" },
    { id: "2", label: "Update tray UI", activeForm: "Updating tray UI", status: "active" },
    { id: "3", label: "Run E2E", status: "pending" },
  ]
  const html = renderToStaticMarkup(
    <FloatingTaskGoalTray
      todos={todos}
      taskTrayOpen={true}
      onToggleTaskTray={() => {}}
      mode="standard"
      activeGoal={null}
      goalEditing={false}
      goalDraft=""
      onChangeGoalDraft={() => {}}
      onStartEditGoal={() => {}}
      onCancelEditGoal={() => {}}
      onSaveGoal={() => {}}
      onDeleteGoal={() => {}}
      onToggleGoalPause={() => {}}
      onToggleGoalAutoContinue={() => {}}
    />,
  )
  expect(html).toContain('data-testid="floating-todo-tray"')
  expect(html).toContain("1/3")
  expect(html).toContain("Updating tray UI")
  expect(html).toContain("Parse schema")
  expect(html).toContain("Run E2E")
  expect(html).toContain("line-through")
})

test("ToolCallCard delegates todo_write to compact TodoToolCard without raw JSON spam", () => {
  const tool = {
    callId: "c-todo-1",
    verb: "Todo",
    target: "1/2 · Running verification",
    status: "success",
    durationMs: 12,
    arguments: JSON.stringify({
      todos: [
        { id: "1", label: "Edit code", status: "done" },
        { id: "2", label: "Run verification", activeForm: "Running verification", status: "active" },
      ],
    }),
    rawOutput: JSON.stringify({ ok: true, count: 2 }),
  }

  const collapsedHtml = renderToStaticMarkup(<ToolCallCard tool={tool} processMode="concise" />)
  expect(collapsedHtml).toContain('data-testid="todo-tool-card"')
  expect(collapsedHtml).toContain("更新任务清单")
  expect(collapsedHtml).toContain("1/2 · Running verification")
  expect(collapsedHtml).not.toContain('"rawOutput"')

  const expandedHtml = renderToStaticMarkup(<TodoToolCard tool={tool} processMode="expanded" />)
  expect(expandedHtml).toContain('data-testid="todo-tool-snapshot"')
  expect(expandedHtml).toContain("Edit code")
  expect(expandedHtml).toContain("Running verification")
})
