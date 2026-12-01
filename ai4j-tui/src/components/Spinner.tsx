import { createSignal, onCleanup, onMount } from "solid-js"

const FRAMES = ["⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"]

export interface SpinnerProps {
  fg: string
  intervalMs?: number
}

/**
 * Self-contained leaf spinner that only ticks while mounted, avoiding full-tree re-renders
 * when the TUI is idle or while the user is typing in the Composer.
 */
export function Spinner(props: SpinnerProps) {
  const [idx, setIdx] = createSignal(0)

  onMount(() => {
    const timer = setInterval(() => {
      setIdx((n) => (n + 1) % FRAMES.length)
    }, props.intervalMs ?? 100)
    onCleanup(() => clearInterval(timer))
  })

  return <text fg={props.fg}>{FRAMES[idx() % FRAMES.length]}</text>
}
