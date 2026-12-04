package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.Objects;

/**
 * A single output slot of a recipe, supporting probabilistic byproducts.
 */
public record OutputSlot(
        ResourceKey resource,
        BigRational amount,
        BigRational chance
) {
    public OutputSlot {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("OutputSlot amount must be positive");
        }
        Objects.requireNonNull(chance, "chance");
        if (!chance.isPositive() || chance.compareTo(BigRational.ONE) > 0) {
            throw new IllegalArgumentException("OutputSlot chance must be in (0, 1]");
        }
    }

    public static OutputSlot of(ResourceKey resource, BigRational amount) {
        return new OutputSlot(resource, amount, BigRational.ONE);
    }

    public static OutputSlot of(ResourceKey resource, long amount) {
        return new OutputSlot(resource, BigRational.of(amount), BigRational.ONE);
    }

    public static OutputSlot withChance(ResourceKey resource, BigRational amount, BigRational chance) {
        return new OutputSlot(resource, amount, chance);
    }

    public BigRational expectedAmountPerCraft() {
        return amount.multiply(chance);
    }
}
