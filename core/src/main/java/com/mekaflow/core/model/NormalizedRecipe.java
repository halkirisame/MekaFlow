package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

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
     * Order-independent key of the materials taken: every slot's {@link IngredientSlot#canonicalKey()}, sorted.
     */
    public String inputsKey() {
        List<String> slots = new ArrayList<>(inputs.size());
        for (IngredientSlot slot : inputs) {
            slots.add(slot.canonicalKey());
        }
        Collections.sort(slots);
        return String.join(";", slots);
    }

    /**
     * Normalized IO signature used to deduplicate identical recipes collected from both JEI and EMI, and hashed
     * into synthetic recipe ids. Slot order aside, it holds every input candidate, amount, chance, catalyst and
     * remainder ({@link #inputsKey()}) and every output with its amount and chance.
     */
    public String ioSignature() {
        List<String> outs = new ArrayList<>(outputs.size());
        for (OutputSlot slot : outputs) {
            outs.add(slot.resource().canonicalId()
                    + '*' + slot.amount().toExactString()
                    + '@' + slot.chance().toExactString());
        }
        Collections.sort(outs);
        return categoryId + "|in:" + inputsKey() + "|out:" + String.join(";", outs);
    }

    /**
     * Coarser IO signature ignoring output chances and input remainders, used only to merge the same
     * recipe reported by two different source adapters (e.g. JEI without chance/remainder vs EMI with them).
     */
    public String crossAdapterIoSignature() {
        List<String> ins = new ArrayList<>(inputs.size());
        for (IngredientSlot slot : inputs) {
            List<String> cands = new ArrayList<>(slot.candidates().size());
            for (ResourceKey c : slot.candidates()) {
                cands.add(c.canonicalId());
            }
            Collections.sort(cands);
            ins.add(String.join(",", cands) + '*' + slot.amount().toExactString() + (slot.catalyst() ? ":C" : ""));
        }
        Collections.sort(ins);
        List<String> outs = new ArrayList<>(outputs.size());
        for (OutputSlot slot : outputs) {
            outs.add(slot.resource().canonicalId() + '*' + slot.amount().toExactString());
        }
        Collections.sort(outs);
        return categoryId + "|in:" + String.join(";", ins) + "|out:" + String.join(";", outs);
    }

    public NormalizedRecipe withRecipeId(String newRecipeId) {
        if (Objects.equals(this.recipeId, newRecipeId)) {
            return this;
        }
        return new NormalizedRecipe(newRecipeId, categoryId, machineDisplayName, machineIconKey,
                inputs, outputs, processSpec, sourceAdapter, priorityScore);
    }

    public NormalizedRecipe withMachineIconKey(ResourceKey newMachineIconKey) {
        if (Objects.equals(this.machineIconKey, newMachineIconKey)) {
            return this;
        }
        return new NormalizedRecipe(recipeId, categoryId, machineDisplayName, newMachineIconKey,
                inputs, outputs, processSpec, sourceAdapter, priorityScore);
    }
}
