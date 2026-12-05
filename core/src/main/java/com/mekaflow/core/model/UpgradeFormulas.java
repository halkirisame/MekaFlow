package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.math.BigInteger;
import java.util.Map;

/**
 * Primary-source-verified upgrade formula implementations for Mekanism (10.4 / 10.7+),
 * Astral Mekanism & Energistics (AME), and Applied Energistics 2 (AE2).
 */
public final class UpgradeFormulas {

    private static final int[] AE2_INSCRIBER_SPEED_FACTORS = {2, 3, 5, 10, 50};
    private static final int[] AE2_ASSEMBLER_SPEEDS = {10, 13, 17, 20, 25, 50};
    private static final double[] AE2_ASSEMBLER_TAXES = {1.0d, 1.3d, 1.7d, 2.0d, 2.5d, 5.0d};

    private UpgradeFormulas() {
    }

    public static UpgradeFormula passthrough() {
        return (spec, upgrades, tier) -> {
            BigRational effectiveTicks = spec.baseTicks().divide(tier.speedMultiplier());
            BigRational opsPerBatch = BigRational.of(tier.parallelSlots());
            BigRational opsPerTick = effectiveTicks.isPositive()
                    ? opsPerBatch.divide(effectiveTicks)
                    : opsPerBatch;
            BigRational fePerTick = spec.baseFePerTick()
                    .multiply(BigRational.of(tier.parallelSlots()))
                    .multiply(tier.energyMultiplier());
            BigRational fePerOp = opsPerTick.isPositive()
                    ? fePerTick.divide(opsPerTick)
                    : BigRational.ZERO;
            return new ProcessMetrics(effectiveTicks, opsPerBatch, opsPerTick, fePerTick, fePerOp, BigRational.ONE);
        };
    }

    /**
     * Primary-source Mekanism (10.4 / 10.7+) + AME / Mekanism: Extras exponential scaling formula.
     *
     * <p>Verified against MekanismUtils.java (release/1.20.x & release/1.21.x):
     * <ul>
     *   <li>ticksD = baseTicks * M^(-speed / maxSpeed); timing decides how it becomes operations</li>
     *   <li>energyPerTick = baseFePerTick * M^(2 * speed / maxSpeed - energy / maxEnergy), per operation run in
     *       the tick</li>
     *   <li>gas per tick = base * M^(2 * speed / maxSpeed - gas / maxGas), so per operation the recipe amount
     *       (base * baseTicks) scales by that times ticks / baseTicks (when supportsGasUpgrade)</li>
     *   <li>AME ExtraUpgrade.STACK: batch = 1 &lt;&lt; stack (BlockEntityProgressFactory.java:146)</li>
     *   <li>AME AMEUpgrade.HYPER_SPEED: batch = 2 &lt;&lt; hyperSpeed (BECompactSPS.java:57)</li>
     * </ul>
     */
    public static UpgradeFormula exponentialMekanism(
            double maxUpgradeMultiplier,
            int maxSpeedUpgrades,
            int maxEnergyUpgrades,
            int maxGasUpgrades,
            boolean supportsGasUpgrade,
            boolean supportsStackUpgrade,
            boolean supportsHyperSpeedUpgrade,
            OperationTiming timing
    ) {
        return exponentialMekanism(maxUpgradeMultiplier, maxSpeedUpgrades, maxEnergyUpgrades, maxGasUpgrades,
                supportsGasUpgrade, supportsStackUpgrade, supportsHyperSpeedUpgrade, timing, 0.0d);
    }

