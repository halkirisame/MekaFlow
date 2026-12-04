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
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Extracts every recipe known to JEI into the MekaFlow canonical recipe model.
 *
 * <p>JEI APIs are client-thread oriented. This adapter only snapshots slots and raw recipe
 * objects; the subsequent index construction happens on a worker thread in
 * {@link UnifiedRecipeCollector}.</p>
 */
public final class JeiSourceAdapter {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int BASE_PRIORITY_SCORE = 10;
    private static final Method SLOT_GET_TAG_KEY = resolveMethod(IRecipeSlotView.class, "getTagKey");
    private static final Method HELPER_GET_AMOUNT =
            resolveMethod(IIngredientHelper.class, "getAmount", Object.class);

    private JeiSourceAdapter() {
    }

    public static List<NormalizedRecipe> collect() {
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return List.of();
        }
        List<NormalizedRecipe> results = new ArrayList<>();
        try {
            IRecipeManager recipeManager = runtime.getRecipeManager();
            IIngredientManager ingredientManager = runtime.getIngredientManager();
            IFocusGroup emptyFocus = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
            List<IRecipeCategory<?>> categories = recipeManager.createRecipeCategoryLookup().get().toList();
            for (IRecipeCategory<?> category : categories) {
                try {
                    results.addAll(collectCategory(recipeManager, category, emptyFocus, ingredientManager));
                } catch (RuntimeException | LinkageError exception) {
                    LOGGER.debug("Skipping JEI category {} after extraction failure",
                            categoryId(category), exception);
                }
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("JEI recipe enumeration failed; keeping the previous index", exception);
        }
        return results;
    }

