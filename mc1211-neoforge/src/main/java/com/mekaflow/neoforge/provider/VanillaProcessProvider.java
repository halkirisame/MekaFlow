package com.mekaflow.neoforge.provider;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.ProcessSpec;

import java.util.Map;
import java.util.Objects;

/**
 * Baseline FE/time metadata for vanilla recipe categories.
 *
 * <p>Vanilla processing consumes no FE. Grinding/smelting-like machines use their fixed
 * processing durations while crafting-table-like categories complete in a single tick.</p>
 */
public final class VanillaProcessProvider implements ModProcessProvider {

    public static final String PROVIDER_ID = "vanilla";
    public static final int PRIORITY = 100;

    private static final Map<String, ProcessSpec> SPECS = Map.of(
            "minecraft:crafting", ProcessSpec.instant(),
            "minecraft:smelting", ProcessSpec.simple(
                    BigRational.of(200L), BigRational.ZERO, AccuracyLevel.EXACT),
            "minecraft:furnace", ProcessSpec.simple(
                    BigRational.of(200L), BigRational.ZERO, AccuracyLevel.EXACT),
            "minecraft:blasting", ProcessSpec.simple(
                    BigRational.of(100L), BigRational.ZERO, AccuracyLevel.EXACT),
            "minecraft:smoking", ProcessSpec.simple(
                    BigRational.of(100L), BigRational.ZERO, AccuracyLevel.EXACT),
            "minecraft:campfire", ProcessSpec.simple(
                    BigRational.of(600L), BigRational.ZERO, AccuracyLevel.EXACT),
            "minecraft:stonecutting", ProcessSpec.instant(),
            "minecraft:smithing", ProcessSpec.instant()
    );

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public boolean supports(RecipeContext context) {
        return context != null && SPECS.containsKey(context.categoryId());
    }

    @Override
    public EnrichedRecipe enrich(RecipeContext context) {
        Objects.requireNonNull(context, "context");
        ProcessSpec spec = SPECS.get(context.categoryId());
        return spec == null ? EnrichedRecipe.unknown(context) : EnrichedRecipe.of(spec, context);
    }
}