    /**
     * As above, with Mekanism: Empowered's upgrades. They act only once the speed upgrades are full, with
     * {@code E = empoweredMultiplier} (its own config, 20 by default) and {@code es}/{@code ee} the empowered
     * speed/energy counts out of 8 (MixinImplMekanismUtils, MixinImplTileMachineKt, 1.20.1-1.3.1):
     * <ul>
     *   <li>ticksD is further multiplied by E^(-es / 8)</li>
     *   <li>a machine that works every tick runs (int) (2^speed + 2 * 2^es) operations a tick</li>
     *   <li>energy per tick is further multiplied by E^((2 * es - ee) / 8) when es &gt; 0</li>
     * </ul>
     * Gas usage per tick is left alone, so gas per operation follows the shorter time.
     *
     * @param empoweredMultiplier E, or 0 when Mekanism: Empowered is not installed
     */
    public static UpgradeFormula exponentialMekanism(
            double maxUpgradeMultiplier,
            int maxSpeedUpgrades,
            int maxEnergyUpgrades,
            int maxGasUpgrades,
            boolean supportsGasUpgrade,
            boolean supportsStackUpgrade,
            boolean supportsHyperSpeedUpgrade,
            OperationTiming timing,
            double empoweredMultiplier
    ) {
        return (spec, upgrades, tier) -> {
            int speed = clamp(upgrades.getOrDefault(UpgradeType.MEKANISM_SPEED.id(), 0), 0, maxSpeedUpgrades);
            boolean empowered = empoweredMultiplier > 0.0d && maxSpeedUpgrades > 0 && speed >= maxSpeedUpgrades;
            int empSpeed = empowered ? clamp(upgrades.getOrDefault(UpgradeType.EMPOWERED_SPEED.id(), 0),
                    0, UpgradeType.EMPOWERED_SPEED.maxCount()) : 0;
            int empEnergy = empowered ? clamp(upgrades.getOrDefault(UpgradeType.EMPOWERED_ENERGY.id(), 0),
                    0, UpgradeType.EMPOWERED_ENERGY.maxCount()) : 0;
            double empSpeedFrac = (double) empSpeed / UpgradeType.EMPOWERED_SPEED.maxCount();
            int energy = clamp(upgrades.getOrDefault(UpgradeType.MEKANISM_ENERGY.id(), 0), 0, maxEnergyUpgrades);
            int gas = clamp(upgrades.getOrDefault(UpgradeType.MEKANISM_GAS.id(), 0), 0, maxGasUpgrades);
            int stack = supportsStackUpgrade
                    ? clamp(upgrades.getOrDefault(UpgradeType.AME_STACK.id(), 0), 0, UpgradeType.AME_STACK.maxCount())
                    : 0;
            int hyperSpeed = supportsHyperSpeedUpgrade
                    ? clamp(upgrades.getOrDefault(UpgradeType.AME_HYPER_SPEED.id(), 0),
                            0, UpgradeType.AME_HYPER_SPEED.maxCount())
                    : 0;

            double speedFrac = maxSpeedUpgrades > 0 ? (double) speed / maxSpeedUpgrades : 0.0d;
            double energyFrac = maxEnergyUpgrades > 0 ? (double) energy / maxEnergyUpgrades : 0.0d;
            double gasFrac = maxGasUpgrades > 0 ? (double) gas / maxGasUpgrades : 0.0d;

            double speedFactor = Math.pow(maxUpgradeMultiplier, speedFrac);
            double energyFactor = Math.pow(maxUpgradeMultiplier, 2.0d * speedFrac - energyFrac);
            if (empSpeed > 0) {
                energyFactor *= Math.pow(empoweredMultiplier,
                        (2 * empSpeed - Math.min(empEnergy, Math.max(empSpeed, 8))) / 8.0d);
            }

            // Exact bit-shift batching from AME BlockEntityProgressFactory (1 << stack) and BECompactSPS (2 << hyper)
            BigInteger batchMult = BigInteger.ONE.shiftLeft(stack);
            if (hyperSpeed > 0) {
                batchMult = batchMult.multiply(BigInteger.TWO.shiftLeft(hyperSpeed));
            }
            BigRational batchMultRational = BigRational.of(batchMult);

            // Operations a machine runs in one tick, and whether each of them draws the per-tick energy
            BigRational tickOps = BigRational.ONE;
            boolean energyPerOperation = false;
            BigRational effectiveTicks;
            switch (timing) {
                case WHOLE_TICKS, WHOLE_TICKS_REPEATING -> {
                    // MekanismUtils.getTicks: (int) (base * M^(-speed)) in double, and a recipe takes at least a tick
                    double ticksD = spec.baseTicks().toDouble() * Math.pow(maxUpgradeMultiplier, -speedFrac)
                            / tier.speedMultiplier().toDouble();
                    if (empowered) {
                        ticksD *= Math.pow(empoweredMultiplier, -empSpeedFrac);
                    }
                    effectiveTicks = spec.baseTicks().isPositive()
                            ? BigRational.of(Math.max(1L, (long) ticksD))
                            : BigRational.ZERO;
                    if (timing == OperationTiming.WHOLE_TICKS_REPEATING && ticksD > 0.0d && ticksD < 1.0d) {
                        tickOps = BigRational.of(Math.max(1L, (long) (1.0d / ticksD)));
                        energyPerOperation = true;
                    }
                }
                case DOUBLING_PER_SPEED -> {
                    effectiveTicks = spec.baseTicks().divide(tier.speedMultiplier());
                    tickOps = empowered
                            ? BigRational.of((long) (Math.pow(2.0d, speed) + 2.0d * Math.pow(2.0d, empSpeed)))
                            : BigRational.of(BigInteger.ONE.shiftLeft(speed));
                    energyPerOperation = true;
                }
                default -> {
                    BigRational rawTicks = spec.baseTicks()
                            .divide(BigRational.ofDouble(speedFactor))
                            .divide(tier.speedMultiplier());
                    effectiveTicks = rawTicks;
                    if (rawTicks.isPositive() && rawTicks.compareTo(BigRational.ONE) < 0) {
                        tickOps = BigRational.ONE.divide(rawTicks);
                        effectiveTicks = BigRational.ONE;
                    }
                }
            }

            BigRational secondaryFactor = BigRational.ONE;
            if (supportsGasUpgrade) {
                boolean wholeTicks = timing == OperationTiming.WHOLE_TICKS
                        || timing == OperationTiming.WHOLE_TICKS_REPEATING;
                secondaryFactor = wholeTicks && spec.baseTicks().isPositive()
                        ? BigRational.ofDouble(Math.pow(maxUpgradeMultiplier, 2.0d * speedFrac - gasFrac))
                                .multiply(effectiveTicks).divide(spec.baseTicks())
                        : BigRational.ofDouble(Math.pow(maxUpgradeMultiplier, speedFrac - gasFrac));
            }

            BigRational opsPerBatch = BigRational.of(tier.parallelSlots())
                    .multiply(batchMultRational)
                    .multiply(tickOps);
            BigRational opsPerTick = effectiveTicks.isPositive()
                    ? opsPerBatch.divide(effectiveTicks)
                    : opsPerBatch;

            BigRational fePerTick = spec.baseFePerTick()
                    .multiply(BigRational.ofDouble(energyFactor))
                    .multiply(BigRational.of(tier.parallelSlots()))
                    .multiply(batchMultRational)
                    .multiply(energyPerOperation ? tickOps : BigRational.ONE)
                    .multiply(tier.energyMultiplier());
            BigRational fePerOp = opsPerTick.isPositive()
                    ? fePerTick.divide(opsPerTick)
                    : BigRational.ZERO;

            return new ProcessMetrics(
                    effectiveTicks,
                    opsPerBatch,
                    opsPerTick,
                    fePerTick,
                    fePerOp,
                    secondaryFactor
            );
        };
    }

