package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Mod-agnostic canonical recipe representation produced by Stage A (JEI/EMI) and enriched by Stage B providers.
 */
public record NormalizedRecipe(
        String recipeId,
        String categoryId,
        String machineDisplayName,
        ResourceKey machineIconKey,
        List<IngredientSlot> inputs,
        List<OutputSlot> outputs,
        ProcessSpec processSpec,
        String sourceAdapter,
        int priorityScore
) {
    public NormalizedRecipe {
        Objects.requireNonNull(recipeId, "recipeId");
        Objects.requireNonNull(categoryId, "categoryId");
        machineDisplayName = (machineDisplayName == null || machineDisplayName.isBlank())
                ? categoryId : machineDisplayName;
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        outputs = outputs == null ? List.of() : List.copyOf(outputs);
        processSpec = processSpec == null ? ProcessSpec.unknown() : processSpec;
        sourceAdapter = sourceAdapter == null ? "unknown" : sourceAdapter;
    }

    public Optional<OutputSlot> findOutput(ResourceKey target) {
        for (OutputSlot slot : outputs) {
            if (slot.resource().equals(target)) {
                return Optional.of(slot);
            }
        }
        return Optional.empty();
    }

    public BigRational expectedOutputOf(ResourceKey target) {
        BigRational sum = BigRational.ZERO;
        for (OutputSlot slot : outputs) {
            if (slot.resource().equals(target)) {
                sum = sum.add(slot.expectedAmountPerCraft());
            }
        }
        return sum;
    }

    public boolean consumes(ResourceKey resource) {
        for (IngredientSlot slot : inputs) {
            if (slot.candidates().contains(resource)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Normalized IO signature used to deduplicate identical recipes collected from both JEI and EMI.
     */
    public String ioSignature() {
        StringBuilder sb = new StringBuilder();
        sb.append(categoryId).append("|in:");
        for (IngredientSlot slot : inputs) {
            sb.append(slot.primaryCandidate().canonicalId())
                    .append('*').append(slot.amount().toExactString())
                    .append(slot.catalyst() ? ":C;" : ";");
        }
        sb.append("|out:");
        for (OutputSlot slot : outputs) {
            sb.append(slot.resource().canonicalId())
                    .append('*').append(slot.amount().toExactString())
                    .append('@').append(slot.chance().toExactString())
                    .append(';');
        }
        return sb.toString();
    }
}
