package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A single input slot of a recipe, supporting tag alternatives, consumption probability,
 * secondary-chemical scaling (e.g. Mekanism Gas Upgrade), non-consumed catalysts (e.g. AE2 presses; a consumption
 * chance of zero becomes a catalyst, so {@link #catalyst()} alone tells what is not consumed),
 * and items left behind when a candidate is consumed (a water bucket leaves an empty bucket).
 *
 * @param remainders per candidate, what one consumed unit of it leaves behind; candidates absent leave nothing
 */
public record IngredientSlot(
        List<ResourceKey> candidates,
        String tagId,
        BigRational amount,
        BigRational chance,
        boolean catalyst,
        boolean affectedBySecondaryUpgrade,
        Map<ResourceKey, Remainder> remainders
) {
    /** What one consumed unit of a candidate leaves behind. */
    public record Remainder(ResourceKey resource, BigRational amountPerUnit) {
        public Remainder {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(amountPerUnit, "amountPerUnit");
            if (!amountPerUnit.isPositive()) {
                throw new IllegalArgumentException("Remainder amountPerUnit must be positive");
            }
        }

        public static Remainder of(ResourceKey resource) {
            return new Remainder(resource, BigRational.ONE);
        }
    }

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
        if (chance.isZero()) {
            // Never consumed: the one way to say so is a catalyst
            catalyst = true;
            chance = BigRational.ONE;
        }
        if (remainders == null || remainders.isEmpty()) {
            remainders = Map.of();
        } else {
            Map<ResourceKey, Remainder> kept = new LinkedHashMap<>();
            for (ResourceKey candidate : candidates) {
                Remainder remainder = remainders.get(candidate);
                if (remainder != null) {
                    kept.put(candidate, remainder);
                }
            }
            remainders = Collections.unmodifiableMap(kept);
        }
    }

    public IngredientSlot(List<ResourceKey> candidates, String tagId, BigRational amount, BigRational chance,
                          boolean catalyst, boolean affectedBySecondaryUpgrade) {
        this(candidates, tagId, amount, chance, catalyst, affectedBySecondaryUpgrade, Map.of());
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

    public IngredientSlot withRemainders(Map<ResourceKey, Remainder> newRemainders) {
        return new IngredientSlot(candidates, tagId, amount, chance, catalyst, affectedBySecondaryUpgrade,
                newRemainders);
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

    /**
     * What consuming {@code consumedAmount} of {@code candidate} leaves behind, or null when nothing.
     * A catalyst is not consumed and leaves nothing.
     */
    public OutputSlot remainderOf(ResourceKey candidate, BigRational consumedAmount) {
        if (catalyst || consumedAmount == null || !consumedAmount.isPositive()) {
            return null;
        }
        Remainder remainder = remainders.get(candidate);
        if (remainder == null) {
            return null;
        }
        return OutputSlot.of(remainder.resource(), consumedAmount.multiply(remainder.amountPerUnit()));
    }

    /**
     * Order-independent key of what this slot takes: every candidate (sorted), amount, chance, catalyst and
     * remainders. Two slots with the same key take the same materials.
     */
    public String canonicalKey() {
        List<String> ids = new ArrayList<>(candidates.size());
        for (ResourceKey candidate : candidates) {
            Remainder remainder = remainders.get(candidate);
            ids.add(remainder == null
                    ? candidate.canonicalId()
                    : candidate.canonicalId() + '>' + remainder.resource().canonicalId()
                            + '*' + remainder.amountPerUnit().toExactString());
        }
        Collections.sort(ids);
        return String.join(",", ids) + '*' + amount.toExactString()
                + '@' + chance.toExactString() + (catalyst ? ":C" : "");
    }
}
