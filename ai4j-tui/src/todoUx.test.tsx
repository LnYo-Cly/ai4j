import { testRender, useRenderer } from "@opentui/solid"
import { describe, expect, test } from "bun:test"
import type { TeamBoardSnapshot } from "./client/types.js"
import { MessageStream } from "./components/MessageStream.js"
import { Sidebar } from "./components/Sidebar.js"
import { TodoDockBar } from "./components/TodoDockBar.js"
import type { ChatTurn, TodoItem } from "./data/demoSession.js"
import { computeTodoSummary, isTodoToolVerb, parseTodoToolItems } from "./lib/todoHelpers.js"
import { buildSyntaxStyle, getThemeByName } from "./theme/themes.js"

const THEME = getThemeByName("ai4j-dark")

describe("TUI todo UX upgrades", () => {
  test("todoHelpers parses normalized items and activeForm progress", () => {
    expect(isTodoToolVerb("Todo")).toBe(true)
    expect(isTodoToolVerb("todo_write")).toBe(true)
    const items = parseTodoToolItems(
      JSON.stringify({
        todos: [
          { id: "1", label: "Read files", status: "completed" },
          { id: "2", label: "Patch auth", activeForm: "Patching auth", status: "in_progress" },
          { id: "3", label: "Run tests", status: "pending" },
        ],
      }),
    )
    expect(items).toHaveLength(3)
    const summary = computeTodoSummary(items!)
    expect(summary.done).toBe(1)
    expect(summary.active).toBe(1)
    expect(summary.total).toBe(3)
    expect(summary.focusText).toBe("Patching auth")
  })

  test("Sidebar renders TASKS progress bar, activeForm, overflow count, and TEAM BOARD", async () => {
    const todos: TodoItem[] = [
      { id: "1", label: "Step one", status: "done" },
      { id: "2", label: "Step two", activeForm: "Working on step two", status: "active" },
      { id: "3", label: "Step three", status: "pending" },
      { id: "4", label: "Step four", status: "pending" },
      { id: "5", label: "Step five", status: "pending" },
      { id: "6", label: "Step six", status: "pending" },
      { id: "7", label: "Step seven overflow", status: "pending" },
    ]
    const teamBoard: TeamBoardSnapshot = {
      enabled: true,
      revision: 2,
      counts: { inProgress: 1, pending: 1, blocked: 1, completed: 1, total: 3 },
      tasks: [
        { id: "task-1", revision: 2, subject: "Audit schema", status: "in_progress", owner: "scout", ready: false },
        { id: "task-2", revision: 1, subject: "Wait for audit", status: "pending", ready: false },
        { id: "task-3", revision: 2, subject: "Setup repo", status: "completed", ready: false },
      ],
    }

    const setup = await testRender(
      () => (
        <Sidebar
          theme={THEME}
          model="gpt-5"
          provider="openai"
          transportLabel="http"
          mcpActiveCount={0}
          contextTokens={1200}
          contextLimit={128000}
          todos={todos}
          teamBoard={teamBoard}
          files={[]}
          diffView="unified"
        />
      ),
      { width: 38, height: 32 },
    )
    await setup.renderOnce()
    const frame = setup.captureCharFrame()
    expect(frame).toContain("TASKS")
    expect(frame).toContain("1/7")
    expect(frame).toContain("Working on step two")
    expect(frame).toContain("+1 more")
    expect(frame).toContain("TEAM BOARD")
    expect(frame).toContain("Audit schema @scout")
    expect(frame).toContain("⊘")
    setup.renderer.destroy()
  })

  test("TodoDockBar shows 1-line compact bar when sidebar is hidden and expands checklist", async () => {
    const todos: TodoItem[] = [
      { id: "1", label: "Inspect codebase", status: "done" },
      { id: "2", label: "Fix bug", activeForm: "Fixing bug", status: "active" },
      { id: "3", label: "Verify fix", status: "pending" },
    ]

    const compact = await testRender(
      () => <TodoDockBar theme={THEME} todos={todos} sidebarOpen={false} expanded={false} />,
      { width: 84, height: 6 },
    )
    await compact.renderOnce()
    const compactFrame = compact.captureCharFrame()
    expect(compactFrame).toContain("1/3")
    expect(compactFrame).toContain("Fixing bug")
    expect(compactFrame).toContain("[Alt+T 展开]")
    expect(compactFrame).not.toContain("Verify fix")
    compact.renderer.destroy()

    const expanded = await testRender(
      () => <TodoDockBar theme={THEME} todos={todos} sidebarOpen={false} expanded={true} />,
      { width: 84, height: 10 },
    )
    await expanded.renderOnce()
    const expandedFrame = expanded.captureCharFrame()
    expect(expandedFrame).toContain("Inspect codebase")
    expect(expandedFrame).toContain("Fixing bug")
    expect(expandedFrame).toContain("Verify fix")
    expect(expandedFrame).toContain("[Alt+T 收起]")
    expanded.renderer.destroy()
  })

  test("MessageStream renders todo_write inline as compact line and checklist tree when expanded", async () => {
    const turns: ChatTurn[] = [
      {
        id: "t-1",
        role: "assistant",
        timestamp: "12:00",
        text: "Done.",
        tools: [
          {
            id: "c-1",
            verb: "Todo",
            target: "1/2 · Running tests",
            status: "success",
            summary: "1/2 · Running tests",
            durationMs: 4,
            arguments: JSON.stringify({
              todos: [
                { id: "1", label: "Update schema", status: "done" },
                { id: "2", label: "Run tests", activeForm: "Running tests", status: "active" },
              ],
            }),
          },
        ],
      },
    ]

    const collapsed = await testRender(
      () => {
        const renderer = useRenderer()
        return (
          <MessageStream
            theme={THEME}
            syntaxStyle={buildSyntaxStyle(THEME, renderer)}
            turns={turns}
            diffView="unified"
            toolsExpanded={false}
            workspaceName="ws"
            providerSummary="openai · gpt-5"
            configured={true}
          />
        )
      },
      { width: 92, height: 18 },
    )
    await collapsed.renderOnce()
    const collapsedFrame = collapsed.captureCharFrame()
    expect(collapsedFrame).toContain("Todo")
    expect(collapsedFrame).toContain("1/2 · Running tests")
    expect(collapsedFrame).not.toContain('"todos"')
    collapsed.renderer.destroy()

    const expanded = await testRender(
      () => {
        const renderer = useRenderer()
        return (
          <MessageStream
            theme={THEME}
            syntaxStyle={buildSyntaxStyle(THEME, renderer)}
            turns={turns}
            diffView="unified"
            toolsExpanded={true}
            workspaceName="ws"
            providerSummary="openai · gpt-5"
            configured={true}
          />
        )
      },
      { width: 92, height: 22 },
    )
    await expanded.renderOnce()
    const expandedFrame = expanded.captureCharFrame()
    expect(expandedFrame).toContain("⎿")
    expect(expandedFrame).toContain("Update schema")
    expect(expandedFrame).toContain("Running tests")
    expect(expandedFrame).not.toContain('"todos"')
    expanded.renderer.destroy()
  })
})
