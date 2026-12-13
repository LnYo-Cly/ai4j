package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Unit tests verifying D19 direct-execution default, the three explicit in-stream confirmation
 * boundaries, D20 zero-jargon compliance, and D22 exclusion of cost/budget prompt guidance in
 * {@link UnifiedChatHarnessPolicy}.
 */
public class UnifiedChatHarnessPolicyTest {

    private static final Pattern FORBIDDEN_CEO_TOKEN = Pattern.compile("\\bceo\\b", Pattern.CASE_INSENSITIVE);
    private static final List<String> FORBIDDEN_TERMS = Arrays.asList(
            "\u8d3e\u7ef4\u65af",
            "\u53f0\u8d26",
            "budget",
            "cost",
            "price",
            "spending cap",
            "\u8d39\u7528",
            "\u9884\u7b97"
    );

    @Test
    public void ordinaryLowAndMediumRiskTasksDefaultToDirectExecution() {
        List<String> modes = Arrays.asList("standard", "build", "harness", "creator", "ptc", "minimal");
        List<UnifiedChatHarnessPolicy.RiskLevel> lowMediumRisks = Arrays.asList(
                null,
                UnifiedChatHarnessPolicy.RiskLevel.LOW,
                UnifiedChatHarnessPolicy.RiskLevel.MEDIUM
        );

        for (String mode : modes) {
            for (UnifiedChatHarnessPolicy.RiskLevel risk : lowMediumRisks) {
                UnifiedChatHarnessPolicy.ExecutionPolicyDecision decision =
                        UnifiedChatHarnessPolicy.evaluateExecutionBoundary(mode, false, risk, false, null);
                Assert.assertTrue("Expected direct execution for mode=" + mode + ", risk=" + risk,
                        decision.isDirectExecution());
                Assert.assertFalse("Expected no blocking pre-confirmation for mode=" + mode + ", risk=" + risk,
                        decision.shouldPauseForConfirmation());
                Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.DIRECT_EXECUTION,
                        decision.getBoundary());
                Assert.assertNull(decision.getHighRiskCategory());
                Assert.assertNull(decision.getConfirmationTool());
                Assert.assertNotNull(decision.getReason());
            }
        }

