package io.github.lnyocly.ai4j.harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Pluggable summarizer turning terminal {@link WorkRecord} or {@link TaskRecord}
 * entities plus their associated {@link DecisionRecord}s and {@link EvidenceRecord}s
 * into a concise, verifiable {@link FactRecord} statement.
 *
 * <p>The default implementation {@link #DETERMINISTIC} is 100% offline and deterministic.</p>
 */
public interface DistillationSummarizer {

    /** Pure offline, deterministic template summarizer. */
    DistillationSummarizer DETERMINISTIC = new DeterministicDistillationSummarizer();

    String summarizeWork(WorkRecord work,
                         List<TaskRecord> tasks,
                         List<DecisionRecord> decisions,
                         List<EvidenceRecord> evidence);

    String summarizeTask(TaskRecord task,
                         List<DecisionRecord> decisions,
                         List<EvidenceRecord> evidence);

    /** Deterministic offline summarizer producing stable, high-density domain summaries. */
    final class DeterministicDistillationSummarizer implements DistillationSummarizer {

        @Override
        public String summarizeWork(WorkRecord work,
                                    List<TaskRecord> tasks,
                                    List<DecisionRecord> decisions,
                                    List<EvidenceRecord> evidence) {
            StringBuilder sb = new StringBuilder();
            sb.append("[DISTILLED WORK] ")
                    .append(safe(work.getWorkId()))
                    .append(" (")
                    .append(work.getStatus() == null ? "TERMINAL" : work.getStatus().name())
                    .append("): ")
                    .append(truncate(safe(work.getTitle()), 160));
            String goal = HarnessSupport.trimToNull(work.getGoal());
            if (goal != null) {
                sb.append(" | goal=").append(truncate(goal, 220));
            }
            if (tasks != null && !tasks.isEmpty()) {
                List<TaskRecord> sorted = new ArrayList<TaskRecord>(tasks);
                Collections.sort(sorted, new Comparator<TaskRecord>() {
                    @Override
                    public int compare(TaskRecord a, TaskRecord b) {
                        return safe(a.getTaskId()).compareTo(safe(b.getTaskId()));
                    }
                });
                sb.append(" | tasks=[");
                int limit = Math.min(sorted.size(), 10);
                for (int i = 0; i < limit; i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    TaskRecord t = sorted.get(i);
                    sb.append(safe(t.getTaskId())).append(":")
                            .append(t.getStatus() == null ? "UNKNOWN" : t.getStatus().name());
                }
                if (sorted.size() > limit) {
                    sb.append(", +").append(sorted.size() - limit).append(" more");
                }
                sb.append("]");
            }
            appendDecisions(sb, decisions);
            appendEvidence(sb, evidence);
            return sb.toString();
        }

        @Override
        public String summarizeTask(TaskRecord task,
                                    List<DecisionRecord> decisions,
                                    List<EvidenceRecord> evidence) {
            StringBuilder sb = new StringBuilder();
            sb.append("[DISTILLED TASK] ")
                    .append(safe(task.getTaskId()))
                    .append(" (")
                    .append(task.getStatus() == null ? "TERMINAL" : task.getStatus().name())
                    .append("): ")
                    .append(truncate(safe(task.getTitle()), 160));
            String workId = HarnessSupport.trimToNull(task.getWorkId());
            if (workId != null) {
                sb.append(" | work=").append(workId);
            }
            String goal = HarnessSupport.trimToNull(task.getGoal());
            if (goal != null) {
                sb.append(" | goal=").append(truncate(goal, 220));
            }
            appendDecisions(sb, decisions);
            appendEvidence(sb, evidence);
            return sb.toString();
        }

        private static void appendDecisions(StringBuilder sb, List<DecisionRecord> decisions) {
            if (decisions == null || decisions.isEmpty()) {
                return;
            }
            List<DecisionRecord> sorted = new ArrayList<DecisionRecord>(decisions);
            Collections.sort(sorted, new Comparator<DecisionRecord>() {
                @Override
                public int compare(DecisionRecord a, DecisionRecord b) {
                    return safe(a.getDecisionId()).compareTo(safe(b.getDecisionId()));
                }
            });
            sb.append(" | decisions=[");
            int limit = Math.min(sorted.size(), 6);
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    sb.append("; ");
                }
                DecisionRecord d = sorted.get(i);
                sb.append(safe(d.getDecisionId()));
                String chosen = HarnessSupport.trimToNull(d.getChosenOption());
                if (chosen != null) {
                    sb.append("=").append(truncate(chosen, 80));
                }
            }
            if (sorted.size() > limit) {
                sb.append("; +").append(sorted.size() - limit).append(" more");
            }
            sb.append("]");
        }

        private static void appendEvidence(StringBuilder sb, List<EvidenceRecord> evidence) {
            if (evidence == null || evidence.isEmpty()) {
                return;
            }
            List<EvidenceRecord> sorted = new ArrayList<EvidenceRecord>(evidence);
            Collections.sort(sorted, new Comparator<EvidenceRecord>() {
                @Override
                public int compare(EvidenceRecord a, EvidenceRecord b) {
                    return safe(a.getEvidenceId()).compareTo(safe(b.getEvidenceId()));
                }
            });
            sb.append(" | evidence=[");
            int limit = Math.min(sorted.size(), 6);
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    sb.append("; ");
                }
                EvidenceRecord e = sorted.get(i);
                sb.append(safe(e.getEvidenceId()));
                String summary = HarnessSupport.trimToNull(e.getSummary());
                if (summary != null) {
                    sb.append(":").append(truncate(summary, 80));
                }
            }
            if (sorted.size() > limit) {
                sb.append("; +").append(sorted.size() - limit).append(" more");
            }
            sb.append("]");
        }

        private static String safe(String value) {
            return value == null ? "" : value.trim();
        }

        private static String truncate(String value, int maxLen) {
            if (value == null || value.length() <= maxLen) {
                return value == null ? "" : value;
            }
            return value.substring(0, Math.max(0, maxLen - 3)) + "...";
        }
    }
}
