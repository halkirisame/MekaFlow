package com.mekaflow.neoforge.provider;

import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;

import java.util.List;
import java.util.Objects;

/**
 * Stage B enrichment output: a process specification plus optionally refined input/output slots.
 *
 * <p>Providers that only supply FE/time metadata return the original Stage A slots unchanged.
 * Providers such as AE2's inscriber may additionally rewrite catalyst flags or probabilistic
 * byproduct chances. {@code priorityScoreBonus} lets a provider express an extra preference when
 * several producers for the same resource are merged into the recipe index.</p>
 */
public record EnrichedRecipe(
        ProcessSpec processSpec,
        List<IngredientSlot> inputs,
        List<OutputSlot> outputs,
        int priorityScoreBonus
) {
    public EnrichedRecipe {
        processSpec = processSpec == null ? ProcessSpec.unknown() : processSpec;
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        outputs = outputs == null ? List.of() : List.copyOf(outputs);
    }

    public static EnrichedRecipe unknown(RecipeContext context) {
        Objects.requireNonNull(context, "context");
        return new EnrichedRecipe(ProcessSpec.unknown(), context.inputs(), context.outputs(), 0);
    }

    public static EnrichedRecipe of(ProcessSpec processSpec, RecipeContext context) {
        Objects.requireNonNull(context, "context");
        return new EnrichedRecipe(processSpec, context.inputs(), context.outputs(), 0);
    }

    /** No outputs: the source adapters leave the recipe out of the index. */
    public static EnrichedRecipe dropped(RecipeContext context) {
        Objects.requireNonNull(context, "context");
        return new EnrichedRecipe(ProcessSpec.unknown(), context.inputs(), List.of(), 0);
    }

    public EnrichedRecipe withPriorityScoreBonus(int bonus) {
        return new EnrichedRecipe(processSpec, inputs, outputs, bonus);
    }
}
