import { MessageSquare, Search, Sparkles } from "lucide-react"
import { useTranslation } from "react-i18next"

export interface KnowledgeStarterChipsBarProps {
  questions: string[]
  onTestInXray?: (question: string) => void
  onAskInChat?: (question: string) => void
}

export function KnowledgeStarterChipsBar({
  questions,
  onTestInXray,
  onAskInChat,
}: KnowledgeStarterChipsBarProps) {
  const { t } = useTranslation()
  if (!questions || questions.length === 0) return null

  return (
    <div
      data-testid="kb-starter-chips-bar"
      className="flex flex-wrap items-center gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-4 py-2"
    >
      <span className="inline-flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-text-muted)]">
        <Sparkles className="h-3 w-3 text-[var(--ai4j-accent)]" />
        <span>{t("knowledgeV3.welcome.starterHeading")}</span>
      </span>
      <div className="flex flex-wrap items-center gap-1.5">
        {questions.slice(0, 4).map((q, idx) => (
          <div
            key={`${idx}-${q}`}
            className="inline-flex items-center overflow-hidden rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[11.5px]"
          >
            <button
              type="button"
              data-testid="kb-starter-chip"
              data-starter-index={idx}
              onClick={() => (onTestInXray ? onTestInXray(q) : onAskInChat?.(q))}
              className="inline-flex items-center gap-1 px-2.5 py-1 text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent)] cursor-pointer"
              title={t("knowledgeV3.welcome.testInXrayBtn")}
            >
              <Search className="h-3 w-3 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="max-w-[260px] truncate">{q}</span>
            </button>
            {onAskInChat && (
              <button
                type="button"
                aria-label={t("knowledgeV3.welcome.askInChatBtn")}
                title={t("knowledgeV3.welcome.askInChatBtn")}
                onClick={() => onAskInChat(q)}
                className="border-l border-[var(--ai4j-border-subtle)] px-2 py-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent)] cursor-pointer"
              >
                <MessageSquare className="h-3 w-3" />
              </button>
            )}
          </div>
        ))}
      </div>
    </div>
  )
}
