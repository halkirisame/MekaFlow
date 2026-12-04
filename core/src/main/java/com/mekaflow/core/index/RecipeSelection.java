package com.mekaflow.core.index;

import com.mekaflow.core.model.NormalizedRecipe;

import java.util.Objects;
import java.util.Optional;

/**
 * Result of automatic recipe selection for one chart node.
 *
 * @param recipe  the chosen producer; empty when the resource should be a raw material
 * @param outcome why this recipe (or none) was chosen
 */
public record RecipeSelection(Optional<NormalizedRecipe> recipe, Outcome outcome) {

    public RecipeSelection {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(outcome, "outcome");
    }

    public static RecipeSelection none(Outcome outcome) {
        return new RecipeSelection(Optional.empty(), outcome);
    }

    public static RecipeSelection of(NormalizedRecipe recipe, Outcome outcome) {
        return new RecipeSelection(Optional.of(recipe), outcome);
    }

    public enum Outcome {
        /** No usable producer (none known, or only direct self-conversions). */
        NO_PRODUCER,
        /** The user pinned this recipe. */
        OVERRIDE,
        /** A producer whose inputs do not loop back was chosen. */
        ACYCLIC,
        /** Every producer loops back; one whose loop takes outside input was chosen (feedback cycle). */
        FEEDBACK_LOOP,
        /** Every producer loops back through conversions only; the resource is treated as raw. */
        CONVERSION_LOOP
    }
}
