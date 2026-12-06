package com.mekaflow.neoforge.extract;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import com.mekaflow.neoforge.provider.EnrichedRecipe;
import com.mekaflow.neoforge.provider.ProcessProviderRegistry;
import com.mekaflow.neoforge.provider.RecipeContext;
import com.mojang.logging.LogUtils;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.recipe.EmiRecipeManager;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Extracts every recipe known to EMI into the MekaFlow canonical recipe model.
 *
 * <p>EMI exposes structured inputs, catalysts, outputs, probabilities and backing recipes, so
 * this adapter is deliberately lossless wherever the public API allows it.</p>
 */
public final class EmiSourceAdapter {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int BASE_PRIORITY_SCORE = 20;
    private static volatile int lastCollectedRawCount = -1;

    private EmiSourceAdapter() {
    }

    public static void resetCollectedCount() {
        lastCollectedRawCount = -1;
    }

    public static boolean isIndexStale() {
        int previous = lastCollectedRawCount;
        if (previous < 0) {
            return false;
        }
        int current = countRecipes();
        return current >= 0 && current != previous;
    }

    private static int countRecipes() {
        try {
            EmiRecipeManager manager = EmiApi.getRecipeManager();
            if (manager == null) {
                return -1;
            }
            List<EmiRecipeCategory> categories = manager.getCategories();
            if (categories == null) {
                return -1;
            }
            int total = 0;
            for (EmiRecipeCategory category : categories) {
                List<EmiRecipe> recipes = manager.getRecipes(category);
                if (recipes != null) {
                    total += recipes.size();
                }
            }
            return total;
        } catch (RuntimeException | LinkageError exception) {
            return -1;
        }
    }

    public static List<NormalizedRecipe> collect() {
        return collectInto(new int[2]);
    }

    /**
     * Collects EMI recipes while accumulating skipped category and recipe counts into
     * {@code skippedCounts} ({@code [0] = skippedCategories}, {@code [1] = skippedRecipes}).
     */
    static List<NormalizedRecipe> collectInto(int[] skippedCounts) {
        EmiRecipeManager manager;
        List<EmiRecipeCategory> categories;
        try {
            manager = EmiApi.getRecipeManager();
            if (manager == null) {
                return List.of();
            }
            categories = manager.getCategories();
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("EMI recipe manager is not available; keeping the previous index", exception);
            return List.of();
        }
        if (categories == null) {
            return List.of();
        }

        List<NormalizedRecipe> results = new ArrayList<>();
        int rawTotal = 0;
        for (EmiRecipeCategory category : categories) {
            try {
                List<EmiRecipe> raw = manager.getRecipes(category);
                if (raw != null) {
                    rawTotal += raw.size();
                }
                results.addAll(collectCategory(manager, category, skippedCounts));
            } catch (RuntimeException | LinkageError exception) {
                skippedCounts[0]++;
                LOGGER.debug("Skipping EMI category after extraction failure", exception);
            }
        }
        lastCollectedRawCount = rawTotal;
        return results;
    }

