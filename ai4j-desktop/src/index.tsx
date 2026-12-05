import { StrictMode } from "react"
import { createRoot } from "react-dom/client"
import { AppEntryGate } from "@/components/control-plane/WebHostedHubShell"
import { TooltipProvider } from "@/components/ui/tooltip"
import "./i18n"
import "./styles.css"

const root = document.getElementById("root")
if (root) {
  createRoot(root).render(
    <StrictMode>
      <TooltipProvider delayDuration={180} skipDelayDuration={80}>
        <AppEntryGate />
      </TooltipProvider>
    </StrictMode>,
  )
}
