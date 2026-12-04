package com.mekaflow.neoforge.provider;

/**
 * Stage B post-processing SPI that corrects a recipe's input/output slots independently of which
 * {@link ModProcessProvider} supplied its FE/time metadata.
 *
 * <p>Every registered augmenter whose {@link #supports(RecipeContext)} returns {@code true} is
 * applied, in registration order, after provider enrichment. Use it for facts about what a recipe
 * consumes that must survive JSON overrides and manual timing edits.</p>
 */
public interface RecipeInputAugmenter {

    /**
     * Stable identifier used for logging and diagnostics.
     */
    String augmenterId();

    boolean supports(RecipeContext context);

    /**
     * Returns the recipe with corrected slots. Implementations keep {@code processSpec} and
     * {@code priorityScoreBonus} of {@code enriched} unchanged.
     */
    EnrichedRecipe augment(RecipeContext context, EnrichedRecipe enriched);
}
