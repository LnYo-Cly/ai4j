package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import java.util.function.Supplier;

/**
 * Functional SPI for resolving a dynamic per-request server-side ACL/tenant {@link FilterExpression}
 * (for example from {@code SecurityContextHolder} or a {@code ThreadLocal} tenant context) without
 * fighting Spring generic type erasure on {@link Supplier}{@code <FilterExpression>}.
 */
@FunctionalInterface
public interface RagFilterExpressionResolver extends Supplier<FilterExpression> {

    /**
     * Resolves the server-side {@link FilterExpression} for the active request/context,
     * or {@code null} when no filter applies.
     */
    FilterExpression resolve();

    @Override
    default FilterExpression get() {
        return resolve();
    }
}
