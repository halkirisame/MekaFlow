package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.List;
import java.util.Objects;

/**
 * A single input slot of a recipe, supporting tag alternatives, consumption probability,
 * secondary-chemical scaling (e.g. Mekanism Gas Upgrade), and non-consumed catalysts (e.g. AE2 presses).
 */
public record IngredientSlot(
        List<ResourceKey> candidates,
        String tagId,
        BigRational amount,
        BigRational chance,
        boolean catalyst,
        boolean affectedBySecondaryUpgrade
) {
    public IngredientSlot {
        Objects.requireNonNull(candidates, "candidates");
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException("IngredientSlot must have at least one candidate");
        }
        candidates = List.copyOf(candidates);
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("IngredientSlot amount must be positive");
        }
        Objects.requireNonNull(chance, "chance");
        if (chance.isNegative() || chance.compareTo(BigRational.ONE) > 0) {
            throw new IllegalArgumentException("IngredientSlot chance must be in [0, 1]");
        }
    }

    public static IngredientSlot of(ResourceKey key, BigRational amount) {
        return new IngredientSlot(List.of(key), null, amount, BigRational.ONE, false, false);
    }

    public static IngredientSlot of(ResourceKey key, long amount) {
        return of(key, BigRational.of(amount));
    }

    public static IngredientSlot secondaryChemical(ResourceKey key, BigRational amount) {
        return new IngredientSlot(List.of(key), null, amount, BigRational.ONE, false, true);
    }

    public static IngredientSlot catalystOf(ResourceKey key) {
        return new IngredientSlot(List.of(key), null, BigRational.ONE, BigRational.ONE, true, false);
    }

    public static IngredientSlot tag(String tagId, List<ResourceKey> candidates, BigRational amount) {
        return new IngredientSlot(candidates, tagId, amount, BigRational.ONE, false, false);
    }

    public ResourceKey primaryCandidate() {
        return candidates.get(0);
    }

    public BigRational effectiveAmountPerCraft(BigRational secondaryMultiplier) {
        if (catalyst) {
            return BigRational.ZERO;
        }
        BigRational base = amount.multiply(chance);
        if (affectedBySecondaryUpgrade && secondaryMultiplier != null) {
            return base.multiply(secondaryMultiplier);
        }
        return base;
    }
}
