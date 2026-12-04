package com.mekaflow.neoforge.provider;

import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ResourceKey;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Immutable Stage A extraction result handed to Stage B process providers.
 *
 * <p>{@code rawRecipe} keeps the viewer-specific recipe object (a JEI recipe instance or an
 * EMI {@code getBackingRecipe()} result) so mod providers can inspect concrete recipe types
 * without making the common SPI depend on JEI or EMI classes.</p>
 */
public record RecipeContext(
        String recipeId,
        String categoryId,
        String machineDisplayName,
        ResourceKey machineIconKey,
        @Nullable Object rawRecipe,
        List<IngredientSlot> inputs,
        List<OutputSlot> outputs
) {
    public RecipeContext {
        Objects.requireNonNull(recipeId, "recipeId");
        Objects.requireNonNull(categoryId, "categoryId");
        machineDisplayName = (machineDisplayName == null || machineDisplayName.isBlank())
                ? categoryId
                : machineDisplayName;
        Objects.requireNonNull(machineIconKey, "machineIconKey");
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        outputs = outputs == null ? List.of() : List.copyOf(outputs);
    }
}
