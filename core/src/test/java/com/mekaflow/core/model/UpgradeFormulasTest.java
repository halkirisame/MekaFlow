package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UpgradeFormulasTest {

    private static final String SPEED = UpgradeType.MEKANISM_SPEED.id();
    private static final String GAS = UpgradeType.MEKANISM_GAS.id();

    private static ProcessMetrics evaluate(double multiplier, boolean gasUpgrade, OperationTiming timing,
                                           long baseTicks, long baseFe, Map<String, Integer> upgrades) {
        ProcessSpec spec = ProcessSpec.simple(BigRational.of(baseTicks), BigRational.of(baseFe),
                AccuracyLevel.CONFIG_DERIVED);
        return UpgradeFormulas.exponentialMekanism(multiplier, 8, 8, 8, gasUpgrade, false, false, timing)
                .evaluate(spec, upgrades, MachineTier.NORMAL);
    }

    private static final String EMP_SPEED = UpgradeType.EMPOWERED_SPEED.id();
    private static final String EMP_ENERGY = UpgradeType.EMPOWERED_ENERGY.id();

    private static ProcessMetrics empowered(OperationTiming timing, long baseTicks, long baseFe,
                                            Map<String, Integer> upgrades) {
        ProcessSpec spec = ProcessSpec.simple(BigRational.of(baseTicks), BigRational.of(baseFe),
                AccuracyLevel.CONFIG_DERIVED);
        return UpgradeFormulas.exponentialMekanism(10.0d, 8, 8, 8, false, false, false, timing, 20.0d)
                .evaluate(spec, upgrades, MachineTier.NORMAL);
    }

    @Test
    void empoweredSpeedShortensATimedMachineOnlyOnceSpeedIsFull() {
        // 200 * 10^-1 = 20 ticks, then * 20^(-8/8) = 1 tick
        assertEquals(BigRational.ONE,
                empowered(OperationTiming.WHOLE_TICKS, 200, 50, Map.of(SPEED, 8, EMP_SPEED, 8)).ticksPerBatch());
        // 20 * 20^(-4/8) = 4.47 -> 4 ticks
        assertEquals(BigRational.of(4),
                empowered(OperationTiming.WHOLE_TICKS, 200, 50, Map.of(SPEED, 8, EMP_SPEED, 4)).ticksPerBatch());
        // Speed 7 of 8: empowered upgrades do nothing, 200 * 10^(-7/8) = 26.7 -> 26
        assertEquals(BigRational.of(26),
                empowered(OperationTiming.WHOLE_TICKS, 200, 50, Map.of(SPEED, 7, EMP_SPEED, 8)).ticksPerBatch());
    }

    @Test
    void empoweredSpeedAddsOperationsToAnEveryTickMachine() {
        // 2^8 + 2 * 2^8 = 768; with none installed still 2^8 + 2 * 2^0 = 258
        assertEquals(BigRational.of(768), empowered(OperationTiming.DOUBLING_PER_SPEED, 1, 100,
                Map.of(SPEED, 8, EMP_SPEED, 8)).operationsPerTick());
        assertEquals(BigRational.of(258), empowered(OperationTiming.DOUBLING_PER_SPEED, 1, 100,
                Map.of(SPEED, 8)).operationsPerTick());
    }

    @Test
    void empoweredEnergyScalesTheEnergyPerOperation() {
        // 100 * 10^2 * 20^((2*8 - 0)/8) = 4,000,000; with 8 empowered energy 20^((16 - 8)/8) instead
        assertEquals(BigRational.of(4_000_000), empowered(OperationTiming.DOUBLING_PER_SPEED, 1, 100,
                Map.of(SPEED, 8, EMP_SPEED, 8)).fePerOperation());
        assertEquals(BigRational.of(200_000), empowered(OperationTiming.DOUBLING_PER_SPEED, 1, 100,
                Map.of(SPEED, 8, EMP_SPEED, 8, EMP_ENERGY, 8)).fePerOperation());
    }

    @Test
    void addOnFactoryRunsItsSlotsTimesTwoToTheStack() {
        ProcessSpec spec = ProcessSpec.simple(BigRational.of(200), BigRational.of(50), AccuracyLevel.CONFIG_DERIVED);
        ProcessMetrics m = UpgradeFormulas.exponentialMekanism(10.0d, 8, 8, 8, false, true, false,
                        OperationTiming.WHOLE_TICKS)
                .evaluate(spec, Map.of(SPEED, 8, UpgradeType.AME_STACK.id(), 3), MachineTier.EXTRAS_INFINITE);
        // 17 slots * 2^3 operations each, every 20 ticks; each operation still draws 50 * 10^2 FE a tick
        assertEquals(BigRational.of(17 * 8), m.operationsPerBatch());
        assertEquals(BigRational.of(20), m.ticksPerBatch());
        assertEquals(BigRational.of(50L * 100 * 17 * 8), m.fePerTick());
    }

    @Test
    void timedMachineCutsItsTimeToWholeTicks() {
        // 200 * 10^(-4/8) = 63.25 ticks, which the machine runs as 63
        ProcessMetrics m = evaluate(10.0d, false, OperationTiming.WHOLE_TICKS, 200, 50, Map.of(SPEED, 4));
        assertEquals(BigRational.of(63), m.ticksPerBatch());
        assertEquals(BigRational.of(1, 63), m.operationsPerTick());
    }

    @Test
    void timedMachineFinishesAtMostOneOperationPerTick() {
        // 200 * 1000^(-1) = 0.2 ticks: still one tick and one operation, not five per tick
        ProcessMetrics m = evaluate(1000.0d, false, OperationTiming.WHOLE_TICKS, 200, 50, Map.of(SPEED, 8));
        assertEquals(BigRational.ONE, m.ticksPerBatch());
        assertEquals(BigRational.ONE, m.operationsPerTick());
    }

    @Test
    void mekanism107RepeatsOperationsBelowOneTick() {
        // 200 * 1000^(-1) = 0.2 ticks: (int) (1 / 0.2) = 5 operations a tick, each drawing energy
        ProcessMetrics m = evaluate(1000.0d, false, OperationTiming.WHOLE_TICKS_REPEATING, 200, 50, Map.of(SPEED, 8));
        assertEquals(BigRational.ONE, m.ticksPerBatch());
        assertEquals(BigRational.of(5), m.operationsPerTick());
        assertEquals(BigRational.of(50L * 1000 * 1000 * 5), m.fePerTick());

        ProcessMetrics slow = evaluate(10.0d, false, OperationTiming.WHOLE_TICKS_REPEATING, 200, 50, Map.of(SPEED, 4));
        assertEquals(BigRational.of(1, 63), slow.operationsPerTick());
    }

    @Test
    void gasPerOperationFollowsTheWholeTicks() {
        // Per tick 10^(2*4/8 - 0) = 10x the base usage, over 63 of the 200 base ticks
        ProcessMetrics m = evaluate(10.0d, true, OperationTiming.WHOLE_TICKS, 200, 50, Map.of(SPEED, 4));
        assertEquals(BigRational.of(63, 20), m.secondaryInputMultiplier());
        ProcessMetrics full = evaluate(10.0d, true, OperationTiming.WHOLE_TICKS, 200, 50, Map.of(SPEED, 8, GAS, 8));
        assertEquals(BigRational.of(20 * 10, 200), full.secondaryInputMultiplier());
    }

    @Test
    void everyTickMachineDoublesOperationsPerSpeedUpgrade() {
        ProcessMetrics none = evaluate(10.0d, false, OperationTiming.DOUBLING_PER_SPEED, 1, 100, Map.of());
        assertEquals(BigRational.ONE, none.operationsPerTick());
        assertEquals(BigRational.of(100), none.fePerTick());

        // 2^8 = 256 operations a tick, each drawing 100 * 10^(2*8/8) FE
        ProcessMetrics full = evaluate(10.0d, false, OperationTiming.DOUBLING_PER_SPEED, 1, 100, Map.of(SPEED, 8));
        assertEquals(BigRational.of(256), full.operationsPerTick());
        assertEquals(BigRational.of(10_000), full.fePerOperation());
        assertEquals(BigRational.of(2_560_000), full.fePerTick());
    }
}
