package com.mekaflow.neoforge.extract;

import com.mekaflow.core.model.NormalizedRecipe;

import java.util.List;

/**
 * Incremental client-thread recipe snapshot driver.
 *
 * <p>Kept free of JEI/EMI types so {@link UnifiedRecipeCollector} can drive time-sliced collection
 * without referencing optional viewer classes in its own fields or signatures.</p>
 */
interface RecipeSnapshotStepper {

    /**
     * Advances extraction on the client thread for up to {@code budgetNanos}.
     *
     * @return {@code true} when collection has finished or aborted; {@code false} when more slices
     *         are needed.
     */
    boolean step(long budgetNanos);

    boolean isAborted();

    List<NormalizedRecipe> results();

    int skippedCategories();

    int skippedRecipes();
}
