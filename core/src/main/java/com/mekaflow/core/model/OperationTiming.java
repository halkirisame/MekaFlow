package com.mekaflow.core.model;

/**
 * How speed upgrades turn into operations in {@link UpgradeFormulas#exponentialMekanism}.
 */
public enum OperationTiming {
    /**
     * A Mekanism machine with a processing time: speed shortens the time, which is cut to whole ticks with at least
     * one tick, so a machine finishes at most one operation per tick ({@code MekanismUtils.getTicks}).
     */
    WHOLE_TICKS,
    /**
     * Mekanism 10.7: as {@link #WHOLE_TICKS}, but when the time falls below one tick the machine runs
     * {@code (int) (1 / ticks)} operations a tick, each drawing energy ({@code MekanismUtils.getOperationsPerTick}).
     */
    WHOLE_TICKS_REPEATING,
    /**
     * A Mekanism machine that works every tick (chemical infuser, washer, electrolytic separator, isotopic
     * centrifuge, pigment mixer, rotary condensentrator): each tick it runs {@code 2^speed} operations and draws
     * energy for each of them.
     */
    DOUBLING_PER_SPEED,
    /**
     * Fractional time, and below one tick several operations per tick. Kept for machines whose source is not
     * checked (Astral Mekanism).
     */
    FRACTIONAL
}
