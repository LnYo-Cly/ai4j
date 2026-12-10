import { useEffect, useState } from "react"

export const MOBILE_BREAKPOINT_PX = 768

function readMatches(breakpoint: number): boolean {
  if (typeof window === "undefined") return false
  if (typeof window.innerWidth === "number" && window.innerWidth < breakpoint) return true
  return typeof window.matchMedia === "function" && window.matchMedia(`(max-width: ${breakpoint - 1}px)`).matches
}

export function useMobileViewport(breakpoint = MOBILE_BREAKPOINT_PX): boolean {
  const [matches, setMatches] = useState(() => readMatches(breakpoint))

  useEffect(() => {
    if (typeof window === "undefined") return
    const onResize = () => setMatches(window.innerWidth < breakpoint)
    window.addEventListener("resize", onResize)
    const mql = typeof window.matchMedia === "function" ? window.matchMedia(`(max-width: ${breakpoint - 1}px)`) : null
    const onChange = (e: MediaQueryListEvent) => setMatches(e.matches)
    if (mql) {
      setMatches(window.innerWidth < breakpoint || mql.matches)
      mql.addEventListener("change", onChange)
    }
    return () => {
      window.removeEventListener("resize", onResize)
      mql?.removeEventListener("change", onChange)
    }
  }, [breakpoint])

  return matches
}