    private static <R> List<NormalizedRecipe> collectCategory(IRecipeManager recipeManager,
                                                               IRecipeCategory<R> category,
                                                               IFocusGroup emptyFocus,
                                                               IIngredientManager ingredientManager) {
        String categoryId = categoryId(category);
        String machineName = category.getTitle().getString();
        ResourceKey machineIcon = resolveMachineIcon(recipeManager, category, ingredientManager);
        List<R> recipes = recipeManager.createRecipeLookup(category.getRecipeType()).get().toList();
        List<NormalizedRecipe> results = new ArrayList<>(recipes.size());
        for (R recipe : recipes) {
            try {
                Optional<IRecipeLayoutDrawable<R>> layout =
                        recipeManager.createRecipeLayoutDrawable(category, recipe, emptyFocus);
                if (layout.isEmpty()) {
                    continue;
                }
                IRecipeSlotsView slotsView = layout.get().getRecipeSlotsView();
                Extraction extraction = extractSlots(slotsView, ingredientManager);
                if (extraction.outputs().isEmpty()) {
                    continue;
                }
                String recipeId = recipeId(category, recipe, categoryId, machineIcon, extraction);
                Object rawRecipe = recipe instanceof net.minecraft.world.item.crafting.RecipeHolder<?> holder
                        ? holder.value()
                        : recipe;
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
                        "jei",
                        BASE_PRIORITY_SCORE + enriched.priorityScoreBonus()
                ));
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.debug("Skipping JEI recipe in {} after extraction failure",
                        categoryId, exception);
            }
        }
        return results;
    }

    private static String categoryId(IRecipeCategory<?> category) {
        ResourceLocation uid = category.getRecipeType().getUid();
        return uid == null ? "jei:unknown" : uid.toString();
    }

    private static <R> ResourceKey resolveMachineIcon(IRecipeManager recipeManager,
                                                       IRecipeCategory<R> category,
                                                       IIngredientManager ingredientManager) {
        try {
            Optional<ITypedIngredient<?>> catalyst = recipeManager
                    .createRecipeCatalystLookup(category.getRecipeType())
                    .get()
                    .findFirst();
            if (catalyst.isPresent()) {
                Optional<IngredientKeyMapper.Conversion> conversion =
                        convertTypedIngredient(catalyst.get(), ingredientManager);
                if (conversion.isPresent()) {
                    return conversion.get().key();
                }
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to resolve a JEI catalyst icon for {}", categoryId(category), exception);
        }
        return fallbackMachineIcon(categoryId(category), category.getTitle().getString());
    }

    private static ResourceKey fallbackMachineIcon(String categoryId, String machineName) {
        String id = categoryId == null || categoryId.isBlank() ? "jei:unknown" : categoryId;
        return new ResourceKey(ResourceKind.CUSTOM, id, "", machineName);
    }

    private static <R> String recipeId(IRecipeCategory<R> category,
                                       R recipe,
                                       String categoryId,
                                       ResourceKey machineIcon,
                                       Extraction extraction) {
        ResourceLocation registryName = category.getRegistryName(recipe);
        if (registryName != null) {
            return registryName.toString();
        }
        NormalizedRecipe provisional = new NormalizedRecipe(
                "jei:synthetic",
                categoryId,
                categoryId,
                machineIcon,
                extraction.inputs(),
                extraction.outputs(),
                ProcessSpec.unknown(),
                "jei",
                0
        );
        return "jei:" + categoryId + "#" + IngredientKeyMapper.shortHash(provisional.ioSignature());
    }

    private static Extraction extractSlots(IRecipeSlotsView slotsView,
                                           IIngredientManager ingredientManager) {
        Map<InputKey, InputAggregate> inputs = new LinkedHashMap<>();
        Map<ResourceKey, OutputAggregate> outputs = new LinkedHashMap<>();

        for (IRecipeSlotView slotView : slotsView.getSlotViews()) {
            if (slotView.isEmpty()) {
                continue;
            }
            RecipeIngredientRole role = slotView.getRole();
            if (role == RecipeIngredientRole.OUTPUT) {
                collectOutputs(slotView, ingredientManager, outputs);
            } else if (role == RecipeIngredientRole.INPUT || role == RecipeIngredientRole.CATALYST) {
                collectInput(slotView, ingredientManager, inputs, role == RecipeIngredientRole.CATALYST);
            }
        }

        List<IngredientSlot> inputSlots = new ArrayList<>(inputs.size());
        for (Map.Entry<InputKey, InputAggregate> entry : inputs.entrySet()) {
            inputSlots.add(entry.getValue().toSlot(entry.getKey()));
        }
        List<OutputSlot> outputSlots = new ArrayList<>(outputs.size());
        for (Map.Entry<ResourceKey, OutputAggregate> entry : outputs.entrySet()) {
            outputSlots.add(entry.getValue().toSlot(entry.getKey()));
        }
        return new Extraction(inputSlots, outputSlots);
    }

    private static void collectInput(IRecipeSlotView slotView,
                                     IIngredientManager ingredientManager,
                                     Map<InputKey, InputAggregate> inputs,
                                     boolean catalyst) {
        List<ResourceKey> candidates = new ArrayList<>();
        BigRational amount = BigRational.ZERO;
        for (ITypedIngredient<?> typed : slotView.getAllIngredients().toList()) {
            Optional<IngredientKeyMapper.Conversion> conversion =
                    convertTypedIngredient(typed, ingredientManager);
            if (conversion.isEmpty()) {
                continue;
            }
            IngredientKeyMapper.Conversion mapped = conversion.get();
            if (!candidates.contains(mapped.key())) {
                candidates.add(mapped.key());
            }
            amount = amount.max(mapped.amount());
        }
        if (candidates.isEmpty()) {
            return;
        }
        if (!amount.isPositive()) {
            amount = BigRational.ONE;
        }
        String tagId = resolveSlotTagId(slotView);
        InputKey key = new InputKey(List.copyOf(candidates), tagId, catalyst);
        inputs.computeIfAbsent(key, ignored -> new InputAggregate()).add(amount);
    }

    private static void collectOutputs(IRecipeSlotView slotView,
                                       IIngredientManager ingredientManager,
                                       Map<ResourceKey, OutputAggregate> outputs) {
        Optional<ITypedIngredient<?>> displayed = slotView.getDisplayedIngredient();
        if (displayed.isPresent()) {
            Optional<IngredientKeyMapper.Conversion> mapped =
                    convertTypedIngredient(displayed.get(), ingredientManager);
            if (mapped.isPresent()) {
                IngredientKeyMapper.Conversion conversion = mapped.get();
                outputs.computeIfAbsent(conversion.key(), ignored -> new OutputAggregate())
                        .add(conversion.amount());
                return;
            }
        }
        for (ITypedIngredient<?> typed : slotView.getAllIngredients().toList()) {
            Optional<IngredientKeyMapper.Conversion> mapped =
                    convertTypedIngredient(typed, ingredientManager);
            if (mapped.isPresent()) {
                IngredientKeyMapper.Conversion conversion = mapped.get();
                outputs.computeIfAbsent(conversion.key(), ignored -> new OutputAggregate())
                        .add(conversion.amount());
                return;
            }
        }
    }

    private static Optional<IngredientKeyMapper.Conversion> convertTypedIngredient(
            ITypedIngredient<?> typed,
            IIngredientManager ingredientManager) {
        if (typed == null) {
            return Optional.empty();
        }
        Object value = typed.getIngredient();
        if (value instanceof ItemStack stack) {
            return IngredientKeyMapper.fromItemStack(stack);
        }
        if (value instanceof FluidStack stack) {
            return IngredientKeyMapper.fromFluidStack(stack);
        }
        if (ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            Optional<IngredientKeyMapper.Conversion> chemical =
                    IngredientKeyMapper.fromMekanismChemical(value);
            if (chemical.isPresent()) {
                return chemical;
            }
        }
        return convertCustomIngredient(value, ingredientManager);
    }

    private static Optional<IngredientKeyMapper.Conversion> convertCustomIngredient(
            Object value,
            IIngredientManager ingredientManager) {
        if (value == null) {
            return Optional.empty();
        }
        IIngredientHelper<Object> helper = ingredientManager.getIngredientHelper(value);
        ResourceLocation id = helper.getResourceLocation(value);
        if (id == null) {
            return Optional.empty();
        }
        String displayName = helper.getDisplayName(value);
        if (displayName == null || displayName.isBlank()) {
            displayName = id.toString();
        }
        long amount = resolveCustomAmount(helper, value);
        return Optional.of(new IngredientKeyMapper.Conversion(
                new ResourceKey(ResourceKind.CUSTOM, id.toString(), "", displayName),
                BigRational.of(amount)
        ));
    }

    private static Method resolveMethod(Class<?> owner, String name, Class<?>... parameterTypes) {
        try {
            return owner.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException | LinkageError exception) {
            return null;
        }
    }

    private static String resolveSlotTagId(IRecipeSlotView slotView) {
        if (SLOT_GET_TAG_KEY == null) {
            return null;
        }
        try {
            Object result = SLOT_GET_TAG_KEY.invoke(slotView);
            if (result instanceof Optional<?> optional && optional.isPresent()
                    && optional.get() instanceof TagKey<?> tagKey) {
                return tagKey.location().toString();
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            LOGGER.debug("Unable to read JEI slot tag key: {}", exception.getMessage());
        }
        return null;
    }

    private static long resolveCustomAmount(IIngredientHelper<Object> helper, Object value) {
        if (HELPER_GET_AMOUNT == null) {
            return 1L;
        }
        try {
            Object result = HELPER_GET_AMOUNT.invoke(helper, value);
            if (result instanceof Number number) {
                return Math.max(1L, number.longValue());
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            LOGGER.debug("Unable to read JEI custom ingredient amount: {}", exception.getMessage());
        }
        return 1L;
    }

    private record Extraction(List<IngredientSlot> inputs, List<OutputSlot> outputs) {

        private Extraction {
            inputs = List.copyOf(inputs);
            outputs = List.copyOf(outputs);
        }
    }

    private record InputKey(List<ResourceKey> candidates, String tagId, boolean catalyst) {

        private InputKey {
            candidates = List.copyOf(candidates);
        }
    }

    private static final class InputAggregate {

        private BigRational amount = BigRational.ZERO;

        private void add(BigRational value) {
            amount = amount.add(value);
        }

        private IngredientSlot toSlot(InputKey key) {
            return new IngredientSlot(
                    key.candidates(),
                    key.tagId(),
                    amount,
                    BigRational.ONE,
                    key.catalyst(),
                    false
            );
        }
    }

    private static final class OutputAggregate {

        private BigRational amount = BigRational.ZERO;

        private void add(BigRational value) {
            amount = amount.add(value);
        }

        private OutputSlot toSlot(ResourceKey key) {
            return OutputSlot.of(key, amount);
        }
    }
}