    private static List<NormalizedRecipe> collectCategory(EmiRecipeManager manager,
                                                           EmiRecipeCategory category,
                                                           int[] skippedCounts) {
        String categoryId = categoryId(category);
        String machineName = machineName(category, categoryId);
        ResourceKey machineIcon = resolveMachineIcon(manager, category, categoryId, machineName);
        List<EmiRecipe> recipes = manager.getRecipes(category);
        if (recipes == null || recipes.isEmpty()) {
            return List.of();
        }

        List<NormalizedRecipe> results = new ArrayList<>(recipes.size());
        for (EmiRecipe recipe : recipes) {
            if (recipe == null) {
                continue;
            }
            try {
                if (!recipe.supportsRecipeTree()) {
                    continue;
                }
                Extraction extraction = extractSlots(recipe);
                if (extraction.outputs().isEmpty()) {
                    continue;
                }
                String recipeId = recipeId(recipe, categoryId, machineIcon, extraction);
                Object rawRecipe = recipe.getBackingRecipe();
                if (rawRecipe instanceof net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
                    rawRecipe = holder.value();
                }
                RecipeContext context = new RecipeContext(
                        recipeId,
                        categoryId,
                        machineName,
                        machineIcon,
                        rawRecipe,
                        extraction.inputs(),
                        extraction.outputs()
                );
                EnrichedRecipe enriched = ProcessProviderRegistry.enrich(context);
                if (enriched.outputs().isEmpty()) {
                    continue;
                }
                results.add(new NormalizedRecipe(
                        recipeId,
                        categoryId,
                        machineName,
                        machineIcon,
                        enriched.inputs(),
                        enriched.outputs(),
                        enriched.processSpec(),
                        "emi",
                        BASE_PRIORITY_SCORE + enriched.priorityScoreBonus()
                ));
            } catch (RuntimeException | LinkageError exception) {
                skippedCounts[1]++;
                LOGGER.debug("Skipping EMI recipe in {} after extraction failure",
                        categoryId, exception);
            }
        }
        return results;
    }

    private static String categoryId(EmiRecipeCategory category) {
        ResourceLocation id = category == null ? null : category.getId();
        return id == null ? "emi:unknown" : id.toString();
    }

    private static String machineName(EmiRecipeCategory category, String fallback) {
        if (category == null || category.getName() == null) {
            return fallback;
        }
        String name = category.getName().getString();
        return name.isBlank() ? fallback : name;
    }

