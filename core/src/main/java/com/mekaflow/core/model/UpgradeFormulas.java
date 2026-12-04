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
     *   <li>ticksD = baseTicks * M^(-speed / maxSpeed)</li>
     *   <li>energyPerTick = baseFePerTick * M^(2 * speed / maxSpeed - energy / maxEnergy)</li>
     *   <li>secondaryInputMultiplier (when supportsGasUpgrade): M^(speed / maxSpeed - gas / maxGas)</li>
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
            boolean supportsStackUpgrade
    ) {
        return (spec, upgrades, tier) -> {
            int speed = clamp(upgrades.getOrDefault(UpgradeType.MEKANISM_SPEED.id(), 0), 0, maxSpeedUpgrades);
            int energy = clamp(upgrades.getOrDefault(UpgradeType.MEKANISM_ENERGY.id(), 0), 0, maxEnergyUpgrades);
            int gas = clamp(upgrades.getOrDefault(UpgradeType.MEKANISM_GAS.id(), 0), 0, maxGasUpgrades);
            int stack = supportsStackUpgrade
                    ? clamp(upgrades.getOrDefault(UpgradeType.AME_STACK.id(), 0), 0, UpgradeType.AME_STACK.maxCount())
                    : 0;
            int hyperSpeed = clamp(
                    upgrades.getOrDefault(UpgradeType.AME_HYPER_SPEED.id(), 0), 0, UpgradeType.AME_HYPER_SPEED.maxCount()
            );

            double speedFrac = maxSpeedUpgrades > 0 ? (double) speed / maxSpeedUpgrades : 0.0d;
            double energyFrac = maxEnergyUpgrades > 0 ? (double) energy / maxEnergyUpgrades : 0.0d;
            double gasFrac = maxGasUpgrades > 0 ? (double) gas / maxGasUpgrades : 0.0d;

            double speedFactor = Math.pow(maxUpgradeMultiplier, speedFrac);
            double energyFactor = Math.pow(maxUpgradeMultiplier, 2.0d * speedFrac - energyFrac);
            double secondaryFactor = supportsGasUpgrade
                    ? Math.pow(maxUpgradeMultiplier, speedFrac - gasFrac)
                    : 1.0d;

            // Exact bit-shift batching from AME BlockEntityProgressFactory (1 << stack) and BECompactSPS (2 << hyper)
            BigInteger batchMult = BigInteger.ONE.shiftLeft(stack);
            if (hyperSpeed > 0) {
                batchMult = batchMult.multiply(BigInteger.TWO.shiftLeft(hyperSpeed));
            }
            BigRational batchMultRational = BigRational.of(batchMult);

            BigRational rawTicks = spec.baseTicks()
                    .divide(BigRational.ofDouble(speedFactor))
                    .divide(tier.speedMultiplier());

            BigRational subTickOps = BigRational.ONE;
            BigRational effectiveTicks = rawTicks;
            if (rawTicks.isPositive() && rawTicks.compareTo(BigRational.ONE) < 0) {
                subTickOps = BigRational.ONE.divide(rawTicks);
                effectiveTicks = BigRational.ONE;
            }

            BigRational opsPerBatch = BigRational.of(tier.parallelSlots())
                    .multiply(batchMultRational)
                    .multiply(subTickOps);
            BigRational opsPerTick = effectiveTicks.isPositive()
                    ? opsPerBatch.divide(effectiveTicks)
                    : opsPerBatch;

            BigRational fePerTick = spec.baseFePerTick()
                    .multiply(BigRational.ofDouble(energyFactor))
                    .multiply(BigRational.of(tier.parallelSlots()))
                    .multiply(batchMultRational)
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
                    BigRational.ofDouble(secondaryFactor)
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
