package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Processing metadata attached to a NormalizedRecipe (base duration, base FE/t, tiers, upgrades).
 *
 * @param formula the upgrade formula; its name is {@link #formulaId()}
 * @param isInstant the process takes no time (crafting table, stonecutter, smithing, Mekanism conversions):
 *                it is counted in crafts, never in ticks or machines (see {@link #instant()}). A manual
 *                override (accuracy USER_DEFINED) is a real time and is not instant
 */
public record ProcessSpec(
        BigRational baseTicks,
        BigRational baseFePerTick,
        MachineTier defaultTier,
        List<MachineTier> availableTiers,
        List<UpgradeType> supportedUpgrades,
        UpgradeFormula formula,
        AccuracyLevel accuracy,
        boolean isInstant
) {
    public static final String PASSTHROUGH_ID = "passthrough";
    public static final String INSTANT_ID = "instant";

    public ProcessSpec {
        Objects.requireNonNull(baseTicks, "baseTicks");
        Objects.requireNonNull(baseFePerTick, "baseFePerTick");
        if (baseTicks.isNegative() || baseFePerTick.isNegative()) {
            throw new IllegalArgumentException("baseTicks and baseFePerTick must be >= 0");
        }
        Objects.requireNonNull(defaultTier, "defaultTier");
        availableTiers = (availableTiers == null || availableTiers.isEmpty())
                ? List.of(defaultTier)
                : List.copyOf(availableTiers);
        supportedUpgrades = supportedUpgrades == null ? List.of() : List.copyOf(supportedUpgrades);
        formula = formula == null ? passthroughFormula() : formula;
        accuracy = accuracy == null ? AccuracyLevel.UNKNOWN : accuracy;
    }

    /**
     * A timed process whose formula is named {@code formulaId}: the name is bound to the formula here and
     * kept with it, so it cannot drift from what the formula computes.
     */
    public ProcessSpec(BigRational baseTicks, BigRational baseFePerTick, MachineTier defaultTier,
                       List<MachineTier> availableTiers, List<UpgradeType> supportedUpgrades,
                       String formulaId, UpgradeFormula formula, AccuracyLevel accuracy) {
        this(baseTicks, baseFePerTick, defaultTier, availableTiers, supportedUpgrades,
                formula == null ? passthroughFormula()
                        : UpgradeFormula.named(formulaId == null ? PASSTHROUGH_ID : formulaId, formula),
                accuracy, false);
    }

    private static UpgradeFormula passthroughFormula() {
        return UpgradeFormula.named(PASSTHROUGH_ID, UpgradeFormulas.passthrough());
    }

    /** The name of {@link #formula()}. */
    public String formulaId() {
        return formula.id();
    }

    public static ProcessSpec unknown() {
        return simple(BigRational.ZERO, BigRational.ZERO, AccuracyLevel.UNKNOWN);
    }

    /**
     * A process that takes no time and no energy: crafting table, stonecutter, smithing table, and Mekanism's
     * conversions. The one way to say "instant".
     */
    public static ProcessSpec instant() {
        return new ProcessSpec(
                BigRational.ZERO,
                BigRational.ZERO,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                UpgradeFormula.named(INSTANT_ID, (spec, upgrades, tier) -> ProcessMetrics.instant()),
                AccuracyLevel.EXACT,
                true
        );
    }

    public static ProcessSpec simple(BigRational baseTicks, BigRational baseFePerTick, AccuracyLevel accuracy) {
        return new ProcessSpec(
                baseTicks,
                baseFePerTick,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                passthroughFormula(),
                accuracy,
                false
        );
    }

    public ProcessMetrics evaluate(Map<String, Integer> upgradeCounts, MachineTier selectedTier) {
        if (isInstant) {
            return ProcessMetrics.instant();
        }
        MachineTier tier = selectedTier != null ? selectedTier : defaultTier;
        Map<String, Integer> counts = upgradeCounts != null ? upgradeCounts : Map.of();
        return formula.evaluate(this, counts, tier);
    }

    public ProcessSpec withManualOverride(BigRational overrideTicks, BigRational overrideFePerTick) {
        // An instant process has no formula worth keeping: the override's time runs through passthrough
        return new ProcessSpec(
                overrideTicks != null ? overrideTicks : baseTicks,
                overrideFePerTick != null ? overrideFePerTick : baseFePerTick,
                defaultTier,
                availableTiers,
                supportedUpgrades,
                isInstant ? passthroughFormula() : formula,
                AccuracyLevel.USER_DEFINED,
                false
        );
    }
}
