package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Processing metadata attached to a NormalizedRecipe (base duration, base FE/t, tiers, upgrades).
 */
public record ProcessSpec(
        BigRational baseTicks,
        BigRational baseFePerTick,
        MachineTier defaultTier,
        List<MachineTier> availableTiers,
        List<UpgradeType> supportedUpgrades,
        String formulaId,
        UpgradeFormula formula,
        AccuracyLevel accuracy
) {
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
        formulaId = formulaId == null ? "passthrough" : formulaId;
        formula = formula == null ? UpgradeFormulas.passthrough() : formula;
        accuracy = accuracy == null ? AccuracyLevel.UNKNOWN : accuracy;
    }

    public static ProcessSpec unknown() {
        return new ProcessSpec(
                BigRational.ZERO,
                BigRational.ZERO,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                "passthrough",
                UpgradeFormulas.passthrough(),
                AccuracyLevel.UNKNOWN
        );
    }

    public static ProcessSpec craftingInstant() {
        return new ProcessSpec(
                BigRational.ONE,
                BigRational.ZERO,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                "passthrough",
                UpgradeFormulas.passthrough(),
                AccuracyLevel.EXACT
        );
    }

    public static ProcessSpec simple(BigRational baseTicks, BigRational baseFePerTick, AccuracyLevel accuracy) {
        return new ProcessSpec(
                baseTicks,
                baseFePerTick,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                "passthrough",
                UpgradeFormulas.passthrough(),
                accuracy
        );
    }

    /**
     * A {@link #craftingInstant()} recipe (crafting table, stonecutter, smithing): the one tick per craft is a
     * placeholder, not a machine time, so the UI shows a craft count instead of a duration.
     * A manual override (accuracy USER_DEFINED) is a real time and is not instant.
     */
    public boolean isInstantCrafting() {
        return accuracy == AccuracyLevel.EXACT && baseTicks.equals(BigRational.ONE) && baseFePerTick.isZero()
                && supportedUpgrades.isEmpty();
    }

    public ProcessMetrics evaluate(Map<String, Integer> upgradeCounts, MachineTier selectedTier) {
        MachineTier tier = selectedTier != null ? selectedTier : defaultTier;
        Map<String, Integer> counts = upgradeCounts != null ? upgradeCounts : Map.of();
        return formula.evaluate(this, counts, tier);
    }

    public ProcessSpec withManualOverride(BigRational overrideTicks, BigRational overrideFePerTick) {
        return new ProcessSpec(
                overrideTicks != null ? overrideTicks : baseTicks,
                overrideFePerTick != null ? overrideFePerTick : baseFePerTick,
                defaultTier,
                availableTiers,
                supportedUpgrades,
                formulaId,
                formula,
                AccuracyLevel.USER_DEFINED
        );
    }
}
