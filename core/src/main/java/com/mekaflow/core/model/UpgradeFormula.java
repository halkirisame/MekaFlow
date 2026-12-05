package com.mekaflow.core.model;

import java.util.Map;
import java.util.Objects;

/**
 * Evaluates effective ticks, throughput, FE/t, and secondary input scaling from a ProcessSpec,
 * upgrade counts, and selected machine tier. A formula carries its own name ({@link #id()}), so the name
 * cannot drift from what it computes; give one with {@link #named(String, UpgradeFormula)}.
 */
@FunctionalInterface
public interface UpgradeFormula {
    ProcessMetrics evaluate(ProcessSpec spec, Map<String, Integer> upgradeCounts, MachineTier tier);

    /** The formula's name, written to recipe dumps. An unnamed formula is {@code "unnamed"}. */
    default String id() {
        return "unnamed";
    }

    /** {@code body} under the name {@code id}; renaming a named formula names its body afresh. */
    static UpgradeFormula named(String id, UpgradeFormula body) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(body, "body");
        UpgradeFormula inner = body instanceof Named named ? named.body() : body;
        return new Named(id, inner);
    }

    record Named(String id, UpgradeFormula body) implements UpgradeFormula {
        @Override
        public ProcessMetrics evaluate(ProcessSpec spec, Map<String, Integer> upgradeCounts, MachineTier tier) {
            return body.evaluate(spec, upgradeCounts, tier);
        }
    }
}