    private static ResourceKey resolveMachineIcon(EmiRecipeManager manager,
                                                   EmiRecipeCategory category,
                                                   String categoryId,
                                                   String machineName) {
        try {
            List<EmiIngredient> workstations = manager.getWorkstations(category);
            if (workstations != null) {
                List<ResourceKey> candidates = new ArrayList<>();
                for (EmiIngredient workstation : workstations) {
                    if (workstation == null || workstation.isEmpty()) {
                        continue;
                    }
                    for (EmiStack stack : workstation.getEmiStacks()) {
                        convertEmiStack(stack).ifPresent(c -> candidates.add(c.key()));
                    }
                }
                ResourceKey preferred = com.mekaflow.core.index.RecipeGraphIndex
                        .selectPreferredMachineIcon(categoryId, candidates);
                if (preferred != null) {
                    return preferred;
                }
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to resolve an EMI workstation icon for {}", categoryId, exception);
        }
        return new ResourceKey(ResourceKind.CUSTOM, categoryId, "", machineName);
    }

    private static String recipeId(EmiRecipe recipe,
                                   String categoryId,
                                   ResourceKey machineIcon,
                                   Extraction extraction) {
        ResourceLocation id = recipe.getId();
        if (id != null) {
            return id.toString();
        }
        NormalizedRecipe provisional = new NormalizedRecipe(
                "emi:synthetic",
                categoryId,
                categoryId,
                machineIcon,
                extraction.inputs(),
                extraction.outputs(),
                ProcessSpec.unknown(),
                "emi",
                0
        );
        return "emi:" + categoryId + "#" + IngredientKeyMapper.shortHash(provisional.ioSignature());
    }

    private static Extraction extractSlots(EmiRecipe recipe) {
        Map<InputKey, InputAggregate> inputs = new LinkedHashMap<>();
        Map<OutputKey, OutputAggregate> outputs = new LinkedHashMap<>();

        List<EmiIngredient> inputIngredients = recipe.getInputs();
        if (inputIngredients != null) {
            for (EmiIngredient ingredient : inputIngredients) {
                collectInput(ingredient, false, inputs);
            }
        }
        List<EmiIngredient> catalysts = recipe.getCatalysts();
        if (catalysts != null) {
            for (EmiIngredient ingredient : catalysts) {
                collectInput(ingredient, true, inputs);
            }
        }
        List<EmiStack> outputStacks = recipe.getOutputs();
        if (outputStacks != null) {
            for (EmiStack stack : outputStacks) {
                collectOutput(stack, outputs);
            }
        }

        List<IngredientSlot> inputSlots = new ArrayList<>(inputs.size());
        for (Map.Entry<InputKey, InputAggregate> entry : inputs.entrySet()) {
            inputSlots.add(entry.getValue().toSlot(entry.getKey()));
        }
        List<OutputSlot> outputSlots = new ArrayList<>(outputs.size());
        for (Map.Entry<OutputKey, OutputAggregate> entry : outputs.entrySet()) {
            outputSlots.add(entry.getValue().toSlot(entry.getKey()));
        }
        return new Extraction(inputSlots, outputSlots);
    }

    private static void collectInput(EmiIngredient ingredient,
                                     boolean catalyst,
                                     Map<InputKey, InputAggregate> inputs) {
        if (ingredient == null || ingredient.isEmpty()) {
            return;
        }
        List<EmiStack> stacks = ingredient.getEmiStacks();
        if (stacks == null || stacks.isEmpty()) {
            return;
        }
        BigRational amount = positiveAmount(ingredient.getAmount());
        BigRational rawChance = clampInputChance(ingredient.getChance());
        boolean effectiveCatalyst = catalyst || rawChance.isZero();
        BigRational effectiveChance = effectiveCatalyst ? BigRational.ONE : rawChance;
        List<ResourceKey> candidates = new ArrayList<>();
        Map<ResourceKey, IngredientSlot.Remainder> remainders = new LinkedHashMap<>();
        for (EmiStack stack : stacks) {
            Optional<IngredientKeyMapper.Conversion> conversion = convertEmiStack(stack);
            if (conversion.isPresent() && !candidates.contains(conversion.get().key())) {
                candidates.add(conversion.get().key());
                if (!effectiveCatalyst) {
                    remainderOf(stack).ifPresent(left -> remainders.put(conversion.get().key(), left));
                }
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        String tagId = TagIngredientAccess.tagId(ingredient);
        InputKey key = new InputKey(List.copyOf(candidates), tagId, effectiveCatalyst, effectiveChance);
        inputs.computeIfAbsent(key, ignored -> new InputAggregate()).add(amount, remainders);
    }

    /** What one consumed unit of the stack leaves behind, from {@link EmiStack#getRemainder()}. */
    private static Optional<IngredientSlot.Remainder> remainderOf(EmiStack stack) {
        EmiStack left = stack.getRemainder();
        if (left == null || left.isEmpty()) {
            return Optional.empty();
        }
        return convertEmiStack(left).map(conversion -> new IngredientSlot.Remainder(
                conversion.key(), conversion.amount().divide(positiveAmount(stack.getAmount()))));
    }

    private static void collectOutput(EmiStack stack, Map<OutputKey, OutputAggregate> outputs) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        float rawChance = stack.getChance();
        if (Float.isFinite(rawChance) && rawChance <= 0.0F) {
            return;
        }
        Optional<IngredientKeyMapper.Conversion> conversion = convertEmiStack(stack);
        if (conversion.isEmpty()) {
            return;
        }
        BigRational amount = positiveAmount(stack.getAmount());
        BigRational chance = clampOutputChance(rawChance);
        OutputKey key = new OutputKey(conversion.get().key(), chance);
        outputs.computeIfAbsent(key, ignored -> new OutputAggregate()).add(amount);
    }

    private static Optional<IngredientKeyMapper.Conversion> convertEmiStack(EmiStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        BigRational amount = positiveAmount(stack.getAmount());
        ItemStack itemStack = stack.getItemStack();
        if (itemStack != null && !itemStack.isEmpty()) {
            Optional<IngredientKeyMapper.Conversion> item = IngredientKeyMapper.fromItemStack(itemStack);
            if (item.isPresent()) {
                return Optional.of(new IngredientKeyMapper.Conversion(item.get().key(), amount));
            }
        }
        if (ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            Optional<IngredientKeyMapper.Conversion> chemical =
                    IngredientKeyMapper.fromMekanismChemical(stack.getKey());
            if (chemical.isPresent()) {
                return Optional.of(new IngredientKeyMapper.Conversion(chemical.get().key(), amount));
            }
        }
        ResourceLocation id = stack.getId();
        if (id == null) {
            return Optional.empty();
        }
        String displayName = stack.getName() == null ? id.toString() : stack.getName().getString();
        if (displayName.isBlank()) {
            displayName = id.toString();
        }
        ResourceKind kind = stack.getKey() instanceof Fluid
                || stack.getKey() instanceof FluidStack
                ? ResourceKind.FLUID
                : ResourceKind.CUSTOM;
        return Optional.of(new IngredientKeyMapper.Conversion(
                new ResourceKey(kind, id.toString(), "", displayName),
                amount
        ));
    }

    private static BigRational positiveAmount(long amount) {
        return BigRational.of(Math.max(1L, amount));
    }

    private static BigRational clampInputChance(float chance) {
        if (!Float.isFinite(chance) || chance >= 1.0F) {
            return BigRational.ONE;
        }
        if (chance <= 0.0F) {
            return BigRational.ZERO;
        }
        return BigRational.ofDouble(chance);
    }

    private static BigRational clampOutputChance(float chance) {
        if (!Float.isFinite(chance) || chance >= 1.0F) {
            return BigRational.ONE;
        }
        return BigRational.ofDouble(chance);
    }

    private record Extraction(List<IngredientSlot> inputs, List<OutputSlot> outputs) {

        private Extraction {
            inputs = List.copyOf(inputs);
            outputs = List.copyOf(outputs);
        }
    }

    private record InputKey(List<ResourceKey> candidates,
                            String tagId,
                            boolean catalyst,
                            BigRational chance) {

        private InputKey {
            candidates = List.copyOf(candidates);
        }
    }

    private record OutputKey(ResourceKey resource, BigRational chance) {
    }

    private static final class InputAggregate {

        private BigRational amount = BigRational.ZERO;
        private final Map<ResourceKey, IngredientSlot.Remainder> remainders = new LinkedHashMap<>();

        private void add(BigRational value, Map<ResourceKey, IngredientSlot.Remainder> slotRemainders) {
            amount = amount.add(value);
            slotRemainders.forEach(remainders::putIfAbsent);
        }

        private IngredientSlot toSlot(InputKey key) {
            return new IngredientSlot(
                    key.candidates(),
                    key.tagId(),
                    amount,
                    key.chance(),
                    key.catalyst(),
                    false,
                    remainders
            );
        }
    }

    private static final class OutputAggregate {

        private BigRational amount = BigRational.ZERO;

        private void add(BigRational value) {
            amount = amount.add(value);
        }

        private OutputSlot toSlot(OutputKey key) {
            return OutputSlot.withChance(key.resource(), amount, key.chance());
        }
    }

    /**
     * EMI's tag ingredient type is public but not part of the published API jar, so its tag key
     * is read reflectively. The reflective lookup is only referenced when EMI is installed.
     */
    private static final class TagIngredientAccess {

        private static final Class<?> TAG_CLASS;
        private static final Field TAG_KEY_FIELD;

        static {
            Class<?> tagClass = null;
            Field keyField = null;
            try {
                tagClass = Class.forName("dev.emi.emi.api.stack.TagEmiIngredient");
                keyField = tagClass.getField("key");
            } catch (ReflectiveOperationException | LinkageError exception) {
                tagClass = null;
                keyField = null;
            }
            TAG_CLASS = tagClass;
            TAG_KEY_FIELD = keyField;
        }

        private TagIngredientAccess() {
        }

        private static String tagId(EmiIngredient ingredient) {
            if (TAG_CLASS == null || TAG_KEY_FIELD == null || !TAG_CLASS.isInstance(ingredient)) {
                return null;
            }
            try {
                Object key = TAG_KEY_FIELD.get(ingredient);
                if (key instanceof TagKey<?> tagKey) {
                    return tagKey.location().toString();
                }
            } catch (IllegalAccessException exception) {
                LOGGER.debug("Unable to read an EMI tag key", exception);
            }
            return null;
        }
    }
}
