package com.mekaflow.core.graph;

import com.mekaflow.core.math.BigRational;

public enum CalculationMode {
    BATCH(BigRational.ONE),
    THROUGHPUT_PER_SECOND(BigRational.of(20)),
    THROUGHPUT_PER_MINUTE(BigRational.of(1200));

    private final BigRational windowTicks;

    CalculationMode(BigRational windowTicks) {
        this.windowTicks = windowTicks;
    }

    public boolean isThroughput() {
        return this != BATCH;
    }

    public BigRational windowTicks() {
        return windowTicks;
    }
}