        UnifiedChatHarnessPolicy.ExecutionPolicyDecision shortOverload =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(false, false, null);
        Assert.assertTrue(shortOverload.isDirectExecution());
        Assert.assertFalse(shortOverload.shouldPauseForConfirmation());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.DIRECT_EXECUTION, shortOverload.getBoundary());
    }

    @Test
    public void boundaryA_ambiguousRequirementsOrMajorTradeoffsPauseInStream() {
        UnifiedChatHarnessPolicy.ExecutionPolicyDecision lowRiskAmbiguous =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        UnifiedChatHarnessPolicy.RiskLevel.LOW, false, true, null);
        Assert.assertTrue(lowRiskAmbiguous.shouldPauseForConfirmation());
        Assert.assertFalse(lowRiskAmbiguous.isDirectExecution());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.AMBIGUOUS_OR_MAJOR_TRADEOFF,
                lowRiskAmbiguous.getBoundary());
        Assert.assertEquals(TuiHostTools.TOOL_ASK_USER, lowRiskAmbiguous.getConfirmationTool());
        Assert.assertNull(lowRiskAmbiguous.getHighRiskCategory());

        UnifiedChatHarnessPolicy.ExecutionPolicyDecision mediumRiskTradeoff =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "standard", false, UnifiedChatHarnessPolicy.RiskLevel.MEDIUM, true, null);
        Assert.assertTrue(mediumRiskTradeoff.shouldPauseForConfirmation());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.AMBIGUOUS_OR_MAJOR_TRADEOFF,
                mediumRiskTradeoff.getBoundary());
        Assert.assertEquals(TuiHostTools.TOOL_ASK_USER, mediumRiskTradeoff.getConfirmationTool());
    }

    @Test
    public void boundaryB_highRiskCategoriesPauseInStreamWithoutCostBudgetCaps() {
        UnifiedChatHarnessPolicy.HighRiskCategory[] categories = UnifiedChatHarnessPolicy.HighRiskCategory.values();
        Assert.assertEquals("D19(b) defines exactly 4 non-cost high-risk categories", 4, categories.length);

        for (UnifiedChatHarnessPolicy.HighRiskCategory category : categories) {
            // Verify D22: no cost/budget cap category exists
            String combined = (category.name() + " " + category.getDescription()).toLowerCase(Locale.ROOT);
            Assert.assertFalse("Unexpected cost/budget term in " + combined,
                    combined.contains("budget") || combined.contains("cost") || combined.contains("price"));

            // Even if caller passes RiskLevel.LOW, an explicit HighRiskCategory must pause
            UnifiedChatHarnessPolicy.ExecutionPolicyDecision decision =
                    UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                            UnifiedChatHarnessPolicy.RiskLevel.LOW, false, false, category);
            Assert.assertTrue("Expected pause for " + category, decision.shouldPauseForConfirmation());
            Assert.assertFalse(decision.isDirectExecution());
            Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.HIGH_RISK_BOUNDARY,
                    decision.getBoundary());
            Assert.assertEquals(category, decision.getHighRiskCategory());
            Assert.assertEquals(TuiHostTools.TOOL_ASK_USER, decision.getConfirmationTool());
            Assert.assertTrue(decision.getReason().contains(category.getDescription()));
        }

        // Uncategorized HIGH risk still pauses at HIGH_RISK_BOUNDARY
        UnifiedChatHarnessPolicy.ExecutionPolicyDecision genericHigh =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        UnifiedChatHarnessPolicy.RiskLevel.HIGH, false, false, null);
        Assert.assertTrue(genericHigh.shouldPauseForConfirmation());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.HIGH_RISK_BOUNDARY, genericHigh.getBoundary());
        Assert.assertEquals(TuiHostTools.TOOL_ASK_USER, genericHigh.getConfirmationTool());
    }

    @Test
    public void boundaryC_explicitPlanModePausesInStreamWithExitPlanMode() {
        UnifiedChatHarnessPolicy.ExecutionPolicyDecision explicitPlan =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "standard", true, UnifiedChatHarnessPolicy.RiskLevel.LOW, false, null);
        Assert.assertTrue(explicitPlan.shouldPauseForConfirmation());
        Assert.assertFalse(explicitPlan.isDirectExecution());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.PLAN_MODE, explicitPlan.getBoundary());
        Assert.assertEquals(TuiHostTools.TOOL_EXIT_PLAN_MODE, explicitPlan.getConfirmationTool());

        // Legacy "plan" mode alias also triggers Plan Mode boundary
        Assert.assertTrue(UnifiedChatHarnessPolicy.isPlanMode("plan", false));
        Assert.assertTrue(UnifiedChatHarnessPolicy.isPlanMode("PLAN", false));
        Assert.assertFalse(UnifiedChatHarnessPolicy.isPlanMode("standard", false));

        UnifiedChatHarnessPolicy.ExecutionPolicyDecision legacyPlanMode =
                UnifiedChatHarnessPolicy.evaluateExecutionBoundary(
                        "plan", false, UnifiedChatHarnessPolicy.RiskLevel.MEDIUM, false, null);
        Assert.assertTrue(legacyPlanMode.shouldPauseForConfirmation());
        Assert.assertEquals(UnifiedChatHarnessPolicy.ExecutionBoundary.PLAN_MODE, legacyPlanMode.getBoundary());
        Assert.assertEquals(TuiHostTools.TOOL_EXIT_PLAN_MODE, legacyPlanMode.getConfirmationTool());
    }

    @Test
    public void systemPromptEncodesD19WithoutForbiddenJargonOrCostBudgetGuidance() {
        List<String> modes = Arrays.asList("standard", "build", "plan", "harness", "creator", "ptc", "minimal");
        boolean[] flags = new boolean[]{false, true};

        for (String mode : modes) {
            for (boolean planModeActive : flags) {
                for (boolean harnessExpanded : flags) {
                    String prompt = UnifiedChatHarnessPolicy.buildModeSystemPromptAddon(
                            mode, planModeActive, harnessExpanded);
                    Assert.assertNotNull(prompt);
                    Assert.assertTrue("Missing D19 XML section for mode=" + mode,
                            prompt.contains("<execution_boundary_policy>")
                                    && prompt.contains("</execution_boundary_policy>"));
                    Assert.assertTrue("Missing direct execution default for mode=" + mode,
                            prompt.contains("Default Direct Execution"));
                    Assert.assertTrue("Missing boundary (a) for mode=" + mode,
                            prompt.contains("Ambiguous requirements or major architectural trade-offs"));
                    Assert.assertTrue("Missing boundary (b) external public API changes for mode=" + mode,
                            prompt.contains("external public API changes"));
                    Assert.assertTrue("Missing boundary (b) destructive data operations for mode=" + mode,
                            prompt.contains("destructive data operations"));
                    Assert.assertTrue("Missing boundary (b) merging to main or release for mode=" + mode,
                            prompt.contains("merging to main or release"));
                    Assert.assertTrue("Missing boundary (b) large cross-module refactors for mode=" + mode,
                            prompt.contains("large cross-module refactors"));
                    Assert.assertTrue("Missing boundary (c) explicit Plan Mode for mode=" + mode,
                            prompt.contains("planMode == true"));

                    Assert.assertEquals("plan_mode_overlay presence must match planModeActive",
                            planModeActive, prompt.contains("<plan_mode_overlay>"));

                    // D20 & D22: zero forbidden UI jargon or cost/budget prompt guidance
                    Assert.assertFalse("Forbidden CEO jargon detected in mode=" + mode + ":\n" + prompt,
                            FORBIDDEN_CEO_TOKEN.matcher(prompt).find());
                    String lower = prompt.toLowerCase(Locale.ROOT);
                    for (String forbidden : FORBIDDEN_TERMS) {
                        Assert.assertFalse(
                                "Forbidden term '" + forbidden + "' detected in mode=" + mode + ":\n" + prompt,
                                lower.contains(forbidden.toLowerCase(Locale.ROOT)));
                    }

                    // D10: product prompts must never instruct fallback to external ha CLI
                    Assert.assertFalse("Unexpected external ha CLI instruction in mode=" + mode + ":\n" + prompt,
                            lower.contains("ha capabilities")
                                    || lower.contains("external `ha`")
                                    || lower.contains("ha cli"));
                }
            }
        }

        String harnessPrompt = UnifiedChatHarnessPolicy.buildModeSystemPromptAddon("harness", false, true);
        Assert.assertTrue("HARNESS mode must instruct built-in native harness_* tools",
                harnessPrompt.contains("built-in native `harness_*` tools"));
    }
}
