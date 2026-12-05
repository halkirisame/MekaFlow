package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.Objects;

/**
 * Evaluated processing metrics for a single machine instance after applying tier & upgrades.
 */
public record ProcessMetrics(
        BigRational ticksPerBatch,
        BigRational operationsPerBatch,
        BigRational operationsPerTick,
        BigRational fePerTick,
        BigRational fePerOperation,
        BigRational secondaryInputMultiplier
) {
    public ProcessMetrics {
        Objects.requireNonNull(ticksPerBatch, "ticksPerBatch");
        Objects.requireNonNull(operationsPerBatch, "operationsPerBatch");
        Objects.requireNonNull(operationsPerTick, "operationsPerTick");
        Objects.requireNonNull(fePerTick, "fePerTick");
        Objects.requireNonNull(fePerOperation, "fePerOperation");
        Objects.requireNonNull(secondaryInputMultiplier, "secondaryInputMultiplier");
    }

    /**
     * An instant process ({@link ProcessSpec#instant()}): no time, no energy, one operation at a time.
     * Operations per tick is zero, as no time bounds them, so throughput needs no machine for it.
     */
    public static ProcessMetrics instant() {
        return new ProcessMetrics(
                BigRational.ZERO,
                BigRational.ONE,
                BigRational.ZERO,
                BigRational.ZERO,
                BigRational.ZERO,
                BigRational.ONE
        );
    }
}
