package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AmeMachineTimingTest {

    private static final String SPEED = UpgradeType.MEKANISM_SPEED.id();
    private static final String ENERGY = UpgradeType.MEKANISM_ENERGY.id();
    private static final String STACK = UpgradeType.AME_STACK.id();
    private static final String HYPER = UpgradeType.AME_HYPER_SPEED.id();
    private static final String STARDUST = UpgradeType.AME_STARDUST_SPEED.id();

    private static ProcessMetrics evaluate(AmeMachineTiming timing, long baseTicks, long baseFe,
                                           Map<String, Integer> upgrades, MachineTier tier) {
        ProcessSpec spec = ProcessSpec.simple(BigRational.of(baseTicks), BigRational.of(baseFe),
                AccuracyLevel.CONFIG_DERIVED);
        return timing.formula(10.0d).evaluate(spec, upgrades, tier);
    }

    private static ProcessMetrics evaluate(AmeMachineTiming timing, long baseTicks, long baseFe,
                                           Map<String, Integer> upgrades) {
        return evaluate(timing, baseTicks, baseFe, upgrades, MachineTier.NORMAL);
    }

    @Test
    void progressMachineCutsSpeedToWholeTicksAndStacksOperations() {
        AmeMachineTiming transformer = new AmeMachineTiming(
                AmeMachineTiming.Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true);
        // 10 * 10^(-4/8) = 3.16 -> 3 ticks; 1 << 2 = 4 operations; 50 * 10^(8/8) = 500 per operation
        ProcessMetrics metrics = evaluate(transformer, 10, 50, Map.of(SPEED, 4, STACK, 2));
        assertEquals(BigRational.of(3), metrics.ticksPerBatch());
        assertEquals(BigRational.of(4), metrics.operationsPerBatch());
        assertEquals(BigRational.of(4).divide(BigRational.of(3)), metrics.operationsPerTick());
        assertEquals(BigRational.of(2000), metrics.fePerTick());
        assertEquals(BigRational.of(1500), metrics.fePerOperation());
    }

    @Test
    void progressMachineNeverTakesLessThanATick() {
        AmeMachineTiming transformer = new AmeMachineTiming(
                AmeMachineTiming.Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true);
        // 10 * 10^-1 = 1 tick; energy upgrades bring the factor back to 10^(16/8 - 8/8) = 10
        ProcessMetrics metrics = evaluate(transformer, 10, 50, Map.of(SPEED, 8, ENERGY, 8, STACK, 8));
        assertEquals(BigRational.ONE, metrics.ticksPerBatch());
        assertEquals(BigRational.of(256), metrics.operationsPerTick());
        assertEquals(BigRational.of(500L * 256), metrics.fePerTick());
    }

    @Test
    void machineWithoutUpgradesIgnoresThem() {
        AmeMachineTiming crafter = new AmeMachineTiming(AmeMachineTiming.Cycle.WHOLE_TICKS, 1, null, false);
        ProcessMetrics metrics = evaluate(crafter, 100, 50, Map.of(SPEED, 8, ENERGY, 8, STACK, 8));
        assertEquals(BigRational.of(100), metrics.ticksPerBatch());
        assertEquals(BigRational.ONE, metrics.operationsPerBatch());
        assertEquals(BigRational.of(50), metrics.fePerTick());
    }

    @Test
    void fluidInfuserRunsFiveTimesTwoToTheSpeedEachTick() {
        AmeMachineTiming fluidInfuser = new AmeMachineTiming(
                AmeMachineTiming.Cycle.ONE_TICK, 5, UpgradeType.MEKANISM_SPEED, true);
        // 5 << 8 = 1280 operations a tick, each at 200 * 10^(16/8) = 20000
        ProcessMetrics metrics = evaluate(fluidInfuser, 200, 200, Map.of(SPEED, 8));
        assertEquals(BigRational.ONE, metrics.ticksPerBatch());
        assertEquals(BigRational.of(1280), metrics.operationsPerTick());
        assertEquals(BigRational.of(20000), metrics.fePerOperation());
    }

    @Test
    void compactSpsRunsTwoShiftedByHyperSpeed() {
        AmeMachineTiming sps = new AmeMachineTiming(
                AmeMachineTiming.Cycle.ONE_TICK, 2, UpgradeType.AME_HYPER_SPEED, false);
        assertEquals(BigRational.of(2), evaluate(sps, 1, 0, Map.of()).operationsPerTick());
        assertEquals(BigRational.of(512), evaluate(sps, 1, 0, Map.of(HYPER, 8, SPEED, 8)).operationsPerTick());
    }

    @Test
    void stardustSplitsTheRecipeDurationIntoTicksThenOperations() {
        AmeMachineTiming apparatus = new AmeMachineTiming(
                AmeMachineTiming.Cycle.STARDUST, 1, UpgradeType.AME_STARDUST_SPEED, false);
        // duration 1000: 1000 / 2^3 = 125 ticks, one operation
        ProcessMetrics three = evaluate(apparatus, 1000, 7, Map.of(STARDUST, 3));
        assertEquals(BigRational.of(125), three.ticksPerBatch());
        assertEquals(BigRational.ONE, three.operationsPerBatch());
        assertEquals(BigRational.of(7 * 125), three.fePerOperation());
        // 1000 / 2^12 = 0 -> 1 tick; 4096 / 1000 = 4 operations
        ProcessMetrics twelve = evaluate(apparatus, 1000, 7, Map.of(STARDUST, 12));
        assertEquals(BigRational.ONE, twelve.ticksPerBatch());
        assertEquals(BigRational.of(4), twelve.operationsPerTick());
        assertEquals(BigRational.of(28), twelve.fePerTick());
        // the upgrade stops at 16: 65536 / 1000 = 65
        assertEquals(BigRational.of(65), evaluate(apparatus, 1000, 7, Map.of(STARDUST, 20)).operationsPerTick());
    }

    private static final String EMP_SPEED = UpgradeType.EMPOWERED_SPEED.id();
    private static final String EMP_ENERGY = UpgradeType.EMPOWERED_ENERGY.id();

    private static ProcessMetrics empowered(AmeMachineTiming timing, long baseTicks, long baseFe,
                                            Map<String, Integer> upgrades) {
        ProcessSpec spec = ProcessSpec.simple(BigRational.of(baseTicks), BigRational.of(baseFe),
                AccuracyLevel.CONFIG_DERIVED);
        return timing.formula(10.0d, 20.0d).evaluate(spec, upgrades, MachineTier.NORMAL);
    }

    @Test
    void empoweredSpeedNeedsFullSpeedAndEmpoweredInstalled() {
        AmeMachineTiming fluidInfuser = new AmeMachineTiming(AmeMachineTiming.Cycle.ONE_TICK, 5,
                UpgradeType.MEKANISM_SPEED, true, AmeMachineTiming.EmpoweredTicks.NONE, true);
        // speed 7: empowered speed does nothing, 5 << 7
        assertEquals(BigRational.of(640), empowered(fluidInfuser, 1, 200, Map.of(SPEED, 7, EMP_SPEED, 8))
                .operationsPerTick());
        // without Empowered installed (E = 0) the count is ignored
        assertEquals(BigRational.of(1280), evaluate(fluidInfuser, 1, 200, Map.of(SPEED, 8, EMP_SPEED, 8))
                .operationsPerTick());
    }

    @Test
    void empoweredSpeedAddsToTheFluidInfusersShiftAndItsEnergy() {
        AmeMachineTiming fluidInfuser = new AmeMachineTiming(AmeMachineTiming.Cycle.ONE_TICK, 5,
                UpgradeType.MEKANISM_SPEED, true, AmeMachineTiming.EmpoweredTicks.NONE, true);
        // 5 << (8 + 4); energy 200 * 10^2 * 20^((8 - min(0, 8)) / 8) = 200 * 100 * 20
        ProcessMetrics metrics = empowered(fluidInfuser, 1, 200, Map.of(SPEED, 8, EMP_SPEED, 4));
        assertEquals(BigRational.of(5L << 12), metrics.operationsPerTick());
        assertEquals(BigRational.of(400000), metrics.fePerOperation());
        // empowered energy 8: 20^((16 - 8) / 8) = 20
        assertEquals(BigRational.of(400000),
                empowered(fluidInfuser, 1, 200, Map.of(SPEED, 8, EMP_SPEED, 8, EMP_ENERGY, 8)).fePerOperation());
    }

    @Test
    void ameEmpoweredTicksUseTwentyWhateverTheConfig() {
        AmeMachineTiming inscriber = new AmeMachineTiming(AmeMachineTiming.Cycle.WHOLE_TICKS, 1,
                UpgradeType.AME_STACK, true, AmeMachineTiming.EmpoweredTicks.AME, false);
        ProcessSpec spec = ProcessSpec.simple(BigRational.of(800), BigRational.of(50), AccuracyLevel.CONFIG_DERIVED);
        // 800 * 20^(-8/8) / 10 = 4 ticks, even with Empowered's multiplier set to 5; the shift stays the stack's
        ProcessMetrics metrics = inscriber.formula(10.0d, 5.0d)
                .evaluate(spec, Map.of(SPEED, 8, EMP_SPEED, 8, STACK, 1), MachineTier.NORMAL);
        assertEquals(BigRational.of(4), metrics.ticksPerBatch());
        assertEquals(BigRational.of(2), metrics.operationsPerBatch());
    }

    @Test
    void mekanismEmpoweredTicksUseTheConfiguredMultiplierAndDoubleTheStack() {
        AmeMachineTiming transformer = new AmeMachineTiming(AmeMachineTiming.Cycle.WHOLE_TICKS, 1,
                UpgradeType.AME_STACK, true, AmeMachineTiming.EmpoweredTicks.MEKANISM, true);
        ProcessSpec spec = ProcessSpec.simple(BigRational.of(800), BigRational.of(50), AccuracyLevel.CONFIG_DERIVED);
        // 800 * 10^-1 * 5^-1 = 16 ticks; 1 << (2 + 8)
        ProcessMetrics metrics = transformer.formula(10.0d, 5.0d)
                .evaluate(spec, Map.of(SPEED, 8, EMP_SPEED, 8, STACK, 2), MachineTier.NORMAL);
        assertEquals(BigRational.of(16), metrics.ticksPerBatch());
        assertEquals(BigRational.of(1024), metrics.operationsPerBatch());
    }

    @Test
    void factoryTierMultipliesProcessesAndTheirEnergy() {
        AmeMachineTiming smelter = new AmeMachineTiming(
                AmeMachineTiming.Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true);
        ProcessMetrics metrics = evaluate(smelter, 200, 50, Map.of(STACK, 1), MachineTier.AME_ESSENTIAL);
        assertEquals(BigRational.of(24), metrics.operationsPerBatch());
        assertEquals(BigRational.of(50L * 24), metrics.fePerTick());
    }
}
