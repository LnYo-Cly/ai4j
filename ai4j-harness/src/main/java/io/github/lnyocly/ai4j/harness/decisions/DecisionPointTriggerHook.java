package io.github.lnyocly.ai4j.harness.decisions;

/**
 * Lifecycle hook points where declarative Advisory Decision Points may evaluate
 * read-only recommendations strictly after authoritative settlement.
 */
public enum DecisionPointTriggerHook {
    POST_SETTLEMENT,
    POST_SUBMISSION,
    POST_COMPLETION
}
