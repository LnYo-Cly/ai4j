import type { TodoItem } from "@/types"
import { isRecord, trimmedString, tryParseJsonObject } from "./toolParsers"

export interface TodoProgressSummary {
  total: number
  done: number
  active: number
  pending: number
  percent: number
  allDone: boolean
  activeItem: TodoItem | null
  focusText: string
}

const TODO_VERBS = new Set(["todo", "todo_write", "todowrite"])
const DONE_STATUSES = new Set(["done", "completed", "complete", "finished"])
const ACTIVE_STATUSES = new Set(["active", "in_progress", "in-progress", "running", "doing"])

export const isTodoToolVerb = (verb?: string): boolean => TODO_VERBS.has((verb || "").trim().toLowerCase())

export function normalizeTodoStatus(raw?: unknown): TodoItem["status"] {
  const lower = String(raw ?? "").trim().toLowerCase()
  return DONE_STATUSES.has(lower) ? "done" : ACTIVE_STATUSES.has(lower) ? "active" : "pending"
}

function extractTodosArray(obj: Record<string, unknown> | null): TodoItem[] | null {
  if (!obj || !Array.isArray(obj.todos)) return null
  const out: TodoItem[] = []
  obj.todos.forEach((entry, i) => {
    if (!isRecord(entry)) return
    const label = String(entry.label ?? entry.content ?? entry.title ?? entry.step ?? "").trim()
    if (!label) return
    const id = String(entry.id ?? i + 1).trim() || String(i + 1)
    const activeForm = trimmedString(entry.activeForm ?? entry.active_form ?? entry.inProgressLabel)
    out.push({ id, label, ...(activeForm ? { activeForm } : {}), status: normalizeTodoStatus(entry.status) })
  })
  return out
}

export function parseTodoToolItems(args?: string, rawOutput?: string): TodoItem[] | null {
  return extractTodosArray(tryParseJsonObject(rawOutput)) ?? extractTodosArray(tryParseJsonObject(args))
}

export function computeTodoProgress(todos: TodoItem[]): TodoProgressSummary {
  const total = todos.length
  let done = 0
  let active = 0
  let pending = 0
  let activeItem: TodoItem | null = null
  let firstPending: TodoItem | null = null

  for (const item of todos) {
    if (item.status === "done") done++
    else if (item.status === "active") {
      active++
      activeItem ??= item
    } else {
      pending++
      firstPending ??= item
    }
  }

  const allDone = total > 0 && done === total
  const percent = total > 0 ? Math.round((done / total) * 100) : 0
  const focusText =
    total === 0 ? "已清空任务清单" : allDone ? "全部任务已完成" : activeItem ? activeItem.activeForm || activeItem.label : firstPending?.label || ""

  return { total, done, active, pending, percent, allDone, activeItem, focusText }
}
