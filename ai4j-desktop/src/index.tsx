import { StrictMode } from "react"
import { createRoot } from "react-dom/client"
import { TooltipProvider } from "@/components/ui/tooltip"
import "./i18n"
import App from "./App"
import "./styles.css"

const root = document.getElementById("root")
if (root) {
  createRoot(root).render(
    <StrictMode>
      <TooltipProvider delayDuration={180} skipDelayDuration={80}>
        <App />
      </TooltipProvider>
    </StrictMode>,
  )
}
