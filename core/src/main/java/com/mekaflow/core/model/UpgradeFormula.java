package com.mekaflow.core.model;

import java.util.Map;

/**
 * Evaluates effective ticks, throughput, FE/t, and secondary input scaling from a ProcessSpec,
 * upgrade counts, and selected machine tier.
 */
@FunctionalInterface
public interface UpgradeFormula {
    ProcessMetrics evaluate(ProcessSpec spec, Map<String, Integer> upgradeCounts, MachineTier tier);
}
