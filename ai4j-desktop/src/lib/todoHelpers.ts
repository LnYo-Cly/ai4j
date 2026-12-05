import type { TodoItem } from "@/types"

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

export function isTodoToolVerb(verb?: string): boolean {
  const lower = (verb || "").trim().toLowerCase()
  return lower === "todo" || lower === "todo_write" || lower === "todowrite"
}

export function normalizeTodoStatus(raw?: unknown): TodoItem["status"] {
  const lower = String(raw ?? "").trim().toLowerCase()
  if (lower === "done" || lower === "completed" || lower === "complete" || lower === "finished") {
    return "done"
  }
  if (lower === "active" || lower === "in_progress" || lower === "in-progress" || lower === "running" || lower === "doing") {
    return "active"
  }
  return "pending"
}

function parseJsonObject(raw?: string): Record<string, unknown> | null {
  if (!raw) return null
  const trimmed = raw.trim()
  if (!trimmed.startsWith("{")) return null
  try {
    const parsed = JSON.parse(trimmed)
    return parsed && typeof parsed === "object" && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null
  } catch {
    return null
  }
}

function extractTodosArray(obj: Record<string, unknown> | null): TodoItem[] | null {
  if (!obj || !Array.isArray(obj.todos)) return null
  const out: TodoItem[] = []
  for (let i = 0; i < obj.todos.length; i++) {
    const entry = obj.todos[i]
    if (!entry || typeof entry !== "object") continue
    const rec = entry as Record<string, unknown>
    const label = String(rec.label ?? rec.content ?? rec.title ?? rec.step ?? "").trim()
    if (!label) continue
    const id = String(rec.id ?? i + 1).trim() || String(i + 1)
    const activeFormRaw = rec.activeForm ?? rec.active_form ?? rec.inProgressLabel
    const activeForm = typeof activeFormRaw === "string" && activeFormRaw.trim() ? activeFormRaw.trim() : undefined
    out.push({
      id,
      label,
      ...(activeForm ? { activeForm } : {}),
      status: normalizeTodoStatus(rec.status),
    })
  }
  return out
}

export function parseTodoToolItems(args?: string, rawOutput?: string): TodoItem[] | null {
  const fromOut = extractTodosArray(parseJsonObject(rawOutput))
  if (fromOut !== null) return fromOut
  return extractTodosArray(parseJsonObject(args))
}

export function computeTodoProgress(todos: TodoItem[]): TodoProgressSummary {
  const total = todos.length
  let done = 0
  let active = 0
  let pending = 0
  let activeItem: TodoItem | null = null
  let firstPending: TodoItem | null = null

  for (const item of todos) {
    if (item.status === "done") {
      done++
    } else if (item.status === "active") {
      active++
      if (!activeItem) activeItem = item
    } else {
      pending++
      if (!firstPending) firstPending = item
    }
  }

  const allDone = total > 0 && done === total
  const percent = total > 0 ? Math.round((done / total) * 100) : 0
  let focusText = ""
  if (total === 0) {
    focusText = "已清空任务清单"
  } else if (allDone) {
    focusText = "全部任务已完成"
  } else if (activeItem) {
    focusText = activeItem.activeForm || activeItem.label
  } else if (firstPending) {
    focusText = firstPending.label
  }

  return {
    total,
    done,
    active,
    pending,
    percent,
    allDone,
    activeItem,
    focusText,
  }
}