    /**
     * Primary-source AE2 Inscriber formula (InscriberBlockEntity.java:336-356, identical on 1.20.1 & 1.21.1).
     * requiredTicks = 16 + ceil(200 / speedFactor), active power = 10 * speedFactor AE/t.
     *
     * @param aeToFeRatio runtime AE->FE conversion factor from PowerUnits/PowerUnit (default 2.0)
     */
    public static UpgradeFormula ae2Inscriber(double aeToFeRatio) {
        BigRational ratio = BigRational.ofDouble(aeToFeRatio);
        return (spec, upgrades, tier) -> {
            int cards = clamp(upgrades.getOrDefault(UpgradeType.AE2_ACCELERATION.id(), 0), 0, 4);
            int speedFactor = AE2_INSCRIBER_SPEED_FACTORS[cards];
            int activeTicks = (200 + speedFactor - 1) / speedFactor;
            int totalTicks = 16 + activeTicks;

            BigRational ticks = BigRational.of(totalTicks).divide(tier.speedMultiplier()).max(BigRational.ONE);
            BigRational opsPerBatch = BigRational.of(tier.parallelSlots());
            BigRational opsPerTick = opsPerBatch.divide(ticks);

            // Active phase draws 10 * speedFactor AE/t for activeTicks; total AE per craft = activeTicks * 10 * speedFactor
            BigRational activeFePerTick = BigRational.of(10L * speedFactor)
                    .multiply(ratio)
                    .multiply(BigRational.of(tier.parallelSlots()))
                    .multiply(tier.energyMultiplier());
            BigRational totalFePerOp = BigRational.of(10L * speedFactor * activeTicks)
                    .multiply(ratio)
                    .multiply(tier.energyMultiplier());
            return new ProcessMetrics(ticks, opsPerBatch, opsPerTick, activeFePerTick, totalFePerOp, BigRational.ONE);
        };
    }

    /**
     * Primary-source AE2 Molecular Assembler formula (MolecularAssemblerBlockEntity.java:418-425, 499-505).
     * Progress reaches 100 in steps of speed[cards]; power draw = speed * tax[cards] AE/t.
     *
     * @param aeToFeRatio runtime AE->FE conversion factor from PowerUnits/PowerUnit (default 2.0)
     */
    public static UpgradeFormula ae2MolecularAssembler(double aeToFeRatio) {
        BigRational ratio = BigRational.ofDouble(aeToFeRatio);
        return (spec, upgrades, tier) -> {
            int rawCards = upgrades.containsKey(UpgradeType.AE2_ACCELERATION_5.id())
                    ? upgrades.get(UpgradeType.AE2_ACCELERATION_5.id())
                    : upgrades.getOrDefault(UpgradeType.AE2_ACCELERATION.id(), 0);
            int cards = clamp(rawCards, 0, 5);
            int speed = AE2_ASSEMBLER_SPEEDS[cards];
            double tax = AE2_ASSEMBLER_TAXES[cards];
            int totalTicks = (100 + speed - 1) / speed;

            BigRational ticks = BigRational.of(totalTicks).divide(tier.speedMultiplier()).max(BigRational.ONE);
            BigRational opsPerBatch = BigRational.of(tier.parallelSlots());
            BigRational opsPerTick = opsPerBatch.divide(ticks);

            BigRational fePerTick = BigRational.ofDouble(speed * tax)
                    .multiply(ratio)
                    .multiply(BigRational.of(tier.parallelSlots()))
                    .multiply(tier.energyMultiplier());
            BigRational fePerOp = fePerTick.divide(opsPerTick);
            return new ProcessMetrics(ticks, opsPerBatch, opsPerTick, fePerTick, fePerOp, BigRational.ONE);
        };
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }
}
