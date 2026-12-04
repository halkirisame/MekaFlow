package com.mekaflow.neoforge.provider;

/**
 * Stage B SPI implemented by every mod-specific processing calculator.
 *
 * <p>Providers are evaluated in descending {@link #priority()} order. The first provider whose
 * {@link #supports(RecipeContext)} returns {@code true} becomes authoritative for that recipe.
 * Implementations must not throw for recipes they do not recognize; returning {@code false} from
 * {@code supports} is the normal "not mine" path.</p>
 */
public interface ModProcessProvider {

    /**
     * Stable identifier used for logging and diagnostics.
     */
    String providerId();

    /**
     * Higher values win earlier. Reference values: JSON overrides=400, AME=300,
     * Mekanism/AE2=200, vanilla=100, JSON profiles=50.
     */
    int priority();

    boolean supports(RecipeContext context);

    EnrichedRecipe enrich(RecipeContext context);
}
