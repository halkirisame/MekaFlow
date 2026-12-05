package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.math.BigInteger;
import java.util.Map;
import java.util.Objects;

/**
 * How an Astral Mekanism machine turns its upgrades into operations, read from the astral_mekanism 1.8.2 and 1.8.4
 * jars (the classes used here are the same in both).
 *
 * <p>Every machine runs Mekanism's {@code CachedRecipe} loop or AME's copy of it ({@code GeneralCachedRecipe}):
 * each tick it runs up to {@code baselineMaxOperations} operations, draws the energy per tick once for each of them,
 * and finishes them all when the tick count reaches {@code requiredTicks} (1 when the machine sets none).</p>
 *
 * <p>Mekanism: Empowered (20.1-1.3.1) reaches a machine that takes speed upgrades two ways, both only once all 8 speed
 * upgrades are in. Its mixin into {@code MekanismUtils} multiplies the energy per tick by
 * {@code E^((2 * es - min(ee, max(es, 8))) / 8)} when {@code es > 0} and the result of {@code getTicks} by
 * {@code E^(-es / 8)}, with {@code E} its own {@code maxUpgradeMultiplier}. AME's own {@code AMEEmpowered} then
 * adds the empowered speed count to some machines' operation shifts, and computes some machines' ticks itself as
 * {@code base * 20^(-es / 8) / M}, with 20 fixed.</p>
 *
 * @param cycle            how long one round of operations takes
 * @param baseOperations   operations per round before {@code doubling}; {@link Integer#MAX_VALUE} for machines
 *                         bounded only by their inputs
 * @param doubling         the upgrade whose count {@code n} makes a round {@code baseOperations << n} operations
 *                         ({@code null} for none); for {@link Cycle#STARDUST} the stardust speed upgrade
 * @param speedAndEnergy   whether the machine takes Mekanism speed and energy upgrades: energy per tick is then
 *                         {@code base * M^((2 * speed - energy) / 8)}, and in {@link Cycle#WHOLE_TICKS} speed also
 *                         shortens the round
 * @param empoweredTicks   how a {@link Cycle#WHOLE_TICKS} round takes empowered speed
 * @param empoweredDoubles whether the empowered speed count adds to the {@code doubling} shift
 */
