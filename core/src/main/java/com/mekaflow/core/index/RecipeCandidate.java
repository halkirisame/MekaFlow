package com.mekaflow.core.index;

import com.mekaflow.core.model.NormalizedRecipe;

import java.util.Objects;
import java.util.OptionalInt;

/**
 * One producer of a resource, assessed against the chart path that leads to it.
 *
 * @param recipe       the producer
 * @param loop         whether consuming this recipe's inputs leads back to the resource or one of its ancestors
 * @param tier         machine-depth class among the producers of the same resource
 * @param recipeSteps  steps from raw materials to this recipe's output (empty when unreachable outside loops)
 * @param machineLevel steps from raw materials to the recipe's machine (empty when unknown)
 */
public record RecipeCandidate(
        NormalizedRecipe recipe,
        LoopStatus loop,
        RecipeTier tier,
        OptionalInt recipeSteps,
        OptionalInt machineLevel
) {
    public RecipeCandidate {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(loop, "loop");
        Objects.requireNonNull(tier, "tier");
        Objects.requireNonNull(recipeSteps, "recipeSteps");
        Objects.requireNonNull(machineLevel, "machineLevel");
    }

    public boolean loops() {
        return loop != LoopStatus.NONE;
    }

    public enum LoopStatus {
        /** Every consumed input can be made without the resource and its ancestors. */
        NONE,
        /** Loops back, but the loop also takes inputs from outside; drawn as a feedback cycle. */
        FEEDBACK,
        /** Loops back through conversions only, with no outside input; the resource is treated as raw. */
        CONVERSION
    }
}
