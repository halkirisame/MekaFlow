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

    public static ProcessMetrics instant(BigRational fePerOperation) {
        return new ProcessMetrics(
                BigRational.ONE,
                BigRational.ONE,
                BigRational.ONE,
                fePerOperation,
                fePerOperation,
                BigRational.ONE
        );
    }
}
