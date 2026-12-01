package io.github.lnyocly.ai4j.coding;

import io.github.lnyocly.ai4j.coding.process.BashProcessStatus;
import io.github.lnyocly.ai4j.coding.process.StoredProcessSnapshot;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CodingSessionCheckpointFormatterTest {

    @Test
    public void shouldIgnoreLeadingProseBeforeMarkdownSections() {
        String summary = "Please let me know how you would like to proceed!\n"
                + "\n"
                + "## Goal\n"
                + "Fix auto compact.\n"
                + "## Constraints & Preferences\n"
                + "- Preserve session state.\n"
                + "## Progress\n"
                + "### Done\n"
                + "- [x] Reproduced the issue.\n"
                + "### In Progress\n"
                + "- [ ] Patch the parser.\n"
                + "### Blocked\n"
                + "- (none)\n";

        CodingSessionCheckpoint checkpoint = CodingSessionCheckpointFormatter.parse(summary);

        assertEquals("Fix auto compact.", checkpoint.getGoal());
        assertTrue(checkpoint.getConstraints().contains("Preserve session state."));
        assertTrue(checkpoint.getDoneItems().contains("Reproduced the issue."));
        assertTrue(checkpoint.getInProgressItems().contains("Patch the parser."));
        String rendered = CodingSessionCheckpointFormatter.render(checkpoint);
        assertTrue(rendered.contains("## Goal"));
        assertTrue(rendered.contains("Fix auto compact."));
    }

    @Test
    public void shouldParseStructuredJsonCheckpoint() {
        String summary = "{\n"
                + "  \"goal\": \"Resume the coding task.\",\n"
                + "  \"constraints\": [\"Keep exact file paths.\"],\n"
                + "  \"progress\": {\n"
                + "    \"done\": [\"Updated CodingSession.java.\"],\n"
                + "    \"inProgress\": [\"Finish CodingSessionCompactor.java.\"],\n"
                + "    \"blocked\": [\"Need compile validation.\"]\n"
                + "  },\n"
                + "  \"keyDecisions\": [\"Use CodingSessionCheckpoint as the canonical state.\"],\n"
                + "  \"nextSteps\": [\"Run mvn -pl ai4j-coding -am -DskipTests compile.\"],\n"
                + "  \"criticalContext\": [\"Markdown parsing remains compatibility-only.\"]\n"
                + "}";

        CodingSessionCheckpoint checkpoint = CodingSessionCheckpointFormatter.parse(summary);

        assertEquals("Resume the coding task.", checkpoint.getGoal());
        assertTrue(checkpoint.getConstraints().contains("Keep exact file paths."));
        assertTrue(checkpoint.getDoneItems().contains("Updated CodingSession.java."));
        assertTrue(checkpoint.getInProgressItems().contains("Finish CodingSessionCompactor.java."));
        assertTrue(checkpoint.getBlockedItems().contains("Need compile validation."));
        assertTrue(checkpoint.getKeyDecisions().contains("Use CodingSessionCheckpoint as the canonical state."));
        assertTrue(checkpoint.getNextSteps().contains("Run mvn -pl ai4j-coding -am -DskipTests compile."));
        assertTrue(checkpoint.getCriticalContext().contains("Markdown parsing remains compatibility-only."));
    }

    @Test
    public void shouldStripAnalysisAndParseNineSectionMarkdownLosslessly() {
        String rawOutput = "<analysis>\n"
                + "Chronological scratchpad: user asked to upgrade compaction.\n"
                + "Internal draft note that must never leak into saved summary.\n"
                + "</analysis>\n"
                + "<summary>\n"
                + "## 1. Primary Request and Intent\n"
                + "Upgrade compaction to Forked-Prefix and 9-section Markdown.\n"
                + "- Keep Java 8 compatibility strictly.\n\n"
                + "## 2. Key Technical Concepts\n"
                + "- Prompt prefix KV cache reuse via identical systemPrompt and tools.\n\n"
                + "## 3. Files and Code Sections\n"
                + "- `ai4j-coding/.../CodingSessionCompactor.java`: added `FORKED_COMPACT_MARKER`.\n"
                + "```java\n"
                + "public Map<String, Object> sample() { return Collections.emptyMap(); }\n"
                + "```\n\n"
                + "## 4. Errors and Fixes\n"
                + "- Fixed JSON brace false positive inside Markdown code fences.\n\n"
                + "## 5. Problem Solving\n"
                + "- Verified L1 micro-compaction runs before L2 full compaction.\n\n"
                + "## 6. All User Messages\n"
                + "- \"Upgrade compaction to Forked-Prefix without restarting port 5515.\"\n\n"
                + "## 7. Pending Tasks\n"
                + "- Wire `forkedPrefix` badge in `ai4j-desktop`.\n\n"
                + "## 8. Current Work\n"
                + "- Implementing parser tests for 9-section summaries.\n\n"
                + "## 9. Optional Next Step\n"
                + "- Run Maven tests on `ai4j-coding,ai4j-cli`.\n"
                + "</summary>";

        String extracted = CodingSessionCheckpointFormatter.stripAnalysisAndExtractSummary(rawOutput);
        assertFalse(extracted.contains("Internal draft note"));
        assertTrue(extracted.contains("## 1. Primary Request and Intent"));
        assertTrue(extracted.contains("## 6. All User Messages"));

        CodingSessionCheckpoint checkpoint = CodingSessionCheckpointFormatter.create(
                rawOutput,
                Collections.singletonList(StoredProcessSnapshot.builder()
                        .processId("proc_1")
                        .command("mvn test")
                        .workingDirectory("/workspace")
                        .status(BashProcessStatus.RUNNING)
                        .controlAvailable(true)
                        .build()),
                12,
                false
        );

        assertEquals("Upgrade compaction to Forked-Prefix and 9-section Markdown.", checkpoint.getGoal());
        assertNotNull(checkpoint.getMarkdownSummary());
        assertFalse(checkpoint.getMarkdownSummary().contains("Internal draft note"));
        assertTrue(checkpoint.getConstraints().contains("Keep Java 8 compatibility strictly."));
        assertTrue(checkpoint.getConstraints().contains("\"Upgrade compaction to Forked-Prefix without restarting port 5515.\""));
        assertTrue(checkpoint.getCriticalContext().contains("\"Upgrade compaction to Forked-Prefix without restarting port 5515.\""));
        assertTrue(checkpoint.getCriticalContext().contains("`ai4j-coding/.../CodingSessionCompactor.java`: added `FORKED_COMPACT_MARKER`."));
        assertTrue(checkpoint.getKeyDecisions().contains("Prompt prefix KV cache reuse via identical systemPrompt and tools."));
        assertTrue(checkpoint.getDoneItems().contains("Verified L1 micro-compaction runs before L2 full compaction."));
        assertTrue(checkpoint.getInProgressItems().contains("Implementing parser tests for 9-section summaries."));
        assertTrue(checkpoint.getNextSteps().contains("Run Maven tests on `ai4j-coding,ai4j-cli`."));

        String rendered = CodingSessionCheckpointFormatter.render(checkpoint);
        assertTrue(rendered.contains("## 6. All User Messages"));
        assertTrue(rendered.contains("Upgrade compaction to Forked-Prefix without restarting port 5515."));
        assertTrue(rendered.contains("## 9. Optional Next Step"));
        assertTrue(rendered.contains("## Process Snapshots"));
        assertTrue(rendered.contains("proc_1"));
        assertFalse(rendered.contains("Internal draft note"));
    }

    @Test
    public void shouldHandleUnclosedAnalysisAndUnclosedSummaryGracefully() {
        String partial = "<analysis>unclosed scratchpad thought\n"
                + "<summary>\n"
                + "## 1. Primary Request and Intent\n"
                + "Recover cleanly from truncated output.\n"
                + "## 6. All User Messages\n"
                + "- \"Please fix the crash.\"";

        String extracted = CodingSessionCheckpointFormatter.stripAnalysisAndExtractSummary(partial);
        assertFalse(extracted.contains("unclosed scratchpad"));
        assertTrue(extracted.startsWith("## 1. Primary Request and Intent"));

        CodingSessionCheckpoint parsed = CodingSessionCheckpointFormatter.parse(partial);
        assertEquals("Recover cleanly from truncated output.", parsed.getGoal());
        assertNotNull(parsed.getMarkdownSummary());
        assertTrue(parsed.getCriticalContext().contains("\"Please fix the crash.\""));
    }
}