public record AmeMachineTiming(
        Cycle cycle,
        long baseOperations,
        UpgradeType doubling,
        boolean speedAndEnergy,
        EmpoweredTicks empoweredTicks,
        boolean empoweredDoubles
) {

    private static final int MEKANISM_UPGRADE_MAX = 8;
    /** {@code AMEEmpowered.getTicks} uses 20, not Empowered's configured multiplier. */
    private static final double AME_EMPOWERED_TICKS_BASE = 20.0d;

    public enum Cycle {
        /**
         * The round takes {@code MekanismUtils.getTicks(base)}: {@code (int) (base * M^(-speed / 8))} ticks, at least
         * one ({@code BlockEntityProgressMachine}, {@code TileEntityProgressMachine}).
         */
        WHOLE_TICKS,
        /** The machine sets no required ticks, so a round takes one tick. */
        ONE_TICK,
        /**
         * The reconstruction apparatus: with the recipe's duration {@code D} as the base ticks and {@code n} stardust
         * speed upgrades, a round takes {@code max(1, D / 2^n)} ticks and runs {@code max(1, 2^n / D)} operations,
         * both in integer division ({@code BEInterstellarAntineutronicMatterReconstructionApparatus.recalculateSpeed}).
         */
        STARDUST
    }

    /** How empowered speed shortens a {@link Cycle#WHOLE_TICKS} round. */
    public enum EmpoweredTicks {
        /** It does not. */
        NONE,
        /** {@code MekanismUtils.getTicks} as Empowered changes it: also times {@code E^(-es / 8)}. */
        MEKANISM,
        /** {@code AMEEmpowered.getTicks}: {@code base * 20^(-es / 8) / M} once speed is full. */
        AME
    }

    public AmeMachineTiming {
        Objects.requireNonNull(cycle, "cycle");
        Objects.requireNonNull(empoweredTicks, "empoweredTicks");
        if (baseOperations < 1) {
            throw new IllegalArgumentException("baseOperations must be >= 1");
        }
        if (cycle == Cycle.STARDUST && doubling == null) {
            throw new IllegalArgumentException("STARDUST needs its upgrade");
        }
    }

    /** A machine that empowered upgrades do not reach. */
    public AmeMachineTiming(Cycle cycle, long baseOperations, UpgradeType doubling, boolean speedAndEnergy) {
        this(cycle, baseOperations, doubling, speedAndEnergy, EmpoweredTicks.NONE, false);
    }

    /** As {@link #formula(double, double)} without Mekanism: Empowered. */
    public UpgradeFormula formula(double maxUpgradeMultiplier) {
        return formula(maxUpgradeMultiplier, 0.0d);
    }

    /**
     * The formula for this machine.
     *
     * @param maxUpgradeMultiplier Mekanism's {@code maxUpgradeMultiplier} (M)
     * @param empoweredMultiplier  Mekanism: Empowered's {@code maxUpgradeMultiplier} (E), or 0 when it is not installed
     */
    public UpgradeFormula formula(double maxUpgradeMultiplier, double empoweredMultiplier) {
        return (spec, upgrades, tier) -> {
            boolean takesSpeed = speedAndEnergy || doubling == UpgradeType.MEKANISM_SPEED;
            int speed = takesSpeed ? count(upgrades, UpgradeType.MEKANISM_SPEED, MEKANISM_UPGRADE_MAX) : 0;
            int energy = speedAndEnergy ? count(upgrades, UpgradeType.MEKANISM_ENERGY, MEKANISM_UPGRADE_MAX) : 0;
            boolean empowered = empoweredMultiplier > 0.0d && takesSpeed && speed >= MEKANISM_UPGRADE_MAX;
            int empSpeed = empowered
                    ? count(upgrades, UpgradeType.EMPOWERED_SPEED, UpgradeType.EMPOWERED_SPEED.maxCount())
                    : 0;
            int empEnergy = empowered && speedAndEnergy
                    ? count(upgrades, UpgradeType.EMPOWERED_ENERGY, UpgradeType.EMPOWERED_ENERGY.maxCount())
                    : 0;
            int doublings = doubling == null ? 0 : count(upgrades, doubling, doubling.maxCount());
            if (empoweredDoubles) {
                doublings += empSpeed;
            }

            BigInteger operations;
            BigRational ticks;
            switch (cycle) {
                case WHOLE_TICKS -> {
                    double base = spec.baseTicks().toDouble();
                    double ticksD;
                    if (empowered && empoweredTicks == EmpoweredTicks.AME) {
                        ticksD = base * Math.pow(AME_EMPOWERED_TICKS_BASE, -empSpeed / 8.0d) / maxUpgradeMultiplier;
                    } else {
                        ticksD = base * Math.pow(maxUpgradeMultiplier, -(double) speed / MEKANISM_UPGRADE_MAX);
                        if (empowered && empoweredTicks == EmpoweredTicks.MEKANISM) {
                            ticksD *= Math.pow(empoweredMultiplier, -empSpeed / 8.0d);
                        }
                    }
                    ticksD /= tier.speedMultiplier().toDouble();
                    ticks = BigRational.of(Math.max(1L, (long) ticksD));
                    operations = BigInteger.valueOf(baseOperations).shiftLeft(doublings);
                }
                case ONE_TICK -> {
                    ticks = BigRational.ONE;
                    operations = BigInteger.valueOf(baseOperations).shiftLeft(doublings);
                }
                default -> {
                    long duration = Math.max(1L, (long) spec.baseTicks().toDouble());
                    long speedUp = 1L << doublings;
                    ticks = BigRational.of(Math.max(1L, duration / speedUp));
                    operations = BigInteger.valueOf(Math.max(1L, speedUp / duration));
                }
            }

            BigRational slots = BigRational.of(tier.parallelSlots());
            BigRational opsPerBatch = slots.multiply(BigRational.of(operations));
            BigRational opsPerTick = opsPerBatch.divide(ticks);
            double energyFactor = 1.0d;
            if (speedAndEnergy) {
                energyFactor = Math.pow(maxUpgradeMultiplier, (2.0d * speed - energy) / MEKANISM_UPGRADE_MAX);
                if (empSpeed > 0) {
                    energyFactor *= Math.pow(empoweredMultiplier,
                            (2 * empSpeed - Math.min(empEnergy, Math.max(empSpeed, 8))) / 8.0d);
                }
            }
            BigRational fePerTick = spec.baseFePerTick()
                    .multiply(BigRational.ofDouble(energyFactor))
                    .multiply(opsPerBatch)
                    .multiply(tier.energyMultiplier());
            BigRational fePerOp = opsPerTick.isPositive() ? fePerTick.divide(opsPerTick) : BigRational.ZERO;
            return new ProcessMetrics(ticks, opsPerBatch, opsPerTick, fePerTick, fePerOp, BigRational.ONE);
        };
    }

    private static int count(Map<String, Integer> upgrades, UpgradeType type, int max) {
        int value = upgrades.getOrDefault(type.id(), 0);
        return Math.max(0, Math.min(max, value));
    }
}
