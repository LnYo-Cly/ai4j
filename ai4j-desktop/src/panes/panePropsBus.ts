import { useCallback, useRef, useSyncExternalStore } from "react"

type Listener = () => void

export class PanePropsBus<T> {
  private value: T
  private readonly listeners = new Set<Listener>()

  constructor(initial: T) {
    this.value = initial
  }

  get = (): T => this.value

  set(next: T): void {
    this.value = next
  }

  notify(): void {
    for (const fn of this.listeners) fn()
  }

  subscribe = (listener: Listener): (() => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }
}

function shallowTupleEqual(a: readonly unknown[], b: readonly unknown[]): boolean {
  if (a === b) return true
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i += 1) {
    if (!Object.is(a[i], b[i])) return false
  }
  return true
}

/**
 * Subscribes a mounted center pane body to ONLY the data slice it renders.
 * Unrelated App re-renders (composer keystrokes, 1s busyElapsedSec ticks, recreated
 * parent callbacks) leave the selected tuple shallow-equal and cause 0 re-renders.
 */
export function usePanePropsSelector<T>(
  bus: PanePropsBus<T>,
  selectDeps: (state: T) => readonly unknown[],
): T {
  const cacheRef = useRef<{ deps: readonly unknown[]; snap: T } | null>(null)
  const getSnapshot = useCallback((): T => {
    const next = bus.get()
    const nextDeps = selectDeps(next)
    const prev = cacheRef.current
    if (prev && shallowTupleEqual(prev.deps, nextDeps)) {
      return prev.snap
    }
    cacheRef.current = { deps: nextDeps, snap: next }
    return next
  }, [bus, selectDeps])
  return useSyncExternalStore(bus.subscribe, getSnapshot, getSnapshot)
}
